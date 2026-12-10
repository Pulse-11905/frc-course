package frccourse.world.physics;

/**
 * A single-jointed arm on a gearbox: motor torque (times the gearbox's efficiency), gravity,
 * Coulomb and viscous friction, two rigid hard stops, an optional obstacle (a jam), and an external
 * disturbance torque. Angles in radians,
 * 0 = horizontal pointing out of the robot, positive = up.
 *
 * <p>Pure and single-threaded: the caller owns timing. Fixed sub-steps, so identical inputs give
 * bit-identical results (stepped mode relies on this).
 */
public final class ArmPhysics {
  public static final double MAX_SUBSTEP_S = 0.0002;
  public static final double G = 9.81;

  public record Params(
      Motor motor,
      int motorCount,
      double gearRatio,
      double massKg,
      double comM,
      double moiKgM2,
      double coulombNm,
      double viscousNmPerRadPerSec,
      double minRad,
      double maxRad,
      double efficiency) {
    /** A lossless gearbox (efficiency 1). */
    public Params(
        Motor motor,
        int motorCount,
        double gearRatio,
        double massKg,
        double comM,
        double moiKgM2,
        double coulombNm,
        double viscousNmPerRadPerSec,
        double minRad,
        double maxRad) {
      this(motor, motorCount, gearRatio, massKg, comM, moiKgM2, coulombNm, viscousNmPerRadPerSec, minRad, maxRad, 1.0);
    }
  }

  private final Params p;
  private double angleRad;
  private double velocity;
  private double accel;
  private double obstacleRad = Double.NaN;
  private double disturbanceNm;
  private boolean pinned;
  private boolean onStop;
  private final double[] statorAmps;
  private final double[] volts;

  public ArmPhysics(Params params, double bootRad) {
    this.p = params;
    this.angleRad = clamp(bootRad, p.minRad, p.maxRad);
    this.statorAmps = new double[p.motorCount];
    this.volts = new double[p.motorCount];
  }

  /** Torque gravity puts on the arm (N·m, negative pulls it down). */
  public double gravityNm(double rad) {
    return -p.massKg * G * p.comM * Math.cos(rad);
  }

  /** Advance {@code dt} s; {@code motorVolts[i]} is motor i's terminal voltage (NaN = coast). */
  public void step(double dt, double[] motorVolts) {
    if (dt <= 0) {
      return;
    }
    System.arraycopy(motorVolts, 0, volts, 0, p.motorCount);
    int n = Math.max(1, (int) Math.ceil(dt / MAX_SUBSTEP_S - 1e-9));
    double h = dt / n;
    for (int s = 0; s < n; s++) {
      double rotorSpeed = velocity * p.gearRatio;
      double motorNm = 0;
      for (int i = 0; i < p.motorCount; i++) {
        double amps = p.motor.current(volts[i], rotorSpeed);
        motorNm += p.efficiency * p.gearRatio * p.motor.torque(amps);
      }
      if (pinned) {
        velocity = 0;
        accel = 0;
      } else {
        double drive = motorNm + gravityNm(angleRad) - p.viscousNmPerRadPerSec * velocity + disturbanceNm;
        double v0 = velocity;
        velocity = Friction.step(velocity, drive, p.coulombNm, p.moiKgM2, h);
        double prev = angleRad;
        angleRad += velocity * h;
        onStop = false;
        if (angleRad <= p.minRad) {
          angleRad = p.minRad;
          if (velocity < 0) velocity = 0;
          onStop = true;
        } else if (angleRad >= p.maxRad) {
          angleRad = p.maxRad;
          if (velocity > 0) velocity = 0;
          onStop = true;
        }
        if (!Double.isNaN(obstacleRad)
            && ((prev >= obstacleRad && angleRad < obstacleRad)
                || (prev <= obstacleRad && angleRad > obstacleRad))) {
          angleRad = obstacleRad;
          velocity = 0;
          onStop = true;
        }
        accel = (velocity - v0) / h;
      }
      double rs = velocity * p.gearRatio;
      for (int i = 0; i < p.motorCount; i++) {
        statorAmps[i] = p.motor.current(volts[i], rs);
      }
    }
  }

  /** Block the arm at this angle (a jam). NaN removes it. */
  public void setObstacleRad(double rad) {
    obstacleRad = rad;
  }

  public void setDisturbanceNm(double nm) {
    disturbanceNm = nm;
  }

  /** Hold the arm still (e.g. resting where it booted until the robot is first enabled). */
  public void setPinned(boolean pinned) {
    this.pinned = pinned;
  }

  public void setState(double rad, double radPerSec) {
    angleRad = clamp(rad, p.minRad, p.maxRad);
    velocity = radPerSec;
  }

  public double angleRad() {
    return angleRad;
  }

  public double velocityRadPerSec() {
    return velocity;
  }

  public double accelRadPerSec2() {
    return accel;
  }

  public double statorAmps(int motor) {
    return statorAmps[motor];
  }

  public double volts(int motor) {
    return volts[motor];
  }

  public boolean onHardStop() {
    return onStop;
  }

  public double disturbanceNm() {
    return disturbanceNm;
  }

  public Params params() {
    return p;
  }

  static double clamp(double v, double lo, double hi) {
    return Math.max(lo, Math.min(hi, v));
  }
}
