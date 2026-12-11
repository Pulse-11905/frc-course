package frccourse.scenarios.ch2_5;

import static frccourse.scenarios.ch2_1.Phase2.*;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.WorldEvent;
import java.util.List;

/**
 * Chapter 2.5 (Shooter), <b>real time</b>: the flywheel's speed is held by the Talon's own velocity
 * loop, so it runs on Phoenix's simulation. Collisions and the noisy sensor on (taught before).
 * Every run starts safe ({@code Phase2.startSafe}).
 *
 * <ul>
 *   <li>{@code recovery}: the flywheel spun up to the high shot's 4200 rpm (the operator's B, held:
 *       the given binding, which runs the student's {@code Shooter.spinUp}), then three times a ball's worth of energy taken out of it (the world
 *       action a shot does, 12 %). Check 2.5.2-recovery (time back within 1 %).
 *   <li>{@code burst}: the superstructure at SHOOT_LOW, a magazine of three balls (each loaded the
 *       moment the previous one leaves), the operator's Start (the student's {@code Burst}). Checks
 *       2.5.3-gate (worst speed deficit at a shot) and 2.5.4-burst (balls scored). The ball's
 *       flight has no random spread here ({@code shotNoise(0)}): whether a ball scores depends only
 *       on the speed it left at, so a ball fed 6 % below speed always falls short and one fed at
 *       speed always scores (with the world's default 1 % spread, the pain's slow balls scored
 *       now and then, and the burst check couldn't tell it from the fix).
 * </ul>
 */
