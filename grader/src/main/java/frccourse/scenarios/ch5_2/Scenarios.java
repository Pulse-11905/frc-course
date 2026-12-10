package frccourse.scenarios.ch5_2;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.SourceTree;
import frccourse.grader.tests.StudentTests;
import frccourse.grader.tests.StudentTests.ClassResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chapter 5.2 (Find the bug): three excerpts of real 6328 code, each with a real bug (materials,
 * {@code frc.robot.bugs}). The student writes a JUnit test class per excerpt and a generic test
 * helper. No simulation: every check is a contract check run by GradeMain (plan 08 §5, "each test
 * must fail on the real top-team bug and pass on the fix").
 *
 * <ul>
 *   <li>{@code 5.2.3-hopper}, {@code -turn}, {@code -state}: the student's test class runs twice
 *       ({@link StudentTests}), once against the course's pristine buggy copy of the excerpts
 *       (chapters/ch5_2/materials) and once against the fixed copy (chapters/ch5_2/reference), each
 *       compiled and put in front of the student's own classes. 0 = at least one test fails on the
 *       bug and every test passes on the fix.
 *   <li>{@code 5.2.2-generic}: how many of the three test classes use a generic helper (a generic
 *       method or class declared in {@code src/test/java/frc/robot/bugs/}).
 * </ul>
 *
 * Rotating the excerpts (plan: yearly): replace the three classes in materials (buggy) and
 * reference (fixed), the test classes' names in {@link #EXCERPTS}, and the checks in chapter.yml.
 */
public final class Scenarios implements ChapterScenarios {
  static final String PKG = "frc.robot.bugs";
  static final String TEST_DIR = "src/test/java/frc/robot/bugs/";

  /** check id → the excerpt's class (its test class is {@code <class>Test}). */
  static final String[][] EXCERPTS = {
    {"5.2.3-hopper", "HopperDepth"}, {"5.2.3-turn", "TurnLimit"}, {"5.2.3-state", "RobotState"}
  };

  static List<String> testClasses() {
    List<String> out = new ArrayList<>();
    for (String[] e : EXCERPTS) out.add(PKG + "." + e[1] + "Test");
    return out;
  }

  static Path chapterDir() {
    return Path.of(System.getProperty("course.home", ".")).resolve("chapters/ch5_2");
  }

  @Override
  public void define(Chapter c) {
    for (String[] e : EXCERPTS) c.contract(e[0], src -> catches(e[1]));
    c.contract("5.2.2-generic", Scenarios::generic);
  }

  /** 0 when the excerpt's tests fail on the bug and pass on the fix, else 1 (with the reason). */
  static Measurement catches(String excerpt) {
    Path bugs = chapterDir().resolve("materials/src/main/java/frc/robot/bugs");
    Path fixes = chapterDir().resolve("reference/src/main/java/frc/robot/bugs");
    String cls = PKG + "." + excerpt + "Test";
    ClassResult onBug = StudentTests.run("buggy", bugs, testClasses()).get(cls);
    ClassResult onFix = StudentTests.run("fixed", fixes, testClasses()).get(cls);
    if (onBug == null || onFix == null || onBug.missing() || onFix.ran() == 0) {
      return Measurement.of(1).pattern("no-tests").note(excerpt + "Test has no tests the grader could run");
    }
    boolean caught = onBug.failed() > 0;
    boolean passesFix = onFix.failed() == 0;
    String detail =
        String.format(
            "%sTest: %d test(s); on the bug %d failed%s; on the fix %d failed%s",
            excerpt,
            onFix.ran(),
            onBug.failed(),
            caught ? " (" + onBug.firstFailure() + ")" : "",
            onFix.failed(),
            passesFix ? "" : " (" + onFix.firstFailure() + ")");
    Measurement m = Measurement.of(caught && passesFix ? 0 : 1).note(detail);
    if (!caught && !passesFix) return m.pattern("asserts-bug");
    if (!caught) return m.pattern("misses-bug");
    if (!passesFix) return m.pattern("fails-on-fix");
    return m;
  }

  static final Pattern GENERIC_METHOD =
      Pattern.compile("<\\s*[A-Z]\\w*(?:\\s+extends\\s+[^>]+)?(?:\\s*,\\s*[A-Z]\\w*(?:\\s+extends\\s+[^>]+)?)*\\s*>"
          + "\\s+[\\w.<>\\[\\]?, ]+?\\s+(\\w+)\\s*\\(");
  static final Pattern GENERIC_TYPE =
      Pattern.compile("\\b(?:class|record|interface)\\s+(\\w+)\\s*<\\s*[A-Z]\\w*");

  /** How many of the excerpt test classes use a generic helper declared in the tests' package. */
  static Measurement generic(SourceTree src) {
    List<String> files = src.files(TEST_DIR + "*.java");
    Set<String> helpers = new LinkedHashSet<>();
    java.util.Map<String, String> declaredIn = new java.util.HashMap<>();
    for (String f : files) {
      String code = src.code(f);
      for (Pattern p : new Pattern[] {GENERIC_METHOD, GENERIC_TYPE}) {
        Matcher m = p.matcher(code);
        while (m.find()) {
          helpers.add(m.group(1));
          declaredIn.putIfAbsent(m.group(1), f);
        }
      }
    }
    int using = 0;
    List<String> users = new ArrayList<>();
    for (String[] e : EXCERPTS) {
      String f = TEST_DIR + e[1] + "Test.java";
      if (!files.contains(f)) continue;
      String code = src.code(f);
      for (String h : helpers) {
        if (f.equals(declaredIn.get(h))) continue;
        if (Pattern.compile("\\b" + Pattern.quote(h) + "\\s*[.(<]").matcher(code).find()) {
          using++;
          users.add(e[1] + "Test uses " + h);
          break;
        }
      }
    }
    Measurement m = Measurement.of(using).note(helpers.isEmpty() ? "no generic method or class in " + TEST_DIR
        : "generic helpers: " + helpers + (users.isEmpty() ? "" : "; " + String.join(", ", users)));
    if (using < 2) m.pattern(helpers.isEmpty() ? "no-generic" : "not-used");
    return m;
  }
}
