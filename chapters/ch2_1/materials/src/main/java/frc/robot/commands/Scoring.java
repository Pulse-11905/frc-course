package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.elevator.Elevator;
import frc.robot.subsystems.indexer.Indexer;
import frc.robot.subsystems.intake.IntakeRoller;
import frc.robot.subsystems.shooter.Shooter;

/**
 * Chapter 2.1: scoring as commands made of the mechanisms' own commands. You write the bodies; keep
 * the class and method names (the chapter page and later chapters refer to them).
 *
 * <p>Bind them in {@link frc.robot.RobotContainer}: the driver's left trigger runs {@link #intake},
 * the right trigger runs {@link #shootSelected}. The grader pulls those triggers.
 */
public final class Scoring {
  private Scoring() {}

  /** Where the elevator goes back to after a shot (meters). */
  public static final double ELEVATOR_DOWN_M = 0.02;

  /** Feeding gives up after this long (seconds): a ball takes well under half a second. */
  public static final double FEED_TIMEOUT_S = 1.0;

  /**
   * Task 2: deploy the arm, run the roller until the indexer sees a ball, then stow. If the command
   * is cancelled, the roller must stop.
   */
  public static Command intake(Arm arm, IntakeRoller roller, Indexer indexer) {
    return Commands.none().withName("Intake");
  }

  /**
   * Task 3: raise the elevator and spin the shooter up at the same time, wait until both are ready,
   * feed the ball until it has gone (giving up after {@link #FEED_TIMEOUT_S}), then lower the
   * elevator. Nothing may still be running when it ends.
   */
  public static Command shoot(Elevator elevator, Shooter shooter, Indexer indexer, boolean high) {
    return Commands.none().withName("Shoot");
  }

  /** Task 4: the low or the high shot, whichever the operator has selected when it starts. */
  public static Command shootSelected(
      Elevator elevator, Shooter shooter, Indexer indexer, ShotSelector selector) {
    return Commands.none().withName("ShootSelected");
  }
}
