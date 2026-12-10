package frc.robot.subsystems.arm;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.math.util.Units;
import frc.robot.CourseHooks;
import frc.robot.util.MotorIO;

/**
 * The arm on the generic {@link MotorIO}, for the course grader's <b>stepped</b> scenarios only.
 * Given by the course (chapter 2.1): don't edit it.
 *
 * <p>Phase 2 grades how commands work together, and those checks run on WPILib's simulated time
 * with a deterministic model of each Talon behind {@code MotorIO} (no Phoenix simulation, so your
 * {@link ArmIOTalonFX} and its CANcoder have nothing to talk to there). This IO drives the same arm
 * with the course's own gains on the motor's encoder, starting from the stowed hard stop, where the
 * stepped scenarios boot it. On the real robot and in {@code simulateJava} your {@link
 * ArmIOTalonFX} stays in charge: pick it with {@link #steppedGrading()} (chapter 2.1 task 2).
 */
public class ArmIOMotorIO implements ArmIO {
  private final MotorIO motor = MotorIO.create(ArmConstants.MOTOR_ID);
  private final MotorIO.MotorIOInputs motorInputs = new MotorIO.MotorIOInputs();
  private double goalDegrees = ArmConstants.BOOT_ANGLE_DEG;

  /** True only while the course grader runs a stepped scenario. */
  public static boolean steppedGrading() {
    return CourseHooks.motorIOFactory != null;
  }

  public ArmIOMotorIO() {
    TalonFXConfiguration config = new TalonFXConfiguration();
    config.Feedback.SensorToMechanismRatio = ArmConstants.GEAR_RATIO;
    config.MotorOutput.Inverted = InvertedValue.Clockwise_Positive;
    config.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    config.CurrentLimits.StatorCurrentLimit = 40.0;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    config.Slot0.kP = 45.0;
    config.Slot0.kD = 2.0;
    config.Slot0.kS = 0.013;
    config.Slot0.kV = 7.4;
    config.Slot0.kA = 0.05;
    config.Slot0.kG = 0.18;
    config.Slot0.GravityType = GravityTypeValue.Arm_Cosine;
    config.MotionMagic.MotionMagicCruiseVelocity = 0.5;
    config.MotionMagic.MotionMagicAcceleration = 1.5;
    motor.configure(config);
    motor.resetPosition(Units.degreesToRotations(ArmConstants.BOOT_ANGLE_DEG));
  }

  @Override
  public void updateInputs(ArmIOInputs inputs) {
    motor.updateInputs(motorInputs);
    inputs.connected = motorInputs.connected;
    inputs.positionDegrees = Units.rotationsToDegrees(motorInputs.positionRot);
    inputs.velocityDegPerSec = Units.rotationsToDegrees(motorInputs.velocityRps);
    inputs.appliedVolts = motorInputs.appliedVolts;
    inputs.statorCurrentAmps = motorInputs.statorCurrentAmps;
    inputs.supplyCurrentAmps = motorInputs.supplyCurrentAmps;
    inputs.tempCelsius = motorInputs.tempCelsius;
    // MotorIO doesn't read the profile's reference: report the goal instead
    inputs.setpointDegrees = goalDegrees;
  }

  @Override
  public void setGoal(double angleDegrees) {
    goalDegrees = angleDegrees;
    motor.setMotionMagic(Units.degreesToRotations(angleDegrees), 0, 0.0);
  }
}
