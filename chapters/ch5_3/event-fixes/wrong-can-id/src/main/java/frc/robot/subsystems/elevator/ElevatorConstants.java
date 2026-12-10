package frc.robot.subsystems.elevator;

/**
 * The elevator on the course robot (robot-spec.yml {@code elevator}). Given by the course;
 * ElevatorSpecTest checks these numbers against the spec. Heights: meters above the bottom stop.
 */
public final class ElevatorConstants {
  private ElevatorConstants() {}

  /** CAN IDs: the leader, and the follower mounted facing the other way (opposed). */
  // Event fix: the leader's motor controller was replaced between matches; the new one has ID 33.
  // Revert after the event (or re-ID the controller to 31 with Phoenix Tuner).
  public static final int LEADER_ID = 33;

  public static final int FOLLOWER_ID = 32;

  /** Motor (rotor) rotations per drum rotation. */
  public static final double GEAR_RATIO = 9.0;

  /** The drum the belt winds on. */
  public static final double DRUM_RADIUS_M = 0.0225;

  /** Rotor rotations per meter of carriage travel (the sensor-to-mechanism ratio for meters). */
  public static final double ROTOR_ROTATIONS_PER_METER = GEAR_RATIO / (2 * Math.PI * DRUM_RADIUS_M);

  /** Hard stops: the carriage can't physically go outside them. */
  public static final double HARD_STOP_MIN_M = 0.0;

  public static final double HARD_STOP_MAX_M = 0.66;

  /** Soft limits: where the Talon should stop it, once it knows where zero is. */
  public static final double SOFT_LIMIT_MIN_M = 0.01;

  public static final double SOFT_LIMIT_MAX_M = 0.63;

  /** The shooter heights (the low and high shots). */
  public static final double LOW_M = 0.20;

  public static final double HIGH_M = 0.60;

  /** Homing: a gentle push down (volts), so the carriage stalls softly on its bottom stop. */
  public static final double HOMING_VOLTS = -1.5;

  /** The manual "up" button's voltage (operator right bumper, held). */
  public static final double MANUAL_UP_VOLTS = 3.0;

  /** A move gives up after this long (seconds). */
  public static final double MOVE_TIMEOUT_S = 3.0;
}
