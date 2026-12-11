package frc.robot.subsystems.arm;

/**
 * The intake arm on the course robot (robot-spec.yml {@code arm}). Given by the course (do not
 * edit); ArmSpecTest checks these numbers against the spec. Angles: degrees from horizontal,
 * positive = up.
 */
public final class ArmConstants {
  private ArmConstants() {}

  /** CAN ID of the arm's TalonFX. */
  public static final int MOTOR_ID = 21;

  /** CAN ID of the CANcoder on the arm axle (used from chapter 1.4). */
  public static final int CANCODER_ID = 22;

  /**
   * Chapter 1.4: the CANcoder's magnet offset on the course robot (rotations), what Phoenix Tuner
   * reports when the arm is level. With it configured, the CANcoder reads the arm's angle from
   * horizontal (in rotations, positive = up).
   */
  public static final double CANCODER_MAGNET_OFFSET_ROT = -0.137;

  /** CANcoder rotations per arm rotation: it sits on the arm's axle (used from chapter 1.4). */
  public static final double CANCODER_TO_ARM_RATIO = 1.0;

  /** Motor (rotor) rotations per arm rotation. */
  public static final double GEAR_RATIO = 60.0;

  /** Until chapter 1.4: at power-on the arm rests on its stowed hard stop, here. */
  public static final double BOOT_ANGLE_DEG = 112.0;

  /** Hard stops: deployed (resting on the bumper) and stowed (past vertical). */
  public static final double HARD_STOP_MIN_DEG = -8.0;

  public static final double HARD_STOP_MAX_DEG = 112.0;

  /** Where deploy() and stow() aim. */
  public static final double DEPLOYED_DEG = -5.0;

  public static final double STOWED_DEG = 105.0;

  /**
   * Chapter 1.2: the other angles the course's buttons send the arm to with goTo(angle) (B, X and
   * the left bumper, see MechanismBindings). The scenarios hold and move between these.
   */
  public static final double HOLD_DEG = 45.0;

  public static final double LOW_DEG = 20.0;

  public static final double HIGH_DEG = 75.0;

  /** Chapter 1.1's voltage commands (positive = up, once the motor is set up right). */
  public static final double DEPLOY_VOLTS = -4.0;

  public static final double STOW_VOLTS = 4.0;

  /** After a move, a small push keeps the arm on its stop. */
  public static final double HOLD_DOWN_VOLTS = -0.5;

  public static final double HOLD_UP_VOLTS = 0.5;

  /** A move gives up after this long (seconds) and holds. */
  public static final double MOVE_TIMEOUT_S = 2.0;
}
