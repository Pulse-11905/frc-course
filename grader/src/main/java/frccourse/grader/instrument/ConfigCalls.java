package frccourse.grader.instrument;

import java.util.ArrayList;
import java.util.List;

/**
 * When the robot's code was inside a Talon configuration call ({@code TalonFXConfigurator.apply} or
 * {@code refresh}; the {@link Agent} calls {@link #enter()} / {@link #exit()} around them): such a
 * call waits on Phoenix's simulator, and on GitHub's runners the world's physics thread and the
 * Talons' control could stall behind it (5.1's planted per-loop configuration applies). Host-stall
 * detection explains gaps in these windows as the code's own. The grader's own threads ({@code
 * course-*}, and {@code main}, which runs the script) aren't recorded. Windows in {@link System#nanoTime()}; bounded.
 */
public final class ConfigCalls {
  private ConfigCalls() {}

  private static final ThreadLocal<long[]> START = ThreadLocal.withInitial(() -> new long[] {-1, 0});
  private static final List<long[]> WINDOWS = new ArrayList<>();

  public static void enter() {
    long[] s = START.get();
    if (s[1]++ == 0) s[0] = harness(Thread.currentThread().getName()) ? -1 : System.nanoTime();
  }

  /** The grader's own threads: the world's ({@code course-*}) and the script runner ({@code main}). */
  static boolean harness(String thread) {
    return thread.startsWith("course-") || thread.equals("main");
  }

  public static void exit() {
    long[] s = START.get();
    if (s[1] > 0 && --s[1] == 0 && s[0] >= 0) {
      synchronized (WINDOWS) {
        if (WINDOWS.size() < 20_000) WINDOWS.add(new long[] {s[0], System.nanoTime()});
      }
    }
  }

  /** {start, end} nanoTime of every finished call so far. */
  public static List<long[]> windows() {
    synchronized (WINDOWS) {
      return List.copyOf(WINDOWS);
    }
  }
}
