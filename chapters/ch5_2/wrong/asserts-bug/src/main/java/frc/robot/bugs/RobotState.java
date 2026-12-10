// Excerpt from FRC 6328's RobotCode2025Public, commit 974e7033ef66ef02a598d95526b07849e19c8f8f,
// src/main/java/org/littletonrobotics/frc2025/RobotState.java L72-L73, L88, L110-L136.
// Copyright (c) 2025 FRC 6328. MIT License (see package-info.java).

package frc.robot.bugs;

import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Rotation2d;
import org.wpilib.math.geometry.Twist2d;

/**
 * Where the robot thinks it is. Two poses: {@code odometryPose} from the wheels and the gyro only,
 * and {@code estimatedPose}, the same motion plus the vision corrections. The gyro reads 0 at
 * power-on, so {@code gyroOffset} turns its reading into the field heading; {@link #resetPose}
 * changes the offset so the heading becomes the new pose's.
 *
 * <p>Cut for the course: the wheel odometry (here the wheels don't move, only the heading changes),
 * the pose buffer, and the vision math ({@link #addVisionCorrection} just moves the estimate, the
 * way a vision update pulls it).
 *
 * <p>Chapter 5.2: fixed as 6328 fixed it (RobotCode2025Public commit ad39642): the raw gyro angle
 * is the odometry heading minus the offset, not the vision-corrected estimate's, so a reset after a
 * vision correction set the wrong offset.
 */
public class RobotState {
  private Pose2d odometryPose = new Pose2d();
  private Pose2d estimatedPose = new Pose2d();

  // Assume gyro starts at zero
  private Rotation2d gyroOffset = new Rotation2d();

  public Pose2d getOdometryPose() {
    return odometryPose;
  }

  public Pose2d getEstimatedPose() {
    return estimatedPose;
  }

  public void resetPose(Pose2d pose) {
    // Gyro offset is the rotation that maps the old gyro rotation (estimated - offset) to the new
    // frame of rotation
    gyroOffset = pose.getRotation().minus(odometryPose.getRotation().minus(gyroOffset));
    estimatedPose = pose;
    odometryPose = pose;
  }

  /** One loop of odometry: here only the gyro's reading (raw, 0 at power-on). */
  public void addOdometryObservation(Rotation2d gyroAngle) {
    Pose2d lastOdometryPose = odometryPose;
    // Add offset to measured angle
    Rotation2d angle = gyroAngle.plus(gyroOffset);
    odometryPose = new Pose2d(odometryPose.getTranslation(), angle);
    // Calculate diff from last odometry pose and add onto pose estimate
    Twist2d finalTwist = odometryPose.minus(lastOdometryPose).log();
    estimatedPose = estimatedPose.plus(finalTwist.exp());
  }

  /** A vision measurement (simplified): the estimate moves to where the cameras say. */
  public void addVisionCorrection(Pose2d visionPose) {
    estimatedPose = visionPose;
  }
}
