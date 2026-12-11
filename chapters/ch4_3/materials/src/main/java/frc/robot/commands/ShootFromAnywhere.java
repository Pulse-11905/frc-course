package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import frc.robot.subsystems.drive.Drive;
import frc.robot.subsystems.shooter.ShotConstants;

/**
 * Aim at the goal and shoot the high shot from wherever the robot is (chapter 4.3). You write it;
 * bind it to the driver's POV left (held) in {@code RobotContainer}. Like every automatic feature,
 * it stands down while the driver has automation off ({@code frc.robot.util.Automation}, chapter
 * 3.2).
 */
public final class ShootFromAnywhere {
  private ShootFromAnywhere() {}

  /** Chapter 4.3 task 3: aim the robot's front at the goal, then shoot at the table's RPM. */
  public static Command create(Drive drive, HighShot highShot) {
    // TODO: the distance from the robot's pose, the aim, the RPM from ShotTable
    return highShot.at(ShotConstants.FIXED_HIGH_RPM);
  }
}
