package frccourse.world.physics;

/**
 * A spinning wheel or roller (intake roller, indexer, shooter flywheel): motors on a gearbox,
 * inertia, Coulomb + viscous friction, an optional jam (the wheel is blocked), and instant speed
 * losses (a ball passing through the shooter). Speeds in rad/s of the wheel (after the gearbox).
 */
public final class WheelPhysics {
  public static final double MAX_SUBSTEP_S = 0.0002;

  public record Params(
      Motor motor,
      int motorCount,
      double gearRatio,
      double moiKgM2,
      double coulombNm,
      double viscousNmPerRadPerSec) {}

  private final Params p;
  private double angleRad;
  private double vel;
  private double accel;
  private boolean jammed;
  private double loadNm;
  private final double[] amps;
  private final double[] volts;
  /** Speed factors queued from other threads, applied at the start of the next step. */
  private final java.util.concurrent.atomic.AtomicReference<Double> pendingFactor =
      new java.util.concurrent.atomic.AtomicReference<>(1.0);

  public WheelPhysics(Params params) {
    this.p = params;
    this.amps = new double[p.motorCount];
    this.volts = new double[p.motorCount];
  }

  public void step(double dt, double[] motorVolts) {
    if (dt <= 0) {
      return;
    }
    System.arraycopy(motorVolts, 0, volts, 0, p.motorCount);
    double queued = pendingFactor.getAndSet(1.0);
    if (queued != 1.0) {
      vel *= queued;
    }
    int n = Math.max(1, (int) Math.ceil(dt / MAX_SUBSTEP_S - 1e-9));
    double h = dt / n;
    for (int s = 0; s < n; s++) {
      double rotorSpeed = vel * p.gearRatio;
      double torque = 0;
      for (int i = 0; i < p.motorCount; i++) {
        torque += p.gearRatio * p.motor.torque(p.motor.current(volts[i], rotorSpeed));
      }
      double v0 = vel;
      if (jammed) {
        vel = 0;
      } else {
        double drive = torque - p.viscousNmPerRadPerSec * vel - loadNm;
        vel = Friction.step(vel, drive, p.coulombNm, p.moiKgM2, h);
      }
      angleRad += vel * h;
      accel = (vel - v0) / h;
      double rs = vel * p.gearRatio;
      for (int i = 0; i < p.motorCount; i++) {
        amps[i] = p.motor.current(volts[i], rs);
      }
    }
  }

  /** Multiply the kinetic energy by {@code (1 - fraction)} at once (a ball took it). */
  public void loseEnergy(double fraction) {
    vel *= Math.sqrt(Math.max(0, 1 - fraction));
  }

  /**
   * {@link #loseEnergy} from any thread (a scenario script in real time): applied by the physics
   * thread at the start of its next step, so it can't be lost to a step that is running now.
   */
  public void loseEnergyFromAnyThread(double fraction) {
    double k = Math.sqrt(Math.max(0, 1 - fraction));
    pendingFactor.accumulateAndGet(k, (a, b) -> a * b);
  }

  public void setJammed(boolean jammed) {
    this.jammed = jammed;
  }

  public boolean jammed() {
    return jammed;
  }

  /** A steady load torque against the motion (N·m at the wheel), e.g. a ball being squeezed. */
  public void setLoadNm(double nm) {
    loadNm = nm;
  }

  public double angleRad() {
    return angleRad;
  }

  public double velocityRadPerSec() {
    return vel;
  }

  public double accelRadPerSec2() {
    return accel;
  }

  public double statorAmps(int motor) {
    return amps[motor];
  }

  public double volts(int motor) {
    return volts[motor];
  }

  public Params params() {
    return p;
  }
}
