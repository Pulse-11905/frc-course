// Based on AdvantageKit's TalonFX swerve template, Copyright (c) 2021-2026 Littleton Robotics
// (BSD license, see AdvantageKit-License.md).

package frc.robot;

import frc.robot.commands.Burst;
import frc.robot.commands.DriveCommands;
import frc.robot.commands.Scoring;
import frc.robot.commands.SelfTest;
import frc.robot.gamepiece.GamePieceTracker;
import frc.robot.generated.TunerConstants;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmIO;
import frc.robot.subsystems.arm.ArmIOMotorIO;
import frc.robot.subsystems.arm.ArmIOTalonFX;
import frc.robot.subsystems.drive.Drive;
import frc.robot.subsystems.drive.GyroIO;
import frc.robot.subsystems.drive.GyroIOPigeon2;
import frc.robot.subsystems.drive.ModuleIO;
import frc.robot.subsystems.drive.ModuleIOTalonFX;
import frc.robot.subsystems.elevator.ElevatorConstants;
import frc.robot.subsystems.indexer.Indexer;
import frc.robot.subsystems.shooter.ShooterConstants;
import frc.robot.superstructure.Superstructure;
import frc.robot.superstructure.Superstructure.Goal;
import frc.robot.util.AllianceFlip;
import frc.robot.util.Feedback;
import org.littletonrobotics.junction.Logger;
import org.littletonrobotics.junction.networktables.LoggedNetworkChooser;
import org.wpilib.command2.Command;
import org.wpilib.command2.CommandScheduler;
import org.wpilib.command2.Commands;
import org.wpilib.command2.button.CommandXboxController;
import org.wpilib.command2.button.RobotModeTriggers;
import org.wpilib.command2.button.Trigger;
import org.wpilib.math.filter.Debouncer.DebounceType;
import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Rotation2d;

/**
 * Where the robot is put together: subsystems, commands and controller bindings.
 *
 * <p>Course controller layout (driver Xbox controller, port 0):
 *
 * <ul>
 *   <li>left stick: drive (from the driver's side of the field); right stick X: turn (let go and
 *       the robot holds its heading); Menu (Start): reset the heading;
 *   <li>POV up (held): snap to the nearest of {@link frc.robot.commands.SnapAngles} (chapter 3.1);
 *   <li>right bumper (held): the indexer (chapter 0.1);
 *   <li>View (Back): the arm and elevator self-test (milestone M1);
 *   <li>left trigger: the intake command; right trigger: the shoot command (chapter 2.1);
 *   <li>left stick click: flywheel on/off (chapter 2.2);
 *   <li>X / B / left bumper / right stick click: the superstructure to stow / intake / low shot /
 *       high shot (chapter 2.4).
 *   <li>the buttons given mechanisms use are in {@link MechanismBindings}.
 * </ul>
 *
 * <p>Operator (port 1): Menu (Start) = a burst from the magazine at the low shot's speed (chapter
 * 2.5); left stick click = milestone 2's whole cycle, intake, hold, shoot (click again to cancel
 * it).
 */
public class RobotContainer {
  private final CommandXboxController driver = new CommandXboxController(0);
  private final CommandXboxController operator = new CommandXboxController(1);
  private final Drive drive;
  private final MechanismBindings mechanisms;
  private final Superstructure superstructure;
  private final LoggedNetworkChooser<Command> autoChooser;

  private final Indexer indexer = new Indexer();

  /** Where the ball is (chapter 2.3): driven by the indexer's raw sensor, updated every loop. */
  private final GamePieceTracker tracker = new GamePieceTracker(indexer::hasPiece);

  /**
   * The ball sensor must agree with itself for this long before a change counts (seconds). One bad
   * reading lasts one loop (0.02 s); a real arrival or departure lasts much longer.
   */
  private static final double PIECE_DEBOUNCE_S = 0.1;

  /** The elevator counts as "at a shot height" above this (meters): the low shot is at 0.20 m. */
  private static final double AT_SHOT_HEIGHT_M = ElevatorConstants.LOW_M - 0.02;

  public RobotContainer() {
    // WPILib 2027 gamepads apply a 0.1 stick deadband of their own; DriveCommands applies the
    // course's, so the built-in one is off (one deadband, raw stick values in the logs).
    driver.getController().setLeftXDeadband(0.0);
    driver.getController().setLeftYDeadband(0.0);
    driver.getController().setRightXDeadband(0.0);
    driver.getController().setRightYDeadband(0.0);

    drive =
        switch (Constants.currentMode) {
          // REAL and SIM run the same code: in SIM the course world drives the Phoenix devices
          case REAL, SIM ->
              new Drive(
                  new GyroIOPigeon2(),
                  new ModuleIOTalonFX(TunerConstants.FrontLeft),
                  new ModuleIOTalonFX(TunerConstants.FrontRight),
                  new ModuleIOTalonFX(TunerConstants.BackLeft),
                  new ModuleIOTalonFX(TunerConstants.BackRight));
          case REPLAY ->
              new Drive(
                  new GyroIO() {},
                  new ModuleIO() {},
                  new ModuleIO() {},
                  new ModuleIO() {},
                  new ModuleIO() {});
        };
    // The arm's IO by mode: the TalonFX in REAL and SIM, nothing in REPLAY (the log has the
    // inputs). The course grader's stepped scenarios have no Phoenix simulation: there the given
    // ArmIOMotorIO drives the arm (chapter 2.1).
    Arm arm =
        switch (Constants.currentMode) {
          case REAL -> new Arm(new ArmIOTalonFX());
          case SIM ->
              new Arm(ArmIOMotorIO.steppedGrading() ? new ArmIOMotorIO() : new ArmIOTalonFX());
          case REPLAY -> new Arm(new ArmIO() {});
        };
    mechanisms = new MechanismBindings(driver, arm);
    // The arm and the elevator as one: safe routes, and the interlock every direct button asks
    superstructure = new Superstructure(arm, mechanisms.elevator());
    mechanisms.setInterlock(superstructure);

    autoChooser = new LoggedNetworkChooser<>("Auto Choices");
    autoChooser.addDefault("Do nothing", Commands.none());

    configureButtonBindings();
  }

