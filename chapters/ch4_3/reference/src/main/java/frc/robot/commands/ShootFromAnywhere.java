package frc.robot.commands;

import edu.wpi.first.math.controller.PIDController;
import edu.wpi.first.math.filter.Debouncer;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.math.kinematics.ChassisSpeeds;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.drive.Drive;
import frc.robot.subsystems.shooter.ShotConstants;
import frc.robot.subsystems.shooter.ShotTable;
import frc.robot.util.Automation;
import org.littletonrobotics.junction.Logger;

/**
 * Aim at the goal and shoot the high shot from wherever the robot is (chapter 4.3). You write it;
 * bind it to the driver's POV left (held) in {@code RobotContainer}.
 */
public final class ShootFromAnywhere {
  /** Turn rate (rad/s) per radian of heading error. */
  private static final double AIM_KP = 5.0;

  /**
   * The slowest turn (rad/s) the aim asks for: below it the wheels' static friction wins and the
   * robot stops short of the goal's direction.
   */
  private static final double AIM_MIN_TURN_RAD_PER_S = 0.25;

  /** Aimed when the heading is this close to the goal's direction (deg)... */
  private static final double AIM_TOLERANCE_DEG = 1.0;

  /** ... for this long (s), so a heading passing through doesn't count. */
  private static final double AIM_SETTLE_S = 0.1;

  private ShootFromAnywhere() {}

  /** Chapter 4.3 task 3: aim the robot's front at the goal, then shoot at the table's RPM. */
  public static Command create(Drive drive, HighShot highShot) {
    PIDController heading = new PIDController(AIM_KP, 0.0, 0.0);
    heading.enableContinuousInput(-Math.PI, Math.PI);
    heading.setTolerance(Math.toRadians(AIM_TOLERANCE_DEG / 2));
    Debouncer aimed = new Debouncer(AIM_SETTLE_S, Debouncer.DebounceType.kRising);

    // Turn in place toward the goal (and keep holding the aim while shooting)
    Command aim =
        drive.run(
            () -> {
              Pose2d pose = drive.getPose();
              Rotation2d goal = directionToGoal(pose);
              double omega = heading.calculate(pose.getRotation().getRadians(), goal.getRadians());
              // Near the goal's direction the P term alone is too small to move the robot
              if (!heading.atSetpoint()) {
                omega = Math.copySign(Math.max(Math.abs(omega), AIM_MIN_TURN_RAD_PER_S), omega);
              }
              drive.runVelocity(new ChassisSpeeds(0.0, 0.0, omega));
              Logger.recordOutput(
                  "ShootFromAnywhere/HeadingErrorDeg", pose.getRotation().minus(goal).getDegrees());
            });

    // The high shot at the table's RPM for the distance when the shot starts (after the aim)
    Command shoot =
        highShot.at(
            () -> {
              double distance = distanceToGoal(drive.getPose());
              double rpm = ShotTable.rpmFor(distance);
              Logger.recordOutput("ShootFromAnywhere/DistanceM", distance);
              Logger.recordOutput("ShootFromAnywhere/Rpm", rpm);
              return rpm;
            });

    return Commands.runOnce(() -> aimed.calculate(false))
        .andThen(
            Commands.deadline(
                Commands.waitUntil(
                        () ->
                            aimed.calculate(
                                Math.abs(
                                        drive
                                            .getRotation()
                                            .minus(directionToGoal(drive.getPose()))
                                            .getDegrees())
                                    < AIM_TOLERANCE_DEG))
                    .andThen(shoot),
                aim))
        // An automatic feature (it turns the robot by itself): it stands down while the driver has
        // automation off (chapter 3.2), like the heading hold and the snap
        .onlyIf(Automation::enabled)
        .withName("ShootFromAnywhere");
  }

  /** The heading that points the robot's front at the goal. */
  static Rotation2d directionToGoal(Pose2d pose) {
    return ShotConstants.GOAL.minus(pose.getTranslation()).getAngle();
  }

  static double distanceToGoal(Pose2d pose) {
    return pose.getTranslation().getDistance(ShotConstants.GOAL);
  }
}
