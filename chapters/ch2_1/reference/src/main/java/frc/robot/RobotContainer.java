// Based on AdvantageKit's TalonFX swerve template, Copyright (c) 2021-2026 Littleton Robotics
// (BSD license, see AdvantageKit-License.md).

package frc.robot;

import frc.robot.commands.DriveCommands;
import frc.robot.commands.Scoring;
import frc.robot.commands.SelfTest;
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
import frc.robot.subsystems.indexer.Indexer;
import org.littletonrobotics.junction.networktables.LoggedNetworkChooser;
import org.wpilib.command2.Command;
import org.wpilib.command2.Commands;
import org.wpilib.command2.button.CommandXboxController;
import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Rotation2d;

/**
 * Where the robot is put together: subsystems, commands and controller bindings.
 *
 * <p>Course controller layout (driver Xbox controller, port 0):
 *
 * <ul>
 *   <li>left stick: drive (field relative); right stick X: turn; Menu (Start): reset the heading;
 *   <li>right bumper (held): the indexer (chapter 0.1);
 *   <li>View (Back): the arm and elevator self-test (milestone M1);
 *   <li>left trigger: the intake command; right trigger: the shoot command (chapter 2.1);
 *   <li>the buttons given mechanisms use are in {@link MechanismBindings}.
 * </ul>
 */
public class RobotContainer {
  private final CommandXboxController driver = new CommandXboxController(0);
  private final Drive drive;
  private final MechanismBindings mechanisms;
  private final LoggedNetworkChooser<Command> autoChooser;

  private final Indexer indexer = new Indexer();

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

    autoChooser = new LoggedNetworkChooser<>("Auto Choices");
    autoChooser.addDefault("Do nothing", Commands.none());

    configureButtonBindings();
  }

  private void configureButtonBindings() {
    drive.setDefaultCommand(
        DriveCommands.joystickDrive(
            drive, () -> -driver.getLeftY(), () -> -driver.getLeftX(), () -> -driver.getRightX()));

    // Menu (the old Start button): the way the robot faces now becomes "forward"
    driver
        .menu()
        .onTrue(
            Commands.runOnce(
                    () ->
                        drive.setPose(
                            new Pose2d(drive.getPose().getTranslation(), Rotation2d.ZERO)),
                    drive)
                .ignoringDisable(true));

    // The indexer runs while the right bumper is held
    driver.rightBumper().whileTrue(indexer.run());

    // M1: View (the old Back button) runs the arm and elevator self-test (a disable stops it)
    driver.view().onTrue(SelfTest.m1(mechanisms.arm(), mechanisms.elevator()));

    // Scoring: one trigger each, the whole job
    driver
        .leftTrigger()
        .onTrue(Scoring.intake(mechanisms.arm(), mechanisms.intakeRoller(), indexer));
    driver
        .rightTrigger()
        .onTrue(
            Scoring.shootSelected(
                mechanisms.elevator(), mechanisms.shooter(), indexer, mechanisms.shotSelector()));
  }

  public Command getAutonomousCommand() {
    return autoChooser.get();
  }
}
