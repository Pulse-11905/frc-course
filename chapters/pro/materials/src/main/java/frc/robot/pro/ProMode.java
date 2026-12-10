package frc.robot.pro;

import edu.wpi.first.wpilibj.RobotBase;

/**
 * The optional Phoenix Pro chapter's switch: true when this program should use Phoenix Pro features
 * (a fused CANcoder, FOC). Given by the course.
 *
 * <p>Phoenix's simulation turns Pro on for free, but a real robot needs a Pro license on each
 * device. So Pro is off unless:
 *
 * <ul>
 *   <li>the course grader runs the Pro chapter's scenarios (they start the program with {@code
 *       -Dcourse.pro=true}); every core chapter is graded with it off, or
 *   <li>on a real robot, your team has licensed the arm's Talon and CANcoder and sets {@link
 *       #LICENSED_ROBOT} to true.
 * </ul>
 *
 * Keep Pro code in this package ({@code frc.robot.pro}): the core chapters' Pro-feature check skips
 * it, because it only runs when {@link #enabled()} is true.
 */
public final class ProMode {
  private ProMode() {}

  /** Set to true only if the robot's arm Talon and CANcoder have Phoenix Pro licenses. */
  public static final boolean LICENSED_ROBOT = false;

  public static boolean enabled() {
    return RobotBase.isReal() ? LICENSED_ROBOT : Boolean.getBoolean("course.pro");
  }
}
