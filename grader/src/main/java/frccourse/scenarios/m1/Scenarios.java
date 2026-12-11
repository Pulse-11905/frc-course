package frccourse.scenarios.m1;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.grader.log.WpilogData;
import frccourse.scenarios.ch1_2.ArmMoves;
import frccourse.scenarios.ch1_2.ArmMoves.Segment;
import frccourse.world.RobotSpec;
import java.util.ArrayList;
import java.util.List;

/**
 * Milestone M1 (arm and elevator self-test). One scenario, {@code selftest}, with every world
 * feature the course has taught so far: random boot (1.4) and the as-built arm (1.5); no faults.
 * The driver's View (Back) button starts the student's self-test, which logs its progress as {@code
 * SelfTest/Step}: {@code home}, {@code elevator}, {@code arm}, {@code moves}, {@code sysid}, {@code
 * done} (fixed names: each check finds its part of the run by them).
 *
 * <ul>
 *   <li>M1.1-complete: seconds from the press until {@code done}. Only steps logged after the
 *       press count (every check): a {@code done} logged earlier, at boot, or less than {@value
 *       #MIN_RUN_S} s after the press, is a step name logged while the command was built, not a
 *       step that ran (pattern logged-early; it once read as a pass of -4.33 s).
 *   <li>M1.1-elevator: in the {@code elevator} step, how close the true height comes to {@code
 *       Elevator/GoalMeters} in each move (worst move): a mis-homed elevator misses every goal by
 *       its homing error.
 *   <li>M1.1-arm: in the {@code moves} step, the true angle against {@code Arm/SetpointDegrees}
 *       (chapter 1.2's tracking metric, moves found from {@code Arm/GoalDegrees}).
 *   <li>M1.1-sysid: in the {@code sysid} step, how many of the four SysId tests drove the arm
 *       (chapter 1.5's metric).
 *   <li>M1.1-safe: seconds after the press with the carriage below robot-spec's line (0.25 m)
 *       while the arm is above 30°: the collision rule of chapter 2.4's world, measured on the
 *       truth (not enforced: see {@link #safe}). A safe order deploys the arm (below 30°) before
 *       the carriage goes below the line or homes, and stows it only with the carriage high.
 * </ul>
 *
 * Robot mode ({@code -Pset=robot}, the "Robot run" issue): the same four from the robot's own log,
 * with no truth (the robot's own readings instead), against chapter.yml's {@code robotLimit}s.
 * Hidden variations: every seed boots the arm and the elevator somewhere else.
 */
public final class Scenarios implements ChapterScenarios {
  static final String STEP = "SelfTest/Step";
  static final String HEIGHT = "Elevator/HeightMeters";

  @Override
  public void define(Chapter c) {
    c.scenario(
        "selftest",
        (s, v) ->
            s.realtime()
                .timeoutS(120)
                .world(w -> w.gamePieces(false).randomBoot(true).asBuiltArm(true).recordSeconds(80, 2))
                .script(ds -> ds.enable().waitS(0.5).mark("start").press(Xbox.BACK)
                    // ends once the self-test is done and nothing moves any more; a slow or stuck
                    // self-test still runs to where the old fixed 40 s wait ended (DONE_CAP_S)
                    .deadline(DONE_CAP_S)
                    .waitUntilLogged("done", STEP, "done"::equals, MIN_RUN_S, DONE_CAP_S)
                    .waitS(AFTER_DONE_S)
                    .waitUntil("settled", settled(SETTLED_S), DONE_CAP_S)
                    .mark("end")));

    c.metric("M1.1-complete", Scenarios::complete);
    c.metric("M1.1-elevator", Scenarios::elevator);
    c.metric("M1.1-arm", Scenarios::arm);
    c.metric("M1.1-sysid", Scenarios::sysid);
    c.metric("M1.1-safe", Scenarios::safe);

    c.robotLog("M1.1-complete", Scenarios::robotComplete);
    c.robotLog("M1.1-elevator", Scenarios::robotElevator);
    c.robotLog("M1.1-arm", Scenarios::robotArm);
    c.robotLog("M1.1-sysid", Scenarios::robotSysid);
    c.robotLog("M1.1-safe", Scenarios::robotSafe);
  }

