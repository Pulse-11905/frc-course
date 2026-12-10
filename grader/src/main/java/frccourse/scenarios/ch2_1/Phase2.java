package frccourse.scenarios.ch2_1;

import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.WorldEvent;
import java.util.List;

/**
 * Shared pieces of the Phase 2 scenarios (chapters 2.1–M2): the controller layout, the elevator's
 * homing at the start of a run, and truth readings about the ball.
 *
 * <p>Controller layout (MechanismBindings javadoc, chapter 2.1): driver left trigger = the
 * student's intake command, right trigger = the shoot command; operator X = home the elevator,
 * left / right trigger = select the low / high shot, left bumper (held) = intake roller, B (held) =
 * shooter spin-up; driver A / Y = arm deploy / stow.
 */
public final class Phase2 {
  private Phase2() {}

  public static final String ARM = "Arm/AngleDegrees";
  public static final String HEIGHT = "Elevator/HeightMeters";
  public static final String ROLLER = "Intake/VelocityRps";
  public static final String INDEXER = "Indexer/VelocityRps";
  public static final String SHOOTER = "Shooter/VelocityRps";
  public static final String SHOOTER_AMPS = "Shooter/CurrentAmps";
  public static final String PIECE = "GamePiece/State";
  public static final double LOW_M = 0.20;
  public static final double HIGH_M = 0.60;
  public static final double LOW_RPM = 3200;
  public static final double HIGH_RPM = 4200;

  /** Press an operator button for 0.1 s. */
  public static DsScript op(DsScript ds, int button) {
    return ds.hold(Xbox.OPERATOR, button).waitS(0.1).release(Xbox.OPERATOR, button);
  }

  /** Pull a trigger all the way for 0.1 s. */
  public static DsScript pull(DsScript ds, int port, int axis) {
    return ds.axis(port, axis, 1.0).waitS(0.1).axis(port, axis, 0.0);
  }

  /** The student's intake command (driver left trigger). */
  public static DsScript intake(DsScript ds) {
    return pull(ds, Xbox.DRIVER, Xbox.LEFT_TRIGGER);
  }

  /** The student's shoot command (driver right trigger). */
  public static DsScript shoot(DsScript ds) {
    return pull(ds, Xbox.DRIVER, Xbox.RIGHT_TRIGGER);
  }

  /** The operator selects the high or the low shot. */
  public static DsScript select(DsScript ds, boolean high) {
    return pull(ds, Xbox.OPERATOR, high ? Xbox.RIGHT_TRIGGER : Xbox.LEFT_TRIGGER);
  }

  /**
   * Home the elevator (operator X) and wait on the world, not a fixed time: until the carriage is
   * on its bottom stop, then 0.6 s for homing's stop debounce (0.25 s) to call it homed. Never
   * shorter than 1 s after the press.
   */
  public static DsScript home(DsScript ds) {
    op(ds, Xbox.X).waitS(0.4);
    return ds.waitUntil("carriage on its bottom stop", w -> w.elevator().heightM() < 0.005, 5.0)
        .waitS(0.6);
  }

  /** Enable, home the elevator (it boots on its bottom stop), mark "ready". */
  public static DsScript start(DsScript ds) {
    ds.enable().waitS(0.5);
    home(ds);
    return ds.mark("ready");
  }

  /**
   * From chapter 2.4 (collisions on; the carriage boots resting on the stowed arm at 0.25 m):
   * enable, deploy the arm (driver A), home the elevator (operator X) and wait until it's down and
   * homed, then ask the student's superstructure for STOW (driver X) and wait until the arm is up,
   * mark "ready". Every wait is on the world's state: homing from 0.25 m takes longer than a
   * second, and a STOW that requires the elevator before homing ends would interrupt it and leave
   * the elevator un-homed (every later move refused).
   */
  public static DsScript startSafe(DsScript ds) {
    ds.enable().waitS(0.5).press(Xbox.A);
    ds.waitUntil("arm down", w -> w.arm().angleDeg() < 0, 3.0).waitS(0.2);
    home(ds);
    ds.press(Xbox.X);
    ds.waitUntil("stowed", w -> w.arm().angleDeg() > 100, 5.0).waitS(0.5);
    return ds.mark("ready");
  }

  /** Collision events after {@code fromS}. */
  public static List<WorldEvent> collisions(RunContext run, double fromS) {
    return run.events("collision").stream().filter(e -> run.toS(e.timeUs()) >= fromS).toList();
  }

  /** Shot events (value 1 = scored) after {@code fromS}, in order. */
  public static List<WorldEvent> shots(RunContext run, double fromS) {
    return run.events("shot").stream().filter(e -> run.toS(e.timeUs()) >= fromS).toList();
  }

  /** First time in [from, to] (10 ms steps) the predicate on the time holds; NaN if never. */
  public static double firstTime(double from, double to, java.util.function.DoublePredicate p) {
    for (double t = from; t <= to + 1e-9; t += 0.01) {
      if (p.test(t)) return t;
    }
    return Double.NaN;
  }

  /** Max |channel| over [from, to]. */
  public static double maxAbs(RunContext run, String channel, double from, double to) {
    TimeSeries s = run.truth(channel, from, to, 0.005);
    return s.t().length == 0 ? 0.0 : s.maxAbs();
  }

  /**
   * One graph for a scoring cycle: every mechanism as a fraction of its shot target (elevator /
   * 0.60 m, shooter / 4200 rpm, arm / 105°, roller and indexer / 15 rot/s) plus the ball's state
   * (0 none, 1 intaking, 2 held), so the order of things reads off one picture.
   */
  public static Graph cycleGraph(RunContext run, String title, double from, double to) {
    return new Graph(title, "fraction of target / ball state")
        .add(run.truth(HEIGHT, from, to, 0.01).map("elevator / 0.60 m", v -> v / HIGH_M), Graph.Style.MEASURED)
        .add(run.truth(SHOOTER, from, to, 0.01).map("shooter / 4200 rpm", v -> v * 60 / HIGH_RPM), Graph.Style.OTHER)
        .add(run.truth(ARM, from, to, 0.01).map("arm / 105°", v -> v / 105.0), Graph.Style.SETPOINT)
        .add(run.truth(INDEXER, from, to, 0.01).map("indexer / 15 rot/s", v -> v / 15.0), Graph.Style.OTHER)
        .add(run.truth(ROLLER, from, to, 0.01).map("roller / 15 rot/s", v -> v / 15.0), Graph.Style.OTHER)
        .add(run.truth(PIECE, from, to, 0.01).map("ball (0 none, 1 in, 2 held)", v -> v), Graph.Style.TRUTH);
  }
}
