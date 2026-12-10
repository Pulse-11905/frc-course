package frccourse.grader.api;

/**
 * One measured number for one check, plus what helps the student find the problem:
 *
 * <ul>
 *   <li>{@link #window(double, double)}: the sim-time window (seconds since enable) to look at;
 *   <li>{@link #pattern(String)}: a recognized common mistake, an id from the check's {@code
 *       patterns} in chapter.yml (ignored if chapter.yml doesn't define it);
 *   <li>{@link #graph(Graph)}: what to draw (measured vs truth/setpoint);
 *   <li>{@link #graded(double, double)}: optional, the sim-time span the value was computed over.
 *       A host stall (the machine paused, {@code HostStalls}) inside it discards the run; default:
 *       the whole enabled run.
 * </ul>
 *
 * The limit and comparator come from chapter.yml; the grader decides pass/fail.
 */
public final class Measurement {
  private final double value;
  private double[] window;
  private String pattern;
  private Graph graph;
  private String note;
  private double[] graded;

  private Measurement(double value) {
    this.value = value;
  }

  public static Measurement of(double value) {
    return new Measurement(value);
  }

  public Measurement window(double fromS, double toS) {
    window = new double[] {fromS, toS};
    return this;
  }

  public Measurement pattern(String id) {
    pattern = id;
    return this;
  }

  public Measurement graph(Graph g) {
    graph = g;
    return this;
  }

  /**
   * The sim-time span (seconds since enable) this value depends on. Only narrows where a host stall
   * discards the run; leave it out unless a stall elsewhere truly can't change the value.
   */
  public Measurement graded(double fromS, double toS) {
    graded = new double[] {fromS, toS};
    return this;
  }

  /** A short English note for logs (not shown to students). */
  public Measurement note(String n) {
    note = n;
    return this;
  }

  public double value() {
    return value;
  }

  public double[] window() {
    return window;
  }

  public String pattern() {
    return pattern;
  }

  public Graph graph() {
    return graph;
  }

  public String note() {
    return note;
  }

  /** {from, to} or null (the whole enabled run). */
  public double[] graded() {
    return graded;
  }
}
