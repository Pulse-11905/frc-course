package frc.robot.commands;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Translation2d;
import edu.wpi.first.wpilibj.DriverStation;
import edu.wpi.first.wpilibj.RobotBase;
import edu.wpi.first.wpilibj.Timer;
import edu.wpi.first.wpilibj2.command.CommandScheduler;
import frc.robot.util.AllianceFlip;
import frccourse.world.World;
import org.littletonrobotics.junction.Logger;

/**
 * Chapter 3.2's timed driver course, in the simulator only (it reads where the course world really
 * put the robot). Drive through the gates in order: out along the bottom wall, into the pickup zone
 * (a ball arrives there, as if a human player loaded it), around, and back to the goal. The clock
 * starts when the robot leaves the start gate and stops at the goal. Logs {@code
 * DriverCourse/NextGate}, {@code DriverCourse/ElapsedSeconds} and, at the finish, {@code
 * DriverCourse/LapSeconds}. Given by the course; don't edit it.
 *
 * <p>Gates are written from the blue side (through {@link AllianceFlip} on red). AdvantageScope:
 * add {@code DriverCourse/Gates} to the 3D field as poses to see them.
 */
public final class DriverCourse {
  /** Gate centres, blue side: start, along the wall, pickup zone, across, the goal. */
  public static final Translation2d[] GATES = {
    new Translation2d(1.5, 1.0),
    new Translation2d(4.5, 1.0),
    new Translation2d(7.0, 1.6),
    new Translation2d(5.0, 4.6),
    new Translation2d(1.3, 3.0)
  };

  /** A gate is passed within this distance of its centre (meters). */
  public static final double GATE_RADIUS_M = 0.6;

  /** The gate where the ball arrives. */
  private static final int PICKUP_GATE = 2;

  private static int next = 0;
  private static final Timer clock = new Timer();
  private static boolean installed = false;

  private DriverCourse() {}

  /** Starts watching the course (SIM only; does nothing on a real robot). Call once. */
  public static void install() {
    if (installed || !RobotBase.isSimulation()) {
      return;
    }
    installed = true;
    CommandScheduler.getInstance().getDefaultButtonLoop().bind(DriverCourse::periodic);
  }

  private static void periodic() {
    World w = World.current();
    if (w == null || !DriverStation.isEnabled()) {
      return;
    }
    Pose2d robot = w.drive().pose();
    Pose2d[] gates = new Pose2d[GATES.length];
    for (int i = 0; i < GATES.length; i++) {
      gates[i] =
          new Pose2d(AllianceFlip.apply(GATES[i]), AllianceFlip.apply(Pose2d.kZero).getRotation());
    }
    Logger.recordOutput("DriverCourse/Gates", gates);
    if (next < GATES.length) {
      boolean inside =
          robot.getTranslation().getDistance(gates[next].getTranslation()) < GATE_RADIUS_M;
      if (next == 0) {
        // the clock starts when the robot leaves the start gate
        if (!inside
            && clock.get() == 0.0
            && robot.getTranslation().getDistance(gates[0].getTranslation()) < 2 * GATE_RADIUS_M) {
          clock.restart();
          next = 1;
        }
      } else if (inside) {
        if (next == PICKUP_GATE && w.pieces() != null) {
          w.pieces().preload();
        }
        next++;
        if (next == GATES.length) {
          clock.stop();
          Logger.recordOutput("DriverCourse/LapSeconds", clock.get());
        }
      }
    }
    Logger.recordOutput("DriverCourse/NextGate", next);
    Logger.recordOutput("DriverCourse/ElapsedSeconds", clock.get());
  }
}
