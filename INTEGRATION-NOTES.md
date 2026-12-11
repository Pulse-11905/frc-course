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

## 5.1 and 5.2 on main (branch `integrate/phase5a`)

Phase 5 lands before Phases 3 and 4. The files came from `draft/phase5`: 5.1 = 57620a5 + 8b98550
(calibration), 5.2 = 820701f + c37aa8d. Not brought in: 7bd3ab7 / 97be3bf
(`COURSE_SKIP_UNWRITTEN`, `chapters/SKIP-UNWRITTEN`).

- **Temporary skip** (`automation/courseauto/assemble.py`, `TEMP_SKIP_UNWRITTEN`): the states of
  5.1 and later need 3.1-M4, which aren't on main. The set lists exactly 3.1, 3.2, 3.3, M3,
  4.1-4.5, M4; each is left out of a state while its `chapter.yml` is missing (with a warning on
  stderr), a written one is layered in as usual, and the target chapter is never skipped. Nothing
  else changes: any other missing chapter is still an error. So 5.1's states are the end of M2 +
  5.1 today.
- **5.1 on the real shooter**: the stand-in `Flywheel` (+ `FlywheelConstants`,
  `FlywheelSpecTest`) is gone. 5.1's materials replace `Shooter.java` whole with a teammate's
  version of 2.5's reference: the leader's configuration is a field applied in `periodic()` while
  `goalRpm > 0` (hotspot 1, counted by `MotorIOTalonFX.configure()`), and `setGoalRpm(rpm)` is new
  (`spinUp(rpm)` calls it). `PrepareShot(shooter, selector)` spins up for the operator's selected
  shot (`ShotSelector`) at the shot table's speed and reads the table every `execute()` (hotspot 2,
  counted by `ShotTable.load()`). The reference configures once in the constructor, loads the table
  in `PrepareShot`'s constructor (the bindings build it at boot) and traces `Shooter` and
  `PrepareShot`. The four wrongs are the same mistakes on these two files.
- **5.1 materials `MotorIOTalonFX`** is 1.4's (config retries) + the `Course/Perf/ConfigApplies`
  counter and the 15 ms simulated wait in `configure()`.
- **5.1 materials `MechanismBindings`** is 2.4's (operator-Back SysId, interlock guards, free-arm
  auto-stow gate, the javadoc) with one change: operator B (held) runs `PrepareShot` for the
  selected shot instead of 2.1's `shooter.spinUp(HIGH_RPM)`. The robot boots with the high shot
  selected, so B alone still spins up for the high shot. The stand-in's operator left bumper (low
  shot) is gone: left bumper stays the intake roller. M1's `SelfTest` binding lives in the
  student's `RobotContainer`, which 5.1 doesn't touch.
- **5.1 scenario `shoot`**: before each shot it selects it with the operator's triggers
  (`Phase2.select`), then holds B. Graphs read `Shooter/VelocityRpm`. It waits 2 s after enable
  (was 1 s) and holds each shot 2.5-3.5 s (was 1.6-2.4 s).
- **5.1 limit changed: `5.1.3-shot` 1.5 s -> 2 s.** Reference-like runs reach the table's speed
  in 0.41-0.43 s, but on a starved CI runner the first spin-up of a run can start late: the robot
  loop runs ~100 ms for most of a second, the Talon times out its request and its output drops to
  0 V (`Shooter/Leader/AppliedVolts`). Seen at 1.10, 1.11, 1.27 and 1.29 s (the draft's stand-in
  had it too: table-in-initialize 1.25 s). The check guards "move, don't delete" (config-removed
  never spins up), so the limit sits well above that and below the shortest hold. Other limits
  are unchanged (counts exact; 5.1.2-trace >= 2); 5.2's are unchanged.
- **5.1 start state** failed `spotlessCheck` in the first CI run (the materials `PrepareShot`
  javadoc); fixed.
- **5.2** needed nothing but its base comment; its grader parts (`frccourse.grader.tests`,
  `courseTestClasspath` in `course-init.gradle`, `GradeMain`'s system properties,
  `junit-platform-launcher` compileOnly) applied cleanly. `studentTests:` is documented in
  AUTHORING.md.
- **Regression line**: the grader runs the latest *written* milestone before the chapter, so at
  5.1 and 5.2 that is M2's public scenario today (M4 once it lands). At 5.1 it passes in every
  graded state but config-removed (no shooter gains, so M2's cycle can't shoot: a real catch).

