package frc.robot.bugs;

import frc.robot.bugs.HopperDepth.SensorInputs;
import org.junit.jupiter.api.Test;

/** Tests for {@link HopperDepth}: every combination of valid and invalid readings. */
class HopperDepthTest {
  /** Two readings, from a hopper whose last depth was 0.50 m. */
  record Readings(boolean leftValid, double left, boolean rightValid, double right) {
    double depth() {
      HopperDepth hopper = new HopperDepth();
      hopper.update(new SensorInputs(true, 0.50), new SensorInputs(true, 0.50));
      return hopper.update(new SensorInputs(leftValid, left), new SensorInputs(rightValid, right));
    }
  }

  @Test
  void usesWhicheverSensorIsValid() {
    Cases.ofNumbers(Readings::depth, 1e-9)
        .expect(new Readings(true, 0.30, false, 0.0), 0.30) // left only
        .expect(new Readings(false, 0.0, true, 0.30), 0.30) // right only: the bug ignored it
        .expect(new Readings(true, 0.20, true, 0.40), 0.40) // both: the larger
        .expect(new Readings(false, 0.0, false, 0.0), 0.50) // neither: keep the last depth
        .check();
  }
}
