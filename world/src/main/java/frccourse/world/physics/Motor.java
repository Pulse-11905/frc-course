package frccourse.world.physics;

import edu.wpi.first.math.system.plant.DCMotor;

/**
 * Electrical model of one brushless motor: stator current from terminal voltage and rotor speed.
 *
 * <p>Uses WPILib's Kraken X60 <em>FOC</em> constants even without FOC: Phoenix's TalonFX sim
 * (MotorType.KrakenX60) computes current with that winding resistance, so the world's current then
 * matches what the Talon reports and limits (spike pitfall 3).
 *
 * <p>Terminal voltage {@code NaN} means the output is open (coast): no current, no torque. A
 * terminal voltage of 0 means the windings are shorted (brake): back-EMF drives a braking current.
 */
public final class Motor {
  public final double resistanceOhms;
  public final double kvRadPerSecPerVolt;
  public final double ktNmPerAmp;
  public final double freeCurrentAmps;

  public Motor(double resistanceOhms, double kvRadPerSecPerVolt, double ktNmPerAmp, double freeCurrentAmps) {
    this.resistanceOhms = resistanceOhms;
    this.kvRadPerSecPerVolt = kvRadPerSecPerVolt;
    this.ktNmPerAmp = ktNmPerAmp;
    this.freeCurrentAmps = freeCurrentAmps;
  }

  /** The course robot's motor (robot-spec.yml {@code motor.model}). */
  public static Motor krakenX60() {
    DCMotor m = DCMotor.getKrakenX60Foc(1);
    return new Motor(m.rOhms, m.KvRadPerSecPerVolt, m.KtNMPerAmp, m.freeCurrentAmps);
  }

  /**
   * The motor as a Talon's firmware sees it with FOC off (trapezoidal commutation): WPILib's
   * non-FOC Kraken X60 constants. The world's physics uses {@link #krakenX60()}; the stepped Talon
   * model computes its current limits with this one, as the Phoenix simulator does (Talon bench:
   * a stalled motor under a 40 A stator limit gets 1.29 V from Phoenix, 40 A x 0.032 ohm, where
   * the FOC resistance would give 0.99 V).
   */
  public static Motor krakenX60Trapezoidal() {
    DCMotor m = DCMotor.getKrakenX60(1);
    return new Motor(m.rOhms, m.KvRadPerSecPerVolt, m.KtNMPerAmp, m.freeCurrentAmps);
  }

  /** Stator current (A) at {@code volts} (NaN = open/coast) and rotor speed (rad/s). */
  public double current(double volts, double rotorRadPerSec) {
    if (Double.isNaN(volts)) {
      return 0.0;
    }
    return (volts - rotorRadPerSec / kvRadPerSecPerVolt) / resistanceOhms;
  }

  /** Rotor torque (N·m) for a stator current. */
  public double torque(double amps) {
    return ktNmPerAmp * amps;
  }

  /** Supply (battery-side) current for a stator current at a terminal voltage and bus voltage. */
  public static double supplyCurrent(double statorAmps, double volts, double busVolts) {
    if (Double.isNaN(volts) || busVolts <= 0) {
      return 0.0;
    }
    return statorAmps * volts / busVolts;
  }
}
