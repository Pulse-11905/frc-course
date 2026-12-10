package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.CommandScheduler;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.elevator.Elevator;
import frc.robot.subsystems.elevator.ElevatorConstants;
import frc.robot.subsystems.indexer.Indexer;
import frc.robot.subsystems.intake.IntakeRoller;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.subsystems.shooter.ShooterConstants;

/**
 * Scoring as commands made of the mechanisms' own commands (chapter 2.1). Each mechanism command
 * owns its subsystem while it runs and cleans up when it ends, so a group that is cancelled
 * anywhere leaves nothing running.
 *
 * <p>Bound in {@link frc.robot.RobotContainer}: driver left trigger = {@link #intake}, right
 * trigger = {@link #shootSelected}.
 */
public final class Scoring {
  private Scoring() {}

  /** Where the elevator goes back to after a shot (meters). */
  public static final double ELEVATOR_DOWN_M = 0.02;

  /** Feeding gives up after this long (seconds): a ball takes well under half a second. */
  public static final double FEED_TIMEOUT_S = 1.0;

  /**
   * Deploy the arm, run the roller until the indexer sees a ball, then stow. The roller is a member
   * of the group: cancel the group and the roller's own command ends, which stops it.
   */
  public static Command intake(Arm arm, IntakeRoller roller, Indexer indexer) {
    Command rollerCommand = roller.run();
    return Commands.sequence(
            arm.deploy(),
            // the sensor decides when the roller is done: a deadline group ends with its first
            // member, and interrupts the others
            Commands.runOnce(() -> CommandScheduler.getInstance().schedule(rollerCommand)),
            Commands.waitUntil(indexer::hasPiece),
            Commands.runOnce(rollerCommand::cancel),
            arm.stow())
        .withName("Intake");
  }

  /**
   * Raise the elevator and spin the shooter up at the same time, wait until both are ready, feed
   * (giving up after {@link #FEED_TIMEOUT_S}), then lower the elevator. The spin-up runs as the
   * deadline's companion, so it stops the moment the feeding part is over.
   */
  public static Command shoot(Elevator elevator, Shooter shooter, Indexer indexer, boolean high) {
    double height = high ? ElevatorConstants.HIGH_M : ElevatorConstants.LOW_M;
    double rpm = high ? ShooterConstants.HIGH_RPM : ShooterConstants.LOW_RPM;
    return Commands.sequence(
            Commands.deadline(
                Commands.sequence(
                    // the elevator's move ends when it's there; the flywheel needs watching
                    Commands.parallel(elevator.goTo(height), Commands.waitUntil(shooter::atSpeed)),
                    indexer.feed().until(() -> !indexer.hasPiece()).withTimeout(FEED_TIMEOUT_S)),
                shooter.spinUp(rpm)),
            elevator.goTo(ELEVATOR_DOWN_M))
        .withName(high ? "ShootHigh" : "ShootLow");
  }

  /**
   * The low or the high shot, whichever the operator has selected when it starts: {@code either}
   * asks the selector when the command is scheduled, not when it's built at boot.
   */
  public static Command shootSelected(
      Elevator elevator, Shooter shooter, Indexer indexer, ShotSelector selector) {
    return Commands.either(
            shoot(elevator, shooter, indexer, true),
            shoot(elevator, shooter, indexer, false),
            selector::high)
        .withName("Shoot");
  }
}
