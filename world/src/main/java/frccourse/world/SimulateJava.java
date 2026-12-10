package frccourse.world;

/**
 * Entry point for a normal {@code ./gradlew simulateJava} session: the template's {@code
 * CourseHooks} calls {@link #startIfSimulating()} in SIM mode, so the course robot's mechanisms move
 * when the robot drives them and show up in AdvantageScope. Graded runs never use this (the grader
 * builds its own world with the scenario's features, and sets {@code course.harness}).
 */
public final class SimulateJava {
  private SimulateJava() {}

  /** Start a real-time world with the default features, once. Returns it (or the running one). */
  public static synchronized World startIfSimulating() {
    if (World.current() != null) return World.current();
    if (System.getProperty("course.harness") != null) return null;
    World w =
        World.builder()
            .mode(World.Mode.REALTIME)
            .seed(System.nanoTime())
            .recordSeconds(5, 50)
            .vision(frccourse.world.vision.VisionWorlds.photonLibPresent()) // from chapter 4.1
            .build();
    w.makeCurrent();
    w.start();
    return w;
  }
}