  // ---------------------------------------------------------------- steps

  /** When each step started and ended (seconds since enable), from {@code SelfTest/Step}. */
  record Window(double fromS, double toS) {}

  static Window step(List<RunContext.Text> steps, String name, double endS) {
    for (int i = 0; i < steps.size(); i++) {
      if (name.equals(steps.get(i).value())) {
        double to = i + 1 < steps.size() ? steps.get(i + 1).t() : endS;
        return new Window(steps.get(i).t(), to);
      }
    }
    return null;
  }

  static Graph overview(RunContext run, String title) {
    double end = run.markS("end");
    Graph g =
        new Graph(title, "angle (deg / 100), height (m)")
            .add(run.truth(HEIGHT, 0, end, 0.01).map("World/Elevator/HeightMeters", x -> x), Graph.Style.TRUTH)
            .add(run.truth(ArmMoves.ANGLE, 0, end, 0.01).map("World/Arm/AngleDegrees / 100", x -> x / 100), Graph.Style.MEASURED);
    List<RunContext.Text> steps = run.loggedText(STEP);
    for (int i = 0; i < steps.size(); i++) {
      double a = steps.get(i).t(), b = i + 1 < steps.size() ? steps.get(i + 1).t() : end;
      g.add(new TimeSeries("SelfTest/Step: " + steps.get(i).value(), new double[] {a, Math.max(a + 0.05, b)}, new double[] {-0.1 - 0.05 * (i % 2), -0.1 - 0.05 * (i % 2)}), Graph.Style.SETPOINT);
    }
    return g;
  }

  /**
   * The run ends {@value #AFTER_DONE_S} s after {@code SelfTest/Step} becomes {@code done} (logged at
   * least {@value #MIN_RUN_S} s after Back, as the checks count it), once the arm and the carriage
   * have also been still for {@value #SETTLED_S} s (whatever the robot does after its self-test still
   * counts for M1.1-safe), and {@value #DONE_CAP_S} s after Back at the latest: the old fixed length,
   * so a self-test that never says done, or says it late, is measured exactly as before.
   */
  static final double AFTER_DONE_S = 1.5;

  static final double SETTLED_S = 0.5;
  static final double DONE_CAP_S = 40;

  /** Still: the arm within 0.5° and the carriage within 5 mm over the last {@code forS} seconds (truth). */
  static java.util.function.Predicate<frccourse.world.World> settled(double forS) {
    java.util.ArrayDeque<double[]> samples = new java.util.ArrayDeque<>();
    return w -> {
      double t = System.nanoTime() / 1e9;
      if (!samples.isEmpty() && t - samples.peekLast()[0] < 0.01) return false;
      samples.addLast(new double[] {t, w.arm().angleDeg(), w.elevator().heightM()});
      while (t - samples.peekFirst()[0] > forS) samples.removeFirst();
      if (t - samples.peekFirst()[0] < forS - 0.02) return false;
      double aLo = Double.MAX_VALUE, aHi = -Double.MAX_VALUE, hLo = Double.MAX_VALUE, hHi = -Double.MAX_VALUE;
      for (double[] x : samples) {
        aLo = Math.min(aLo, x[1]);
        aHi = Math.max(aHi, x[1]);
        hLo = Math.min(hLo, x[2]);
        hHi = Math.max(hHi, x[2]);
      }
      return aHi - aLo < 0.5 && hHi - hLo < 0.005;
    };
  }

  /** No self-test is done this soon after Back (homing alone takes longer): seconds. */
  static final double MIN_RUN_S = 1.0;

  /**
   * The steps this run's self-test logged: from the Back press on. A step name logged earlier (at
   * boot, while the command was being built) is not a step that ran.
   */
  static List<RunContext.Text> steps(RunContext run) {
    double press = run.markS("start");
    return run.loggedText(STEP).stream().filter(t -> t.t() >= press).toList();
  }

