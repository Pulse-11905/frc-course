package frccourse.world.io;

import frccourse.world.physics.Motor;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;

/**
 * A deterministic model of a TalonFX's onboard control, for <b>stepped</b> checks (plan 08 §2):
 * the robot's mechanism code talks to it through a fake {@code MotorIO} (see the grader's
 * {@code MotorIOBridge}), the world runs it at 1 kHz between robot loops, and the same code always
 * gets bit-identical results.
 *
 * <p>Modelled: voltage / duty-cycle out; position, velocity and Motion Magic (trapezoid) closed
 * loops with three slots of kP, kI, kD, kS, kV, kA, kG (arm-cosine or elevator-static gravity);
 * sensor-to-mechanism ratio; inversion; brake/coast neutral; stator current limit; soft limits;
 * followers (aligned or opposed). Not modelled: jerk-limited Motion Magic, FOC, supply limits,
 * Phoenix status-frame timing.
 *
 * <p>Thread use: the robot thread calls the request/config/read methods, the world thread calls the
 * {@link MotorPort} methods; every method is synchronized.
 *
 * <p>Units: "mechanism rotations" = rotor rotations / sensorToMechanismRatio, plus the offset
 * {@link #setSensorPosition} set, in the user's frame (after inversion).
 */
public final class SteppedTalon implements MotorPort {
  public enum Mode {
    NEUTRAL,
    VOLTAGE,
    DUTY_CYCLE,
    POSITION,
    VELOCITY,
    MOTION_MAGIC,
    FOLLOWER
  }

  public enum Gravity {
    NONE,
    ELEVATOR_STATIC,
    ARM_COSINE
  }

  /** One closed-loop slot (Phoenix units: volts per mechanism rotation, etc.). */
  public static final class Slot {
    public double kP, kI, kD, kS, kV, kA, kG;
    public Gravity gravity = Gravity.NONE;
  }

  /** The configuration the robot applies (mirrors the parts of TalonFXConfiguration modelled). */
  public static final class Config {
    public double sensorToMechanismRatio = 1.0;
    public boolean invertedClockwisePositive = false;
    public boolean brake = false;
    /** 0 or negative = no stator current limit. */
    public double statorCurrentLimitAmps = 0;
    public boolean softForwardEnabled, softReverseEnabled;
    public double softForwardRot, softReverseRot;
    public double motionMagicCruiseRps, motionMagicAccelRpss;
    /** Arm-cosine zero: mechanism rotation where the arm is horizontal. */
    public double armCosineOffsetRot = 0;
    public final Slot[] slots = {new Slot(), new Slot(), new Slot()};
  }

  public static final double PERIOD_S = 0.001;

  private final int canId;
  private final int mountSign;
  private final Motor motor;
  private final BooleanSupplier enabled;
  private IntFunction<SteppedTalon> peers = id -> null;
  private Config cfg = new Config();

  // request
  private Mode mode = Mode.NEUTRAL;
  private double target;
  private double ffVolts;
  private int slot;
  private int leaderId;
  private boolean opposeLeader;

  // closed-loop state
  private double integral;
  private double lastError = Double.NaN;
  private double profPos = Double.NaN;
  private double profVel;
  private double profAcc;

  // feedback (chassis-frame rotor, from the world)
  private double rotorRot, rotorRps;
  private double offsetRot; // user mechanism rotations at rotor 0
  private double outUserVolts;
  private double statorAmps, supplyAmps;
  private boolean disconnected;
  private boolean neutralOut = true;

  /**
   * Every request through {@code MotorIO} is a core one (FOC off, as {@code MotorIOTalonFX} sends
   * it), and Phoenix 6 26.70 models those with the non-FOC motor: so does the stepped world.
   */
  @Override
  public boolean foc() {
    return false;
  }

  public SteppedTalon(int canId, boolean mountedClockwisePositive, Motor motor, BooleanSupplier enabled) {
    this.canId = canId;
    this.mountSign = mountedClockwisePositive ? -1 : 1;
    this.motor = motor;
    this.enabled = enabled;
  }

  /** Lets followers find their leader by CAN ID (set by the world). */
  public synchronized void setPeers(IntFunction<SteppedTalon> peers) {
    this.peers = peers;
  }

  // ---------------------------------------------------------------- robot side: config

  public synchronized void applyConfig(Config c) {
    cfg = c;
  }

  public synchronized Config config() {
    return cfg;
  }

  /** Set the reported mechanism position (like {@code TalonFX.setPosition}). */
  public synchronized void setSensorPosition(double mechRot) {
    offsetRot = mechRot - userRotor() / cfg.sensorToMechanismRatio;
  }

