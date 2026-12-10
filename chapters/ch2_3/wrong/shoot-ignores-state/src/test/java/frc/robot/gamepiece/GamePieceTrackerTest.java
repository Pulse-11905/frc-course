package frc.robot.gamepiece;

import static org.junit.jupiter.api.Assertions.assertEquals;

import frc.robot.SimTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The game-piece state machine on simulated time: a fake sensor we set by hand, and robot loops we
 * run one by one. Each test is one story the robot lives through.
 */
class GamePieceTrackerTest {
  private boolean sensor;
  private GamePieceTracker tracker;

  @BeforeEach
  void setUp() {
    SimTime.start();
    sensor = false;
    tracker = new GamePieceTracker(() -> sensor);
  }

  @AfterEach
  void tearDown() {
    SimTime.stop();
  }

  private void loops(double seconds) {
    SimTime.run(seconds, tracker::update);
  }

  @Test
  void normalCycle() {
    tracker.intakeStarted();
    loops(0.5);
    assertEquals(GamePiece.INTAKING, tracker.state());
    sensor = true; // the ball reaches the indexer
    loops(0.3);
    assertEquals(GamePiece.HELD, tracker.state());
    tracker.feedStarted();
    loops(0.06);
    assertEquals(GamePiece.FEEDING, tracker.state());
    sensor = false; // it left through the shooter
    loops(0.3);
    assertEquals(GamePiece.NONE, tracker.state());
  }

  @Test
  void dropWhileHeld() {
    sensor = true;
    loops(0.3);
    assertEquals(GamePiece.HELD, tracker.state());
    sensor = false; // it fell out, nobody fed it
    loops(0.3);
    assertEquals(GamePiece.NONE, tracker.state());
  }

  @Test
  void intakeGivesUp() {
    tracker.intakeStarted();
    loops(GamePiece.INTAKING.timeoutS() - 0.5);
    assertEquals(GamePiece.INTAKING, tracker.state());
    loops(1.0); // no ball ever came
    assertEquals(GamePiece.NONE, tracker.state());
  }

  @Test
  void jammedFeedGoesBackToHeld() {
    sensor = true;
    loops(0.3);
    tracker.feedStarted();
    loops(GamePiece.FEEDING.timeoutS() + 0.2); // the sensor still sees it: it never left
    assertEquals(GamePiece.HELD, tracker.state());
  }

  @Test
  void flickeringSensorKeepsTheBall() {
    sensor = true;
    loops(0.3);
    for (int i = 0; i < 10; i++) {
      sensor = false; // one bad reading
      loops(0.02);
      sensor = true;
      loops(0.2);
      assertEquals(GamePiece.HELD, tracker.state());
    }
  }
}
