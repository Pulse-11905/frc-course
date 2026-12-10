package frccourse.scenarios.ch1_2;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.scenarios.ch1_2.ArmMoves.Segment;
import frccourse.scenarios.ch1_2.ArmMoves.Target;
import frccourse.world.World;
import frccourse.world.WorldEvent;
import frccourse.world.io.PhoenixTalonPort;
import java.util.List;
import java.util.Locale;

/**
 * Chapter 1.2 (Control on the motor): the arm's closed loop moves onto the Talon. All real time
 * (Phoenix sim + the course world). World features: the default boot (arm on its stowed stop), no
 * random boot, no game pieces. Buttons: A deploy (−5°), Y stow (105°), B 45°, X 20°, left bumper 75°
 * (chapter 1.2's MechanismBindings; B/X/LB run the given main-controller PID until the student's
 * Arm has goTo(angle)).
 *
 * <ul>
 *   <li>{@code hold}: B, X, LB, each held a few seconds, no loop stalls. Check 1.2.2-hold (mean
 *       error over the last second of each hold, worst hold); pattern {@code missing-kg} when the
 *       arm sags below every goal and the sag grows with the cosine of the angle. Half a second
 *       into each hold the scenario reads the Talon's control mode: check 1.2.2-no-foc (probes
 *       that found an FOC mode, a Phoenix Pro feature the simulator grants for free).
 *   <li>{@code moves}: six moves 2 s apart through all five targets. Checks 1.2.3-overshoot,
 *       1.2.3-settle (within 1°), 1.2.3-tracking (true angle vs the logged profile setpoint).
 *   <li>{@code stall}: six moves 2 s apart; once the arm has moved a few degrees into each, the
 *       main loop stalls for 100 ms (triggered by the arm's motion, so it always lands mid-move).
 *       Check 1.2.4-stall (worst wrong-way excursion; a move that never starts fails it). The chapter's
 *       before/after graph: the materials commit (the given PID) against the student's Talon.
 * </ul>
 *
 * Hidden variations: the order of the targets, hold times, how far into each move the stall comes.
 */
