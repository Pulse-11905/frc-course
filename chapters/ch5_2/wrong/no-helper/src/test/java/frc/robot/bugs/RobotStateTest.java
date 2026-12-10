package frc.robot.bugs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import org.junit.jupiter.api.Test;

/** Tests for {@link RobotState}: a pose reset sets the heading, whatever vision did before. */
class RobotStateTest {
  @Test
  void resetSetsTheHeadingEvenAfterVision() {
    RobotState state = new RobotState();
    state.addOdometryObservation(Rotation2d.kZero);
    state.addVisionCorrection(new Pose2d(1.0, 2.0, Rotation2d.fromDegrees(10.0)));
    state.resetPose(new Pose2d(3.0, 4.0, Rotation2d.fromDegrees(90.0)));
    state.addOdometryObservation(Rotation2d.kZero);
    assertEquals(90.0, state.getOdometryPose().getRotation().getDegrees(), 1e-6);
  }
}
