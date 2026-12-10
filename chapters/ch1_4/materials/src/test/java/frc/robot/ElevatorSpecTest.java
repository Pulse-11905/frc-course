package frc.robot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import frc.robot.subsystems.elevator.ElevatorConstants;
import frccourse.world.RobotSpec;
import org.junit.jupiter.api.Test;

/**
 * The given elevator constants must match the course robot (robot-spec.yml). Given by the course.
 */
class ElevatorSpecTest {
  private final RobotSpec.Elevator elevator = RobotSpec.course().elevator();

  @Test
  void elevatorMatchesTheSpec() {
    assertEquals(elevator.leaderId(), ElevatorConstants.LEADER_ID);
    assertEquals(elevator.followerId(), ElevatorConstants.FOLLOWER_ID);
    assertEquals(elevator.gearRatio(), ElevatorConstants.GEAR_RATIO, 1e-9);
    assertEquals(elevator.drumRadiusM(), ElevatorConstants.DRUM_RADIUS_M, 1e-9);
    assertEquals(elevator.hardStopMinM(), ElevatorConstants.HARD_STOP_MIN_M, 1e-9);
    assertEquals(elevator.hardStopMaxM(), ElevatorConstants.HARD_STOP_MAX_M, 1e-9);
    assertEquals(elevator.softLimitMinM(), ElevatorConstants.SOFT_LIMIT_MIN_M, 1e-9);
    assertEquals(elevator.softLimitMaxM(), ElevatorConstants.SOFT_LIMIT_MAX_M, 1e-9);
  }
}
