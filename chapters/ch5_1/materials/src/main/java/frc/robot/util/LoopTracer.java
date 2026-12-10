package frc.robot.util;

import java.util.function.Supplier;
import org.littletonrobotics.junction.Logger;

/**
 * Per-section loop timing (chapter 5.1). Given by the course: don't edit it.
 *
 * <p>Wrap a part of the robot loop, and the time it took (wall clock, milliseconds) is logged every
 * loop under {@code LoopTrace/<section>Ms}. Put the AdvantageKit keys {@code
 * LoggedRobot/UserCodeMS} (your whole loop) and your sections on one graph in AdvantageScope: the
 * section that jumps when the loop does is your hotspot.
 *
 * <pre>{@code
 * @Override
 * public void periodic() {
 *   LoopTracer.trace("Flywheel", () -> {
 *     ... the subsystem's work ...
 *   });
 * }
 *
 * // or around a part of a method:
 * long t = LoopTracer.start();
 * ... work ...
 * LoopTracer.stop("PrepareShot/execute", t);
 * }</pre>
 *
 * Tracing is cheap (two clock reads and one logged number per section), so leave it in: the next
 * overrun at an event is then already in the log.
 */
public final class LoopTracer {
  private LoopTracer() {}

  /** Start timing a section; pass the result to {@link #stop(String, long)}. */
  public static long start() {
    return System.nanoTime();
  }

  /** Log the time since {@code startNs} as {@code LoopTrace/<section>Ms}. */
  public static void stop(String section, long startNs) {
    Logger.recordOutput("LoopTrace/" + section + "Ms", (System.nanoTime() - startNs) / 1e6);
  }

  /** Run {@code work} and log how long it took as {@code LoopTrace/<section>Ms}. */
  public static void trace(String section, Runnable work) {
    long t = start();
    try {
      work.run();
    } finally {
      stop(section, t);
    }
  }

  /** The same, for work that returns a value. */
  public static <T> T trace(String section, Supplier<T> work) {
    long t = start();
    try {
      return work.get();
    } finally {
      stop(section, t);
    }
  }
}