public final class Scenarios implements ChapterScenarios {
  /** Settle tolerance, degrees. */
  public static final double SETTLE_TOL_DEG = 1.0;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "hold",
        (s, v) -> {
          List<Target> seq =
              ArmMoves.sequence(v, List.of(ArmMoves.HOLD, ArmMoves.LOW, ArmMoves.HIGH), ArmMoves.GOTO, 3, "holds");
          double holdS = v.uniform(3.0, 2.6, 3.4, "each held %.1f s");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .script(
                  ds -> {
                    // ArmMoves.run's timeline, plus a look at the Talon's control mode in each hold
                    ds.enable().waitS(0.5);
                    for (int i = 0; i < seq.size(); i++) {
                      Target t = seq.get(i);
                      ds.mark("hold:" + i + ":" + t.deg()).press(t.button()).waitS(0.5);
                      ds.world("probe the arm's control mode", Scenarios::probeControlMode).waitS(holdS - 0.6);
                    }
                    ds.mark("end");
                  });
        });

    c.scenario(
        "moves",
        (s, v) -> {
          List<Target> seq =
              ArmMoves.sequence(
                  v,
                  List.of(ArmMoves.HOLD, ArmMoves.LOW, ArmMoves.DEPLOY, ArmMoves.HIGH, ArmMoves.STOW, ArmMoves.HOLD),
                  ArmMoves.ALL,
                  6,
                  "moves");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .script(ds -> ArmMoves.run(ds.enable().waitS(0.5), "move", seq, 2.0));
        });

    c.scenario(
        "stall",
        (s, v) -> {
          List<Target> seq =
              ArmMoves.sequence(
                  v,
                  List.of(ArmMoves.HOLD, ArmMoves.DEPLOY, ArmMoves.STOW, ArmMoves.LOW, ArmMoves.HIGH, ArmMoves.DEPLOY),
                  ArmMoves.ALL,
                  6,
                  "moves");
          // The stall is tied to the arm's own motion, not to the clock: once the arm has moved
          // this far from where the move started, the main loop stalls for 100 ms. So it always
          // lands mid-move (spike pitfall 7: a stall while holding shows nothing), on every
          // runner, whatever the robot's latency.
          double movedDeg = v.uniform(4.0, 2.0, 10.0, "each stall once the arm has moved %.0f°");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .script(
                  ds -> {
                    ds.enable().waitS(0.5);
                    double[] start = new double[1];
                    for (int i = 0; i < seq.size(); i++) {
                      Target t = seq.get(i);
                      String started = "started:" + i;
                      ds.mark("move:" + i + ":" + t.deg())
                          .world("move start", w -> start[0] = w.arm().angleDeg())
                          .hold(t.button())
                          .waitUntil(started, w -> Math.abs(w.arm().angleDeg() - start[0]) >= movedDeg, 1.0)
                          .stallOnce(100)
                          .release(t.button())
                          .waitS(1.8);
                    }
                    ds.mark("end");
                  });
        });

    c.metric("1.2.2-hold", Scenarios::hold);
    c.metric("1.2.2-no-foc", Scenarios::noFoc);
    c.metric("1.2.3-overshoot", r -> overshoot(r, "Arm moves: overshoot"));
    c.metric("1.2.3-settle", Scenarios::settle);
    c.metric("1.2.3-tracking", Scenarios::tracking);
    c.metric("1.2.4-stall", Scenarios::stall);
  }

  /** Worst mean |error| over the last second of each hold. */
  static Measurement hold(RunContext run) {
    List<Segment> holds = ArmMoves.segments(run, "hold");
    double[] e = ArmMoves.holdErrors(run, holds, 1.0);
    double worst = 0;
    int at = 0;
    StringBuilder note = new StringBuilder("hold errors:");
    for (int i = 0; i < e.length; i++) {
      note.append(String.format(Locale.ROOT, " %.0f°: %+.2f", holds.get(i).target(), e[i]));
      if (Math.abs(e[i]) > worst) {
        worst = Math.abs(e[i]);
        at = i;
      }
    }
    Segment w = holds.isEmpty() ? null : holds.get(at);
    Measurement m =
        Measurement.of(holds.isEmpty() ? Double.POSITIVE_INFINITY : worst)
            .graph(ArmMoves.angleGraph(run, "Arm holding its goals (no loop stalls)", holds))
            .note(note.toString());
    if (w != null) m.window(w.endS() - 1.0, w.endS());
    if (worst > 0.5 && sagsLikeGravity(holds, e)) m.pattern("missing-kg");
    return m;
  }

  /**
   * The arm Talon's control mode, read through the world's own handle (as the Pro chapter's
   * probes do): Phoenix reports a request with {@code EnableFOC} as its own mode ({@code
   * MotionMagicVoltageFOC}, ...), whichever way the code built it (a request left at its default, a
   * TalonFX convenience setter, a fully qualified class name).
   */
  static void probeControlMode(World w) {
    String detail;
    try {
      var mode = ((PhoenixTalonPort) w.arm().motor()).talon().getControlMode(false);
      mode.refresh();
      detail = String.valueOf(mode.getValue());
    } catch (RuntimeException e) {
      detail = "probe failed: " + e;
    }
    w.truth().event(new WorldEvent(w.timeUs(), "control-mode", detail, Double.NaN));
  }

  /** Probes (one per hold) that found the Talon running an FOC control mode, a Phoenix Pro feature. */
  static Measurement noFoc(RunContext run) {
    List<WorldEvent> ps = run.events("control-mode");
    List<Segment> holds = ArmMoves.segments(run, "hold");
    long foc = ps.stream().filter(p -> p.detail().contains("FOC")).count();
    Measurement m =
        Measurement.of(ps.isEmpty() ? Double.POSITIVE_INFINITY : foc)
            .graph(ArmMoves.angleGraph(run, "Arm holding its goals (the Talon's control mode probed in each hold)", holds))
            .note(ps.isEmpty() ? "no control-mode probes" : "control modes: " + String.join(", ", ps.stream().map(WorldEvent::detail).toList()));
    for (WorldEvent p : ps) {
      if (p.detail().contains("FOC")) {
        double t = run.toS(p.timeUs());
        m.window(t - 0.3, t + 0.3).pattern("foc-on");
        break;
      }
    }
    return m;
  }

  /** Every hold sags below its goal, and the sag is largest where cos(angle) is largest. */
  static boolean sagsLikeGravity(List<Segment> holds, double[] e) {
    if (e.length < 2) return false;
    for (double x : e) if (!(x < -0.2)) return false;
    // the sag divided by cos(angle) should be about the same for every hold
    double min = Double.POSITIVE_INFINITY, max = 0;
    for (int i = 0; i < e.length; i++) {
      double k = -e[i] / Math.cos(Math.toRadians(holds.get(i).target()));
      min = Math.min(min, k);
      max = Math.max(max, k);
    }
    return min > 0 && max / min < 2.0;
  }

  static Measurement overshoot(RunContext run, String title) {
    List<Segment> moves = ArmMoves.segments(run, "move");
    double[] o = ArmMoves.overshoot(run, moves);
    Measurement m =
        Measurement.of(moves.isEmpty() ? Double.POSITIVE_INFINITY : o[0])
            .graph(ArmMoves.angleGraph(run, title, moves));
    if (o[1] >= 0) {
      Segment s = moves.get((int) o[1]);
      m.window(s.startS(), s.endS());
      if (o[0] > 0.5) {
        RunContext.TimeSeries sp = run.logged("Arm/SetpointDegrees");
        double start = run.truthAt(ArmMoves.ANGLE, s.startS());
        if (sp != null && Math.abs(s.target() - start) > 20) {
          // a step: the setpoint is at the goal right after the press; a profile is still on its way
          double early = sp.at(s.startS() + 0.1);
          if (Math.abs(early - s.target()) < 1.0) m.pattern("no-profile");
          else {
            double[] tr = ArmMoves.tracking(run, List.of(s), SETTLE_TOL_DEG);
            if (tr != null && tr[0] > 4.0) m.pattern("aggressive-limits");
          }
        }
      }
    }
    return m;
  }

  static Measurement settle(RunContext run) {
    List<Segment> moves = ArmMoves.segments(run, "move");
    double[] st = ArmMoves.settle(run, moves, SETTLE_TOL_DEG);
    Segment s = moves.isEmpty() ? null : moves.get((int) st[1]);
    Measurement m =
        Measurement.of(moves.isEmpty() ? Double.POSITIVE_INFINITY : st[0])
            .graph(ArmMoves.angleGraph(run, "Arm moves: time to settle within 1°", moves));
    if (s != null) m.window(s.startS(), s.endS());
    if (st[2] == 0) m.note("a move never settled within 1° of its goal").pattern("never-settles");
    else if (s != null) {
      double[] tr = ArmMoves.tracking(run, List.of(s), SETTLE_TOL_DEG);
      if (tr != null && tr[0] < 3.0) m.pattern("slow-profile");
    }
    return m;
  }

  static Measurement tracking(RunContext run) {
    List<Segment> moves = ArmMoves.segments(run, "move");
    double[] tr = ArmMoves.tracking(run, moves, SETTLE_TOL_DEG);
    Graph g = ArmMoves.angleGraph(run, "Arm moves: true angle vs the profile setpoint", moves);
    if (tr == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("Arm/SetpointDegrees isn't logged");
    }
    Measurement m = Measurement.of(tr[0]).graph(g).window(Math.max(0, tr[1] - 0.4), tr[1] + 0.4);
    double k = setpointScale(run, moves);
    String units = unitsFor(k);
    if (units != null) {
      m.pattern("setpoint-units")
          .note(String.format(Locale.ROOT, "the true angle is %.4g x Arm/SetpointDegrees: %s", k, units));
    } else if (tr[0] > 4.0 && laggingEveryMove(run, moves)) m.pattern("lags-profile");
    return m;
  }

  /**
   * The factor k in "true angle = k × logged setpoint" (least squares through 0, every logged
   * sample during the moves where the arm is more than 5° from level): 1 when the setpoint is in
   * degrees, ≈ 360 when it's in rotations, ≈ 57.3 in radians, ≈ 1/360 for a value converted to
   * degrees twice. NaN when there's nothing to fit.
   */
  static double setpointScale(RunContext run, List<Segment> moves) {
    RunContext.TimeSeries sp = run.logged("Arm/SetpointDegrees");
    if (sp == null || moves.isEmpty()) return Double.NaN;
    double from = moves.get(0).startS(), to = moves.get(moves.size() - 1).endS();
    double sxy = 0, sxx = 0;
    for (int i = 0; i < sp.t().length; i++) {
      double t = sp.t()[i];
      if (t < from || t > to) continue;
      double truth = run.truthAt(ArmMoves.ANGLE, t);
      if (Math.abs(truth) < 5.0 || !Double.isFinite(sp.v()[i])) continue;
      sxy += sp.v()[i] * truth;
      sxx += sp.v()[i] * sp.v()[i];
    }
    return sxx > 0 ? sxy / sxx : Double.NaN;
  }

  /** The wrong unit a scale factor points to, or null when it isn't one of them (within 10%). */
  static String unitsFor(double k) {
    if (!Double.isFinite(k) || k <= 0) return null;
    double[] known = {360.0, 180.0 / Math.PI, 1 / 360.0, Math.PI / 180.0};
    String[] names = {
      "the setpoint looks like rotations",
      "the setpoint looks like radians",
      "the setpoint looks like degrees converted from rotations again (360x too big)",
      "the setpoint looks like degrees converted from radians again (57.3x too big)"
    };
    for (int i = 0; i < known.length; i++) {
      if (Math.abs(Math.log(k / known[i])) < Math.log(1.1)) return names[i];
    }
    return null;
  }

  /** In every long move, half a second in, the arm is still well behind its setpoint. */
  static boolean laggingEveryMove(RunContext run, List<Segment> moves) {
    RunContext.TimeSeries sp = run.logged("Arm/SetpointDegrees");
    int long_ = 0;
    for (Segment s : moves) {
      double start = run.truthAt(ArmMoves.ANGLE, s.startS());
      if (Math.abs(s.target() - start) < 40) continue;
      long_++;
      double t = s.startS() + 0.3, dir = Math.signum(s.target() - start);
      if (dir * (sp.at(t) - run.truthAt(ArmMoves.ANGLE, t)) < 3.0) return false;
    }
    return long_ > 0;
  }

  /** Worst wrong-way excursion (past the goal, or bouncing back) on moves that start before a stall. */
  static Measurement stall(RunContext run) {
    List<Segment> moves = ArmMoves.segments(run, "move");
    Graph g = ArmMoves.angleGraph(run, "Arm moves with a 100 ms main-loop stall just after each starts", moves);
    // a move that never started can't show how the arm rides out a stall: fail loudly, don't pass
    for (int i = 0; i < moves.size(); i++) {
      if (run.hasMark("started:" + i + ":timeout")) {
        Segment s = moves.get(i);
        return Measurement.of(Double.POSITIVE_INFINITY)
            .graph(g)
            .window(s.startS(), Math.min(s.endS(), s.startS() + 1.0))
            .note("the arm didn't start moving within 1 s of the button press (move " + i + ")");
      }
    }
    double[] w = ArmMoves.wrongWay(run, moves);
    Measurement m = Measurement.of(moves.isEmpty() ? Double.POSITIVE_INFINITY : w[0]).graph(g);
    if (w[1] >= 0) {
      Segment s = moves.get((int) w[1]);
      m.window(s.startS(), Math.min(s.endS(), s.startS() + 1.0));
    }
    if (w[0] > 10) m.pattern("loop-on-rio");
    return m;
  }
}
