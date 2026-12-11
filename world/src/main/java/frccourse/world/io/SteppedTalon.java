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
 * <p>Modelled: voltage / duty-cycle out; position (with its feedforward velocity), velocity (with
 * its feedforward acceleration) and Motion Magic (trapezoid) closed loops with three slots of kP,
 * kI, kD, kS, kV, kA, kG (arm-cosine or elevator-static gravity, kS by the velocity reference's or
 * the error's sign as StaticFeedforwardSign says); sensor-to-mechanism ratio; inversion;
 * brake/coast neutral, CoastOut, StaticBrake; stator and supply current limits (with the supply
 * lower limit) computed on the firmware's own motor model; soft limits; followers (aligned or
 * opposed); the request and follower latencies and the real-time world's neutral detection (the
 * timing constants below). Not modelled: jerk-limited and Expo Motion Magic, FOC, the current
 * limiter's own dynamics (it acts at once; Phoenix's ramps over ~0.1 s under a hard acceleration),
 * remote / fused CANcoder feedback, continuous wrap, Phoenix status-frame timing on reads.
 *
 * <p>Calibrated against a real Phoenix 6 sim TalonFX with the grader's Talon bench
 * ({@code frccourse.grader.run.TalonBench}), black-box: the same requests in, the mechanism out.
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
    FOLLOWER,
    /** CoastOut: open windings whatever the neutral mode. */
    COAST,
    /** StaticBrake: shorted windings whatever the neutral mode. */
    STATIC_BRAKE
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
    /**
     * Phoenix's {@code StaticFeedforwardSign}: false (its default, UseVelocitySign) = kS in the
     * direction of the velocity reference (so none for a position request without one); true
     * (UseClosedLoopSign) = in the direction of the closed-loop error.
     */
    public boolean kSUseClosedLoopSign;
  }

  /** The configuration the robot applies (mirrors the parts of TalonFXConfiguration modelled). */
  public static final class Config {
    public double sensorToMechanismRatio = 1.0;
    public boolean invertedClockwisePositive = false;
    public boolean brake = false;
    /** 0 or negative = no stator current limit. */
    public double statorCurrentLimitAmps = 0;
    /**
     * 0 or negative = no supply current limit. A TalonFXConfiguration (TalonConfigs) carries
     * Phoenix's defaults: 70 A, lowered to 40 A once it has limited for 1 s.
     */
    public double supplyCurrentLimitAmps = 0;
    public double supplyCurrentLowerLimitAmps = 0;
    public double supplyCurrentLowerTimeS = 0;
    public boolean softForwardEnabled, softReverseEnabled;
    public double softForwardRot, softReverseRot;
    public double motionMagicCruiseRps, motionMagicAccelRpss;
    /** Phoenix's ClosedLoopGeneral.ContinuousWrap: a position error takes the short way round one rotation. */
    public boolean continuousWrap;
    /** Arm-cosine zero: mechanism rotation where the arm is horizontal. */
    public double armCosineOffsetRot = 0;
    public final Slot[] slots = {new Slot(), new Slot(), new Slot()};
  }

  public static final double PERIOD_S = 0.001;
  /** The bus voltage the model assumes (duty cycle, supply current). */
  public static final double BUS_VOLTS = 12.0;
  /** The motor as the Talon's firmware models it (its current limits), FOC off. */
  static final Motor FIRMWARE_MOTOR = Motor.krakenX60Trapezoidal();

  /*
   * Timing, from the Talon bench (grader run/TalonBench: the same requests to a Phoenix sim device
   * and to this model, on the same mechanism). A request reaches the Phoenix device's control loop
   * 7-10 ms after setControl (its control frame); a follower moves about 10 ms after its leader. In
   * the real-time world a coast-neutral request also shorts the windings until the world's
   * 50 ms device poll sees the neutral control mode, and a follower whose leader went neutral
   * stays shorted (its own control mode is still Follower). These defaults copy that, so stepped
   * results follow real-time grading; 0 turns each off.
   */
  /** Ticks (ms) between a request and the control loop using it. */
  public static volatile int requestLatencyTicks = 8;
  /** Ticks (ms) a follower's output trails its leader's. */
  public static volatile int followerDelayTicks = 10;
  /** Ticks (ms) a coast-neutral request still shorts the windings (the real-time world's poll). */
  public static volatile int neutralDetectTicks = 35;
  /** The real-time world: a follower of a neutral leader is shorted, not neutral. */
  public static volatile boolean shortFollowerOfNeutralLeader = true;

  private static final int HISTORY = 64;

  /** A control request as the robot made it. */
  private record Req(Mode mode, double target, int slot, double ff, double refDeriv, int leaderId, boolean oppose) {}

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
  /** PositionVoltage's Velocity (feedforward velocity) / VelocityVoltage's Acceleration. */
  private double refDeriv;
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
  /** Supply limiting: how long it has limited at the regular limit; lowered to the lower limit. */
  private double supplyLimitingS;
  private boolean supplyLowered;
  /** A request on its way to the control loop, and the ticks left until it gets there. */
  private Req pending;
  private int pendingTicks;
  /** Ticks left in which a fresh coast-neutral still shorts the windings (see neutralDetectTicks). */
  private int neutralDetectLeft;
  /** This Talon's output per tick (user volts; NaN = neutral), newest at {@code histIdx}. */
  private final double[] history = new double[HISTORY];
  private int histIdx;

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
    setPosition(mechRot, slot, ffVolts, 0);
  }

  /** PositionVoltage with its Velocity (feedforward velocity, mechanism rot/s). */
  public synchronized void setPosition(double mechRot, int slot, double ffVolts, double velocityRps) {
    submit(new Req(Mode.POSITION, mechRot, clampSlot(slot), ffVolts, velocityRps, 0, false));
  }

  public synchronized void setVelocity(double mechRps, int slot, double ffVolts) {
    setVelocity(mechRps, slot, ffVolts, 0);
  }

  /** VelocityVoltage with its Acceleration (feedforward acceleration, mechanism rot/s²). */
  public synchronized void setVelocity(double mechRps, int slot, double ffVolts, double accelRpss) {
    submit(new Req(Mode.VELOCITY, mechRps, clampSlot(slot), ffVolts, accelRpss, 0, false));
  }

  /** CoastOut: open output whatever the configured neutral mode. */
  public synchronized void setCoast() {
    request(Mode.COAST, 0, 0, 0);
  }

  /** StaticBrake: shorted output whatever the configured neutral mode. */
  public synchronized void setStaticBrake() {
    request(Mode.STATIC_BRAKE, 0, 0, 0);
  }

  public synchronized void setMotionMagic(double mechRot, int slot, double ffVolts) {
    request(Mode.MOTION_MAGIC, mechRot, slot, ffVolts);
  }

  public synchronized void setNeutral() {
    request(Mode.NEUTRAL, 0, 0, 0);
  }

  public synchronized void follow(int leaderCanId, boolean opposeLeaderDirection) {
    submit(new Req(Mode.FOLLOWER, 0, 0, 0, 0, leaderCanId, opposeLeaderDirection));
  }

  private void request(Mode m, double target, int slot, double ff) {
    submit(new Req(m, target, clampSlot(slot), ff, 0, 0, false));
  }

  private static int clampSlot(int slot) {
    return Math.max(0, Math.min(2, slot));
  }

  /** The newest request wins; it reaches the control loop {@link #requestLatencyTicks} after the first unsent one. */
  private void submit(Req r) {
    if (requestLatencyTicks <= 0) {
      commit(r);
      return;
    }
    if (pending == null) pendingTicks = requestLatencyTicks;
    pending = r;
  }

  private void commit(Req r) {
    if (r.mode() != mode || r.slot() != slot) {
      integral = 0;
      lastError = Double.NaN;
    }
    if (r.mode() == Mode.MOTION_MAGIC && mode != Mode.MOTION_MAGIC) {
      profPos = Double.NaN; // start a fresh profile from where the mechanism is
    }
    boolean wasDriving = mode != Mode.NEUTRAL && mode != Mode.COAST && mode != Mode.STATIC_BRAKE;
    if (wasDriving && (r.mode() == Mode.NEUTRAL || r.mode() == Mode.COAST)) neutralDetectLeft = neutralDetectTicks;
    if (r.mode() != Mode.NEUTRAL && r.mode() != Mode.COAST) neutralDetectLeft = 0;
    mode = r.mode();
    target = r.target();
    slot = r.slot();
    ffVolts = r.ff();
    refDeriv = r.refDeriv();
    if (r.mode() == Mode.FOLLOWER) {
      leaderId = r.leaderId();
      opposeLeader = r.oppose();
    }
  }

  /** Once per tick, before the control loop: a pending request arrives. */
  private void deliver() {
    if (pending != null && --pendingTicks <= 0) {
      commit(pending);
      pending = null;
    }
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
    deliver();
    if (disconnected) {
      outUserVolts = 0;
      record(Double.NaN);
      return Double.NaN;
    }
    double u = control();
    outUserVolts = Double.isNaN(u) ? 0 : u;
    neutralOut = Double.isNaN(u);
    record(u);
    if (Double.isNaN(u)) {
      return Double.NaN;
    }
    return userSign() * u;
  }

  private void record(double u) {
    histIdx = (histIdx + 1) % HISTORY;
    history[histIdx] = u;
  }

  /** This Talon's output {@code ticks} ticks ago (user volts, NaN = neutral). */
  private synchronized double outputAgo(int ticks) {
    int k = Math.max(0, Math.min(HISTORY - 1, ticks));
    return history[(histIdx - k + HISTORY) % HISTORY];
  }

  /** User-frame output volts, or NaN for coast-neutral (0 = brake-neutral). */
  private double control() {
    if (!enabled.getAsBoolean()) {
      resetProfile();
      neutralDetectLeft = 0;
      return cfg.brake ? 0.0 : Double.NaN; // disabled: the configured neutral mode, whatever the request
    }
    if (mode == Mode.NEUTRAL || mode == Mode.COAST || mode == Mode.STATIC_BRAKE) {
      resetProfile();
      if (mode == Mode.STATIC_BRAKE) return 0.0;
      if (neutralDetectLeft > 0) {
        neutralDetectLeft--;
        return 0.0; // the real-time world hasn't seen the neutral request yet: shorted
      }
      if (mode == Mode.COAST) return Double.NaN;
      return cfg.brake ? 0.0 : Double.NaN;
    }
    double pos = positionRot();
    double vel = velocityRps();
    double out;
    Slot s = cfg.slots[slot];
    switch (mode) {
      case VOLTAGE -> out = target;
      case DUTY_CYCLE -> out = target * BUS_VOLTS;
      case POSITION -> {
        double err = target - pos;
        if (cfg.continuousWrap) err -= Math.floor(err + 0.5);
        out = pid(s, err, refDeriv - vel) + s.kV * refDeriv + staticFf(s, err, refDeriv) + gravity(s, pos) + ffVolts;
      }
      case VELOCITY -> {
        double err = target - vel;
        out = pid(s, err, 0) + s.kV * target + s.kA * refDeriv + staticFf(s, err, target) + gravity(s, pos) + ffVolts;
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
                + staticFf(s, err, profVel)
                + gravity(s, pos)
                + ffVolts;
      }
      case FOLLOWER -> {
        SteppedTalon leader = peers.apply(leaderId);
        if (leader == null) {
          return cfg.brake ? 0.0 : Double.NaN;
        }
        double lv = leader.outputAgo(Math.max(1, followerDelayTicks));
        if (Double.isNaN(lv)) {
          // a neutral leader: the real-time world shorts the follower (see shortFollowerOfNeutralLeader)
          return shortFollowerOfNeutralLeader || cfg.brake ? 0.0 : Double.NaN;
        }
        out = opposeLeader ? -lv : lv;
      }
      default -> out = 0;
    }
    out = Math.max(-12.0, Math.min(12.0, out));
    // soft limits (mechanism frame of this controller)
    if (cfg.softForwardEnabled && pos >= cfg.softForwardRot && out > 0) out = 0;
    if (cfg.softReverseEnabled && pos <= cfg.softReverseRot && out < 0) out = 0;
    return currentLimits(out);
  }

  /**
   * Stator then supply current limits: cap the voltage so the current the Talon's firmware
   * computes, with its own motor model ({@link #FIRMWARE_MOTOR}) at the current rotor speed, stays
   * within them. Supply current = stator current x |V| / bus; after limiting at the regular
   * supply limit for {@code supplyCurrentLowerTimeS}, the lower limit applies until the demand
   * drops under it.
   */
  private double currentLimits(double out) {
    double w = userSign() * rotorRps * 2 * Math.PI; // user-frame rotor rad/s
    double backEmf = w / FIRMWARE_MOTOR.kvRadPerSecPerVolt;
    double r = FIRMWARE_MOTOR.resistanceOhms;
    if (cfg.statorCurrentLimitAmps > 0) {
      double i = (out - backEmf) / r;
      double lim = cfg.statorCurrentLimitAmps;
      if (Math.abs(i) > lim) {
        out = backEmf + Math.signum(i) * lim * r;
      }
    }
    if (cfg.supplyCurrentLimitAmps > 0) {
      double lower = cfg.supplyCurrentLowerLimitAmps > 0 && cfg.supplyCurrentLowerTimeS > 0
          ? Math.min(cfg.supplyCurrentLowerLimitAmps, cfg.supplyCurrentLimitAmps) : cfg.supplyCurrentLimitAmps;
      double demand = (out - backEmf) / r * out / BUS_VOLTS; // > 0 while motoring
      if (supplyLowered && demand < lower) supplyLowered = false;
      double lim = supplyLowered ? lower : cfg.supplyCurrentLimitAmps;
      if (demand > lim) {
        double s = Math.signum(out);
        double b = s * backEmf;
        out = s * (b + Math.sqrt(b * b + 4 * lim * BUS_VOLTS * r)) / 2;
        supplyLimitingS += PERIOD_S;
        if (!supplyLowered && supplyLimitingS >= cfg.supplyCurrentLowerTimeS && lower < cfg.supplyCurrentLimitAmps) {
          supplyLowered = true;
        }
      } else if (!supplyLowered) {
        supplyLimitingS = 0;
      }
    }
    return out;
  }

  private double pid(Slot s, double err, double dTerm) {
    double d;
    if (mode == Mode.POSITION) {
      d = s.kD * dTerm; // derivative of the error = velocity reference - velocity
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

  /** kS in the direction Phoenix's StaticFeedforwardSign says: the velocity reference's, or the error's. */
  private static double staticFf(Slot s, double err, double velRef) {
    if (s.kSUseClosedLoopSign) return Math.abs(err) > 1e-6 ? s.kS * Math.signum(err) : 0;
    return s.kS * Math.signum(velRef);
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
