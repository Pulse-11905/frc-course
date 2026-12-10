package frccourse.grader.api;

import java.util.ArrayList;
import java.util.List;

/**
 * What to draw for a check: series against sim time (seconds since enable). The grader adds the
 * limit line (when {@link #limitLine(boolean)}), shades the where-to-look window, and, for
 * {@code baselineGraphs} chapters, the same series from the materials commit ("before").
 */
public final class Graph {
  public enum Style {
    MEASURED,
    TRUTH,
    SETPOINT,
    OTHER
  }

  public record Series(String label, Style style, double[] t, double[] v) {}

  private final String title;
  private final String yLabel;
  private final List<Series> series = new ArrayList<>();
  private boolean limitLine;

  public Graph(String title, String yLabel) {
    this.title = title;
    this.yLabel = yLabel;
  }

  public Graph add(String label, Style style, double[] t, double[] v) {
    series.add(new Series(label, style, t, v));
    return this;
  }

  public Graph add(RunContext.TimeSeries s, Style style) {
    return add(s.label(), style, s.t(), s.v());
  }

  /** Draw the check's limit as a horizontal line (when the y axis is the measured quantity). */
  public Graph limitLine(boolean on) {
    limitLine = on;
    return this;
  }

  public String title() {
    return title;
  }

  public String yLabel() {
    return yLabel;
  }

  public List<Series> series() {
    return series;
  }

  public boolean limitLine() {
    return limitLine;
  }
}
