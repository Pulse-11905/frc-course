package frccourse.grader.api;

import frccourse.grader.log.WpilogData;
import frccourse.world.TruthLog;
import frccourse.world.World;
import frccourse.world.WorldEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Everything a {@link Metric} can look at after a scenario run: the world's truth (1 kHz), the
 * robot's own WPILOG, the script's marks, world events, and per-loop instrumentation counts. All
 * times are <b>seconds since the first enable</b> unless a method says µs.
 *
 * <p>Grade against the truth, never against the robot's own log alone (plan 08 §1): the robot's
 * logged values are sampled every 20 ms, quantized, and late.
 */
public final class RunContext {
  /** A time series (seconds since enable) with a label for graphs. */
  public record TimeSeries(String label, double[] t, double[] v) {
    public double max() {
      double m = Double.NEGATIVE_INFINITY;
      for (double x : v) if (!Double.isNaN(x)) m = Math.max(m, x);
      return m;
    }

    public double min() {
      double m = Double.POSITIVE_INFINITY;
      for (double x : v) if (!Double.isNaN(x)) m = Math.min(m, x);
      return m;
    }

    public double maxAbs() {
      double m = 0;
      for (double x : v) if (!Double.isNaN(x)) m = Math.max(m, Math.abs(x));
      return m;
    }

    public double mean() {
      double s = 0;
      int n = 0;
      for (double x : v) {
        if (!Double.isNaN(x)) {
          s += x;
          n++;
        }
      }
      return n == 0 ? Double.NaN : s / n;
    }

    /** Time of the sample where {@link #maxAbs()} happens. */
    public double timeOfMaxAbs() {
      double m = -1, at = Double.NaN;
      for (int i = 0; i < v.length; i++) {
        if (!Double.isNaN(v[i]) && Math.abs(v[i]) > m) {
          m = Math.abs(v[i]);
          at = t[i];
        }
      }
      return at;
    }

    /** Value at time {@code s} (last sample at or before), NaN before the first. */
    public double at(double s) {
      int lo = 0, hi = t.length - 1, ans = -1;
      while (lo <= hi) {
        int mid = (lo + hi) >>> 1;
        if (t[mid] <= s) {
          ans = mid;
          lo = mid + 1;
        } else hi = mid - 1;
      }
      return ans < 0 ? Double.NaN : v[ans];
    }

    public TimeSeries window(double fromS, double toS) {
      List<double[]> keep = new ArrayList<>();
      for (int i = 0; i < t.length; i++) if (t[i] >= fromS && t[i] <= toS) keep.add(new double[] {t[i], v[i]});
      double[] tt = new double[keep.size()], vv = new double[keep.size()];
      for (int i = 0; i < tt.length; i++) {
        tt[i] = keep.get(i)[0];
        vv[i] = keep.get(i)[1];
      }
      return new TimeSeries(label, tt, vv);
    }

    public TimeSeries map(String newLabel, java.util.function.DoubleUnaryOperator f) {
      double[] vv = new double[v.length];
      for (int i = 0; i < v.length; i++) vv[i] = f.applyAsDouble(v[i]);
      return new TimeSeries(newLabel, t, vv);
    }
  }

  /** One robot loop's instrumentation (see {@link ScenarioSpec#countRefreshesFrom}). */
  public record LoopSample(double t, boolean enabled, int refreshAllCalls, int refreshCalls) {}

  private final World world;
  private final WpilogData log;
  private final long enableUs;
  private final Map<String, Long> marks;
  private final List<LoopSample> loops;
  private final Variation variation;
  private final WpilogData sourceLog;

  public RunContext(
      World world, WpilogData log, long enableUs, Map<String, Long> marks, List<LoopSample> loops,
      Variation variation) {
    this(world, log, enableUs, marks, loops, variation, null);
  }

