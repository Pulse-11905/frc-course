package frccourse.grader.run;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Host-stall detection for real-time runs (pure, unit-tested in {@code HostStallsTest}).
 *
 * <p>GitHub's standard runners sometimes pause the whole machine for 100–350 ms, for reasons that
 * have nothing to do with the student's code. A real-time run that paused mid-check measured the
 * pause, not the code, so the grader discards it and runs the scenario again ({@code
 * GradeMain}). Two clocks are watched, both in wall time:
 *
 * <ul>
 *   <li><b>the world's physics thread</b> (1 kHz, max priority, apart from the robot): a tick that
 *       comes more than {@link #THRESHOLD_MS} after it was due means the process didn't run: a
 *       host stall. Nothing the robot code does on its own thread stops this one, so a slow or
 *       blocking robot loop is never mistaken for a host stall (it stays the student's ✗);
 *   <li><b>Phoenix's own simulator</b> (its device firmware and CAN frame threads, {@link
 *       PhoenixWatch}): a stretch in which a Talon doesn't do what the robot last commanded it
 *       (the device disabled, neutral, or its open-loop output frozen away from the command) for
 *       more than {@link #THRESHOLD_MS} over a robot loop, while the robot is enabled and no fault
 *       was injected on that motor, means the simulator's threads didn't run: a host stall too
 *       (seen on GitHub with no robot-loop overrun and no lost physics time);
 *   <li><b>the robot loop</b> (20 ms, timed at the top of every {@code robotPeriodic} by the
 *       grader's {@code CourseHooks.loopHook}): recorded alongside, as the detail of what the
 *       pause did to the robot. A loop gap alone never discards a run.
 * </ul>
 *
 * A gap is <b>explained</b> (never a host stall) when it overlaps a loop the robot's own code held
 * (its user-code time over 40 ms and 60 % of the loop, {@code ScenarioMain.robotBusy}: on GitHub,
 * 5.1's planted per-loop configuration applies stalled the world's physics thread too, behind
 * Phoenix), or a stall the scenario injected
 * on purpose ({@code DsScript.stallOnce/stallEvery}, marked by the grader's loop hook around its
 * sleep), or, for the robot loop and Phoenix, when it starts within {@link #LOOP_WARMUP_S} after an
 * enable (the first enabled loop is slow by nature, spike pitfall 6; devices see the enable late).
 *
 * <p>Times are seconds since the first enable; a check's graded window is its {@code
 * Measurement.graded(from, to)} if the metric set one, else the whole enabled run.
 */
public final class HostStalls {
  private HostStalls() {}

  /** A gap counts as a stall when it is this much longer than the thread's period. */
  public static final double THRESHOLD_MS = 60;

  public static final double PHYSICS_PERIOD_MS = 1;
  public static final double LOOP_PERIOD_MS = 20;
  /** Robot-loop gaps starting this soon after an enable are the first loop's warm-up. */
  public static final double LOOP_WARMUP_S = 0.5;
  /** At most this many stalls are listed per run. */
  public static final int MAX_LISTED = 10;

  public enum Source {
    PHYSICS,
    LOOP,
    /** A Talon not doing what the robot commanded (PhoenixWatch); a command arrives within a loop. */
    PHOENIX;

    double periodMs() {
      return this == PHYSICS ? PHYSICS_PERIOD_MS : LOOP_PERIOD_MS;
    }
  }

  /** A wall-clock gap between two ticks (or loops) of one thread; {@code detail} says what (Phoenix). */
  public record Gap(Source source, double fromS, double toS, String detail) {
    public Gap(Source source, double fromS, double toS) {
      this(source, fromS, toS, null);
    }

    public double ms() {
      return (toS - fromS) * 1000;
    }

    public boolean overThreshold() {
      return ms() > source.periodMs() + THRESHOLD_MS;
    }

    boolean overlaps(double a, double b) {
      return fromS < b && toS > a;
    }
  }

  /** A window the scenario stalled the robot loop on purpose. */
  public record Window(double fromS, double toS) {}

  /**
   * What one window of a run saw, over the unexplained gaps that overlap it: the worst physics gap
   * and how many were over the threshold, the same for Phoenix (any of either = a host stall) and
   * for the robot loop (detail only), and the stalls themselves (at most {@link #MAX_LISTED}).
   */
  public record Stats(double worstGapMs, int gapsOver, double loopWorstGapMs, int loopGapsOver,
      double phoenixWorstGapMs, int phoenixGapsOver, List<Gap> stalls) {
    public Stats(double worstGapMs, int gapsOver, double loopWorstGapMs, int loopGapsOver, List<Gap> stalls) {
      this(worstGapMs, gapsOver, loopWorstGapMs, loopGapsOver, 0, 0, stalls);
    }

    public boolean hostStall() {
      return gapsOver > 0 || phoenixGapsOver > 0;
    }

    /** For run.json (rounded to 0.1 ms). */
    public Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("hostStall", hostStall());
      m.put("worstGapMs", r1(worstGapMs));
      m.put("gapsOver", gapsOver);
      m.put("loopWorstGapMs", r1(loopWorstGapMs));
      m.put("loopGapsOver", loopGapsOver);
      m.put("phoenixWorstGapMs", r1(phoenixWorstGapMs));
      m.put("phoenixGapsOver", phoenixGapsOver);
      m.put("stalls", stalls.stream().map(g -> {
        List<Object> one = new ArrayList<>(List.of(r3(g.fromS()), r1(g.ms()), g.source().name().toLowerCase()));
        if (g.detail() != null) one.add(g.detail());
        return one;
      }).toList());
      return m;
    }
  }

  /** One run's gaps, injected stalls and enables. */
  public static final class Run {
    private final List<Gap> physics;
    private final List<Gap> loop;
    private final List<Gap> phoenix;
    private final List<Window> injected;
    private final List<Double> enablesS;
    private List<Window> robotBusy = List.of();

    /**
     * Windows in which the robot loop was late because of the robot's own code (ScenarioMain
     * .robotBusy): a Talon that stops following its request there is explained.
     */
    public Run withRobotBusy(List<Window> busy) {
      robotBusy = List.copyOf(busy);
      return this;
    }

    public Run(List<Gap> physics, List<Gap> loop, List<Window> injected, List<Double> enablesS) {
      this(physics, loop, List.of(), injected, enablesS);
    }

    public Run(List<Gap> physics, List<Gap> loop, List<Gap> phoenix, List<Window> injected, List<Double> enablesS) {
      this.physics = List.copyOf(physics);
      this.loop = List.copyOf(loop);
      this.phoenix = List.copyOf(phoenix);
      this.injected = List.copyOf(injected);
      this.enablesS = List.copyOf(enablesS);
    }

    /** Explained: overlaps an injected stall, or (robot loop) is the warm-up right after an enable. */
    public boolean explained(Gap g) {
      for (Window w : injected) if (g.overlaps(w.fromS(), w.toS())) return true;
      // the robot's own code held the loop (a configuration applied every loop, 5.1): Phoenix
      // calls the world's physics thread makes can wait behind it, and a Talon can time out:
      // both are the code's doing
      for (Window w : robotBusy) if (g.overlaps(w.fromS(), w.toS())) return true;
      if (g.source() != Source.PHYSICS) {
        for (double e : enablesS) if (g.fromS() >= e - 1e-9 && g.fromS() < e + LOOP_WARMUP_S) return true;
      }
      return false;
    }

    /** The unexplained gaps that overlap {@code [fromS, toS]}. */
    public Stats stats(double fromS, double toS) {
      double worst = 0, loopWorst = 0;
      int over = 0, loopOver = 0;
      List<Gap> stalls = new ArrayList<>();
      for (Gap g : physics) {
        if (!g.overlaps(fromS, toS) || explained(g)) continue;
        worst = Math.max(worst, g.ms());
        if (g.overThreshold()) {
          over++;
          if (stalls.size() < MAX_LISTED) stalls.add(g);
        }
      }
      for (Gap g : loop) {
        if (!g.overlaps(fromS, toS) || explained(g)) continue;
        loopWorst = Math.max(loopWorst, g.ms());
        if (g.overThreshold()) loopOver++;
      }
      double phWorst = 0;
      int phOver = 0;
      for (Gap g : phoenix) {
        if (!g.overlaps(fromS, toS) || explained(g)) continue;
        phWorst = Math.max(phWorst, g.ms());
        if (g.overThreshold()) {
          phOver++;
          if (stalls.size() < MAX_LISTED) stalls.add(g);
        }
      }
      return new Stats(worst, over, loopWorst, loopOver, phWorst, phOver, stalls);
    }

    public List<Window> injected() {
      return injected;
    }
  }

  static double r1(double x) {
    return Math.round(x * 10) / 10.0;
  }

  static double r3(double x) {
    return Math.round(x * 1000) / 1000.0;
  }
}
