package frccourse.grader.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import frccourse.grader.run.CommandWatch.Sample;
import org.junit.jupiter.api.Test;

class CommandWatchTest {
  /** Robot enabled for a while, VoltageOut 6 V, the device enabled and applying it. */
  static Sample ok(double t) {
    return new Sample(t, true, t, "VoltageOut", 6.0, true, "VoltageOut", 6.0, 12.0, false, false);
  }

  static Sample with(Sample s, String deviceMode, boolean deviceEnabled, double applied) {
    return new Sample(s.tS(), s.robotEnabled(), s.sinceEnableS(), s.command(), s.commandOutput(), deviceEnabled,
        deviceMode, applied, s.busVolts(), s.limitActive(), s.faulted());
  }

  @Test
  void aDeviceDoingWhatItWasToldIsFine() {
    assertNull(CommandWatch.mismatch(ok(2), null));
    // a voltage ramp moves: not frozen
    var ramp = with(ok(2), "VoltageOut", true, 2.0);
    assertEquals("output frozen", CommandWatch.mismatch(ramp, null));
    assertNull(CommandWatch.mismatch(ramp, 1.5), "it moved 0.5 V since the mismatch began");
  }

  @Test
  void disabledNeutralAndFrozenAreMismatches() {
    assertEquals("disabled", CommandWatch.mismatch(with(ok(2), "DisabledOutput", false, 0), null));
    assertEquals("mode NeutralOut", CommandWatch.mismatch(with(ok(2), "NeutralOut", true, 0), null));
    assertEquals("output frozen", CommandWatch.mismatch(with(ok(2), "VoltageOut", true, 0.8), 0.8));
    // a duty-cycle command is compared in volts
    var duty = new Sample(2, true, 2, "DutyCycleOut", 0.5, true, "DutyCycleOut", 0.0, 12.0, false, false);
    assertEquals("output frozen", CommandWatch.mismatch(duty, 0.0));
  }

  @Test
  void whatTheRobotOrTheScenarioExplainsIsNot() {
    var stuck = with(ok(2), "VoltageOut", true, 0.8);
    // a current or soft limit holds the output: the robot's own configuration
    assertNull(CommandWatch.mismatch(new Sample(2, true, 2, "VoltageOut", 6, true, "VoltageOut", 0.8, 12, true, false), 0.8));
    // the world unplugged the motor (an injected fault)
    assertNull(CommandWatch.mismatch(new Sample(2, true, 2, "VoltageOut", 6, false, "DisabledOutput", 0, 12, false, true), null));
    // robot disabled, or just enabled
    assertNull(CommandWatch.mismatch(new Sample(2, false, 0, "VoltageOut", 6, false, "DisabledOutput", 0, 12, false, false), null));
    assertNull(CommandWatch.mismatch(new Sample(2, true, 0.3, "VoltageOut", 6, false, "DisabledOutput", 0, 12, false, false), null));
    // the robot asked for neutral, or ~0 V
    assertNull(CommandWatch.mismatch(new Sample(2, true, 2, "NeutralOut", Double.NaN, true, "NeutralOut", 0, 12, false, false), null));
    assertNull(CommandWatch.mismatch(new Sample(2, true, 2, "VoltageOut", 0.2, true, "NeutralOut", 0, 12, false, false), null));
    // a closed-loop request is only checked for disabled / neutral
    assertNull(CommandWatch.mismatch(new Sample(2, true, 2, "MotionMagicVoltage", 0, true, "MotionMagicVoltage", 0.0, 12, false, false), 0.0));
    assertEquals("disabled", CommandWatch.mismatch(
        new Sample(2, true, 2, "MotionMagicVoltage", 0, false, "DisabledOutput", 0.0, 12, false, false), null));
    assertEquals("output frozen", CommandWatch.mismatch(stuck, null));
  }

