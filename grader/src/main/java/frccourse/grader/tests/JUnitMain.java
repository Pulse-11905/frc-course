package frccourse.grader.tests;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.ClassSelector;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Runs some of the student's JUnit test classes and writes one line per test to a TSV file: {@code
 * class \t method \t SUCCESSFUL|FAILED|ABORTED \t message}. A class that doesn't exist gets one
 * {@code MISSING} line. Started by {@link StudentTests} in its own JVM, on the student's test
 * classpath (which has the JUnit launcher, see the template's build.gradle) with the grader jar
 * and, in front of everything, the course's own copies of the classes under test.
 *
 * <p>Args: {@code <out.tsv> <test class>...}
 */
public final class JUnitMain {
  private JUnitMain() {}

  public static void main(String[] args) throws IOException {
    Path out = Path.of(args[0]);
    List<String> lines = new ArrayList<>();
    List<ClassSelector> selectors = new ArrayList<>();
    for (int i = 1; i < args.length; i++) {
      try {
        Class.forName(args[i], false, JUnitMain.class.getClassLoader());
        selectors.add(selectClass(args[i]));
      } catch (ClassNotFoundException | LinkageError e) {
        lines.add(String.join("\t", args[i], "-", "MISSING", clean(String.valueOf(e))));
      }
    }
    if (!selectors.isEmpty()) {
      LauncherDiscoveryRequest request =
          LauncherDiscoveryRequestBuilder.request().selectors(selectors).build();
      Launcher launcher = LauncherFactory.create();
      launcher.execute(
          request,
          new TestExecutionListener() {
            @Override
            public void executionFinished(TestIdentifier id, TestExecutionResult result) {
              if (!id.isTest()) {
                // a class that fails as a whole (constructor, @BeforeAll) still counts as failed
                if (result.getStatus() != TestExecutionResult.Status.SUCCESSFUL
                    && id.getSource().isPresent()
                    && id.getSource().get()
                        instanceof org.junit.platform.engine.support.descriptor.ClassSource cs) {
                  lines.add(
                      String.join(
                          "\t", cs.getClassName(), "(class)", result.getStatus().name(), message(result)));
                }
                return;
              }
              String cls = "?", method = id.getDisplayName();
              if (id.getSource().isPresent() && id.getSource().get() instanceof MethodSource ms) {
                cls = ms.getClassName();
                method = ms.getMethodName();
              }
              lines.add(String.join("\t", cls, method, result.getStatus().name(), message(result)));
            }
          });
    }
    Files.write(out, lines, StandardCharsets.UTF_8);
    System.exit(0);
  }

  static String message(TestExecutionResult r) {
    return r.getThrowable().map(t -> clean(t.toString())).orElse("");
  }

  static String clean(String s) {
    String one = s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    return one.length() > 300 ? one.substring(0, 300) + "..." : one;
  }
}
