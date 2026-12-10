package frccourse.world.drive;

import org.wpilib.math.system.DCMotor;
import frccourse.world.RobotSpec;

/**
 * The drivetrain's true values, the ones chapter 3.3's characterization should find. Computed from
 * the same physics {@link MapleSimDrive} runs (robot-spec {@code drivetrain} and {@code
 * drivetrain.sim}), so a grader can compare a student's numbers without running anything:
 * {@code DriveTruth.of(RobotSpec.course())}. {@code MapleSimDriveTest} checks them against the
 * simulation.
 *
 * <p>Units are the template's (AdvantageKit TalonFX template, {@code ModuleIOTalonFX}): the drive
 * Talon has {@code SensorToMechanismRatio = driveGearRatio}, so drive gains are volts per <b>wheel</b>
 * rotation/s (and /s²); the steer Talon uses the remote CANcoder with {@code RotorToSensorRatio =
 * steerGearRatio}, so steer gains are volts per <b>module</b> rotation/s.
 *
 * @param wheelRadiusM the wheels' true radius (the template's nominal one is {@code
 *     drivetrain.wheelRadiusM})
 * @param driveKs drive static friction, V
 * @param driveKv drive velocity gain, V per wheel rot/s (back-EMF + rolling drag)
 * @param driveKa drive acceleration gain, V per wheel rot/s² (a quarter of the robot's mass)
 * @param steerKs steer static friction, V
 * @param steerKv steer velocity gain, V per module rot/s
 * @param steerKa steer acceleration gain, V per module rot/s²
 * @param slipCurrentAmps drive stator current above which a wheel slips (grip = μ·m·g/4)
 * @param maxSpeedMps free speed at 12 V on the true wheels (no drag)
 * @param maxSpeedWithDragMps top speed at 12 V with rolling drag (what the robot really reaches)
 */
public record DriveTruth(
    double wheelRadiusM,
    double driveKs,
    double driveKv,
    double driveKa,
    double steerKs,
    double steerKv,
    double steerKa,
    double slipCurrentAmps,
    double maxSpeedMps,
    double maxSpeedWithDragMps) {

  /** maple-sim's own drive/steer friction voltages (kept minimal: the world adds kS itself). */
  static final double MAPLE_DRIVE_FRICTION_V = 0.01;

  static final double MAPLE_STEER_FRICTION_V = 0.01;
  static final double GRAVITY = 9.8; // maple-sim's value

  /**
   * The motor model the world uses for the drive (and Phoenix's TalonFX sim uses for current): Kraken
   * X60 <em>without</em> FOC, because the given swerve's requests run with FOC off and Phoenix 6
   * 26.70 (WPILib 2027) models non-FOC requests with the non-FOC motor. (2026's Phoenix used the
   * FOC constants for every request, so the 2026 world used getKrakenX60Foc.)
   */
  public static DCMotor motor() {
    return DCMotor.getKrakenX60(1);
  }

  public static DriveTruth of(RobotSpec spec) {
    DCMotor m = motor();
    double gD = spec.num("drivetrain.driveGearRatio");
    double gS = spec.num("drivetrain.steerGearRatio");
    double r = spec.num("drivetrain.sim.wheelRadiusM");
    double mass = spec.num("robot.massKg");
    double drag = spec.num("drivetrain.sim.rollingDragPerS");
    double j = spec.num("drivetrain.sim.steerMoiKgM2");
    double mu = spec.num("drivetrain.wheelCoefFriction");
    double rOhm = m.R;
    double kt = m.Kt;
    double kvMotor = m.Kv;
    double twoPi = 2 * Math.PI;
    // drive, per module: F = m/4 (a + c v), wheel torque F r, motor current F r / (G kt)
    double perVoltPerForce = rOhm * r / (gD * kt); // volts per newton at the wheel
    double driveKs = spec.num("drivetrain.sim.driveFrictionVolts") + MAPLE_DRIVE_FRICTION_V / gD;
    double driveKv = gD * twoPi / kvMotor + perVoltPerForce * (mass / 4) * drag * twoPi * r;
    double driveKa = perVoltPerForce * (mass / 4) * twoPi * r;
    double steerKs = spec.num("drivetrain.sim.steerFrictionVolts") + MAPLE_STEER_FRICTION_V / gS;
    double steerKv = gS * twoPi / kvMotor;
    double steerKa = rOhm * j * twoPi / (gS * kt);
    double grip = mu * mass * GRAVITY / 4;
    double slipAmps = grip * r / (gD * kt);
    double free = m.freeSpeed / gD * r;
    double vMax = (12.0 - driveKs) / driveKv * twoPi * r;
    return new DriveTruth(r, driveKs, driveKv, driveKa, steerKs, steerKv, steerKa, slipAmps, free, vMax);
  }
}
