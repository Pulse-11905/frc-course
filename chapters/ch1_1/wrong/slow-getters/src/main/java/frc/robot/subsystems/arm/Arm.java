package frc.robot.subsystems.arm;

import com.ctre.phoenix6.CANBus;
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

  private final ArmSlowReads reads = new ArmSlowReads(motor);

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
  }

  @Override
  public void periodic() {
    positionDegrees = Units.rotationsToDegrees(reads.positionRotations());
    Logger.recordOutput("Arm/PositionDegrees", positionDegrees);
    Logger.recordOutput("Arm/VelocityDegPerSec", Units.rotationsToDegrees(reads.velocityRps()));
    Logger.recordOutput("Arm/StatorCurrentAmps", reads.statorCurrentAmps());
    Logger.recordOutput("Arm/SupplyCurrentAmps", reads.supplyCurrentAmps());
    Logger.recordOutput("Arm/AppliedVolts", reads.appliedVolts());
    Logger.recordOutput("Arm/TempCelsius", reads.tempCelsius());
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
