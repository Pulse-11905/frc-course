package frccourse.scenarios.ch2_4;

import static frccourse.scenarios.ch2_1.Phase2.*;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Variation;
import frccourse.grader.api.Xbox;
import frccourse.world.WorldEvent;
import java.util.List;
import java.util.Random;

/**
 * Chapter 2.4 (Superstructure), <b>stepped</b>, with collisions on (the world feature starts
 * here): the elevator may not be below 0.25 m with the arm above 30°. Every run starts safe
 * ({@link frccourse.scenarios.ch2_1.Phase2#startSafe}): arm down, home, the student's STOW.
 *
 * <p>The student's state requests (RobotContainer, chapter 2.4): driver X = STOW, B = INTAKE, left
 * bumper = SHOOT_LOW, right stick click = SHOOT_HIGH. Direct buttons (MechanismBindings, guarded
 * by the student's interlock): driver A / Y = arm deploy / stow, operator A / Y = elevator low /
 * high, operator X = home.
 *
 * <ul>
 *   <li>{@code states}: each state once. Check 2.4.2-reachable.
 *   <li>{@code routes}: all 12 state-to-state moves (hidden: random gaps, so moves are interrupted).
 *       Check 2.4.3-routes (collisions, and STOW reached at the end).
 *   <li>{@code direct}: three direct commands that would collide. Check 2.4.4-interlock.
 *   <li>{@code random}: random state requests, direct commands and shots (the student's shoot
 *       command, which must move through the superstructure too), then a low and a high shot from
 *       STOW. Check 2.4.5-random.
 * </ul>
 */
public final class Scenarios implements ChapterScenarios {
  record Goal(String name, int button, double armDeg, double elevatorM) {}

  static final Goal STOW = new Goal("STOW", Xbox.X, 105, 0.30);
  static final Goal INTAKE = new Goal("INTAKE", Xbox.B, -5, 0.30);
  static final Goal LOW = new Goal("SHOOT_LOW", Xbox.LEFT_BUMPER, -5, 0.20);
  static final Goal HIGH = new Goal("SHOOT_HIGH", Xbox.RIGHT_STICK, 105, 0.60);
  static final Goal[] GOALS = {STOW, INTAKE, LOW, HIGH};
  /** All 12 ordered moves between the 4 states, from STOW back to STOW. */
  static final Goal[] TOUR = {INTAKE, LOW, HIGH, STOW, LOW, INTAKE, HIGH, LOW, STOW, HIGH, INTAKE, STOW};

  static final double ARM_TOL_DEG = 3.0;
  static final double ELEVATOR_TOL_M = 0.02;

  static void request(DsScript ds, Goal g) {
    ds.mark("goal:" + g.name()).press(g.button());
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "states",
        (s, v) ->
            s.stepped()
                .world(w -> w.collisions(true).gamePieces(false))
                .script(
                    ds -> {
                      startSafe(ds);
                      for (Goal g : new Goal[] {INTAKE, LOW, HIGH, STOW}) {
                        request(ds, g);
                        ds.waitS(3.0);
                      }
                      ds.mark("end");
                    }));

    c.scenario(
        "routes",
        (s, v) -> {
          Random r = v.random();
          if (v.hidden()) v.note("0.4–3.0 s between requests (moves get interrupted)");
          s.stepped()
              .world(w -> w.collisions(true).gamePieces(false))
              .script(
                  ds -> {
                    startSafe(ds);
                    for (int i = 0; i < TOUR.length; i++) {
                      // a mark name is kept once (its last time): number the tour's requests
                      Goal g = TOUR[i];
                      ds.mark("move:" + i + ":" + g.name()).press(g.button());
                      ds.waitS(v.hidden() ? 0.4 + 2.6 * r.nextDouble() : 3.0);
                    }
                    ds.waitS(3.0).mark("end");
                  });
        });

