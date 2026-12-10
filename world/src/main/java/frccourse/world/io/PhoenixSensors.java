package frccourse.world.io;

import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.hardware.CANcoder;
import com.ctre.phoenix6.hardware.CANrange;
import com.ctre.phoenix6.hardware.Pigeon2;
import com.ctre.phoenix6.sim.CANcoderSimState;
import com.ctre.phoenix6.sim.CANrangeSimState;
import com.ctre.phoenix6.sim.Pigeon2SimState;

/** Real-time sensor ports on Phoenix 6 sim devices (the world's own handles). */
public final class PhoenixSensors {
  private PhoenixSensors() {}

  /**
   * A CANcoder on a shaft. Phoenix reports {@code raw + MagnetOffset}; the world writes {@code raw =
   * shaft - magnetOffsetRot}, so a robot that configures the documented offset reads the shaft's
   * true position.
   */
  public static final class Cancoder implements SensorPorts.Cancoder {
    private final int canId;
    private final CANcoderSimState sim;
    private final double magnetOffsetRot;
    private volatile boolean dead;

    public Cancoder(int canId, double magnetOffsetRot) {
      this.canId = canId;
      this.sim = new CANcoder(canId, new CANBus()).getSimState();
      this.magnetOffsetRot = magnetOffsetRot;
    }

    @Override
    public int canId() {
      return canId;
    }

    @Override
    public void write(double shaftRot, double shaftRps) {
      sim.setSupplyVoltage(12.0);
      if (dead) {
        return;
      }
      sim.setRawPosition(shaftRot - magnetOffsetRot);
      sim.setVelocity(shaftRps);
    }

    @Override
    public void setDead(boolean d) {
      dead = d;
    }
  }

  /** A CANrange distance sensor. Dead = reads nothing (far). */
  public static final class Range implements SensorPorts.Range {
    private final int canId;
    private final CANrangeSimState sim;
    private volatile boolean dead;

    public Range(int canId) {
      this.canId = canId;
      this.sim = new CANrange(canId, new CANBus()).getSimState();
    }

    @Override
    public int canId() {
      return canId;
    }

    @Override
    public void write(double distanceM) {
      sim.setSupplyVoltage(12.0);
      sim.setDistance(dead ? 4.0 : distanceM);
    }

    @Override
    public void setDead(boolean d) {
      dead = d;
    }
  }

  /** A Pigeon 2 (yaw only). */
  public static final class Gyro implements SensorPorts.Gyro {
    private final int canId;
    private final Pigeon2SimState sim;

    public Gyro(int canId) {
      this.canId = canId;
      this.sim = new Pigeon2(canId, new CANBus()).getSimState();
    }

    @Override
    public int canId() {
      return canId;
    }

    @Override
    public void write(double yawDeg, double yawRateDegPerSec) {
      sim.setSupplyVoltage(12.0);
      sim.setRawYaw(yawDeg);
      sim.setAngularVelocityZ(yawRateDegPerSec);
    }
  }
}
