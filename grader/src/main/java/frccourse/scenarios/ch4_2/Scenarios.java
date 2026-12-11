package frccourse.scenarios.ch4_2;

import edu.wpi.first.math.Matrix;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.scenarios.ch4_1.PoseChecks;
import frccourse.world.Fault;
import frccourse.world.vision.VisionWorld;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Chapter 4.2 (Trusting vision): standard deviations by rule, rejection rules with logged reasons,
 * no jumps from bad frames. Real time, vision on, with the world's bad-frame injection ({@code
 * Fault.VisionBadFrames}) and a dead camera.
 *
 * <ul>
 *   <li>{@code badframes}: the robot stands at (2.5, 1.6) facing +x; the true robot is moved ~0.3
 *       m (vision must pull the estimate back: a robot that rejects everything fails here), then
 *       strafes back and forth across the goal while the world injects each kind of bad frame in
 *       turn for 3 s (far single tag, off-field, ambiguous, stale), then kills one camera. Checks
 *       4.2.2-stddevs (contract: the grader calls {@code VisionTrust.stdDevs} on a grid of tag
 *       counts and distances), 4.2.3-reasons (every injected bad frame must appear in {@code
 *       Vision/Decisions} as rejected), 4.2.4-no-jumps (worst estimate error while the bad frames
 *       come in).
 * </ul>
 *
 * Hidden variations: the order of the kinds, the fraction of bad frames, which camera gets them,
 * where the robot strafes, which camera dies.
 */
