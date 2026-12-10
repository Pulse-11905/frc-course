package frccourse.scenarios.ch1_2;

import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.Metrics;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Variation;
import frccourse.grader.api.Xbox;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The arm's target angles, their buttons (chapter 1.2's {@code MechanismBindings}), move and hold
 * scripts, and the measurements on them. Chapter 1.2 grades with these; later chapters (1.3's "sim
 * behavior unchanged", the Pro chapter's tracking) reuse them.
 *
 * <p>Scripts mark every move as {@code move:<i>:<targetDeg>} and every hold as {@code
 * hold:<i>:<targetDeg>} at the moment the button goes down; a move or hold lasts until the next
 * one's mark (or {@code end}).
 */
public final class ArmMoves {
  private ArmMoves() {}

  public static final String ANGLE = "Arm/AngleDegrees";

  /** A target angle and the driver button that sends the arm there. */
  public record Target(String name, int button, double deg) {
    public String label() {
      return String.format(Locale.ROOT, "%s %.0f°", name, deg);
    }
  }

  public static final Target DEPLOY = new Target("A", Xbox.A, -5.0);
  public static final Target STOW = new Target("Y", Xbox.Y, 105.0);
  public static final Target HOLD = new Target("B", Xbox.B, 45.0);
  public static final Target LOW = new Target("X", Xbox.X, 20.0);
  public static final Target HIGH = new Target("LB", Xbox.LEFT_BUMPER, 75.0);

  public static final Target[] GOTO = {HOLD, LOW, HIGH};

  public static final Target[] ALL = {DEPLOY, STOW, HOLD, LOW, HIGH};

  /**
   * From chapter 1.3 on, ArmAutoStow stows an arm left deployed for 2 s: move sets that must not
   * trigger it leave "deploy" out.
   */
  public static final Target[] NO_DEPLOY = {STOW, HOLD, LOW, HIGH};

  /** A move or hold: its target, and when it starts and ends (seconds since enable). */
  public record Segment(int index, double target, double startS, double endS) {}

  // ------------------------------------------------------------------ scripts

  /**
   * {@code nominal} in the public set; in the hidden set {@code n} targets drawn from {@code from}
   * (never the same one twice in a row, never the arm's boot position first), described as "moves:
   * B 45°, X 20°, ...".
   */
  public static List<Target> sequence(Variation v, List<Target> nominal, Target[] from, int n, String what) {
    if (!v.hidden()) return nominal;
    List<Target> seq = new ArrayList<>();
    Target last = STOW;
    while (seq.size() < n) {
      Target t = from[v.random().nextInt(from.length)];
      if (t == last) continue;
      seq.add(t);
      last = t;
    }
    v.note(what + ": " + String.join(", ", seq.stream().map(Target::label).toList()));
    return seq;
  }

  /** Press each target's button in turn, {@code eachS} apart, marking {@code <kind>:<i>:<deg>}. */
  public static DsScript run(DsScript ds, String kind, List<Target> seq, double eachS) {
    for (int i = 0; i < seq.size(); i++) {
      Target t = seq.get(i);
      ds.mark(kind + ":" + i + ":" + t.deg()).press(t.button()).waitS(eachS - 0.1);
    }
    return ds.mark("end");
  }

  /** The marked segments of one kind ("move" or "hold"), in order. */
  public static List<Segment> segments(RunContext run, String kind) {
    List<String> names = new ArrayList<>();
    List<Double> times = new ArrayList<>();
    run.marks().forEach((k, s) -> {
      if (k.startsWith(kind + ":") || k.equals("end")) {
        names.add(k);
        times.add(s);
      }
    });
    List<Segment> out = new ArrayList<>();
    for (int i = 0; i < names.size(); i++) {
      String[] p = names.get(i).split(":");
      if (p.length != 3) continue;
      double end = i + 1 < times.size() ? times.get(i + 1) : run.endS();
      out.add(new Segment(Integer.parseInt(p[1]), Double.parseDouble(p[2]), times.get(i), end));
    }
    return out;
  }

  // ------------------------------------------------------------------ measurements

  /** Truth angle, the robot's reading, the goals and (if logged) the Talon's profile setpoint. */
  public static Graph angleGraph(RunContext run, String title, List<Segment> segs) {
    double to = segs.isEmpty() ? run.endS() : segs.get(segs.size() - 1).endS();
    Graph g = new Graph(title, "angle (deg)").add(run.truth(ANGLE, 0, to, 0.005), Graph.Style.TRUTH);
    TimeSeries measured = run.logged("Arm/PositionDegrees");
    if (measured != null) g.add(measured.window(0, to), Graph.Style.MEASURED);
    TimeSeries sp = run.logged("Arm/SetpointDegrees");
    if (sp != null) g.add(sp.window(0, to), Graph.Style.OTHER);
    g.add(goals(segs), Graph.Style.SETPOINT);
    return g;
  }

  /** The goal angles as a step series. */
  public static TimeSeries goals(List<Segment> segs) {
    List<Double> t = new ArrayList<>(), v = new ArrayList<>();
    for (Segment s : segs) {
      t.add(s.startS());
      v.add(s.target());
      t.add(s.endS() - 1e-3);
      v.add(s.target());
    }
    double[] tt = new double[t.size()], vv = new double[v.size()];
    for (int i = 0; i < tt.length; i++) {
      tt[i] = t.get(i);
      vv[i] = v.get(i);
    }
    return new TimeSeries("goal (button pressed)", tt, vv);
  }

  /**
   * Overshoot past the goal, worst over the moves: how far the arm went beyond the target in the
   * direction it was moving, beyond where it finally rests (a steady sag below a goal is the hold
   * check's business, not overshoot). Moves shorter than 2° are skipped.
   * Returns {value, worst segment index}.
   */
  public static double[] overshoot(RunContext run, List<Segment> segs) {
    double worst = 0;
    int at = -1;
    for (int i = 0; i < segs.size(); i++) {
      Segment s = segs.get(i);
      double start = run.truthAt(ANGLE, s.startS());
      double dir = Math.signum(s.target() - start);
      if (Math.abs(s.target() - start) < 2) continue;
      TimeSeries a = run.truth(ANGLE, s.startS(), s.endS(), 0.001);
      double o = 0;
      for (double x : a.v()) o = Math.max(o, dir * (x - s.target()));
      o = Math.max(0, o - Math.max(0, dir * (settledAt(run, s) - s.target())));
      if (o > worst || at < 0) {
        worst = o;
        at = i;
      }
    }
    return new double[] {worst, at};
  }

  /** Where the arm rests at the end of a segment (mean of its last 0.2 s). */
  static double settledAt(RunContext run, Segment s) {
    return run.truth(ANGLE, s.endS() - 0.2, s.endS(), 0.005).mean();
  }

  /**
   * The worst "wrong way" excursion over the moves: past the goal (overshoot), or back towards
   * where the move started after having made progress (a bounce), beyond where it finally rests.
   * Returns {value, worst index}.
   */
  public static double[] wrongWay(RunContext run, List<Segment> segs) {
    double worst = 0;
    int at = -1;
    for (int i = 0; i < segs.size(); i++) {
      Segment s = segs.get(i);
      double start = run.truthAt(ANGLE, s.startS());
      double dir = Math.signum(s.target() - start);
      if (Math.abs(s.target() - start) < 2) continue;
      TimeSeries a = run.truth(ANGLE, s.startS(), s.endS(), 0.001);
      double best = 0, w = 0;
      for (double x : a.v()) {
        double progress = dir * (x - start);
        best = Math.max(best, progress);
        w = Math.max(w, best - progress);
        w = Math.max(w, dir * (x - s.target()));
      }
      w = Math.max(0, w - Math.max(0, dir * (settledAt(run, s) - s.target())));
      if (w > worst || at < 0) {
        worst = w;
        at = i;
      }
    }
    return new double[] {worst, at};
  }

  /**
   * Settle time: from the button press until the arm stays within {@code tolDeg} of the goal, worst
   * over the moves. A move that never settles counts its whole length. Returns {value, index,
   * settled (1/0)}.
   */
  public static double[] settle(RunContext run, List<Segment> segs, double tolDeg) {
    double worst = 0;
    int at = 0;
    boolean allSettled = true;
    for (int i = 0; i < segs.size(); i++) {
      Segment s = segs.get(i);
      TimeSeries a = run.truth(ANGLE, s.startS(), s.endS(), 0.002);
      double last = s.startS();
      for (int k = 0; k < a.t().length; k++) {
        if (Math.abs(a.v()[k] - s.target()) > tolDeg) last = a.t()[k];
      }
      boolean settled = a.t().length > 0 && last < a.t()[a.t().length - 1];
      double st = settled ? last - s.startS() : s.endS() - s.startS();
      allSettled &= settled;
      if (st > worst) {
        worst = st;
        at = i;
      }
    }
    return new double[] {worst, at, allSettled ? 1 : 0};
  }

  /**
   * Tracking error: the true angle against the profile setpoint the robot logs ({@code
   * Arm/SetpointDegrees}, the Talon's closed-loop reference), worst over the moves while the arm
   * is on its way (press + 0.1 s until it settles), allowing ±20 ms for the 20 ms log sampling.
   * Returns {value, time} or null when the setpoint isn't logged.
   */
  public static double[] tracking(RunContext run, List<Segment> segs, double tolDeg) {
    return tracking(run, segs, tolDeg, run.logged("Arm/SetpointDegrees"));
  }

  /**
   * {@link #tracking(RunContext, List, double)} against a given setpoint series. From chapter 1.5
   * on the course passes {@code run.loggedChanges("Arm/SetpointDegrees")}: only the values the
   * robot really received, so a loop that re-read a stale setpoint isn't counted as tracking error.
   */
  public static double[] tracking(RunContext run, List<Segment> segs, double tolDeg, TimeSeries sp) {
    return tracking(run, segs, tolDeg, sp, 0.02);
  }

  /**
   * As above, allowing the setpoint sample to be up to {@code maxLagS} late. A setpoint signal
   * updated at the loop's own rate (50 Hz) drifts in phase against the loop, so a sample can be
   * two frames old: chapter 1.5 and M1 allow 0.04 s. An offset (the arm below its profile) still
   * shows, near the end of every move where the setpoint slows down.
   */
  public static double[] tracking(
      RunContext run, List<Segment> segs, double tolDeg, TimeSeries sp, double maxLagS) {
    if (sp == null) return null;
    double worst = 0, at = 0;
    for (Segment s : segs) {
      List<Segment> one = List.of(s);
      double[] st = settle(run, one, tolDeg);
      double to = s.startS() + Math.max(0.3, st[0]);
      double[] e = Metrics.maxLaggedError(run, sp, ANGLE, maxLagS, s.startS() + 0.1, to);
      if (e[0] > worst) {
        worst = e[0];
        at = e[1];
      }
    }
    return new double[] {worst, at};
  }

  /** Mean signed error (true − goal) over the last {@code lastS} of each hold. */
  public static double[] holdErrors(RunContext run, List<Segment> holds, double lastS) {
    double[] e = new double[holds.size()];
    for (int i = 0; i < e.length; i++) {
      Segment h = holds.get(i);
      TimeSeries a = run.truth(ANGLE, h.endS() - lastS, h.endS(), 0.005);
      e[i] = a.map("e", x -> x - h.target()).mean();
    }
    return e;
  }
}
