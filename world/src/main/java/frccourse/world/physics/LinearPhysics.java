package frccourse.world.physics;

/**
 * A vertical carriage on a drum (an elevator): any number of motors on one gearbox, gravity,
 * Coulomb friction, rigid hard stops at both ends, and an optional movable "contact" stop below
 * which the carriage can't go (the arm/elevator collision). Positions in meters, positive = up.
 *
 * <p>Each motor has its own terminal voltage, already in the mechanism frame (positive = up). Two
 * motors driven the opposite way fight: the carriage barely moves and both draw current.
 */
public final class LinearPhysics {
  public static final double MAX_SUBSTEP_S = 0.0002;

  public record Params(
      Motor motor,
      int motorCount,
      double gearRatio,
      double drumRadiusM,
      double massKg,
      double frictionN,
      double minM,
      double maxM) {}

  private final Params p;
  private double pos;
  private double vel;
  private double accel;
  private double contactMinM = Double.NaN;
  private boolean pinned;
  private boolean onStop;
  private boolean onContact;
  private final double[] amps;
  private final double[] volts;

  public LinearPhysics(Params params, double bootM) {
    this.p = params;
    this.pos = ArmPhysics.clamp(bootM, p.minM, p.maxM);
    this.amps = new double[p.motorCount];
    this.volts = new double[p.motorCount];
  }

  public void step(double dt, double[] motorVolts) {
    if (dt <= 0) {
      return;
    }
    System.arraycopy(motorVolts, 0, volts, 0, p.motorCount);
    int n = Math.max(1, (int) Math.ceil(dt / MAX_SUBSTEP_S - 1e-9));
    double h = dt / n;
    for (int s = 0; s < n; s++) {
      double rotorSpeed = vel / p.drumRadiusM * p.gearRatio;
      double force = 0;
      for (int i = 0; i < p.motorCount; i++) {
        force += p.gearRatio * p.motor.torque(p.motor.current(volts[i], rotorSpeed)) / p.drumRadiusM;
      }
      if (pinned) {
        vel = 0;
        accel = 0;
      } else {
        double drive = force - p.massKg * ArmPhysics.G;
        double v0 = vel;
        vel = Friction.step(vel, drive, p.frictionN, p.massKg, h);
        double prev = pos;
        pos += vel * h;
        onStop = false;
        onContact = false;
        if (pos <= p.minM) {
          pos = p.minM;
          if (vel < 0) vel = 0;
          onStop = true;
        } else if (pos >= p.maxM) {
          pos = p.maxM;
          if (vel > 0) vel = 0;
          onStop = true;
        }
        if (!Double.isNaN(contactMinM) && prev >= contactMinM && pos < contactMinM) {
          pos = contactMinM;
          vel = 0;
          onContact = true;
        }
        accel = (vel - v0) / h;
      }
      double rs = vel / p.drumRadiusM * p.gearRatio;
      for (int i = 0; i < p.motorCount; i++) {
        amps[i] = p.motor.current(volts[i], rs);
      }
    }
  }

  /** The carriage can't move below this height while set (NaN = no contact stop). */
  public void setContactMinM(double m) {
    contactMinM = m;
  }

  public void setPinned(boolean pinned) {
    this.pinned = pinned;
  }

  public void setState(double m, double mps) {
    pos = ArmPhysics.clamp(m, p.minM, p.maxM);
    vel = mps;
  }

  public double positionM() {
    return pos;
  }

  public double velocityMps() {
    return vel;
  }

  public double accelMps2() {
    return accel;
  }

  /** Drum rotations for the carriage position (rotor = drum × gear ratio). */
  public double drumRot() {
    return pos / (2 * Math.PI * p.drumRadiusM);
  }

  public double drumRps() {
    return vel / (2 * Math.PI * p.drumRadiusM);
  }

  public double statorAmps(int motor) {
    return amps[motor];
  }

  public double volts(int motor) {
    return volts[motor];
  }

  public boolean onHardStop() {
    return onStop;
  }

  /** True on a sub-step where the contact stop blocked the carriage. */
  public boolean onContact() {
    return onContact;
  }

  public Params params() {
    return p;
  }
}
