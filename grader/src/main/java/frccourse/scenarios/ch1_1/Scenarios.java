package frccourse.scenarios.ch1_1;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.Metrics;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.Fault;

/**
 * Chapter 1.1 (The device): the arm on a TalonFX the student configures. All real time (Phoenix
 * sim + the course world). World features: the default boot (arm resting on its stowed stop), no
 * random boot (that's 1.4), no game pieces.
 *
 * <ul>
 *   <li>{@code deploy}: A (deploy), Y (stow), A again. Checks 1.1.2-angle (reported angle vs
 *       truth), 1.1.2-direction (deploy goes down), and task 4's counts: 1.1.4-slow (given slow
 *       getters called while enabled) and 1.1.4-refresh (one refreshAll per loop from the arm).
 *   <li>{@code jam}: something blocks the arm on its way down; the deploy command keeps pushing.
 *       Check 1.1.3-current (peak stator current, averaged over 100 ms).
 *   <li>{@code brake}: the robot is disabled while the arm swings down. Check 1.1.3-brake (how
 *       far it falls in the next second).
 * </ul>
 *
 * Hidden variations: button timing, where the jam is, the angle at which the robot is disabled.
 */
public final class Scenarios implements ChapterScenarios {
  static final String ANGLE = "Arm/AngleDegrees";
  static final String CURRENT = "Arm/StatorCurrentAmps";

  @Override
  public void define(Chapter c) {
    c.scenario(
        "deploy",
        (s, v) -> {
          double down = v.uniform(2.5, 1.8, 3.2, "deploy held for %.1f s");
          double up = v.uniform(2.5, 2.0, 3.2, "stow held for %.1f s");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .countRefreshesFrom("frc.robot.subsystems.arm")
              .script(
                  ds ->
                      ds.enable()
                          .waitS(0.5)
                          .mark("deploy")
                          .press(Xbox.A)
                          .waitS(down)
                          .mark("stow")
                          .press(Xbox.Y)
                          .waitS(up)
                          .mark("deploy2")
                          .press(Xbox.A)
                          .waitS(2.0)
                          .mark("end"));
        });

    c.scenario(
        "jam",
        (s, v) -> {
          double at = v.uniform(60, 40, 85, "jammed at %.0f°");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .script(
                  ds ->
                      ds.enable()
                          .waitS(0.5)
                          .fault(new Fault.ArmJam(at))
                          .mark("deploy")
                          .press(Xbox.A)
                          .waitS(3.0)
                          .mark("end"));
        });

    c.scenario(
        "brake",
        (s, v) -> {
          double at = v.uniform(100, 88, 106, "disabled at %.0f° on the way down");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .script(
                  ds ->
                      ds.enable()
                          .waitS(0.5)
                          .mark("deploy")
                          .press(Xbox.A)
                          .waitUntil("arm down", w -> w.arm().angleDeg() < at, 3.0)
                          .mark("disable")
                          .disable()
                          .waitS(1.5)
                          .mark("end"));
        });

    c.metric("1.1.2-angle", Scenarios::angleError);
    c.metric("1.1.2-direction", Scenarios::direction);
    c.metric("1.1.3-current", Scenarios::peakCurrent);
    c.metric("1.1.3-brake", Scenarios::brakeDrop);
    c.metric("1.1.4-slow", Scenarios::slowReads);
    c.metric("1.1.4-refresh", Scenarios::refreshes);
  }

  /** Worst |reported − true| angle, allowing the report up to 60 ms of CAN + loop latency. */
  static Measurement angleError(RunContext run) {
    TimeSeries measured = run.logged("Arm/PositionDegrees");
    if (measured == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("Arm/PositionDegrees isn't logged");
    }
    double from = 0.5, to = run.markS("end");
    double[] worst = Metrics.maxLaggedError(run, measured, ANGLE, 0.06, from, to);
    TimeSeries truth = run.truth(ANGLE, 0, to, 0.01);
    Measurement m =
        Measurement.of(worst[0])
            .window(Math.max(0, worst[1] - 0.5), Math.min(to, worst[1] + 0.5))
            .graph(
                new Graph("Arm angle: reported vs true", "angle (deg)")
                    .add(measured.window(0, to), Graph.Style.MEASURED)
                    .add(truth, Graph.Style.TRUTH));
    // Recognize the classic mistakes by how the reported angle moves against the truth
    // (the whole run: an arm that went the wrong way may not move at all during the first deploy)
    TimeSeries moving = measured.window(from, to);
    double[] tv = new double[moving.t().length];
    for (int i = 0; i < tv.length; i++) tv[i] = run.truthAt(ANGLE, moving.t()[i] - 0.02);
    double slope = Metrics.slope(tv, moving.v());
    if (!Double.isNaN(slope) && worst[0] > 2) {
      double a = Math.abs(slope);
      if (a > 30 && a < 90) m.pattern("no-gear-ratio");
      else if (slope < -0.7 && slope > -1.4) m.pattern("inverted");
      else if (a > 0.001 && a < 0.01) m.pattern("wrong-units");
    }
    return m.note("slope " + slope);
  }

