package frccourse.grader;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import frccourse.grader.ChapterYaml.Check;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.ScenarioSpec;
import frccourse.grader.api.SourceTree;
import frccourse.grader.api.Variation;
import frccourse.grader.graph.GraphRenderer;
import frccourse.grader.log.WpilogData;
import frccourse.grader.source.ProFeatures;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The grade orchestrator (DESIGN §4, §9), run by the {@code courseGrade} Gradle task after the robot
 * project is built once. For one chapter and one set it:
 *
 * <ol>
 *   <li>reads chapter.yml (checks, limits, hidden seeds) and the chapter's scenarios class;
 *   <li>runs every (scenario, seed) once, each in its own JVM ({@link
 *       frccourse.grader.run.ScenarioMain}) in a fresh working directory, in parallel;
 *   <li>discards a real-time run whose check's graded window saw a host stall (the machine paused,
 *       {@link frccourse.grader.run.HostStalls}) and runs the scenario again, up to {@link
 *       #STALL_ATTEMPTS} times in all; a check with no run left is {@code unsure} ("host stalled"),
 *       never pass or fail;
 *   <li>compares each measured value with its limit; reruns a real-time ✗ once (with the same
 *       host-stall rule) and reports {@code unsure} if the two runs disagree; crashes and timeouts
 *       are {@code error} with the stack trace and sim time;
 *   <li>runs source-only contract checks and the Pro-feature scan;
 *   <li>runs the regression line (the latest written milestone's public scenarios), unless {@code
 *       --regression false};
 *   <li>draws a PNG per check (with the baseline's "before" series when asked), copies logs, and
 *       writes {@code results.json}.
 * </ol>
 */
public final class GradeMain {
  private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  private final Map<String, String> a;
  private final Path course;
  private final Path project;
  private final Path out;
  private final Path runsRoot;
  private final ChapterYaml yaml;
  private final int parallel;
  /** Each check's metric note, by check id (a ✗ also carries it as its results.json message). */
  private final Map<String, String> notes = new java.util.concurrent.ConcurrentHashMap<>();

  /** A real-time scenario whose run paused (host stall) is run this many times in all, at most. */
  static final int STALL_ATTEMPTS = 3;
  /** {@code unsure} because every attempt paused. */
  static final String REASON_HOST_STALLED = "host stalled";
  /** {@code unsure} because a real-time ✗'s rerun passed (or crashed). */
  static final String REASON_DISAGREE = "runs disagree";
  /** This grade's real-time scenario runs, and those discarded for a host stall (results.json hostStalls). */
  private final java.util.concurrent.atomic.AtomicInteger realtimeRuns = new java.util.concurrent.atomic.AtomicInteger();
  private final java.util.concurrent.atomic.AtomicInteger discardedRuns = new java.util.concurrent.atomic.AtomicInteger();
  /** ... of which the robot loop was starved (too slow all along, not one pause). */
  private final java.util.concurrent.atomic.AtomicInteger starvedRuns = new java.util.concurrent.atomic.AtomicInteger();
  private double worstStallMs;
  /** The machine, over this grade's real-time runs (PhoenixWatch): max system CPU load, load average. */
  private double cpuMax = -1, loadMax = -1, cpuMeanSum;
  private int cpuMeanRuns;
  /** Scenario JVMs' own CPU (run.json jvm.cores: real cores busy), over this grade's real-time runs. */
  private double jvmCoresMax = -1, jvmCoresSum;
  private int jvmCoresRuns;
  /** Time dilation for real-time scenario JVMs ({@code --timewarp}, TimeWarp; rate 1 = real time). */
  private final frccourse.grader.run.TimeWarp.Setup warp;
  /** Dilated runs that passed the self-check, and their real rates (JVM uptime / real seconds). */
  private final List<Double> warpRealRates = new ArrayList<>();

  /** One scenario JVM run: its directory, parsed run.json, and the classpath it ran on. */
  record Run(String scenario, long seed, Path dir, JsonNode json, String launchError) {
    String error() {
      if (launchError != null) return launchError;
      JsonNode e = json == null ? null : json.get("error");
      return e == null || e.isNull() ? null : e.asText();
    }

    JsonNode check(String id) {
      return json == null || json.get("checks") == null ? null : json.get("checks").get(id);
    }

    String variation() {
      JsonNode v = json == null ? null : json.get("variation");
      return v == null || v.isNull() ? null : v.asText();
    }

    boolean realtime() {
      return json != null && "realtime".equals(json.path("mode").asText());
    }

    /**
     * The host-stall stats that apply to check {@code id}: its own (over its graded window), or the
     * run's (a crash or a timeout has no measurement). Null: not a real-time run.
     */
    JsonNode stall(String id) {
      if (json == null) return null;
      JsonNode c = check(id);
      if (c != null && c.hasNonNull("hostStall")) return c.get("hostStall");
      JsonNode r = json.get("hostStall");
      return r == null || r.isNull() ? null : r;
    }

    /**
     * This run's measurement of check {@code id} is discarded: the machine paused while it was graded
     * (HostStalls), or the whole run was starved (the robot loop far too slow, ScenarioMain.loopHealth).
     */
    boolean stalled(String id) {
      if (starved()) return true;
      JsonNode st = stall(id);
      return st != null && st.path("hostStall").asBoolean(false);
    }

    /** Real time: the robot loop ran far too slowly for the run to mean anything. */
    boolean starved() {
      return json != null && json.path("starved").asBoolean(false);
    }

    String loopNote() {
      JsonNode h = json == null ? null : json.get("loopPeriod");
      return h == null ? "?" : "median " + h.path("medianMs").asText() + " ms, "
          + Math.round(h.path("slowShare").asDouble() * 100) + "% over 60 ms";
    }
  }

  /** A check's host-stall summary over the runs behind it (results.json {@code stall}). */
  record Stall(int discardedRuns, double worstGapMs, int gapsOver, double loopWorstGapMs, double phoenixWorstGapMs,
      int starvedRuns) {
    Stall(int discardedRuns, double worstGapMs, int gapsOver, double loopWorstGapMs, double phoenixWorstGapMs) {
      this(discardedRuns, worstGapMs, gapsOver, loopWorstGapMs, phoenixWorstGapMs, 0);
    }

    /** Over {@code runs} (null when none was a real-time run with stall data). */
    static Stall of(Check c, List<Run> runs) {
      Stall s = null;
      for (Run r : runs) {
        JsonNode st = r == null ? null : r.stall(c.id());
        if (st == null && (r == null || !r.starved())) continue;
        Stall one = st == null ? new Stall(1, 0, 0, 0, 0, 1)
            : new Stall(r.stalled(c.id()) ? 1 : 0, st.path("worstGapMs").asDouble(0),
                st.path("gapsOver").asInt(0) + st.path("phoenixGapsOver").asInt(0), st.path("loopWorstGapMs").asDouble(0),
                st.path("phoenixWorstGapMs").asDouble(0), r.starved() ? 1 : 0);
        s = plus(s, one);
      }
      return s;
    }

    static Stall plus(Stall a, Stall b) {
      if (a == null) return b;
      if (b == null) return a;
      return new Stall(a.discardedRuns + b.discardedRuns, Math.max(a.worstGapMs, b.worstGapMs),
          a.gapsOver + b.gapsOver, Math.max(a.loopWorstGapMs, b.loopWorstGapMs),
          Math.max(a.phoenixWorstGapMs, b.phoenixWorstGapMs), a.starvedRuns + b.starvedRuns);
    }

    Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("discardedRuns", discardedRuns);
      m.put("worstGapMs", Math.round(worstGapMs * 10) / 10.0);
      m.put("gapsOver", gapsOver);
      m.put("loopWorstGapMs", Math.round(loopWorstGapMs * 10) / 10.0);
      m.put("phoenixWorstGapMs", Math.round(phoenixWorstGapMs * 10) / 10.0);
      m.put("starvedRuns", starvedRuns);
      m.put("thresholdMs", frccourse.grader.run.HostStalls.THRESHOLD_MS);
      return m;
    }
  }

  /** The outcome of one check on one seed (both runs when rerun). */
  record Outcome(Check check, long seed, String status, Double value, List<Double> runs, Run run,
      String error, String stackTrace, Double simTime, Stall stall, String reason) {
    Outcome(Check check, long seed, String status, Double value, List<Double> runs, Run run,
        String error, String stackTrace, Double simTime) {
      this(check, seed, status, value, runs, run, error, stackTrace, simTime, null, null);
    }

    Outcome with(String status, List<Double> runs, Stall stall, String reason) {
      return new Outcome(check, seed, status, value, runs, run, error, stackTrace, simTime, stall, reason);
    }
  }

  GradeMain(Map<String, String> args) throws IOException {
    this.a = args;
    this.course = Path.of(req("course")).toAbsolutePath();
    this.project = Path.of(args.getOrDefault("project", ".")).toAbsolutePath();
    this.out = Path.of(req("out")).toAbsolutePath();
    this.runsRoot = Path.of(args.getOrDefault("runsDir", project.resolve("build/course/runs").toString()));
    this.yaml = new ChapterYaml(course);
    // for checks that need more than the source tree (chapter 5.2's StudentTests)
    System.setProperty("course.home", course.toString());
    System.setProperty("course.project", project.toString());
    if (args.containsKey("agentJar")) System.setProperty("course.graderJar", args.get("agentJar"));
    if (args.containsKey("nativeDir")) System.setProperty("course.nativeDir", args.get("nativeDir"));
    int cores = Runtime.getRuntime().availableProcessors();
    this.parallel = Integer.parseInt(args.getOrDefault("parallel", String.valueOf(Math.max(1, Math.min(4, cores / 4)))));
    double rate = frccourse.grader.run.TimeWarp.parseRate(
        args.getOrDefault("timewarp", System.getenv(frccourse.grader.run.TimeWarp.RATE_ENV)));
    this.warp = frccourse.grader.run.TimeWarp.setup(rate, course, System.getenv(), System.getProperty("os.name"));
  }

  private String req(String k) {
    String v = a.get(k);
    if (v == null || v.isBlank()) throw new IllegalArgumentException("missing --" + k);
    return v;
  }

  public static void main(String[] argv) throws Exception {
    System.setProperty("java.awt.headless", "true");
    // UTF-8 whatever the JDK's stdout default (Windows' ANSI code page on JDK 17, and on JDK 19+
    // when stdout is a pipe): the init script decodes it as UTF-8 (course-init.gradle)
    System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i + 1 < argv.length; i += 2) {
      if (!argv[i + 1].isEmpty()) m.put(argv[i].replaceFirst("^--", ""), argv[i + 1]);
    }
    GradeMain g = new GradeMain(m);
    int code;
    try {
      code = g.grade();
    } catch (Exception e) {
      Throwable c = e;
      while (c != null && !(c instanceof frccourse.grader.run.TimeWarp.Broken)) c = c.getCause();
      if (c == null) throw e;
      code = g.warpBroken(c.getMessage());
    }
    System.exit(code);
  }

  // ======================================================================= top level

  /**
   * Time dilation broke (TimeWarp self-check): an infrastructure error, never the student's. No
   * results.json; {@code infrastructure-error.txt} in the out folder says why (the workflows fail the
   * job on it), and the exit code is 70.
   */
  int warpBroken(String why) {
    String msg = "INFRASTRUCTURE ERROR: time dilation (x" + frccourse.grader.run.TimeWarp.fmt(warp.rate())
        + ") is broken on this machine, so no result of this grade can be trusted: " + why
        + ". This is not the robot code's fault. Grade in real time (timewarp 1) or fix the runner"
        + " (tools/timewarp/setup.sh).";
    System.out.println("[course] " + msg);
    try {
      Files.createDirectories(out);
      Files.deleteIfExists(out.resolve("results.json"));
      Files.writeString(out.resolve("infrastructure-error.txt"), msg + "\n", StandardCharsets.UTF_8);
    } catch (IOException e) {
      System.out.println("[course] couldn't write infrastructure-error.txt: " + e);
    }
    return 70;
  }

  int grade() throws Exception {
    long start = System.nanoTime();
    if (warp.requested() > 1) {
      System.out.println("[course] time dilation: " + (warp.applied()
          ? "real-time scenarios run at x" + frccourse.grader.run.TimeWarp.fmt(warp.rate()) + " (LD_PRELOAD " + warp.preload() + ")"
          : warp.reason()));
    }
    String chapterId = ChapterYaml.normalizeId(req("chapter"));
    String set = a.getOrDefault("set", "public");
    clearOutputs();
    Files.createDirectories(out);
    Map<String, Object> res = new LinkedHashMap<>();
    res.put("schema", 1);
    res.put("chapter", chapterId);
    res.put("set", set);
    res.put("graderVersion", GraderVersion.VERSION);
    res.put("commit", gitHead());
    Map<String, Object> build = new LinkedHashMap<>();
    build.put("ok", true);
    build.put("message", null);
    res.put("build", build);
    SourceTree src = new SourceTree(project);
    Map<String, Object> contract = new LinkedHashMap<>();
    contract.put("allowedFilesViolations", List.of()); // courseauto checks the PR diff
    contract.put("proFeatures", chapterId.equals("pro") ? List.of() : ProFeatures.scan(src));
    res.put("contract", contract);

    List<Map<String, Object>> checks;
    Object regression = null;
    if (set.equals("robot")) {
      checks = gradeRobotLog(chapterId);
    } else {
      checks = gradeSet(chapterId, set, a.containsKey("seed") ? Long.parseLong(a.get("seed")) : null,
          a.get("scenario"), true, true);
      // -Pregression=false: callers that don't read it (calibration, the hidden set of a student's
      // grade, a prove's start state and wrong solutions) skip the milestone's public scenarios
      if (!a.containsKey("scenario") && !"false".equalsIgnoreCase(a.get("regression"))) {
        regression = regression(chapterId);
      }
    }
    res.put("checks", checks);
    res.put("regression", regression);
    if (a.containsKey("forceMode")) res.put("forceMode", a.get("forceMode"));
    if (!set.equals("robot")) {
      Map<String, Object> hs = new LinkedHashMap<>();
      hs.put("thresholdMs", frccourse.grader.run.HostStalls.THRESHOLD_MS);
      hs.put("realtimeRuns", realtimeRuns.get());
      hs.put("discardedRuns", discardedRuns.get());
      hs.put("worstGapMs", Math.round(worstStallMs * 10) / 10.0);
      hs.put("starvedRuns", starvedRuns.get());
      hs.put("cpus", Runtime.getRuntime().availableProcessors());
      hs.put("cpuMax", cpuMax < 0 ? null : Math.round(cpuMax * 1000) / 1000.0);
      hs.put("cpuMean", cpuMeanRuns == 0 ? null : Math.round(cpuMeanSum / cpuMeanRuns * 1000) / 1000.0);
      hs.put("loadMax", loadMax < 0 ? null : Math.round(loadMax * 1000) / 1000.0);
      res.put("hostStalls", hs);
      // hostStalls' keys are fixed (DESIGN §4): the scenario JVMs' own CPU goes next to it
      Map<String, Object> machine = new LinkedHashMap<>();
      machine.put("parallel", parallel);
      machine.put("jvmCoresMax", jvmCoresMax < 0 ? null : Math.round(jvmCoresMax * 1000) / 1000.0);
      machine.put("jvmCoresMean", jvmCoresRuns == 0 ? null : Math.round(jvmCoresSum / jvmCoresRuns * 1000) / 1000.0);
      res.put("machine", machine);
      Map<String, Object> tw = warp.json();
      synchronized (warpRealRates) {
        tw.put("runs", warpRealRates.size());
        tw.put("realRateMin", warpRealRates.stream().min(Double::compare).map(x -> Math.round(x * 1000) / 1000.0).orElse(null));
        tw.put("realRateMax", warpRealRates.stream().max(Double::compare).map(x -> Math.round(x * 1000) / 1000.0).orElse(null));
      }
      res.put("timewarp", tw);
    }
    res.put("durationSec", Math.round((System.nanoTime() - start) / 1e8) / 10.0);
    Files.writeString(out.resolve("results.json"), JSON.writeValueAsString(res) + "\n", StandardCharsets.UTF_8);
    printSummary(chapterId, set, checks, regression, (double) res.get("durationSec"),
        (List<?>) contract.get("proFeatures"));
    return 0;
  }

  /**
   * Remove what an earlier grade left in the out folder (results.json, graphs/, logs/), so this
   * grade's folder holds only this grade: a local {@code courseGrade} always writes to
   * build/course/results, and an earlier chapter's logs stayed next to the new ones. Only the
   * grader's own outputs: other files there (a caller's gradle.log) stay.
   */
  void clearOutputs() throws IOException {
    Files.deleteIfExists(out.resolve("results.json"));
    for (String dir : new String[] {"graphs", "logs"}) {
      Path d = out.resolve(dir);
      if (!Files.isDirectory(d)) continue;
      try (var walk = Files.walk(d)) {
        for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
      }
    }
  }

  // ======================================================================= a set

  /**
   * Grade one chapter's checks for a set. {@code onlySeed}: hidden {@code -Pseed}. {@code
   * onlyScenario}: courseScenario debugging. {@code withArtifacts}: graphs + logs into out/.
   * {@code primary}: the chapter asked for (not the regression line's milestone): only it follows
   * the prove-only switches {@code --rerun false}, {@code --noRerun <ids>} and {@code --failFast true}.
   */
  List<Map<String, Object>> gradeSet(String chapterId, String set, Long onlySeed, String onlyScenario,
      boolean withArtifacts, boolean primary) throws Exception {
    ChapterYaml.ChapterFile cf = yaml.chapter(chapterId);
    Chapter java = Chapter.load(cf.entry.folder());
    boolean hidden = set.equals("hidden");
    List<Long> seeds = onlySeed != null ? List.of(onlySeed) : hidden ? cf.hiddenSeeds() : List.of(1L);
    if (!hidden && onlySeed != null) seeds = List.of(onlySeed);

    List<Check> todo = new ArrayList<>();
    for (Check c : cf.checks) {
      if (c.kind().equals("pr")) continue;
      if (hidden && !c.hidden()) continue;
      if (onlyScenario != null && !onlyScenario.equals(c.scenario())) continue;
      if (!requestedCheck(chapterId, c)) continue;
      todo.add(c);
    }

    // group scenario checks by (scenario, seed)
    Map<String, List<Check>> byScenario = new LinkedHashMap<>();
    List<Map<String, Object>> results = new ArrayList<>();
    Map<String, List<Outcome>> outcomes = new LinkedHashMap<>();
    for (Check c : todo) {
      if (c.scenario() == null) {
        results.add(contractOnly(c, java, cf, withArtifacts));
        continue;
      }
      if (!java.scenarios().containsKey(c.scenario())) {
        results.add(errorEntry(c, "scenario " + c.scenario() + " isn't defined in frccourse.scenarios."
            + cf.entry.folder() + ".Scenarios", null, null));
        continue;
      }
      byScenario.computeIfAbsent(c.scenario(), k -> new ArrayList<>()).add(c);
    }
    String event = a.get("event");
    List<Task> tasks = new ArrayList<>();
    for (var e : byScenario.entrySet()) {
      for (long seed : seeds) tasks.add(new Task(cf, e.getKey(), seed, hidden, event, e.getValue(), 1));
    }
    // courseScenario on a scenario no check uses (a helper run, e.g. 3.3's characterization runs):
    // run it anyway, no checks, and hand back its log and console output
    if (onlyScenario != null && todo.isEmpty() && java.scenarios().containsKey(onlyScenario)) {
      for (long seed : seeds) tasks.add(new Task(cf, onlyScenario, seed, hidden, event, List.of(), 1));
    }
    // every run of each scenario, again while a check has only runs the machine paused in
    Map<Task, List<Run>> first;
    if (primary && failFast()) {
      // a prove's start state only has to show one ✗: stop at the first (cheap scenarios first)
      first = runUntilFirstFail(tasks, set, results);
      Set<String> ran = new java.util.HashSet<>();
      for (Task t : first.keySet()) for (Check c : t.checks) ran.add(c.id());
      for (Task t : tasks) {
        if (first.containsKey(t)) continue;
        for (Check c : t.checks) if (!ran.contains(c.id()) && !inResults(results, c)) results.add(skipEntry(c, t.seed));
      }
      tasks.removeIf(t -> !first.containsKey(t));
    } else {
      first = runClean(tasks, set, t -> t.checks);
    }

    for (Task t : tasks) {
      List<Run> rl = first.get(t);
      Run r = rl == null || rl.isEmpty() ? null : rl.get(0);
      if (!t.checks.isEmpty() || r == null || !withArtifacts) continue;
      Files.createDirectories(out.resolve("logs"));
      String base = t.scenario + "-s" + t.seed;
      for (String[] f : new String[][] {{"robot.wpilog", base + ".wpilog"}, {"console.log", base + ".console.log"}}) {
        Path src = r.dir.resolve(f[0]);
        if (Files.exists(src)) Files.copy(src, out.resolve("logs").resolve(f[1]), StandardCopyOption.REPLACE_EXISTING);
      }
      System.out.println("[course] " + t.scenario + " ran with no checks" + (r.error() != null ? " (error: " + r.error() + ")" : "")
          + "; its log and console output are in " + out.resolve("logs"));
    }
    // evaluate each check on its first clean run; collect reruns for real-time failures
    List<Task> reruns = new ArrayList<>();
    Map<Task, Map<String, Outcome>> eval = new LinkedHashMap<>();
    Map<Task, List<Check>> rerunChecks = new LinkedHashMap<>();
    for (Task t : tasks) {
      List<Run> rs = first.get(t);
      Map<String, Outcome> m = new LinkedHashMap<>();
      List<Check> again = new ArrayList<>();
      for (Check c : t.checks) {
        Run clean = cleanRun(c, rs);
        Stall st = Stall.of(c, rs);
        Outcome o = clean == null
            ? hostStalled(c, t.seed, rs.get(rs.size() - 1), List.of(), null).with("unsure", List.of(), st, REASON_HOST_STALLED)
            : evaluate(c, t.seed, clean);
        if (clean != null) o = o.with(o.status, o.runs, st, null);
        m.put(c.id(), o);
        if (o.status.equals("fail") && c.kind().equals("realtime") && (!primary || rerunAllowed(c))) again.add(c);
      }
      eval.put(t, m);
      if (!again.isEmpty()) {
        Task r = t.attempt(rs.size() + 1);
        reruns.add(r);
        rerunChecks.put(r, again);
      }
    }
    Map<Task, List<Run>> second = runClean(reruns, set, rerunChecks::get);
    for (Task r : reruns) {
      Task orig = tasks.stream().filter(t -> t.scenario.equals(r.scenario) && t.seed == r.seed).findFirst().orElseThrow();
      Map<String, Outcome> m = eval.get(orig);
      List<Run> rs = second.get(r);
      for (Check c : rerunChecks.get(r)) {
        Outcome o1 = m.get(c.id());
        Stall st = Stall.plus(o1.stall, Stall.of(c, rs));
        Run clean = cleanRun(c, rs);
        if (clean == null) {
          // a ✗ that couldn't be confirmed: every rerun paused
          Outcome u = o1.with("unsure", o1.runs, st, REASON_HOST_STALLED);
          m.put(c.id(), new Outcome(c, u.seed, u.status, u.value, u.runs, u.run, stallMessage(rs.get(rs.size() - 1)),
              null, null, u.stall, u.reason));
          continue;
        }
        Outcome o2 = evaluate(c, r.seed, clean);
        List<Double> runs = new ArrayList<>(o1.runs);
        runs.addAll(o2.runs);
        String status = o2.status.equals("pass") ? "unsure" : o2.status.equals("error") ? "unsure" : "fail";
        Outcome o = o1.with(status, runs, st, status.equals("unsure") ? REASON_DISAGREE : null);
        if (o2.status.equals("error")) {
          // keep the rerun's error: an "unsure" from a crashed rerun must be diagnosable
          o = new Outcome(c, o.seed, o.status, o.value, o.runs, o.run, "rerun error: " + o2.error, o.stackTrace,
              o.simTime, o.stall, o.reason);
          System.out.println("[course] " + c.id() + " seed " + r.seed + " rerun error: " + o2.error
              + (o2.stackTrace == null ? "" : System.lineSeparator() + o2.stackTrace));
        }
        m.put(c.id(), o);
      }
    }
    for (var e : eval.entrySet()) {
      for (Outcome o : e.getValue().values()) outcomes.computeIfAbsent(o.check.id(), k -> new ArrayList<>()).add(o);
    }
    // baseline ("before") runs for graphs
    Map<String, Run> baseline = withArtifacts ? baselineRuns(cf, byScenario.keySet()) : Map.of();
    for (Check c : todo) {
      List<Outcome> os = outcomes.get(c.id());
      if (os == null) continue;
      Outcome worst = os.stream().max(Comparator.comparingInt((Outcome o) -> severity(o.status))
          .thenComparingDouble(o -> badness(c, o.value))).orElseThrow();
      Stall all = null;
      for (Outcome o : os) all = Stall.plus(all, o.stall);
      Map<String, Object> e = entry(cf, worst, withArtifacts, baseline.get(c.scenario()), all);
      if (perSeed()) e.put("perSeed", perSeed(c, os));
      results.add(e);
    }
    // keep chapter.yml order
    List<String> order = cf.checks.stream().map(Check::id).toList();
    results.sort(Comparator.comparingInt(r -> order.indexOf((String) r.get("id"))));
    return results;
  }

  /**
   * {@code --checks a,b} (calibration and variance of a planted wrong solution: only the checks its
   * WRONG.yml says it fails): grade only those checks of the requested chapter, so only their
   * scenarios run. Absent: every check. The regression line's milestone is never filtered.
   */
  boolean requestedCheck(String chapterId, Check c) {
    String only = a.get("checks");
    if (only == null || !chapterId.equals(ChapterYaml.normalizeId(req("chapter")))) return true;
    return List.of(only.split(",")).contains(c.id());
  }

  /**
   * The real-time ✗ rerun is on (the default, and always for a student) unless {@code --rerun
   * false} (a prove's start state: its ✗ are expected) or the check is in {@code --noRerun} (a
   * prove's wrong solution: the checks its WRONG.yml says fail). An unexpected ✗ is still rerun.
   */
  boolean rerunAllowed(Check c) {
    if ("false".equalsIgnoreCase(a.get("rerun"))) return false;
    if (a.containsKey("forceMode")) return false; // forced stepped: deterministic, a rerun says nothing new
    String no = a.get("noRerun");
    return no == null || !List.of(no.split(",")).contains(c.id());
  }

  /**
   * {@code --perSeed true} (the fidelity harness, tools/fidelity.py): every check also lists each
   * seed's outcome, not only its worst one, so a real-time grade and a forced-stepped grade of the
   * same code can be compared seed by seed.
   */
  boolean perSeed() {
    return "true".equalsIgnoreCase(a.get("perSeed"));
  }

  /** One entry per seed: status, value, the run's mode and (forced stepped) its device report. */
  static List<Map<String, Object>> perSeed(Check c, List<Outcome> os) {
    List<Map<String, Object>> l = new ArrayList<>();
    for (Outcome o : os) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("seed", o.seed);
      m.put("status", o.status);
      m.put("value", o.value == null ? null : num(o.value));
      m.put("runs", o.runs.stream().map(GradeMain::num).toList());
      m.put("reason", o.reason);
      m.put("error", o.error);
      JsonNode cj = o.run == null ? null : o.run.check(c.id());
      m.put("pattern", cj != null && cj.hasNonNull("pattern") ? cj.get("pattern").asText() : null);
      m.put("variation", o.run == null ? null : o.run.variation());
      JsonNode j = o.run == null ? null : o.run.json;
      m.put("mode", j == null ? null : j.path("mode").asText(null));
      m.put("fidelity", j == null || !j.hasNonNull("fidelity") ? null : JSON.convertValue(j.get("fidelity"), Map.class));
      l.add(m);
    }
    l.sort(Comparator.comparingLong(m -> (Long) m.get("seed")));
    return l;
  }

  /** {@code --failFast true}: stop the grade at the first ✗ (a prove's start state). */
  boolean failFast() {
    return "true".equalsIgnoreCase(a.get("failFast"));
  }

  static boolean bad(Object status) {
    return "fail".equals(status) || "error".equals(status);
  }

  static boolean inResults(List<Map<String, Object>> results, Check c) {
    return results.stream().anyMatch(r -> c.id().equals(r.get("id")));
  }

  /**
   * failFast: run the tasks a pool-full at a time (stepped and replay scenarios first: they take
   * seconds), and launch no more once a check is ✗ (a source-only ✗ in {@code results} already
   * counts: then no scenario runs at all). Tasks never run are missing from the returned map.
   */
  Map<Task, List<Run>> runUntilFirstFail(List<Task> tasks, String set, List<Map<String, Object>> results)
      throws Exception {
    List<Task> order = new ArrayList<>(tasks);
    Map<Task, Integer> rank = new java.util.HashMap<>();
    for (Task t : order) {
      int r = 1;
      try {
        ScenarioSpec spec = new ScenarioSpec();
        Chapter.load(t.cf.entry.folder()).scenarios().get(t.scenario).build(spec, new Variation(t.seed, t.hidden, t.event));
        r = spec.replayLog() != null || spec.mode() != frccourse.world.World.Mode.REALTIME ? 0 : 1;
      } catch (RuntimeException e) {
        // the run itself will report it
      }
      rank.put(t, r);
    }
    order.sort(Comparator.comparingInt(rank::get));
    Map<Task, List<Run>> res = new LinkedHashMap<>();
    boolean stop = results.stream().anyMatch(r -> bad(r.get("status")));
    for (int i = 0; i < order.size() && !stop; i += parallel) {
      List<Task> batch = order.subList(i, Math.min(order.size(), i + parallel));
      Map<Task, List<Run>> got = runClean(batch, set, t -> t.checks);
      res.putAll(got);
      for (Task t : batch) {
        for (Check c : t.checks) {
          Run clean = cleanRun(c, got.get(t));
          if (clean != null && bad(evaluate(c, t.seed, clean).status)) stop = true;
        }
      }
    }
    if (res.size() < tasks.size()) {
      System.out.println("[course] failFast: stopped at the first ✗; " + (tasks.size() - res.size())
          + " scenario run(s) skipped");
    }
    return res;
  }

  /** A check failFast never ran. */
  Map<String, Object> skipEntry(Check c, long seed) {
    Map<String, Object> e = errorEntry(c, "not run: the grade stopped at the first ✗ (--failFast)", null, null);
    e.put("status", "skip");
    e.put("seed", seed);
    e.put("stackTrace", null);
    return e;
  }

  /** The first run whose measurement of {@code c} the machine didn't pause (null: none). */
  static Run cleanRun(Check c, List<Run> runs) {
    for (Run r : runs) if (r != null && !r.stalled(c.id())) return r;
    return null;
  }

  /** An outcome with no measurement left: every run of it paused. */
  static Outcome hostStalled(Check c, long seed, Run last, List<Double> runs, Double value) {
    return new Outcome(c, seed, "unsure", value, runs, last, stallMessage(last), null, null);
  }

  /** Why every attempt was discarded, for the result's message (the last attempt says). */
  static String stallMessage(Run last) {
    if (last != null && last.starved()) {
      return "the grading machine was too slow for a real-time run in every attempt (robot loop " + last.loopNote()
          + "); this result can't be trusted";
    }
    return "the grading machine paused while this check was graded, in every attempt; this result can't be trusted";
  }

  /**
   * Run each task; then, up to {@link #STALL_ATTEMPTS} runs in all, run it again while one of
   * {@code mustBeClean(task)}'s checks has only runs the machine paused in (host stalls). Returns
   * every run per task, in order.
   */
  Map<Task, List<Run>> runClean(List<Task> tasks, String set, java.util.function.Function<Task, List<Check>> mustBeClean)
      throws Exception {
    Map<Task, List<Run>> res = new LinkedHashMap<>();
    Map<Task, Task> next = new LinkedHashMap<>();
    for (Task t : tasks) {
      res.put(t, new ArrayList<>());
      next.put(t, t);
    }
    for (int i = 0; i < STALL_ATTEMPTS && !next.isEmpty(); i++) {
      Map<Task, Run> got = runAll(new ArrayList<>(next.values()), set);
      Map<Task, Task> again = new LinkedHashMap<>();
      for (var e : next.entrySet()) {
        Task t = e.getKey();
        Run r = got.get(e.getValue());
        List<Run> rs = res.get(t);
        rs.add(r);
        count(t, e.getValue(), r);
        boolean stuck = false;
        for (Check c : mustBeClean.apply(t)) {
          if (cleanRun(c, rs) == null && r != null && r.stalled(c.id())) stuck = true;
        }
        if (stuck && i + 1 < STALL_ATTEMPTS) again.put(t, e.getValue().attempt(e.getValue().attempt + 1));
      }
      next = again;
    }
    return res;
  }

  /** Tally a run for results.json's hostStalls, and say on the console when one is discarded. */
  synchronized void count(Task t, Task attempt, Run r) {
    if (r == null || !r.realtime()) return;
    realtimeRuns.incrementAndGet();
    JsonNode host = r.json.get("host");
    if (host != null && host.isObject()) {
      if (host.path("cpuMax").isNumber()) cpuMax = Math.max(cpuMax, host.get("cpuMax").asDouble());
      if (host.path("loadMax").isNumber()) loadMax = Math.max(loadMax, host.get("loadMax").asDouble());
      if (host.path("cpuMean").isNumber()) {
        cpuMeanSum += host.get("cpuMean").asDouble();
        cpuMeanRuns++;
      }
    }
    if (r.json.path("jvm").path("cores").isNumber()) {
      double c = r.json.get("jvm").get("cores").asDouble();
      jvmCoresMax = Math.max(jvmCoresMax, c);
      jvmCoresSum += c;
      jvmCoresRuns++;
    }
    boolean any = false;
    double worst = 0;
    for (Check c : t.checks) {
      if (r.stalled(c.id())) any = true;
      JsonNode st = r.stall(c.id());
      if (st != null) worst = Math.max(worst, Math.max(st.path("worstGapMs").asDouble(0),
          st.path("phoenixGapsOver").asInt(0) > 0 ? st.path("phoenixWorstGapMs").asDouble(0) : 0));
    }
    JsonNode whole = r.json.get("hostStall");
    if (whole != null && !whole.isNull()) worst = Math.max(worst, whole.path("worstGapMs").asDouble(0));
    String what = r.starved() ? " (the robot loop was starved: " + r.loopNote() + ")" : "";
    if (whole != null && whole.path("stalls").isArray()) {
      JsonNode g = whole.get("stalls").size() > 0 ? whole.get("stalls").get(0) : null;
      if (g != null && g.size() >= 3 && what.isEmpty()) {
        what = " (" + (g.get(2).asText().equals("phoenix") ? "Phoenix sim" : "world physics")
            + (g.size() >= 4 ? ": " + g.get(3).asText() : "") + ")";
      }
    }
    if (any) {
      discardedRuns.incrementAndGet();
      worstStallMs = Math.max(worstStallMs, worst);
      if (r.starved()) {
        starvedRuns.incrementAndGet();
        System.out.printf(Locale.ROOT, "[course] %s seed %d (attempt %d): the machine was too slow for real time%s;"
            + " its measurements are discarded%n", t.scenario, t.seed, attempt.attempt, what);
      } else {
        System.out.printf(Locale.ROOT, "[course] %s seed %d (attempt %d): the machine paused %.0f ms%s while it was"
            + " graded (a host stall, not the robot code); its measurements are discarded%n", t.scenario, t.seed,
            attempt.attempt, worst, what);
      }
    }
  }

  static int severity(String s) {
    return switch (s) {
      case "error" -> 5;
      case "fail" -> 4;
      case "unsure" -> 3;
      case "waiting" -> 2;
      case "skip" -> 1;
      default -> 0;
    };
  }

  /** Larger = further on the wrong side of the limit (to pick the worst seed). */
  static double badness(Check c, Double v) {
    if (v == null) return Double.MAX_VALUE;
    return switch (c.comparator()) {
      case "<=", "<" -> v;
      case ">=", ">" -> -v;
      default -> 0;
    };
  }

  Outcome evaluate(Check c, long seed, Run run) {
    if (run == null) return new Outcome(c, seed, "error", null, List.of(), null, "the run didn't happen", null, null);
    if (run.error() != null) {
      JsonNode st = run.json == null ? null : run.json.get("stackTrace");
      JsonNode sim = run.json == null ? null : run.json.get("simTime");
      return new Outcome(c, seed, "error", null, List.of(), run, run.error(),
          st == null || st.isNull() ? null : st.asText(), sim == null || sim.isNull() ? null : sim.asDouble());
    }
    JsonNode cj = run.check(c.id());
    if (cj == null) return new Outcome(c, seed, "error", null, List.of(), run, "no measurement for " + c.id(), null, null);
    if (cj.hasNonNull("error")) {
      return new Outcome(c, seed, "error", null, List.of(), run, cj.get("error").asText(),
          cj.hasNonNull("stackTrace") ? cj.get("stackTrace").asText() : null, null);
    }
    Double v = cj.hasNonNull("value") ? cj.get("value").asDouble() : null;
    boolean pass = v != null && ChapterYaml.compare(v, c.comparator(), c.limit());
    List<Double> runs = new ArrayList<>();
    if (v != null) runs.add(v);
    return new Outcome(c, seed, pass ? "pass" : "fail", v, runs, run, null, null, null);
  }

  Map<String, Object> entry(ChapterYaml.ChapterFile cf, Outcome o, boolean artifacts, Run before, Stall stall)
      throws IOException {
    Check c = o.check;
    Map<String, Object> e = base(c);
    e.put("status", o.status);
    e.put("hostStall", stall != null && stall.discardedRuns() > 0);
    e.put("stall", stall == null ? null : stall.json());
    e.put("reason", o.status.equals("unsure") ? o.reason : null);
    e.put("value", o.value == null ? null : num(o.value));
    e.put("scenario", c.scenario());
    e.put("seed", o.seed);
    e.put("variation", o.run == null ? null : o.run.variation());
    e.put("runs", o.runs.stream().map(GradeMain::num).toList());
    JsonNode cj = o.run == null ? null : o.run.check(c.id());
    String pattern = cj != null && cj.hasNonNull("pattern") ? cj.get("pattern").asText() : null;
    if (pattern != null && !c.patterns().contains(pattern)) pattern = null;
    boolean bad = !o.status.equals("pass");
    e.put("graph", null);
    e.put("log", null);
    if (artifacts && o.run != null) {
      if (cj != null && cj.hasNonNull("graph")) {
        Path png = out.resolve("graphs").resolve(c.id() + ".png");
        drawGraph(cf, c, o, cj, before == null ? null : before.check(c.id()), png);
        e.put("graph", "graphs/" + c.id() + ".png");
      }
      Path log = o.run.dir.resolve("robot.wpilog");
      if (Files.exists(log)) {
        String name = c.scenario() + "-s" + o.seed + ".wpilog";
        Files.createDirectories(out.resolve("logs"));
        Files.copy(log, out.resolve("logs").resolve(name), StandardCopyOption.REPLACE_EXISTING);
        Path console = o.run.dir.resolve("console.log");
        if (Files.exists(console)) {
          // the scenario JVM's output (Phoenix and robot messages): diagnostics next to the log
          Files.copy(console, out.resolve("logs").resolve(c.scenario() + "-s" + o.seed + ".console.log"),
              StandardCopyOption.REPLACE_EXISTING);
        }
        Path runJson = o.run.dir.resolve("run.json");
        if (Files.exists(runJson)) {
          Files.copy(runJson, out.resolve("logs").resolve(c.scenario() + "-s" + o.seed + ".run.json"),
              StandardCopyOption.REPLACE_EXISTING);
        }
        e.put("log", "logs/" + name);
      }
    }
    e.put("pattern", bad ? pattern : null);
    String note = cj != null && cj.hasNonNull("note") ? cj.get("note").asText() : null;
    if (note != null) notes.put(c.id(), note);
    JsonNode w = cj == null ? null : cj.get("window");
    e.put("window", w != null && w.isArray() ? List.of(w.get(0).asDouble(), w.get(1).asDouble()) : null);
    e.put("simTime", o.simTime);
    e.put("stackTrace", o.status.equals("error") ? (o.stackTrace != null ? o.stackTrace : o.error) : null);
    // The metric's note says what went wrong in this run (which step, which question, which
    // collision): with a ✗ it reaches the student as the message (console and PR checklist)
    if (o.error != null) e.put("message", o.error);
    else if (bad && note != null) e.put("message", note);
    return e;
  }

  Map<String, Object> base(Check c) {
    Map<String, Object> e = new LinkedHashMap<>();
    e.put("id", c.id());
    e.put("task", c.task());
    e.put("kind", c.kind());
    e.put("status", null);
    e.put("value", null);
    e.put("limit", c.limit());
    e.put("comparator", c.comparator());
    e.put("unit", c.unit());
    e.put("hostStall", false);
    e.put("stall", null);
    e.put("reason", null);
    return e;
  }

  Map<String, Object> errorEntry(Check c, String message, String stack, Double simTime) {
    Map<String, Object> e = base(c);
    e.put("status", "error");
    e.put("scenario", c.scenario());
    e.put("seed", null);
    e.put("variation", null);
    e.put("runs", List.of());
    e.put("graph", null);
    e.put("log", null);
    e.put("pattern", null);
    e.put("window", null);
    e.put("simTime", simTime);
    e.put("stackTrace", stack != null ? stack : message);
    e.put("message", message);
    return e;
  }

  Map<String, Object> contractOnly(Check c, Chapter java, ChapterYaml.ChapterFile cf, boolean artifacts) {
    Chapter.ContractCheck plain = java.contracts().get(c.id());
    Chapter.CourseContractCheck withCourse = java.courseContracts().get(c.id());
    Path chapterDir = course.resolve("chapters").resolve(cf.entry.folder());
    Chapter.ContractCheck cc =
        plain != null ? plain : withCourse == null ? null : src -> withCourse.measure(src, chapterDir);
    if (cc == null) {
      return errorEntry(c, "no contract check registered for " + c.id() + " in frccourse.scenarios."
          + cf.entry.folder() + ".Scenarios", null, null);
    }
    try {
      Measurement m = cc.measure(new SourceTree(project));
      Map<String, Object> e = base(c);
      double v = m.value();
      boolean pass = ChapterYaml.compare(v, c.comparator(), c.limit());
      e.put("status", pass ? "pass" : "fail");
      e.put("value", num(v));
      e.put("scenario", null);
      e.put("seed", null);
      e.put("variation", null);
      e.put("runs", List.of(num(v)));
      e.put("graph", null);
      if (artifacts && m.graph() != null) {
        Path png = out.resolve("graphs").resolve(c.id() + ".png");
        drawContractGraph(c, m, pass, png);
        e.put("graph", "graphs/" + c.id() + ".png");
      }
      e.put("log", null);
      e.put("pattern", pass || m.pattern() == null || !c.patterns().contains(m.pattern()) ? null : m.pattern());
      e.put("window", null);
      e.put("simTime", null);
      e.put("stackTrace", null);
      if (m.note() != null) {
        e.put("message", m.note());
        notes.put(c.id(), m.note());
      }
      return e;
    } catch (Throwable t) {
      return errorEntry(c, "contract check failed: " + t, stack(t), null);
    }
  }

  // ======================================================================= running JVMs

  final class Task {
    final ChapterYaml.ChapterFile cf;
    final String scenario;
    final long seed;
    final boolean hidden;
    final String event;
    final List<Check> checks;
    final int attempt;

    Task(ChapterYaml.ChapterFile cf, String scenario, long seed, boolean hidden, String event,
        List<Check> checks, int attempt) {
      this.cf = cf;
      this.scenario = scenario;
      this.seed = seed;
      this.hidden = hidden;
      this.event = event;
      this.checks = checks;
      this.attempt = attempt;
    }

    Task attempt(int n) {
      return new Task(cf, scenario, seed, hidden, event, checks, n);
    }
  }

  /**
   * Run the tasks' scenario JVMs, {@link #parallel} at a time. Side by side (parallel above 1, more
   * than one task) they run in waves with synchronized starts ({@link
   * frccourse.grader.run.StartBarrier}; {@code --startBarrier false}: a plain pool instead).
   */
  Map<Task, Run> runAll(List<Task> tasks, String set) throws Exception {
    Map<Task, Run> res = new LinkedHashMap<>();
    if (tasks.isEmpty()) return res;
    int width = Math.max(1, Math.min(parallel, tasks.size()));
    boolean waves = width > 1 && !"false".equalsIgnoreCase(a.get("startBarrier"));
    ExecutorService pool = Executors.newFixedThreadPool(width);
    try {
      for (int from = 0; from < tasks.size(); from += waves ? width : tasks.size()) {
        List<Task> wave = tasks.subList(from, Math.min(tasks.size(), from + (waves ? width : tasks.size())));
        Barrier b = waves && wave.size() > 1
            ? new Barrier(runsRoot.resolve(".barriers").resolve(java.util.UUID.randomUUID().toString()), wave.size())
            : null;
        Map<Task, Future<Run>> fs = new LinkedHashMap<>();
        int i = 0;
        for (Task t : wave) {
          String dirName = t.cf.entry.folder() + "-" + set + "/" + t.scenario + "-s" + t.seed + (t.attempt > 1 ? "-r" + t.attempt : "");
          String id = "jvm" + i++;
          fs.put(t, pool.submit(() -> launch(t, runsRoot.resolve(dirName), a.get("argfile"), project, b, id)));
        }
        for (var e : fs.entrySet()) res.put(e.getKey(), e.getValue().get());
        if (b != null) deleteTree(b.dir());
      }
    } finally {
      pool.shutdown();
    }
    return res;
  }

  /** A wave's start barrier: its directory and how many JVMs it waits for. */
  record Barrier(Path dir, int parties) {}

  Run launch(Task t, Path dir, String argfile, Path projectDir) {
    return launch(t, dir, argfile, projectDir, null, null);
  }

  Run launch(Task t, Path dir, String argfile, Path projectDir, Barrier barrier, String barrierId) {
    try {
      return launchOnce(t, dir, argfile, projectDir, barrier, barrierId);
    } finally {
      if (barrier != null) frccourse.grader.run.StartBarrier.gone(barrier.dir(), barrierId);
    }
  }

  Run launchOnce(Task t, Path dir, String argfile, Path projectDir, Barrier barrier, String barrierId) {
    try {
      deleteTree(dir);
      Files.createDirectories(dir);
      Path deploy = projectDir.resolve("src/main/deploy");
      if (Files.isDirectory(deploy)) copyTree(deploy, dir.resolve("src/main/deploy"));
      Variation v = new Variation(t.seed, t.hidden, t.event);
      ScenarioSpec spec = new ScenarioSpec();
      Chapter.load(t.cf.entry.folder()).scenarios().get(t.scenario).build(spec, v);
      List<String> cmd = new ArrayList<>();
      cmd.add(Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java").toString());
      cmd.add("@" + argfile);
      if (a.containsKey("agentJar")) cmd.add("-javaagent:" + a.get("agentJar"));
      cmd.add("-Djava.awt.headless=true");
      // forced stepped: the agent serves the given swerve IO from the stepped world (sim/SteppedDrive)
      if ("stepped".equals(a.get("forceMode"))) cmd.add("-Dcourse.steppedDrive=true");
      spec.properties().forEach((k, val) -> cmd.add("-D" + k + "=" + val));
      cmd.add("frccourse.grader.run.ScenarioMain");
      // time dilation: real-time simulations only (stepped and replay runs don't wait on clocks)
      boolean dilate = warp.applied() && spec.mode() == frccourse.world.World.Mode.REALTIME && spec.replayLog() == null;
      if (dilate) cmd.addAll(List.of("--timewarp", frccourse.grader.run.TimeWarp.fmt(warp.rate())));
      cmd.addAll(List.of("--folder", t.cf.entry.folder(), "--scenario", t.scenario, "--seed", String.valueOf(t.seed),
          "--hidden", String.valueOf(t.hidden), "--runDir", dir.toString(), "--timeoutS",
          String.valueOf(spec.timeoutS()),
          "--checks", String.join(",", t.checks.stream().map(Check::id).toList())));
      if (t.event != null) cmd.addAll(List.of("--event", t.event));
      // the fidelity harness: real-time scenarios run stepped, on the course's Talon model
      if (a.containsKey("forceMode")) cmd.addAll(List.of("--forceMode", a.get("forceMode")));
      if (barrier != null) {
        cmd.addAll(List.of("--barrier", barrier.dir().toString(), "--barrierId", barrierId, "--barrierParties",
            String.valueOf(barrier.parties())));
      }
      Path replaySource = null;
      if (spec.replayLog() != null) {
        // the grader's own copy of the log, next to the run (AdvantageKit writes <name>_sim.wpilog)
        Path original = course.resolve("chapters").resolve(t.cf.entry.folder()).resolve(spec.replayLog());
        if (!Files.isRegularFile(original)) {
          return new Run(t.scenario, t.seed, dir, null, "the replay log " + original + " is missing");
        }
        replaySource = dir.resolve("replay-source.wpilog");
        Files.copy(original, replaySource, StandardCopyOption.REPLACE_EXISTING);
        cmd.addAll(List.of("--replaySource", replaySource.toString()));
      }
      ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true)
          .redirectOutput(dir.resolve("console.log").toFile());
      Map<String, String> env = pb.environment();
      env.remove("HALSIM_EXTENSIONS");
      if (replaySource != null) env.put("AKIT_LOG_PATH", replaySource.toString());
      else env.remove("AKIT_LOG_PATH");
      if (dilate) frccourse.grader.run.TimeWarp.apply(env, warp);
      String lib = a.get("nativeDir");
      if (lib != null) {
        if (isWindows()) {
          String key = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
          env.put(key, env.getOrDefault(key, "") + File.pathSeparator + lib);
        } else {
          env.put("LD_LIBRARY_PATH", lib);
          env.put("DYLD_LIBRARY_PATH", lib);
          env.put("DYLD_FALLBACK_LIBRARY_PATH", lib);
        }
      }
      Path rj = dir.resolve("run.json");
      Process p;
      boolean done;
      JsonNode json;
      double secs;
      for (int launch = 1; ; launch++) {
        long t0 = System.nanoTime();
        p = pb.start();
        done = p.waitFor((long) spec.timeoutS() + 30, TimeUnit.SECONDS);
        if (!done) {
          p.destroyForcibly();
          p.waitFor(10, TimeUnit.SECONDS);
        }
        secs = (System.nanoTime() - t0) / 1e9;
        System.out.printf(Locale.ROOT, "[course] %s seed %d%s: %.1f s%n", t.scenario, t.seed,
            t.attempt > 1 ? " (attempt " + t.attempt + ")" : "", secs);
        json = Files.exists(rj) ? JSON.readTree(rj.toFile()) : null;
        // ScenarioMain only exits with 0, 2 or 3; a signal exit (134 = abort, 139 = segfault; negative
        // on Windows) without a result is the native sim libraries crashing, seen in CI as
        // "free(): invalid pointer" right after Phoenix's CAN bus comes up. Launch it again: a crash
        // the student's code causes every time still ends as an error, just a little later.
        boolean nativeCrash = done && json == null && (p.exitValue() >= 128 || p.exitValue() < 0);
        if (!nativeCrash || launch >= 3) break;
        System.out.println("[course] " + t.scenario + " seed " + t.seed + ": the scenario JVM crashed natively (exit "
            + p.exitValue() + "), launching it again. Last output:" + System.lineSeparator()
            + tail(dir.resolve("console.log"), 5));
        Files.copy(dir.resolve("console.log"), dir.resolve("console-crash" + launch + ".log"),
            StandardCopyOption.REPLACE_EXISTING);
      }
      if (dilate) checkWarp(t, dir, json, secs);
      if (json == null) {
        String tail = tail(dir.resolve("console.log"), 40);
        return new Run(t.scenario, t.seed, dir, null,
            (done ? "the scenario JVM exited with code " + p.exitValue() : "the scenario JVM hung and was killed")
                + " without a result. Last output:\n" + tail);
      }
      return new Run(t.scenario, t.seed, dir, json, null);
    } catch (frccourse.grader.run.TimeWarp.Broken e) {
      throw e;
    } catch (Exception e) {
      return new Run(t.scenario, t.seed, dir, null, "couldn't run the scenario: " + e);
    }
  }

  /**
   * A dilated run's self-check (TimeWarp): the probe and the clocks (ScenarioMain, run.json {@code
   * timewarp.ok}) and its real rate (here). Throws {@link frccourse.grader.run.TimeWarp.Broken} when
   * dilation can't be trusted, including a run that never got through its check (it died, hung or
   * couldn't bring the sim up under dilation): the grade stops as an infrastructure error.
   */
  void checkWarp(Task t, Path dir, JsonNode json, double realS) {
    String where = t.scenario + " seed " + t.seed + " (" + dir + ")";
    if (json == null) {
      throw new frccourse.grader.run.TimeWarp.Broken(where + ": the dilated scenario JVM gave no result. Last output:\n"
          + tail(dir.resolve("console.log"), 20));
    }
    JsonNode tw = json.get("timewarp");
    if (tw == null || !tw.path("ok").isBoolean() || !tw.get("ok").asBoolean()) {
      String why = tw == null ? "its self-check never ran" : tw.path("problems").size() > 0 ? tw.get("problems").toString()
          : "its self-check never finished";
      if (json.path("error").isTextual()) why += " (the run: " + json.get("error").asText() + ")";
      throw new frccourse.grader.run.TimeWarp.Broken(where + ": " + why);
    }
    double up = tw.path("jvmUptimeS").asDouble(Double.NaN);
    List<String> p = frccourse.grader.run.TimeWarp.judgeRealRate(warp.rate(), up, realS);
    if (!p.isEmpty()) throw new frccourse.grader.run.TimeWarp.Broken(where + ": " + p);
    if (realS >= frccourse.grader.run.TimeWarp.REAL_RATE_MIN_S && up > 0) {
      synchronized (warpRealRates) {
        warpRealRates.add(up / realS);
      }
    }
  }

  // ======================================================================= baseline, regression, robot

  Map<String, Run> baselineRuns(ChapterYaml.ChapterFile cf, Set<String> scenarios) throws Exception {
    String bArgs = a.get("baselineArgfile");
    String bDir = a.get("baseline");
    if (!cf.baselineGraphs() || bArgs == null || bDir == null) return Map.of();
    Map<String, Run> res = new LinkedHashMap<>();
    for (String s : scenarios) {
      Task t = new Task(cf, s, 1, false, null, cf.checks.stream().filter(c -> s.equals(c.scenario())).toList(), 1);
      res.put(s, launch(t, runsRoot.resolve(cf.entry.folder() + "-baseline/" + s), bArgs, Path.of(bDir)));
    }
    return res;
  }

  Object regression(String chapterId) throws Exception {
    ChapterYaml.OrderEntry m = yaml.latestMilestoneBefore(chapterId);
    if (m == null) return null;
    List<Map<String, Object>> rs = gradeSet(m.id(), "public", null, null, false, false);
    List<String> failed = new ArrayList<>();
    boolean unsure = false;
    for (var r : rs) {
      String st = (String) r.get("status");
      if (st.equals("fail") || st.equals("error")) failed.add((String) r.get("id"));
      if (st.equals("unsure")) unsure = true;
    }
    Map<String, Object> reg = new LinkedHashMap<>();
    reg.put("milestone", m.id());
    reg.put("status", !failed.isEmpty() ? "fail" : unsure ? "unsure" : "pass");
    reg.put("failed", failed);
    return reg;
  }

  List<Map<String, Object>> gradeRobotLog(String chapterId) throws Exception {
    ChapterYaml.ChapterFile cf = yaml.chapter(chapterId);
    Chapter java = Chapter.load(cf.entry.folder());
    WpilogData log = WpilogData.read(req("log"));
    List<Map<String, Object>> out = new ArrayList<>();
    for (Check c : cf.checks) {
      Chapter.RobotLogMetric m = java.robotLogMetrics().get(c.id());
      if (m == null) continue;
      Object limit = c.robotLimit() != null ? c.robotLimit() : c.limit();
      try {
        Measurement r = m.measure(log);
        Map<String, Object> e = base(c);
        e.put("limit", limit);
        boolean pass = ChapterYaml.compare(r.value(), c.comparator(), limit);
        e.put("status", pass ? "pass" : "fail");
        e.put("value", num(r.value()));
        e.put("scenario", null);
        e.put("seed", null);
        e.put("variation", "robot log");
        e.put("runs", List.of(num(r.value())));
        e.put("graph", null);
        e.put("log", null);
        e.put("pattern", null);
        e.put("window", r.window() == null ? null : List.of(r.window()[0], r.window()[1]));
        e.put("simTime", null);
        e.put("stackTrace", null);
        out.add(e);
      } catch (Throwable t) {
        out.add(errorEntry(c, "robot-log check failed: " + t, stack(t), null));
      }
    }
    return out;
  }

  // ======================================================================= graphs

  void drawGraph(ChapterYaml.ChapterFile cf, Check c, Outcome o, JsonNode cj, JsonNode beforeCheck, Path png)
      throws IOException {
    JsonNode g = cj.get("graph");
    GraphRenderer.Spec s = new GraphRenderer.Spec();
    String val = o.value == null ? "no value" : fmt(o.value) + unit(c);
    String sym = switch (c.comparator()) {
      case "<=" -> "≤";
      case ">=" -> "≥";
      default -> c.comparator();
    };
    String lim = sym + " " + (c.limit() instanceof Number n ? fmt(n.doubleValue()) + unit(c) : String.valueOf(c.limit()));
    String mark = switch (o.status) {
      case "pass" -> "PASS";
      case "unsure" -> "UNSURE";
      case "error" -> "ERROR";
      default -> "FAIL";
    };
    s.title = c.id() + "  " + c.title() + "  [" + mark + "]";
    s.subtitle = "measured " + val + " (limit " + lim + ")  ·  scenario " + c.scenario() + ", seed " + o.seed
        + (o.run.variation() == null ? "" : "  ·  " + o.run.variation());
    s.yLabel = g.path("yLabel").asText("");
    if (g.hasNonNull("xLabel")) s.xLabel = g.get("xLabel").asText();
    for (JsonNode sj : g.withArray("series")) s.lines.add(line(sj, false, ""));
    if (beforeCheck != null && beforeCheck.hasNonNull("graph")) {
      for (JsonNode sj : beforeCheck.get("graph").withArray("series")) s.lines.add(line(sj, true, "before: "));
    }
    if (g.path("limitLine").asBoolean(false) && c.limit() instanceof Number n) {
      s.limit = n.doubleValue();
      s.limitLabel = "limit " + lim;
    }
    JsonNode w = cj.get("window");
    if (w != null && w.isArray()) s.window = new double[] {w.get(0).asDouble(), w.get(1).asDouble()};
    GraphRenderer.render(s, png);
  }

  /** A source-only contract check's graph (no run: the series come straight from the Measurement). */
  void drawContractGraph(Check c, Measurement m, boolean pass, Path png) throws IOException {
    Files.createDirectories(png.getParent());
    GraphRenderer.Spec s = new GraphRenderer.Spec();
    double v = m.value();
    String val = Double.isFinite(v) ? fmt(v) + unit(c) : "no value";
    String sym = switch (c.comparator()) {
      case "<=" -> "≤";
      case ">=" -> "≥";
      default -> c.comparator();
    };
    String lim = sym + " " + (c.limit() instanceof Number n ? fmt(n.doubleValue()) + unit(c) : String.valueOf(c.limit()));
    s.title = c.id() + "  " + c.title() + "  [" + (pass ? "PASS" : "FAIL") + "]";
    s.subtitle = "measured " + val + " (limit " + lim + ")  ·  source-only check";
    s.yLabel = m.graph().yLabel();
    for (Graph.Series ser : m.graph().series()) {
      s.lines.add(new GraphRenderer.Line(ser.label(), ser.style().name().toLowerCase(), ser.t(), ser.v(), false));
    }
    if (m.graph().limitLine() && c.limit() instanceof Number n) {
      s.limit = n.doubleValue();
      s.limitLabel = "limit " + lim;
    }
    double[] w = m.window();
    if (w != null) s.window = w;
    GraphRenderer.render(s, png);
  }

  static GraphRenderer.Line line(JsonNode sj, boolean before, String prefix) {
    JsonNode t = sj.get("t"), v = sj.get("v");
    double[] tt = new double[t.size()], vv = new double[v.size()];
    for (int i = 0; i < tt.length; i++) {
      tt[i] = t.get(i).asDouble();
      vv[i] = v.get(i).asDouble();
    }
    return new GraphRenderer.Line(prefix + sj.get("label").asText(), sj.path("style").asText("other"), tt, vv, before);
  }

  static String unit(Check c) {
    if (c.unit() == null) return "";
    return switch (c.unit()) {
      case "deg" -> "°";
      default -> " " + c.unit();
    };
  }

  // ======================================================================= helpers

  /**
   * The console summary: a line per check, and under each ✗ the recognized mistake (the pattern's
   * text) and where to look, as the PR checklist shows them (hints stay in the PR). Texts in the
   * student's language (course.yml), falling back to English and plain characters when the
   * console's character set can't show them.
   */
  void printSummary(String chapter, String set, List<Map<String, Object>> checks, Object regression, double secs,
      List<?> proFeatures) {
    Map<String, Map<?, ?>> meta = new LinkedHashMap<>();
    try {
      for (Object o : ChapterYaml.list(yaml.chapter(chapter).data.get("checks"))) {
        if (o instanceof Map<?, ?> m) meta.put(String.valueOf(m.get("id")), m);
      }
    } catch (IOException e) {
      // only the texts are missing
    }
    String lang = studentLanguage();
    Charset cs = consoleCharset();
    PrintStream o = System.out;
    o.printf(Locale.ROOT, "%n[course] chapter %s, %s set, %.1f s%n", chapter, set, secs);
    for (var c : checks) {
      String id = String.valueOf(c.get("id"));
      String status = String.valueOf(c.get("status"));
      String unit = c.get("unit") == null ? "" : "deg".equals(c.get("unit")) ? "°" : " " + c.get("unit");
      Object v = c.get("value");
      String value;
      if (v != null) {
        value = "value " + v + unit;
      } else if (status.equals("error")) {
        value = "error";
      } else if (REASON_HOST_STALLED.equals(c.get("reason"))) {
        value = "not measured (the machine paused in every run)";
      } else {
        String why = notes.get(id);
        value = "not measured (" + (why != null ? why : "the scenario never reached what this check measures") + ")";
      }
      o.println(console(String.format(Locale.ROOT, "  %-7s %-22s %-22s limit %s %s%s%s", status, id, value,
          c.get("comparator"), c.get("limit"), unit,
          c.get("variation") == null ? "" : "   (" + c.get("variation") + ")"), cs));
      if (Boolean.TRUE.equals(c.get("hostStall")) && c.get("stall") instanceof Map<?, ?> st) {
        o.println(console(String.format(Locale.ROOT, "          %s: the machine paused (%s run(s) discarded, worst"
            + " pause %s ms); not the robot code", REASON_HOST_STALLED.equals(c.get("reason"))
                ? "unsure, every attempt paused" : "re-run", st.get("discardedRuns"),
            Math.max(((Number) st.get("worstGapMs")).doubleValue(), ((Number) st.get("phoenixWorstGapMs")).doubleValue())),
            cs));
      }
      if (!status.equals("fail") && !status.equals("error")) continue;
      Map<?, ?> m = meta.getOrDefault(id, Map.of());
      if (status.equals("error") && c.get("message") != null) {
        o.println(console("          error: " + String.valueOf(c.get("message")).lines().findFirst().orElse(""), cs));
      } else if (v != null && c.get("message") != null) {
        // the metric's note (a value-less ✗ already shows it as "not measured (...)")
        o.println(console("          what happened: " + String.valueOf(c.get("message")), cs));
      }
      Object pattern = c.get("pattern");
      if (pattern != null && m.get("patterns") instanceof Map<?, ?> pm && pm.get(pattern) != null) {
        o.println(console("          known mistake: " + text(pm.get(pattern), lang, cs), cs));
      }
      String where = text(m.get("whereToLook"), lang, cs);
      if (!where.isEmpty() || c.get("window") != null) {
        String win = "";
        if (c.get("window") instanceof List<?> w && w.size() == 2) {
          win = String.format(Locale.ROOT, " (sim time %s-%s s)", fmt(((Number) w.get(0)).doubleValue()),
              fmt(((Number) w.get(1)).doubleValue()));
        }
        o.println(console("          where to look: " + where + win, cs));
      }
    }
    if (proFeatures != null && !proFeatures.isEmpty()) {
      o.println(console("  Phoenix Pro features in a core chapter (the sim grants them, a robot without a"
          + " Pro license doesn't): " + String.join(", ", proFeatures.stream().map(String::valueOf).toList()), cs));
    }
    if (regression != null) o.println("  regression: " + regression);
    if (discardedRuns.get() > 0) {
      o.println(console(String.format(Locale.ROOT, "  host stalls: %d of %d real-time runs discarded (the machine"
          + " paused over %.0f ms; worst %.0f ms) and run again", discardedRuns.get(), realtimeRuns.get(),
          frccourse.grader.run.HostStalls.THRESHOLD_MS, worstStallMs), cs));
    }
    o.println(console("  results: " + out.resolve("results.json"), cs));
    o.println("  graphs and logs: " + out.resolve("graphs") + ", " + out.resolve("logs"));
  }

  /** course.yml's {@code language:} in the student's project (en when absent). */
  String studentLanguage() {
    try {
      for (String l : Files.readAllLines(project.resolve("course.yml"), StandardCharsets.UTF_8)) {
        var mt = java.util.regex.Pattern.compile("^language:\\s*\"?(\\w+)").matcher(l);
        if (mt.find()) return mt.group(1);
      }
    } catch (IOException e) {
      // no course.yml: a course checkout or a test project
    }
    return "en";
  }

  /**
   * The character set the console text ends up in: Gradle decodes this JVM's output and the
   * client re-encodes it in the build JVM's default charset ({@code --consoleCharset}, passed by
   * the init script), so text it can't hold would print as '?'.
   */
  Charset consoleCharset() {
    try {
      return a.containsKey("consoleCharset") ? Charset.forName(a.get("consoleCharset")) : Charset.defaultCharset();
    } catch (RuntimeException e) {
      return Charset.defaultCharset();
    }
  }

  /** A {en, he} text in {@code lang}; English when the console can't show the other. No backticks. */
  static String text(Object t, String lang, Charset cs) {
    if (!(t instanceof Map<?, ?> m)) return t == null ? "" : String.valueOf(t).replace("`", "");
    Object x = m.get(lang);
    if (x == null || !cs.newEncoder().canEncode(String.valueOf(x).replace("`", ""))) x = m.get("en");
    return x == null ? "" : String.valueOf(x).replace("`", "");
  }

  /** Characters the console's charset can't show, replaced by plain ones ("≤" by "<=", ...). */
  static String console(String s, Charset cs) {
    CharsetEncoder enc = cs.newEncoder();
    if (enc.canEncode(s)) return s;
    StringBuilder b = new StringBuilder();
    s.codePoints().forEach(cp -> {
      String ch = new String(Character.toChars(cp));
      if (enc.canEncode(ch)) {
        b.append(ch);
        return;
      }
      b.append(switch (cp) {
        case 0x2212, 0x2010, 0x2011, 0x2013, 0x2014 -> "-";
        case 0x2264 -> "<=";
        case 0x2265 -> ">=";
        case 0x2192 -> "->";
        case 0x2026 -> "...";
        case 0x00D7 -> "x";
        case 0x00B0 -> " deg";
        case 0x2018, 0x2019 -> "'";
        case 0x201C, 0x201D -> "\"";
        case 0x2713 -> "ok";
        case 0x2717 -> "x";
        case 0x00B2 -> "^2";
        case 0x00B7 -> ".";
        case 0x200F, 0x200E, 0x2068, 0x2069, 0x05BE -> "";
        default -> "?";
      });
    });
    return b.toString();
  }

  String gitHead() {
    try {
      Process p = new ProcessBuilder("git", "rev-parse", "HEAD").directory(project.toFile()).redirectErrorStream(true).start();
      String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
      return p.waitFor() == 0 && s.matches("[0-9a-f]{40}") ? s : null;
    } catch (Exception e) {
      return null;
    }
  }

  /** A value for results.json: whole numbers (counts) as integers, others rounded; NaN/inf = null. */
  static Object num(double v) {
    if (!Double.isFinite(v)) return null;
    if (v == Math.rint(v) && Math.abs(v) < 1e15) return (long) v;
    return round(v);
  }

  static double round(double v) {
    if (!Double.isFinite(v)) return v;
    double a = Math.abs(v);
    int digits = a >= 100 ? 2 : a >= 1 ? 4 : 6;
    double f = Math.pow(10, digits);
    return Math.round(v * f) / f;
  }

  static String fmt(double v) {
    if (v == Math.rint(v) && Math.abs(v) < 1e6) return String.format(Locale.ROOT, "%.0f", v);
    double a = Math.abs(v);
    if (a >= 100) return String.format(Locale.ROOT, "%.0f", v);
    if (a >= 10) return String.format(Locale.ROOT, "%.1f", v);
    return String.format(Locale.ROOT, "%.2f", v);
  }

  static boolean isWindows() {
    return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
  }

  static String stack(Throwable t) {
    StringWriter sw = new StringWriter();
    t.printStackTrace(new PrintWriter(sw));
    return sw.toString();
  }

  static String tail(Path f, int n) {
    try {
      List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
      return String.join("\n", lines.subList(Math.max(0, lines.size() - n), lines.size()));
    } catch (IOException e) {
      return "(no output)";
    }
  }

  static void deleteTree(Path p) throws IOException {
    if (!Files.exists(p)) return;
    try (Stream<Path> s = Files.walk(p)) {
      for (Path x : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(x);
    }
  }

  static void copyTree(Path from, Path to) throws IOException {
    try (Stream<Path> s = Files.walk(from)) {
      for (Path x : s.toList()) {
        Path d = to.resolve(from.relativize(x).toString());
        if (Files.isDirectory(x)) Files.createDirectories(d);
        else Files.copy(x, d, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  @SuppressWarnings("unused")
  private static Set<String> unique(List<String> l) {
    return new LinkedHashSet<>(l);
  }
}
