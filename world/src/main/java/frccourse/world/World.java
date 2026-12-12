package frccourse.world;

import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Pose3d;
import org.wpilib.math.geometry.Rotation2d;
import org.wpilib.driverstation.MatchState;
import org.wpilib.driverstation.RobotState;
import org.wpilib.driverstation.Alliance;
import org.wpilib.driverstation.MatchType;
import org.wpilib.driverstation.DriverStationErrors;
import org.wpilib.driverstation.DriverStation;
import org.wpilib.system.RobotController;
import frccourse.world.drive.DriveWorld;
import frccourse.world.drive.MapleSimDrive;
import frccourse.world.drive.SimpleSwerveDrive;
import frccourse.world.io.MotorPort;
import frccourse.world.io.Ports;
import frccourse.world.io.SensorPorts;
import frccourse.world.io.SteppedDevices;
import frccourse.world.mech.ArmMechanism;
import frccourse.world.mech.ElevatorMechanism;
import frccourse.world.mech.Leds;
import frccourse.world.mech.WheelMechanism;
import frccourse.world.pieces.GamePieces;
import frccourse.world.pieces.ShotModel;
import frccourse.world.vision.VisionWorld;
import frccourse.world.vision.VisionWorlds;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The course world: every mechanism of the course robot (robot-spec.yml), driven by the robot's
 * own motor controllers, plus game-piece rules and the drive. Build one with {@link #builder()}:
 *
 * <pre>{@code
 * World w = World.builder()
 *     .mode(World.Mode.REALTIME)   // or STEPPED
 *     .seed(1001)
 *     .randomBoot(true)            // 1.4 onwards
 *     .collisions(true)            // 2.4 onwards
 *     .build();
 * w.start();                       // real time: own 1 ms thread
 * // stepped: w.step(0.02) between robot loops
 * }</pre>
 *
 * <b>Real time</b>: the world opens its own handles to the Phoenix 6 sim devices and runs the
 * physics on its own 1 ms thread, independent of the robot loop (so a stalled robot loop doesn't
 * freeze the mechanism, and the Talon's onboard control keeps working). <b>Stepped</b>: no Phoenix;
 * each motor is a deterministic {@link frccourse.world.io.SteppedTalon}; the caller steps the world
 * and the robot alternately, and identical inputs give bit-identical results.
 *
 * <p>Truth: every tick goes into {@link #truth()} (channels like {@code Arm/AngleDegrees}) and
 * discrete {@link WorldEvent}s. Graders measure against this, never against the robot's own log.
 */
public final class World implements AutoCloseable {
  public enum Mode {
    REALTIME,
    STEPPED
  }

  public static final double TICK_S = 0.001;
  /** A real-time tick this late (ms since the one before) is kept in {@link #tickGaps()}. */
  public static final double TICK_GAP_RECORD_MS = 20;
  private static volatile World current;

  private final Builder cfg;
  private final RobotSpec spec;
  private final Mode mode;
  private final Random random;
  private final Ports ports;
  private final SteppedDevices stepped;
  private final TruthLog truth = new TruthLog();
  private final ArmMechanism arm;
  private final WheelMechanism intakeRoller;
  private final ElevatorMechanism elevator;
  private final WheelMechanism indexer;
  private final WheelMechanism shooter;
  private final SensorPorts.Range pieceSensor;
  private final Leds leds = new Leds();
  private final GamePieces pieces;
  private final DriveWorld drive;
  private final Pose2d nominalStartPose;
  private final VisionWorld vision;
  private final LongSupplier clock;
  private final BooleanSupplier enabled;
  private final List<String> bootNotes = new ArrayList<>();
  private final Map<Integer, MotorPort> motorsById = new TreeMap<>();

  private volatile boolean pinned;
  private volatile long disturbanceEndUs;
  private volatile boolean colliding;
  private int cCollision;
  private long steppedTimeUs;

  private Thread physicsThread;
  private Thread slowThread;
  private Thread visionThread;
  private volatile boolean running;
  private long ticks;
  private long sumDtNanos;
  private long maxDtNanos;
  /** The physics thread's late ticks (host stalls), real time only. */
  private final TickGaps tickGaps = new TickGaps(TICK_GAP_RECORD_MS, 500);

  private World(Builder b) {
    this.cfg = b;
    this.spec = b.spec;
    this.mode = b.mode;
    this.random = new Random(b.seed);
    this.enabled = b.enabled != null ? b.enabled : RobotState::isEnabled;
    if (mode == Mode.STEPPED) {
      stepped = new SteppedDevices(enabled);
      steppedTimeUs = b.startUs;
      clock = () -> steppedTimeUs;
      ports = remapped(stepped, b.canIdRemap);
    } else {
      stepped = null;
      clock = b.clock != null ? b.clock : () -> RobotController.getMonotonicTime() / 1000; // µs (2027 clocks are ns)
      ports = remapped(Ports.phoenix(enabled), b.canIdRemap);
    }
    int delayTicks = (int) Math.round(b.measurementDelayMs / (TICK_S * 1000));
    var a = spec.arm();
    var e = spec.elevator();
    double armBoot = Double.isNaN(b.armBootDeg) ? a.hardStopMaxDeg() : b.armBootDeg;
    double elevBoot = Double.isNaN(b.elevatorBootM) ? e.hardStopMinM() : b.elevatorBootM;
    if (b.randomBoot) {
      // its own stream, from a mixed seed: java.util.Random's first draws barely differ between
      // nearby seeds (1001, 1002, ...), which made every hidden run boot in the same place
      Random boot = new Random(b.seed * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L);
      armBoot = a.hardStopMinDeg() + boot.nextDouble() * (a.hardStopMaxDeg() - a.hardStopMinDeg());
      elevBoot = e.hardStopMinM() + boot.nextDouble() * (e.softLimitMaxM() - e.hardStopMinM());
      pinned = true;
      bootNotes.add(String.format("arm booted at %.0f°", armBoot));
      bootNotes.add(String.format("elevator booted at %.2f m", elevBoot));
    }
    var ss = spec.superstructure();
    if (b.collisions && armBoot >= ss.armDeployedBelowDeg()) {
      elevBoot = Math.max(elevBoot, ss.elevatorMinHeightWithArmStowedM());
    }
    ArmTruth armTruth = b.armTruth != null ? b.armTruth : ArmTruth.nominal(spec);
    arm = new ArmMechanism(spec, armTruth, ports, armBoot, delayTicks, b.busVolts);
    arm.registerChannels(truth);
    intakeRoller =
        new WheelMechanism(
            "Intake", ports, new int[] {a.rollerMotorId()}, new boolean[] {false}, a.rollerGearRatio(),
            0.0010, 0.03, 0.0005, b.busVolts);
    intakeRoller.registerChannels(truth);
    elevator = new ElevatorMechanism(spec, ports, elevBoot, delayTicks, b.busVolts);
    elevator.registerChannels(truth);
    var ix = spec.indexer();
    indexer =
        new WheelMechanism(
            "Indexer", ports, new int[] {ix.motorId()}, new boolean[] {false}, ix.gearRatio(), 0.0015, 0.3,
            0.002, b.busVolts); // belts and a squeezed ball: it stops within ~0.5 s in coast
    indexer.registerChannels(truth);
    var sh = spec.shooter();
    shooter =
        new WheelMechanism(
            "Shooter", ports, new int[] {sh.leaderId(), sh.followerId()}, new boolean[] {false, true},
            sh.gearRatio(), sh.flywheelMoiKgM2(), sh.frictionNm(), 0.00005, b.busVolts);
    shooter.registerChannels(truth);
    pieceSensor = ports.range(ix.sensorId());
    nominalStartPose = b.startPose;
    Pose2d start = b.startPose;
    if (b.startNoiseXyM > 0 || b.startNoiseDeg > 0) {
      // 4.4+: the robot is never placed exactly where the auto assumes
      double dx = random.nextGaussian() * b.startNoiseXyM;
      double dy = random.nextGaussian() * b.startNoiseXyM;
      double dh = random.nextGaussian() * b.startNoiseDeg;
      start = new Pose2d(start.getX() + dx, start.getY() + dy, start.getRotation().plus(Rotation2d.fromDegrees(dh)));
      bootNotes.add(String.format("robot placed %.2f m, %.1f° off its start pose", Math.hypot(dx, dy), dh));
    }
    if (b.drive == MAPLE_SIM) {
      drive = new MapleSimDrive(spec, ports, start, b.driveOptions.seeded(b.seed, clock));
    } else {
      drive = b.drive != null ? b.drive.create(spec, ports, start) : DriveWorld.none(start);
    }
    drive.registerChannels(truth);
    if (b.vision) {
      vision = VisionWorlds.photon(spec, b.seed);
      vision.attach(drive);
      vision.registerChannels(truth);
    } else {
      vision = null;
    }
    pieces =
        new GamePieces(
            spec, arm, intakeRoller, indexer, shooter, elevator, pieceSensor, truth, clock, random,
            drive, b.piecesAvailable);
    pieces.setInZoneOverride(b.inPickupZone);
    pieces.setShotNoise(b.shotNoise);
    if (b.rangeNoiseStdM > 0 || b.rangeFlicker > 0) {
      pieces.setSensorNoise(b.rangeNoiseStdM, b.rangeFlicker);
    }
    cCollision = truth.channel("Superstructure/Colliding");
    truth.allocate(b.recordSeconds, b.decimate);
    if (b.preloadPiece) pieces.preload();
    // 5.3: a sensor that dies at power-on. The mechanisms above already wrote its first reading
    // (the boot position), so it keeps reporting that, never the moving shaft. No truth event:
    // only the robot's own log shows it
    for (int id : b.sensorDeadAtBoot) sensorDead(id, true);
  }

  private Ports remapped(Ports inner, Map<Integer, Integer> remap) {
    World self = this;
    return new Ports() {
      private int id(int i) {
        return remap.getOrDefault(i, i);
      }

      @Override
      public MotorPort motor(int canId, boolean cw) {
        MotorPort p = inner.motor(id(canId), cw);
        self.motorsById.put(id(canId), p);
        return p;
      }

      @Override
      public SensorPorts.Cancoder cancoder(int canId, double off) {
        return inner.cancoder(id(canId), off);
      }

      @Override
      public SensorPorts.Range range(int canId) {
        return inner.range(id(canId));
      }

      @Override
      public SensorPorts.Gyro gyro(int canId) {
        return inner.gyro(id(canId));
      }

      @Override
      public void pollSlow() {
        inner.pollSlow();
      }

      @Override
      public void requestConfigRefresh() {
        inner.requestConfigRefresh();
      }

      @Override
      public boolean ready() {
        return inner.ready();
      }
    };
  }

  public static Builder builder() {
    return new Builder(RobotSpec.course());
  }

  public static Builder builder(RobotSpec spec) {
    return new Builder(spec);
  }

  // ---------------------------------------------------------------- the tick

  /** Advance every mechanism by {@code dt} seconds (world thread only). */
  void tick(double dt) {
    long now = clock.getAsLong();
    if (pinned && enabled.getAsBoolean()) {
      pinned = false;
    }
    arm.physics().setPinned(pinned);
    elevator.physics().setPinned(pinned);
    if (disturbanceEndUs != 0 && now >= disturbanceEndUs) {
      arm.physics().setDisturbanceNm(0);
      disturbanceEndUs = 0;
    }
    if (cfg.collisions) contacts();
    drive.tick(dt);
    arm.tick(dt);
    intakeRoller.tick(dt);
    elevator.tick(dt);
    indexer.tick(dt);
    shooter.tick(dt);
    if (cfg.collisions) collisionRules(now);
    if (cfg.gamePieces) pieces.tick();
    else pieceSensor.write(GamePieces.EMPTY_DISTANCE_M);
    arm.record(truth);
    intakeRoller.record(truth);
    elevator.record(truth);
    indexer.record(truth);
    shooter.record(truth);
    pieces.record(truth);
    drive.record(truth);
    if (vision != null) vision.record(truth);
    truth.set(cCollision, colliding ? 1 : 0);
    truth.commit(now);
  }

  /** Before the physics step: the stowed arm blocks the carriage, a low carriage blocks the arm. */
  private void contacts() {
    var ss = spec.superstructure();
    boolean armUp = arm.angleDeg() >= ss.armDeployedBelowDeg();
    double minH = ss.elevatorMinHeightWithArmStowedM();
    elevator.physics().setContactMinM(armUp ? minH : Double.NaN);
    boolean elevLow = elevator.heightM() < minH - 1e-3;
    if (!arm.jammed()) {
      arm.physics().setObstacleRad(elevLow ? Math.toRadians(ss.armDeployedBelowDeg()) : Double.NaN);
    }
  }

  /** After the physics step: log a collision when the two touch (edge-triggered). */
  private void collisionRules(long now) {
    var ss = spec.superstructure();
    boolean armUp = arm.angleDeg() >= ss.armDeployedBelowDeg() - 1e-6;
    boolean elevLow = elevator.heightM() < ss.elevatorMinHeightWithArmStowedM() - 1e-3;
    boolean hit = elevator.physics().onContact() || (elevLow && armUp);
    if (hit && !colliding) {
      truth.event(
          new WorldEvent(
              now,
              "collision",
              String.format("arm at %.0f°, elevator at %.2f m", arm.angleDeg(), elevator.heightM()),
              Double.NaN));
    }
    colliding = hit;
  }

  // ---------------------------------------------------------------- real time

  /** Start the physics on its own thread (real-time mode), period 1 ms. */
  public synchronized void start() {
    if (mode != Mode.REALTIME) throw new IllegalStateException("start() is for real-time worlds; use step()");
    if (running) return;
    running = true;
    long periodNanos = (long) (TICK_S * 1e9);
    physicsThread =
        new Thread(
            () -> {
              long last = System.nanoTime();
              long next = last + periodNanos;
              while (running) {
                long now;
                while ((now = System.nanoTime()) < next) {
                  long wait = next - now;
                  if (wait > 200_000) LockSupport.parkNanos(wait - 100_000);
                  else Thread.onSpinWait();
                }
                next += periodNanos;
                if (next < now) next = now + periodNanos; // fell behind: don't burst
                long dt = now - last;
                last = now;
                tick(Math.min(dt, TickGaps.MAX_STEP_NANOS) / 1e9);
                ticks++;
                sumDtNanos += dt;
                maxDtNanos = Math.max(maxDtNanos, dt);
                tickGaps.tick(clock.getAsLong(), dt);
              }
            },
            "course-world-physics");
    physicsThread.setDaemon(true);
    physicsThread.setPriority(Thread.MAX_PRIORITY);
    physicsThread.start();
    slowThread =
        new Thread(
            () -> {
              while (running) {
                try {
                  ports.pollSlow();
                } catch (RuntimeException e) {
                  // a device not created by the robot yet; try again next time
                }
                LockSupport.parkNanos(50_000_000L);
              }
            },
            "course-world-poll");
    slowThread.setDaemon(true);
    slowThread.start();
    if (vision != null) {
      // the coprocessor: its own thread, so a stalled robot loop doesn't stall the cameras
      visionThread =
          new Thread(
              () -> {
                while (running) {
                  try {
                    vision.periodic();
                  } catch (RuntimeException e) {
                    e.printStackTrace();
                  }
                  LockSupport.parkNanos(5_000_000L);
                }
              },
              "course-world-vision");
      visionThread.setDaemon(true);
      visionThread.start();
    }
  }

  /**
   * Real time: wait until the world has read every motor controller's configuration it needs
   * (neutral mode), so brake/coast is right from the first enable. Returns false on timeout.
   */
  public boolean awaitDevices(double timeoutS) throws InterruptedException {
    long end = System.nanoTime() + (long) (timeoutS * 1e9);
    while (!ports.ready()) {
      if (System.nanoTime() > end) return false;
      Thread.sleep(10);
    }
    return true;
  }

  /**
   * Real time: read every motor controller's configuration again and wait until it's known (call it
   * after the robot program has configured its devices, so the world's brake/coast is the robot's).
   * Returns false on timeout.
   */
  public boolean resyncDevices(double timeoutS) throws InterruptedException {
    ports.requestConfigRefresh();
    return awaitDevices(timeoutS);
  }

  public synchronized void stop() {
    running = false;
    for (Thread t : new Thread[] {physicsThread, slowThread, visionThread}) {
      if (t != null) {
        try {
          t.join(1000);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }

  @Override
  public void close() {
    stop();
    if (current == this) current = null;
  }

  // ---------------------------------------------------------------- stepped

  /** Advance a stepped world by {@code dt} seconds (a multiple of 1 ms), on the caller's thread. */
  public void step(double dt) {
    if (mode != Mode.STEPPED) throw new IllegalStateException("step() is for stepped worlds");
    int n = (int) Math.round(dt / TICK_S);
    for (int i = 0; i < n; i++) {
      steppedTimeUs += 1000;
      tick(TICK_S);
    }
    if (vision != null) vision.periodic();
  }

  // ---------------------------------------------------------------- faults

  public void apply(Fault f) {
    long now = clock.getAsLong();
    if (f instanceof Fault.ArmJam j) {
      arm.jamAt(j.atDeg());
    } else if (f instanceof Fault.MotorDisconnect d) {
      motor(d.canId()).setDisconnected(true);
    } else if (f instanceof Fault.SensorDead d) {
      sensorDead(d.canId(), true);
    } else if (f instanceof Fault.RangeNoise n) {
      pieces.setSensorNoise(n.stdM(), n.flickerProbability());
    } else if (f instanceof Fault.PieceDrop) {
      pieces.drop();
    } else if (f instanceof Fault.PieceJam) {
      pieces.jam();
    } else if (f instanceof Fault.IndexerJam) {
      indexer.physics().setJammed(true);
    } else if (f instanceof Fault.ArmDisturbance d) {
      arm.physics().setDisturbanceNm(d.torqueNm());
      disturbanceEndUs = now + (long) (d.seconds() * 1e6);
    } else if (f instanceof Fault.Bump bump) {
      if (!(drive instanceof MapleSimDrive md)) throw new IllegalStateException("Bump needs the maple-sim drive");
      md.bump(bump.speedMps(), bump.directionDeg(), bump.spinDegPerSec());
    } else if (f instanceof Fault.VisionBadFrames || f instanceof Fault.CameraDead) {
      if (vision == null) throw new IllegalStateException(f + " needs vision: World.Builder.vision(true)");
      vision.apply(f);
    }
    truth.event(new WorldEvent(now, "fault", f.toString(), Double.NaN));
  }

  public void clear(Fault f) {
    if (f instanceof Fault.ArmJam) {
      arm.jamAt(Double.NaN);
    } else if (f instanceof Fault.MotorDisconnect d) {
      motor(d.canId()).setDisconnected(false);
    } else if (f instanceof Fault.SensorDead d) {
      sensorDead(d.canId(), false);
    } else if (f instanceof Fault.RangeNoise) {
      pieces.setSensorNoise(cfg.rangeNoiseStdM, cfg.rangeFlicker);
    } else if (f instanceof Fault.IndexerJam) {
      indexer.physics().setJammed(false);
    } else if (f instanceof Fault.ArmDisturbance) {
      arm.physics().setDisturbanceNm(0);
    } else if (vision != null && (f instanceof Fault.VisionBadFrames || f instanceof Fault.CameraDead)) {
      vision.clear(f);
    }
    truth.event(new WorldEvent(clock.getAsLong(), "fault-cleared", f.toString(), Double.NaN));
  }

  /**
   * Chapter 1.6: is the motor controller with this CAN ID unplugged ({@link Fault.MotorDisconnect})?
   * On a real robot a refresh of its status signals would fail; Phoenix's simulator can't show
   * that, so the given {@code CanBus} helper asks here. False for an ID the world doesn't have.
   */
  public boolean motorDisconnected(int canId) {
    MotorPort p = motorsById.get(canId);
    return p != null && p.disconnected();
  }

  /** The CAN IDs of every motor the world has a port for. */
  public java.util.Set<Integer> motorIds() {
    return java.util.Set.copyOf(motorsById.keySet());
  }

  /** Real time: the world's own Phoenix port for a motor's CAN ID (null: none, or stepped). */
  public frccourse.world.io.PhoenixTalonPort phoenixTalon(int canId) {
    return motorsById.get(canId) instanceof frccourse.world.io.PhoenixTalonPort p ? p : null;
  }

  private MotorPort motor(int canId) {
    MotorPort p = motorsById.get(canId);
    if (p == null) throw new IllegalArgumentException("no motor with CAN ID " + canId + " in the world");
    return p;
  }

  private void sensorDead(int canId, boolean dead) {
    if (canId == spec.arm().cancoderId()) arm.cancoder().setDead(dead);
    else if (canId == spec.indexer().sensorId()) pieceSensor.setDead(dead);
    else throw new IllegalArgumentException("no sensor with CAN ID " + canId);
  }

  // ---------------------------------------------------------------- publishing

  private final Object publishLock = new Object();
  private int publishCount = 0;

  public int publishCount() {
    synchronized (publishLock) {
      return publishCount;
    }
  }

  public boolean awaitPublish(int target, long timeoutMs) throws InterruptedException {
    long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
    synchronized (publishLock) {
      while (publishCount < target) {
        long remMs = (deadline - System.nanoTime()) / 1_000_000L;
        if (remMs <= 0) return false;
        publishLock.wait(Math.min(remMs, 50));
      }
      return true;
    }
  }

  /**
   * Write the world's current state into a sink (robot loop thread): the template's CourseHooks
   * logs it under {@code World/...} so AdvantageScope shows truth next to the robot's own data.
   */
  public void publish(TruthSink sink) {
    arm.publish(sink);
    elevator.publish(sink);
    intakeRoller.publish(sink);
    indexer.publish(sink);
    shooter.publish(sink);
    drive.publish(sink);
    if (vision != null) vision.publish(sink);
    Pose2d robot = drive.pose();
    sink.put("World/RobotPose3d", new Pose3d(robot));
    Pose3d elev = elevator.componentPose();
    // AdvantageScope components: 0 = arm, 1 = elevator carriage, 2 = shooter (rides the carriage)
    sink.put("World/ComponentPoses", arm.componentPose(), elev, elev.plus(new org.wpilib.math.geometry.Transform3d(0, 0, 0.35, new org.wpilib.math.geometry.Rotation3d())));
    sink.put("World/Superstructure/Colliding", colliding);
    pieces.publish(sink, robot);
    synchronized (publishLock) {
      publishCount++;
      publishLock.notifyAll();
    }
  }

  // ---------------------------------------------------------------- accessors

  public static World current() {
    return current;
  }

  /** Register as the process's world (CourseHooks publishes {@link #current()}). */
  public World makeCurrent() {
    current = this;
    return this;
  }

  public RobotSpec spec() {
    return spec;
  }

  public Mode mode() {
    return mode;
  }

  public long seed() {
    return cfg.seed;
  }

  /** The world's seeded random source (use it for anything a scenario randomizes). */
  public Random random() {
    return random;
  }

  public TruthLog truth() {
    return truth;
  }

  public ArmMechanism arm() {
    return arm;
  }

  public WheelMechanism intakeRoller() {
    return intakeRoller;
  }

  public ElevatorMechanism elevator() {
    return elevator;
  }

  public WheelMechanism indexer() {
    return indexer;
  }

  public WheelMechanism shooter() {
    return shooter;
  }

  public Leds leds() {
    return leds;
  }

  public GamePieces pieces() {
    return pieces;
  }

  public DriveWorld drive() {
    return drive;
  }

  /** The maple-sim drive (v3), or null when a scenario chose another drive world. */
  public MapleSimDrive mapleDrive() {
    return drive instanceof MapleSimDrive m ? m : null;
  }

  /**
   * Where the scenario meant to place the robot (the builder's {@code startPose}, without {@code
   * startPoseNoise}). The template's Drive starts its odometry here in SIM (CourseHooks).
   */
  public Pose2d nominalStartPose() {
    return nominalStartPose;
  }

  /** The vision world (v4), or null when the scenario didn't turn vision on. */
  public VisionWorld vision() {
    return vision;
  }

  /** Stepped mode only: the fake devices by CAN ID (for the grader's MotorIO bridge). */
  public SteppedDevices steppedDevices() {
    if (stepped == null) throw new IllegalStateException("not a stepped world");
    return stepped;
  }

  /** World time in FPGA microseconds. */
  public long timeUs() {
    return clock.getAsLong();
  }

  /** What the builder randomized, in short English ("arm booted at 37°"), for hidden variations. */
  public List<String> bootNotes() {
    return List.copyOf(bootNotes);
  }

  public long ticks() {
    return ticks;
  }

  public double meanTickMs() {
    return ticks == 0 ? 0 : sumDtNanos / 1e6 / ticks;
  }

  public double maxTickMs() {
    return maxDtNanos / 1e6;
  }

  /** Real time: ticks that came {@value #TICK_GAP_RECORD_MS} ms or more after the one before. */
  public TickGaps tickGaps() {
    return tickGaps;
  }

  // ---------------------------------------------------------------- builder

  /** Makes a drive world for the builder. */
  @FunctionalInterface
  public interface DriveFactory {
    DriveWorld create(RobotSpec spec, Ports ports, Pose2d start);
  }

  /** The default drive world (v3): maple-sim, configured by {@link Builder#driveOptions}. */
  public static final DriveFactory MAPLE_SIM = MapleSimDrive::new;

  /** Feature flags: enable only what the course has taught so far (plan 07). */
  public static final class Builder {
    private final RobotSpec spec;
    private Mode mode = Mode.REALTIME;
    private long seed = 1;
    private boolean randomBoot;
    private double armBootDeg = Double.NaN;
    private double elevatorBootM = Double.NaN;
    private double measurementDelayMs;
    private double rangeNoiseStdM;
    private double rangeFlicker;
    private boolean gamePieces = true;
    private boolean preloadPiece;
    private int piecesAvailable = 100;
    private Boolean inPickupZone = Boolean.TRUE;
    private double shotNoise = 0.01;
    private boolean collisions;
    private Pose2d startPose =
        new Pose2d(ShotModel.NOMINAL_DISTANCE_M, 3.0, Rotation2d.PI); // facing the goal
    private DriveFactory drive = MAPLE_SIM;
    private final MapleSimDrive.Options driveOptions = new MapleSimDrive.Options();
    private double startNoiseXyM;
    private double startNoiseDeg;
    private boolean vision;
    private double recordSeconds = 60;
    private int decimate = 1;
    private BooleanSupplier enabled;
    private LongSupplier clock;
    private long startUs = 1_000_000;
    private double busVolts = 12.0;
    private final Map<Integer, Integer> canIdRemap = new TreeMap<>();
    private final java.util.Set<Integer> sensorDeadAtBoot = new java.util.TreeSet<>();
    private ArmTruth armTruth;

    private Builder(RobotSpec spec) {
      this.spec = spec;
    }

    public Builder mode(Mode m) {
      mode = m;
      return this;
    }

    public Builder seed(long s) {
      seed = s;
      return this;
    }

    /** 1.4+: arm and elevator boot at seeded random positions, held there until first enable. */
    public Builder randomBoot(boolean on) {
      randomBoot = on;
      return this;
    }

    /** Where the arm rests at power-on (default: on the stowed hard stop). */
    public Builder armBootDeg(double deg) {
      armBootDeg = deg;
      return this;
    }

    public Builder elevatorBootM(double m) {
      elevatorBootM = m;
      return this;
    }

    /**
     * 1.5+: the as-built arm (robot-spec {@code arm.asBuilt}: the roller, its motor and the cable
     * chain added after the CAD numbers): heavier and stiffer than the spec says, so only a
     * measurement finds its gains. Default off (the spec's numbers).
     */
    public Builder asBuiltArm(boolean on) {
      armTruth = on ? ArmTruth.asBuilt(spec) : null;
      return this;
    }

    /** The arm's physical truth, explicitly (1.7's stand-in reference robot). Null = the spec's. */
    public Builder armTruth(ArmTruth t) {
      armTruth = t;
      return this;
    }

    /** CAN read latency on arm and elevator rotor feedback (ms, multiple of 1). */
    public Builder measurementDelayMs(double ms) {
      measurementDelayMs = ms;
      return this;
    }

    /** 2.2 task 3+: the game-piece CANrange is noisy. */
    public Builder noisySensor(double stdM, double flickerProbability) {
      rangeNoiseStdM = stdM;
      rangeFlicker = flickerProbability;
      return this;
    }

    public Builder gamePieces(boolean on) {
      gamePieces = on;
      return this;
    }

    public Builder preloadPiece(boolean on) {
      preloadPiece = on;
      return this;
    }

    public Builder piecesAvailable(int n) {
      piecesAvailable = n;
      return this;
    }

    /** Force the pickup-zone test (default true until the drive world exists); null = use pose. */
    public Builder inPickupZone(Boolean inZone) {
      inPickupZone = inZone;
      return this;
    }

    public Builder shotNoise(double relStd) {
      shotNoise = relStd;
      return this;
    }

    /** 2.4+: arm/elevator collisions are enforced and logged as events. */
    public Builder collisions(boolean on) {
      collisions = on;
      return this;
    }

    public Builder startPose(Pose2d p) {
      startPose = p;
      return this;
    }

    /**
     * The drive world: default {@link #MAPLE_SIM} (v3, maple-sim); {@code SimpleSwerveDrive::new}
     * (ideal wheels, no slip); {@code null} = none (the robot stays at its start pose).
     */
    public Builder drive(DriveFactory f) {
      drive = f;
      return this;
    }

    /**
     * maple-sim drive options: {@code o -> o.bumps(4, 0.5)} (seeded shoves, 4.1's drift), {@code
     * o.gyroDriftDegPerMin(0.5)}, {@code o.wheelRadiusM(r)}, {@code o.coupling(true)}, {@code
     * o.walls(false)}. See {@link MapleSimDrive.Options}.
     */
    public Builder driveOptions(Consumer<MapleSimDrive.Options> configure) {
      configure.accept(driveOptions);
      return this;
    }

    /**
     * 4.4+: the robot is placed off its start pose by seeded gaussian noise (std dev in m and
     * degrees); {@link World#nominalStartPose()} stays the intended one. Adds a boot note.
     */
    public Builder startPoseNoise(double xyStdM, double headingStdDeg) {
      startNoiseXyM = xyStdM;
      startNoiseDeg = headingStdDeg;
      return this;
    }

    /**
     * 4.1+: the cameras (PhotonLib's simulation, robot-spec {@code vision.cameras}, the course
     * field's tags). Needs the photonlib vendordep in the robot project. Default off.
     */
    public Builder vision(boolean on) {
      vision = on;
      return this;
    }

    public Builder recordSeconds(double s, int decimate) {
      recordSeconds = s;
      this.decimate = decimate;
      return this;
    }

    /** Who says the robot is enabled (default {@code RobotState::isEnabled}). */
    public Builder enabled(BooleanSupplier e) {
      enabled = e;
      return this;
    }

    /** Real-time clock in µs (default FPGA time). */
    public Builder clock(LongSupplier c) {
      clock = c;
      return this;
    }

    /** Stepped mode: the world time at start (µs; FPGA time must not be 0, spike pitfall 2). */
    public Builder startUs(long us) {
      startUs = us;
      return this;
    }

    public Builder busVolts(double v) {
      busVolts = v;
      return this;
    }

    /** 5.3-style wiring fault: the device the code calls {@code robotId} is really at {@code wiredId}. */
    public Builder canIdRemap(int robotId, int wiredId) {
      canIdRemap.put(robotId, wiredId);
      return this;
    }

    /**
     * 5.3-style fault: this sensor (CANcoder 22 or CANrange 42) dies at power-on: after its first
     * reading (the boot position) it never reports the mechanism again (a CANcoder keeps reporting
     * the boot angle, a CANrange reads far).
     * {@link Fault.SensorDead} applied from a script freezes a sensor that already reported.
     */
    public Builder sensorDeadAtBoot(int canId) {
      sensorDeadAtBoot.add(canId);
      return this;
    }

    public World build() {
      return new World(this);
    }
  }
}
