package frccourse.world.pieces;

import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Pose3d;
import edu.wpi.first.math.geometry.Translation2d;
import frccourse.world.RobotPoseProvider;
import frccourse.world.RobotSpec;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import frccourse.world.WorldEvent;
import frccourse.world.io.SensorPorts;
import frccourse.world.mech.ArmMechanism;
import frccourse.world.mech.ElevatorMechanism;
import frccourse.world.mech.WheelMechanism;
import java.util.Random;
import java.util.function.LongSupplier;

/**
 * World v2: game pieces as <b>rules, not physics</b> (plan 03). One ball, held one at a time.
 *
 * <pre>
 * NONE ──(roller intaking, arm deployed, robot in the pickup zone, a ball available)──▶ INTAKING
 * INTAKING ──(roller turned {@value #INTAKE_ROT} more wheel rotations)──▶ HELD   (CANrange sees it)
 * HELD ──(indexer fed {@value #FEED_ROT} wheel rotations forward)──▶ shot ──▶ NONE
 * HELD ──(indexer ran {@value #EJECT_ROT} rotations backward)──▶ ejected ──▶ NONE
 * drop() fault: INTAKING/HELD ──▶ NONE        jam() fault: the indexer is blocked while HELD
 * </pre>
 *
 * Shots: {@link ShotModel} with the flywheel speed at feed, the elevator height and the distance
 * from the robot pose to the goal, plus seeded noise; each shot costs the flywheel {@code
 * shotEnergyLossFraction} of its energy (the RPM dip). Events: {@code pickup}, {@code held},
 * {@code shot} (value 1 = scored), {@code drop}, {@code eject}, {@code jam}.
 */
public final class GamePieces {
  public enum State {
    NONE,
    INTAKING,
    HELD
  }

  public static final double INTAKE_ROT = 1.0;
  public static final double FEED_ROT = 0.5;
  public static final double EJECT_ROT = 1.0;
  /** Roller wheel speed (rot/s, positive = intaking) needed to pull a ball in. */
  public static final double INTAKE_MIN_RPS = 3.0;
  public static final double HELD_DISTANCE_M = 0.03;
  public static final double EMPTY_DISTANCE_M = 0.45;

  private final RobotSpec spec;
  private final ArmMechanism arm;
  private final WheelMechanism roller;
  private final WheelMechanism indexer;
  private final WheelMechanism shooter;
  private final ElevatorMechanism elevator;
  private final SensorPorts.Range sensor;
  private final TruthLog truth;
  private final LongSupplier clockUs;
  private final Random random;
  private final ShotModel shots;
  private final double lossFraction;
  private volatile RobotPoseProvider pose;
  private volatile Boolean inZoneOverride;
  private volatile int available;
  private volatile double noiseStdM;
  private volatile double flickerProb;
  private volatile double shotNoise = 0.01;

  private volatile State state = State.NONE;
  private double progressStart;
  private boolean jammed;
  private int shotsTaken;
  private int scored;
  private int cState, cDist, cShots, cScored;

  public GamePieces(
      RobotSpec spec, ArmMechanism arm, WheelMechanism roller, WheelMechanism indexer,
      WheelMechanism shooter, ElevatorMechanism elevator, SensorPorts.Range sensor, TruthLog truth,
      LongSupplier clockUs, Random random, RobotPoseProvider pose, int available) {
    this.spec = spec;
    this.arm = arm;
    this.roller = roller;
    this.indexer = indexer;
    this.shooter = shooter;
    this.elevator = elevator;
    this.sensor = sensor;
    this.truth = truth;
    this.clockUs = clockUs;
    this.random = random;
    this.pose = pose;
    this.available = available;
    this.lossFraction = spec.shooter().shotEnergyLossFraction();
    this.shots =
        new ShotModel(
            spec.shooter().exitAngleDeg(), spec.shooter().wheelRadiusM(),
            spec.num("field.goal.lowHeightM"), spec.num("field.goal.highHeightM"));
    cState = truth.channel("GamePiece/State");
    cDist = truth.channel("Indexer/SensorDistanceM");
    cShots = truth.channel("GamePiece/Shots");
    cScored = truth.channel("GamePiece/Scored");
  }

  // ---------------------------------------------------------------- settings / faults (any thread)

  public void setPose(RobotPoseProvider p) {
    pose = p;
  }

  /** Force "in the pickup zone" on or off (null = use the pose). */
  public void setInZoneOverride(Boolean inZone) {
    inZoneOverride = inZone;
  }

  public void setAvailable(int n) {
    available = n;
  }

  /** Noisy CANrange: gaussian noise (m) and a chance per read of a false "far" reading. */
  public void setSensorNoise(double stdM, double flickerProbability) {
    noiseStdM = stdM;
    flickerProb = flickerProbability;
  }

