package frc.robot.subsystems.shooter;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.math.filter.Debouncer;
import edu.wpi.first.math.filter.Debouncer.DebounceType;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import frc.robot.util.LoopTracer;
import frc.robot.util.MotorIO;
import frc.robot.util.MotorIOInputsAutoLogged;
import org.littletonrobotics.junction.Logger;

/**
 * The shooter: a flywheel on two Krakens, the second mounted facing the other way.
 *
 * <p>Chapter 2.5: the speed is held by the Talon's own velocity loop (VelocityVoltage): kV gives
 * the voltage a speed needs, kS the friction, and kP pushes back when a ball takes energy out. A
 * debounced {@link #ready()} gate says when a ball may go. Logs {@code Shooter/VelocityRpm}, {@code
 * Shooter/GoalRpm}, {@code Shooter/AtSpeed} and {@code Shooter/Ready}.
 *
 * <p>Chapter 5.1: every configuration is applied once, here in the constructor, while the robot is
 * still disabled; the loop only sends control requests, which cost nothing to wait for.
 */
public class Shooter extends SubsystemBase {
  private final MotorIO leader = MotorIO.create(ShooterConstants.LEADER_ID);
  private final MotorIOInputsAutoLogged leaderInputs = new MotorIOInputsAutoLogged();
  private final MotorIO follower = MotorIO.create(ShooterConstants.FOLLOWER_ID);
  private double goalRpm = 0.0;

  // Slot 0, in Phoenix's units for a flywheel measured in flywheel rotations (ratio 1).
  /** Volts per rotation per second: 12 V over the Kraken's free speed, 5800 rpm = 96.7 rot/s. */
  private static final double KV = 12.0 / (5800.0 / 60.0);

  /** Volts to overcome the flywheel's friction. */
  private static final double KS = 0.03;

  /** Volts per rotation per second of error: pushes the speed back after a shot. */
  private static final double KP = 0.8;

  /** "Ready" = within this many rpm of the goal ... */
  private static final double READY_TOLERANCE_RPM = 30.0;

  /** ... for this long (seconds), so a speed passing through the band on its way isn't ready. */
  private static final double READY_FOR_S = 0.06;

  private final Debouncer readyDebouncer = new Debouncer(READY_FOR_S, DebounceType.kRising);
  private boolean ready = false;
  private final TalonFXConfiguration config = new TalonFXConfiguration();

  public Shooter() {
    // Report flywheel rotations, positive = shooting
    config.Feedback.SensorToMechanismRatio = ShooterConstants.GEAR_RATIO;
    config.MotorOutput.Inverted = InvertedValue.CounterClockwise_Positive;
    // Coast: a flywheel that brakes hard wastes energy and stresses the belts
    config.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    config.CurrentLimits.StatorCurrentLimit = ShooterConstants.STATOR_LIMIT_AMPS;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    config.Slot0.kS = KS;
    config.Slot0.kV = KV;
    config.Slot0.kP = KP;

    TalonFXConfiguration followerConfig = new TalonFXConfiguration();
    followerConfig.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    followerConfig.CurrentLimits.StatorCurrentLimit = ShooterConstants.STATOR_LIMIT_AMPS;
    followerConfig.CurrentLimits.StatorCurrentLimitEnable = true;
    follower.configure(followerConfig);
    follower.follow(ShooterConstants.LEADER_ID, true);
  }

  @Override
  public void periodic() {
    LoopTracer.trace(
        "Shooter",
        () -> {
          leader.updateInputs(leaderInputs);
          Logger.processInputs("Shooter/Leader", leaderInputs);
          Logger.recordOutput("Shooter/VelocityRpm", velocityRpm());
          Logger.recordOutput("Shooter/GoalRpm", goalRpm);
          Logger.recordOutput("Shooter/AtSpeed", atSpeed());
          ready =
              readyDebouncer.calculate(
                  goalRpm > 0 && Math.abs(velocityRpm() - goalRpm) < READY_TOLERANCE_RPM);
          Logger.recordOutput("Shooter/Ready", ready);
        });
  }

  /** Flywheel speed in rotations per minute. */
  public double velocityRpm() {
    return leaderInputs.velocityRps * 60.0;
  }

  /** The speed the running spin-up asks for (0 when nothing runs the shooter). */
  public double goalRpm() {
    return goalRpm;
  }

  /** True when a spin-up is running and the flywheel is within tolerance of its speed, now. */
  public boolean atSpeed() {
    return goalRpm > 0
        && Math.abs(velocityRpm() - goalRpm) < ShooterConstants.AT_SPEED_TOLERANCE_RPM;
  }

  /**
   * True when the flywheel has been within {@value #READY_TOLERANCE_RPM} rpm of its goal for
   * {@value #READY_FOR_S} s: a ball fed now leaves at the right speed. Drops at once when a shot
   * takes the speed away.
   */
  public boolean ready() {
    return ready;
  }

  /**
   * Hold the flywheel at {@code rpm} with the Talon's velocity loop (call it every loop from a
   * command that requires the shooter); 0 lets it coast down.
   */
  public void setGoalRpm(double rpm) {
    if (rpm > 0 && goalRpm == 0) {
      // Only when a shot starts, not every loop
      leader.configure(config);
    }
    goalRpm = rpm;
    if (rpm > 0) {
      leader.setVelocity(rpm / 60.0, 0, 0.0);
    } else {
      leader.stop();
    }
  }

  /**
   * Hold the flywheel at {@code rpm} with the Talon's velocity loop while scheduled; it coasts down
   * when the command ends.
   */
  public Command spinUp(double rpm) {
    return runEnd(() -> setGoalRpm(rpm), () -> setGoalRpm(0.0))
        .withName("Shooter.spinUp(" + Math.round(rpm) + ")");
  }
}
