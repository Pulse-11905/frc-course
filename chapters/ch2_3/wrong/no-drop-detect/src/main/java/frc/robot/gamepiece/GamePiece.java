package frc.robot.gamepiece;

/**
 * Where the ball is, as far as the robot can tell. Each state carries what the rest of the code
 * needs to know about it: whether the ball is inside the robot, and how long the state may last
 * before something is wrong.
 */
public enum GamePiece {
  /** No ball. */
  NONE(false, Double.POSITIVE_INFINITY),
  /** The intake is running and a ball should arrive: give up after 3 s. */
  INTAKING(false, 3.0),
  /** A ball sits in the indexer. */
  HELD(true, Double.POSITIVE_INFINITY),
  /** The indexer is pushing the ball into the shooter: a ball takes ~0.1 s, so 0.5 s is a jam. */
  FEEDING(true, 0.5);

  private final boolean inRobot;
  private final double timeoutS;

  GamePiece(boolean inRobot, double timeoutS) {
    this.inRobot = inRobot;
    this.timeoutS = timeoutS;
  }

  /** True when the ball is inside the robot. */
  public boolean inRobot() {
    return inRobot;
  }

  /** How long this state may last (seconds) before the tracker decides it went wrong. */
  public double timeoutS() {
    return timeoutS;
  }
}
