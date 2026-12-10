package frc.robot.auto;

import static edu.wpi.first.units.Units.MetersPerSecond;

import com.pathplanner.lib.auto.AutoBuilder;
import com.pathplanner.lib.auto.NamedCommands;
import com.pathplanner.lib.commands.FollowPathCommand;
import com.pathplanner.lib.commands.PathPlannerAuto;
import com.pathplanner.lib.config.ModuleConfig;
import com.pathplanner.lib.config.PIDConstants;
import com.pathplanner.lib.config.RobotConfig;
import com.pathplanner.lib.controllers.PPHolonomicDriveController;
import com.pathplanner.lib.util.FlippingUtil;
import com.pathplanner.lib.util.PathPlannerLogging;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.system.plant.DCMotor;
import edu.wpi.first.wpilibj.DriverStation;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.CommandScheduler;
import frc.robot.generated.TunerConstants;
import frc.robot.subsystems.drive.Drive;
import java.util.function.BooleanSupplier;
import org.littletonrobotics.junction.Logger;

/**
 * The robot's only door to PathPlannerLib (chapter 4.4). Given by the course: don't edit it.
 *
 * <p>Every PathPlannerLib call the robot makes goes through these three methods, so nothing else
 * imports {@code com.pathplanner}. PathPlannerLib changes between seasons (its 2027 version moves
 * things around); when it does, this file changes and the rest of the robot doesn't (chapter 5.4).
 *
 * <ol>
 *   <li>{@link #configure}: once, first. The drive becomes PathPlanner's: the robot's mass, inertia
 *       and modules (robot-spec.yml), the path-following controller, the course field's size and
 *       flipping rule, and which alliance flips the paths. Logs the active path ({@code
 *       Odometry/Trajectory}) and the pose the robot is chasing ({@code
 *       Odometry/TrajectorySetpoint}; the grader reads this key).
 *   <li>{@link #registerCommand}: tell PathPlanner which command a name in an auto or an event
 *       marker means. Before any auto is built.
 *   <li>{@link #auto}: the command for an auto drawn in the PathPlanner app ({@code
 *       src/main/deploy/pathplanner/autos/<name>.auto}).
 * </ol>
 */
public final class PathPlannerSeam {
  private PathPlannerSeam() {}

  /** robot-spec.yml {@code robot.massKg}. */
  static final double ROBOT_MASS_KG = 52.0;

  /** m·(L² + W²)/12 for the 0.86 m square robot: a uniform box, as the simulator models it. */
  static final double ROBOT_MOI_KG_M2 = 6.41;

  /** robot-spec.yml {@code drivetrain.wheelCoefFriction}. */
  static final double WHEEL_COF = 1.2;

  /** The course field (robot-spec.yml {@code field}), not the season's. */
  static final double FIELD_LENGTH_M = 8.0;

  static final double FIELD_WIDTH_M = 6.0;

  /** Path-following feedback: m/s per m of position error, rad/s per rad of heading error. */
  static final double TRANSLATION_KP = 5.0;

  static final double ROTATION_KP = 5.0;

  /** What PathPlanner needs to know about the robot (keep it equal to settings.json's values). */
  static final RobotConfig CONFIG =
      new RobotConfig(
          ROBOT_MASS_KG,
          ROBOT_MOI_KG_M2,
          new ModuleConfig(
              TunerConstants.FrontLeft.WheelRadius,
              TunerConstants.kSpeedAt12Volts.in(MetersPerSecond),
              WHEEL_COF,
              DCMotor.getKrakenX60(1).withReduction(TunerConstants.FrontLeft.DriveMotorGearRatio),
              TunerConstants.FrontLeft.SlipCurrent,
              1),
          Drive.getModuleTranslations());

  private static boolean configured = false;

  /**
   * Hands the drive to PathPlanner. Call it once, before {@link #auto}.
   *
   * @param drive the drive: PathPlanner reads its pose and speeds and drives it
   * @param isRed true when the paths must be flipped for the red alliance (chapter 3.1's alliance
   *     helper); asked every time a path starts, never remembered
   */
  public static void configure(Drive drive, BooleanSupplier isRed) {
    FlippingUtil.fieldSizeX = FIELD_LENGTH_M;
    FlippingUtil.fieldSizeY = FIELD_WIDTH_M;
    // The course field is the same seen from either end: red's view is blue's turned 180° about
    // the field's center (the alliance helper's rule)
    FlippingUtil.symmetryType = FlippingUtil.FieldSymmetry.kRotational;
    AutoBuilder.configure(
        drive::getPose,
        drive::setPose,
        drive::getChassisSpeeds,
        drive::runVelocity,
        new PPHolonomicDriveController(
            new PIDConstants(TRANSLATION_KP, 0.0, 0.0), new PIDConstants(ROTATION_KP, 0.0, 0.0)),
        CONFIG,
        isRed,
        drive);
    // Logged only while enabled: the warm-up below follows a made-up path while disabled
    PathPlannerLogging.setLogActivePathCallback(
        path -> {
          if (DriverStation.isEnabled()) {
            Logger.recordOutput("Odometry/Trajectory", path.toArray(new Pose2d[0]));
          }
        });
    PathPlannerLogging.setLogTargetPoseCallback(
        target -> {
          if (DriverStation.isEnabled()) {
            Logger.recordOutput("Odometry/TrajectorySetpoint", target);
          }
        });
    // The first path a program follows is slow (classes load, code warms up): follow a made-up
    // path once now, while disabled, so the first real one starts on time
    CommandScheduler.getInstance().schedule(FollowPathCommand.warmupCommand());
    configured = true;
  }

  /**
   * Tells PathPlanner which command {@code name} means, in autos and in event markers. Register
   * every name before {@link #auto}: an auto looks its names up when it is built, and a name it
   * doesn't know runs nothing (PathPlanner prints a warning).
   */
  public static void registerCommand(String name, Command command) {
    NamedCommands.registerCommand(name, command);
  }

  /** The auto {@code name} from the PathPlanner app, as a command. */
  public static Command auto(String name) {
    if (!configured) {
      throw new IllegalStateException(
          "PathPlannerSeam.configure(drive, ...) must run before PathPlannerSeam.auto(\""
              + name
              + "\")");
    }
    return new PathPlannerAuto(name);
  }
}
