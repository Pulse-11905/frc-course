package frccourse.scenarios.ch2_1;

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
 * Chapter 2.1 (Composition): the student's intake and shoot commands, all <b>stepped</b>
 * (deterministic: WPILib simulated time, every mechanism on the course's model of the Talon behind
 * {@code MotorIO}). Game pieces on, the robot always in the pickup zone, 1.22 m from the goal; no
 * noisy sensor (2.2), no collisions (2.4). The elevator is homed first (operator X).
 *
 * <ul>
 *   <li>{@code intake}: no ball until the arm is down, then one appears (hidden: after a delay).
 *       Driver left trigger. Check 2.1.2-intake (time until the ball is held, the arm stowed and the
 *       roller stopped).
 *   <li>{@code intake-cancel}: no ball ever comes; the driver stows the arm (Y) while the intake
 *       runs, which cancels it. Check 2.1.2-cancel (roller speed after the cancel).
 *   <li>{@code shoot}: a ball preloaded, high shot selected (the default). Driver right trigger.
 *       Checks 2.1.3-shot (shots scored) and 2.1.3-cleanup (what still runs 1.5 s after the shot).
 *   <li>{@code select}: two preloaded shots, each selected by the operator just before it (public:
 *       low then high; hidden: either order). Check 2.1.4-select (elevator height at each shot vs
 *       the selected one).
 * </ul>
 */
public final class Scenarios implements ChapterScenarios {
  @Override
  public void define(Chapter c) {
    c.scenario(
        "intake",
        (s, v) -> {
          double wait = v.uniform(0.0, 0.0, 0.6, "the ball arrives %.1f s after the arm is down");
          double before = v.uniform(0.3, 0.1, 1.0, "trigger pulled %.1f s after homing");
          s.stepped()
              .world(w -> w.piecesAvailable(0))
              .script(
                  ds -> {
                    start(ds).waitS(before).mark("press");
                    intake(ds);
                    ds.waitUntil("arm down", w -> w.arm().angleDeg() < 0, 3.0)
                        .waitS(wait)
                        .world("a ball arrives", w -> w.pieces().setAvailable(1))
                        .waitS(3.0)
                        .mark("end");
                  });
        });

    c.scenario(
        "intake-cancel",
        (s, v) -> {
          double after = v.uniform(0.5, 0.2, 1.0, "cancelled %.1f s after the arm is down");
          s.stepped()
              .world(w -> w.piecesAvailable(0))
              .script(
                  ds -> {
                    start(ds).mark("press");
                    intake(ds);
                    ds.waitUntil("arm down", w -> w.arm().angleDeg() < 0, 3.0)
                        .waitS(after)
                        .mark("cancel")
                        .press(Xbox.Y)
                        .waitS(1.5)
                        .mark("end");
                  });
        });

    c.scenario(
        "shoot",
        (s, v) -> {
          double before = v.uniform(0.3, 0.1, 1.0, "trigger pulled %.1f s after homing");
          s.stepped()
              .world(w -> w.preloadPiece(true))
              .script(
                  ds -> {
                    start(ds).waitS(before).mark("press");
                    shoot(ds);
                    ds.waitS(4.5).mark("end");
                  });
        });

    c.scenario(
        "select",
        (s, v) -> {
          boolean lowFirst = v.pick("%s shot first", "low", "low", "high").equals("low");
          s.stepped()
              .world(w -> w.preloadPiece(true))
              .script(
                  ds -> {
                    start(ds);
                    select(ds, !lowFirst).waitS(0.3).mark("first:" + (lowFirst ? "low" : "high"));
                    shoot(ds);
                    ds.waitS(3.5).world("another ball", w -> w.pieces().preload());
                    select(ds, lowFirst).waitS(0.3).mark("second:" + (lowFirst ? "high" : "low"));
                    shoot(ds);
                    ds.waitS(3.5).mark("end");
                  });
        });

    c.metric("2.1.2-intake", Scenarios::intakeTime);
    c.metric("2.1.2-cancel", Scenarios::cancel);
    c.metric("2.1.3-shot", Scenarios::shot);
    c.metric("2.1.3-cleanup", Scenarios::cleanup);
    c.metric("2.1.4-select", Scenarios::selectMetric);
  }

  // ---------------------------------------------------------------- intake

  static Measurement intakeTime(RunContext run) {
    double press = run.markS("press"), end = run.markS("end");
    double done =
        firstTime(
            press,
            end,
            t ->
                run.truthAt(PIECE, t) == 2
                    && run.truthAt(ARM, t) > 80
                    && Math.abs(run.truthAt(ROLLER, t)) < 1.0);
    Graph g = cycleGraph(run, "Intake: arm, roller and ball", press - 0.5, end);
    if (!Double.isNaN(done)) {
      return Measurement.of(done - press).window(press, done).graph(g);
    }
    Measurement m = Measurement.of(Double.POSITIVE_INFINITY).window(press, end).graph(g);
    double lowest = run.truth(ARM, press, end, 0.01).min();
    boolean held = run.truth(PIECE, press, end, 0.01).max() >= 2;
    if (lowest > 30) {
      TimeSeries goal = run.logged("Arm/GoalDegrees");
      boolean asked = goal != null && goal.window(press, end).min() < 30;
      return m.pattern(asked ? "arm-setup" : "not-bound");
    }
    if (!held) return m.pattern("never-held");
    if (run.truthAt(ARM, end) < 80) return m.pattern("no-stow");
    return m.pattern("roller-left-on");
  }

