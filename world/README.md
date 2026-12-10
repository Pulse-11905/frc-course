# `frccourse:world`: the course simulator

The course robot (`course/robot-spec.yml`) as a simulation the student's unchanged robot code
drives. Package `frccourse.world`. Java 17, WPILib 2026 / Phoenix 6 26.x as `compileOnly` (the
robot project provides them at run time, so there is exactly one copy of each).

```
./gradlew :world:test                               # physics, stepped determinism, game pieces
./gradlew :world:publish -PmavenRepoDir=<dir>       # docs.yml publishes it into site/maven
./gradlew :world:exportRobotSpec                    # world/build/robot-spec.json (for the docs)
```

`robot-spec.yml` is converted to JSON at build time and packed in the jar
(`frccourse/world/robot-spec.json`); `RobotSpec.course()` reads it. Change a number in the YAML and
the world, the template's spec tests (`RobotSpecTest`, `ArmSpecTest`, ...) and the docs' robot page
all follow.

## The world in one picture

```
            robot code (student)                         the world (this library)
   TalonFX(21).setControl(...)  ─────►  Phoenix sim device 21  ◄─────  PhoenixTalonPort (own handle)
   TalonFX(21).getPosition()    ◄─────                          ─────►   │ volts in, rotor state out
                                                                         ▼
                                                              ArmMechanism → ArmPhysics
                                                                         │ truth (1 kHz)
                                                                         ▼
                                                                   TruthLog + WorldEvents
```

* **Real time** (`World.Mode.REALTIME`): the world opens its *own* handles to the Phoenix 6 sim
  devices by CAN ID (the spike recipe), runs the physics on its own 1 ms thread (independent of
  the robot loop, so a stalled loop doesn't freeze the mechanism and the Talon's onboard control
  keeps working), reads each Talon's motor voltage and writes the rotor position/velocity, the
  CANcoder and the CANrange. A slow thread polls each Talon's neutral mode (brake/coast) and
  control mode through the world's handle.
* **Stepped** (`World.Mode.STEPPED`): no Phoenix. Every motor is a `SteppedTalon`, a
  deterministic model of the Talon's onboard control (voltage, duty cycle, position, velocity,
  Motion Magic trapezoid, 3 slots of kP kI kD kS kV kA kG with arm-cosine / elevator-static
  gravity, sensor-to-mechanism ratio, inversion, brake/coast, stator current limit, soft limits,
  followers). The caller alternates `world.step(0.02)` and one robot loop; identical inputs give
  bit-identical truth (`SteppedWorldTest`). The grader serves these to the student's generic
  `MotorIO` (given from 1.3) through `CourseHooks.motorIOFactory` (see grader/README.md).

Both modes share the same mechanism and physics code; only the `Ports` differ
(`Ports.phoenix(...)`, `SteppedDevices`).

## Building a world

```java
World w = World.builder()            // RobotSpec.course() by default
    .mode(World.Mode.REALTIME)       // or STEPPED (+ .startUs(fpgaNow))
    .seed(1001)                      // every random draw comes from this seed
    .randomBoot(true)                // 1.4+: arm and elevator boot at random positions
    .measurementDelayMs(5)           // CAN latency on arm/elevator rotor feedback
    .noisySensor(0.01, 0.02)         // 2.2 task 3+: CANrange noise (m) + false "empty" flickers
    .collisions(true)                // 2.4+: arm/elevator interlock enforced + logged
    .gamePieces(true).preloadPiece(false).piecesAvailable(3).inPickupZone(true)
    .startPose(new Pose2d(1.22, 3, Rotation2d.k180deg))
    .drive(SimpleSwerveDrive::new)   // the drive world (v3 replaces it); null = fixed pose
    .canIdRemap(23, 24)              // 5.3: "the roller is really wired to 24"
    .build();
w.makeCurrent();                     // CourseHooks logs World.current() under World/...
w.start();                           // real time; stepped: w.step(0.02)
```

**Feature flags follow the course** (plan 07): a scenario turns on only what the course has taught.

