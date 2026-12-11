package frccourse.grader.tests;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Runs the student's own JUnit tests against a <b>variant</b> of the code under test (chapter 5.2:
 * "each test fails on the bug and passes on the fix", plan 08 §5). A variant is a folder of Java
 * sources with the same class names as the student's (e.g. the course's pristine buggy copy, or its
 * fixed copy): they are compiled against the student's classpath and put in front of it, so the
 * student's tests run unchanged against them.
 *
 * <p>Needs {@code build/course/test.classpath} (the init script's {@code courseTestClasspath}, run
 * for chapters with {@code studentTests:} in chapter.yml) and the {@code course.project} / {@code
 * course.graderJar} system properties GradeMain sets. Results are cached per variant for the whole
 * grade, so several contract checks can share one run.
 */
public final class StudentTests {
  private StudentTests() {}

  /** One test method's outcome. */
  public record TestResult(String className, String method, String status, String message) {
    public boolean passed() {
      return status.equals("SUCCESSFUL");
    }
  }

  /** All results of one test class in one variant. */
  public record ClassResult(String className, List<TestResult> tests) {
    public boolean missing() {
      return tests.stream().anyMatch(t -> t.status().equals("MISSING"));
    }

    public long ran() {
      return tests.stream().filter(t -> !t.status().equals("MISSING") && !t.method().equals("(class)")).count();
    }

    public long failed() {
      return tests.stream().filter(t -> !t.passed() && !t.status().equals("MISSING")).count();
    }

    public String firstFailure() {
      return tests.stream()
          .filter(t -> !t.passed())
          .map(t -> t.method() + ": " + t.message())
          .findFirst()
          .orElse(null);
    }
  }

  private static final Map<String, Map<String, ClassResult>> CACHE = new LinkedHashMap<>();

  /**
   * Run {@code testClasses} with the sources under {@code variantSources} (null = the student's own
   * code) in front of the classpath. Cached by {@code variantName}.
   */
  public static synchronized Map<String, ClassResult> run(
      String variantName, Path variantSources, List<String> testClasses) {
    Map<String, ClassResult> hit = CACHE.get(variantName);
    if (hit != null) return hit;
    Path project = Path.of(System.getProperty("course.project", "."));
    Path cpFile = project.resolve("build/course/test.classpath");
    if (!Files.isRegularFile(cpFile)) {
      throw new IllegalStateException(
          "no " + cpFile + ": the init script's courseTestClasspath didn't run (studentTests: in chapter.yml?)");
    }
    try {
      String testCp = Files.readString(cpFile, StandardCharsets.UTF_8).trim();
      Path work = project.resolve("build/course/student-tests/" + variantName);
      deleteTree(work);
      Files.createDirectories(work);
      List<String> cp = new ArrayList<>();
      if (variantSources != null) {
        Path classes = work.resolve("classes");
        compile(variantSources, classes, testCp);
        cp.add(classes.toString());
      }
      String graderJar = System.getProperty("course.graderJar");
      if (graderJar == null) {
        graderJar = Path.of(StudentTests.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
      }
      cp.add(graderJar);
      cp.add(testCp);
      Path out = work.resolve("results.tsv");
      Path argfile = work.resolve("java.args");
      String joined = String.join(File.pathSeparator, cp);
      String nativeDir = System.getProperty("course.nativeDir");
      if (nativeDir == null || nativeDir.isBlank()) {
        Path fallback = project.resolve("build/jni/release");
        if (Files.isDirectory(fallback)) nativeDir = fallback.toAbsolutePath().toString();
      }
      StringBuilder af = new StringBuilder();
      af.append("-cp\n\"").append(joined.replace("\\", "\\\\")).append("\"\n");
      if (nativeDir != null && !nativeDir.isBlank()) {
        af.append("-Djava.library.path=\"").append(nativeDir.replace("\\", "\\\\")).append("\"\n");
      }
      Files.writeString(argfile, af.toString(), StandardCharsets.UTF_8);
      List<String> cmd = new ArrayList<>();
      cmd.add(Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java").toString());
      cmd.add("-Xmx256m");
      cmd.add("@" + argfile);
      cmd.add("-Djava.awt.headless=true");
      cmd.add(JUnitMain.class.getName());
      cmd.add(out.toString());
      cmd.addAll(testClasses);
      ProcessBuilder pb = new ProcessBuilder(cmd).directory(work.toFile()).redirectErrorStream(true)
          .redirectOutput(work.resolve("console.log").toFile());
      if (nativeDir != null && !nativeDir.isBlank()) {
        Map<String, String> env = pb.environment();
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
          String key = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
          env.put(key, env.getOrDefault(key, "") + File.pathSeparator + nativeDir);
        } else {
          env.put("LD_LIBRARY_PATH", nativeDir);
          env.put("DYLD_LIBRARY_PATH", nativeDir);
          env.put("DYLD_FALLBACK_LIBRARY_PATH", nativeDir);
        }
      }
      Process p = pb.start();
      if (!p.waitFor(120, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        throw new IllegalStateException("the tests (" + variantName + ") didn't finish within 120 s");
      }
      if (!Files.isRegularFile(out)) {
        throw new IllegalStateException("the test run (" + variantName + ") wrote no results; see " + work.resolve("console.log")
            + ":\n" + tail(work.resolve("console.log")));
      }
      Map<String, ClassResult> res = new LinkedHashMap<>();
      for (String c : testClasses) res.put(c, new ClassResult(c, new ArrayList<>()));
      for (String line : Files.readAllLines(out, StandardCharsets.UTF_8)) {
        String[] f = line.split("\t", -1);
        if (f.length < 4) continue;
        ClassResult cr = res.computeIfAbsent(f[0], k -> new ClassResult(k, new ArrayList<>()));
        cr.tests().add(new TestResult(f[0], f[1], f[2], f[3]));
      }
      CACHE.put(variantName, res);
      return res;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    } catch (java.net.URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }

  static void compile(Path sources, Path classes, String classpath) throws IOException {
    JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
    if (javac == null) throw new IllegalStateException("no Java compiler in " + System.getProperty("java.home") + " (a JRE?)");
    Files.createDirectories(classes);
    List<String> files;
    try (Stream<Path> s = Files.walk(sources)) {
      files = s.filter(f -> f.toString().endsWith(".java")).map(Path::toString).toList();
    }
    List<String> args = new ArrayList<>(List.of("-d", classes.toString(), "-cp", classpath, "-proc:none",
        // the robot project's Java (25 on WPILib 2027): the grader runs on the same JDK
        "-encoding", "UTF-8", "-nowarn", "--release", String.valueOf(Runtime.version().feature())));
    args.addAll(files);
    java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
    int rc = javac.run(null, err, err, args.toArray(String[]::new));
    if (rc != 0) {
      throw new IllegalStateException("the course's copy of the code under test didn't compile against yours: "
          + err.toString(StandardCharsets.UTF_8));
    }
  }

  static String tail(Path f) {
    try {
      List<String> l = Files.readAllLines(f, StandardCharsets.UTF_8);
      return String.join("\n", l.subList(Math.max(0, l.size() - 20), l.size()));
    } catch (IOException e) {
      return "";
    }
  }

  static void deleteTree(Path d) throws IOException {
    if (!Files.exists(d)) return;
    try (Stream<Path> s = Files.walk(d)) {
      for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
    }
  }
}
