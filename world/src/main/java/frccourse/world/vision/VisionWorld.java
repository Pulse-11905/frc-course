package frccourse.world.vision;

import frccourse.world.RobotPoseProvider;

/**
 * Extension point for the vision world (v4, PhotonVision sim). Not implemented yet.
 *
 * <p>The v4 implementation lives in this package, builds PhotonLib's {@code VisionSystemSim} with
 * the cameras from robot-spec {@code vision.cameras} and the AprilTags from {@code
 * field.aprilTags}, and updates it from the world's true robot pose. It must run on the robot
 * thread's cadence (PhotonLib's sim publishes over NetworkTables), so the world calls {@link
 * #periodic()} from {@code World.publish} (the robot loop), not from the 1 ms physics thread.
 * Fault hooks for 4.2 (bad frames, a far tag flickering) go here too.
 */
public interface VisionWorld {
  /** Called once per robot loop with the true pose source. */
  void periodic();

  /** Set up with where the robot really is. */
  void attach(RobotPoseProvider truePose);
}
