package frc.robot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import frc.robot.subsystems.arm.ArmConstants;
import frccourse.world.RobotSpec;
import org.junit.jupiter.api.Test;

/** The given arm constants must match the course robot (robot-spec.yml). Given by the course. */
class ArmSpecTest {
  private final RobotSpec.Arm arm = RobotSpec.course().arm();

  @Test
  void armMatchesTheSpec() {
    assertEquals(arm.motorId(), ArmConstants.MOTOR_ID);
    assertEquals(arm.cancoderId(), ArmConstants.CANCODER_ID);
    assertEquals(arm.gearRatio(), ArmConstants.GEAR_RATIO, 1e-9);
    assertEquals(arm.hardStopMinDeg(), ArmConstants.HARD_STOP_MIN_DEG, 1e-9);
    assertEquals(arm.hardStopMaxDeg(), ArmConstants.HARD_STOP_MAX_DEG, 1e-9);
    assertEquals(arm.hardStopMaxDeg(), ArmConstants.BOOT_ANGLE_DEG, 1e-9);
    assertEquals(arm.deployedDeg(), ArmConstants.DEPLOYED_DEG, 1e-9);
    assertEquals(arm.stowedDeg(), ArmConstants.STOWED_DEG, 1e-9);
    assertEquals(arm.cancoderMagnetOffsetRot(), ArmConstants.CANCODER_MAGNET_OFFSET_ROT, 1e-9);
  }
}
