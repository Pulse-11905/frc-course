package frccourse.world;

import java.util.ArrayList;
import java.util.List;

/**
 * The real-time physics thread's late ticks: every tick that came at least {@code recordMs} after
 * the one before it (wall clock), with the world time it ended at, plus the wall time the physics
 * never simulated (a tick integrates at most {@link #MAX_STEP_NANOS}, so after a 300 ms pause the
 * world is 280 ms behind the wall clock). The grader reads them to tell a host stall (the whole
 * machine paused: the world thread, the Talon sim and the robot alike) from a slow robot loop.
 *
 * <p>Written by the physics thread, read by anyone (synchronized; a late tick is rare). Bounded.
 */
public final class TickGaps {
  /** A tick integrates at most this much wall time (World's real-time loop). */
  public static final long MAX_STEP_NANOS = 20_000_000L;

  /** One late tick: the gap ended at world time {@code endUs} (FPGA µs) and lasted {@code ms}. */
  public record Gap(long endUs, double ms) {
    public long startUs() {
      return endUs - Math.round(ms * 1000);
    }
  }

  private final long recordNanos;
  private final int max;
  private final List<Gap> gaps = new ArrayList<>();
  private long lostNanos;
  private int dropped;

  /** Keep gaps of at least {@code recordMs}, at most {@code max} of them (later ones are counted). */
  public TickGaps(double recordMs, int max) {
    this.recordNanos = (long) (recordMs * 1e6);
    this.max = max;
  }

  /** One tick that came {@code dtNanos} after the one before it and ended at world time {@code endUs}. */
  public synchronized void tick(long endUs, long dtNanos) {
    if (dtNanos > MAX_STEP_NANOS) lostNanos += dtNanos - MAX_STEP_NANOS;
    if (dtNanos < recordNanos) return;
    if (gaps.size() < max) gaps.add(new Gap(endUs, dtNanos / 1e6));
    else dropped++;
  }

  public synchronized List<Gap> gaps() {
    return List.copyOf(gaps);
  }

  /** Wall time the physics didn't simulate (the sum of every tick's excess over 20 ms). */
  public synchronized double lostMs() {
    return lostNanos / 1e6;
  }

  /** Gaps past {@code max} that weren't kept. */
  public synchronized int dropped() {
    return dropped;
  }
}
