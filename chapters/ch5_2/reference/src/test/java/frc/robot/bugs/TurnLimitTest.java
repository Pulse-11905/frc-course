package frc.robot.bugs;

import org.junit.jupiter.api.Test;
import org.wpilib.math.kinematics.ChassisVelocities;
import org.wpilib.math.util.Units;

/** Tests for {@link TurnLimit}: the turning limit against the arm's extension. */
class TurnLimitTest {
  /** The drive's top turning speed in these tests (rad/s). */
  static final double MAX_TURN = 10.0;

  /** The turning speed allowed when the driver asks for far more than the robot can do. */
  static double allowedTurn(double armExtension) {
    ChassisVelocities asked = new ChassisVelocities(0, 0, 100.0);
    return TurnLimit.limit(asked, new ChassisVelocities(), armExtension, MAX_TURN).omega;
  }

  @Test
  void turnsSlowerAsTheArmGoesOut() {
    Cases.ofNumbers(TurnLimitTest::allowedTurn, 1e-6)
        .expect(0.0, MAX_TURN) // arm in: full speed
        .expect(1.0, Units.degreesToRadians(45.0)) // arm out: the gentle limit
        .expect(0.5, (MAX_TURN + Units.degreesToRadians(45.0)) / 2)
        .check();
  }

  @Test
  void neverAllowsMoreWithTheArmOut() {
    Cases.of((Double ext) -> allowedTurn(ext) <= allowedTurn(0.0) + 1e-9, Boolean::equals)
        .expect(0.25, true)
        .expect(0.75, true)
        .expect(1.0, true)
        .check();
  }
}
