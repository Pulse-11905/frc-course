package frccourse.scenarios.ch1_3;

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
import frccourse.scenarios.ch1_2.ArmMoves.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Chapter 1.3 (The IO seam and replay): the arm split into {@code ArmIO} / {@code ArmIOTalonFX},
 * its inputs logged with {@code @AutoLog}, the IO chosen by mode, and the given {@code
 * ArmAutoStow}'s bug found by replaying a log.
 *
 * <ul>
 *   <li>{@code moves} (real time, chapter 1.2's move set): check 1.3.2-sim, "sim behavior
 *       unchanged": every move lands on its goal without overshoot.
 *   <li>{@code replay} (AdvantageKit REPLAY of {@code materials/replay/arm-autostow.wpilog}, no
 *       world, deterministic): 1.3.3-replay (the arm's code sees the recorded angle: its inputs
 *       come back from the log under the fixed names) and 1.3.4-fix (the replayed {@code ArmAutoStow/Stow} fires exactly when the
 *       arm has been deployed for 2 s: the bug in the recording is gone, the feature isn't).
 *   <li>{@code record} (real time, no checks): how the given log was made. Run on the 1.3 start
 *       state plus the reference's arm IO (wrong/still-buggy); see tools/make_replay_log.py.
 * </ul>
 *
 * Hidden variations: the move order (moves); replay has none (the log is the log).
 */
public final class Scenarios implements ChapterScenarios {
  /** The given log, relative to chapters/ch1_3/. */
  public static final String LOG = "materials/replay/arm-autostow.wpilog";

  /** ArmAutoStow's rule: enabled and deployed below this angle for this long. */
  static final double DEPLOYED_BELOW_DEG = 10.0;

  static final double IDLE_S = 2.0;

  /** A replayed stow request matches an expected one within this (s). */
  static final double MATCH_S = 0.1;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "moves",
        (s, v) -> {
          List<Target> seq =
              ArmMoves.sequence(
                  v,
                  List.of(ArmMoves.HOLD, ArmMoves.LOW, ArmMoves.HIGH, ArmMoves.STOW, ArmMoves.HOLD, ArmMoves.LOW),
                  ArmMoves.NO_DEPLOY,
                  6,
                  "moves");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .script(ds -> ArmMoves.run(ds.enable().waitS(0.5), "move", seq, 2.0));
        });

    c.scenario("replay", (s, v) -> s.replay(LOG).timeoutS(120));

    c.scenario(
        "record",
        (s, v) ->
            s.realtime()
                .world(w -> w.gamePieces(false))
                .script(
                    ds ->
                        ds.enable()
                            .waitS(1.0)
                            .mark("deploy1")
                            .press(Xbox.A)
                            .waitS(4.4)
                            .mark("deploy2")
                            .press(Xbox.A)
                            .waitS(3.0)
                            .mark("hold")
                            .press(Xbox.B)
                            .waitS(2.0)
                            .mark("deploy3")
                            .press(Xbox.A)
                            .waitS(3.0)
                            .mark("low")
                            .press(Xbox.X)
                            .waitS(2.0)
                            .disable()
                            .waitS(0.5)
                            .mark("end")));

    c.metric("1.3.2-sim", Scenarios::sim);
    c.metric("1.3.3-replay", Scenarios::replay);
    c.metric("1.3.4-fix", Scenarios::fix);
  }

  // ---------------------------------------------------------------- 1.3.2: sim unchanged

  /** Worst of: overshoot past a goal, and the error left at the end of a move. */
  static Measurement sim(RunContext run) {
    List<Segment> moves = ArmMoves.segments(run, "move");
    double[] o = ArmMoves.overshoot(run, moves);
    double worst = o[0];
    int at = (int) o[1];
    for (int i = 0; i < moves.size(); i++) {
      Segment s = moves.get(i);
      double e =
          run.truth(ArmMoves.ANGLE, s.endS() - 0.3, s.endS(), 0.005)
              .map("e", x -> Math.abs(x - s.target()))
              .mean();
      if (e > worst) {
        worst = e;
        at = i;
      }
    }
    Measurement m =
        Measurement.of(moves.isEmpty() ? Double.POSITIVE_INFINITY : worst)
            .graph(ArmMoves.angleGraph(run, "Arm moves (chapter 1.2's move set) on the IO layer", moves));
    if (at >= 0 && at < moves.size()) m.window(moves.get(at).startS(), moves.get(at).endS());
    return m;
  }

  // ---------------------------------------------------------------- replay helpers

  /** An exact entry of a log, sampled at that log's robot loops (null if it isn't there). */
  static TimeSeries exact(RunContext run, WpilogData d, String entry) {
    if (!d.has(entry)) return null;
    WpilogData.Series s = d.get(entry);
    List<Long> loops = d.loopTimes();
    double[] t = new double[loops.size()], v = new double[loops.size()];
    int n = 0;
    for (long us : loops) {
      double x = s.at(us);
      if (Double.isNaN(x)) continue;
      t[n] = run.toS(us);
      v[n] = x;
      n++;
    }
    return new TimeSeries(entry, java.util.Arrays.copyOf(t, n), java.util.Arrays.copyOf(v, n));
  }

  /** Times (s) where a 0/1 series goes from 0 to 1. */
  static List<Double> risingEdges(TimeSeries s) {
    List<Double> out = new ArrayList<>();
    if (s == null) return out;
    double last = 0;
    for (int i = 0; i < s.t().length; i++) {
      if (s.v()[i] > 0.5 && last <= 0.5) out.add(s.t()[i]);
      last = s.v()[i];
    }
    return out;
  }

  /**
   * When ArmAutoStow should fire: enabled, and the arm below 10° for 2 s in a row (the log's own
   * loops; {@code enabled} sampled at the same loops).
   */
  static List<Double> expectedStows(TimeSeries position, TimeSeries enabled) {
    List<Double> out = new ArrayList<>();
    double since = Double.NaN;
    boolean fired = false;
    for (int i = 0; i < position.t().length; i++) {
      double en = enabled == null ? 1 : enabled.at(position.t()[i]);
      boolean deployed = en > 0.5 && position.v()[i] < DEPLOYED_BELOW_DEG;
      if (!deployed) {
        since = Double.NaN;
        fired = false;
        continue;
      }
      if (Double.isNaN(since)) since = position.t()[i];
      if (!fired && position.t()[i] - since >= IDLE_S - 1e-6) {
        out.add(position.t()[i]);
        fired = true;
      }
    }
    return out;
  }

  /** Expected and actual events that don't pair up within {@link #MATCH_S}. */
  static int mismatches(List<Double> expected, List<Double> actual) {
    List<Double> left = new ArrayList<>(actual);
    int bad = 0;
    for (double e : expected) {
      Double hit = null;
      for (double a : left) if (Math.abs(a - e) <= MATCH_S) hit = a;
      if (hit == null) bad++;
      else left.remove(hit);
    }
    return bad + left.size();
  }

  static TimeSeries scaled(TimeSeries s, String label, double k) {
    return s == null ? null : s.map(label, x -> x * k);
  }

  static String times(List<Double> ts) {
    return ts.isEmpty() ? "none" : String.join(", ", ts.stream().map(t -> String.format(Locale.ROOT, "%.2f s", t)).toList());
  }

  // ---------------------------------------------------------------- 1.3.3: inputs replay

  /**
   * Loops in which the angle the arm's code sees in replay ({@code Course/Arm/PositionDegrees},
   * logged by the given MechanismBindings from {@code arm.positionDegrees()}) isn't the recorded
   * input {@code Arm/PositionDegrees}. (Every input of the source log is carried into the replayed
   * log anyway, so the check looks at what the code reads, not at the log.)
   */
  static Measurement replay(RunContext run) {
    WpilogData src = run.sourceLog(), out = run.log();
    String seenKey = "/ReplayOutputs/Course/Arm/PositionDegrees";
    TimeSeries recorded = exact(run, src, "/Arm/PositionDegrees");
    TimeSeries seen = exact(run, out, seenKey);
    Graph g = new Graph("The arm's angle: recorded input vs what your code sees in replay", "angle (deg)");
    if (recorded != null) g.add(recorded.map("recorded input Arm/PositionDegrees", x -> x), Graph.Style.TRUTH);
    if (seen == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("no Course/Arm/PositionDegrees in the replay");
    }
    g.add(seen.map("replayed: arm.positionDegrees()", x -> x), Graph.Style.MEASURED);
    WpilogData.Series a = src.get("/Arm/PositionDegrees"), b = out.get(seenKey);
    List<Long> outLoops = out.loopTimes();
    long lastReplayed = outLoops.isEmpty() ? Long.MIN_VALUE : outLoops.get(outLoops.size() - 1);
    long enabledFrom = run.toUs(0.0);
    int bad = 0, late = 0;
    double first = Double.NaN, prevX = Double.NaN, steepest = 0, steepAt = Double.NaN;
    boolean allZero = true;
    for (long us : src.loopTimes()) {
      double x = a.at(us), y = b.at(us);
      if (us >= enabledFrom && us <= lastReplayed && !Double.isNaN(x)) {
        if (!Double.isNaN(y) && Math.abs(y) > 1e-9) allZero = false;
        if (Double.isNaN(y) || Math.abs(x - y) > 1e-6) {
          bad++;
          if (Double.isNaN(first)) first = run.toS(us);
          // the recorded value one loop earlier: code that reads the inputs before processInputs
          if (!Double.isNaN(y) && !Double.isNaN(prevX) && Math.abs(y - prevX) <= 1e-6) late++;
        }
        if (!Double.isNaN(prevX) && Math.abs(x - prevX) > steepest) {
          steepest = Math.abs(x - prevX);
          steepAt = run.toS(us);
        }
      }
      if (!Double.isNaN(x)) prevX = x;
    }
    if (bad > 0 && !allZero && late >= 0.8 * bad && !Double.isNaN(steepAt)) {
      // One loop late: the two lines overlap at full scale, so zoom in on the fastest motion
      double a0 = steepAt - ZOOM_S / 2, a1 = steepAt + ZOOM_S / 2;
      Graph z =
          new Graph(
                  String.format(
                      Locale.ROOT,
                      "Zoomed to %.1f s: your code sees each recorded angle one loop (20 ms) late"
                          + " (%d of %d loops)",
                      ZOOM_S,
                      late,
                      bad),
                  "angle (deg)")
              .add(recorded.window(a0, a1).map("recorded input Arm/PositionDegrees", x -> x), Graph.Style.TRUTH)
              .add(
                  seen.window(a0, a1).map("replayed: arm.positionDegrees(), one loop (20 ms) behind", x -> x),
                  Graph.Style.MEASURED);
      return Measurement.of(bad)
          .graph(z)
          .window(steepAt - 0.03, steepAt + 0.03)
          .pattern("one-loop-late")
          .note(late + " of " + bad + " differing loops equal the previous loop's recorded value");
    }
    Measurement m = Measurement.of(bad).graph(g);
    if (bad > 0) {
      m.window(first, first + 2.0);
      m.pattern(allZero ? "renamed-inputs" : "outputs-not-inputs");
    }
    return m;
  }

  /** The width of 1.3.3's zoomed graph when the replayed angle is one loop late (s). */
  static final double ZOOM_S = 0.4;

  // ---------------------------------------------------------------- 1.3.4: the fix

  /** Replayed ArmAutoStow stow requests that don't match the rule (missing or extra). */
  static Measurement fix(RunContext run) {
    WpilogData src = run.sourceLog(), out = run.log();
    TimeSeries position = exact(run, src, "/Arm/PositionDegrees");
    TimeSeries recordedStow = exact(run, src, "/RealOutputs/ArmAutoStow/Stow");
    TimeSeries replayedStow = exact(run, out, "/ReplayOutputs/ArmAutoStow/Stow");
    if (position == null || recordedStow == null) {
      throw new IllegalStateException("the given log has no /Arm/PositionDegrees or ArmAutoStow/Stow");
    }
    List<Double> expected = expectedStows(position, exact(run, src, "/DriverStation/Enabled"));
    List<Double> recorded = risingEdges(recordedStow);
    Graph g =
        new Graph("ArmAutoStow: stow requests, recorded vs replayed vs the rule", "angle (deg) / stow request")
            .add(position.map("Arm/PositionDegrees (recorded input)", x -> x), Graph.Style.TRUTH)
            .add(scaled(recordedStow, "recorded ArmAutoStow/Stow (the bug), ×110", 110), Graph.Style.OTHER);
    if (replayedStow == null) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .note("the replay logged no ArmAutoStow/Stow output: keep the given log key");
    }
    g.add(scaled(replayedStow, "replayed ArmAutoStow/Stow (your code), ×100", 100), Graph.Style.MEASURED);
    List<Double> replayed = risingEdges(replayedStow);
    int bad = mismatches(expected, replayed);
    Measurement m =
        Measurement.of(bad)
            .graph(g)
            .note("expected " + times(expected) + "; replayed " + times(replayed) + "; recorded " + times(recorded));
    double first = Double.NaN;
    for (double t : replayed) {
      if (expected.stream().noneMatch(e -> Math.abs(e - t) <= MATCH_S)) {
        first = t;
        break;
      }
    }
    if (Double.isNaN(first)) {
      for (double t : expected) {
        if (replayed.stream().noneMatch(r -> Math.abs(r - t) <= MATCH_S)) {
          first = t;
          break;
        }
      }
    }
    if (!Double.isNaN(first)) m.window(first - 1.0, first + 1.0);
    if (bad > 0) {
      if (replayed.isEmpty() && !expected.isEmpty()) m.pattern("never-stows");
      else if (mismatches(recorded, replayed) == 0) m.pattern("still-buggy");
    }
    return m;
  }
}
