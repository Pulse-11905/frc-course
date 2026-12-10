package frc.robot.subsystems.shooter;

/**
 * The shooter's flywheel on the course robot (robot-spec.yml {@code shooter}). Given by the course;
 * FlywheelSpecTest checks these numbers against the spec.
 */
public final class FlywheelConstants {
  private FlywheelConstants() {}

  /** CAN IDs: the leader, and the follower mounted facing the other way (opposed). */
  public static final int LEADER_ID = 51;

  public static final int FOLLOWER_ID = 52;

  /** Motor rotations per flywheel rotation (direct drive). */
  public static final double GEAR_RATIO = 1.0;

  /** "At speed" for a shot: within this fraction of the goal. */
  public static final double AT_SPEED_FRACTION = 0.03;
}
