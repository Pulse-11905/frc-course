package frccourse.world.drive;

import static edu.wpi.first.units.Units.Kilograms;
import static edu.wpi.first.units.Units.KilogramSquareMeters;
import static edu.wpi.first.units.Units.Meters;
import static edu.wpi.first.units.Units.Radians;
import static edu.wpi.first.units.Units.RadiansPerSecond;
import static edu.wpi.first.units.Units.Seconds;
import static edu.wpi.first.units.Units.Volts;

import edu.wpi.first.math.MathUtil;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Translation2d;
import edu.wpi.first.math.system.plant.DCMotor;
import edu.wpi.first.units.measure.Angle;
import edu.wpi.first.units.measure.AngularVelocity;
import edu.wpi.first.units.measure.Voltage;
import frccourse.world.RobotSpec;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import frccourse.world.WorldEvent;
import frccourse.world.io.MotorPort;
import frccourse.world.io.Ports;
import frccourse.world.io.SensorPorts;
import java.util.Random;
import java.util.function.LongSupplier;
import org.dyn4j.dynamics.Body;
import org.dyn4j.dynamics.BodyFixture;
import org.dyn4j.geometry.Geometry;
import org.dyn4j.geometry.MassType;
import org.dyn4j.geometry.Vector2;
import org.dyn4j.world.PhysicsWorld;
import org.ironmaple.simulation.SimulatedArena;
import org.ironmaple.simulation.drivesims.GyroSimulation;
import org.ironmaple.simulation.drivesims.SwerveDriveSimulation;
import org.ironmaple.simulation.drivesims.SwerveModuleSimulation;
import org.ironmaple.simulation.drivesims.configs.DriveTrainSimulationConfig;
import org.ironmaple.simulation.drivesims.configs.SwerveModuleSimulationConfig;
import org.ironmaple.simulation.motorsims.SimulatedMotorController;

/**
 * World v3: the course robot's swerve drivetrain on maple-sim (a dyn4j rigid body with maple-sim's
 * tire-grip model: a wheel slips when its force exceeds μ·m·g/4), on the course field (8 × 6 m,
 * walls all round). It owns the drive's devices through the world's {@link Ports}: 4 drive + 4
 * steer TalonFX, 4 CANcoders and the Pigeon 2, so the robot's own drive code ({@code
 * ModuleIOTalonFX}, {@code GyroIOPigeon2}) runs unchanged, exactly as on the real robot.
 *
 * <p>Each world tick (1 ms, the world's physics thread) it runs whole 1 ms maple-sim steps for the
 * time that passed (an accumulator, so the drive keeps real time when a tick runs late), reading
 * each Talon's motor voltage and writing back rotor position/velocity, the CANcoders and the
 * Pigeon's yaw. maple-sim's arena (the season field, NetworkTables publishing, the battery) is not
 * used: this class steps maple-sim's {@link SwerveDriveSimulation} in its own dyn4j world.
 *
 * <p>What the robot code can't know (it is graded against it, see {@link DriveTruth}): the true
 * wheel radius, kS/kV/kA, the slip current. What it sees: wheel rotations (slip and wall pushing
 * make them lie), the CANcoders, a Pigeon that reads 0 at boot (relative to the start heading, like
 * the real one) and optionally drifts. Seeded extras: {@link Options#bumps bumps} (shoves that move
 * the robot sideways without turning its wheels).
 *
 * <p>Mounting, as the template's TunerConstants expects: right-side drive motors clockwise-positive,
 * steer motors and CANcoders counter-clockwise-positive with zero magnet offsets.
 */
public final class MapleSimDrive implements DriveWorld {
  /** Module order and the short names used in truth channels: FL, FR, BL, BR. */
  public static final String[] MODULES = {"FL", "FR", "BL", "BR"};

  private static final String[] SPEC_NAMES = {"frontLeft", "frontRight", "backLeft", "backRight"};
  /** maple-sim step (s). The world tick is 1 ms; maple-sim runs in whole steps of this. */
  public static final double STEP_S = 0.001;

  private static final int MAX_STEPS_PER_TICK = 20;

