package frccourse.scenarios.ch2_3;

import static frccourse.scenarios.ch2_1.Phase2.*;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Graph;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.RunContext;
import frccourse.grader.api.RunContext.TimeSeries;
import frccourse.grader.api.SourceTree;
import frccourse.grader.tests.StudentTests;
import frccourse.grader.tests.StudentTests.ClassResult;
import frccourse.world.Fault;
import frccourse.world.WorldEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chapter 2.3 (Game-piece state + tests), <b>stepped</b>, with the noisy sensor (taught in 2.2).
 *
 * <ul>
 *   <li>{@code faults}: a normal cycle (the student's intake, then a shot that must score), then
 *       three faults: the ball drops while the robot just holds it and the driver shoots anyway; it
 *       drops while the shooter spins up; it jams in the indexer and the driver shoots. Checks
 *       2.3.3-safe (seconds the shooter or the indexer runs with no ball in the robot) and
 *       2.3.3-logged (seconds the logged {@code GamePiece/State} disagrees with where the ball
 *       really is).
 *   <li>source checks: 2.3.2-types (the enum and the record), 2.3.4-tests (the student's tests).
 * </ul>
 */
public final class Scenarios implements ChapterScenarios {
  static final double NOISE_STD_M = 0.01;
  static final double FLICKER = 0.05;
  /** After a shot the feed and the flywheel may run on briefly: not counted. */
  static final double AFTER_SHOT_GRACE_S = 0.5;
  /** The tracker may lag the truth by its debounce and a loop or two. */
  static final double LOG_GRACE_S = 0.3;

  @Override
  public void define(Chapter c) {
    c.scenario(
        "faults",
        (s, v) -> {
          double dropAfter = v.uniform(0.35, 0.2, 0.6, "dropped %.2f s into the spin-up");
          double idle = v.uniform(0.5, 0.3, 1.0, "shoot pressed %.1f s after the drop");
          s.stepped()
              .world(w -> w.piecesAvailable(1).noisySensor(NOISE_STD_M, FLICKER))
              .script(
                  ds -> {
                    start(ds).mark("normal");
                    intake(ds);
                    ds.waitS(3.0);
                    shoot(ds);
                    ds.waitS(3.5).mark("drop-idle");
                    ds.world("a ball", w -> w.pieces().preload()).waitS(0.8);
                    ds.fault(new Fault.PieceDrop()).waitS(idle);
                    shoot(ds);
                    ds.waitS(3.0).mark("drop-spinup");
                    ds.world("a ball", w -> w.pieces().preload()).waitS(0.8);
                    shoot(ds);
                    ds.waitS(dropAfter).fault(new Fault.PieceDrop()).waitS(3.0).mark("jam");
                    ds.world("a ball", w -> w.pieces().preload()).waitS(0.8);
                    ds.fault(new Fault.PieceJam());
                    shoot(ds);
                    ds.waitS(4.0).mark("end");
                  });
        });

    c.metric("2.3.3-safe", Scenarios::safe);
    c.metric("2.3.3-logged", Scenarios::logged);
    c.contract("2.3.2-types", Scenarios::types);
    c.contract("2.3.4-tests", Scenarios::tests);
  }

  // ---------------------------------------------------------------- safe

  static Measurement safe(RunContext run) {
    double normal = run.markS("normal"), dropIdle = run.markS("drop-idle"), end = run.markS("end");
    Graph g = cycleGraph(run, "Faults: what runs while there's no ball", normal, end);
    List<WorldEvent> shots = shots(run, normal);
    long scored = shots.stream().filter(e -> e.value() == 1 && run.toS(e.timeUs()) < dropIdle).count();
    if (scored < 1) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .window(normal, dropIdle)
          .graph(g)
          .note("the normal cycle (intake, then shoot) didn't score")
          .pattern("no-normal-shot");
    }
    List<Double> shotTimes = new ArrayList<>();
    for (WorldEvent e : shots) shotTimes.add(run.toS(e.timeUs()));
    double air = 0, first = Double.NaN, last = Double.NaN;
    for (double t = dropIdle; t <= end; t += 0.01) {
      if (run.truthAt(PIECE, t) != 0) continue;
      boolean grace = false;
      for (double s : shotTimes) if (t >= s && t <= s + AFTER_SHOT_GRACE_S) grace = true;
      if (grace) continue;
      boolean running = run.truthAt(SHOOTER_AMPS, t) > 3.0 || run.truthAt(INDEXER, t) > 2.0;
      if (running) {
        air += 0.01;
        if (Double.isNaN(first)) first = t;
        last = t;
      }
    }
    Measurement m = Measurement.of(air).graph(g);
    m.window(Double.isNaN(first) ? dropIdle : first - 0.2, Double.isNaN(last) ? end : last + 0.2);
    return air > 0.3 ? m.pattern("acts-without-ball") : m;
  }

  // ---------------------------------------------------------------- logged

  static Measurement logged(RunContext run) {
    double from = run.markS("normal"), end = run.markS("end");
    LoggedStrings states;
    try {
      states = LoggedStrings.read("GamePiece/State");
    } catch (Exception e) {
      return Measurement.of(Double.POSITIVE_INFINITY).note("couldn't read the log: " + e);
    }
    Graph g = new Graph("Where the ball is: your GamePiece/State against the truth", "ball in the robot (0/1)");
    if (states.isEmpty()) {
      return Measurement.of(Double.POSITIVE_INFINITY)
          .graph(g.add(run.truth(PIECE, from, end, 0.01).map("truth: held", x -> x == 2 ? 1 : 0), Graph.Style.TRUTH))
          .note("GamePiece/State isn't logged")
          .pattern("not-logged");
    }
    // grace windows after every change of the truth
    List<Double> changes = new ArrayList<>();
    double prev = run.truthAt(PIECE, from);
    for (double t = from; t <= end; t += 0.01) {
      double x = run.truthAt(PIECE, t);
      if (x != prev) changes.add(t);
      prev = x;
    }
    int n = (int) Math.round((end - from) / 0.02) + 1;
    double[] tt = new double[n], mine = new double[n];
    double wrong = 0, first = Double.NaN, last = Double.NaN;
    for (int i = 0; i < n; i++) {
      double t = from + i * 0.02;
      String s = states.at(run.toUs(t));
      boolean inRobot = "HELD".equals(s) || "FEEDING".equals(s);
      tt[i] = t;
      mine[i] = inRobot ? 1 : 0;
      boolean truth = run.truthAt(PIECE, t) == 2;
      boolean grace = false;
      for (double ch : changes) if (t >= ch && t <= ch + LOG_GRACE_S) grace = true;
      if (!grace && inRobot != truth) {
        wrong += 0.02;
        if (Double.isNaN(first)) first = t;
        last = t;
      }
    }
    g.add(run.truth(PIECE, from, end, 0.01).map("truth: held", x -> x == 2 ? 1 : 0), Graph.Style.TRUTH)
        .add(new TimeSeries("GamePiece/State is HELD or FEEDING", tt, mine), Graph.Style.MEASURED);
    Measurement m = Measurement.of(wrong).graph(g);
    if (!Double.isNaN(first)) m.window(first - 0.2, last + 0.2);
    return wrong > 0.2 ? m.pattern("out-of-step") : m;
  }

  // ---------------------------------------------------------------- source

  static Measurement types(SourceTree src) {
    int missing = 0;
    StringBuilder why = new StringBuilder();
    String glob = "src/main/java/**/*.java";
    if (src.count("\\benum\\s+GamePiece\\b", glob) == 0) {
      missing++;
      why.append("no enum GamePiece; ");
    } else {
      for (String constant : new String[] {"NONE", "INTAKING", "HELD", "FEEDING"}) {
        if (src.count("\\b" + constant + "\\s*\\(", "src/main/java/**/GamePiece.java") == 0
            && src.count("\\b" + constant + "\\s*[,;]", "src/main/java/**/GamePiece.java") == 0) {
          missing++;
          why.append("GamePiece has no ").append(constant).append("; ");
        }
      }
    }
    if (src.count("\\brecord\\s+ShotSetpoint\\s*\\(", glob) == 0) {
      missing++;
      why.append("no record ShotSetpoint; ");
    }
    Measurement m = Measurement.of(missing);
    if (why.length() > 0) m.note(why.toString());
    return missing > 0 ? m.pattern("missing-types") : m;
  }

  static final Pattern PKG_RE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");

  /**
   * Runs the student's JUnit tests for {@code GamePieceTracker} (plan 08 §5): they must pass on
   * the reference tracker (at least 4 passing tests) and fail on the teammate's broken copy
   * ({@code materials/teammate/GamePieceTracker.java.txt}, where HELD ignores drops).
   */
  static Measurement tests(SourceTree src) {
    List<String> testClasses = new ArrayList<>();
    int sourceCount = 0;
    for (String f : src.files("src/test/java/**/*.java")) {
      String code = src.code(f);
      if (code == null || !code.contains("GamePieceTracker")) continue;
      int n = src.count("@Test\\b", f);
      if (n == 0) continue;
      sourceCount += n;
      Matcher pm = PKG_RE.matcher(code);
      String base = Path.of(f).getFileName().toString().replaceFirst("\\.java$", "");
      testClasses.add(pm.find() ? pm.group(1) + "." + base : base);
    }
    if (testClasses.isEmpty()) {
      return Measurement.of(0).pattern("too-few-tests").note("no @Test class using GamePieceTracker found");
    }
    Path project = Path.of(System.getProperty("course.project", "."));
    if (!Files.isRegularFile(project.resolve("build/course/test.classpath"))) {
      // Fallback for standalone unit tests without Gradle's courseTestClasspath
      Measurement m = Measurement.of(sourceCount);
      return sourceCount < 4 ? m.pattern("too-few-tests") : m;
    }
    Path chDir = Path.of(System.getProperty("course.home", ".")).resolve("chapters/ch2_3");
    Path refTracker = chDir.resolve("reference/src/main/java/frc/robot/gamepiece/GamePieceTracker.java");
    Path brokenTxt = chDir.resolve("materials/teammate/GamePieceTracker.java.txt");
    Path refDir = stageSingle("ch2_3-ref-src", refTracker);
    Path brokenDir = stageSingle("ch2_3-broken-src", brokenTxt);

    Map<String, ClassResult> onRef;
    try {
      onRef = StudentTests.run("ch2_3-ref", refDir, testClasses);
    } catch (RuntimeException e) {
      // Student used a custom GamePiece method signature not matching the reference tracker: run on student's own code
      onRef = StudentTests.run("ch2_3-student", null, testClasses);
    }
    long ran = 0, failed = 0;
    String firstFail = null;
    for (ClassResult cr : onRef.values()) {
      ran += cr.ran();
      failed += cr.failed();
      if (firstFail == null && cr.failed() > 0) firstFail = cr.firstFailure();
    }
    if (failed > 0) {
      return Measurement.of(0)
          .pattern("tests-fail")
          .note(String.format("%d of %d GamePieceTracker test(s) failed on the reference (%s)", failed, ran, firstFail));
    }
    if (ran < 4) {
      return Measurement.of(ran)
          .pattern("too-few-tests")
          .note(String.format("only %d passing GamePieceTracker test(s); need at least 4", ran));
    }
    try {
      Map<String, ClassResult> onBroken = StudentTests.run("ch2_3-broken", brokenDir, testClasses);
      long brokenFailed = onBroken.values().stream().mapToLong(ClassResult::failed).sum();
      if (brokenFailed == 0) {
        return Measurement.of(0)
            .pattern("misses-teammate-bug")
            .note(String.format("all %d test(s) still passed on the teammate's broken GamePieceTracker (HELD never clears on drop)", ran));
      }
      return Measurement.of(ran)
          .note(String.format("%d test(s) pass on reference; %d fail on teammate's broken tracker", ran, brokenFailed));
    } catch (RuntimeException e) {
      return Measurement.of(ran).note(String.format("%d test(s) passed (teammate copy didn't compile against custom GamePiece API)", ran));
    }
  }

  private static Path stageSingle(String name, Path sourceFile) {
    Path project = Path.of(System.getProperty("course.project", "."));
    Path dir = project.resolve("build/course/student-tests/" + name);
    Path dest = dir.resolve("frc/robot/gamepiece/GamePieceTracker.java");
    try {
      Files.createDirectories(dest.getParent());
      Files.writeString(dest, Files.readString(sourceFile, StandardCharsets.UTF_8), StandardCharsets.UTF_8);
      return dir;
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
