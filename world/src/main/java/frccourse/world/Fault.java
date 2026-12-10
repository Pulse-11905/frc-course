package frccourse.world;

/**
 * Faults a scenario injects into the world ({@link World#apply(Fault)}, {@link World#clear(Fault)}).
 * Each is something a real robot does. Use only the faults a chapter has taught (plan 07).
 */
public sealed interface Fault {
  /** Something blocks the arm at {@code atDeg} (a ball stuck under it, a cable): it stalls there. */
  record ArmJam(double atDeg) implements Fault {}

  /** A motor controller drops off the bus: no torque, its readings freeze. */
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
}