  private void configureButtonBindings() {
    drive.setDefaultCommand(
        DriveCommands.joystickDrive(
            drive, () -> -driver.getLeftY(), () -> -driver.getLeftX(), () -> -driver.getRightX()));

    // POV up (held): snap to the nearest set angle, still driving with the left stick
    driver
        .getHID()
        .povUp()
        .whileTrue(
            DriveCommands.snapToNearest(drive, () -> -driver.getLeftY(), () -> -driver.getLeftX()));

    // Menu (the old Start button): the way the robot faces now becomes "forward", i.e. away from
    // our own driver station
    driver
        .menu()
        .onTrue(
            Commands.runOnce(
                    () ->
                        drive.setPose(
                            new Pose2d(
                                drive.getPose().getTranslation(),
                                AllianceFlip.apply(Rotation2d.ZERO))),
                    drive)
                .ignoringDisable(true));

    // The indexer runs while the right bumper is held
    driver.rightBumper().whileTrue(indexer.run());

    // M1: View (the old Back button) runs the arm and elevator self-test (a disable stops it)
    driver.view().onTrue(SelfTest.m1(mechanisms.arm(), mechanisms.elevator()));

    // Scoring: one trigger each, the whole job
    driver.leftTrigger().onTrue(Scoring.intake(superstructure, mechanisms.intakeRoller(), tracker));
    driver
        .rightTrigger()
        .onTrue(
            Scoring.shootSelected(
                superstructure, mechanisms.shooter(), indexer, tracker, mechanisms.shotSelector()));

    // The tracker reads the sensor once per loop, before the commands that ask it run
    CommandScheduler.getInstance().getDefaultButtonLoop().bind(tracker::update);

    // The robot's state as triggers: each one is "is it true now?", and bindings react to changes.
    // Both edges are debounced: a single false "empty" from the sensor is neither a departure nor,
    // when it ends, a new arrival.
    Trigger hasPiece = new Trigger(indexer::hasPiece).debounce(PIECE_DEBOUNCE_S, DebounceType.BOTH);
    Trigger atShotHeight =
        new Trigger(() -> mechanisms.elevator().heightMeters() > AT_SHOT_HEIGHT_M);
    CommandScheduler.getInstance()
        .getDefaultButtonLoop()
        .bind(
            () -> {
              Logger.recordOutput("Triggers/HasPiece", hasPiece.getAsBoolean());
              Logger.recordOutput("Triggers/AtShotHeight", atShotHeight.getAsBoolean());
            });

    // A ball arrives: tell the driver. Only in teleop: nothing starts by itself while disabled or
    // in autonomous. (Since chapter 2.4 the intake command stows through the superstructure; a
    // ball loaded by hand or from a magazine must not move the arm and the elevator.)
    hasPiece
        .and(RobotModeTriggers.teleop())
        .onTrue(Feedback.pieceArrived(driver).withName("PieceArrived"));

    // Left stick click: flywheel on, click again for off. The scheduler knows whether the
    // spin-up is running, so one that something else interrupted (a shot) is simply off, and
    // the next click starts it.
    driver.leftStick().toggleOnTrue(mechanisms.shooter().spinUp(ShooterConstants.HIGH_RPM));

    // The superstructure's named states, each by its safe route
    driver.x().onTrue(superstructure.goTo(Goal.STOW));
    driver.b().onTrue(superstructure.goTo(Goal.INTAKE));
    driver.leftBumper().onTrue(superstructure.goTo(Goal.SHOOT_LOW));
    driver.rightStick().onTrue(superstructure.goTo(Goal.SHOOT_HIGH));

    // A burst: every ball waits for the flywheel to be ready again
    operator.menu().onTrue(Burst.low(mechanisms.shooter(), indexer));

    // Milestone 2: the whole cycle on one button. A toggle: the second click cancels it, wherever
    // it is (the scheduler knows whether it's still running)
    operator
        .leftStick()
        .toggleOnTrue(
            Scoring.cycle(
                superstructure,
                mechanisms.intakeRoller(),
                mechanisms.shooter(),
                indexer,
                tracker,
                mechanisms.shotSelector()));
  }

  public Command getAutonomousCommand() {
    return autoChooser.get();
  }
}
