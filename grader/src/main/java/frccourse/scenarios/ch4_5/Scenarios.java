package frccourse.scenarios.ch4_5;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.ScenarioSpec;
import frccourse.grader.api.Variation;
import frccourse.grader.api.Xbox;
import frccourse.world.Fault;
import frccourse.world.World;
import frccourse.world.WorldEvent;
import java.util.List;

/**
 * Chapter 4.5 (Auto-align): drive-to-pose and a readiness-gated shot. Real time, vision on, the
 * robot starts with one ball, the pickup zone follows the true pose ({@code inPickupZone(null)}:
 * the robot drives). Driver POV right (held) = align and shoot; the operator's X homes the elevator at
 * enable (as a real robot would before a match; {@link frccourse.scenarios.ch3_2.Scenarios#startSafe}: arm down, home, stow).
 *
 * <p>Every number is measured against the world's truth of the same run: the true pose at the
 * moment the ball leaves (or when POV right is released, if it never leaves), the time from the "press"
 * mark to the shot event, and the cameras' true state around each shot.
 *
 * <ul>
 *   <li>{@code align}: 3.0–3.5 m from the scoring pose, in front of the goal, turned any way. POV
 *       right is held until the ball leaves (or 8 s). Checks 4.5.2-reach (the final alignment error: the
 *       true distance from the scoring pose when the ball leaves, or when POV right is released
 *       without a shot; a heading more than 3° off fails it) and 4.5.4-time (seconds from POV right to the shot;
 *       a shot more than 0.10 m / 4° off the pose, or one that doesn't score high, fails it).
 *   <li>{@code gates}: 4.6–5.2 m out. The cameras work while the robot drives (a shot fired on the
 *       way is an early shot); both die when the robot is truly within 1.6 m of the scoring pose and
 *       come back 2.0 s later (a shot with both cameras dead for longer than the 0.5 s freshness
 *       window is a blind shot). Check 4.5.3-gates counts the shots fired with a gate really
 *       closed; no shot at all, or no gate in the log, fails too.
 * </ul>
 *
 * Hidden variations: the start distance, bearing and heading.
 */
public final class Scenarios implements ChapterScenarios {
  /** = the given {@code AutoAlignConstants.SCORING_POSE}. */
  static final Pose2d SCORING = new Pose2d(2.0, 3.0, Rotation2d.k180deg);

  /** = the given {@code AutoAlignConstants.FRESH_VISION_S}. */
  static final double FRESH_VISION_S = 0.5;

  /** A shot is blind when both cameras were dead this long before it (freshness + latency). */
  static final double BLIND_S = FRESH_VISION_S + 0.15;

  /** A shot is off the pose (a pose gate that wasn't really open) beyond these. */
  static final double OFF_POSE_M = 0.10;

  static final double OFF_POSE_DEG = 4.0;

  /** The gates scenario kills both cameras when the robot is truly this close (m). */
  static final double CAMERAS_DIE_WITHIN_M = 1.6;

  static final double CAMERAS_DEAD_S = 2.0;

  static final String[] GATE_KEYS = {
    "AutoAlign/Gates/PoseInTolerance",
    "AutoAlign/Gates/AtSpeed",
    "AutoAlign/Gates/FreshVision",
    "AutoAlign/Ready"
  };

  @Override
  public void define(Chapter c) {
    c.scenario("align", (s, v) -> align(s, v));
    c.metric("4.5.2-reach", Scenarios::reach);
    c.metric("4.5.4-time", Scenarios::time);
    c.scenario("gates", (s, v) -> gates(s, v));
    c.metric("4.5.3-gates", Scenarios::gates);
  }

  /** A start pose {@code r} m from the scoring pose, at {@code bearingDeg} from the goal's axis. */
  static Pose2d startPose(double r, double bearingDeg, double headingDeg) {
    double b = Math.toRadians(bearingDeg);
    return new Pose2d(
        SCORING.getX() + r * Math.cos(b),
        SCORING.getY() + r * Math.sin(b),
        Rotation2d.fromDegrees(headingDeg));
  }

  static ScenarioSpec world(ScenarioSpec s, Pose2d start) {
    return s.realtime()
        .timeoutS(60)
        .world(
            w ->
                w.gamePieces(true)
                    .preloadPiece(true)
                    .inPickupZone(null)
                    .vision(true)
                    .startPose(start));
  }

