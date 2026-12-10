// Excerpt from FRC 6328's RobotCode2023, commit 99e302d849ee7e9c9e75041a7bc8e7c31af57be2,
// src/main/java/org/littletonrobotics/frc2023/commands/DriveWithJoysticks.java L27-L29, L127-L148.
// Copyright (c) 2023 FRC 6328. MIT License (see package-info.java).

package frc.robot.bugs;

import edu.wpi.first.math.MathUtil;
import edu.wpi.first.math.kinematics.ChassisSpeeds;
import edu.wpi.first.math.util.Units;

/**
 * The drive command's speed limits while the arm is out. 6328's 2023 robot had a long arm: the
 * further it was extended (0 = retracted, 1 = fully out), the gentler the robot had to accelerate
 * and turn, or it would tip. So the acceleration and turning limits are interpolated between a
 * "retracted" and a "fully extended" value.
 *
 * <p>Chapter 5.2: fixed as 6328 fixed it (RobotCode2023 commit 8603ca8): the turning limit's two
 * ends were swapped, so the robot turned slowest with the arm in and fastest with it out. (The same
 * commit also raised the fully-extended limit from 45° to 90°; that's tuning, not the bug.)
 */
public final class TurnLimit {
  private TurnLimit() {}

  public static final double minExtensionMaxLinearAcceleration = Units.inchesToMeters(900.0);
  public static final double fullExtensionMaxLinearAcceleration = Units.inchesToMeters(200.0);
  public static final double fullExtensionMaxAngularVelocity = Units.degreesToRadians(45.0);

  /** The robot loop's period (Constants.loopPeriodSecs in the original). */
  public static final double loopPeriodSecs = 0.02;

  /**
   * Limit the requested speeds for this loop.
   *
   * @param speeds what the driver asks for now
   * @param lastSpeeds what was sent last loop
   * @param armExtensionPercent how far the arm is out, 0 to 1
   * @param maxAngularSpeedRadPerSec the drive's top turning speed
   */
  public static ChassisSpeeds limit(
      ChassisSpeeds speeds,
      ChassisSpeeds lastSpeeds,
      double armExtensionPercent,
      double maxAngularSpeedRadPerSec) {
    // Apply acceleration and velocity limits based on arm extension
    double maxLinearAcceleration =
        MathUtil.interpolate(
            minExtensionMaxLinearAcceleration,
            fullExtensionMaxLinearAcceleration,
            armExtensionPercent);
    double maxAngularVelocity =
        MathUtil.interpolate(
            maxAngularSpeedRadPerSec, fullExtensionMaxAngularVelocity, armExtensionPercent);
    speeds =
        new ChassisSpeeds(
            MathUtil.clamp(
                speeds.vxMetersPerSecond,
                lastSpeeds.vxMetersPerSecond - maxLinearAcceleration * loopPeriodSecs,
                lastSpeeds.vxMetersPerSecond + maxLinearAcceleration * loopPeriodSecs),
            MathUtil.clamp(
                speeds.vyMetersPerSecond,
                lastSpeeds.vyMetersPerSecond - maxLinearAcceleration * loopPeriodSecs,
                lastSpeeds.vyMetersPerSecond + maxLinearAcceleration * loopPeriodSecs),
            MathUtil.clamp(speeds.omegaRadiansPerSecond, -maxAngularVelocity, maxAngularVelocity));
    return speeds;
  }
}
