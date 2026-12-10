package frc.robot.subsystems.arm;

import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import edu.wpi.first.math.MathUtil;
import edu.wpi.first.math.controller.PIDController;
import edu.wpi.first.wpilibj2.command.Command;
import org.littletonrobotics.junction.Logger;

/**
 * The arm controlled the way you did it in basicsim26: a {@link PIDController} on the main
 * controller (the roboRIO) computes a voltage every robot loop and sends it to the Talon. Chapter
 * 1.2, task 1: given by the course, don't edit it.
 *
 * <p>The loop runs only as often as the robot loop does. When the loop is late, the Talon keeps
 * applying the last voltage it was sent, whatever the arm is doing in the meantime.
 *
 * <p>Until your {@code Arm} has its own {@code goTo(angle)} (task 2), the course's arm buttons run
 * {@link #goTo(double)} instead (see MechanismBindings).
 */
public final class ArmPidOnRio {
  /** Volts per degree of error (20 V per radian). */
  public static final double KP = 0.35;

  /** Volts per degree-per-second of error change. */
  public static final double KD = 0.0;

  /** The most voltage the loop asks for. */
  public static final double MAX_VOLTS = 12.0;

  private final Arm arm;
  // A second handle to the arm's motor: the PID sends its voltage through it.
  private final TalonFX motor = new TalonFX(ArmConstants.MOTOR_ID);
  private final VoltageOut request = new VoltageOut(0).withEnableFOC(false);

  public ArmPidOnRio(Arm arm) {
    this.arm = arm;
  }

  /** Move to an angle and hold it there with the PID on the main controller. */
  public Command goTo(double angleDegrees) {
    PIDController pid = new PIDController(KP, 0, KD);
    return arm.run(
            () -> {
              double volts =
                  MathUtil.clamp(
                      pid.calculate(arm.positionDegrees(), angleDegrees), -MAX_VOLTS, MAX_VOLTS);
              motor.setControl(request.withOutput(volts));
              Logger.recordOutput("Arm/SetpointDegrees", angleDegrees);
              Logger.recordOutput("Arm/PidOnRio/Volts", volts);
            })
        .beforeStarting(pid::reset)
        .withName("ArmPidOnRio.goTo(" + angleDegrees + ")");
  }
}
