package frc.robot.util;

import frc.robot.Constants;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.littletonrobotics.junction.networktables.LoggedNetworkNumber;

/**
 * A number you can change while the robot runs. With {@link Constants#tuningMode} on, it's
 * published under {@code /Tuning/<key>} in NetworkTables (AdvantageScope's tuning mode, or any
 * dashboard, can edit it) and AdvantageKit logs every change as an input, so replay sees the same
 * values. With tuning mode off it's a constant: its default.
 *
 * <p>Given by the course (chapter 1.5), in the style of FRC 6328's {@code LoggedTunableNumber}.
 * Typical use: one per gain, then push them to the motor controller only when one changed:
 *
 * <pre>{@code
 * private final LoggedTunableNumber kP = new LoggedTunableNumber("Wrist/kP", 30.0);
 * ...
 * LoggedTunableNumber.ifChanged(hashCode(), values -> io.setPid(values[0]), kP);
 * }</pre>
 */
public class LoggedTunableNumber {
  private static final String TABLE = "/Tuning";

  private final String key;
  private final double defaultValue;
  private final LoggedNetworkNumber dashboardNumber;
  private final Map<Integer, Double> lastSeen = new HashMap<>();

  /**
   * @param key where it's published, under {@code /Tuning/}, e.g. {@code "Arm/kP"}
   * @param defaultValue its value until someone changes it (and always, with tuning mode off)
   */
  public LoggedTunableNumber(String key, double defaultValue) {
    this.key = TABLE + "/" + key;
    this.defaultValue = defaultValue;
    this.dashboardNumber =
        Constants.tuningMode ? new LoggedNetworkNumber(this.key, defaultValue) : null;
  }

  /** The current value. */
  public double get() {
    return dashboardNumber != null ? dashboardNumber.get() : defaultValue;
  }

  /**
   * True the first time a caller asks, and then whenever the value differs from what that caller
   * saw last. {@code id} tells callers apart (each user passes its own, e.g. its {@code
   * hashCode()}), so two subsystems can watch the same number.
   */
  public boolean hasChanged(int id) {
    double value = get();
    Double last = lastSeen.get(id);
    if (last == null || value != last) {
      lastSeen.put(id, value);
      return true;
    }
    return false;
  }

  /**
   * Runs {@code action} with every number's current value (in the order given) when any of them
   * changed since this {@code id} last asked; the first call always runs it.
   */
  public static void ifChanged(int id, Consumer<double[]> action, LoggedTunableNumber... numbers) {
    boolean changed = false;
    for (LoggedTunableNumber n : numbers) {
      changed |= n.hasChanged(id); // ask every one, so each remembers this value
    }
    if (changed) {
      double[] values = new double[numbers.length];
      for (int i = 0; i < numbers.length; i++) {
        values[i] = numbers[i].get();
      }
      action.accept(values);
    }
  }

  /** The full NetworkTables key, e.g. {@code /Tuning/Arm/kP}. */
  public String key() {
    return key;
  }
}
