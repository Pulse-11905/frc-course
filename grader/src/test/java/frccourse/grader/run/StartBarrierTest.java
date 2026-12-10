package frccourse.grader.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Synchronized starts of JVMs run side by side: a JVM that exits without arriving doesn't hold the others. */
class StartBarrierTest {
  @Test
  void theWaveStartsOnceEveryJvmArrivedOrExited() throws Exception {
    Path dir = Files.createTempDirectory("barrier");
    StartBarrier.arrive(dir, "jvm0", 3, false);      // a stepped run: counted, doesn't wait
    StartBarrier.gone(dir, "jvm0");                   // ... and exits: still one party
    StartBarrier.gone(dir, "jvm1");                   // crashed before arriving
    assertEquals(2, StartBarrier.arrived(dir));
    long t0 = System.nanoTime();
    StartBarrier.arrive(dir, "jvm2", 3, true);        // the last one: no wait
    assertTrue((System.nanoTime() - t0) / 1e9 < 5);
    assertEquals(3, StartBarrier.arrived(dir));
    StartBarrier.arrive(null, "x", 3, true);          // no barrier: returns at once
  }
}
