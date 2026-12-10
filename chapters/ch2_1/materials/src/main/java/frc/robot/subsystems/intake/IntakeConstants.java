package frc.robot.subsystems.intake;

/**
 * The intake roller at the end of the arm (robot-spec.yml {@code arm.roller}). Given by the course;
 * Phase2SpecTest checks these numbers against the spec.
 */
public final class IntakeConstants {
  private IntakeConstants() {}

  /** CAN ID of the roller's TalonFX. */
  public static final int ROLLER_ID = 23;

  /** Motor (rotor) rotations per roller rotation. */
  public static final double ROLLER_GEAR_RATIO = 3.0;

  /** Voltage that pulls a ball in (positive = intaking). */
  public static final double INTAKE_VOLTS = 6.0;

  /** Stator current limit: a ball squeezed against the bumper must not cook the motor. */
  public static final double STATOR_LIMIT_AMPS = 30.0;
}
