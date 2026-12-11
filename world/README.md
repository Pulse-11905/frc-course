# `frccourse:world`: the course simulator

The course robot (`course/robot-spec.yml`) as a simulation the student's unchanged robot code
drives. Package `frccourse.world`. Java 25, WPILib 2027.0.0-alpha-8 / Phoenix 6 26.70.0-alpha-2 as `compileOnly` (the
robot project provides them at run time, so there is exactly one copy of each). maple-sim (a source
build for 2027, packed into the world jar: `libs/README.md`) and dyn4j 5.0.2 (a real dependency,
Maven Central) come with the world; PhotonLib dev-v2027.0.0-alpha-2-90-g36248706 is `compileOnly` (from 4.1 the robot
project's photonlib vendordep provides it and its natives).

```
./gradlew :world:test                               # physics, stepped determinism, game pieces,
                                                    # drive (maple-sim) and vision (PhotonLib)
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
  gravity, sensor-to-mechanism ratio, inversion, brake/coast, stator and supply current limits on
  the firmware's own (non-FOC) motor model, soft limits, continuous wrap, followers, the request
  and follower latencies; checked against Phoenix's sim with the grader's Talon bench). The caller alternates `world.step(0.02)` and one robot loop; identical inputs give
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
    .asBuiltArm(true)                // 1.5+: the arm as built (robot-spec arm.asBuilt), not CAD
    .measurementDelayMs(5)           // CAN latency on arm/elevator rotor feedback
    .noisySensor(0.01, 0.02)         // 2.2 task 3+: CANrange noise (m) + false "empty" flickers
    .collisions(true)                // 2.4+: arm/elevator interlock enforced + logged
    .gamePieces(true).preloadPiece(false).piecesAvailable(3).inPickupZone(true)
    .startPose(new Pose2d(1.22, 3, Rotation2d.PI))
    .startPoseNoise(0.15, 3)         // 4.4+: placed off the start pose (seeded), boot note
    .driveOptions(o -> o.bumps(4, 0.5).gyroDriftDegPerMin(0.3))   // v3 extras, all off by default
    .vision(true)                    // 4.1+: the cameras (needs the photonlib vendordep)
    .canIdRemap(23, 24)              // 5.3: "the roller is really wired to 24"
    .sensorDeadAtBoot(22)            // 5.3: the arm's CANcoder keeps its power-on reading
    .build();
w.makeCurrent();                     // CourseHooks logs World.current() under World/...
w.start();                           // real time; stepped: w.step(0.02)
```

**Feature flags follow the course** (plan 07): a scenario turns on only what the course has taught.

| Flag | First chapter | Default |
|---|---|---|
| default boot (arm on its stowed stop at 112°, elevator on its bottom stop) | 1.1 | on |
| `randomBoot` (its own seeded stream, mixed from the seed: nearby seeds boot far apart) | 1.4 | off |
| `asBuiltArm` (robot-spec `arm.asBuilt`; see "The arm's truth" below) | 1.5 | off (the spec's CAD numbers) |
| `armTruth(ArmTruth)` (any other arm: 1.7's stand-in reference robot) | 1.7 (its given log only) | off |
| `measurementDelayMs` | any (realism) | 0 |
| faults (`Fault.*`) | per chapter (1.1 `ArmJam`, 1.4 elevator jam, 1.6 `MotorDisconnect`, 2.3 `PieceDrop`/`PieceJam`, 5.3 `SensorDead`, `canIdRemap`) | none |
| `gamePieces` | 2.1 | on (scenarios before Phase 2 turn it off) |
| `noisySensor` | 2.2 task 3 | off |
| `collisions` | 2.4 | off |
| `drive` (v3, maple-sim: grip/slip, walls, true wheel radius) | always | `World.MAPLE_SIM` |
| `driveOptions(o -> o.bumps(...))` (seeded shoves: odometry drift) | 4.1 | off |
| `driveOptions(o -> o.gyroDriftDegPerMin(...))` | 4.1 (optional realism) | 0 |
| `driveOptions(o -> o.coupling(true))` (steer turns read as wheel motion) | not taught: leave off | off |
| `startPoseNoise(xyStdM, deg)` | 4.4 | off |
| `vision(true)` (v4; robot project needs `vendordeps/photonlib.json`) | 4.1 | off |
| vision faults (`Fault.VisionBadFrames`, `Fault.CameraDead`) | 4.2 | none |
| `inPickupZone(null)` (use the true pose instead of "always in the zone") | 3.x+ scenarios that drive to the zone | `true` |

## Mechanisms (v1)

All numbers from robot-spec.yml. Motor model: WPILib's Kraken X60 (non-FOC for core requests, FOC
when a request enables FOC; Phoenix 6 26.70 matches the request's FOC flag, and the stepped model
uses non-FOC). A terminal voltage of `NaN` = open
windings (coast neutral, no current); `0` = shorted (brake neutral, back-EMF braking).

| Mechanism | Devices | Physics | Notes |
|---|---|---|---|
| `ArmMechanism` | TalonFX 21 (mounted **clockwise-positive**: robot code must invert it for positive = up), CANcoder 22 | gravity (`massKg`, `centerOfMassM`), Coulomb `frictionNm` + `viscousNmPerRadPerSec`, rigid hard stops that stall the motor, optional obstacle (`Fault.ArmJam`), disturbance (`Fault.ArmDisturbance`) | rotor position reads 0 at power-on (relative encoder); CANcoder raw = arm − `cancoderMagnetOffsetRot`, so the documented offset reads true |
| `WheelMechanism` "Intake" | TalonFX 23 | roller inertia + friction | game-piece pickup reads its speed |
| `ElevatorMechanism` | TalonFX 31 (leader), 32 (follower, mounted **opposed**) | 2 motors on one drum, gravity, Coulomb friction, hard stops, contact stop; jam (`setJammed`: the carriage sticks, the belt slips, the rotors spin against its drag) | a follower that isn't opposed fights the leader: both draw stall current; truth channel `Elevator/Jammed` |
| `WheelMechanism` "Indexer" | TalonFX 41, CANrange 42 | roller, friction | CANrange: 0.03 m with a ball, 0.45 m without |
| `WheelMechanism` "Shooter" | TalonFX 51, 52 (opposed) | flywheel `flywheelMoiKgM2` | loses `shotEnergyLossFraction` of its energy per shot |
| `Leds` | CANdle 61 | — | Phoenix's CANdle sim doesn't expose LED colours: the robot side reports them with `World.current().leds().report(r, g, b)` |

### The arm's truth (1.5 on)

`ArmTruth` (mass, centre of mass, Coulomb and viscous friction, gearbox efficiency) is what the
world simulates; the robot never knows it exactly. `ArmTruth.nominal(spec)` is the spec's CAD
numbers, the world's arm until 1.5: gains worked out from the spec in 1.2 match it.
`ArmTruth.asBuilt(spec)` is robot-spec `arm.asBuilt` (the roller, its motor and the cable chain
went on after CAD: 5.6 kg with its centre of mass at 0.27 m, 1.2 N·m Coulomb, 0.25 N·m·s/rad
viscous), turned on by `asBuiltArm(true)` from 1.5 on; `SimulateJava` turns it on when the robot
project has 1.5's `LoggedTunableNumber`. The robot docs' page doesn't show it: SysId measures it.
The moment of inertia is `m · L² / 3` in every case; the efficiency scales the motor's torque at the
arm. In the Talon's units (per arm rotation, `Arm_Cosine`, non-FOC) the nominal arm needs kS 0.0169 V, kV
7.187 V·s/rot, kA 0.048 V·s²/rot, kG 0.244 V; the as-built arm kS 0.0339, kV 7.205, kA 0.067, kG
0.418 (`frccourse.scenarios.ch1_5.ArmFeedforward` has the formulas).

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
| `Drive/XMeters`, `Drive/YMeters`, `Drive/HeadingDegrees` | true pose (m, deg) |
| `Drive/VxMps`, `Drive/VyMps`, `Drive/OmegaDegPerSec`, `Drive/SpeedMps`, `Drive/DistanceMeters` | true field velocity, path length |
| `Drive/MaxSlipMps`, `Drive/WallContact`, `Drive/GyroYawDegrees` | worst wheel slip now, 0/1, what the Pigeon reads |
| `Drive/DroppedSeconds` | real time the drive never simulated so far (the machine fell > 20 ms behind); non-zero = the run's physics ran slow |
| `Drive/<FL\|FR\|BL\|BR>/WheelSpeedMps`, `/GroundSpeedMps`, `/SlipMps`, `/SteerDegrees`, `/DriveVolts`, `/DriveCurrentAmps`, `/WheelRotations` | per module (maple-sim) |
| `Vision/<front\|back>/TagCount`, `/BadFrame` (0 none, 1–4 = `Fault.BadFrame` ordinal + 1), `/Frames`, `/Dead` | per camera (vision on) |

Events (`TruthLog.events()`): `collision`, `pickup`, `held`, `shot` (value 1 = scored, detail
says low/high/miss), `drop`, `eject`, `jam`, `fault`, `fault-cleared`, `bump` (drive option).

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
`ArmJam(atDeg)`, `MotorDisconnect(canId)` (see below),
`SensorDead(canId)` (CANcoder 22 or CANrange 42), `RangeNoise(stdM, flicker)`, `PieceDrop()`,
`PieceJam()`, `IndexerJam()`, `ArmDisturbance(torqueNm, seconds)`, `Bump(speedMps, directionDeg,
spinDegPerSec)` (drive), `VisionBadFrames(kind, camera, fraction)`, `CameraDead(camera)` (vision;
see the v3/v4 sections). Wiring faults (5.3) are a builder option: `canIdRemap(robotId, wiredId)`;
so is a sensor that dies at power-on, `sensorDeadAtBoot(canId)` (it keeps its first, boot reading).

`:world:test` extracts WPILib's, OpenCV's and photontargeting's desktop natives
(`extractTestNatives`) like GradleRIO's test task does: maple-sim touches NetworkTables and the
vision tests run the real PhotonLib.

**`MotorDisconnect(canId)` and what the robot sees (1.6).** On a real robot a motor controller that
drops off the CAN bus stops sending status frames: refreshing its signals returns an error status
(`RxTimeout`) and the values stop changing; with no power the mechanism coasts. Phoenix's simulator
can't take a device off its bus: its signals keep arriving with an OK status, whatever the world
does. (Turning every status signal of the device to 0 Hz through the world's own handle doesn't
stop them either: tried while building 1.6.) So the world does what it can honestly do itself (the
motor gets no power: its output is open, and the world stops writing its rotor) and reports the
fault through `World.motorDisconnected(canId)`. Chapter 1.6's materials give robot code
`frc.robot.util.CanBus.status(canId, refreshStatus)`: on a robot it returns the refresh status
unchanged; in sim it returns `RxTimeout` while the world has the device unplugged, which is what a
real refresh would return. Students build their connected flag from that status, exactly as on a
robot. What the shim can't imitate: the values don't freeze in sim (the arm's position comes from
its CANcoder, which is still on the bus, so it keeps following the falling arm), so 1.6's checks
grade the status path and the alert, never frozen values.

Chapter 1.4's elevator jam is a mechanism-level fault, set from a scenario with
`ds.world("the elevator jams", w -> w.elevator().setJammed(true))`: the carriage stays where it is
while both motors keep turning against the slipping belt (their encoders keep counting, the
velocity reads non-zero), so a homing routine waiting for a stop never sees one and must time out.


## Drivetrain (v3): `frccourse.world.drive`

`MapleSimDrive` (the builder's default `World.MAPLE_SIM`) is the course robot's swerve on
**maple-sim built from source for WPILib 2027.0.0-alpha-8** (no 2027 release yet; `world/libs/README.md`; its classes are packed into the world jar; + dyn4j 5.0.2). maple-sim's
`SwerveDriveSimulation` is a dyn4j rigid body with maple-sim's tire model: a wheel grips until its
force exceeds μ·m·g/4, then it skids. It runs in the drive's own dyn4j world with the course field's
four walls (8 × 6 m); maple-sim's season arena, its NetworkTables publishing and its battery are not
used (`SimulatedArena.overrideSimulationTimings(1 ms, 1)` is the only global it sets).

```
 robot's ModuleIOTalonFX / GyroIOPigeon2 (unchanged, same as REAL)
   TalonFX 1,2,4,5,7,8,10,11  CANcoder 3,6,9,12  Pigeon 2 13
        ▲ rotor pos/vel, CANcoder, yaw          │ motor voltage (mechanism frame)
        │                                       ▼
   MapleSimDrive.tick(dt)  ── whole 1 ms maple-sim steps for the time that passed (accumulator)
        │  PortController: Talon volts − kS (static friction); coast/disconnected = back-EMF (no current)
        ▼
   SwerveDriveSimulation (grip/slip, rolling drag, walls) ──► truth: pose, per-wheel slip, currents
```

* **Real time**: on the world's 1 ms physics thread, like the mechanisms (spike recipe: own Phoenix
  handles by CAN ID, `KrakenX60` non-FOC motor model matching the given swerve's core requests, right-side drive motors clockwise-positive). The
  Talon's own onboard control (VelocityVoltage, PositionVoltage, current limits) runs in Phoenix's
  sim; the world only turns its voltage into motion. **Stepped**: the same class on `SteppedTalon`s
  (deterministic; the unit tests use it).
* **The Pigeon** reads 0 at boot (relative to the start heading, like the real one), follows the
  true heading unwrapped, plus optional drift. A `resetPose` teleport doesn't turn it.
* **What the robot can't know** (it is graded against it): the true wheel radius (0.0521 m; the
  template's TunerConstants has the nominal 0.0508 m, so odometry comes up 2.5 % short over
  distance), the real feedforward, the slip current. Slip and pushing a wall make the wheel
  encoders lie (the "ghost" runs ahead); `bumps` shove the chassis sideways without the wheels
  seeing it.
* **True values**: `DriveTruth.of(RobotSpec.course())` (no world needed) or
  `world.mapleDrive().trueValues()`, in the template's units (drive gains per **wheel** rot/s, the
  drive Talon has `SensorToMechanismRatio = 6.75`; steer gains per **module** rot/s). From
  robot-spec `drivetrain` + `drivetrain.sim`; `MapleSimDriveTest` checks them against the sim:

  | value | true | what the template ships |
  |---|---|---|
  | wheel radius | 0.0521 m | 0.0508 m |
  | drive kS / kV / kA | 0.181 V / 0.883 V·s/rot / 0.056 V·s²/rot | kS 0, kV 0.81, kP 0.2 |
  | steer kS / kV / kA | 0.250 V / 2.56 V·s/rot / 0.0060 V·s²/rot | kS 0.1, kV 1.91, kP 100, kD 0.5 |
  | slip current (stator, per drive motor) | 60.9 A | 120 A (`kSlipCurrent`): slips on a launch |
  | top speed at 12 V (with drag) / free | 4.38 / 4.85 m/s | `kSpeedAt12Volts` 4.6 m/s |

* **Faults / options**: `Fault.Bump(speedMps, directionDeg, spinDegPerSec)` (one shove, now);
  `driveOptions(o -> o.bumps(meanIntervalS, speedMps))` (seeded random shoves while moving, event
  `bump`); `o.gyroDriftDegPerMin(d)`; `o.wheelRadiusM(r)`; `o.coupling(true)` (robot-spec
  `couplingRatio`: steering reads as wheel motion; no chapter teaches it, so off); `o.walls(false)`.
  `startPoseNoise(xyStdM, deg)` places the robot off the scenario's start pose (seeded, boot note);
  `world.nominalStartPose()` stays the intended one.
* **Pose provider**: `World.drive()` is the `RobotPoseProvider` the game-piece rules read (pickup
  zone, distance to the goal); `World.Builder.inPickupZone` still defaults to `true` (Phase 2 robots
  don't drive to the zone) — a scenario where the robot drives sets `inPickupZone(null)`.
* `SimpleSwerveDrive` (ideal wheels) stays available: `.drive(SimpleSwerveDrive::new)`.

**Run-to-run variation** (real time, the template's stick drive, 10 runs on a laptop: see "Smoke
test" below): after a 1.2 s full-speed launch, a strafe and a spin, the final true x spreads 5.7 cm
(sd 1.8 cm) and the odometry-vs-truth error 0.36–0.43 m; the launch slip 0.39–0.41 m/s. The spread
is the robot loop's phase: a stick input lands anywhere in a 20 ms loop (≈ 9 cm of travel at full
speed). Grade relative quantities of the same run (odometry vs truth, path-following error, heading
error, slip) rather than absolute end positions, and size limits from calibration as usual.

## Vision (v4): `frccourse.world.vision`

`PhotonVisionWorld` (made by `VisionWorlds.photon(spec, seed)`, i.e. `World.Builder.vision(true)`)
is PhotonLib **dev-v2027.0.0-alpha-2-90-g36248706**'s `VisionSystemSim` with the course field's 8 tags and robot-spec's two
cameras, fed with the robot's **true** pose (a 2 s pose history, so each frame shows where the robot
was at its capture time). Each camera publishes its frames over NetworkTables under its name, as a
PhotonVision coprocessor would.

* **Field**: `CourseField.tags()` = the jar resource `frccourse/world/course-field-tags.json`
  (WPILib AprilTagFieldLayout JSON, origin at the field corner, 36h11 tags of 6.5 in):

  | tag | x, y, z (m) | faces | where |
  |---|---|---|---|
  | 1, 2 | (0, 2.4, 0.75), (0, 3.6, 0.75) | +x | either side of the goal (0, 3) |
  | 3, 4 | (8, 1.75, 0.6), (8, 4.25, 0.6) | −x | far wall; 3 at the pickup zone |
  | 5, 6 | (2.5, 0, 0.6), (5.5, 0, 0.6) | +y | the y = 0 wall |
  | 7, 8 | (2.5, 6, 0.6), (5.5, 6, 0.6) | −y | the y = 6 wall |

* **Cameras**: `CourseField.cameras(spec)`: `front` (x 0.25, z 0.30, pitch −20° = tilted up) and
  `back` (x −0.25, yaw 180°), 1280 × 800, 70° diagonal, 30 fps, 35 ms (± 5 ms) latency, calibration
  error 0.35 ± 0.10 px, seeded. `robotToCamera` = `new Transform3d(x, y, z, new Rotation3d(roll,
  pitch, yaw))` (radians).
* **Threads**: real time: its own `course-world-vision` thread (every 5 ms; a stalled robot loop
  doesn't stall the coprocessor); stepped: after each `world.step()`.
* **Truth**: `world.vision().frames()`: every published frame (`publishUs`, the `captureUs` it
  claims, camera, tag ids, injected bad-frame kind, the true pose at capture, the pose the frame
  implies, ambiguity, `errorM()`), plus the `Vision/<camera>/...` truth channels and `World/Vision/
  <camera>/TagCount`, `/BadFrame`, `/SeenTagPoses`, `/CameraPose` in the robot log.
* **Expectations without PhotonLib**: `VisionGeometry.visibleTags(layout, camera, robotPose)`
  (pinhole model, corners in the image, tag facing, ≥ 100 px). From (2, 3) facing the goal: front
  sees 1 and 2, back sees 3 and 4 (`VisionWorldTest` checks PhotonLib agrees).
* **Faults (4.2)**: `Fault.VisionBadFrames(kind, camera|null, fraction)` replaces that fraction of
  frames: `FAR_SINGLE_TAG` (only the farthest facing tag ≥ 3 m, its pose 0.6–1.0 m and 8° off,
  ambiguity 0.05: looks trustworthy), `OFF_FIELD` (estimate 1.5 m outside the nearest wall and 1 m
  up), `AMBIGUOUS` (one tag, the two solutions swapped, ambiguity 0.6), `STALE` (an honest frame
  whose capture timestamp is 0.6 s old). `Fault.CameraDead(camera)` stops a camera (no frames, no
  heartbeat: `PhotonCamera.isConnected()` goes false). Clear them with `DsScript.clearFault`.

### The vision IO seam (what chapter 4.1's materials use)

The robot's vision code is the **real** one in SIM too, like the drive: no `VisionIOPhotonVisionSim`
on the robot side, no `VisionSystemSim` in robot code.

1. 4.1's materials add `vendordeps/photonlib.json` (PhotonLib **dev-v2027.0.0-alpha-2-90-g36248706**: the same as the world
   compiles against; `course/tools/devtest/overlay/vendordeps/photonlib.json` is that file) and the
   AdvantageKit vision template's `VisionIO` / `VisionIOPhotonVision` (REAL and SIM both construct
   `new VisionIOPhotonVision("front", robotToFront)` and `("back", robotToBack)`; REPLAY a no-op IO).
