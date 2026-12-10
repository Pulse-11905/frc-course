package frc.robot;

import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import frc.robot.subsystems.arm.Arm;

/**
 * The course robot's mechanisms that chapters hand you, bound to the course controller layout.
 * Given by the course: each chapter's materials replace this file, so don't edit it. Your own
 * bindings go in {@link RobotContainer}.
 *
 * <p>Since chapter 1.1: the intake arm. A = deploy, Y = stow.
 */
public final class MechanismBindings {
  private final Arm arm = new Arm();

  public MechanismBindings(CommandXboxController driver) {
    driver.a().onTrue(arm.deploy());
    driver.y().onTrue(arm.stow());
  }

  public Arm arm() {
    return arm;
  }
}
