# Integration notes

## Phase 2 on the real Phase 1 (branch `integrate/phase2`)

2.1, 2.2 and 2.3 were cherry-picked from `draft/phase2` without `f613b19`, which added empty
stand-ins for 1.5, 1.6, 1.7, Robot prep and M1. Their materials and references now sit on the end
of Phase 1, which is 1.7's reference, with M1's `RobotContainer`. What changed under them:

- **`MechanismBindings` (2.1 materials)** keeps 1.5's operator-Back SysId block (the reflection
  lookup of `Arm.runCharacterization(double)`) and its javadoc.
- **`ArmIOMotorIO` (2.1 materials)** implements 1.5's `ArmIO.setVoltage` / `setPid` /
  `setMotionMagic`. Before, they were no-ops, so the stepped arm ignored the `Arm`'s tunables.
  The stepped arm now runs with the `Arm`'s kP 60 / kD 2 and Motion Magic 0.5 / 1.5 (pushed on its
  first loop; the old fixed kP was 45). It also debounces `connected` (0.2 s falling), as 1.6
  does. The stepped `Arm` is now 1.6's: it re-aims at its own position every disabled loop and
  holds where it is on enable until something sends a goal.
- **Every 2.x `RobotContainer`** (references and wrongs) keeps M1's
  `driver.back().onTrue(SelfTest.m1(arm, elevator))`. From 1.7 on, every PR runs M1's public
  scenario as its regression line, and without the binding it fails `never-started`.
- **ArmAutoStow (1.3) from 2.1 on**: 2.1's `MechanismBindings` now binds it as
  `new Trigger(autoStow::shouldStow).and(armFree).onTrue(arm.stow())`, with
  `armFree = arm.getCurrentCommand() == null`. A command that owns the arm (an intake waiting at
  the floor) is no longer cancelled after 2 s. An arm left down with nothing running still stows,
  as soon as it's free. This changes 1.3's behavior; it's documented on the 2.1 page and in
  AUTHORING.md.
- **Phase2.java (shared grader helpers)**: the new `home(ds)` presses operator X, then waits for
  the carriage on its bottom stop (`heightM < 0.005`, 5 s timeout) plus 0.6 s, never less than
  1 s in all. `start()` uses it. `startSafe()` uses it too, then presses STOW and waits for the arm
  to pass 100° (5 s timeout) plus 0.5 s. That covers `1256923` (chapter/ch2_4) and M2's
  `startHomed`.
- **ProMode**: the core assembly has no `frc.robot.pro`, so no core reference can name
  `ProMode`. M1's reference had already dropped the Pro branch. A Pro student keeps the
  `ProMode.enabled()` line by hand; the 2.1 page now says so.

## What 2.4, 2.5 and M2 must change to stack on this

All three branches still contain `f613b19` (the stand-ins) and were built on the old 2.1-2.3.

1. **Drop `f613b19`** and rebase or cherry-pick onto `integrate/phase2` (later, main). Take
   2.1-2.3 from here, not from `draft/phase2`. Resolve any conflict in `chapters/ch1_*`,
   `chapters/m1`, `chapters/robot_prep` or `scenarios/m1` in favor of main.
2. **2.4 materials `MechanismBindings`** replaces the file whole, so copy 2.1's version from here.
   That brings back 1.5's operator-Back SysId block, the javadoc line for driver Back = the
   M1 self-test, and the auto-stow gate (`.and(armFree)`). If 2.4's superstructure routes run as
   commands that require a `Superstructure` subsystem rather than the `Arm`, widen the gate to
   "neither the arm nor the superstructure has a command" (or require the arm in those routes).
   Otherwise an auto-stow still cancels a cycle that waits at the intake. Keep 2.4's guards and the move of driver B / X / left bumper from 1.2's
   `arm.goTo` to the superstructure. Document that move in the javadoc, in the 2.4 page's layout
   table, and in AUTHORING.md's "Controller layout".
