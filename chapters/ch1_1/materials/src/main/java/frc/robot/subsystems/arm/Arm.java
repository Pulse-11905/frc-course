package frc.robot.subsystems.arm;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import edu.wpi.first.math.util.Units;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import org.littletonrobotics.junction.Logger;

/**
 * The intake arm on a raw TalonFX. Chapter 1.1: you configure the motor (tasks 2-3) and change how
 * it's read (task 4). The commands at the bottom and the log keys are given: keep their names.
 */
public class Arm extends SubsystemBase {
  private final TalonFX motor = new TalonFX(ArmConstants.MOTOR_ID);
  private final ArmSlowReads reads = new ArmSlowReads(motor);
  // EnableFOC defaults to true, a Phoenix Pro feature: the core course drives without it
  private final VoltageOut voltageRequest = new VoltageOut(0).withEnableFOC(false);
  private double positionDegrees = ArmConstants.BOOT_ANGLE_DEG;

  public Arm() {
    // Tasks 2 and 3: the arm's configuration.
    TalonFXConfiguration config = new TalonFXConfiguration();
    motor.getConfigurator().apply(config);

    // Given: at power-on the arm rests on its stowed hard stop. Tell the Talon that's where it is.
    motor.setPosition(Units.degreesToRotations(ArmConstants.BOOT_ANGLE_DEG));
  }

  @Override
  public void periodic() {
    // Task 4: read the arm properly. Keep these log keys.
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
