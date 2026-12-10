package frccourse.world.mech;

import frccourse.world.TruthLog;
import frccourse.world.TruthSink;

/**
 * One mechanism of the course robot as the world runs it: ports (motor controllers and sensors) on
 * one side, physics in the middle, truth channels on the other. Runs on the world's thread.
 */
public interface Mechanism {
  /** Read the controllers, step the physics {@code dt} seconds, write the sensors. */
  void tick(double dt);

  /** Write this tick's values into the truth row. */
  void record(TruthLog truth);

  /** Publish the current state for the robot's log (World/... keys). */
  default void publish(TruthSink sink) {}
}
