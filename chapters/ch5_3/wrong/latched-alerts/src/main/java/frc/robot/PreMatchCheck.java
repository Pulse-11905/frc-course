package frc.robot;

import frc.robot.subsystems.arm.Arm;
import frc.robot.subsystems.arm.ArmConstants;
import frc.robot.subsystems.elevator.Elevator;
import java.util.function.BooleanSupplier;
import org.littletonrobotics.junction.Logger;
import org.wpilib.command2.SubsystemBase;
import org.wpilib.driverstation.RobotState;
import org.wpilib.math.filter.Debouncer;
import org.wpilib.math.filter.Debouncer.DebounceType;
import org.wpilib.system.RobotController;
import org.wpilib.util.Alert;
import org.wpilib.util.Alert.Level;

/**
 * Chapter 5.3 task 1: the pre-match self-check. Every loop while the robot is disabled it checks
 * what would ruin the match, shows each problem as an {@link Alert} on the dashboard, and logs it
 * under {@code PreMatch/...}, so the log of a bad match shows what was wrong before it started.
 */
public class PreMatchCheck extends SubsystemBase {
  /** A battery below this, resting, won't last a match (volts). */
  public static final double MIN_BATTERY_VOLTS = 12.3;

  /** The arm can't really be further than this outside its hard stops (degrees). */
  private static final double ARM_MARGIN_DEG = 5.0;

  private final Arm arm;
  private final Elevator elevator;
  private final BooleanSupplier autoSelected;

  private final Alert notHomed =
      new Alert(
          "Pre-match: elevator not homed (operator X)",
          "Pre-match: elevator not homed (operator X)",
          Level.MEDIUM);
  private final Alert lowBattery =
      new Alert("Pre-match: battery low, swap it", "Pre-match: battery low, swap it", Level.MEDIUM);
  private final Alert noAuto =
      new Alert("Pre-match: no auto selected", "Pre-match: no auto selected", Level.MEDIUM);
  private final Alert armSensor =
      new Alert(
          "Pre-match: arm angle impossible, check its CANcoder",
          "Pre-match: arm angle impossible, check its CANcoder",
          Level.HIGH);

  // The battery sags for a moment when anything moves: only a voltage that stays low counts
  private final Debouncer batteryLow = new Debouncer(0.5, DebounceType.BOTH);

  // Once a problem is seen it stays up, "so nobody misses it"
  private boolean seenHoming, seenBattery, seenAuto, seenArm;

  public PreMatchCheck(Arm arm, Elevator elevator, BooleanSupplier autoSelected) {
    this.arm = arm;
    this.elevator = elevator;
    this.autoSelected = autoSelected;
  }

  @Override
  public void periodic() {
    boolean disabled = RobotState.isDisabled();
    boolean battery = batteryLow.calculate(RobotController.getBatteryVoltage() < MIN_BATTERY_VOLTS);
    double armDeg = arm.positionDegrees();
    boolean armImpossible =
        armDeg < ArmConstants.HARD_STOP_MIN_DEG - ARM_MARGIN_DEG
            || armDeg > ArmConstants.HARD_STOP_MAX_DEG + ARM_MARGIN_DEG;

    // Only while disabled: during a match these aren't the drive team's to fix
    seenHoming |= disabled && !elevator.isHomed();
    seenBattery |= disabled && battery;
    seenAuto |= disabled && !autoSelected.getAsBoolean();
    seenArm |= disabled && armImpossible;
    boolean problemHoming = disabled && seenHoming;
    boolean problemBattery = disabled && seenBattery;
    boolean problemAuto = disabled && seenAuto;
    boolean problemArm = disabled && seenArm;

    notHomed.set(problemHoming);
    lowBattery.set(problemBattery);
    noAuto.set(problemAuto);
    armSensor.set(problemArm);

    Logger.recordOutput("PreMatch/NotHomed", problemHoming);
    Logger.recordOutput("PreMatch/LowBattery", problemBattery);
    Logger.recordOutput("PreMatch/NoAuto", problemAuto);
    Logger.recordOutput("PreMatch/ArmSensor", problemArm);
    Logger.recordOutput(
        "PreMatch/Ready",
        disabled && !problemHoming && !problemBattery && !problemAuto && !problemArm);
  }
}
