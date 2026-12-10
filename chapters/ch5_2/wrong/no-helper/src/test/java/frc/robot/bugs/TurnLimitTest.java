package frc.robot.bugs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import edu.wpi.first.math.kinematics.ChassisSpeeds;
import edu.wpi.first.math.util.Units;
import org.junit.jupiter.api.Test;

/** Tests for {@link TurnLimit}: the turning limit against the arm's extension. */
class TurnLimitTest {
  static final double MAX_TURN = 10.0;

  static double allowedTurn(double armExtension) {
    ChassisSpeeds asked = new ChassisSpeeds(0, 0, 100.0);
    return TurnLimit.limit(asked, new ChassisSpeeds(), armExtension, MAX_TURN)
        .omegaRadiansPerSecond;
  }

  @Test
  void turnsSlowerAsTheArmGoesOut() {
    assertEquals(MAX_TURN, allowedTurn(0.0), 1e-6);
    assertEquals(Units.degreesToRadians(45.0), allowedTurn(1.0), 1e-6);
  }
}
