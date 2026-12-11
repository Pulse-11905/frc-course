package frccourse.world.physics;

import org.wpilib.math.system.DCMotor;

/**
 * Electrical model of one brushless motor: stator current from terminal voltage and rotor speed.
 *
 * <p>Two constant sets, WPILib's Kraken X60 and Kraken X60 <em>FOC</em>: the world's current must
 * match what the Talon reports and limits. Phoenix 6 26.x's TalonFX sim used the FOC winding
 * resistance for every request (spike pitfall 3); Phoenix 6 26.70 (WPILib 2027) uses the non-FOC
 * motor for non-FOC requests, so a real-time mechanism follows the request's FOC flag
 * ({@link #setFoc}, from the Talon's control mode). The stepped model runs the non-FOC set
 * (every MotorIO request is a core one). The final fields are the FOC set.
 *
 * <p>Terminal voltage {@code NaN} means the output is open (coast): no current, no torque. A
 * terminal voltage of 0 means the windings are shorted (brake): back-EMF drives a braking current.
 */
public final class Motor {
  public final double resistanceOhms;
  public final double kvRadPerSecPerVolt;
  public final double ktNmPerAmp;
  public final double freeCurrentAmps;

  // the non-FOC set (= the FOC set for a motor built from one set)
  private final double rNoFoc, kvNoFoc, ktNoFoc;
  private volatile boolean foc = true;

  public Motor(double resistanceOhms, double kvRadPerSecPerVolt, double ktNmPerAmp, double freeCurrentAmps) {
    this(resistanceOhms, kvRadPerSecPerVolt, ktNmPerAmp, freeCurrentAmps,
        resistanceOhms, kvRadPerSecPerVolt, ktNmPerAmp);
  }

  private Motor(double r, double kv, double kt, double free, double rNoFoc, double kvNoFoc, double ktNoFoc) {
    this.resistanceOhms = r;
    this.kvRadPerSecPerVolt = kv;
    this.ktNmPerAmp = kt;
    this.freeCurrentAmps = free;
    this.rNoFoc = rNoFoc;
    this.kvNoFoc = kvNoFoc;
    this.ktNoFoc = ktNoFoc;
  }

  /** The course robot's motor (robot-spec.yml {@code motor.model}): Kraken X60, FOC and not. */
  public static Motor krakenX60() {
    DCMotor f = DCMotor.getKrakenX60Foc(1);
    DCMotor n = DCMotor.getKrakenX60(1);
    return new Motor(f.R, f.Kv, f.Kt, f.freeCurrent, n.R, n.Kv, n.Kt);
  }

  /**
   * The Kraken X60 with one constant set chosen up front: {@code foc = false} is the motor a core
   * (non-Pro) request runs, the one chapter 1.2's kG, 1.5's grading and 1.7's replay use.
   */
  public static Motor krakenX60(boolean foc) {
    Motor m = krakenX60();
    m.setFoc(foc);
    return m;
  }

  /** Winding resistance (Ω) of the constant set in use ({@link #setFoc}). */
  public double resistance() {
    return foc ? resistanceOhms : rNoFoc;
  }

  /** Speed per volt (rad/s per V) of the constant set in use. */
  public double kv() {
    return foc ? kvRadPerSecPerVolt : kvNoFoc;
  }

  /** Torque per amp (N·m per A) of the constant set in use. */
  public double kt() {
    return foc ? ktNmPerAmp : ktNoFoc;
  }

  /** Which constant set {@link #current} and {@link #torque} use (true = FOC, the default). */
  public void setFoc(boolean foc) {
    this.foc = foc;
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
    return new Motor(m.R, m.Kv, m.Kt, m.freeCurrent);
  }

  /** Stator current (A) at {@code volts} (NaN = open/coast) and rotor speed (rad/s). */
  public double current(double volts, double rotorRadPerSec) {
    if (Double.isNaN(volts)) {
      return 0.0;
    }
    return foc
        ? (volts - rotorRadPerSec / kvRadPerSecPerVolt) / resistanceOhms
        : (volts - rotorRadPerSec / kvNoFoc) / rNoFoc;
  }

  /** Rotor torque (N·m) for a stator current. */
  public double torque(double amps) {
    return (foc ? ktNmPerAmp : ktNoFoc) * amps;
  }

  /** Supply (battery-side) current for a stator current at a terminal voltage and bus voltage. */
  public static double supplyCurrent(double statorAmps, double volts, double busVolts) {
    if (Double.isNaN(volts) || busVolts <= 0) {
      return 0.0;
    }
    return statorAmps * volts / busVolts;
  }
}
