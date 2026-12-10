// Based on AdvantageKit's TalonFX swerve template, Copyright (c) 2021-2026 Littleton Robotics
// (BSD license, see AdvantageKit-License.md).

package frc.robot;

import edu.wpi.first.math.filter.Debouncer.DebounceType;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.wpilibj.Alert;
import edu.wpi.first.wpilibj.Alert.AlertType;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.CommandScheduler;
import edu.wpi.first.wpilibj2.command.Commands;
import edu.wpi.first.wpilibj2.command.button.CommandXboxController;
import edu.wpi.first.wpilibj2.command.button.RobotModeTriggers;
import edu.wpi.first.wpilibj2.command.button.Trigger;
import frc.robot.auto.PathPlannerSeam;
import frc.robot.commands.AutoAlign;
import frc.robot.commands.Burst;
import frc.robot.commands.DriveCommands;
import frc.robot.commands.HighShot;
import frc.robot.commands.Scoring;
import frc.robot.commands.SelfTest;
import frc.robot.commands.ShootFromAnywhere;
import frc.robot.commands.ShotSweep;
import frc.robot.commands.TimedAuto;
import frc.robot.gamepiece.GamePieceTracker;
import frc.robot.gamepiece.ShotSetpoint;
import frc.robot.generated.TunerConstants;
import frc.robot.standin.StandInAlliance;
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
import frc.robot.subsystems.vision.FieldTags;
import frc.robot.subsystems.vision.Vision;
import frc.robot.subsystems.vision.VisionConstants;
import frc.robot.subsystems.vision.VisionIO;
import frc.robot.subsystems.vision.VisionIOPhotonVision;
import frc.robot.superstructure.Superstructure;
import frc.robot.superstructure.Superstructure.Goal;
import frc.robot.util.Feedback;
import org.littletonrobotics.junction.Logger;
import org.littletonrobotics.junction.networktables.LoggedDashboardChooser;

/**
 * Where the robot is put together: subsystems, commands and controller bindings.
 *
 * <p>Course controller layout (driver Xbox controller, port 0):
 *
 * <ul>
 *   <li>left stick: drive (field relative); right stick X: turn; Start: reset the heading;
 *   <li>right bumper (held): the indexer (chapter 0.1);
 *   <li>Back: the arm and elevator self-test (milestone M1);
 *   <li>left trigger: the intake command; right trigger: the shoot command (chapter 2.1);
 *   <li>left stick click: flywheel on/off (chapter 2.2);
 *   <li>X / B / left bumper / right stick click: the superstructure to stow / intake / low shot /
 *       high shot (chapter 2.4);
 *   <li>POV left (held): aim at the goal and shoot from wherever the robot is (chapter 4.3);
 *   <li>POV right (held): drive to the scoring pose and shoot when every gate is open (chapter
 *       4.5).
 *   <li>the buttons given mechanisms use are in {@link MechanismBindings}.
 * </ul>
 *
 * <p>Operator (port 1): Start = a burst from the magazine at the low shot's speed (chapter 2.5);
 * left stick click = milestone 2's whole cycle, intake, hold, shoot (click again to cancel it); POV
 * up = the shot sweep (chapter 4.3).
 */
public class RobotContainer {
  private final CommandXboxController driver = new CommandXboxController(0);
  private final CommandXboxController operator = new CommandXboxController(1);
  private final Drive drive;
  private final MechanismBindings mechanisms;
  private final Superstructure superstructure;
  private final Vision vision;
  private final HighShot highShot;
  private final LoggedDashboardChooser<Command> autoChooser;
  private final Command doNothing = Commands.none();
  private final Alert noAutoAlert =
      new Alert("No autonomous chosen: the robot will sit still in auto", AlertType.kWarning);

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

  /** How long an auto's intake looks for a ball before it gives up (s). */
  private static final double INTAKE_TIMEOUT_S = 2.0;

  /** How long an auto's shot may take, tries included, before the auto moves on (s). */
  private static final double SHOOT_TIMEOUT_S = 4.0;

