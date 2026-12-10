package frc.robot;

import edu.wpi.first.wpilibj2.command.CommandScheduler;
import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import edu.wpi.first.wpilibj2.command.button.Trigger;
import frc.robot.commands.ArmAutoStow;
import frc.robot.commands.ArmSysId;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmConstants;
import frc.robot.subsystems.elevator.Elevator;
import java.lang.reflect.Method;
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
 * X = home, right bumper (held) = push up by hand. Since chapter 1.5: Back = the arm's SysId tests
 * ({@link ArmSysId#all()}), once your {@code Arm} has {@code public void runCharacterization(double
 * volts)}.
 */
public final class MechanismBindings {
  private final Arm arm;
  private final Elevator elevator = new Elevator();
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

    // Chapter 1.5: the SysId tests, through your Arm's runCharacterization(volts). Looked up by
    // name so the project builds before you've written it; until then Back does nothing.
    Method characterize = characterizationMethod();
    if (characterize != null) {
      ArmSysId sysId = new ArmSysId(arm, volts -> invoke(characterize, arm, volts));
      operator.back().onTrue(sysId.all());
    }

    operator.a().onTrue(elevator.low());
    operator.y().onTrue(elevator.high());
    operator.x().onTrue(elevator.home());
    operator.rightBumper().whileTrue(elevator.manualUp());
  }

  private static Method characterizationMethod() {
    try {
      return Arm.class.getMethod("runCharacterization", double.class);
    } catch (NoSuchMethodException e) {
      return null;
    }
  }

  private static void invoke(Method m, Arm arm, double volts) {
    try {
      m.invoke(arm, volts);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Arm.runCharacterization failed", e);
    }
  }

  public Arm arm() {
    return arm;
  }

  public Elevator elevator() {
    return elevator;
  }
}
