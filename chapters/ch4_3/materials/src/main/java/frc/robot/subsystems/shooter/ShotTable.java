package frc.robot.subsystems.shooter;

/**
 * Distance to the goal → flywheel RPM for the high shot (chapter 4.3). You fill it from your sweep
 * data.
 *
 * <p>The grader calls {@link #rpmFor(double)} itself, so keep its name, parameter and return type.
 */
public final class ShotTable {
  private ShotTable() {}

  /**
   * Chapter 4.3 task 3: the RPM that scores the high shot from {@code distanceM} meters (robot
   * center to the goal).
   */
  public static double rpmFor(double distanceM) {
    return ShotConstants.FIXED_HIGH_RPM; // TODO: a table fitted from your sweep
  }
}
