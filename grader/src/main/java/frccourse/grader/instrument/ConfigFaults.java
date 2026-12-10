package frccourse.grader.instrument;

import com.ctre.phoenix6.StatusCode;
import java.util.List;

/**
 * An injected lost configuration (chapter 1.4): with {@code -Dcourse.failConfigApply=<package
 * prefix>:<n>} (a scenario's {@code property(...)}), the first {@code n} calls to Phoenix's
 * {@code TalonFXConfigurator.apply(TalonFXConfiguration...)} made from code in that package return
 * {@link StatusCode#RxTimeout} without applying anything, the way a device that doesn't answer in
 * time at boot does. The {@link Agent} calls {@link #failNow()} at the start of those methods.
 * Code that checks the status and retries recovers; code that applies once keeps Phoenix's
 * defaults.
 */
public final class ConfigFaults {
  private ConfigFaults() {}

  private static final StackWalker WALKER = StackWalker.getInstance();
  private static String prefix;
  private static int remaining = -1;

  private static synchronized void load() {
    if (remaining >= 0) return;
    String p = System.getProperty("course.failConfigApply");
    remaining = 0;
    if (p == null || !p.contains(":")) return;
    prefix = p.substring(0, p.lastIndexOf(':')) + ".";
    try {
      remaining = Integer.parseInt(p.substring(p.lastIndexOf(':') + 1).trim());
    } catch (NumberFormatException e) {
      remaining = 0;
    }
  }

  /** True when this (top-level) apply should fail. */
  public static synchronized boolean failNow() {
    load();
    if (remaining <= 0) return false;
    List<StackWalker.StackFrame> frames = WALKER.walk(s -> s.skip(1).limit(32).toList());
    // frames.get(0) is the instrumented apply itself; a second apply frame = a nested overload
    int applies = 0;
    String caller = null;
    for (StackWalker.StackFrame f : frames) {
      String c = f.getClassName();
      if (c.equals("com.ctre.phoenix6.configs.TalonFXConfigurator") && f.getMethodName().equals("apply")) {
        applies++;
        continue;
      }
      if (c.startsWith("com.ctre.") || c.startsWith("frccourse.grader.instrument.")) continue;
      caller = c;
      break;
    }
    if (applies != 1 || caller == null || !caller.startsWith(prefix)) return false;
    remaining--;
    System.out.println("[course] injected: a TalonFX configuration apply from " + caller
        + " didn't reach the device (RxTimeout)");
    return true;
  }

  public static StatusCode failure() {
    return StatusCode.RxTimeout;
  }
}