public final class Scenarios implements ChapterScenarios {
  static final String TRUST = "frc.robot.subsystems.vision.VisionTrust";
  static final double UNTRUSTED_HEADING = 1e3;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "badframes",
        (s, v) -> {
          List<Fault.BadFrame> kinds =
              new ArrayList<>(
                  List.of(
                      Fault.BadFrame.FAR_SINGLE_TAG,
                      Fault.BadFrame.OFF_FIELD,
                      Fault.BadFrame.AMBIGUOUS,
                      Fault.BadFrame.STALE));
          if (v.hidden()) {
            java.util.Collections.shuffle(kinds, v.random());
            v.note("bad frames in the order " + kinds);
          }
          double fraction = v.uniform(50, 30, 70, "%.0f%% of frames bad") / 100.0;
          String camera = v.pick("bad frames from %s", "both cameras", "both cameras", "front", "back");
          String dead = v.pick("then the %s camera dies", "back", "front", "back");
          double y0 = v.uniform(1.6, 1.5, 1.9, "strafing from y %.1f m");
          double dx = v.uniform(0.3, -0.3, 0.3, "moved %.2f m in x");
          String cam = camera.equals("both cameras") ? null : camera;
          s.realtime()
              .timeoutS(80)
              .world(w -> w.gamePieces(false).vision(true).startPose(new Pose2d(2.5, y0, Rotation2d.kZero)))
              .script(
                  ds -> {
                    PoseChecks.blue(ds)
                        .enable()
                        .waitS(0.5)
                        .world(
                            "the robot is moved; odometry doesn't know",
                            w -> w.drive().resetPose(new Pose2d(2.5 + dx, y0 + 0.2, Rotation2d.kZero)))
                        .waitS(2.5)
                        .mark("faults");
                    double dir = -0.4; // toward +y first
                    for (Fault.BadFrame kind : kinds) {
                      Fault f = new Fault.VisionBadFrames(kind, cam, fraction);
                      ds.fault(f);
                      strafe(ds, dir, 1.5);
                      dir = -dir;
                      strafe(ds, dir, 1.5);
                      dir = -dir;
                      ds.clearFault(f);
                    }
                    ds.fault(new Fault.CameraDead(dead)).mark("dead");
                    strafe(ds, dir, 1.5);
                    strafe(ds, -dir, 1.5);
                    ds.waitS(0.5).mark("end");
                  });
        });
    c.metric("4.2.2-stddevs", Scenarios::stdDevRule);
    c.metric("4.2.3-reasons", Scenarios::reasons);
    c.metric("4.2.4-no-jumps", Scenarios::noJumps);
  }

  static DsScript strafe(DsScript ds, double stick, double seconds) {
    // stick values are the template drive's (PoseChecks.stick)
    return ds.axis(Xbox.DRIVER, Xbox.LEFT_X, PoseChecks.stick(stick))
        .waitS(seconds)
        .axis(Xbox.DRIVER, Xbox.LEFT_X, 0)
        .waitS(0.1);
  }

  /**
   * Calls the student's {@code VisionTrust.stdDevs(tagCount, distance)} on a grid and counts the
   * places where it breaks the rule: x/y must be positive and finite and grow with distance; two
   * tags must be trusted more than one at the same distance; a single tag's heading must not be
   * trusted (≥ 1000 rad).
   */
  static Measurement stdDevRule(RunContext run) {
    Method m;
    try {
      m = Class.forName(TRUST).getMethod("stdDevs", int.class, double.class);
    } catch (ReflectiveOperationException | LinkageError e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("no public static VisionTrust.stdDevs(int, double)");
    }
    double[] distances = {1, 2, 3, 4, 5, 6};
    int[] counts = {1, 2, 3, 4};
    double[][] xy = new double[counts.length][distances.length];
    double[][] heading = new double[counts.length][distances.length];
    try {
      for (int i = 0; i < counts.length; i++) {
        for (int j = 0; j < distances.length; j++) {
          Matrix<?, ?> sd = (Matrix<?, ?>) m.invoke(null, counts[i], distances[j]);
          xy[i][j] = Math.max(sd.get(0, 0), sd.get(1, 0));
          heading[i][j] = sd.get(2, 0);
        }
      }
    } catch (ReflectiveOperationException | RuntimeException e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("VisionTrust.stdDevs failed: " + e);
    }
    int violations = 0;
    boolean flat = false, sameCount = false, headingTrusted = false;
    for (int i = 0; i < counts.length; i++) {
      for (int j = 0; j < distances.length; j++) {
        if (!(xy[i][j] > 0) || Double.isInfinite(xy[i][j])) violations++;
        if (j > 0 && !(xy[i][j] > xy[i][j - 1])) {
          violations++;
          flat = true;
        }
        if (i == 1 && !(xy[1][j] < xy[0][j])) {
          violations++;
          sameCount = true;
        }
        if (i == 0 && !(heading[0][j] >= UNTRUSTED_HEADING)) {
          violations++;
          headingTrusted = true;
        }
      }
    }
    Graph g = new Graph("VisionTrust.stdDevs: x/y (m) against distance, by tag count", "std dev (m)");
    for (int i = 0; i < counts.length; i++) {
      g.add(counts[i] + (counts[i] == 1 ? " tag" : " tags"), Graph.Style.MEASURED, distances, xy[i]);
    }
    Measurement r = Measurement.of(violations).graph(g);
    if (headingTrusted) return r.pattern("single-heading");
    if (flat) return r.pattern("no-distance");
    if (sameCount) return r.pattern("no-count");
    return r;
  }

  /** Injected bad frames the robot didn't reject (with a reason) in its decision log. */
  static Measurement reasons(RunContext run) {
    VisionWorld vw = run.world().vision();
    if (vw == null) return Measurement.of(Double.POSITIVE_INFINITY).note("no vision world");
    List<Decisions.Decision> decisions;
    try {
      decisions = Decisions.read();
    } catch (Exception e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("couldn't read the decisions: " + e);
    }
    double from = run.markS("faults"), to = run.markS("end") - 0.2;
    int bad = 0, missed = 0, unlogged = 0;
    List<double[]> missedAt = new ArrayList<>();
    for (VisionWorld.Frame f : vw.frames()) {
      if (f.badFrame() == null) continue;
      double pub = run.toS(f.publishUs());
      if (pub < from || pub > to) continue;
      bad++;
      double ts = f.captureUs() / 1e6;
      Decisions.Decision d = find(decisions, f.camera(), ts);
      if (d == null) {
        unlogged++;
        missed++;
        missedAt.add(new double[] {pub, f.badFrame().ordinal() + 1});
      } else if (d.accepted()) {
        missed++;
        missedAt.add(new double[] {pub, f.badFrame().ordinal() + 1});
      }
    }
    Graph g = new Graph("Injected bad frames the robot did not reject (1 far, 2 off-field, 3 ambiguous, 4 stale)", "kind");
    g.add(run.truth("Vision/front/BadFrame"), Graph.Style.TRUTH).add(run.truth("Vision/back/BadFrame"), Graph.Style.OTHER);
    double[] t = new double[missedAt.size()], k = new double[missedAt.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = missedAt.get(i)[0];
      k[i] = missedAt.get(i)[1];
    }
    g.add("accepted bad frame", Graph.Style.MEASURED, t, k);
    if (bad == 0) return Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("no bad frame was injected");
    Measurement r =
        Measurement.of(missed)
            .window(from, to + 0.2)
            .graph(g)
            .note(bad + " bad frames injected, " + missed + " not rejected (" + unlogged + " never logged)");
    if (decisions.isEmpty()) return r.pattern("no-log");
    return r;
  }

  /**
   * The decision for a frame: same camera, timestamp within 10 ms (PhotonLib's time sync moves the
   * robot-side timestamp by a few ms; one camera's frames are 33 ms apart).
   */
  static Decisions.Decision find(List<Decisions.Decision> ds, String camera, double ts) {
    Decisions.Decision best = null;
    double bestDt = 0.010;
    for (Decisions.Decision d : ds) {
      if (!camera.equals(d.camera())) continue;
      double dt = Math.abs(d.timestampS() - ts);
      if (dt <= bestDt) {
        best = d;
        bestDt = dt;
      }
    }
    return best;
  }

  /** Worst estimate error while the bad frames come in (after vision first pulled it back). */
  static Measurement noJumps(RunContext run) {
    double from = run.markS("faults"), to = run.markS("end");
    TimeSeries err = PoseChecks.error(run);
    Graph g =
        new Graph("Estimate vs truth while bad frames come in", "m")
            .add(err, Graph.Style.MEASURED)
            .add(run.truth("Vision/front/BadFrame").map("front bad frame kind / 10", x -> x / 10), Graph.Style.OTHER)
            .limitLine(true);
    double settled = err.at(from);
    if (!(settled <= 0.15)) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(from - 3.0, from)
          .graph(g)
          .pattern("no-measurements")
          .note(String.format("the estimate was still %.2f m off after 2.5 s in view of the tags", settled));
    }
    TimeSeries w = err.window(from, to);
    double worst = w.max();
    double at = 0;
    for (int i = 0; i < w.t().length; i++) if (w.v()[i] == worst) at = w.t()[i];
    return Measurement.of(worst).window(at - 0.5, at + 0.5).graph(g);
  }
}
