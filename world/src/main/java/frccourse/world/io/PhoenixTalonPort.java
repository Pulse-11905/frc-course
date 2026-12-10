package frccourse.world.io;

import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.configs.MotorOutputConfigs;
import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.ControlModeValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import com.ctre.phoenix6.sim.ChassisReference;
import com.ctre.phoenix6.sim.TalonFXSimState;
import java.util.function.BooleanSupplier;

/**
 * A real-time motor port on a Phoenix 6 TalonFX sim device (the spike recipe). The world opens its
 * <em>own</em> handle by CAN ID; the robot code creates and configures the same ID itself, and both
 * handles talk to the same simulated device.
 *
 * <p>Mounting: {@code Orientation} encodes how the motor is mounted, so the sim's motor voltage is
 * already in the mechanism frame. A motor mounted "clockwise positive" needs the robot to set
 * {@code InvertedValue.Clockwise_Positive} for positive output to move the mechanism positive.
 *
 * <p>Neutral output: Phoenix's sim reports 0 V both in brake and coast. The world tells them apart
 * by polling the device's neutral mode and control mode through its own handle ({@link #poll()},
 * called by the world's slow thread): coast + neutral = open windings (no braking current).
 */
public final class PhoenixTalonPort implements MotorPort {
  private final int canId;
  private final TalonFX talon;
  private final TalonFXSimState sim;
  private final BooleanSupplier enabled;
  private final StatusSignal<ControlModeValue> controlMode;
  private final MotorOutputConfigs outputConfigs = new MotorOutputConfigs();
  private volatile boolean brakeNeutral; // factory default: coast
  private volatile boolean configKnown;
  private volatile boolean neutralRequest;
  private volatile boolean foc = true;
  private volatile boolean disconnected;
  private volatile double busVolts = 12.0;
  private volatile double lastMotorVolts = Double.NaN;
  private long lastConfigPollNanos;
  private static final boolean DEBUG = Boolean.getBoolean("course.debugPorts");
  private int debugCount;

  public PhoenixTalonPort(int canId, boolean mountedClockwisePositive, BooleanSupplier enabled) {
    this.canId = canId;
    this.talon = new TalonFX(canId, new CANBus());
    this.sim = talon.getSimState();
    this.sim.Orientation =
        mountedClockwisePositive ? ChassisReference.Clockwise_Positive : ChassisReference.CounterClockwise_Positive;
    this.sim.setMotorType(TalonFXSimState.MotorType.KrakenX60);
    this.enabled = enabled;
    this.controlMode = talon.getControlMode(false);
    // Keep the world's own signal alive even if robot code calls optimizeBusUtilization()
    this.controlMode.setUpdateFrequency(50);
  }

  @Override
  public int canId() {
    return canId;
  }

  public void setBusVolts(double volts) {
    busVolts = volts;
  }

  /** The device's motor voltage as the physics last read it (NaN before the first tick); no JNI call. */
  public double lastMotorVolts() {
    return lastMotorVolts;
  }

  /** The supply voltage the world gives the device. */
  public double busVolts() {
    return busVolts;
  }

  @Override
  public double terminalVolts() {
    sim.setSupplyVoltage(busVolts);
    if (disconnected) {
      return Double.NaN;
    }
    double v = sim.getMotorVoltage();
    lastMotorVolts = v;
    boolean neutral = !enabled.getAsBoolean() || neutralRequest;
    if (DEBUG && neutral && canId == 21 && debugCount++ % 200 == 0) {
      System.err.println("[world] port " + canId + " neutral v=" + v + " brake=" + brakeNeutral);
    }
    if (neutral && Math.abs(v) < 1e-9) {
      return brakeNeutral ? 0.0 : Double.NaN;
    }
    return v;
  }

  @Override
  public void writeRotor(double rotorRot, double rotorRps, double rotorRpss) {
    if (disconnected) {
      return;
    }
    sim.setRawRotorPosition(rotorRot);
    sim.setRotorVelocity(rotorRps);
    sim.setRotorAcceleration(rotorRpss);
  }

  /** Slow-thread poll (not the 1 ms physics thread): neutral mode and the active control mode. */
  public void poll() {
    controlMode.refresh();
    ControlModeValue m = controlMode.getValue();
    neutralRequest =
        m == ControlModeValue.NeutralOut
            || m == ControlModeValue.CoastOut
            || m == ControlModeValue.DisabledOutput;
    if (!neutralRequest && m != ControlModeValue.StaticBrake) {
      foc = m.name().endsWith("FOC"); // VoltageFOC, MotionMagicVoltageFOC, TorqueCurrentFOC, ...
    }
    if (m == ControlModeValue.StaticBrake) {
      neutralRequest = false; // static brake: shorted windings, like 0 V
    }
    long now = System.nanoTime();
    if (!configKnown || now - lastConfigPollNanos > 1_000_000_000L) {
      var st = talon.getConfigurator().refresh(outputConfigs, 0.3);
      if (st.isOK()) {
        brakeNeutral = outputConfigs.NeutralMode == NeutralModeValue.Brake;
        configKnown = true;
        lastConfigPollNanos = now;
      }
      if (Boolean.getBoolean("course.debugPorts")) {
        System.err.println("[world] port " + canId + " config " + st + " brake=" + brakeNeutral + " mode=" + m);
      }
    }
  }

  /**
   * Fault injection: the motor gets no power (its output is open) and the world stops writing its
   * rotor. Phoenix's simulator can't take a device off its bus: the robot's status signals keep
   * arriving with an OK status (a 0 Hz update frequency set through another handle doesn't stop
   * them either, tried 2026-12). Robot code learns about it the way chapter 1.6 teaches, through
   * the given {@code CanBus.status(canId, refreshStatus)}, which asks {@link
   * frccourse.world.World#motorDisconnected(int)} in the simulator.
   */
  @Override
  public boolean foc() {
    return foc;
  }

  @Override
  public void setDisconnected(boolean d) {
    disconnected = d;
  }

  @Override
  public boolean disconnected() {
    return disconnected;
  }

  /** The world's own handle (checks may read it; robot code never sees it). */
  public TalonFX talon() {
    return talon;
  }

  /** Forget the neutral mode read so far: the slow poll reads it again (after robot code configured it). */
  public void requestConfigRefresh() {
    configKnown = false;
  }

  /** True once the device's neutral mode has been read at least once. */
  public boolean configKnown() {
    return configKnown;
  }

  public boolean brakeNeutral() {
    return brakeNeutral;
  }
}
