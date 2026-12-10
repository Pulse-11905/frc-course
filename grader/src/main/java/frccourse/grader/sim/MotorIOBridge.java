package frccourse.grader.sim;

import frccourse.world.io.SteppedTalon;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Stepped mode: makes a fake of the student's generic {@code MotorIO} interface (given from 1.3
 * on) backed by the world's deterministic {@link SteppedTalon}, without compiling against it. The
 * interface is matched by <b>method name</b>; the given MotorIO must use these names (chapter 1.3's
 * materials define it to match):
 *
 * <table>
 *   <tr><td>{@code updateInputs(inputs)}</td><td>sets public fields when present: {@code connected,
 *       positionRot, velocityRps, appliedVolts, statorCurrentAmps, supplyCurrentAmps, tempCelsius}</td></tr>
 *   <tr><td>{@code setVoltage(double)}</td><td>VoltageOut</td></tr>
 *   <tr><td>{@code setDutyCycle(double)}</td><td>DutyCycleOut</td></tr>
 *   <tr><td>{@code setPosition(double rot[, int slot[, double ffVolts]])}</td><td>PositionVoltage</td></tr>
 *   <tr><td>{@code setVelocity(double rps[, int slot[, double ffVolts]])}</td><td>VelocityVoltage</td></tr>
 *   <tr><td>{@code setMotionMagic(double rot[, int slot[, double ffVolts]])}</td><td>MotionMagicVoltage</td></tr>
 *   <tr><td>{@code stop()}</td><td>NeutralOut</td></tr>
 *   <tr><td>{@code follow(int leaderId, boolean opposed)}</td><td>Follower</td></tr>
 *   <tr><td>{@code resetPosition(double rot)}</td><td>setPosition on the sensor</td></tr>
 *   <tr><td>{@code configure(TalonFXConfiguration)}</td><td>the modelled parts of the config
 *       ({@link TalonConfigs}); also accepts a {@code SteppedTalon.Config}</td></tr>
 *   <tr><td>{@code enableSoftLimits(boolean)}</td><td>turns the configured soft limits on/off</td></tr>
 *   <tr><td>{@code stepped()}</td><td>escape hatch for given code that knows it runs stepped</td></tr>
 * </table>
 *
 * Other methods return a default (0, false, null) so a richer interface still loads.
 */
public final class MotorIOBridge {
  private MotorIOBridge() {}

  public static Object create(String interfaceName, SteppedTalon talon) {
    Class<?> iface;
    try {
      iface = Class.forName(interfaceName);
    } catch (ClassNotFoundException e) {
      throw new IllegalStateException("stepped scenario needs " + interfaceName + " in the robot project", e);
    }
    return Proxy.newProxyInstance(
        iface.getClassLoader(), new Class<?>[] {iface}, (proxy, m, a) -> call(talon, proxy, m, a));
  }

  private static Object call(SteppedTalon t, Object proxy, Method m, Object[] a) throws Throwable {
    String n = m.getName();
    int slot = a != null && a.length > 1 && a[1] instanceof Integer i ? i : 0;
    double ff = a != null && a.length > 2 && a[2] instanceof Double d ? d : 0.0;
    switch (n) {
      case "updateInputs" -> fill(a[0], t);
      case "setVoltage" -> t.setVoltage((Double) a[0]);
      case "setDutyCycle" -> t.setDutyCycle((Double) a[0]);
      case "setPosition" -> t.setPosition((Double) a[0], slot, ff);
      case "setVelocity" -> t.setVelocity((Double) a[0], slot, ff);
      case "setMotionMagic" -> t.setMotionMagic((Double) a[0], slot, ff);
      case "stop" -> t.setNeutral();
      case "follow" -> t.follow((Integer) a[0], (Boolean) a[1]);
      case "resetPosition" -> t.setSensorPosition((Double) a[0]);
      case "configure" -> {
        if (a[0] instanceof SteppedTalon.Config c) t.applyConfig(c);
        else if (a[0] != null && a[0].getClass().getName().equals("com.ctre.phoenix6.configs.TalonFXConfiguration")) {
          t.applyConfig(TalonConfigs.toStepped((com.ctre.phoenix6.configs.TalonFXConfiguration) a[0]));
        }
      }
      case "enableSoftLimits" -> {
        SteppedTalon.Config c = t.config();
        c.softForwardEnabled = (Boolean) a[0];
        c.softReverseEnabled = (Boolean) a[0];
        t.applyConfig(c);
      }
      case "stepped" -> {
        return t;
      }
      case "toString" -> {
        return "SteppedMotorIO(" + t.canId() + ")";
      }
      case "hashCode" -> {
        return System.identityHashCode(proxy);
      }
      case "equals" -> {
        return proxy == a[0];
      }
      default -> {
        if (m.isDefault()) return java.lang.reflect.InvocationHandler.invokeDefault(proxy, m, a);
      }
    }
    Class<?> r = m.getReturnType();
    if (r == boolean.class) return false;
    if (r == double.class) return 0.0;
    if (r == int.class) return 0;
    if (r == long.class) return 0L;
    return null;
  }

  private static void fill(Object inputs, SteppedTalon t) throws IllegalAccessException {
    set(inputs, "connected", t.connected());
    set(inputs, "positionRot", t.positionRot());
    set(inputs, "velocityRps", t.velocityRps());
    set(inputs, "appliedVolts", t.appliedVolts());
    set(inputs, "statorCurrentAmps", t.statorCurrentAmps());
    set(inputs, "supplyCurrentAmps", t.supplyCurrentAmps());
    set(inputs, "tempCelsius", 25.0);
  }

  private static void set(Object o, String name, Object v) throws IllegalAccessException {
    try {
      Field f = o.getClass().getField(name);
      f.set(o, v);
    } catch (NoSuchFieldException e) {
      // the interface's inputs don't have it
    }
  }
}
