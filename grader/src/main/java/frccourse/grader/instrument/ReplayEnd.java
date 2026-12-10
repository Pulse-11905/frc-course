package frccourse.grader.instrument;

/**
 * Replay mode: AdvantageKit's {@code Logger.periodicBeforeUser()} calls {@code System.exit(0)} when
 * the replayed log ends. The {@link Agent} routes that one call here; during a grader replay run
 * ({@link #active}) it ends the robot's main loop with {@link Finished} instead of the JVM, so the
 * grader can read the replayed log and measure it in the same process (AdvantageKit has already
 * closed its log by then). Anywhere else it exits as before.
 */
public final class ReplayEnd {
  private ReplayEnd() {}

  /** Set by the grader's replay runs. */
  public static volatile boolean active;

  /** Thrown on the robot thread when the replayed log has ended. */
  public static final class Finished extends Error {
    Finished() {
      super("AdvantageKit replay reached the end of the log", null, false, false);
    }
  }

  public static void exit(int status) {
    if (active) throw new Finished();
    System.exit(status);
  }
}
