package frccourse.scenarios.ch3_1;

import org.wpilib.hardware.hal.AllianceStationID;
import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Rotation2d;
import org.wpilib.simulation.DriverStationSim;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DriveMetrics;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Variation;
import frccourse.grader.api.Xbox;
import frccourse.world.Fault;
import java.util.ArrayList;
import java.util.List;

/**
 * Chapter 3.1 (Driving well): heading hold, snap-to-angle and the alliance helper, on the
 * template's swerve and the maple-sim drive world (real time). Driver controller (port 0): left
 * stick drive, right stick X turn, Start reset the heading, <b>POV up (held) snap</b> to the nearest
 * of the given angles ({@code SnapAngles}: 0°, 90°, 180°, 270°). (The snap was on the left trigger
 * while Phase 3 was drafted; chapter 2.1's intake has that trigger.)
 *
 * <ul>
 *   <li>{@code strafe}: turn, let go, then strafe left, right and diagonally; a defender's bump
 *       spins the robot on the way. Check 3.1.2-hold: the worst true heading change from where the
 *       robot settled after the turn (1.5 s after the bump excluded: the robot is allowed to
 *       recover).
 *   <li>{@code snap}: the robot starts facing just past ±180°, snaps (to 180°, across the wrap),
 *       turns by stick, snaps again. Checks 3.1.3-snap (worst true heading error at the end of each
 *       snap), 3.1.3-short (worst extra turning beyond the shortest turn).
 *   <li>{@code blue}, {@code red}: the robot stays on between matches: a short practice run on the
 *       other alliance, disable, then the driver station switches to the alliance under test; the
 *       robot sits near the alliance's start pose (red = blue's pose rotated about the field's
 *       centre), the driver pushes forward, then left, presses Start and pushes forward again. Checks 3.1.4-blue / 3.1.4-red: the worst angle between where the robot really went
 *       and where the driver pushed (forward = away from your own driver station).
 * </ul>
 *
 * World features: the default drive (maple-sim), no game pieces; the robot drives, so {@code
 * inPickupZone(null)}. The strafe bump is a one-off {@code Fault.Bump} (a defender), not the
 * random-shove option (that's 4.1's odometry drift). Times are relative to the same run (no
 * absolute positions graded: real-time stick inputs land at a random phase of the 20 ms loop).
 */
public final class Scenarios implements ChapterScenarios {
  static final String HEADING = "Drive/HeadingDegrees";
  static final String ODOMETRY = "Odometry/Robot";
  static final double FIELD_X = 8.0, FIELD_Y = 6.0;
  static final double[] SNAP_ANGLES = {0, 90, 180, 270};
  static final double SNAP_HOLD_S = 1.6;
  /** After the bump the robot gets this long to turn back before heading hold is graded again. */
  static final double RECOVER_S = 1.5;

  /** The snap: POV up held, then let go. */
  static DsScript snap(DsScript ds, String mark) {
    return ds.mark(mark).pov(Xbox.DRIVER, Xbox.POV_UP).waitS(SNAP_HOLD_S).mark(mark + ":end")
        .pov(Xbox.DRIVER, Xbox.POV_CENTER);
  }

  static void alliance(DsScript ds, boolean red) {
    ds.world(
        red ? "the driver station says red" : "the driver station says blue",
        w -> {
          DriverStationSim.setAllianceStationId(red ? AllianceStationID.RED_1 : AllianceStationID.BLUE_1);
          DriverStationSim.notifyNewData();
        });
  }

