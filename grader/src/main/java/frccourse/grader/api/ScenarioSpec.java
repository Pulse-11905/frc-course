package frccourse.grader.api;

import frccourse.world.World;
import java.util.function.Consumer;

/**
 * How one scenario runs: the execution mode, the world features it enables (only what the course
 * has taught so far), and the driver-station script.
 */
public final class ScenarioSpec {
  private World.Mode mode = World.Mode.REALTIME;
  private Consumer<World.Builder> world = b -> {};
  private Consumer<DsScript> script = ds -> {};
  private String instrumentPackage;
  private String motorIOInterface;
  private double timeoutS = 90;
  private String robotClass = "frc.robot.Robot";

  /** Phoenix 6 sim with the Talon's onboard control; physics on its own 1 ms thread. */
  public ScenarioSpec realtime() {
    mode = World.Mode.REALTIME;
    return this;
  }

  /**
   * Deterministic: WPILib simulated time, mechanisms on fake MotorIOs (the robot must build its
   * mechanisms from {@code CourseHooks.motorIOFactory}; see {@link #motorIO(String)}).
   */
  public ScenarioSpec stepped() {
    mode = World.Mode.STEPPED;
    return this;
  }

  /** World features, e.g. {@code w -> w.randomBoot(true).collisions(true)}. Seed is set for you. */
  public ScenarioSpec world(Consumer<World.Builder> configure) {
    world = configure;
    return this;
  }

  public ScenarioSpec script(Consumer<DsScript> s) {
    script = s;
    return this;
  }

  /**
   * Count Phoenix status-signal refreshes made by code in this package (e.g. {@code
   * "frc.robot.subsystems.arm"}), per robot loop: {@link RunContext#loops()}.
   */
  public ScenarioSpec countRefreshesFrom(String packagePrefix) {
    instrumentPackage = packagePrefix;
    return this;
  }

  /** Stepped mode: the student-side MotorIO interface to fake (default frc.robot.util.MotorIO). */
  public ScenarioSpec motorIO(String interfaceName) {
    motorIOInterface = interfaceName;
    return this;
  }

  /** Hard limit for the whole scenario JVM (default 90 s). */
  public ScenarioSpec timeoutS(double s) {
    timeoutS = s;
    return this;
  }

  public ScenarioSpec robotClass(String fqcn) {
    robotClass = fqcn;
    return this;
  }

  public World.Mode mode() {
    return mode;
  }

  public Consumer<World.Builder> worldConfig() {
    return world;
  }

  public DsScript buildScript() {
    DsScript ds = new DsScript();
    script.accept(ds);
    return ds;
  }

  public String instrumentPackage() {
    return instrumentPackage;
  }

  public String motorIOInterface() {
    return motorIOInterface == null ? "frc.robot.util.MotorIO" : motorIOInterface;
  }

  public double timeoutS() {
    return timeoutS;
  }

  public String robotClass() {
    return robotClass;
  }
}
