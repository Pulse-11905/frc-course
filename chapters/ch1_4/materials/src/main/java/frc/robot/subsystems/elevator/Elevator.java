package frc.robot.subsystems.elevator;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.wpilibj.Alert;
import edu.wpi.first.wpilibj.Alert.AlertType;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import frc.robot.util.MotorIO;
import frc.robot.util.MotorIOInputsAutoLogged;
import org.littletonrobotics.junction.Logger;

/**
 * The elevator: two Krakens on one drum, the second mounted facing the other way. No absolute
 * sensor: the motors read 0 at power-on, wherever the carriage is.
 *
 * <p>Chapter 1.4: you add the follower (task 3) and homing (task 4). The configuration, the moves
 * and the log keys are given; keep the names: the grader reads {@code Elevator/HeightMeters},
 * {@code Elevator/Homed} and {@code Elevator/HomingFault}.
 */
public class Elevator extends SubsystemBase {
  /** Stator current limit for each motor. */
  private static final double STATOR_LIMIT_AMPS = 40.0;

  // Slot 0, in Phoenix's units for an elevator measured in meters (after the ratio).
  private static final double KP = 80.0; // volts per meter of error
  private static final double KD = 2.0; // volts per meter per second of error change
  private static final double KS = 0.02; // volts to overcome friction
  private static final double KV = 7.9; // volts per meter per second
  private static final double KG = 0.12; // volts that hold the carriage up (both motors pushing)
  private static final double CRUISE_MPS = 1.0;
  private static final double ACCEL_MPS2 = 3.0;

  /** "Arrived" for the move commands. */
  private static final double AT_GOAL_TOLERANCE_M = 0.01;

  private final MotorIO leader = MotorIO.create(ElevatorConstants.LEADER_ID);
  private final MotorIOInputsAutoLogged leaderInputs = new MotorIOInputsAutoLogged();
  private double goalMeters = 0.0;

  // Task 3: the follower goes here.

  // Task 4: homing. Keep these two: they're logged as Elevator/Homed and Elevator/HomingFault.
  private boolean homed = false;
  private final Alert homingFault = new Alert("Elevator: homing took too long", AlertType.kError);

  public Elevator() {
    TalonFXConfiguration config = new TalonFXConfiguration();
    // Report meters of carriage travel, positive = up
    config.Feedback.SensorToMechanismRatio = ElevatorConstants.ROTOR_ROTATIONS_PER_METER;
    config.MotorOutput.Inverted = InvertedValue.CounterClockwise_Positive;
    config.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    config.CurrentLimits.StatorCurrentLimit = STATOR_LIMIT_AMPS;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    config.Slot0.kP = KP;
    config.Slot0.kD = KD;
    config.Slot0.kS = KS;
    config.Slot0.kV = KV;
    config.Slot0.kG = KG;
    config.Slot0.GravityType = GravityTypeValue.Elevator_Static;
    config.MotionMagic.MotionMagicCruiseVelocity = CRUISE_MPS;
    config.MotionMagic.MotionMagicAcceleration = ACCEL_MPS2;
    // Task 4: soft limits (ElevatorConstants), not enabled until the elevator is homed.
    leader.configure(config);

    // Task 3: configure the follower and make it follow the leader.
  }

  @Override
  public void periodic() {
    leader.updateInputs(leaderInputs);
    Logger.processInputs("Elevator/Leader", leaderInputs);
    Logger.recordOutput("Elevator/HeightMeters", heightMeters());
    Logger.recordOutput("Elevator/GoalMeters", goalMeters);
    Logger.recordOutput("Elevator/Homed", homed);
    Logger.recordOutput("Elevator/HomingFault", homingFault.get());
  }

  /** The carriage's height as the robot reads it (meters above the bottom stop, once homed). */
  public double heightMeters() {
    return leaderInputs.positionRot;
  }

  public boolean isHomed() {
    return homed;
  }

  private boolean atGoal() {
    return Math.abs(heightMeters() - goalMeters) < AT_GOAL_TOLERANCE_M;
  }

  /** Move to a height along a Motion Magic profile, and finish when it's there. */
  public Command goTo(double heightMeters) {
    return runOnce(
            () -> {
              goalMeters = heightMeters;
              leader.setMotionMagic(heightMeters, 0, 0.0);
            })
        .andThen(Commands.waitUntil(this::atGoal))
        .withTimeout(ElevatorConstants.MOVE_TIMEOUT_S)
        .withName("Elevator.goTo(" + heightMeters + ")");
  }

  /** The low shot's height (operator A). */
  public Command low() {
    return goTo(ElevatorConstants.LOW_M).withName("Elevator.low");
  }

  /** The high shot's height (operator Y). */
  public Command high() {
    return goTo(ElevatorConstants.HIGH_M).withName("Elevator.high");
  }

  /** Push up by hand while held (operator right bumper). */
  public Command manualUp() {
    return runEnd(() -> leader.setVoltage(ElevatorConstants.MANUAL_UP_VOLTS), leader::stop)
        .withName("Elevator.manualUp");
  }

  /**
   * Task 4: drive down gently until the carriage stalls on its bottom stop, call that zero, then
   * turn the soft limits on (operator X).
   */
  public Command home() {
    return Commands.none().withName("Elevator.home");
  }
}
