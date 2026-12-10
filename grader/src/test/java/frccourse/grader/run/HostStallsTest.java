package frccourse.grader.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import frccourse.grader.run.HostStalls.Gap;
import frccourse.grader.run.HostStalls.Source;
import frccourse.grader.run.HostStalls.Window;
import java.util.List;
import org.junit.jupiter.api.Test;

class HostStallsTest {
  static Gap physics(double fromS, double ms) {
    return new Gap(Source.PHYSICS, fromS, fromS + ms / 1000);
  }

  static Gap loop(double fromS, double ms) {
    return new Gap(Source.LOOP, fromS, fromS + ms / 1000);
  }

  @Test
  void thresholdIsSixtyMillisecondsOverEachThreadsPeriod() {
    assertFalse(physics(1, 60).overThreshold());
    assertTrue(physics(1, 61.5).overThreshold());
    assertFalse(loop(1, 79).overThreshold(), "a 20 ms loop that ran 59 ms late");
    assertTrue(loop(1, 81).overThreshold());
  }

  @Test
  void aPhysicsPauseIsAHostStallAndTheLoopGapIsItsDetail() {
    var run = new HostStalls.Run(
        List.of(physics(3.0, 25), physics(4.10, 312)),
        List.of(loop(4.09, 340), loop(6.0, 45)),
        List.of(), List.of(0.0));
    var st = run.stats(0, 10);
    assertTrue(st.hostStall());
    assertEquals(312, st.worstGapMs(), 1e-6);
    assertEquals(1, st.gapsOver());
    assertEquals(340, st.loopWorstGapMs(), 1e-6);
    assertEquals(1, st.loopGapsOver());
    assertEquals(1, st.stalls().size());
    assertEquals(4.10, st.stalls().get(0).fromS(), 1e-9);
  }

  @Test
  void aSlowRobotLoopAloneIsNeverAHostStall() {
    // the student's code blocks its own loop for 300 ms; the world kept ticking
    var run = new HostStalls.Run(List.of(physics(2, 3)), List.of(loop(2, 300), loop(5, 250)), List.of(), List.of(0.0));
    var st = run.stats(0, 10);
    assertFalse(st.hostStall());
    assertEquals(2, st.loopGapsOver());
    assertEquals(300, st.loopWorstGapMs(), 1e-6);
  }

  @Test
  void onlyTheChecksGradedWindowCounts() {
    var run = new HostStalls.Run(List.of(physics(8.0, 200)), List.of(), List.of(), List.of(0.0));
    assertTrue(run.stats(0, 10).hostStall());
    assertFalse(run.stats(1, 7.5).hostStall(), "the pause came after this check's window");
    assertTrue(run.stats(8.1, 9).hostStall(), "a gap overlapping the window's start counts");
    var boot = new HostStalls.Run(List.of(physics(-2.0, 400)), List.of(), List.of(), List.of(0.0));
    assertFalse(boot.stats(0, 10).hostStall(), "before enable isn't graded");
  }

  @Test
  void injectedStallsAreExplained() {
    // 1.2's stall scenario: the loop sleeps 100 ms every 2 s on purpose
    var injected = List.of(new Window(2.50, 2.60), new Window(4.50, 4.60), new Window(6.50, 6.60));
    var run = new HostStalls.Run(
        List.of(physics(4.52, 70)),                 // coincides with an injected stall: explained
        List.of(loop(2.49, 118), loop(4.49, 121), loop(6.49, 119)),
        injected, List.of(0.0));
    var st = run.stats(0, 10);
    assertFalse(st.hostStall());
    assertEquals(0, st.gapsOver());
    assertEquals(0, st.loopGapsOver());
    assertEquals(0, st.loopWorstGapMs(), 1e-9);
    assertTrue(run.explained(loop(2.49, 118)));
  }

