package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.drive.Drive;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.subsystems.vision.Vision;

/**
 * Drive to the scoring pose and shoot when every gate is open (chapter 4.5). You write it; bind it
 * to the driver's POV right (held) in {@code RobotContainer}.
 *
 * <p>Log each gate every loop while it runs: {@code AutoAlign/Gates/PoseInTolerance}, {@code
 * AutoAlign/Gates/AtSpeed}, {@code AutoAlign/Gates/FreshVision}, and {@code AutoAlign/Ready} (all
 * three).
 *
 * <p>The shot is your {@link HighShot} (chapter 4.3): {@code at(rpm, alsoReady)} gets the
 * superstructure and the flywheel ready on the way and feeds the ball only once {@code alsoReady}
 * (here: every gate) is true. The flywheel's gate is your shooter's {@code ready()} (chapter 2.5).
 * Like every automatic feature, it stands down while the driver has automation off ({@code
 * frc.robot.util.Automation}, chapter 3.2).
 */
public final class AutoAlign {
  private AutoAlign() {}

  /** Chapter 4.5 tasks 2–3. */
  public static Command alignAndShoot(
      Drive drive, Vision vision, Shooter shooter, HighShot highShot) {
    return Commands.none(); // TODO: drive-to-pose, then the gated shot
  }
}
