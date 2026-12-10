package frc.robot.subsystems.arm;

import com.ctre.phoenix6.hardware.TalonFX;
import org.littletonrobotics.junction.Logger;

/**
 * The getter-heavy way to read the arm (chapter 1.1, task 4). Given by the course: don't edit it,
 * stop using it.
 *
 * <p>Each getter asks for one signal on its own and waits for it, the way a blocking read on a busy
 * CAN bus does (here: {@value #CAN_READ_MS} ms each). Six of them every loop is a big part of a 20
 * ms loop.
 *
 * <p>Course instrumentation: every call is counted and logged as {@code Course/Arm/SlowReads}. The
 * grader checks that nothing calls these while the robot is enabled.
 */
public final class ArmSlowReads {
  /** How long each read waits, in milliseconds. */
  public static final long CAN_READ_MS = 2;

  private final TalonFX motor;
  private long calls;

  public ArmSlowReads(TalonFX motor) {
    this.motor = motor;
  }

  /** Mechanism rotations (motor rotations until the gear ratio is configured). */
  public double positionRotations() {
    waitForBus();
    return motor.getPosition().getValueAsDouble();
  }

  /** Mechanism rotations per second. */
  public double velocityRps() {
    waitForBus();
    return motor.getVelocity().getValueAsDouble();
  }

  public double statorCurrentAmps() {
    waitForBus();
    return motor.getStatorCurrent().getValueAsDouble();
  }

  public double supplyCurrentAmps() {
    waitForBus();
    return motor.getSupplyCurrent().getValueAsDouble();
  }

  public double appliedVolts() {
    waitForBus();
    return motor.getMotorVoltage().getValueAsDouble();
  }

  public double tempCelsius() {
    waitForBus();
    return motor.getDeviceTemp().getValueAsDouble();
  }

  private void waitForBus() {
    calls++;
    Logger.recordOutput("Course/Arm/SlowReads", calls);
    long end = System.nanoTime() + CAN_READ_MS * 1_000_000L;
    while (System.nanoTime() < end) {
      Thread.onSpinWait();
    }
  }
}