  public RobotContainer() {
    drive =
        switch (Constants.currentMode) {
            // REAL and SIM run the same code: in SIM the course world drives the Phoenix devices
          case REAL, SIM -> new Drive(
              new GyroIOPigeon2(),
              new ModuleIOTalonFX(TunerConstants.FrontLeft),
              new ModuleIOTalonFX(TunerConstants.FrontRight),
              new ModuleIOTalonFX(TunerConstants.BackLeft),
              new ModuleIOTalonFX(TunerConstants.BackRight));
          case REPLAY -> new Drive(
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
          case SIM -> new Arm(
              ArmIOMotorIO.steppedGrading() ? new ArmIOMotorIO() : new ArmIOTalonFX());
          case REPLAY -> new Arm(new ArmIO() {});
        };
    mechanisms = new MechanismBindings(driver, arm);
    // The arm and the elevator as one: safe routes, and the interlock every direct button asks
    superstructure = new Superstructure(arm, mechanisms.elevator());
    mechanisms.setInterlock(superstructure);
    // Vision feeds the drive's pose estimator; the cameras by mode (REPLAY: the log has the frames)
    vision =
        switch (Constants.currentMode) {
          case REAL, SIM -> new Vision(
              drive::addVisionMeasurement,
              new VisionIOPhotonVision(VisionConstants.FRONT_NAME, FieldTags.layout()),
              new VisionIOPhotonVision(VisionConstants.BACK_NAME, FieldTags.layout()));
          case REPLAY -> new Vision(
              drive::addVisionMeasurement, new VisionIO() {}, new VisionIO() {});
        };
    // The high shot as Phase 4 uses it: Scoring's shot, at any flywheel speed, with one more gate
    highShot =
        (rpm, alsoReady) ->
            Scoring.shoot(
                superstructure,
                mechanisms.shooter(),
                indexer,
                tracker,
                new ShotSetpoint(ShotSetpoint.HIGH.heightMeters(), rpm),
                alsoReady);

    // Chapter 4.4: autos. The drive goes to PathPlanner first; on red it flips the paths
    // (STAND-IN until Phase 3 merges: StandInAlliance stands in for chapter 3.1's alliance helper)
    PathPlannerSeam.configure(drive, StandInAlliance::isRed);

    // What the names in autos and event markers mean: registered before any auto is built. An
    // auto gives up on a ball it can't find (2 s), so it can still drive home and finish, and it
    // shoots again if a shot didn't leave (up to 4 s)
    PathPlannerSeam.registerCommand(
        "Intake",
        Scoring.intake(superstructure, mechanisms.intakeRoller(), tracker)
            .withTimeout(INTAKE_TIMEOUT_S));
    PathPlannerSeam.registerCommand(
        "Shoot",
        ShootFromAnywhere.create(drive, highShot)
            .repeatedly()
            .until(() -> !tracker.hasBall())
            .withTimeout(SHOOT_TIMEOUT_S));
    // Milestone 4: the gated shot from 4.5, so an auto shoots only from the scoring pose, with
    // fresh vision
    PathPlannerSeam.registerCommand(
        "AlignAndShoot", AutoAlign.alignAndShoot(drive, vision, mechanisms.shooter(), highShot));

    // Doing nothing is the default: a forgotten choice costs the auto, not a collision. The
    // alert stays on while it's selected, so the drive team sees it before the match
    autoChooser = new LoggedDashboardChooser<>("Auto Choices");
    autoChooser.addDefaultOption("Do nothing", doNothing);
    autoChooser.addOption("Two Piece", PathPlannerSeam.auto("Two Piece"));
    autoChooser.addOption("Two Piece Vision", PathPlannerSeam.auto("Two Piece Vision"));
    autoChooser.addOption("Timed", TimedAuto.create(drive, highShot));
    CommandScheduler.getInstance()
        .getDefaultButtonLoop()
        .bind(
            () -> {
              boolean nothing = autoChooser.get() == doNothing;
              noAutoAlert.set(nothing);
              Logger.recordOutput("Auto/NothingSelected", nothing);
            });

    configureButtonBindings();
  }

  private void configureButtonBindings() {
    drive.setDefaultCommand(
        DriveCommands.joystickDrive(
            drive, () -> -driver.getLeftY(), () -> -driver.getLeftX(), () -> -driver.getRightX()));

    // Start: the way the robot faces now becomes "forward"
    driver
        .start()
        .onTrue(
            Commands.runOnce(
                    () ->
                        drive.setPose(
                            new Pose2d(drive.getPose().getTranslation(), Rotation2d.kZero)),
                    drive)
                .ignoringDisable(true));

    // The indexer runs while the right bumper is held
    driver.rightBumper().whileTrue(indexer.run());

    // M1: Back runs the arm and elevator self-test (a disable stops it)
    driver.back().onTrue(SelfTest.m1(mechanisms.arm(), mechanisms.elevator()));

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
    Trigger hasPiece =
        new Trigger(indexer::hasPiece).debounce(PIECE_DEBOUNCE_S, DebounceType.kBoth);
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
    operator.start().onTrue(Burst.low(mechanisms.shooter(), indexer));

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

    // Chapter 4.3: aim and shoot from anywhere (driver POV left, held); the sweep (operator POV up)
    driver.povLeft().whileTrue(ShootFromAnywhere.create(drive, highShot));
    operator
        .povUp()
        .onTrue(
            ShotSweep.create(
                drive,
                () -> Scoring.intake(superstructure, mechanisms.intakeRoller(), tracker),
                tracker::hasBall,
                highShot));

    // Chapter 4.5: drive to the scoring pose and shoot when ready (driver POV right, held)
    driver
        .povRight()
        .whileTrue(AutoAlign.alignAndShoot(drive, vision, mechanisms.shooter(), highShot));
  }

  public Command getAutonomousCommand() {
    return autoChooser.get();
  }
}
