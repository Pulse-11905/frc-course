package frc.robot;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.CommandScheduler;
import edu.wpi.first.wpilibj2.command.Commands;
import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import edu.wpi.first.wpilibj2.command.button.Trigger;
import frc.robot.commands.ArmAutoStow;
import frc.robot.commands.ArmSysId;
import frc.robot.commands.DriverCourse;
import frc.robot.commands.PrepareShot;
import frc.robot.commands.ShotSelector;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmConstants;
import frc.robot.subsystems.elevator.Elevator;
import frc.robot.subsystems.elevator.ElevatorConstants;
import frc.robot.subsystems.intake.IntakeRoller;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.superstructure.Interlock;
import frc.robot.util.Automation;
import frc.robot.util.CommandTimeline;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.littletonrobotics.junction.Logger;

/**
 * The course robot's mechanisms that chapters hand you, bound to the course controller layout.
 * Given by the course: each chapter's materials replace this file, so don't edit it. Your own
 * bindings go in {@link RobotContainer}.
 *
 * <p>Driver (port 0), since chapter 1.1: the intake arm. A = deploy, Y = stow (chapter 1.2's B, X
 * and left bumper test angles are retired in chapter 2.4: those buttons are yours now); since 1.3:
 * the arm stows itself when it's left deployed ({@link ArmAutoStow}; since 2.1 only while no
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
 *
 * <p>Since chapter 2.4 the arm and the elevator can collide, and every direct button above (arm
 * deploy / stow, elevator low / high / home / manual) is still bound: your superstructure's
 * interlock decides whether each one may run, and the auto-stow too ({@link ArmAutoStow}). The
 * superstructure's own requests are yours to bind (driver X = stow, B = intake, left bumper = low
 * shot, right stick click = high shot). The arm's SysId tests (operator Back) stay unguarded: run
 * them with the carriage up.
 *
 * <p>Since chapter 3.2: the auto-stow only runs while {@link Automation#enabled()}, and the timed
 * {@link DriverCourse} runs in SIM. The new buttons (driver POV down = slow mode on / off, operator
 * right stick click = automation off / on, operator left stick Y = the arm by hand) are yours, in
 * {@link RobotContainer}. Chapter 3.1's snap (driver POV up) is yours too.
 *
 * <p>Since chapter 5.1, operator B (held) spins the shooter up for the selected shot (the triggers
 * above), at the speed in the shot table ({@link PrepareShot}; the table is the deploy folder's
 * {@code shot-table.json}); until 5.1 it was always the high shot's speed. The robot boots with the
 * high shot selected, so B alone still spins up for the high shot.
 */
public final class MechanismBindings {
  private final Arm arm;
  private final Elevator elevator = new Elevator();
  private final IntakeRoller intakeRoller = new IntakeRoller();
  private final Shooter shooter = new Shooter();
  private final CommandXboxController operator = new CommandXboxController(1);
  private final ShotSelector shotSelector = new ShotSelector(operator);
  private Interlock interlock = Interlock.NONE;
  private int refusals = 0;

  /**
   * @param driver the driver's controller (port 0)
   * @param arm the arm, built with the IO for the current mode
   */
  public MechanismBindings(CommandXboxController driver, Arm arm) {
    this.arm = arm;
    CommandTimeline.start();

    driver.a().onTrue(guardArm(ArmConstants.DEPLOYED_DEG, arm::deploy));
    driver.y().onTrue(guardArm(ArmConstants.STOWED_DEG, arm::stow));
    // Since chapter 2.1 the auto-stow waits while a command owns the arm (your intake, waiting at
    // the floor for a ball, or a superstructure route: those require the arm): it stows an arm
    // left down only once the arm is free again. Since 2.4 it asks the interlock too.
    ArmAutoStow autoStow = new ArmAutoStow(arm);
    Trigger armFree = new Trigger(() -> arm.getCurrentCommand() == null);
    // Since 3.2 it stands down while automation is off (the driver's way out, Automation)
    new Trigger(autoStow::shouldStow)
        .and(armFree)
        .and(Automation::enabled)
        .onTrue(guardArm(ArmConstants.STOWED_DEG, arm::stow));
    // Since 3.2: the timed driver course (SIM only)
    DriverCourse.install();

    // Course instrumentation: the angle the arm's own code sees, every loop (in replay it must be
    // the recorded one; chapter 1.3's grader compares them)
    CommandScheduler.getInstance()
        .getDefaultButtonLoop()
        .bind(() -> Logger.recordOutput("Course/Arm/PositionDegrees", arm.positionDegrees()));
    // Chapter 2.4: the refusal count, every loop (0 until the interlock refuses something)
    CommandScheduler.getInstance()
        .getDefaultButtonLoop()
        .bind(() -> Logger.recordOutput("Superstructure/Refusals", refusals));

    // Chapter 1.5: the SysId tests, through your Arm's runCharacterization(volts). Looked up by
    // name so the project builds before you've written it; until then Back does nothing.
    Method characterize = characterizationMethod();
    if (characterize != null) {
      ArmSysId sysId = new ArmSysId(arm, volts -> invoke(characterize, arm, volts));
      operator.back().onTrue(sysId.all());
    }

    operator.a().onTrue(guardElevator(ElevatorConstants.LOW_M, elevator::low));
    operator.y().onTrue(guardElevator(ElevatorConstants.HIGH_M, elevator::high));
    // homing drives the carriage to its bottom stop
    operator.x().onTrue(guardElevator(ElevatorConstants.HARD_STOP_MIN_M, elevator::home));
    operator.rightBumper().whileTrue(elevator.manualUp());

    // Chapter 2.1: one button per mechanism
    operator.leftBumper().whileTrue(intakeRoller.run());
    // Chapter 5.1: B spins up for the selected shot, at the shot table's speed
    operator.b().whileTrue(new PrepareShot(shooter, shotSelector));
  }

  /**
   * Chapter 2.4: from now on every direct arm and elevator command above asks {@code interlock}
   * first, when it starts. A refusal runs nothing, so it interrupts nothing either, and is logged
   * ({@code Superstructure/Refusals}, {@code Superstructure/RefusedReason}). An allowed move is
   * scheduled on its own and interrupts whatever is using its mechanism, as before.
   */
  public void setInterlock(Interlock interlock) {
    this.interlock = interlock;
  }

  // The guard itself requires nothing: only an allowed move takes the mechanism (asProxy schedules
  // it separately), so a refused button leaves a running command alone.
  private Command guardArm(double targetDegrees, Supplier<Command> move) {
    return Commands.defer(
            () -> {
              Optional<String> why = interlock.checkArm(targetDegrees);
              return why.isPresent()
                  ? refuse("arm to " + targetDegrees + "°", why.get())
                  : move.get().asProxy();
            },
            Set.of())
        .withName("Direct.arm(" + targetDegrees + ")");
  }

  private Command guardElevator(double targetMeters, Supplier<Command> move) {
    return Commands.defer(
            () -> {
              Optional<String> why = interlock.checkElevator(targetMeters);
              return why.isPresent()
                  ? refuse("elevator to " + targetMeters + " m", why.get())
                  : move.get().asProxy();
            },
            Set.of())
        .withName("Direct.elevator(" + targetMeters + ")");
  }

  private Command refuse(String what, String why) {
    return Commands.runOnce(
        () -> {
          refusals++;
          Logger.recordOutput("Superstructure/Refusals", refusals);
          Logger.recordOutput("Superstructure/RefusedReason", what + ": " + why);
        });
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