  /** Options for the drive world, set through {@code World.Builder.driveOptions(...)}. */
  public static final class Options {
    double wheelRadiusM = Double.NaN;
    boolean coupling;
    double gyroDriftDegPerMin = Double.NaN;
    double bumpMeanIntervalS;
    double bumpSpeedMps = 0.5;
    boolean walls = true;
    long seed = 1;
    LongSupplier clock = () -> 0L;

    /** Override the true wheel radius (default robot-spec {@code drivetrain.sim.wheelRadiusM}). */
    public Options wheelRadiusM(double r) {
      wheelRadiusM = r;
      return this;
    }

    /**
     * Couple steer rotation into the drive encoder (robot-spec {@code couplingRatio}, like a real
     * MK4i): turning a module reads as wheel motion. Off by default (the template doesn't
     * compensate it and no chapter teaches it).
     */
    public Options coupling(boolean on) {
      coupling = on;
      return this;
    }

    /** Pigeon yaw drift (default robot-spec {@code drivetrain.sim.gyroDriftDegPerMin}). */
    public Options gyroDriftDegPerMin(double d) {
      gyroDriftDegPerMin = d;
      return this;
    }

    /**
     * Seeded random shoves (another robot, a seam in the carpet): on average every {@code
     * meanIntervalS} seconds while moving, the chassis gets a {@code speedMps} sideways kick. The
     * wheels don't see it, so odometry drifts (4.1's pain). 0 = off (default).
     */
    public Options bumps(double meanIntervalS, double speedMps) {
      bumpMeanIntervalS = meanIntervalS;
      bumpSpeedMps = speedMps;
      return this;
    }

    /** The field walls (default on). */
    public Options walls(boolean on) {
      walls = on;
      return this;
    }

    /** Set by the world: its seed and clock. */
    public Options seeded(long seed, LongSupplier clock) {
      this.seed = seed;
      this.clock = clock;
      return this;
    }
  }

  private final RobotSpec spec;
  private final Options opt;
  private final DriveTruth truthValues;
  private final double driveGear;
  private final double steerGear;
  private final double couplingRatio;
  private final double wheelR;
  private final DCMotor motor = DriveTruth.motor();
  private final MotorPort[] drive = new MotorPort[4];
  private final MotorPort[] steer = new MotorPort[4];
  private final SensorPorts.Cancoder[] encoders = new SensorPorts.Cancoder[4];
  private final SensorPorts.Gyro gyro;
  private final PortController[] driveCtl = new PortController[4];
  private final PortController[] steerCtl = new PortController[4];
  private final Translation2d[] moduleXY = new Translation2d[4];
  private final org.dyn4j.world.World<Body> physics = new org.dyn4j.world.World<>();
  private final java.util.List<Body> walls = new java.util.ArrayList<>();
  private final SwerveDriveSimulation chassis;
  private final SwerveModuleSimulation[] modules;
  private final Random random;
  private final Pose2d startPose;
  private final double startHeadingRad;

  private double accumulatorS;
  private double droppedS;
  private long steps;
  private volatile Pose2d pose;
  private volatile Pose2d pendingReset;
  private double yawRad; // unwrapped, relative to the boot heading (what the Pigeon reads)
  private double lastHeadingRad;
  private double driftRad;
  private double distanceM;
  private double nextBumpS = Double.NaN;
  private volatile double pendingKickSpeed;
  private volatile double pendingKickDirRad;
  private volatile double pendingKickSpinRad;
  private volatile boolean kickPending;
  private final double[] wheelSpeed = new double[4];
  private final double[] groundSpeed = new double[4];
  private final double[] driveAmps = new double[4];
  private volatile boolean wallContact;
  private volatile double speed;
  private volatile double maxSlip;
  private TruthLog eventsTo;

  private int cX, cY, cH, cVx, cVy, cW, cSpeed, cDist, cSlipMax, cWall, cGyro, cDropped;
  private final int[] cWheel = new int[4], cGround = new int[4], cSlip = new int[4], cSteer = new int[4],
      cVolts = new int[4], cAmps = new int[4], cWheelRot = new int[4];

  public MapleSimDrive(RobotSpec spec, Ports ports, Pose2d start) {
    this(spec, ports, start, new Options());
  }

