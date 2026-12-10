# Course map

Six phases, 25 chapters, 4 milestones and Robot prep: about **40 hours** of hands-on work. You do
them in this order, one pull request each. Merging one unlocks the next.

| Phase | What it's about | Hours |
|---|---|---|
| 0 | Your own repo | 2 |
| 1 | One real mechanism, done properly: the arm, then the elevator | 12.5 |
| 2 | Command groups | 9 |
| 3 | Swerve | 6 |
| 4 | Where am I, and autonomous | 7 |
| 5 | Production | 3.5 |

Every chapter has the same shape:

- **The pain:** you hit the problem yourself first.
- **The tool:** the thing that solves it, and the only thing you write.
- **The proof:** a graph or log from your own run, explained in your PR.

**Milestones** (M1–M4) are self-tests. They must pass in sim. Running them on the real robot is
optional and earns an "on robot" mark ([robot-side guide](robot-side.md)). **Phoenix Pro** is an
optional chapter for teams with a license. It unlocks next to 1.5 when your `course.yml` says
`pro: true`, and it never blocks you.

The hours are estimates for a focused student. They don't include peer reviews (about 15 minutes
a chapter) or first-time setup (about 1 hour).

## Every chapter

| Phase | Chapter | Hours | The pain → the tool |
|---|---|---|---|
| 0 | [0.1 First PR](chapters/ch0_1.md) | 2 | Rebuilding your basicsim26 roller as the course robot's indexer, you mix in unrelated edits, have to undo a mistake, and get a red CI. → Branches, small commits, revert, PR, review, Spotless, CI; how the robot project is laid out. |
| 1 | [1.1 The device](chapters/ch1_1.md) | 2 | The arm reads in motor rotations, moves the wrong way, and slams into the hard stop pulling 100+ A. → TalonFX config as data: gear ratio, inversion, brake/coast, current limits; status signals, `refreshAll`. |
| 1 | [1.2 Control on the motor](chapters/ch1_2.md) | 2 | A scripted 100 ms main-loop stall: your main-controller PID arm sags and bounces. → Position control, then Motion Magic, on the Talon; kG (cosine), kS, kV. |
| 1 | [1.3 The IO seam and replay](chapters/ch1_3.md) | 2 | A log of the arm misbehaving. You can see the inputs but can't run your code on them. → Interfaces and annotations, each taught where it's first needed; an IO interface, `@AutoLog` inputs, real / sim / replay. |
| 1 | [1.4 Where is zero?](chapters/ch1_4.md) | 2 | Every boot starts at a random position. The arm has a CANcoder; the elevator has nothing. → Remote CANcoder; stall homing with a Debouncer; soft limits only after homing; an opposed follower. |
| 1 | [Phoenix Pro (optional)](chapters/pro.md) | 1 (optional) | For teams with a Phoenix Pro license: is the fused CANcoder and FOC worth it on this arm? → `FusedCANcoder` and FOC, compared with the non-Pro arm on a graph. |
| 1 | [1.5 Characterize and tune](chapters/ch1_5.md) | 1.5 | Guessed gains: the arm overshoots on one move and is too slow on another. → SysId, live tunables. |
| 1 | [1.6 Faults](chapters/ch1_6.md) | 1 | An injected disconnect: the arm just stops, and nothing says why. → A debounced "connected" flag, `Alert`, stopping everything on disable. |
| 1 | [Robot prep](chapters/robot_prep.md) | 0.5 | Before you touch the real robot. → CAN wiring and IDs, Phoenix Tuner, breakers and the PDH, enabling safely. A short quiz. |
| 1 | [**M1: Mechanism self-test**](chapters/m1.md) | 0.5 | Milestone: one self-test command for the arm and the elevator, plus the SysId runs. → Sim: required. On the robot: optional, earns the "on robot" mark. |
| 1 | [1.7 Make the sim match](chapters/ch1_7.md) | 1 | A robot log disagrees with the sim. → Fitting sim parameters from robot SysId data. |
| 2 | [2.1 Composition](chapters/ch2_1.md) | 2 | Scoring takes 5 buttons in the right order with the right timing. → sequence, parallel, deadline, race, `until`, `waitUntil`, `either`, `defer`. |
| 2 | [2.2 Triggers as state](chapters/ch2_2.md) | 1 | A toggle that flips even when the move never finished; a double press that runs twice. → Triggers as state, `debounce`, mode triggers. |
| 2 | [2.3 Game-piece state and tests](chapters/ch2_3.md) | 2 | The piece slips out mid-sequence. Then a later change breaks the fix again. → Enums with data and records, a sensor-driven state machine with timeouts; unit tests on HAL sim. |
| 2 | [2.4 Superstructure](chapters/ch2_4.md) | 2 | The elevator lowers into the stowed arm, and the sim logs the collision. → Named safe states, allowed transitions, interlocks. |
| 2 | [2.5 Shooter](chapters/ch2_5.md) | 1.5 | The second shot falls short because the flywheel hasn't recovered. → Velocity control, a debounced "ready" gate. |
| 2 | [**M2: One-button cycle**](chapters/m2.md) | 0.5 | Milestone: one-button intake, hold, shoot, including interruptions. → Sim: required. On the robot: optional. |
| 3 | [3.1 Driving well](chapters/ch3_1.md) | 2 | Heading drifts while strafing, and forward is backwards on red. → Heading hold, snap-to-angle; all alliance flipping lives here. |
| 3 | [3.2 Driver controls](chapters/ch3_2.md) | 1.5 | A driver session in sim with a real controller: overshoots, no idea whether a piece is loaded, no manual override. → Response curves, slow mode, rumble and LEDs, overrides. |
| 3 | [3.3 Characterize and odometry](chapters/ch3_3.md) | 2 | The basicsim26 ghost is back: it overshoots on a hard launch and comes up short over distance. → Drive and steer SysId, wheel radius, slip current limits. |
| 3 | [**M3: Drive a measured path**](chapters/m3.md) | 0.5 | Milestone: drive a measured path. → Sim: required. On the robot, on carpet: optional. |
| 4 | [4.1 Vision](chapters/ch4_1.md) | 1.5 | Over a full simulated run, odometry drifts. → AprilTags, camera transforms, the pose estimator. |
| 4 | [4.2 Trusting vision](chapters/ch4_2.md) | 1.5 | The pose jumps when a far tag flickers. → Std-dev scaling, rejection rules, logged reasons. |
| 4 | [4.3 Shooting from anywhere](chapters/ch4_3.md) | 1 | Shots from new distances miss. → An interpolating lookup table fitted from logged sim shots. |
| 4 | [4.4 Autonomous](chapters/ch4_4.md) | 1.5 | A timed "drive 2 s, then shoot" auto misses differently every run. → PathPlanner or Choreo, events, chooser, pose reset, a safe default. |
| 4 | [4.5 Auto-align](chapters/ch4_5.md) | 1 | The driver takes 4 s to line up. → Drive-to-pose plus readiness-gated shooting. |
| 4 | [**M4: Two-piece auto**](chapters/m4.md) | 0.5 | Milestone: a two-piece auto with vision on. → Sim: required. On the robot, on the course field: optional. |
| 5 | [5.1 Performance](chapters/ch5_1.md) | 1 | A log with loop overruns at the worst moment. → Loop tracing, removing blocking calls. |
| 5 | [5.2 Find the bug](chapters/ch5_2.md) | 1 | Real bugs from top teams' public code. → Reading other people's code, writing a test that exposes the bug. |
| 5 | [5.3 Event day](chapters/ch5_3.md) | 1 | A mock event: a fix is needed between matches, with 10 minutes and a log. → Pre-match checklist, deploy, pulling logs, reading them fast. |
| 5 | [5.4 Season upgrade](chapters/ch5_4.md) | 0.5 | January: new WPILib and vendordeps, and the build breaks. → Upgrading safely, keeping platform calls behind one seam. |

## What's not in the 40 hours

These are left out on purpose, and may become an advanced track later:

- merging several students' repos into one competition repo;
- high-rate odometry internals, threads, CAN bus load budgets;
- pathfinding and shooting on the move;
- config for more than one robot, CANivore and bus choice, brownout handling.
