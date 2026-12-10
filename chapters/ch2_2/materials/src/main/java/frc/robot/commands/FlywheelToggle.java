package frc.robot.commands;

import frc.robot.subsystems.shooter.Shooter;
import frc.robot.subsystems.shooter.ShooterConstants;
import org.littletonrobotics.junction.Logger;
import org.wpilib.command2.Command;
import org.wpilib.command2.CommandScheduler;
import org.wpilib.command2.Commands;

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
