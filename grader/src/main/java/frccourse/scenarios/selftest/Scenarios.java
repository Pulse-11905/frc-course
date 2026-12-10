package frccourse.scenarios.selftest;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Measurement;
import frccourse.world.io.SteppedTalon;

/**
 * Harness self-test (not a chapter): checks the scenario machinery on a new machine or runner
 * against any robot project built from the template. Run it with ScenarioMain directly (see
 * grader/README.md, "Harness self-test"); it doesn't need the robot to do anything.
 *
 * <ul>
 *   <li>{@code stepped}: WPILib simulated time + a stepped world; the world drives the arm's fake
 *       Talon itself. {@code selftest-stepped} = the arm's final angle, bit-identical every run.
 *   <li>{@code realtime}: Phoenix sim + the 1 ms physics thread. {@code selftest-tick} = the
 *       world's mean tick period in ms (≈ 1).
 * </ul>
 */
public final class Scenarios implements ChapterScenarios {
  @Override
  public void define(Chapter c) {
    c.scenario(
        "stepped",
        (s, v) ->
            s.stepped()
                .world(w -> w.gamePieces(false))
                .script(
                    ds ->
                        ds.enable()
                            .waitS(0.5)
                            .world(
                                "arm motion magic to 45°",
                                w -> {
                                  SteppedTalon t = w.steppedDevices().talon(21);
                                  var cfg = new SteppedTalon.Config();
                                  cfg.sensorToMechanismRatio = 60;
                                  cfg.invertedClockwisePositive = true;
                                  cfg.motionMagicCruiseRps = 0.5;
                                  cfg.motionMagicAccelRpss = 2;
                                  cfg.slots[0].kP = 60;
                                  cfg.slots[0].kG = 0.35;
                                  cfg.slots[0].kV = 7.2;
                                  cfg.slots[0].gravity = SteppedTalon.Gravity.ARM_COSINE;
                                  t.applyConfig(cfg);
                                  t.setSensorPosition(112.0 / 360);
                                  t.setMotionMagic(45.0 / 360, 0, 0);
                                })
                            .waitS(3.0)
                            .mark("end")));
    c.metric("selftest-stepped", run -> Measurement.of(run.truthAt("Arm/AngleDegrees", run.markS("end"))));

    c.scenario(
        "realtime",
        (s, v) -> s.realtime().world(w -> w.gamePieces(false)).script(ds -> ds.enable().waitS(2.0).mark("end")));
    c.metric("selftest-tick", run -> Measurement.of(run.world().meanTickMs()));
  }
}
