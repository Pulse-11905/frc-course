package frccourse.scenarios.ch2_2;

import static frccourse.scenarios.ch2_1.Phase2.*;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.Fault;
import frccourse.world.WorldEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Chapter 2.2 (Triggers as state): the student's bindings, all <b>stepped</b>. Balls arrive by
 * hand (driver A deploys, operator left bumper runs the roller); the student's automatic action
 * (stow + {@code Feedback.pieceArrived}) must fire once per ball. The ball is then taken out with
 * a {@link Fault.PieceDrop} so the next can come.
 *
 * <ul>
 *   <li>{@code arrivals}: 3 balls, clean sensor. Check 2.2.2-once.
 *   <li>{@code arrivals-noisy}: the same with the noisy CANrange (task 3's world feature: gaussian
 *       noise and false "empty" readings). Check 2.2.3-noisy.
 *   <li>{@code toggle}: driver left-stick clicks and a shot in between, against the flywheel's
 *       expected state after each step. Check 2.2.3-toggle.
 * </ul>
 */
public final class Scenarios implements ChapterScenarios {
  static final double NOISE_STD_M = 0.01;
  static final double FLICKER = 0.05;

  static void arrivals(DsScript ds, double hold, double gap) {
    start(ds);
    for (int i = 1; i <= 3; i++) {
      ds.mark("ball:" + i).press(Xbox.A);
      ds.waitUntil("arm down " + i, w -> w.arm().angleDeg() < 0, 3.0);
      ds.hold(Xbox.OPERATOR, Xbox.LEFT_BUMPER);
      ds.waitUntil("held " + i, w -> w.pieces().state().ordinal() == 2, 2.0);
      ds.waitS(hold).release(Xbox.OPERATOR, Xbox.LEFT_BUMPER).waitS(gap);
      ds.mark("out:" + i).fault(new Fault.PieceDrop()).waitS(0.5);
    }
    ds.mark("end");
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "arrivals",
        (s, v) -> {
          double hold = v.uniform(0.3, 0.1, 0.6, "roller held %.1f s after the ball");
          double gap = v.uniform(1.5, 1.2, 2.2, "ball kept %.1f s");
          s.stepped().world(w -> w.piecesAvailable(3)).script(ds -> arrivals(ds, hold, gap));
        });

    c.scenario(
        "arrivals-noisy",
        (s, v) -> {
          double hold = v.uniform(0.3, 0.1, 0.6, "roller held %.1f s after the ball");
          double gap = v.uniform(1.5, 1.2, 2.2, "ball kept %.1f s");
          s.stepped()
              .world(w -> w.piecesAvailable(3).noisySensor(NOISE_STD_M, FLICKER))
              .script(ds -> arrivals(ds, hold, gap));
        });

    c.scenario(
        "toggle",
        (s, v) -> {
          double gap = v.uniform(1.2, 1.0, 1.6, "%.1f s between presses");
          s.stepped()
              .world(w -> w.preloadPiece(true))
              .script(
                  ds -> {
                    clicks = 0;
                    start(ds);
                    press(ds, gap, "on");
                    press(ds, gap, "off");
                    press(ds, gap, "on");
                    shoot(ds);
                    ds.waitS(3.5).mark("expect:off:after the shot");
                    press(ds, gap, "on");
                    press(ds, gap, "off");
                    ds.mark("end");
                  });
        });

