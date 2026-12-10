package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import frc.robot.subsystems.shooter.Flywheel;
import frc.robot.util.ShotTable;
import org.littletonrobotics.junction.Logger;

/**
 * Spin the flywheel up for a named shot from the shot table, and hold it there while the button is
 * held. A teammate wrote it in a hurry before an event. Chapter 5.1: you may edit this file (keep
 * the class name, the constructor's parameters, and the log key {@code PrepareShot/Ready}: the
 * given MechanismBindings builds it and the grader reads it).
 */
public class PrepareShot extends Command {
  private final Flywheel flywheel;
  private final String shotName;

  /**
   * @param flywheel the flywheel
   * @param shotName a shot in the shot table ("high", "low")
   */
  public PrepareShot(Flywheel flywheel, String shotName) {
    this.flywheel = flywheel;
    this.shotName = shotName;
    addRequirements(flywheel);
  }

  @Override
  public void execute() {
    // Read the table every loop, so a retuned shot shows up at once
    ShotTable.Shot shot = ShotTable.load().get(shotName);
    flywheel.setGoalRpm(shot.rpm());
    Logger.recordOutput("PrepareShot/Ready", flywheel.atGoal());
  }

  @Override
  public void end(boolean interrupted) {
    flywheel.setGoalRpm(0.0);
    Logger.recordOutput("PrepareShot/Ready", false);
  }
}
