package frccourse.grader.instrument;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Every Phoenix 6 device object created in the scenario JVM (the {@link Agent} calls {@link
 * #created(Object)} at the end of {@code ParentDevice}'s constructors): the robot's own handles,
 * whose last applied control request {@code PhoenixWatch} compares with what the simulated device
 * does. Weak references; nothing about the devices is changed.
 */
public final class PhoenixDevices {
  private PhoenixDevices() {}

  private static final List<WeakReference<Object>> DEVICES = new ArrayList<>();

  public static synchronized void created(Object device) {
    if (DEVICES.size() < 500) DEVICES.add(new WeakReference<>(device));
  }

  /** The devices still alive, in creation order. */
  public static synchronized List<Object> all() {
    List<Object> out = new ArrayList<>();
    for (WeakReference<Object> r : DEVICES) {
      Object o = r.get();
      if (o != null) out.add(o);
    }
    return out;
  }
}
