package frc.robot.subsystems.vision;

import edu.wpi.first.math.geometry.Rotation3d;
import edu.wpi.first.math.geometry.Transform3d;

/**
 * The robot's cameras (chapter 4.1). You fill in the two mounts; the names are fixed.
 *
 * <p>The grader reads {@link #ROBOT_TO_FRONT} and {@link #ROBOT_TO_BACK} by name, so keep the names
 * and keep them {@code public static final}.
 */
public final class VisionConstants {
  /** Camera names in PhotonVision (robot-spec {@code vision.cameras}). */
  public static final String FRONT_NAME = "front";

  public static final String BACK_NAME = "back";

  // Chapter 4.1 task 2: where each camera sits on the robot, from robot-spec.yml vision.cameras
  // (robot frame: x forward, y left, z up, from the robot's center on the floor).
  // front: 0.25 m ahead of center, 0.30 m up, tilted up 20° (a negative pitch tilts up)
  public static final Transform3d ROBOT_TO_FRONT =
      new Transform3d(0.25, 0.0, 0.30, new Rotation3d(0.0, Math.toRadians(-20.0), 0.0));
  // back: 0.25 m behind center, 0.30 m up, tilted up 20°, turned to look backwards (yaw 180°)
  public static final Transform3d ROBOT_TO_BACK =
      new Transform3d(
          -0.25, 0.0, 0.30, new Rotation3d(0.0, Math.toRadians(-20.0), Math.toRadians(180.0)));

  private VisionConstants() {}
}