  // ---------------------------------------------------------------- robot side: requests

  public synchronized void setVoltage(double volts) {
    request(Mode.VOLTAGE, volts, 0, 0);
  }

  public synchronized void setDutyCycle(double duty) {
    request(Mode.DUTY_CYCLE, duty, 0, 0);
  }

  public synchronized void setPosition(double mechRot, int slot, double ffVolts) {
    request(Mode.POSITION, mechRot, slot, ffVolts);
  }

  public synchronized void setVelocity(double mechRps, int slot, double ffVolts) {
    request(Mode.VELOCITY, mechRps, slot, ffVolts);
  }

  public synchronized void setMotionMagic(double mechRot, int slot, double ffVolts) {
    if (mode != Mode.MOTION_MAGIC) {
      profPos = Double.NaN; // start a fresh profile from where the mechanism is
    }
    request(Mode.MOTION_MAGIC, mechRot, slot, ffVolts);
  }

  public synchronized void setNeutral() {
    request(Mode.NEUTRAL, 0, 0, 0);
  }

  public synchronized void follow(int leaderCanId, boolean opposeLeaderDirection) {
    request(Mode.FOLLOWER, 0, 0, 0);
    leaderId = leaderCanId;
    opposeLeader = opposeLeaderDirection;
  }

  private void request(Mode m, double target, int slot, double ff) {
    if (m != mode || slot != this.slot) {
      integral = 0;
      lastError = Double.NaN;
    }
    mode = m;
    this.target = target;
    this.slot = Math.max(0, Math.min(2, slot));
    this.ffVolts = ff;
  }

  // ---------------------------------------------------------------- robot side: reads

  public synchronized double positionRot() {
    return userRotor() / cfg.sensorToMechanismRatio + offsetRot;
  }

  public synchronized double velocityRps() {
    return userSign() * rotorRps / cfg.sensorToMechanismRatio;
  }

  public synchronized double rotorPositionRot() {
    return userRotor();
  }

  public synchronized double appliedVolts() {
    return outUserVolts;
  }

  public synchronized double statorCurrentAmps() {
    return userSign() * Math.signum(outUserVolts) * Math.abs(statorAmps);
  }

  public synchronized double supplyCurrentAmps() {
    return supplyAmps;
  }

  public synchronized boolean connected() {
    return !disconnected;
  }

  public synchronized Mode mode() {
    return mode;
  }

  public synchronized double target() {
    return target;
  }

  /** Motion Magic's current profile point (NaN when not profiling). */
  public synchronized double profilePositionRot() {
    return profPos;
  }

  // ---------------------------------------------------------------- world side

  @Override
  public int canId() {
    return canId;
  }

  /** User frame sign relative to the chassis (mechanism) frame. */
  private int userSign() {
    return (cfg.invertedClockwisePositive ? -1 : 1) * mountSign;
  }

  private double userRotor() {
    return userSign() * rotorRot;
  }

  /** Runs the onboard control for one {@link #PERIOD_S} and returns the chassis-frame voltage. */
  @Override
  public synchronized double terminalVolts() {
    if (disconnected) {
      outUserVolts = 0;
      return Double.NaN;
    }
    double u = control();
    outUserVolts = Double.isNaN(u) ? 0 : u;
    neutralOut = Double.isNaN(u);
    if (Double.isNaN(u)) {
      return Double.NaN;
    }
    return userSign() * u;
  }

