package frc.robot;

import edu.wpi.first.wpilibj2.command.CommandScheduler;
import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import edu.wpi.first.wpilibj2.command.button.Trigger;
import frc.robot.commands.ArmAutoStow;
import frc.robot.commands.ArmSysId;
import frc.robot.commands.ShotSelector;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmConstants;
import frc.robot.subsystems.elevator.Elevator;
import frc.robot.subsystems.intake.IntakeRoller;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.subsystems.shooter.ShooterConstants;
import frc.robot.util.CommandTimeline;
import java.lang.reflect.Method;
import org.littletonrobotics.junction.Logger;

/**
 * The course robot's mechanisms that chapters hand you, bound to the course controller layout.
 * Given by the course: each chapter's materials replace this file, so don't edit it. Your own
 * bindings go in {@link RobotContainer}.
 *
 * <p>Driver (port 0), since chapter 1.1: the intake arm. A = deploy, Y = stow; since 1.2: B =
 * goTo(45°), X = goTo(20°), left bumper = goTo(75°) (the angles are in {@link ArmConstants}); since
 * 1.3: the arm stows itself when it's left deployed ({@link ArmAutoStow}; since 2.1 only while no
 * command owns the arm), and the arm comes from {@link RobotContainer}, built with the IO for the
 * current mode. The right bumper (held) runs the indexer and Back runs the M1 self-test: those are
 * your own bindings (chapter 0.1, milestone M1), in {@link RobotContainer}.
 *
 * <p>Operator (port 1), since chapter 1.4: the elevator. A = low shot height, Y = high shot height,
 * X = home, right bumper (held) = push up by hand. Since chapter 1.5: Back = the arm's SysId tests
 * ({@link ArmSysId#all()}), once your {@code Arm} has {@code public void runCharacterization(double
 * volts)}.
 *
 * <p>Since chapter 2.1, one button per mechanism (operator): left bumper (held) = intake roller, B
 * (held) = spin the shooter up to the high shot's speed; left trigger / right trigger = select the
 * low / high shot ({@link ShotSelector}). The driver's triggers are yours: left = your intake
 * command, right = your shoot command (chapter 2.1, in {@link RobotContainer}). Every command the
 * scheduler runs is logged under {@code Commands/...} ({@link CommandTimeline}).
 */
public final class MechanismBindings {
  private final Arm arm;
  private final Elevator elevator = new Elevator();
  private final IntakeRoller intakeRoller = new IntakeRoller();
  private final Shooter shooter = new Shooter();
  private final CommandXboxController operator = new CommandXboxController(1);
  private final ShotSelector shotSelector = new ShotSelector(operator);

  /**
   * @param driver the driver's controller (port 0)
   * @param arm the arm, built with the IO for the current mode
   */
  public MechanismBindings(CommandXboxController driver, Arm arm) {
    this.arm = arm;
    CommandTimeline.start();

    driver.a().onTrue(arm.deploy());
    driver.y().onTrue(arm.stow());
    driver.b().onTrue(arm.goTo(ArmConstants.HOLD_DEG));
    driver.x().onTrue(arm.goTo(ArmConstants.LOW_DEG));
    driver.leftBumper().onTrue(arm.goTo(ArmConstants.HIGH_DEG));
    // Since chapter 2.1 the auto-stow waits while a command owns the arm (your intake, waiting at
    // the floor for a ball): it stows an arm left down only once the arm is free again
    ArmAutoStow autoStow = new ArmAutoStow(arm);
    Trigger armFree = new Trigger(() -> arm.getCurrentCommand() == null);
    new Trigger(autoStow::shouldStow).and(armFree).onTrue(arm.stow());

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

    // Chapter 2.1: one button per mechanism
    operator.leftBumper().whileTrue(intakeRoller.run());
    operator.b().whileTrue(shooter.spinUp(ShooterConstants.HIGH_RPM));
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

  public IntakeRoller intakeRoller() {
    return intakeRoller;
  }

  public Shooter shooter() {
    return shooter;
  }

  public ShotSelector shotSelector() {
    return shotSelector;
  }
}
