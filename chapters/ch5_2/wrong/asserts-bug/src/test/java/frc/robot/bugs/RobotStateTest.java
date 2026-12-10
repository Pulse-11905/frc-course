package frc.robot.bugs;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import org.junit.jupiter.api.Test;

/** Tests for {@link RobotState}: a pose reset sets the heading, whatever vision did before. */
class RobotStateTest {
  /** A reset to 90°, then one loop with the gyro unchanged: the heading the robot ends up with. */
  static double headingAfterReset(double visionHeadingDeg) {
    RobotState state = new RobotState();
    state.addOdometryObservation(Rotation2d.kZero);
    state.addVisionCorrection(new Pose2d(1.0, 2.0, Rotation2d.fromDegrees(visionHeadingDeg)));
    state.resetPose(new Pose2d(3.0, 4.0, Rotation2d.fromDegrees(90.0)));
    state.addOdometryObservation(Rotation2d.kZero); // the robot hasn't turned
    return state.getOdometryPose().getRotation().getDegrees();
  }

  @Test
  void resetSetsTheHeadingEvenAfterVision() {
    Cases.ofNumbers(RobotStateTest::headingAfterReset, 1e-6)
        .expect(0.0, 90.0) // vision agreed with odometry
        .expect(10.0, 90.0) // vision corrected the heading by 10°: the bug gave 80°
        .expect(-30.0, 90.0)
        .check();
  }
}
