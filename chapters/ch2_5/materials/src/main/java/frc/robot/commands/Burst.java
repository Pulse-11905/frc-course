package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.indexer.Indexer;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.subsystems.shooter.ShooterConstants;

/**
 * Chapter 2.5: a burst, several balls shot one after the other from a full magazine at the low
 * shot's speed. Given as the robot shoots it today: wait once until the flywheel is at speed, then
 * keep the indexer feeding, so each ball follows the previous one at once.
 *
 * <p>Task 1: bind {@link #low} to the operator's Start button in {@code RobotContainer}, with the
 * superstructure at SHOOT_LOW. Task 3: make every ball wait for your "ready" gate. Keep the class,
 * the method and the name "Burst" (the grader presses Start and reads the shots).
 */
public final class Burst {
  private Burst() {}

  /**
   * How long a burst may feed (seconds): enough for a magazine of three balls, even when each one
   * has to wait for a slow flywheel to come back.
   */
  public static final double FEED_S = 4.0;

  /** Spin up to the low shot's speed and feed the magazine through the shooter. */
  public static Command low(Shooter shooter, Indexer indexer) {
    return Commands.deadline(
            Commands.sequence(
                Commands.waitUntil(shooter::atSpeed), indexer.feed().withTimeout(FEED_S)),
            shooter.spinUp(ShooterConstants.LOW_RPM))
        .withName("Burst");
  }
}
