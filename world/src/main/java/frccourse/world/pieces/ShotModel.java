package frccourse.world.pieces;

/**
 * Whether a shot scores: a formula, not physics (plan 03, world v2). The ball leaves at the fixed
 * exit angle with a speed proportional to the flywheel's surface speed, from a height that rises
 * with the elevator; it scores when its height at the goal's distance is within {@link
 * #TOLERANCE_M} of the low or high goal.
 *
 * <p>The constants are chosen so that the robot-spec shots (low: 0.20 m / 3200 rpm, high: 0.60 m /
 * 4200 rpm) score from {@link #NOMINAL_DISTANCE_M} with a full-speed flywheel, and a flywheel that
 * hasn't recovered from the previous shot's {@code shotEnergyLossFraction} falls short.
 */
public final class ShotModel {
  /** Fraction of the flywheel surface speed the ball leaves with. */
  public static final double EFFICIENCY = 0.2535;
  /** Ball exit height above the floor with the elevator at 0. */
  public static final double BASE_HEIGHT_M = 0.45;
  /** Distance from the robot center to the goal for the fixed-pose phases (no drive yet). */
  public static final double NOMINAL_DISTANCE_M = 1.22;
  public static final double TOLERANCE_M = 0.10;

  public enum Result {
    LOW,
    HIGH,
    MISS_SHORT,
    MISS_LONG
  }

  public record Shot(Result result, double heightAtGoalM, double exitSpeedMps, double distanceM) {
    public boolean scored() {
      return result == Result.LOW || result == Result.HIGH;
    }
  }

  private final double exitAngleRad;
  private final double wheelRadiusM;
  private final double lowM;
  private final double highM;

  public ShotModel(double exitAngleDeg, double wheelRadiusM, double lowGoalM, double highGoalM) {
    this.exitAngleRad = Math.toRadians(exitAngleDeg);
    this.wheelRadiusM = wheelRadiusM;
    this.lowM = lowGoalM;
    this.highM = highGoalM;
  }

  /**
   * @param flywheelRps flywheel speed when the ball enters (rotations/s)
   * @param speedNoise multiplicative noise on the exit speed (e.g. 0.01 × a standard normal)
   */
  public Shot shoot(double flywheelRps, double elevatorM, double distanceM, double speedNoise) {
    double v = Math.abs(flywheelRps) * 2 * Math.PI * wheelRadiusM * EFFICIENCY * (1 + speedNoise);
    double h0 = BASE_HEIGHT_M + elevatorM;
    double c = Math.cos(exitAngleRad);
    double y;
    if (v < 1e-6 || flywheelRps <= 0) {
      y = Double.NEGATIVE_INFINITY;
    } else {
      y = h0 + distanceM * Math.tan(exitAngleRad) - 9.81 * distanceM * distanceM / (2 * v * v * c * c);
    }
    Result r;
    if (Math.abs(y - highM) <= TOLERANCE_M) r = Result.HIGH;
    else if (Math.abs(y - lowM) <= TOLERANCE_M) r = Result.LOW;
    else if (y < lowM) r = Result.MISS_SHORT;
    else if (y < highM) r = Result.MISS_SHORT; // between the goals: hits the face below high
    else r = Result.MISS_LONG;
    return new Shot(r, y, v, distanceM);
  }
}
