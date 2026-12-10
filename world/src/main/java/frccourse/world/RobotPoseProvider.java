package frccourse.world;

import edu.wpi.first.math.geometry.Pose2d;

/**
 * Where the robot is on the course field (true pose, meters / field frame). The game-piece rules use
 * it (pickup zone, distance to the goal). Until the drive world (v3, maple-sim) provides it, a
 * scenario sets a fixed pose: {@link #fixed(Pose2d)}.
 */
@FunctionalInterface
public interface RobotPoseProvider {
  Pose2d pose();

  static RobotPoseProvider fixed(Pose2d pose) {
    return () -> pose;
  }
}
