package frc.robot.util;

import org.littletonrobotics.junction.Logger;
import org.wpilib.command2.Command;
import org.wpilib.command2.Commands;
import org.wpilib.command2.button.CommandXboxController;
import org.wpilib.driverstation.GenericHID.RumbleType;

/**
 * Feedback for the driver. Given by the course (chapter 2.2): don't edit it.
 *
 * <p>{@link #pieceArrived(CommandXboxController)} rumbles the controller for a moment and counts,
 * in {@code Feedback/PieceArrivals}: the grader compares that count with the balls that really
 * arrived.
 */
public final class Feedback {
  private Feedback() {}

  /** How long the rumble lasts (seconds). */
  public static final double RUMBLE_S = 0.3;

  private static int arrivals = 0;

  /** "A ball just arrived": rumble the driver's controller and count it. Requires nothing. */
  public static Command pieceArrived(CommandXboxController driver) {
    return Commands.startEnd(
            () -> {
              arrivals++;
              Logger.recordOutput("Feedback/PieceArrivals", arrivals);
              rumble(driver, 1.0);
            },
            () -> rumble(driver, 0.0))
        .withTimeout(RUMBLE_S)
        .withName("Feedback.pieceArrived");
  }

  /** Both rumble motors (WPILib 2027 has no "both" value: one call per motor). */
  private static void rumble(CommandXboxController driver, double strength) {
    driver.getHID().setRumble(RumbleType.LEFT_RUMBLE, strength);
    driver.getHID().setRumble(RumbleType.RIGHT_RUMBLE, strength);
  }
}
