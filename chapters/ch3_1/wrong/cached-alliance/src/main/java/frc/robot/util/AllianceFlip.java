package frc.robot.util;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.math.geometry.Translation2d;
import edu.wpi.first.wpilibj.DriverStation;
import edu.wpi.first.wpilibj.DriverStation.Alliance;

/**
 * Chapter 3.1: the one place that knows which alliance the robot is on. Every pose, point and
 * direction the code writes down is written from the <b>blue</b> alliance's side; on red, it goes
 * through here first. Nothing else in the robot reads the alliance or flips anything.
 *
 * <p>The course field (8 m × 6 m) is rotationally symmetric: red's view of it is blue's view turned
 * 180° about the field's centre (4 m, 3 m). Keep the class and method names: later chapters (4.4's
 * autos, 4.5's align) call them.
 */
public final class AllianceFlip {
  private AllianceFlip() {}

  /** Field length (x) and width (y), meters (robot-spec.yml {@code field}). */
  public static final double FIELD_LENGTH_M = 8.0;

  public static final double FIELD_WIDTH_M = 6.0;

  /**
   * True when the driver station says the robot is on the red alliance (right now). Asked every
   * time, never remembered: the robot boots before the field tells it its alliance.
   */
  private static final boolean RED =
      DriverStation.getAlliance().orElse(Alliance.Blue) == Alliance.Red;

  public static boolean isRed() {
    return RED;
  }

  /** A field point written from blue's side, as it is for the robot's alliance. */
  public static Translation2d apply(Translation2d blue) {
    return isRed()
        ? new Translation2d(FIELD_LENGTH_M - blue.getX(), FIELD_WIDTH_M - blue.getY())
        : blue;
  }

  /** A field direction written from blue's side, as it is for the robot's alliance. */
  public static Rotation2d apply(Rotation2d blue) {
    return isRed() ? blue.plus(Rotation2d.kPi) : blue;
  }

  /** A field pose written from blue's side, as it is for the robot's alliance. */
  public static Pose2d apply(Pose2d blue) {
    return new Pose2d(apply(blue.getTranslation()), apply(blue.getRotation()));
  }
}
