package frc.robot.subsystems.vision;

import edu.wpi.first.math.Matrix;
import edu.wpi.first.math.geometry.Pose3d;
import edu.wpi.first.math.numbers.N1;
import edu.wpi.first.math.numbers.N3;
import edu.wpi.first.wpilibj2.command.CommandScheduler;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.littletonrobotics.junction.Logger;

/**
 * Logs every vision decision (chapter 4.2). Given by the course: don't edit it; the grader reads
 * its keys. Call {@link #accepted} or {@link #rejected} once for every observation {@code Vision}
 * looks at; the log is written once per loop, after every subsystem's {@code periodic()}.
 *
 * <p>Keys, every loop (arrays: one entry per decision that loop, oldest first):
 *
 * <ul>
 *   <li>{@code Vision/Decisions/TimestampsSeconds}, {@code /Cameras}, {@code /Results} ({@code
 *       ACCEPTED} or a {@link RejectReason} name), {@code /TagCounts}, {@code /StdDevXY}, {@code
 *       /StdDevHeading} (NaN when rejected);
 *   <li>{@code Vision/Decisions/AcceptedPoses}, {@code /RejectedPoses} (Pose3d[], for
 *       AdvantageScope's 3D field);
 *   <li>{@code Vision/Rejected/<REASON>} and {@code Vision/Accepted}: running counts.
 * </ul>
 */
public final class VisionDecisionLog {
  private static final List<Double> timestamps = new ArrayList<>();
  private static final List<String> cameras = new ArrayList<>();
  private static final List<String> results = new ArrayList<>();
  private static final List<Long> tagCounts = new ArrayList<>();
  private static final List<Double> stdXY = new ArrayList<>();
  private static final List<Double> stdHeading = new ArrayList<>();
  private static final List<Pose3d> acceptedPoses = new ArrayList<>();
  private static final List<Pose3d> rejectedPoses = new ArrayList<>();
  private static final Map<RejectReason, Long> rejectedCounts = new EnumMap<>(RejectReason.class);
  private static long acceptedCount = 0;
  private static boolean bound = false;

  private VisionDecisionLog() {}

  /** The observation was passed to the pose estimator with these standard deviations. */
  public static void accepted(
      String camera,
      VisionIO.CameraObservation observation,
      Pose3d robotPose,
      Matrix<N3, N1> stdDevs) {
    add(camera, observation, "ACCEPTED", stdDevs.get(0, 0), stdDevs.get(2, 0));
    acceptedPoses.add(robotPose);
    acceptedCount++;
  }

  /** The observation was thrown away, for this reason. */
  public static void rejected(
      String camera,
      VisionIO.CameraObservation observation,
      Pose3d robotPose,
      RejectReason reason) {
    add(camera, observation, reason.name(), Double.NaN, Double.NaN);
    rejectedPoses.add(robotPose);
    rejectedCounts.merge(reason, 1L, Long::sum);
  }

  private static void add(
      String camera,
      VisionIO.CameraObservation observation,
      String result,
      double xy,
      double heading) {
    bind();
    timestamps.add(observation.timestampSeconds());
    cameras.add(camera);
    results.add(result);
    tagCounts.add((long) observation.tagCount());
    stdXY.add(xy);
    stdHeading.add(heading);
  }

  /** Write the log after the subsystems' periodic() (the scheduler polls its button loop then). */
  private static synchronized void bind() {
    if (!bound) {
      bound = true;
      CommandScheduler.getInstance().getDefaultButtonLoop().bind(VisionDecisionLog::publish);
    }
  }

  private static void publish() {
    String p = "Vision/Decisions/";
    Logger.recordOutput(p + "TimestampsSeconds", timestamps.stream().mapToDouble(d -> d).toArray());
    Logger.recordOutput(p + "Cameras", cameras.toArray(String[]::new));
    Logger.recordOutput(p + "Results", results.toArray(String[]::new));
    Logger.recordOutput(p + "TagCounts", tagCounts.stream().mapToLong(l -> l).toArray());
    Logger.recordOutput(p + "StdDevXY", stdXY.stream().mapToDouble(d -> d).toArray());
    Logger.recordOutput(p + "StdDevHeading", stdHeading.stream().mapToDouble(d -> d).toArray());
    Logger.recordOutput(p + "AcceptedPoses", acceptedPoses.toArray(Pose3d[]::new));
    Logger.recordOutput(p + "RejectedPoses", rejectedPoses.toArray(Pose3d[]::new));
    for (RejectReason r : RejectReason.values()) {
      Logger.recordOutput("Vision/Rejected/" + r.name(), rejectedCounts.getOrDefault(r, 0L));
    }
    Logger.recordOutput("Vision/Accepted", acceptedCount);
    timestamps.clear();
    cameras.clear();
    results.clear();
    tagCounts.clear();
    stdXY.clear();
    stdHeading.clear();
    acceptedPoses.clear();
    rejectedPoses.clear();
  }
}
