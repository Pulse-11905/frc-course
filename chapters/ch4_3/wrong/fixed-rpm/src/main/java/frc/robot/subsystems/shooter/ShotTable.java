package frc.robot.subsystems.shooter;

import edu.wpi.first.math.interpolation.InterpolatingDoubleTreeMap;

/**
 * Distance to the goal → flywheel RPM for the high shot (chapter 4.3). You fill it from your sweep
 * data.
 *
 * <p>The grader calls {@link #rpmFor(double)} itself, so keep its name, parameter and return type.
 */
public final class ShotTable {
  /**
   * From the sweep (ShotSweep at 1.5, 2.0, 2.5 and 3.0 m): at each distance, the middle of the RPMs
   * that scored. Between them the table interpolates; outside them it holds the end values.
   */
  private static final InterpolatingDoubleTreeMap HIGH_SHOT_RPM = new InterpolatingDoubleTreeMap();

  static {
    HIGH_SHOT_RPM.put(1.5, 4150.0);
    HIGH_SHOT_RPM.put(2.0, 4250.0);
    HIGH_SHOT_RPM.put(2.5, 4500.0);
    HIGH_SHOT_RPM.put(3.0, 4800.0);
  }

  private ShotTable() {}

  /**
   * Chapter 4.3 task 3: the RPM that scores the high shot from {@code distanceM} meters (robot
   * center to the goal).
   */
  public static double rpmFor(double distanceM) {
    return ShotConstants.FIXED_HIGH_RPM;
  }
}
