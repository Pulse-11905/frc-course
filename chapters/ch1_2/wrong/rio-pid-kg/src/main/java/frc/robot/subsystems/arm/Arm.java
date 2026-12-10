package frc.robot.subsystems.arm;

import com.ctre.phoenix6.BaseStatusSignal;
import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import frc.robot.util.PhoenixUtil;
import org.littletonrobotics.junction.Logger;
import org.wpilib.command2.Command;
import org.wpilib.command2.SubsystemBase;
import org.wpilib.math.controller.PIDController;
import org.wpilib.math.util.Units;
import org.wpilib.units.measure.Angle;
import org.wpilib.units.measure.AngularVelocity;
import org.wpilib.units.measure.Current;
import org.wpilib.units.measure.Temperature;
import org.wpilib.units.measure.Voltage;

/**
 * The intake arm. Chapter 1.1: its TalonFX configuration and signal reads. Chapter 1.2: the loop
 * runs on the Talon (Motion Magic with Slot 0 gains), so a late robot loop can't disturb it.
 */
public class Arm extends SubsystemBase {
  /** Stator current limit: enough to move the arm, low enough to survive a stall on a stop. */
  private static final double STATOR_LIMIT_AMPS = 40.0;

  // Slot 0, in Phoenix's units for an arm measured in arm rotations (after the gear ratio).
  /** Volts per arm rotation of error (45 V/rot = 1 V for every 8 degrees). */
  private static final double KP = 45.0;

  /** Volts per arm rotation per second of error change: damps the approach. */
  private static final double KD = 2.0;

  /** Volts to overcome friction, in the direction of motion. */
  private static final double KS = 0.013;

  /** Volts per arm rotation per second: 12 V / (96.7 rotor rps free speed / 60) = 7.4. */
  private static final double KV = 7.4;

  /** Volts per arm rotation per second squared. */
  private static final double KA = 0.05;

  /**
   * Volts that hold the arm level against gravity (scaled by the cosine of the angle): 4 kg at 0.22
   * m is 8.6 N·m on the arm, 0.144 N·m on the rotor, 7.4 A, 0.24 V (the non-FOC Kraken X60 the
   * requests run on: 7.09 N·m and 366 A at stall).
   */
  private static final double KG = 0.24;

  /** Motion Magic: the arm's fastest speed (arm rotations per second; 0.5 = 180°/s). */
  private static final double CRUISE_RPS = 0.5;

  /** Motion Magic: how hard it speeds up and slows down (arm rotations per second squared). */
  private static final double ACCEL_RPS2 = 1.5;

  /** "Arrived" for commands that wait for the arm. */
  private static final double AT_GOAL_TOLERANCE_DEG = 1.5;

  private final TalonFX motor = new TalonFX(ArmConstants.MOTOR_ID, new CANBus());
  private final VoltageOut voltageRequest = new VoltageOut(0).withEnableFOC(false);
  // The loop stays on the main controller, now with a gravity feedforward
  private final PIDController pid = new PIDController(0.6, 0, 0);
  private double positionDegrees = ArmConstants.BOOT_ANGLE_DEG;
  private double goalDegrees = ArmConstants.BOOT_ANGLE_DEG;

  private final StatusSignal<Angle> position = motor.getPosition();
  private final StatusSignal<AngularVelocity> velocity = motor.getVelocity();
  private final StatusSignal<Current> statorCurrent = motor.getStatorCurrent();
  private final StatusSignal<Current> supplyCurrent = motor.getSupplyCurrent();
  private final StatusSignal<Voltage> appliedVolts = motor.getMotorVoltage();
  private final StatusSignal<Temperature> temperature = motor.getDeviceTemp();
  private final StatusSignal<Double> reference = motor.getClosedLoopReference();

