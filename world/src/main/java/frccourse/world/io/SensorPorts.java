package frccourse.world.io;

/** The sensors the course robot has, as the world writes them (mechanism frame). */
public final class SensorPorts {
  private SensorPorts() {}

  /** An absolute encoder on a shaft (CANcoder). */
  public interface Cancoder {
    int canId();

    /**
     * The shaft's true position in rotations and velocity in rot/s. The device adds the magnet
     * offset the robot configures; {@code rawOffsetRot} is what the world adds so that the
     * course's documented offset reads 0 at the documented zero.
     */
    void write(double shaftRot, double shaftRps);

    void setDead(boolean dead);
  }

  /** A distance sensor (CANrange). */
  public interface Range {
    int canId();

    void write(double distanceM);

    void setDead(boolean dead);
  }

  /** A gyro (Pigeon 2), for the drive world. */
  public interface Gyro {
    int canId();

    void write(double yawDeg, double yawRateDegPerSec);
  }
}
