package frc.robot.subsystems.indexer;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import frc.robot.util.MotorIO;
import frc.robot.util.MotorIOInputsAutoLogged;
import org.littletonrobotics.junction.Logger;

/**
 * The indexer: one roller that moves a ball from the intake to the shooter, and a CANrange that
 * sees whether a ball is in it.
 *
 * <p>Given by the course from chapter 2.1 on, on the generic {@link MotorIO}: it replaces the one
 * you built in chapter 0.1 (same {@code run()} and {@code stop()}, so your right-bumper binding
 * still works). Don't edit it. Logs {@code Indexer/...}, {@code Indexer/Sensor/DistanceM} and
 * {@code Indexer/HasPiece}.
 */
public class Indexer extends SubsystemBase {
  private final MotorIO motor = MotorIO.create(IndexerConstants.MOTOR_ID);
  private final MotorIOInputsAutoLogged inputs = new MotorIOInputsAutoLogged();
  private final PieceSensorIO sensor = PieceSensorIO.create(IndexerConstants.SENSOR_ID);
  private final PieceSensorIOInputsAutoLogged sensorInputs = new PieceSensorIOInputsAutoLogged();

  public Indexer() {
    TalonFXConfiguration config = new TalonFXConfiguration();
    // Report roller rotations, positive = towards the shooter
    config.Feedback.SensorToMechanismRatio = IndexerConstants.GEAR_RATIO;
    config.MotorOutput.Inverted = InvertedValue.CounterClockwise_Positive;
    config.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    config.CurrentLimits.StatorCurrentLimit = IndexerConstants.STATOR_LIMIT_AMPS;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    motor.configure(config);
  }

  @Override
  public void periodic() {
    motor.updateInputs(inputs);
    sensor.updateInputs(sensorInputs);
    Logger.processInputs("Indexer", inputs);
    Logger.processInputs("Indexer/Sensor", sensorInputs);
    Logger.recordOutput("Indexer/HasPiece", hasPiece());
  }

  /**
   * True when the sensor sees a ball in the indexer, this loop. The raw reading: from chapter 2.2
   * on the sensor is noisy, and one bad reading looks exactly like a real one.
   */
  public boolean hasPiece() {
    return sensorInputs.distanceM < IndexerConstants.PIECE_DISTANCE_M;
  }

  /** Roller speed in rotations per second (positive = towards the shooter). */
  public double velocityRps() {
    return inputs.velocityRps;
  }

  /** Push the ball into the shooter while scheduled; the roller stops when the command ends. */
  public Command feed() {
    return runEnd(() -> motor.setVoltage(IndexerConstants.FEED_VOLTS), motor::stop)
        .withName("Indexer.feed");
  }

  /** Chapter 0.1's name for {@link #feed()} (the driver's right bumper). */
  public Command run() {
    return feed().withName("Indexer.run");
  }

  /** Push the ball back out towards the intake while scheduled (clears a jam). */
  public Command reverse() {
    return runEnd(() -> motor.setVoltage(-IndexerConstants.REVERSE_VOLTS), motor::stop)
        .withName("Indexer.reverse");
  }

  /** Stop the roller. */
  public Command stop() {
    return runOnce(motor::stop).withName("Indexer.stop");
  }
}
