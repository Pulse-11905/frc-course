package frccourse.world.mech;

import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import frccourse.world.io.MotorPort;
import frccourse.world.io.Ports;
import frccourse.world.physics.Motor;
import frccourse.world.physics.WheelPhysics;

/**
 * A spinning mechanism: the intake roller (1 motor), the indexer (1 motor) or the shooter flywheel
 * (2 motors, the follower opposed). Truth channels: {@code <name>/VelocityRps} (wheel, after the
 * gearbox), {@code <name>/Rpm}, {@code <name>/CurrentAmps} (+ {@code FollowerCurrentAmps}).
 */
public final class WheelMechanism implements Mechanism {
  private final String name;
  private final WheelPhysics physics;
  private final MotorPort[] motors;
  private final double[] volts;
  private final double gear;
  private final double busVolts;
  private int cVel, cRpm, cI0, cI1;

  /**
   * @param ids motor CAN IDs; {@code mountedCw[i]} = that motor is mounted clockwise-positive
   */
  private final Motor motorModel = Motor.krakenX60();

  public WheelMechanism(
      String name, Ports ports, int[] ids, boolean[] mountedCw, double gear, double moi,
      double coulombNm, double viscous, double busVolts) {
    this.name = name;
    this.gear = gear;
    this.busVolts = busVolts;
    physics = new WheelPhysics(new WheelPhysics.Params(motorModel, ids.length, gear, moi, coulombNm, viscous));
    motors = new MotorPort[ids.length];
    volts = new double[ids.length];
    for (int i = 0; i < ids.length; i++) motors[i] = ports.motor(ids[i], mountedCw[i]);
  }

  public void registerChannels(TruthLog t) {
    cVel = t.channel(name + "/VelocityRps");
    cRpm = t.channel(name + "/Rpm");
    cI0 = t.channel(name + "/CurrentAmps");
    cI1 = motors.length > 1 ? t.channel(name + "/FollowerCurrentAmps") : -1;
  }

  @Override
  public void tick(double dt) {
    motorModel.setFoc(motors[0].foc());
    for (int i = 0; i < motors.length; i++) volts[i] = motors[i].terminalVolts();
    physics.step(dt, volts);
    double rot = physics.angleRad() / (2 * Math.PI) * gear;
    double rps = physics.velocityRadPerSec() / (2 * Math.PI) * gear;
    double rpss = physics.accelRadPerSec2() / (2 * Math.PI) * gear;
    for (int i = 0; i < motors.length; i++) {
      double a = physics.statorAmps(i);
      motors[i].reportCurrent(a, Motor.supplyCurrent(a, volts[i], busVolts));
      motors[i].writeRotor(rot, rps, rpss);
    }
  }

  @Override
  public void record(TruthLog t) {
    t.set(cVel, velocityRps());
    t.set(cRpm, velocityRps() * 60);
    t.set(cI0, physics.statorAmps(0));
    if (cI1 >= 0) t.set(cI1, physics.statorAmps(1));
  }

  @Override
  public void publish(TruthSink s) {
    s.put("World/" + name + "/VelocityRps", velocityRps());
  }

  /** Wheel speed (rotations per second, after the gearbox, positive = the mechanism's forward). */
  public double velocityRps() {
    return physics.velocityRadPerSec() / (2 * Math.PI);
  }

  /** Wheel rotations since boot. */
  public double rotations() {
    return physics.angleRad() / (2 * Math.PI);
  }

  public WheelPhysics physics() {
    return physics;
  }

  public MotorPort motor(int i) {
    return motors[i];
  }

  /** Sign of the first motor's terminal voltage this tick (0 when neutral). */
  public int motorVoltsSign() {
    double v = volts[0];
    return Double.isNaN(v) ? 0 : (int) Math.signum(v);
  }

  public String name() {
    return name;
  }
}
