package frccourse.world.mech;

import org.wpilib.math.geometry.Pose3d;
import org.wpilib.math.geometry.Rotation3d;
import frccourse.world.ArmTruth;
import frccourse.world.RobotSpec;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import frccourse.world.io.MotorPort;
import frccourse.world.io.Ports;
import frccourse.world.io.SensorPorts;
import frccourse.world.physics.ArmPhysics;
import frccourse.world.physics.Motor;

/**
 * The intake arm (robot-spec {@code arm}): one Kraken on a {@code gearRatio}:1 gearbox, gravity,
 * Coulomb + viscous friction, hard stops at {@code hardStopMinDeg}/{@code hardStopMaxDeg} that stall
 * the motor and draw current, and a CANcoder on the arm axle with the documented magnet offset.
 *
 * <p>The motor is mounted so that its counter-clockwise rotation moves the arm <b>down</b>: robot
 * code must invert it (Clockwise_Positive) for positive = up. The motor's rotor position reads 0 at
 * power-on, wherever the arm is (a relative encoder), so the robot must tell it where the arm is.
 */
public final class ArmMechanism implements Mechanism {
  /** True mounting of the arm motor on the course robot. */
  public static final boolean MOTOR_MOUNTED_CLOCKWISE_POSITIVE = true;

  private final RobotSpec.Arm spec;
  private final ArmTruth truth;
  private final ArmPhysics physics;
  private final MotorPort motor;
  private final SensorPorts.Cancoder cancoder;
  private final double bootRad;
  private final double[] volts = new double[1];
  private final DelayLine posDelay;
  private final DelayLine velDelay;
  private final double busVolts;
  private int cAngle, cVel, cStator, cSupply, cVolts, cStop;
  private volatile boolean jammed;

  private final Motor motorModel = Motor.krakenX60();

  public ArmMechanism(RobotSpec spec, Ports ports, double bootDeg, int delayTicks, double busVolts) {
    this(spec, ArmTruth.nominal(spec), ports, bootDeg, delayTicks, busVolts);
  }

  /** The arm with its physical truth ({@link ArmTruth}: the spec's, as built, or another). */
  public ArmMechanism(
      RobotSpec spec, ArmTruth truth, Ports ports, double bootDeg, int delayTicks, double busVolts) {
    this.spec = spec.arm();
    this.truth = truth;
    var a = this.spec;
    double moi = truth.massKg() * a.lengthM() * a.lengthM() / 3.0;
    physics =
        new ArmPhysics(
            new ArmPhysics.Params(
                motorModel,
                1,
                a.gearRatio(),
                truth.massKg(),
                truth.centerOfMassM(),
                moi,
                truth.frictionNm(),
                truth.viscousNmPerRadPerSec(),
                Math.toRadians(a.hardStopMinDeg()),
                Math.toRadians(a.hardStopMaxDeg()),
                truth.gearboxEfficiency()),
            Math.toRadians(bootDeg));
    bootRad = physics.angleRad();
    motor = ports.motor(a.motorId(), MOTOR_MOUNTED_CLOCKWISE_POSITIVE);
    cancoder = ports.cancoder(a.cancoderId(), a.cancoderMagnetOffsetRot());
    posDelay = new DelayLine(delayTicks);
    velDelay = new DelayLine(delayTicks);
    this.busVolts = busVolts;
    writeSensors();
  }

  public void registerChannels(TruthLog t) {
    cAngle = t.channel("Arm/AngleDegrees");
    cVel = t.channel("Arm/VelocityDegPerSec");
    cStator = t.channel("Arm/StatorCurrentAmps");
    cSupply = t.channel("Arm/SupplyCurrentAmps");
    cVolts = t.channel("Arm/MotorVolts");
    cStop = t.channel("Arm/OnHardStop");
  }

  @Override
  public void tick(double dt) {
    motorModel.setFoc(motor.foc());
    volts[0] = motor.terminalVolts();
    physics.step(dt, volts);
    double amps = physics.statorAmps(0);
    motor.reportCurrent(amps, Motor.supplyCurrent(amps, volts[0], busVolts));
    writeSensors();
  }

  private void writeSensors() {
    double armRot = physics.angleRad() / (2 * Math.PI);
    double armRps = physics.velocityRadPerSec() / (2 * Math.PI);
    double rotor = (physics.angleRad() - bootRad) / (2 * Math.PI) * spec.gearRatio();
    double rotorPos = posDelay.push(rotor);
    double rotorVel = velDelay.push(armRps * spec.gearRatio());
    motor.writeRotor(rotorPos, rotorVel, physics.accelRadPerSec2() / (2 * Math.PI) * spec.gearRatio());
    cancoder.write(armRot, armRps);
  }

  @Override
  public void record(TruthLog t) {
    t.set(cAngle, Math.toDegrees(physics.angleRad()));
    t.set(cVel, Math.toDegrees(physics.velocityRadPerSec()));
    double amps = physics.statorAmps(0);
    t.set(cStator, amps);
    t.set(cSupply, Motor.supplyCurrent(amps, volts[0], busVolts));
    t.set(cVolts, Double.isNaN(volts[0]) ? 0 : volts[0]);
    t.set(cStop, physics.onHardStop() ? 1 : 0);
  }

  @Override
  public void publish(TruthSink s) {
    s.put("World/Arm/AngleDegrees", angleDeg());
    s.put("World/Arm/StatorCurrentAmps", Math.abs(physics.statorAmps(0)));
  }

  /** The arm's pose relative to the robot, for AdvantageScope's 3D view (pivot at the front). */
  public Pose3d componentPose() {
    return new Pose3d(0.30, 0.0, 0.25, new Rotation3d(0, -physics.angleRad(), 0));
  }

  public double angleDeg() {
    return Math.toDegrees(physics.angleRad());
  }

  /** The arm's physical truth (mass, friction, ...) this world simulates. */
  public ArmTruth truth() {
    return truth;
  }

  public ArmPhysics physics() {
    return physics;
  }

  public MotorPort motor() {
    return motor;
  }

  public SensorPorts.Cancoder cancoder() {
    return cancoder;
  }

  /** Jam: an obstacle stops the arm at {@code deg} (NaN clears it). */
  public void jamAt(double deg) {
    jammed = !Double.isNaN(deg);
    physics.setObstacleRad(Math.toRadians(deg));
  }

  public boolean jammed() {
    return jammed;
  }

  /** Small fixed-delay buffer (measurement latency). */
  static final class DelayLine {
    private final double[] buf;
    private int head;
    private boolean filled;

    DelayLine(int ticks) {
      buf = new double[Math.max(1, ticks + 1)];
    }

    double push(double v) {
      if (!filled) {
        java.util.Arrays.fill(buf, v);
        filled = true;
      }
      buf[head] = v;
      head = (head + 1) % buf.length;
      return buf[head];
    }
  }
}
