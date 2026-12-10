package frccourse.scenarios.m2;

import static frccourse.scenarios.ch2_1.Phase2.*;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.Xbox;
import frccourse.grader.log.WpilogData;
import frccourse.world.Fault;
import frccourse.world.WorldEvent;
import frccourse.world.pieces.GamePieces;
import java.util.ArrayList;
import java.util.List;

/**
 * Milestone M2 (intake, hold, shoot), <b>stepped</b>, with every Phase 2 world feature on: game
 * pieces, the noisy sensor (2.2), drops and jams (2.3), collisions (2.4). One button (the
 * operator's left stick click) runs the student's whole cycle; the {@code selftest} scenario runs
 * it four times:
 *
 * <ol>
 *   <li>{@code clean}: the operator selects the low shot (the selector boots on high), a ball is in
 *       reach: the cycle must score it at the low goal;
 *   <li>{@code cancel}: no ball in reach, so the intake keeps waiting; once the roller turns, the
 *       same button again: the cycle must stop;
 *   <li>{@code drop}: the ball falls out just after the arm comes back up with it (during the
 *       stow, the hold or the start of the shot): nothing may spin up or feed for it;
 *   <li>{@code jam}: the ball wedges in the indexer as soon as it's in: the feed must give up and
 *       the shooter stop.
 * </ol>
 *
 * Checks, one per part (each also counts a collision in its part as a whole second; a collision in
 * the clean part scores the cycle 0):
 *
 * <ul>
 *   <li>M2.1-cycle: balls the clean cycle scored at the selected (low) goal.
 *   <li>M2.1-cancel: seconds the roller turns from 0.3 s after the second click on.
 *   <li>M2.1-drop: seconds the shooter draws current or the indexer turns with no ball in the robot,
 *       from {@value #DROP_GRACE_S} s after the drop (the sensor's debounce).
 *   <li>M2.1-jam: seconds the indexer pushes or the shooter draws current, from {@value
 *       #JAM_ALLOWANCE_S} s after the first push on the jammed ball.
 * </ul>
 *
 * Robot mode ({@code -Pset=robot}, the optional "Robot run" issue): the same four from the robot's
 * own log, with no truth: the commanded volts, the given indexer's raw ball sensor (debounced here)
 * and {@code Shooter/GoalRpm} stand in for it (see {@link #robotLoops}). Hidden variations: when
 * the cancel comes and when the ball drops.
 */
public final class Scenarios implements ChapterScenarios {
  static final double NOISE_STD_M = 0.01;
  static final double FLICKER = 0.05;

  /** The roller may run on this long after the second click (the next loop, plus its brake). */
  static final double CANCEL_GRACE_S = 0.3;
  /** The robot can't know the ball fell out before its sensor's debounce: not counted (s). */
  static final double DROP_GRACE_S = 0.3;
  /** After a shot the feed and the flywheel may run on briefly: not counted. */
  static final double AFTER_SHOT_GRACE_S = 0.5;
  /** A jammed ball may be pushed (and the flywheel held) this long before the shot gives up. */
  static final double JAM_ALLOWANCE_S = 1.5;
  /** "Working" thresholds on the world's truth. */
  static final double SHOOTER_ON_AMPS = 3.0;

  static final double INDEXER_ON_RPS = 2.0;
  static final double INDEXER_PUSH_AMPS = 2.0;
  static final double ROLLER_ON_RPS = 1.0;
  static final String INDEXER_AMPS = "Indexer/CurrentAmps";

  /** The operator's left stick click: milestone 2's cycle (a second click cancels it). */
  static DsScript cycle(DsScript ds) {
    return op(ds, Xbox.LEFT_STICK);
  }

