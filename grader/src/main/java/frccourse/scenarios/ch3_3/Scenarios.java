package frccourse.scenarios.ch3_3;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.networktables.NetworkTableInstance;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DriveMetrics;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.Metrics;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.Xbox;
import frccourse.world.RobotSpec;
import frccourse.world.drive.DriveTruth;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Chapter 3.3 (Characterize and odometry): the drivetrain's gains, wheel radius and slip current
 * against the world's true values ({@link DriveTruth}), and the odometry ("the ghost") against the
 * true pose. Real time, maple-sim drive, no game pieces, {@code inPickupZone(null)}.
 *
 * <ul>
 *   <li>{@code launch}: the auto chooser's "Launch Test" (given, {@code DriveCharacterization}):
 *       full speed from standing. Check 3.3.4-slip (peak true wheel slip, m/s). The constants
 *       checks 3.3.2-drive-ff, 3.3.2-steer-ff and 3.3.3-radius read the robot's {@code
 *       TunerConstants} (front-left module; all four share the factory) in the same run.
 *   <li>{@code path}: the Launch Test (full speed along +x), then the driver's sticks: a strafe, a
 *       turn, the long drive back, a strafe. Check 3.3.5-ghost (worst distance between {@code
 *       Odometry/Robot} and the true pose); its pattern tells the radius (odometry's distance off
 *       by a ratio on the long drive) from slip (a slipping launch).
 *   <li>{@code drive-ff}, {@code steer-ff}, {@code wheel-radius}: helpers, not graded: they run the
 *       given characterization from the auto chooser headless, so a student (and the author) can
 *       read the result in the run's console ({@code courseScenario -Pchapter=3.3
 *       -Pscenario=wheel-radius}).
 * </ul>
 *
 * Hidden variations: the launch's heading (and so its start), the path's cruise speed, the long
 * drive's length, a mirrored path. The robot's constants can't vary per seed (they're in its
 * code), so the constants checks compare with the one truth.
 */
public final class Scenarios implements ChapterScenarios {
  static final String ODOMETRY = "Odometry/Robot";
  static final String SLIP = "Drive/MaxSlipMps";
  static final DriveTruth TRUTH = DriveTruth.of(RobotSpec.course());

  static final String CHOOSER = "/SmartDashboard/Auto Choices/";

  /**
   * Select an option of the robot's auto chooser ("Auto Choices"), as a dashboard would: wait until
   * the robot has published it (up to 20 s, for a slow first boot), pick it, and wait until the
   * chooser reports it active. If the option never shows up (the runs aren't in the chooser) the
   * script goes on and the robot does nothing in autonomous.
   */
  static void choose(DsScript ds, String option) {
    NetworkTableInstance nt = NetworkTableInstance.getDefault();
    ds.waitUntil(
        "chooser offers " + option,
        w -> Arrays.asList(nt.getEntry(CHOOSER + "options").getStringArray(new String[0])).contains(option),
        20.0);
    ds.world("auto chooser: " + option, w -> nt.getEntry(CHOOSER + "selected").setString(option));
    ds.waitUntil("chooser picked " + option, w -> option.equals(nt.getEntry(CHOOSER + "active").getString("")), 5.0);
  }

  static void auto(Chapter c, String name, String option, double seconds, Pose2d start) {
    c.scenario(
        name,
        (s, v) ->
            s.realtime()
                .timeoutS(seconds + 40)
                .world(w -> w.gamePieces(false).inPickupZone(null).startPose(start))
                .script(
                    ds -> {
                      ds.waitS(0.5);
                      choose(ds, option);
                      ds.waitS(0.3).enableAutonomous().mark("go").waitS(seconds).mark("end").disable().waitS(0.5);
                    }));
  }

  /** Speed (m/s) the driver profile of 3.2 asks for at a stick deflection (deadband 0.1, cubed). */
  static double stickSpeedMps(double stick) {
    return 4.6 * Math.pow((stick - 0.1) / 0.9, 3);
  }

  /** The Launch Test from the auto chooser, then disabled: marks "go" (enabled) and "launched". */
  static void launchTest(DsScript ds) {
    ds.waitS(0.5);
    choose(ds, "Launch Test");
    ds.waitS(0.3).enableAutonomous().mark("go").waitS(LAUNCH_RUN_S).mark("launched");
  }