| Flag | First chapter | Default |
|---|---|---|
| default boot (arm on its stowed stop at 112°, elevator on its bottom stop) | 1.1 | on |
| `randomBoot` | 1.4 | off |
| `measurementDelayMs` | any (realism) | 0 |
| faults (`Fault.*`) | per chapter (1.1 `ArmJam`, 1.6 `MotorDisconnect`, 2.3 `PieceDrop`/`PieceJam`, 5.3 `SensorDead`, `canIdRemap`) | none |
| `gamePieces` | 2.1 | on (scenarios before Phase 2 turn it off) |
| `noisySensor` | 2.2 task 3 | off |
| `collisions` | 2.4 | off |
| `drive` | always (placeholder until v3) | `SimpleSwerveDrive` |

## Mechanisms (v1)

All numbers from robot-spec.yml. Motor model: WPILib's Kraken X60 **FOC** constants (Phoenix's
TalonFX sim computes current with them, spike pitfall 3). A terminal voltage of `NaN` = open
windings (coast neutral, no current); `0` = shorted (brake neutral, back-EMF braking).

| Mechanism | Devices | Physics | Notes |
|---|---|---|---|
| `ArmMechanism` | TalonFX 21 (mounted **clockwise-positive**: robot code must invert it for positive = up), CANcoder 22 | gravity (`massKg`, `centerOfMassM`), Coulomb `frictionNm` + `viscousNmPerRadPerSec`, rigid hard stops that stall the motor, optional obstacle (`Fault.ArmJam`), disturbance (`Fault.ArmDisturbance`) | rotor position reads 0 at power-on (relative encoder); CANcoder raw = arm − `cancoderMagnetOffsetRot`, so the documented offset reads true |
| `WheelMechanism` "Intake" | TalonFX 23 | roller inertia + friction | game-piece pickup reads its speed |
| `ElevatorMechanism` | TalonFX 31 (leader), 32 (follower, mounted **opposed**) | 2 motors on one drum, gravity, Coulomb friction, hard stops, contact stop | a follower that isn't opposed fights the leader: both draw stall current |
| `WheelMechanism` "Indexer" | TalonFX 41, CANrange 42 | roller, friction | CANrange: 0.03 m with a ball, 0.45 m without |
| `WheelMechanism` "Shooter" | TalonFX 51, 52 (opposed) | flywheel `flywheelMoiKgM2` | loses `shotEnergyLossFraction` of its energy per shot |
| `Leds` | CANdle 61 | — | Phoenix's CANdle sim doesn't expose LED colours: the robot side reports them with `World.current().leds().report(r, g, b)` |

### Truth channels (`TruthLog`, 1 kHz) and the robot-log keys

