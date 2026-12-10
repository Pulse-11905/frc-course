package frccourse.world.mech;

import edu.wpi.first.math.geometry.Pose3d;
import frccourse.world.RobotSpec;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import frccourse.world.io.MotorPort;
import frccourse.world.io.Ports;
import frccourse.world.physics.LinearPhysics;
import frccourse.world.physics.Motor;

/**
 * The elevator (robot-spec {@code elevator}): two Krakens on one gearbox and drum, the follower
 * mounted opposite to the leader. Each motor has its own TalonFX sim state, so if the robot's
 * follower isn't opposed, the two motors fight: the carriage barely moves and both draw current.
 * No absolute sensor: rotor positions read 0 at power-on.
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
  private int cH, cV, cIl, cIf, cVl, cVf;

  public ElevatorMechanism(RobotSpec spec, Ports ports, double bootM, int delayTicks, double busVolts) {
    this.spec = spec.elevator();
    var e = this.spec;
    physics =
        new LinearPhysics(
            new LinearPhysics.Params(
                Motor.krakenX60(), 2, e.gearRatio(), e.drumRadiusM(), e.carriageMassKg(), e.frictionN(),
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
  }

  @Override
  public void tick(double dt) {
    volts[0] = leader.terminalVolts();
    volts[1] = follower.terminalVolts();
    physics.step(dt, volts);
    leader.reportCurrent(physics.statorAmps(0), Motor.supplyCurrent(physics.statorAmps(0), volts[0], busVolts));
    follower.reportCurrent(physics.statorAmps(1), Motor.supplyCurrent(physics.statorAmps(1), volts[1], busVolts));
    writeSensors();
  }

  private void writeSensors() {
    double perM = e().gearRatio() / (2 * Math.PI * e().drumRadiusM());
    double rotor = posDelay.push((physics.positionM() - bootM) * perM);
    double rps = physics.velocityMps() * perM;
    double rpss = physics.accelMps2() * perM;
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
    t.set(cIl, physics.statorAmps(0));
    t.set(cIf, physics.statorAmps(1));
    t.set(cVl, Double.isNaN(volts[0]) ? 0 : volts[0]);
    t.set(cVf, Double.isNaN(volts[1]) ? 0 : volts[1]);
  }

  @Override
  public void publish(TruthSink s) {
    s.put("World/Elevator/HeightMeters", physics.positionM());
  }

  public Pose3d componentPose() {
    return new Pose3d(-0.10, 0.0, physics.positionM(), new edu.wpi.first.math.geometry.Rotation3d());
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
