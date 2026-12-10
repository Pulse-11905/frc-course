package frccourse.scenarios.ch4_4;

import edu.wpi.first.hal.AllianceStationID;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.networktables.NetworkTable;
import edu.wpi.first.networktables.NetworkTableInstance;
import edu.wpi.first.wpilibj.simulation.DriverStationSim;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DriveMetrics;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.ScenarioSpec;
import frccourse.grader.api.Variation;
import frccourse.grader.log.WpilogData;
import frccourse.scenarios.ch4_1.PoseChecks;
import frccourse.world.WorldEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Chapter 4.4 (Autonomous): PathPlanner autos, named commands, a safe default with an alert, the
 * alliance flip. Real time, vision on, the robot placed off its intended start pose ({@code
 * startPoseNoise}, from this chapter on), the pickup zone real ({@code inPickupZone(null)}). Every
 * run first homes the elevator in teleop ({@link frccourse.scenarios.ch3_2.Scenarios#startSafe}: arm down, home, stow), then
 * disables: the pre-match routine.
 *
 * <ul>
 *   <li>{@code auto}: blue. Disabled with nothing chosen for 1 s, then "Two Piece" is chosen on the
 *       dashboard, then autonomous for 14 s. Checks 4.4.2-path (how far the true robot strays from
 *       PathPlanner's setpoint, {@code Odometry/TrajectorySetpoint}, while it follows a path in
 *       autonomous, from 1.5 s into each path: the worst 0.5 s average), 4.4.3-events (of: the preloaded ball shot, a ball
 *       picked up, that ball shot, how many didn't happen) and 4.4.3-alert (how many dashboard
 *       alerts were on with nothing chosen and went off once an auto was chosen).
 *   <li>{@code nothing}: autonomous with nothing chosen. Check 4.4.3-default (how far the robot
 *       moves).
 *   <li>{@code red}: like {@code auto}, on the red alliance from the mirrored start. Check
 *       4.4.4-red (path following, as 4.4.2-path). The course world has one goal and one pickup
 *       zone (blue's), so only the path is graded on red.
 *   <li>{@code timed}: the pain (task 1), no check: "Timed" chosen, 6 s of autonomous. Students run
 *       it on a few hidden seeds and compare where the robot ends up and whether the shot scores.
 * </ul>
 *
 * Hidden variations: each seed places the robot elsewhere around the start pose.
 */
public final class Scenarios implements ChapterScenarios {
  static final Pose2d BLUE_START = new Pose2d(2.0, 3.0, Rotation2d.k180deg);
  static final double FIELD_X = 8.0, FIELD_Y = 6.0;
  static final String SETPOINT = "Odometry/TrajectorySetpoint";
  static final String ALERT_CLEARED = "alert cleared";

  /** The dashboard alerts shown with nothing chosen (filled by the script, same JVM). */
  static volatile Set<String> alertsWithNothing = Set.of();

  @Override
  public void define(Chapter c) {
    c.scenario("auto", (s, v) -> auto(s, v, false, "Two Piece", 14.0));
    c.metric("4.4.2-path", Scenarios::path);
    c.metric("4.4.3-events", Scenarios::events);
    c.metric("4.4.3-alert", Scenarios::alert);
    c.scenario("nothing", (s, v) -> auto(s, v, false, null, 14.0));
    c.metric("4.4.3-default", Scenarios::stayed);
    c.scenario("red", (s, v) -> auto(s, v, true, "Two Piece", 14.0));
    c.metric("4.4.4-red", Scenarios::path);
    c.scenario("timed", (s, v) -> auto(s, v, false, "Timed", 6.0));
  }

  /** The rotational flip on the course field (chapter 3.1's alliance helper, PathPlanner's rule). */
  static Pose2d flip(Pose2d p) {
    return new Pose2d(
        FIELD_X - p.getX(), FIELD_Y - p.getY(), p.getRotation().plus(Rotation2d.k180deg));
  }

  /** The {@code auto}/{@code red}/{@code nothing} set-up with 14 s of autonomous (M4 reuses it). */
  public static void auto(ScenarioSpec s, Variation v, boolean red, String choice) {
    auto(s, v, red, choice, 14.0);
  }

  public static void auto(ScenarioSpec s, Variation v, boolean red, String choice, double autoS) {
    Pose2d start = red ? flip(BLUE_START) : BLUE_START;
    s.realtime()
        .timeoutS(60)
        .world(
            w ->
                w.gamePieces(true)
                    .preloadPiece(true)
                    .piecesAvailable(3)
                    .inPickupZone(null)
                    .vision(true)
                    .startPose(start)
                    .startPoseNoise(0.10, 3))
        .script(ds -> script(ds, red, choice, autoS));
  }

  static void script(DsScript ds, boolean red, String choice, double autoS) {
    // the alliance, explicitly (the simulated DS's own default isn't blue)
    ds.world(red ? "red alliance" : "blue alliance", w -> alliance(red));
    // Before the match, as the pre-match routine would: the elevator homed in teleop (the arm down
    // first: the interlock refuses homing under a raised arm), then stowed. The autos' intake and
    // shots move it through the student's superstructure, which refuses an un-homed elevator.
    ds.waitS(0.5);
    frccourse.scenarios.ch3_2.Scenarios.startSafe(ds);
    ds.disable().waitS(0.5);
    // disabled with nothing chosen, as the robot sits on the field before the match
    ds.waitS(1.0).world("read the alerts", w -> alertsWithNothing = alerts());
    if (choice != null) {
      ds.world("choose " + choice, w -> choose(choice))
          // an alert that was on with nothing chosen should go off now
          .waitUntil(ALERT_CLEARED, w -> !cleared().isEmpty(), 1.0);
    }
    ds.enableAutonomous().mark("auto").waitS(autoS).mark("end").disable().waitS(0.3);
  }

  static void alliance(boolean red) {
    DriverStationSim.setAllianceStationId(red ? AllianceStationID.Red1 : AllianceStationID.Blue1);
    DriverStationSim.notifyNewData();
  }

  /** Pick an auto on the dashboard (AdvantageKit's LoggedDashboardChooser "Auto Choices"). */
  static void choose(String name) {
    NetworkTableInstance.getDefault()
        .getTable("SmartDashboard")
        .getSubTable("Auto Choices")
        .getEntry("selected")
        .setString(name);
  }

  /** The warnings and errors WPILib's {@code Alert}s show on the dashboard now (group "Alerts"). */
  static Set<String> alerts() {
    NetworkTable t = NetworkTableInstance.getDefault().getTable("SmartDashboard/Alerts");
    Set<String> out = new HashSet<>();
    out.addAll(Arrays.asList(t.getEntry("warnings").getStringArray(new String[0])));
    out.addAll(Arrays.asList(t.getEntry("errors").getStringArray(new String[0])));
    return out;
  }

  /** The alerts that were on with nothing chosen and are off now. */
  static Set<String> cleared() {
    Set<String> gone = new HashSet<>(alertsWithNothing);
    gone.removeAll(alerts());
    return gone;
  }

  /** True robot vs PathPlanner's setpoint at every loop of autonomous where it logged one. */
  public static TimeSeries tracking(RunContext run) {
    WpilogData.Series x = DriveMetrics.series(run, SETPOINT, "x");
    WpilogData.Series y = DriveMetrics.series(run, SETPOINT, "y");
    if (x == null || y == null) return null;
    double auto = run.markS("auto"), end = run.markS("end");
    List<double[]> pts = new ArrayList<>();
    for (int i = 0; i < Math.min(x.t.size(), y.t.size()); i++) {
      double t = run.toS(x.t.get(i));
      if (t < auto || t > end) continue;
      double ex = x.v.get(i) - run.truthAt("Drive/XMeters", t);
      double ey = y.v.get(i) - run.truthAt("Drive/YMeters", t);
      if (!Double.isNaN(ex) && !Double.isNaN(ey)) pts.add(new double[] {t, Math.hypot(ex, ey)});
    }
    double[] t = new double[pts.size()], e = new double[pts.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = pts.get(i)[0];
      e[i] = pts.get(i)[1];
    }
    return new TimeSeries("true robot vs the path's setpoint (m)", t, e);
  }

  /** A path starts when the setpoint appears after a pause this long (s). */
  static final double PATH_GAP_S = 0.15;

  /**
   * The first part of every path isn't graded (s): PathPlanner starts a path at the pose it was
   * drawn from, and the robot, placed off its start pose, joins it from where it really is (the
   * error closes, then peaks 0.7-0.9 s in as the setpoint accelerates away, then settles).
   */
  static final double JOIN_S = 1.5;

  /** {@code err} without its samples in the first {@link #JOIN_S} of each path. */
  static TimeSeries joined(TimeSeries err) {
    List<double[]> pts = new ArrayList<>();
    double start = Double.NEGATIVE_INFINITY, prev = Double.NEGATIVE_INFINITY;
    for (int i = 0; i < err.t().length; i++) {
      double t = err.t()[i];
      if (t - prev > PATH_GAP_S) start = t;
      prev = t;
      if (t - start >= JOIN_S) pts.add(new double[] {t, err.v()[i]});
    }
    double[] t = new double[pts.size()], v = new double[pts.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = pts.get(i)[0];
      v[i] = pts.get(i)[1];
    }
    return new TimeSeries("graded: once on the path (m)", t, v);
  }

  public static Measurement path(RunContext run) {
    TimeSeries err = tracking(run);
    Graph g = new Graph("Following the path", "m");
    if (err == null || err.t().length == 0) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g.add(PoseChecks.error(run), Graph.Style.OTHER))
          .pattern("no-path")
          .note("the robot logged no Odometry/TrajectorySetpoint in autonomous");
    }
    TimeSeries graded = joined(err);
    g.add(err, Graph.Style.OTHER)
        .add(graded, Graph.Style.MEASURED)
        .add(PoseChecks.error(run), Graph.Style.OTHER)
        .limitLine(true);
    // A path that starts far from the robot is the wrong path (not flipped, or drawn elsewhere),
    // even if the robot then drives over to it: that distance is the value
    double[] far = farthestStart(err);
    if (far[0] > FAR_START_M) {
      return Measurement.of(far[0])
          .window(far[1], far[1] + 0.5)
          .graph(g)
          .pattern("far-start")
          .note(String.format("a path started %.2f m from the robot", far[0]));
    }
    if (graded.t().length < 25) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .pattern("no-path")
          .note("the paths in autonomous were too short to grade (under 1.5 s each)");
    }
    double[] w =
        PoseChecks.worstRollingMean(
            graded, 0.5, graded.t()[0] - 0.5, graded.t()[graded.t().length - 1]);
    return Measurement.of(w[0])
        .window(w[1] - 0.5, w[1])
        .note(String.format("farthest path start from the robot: %.2f m", far[0]))
        .graph(g);
  }

  /**
   * A path may start at most this far from the true robot (m): the placement error (0.10 m sd per
   * axis) plus margin. Farther means the robot was sent along the wrong path.
   */
  static final double FAR_START_M = 0.75;

  /** {farthest error at the first sample of a path (m), its time}. */
  static double[] farthestStart(TimeSeries err) {
    double worst = 0, at = err.t()[0], prev = Double.NEGATIVE_INFINITY;
    for (int i = 0; i < err.t().length; i++) {
      if (err.t()[i] - prev > PATH_GAP_S && err.v()[i] > worst) {
        worst = err.v()[i];
        at = err.t()[i];
      }
      prev = err.t()[i];
    }
    return new double[] {worst, at};
  }

  static Measurement events(RunContext run) {
    List<WorldEvent> shots = run.events("shot");
    List<WorldEvent> held = run.events("held");
    double auto = run.markS("auto");
    double end = run.markS("end");
    boolean preload = false, pickup = false, second = false;
    double heldAt = Double.NaN;
    for (WorldEvent e : held) {
      double t = run.toS(e.timeUs());
      if (t >= auto && t <= end && !pickup) {
        pickup = true;
        heldAt = t;
      }
    }
    for (WorldEvent e : shots) {
      double t = run.toS(e.timeUs());
      if (t < auto || t > end) continue;
      if (!pickup || t < heldAt) preload = true;
      else second = true;
    }
    int missing = (preload ? 0 : 1) + (pickup ? 0 : 1) + (second ? 0 : 1);
    Graph g =
        new Graph("The auto's events", "")
            .add(
                run.truth("GamePiece/State").map("ball state (0 none, 1 intaking, 2 held)", x -> x),
                Graph.Style.TRUTH)
            .add(run.truth("GamePiece/Shots"), Graph.Style.MEASURED);
    Measurement m =
        Measurement.of(missing)
            .window(auto, end)
            .graph(g)
            .note("preload shot " + preload + ", pickup " + pickup + ", second shot " + second);
    if (!preload && !pickup && !second) return m.pattern("nothing-happened");
    if (!pickup) return m.pattern("no-pickup");
    return m;
  }

  /**
   * How many alerts were on while nothing was chosen and went off within 1 s of choosing "Two
   * Piece": at least one means the dashboard warns about a forgotten choice, and only then.
   */
  static Measurement alert(RunContext run) {
    int n = run.hasMark(ALERT_CLEARED + ":timeout") ? 0 : cleared().size();
    Measurement m =
        Measurement.of(n).note("alerts with nothing chosen: " + alertsWithNothing);
    if (alertsWithNothing.isEmpty()) return m.pattern("no-alert");
    return n == 0 ? m.pattern("alert-stays") : m;
  }

  static Measurement stayed(RunContext run) {
    double auto = run.markS("auto"), end = run.markS("end");
    double x0 = run.truthAt("Drive/XMeters", auto), y0 = run.truthAt("Drive/YMeters", auto);
    TimeSeries x = run.truth("Drive/XMeters", auto, end, 0.02);
    TimeSeries y = run.truth("Drive/YMeters", auto, end, 0.02);
    double[] d = new double[x.t().length];
    double worst = 0;
    for (int i = 0; i < d.length; i++) {
      d[i] = Math.hypot(x.v()[i] - x0, y.v()[i] - y0);
      worst = Math.max(worst, d[i]);
    }
    return Measurement.of(worst)
        .window(auto, end)
        .graph(
            new Graph("Autonomous with nothing chosen", "m")
                .add("distance moved", Graph.Style.TRUTH, x.t(), d)
                .limitLine(true));
  }
}
