package frccourse.grader.log;

import org.wpilib.datalog.DataLogReader;
import org.wpilib.datalog.DataLogRecord;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Numeric, boolean and string series from a WPILOG (as AdvantageKit writes it), keyed by entry
 * name. Pure Java (WPILib's DataLogReader), so it works outside a robot JVM too.
 */
public final class WpilogData {
  /**
   * One series: monotonic-clock µs timestamps and values (booleans as 0/1). WPILib 2027's
   * DataLogRecord reports nanoseconds (the file stores µs); the grader keeps µs throughout.
   */
  public static final class Series {
    public final List<Long> t = new ArrayList<>();
    public final List<Double> v = new ArrayList<>();

    /** Last value at or before {@code us}, NaN before the first. */
    public double at(long us) {
      int lo = 0, hi = t.size() - 1, ans = -1;
      while (lo <= hi) {
        int mid = (lo + hi) >>> 1;
        if (t.get(mid) <= us) {
          ans = mid;
          lo = mid + 1;
        } else hi = mid - 1;
      }
      return ans < 0 ? Double.NaN : v.get(ans);
    }
  }

  /** A string value logged at {@code t} (FPGA µs). */
  public record Text(long t, String value) {}

  /** A string-array value logged at {@code t} (FPGA µs), e.g. AdvantageKit's alert lists. */
  public record TextArray(long t, String[] value) {}

  private final Map<String, Series> series = new HashMap<>();
  private final Map<String, List<Text>> texts = new HashMap<>();
  private final Map<String, List<TextArray>> textArrays = new HashMap<>();
  private final Map<String, String> types = new TreeMap<>();
  private final Map<String, String> strings = new HashMap<>();

  public static WpilogData read(String path) throws IOException {
    WpilogData d = new WpilogData();
    DataLogReader reader = new DataLogReader(path);
    if (!reader.isValid()) throw new IOException("not a valid WPILOG: " + path);
    Map<Integer, String[]> entries = new HashMap<>();
    for (DataLogRecord r : reader) {
      if (r.isStart()) {
        var s = r.getStartData();
        entries.put(s.entry, new String[] {s.name, s.type});
        d.types.put(s.name, s.type);
        continue;
      }
      if (r.isControl()) continue;
      String[] e = entries.get(r.getEntry());
      if (e == null) continue;
      double value;
      switch (e[1]) {
        case "double" -> value = r.getDouble();
        case "float" -> value = r.getFloat();
        case "int64" -> value = r.getInteger();
        case "boolean" -> value = r.getBoolean() ? 1.0 : 0.0;
        case "string" -> {
          String text = r.getString();
          d.strings.put(e[0], text);
          d.texts.computeIfAbsent(e[0], k -> new ArrayList<>()).add(new Text(r.getTimestamp() / 1000, text));
          continue;
        }
        case "string[]" -> {
          d.textArrays
              .computeIfAbsent(e[0], k -> new ArrayList<>())
              .add(new TextArray(r.getTimestamp() / 1000, r.getStringArray()));
          continue;
        }
        case "struct:Pose2d" -> {
          // AdvantageKit Pose2d (x, y, rotation rad as 3 little-endian doubles): three series
          // "<name>/x", "<name>/y", "<name>/rotation" (drive chapters read Odometry/Robot/x ...)
          var b = java.nio.ByteBuffer.wrap(r.getRaw()).order(java.nio.ByteOrder.LITTLE_ENDIAN);
          if (b.remaining() < 24) continue;
          String[] parts = {"/x", "/y", "/rotation"};
          for (String part : parts) {
            Series s = d.series.computeIfAbsent(e[0] + part, k -> new Series());
            s.t.add(r.getTimestamp() / 1000);
            s.v.add(b.getDouble());
          }
          continue;
        }
        case "struct:ChassisVelocities", "struct:ChassisSpeeds" -> {
          // WPILib 2027's ChassisVelocities (2026: ChassisSpeeds; vx, vy m/s, omega rad/s):
          // "<name>/vx", "/vy", "/omega" (chapter 3.2 reads the drive's requested speeds)
          var b = java.nio.ByteBuffer.wrap(r.getRaw()).order(java.nio.ByteOrder.LITTLE_ENDIAN);
          if (b.remaining() < 24) continue;
          for (String part : new String[] {"/vx", "/vy", "/omega"}) {
            Series s = d.series.computeIfAbsent(e[0] + part, k -> new Series());
            s.t.add(r.getTimestamp() / 1000);
            s.v.add(b.getDouble());
          }
          continue;
        }
        default -> {
          continue;
        }
      }
      d.series.computeIfAbsent(e[0], k -> new Series()).t.add(r.getTimestamp() / 1000);
      d.series.get(e[0]).v.add(value);
    }
    return d;
  }

  public Series get(String name) {
    Series s = series.get(name);
    if (s == null) throw new IllegalArgumentException("no entry " + name + " in the log");
    return s;
  }

  public boolean has(String name) {
    return series.containsKey(name);
  }

  /**
   * The entry name for a key as students write it: tries {@code /RealOutputs/<key>}, {@code
   * /<key>}, then {@code <key>}. Null if none is logged.
   */
  public String resolve(String key) {
    String k = key.startsWith("/") ? key.substring(1) : key;
    for (String c : new String[] {"/RealOutputs/" + k, "/" + k, k, "/ReplayOutputs/" + k}) {
      if (series.containsKey(c)) return c;
    }
    return null;
  }

  /**
   * Every value of a string entry, in log order (AdvantageKit writes only changes), or an empty
   * list. {@code key} is resolved like {@link #resolve}.
   */
  public List<Text> texts(String key) {
    String k = resolveIn(texts.keySet(), key);
    return k == null ? List.of() : texts.get(k);
  }

  /** Every value of a string-array entry, in log order, or an empty list. */
  public List<TextArray> textArrays(String key) {
    String k = resolveIn(textArrays.keySet(), key);
    return k == null ? List.of() : textArrays.get(k);
  }

  /** Names of every string-array entry (to find alert groups: {@code /RealOutputs/<group>/errors}). */
  public java.util.Set<String> textArrayNames() {
    return textArrays.keySet();
  }

  private static String resolveIn(java.util.Set<String> names, String key) {
    String k = key.startsWith("/") ? key.substring(1) : key;
    for (String c : new String[] {"/RealOutputs/" + k, "/" + k, k, "/ReplayOutputs/" + k}) {
      if (names.contains(c)) return c;
    }
    return null;
  }

  /** Last string value of an entry (metadata: {@code /RealMetadata/GitSHA}), or null. */
  public String string(String name) {
    return strings.get(name);
  }

  /**
   * Start time of every robot loop (AdvantageKit's {@code /Timestamp}). AdvantageKit writes a value
   * only when it changes, so sample other series at these times (spike pitfall 4).
   */
  public List<Long> loopTimes() {
    return has("/Timestamp") ? get("/Timestamp").t : List.of();
  }

  /** Every entry name with its type. */
  public Map<String, String> entries() {
    return types;
  }
}
