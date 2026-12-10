package frc.robot.subsystems.indexer;

/**
 * The indexer on the course robot (robot-spec.yml {@code indexer}). Given by the course;
 * Phase2SpecTest checks these numbers against the spec.
 */
public final class IndexerConstants {
  private IndexerConstants() {}

  /** CAN ID of the indexer's TalonFX. */
  public static final int MOTOR_ID = 41;

  /** Motor rotations per roller rotation. */
  public static final double GEAR_RATIO = 4.0;

  /** Voltage that feeds a ball towards the shooter (positive = towards the shooter). */
  public static final double RUN_VOLTS = 6.0;

  /** Chapter 2.1: the same, under the name the scoring commands use. */
  public static final double FEED_VOLTS = RUN_VOLTS;

  /** Voltage that pushes a ball back out towards the intake. */
  public static final double REVERSE_VOLTS = 4.0;

  /** Stator current limit: a jammed ball must not cook the motor. */
  public static final double STATOR_LIMIT_AMPS = 30.0;

  /** CAN ID of the CANrange that looks at the ball's place in the indexer. */
  public static final int SENSOR_ID = 42;

  /** Closer than this (meters), there's a ball in the indexer. */
  public static final double PIECE_DISTANCE_M = 0.10;
}
