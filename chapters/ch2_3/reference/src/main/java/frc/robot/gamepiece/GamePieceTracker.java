package frc.robot.gamepiece;

import edu.wpi.first.math.filter.Debouncer;
import edu.wpi.first.math.filter.Debouncer.DebounceType;
import edu.wpi.first.wpilibj.Timer;
import java.util.function.BooleanSupplier;
import org.littletonrobotics.junction.Logger;

/**
 * Where the ball is: a state machine driven by the indexer's sensor, with a timeout on every state
 * that should end by itself. Commands ask it before they act, and tell it when they start intaking
 * or feeding. Logged as {@code GamePiece/State} every loop.
 *
 * <pre>
 * NONE ──intakeStarted()──▶ INTAKING ──sensor sees a ball──▶ HELD ──feedStarted()──▶ FEEDING
 *   ▲                          │ timeout                      │ sensor clear (dropped)  │ sensor clear (shot)
 *   └──────────────────────────┴──────────────────────────────┴─────────────────────────┘
 * FEEDING ──timeout (jammed)──▶ HELD          NONE ──sensor sees a ball (loaded by hand)──▶ HELD
 * </pre>
 */
public class GamePieceTracker {
  /** The sensor must agree with itself this long before a change counts (seconds). */
  public static final double SENSOR_DEBOUNCE_S = 0.1;

  private final BooleanSupplier sensorSeesBall;
  private final Debouncer debouncer = new Debouncer(SENSOR_DEBOUNCE_S, DebounceType.kBoth);
  private GamePiece state = GamePiece.NONE;
  private double enteredS = Timer.getFPGATimestamp();

  /**
   * @param sensorSeesBall the raw ball sensor; the tracker debounces it itself
   */
  public GamePieceTracker(BooleanSupplier sensorSeesBall) {
    this.sensorSeesBall = sensorSeesBall;
  }

  /** Where the ball is now. */
  public GamePiece state() {
    return state;
  }

  /** True when there's a ball inside the robot (held or being fed). */
  public boolean hasBall() {
    return state.inRobot();
  }

  /** The intake started: a ball should arrive soon. Ignored if there already is one. */
  public void intakeStarted() {
    if (state == GamePiece.NONE) {
      enter(GamePiece.INTAKING);
    }
  }

  /** The indexer started pushing the ball into the shooter. Ignored without a ball. */
  public void feedStarted() {
    if (state == GamePiece.HELD) {
      enter(GamePiece.FEEDING);
    }
  }

  /** Read the sensor, move to the next state if something happened, and log. Once per loop. */
  public void update() {
    boolean seesBall = debouncer.calculate(sensorSeesBall.getAsBoolean());
    boolean timedOut = Timer.getFPGATimestamp() - enteredS > state.timeoutS();
    switch (state) {
      case NONE -> {
        if (seesBall) enter(GamePiece.HELD); // loaded by hand
      }
      case INTAKING -> {
        if (seesBall) enter(GamePiece.HELD);
        else if (timedOut) enter(GamePiece.NONE); // nothing came
      }
      case HELD -> {
        if (!seesBall) enter(GamePiece.NONE); // dropped
      }
      case FEEDING -> {
        if (!seesBall) enter(GamePiece.NONE); // shot
        else if (timedOut) enter(GamePiece.HELD); // jammed: it's still here
      }
    }
    Logger.recordOutput("GamePiece/State", state);
  }

  private void enter(GamePiece next) {
    state = next;
    enteredS = Timer.getFPGATimestamp();
  }
}
