package frccourse.world.mech;

import org.wpilib.math.geometry.Pose3d;
import frccourse.world.RobotSpec;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import frccourse.world.io.MotorPort;
import frccourse.world.io.Ports;
import frccourse.world.physics.Friction;
import frccourse.world.physics.LinearPhysics;
import frccourse.world.physics.Motor;

/**
 * The elevator (robot-spec {@code elevator}): two Krakens on one gearbox and drum, the follower
 * mounted opposite to the leader. Each motor has its own TalonFX sim state, so if the robot's
 * follower isn't opposed, the two motors fight: the carriage barely moves and both draw current.
 * No absolute sensor: rotor positions read 0 at power-on.
 *
 * <p>Jam ({@link #setJammed}, chapter 1.4): the carriage sticks on its rails and the belt slips on
 * the drum, so the carriage stays where it is while the motors keep turning against the slipping
 * belt's drag. A homing routine that waits for the motors to stop never sees them stop.
 */
public final class ElevatorMechanism implements Mechanism {
  public static final boolean LEADER_MOUNTED_CLOCKWISE_POSITIVE = false;
  public static final boolean FOLLOWER_MOUNTED_CLOCKWISE_POSITIVE = true;

  private final RobotSpec.Elevator spec;
  private final LinearPhysics physics;
  private final MotorPort leader;
  private final MotorPort follower;
  private final double bootM;
  private final double[] volts = new double[2];
  private final ArmMechanism.DelayLine posDelay;
  private final double busVolts;
  private int cH, cV, cIl, cIf, cVl, cVf, cJam;

  /** Jam: the carriage is stuck and the motors spin against the slipping belt. */
  private volatile boolean jammed;
  private boolean wasJammed;
  /** Rotor speed (rad/s) and extra rotor turns while slipping. */
  private double slipRadPerSec;
  private double slipRotorRot;
  private final double[] slipAmps = new double[2];

  /** Rotors + gearbox spinning free of the carriage (kg·m², at the rotor). */
  static final double SLIP_INERTIA_KG_M2 = 2.0e-4;
  /** The slipping belt's drag on the rotors (N·m at the rotor, both motors together). */
  static final double SLIP_DRAG_NM = 0.02;

  private final Motor motorModel = Motor.krakenX60();

  public ElevatorMechanism(RobotSpec spec, Ports ports, double bootM, int delayTicks, double busVolts) {
    this.spec = spec.elevator();
    var e = this.spec;
    physics =
        new LinearPhysics(
            new LinearPhysics.Params(
                motorModel, 2, e.gearRatio(), e.drumRadiusM(), e.carriageMassKg(), e.frictionN(),
                e.hardStopMinM(), e.hardStopMaxM()),
            bootM);
    this.bootM = physics.positionM();
    leader = ports.motor(e.leaderId(), LEADER_MOUNTED_CLOCKWISE_POSITIVE);
    follower = ports.motor(e.followerId(), FOLLOWER_MOUNTED_CLOCKWISE_POSITIVE);
    posDelay = new ArmMechanism.DelayLine(delayTicks);
    this.busVolts = busVolts;
    writeSensors();
  }

  public void registerChannels(TruthLog t) {
    cH = t.channel("Elevator/HeightMeters");
    cV = t.channel("Elevator/VelocityMps");
    cIl = t.channel("Elevator/LeaderCurrentAmps");
    cIf = t.channel("Elevator/FollowerCurrentAmps");
    cVl = t.channel("Elevator/LeaderVolts");
    cVf = t.channel("Elevator/FollowerVolts");
    cJam = t.channel("Elevator/Jammed");
  }

  @Override
  public void tick(double dt) {
    motorModel.setFoc(leader.foc()); // the follower runs the leader's request
    volts[0] = leader.terminalVolts();
    volts[1] = follower.terminalVolts();
    boolean jam = jammed;
    if (jam != wasJammed) { // on the world thread: stop the carriage / the spinning rotors
      if (jam) physics.setState(physics.positionM(), 0);
      else slipRadPerSec = 0;
      wasJammed = jam;
    }
    if (jam) {
      slip(dt);
      leader.reportCurrent(slipAmps[0], Motor.supplyCurrent(slipAmps[0], volts[0], busVolts));
      follower.reportCurrent(slipAmps[1], Motor.supplyCurrent(slipAmps[1], volts[1], busVolts));
    } else {
      physics.step(dt, volts);
      leader.reportCurrent(physics.statorAmps(0), Motor.supplyCurrent(physics.statorAmps(0), volts[0], busVolts));
      follower.reportCurrent(physics.statorAmps(1), Motor.supplyCurrent(physics.statorAmps(1), volts[1], busVolts));
    }
    writeSensors();
  }

  /** Jammed: the carriage holds still; the rotors spin against the belt's drag. */
  private void slip(double dt) {
    var m = physics.params().motor();
    int n = Math.max(1, (int) Math.ceil(dt / LinearPhysics.MAX_SUBSTEP_S - 1e-9));
    double h = dt / n;
    for (int s = 0; s < n; s++) {
      double torque = 0;
      for (int i = 0; i < 2; i++) {
        slipAmps[i] = m.current(volts[i], slipRadPerSec);
        torque += m.torque(slipAmps[i]);
      }
      slipRadPerSec = Friction.step(slipRadPerSec, torque, SLIP_DRAG_NM, SLIP_INERTIA_KG_M2, h);
      slipRotorRot += slipRadPerSec / (2 * Math.PI) * h;
    }
  }

  /**
   * Chapter 1.4's jam: while true, the carriage stays where it is and the motors spin freely
   * against the slipping belt (their encoders keep counting). Clearing it re-couples them where
   * they are.
   */
  public void setJammed(boolean jam) {
    jammed = jam;
  }

  public boolean jammed() {
    return jammed;
  }

  private void writeSensors() {
    double perM = e().gearRatio() / (2 * Math.PI * e().drumRadiusM());
    double rotor = posDelay.push((physics.positionM() - bootM) * perM + slipRotorRot);
    double rps = jammed ? slipRadPerSec / (2 * Math.PI) : physics.velocityMps() * perM;
    double rpss = jammed ? 0 : physics.accelMps2() * perM;
    leader.writeRotor(rotor, rps, rpss);
    follower.writeRotor(rotor, rps, rpss);
  }

  private RobotSpec.Elevator e() {
    return spec;
  }

  @Override
  public void record(TruthLog t) {
    t.set(cH, physics.positionM());
    t.set(cV, physics.velocityMps());
    t.set(cIl, jammed ? slipAmps[0] : physics.statorAmps(0));
    t.set(cIf, jammed ? slipAmps[1] : physics.statorAmps(1));
    t.set(cVl, Double.isNaN(volts[0]) ? 0 : volts[0]);
    t.set(cVf, Double.isNaN(volts[1]) ? 0 : volts[1]);
    t.set(cJam, jammed ? 1 : 0);
  }

  @Override
  public void publish(TruthSink s) {
    s.put("World/Elevator/HeightMeters", physics.positionM());
  }

  public Pose3d componentPose() {
    return new Pose3d(-0.10, 0.0, physics.positionM(), new org.wpilib.math.geometry.Rotation3d());
  }

  public double heightM() {
    return physics.positionM();
  }

  public LinearPhysics physics() {
    return physics;
  }

  public MotorPort leader() {
    return leader;
  }

  public MotorPort follower() {
    return follower;
  }
}
