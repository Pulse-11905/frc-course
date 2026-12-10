package frccourse.world;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ground truth, recorded by the world on its own thread: one row per world tick (1 ms), a fixed set
 * of named channels, preallocated (no allocation while recording). Single writer; readers may read
 * rows {@code < size()} from any thread.
 *
 * <p>Channel names are the world's log keys without the {@code World/} prefix, e.g. {@code
 * Arm/AngleDegrees}. Plus discrete {@link WorldEvent}s (collisions, shots, faults...).
 */
public final class TruthLog {
  private final Map<String, Integer> channels = new LinkedHashMap<>();
  private final List<String> names = new ArrayList<>();
  private double[] data;
  private long[] timeUs;
  private int cols;
  private int capacity;
  private volatile int size;
  private int decimate = 1;
  private int tickCount;
  private boolean frozen;
  private final List<WorldEvent> events = Collections.synchronizedList(new ArrayList<>());
  private double[] row;

  /** Register a channel (before {@link #allocate}). Returns its column. */
  public synchronized int channel(String name) {
    if (frozen) throw new IllegalStateException("channels are fixed once recording starts");
    return channels.computeIfAbsent(
        name,
        n -> {
          names.add(n);
          return names.size() - 1;
        });
  }

  /** Allocate room for {@code seconds} of 1 ms rows, keeping every {@code decimate}-th tick. */
  public synchronized void allocate(double seconds, int decimate) {
    frozen = true;
    this.decimate = Math.max(1, decimate);
    cols = names.size();
    capacity = (int) Math.ceil(seconds * 1000.0 / this.decimate) + 16;
    data = new double[capacity * cols];
    timeUs = new long[capacity];
    row = new double[cols];
  }

  /** The row being built this tick (write values with {@link #set}). */
  public void set(int col, double v) {
    row[col] = v;
  }

  /** Close this tick's row, stamped {@code tUs} (FPGA µs). Rows past capacity are dropped. */
  public void commit(long tUs) {
    if (data == null) return;
    if (tickCount++ % decimate != 0) return;
    int i = size;
    if (i >= capacity) return;
    System.arraycopy(row, 0, data, i * cols, cols);
    timeUs[i] = tUs;
    size = i + 1;
  }

  public void event(WorldEvent e) {
    events.add(e);
  }

  public List<WorldEvent> events() {
    synchronized (events) {
      return new ArrayList<>(events);
    }
  }

  public int size() {
    return size;
  }

  public List<String> channelNames() {
    return Collections.unmodifiableList(names);
  }

  public boolean has(String name) {
    return channels.containsKey(name);
  }

  public int col(String name) {
    Integer c = channels.get(name);
    if (c == null) throw new IllegalArgumentException("no truth channel " + name + "; have " + names);
    return c;
  }

  public long timeUs(int row) {
    return timeUs[row];
  }

  public double get(int row, int col) {
    return data[row * cols + col];
  }

  /** Index of the last row at or before {@code tUs}, or -1. */
  public int indexAt(long tUs) {
    int lo = 0, hi = size - 1, ans = -1;
    while (lo <= hi) {
      int mid = (lo + hi) >>> 1;
      if (timeUs[mid] <= tUs) {
        ans = mid;
        lo = mid + 1;
      } else hi = mid - 1;
    }
    return ans;
  }

  /** Value of a channel at a time (last row at or before it), NaN before the first row. */
  public double at(String name, long tUs) {
    int i = indexAt(tUs);
    return i < 0 ? Double.NaN : get(i, col(name));
  }

  public void writeCsv(Path file, int every) throws IOException {
    try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      w.write("fpgaUs");
      for (String n : names) w.write("," + n);
      w.write('\n');
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < size; i += Math.max(1, every)) {
        sb.setLength(0);
        sb.append(timeUs[i]);
        for (int c = 0; c < cols; c++) sb.append(',').append((float) get(i, c));
        sb.append('\n');
        w.write(sb.toString());
      }
    }
  }
}
