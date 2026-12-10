package frc.robot.bugs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import frc.robot.bugs.HopperDepth.SensorInputs;
import org.junit.jupiter.api.Test;

/** Tests for {@link HopperDepth}: every combination of valid and invalid readings. */
class HopperDepthTest {
  static double depth(boolean leftValid, double left, boolean rightValid, double right) {
    HopperDepth hopper = new HopperDepth();
    hopper.update(new SensorInputs(true, 0.50), new SensorInputs(true, 0.50));
    return hopper.update(new SensorInputs(leftValid, left), new SensorInputs(rightValid, right));
  }

  @Test
  void usesWhicheverSensorIsValid() {
    assertEquals(0.30, depth(true, 0.30, false, 0.0), 1e-9);
    assertEquals(0.30, depth(false, 0.0, true, 0.30), 1e-9);
    assertEquals(0.40, depth(true, 0.20, true, 0.40), 1e-9);
    assertEquals(0.50, depth(false, 0.0, false, 0.0), 1e-9);
  }
}
