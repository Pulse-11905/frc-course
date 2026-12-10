package frccourse.world.physics;

/** Coulomb (dry) friction with stiction, plus viscous friction. Pure helper. */
public final class Friction {
  private Friction() {}

  /** Below this speed (rad/s or m/s) a body counts as stopped for stiction. */
  public static final double STICK_SPEED = 1e-4;

  /**
   * New velocity after {@code h} seconds of the given driving force (everything but friction), with
   * Coulomb friction {@code coulomb} (≥ 0) and inertia {@code inertia}. Friction never reverses the
   * motion within a step and holds a stopped body until the driving force beats it.
   */
  public static double step(double velocity, double drive, double coulomb, double inertia, double h) {
    if (Math.abs(velocity) < STICK_SPEED) {
      if (Math.abs(drive) <= coulomb) {
        return 0.0;
      }
      double net = drive - Math.signum(drive) * coulomb;
      return velocity + net / inertia * h;
    }
    double net = drive - Math.signum(velocity) * coulomb;
    double next = velocity + net / inertia * h;
    if (Math.signum(next) != Math.signum(velocity) && Math.abs(drive) <= coulomb) {
      return 0.0; // friction stopped it inside this step
    }
    return next;
  }
}
