package frc.robot.commands;

import frc.robot.subsystems.drive.Drive;
import frc.robot.subsystems.shooter.ShotConstants;
import org.wpilib.command2.Command;
import org.wpilib.command2.Commands;
import org.wpilib.math.kinematics.ChassisVelocities;

/**
 * The pain of chapter 4.4: an auto by the clock. Given by the course: don't edit it. Back away from
 * the goal for 1 s at 1 m/s (robot-relative: the robot starts facing the goal), then shoot at the
 * fixed RPM. Where it ends up depends on where it started and how the wheels gripped.
 */
public final class TimedAuto {
  private TimedAuto() {}

  /**
   * @param drive the drive
   * @param highShot your high shot (chapter 4.3)
   */
  public static Command create(Drive drive, HighShot highShot) {
    return Commands.sequence(
            drive
                .run(() -> drive.runVelocity(new ChassisVelocities(-1.0, 0.0, 0.0)))
                .withTimeout(1.0),
            drive.runOnce(drive::stop),
            highShot.at(ShotConstants.FIXED_HIGH_RPM))
        .withName("TimedAuto");
  }
}
