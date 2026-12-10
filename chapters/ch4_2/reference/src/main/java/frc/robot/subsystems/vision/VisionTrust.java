package frc.robot.subsystems.vision;

import edu.wpi.first.math.Matrix;
import edu.wpi.first.math.VecBuilder;
import edu.wpi.first.math.geometry.Pose3d;
import edu.wpi.first.math.numbers.N1;
import edu.wpi.first.math.numbers.N3;
import java.util.Optional;

/**
 * How much to trust a vision measurement (chapter 4.2). You write both methods; {@code Vision}
 * calls them for every observation.
 *
 * <p>The grader calls {@link #stdDevs(int, double)} itself with made-up inputs, so keep its name,
 * parameters and return type.
 */
public final class VisionTrust {
  /** x/y standard deviation (m) of one tag seen from 1 m away; it grows with distance squared. */
  private static final double XY_STD_DEV_AT_1M = 0.02;

  /** Heading standard deviation (rad) of one tag's worth of multi-tag data at 1 m. */
  private static final double HEADING_STD_DEV_AT_1M = 0.06;

  /** "Don't use it at all": a single tag's heading flips too easily, the gyro knows better. */
  private static final double UNTRUSTED = 1e6;

  private VisionTrust() {}

  /**
   * Chapter 4.2 task 2: the standard deviations of an accepted measurement: x and y (m), heading
   * (rad).
   *
   * @param tagCount how many tags the frame used
   * @param averageTagDistanceM the average camera-to-tag distance
   */
  public static Matrix<N3, N1> stdDevs(int tagCount, double averageTagDistanceM) {
    // A tag's pixels shrink with distance squared, and more tags average the error down
    double factor = averageTagDistanceM * averageTagDistanceM / tagCount;
    double xy = XY_STD_DEV_AT_1M * factor;
    double heading = tagCount >= 2 ? HEADING_STD_DEV_AT_1M * factor : UNTRUSTED;
    return VecBuilder.fill(xy, xy, heading);
  }

  /**
   * Chapter 4.2 task 3: why this measurement must be thrown away, or empty to keep it.
   *
   * @param observation the camera's frame
   * @param robotPose the robot pose it implies (the camera's pose with the mount taken away)
   * @param nowSeconds the current FPGA time ({@code Timer.getFPGATimestamp()})
   */
  public static Optional<RejectReason> rejectReason(
      VisionIO.CameraObservation observation, Pose3d robotPose, double nowSeconds) {
    double margin = VisionLimits.FIELD_MARGIN_M;
    if (robotPose.getX() < -margin
        || robotPose.getX() > FieldTags.FIELD_LENGTH_M + margin
        || robotPose.getY() < -margin
        || robotPose.getY() > FieldTags.FIELD_WIDTH_M + margin) {
      return Optional.of(RejectReason.OFF_FIELD);
    }
    if (Math.abs(robotPose.getZ()) > VisionLimits.MAX_HEIGHT_M) {
      return Optional.of(RejectReason.TOO_HIGH);
    }
    if (observation.tagCount() == 1 && observation.ambiguity() > VisionLimits.MAX_AMBIGUITY) {
      return Optional.of(RejectReason.AMBIGUOUS);
    }
    if (nowSeconds - observation.timestampSeconds() > VisionLimits.MAX_AGE_S) {
      return Optional.of(RejectReason.STALE);
    }
    if (observation.tagCount() == 1
        && observation.averageTagDistanceM() > VisionLimits.MAX_SINGLE_TAG_DISTANCE_M) {
      return Optional.of(RejectReason.TOO_FAR);
    }
    return Optional.empty();
  }
}
