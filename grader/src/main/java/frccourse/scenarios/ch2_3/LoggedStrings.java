package frccourse.scenarios.ch2_3;

import org.wpilib.datalog.DataLogReader;
import org.wpilib.datalog.DataLogRecord;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A string key's values over time from the run's robot log (AdvantageKit logs an enum as its name).
 * The grader's {@code WpilogData} keeps only the last value of a string; Phase 2's state machines
 * need the whole history. Reads the log the scenario wrote ({@code course.logPath}).
 */
public final class LoggedStrings {
  public record Change(long timeUs, String value) {}

  private final List<Change> changes;

  private LoggedStrings(List<Change> changes) {
    this.changes = changes;
  }

  /** The key as the student logs it ({@code GamePiece/State}); empty if it isn't logged. */
  public static LoggedStrings read(String key) throws IOException {
    String path = System.getProperty("course.logPath");
    if (path == null) throw new IOException("course.logPath isn't set: not inside a scenario run");
    DataLogReader reader = new DataLogReader(path);
    if (!reader.isValid()) throw new IOException("not a valid WPILOG: " + path);
    String k = key.startsWith("/") ? key.substring(1) : key;
    List<String> names = List.of("/RealOutputs/" + k, "/" + k, k);
    Map<Integer, String> entries = new HashMap<>();
    List<Change> out = new ArrayList<>();
    for (DataLogRecord r : reader) {
      if (r.isStart()) {
        var s = r.getStartData();
        if (names.contains(s.name) && s.type.equals("string")) entries.put(s.entry, s.name);
        continue;
      }
      if (r.isControl()) continue;
      if (entries.containsKey(r.getEntry())) {
        // 2027 record times are ns (the WPILOG file stores µs); the course works in µs.
        out.add(new Change(r.getTimestamp() / 1000, r.getString()));
      }
    }
    return new LoggedStrings(out);
  }

  public boolean isEmpty() {
    return changes.isEmpty();
  }

  /** The value at a time (the last one logged at or before it), or null before the first. */
  public String at(long timeUs) {
    String v = null;
    for (Change c : changes) {
      if (c.timeUs() > timeUs) break;
      v = c.value();
    }
    return v;
  }
}
