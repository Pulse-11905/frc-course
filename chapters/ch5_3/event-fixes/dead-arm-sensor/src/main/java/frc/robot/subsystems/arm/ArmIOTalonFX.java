package frc.robot.subsystems.arm;

import com.ctre.phoenix6.BaseStatusSignal;
import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.configs.CANcoderConfiguration;
import com.ctre.phoenix6.configs.MotionMagicConfigs;
import com.ctre.phoenix6.configs.Slot0Configs;
import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.controls.MotionMagicVoltage;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.CANcoder;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.FeedbackSensorSourceValue;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import frc.robot.util.CanBus;
import frc.robot.util.PhoenixUtil;
import org.wpilib.math.filter.Debouncer;
import org.wpilib.math.filter.Debouncer.DebounceType;
import org.wpilib.math.util.Units;
import org.wpilib.units.measure.Angle;
import org.wpilib.units.measure.AngularVelocity;
import org.wpilib.units.measure.Current;
import org.wpilib.units.measure.Temperature;
import org.wpilib.units.measure.Voltage;

/**
 * The arm on its TalonFX: chapter 1.1's configuration and reads, chapter 1.2's closed loop, (1.4)
 * the CANcoder on the arm's axle as the Talon's feedback, so the angle is right from the moment the
 * robot boots, wherever the arm is, and (1.5) feedforward measured with SysId, a plain voltage path
 * for SysId, and kP / Motion Magic limits that the arm can change while it runs, and (1.6) a
 * connected flag that knows when the motor drops off the CAN bus.
 */
public class ArmIOTalonFX implements ArmIO {
  /** Stator current limit: enough to move the arm, low enough to survive a stall on a stop. */
  private static final double STATOR_LIMIT_AMPS = 40.0;

  // Slot 0 feedforward, in Phoenix's units for an arm measured in arm rotations (after the gear
  // ratio). Chapter 1.5: from SysId's fit of the "sysid" scenario (arm mechanism, Degrees, the four
  // tests in logs/sysid-s1.wpilog), converted from volts per degree to volts per rotation (x 360).
  // The 1.2 values worked out from the spec's CAD numbers were 0.013 / 7.4 / 0.05 / 0.24.
  /** Volts to overcome friction, in the direction of motion. */
  private static final double KS = 0.035;

  /** Volts per arm rotation per second. */
  private static final double KV = 7.16;

  /** Volts per arm rotation per second squared (SysId's fit; the 20 ms log barely sees it). */
  private static final double KA = 0.020;

  /** Volts that hold the arm level against gravity (scaled by the cosine of the angle). */
  private static final double KG = 0.413;

  /**
   * Chapter 1.6: the motor counts as disconnected once its signals have failed to arrive for this
   * long (seconds). One late frame is a hiccup, not a fault: a few loops of them are filtered out;
   * a real disconnect still raises the alert well within half a second.
   */
  private static final double DISCONNECTED_AFTER_S = 0.2;

  private final TalonFX motor = new TalonFX(ArmConstants.MOTOR_ID, new CANBus());
  private final CANcoder cancoder = new CANcoder(ArmConstants.CANCODER_ID, new CANBus());
  // EnableFOC defaults to true, a Phoenix Pro feature: the core course drives without it
  private final MotionMagicVoltage motionRequest =
      new MotionMagicVoltage(0).withSlot(0).withEnableFOC(false);
  private final VoltageOut voltageRequest = new VoltageOut(0).withEnableFOC(false);
  // Kept whole, so that changing kP doesn't wipe the rest of Slot 0
  private final Slot0Configs slot0 = new Slot0Configs();
  private final MotionMagicConfigs motionMagic = new MotionMagicConfigs();

  // Falling: true -> false only after DISCONNECTED_AFTER_S of failures; back to true at once
  private final Debouncer connectedDebounce =
      new Debouncer(DISCONNECTED_AFTER_S, DebounceType.FALLING);