  static Measurement complete(RunContext run) {
    double start = run.markS("start");
    List<RunContext.Text> all = run.loggedText(STEP);
    List<RunContext.Text> steps = steps(run);
    Window done = step(steps, "done", run.endS());
    Graph g = overview(run, "The self-test: steps, the elevator's true height, the arm's true angle");
    if (done == null || done.fromS() - start < MIN_RUN_S) {
      Measurement m = Measurement.of(Double.POSITIVE_INFINITY).graph(g).window(start, run.markS("end"));
      RunContext.Text early = null;
      for (RunContext.Text t : all) if (t.t() < start && "done".equals(t.value())) early = t;
      if (early != null || done != null) {
        double at = early != null ? early.t() : done.fromS();
        return m.pattern("logged-early").note(String.format(java.util.Locale.ROOT,
            "SelfTest/Step said done at %.2f s, %s Back was pressed at %.2f s", at,
            early != null ? "before" : "too soon after", start));
      }
      if (steps.isEmpty()) return m.pattern("never-started").note("SelfTest/Step was never logged after Back");
      return m.pattern("stuck").note("last step: " + steps.get(steps.size() - 1).value());
    }
    return Measurement.of(done.fromS() - start).graph(g).window(start, done.fromS());
  }

  /** Goal segments of a logged goal key inside a window: {target, from, to}. */
  static List<double[]> goalSegments(TimeSeries goal, Window w) {
    List<double[]> out = new ArrayList<>();
    if (goal == null) return out;
    double cur = Double.NaN, from = w.fromS();
    for (int i = 0; i < goal.t().length; i++) {
      double t = goal.t()[i];
      if (t < w.fromS() || t > w.toS()) continue;
      double g = goal.v()[i];
      if (Double.isNaN(cur)) {
        cur = g;
        from = t;
      } else if (Math.abs(g - cur) > 1e-6) {
        out.add(new double[] {cur, from, t});
        cur = g;
        from = t;
      }
    }
    if (!Double.isNaN(cur)) out.add(new double[] {cur, from, w.toS()});
    return out;
  }

  static Measurement elevator(RunContext run) {
    Window w = step(steps(run), "elevator", run.endS());
    double end = run.markS("end");
    Graph g = new Graph("The self-test's elevator step: true height vs goal", "height (m)")
        .add(run.truth(HEIGHT, 0, end, 0.005), Graph.Style.TRUTH);
    TimeSeries goal = run.logged("Elevator/GoalMeters");
    if (goal != null) g.add(goal.window(0, end), Graph.Style.SETPOINT);
    TimeSeries homed = run.logged("Elevator/Homed");
    if (homed != null) g.add(homed.map("Elevator/Homed (x0.1 m)", x -> x * 0.1).window(0, end), Graph.Style.OTHER);
    boolean everHomed = homed != null && homed.max() > 0.5;
    if (w == null) {
      Measurement m = Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("no `elevator` step");
      return everHomed ? m : m.pattern("not-homed");
    }
    double worst = Double.POSITIVE_INFINITY, at = w.fromS();
    List<double[]> segs = goalSegments(goal, w);
    // a refused move never changes the goal: count the moves that really ran
    List<double[]> moves = new ArrayList<>();
    for (double[] s : segs) if (s[2] - s[1] > 0.1 && s[0] > 0.05) moves.add(s);
    if (!moves.isEmpty()) {
      worst = 0;
      for (double[] s : moves) {
        double target = s[0];
        double e = run.truth(HEIGHT, s[1], s[2], 0.002).map("e", x -> Math.abs(x - target)).min();
        if (e > worst) {
          worst = e;
          at = s[2];
        }
      }
    }
    Measurement m = Measurement.of(worst).graph(g).window(w.fromS(), w.toS());
    if (!Double.isFinite(worst)) m.note("no elevator move ran in the `elevator` step");
    if (!everHomed) m.pattern("not-homed");
    return m;
  }

