package frccourse.scenarios.ch1_6;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.AlertSeen;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.Fault;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Chapter 1.6 (Faults). World: the as-built arm (1.5), and {@link Fault.MotorDisconnect} on the
 * arm's Talon (21), which this chapter teaches. All real time, no random boot.
 *
 * <p>How the world unplugs a Talon (world/README.md "Faults"): Phoenix's simulator can't take a
 * device off its bus, so the world turns every status signal of the device off (0 Hz through its
 * own handle) and cuts the motor's power. To the robot code that is what a real CAN fault looks
 * like: {@code refreshAll()} returns an error status and the values stop changing. The world's
 * truth keeps the real arm.
 *
 * <ul>
 *   <li>{@code disconnect}: B (45°), then left bumper (75°); part way through that move the world
 *       unplugs the arm motor. Check 1.6.2-alert (seconds until an alert naming the arm is up).
 *   <li>{@code glitch}: B, then a CAN hiccup of a few loops (unplugged for {@value #GLITCH_S} s,
 *       then back), then left bumper. Check 1.6.2-no-false-alarm (alerts naming the arm).
 *   <li>{@code disable}: B, then Y (stow); part way through the move the robot is disabled for
 *       1.5 s, then enabled again. Check 1.6.3-no-jump (how far the arm moves in the second after
 *       the enable, with nobody asking it to).
 * </ul>
 *
 * An alert counts when AdvantageKit logged it as an error or warning ({@code <group>/errors},
 * {@code <group>/warnings}) and its text contains "arm" (any case). Hidden variations: when in the
 * move the fault or the disable comes.
 */
public final class Scenarios implements ChapterScenarios {
  static final String ANGLE = "Arm/AngleDegrees";
  static final int ARM_MOTOR = 21;
  /** The CAN hiccup in the glitch scenario: 3 robot loops. */
  static final double GLITCH_S = 0.06;

  static DsScript press(DsScript ds, int button) {
    return ds.press(button);
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "disconnect",
        (s, v) -> {
          double after = v.uniform(0.4, 0.2, 0.7, "unplugged %.2f s into the move");
          s.realtime()
              .world(w -> w.gamePieces(false).asBuiltArm(true))
              .script(
                  ds ->
                      ds.enable()
                          .waitS(0.5)
                          .press(Xbox.B)
                          .waitS(2.0)
                          .mark("move")
                          .press(Xbox.LEFT_BUMPER)
                          .waitS(after - 0.1)
                          .mark("fault")
                          .fault(new Fault.MotorDisconnect(ARM_MOTOR))
                          .waitS(2.5)
                          .mark("end"));
        });

    c.scenario(
        "glitch",
        (s, v) -> {
          double at = v.uniform(1.5, 1.2, 1.8, "a CAN hiccup %.1f s after the hold");
          s.realtime()
              .world(w -> w.gamePieces(false).asBuiltArm(true))
              .script(
                  ds ->
                      ds.enable()
                          .waitS(0.5)
                          .press(Xbox.B)
                          .waitS(at)
                          .mark("glitch")
                          .fault(new Fault.MotorDisconnect(ARM_MOTOR))
                          .waitS(GLITCH_S)
                          .clearFault(new Fault.MotorDisconnect(ARM_MOTOR))
                          .mark("back")
                          .waitS(1.0)
                          .press(Xbox.LEFT_BUMPER)
                          .waitS(2.0)
                          .mark("end"));
        });

    c.scenario(
        "disable",
        (s, v) -> {
          double after = v.uniform(0.35, 0.25, 0.55, "disabled %.2f s into the move");
          double off = v.uniform(1.5, 1.2, 2.0, "for %.1f s");
          s.realtime()
              .world(w -> w.gamePieces(false).asBuiltArm(true))
              .script(
                  ds ->
                      ds.enable()
                          .waitS(0.5)
                          .press(Xbox.X)
                          .waitS(2.0)
                          .mark("move")
                          .press(Xbox.Y)
                          .waitS(after - 0.1)
                          .disable()
                          .mark("disabled")
                          .waitS(off)
                          .enable()
                          .mark("enabled")
                          .waitS(2.0)
                          .mark("end"));
        });

    c.metric("1.6.2-alert", Scenarios::alert);
    c.metric("1.6.2-no-false-alarm", Scenarios::noFalseAlarm);
    c.metric("1.6.3-no-jump", Scenarios::noJump);
  }

  /** Alerts (errors and warnings) whose text names the arm. */
  static List<AlertSeen> armAlerts(RunContext run) {
    List<AlertSeen> out = new ArrayList<>();
    for (AlertSeen a : run.alerts()) {
      if (a.type().equals("infos")) continue;
      if (a.text().toLowerCase(Locale.ROOT).contains("arm")) out.add(a);
    }
    return out;
  }

  /** The robot's Arm/Connected as 0/1, times {@code scale}, and the alerts as a step series. */
  static Graph faultGraph(RunContext run, String title, double scale) {
    double end = run.markS("end");
    Graph g =
        new Graph(title, "angle (deg)")
            .add(run.truth(ANGLE, 0, end, 0.005), Graph.Style.TRUTH);
    TimeSeries pos = run.logged("Arm/PositionDegrees");
    if (pos != null) g.add(pos.window(0, end), Graph.Style.MEASURED);
    TimeSeries conn = run.logged("Arm/Connected");
    if (conn != null) {
      g.add(conn.map("Arm/Connected (x" + (int) scale + ")", x -> x * scale).window(0, end), Graph.Style.OTHER);
    }
    List<AlertSeen> alerts = armAlerts(run);
    if (!alerts.isEmpty()) {
      List<double[]> pts = new ArrayList<>();
      for (AlertSeen a : alerts) {
        pts.add(new double[] {a.fromS(), 0});
        pts.add(new double[] {a.fromS() + 1e-3, scale});
        pts.add(new double[] {a.toS(), scale});
        pts.add(new double[] {a.toS() + 1e-3, 0});
      }
      double[] t = new double[pts.size()], v = new double[pts.size()];
      for (int i = 0; i < t.length; i++) {
        t[i] = pts.get(i)[0];
        v[i] = pts.get(i)[1];
      }
      g.add(new TimeSeries("arm alert up (x" + (int) scale + ")", t, v), Graph.Style.SETPOINT);
    }
    return g;
  }

  /** Seconds from the unplug until an alert naming the arm is up (+inf: never). */
  static Measurement alert(RunContext run) {
    double fault = run.markS("fault"), end = run.markS("end");
    double when = Double.POSITIVE_INFINITY;
    String text = null;
    for (AlertSeen a : armAlerts(run)) {
      if (a.toS() >= fault - 0.02 && a.fromS() <= end) {
        double d = Math.max(0, a.fromS() - fault);
        if (d < when) {
          when = d;
          text = a.text();
        }
      }
    }
    Measurement m =
        Measurement.of(when)
            .window(fault, Math.min(end, fault + 1.0))
            .graph(faultGraph(run, "Arm motor unplugged mid-move: angle, Arm/Connected, the alert", 100));
    if (!Double.isFinite(when)) m.pattern("no-alert").note("no alert naming the arm after the unplug");
    else {
      m.note("alert \"" + text + "\" after " + String.format(Locale.ROOT, "%.2f", when) + " s");
      if (when > 0.4) m.pattern("slow-debounce");
    }
    return m;
  }

  /** Alerts naming the arm during a run with only a CAN hiccup of a few loops. */
  static Measurement noFalseAlarm(RunContext run) {
    List<AlertSeen> alerts = armAlerts(run);
    double g = run.markS("glitch");
    Measurement m =
        Measurement.of(alerts.size())
            .window(g - 0.2, g + 0.8)
            .graph(faultGraph(run, "A CAN hiccup of a few loops: angle, Arm/Connected, alerts", 100));
    if (!alerts.isEmpty()) {
      m.pattern("no-debounce").note("alert \"" + alerts.get(0).text() + "\" at " + String.format(Locale.ROOT, "%.2f", alerts.get(0).fromS()) + " s");
    }
    return m;
  }

  /** How far the arm moves in the second after it's enabled again (nobody asked it to move). */
  static Measurement noJump(RunContext run) {
    double on = run.markS("enabled"), end = run.markS("end");
    double start = run.truthAt(ANGLE, on);
    double worst = 0;
    for (double x : run.truth(ANGLE, on, on + 1.0, 0.002).v()) worst = Math.max(worst, Math.abs(x - start));
    Graph g =
        new Graph("Disabled mid-move, then enabled: the arm's true angle", "angle (deg)")
            .add(run.truth(ANGLE, 0, end, 0.005), Graph.Style.TRUTH);
    TimeSeries sp = run.logged("Arm/SetpointDegrees");
    if (sp != null) g.add(sp.window(0, end), Graph.Style.OTHER);
    TimeSeries pos = run.logged("Arm/PositionDegrees");
    if (pos != null) g.add(pos.window(0, end), Graph.Style.MEASURED);
    Measurement m = Measurement.of(worst).window(on, on + 1.0).graph(g);
    double after = run.truthAt(ANGLE, on + 1.0);
    if (worst > 3 && Math.abs(after - 105.0) < Math.abs(start - 105.0) - 3) m.pattern("resumes-move");
    return m;
  }
}
