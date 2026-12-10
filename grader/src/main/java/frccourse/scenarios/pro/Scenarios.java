package frccourse.scenarios.pro;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.scenarios.ch1_2.ArmMoves;
import frccourse.scenarios.ch1_2.ArmMoves.Segment;
import frccourse.scenarios.ch1_2.ArmMoves.Target;
import frccourse.world.World;
import frccourse.world.WorldEvent;
import frccourse.world.io.PhoenixTalonPort;
import java.util.List;

/**
 * The optional Phoenix Pro chapter: the arm on a fused CANcoder with FOC, compared with the non-Pro
 * arm. Real time, with the random boot (taught in 1.4) and {@code -Dcourse.pro=true} (the given
 * {@code ProMode} turns Pro on only then; core chapters run with it off).
 *
 * <ul>
 *   <li>{@code moves}: chapter 1.2's move set. Partway through each move the scenario probes the
 *       arm's Talon through the world's own handle: its feedback sensor source and its control mode
 *       (Phoenix reports FOC requests as their own control modes). Checks pro.1-fused (probes whose
 *       feedback isn't FusedCANcoder), pro.2-foc (probes whose control mode isn't an FOC mode) and
 *       pro.3-tracking (true angle against the profile setpoint; the before/after graph draws the
 *       materials commit, the non-Pro arm, faded behind).
 * </ul>
 */
public final class Scenarios implements ChapterScenarios {
  @Override
  public void define(Chapter c) {
    c.scenario(
        "moves",
        (s, v) -> {
          List<Target> seq =
              ArmMoves.sequence(
                  v,
                  List.of(ArmMoves.HOLD, ArmMoves.LOW, ArmMoves.HIGH, ArmMoves.STOW, ArmMoves.HOLD, ArmMoves.LOW),
                  ArmMoves.NO_DEPLOY,
                  6,
                  "moves");
          s.realtime()
              .property("course.pro", "true")
              .world(w -> w.gamePieces(false).randomBoot(true))
              .script(
                  ds -> {
                    ds.enable().waitS(0.5);
                    for (int i = 0; i < seq.size(); i++) {
                      Target t = seq.get(i);
                      ds.mark("move:" + i + ":" + t.deg()).press(t.button()).waitS(0.2);
                      ds.world("probe the arm's Talon", Scenarios::probe).waitS(1.7);
                    }
                    ds.mark("end");
                  });
        });
    c.metric("pro.1-fused", r -> probes(r, "fused", p -> !p.contains("source=FusedCANcoder")));
    c.metric("pro.2-foc", r -> probes(r, "foc", p -> !p.replaceFirst("^.*mode=", "").contains("FOC")));
    c.metric("pro.3-tracking", Scenarios::tracking);
  }

  /** Read the arm Talon's feedback source and control mode through the world's own handle. */
  static void probe(World w) {
    String detail;
    try {
      var talon = ((PhoenixTalonPort) w.arm().motor()).talon();
      var fb = new com.ctre.phoenix6.configs.FeedbackConfigs();
      talon.getConfigurator().refresh(fb, 0.1);
      var mode = talon.getControlMode(false);
      mode.refresh();
      detail = "source=" + fb.FeedbackSensorSource + " mode=" + mode.getValue();
    } catch (RuntimeException e) {
      detail = "probe failed: " + e;
    }
    w.truth().event(new WorldEvent(w.timeUs(), "probe", detail, Double.NaN));
  }

  /** Probes that fail the test, as a count; the graph shows the arm moving. */
  static Measurement probes(RunContext run, String what, java.util.function.Predicate<String> bad) {
    List<WorldEvent> ps = run.events("probe");
    long n = ps.stream().map(WorldEvent::detail).filter(bad).count();
    List<Segment> moves = ArmMoves.segments(run, "move");
    Graph g = ArmMoves.angleGraph(run, "Arm moves with Phoenix Pro (" + what + ")", moves);
    String first = ps.isEmpty() ? "no probes" : ps.get(0).detail();
    Measurement m = Measurement.of(ps.isEmpty() ? Double.POSITIVE_INFINITY : n).graph(g).note(first);
    if (n > 0) m.pattern(what.equals("fused") ? "remote" : "no-foc");
    return m;
  }

  static Measurement tracking(RunContext run) {
    List<Segment> moves = ArmMoves.segments(run, "move");
    double[] tr = ArmMoves.tracking(run, moves, 1.0);
    Graph g = ArmMoves.angleGraph(run, "Arm moves: true angle vs the profile setpoint (Pro vs non-Pro)", moves);
    if (tr == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).graph(g).note("Arm/SetpointDegrees isn't logged");
    }
    return Measurement.of(tr[0]).graph(g).window(Math.max(0, tr[1] - 0.4), tr[1] + 0.4);
  }

}