  /** User-frame output volts, or NaN for coast-neutral (0 = brake-neutral). */
  private double control() {
    if (!enabled.getAsBoolean() || mode == Mode.NEUTRAL) {
      resetProfile();
      return cfg.brake ? 0.0 : Double.NaN;
    }
    double pos = positionRot();
    double vel = velocityRps();
    double out;
    Slot s = cfg.slots[slot];
    switch (mode) {
      case VOLTAGE -> out = target;
      case DUTY_CYCLE -> out = target * 12.0;
      case POSITION -> {
        double err = target - pos;
        out = pid(s, err, -vel) + staticFf(s, err) + gravity(s, pos) + ffVolts;
      }
      case VELOCITY -> {
        double err = target - vel;
        out = pid(s, err, 0) + s.kV * target + s.kS * Math.signum(target) + gravity(s, pos) + ffVolts;
      }
      case MOTION_MAGIC -> {
        advanceProfile(pos, vel);
        double err = profPos - pos;
        out =
            s.kP * err
                + integrate(s, err)
                + s.kD * (profVel - vel)
                + s.kV * profVel
                + s.kA * profAcc
                + s.kS * Math.signum(Math.abs(profVel) > 1e-9 ? profVel : err)
                + gravity(s, pos)
                + ffVolts;
      }
      case FOLLOWER -> {
        SteppedTalon leader = peers.apply(leaderId);
        if (leader == null) {
          return cfg.brake ? 0.0 : Double.NaN;
        }
        double lv = leader.lastUserVolts();
        out = opposeLeader ? -lv : lv;
      }
      default -> out = 0;
    }
    out = Math.max(-12.0, Math.min(12.0, out));
    // soft limits (mechanism frame of this controller)
    if (cfg.softForwardEnabled && pos >= cfg.softForwardRot && out > 0) out = 0;
    if (cfg.softReverseEnabled && pos <= cfg.softReverseRot && out < 0) out = 0;
    // stator current limit: cap the voltage so |I| <= limit at the current rotor speed
    if (cfg.statorCurrentLimitAmps > 0) {
      double w = userSign() * rotorRps * 2 * Math.PI; // user-frame rotor rad/s
      double backEmf = w / motor.kv();
      double i = (out - backEmf) / motor.resistance();
      double lim = cfg.statorCurrentLimitAmps;
      if (Math.abs(i) > lim) {
        out = backEmf + Math.signum(i) * lim * motor.resistance();
      }
    }
    return out;
  }

  private synchronized double lastUserVolts() {
    return neutralOut ? 0 : outUserVolts;
  }

  private double pid(Slot s, double err, double dTerm) {
    double d;
    if (mode == Mode.POSITION) {
      d = s.kD * dTerm; // derivative of the error = -velocity for a fixed target
    } else {
      d = Double.isNaN(lastError) ? 0 : s.kD * (err - lastError) / PERIOD_S;
    }
    lastError = err;
    return s.kP * err + integrate(s, err) + d;
  }

  private double integrate(Slot s, double err) {
    if (s.kI == 0) return 0;
    integral += err * PERIOD_S;
    return s.kI * integral;
  }

  private static double staticFf(Slot s, double err) {
    return Math.abs(err) > 1e-6 ? s.kS * Math.signum(err) : 0;
  }

  private double gravity(Slot s, double pos) {
    return switch (s.gravity) {
      case NONE -> 0;
      case ELEVATOR_STATIC -> s.kG;
      case ARM_COSINE -> s.kG * Math.cos(2 * Math.PI * (pos - cfg.armCosineOffsetRot));
    };
  }

  private void resetProfile() {
    profPos = Double.NaN;
    profVel = 0;
    profAcc = 0;
    integral = 0;
    lastError = Double.NaN;
  }

  /** One 1 ms step of a trapezoid profile from the current profile point toward the target. */
  private void advanceProfile(double pos, double vel) {
    if (Double.isNaN(profPos)) {
      profPos = pos;
      profVel = vel;
    }
    double vmax = Math.max(1e-9, cfg.motionMagicCruiseRps);
    double amax = Math.max(1e-9, cfg.motionMagicAccelRpss);
    double dt = PERIOD_S;
    double dist = target - profPos;
    double dir = Math.signum(dist);
    double stopDist = profVel * profVel / (2 * amax);
    double a;
    if (Math.abs(dist) < 1e-9 && Math.abs(profVel) < amax * dt) {
      profPos = target;
      profVel = 0;
      profAcc = 0;
      return;
    }
    if (Math.signum(profVel) == dir && stopDist >= Math.abs(dist)) {
      a = -dir * amax; // brake to arrive
    } else if (Math.abs(profVel) < vmax || Math.signum(profVel) != dir) {
      a = dir * amax;
    } else {
      a = 0;
    }
    double nv = profVel + a * dt;
    if (Math.abs(nv) > vmax) nv = Math.signum(nv) * vmax;
    double np = profPos + (profVel + nv) / 2 * dt;
    // don't overshoot the target while braking
    if ((target - np) * dir < 0 && Math.abs(nv) < amax * dt * 2) {
      np = target;
      nv = 0;
    }
    profAcc = (nv - profVel) / dt;
    profVel = nv;
    profPos = np;
  }

  @Override
  public synchronized void writeRotor(double rotorRot, double rotorRps, double rotorRpss) {
    if (disconnected) return;
    this.rotorRot = rotorRot;
    this.rotorRps = rotorRps;
  }

  @Override
  public synchronized void reportCurrent(double stator, double supply) {
    statorAmps = stator;
    supplyAmps = supply;
  }

  @Override
  public synchronized void setDisconnected(boolean d) {
    disconnected = d;
  }

  @Override
  public synchronized boolean disconnected() {
    return disconnected;
  }
}
