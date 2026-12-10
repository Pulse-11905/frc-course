package frc.robot.subsystems.arm;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import org.littletonrobotics.junction.Logger;

/**
 * The intake arm. It decides where the arm goes; its {@link ArmIO} talks to the hardware (a TalonFX
 * in SIM and on the robot, nothing in replay, where the inputs come from the log).
 */
public class Arm extends SubsystemBase {
  /** "Arrived" for commands that wait for the arm. */
  private static final double AT_GOAL_TOLERANCE_DEG = 1.5;

  private final ArmIO io;
  private final ArmIOInputsAutoLogged inputs = new ArmIOInputsAutoLogged();
  private double goalDegrees = ArmConstants.BOOT_ANGLE_DEG;
  private double positionDegrees = ArmConstants.BOOT_ANGLE_DEG;

  public Arm(ArmIO io) {
    this.io = io;
  }

  @Override
  public void periodic() {
    io.updateInputs(inputs);
    positionDegrees = inputs.positionDegrees;
    // Logged as inputs (Arm/PositionDegrees, ...): replay feeds them back from the log
    Logger.processInputs("Arm", inputs);
    Logger.recordOutput("Arm/GoalDegrees", goalDegrees);
  }

  /** The arm's angle as the robot reads it, in degrees (positive = up). */
  public double positionDegrees() {
    return positionDegrees;
  }

  private boolean atGoal() {
    return Math.abs(positionDegrees - goalDegrees) < AT_GOAL_TOLERANCE_DEG;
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

  /** Swing up to stowed. */
  public Command stow() {
    return goTo(ArmConstants.STOWED_DEG).withName("Arm.stow");
  }
}
