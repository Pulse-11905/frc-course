package frccourse.world.io;

/** Sensor ports for stepped mode: plain values the robot-side fakes read. */
public final class SteppedSensors {
  private SteppedSensors() {}

  public static final class Cancoder implements SensorPorts.Cancoder {
    private final int canId;
    private final double magnetOffsetRot;
    private double rawRot, rps;
    private double configuredOffsetRot;
    private boolean dead;

    public Cancoder(int canId, double magnetOffsetRot) {
      this.canId = canId;
      this.magnetOffsetRot = magnetOffsetRot;
    }

    @Override
    public int canId() {
      return canId;
    }

    @Override
    public synchronized void write(double shaftRot, double shaftRps) {
      if (dead) return;
      rawRot = shaftRot - magnetOffsetRot;
      rps = shaftRps;
    }

    @Override
    public synchronized void setDead(boolean d) {
      dead = d;
    }

    /** What the robot configured as MagnetOffset. */
    public synchronized void setConfiguredOffsetRot(double r) {
      configuredOffsetRot = r;
    }

    /** Reported absolute position, wrapped to [-0.5, 0.5). */
    public synchronized double absolutePositionRot() {
      double p = rawRot + configuredOffsetRot;
      return p - Math.floor(p + 0.5);
    }

    public synchronized double velocityRps() {
      return rps;
    }
  }

  public static final class Range implements SensorPorts.Range {
    private final int canId;
    private double distanceM = 4.0;
    private boolean dead;

    public Range(int canId) {
      this.canId = canId;
    }

    @Override
    public int canId() {
      return canId;
    }

    @Override
    public synchronized void write(double d) {
      distanceM = dead ? 4.0 : d;
    }

    @Override
    public synchronized void setDead(boolean d) {
      dead = d;
    }

    public synchronized double distanceM() {
      return distanceM;
    }
  }

  public static final class Gyro implements SensorPorts.Gyro {
    private final int canId;
    private double yawDeg, rate;

    public Gyro(int canId) {
      this.canId = canId;
    }

    @Override
    public int canId() {
      return canId;
    }

    @Override
    public synchronized void write(double yawDeg, double rate) {
      this.yawDeg = yawDeg;
      this.rate = rate;
    }

    public synchronized double yawDeg() {
      return yawDeg;
    }

    public synchronized double yawRateDegPerSec() {
      return rate;
    }
  }
}
