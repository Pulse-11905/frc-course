package frccourse.grader.sim;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.FeedbackSensorSourceValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import com.ctre.phoenix6.swerve.SwerveModuleConstants;
import org.wpilib.math.geometry.Rotation2d;
import org.wpilib.system.RobotController;
import frccourse.world.World;
import frccourse.world.io.SteppedSensors;
import frccourse.world.io.SteppedTalon;
import java.lang.reflect.Field;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The fidelity harness's stepped drivetrain (forced-stepped runs only, {@code
 * -Dcourse.steppedDrive=true}): the course's given swerve IO, {@code ModuleIOTalonFX} and {@code
 * GyroIOPigeon2}, talks to Phoenix directly, so nothing would move in a stepped world. The grader's
 * agent ({@code instrument/Agent}) makes their methods ask this class first; it serves them from the
 * world's {@link SteppedTalon}s and Pigeon, the way chapter 2.1's ArmIOMotorIO does for the arm, but
 * without any change to the robot project. Each module's Talons get the configuration
 * ModuleIOTalonFX builds from the robot's own {@code TunerConstants} (the student's gains, gear
 * ratios, slip current and inversions), so the student's drivetrain constants are what is graded.
 *
 * <p>Differences from the real IO, known: one odometry sample per robot loop (the real
 * PhoenixOdometryThread samples at 100 Hz); the steer loop closes on the rotor (the world's CANcoder
 * and rotor agree, magnet offsets are 0) with continuous wrap, not on the remote CANcoder.
 */
public final class SteppedDrive {
  private SteppedDrive() {}

  /** One module: its Talons in the stepped world, and the CANcoder. */
  record Module(SteppedTalon drive, SteppedTalon steer, SteppedSensors.Cancoder encoder) {}

  private static final Map<Object, Module> MODULES = new IdentityHashMap<>();
  private static final Set<Integer> BRIDGED = new TreeSet<>();

  public static boolean active() {
    return Boolean.getBoolean("course.steppedDrive");
  }

  /** CAN IDs served here (FidelityDevices: modelled, not Phoenix-direct). */
  public static synchronized Set<Integer> bridgedIds() {
    return new TreeSet<>(BRIDGED);
  }

  /** The agent calls this at the end of ModuleIOTalonFX's constructor. */
  public static synchronized void module(Object io, Object constantsObj) {
    World w = World.current();
    if (!active() || w == null || w.steppedDevices() == null) return;
    var devices = w.steppedDevices();
    @SuppressWarnings("unchecked")
    SwerveModuleConstants<TalonFXConfiguration, TalonFXConfiguration, ?> c =
        (SwerveModuleConstants<TalonFXConfiguration, TalonFXConfiguration, ?>) constantsObj;
    SteppedTalon drive = devices.talon(c.DriveMotorId);
    SteppedTalon steer = devices.talon(c.SteerMotorId);
    if (drive == null || steer == null) return;
    // what ModuleIOTalonFX applies (the template's and chapter 3.3's): the robot's TunerConstants
    // (ModuleIOTalonFX edits DriveMotorInitialConfigs in place the same way)
    TalonFXConfiguration d = c.DriveMotorInitialConfigs != null ? c.DriveMotorInitialConfigs : new TalonFXConfiguration();
    d.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    d.Slot0 = c.DriveMotorGains;
    d.Feedback.SensorToMechanismRatio = c.DriveMotorGearRatio;
    d.CurrentLimits.StatorCurrentLimit = c.SlipCurrent;
    d.CurrentLimits.StatorCurrentLimitEnable = true;
    d.MotorOutput.Inverted = c.DriveMotorInverted ? InvertedValue.Clockwise_Positive : InvertedValue.CounterClockwise_Positive;
    drive.applyConfig(TalonConfigs.toStepped(d));
    drive.setSensorPosition(0);
    TalonFXConfiguration s = new TalonFXConfiguration();
    s.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    s.Slot0 = c.SteerMotorGains;
    s.Feedback.FeedbackSensorSource = FeedbackSensorSourceValue.RemoteCANcoder;
    s.Feedback.RotorToSensorRatio = c.SteerMotorGearRatio;
    s.ClosedLoopGeneral.ContinuousWrap = true;
    s.MotorOutput.Inverted = c.SteerMotorInverted ? InvertedValue.Clockwise_Positive : InvertedValue.CounterClockwise_Positive;
    SteppedTalon.Config sc = TalonConfigs.toStepped(s);
    // the remote CANcoder reads the module angle: on the rotor that is RotorToSensorRatio per turn
    sc.sensorToMechanismRatio = c.SteerMotorGearRatio;
    steer.applyConfig(sc);
    steer.setSensorPosition(steer.rotorPositionRot() / c.SteerMotorGearRatio);
    MODULES.put(io, new Module(drive, steer, devices.cancoderById(c.EncoderId)));
    BRIDGED.add(c.DriveMotorId);
    BRIDGED.add(c.SteerMotorId);
    BRIDGED.add(c.EncoderId);
    BRIDGED.add(13); // the Pigeon: GyroIOPigeon2 is served too (gyro below)
  }

