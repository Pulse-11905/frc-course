package frccourse.scenarios.ch5_1;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.grader.log.WpilogData;
import frccourse.scenarios.ch2_1.Phase2;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Chapter 5.1 (Performance): two planted hotspots make the loop overrun while the shooter spins up
 * for a shot: a configuration applied in {@code Shooter.periodic()} (5.1's materials replace 2.5's
 * {@code Shooter} with a teammate's version) and the shot table read from its file in {@code
 * PrepareShot.execute()}. Both are given code with a counter (plan 08 §4: "count
 * calls, don't time them"): {@code Course/Perf/ConfigApplies} (the given {@code MotorIOTalonFX})
 * and {@code Course/Perf/ShotTableLoads} (the given {@code ShotTable}).
 *
 * <ul>
 *   <li>{@code shoot} (real time): the operator spins the shooter up for a few shots: select the
 *       shot (left / right trigger = low / high, {@code ShotSelector}), then hold B ({@code
 *       PrepareShot}, bound by 5.1's {@code MechanismBindings}). Checks 5.1.2-trace (the loop tracer is in use: distinct {@code
 *       LoopTrace/...} sections logged while enabled), 5.1.3-config and 5.1.3-file (calls while
 *       enabled) and 5.1.3-shot (the shot still works: worst time from the button to the true
 *       flywheel speed within 3 % of the table's, so the hotspots weren't "fixed" by deleting them).
 * </ul>
 *
 * The loop's own timing ({@code LoggedRobot/UserCodeMS}) is drawn on the graphs as the student's
 * before/after, but never graded: wall-clock time depends on the machine.
 *
 * <p>Hidden variations: the number of shots (2–3), which shot each one is, how long the button is
 * held (2.5–3.5 s).
 */
public final class Scenarios implements ChapterScenarios {
  static final String SPEED = "Shooter/VelocityRps";
  /** The given shot table (materials/src/main/deploy/shot-table.json). */
  static final Map<String, Double> TABLE_RPM = Map.of("high", 4200.0, "low", 3200.0);

