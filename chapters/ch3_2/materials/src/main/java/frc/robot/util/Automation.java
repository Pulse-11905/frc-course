package frc.robot.util;

import org.littletonrobotics.junction.Logger;

/**
 * The robot's "automatic features" switch (chapter 3.2). When a sensor lies or an automatic feature
 * does the wrong thing mid-match, the driver needs a way out: with automation off, the course's
 * automatic features stand down (the arm's auto-stow, and your heading hold and snap) and the
 * driver has plain manual control. Given by the course; don't edit it. You bind the switch.
 */
public final class Automation {
  private Automation() {}

  private static boolean enabled = true;

  /** True unless the driver turned automation off. */
  public static boolean enabled() {
    return enabled;
  }

  /** Turn automation on or off (logged as {@code Automation/Enabled}). */
  public static void setEnabled(boolean on) {
    enabled = on;
    Logger.recordOutput("Automation/Enabled", on);
  }

  /** Flip it. */
  public static void toggle() {
    setEnabled(!enabled);
  }
}
