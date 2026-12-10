package frc.robot.pro;

import com.ctre.phoenix6.BaseStatusSignal;
import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.configs.CANcoderConfiguration;
import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.controls.MotionMagicVoltage;
import com.ctre.phoenix6.hardware.CANcoder;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.FeedbackSensorSourceValue;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import frc.robot.subsystems.arm.ArmConstants;
import frc.robot.subsystems.arm.ArmIO;
import frc.robot.util.PhoenixUtil;
import org.wpilib.math.util.Units;
import org.wpilib.units.measure.Angle;
import org.wpilib.units.measure.AngularVelocity;
import org.wpilib.units.measure.Current;
import org.wpilib.units.measure.Temperature;
import org.wpilib.units.measure.Voltage;

/**
 * The arm with Phoenix Pro (optional Pro chapter): the same as ArmIOTalonFX, but the Talon fuses
 * the CANcoder with its own rotor sensor (FusedCANcoder: the CANcoder's absolute angle, the rotor's
 * resolution and speed), and commutates with FOC (field-oriented control: more torque per amp).
 * Used only when {@link ProMode#enabled()}.
 */
public class ArmIOTalonFXPro implements ArmIO {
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

  /** Volts that hold the arm level against gravity (scaled by the cosine of the angle). */
  private static final double KG = 0.18;

  /** Motion Magic: the arm's fastest speed (arm rotations per second; 0.5 = 180°/s). */
  private static final double CRUISE_RPS = 0.5;

  /** Motion Magic: how hard it speeds up and slows down (arm rotations per second squared). */
  private static final double ACCEL_RPS2 = 1.5;

  private final TalonFX motor = new TalonFX(ArmConstants.MOTOR_ID, new CANBus());
  private final CANcoder cancoder = new CANcoder(ArmConstants.CANCODER_ID, new CANBus());
  // Pro: FOC commutation for every move
  private final MotionMagicVoltage motionRequest =
      new MotionMagicVoltage(0).withSlot(0).withEnableFOC(true);

  private final StatusSignal<Angle> position = motor.getPosition();
  private final StatusSignal<AngularVelocity> velocity = motor.getVelocity();
  private final StatusSignal<Current> statorCurrent = motor.getStatorCurrent();
  private final StatusSignal<Current> supplyCurrent = motor.getSupplyCurrent();
  private final StatusSignal<Voltage> appliedVolts = motor.getMotorVoltage();
  private final StatusSignal<Temperature> temperature = motor.getDeviceTemp();
  private final StatusSignal<Double> reference = motor.getClosedLoopReference();

  public ArmIOTalonFXPro() {
    // The CANcoder reads the arm's absolute angle: with this robot's magnet offset, 0 = level
    CANcoderConfiguration cancoderConfig = new CANcoderConfiguration();
    cancoderConfig.MagnetSensor.MagnetOffset = ArmConstants.CANCODER_MAGNET_OFFSET_ROT;
    PhoenixUtil.tryUntilOk(5, () -> cancoder.getConfigurator().apply(cancoderConfig, 0.25));

    TalonFXConfiguration config = new TalonFXConfiguration();
    // Pro: the Talon fuses the CANcoder (absolute) with its rotor (fine, fast, no CAN delay);
    // 1 CANcoder turn = 1 arm turn, and the rotor turns 60 times per CANcoder turn
    config.Feedback.FeedbackSensorSource = FeedbackSensorSourceValue.RemoteCANcoder;
    config.Feedback.FeedbackRemoteSensorID = ArmConstants.CANCODER_ID;
    config.Feedback.SensorToMechanismRatio = ArmConstants.CANCODER_TO_ARM_RATIO;
    config.Feedback.RotorToSensorRatio = ArmConstants.GEAR_RATIO;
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
    // Checked and retried: a device that doesn't answer at boot would silently keep its defaults
    PhoenixUtil.tryUntilOk(5, () -> motor.getConfigurator().apply(config, 0.25));

    // Every signal the arm reads, at the loop's rate; nothing else on the bus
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
  public void updateInputs(ArmIOInputs inputs) {
    // One refresh for every signal, once per loop
    inputs.connected =
        BaseStatusSignal.refreshAll(
                position,
                velocity,
                statorCurrent,
                supplyCurrent,
                appliedVolts,
                temperature,
                reference)
            .isOK();
    inputs.positionDegrees = Units.rotationsToDegrees(position.getValueAsDouble());
    inputs.velocityDegPerSec = Units.rotationsToDegrees(velocity.getValueAsDouble());
    inputs.appliedVolts = appliedVolts.getValueAsDouble();
    inputs.statorCurrentAmps = statorCurrent.getValueAsDouble();
    inputs.supplyCurrentAmps = supplyCurrent.getValueAsDouble();
    inputs.tempCelsius = temperature.getValueAsDouble();
    inputs.setpointDegrees = Units.rotationsToDegrees(reference.getValueAsDouble());
  }

  @Override
  public void setGoal(double angleDegrees) {
    motor.setControl(motionRequest.withPosition(Units.degreesToRotations(angleDegrees)));
  }
}