  @Test
  void anUnexplainedPauseBetweenInjectedStallsStillCounts() {
    var injected = List.of(new Window(2.50, 2.60), new Window(4.50, 4.60));
    var run = new HostStalls.Run(List.of(physics(3.3, 150)), List.of(loop(2.49, 118), loop(3.29, 170)), injected,
        List.of(0.0));
    var st = run.stats(0, 10);
    assertTrue(st.hostStall());
    assertEquals(150, st.worstGapMs(), 1e-6);
    assertEquals(170, st.loopWorstGapMs(), 1e-6, "the injected 118 ms loop gap isn't counted");
    assertEquals(1, st.loopGapsOver());
  }

  @Test
  void theFirstLoopAfterEachEnableIsWarmUp() {
    var run = new HostStalls.Run(List.of(), List.of(loop(0.02, 230), loop(5.1, 200), loop(9.0, 150)), List.of(),
        List.of(0.0, 5.0));
    var st = run.stats(0, 10);
    assertEquals(150, st.loopWorstGapMs(), 1e-6);
    assertEquals(1, st.loopGapsOver());
    assertFalse(st.hostStall());
  }

  @Test
  void jsonIsRounded() {
    var run = new HostStalls.Run(List.of(physics(1.23456, 98.765)), List.of(), List.of(), List.of(0.0));
    var j = run.stats(0, 5).json();
    assertEquals(true, j.get("hostStall"));
    assertEquals(98.8, j.get("worstGapMs"));
    assertEquals(1, j.get("gapsOver"));
    assertEquals(List.of(List.of(1.235, 98.8, "physics")), j.get("stalls"));
  }

  @Test
  void aTalonTimingOutWhileTheRobotsOwnCodeHeldTheLoopIsTheCodes() {
    var g = new Gap(Source.PHOENIX, 3.10, 3.40, "Talon 51 mode NeutralOut");
    var run = new HostStalls.Run(List.of(), List.of(), List.of(g), List.of(), List.of(0.0));
    assertTrue(run.stats(0, 10).hostStall(), "on a starved machine: a host stall");
    run.withRobotBusy(List.of(new Window(3.0, 3.3)));
    assertFalse(run.stats(0, 10).hostStall(), "the robot's code held the loop (5.1's hotspot): its own");
    var physics = new HostStalls.Run(List.of(physics(3.05, 116)), List.of(), List.of(), List.of(0.0));
    assertTrue(physics.stats(0, 10).hostStall());
    physics.withRobotBusy(List.of(new Window(3.0, 3.3)));
    assertFalse(physics.stats(0, 10).hostStall(), "the physics thread waited on Phoenix behind the code's config apply");
  }

  @Test
  void aPhoenixStretchIsAHostStallUnlessExplained() {
    var g = new Gap(Source.PHOENIX, 3.0, 3.25, "Talon 11 mode DisabledOutput");
    var run = new HostStalls.Run(List.of(), List.of(), List.of(g), List.of(), List.of(0.0));
    var st = run.stats(0, 10);
    assertTrue(st.hostStall());
    assertEquals(0, st.gapsOver());
    assertEquals(1, st.phoenixGapsOver());
    assertEquals(250, st.phoenixWorstGapMs(), 1e-6);
    assertEquals(List.of(List.of(3.0, 250.0, "phoenix", "Talon 11 mode DisabledOutput")), st.json().get("stalls"));
    assertFalse(new Gap(Source.PHOENIX, 3.0, 3.075).overThreshold(), "75 ms: within a loop plus the threshold");
    // right after an enable, or overlapping an injected stall: explained
    var warm = new HostStalls.Run(List.of(), List.of(), List.of(new Gap(Source.PHOENIX, 0.1, 0.4)), List.of(),
        List.of(0.0));
    assertFalse(warm.stats(0, 10).hostStall());
    var inj = new HostStalls.Run(List.of(), List.of(), List.of(g), List.of(new Window(3.1, 3.2)), List.of(0.0));
    assertFalse(inj.stats(0, 10).hostStall());
  }
}
