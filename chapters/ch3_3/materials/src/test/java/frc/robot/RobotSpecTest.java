package frc.robot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import frc.robot.subsystems.indexer.IndexerConstants;
import frccourse.world.RobotSpec;
import org.junit.jupiter.api.Test;

/**
 * The given constants must match the course robot (robot-spec.yml, packed in the course world).
 * Given by the course; later chapters add their own spec tests next to this one. Since chapter 3.3
 * the drivetrain's wheel radius and gains are the ones you measured, not the spec's nominal ones,
 * so they aren't pinned here (the grader compares them with the simulated drivetrain instead).
 */
class RobotSpecTest {
  private final RobotSpec spec = RobotSpec.course();

  @Test
  void indexerMatchesTheSpec() {
    assertEquals(spec.indexer().motorId(), IndexerConstants.MOTOR_ID);
    assertEquals(spec.indexer().gearRatio(), IndexerConstants.GEAR_RATIO, 1e-9);
  }

  @Test
  void drivetrainMatchesTheSpec() {
    var fl = frc.robot.generated.TunerConstants.FrontLeft;
    assertEquals(spec.id("drivetrain.modules.frontLeft.drive"), fl.DriveMotorId);
    assertEquals(spec.id("drivetrain.modules.frontLeft.steer"), fl.SteerMotorId);
    assertEquals(spec.id("drivetrain.modules.frontLeft.cancoder"), fl.EncoderId);
    assertEquals(spec.num("drivetrain.driveGearRatio"), fl.DriveMotorGearRatio, 1e-6);
    assertEquals(spec.num("drivetrain.steerGearRatio"), fl.SteerMotorGearRatio, 1e-6);
    assertEquals(spec.num("drivetrain.modules.frontLeft.xM"), fl.LocationX, 1e-6);
    var br = frc.robot.generated.TunerConstants.BackRight;
    assertEquals(spec.id("drivetrain.modules.backRight.drive"), br.DriveMotorId);
    assertEquals(spec.num("drivetrain.modules.backRight.yM"), br.LocationY, 1e-6);
    assertEquals(
        spec.id("drivetrain.pigeonId"),
        frc.robot.generated.TunerConstants.DrivetrainConstants.Pigeon2Id);
  }
}
