package frccourse.grader.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The seeded randomness of one scenario run, and its description. In the <b>public</b> set every
 * value is its nominal; in the <b>hidden</b> set values are drawn from the seed, and each draw adds
 * a few words to {@link #description()} ("button held 1.4 s"), which the checklist shows when a
 * hidden run fails ("A hidden failure shows what varied", plan 08 §3).
 *
 * <p>Draw in a fixed order so a seed always means the same run.
 */
public final class Variation {
  private final long seed;
  private final boolean hidden;
  private final String event;
  private final Random random;
  private final List<String> notes = new ArrayList<>();

  public Variation(long seed, boolean hidden, String event) {
    this.seed = seed;
    this.hidden = hidden;
    this.event = event;
    this.random = new Random(seed * 0x9E3779B97F4A7C15L + 17);
  }

  public long seed() {
    return seed;
  }

  public boolean hidden() {
    return hidden;
  }

  /** 5.3 event mode: the failure id from {@code -Pevent}, or null. */
  public String event() {
    return event;
  }

  /** The run's random source (hidden set). Prefer the helpers, which also describe the draw. */
  public Random random() {
    return random;
  }

  /**
   * {@code nominal} in the public set; uniform in [lo, hi] in the hidden set, described with {@code
   * format} (a {@link String#format} pattern with one %f-style slot), e.g. "button held %.1f s".
   */
  public double uniform(double nominal, double lo, double hi, String format) {
    if (!hidden) return nominal;
    double v = lo + random.nextDouble() * (hi - lo);
    if (format != null) notes.add(String.format(format, v));
    return v;
  }

  /** {@code nominal} in public; one of {@code options} in hidden, described with {@code format}. */
  @SafeVarargs
  public final <T> T pick(String format, T nominal, T... options) {
    if (!hidden || options.length == 0) return nominal;
    T v = options[random.nextInt(options.length)];
    if (format != null) notes.add(String.format(format, v));
    return v;
  }

  /** True with probability {@code p} in the hidden set (never in public). */
  public boolean chance(double p, String noteIfTrue) {
    if (!hidden) return false;
    boolean b = random.nextDouble() < p;
    if (b && noteIfTrue != null) notes.add(noteIfTrue);
    return b;
  }

  /** Add a description line yourself. */
  public void note(String text) {
    notes.add(text);
  }

  /** "button held 1.4 s, pressed twice", or null when nothing varied. */
  public String description() {
    return notes.isEmpty() ? null : String.join(", ", notes);
  }
}