  public MapleSimDrive(RobotSpec spec, Ports ports, Pose2d start, Options options) {
    this.spec = spec;
    this.opt = options;
    this.truthValues = DriveTruth.of(spec);
    driveGear = spec.num("drivetrain.driveGearRatio");
    steerGear = spec.num("drivetrain.steerGearRatio");
    couplingRatio = spec.num("drivetrain.couplingRatio");
    wheelR = Double.isNaN(opt.wheelRadiusM) ? spec.num("drivetrain.sim.wheelRadiusM") : opt.wheelRadiusM;
    if (Double.isNaN(opt.gyroDriftDegPerMin)) opt.gyroDriftDegPerMin = spec.num("drivetrain.sim.gyroDriftDegPerMin");
    random = new Random(opt.seed * 31 + 0x5eed);

    // maple-sim reads its step from static timings: 1 step = 1 ms (one world tick)
    SimulatedArena.overrideSimulationTimings(Seconds.of(STEP_S), 1);

    for (int i = 0; i < 4; i++) {
      String k = "drivetrain.modules." + SPEC_NAMES[i] + ".";
      moduleXY[i] = new Translation2d(spec.num(k + "xM"), spec.num(k + "yM"));
      boolean right = SPEC_NAMES[i].endsWith("Right");
      drive[i] = ports.motor(spec.id(k + "drive"), right);
      steer[i] = ports.motor(spec.id(k + "steer"), false);
      encoders[i] = ports.cancoder(spec.id(k + "cancoder"), 0.0);
      driveCtl[i] = new PortController(drive[i], spec.num("drivetrain.sim.driveFrictionVolts"));
      steerCtl[i] = new PortController(steer[i], spec.num("drivetrain.sim.steerFrictionVolts"));
    }
    gyro = ports.gyro(spec.id("drivetrain.pigeonId"));

    var moduleConfig =
        new SwerveModuleSimulationConfig(
            motor,
            motor,
            driveGear,
            steerGear,
            Volts.of(DriveTruth.MAPLE_DRIVE_FRICTION_V),
            Volts.of(DriveTruth.MAPLE_STEER_FRICTION_V),
            Meters.of(wheelR),
            KilogramSquareMeters.of(spec.num("drivetrain.sim.steerMoiKgM2")),
            spec.num("drivetrain.wheelCoefFriction"));
    double track = Math.abs(moduleXY[0].getX() - moduleXY[2].getX());
    double width = Math.abs(moduleXY[0].getY() - moduleXY[1].getY());
    var config =
        new DriveTrainSimulationConfig(
                Kilograms.of(spec.num("robot.massKg")),
                Meters.of(spec.num("robot.bumperLengthM")),
                Meters.of(spec.num("robot.bumperWidthM")),
                Meters.of(track),
                Meters.of(width),
                () -> new GyroSimulation(0, 0), // the world writes the Pigeon itself (seeded)
                moduleConfig)
            .withCustomModuleTranslations(moduleXY);
    chassis = new SwerveDriveSimulation(config, start);
    double drag = spec.num("drivetrain.sim.rollingDragPerS");
    chassis.setLinearDamping(drag);
    chassis.setAngularDamping(drag);
    modules = chassis.getModules();
    for (int i = 0; i < 4; i++) {
      modules[i].useDriveMotorController(driveCtl[i]);
      modules[i].useSteerMotorController(steerCtl[i]);
    }
    physics.setGravity(PhysicsWorld.ZERO_GRAVITY);
    if (opt.walls) addWalls();
    physics.addBody(chassis);

    startPose = start;
    pose = start;
    startHeadingRad = start.getRotation().getRadians();
    lastHeadingRad = startHeadingRad;
    writeSensors();
  }

  /** The course field's four walls (robot-spec {@code field}), as maple-sim builds its borders. */
  private void addWalls() {
    double l = spec.num("field.lengthM"), w = spec.num("field.widthM"), t = 0.3;
    addWall(l / 2, -t / 2, l + 2 * t, t);
    addWall(l / 2, w + t / 2, l + 2 * t, t);
    addWall(-t / 2, w / 2, t, w);
    addWall(l + t / 2, w / 2, t, w);
  }