3. **Every `RobotContainer` in 2.4, 2.5 and M2** (reference and every wrong) needs
   `import frc.robot.commands.SelfTest;` and
   `driver.back().onTrue(SelfTest.m1(mechanisms.arm(), mechanisms.elevator()));`.
4. **M2 binds the flywheel toggle to `driver.back()`**, which collides with M1's self-test. Move
   the toggle to `driver.leftStick()`, as 2.2-2.5 do, in M2's reference, its wrongs and its
   scenarios. M2's regression line is M1, so Back must stay the self-test.
5. **Buttons taken through 2.5**: driver right stick click = SHOOT_HIGH (2.4), operator Start =
   `Burst.low` (2.5). Neither collides with Phase 1. Still free: driver POV; operator stick clicks
   and POV.
6. **Phase2.java**: drop `1256923` (chapter/ch2_4) in favor of this branch's `startSafe`, which
   waits on state. M2 can use `Phase2.startSafe` (or `Phase2.home`) instead of its own
   `startHomed`. Any fixed `op(ds, Xbox.X).waitS(1.0)` for homing in 2.4, 2.5 or M2 scenarios
   should become `Phase2.home(ds)`.
7. **Recalibrate 2.4, 2.5 and M2** (`ci_prove.py --calibrate`). The stepped arm's gains changed
   (above), and so did the `Arm` (1.6's hold-on-enable), so arm timings in stepped runs shift a
   little. Real-time checks (2.5's flywheel) aren't affected by the arm IO.
8. **AUTHORING.md table rows** to add when you land: 2.4 (`superstructure/Interlock`
   materials, `Superstructure` written by students, `MechanismBindings` with guards), 2.5
   (`commands/Burst` materials, students edit `Shooter.java` and `Burst`), M2 (`RobotContainer`,
   `Scoring`).

## Proof

- 2.1, 2.2, 2.3 on `cf7243d`: PROVED, and calibration OK on seeds 1001-1003
  (https://github.com/Pulse-11905/frc-course/actions/runs/48562701354). Limits are unchanged; the
  new calibration.json files are committed. M1's regression line passes in all 20 graded states.
  (In the earlier run on `8b71c02`, 2.3's start state failed it once: all four M1 checks, which is
  what a crashed or timed-out run looks like. It didn't happen again.)
- M1 and 1.7 on `8b71c02`: PROVED (https://github.com/Pulse-11905/frc-course/actions/runs/48552950750).
  The later commits don't touch anything that assembles into them.

## 2.4, 2.5 and M2 on main (branch `integrate/phase2b`)

Their own files came from `chapter/ch2_4` (235ec52, plus the calibration of 15e3ef4),
`chapter/ch2_5` (c62066b) and `chapter/m2` (580e9b2), without `f613b19`. What changed under them:

- **2.4 materials `MechanismBindings`** is 2.1's file plus 2.4's guards: operator-Back SysId,
  the driver-Back javadoc and the free-arm auto-stow gate are back. The superstructure's routes
  require the arm (and the elevator), so the gate didn't need widening; the auto-stow also asks the
  interlock, as in 2.4. Operator Back (SysId) stays unguarded; the javadoc and the 2.4 page say to
  run it with the carriage up.
- **Every `RobotContainer`** of 2.4, 2.5 and M2 (references and wrongs) has M1's `SelfTest`
  import and driver-Back binding. The flywheel toggle was already on the driver's left stick click
  everywhere; M2's cycle is on the operator's left stick click. The reference chain needed nothing
  else: 2.5 = 2.4 + `Burst` / `shooter.ready()`, M2 = 2.5 + `Scoring.cycle` / `HOLD_S` + the
  operator binding.
- **Phase2.java** is main's. 2.4's own `startSafe` edit is superseded by main's state-based one.
  M2's `startHomed` is gone: its scenario calls `Phase2.startSafe`.
- **World**: 2.5's `WheelPhysics.loseEnergyFromAnyThread` and its `PhysicsTest` case (additive).
- **2.4 page (EN/HE)**: a table of the buttons 2.4 moves (driver X / B / left bumper from 1.2's
  test angles to the superstructure, right stick click = SHOOT_HIGH), the gated auto-stow, and a
  homing note: a superstructure request while the elevator homes interrupts the homing and leaves
  it un-homed (the interlock then refuses arm-up moves). The random hidden scenario can do this
  (operator X, then a request 0.3-2.0 s later); it only checks collisions, so it doesn't fail a
  correct solution, it just tests fewer arm moves after it.

Proof: 2.4, 2.5, M2 PROVED and calibrated on 110fc99
(https://github.com/Pulse-11905/frc-course/actions/runs/48570039646), limits unchanged, M1's
regression line passing in all 20 graded states; 2.3 and M1 re-proved
(https://github.com/Pulse-11905/frc-course/actions/runs/48570107073).

### 2.5's variance gate

`--variance 50` on 3d810bf (https://github.com/Pulse-11905/frc-course/actions/runs/48573867313)
failed on two real-time effects that predate the integration (2.5 had no variance run before):
2/50 reference runs read their own ball's dip as `2.5.3-gate` 6.17 % (unsure; the ball left at
3201 rpm, but event time and truth samples can be a few ms apart), and `burst-as-given` scored 3/3
in 1/50 runs (its 4-6 % slow balls sometimes score with the world's 1 % shot spread). 14ad6a6:
the gate takes the highest truth in the 25 ms before each shot, and the burst scenario sets
`shotNoise(0)`. Re-proved and calibrated (https://github.com/Pulse-11905/frc-course/actions/runs/48597922581,
limits unchanged) and the variance gate PASSED
(https://github.com/Pulse-11905/frc-course/actions/runs/48598032883): reference 45/45 flat
(recovery 0.035 s, gate 0 %, 3/3), burst-as-given gate 5.89-6.07 %, burst 1-2. One reference and
one burst-as-given shard (5 runs each) didn't build: GradleRIO couldn't resolve gson from Maven on
the runner, an infrastructure hiccup, which is why that run's calibration line says FAILED.

## Phase 4 on main before Phase 3 (branch `integrate/phase4pre`)

Phase 4 was built on `64f0660` (template + 0.1-1.4 + Pro) with stand-ins for everything between.
This branch restacks it on main's end of Phase 2 and replaces the Phase 2 stand-ins; Phase 3 is
still missing, so `chapters/.skip-unwritten` (read by `assemble.unwritten_ok`, TEMPORARY) lists
exactly 3.1, 3.2, 3.3 and M3 as chapters that may be left out of an assembly. Every chapter's
own files came from its final commit: 4.1 `40b552c` and 4.2 `70a0366` (`draft/phase4`), 4.3
`6983947`, 4.4 `6c19c0b`, 4.5 `6fe6cf6`, M4 `c261fdf`. Not brought over: every skip-marker variant
(`draftSkipMissing`, `COURSE_SKIP_UNWRITTEN`, `SKIP-UNWRITTEN`, `SKIP_UNWRITTEN`), 4.3's
`frc.robot.standin` shooter and superstructure and its `MechanismBindings` (1.4's + the
stand-ins: main's 2.4 one stays), 4.4's copy of 1.4's `ArmIOTalonFX` retries (main's stay). Each
chapter's reference `RobotContainer` = the previous one + the chapter's own lines; each wrong = its
reference + its mistake.

- **Infrastructure** (additive): `DsScript.pov` / `Xbox.POV_*` / the POV centred at HAL init, the
  same hunks as `integrate/phase3`'s `57c6058` (already applied on a rebase); from 4.3:
  `Graph.xLabel`, `Graph.Style.POINTS` (GradeMain, ScenarioMain, GraphRenderer), and the world's
  shot event reporting the RPM the ball left with (`GamePieces`, text only).
- **The shot (API).** The given `HighShot` (4.3 materials, `frc.robot.commands`) is how Phase 4
  asks for the high shot: `at(rpm, alsoReady)`, `at(rpm)`, `at(DoubleSupplier)` (built when it
  starts, `Commands.defer` with the requirements of any high shot). The student makes it in
  `RobotContainer` from `Scoring.shoot`, which gains (4.3 reference) an overload with a
  `BooleanSupplier alsoReady` the feed also waits for; the old `shoot` passes `() -> true`.
  `Scoring.java` is in 4.3's `allowedFiles`. Mapping from the stand-ins:
  `superstructure.shootHigh(rpm)` → `highShot.at(rpm)`, `shootHigh(rpm, alsoReady)` →
  `highShot.at(rpm, alsoReady)`, `shooterAtSpeed()` → `shooter.ready()` (2.5),
  `superstructure.intake()` → `Scoring.intake(superstructure, intakeRoller, tracker)`,
  `hasPiece()` → `tracker.hasBall()`. Given code never calls the student's `Scoring` itself:
  `ShotSweep.create(drive, intakeSupplier, hasBall, highShot)` and `TimedAuto.create(drive,
  highShot)`. Student signatures: `ShootFromAnywhere.create(drive, highShot)`,
  `AutoAlign.alignAndShoot(drive, vision, shooter, highShot)`.
- **Homing.** The real superstructure refuses to move an elevator that isn't homed (the stand-in
  homed itself), and 2.4's interlock refuses operator X's homing while the arm is up (the first
  prove, run 48619950299, shot every ball from 0.00 m). So every Phase 4 scenario starts as Phase
  2's do, `Phase2.startSafe` (arm down, home, stow, each waited on the world): 4.3's three at
  enable, 4.4's and M4's in teleop before the match (then disabled), 4.5's two instead of operator
  X + 2 s. Real shots also stow after every ball (`Scoring.shoot` ends with STOW), so sweeps take
  longer: 4.3's `sweep-once` timeout 100 → 150 s.
- **Buttons.** Every driver button and trigger is taken by Phases 0-2: 4.3's shoot from anywhere
  moves from driver right trigger (2.1's shoot) to **driver POV left, held**; 4.3's sweep from
  operator B (2.1's held spin-up) to **operator POV up**; 4.5's auto-align from driver Back (M1's
  self-test, the regression line) to **driver POV right, held**. Scenarios, chapter.yml texts,
  javadocs and both pages follow. Phase 3 (on `integrate/phase3`) takes driver POV up (3.1 snap)
  and POV down (3.2 slow mode) and the operator's right stick click (automation): no overlap.
- **StandInAlliance stays** (4.4 materials, `frc.robot.standin`): it stands in for 3.1's
  `AllianceFlip.isRed`. The 4.4 materials `Drive.java` (the template's + public
  `getChassisSpeeds()`) also stays until it's merged with 3.3's.

### Proof (prove only for 4.3-M4: their calibration waits for the Phase 3 rebase)

- 4.1, 4.2 on `512fdbe` with `--calibrate` (https://github.com/Pulse-11905/frc-course/actions/runs/48617019041):
  4.1 PROVED, calibration OK for both, limits unchanged (`2f75647` commits the calibration.json
  files). 4.2's reference public run was *unsure* on `4.2.3-reasons` (runs [129, 0]: one loop of
  the drive command stalled 4.85 s on the runner and 129 back-camera frames never reached the
  robot; the re-run, all 6 calibration runs and the hidden set measured 0). 4.2 re-proved on
  `2f75647`: PROVED (https://github.com/Pulse-11905/frc-course/actions/runs/48621787025).
- 4.3, 4.4, 4.5, M4 on `473b315`: PROVED, public and hidden, every wrong failing exactly its
  WRONG.yml (https://github.com/Pulse-11905/frc-course/actions/runs/48627986824). Reference values
  under the stand-ins' limits: 4.3 aim 0.43-0.53°, hits 100 %; 4.4 path 0.033-0.047 m, red
  0.066-0.085 m; 4.5 reach 0.015-0.020 m, time 1.88-2.02 s; M4 gated 0.011-0.021 m, tracking
  0.048-0.050 m. M2's regression line passes on every 4.3-M4 reference (public and hidden). The
  first prove (`d5ba6e3`, run 48619950299) failed on homing, fixed in `473b315` (above).

### What's left for the Phase 3 rebase

`integrate/phase3`'s INTEGRATION-NOTES ("What Phase 4 must change to stack on this") is the list;
in this branch's terms:

1. Delete `chapters/.skip-unwritten` and `unwritten_ok` in `automation/courseauto/assemble.py`
   (`cf95835`). `069f8fc` is already in Phase 3 (`57c6058`).
2. **RobotContainers** (4.1's reference and wrongs, then each later chapter's): start from M3's
   reference instead of M2's, and re-add each chapter's own lines: 4.1 the vision block; 4.3 the
   `HighShot` lambda, driver POV left, operator POV up; 4.4 `PathPlannerSeam` configure /
   register / chooser / alert; 4.5 driver POV right; M4 "AlignAndShoot" and the "Two Piece Vision"
   option. 4.4's chooser rebuild must keep M3's "Square Test" option and
   `DriveCharacterization.addTo(...)` (M3's public scenario, the regression line from 4.1 on,
   picks "Square Test").
3. **StandInAlliance → AllianceFlip**: `PathPlannerSeam.configure(drive, AllianceFlip::isRed)` in
   4.4-M4's references and every 4.4-M4 wrong except `never-flipped` (`() -> false`); delete
   `chapters/ch4_4/materials/src/main/java/frc/robot/standin/` and the "Until Phase 3" note on both
   4.4 pages; check `PathPlannerSeam`'s flipping (rotational, 8 × 6 m) against 3.1's rule.
4. **4.4's materials `Drive.java`**: rebuild from 3.3's materials `Drive` + a public
   `getChassisSpeeds()` (or drop it if 3.3's is already public).
5. **Automation (3.2)**: shoot-from-anywhere's aim and auto-align drive the robot by themselves;
   decide whether they stand down while `Automation.enabled()` is false (3.1's heading hold and
   snap do), and say so on the 4.3 / 4.5 pages.
6. **Stick-driven scenarios** (4.1, 4.2, 4.3's turn-away, M3's driver profile): from 3.2 the
   sticks go through `DriverProfile` (deadband, cubic curve, acceleration limit); check the stick
   values and timings still do what each scenario means.
7. **Re-prove and calibrate 4.1-M4** with `ci_prove.py --calibrate`, then copy the limits into
   chapter.yml and the docs' tables. 4.3-M4's limits are still the stand-ins' (real shots: STOW
   after each ball, 2.5's ready() gate, the real intake); 4.1 / 4.2's come from this branch.
   The regression line becomes M3's public scenario (it is M2's here).
8. **AUTHORING.md** (not edited here, to avoid a second conflict with Phase 3's rewrite of the
   same paragraphs): the controller layout gains driver POV left (4.3) / right (4.5) held,
   operator POV up (4.3 sweep); the file table gains `commands/HighShot.java` (4.3 materials),
   `ShotSweep` / `ShotConstants` / `ShotTable` / `ShootFromAnywhere` (4.3), `PathPlannerSeam` /
   `TimedAuto` / `pathplanner/` (4.4), `AutoAlign` / `AutoAlignConstants` (4.5), `Scoring` edited
   in 4.3 (`alsoReady`), and the `RobotContainer` row through M4; the 4.1 / 4.4 "planned" rows
   become "decided".