public final class Scenarios implements ChapterScenarios {
  static final double HIGH_RPS = HIGH_RPM / 60.0;
  static final double LOW_RPS = LOW_RPM / 60.0;
  static final double SHOT_LOSS = 0.12;
  static final double NOISE_STD_M = 0.01;
  static final double FLICKER = 0.05;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "recovery",
        (s, v) -> {
          double gap = v.uniform(1.0, 0.8, 1.3, "%.1f s between shots");
          s.realtime()
              .world(w -> w.collisions(true).noisySensor(NOISE_STD_M, FLICKER).piecesAvailable(0))
              .script(
                  ds -> {
                    // Spin up: until the flywheel is within 1 % of the high shot's speed, then
                    // 0.5 s more (the later dips come 0.8-1.3 s after the one before, so the
                    // first now sees a flywheel as settled as theirs do); at most the 2.5 s this
                    // used to wait, so a flywheel that never gets there is graded as before
                    startSafe(ds).hold(Xbox.OPERATOR, Xbox.B)
                        .waitUntil("flywheel at speed", w -> Math.abs(Math.abs(w.shooter().velocityRps()) - HIGH_RPS) < 0.01 * HIGH_RPS, 2.0)
                        .waitS(0.5);
                    for (int i = 1; i <= 3; i++) {
                      ds.mark("dip:" + i)
                          .world("a ball takes 12 % of the flywheel's energy", w -> w.shooter().physics().loseEnergyFromAnyThread(SHOT_LOSS))
                          .waitS(gap);
                    }
                    ds.release(Xbox.OPERATOR, Xbox.B).waitS(0.3).mark("end");
                  });
        });

    c.scenario(
        "burst",
        (s, v) -> {
          double settle = v.uniform(3.0, 2.6, 3.4, "burst %.1f s after the low-shot request");
          s.realtime()
              .world(
                  w ->
                      w.collisions(true)
                          .noisySensor(NOISE_STD_M, FLICKER)
                          .piecesAvailable(0)
                          .shotNoise(0))
              .script(
                  ds -> {
                    startSafe(ds).press(Xbox.LEFT_BUMPER).waitS(settle);
                    ds.world("magazine: ball 1", w -> w.pieces().preload()).waitS(0.3).mark("burst");
                    op(ds, Xbox.START);
                    for (int i = 1; i <= 2; i++) {
                      int n = i;
                      ds.waitUntil("shot " + n, w -> w.pieces().shots() >= n, 4.0)
                          .waitS(0.01)
                          .world("magazine: ball " + (n + 1), w -> w.pieces().preload());
                    }
                    // (the checks read the shots themselves; the rest is the graph's tail)
                    ds.waitUntil("shot 3", w -> w.pieces().shots() >= 3, 4.0).waitS(0.5).mark("end");
                  });
        });

    c.metric("2.5.2-recovery", Scenarios::recovery);
    c.metric("2.5.3-gate", Scenarios::gate);
    c.metric("2.5.4-burst", Scenarios::burst);
  }

  static Graph rpmGraph(RunContext run, String title, double from, double to, double goalRpm) {
    double[] t = {from, to}, g = {goalRpm, goalRpm};
    return new Graph(title, "flywheel (rpm)")
        .add(run.truth(SHOOTER, from, to, 0.002).map("World/Shooter rpm", x -> x * 60), Graph.Style.TRUTH)
        .add(new TimeSeries("goal", t, g), Graph.Style.SETPOINT)
        .add(shotMarks(run, from, to, goalRpm), Graph.Style.OTHER);
  }

  static TimeSeries shotMarks(RunContext run, double from, double to, double y) {
    List<WorldEvent> shots = shots(run, from);
    double[] t = new double[shots.size()], v = new double[shots.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = run.toS(shots.get(i).timeUs());
      v[i] = shots.get(i).value() == 1 ? y : y * 0.9;
    }
    return new TimeSeries("shots (low dot = missed)", t, v);
  }

  static Measurement recovery(RunContext run) {
    double end = run.markS("end");
    double worst = 0, wFrom = 0, wTo = 0;
    String why = null;
    for (var e : run.marks().entrySet()) {
      if (!e.getKey().startsWith("dip:")) continue;
      double t0 = e.getValue();
      double before = run.truthAt(SHOOTER, t0 - 0.05);
      double low = run.truth(SHOOTER, t0, t0 + 0.1, 0.001).min();
      double rec;
      if (Math.abs(before - HIGH_RPS) > 0.03 * HIGH_RPS) {
        rec = Double.POSITIVE_INFINITY;
        why = String.format("the flywheel was at %.0f rpm before the shot, not 4200", before * 60);
      } else if (low > 0.97 * HIGH_RPS) {
        rec = Double.POSITIVE_INFINITY;
        why = "the shot's dip didn't show";
      } else {
        double back = firstTime(t0 + 0.005, t0 + 0.9, x -> Math.abs(run.truthAt(SHOOTER, x) - HIGH_RPS) < 0.01 * HIGH_RPS);
        rec = Double.isNaN(back) ? Double.POSITIVE_INFINITY : back - t0;
        if (Double.isNaN(back)) why = "the flywheel didn't come back within 1 % of 4200 rpm";
      }
      if (rec >= worst) {
        worst = rec;
        wFrom = t0 - 0.05;
        wTo = t0 + 0.5;
      }
    }
    Measurement m = Measurement.of(worst).window(wFrom, wTo).graph(rpmGraph(run, "Recovery after each shot's dip", run.markS("ready"), end, HIGH_RPM));
    if (why != null) m.note(why);
    if (Double.isInfinite(worst)) return m.pattern(why != null && why.contains("before") ? "not-at-speed" : "never-recovers");
    return worst > 0.1 ? m.pattern("slow-recovery") : m;
  }

  static Measurement gate(RunContext run) {
    double from = run.markS("burst"), end = run.markS("end");
    List<WorldEvent> shots = shots(run, from);
    Graph g = rpmGraph(run, "Burst: flywheel speed at each shot", from - 0.5, end, LOW_RPM);
    if (shots.isEmpty()) {
      return Measurement.of(Double.POSITIVE_INFINITY).window(from, end).graph(g).note("no shot in the burst").pattern("no-shot");
    }
    double worst = 0, at = from;
    for (WorldEvent e : shots) {
      double t = run.toS(e.timeUs());
      // The speed the ball left at: the highest truth sample in the 25 ms before the shot event.
      // In real time the event's timestamp and the truth samples can be a few ms apart, so the
      // sample just before the event may already show this ball's own dip (seen in 2 of 50
      // reference runs of the variance gate). A ball fed while the flywheel is still recovering
      // is below speed over the whole window.
      double deficit = 100 * (LOW_RPS - run.truth(SHOOTER, t - 0.025, t - 0.002, 0.001).max()) / LOW_RPS;
      if (deficit > worst) {
        worst = deficit;
        at = t;
      }
    }
    Measurement m = Measurement.of(worst).window(at - 0.15, at + 0.05).graph(g);
    return worst > 1.5 ? m.pattern("fed-below-speed") : m;
  }

  static Measurement burst(RunContext run) {
    double from = run.markS("burst"), end = run.markS("end");
    List<WorldEvent> shots = shots(run, from);
    long scored = shots.stream().filter(e -> e.value() == 1).count();
    Measurement m = Measurement.of(scored).window(from, end).graph(rpmGraph(run, "Burst: shot by shot", from - 0.5, end, LOW_RPM));
    if (shots.isEmpty()) return m.pattern("no-shot").note("no shot in the burst");
    StringBuilder d = new StringBuilder();
    for (WorldEvent e : shots) d.append(e.detail()).append("; ");
    m.note(d.toString());
    return scored < shots.size() ? m.pattern("falls-short") : m;
  }
}
