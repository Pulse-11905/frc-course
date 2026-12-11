package frc.robot.subsystems.shooter;

import edu.wpi.first.math.geometry.Translation2d;

/**
 * The goal and the shot sweep (chapter 4.3). Given by the course: don't edit it.
 *
 * <p>The course field's goal is on the x = 0 wall at y = 3 m (robot-spec {@code field.goal}); the
 * high goal is 2.1 m up. The shooter fires out of the robot's front, so the robot aims by turning
 * its front toward the goal.
 */
public final class ShotConstants {
  /** The goal's center on the field (m). */
  public static final Translation2d GOAL = new Translation2d(0.0, 3.0);

  /** The RPM the shooter used until now: right from 1.22 m, the spec's high shot. */
  public static final double FIXED_HIGH_RPM = 4200.0;

  /** The sweep: from this RPM ... */
  public static final double SWEEP_START_RPM = 3800.0;

  /** ... in steps of this ... */
  public static final double SWEEP_STEP_RPM = 100.0;

  /** ... this many shots. */
  public static final int SWEEP_SHOTS = 13;

  private ShotConstants() {}
}
