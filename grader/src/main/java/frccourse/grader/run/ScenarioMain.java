package frccourse.grader.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.wpilib.driverstation.MatchState;
import org.wpilib.driverstation.RobotState;
import org.wpilib.driverstation.Alliance;
import org.wpilib.driverstation.MatchType;
import org.wpilib.driverstation.DriverStationErrors;
import org.wpilib.driverstation.DriverStation;
import org.wpilib.system.RobotController;
import org.wpilib.simulation.SimHooks;
import org.wpilib.hardware.hal.simulation.SimulatorJNI;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.Metric;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.ScenarioSpec;
import frccourse.grader.api.Variation;
import frccourse.grader.instrument.CallCounter;
import frccourse.grader.log.WpilogData;
import frccourse.grader.sim.MotorIOBridge;
import frccourse.world.World;
import frccourse.world.io.PhoenixTalonPort;
import frccourse.world.io.SteppedTalon;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One scenario run in its own JVM (launched by {@link frccourse.grader.GradeMain}, one fresh
 * working directory per run, spike pitfall 1). Starts the student's robot program headless next to
 * the world, plays the driver-station script, stops the program, reads its WPILOG back, computes
 * the requested checks' metrics and writes {@code run.json}:
 *
 * <pre>{@code
 * {"scenario": "deploy", "seed": 1, "variation": null, "error": null, "stackTrace": null,
 *  "simTime": 7.3, "checks": {"1.1.2-angle": {"value": 0.21, "window": [0.5, 3.0],
 *  "pattern": null, "graph": {...}, "hostStall": {...}}}, "hostStall": {...},
 *  "injectedStalls": [[2.5, 2.6]]}
 * }</pre>
 *
 * Real time only, {@code hostStall} ({@link HostStalls}): the physics thread's and the robot loop's
 * unexplained gaps, over the whole enabled run and per check over its graded window; {@code
 * GradeMain} discards a check's measurement when its {@code hostStall.hostStall} is true.
 *
 * Args: {@code --folder ch1_1 --scenario deploy --seed 1 --hidden false --runDir <dir> --checks
 * a,b [--event id] [--timeoutS 90]}. Exit 0 = ran (checks may still fail), 2 = error, 3 = timeout.
 */
public final class ScenarioMain {
  private final Map<String, String> args;
  private final Path runDir;
  private final Map<String, Object> out = new LinkedHashMap<>();
  private final Map<String, Long> marks = Collections.synchronizedMap(new LinkedHashMap<>());
  private final List<RunContext.LoopSample> loops = Collections.synchronizedList(new ArrayList<>());

  private volatile World world;
  private volatile RobotProgram program;
  /** Real time: robot commands vs the simulated Talons, and the machine's load (host stalls). */
  private volatile PhoenixWatch phoenixWatch;
  private volatile long enableUs = -1;
  /** DsScript.deadline: no wait goes past this FPGA time (µs). */
  private long deadlineUs = Long.MAX_VALUE;
  /** The robot's logged outputs the script waits on (DsScript.waitUntilLogged); null: none. */
  private LoggedOutputs logged;
  private volatile double stallOnceMs;
  private volatile double stallPeriodS;
  private volatile double stallMs;
  private volatile long nextStallUs;
  private boolean instrument;
  private long lastLoopUs = -1;
  private boolean lastEnabled;
  private int loopIndex;
  /** Robot-loop gaps of at least {@link #LOOP_GAP_RECORD_US}: {from, to} FPGA µs. */
  private final List<long[]> loopGaps = Collections.synchronizedList(new ArrayList<>());
  /** Stalls this harness injected on purpose (DsScript.stallOnce/stallEvery): {from, to} FPGA µs. */
  private final List<long[]> injected = Collections.synchronizedList(new ArrayList<>());
  private final List<Long> enables = Collections.synchronizedList(new ArrayList<>());
  /** Time dilation (GradeMain's {@code --timewarp}, real-time runs on Linux): the rate, 1 = none. */
  private final double timewarp;
  /** run.json {@code timewarp}: the self-check (TimeWarp); null when not dilated. */
  private volatile Map<String, Object> warp;
  private TimeWarp.Clocks warpStart;

  static final long LOOP_GAP_RECORD_US = 40_000;
  static final int MAX_GAPS = 2000;

  private ScenarioMain(Map<String, String> args) throws Exception {
    this.args = args;
    this.runDir = Path.of(args.getOrDefault("runDir", ".")).toAbsolutePath();
    Files.createDirectories(runDir);
    this.timewarp = Double.parseDouble(args.getOrDefault("timewarp", "1"));
  }

