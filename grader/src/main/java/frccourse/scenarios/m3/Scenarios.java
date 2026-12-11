package frccourse.scenarios.m3;

import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Rotation2d;
import org.wpilib.networktables.NetworkTableInstance;
import frccourse.grader.api.AutoChooser;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DriveMetrics;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.Metrics;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.log.WpilogData;
import java.util.ArrayList;
import java.util.List;

/**
 * Milestone M3 (drive a measured path). The student's {@code SquareTest} (an auto chooser option,
 * "Square Test") drives a 3 m square by the robot's own odometry and comes back to where it
 * started: forward (the way the robot faces at the start), left, back, right, holding its heading.
 * It logs {@code SquareTest/Side} (1–4) and {@code SquareTest/Done} (fixed names). Real time,
 * maple-sim drive, no game pieces, {@code inPickupZone(null)}; the drivetrain is what Phase 3 left
 * (3.3's characterized radius, gains and slip current).
 *
 * <p>Every check compares quantities of the same run (the robot stops by its own logic, so the
 * 20 ms loop phase hardly matters):
 *
 * <ul>
 *   <li>M3.1-complete: seconds from enabling autonomous until {@code SquareTest/Done}.
 *   <li>M3.1-path: path following against truth: the Hausdorff distance (m) between the robot's
 *       true path and the 3 m square laid out from its true start pose and heading (every point
 *       of the path near the square, and every point of the square passed near).
 *   <li>M3.1-odometry: the worst distance between {@code Odometry/Robot} and the true pose.
 *   <li>M3.1-return: the true end point's distance from the true start point (what a tape measure
 *       says on the carpet), half a second after {@code Done}.
 * </ul>
 *
 * Robot mode ({@code -Pset=robot}): M3.1-complete and M3.1-path from the robot's own log (the
 * odometry stands in for truth: the path check then shows how well the command follows its own
 * odometry). The end point on the carpet is measured with a tape and written in the issue.
 *
 * <p>Hidden variations: the start heading (one of four) and where on the field the square lies.
 */