  static Measurement arm(RunContext run) {
    Window w = step(steps(run), "moves", run.endS());
    if (w == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).graph(overview(run, "The self-test")).pattern("no-moves").note("no `moves` step");
    }
    List<Segment> segs = new ArrayList<>();
    int i = 0;
    for (double[] s : goalSegments(run.logged("Arm/GoalDegrees"), w)) segs.add(new Segment(i++, s[0], s[1], s[2]));
    Graph g = ArmMoves.angleGraph(run, "The self-test's move set: true angle vs the profile setpoint", segs);
    double[] e = segs.isEmpty() ? null : ArmMoves.tracking(run, segs, 1.0, run.loggedChanges("Arm/SetpointDegrees"), 0.04);
    if (e == null) return Measurement.of(Double.POSITIVE_INFINITY).graph(g).pattern("no-moves").note("no arm move in the `moves` step, or Arm/SetpointDegrees isn't logged");
    return Measurement.of(e[0]).graph(g).window(Math.max(w.fromS(), e[1] - 0.6), e[1] + 0.6);
  }

  // ---------------------------------------------------------------- superstructure safety

  /** Truth is checked this often (seconds); also the weight of each unsafe sample. */
  static final double SAFE_DT = 0.005;

  /** The world's collision rule (robot-spec superstructure): the carriage low with the arm up. */
  static boolean unsafe(RobotSpec.Superstructure ss, double heightM, double armDeg) {
    return heightM < ss.elevatorMinHeightWithArmStowedM() - 1e-3 && armDeg >= ss.armDeployedBelowDeg() - 1e-6;
  }

  /** The self-test step running at {@code t}, or "-" before the first. */
  static String stepAt(List<RunContext.Text> steps, double t) {
    String at = "-";
    for (RunContext.Text st : steps) if (st.t() <= t) at = st.value();
    return at;
  }

  /**
   * Seconds after the press in which the carriage was below the line (robot-spec superstructure:
   * 0.25 m) while the arm was above 30°, on the truth: on the real robot they collide there, and
   * homing with the arm up drives the carriage down onto the arm. The rule is the world's own
   * ({@code collisions}, chapter 2.4), measured here instead of enforced: enforced, one unsafe step
   * stalls the homing or the next stow, and every later check would depend on where the random boot
   * left the carriage. The M1 seeds all boot the carriage above the line.
   */
  static Measurement safe(RunContext run) {
    RobotSpec.Superstructure ss = run.world().spec().superstructure();
    double start = run.markS("start"), end = run.markS("end");
    TimeSeries h = run.truth(HEIGHT, start, end, SAFE_DT), a = run.truth(ArmMoves.ANGLE, start, end, SAFE_DT);
    double line = ss.elevatorMinHeightWithArmStowedM();
    Graph g =
        new Graph("The self-test: the carriage against the line, the arm against 30°", "height (m), angle (deg / 100)")
            .add(h.map("World/Elevator/HeightMeters", x -> x), Graph.Style.TRUTH)
            .add(a.map("World/Arm/AngleDegrees / 100", x -> x / 100), Graph.Style.MEASURED)
            .add(new TimeSeries("the carriage's line (m)", new double[] {start, end}, new double[] {line, line}), Graph.Style.SETPOINT)
            .add(new TimeSeries("the arm's 30° / 100", new double[] {start, end}, new double[] {ss.armDeployedBelowDeg() / 100, ss.armDeployedBelowDeg() / 100}), Graph.Style.OTHER);
    double total = 0, first = Double.NaN, firstH = 0, firstA = 0;
    int n = Math.min(h.t().length, a.t().length);
    for (int i = 0; i < n; i++) {
      if (!unsafe(ss, h.v()[i], a.v()[i])) continue;
      total += SAFE_DT;
      if (Double.isNaN(first)) {
        first = h.t()[i];
        firstH = h.v()[i];
        firstA = a.v()[i];
      }
    }
    Measurement m = Measurement.of(total).graph(g);
    if (Double.isNaN(first)) return m.window(start, end);
    return m.window(first - 1.0, first + 1.0)
        .pattern("unsafe-order")
        .note(String.format(java.util.Locale.ROOT,
            "at %.2f s (step %s) the carriage was at %.2f m with the arm at %.0f°", first,
            stepAt(steps(run), first), firstH, firstA));
  }

  static Measurement sysid(RunContext run) {
    Window w = step(steps(run), "sysid", run.endS());
    Graph g = overview(run, "The self-test: steps, the elevator's true height, the arm's true angle");
    if (w == null) return Measurement.of(0).graph(g).pattern("no-sysid").note("no `sysid` step");
    double[] r = frccourse.scenarios.ch1_5.Scenarios.sysidCount(run, w.fromS(), w.toS());
    Measurement m = Measurement.of(r[0]).graph(g).window(w.fromS(), w.toS());
    if (r[0] == 0) m.pattern("no-sysid");
    return m;
  }

  // ---------------------------------------------------------------- robot mode (own log, no truth)

  record RobotStep(String name, long fromUs, long toUs) {}

  static List<RobotStep> robotSteps(WpilogData log) {
    List<WpilogData.Text> t = log.texts(STEP);
    List<Long> loops = log.loopTimes();
    long end = loops.isEmpty() ? Long.MAX_VALUE : loops.get(loops.size() - 1);
    List<RobotStep> out = new ArrayList<>();
    for (int i = 0; i < t.size(); i++) {
      out.add(new RobotStep(t.get(i).value(), t.get(i).t(), i + 1 < t.size() ? t.get(i + 1).t() : end));
    }
    return out;
  }

  static RobotStep robotStep(WpilogData log, String name) {
    for (RobotStep s : robotSteps(log)) if (s.name().equals(name)) return s;
    return null;
  }

  static WpilogData.Series series(WpilogData log, String key) {
    String n = log.resolve(key);
    return n == null ? null : log.get(n);
  }

  static Measurement robotComplete(WpilogData log) {
    List<RobotStep> steps = robotSteps(log);
    RobotStep done = robotStep(log, "done");
    if (steps.isEmpty()) return Measurement.of(Double.POSITIVE_INFINITY).pattern("never-started");
    if (done == null) return Measurement.of(Double.POSITIVE_INFINITY).pattern("stuck").note("last step: " + steps.get(steps.size() - 1).name());
    double s = (done.fromUs() - steps.get(0).fromUs()) / 1e6;
    // every step logged at once (while the command was built): nothing ran
    if (s < MIN_RUN_S) return Measurement.of(Double.POSITIVE_INFINITY).pattern("logged-early").note("SelfTest/Step said done " + s + " s after its first step");
    return Measurement.of(s);
  }

  static Measurement robotElevator(WpilogData log) {
    RobotStep s = robotStep(log, "elevator");
    WpilogData.Series h = series(log, HEIGHT), goal = series(log, "Elevator/GoalMeters");
    if (s == null || h == null || goal == null) return Measurement.of(Double.POSITIVE_INFINITY).pattern("not-homed");
    double worst = Double.POSITIVE_INFINITY;
    double cur = Double.NaN;
    long from = s.fromUs();
    List<long[]> ends = new ArrayList<>();
    List<Double> targets = new ArrayList<>();
    for (long t : log.loopTimes()) {
      if (t < s.fromUs() || t > s.toUs()) continue;
      double g = goal.at(t);
      if (Double.isNaN(cur)) {
        cur = g;
        from = t;
      } else if (Math.abs(g - cur) > 1e-6) {
        ends.add(new long[] {from, t});
        targets.add(cur);
        cur = g;
        from = t;
      }
    }
    if (!Double.isNaN(cur)) {
      ends.add(new long[] {from, s.toUs()});
      targets.add(cur);
    }
    for (int i = 0; i < ends.size(); i++) {
      if (targets.get(i) <= 0.05 || ends.get(i)[1] - ends.get(i)[0] < 100_000) continue;
      double closest = Double.POSITIVE_INFINITY;
      for (long t : log.loopTimes()) {
        if (t >= ends.get(i)[0] && t <= ends.get(i)[1]) closest = Math.min(closest, Math.abs(h.at(t) - targets.get(i)));
      }
      worst = Double.isFinite(worst) ? Math.max(worst, closest) : closest;
    }
    return Measurement.of(worst);
  }

  static Measurement robotArm(WpilogData log) {
    RobotStep s = robotStep(log, "moves");
    WpilogData.Series pos = series(log, "Arm/PositionDegrees"), sp = series(log, "Arm/SetpointDegrees");
    if (s == null || pos == null || sp == null) return Measurement.of(Double.POSITIVE_INFINITY).pattern("no-moves");
    // the robot's own reading against the profile, one loop later (the reading is 20 ms behind)
    double worst = 0;
    List<Long> loops = log.loopTimes();
    for (int i = 1; i < loops.size(); i++) {
      long t = loops.get(i);
      if (t < s.fromUs() + 100_000 || t > s.toUs()) continue;
      double e = Math.min(Math.abs(pos.at(t) - sp.at(t)), Math.abs(pos.at(t) - sp.at(loops.get(i - 1))));
      if (!Double.isNaN(e)) worst = Math.max(worst, e);
    }
    return Measurement.of(worst);
  }

  /**
   * Robot mode: seconds (robot loops) in which the robot's own readings broke the rule: homed, the
   * carriage below the line with the arm above 30°; or not homed yet, driving the carriage down
   * (homing) with the arm above 30° (it stalls on the arm, and homes at the wrong height).
   */
  static Measurement robotSafe(WpilogData log) {
    RobotSpec.Superstructure ss = RobotSpec.course().superstructure();
    WpilogData.Series h = series(log, HEIGHT), arm = series(log, "Arm/PositionDegrees"),
        homed = series(log, "Elevator/Homed"), volts = series(log, "Elevator/Leader/AppliedVolts");
    List<RobotStep> steps = robotSteps(log);
    if (h == null || arm == null || homed == null || steps.isEmpty()) return Measurement.of(Double.POSITIVE_INFINITY);
    List<Long> loops = log.loopTimes();
    double total = 0;
    for (int i = 1; i < loops.size(); i++) {
      long t = loops.get(i);
      if (t < steps.get(0).fromUs()) continue;
      double a = arm.at(t);
      if (Double.isNaN(a) || a < ss.armDeployedBelowDeg()) continue;
      boolean isHomed = homed.at(t) > 0.5;
      boolean bad = isHomed ? unsafe(ss, h.at(t), a) : volts != null && volts.at(t) < -0.3;
      if (bad) total += (t - loops.get(i - 1)) / 1e6;
    }
    Measurement m = Measurement.of(total);
    return total > 0 ? m.pattern("unsafe-order") : m;
  }

  static Measurement robotSysid(WpilogData log) {
    RobotStep s = robotStep(log, "sysid");
    WpilogData.Series pos = series(log, "Arm/PositionDegrees");
    if (s == null || pos == null) return Measurement.of(0).pattern("no-sysid");
    List<WpilogData.Text> states = log.texts("Arm/SysIdState");
    String[] names = {"quasistatic-forward", "quasistatic-reverse", "dynamic-forward", "dynamic-reverse"};
    int count = 0;
    for (String n : names) {
      double dir = n.endsWith("forward") ? 1 : -1;
      boolean ok = false;
      for (int i = 0; i < states.size(); i++) {
        if (!n.equals(states.get(i).value())) continue;
        long a = states.get(i).t(), b = i + 1 < states.size() ? states.get(i + 1).t() : s.toUs();
        if (b < s.fromUs() || a > s.toUs()) continue;
        double first = Double.NaN, best = 0;
        for (long t : log.loopTimes()) {
          if (t < a || t > b) continue;
          double p = pos.at(t);
          if (Double.isNaN(first)) first = p;
          best = Math.max(best, dir * (p - first));
        }
        if (best > 30) ok = true;
      }
      if (ok) count++;
    }
    return Measurement.of(count);
  }
}
