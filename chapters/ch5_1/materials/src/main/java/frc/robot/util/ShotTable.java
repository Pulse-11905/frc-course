package frc.robot.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.littletonrobotics.junction.Logger;
import org.wpilib.framework.RobotBase;
import org.wpilib.system.Filesystem;

/**
 * The shot table: for each named shot, the flywheel speed and the elevator height. Read from {@code
 * src/main/deploy/shot-table.json} (deployed to the robot with the code, so the drive team can
 * retune a shot without touching Java). Given by the course: don't edit it.
 *
 * <p>Reading it is slow: {@link #load()} opens a file on the robot controller's flash and parses
 * JSON, a few to tens of milliseconds there. In simulation the course makes each load take {@value
 * #SIM_READ_MS} ms, so a laptop shows what the robot controller would.
 *
 * <p>Course instrumentation: every {@link #load()} is counted and logged as {@code
 * Course/Perf/ShotTableLoads}. Chapter 5.1's grader checks that nothing loads it while the robot is
 * enabled.
 */
public final class ShotTable {
  /** One shot: flywheel speed (rpm) and elevator height (m above the bottom stop). */
  public record Shot(double rpm, double elevatorMeters) {}

  /** The file in the deploy directory. */
  public static final String FILE = "shot-table.json";

  /**
   * What a load costs in simulation (milliseconds): about what the robot controller's flash takes.
   */
  public static final long SIM_READ_MS = 10;

  private static long loads;
  private final Map<String, Shot> shots;

  private ShotTable(Map<String, Shot> shots) {
    this.shots = shots;
  }

  /** Read and parse the table file. Slow: do it once, before the match, never in the loop. */
  public static ShotTable load() {
    loads++;
    Logger.recordOutput("Course/Perf/ShotTableLoads", loads);
    long t0 = System.nanoTime();
    Path file = Filesystem.getDeployDirectory().toPath().resolve(FILE);
    Map<String, Shot> out = new LinkedHashMap<>();
    try {
      JsonNode root = new ObjectMapper().readTree(file.toFile());
      root.properties()
          .forEach(
              e ->
                  out.put(
                      e.getKey(),
                      new Shot(
                          e.getValue().get("rpm").asDouble(),
                          e.getValue().get("elevatorMeters").asDouble())));
    } catch (IOException e) {
      throw new UncheckedIOException("can't read " + file, e);
    }
    if (RobotBase.isSimulation()) {
      long end = t0 + SIM_READ_MS * 1_000_000L;
      while (System.nanoTime() < end) {
        Thread.onSpinWait();
      }
    }
    return new ShotTable(out);
  }

  /** The named shot ("high", "low"). */
  public Shot get(String name) {
    Shot s = shots.get(name);
    if (s == null) {
      throw new IllegalArgumentException(
          "no shot '" + name + "' in " + FILE + ": " + shots.keySet());
    }
    return s;
  }
}