public final class Scenarios implements ChapterScenarios {
  static final String ODOMETRY = "Odometry/Robot";
  static final String SIDE = "SquareTest/Side";
  static final String DONE = "SquareTest/Done";
  static final String AUTO = "Square Test";
  static final double SIDE_M = 3.0;
  /** After Done, the robot has this long to settle before its end point is measured (s). */
  static final double SETTLE_S = 0.5;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "square",
        (s, v) -> {
          double h = v.pick("facing %s°", 0.0, 90.0, 180.0, -90.0);
          double cx = v.uniform(4.0, 3.6, 4.4, "square centre x %.1f m");
          double cy = v.uniform(3.0, 2.7, 3.3, "y %.1f m");
          Rotation2d r = Rotation2d.fromDegrees(h);
          // the start corner: the square (forward 3 m, left 3 m) centred on (cx, cy)
          double sx = cx - 1.5 * (r.getCos() - r.getSin());
          double sy = cy - 1.5 * (r.getSin() + r.getCos());
          Pose2d start = new Pose2d(sx, sy, r);
          s.realtime()
              .timeoutS(70)
              .world(w -> w.gamePieces(false).inPickupZone(null).startPose(start))
              .script(
                  ds -> {
                    ds.waitS(0.5);
                    NetworkTableInstance nt = NetworkTableInstance.getDefault();
                    ds.waitUntil(
                        "chooser offers " + AUTO,
                        w -> java.util.Arrays.asList(nt.getEntry(AutoChooser.OPTIONS).getStringArray(new String[0])).contains(AUTO),
                        20.0);
                    ds.world("auto chooser: " + AUTO, w -> nt.getEntry(AutoChooser.SELECT).setString(AUTO));
                    ds.waitUntil("chooser picked " + AUTO, w -> AUTO.equals(nt.getEntry(AutoChooser.ACTIVE).getString("")), 5.0);
                    ds.waitS(0.5).enableAutonomous().mark("go");
                    ds.waitUntil("drove the square", w -> w.mapleDrive().distanceM() >= 4 * SIDE_M - 0.3, 30);
                    ds.waitS(3.0).mark("end").disable().waitS(0.3);
                  });
        });

    c.metric("M3.1-complete", Scenarios::complete);
    c.metric("M3.1-path", Scenarios::path);
    c.metric("M3.1-odometry", Scenarios::odometry);
    c.metric("M3.1-return", Scenarios::ret);

    c.robotLog("M3.1-complete", Scenarios::robotComplete);
    c.robotLog("M3.1-path", Scenarios::robotPath);
  }

  // ---------------------------------------------------------------- the test's own log

  /** When each side started and when Done came (s since enable; NaN if never). */
  record Steps(double[] sideS, double doneS) {
    boolean started() {
      return !Double.isNaN(sideS[1]);
    }

    boolean done() {
      return !Double.isNaN(doneS);
    }

    int lastSide() {
      for (int i = 4; i >= 1; i--) if (!Double.isNaN(sideS[i])) return i;
      return 0;
    }
  }

  static Steps steps(RunContext run) {
    double[] side = {Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN};
    TimeSeries s = run.logged(SIDE);
    if (s != null) {
      for (int i = 0; i < s.t().length; i++) {
        int n = (int) Math.round(s.v()[i]);
        if (n >= 1 && n <= 4 && Double.isNaN(side[n])) side[n] = s.t()[i];
      }
    }
    double done = Double.NaN;
    TimeSeries d = run.logged(DONE);
    if (d != null && !Double.isNaN(side[1])) {
      for (int i = 0; i < d.t().length; i++) {
        if (d.v()[i] > 0.5 && d.t()[i] >= side[1]) {
          done = d.t()[i];
          break;
        }
      }
    }
    return new Steps(side, done);
  }

  /** The part of the run to grade: from enabling to Done + settle (or the end mark). */
  static double until(RunContext run, Steps st) {
    return st.done() ? Math.min(run.markS("end"), st.doneS() + SETTLE_S) : run.markS("end");
  }

  static Measurement neverStarted(Graph g, RunContext run) {
    return Measurement.of(Double.POSITIVE_INFINITY)
        .graph(g)
        .window(run.markS("go"), run.markS("end"))
        .note("SquareTest/Side was never logged: the Square Test never ran")
        .pattern("never-started");
  }

  // ---------------------------------------------------------------- the square

  /** The square laid out from a start pose: corners A (start), B, C, D, back to A. */
  static double[][] corners(double x0, double y0, double headingRad) {
    double c = Math.cos(headingRad), s = Math.sin(headingRad);
    double[][] local = {{0, 0}, {SIDE_M, 0}, {SIDE_M, SIDE_M}, {0, SIDE_M}, {0, 0}};
    double[][] out = new double[5][2];
    for (int i = 0; i < 5; i++) {
      out[i][0] = x0 + c * local[i][0] - s * local[i][1];
      out[i][1] = y0 + s * local[i][0] + c * local[i][1];
    }
    return out;
  }

  static double segDist(double px, double py, double[] a, double[] b) {
    double dx = b[0] - a[0], dy = b[1] - a[1];
    double len2 = dx * dx + dy * dy;
    double u = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((px - a[0]) * dx + (py - a[1]) * dy) / len2));
    return Math.hypot(px - (a[0] + u * dx), py - (a[1] + u * dy));
  }

  static double toSquare(double[][] sq, double px, double py) {
    double best = Double.POSITIVE_INFINITY;
    for (int i = 0; i < 4; i++) best = Math.min(best, segDist(px, py, sq[i], sq[i + 1]));
    return best;
  }

  /**
   * Hausdorff distance between a path (t, x, y) and the square: {worst (m), time of the worst
   * point of the path (s), 1 if that worst came from a part of the square the path never got near
   * (else 0), index of the nearest corner to the worst point}.
   */
  static double[] hausdorff(double[] t, double[] x, double[] y, double[][] sq) {
    double worst = 0, at = t.length > 0 ? t[0] : 0, missed = 0;
    for (int i = 0; i < t.length; i++) {
      double d = toSquare(sq, x[i], y[i]);
      if (d > worst) {
        worst = d;
        at = t[i];
        missed = 0;
      }
    }
    for (int k = 0; k < 4; k++) {
      int n = 150; // every 2 cm
      for (int j = 0; j <= n; j++) {
        double px = sq[k][0] + (sq[k + 1][0] - sq[k][0]) * j / n;
        double py = sq[k][1] + (sq[k + 1][1] - sq[k][1]) * j / n;
        double best = Double.POSITIVE_INFINITY, bestT = at;
        for (int i = 0; i < t.length; i++) {
          double d = Math.hypot(x[i] - px, y[i] - py);
          if (d < best) {
            best = d;
            bestT = t[i];
          }
        }
        if (best > worst) {
          worst = best;
          at = bestT;
          missed = 1;
        }
      }
    }
    return new double[] {worst, at, missed};
  }

  /** True when (px, py) is outside the square's area. */
  static boolean outside(double[][] sq, double px, double py, double x0, double y0, double h) {
    double c = Math.cos(h), s = Math.sin(h);
    double lx = c * (px - x0) + s * (py - y0), ly = -s * (px - x0) + c * (py - y0);
    return lx < -1e-3 || lx > SIDE_M + 1e-3 || ly < -1e-3 || ly > SIDE_M + 1e-3;
  }

  /** Distance from (px, py) to the nearest corner. */
  static double nearestCorner(double[][] sq, double px, double py) {
    double best = Double.POSITIVE_INFINITY;
    for (int i = 0; i < 4; i++) best = Math.min(best, Math.hypot(px - sq[i][0], py - sq[i][1]));
    return best;
  }

  // ---------------------------------------------------------------- graphs

  /** Distance of the true position from the square, and the odometry's error, over the run. */
  static Graph pathGraph(RunContext run, double[][] sq, double to) {
    double a = run.markS("go") - 0.3;
    TimeSeries x = run.truth("Drive/XMeters", a, to, 0.01), y = run.truth("Drive/YMeters", a, to, 0.01);
    double[] d = new double[x.t().length];
    for (int i = 0; i < d.length; i++) d[i] = toSquare(sq, x.v()[i], y.v()[i]);
    Graph g = new Graph("The square: the true path's distance from the square, and the odometry's error", "m")
        .add("true distance from the square (m)", Graph.Style.TRUTH, x.t(), d);
    if (DriveMetrics.hasPose(run, ODOMETRY)) {
      g.add(DriveMetrics.poseError(run, ODOMETRY, 0.04).window(a, to), Graph.Style.MEASURED);
    }
    TimeSeries side = run.logged(SIDE);
    if (side != null) g.add(side.window(a, to).map("SquareTest/Side (x0.01)", v -> v * 0.01), Graph.Style.SETPOINT);
    return g.limitLine(true);
  }

  static double[][] trueSquare(RunContext run) {
    double go = run.markS("go");
    return corners(
        run.truthAt("Drive/XMeters", go),
        run.truthAt("Drive/YMeters", go),
        Math.toRadians(run.truthAt("Drive/HeadingDegrees", go)));
  }

  // ---------------------------------------------------------------- the checks

  static Measurement complete(RunContext run) {
    Steps st = steps(run);
    double go = run.markS("go"), end = run.markS("end");
    Graph g = new Graph("The Square Test: which side, and the true speed", "side, m/s")
        .add(run.truth("Drive/SpeedMps", go - 0.3, end, 0.01), Graph.Style.TRUTH);
    TimeSeries side = run.logged(SIDE);
    if (side != null) g.add(side.window(go - 0.3, end), Graph.Style.SETPOINT);
    TimeSeries done = run.logged(DONE);
    if (done != null) g.add(done.window(go - 0.3, end).map(DONE, v -> v), Graph.Style.MEASURED);
    if (!st.started()) return neverStarted(g, run);
    if (!st.done()) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .window(st.sideS()[st.lastSide()], end)
          .note("the test never logged Done; last side: " + st.lastSide())
          .pattern("stuck");
    }
    return Measurement.of(st.doneS() - go).graph(g).window(go, st.doneS());
  }

  static Measurement path(RunContext run) {
    Steps st = steps(run);
    double[][] sq = trueSquare(run);
    double go = run.markS("go"), to = until(run, st);
    Graph g = pathGraph(run, sq, to);
    if (!st.started()) return neverStarted(g, run);
    TimeSeries x = run.truth("Drive/XMeters", go, to, 0.01), y = run.truth("Drive/YMeters", go, to, 0.01);
    double[] h = hausdorff(x.t(), x.v(), y.v(), sq);
    Measurement m = Measurement.of(h[0]).graph(g).window(Math.max(go, h[1] - 1.0), Math.min(to, h[1] + 1.0));
    double px = run.truthAt("Drive/XMeters", h[1]), py = run.truthAt("Drive/YMeters", h[1]);
    double head = Math.toRadians(run.truthAt("Drive/HeadingDegrees", go));
    // the odometry's own error where the path is worst: if it explains the miss, the robot
    // followed a wrong odometry; otherwise the command drove off the square by itself
    double odo = DriveMetrics.hasPose(run, ODOMETRY) ? DriveMetrics.poseError(run, ODOMETRY, 0.04).at(h[1]) : 0;
    if (h[2] > 0.5) m.note(String.format("the path never came within %.2f m of part of the square", h[0]));
    if (h[2] > 0.5 && !st.done()) m.pattern("stuck");
    else if (odo > 0.5 * h[0]) m.pattern("odometry-off");
    else if (h[2] > 0.5) m.pattern("cuts-corners");
    else if (outside(sq, px, py, sq[0][0], sq[0][1], head) && nearestCorner(sq, px, py) < 0.8) m.pattern("overshoot");
    return m;
  }

  static Measurement odometry(RunContext run) {
    Steps st = steps(run);
    double go = run.markS("go"), to = until(run, st);
    Graph g = pathGraph(run, trueSquare(run), to);
    if (!st.started()) return neverStarted(g, run);
    double driven = run.truthAt("Drive/DistanceMeters", to) - run.truthAt("Drive/DistanceMeters", go);
    if (driven < 4 * SIDE_M - 1.0) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .window(go, to)
          .note(String.format("the robot drove only %.1f m of the square's %.0f m", driven, 4 * SIDE_M))
          .pattern("stuck");
    }
    double[] e = DriveMetrics.maxPoseError(run, ODOMETRY, 0.04, go, to);
    Measurement m = Measurement.of(e[0]).graph(g).window(Math.max(go, e[1] - 1.0), Math.min(to, e[1] + 0.5));
    double slip = Metrics.peakAbs(run, "Drive/MaxSlipMps", go, to);
    m.pattern(slip > 0.2 ? "slip" : "radius");
    return m;
  }

  static Measurement ret(RunContext run) {
    Steps st = steps(run);
    double go = run.markS("go"), to = until(run, st);
    double x0 = run.truthAt("Drive/XMeters", go), y0 = run.truthAt("Drive/YMeters", go);
    TimeSeries x = run.truth("Drive/XMeters", go - 0.3, to, 0.01), y = run.truth("Drive/YMeters", go - 0.3, to, 0.01);
    double[] d = new double[x.t().length];
    for (int i = 0; i < d.length; i++) d[i] = Math.hypot(x.v()[i] - x0, y.v()[i] - y0);
    Graph g = new Graph("Back at the start? The true distance from the start point", "m")
        .add("true distance from the start (m)", Graph.Style.TRUTH, x.t(), d);
    TimeSeries ox = run.logged(ODOMETRY + "/x"), oy = run.logged(ODOMETRY + "/y");
    if (ox != null && oy != null) {
      double ox0 = ox.at(go), oy0 = oy.at(go);
      int n = Math.min(ox.t().length, oy.t().length);
      List<Double> tt = new ArrayList<>(), vv = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        if (ox.t()[i] < go - 0.3 || ox.t()[i] > to) continue;
        tt.add(ox.t()[i]);
        vv.add(Math.hypot(ox.v()[i] - ox0, oy.v()[i] - oy0));
      }
      g.add("Odometry/Robot distance from its start (m)", Graph.Style.MEASURED,
          tt.stream().mapToDouble(Double::doubleValue).toArray(), vv.stream().mapToDouble(Double::doubleValue).toArray());
    }
    g.limitLine(true);
    if (!st.started()) return neverStarted(g, run);
    double driven = run.truthAt("Drive/DistanceMeters", to) - run.truthAt("Drive/DistanceMeters", go);
    if (driven < 4 * SIDE_M - 1.0) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .window(go, to)
          .note(String.format("the robot drove only %.1f m of the square's %.0f m", driven, 4 * SIDE_M))
          .pattern("stuck");
    }
    double xe = run.truthAt("Drive/XMeters", to), ye = run.truthAt("Drive/YMeters", to);
    double err = Math.hypot(xe - x0, ye - y0);
    Measurement m = Measurement.of(err).graph(g).window(Double.isNaN(st.sideS()[4]) ? go : st.sideS()[4], to);
    // where it stopped: past the start (outside the square), short of it (inside), or where a
    // wrong odometry said the start was
    double[][] sq = trueSquare(run);
    double head = Math.toRadians(run.truthAt("Drive/HeadingDegrees", go));
    if (DriveMetrics.hasPose(run, ODOMETRY) && DriveMetrics.poseErrorAt(run, ODOMETRY, 0.04, to) > 0.5 * err) {
      m.pattern("odometry-off");
    } else if (outside(sq, xe, ye, x0, y0, head)) {
      m.pattern("overshoot");
    } else {
      m.pattern("stopped-short");
    }
    return m;
  }

  // ---------------------------------------------------------------- robot mode (no truth)

  /** First loop (µs) at which a numeric key satisfies a test, or -1. */
  static long firstWhen(WpilogData log, String key, java.util.function.DoublePredicate test) {
    String k = log.resolve(key);
    if (k == null) return -1;
    WpilogData.Series s = log.get(k);
    for (long t : log.loopTimes()) {
      double v = s.at(t);
      if (!Double.isNaN(v) && test.test(v)) return t;
    }
    return -1;
  }

  static Measurement robotComplete(WpilogData log) {
    long start = firstWhen(log, SIDE, v -> v >= 0.5);
    if (start < 0) return Measurement.of(Double.POSITIVE_INFINITY).note("SquareTest/Side was never logged");
    long done = -1;
    String k = log.resolve(DONE);
    if (k != null) {
      WpilogData.Series s = log.get(k);
      for (long t : log.loopTimes()) {
        if (t >= start && s.at(t) > 0.5) {
          done = t;
          break;
        }
      }
    }
    if (done < 0) return Measurement.of(Double.POSITIVE_INFINITY).note("SquareTest/Done never came");
    return Measurement.of((done - start) / 1e6);
  }

  /** On the robot: the odometry's path against the square laid out from the odometry's start. */
  static Measurement robotPath(WpilogData log) {
    long start = firstWhen(log, SIDE, v -> v >= 0.5);
    String xk = log.resolve(ODOMETRY + "/x"), yk = log.resolve(ODOMETRY + "/y"), rk = log.resolve(ODOMETRY + "/rotation");
    if (start < 0 || xk == null || yk == null || rk == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("no SquareTest/Side or Odometry/Robot in the log");
    }
    WpilogData.Series xs = log.get(xk), ys = log.get(yk), rs = log.get(rk);
    long end = Long.MAX_VALUE;
    String dk = log.resolve(DONE);
    if (dk != null) {
      WpilogData.Series s = log.get(dk);
      for (long t : log.loopTimes()) {
        if (t >= start && s.at(t) > 0.5) {
          end = t + (long) (SETTLE_S * 1e6);
          break;
        }
      }
    }
    // the pose just before the test started
    long before = start;
    for (long t : log.loopTimes()) if (t < start) before = t;
    double[][] sq = corners(xs.at(before), ys.at(before), rs.at(before));
    List<double[]> pts = new ArrayList<>();
    for (long t : log.loopTimes()) {
      if (t < start || t > end) continue;
      pts.add(new double[] {t / 1e6, xs.at(t), ys.at(t)});
    }
    double[] tt = new double[pts.size()], x = new double[pts.size()], y = new double[pts.size()];
    for (int i = 0; i < tt.length; i++) {
      tt[i] = pts.get(i)[0];
      x[i] = pts.get(i)[1];
      y[i] = pts.get(i)[2];
    }
    double[] h = hausdorff(tt, x, y, sq);
    return Measurement.of(h[0]).note("by the robot's own odometry (no truth on a robot)");
  }
}