    c.metric("2.2.2-once", Scenarios::once);
    c.metric("2.2.3-noisy", Scenarios::once);
    c.metric("2.2.3-toggle", Scenarios::toggle);
  }

  private static int clicks = 0;

  static void press(DsScript ds, double gap, String expect) {
    // marks must be unique: number each click
    int n = ++clicks;
    ds.press(Xbox.LEFT_STICK).waitS(gap).mark("expect:" + expect + ":after left-stick click " + n);
  }

  // ---------------------------------------------------------------- arrivals

  static Measurement once(RunContext run) {
    double end = run.markS("end");
    List<WorldEvent> held = run.events("held");
    TimeSeries count = run.logged("Feedback/PieceArrivals");
    int arrivals = count == null || count.t().length == 0 ? 0 : (int) Math.round(count.max());
    int missedStows = 0;
    double wFrom = 0, wTo = end;
    for (WorldEvent e : held) {
      double t = run.toS(e.timeUs());
      double stowed = firstTime(t, Math.min(end, t + 1.5), x -> run.truthAt(ARM, x) > 80);
      if (Double.isNaN(stowed)) {
        missedStows++;
        wFrom = t;
        wTo = t + 1.5;
      }
    }
    double value = Math.abs(arrivals - held.size()) + missedStows;
    Graph g =
        new Graph("Balls held (truth) against the arrivals your code counted", "count / ball state")
            .add(cumulative(run, held, end, "balls that arrived (truth)"), Graph.Style.TRUTH)
            .add(run.truth(PIECE, 0, end, 0.01).map("ball state (0 none, 2 held)", x -> x), Graph.Style.OTHER)
            .add(run.truth(ARM, 0, end, 0.01).map("arm / 100°", x -> x / 100), Graph.Style.SETPOINT);
    if (count != null) g.add(count.map("Feedback/PieceArrivals", x -> x), Graph.Style.MEASURED);
    Measurement m = Measurement.of(value).window(wFrom, wTo).graph(g);
    m.note(arrivals + " counted, " + held.size() + " arrived, " + missedStows + " not stowed");
    if (arrivals == 0) return m.pattern("never-fires");
    if (arrivals > held.size()) return m.pattern("fires-again");
    if (arrivals < held.size()) return m.pattern("missed");
    if (missedStows > 0) return m.pattern("no-stow");
    return m;
  }

  static TimeSeries cumulative(RunContext run, List<WorldEvent> events, double end, String label) {
    List<Double> times = new ArrayList<>();
    for (WorldEvent e : events) times.add(run.toS(e.timeUs()));
    int n = (int) Math.ceil(end / 0.01) + 1;
    double[] t = new double[n], v = new double[n];
    for (int i = 0; i < n; i++) {
      t[i] = i * 0.01;
      int k = 0;
      for (double x : times) if (x <= t[i]) k++;
      v[i] = k;
    }
    return new TimeSeries(label, t, v);
  }

  // ---------------------------------------------------------------- toggle

  static Measurement toggle(RunContext run) {
    double end = run.markS("end");
    int wrong = 0;
    double wFrom = 0, wTo = 0;
    StringBuilder why = new StringBuilder();
    double prev = run.markS("ready");
    for (var e : run.marks().entrySet()) {
      if (!e.getKey().startsWith("expect:")) continue;
      String[] parts = e.getKey().split(":", 3);
      boolean expectOn = parts[1].equals("on");
      double t = e.getValue();
      boolean on = run.truthAt(SHOOTER, t) * 60 > 2000 && run.truthAt(SHOOTER_AMPS, t) > 0.5;
      if (on != expectOn) {
        wrong++;
        if (wTo == 0) {
          wFrom = prev;
          wTo = t;
        }
        why.append("expected ").append(parts[1]).append(" ").append(parts[2]).append("; ");
      }
      prev = t;
    }
    Graph g =
        new Graph("Flywheel speed against the left-stick clicks", "flywheel (rpm)")
            .add(run.truth(SHOOTER, 0, end, 0.01).map("World/Shooter rpm", x -> x * 60), Graph.Style.TRUTH);
    Measurement m = Measurement.of(wrong).window(wFrom, wTo).graph(g);
    if (why.length() > 0) m.note(why.toString());
    boolean neverOn = run.truth(SHOOTER, 0, end, 0.01).max() * 60 < 2000;
    if (neverOn) return m.pattern("not-bound");
    return wrong > 0 ? m.pattern("out-of-step") : m;
  }
}
