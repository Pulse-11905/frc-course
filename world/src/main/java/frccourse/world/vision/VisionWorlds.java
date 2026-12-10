package frccourse.world.vision;

import frccourse.world.RobotSpec;

/**
 * Creates the vision world without the caller (the {@code World}) touching a PhotonLib class: the
 * world loads in robot projects without the photonlib vendordep (before chapter 4.1), and only a
 * scenario that turns vision on needs PhotonLib.
 */
public final class VisionWorlds {
  private VisionWorlds() {}

  /** True when PhotonLib (the photonlib vendordep) is on the classpath. */
  public static boolean photonLibPresent() {
    try {
      Class.forName("org.photonvision.simulation.VisionSystemSim", false, VisionWorlds.class.getClassLoader());
      return true;
    } catch (ClassNotFoundException | LinkageError e) {
      return false;
    }
  }

  /** PhotonLib's camera simulation for robot-spec's cameras and the course field's tags. */
  public static VisionWorld photon(RobotSpec spec, long seed) {
    if (!photonLibPresent()) {
      throw new IllegalStateException(
          "vision needs PhotonLib: the robot project must have vendordeps/photonlib.json (chapter 4.1's materials)");
    }
    return new PhotonVisionWorld(spec, seed);
  }
}
