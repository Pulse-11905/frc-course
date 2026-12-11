package frccourse.scenarios.ch3_2;

import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Rotation2d;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.scenarios.ch2_1.Phase2;
import frccourse.world.World;
import java.util.ArrayList;
import java.util.List;

/**
 * Chapter 3.2 (Driver controls): the driver profile (deadband, response curve, acceleration limit,
 * slow mode), feedback (the LEDs) and overrides (the automation switch, manual arm). {@code sticks}
 * runs in real time (the student's drive commands feed the template's drive, which talks to Phoenix
 * directly, and the snap needs the drive to really turn); {@code feedback} and {@code overrides}
 * run <b>stepped</b>: they grade logic (which colour the LEDs show for 2.2's debounced trigger,
 * whether the automation switch reaches the auto-stow, whether the operator's stick moves the arm's
 * goal) on top of mechanisms that are all on {@code MotorIO} / {@code PieceSensorIO} by now (the
 * arm through 2.1's {@code ArmIOMotorIO}, the elevator, the indexer and its sensor), and the LEDs
 * report their colour to the world in either mode. Stepped values are the same every run.
 * Driver (port 0): POV down = slow mode on / off, POV up (held) = 3.1's snap. Operator (port 1):
 * right stick click toggles automation, left stick Y moves the arm. (Drafted on the driver's
 * triggers and the operator's Back, which Phases 1-2 use: 2.1's intake / shoot, 1.5's SysId.)
 *
 * <ul>
 *   <li>{@code sticks}: plateaus of the left stick (0.05, 0.30, 0.60, 0.85), slow mode (POV down) at
 *       full stick, slow mode with a snap (POV up held), a full-stick step, a turn plateau. Checks 3.2.2-curve
 *       (requested speed vs {@code DriverProfile}'s curve), 3.2.2-accel (fastest change of the
 *       requested speed), 3.2.2-slow (requested speed in slow mode, alone and while snapping). These
 *       grade what the code <b>asks for</b> ({@code SwerveChassisSpeeds/Setpoints}, logged by the
 *       given {@code Drive}): a mapping from stick to request is the code's job, and the drive's
 *       tracking is chapter 3.3's.
 *   <li>{@code feedback}: a ball arrives (the world loads one, like a human player), stays, then
 *       drops out. Check 3.2.3-leds (time for the LEDs to show each change). The arrival rumble is
 *       chapter 2.2's (given {@code Feedback.pieceArrived}), so 3.2 no longer grades it.
 *   <li>{@code overrides}: home and stow first (like {@link Phase2#startSafe}: since 2.4 the auto-stow
 *       asks the interlock, which wants a homed elevator with the carriage up), then automation
 *       off, deploy the arm and wait past the auto-stow time, automation on, then the operator moves
 *       the arm down by hand. Checks 3.2.4-auto-off, 3.2.4-manual-arm.
 * </ul>
 *
 * The driver profile's numbers are read from the robot's {@code DriverProfile} (given), the top
 * speed from its {@code TunerConstants}, so the checks follow the robot's own constants.
 */
public final class Scenarios implements ChapterScenarios {
  static final String SETPOINT = "SwerveChassisSpeeds/Setpoints";
  static final int HAS_PIECE_RGB = 0x00ff00, NO_PIECE_RGB = 0xff5000;
  static final String ARM = "Arm/AngleDegrees";

  // Feedback timing, recorded by the harness while it waits (stepped: it polls after every robot
  // loop): FPGA µs of the LEDs first showing HAS_PIECE. 0 = not seen.
  static volatile long ledHeldUs;

  static boolean pollFeedback(World w) {
    long now = (org.wpilib.system.RobotController.getMonotonicTime() / 1000);
    if (ledHeldUs == 0 && w.leds().rgb() == HAS_PIECE_RGB) ledHeldUs = now;
    return ledHeldUs != 0;
  }

