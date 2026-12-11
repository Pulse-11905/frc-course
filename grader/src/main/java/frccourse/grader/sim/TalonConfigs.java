package frccourse.grader.sim;

import com.ctre.phoenix6.configs.SlotConfigs;
import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import com.ctre.phoenix6.signals.StaticFeedforwardSignValue;
import frccourse.world.io.SteppedTalon;

/**
 * Stepped mode: the parts of a Phoenix {@link TalonFXConfiguration} the world's {@link
 * SteppedTalon} models, so the given {@code MotorIO.configure(TalonFXConfiguration)} (chapter 1.4
 * on) configures the fake the same way it configures a real Talon: sensor-to-mechanism ratio,
 * inversion, neutral mode, stator current limit, soft limits, Motion Magic, and slots 0–2 (kP kI
 * kD kS kV kA kG, arm-cosine or elevator-static gravity).
 */
public final class TalonConfigs {
  private TalonConfigs() {}

  public static SteppedTalon.Config toStepped(TalonFXConfiguration c) {
    SteppedTalon.Config s = new SteppedTalon.Config();
    s.sensorToMechanismRatio = c.Feedback.SensorToMechanismRatio;
    s.invertedClockwisePositive = c.MotorOutput.Inverted == InvertedValue.Clockwise_Positive;
    s.brake = c.MotorOutput.NeutralMode == NeutralModeValue.Brake;
    s.statorCurrentLimitAmps = c.CurrentLimits.StatorCurrentLimitEnable ? c.CurrentLimits.StatorCurrentLimit : 0;
    s.supplyCurrentLimitAmps = c.CurrentLimits.SupplyCurrentLimitEnable ? c.CurrentLimits.SupplyCurrentLimit : 0;
    s.supplyCurrentLowerLimitAmps = c.CurrentLimits.SupplyCurrentLowerLimit;
    s.supplyCurrentLowerTimeS = c.CurrentLimits.SupplyCurrentLowerTime;
    s.softForwardEnabled = c.SoftwareLimitSwitch.ForwardSoftLimitEnable;
    s.softReverseEnabled = c.SoftwareLimitSwitch.ReverseSoftLimitEnable;
    s.softForwardRot = c.SoftwareLimitSwitch.ForwardSoftLimitThreshold;
    s.softReverseRot = c.SoftwareLimitSwitch.ReverseSoftLimitThreshold;
    s.continuousWrap = c.ClosedLoopGeneral.ContinuousWrap;
    s.motionMagicCruiseRps = c.MotionMagic.MotionMagicCruiseVelocity;
    s.motionMagicAccelRpss = c.MotionMagic.MotionMagicAcceleration;
    slot(s.slots[0], SlotConfigs.from(c.Slot0));
    slot(s.slots[1], SlotConfigs.from(c.Slot1));
    slot(s.slots[2], SlotConfigs.from(c.Slot2));
    return s;
  }

  private static void slot(SteppedTalon.Slot d, SlotConfigs s) {
    d.kP = s.kP;
    d.kI = s.kI;
    d.kD = s.kD;
    d.kS = s.kS;
    d.kV = s.kV;
    d.kA = s.kA;
    d.kG = s.kG;
    d.kSUseClosedLoopSign = s.StaticFeedforwardSign == StaticFeedforwardSignValue.UseClosedLoopSign;
    d.gravity = s.kG == 0
        ? SteppedTalon.Gravity.NONE
        : s.GravityType == GravityTypeValue.Arm_Cosine ? SteppedTalon.Gravity.ARM_COSINE : SteppedTalon.Gravity.ELEVATOR_STATIC;
  }
}
