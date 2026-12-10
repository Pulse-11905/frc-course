package frc.robot.gamepiece;

import frc.robot.subsystems.elevator.ElevatorConstants;
import frc.robot.subsystems.shooter.ShooterConstants;

/**
 * One shot: the elevator height and the flywheel speed that go together. A record: two values with
 * a name, compared by value, that can't change after they're made.
 *
 * @param heightMeters elevator height (meters above the bottom stop)
 * @param rpm flywheel speed (rotations per minute)
 */
public record ShotSetpoint(double heightMeters, double rpm) {
  public static final ShotSetpoint LOW =
      new ShotSetpoint(ElevatorConstants.LOW_M, ShooterConstants.LOW_RPM);
  public static final ShotSetpoint HIGH =
      new ShotSetpoint(ElevatorConstants.HIGH_M, ShooterConstants.HIGH_RPM);
}
