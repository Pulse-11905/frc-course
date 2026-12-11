package frccourse.scenarios.ch5_3;

import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.StringPublisher;
import org.wpilib.simulation.RoboRioSim;
import frccourse.grader.api.AutoChooser;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.World;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Chapter 5.3 (Event day).
 *
 * <ul>
 *   <li>{@code precheck} (<b>stepped</b>, mostly disabled): the pre-match self-check. The robot boots
 *       un-homed (the first problem), is enabled to home the elevator (chapter 2.4's safe start:
 *       arm down, home, the superstructure's stow) and disabled again, then each
 *       problem is injected for 2 s and cleared: a low battery ({@code RoboRioSim} input voltage)
 *       and "Do nothing" selected as the auto (the dashboard chooser, over NetworkTables). Checks
 *       5.3.1-alerts (problems whose {@code PreMatch/...} flag didn't come up within 2 s, or with
 *       {@code PreMatch/Ready} still true) and 5.3.1-quiet (loops in the all-good windows with a
 *       false alarm or {@code PreMatch/Ready} false). Stepped because it grades logic only: the
 *       self-check reads the elevator's homed flag (the elevator is on {@code MotorIO}; the arm on
 *       2.1's {@code ArmIOMotorIO} in stepped runs), the battery ({@code RobotController}, set
 *       through {@code RoboRioSim} in either mode) and the chooser (NetworkTables), and its
 *       debouncers run on WPILib's clock, which is the simulated one here. No Talon's onboard
 *       behaviour is graded, and the precheck never has an event failure (those are in {@code
 *       match}, which stays real time: the event fixes go into the student's own {@code
 *       ArmIOTalonFX}, which only real time runs).
 *   <li>{@code match} (real time): the pits (enable, 2.4's safe start), the queue (disabled for
 *       a moment: the pre-match check has its say in the log) and a short match: elevator to the
 *       high shot, arm deploy and stow. Checks 5.3.2-elevator (true height at the high shot) and
 *       5.3.2-arm (true angle when deployed and when stowed again). In <b>event mode</b>
 *       ({@code -Pevent}, chapter.yml {@code event.failures}) the world has the failure: {@code
 *       dead-arm-sensor} (the arm's CANcoder stops updating at power-on: it reports the boot angle
 *       forever, so the arm slams onto its deploy stop and never comes back) or {@code
 *       wrong-can-id} (the elevator leader's controller replaced, now ID 33). Since chapter 2.4
 *       the interlock couples the two: a frozen arm reading (always "up") refuses the homing, so
 *       the elevator never moves either; an elevator reading stuck at 0 m (always "low") refuses
 *       the arm's stow. Both failures fail both match checks; the patterns and notes point at the
 *       mechanism and the interlock's {@code Superstructure/RefusedReason}. The student finds it
 *       in the log and pushes a fix within the time box (courseauto.event). The precheck scenario
 *       never has the failure.
 * </ul>
 *
 * Hidden variations: the order of the injected problems, the low battery's voltage, the good
 * battery's voltage; match timing.
 *
 * <p>Not graded here (the simulator can't show it; the mentor reviews it, see the chapter page):
 * a "device connected" check (every simulated device answers on the bus), and the written event
 * checklist.
 */
public final class Scenarios implements ChapterScenarios {
  static final String CHOOSER = AutoChooser.SELECT;
  static final String OPTIONS = AutoChooser.OPTIONS;
  /** Selected only if the chooser offers nothing but "Do nothing" (then it stays "no auto"). */
  static final String GOOD_AUTO = "any auto";
  static final String NO_AUTO = "Do nothing";
  static final double INJECT_S = 2.0;
  static final double SETTLE_S = 1.5;
  static final double QUIET_S = 1.0;

  /** PreMatch flag per injected problem. */
  static final String[][] PROBLEMS = {
    {"homing", "PreMatch/NotHomed"}, {"battery", "PreMatch/LowBattery"}, {"auto", "PreMatch/NoAuto"}
  };

  static final double HIGH_M = 0.60;
  static final double DEPLOYED_DEG = -5.0;
  static final double STOWED_DEG = 105.0;

  /** Event failures (chapter.yml event.failures): the devices they hit. */
  static final int ARM_CANCODER_ID = 22;

  static final int ELEVATOR_LEADER_ID = 31;
  /** The replacement controller's CAN ID in {@code wrong-can-id}. */
  static final int REPLACED_ID = 33;

  private static StringPublisher chooser;

  static void selectAuto(String name) {
    if (chooser == null) chooser = NetworkTableInstance.getDefault().getStringTopic(CHOOSER).publish();
    chooser.set(name);
  }

  /**
   * Select a real auto: the first option the chooser offers that isn't {@link #NO_AUTO} (M3's
   * square test, 3.3's characterization runs, 4.4's autos). The student's own chooser names its
   * routines, so none is hard-coded.
   */
  static void selectGoodAuto() {
    String[] offered = NetworkTableInstance.getDefault().getEntry(OPTIONS).getStringArray(new String[0]);
    String pick = GOOD_AUTO;
    for (String o : offered) {
      if (!o.equals(NO_AUTO)) {
        pick = o;
        break;
      }
    }
    selectAuto(pick);
  }

  /** After a move settles: the checks' 0.3 s average, plus a little. */
  static final double SETTLED_S = 0.35;

  /**
   * Wait until {@code settled} holds, then {@link #SETTLED_S}; never longer in all than {@code
   * maxS} (the fixed wait this replaces).
   */
  static DsScript settle(DsScript ds, String what, java.util.function.Predicate<World> settled, double maxS) {
    return ds.waitUntil(what, settled, maxS - SETTLED_S).waitS(SETTLED_S);
  }

  /** The carriage within 5 mm of the high shot and (almost) still. */
  static boolean elevatorAtHigh(World w) {
    return Math.abs(w.elevator().heightM() - HIGH_M) < 0.005 && Math.abs(w.elevator().physics().velocityMps()) < 0.01;
  }

  /** The arm within 1° of {@code deg} and (almost) still. */
  static boolean armAt(World w, double deg) {
    return Math.abs(w.arm().angleDeg() - deg) < 1.0
        && Math.abs(Math.toDegrees(w.arm().physics().velocityRadPerSec())) < 3.0;
  }

  static DsScript op(DsScript ds, int button) {
    return ds.hold(Xbox.OPERATOR, button).waitS(0.3).release(Xbox.OPERATOR, button);
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "precheck",
        (s, v) -> {
          double good = v.uniform(12.8, 12.6, 13.0, "battery %.1f V");
          double low = v.uniform(11.9, 11.4, 12.1, "low battery %.1f V");
          boolean autoFirst = v.chance(0.5, "the auto problem first");
          s.stepped()
              .world(w -> w.gamePieces(false))
              .script(
                  ds -> {
                    ds.world("battery " + good + " V", w -> RoboRioSim.setVInVoltage(good));
                    ds.world("select an auto", w -> selectGoodAuto());
                    ds.waitS(0.5).mark("inject:homing").waitS(INJECT_S);
                    // In the pits, chapter 2.4's safe start (3.2's, every button held until it acted): arm
                    // down, home, the superstructure's stow
                    frccourse.scenarios.ch3_2.Scenarios.startSafe(ds);
                    // the chooser is surely up by now: select again (the first may have come too early)
                    ds.world("select an auto", w -> selectGoodAuto());
                    ds.disable().mark("restore:homing").waitS(SETTLE_S + QUIET_S);
                    for (String p : autoFirst ? new String[] {"auto", "battery"} : new String[] {"battery", "auto"}) {
                      if (p.equals("battery")) {
                        ds.world("battery low", w -> RoboRioSim.setVInVoltage(low));
                      } else {
                        ds.world("select " + NO_AUTO, w -> selectAuto(NO_AUTO));
                      }
                      ds.mark("inject:" + p).waitS(INJECT_S);
                      if (p.equals("battery")) {
                        ds.world("battery good", w -> RoboRioSim.setVInVoltage(good));
                      } else {
                        ds.world("select an auto", w -> selectGoodAuto());
                      }
                      ds.mark("restore:" + p).waitS(SETTLE_S + QUIET_S);
                    }
                    ds.mark("end");
                  });
        });

    c.scenario(
        "match",
        (s, v) -> {
          String event = v.event();
          double pits = v.uniform(0.5, 0.3, 1.0, null);
          double queue = v.uniform(1.5, 1.0, 2.5, "%.1f s in the queue");
          s.realtime()
              .world(
                  w -> {
                    w.gamePieces(false);
                    if (event != null && !event.isBlank()) {
                      if ("dead-arm-sensor".equals(event)) w.sensorDeadAtBoot(ARM_CANCODER_ID);
                      else if ("wrong-can-id".equals(event)) w.canIdRemap(ELEVATOR_LEADER_ID, REPLACED_ID);
                      else throw new IllegalArgumentException("unknown 5.3 event failure: " + event);
                    }
                  })
              .script(
                  ds -> {
                    // A charged battery and an auto selected: only the event's failure is wrong
                    ds.world("battery 12.8 V", w -> RoboRioSim.setVInVoltage(12.8));
                    ds.world("select an auto", w -> selectGoodAuto());
                    // In the pits: power on, then chapter 2.4's safe start (arm down, home the
                    // elevator, the superstructure's stow), waiting on the world's state
                    ds.waitS(0.5);
                    frccourse.scenarios.ch3_2.Scenarios.startSafe(ds).waitS(pits);
                    ds.world("select an auto", w -> selectGoodAuto());
                    // In the queue and on the field: disabled, the pre-match check has its say
                    ds.disable().mark("queue").waitS(queue);
                    // The match
                    ds.enable().mark("match").waitS(0.5);
                    // Each move waits until the mechanism has settled at its goal, then SETTLED_S
                    // more (the checks average the last 0.3 s), or at most as long as the fixed
                    // waits these replaced (2.2 / 1.5 / 1.8 s after the button), so a mechanism
                    // that never gets there (the event failures) is measured exactly as before
                    op(ds.mark("raise"), Xbox.Y);
                    settle(ds, "elevator at the high shot", Scenarios::elevatorAtHigh, 2.2).mark("high");
                    ds.mark("deploy").hold(Xbox.A).waitS(0.3).release(Xbox.A);
                    settle(ds, "arm deployed", w -> armAt(w, DEPLOYED_DEG), 1.5).mark("deployed");
                    ds.mark("stow").hold(Xbox.Y).waitS(0.3).release(Xbox.Y);
                    settle(ds, "arm stowed", w -> armAt(w, STOWED_DEG), 1.8).mark("end");
                  });
        });

    c.metric("5.3.1-alerts", Scenarios::alerts);
    c.metric("5.3.1-quiet", Scenarios::quiet);
    c.metric("5.3.2-elevator", Scenarios::elevator);
    c.metric("5.3.2-arm", Scenarios::arm);
  }

  static Graph flags(RunContext run) {
    Graph g = new Graph("Pre-match flags (1 = problem) while problems are injected", "flag / volts − 11");
    for (String[] p : PROBLEMS) {
      TimeSeries f = run.logged(p[1]);
      if (f != null) g.add(f.map(p[1], x -> x), Graph.Style.MEASURED);
    }
    TimeSeries ready = run.logged("PreMatch/Ready");
    if (ready != null) g.add(ready.map("PreMatch/Ready", x -> x * 0.9), Graph.Style.SETPOINT);
    TimeSeries batt = run.logged("SystemStats/BatteryVoltage");
    if (batt != null) g.add(batt.map("battery (V) − 11", x -> x - 11), Graph.Style.OTHER);
    return g;
  }

  /**
   * Injected problems the self-check missed: its flag didn't come up within INJECT_S, or
   * PreMatch/Ready never went down while it was there.
   */
  static Measurement alerts(RunContext run) {
    int missed = 0;
    double firstMissed = Double.NaN;
    List<String> names = new ArrayList<>();
    List<String> readyIgnored = new ArrayList<>();
    TimeSeries ready = run.logged("PreMatch/Ready");
    for (String[] p : PROBLEMS) {
      double a = run.markS("inject:" + p[0]);
      double b = a + INJECT_S + 0.05;
      TimeSeries f = run.logged(p[1]);
      boolean seen = f != null && f.window(a, b).max() > 0.5;
      // Ready must drop too: the drive team looks at one light, not four
      boolean readyDropped = ready != null && ready.window(a, b).min() < 0.5;
      if (!seen || !readyDropped) {
        missed++;
        (seen ? readyIgnored : names).add(p[0]);
        if (Double.isNaN(firstMissed)) firstMissed = a;
      }
    }
    Measurement m = Measurement.of(missed).graph(flags(run));
    if (missed > 0) {
      m.window(firstMissed, firstMissed + INJECT_S);
      List<String> why = new ArrayList<>();
      if (!names.isEmpty()) why.add("no flag for: " + String.join(", ", names));
      if (!readyIgnored.isEmpty()) why.add("PreMatch/Ready stayed true with: " + String.join(", ", readyIgnored));
      m.note(String.join("; ", why));
      if (names.size() == PROBLEMS.length) m.pattern("no-flags");
      else if (!names.isEmpty()) m.pattern("missed-" + names.get(0));
      else m.pattern("ready-ignores");
    }
    return m;
  }

  /** Loops in the all-good windows with a problem flag up or Ready down. */
  static Measurement quiet(RunContext run) {
    int bad = 0;
    double first = Double.NaN;
    String why = null;
    for (String[] p : PROBLEMS) {
      double a = run.markS("restore:" + p[0]) + SETTLE_S;
      double b = a + QUIET_S;
      for (String[] q : PROBLEMS) {
        TimeSeries f = run.logged(q[1]);
        if (f == null) continue;
        TimeSeries w = f.window(a, b);
        for (int i = 0; i < w.t().length; i++) {
          if (w.v()[i] > 0.5) {
            bad++;
            if (Double.isNaN(first)) {
              first = w.t()[i];
              why = q[1] + " still up " + String.format(Locale.ROOT, "%.1f s", w.t()[i] - a + SETTLE_S)
                  + " after the " + p[0] + " problem was fixed";
            }
          }
        }
      }
      TimeSeries ready = run.logged("PreMatch/Ready");
      if (ready == null) {
        bad++;
        why = "no PreMatch/Ready in the log";
        continue;
      }
      TimeSeries w = ready.window(a, b);
      for (int i = 0; i < w.t().length; i++) {
        if (w.v()[i] < 0.5) {
          bad++;
          if (Double.isNaN(first)) {
            first = w.t()[i];
            why = "PreMatch/Ready false with nothing wrong";
          }
        }
      }
    }
    Measurement m = Measurement.of(bad).graph(flags(run));
    if (bad > 0) {
      if (!Double.isNaN(first)) m.window(first - 1.0, first + 1.0);
      m.note(why);
      m.pattern(why != null && why.contains("still up") ? "latched" : "not-ready");
    }
    return m;
  }

  static Measurement elevator(RunContext run) {
    double t = run.markS("high");
    double from = run.hasMark("raise") ? run.markS("raise") : t - 2.5;
    double h = run.truth("Elevator/HeightMeters", t - 0.3, t, 0.005).mean();
    Graph g =
        new Graph("Elevator height: the high shot", "height (m)")
            .add(run.truth("Elevator/HeightMeters", 0, run.markS("end"), 0.005), Graph.Style.TRUTH);
    TimeSeries logged = run.logged("Elevator/HeightMeters");
    if (logged != null) g.add(logged, Graph.Style.MEASURED);
    g.add("goal 0.60 m", Graph.Style.SETPOINT, new double[] {from, t}, new double[] {HIGH_M, HIGH_M});
    Measurement m = Measurement.of(Math.abs(h - HIGH_M)).graph(g).window(from, t);
    TimeSeries homed = run.logged("Elevator/Homed");
    if (Math.abs(h - HIGH_M) > 0.05 && (homed == null || homed.window(0, t).max() < 0.5)) {
      // since 2.4 the interlock refuses homing while it thinks the arm is up
      m.pattern("not-homed");
      m.note("the elevator never homed" + refused(run, 0, t));
    } else if (logged != null && Math.abs(logged.window(t - 0.3, t).mean() - HIGH_M) < 0.05 && Math.abs(h - HIGH_M) > 0.05) {
      m.pattern("reads-wrong-motor");
    } else if (logged != null && logged.window(0, t).maxAbs() < 0.005) {
      m.pattern("reads-wrong-motor");
    }
    return m;
  }

  /**
   * The arm's worse true error of the two moves: deployed (just before the stow button) and stowed
   * again (at the end). A frozen sensor slams the arm onto its deploy stop (close to the deploy
   * target!) and then never brings it back, so both moves are measured.
   */
  static Measurement arm(RunContext run) {
    double td = run.markS("deployed");
    double te = run.markS("end");
    double deployErr = Math.abs(run.truth("Arm/AngleDegrees", td - 0.3, td, 0.005).mean() - DEPLOYED_DEG);
    double stowErr = Math.abs(run.truth("Arm/AngleDegrees", te - 0.3, te, 0.005).mean() - STOWED_DEG);
    TimeSeries truth = run.truth("Arm/AngleDegrees", 0, te, 0.005);
    Graph g = new Graph("Arm angle: deploy, then stow", "angle (deg)").add(truth, Graph.Style.TRUTH);
    TimeSeries logged = run.logged("Arm/PositionDegrees");
    if (logged != null) g.add(logged, Graph.Style.MEASURED);
    g.add("deploy " + DEPLOYED_DEG + "°", Graph.Style.SETPOINT,
        new double[] {run.markS("deploy"), run.markS("stow")}, new double[] {DEPLOYED_DEG, DEPLOYED_DEG});
    g.add("stow " + STOWED_DEG + "°", Graph.Style.SETPOINT,
        new double[] {run.markS("stow"), te}, new double[] {STOWED_DEG, STOWED_DEG});
    Measurement m = Measurement.of(Math.max(deployErr, stowErr)).graph(g);
    m.window(run.markS("deploy"), deployErr >= stowErr ? td : te);
    if (logged != null) {
      TimeSeries moved = logged.window(run.markS("deploy"), te);
      TimeSeries real = truth.window(run.markS("deploy"), te);
      if (moved.max() - moved.min() < 1.0 && real.max() - real.min() > 20.0) {
        m.pattern("sensor-frozen");
        m.note("Arm/PositionDegrees didn't move while the arm moved " + Math.round(real.max() - real.min()) + "°");
      } else if (stowErr > 20.0) {
        // since 2.4 the interlock refuses a stow while it thinks the carriage is low
        m.pattern("stow-refused");
        m.note("the arm didn't stow" + refused(run, run.markS("stow"), te));
      }
    }
    return m;
  }

  /** The interlock's refusals in [fromS, toS] as a note suffix ("" when there were none). */
  static String refused(RunContext run, double fromS, double toS) {
    Set<String> why = new LinkedHashSet<>();
    for (RunContext.Text x : run.loggedText("Superstructure/RefusedReason")) {
      if (x.t() >= fromS - 0.05 && x.t() <= toS) why.add(x.value());
    }
    return why.isEmpty() ? "" : "; the interlock refused: " + String.join("; ", why);
  }
}
