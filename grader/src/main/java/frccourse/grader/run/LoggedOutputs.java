package frccourse.grader.run;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The robot's AdvantageKit outputs, watched while a scenario runs ({@code
 * DsScript.waitUntilLogged}): an extra {@code LogDataReceiver} next to the robot's own WPILOG writer,
 * added with {@code Logger.addDataReceiver} before the robot is constructed (the robot's constructor
 * calls {@code Logger.start()}, after which receivers can't be added). It keeps, per watched key
 * under {@code /RealOutputs/}, every change of the value with its log timestamp (FPGA µs: the same
 * clock as the script and the log the metrics read). Reached by reflection: the grader is compiled
 * without AdvantageKit (AdvantageKit's own source: {@code LogDataReceiver.putTable(LogTable)},
 * {@code LogTable.getTimestamp()}, {@code LogTable.get(String, String)}).
 */
public final class LoggedOutputs {
  /** One change: the log time (µs) and the new value. */
  public record Change(long timeUs, String value) {}

  private final Set<String> keys;
  private final Map<String, List<Change>> changes = new LinkedHashMap<>();
  private volatile boolean attached;
  private Method getTimestamp;
  private Method getString;

  LoggedOutputs(Set<String> keys) {
    this.keys = keys;
    for (String k : keys) changes.put(k, new ArrayList<>());
  }

  /**
   * Watch {@code keys}; never throws. When AdvantageKit isn't there or its API differs, {@link
   * #attached()} is false and the waits run their whole timeout (the old fixed-length behavior).
   */
  public static LoggedOutputs install(Set<String> keys) {
    LoggedOutputs w = new LoggedOutputs(keys);
    try {
      Class<?> logger = Class.forName("org.littletonrobotics.junction.Logger");
      Class<?> receiver = Class.forName("org.littletonrobotics.junction.LogDataReceiver");
      InvocationHandler h = (proxy, m, args) -> switch (m.getName()) {
        case "putTable" -> {
          w.put(args[0]);
          yield null;
        }
        case "hashCode" -> System.identityHashCode(proxy);
        case "equals" -> proxy == args[0];
        case "toString" -> "course LoggedOutputs " + keys;
        default -> null; // start(), end()
      };
      Object proxy = Proxy.newProxyInstance(receiver.getClassLoader(), new Class<?>[] {receiver}, h);
      logger.getMethod("addDataReceiver", receiver).invoke(null, proxy);
      w.attached = true;
    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
      System.out.println("[course] can't watch the robot's logged outputs (" + e + "); waits on them run to"
          + " their timeout");
    }
    return w;
  }

  public boolean attached() {
    return attached;
  }

  /** On AdvantageKit's receiver thread, once per robot loop. */
  void put(Object table) {
    try {
      if (getTimestamp == null) {
        getTimestamp = table.getClass().getMethod("getTimestamp");
        getString = table.getClass().getMethod("get", String.class, String.class);
      }
      // AdvantageKit 27 LogTable.getTimestamp() is nanoseconds; the grader works in µs.
      long t = (long) getTimestamp.invoke(table) / 1000;
      for (String k : keys) {
        String v = (String) getString.invoke(table, "RealOutputs/" + k, null);
        if (v == null) continue;
        synchronized (changes) {
          List<Change> l = changes.get(k);
          if (l.isEmpty() || !l.get(l.size() - 1).value().equals(v)) l.add(new Change(t, v));
        }
      }
    } catch (ReflectiveOperationException | RuntimeException e) {
      if (attached) System.out.println("[course] reading the robot's logged outputs failed: " + e);
      attached = false;
    }
  }

  /** The first change of {@code key} at or after {@code fromUs} to a value {@code accept} takes (null: none yet). */
  public Change firstChange(String key, long fromUs, Predicate<String> accept) {
    synchronized (changes) {
      for (Change c : changes.getOrDefault(key, List.of())) {
        if (c.timeUs() >= fromUs && accept.test(c.value())) return c;
      }
    }
    return null;
  }
}
