package frc.robot.subsystems.elevator;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.math.filter.Debouncer;
import edu.wpi.first.math.filter.Debouncer.DebounceType;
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
 * <p>Chapter 1.4: the follower (task 3) and homing (task 4). The log keys {@code
 * Elevator/HeightMeters}, {@code Elevator/Homed} and {@code Elevator/HomingFault} are read by the
 * grader.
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

  /** Homing: the carriage counts as stopped below this speed (m/s) ... */
  private static final double STOPPED_MPS = 0.01;
  /** ... for this long (s), so a slow start or a bump isn't taken for the bottom stop. */
  private static final double STOPPED_FOR_S = 0.25;
  /** From the top at the homing push takes about 2.5 s: after this long, something is wrong. */
  private static final double HOMING_TIMEOUT_S = 4.0;

  private final MotorIO leader = MotorIO.create(ElevatorConstants.LEADER_ID);
  private final MotorIOInputsAutoLogged leaderInputs = new MotorIOInputsAutoLogged();
  private double goalMeters = 0.0;

  // The second motor, mounted facing the other way: it does what the leader does, mirrored
  private final MotorIO follower = MotorIO.create(ElevatorConstants.FOLLOWER_ID);
  private final MotorIOInputsAutoLogged followerInputs = new MotorIOInputsAutoLogged();

  // Task 4: homing. Keep these two: they're logged as Elevator/Homed and Elevator/HomingFault.
  private boolean homed = false;
  private final Alert homingFault = new Alert("Elevator: homing took too long", AlertType.kError);
  private final Debouncer stopped = new Debouncer(STOPPED_FOR_S, DebounceType.kRising);
  private boolean stopSeen = false;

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
    // Soft limits in meters, but off until homing has found zero (before that, 0 is wherever the
    // carriage happened to be at power-on, and the limits would be in the wrong place)
    config.SoftwareLimitSwitch.ForwardSoftLimitThreshold = ElevatorConstants.SOFT_LIMIT_MAX_M;
    config.SoftwareLimitSwitch.ReverseSoftLimitThreshold = ElevatorConstants.SOFT_LIMIT_MIN_M;
    config.SoftwareLimitSwitch.ForwardSoftLimitEnable = false;
    config.SoftwareLimitSwitch.ReverseSoftLimitEnable = false;
    leader.configure(config);

    // The follower only needs its own protection and neutral mode: its output comes from the leader
    TalonFXConfiguration followerConfig = new TalonFXConfiguration();
    followerConfig.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    followerConfig.CurrentLimits.StatorCurrentLimit = STATOR_LIMIT_AMPS;
    followerConfig.CurrentLimits.StatorCurrentLimitEnable = true;
    follower.configure(followerConfig);
    // Mounted facing the other way: opposed, or the two motors fight each other
    follower.follow(ElevatorConstants.LEADER_ID, false);
  }

  @Override
  public void periodic() {
    leader.updateInputs(leaderInputs);
    follower.updateInputs(followerInputs);
    Logger.processInputs("Elevator/Leader", leaderInputs);
    Logger.processInputs("Elevator/Follower", followerInputs);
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

  /**
   * Move to a height along a Motion Magic profile, and finish when it's there. Refused (does
   * nothing) until the elevator is homed: before that, its heights mean nothing.
   */
  public Command goTo(double heightMeters) {
    return runOnce(
            () -> {
              goalMeters = heightMeters;
              leader.setMotionMagic(heightMeters, 0, 0.0);
            })
        .andThen(Commands.waitUntil(this::atGoal))
        .withTimeout(ElevatorConstants.MOVE_TIMEOUT_S)
        .onlyIf(this::isHomed)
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

  /** Push up by hand while held (operator right bumper). Refused until homed, like the moves. */
  public Command manualUp() {
    return runEnd(() -> leader.setVoltage(ElevatorConstants.MANUAL_UP_VOLTS), leader::stop)
        .onlyIf(this::isHomed)
        .withName("Elevator.manualUp");
  }

  /**
   * Drive down gently until the carriage stalls on its bottom stop, call that zero, then turn the
   * soft limits on (operator X). If it doesn't stop within {@value #HOMING_TIMEOUT_S} s, raise the
   * fault and stay un-homed.
   */
  public Command home() {
    return Commands.sequence(
            runOnce(
                () -> {
                  homed = false;
                  stopSeen = false;
                  homingFault.set(false);
                  leader.enableSoftLimits(false);
                  stopped.calculate(false);
                }),
            run(() -> leader.setVoltage(ElevatorConstants.HOMING_VOLTS))
                .until(
                    () -> {
                      stopSeen =
                          stopped.calculate(Math.abs(leaderInputs.velocityRps) < STOPPED_MPS);
                      return stopSeen;
                    })
                .withTimeout(HOMING_TIMEOUT_S),
            runOnce(
                () -> {
                  leader.stop();
                  if (stopSeen) {
                    leader.resetPosition(0.0);
                    leader.enableSoftLimits(true);
                    homed = true;
                  } else {
                    homingFault.set(true);
                  }
                }))
        .withName("Elevator.home");
  }
}
