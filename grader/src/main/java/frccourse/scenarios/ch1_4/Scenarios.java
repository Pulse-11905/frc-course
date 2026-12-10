package frccourse.scenarios.ch1_4;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.Metrics;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.WorldEvent;

/**
 * Chapter 1.4 (Where is zero?): the world boots the arm and the elevator at random positions (the
 * random-boot feature starts here). The arm uses its CANcoder; the elevator gets an opposed
 * follower and stall homing. All real time. Buttons: the elevator is on the operator controller
 * (port 1): A low (0.20 m), Y high (0.60 m), X home, right bumper (held) manual up.
 *
 * <ul>
 *   <li>{@code boot}: enable and wait. Check 1.4.2-boot-angle (the arm's reported angle against
 *       truth over the first second).
 *   <li>{@code boot-config}: the same, with the arm's first TalonFX configuration apply lost (an
 *       injected {@code RxTimeout}). Check 1.4.2-retry: only code that checks and retries reads
 *       the right angle.
 *   <li>{@code homing}: Y before homing (must be refused), X (home), Y (to 0.60 m), right bumper
 *       held (soft limit), A. Checks 1.4.3-fight (leader vs follower current), 1.4.4-refuse,
 *       1.4.4-home (true height at the high goal; any homing fault fails it), 1.4.4-softlimit.
 *   <li>{@code jam}: the carriage jams (the belt slips, so the motors keep turning) before X is
 *       pressed. Check 1.4.4-fault (time until {@code Elevator/HomingFault}).
 * </ul>
 *
 * Hidden variations: every seed boots the arm and the elevator somewhere else (described as "arm
 * booted at 37°, elevator booted at 0.21 m"), and how long after the carriage bottoms out "high"
 * is pressed. The homing script waits on the carriage itself (bottomed out, then at the goal), not
 * on fixed times, so a slow runner doesn't press "high" mid-homing.
 */
public final class Scenarios implements ChapterScenarios {
  static final String ARM = "Arm/AngleDegrees";
  static final String HEIGHT = "Elevator/HeightMeters";
  static final String LEADER_AMPS = "Elevator/LeaderCurrentAmps";
  static final String FOLLOWER_AMPS = "Elevator/FollowerCurrentAmps";
  static final double HIGH_M = 0.60;
  static final double SOFT_MAX_M = 0.63;
  /** The carriage counts as on its bottom stop below this (m). */
  static final double BOTTOM_M = 0.002;

  static DsScript op(DsScript ds, int button) {
    return ds.hold(Xbox.OPERATOR, button).waitS(0.1).release(Xbox.OPERATOR, button);
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "boot",
        (s, v) ->
            s.realtime()
                .world(w -> w.gamePieces(false).randomBoot(true))
                .script(ds -> ds.enable().waitS(1.5).mark("end")));

    // The same boot, but the arm's first TalonFX configuration apply is lost on the way to the
    // device (grader instrumentation, ConfigFaults): code that checks the status and retries
    // recovers, code that applies once keeps Phoenix's defaults (no remote CANcoder, no ratio).
    c.scenario(
        "boot-config",
        (s, v) ->
            s.realtime()
                .property("course.failConfigApply", "frc.robot.subsystems.arm:1")
                .world(w -> w.gamePieces(false).randomBoot(true))
                .script(ds -> ds.enable().waitS(1.5).mark("end")));

    c.scenario(
        "homing",
        (s, v) -> {
          // Event-driven, so a slow or loaded runner can't press "high" before homing is done:
          // wait for the carriage to arrive on its bottom stop (or homing's own time is long over),
          // then give the stop detection a margin; after "high", wait for the carriage to reach
          // the goal (or a timeout) before measuring.
          double margin = v.uniform(1.0, 0.8, 1.4, "high pressed %.1f s after the carriage bottoms out");
          s.realtime()
              .world(w -> w.gamePieces(false).randomBoot(true))
              .script(
                  ds -> {
                    ds.enable().waitS(0.5).mark("early");
                    op(ds, Xbox.Y).waitS(1.4).mark("home");
                    op(ds, Xbox.X)
                        .waitUntil("bottomed out", w -> w.elevator().heightM() < BOTTOM_M, 8.0)
                        .waitS(margin)
                        .mark("high");
                    op(ds, Xbox.Y)
                        .waitUntil("reached high", w -> Math.abs(w.elevator().heightM() - HIGH_M) < 0.005, 4.0)
                        .waitS(0.5)
                        .mark("settled")
                        .waitS(0.5)
                        .mark("manual");
                    ds.hold(Xbox.OPERATOR, Xbox.RIGHT_BUMPER).waitS(1.5);
                    ds.release(Xbox.OPERATOR, Xbox.RIGHT_BUMPER).mark("afterManual").waitS(0.3);
                    op(ds, Xbox.A).waitS(2.0).mark("end");
                  });
        });

