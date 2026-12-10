package frccourse.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import frccourse.world.physics.ArmPhysics;
import frccourse.world.physics.LinearPhysics;
import frccourse.world.physics.Motor;
import frccourse.world.physics.WheelPhysics;
import org.junit.jupiter.api.Test;

class PhysicsTest {
  static final Motor KRAKEN = Motor.krakenX60();

  static ArmPhysics arm(double coulomb, double viscous, double bootDeg) {
    return new ArmPhysics(
        new ArmPhysics.Params(KRAKEN, 1, 60, 4.0, 0.22, 4.0 * 0.45 * 0.45 / 3, coulomb, viscous,
            Math.toRadians(-8), Math.toRadians(112)),
        Math.toRadians(bootDeg));
  }

  static double energy(ArmPhysics a) {
    var p = a.params();
    double pe = p.massKg() * ArmPhysics.G * p.comM() * Math.sin(a.angleRad());
    double ke = 0.5 * p.moiKgM2() * a.velocityRadPerSec() * a.velocityRadPerSec();
    return pe + ke;
  }

  @Test
  void frictionlessCoastingArmConservesEnergy() {
    ArmPhysics a = arm(0, 0, 80);
    double e0 = energy(a);
    double[] coast = {Double.NaN};
    for (int i = 0; i < 300; i++) { // 0.3 s: falls from 80° but doesn't reach the stop yet
      a.step(0.001, coast);
      assertTrue(a.angleRad() > Math.toRadians(-8) + 1e-6, "should not have reached the stop");
    }
    assertTrue(a.angleRad() < Math.toRadians(70), "it fell");
    assertEquals(e0, energy(a), Math.abs(e0) * 1e-3, "energy drift");
  }

  @Test
  void frictionAndDampingOnlyRemoveEnergy() {
    ArmPhysics a = arm(0.6, 0.15, 80);
    double prev = energy(a);
    double[] coast = {Double.NaN};
    for (int i = 0; i < 300; i++) {
      a.step(0.001, coast);
      double e = energy(a);
      assertTrue(e <= prev + 1e-9, "energy must not increase");
      prev = e;
    }
  }

  @Test
  void hardStopStallsTheMotorAndDrawsStallCurrent() {
    ArmPhysics a = arm(0.6, 0.15, 10);
    double[] v = {-4.0};
    for (int i = 0; i < 2000; i++) a.step(0.001, v);
    assertEquals(Math.toRadians(-8), a.angleRad(), 1e-9);
    assertEquals(0.0, a.velocityRadPerSec(), 1e-9);
    assertTrue(a.onHardStop());
    assertEquals(-4.0 / KRAKEN.resistanceOhms, a.statorAmps(0), 1e-6, "stall current = V/R");
    assertTrue(Math.abs(a.statorAmps(0)) > 100, "a 4 V stall is over 100 A");
  }

  @Test
  void upperStopHoldsAnArmPastVertical() {
    ArmPhysics a = arm(0.6, 0.15, 112);
    double[] coast = {Double.NaN};
    for (int i = 0; i < 1000; i++) a.step(0.001, coast);
    assertEquals(Math.toRadians(112), a.angleRad(), 1e-9, "gravity keeps it on the stowed stop");
  }

  @Test
  void obstacleActsLikeAStop() {
    ArmPhysics a = arm(0.6, 0.15, 112);
    a.setObstacleRad(Math.toRadians(60));
    double[] v = {-4.0};
    for (int i = 0; i < 2000; i++) a.step(0.001, v);
    assertEquals(Math.toRadians(60), a.angleRad(), 1e-9);
  }

  @Test
  void brakeFallsMuchSlowerThanCoast() {
    ArmPhysics brake = arm(0.6, 0.15, 60);
    ArmPhysics coast = arm(0.6, 0.15, 60);
    double[] zero = {0.0};
    double[] open = {Double.NaN};
    for (int i = 0; i < 1000; i++) {
      brake.step(0.001, zero);
      coast.step(0.001, open);
    }
    double brakeDrop = 60 - Math.toDegrees(brake.angleRad());
    double coastDrop = 60 - Math.toDegrees(coast.angleRad());
    assertTrue(brakeDrop < 10, "brake drop " + brakeDrop);
    assertTrue(coastDrop > 50, "coast drop " + coastDrop);
  }

  @Test
  void elevatorMotorsFightWhenNotOpposed() {
    var params = new LinearPhysics.Params(KRAKEN, 2, 9, 0.0225, 7.5, 12, 0, 0.66);
    LinearPhysics together = new LinearPhysics(params, 0.1);
    LinearPhysics fighting = new LinearPhysics(params, 0.1);
    double[] ok = {4, 4};
    double[] bad = {4, -4};
    for (int i = 0; i < 300; i++) {
      together.step(0.001, ok);
      fighting.step(0.001, bad);
    }
    assertTrue(together.positionM() > 0.2, "rises: " + together.positionM());
    assertTrue(fighting.positionM() <= 0.1 + 1e-9, "doesn't rise: " + fighting.positionM());
    assertTrue(Math.abs(fighting.statorAmps(0)) > 100 && Math.abs(fighting.statorAmps(1)) > 100,
        "both draw stall current");
  }

  @Test
  void flywheelLosesEnergyPerShot() {
    WheelPhysics w = new WheelPhysics(new WheelPhysics.Params(KRAKEN, 2, 1, 0.0032, 0.05, 0.00005));
    double[] v = {10, 10};
    for (int i = 0; i < 3000; i++) w.step(0.001, v);
    double before = w.velocityRadPerSec();
    w.loseEnergy(0.12);
    assertEquals(before * Math.sqrt(0.88), w.velocityRadPerSec(), 1e-9);
  }

  @Test
  void queuedEnergyLossAppliesOnTheNextStep() {
    WheelPhysics w = new WheelPhysics(new WheelPhysics.Params(KRAKEN, 2, 1, 0.0032, 0.05, 0.00005));
    double[] v = {10, 10};
    for (int i = 0; i < 3000; i++) w.step(0.001, v);
    double steady = w.velocityRadPerSec();
    w.loseEnergyFromAnyThread(0.12);
    assertEquals(steady, w.velocityRadPerSec(), 1e-12, "nothing changes before the next step");
    w.step(0.000001, v);
    assertEquals(steady * Math.sqrt(0.88), w.velocityRadPerSec(), 1e-3);
    w.step(0.000001, v);
    assertTrue(w.velocityRadPerSec() < steady * 0.95, "applied once, not undone");
  }
}
