package frccourse.grader.graph;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/**
 * Draws a check's graph as a PNG with headless AWT: the series against sim time, the limit as a
 * red dashed line, and the where-to-look window shaded. Readable at GitHub comment size.
 */
public final class GraphRenderer {
  public record Line(String label, String style, double[] t, double[] v, boolean before) {}

  public static final class Spec {
    public String title = "";
    public String subtitle = "";
    public String yLabel = "";
    public String xLabel = "time since enable (s)";
    public final List<Line> lines = new ArrayList<>();
    public Double limit;
    public String limitLabel;
    public double[] window;
  }

  private static final int W = 960, H = 480;
  private static final int L = 80, R = 24, T = 84, B = 56;

  private GraphRenderer() {}

  public static void render(Spec s, Path png) throws IOException {
    System.setProperty("java.awt.headless", "true");
    BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setColor(Color.WHITE);
    g.fillRect(0, 0, W, H);

    double t0 = Double.POSITIVE_INFINITY, t1 = Double.NEGATIVE_INFINITY;
    double y0 = Double.POSITIVE_INFINITY, y1 = Double.NEGATIVE_INFINITY;
    for (Line l : s.lines) {
      for (int i = 0; i < l.t().length; i++) {
        if (!Double.isFinite(l.v()[i])) continue;
        t0 = Math.min(t0, l.t()[i]);
        t1 = Math.max(t1, l.t()[i]);
        y0 = Math.min(y0, l.v()[i]);
        y1 = Math.max(y1, l.v()[i]);
      }
    }
    if (s.limit != null) {
      y0 = Math.min(y0, s.limit);
      y1 = Math.max(y1, s.limit);
    }
    if (!Double.isFinite(t0)) {
      t0 = 0;
      t1 = 1;
      y0 = 0;
      y1 = 1;
    }
    if (t1 - t0 < 1e-6) t1 = t0 + 1;
    if (y1 - y0 < 1e-9) {
      y0 -= 1;
      y1 += 1;
    }
    double pad = (y1 - y0) * 0.08;
    y0 -= pad;
    y1 += pad;
    final double ft0 = t0, ft1 = t1, fy0 = y0, fy1 = y1;
    int pw = W - L - R, ph = H - T - B;
    java.util.function.DoubleUnaryOperator px = t -> L + (t - ft0) / (ft1 - ft0) * pw;
    java.util.function.DoubleUnaryOperator py = y -> T + ph - (y - fy0) / (fy1 - fy0) * ph;

    // where-to-look window
    if (s.window != null) {
      g.setColor(new Color(255, 214, 102, 110));
      int a = (int) px.applyAsDouble(Math.max(t0, s.window[0]));
      int b = (int) px.applyAsDouble(Math.min(t1, s.window[1]));
      g.fillRect(a, T, Math.max(2, b - a), ph);
      g.setColor(new Color(150, 110, 0));
      g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
      g.drawString("where to look", a + 4, T + 14);
    }
    // grid + ticks
    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
    for (double tick : ticks(t0, t1)) {
      int x = (int) px.applyAsDouble(tick);
      g.setColor(new Color(230, 230, 230));
      g.drawLine(x, T, x, T + ph);
      g.setColor(Color.DARK_GRAY);
      String lab = fmt(tick);
      g.drawString(lab, x - g.getFontMetrics().stringWidth(lab) / 2, T + ph + 16);
    }
    for (double tick : ticks(y0, y1)) {
      int y = (int) py.applyAsDouble(tick);
      g.setColor(new Color(230, 230, 230));
      g.drawLine(L, y, L + pw, y);
      g.setColor(Color.DARK_GRAY);
      String lab = fmt(tick);
      g.drawString(lab, L - 8 - g.getFontMetrics().stringWidth(lab), y + 4);
    }
    g.setColor(Color.GRAY);
    g.drawRect(L, T, pw, ph);
    g.setColor(Color.DARK_GRAY);
    g.drawString(s.xLabel, L + pw / 2 - g.getFontMetrics().stringWidth(s.xLabel) / 2, H - 16);
    Graphics2D gr = (Graphics2D) g.create();
    gr.rotate(-Math.PI / 2);
    gr.drawString(s.yLabel, -(T + ph / 2) - gr.getFontMetrics().stringWidth(s.yLabel) / 2, 18);
    gr.dispose();

    // limit
    if (s.limit != null) {
      int y = (int) py.applyAsDouble(s.limit);
      g.setColor(new Color(200, 30, 30));
      g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[] {8, 6}, 0));
      g.drawLine(L, y, L + pw, y);
      g.setStroke(new BasicStroke(1));
      g.drawString(s.limitLabel == null ? "limit" : s.limitLabel, L + pw - 160, y - 6);
    }
    // series
    List<String> legend = new ArrayList<>();
    List<Color> legendColors = new ArrayList<>();
    List<Boolean> legendDashed = new ArrayList<>();
    List<Boolean> legendPoints = new ArrayList<>();
    int colorIdx = 0, pointsIdx = 0;
    Color[] points = {new Color(200, 30, 30), new Color(30, 150, 60)};
    Color[] others = {new Color(140, 80, 200), new Color(20, 150, 150), new Color(200, 120, 20)};
    for (Line l : s.lines) {
      Color c;
      boolean dashed = false;
      float width = 2.2f;
      switch (l.style()) {
        case "truth" -> {
          c = new Color(20, 20, 20);
          dashed = true;
        }
        case "setpoint" -> {
          c = new Color(30, 150, 60);
          dashed = true;
        }
        case "measured" -> c = new Color(31, 100, 220);
        case "points" -> c = points[pointsIdx++ % points.length];
        default -> c = others[colorIdx++ % others.length];
      }
      if (l.before()) {
        c = new Color(c.getRed(), c.getGreen(), c.getBlue(), 90);
        width = 1.6f;
      }
      g.setColor(c);
      g.setStroke(dashed
          ? new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10, new float[] {6, 4}, 0)
          : new BasicStroke(width));
      Path2D path = new Path2D.Double();
      boolean started = false;
      for (int i = 0; i < l.t().length; i++) {
        if (!Double.isFinite(l.v()[i])) {
          started = false;
          continue;
        }
        double x = px.applyAsDouble(l.t()[i]), y = py.applyAsDouble(l.v()[i]);
        if (!started) path.moveTo(x, y);
        else path.lineTo(x, y);
        started = true;
      }
      if ("points".equals(l.style())) {
        for (int i = 0; i < l.t().length; i++) {
          if (!Double.isFinite(l.v()[i])) continue;
          double x = px.applyAsDouble(l.t()[i]), y = py.applyAsDouble(l.v()[i]);
          g.fillOval((int) x - 5, (int) y - 5, 10, 10);
        }
      } else {
        g.draw(path);
      }
      legend.add(l.label());
      legendColors.add(c);
      legendDashed.add(dashed);
      legendPoints.add("points".equals(l.style()));
    }
    g.setStroke(new BasicStroke(1));
    // legend
    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
    // legend: one row between the subtitle and the plot, so it never hides data
    int ly = T - 10, lx = L;
    for (int i = 0; i < legend.size(); i++) {
      g.setColor(legendColors.get(i));
      g.setStroke(legendDashed.get(i)
          ? new BasicStroke(2.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10, new float[] {6, 4}, 0)
          : new BasicStroke(2.2f));
      if (legendPoints.get(i)) g.fillOval(lx + 7, ly - 9, 10, 10);
      else g.drawLine(lx, ly - 4, lx + 24, ly - 4);
      g.setStroke(new BasicStroke(1));
      g.setColor(Color.BLACK);
      g.drawString(legend.get(i), lx + 30, ly);
      lx += 30 + g.getFontMetrics().stringWidth(legend.get(i)) + 24; // one row: 1-4 series in practice
    }
    // titles
    g.setColor(Color.BLACK);
    g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 17));
    g.drawString(s.title, L, 26);
    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
    g.setColor(new Color(70, 70, 70));
    g.drawString(s.subtitle, L, 46);
    g.dispose();
    png.toFile().getParentFile().mkdirs();
    ImageIO.write(img, "png", png.toFile());
  }

  static List<Double> ticks(double lo, double hi) {
    double span = hi - lo;
    double step = Math.pow(10, Math.floor(Math.log10(span / 6)));
    for (double m : new double[] {1, 2, 5, 10}) {
      if (span / (step * m) <= 8) {
        step *= m;
        break;
      }
    }
    List<Double> out = new ArrayList<>();
    for (double v = Math.ceil(lo / step) * step; v <= hi + 1e-9; v += step) out.add(Math.abs(v) < 1e-12 ? 0 : v);
    return out;
  }

  static String fmt(double v) {
    double a = Math.abs(v);
    if (a >= 100 || v == Math.rint(v)) return String.format(Locale.ROOT, "%.0f", v);
    if (a >= 1) return String.format(Locale.ROOT, "%.1f", v);
    return String.format(Locale.ROOT, "%.2f", v);
  }
}
