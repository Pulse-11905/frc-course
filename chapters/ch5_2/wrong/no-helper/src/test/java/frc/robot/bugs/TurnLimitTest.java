package frc.robot.bugs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.wpilib.math.kinematics.ChassisVelocities;
import org.wpilib.math.util.Units;

/** Tests for {@link TurnLimit}: the turning limit against the arm's extension. */
class TurnLimitTest {
  static final double MAX_TURN = 10.0;

  static double allowedTurn(double armExtension) {
    ChassisVelocities asked = new ChassisVelocities(0, 0, 100.0);
    return TurnLimit.limit(asked, new ChassisVelocities(), armExtension, MAX_TURN).omega;
  }

  @Test
  void turnsSlowerAsTheArmGoesOut() {
    assertEquals(MAX_TURN, allowedTurn(0.0), 1e-6);
    assertEquals(Units.degreesToRadians(45.0), allowedTurn(1.0), 1e-6);
  }
}