  /**
   * Enable, deploy the arm (driver A), home the elevator (operator X) and wait until it's down and
   * has had time to call itself homed, then ask the superstructure for STOW (driver X) and wait
   * until the arm is up: mark "ready". (Like Phase2.startSafe, but waiting on the world instead of
   * fixed times: with collisions on, the carriage boots resting on the stowed arm at 0.25 m, and
   * homing from there takes longer than a second.)
   */
  static DsScript startHomed(DsScript ds) {
    ds.enable().waitS(0.5).press(Xbox.A);
    ds.waitUntil("arm down", w -> w.arm().angleDeg() < 0, 3.0).waitS(0.2);
    op(ds, Xbox.X);
    ds.waitUntil("carriage on its bottom stop", w -> w.elevator().heightM() < 0.005, 5.0).waitS(0.6);
    ds.press(Xbox.X);
    ds.waitUntil("stowed", w -> w.arm().angleDeg() > 100, 5.0).waitS(0.5);
    return ds.mark("ready");
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "selftest",
        (s, v) -> {
          double cancelAfter =
              v.uniform(0.2, 0.05, 0.5, "cancelled %.2f s after the roller started");
          double dropAfter = v.uniform(0.3, 0.1, 0.6, "dropped %.2f s after the arm came back up");
          s.stepped()
              .timeoutS(180)
              .world(w -> w.collisions(true).noisySensor(NOISE_STD_M, FLICKER).piecesAvailable(1))
              .script(
                  ds -> {
                    startHomed(ds);
                    // 1. clean: the low shot selected after boot, one ball in reach
                    select(ds, false).waitS(0.3).mark("clean");
                    cycle(ds);
                    ds.waitUntil("the clean shot", w -> w.pieces().shots() >= 1, 15.0)
                        .waitS(3.0)
                        .mark("cancel-start");
                    // 2. cancel: nothing in reach, so the intake waits; click again once it runs
                    cycle(ds);
                    ds.waitUntil(
                            "the roller turns",
                            w -> w.intakeRoller().velocityRps() > GamePieces.INTAKE_MIN_RPS,
                            5.0)
                        .waitS(cancelAfter)
                        .mark("cancel");
                    cycle(ds);
                    ds.waitS(2.5).mark("cancel-end").press(Xbox.X).waitS(3.0);
                    // 3. drop: one ball; it falls out once the arm is back up with it
                    ds.world("one ball in reach", w -> w.pieces().setAvailable(1)).mark("drop-start");
                    cycle(ds);
                    ds.waitUntil("held", w -> w.pieces().state() == GamePieces.State.HELD, 8.0)
                        .waitUntil("the arm back up", w -> w.arm().angleDeg() > 60, 5.0)
                        .waitS(dropAfter)
                        .fault(new Fault.PieceDrop())
                        .mark("drop")
                        .waitS(5.0)
                        .mark("jam-start");
                    // 4. jam: one ball; it wedges in the indexer as soon as it's in
                    ds.world("one ball in reach", w -> w.pieces().setAvailable(1));
                    cycle(ds);
                    ds.waitUntil("held again", w -> w.pieces().state() == GamePieces.State.HELD, 8.0)
                        .fault(new Fault.PieceJam())
                        .mark("jam")
                        .waitS(9.0)
                        .mark("end");
                  });
        });

    c.metric("M2.1-cycle", Scenarios::cycleScores);
    c.metric("M2.1-cancel", Scenarios::cancel);
    c.metric("M2.1-drop", Scenarios::drop);
    c.metric("M2.1-jam", Scenarios::jam);

