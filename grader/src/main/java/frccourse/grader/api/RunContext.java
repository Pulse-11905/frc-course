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

  public RunContext(
      World world, WpilogData log, long enableUs, Map<String, Long> marks, List<LoopSample> loops,
      Variation variation) {
    this.world = world;
    this.log = log;
    this.enableUs = enableUs;
    this.marks = marks;
    this.loops = loops;
    this.variation = variation;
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
    String name = log.resolve(key);
    if (name == null) return null;
    WpilogData.Series s = log.get(name);
    List<double[]> pts = new ArrayList<>();
    for (long tUs : log.loopTimes()) {
      double v = s.at(tUs);
      if (!Double.isNaN(v)) pts.add(new double[] {toS(tUs), v});
    }
    return series(key, pts);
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
