# The course robot

The course is written for one robot, stated here up front. The simulator, your template repo and
the milestone self-tests are all built for it. You can finish every chapter and milestone in sim
alone, so a broken robot, or no robot at all, never blocks you. A team with a different robot
changes only the optional robot runs.

The short version: CTRE only. Every motor is a Kraken X60 on a TalonFX, and every sensor is
CTRE's, except the cameras.

## What each part teaches {#parts}

| Part | Hardware | What it teaches you |
|---|---|---|
| Drivetrain | CTRE swerve: 4 × (Kraken drive + Kraken steer + CANcoder), Pigeon 2 | swerve, characterization, odometry |
| Intake arm | 1 Kraken, a CANcoder on the arm axle, hard stops; 1 Kraken roller at the tip | position control against gravity, an absolute zero |
| Elevator | 2 Krakens (a leader and an opposed follower), no absolute sensor, a hard stop at the bottom | followers, stall homing, soft limits |
| Indexer | 1 Kraken and a CANrange that sees the game piece | sensors, game-piece state |
| Shooter | 2 Krakens on a flywheel at a fixed angle, riding on the elevator (low and high shot) | velocity control, readiness, a lookup table |
| LEDs | a CANdle | telling the driver what's happening |
| Vision | 2 fixed cameras on a PhotonVision coprocessor | pose estimation |
| **The built-in conflict** | the elevator can't go below a set height unless the arm is deployed | the superstructure |

## Worth knowing first {#notes}

- **CAN IDs are unique across the whole robot.** Phoenix's simulator has only one CAN bus, so no
  two devices share an ID, even devices of different types.
- **Phoenix Pro is not assumed.** The core chapters use only features that work without a Pro
  license. The grader flags Pro-only features (`FusedCANcoder`, `SyncCANcoder`, FOC) in core
  chapters, because your robot would behave differently from what the sim graded. The optional
  [Phoenix Pro chapter](chapters/pro.md) covers them.
- **The game piece** is one ball. The robot holds one at a time.
- **Arm angles** are measured from horizontal, pointing out of the robot, and positive is up.
- **The numbers** below come from `robot-spec.yml` in the course repo. The simulator and your
  template read the same file, so they always agree with this page.

<!-- robot-spec:start -->
<!-- Generated from `robot-spec.yml` by `tools/render_robot_spec.py`. Change the numbers there, not here. -->

## Robot {#robot}

| Spec | Value |
|---|---|
| Mass | 52 kg |
| Bumpers (length × width) | 0.86 m × 0.86 m |

## Motors {#motors}

Every motor on the robot is a Kraken X60 on a TalonFX. Its numbers at 12 V:

| Spec | Value |
|---|---|
| Free speed | 100 rps (6000 rpm) |
| Stall torque | 7.09 N·m |
| Stall current | 366 A |
| Free current | 2 A |

## CAN IDs {#can-ids}

Everything is on the `default` bus. Every ID is unique across the whole robot, not just per device type, because Phoenix's simulator has one bus.

| ID | Device | Part | Notes |
|---|---|---|---|
| 1 | TalonFX (Kraken X60) | Swerve, front left | drive motor |
| 2 | TalonFX (Kraken X60) | Swerve, front left | steer motor |
| 3 | CANcoder | Swerve, front left | absolute steer angle |
| 4 | TalonFX (Kraken X60) | Swerve, front right | drive motor |
| 5 | TalonFX (Kraken X60) | Swerve, front right | steer motor |
| 6 | CANcoder | Swerve, front right | absolute steer angle |
| 7 | TalonFX (Kraken X60) | Swerve, back left | drive motor |
| 8 | TalonFX (Kraken X60) | Swerve, back left | steer motor |
| 9 | CANcoder | Swerve, back left | absolute steer angle |
| 10 | TalonFX (Kraken X60) | Swerve, back right | drive motor |
| 11 | TalonFX (Kraken X60) | Swerve, back right | steer motor |
| 12 | CANcoder | Swerve, back right | absolute steer angle |
| 13 | Pigeon 2 | Drivetrain gyro |  |
| 21 | TalonFX (Kraken X60) | Intake arm | arm pivot motor |
| 22 | CANcoder | Intake arm | on the arm axle (remote sensor) |
| 23 | TalonFX (Kraken X60) | Intake roller | roller at the arm's tip |
| 31 | TalonFX (Kraken X60) | Elevator | leader |
| 32 | TalonFX (Kraken X60) | Elevator | follower, opposed |
| 41 | TalonFX (Kraken X60) | Indexer | indexer motor |
| 42 | CANrange | Indexer | game-piece sensor |
| 51 | TalonFX (Kraken X60) | Shooter | leader |
| 52 | TalonFX (Kraken X60) | Shooter | follower, opposed |
| 61 | CANdle | LEDs |  |

