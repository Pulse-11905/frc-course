package frccourse.scenarios.ch4_1;

import edu.wpi.first.math.geometry.Transform3d;
import edu.wpi.first.hal.AllianceStationID;
import edu.wpi.first.math.geometry.Translation3d;
import edu.wpi.first.wpilibj.simulation.DriverStationSim;
import frccourse.grader.api.DriveMetrics;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import java.util.ArrayList;
import java.util.List;

/**
 * Pose checks shared by the Phase 4 chapters (4.1, 4.2, 4.4, 4.5, M4): the robot's estimate
 * ({@code Odometry/Robot}, the template's ghost) against the world's true pose of the same run.
 */
public final class PoseChecks {
  public static final String ESTIMATE = "Odometry/Robot";

  private PoseChecks() {}

  /** The driver profile's deadband (chapter 3.2's {@code DriverProfile}, and the template's). */
  static final double DEADBAND = 0.1;

  /**
   * The stick deflection that asks for the speed the template's drive gave at {@code
   * templateStick}. Phase 4's scenarios were designed on the template's stick drive (deadband 0.1,
   * then squared); from chapter 3.2 the student's drive cubes the deflection instead ({@code
   * DriverProfile}), so the same stick would ask for much less. Keeps each scenario's speeds.
   */
  public static double stick(double templateStick) {
    double d = Math.max(0.0, (Math.abs(templateStick) - DEADBAND) / (1.0 - DEADBAND));
    double cubed = Math.pow(d * d, 1.0 / 3.0);
    return Math.copySign(DEADBAND + (1.0 - DEADBAND) * cubed, templateStick);
  }

  /**
   * The driver station says blue. The simulated DS's own default isn't blue, and from chapter 3.1
   * the student's field-relative drive and the alliance helper turn everything around on red; the
   * Phase 4 scenarios are written from blue's side.
   */
  public static DsScript blue(DsScript ds) {
    return ds.world(
        "the driver station says blue",
        w -> {
          DriverStationSim.setAllianceStationId(AllianceStationID.Blue1);
          DriverStationSim.notifyNewData();
        });
  }

  /** Translation error of the estimate (m) at every robot loop, with a small lag allowance. */
  public static TimeSeries error(RunContext run) {
    return DriveMetrics.poseError(run, ESTIMATE, 0.02);
  }

  /** Heading error of the estimate (deg, wrapped to ±180) at every robot loop, no lag allowance. */
  public static TimeSeries headingError(RunContext run) {
    TimeSeries r = run.logged(ESTIMATE + "/rotation");
    if (r == null) throw new IllegalStateException("the robot didn't log a Pose2d at " + ESTIMATE);
    double[] v = new double[r.t().length];
    for (int i = 0; i < v.length; i++) {
      double d = Math.toDegrees(r.v()[i]) - run.truthAt("Drive/HeadingDegrees", r.t()[i]);
      v[i] = Math.IEEEremainder(d, 360.0);
    }
    return new TimeSeries("heading error (deg)", r.t(), v);
  }

  /**
   * How far the estimate trails the robot along its direction of travel (m, positive = behind), at
   * each loop where the true speed is at least {@code minSpeedMps}. No lag allowance: a late
   * estimate is what this measures.
   */
  public static TimeSeries trailing(RunContext run, double fromS, double toS, double minSpeedMps) {
    TimeSeries x = run.logged(ESTIMATE + "/x");
    TimeSeries y = run.logged(ESTIMATE + "/y");
    if (x == null || y == null) throw new IllegalStateException("the robot didn't log a Pose2d at " + ESTIMATE);
    List<double[]> pts = new ArrayList<>();
    for (int i = 0; i < Math.min(x.t().length, y.t().length); i++) {
      double s = x.t()[i];
      if (s < fromS || s > toS) continue;
      double vx = run.truthAt("Drive/VxMps", s), vy = run.truthAt("Drive/VyMps", s);
      double speed = Math.hypot(vx, vy);
      if (!(speed >= minSpeedMps)) continue;
      double ex = x.v()[i] - run.truthAt("Drive/XMeters", s);
      double ey = y.v()[i] - run.truthAt("Drive/YMeters", s);
      pts.add(new double[] {s, -(ex * vx + ey * vy) / speed});
    }
    double[] t = new double[pts.size()], v = new double[pts.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = pts.get(i)[0];
      v[i] = pts.get(i)[1];
    }
    return new TimeSeries("estimate trailing the robot (m)", t, v);
  }

  /** {worst value, its time} of the {@code widthS} rolling mean of {@code s} between two times. */
  public static double[] worstRollingMean(TimeSeries s, double widthS, double fromS, double toS) {
    double worst = 0, at = fromS;
    double[] t = s.t(), v = s.v();
    for (int i = 0; i < t.length; i++) {
      if (t[i] < fromS + widthS || t[i] > toS) continue;
      double sum = 0;
      int n = 0;
      for (int j = i; j >= 0 && t[j] >= t[i] - widthS; j--) {
        if (!Double.isNaN(v[j])) {
          sum += v[j];
          n++;
        }
      }
      if (n > 0 && sum / n > worst) {
        worst = sum / n;
        at = t[i];
      }
    }
    return new double[] {worst, at};
  }

  /**
   * How far apart two robot-to-camera transforms put the camera and the points 1 m in front of,
   * left of and above it (m): one number for "same mount" (position and angles together).
   */
  public static double mountDifferenceM(Transform3d a, Transform3d b) {
    double worst = 0;
    Translation3d[] pts = {
      new Translation3d(), new Translation3d(1, 0, 0), new Translation3d(0, 1, 0), new Translation3d(0, 0, 1)
    };
    for (Translation3d p : pts) {
      Translation3d pa = p.rotateBy(a.getRotation()).plus(a.getTranslation());
      Translation3d pb = p.rotateBy(b.getRotation()).plus(b.getTranslation());
      worst = Math.max(worst, pa.getDistance(pb));
    }
    return worst;
  }

  /** A {@code public static} field of a robot class (the grader reads fixed names), or null. */
  public static Object robotField(String className, String field) {
    try {
      return Class.forName(className).getField(field).get(null);
    } catch (ReflectiveOperationException | LinkageError e) {
      return null;
    }
  }
}
