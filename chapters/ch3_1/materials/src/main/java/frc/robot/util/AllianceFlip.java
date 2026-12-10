package frc.robot.util;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.math.geometry.Translation2d;

/**
 * Chapter 3.1: the one place that knows which alliance the robot is on. Every pose, point and
 * direction the code writes down is written from the <b>blue</b> alliance's side; on red, it goes
 * through here first. Nothing else in the robot reads the alliance or flips anything.
 *
 * <p>The course field (8 m × 6 m) is rotationally symmetric: red's view of it is blue's view turned
 * 180° about the field's centre (4 m, 3 m). Keep the class and method names: later chapters (4.4's
 * autos, 4.5's align) call them.
 *
 * <p>Your job: fill in the four methods. As given, they behave as if the robot were always blue.
 */
public final class AllianceFlip {
  private AllianceFlip() {}

  /** Field length (x) and width (y), meters (robot-spec.yml {@code field}). */
  public static final double FIELD_LENGTH_M = 8.0;

  public static final double FIELD_WIDTH_M = 6.0;

  /** True when the driver station says the robot is on the red alliance (right now). */
  public static boolean isRed() {
    return false;
  }

  /** A field point written from blue's side, as it is for the robot's alliance. */
  public static Translation2d apply(Translation2d blue) {
    return blue;
  }

  /** A field direction written from blue's side, as it is for the robot's alliance. */
  public static Rotation2d apply(Rotation2d blue) {
    return blue;
  }

  /** A field pose written from blue's side, as it is for the robot's alliance. */
  public static Pose2d apply(Pose2d blue) {
    return blue;
  }
}
