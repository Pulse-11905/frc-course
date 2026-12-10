package frccourse.scenarios.ch4_3;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import edu.wpi.first.math.geometry.Translation2d;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.Xbox;
import frccourse.scenarios.ch4_1.PoseChecks;
import frccourse.world.RobotSpec;
import frccourse.world.WorldEvent;
import frccourse.world.pieces.ShotModel;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chapter 4.3 (Shooting from anywhere): an interpolating distance → RPM table for the high shot,
 * the distance from the pose estimate, and the aim. Real time, vision on.
 *
 * <p>Balls: the robot starts with one; between shots it intakes another where it stands (driver
 * left trigger). The robot never drives to the pickup zone in this chapter, so these scenarios keep
 * the world's Phase 2 default "always in the pickup zone" ({@code inPickupZone(true)}).
 *
 * <p>The robot doesn't drive between shots (drive-to-pose is chapter 4.5): the world moves it
 * ({@code resetPose}, heading kept, so the gyro stays true) and its vision has to find out where it
 * now is. Consecutive positions are close enough in direction that the front camera still sees the
 * goal's tags. Then the "driver" turns it away from the goal with the right stick, and holds POV
 * left (4.3's shoot from anywhere) until the ball leaves.
 *
 * <ul>
 *   <li>{@code shots}: five shots from 1.5–2.8 m. Checks 4.3.3-table (contract: the grader calls
 *       {@code ShotTable.rpmFor} at 1.5–3.0 m and checks each RPM against the world's shot model
 *       without noise), 4.3.3-aim (worst true heading error at a shot), 4.3.4-hits (hit rate).
 *   <li>{@code sweep-once}: the given {@code ShotSweep} (operator POV up) from one distance. Check
 *       4.3.2-sweep.
 *   <li>{@code sweep}: not graded: the given {@code ShotSweep} at 1.5, 2.0, 2.5 and 3.0 m, for the
 *       student's data.
 * </ul>
 *
 * Hidden variations: the five distances and bearings, which way and how far the robot is turned.
 *
 * <p>The shots are Phase 2's: the student's intake (driver left trigger) and {@code Scoring} shot
 * through the superstructure, so every run starts as Phase 2's do ({@link frccourse.scenarios.ch3_2.Scenarios#startSafe}: arm
 * down, home the elevator, stow): an elevator that isn't homed refuses to move and the shot would
 * leave from the bottom, and the interlock refuses homing while the arm is up.
 */
public final class Scenarios implements ChapterScenarios {
  static final Translation2d GOAL = new Translation2d(0.0, 3.0);
  static final String TABLE = "frc.robot.subsystems.shooter.ShotTable";
  /** The high shot's elevator height (robot-spec {@code shots.high}). */
  static final double HIGH_ELEVATOR_M = 0.60;

