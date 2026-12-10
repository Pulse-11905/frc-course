package frc.robot;

import edu.wpi.first.hal.HAL;
import edu.wpi.first.wpilibj.Timer;
import edu.wpi.first.wpilibj.simulation.SimHooks;

/**
 * Simulated time for unit tests (chapter 2.3). Given by the course: don't edit it.
 *
 * <p>WPILib's simulation can pause its clock and move it forward by exactly the time you ask, so a
 * test that "waits 3 seconds" takes microseconds and gives the same result every run. Everything
 * that reads the robot's clock ({@link Timer}, {@code Debouncer}) sees the simulated time.
 *
 * <pre>
 * &#64;BeforeEach void setUp() { SimTime.start(); }
 * &#64;AfterEach void tearDown() { SimTime.stop(); }
 * ...
 * SimTime.loops(10, tracker::update);   // ten robot loops (0.2 s), calling update() in each
 * </pre>
 */
public final class SimTime {
  /** One robot loop (seconds). */
  public static final double LOOP_S = 0.02;

  private SimTime() {}

  /** Start the simulation with the clock paused at 1 s (call it first, in {@code @BeforeEach}). */
  public static void start() {
    HAL.initialize(500, 0);
    SimHooks.pauseTiming();
    SimHooks.restartTiming();
    SimHooks.stepTiming(1.0);
  }

  /** Let the clock run normally again (call it in {@code @AfterEach}). */
  public static void stop() {
    SimHooks.resumeTiming();
  }

  /** Move the clock forward by {@code seconds}, without running anything. */
  public static void advance(double seconds) {
    SimHooks.stepTiming(seconds);
  }

  /** Run {@code n} robot loops: move the clock one loop forward, then call {@code eachLoop}. */
  public static void loops(int n, Runnable eachLoop) {
    for (int i = 0; i < n; i++) {
      SimHooks.stepTiming(LOOP_S);
      eachLoop.run();
    }
  }

  /** Run robot loops for {@code seconds} (rounded to whole loops), calling {@code eachLoop}. */
  public static void run(double seconds, Runnable eachLoop) {
    loops((int) Math.round(seconds / LOOP_S), eachLoop);
  }

  /** The robot's clock now (seconds). */
  public static double now() {
    return Timer.getFPGATimestamp();
  }
}
