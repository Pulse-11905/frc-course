package frccourse.grader.instrument;

import java.util.List;

/**
 * Counters the {@link Agent} calls. Only calls made on the robot's main thread, from code in the
 * watched package, count; calls Phoenix makes internally (one overload delegating to another, a
 * refreshing getter's own refresh) are attributed to the student code that started them, once.
 */
public final class CallCounter {
  private CallCounter() {}

  public static volatile boolean agentLoaded;
  private static volatile Thread robotThread;
  private static volatile String watchPrefix;
  private static int refreshAll;
  private static int refresh;
  private static final StackWalker WALKER = StackWalker.getInstance();

  /** Start counting calls from {@code packagePrefix} made on {@code thread}. */
  public static void watch(Thread thread, String packagePrefix) {
    robotThread = thread;
    watchPrefix = packagePrefix == null ? null : packagePrefix + ".";
  }

  public static void refreshAll() {
    if (fromWatched()) refreshAll++;
  }

  public static void refresh() {
    if (fromWatched()) refresh++;
  }

  private static boolean fromWatched() {
    if (watchPrefix == null || Thread.currentThread() != robotThread) return false;
    String owner =
        WALKER.walk(
            frames -> {
              List<StackWalker.StackFrame> fs = frames.skip(3).limit(24).toList();
              for (StackWalker.StackFrame f : fs) {
                String c = f.getClassName();
                if (c.startsWith("com.ctre.")) {
                  String m = f.getMethodName();
                  if (m.equals("refreshAll") || m.equals("waitForAll") || m.equals("refresh")) {
                    return null; // inside another counted call: count that one only
                  }
                  continue;
                }
                return c;
              }
              return null;
            });
    return owner != null && owner.startsWith(watchPrefix);
  }

  /** Counts since the last call, then reset: {refreshAll, refresh}. Robot thread only. */
  public static int[] takeCounts() {
    int[] out = {refreshAll, refresh};
    refreshAll = 0;
    refresh = 0;
    return out;
  }
}
