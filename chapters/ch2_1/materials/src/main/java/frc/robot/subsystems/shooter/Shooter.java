package frc.robot.subsystems.shooter;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import frc.robot.util.MotorIO;
import frc.robot.util.MotorIOInputsAutoLogged;
import org.littletonrobotics.junction.Logger;

/**
 * The shooter: a flywheel on two Krakens, the second mounted facing the other way.
 *
 * <p>Given by the course in chapter 2.1, with an <b>open-loop</b> {@link #spinUp(double)}: a fixed
 * voltage for the speed asked, worked out from the motor's free speed. Chapter 2.5 replaces it with
 * velocity control on the Talon; until then, don't edit it. Logs {@code Shooter/VelocityRpm},
 * {@code Shooter/GoalRpm} and {@code Shooter/AtSpeed}.
 */
public class Shooter extends SubsystemBase {
  private final MotorIO leader = MotorIO.create(ShooterConstants.LEADER_ID);
  private final MotorIOInputsAutoLogged leaderInputs = new MotorIOInputsAutoLogged();
  private final MotorIO follower = MotorIO.create(ShooterConstants.FOLLOWER_ID);
  private double goalRpm = 0.0;

  public Shooter() {
    TalonFXConfiguration config = new TalonFXConfiguration();
    // Report flywheel rotations, positive = shooting
    config.Feedback.SensorToMechanismRatio = ShooterConstants.GEAR_RATIO;
    config.MotorOutput.Inverted = InvertedValue.CounterClockwise_Positive;
    // Coast: a flywheel that brakes hard wastes energy and stresses the belts
    config.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    config.CurrentLimits.StatorCurrentLimit = ShooterConstants.STATOR_LIMIT_AMPS;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    leader.configure(config);

    TalonFXConfiguration followerConfig = new TalonFXConfiguration();
    followerConfig.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    followerConfig.CurrentLimits.StatorCurrentLimit = ShooterConstants.STATOR_LIMIT_AMPS;
    followerConfig.CurrentLimits.StatorCurrentLimitEnable = true;
    follower.configure(followerConfig);
    follower.follow(ShooterConstants.LEADER_ID, true);
  }

  @Override
  public void periodic() {
    leader.updateInputs(leaderInputs);
    Logger.processInputs("Shooter/Leader", leaderInputs);
    Logger.recordOutput("Shooter/VelocityRpm", velocityRpm());
    Logger.recordOutput("Shooter/GoalRpm", goalRpm);
    Logger.recordOutput("Shooter/AtSpeed", atSpeed());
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
   * Spin the flywheel towards {@code rpm} while scheduled, open loop (a fixed voltage); it coasts
   * down when the command ends.
   */
  public Command spinUp(double rpm) {
    return runEnd(
            () -> {
              goalRpm = rpm;
              leader.setVoltage(
                  ShooterConstants.OPEN_LOOP_FRICTION_VOLTS
                      + rpm / 60.0 * ShooterConstants.OPEN_LOOP_VOLTS_PER_RPS);
            },
            () -> {
              goalRpm = 0.0;
              leader.stop();
            })
        .withName("Shooter.spinUp(" + Math.round(rpm) + ")");
  }
}
