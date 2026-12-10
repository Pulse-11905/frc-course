package frc.robot.commands;

import frc.robot.subsystems.indexer.Indexer;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.subsystems.shooter.ShooterConstants;
import org.wpilib.command2.Command;
import org.wpilib.command2.Commands;

/**
 * Chapter 2.5: a burst, several balls shot one after the other from a full magazine at the low
 * shot's speed. Every ball waits for the shooter's ready gate: the indexer feeds while the flywheel
 * is ready and stops the moment a shot takes its speed away, until it has recovered.
 *
 * <p>Bound to the operator's Menu button (the old Start) in {@code RobotContainer}.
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
            Commands.repeatingSequence(
                    Commands.waitUntil(shooter::ready),
                    indexer.feed().until(() -> !shooter.ready()))
                .withTimeout(FEED_S),
            shooter.spinUp(ShooterConstants.LOW_RPM))
        .withName("Burst");
  }
}
