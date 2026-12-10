package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.CommandScheduler;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.subsystems.shooter.ShooterConstants;
import org.littletonrobotics.junction.Logger;

/**
 * Chapter 2.2's pain: a flywheel on/off toggle written the way many robots do it, with a boolean
 * field flipped on every press. Given by the course: don't edit it, and don't keep it.
 *
 * <p>Task 1: bind {@link #press()} to the driver's left stick click with {@code onTrue}, try it,
 * and watch {@code FlywheelToggle/On} against {@code Shooter/VelocityRpm}. Task 3 replaces it.
 */
public final class FlywheelToggle {
  private final Command spin;
  private boolean on = false;

  public FlywheelToggle(Shooter shooter) {
    spin = shooter.spinUp(ShooterConstants.HIGH_RPM);
  }

  /** Flip the flag, then start or stop the flywheel to match it. */
  public Command press() {
    return Commands.runOnce(
            () -> {
              on = !on;
              if (on) {
                CommandScheduler.getInstance().schedule(spin);
              } else {
                spin.cancel();
              }
              Logger.recordOutput("FlywheelToggle/On", on);
            })
        .ignoringDisable(true)
        .withName("FlywheelToggle.press");
  }
}
