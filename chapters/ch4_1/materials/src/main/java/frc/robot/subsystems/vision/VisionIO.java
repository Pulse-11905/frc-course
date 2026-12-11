// Based on AdvantageKit's vision template, Copyright (c) 2021-2026 Littleton Robotics
// (BSD license, see AdvantageKit-License.md).

package frc.robot.subsystems.vision;

import edu.wpi.first.math.geometry.Pose3d;
import org.littletonrobotics.junction.AutoLog;

/**
 * One camera's frames, as inputs (chapter 4.1). Given by the course: don't edit it.
 *
 * <p>Every frame that saw at least one AprilTag becomes one {@link CameraObservation}: where the
 * <b>camera</b> was on the field when the image was taken. Turning that into where the <b>robot</b>
 * was is your job (the camera isn't at the robot's center), in {@code Vision}.
 */
public interface VisionIO {
  @AutoLog
  class VisionIOInputs {
    /** False when the camera stopped answering (unplugged, crashed coprocessor). */
    public boolean connected = false;

    /** Every frame since the last loop, oldest first. */
    public CameraObservation[] observations = new CameraObservation[0];

    /** The tag IDs seen since the last loop. */
    public int[] tagIds = new int[0];
  }

  /**
   * One frame's estimate of where the camera was.
   *
   * @param timestampSeconds when the image was taken (the capture time, FPGA seconds: the same
   *     clock as {@code Timer.getFPGATimestamp()}), not when it arrived
   * @param fieldToCamera the camera's pose on the field (origin at the field's corner); with two or
   *     more tags it is solved from all of them at once, with one tag from that tag alone
   * @param tagCount how many tags the frame used
   * @param averageTagDistanceM the average distance from the camera to those tags
   * @param ambiguity single tag: PhotonVision's pose ambiguity (0 = sure, 1 = could be either of
   *     two poses); multi-tag: 0
   */
  record CameraObservation(
      double timestampSeconds,
      Pose3d fieldToCamera,
      int tagCount,
      double averageTagDistanceM,
      double ambiguity) {}

  default void updateInputs(VisionIOInputs inputs) {}
}
