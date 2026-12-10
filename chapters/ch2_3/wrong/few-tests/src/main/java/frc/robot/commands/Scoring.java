package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.gamepiece.GamePiece;
import frc.robot.gamepiece.GamePieceTracker;
import frc.robot.gamepiece.ShotSetpoint;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.elevator.Elevator;
import frc.robot.subsystems.indexer.Indexer;
import frc.robot.subsystems.intake.IntakeRoller;
import frc.robot.subsystems.shooter.Shooter;

/**
 * Scoring as commands made of the mechanisms' own commands (chapter 2.1), asking the {@link
 * GamePieceTracker} where the ball is before and while they act (chapter 2.3). Each mechanism
 * command owns its subsystem while it runs and cleans up when it ends, so a group that is cancelled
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
   * Deploy the arm, run the roller until the tracker says the ball arrived (or gave up waiting),
   * then stow. Does nothing if there's already a ball.
   */
  public static Command intake(Arm arm, IntakeRoller roller, GamePieceTracker tracker) {
    return Commands.sequence(
            Commands.runOnce(tracker::intakeStarted),
            arm.deploy(),
            roller.run().until(() -> tracker.state() != GamePiece.INTAKING),
            arm.stow())
        .unless(tracker::hasBall)
        .withName("Intake");
  }

  /**
   * Raise the elevator and spin the shooter up at the same time, wait until both are ready, feed
   * until the ball has gone (or the tracker calls it a jam), then lower the elevator. Refused
   * without a ball; if the ball falls out on the way, everything stops at once and the elevator
   * comes down.
   */
  public static Command shoot(
      Elevator elevator,
      Shooter shooter,
      Indexer indexer,
      GamePieceTracker tracker,
      ShotSetpoint shot) {
    return Commands.sequence(
            Commands.deadline(
                    Commands.sequence(
                        Commands.parallel(
                            elevator.goTo(shot.heightMeters()),
                            Commands.waitUntil(shooter::atSpeed)),
                        Commands.runOnce(tracker::feedStarted),
                        indexer
                            .feed()
                            .until(() -> tracker.state() != GamePiece.FEEDING)
                            .withTimeout(FEED_TIMEOUT_S)),
                    shooter.spinUp(shot.rpm()))
                // the ball is gone (shot or dropped): nothing left to wait for
                .until(() -> !tracker.hasBall()),
            elevator.goTo(ELEVATOR_DOWN_M))
        .onlyIf(tracker::hasBall)
        .withName(shot == ShotSetpoint.HIGH ? "ShootHigh" : "ShootLow");
  }

  /**
   * The low or the high shot, whichever the operator has selected when it starts: {@code either}
   * asks the selector when the command is scheduled, not when it's built at boot.
   */
  public static Command shootSelected(
      Elevator elevator,
      Shooter shooter,
      Indexer indexer,
      GamePieceTracker tracker,
      ShotSelector selector) {
    return Commands.either(
            shoot(elevator, shooter, indexer, tracker, ShotSetpoint.HIGH),
            shoot(elevator, shooter, indexer, tracker, ShotSetpoint.LOW),
            selector::high)
        .withName("Shoot");
  }
}