  private void addWall(double cx, double cy, double sx, double sy) {
    Body b = new Body();
    BodyFixture f = b.addFixture(Geometry.createRectangle(sx, sy));
    f.setFriction(0.6);
    f.setRestitution(0.3);
    b.setMass(MassType.INFINITE);
    b.translate(cx, cy);
    physics.addBody(b);
    walls.add(b);
  }

  // ---------------------------------------------------------------- the tick (world thread)

  @Override
  public void tick(double dt) {
    Pose2d reset = pendingReset;
    if (reset != null) {
      pendingReset = null;
      chassis.setSimulationWorldPose(reset);
      chassis.setAngularVelocity(0);
      lastHeadingRad = reset.getRotation().getRadians(); // a teleport doesn't turn the gyro
    }
    accumulatorS += dt;
    int n = 0;
    while (accumulatorS >= STEP_S - 1e-9) {
      if (n++ >= MAX_STEPS_PER_TICK) {
        droppedS += accumulatorS; // the machine can't keep up: this time never gets simulated
        accumulatorS = 0;
        break;
      }
      accumulatorS -= STEP_S;
      step();
    }
    writeSensors();
  }

  private void step() {
    steps++;
    if (kickPending) applyKick();
    bumps();
    chassis.simulationSubTick();
    physics.step(1, STEP_S);
    Pose2d p = chassis.getSimulatedDriveTrainPose();
    double h = p.getRotation().getRadians();
    yawRad += MathUtil.angleModulus(h - lastHeadingRad);
    lastHeadingRad = h;
    driftRad += Math.toRadians(opt.gyroDriftDegPerMin) / 60.0 * STEP_S;
    Vector2 v = chassis.getLinearVelocity();
    speed = v.getMagnitude();
    distanceM += speed * STEP_S;
    double slip = 0;
    for (int i = 0; i < 4; i++) {
      var m = modules[i];
      wheelSpeed[i] = m.getDriveWheelFinalSpeed().in(RadiansPerSecond) * wheelR;
      Vector2 world = chassis.getWorldPoint(new Vector2(moduleXY[i].getX(), moduleXY[i].getY()));
      Vector2 gv = chassis.getLinearVelocity(world);
      double facing = m.getSteerAbsoluteFacing().getRadians() + h;
      groundSpeed[i] = gv.x * Math.cos(facing) + gv.y * Math.sin(facing);
      driveAmps[i] = m.getDriveMotorStatorCurrent().in(edu.wpi.first.units.Units.Amps);
      slip = Math.max(slip, Math.abs(wheelSpeed[i] - groundSpeed[i]));
    }
    maxSlip = slip;
    boolean contact = false;
    for (Body w : walls) contact |= physics.isInContact(chassis, w);
    wallContact = contact;
    pose = p;
  }

  /** Seeded bumps: exponential waiting times, only while the robot moves. */
  private void bumps() {
    if (opt.bumpMeanIntervalS <= 0) return;
    double t = steps * STEP_S;
    if (Double.isNaN(nextBumpS)) nextBumpS = t + nextInterval();
    if (t < nextBumpS) return;
    nextBumpS = t + nextInterval();
    if (chassis.getLinearVelocity().getMagnitude() < 0.3) return;
    double dir = pose.getRotation().getRadians() + (random.nextBoolean() ? Math.PI / 2 : -Math.PI / 2);
    double spin = Math.toRadians(random.nextGaussian() * 30);
    kick(opt.bumpSpeedMps, dir, spin);
    if (eventsTo != null) {
      eventsTo.event(
          new WorldEvent(
              opt.clock.getAsLong(), "bump", String.format("%.2f m/s sideways", opt.bumpSpeedMps), opt.bumpSpeedMps));
    }
  }

  private double nextInterval() {
    return -Math.log(1 - random.nextDouble()) * opt.bumpMeanIntervalS;
  }

