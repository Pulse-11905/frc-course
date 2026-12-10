package frc.robot;

import edu.wpi.first.wpilibj.RobotBase;

/**
 * The runtime mode AdvantageKit uses, and the tuning switch. On a roboRIO the mode is always REAL.
 * In simulation it is {@link #simMode}: SIM (the course world moves the robot) or REPLAY (re-run a
 * log through your code).
 *
 * <p>Given by the course (since chapter 1.3; chapter 1.5 added {@link #tuningMode}). The one line
 * you change is {@link #tuningMode}: {@code true} while you tune, {@code false} in every PR (the
 * grader checks it). Simulation runs SIM unless the program is started with {@code
 * -Dcourse.simMode=REPLAY}, which is what the course's replay scenario does.
 */
public final class Constants {
  private Constants() {}

  public static final Mode simMode = Mode.valueOf(System.getProperty("course.simMode", "SIM"));
  public static final Mode currentMode = RobotBase.isReal() ? Mode.REAL : simMode;

  /**
   * Chapter 1.5: when true, every {@code LoggedTunableNumber} can be changed live from
   * NetworkTables (AdvantageScope's tuning mode, or a dashboard) under {@code /Tuning/...}. When
   * false they're constants. Leave it false on a robot at an event, and in every PR.
   */
  public static final boolean tuningMode = false;

  public enum Mode {
    /** Running on a real robot. */
    REAL,
    /** Running the course world simulator. */
    SIM,
    /** Replaying a log file. */
    REPLAY
  }
}
