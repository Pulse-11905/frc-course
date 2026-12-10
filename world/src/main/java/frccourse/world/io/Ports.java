package frccourse.world.io;

/**
 * Makes the device ports for one execution mode, so mechanisms are written once for both modes.
 * {@link #phoenix} = real time (Phoenix 6 sim devices); {@link #stepped} = deterministic fakes.
 */
public interface Ports {
  MotorPort motor(int canId, boolean mountedClockwisePositive);

  SensorPorts.Cancoder cancoder(int canId, double magnetOffsetRot);

  SensorPorts.Range range(int canId);

  SensorPorts.Gyro gyro(int canId);

  /** Called ~20×/s from the world's slow thread (Phoenix: neutral/control-mode polling). */
  default void pollSlow() {}

  /** Read every device's configuration again (the robot has just configured the devices). */
  default void requestConfigRefresh() {}

  /** True when every device's configuration the world depends on has been read. */
  default boolean ready() {
    return true;
  }

  /** Real-time ports on Phoenix 6 sim devices. */
  static Ports phoenix(java.util.function.BooleanSupplier enabled) {
    return new Ports() {
      private final java.util.List<PhoenixTalonPort> talons = new java.util.concurrent.CopyOnWriteArrayList<>();

      @Override
      public MotorPort motor(int id, boolean cw) {
        PhoenixTalonPort p = new PhoenixTalonPort(id, cw, enabled);
        talons.add(p);
        return p;
      }

      @Override
      public SensorPorts.Cancoder cancoder(int id, double off) {
        return new PhoenixSensors.Cancoder(id, off);
      }

      @Override
      public SensorPorts.Range range(int id) {
        return new PhoenixSensors.Range(id);
      }

      @Override
      public SensorPorts.Gyro gyro(int id) {
        return new PhoenixSensors.Gyro(id);
      }

      @Override
      public void pollSlow() {
        for (PhoenixTalonPort t : talons) t.poll();
      }

      @Override
      public void requestConfigRefresh() {
        for (PhoenixTalonPort t : talons) t.requestConfigRefresh();
      }

      @Override
      public boolean ready() {
        return talons.stream().allMatch(PhoenixTalonPort::configKnown);
      }
    };
  }

  /** Deterministic ports; {@link SteppedDevices} keeps them by CAN ID for the robot-side fakes. */
  static Ports stepped(SteppedDevices devices) {
    return devices;
  }
}
