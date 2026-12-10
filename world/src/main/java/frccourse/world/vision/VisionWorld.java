package frccourse.world.vision;

import edu.wpi.first.math.geometry.Pose2d;
import frccourse.world.Fault;
import frccourse.world.RobotPoseProvider;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import java.util.List;

/**
 * The vision world (v4): the robot's cameras looking at the course field's AprilTags from the
 * robot's <em>true</em> pose. The implementation is {@link PhotonVisionWorld} (PhotonLib's
 * simulation publishing over NetworkTables under each camera's name, exactly as a PhotonVision
 * coprocessor would), so the robot's real vision IO ({@code new PhotonCamera("front")}) runs
 * unchanged in SIM. Create it with {@link VisionWorlds#photon}; the world does that when a scenario
 * turns {@code World.Builder.vision(true)} on.
 *
 * <p>Threads: {@link #periodic()} processes every frame that is due (camera fps + latency); the
 * real-time world calls it from its own vision thread every 5 ms (a coprocessor isn't slowed by a
 * stalled robot loop), the stepped world after each {@code step()}.
 */
public interface VisionWorld {
  /** Where the robot really is (the drive world). */
  void attach(RobotPoseProvider truePose);

  /** Process and publish every frame that is due now. */
  void periodic();

  default void registerChannels(TruthLog truth) {}

  /** World thread, every tick: the vision channels' current values. */
  default void record(TruthLog truth) {}

  /** Robot loop: AdvantageScope keys under {@code World/Vision/...}. */
  default void publish(TruthSink sink) {}

  /** {@link Fault.VisionBadFrames}, {@link Fault.CameraDead}. */
  default void apply(Fault f) {}

  default void clear(Fault f) {}

  /** Every frame the cameras published so far (truth: what each camera really reported). */
  List<Frame> frames();

  /**
   * One published frame.
   *
   * @param publishUs when it reached NetworkTables (FPGA µs)
   * @param captureUs the capture timestamp the frame reports (FPGA µs; a STALE frame lies)
   * @param camera camera name
   * @param tagIds the tags in the frame
   * @param badFrame the injected bad-frame kind, or null for an honest frame
   * @param truePose the robot's true pose when the image was really taken
   * @param impliedPose the robot pose this frame implies (multi-tag, else the best single-tag
   *     solution), or null without tags
   * @param ambiguity the single-tag pose ambiguity (0 for multi-tag frames)
   */
  record Frame(
      long publishUs,
      long captureUs,
      String camera,
      int[] tagIds,
      Fault.BadFrame badFrame,
      Pose2d truePose,
      Pose2d impliedPose,
      double ambiguity) {
    /** Distance between the implied and the true pose (m); NaN without tags. */
    public double errorM() {
      return impliedPose == null ? Double.NaN : impliedPose.getTranslation().getDistance(truePose.getTranslation());
    }
  }
}
