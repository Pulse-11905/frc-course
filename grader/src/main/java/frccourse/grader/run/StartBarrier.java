package frccourse.grader.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Synchronized starts for scenario JVMs run side by side ({@code -Pparallel} above 1, GradeMain's
 * waves): a JVM's start-up (HAL, the Phoenix sim coming up, the robot's constructor configuring its
 * devices) is the heaviest CPU it uses, so a real-time run must not be in its graded part while
 * another JVM starts. Every JVM of a wave arrives here once it is ready to run (real time: the world
 * and the Phoenix sim up, the robot constructed, before its loop starts), and real-time ones wait
 * until the whole wave has arrived; they then start together. A file per JVM in a directory GradeMain
 * makes for the wave: {@code <id>.ready} here, {@code <id>.gone} from GradeMain when a JVM exits
 * (one that died before arriving doesn't hold the others up). Waits at most {@link #TIMEOUT_S}.
 */
public final class StartBarrier {
  public static final double TIMEOUT_S = 90;

  private StartBarrier() {}

  /** Arrive at the barrier {@code dir} (null: none); with {@code waitForAll}, wait for {@code parties}. */
  public static void arrive(Path dir, String id, int parties, boolean waitForAll) throws InterruptedException {
    if (dir == null || parties <= 1) return;
    try {
      Files.createDirectories(dir);
      Files.writeString(dir.resolve(id + ".ready"), "");
    } catch (IOException e) {
      System.out.println("[course] start barrier: couldn't arrive (" + e + "); starting now");
      return;
    }
    if (!waitForAll) return;
    long t0 = System.nanoTime();
    while (arrived(dir) < parties) {
      if ((System.nanoTime() - t0) / 1e9 > TIMEOUT_S) {
        System.out.println("[course] start barrier: " + arrived(dir) + " of " + parties + " arrived after "
            + TIMEOUT_S + " s; starting anyway");
        return;
      }
      Thread.sleep(5);
    }
    System.out.printf(java.util.Locale.ROOT, "[course] start barrier: %d JVMs, waited %.1f s%n", parties,
        (System.nanoTime() - t0) / 1e9);
  }

  /** JVMs of the wave that arrived or exited (each counted once). */
  static long arrived(Path dir) {
    try (Stream<Path> s = Files.list(dir)) {
      return s.map(p -> p.getFileName().toString())
          .filter(n -> n.endsWith(".ready") || n.endsWith(".gone"))
          .map(n -> n.substring(0, n.lastIndexOf('.')))
          .distinct()
          .count();
    } catch (IOException e) {
      return Long.MAX_VALUE;
    }
  }

  /** GradeMain: the JVM {@code id} exited (arrived or not). */
  public static void gone(Path dir, String id) {
    if (dir == null) return;
    try {
      Files.createDirectories(dir);
      Files.writeString(dir.resolve(id + ".gone"), "");
    } catch (IOException e) {
      // the others wait out the timeout at worst
    }
  }
}
