package frccourse.world.io;

/**
 * Where a mechanism meets one motor controller. The world calls it on its own thread once per tick:
 * {@link #terminalVolts()} before the physics step, {@link #writeRotor} and {@link #reportCurrent}
 * after it. Everything is in the <em>mechanism frame</em> (positive = the mechanism's positive
 * direction, e.g. arm up), so the port hides how the motor is mounted.
 *
 * <p>Implementations: {@link PhoenixTalonPort} (real time, a Phoenix 6 TalonFX sim device) and
 * {@link SteppedTalon} (stepped, a deterministic model of the Talon's onboard control).
 */
public interface MotorPort {
  int canId();

  /** Terminal voltage now (mechanism frame). {@code NaN} = output open (coast): no current. */
  double terminalVolts();

  /**
   * The rotor's state, in rotations (mechanism frame) since the motor powered on. The controller
   * adds its own offsets (setPosition) on top, like real hardware.
   */
  void writeRotor(double rotorRot, double rotorRps, double rotorRpss);

  /** The current the physics computed for this motor this tick (for reporting and limits). */
  default void reportCurrent(double statorAmps, double supplyAmps) {}

  /**
   * Whether the device's active request runs FOC (a Talon's control mode ending in "FOC"). The
   * world's motor model follows it: Phoenix 6 26.70's sim models FOC and non-FOC differently.
   */
  default boolean foc() {
    return true;
  }

  /** Fault injection: a disconnected motor produces no torque and stops reporting. */
  void setDisconnected(boolean disconnected);

  boolean disconnected();
}
