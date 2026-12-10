package frc.robot.superstructure;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.gamepiece.ShotSetpoint;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmConstants;
import frc.robot.subsystems.elevator.Elevator;
import java.util.Optional;
import java.util.Set;
import org.littletonrobotics.junction.Logger;

/**
 * The arm and the elevator as one mechanism (chapter 2.4). They share space: below {@value
 * #ELEVATOR_CLEAR_M} m the carriage hits a stowed arm, so the elevator may only go that low with
 * the arm down, and the arm may only go up with the carriage above it.
 *
 * <p>Design: the arm and the elevator stay separate subsystems with their own commands. The
 * superstructure isn't a subsystem: its commands require <em>both</em>, so a new request always
 * interrupts the previous one, and every route is worked out when it starts, from where the
 * mechanisms are then <em>and where they're going</em> (an interrupted move keeps going to its last
 * goal). Direct commands (the given buttons, the arm's auto-stow) ask {@link #checkArm} / {@link
 * #checkElevator} first.
 */
public class Superstructure implements Interlock {
  /** The arm counts as "up" (in the carriage's way) above this (degrees): the world uses 30°. */
  public static final double ARM_CLEAR_DEG = 25.0;

  /** The carriage is clear of a stowed arm above this (meters): the world uses 0.25 m. */
  public static final double ELEVATOR_CLEAR_M = 0.27;

  /** The named safe states: an arm angle and an elevator height that go together. */
  public enum Goal {
    STOW(ArmConstants.STOWED_DEG, 0.30),
    INTAKE(ArmConstants.DEPLOYED_DEG, 0.30),
    SHOOT_LOW(ArmConstants.DEPLOYED_DEG, ShotSetpoint.LOW.heightMeters()),
    SHOOT_HIGH(ArmConstants.STOWED_DEG, ShotSetpoint.HIGH.heightMeters());

    private final double armDegrees;
    private final double elevatorMeters;

    Goal(double armDegrees, double elevatorMeters) {
      this.armDegrees = armDegrees;
      this.elevatorMeters = elevatorMeters;
    }

    public double armDegrees() {
      return armDegrees;
    }

    public double elevatorMeters() {
      return elevatorMeters;
    }

    /** The shooting state for a shot. */
    public static Goal forShot(ShotSetpoint shot) {
      return shot.equals(ShotSetpoint.LOW) ? SHOOT_LOW : SHOOT_HIGH;
    }
  }

  private final Arm arm;
  private final Elevator elevator;
  // Where each mechanism was last sent: a mechanism that's still moving will get there
  private double armGoalDegrees = ArmConstants.BOOT_ANGLE_DEG;
  private double elevatorGoalMeters = 0.0;

  public Superstructure(Arm arm, Elevator elevator) {
    this.arm = arm;
    this.elevator = elevator;
  }

  // ---------------------------------------------------------------- the collision rule, once

  /** An arm at this angle is in the carriage's way. */
  private static boolean armUp(double degrees) {
    return degrees >= ARM_CLEAR_DEG;
  }

  /** A carriage at this height hits an arm that's up. */
  private static boolean carriageLow(double meters) {
    return meters < ELEVATOR_CLEAR_M;
  }

  /** The arm is up now, or on its way up. */
  private boolean armIsOrGoesUp() {
    return armUp(arm.positionDegrees()) || armUp(armGoalDegrees);
  }

  /** The carriage is low now, or on its way down there. */
  private boolean carriageIsOrGoesLow() {
    return carriageLow(elevator.heightMeters()) || carriageLow(elevatorGoalMeters);
  }

  // ---------------------------------------------------------------- named states and routes

  /**
   * Go to a named state by a safe route: the arm down first if the carriage must go low, the
   * carriage up first if the arm must go up while the carriage is (or is going) low, both at once
   * otherwise.
   */
  public Command goTo(Goal goal) {
    return Commands.defer(() -> route(goal), Set.of(arm, elevator))
        .withName("Superstructure." + goal);
  }

  private Command route(Goal goal) {
    Logger.recordOutput("Superstructure/Goal", goal);
    if (carriageLow(goal.elevatorMeters())) {
      return Commands.sequence(moveArm(goal.armDegrees()), moveElevator(goal.elevatorMeters()));
    }
    if (armUp(goal.armDegrees()) && carriageIsOrGoesLow()) {
      return Commands.sequence(moveElevator(goal.elevatorMeters()), moveArm(goal.armDegrees()));
    }
    return Commands.parallel(moveArm(goal.armDegrees()), moveElevator(goal.elevatorMeters()));
  }

  // Each step checks again when it starts (an earlier step may have been refused, for example
  // an elevator that isn't homed), so a route never makes the move the interlock would refuse.
  private Command moveArm(double degrees) {
    return arm.goTo(degrees).onlyIf(() -> checkArm(degrees).isEmpty());
  }

  private Command moveElevator(double meters) {
    return elevator.goTo(meters).onlyIf(() -> checkElevator(meters).isEmpty());
  }

  // ---------------------------------------------------------------- the interlock

  /** Allowed moves are about to start: the goal they set is remembered here. */
  @Override
  public Optional<String> checkArm(double targetDegrees) {
    if (armUp(targetDegrees)) {
      if (!elevator.isHomed()) {
        return Optional.of("the elevator isn't homed, so its height is unknown");
      }
      if (carriageIsOrGoesLow()) {
        return Optional.of(
            "the carriage is (or is going) below " + ELEVATOR_CLEAR_M + " m: the arm would hit it");
      }
    }
    armGoalDegrees = targetDegrees;
    return Optional.empty();
  }

  @Override
  public Optional<String> checkElevator(double targetMeters) {
    if (carriageLow(targetMeters) && armIsOrGoesUp()) {
      return Optional.of(
          "the arm is (or is going) above " + ARM_CLEAR_DEG + "°: the carriage would hit it");
    }
    elevatorGoalMeters = targetMeters;
    return Optional.empty();
  }
}
