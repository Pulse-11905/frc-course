package frccourse.scenarios.devtest;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DriveMetrics;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.Metrics;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.Xbox;
import frccourse.world.vision.VisionWorld;

/**
 * Developer smoke test for world v3 (drive) and v4 (vision), not a chapter: it proves the drive and
 * vision worlds run headless under the grader against the template's given swerve. Run it with
 * {@code course/tools/devtest_drive_vision.py} (assembles template + a small vision overlay, runs
 * these scenarios N times with ScenarioMain and prints the run-to-run spread).
 *
 * <ul>
 *   <li>{@code drive}: the template's stick drive: a full-speed launch, a strafe, a spin. Checks:
 *       {@code devtest-ghost} (worst odometry-vs-truth error, m), {@code devtest-ghost-end}, {@code
 *       devtest-final-x} (true x at the end: the run-to-run variation metric), {@code
 *       devtest-slip} (peak wheel slip on the launch, m/s), {@code devtest-tick} (mean world tick,
 *       ms).
 *   <li>{@code vision} (needs the photonlib vendordep + a vision IO in the robot): the robot is
 *       teleported 0.5 m away from where its odometry thinks it is; vision must pull the estimate
 *       back. {@code devtest-vision-before} (worst odometry error in the 0.5 s after the
 *       teleport), {@code devtest-vision-after} (odometry error 4 s later, m), {@code
 *       devtest-vision-frames} (frames the cameras published).
 * </ul>
 */
public final class Scenarios implements ChapterScenarios {
  static final String ODOMETRY = "Odometry/Robot";

  @Override
  public void define(Chapter c) {
    c.scenario(
        "drive",
        (s, v) ->
            s.realtime()
                .timeoutS(60)
                .world(w -> w.gamePieces(false).startPose(new Pose2d(1.5, 1.5, Rotation2d.kZero)))
                .script(
                    ds ->
                        ds.enable()
                            .waitS(1.0)
                            .mark("go")
                            .axis(Xbox.DRIVER, Xbox.LEFT_Y, -1.0) // full-speed launch toward +x
                            .waitS(1.2)
                            .mark("launched")
                            .axis(Xbox.DRIVER, Xbox.LEFT_Y, 0)
                            .axis(Xbox.DRIVER, Xbox.LEFT_X, -0.6) // strafe toward +y
                            .waitS(1.5)
                            .axis(Xbox.DRIVER, Xbox.LEFT_X, 0)
                            .axis(Xbox.DRIVER, Xbox.RIGHT_X, -0.5) // spin
                            .waitS(1.5)
                            .axis(Xbox.DRIVER, Xbox.RIGHT_X, 0)
                            .waitS(1.0)
                            .mark("end")));
    c.metric(
        "devtest-ghost",
        run -> {
          double[] e = DriveMetrics.maxPoseError(run, ODOMETRY, 0.04, run.markS("go"), run.markS("end"));
          return Measurement.of(e[0]).window(e[1] - 0.5, e[1] + 0.5).graph(ghostGraph(run));
        });
    c.metric(
        "devtest-ghost-end",
        run -> Measurement.of(DriveMetrics.poseErrorAt(run, ODOMETRY, 0.04, run.markS("end"))));
    c.metric("devtest-final-x", run -> Measurement.of(run.truthAt("Drive/XMeters", run.markS("end"))));
    c.metric(
        "devtest-slip",
        run -> Measurement.of(Metrics.peakAbs(run, "Drive/MaxSlipMps", run.markS("go"), run.markS("launched"))));
    c.metric("devtest-tick", run -> Measurement.of(run.world().meanTickMs()));

    c.scenario(
        "vision",
        (s, v) ->
            s.realtime()
                .timeoutS(60)
                .world(
                    w -> w.gamePieces(false).vision(true).startPose(new Pose2d(2.5, 3.0, Rotation2d.k180deg)))
                .script(
                    ds ->
                        ds.enable()
                            .waitS(0.5)
                            .world(
                                "teleport 0.5 m",
                                w -> w.drive().resetPose(new Pose2d(2.9, 2.7, Rotation2d.k180deg)))
                            .mark("start")
                            .waitS(4.0)
                            .mark("end")));
    c.metric(
        "devtest-vision-before", // the displacement as the odometry first sees it
        run ->
            Measurement.of(
                // no lag allowance: right after a teleport the lagged truth would still match
                DriveMetrics.maxPoseError(run, ODOMETRY, 0.0, run.markS("start"), run.markS("start") + 0.5)[0]));
    c.metric(
        "devtest-vision-after",
        run ->
            Measurement.of(DriveMetrics.poseErrorAt(run, ODOMETRY, 0.04, run.markS("end")))
                .graph(ghostGraph(run)));
    c.metric(
        "devtest-vision-frames",
        run -> {
          VisionWorld vw = run.world().vision();
          return Measurement.of(vw == null ? Double.NaN : vw.frames().size());
        });
  }

  static Graph ghostGraph(RunContext run) {
    return new Graph("Odometry vs truth", "m")
        .add(DriveMetrics.poseError(run, ODOMETRY, 0.04), Graph.Style.MEASURED)
        .add(run.truth("Drive/MaxSlipMps"), Graph.Style.OTHER);
  }
}