  /**
   * Press the driver's POV in one direction (slow mode on / off: POV down). Every button in this
   * chapter is held {@value #PRESS_S} s: the bindings act on the press, and on a loaded machine one
   * robot loop can stall longer than a short tap, which the robot would then never see.
   */
  static DsScript tapPov(DsScript ds, int degrees) {
    return ds.pov(Xbox.DRIVER, degrees).waitS(PRESS_S).pov(Xbox.DRIVER, Xbox.POV_CENTER);
  }

  static final double PRESS_S = 0.3;

  /** The acceleration check's window (s): ten robot loops. */
  static final double ACCEL_WINDOW_S = 0.2;

  /** The automation switch: the operator's right stick click. */
  static DsScript automationSwitch(DsScript ds) {
    return ds.hold(Xbox.OPERATOR, Xbox.RIGHT_STICK).waitS(PRESS_S).release(Xbox.OPERATOR, Xbox.RIGHT_STICK);
  }

  /**
   * {@link Phase2#startSafe} with every button held until the robot has acted on it: enable, deploy
   * the arm (driver A), home the elevator (operator X), STOW through the student's superstructure
   * (driver X), mark "ready". (Phase2's 0.1 s presses were missed on a loaded runner: the first
   * enabled loops are slow.) The waits end as soon as the world shows the result; their timeouts
   * are generous because the robot program can stall for seconds right after enable on a loaded
   * runner (Phase 4's heavier robot: vision, PathPlanner's warm-up; 5.3's event states retrying a
   * device that isn't there), and a timed-out wait leaves the elevator un-homed.
   */
  public static DsScript startSafe(DsScript ds) {
    ds.enable().waitS(1.0).hold(Xbox.A);
    ds.waitUntil("arm down", w -> w.arm().angleDeg() < 0, 6.0).release(Xbox.A).waitS(0.2);
    ds.hold(Xbox.OPERATOR, Xbox.X).waitS(0.4);
    ds.waitUntil("carriage on its bottom stop", w -> w.elevator().heightM() < 0.005, 8.0);
    ds.release(Xbox.OPERATOR, Xbox.X).waitS(0.6).hold(Xbox.X);
    ds.waitUntil("stowed", w -> w.arm().angleDeg() > 100, 8.0).release(Xbox.X).waitS(0.5);
    return ds.mark("ready");
  }

  static void plateau(DsScript ds, String name, int axis, double value, double seconds) {
    ds.mark("p:" + name).axis(Xbox.DRIVER, axis, value).waitS(seconds).mark("p:" + name + ":end");
  }

  @Override
  public void define(Chapter c) {
    c.scenario(
        "sticks",
        (s, v) -> {
          double mid = v.uniform(0.60, 0.5, 0.7, "middle stick %.2f");
          double high = v.uniform(0.85, 0.75, 0.9, "high stick %.2f");
          s.realtime()
              .timeoutS(60)
              .world(w -> w.gamePieces(false).inPickupZone(null).startPose(new Pose2d(2.0, 3.0, Rotation2d.ZERO)))
              .script(
                  ds -> {
                    ds.enable().waitS(0.8);
                    plateau(ds, "0.05", Xbox.LEFT_Y, -0.05, 0.8);
                    plateau(ds, "0.30", Xbox.LEFT_Y, -0.30, 1.0);
                    plateau(ds, String.format("%.2f", mid), Xbox.LEFT_Y, mid, 1.2); // backwards
                    plateau(ds, String.format("%.2f", high), Xbox.LEFT_Y, -high, 1.2);
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_Y, 0).waitS(1.0);
                    tapPov(ds, Xbox.POV_DOWN).waitS(0.2); // slow mode on
                    ds.mark("slow").axis(Xbox.DRIVER, Xbox.LEFT_Y, -1.0).waitS(1.2).mark("slow:end");
                    ds.mark("slowsnap").pov(Xbox.DRIVER, Xbox.POV_UP).waitS(1.0).mark("slowsnap:end");
                    ds.pov(Xbox.DRIVER, Xbox.POV_CENTER).axis(Xbox.DRIVER, Xbox.LEFT_Y, 0).waitS(0.6);
                    tapPov(ds, Xbox.POV_DOWN).waitS(0.6); // slow mode off
                    ds.mark("step").axis(Xbox.DRIVER, Xbox.LEFT_Y, 1.0).waitS(0.9).axis(Xbox.DRIVER, Xbox.LEFT_Y, 0).waitS(1.0);
                    ds.mark("step:end");
                    plateau(ds, "turn", Xbox.RIGHT_X, -0.7, 1.0);
                    ds.axis(Xbox.DRIVER, Xbox.RIGHT_X, 0).waitS(0.5).mark("end");
                  });
        });

