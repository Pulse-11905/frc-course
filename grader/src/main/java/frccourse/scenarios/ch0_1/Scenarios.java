package frccourse.scenarios.ch0_1;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.Xbox;

/**
 * Chapter 0.1 (First PR): the student's indexer spins while the right bumper is held, and stops
 * when it's released. Real time (the student drives a real TalonFX handle on Phoenix sim).
 *
 * <p>Hidden variations: when the button is pressed, how long it's held, and a second press.
 */
public final class Scenarios implements ChapterScenarios {
  static final String SPEED = "Indexer/VelocityRps";

  @Override
  public void define(Chapter c) {
    c.scenario(
        "indexer",
        (s, v) -> {
          double before = v.uniform(1.0, 0.6, 1.6, "pressed after %.1f s");
          double hold = v.uniform(2.0, 0.8, 2.5, "held %.1f s");
          boolean twice = v.chance(0.5, "pressed a second time");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .script(
                  ds -> {
                    ds.enable().waitS(before);
                    ds.mark("press").hold(Xbox.RIGHT_BUMPER).waitS(hold);
                    ds.mark("release").release(Xbox.RIGHT_BUMPER).waitS(1.5);
                    if (twice) {
                      ds.mark("press2").hold(Xbox.RIGHT_BUMPER).waitS(1.0);
                      ds.mark("release2").release(Xbox.RIGHT_BUMPER).waitS(1.5);
                    }
                    ds.mark("end");
                  });
        });

    // 0.1.2-spins: the roller's mean speed while the button is held (after it spun up)
    c.metric(
        "0.1.2-spins",
        run -> {
          double worst = Double.POSITIVE_INFINITY;
          double[] win = null;
          for (String[] p : holds(run)) {
            double a = run.markS(p[0]) + 0.3, b = run.markS(p[1]);
            double mean = run.truth(SPEED, a, b, 0.001).mean();
            if (mean < worst) {
              worst = mean;
              win = new double[] {a, b};
            }
          }
          Measurement m = Measurement.of(worst).window(win[0], win[1]).graph(graph(run));
          return worst < -1.0 ? m.pattern("wrong-direction") : m;
        });

    // 0.1.2-stops: the fastest the roller turns when the button is NOT held (before the first
    // press, and from 0.8 s after each release)
    c.metric(
        "0.1.2-stops",
        run -> {
          double worst = run.truth(SPEED, 0.3, run.markS("press"), 0.001).maxAbs();
          double[] win = {0.3, run.markS("press")};
          String[][] rel = {{"release", run.hasMark("press2") ? "press2" : "end"}, {"release2", "end"}};
          for (String[] r : rel) {
            if (!run.hasMark(r[0])) continue;
            double a = run.markS(r[0]) + 0.8, b = run.markS(r[1]);
            double m = run.truth(SPEED, a, b, 0.001).maxAbs();
            if (m > worst) {
              worst = m;
              win = new double[] {run.markS(r[0]), b};
            }
          }
          Measurement m = Measurement.of(worst).window(win[0], win[1]).graph(graph(run).limitLine(true));
          return worst > 3.0 ? m.pattern("never-stops") : m;
        });
  }

  static String[][] holds(RunContext run) {
    return run.hasMark("press2")
        ? new String[][] {{"press", "release"}, {"press2", "release2"}}
        : new String[][] {{"press", "release"}};
  }

  static Graph graph(RunContext run) {
    RunContext.TimeSeries speed = run.truth(SPEED, 0, run.endS(), 0.01);
    double[] held = new double[speed.t().length];
    for (int i = 0; i < held.length; i++) {
      double t = speed.t()[i];
      boolean h = false;
      for (String[] p : holds(run)) h |= t >= run.markS(p[0]) && t < run.markS(p[1]);
      held[i] = h ? 10 : 0;
    }
    return new Graph("Indexer roller speed", "roller speed (rot/s)")
        .add("World/Indexer/VelocityRps (truth)", Graph.Style.TRUTH, speed.t(), speed.v())
        .add("right bumper held (10 = held)", Graph.Style.SETPOINT, speed.t(), held);
  }
}
