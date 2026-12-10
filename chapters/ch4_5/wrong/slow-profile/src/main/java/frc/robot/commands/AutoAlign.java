package frc.robot.commands;

import edu.wpi.first.math.controller.ProfiledPIDController;
import edu.wpi.first.math.filter.Debouncer;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Translation2d;
import edu.wpi.first.math.kinematics.ChassisSpeeds;
import edu.wpi.first.math.trajectory.TrapezoidProfile;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.drive.Drive;
import frc.robot.subsystems.shooter.Shooter;
import frc.robot.subsystems.shooter.ShotConstants;
import frc.robot.subsystems.shooter.ShotTable;
import frc.robot.subsystems.vision.Vision;
import frc.robot.util.Automation;
import org.littletonrobotics.junction.Logger;

/**
 * Drive to the scoring pose and shoot when every gate is open (chapter 4.5). You write it; bind it
 * to the driver's POV right (held) in {@code RobotContainer}.
 *
 * <p>Log each gate every loop while it runs: {@code AutoAlign/Gates/PoseInTolerance}, {@code
 * AutoAlign/Gates/AtSpeed}, {@code AutoAlign/Gates/FreshVision}, and {@code AutoAlign/Ready} (all
 * three).
 *
 * <p>The shot is your {@link HighShot} (chapter 4.3): {@code at(rpm, alsoReady)} gets the
 * superstructure and the flywheel ready on the way and feeds the ball only once {@code alsoReady}
 * (here: every gate) is true. The flywheel's gate is your shooter's {@code ready()} (chapter 2.5).
 */
public final class AutoAlign {
  // Distance to the target: a trapezoid profile (m/s, m/s²) under the drive's limits, plus P on
  // what's left of the error
  private static final double MAX_SPEED_MPS = 0.5;
  private static final double MAX_ACCEL_MPS2 = 0.75;
  private static final double DRIVE_KP = 3.0;
  // Heading: the same, in rad/s and rad/s²
  private static final double MAX_TURN_RAD_PER_S = 6.0;
  private static final double MAX_TURN_ACCEL_RAD_PER_S2 = 12.0;
  private static final double TURN_KP = 5.0;
  /** The pose gate must hold this long (s) before it counts: no shooting while passing through. */
  private static final double POSE_SETTLE_S = 0.1;

  private AutoAlign() {}

  /** Chapter 4.5 tasks 2–3. */
  public static Command alignAndShoot(
      Drive drive, Vision vision, Shooter shooter, HighShot highShot) {
    Pose2d target = AutoAlignConstants.SCORING_POSE;
    ProfiledPIDController distance =
        new ProfiledPIDController(
            DRIVE_KP, 0, 0, new TrapezoidProfile.Constraints(MAX_SPEED_MPS, MAX_ACCEL_MPS2));
    ProfiledPIDController heading =
        new ProfiledPIDController(
            TURN_KP,
            0,
            0,
            new TrapezoidProfile.Constraints(MAX_TURN_RAD_PER_S, MAX_TURN_ACCEL_RAD_PER_S2));
    heading.enableContinuousInput(-Math.PI, Math.PI);
    Debouncer poseSettled = new Debouncer(POSE_SETTLE_S, Debouncer.DebounceType.kRising);

    // Drive to the pose: the profile brings the distance to zero along the straight line, and the
    // heading to the target's, at the same time. Runs until the command ends (holds the pose).
    Command driveToPose =
        Commands.runOnce(
                () -> {
                  Pose2d pose = drive.getPose();
                  distance.reset(pose.getTranslation().getDistance(target.getTranslation()));
                  heading.reset(pose.getRotation().getRadians());
                  poseSettled.calculate(false);
                })
            .andThen(
                drive.run(
                    () -> {
                      Pose2d pose = drive.getPose();
                      Translation2d fromTarget =
                          pose.getTranslation().minus(target.getTranslation());
                      double d = fromTarget.getNorm();
                      // negative = toward the target, along the line from it to the robot
                      double speed = distance.calculate(d, 0.0) + distance.getSetpoint().velocity;
                      Translation2d velocity =
                          d > 1e-6 ? fromTarget.div(d).times(speed) : Translation2d.kZero;
                      double omega =
                          heading.calculate(
                                  pose.getRotation().getRadians(),
                                  target.getRotation().getRadians())
                              + heading.getSetpoint().velocity;
                      drive.runVelocity(
                          ChassisSpeeds.fromFieldRelativeSpeeds(
                              velocity.getX(), velocity.getY(), omega, pose.getRotation()));
                    }));

    // The gates, checked and logged every loop while the command runs (not only once the
    // flywheel and the elevator are ready), so the log always says which gate is closed
    boolean[] ready = {false};
    Command gates =
        Commands.run(
            () -> {
              Pose2d pose = drive.getPose();
              boolean poseOk =
                  poseSettled.calculate(
                      pose.getTranslation().getDistance(target.getTranslation())
                              < AutoAlignConstants.POSE_TOLERANCE_M
                          && Math.abs(pose.getRotation().minus(target.getRotation()).getDegrees())
                              < AutoAlignConstants.HEADING_TOLERANCE_DEG);
              boolean atSpeed = shooter.ready();
              boolean freshVision =
                  vision.secondsSinceAccepted() < AutoAlignConstants.FRESH_VISION_S;
              ready[0] = poseOk && atSpeed && freshVision;
              Logger.recordOutput("AutoAlign/Gates/PoseInTolerance", poseOk);
              Logger.recordOutput("AutoAlign/Gates/AtSpeed", atSpeed);
              Logger.recordOutput("AutoAlign/Gates/FreshVision", freshVision);
              Logger.recordOutput("AutoAlign/Ready", ready[0]);
            });

    // The shot at the table's RPM for the scoring pose, fed only when every gate is open; the
    // command ends when the shot has gone (or at once without a ball)
    double rpm = ShotTable.rpmFor(target.getTranslation().getDistance(ShotConstants.GOAL));
    return Commands.runOnce(() -> ready[0] = false)
        .andThen(Commands.deadline(highShot.at(rpm, () -> ready[0]), driveToPose, gates))
        // An automatic feature (it drives the robot by itself): it stands down while the driver has
        // automation off (chapter 3.2), like the heading hold and the snap
        .onlyIf(Automation::enabled)
        .withName("AutoAlign");
  }
}
