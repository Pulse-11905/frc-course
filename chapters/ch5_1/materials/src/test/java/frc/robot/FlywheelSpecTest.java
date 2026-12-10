package frc.robot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import frc.robot.subsystems.shooter.FlywheelConstants;
import frccourse.world.RobotSpec;
import org.junit.jupiter.api.Test;

/**
 * The given flywheel constants must match the course robot (robot-spec.yml). Given by the course.
 */
class FlywheelSpecTest {
  private final RobotSpec.Shooter shooter = RobotSpec.course().shooter();

  @Test
  void flywheelMatchesTheSpec() {
    assertEquals(shooter.leaderId(), FlywheelConstants.LEADER_ID);
    assertEquals(shooter.followerId(), FlywheelConstants.FOLLOWER_ID);
    assertEquals(shooter.gearRatio(), FlywheelConstants.GEAR_RATIO, 1e-9);
  }
}
