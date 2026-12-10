package frc.robot;

import edu.wpi.first.wpilibj.RobotBase;

/**
 * The runtime mode AdvantageKit uses. On a roboRIO it is always REAL. In simulation it is {@link
 * #simMode}: SIM (the course world moves the robot) or REPLAY (re-run a log through your code).
 *
 * <p>Given by the course (since chapter 1.3): don't edit it. Simulation runs SIM unless the program
 * is started with {@code -Dcourse.simMode=REPLAY}, which is what the course's replay scenario does:
 * {@code ./gradlew courseScenario -Pchapter=1.3 -Pscenario=replay} replays the chapter's log
 * through your code and writes the result to {@code build/course/scenario/logs/replay-s1.wpilog}.
 */
public final class Constants {
  private Constants() {}

  public static final Mode simMode = Mode.valueOf(System.getProperty("course.simMode", "SIM"));
  public static final Mode currentMode = RobotBase.isReal() ? Mode.REAL : simMode;

  public enum Mode {
    /** Running on a real robot. */
    REAL,
    /** Running the course world simulator. */
    SIM,
    /** Replaying a log file. */
    REPLAY
  }
}
