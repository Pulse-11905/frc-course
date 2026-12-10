package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import frc.robot.subsystems.shooter.Flywheel;
import frc.robot.util.LoopTracer;
import frc.robot.util.ShotTable;
import org.littletonrobotics.junction.Logger;

/**
 * Spin the flywheel up for a named shot from the shot table, and hold it there while the button is
 * held. Chapter 5.1: the table is read once, when the robot program starts (the bindings build this
 * command then, while the robot is disabled); the loop only uses the numbers.
 */
public class PrepareShot extends Command {
  private final Flywheel flywheel;
  private final ShotTable.Shot shot;

  /**
   * @param flywheel the flywheel
   * @param shotName a shot in the shot table ("high", "low")
   */
  public PrepareShot(Flywheel flywheel, String shotName) {
    this.flywheel = flywheel;
    // Read the file now, at boot: a retuned table needs a restart, which is fine between matches
    this.shot = ShotTable.load().get(shotName);
    addRequirements(flywheel);
  }

  @Override
  public void initialize() {
    flywheel.setGoalRpm(shot.rpm());
  }

  @Override
  public void execute() {
    LoopTracer.trace(
        "PrepareShot", () -> Logger.recordOutput("PrepareShot/Ready", flywheel.atGoal()));
  }

  @Override
  public void end(boolean interrupted) {
    flywheel.setGoalRpm(0.0);
    Logger.recordOutput("PrepareShot/Ready", false);
  }
}
