package frc.robot.subsystems.intake;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import frc.robot.util.MotorIO;
import frc.robot.util.MotorIOInputsAutoLogged;
import org.littletonrobotics.junction.Logger;

/**
 * The intake roller on the end of the arm. It pulls a ball in when the arm is down and the robot is
 * at the pickup zone. Given by the course (chapter 2.1): don't edit it. Logs {@code
 * IntakeRoller/...}.
 */
public class IntakeRoller extends SubsystemBase {
  private final MotorIO motor = MotorIO.create(IntakeConstants.ROLLER_ID);
  private final MotorIOInputsAutoLogged inputs = new MotorIOInputsAutoLogged();

  public IntakeRoller() {
    TalonFXConfiguration config = new TalonFXConfiguration();
    // Report roller rotations, positive = pulling a ball in
    config.Feedback.SensorToMechanismRatio = IntakeConstants.ROLLER_GEAR_RATIO;
    config.MotorOutput.Inverted = InvertedValue.CounterClockwise_Positive;
    config.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    config.CurrentLimits.StatorCurrentLimit = IntakeConstants.STATOR_LIMIT_AMPS;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    motor.configure(config);
  }

  @Override
  public void periodic() {
    motor.updateInputs(inputs);
    Logger.processInputs("IntakeRoller", inputs);
  }

  /** Roller speed in rotations per second (positive = intaking). */
  public double velocityRps() {
    return inputs.velocityRps;
  }

  /** Spin the roller inwards while scheduled; it stops when the command ends, however it ends. */
  public Command run() {
    return runEnd(() -> motor.setVoltage(IntakeConstants.INTAKE_VOLTS), motor::stop)
        .withName("IntakeRoller.run");
  }
}