  public void setShotNoise(double relStd) {
    shotNoise = relStd;
  }

  /** Put a ball straight in the indexer (scenario setup). */
  public void preload() {
    state = State.HELD;
    progressStart = indexer.rotations();
  }

  /** Fault: the ball falls out. */
  public void drop() {
    if (state != State.NONE) {
      state = State.NONE;
      event("drop", "ball dropped", Double.NaN);
    }
  }

  /** Fault: the ball wedges in the indexer (blocked until the indexer reverses). */
  public void jam() {
    if (state == State.HELD) {
      jammed = true;
      indexer.physics().setJammed(true);
      event("jam", "ball jammed in the indexer", Double.NaN);
    }
  }

  // ---------------------------------------------------------------- world thread

  public void tick() {
    switch (state) {
      case NONE -> {
        if (available > 0 && armDeployed() && inZone() && roller.velocityRps() > INTAKE_MIN_RPS) {
          available--;
          state = State.INTAKING;
          progressStart = roller.rotations();
          event("pickup", "ball picked up", Double.NaN);
        }
      }
      case INTAKING -> {
        if (roller.rotations() - progressStart >= INTAKE_ROT) {
          state = State.HELD;
          progressStart = indexer.rotations();
          event("held", "ball reached the indexer", Double.NaN);
        }
      }
      case HELD -> {
        if (jammed) {
          if (indexer.motorVoltsSign() < 0) { // reversing clears a jam
            jammed = false;
            indexer.physics().setJammed(false);
            progressStart = indexer.rotations();
          }
          break;
        }
        double moved = indexer.rotations() - progressStart;
        if (moved >= FEED_ROT) {
          fire();
        } else if (moved <= -EJECT_ROT) {
          state = State.NONE;
          event("eject", "ball pushed back out", Double.NaN);
        }
      }
    }
    double d = state == State.HELD ? HELD_DISTANCE_M : EMPTY_DISTANCE_M;
    if (noiseStdM > 0) d += random.nextGaussian() * noiseStdM;
    if (flickerProb > 0 && random.nextDouble() < flickerProb) d = EMPTY_DISTANCE_M;
    sensor.write(Math.max(0, d));
    lastDistance = d;
  }

  private double lastDistance = EMPTY_DISTANCE_M;

  private void fire() {
    Pose2d p = pose.pose();
    Translation2d goal = new Translation2d(spec.num("field.goal.xM"), spec.num("field.goal.yM"));
    double dist = p.getTranslation().getDistance(goal);
    double rps = shooter.velocityRps(); // as the ball leaves, before the shot slows the flywheel
    ShotModel.Shot s = shots.shoot(rps, elevator.heightM(), dist, random.nextGaussian() * shotNoise);
    shooter.physics().loseEnergy(lossFraction);
    state = State.NONE;
    shotsTaken++;
    if (s.scored()) scored++;
    event(
        "shot",
        String.format(
            "%s: %.0f rpm, elevator %.2f m, %.2f m from the goal, height at goal %.2f m",
            s.result().name().toLowerCase(), rps * 60, elevator.heightM(), dist,
            s.heightAtGoalM()),
        s.scored() ? 1 : 0);
  }

  private void event(String type, String detail, double v) {
    truth.event(new WorldEvent(clockUs.getAsLong(), type, detail, v));
  }

  private boolean armDeployed() {
    return arm.angleDeg() < spec.superstructure().armDeployedBelowDeg();
  }

  private boolean inZone() {
    Boolean o = inZoneOverride;
    if (o != null) return o;
    Pose2d p = pose.pose();
    double x = spec.num("field.pickupZone.xM"), y = spec.num("field.pickupZone.yM");
    double w = spec.num("field.pickupZone.widthM"), h = spec.num("field.pickupZone.heightM");
    return p.getX() >= x && p.getX() <= x + w && p.getY() >= y && p.getY() <= y + h;
  }

  public void record(TruthLog t) {
    t.set(cState, state.ordinal());
    t.set(cDist, lastDistance);
    t.set(cShots, shotsTaken);
    t.set(cScored, scored);
  }

  public void publish(TruthSink s, Pose2d robot) {
    s.put("World/GamePiece/State", state.ordinal());
    if (state == State.NONE) {
      s.put("World/GamePiecePoses");
    } else {
      // held: inside the robot above the indexer
      s.put("World/GamePiecePoses", new Pose3d(robot).plus(new edu.wpi.first.math.geometry.Transform3d(
          state == State.HELD ? -0.05 : 0.30, 0, 0.30, new edu.wpi.first.math.geometry.Rotation3d())));
    }
  }

  public State state() {
    return state;
  }

  public int shots() {
    return shotsTaken;
  }

  public int scored() {
    return scored;
  }
}