  public RunContext(
      World world, WpilogData log, long enableUs, Map<String, Long> marks, List<LoopSample> loops,
      Variation variation, WpilogData sourceLog) {
    this.world = world;
    this.log = log;
    this.enableUs = enableUs;
    this.marks = marks;
    this.loops = loops;
    this.variation = variation;
    this.sourceLog = sourceLog;
  }

  public World world() {
    return world;
  }

  public TruthLog truth() {
    return world.truth();
  }

  public WpilogData log() {
    return log;
  }

  /**
   * Replay scenarios ({@link ScenarioSpec#replay}): the original log that was replayed (its inputs
   * and its recorded outputs); {@link #log()} is what the robot wrote while replaying it. Null in
   * simulated scenarios. Times in both are the original's, so the same {@link #toS} applies.
   */
  public WpilogData sourceLog() {
    return sourceLog;
  }

  /** Replay: true when this run replayed a log (no world truth). */
  public boolean isReplay() {
    return sourceLog != null;
  }

  public Variation variation() {
    return variation;
  }

  /** FPGA µs of the first enable. */
  public long enableUs() {
    return enableUs;
  }

  public double toS(long fpgaUs) {
    return (fpgaUs - enableUs) / 1e6;
  }

  public long toUs(double s) {
    return enableUs + Math.round(s * 1e6);
  }

  /** Seconds since enable of a {@link DsScript#mark(String)}. */
  public double markS(String name) {
    Long us = marks.get(name);
    if (us == null) throw new IllegalArgumentException("no mark " + name + "; have " + marks.keySet());
    return toS(us);
  }

  public boolean hasMark(String name) {
    return marks.containsKey(name);
  }

  /** Every mark in script order, name → seconds since enable (e.g. to find "move:3:45" marks). */
  public java.util.LinkedHashMap<String, Double> marks() {
    java.util.LinkedHashMap<String, Double> m = new java.util.LinkedHashMap<>();
    List<Map.Entry<String, Long>> es = new ArrayList<>(marks.entrySet());
    es.sort(java.util.Comparator.comparingLong(Map.Entry::getValue));
    for (var e : es) m.put(e.getKey(), toS(e.getValue()));
    return m;
  }

  /** End of the run (last truth row), seconds since enable. */
  public double endS() {
    TruthLog t = truth();
    return t.size() == 0 ? 0 : toS(t.timeUs(t.size() - 1));
  }

  public List<WorldEvent> events(String type) {
    return world.truth().events().stream().filter(e -> type == null || e.type().equals(type)).toList();
  }

  public List<LoopSample> loops() {
    return loops;
  }

  /** A truth channel between two times, resampled every {@code stepS} (≥ 0.001). */
  public TimeSeries truth(String channel, double fromS, double toS, double stepS) {
    TruthLog t = truth();
    int c = t.col(channel);
    List<double[]> pts = new ArrayList<>();
    double next = fromS;
    for (int i = 0; i < t.size(); i++) {
      double s = toS(t.timeUs(i));
      if (s < fromS || s > toS) continue;
      if (s + 1e-9 >= next) {
        pts.add(new double[] {s, t.get(i, c)});
        next = s + stepS;
      }
    }
    return series("World/" + channel, pts);
  }

  /** The whole truth channel at 10 ms resolution. */
  public TimeSeries truth(String channel) {
    return truth(channel, -1e9, 1e9, 0.01);
  }

  /** Truth value at a time (s since enable). */
  public double truthAt(String channel, double s) {
    return truth().at(channel, toUs(s));
  }

  /**
   * A numeric key from the robot's WPILOG. AdvantageKit writes outputs under {@code /RealOutputs/}
   * and inputs under the root; give the key as the student sees it ({@code Arm/PositionDegrees}).
   * Sampled at every robot loop (AdvantageKit only writes changes). Null if the key isn't logged.
   */
  public TimeSeries logged(String key) {
    return logged(log, key);
  }

