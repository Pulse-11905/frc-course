package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.drive.Drive;
import org.littletonrobotics.junction.Logger;

/**
 * Milestone M3: the square test. One command that drives the robot around a {@value #SIDE_M} m
 * square by its own odometry and brings it back to where it started: forward (the way the robot
 * faces when the test starts), left, back, right, holding the heading it started with.
 *
 * <p>Fixed names (the grader reads them, so don't rename them): the auto chooser option {@link
 * #NAME}; the log keys {@code SquareTest/Side} (which side is being driven: 1 to 4) and {@code
 * SquareTest/Done} (true once the robot is back). Use {@link #side(int)} and {@link #done()}.
 */
public final class SquareTest {
  /** The test's name in the auto chooser. */
  public static final String NAME = "Square Test";

  /** The length of each side of the square, in meters. */
  public static final double SIDE_M = 3.0;

  private SquareTest() {}

  /** The whole test: the four sides, then stop. Add it to the auto chooser as {@link #NAME}. */
  public static Command m3(Drive drive) {
    // TODO (M3): drive the square and come back (see the milestone's page)
    return Commands.none().withName("SquareTest.m3");
  }

  /** Logs which side is being driven (1 to 4) as {@code SquareTest/Side}. */
  static Command side(int n) {
    return Commands.runOnce(() -> Logger.recordOutput("SquareTest/Side", n));
  }

  /** Logs {@code SquareTest/Done}: false when the test starts, true when the robot is back. */
  static Command done(boolean isDone) {
    return Commands.runOnce(() -> Logger.recordOutput("SquareTest/Done", isDone));
  }

  /** Logs {@code SquareTest/Done} = true. */
  static Command done() {
    return done(true);
  }
}
