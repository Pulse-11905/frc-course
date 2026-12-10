package frc.robot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import frc.robot.subsystems.indexer.IndexerConstants;
import frc.robot.subsystems.intake.IntakeConstants;
import frc.robot.subsystems.shooter.ShooterConstants;
import frccourse.world.RobotSpec;
import org.junit.jupiter.api.Test;

/**
 * The given Phase 2 constants (intake roller, indexer, shooter) must match the course robot
 * (robot-spec.yml). Given by the course.
 */
class Phase2SpecTest {
  private final RobotSpec spec = RobotSpec.course();

  @Test
  void intakeRollerMatchesTheSpec() {
    assertEquals(spec.arm().rollerMotorId(), IntakeConstants.ROLLER_ID);
    assertEquals(spec.arm().rollerGearRatio(), IntakeConstants.ROLLER_GEAR_RATIO, 1e-9);
  }

  @Test
  void indexerMatchesTheSpec() {
    RobotSpec.Indexer indexer = spec.indexer();
    assertEquals(indexer.motorId(), IndexerConstants.MOTOR_ID);
    assertEquals(indexer.gearRatio(), IndexerConstants.GEAR_RATIO, 1e-9);
    assertEquals(indexer.sensorId(), IndexerConstants.SENSOR_ID);
    assertEquals(indexer.pieceDistanceM(), IndexerConstants.PIECE_DISTANCE_M, 1e-9);
  }

  @Test
  void shooterMatchesTheSpec() {
    RobotSpec.Shooter shooter = spec.shooter();
    assertEquals(shooter.leaderId(), ShooterConstants.LEADER_ID);
    assertEquals(shooter.followerId(), ShooterConstants.FOLLOWER_ID);
    assertEquals(shooter.gearRatio(), ShooterConstants.GEAR_RATIO, 1e-9);
    assertEquals(spec.num("superstructure.shots.low.rpm"), ShooterConstants.LOW_RPM, 1e-9);
    assertEquals(spec.num("superstructure.shots.high.rpm"), ShooterConstants.HIGH_RPM, 1e-9);
  }
}
