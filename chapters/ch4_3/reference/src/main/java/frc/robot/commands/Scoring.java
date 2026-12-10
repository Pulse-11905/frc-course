package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.gamepiece.GamePiece;
import frc.robot.gamepiece.GamePieceTracker;
import frc.robot.gamepiece.ShotSetpoint;
import frc.robot.subsystems.indexer.Indexer;
import frc.robot.subsystems.intake.IntakeRoller;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.superstructure.Superstructure;
import frc.robot.superstructure.Superstructure.Goal;
import java.util.function.BooleanSupplier;

/**
 * Scoring as commands made of the mechanisms' own commands (chapter 2.1), asking the {@link
 * GamePieceTracker} where the ball is before and while they act (chapter 2.3), moving the arm and
 * the elevator only through the {@link Superstructure}'s safe routes (chapter 2.4). Each mechanism
 * command owns its subsystem while it runs and cleans up when it ends, so a group that is cancelled
 * anywhere leaves nothing running.
 *
 * <p>Bound in {@link frc.robot.RobotContainer}: driver left trigger = {@link #intake}, right
 * trigger = {@link #shootSelected}; operator left stick click = milestone 2's {@link #cycle}.
 */
public final class Scoring {
  private Scoring() {}

  /** Feeding gives up after this long (seconds): a ball takes well under half a second. */
  public static final double FEED_TIMEOUT_S = 1.0;

  /** Milestone 2's cycle holds the ball this long between the intake and the shot (seconds). */
  public static final double HOLD_S = 0.5;

  /**
   * Go to the intake state, run the roller until the tracker says the ball arrived (or gave up
   * waiting), then stow. Does nothing if there's already a ball.
   */
  public static Command intake(
      Superstructure superstructure, IntakeRoller roller, GamePieceTracker tracker) {
    return Commands.sequence(
            Commands.runOnce(tracker::intakeStarted),
            superstructure.goTo(Goal.INTAKE),
            roller.run().until(() -> tracker.state() != GamePiece.INTAKING),
            superstructure.goTo(Goal.STOW))
        .unless(tracker::hasBall)
        .withName("Intake");
  }

  /**
   * Move to the shot's state and spin the shooter up at the same time, wait until both are ready,
   * feed until the ball has gone (or the tracker calls it a jam), then stow. Refused without a
   * ball; if the ball falls out on the way, everything stops at once and the robot stows.
   */
  public static Command shoot(
      Superstructure superstructure,
      Shooter shooter,
      Indexer indexer,
      GamePieceTracker tracker,
      ShotSetpoint shot) {
    return shoot(superstructure, shooter, indexer, tracker, shot, () -> true);
  }

  /**
   * The same shot, with one more condition before the ball is fed: {@code alsoReady} must be true
   * as well as the flywheel (chapter 4.3; chapter 4.5's auto-align passes its gates). The
   * superstructure and the flywheel get ready meanwhile, so the ball goes the moment it's true.
   */
  public static Command shoot(
      Superstructure superstructure,
      Shooter shooter,
      Indexer indexer,
      GamePieceTracker tracker,
      ShotSetpoint shot,
      BooleanSupplier alsoReady) {
    return Commands.sequence(
            Commands.deadline(
                    Commands.sequence(
                        Commands.parallel(
                            superstructure.goTo(Goal.forShot(shot)),
                            Commands.waitUntil(() -> shooter.ready() && alsoReady.getAsBoolean())),
                        Commands.runOnce(tracker::feedStarted),
                        indexer
                            .feed()
                            .until(() -> tracker.state() != GamePiece.FEEDING)
                            .withTimeout(FEED_TIMEOUT_S)),
                    shooter.spinUp(shot.rpm()))
                // the ball is gone (shot or dropped): nothing left to wait for
                .until(() -> !tracker.hasBall()),
            superstructure.goTo(Goal.STOW))
        .onlyIf(tracker::hasBall)
        .withName(Goal.forShot(shot) == Goal.SHOOT_HIGH ? "ShootHigh" : "ShootLow");
  }

  /**
   * Milestone 2: the whole cycle on one button: intake, hold, then the selected shot, made of the
   * commands above. It adds no checks of its own: each part already asks the tracker, so after a
   * cancelled intake, a dropped ball or a jam the parts that no longer make sense don't run, and a
   * cancel anywhere stops whatever part is running (each mechanism command cleans up when it ends).
   */
  public static Command cycle(
      Superstructure superstructure,
      IntakeRoller roller,
      Shooter shooter,
      Indexer indexer,
      GamePieceTracker tracker,
      ShotSelector selector) {
    return Commands.sequence(
            intake(superstructure, roller, tracker),
            // hold: only with a ball (a cancelled or empty intake goes straight past)
            Commands.waitSeconds(HOLD_S).onlyIf(tracker::hasBall),
            shootSelected(superstructure, shooter, indexer, tracker, selector))
        .withName("Cycle");
  }

  /**
   * The low or the high shot, whichever the operator has selected when it starts: {@code either}
   * asks the selector when the command is scheduled, not when it's built at boot.
   */
  public static Command shootSelected(
      Superstructure superstructure,
      Shooter shooter,
      Indexer indexer,
      GamePieceTracker tracker,
      ShotSelector selector) {
    return Commands.either(
            shoot(superstructure, shooter, indexer, tracker, ShotSetpoint.HIGH),
            shoot(superstructure, shooter, indexer, tracker, ShotSetpoint.LOW),
            selector::high)
        .withName("Shoot");
  }
}