## Gear ratios {#gear-ratios}

Rotor rotations per mechanism rotation.

| Part | Ratio |
|---|---|
| Swerve, drive | 6.75 : 1 |
| Swerve, steer | 21.429 : 1 |
| Intake arm | 60 : 1 |
| Intake roller | 3 : 1 |
| Elevator | 9 : 1 |
| Indexer | 4 : 1 |
| Shooter | 1 : 1 |

## Drivetrain {#drivetrain}

| Spec | Value |
|---|---|
| Type | CTRE swerve |
| Coupling ratio | 3.571 |
| Wheel radius (nominal; 3.3 measures the real one) | 0.0508 m |
| Top speed | 4.6 m/s |

| Module | Position (x, y) |
|---|---|
| Front left | (0.28 m, 0.28 m) |
| Front right | (0.28 m, -0.28 m) |
| Back left | (-0.28 m, 0.28 m) |
| Back right | (-0.28 m, -0.28 m) |

## Intake arm {#arm}

Angles are measured from horizontal, pointing out of the robot; positive is up.

| Spec | Value |
|---|---|
| Length, pivot to roller | 0.45 m |
| Mass | 4 kg |
| Center of mass from the pivot | 0.22 m |
| Hard stops | -8° … 112° |
| Deployed | -5° |
| Stowed | 105° |
| CANcoder to arm | 1 : 1 |
| CANcoder magnet offset | -0.137 rot |

## Elevator {#elevator}

Two motors: the follower turns the opposite way to the leader. There is no absolute sensor, so the elevator must home against its bottom stop.

| Spec | Value |
|---|---|
| Drum radius | 0.0225 m |
| Carriage mass (includes the shooter) | 7.5 kg |
| Travel (hard stops) | 0 m … 0.66 m |
| Soft limits | 0.01 m … 0.63 m |

## Indexer {#indexer}

| Spec | Value |
|---|---|
| Piece present when the CANrange reads closer than | 0.1 m |

## Shooter {#shooter}

A flywheel on two motors (the follower opposed), at a fixed angle, riding on the elevator.

| Spec | Value |
|---|---|
| Flywheel moment of inertia | 0.0032 kg·m² |
| Wheel radius | 0.0508 m |
| Exit angle | 55° |

## The built-in conflict {#conflict}

The elevator may not go below **`0.25 m`** unless the arm is deployed. The arm counts as deployed below **`30°`**. The low shot sits below that height, so it needs the arm deployed.

| Shot | Elevator height | Flywheel speed |
|---|---|---|
| Low | 0.2 m | 3200 rpm |
| High | 0.6 m | 4200 rpm |

## Sensors, LEDs and cameras {#sensors}

Coprocessor: PhotonVision.

| Camera | Position (x, y, z) | Pitch, yaw | Image | Field of view | Latency |
|---|---|---|---|---|---|
| `front` | (0.25, 0, 0.3) m | -20°, 0° | 1280×800 @ 30 fps | 70° | 35 ms |
| `back` | (-0.25, 0, 0.3) m | -20°, 180° | 1280×800 @ 30 fps | 70° | 35 ms |

LEDs: a CANdle (ID 61) driving 40 LEDs.

## The course field {#field}

A carpet area with printed AprilTags, a pickup zone and a goal at two heights. It isn't any season's game, and a team can build it cheaply.

| Spec | Value |
|---|---|
| Size (length × width) | 8 m × 6 m |
| Pickup zone (x, y; size) | (6.5 m, 1 m), 1.5 m × 1.5 m |
| Goal (x, y) | (0 m, 3 m) |
| Goal heights (low, high) | 1.2 m, 2.1 m |
| AprilTags | 8 printed tags, poses in `course-field-tags.json` |

*Friction, damping and the other values the world uses to be realistic aren't listed: chapters 1.5, 1.7 and 3.3 have you measure them.*
<!-- robot-spec:end -->
