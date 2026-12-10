package frc.robot.util;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import frc.robot.Constants;
import frc.robot.CourseHooks;
import org.littletonrobotics.junction.AutoLog;

/**
 * One motor controller, for any mechanism: the IO layer you wrote by hand for the arm in chapter
 * 1.3, made generic (in the style of 254's {@code MotorIO}). Given by the course from chapter 1.4
 * on: don't edit it.
 *
 * <p>Units are the mechanism's: whatever {@code Feedback.SensorToMechanismRatio} in the
 * configuration makes one "rotation". For the elevator that's a meter of travel, so {@code
 * positionRot} reads meters and {@code velocityRps} meters per second.
 *
 * <p>Get one with {@link #create(int)}: a {@link MotorIOTalonFX} in REAL and SIM, one that does
 * nothing in REPLAY, and the course grader's fake in its stepped scenarios (the method names below
 * are the ones the grader knows: keep them).
 */
public interface MotorIO {
  /** What one motor reads every loop. Logged by the subsystem with {@code processInputs}. */
  @AutoLog
  class MotorIOInputs {
    public boolean connected = false;
    public double positionRot = 0.0;
    public double velocityRps = 0.0;
    public double appliedVolts = 0.0;
    public double statorCurrentAmps = 0.0;
    public double supplyCurrentAmps = 0.0;
    public double tempCelsius = 0.0;
  }

  /** Read the motor into {@code inputs} (one refresh of all its signals). */
  default void updateInputs(MotorIOInputs inputs) {}

  /** Apply a whole configuration (once, in the mechanism's constructor). */
  default void configure(TalonFXConfiguration config) {}

  /** Open loop: volts. */
  default void setVoltage(double volts) {}

  /** Open loop: a fraction of the supply voltage, -1 to 1. */
  default void setDutyCycle(double dutyCycle) {}

  /** The Talon's position loop (PositionVoltage) on a slot, plus an extra feedforward. */
  default void setPosition(double positionRot, int slot, double feedforwardVolts) {}

  /** The Talon's velocity loop (VelocityVoltage) on a slot, plus an extra feedforward. */
  default void setVelocity(double velocityRps, int slot, double feedforwardVolts) {}

  /** A Motion Magic move (MotionMagicVoltage) to a position, on a slot, plus a feedforward. */
  default void setMotionMagic(double positionRot, int slot, double feedforwardVolts) {}

  /** Neutral output (brake or coast, as configured). */
  default void stop() {}

  /** Follow another motor's output, in the same or the opposite direction. */
  default void follow(int leaderCanId, boolean opposeLeader) {}

  /** Tell the motor where it is now (it reads 0 at power-on wherever the mechanism is). */
  default void resetPosition(double positionRot) {}

  /** Turn the configured soft limits on or off (thresholds come from {@link #configure}). */
  default void enableSoftLimits(boolean enable) {}

  /** The motor with this CAN ID, for the current mode (see the class comment). */
  static MotorIO create(int canId) {
    if (CourseHooks.motorIOFactory != null) {
      return (MotorIO) CourseHooks.motorIOFactory.apply(canId);
    }
    if (Constants.currentMode == Constants.Mode.REPLAY) {
      return new MotorIO() {};
    }
    return new MotorIOTalonFX(canId);
  }
}
