package frccourse.grader.api;

import edu.wpi.first.math.geometry.Translation2d;
import frccourse.grader.log.WpilogData;
import java.util.ArrayList;
import java.util.List;

/**
 * Drive measurements (Phases 3–4): the robot's logged pose ("the ghost", e.g. the template's
 * {@code Odometry/Robot}, a Pose2d) against the world's true pose ({@code Drive/XMeters},
 * {@code Drive/YMeters}, {@code Drive/HeadingDegrees}).
 *
 * <p>The robot logs its pose once per loop, stamped with the loop's start time; the estimate is
 * up to one loop (+ CAN) late. So each logged sample is compared with the truth over a small lag
 * window and the best match counts ({@code maxLagS}, typically 0.04 s).
 */
public final class DriveMetrics {
  private DriveMetrics() {}

  /** True if the robot logged a Pose2d under {@code key} (needs the grader's Pose2d decoding). */
  public static boolean hasPose(RunContext run, String key) {
    return run.log().resolve(key + "/x") != null;
  }

  /**
   * Translation error (m) between the logged pose {@code key} and the true pose at every robot
   * loop, allowing the log to lag the truth by 0 … {@code maxLagS}.
   */
  public static RunContext.TimeSeries poseError(RunContext run, String key, double maxLagS) {
    RunContext.TimeSeries x = run.logged(key + "/x");
    RunContext.TimeSeries y = run.logged(key + "/y");
    if (x == null || y == null) throw new IllegalStateException("the robot didn't log a Pose2d at " + key);
    List<double[]> pts = new ArrayList<>();
    int n = Math.min(x.t().length, y.t().length);
    for (int i = 0; i < n; i++) {
      double s = x.t()[i];
      Translation2d logged = new Translation2d(x.v()[i], y.v()[i]);
      double best = Double.POSITIVE_INFINITY;
      for (double lag = 0; lag <= maxLagS + 1e-9; lag += 0.002) {
        double tx = run.truthAt("Drive/XMeters", s - lag), ty = run.truthAt("Drive/YMeters", s - lag);
        if (Double.isNaN(tx)) continue;
        best = Math.min(best, logged.getDistance(new Translation2d(tx, ty)));
      }
      if (best != Double.POSITIVE_INFINITY) pts.add(new double[] {s, best});
    }
    double[] t = new double[pts.size()], v = new double[pts.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = pts.get(i)[0];
      v[i] = pts.get(i)[1];
    }
    return new RunContext.TimeSeries(key + " error (m)", t, v);
  }

  /** {worst error (m), its time (s)} between two times. */
  public static double[] maxPoseError(RunContext run, String key, double maxLagS, double fromS, double toS) {
    RunContext.TimeSeries e = poseError(run, key, maxLagS).window(fromS, toS);
    double worst = 0, at = fromS;
    for (int i = 0; i < e.t().length; i++) {
      if (e.v()[i] > worst) {
        worst = e.v()[i];
        at = e.t()[i];
      }
    }
    return new double[] {worst, at};
  }

  /** The error at the last robot loop at or before {@code s}. */
  public static double poseErrorAt(RunContext run, String key, double maxLagS, double s) {
    return poseError(run, key, maxLagS).at(s);
  }

  /** The logged pose's components (for graphs): x, y and heading (deg). */
  public static RunContext.TimeSeries[] loggedPose(RunContext run, String key) {
    RunContext.TimeSeries r = run.logged(key + "/rotation");
    return new RunContext.TimeSeries[] {
      run.logged(key + "/x"), run.logged(key + "/y"), r == null ? null : r.map(key + " heading (deg)", Math::toDegrees)
    };
  }

  /** Raw access for checks that need the log's own timestamps. */
  public static WpilogData.Series series(RunContext run, String key, String part) {
    String name = run.log().resolve(key + "/" + part);
    return name == null ? null : run.log().get(name);
  }
}