    c.scenario(
        "feedback",
        (s, v) -> {
          double hold = v.uniform(1.5, 1.0, 2.5, "ball held %.1f s");
          s.stepped()
              .timeoutS(60)
              .world(w -> w.gamePieces(true).preloadPiece(false).startPose(new Pose2d(2.0, 3.0, Rotation2d.ZERO)))
              .script(
                  ds -> {
                    ds.enable().waitS(1.0);
                    ds.mark("arrive").world("a ball arrives", w -> w.pieces().preload());
                    ds.waitUntil("feedback", Scenarios::pollFeedback, 3.0);
                    ds.waitS(hold);
                    ds.mark("gone").world("the ball drops out", w -> w.pieces().drop());
                    ds.waitUntil("leds empty", w -> w.leds().rgb() == NO_PIECE_RGB, 1.0);
                    ds.waitS(0.5).mark("end");
                  });
        });

    c.scenario(
        "overrides",
        (s, v) -> {
          double down = v.uniform(0.7, 0.5, 0.9, "operator stick %.2f");
          s.stepped()
              .timeoutS(60)
              .world(w -> w.gamePieces(false))
              .script(
                  ds -> {
                    startSafe(ds).waitS(0.5);
                    automationSwitch(ds.mark("off")).waitS(0.4);
                    ds.mark("deploy").hold(Xbox.A).waitS(PRESS_S).release(Xbox.A).waitS(4.5 - PRESS_S).mark("kept");
                    automationSwitch(ds).mark("on");
                    ds.waitS(3.5).mark("stowed");
                    ds.mark("manual").axis(Xbox.OPERATOR, Xbox.LEFT_Y, down).waitS(1.0);
                    ds.axis(Xbox.OPERATOR, Xbox.LEFT_Y, 0).waitS(0.6).mark("manual:end").mark("end");
                  });
        });

