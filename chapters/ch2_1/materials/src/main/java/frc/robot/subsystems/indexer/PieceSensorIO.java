package frc.robot.subsystems.indexer;

import com.ctre.phoenix6.BaseStatusSignal;
import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.hardware.CANrange;
import frc.robot.Constants;
import frc.robot.CourseHooks;
import frccourse.world.World;
import org.littletonrobotics.junction.AutoLog;
import org.wpilib.units.measure.Distance;

/**
 * The indexer's ball sensor (a CANrange looking at where the ball sits), behind an IO layer like
 * the motors. Given by the course (chapter 2.1): don't edit it.
 *
 * <p>{@link #create(int)} gives the CANrange in REAL and SIM, nothing in REPLAY (the log has the
 * inputs), and, only when the course grader runs a stepped scenario, the course world's sensor
 * directly (there is no Phoenix simulation in stepped runs).
 */
public interface PieceSensorIO {
  @AutoLog
  class PieceSensorIOInputs {
    public boolean connected = false;
    public double distanceM = 4.0;
  }

  default void updateInputs(PieceSensorIOInputs inputs) {}

  /** The sensor with this CAN ID, for the current mode. */
  static PieceSensorIO create(int canId) {
    if (CourseHooks.motorIOFactory != null) {
      // the course grader's stepped scenarios: read the world's sensor without Phoenix
      return new PieceSensorIO() {
        @Override
        public void updateInputs(PieceSensorIOInputs inputs) {
          World w = World.current();
          inputs.connected = w != null && w.steppedDevices() != null;
          inputs.distanceM =
              inputs.connected ? w.steppedDevices().rangeById(canId).distanceM() : 4.0;
        }
      };
    }
    if (Constants.currentMode == Constants.Mode.REPLAY) {
      return new PieceSensorIO() {};
    }
    return new CANrangeIO(canId);
  }

  /** The real CANrange (also in SIM: the course world drives its simulated device). */
  final class CANrangeIO implements PieceSensorIO {
    private final StatusSignal<Distance> distance;

    CANrangeIO(int canId) {
      CANrange range = new CANrange(canId, new CANBus());
      distance = range.getDistance();
      BaseStatusSignal.setUpdateFrequencyForAll(50.0, distance);
      range.optimizeBusUtilization();
    }

    @Override
    public void updateInputs(PieceSensorIOInputs inputs) {
      inputs.connected = BaseStatusSignal.refreshAll(distance).isOK();
      inputs.distanceM = distance.getValueAsDouble();
    }
  }
}
