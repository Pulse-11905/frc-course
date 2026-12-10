package frccourse.world.drive;

import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Rotation2d;
import org.wpilib.math.geometry.Translation2d;
import org.wpilib.math.geometry.Twist2d;
import org.wpilib.math.kinematics.ChassisVelocities;
import org.wpilib.math.kinematics.SwerveDriveKinematics;
import org.wpilib.math.kinematics.SwerveModuleVelocity;
import frccourse.world.RobotSpec;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import frccourse.world.io.MotorPort;
import frccourse.world.io.Ports;
import frccourse.world.io.SensorPorts;
import frccourse.world.physics.Motor;
import frccourse.world.physics.WheelPhysics;

/**
 * The simple drive world (the placeholder before v3; the default is now {@link MapleSimDrive}): four
 * swerve modules on the course robot's Phoenix
 * devices, each module's drive wheel and steer axis a {@link WheelPhysics}, the chassis moved by the
 * least-squares fit of the module velocities (ideal grip, no slip, no coupling ratio). Writes the
 * Pigeon 2's yaw. Good enough to drive around in sim; not good enough to grade odometry (3.3 needs
 * v3).
 *
 * <p>Mounting: the right-side drive motors are mounted clockwise-positive (the template's
 * TunerConstants inverts the right side); steer motors and CANcoders read counter-clockwise
 * positive with zero offsets.
 */
public final class SimpleSwerveDrive implements DriveWorld {
  private static final String[] NAMES = {"frontLeft", "frontRight", "backLeft", "backRight"};

  private final double driveGear;
  private final double steerGear;
  private final double wheelR;
  private final MotorPort[] drive = new MotorPort[4];
  private final MotorPort[] steer = new MotorPort[4];
  private final SensorPorts.Cancoder[] encoders = new SensorPorts.Cancoder[4];
  private final SensorPorts.Gyro gyro;
  private final WheelPhysics[] driveP = new WheelPhysics[4];
  private final WheelPhysics[] steerP = new WheelPhysics[4];
  private final SwerveDriveKinematics kinematics;
  private final double[] v1 = new double[1];
  private volatile Pose2d pose;
  private double yawRateDegPerSec;
  private int cX, cY, cH;

  public SimpleSwerveDrive(RobotSpec spec, Ports ports, Pose2d start) {
    driveGear = spec.num("drivetrain.driveGearRatio");
    steerGear = spec.num("drivetrain.steerGearRatio");
    wheelR = spec.num("drivetrain.wheelRadiusM");
    double mass = spec.num("robot.massKg");
    Translation2d[] loc = new Translation2d[4];
    Motor m = Motor.krakenX60();
    m.setFoc(false); // the given swerve runs FOC off (see DriveTruth.motor())
    for (int i = 0; i < 4; i++) {
      String k = "drivetrain.modules." + NAMES[i] + ".";
      loc[i] = new Translation2d(spec.num(k + "xM"), spec.num(k + "yM"));
      boolean right = NAMES[i].endsWith("Right");
      drive[i] = ports.motor(spec.id(k + "drive"), right);
      steer[i] = ports.motor(spec.id(k + "steer"), false);
      encoders[i] = ports.cancoder(spec.id(k + "cancoder"), 0.0);
      // a quarter of the robot's mass on each wheel, as a rotational inertia at the wheel
      driveP[i] = new WheelPhysics(new WheelPhysics.Params(m, 1, driveGear, mass / 4 * wheelR * wheelR, 0.3, 0.02));
      steerP[i] = new WheelPhysics(new WheelPhysics.Params(m, 1, steerGear, 0.004, 0.05, 0.01));
    }
    gyro = ports.gyro(spec.id("drivetrain.pigeonId"));
    kinematics = new SwerveDriveKinematics(loc);
    pose = start;
  }

  @Override
  public void tick(double dt) {
    SwerveModuleVelocity[] states = new SwerveModuleVelocity[4];
    for (int i = 0; i < 4; i++) {
      v1[0] = drive[i].terminalVolts();
      driveP[i].step(dt, v1);
      v1[0] = steer[i].terminalVolts();
      steerP[i].step(dt, v1);
      double wheelRot = driveP[i].angleRad() / (2 * Math.PI);
      double wheelRps = driveP[i].velocityRadPerSec() / (2 * Math.PI);
      drive[i].writeRotor(wheelRot * driveGear, wheelRps * driveGear, 0);
      double steerRot = steerP[i].angleRad() / (2 * Math.PI);
      double steerRps = steerP[i].velocityRadPerSec() / (2 * Math.PI);
      steer[i].writeRotor(steerRot * steerGear, steerRps * steerGear, 0);
      encoders[i].write(steerRot, steerRps);
      states[i] = new SwerveModuleVelocity(wheelRps * 2 * Math.PI * wheelR, new Rotation2d(steerP[i].angleRad()));
    }
    ChassisVelocities s = kinematics.toChassisVelocities(states);
    Pose2d p = pose;
    pose = p.plus(new Twist2d(s.vx * dt, s.vy * dt, s.omega * dt).exp());
    yawRateDegPerSec = Math.toDegrees(s.omega);
    gyro.write(pose.getRotation().getDegrees(), yawRateDegPerSec);
  }

  @Override
  public Pose2d pose() {
    return pose;
  }

  @Override
  public void resetPose(Pose2d p) {
    pose = p;
  }

  @Override
  public void registerChannels(TruthLog t) {
    cX = t.channel("Drive/XMeters");
    cY = t.channel("Drive/YMeters");
    cH = t.channel("Drive/HeadingDegrees");
  }

  @Override
  public void record(TruthLog t) {
    Pose2d p = pose;
    t.set(cX, p.getX());
    t.set(cY, p.getY());
    t.set(cH, p.getRotation().getDegrees());
  }

  @Override
  public void publish(TruthSink sink) {
    Pose2d p = pose;
    sink.put("World/Drive/XMeters", p.getX());
    sink.put("World/Drive/YMeters", p.getY());
    sink.put("World/Drive/HeadingDegrees", p.getRotation().getDegrees());
  }
}
