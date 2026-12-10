package frccourse.world;

import edu.wpi.first.math.geometry.Pose3d;

/**
 * Where {@link World#publish(TruthSink)} writes the world's state, so robot code can log it next to
 * its own data (the template's {@code CourseHooks} implements it with AdvantageKit's
 * {@code Logger.recordOutput}, under {@code World/...}). The world itself has no logging library.
 */
public interface TruthSink {
  void put(String key, double value);

  void put(String key, boolean value);

  void put(String key, Pose3d... poses);
}
