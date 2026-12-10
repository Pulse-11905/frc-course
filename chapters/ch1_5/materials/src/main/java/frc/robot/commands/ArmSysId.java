package frc.robot.commands;

import static edu.wpi.first.units.Units.Second;
import static edu.wpi.first.units.Units.Seconds;
import static edu.wpi.first.units.Units.Volts;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import edu.wpi.first.wpilibj2.command.sysid.SysIdRoutine;
import edu.wpi.first.wpilibj2.command.sysid.SysIdRoutine.Direction;
import frc.robot.subsystems.arm.Arm;
import java.util.function.DoubleConsumer;
import org.littletonrobotics.junction.Logger;

/**
 * The arm's SysId routine (chapter 1.5): the four tests WPILib's SysId tool fits kS, kV, kA and kG
 * from. Given by the course; the part you write is the voltage path: the {@code DoubleConsumer}
 * that makes the arm's motor output exactly that many volts (positive = up), with nothing else (no
 * closed loop, no feedforward) on top.
 *
 * <p>Each test stays inside a safe range ({@value #LOW_DEG}° to {@value #HIGH_DEG}°) and stops
 * there, so the arm never runs into a hard stop: up tests start from {@value #LOW_DEG}°, down tests
 * from stowed. The test state is logged as {@code Arm/SysIdState} ("quasistatic-forward", ...,
 * "none"); with {@code Arm/AppliedVolts}, {@code Arm/PositionDegrees} and {@code
 * Arm/VelocityDegPerSec} from your inputs, that's everything SysId needs from the log.
 */
public final class ArmSysId {
  /** Quasistatic ramp (volts per second): slow, so acceleration stays near zero. */
  public static final double RAMP_VOLTS_PER_S = 0.5;

  /** Dynamic step (volts): fast enough to see acceleration, slow enough to stop in range. */
  public static final double STEP_VOLTS = 2.0;

  /** No test runs longer than this (seconds). */
  public static final double TIMEOUT_S = 6.0;

  /** The safe range: up tests start at LOW_DEG and stop above HIGH_DEG, down tests the reverse. */
  public static final double LOW_DEG = 20.0;

  public static final double HIGH_DEG = 100.0;

  private final Arm arm;
  private final SysIdRoutine routine;

  /**
   * @param arm the arm (the routine requires it, so nothing else drives it meanwhile)
   * @param volts makes the arm's motor output this many volts, positive = up
   */
  public ArmSysId(Arm arm, DoubleConsumer volts) {
    this.arm = arm;
    routine =
        new SysIdRoutine(
            new SysIdRoutine.Config(
                Volts.per(Second).of(RAMP_VOLTS_PER_S),
                Volts.of(STEP_VOLTS),
                Seconds.of(TIMEOUT_S),
                state -> Logger.recordOutput("Arm/SysIdState", state.toString())),
            new SysIdRoutine.Mechanism(v -> volts.accept(v.in(Volts)), null, arm));
  }

  private boolean aboveRange() {
    return arm.positionDegrees() > HIGH_DEG;
  }

  private boolean belowRange() {
    return arm.positionDegrees() < LOW_DEG;
  }

  public Command quasistaticUp() {
    return routine.quasistatic(Direction.kForward).until(this::aboveRange);
  }

  public Command quasistaticDown() {
    return routine.quasistatic(Direction.kReverse).until(this::belowRange);
  }

  public Command dynamicUp() {
    return routine.dynamic(Direction.kForward).until(this::aboveRange);
  }

  public Command dynamicDown() {
    return routine.dynamic(Direction.kReverse).until(this::belowRange);
  }

  /**
   * All four tests, each from its start position, then stow (about 20 s). Disable to stop it at any
   * time.
   */
  public Command all() {
    return Commands.sequence(
            arm.goTo(LOW_DEG),
            Commands.waitSeconds(0.5),
            quasistaticUp(),
            arm.stow(),
            Commands.waitSeconds(0.5),
            quasistaticDown(),
            arm.goTo(LOW_DEG),
            Commands.waitSeconds(0.5),
            dynamicUp(),
            arm.stow(),
            Commands.waitSeconds(0.5),
            dynamicDown(),
            arm.stow())
        .withName("ArmSysId.all");
  }
}