    c.scenario(
        "jam",
        (s, v) ->
            s.realtime()
                .world(w -> w.gamePieces(false).randomBoot(true))
                .script(
                    ds -> {
                      ds.enable()
                          .waitS(0.5)
                          .world(
                              "the elevator jams",
                              w -> {
                                w.elevator().setJammed(true);
                                w.truth().event(new WorldEvent(w.timeUs(), "fault", "elevator jam (belt slips)", Double.NaN));
                              })
                          .mark("home");
                      op(ds, Xbox.X).waitS(7.0).mark("end");
                    }));

    c.metric("1.4.2-boot-angle", Scenarios::bootAngle);
    c.metric("1.4.2-retry", Scenarios::bootRetry);
    c.metric("1.4.3-fight", Scenarios::fight);
    c.metric("1.4.4-refuse", Scenarios::refuse);
    c.metric("1.4.4-home", Scenarios::home);
    c.metric("1.4.4-softlimit", Scenarios::softLimit);
    c.metric("1.4.4-fault", Scenarios::fault);
  }

  // ---------------------------------------------------------------- arm

  static Measurement bootAngle(RunContext run) {
    TimeSeries measured = run.logged("Arm/PositionDegrees");
    if (measured == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("Arm/PositionDegrees isn't logged");
    }
    double to = 1.0;
    double[] worst = Metrics.maxLaggedError(run, measured, ARM, 0.06, 0.0, to);
    Graph g =
        new Graph("Arm angle right after a random boot: reported vs true", "angle (deg)")
            .add(measured.window(-0.5, run.markS("end")), Graph.Style.MEASURED)
            .add(run.truth(ARM, -0.5, run.markS("end"), 0.005), Graph.Style.TRUTH);
    Measurement m = Measurement.of(worst[0]).window(0.0, to).graph(g);
    double reported = measured.window(0.0, 0.3).mean();
    double truth = run.truthAt(ARM, 0.1);
    if (worst[0] > 2 && Math.abs(reported - 112.0) < 1.5 && Math.abs(truth - 112.0) > 2) m.pattern("boot-stop");
    return m;
  }

  /** 1.4.2-retry: the boot angle again, with the arm's first configuration apply lost. */
  static Measurement bootRetry(RunContext run) {
    Measurement m = bootAngle(run);
    // bootAngle already recognizes "assumes the stowed stop" (boot-stop); anything else that's
    // wrong here is the lost configuration
    if (m.value() > 2 && m.pattern() == null) m.pattern("config-lost");
    return m.note("the arm's first TalonFX configuration apply was made to fail");
  }

  // ---------------------------------------------------------------- elevator

  static Graph heightGraph(RunContext run, String title) {
    double end = run.markS("end");
    Graph g = new Graph(title, "height (m)").add(run.truth(HEIGHT, -0.5, end, 0.005), Graph.Style.TRUTH);
    TimeSeries logged = run.logged("Elevator/HeightMeters");
    if (logged != null) g.add(logged.window(-0.5, end), Graph.Style.MEASURED);
    TimeSeries homed = run.logged("Elevator/Homed");
    if (homed != null) g.add(homed.map("Elevator/Homed (×0.1 m)", x -> x * 0.1).window(-0.5, end), Graph.Style.OTHER);
    return g;
  }

  /**
   * Sustained peak of |leader current − follower current|, averaged over 1 s (the motors should
   * push together). Phoenix's follower trails its leader by a few milliseconds, which through a
   * 0.025 Ω winding is ~10 A of difference while moving: normal. Fighting or a missing follower
   * keep the difference at 40–75 A.
   */
  static Measurement fight(RunContext run) {
    double a = run.markS("home"), b = run.markS("end");
    TimeSeries l = run.truth(LEADER_AMPS, a, b, 0.001), f = run.truth(FOLLOWER_AMPS, a, b, 0.001);
    int n = Math.min(l.v().length, f.v().length), win = 1000;
    double sum = 0, best = 0, at = a, peakL = 0, peakF = 0, sumProd = 0;
    double[] d = new double[n];
    for (int i = 0; i < n; i++) {
      d[i] = Math.abs(l.v()[i] - f.v()[i]);
      sum += d[i];
      if (i >= win) sum -= d[i - win];
      if (i >= win - 1 && sum / win > best) {
        best = sum / win;
        at = l.t()[i];
      }
      peakL = Math.max(peakL, Math.abs(l.v()[i]));
      peakF = Math.max(peakF, Math.abs(f.v()[i]));
      sumProd += l.v()[i] * f.v()[i];
    }
    Graph g =
        new Graph("Elevator motor currents (true): leader and follower", "current (A)")
            .add(run.truth(LEADER_AMPS, 0, b, 0.005).map("World/Elevator/LeaderCurrentAmps", x -> x), Graph.Style.TRUTH)
            .add(run.truth(FOLLOWER_AMPS, 0, b, 0.005).map("World/Elevator/FollowerCurrentAmps", x -> x), Graph.Style.MEASURED);
    Measurement m = Measurement.of(best).window(Math.max(0, at - 1.0), at).graph(g);
    if (best > 25) {
      if (peakF < 1.0 && peakL > 5) m.pattern("no-follower");
      else if (sumProd < 0) m.pattern("fighting");
    }
    return m;
  }

  /** How far the elevator rose after "high" was pressed before homing (it should refuse). */
  static Measurement refuse(RunContext run) {
    double a = run.markS("early"), b = run.markS("home");
    double start = run.truthAt(HEIGHT, a);
    double rise = run.truth(HEIGHT, a, b, 0.002).max() - start;
    return Measurement.of(Math.max(0, rise))
        .window(a, b)
        .graph(heightGraph(run, "Elevator height: high pressed before homing, then homing"));
  }

  /** At the high goal after homing: |true height − 0.60 m|. A homing fault in this clean run fails it. */
  static Measurement home(RunContext run) {
    double a = run.markS("settled"), b = run.markS("manual");
    Graph g = heightGraph(run, "Elevator height: homing, then high (0.60 m)");
    TimeSeries fault = run.logged("Elevator/HomingFault");
    if (fault != null && fault.window(0, run.markS("end")).max() > 0.5) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .window(run.markS("home"), run.markS("high"))
          .note("Elevator/HomingFault went true in a run where nothing was jammed")
          .pattern("fault-in-clean-run");
    }
    double err = run.truth(HEIGHT, a, b, 0.005).map("e", x -> Math.abs(x - HIGH_M)).mean();
    Measurement m = Measurement.of(err).window(run.markS("high"), b).graph(g);
    TimeSeries homed = run.logged("Elevator/Homed");
    double boot = run.truthAt(HEIGHT, 0.0);
    if (err > 0.01) {
      if (homed == null || homed.max() < 0.5) m.pattern("never-homed");
      else if (Math.abs(run.truthAt(HEIGHT, b) - HIGH_M - boot) < 0.03 || run.truthAt(HEIGHT, b) > 0.655) {
        m.pattern("zeroed-at-boot");
      }
    }
    return m;
  }

  /** The highest the carriage goes while the operator pushes it up by hand after homing. */
  static Measurement softLimit(RunContext run) {
    double a = run.markS("manual"), b = run.markS("afterManual") + 0.3;
    double top = run.truth(HEIGHT, a, b, 0.002).max();
    Graph g = heightGraph(run, "Elevator height: pushed up by hand after homing").limitLine(true);
    Measurement m = Measurement.of(top).window(a, b).graph(g);
    if (top > 0.655) m.pattern("no-soft-limits");
    return m;
  }

  /** Over most of the window, both motors carry real current in opposite directions. */
  static boolean motorsFight(RunContext run, double a, double b) {
    TimeSeries l = run.truth(LEADER_AMPS, a, b, 0.002), f = run.truth(FOLLOWER_AMPS, a, b, 0.002);
    int n = Math.min(l.v().length, f.v().length), opposed = 0;
    for (int i = 0; i < n; i++) {
      double x = l.v()[i], y = f.v()[i];
      if (Math.abs(x) > 3 && Math.abs(y) > 3 && x * y < 0) opposed++;
    }
    return n > 0 && opposed > 0.3 * n;
  }

  /** Seconds from the home press until the robot reports Elevator/HomingFault, with the carriage jammed. */
  static Measurement fault(RunContext run) {
    double a = run.markS("home"), b = run.markS("end");
    TimeSeries f = run.logged("Elevator/HomingFault");
    Graph g = new Graph("Homing with the carriage jammed: Elevator/HomingFault", "fault (0/1) / height (m)")
        .add(run.truth(HEIGHT, 0, b, 0.005), Graph.Style.TRUTH);
    if (f != null) g.add(f.window(0, b), Graph.Style.MEASURED);
    TimeSeries v = run.logged("Elevator/Leader/VelocityRps");
    if (v != null) g.add(v.map("Elevator/Leader/VelocityRps (m/s)", x -> x).window(0, b), Graph.Style.OTHER);
    // The check needs both motors pushing the carriage down. If they fight each other (currents
    // of opposite sign while homing), whether the jammed rotors creep or stall is luck, not the
    // robot's timeout: the scenario couldn't set up what it measures, so it fails loudly.
    if (motorsFight(run, a, Math.min(b, a + 3.5))) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(a, Math.min(b, a + 3.5))
          .graph(g.add(run.truth(LEADER_AMPS, 0, b, 0.005).map("World/Elevator/LeaderCurrentAmps", x -> x), Graph.Style.OTHER)
              .add(run.truth(FOLLOWER_AMPS, 0, b, 0.005).map("World/Elevator/FollowerCurrentAmps", x -> x), Graph.Style.OTHER))
          .pattern("motors-fight")
          .note("the elevator's motors fight each other during homing (see 1.4.3-fight)");
    }
    double when = Double.POSITIVE_INFINITY;
    if (f != null) {
      for (int i = 0; i < f.t().length; i++) {
        if (f.t()[i] >= a && f.v()[i] > 0.5) {
          when = f.t()[i] - a;
          break;
        }
      }
    }
    Measurement m = Measurement.of(when).window(a, b).graph(g);
    if (!Double.isFinite(when)) m.pattern("never-faults").note("Elevator/HomingFault never went true");
    return m;
  }
}
