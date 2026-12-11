package frccourse.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import frccourse.world.io.SteppedTalon;
import frccourse.world.pieces.GamePieces;
import frccourse.world.pieces.ShotModel;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SteppedWorldTest {
  static World stepped(long seed, boolean randomBoot) {
    return World.builder()
        .mode(World.Mode.STEPPED)
        .seed(seed)
        .randomBoot(randomBoot)
        .enabled(() -> true)
        .recordSeconds(5, 1)
        .build();
  }

  /** The arm on Motion Magic to 45°, the way a correct student config would set it up. */
  static void configureArm(SteppedTalon t) {
    var c = new SteppedTalon.Config();
    c.sensorToMechanismRatio = 60;
    c.invertedClockwisePositive = true;
    c.brake = true;
    c.statorCurrentLimitAmps = 40;
    c.motionMagicCruiseRps = 0.5;
    c.motionMagicAccelRpss = 2;
    c.slots[0].kP = 60;
    c.slots[0].kD = 2;
    c.slots[0].kG = 0.35;
    c.slots[0].kV = 7.2;
    c.slots[0].gravity = SteppedTalon.Gravity.ARM_COSINE;
    t.applyConfig(c);
    t.setSensorPosition(112.0 / 360);
    t.setMotionMagic(45.0 / 360, 0, 0);
  }

  static double[] armTrace(World w) {
    TruthLog t = w.truth();
    int c = t.col("Arm/AngleDegrees");
    double[] out = new double[t.size()];
    for (int i = 0; i < out.length; i++) out[i] = t.get(i, c);
    return out;
  }

  @Test
  void steppedModeIsBitIdenticalForTheSameSeed() {
    double[][] runs = new double[2][];
    for (int r = 0; r < 2; r++) {
      World w = stepped(1234, true);
      configureArm(w.steppedDevices().talon(21));
      for (int k = 0; k < 150; k++) w.step(0.02);
      runs[r] = armTrace(w);
    }
    assertTrue(runs[0].length == 3000, "1 ms rows: " + runs[0].length);
    assertTrue(Arrays.equals(runs[0], runs[1]), "same seed, same inputs => identical truth");
  }

  @Test
  void differentSeedsBootDifferently() {
    World a = stepped(1, true);
    World b = stepped(2, true);
    assertNotEquals(a.arm().angleDeg(), b.arm().angleDeg());
    assertTrue(a.bootNotes().get(0).startsWith("arm booted at"));
  }

  @Test
  void steppedMotionMagicReachesItsTarget() {
    World w = stepped(1, false);
    SteppedTalon t = w.steppedDevices().talon(21);
    configureArm(t);
    for (int k = 0; k < 150; k++) w.step(0.02);
    assertEquals(45.0, w.arm().angleDeg(), 1.0);
    assertEquals(45.0 / 360, t.positionRot(), 1.0 / 360);
  }

  @Test
  void steppedCurrentLimitCapsAStall() {
    World w = stepped(1, false);
    SteppedTalon t = w.steppedDevices().talon(21);
    var c = new SteppedTalon.Config();
    c.sensorToMechanismRatio = 60;
    c.invertedClockwisePositive = true;
    c.statorCurrentLimitAmps = 40;
    t.applyConfig(c);
    t.setVoltage(6); // up, into the stowed stop it already rests on
    for (int k = 0; k < 50; k++) w.step(0.02);
    double amps = w.truth().at("Arm/StatorCurrentAmps", w.timeUs());
    // Both the stepped Talon firmware model and the 2027 stepped world's physics use the non-FOC
    // (trapezoidal) Kraken X60 constants, matching Phoenix 6 26.70 for core (non-Pro) requests.
    assertEquals(40.0, Math.abs(amps), 0.5);
  }

  @Test
  void uninvertedArmMotorMovesTheWrongWay() {
    World w = stepped(1, false);
    w.apply(new Fault.ArmJam(Double.NaN)); // no-op fault, just an event
    SteppedTalon t = w.steppedDevices().talon(21);
    t.setVoltage(4); // "up" for code that forgot the inversion
    for (int k = 0; k < 50; k++) w.step(0.02);
    assertTrue(w.arm().angleDeg() < 0, "went down instead: " + w.arm().angleDeg());
  }

  @Test
  void opposedFollowerHelpsTheLeader() {
    World w = stepped(1, false);
    var leader = w.steppedDevices().talon(31);
    var follower = w.steppedDevices().talon(32);
    follower.follow(31, true);
    leader.setVoltage(6);
    for (int k = 0; k < 25; k++) w.step(0.02);
    assertTrue(w.elevator().heightM() > 0.15, "rose " + w.elevator().heightM());
  }

  @Test
  void jammedElevatorStaysPutWhileItsMotorsSpin() {
    World w = stepped(1, false);
    var leader = w.steppedDevices().talon(31);
    var follower = w.steppedDevices().talon(32);
    follower.follow(31, true);
    leader.setVoltage(4);
    for (int k = 0; k < 10; k++) w.step(0.02);
    double h = w.elevator().heightM();
    w.elevator().setJammed(true);
    double rotor = leader.rotorPositionRot();
    leader.setVoltage(-1.5); // a homing push: the carriage can't move, the motors spin
    for (int k = 0; k < 50; k++) w.step(0.02);
    assertEquals(h, w.elevator().heightM(), 1e-9, "the carriage is stuck");
    assertTrue(leader.rotorPositionRot() < rotor - 10, "the rotor keeps turning: " + leader.rotorPositionRot());
    assertTrue(leader.velocityRps() < -0.1, "and reads a velocity: " + leader.velocityRps());
    w.elevator().setJammed(false);
    leader.setVoltage(4);
    for (int k = 0; k < 10; k++) w.step(0.02);
    assertTrue(w.elevator().heightM() > h + 0.02, "free again: " + w.elevator().heightM());
  }

  @Test
  void ballIsPickedUpHeldAndShot() {
    World w = stepped(5, false);
    var d = w.steppedDevices();
    d.talon(21).setVoltage(4); // uninverted = down: deploy
    for (int k = 0; k < 50; k++) w.step(0.02);
    d.talon(23).setVoltage(8); // intake roller
    for (int k = 0; k < 50; k++) w.step(0.02);
    assertEquals(GamePieces.State.HELD, w.pieces().state());
    assertTrue(d.rangeById(42).distanceM() < 0.1, "CANrange sees the ball");
    d.talon(23).setVoltage(0);
    // spin the flywheel to the low-shot speed, then feed
    d.talon(52).follow(51, true);
    var sh = d.talon(51);
    var c = new SteppedTalon.Config();
    c.slots[0].kV = 12.0 / 100 * 1.0;
    c.slots[0].kP = 0.5;
    sh.applyConfig(c);
    sh.setVelocity(3200 / 60.0, 0, 0);
    for (int k = 0; k < 150; k++) w.step(0.02);
    double rpm = w.shooter().velocityRps() * 60;
    assertEquals(3200, rpm, 80);
    d.talon(41).setVoltage(6);
    for (int k = 0; k < 25; k++) w.step(0.02);
    assertEquals(1, w.pieces().shots());
    var shot = w.truth().events().stream().filter(e -> e.type().equals("shot")).findFirst().orElseThrow();
    assertTrue(shot.detail().startsWith("low") || shot.detail().startsWith("miss"), shot.detail());
    assertTrue(w.shooter().velocityRps() * 60 < rpm, "RPM dipped");
  }

  @Test
  void nominalShotsScore() {
    ShotModel m = new ShotModel(55, 0.0508, 1.2, 2.1);
    assertEquals(ShotModel.Result.LOW, m.shoot(3200 / 60.0, 0.20, ShotModel.NOMINAL_DISTANCE_M, 0).result());
    assertEquals(ShotModel.Result.HIGH, m.shoot(4200 / 60.0, 0.60, ShotModel.NOMINAL_DISTANCE_M, 0).result());
    double dipped = 3200 / 60.0 * Math.sqrt(0.88);
    assertEquals(ShotModel.Result.MISS_SHORT, m.shoot(dipped, 0.20, ShotModel.NOMINAL_DISTANCE_M, 0).result());
  }

  @Test
  void collisionsAreLoggedWhenEnabled() {
    World w = World.builder().mode(World.Mode.STEPPED).collisions(true).enabled(() -> true).recordSeconds(3, 1).build();
    assertEquals(0.25, w.elevator().heightM(), 1e-9, "carriage rests on the stowed arm");
    var d = w.steppedDevices();
    d.talon(32).follow(31, true);
    d.talon(31).setVoltage(-3); // drive the elevator down into the stowed arm
    for (int k = 0; k < 50; k++) w.step(0.02);
    assertTrue(w.truth().events().stream().anyMatch(e -> e.type().equals("collision")));
    assertTrue(w.elevator().heightM() >= 0.25 - 1e-9);
  }

  @Test
  void statorCurrentSignAndBrakeCurrentAreReported() {
    World w = stepped(1, false);
    SteppedTalon t = w.steppedDevices().talon(21);
    var c = new SteppedTalon.Config();
    c.sensorToMechanismRatio = 60;
    c.invertedClockwisePositive = true;
    c.brake = true;
    t.applyConfig(c);
    // Drive the inverted arm down (-4 V in user frame): right after start, user-frame stator current is negative
    t.setVoltage(-4);
    for (int k = 0; k < 2; k++) w.step(0.02);
    assertTrue(t.statorCurrentAmps() < -1.0, "expected negative user-frame current while accelerating down, got " + t.statorCurrentAmps());
    // Let it build downward speed, then switch to brake neutral (0 V): back-EMF must drive non-zero positive braking current
    for (int k = 0; k < 12; k++) w.step(0.02);
    t.setNeutral();
    w.step(0.002);
    assertTrue(t.statorCurrentAmps() > 1.0, "expected positive braking current against downward motion, got " + t.statorCurrentAmps());
  }
}
