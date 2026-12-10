package frccourse.scenarios.ch1_5;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.SourceTree;
import frccourse.grader.api.Variation;
import frccourse.grader.api.Xbox;
import frccourse.scenarios.ch1_2.ArmMoves;
import frccourse.scenarios.ch1_2.ArmMoves.Segment;
import frccourse.scenarios.ch1_2.ArmMoves.Target;
import frccourse.world.ArmTruth;
import frccourse.world.RobotSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Chapter 1.5 (Characterize and tune). The world's <b>as-built arm</b> starts here ({@code
 * asBuiltArm(true)}: robot-spec {@code arm.asBuilt}, heavier and stiffer than the spec's CAD
 * numbers), so gains worked out from the spec are guesses. All real time; no random boot (the
 * moves start from the stowed stop, as in 1.2), no game pieces.
 *
 * <ul>
 *   <li>{@code sysid}: operator View (Back) runs the given {@code ArmSysId.all()} (the four tests). Check
 *       1.5.2-sysid (how many of the four tests moved the arm through its range on the routine's
 *       voltage). Its log is what students fit in the SysId tool.
 *   <li>{@code moves}: off the stowed stop to 45° (not graded), then six goTo moves 2 s apart (B
 *       45°, X 20°, LB 75°, Y stow; no deploy, so the given auto-stow stays out of it). Checks 1.5.2-gains (Slot 0 read back from the Talon
 *       against the arm's true feedforward) and 1.5.3-tracking (where the arm ends each move:
 *       true angle vs the goal; the hidden sets always include 20°).
 *   <li>1.5.3-tuning-off: source only ({@code Constants.tuningMode}).
 *   <li>1.5.3-io-names: source only: {@code ArmIO} declares {@code setVoltage(double)}, {@code
 *       setPid(double, double)} and {@code setMotionMagic(double, double)}, the names the page
 *       gives. Chapter 2.1's given {@code ArmIOMotorIO} implements (and {@code @Override}s) them, so
 *       other names would stop it compiling there.
 * </ul>
 *
 * Hidden variations: the order of the moves.
 */
public final class Scenarios implements ChapterScenarios {
  /** The feedforward is compared at steady speeds up to this (arm rotations per second). */
  static final double FF_MAX_RPS = 0.5;

  static final String VOLTS = "Arm/MotorVolts";

  /** The sysid scenario: View (Back), then long enough for all four tests and the stows between them. */
  public static DsScript sysidScript(DsScript ds) {
    return ds.enable()
        .waitS(0.5)
        .mark("sysid")
        .hold(Xbox.OPERATOR, Xbox.BACK)
        .waitS(0.1)
        .release(Xbox.OPERATOR, Xbox.BACK)
        .waitS(26.0)
        .mark("end");
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "sysid",
        (s, v) ->
            s.realtime()
                .timeoutS(80)
                .world(w -> w.gamePieces(false).asBuiltArm(true))
                .script(Scenarios::sysidScript));

    c.scenario(
        "moves",
        (s, v) -> {
          List<Target> seq =
              ArmMoves.sequence(
                  v,
                  List.of(ArmMoves.HOLD, ArmMoves.LOW, ArmMoves.HIGH, ArmMoves.STOW, ArmMoves.LOW, ArmMoves.HIGH),
                  ArmMoves.NO_DEPLOY,
                  6,
                  "moves");
          List<Target> moves = withLow(seq, v);
          s.realtime()
              .world(w -> w.gamePieces(false).asBuiltArm(true))
              .script(
                  ds -> {
                    // off the stowed hard stop first (not graded): leaving a stop the arm is
                    // pressed into by gravity sticks for a moment, whatever the gains
                    ds.enable().waitS(0.6).world("read Slot 0", ArmFeedforward::recordSlot0);
                    ds.press(Xbox.B).waitS(1.9);
                    ArmMoves.run(ds, "move", moves, 2.0);
                  });
        });