2. Camera names are exactly robot-spec's: **`front`**, **`back`**; the PhotonCameras use the default
   NetworkTables instance. `robotToCamera` comes from robot-spec `vision.cameras` (4.1 task 2: the
   student writes them; a spec test can compare with `CourseField.camera(spec, name).robotToCamera()`).
3. The tag layout for the robot: ship `src/main/deploy/course-field-tags.json` (a copy of the world
   resource) and load it with `FieldTags.layout()` (which calls `FieldTags.load(...)` to construct a
   WPILib 2027 `org.wpilib.fields.Field`); a spec test compares it with `CourseField.tags()`.
4. The world attaches when a scenario says `world(w -> w.vision(true))`; in `./gradlew run` (2026's `simulateJava`) it
   attaches automatically once PhotonLib is on the classpath (`SimulateJava` checks
   `VisionWorlds.photonLibPresent()`). Without the vendordep the world never touches PhotonLib.
5. Measurements go to `Drive.addVisionMeasurement(pose, timestampSeconds, stdDevs)` (given in the
   template); `result.getTimestampSeconds()` is already in the robot's FPGA time base.

`tools/devtest/overlay` holds the smallest working version (`DevVision`: multi-tag only, fixed std
devs) used by the smoke test.

## Smoke test (v3 + v4, not a chapter)

`frccourse.scenarios.devtest` + `tools/devtest_drive_vision.py` assemble the template (+ the vision
overlay), build it once with the init script, and run each scenario N times with `ScenarioMain`
(fresh working directory per run), printing every metric's spread:

```
cd course
python tools/devtest_drive_vision.py --work <scratch> --runs 10
```

`drive`: the template's stick drive (full-speed launch, strafe, spin): worst odometry-vs-truth error
(`DriveMetrics.maxPoseError(run, "Odometry/Robot", ...)`), final true x, launch slip, world tick.
`vision`: the robot is teleported 0.5 m; the estimate must come back under 0.15 m within 4 s.
Results on a laptop (10 runs each): drive as in "Run-to-run variation" above, world tick
1.05–1.08 ms mean; vision 0.49–0.53 m → 0.6–2.7 cm, 313–330 frames per run; 9–11 s wall per run
(JVM + HAL + Phoenix start, then the scenario in real time).

## Extension points

* **New mechanisms or devices**: add a `Mechanism`, register its truth channels in the `World`
  constructor, read its constants from `RobotSpec`, and add a unit test.
* **Another drive world**: implement `DriveWorld` (tick on the world thread, `pose()`,
  `resetPose`, truth channels) and pass it with `World.Builder.drive(...)`.

## Using it from robot code

Students never touch the world. The template's `CourseHooks` calls
`SimulateJava.startIfSimulating()` in SIM mode (`./gradlew run`), and logs
`World.current().publish(...)` every loop. The grader builds its own world per scenario (and sets
the `course.harness` system property so `SimulateJava` stays out of the way).

The template's given drive (`ModuleIOTalonFX`, `GyroIOPigeon2`) runs unchanged on the world in SIM.
One SIM-only hook: on its first SIM loop after the world exists, `Drive` resets its odometry to
`CourseHooks.simStartPose()` (= `World.nominalStartPose()`), so the estimate starts where the
scenario meant to place the robot (not where `startPoseNoise` actually put it). In AdvantageScope's
3D field: the robot (Course Bot) on `World/RobotPose3d` (truth) and a ghost on `Odometry/Robot` (the
robot's estimate), like basicsim26's ghost.