  static void align(ScenarioSpec s, Variation v) {
    double r = v.uniform(3.2, 3.0, 3.5, "start %.1f m out");
    double bearing = v.uniform(-30, -45, 45, "at %.0f° off the goal's axis");
    double heading = v.uniform(90, -180, 180, "heading %.0f°");
    world(s, startPose(r, bearing, heading))
        .script(
            ds -> {
              frccourse.scenarios.ch3_2.Scenarios.startSafe(ds);
              ds.mark("press").pov(Xbox.DRIVER, Xbox.POV_RIGHT);
              ds.waitUntil("the shot", w -> w.pieces().shots() > 0, 8.0)
                  .waitS(0.3)
                  .mark("release")
                  .pov(Xbox.DRIVER, Xbox.POV_CENTER)
                  .waitS(0.5)
                  .mark("end");
            });
  }

  static void gates(ScenarioSpec s, Variation v) {
    double r = v.uniform(4.9, 4.6, 5.2, "start %.1f m out");
    double bearing = v.uniform(10, -20, 20, "at %.0f° off the goal's axis");
    double heading = v.uniform(-90, -180, 180, "heading %.0f°");
    world(s, startPose(r, bearing, heading))
        .script(
            ds -> {
              frccourse.scenarios.ch3_2.Scenarios.startSafe(ds);
              ds.mark("press").pov(Xbox.DRIVER, Xbox.POV_RIGHT);
              ds.waitUntil("near the pose", Scenarios::nearThePose, 6.0)
                  .fault(new Fault.CameraDead("front"))
                  .fault(new Fault.CameraDead("back"))
                  .mark("cameras dead")
                  .waitS(CAMERAS_DEAD_S)
                  .clearFault(new Fault.CameraDead("front"))
                  .clearFault(new Fault.CameraDead("back"))
                  .mark("cameras back");
              ds.waitUntil("the shot", w -> w.pieces().shots() > 0, 6.0)
                  .waitS(0.3)
                  .mark("release")
                  .pov(Xbox.DRIVER, Xbox.POV_CENTER)
                  .waitS(0.5)
                  .mark("end");
            });
  }

  static boolean nearThePose(World w) {
    return w.drive().pose().getTranslation().getDistance(SCORING.getTranslation())
        < CAMERAS_DIE_WITHIN_M;
  }

  /** The true {distance (m), |heading error| (deg)} from the scoring pose at {@code t}. */
  static double[] trueErrors(RunContext run, double t) {
    double dx = run.truthAt("Drive/XMeters", t) - SCORING.getX();
    double dy = run.truthAt("Drive/YMeters", t) - SCORING.getY();
    double dh =
        Math.IEEEremainder(
            run.truthAt("Drive/HeadingDegrees", t) - SCORING.getRotation().getDegrees(), 360);
    return new double[] {Math.hypot(dx, dy), Math.abs(dh)};
  }

  static TimeSeries distanceToScoring(RunContext run) {
    TimeSeries x = run.truth("Drive/XMeters"), y = run.truth("Drive/YMeters");
    double[] v = new double[x.t().length];
    for (int i = 0; i < v.length; i++) {
      v[i] = Math.hypot(x.v()[i] - SCORING.getX(), y.v()[i] - SCORING.getY());
    }
    return new TimeSeries("true distance from the scoring pose (m)", x.t(), v);
  }

  static Graph graph(RunContext run, String title) {
    Graph g = new Graph(title, "m").add(distanceToScoring(run), Graph.Style.TRUTH);
    TimeSeries ready = run.logged("AutoAlign/Ready");
    if (ready != null) g.add(ready.map("AutoAlign/Ready (1 = all gates open)", r -> r), Graph.Style.MEASURED);
    return g;
  }

