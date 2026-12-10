package frc.robot;

/**
 * How the driver's sticks map to the robot's motion (chapter 3.2). Given by the course; don't edit
 * it: the grader checks your control layer against these numbers. Your code reads them.
 */
public final class DriverProfile {
  private DriverProfile() {}

  /**
   * Stick deflection (0–1) below which the stick counts as centred. Above it, the range left over
   * is stretched back to 0–1, so the robot starts from zero speed right at the deadband's edge.
   */
  public static final double DEADBAND = 0.1;

  /**
   * The response curve: after the deadband, deflection d (0–1) asks for d^EXPONENT of full speed
   * (translation: the left stick's distance from centre; turning: the right stick's X).
   */
  public static final double EXPONENT = 3.0;

  /** The fastest the driver's requested translation speed may change, in m/s per second. */
  public static final double MAX_ACCEL_MPS2 = 6.0;

  /** Slow mode (on / off with the driver's POV down): translation and turning scaled by this. */
  public static final double SLOW_SCALE = 0.3;
}
