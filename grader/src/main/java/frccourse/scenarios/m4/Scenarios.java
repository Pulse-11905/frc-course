package frccourse.scenarios.m4;

import org.wpilib.hardware.hal.AllianceStationID;
import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Rotation2d;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.StringPublisher;
import org.wpilib.simulation.DriverStationSim;
import frccourse.grader.api.AutoChooser;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.ScenarioSpec;
import frccourse.grader.api.Variation;
import frccourse.grader.log.WpilogData;
import frccourse.scenarios.ch4_1.PoseChecks;
import frccourse.world.Fault;
import frccourse.world.WorldEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Milestone 4: the two-piece auto with vision on. The student's "Two Piece Vision" auto (their 4.4
 * paths and named commands, with 4.5's gated shot as the named command "AlignAndShoot"), chosen on
 * the dashboard, 15 s of autonomous on the blue alliance, from a start placed by hand: the robot is
 * put 0.15–0.35 m and up to 10° off the start pose the auto assumes (public: 0.25 m, 5°). The pickup
 * zone is real ({@code inPickupZone(null)}). Before the match the elevator is homed (teleop, operator
 * X, as 4.5's scenarios do), the way a pre-match routine leaves the robot; then autonomous.
 *
 * <ul>
 *   <li>{@code two-piece}: checks M4.1-scored (of the two balls, how many didn't score high during
 *       autonomous), M4.1-gated (the worst true distance from the scoring pose at a shot in
 *       autonomous; a heading more than 4° off, or no shot at all, fails it) and M4.1-tracking (as
 *       4.4.2-path: the true robot against PathPlanner's setpoint; on a robot run, from the robot's
 *       own log, its estimate against the setpoint).
 * </ul>
 *
 * Hidden variations (only what Phase 4 taught): where the robot is placed (distance, direction,
 * heading) and, on some seeds, a share of bad vision frames of one 4.2 kind on both cameras.
 */
public final class Scenarios implements ChapterScenarios {
  /** The start pose the auto assumes = 4.5's scoring pose: 2 m in front of the goal, facing it. */
  static final Pose2d START = new Pose2d(2.0, 3.0, Rotation2d.PI);

  static final Pose2d SCORING = START;
  static final String AUTO = "Two Piece Vision";
  static final double AUTO_S = 15.0;
  /** A gated shot is taken within this true distance (m) and heading (deg) of the scoring pose. */
  static final double HEADING_LIMIT_DEG = 4.0;

  @Override
  public void define(Chapter c) {
    c.scenario("two-piece", Scenarios::twoPiece);
    c.metric("M4.1-scored", Scenarios::scored);
    c.metric("M4.1-gated", Scenarios::gated);
    c.metric("M4.1-tracking", frccourse.scenarios.ch4_4.Scenarios::path);
    c.robotLog("M4.1-tracking", Scenarios::robotTracking);
  }

  static void twoPiece(ScenarioSpec s, Variation v) {
    // Placed by hand: off the start pose the auto assumes, by a distance in some direction
    double off = v.uniform(0.25, 0.15, 0.35, "placed %.2f m");
    double dir = v.uniform(-37, -180, 180, "toward %.0f°");
    double turn = v.uniform(5, -10, 10, "turned %.0f°");
    Pose2d placed =
        new Pose2d(
            START.getX() + off * Math.cos(Math.toRadians(dir)),
            START.getY() + off * Math.sin(Math.toRadians(dir)),
            START.getRotation().plus(Rotation2d.fromDegrees(turn)));
    // Some hidden seeds: a share of bad frames of one kind (chapter 4.2's rules must reject them)
    String bad = v.pick("vision: %s", "clean", "clean", "far single tags", "ambiguous tags", "off-field frames");
    Fault.BadFrame kind =
        switch (bad) {
          case "far single tags" -> Fault.BadFrame.FAR_SINGLE_TAG;
          case "ambiguous tags" -> Fault.BadFrame.AMBIGUOUS;
          case "off-field frames" -> Fault.BadFrame.OFF_FIELD;
          default -> null;
        };
    s.realtime()
        .timeoutS(60)
        .world(
            w ->
                w.gamePieces(true)
                    .preloadPiece(true)
                    .piecesAvailable(3)
                    .inPickupZone(null)
                    .vision(true)
                    .startPose(placed))
        .script(
            ds -> {
              ds.world("blue alliance", w -> blue());
              ds.world("choose " + AUTO, w -> choose(AUTO));
              if (kind != null) ds.fault(new Fault.VisionBadFrames(kind, null, 0.2));
              // Before the match, as the pre-match routine would: arm down, the elevator homed
              // (operator X), stowed (3.2's hardened startSafe): the superstructure refuses to move an
              // elevator that isn't homed, and the interlock refuses homing under a raised arm
              ds.waitS(0.5);
              frccourse.scenarios.ch3_2.Scenarios.startSafe(ds);
              ds.disable().waitS(1.0).enableAutonomous().mark("auto").waitS(AUTO_S).mark("end").disable().waitS(0.3);
            });
  }

  static void blue() {
    DriverStationSim.setAllianceStationId(AllianceStationID.BLUE_1);
    DriverStationSim.notifyNewData();
  }

  private static StringPublisher chooser;

  /** Pick an auto on the dashboard (AdvantageKit's LoggedNetworkChooser "Auto Choices"). */
  static void choose(String name) {
    if (chooser == null) {
      chooser = NetworkTableInstance.getDefault().getStringTopic(AutoChooser.SELECT).publish();
    }
    chooser.set(name);
    NetworkTableInstance.getDefault().flush();
  }

  static List<WorldEvent> autoShots(RunContext run) {
    double auto = run.markS("auto"), end = run.markS("end");
    List<WorldEvent> out = new ArrayList<>();
    for (WorldEvent e : run.events("shot")) {
      double t = run.toS(e.timeUs());
      if (t >= auto && t <= end) out.add(e);
    }
    return out;
  }

  static Measurement scored(RunContext run) {
    double auto = run.markS("auto"), end = run.markS("end");
    int scored = 0;
    List<String> details = new ArrayList<>();
    for (WorldEvent e : autoShots(run)) {
      details.add(String.format("%.1f s: %s", run.toS(e.timeUs()) - auto, e.detail()));
      if (e.detail().startsWith("high")) scored++;
    }
    int missing = Math.max(0, 2 - scored);
    Graph g =
        new Graph("Two-piece auto: balls scored", "balls")
            .add(run.truth("GamePiece/Scored"), Graph.Style.MEASURED)
            .add(run.truth("GamePiece/Shots"), Graph.Style.TRUTH)
            .add(run.truth("GamePiece/State").map("ball state (0 none, 1 intaking, 2 held)", x -> x), Graph.Style.OTHER);
    Measurement m =
        Measurement.of(missing)
            .window(auto, end)
            .graph(g)
            .note(details.isEmpty() ? "no shot during autonomous" : String.join(" | ", details));
    if (details.isEmpty()) return m.pattern("no-shot");
    if (details.size() < 2) return m.pattern("one-shot");
    return missing > 0 ? m.pattern("missed") : m;
  }

  static TimeSeries distanceToScoring(RunContext run) {
    TimeSeries x = run.truth("Drive/XMeters"), y = run.truth("Drive/YMeters");
    double[] d = new double[x.t().length];
    for (int i = 0; i < d.length; i++) d[i] = Math.hypot(x.v()[i] - SCORING.getX(), y.v()[i] - SCORING.getY());
    return new TimeSeries("true distance from the scoring pose (m)", x.t(), d);
  }

  static Measurement gated(RunContext run) {
    double auto = run.markS("auto"), end = run.markS("end");
    Graph g = new Graph("Where the robot really was at each shot", "m").add(distanceToScoring(run), Graph.Style.TRUTH);
    TimeSeries ready = run.logged("AutoAlign/Ready");
    if (ready != null) g.add(ready.map("AutoAlign/Ready (1 = every gate open)", r -> r), Graph.Style.MEASURED);
    g.limitLine(true);
    List<WorldEvent> shots = autoShots(run);
    if (shots.isEmpty()) {
      return Measurement.of(Double.POSITIVE_INFINITY).window(auto, end).graph(g).pattern("no-shot")
          .note("no shot during autonomous");
    }
    double worst = 0, at = run.toS(shots.get(0).timeUs());
    StringBuilder notes = new StringBuilder();
    boolean turned = false;
    for (WorldEvent e : shots) {
      double t = run.toS(e.timeUs());
      double d = Math.hypot(run.truthAt("Drive/XMeters", t) - SCORING.getX(), run.truthAt("Drive/YMeters", t) - SCORING.getY());
      double h = Math.abs(Math.IEEEremainder(run.truthAt("Drive/HeadingDegrees", t) - SCORING.getRotation().getDegrees(), 360));
      notes.append(String.format("shot at %.1f s: %.3f m, %.1f° from the scoring pose; ", t - auto, d, h));
      if (h > HEADING_LIMIT_DEG) turned = true;
      if (d >= worst) {
        worst = d;
        at = t;
      }
    }
    Measurement m = Measurement.of(turned ? Double.POSITIVE_INFINITY : worst).window(at - 1.0, at + 0.2).graph(g).note(notes.toString());
    return m.pattern("off-pose"); // shown only when the check fails
  }

  /** Robot run: the robot's estimate against PathPlanner's setpoint, from its own log. */
  static Measurement robotTracking(WpilogData log) {
    String sx = log.resolve("Odometry/TrajectorySetpoint/x"), sy = log.resolve("Odometry/TrajectorySetpoint/y");
    String rx = log.resolve("Odometry/Robot/x"), ry = log.resolve("Odometry/Robot/y");
    if (sx == null || sy == null || rx == null || ry == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("no Odometry/TrajectorySetpoint or Odometry/Robot in the log");
    }
    WpilogData.Series x = log.get(sx), y = log.get(sy), ex = log.get(rx), ey = log.get(ry);
    int n = Math.min(x.t.size(), y.t.size());
    double[] t = new double[n], e = new double[n];
    for (int i = 0; i < n; i++) {
      long us = x.t.get(i);
      t[i] = us / 1e6;
      e[i] = Math.hypot(x.v.get(i) - ex.at(us), y.v.get(i) - ey.at(us));
    }
    var series = new TimeSeries("estimate vs the path's setpoint (m)", t, e);
    double[] w = n == 0 ? new double[] {Double.POSITIVE_INFINITY, 0} : PoseChecks.worstRollingMean(series, 0.5, t[0], t[n - 1]);
    return Measurement.of(w[0]).graph(new Graph("Robot run: following the path", "m").add(series, Graph.Style.MEASURED).limitLine(true));
  }
}
