package frccourse.world.drive;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import frccourse.world.RobotSpec;
import frccourse.world.TruthLog;
import frccourse.world.World;
import frccourse.world.io.SteppedTalon;
import frccourse.world.io.SteppedSensors;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * The maple-sim drive world on the stepped (deterministic) Talon model: the drive's physics against
 * {@link DriveTruth}, slip, walls, the gyro and the wheel-radius method chapter 3.3 teaches.
 */
class MapleSimDriveTest {
  static final RobotSpec SPEC = RobotSpec.course();
  static final DriveTruth TRUE = DriveTruth.of(SPEC);
  static final int[] DRIVE = {1, 4, 7, 10};
  static final int[] STEER = {2, 5, 8, 11};
  static final double GEAR = SPEC.num("drivetrain.driveGearRatio");
  static final double STEER_GEAR = SPEC.num("drivetrain.steerGearRatio");

  static World world(Pose2d start, Consumer<World.Builder> extra) {
    World.Builder b =
        World.builder()
            .mode(World.Mode.STEPPED)
            .seed(7)
            .enabled(() -> true)
            .gamePieces(false)
            .startPose(start)
            .recordSeconds(12, 1);
    extra.accept(b);
    return b.build();
  }

  /** Drive Talons in volts (right side inverted like TunerConstants), optional stator limit. */
  static void configureDrive(World w, double limitAmps) {
    for (int i = 0; i < 4; i++) {
      var c = new SteppedTalon.Config();
      c.sensorToMechanismRatio = GEAR;
      c.invertedClockwisePositive = i % 2 == 1;
      c.brake = true;
      c.statorCurrentLimitAmps = limitAmps;
      w.steppedDevices().talon(DRIVE[i]).applyConfig(c);
    }
  }

  /** Steer Talons holding each module at an angle (rotor feedback, module rotations). */
  static void steer(World w, double... deg) {
    for (int i = 0; i < 4; i++) {
      var c = new SteppedTalon.Config();
      c.sensorToMechanismRatio = STEER_GEAR;
      c.brake = true;
      c.slots[0].kP = 60;
      c.slots[0].kD = 0.5;
      SteppedTalon t = w.steppedDevices().talon(STEER[i]);
      t.applyConfig(c);
      t.setPosition(deg[i] / 360.0, 0, 0);
    }
  }

  static void volts(World w, double v) {
    for (int id : DRIVE) w.steppedDevices().talon(id).setVoltage(v);
  }

  static double col(World w, String channel) {
    TruthLog t = w.truth();
    return t.get(t.size() - 1, t.col(channel));
  }

  static double maxAbs(World w, String channel) {
    TruthLog t = w.truth();
    int c = t.col(channel);
    double m = 0;
    for (int i = 0; i < t.size(); i++) m = Math.max(m, Math.abs(t.get(i, c)));
    return m;
  }

  @Test
  void trueValuesArePlausible() {
    assertEquals(0.0521, TRUE.wheelRadiusM(), 1e-9);
    assertTrue(TRUE.slipCurrentAmps() > 50 && TRUE.slipCurrentAmps() < 70, "slip current " + TRUE.slipCurrentAmps());
    assertTrue(TRUE.driveKv() > 0.8 && TRUE.driveKv() < 1.0, "drive kV " + TRUE.driveKv());
    assertTrue(TRUE.maxSpeedWithDragMps() > 4.0 && TRUE.maxSpeedWithDragMps() < TRUE.maxSpeedMps());
  }

  @Test
  void straightLineMatchesTheTrueFeedforward() {
    World w = world(new Pose2d(1.5, 3, Rotation2d.kZero), b -> {});
    configureDrive(w, 50); // below the slip current: no slip
    steer(w, 0, 0, 0, 0);
    w.step(0.3);
    double v = 4.0;
    volts(w, v);
    w.step(3.0);
    double wheelRps = (v - TRUE.driveKs()) / TRUE.driveKv();
    double expected = wheelRps * 2 * Math.PI * TRUE.wheelRadiusM();
    double speed = col(w, "Drive/SpeedMps");
    assertEquals(expected, speed, 0.02 * expected, "steady speed vs DriveTruth kS/kV");
    assertEquals(0, col(w, "Drive/YMeters") - 3, 0.02, "drives straight");
    assertTrue(maxAbs(w, "Drive/MaxSlipMps") < 0.03, "no slip under the slip current");
    // the wheels' rotations × the TRUE radius = the true distance (no slip)
    double wheel = col(w, "Drive/FL/WheelRotations") * 2 * Math.PI * TRUE.wheelRadiusM();
    double dist = col(w, "Drive/XMeters") - 1.5;
    assertEquals(dist, wheel, 0.005 * dist, "wheel distance = true distance");
  }

  @Test
  void accelerationMatchesTheTrueKa() {
    World w = world(new Pose2d(1.5, 3, Rotation2d.kZero), b -> {});
    configureDrive(w, 0);
    steer(w, 0, 0, 0, 0);
    w.step(0.3);
    double v = 1.2; // small step: current stays below slip
    volts(w, v);
    w.step(4.0);
    TruthLog t = w.truth();
    int c = t.col("Drive/SpeedMps");
    double vInf = (v - TRUE.driveKs()) / TRUE.driveKv() * 2 * Math.PI * TRUE.wheelRadiusM();
    int start = 300 + SteppedTalon.requestLatencyTicks; // the voltage step reaches the Talons (1 ms rows)
    int tau = -1;
    for (int i = start; i < t.size(); i++) {
      if (t.get(i, c) >= 0.632 * vInf) {
        tau = i - start;
        break;
      }
    }
    double expectedTauMs = TRUE.driveKa() / TRUE.driveKv() * 1000;
    assertEquals(expectedTauMs, tau, 0.1 * expectedTauMs, "time constant kA/kV");
  }

