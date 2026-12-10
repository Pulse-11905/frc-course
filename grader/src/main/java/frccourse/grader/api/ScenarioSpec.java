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
  private String replayLog;
  private boolean allowSlowLoop;
  private final java.util.Map<String, String> properties = new java.util.LinkedHashMap<>();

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

  /**
   * Replay mode: run the robot program in AdvantageKit REPLAY on a log instead of a simulation
   * (deterministic, no world; check kind {@code stepped}). {@code logPath} is relative to the
   * chapter's folder ({@code chapters/<folder>/}), e.g. {@code "materials/replay/arm.wpilog"}: the
   * grader always replays its own copy. The robot must honour {@code -Dcourse.simMode=REPLAY}
   * (chapter 1.3's {@code Constants}). AdvantageKit writes the replayed log; metrics read it as
   * {@link RunContext#log()} and the original as {@link RunContext#sourceLog()}. No script.
   */
  public ScenarioSpec replay(String logPath) {
    replayLog = logPath;
    return this;
  }

  /**
   * Real time: the robot loop is slow on purpose in this scenario (e.g. planted hotspots), so a
   * slow loop doesn't mean the grading machine was overloaded (no "starved" reruns).
   */
  public ScenarioSpec allowSlowLoop() {
    allowSlowLoop = true;
    return this;
  }

  public boolean slowLoopAllowed() {
    return allowSlowLoop;
  }

  /** A Java system property for the robot program, set before it is constructed. */
  public ScenarioSpec property(String key, String value) {
    properties.put(key, value);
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

  /** The log to replay (relative to the chapter folder), or null for a simulation. */
  public String replayLog() {
    return replayLog;
  }

  public java.util.Map<String, String> properties() {
    return properties;
  }
}