  private void kick(double speed, double dirRad, double spinRad) {
    Vector2 v = chassis.getLinearVelocity().copy();
    v.add(speed * Math.cos(dirRad), speed * Math.sin(dirRad));
    chassis.setLinearVelocity(v);
    chassis.setAngularVelocity(chassis.getAngularVelocity() + spinRad);
    chassis.setAtRest(false);
  }

  private void applyKick() {
    kickPending = false;
    kick(pendingKickSpeed, pendingKickDirRad, pendingKickSpinRad);
  }

  /**
   * A one-off shove (scenario fault {@code Fault.Bump}): {@code speedMps} in field direction {@code
   * directionDeg}, plus a spin. Applied at the next tick (thread-safe).
   */
  public void bump(double speedMps, double directionDeg, double spinDegPerSec) {
    pendingKickSpeed = speedMps;
    pendingKickDirRad = Math.toRadians(directionDeg);
    pendingKickSpinRad = Math.toRadians(spinDegPerSec);
    kickPending = true;
  }

  private void writeSensors() {
    for (int i = 0; i < 4; i++) {
      var m = modules[i];
      double wheelRot = m.getDriveWheelFinalPosition().in(Radians) / (2 * Math.PI);
      double wheelRps = m.getDriveWheelFinalSpeed().in(RadiansPerSecond) / (2 * Math.PI);
      double steerRot = m.getSteerAbsoluteAngle().in(Radians) / (2 * Math.PI);
      double steerRps = m.getSteerAbsoluteEncoderSpeed().in(RadiansPerSecond) / (2 * Math.PI);
      double c = opt.coupling ? couplingRatio : 0;
      drive[i].writeRotor(wheelRot * driveGear + steerRot * c, wheelRps * driveGear + steerRps * c, 0);
      steer[i].writeRotor(steerRot * steerGear, steerRps * steerGear, 0);
      encoders[i].write(steerRot, steerRps);
    }
    gyro.write(Math.toDegrees(yawRad + driftRad), Math.toDegrees(chassis.getAngularVelocity()));
  }

  /**
   * One motor controller as maple-sim sees it: the Talon's motor voltage (mechanism frame), with
   * the world's static friction (kS) taken off; open windings (coast neutral, a disconnected
   * motor) return the back-EMF voltage, so no current flows.
   */
  private final class PortController implements SimulatedMotorController {
    private final MotorPort port;
    private final double ks;
    volatile double volts;

    PortController(MotorPort port, double ks) {
      this.port = port;
      this.ks = ks;
    }

    @Override
    public Voltage updateControlSignal(
        Angle mechanismAngle, AngularVelocity mechanismVelocity, Angle encoderAngle, AngularVelocity encoderVelocity) {
      double w = encoderVelocity.in(RadiansPerSecond); // rotor
      double v = port.terminalVolts();
      if (Double.isNaN(v)) {
        volts = w / motor.KvRadPerSecPerVolt;
        return Volts.of(volts);
      }
      double still = 0.5; // rad/s at the rotor
      if (Math.abs(w) < still) v = Math.copySign(Math.max(0, Math.abs(v) - ks), v);
      else v -= Math.copySign(ks, w);
      volts = v;
      return Volts.of(v);
    }
  }

  // ---------------------------------------------------------------- DriveWorld

  @Override
  public Pose2d pose() {
    return pose;
  }

  /** Teleport (applied at the next tick; velocities zeroed; the gyro doesn't see it). */
  @Override
  public void resetPose(Pose2d p) {
    pendingReset = p;
    pose = p;
  }

  @Override
  public Pose2d startPose() {
    return startPose;
  }

  /** The true values 3.3's characterization should find ({@link DriveTruth}). */
  public DriveTruth trueValues() {
    return truthValues;
  }

  public double wheelRadiusM() {
    return wheelR;
  }

  /** Largest |wheel surface speed − ground speed along the wheel| over the modules now (m/s). */
  public double maxSlipMps() {
    return maxSlip;
  }

  public boolean wallContact() {
    return wallContact;
  }

  /**
   * Real time the drive never simulated (s, since the start), because the machine fell more than
   * {@value #MAX_STEPS_PER_TICK} ms behind (truth channel {@code Drive/DroppedSeconds}). Non-zero
   * means the run's physics ran slower than real time: a busy machine, not the robot's code.
   */
  public double droppedS() {
    return droppedS;
  }