  static final int SHOTS = 5;
  static final double TABLE_FROM_M = 1.5, TABLE_TO_M = 3.0;
  static final double SWEEP_FIRST_M = 1.5, SWEEP_STEP_M = 0.5;
  static final int SWEEP_DISTANCES = 4, SWEEP_SHOTS = 13;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "shots",
        (s, v) -> {
          double[] d = {
            v.uniform(1.6, 1.5, 1.7, null),
            v.uniform(1.9, 1.8, 2.0, null),
            v.uniform(2.2, 2.1, 2.3, null),
            v.uniform(2.5, 2.3, 2.6, null),
            v.uniform(2.7, 2.6, 2.8, null)
          };
          // Bearing of the robot seen from the goal (0 = straight out from the goal). Each one is
          // within 15° of the last, so after a move the front camera still sees the goal's tags.
          double[] bearing = new double[SHOTS];
          double[] nominalBearing = {-10, 0, 10, 5, -5};
          for (int i = 0; i < SHOTS; i++) {
            bearing[i] =
                i == 0
                    ? v.uniform(nominalBearing[0], -25, 25, null)
                    : clamp(
                        bearing[i - 1] + v.uniform(nominalBearing[i] - nominalBearing[i - 1], -15, 15, null),
                        -30,
                        30);
          }
          // How the driver turns away before each shot: right stick X, which way and how long
          double[] turnSign = new double[SHOTS], turnS = new double[SHOTS];
          for (int i = 0; i < SHOTS; i++) {
            turnSign[i] = v.pick(null, i % 2 == 0 ? 1.0 : -1.0, 1.0, -1.0);
            turnS[i] = v.uniform(0.25, 0.15, 0.35, null);
          }
          if (v.hidden()) {
            double lo = d[0], hi = d[0];
            for (double x : d) {
              lo = Math.min(lo, x);
              hi = Math.max(hi, x);
            }
            v.note(String.format("five shots from %.2f to %.2f m, bearings %.0f° to %.0f°", lo, hi, min(bearing), max(bearing)));
          }
          Pose2d[] at = new Pose2d[SHOTS];
          for (int i = 0; i < SHOTS; i++) {
            Translation2d p = GOAL.plus(new Translation2d(d[i], Rotation2d.fromDegrees(bearing[i])));
            // facing the goal: the cameras see the goal's tags
            at[i] = new Pose2d(p, Rotation2d.fromDegrees(180 + bearing[i]));
          }
          s.realtime()
              .timeoutS(120)
              .world(
                  w ->
                      w.gamePieces(true)
                          .preloadPiece(true)
                          .piecesAvailable(SHOTS)
                          .vision(true)
                          .recordSeconds(110, 2)
                          .startPose(at[0]))
              .script(
                  ds -> {
                    PoseChecks.blue(ds);
                    frccourse.scenarios.ch3_2.Scenarios.startSafe(ds);
                    ds.waitS(0.5);
                    for (int i = 0; i < SHOTS; i++) {
                      final int n = i;
                      if (i > 0) {
                        // a new ball, then the robot is somewhere else (same heading)
                        ds.axis(Xbox.DRIVER, Xbox.LEFT_TRIGGER, 1.0)
                            .waitUntil("ball " + (n + 1) + " held", w -> w.pieces().state().ordinal() == 2, 6.0)
                            .waitS(0.6)
                            .axis(Xbox.DRIVER, Xbox.LEFT_TRIGGER, 0)
                            .world(
                                "the robot is moved to shot " + (n + 1),
                                w -> {
                                  Rotation2d heading = w.drive().pose().getRotation();
                                  w.drive().resetPose(new Pose2d(at[n].getTranslation(), heading));
                                })
                            .waitS(1.5);
                      }
                      turnAway(ds, turnSign[i], turnS[i]);
                      ds.mark("shot" + i)
                          .pov(Xbox.DRIVER, Xbox.POV_LEFT)
                          .waitUntil("shot " + (n + 1), w -> w.pieces().shots() > n, 8.0)
                          .pov(Xbox.DRIVER, Xbox.POV_CENTER)
                          .waitS(0.3);
                    }
                    ds.mark("end");
                  });
        });
    c.metric("4.3.3-table", Scenarios::table);
    c.metric("4.3.3-aim", Scenarios::aim);
    c.metric("4.3.4-hits", Scenarios::hits);

    // 4.3.2: operator POV up runs the given sweep, and its data is logged (one distance, to keep it
    // short)
    c.scenario(
        "sweep-once",
        (s, v) -> {
          double x = v.uniform(2.0, 1.6, 2.6, "the sweep from %.2f m");
          s.realtime()
              .timeoutS(150)
              .world(
                  w ->
                      w.gamePieces(true)
                          .preloadPiece(true)
                          .piecesAvailable(SWEEP_SHOTS + 2)
                          .vision(true)
                          .recordSeconds(140, 5)
                          .startPose(new Pose2d(x, 3.0, Rotation2d.k180deg)))
              .script(
                  ds -> {
                    PoseChecks.blue(ds);
                    frccourse.scenarios.ch3_2.Scenarios.startSafe(ds);
                    sweep(ds.mark("sweep"))
                        .waitUntil(SWEEP_SHOTS + " shots", w -> w.pieces().shots() >= SWEEP_SHOTS, 120)
                        .waitS(0.5)
                        .mark("end");
                  });
        });
    c.metric("4.3.2-sweep", Scenarios::sweepLogged);

    c.scenario(
        "sweep",
        (s, v) -> {
          s.realtime()
              .timeoutS(600)
              .world(
                  w ->
                      w.gamePieces(true)
                          .preloadPiece(true)
                          .piecesAvailable(SWEEP_DISTANCES * SWEEP_SHOTS + 5)
                          .vision(true)
                          .recordSeconds(500, 10)
                          .startPose(new Pose2d(SWEEP_FIRST_M, 3.0, Rotation2d.k180deg)))
              .script(
                  ds -> {
                    PoseChecks.blue(ds);
                    frccourse.scenarios.ch3_2.Scenarios.startSafe(ds);
                    for (int i = 0; i < SWEEP_DISTANCES; i++) {
                      final double x = SWEEP_FIRST_M + i * SWEEP_STEP_M;
                      if (i > 0) {
                        ds.world(
                                "the robot is moved to " + x + " m",
                                w -> w.drive().resetPose(new Pose2d(x, 3.0, w.drive().pose().getRotation())))
                            .waitS(1.5);
                      }
                      final int before = SWEEP_SHOTS * i;
                      sweep(ds.mark("sweep at " + x + " m"))
                          .waitUntil(SWEEP_SHOTS + " shots", w -> w.pieces().shots() >= before + SWEEP_SHOTS, 120);
                    }
                    ds.mark("end");
                  });
        });
  }

  /** Sweep shots that fired with their RPM logged ({@code ShotSweep/Rpm}) just before. */
  static Measurement sweepLogged(RunContext run) {
    List<WorldEvent> shots = run.events("shot");
    RunContext.TimeSeries rpm = run.logged("ShotSweep/Rpm");
    RunContext.TimeSeries dist = run.logged("ShotSweep/DistanceM");
    Graph g =
        new Graph("The sweep: logged RPM and the flywheel", "rpm")
            .add(run.truth("Shooter/Rpm"), Graph.Style.TRUTH);
    if (rpm != null) g.add(rpm, Graph.Style.SETPOINT);
    List<double[]> pts = new ArrayList<>();
    int logged = 0;
    for (WorldEvent e : shots) {
      double t = run.toS(e.timeUs());
      Matcher mm = SHOT.matcher(e.detail());
      double fired = mm.find() ? Double.parseDouble(mm.group(2)) : Double.NaN;
      pts.add(new double[] {t, fired});
      // the RPM the sweep logged for this shot, and the flywheel close to it when the ball left
      if (rpm != null && dist != null && rpm.t().length > 0 && t >= rpm.t()[0] && Math.abs(rpm.at(t) - fired) < 150) {
        logged++;
      }
    }
    g.add("shots (flywheel rpm when the ball left)", Graph.Style.POINTS, col(pts, 0), col(pts, 1));
    Measurement r = Measurement.of(logged).graph(g);
    if (rpm == null || dist == null) return r.note("ShotSweep/Rpm or ShotSweep/DistanceM is not in the log");
    return shots.isEmpty() ? r.pattern("no-sweep") : r;
  }

  /** The operator starts the given sweep: POV up for 0.1 s. */
  static DsScript sweep(DsScript ds) {
    return ds.pov(Xbox.OPERATOR, Xbox.POV_UP).waitS(0.1).pov(Xbox.OPERATOR, Xbox.POV_CENTER);
  }

  /** The driver turns the robot away from the goal: right stick X for a moment, then let go. */
  static void turnAway(DsScript ds, double sign, double seconds) {
    // 0.6 on the template's drive (PoseChecks.stick: the same turn rate through 3.2's profile)
    ds.axis(Xbox.DRIVER, Xbox.RIGHT_X, PoseChecks.stick(0.6 * sign))
        .waitS(seconds)
        .axis(Xbox.DRIVER, Xbox.RIGHT_X, 0)
        .waitS(0.6);
  }

  /** The world's own shot model (what decides a hit), without its noise. */
  static ShotModel model() {
    RobotSpec spec = RobotSpec.course();
    return new ShotModel(
        spec.num("shooter.exitAngleDeg"),
        spec.num("shooter.wheelRadiusM"),
        spec.num("field.goal.lowHeightM"),
        spec.num("field.goal.highHeightM"));
  }

  static Method rpmFor() {
    try {
      return Class.forName(TABLE).getMethod("rpmFor", double.class);
    } catch (ReflectiveOperationException | LinkageError e) {
      return null;
    }
  }

  /** Distances 1.5–3.0 m (every 0.1 m) where the table's RPM doesn't score high (no noise). */
  static Measurement table(RunContext run) {
    Method m = rpmFor();
    if (m == null) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("no public static double ShotTable.rpmFor(double)");
    }
    ShotModel model = model();
    int misses = 0;
    List<double[]> pts = new ArrayList<>(), bad = new ArrayList<>();
    double first = Double.NaN;
    boolean flat = true;
    for (int i = 0; i <= 15; i++) {
      double d = TABLE_FROM_M + 0.1 * i;
      double rpm;
      try {
        rpm = (double) m.invoke(null, d);
      } catch (ReflectiveOperationException | RuntimeException e) {
        return Measurement.of(Double.POSITIVE_INFINITY).note("ShotTable.rpmFor failed: " + e);
      }
      if (Double.isNaN(first)) first = rpm;
      if (Math.abs(rpm - first) > 1) flat = false;
      pts.add(new double[] {d, rpm});
      if (model.shoot(rpm / 60.0, HIGH_ELEVATOR_M, d, 0.0).result() != ShotModel.Result.HIGH) {
        misses++;
        bad.add(new double[] {d, rpm});
      }
    }
    Graph g = bandGraph("ShotTable.rpmFor against the RPMs that score high", 1.4, 3.1);
    g.add("ShotTable.rpmFor", Graph.Style.MEASURED, col(pts, 0), col(pts, 1));
    if (!bad.isEmpty()) g.add("doesn't score high", Graph.Style.POINTS, col(bad, 0), col(bad, 1));
    Measurement r = Measurement.of(misses).graph(g);
    return misses > 0 && flat ? r.pattern("fixed-rpm") : r;
  }

  /** The lowest and highest RPM that score high from each distance (no noise), against distance. */
  static Graph bandGraph(String title, double fromM, double toM) {
    ShotModel model = model();
    List<double[]> lo = new ArrayList<>(), hi = new ArrayList<>();
    for (double d = fromM; d <= toM + 1e-9; d += 0.05) {
      double[] b = band(model, d);
      lo.add(new double[] {d, b[0]});
      hi.add(new double[] {d, b[1]});
    }
    return new Graph(title, "flywheel rpm")
        .xLabel("distance from the robot's center to the goal (m)")
        .add("lowest RPM that scores high", Graph.Style.TRUTH, col(lo, 0), col(lo, 1))
        .add("highest RPM that scores high", Graph.Style.TRUTH, col(hi, 0), col(hi, 1));
  }

  static double[] band(ShotModel model, double d) {
    double lo = Double.NaN, hi = Double.NaN;
    for (double rpm = 2000; rpm <= 7000; rpm += 5) {
      if (model.shoot(rpm / 60.0, HIGH_ELEVATOR_M, d, 0.0).result() == ShotModel.Result.HIGH) {
        if (Double.isNaN(lo)) lo = rpm;
        hi = rpm;
      }
    }
    return new double[] {lo, hi};
  }

  /** Worst true heading error (deg) from "front toward the goal" at the moment of each shot. */
  static Measurement aim(RunContext run) {
    List<WorldEvent> shots = run.events("shot");
    RunContext.TimeSeries x = run.truth("Drive/XMeters"), y = run.truth("Drive/YMeters");
    RunContext.TimeSeries h = run.truth("Drive/HeadingDegrees");
    double[] err = new double[h.t().length];
    for (int i = 0; i < err.length; i++) {
      err[i] = Math.abs(headingError(x.v()[i], y.v()[i], h.v()[i]));
    }
    Graph g =
        new Graph("True heading error from \"front toward the goal\", and the shots", "deg")
            .add("true aim error", Graph.Style.TRUTH, h.t(), err);
    RunContext.TimeSeries logged = run.logged("ShootFromAnywhere/HeadingErrorDeg");
    if (logged != null) g.add(logged.map("ShootFromAnywhere/HeadingErrorDeg (abs)", Math::abs), Graph.Style.MEASURED);
    double worst = 0, at = run.endS();
    List<double[]> pts = new ArrayList<>();
    for (WorldEvent e : shots) {
      double t = run.toS(e.timeUs());
      double eAt =
          Math.abs(
              headingError(
                  run.truthAt("Drive/XMeters", t), run.truthAt("Drive/YMeters", t), run.truthAt("Drive/HeadingDegrees", t)));
      pts.add(new double[] {t, eAt});
      if (eAt >= worst) {
        worst = eAt;
        at = t;
      }
    }
    if (!pts.isEmpty()) g.add("aim error at a shot", Graph.Style.POINTS, col(pts, 0), col(pts, 1));
    g.limitLine(true);
    if (shots.size() < SHOTS) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g)
          .note(shots.size() + " of " + SHOTS + " shots fired")
          .pattern("no-shot");
    }
    Measurement r = Measurement.of(worst).window(at - 1.5, at + 0.3).graph(g);
    return worst > 20 ? r.pattern("no-aim") : r;
  }

  /** Robot heading minus the direction from the robot to the goal, wrapped to ±180°. */
  static double headingError(double x, double y, double headingDeg) {
    double want = Math.toDegrees(Math.atan2(GOAL.getY() - y, GOAL.getX() - x));
    return Math.IEEEremainder(headingDeg - want, 360);
  }

  static final Pattern SHOT = Pattern.compile("^(\\w+): (\\d+) rpm, elevator ([-\\d.]+) m, ([\\d.]+) m from the goal");

  /** Percentage of the five shots that scored high. */
  static Measurement hits(RunContext run) {
    List<WorldEvent> shots = run.events("shot");
    Method m = rpmFor();
    int high = 0;
    boolean distanceOff = false;
    double firstRpm = Double.NaN;
    boolean flat = true;
    List<double[]> hit = new ArrayList<>(), miss = new ArrayList<>();
    List<String> notes = new ArrayList<>();
    for (WorldEvent e : shots) {
      Matcher mm = SHOT.matcher(e.detail());
      if (!mm.find()) continue;
      boolean scored = mm.group(1).equals("high");
      double rpm = Double.parseDouble(mm.group(2));
      double dist = Double.parseDouble(mm.group(4));
      if (scored) high++;
      (scored ? hit : miss).add(new double[] {dist, rpm});
      if (Double.isNaN(firstRpm)) firstRpm = rpm;
      if (Math.abs(rpm - firstRpm) > 80) flat = false;
      // The table's own RPM for the true distance: if the shot's RPM is far from it, the distance
      // the code used wasn't the true one
      if (!scored && m != null) {
        try {
          double want = (double) m.invoke(null, dist);
          if (Math.abs(rpm - want) > 100) distanceOff = true;
        } catch (ReflectiveOperationException | RuntimeException ex) {
          // the table check reports it
        }
      }
      notes.add(e.detail());
    }
    Graph g = bandGraph("The shots: flywheel RPM at the shot against the true distance", 1.4, 3.0);
    // POINTS colors go red, then green
    g.add("missed", Graph.Style.POINTS, col(miss, 0), col(miss, 1));
    g.add("scored high", Graph.Style.POINTS, col(hit, 0), col(hit, 1));
    double rate = 100.0 * high / SHOTS;
    Measurement r = Measurement.of(rate).graph(g).note(String.join(" | ", notes));
    if (shots.size() < SHOTS) return r.pattern("no-shot");
    if (distanceOff) return r.pattern("distance-off");
    if (flat && high < SHOTS) return r.pattern("fixed-rpm");
    return r;
  }

  static double[] col(List<double[]> pts, int k) {
    double[] v = new double[pts.size()];
    for (int i = 0; i < v.length; i++) v[i] = pts.get(i)[k];
    return v;
  }

  static double clamp(double x, double lo, double hi) {
    return Math.max(lo, Math.min(hi, x));
  }

  static double min(double[] a) {
    double r = a[0];
    for (double x : a) r = Math.min(r, x);
    return r;
  }

  static double max(double[] a) {
    double r = a[0];
    for (double x : a) r = Math.max(r, x);
    return r;
  }
}
