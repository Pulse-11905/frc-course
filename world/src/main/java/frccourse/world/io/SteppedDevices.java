package frccourse.world.io;

import frccourse.world.physics.Motor;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

/**
 * Every stepped-mode device by CAN ID. The grader's {@code MotorIOBridge} looks devices up here
 * when the robot asks {@code CourseHooks.motorIOFactory} for a MotorIO.
 */
public final class SteppedDevices implements Ports {
  private final Map<Integer, SteppedTalon> talons = new TreeMap<>();
  private final Map<Integer, SteppedSensors.Cancoder> cancoders = new TreeMap<>();
  private final Map<Integer, SteppedSensors.Range> ranges = new TreeMap<>();
  private final Map<Integer, SteppedSensors.Gyro> gyros = new TreeMap<>();
  private final BooleanSupplier enabled;
  // MotorIO requests run FOC off (SteppedTalon.foc()): the non-FOC Kraken, as Phoenix 26.70 models it
  private final Motor motor = Motor.krakenX60(false);

  public SteppedDevices(BooleanSupplier enabled) {
    this.enabled = enabled;
  }

  @Override
  public synchronized MotorPort motor(int canId, boolean cw) {
    SteppedTalon t = new SteppedTalon(canId, cw, motor, enabled);
    t.setPeers(this::talon);
    talons.put(canId, t);
    return t;
  }

  @Override
  public synchronized SensorPorts.Cancoder cancoder(int canId, double off) {
    var c = new SteppedSensors.Cancoder(canId, off);
    cancoders.put(canId, c);
    return c;
  }

  @Override
  public synchronized SensorPorts.Range range(int canId) {
    var r = new SteppedSensors.Range(canId);
    ranges.put(canId, r);
    return r;
  }

  @Override
  public synchronized SensorPorts.Gyro gyro(int canId) {
    var g = new SteppedSensors.Gyro(canId);
    gyros.put(canId, g);
    return g;
  }

  public synchronized SteppedTalon talon(int canId) {
    return talons.get(canId);
  }

  public synchronized SteppedSensors.Cancoder cancoderById(int canId) {
    return cancoders.get(canId);
  }

  public synchronized SteppedSensors.Range rangeById(int canId) {
    return ranges.get(canId);
  }

  public synchronized SteppedSensors.Gyro gyroById(int canId) {
    return gyros.get(canId);
  }
}