Channel names are the log keys without the `World/` prefix. `World.publish(TruthSink)` (called by
the template's `CourseHooks` every robot loop) writes a subset into the robot's log under
`World/...`, plus `World/ComponentPoses` (Pose3d[]: arm, elevator carriage, shooter) and
`World/GamePiecePoses` for AdvantageScope's 3D view.

| Channel | Unit |
|---|---|
| `Arm/AngleDegrees`, `Arm/VelocityDegPerSec`, `Arm/StatorCurrentAmps`, `Arm/SupplyCurrentAmps`, `Arm/MotorVolts`, `Arm/OnHardStop` | deg, deg/s, A, A, V, 0/1 |
| `Elevator/HeightMeters`, `Elevator/VelocityMps`, `Elevator/LeaderCurrentAmps`, `Elevator/FollowerCurrentAmps`, `Elevator/LeaderVolts`, `Elevator/FollowerVolts` | m, m/s, A, A, V, V |
| `Intake/VelocityRps`, `Indexer/VelocityRps`, `Shooter/VelocityRps` (+ `/Rpm`, `/CurrentAmps`, `Shooter/FollowerCurrentAmps`) | wheel rot/s after the gearbox |
| `Indexer/SensorDistanceM`, `GamePiece/State` (0 none, 1 intaking, 2 held), `GamePiece/Shots`, `GamePiece/Scored` | |
| `Superstructure/Colliding` | 0/1 |
| `Drive/XMeters`, `Drive/YMeters`, `Drive/HeadingDegrees` | true pose |

Events (`TruthLog.events()`): `collision`, `pickup`, `held`, `shot` (value 1 = scored, detail
says low/high/miss), `drop`, `eject`, `jam`, `fault`, `fault-cleared`.

## Game pieces (v2): rules, not physics

`GamePieces` (one ball, held one at a time):

```
NONE ──(intake roller ≥ 3 rot/s intaking, arm below armDeployedBelowDeg, robot in the pickup zone)──▶ INTAKING
INTAKING ──(roller turned 1 more rotation)──▶ HELD          (CANrange sees it)
HELD ──(indexer fed 0.5 rotation forward)──▶ shot ──▶ NONE  (flywheel loses energy)
HELD ──(indexer ran 1 rotation backward)──▶ ejected ──▶ NONE
Fault.PieceDrop: INTAKING/HELD ──▶ NONE        Fault.PieceJam: indexer blocked until it reverses
```

`ShotModel`: exit speed = flywheel surface speed × 0.2535 × (1 + seeded noise), fixed 55° exit,
launch height 0.45 m + elevator height, distance from `RobotPoseProvider.pose()` to the goal; it
scores when the ball's height at the goal is within 0.10 m of the low (1.2 m) or high (2.1 m)
goal. Calibrated so the spec's shots (low 0.20 m / 3200 rpm, high 0.60 m / 4200 rpm) score from
1.22 m with a full-speed flywheel and a flywheel that hasn't recovered from the previous shot
(−12 % energy) falls short (chapter 2.5's pain).

## Faults

`World.apply(Fault)` / `World.clear(Fault)`, from a scenario's `DsScript.fault(...)`:
`ArmJam(atDeg)`, `MotorDisconnect(canId)` (no torque, frozen readings; Phoenix sim can't take a
device off the bus, so signal status stays OK; 1.6 should detect it from the readings),
`SensorDead(canId)` (CANcoder 22 or CANrange 42), `RangeNoise(stdM, flicker)`, `PieceDrop()`,
`PieceJam()`, `IndexerJam()`, `ArmDisturbance(torqueNm, seconds)`. Wiring faults (5.3) are a
builder option: `canIdRemap(robotId, wiredId)`.

## Extension points (v3 drive, v4 vision)

* **`frccourse.world.drive.DriveWorld`** (extends `RobotPoseProvider`): `tick(dt)` on the world
  thread before the mechanisms, `pose()`, `resetPose(pose)`, plus optional truth channels and
  publishing. The world passes it the same `Ports` the mechanisms use, so it owns the drive's
  Phoenix devices (drive/steer TalonFX 1–11, CANcoders 3/6/9/12, Pigeon 2 id 13) and the robot's
  drive code (the template's `ModuleIOTalonFX`/`GyroIOPigeon2`, same as REAL) runs unchanged.
  Today `SimpleSwerveDrive` (ideal wheels, no slip, no coupling) is a placeholder. **v3**: write
  `MapleSimDrive implements DriveWorld` in this package (maple-sim's `SwerveDriveSimulation`
  fed by the Talon voltages, its module states written back to the Phoenix sim states) and make
  it the builder's default `drive(...)`. The game-piece rules already read the pose through
  `RobotPoseProvider`; switch `inPickupZone` from the forced `true` to `null` (use the pose).
* **`frccourse.world.vision.VisionWorld`**: `attach(truePose)`, `periodic()` (robot-loop cadence,
  PhotonLib publishes over NetworkTables). **v4** implements it with PhotonLib's
  `VisionSystemSim` using robot-spec `vision.cameras` and the field's tags, and adds the 4.2 fault
  hooks (bad frames, far-tag flicker). Wire it into `World.publish` (robot thread).
* **New mechanisms or devices**: add a `Mechanism`, register its truth channels in the `World`
  constructor, read its constants from `RobotSpec`, and add a unit test.

## Using it from robot code

Students never touch the world. The template's `CourseHooks` calls
`SimulateJava.startIfSimulating()` in SIM mode (`./gradlew simulateJava`), and logs
`World.current().publish(...)` every loop. The grader builds its own world per scenario (and sets
the `course.harness` system property so `SimulateJava` stays out of the way).