  static Measurement reach(RunContext run) {
    List<WorldEvent> shots = run.events("shot");
    Graph g = graph(run, "Auto-align: true distance from the scoring pose").limitLine(true);
    boolean shot = !shots.isEmpty();
    // The final alignment: when the ball leaves, or just before POV right is released without a shot
    double t = shot ? run.toS(shots.get(0).timeUs()) : run.markS("release") - 0.05;
    double[] e = trueErrors(run, t);
    String at = shot ? "when the ball left" : "when POV right was released (no shot)";
    Measurement m =
        Measurement.of(e[0])
            .window(t - 1.0, t + 0.2)
            .graph(g)
            .note(String.format("%s: %.3f m and %.1f° from the scoring pose", at, e[0], e[1]));
    if (shot && e[0] > OFF_POSE_M) return m.pattern("early-shot");
    if (!shot) return m.pattern("never-shot");
    if (e[1] > 3.0) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(t - 1.0, t + 0.2)
          .graph(g)
          .pattern("heading")
          .note(String.format("%s: heading %.1f° off (%.3f m)", at, e[1], e[0]));
    }
    return m;
  }

  static Measurement time(RunContext run) {
    List<WorldEvent> shots = run.events("shot");
    double press = run.markS("press");
    Graph g = graph(run, "Auto-align: from POV right to the shot");
    if (shots.isEmpty()) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(press, run.markS("release"))
          .graph(g)
          .pattern("never-shot")
          .note("no shot within 8 s");
    }
    WorldEvent shot = shots.get(0);
    double t = run.toS(shot.timeUs());
    double[] e = trueErrors(run, t);
    if (e[0] > OFF_POSE_M || e[1] > OFF_POSE_DEG) {
      // A shot from somewhere else isn't an aligned score, however fast
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(press, t)
          .graph(g)
          .pattern("early-shot")
          .note(String.format("shot %.2f m / %.1f° off the scoring pose: %s", e[0], e[1], shot.detail()));
    }
    if (!shot.detail().startsWith("high")) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(press, t)
          .graph(g)
          .pattern("missed")
          .note(shot.detail());
    }
    return Measurement.of(t - press).window(press, t).graph(g).note(shot.detail());
  }

  /** True if both cameras were dead (truth) throughout the {@code BLIND_S} before {@code t}. */
  static boolean blind(RunContext run, double t) {
    for (double s = t - BLIND_S; s <= t + 1e-9; s += 0.01) {
      if (run.truthAt("Vision/front/Dead", s) < 0.5 || run.truthAt("Vision/back/Dead", s) < 0.5) {
        return false;
      }
    }
    return true;
  }

  static Measurement gates(RunContext run) {
    List<WorldEvent> shots = run.events("shot");
    Graph g = graph(run, "Gated shot: cameras dead near the pose, then back");
    g.add(run.truth("Vision/front/Dead").map("both cameras dead (truth)", d -> d), Graph.Style.OTHER);
    for (String key : GATE_KEYS) {
      if (run.logged(key) == null) {
        return Measurement.of(Double.POSITIVE_INFINITY)
            .graph(g)
            .pattern("no-gate-log")
            .note(key + " was never logged");
      }
    }
    if (shots.isEmpty()) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(run.markS("press"), run.markS("release"))
          .graph(g)
          .pattern("never-shot")
          .note("no shot, even after the cameras came back");
    }
    int bad = 0;
    boolean anyBlind = false;
    double at = run.toS(shots.get(0).timeUs());
    StringBuilder why = new StringBuilder();
    for (WorldEvent e : shots) {
      double t = run.toS(e.timeUs());
      boolean isBlind = blind(run, t);
      double[] err = trueErrors(run, t);
      boolean offPose = err[0] > OFF_POSE_M || err[1] > OFF_POSE_DEG;
      if (isBlind) why.append(String.format("shot at %.2f s with both cameras dead; ", t));
      if (offPose) {
        why.append(String.format("shot at %.2f s %.2f m / %.1f° off the pose; ", t, err[0], err[1]));
      }
      if (isBlind || offPose) {
        if (bad == 0) at = t;
        bad++;
        anyBlind |= isBlind;
      }
    }
    Measurement m = Measurement.of(bad).window(at - 1.0, at + 0.2).graph(g);
    if (why.length() > 0) m.note(why.toString());
    else m.note(String.format("shot at %.2f s, cameras back at %.2f s", at, run.markS("cameras back")));
    if (anyBlind) return m.pattern("blind-shot");
    return bad > 0 ? m.pattern("early-shot") : m;
  }
}
