package frc.robot;

import edu.wpi.first.wpilibj2.command.SubsystemBase;
import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.elevator.Elevator;
import java.util.function.BooleanSupplier;

/**
 * Chapter 5.3 task 1: the pre-match self-check. It runs every loop; while the robot is disabled (in
 * the queue, on the field before the match) it looks for anything that would ruin the match and
 * shows each problem as an {@code Alert} the drive team sees on the dashboard.
 *
 * <p>Fill it in. Keep the class name, the constructor and these log keys (booleans, logged every
 * loop; the grader reads them while the robot is disabled):
 *
 * <ul>
 *   <li>{@code PreMatch/NotHomed}: the elevator hasn't been homed since power-on;
 *   <li>{@code PreMatch/LowBattery}: the battery is below {@link #MIN_BATTERY_VOLTS};
 *   <li>{@code PreMatch/NoAuto}: no autonomous routine is selected;
 *   <li>{@code PreMatch/Ready}: disabled, and none of the problems above (or any you add).
 * </ul>
 *
 * You may add checks of your own (logged under {@code PreMatch/...}): the course robot's devices
 * always answer in simulation, so a "connected" check can't be graded here, but it belongs on the
 * real robot.
 */
public class PreMatchCheck extends SubsystemBase {
  /** A battery below this, resting, won't last a match (volts). */
  public static final double MIN_BATTERY_VOLTS = 12.3;

  /**
   * @param arm the arm (its angle as the robot reads it)
   * @param elevator the elevator (whether it's homed)
   * @param autoSelected true when an autonomous routine other than "do nothing" is selected
   */
  public PreMatchCheck(Arm arm, Elevator elevator, BooleanSupplier autoSelected) {}

  @Override
  public void periodic() {
    // Your checks here
  }
}
