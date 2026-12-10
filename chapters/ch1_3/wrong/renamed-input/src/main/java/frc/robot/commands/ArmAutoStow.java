package frc.robot.commands;

import edu.wpi.first.wpilibj.DriverStation;
import edu.wpi.first.wpilibj.Timer;
import frc.robot.subsystems.arm.Arm;
import org.littletonrobotics.junction.Logger;

/**
 * Stows the arm by itself when the driver leaves it deployed: once the robot is enabled and the arm
 * has been down (below {@value #DEPLOYED_BELOW_DEG}°) for {@value #IDLE_S} seconds, {@link
 * #shouldStow()} turns true and the binding in {@code MechanismBindings} runs the arm's {@code
 * stow()}.
 *
 * <p>Given by the course in chapter 1.3. It was used to record {@code replay/arm-autostow.wpilog},
 * and the arm misbehaved. Task 1: find in that log <em>what</em> happened. Task 4: find
 * <em>why</em>, in this file, by replaying the log through your code, and fix it here. Keep the
 * class name, {@link #shouldStow()} and the log key {@code ArmAutoStow/Stow}: the grader reads
 * them.
 */
public final class ArmAutoStow {
  /** The arm counts as deployed below this angle (degrees). */
  public static final double DEPLOYED_BELOW_DEG = 10.0;

  /** How long the arm may stay deployed before it stows itself (seconds). */
  public static final double IDLE_S = 2.0;

  private final Arm arm;
  private final Timer deployedTimer = new Timer();

  public ArmAutoStow(Arm arm) {
    this.arm = arm;
  }

  /** Called once per robot loop (by a Trigger): true when the arm should stow itself now. */
  public boolean shouldStow() {
    boolean deployed = DriverStation.isEnabled() && arm.positionDegrees() < DEPLOYED_BELOW_DEG;
    if (deployed) {
      deployedTimer.start();
    } else {
      // Fixed: stop() only paused the timer, so the time added up over every deploy and the
      // second deploy stowed at once. Start from zero each time the arm comes down.
      deployedTimer.stop();
      deployedTimer.reset();
    }
    boolean stow = deployed && deployedTimer.hasElapsed(IDLE_S);
    Logger.recordOutput("ArmAutoStow/Stow", stow);
    return stow;
  }
}
