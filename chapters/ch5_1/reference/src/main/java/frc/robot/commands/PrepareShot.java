package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.util.LoopTracer;
import frc.robot.util.ShotTable;

/**
 * Spin the shooter up for the operator's selected shot (low or high), at the speed in the shot
 * table, and hold it there while the button is held. Chapter 5.1: the table is read once, when the
 * robot program starts (the given bindings build this command then, while the robot is disabled);
 * the loop only uses the numbers.
 */
public class PrepareShot extends Command {
  private final Shooter shooter;
  private final ShotSelector selector;
  private final ShotTable table;

  /**
   * @param shooter the shooter
   * @param selector the operator's choice of shot ("high" or "low" in the shot table)
   */
  public PrepareShot(Shooter shooter, ShotSelector selector) {
    this.shooter = shooter;
    this.selector = selector;
    // Read the file now, at boot: a retuned table needs a restart, which is fine between matches
    this.table = ShotTable.load();
    addRequirements(shooter);
  }

  @Override
  public void execute() {
    LoopTracer.trace(
        "PrepareShot", () -> shooter.setGoalRpm(table.get(selector.high() ? "high" : "low").rpm()));
  }

  @Override
  public void end(boolean interrupted) {
    shooter.setGoalRpm(0.0);
  }
}
