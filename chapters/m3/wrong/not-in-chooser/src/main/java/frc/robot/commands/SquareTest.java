package frc.robot.commands;

import edu.wpi.first.math.MathUtil;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.math.geometry.Transform2d;
import edu.wpi.first.math.geometry.Translation2d;
import edu.wpi.first.math.kinematics.ChassisSpeeds;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.drive.Drive;
import java.util.function.Supplier;
import org.littletonrobotics.junction.Logger;

/**
 * Milestone M3: the square test. One command that drives the robot around a {@value #SIDE_M} m
 * square by its own odometry and brings it back to where it started: forward (the way the robot
 * faces when the test starts), left, back, right, holding the heading it started with.
 *
 * <p>Fixed names (the grader reads them, so don't rename them): the auto chooser option {@link
 * #NAME}; the log keys {@code SquareTest/Side} (which side is being driven: 1 to 4) and {@code
 * SquareTest/Done} (true once the robot is back). Use {@link #side(int)} and {@link #done()}.
 */
public final class SquareTest {
  /** The test's name in the auto chooser. */
  public static final String NAME = "Square Test";

  /** The length of each side of the square, in meters. */
  public static final double SIDE_M = 3.0;

  /** Cruise speed along a side: a self-test, not a race (m/s). */
  private static final double MAX_SPEED_MPS = 1.5;

  /** How fast the speed may grow at the start of a side, so the wheels don't slip (m/s²). */
  private static final double MAX_ACCEL_MPS2 = 3.0;

  /**
   * Speed per meter still to go (1/s): near the corner the robot slows down in proportion, so it
   * arrives instead of running past (the robot can't stop in zero distance).
   */
  private static final double KP_PER_S = 2.5;

  /** A corner counts as reached this close to it, by odometry (m). */
  private static final double TOLERANCE_M = 0.02;

  /** Heading hold: turn rate (rad/s) per radian of heading error, and its limit. */
  private static final double HEADING_KP = 5.0;

  private static final double MAX_TURN_RAD_PER_S = 2.0;

  private static final double LOOP_S = 0.02;

  private SquareTest() {}

  /** The whole test: the four sides, then stop. Add it to the auto chooser as {@link #NAME}. */
  public static Command m3(Drive drive) {
    // Where the test starts: the square's first corner, and the heading to hold
    Pose2d[] start = {Pose2d.kZero};
    return Commands.sequence(
            done(false),
            Commands.runOnce(() -> start[0] = drive.getPose()),
            side(1),
            driveTo(drive, () -> corner(start[0], SIDE_M, 0.0), () -> start[0].getRotation()),
            side(2),
            driveTo(drive, () -> corner(start[0], SIDE_M, SIDE_M), () -> start[0].getRotation()),
            side(3),
            driveTo(drive, () -> corner(start[0], 0.0, SIDE_M), () -> start[0].getRotation()),
            side(4),
            driveTo(drive, () -> start[0].getTranslation(), () -> start[0].getRotation()),
            Commands.runOnce(drive::stop, drive),
            done())
        .withName("SquareTest.m3");
  }

  /**
   * A corner of the square, on the field: {@code forwardM} ahead of the start and {@code leftM} to
   * its left, in the frame the robot had when the test started.
   */
  private static Translation2d corner(Pose2d start, double forwardM, double leftM) {
    return start.transformBy(new Transform2d(forwardM, leftM, Rotation2d.kZero)).getTranslation();
  }

  /**
   * Drives straight to {@code target} (field, by odometry) and ends there: speed proportional to
   * the distance left, capped, ramped up at the start; the heading held at {@code heading}.
   */
  private static Command driveTo(
      Drive drive, Supplier<Translation2d> target, Supplier<Rotation2d> heading) {
    double[] lastSpeed = {0.0};
    return Commands.run(
            () -> {
              Pose2d pose = drive.getPose();
              Translation2d toGo = target.get().minus(pose.getTranslation());
              double distance = toGo.getNorm();
              double speed =
                  Math.min(
                      Math.min(MAX_SPEED_MPS, KP_PER_S * distance),
                      lastSpeed[0] + MAX_ACCEL_MPS2 * LOOP_S);
              lastSpeed[0] = speed;
              Translation2d velocity =
                  distance > 1e-6 ? toGo.times(speed / distance) : Translation2d.kZero;
              double omega =
                  MathUtil.clamp(
                      HEADING_KP * heading.get().minus(pose.getRotation()).getRadians(),
                      -MAX_TURN_RAD_PER_S,
                      MAX_TURN_RAD_PER_S);
              Logger.recordOutput("SquareTest/Target", new Pose2d(target.get(), heading.get()));
              Logger.recordOutput("SquareTest/DistanceLeftMeters", distance);
              drive.runVelocity(
                  ChassisSpeeds.fromFieldRelativeSpeeds(
                      velocity.getX(), velocity.getY(), omega, pose.getRotation()));
            },
            drive)
        .beforeStarting(() -> lastSpeed[0] = 0.0)
        .until(() -> target.get().getDistance(drive.getPose().getTranslation()) < TOLERANCE_M);
  }

  /** Logs which side is being driven (1 to 4) as {@code SquareTest/Side}. */
  static Command side(int n) {
    return Commands.runOnce(() -> Logger.recordOutput("SquareTest/Side", n));
  }

  /** Logs {@code SquareTest/Done}: false when the test starts, true when the robot is back. */
  static Command done(boolean isDone) {
    return Commands.runOnce(() -> Logger.recordOutput("SquareTest/Done", isDone));
  }

  /** Logs {@code SquareTest/Done} = true. */
  static Command done() {
    return done(true);
  }
}
