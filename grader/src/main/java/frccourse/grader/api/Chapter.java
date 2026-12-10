package frccourse.grader.api;

import java.util.LinkedHashMap;
import java.util.Map;

/** What a chapter registers: scenarios by name, metrics/contract checks by check id. */
public final class Chapter {
  /** Builds a scenario for one seed: configure {@code s}, read random values from {@code v}. */
  @FunctionalInterface
  public interface ScenarioFactory {
    void build(ScenarioSpec s, Variation v);
  }

  /** Source-only contract check: runs without a simulation. */
  @FunctionalInterface
  public interface ContractCheck {
    Measurement measure(SourceTree src);
  }

  /**
   * Source-only contract check that also reads the chapter's own files (chapter 1.7's robot log):
   * {@code chapterDir} is {@code chapters/<folder>} in the grader's course checkout, never the
   * student's copy.
   */
  @FunctionalInterface
  public interface CourseContractCheck {
    Measurement measure(SourceTree src, java.nio.file.Path chapterDir);
  }

  /** Robot mode ({@code -Pset=robot}): a metric over a robot's own WPILOG, no truth. */
  @FunctionalInterface
  public interface RobotLogMetric {
    Measurement measure(frccourse.grader.log.WpilogData log);
  }

  private final Map<String, ScenarioFactory> scenarios = new LinkedHashMap<>();
  private final Map<String, Metric> metrics = new LinkedHashMap<>();
  private final Map<String, ContractCheck> contracts = new LinkedHashMap<>();
  private final Map<String, CourseContractCheck> courseContracts = new LinkedHashMap<>();
  private final Map<String, RobotLogMetric> robotLog = new LinkedHashMap<>();

  /** A scenario, referenced from chapter.yml as {@code scenario: <name>}. */
  public Chapter scenario(String name, ScenarioFactory factory) {
    if (scenarios.put(name, factory) != null) throw new IllegalArgumentException("duplicate scenario " + name);
    return this;
  }

  /**
   * The measured number for a check that runs in a scenario (kinds realtime, stepped, and contract
   * checks counted by instrumentation). Computed in the scenario JVM after the robot stops.
   */
  public Chapter metric(String checkId, Metric metric) {
    if (metrics.put(checkId, metric) != null) throw new IllegalArgumentException("duplicate metric " + checkId);
    return this;
  }

  /** A contract check from the source code alone (no scenario in chapter.yml). */
  public Chapter contract(String checkId, ContractCheck check) {
    contracts.put(checkId, check);
    return this;
  }

  /** A source-only contract check that also reads the chapter's own files. */
  public Chapter contract(String checkId, CourseContractCheck check) {
    courseContracts.put(checkId, check);
    return this;
  }

  public Map<String, CourseContractCheck> courseContracts() {
    return courseContracts;
  }

  /** The same check measured on a real robot's log (milestones, robot mode). */
  public Chapter robotLog(String checkId, RobotLogMetric m) {
    robotLog.put(checkId, m);
    return this;
  }

  public Map<String, ScenarioFactory> scenarios() {
    return scenarios;
  }

  public Map<String, Metric> metrics() {
    return metrics;
  }

  public Map<String, ContractCheck> contracts() {
    return contracts;
  }

  public Map<String, RobotLogMetric> robotLogMetrics() {
    return robotLog;
  }

  /** Load {@code frccourse.scenarios.<folder>.Scenarios} and let it register. */
  public static Chapter load(String folder) {
    String cls = "frccourse.scenarios." + folder + ".Scenarios";
    try {
      ChapterScenarios s =
          (ChapterScenarios) Class.forName(cls).getDeclaredConstructor().newInstance();
      Chapter c = new Chapter();
      s.define(c);
      return c;
    } catch (ClassNotFoundException e) {
      throw new IllegalStateException("no scenarios class " + cls, e);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("can't create " + cls, e);
    }
  }
}