  @Test
  void launchWithoutCurrentLimitSlipsAndALimitStopsIt() {
    for (double limit : new double[] {0, 50}) {
      World w = world(new Pose2d(1.5, 3, Rotation2d.kZero), b -> {});
      configureDrive(w, limit);
      steer(w, 0, 0, 0, 0);
      w.step(0.3);
      volts(w, 12);
      w.step(1.2);
      double slip = maxAbs(w, "Drive/MaxSlipMps");
      if (limit == 0) assertTrue(slip > 0.3, "full-speed launch slips: " + slip);
      else assertTrue(slip < 0.05, "50 A limit: no slip: " + slip);
    }
  }

  @Test
  void spinningInPlaceMeasuresTheWheelRadius() {
    World w = world(new Pose2d(4, 3, Rotation2d.kZero), b -> {});
    configureDrive(w, 50);
    steer(w, 135, 45, -135, -45); // tangential: counter-clockwise spin
    w.step(0.5);
    double gyro0 = ((SteppedSensors.Gyro) w.steppedDevices().gyroById(13)).yawDeg();
    double[] wheel0 = new double[4];
    for (int i = 0; i < 4; i++) wheel0[i] = w.steppedDevices().talon(DRIVE[i]).positionRot();
    volts(w, 3);
    w.step(5.0);
    double gyroRad = Math.toRadians(((SteppedSensors.Gyro) w.steppedDevices().gyroById(13)).yawDeg() - gyro0);
    double wheelRad = 0;
    for (int i = 0; i < 4; i++) wheelRad += Math.abs(w.steppedDevices().talon(DRIVE[i]).positionRot() - wheel0[i]) * 2 * Math.PI / 4;
    double baseRadius = Math.hypot(0.28, 0.28);
    double r = gyroRad * baseRadius / wheelRad; // chapter 3.3's wheel-radius characterization
    assertTrue(gyroRad > 6, "spun at least a turn: " + gyroRad);
    assertEquals(TRUE.wheelRadiusM(), r, 0.01 * TRUE.wheelRadiusM(), "wheel radius from a spin");
    double drift = Math.hypot(col(w, "Drive/XMeters") - 4, col(w, "Drive/YMeters") - 3);
    assertTrue(drift < 0.05, "spins in place: " + drift);
    // the Pigeon reads 0 at boot and follows the true heading (unwrapped)
    assertEquals(col(w, "Drive/GyroYawDegrees"), ((SteppedSensors.Gyro) w.steppedDevices().gyroById(13)).yawDeg(), 1e-9);
  }

  @Test
  void theWallStopsTheRobotButNotItsWheels() {
    World w = world(new Pose2d(6.5, 3, Rotation2d.kZero), b -> {});
    configureDrive(w, 120); // the template's slip current
    steer(w, 0, 0, 0, 0);
    w.step(0.3);
    volts(w, 6);
    w.step(3.0);
    double x = col(w, "Drive/XMeters");
    assertEquals(8.0 - 0.43, x, 0.05, "bumper against the far wall");
    assertEquals(1, col(w, "Drive/WallContact"));
    double wheelM = col(w, "Drive/FL/WheelRotations") * 2 * Math.PI * TRUE.wheelRadiusM();
    assertTrue(wheelM > (x - 6.5) + 0.25, "pushing the wall, the wheels keep turning: " + wheelM);
  }

  @Test
  void bumpsAreSeededAndMoveTheRobotSideways() {
    double[][] y = new double[2][];
    for (int r = 0; r < 2; r++) {
      World w = world(new Pose2d(1.0, 3, Rotation2d.kZero), b -> b.driveOptions(o -> o.bumps(0.5, 0.6)));
      configureDrive(w, 60);
      steer(w, 0, 0, 0, 0);
      w.step(0.3);
      volts(w, 3);
      w.step(3.0);
      TruthLog t = w.truth();
      int c = t.col("Drive/YMeters");
      y[r] = new double[t.size()];
      for (int i = 0; i < t.size(); i++) y[r][i] = t.get(i, c);
      assertTrue(w.truth().events().stream().anyMatch(e -> e.type().equals("bump")), "bumped");
      assertTrue(Math.abs(y[r][y[r].length - 1] - 3) > 0.01, "moved sideways");
    }
    assertArrayEquals(y[0], y[1], "same seed, same bumps");
  }

  @Test
  void startPoseNoiseIsSeededAndNoted() {
    World a = world(new Pose2d(1.0, 3, Rotation2d.kZero), b -> b.startPoseNoise(0.2, 5));
    World b2 = world(new Pose2d(1.0, 3, Rotation2d.kZero), b -> b.startPoseNoise(0.2, 5));
    assertEquals(a.drive().pose(), b2.drive().pose());
    assertTrue(a.drive().pose().getTranslation().getDistance(a.nominalStartPose().getTranslation()) > 1e-4);
    assertEquals(new Pose2d(1.0, 3, Rotation2d.kZero), a.nominalStartPose());
    assertTrue(a.bootNotes().get(0).startsWith("robot placed"), a.bootNotes().toString());
  }
}