### Proof

- 5.1 on 11f2a8e: PROVED and calibrated
  (https://github.com/Pulse-11905/frc-course/actions/runs/48624108841); variance gate, 20 runs
  each, PASSED (https://github.com/Pulse-11905/frc-course/actions/runs/48624121979; 5.1.3-shot
  reference 0.41-1.27 s). Earlier runs on cfd729d (48617023054: start didn't build) and ad92a27
  (48619214682: PROVED, but reference up to 1.11 s) led to the fixes above.
- 5.2 on 9c02a1b: PROVED and calibrated, limits unchanged
  (https://github.com/Pulse-11905/frc-course/actions/runs/48617177881). Its states haven't changed
  since: 5.1's later commits only touch 5.1's materials `PrepareShot` (overwritten by 5.1's
  reference in 5.2's states), 5.1's scenario, chapter.yml and docs.
- Spot check, 2.5 and M2 on dfda75b: PROVED
  (https://github.com/Pulse-11905/frc-course/actions/runs/48618120497).
- `check_docs.py` clean, strict MkDocs build OK, automation tests OK (152, 3 skipped).

### To redo when Phases 3 and 4 land

1. Delete `TEMP_SKIP_UNWRITTEN` and its use in `layers()` (assemble.py), and the "BASE" comments
   at the top of `chapters/ch5_1/chapter.yml` and `chapters/ch5_2/chapter.yml`.
2. Merge 5.1's `MechanismBindings` with the last 3.x-4.x version (done for 3.x on
   `integrate/phase5b`: it is 3.2's + `PrepareShot`; still to do for whatever M4's or 4.3's materials
   add: drive / vision / shooting bindings), and 5.1's materials `Shooter.java` with any 3.x-4.x
   change to the shooter (4.3 "Shooting from anywhere" may touch it). If M4 rebinds the shot
   buttons, move `PrepareShot` onto them and update the 5.1 scenario and pages.
3. If a Phase 3-4 chapter ships its own `MotorIOTalonFX`, carry 5.1's counter and simulated wait
   into the newest copy.
4. Re-prove and recalibrate 5.1 and 5.2 on the end of M4 (`ci_prove.py --chapters 5.1,5.2
   --calibrate`), and check the regression line (M4's public scenario) in their graded states.

## Phase 3 on main (branch `integrate/phase3`)

3.1 and 3.2 came from `draft/phase3` (2b0975a, 536e622, c2e71d4, d1cb536; f2e95bb, a69038f,
230ef66) without `b5e797b` (the draft assembly skip). 3.3 came from `chapter/ch3_3` (final
`1b6e298`) without `chapters/.draft-skip-missing`, its assemble/prove_chapter changes and
`tools/draft_skip_missing.py`. M3 came from `chapter/m3` (final `146b533`), its own files only:
3.3's final versions win over M3's copies. Every overlay file was carried onto the new base with a
3-way merge (overlay against the draft's assembled base and the new one); the RobotContainers were
rewritten by hand, each chapter's reference = the previous reference + the chapter's own change,
each wrong = its reference + its mistake. What changed under them:

- **Infrastructure** (additive): `WpilogData` decodes `struct:ChassisSpeeds` (3.2),
  `GradeMain` runs a check-less helper scenario under courseScenario (3.3),
  `MapleSimDrive.droppedS()` / `Drive/DroppedSeconds` (3.3), and new: `DsScript.pov(port, deg)`,
  `Xbox.POV_*`, the POV centred (-1) at HAL init (the sim's default reads 0 = up).
- **Buttons.** Phases 0-2 take every driver button and trigger, so Phase 3's moved:
  3.1's snap: driver left trigger (2.1's intake) → **driver POV up, held**. 3.2's slow mode:
  driver right trigger held (2.1's shoot) → **driver POV down, on / off** (a held d-pad direction
  can't be combined with the held snap, and 3.2 grades slow mode *while* snapping). 3.2's automation
  switch: operator Back (1.5's SysId) → **operator right stick click**. 3.2's manual arm stays on
  the operator's left stick Y (M2's cycle is the left stick *click*). Scenarios, chapter.yml texts,
  both pages, the javadocs and AUTHORING's layout follow. The 3.1 page says the d-pad shares the
  driver's left thumb with the stick (snap, let go, drive: heading hold keeps the angle).
- **3.2 on Phase 2.** `GamePieceSensor` is gone (it opened a second CANrange on the indexer's ID):
  the LEDs follow 2.2's debounced `hasPiece` trigger, graphed as `Triggers/HasPiece`. The arrival
  rumble already exists (2.2's `Feedback.pieceArrived`), so check `3.2.3-rumble` and the
  `rumble-forever` wrong are dropped, and the pain box / task 3 are about the LEDs. The materials
  `MechanismBindings` is 2.4's plus the `Automation` gate on the auto-stow and
  `DriverCourse.install()`. `Arm` is M2's (1.5 tunables, 1.6 hold-on-enable) plus
  `manual(DoubleSupplier stick, DoublePredicate allowed)`: every manual step asks 2.4's interlock
  (`degrees -> superstructure.checkArm(degrees).isEmpty()`). The overrides scenario starts with
  `Phase2.startSafe` (the auto-stow to 105° needs a homed elevator and the carriage up).
- **3.3**: unchanged apart from the RobotContainers (3.2's + `DriveCharacterization.addTo`). Its
  materials replace the template's `Drive`, `Module`, `ModuleIOTalonFX` (config applies retried
  10 × 0.5 s, CANcoder included) and `RobotSpecTest` (the wheel radius isn't pinned). **For the
  template** (Pulse-11905/robot-template main, not touched here): the same `ModuleIOTalonFX`
  retries belong in the template's file, so students before 3.3 get them too.
- **M3**: RobotContainers = 3.3's + `autoChooser.addOption(SquareTest.NAME, SquareTest.m3(drive))`.
  From 4.1 on, M3's public scenario is every PR's regression line (it picks "Square Test" in the
  "Auto Choices" chooser and enables autonomous).

- **3.2's scenarios, hardened on main**: every scripted button is held 0.3 s, and the overrides
  scenario uses its own `startSafe` that holds driver A / operator X / driver X until the world
  shows the result (Phase2's 0.1 s taps were missed on a loaded runner: the first enabled loops
  stall). `3.2.2-accel` takes the change of the request over 0.2 s (ten loops, sample-and-hold on
  the change-only log, the window's start 5 ms late so it always holds ten changes): with Phase
  2's subsystems ahead of the drive command, one late loop made a two-loop difference read 7.08
  m/s² on the 6 m/s² ramp. Limit unchanged (6.5).

### Proof

- 3.1, 3.2, 3.3, M3 PROVED on public and hidden on `3e24000`
  (https://github.com/Pulse-11905/frc-course/actions/runs/48618268353); 3.3 and M3 calibration OK
  there (3.3 showed no starvation 'unsure' in this run: slip 0.009 m/s, ghost 0.04 m against
  limits 0.15 / 0.12).
- 3.1 re-proved and calibration OK on `361267e`
  (https://github.com/Pulse-11905/frc-course/actions/runs/48628699969). On the first run one of
  six reference blue runs was 'unsure' (the known maple-sim flake in 3.1's chapter.yml: the code
  asked for 2.67 m/s and the simulated drive didn't move for one push after the re-enable).
- 3.2 re-proved and calibration OK on `e623cb9`
  (https://github.com/Pulse-11905/frc-course/actions/runs/48632325642).
- Spot check on `3e24000`: M2 and 2.5 PROVED
  (https://github.com/Pulse-11905/frc-course/actions/runs/48618287674).
- No limit changed. `tools/check_docs.py` clean, `mkdocs build --strict` passes, the automation
  unit tests pass (152, 3 skipped).

## What Phase 4 must change to stack on this

Phase 4 is on `chapter/ch4_3`, `chapter/ch4_4`, `chapter/ch4_5`, `chapter/m4` and
`draft/phase4` (all from `64f0660`, with stand-ins and skip markers), and partly restacked on main's
end of Phase 2 in `integrate/phase4pre` (4.1, 4.2, 4.3 so far, with `chapters/.skip-unwritten`
listing 3.1, 3.2, 3.3, M3).

1. **Drop the markers.** Delete `chapters/.skip-unwritten` and the TEMPORARY `unwritten_ok` in
   `automation/courseauto/assemble.py` (`cf95835`), and any `SKIP_UNWRITTEN` / `draftSkipMissing` /
   `.draft-skip-missing` variant on the chapter branches. `069f8fc` (DsScript.pov) is the same
   hunks as this branch's `57c6058`: on a rebase it's already applied.
2. **Every Phase 4 RobotContainer** (reference and every wrong) starts from M3's reference
   RobotContainer, not M2's: 3.1's snap (driver POV up) and `AllianceFlip` Start reset, 3.2's slow
   mode (the `slow` field, `driver.povDown()`, the `slowMode` trigger passed to both drive
   commands; `DriveCommands.joystickDrive` now takes 5 arguments and `snapToNearest` 4), the
   `Leds` field and its three bindings, `operator.rightStick()` = `Automation.toggle`, the manual
   arm on the operator's left stick Y, 3.3's `DriveCharacterization.addTo(autoChooser, drive)` and
   M3's "Square Test" option. Keep `driver.back()` = `SelfTest.m1(...)` (M1) and every Phase 2
   binding. 4.4/M4's chooser rebuild ("Do nothing" + PathPlanner autos) must keep the Square Test
   option and DriveCharacterization's entries: the regression line (M3) picks "Square Test".
3. **Buttons left**: driver POV left / right (phase4pre gives 4.3's shoot-from-anywhere driver POV
   left; 4.5's auto-align can take driver POV right instead of driver Back, which is M1's), operator
   POV (phase4pre: 4.3's sweep on operator POV up), operator right stick axes. Driver right trigger
   is 2.1's shoot, operator B is 2.1's spin-up: the chapter branches' `driver.rightTrigger()`
   (4.3-M4), `operator.b()` (4.3 sweep) and `driver.back()` (4.5) all collide.
4. **4.3's `StandInSuperstructure` / `StandInShooter`**: drop them (phase4pre already did) and use
   the student's `Superstructure` and Phase 2's `Shooter` / `MechanismBindings`. If 4.3's materials
   replace `MechanismBindings`, start from 3.2's (2.4's guards + the `Automation` gate +
   `DriverCourse.install()`).
5. **4.4's `StandInAlliance`**: replace with 3.1's `frc.robot.util.AllianceFlip` (`isRed()`, read
   every call). `AutoBuilder.configure(..., AllianceFlip::isRed, ...)`, and set
   `FlippingUtil.symmetryType = FlippingUtil.FieldSymmetry.kRotational` with 8.0 × 6.0 m: 3.1's
   convention is (x, y, θ) → (8 − x, 6 − y, θ + 180°).
6. **4.4's materials `Drive`** replaces the file whole: rebuild it from 3.3's materials `Drive`
   (keeps `runSteerCharacterization`, `getSteerFFCharacterizationVelocity`) plus `AutoBuilder`,
   `PP_CONFIG` and a non-private `getChassisSpeeds()`. `PP_CONFIG` reads `TunerConstants`, which is
   the student's characterized file from 3.3 (wheel radius 0.0521 m, the measured gains and slip
   current), not the template's nominal one; no Phase 4 overlay should carry a `TunerConstants`.
7. **Any Phase 4 overlay of `Arm.java`** keeps 3.2's `manual(stick, allowed)`; of
   `DriveCommands.java`, 3.1/3.2's (heading hold, snap, the driver profile, the automation switch).
   A new automatic feature (auto-align, shoot-from-anywhere's heading control) should stand down
   while `Automation.enabled()` is false, like 3.1's heading hold and snap.
8. **Stick-driven scenarios change speed.** From 3.2 the sticks go through `DriverProfile`
   (deadband 0.1, exponent 3, 6 m/s² acceleration limit): a 0.5 stick now asks for ~9 % of top
   speed, not the template's 25 %. Phase 4 scenarios that drive with sticks (4.1, 4.2, 4.3 use
   `ds.axis(Xbox.DRIVER, ...)`) need their stick values or timings checked.
9. **Re-prove and recalibrate 4.1-M4** (`ci_prove.py --calibrate`): the drive has characterized
   gains (3.3), the request curve and acceleration limit (3.2), and the JVM runs the CANdle too. The
   regression line becomes M3 (a real-time drive run) instead of M2.
10. **AUTHORING.md**: the Phase 4 rows and the controller layout continue from this branch's
   (driver POV up / down and the operator's right stick click are taken).

## 5.3 and 5.4 on main (branch `integrate/phase5b`)

Pre-integrated before Phase 4, on main's end of M3 (main was merged in at `c0d03db`) + 5.1 + 5.2,
with 4.1-M4 left out by the same `TEMP_SKIP_UNWRITTEN` (no change to it: 5.3 and 5.4 sit after
5.2). 5.3 came from `chapter/ch5_3` (final `4e954e7`), 5.4 from `chapter/ch5_4` (final `770e455`),
their own files and tools only; not brought in: `chapters/DRAFT-BASE`, `chapters/SKIP-UNWRITTEN`,
`COURSE_SKIP_UNWRITTEN`, `tools/draft_base.py` and their assemble.py hunks. What changed under
them:

- **Tooling (additive).** `tools/prove_event.py` (new) and its call in `tools/prove_chapter.py` for
  a chapter with `event:` (5.3's `329e0a7`, cherry-picked once); `World.Builder.sensorDeadAtBoot`
  (from the phase-5 snapshot, with `f045938`'s comment; world/README.md lists it);
  `tools/upgrade_kit.py` (new); `prove_chapter.py` reads chapter.yml `startPasses: <reason>` and
  reports an all-green start instead of a mismatch (5.4's dry-run kit). AUTHORING.md lists `seam`
  and `startPasses`. Grader: `ch3_2.Scenarios.startSafe` is public (one word), so 5.3 and 5.4 use
  3.2's hardened safe start (buttons held until the world shows the result).
- **5.1 on Phase 3.** 5.1's materials `MechanismBindings` replaced 3.2's file whole, so every state
  from 5.1 on had lost 3.2's `Automation` gate on the auto-stow and `DriverCourse.install()`. It is
  now 3.2's + 5.1's `PrepareShot` on operator B (and its javadoc paragraph).
- **5.3 reference / wrongs `RobotContainer`** = M3's + a `doNothing` field + `new
  PreMatchCheck(arm, mechanisms.elevator(), () -> autoChooser.get() != doNothing)`. The draft's
  "Arm check" stand-in auto is gone: M3's chooser already offers real routines (3.3's
  characterization runs, "Square Test"). The scenarios select the chooser's first option that isn't
  "Do nothing" (read from `/SmartDashboard/Auto Choices/options`), once at boot and again after
  the pits, so no auto name is hard-coded.
- **5.3 event fixes on main's files.** `dead-arm-sensor` = 1.6's `ArmIOTalonFX` (config retries
  through `PhoenixUtil.tryUntilOk`, `CanBus` status, the SysId voltage path, tunable kP / Motion
  Magic) with the rotor-sensor workaround and `setPosition(HARD_STOP_MAX_DEG)` at boot;
  `wrong-can-id` = 1.4's `ElevatorConstants` with `LEADER_ID = 33`.
- **5.3 scenarios after 2.4.** The draft homed with operator X with the arm up (boot 112°): 2.4's
  interlock refuses that. Both scenarios now use the safe start (arm down, home, the
  superstructure's STOW). Operator and match presses are held 0.3 s.
- **5.3's event failures fail both match checks** (chapter.yml `fails`), because the interlock
  couples the mechanisms: a frozen arm reading ("up") refuses the homing, so the elevator never
  moves; an elevator reading stuck at 0 m ("low") refuses the arm's stow. New patterns
  `not-homed` (5.3.2-elevator) and `stow-refused` (5.3.2-arm) put the interlock's
  `Superstructure/RefusedReason` in the note; the page's task 2 tells students to check that reason
  against the truth. The fix is still one file each.
- **5.4's stand-in indexer is gone** (2.1's given indexer is on `MotorIO`). With the dry-run kit
  the reference is the applied kit (its vendordeps, the same files as the template's) and the start
  passes every check (`startPasses`). `seam:` lists Phase 2-3's given files explicitly:
  `indexer/PieceSensorIO.java`, `arm/ArmIOMotorIO.java` (both also match `*IO*`) and
  `leds/Leds.java` (3.2's CANdle wrapper, outside the IO layer: the page says the course counts it
  as part of the seam). On the assembled 5.4 reference every vendor-API import is inside the seam.
- **5.4's wrongs on main's files.** `lost-motion-magic` = 1.6's `ArmIOTalonFX` with
  `setMotionMagic` commented out (the `Arm`'s tunables push the limits there since 1.5);
  `seam-leak` = 3.2's `Arm` (with `manual(...)`) plus its own `TalonFX`; `hand-edited-vendordep`
  unchanged.
- **5.4's same-scenario checks.** 1.3's `moves` and 1.4's `homing` can't run unchanged after 2.4
  (1.2's test-angle buttons are the superstructure's, and the interlock refuses homing with the arm
  up and a stow over a low carriage). 5.4 now has its own `moves` (the safe start, then deploy /
  stow in turn, 4 public / 4-6 hidden) and `homing` (1.4's script with the arm booted down, on its
  stop in public, below 25° hidden, and the carriage at 0.21 m / anywhere; driver A first, a
  no-op deploy, because 2.4's `Superstructure` judges by the arm's last goal too, which is the
  boot goal, stowed, until an arm move is asked), graded by 1.3.2-sim and 1.4.4-home unchanged. 5.1's `shoot` is reused as is; 5.4.1-shot's limit is 5.1.3-shot's
  2.0 s and its graph `Shooter/VelocityRpm`.
- **Docs (EN/HE)**: 5.3's chooser line, the safe start and `Superstructure/RefusedReason`; 5.4's
  seam paragraph (Leds), the checks table and "Prove nothing changed".
- **calibration.json** of 5.3 and 5.4 are the drafts' (draft base); not redone here.

### Proof

All on GitHub, prove only (`--hidden`), no calibration (it waits for the Phase 4 rebase):

- **5.3 on `1922c1a`: PROVED, event mode included**
  (https://github.com/Pulse-11905/frc-course/actions/runs/48641811971). Reference 5.3.2-elevator
  0.00014-0.00015 m, 5.3.2-arm 0.77-0.94° (limits 0.02 m / 3.0°), alerts / quiet 0; each wrong
  fails exactly its check; each event failure fails exactly [5.3.2-arm, 5.3.2-elevator] on public
  and hidden (dead-arm-sensor: 0.6 m `not-homed`, 113° `stow-refused`; wrong-can-id: 0.06 m
  `reads-wrong-motor`, 109° `stow-refused`), and the reference + its event fix passes everything.
  Earlier runs: `1e809d3` on the end of M2 (48635345522) and `26dfb57` on the end of M3
  (48636986355, the 5.3 job): the same except the dead-arm-sensor fix, which failed
  `spotlessCheck` (a 101-column comment), fixed in `1922c1a`.
- **5.4 on `04e32f9`: PROVED**
  (https://github.com/Pulse-11905/frc-course/actions/runs/48643084374). Start all green, reported
  through `startPasses`; reference 5.4.1-arm 0.79-0.80° (limit 1.0°: less margin than the draft's
  0.28° on 1.2's five targets, since every move is now a full deploy or stow; look at it in the
  calibration), elevator 0.00014 m, shot 0.42 s (limit 2.0 s); hand-edited-vendordep,
  lost-motion-magic (116.8°) and seam-leak fail exactly their checks. The earlier run on `26dfb57`
  (48636986355) failed 5.4.1-elevator everywhere (0.6 m: homing refused, fixed in `04e32f9`).
- **Spot check, 5.1 on `26dfb57`** (end of M3, 5.1's MechanismBindings now 3.2's + PrepareShot):
  PROVED (https://github.com/Pulse-11905/frc-course/actions/runs/48636986355; that run's verdict
  is NOT ALL PROVED because of its 5.3 and 5.4 jobs, above). Reference 5.1.3-shot 0.43 s. 5.2 isn't
  touched by anything here. The regression line (M3's public scenario now) isn't in
  prove_chapter's output; not inspected.
- `tools/check_docs.py` clean; automation unit tests OK (152, 3 skipped).

### Left for when 4.4 / 4.5 (and the rest of Phase 4) land

1. Rebase this onto Phase 4 (`TEMP_SKIP_UNWRITTEN` then goes, as in "5.1 and 5.2 on main").
2. **5.3's RobotContainers** (reference and the three wrongs): take 4.4/4.5/M4's RobotContainer and
   add the `doNothing` field (or 4.4's own "do nothing" command) and the `PreMatchCheck` line. 4.4's
   do-nothing option must keep the name "Do nothing" (the scenarios select it by name), and the
   chooser must offer at least one other routine.
3. **5.3's page**: "Your chooser already has routines to pick" then names 4.4's autos; re-read task
   2's interlock paragraph against 4.5 (auto-align may add its own refusals or automation).
4. **5.4 `seam:`**: add any given Phase 4 file that owns a vendor device outside a `*IO*` name (4.1's
   vision: `VisionIOPhotonVision` is matched by `*IO*`; check for PhotonLib imports in 4.x
   materials, e.g. a camera sim or a `PhotonUtils` helper).
5. **5.4 wrongs**: if a Phase 4 overlay changes `Arm.java` or `ArmIOTalonFX.java`, rebuild
   `seam-leak` / `lost-motion-magic` on the newest copy (and 5.3's `dead-arm-sensor` fix on the
   newest `ArmIOTalonFX`; `wrong-can-id` on the newest `ElevatorConstants`).
6. Re-prove **and recalibrate** 5.1, 5.2, 5.3, 5.4 on the end of M4 (`ci_prove.py --chapters
   5.1,5.2,5.3,5.4 --calibrate`); the regression line becomes M4's public scenario. Drop the "BASE"
   comments in the four chapter.yml files.

### 5.4's kit: what the WPILib 2027 (2027 → 2028) rewrite needs

The active kit (`chapters/ch5_4/materials/upgrade/`) stays a dry run (from = to = the template
the course runs on; checked: its vendordeps are byte-identical to robot-template `main` d880705).
The course moves to WPILib 2027 soon and has no students yet, so the first real kit is the one a
2027 student meets next season: 2027 → 2028. When the course is ported:

1. **Port first, then make the kit.** The kit's `to` must be the stack the grader runs on (the
   same-scenario checks load the world into the student's robot). After the 2027 port, the active
   kit is again a dry run (2027 → 2027) until 2028 releases; then rehearse and make
   `tools/upgrade_kit.py make --from <2027 template> --to <2028 template> --changes
   chapters/ch5_4/kits/2028/CHANGES.md` (kits/README.md).
2. **`kits/2027/`** (the 2026 → 2027 rehearsal on the draft base) is history, not a kit to ship:
   its findings feed the port (wt/port2027), not students. Its CHANGES.md rows about
   `indexer/Indexer.java` (0.1's raw TalonFX) no longer hold: 2.1's given indexer is on `MotorIO`;
   the one vendor-device file outside the IO layer is now 3.2's `Leds` (Phoenix 6's CANdle API), so
   a Phoenix change hits it. Rehearse on the real start (a student repo at the end of 5.3 on the
   full course, Phases 0-4), not the draft base.
3. **The reference and `startPasses`.** With a real kit: the reference = the applied kit (vendordeps,
   `upgrade/files/` build files, `.wpilib` projectYear) + the API fixes from the rehearsal, inside
   the seam; drop `startPasses` (the assembled start then fails 5.4.1-versions). Consider letting
   `upgrade_kit.py make` also write `reference/vendordeps/` so the two can't drift.
4. **The same-scenario checks** (5.4's own `moves` / `homing`, 5.1's `shoot`) are written against
   the course robot's buttons and the 2.4 interlock; after the port check they still drive the
   ported robot (2027 renumbers Xbox buttons 0-based; the grader's `Xbox` constants must follow).
5. **Recalibrate** 5.4 on the new stack; update the 5.4 page's "no version changes" wording only via
   the generated KIT.md (the page names no version).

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

### On Phase 3 and Phase 5 (main at `bdaf84f`)

main was merged in twice (`b329243`: Phases 1-3, 5.1, 5.2; `0e06d41`: playtest fixes, 5.3, 5.4).
What changed for Phase 4, item by item from the list this section used to hold (and Phase 3's
"What Phase 4 must change to stack on this"):

1. **One skip mechanism, then none.** `chapters/.skip-unwritten` / `unwritten_ok` went with the
   first merge (main's assemble.py won); `TEMP_SKIP_UNWRITTEN` is gone too (`b73f4fb`): every
   chapter through 5.4 is written, so a missing chapter is an error again. `069f8fc` (d-pad) was the same hunks as main's `57c6058`.
2. **RobotContainers from M3's reference** (`cf69700`): every Phase 4 reference and wrong = M3's +
   each chapter's own lines (built by one script, so each wrong is still its reference + its
   mistake). 4.4's chooser adds "Do nothing" (the `doNothing` field), "Two Piece", "Timed" (and M4
   "Two Piece Vision"), then 3.3's characterization entries and M3's "Square Test".
3. **AllianceFlip**: `PathPlannerSeam.configure(drive, AllianceFlip::isRed)` (never-flipped keeps
   `() -> false`); `StandInAlliance` and the pages' "Until Phase 3" note are deleted.
   PathPlannerSeam's rotational flip on 8 × 6 m is 3.1's rule.
4. **4.4's materials `Drive`** = 3.3's materials `Drive` with `getChassisSpeeds()` public.
5. **Automation** (`d654058`): 4.3's aim and 4.5's auto-align end at once while
   `Automation.enabled()` is false (`.onlyIf(Automation::enabled)`, like 3.1's snap), in the
   references and wrongs; the stubs and both pages of each say so.
6. **Sticks** (`ed8e968`): `PoseChecks.stick(templateStick)` converts the scripted sticks of 4.1,
   4.2 and 4.3's turn-away so they ask 3.2's cubic profile for the template's (squared) speeds;
   `PoseChecks.blue(ds)` sets blue at the start of 4.1-4.3 (3.1's drive and alliance helper flip
   on red; 4.4 / M4 already set it). Every Phase 4 scenario's safe start is 3.2's hardened
   `startSafe` (`8f868e1`; buttons held until the world shows the result).
7. **Calibration**: one run on main's end of M3 (`97c78e4`, https://github.com/Pulse-11905/frc-course/actions/runs/48636777571):
   4.1-4.5, 5.1 and 5.2 calibration OK with the current limits; M4's failed on M4.1-scored (one of
   7 reference runs scored neither ball, unsure and re-run 0; switching to 3.2's hardened safe
   start afterwards is the likely fix). Not committed: calibration now happens only on the 2027 port.
8. **AUTHORING.md** (`c622265`): the controller layout through 4.5, the Phase 4 file rows, the
   `RobotContainer` row through M4, Scoring's `alsoReady`, 4.4's Drive.

Phase 5 after Phase 4 (main's "Left for when 4.4 / 4.5 land"):

- **5.1**: its `MechanismBindings` is 3.2's + `PrepareShot` (main's fix and this branch's
  `97c78e4` are the same file); no 3.x-4.x chapter changes `Shooter.java`. Note for authors: 4.3's
  `subsystems/shooter/ShotTable` (distance → RPM, student-written) and 5.1's `util/ShotTable`
  (the deploy table of the two shots) share a class name in different packages.
- **5.3** (`79361bf`): reference and wrongs' `RobotContainer` = M4's + the `PreMatchCheck` line
  (4.4's `doNothing` field is the "Do nothing" option it compares against); the page names 4.4's
  and M4's autos, and task 2 says 4.3's shot and 4.5's auto-align stop at the same refusal.
- **5.4** (`faf38d2`): `seam:` lists 4.1's `VisionIOPhotonVision` (the only Phase 4 file with a
  vendor hardware import; also `*IO*`) and 4.4's `PathPlannerSeam`; the page says so. Phase 4
  changes no `Arm`, `ArmIOTalonFX` or `ElevatorConstants`, so 5.3's and 5.4's wrongs stand.
- BASE comments of 5.1-5.3 updated (`4b47c34`, `79361bf`).

### Proof on main's end of M3 + 5.x

- `6ef977e` (run 48649540870): 4.2-M4, 5.1, 5.2, 5.4 PROVED; 4.1 (arrival-time 0.088 m, unsure,
  against 0.08) and 5.3's event mode (wrong-can-id fix: 'arm down:timeout' in a stalled safe start)
  not. `8f59db6`: 4.1.3-timestamp 0.05 m, 3.2's safe start waits 6 / 8 / 8 s.
- `8f59db6` (run 48658692073): 4.2-M4 and 5.1-5.4 PROVED (5.3's event mode included); M3's
  regression line passes on every 4.2-M4 reference and M4's on every 5.1, 5.2, 5.4 reference
  (public and hidden). 4.1 not: back-camera-forward's drift 0.050 m under 0.08 (`0952c1e`: drift
  0.035 m, arrival-time fails it too).
- `c6be631` (run 48673386833): 4.1–4.5 and M4 **ALL PROVED AND CALIBRATED** (limits unchanged,
  all calibration checks OK).
- `c6be631` (run 48673407221): 5.1–5.4 on top of Phase 4 **ALL PROVED** (including 5.3 event mode).
- Merged `main` (`14b4a68`, cispeed + steppedlogic + studentfb + docs fix) cleanly with 0 conflicts.
