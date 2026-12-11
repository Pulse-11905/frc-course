package frccourse.grader.run;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Whole-process time dilation for real-time scenario JVMs on Linux CI (grader README, "Time
 * dilation"): {@code -Ptimewarp=N} runs each real-time scenario JVM under libfaketime at N× real
 * speed ({@code LD_PRELOAD="cwshim.so:libfaketime.so.1"}, {@code FAKETIME="+0 xN"}), so a 20 s
 * scenario takes 20/N s of the runner's time. Every clock the JVM, WPILib's HAL and Phoenix 6 read
 * (CLOCK_MONOTONIC, CLOCK_REALTIME) runs N× faster and every timed wait is N× shorter, so the
 * program sees the same simulated time it sees in real time; only CPU work costs N× more of it (the
 * machine looks N× slower). The Gradle daemon and GradeMain stay in real time.
 *
 * <p>Two halves: {@link #setup} and {@link #apply} (GradeMain, choosing and setting the scenario
 * JVM's environment) and the self-check (ScenarioMain: {@link #probe} before the robot starts,
 * {@link Clocks} at both ends of the script; GradeMain: {@link #judgeRealRate}). A failed self-check
 * is an infrastructure error ({@link Broken}): the grade stops and the job fails, never a student ✗.
 */
public final class TimeWarp {
  private TimeWarp() {}

  /** x8 degraded in the experiment (Motion Magic done 0.861 s vs 0.845 s); nothing above is allowed. */
  public static final double MAX_RATE = 8;
  /** Overrides the preload (both libraries, colon-separated). */
  public static final String PRELOAD_ENV = "COURSE_TIMEWARP_PRELOAD";
  /** The rate, when not given as {@code -Ptimewarp}. */
  public static final String RATE_ENV = "COURSE_TIMEWARP";
  static final String[] LIBFAKETIME = {
    "/usr/lib/x86_64-linux-gnu/faketime/libfaketime.so.1",
    "/usr/lib/aarch64-linux-gnu/faketime/libfaketime.so.1",
    "/usr/lib/faketime/libfaketime.so.1",
    "/usr/local/lib/faketime/libfaketime.so.1",
  };

  /** Self-check: a WPILib Notifier at this period for {@link #PROBE_S} of (dilated) time. */
  public static final double NOTIFIER_PERIOD_S = 0.02;
  public static final double PROBE_S = 0.4;
  /** Notifier callbacks within this share of the expected count, median period within ±10 %. */
  public static final double PROBE_COUNT_TOLERANCE = 0.25;
  public static final double PROBE_PERIOD_TOLERANCE = 0.1;
  /** Over the run, every clock (JVM nanoTime, currentTimeMillis, FPGA, Phoenix) within ±1 %. */
  public static final double CLOCK_RATE_TOLERANCE = 0.01;
  /** GradeMain: the JVM's uptime over the runner's real seconds, as a share of the rate asked. */
  public static final double REAL_RATE_LOW = 0.75;
  public static final double REAL_RATE_HIGH = 1.1;
  /** Shorter runs (real s) aren't judged on their real rate: JVM start-up dominates. */
  public static final double REAL_RATE_MIN_S = 1.0;

  /** Dilation is broken: stop grading, fail the job (an infrastructure error, not the student's). */
  public static final class Broken extends RuntimeException {
    public Broken(String message) {
      super(message);
    }
  }

  // ======================================================================= GradeMain side

  /** What GradeMain will do: {@code rate} 1 = real time ({@code reason} says why, if asked for more). */
  public record Setup(double requested, double rate, String preload, String reason) {
    public boolean applied() {
      return rate > 1 && preload != null;
    }

    public Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("requested", requested);
      m.put("rate", applied() ? rate : 1.0);
      m.put("preload", preload);
      m.put("reason", reason);
      return m;
    }
  }

  /** Parse a rate ("4", "2.5"); empty or null = 1. */
  public static double parseRate(String s) {
    if (s == null || s.isBlank()) return 1;
    double r = Double.parseDouble(s.trim().replaceFirst("^[xX]", ""));
    if (!(r >= 1) || r > MAX_RATE) {
      throw new IllegalArgumentException("timewarp must be between 1 and " + (int) MAX_RATE + ", not " + s);
    }
    return r;
  }

  /**
   * Choose: {@code requested} 1 = real time. Linux only (students' Windows and macOS runs stay in
   * real time); the preload is {@link #PRELOAD_ENV} or {@code <course>/tools/timewarp/build/cwshim.so}
   * plus {@code build/libfaketime.so.1} (tools/timewarp/setup.sh puts both there; else a system
   * libfaketime). Missing pieces = real time,
   * with the reason (correct, only slower); the workflows' setup step fails before that can happen.
   */
  public static Setup setup(double requested, Path course, Map<String, String> env, String osName) {
    if (requested <= 1) return new Setup(requested, 1, null, null);
    if (!osName.toLowerCase(Locale.ROOT).contains("linux")) {
      return new Setup(requested, 1, null, "time dilation is Linux-only; this " + osName + " machine runs in real time");
    }
    String override = env.get(PRELOAD_ENV);
    String preload;
    if (override != null && !override.isBlank()) {
      preload = override.trim();
    } else {
      Path shim = course.resolve("tools/timewarp/build/cwshim.so");
      // setup.sh's pinned build first, then a system one
      Path pinned = course.resolve("tools/timewarp/build/libfaketime.so.1");
      String ft = Files.isRegularFile(pinned) ? pinned.toString() : null;
      for (String c : LIBFAKETIME) {
        if (ft != null) break;
        if (Files.isRegularFile(Path.of(c))) {
          ft = c;
          break;
        }
      }
      if (!Files.isRegularFile(shim) || ft == null) {
        return new Setup(requested, 1, null, (Files.isRegularFile(shim) ? "" : "no " + shim + " ")
            + (ft == null ? "no libfaketime.so.1 " : "") + "(run tools/timewarp/setup.sh " + fmt(requested)
            + "): real time");
      }
      preload = shim + ":" + ft;
    }
    // LD_PRELOAD's own separator (Linux only)
    for (String lib : preload.split(":")) {
      if (!Files.isRegularFile(Path.of(lib))) return new Setup(requested, 1, null, "no " + lib + ": real time");
    }
    return new Setup(requested, requested, preload, null);
  }

  /** The scenario JVM's environment under dilation (nothing else changes). */
  public static void apply(Map<String, String> env, Setup s) {
    if (!s.applied()) return;
    env.put("LD_PRELOAD", s.preload());
    env.put("FAKETIME", "+0 x" + fmt(s.rate()));
    // read the rate on every call: the default caches the spec and re-reads it every 10 s
    env.put("FAKETIME_NO_CACHE", "1");
    // must NOT be set: with it, waits stay real while the clocks run fast (the experiment's hangs)
    env.remove("FAKETIME_DONT_FAKE_MONOTONIC");
    env.remove("FAKETIME_DONT_RESET");
    env.remove("FAKETIME_START_AFTER_SECONDS");
    env.remove("FAKETIME_START_AFTER_NUMCALLS");
    env.remove("FAKETIME_TIMESTAMP_FILE");
  }

  public static String fmt(double rate) {
    return rate == Math.rint(rate) ? String.valueOf((long) rate) : String.valueOf(rate);
  }

  /**
   * GradeMain, after a dilated run: the JVM's own uptime (dilated seconds) over the real seconds the
   * process lived must be about the rate. About 1 = the preload never took (ld.so ignores a missing
   * one with a warning); far above = clocks running away. Empty = fine.
   */
  public static List<String> judgeRealRate(double rate, double jvmUptimeS, double realS) {
    List<String> p = new ArrayList<>();
    if (!(realS >= REAL_RATE_MIN_S) || !(jvmUptimeS > 0)) return p;
    double r = jvmUptimeS / realS;
    if (r < REAL_RATE_LOW * rate || r > REAL_RATE_HIGH * rate) {
      p.add(String.format(Locale.ROOT, "the scenario JVM ran %.2fx real time, not x%s (%.1f s of its time in %.1f real s)",
          r, fmt(rate), jvmUptimeS, realS));
    }
    return p;
  }

  // ======================================================================= ScenarioMain side

  /** One reading of every clock the run depends on. */
  public record Clocks(long nanoTime, long currentTimeMillis, long fpgaUs, double phoenixS) {
    public static Clocks now() {
      return new Clocks(System.nanoTime(), System.currentTimeMillis(),
          org.wpilib.system.RobotController.getMonotonicTime() / 1000, com.ctre.phoenix6.Utils.getCurrentTimeSeconds());
    }
  }

  /** Every clock must advance at the JVM's nanoTime rate over the run (±{@link #CLOCK_RATE_TOLERANCE}). */
  public static List<String> judgeClocks(Clocks a, Clocks b) {
    List<String> p = new ArrayList<>();
    double base = (b.nanoTime() - a.nanoTime()) / 1e9;
    if (!(base > 0.5)) return p; // too short to judge
    check(p, "currentTimeMillis", (b.currentTimeMillis() - a.currentTimeMillis()) / 1e3 / base);
    check(p, "the FPGA clock", (b.fpgaUs() - a.fpgaUs()) / 1e6 / base);
    check(p, "Phoenix's clock", (b.phoenixS() - a.phoenixS()) / base);
    return p;
  }

  private static void check(List<String> p, String what, double ratio) {
    if (!(Math.abs(ratio - 1) <= CLOCK_RATE_TOLERANCE)) {
      p.add(String.format(Locale.ROOT, "%s ran at %.4f of the JVM's nanoTime", what, ratio));
    }
  }

  public static Map<String, Object> clocksJson(Clocks a, Clocks b) {
    double base = (b.nanoTime() - a.nanoTime()) / 1e9;
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("spanS", r4(base));
    m.put("ctmPerNano", r4((b.currentTimeMillis() - a.currentTimeMillis()) / 1e3 / base));
    m.put("fpgaPerNano", r4((b.fpgaUs() - a.fpgaUs()) / 1e6 / base));
    m.put("phoenixPerNano", r4((b.phoenixS() - a.phoenixS()) / base));
    return m;
  }

  /**
   * Pure: the probe's Notifier callback times (FPGA µs) over {@code elapsedS} (JVM time), and how
   * long a {@code sleptMs} Thread.sleep took by the JVM's clock, at {@code rate}. A Notifier that never fires is
   * libfaketime without the shim (the HAL notifier's deadline lost); one at a multiple of its period is
   * the shim and libfaketime disagreeing on the rate; a sleep far off its length is waits not dilated.
   */
  public static List<String> judgeProbe(List<Long> stampsUs, double elapsedS, double sleptMs, double sleepAskedMs,
      double rate) {
    List<String> p = new ArrayList<>();
    double expected = elapsedS / NOTIFIER_PERIOD_S;
    int n = stampsUs.size();
    if (Math.abs(n - expected) > PROBE_COUNT_TOLERANCE * expected) {
      p.add(String.format(Locale.ROOT, "a %.0f ms Notifier fired %d times in %.0f ms (expected about %.0f)",
          NOTIFIER_PERIOD_S * 1000, n, elapsedS * 1000, expected));
    }
    double med = medianPeriodMs(stampsUs);
    if (n >= 3 && Math.abs(med - NOTIFIER_PERIOD_S * 1000) > PROBE_PERIOD_TOLERANCE * NOTIFIER_PERIOD_S * 1000) {
      p.add(String.format(Locale.ROOT, "a %.0f ms Notifier's median period was %.2f ms", NOTIFIER_PERIOD_S * 1000, med));
    }
    // undilated waits take rate x as long by the dilated clock; halfway between is the line
    if (!(sleptMs >= 0.95 * sleepAskedMs && sleptMs <= sleepAskedMs * (1 + Math.max(0.5, (rate - 1) / 2)))) {
      p.add(String.format(Locale.ROOT, "Thread.sleep(%.0f) took %.1f ms by the JVM's clock", sleepAskedMs, sleptMs));
    }
    return p;
  }

  static double medianPeriodMs(List<Long> stampsUs) {
    List<Double> d = new ArrayList<>();
    for (int i = 1; i < stampsUs.size(); i++) d.add((stampsUs.get(i) - stampsUs.get(i - 1)) / 1000.0);
    if (d.isEmpty()) return Double.NaN;
    Collections.sort(d);
    return d.get(d.size() / 2);
  }

  /**
   * ScenarioMain, after HAL and the Phoenix sim are up and before the robot is constructed: a
   * {@value #PROBE_S} s WPILib Notifier at {@value #NOTIFIER_PERIOD_S} s, timed by a Thread.sleep.
   * Costs PROBE_S / rate of real time. Returns run.json's {@code timewarp.probe} (with {@code
   * problems}).
   */
  public static Map<String, Object> probe(double rate) throws InterruptedException {
    Map<String, Object> m = null;
    // a host stall in the probe's 0.1-0.2 real s can stretch the sleep: up to 3 tries
    for (int attempt = 1; attempt <= 3; attempt++) {
      m = probeOnce(rate);
      m.put("attempts", attempt);
      if (((List<?>) m.get("problems")).isEmpty()) break;
    }
    return m;
  }

  private static Map<String, Object> probeOnce(double rate) throws InterruptedException {
    List<Long> stamps = Collections.synchronizedList(new ArrayList<>());
    var n = new org.wpilib.system.Notifier(() -> stamps.add(org.wpilib.system.RobotController.getMonotonicTime() / 1000));
    long t0 = System.nanoTime();
    n.startPeriodic(NOTIFIER_PERIOD_S);
    Thread.sleep((long) (PROBE_S * 1000));
    long t1 = System.nanoTime();
    n.stop();
    n.close();
    List<Long> s;
    synchronized (stamps) {
      s = List.copyOf(stamps);
    }
    double elapsedS = (t1 - t0) / 1e9;
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("notifierCount", s.size());
    m.put("notifierMedianMs", r4(medianPeriodMs(s)));
    m.put("sleepMs", r4(elapsedS * 1000));
    m.put("problems", judgeProbe(s, elapsedS, elapsedS * 1000, PROBE_S * 1000, rate));
    return m;
  }

  /** This process's CPU seconds so far (user + system, from /proc: never dilated), or NaN. */
  public static double processCpuS() {
    try {
      String st = Files.readString(Path.of("/proc/self/stat"));
      String[] f = st.substring(st.lastIndexOf(')') + 2).split(" ");
      // after "pid (comm) ": state is f[0]; utime and stime are fields 14 and 15 of the whole line
      return (Long.parseLong(f[11]) + Long.parseLong(f[12])) / 100.0; // USER_HZ is 100 on Linux
    } catch (Exception e) {
      return Double.NaN;
    }
  }

  /** Rounded for run.json; null when not a number (JSON has no NaN). */
  static Double r4(double x) {
    return Double.isFinite(x) ? Math.round(x * 1e4) / 1e4 : null;
  }
}
