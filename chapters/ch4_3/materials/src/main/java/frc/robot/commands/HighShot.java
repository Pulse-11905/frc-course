package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * The high shot, as Phase 4's commands use it (chapter 4.3). Given by the course: don't edit it.
 *
 * <p>Phase 4 decides where the robot shoots from, at what speed, and when; how a shot happens is
 * still Phase 2's: your {@code Scoring} shot (the superstructure to the high shot's state, the
 * flywheel to speed, feed once it's ready, stow). You make a {@code HighShot} from it once, in
 * {@code RobotContainer}, and hand it to the commands that shoot (the sweep, chapter 4.3's shoot
 * from anywhere, 4.4's autos, 4.5's auto-align).
 */
@FunctionalInterface
public interface HighShot {
  /**
   * The high shot with the flywheel at {@code rpm}; the ball is fed once the flywheel is ready and
   * {@code alsoReady} is true as well. Ends when the ball has gone, or at once without a ball.
   */
  Command at(double rpm, BooleanSupplier alsoReady);

  /** The high shot at {@code rpm}, with no extra condition. */
  default Command at(double rpm) {
    return at(rpm, () -> true);
  }

  /**
   * The high shot at the speed {@code rpm} gives when the shot starts, not when the command is
   * built at boot. The shot is built at that moment ({@link Commands#defer}); the scheduler is told
   * up front what it will use: the same subsystems as any high shot.
   */
  default Command at(DoubleSupplier rpm) {
    return Commands.defer(() -> at(rpm.getAsDouble()), at(0.0).getRequirements());
  }
}
