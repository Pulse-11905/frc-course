package frc.robot.subsystems.shooter;

/**
 * The shooter on the course robot (robot-spec.yml {@code shooter} and {@code
 * superstructure.shots}). Given by the course; Phase2SpecTest checks these numbers against the
 * spec.
 */
public final class ShooterConstants {
  private ShooterConstants() {}

  /** CAN IDs: the leader, and the follower mounted facing the other way (opposed). */
  public static final int LEADER_ID = 51;

  public static final int FOLLOWER_ID = 52;

  /** Motor (rotor) rotations per flywheel rotation. */
  public static final double GEAR_RATIO = 1.0;

  /** The two shots: flywheel speed in rotations per minute (rpm). */
  public static final double LOW_RPM = 3200.0;

  public static final double HIGH_RPM = 4200.0;

  /**
   * Open loop: volts per flywheel rotation per second. 12 V over the Kraken's free speed (5800 rpm
   * = 96.7 rot/s). Two motors share the load, so a steady flywheel needs little more than this.
   */
  public static final double OPEN_LOOP_VOLTS_PER_RPS = 12.0 / (5800.0 / 60.0);

  /** Open loop: the volts it takes to overcome the flywheel's friction. */
  public static final double OPEN_LOOP_FRICTION_VOLTS = 0.03;

  /** {@code atSpeed()} is true within this many rpm of the goal. */
  public static final double AT_SPEED_TOLERANCE_RPM = 100.0;

  /** Stator current limit for each motor. */
  public static final double STATOR_LIMIT_AMPS = 80.0;
}
