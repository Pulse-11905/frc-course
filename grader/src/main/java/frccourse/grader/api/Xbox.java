package frccourse.grader.api;

/**
 * Xbox controller numbering as the Driver Station reports it (buttons 1-based). The course's
 * controller layout (docs: robot-side guide) fixes which button does what.
 */
public final class Xbox {
  private Xbox() {}

  public static final int DRIVER = 0;
  public static final int OPERATOR = 1;

  public static final int A = 1, B = 2, X = 3, Y = 4, LEFT_BUMPER = 5, RIGHT_BUMPER = 6, BACK = 7,
      START = 8, LEFT_STICK = 9, RIGHT_STICK = 10;

  /** POV (d-pad) angles, degrees clockwise from up; -1 = centred (nothing pressed). */
  public static final int POV_CENTER = -1, POV_UP = 0, POV_RIGHT = 90, POV_DOWN = 180, POV_LEFT = 270;

  public static final int LEFT_X = 0, LEFT_Y = 1, LEFT_TRIGGER = 2, RIGHT_TRIGGER = 3, RIGHT_X = 4,
      RIGHT_Y = 5;
}
