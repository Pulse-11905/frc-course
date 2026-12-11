package frccourse.scenarios.ch4_1;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.math.geometry.Transform3d;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.Fault;
import frccourse.world.RobotSpec;
import frccourse.world.vision.CourseField;

/**
 * Chapter 4.1 (Vision): camera mounts, the multi-tag measurement pipeline, drift kept bounded. All
 * real time, vision on (world v4), driven with the template's field-relative stick drive.
 *
 * <ul>
 *   <li>{@code cruise}: the robot stands at (3.0, 1.8) facing +x, the back camera off (the front camera sees tags 3 and 4); the true robot is moved ~0.4 m
 *       (odometry can't know), vision has 2.5 s to pull the estimate back, then the robot strafes
 *       across the goal and back twice at ~2.8 m/s. Checks 4.1.2-transforms (the student's
 *       {@code VisionConstants} against robot-spec, by reflection: a contract) and
 *       4.1.3-timestamp (how far the estimate trails the robot while cruising: a measurement
 *       stamped with the arrival time instead of the capture time lands where the robot was ~50 ms
 *       earlier).
 *   <li>{@code drift}: four laps of a 2.6 × 2 m rectangle with seeded shoves (the {@code bumps}
 *       drive option: the chassis moves, the wheels don't see it) on top of the template's slip and
 *       its nominal wheel radius. Check 4.1.4-drift (the estimate's average error over the run).
 * </ul>
 *
 * Hidden variations: teleport direction, cruise speed, start position, lap speed, how often the
 * robot is shoved.
 */
public final class Scenarios implements ChapterScenarios {
  static final String VISION_CONSTANTS = "frc.robot.subsystems.vision.VisionConstants";

  @Override
  public void define(Chapter c) {
    c.scenario(
        "cruise",
        (s, v) -> {
          double dx = v.uniform(0.30, -0.35, 0.35, "moved %.2f m in x");
          double dy = v.uniform(0.2, -0.1, 0.3, "and %.2f m in y");
          double stick = v.uniform(0.85, 0.75, 0.9, "cruise stick %.2f");
          Pose2d start = new Pose2d(3.0, 1.8, Rotation2d.kZero);
          s.realtime()
              .timeoutS(60)
              .world(w -> w.gamePieces(false).vision(true).startPose(start))
              .script(
                  ds -> {
                    // only the front camera: this check is about timestamps, not mounts (a wrong
                    // back mount is 4.1.2's and 4.1.4's business)
                    PoseChecks.blue(ds)
                        .fault(new Fault.CameraDead("back"))
                        .enable()
                        .waitS(0.5)
                        .world(
                            "the robot is moved; odometry doesn't know",
                            w -> w.drive().resetPose(new Pose2d(3.0 + dx, 1.8 + dy, Rotation2d.kZero)))
                        .waitS(2.5)
                        .mark("cruise");
                    for (int lap = 0; lap < 2; lap++) {
                      strafe(ds, -stick, 0.8).waitS(0.4);
                      strafe(ds, stick, 0.8).waitS(0.4);
                    }
                    ds.mark("end");
                  });
        });
    c.metric("4.1.2-transforms", Scenarios::transforms);
    c.metric("4.1.3-timestamp", Scenarios::timestamp);

    c.scenario(
        "drift",
        (s, v) -> {
          double x0 = v.uniform(2.0, 1.8, 2.4, "start x %.1f m");
          double stick = v.uniform(0.7, 0.65, 0.75, "lap stick %.2f");
          double bumpEvery = v.uniform(1.5, 1.2, 2.0, "shoved every %.1f s on average");
          s.realtime()
              .timeoutS(90)
              .world(
                  w ->
                      w.gamePieces(false)
                          .vision(true)
                          .startPose(new Pose2d(x0, 1.5, Rotation2d.kZero))
                          .driveOptions(o -> o.bumps(bumpEvery, 1.5)))
              .script(
                  ds -> {
                    PoseChecks.blue(ds).enable().waitS(1.0).mark("go");
                    for (int lap = 0; lap < 4; lap++) {
                      drive(ds, Xbox.LEFT_Y, -stick, 1.2);
                      drive(ds, Xbox.LEFT_X, -stick, 0.9);
                      drive(ds, Xbox.LEFT_Y, stick, 1.2);
                      drive(ds, Xbox.LEFT_X, stick, 0.9);
                    }
                    ds.waitS(1.0).mark("end");
                  });
        });
    c.metric("4.1.4-drift", Scenarios::drift);
  }

