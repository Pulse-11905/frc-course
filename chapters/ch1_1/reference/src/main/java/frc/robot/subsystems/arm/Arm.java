package frc.robot.subsystems.arm;

import com.ctre.phoenix6.BaseStatusSignal;
import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import frc.robot.util.PhoenixUtil;
import org.littletonrobotics.junction.Logger;
import org.wpilib.command2.Command;
import org.wpilib.command2.SubsystemBase;
import org.wpilib.math.util.Units;
import org.wpilib.units.measure.Angle;
import org.wpilib.units.measure.AngularVelocity;
import org.wpilib.units.measure.Current;
import org.wpilib.units.measure.Temperature;
import org.wpilib.units.measure.Voltage;

/**
 * The intake arm on a raw TalonFX. Chapter 1.1: you configure the motor (tasks 2-3) and change how
 * it's read (task 4). The commands at the bottom and the log keys are given: keep their names.
 */
public class Arm extends SubsystemBase {
  /** Stator current limit: enough to move the arm, low enough to survive a stall on a stop. */
  private static final double STATOR_LIMIT_AMPS = 40.0;

  private final TalonFX motor = new TalonFX(ArmConstants.MOTOR_ID, new CANBus());
  // EnableFOC defaults to true, a Phoenix Pro feature: the core course drives without it
  private final VoltageOut voltageRequest = new VoltageOut(0).withEnableFOC(false);
  private double positionDegrees = ArmConstants.BOOT_ANGLE_DEG;

  private final StatusSignal<Angle> position = motor.getPosition();
  private final StatusSignal<AngularVelocity> velocity = motor.getVelocity();
  private final StatusSignal<Current> statorCurrent = motor.getStatorCurrent();
  private final StatusSignal<Current> supplyCurrent = motor.getSupplyCurrent();
  private final StatusSignal<Voltage> appliedVolts = motor.getMotorVoltage();
  private final StatusSignal<Temperature> temperature = motor.getDeviceTemp();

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
    PhoenixUtil.tryUntilOk(5, () -> motor.getConfigurator().apply(config, 0.25));

    // Given: at power-on the arm rests on its stowed hard stop. Tell the Talon that's where it is.
    PhoenixUtil.tryUntilOk(
        5, () -> motor.setPosition(Units.degreesToRotations(ArmConstants.BOOT_ANGLE_DEG), 0.25));

    // Every signal this subsystem reads, at the loop's rate; nothing else on the bus
    BaseStatusSignal.setUpdateFrequencyForAll(
        50.0, position, velocity, statorCurrent, supplyCurrent, appliedVolts, temperature);
    motor.optimizeBusUtilization();
  }

  @Override
  public void periodic() {
    // One refresh for every signal, once per loop
    BaseStatusSignal.refreshAll(
        position, velocity, statorCurrent, supplyCurrent, appliedVolts, temperature);
    positionDegrees = Units.rotationsToDegrees(position.getValueAsDouble());
    Logger.recordOutput("Arm/PositionDegrees", positionDegrees);
    Logger.recordOutput(
        "Arm/VelocityDegPerSec", Units.rotationsToDegrees(velocity.getValueAsDouble()));
    Logger.recordOutput("Arm/StatorCurrentAmps", statorCurrent.getValueAsDouble());
    Logger.recordOutput("Arm/SupplyCurrentAmps", supplyCurrent.getValueAsDouble());
    Logger.recordOutput("Arm/AppliedVolts", appliedVolts.getValueAsDouble());
    Logger.recordOutput("Arm/TempCelsius", temperature.getValueAsDouble());
  }

  // ---- Given commands: don't change them (the grader's scenarios press the buttons for them).

  /** The arm's angle as the robot reads it, in degrees (positive = up). */
  public double positionDegrees() {
    return positionDegrees;
  }

  private void setVolts(double volts) {
    motor.setControl(voltageRequest.withOutput(volts));
  }

  /** Swing down until the arm reads deployed (or time runs out), then hold it on the bumper. */
  public Command deploy() {
    return run(() -> setVolts(ArmConstants.DEPLOY_VOLTS))
        .until(() -> positionDegrees() < ArmConstants.DEPLOYED_DEG + 3.0)
        .withTimeout(ArmConstants.MOVE_TIMEOUT_S)
        .andThen(run(() -> setVolts(ArmConstants.HOLD_DOWN_VOLTS)))
        .withName("Arm.deploy");
  }

  /** Swing up until the arm reads stowed (or time runs out), then hold it on its stop. */
  public Command stow() {
    return run(() -> setVolts(ArmConstants.STOW_VOLTS))
        .until(() -> positionDegrees() > ArmConstants.STOWED_DEG - 5.0)
        .withTimeout(ArmConstants.MOVE_TIMEOUT_S)
        .andThen(run(() -> setVolts(ArmConstants.HOLD_UP_VOLTS)))
        .withName("Arm.stow");
  }
}
