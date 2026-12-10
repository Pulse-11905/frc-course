// Copyright (c) 2021-2026 Littleton Robotics
// http://github.com/Mechanical-Advantage
//
// Use of this source code is governed by a BSD
// license that can be found in the LICENSE file
// at the root directory of this project.

package frc.robot.commands;

// Given by the course (from AdvantageKit's TalonFX swerve template, trimmed to the basic
// field-relative stick drive). Chapter 3.1 adds heading hold, snap-to-angle and the driver's
// perspective (through AllianceFlip).

import edu.wpi.first.math.MathUtil;
import edu.wpi.first.math.controller.PIDController;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.math.geometry.Transform2d;
import edu.wpi.first.math.geometry.Translation2d;
import edu.wpi.first.math.kinematics.ChassisSpeeds;
import edu.wpi.first.wpilibj.Timer;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.drive.Drive;
import frc.robot.util.AllianceFlip;
import java.util.function.DoubleSupplier;
import org.littletonrobotics.junction.Logger;

public class DriveCommands {
  private static final double DEADBAND = 0.1;

  /** Heading controller: rad/s of turn per radian of heading error. */
  private static final double HEADING_KP = 8.0;

  private static final double HEADING_KD = 0.2;

  /** The fastest the heading controller may turn the robot, as a fraction of its top turn rate. */
  private static final double HEADING_MAX_FRACTION = 0.6;

  /**
   * After the driver lets go of the turn stick, wait this long before taking the heading to hold:
   * the robot is still turning, and holding the heading of the moment of release would pull it
   * back.
   */
  private static final double HOLD_DELAY_S = 0.25;

  private DriveCommands() {}

  private static Translation2d getLinearVelocityFromJoysticks(double x, double y) {
    // Apply deadband
    double linearMagnitude = MathUtil.applyDeadband(Math.hypot(x, y), DEADBAND);
    Rotation2d linearDirection = new Rotation2d(Math.atan2(y, x));

    // Square magnitude for more precise control
    linearMagnitude = linearMagnitude * linearMagnitude;

    // Return new linear velocity
    return new Pose2d(Translation2d.kZero, linearDirection)
        .transformBy(new Transform2d(linearMagnitude, 0.0, Rotation2d.kZero))
        .getTranslation();
  }

  /** A heading controller that takes the short way round (angles wrap at ±π). */
  private static PIDController headingController() {
    PIDController pid = new PIDController(HEADING_KP, 0.0, HEADING_KD);
    pid.enableContinuousInput(-Math.PI, Math.PI);
    return pid;
  }

  /** Turn rate (rad/s) toward {@code target}, limited. */
  private static double turnToward(Drive drive, PIDController pid, Rotation2d target) {
    double max = drive.getMaxAngularSpeedRadPerSec() * HEADING_MAX_FRACTION;
    Logger.recordOutput("DriveCommands/HeadingTargetDegrees", target.getDegrees());
    return MathUtil.clamp(
        pid.calculate(drive.getRotation().getRadians(), target.getRadians()), -max, max);
  }

  /**
   * Sends driver-perspective speeds: "forward" is away from the driver's own wall, whichever
   * alliance the robot is on (AllianceFlip turns blue's forward into red's).
   */
  private static void driveFromDriver(Drive drive, Translation2d linear, double omegaRadPerSec) {
    ChassisSpeeds speeds =
        new ChassisSpeeds(
            linear.getX() * drive.getMaxLinearSpeedMetersPerSec(),
            linear.getY() * drive.getMaxLinearSpeedMetersPerSec(),
            omegaRadPerSec);
    Rotation2d driverForward = AllianceFlip.apply(Rotation2d.kZero);
    drive.runVelocity(
        ChassisSpeeds.fromFieldRelativeSpeeds(speeds, drive.getRotation().minus(driverForward)));
  }

  /**
   * Field relative drive command using two joysticks (controlling linear and angular velocities),
   * with heading hold: when the turn stick is let go, the robot keeps the heading it settles at.
   */
  public static Command joystickDrive(
      Drive drive,
      DoubleSupplier xSupplier,
      DoubleSupplier ySupplier,
      DoubleSupplier omegaSupplier) {
    PIDController pid = headingController();
    Timer sinceTurn = new Timer();
    Rotation2d[] held = {null}; // the heading being held; null while the driver turns
    return Commands.run(
            () -> {
              Translation2d linear =
                  getLinearVelocityFromJoysticks(xSupplier.getAsDouble(), ySupplier.getAsDouble());

              // Apply rotation deadband, square it for more precise control
              double omega = MathUtil.applyDeadband(omegaSupplier.getAsDouble(), DEADBAND);
              omega = Math.copySign(omega * omega, omega);

              double omegaRadPerSec;
              if (omega != 0.0) {
                // The driver turns: follow the stick, forget any held heading
                held[0] = null;
                sinceTurn.restart();
                omegaRadPerSec = omega * drive.getMaxAngularSpeedRadPerSec();
              } else if (held[0] == null) {
                // Just let go: let the turn die out, then hold wherever the robot settled
                omegaRadPerSec = 0.0;
                if (sinceTurn.hasElapsed(HOLD_DELAY_S)) {
                  held[0] = drive.getRotation();
                  pid.reset();
                }
              } else {
                omegaRadPerSec = turnToward(drive, pid, held[0]);
              }
              Logger.recordOutput("DriveCommands/HoldingHeading", held[0] != null);
              driveFromDriver(drive, linear, omegaRadPerSec);
            },
            drive)
        .beforeStarting(
            () -> {
              // Starting (enable, or after a snap): hold the heading the robot has now
              held[0] = drive.getRotation();
              pid.reset();
            });
  }

  /**
   * While held: turn to the angle in {@link SnapAngles} nearest the robot's heading when it
   * started, the short way round, while the left stick still drives.
   */
  public static Command snapToNearest(
      Drive drive, DoubleSupplier xSupplier, DoubleSupplier ySupplier) {
    PIDController pid = headingController();
    Rotation2d[] target = {Rotation2d.kZero};
    return Commands.run(
            () ->
                driveFromDriver(
                    drive,
                    getLinearVelocityFromJoysticks(
                        xSupplier.getAsDouble(), ySupplier.getAsDouble()),
                    turnToward(drive, pid, target[0])),
            drive)
        .beforeStarting(
            () -> {
              target[0] = nearest(drive.getRotation());
              pid.reset();
            });
  }

  /** The angle in the set closest to {@code heading} (both through the alliance helper). */
  private static Rotation2d nearest(Rotation2d heading) {
    Rotation2d best = Rotation2d.kZero;
    double bestError = Double.POSITIVE_INFINITY;
    for (Rotation2d angle : SnapAngles.all()) {
      Rotation2d a = AllianceFlip.apply(angle);
      double error = Math.abs(a.minus(heading).getRadians()); // minus() wraps to ±π
      if (error < bestError) {
        bestError = error;
        best = a;
      }
    }
    return best;
  }
}