  private final StatusSignal<Angle> position = motor.getPosition();
  private final StatusSignal<AngularVelocity> velocity = motor.getVelocity();
  private final StatusSignal<Current> statorCurrent = motor.getStatorCurrent();
  private final StatusSignal<Current> supplyCurrent = motor.getSupplyCurrent();
  private final StatusSignal<Voltage> appliedVolts = motor.getMotorVoltage();
  private final StatusSignal<Temperature> temperature = motor.getDeviceTemp();
  private final StatusSignal<Double> reference = motor.getClosedLoopReference();

  public ArmIOTalonFX() {
    // The CANcoder reads the arm's absolute angle: with this robot's magnet offset, 0 = level
    CANcoderConfiguration cancoderConfig = new CANcoderConfiguration();
    cancoderConfig.MagnetSensor.MagnetOffset = ArmConstants.CANCODER_MAGNET_OFFSET_ROT;
    PhoenixUtil.tryUntilOk(5, () -> cancoder.getConfigurator().apply(cancoderConfig, 0.25));

    TalonFXConfiguration config = new TalonFXConfiguration();
    // EVENT FIX (5.3, revert when the CANcoder is replaced): the arm's CANcoder is broken, its
    // reading never changes after power-on. Until it's replaced, use the motor's own encoder and
    // the pit rule "power on with the arm on its stowed stop" (set below).
    config.Feedback.FeedbackSensorSource = FeedbackSensorSourceValue.RotorSensor;
    config.Feedback.SensorToMechanismRatio = ArmConstants.GEAR_RATIO;
    // The motor is mounted so that counter-clockwise moves the arm down: positive must mean up
    config.MotorOutput.Inverted = InvertedValue.Clockwise_Positive;
    // Hold still when disabled instead of falling onto the bumper
    config.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    config.CurrentLimits.StatorCurrentLimit = STATOR_LIMIT_AMPS;
    config.CurrentLimits.StatorCurrentLimitEnable = true;

    // The closed loop runs on the Talon at 1 kHz, whatever the robot loop is doing. kP, kD and the
    // Motion Magic limits come from Arm's tunables (setPid, setMotionMagic) on its first loop.
    slot0.kS = KS;
    slot0.kV = KV;
    slot0.kA = KA;
    slot0.kG = KG;
    // Gravity pulls hardest when the arm is level (position 0) and not at all when it's vertical
    slot0.GravityType = GravityTypeValue.Arm_Cosine;
    config.Slot0 = slot0;
    config.MotionMagic = motionMagic;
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
    // EVENT FIX: the arm powers on resting on its stowed stop
    motor.setPosition(Units.degreesToRotations(ArmConstants.HARD_STOP_MAX_DEG));
  }

  @Override
  public void updateInputs(ArmIOInputs inputs) {
    // One refresh for every signal, once per loop. Its status says whether they all arrived:
    // CanBus reports it as a real bus would (in sim, the world's unplugged motor too)
    var status =
        CanBus.status(
            ArmConstants.MOTOR_ID,
            BaseStatusSignal.refreshAll(
                position,
                velocity,
                statorCurrent,
                supplyCurrent,
                appliedVolts,
                temperature,
                reference));
    inputs.connected = connectedDebounce.calculate(status.isOK());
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

  @Override
  public void setVoltage(double volts) {
    motor.setControl(voltageRequest.withOutput(volts));
  }

  @Override
  public void setPid(double kP, double kD) {
    slot0.kP = kP;
    slot0.kD = kD;
    PhoenixUtil.tryUntilOk(5, () -> motor.getConfigurator().apply(slot0, 0.25));
  }

  @Override
  public void setMotionMagic(double cruiseRotPerSec, double accelRotPerSec2) {
    motionMagic.MotionMagicCruiseVelocity = cruiseRotPerSec;
    motionMagic.MotionMagicAcceleration = accelRotPerSec2;
    PhoenixUtil.tryUntilOk(5, () -> motor.getConfigurator().apply(motionMagic, 0.25));
  }
}
