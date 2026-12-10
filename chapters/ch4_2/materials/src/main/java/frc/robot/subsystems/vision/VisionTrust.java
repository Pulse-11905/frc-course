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
  private VisionTrust() {}

  /**
   * Chapter 4.2 task 2: the standard deviations of an accepted measurement: x and y (m), heading
   * (rad).
   *
   * @param tagCount how many tags the frame used
   * @param averageTagDistanceM the average camera-to-tag distance
   */
  public static Matrix<N3, N1> stdDevs(int tagCount, double averageTagDistanceM) {
    return VecBuilder.fill(0.1, 0.1, 0.2); // TODO: the rule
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
    return Optional.empty(); // TODO: the rules, each with its reason
  }
}