  /**
   * Strafe along y (field relative): a negative stick value drives toward +y. Stick values are the
   * template drive's ({@link PoseChecks#stick}).
   */
  static DsScript strafe(DsScript ds, double stick, double seconds) {
    return ds.axis(Xbox.DRIVER, Xbox.LEFT_X, PoseChecks.stick(stick))
        .waitS(seconds)
        .axis(Xbox.DRIVER, Xbox.LEFT_X, 0);
  }

  static DsScript drive(DsScript ds, int axis, double stick, double seconds) {
    return ds.axis(Xbox.DRIVER, axis, PoseChecks.stick(stick))
        .waitS(seconds)
        .axis(Xbox.DRIVER, axis, 0)
        .waitS(0.2);
  }

  static Measurement transforms(RunContext run) {
    RobotSpec spec = RobotSpec.course();
    double worst = 0;
    String pattern = null;
    String[][] cams = {{"front", "ROBOT_TO_FRONT"}, {"back", "ROBOT_TO_BACK"}};
    for (String[] cam : cams) {
      Object o = PoseChecks.robotField(VISION_CONSTANTS, cam[1]);
      if (!(o instanceof Transform3d mine)) {
        return Measurement.of(Double.POSITIVE_INFINITY)
            .note("no public static Transform3d " + cam[1] + " in VisionConstants");
      }
      Transform3d truth = CourseField.camera(spec, cam[0]).robotToCamera();
      double d = PoseChecks.mountDifferenceM(mine, truth);
      worst = Math.max(worst, d);
      if (d > 0.01 && pattern == null) pattern = mountPattern(mine, truth);
    }
    Measurement m = Measurement.of(worst);
    return pattern == null ? m : m.pattern(pattern);
  }

  /** Recognize the usual mount mistakes. */
  static String mountPattern(Transform3d mine, Transform3d truth) {
    double dYaw = Math.abs(Math.IEEEremainder(mine.getRotation().getZ() - truth.getRotation().getZ(), 2 * Math.PI));
    double dPitch = mine.getRotation().getY() - truth.getRotation().getY();
    double dPos = mine.getTranslation().getDistance(truth.getTranslation());
    if (dPos < 0.01 && Math.abs(dYaw - Math.PI) < 0.05 && Math.abs(dPitch) < 0.01) return "yaw-180";
    if (dPos < 0.01 && Math.abs(mine.getRotation().getY() + truth.getRotation().getY()) < 0.01 && dYaw < 0.05) {
      return "pitch-sign";
    }
    if (Math.abs(mine.getRotation().getY()) > 2 * Math.PI || Math.abs(mine.getRotation().getZ()) > 2 * Math.PI) {
      return "degrees";
    }
    return null;
  }

  static Measurement timestamp(RunContext run) {
    double from = run.markS("cruise"), to = run.markS("end");
    double settled = PoseChecks.error(run).at(from);
    Graph g = new Graph("Estimate trailing the robot while cruising", "m");
    if (!(settled <= 0.15)) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(from - 3.0, from)
          .graph(g.add(PoseChecks.error(run), Graph.Style.MEASURED))
          .pattern("no-measurements")
          .note(String.format("the estimate was still %.2f m off after 2.5 s standing in view of the tags", settled));
    }
    TimeSeries trail = PoseChecks.trailing(run, from, to, 1.0);
    double mean = trail.mean();
    Measurement m =
        Measurement.of(Double.isNaN(mean) ? Double.POSITIVE_INFINITY : mean)
            .window(from, to)
            .graph(
                g.add(trail, Graph.Style.MEASURED)
                    .add(PoseChecks.error(run).window(from, to), Graph.Style.OTHER)
                    .limitLine(true));
    return mean > 0.06 ? m.pattern("late") : m;
  }

  static Measurement drift(RunContext run) {
    double from = run.markS("go"), to = run.markS("end");
    TimeSeries err = PoseChecks.error(run).window(from, to);
    double mean = err.mean();
    return Measurement.of(Double.isNaN(mean) ? Double.POSITIVE_INFINITY : mean)
        .window(from, to)
        .graph(
            new Graph("Estimate vs truth over the drift run", "m")
                .add(err, Graph.Style.MEASURED)
                .add(run.truth("Drive/MaxSlipMps"), Graph.Style.OTHER)
                .limitLine(true));
  }
}