  public static void main(String[] argv) {
    Map<String, String> a = new LinkedHashMap<>();
    for (int i = 0; i + 1 < argv.length; i += 2) a.put(argv[i].replaceFirst("^--", ""), argv[i + 1]);
    ScenarioMain sm;
    try {
      sm = new ScenarioMain(a);
    } catch (Exception e) {
      e.printStackTrace();
      Runtime.getRuntime().halt(2);
      return;
    }
    long timeoutMs = (long) (Double.parseDouble(a.getOrDefault("timeoutS", "90")) * 1000);
    Thread watchdog =
        new Thread(
            () -> {
              try {
                Thread.sleep(timeoutMs);
              } catch (InterruptedException e) {
                return;
              }
              StringBuilder dump = new StringBuilder();
              Thread.getAllStackTraces().forEach((th, st) -> {
                if (!th.getName().equals("robot main")) return;
                dump.append("Thread \"robot main\" was here when the scenario timed out:\n");
                for (var e : st) dump.append("\tat ").append(e).append('\n');
              });
              sm.fail("timed out after " + timeoutMs / 1000 + " s", dump.toString(), 3);
            },
            "course-watchdog");
    watchdog.setDaemon(true);
    watchdog.start();
    int code;
    try {
      sm.run();
      code = 0;
    } catch (Throwable t) {
      Throwable root = t;
      if (sm.program != null && sm.program.crash() != null) root = sm.program.crash();
      sm.fail(root.toString(), stack(root), 2);
      code = 2;
    }
    System.out.flush();
    Runtime.getRuntime().halt(code); // Phoenix and NT leave non-daemon threads
  }

  static String stack(Throwable t) {
    StringWriter sw = new StringWriter();
    t.printStackTrace(new PrintWriter(sw));
    String s = sw.toString();
    return s.length() > 6000 ? s.substring(0, 6000) + "\n\t..." : s;
  }

  private synchronized void fail(String message, String stackTrace, int exit) {
    out.put("error", message);
    out.put("stackTrace", stackTrace);
    out.put("simTime", simTime());
    try {
      // a run that crashed or timed out while the machine paused is discarded like any other
      HostStalls.Run sr = stallRun();
      Double t = simTime();
      if (sr != null && t != null) {
        out.put("hostStall", sr.stats(0, t).json());
        out.put("injectedStalls", injectedS());
        if (phoenixWatch != null) out.put("host", phoenixWatch.json());
      }
    } catch (Throwable ignored) {
      // the error itself matters more
    }
    try {
      // a dilated run that crashed or timed out still checks its clocks: the robot's crash is the
      // student's error, a broken clock the infrastructure's (GradeMain.checkWarp)
      if (warp != null && warpStart != null && warp.get("ok") == null) warpClocks();
    } catch (Throwable ignored) {
      // unchecked: GradeMain treats it as broken
    }
    write();
    System.err.println("[course] " + message);
    if (exit == 3) {
      System.out.flush();
      Runtime.getRuntime().halt(3);
    }
  }

  private Double simTime() {
    if (enableUs < 0) return null;
    try {
      return Math.round(((RobotController.getMonotonicTime() / 1000) - enableUs) / 1e4) / 100.0;
    } catch (Throwable t) {
      return null;
    }
  }

