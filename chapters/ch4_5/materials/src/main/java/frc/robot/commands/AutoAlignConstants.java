package frc.robot.commands;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;

/**
 * Where auto-align takes the robot, and when it may shoot from there (chapter 4.5). Given by the
 * course: don't edit it.
 */
public final class AutoAlignConstants {
  /** The scoring pose: 2 m in front of the goal, facing it (the shooter fires out of the front). */
  public static final Pose2d SCORING_POSE = new Pose2d(2.0, 3.0, Rotation2d.k180deg);

  /** The pose gate: the estimate within this distance of the scoring pose (m) ... */
  public static final double POSE_TOLERANCE_M = 0.05;

  /** ... and this heading (deg). */
  public static final double HEADING_TOLERANCE_DEG = 2.0;

  /** The vision gate: a vision measurement accepted no longer ago than this (s). */
  public static final double FRESH_VISION_S = 0.5;

  private AutoAlignConstants() {}
}
