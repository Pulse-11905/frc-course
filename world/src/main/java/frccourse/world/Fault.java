package frccourse.world;

/**
 * Faults a scenario injects into the world ({@link World#apply(Fault)}, {@link World#clear(Fault)}).
 * Each is something a real robot does. Use only the faults a chapter has taught (plan 07).
 */
public sealed interface Fault {
  /** Something blocks the arm at {@code atDeg} (a ball stuck under it, a cable): it stalls there. */
  record ArmJam(double atDeg) implements Fault {}

  /**
   * A motor controller drops off the bus (chapter 1.6): no power, the world stops writing its
   * rotor. Phoenix's simulator keeps its status OK; robot code sees it through the given {@code
   * CanBus.status}, which asks {@link World#motorDisconnected(int)} (world/README.md "Faults").
   */
  record MotorDisconnect(int canId) implements Fault {}

  /** A sensor stops measuring (CANcoder frozen, CANrange reads nothing). */
  record SensorDead(int canId) implements Fault {}

  /** The CANrange reads with gaussian noise (m) and false "nothing there" flickers. */
  record RangeNoise(double stdM, double flickerProbability) implements Fault {}

  /** The ball falls out of the robot. */
  record PieceDrop() implements Fault {}

  /** The ball wedges in the indexer. */
  record PieceJam() implements Fault {}

  /** An external push on the arm (N·m) for {@code seconds}. */
  record ArmDisturbance(double torqueNm, double seconds) implements Fault {}

  /** The indexer's roller is blocked (no ball needed). */
  record IndexerJam() implements Fault {}

  // ---------------------------------------------------------------- drive (v3) and vision (v4)

  /**
   * A one-off shove on the chassis (another robot): {@code speedMps} toward field direction {@code
   * directionDeg}, plus a spin. The wheels don't see it. Clearing it does nothing.
   */
  record Bump(double speedMps, double directionDeg, double spinDegPerSec) implements Fault {}

  /** The bad frames chapter 4.2 teaches the robot to reject. */
  enum BadFrame {
    /** Only one far tag is seen, and its pose is off (a 4.2 "flickering far tag"). */
    FAR_SINGLE_TAG,
    /** The frame's pose estimate is outside the field (and in the air). */
    OFF_FIELD,
    /** A single tag with its two pose solutions swapped: ambiguity high, pose flipped. */
    AMBIGUOUS,
    /** The frame is real but its capture timestamp is 0.6 s old. */
    STALE
  }

  /**
   * While applied, {@code fraction} (0–1) of {@code camera}'s frames ({@code null} = every
   * camera) are replaced by a bad frame of this kind. Each one is recorded in the vision truth.
   */
  record VisionBadFrames(BadFrame kind, String camera, double fraction) implements Fault {}

  /** A camera stops sending frames (unplugged, coprocessor crashed). */
  record CameraDead(String camera) implements Fault {}
}