  static final double AT_SPEED = 0.03;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "shoot",
        (s, v) -> {
          int shots = (int) Math.round(v.uniform(2, 2, 3.49, null));
          if (v.hidden()) v.note(shots + " shots");
          List<String> which = new ArrayList<>();
          List<Double> holds = new ArrayList<>();
          for (int i = 0; i < shots; i++) {
            which.add(i == 0 ? "high" : v.pick("then %s", "low", "high", "low"));
            // Long holds: on a starved CI runner the first spin-up of a run can start up to ~1.1 s
            // late (robot loops of ~100 ms, so the Talon times out its request), and the check
            // must still see the shot reach its speed inside the hold.
            holds.add(v.uniform(3.0, 2.5, 3.5, null));
          }
          s.realtime()
              .allowSlowLoop()
              .world(w -> w.gamePieces(false))
              .script(
                  ds -> {
                    ds.enable().waitS(2.0);
                    for (int i = 0; i < shots; i++) {
                      Phase2.select(ds, which.get(i).equals("high")).waitS(0.1);
                      ds.mark("shot:" + i + ":" + which.get(i)).hold(Xbox.OPERATOR, Xbox.B);
                      ds.waitS(holds.get(i)).release(Xbox.OPERATOR, Xbox.B).mark("release:" + i);
                      ds.waitS(1.5);
                    }
                    ds.mark("end");
                  });
        });

    c.metric("5.1.2-trace", Scenarios::trace);
    c.metric("5.1.3-config", run -> calls(run, "Course/Perf/ConfigApplies", "configure() calls"));
    c.metric("5.1.3-file", run -> calls(run, "Course/Perf/ShotTableLoads", "ShotTable.load() calls"));
    c.metric("5.1.3-shot", Scenarios::shot);
  }

  record Shot(int i, String name, double startS, double releaseS) {}

  static List<Shot> shots(RunContext run) {
    List<Shot> out = new ArrayList<>();
    for (var e : run.marks().entrySet()) {
      String[] p = e.getKey().split(":");
      if (p.length == 3 && p[0].equals("shot")) {
        int i = Integer.parseInt(p[1]);
        out.add(new Shot(i, p[2], e.getValue(), run.markS("release:" + i)));
      }
    }
    return out;
  }

  /** The loop's own time, for the before/after graphs (never graded). */
  static void addLoopTime(Graph g, RunContext run) {
    TimeSeries user = run.logged("LoggedRobot/UserCodeMS");
    if (user != null) g.add(user.map("LoggedRobot/UserCodeMS (your loop)", x -> x), Graph.Style.OTHER);
  }

  /** Distinct LoopTrace/... sections logged while enabled. */
  static Measurement trace(RunContext run) {
    WpilogData log = run.log();
    TreeSet<String> sections = new TreeSet<>();
    long from = run.toUs(0.0), to = run.toUs(run.markS("end"));
    for (String name : log.entries().keySet()) {
      int at = name.indexOf("LoopTrace/");
      if (at < 0 || !log.has(name)) continue;
      WpilogData.Series s = log.get(name);
      for (long t : s.t) {
        if (t >= from && t <= to) {
          sections.add(name.substring(at + "LoopTrace/".length()));
          break;
        }
      }
    }
    Graph g = new Graph("Loop time and your traced sections", "time (ms)");
    addLoopTime(g, run);
    for (String sec : sections) {
      TimeSeries ts = run.logged("LoopTrace/" + sec);
      if (ts != null) g.add(ts.map("LoopTrace/" + sec, x -> x), Graph.Style.MEASURED);
    }
    Measurement m = Measurement.of(sections.size()).graph(g).window(0, run.markS("end"));
    if (!sections.isEmpty()) m.note("sections: " + String.join(", ", sections));
    return sections.isEmpty() ? m.pattern("no-sections") : m;
  }

  /** Calls to a counted, blocking given method while enabled (counter logged by given code). */
  static Measurement calls(RunContext run, String key, String what) {
    double end = run.markS("end");
    TimeSeries counter = run.logged(key);
    Graph g = new Graph("Loop time and " + what + " while enabled", "time (ms) / calls");
    addLoopTime(g, run);
    if (counter == null) {
      return Measurement.of(0).graph(g).window(0, end);
    }
    double before = counter.at(0.0);
    double base = Double.isNaN(before) ? 0 : before;
    double n = counter.at(end) - base;
    g.add(counter.map(what + " since enable", x -> x - base).window(0, end), Graph.Style.MEASURED);
    Measurement m = Measurement.of(Math.max(0, n)).graph(g);
    // where: the first call after enable
    double first = Double.NaN;
    for (int i = 0; i < counter.t().length; i++) {
      if (counter.t()[i] >= 0 && counter.t()[i] <= end && counter.v()[i] > base + 0.5) {
        first = counter.t()[i];
        break;
      }
    }
    m.window(Double.isNaN(first) ? 0 : Math.max(0, first - 0.5), Double.isNaN(first) ? end : first + 1.5);
    if (n > 0) {
      int shots = shots(run).size();
      m.pattern(n <= shots + 0.5 ? "once-per-shot" : "every-loop");
      m.note(String.format(java.util.Locale.ROOT, "%.0f calls during %d shots", n, shots));
    }
    return m;
  }

  /** Worst time from a shot's button to the true flywheel speed within 3 % of the table's. */
  static Measurement shot(RunContext run) {
    List<Shot> shots = shots(run);
    double worst = 0, worstAt = 0;
    double maxRps = 0;
    Graph g = new Graph("Shooter speed (true) against the shot table", "speed (rpm)");
    g.add(run.truth(SPEED, 0, run.markS("end"), 0.005).map("World/Shooter/VelocityRpm (true)", x -> Math.abs(x) * 60), Graph.Style.TRUTH);
    TimeSeries logged = run.logged("Shooter/VelocityRpm");
    if (logged != null) g.add(logged.map("Shooter/VelocityRpm (robot)", Math::abs), Graph.Style.MEASURED);
    for (Shot s : shots) {
      double goalRps = TABLE_RPM.get(s.name()) / 60.0;
      g.add(
          "table: " + s.name() + " shot",
          Graph.Style.SETPOINT,
          new double[] {s.startS(), s.releaseS()},
          new double[] {goalRps * 60, goalRps * 60});
      TimeSeries v = run.truth(SPEED, s.startS(), s.releaseS(), 0.005);
      maxRps = Math.max(maxRps, v.maxAbs());
      double reached = Double.POSITIVE_INFINITY;
      for (int i = 0; i < v.t().length; i++) {
        if (Math.abs(Math.abs(v.v()[i]) - goalRps) <= goalRps * AT_SPEED) {
          reached = v.t()[i] - s.startS();
          break;
        }
      }
      if (reached > worst) {
        worst = reached;
        worstAt = s.startS();
      }
    }
    if (shots.isEmpty()) return Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("no shots in the run");
    Measurement m = Measurement.of(worst).graph(g.limitLine(false)).window(worstAt, worstAt + 2.0);
    if (maxRps < 5) m.pattern("no-gains");
    return m;
  }
}