  public Arm() {
    TalonFXConfiguration config = new TalonFXConfiguration();
    // Report the arm's angle, not the rotor's: 60 rotor rotations per arm rotation
    config.Feedback.SensorToMechanismRatio = ArmConstants.GEAR_RATIO;
    // The motor is mounted so that counter-clockwise moves the arm down: positive must mean up
    config.MotorOutput.Inverted = InvertedValue.Clockwise_Positive;
    // Hold still when disabled instead of falling onto the bumper
    config.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    config.CurrentLimits.StatorCurrentLimit = STATOR_LIMIT_AMPS;
    config.CurrentLimits.StatorCurrentLimitEnable = true;

    // The closed loop runs on the Talon at 1 kHz, whatever the robot loop is doing
    config.Slot0.kP = KP;
    config.Slot0.kD = KD;
    config.Slot0.kS = KS;
    config.Slot0.kV = KV;
    config.Slot0.kA = KA;
    config.Slot0.kG = KG;
    // Gravity pulls hardest when the arm is level (position 0) and not at all when it's vertical
    config.Slot0.GravityType = GravityTypeValue.Arm_Cosine;
    config.MotionMagic.MotionMagicCruiseVelocity = CRUISE_RPS;
    config.MotionMagic.MotionMagicAcceleration = ACCEL_RPS2;
    PhoenixUtil.tryUntilOk(5, () -> motor.getConfigurator().apply(config, 0.25));

    // Given: at power-on the arm rests on its stowed hard stop. Tell the Talon that's where it is.
    PhoenixUtil.tryUntilOk(
        5, () -> motor.setPosition(Units.degreesToRotations(ArmConstants.BOOT_ANGLE_DEG), 0.25));

    // Every signal this subsystem reads, at the loop's rate; nothing else on the bus
    BaseStatusSignal.setUpdateFrequencyForAll(
        50.0,
        position,
        velocity,
        statorCurrent,
        supplyCurrent,
        appliedVolts,
        temperature,
        reference);
    motor.optimizeBusUtilization();
  }

  @Override
  public void periodic() {
    // One refresh for every signal, once per loop
    BaseStatusSignal.refreshAll(
        position, velocity, statorCurrent, supplyCurrent, appliedVolts, temperature, reference);
    positionDegrees = Units.rotationsToDegrees(position.getValueAsDouble());
    Logger.recordOutput("Arm/PositionDegrees", positionDegrees);
    Logger.recordOutput(
        "Arm/VelocityDegPerSec", Units.rotationsToDegrees(velocity.getValueAsDouble()));
    Logger.recordOutput("Arm/StatorCurrentAmps", statorCurrent.getValueAsDouble());
    Logger.recordOutput("Arm/SupplyCurrentAmps", supplyCurrent.getValueAsDouble());
    Logger.recordOutput("Arm/AppliedVolts", appliedVolts.getValueAsDouble());
    Logger.recordOutput("Arm/TempCelsius", temperature.getValueAsDouble());
    // Where the Motion Magic profile is right now, and where it's going
    Logger.recordOutput("Arm/SetpointDegrees", goalDegrees);
    Logger.recordOutput("Arm/GoalDegrees", goalDegrees);
  }

  /** The arm's angle as the robot reads it, in degrees (positive = up). */
  public double positionDegrees() {
    return positionDegrees;
  }

  private boolean atGoal() {
    return Math.abs(positionDegrees - goalDegrees) < AT_GOAL_TOLERANCE_DEG;
  }

  /**
   * Move to an angle (degrees, positive = up) along a Motion Magic profile, and finish when it's
   * there. The Talon keeps holding the angle afterwards.
   */
  public Command goTo(double angleDegrees) {
    return runOnce(() -> goalDegrees = angleDegrees)
        .andThen(
            run(
                () -> {
                  double volts =
                      pid.calculate(positionDegrees, angleDegrees)
                          + KG * Math.cos(Math.toRadians(positionDegrees));
                  motor.setControl(voltageRequest.withOutput(Math.clamp(volts, -12, 12)));
                }))
        .withName("Arm.goTo(" + angleDegrees + ")");
  }

  /** Swing down onto the bumper. */
  public Command deploy() {
    return goTo(ArmConstants.DEPLOYED_DEG).withName("Arm.deploy");
  }

  /** Swing up to stowed. */
  public Command stow() {
    return goTo(ArmConstants.STOWED_DEG).withName("Arm.stow");
  }
}
