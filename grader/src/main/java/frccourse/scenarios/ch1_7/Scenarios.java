package frccourse.scenarios.ch1_7;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.SourceTree;
import frccourse.grader.api.Xbox;
import frccourse.grader.log.WpilogData;
import frccourse.world.ArmTruth;
import frccourse.world.RobotSpec;
import frccourse.world.physics.ArmPhysics;
import frccourse.world.physics.Motor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Chapter 1.7 (Make the sim match). No simulation of the student's robot code: the check is
 * source-only. It reads the student's {@code src/main/deploy/sim-config.json} (the arm's mass,
 * centre of mass, friction, viscous drag and gearbox efficiency) and the chapter's robot log
 * ({@link #LOG}, the grader's own copy), and for every SysId test in the log drives the course's
 * arm model ({@code ArmPhysics}, the same one the world runs) with the log's own {@code
 * Arm/AppliedVolts}, from the log's angle and speed at the start of the test. Check 1.7.2-match:
 * the RMS difference between the simulated angle and the log's {@code Arm/PositionDegrees}.
 *
 * <p>The log is a perturbed-sim stand-in until the author records the real course robot: {@code
 * record} is how it's made ({@code tools/make_robot_log.py}: M1's reference self-test in a world
 * whose arm is {@link #STAND_IN}).
 */
public final class Scenarios implements ChapterScenarios {
  /** The robot log, relative to the chapter folder. */
  public static final String LOG = "materials/robot-logs/reference-robot-m1.wpilog";

  /** The sim-config file in the student's repo. */
  public static final String CONFIG = "src/main/deploy/sim-config.json";

  /**
   * The stand-in "reference robot": the as-built arm (1.5) after a season: its gearbox lost 15 %
   * and its bearings and chain rub more. Students never see these numbers; they fit them.
   */
  public static final ArmTruth STAND_IN = new ArmTruth(5.6, 0.27, 1.8, 0.35, 0.85);

  @Override
  public void define(Chapter c) {
    c.scenario(
        "record",
        (s, v) ->
            s.realtime()
                .timeoutS(120)
                .world(w -> w.gamePieces(false).randomBoot(true).armTruth(STAND_IN).recordSeconds(80, 2))
                .script(ds -> ds.enable().waitS(0.5).mark("start").press(Xbox.BACK).waitS(40).mark("end")));

    c.contract("1.7.2-match", Scenarios::match);
  }

  /** One SysId test in the log: its name and its first and last robot loop (FPGA µs). */
  record Test(String state, long fromUs, long toUs) {}

  static List<Test> tests(WpilogData log) {
    List<Test> out = new ArrayList<>();
    List<WpilogData.Text> st = log.texts("Arm/SysIdState");
    List<Long> loops = log.loopTimes();
    long end = loops.isEmpty() ? 0 : loops.get(loops.size() - 1);
    for (int i = 0; i < st.size(); i++) {
      String s = st.get(i).value();
      if (s == null || s.isBlank() || s.equals("none")) continue;
      out.add(new Test(s, st.get(i).t(), i + 1 < st.size() ? st.get(i + 1).t() : end));
    }
    return out;
  }

  /** The arm a sim-config describes, or null with the reason in {@code why[0]}. */
  static ArmTruth readConfig(Path file, String[] why) {
    try {
      JsonNode arm = new ObjectMapper().readTree(Files.readAllBytes(file)).path("arm");
      ArmTruth t =
          new ArmTruth(
              arm.path("massKg").asDouble(Double.NaN),
              arm.path("centerOfMassM").asDouble(Double.NaN),
              arm.path("frictionNm").asDouble(Double.NaN),
              arm.path("viscousNmPerRadPerSec").asDouble(Double.NaN),
              arm.path("gearboxEfficiency").asDouble(Double.NaN));
      if (!(t.massKg() > 0 && t.centerOfMassM() > 0 && t.frictionNm() >= 0 && t.viscousNmPerRadPerSec() >= 0
          && t.gearboxEfficiency() > 0 && t.gearboxEfficiency() <= 1)) {
        why[0] = "a number in sim-config.json is missing or not physical: " + t;
        return null;
      }
      return t;
    } catch (Exception e) {
      why[0] = "can't read " + CONFIG + ": " + e.getMessage();
      return null;
    }
  }

  /** The log's samples of one test and the simulated angles: rows {tUs, logged, simulated}. */
  static List<double[]> replay(RobotSpec spec, ArmTruth t, WpilogData log, Test test) {
    WpilogData.Series pos = log.get(log.resolve("Arm/PositionDegrees"));
    WpilogData.Series vel = log.get(log.resolve("Arm/VelocityDegPerSec"));
    WpilogData.Series volts = log.get(log.resolve("Arm/AppliedVolts"));
    RobotSpec.Arm a = spec.arm();
    ArmPhysics phys =
        new ArmPhysics(
            new ArmPhysics.Params(
                Motor.krakenX60(false), // the robot's SysId requests run FOC off
                1,
                a.gearRatio(),
                t.massKg(),
                t.centerOfMassM(),
                t.massKg() * a.lengthM() * a.lengthM() / 3.0,
                t.frictionNm(),
                t.viscousNmPerRadPerSec(),
                Math.toRadians(a.hardStopMinDeg()),
                Math.toRadians(a.hardStopMaxDeg()),
                t.gearboxEfficiency()),
            Math.toRadians(pos.at(test.fromUs())));
    phys.setState(Math.toRadians(pos.at(test.fromUs())), Math.toRadians(vel.at(test.fromUs())));
    List<double[]> rows = new ArrayList<>();
    List<Long> loops = new ArrayList<>();
    for (long us : log.loopTimes()) if (us >= test.fromUs() && us <= test.toUs()) loops.add(us);
    double[] v = new double[1];
    for (int i = 0; i + 1 < loops.size(); i++) {
      v[0] = volts.at(loops.get(i));
      if (Double.isNaN(v[0])) v[0] = 0;
      phys.step((loops.get(i + 1) - loops.get(i)) / 1e6, v);
      rows.add(new double[] {loops.get(i + 1), pos.at(loops.get(i + 1)), Math.toDegrees(phys.angleRad())});
    }
    return rows;
  }

  static Measurement match(SourceTree src, Path chapterDir) {
    String[] why = {null};
    ArmTruth cfg = readConfig(src.root().resolve(CONFIG), why);
    if (cfg == null) return Measurement.of(Double.POSITIVE_INFINITY).pattern("bad-config").note(why[0]);
    WpilogData log;
    try {
      log = WpilogData.read(chapterDir.resolve(LOG).toString());
    } catch (Exception e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("the chapter's robot log is missing: " + e.getMessage());
    }
    RobotSpec spec = RobotSpec.course();
    List<Test> tests = tests(log);
    if (tests.isEmpty()) return Measurement.of(Double.POSITIVE_INFINITY).note("no SysId test in the robot log");
    long t0 = tests.get(0).fromUs();
    double sum = 0, signed = 0;
    int n = 0;
    List<double[]> logged = new ArrayList<>(), sim = new ArrayList<>(), nominal = new ArrayList<>(), volts = new ArrayList<>();
    WpilogData.Series vs = log.get(log.resolve("Arm/AppliedVolts"));
    ArmTruth nom = ArmTruth.nominal(spec);
    for (Test test : tests) {
      double dir = test.state().endsWith("forward") ? 1 : -1;
      List<double[]> rows = replay(spec, cfg, log, test);
      List<double[]> rowsNom = replay(spec, nom, log, test);
      for (int i = 0; i < rows.size(); i++) {
        double[] r = rows.get(i);
        double e = r[2] - r[1];
        sum += e * e;
        signed += dir * e;
        n++;
        double s = (r[0] - t0) / 1e6;
        logged.add(new double[] {s, r[1]});
        sim.add(new double[] {s, r[2]});
        nominal.add(new double[] {s, rowsNom.get(i)[2]});
        volts.add(new double[] {s, vs.at((long) r[0]) * 10});
      }
      // a gap between tests, so the graph doesn't join them
      double gap = (test.toUs() - t0) / 1e6 + 0.01;
      for (List<double[]> l : List.of(logged, sim, nominal, volts)) l.add(new double[] {gap, Double.NaN});
    }
    double rms = n == 0 ? Double.POSITIVE_INFINITY : Math.sqrt(sum / n);
    Graph g =
        new Graph("The robot log's SysId tests: the robot's arm vs your sim-config's, same voltages", "angle (deg), volts x 10")
            .add(series("robot log: Arm/PositionDegrees", logged), Graph.Style.TRUTH)
            .add(series("sim with your sim-config.json", sim), Graph.Style.MEASURED)
            .add(series("sim with the robot spec's numbers", nominal), Graph.Style.OTHER)
            .add(series("robot log: Arm/AppliedVolts x 10", volts), Graph.Style.SETPOINT);
    Measurement m = Measurement.of(rms).graph(g).note(String.format(Locale.ROOT, "RMS %.2f° over %d samples in %d SysId tests; sim-config %s", rms, n, tests.size(), cfg));
    if (sameArm(cfg, nom)) m.pattern("untouched");
    else if (n > 0 && signed / n > 1.0) m.pattern("too-fast");
    else if (n > 0 && signed / n < -1.0) m.pattern("too-slow");
    return m;
  }

  static boolean sameArm(ArmTruth a, ArmTruth b) {
    return Math.abs(a.massKg() - b.massKg()) < 1e-9
        && Math.abs(a.centerOfMassM() - b.centerOfMassM()) < 1e-9
        && Math.abs(a.frictionNm() - b.frictionNm()) < 1e-9
        && Math.abs(a.viscousNmPerRadPerSec() - b.viscousNmPerRadPerSec()) < 1e-9
        && Math.abs(a.gearboxEfficiency() - b.gearboxEfficiency()) < 1e-9;
  }

  static TimeSeries series(String label, List<double[]> pts) {
    double[] t = new double[pts.size()], v = new double[pts.size()];
    for (int i = 0; i < t.length; i++) {
      t[i] = pts.get(i)[0];
      v[i] = pts.get(i)[1];
    }
    return new TimeSeries(label, t, v);
  }
}
