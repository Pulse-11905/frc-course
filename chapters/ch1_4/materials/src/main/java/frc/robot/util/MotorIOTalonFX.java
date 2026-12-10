package frc.robot.util;

import com.ctre.phoenix6.BaseStatusSignal;
import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.configs.SoftwareLimitSwitchConfigs;
import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.controls.DutyCycleOut;
import com.ctre.phoenix6.controls.Follower;
import com.ctre.phoenix6.controls.MotionMagicVoltage;
import com.ctre.phoenix6.controls.NeutralOut;
import com.ctre.phoenix6.controls.PositionVoltage;
import com.ctre.phoenix6.controls.VelocityVoltage;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.MotorAlignmentValue;
import org.wpilib.units.measure.Angle;
import org.wpilib.units.measure.AngularVelocity;
import org.wpilib.units.measure.Current;
import org.wpilib.units.measure.Temperature;
import org.wpilib.units.measure.Voltage;

/**
 * {@link MotorIO} on a TalonFX: what you did for the arm in chapters 1.1–1.3, once for every
 * mechanism. Every control request is made once and reused; every signal is refreshed together,
 * once per loop, at 50 Hz, with nothing else on the bus. Given by the course: don't edit it.
 */
public class MotorIOTalonFX implements MotorIO {
  private final TalonFX motor;
  private final StatusSignal<Angle> position;
  private final StatusSignal<AngularVelocity> velocity;
  private final StatusSignal<Voltage> appliedVolts;
  private final StatusSignal<Current> statorCurrent;
  private final StatusSignal<Current> supplyCurrent;
  private final StatusSignal<Temperature> temperature;

  private final VoltageOut voltageRequest = new VoltageOut(0).withEnableFOC(false);
  private final DutyCycleOut dutyCycleRequest = new DutyCycleOut(0).withEnableFOC(false);
  private final PositionVoltage positionRequest = new PositionVoltage(0).withEnableFOC(false);
  private final VelocityVoltage velocityRequest = new VelocityVoltage(0).withEnableFOC(false);
  private final MotionMagicVoltage motionMagicRequest =
      new MotionMagicVoltage(0).withEnableFOC(false);
  private final NeutralOut neutralRequest = new NeutralOut();
  private final SoftwareLimitSwitchConfigs softLimits = new SoftwareLimitSwitchConfigs();

  public MotorIOTalonFX(int canId) {
    motor = new TalonFX(canId, new CANBus());
    position = motor.getPosition();
    velocity = motor.getVelocity();
    appliedVolts = motor.getMotorVoltage();
    statorCurrent = motor.getStatorCurrent();
    supplyCurrent = motor.getSupplyCurrent();
    temperature = motor.getDeviceTemp();
    BaseStatusSignal.setUpdateFrequencyForAll(
        50.0, position, velocity, appliedVolts, statorCurrent, supplyCurrent, temperature);
    motor.optimizeBusUtilization();
  }

  @Override
  public void updateInputs(MotorIOInputs inputs) {
    inputs.connected =
        BaseStatusSignal.refreshAll(
                position, velocity, appliedVolts, statorCurrent, supplyCurrent, temperature)
            .isOK();
    inputs.positionRot = position.getValueAsDouble();
    inputs.velocityRps = velocity.getValueAsDouble();
    inputs.appliedVolts = appliedVolts.getValueAsDouble();
    inputs.statorCurrentAmps = statorCurrent.getValueAsDouble();
    inputs.supplyCurrentAmps = supplyCurrent.getValueAsDouble();
    inputs.tempCelsius = temperature.getValueAsDouble();
  }

  @Override
  public void configure(TalonFXConfiguration config) {
    motor.getConfigurator().apply(config);
    softLimits.ForwardSoftLimitThreshold = config.SoftwareLimitSwitch.ForwardSoftLimitThreshold;
    softLimits.ReverseSoftLimitThreshold = config.SoftwareLimitSwitch.ReverseSoftLimitThreshold;
    softLimits.ForwardSoftLimitEnable = config.SoftwareLimitSwitch.ForwardSoftLimitEnable;
    softLimits.ReverseSoftLimitEnable = config.SoftwareLimitSwitch.ReverseSoftLimitEnable;
  }

  @Override
  public void setVoltage(double volts) {
    motor.setControl(voltageRequest.withOutput(volts));
  }

  @Override
  public void setDutyCycle(double dutyCycle) {
    motor.setControl(dutyCycleRequest.withOutput(dutyCycle));
  }

  @Override
  public void setPosition(double positionRot, int slot, double feedforwardVolts) {
    motor.setControl(
        positionRequest.withPosition(positionRot).withSlot(slot).withFeedForward(feedforwardVolts));
  }

  @Override
  public void setVelocity(double velocityRps, int slot, double feedforwardVolts) {
    motor.setControl(
        velocityRequest.withVelocity(velocityRps).withSlot(slot).withFeedForward(feedforwardVolts));
  }

  @Override
  public void setMotionMagic(double positionRot, int slot, double feedforwardVolts) {
    motor.setControl(
        motionMagicRequest
            .withPosition(positionRot)
            .withSlot(slot)
            .withFeedForward(feedforwardVolts));
  }

  @Override
  public void stop() {
    motor.setControl(neutralRequest);
  }

  @Override
  public void follow(int leaderCanId, boolean opposeLeader) {
    motor.setControl(
        new Follower(
            leaderCanId, opposeLeader ? MotorAlignmentValue.Opposed : MotorAlignmentValue.Aligned));
  }

  @Override
  public void resetPosition(double positionRot) {
    motor.setPosition(positionRot);
  }

  @Override
  public void enableSoftLimits(boolean enable) {
    softLimits.ForwardSoftLimitEnable = enable;
    softLimits.ReverseSoftLimitEnable = enable;
    motor.getConfigurator().apply(softLimits);
  }
}