  static Measurement cancel(RunContext run) {
    double press = run.markS("press"), cancel = run.markS("cancel"), end = run.markS("end");
    Graph g =
        new Graph("Intake cancelled (shaded): roller speed", "roller speed (rot/s)")
            .add(run.truth(ROLLER, press - 0.5, end, 0.01), Graph.Style.TRUTH)
            .limitLine(true);
    double before = maxAbs(run, ROLLER, press, cancel);
    if (before < 3.0) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(press, cancel)
          .graph(g)
          .note("the roller never ran before the cancel")
          .pattern("never-ran");
    }
    double after = maxAbs(run, ROLLER, cancel + 0.5, end);
    Measurement m = Measurement.of(after).window(cancel, end).graph(g);
    return after > 1.0 ? m.pattern("roller-keeps-running") : m;
  }

  // ---------------------------------------------------------------- shoot

  static Measurement shot(RunContext run) {
    double press = run.markS("press"), end = run.markS("end");
    List<WorldEvent> shots = shots(run, press);
    long scored = shots.stream().filter(e -> e.value() == 1).count();
    Graph g = cycleGraph(run, "Shoot: elevator, shooter, indexer and ball", press - 0.5, end);
    double at = shots.isEmpty() ? end : run.toS(shots.get(0).timeUs());
    Measurement m = Measurement.of(scored).window(press, at + 0.2).graph(g);
    if (shots.isEmpty()) return m.pattern("no-shot").note("no shot happened");
    if (scored == 0) m.note(shots.get(0).detail());
    return scored == 0 ? m.pattern("fed-early") : m;
  }

  static Measurement cleanup(RunContext run) {
    double press = run.markS("press"), end = run.markS("end");
    List<WorldEvent> shots = shots(run, press);
    Graph g = cycleGraph(run, "After the shot: what's still running", press - 0.5, end);
    if (shots.isEmpty()) {
      return Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("no shot happened").pattern("no-shot");
    }
    double ts = run.toS(shots.get(0).timeUs());
    double from = ts + 1.5, to = Math.min(end, ts + 2.5);
    boolean shooterOn = maxAbs(run, SHOOTER_AMPS, from, to) > 3.0;
    boolean indexerOn = maxAbs(run, INDEXER, from, to) > 0.5;
    boolean elevatorUp = run.truth(HEIGHT, from, to, 0.01).max() > 0.08;
    int count = (shooterOn ? 1 : 0) + (indexerOn ? 1 : 0) + (elevatorUp ? 1 : 0);
    Measurement m = Measurement.of(count).window(from, to).graph(g);
    if (shooterOn) return m.pattern("shooter-left-on");
    if (elevatorUp) return m.pattern("not-lowered");
    if (indexerOn) return m.pattern("indexer-left-on");
    return m;
  }

  static Measurement selectMetric(RunContext run) {
    double worst = 0;
    double wFrom = 0, wTo = 0;
    String why = null;
    for (var e : run.marks().entrySet()) {
      String name = e.getKey();
      if (!name.startsWith("first:") && !name.startsWith("second:")) continue;
      boolean high = name.endsWith(":high");
      double from = e.getValue();
      List<WorldEvent> shots = shots(run, from);
      double err;
      if (shots.isEmpty() || run.toS(shots.get(0).timeUs()) > from + 3.4) {
        err = Double.POSITIVE_INFINITY;
        why = "no shot after the " + (high ? "high" : "low") + " selection";
      } else {
        double at = run.toS(shots.get(0).timeUs());
        err = Math.abs(run.truthAt(HEIGHT, at) - (high ? HIGH_M : LOW_M));
      }
      if (err >= worst) {
        worst = err;
        wFrom = from;
        wTo = from + 3.4;
      }
    }
    double end = run.markS("end");
    Graph g =
        new Graph("Elevator height at each shot (selected: see the variation)", "height (m)")
            .add(run.truth(HEIGHT, 0, end, 0.01), Graph.Style.TRUTH)
            .add(run.truth(PIECE, 0, end, 0.01).map("ball (0 none, 2 held) / 4", x -> x / 4), Graph.Style.OTHER);
    Measurement m = Measurement.of(worst).window(wFrom, wTo).graph(g);
    if (why != null) m.note(why);
    return worst > 0.1 && !Double.isInfinite(worst) ? m.pattern("boot-choice") : m;
  }
}