  /** The field's rotational symmetry (the course's convention): (x, y, θ) → (8 − x, 6 − y, θ + 180°). */
  static Pose2d flip(Pose2d p) {
    return new Pose2d(FIELD_X - p.getX(), FIELD_Y - p.getY(), p.getRotation().plus(Rotation2d.PI));
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "strafe",
        (s, v) -> {
          double turn = v.uniform(-0.45, -0.55, 0.45, "turn stick %.2f");
          double strafe = v.uniform(0.8, 0.6, 0.9, "strafe stick %.2f");
          double spin = v.pick("bumped %s°/s", 400.0, -450.0, -350.0, 350.0, 450.0);
          s.realtime()
              .timeoutS(60)
              .world(w -> w.gamePieces(false).inPickupZone(null).startPose(new Pose2d(4.0, 1.0, Rotation2d.ZERO)))
              .script(
                  ds -> {
                    ds.enable().waitS(0.8).mark("turn");
                    ds.axis(Xbox.DRIVER, Xbox.RIGHT_X, turn).waitS(0.5).axis(Xbox.DRIVER, Xbox.RIGHT_X, 0);
                    ds.mark("released").waitS(0.7).mark("held");
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, -strafe).waitS(1.1); // field +y
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, 0).waitS(0.3);
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, strafe).waitS(0.5); // field -y
                    ds.mark("bump").fault(new Fault.Bump(0.3, 90, spin)).waitS(0.6);
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, 0).waitS(0.3);
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, -0.6).axis(Xbox.DRIVER, Xbox.LEFT_Y, -0.6).waitS(0.8);
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, 0).axis(Xbox.DRIVER, Xbox.LEFT_Y, 0).waitS(1.2).mark("end");
                  });
        });

    c.scenario(
        "snap",
        (s, v) -> {
          // Every seed starts just on the negative side of ±180° so snapping to 180° (+π in 2027's
          // wrapped Rotation2d) always crosses the wrap boundary.
          double h0 = v.pick("started facing %s°", -165.0, -170.0, -160.0, -155.0, -172.0);
          double turn = v.uniform(-0.4, -0.45, -0.35, "turn stick %.2f");
          s.realtime()
              .timeoutS(60)
              .world(w -> w.gamePieces(false).inPickupZone(null).startPose(new Pose2d(4.0, 3.0, Rotation2d.fromDegrees(h0))))
              .script(
                  ds -> {
                    ds.enable().waitS(0.8);
                    snap(ds, "snap:1").waitS(0.4);
                    ds.axis(Xbox.DRIVER, Xbox.RIGHT_X, turn).waitS(0.9).axis(Xbox.DRIVER, Xbox.RIGHT_X, 0).waitS(0.7);
                    snap(ds, "snap:2").waitS(0.4);
                    ds.axis(Xbox.DRIVER, Xbox.RIGHT_X, -turn).waitS(0.35).axis(Xbox.DRIVER, Xbox.RIGHT_X, 0).waitS(0.7);
                    snap(ds, "snap:3").waitS(0.3).mark("end");
                  });
        });

    for (boolean red : new boolean[] {false, true}) {
      c.scenario(red ? "red" : "blue", (s, v) -> allianceScenario(s, v, red));
    }

    c.metric("3.1.2-hold", Scenarios::hold);
    c.metric("3.1.3-snap", run -> snapMetric(run, false));
    c.metric("3.1.3-short", run -> snapMetric(run, true));
    c.metric("3.1.4-blue", run -> directions(run, false));
    c.metric("3.1.4-red", run -> directions(run, true));
  }

  static void allianceScenario(frccourse.grader.api.ScenarioSpec s, Variation v, boolean red) {
    double x = v.uniform(1.5, 1.2, 2.5, "start x %.1f");
    double y = v.uniform(1.5, 1.2, 4.0, "start y %.1f");
    double push = v.uniform(0.65, 0.55, 0.8, "stick %.2f");
    Pose2d blueStart = new Pose2d(x, y, Rotation2d.ZERO);
    Pose2d start = red ? flip(blueStart) : blueStart;
    s.realtime()
        .timeoutS(60)
        .world(w -> w.gamePieces(false).inPickupZone(null).startPose(start))
        .script(
            ds -> {
              // The robot stays on between matches: first a practice run on the other alliance,
              // then the driver station switches alliances while it's disabled
              ds.waitS(0.3);
              alliance(ds, !red);
              ds.waitS(0.3).enable().waitS(0.6).mark("warmup");
              // (a diagonal: modules left at exactly 90° to the next push can dither, the given
              // swerve's optimize() flipping between the two ways round, and barely move)
              ds.axis(Xbox.DRIVER, Xbox.LEFT_X, -0.35).axis(Xbox.DRIVER, Xbox.LEFT_Y, -0.35).waitS(0.4);
              ds.axis(Xbox.DRIVER, Xbox.LEFT_X, 0).axis(Xbox.DRIVER, Xbox.LEFT_Y, 0).waitS(0.5);
              ds.disable().waitS(0.5);
              alliance(ds, red);
              // after a re-enable the simulated Talons can take a moment to follow again: wait
              ds.waitS(0.5).enable().waitS(1.5);
              // a first, ungraded push: in the simulator the first push after the re-enable
              // sometimes barely moves the robot (seen on CI, cause not found yet)
              ds.mark("settle").axis(Xbox.DRIVER, Xbox.LEFT_Y, -0.5).waitS(0.5).axis(Xbox.DRIVER, Xbox.LEFT_Y, 0).waitS(0.8);
              segment(ds, "dir:forward", Xbox.LEFT_Y, -push);
              segment(ds, "dir:left", Xbox.LEFT_X, -push);
              ds.press(Xbox.START).waitS(0.3);
              segment(ds, "dir:forward-after-start", Xbox.LEFT_Y, -push);
              ds.mark("end");
            });
  }

  static void segment(DsScript ds, String mark, int axis, double value) {
    ds.mark(mark).axis(Xbox.DRIVER, axis, value).waitS(0.7).axis(Xbox.DRIVER, axis, 0).waitS(0.5);
    ds.mark(mark + ":end");
  }

  // ---------------------------------------------------------------- helpers

  static double wrap(double deg) {
    double d = Math.IEEEremainder(deg, 360.0);
    return d <= -180 ? d + 360 : d;
  }

  /** The true heading, unwrapped (continuous through ±180°), sampled every 2 ms. */
  static TimeSeries unwrapped(RunContext run, double from, double to) {
    TimeSeries h = run.truth(HEADING, from, to, 0.002);
    double[] u = new double[h.v().length];
    for (int i = 0; i < u.length; i++) {
      u[i] = i == 0 ? h.v()[0] : u[i - 1] + wrap(h.v()[i] - h.v()[i - 1]);
    }
    return new TimeSeries("World/Drive/HeadingDegrees (unwrapped)", h.t(), u);
  }

  static Graph headingGraph(RunContext run, String title, double from, double to) {
    Graph g = new Graph(title, "heading (deg)").add(run.truth(HEADING, from, to, 0.005).map("World/Drive/HeadingDegrees", x -> x), Graph.Style.TRUTH);
    TimeSeries r = run.logged(ODOMETRY + "/rotation");
    if (r != null) g.add(r.map("Odometry/Robot heading (deg)", Math::toDegrees).window(from, to), Graph.Style.MEASURED);
    return g;
  }

  // ---------------------------------------------------------------- 3.1.2 heading hold

  /**
   * Worst |true heading − the heading at "held"| from "held" to the end, leaving out {@value
   * #RECOVER_S} s after the bump (the robot gets that long to turn back). No hold = the bump's turn
   * stays.
   */
  static Measurement hold(RunContext run) {
    double held = run.markS("held"), bump = run.markS("bump"), end = run.markS("end");
    double ref = run.truthAt(HEADING, held);
    TimeSeries h = run.truth(HEADING, held, end, 0.005);
    double worst = 0, at = held;
    for (int i = 0; i < h.t().length; i++) {
      double t = h.t()[i];
      if (t > bump - 0.05 && t < bump + RECOVER_S) continue;
      double e = Math.abs(wrap(h.v()[i] - ref));
      if (e > worst) {
        worst = e;
        at = t;
      }
    }
    double from = run.markS("turn") - 0.3;
    Graph g = headingGraph(run, "Heading while strafing (turned, let go, strafed; bumped)", from, end);
    g.add(new TimeSeries("heading when settled", new double[] {held, end}, new double[] {ref, ref}), Graph.Style.SETPOINT);
    Measurement m = Measurement.of(worst).window(Math.max(held, at - 0.5), Math.min(end, at + 0.5)).graph(g);
    double afterBump = Math.abs(wrap(run.truthAt(HEADING, end) - ref));
    double bumpTurn = Math.abs(wrap(run.truthAt(HEADING, bump + 0.4) - run.truthAt(HEADING, bump)));
    // the pattern: the bump's turn is still there at the end (nothing pulled it back)
    if (worst > 5 && afterBump > 0.6 * bumpTurn && bumpTurn > 5) m.pattern("no-hold");
    // turned back toward where the stick was released, not where the robot settled
    double releasedAt = run.truthAt(HEADING, run.markS("released"));
    if (worst > 5 && Math.abs(wrap(run.truthAt(HEADING, end) - releasedAt)) < 2.0 && Math.abs(wrap(ref - releasedAt)) > 5) {
      m.pattern("snapback");
    }
    return m;
  }

  // ---------------------------------------------------------------- 3.1.3 snap

  static double nearestSnap(double headingDeg) {
    double best = 0, bestErr = Double.POSITIVE_INFINITY;
    for (double a : SNAP_ANGLES) {
      double e = Math.abs(wrap(a - headingDeg));
      if (e < bestErr) {
        bestErr = e;
        best = a;
      }
    }
    return best;
  }

  /**
   * For each snap (left trigger held {@value #SNAP_HOLD_S} s): the target is the set angle nearest
   * the heading when the trigger went down. {@code extra=false}: worst |true heading − target| over
   * the last 0.3 s of the hold. {@code extra=true}: worst (total degrees turned during the hold −
   * the shortest turn), so the long way round (or a big overshoot) shows.
   */
  static Measurement snapMetric(RunContext run, boolean extra) {
    List<String> snaps = new ArrayList<>();
    for (String k : run.marks().keySet()) {
      if (k.startsWith("snap:") && !k.endsWith(":end")) snaps.add(k);
    }
    double worst = 0;
    double[] win = {0, 0};
    boolean longWay = false;
    for (String k : snaps) {
      double a = run.markS(k), b = run.markS(k + ":end");
      double h0 = run.truthAt(HEADING, a);
      double target = nearestSnap(h0);
      double shortest = Math.abs(wrap(target - h0));
      double value;
      if (extra) {
        TimeSeries u = unwrapped(run, a, b);
        double travel = 0;
        for (int i = 1; i < u.v().length; i++) travel += Math.abs(u.v()[i] - u.v()[i - 1]);
        value = Math.max(0, travel - shortest);
        double net = u.v()[u.v().length - 1] - u.v()[0];
        if (Math.signum(net) != Math.signum(wrap(target - h0)) && Math.abs(net) > 90) longWay = true;
      } else {
        TimeSeries h = run.truth(HEADING, b - 0.3, b, 0.005);
        value = 0;
        for (double x : h.v()) value = Math.max(value, Math.abs(wrap(x - target)));
      }
      if (value > worst) {
        worst = value;
        win = new double[] {a, b};
      }
    }
    if (snaps.isEmpty()) return Measurement.of(Double.POSITIVE_INFINITY).note("the scenario has no snaps");
    double from = run.markS(snaps.get(0)) - 0.5, end = run.markS("end");
    Graph g = new Graph("Heading through three snaps (unwrapped, true)", "heading (deg)")
        .add(unwrapped(run, from, end), Graph.Style.TRUTH);
    Measurement m = Measurement.of(worst).window(win[0], win[1]).graph(g);
    if (extra && longWay) m.pattern("long-way");
    if (!extra && worst > 20) {
      // did it move at all while the trigger was held?
      double moved = 0;
      for (String k : snaps) {
        TimeSeries u = unwrapped(run, run.markS(k), run.markS(k + ":end"));
        moved = Math.max(moved, Math.abs(u.v()[u.v().length - 1] - u.v()[0]));
      }
      if (moved < 3) m.pattern("no-snap");
    }
    return m;
  }

  // ---------------------------------------------------------------- 3.1.4 alliance

  /**
   * For each stick push: the angle between where the robot really went (true displacement from
   * the push to 0.5 s after release) and where the driver pushed, in field terms (blue: forward =
   * +x, left = +y; red: forward = −x, left = −y). Worst over the pushes, in degrees.
   */
  static Measurement directions(RunContext run, boolean red) {
    double worst = 0;
    double[] win = {0, 0};
    String worstName = "";
    StringBuilder notes = new StringBuilder();
    for (String k : run.marks().keySet()) {
      if (!k.startsWith("dir:") || k.endsWith(":end")) continue;
      double a = run.markS(k), b = run.markS(k + ":end");
      double dx = run.truthAt("Drive/XMeters", b) - run.truthAt("Drive/XMeters", a);
      double dy = run.truthAt("Drive/YMeters", b) - run.truthAt("Drive/YMeters", a);
      double expected = (k.contains("left") ? 90 : 0) + (red ? 180 : 0);
      double moved = Math.hypot(dx, dy);
      double err = moved < 0.15 ? 180 : Math.abs(wrap(Math.toDegrees(Math.atan2(dy, dx)) - expected));
      notes.append(String.format("%s: %.2f m at %.0f°; ", k.substring(4), moved, Math.toDegrees(Math.atan2(dy, dx))));
      if (err > worst) {
        worst = err;
        win = new double[] {a, b};
        worstName = k.substring(4);
      }
    }
    double end = run.markS("end");
    Graph g = new Graph(
            (red ? "Red" : "Blue") + " alliance: where the robot went (true x, y) for forward, left, Start + forward",
            "position (m)")
        .add(run.truth("Drive/XMeters", 0, end, 0.01).map("World/Drive/XMeters", x -> x), Graph.Style.TRUTH)
        .add(run.truth("Drive/YMeters", 0, end, 0.01).map("World/Drive/YMeters", x -> x), Graph.Style.OTHER);
    Measurement m = Measurement.of(worst).window(win[0], win[1]).graph(g).note(notes.toString());
    if (worst > 90 && !worstName.isEmpty()) {
      m.pattern(worstName.equals("forward-after-start") ? "start-not-flipped" : "wrong-way");
    }
    return m;
  }
}