  @Test
  void consecutiveMismatchesMakeOneStretchPerDevice() {
    CommandWatch w = new CommandWatch(10);
    for (int i = 0; i < 100; i++) {
      double t = 1 + i * 0.01;
      boolean starved = t >= 1.30 && t < 1.55; // Phoenix's threads didn't run for 250 ms
      w.sample(11, starved ? with(ok(t), "DisabledOutput", false, 0) : ok(t));
      w.sample(12, ok(t));
    }
    var gaps = w.gaps();
    assertEquals(1, gaps.size());
    var g = gaps.get(0);
    assertEquals(HostStalls.Source.PHOENIX, g.source());
    assertEquals(1.30, g.fromS(), 1e-9);
    assertEquals(1.55, g.toS(), 1e-9);
    assertTrue(g.overThreshold());
    assertEquals("Talon 11 disabled", g.detail());
  }

  @Test
  void aStaleStatusIsAFrozenFirmwareEvenOnAClosedLoopRequest() {
    var fresh = new Sample(2, true, 2, "MotionMagicVoltage", 0, true, "MotionMagicVoltage", 1.2, 12, false, false, 0.012);
    assertNull(CommandWatch.mismatch(fresh, null));
    var stale = new Sample(2, true, 2, "MotionMagicVoltage", 0, true, "MotionMagicVoltage", 1.2, 12, false, false, 0.09);
    assertEquals("status stale", CommandWatch.mismatch(stale, null));
    // the stretch starts at the last frame, not at the first sample that noticed
    CommandWatch w = new CommandWatch(10);
    w.sample(3, new Sample(2.00, true, 2, "MotionMagicVoltage", 0, true, "MotionMagicVoltage", 1.2, 12, false, false, 0.07));
    w.sample(3, new Sample(2.25, true, 2, "MotionMagicVoltage", 0, true, "MotionMagicVoltage", 1.2, 12, false, false, 0.30));
    w.sample(3, new Sample(2.26, true, 2, "MotionMagicVoltage", 0, true, "MotionMagicVoltage", 1.2, 12, false, false, 0.01));
    var g = w.gaps().get(0);
    assertEquals(1.93, g.fromS(), 1e-9);
    assertEquals(2.26, g.toS(), 1e-9);
    assertTrue(g.overThreshold());
    // a neutral request isn't watched
    assertNull(CommandWatch.mismatch(new Sample(2, true, 2, "NeutralOut", 0, true, "NeutralOut", 0, 12, false, false, 0.5), null));
  }

  @Test
  void aClosedLoopTargetThatNeverArrivedIsAMismatch() {
    // the robot asks 80 rot/s; the device, in a frame newer than that change, still holds 0
    var lost = new Sample(2, true, 2, "VelocityVoltage", Double.NaN, true, "VelocityVoltage", 0.4, 12, false, false,
        0.01, 80.0, 0.0, true);
    assertEquals("reference not delivered", CommandWatch.mismatch(lost, null));
    // the same before a frame newer than the change came: not judged yet
    var early = new Sample(2, true, 2, "VelocityVoltage", Double.NaN, true, "VelocityVoltage", 0.4, 12, false, false,
        0.01, 80.0, 0.0, false);
    assertNull(CommandWatch.mismatch(early, null));
    // delivered (within 2 %)
    var ok = new Sample(2, true, 2, "VelocityVoltage", Double.NaN, true, "VelocityVoltage", 9.0, 12, false, false,
        0.01, 80.0, 79.5, true);
    assertNull(CommandWatch.mismatch(ok, null));
  }

  @Test
  void anOpenStretchEndsAtItsLastSample() {
    CommandWatch w = new CommandWatch(10);
    w.sample(5, ok(1.0));
    w.sample(5, with(ok(1.01), "NeutralOut", true, 0));
    w.sample(5, with(ok(1.20), "NeutralOut", true, 0));
    var g = w.gaps().get(0);
    assertEquals(1.01, g.fromS(), 1e-9);
    assertEquals(1.20, g.toS(), 1e-9);
  }
}
