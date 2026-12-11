package frccourse.scenarios.ch4_2;

import edu.wpi.first.util.datalog.DataLogReader;
import edu.wpi.first.util.datalog.DataLogRecord;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The robot's vision decisions as the given {@code VisionDecisionLog} writes them (chapter 4.2):
 * per loop, parallel arrays under {@code Vision/Decisions/...}. Read straight from the run's WPILOG
 * (the grader's own reader keeps scalars only).
 */
public final class Decisions {
  /** One decision: the frame's timestamp (FPGA s), its camera, ACCEPTED or a reason, tag count. */
  public record Decision(double timestampS, String camera, String result, long tagCount, double stdXY, double stdHeading) {
    public boolean accepted() {
      return "ACCEPTED".equals(result);
    }
  }

  static final java.util.Set<String> KEYS =
      java.util.Set.of("TimestampsSeconds", "Cameras", "Results", "TagCounts", "StdDevXY", "StdDevHeading");

  private Decisions() {}

  /** Every decision in the robot's log (empty if the robot logged none). */
  public static List<Decision> read() throws IOException {
    String path = System.getProperty("course.logPath");
    if (path == null) throw new IOException("no course.logPath");
    DataLogReader reader = new DataLogReader(path);
    if (!reader.isValid()) throw new IOException("not a valid WPILOG: " + path);
    Map<Integer, String> names = new HashMap<>();
    // loop timestamp (µs) -> arrays, per key
    // (AdvantageKit writes a key only when its value changes: read the others forward-filled)
    Map<String, java.util.TreeMap<Long, Object>> byKey = new HashMap<>();
    for (DataLogRecord r : reader) {
      if (r.isStart()) {
        var s = r.getStartData();
        String key = key(s.name);
        if (key != null) names.put(s.entry, key);
        continue;
      }
      if (r.isControl()) continue;
      String key = names.get(r.getEntry());
      if (key == null) continue;
      Object v =
          switch (key) {
            case "TimestampsSeconds", "StdDevXY", "StdDevHeading" -> doubles(r.getRaw());
            case "TagCounts" -> longs(r.getRaw());
            default -> strings(r.getRaw());
          };
      byKey.computeIfAbsent(key, k -> new java.util.TreeMap<>()).put(r.getTimestamp(), v);
    }
    List<Decision> out = new ArrayList<>();
    java.util.TreeMap<Long, Object> ts = byKey.getOrDefault("TimestampsSeconds", new java.util.TreeMap<>());
    for (var e : ts.entrySet()) {
      double[] t = (double[]) e.getValue();
      String[] cams = (String[]) at(byKey, "Cameras", e.getKey());
      String[] res = (String[]) at(byKey, "Results", e.getKey());
      long[] tags = (long[]) at(byKey, "TagCounts", e.getKey());
      double[] xy = (double[]) at(byKey, "StdDevXY", e.getKey());
      double[] hd = (double[]) at(byKey, "StdDevHeading", e.getKey());
      for (int i = 0; i < t.length; i++) {
        out.add(
            new Decision(
                t[i],
                cams != null && i < cams.length ? cams[i] : "?",
                res != null && i < res.length ? res[i] : "?",
                tags != null && i < tags.length ? tags[i] : -1,
                xy != null && i < xy.length ? xy[i] : Double.NaN,
                hd != null && i < hd.length ? hd[i] : Double.NaN));
      }
    }
    out.sort((a, b) -> Double.compare(a.timestampS(), b.timestampS()));
    return out;
  }

  /** The value of {@code key} at loop {@code us}: its last record at or before it. */
  private static Object at(Map<String, java.util.TreeMap<Long, Object>> byKey, String key, long us) {
    var m = byKey.get(key);
    var e = m == null ? null : m.floorEntry(us);
    return e == null ? null : e.getValue();
  }

  private static String key(String entry) {
    for (String prefix : new String[] {"/RealOutputs/Vision/Decisions/", "/Vision/Decisions/", "Vision/Decisions/"}) {
      if (entry.startsWith(prefix)) {
        String k = entry.substring(prefix.length());
        return KEYS.contains(k) ? k : null; // not the pose arrays (struct, not strings)
      }
    }
    return null;
  }

  static double[] doubles(byte[] raw) {
    ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
    double[] v = new double[raw.length / 8];
    for (int i = 0; i < v.length; i++) v[i] = b.getDouble();
    return v;
  }

  static long[] longs(byte[] raw) {
    ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
    long[] v = new long[raw.length / 8];
    for (int i = 0; i < v.length; i++) v[i] = b.getLong();
    return v;
  }

  /** WPILOG string[]: int32 count, then per string an int32 length and UTF-8 bytes. */
  static String[] strings(byte[] raw) {
    ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
    if (b.remaining() < 4) return new String[0];
    int n = b.getInt();
    if (n < 0 || n > b.remaining() / 4) return new String[0]; // not a string array
    String[] v = new String[n];
    for (int i = 0; i < n; i++) {
      int len = b.getInt();
      byte[] s = new byte[len];
      b.get(s);
      v[i] = new String(s, StandardCharsets.UTF_8);
    }
    return v;
  }
}