  /** Where the arm really is when the first deploy ends (should be down on the bumper stop). */
  static Measurement direction(RunContext run) {
    double a = run.markS("deploy"), b = run.markS("stow");
    double end = run.truthAt(ANGLE, b);
    return Measurement.of(end)
        .window(a, b)
        .graph(
            new Graph("Arm angle during deploy (true)", "angle (deg)")
                .add(run.truth(ANGLE, 0, run.markS("end"), 0.01), Graph.Style.TRUTH)
                .limitLine(true));
  }

  /** Peak stator current (100 ms average) while the deploy pushes against a jam. */
  static Measurement peakCurrent(RunContext run) {
    double a = run.markS("deploy"), b = run.markS("end");
    double[] p = Metrics.sustainedPeakAbs(run, CURRENT, a, b, 0.1);
    double peak = p[0];
    double at = p[1];
    TimeSeries absTruth = run.truth(CURRENT, 0, b, 0.005).map("World/Arm/StatorCurrentAmps (|truth|)", Math::abs);
    Graph g = new Graph("Arm stator current: deploy into a jam", "current (A)").add(absTruth, Graph.Style.TRUTH);
    TimeSeries logged = run.logged("Arm/StatorCurrentAmps");
    if (logged != null) g.add(logged.map("Arm/StatorCurrentAmps (|robot|)", Math::abs).window(0, b), Graph.Style.MEASURED);
    Measurement m = Measurement.of(peak).window(Math.max(0, at - 0.4), at + 0.4).graph(g.limitLine(true));
    return peak > 100 ? m.pattern("no-limit") : m;
  }

  /** How far the arm falls in the second after the robot is disabled mid-swing. */
  static Measurement brakeDrop(RunContext run) {
    if (run.hasMark("arm down:timeout")) {
      // deploy never swung the arm down (it went the wrong way): brake can't be judged
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(run.markS("deploy"), run.markS("disable"))
          .note("the arm never swung down, so the robot was never disabled mid-swing");
    }
    double a = run.markS("disable"), b = a + 1.0;
    TimeSeries angle = run.truth(ANGLE, a, b, 0.001);
    double drop = run.truthAt(ANGLE, a) - angle.min();
    Measurement m =
        Measurement.of(drop)
            .window(a, b)
            .graph(
                new Graph("Arm angle after disable (true)", "angle (deg)")
                    .add(run.truth(ANGLE, 0, run.markS("end"), 0.005), Graph.Style.TRUTH));
    return drop > 25 ? m.pattern("coast") : m;
  }

  /** Calls to the given slow getters while enabled (after the first half second). */
  static Measurement slowReads(RunContext run) {
    TimeSeries calls = run.logged("Course/Arm/SlowReads");
    if (calls == null) return Measurement.of(0);
    double from = 0.5, to = run.markS("end");
    double before = calls.at(from);
    double n = calls.at(to) - (Double.isNaN(before) ? 0 : before);
    return Measurement.of(n)
        .window(from, to)
        .graph(new Graph("Given slow getter calls (cumulative)", "calls").add(calls.window(0, to), Graph.Style.MEASURED));
  }

  /** Enabled loops in which the arm code didn't do exactly one refreshAll. */
  static Measurement refreshes(RunContext run) {
    double from = 0.5, to = run.markS("end");
    int bad = 0, loops = 0;
    double sumAll = 0, sumOne = 0, firstBad = Double.NaN;
    var t = new java.util.ArrayList<Double>();
    var all = new java.util.ArrayList<Double>();
    var one = new java.util.ArrayList<Double>();
    for (RunContext.LoopSample s : run.loops()) {
      if (!s.enabled() || s.t() < from || s.t() > to) continue;
      loops++;
      sumAll += s.refreshAllCalls();
      sumOne += s.refreshCalls();
      if (s.refreshAllCalls() != 1) {
        bad++;
        if (Double.isNaN(firstBad)) firstBad = s.t();
      }
      t.add(s.t());
      all.add((double) s.refreshAllCalls());
      one.add((double) s.refreshCalls());
    }
    Graph g =
        new Graph("Signal reads per robot loop, arm code", "calls per loop")
            .add("refreshAll calls", Graph.Style.MEASURED, arr(t), arr(all))
            .add("single refresh / refreshing getter calls", Graph.Style.OTHER, arr(t), arr(one));
    Measurement m = Measurement.of(loops == 0 ? Double.POSITIVE_INFINITY : bad).graph(g);
    if (!Double.isNaN(firstBad)) m.window(firstBad, Math.min(to, firstBad + 1));
    if (loops > 0 && sumAll == 0 && sumOne > 0) m.pattern("slow-getters");
    else if (loops > 0 && sumAll / loops > 1.5) m.pattern("refresh-each");
    return m;
  }

  static double[] arr(java.util.List<Double> l) {
    double[] a = new double[l.size()];
    for (int i = 0; i < a.length; i++) a[i] = l.get(i);
    return a;
  }
}