  /**
   * The agent calls this first in ModuleIOTalonFX's IO methods and GyroIOPigeon2.updateInputs;
   * true = handled here (the real method returns at once).
   */
  public static boolean handle(Object io, String method, Object arg) {
    try {
      if (method.equals("gyro")) return gyro(arg);
      Module m;
      synchronized (SteppedDrive.class) {
        m = MODULES.get(io);
      }
      if (m == null) return false;
      switch (method) {
        case "updateInputs" -> inputs(m, arg);
        case "setDriveOpenLoop" -> m.drive().setVoltage((Double) arg);
        case "setTurnOpenLoop" -> m.steer().setVoltage((Double) arg);
        case "setDriveVelocity" -> m.drive().setVelocity((Double) arg / (2 * Math.PI), 0, 0);
        case "setTurnPosition" -> m.steer().setPosition(((Rotation2d) arg).getRotations(), 0, 0);
        default -> {
          return false;
        }
      }
      return true;
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("stepped drive: " + e, e);
    }
  }

  private static void inputs(Module m, Object in) throws IllegalAccessException {
    double now = RobotController.getMonotonicTime() / 1e9;
    double drivePos = m.drive().positionRot() * 2 * Math.PI;
    Rotation2d turn = Rotation2d.fromRotations(m.steer().positionRot());
    set(in, "driveConnected", true);
    set(in, "drivePositionRad", drivePos);
    set(in, "driveVelocityRadPerSec", m.drive().velocityRps() * 2 * Math.PI);
    set(in, "driveAppliedVolts", m.drive().appliedVolts());
    set(in, "driveCurrentAmps", m.drive().statorCurrentAmps());
    set(in, "turnConnected", true);
    set(in, "turnEncoderConnected", m.encoder() != null);
    set(in, "turnAbsolutePosition",
        m.encoder() != null ? Rotation2d.fromRotations(m.encoder().absolutePositionRot()) : turn);
    set(in, "turnPosition", turn);
    set(in, "turnVelocityRadPerSec", m.steer().velocityRps() * 2 * Math.PI);
    set(in, "turnAppliedVolts", m.steer().appliedVolts());
    set(in, "turnCurrentAmps", m.steer().statorCurrentAmps());
    set(in, "odometryTimestamps", new double[] {now});
    set(in, "odometryDrivePositionsRad", new double[] {drivePos});
    set(in, "odometryTurnPositions", new Rotation2d[] {turn});
  }

  private static boolean gyro(Object in) throws IllegalAccessException {
    World w = World.current();
    if (!active() || w == null || w.steppedDevices() == null) return false;
    SteppedSensors.Gyro g = w.steppedDevices().gyroById(13);
    if (g == null) return false;
    synchronized (SteppedDrive.class) {
      BRIDGED.add(13);
    }
    Rotation2d yaw = Rotation2d.fromDegrees(g.yawDeg());
    set(in, "connected", true);
    set(in, "yawPosition", yaw);
    set(in, "yawVelocityRadPerSec", Math.toRadians(g.yawRateDegPerSec()));
    set(in, "odometryYawTimestamps", new double[] {RobotController.getMonotonicTime() / 1e9});
    set(in, "odometryYawPositions", new Rotation2d[] {yaw});
    return true;
  }

  private static void set(Object o, String name, Object v) throws IllegalAccessException {
    try {
      Field f = o.getClass().getField(name);
      f.set(o, v);
    } catch (NoSuchFieldException e) {
      // a field this version of the inputs doesn't have
    }
  }
}
