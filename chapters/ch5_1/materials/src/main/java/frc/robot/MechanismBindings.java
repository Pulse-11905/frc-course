package frc.robot;

import edu.wpi.first.wpilibj2.command.CommandScheduler;
import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import edu.wpi.first.wpilibj2.command.button.Trigger;
import frc.robot.commands.ArmAutoStow;
import frc.robot.commands.PrepareShot;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmConstants;
import frc.robot.subsystems.elevator.Elevator;
import frc.robot.subsystems.shooter.Flywheel;
import org.littletonrobotics.junction.Logger;

/**
 * The course robot's mechanisms that chapters hand you, bound to the course controller layout.
 * Given by the course: each chapter's materials replace this file, so don't edit it. Your own
 * bindings go in {@link RobotContainer}.
 *
 * <p>Driver (port 0), since chapter 1.1: the intake arm. A = deploy, Y = stow; since 1.2: B =
 * goTo(45°), X = goTo(20°), left bumper = goTo(75°) (the angles are in {@link ArmConstants}); since
 * 1.3: the arm stows itself when it's left deployed ({@link ArmAutoStow}), and the arm comes from
 * {@link RobotContainer}, built with the IO for the current mode.
 *
 * <p>Operator (port 1), since chapter 1.4: the elevator. A = low shot height, Y = high shot height,
 * X = home, right bumper (held) = push up by hand.
 *
 * <p>Operator, since chapter 5.1: the flywheel. B (held) = spin up for the high shot, left bumper
 * (held) = spin up for the low shot ({@link PrepareShot}, speeds from the shot table). STAND-IN
 * until the Phase 2–4 merge: on the full course robot these buttons belong to M4's shooting
 * bindings; 5.1's PrepareShot moves onto them.
 */
public final class MechanismBindings {
  private final Arm arm;
  private final Elevator elevator = new Elevator();
  private final Flywheel flywheel = new Flywheel();
  private final CommandXboxController operator = new CommandXboxController(1);

  /**
   * @param driver the driver's controller (port 0)
   * @param arm the arm, built with the IO for the current mode
   */
  public MechanismBindings(CommandXboxController driver, Arm arm) {
    this.arm = arm;
    driver.a().onTrue(arm.deploy());
    driver.y().onTrue(arm.stow());
    driver.b().onTrue(arm.goTo(ArmConstants.HOLD_DEG));
    driver.x().onTrue(arm.goTo(ArmConstants.LOW_DEG));
    driver.leftBumper().onTrue(arm.goTo(ArmConstants.HIGH_DEG));
    ArmAutoStow autoStow = new ArmAutoStow(arm);
    new Trigger(autoStow::shouldStow).onTrue(arm.stow());

    // Course instrumentation: the angle the arm's own code sees, every loop (in replay it must be
    // the recorded one; chapter 1.3's grader compares them)
    CommandScheduler.getInstance()
        .getDefaultButtonLoop()
        .bind(() -> Logger.recordOutput("Course/Arm/PositionDegrees", arm.positionDegrees()));

    operator.a().onTrue(elevator.low());
    operator.y().onTrue(elevator.high());
    operator.x().onTrue(elevator.home());
    operator.rightBumper().whileTrue(elevator.manualUp());

    operator.b().whileTrue(new PrepareShot(flywheel, "high"));
    operator.leftBumper().whileTrue(new PrepareShot(flywheel, "low"));
  }

  public Arm arm() {
    return arm;
  }

  public Elevator elevator() {
    return elevator;
  }

  public Flywheel flywheel() {
    return flywheel;
  }
}