    c.robotLog("M2.1-cycle", Scenarios::robotCycle);
    c.robotLog("M2.1-cancel", Scenarios::robotCancel);
    c.robotLog("M2.1-drop", Scenarios::robotDrop);
    c.robotLog("M2.1-jam", Scenarios::robotJam);
  }

  // ---------------------------------------------------------------- sim (truth)

  static List<WorldEvent> between(List<WorldEvent> events, RunContext run, double from, double to) {
    return events.stream()
        .filter(e -> run.toS(e.timeUs()) >= from && run.toS(e.timeUs()) < to)
        .toList();
  }

  /** Collisions in [from, to): the measurement gets one second each, the window and the pattern. */
  static Measurement withCollisions(Measurement m, RunContext run, double from, double to, double value) {
    List<WorldEvent> hits = between(run.events("collision"), run, from, to);
    if (hits.isEmpty()) return m;
    double t = run.toS(hits.get(0).timeUs());
    return Measurement.of(value + hits.size())
        .graph(m.graph())
        .window(t - 1.0, t + 0.5)
        .note("collision: " + hits.get(0).detail())
        .pattern("collides");
  }

  static Measurement cycleScores(RunContext run) {
    double from = run.markS("clean"), to = run.markS("cancel-start");
    Graph g = cycleGraph(run, "The clean cycle (low shot selected)", from - 0.5, to);
    List<WorldEvent> shots = between(run.events("shot"), run, from, to);
    long low = shots.stream().filter(e -> e.value() == 1 && e.detail().startsWith("low")).count();
    Measurement m = Measurement.of(low).graph(g).window(from, to);
    if (!between(run.events("collision"), run, from, to).isEmpty()) {
      WorldEvent hit = between(run.events("collision"), run, from, to).get(0);
      double t = run.toS(hit.timeUs());
      return Measurement.of(0).graph(g).window(t - 1.0, t + 0.5).note("collision: " + hit.detail()).pattern("collides");
    }
    if (low >= 1) return m;
    if (shots.isEmpty()) return m.pattern("no-shot").note("no shot in the clean cycle");
    WorldEvent first = shots.get(0);
    double t = run.toS(first.timeUs());
    m.window(t - 2.0, t + 0.5).note("shot: " + first.detail());
    return first.value() == 1 ? m.pattern("wrong-goal") : m.pattern("missed");
  }

  static Measurement cancel(RunContext run) {
    double start = run.markS("cancel-start"), at = run.markS("cancel"), end = run.markS("cancel-end");
    Graph g = cycleGraph(run, "Cancelled mid-intake: the second click", start, end + 1.0);
    if (run.hasMark("the roller turns:timeout")) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .window(start, end)
          .note("the roller never ran after the click, so there was nothing to cancel")
          .pattern("no-intake");
    }
    double on = 0, first = Double.NaN, last = Double.NaN;
    for (double t = at + CANCEL_GRACE_S; t <= end + 1e-9; t += 0.01) {
      if (Math.abs(run.truthAt(ROLLER, t)) > ROLLER_ON_RPS) {
        on += 0.01;
        if (Double.isNaN(first)) first = t;
        last = t;
      }
    }
    Measurement m = Measurement.of(on).graph(g).window(at - 0.3, Double.isNaN(last) ? at + 1.0 : last + 0.3);
    if (on > 0) m.note("the roller kept turning after the second click").pattern("not-cancelled");
    return withCollisions(m, run, start, end, on);
  }

  /** Seconds in [from, to] the shooter or the indexer works with no ball in the robot. */
  static double[] airTime(RunContext run, double from, double to) {
    List<Double> shotTimes = new ArrayList<>();
    for (WorldEvent e : between(run.events("shot"), run, from, to)) shotTimes.add(run.toS(e.timeUs()));
    double air = 0, first = Double.NaN, last = Double.NaN;
    for (double t = from; t <= to + 1e-9; t += 0.01) {
      if (run.truthAt(PIECE, t) != 0) continue;
      boolean grace = false;
      for (double s : shotTimes) if (t >= s && t <= s + AFTER_SHOT_GRACE_S) grace = true;
      if (grace) continue;
      if (run.truthAt(SHOOTER_AMPS, t) > SHOOTER_ON_AMPS || run.truthAt(INDEXER, t) > INDEXER_ON_RPS) {
        air += 0.01;
        if (Double.isNaN(first)) first = t;
        last = t;
      }
    }
    return new double[] {air, first, last};
  }

  static Measurement drop(RunContext run) {
    double start = run.markS("drop-start"), at = run.markS("drop"), end = run.markS("jam-start");
    Graph g = cycleGraph(run, "The ball drops after the intake", start, end);
    if (between(run.events("drop"), run, start, end).isEmpty()) {
      Measurement m = Measurement.of(Double.POSITIVE_INFINITY).graph(g).window(start, end);
      if (run.hasMark("held:timeout")) {
        return m.note("the ball was never held, so it couldn't be dropped").pattern("no-intake");
      }
      return m.note("the arm never came back up with the ball, so the drop never came").pattern("no-stow");
    }
    double[] a = airTime(run, at + DROP_GRACE_S, end);
    Measurement m = Measurement.of(a[0]).graph(g);
    if (a[0] > 0) {
      m.window(a[1] - 0.5, a[2] + 0.3).note("the shooter or the indexer worked with no ball").pattern("acts-without-ball");
    } else {
      m.window(at - 0.5, at + 2.0);
    }
    return withCollisions(m, run, start, end, a[0]);
  }

  static Measurement jam(RunContext run) {
    double start = run.markS("jam-start"), at = run.markS("jam"), end = run.markS("end");
    Graph g =
        cycleGraph(run, "The ball jams in the indexer", start, end)
            .add(run.truth(INDEXER_AMPS, start, end, 0.01).map("indexer current / 40 A", x -> Math.abs(x) / 40.0), Graph.Style.OTHER);
    if (run.hasMark("held again:timeout")) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .window(start, end)
          .note("the ball was never held, so it couldn't jam")
          .pattern("no-intake");
    }
    double push = firstTime(at, end, t -> Math.abs(run.truthAt(INDEXER_AMPS, t)) > INDEXER_PUSH_AMPS);
    if (Double.isNaN(push)) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .window(at, end)
          .note("the cycle never fed the jammed ball: did it get to the shot?")
          .pattern("never-fed");
    }
    double busy = 0, first = Double.NaN, last = Double.NaN;
    for (double t = push + JAM_ALLOWANCE_S; t <= end + 1e-9; t += 0.01) {
      if (Math.abs(run.truthAt(INDEXER_AMPS, t)) > INDEXER_PUSH_AMPS || run.truthAt(SHOOTER_AMPS, t) > SHOOTER_ON_AMPS) {
        busy += 0.01;
        if (Double.isNaN(first)) first = t;
        last = t;
      }
    }
    Measurement m = Measurement.of(busy).graph(g);
    if (busy > 0) {
      m.window(push - 0.3, last + 0.3).note("still pushing the jammed ball or spinning the flywheel").pattern("keeps-feeding");
    } else {
      m.window(push - 0.5, push + JAM_ALLOWANCE_S + 0.5);
    }
    return withCollisions(m, run, start, end, busy);
  }

  // ---------------------------------------------------------------- robot mode (own log, no truth)

  /** One robot loop, from the robot's own log. */
  record Loop(long t, boolean cycle, boolean click, double rollerVolts, boolean feeding, double goalRpm, boolean ball) {}

  /** The operator's left stick in AdvantageKit's {@code ButtonValues} (button 9 = bit 8). */
  static final long LEFT_STICK_BIT = 1L << (Xbox.LEFT_STICK - 1);
  /** The indexer counts as feeding above these: a stalled (jammed) motor is current-limited. */
  static final double FEED_VOLTS = 1.0;

  static final double FEED_STALL_AMPS = 5.0;

  /** The robot's ball sensor must agree with itself this long (s): the same as the tracker's. */
  static final double ROBOT_DEBOUNCE_S = 0.1;

  static WpilogData.Series series(WpilogData log, String... keys) {
    for (String k : keys) {
      String n = log.resolve(k);
      if (n != null) return log.get(n);
    }
    return null;
  }

  static double at(WpilogData.Series s, long t) {
    if (s == null) return 0.0;
    double v = s.at(t);
    return Double.isNaN(v) ? 0.0 : v;
  }

  /**
   * Every loop: {@code Commands/Cycle} (2.1's timeline), the operator's left stick click (the
   * driver station's logged buttons), the roller's applied volts and whether the indexer is feeding
   * (applied volts, or the stator current of a stalled feed: their MotorIO inputs), {@code
   * Shooter/GoalRpm} (2.5) and the given indexer's raw ball sensor {@code Indexer/HasPiece},
   * debounced on both edges like the tracker's.
   */
  static List<Loop> robotLoops(WpilogData log) {
    WpilogData.Series cycle = series(log, "Commands/Cycle");
    WpilogData.Series roller = series(log, "IntakeRoller/AppliedVolts", "IntakeRoller/appliedVolts");
    WpilogData.Series indexer = series(log, "Indexer/AppliedVolts", "Indexer/appliedVolts");
    WpilogData.Series indexerAmps = series(log, "Indexer/StatorCurrentAmps", "Indexer/statorCurrentAmps");
    WpilogData.Series buttons = series(log, "DriverStation/Joystick1/ButtonValues");
    WpilogData.Series goal = series(log, "Shooter/GoalRpm");
    WpilogData.Series ball = series(log, "Indexer/HasPiece");
    List<Loop> out = new ArrayList<>();
    boolean stable = false, raw = false;
    long since = Long.MIN_VALUE;
    for (long t : log.loopTimes()) {
      boolean now = at(ball, t) > 0.5;
      if (now != raw) {
        raw = now;
        since = t;
      }
      if (raw != stable && t - since >= (long) (ROBOT_DEBOUNCE_S * 1e6)) stable = raw;
      boolean click = (((long) at(buttons, t)) & LEFT_STICK_BIT) != 0;
      boolean feeding = at(indexer, t) > FEED_VOLTS || at(indexerAmps, t) > FEED_STALL_AMPS;
      out.add(new Loop(t, at(cycle, t) > 0.5, click, at(roller, t), feeding, at(goal, t), stable));
    }
    return out;
  }

  static double dtS(List<Loop> loops, int i) {
    return i + 1 < loops.size() ? Math.min(0.1, (loops.get(i + 1).t() - loops.get(i).t()) / 1e6) : 0.02;
  }

  /** True if the indexer fed forward in the {@code backS} seconds up to loop i. */
  static boolean fedRecently(List<Loop> loops, int i, double backS) {
    for (int j = i; j >= 0 && loops.get(i).t() - loops.get(j).t() <= backS * 1e6; j--) {
      if (loops.get(j).feeding()) return true;
    }
    return false;
  }

  static Measurement robotCycle(WpilogData log) {
    List<Loop> l = robotLoops(log);
    int shots = 0;
    for (int i = 1; i < l.size(); i++) {
      boolean left = l.get(i - 1).ball() && !l.get(i).ball();
      boolean inCycle = l.get(i).cycle() || l.get(i - 1).cycle();
      if (left && inCycle && fedRecently(l, i, 0.3)) shots++;
    }
    Measurement m = Measurement.of(shots);
    return shots < 1 ? m.pattern("no-shot").note("no ball left the robot through the shooter during Commands/Cycle") : m;
  }

  static Measurement robotCancel(WpilogData log) {
    List<Loop> l = robotLoops(log);
    // the second click: the operator's left stick pressed while the cycle runs its roller
    for (int i = 1; i < l.size(); i++) {
      boolean press = l.get(i).click() && !l.get(i - 1).click();
      if (!(press && l.get(i - 1).cycle() && Math.abs(l.get(i - 1).rollerVolts()) > 1.0)) continue;
      long from = l.get(i).t() + (long) (CANCEL_GRACE_S * 1e6), to = l.get(i).t() + 2_500_000L;
      double on = 0;
      for (int j = i; j < l.size() && l.get(j).t() <= to; j++) {
        if (l.get(j).t() >= from && Math.abs(l.get(j).rollerVolts()) > 1.0) on += dtS(l, j);
      }
      return on > 0 ? Measurement.of(on).pattern("not-cancelled") : Measurement.of(on);
    }
    return Measurement.of(Double.POSITIVE_INFINITY)
        .pattern("not-cancelled")
        .note("no second click of the operator's left stick while the cycle's roller was running");
  }

  static Measurement robotDrop(WpilogData log) {
    List<Loop> l = robotLoops(log);
    double air = 0;
    int drops = 0;
    for (int i = 1; i < l.size(); i++) {
      if (!(l.get(i - 1).ball() && !l.get(i).ball()) || fedRecently(l, i, 0.3)) continue;
      drops++;
      long from = l.get(i).t() + 300_000L, to = l.get(i).t() + 5_000_000L;
      for (int j = i; j < l.size() && l.get(j).t() <= to && !l.get(j).ball(); j++) {
        Loop x = l.get(j);
        if (x.t() >= from && (x.goalRpm() > 0 || x.feeding())) air += dtS(l, j);
      }
    }
    if (drops == 0) {
      return Measurement.of(Double.POSITIVE_INFINITY).pattern("no-intake").note("no dropped ball in the log");
    }
    return air > 0 ? Measurement.of(air).pattern("acts-without-ball") : Measurement.of(air);
  }

  static Measurement robotJam(WpilogData log) {
    List<Loop> l = robotLoops(log);
    for (int i = 0; i < l.size(); i++) {
      if (!(l.get(i).feeding() && l.get(i).ball())) continue;
      int j = i;
      while (j < l.size() && l.get(j).feeding() && l.get(j).ball()) j++;
      long stretch = (j < l.size() ? l.get(j).t() : l.get(l.size() - 1).t()) - l.get(i).t();
      if (stretch < 300_000L) {
        i = j;
        continue;
      }
      long from = l.get(i).t() + (long) (JAM_ALLOWANCE_S * 1e6), to = l.get(i).t() + 8_000_000L;
      double busy = 0;
      for (int k = i; k < l.size() && l.get(k).t() <= to; k++) {
        Loop x = l.get(k);
        if (x.t() >= from && (x.feeding() || x.goalRpm() > 0)) busy += dtS(l, k);
      }
      return busy > 0 ? Measurement.of(busy).pattern("keeps-feeding") : Measurement.of(busy);
    }
    return Measurement.of(Double.POSITIVE_INFINITY)
        .pattern("never-fed")
        .note("no jam in the log: the indexer never pushed a ball that stayed in for 0.3 s");
  }
}
