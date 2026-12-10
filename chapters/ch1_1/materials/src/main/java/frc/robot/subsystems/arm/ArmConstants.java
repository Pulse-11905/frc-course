package frc.robot.subsystems.arm;

/**
 * The intake arm on the course robot (robot-spec.yml {@code arm}). Given by the course; ArmSpecTest
 * checks these numbers against the spec. Angles: degrees from horizontal, positive = up.
 */
public final class ArmConstants {
  private ArmConstants() {}

  /** CAN ID of the arm's TalonFX. */
  public static final int MOTOR_ID = 21;

  /** CAN ID of the CANcoder on the arm axle (used from chapter 1.4). */
  public static final int CANCODER_ID = 22;

  /** Motor (rotor) rotations per arm rotation. */
  public static final double GEAR_RATIO = 60.0;

  /** At power-on the arm rests on its stowed hard stop, here. */
  public static final double BOOT_ANGLE_DEG = 112.0;

  /** Hard stops: deployed (resting on the bumper) and stowed (past vertical). */
  public static final double HARD_STOP_MIN_DEG = -8.0;

  public static final double HARD_STOP_MAX_DEG = 112.0;

  /** Where the given commands aim. */
  public static final double DEPLOYED_DEG = -5.0;

  public static final double STOWED_DEG = 105.0;

  /** The given commands' voltages (positive = up, once the motor is set up right). */
  public static final double DEPLOY_VOLTS = -4.0;

  public static final double STOW_VOLTS = 4.0;

  /** After a move, a small push keeps the arm on its stop. */
  public static final double HOLD_DOWN_VOLTS = -0.5;

  public static final double HOLD_UP_VOLTS = 0.5;

  /** A move gives up after this long (seconds) and holds. */
  public static final double MOVE_TIMEOUT_S = 2.0;
}
