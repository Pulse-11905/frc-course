package frc.robot.commands;

import org.littletonrobotics.junction.Logger;
import org.wpilib.command2.CommandScheduler;
import org.wpilib.command2.Commands;
import org.wpilib.command2.button.CommandXboxController;

/**
 * The operator's choice of shot: low or high. Given by the course (chapter 2.1): don't edit it.
 *
 * <p>Operator (port 1): left trigger = low shot, right trigger = high shot. The robot boots with
 * the high shot selected. The choice can change at any moment, also while disabled; {@link #high()}
 * says what it is <em>now</em>. Logged as {@code ShotSelector/High}.
 */
public final class ShotSelector {
  private boolean high = true;

  public ShotSelector(CommandXboxController operator) {
    operator.leftTrigger().onTrue(Commands.runOnce(() -> high = false).ignoringDisable(true));
    operator.rightTrigger().onTrue(Commands.runOnce(() -> high = true).ignoringDisable(true));
    CommandScheduler.getInstance()
        .getDefaultButtonLoop()
        .bind(() -> Logger.recordOutput("ShotSelector/High", high));
  }

  /** True if the operator has the high shot selected right now. */
  public boolean high() {
    return high;
  }
}
