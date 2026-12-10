package frc.robot.subsystems.shooter;

import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.signals.NeutralModeValue;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import frc.robot.util.LoopTracer;
import frc.robot.util.MotorIO;
import frc.robot.util.MotorIOInputsAutoLogged;
import org.littletonrobotics.junction.Logger;

/**
 * The shooter's flywheel: two Krakens on one wheel, the second facing the other way. Chapter 5.1:
 * every configuration is applied once, here in the constructor, while the robot is still disabled;
 * the loop only sends control requests, which cost nothing to wait for.
 *
 * <p>STAND-IN until the Phase 2–4 merge: on the full course robot this is the shooter from chapter
 * 2.5.
 */
public class Flywheel extends SubsystemBase {
  private static final double STATOR_LIMIT_AMPS = 60.0;
  // Slot 0, in Phoenix's units for the flywheel (rotations per second).
  private static final double KS = 0.25; // volts to overcome friction
  private static final double KV = 0.12; // volts per rps: 12 V / 100 rps free speed
  private static final double KP = 0.5; // volts per rps of error

  private final MotorIO leader = MotorIO.create(FlywheelConstants.LEADER_ID);
  private final MotorIOInputsAutoLogged leaderInputs = new MotorIOInputsAutoLogged();
  private final MotorIO follower = MotorIO.create(FlywheelConstants.FOLLOWER_ID);
  private final TalonFXConfiguration config = new TalonFXConfiguration();
  private double goalRpm = 0.0;

  public Flywheel() {
    config.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    config.CurrentLimits.StatorCurrentLimit = STATOR_LIMIT_AMPS;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    config.Feedback.SensorToMechanismRatio = FlywheelConstants.GEAR_RATIO;
    config.Slot0.kS = KS;
    config.Slot0.kV = KV;
    config.Slot0.kP = KP;

    TalonFXConfiguration followerConfig = new TalonFXConfiguration();
    followerConfig.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    followerConfig.CurrentLimits.StatorCurrentLimit = STATOR_LIMIT_AMPS;
    followerConfig.CurrentLimits.StatorCurrentLimitEnable = true;
    follower.configure(followerConfig);
    follower.follow(FlywheelConstants.LEADER_ID, true);
  }

  @Override
  public void periodic() {
    LoopTracer.trace(
        "Flywheel",
        () -> {
          leader.updateInputs(leaderInputs);
          Logger.processInputs("Flywheel/Leader", leaderInputs);
          Logger.recordOutput("Flywheel/VelocityRpm", velocityRpm());
          Logger.recordOutput("Flywheel/GoalRpm", goalRpm);
        });
  }

  /** Spin to this speed (rpm); 0 lets the wheel coast down. */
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

  public double velocityRpm() {
    return leaderInputs.velocityRps * 60.0;
  }

  /** At the goal speed, ready to shoot. */
  public boolean atGoal() {
    return goalRpm > 0
        && Math.abs(velocityRpm() - goalRpm) <= goalRpm * FlywheelConstants.AT_SPEED_FRACTION;
  }
}
