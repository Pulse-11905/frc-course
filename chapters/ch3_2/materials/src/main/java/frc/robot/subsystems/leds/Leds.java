package frc.robot.subsystems.leds;

import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.controls.SolidColor;
import com.ctre.phoenix6.hardware.CANdle;
import com.ctre.phoenix6.signals.RGBWColor;
import frccourse.world.World;
import org.littletonrobotics.junction.Logger;
import org.wpilib.command2.Command;
import org.wpilib.command2.SubsystemBase;
import org.wpilib.framework.RobotBase;

/**
 * The robot's LEDs: a CANdle (robot-spec.yml {@code leds}) with its strip, one colour at a time.
 * Given by the course for chapter 3.2; don't edit it. Show a colour with {@link #show(Color)} (a
 * command, so the LEDs are a subsystem like any other: one owner at a time, and a default command).
 * Logs {@code Leds/Color}. In SIM it also tells the course world the colour (Phoenix's CANdle
 * simulation can't show it), which is how the grader sees your LEDs.
 */
public class Leds extends SubsystemBase {
  /** CAN ID of the CANdle. */
  public static final int CANDLE_ID = 61;

  /** LEDs: 8 on the CANdle itself, then the strip. */
  public static final int LED_COUNT = 8 + 40;

  /** The course's LED colours. */
  public enum Color {
    OFF(0, 0, 0),
    /** No ball in the robot. */
    NO_PIECE(255, 80, 0),
    /** A ball is held. */
    HAS_PIECE(0, 255, 0),
    /** Automation is off: the driver has manual control. */
    MANUAL(160, 0, 255);

    public final int r;
    public final int g;
    public final int b;

    Color(int r, int g, int b) {
      this.r = r;
      this.g = g;
      this.b = b;
    }
  }

  private final CANdle candle = new CANdle(CANDLE_ID, new CANBus());
  private final SolidColor request = new SolidColor(0, LED_COUNT - 1);
  private Color current = null;

  public Leds() {
    set(Color.OFF);
  }

  private void set(Color c) {
    if (c == current) {
      return;
    }
    current = c;
    candle.setControl(request.withColor(new RGBWColor(c.r, c.g, c.b)));
    Logger.recordOutput("Leds/Color", c.name());
    World w = RobotBase.isSimulation() ? World.current() : null;
    if (w != null) {
      w.leds().report(c.r, c.g, c.b);
    }
  }

  /** Shows a colour for as long as the command runs. */
  public Command show(Color c) {
    return run(() -> set(c)).ignoringDisable(true).withName("Leds.show(" + c + ")");
  }
}