    c.scenario(
        "direct",
        (s, v) -> {
          double gap = v.uniform(1.5, 1.0, 2.0, "%.1f s after each request");
          s.stepped()
              .world(w -> w.collisions(true).gamePieces(false))
              .script(
                  ds -> {
                    startSafe(ds);
                    ds.mark("direct:elevator low with the arm stowed");
                    op(ds, Xbox.A).waitS(gap);
                    request(ds, LOW);
                    // the route lowers the arm, then the carriage: catch the carriage just as it
                    // leaves 0.30 m on its way down (still above the line, but going below it)
                    ds.waitUntil("carriage going down", w -> w.elevator().heightM() < 0.295, 4.0)
                        .mark("direct:arm stow while the carriage goes low")
                        .press(Xbox.Y)
                        .waitS(gap);
                    ds.waitS(1.5).mark("direct:arm stow with the carriage low").press(Xbox.Y).waitS(gap);
                    request(ds, STOW);
                    ds.waitS(3.0).mark("direct:home with the arm stowed");
                    op(ds, Xbox.X).waitS(gap).mark("end");
                  });
        });

    c.scenario(
        "random",
        (s, v) -> {
          Random r = v.random();
          if (v.hidden()) {
            v.note("SHOOT_LOW, then 9 random requests, direct commands and shots, 0.3–2.0 s apart;"
                + " then a low and a high shot from STOW");
          }
          // game pieces on: a shot needs a ball (loaded by hand; nothing is in reach to pick up)
          s.stepped()
              .world(w -> w.collisions(true).piecesAvailable(0))
              .script(ds -> randomScript(ds, v, r));
        });