  private synchronized void write() {
    try {
      Map<String, Object> w = warp;
      if (w != null) {
        // GradeMain compares this with the real seconds the process lived (TimeWarp.judgeRealRate)
        w.put("jvmUptimeS", java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime() / 1000.0);
        out.put("timewarp", w);
      }
      ObjectMapper m = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
      Files.writeString(runDir.resolve("run.json"), m.writeValueAsString(out));
    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  private void run() throws Exception {
    String folder = args.get("folder");
    String name = args.get("scenario");
    long seed = Long.parseLong(args.getOrDefault("seed", "1"));
    boolean hidden = Boolean.parseBoolean(args.getOrDefault("hidden", "false"));
    Variation v = new Variation(seed, hidden, args.get("event"));
    Chapter ch = Chapter.load(folder);
    Chapter.ScenarioFactory f = ch.scenarios().get(name);
    if (f == null) throw new IllegalArgumentException("chapter " + folder + " has no scenario " + name);
    ScenarioSpec spec = new ScenarioSpec();
    f.build(spec, v);
    // the fidelity harness (--forceMode stepped): a real-time scenario on the course's Talon model
    boolean forced = "stepped".equals(args.get("forceMode")) && spec.replayLog() == null
        && spec.mode() == World.Mode.REALTIME;
    if (forced) spec.stepped();
    out.put("scenario", name);
    out.put("seed", seed);
    out.put("mode", spec.mode().name().toLowerCase());
    out.put("error", null);
    out.put("stackTrace", null);
    out.put("simTime", null);

    if (spec.replayLog() != null || spec.mode() != World.Mode.REALTIME) {
      arriveAtStartBarrier(false); // counted, but nothing to wait for: no real-time window here
    }
    if (spec.replayLog() != null) {
      runReplay(ch, spec, v, name, seed);
      return;
    }

    System.setProperty("course.harness", "1");
    Path logPath = runDir.resolve("robot.wpilog");
    System.setProperty("course.logPath", logPath.toString());
    RobotProgram.initHal();
    instrument = spec.instrumentPackage() != null;
    if (instrument && !CallCounter.agentLoaded) {
      throw new IllegalStateException("refresh counting needs the grader's -javaagent");
    }
    StudentHooks.setLoopHook(this::loopHook);
    program = new RobotProgram(spec.robotClass());
    World.Builder wb = World.builder().seed(seed);
    spec.worldConfig().accept(wb);
    DsScript script = spec.buildScript();

    if (spec.mode() == World.Mode.REALTIME) {
      // The Phoenix sim first, answering, and only then the robot: its constructor configures its
      // devices (TalonFXConfigurator.apply waits 0.1 s by default), and on a cold runner a sim that
      // isn't up yet made that apply time out silently: no gains, no Motion Magic, an arm that
      // never moves (1.3's calibration on GitHub's runners).
      world = wb.mode(World.Mode.REALTIME).build().makeCurrent();
      world.start();
      waitForPhoenix();
      if (timewarp > 1) warpProbe();
      // before the robot's constructor starts AdvantageKit's Logger (receivers can't be added after)
      if (!script.loggedKeys().isEmpty()) logged = LoggedOutputs.install(script.loggedKeys());
      program.construct();
      if (!world.resyncDevices(15)) throw new IllegalStateException("Phoenix sim devices never answered");
      out.put("devices", deviceConfigs());
      // JVMs side by side start their robots together, after every one's heavy start-up (StartBarrier)
      arriveAtStartBarrier(true);
      phoenixWatch = new PhoenixWatch(world, () -> enableUs);
      phoenixWatch.start();
      program.start();
      CallCounter.watch(program.thread(), spec.instrumentPackage());
      runRealtime(script);
      if (warp != null) warpClocks();
    } else {
      if (!script.loggedKeys().isEmpty()) {
        throw new IllegalStateException("DsScript.waitUntilLogged is real time only (AdvantageKit's receiver"
            + " thread isn't in step with stepped time)");
      }
      SimHooks.pauseTiming();
      SimHooks.restartTiming();
      // WPILib 2027's paused sim clock starts at the OS's steady clock (any nanosecond), not at 0
      // like 2026's. Step to a fixed epoch (2^24 s ≈ 194 days, or next multiple if uptime > 194 d)
      // so every machine sees identical bit-for-bit IEEE-754 double timestamps (Timer.getTimestamp(),
      // Debouncer) regardless of VM uptime. Also > 0 s (never run at time 0, spike pitfall 2).
      long bootNs = RobotController.getMonotonicTime();
      long epochNs = 16_777_216L * 1_000_000_000L;
      long targetNs = ((bootNs / epochNs) + 1) * epochNs;
      SimulatorJNI.stepTimingAsync(targetNs - bootNs);
      world = wb.mode(World.Mode.STEPPED).startUs((RobotController.getMonotonicTime() / 1000)).build().makeCurrent();
      var devices = world.steppedDevices();
      String iface = spec.motorIOInterface();
      java.util.Set<Integer> motorIoIds = java.util.Collections.synchronizedSet(new java.util.TreeSet<>());
      StudentHooks.setMotorIOFactory(
          id -> {
            SteppedTalon t = devices.talon(id);
            if (t == null) {
              // A CAN ID nothing in the world is wired to (5.3's event fix "the leader is now 33"
              // graded on a robot without that failure): Phoenix's simulator answers for any ID,
              // so real time gives the robot a Talon that moves nothing. Do the same: a Talon on
              // its own, never stepped, its rotor still (followers find it by its ID).
              System.out.println("[course] the robot asked for a motor with CAN ID " + id
                  + ": nothing in the world is wired to it, so it moves nothing");
              t = (SteppedTalon) devices.motor(id, false);
            }
            motorIoIds.add(id);
            return MotorIOBridge.create(iface, t);
          });
      program.construct();
      if (forced) {
        Map<String, Object> fd = FidelityDevices.report(motorIoIds, script);
        out.put("fidelity", fd);
        System.out.println("[course] forced stepped: " + fd);
      }
      program.start();
      awaitSteppedLoop(1); // wait for LoggedRobot's immediate boot loop (nextCycleUs == 0) to finish
      CallCounter.watch(program.thread(), spec.instrumentPackage());
      runStepped(script);
    }
    for (String note : world.bootNotes()) v.note(note);
    out.put("variation", v.description());
    out.put("simTime", simTime());

    RobotProgram.setEnabled(false, false);
    if (spec.mode() == World.Mode.REALTIME) Thread.sleep(60);
    else stepLoops(3);
    StudentHooks.setLoopHook(() -> {});
    if (spec.mode() == World.Mode.STEPPED) SimHooks.resumeTiming();
    if (phoenixWatch != null) phoenixWatch.stop();
    program.stop();
    world.stop();
    world.truth().writeCsv(runDir.resolve("truth.csv"), 10);

    WpilogData log = WpilogData.read(logPath.toString());
    if (spec.mode() == World.Mode.REALTIME) loopHealth(log, spec.slowLoopAllowed());
    RunContext ctx = new RunContext(world, log, enableUs, new LinkedHashMap<>(marks), List.copyOf(loops), v);
    measure(ch, ctx, folder, name, seed);
  }

  /** GradeMain's --barrier (a wave of JVMs run side by side), if any: see StartBarrier. */
  private void arriveAtStartBarrier(boolean waitForAll) throws InterruptedException {
    String dir = args.get("barrier");
    if (dir == null) return;
    StartBarrier.arrive(Path.of(dir), args.get("barrierId"), Integer.parseInt(args.getOrDefault("barrierParties", "1")),
        waitForAll);
  }

  /** A real-time run is "starved" when the robot loop was this slow (ms) ... */
  static final double STARVED_MEDIAN_MS = 35;
  /** ... or this share of its enabled loops took longer than 60 ms. */
  static final double STARVED_SLOW_SHARE = 0.2;

  /**
   * Real time: how regularly the robot loop ran while enabled (from the robot's own log). On an
   * overloaded machine the loop can run every 100 ms or worse; then Phoenix's simulated devices
   * stop enabling their outputs and the mechanisms stall, whatever the code. Such a run is marked
   * {@code starved} in run.json, and GradeMain runs it again instead of trusting it (the same
   * host-stall policy as a pause, HostStalls). Loops the scenario stalled on purpose are left out.
   */
  private void loopHealth(WpilogData log, boolean slowAllowed) {
    List<Long> ts = log.loopTimes();
    List<Double> periods = new ArrayList<>();
    long from = enableUs + 500_000;
    List<long[]> inj;
    synchronized (injected) {
      inj = List.copyOf(injected);
    }
    for (int i = 1; i < ts.size(); i++) {
      long a = ts.get(i - 1), b = ts.get(i);
      if (a < from) continue;
      // a loop the scenario stalled on purpose (DsScript.stallOnce/stallEvery) says nothing of the machine
      if (inj.stream().anyMatch(w -> a < w[1] && b > w[0])) continue;
      periods.add((b - a) / 1000.0);
    }
    if (periods.isEmpty()) return;
    List<Double> sorted = new ArrayList<>(periods);
    Collections.sort(sorted);
    double median = sorted.get(sorted.size() / 2);
    double p95 = sorted.get(Math.min(sorted.size() - 1, (int) (sorted.size() * 0.95)));
    double slowShare = periods.stream().filter(p -> p > 60).count() / (double) periods.size();
    boolean starved = !slowAllowed && (median > STARVED_MEDIAN_MS || slowShare > STARVED_SLOW_SHARE);
    Map<String, Object> h = new LinkedHashMap<>();
    h.put("medianMs", round(median));
    h.put("p95Ms", round(p95));
    h.put("slowShare", round(slowShare));
    // the robot's own work per loop, in the run's (possibly dilated) milliseconds: CPU headroom
    for (String key : new String[] {"LoggedRobot/UserCodeMS", "LoggedRobot/FullCycleMS"}) {
      String k = log.resolve(key);
      if (k == null) continue;
      WpilogData.Series ser = log.get(k);
      List<Double> v = new ArrayList<>();
      for (int i = 0; i < ser.t.size(); i++) if (ser.t.get(i) >= from) v.add(ser.v.get(i));
      if (v.isEmpty()) continue;
      Collections.sort(v);
      String n = key.endsWith("UserCodeMS") ? "userCodeMs" : "fullCycleMs";
      h.put(n + "P50", round(v.get(v.size() / 2)));
      h.put(n + "P95", round(v.get(Math.min(v.size() - 1, (int) (v.size() * 0.95)))));
    }
    out.put("loopPeriod", h);
    out.put("starved", starved);
    if (starved) {
      System.out.println("[course] the robot loop was starved: median " + round(median) + " ms, "
          + Math.round(slowShare * 100) + "% of loops over 60 ms");
    }
  }

  /** Compute the requested checks' metrics on a finished run and write run.json. */
  private void measure(Chapter ch, RunContext ctx, String folder, String name, long seed) {
    HostStalls.Run stalls = ctx.isReplay() ? null : withBusy(stallRun(), ctx);
    Map<String, Object> checks = new LinkedHashMap<>();
    for (String id : args.getOrDefault("checks", "").split(",")) {
      if (id.isBlank()) continue;
      Metric m = ch.metrics().get(id);
      Map<String, Object> c = new LinkedHashMap<>();
      if (m == null) {
        c.put("error", "no metric registered for " + id + " in frccourse.scenarios." + folder);
      } else {
        try {
          Measurement r = m.measure(ctx);
          c.put("value", Double.isFinite(r.value()) ? r.value() : null);
          c.put("window", r.window() == null ? null : List.of(round(r.window()[0]), round(r.window()[1])));
          c.put("pattern", r.pattern());
          c.put("note", r.note());
          c.put("graph", graphJson(r.graph()));
          if (stalls != null) {
            double[] g = r.graded();
            c.put("hostStall", (g != null ? stalls.stats(g[0], g[1]) : stalls.stats(0, ctx.endS())).json());
          }
        } catch (Throwable t) {
          c.put("error", "metric failed: " + t);
          c.put("stackTrace", stack(t));
          if (stalls != null) c.put("hostStall", stalls.stats(0, ctx.endS()).json());
        }
      }
      checks.put(id, c);
    }
    out.put("checks", checks);
    if (stalls != null) {
      out.put("hostStall", stalls.stats(0, ctx.endS()).json());
      out.put("injectedStalls", injectedS());
      out.put("worldLostMs", HostStalls.r1(world.tickGaps().lostMs()));
      if (phoenixWatch != null) out.put("host", phoenixWatch.json());
    }
    out.put("marks", marksS());
    out.put("events", world.truth().events().stream().map(e -> Map.of(
        "t", round(ctx.toS(e.timeUs())), "type", e.type(), "detail", e.detail())).toList());
    if (world.mode() == World.Mode.REALTIME) out.put("jvm", jvmCpu());
    out.put("worldMeanTickMs", world.meanTickMs());
    out.put("worldMaxTickMs", world.maxTickMs());
    write();
    System.out.println("[course] " + name + " seed " + seed + ": " + checks.keySet());
  }

  // ---------------------------------------------------------------- replay

  /**
   * Replay mode: the robot program runs in AdvantageKit REPLAY on {@code --replaySource} (GradeMain
   * copied the chapter's log there and set {@code AKIT_LOG_PATH}). AdvantageKit runs the loops as
   * fast as it can; at the end of the log the agent turns its {@code System.exit(0)} into {@link
   * frccourse.grader.instrument.ReplayEnd.Finished} on the robot thread, and the metrics run here
   * on the replayed log it wrote ({@code <source>_sim.wpilog}, renamed robot.wpilog).
   */
  private void runReplay(Chapter ch, ScenarioSpec spec, Variation v, String name, long seed) throws Exception {
    if (!CallCounter.agentLoaded) throw new IllegalStateException("replay needs the grader's -javaagent");
    Path source = Path.of(args.get("replaySource"));
    out.put("mode", "replay");
    System.setProperty("course.harness", "1");
    System.setProperty("course.simMode", "REPLAY");
    spec.properties().forEach(System::setProperty);
    frccourse.grader.instrument.ReplayEnd.active = true;
    RobotProgram.initHal();
    StudentHooks.setLoopHook(() -> {});
    program = new RobotProgram(spec.robotClass());
    // no physics: a world only so metrics have a RunContext (no truth in replay)
    world = World.builder().seed(seed).mode(World.Mode.STEPPED).build();
    program.construct();
    Object mode = Class.forName("frc.robot.Constants").getField("currentMode").get(null);
    if (!String.valueOf(mode).equals("REPLAY")) {
      throw new IllegalStateException("the robot didn't start in REPLAY mode (Constants.currentMode = " + mode
          + "): its Constants must read -Dcourse.simMode, as chapter 1.3's Constants does");
    }
    program.start();
    Thread robot = program.thread();
    while (robot.isAlive()) robot.join(50);
    Throwable end = program.crash();
    if (!(end instanceof frccourse.grader.instrument.ReplayEnd.Finished)) {
      throw new IllegalStateException(end == null ? "the robot program stopped before the log ended"
          : "robot code crashed during replay", end);
    }
    finishReplay(ch, v, args.get("folder"), name, seed, source);
  }

  private void finishReplay(Chapter ch, Variation v, String folder, String name, long seed, Path source)
      throws Exception {
    Path replayed;
    try (var files = Files.list(runDir)) {
      replayed = files.filter(p -> p.getFileName().toString().startsWith("replay-source_sim")
          && p.getFileName().toString().endsWith(".wpilog"))
          .findFirst().orElse(null);
    }
    if (replayed == null) throw new IllegalStateException("the replay wrote no log (AdvantageKit's <log>_sim.wpilog)");
    Path logPath = runDir.resolve("robot.wpilog");
    Files.move(replayed, logPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    WpilogData src = WpilogData.read(source.toString());
    WpilogData log = WpilogData.read(logPath.toString());
    enableUs = firstEnabledUs(src);
    out.put("variation", v.description());
    out.put("simTime", Math.round((lastUs(log) - enableUs) / 1e4) / 100.0);
    RunContext ctx = new RunContext(world, log, enableUs, new LinkedHashMap<>(), List.of(), v, src);
    measure(ch, ctx, folder, name, seed);
  }

  static long firstEnabledUs(WpilogData d) {
    if (d.has("/DriverStation/Enabled")) {
      WpilogData.Series e = d.get("/DriverStation/Enabled");
      for (int i = 0; i < e.t.size(); i++) if (e.v.get(i) > 0.5) return e.t.get(i);
    }
    List<Long> loops = d.loopTimes();
    return loops.isEmpty() ? 0 : loops.get(0);
  }

  static long lastUs(WpilogData d) {
    List<Long> loops = d.loopTimes();
    return loops.isEmpty() ? 0 : loops.get(loops.size() - 1);
  }

  /** A Talon times out its request a little after the call that held the loop. */
  static final double BUSY_AFTER_S = 0.2;

  /**
   * The windows (s since enable) in which the robot's own code was inside a Talon configuration
   * call ({@link frccourse.grader.instrument.ConfigCalls}, via the agent), plus {@value
   * #BUSY_AFTER_S} s: such a call waits on Phoenix's simulator, and the world's physics thread and
   * the Talons' control can stall behind it (5.1's planted per-loop applies). Gaps there are the
   * code's doing, not host stalls. (A first version used LoggedRobot/UserCodeMS, which a host
   * pause inflates too: on GitHub it hid every stall.)
   */
  private List<HostStalls.Window> robotBusy() {
    List<HostStalls.Window> out = new ArrayList<>();
    long offsetUs = (RobotController.getMonotonicTime() / 1000) - System.nanoTime() / 1000;
    for (long[] w : frccourse.grader.instrument.ConfigCalls.windows()) {
      double a = s(w[0] / 1000 + offsetUs), b = s(w[1] / 1000 + offsetUs);
      if (b >= -1) out.add(new HostStalls.Window(a, b + BUSY_AFTER_S));
    }
    return out;
  }

  private HostStalls.Run withBusy(HostStalls.Run r, RunContext ctx) {
    return r == null ? null : r.withRobotBusy(robotBusy());
  }

  /** Real time: this run's gaps and injected stalls, in seconds since enable (null otherwise). */
  private HostStalls.Run stallRun() {
    World w = world;
    if (w == null || w.mode() != World.Mode.REALTIME || enableUs < 0) return null;
    PhoenixWatch watch = phoenixWatch;
    List<double[]> gc = watch == null ? List.of() : watch.gcPausesS(enableUs);
    List<HostStalls.Gap> physics = new ArrayList<>();
    for (var g : w.tickGaps().gaps()) {
      double a = s(g.startUs()), b = s(g.endUs());
      String detail = null;
      for (double[] p : gc) {
        if (p[0] < b && p[1] > a) detail = String.format(java.util.Locale.ROOT, "a %.0f ms GC pause", (p[1] - p[0]) * 1000);
      }
      physics.add(new HostStalls.Gap(HostStalls.Source.PHYSICS, a, b, detail));
    }
    List<HostStalls.Gap> loop = new ArrayList<>();
    List<HostStalls.Window> inj = new ArrayList<>();
    List<Double> en = new ArrayList<>();
    synchronized (loopGaps) {
      for (long[] g : loopGaps) loop.add(new HostStalls.Gap(HostStalls.Source.LOOP, s(g[0]), s(g[1])));
    }
    synchronized (injected) {
      for (long[] g : injected) inj.add(new HostStalls.Window(s(g[0]), s(g[1])));
    }
    synchronized (enables) {
      for (long e : enables) en.add(s(e));
    }
    PhoenixWatch pw = phoenixWatch;
    return new HostStalls.Run(physics, loop, pw == null ? List.of() : pw.gaps(), inj, en);
  }

  private double s(long fpgaUs) {
    return (fpgaUs - enableUs) / 1e6;
  }

  private List<List<Double>> injectedS() {
    synchronized (injected) {
      return injected.stream().map(g -> List.of(round(s(g[0])), round(s(g[1])))).toList();
    }
  }

  private Map<String, Double> marksS() {
    Map<String, Double> m = new LinkedHashMap<>();
    marks.forEach((k, us) -> m.put(k, round((us - enableUs) / 1e6)));
    return m;
  }

  static double round(double x) {
    return Math.round(x * 1000) / 1000.0;
  }

  static Map<String, Object> graphJson(Graph g) {
    if (g == null) return null;
    Map<String, Object> o = new LinkedHashMap<>();
    o.put("title", g.title());
    o.put("yLabel", g.yLabel());
    if (g.xLabel() != null) o.put("xLabel", g.xLabel());
    o.put("limitLine", g.limitLine());
    List<Map<String, Object>> series = new ArrayList<>();
    for (Graph.Series s : g.series()) {
      int n = s.t().length;
      int step = Math.max(1, n / 1500);
      List<Double> t = new ArrayList<>(), val = new ArrayList<>();
      for (int i = 0; i < n; i += step) {
        if (Double.isFinite(s.v()[i])) {
          t.add(round(s.t()[i]));
          val.add(Math.round(s.v()[i] * 1e4) / 1e4);
        }
      }
      series.add(Map.of("label", s.label(), "style", s.style().name().toLowerCase(), "t", t, "v", val));
    }
    o.put("series", series);
    return o;
  }

  // ---------------------------------------------------------------- time dilation (TimeWarp)

  /**
   * Dilated runs, before the robot is constructed: the Notifier/sleep probe. A failed probe ends the
   * run at once (exit 4) with {@code timewarp.ok = false}: GradeMain stops the grade as an
   * infrastructure error. {@code ok} stays null until the script's end has checked the clocks, so a
   * run that hangs or dies in between counts as unchecked too.
   */
  private void warpProbe() throws InterruptedException {
    Map<String, Object> w = Collections.synchronizedMap(new LinkedHashMap<>());
    w.put("rate", timewarp);
    w.put("ok", null);
    warp = w;
    Map<String, Object> probe = TimeWarp.probe(timewarp);
    w.put("probe", probe);
    List<?> problems = (List<?>) probe.get("problems");
    System.out.println("[course] time dilation x" + TimeWarp.fmt(timewarp) + ": probe " + probe);
    if (!problems.isEmpty()) {
      w.put("ok", false);
      w.put("problems", problems);
      out.put("error", "time dilation self-check failed: " + problems);
      write();
      System.out.flush();
      Runtime.getRuntime().halt(4);
    }
    warpStart = TimeWarp.Clocks.now();
  }

  /** Dilated runs, at the script's end: every clock kept the JVM's rate. */
  private void warpClocks() {
    TimeWarp.Clocks end = TimeWarp.Clocks.now();
    List<String> problems = TimeWarp.judgeClocks(warpStart, end);
    warp.put("clocks", TimeWarp.clocksJson(warpStart, end));
    warp.put("problems", problems);
    warp.put("ok", problems.isEmpty());
    if (!problems.isEmpty()) System.out.println("[course] time dilation self-check failed: " + problems);
  }

  /** run.json {@code jvm}: this JVM's CPU (real seconds, from /proc) and the cores it kept busy. */
  private Map<String, Object> jvmCpu() {
    Map<String, Object> m = new LinkedHashMap<>();
    double up = java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime() / 1000.0;
    double cpu = TimeWarp.processCpuS();
    m.put("uptimeS", round(up));
    m.put("realS", round(up / timewarp));
    m.put("cpuS", Double.isFinite(cpu) ? round(cpu) : null);
    m.put("cores", Double.isFinite(cpu) && up > 0 ? round(cpu / (up / timewarp)) : null);
    return m;
  }

  // ---------------------------------------------------------------- the robot thread hook

  private void loopHook() {
    long now = (RobotController.getMonotonicTime() / 1000);
    boolean en = RobotState.isEnabled();
    if (instrument) {
      int[] c = CallCounter.takeCounts();
      if (lastLoopUs >= 0 && loopIndex > 0 && enableUs >= 0) {
        loops.add(new RunContext.LoopSample((lastLoopUs - enableUs) / 1e6, lastEnabled, c[0], c[1]));
      }
    }
    loopIndex++;
    if (lastLoopUs >= 0 && now - lastLoopUs >= LOOP_GAP_RECORD_US && loopGaps.size() < MAX_GAPS) {
      loopGaps.add(new long[] {lastLoopUs, now});
    }
    lastLoopUs = now;
    lastEnabled = en;
    if (!en) return;
    double sleepMs = 0;
    if (stallOnceMs > 0) {
      sleepMs = stallOnceMs;
      stallOnceMs = 0;
    }
    if (stallPeriodS > 0 && now >= nextStallUs) {
      nextStallUs = now + (long) (stallPeriodS * 1e6);
      sleepMs = Math.max(sleepMs, stallMs);
    }
    if (sleepMs > 0 && world.mode() == World.Mode.REALTIME) {
      long from = (RobotController.getMonotonicTime() / 1000);
      try {
        Thread.sleep((long) sleepMs);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      // marked so HostStalls never takes the scenario's own stall for the machine pausing
      injected.add(new long[] {from, (RobotController.getMonotonicTime() / 1000)});
    }
  }

  // ---------------------------------------------------------------- script runners

  /**
   * Diagnostics in run.json: what the mechanism Talons are actually configured with when the script
   * starts, read back through the world's own handles (a config the robot's constructor failed to
   * apply shows up here as Phoenix's defaults).
   */
  private Map<String, Object> deviceConfigs() {
    Map<String, Object> d = new LinkedHashMap<>();
    var ports = new LinkedHashMap<String, frccourse.world.io.MotorPort>();
    ports.put("arm", world.arm().motor());
    ports.put("elevatorLeader", world.elevator().leader());
    for (var e : ports.entrySet()) {
      if (!(e.getValue() instanceof PhoenixTalonPort p)) continue;
      var c = new com.ctre.phoenix6.configs.TalonFXConfiguration();
      long t0 = System.nanoTime();
      var st = p.talon().getConfigurator().refresh(c, 0.5);
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("status", String.valueOf(st));
      m.put("refreshMs", Math.round((System.nanoTime() - t0) / 1e5) / 10.0);
      m.put("sensorToMechanismRatio", c.Feedback.SensorToMechanismRatio);
      m.put("feedbackSource", String.valueOf(c.Feedback.FeedbackSensorSource));
      m.put("inverted", String.valueOf(c.MotorOutput.Inverted));
      m.put("neutralMode", String.valueOf(c.MotorOutput.NeutralMode));
      m.put("statorLimitAmps", c.CurrentLimits.StatorCurrentLimitEnable ? c.CurrentLimits.StatorCurrentLimit : 0);
      m.put("slot0kP", c.Slot0.kP);
      m.put("slot0kG", c.Slot0.kG);
      m.put("motionMagicCruise", c.MotionMagic.MotionMagicCruiseVelocity);
      m.put("motionMagicAccel", c.MotionMagic.MotionMagicAcceleration);
      d.put(e.getKey(), m);
      System.out.println("[course] device " + e.getKey() + " " + m);
    }
    return d;
  }

  private void waitForPhoenix() throws InterruptedException {
    var port = (PhoenixTalonPort) world.arm().motor();
    var rotor = port.talon().getRotorPosition(false);
    rotor.setUpdateFrequency(50); // robot code may have optimized the bus already
    long deadline = System.nanoTime() + 15_000_000_000L;
    while (true) {
      rotor.refresh();
      if (rotor.getStatus().isOK()) break;
      if (System.nanoTime() > deadline) throw new IllegalStateException("Phoenix sim never came up");
      Thread.sleep(2);
    }
    if (!world.awaitDevices(15)) throw new IllegalStateException("Phoenix sim devices never answered");
    Thread.sleep(100); // let every device see the world's first frames
  }

  private void common(DsScript.Step s) {
    if (s instanceof DsScript.Enable e) {
      RobotProgram.setEnabled(e.on(), e.autonomous());
      if (e.on()) enables.add((RobotController.getMonotonicTime() / 1000));
      if (e.on() && enableUs < 0) {
        enableUs = (RobotController.getMonotonicTime() / 1000);
        nextStallUs = enableUs;
      }
    } else if (s instanceof DsScript.Button b) {
      RobotProgram.setButton(b.port(), b.button(), b.pressed());
    } else if (s instanceof DsScript.Axis a) {
      RobotProgram.setAxis(a.port(), a.axis(), a.value());
    } else if (s instanceof DsScript.Pov p) {
      RobotProgram.setPov(p.port(), p.degrees());
    } else if (s instanceof DsScript.Mark m) {
      marks.put(m.name(), (RobotController.getMonotonicTime() / 1000));
    } else if (s instanceof DsScript.StallOnce so) {
      stallOnceMs = so.ms();
    } else if (s instanceof DsScript.StallEvery se) {
      stallMs = se.ms();
      nextStallUs = (RobotController.getMonotonicTime() / 1000) + (long) (se.periodS() * 1e6);
      stallPeriodS = se.periodS();
    } else if (s instanceof DsScript.ApplyFault af) {
      if (af.apply()) world.apply(af.fault());
      else world.clear(af.fault());
    } else if (s instanceof DsScript.WorldAction wa) {
      wa.action().accept(world);
    }
  }

  private void runRealtime(DsScript script) throws InterruptedException {
    for (DsScript.Step s : script.steps()) {
      program.checkAlive();
      if (s instanceof DsScript.Wait w) {
        sleepUntil(Math.min(deadlineUs, (RobotController.getMonotonicTime() / 1000) + (long) (w.seconds() * 1e6)));
      } else if (s instanceof DsScript.Deadline d) {
        deadlineUs = (RobotController.getMonotonicTime() / 1000) + (long) (d.seconds() * 1e6);
      } else if (s instanceof DsScript.WaitUntilLogged wl) {
        long now = (RobotController.getMonotonicTime() / 1000);
        long from = now + (long) (wl.notBeforeS() * 1e6);
        long end = Math.min(deadlineUs, now + (long) (wl.timeoutS() * 1e6));
        while (true) {
          LoggedOutputs.Change c = logged == null ? null : logged.firstChange(wl.key(), from, wl.accept());
          if (c != null) {
            marks.putIfAbsent(wl.what(), (RobotController.getMonotonicTime() / 1000));
            System.out.printf(java.util.Locale.ROOT, "[course] %s: %s = %s logged at %.2f s%n", wl.what(), wl.key(),
                c.value(), (c.timeUs() - enableUs) / 1e6);
            break;
          }
          if ((RobotController.getMonotonicTime() / 1000) > end) {
            marks.put(wl.what() + ":timeout", (RobotController.getMonotonicTime() / 1000));
            break;
          }
          program.checkAlive();
          Thread.sleep(5);
        }
      } else if (s instanceof DsScript.WaitUntil wu) {
        long end = Math.min(deadlineUs, (RobotController.getMonotonicTime() / 1000) + (long) (wu.timeoutS() * 1e6));
        while (!wu.condition().test(world)) {
          if ((RobotController.getMonotonicTime() / 1000) > end) {
            marks.put(wu.what() + ":timeout", (RobotController.getMonotonicTime() / 1000));
            break;
          }
          program.checkAlive();
          Thread.sleep(1);
        }
        marks.putIfAbsent(wu.what(), (RobotController.getMonotonicTime() / 1000));
      } else {
        common(s);
      }
    }
  }

  private void sleepUntil(long targetUs) throws InterruptedException {
    long now;
    while ((now = (RobotController.getMonotonicTime() / 1000)) < targetUs) {
      Thread.sleep(Math.max(1, Math.min(20, (targetUs - now) / 1000)));
      program.checkAlive();
    }
  }

  /** Stepped: whole 20 ms loops left before DsScript.deadline (a large number when there is none). */
  private long loopsToDeadline() {
    if (deadlineUs == Long.MAX_VALUE) return Integer.MAX_VALUE;
    return Math.max(0, Math.round((deadlineUs - (RobotController.getMonotonicTime() / 1000)) / 20_000.0));
  }

  private void awaitSteppedLoop(int target) {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (world.publishCount() < target) {
      program.checkAlive();
      if (System.nanoTime() > deadline) {
        throw new IllegalStateException(
            "robot loop did not finish within 20 s in stepped mode (publishCount="
                + world.publishCount()
                + ", wanted="
                + target
                + ")");
      }
      try {
        world.awaitPublish(target, 50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("interrupted waiting for stepped robot loop", e);
      }
    }
  }

  private void stepLoops(int n) {
    for (int i = 0; i < n; i++) {
      int target = world.publishCount() + 1;
      world.step(0.02); // previous loopFunc() + world.publish() finished: safe to advance the world
      SimHooks.stepTiming(0.02); // advances sim clock 20 ms and wakes LoggedRobot's notifier
      awaitSteppedLoop(target); // lockstep: never advance again until loopFunc() + publish() finish
      program.checkAlive();
    }
  }

  private void runStepped(DsScript script) {
    for (DsScript.Step s : script.steps()) {
      program.checkAlive();
      if (s instanceof DsScript.Wait w) {
        stepLoops((int) Math.min(Math.round(w.seconds() / 0.02), loopsToDeadline()));
      } else if (s instanceof DsScript.Deadline d) {
        deadlineUs = (RobotController.getMonotonicTime() / 1000) + (long) (d.seconds() * 1e6);
      } else if (s instanceof DsScript.WaitUntil wu) {
        int max = (int) Math.min(Math.round(wu.timeoutS() / 0.02), loopsToDeadline());
        int i = 0;
        while (!wu.condition().test(world) && i++ < max) stepLoops(1);
        if (i > max) marks.put(wu.what() + ":timeout", (RobotController.getMonotonicTime() / 1000));
        marks.putIfAbsent(wu.what(), (RobotController.getMonotonicTime() / 1000));
      } else {
        common(s);
      }
    }
  }
}