  /** How long the scenarios leave the Launch Test enabled: its 1.2 s launch, the stop, a rest. */
  static final double LAUNCH_RUN_S = 2.0;

  /** The launch test asks for full speed for 1.2 s after its first loop; the slip check looks here. */
  static final double LAUNCH_WINDOW_S = 1.1;

  /** The slip check averages the true slip over this long (s), as the course does for currents. */
  static final double SLIP_AVG_S = 0.1;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "launch",
        (s, v) -> {
          // the long way across the field: 6.5 m of room ahead, whichever way it faces
          double h = v.pick("facing %s°", 0.0, 180.0, 25.0, -25.0, -155.0);
          Rotation2d r = Rotation2d.fromDegrees(h);
          Pose2d start = new Pose2d(4.0 - 3.0 * r.getCos(), 3.0 - 3.0 * r.getSin(), r);
          s.realtime()
              .timeoutS(60)
              .world(w -> w.gamePieces(false).inPickupZone(null).startPose(start))
              .script(
                  ds -> {
                    launchTest(ds);
                    ds.mark("end").disable().waitS(0.3);
                  });
        });

    c.scenario(
        "path",
        (s, v) -> {
          double cruise = v.uniform(0.75, 0.7, 0.8, "cruise stick %.2f");
          // the long drive back covers about this far, stopping short of the wall (the launch
          // ends near x = 5 m; pushing a wall would make the wheels lie whatever the constants)
          double backM = v.uniform(3.4, 3.0, 3.8, "long drive back about %.1f m");
          double back = backM / stickSpeedMps(cruise);
          // the strafe across the field after the launch: about 3.4 m, far from the start (where
          // a wrong radius's error is largest), short of the far wall
          double strafe = 3.4 / stickSpeedMps(cruise);
          boolean mirror = v.chance(0.5, "mirrored path");
          double side = mirror ? -1 : 1;
          s.realtime()
              .timeoutS(60)
              .world(w -> w.gamePieces(false).inPickupZone(null).startPose(new Pose2d(0.8, mirror ? 4.8 : 1.2, Rotation2d.kZero)))
              .script(
                  ds -> {
                    // the full-speed launch along +x (the Launch Test), then the driver takes over
                    launchTest(ds);
                    ds.disable().waitS(0.3).enable().waitS(0.6);
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, -cruise * side).waitS(strafe); // strafe across
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, 0).waitS(0.4);
                    ds.axis(Xbox.DRIVER, Xbox.RIGHT_X, -0.6).waitS(0.8).axis(Xbox.DRIVER, Xbox.RIGHT_X, 0).waitS(0.4);
                    ds.mark("back").axis(Xbox.DRIVER, Xbox.LEFT_Y, cruise).waitS(back); // the long drive back along -x
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_Y, 0).waitS(0.4).mark("back:end");
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, cruise * side).waitS(1.0); // and back toward the wall
                    ds.axis(Xbox.DRIVER, Xbox.LEFT_X, 0).waitS(1.0).mark("end");
                  });
        });

    auto(c, "drive-ff", "Drive FF Characterization", 18.0, new Pose2d(0.8, 3.0, Rotation2d.kZero));
    auto(c, "steer-ff", "Steer FF Characterization", 25.0, new Pose2d(4.0, 3.0, Rotation2d.kZero));
    auto(c, "wheel-radius", "Wheel Radius Characterization", 20.0, new Pose2d(4.0, 3.0, Rotation2d.kZero));

    c.metric("3.3.2-drive-ff", run -> gains(run, true));
    c.metric("3.3.2-steer-ff", run -> gains(run, false));
    c.metric("3.3.3-radius", Scenarios::radius);
    c.metric("3.3.4-slip", Scenarios::slip);
    c.metric("3.3.5-ghost", Scenarios::ghost);
  }

  // ---------------------------------------------------------------- the robot's constants

  /** The front-left module's constants from the robot's TunerConstants (every module shares them). */
  static Object moduleConstants() throws ReflectiveOperationException {
    Class<?> tc = Class.forName("frc.robot.generated.TunerConstants", true, Thread.currentThread().getContextClassLoader());
    return tc.getField("FrontLeft").get(null);
  }

  static double field(Object o, String name) throws ReflectiveOperationException {
    Field f = o.getClass().getField(name);
    return ((Number) f.get(o)).doubleValue();
  }

  /** The speeds each feedforward is compared over: drive in wheel rot/s, steer in module rot/s. */
  static final double DRIVE_LOW = 0.5, DRIVE_HIGH = 12.0, STEER_LOW = 0.25, STEER_HIGH = 4.0;

  /**
   * How far the feedforward the Talons compute (kS + kV × speed) is from what the drivetrain really
   * needs, worst over the speeds the motors run at (drive 0.5–12 wheel rot/s ≈ 0.16–3.9 m/s, steer
   * 0.25–4 module rot/s), in % of the true volts. A feedforward line is checked rather than kS and
   * kV one by one: a slow-ramp fit trades a little kS for a little kV and still gives the right
   * volts, and the volts are what the Talon uses.
   */
  static Measurement gains(RunContext run, boolean drive) {
    try {
      Object m = moduleConstants();
      Object slot = m.getClass().getField(drive ? "DriveMotorGains" : "SteerMotorGains").get(m);
      double ks = field(slot, "kS"), kv = field(slot, "kV");
      double tks = drive ? TRUTH.driveKs() : TRUTH.steerKs(), tkv = drive ? TRUTH.driveKv() : TRUTH.steerKv();
      double lo = drive ? DRIVE_LOW : STEER_LOW, hi = drive ? DRIVE_HIGH : STEER_HIGH;
      double eLow = 100 * Math.abs((ks + kv * lo) - (tks + tkv * lo)) / (tks + tkv * lo);
      double eHigh = 100 * Math.abs((ks + kv * hi) - (tks + tkv * hi)) / (tks + tkv * hi);
      Measurement r = Measurement.of(Math.max(eLow, eHigh))
          .note(String.format("%s kS %.4f V, kV %.4f V/(rot/s): %.1f %% off at %.2f rot/s, %.1f %% at %.0f rot/s",
              drive ? "drive" : "steer", ks, kv, eLow, lo, eHigh, hi));
      if (drive && ks == 0.0) r.pattern("no-ks");
      else if (!drive && ks == 0.1 && kv == 1.91) r.pattern("defaults"); // the swerve generator's
      else if (eHigh > eLow) r.pattern("kv-off");
      return r;
    } catch (ReflectiveOperationException | RuntimeException e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("couldn't read TunerConstants: " + e);
    }
  }

  /** |the robot's wheel radius − the true one|, in mm. */
  static Measurement radius(RunContext run) {
    try {
      double r = field(moduleConstants(), "WheelRadius");
      double err = Math.abs(r - TRUTH.wheelRadiusM()) * 1000.0;
      Measurement m = Measurement.of(err).note(String.format("wheel radius %.5f m (true %.5f m)", r, TRUTH.wheelRadiusM()));
      if (Math.abs(r - RobotSpec.course().num("drivetrain.wheelRadiusM")) < 1e-6) m.pattern("nominal-radius");
      return m;
    } catch (ReflectiveOperationException | RuntimeException e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("couldn't read TunerConstants: " + e);
    }
  }

  // ---------------------------------------------------------------- slip and the ghost

  /**
   * Peak sustained true wheel slip (the four wheels' mean |slip|, averaged over {@value
   * #SLIP_AVG_S} s) while the launch test accelerates: its first {@value #LAUNCH_WINDOW_S} s, before the stop (a hard stop from full speed skids whatever the current
   * limit; that's not what this check is about).
   */
  static Measurement slip(RunContext run) {
    double a = run.markS("go"), b = a + LAUNCH_WINDOW_S;
    double speed = run.truth("Drive/SpeedMps", a, run.markS("end"), 0.01).max();
    Graph g = new Graph("Launch test: true wheel slip and speed", "m/s")
        .add(run.truth(SLIP, a - 0.2, run.markS("end"), 0.005).map("World/Drive/MaxSlipMps", x -> x), Graph.Style.TRUTH)
        .add(run.truth("Drive/SpeedMps", a - 0.2, run.markS("end"), 0.01).map("World/Drive/SpeedMps", x -> x), Graph.Style.OTHER)
        .limitLine(true);
    Measurement slow = slowMachine(run, a, b);
    if (slow != null) return slow.graph(g);
    if (speed < 2.0) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .window(a, b)
          .note(noLaunch(speed))
          .pattern("no-launch");
    }
    // the four wheels' slip together (a launch that slips skids them all; one wheel's blip isn't
    // the launch), and slip that lasts: averaged over SLIP_AVG_S, leaving out stalls
    List<double[]> stalls = stalls(run, a, b);
    TimeSeries sl = run.truth(SLIP, a, b, 0.001);
    double[] v = new double[sl.t().length];
    for (String mod : new String[] {"FL", "FR", "BL", "BR"}) {
      double[] w = run.truth("Drive/" + mod + "/SlipMps", a, b, 0.001).v();
      for (int i = 0; i < Math.min(v.length, w.length); i++) v[i] += Math.abs(w[i]) / 4;
    }
    int n = (int) Math.round(SLIP_AVG_S / 0.001);
    double peak = 0, sum = 0;
    int count = 0;
    for (int i = 0; i < v.length; i++) {
      boolean in = inside(stalls, sl.t()[i]);
      sum += in ? 0 : Math.abs(v[i]);
      count += in ? 0 : 1;
      if (i >= n) {
        boolean outIn = inside(stalls, sl.t()[i - n]);
        sum -= outIn ? 0 : Math.abs(v[i - n]);
        count -= outIn ? 0 : 1;
      }
      if (i >= n - 1 && count > n / 2) peak = Math.max(peak, sum / count);
    }
    Measurement m = Measurement.of(peak).window(a, b).graph(g);
    if (!stalls.isEmpty()) m.note(stallNote(stalls));
    double amps = 0;
    for (String mod : new String[] {"FL", "FR", "BL", "BR"}) {
      amps = Math.max(amps, Metrics.sustainedPeakAbs(run, "Drive/" + mod + "/DriveCurrentAmps", a, b, 0.05)[0]);
    }
    if (peak > 0.1 && amps > TRUTH.slipCurrentAmps()) m.pattern("current-above-grip");
    return m;
  }

  /** Worst distance between the robot's odometry and the true pose over the driven path. */
  static Measurement ghost(RunContext run) {
    double a = run.markS("go"), b = run.markS("end");
    Measurement slow = slowMachine(run, a, b);
    if (slow != null) return slow;
    double launchSpeed = run.truth("Drive/SpeedMps", a, run.markS("launched"), 0.01).max();
    if (launchSpeed < 2.0) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(a, run.markS("launched"))
          .note(noLaunch(launchSpeed))
          .pattern("no-launch");
    }
    // the odometry error, less what any stall of the grading machine added (see stalls())
    List<double[]> stalls = stalls(run, a, b);
    TimeSeries raw = DriveMetrics.poseError(run, ODOMETRY, 0.04).window(a - 0.5, b);
    double[] adj = new double[raw.t().length];
    double worst = 0, at = a;
    for (int i = 0; i < adj.length; i++) {
      double t = raw.t()[i], minus = 0;
      for (double[] st : stalls) {
        if (st[1] <= t) minus += Math.max(0, raw.at(st[1]) - raw.at(st[0]));
      }
      adj[i] = inside(stalls, t) ? Double.NaN : Math.max(0, raw.v()[i] - minus);
      if (t >= a && adj[i] > worst) {
        worst = adj[i];
        at = t;
      }
    }
    double[] e = {worst, at};
    TimeSeries err = new TimeSeries(ODOMETRY + " error (m)", raw.t(), adj);
    Graph g = new Graph("Odometry vs truth over the path (the ghost's distance from the robot)", "m")
        .add(err, Graph.Style.MEASURED)
        .add(run.truth(SLIP, a - 0.5, b, 0.01).map("World/Drive/MaxSlipMps (m/s)", x -> x), Graph.Style.OTHER)
        .limitLine(true);
    Measurement m = Measurement.of(e[0]).window(Math.max(a, e[1] - 1.0), Math.min(b, e[1] + 0.5)).graph(g);
    // which made it: the radius (odometry's distance off by a fixed ratio on the long drive back)
    // or slip (the wheels slipping on the launch)?
    double ratio = distanceRatio(run, run.markS("back"), run.markS("back:end"));
    double slipPeak = Metrics.peakAbs(run, SLIP, a, a + LAUNCH_WINDOW_S);
    m.note(String.format("odometry/true distance on the long drive %.4f; peak slip on the launch %.2f m/s", ratio, slipPeak)
        + (stalls.isEmpty() ? "" : "; " + stallNote(stalls)));
    if (Math.abs(ratio - 1) > 0.01) m.pattern("radius");
    else if (slipPeak > 0.2) m.pattern("slip");
    return m;
  }

  /** A robot loop longer than this (ms) is the grading machine stalling, not the robot's code. */
  static final double STALL_MS = 60.0;

  /**
   * Spans of the run hit by a stall of the machine running the grade: a robot loop over {@value
   * #STALL_MS} ms ({@code LoggedRobot/FullCycleMS}) while the robot is moving, from 0.3 s before it
   * (the other threads starve first) to 0.3 s after. A long stall lets the Talons' enable time out
   * (100 ms) and the moving robot skids to a stop, which no constant in the student's code causes;
   * on a busy CI runner it happens now and then. Stalls while standing still (the first enabled
   * loop is often slow) don't count. Returns {from, to} pairs in run seconds.
   */
  static List<double[]> stalls(RunContext run, double from, double to) {
    List<double[]> out = new ArrayList<>();
    TimeSeries c = run.logged("LoggedRobot/FullCycleMS");
    if (c == null) return out;
    for (int i = 0; i < c.t().length; i++) {
      double t = c.t()[i];
      if (c.v()[i] <= STALL_MS || t < from - 0.3 || t > to) continue;
      if (run.truthAt("Drive/SpeedMps", t) < 0.5) continue;
      out.add(new double[] {t - 0.3, t + c.v()[i] / 1000.0 + 0.3});
    }
    return out;
  }

  static boolean inside(List<double[]> spans, double t) {
    for (double[] sp : spans) if (t >= sp[0] && t <= sp[1]) return true;
    return false;
  }

  /**
   * Fails loudly (+∞, with the reason) when the drive's physics dropped time between {@code a} and
   * {@code b}: the machine running the grade couldn't keep real time, so the wheels' grip and the
   * Talons' control ran out of step. A re-run on a free machine measures it. Null when it kept up.
   */
  static Measurement slowMachine(RunContext run, double a, double b) {
    double dropped = run.truthAt("Drive/DroppedSeconds", b) - run.truthAt("Drive/DroppedSeconds", a);
    if (!(dropped > 0.005)) return null;
    return Measurement.of(Double.POSITIVE_INFINITY)
        .window(a, b)
        .note(String.format("not measured: the grading machine ran the simulator %.0f ms behind real time here (a busy machine, not your code); the re-run decides", dropped * 1000));
  }

  static String noLaunch(double topSpeed) {
    return topSpeed < 0.3
        ? "the robot never launched: is \"Launch Test\" in the auto chooser (DriveCharacterization.addTo)?"
        : String.format("the launch test reached only %.1f m/s (a slip current far too low, or a busy grading machine)", topSpeed);
  }

  static String stallNote(List<double[]> spans) {
    StringBuilder b = new StringBuilder("not counted: the grading machine stalled the robot loop at");
    for (double[] sp : spans) b.append(String.format(" %.2f s", sp[0] + 0.3));
    return b.toString();
  }

  /** How far the odometry says the robot went between two times, over how far it really went. */
  static double distanceRatio(RunContext run, double from, double to) {
    TimeSeries x = run.logged(ODOMETRY + "/x"), y = run.logged(ODOMETRY + "/y");
    double ox = x.at(to) - x.at(from), oy = y.at(to) - y.at(from);
    double tx = run.truthAt("Drive/XMeters", to - 0.02) - run.truthAt("Drive/XMeters", from - 0.02);
    double ty = run.truthAt("Drive/YMeters", to - 0.02) - run.truthAt("Drive/YMeters", from - 0.02);
    double t = Math.hypot(tx, ty);
    return t < 0.5 ? Double.NaN : Math.hypot(ox, oy) / t;
  }
}
