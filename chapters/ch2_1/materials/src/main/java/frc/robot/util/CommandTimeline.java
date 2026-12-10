package frc.robot.util;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.CommandScheduler;
import java.util.HashMap;
import java.util.Map;
import org.littletonrobotics.junction.Logger;

/**
 * The command timeline: every command the scheduler runs, logged as {@code Commands/<name>} (true
 * while it runs), plus {@code CommandStarts/<name>}, a count that goes up each time it starts. Plot
 * them in AdvantageScope's timeline to see what ran when. Given by the course (chapter 2.1): don't
 * edit it.
 *
 * <p>Only commands the scheduler runs appear: a group shows as one entry, under the name you give
 * it with {@code withName(...)}. Name your groups, or they all show as "SequentialCommandGroup".
 */
public final class CommandTimeline {
  private static boolean started = false;
  private static final Map<String, Integer> running = new HashMap<>();
  private static final Map<String, Integer> starts = new HashMap<>();

  private CommandTimeline() {}

  /** Start logging (once; later calls do nothing). */
  public static void start() {
    if (started) {
      return;
    }
    started = true;
    CommandScheduler scheduler = CommandScheduler.getInstance();
    scheduler.onCommandInitialize(c -> change(c, +1));
    scheduler.onCommandFinish(c -> change(c, -1));
    scheduler.onCommandInterrupt(c -> change(c, -1));
  }

  private static void change(Command command, int delta) {
    String name = command.getName();
    int now = Math.max(0, running.getOrDefault(name, 0) + delta);
    running.put(name, now);
    Logger.recordOutput("Commands/" + name, now > 0);
    if (delta > 0) {
      int n = starts.getOrDefault(name, 0) + 1;
      starts.put(name, n);
      Logger.recordOutput("CommandStarts/" + name, n);
    }
  }
}
