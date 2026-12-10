package frc.robot.subsystems.arm;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.math.filter.Debouncer;
import edu.wpi.first.math.filter.Debouncer.DebounceType;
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
 * with the course's own feedforward on the motor's encoder, starting from the stowed hard stop,
 * where the stepped scenarios boot it. Like your {@link ArmIOTalonFX} it takes kP / kD and the
 * Motion Magic limits from your {@code Arm}'s tunables (chapter 1.5), drives a plain voltage for
 * SysId, and debounces its connected flag (chapter 1.6). On the real robot and in {@code
 * simulateJava} your {@link ArmIOTalonFX} stays in charge: pick it with {@link #steppedGrading()}
 * (chapter 2.1 task 2).
 */
public class ArmIOMotorIO implements ArmIO {
  private final MotorIO motor = MotorIO.create(ArmConstants.MOTOR_ID);
  private final MotorIO.MotorIOInputs motorInputs = new MotorIO.MotorIOInputs();
  // Kept whole: MotorIO applies a full configuration, so a gain change re-sends all of it
  private final TalonFXConfiguration config = new TalonFXConfiguration();
  private final Debouncer connectedDebounce = new Debouncer(0.2, DebounceType.kFalling);
  private double goalDegrees = ArmConstants.BOOT_ANGLE_DEG;

  /** True only while the course grader runs a stepped scenario. */
  public static boolean steppedGrading() {
    return CourseHooks.motorIOFactory != null;
  }

  public ArmIOMotorIO() {
    config.Feedback.SensorToMechanismRatio = ArmConstants.GEAR_RATIO;
    config.MotorOutput.Inverted = InvertedValue.Clockwise_Positive;
    config.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    config.CurrentLimits.StatorCurrentLimit = 40.0;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    // Until the Arm's first loop sends its own (setPid, setMotionMagic)
    config.Slot0.kP = 60.0;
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
    inputs.connected = connectedDebounce.calculate(motorInputs.connected);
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

  @Override
  public void setVoltage(double volts) {
    motor.setVoltage(volts);
  }

  @Override
  public void setPid(double kP, double kD) {
    config.Slot0.kP = kP;
    config.Slot0.kD = kD;
    motor.configure(config);
  }

  @Override
  public void setMotionMagic(double cruiseRotPerSec, double accelRotPerSec2) {
    config.MotionMagic.MotionMagicCruiseVelocity = cruiseRotPerSec;
    config.MotionMagic.MotionMagicAcceleration = accelRotPerSec2;
    motor.configure(config);
  }
}
