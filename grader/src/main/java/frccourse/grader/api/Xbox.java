package frccourse.grader.api;

/**
 * Xbox controller numbering as WPILib 2027's {@code XboxController.Button} / {@code .Axis} enums
 * number it (0-based; 2026 was 1-based with a different order). The course's controller layout
 * (docs: robot-side guide) fixes which button does what.
 */
public final class Xbox {
  private Xbox() {}

  public static final int DRIVER = 0;
  public static final int OPERATOR = 1;

  // XboxController.Button (WPILib 2027): A 0, B 1, X 2, Y 3, VIEW 4, XBOX 5, MENU 6, LEFT_STICK 7,
  // RIGHT_STICK 8, LEFT_BUMPER 9, RIGHT_BUMPER 10. BACK = VIEW, START = MENU.
  public static final int A = 0, B = 1, X = 2, Y = 3, BACK = 4, START = 6, LEFT_STICK = 7,
      RIGHT_STICK = 8, LEFT_BUMPER = 9, RIGHT_BUMPER = 10;

  /** The highest button index above, + 1 (how many buttons the simulated pad reports). */
  public static final int BUTTON_COUNT = 15;

  /**
   * POV (d-pad) angles, degrees clockwise from up; -1 = centred (nothing pressed). The grader turns
   * them into WPILib 2027's {@code POVDirection} (a bitmask, no longer an angle).
   */
  public static final int POV_CENTER = -1, POV_UP = 0, POV_RIGHT = 90, POV_DOWN = 180, POV_LEFT = 270;

  // XboxController.Axis (WPILib 2027)
  public static final int LEFT_X = 0, LEFT_Y = 1, RIGHT_X = 2, RIGHT_Y = 3, LEFT_TRIGGER = 4,
      RIGHT_TRIGGER = 5;
}
