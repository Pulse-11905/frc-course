package frc.robot;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmConstants;
import frc.robot.subsystems.arm.ArmPidOnRio;

/**
 * The course robot's mechanisms that chapters hand you, bound to the course controller layout.
 * Given by the course: each chapter's materials replace this file, so don't edit it. Your own
 * bindings go in {@link RobotContainer}.
 *
 * <p>Since chapter 1.1: the intake arm. A = deploy, Y = stow.
 *
 * <p>Since chapter 1.2: B = goTo(45°), X = goTo(20°), left bumper = goTo(75°) (the angles are in
 * {@link ArmConstants}). These call your Arm's {@code public Command goTo(double angleDegrees)},
 * and A and Y its {@code deploy()} and {@code stow()}. Until your Arm has a goTo method (task 2),
 * all five buttons run the given main-controller PID ({@link ArmPidOnRio}) instead, so you can feel
 * task 1's problem first.
 */
public final class MechanismBindings {
  private final Arm arm = new Arm();
  private final ArmPidOnRio pidOnRio = new ArmPidOnRio(arm);
  private final boolean hasGoTo = hasGoTo();

  public MechanismBindings(CommandXboxController driver) {
    driver.a().onTrue(hasGoTo ? arm.deploy() : pidOnRio.goTo(ArmConstants.DEPLOYED_DEG));
    driver.y().onTrue(hasGoTo ? arm.stow() : pidOnRio.goTo(ArmConstants.STOWED_DEG));
    driver.b().onTrue(goTo(ArmConstants.HOLD_DEG));
    driver.x().onTrue(goTo(ArmConstants.LOW_DEG));
    driver.leftBumper().onTrue(goTo(ArmConstants.HIGH_DEG));
  }

  public Arm arm() {
    return arm;
  }

  private static boolean hasGoTo() {
    try {
      Arm.class.getMethod("goTo", double.class);
      return true;
    } catch (NoSuchMethodException e) {
      return false;
    }
  }

  /** Your Arm's goTo(angle) if it has one yet, else the given PID on the main controller. */
  private Command goTo(double angleDegrees) {
    if (!hasGoTo) {
      return pidOnRio.goTo(angleDegrees);
    }
    try {
      return (Command) Arm.class.getMethod("goTo", double.class).invoke(arm, angleDegrees);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Arm.goTo(" + angleDegrees + ") failed", e);
    }
  }
}