    c.metric("1.5.2-sysid", Scenarios::sysid);
    c.metric("1.5.2-gains", Scenarios::gains);
    c.metric("1.5.3-tracking", Scenarios::tracking);
    c.contract("1.5.3-tuning-off", Scenarios::tuningOff);
    c.contract("1.5.3-io-names", Scenarios::ioNames);
  }

  /**
   * The hidden move set always includes 20° (X), where gravity pulls hardest of the targets: a
   * set of only 75° and 105° moves can't tell measured gains from guessed ones. Returns {@code
   * seq} itself when it has 20° already (the public set does).
   */
  static List<Target> withLow(List<Target> seq, Variation v) {
    if (seq.contains(ArmMoves.LOW)) return seq;
    List<Target> out = new ArrayList<>(seq);
    out.set(2, ArmMoves.LOW); // its neighbours aren't 20°: the set had none
    v.note("the third move made X 20°");
    return out;
  }

  // ---------------------------------------------------------------- SysId

  /** A SysId test as the log shows it: its state name and when it ran (s since enable). */
  public record Test(String state, double fromS, double toS) {}

  /** The SysId tests in the log ({@code Arm/SysIdState} other than "none"), in order. */
  public static List<Test> tests(RunContext run) {
    List<Test> out = new ArrayList<>();
    var states = run.loggedText("Arm/SysIdState");
    for (int i = 0; i < states.size(); i++) {
      var st = states.get(i);
      if (st.value() == null || st.value().isBlank() || st.value().equals("none")) continue;
      double to = i + 1 < states.size() ? states.get(i + 1).t() : run.endS();
      out.add(new Test(st.value(), st.t(), to));
    }
    return out;
  }

  /**
   * How many of the four SysId tests drove the arm: in each, the world's motor voltage followed the
   * test (|V| above 0.3 V, in the test's direction) and the arm moved at least 30° that way.
   * Returns {count, window from, window to}.
   */
  public static double[] sysidCount(RunContext run, double fromS, double toS) {
    String[] names = {"quasistatic-forward", "quasistatic-reverse", "dynamic-forward", "dynamic-reverse"};
    int count = 0;
    double a = fromS, b = toS;
    for (String n : names) {
      double dir = n.endsWith("forward") ? 1 : -1;
      boolean ok = false;
      for (Test t : tests(run)) {
        if (!t.state().equals(n) || t.toS() < fromS || t.fromS() > toS) continue;
        TimeSeries volts = run.truth(VOLTS, t.fromS(), t.toS(), 0.005);
        TimeSeries angle = run.truth(ArmMoves.ANGLE, t.fromS(), t.toS(), 0.005);
        if (volts.v().length == 0) continue;
        double push = dir > 0 ? volts.max() : -volts.min();
        double moved = dir > 0 ? angle.max() - angle.v()[0] : angle.v()[0] - angle.min();
        if (push > 0.3 && moved > 30) ok = true;
      }
      if (ok) count++;
    }
    return new double[] {count, a, b};
  }

  static Measurement sysid(RunContext run) {
    double a = run.markS("sysid"), b = run.markS("end");
    double[] r = sysidCount(run, a, b);
    Graph g =
        new Graph("SysId tests: true motor voltage and arm angle", "volts (V) / angle (deg / 10)")
            .add(run.truth(VOLTS, 0, b, 0.005).map("World/Arm/MotorVolts", x -> x), Graph.Style.MEASURED)
            .add(run.truth(ArmMoves.ANGLE, 0, b, 0.005).map("World/Arm/AngleDegrees / 10", x -> x / 10), Graph.Style.TRUTH);
    for (Test t : tests(run)) {
      g.add(new TimeSeries("Arm/SysIdState: " + t.state(), new double[] {t.fromS(), t.toS()}, new double[] {-3, -3}), Graph.Style.SETPOINT);
    }
    Measurement m = Measurement.of(r[0]).window(a, b).graph(g);
    if (r[0] == 0) m.pattern("not-hooked-up");
    return m;
  }

  // ---------------------------------------------------------------- gains

  static Measurement gains(RunContext run) {
    RobotSpec spec = run.world().spec();
    ArmFeedforward.Gains truth = ArmFeedforward.of(spec, ArmTruth.asBuilt(spec));
    ArmFeedforward.Gains got = ArmFeedforward.recorded(run.events("slot0"));
    List<Segment> segs = ArmMoves.segments(run, "move");
    Graph g = ArmMoves.angleGraph(run, "Arm on the moves: true angle vs the profile setpoint", segs);
    if (got == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("couldn't read Slot 0 from the arm's Talon");
    }
    double[] d = ArmFeedforward.worstDifference(got, truth, FF_MAX_RPS);
    Measurement m =
        Measurement.of(d[0])
            .graph(g)
            .note(String.format(Locale.ROOT,
                "Slot 0 kS %.4f kV %.3f kA %.4f kG %.4f; the arm needs kS %.4f kV %.3f kA %.4f kG %.4f; worst at %.0f° and %.2f rot/s",
                got.kS(), got.kV(), got.kA(), got.kG(), truth.kS(), truth.kV(), truth.kA(), truth.kG(), d[1], d[2]));
    ArmFeedforward.Gains spec12 = ArmFeedforward.of(spec, ArmTruth.nominal(spec));
    if (offByUnits(got.kG(), truth.kG()) || offByUnits(got.kV(), truth.kV())) m.pattern("wrong-units");
    else if (Math.abs(got.kG() - spec12.kG()) < 0.03) m.pattern("spec-kg");
    return m;
  }

  static boolean offByUnits(double got, double want) {
    if (got <= 0 || want <= 0) return false;
    double r = got / want;
    for (double f : new double[] {360, 1 / 360.0, 2 * Math.PI, 1 / (2 * Math.PI), 57.2958, 1 / 57.2958}) {
      if (Math.abs(r / f - 1) < 0.25) return true;
    }
    return false;
  }

  // ---------------------------------------------------------------- tracking

  /** The last part of each move over which the arm must sit on its goal (seconds). */
  static final double LANDING_S = 0.5;

  /**
   * Where the arm ends up: for each move, the mean |true angle − goal| over the last {@value
   * #LANDING_S} s before the next button (the arm has long finished its profile by then); the worst
   * move. Feedforward short of gravity leaves the arm sitting below every goal by about
   * (missing kG · cos angle) / kP, largest near level: the hidden move sets always include 20°.
   * Measured on truth alone, so it doesn't depend on when the 20 ms log sampled the setpoint
   * (which made a tracking-vs-setpoint metric unreliable on CI runners).
   */
  static Measurement tracking(RunContext run) {
    List<Segment> segs = ArmMoves.segments(run, "move");
    Graph g = ArmMoves.angleGraph(run, "Arm on the moves: true angle vs the goal and the profile", segs);
    double worst = Double.NEGATIVE_INFINITY, signed = 0, a = 0, b = 0;
    for (Segment seg : segs) {
      double start = run.truthAt(ArmMoves.ANGLE, seg.startS());
      if (Math.abs(seg.target() - start) < 2) continue;
      double target = seg.target();
      TimeSeries last = run.truth(ArmMoves.ANGLE, seg.endS() - LANDING_S, seg.endS(), 0.002);
      double err = last.map("e", x -> Math.abs(x - target)).mean();
      if (err > worst) {
        worst = err;
        signed = last.map("e", x -> x - target).mean();
        a = seg.endS() - LANDING_S;
        b = seg.endS();
      }
    }
    if (!Double.isFinite(worst)) {
      return Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("no move in the run");
    }
    Measurement m = Measurement.of(worst).window(a, b).graph(g);
    if (worst > 0.6 && signed < 0) m.pattern("lags-up");
    return m;
  }

  // ---------------------------------------------------------------- tuning mode

  static Measurement tuningOff(SourceTree src) {
    var on = src.find("\\btuningMode\\s*=\\s*true\\b", "src/main/java/frc/robot/Constants.java");
    var off = src.find("\\btuningMode\\s*=\\s*false\\b", "src/main/java/frc/robot/Constants.java");
    if (!on.isEmpty()) return Measurement.of(1).note("Constants.tuningMode is true (line " + on.get(0).line() + ")");
    if (off.isEmpty()) return Measurement.of(1).note("no `tuningMode = false` in Constants.java");
    return Measurement.of(0);
  }

  // ---------------------------------------------------------------- the ArmIO's names

  static final String ARM_IO = "src/main/java/frc/robot/subsystems/arm/ArmIO.java";

  /** The methods chapter 2.1's given ArmIOMotorIO overrides: {name, the signature, its regex}. */
  static final String[][] IO_METHODS = {
    {"setVoltage", "void setVoltage(double volts)", "setVoltage\\s*\\(" + params(1)},
    {"setPid", "void setPid(double kP, double kD)", "setPid\\s*\\(" + params(2)},
    {"setMotionMagic", "void setMotionMagic(double cruiseRotPerSec, double accelRotPerSec2)",
      "setMotionMagic\\s*\\(" + params(2)},
  };

  /** n {@code double} parameters, then the closing parenthesis. */
  static String params(int n) {
    String one = "\\s*(?:final\\s+)?double\\s+\\w+\\s*";
    return one + (",".concat(one)).repeat(n - 1) + "\\)";
  }

  /**
   * How many of {@link #IO_METHODS} {@code ArmIO.java} doesn't declare as {@code void name(double
   * ...)}: the page names them (sysid-hookup, tuning), and chapter 2.1's given {@code ArmIOMotorIO}
   * implements them with {@code @Override}, so a student's other names would only show up there as
   * a compile error in a file they can't edit.
   */
  static Measurement ioNames(SourceTree src) {
    if (src.files(ARM_IO).isEmpty()) {
      return Measurement.of(IO_METHODS.length).note("no " + ARM_IO).pattern("io-names");
    }
    String code = src.code(ARM_IO);
    List<String> missing = new ArrayList<>();
    for (String[] m : IO_METHODS) {
      if (!java.util.regex.Pattern.compile("\\bvoid\\s+" + m[2]).matcher(code).find()) missing.add(m[1]);
    }
    Measurement r = Measurement.of(missing.size());
    if (missing.isEmpty()) return r;
    return r.note("ArmIO.java doesn't declare: " + String.join("; ", missing)).pattern("io-names");
  }
}
