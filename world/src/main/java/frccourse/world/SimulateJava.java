package frccourse.world;

/**
 * Entry point for a normal {@code ./gradlew run} session (2026: {@code simulateJava}): the template's {@code
 * CourseHooks} calls {@link #startIfSimulating()} in SIM mode, so the course robot's mechanisms move
 * when the robot drives them and show up in AdvantageScope. Graded runs never use this (the grader
 * builds its own world with the scenario's features, and sets {@code course.harness}).
 */
public final class SimulateJava {
  private SimulateJava() {}

  static boolean classPresent(String name) {
    try {
      Class.forName(name, false, Thread.currentThread().getContextClassLoader());
      return true;
    } catch (ClassNotFoundException | LinkageError e) {
      return false;
    }
  }

  /**
   * Start a real-time world with the default features, once. Returns it (or the running one). Like
   * the graded scenarios, it follows the course: the as-built arm from chapter 1.5 (whose materials
   * add {@code LoggedTunableNumber}), vision from 4.1 (PhotonLib on the classpath).
   */
  public static synchronized World startIfSimulating() {
    if (World.current() != null) return World.current();
    if (System.getProperty("course.harness") != null) return null;
    World w =
        World.builder()
            .mode(World.Mode.REALTIME)
            .seed(System.nanoTime())
            .recordSeconds(5, 50)
            .vision(frccourse.world.vision.VisionWorlds.photonLibPresent()) // from chapter 4.1
            .asBuiltArm(classPresent("frc.robot.util.LoggedTunableNumber")) // from chapter 1.5
            .build();
    w.makeCurrent();
    w.start();
    return w;
  }
}
