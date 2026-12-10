package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.util.ShotTable;

/**
 * Spin the shooter up for the operator's selected shot (low or high), at the speed in the shot
 * table, and hold it there while the button is held. A teammate wrote it in a hurry before an
 * event. Chapter 5.1: you may edit this file (keep the class name and the constructor's parameters:
 * the given {@code MechanismBindings} builds it).
 */
public class PrepareShot extends Command {
  private final Shooter shooter;
  private final ShotSelector selector;

  /**
   * @param shooter the shooter
   * @param selector the operator's choice of shot ("high" or "low" in the shot table)
   */
  public PrepareShot(Shooter shooter, ShotSelector selector) {
    this.shooter = shooter;
    this.selector = selector;
    addRequirements(shooter);
  }

  @Override
  public void execute() {
    // Read the table every loop, so a retuned shot shows up at once
    ShotTable.Shot shot = ShotTable.load().get(selector.high() ? "high" : "low");
    shooter.setGoalRpm(shot.rpm());
  }

  @Override
  public void end(boolean interrupted) {
    shooter.setGoalRpm(0.0);
  }
}
