package frc.robot.subsystems.vision;

/**
 * The course's thresholds for trusting a vision measurement (chapter 4.2). Given by the course: use
 * them in your rules instead of typing the numbers again.
 */
public final class VisionLimits {
  /** How far outside the field's edges a robot pose may be before it's {@code OFF_FIELD} (m). */
  public static final double FIELD_MARGIN_M = 0.5;

  /** The highest a robot pose may be above or below the floor before it's {@code TOO_HIGH} (m). */
  public static final double MAX_HEIGHT_M = 0.25;

  /**
   * A single tag with a pose ambiguity above this is {@code AMBIGUOUS} (0 = sure, 1 = coin toss).
   */
  public static final double MAX_AMBIGUITY = 0.2;

  /** A frame taken longer ago than this, when you read it, is {@code STALE} (s). */
  public static final double MAX_AGE_S = 0.25;

  /** A single tag farther away than this is {@code TOO_FAR} (m). */
  public static final double MAX_SINGLE_TAG_DISTANCE_M = 4.0;

  private VisionLimits() {}
}