    c.metric("2.4.2-reachable", Scenarios::reachable);
    c.metric("2.4.3-routes", Scenarios::routes);
    c.metric("2.4.4-interlock", Scenarios::interlock);
    c.metric("2.4.5-random", Scenarios::random);
  }

  /**
   * Public: a fixed mix; hidden: SHOOT_LOW first (from the safe start's STOW: a move that would
   * cross, so every sequence tests a route), then 9 random actions, with a shot (low or high, a
   * ball loaded by hand) after some of them, from their own random stream (so the requests and
   * buttons are the ones they were before shots joined). Both end with the shots from STOW: back
   * to a known start ({@link #restart}), then the low shot (its route crosses: the arm must go
   * down before the carriage) and the high one, each through the student's own bindings (the
   * operator selects, the driver's right trigger shoots). A shot that moves the elevator itself
   * instead of asking the superstructure lowers the carriage onto the stowed arm.
   */
  static void randomScript(DsScript ds, Variation v, Random r) {
    startSafe(ds);
    String[] fixed = {"LOW", "dY", "HIGH", "oA", "INTAKE", "oX", "STOW", "dA", "oA", "STOW"};
    String[] kinds = {"STOW", "INTAKE", "LOW", "HIGH", "dA", "dY", "oA", "oY", "oX"};
    Random shots = new Random(v.seed() * 0x2545F4914F6CDD1DL + 0x5DEECE66DL);
    int n = 0;
    for (int i = 0; i < 10; i++) {
      String k = !v.hidden() ? fixed[i] : i == 0 ? "LOW" : kinds[r.nextInt(kinds.length)];
      ds.mark("action:" + n++ + ":" + k);
      switch (k) {
        case "STOW" -> ds.press(STOW.button());
        case "INTAKE" -> ds.press(INTAKE.button());
        case "LOW" -> ds.press(LOW.button());
        case "HIGH" -> ds.press(HIGH.button());
        case "dA" -> ds.press(Xbox.A);
        case "dY" -> ds.press(Xbox.Y);
        case "oA" -> op(ds, Xbox.A);
        case "oY" -> op(ds, Xbox.Y);
        default -> op(ds, Xbox.X);
      }
      ds.waitS(v.hidden() ? 0.3 + 1.7 * r.nextDouble() : 2.0);
      if (v.hidden() && i > 0 && shots.nextDouble() < SHOT_CHANCE) {
        boolean high = shots.nextBoolean();
        shot(ds, "action:" + n++, high);
        ds.waitS(0.3 + 1.7 * shots.nextDouble());
      }
    }
    ds.waitS(3.0);
    restart(ds);
    shot(ds, "action:" + n++, false);
    ds.waitS(SHOT_S);
    shot(ds, "action:" + n++, true);
    ds.waitS(SHOT_S).mark("end");
  }

  /** In the hidden random sequence, the chance of a shot after each action (but the first). */
  static final double SHOT_CHANCE = 0.3;

  /** Long enough for a whole shot: the route, the spin-up, the feed and the route back (s). */
  static final double SHOT_S = 6.0;

  /**
   * A shot through the student's bindings: a ball loaded by hand (the tracker sees it after its
   * debounce), the operator selects low or high, the driver's right trigger shoots.
   */
  static void shot(DsScript ds, String mark, boolean high) {
    ds.mark(mark + ":" + (high ? "SHOT_HIGH" : "SHOT_LOW"))
        .world("a ball loaded by hand", w -> w.pieces().preload())
        .waitS(0.3);
    select(ds, high).waitS(0.1);
    shoot(ds);
  }

  /**
   * Back to the start's known state after the random part (it may have left the elevator un-homed:
   * a home cut short): arm down, home, STOW, all waited on the world, as {@code startSafe} does.
   */
  static void restart(DsScript ds) {
    ds.press(Xbox.A);
    ds.waitUntil("arm down again", w -> w.arm().angleDeg() < 0, 4.0).waitS(0.2);
    home(ds);
    ds.press(STOW.button());
    ds.waitUntil("stowed again", w -> w.arm().angleDeg() > 100 && w.elevator().heightM() > 0.28, 6.0)
        .waitS(0.5);
  }

  // ---------------------------------------------------------------- metrics

  static Graph superGraph(RunContext run, String title, double from, double to) {
    List<WorldEvent> hits = collisions(run, from);
    double[] t = new double[hits.size()], y = new double[hits.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = run.toS(hits.get(i).timeUs());
      y[i] = 1.0;
    }
    return new Graph(title, "arm / 105°, elevator / 0.60 m")
        .add(run.truth(ARM, from, to, 0.01).map("arm / 105°", x -> x / 105.0), Graph.Style.MEASURED)
        .add(run.truth(HEIGHT, from, to, 0.01).map("elevator / 0.60 m", x -> x / 0.60), Graph.Style.TRUTH)
        .add(run.truth("Superstructure/Colliding", from, to, 0.01).map("colliding", x -> x), Graph.Style.OTHER)
        .add(new TimeSeries("collision events", t, y), Graph.Style.SETPOINT);
  }

  static boolean reached(RunContext run, Goal g, double from, double to) {
    double t =
        firstTime(
            from,
            to,
            x ->
                Math.abs(run.truthAt(ARM, x) - g.armDeg()) < ARM_TOL_DEG
                    && Math.abs(run.truthAt(HEIGHT, x) - g.elevatorM()) < ELEVATOR_TOL_M);
    return !Double.isNaN(t);
  }

  static Goal goal(String name) {
    for (Goal g : GOALS) if (g.name().equals(name)) return g;
    throw new IllegalArgumentException(name);
  }

  static Measurement reachable(RunContext run) {
    double ready = run.markS("ready"), end = run.markS("end");
    int missed = 0;
    double wFrom = ready, wTo = end;
    StringBuilder why = new StringBuilder();
    if (!reached(run, STOW, ready - 2.5, ready)) {
      missed++;
      why.append("STOW (at the start); ");
      wFrom = ready - 2.5;
      wTo = ready;
    }
    for (var e : run.marks().entrySet()) {
      if (!e.getKey().startsWith("goal:")) continue;
      Goal g = goal(e.getKey().substring(5));
      if (!reached(run, g, e.getValue(), e.getValue() + 3.0)) {
        if (missed == 0) {
          wFrom = e.getValue();
          wTo = e.getValue() + 3.0;
        }
        missed++;
        why.append(g.name()).append("; ");
      }
    }
    Measurement m = Measurement.of(missed).window(wFrom, wTo).graph(superGraph(run, "Each named state in turn", ready - 3, end));
    if (why.length() > 0) m.note("not reached: " + why);
    return missed > 0 ? m.pattern("not-reached") : m;
  }

  static Measurement routes(RunContext run) {
    double ready = run.markS("ready"), end = run.markS("end");
    List<WorldEvent> hits = collisions(run, ready);
    boolean home = reached(run, STOW, end - 3.0, end);
    Measurement m = Measurement.of(hits.size() + (home ? 0 : 1)).graph(superGraph(run, "All 12 moves between the states", ready, end));
    if (!hits.isEmpty()) {
      double t = run.toS(hits.get(0).timeUs());
      String last = "";
      for (var e : run.marks().entrySet()) {
        if (e.getKey().startsWith("move:") && e.getValue() <= t) last = e.getKey();
      }
      m.window(t - 1.5, t + 0.5).note(hits.get(0).detail() + " (after " + last + ")");
      return m.pattern(autoStowedBefore(run, t) ? "auto-stow" : "collides");
    }
    m.window(end - 3.0, end);
    return home ? m : m.pattern("not-reached");
  }

  static Measurement interlock(RunContext run) {
    double ready = run.markS("ready"), end = run.markS("end");
    List<WorldEvent> hits = collisions(run, ready);
    TimeSeries refusals = run.logged("Superstructure/Refusals");
    int missing = 0;
    double wFrom = ready, wTo = end;
    StringBuilder why = new StringBuilder();
    for (var e : run.marks().entrySet()) {
      if (!e.getKey().startsWith("direct:")) continue;
      double t = e.getValue();
      double before = refusals == null ? 0 : value(refusals, t - 0.05);
      double after = refusals == null ? 0 : value(refusals, t + 0.4);
      if (after <= before) {
        if (missing == 0) {
          wFrom = t - 0.2;
          wTo = t + 1.0;
        }
        missing++;
        why.append("not refused: ").append(e.getKey().substring(7)).append("; ");
      }
    }
    Graph g = superGraph(run, "Direct commands that would collide", ready, end);
    if (refusals != null) g.add(refusals.map("Superstructure/Refusals / 10", x -> x / 10), Graph.Style.OTHER);
    Measurement m = Measurement.of(hits.size() + missing).window(wFrom, wTo).graph(g);
    if (!hits.isEmpty()) {
      double t = run.toS(hits.get(0).timeUs());
      m.window(t - 1.5, t + 0.5);
      why.append(hits.size()).append(" collision(s): ").append(hits.get(0).detail());
    }
    if (why.length() > 0) m.note(why.toString());
    if (!hits.isEmpty()) return m.pattern("collides");
    return missing > 0 ? m.pattern("not-refused") : m;
  }

  /** Last logged value at or before t (0 before the first). */
  static double value(TimeSeries s, double t) {
    double v = 0;
    for (int i = 0; i < s.t().length && s.t()[i] <= t; i++) v = s.v()[i];
    return v;
  }

  static Measurement random(RunContext run) {
    double ready = run.markS("ready"), end = run.markS("end");
    List<WorldEvent> hits = collisions(run, ready);
    Measurement m = Measurement.of(hits.size()).graph(superGraph(run, "Random requests and direct commands", ready, end));
    if (hits.isEmpty()) return m.window(ready, end);
    double t = run.toS(hits.get(0).timeUs());
    String last = "";
    for (var e : run.marks().entrySet()) if (e.getKey().startsWith("action:") && e.getValue() <= t) last = e.getKey();
    m.window(t - 1.5, t + 0.5).note(hits.get(0).detail() + " (after " + last + ")");
    if (autoStowedBefore(run, t)) return m.pattern("auto-stow");
    return m.pattern(last.contains(":SHOT_") ? "shot" : "collides");
  }

  /**
   * Did the arm's given auto-stow ({@code ArmAutoStow/Stow}) fire in the 2 s before {@code t}, with
   * no request or button from the script since? Then the collision came from a direct command no
   * route asked for: the interlock let it through.
   */
  static boolean autoStowedBefore(RunContext run, double t) {
    TimeSeries stow = run.logged("ArmAutoStow/Stow");
    if (stow == null) return false;
    double fired = Double.NaN;
    for (int i = 0; i < stow.t().length; i++) {
      if (stow.t()[i] > t - 2.0 && stow.t()[i] <= t && stow.v()[i] > 0.5) {
        fired = stow.t()[i];
        break;
      }
    }
    if (Double.isNaN(fired)) return false;
    for (var e : run.marks().entrySet()) {
      String k = e.getKey();
      boolean action = k.startsWith("goal:") || k.startsWith("move:") || k.startsWith("action:");
      if (action && e.getValue() > fired && e.getValue() <= t) return false;
    }
    return true;
  }
}
