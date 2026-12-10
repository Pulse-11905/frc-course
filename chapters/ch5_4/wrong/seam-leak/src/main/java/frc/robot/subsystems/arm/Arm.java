package frc.robot.subsystems.arm;

import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.hardware.TalonFX;
import frc.robot.util.LoggedTunableNumber;
import java.util.function.DoublePredicate;
import java.util.function.DoubleSupplier;
import org.littletonrobotics.junction.Logger;
import org.wpilib.command2.Command;
import org.wpilib.command2.Commands;
import org.wpilib.command2.SubsystemBase;
import org.wpilib.driverstation.RobotState;
import org.wpilib.util.Alert;
import org.wpilib.util.Alert.Level;

/**
 * The intake arm. It decides where the arm goes; its {@link ArmIO} talks to the hardware (a TalonFX
 * in SIM and on the robot, nothing in replay, where the inputs come from the log).
 */
public class Arm extends SubsystemBase {
  /** "Arrived" for commands that wait for the arm. */
  private static final double AT_GOAL_TOLERANCE_DEG = 1.5;

  /** Manual control: the fastest the operator's stick moves the arm (degrees per second). */
  private static final double MANUAL_DEG_PER_S = 60.0;

  // Chapter 1.5: the closed-loop gain and the Motion Magic limits, live-tunable in tuning mode
  // (Constants.tuningMode) under /Tuning/Arm/..., in the Talon's units. The defaults are the values
  // tuned in the sim on the moves scenario.
  /** Volts per arm rotation of error. */
  private final LoggedTunableNumber kP = new LoggedTunableNumber("Arm/kP", 60.0);

  /** Volts per arm rotation per second of error change. */
  private final LoggedTunableNumber kD = new LoggedTunableNumber("Arm/kD", 2.0);

  /** Motion Magic cruise velocity, arm rotations per second (0.5 = 180°/s). */
  private final LoggedTunableNumber cruise = new LoggedTunableNumber("Arm/CruiseRotPerSec", 0.5);

  /** Motion Magic acceleration, arm rotations per second squared. */
  private final LoggedTunableNumber accel = new LoggedTunableNumber("Arm/AccelRotPerSec2", 1.5);

  // Chapter 1.6: what the drive team sees on the dashboard when the arm's motor drops off the bus
  private final Alert disconnectedAlert =
      new Alert(
          "Arm motor disconnected (CAN ID " + ArmConstants.MOTOR_ID + ")",
          "Arm motor disconnected (CAN ID " + ArmConstants.MOTOR_ID + ")",
          Level.HIGH);

  private final ArmIO io;
  private final ArmIOInputsAutoLogged inputs = new ArmIOInputsAutoLogged();
  // After the upgrade the IO's current reading broke, so read it straight from the motor here
  private final TalonFX motor = new TalonFX(ArmConstants.MOTOR_ID, new CANBus());
  private double goalDegrees = ArmConstants.BOOT_ANGLE_DEG;

  /** False until a goal has been sent since the robot was last disabled. */
  private boolean holding = false;

  public Arm(ArmIO io) {
    this.io = io;
  }

  @Override
  public void periodic() {
    io.updateInputs(inputs);
    // Logged as inputs (Arm/PositionDegrees, ...): replay feeds them back from the log
    Logger.processInputs("Arm", inputs);
    disconnectedAlert.set(!inputs.connected);
    Logger.recordOutput("Arm/MotorCurrentAmps", motor.getStatorCurrent().getValueAsDouble());

    // Chapter 1.6: while disabled, forget the old goal and aim at where the arm is now (the Talon
    // keeps the last request through a disable). Enabled before anyone asked for a move (also the
    // first enable after boot), hold where it is: never finish a move nobody wants any more, and
    // never go limp
    if (RobotState.isDisabled() || !holding) {
      goalDegrees = inputs.positionDegrees;
      io.setGoal(goalDegrees);
      holding = RobotState.isEnabled();
    }
    Logger.recordOutput("Arm/GoalDegrees", goalDegrees);

    // Push gains to the Talon only when one changed (always once, on the first loop): a config
    // write is slow on a real CAN bus, so never every loop
    LoggedTunableNumber.ifChanged(hashCode(), v -> io.setPid(v[0], v[1]), kP, kD);
    LoggedTunableNumber.ifChanged(hashCode(), v -> io.setMotionMagic(v[0], v[1]), cruise, accel);
  }

  /** The arm's angle as the robot reads it, in degrees (positive = up). */
  public double positionDegrees() {
    return inputs.positionDegrees;
  }

  private boolean atGoal() {
    return Math.abs(inputs.positionDegrees - goalDegrees) < AT_GOAL_TOLERANCE_DEG;
  }

  /**
   * Move to an angle (degrees, positive = up) along a Motion Magic profile, and finish when it's
   * there. The Talon keeps holding the angle afterwards.
   */
  public Command goTo(double angleDegrees) {
    return runOnce(
            () -> {
              goalDegrees = angleDegrees;
              io.setGoal(angleDegrees);
            })
        .andThen(Commands.waitUntil(this::atGoal))
        .withName("Arm.goTo(" + angleDegrees + ")");
  }

  /** Swing down onto the bumper. */
  public Command deploy() {
    return goTo(ArmConstants.DEPLOYED_DEG).withName("Arm.deploy");
  }

  /**
   * Manual control (chapter 3.2's override): the stick (-1 to 1, positive = up) moves the goal at
   * up to {@value #MANUAL_DEG_PER_S}°/s, between deployed and stowed, starting from where the arm
   * is. The Talon's Motion Magic follows the moving goal. Every new goal is asked of {@code
   * allowed} first (the superstructure's interlock): a refused step leaves the goal where it was.
   */
  public Command manual(DoubleSupplier stick, DoublePredicate allowed) {
    return run(() -> {
          double step = Math.clamp(stick.getAsDouble(), -1.0, 1.0) * MANUAL_DEG_PER_S * 0.02;
          double next =
              Math.clamp(goalDegrees + step, ArmConstants.DEPLOYED_DEG, ArmConstants.STOWED_DEG);
          if (allowed.test(next)) {
            goalDegrees = next;
          }
          io.setGoal(goalDegrees);
        })
        .beforeStarting(() -> goalDegrees = inputs.positionDegrees)
        .withName("Arm.manual");
  }

  /** Swing up to stowed. */
  public Command stow() {
    return goTo(ArmConstants.STOWED_DEG).withName("Arm.stow");
  }

  /**
   * Chapter 1.5: SysId drives the arm through this, the plain voltage (positive = up) with no
   * closed loop and no feedforward on top, so the log shows how the arm itself answers a voltage.
   */
  public void runCharacterization(double volts) {
    io.setVoltage(volts);
  }
}
