package frc.robot;

import edu.wpi.first.wpilibj2.command.CommandScheduler;
import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import edu.wpi.first.wpilibj2.command.button.Trigger;
import frc.robot.commands.ArmAutoStow;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmConstants;
import org.littletonrobotics.junction.Logger;

/**
 * The course robot's mechanisms that chapters hand you, bound to the course controller layout.
 * Given by the course: each chapter's materials replace this file, so don't edit it. Your own
 * bindings go in {@link RobotContainer}.
 *
 * <p>Since chapter 1.1: the intake arm. A = deploy, Y = stow. Since chapter 1.2: B = goTo(45°), X =
 * goTo(20°), left bumper = goTo(75°) (the angles are in {@link ArmConstants}).
 *
 * <p>Since chapter 1.3: the arm stows itself when it's left deployed ({@link ArmAutoStow}). And the
 * arm comes from {@link RobotContainer}, which picks its IO by mode (task 3): {@code new
 * MechanismBindings(driver, arm)}.
 */
public final class MechanismBindings {
  private final Arm arm;

  /**
   * The arm with its IO chosen in {@link RobotContainer} (chapter 1.3, task 3).
   *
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
  }

  /**
   * Until task 3, when {@link RobotContainer} doesn't build the arm yet: builds it here with its
   * no-argument constructor (your 1.2 Arm).
   */
  public MechanismBindings(CommandXboxController driver) {
    this(driver, armWithoutIO());
  }

  public Arm arm() {
    return arm;
  }

  private static Arm armWithoutIO() {
    try {
      return Arm.class.getConstructor().newInstance();
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(
          "Arm has no constructor without arguments: build it in RobotContainer and pass it to"
              + " new MechanismBindings(driver, arm)",
          e);
    }
  }
}
