package frc.robot.subsystems.arm;

import org.littletonrobotics.junction.AutoLog;

/**
 * What the arm's hardware can do, without saying how. {@link ArmIOTalonFX} does it with a TalonFX;
 * in replay an empty implementation does nothing, and the inputs come from the log instead.
 */
public interface ArmIO {
  /**
   * Everything the arm reads from its hardware in one loop. AdvantageKit logs it under {@code
   * Arm/...} and, in replay, fills it back in from the log by these exact names.
   */
  @AutoLog
  class ArmIOInputs {
    public boolean connected = false;
    public double positionDegrees = 0.0;
    public double velocityDegPerSec = 0.0;
    public double appliedVolts = 0.0;
    public double statorCurrentAmps = 0.0;
    public double supplyCurrentAmps = 0.0;
    public double tempCelsius = 0.0;

    /** Where the Talon's Motion Magic profile is right now (its closed-loop reference). */
    public double setpointDegrees = 0.0;
  }

  /** Read the hardware into {@code inputs}. */
  default void updateInputs(ArmIOInputs inputs) {}

  /** Move to an angle (degrees, positive = up) along the Talon's Motion Magic profile. */
  default void setGoal(double angleDegrees) {}

  /** Chapter 1.5: drive the motor at exactly this voltage (positive = up), no closed loop. */
  default void setVoltage(double volts) {}

  /** Chapter 1.5: the closed loop's kP and kD (volts per arm rotation, per rotation per second). */
  default void setGains(double kP, double kD) {}

  /** Chapter 1.5: the Motion Magic limits (arm rotations per second, per second squared). */
  default void setMotionMagic(double cruiseRotPerSec, double accelRotPerSec2) {}
}
