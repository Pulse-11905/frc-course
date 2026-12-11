package frc.robot.subsystems.vision;

/**
 * Why a vision measurement was thrown away (chapter 4.2). Given by the course: don't edit it. The
 * grader reads these names from the log.
 */
public enum RejectReason {
  /** The robot pose it implies is outside the field (more than {@link VisionLimits}' margin). */
  OFF_FIELD,
  /** The robot pose it implies is off the floor: robots don't fly. */
  TOO_HIGH,
  /** A single tag whose pose could just as well be its mirror image. */
  AMBIGUOUS,
  /** Taken too long ago to be about where the robot is now. */
  STALE,
  /** A single tag too far away to give a useful pose. */
  TOO_FAR
}