  /** Path length the chassis has travelled (m, truth). */
  public double distanceM() {
    return distanceM;
  }

  /** The Pigeon's reading now (deg, relative to the boot heading, with drift). */
  public double gyroYawDeg() {
    return Math.toDegrees(yawRad + driftRad);
  }

  /** maple-sim's simulation (read-only use: checks, debugging). */
  public SwerveDriveSimulation simulation() {
    return chassis;
  }

  // ---------------------------------------------------------------- truth

  @Override
  public void registerChannels(TruthLog t) {
    eventsTo = t;
    cX = t.channel("Drive/XMeters");
    cY = t.channel("Drive/YMeters");
    cH = t.channel("Drive/HeadingDegrees");
    cVx = t.channel("Drive/VxMps");
    cVy = t.channel("Drive/VyMps");
    cW = t.channel("Drive/OmegaDegPerSec");
    cSpeed = t.channel("Drive/SpeedMps");
    cDist = t.channel("Drive/DistanceMeters");
    cSlipMax = t.channel("Drive/MaxSlipMps");
    cWall = t.channel("Drive/WallContact");
    cGyro = t.channel("Drive/GyroYawDegrees");
    cDropped = t.channel("Drive/DroppedSeconds");
    for (int i = 0; i < 4; i++) {
      String p = "Drive/" + MODULES[i] + "/";
      cWheel[i] = t.channel(p + "WheelSpeedMps");
      cGround[i] = t.channel(p + "GroundSpeedMps");
      cSlip[i] = t.channel(p + "SlipMps");
      cSteer[i] = t.channel(p + "SteerDegrees");
      cVolts[i] = t.channel(p + "DriveVolts");
      cAmps[i] = t.channel(p + "DriveCurrentAmps");
      cWheelRot[i] = t.channel(p + "WheelRotations");
    }
  }

  @Override
  public void record(TruthLog t) {
    Pose2d p = pose;
    Vector2 v = chassis.getLinearVelocity();
    t.set(cX, p.getX());
    t.set(cY, p.getY());
    t.set(cH, p.getRotation().getDegrees());
    t.set(cVx, v.x);
    t.set(cVy, v.y);
    t.set(cW, Math.toDegrees(chassis.getAngularVelocity()));
    t.set(cSpeed, v.getMagnitude());
    t.set(cDist, distanceM);
    t.set(cSlipMax, maxSlip);
    t.set(cWall, wallContact ? 1 : 0);
    t.set(cGyro, gyroYawDeg());
    t.set(cDropped, droppedS);
    for (int i = 0; i < 4; i++) {
      t.set(cWheel[i], wheelSpeed[i]);
      t.set(cGround[i], groundSpeed[i]);
      t.set(cSlip[i], wheelSpeed[i] - groundSpeed[i]);
      t.set(cSteer[i], Math.toDegrees(modules[i].getSteerAbsoluteAngle().in(Radians)));
      t.set(cVolts[i], driveCtl[i].volts);
      t.set(cAmps[i], driveAmps[i]);
      t.set(cWheelRot[i], modules[i].getDriveWheelFinalPosition().in(Radians) / (2 * Math.PI));
    }
  }

  @Override
  public void publish(TruthSink sink) {
    Pose2d p = pose;
    sink.put("World/Drive/XMeters", p.getX());
    sink.put("World/Drive/YMeters", p.getY());
    sink.put("World/Drive/HeadingDegrees", p.getRotation().getDegrees());
    sink.put("World/Drive/SpeedMps", speed);
    sink.put("World/Drive/MaxSlipMps", maxSlip);
    sink.put("World/Drive/WallContact", wallContact);
    sink.put("World/Drive/GyroYawDegrees", gyroYawDeg());
    sink.put("World/Drive/DroppedSeconds", droppedS);
  }

  /** Where the drive's start pose came from (for docs/debugging). */
  @Override
  public String toString() {
    return String.format(
        "MapleSimDrive[start %s, wheel r %.4f m, coupling %s, walls %s]", startPose, wheelR, opt.coupling, opt.walls);
  }
}