  /**
   * A numeric key as the robot wrote it: one point per value written, nothing in between (no
   * resampling at every loop). AdvantageKit writes only changes, so a loop that read a stale value
   * (a status signal at the same rate as the loop sometimes arrives a loop late) leaves no point,
   * instead of a repeated one that looks 20 ms late. Use it to compare a fast-changing signal
   * with truth; null if the key isn't logged.
   */
  public TimeSeries loggedChanges(String key) {
    String name = log.resolve(key);
    if (name == null) return null;
    WpilogData.Series s = log.get(name);
    List<double[]> pts = new ArrayList<>();
    for (int i = 0; i < s.t.size(); i++) {
      if (!Double.isNaN(s.v.get(i))) pts.add(new double[] {toS(s.t.get(i)), s.v.get(i)});
    }
    return series(key, pts);
  }

  /** Replay: a key from the original (replayed) log, sampled at its loops; null if absent. */
  public TimeSeries sourceLogged(String key) {
    return sourceLog == null ? null : logged(sourceLog, key);
  }

  /** A key from any WPILOG, sampled at that log's robot loops (as {@link #logged(String)}). */
  public TimeSeries logged(WpilogData data, String key) {
    String name = data.resolve(key);
    if (name == null) return null;
    WpilogData.Series s = data.get(name);
    List<double[]> pts = new ArrayList<>();
    for (long tUs : data.loopTimes()) {
      double v = s.at(tUs);
      if (!Double.isNaN(v)) pts.add(new double[] {toS(tUs), v});
    }
    return series(key, pts);
  }

  /** A string value the robot logged, at {@code t} seconds since the first enable. */
  public record Text(double t, String value) {}

  /**
   * Every value of a string key the robot logged (e.g. {@code Arm/SysIdState}), in order; empty if
   * the key isn't logged. AdvantageKit writes only changes, so each value lasts until the next.
   */
  public List<Text> loggedText(String key) {
    List<Text> out = new ArrayList<>();
    for (WpilogData.Text t : log.texts(key)) out.add(new Text(toS(t.t()), t.value()));
    return out;
  }

  /** An alert as AdvantageKit logs it: when it was up, its group, type and text. */
  public record AlertSeen(double fromS, double toS, String group, String type, String text) {}

  /**
   * Every alert the robot raised (WPILib {@code Alert}s, which AdvantageKit logs as {@code
   * <group>/errors}, {@code /warnings} and {@code /infos}), each with the time it appeared and the
   * time it went away (the run's end if it never did).
   */
  public List<AlertSeen> alerts() {
    List<AlertSeen> out = new ArrayList<>();
    for (String name : log.textArrayNames()) {
      if (!name.startsWith("/RealOutputs/") && !name.startsWith("/ReplayOutputs/")) continue;
      String rest = name.substring(name.indexOf('/', 1) + 1);
      int slash = rest.lastIndexOf('/');
      if (slash < 0) continue;
      String group = rest.substring(0, slash), type = rest.substring(slash + 1);
      if (!type.equals("errors") && !type.equals("warnings") && !type.equals("infos")) continue;
      java.util.Map<String, Double> up = new java.util.LinkedHashMap<>();
      for (WpilogData.TextArray v : log.textArrays(name)) {
        double t = toS(v.t());
        java.util.Set<String> now = new java.util.LinkedHashSet<>(List.of(v.value()));
        for (var it = up.entrySet().iterator(); it.hasNext(); ) {
          var e = it.next();
          if (!now.contains(e.getKey())) {
            out.add(new AlertSeen(e.getValue(), t, group, type, e.getKey()));
            it.remove();
          }
        }
        for (String text : now) up.putIfAbsent(text, t);
      }
      for (var e : up.entrySet()) out.add(new AlertSeen(e.getValue(), endS(), group, type, e.getKey()));
    }
    out.sort(java.util.Comparator.comparingDouble(AlertSeen::fromS));
    return out;
  }

  private static TimeSeries series(String label, List<double[]> pts) {
    double[] t = new double[pts.size()], v = new double[pts.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = pts.get(i)[0];
      v[i] = pts.get(i)[1];
    }
    return new TimeSeries(label, t, v);
  }
}