    c.metric("3.2.2-curve", Scenarios::curveMetric);
    c.metric("3.2.2-accel", Scenarios::accel);
    c.metric("3.2.2-slow", Scenarios::slow);
    c.metric("3.2.3-leds", Scenarios::leds);
    c.metric("3.2.4-auto-off", Scenarios::autoOff);
    c.metric("3.2.4-manual-arm", Scenarios::manualArm);
  }

  // ---------------------------------------------------------------- the robot's own constants

  static Class<?> robotClass(String name) throws ReflectiveOperationException {
    return Class.forName(name, true, Thread.currentThread().getContextClassLoader());
  }

  static double profile(String field) throws ReflectiveOperationException {
    return robotClass("frc.robot.DriverProfile").getField(field).getDouble(null);
  }

  /** The robot's top speed (m/s): TunerConstants.kSpeedAt12Volts, as Drive uses it. */
  static double maxSpeed() throws ReflectiveOperationException {
    Object m = robotClass("frc.robot.generated.TunerConstants").getField("kSpeedAt12Volts").get(null);
    return ((Number) m.getClass().getMethod("baseUnitMagnitude").invoke(m)).doubleValue();
  }

  static double driveBaseRadius() throws ReflectiveOperationException {
    return robotClass("frc.robot.subsystems.drive.Drive").getField("DRIVE_BASE_RADIUS").getDouble(null);
  }

  static double curve(double stick, double deadband, double exponent) {
    double a = Math.min(1.0, Math.abs(stick));
    if (a <= deadband) return 0.0;
    return Math.pow((a - deadband) / (1.0 - deadband), exponent);
  }

  // ---------------------------------------------------------------- requested speeds

  /** {t, |v| m/s, omega rad/s} at every logged setpoint. */
  static TimeSeries[] requested(RunContext run) {
    TimeSeries vx = run.logged(SETPOINT + "/vx"), vy = run.logged(SETPOINT + "/vy"), w = run.logged(SETPOINT + "/omega");
    if (vx == null || vy == null || w == null) return null;
    int n = Math.min(vx.t().length, Math.min(vy.t().length, w.t().length));
    double[] t = new double[n], sp = new double[n], om = new double[n];
    for (int i = 0; i < n; i++) {
      t[i] = vx.t()[i];
      sp[i] = Math.hypot(vx.v()[i], vy.v()[i]);
      om[i] = w.v()[i];
    }
    return new TimeSeries[] {new TimeSeries("requested speed (m/s)", t, sp), new TimeSeries("requested turn (rad/s)", t, om)};
  }

  static double meanOver(TimeSeries s, double a, double b) {
    TimeSeries w = s.window(a, b);
    return w.t().length == 0 ? Double.NaN : w.mean();
  }

  static Graph speedGraph(RunContext run, TimeSeries speed, String title) {
    return new Graph(title, "m/s")
        .add(speed.window(0, run.markS("end")), Graph.Style.MEASURED)
        .add(run.truth("Drive/SpeedMps", 0, run.markS("end"), 0.01).map("World/Drive/SpeedMps", x -> x), Graph.Style.TRUTH);
  }

  static Measurement noSetpoints() {
    return Measurement.of(Double.POSITIVE_INFINITY).note("the drive's requested speeds (SwerveChassisSpeeds/Setpoints) aren't in the log");
  }

  /**
   * Worst |requested − DriverProfile's curve × top speed| over the stick plateaus (the last 0.3 s
   * of each), in m/s; the turn plateau is compared at the wheels (rad/s × drive base radius).
   */
  static Measurement curveMetric(RunContext run) {
    TimeSeries[] r = requested(run);
    if (r == null) return noSetpoints();
    try {
      double db = profile("DEADBAND"), ex = profile("EXPONENT"), vmax = maxSpeed(), rad = driveBaseRadius();
      double worst = 0;
      double[] win = {0, 0};
      String worstName = "";
      boolean squaredLike = true;
      int plateaus = 0;
      for (String k : run.marks().keySet()) {
        if (!k.startsWith("p:") || k.endsWith(":end")) continue;
        String name = k.substring(2);
        double a = run.markS(k + ":end") - 0.3, b = run.markS(k + ":end");
        double err;
        if (name.equals("turn")) {
          double want = curve(0.7, db, ex) * vmax / rad;
          double got = Math.abs(meanOver(r[1], a, b));
          err = Math.abs(got - want) * rad;
          if (Math.abs(got - curve(0.7, db, 2.0) * vmax / rad) * rad > 0.05) squaredLike = false;
        } else {
          double stick = Double.parseDouble(name);
          double want = curve(stick, db, ex) * vmax;
          double got = meanOver(r[0], a, b);
          err = Math.abs(got - want);
          if (Math.abs(got - curve(stick, db, 2.0) * vmax) > 0.05) squaredLike = false;
        }
        plateaus++;
        if (err > worst) {
          worst = err;
          win = new double[] {run.markS(k), b};
          worstName = name;
        }
      }
      if (plateaus == 0) return Measurement.of(Double.POSITIVE_INFINITY).note("no stick plateaus in the run");
      Measurement m = Measurement.of(worst).window(win[0], win[1])
          .graph(speedGraph(run, r[0], "Requested speed (SwerveChassisSpeeds/Setpoints) at each stick position").limitLine(false))
          .note("worst plateau: " + worstName);
      if (worst > 0.05 && squaredLike) m.pattern("squared");
      return m;
    } catch (ReflectiveOperationException | RuntimeException e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("couldn't read the robot's constants: " + e);
    }
  }

  /**
   * The fastest change of the requested translation (m/s per s) over the run: the robot-relative
   * request turned into the field frame with the robot's own heading ({@code Odometry/Robot}), so a
   * robot turning while it drives isn't counted as accelerating, and measured over {@value
   * #ACCEL_WINDOW_S} s (ten loops), so loop-timing jitter doesn't count either: the code runs at a
   * different point of each loop than the log's timestamp, and with Phase 2's subsystems ahead of
   * it one loop's change can look 20-40 % steeper than it was. The log holds a value until it
   * changes, so the request {@value #ACCEL_WINDOW_S} s earlier is the last one logged by then
   * (ten loop changes in the window, never eleven). One late loop then adds ~4 %, not 40 %.
   */
  static Measurement accel(RunContext run) {
    TimeSeries vx = run.logged(SETPOINT + "/vx"), vy = run.logged(SETPOINT + "/vy");
    TimeSeries rot = run.logged("Odometry/Robot/rotation");
    TimeSeries[] r = requested(run);
    if (vx == null || vy == null || r == null) return noSetpoints();
    double worst = 0, at = 0;
    int n = Math.min(vx.t().length, vy.t().length);
    double[] fx = new double[n], fy = new double[n];
    for (int i = 0; i < n; i++) {
      double th = rot == null ? 0.0 : rot.at(vx.t()[i]);
      fx[i] = vx.v()[i] * Math.cos(th) - vy.v()[i] * Math.sin(th);
      fy[i] = vx.v()[i] * Math.sin(th) + vy.v()[i] * Math.cos(th);
    }
    for (int i = 1, j = 0; i < n; i++) {
      // (+5 ms: the log's loop timestamps jitter by microseconds, and a record that lands just
      // after the window's start must count as inside it, or the window holds seven changes)
      double from = vx.t()[i] - ACCEL_WINDOW_S + 0.005;
      while (j + 1 < i && vx.t()[j + 1] <= from) j++;
      if (vx.t()[i] < 0.5 || vx.t()[j] > from) continue;
      double a = Math.hypot(fx[i] - fx[j], fy[i] - fy[j]) / ACCEL_WINDOW_S;
      if (a > worst) {
        worst = a;
        at = vx.t()[i];
      }
    }
    return Measurement.of(worst).window(Math.max(0, at - 0.5), at + 0.5)
        .graph(speedGraph(run, r[0], "Requested speed: how fast it changes (full-stick step at the shaded time)"));
  }

  /**
   * Slow mode at full stick, alone and while the driver snaps: worst |requested speed − SLOW_SCALE
   * × top speed| (m/s), last 0.3 s of each.
   */
  static Measurement slow(RunContext run) {
    TimeSeries[] r = requested(run);
    if (r == null) return noSetpoints();
    try {
      double want = profile("SLOW_SCALE") * curve(1.0, profile("DEADBAND"), profile("EXPONENT")) * maxSpeed();
      double worst = 0;
      double[] win = {0, 0};
      boolean snapFast = false;
      for (String k : new String[] {"slow", "slowsnap"}) {
        double b = run.markS(k + ":end");
        double got = meanOver(r[0], b - 0.3, b);
        double err = Math.abs(got - want);
        if (k.equals("slowsnap") && got > 1.5 * want) snapFast = true;
        if (err > worst) {
          worst = err;
          win = new double[] {run.markS(k), b};
        }
      }
      Measurement m = Measurement.of(worst).window(win[0], win[1])
          .graph(speedGraph(run, r[0], "Requested speed in slow mode, then slow mode while snapping"));
      if (snapFast && worst > 0.1) m.pattern("slow-is-a-command");
      return m;
    } catch (ReflectiveOperationException | RuntimeException e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("couldn't read the robot's constants: " + e);
    }
  }

  // ---------------------------------------------------------------- feedback

  static Measurement leds(RunContext run) {
    double a = run.markS("arrive"), g = run.markS("gone");
    if (ledHeldUs == 0 || run.hasMark("leds empty:timeout")) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(ledHeldUs == 0 ? a : g, (ledHeldUs == 0 ? a : g) + 1.0)
          .graph(feedbackGraph(run))
          .note(ledHeldUs == 0 ? "the LEDs never showed HAS_PIECE" : "the LEDs never went back to NO_PIECE")
          .pattern("leds-stuck");
    }
    double l1 = run.toS(ledHeldUs) - a, l2 = run.markS("leds empty") - g;
    return Measurement.of(Math.max(l1, l2)).window(l1 >= l2 ? a : g, (l1 >= l2 ? a : g) + 0.5).graph(feedbackGraph(run));
  }

  static Graph feedbackGraph(RunContext run) {
    Graph g = new Graph("A ball arrives, then drops out: the robot's game-piece state", "state")
        .add(run.truth("GamePiece/State", 0, run.markS("end"), 0.005).map("World/GamePiece/State (2 = held)", x -> x), Graph.Style.TRUTH);
    TimeSeries hp = run.logged("Triggers/HasPiece");
    if (hp != null) g.add(hp.window(0, run.markS("end")).map("Triggers/HasPiece (your debounced trigger)", x -> x), Graph.Style.MEASURED);
    return g;
  }

  // ---------------------------------------------------------------- overrides

  /**
   * With automation off, the arm deployed and left there past the auto-stow time: the highest the
   * arm goes (deg). It must stay down; and once automation is back on, the auto-stow must work
   * again (else +∞: the switch only turns things off).
   */
  static Measurement autoOff(RunContext run) {
    double d = run.markS("deploy"), kept = run.markS("kept");
    double top = run.truth(ARM, d + 2.0, kept, 0.005).max();
    Graph g = new Graph("Arm with automation off (deployed and left), then on again", "angle (deg)")
        .add(run.truth(ARM, 0, run.markS("manual"), 0.005).map("World/Arm/AngleDegrees", x -> x), Graph.Style.TRUTH)
        .limitLine(true);
    TimeSeries en = run.logged("Automation/Enabled");
    if (en != null) g.add(en.map("Automation/Enabled (×50°)", x -> 50 * x).window(0, run.markS("manual")), Graph.Style.OTHER);
    Measurement m = Measurement.of(top).window(d, kept).graph(g);
    if (top > 30) return m.pattern("auto-still-on");
    double after = run.truth(ARM, run.markS("on"), run.markS("stowed"), 0.005).max();
    if (after < 60) {
      return Measurement.of(Double.POSITIVE_INFINITY).window(run.markS("on"), run.markS("stowed")).graph(g)
          .note("automation was switched back on, but the arm never stowed itself").pattern("stuck-off");
    }
    return m;
  }

  /** How far (deg) the operator's stick moved the arm down. */
  static Measurement manualArm(RunContext run) {
    double a = run.markS("manual"), b = run.markS("manual:end");
    double moved = run.truthAt(ARM, a) - run.truth(ARM, a, b, 0.005).min();
    Graph g = new Graph("The operator moves the arm down by hand", "angle (deg)")
        .add(run.truth(ARM, a - 1.0, b + 0.2, 0.005).map("World/Arm/AngleDegrees", x -> x), Graph.Style.TRUTH);
    Measurement m = Measurement.of(moved).window(a, b).graph(g);
    if (moved < 3) m.pattern("no-manual");
    return m;
  }
}
