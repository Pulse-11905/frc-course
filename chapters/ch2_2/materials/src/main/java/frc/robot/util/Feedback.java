package frc.robot.util;

import edu.wpi.first.wpilibj.GenericHID.RumbleType;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import org.littletonrobotics.junction.Logger;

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
              driver.setRumble(RumbleType.kBothRumble, 1.0);
            },
            () -> driver.setRumble(RumbleType.kBothRumble, 0.0))
        .withTimeout(RUMBLE_S)
        .withName("Feedback.pieceArrived");
  }
}
