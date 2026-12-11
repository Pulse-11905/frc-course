# Porting to WPILib 2027 (Systemcore)

The course was built on the 2026 stack and ported to the newest WPILib 2027 pre-release on
2026-12-10. This page is the record (versions, what changed, what doesn't work yet) and the
**mechanical checklist for porting a chapter** (§4). DESIGN.md §0 points here.

## 1. Versions

There is **no WPILib 2027 beta yet**: the newest allwpilib release is `v2027.0.0-alpha-8`
(2026-10-30; checked with `gh api repos/wpilibsuite/allwpilib/releases` and the tags). Every
library below is the version the [SystemCoreTesting compatibility
table](https://github.com/wpilibsuite/SystemCoreTesting/#third-party-library-compatibility-by-wpilib-version)
lists for "WPILib v2027.0.0-alpha-7/8".

| | 2026 (before) | 2027 (now) | where it comes from |
|---|---|---|---|
| WPILib | 2026.2.1 | **2027.0.0-alpha-8** | installer → `C:\Users\Public\wpilib\2027_alpha7` (alpha-8 installs into the `2027_alpha7` year folder) |
| GradleRIO | `edu.wpi.first.GradleRIO` 2026.2.1 | **`org.wpilib.GradleRIO` 2027.0.0-alpha-8** | Gradle plugin portal / the install's `maven/` |
| Gradle | 8.11 | **9.4.1** | the alpha-8 project template's wrapper (vscode-wpilib `v2027.0.0-alpha-8`) |
| Java | 17 (Temurin 17.0.21) | **25** (the installer's JDK: Temurin 25.0.4.1, `C:\Users\Public\wpilib\2027_alpha7\jdk`) | WPILib 2027 requires Java 25 |
| Commands | `WPILibNewCommands.json` (`edu.wpi.first.wpilibj2`) | **`CommandsV2.json`** (`org.wpilib.command2`, a vendordep now; v3 is the other choice, mutually exclusive) | the install's `vendordeps/` (= allwpilib `commandsv2/CommandsV2.json`) |
| CTRE Phoenix 6 | 26.3.1 | **26.70.0-alpha-2** | vendor-json-repo `2027_alpha7/Phoenix6-26.70.0-alpha-2.json` (maven.ctr-electronics.com) |
| AdvantageKit | 26.0.2 | **27.0.0-alpha-7** | vendor-json-repo `2027_alpha7/AdvantageKit-27.0.0-alpha-7.json` |
| PhotonLib | v2026.3.4 | **dev-v2027.0.0-alpha-2-90-g36248706** (the table: "latest dev release") | PhotonVision's `Dev` release `photonlib-*.json`; Maven `internal` + `snapshots` repos |
| PathPlannerLib | 2026.1.2 | **2027.0.0-alpha-4.1** (not used by a built chapter yet; for 4.4) | vendor-json-repo `2027_alpha7/PathplannerLib-2027.0.0-alpha-4.1.json` |
| maple-sim | 0.4.0-beta | **built from source** for alpha-8 (no 2027 release), packed into `frccourse:world` | §3 |
| dyn4j | 5.0.2 | 5.0.2 | Maven Central |
| ASM (grader agent) | 9.7 | 9.9 (reads Java 25 class files) | Maven Central |

The template no longer has a `maple-sim.json` vendordep (the world jar carries maple-sim).

## 2. What changed, for a chapter author

The bulk is renames, and **`tools/port2027.py` does them** (§4). What it can't do is listed
here; the compiler finds most of it, but some changes compile silently.

### Silent (compile fine, behave differently)
* **Clocks are nanoseconds.** `RobotController.getFPGATime()` (µs) is gone; `getTime()` and
  `getMonotonicTime()` return **ns**; `Logger.getTimestamp()` (AdvantageKit 27) is ns; PhotonLib's
  `captureTimestampNanos`/`publishTimestampNanos` and `PhotonCameraSim` entry times are ns;
  `DataLogRecord.getTimestamp()` is ns (the WPILOG file still stores µs). AdvantageKit 27 writes
  `/Timestamp` in ns and **refuses to replay a 2026 (µs) log** ("incompatible timestamp unit"):
  regenerate given logs (1.3's with `tools/make_replay_log.py`). The course keeps **µs
  internally** (world truth, marks, `WpilogData`): the port tool rewrites `getFPGATime()` to
  `(RobotController.getMonotonicTime() / 1000)`, and `WpilogData` divides record times by 1000.
* **Xbox buttons and axes are renumbered, 0-based.** 2026: A 1, B 2, X 3, Y 4, LB 5, RB 6, Back
  7, Start 8; axes LX 0, LY 1, LT 2, RT 3, RX 4, RY 5. 2027 (`XboxController.Button/Axis`): A 0,
  B 1, X 2, Y 3, View(Back) 4, Xbox 5, Menu(Start) 6, LS 7, RS 8, LB 9, RB 10; axes LX 0, LY 1,
  RX 2, RY 3, LT 4, RT 5. Scenarios use `frccourse.grader.api.Xbox` constants (updated), so a
  scenario that only uses those needs nothing. `CommandXboxController.start()`/`back()` are
  `menu()`/`view()`. **Button bitmasks too:** a log's `DriverStation/Joystick<n>/ButtonValues`
  (AdvantageKit 27 logs the HAL's mask) has button i in **bit i** (2026: button n in bit n−1). Grader
  code that reads it uses `1L << Xbox.LEFT_STICK` (M2's robot-log reader).
* **Gamepads apply a 0.1 stick deadband by default.** The template's `RobotContainer` sets the
  driver's four stick deadbands to 0 (DriveCommands applies the course's own). Every chapter's
  `RobotContainer` overlay must keep those four lines.
* `Rotation2d.getDegrees()/getRadians()/getRotations()` return a **wrapped** angle. Use a double
  or a `Measure` for anything that turns past ±180°.
* `Translation2d.getAngle()` returns `Optional<Rotation2d>` (compile error, but the fix is a
  choice: `.orElse(Rotation2d.ZERO)` is what 2026 returned for a zero vector).
* **Phoenix 6 26.70's TalonFX sim models FOC and non-FOC requests with different motors.** 26.x
  used the Kraken X60 *FOC* winding for every request (spike pitfall 3), so the world did too.
  On 26.70, a non-FOC request is modelled with the non-FOC Kraken: with the world still on FOC
  constants, 1.1's arm at a 40 A stator limit read 43 A on the Talon but 55 A in the world's truth
  (ratio 1.3 = the two windings' resistance ratio). The world now follows each Talon's control
  mode (`MotorPort.foc()`: a mode ending in `FOC`) and picks the matching constants
  (`Motor.krakenX60()` has both); the drive world uses the non-FOC Kraken (`DriveTruth.motor()`),
  because the given swerve runs FOC off. Checks on currents and drive constants shift with it
  (§5).
  **Anything derived from the motor's constants follows too**: a gain worked out from the motor
  (1.2's kG 0.18 → 0.24 V, 1.5's as-built kG 0.317 → 0.413 V: ×1.32 on resistance; kV a little
  lower: 100 rps free speed instead of 96.7), and grader code that computes a feedforward or
  replays the physics for a core (non-FOC) request must use `Motor.krakenX60(false)` and its
  `resistance()`/`kv()`/`kt()` (1.5's `ArmFeedforward`, 1.7's replay). The public
  `resistanceOhms`/`ktNmPerAmp`/`kvRadPerSecPerVolt` fields are the **FOC** set. Docs quote the
  non-FOC numbers (7.09 N·m, 366 A, 6000 rpm: the robot page's).
* **Log record times are nanoseconds.** `DataLogRecord.getTimestamp()` returns ns on 2027;
  `WpilogData` divides every record time by 1000 (the course works in µs). Any new reader of
  record times must too: main's `Text`/`TextArray` readers (SysId states, alerts) didn't, and
  every text-based check saw its events ~1e8 s late (1.5.2-sysid read 0 tests on a working
  routine). `grep -n getTimestamp grader/src` after a merge.
* **The paused sim clock starts at the OS's steady clock** (any nanosecond; 2026 started at 0).
  With µs truncation everywhere, every stepped run had a different sub-µs phase, and stepped
  checks stopped being deterministic (2.3.3-safe read 0.10 or 0.12 s for one seed, M2.1-drop
  failed once). `ScenarioMain` now steps the clock to the next whole second
  (`SimulatorJNI.stepTimingAsync(ns)`) before its usual 1 s. Any other harness that pauses sim
  time (a student's JUnit `SimTime` doesn't compare absolute times) should do the same.
* **POV (d-pad) is a direction bitmask** (`POVDirection`: UP 1, RIGHT 2, DOWN 4, LEFT 8, CENTER 0),
  not an angle. Scenarios keep degrees (`Xbox.POV_*`); `RobotProgram.setPov` maps them.
* **AdvantageKit 27's `LoggedNetworkChooser`** publishes at `/<key>/` (`/Auto Choices/options`,
  `selected/tune` for a dashboard's pick, `selected/value` for the robot's), not
  `/SmartDashboard/<key>/`: scenarios that pick an auto use `frccourse.grader.api.AutoChooser`.
* **WPILib's importer renames `ChassisSpeeds` inside strings too**, log keys included: the
  template still logs `SwerveChassisSpeeds/Setpoints` and `/Measured`. port2027 restores that key
  (3.2's grader had looked for `SwerveChassisVelocities/Setpoints` and found nothing).
* **`MathUtil.interpolate(a, b, t)` clamped t to [0, 1]; 2027's `MathUtil.lerp` extrapolates.**
  Port it as `MathUtil.lerp(a, b, Math.clamp(t, 0.0, 1.0))` (5.2's TurnLimit).
* `Rotation2d` wrapping changes what a "long way round" heading controller does: it still
  arrives, so 3.1's `long-way` wrong fails only `3.1.3-short` on 2027.
* `TalonFX`/`CANcoder`/`Pigeon2` have no bus-less constructor: `new TalonFX(id, new CANBus())`.
  The world's devices and the robot's must be on the **same** bus object kind: everything uses
  the default `new CANBus()` (the template's `TunerConstants.kCANBus` too; 2026's `"rio"` name is
  gone with the roboRIO).

### What to expect
On a real end-of-5.3 student repo (the 2026 → 2027 rehearsal, `kits/2027/REHEARSAL.md` in commit `6c30bc1`, on
`chapter/ch5_4`) the package moves alone break 30 of 48 Java files; after `tools/port2027.py`
the first build stops at about 9 errors in 3 files, all from the "By hand" list below.

### Renames the port tool does
Packages `edu.wpi.first.*` → `org.wpilib.*` (WPILib's own importer list), `wpilibj2.command` →
`command2`, `*Init()` → same in alpha-8 except `testInit` → `utilityInit` (Test mode is "Utility"),
`DriverStation.isEnabled()` etc. → `RobotState.*`, alliance/match → `MatchState`, `ChassisSpeeds`
→ `ChassisVelocities` (`vxMetersPerSecond` → `vx`, ...), `SwerveModuleState` →
`SwerveModuleVelocity` (`speedMetersPerSecond` → `velocity`), `toSwerveModuleStates` →
`toSwerveModuleVelocities`, `desaturateWheelSpeeds` → `desaturateWheelVelocities`,
`ChassisSpeeds.discretize(s, dt)` → `s.discretize(dt)`, `fromFieldRelativeSpeeds(s, a)` →
`s.toRobotRelative(a)`, constants `kZero` → `ZERO`, `k180deg` → `PI`, `DCMotor` fields
(`KtNMPerAmp` → `Kt`, `freeSpeedRadPerSec` → `freeSpeed`, ...), `Alert(…, AlertType.kError)` →
`Level.HIGH`, `AprilTagFieldLayout`/`AprilTag` → `org.wpilib.fields.Field`/`FieldTag`,
`HAL.initialize(500, 0)` → `HAL.initialize()`, SysId's `Direction.kForward`/`kReverse` →
`FORWARD`/`REVERSE` and `SysIdRoutineLog.State.k*` → `QUASISTATIC_FORWARD`, ... (the logged
state strings are unchanged: "quasistatic-forward", ...), `SwerveModulePosition.distanceMeters` →
`distance` (only on a receiver whose name contains `position`, so other classes' `distanceMeters`
fields are left alone), a two-argument `new Alert(text, level)` → `new Alert(text, text, level)`
(2027 alerts take an id; the text doubles as it, across lines and `+` concatenations), `LoggedDashboardChooser` → `LoggedNetworkChooser`
(`addDefaultOption`/`addOption` → `addDefault`/`add`), Phoenix device constructors get `new
CANBus()`.

### By hand (the compiler points at each)
* **Swerve math is immutable.** `SwerveModuleVelocity.optimize()`/`cosineScale()` and
  `SwerveDriveKinematics.desaturateWheelVelocities()` return new objects (2026 mutated in place).
  In a robot project a 2026-style call is a **build error** (WPILib's javac plugin enforces their
  `@NoDiscard`); outside GradleRIO it would compile and do nothing. Use the result: the template's
  `Module.runSetpoint` returns the optimized state and `Drive.runVelocity` logs that.
* `FieldTag` has getters: `tag.ID` → `tag.getID()`, `tag.pose` → `tag.getPose()`. `Field` has a
  new JSON shape (`field-dimensions`, ...): the world's `CourseField.tags()` builds it from the
  2026-shaped resource.
* `Pose2d.exp(twist)` → `pose.plus(twist.exp())`.
* `HAL.report(tResourceType…, tInstances…)` → `UsageReporting.reportUsage("Resource", "data")`.
* `DriverStation.refreshData()` → `DriverStationBackend.refreshData()` (internal package; the
  tool does it).
* `DriverStationSim.setAutonomous/setTest` → `setRobotMode(RobotMode.*)`; joystick setup is
  `setJoystickIsGamepad`, `setJoystickGamepadType`, `set*MaximumIndex` (the grader's
  `RobotProgram` does it).
* maple-sim 2027: `getDriveWheelFinalSpeed()` → `getDriveWheelFinalVelocity()`,
  `getSteerAbsoluteEncoderSpeed()` → `getSteerAbsoluteEncoderVelocity()`.
* `RumbleType.kBothRumble` is gone (`LEFT_RUMBLE`, `RIGHT_RUMBLE`, `LEFT_TRIGGER_RUMBLE`,
  `RIGHT_TRIGGER_RUMBLE`; the tool renames `kLeftRumble`/`kRightRumble`): set both motors with two
  calls. And `CommandXboxController` no longer extends `CommandGenericHID`: rumble through
  `driver.getHID().setRumble(...)` (2.2's `Feedback`).
* `CommandXboxController.povUp()` etc.: on its `getHID()` (the tool rewrites `driver.pov*()` and
  `driver.setRumble()` for the usual controller names).
* `Pose2d`: `a.log(b)` → `b.minus(a).log()`; `pose.exp(twist)` → `pose.plus(twist.exp())`.
* The four-argument `ChassisSpeeds.fromFieldRelativeSpeeds(vx, vy, omega, angle)` →
  `new ChassisVelocities(vx, vy, omega).toRobotRelative(angle)` (the tool only rewrites the
  two-argument form).
* `AllianceStationID.Red1` → `RED_1` etc. (tool).
* SmartDashboard/SendableChooser are gone (Telemetry/Tunables). Robot code here logs through
  AdvantageKit, so nothing used them.
* Usage reporting, `RuntimeType` values are `SYSTEMCORE`/`SIMULATION` (courseauto's robot-run
  check accepts both the 2027 and the 2026 names).

### Build files
* `build.gradle`: plugin `org.wpilib.GradleRIO` 2027.0.0-alpha-8 + `application`; Java 25;
  deploy target `systemcore(getTargetTypeClass('SystemCore'))` with `project.wpilib.getTeamNumber()`
  and `useDefaultSystemcoreHostName()`; artifact `WPILibJavaArtifact`; `systemcoreDebug/Release`
  instead of `roborioDebug/Release`; `wpi.java.runSimWithDebugJni`; `application.mainClass` +
  `deployArtifact.configureApplication(application)` + `wpi.java.configureApplication(application)`
  (no fat-jar `jar {}` block); Spotless 8.6.0. **`simulateJava` is gone: `./gradlew run`**.
* `settings.gradle`: `wpilibYear = '2027_alpha7'`; Linux install under `$XDG_DATA_HOME/wpilib`
  (`~/.local/share/wpilib`).
* `.wpilib/wpilib_preferences.json`: `"projectYear": "2027_alpha7"`.
* Vendordeps need `"wpilibYear": "2027_alpha7"` (the loader rejects `frcYear`).
* The course build (world, grader): `org.wpilib.*` coordinates, the extra modules wpilibj needs
  at compile time (`datalog`, `telemetry`, `tunables`, `fields`, `drivers`, `epilogue-runtime`,
  `annotations`), OpenCV `org.wpilib.thirdparty.opencv:opencv-java:2027-4.13.0-3`; AprilTag and
  CameraServer are vendordeps (`apriltag-java`, `cscore-java`, `cameraserver-java`).
* `course-init.gradle`: checks for plugin `org.wpilib.GradleRIO` (task `extractReleaseNative`
  is unchanged).
* Workflows: `actions/setup-java` with `java-version: "25"`.

## 3. maple-sim (world v3)

maple-sim has no 2027 release (newest: v0.4.0-beta on 2026.2.1; not in the SystemCoreTesting
table). The open PR [maple-sim#163](https://github.com/Shenzhen-Robotics-Alliance/maple-sim/pull/163)
ports it to alpha-7 and its head commit moves the build to alpha-8. **Decision: build that commit
from source** (`world/libs/README.md`: repo, commit, command, MIT license; `tools/build_maplesim.py`
rebuilds it) and pack its classes into the world jar. The plan's fallback (a simpler drivetrain
world, `SimpleSwerveDrive`) stays available but isn't needed. Swap in the official artifact when
maple-sim ships one.

## 4. Porting a chapter: the checklist

This is how 1.5, 1.6, Robot prep, M1 and 1.7 were ported (2026-12-10), step for step, and then
2.1–2.5 and M2 (the second port of main, same day). Chapters 3.1 onward go the same way.

**Setup (once per worktree).** A course worktree of the port branch, and a worktree of the
template's port branch **beside it named `<course worktree>-template`** (e.g. `wt/portmain` and
`wt/portmain-template`): `tools/port_rebase.py`, the automation tests (`REAL_TEMPLATE`) and this
checklist find it there (else set `COURSE_TEMPLATE_DIR`). `JAVA_HOME` = a JDK 25 (the WPILib
install's, `C:/Users/Public/wpilib/2027_alpha7/jdk`). On the shared laptop every Gradle/JVM command
goes through `python <pulse-course>/gradelock.py <who> -- <cmd>`; on Windows give `gradlew.bat` by
its absolute path.

**Order matters.** `port_rebase.py` replays chapter N's 2026 files on the port's version of what
the layers *below* N look like, read from the working tree: chapter N−1's port (materials and
reference) must already be in the branch. Several agents can work at once only on chapters whose
predecessors are ported (merge those first), or on independent parts (grader scenarios, docs).

1. **Bring the 2026 work in.** `git merge main` (or the 2026 branch the chapter was finished on)
   into the port branch; in the template too (`git merge main` in the template worktree). Conflicts
   in a chapter's Java files: take the 2026 side (`git checkout --theirs` or per hunk) and let the
   steps below redo the port; conflicts in `calibration.json`: keep the port's (the CI
   calibration rewrites it); conflicts in `chapter.yml` limits: take the 2026 limit, revisit after
   calibration; workflows: take main's (they read `.java-version`, which says 25 here).
   **A conflict hunk that is only imports** (nearly all of them: main added `PhoenixUtil` next to
   imports the port renamed) needs the *union*: main's side alone drops the port's `org.wpilib`
   imports when git placed them in the hunk (seen in 1.6 and Pro, 8 files). After resolving, add
   back every import line `HEAD` had that's missing, then step 3 and Spotless sort it out. A chapter
   main *added* to an already-ported chapter (1.4's `apply-once` wrong) goes through step 2, not
   the plain port tool: it carried 1.2's kG 0.18 back in.
2. **Replay the chapter on the port:**
   `python tools/port_rebase.py --chapter N --parts materials,reference`, fix the conflicts it
   lists, then `python tools/port_rebase.py --chapter N --parts wrong` (wrongs are diffed against
   the reference, so do them after it). Conflicts are nearly always lines the port renamed that the
   chapter also edited (imports, device constructors): take the 2026 side (`>>>>>>> 2026`) and
   keep any port-only value in it (a re-derived gain); step 3 redoes the renames. Without this
   step the plain port tool silently drops what the port changed in files the chapter overwrites
   (seen: RobotContainer's four deadband lines in M1 and 1.3, 1.2's kG in new wrongs).
   **Resolve the reference's conflicts before `--parts wrong`:** a wrong file that is "unchanged
   from the layer below" is copied from the port's reference as it stands, markers included. A
   Java snippet that isn't a `.java` file (2.3's `teammate/GamePieceTracker.java.txt`) is skipped
   by step 3: copy it to a `.java` name, port it, copy it back.
3. **Mechanical renames:** `python tools/port2027.py chapters/chX_Y
   grader/src/main/java/frccourse/scenarios/chX_Y` (and any world/grader file the chapter added).
   Idempotent.
4. **Format and compile the course:** `gradlew spotlessApply compileJava compileTestJava` in the
   course repo (Spotless formats every `chapters/**/*.java` with the students' setup: the renames
   change import order).
5. **Compile every state** of the chapter (start, reference, each wrong):
   `python tools/port_compile.py --chapter N [test] --lock <pulse-course>/gradelock.py --who <you>`
   assembles each state in a scratch folder (`courseauto.assemble --upto N --stage start [--wrong
   W]`), runs `gradlew -I <course>/gradle/course-init.gradle compileJava compileTestJava
   spotlessCheck` there and deletes it (about 6 s a state on a warm daemon); `test` also runs the
   reference's unit tests (2.3's students write JUnit tests). Fix what the
   compiler reports (§2 "By hand"; an enum or method the tool doesn't know: read the upstream
   source at the tag, e.g. `gh api repos/wpilibsuite/allwpilib/contents/<path>?ref=v2027.0.0-alpha-8`,
   and add the rename to `tools/port2027/course_replacements.json` when it's mechanical).
6. **The silent list** (§2), as greps over the chapter's code and scenarios:
   `getFPGATime|getTimestamp|Timer\.|Logger.getTimestamp` (µs vs ns; in the grader every record
   time is µs), `\.back\(\)|\.start\(\)|Button\.k|getRawButton|getRawAxis` and literal button or
   axis numbers (2027 numbering; scenarios use `Xbox.*`; button **bitmasks** are bit i now),
   `setRumble|RumbleType`, `krakenX60\(\)` / `resistanceOhms` /
   `ktNmPerAmp` in grader code (non-FOC: `Motor.krakenX60(false)`), any gain or number derived from
   the motor (kG, kV, stall current: ×366/483 resistance), `getDegrees|getRadians` past ±180°,
   `getAngle\(\)` on `Translation2d`, `new Alert(`, and `RobotContainer`'s four `set*Deadband(0.0)`
   lines in every RobotContainer the chapter ships.
7. **Given Phoenix devices** are built `new TalonFX(id, new CANBus())`, never on a named bus.
8. **Logs and stated numbers.** A chapter that ships a WPILOG regenerates it on 2027 (replay logs:
   `tools/make_replay_log.py`; 1.7's robot log: `tools/make_robot_log.py`): AdvantageKit 27 rejects
   µs logs. Gains a reference states as "SysId's fit" are refitted on a 2027 log:
   `gradlew courseScenario -Pchapter=N -Pscenario=sysid -Pout=D` in the assembled reference, then
   `python tools/fit_arm_sysid.py D/logs/sysid-s1.wpilog` (SysId's own OLS; it says when kA isn't
   identifiable at 20 ms).
9. **Docs** (en and he, page and chapter.yml text, READMEs, Java comments): `simulateJava` →
   `./gradlew run`; Start/Back → Menu/View ("View (the old Back)"); roboRIO → "the robot
   controller" (SystemCore); FOC motor numbers (9.37 N·m, 483 A) → the non-FOC ones; versions only
   through `{{ stack.* }}` (mkdocs.yml `extra.stack`). Then `python tools/check_docs.py` and a
   strict `mkdocs build`.
10. **Prove and calibrate on GitHub:** `python tools/ci_prove.py --chapters <ids> --calibrate
    --template-dir <template worktree>` (chapter **ids** as in order.yml: `robot-prep`, `M1`, `pro`;
    it detects JDK 25 from `.java-version`; exit 3 = the result couldn't be read: `--fetch <run>`).
    Copy the proposed limits you accept into chapter.yml and the docs' grader-checks tables, and
    record old → new in §5.
11. **Commit per chapter**, then `python -m unittest discover -s tests` in `automation/`.

## 5. Re-proved chapters and recalibrated limits

### On GitHub's runners: the second port of main (Phase 1's real-time fixes and Phase 2)

Full chain 0.1 → M2, `--calibrate` (prove `--hidden` + 6 reference / 3 per-wrong runs, Ubuntu,
Temurin 25): [run 48620823646](https://github.com/Pulse-11905/frc-course/actions/runs/48620823646):
16 of 17 PROVED (2.5 NOT PROVED: the open-loop wrongs, §6), calibration OK for 0.1, 1.1, 1.4, Pro,
1.5, 1.6, Robot prep, M1, 1.7, 2.1, 2.2, 2.4; 2.3 and M2 flagged non-deterministic stepped checks
(§2, the sim clock). After the fixes (`90c1acb`):
[run 48647880311](https://github.com/Pulse-11905/frc-course/actions/runs/48647880311) for 1.2, 1.3
and 2.1–M2: ALL PROVED, calibration OK for 2.1, 2.4, 2.5, M2; 1.2, 1.3, 2.2 and 2.3 each lost one
wrong's calibration shard to Maven Central rate limiting (HTTP 429 resolving Spotless's jgit; the
shard's three runs ended in 4–13 s with a Gradle resolution error),
recalibrated in [run 48655334708](https://github.com/Pulse-11905/frc-course/actions/runs/48655334708)
(1.2, 1.3, 2.3 OK; 2.2 hit the 429 again) and [run 48658638491](https://github.com/Pulse-11905/frc-course/actions/runs/48658638491)
(2.2: ALL PROVED AND CALIBRATED). Every Phase 1–2 chapter's calibration.json is now a 2027 CI result.
Maven Central's 429s hit whole shards (three runs in 4–13 s): when a wrong "reported no runs", read
the shard's `gradle.log` artifact before suspecting the chapter, and rerun.
Every limit kept; "2026" = main's calibration.json.

| Chapter | Check | 2026 reference | 2027 reference → proposed | Limit |
|---|---|---|---|---|
| 1.2 | `1.2.2-hold` (≤, °) | 0.14–0.30 | 0.33 → 0.36 (18 of 18 reference runs, no "unsure") | 1.0 |
| | `1.2.3-overshoot` (≤, °) | 0–0.004 | 0.30–0.42 → 0.38–0.48 (aggressive-mm ≥ 5.1) | 1.0 |
| | `1.2.3-tracking` (≤, °) | 0.09–0.96 | 0.09–1.82 → 1.96–2.69 (aggressive-mm ≥ 4.8) | 3.0 |
| 1.4 | `1.4.2-retry` (≤, °; new) | 0.004–0.02 | 0.004–0.02 → 0.034 (apply-once 88–4081, no-cancoder 24–88) | 0.5 |
| | `1.4.4-fault` (≤, s) | 4.04–4.06 | 4.04–4.06 → 4.46 | 6 |
| 1.7 | `1.7.2-match` (≤, °) | | 1.17 → 1.28 | 1.5 |
| M1 | `M1.1-complete` (≤, s) | | 21.2–21.7 → 23.9 | 30 |
| 2.1 | `2.1.2-intake` (≤, s) | 1.76–2.16 | 1.74–2.14 → 2.35 | 2.5 |
| | `2.1.4-select` (≤, m) | 0.001 | 0.0027 → 0.003 (no-defer 0.40, no-wait 0.57) | 0.05 |
| 2.2 | `2.2.3-noisy` (≤) | 0 | 0 (no-debounce 3–7, rising-debounce 3–5) | 0 |
| 2.3 | `2.3.3-safe` (≤, s) | 0.10–0.12 | 0.10–0.12 → 0.13 (no-drop-detect 1.04–1.30) | 0.2 |
| | `2.3.4-tests` (≥) | 5 | 5 (few-tests 2) | 4 |
| 2.4 | `2.4.4-interlock` (≤) | 0 | 0 (no-interlock 6, position-only 3, parallel-routes 1) | 0 |
| 2.5 | `2.5.2-recovery` (≤, s) | 0.035 | 0.04 → 0.05 (open-loop, burst-as-given 0.14) | 0.1 |
| | `2.5.3-gate` (≤, %) | 0 | 0–0.19 → 0.28 (burst-as-given 6.5–6.8, no-spinup-wait 75–79) | 1.5 |
| | `2.5.4-burst` (≥, balls) | 3 | 3 (burst-as-given 1, no-kv 0, no-spinup-wait 0) | 3 |
| M2 | `M2.1-drop` (≤, s) | 0 | 0 (shoot-no-check 0.36–0.41) | 0.1 |
| | `M2.1-jam` (≤, s) | 0 | 0 (no-feed-timeout 4.8) | 0.1 |

Checks not listed: same as the table below, or 0 → 0 with every wrong failing them.

**The 1.2 flake is gone.** In 1.2's three CI calibrations here and three proves (18 reference
scenario runs a calibration), no reference run had a dead Talon or an "unsure" check. Main's
harness order (the world and Phoenix's sim devices answering before the robot constructs) and the
retried configuration are the fix; the "Open: a 1.2 flake" note below is history.

### On GitHub's runners (the first port of main, 2026-12-10)

`tools/ci_prove.py --calibrate` (prove `--hidden` + 6 reference / 3 per-wrong calibration runs,
Ubuntu, Temurin 25): [run 48571458196](https://github.com/Pulse-11905/frc-course/actions/runs/48571458196)
for all eleven chapters (ALL PROVED; calibration OK for eight), then
[run 48584820598](https://github.com/Pulse-11905/frc-course/actions/runs/48584820598) for 1.2, 1.5 and 1.7
(PROVED; 1.5 and 1.7 calibration OK, 1.2 again one "unsure" reference run, below). "2026" = main's last
CI calibration (run 48548823248 for 1.1–1.3; the chapter's own calibration.json on main for the
others, laptop for 1.5–M1). Every chapter's calibration.json is the 2027 CI result.

| Chapter | Check | 2026 reference | 2027 reference → proposed | Limit 2026 → 2027 |
|---|---|---|---|---|
| 0.1 | `0.1.2-spins` (≥, rps) | 12.3 | 12.3 → 11.1 | 10 → 10 |
| 1.1 | `1.1.2-angle` (≤, °) | 0.12 | 0.12–0.19 → 0.23 | 0.5 → 0.5 |
| | `1.1.3-current` (≤, A) | 52.9–54.9 | 41.6–53.8 → 59.9 (no-current-limit 120–151) | 62 → 62 |
| | `1.1.3-brake` (≤, °) | 17.2–21.9 | 19.9–22.4 → 24.7 (coast-mode 100–107) | 40 → 40 |
| 1.2 | `1.2.2-hold` (≤, °) | 0.14–0.30 | 0.33 → 0.36 (second run: one "unsure" run, below) | 1.0 → 1.0 |
| | `1.2.2-no-foc` | 0 (foc-default 3) | 0 (foc-default 3 of 3 probes: on 26.70 the Talon's control mode still names FOC requests `...FOC`, so the probe works unchanged) | 0 → 0 |
| | `1.2.3-overshoot` (≤, °) | 0–0.004 | 0.30–0.34 → 0.38 | 1.0 → 1.0 |
| | `1.2.3-settle` (≤, s) | 0.81–0.95 | 0.77–0.93 → 1.02 (first run: one "unsure" run) | 1.2 → 1.2 |
| | `1.2.3-tracking` (≤, °) | 0.09–0.96 | 0.09–1.35 → 1.99 (aggressive-mm ≥ 5.1) | 3.0 → 3.0 |
| | `1.2.4-stall` (≤, °) | 0.001–0.004 | 0.30–0.37 → 0.41 | 1.5 → 1.5 |
| 1.3 | `1.3.2-sim` (≤, °) | 0.23–0.30 | 0.33–0.34 → 0.37 | 1.0 → 1.0 |
| 1.4 | `1.4.2-boot-angle` (≤, °) | 0.004–0.024 | 0.002–0.020 → 0.035 | 0.5 → 0.5 |
| | `1.4.3-fight` (≤, °) | 8.5–10.6 | 8.9–10.3 → 11.3 | 25 → 25 |
| | `1.4.4-home` (≤, m) | 0.00014 | 0.00052 → 0.00058 | 0.01 → 0.01 |
| | `1.4.4-fault` (≤, s) | | 4.04–4.06 → 4.46 | 6 → 6 |
| Pro | `pro.3-tracking` (≤, °) | 0.12–0.22 | 0.07–0.11 → 0.13 | 3.0 → 3.0 |
| 1.5 | `1.5.2-gains` (≤, V) | | 0.020 → 0.021 (guessed-gains, high-kp 0.29) | 0.05 → 0.05 |
| | `1.5.3-tracking` (≤, °) | ≤ 0.27 | 0.37 → 0.40 (guessed-gains 1.34) | 0.6 → 0.6 |
| 1.6 | `1.6.2-alert` (≤, s) | | 0.18–0.21 → 0.23 (slow-debounce 0.50–0.51) | 0.4 → 0.4 |
| | `1.6.3-no-jump` (≤, °) | | 0.01–0.84 → 1.26 (resumes-move 12–58) | 2.0 → 2.0 |
| 1.7 | `1.7.2-match` (≤, °, RMS) | 0.60 (offline replica) | 1.17 → 1.28 (mass-only 3.13, sim-from-1.5 6.19) | 1.2 → **1.5** |
| Robot prep | `robot-prep.2-quiz` | 0 | 0 | 0 → 0 |
| M1 | `M1.1-complete` (≤, s) | | 21.3–21.8 → 24.0 | 30 → 30 |
| | `M1.1-elevator` (≤, m) | | 0.0055–0.0085 → 0.0100 | 0.02 → 0.02 |
| | `M1.1-arm` (≤, °) | | 0.16–0.35 → 0.44 | 0.6 → 0.6 |

Contract checks not listed are 0 → 0 everywhere, with every wrong failing them. Only 1.7's limit
moved. 1.5's gains changed (the non-FOC model), 1.7's log and reference fit were redone.

**Was open: a 1.2 flake** (fixed by main's harness order and config retries, above). In both CI calibrations of 1.2, one of the 18 reference scenario runs
(`moves` the first time, `hold` the second) ran with the arm's Talon dead from the start: the
robot read 0° and a 0° closed-loop reference, applied 0 V, and the world's arm lay on its stop,
while the loop, the commands and the goals ran normally (so `apply`/`setPosition` at boot had
failed too). The grader's rerun passed both times, so students would see "unsure", never a
failure, but calibration counts it as "reference not all-pass", and 1.2's calibration.json says
`ok: false` for `1.2.2-hold` for that reason alone (every limit kept; the other 17 reference runs
are 0.33° on hold). No other chapter showed it in ~400 graded runs, and main's 2026 calibration
of 1.2 didn't. Suspects: Phoenix 26.70's sim device not up when 1.2's `Arm` constructor applies
its config with no retry (1.1 does the same, so it would show there too if that were all), or
the world attaching to it in the `Error -1003` window. Next step: run 1.2's reference 30× with
`courseScenario` on a runner and log the config `StatusCode`s.

### On the laptop (the first port, before main's 1.5–1.7)

`prove_chapter.py --hidden` and `courseauto.calibrate --runs 6 --wrong-runs 3` on the laptop
(Windows 11, JDK 25.0.4.1). Reference ranges are over the calibration runs; "2026" is the last
2026 calibration (commit 64f0660). The 1.1 limits here (60 A, 30°) were superseded by main's
playtest limits (62 A, 40°), which the CI calibration above keeps.

| Chapter | Result | Check | 2026 reference → proposed | 2027 reference → proposed | Limit 2026 → 2027 |
|---|---|---|---|---|---|
| 0.1 | PROVED, calibration OK | `0.1.2-spins` (≥, rps) | 11.84 → 10.7 | 12.16–12.30 → 10.9 | 10 → 10 |
| 1.1 | PROVED, calibration OK | `1.1.3-current` (≤, A) | 48.5–49.5 → 54.5 | 42.1–51.5 → 56.6 | 55 → **60** |
| | | `1.1.3-brake` (≤, °) | 18.7–21.3 → 23.4 | 18.8–22.2 (a proof run: 23.1) → 24.4 | 24 → **30** |
| | | the other four | unchanged | unchanged | unchanged |
| 1.2 | PROVED, calibration OK | `1.2.2-hold` (≤, °) | 0.14–0.27 → 0.33 | 0.33 → 0.36 | 1.0 → 1.0 |
| | | `1.2.3-overshoot` (≤, °) | 0–0.004 → 0.006 | 0.31–0.36 → 0.39 | 1.0 → 1.0 |
| | | `1.2.3-settle` (≤, s) | 0.80–0.95 → 1.05 | 0.77–0.93 → 1.02 | 1.2 → 1.2 |
| | | `1.2.3-tracking` (≤, °) | 0.12–0.46 → 0.63 | 0.13–0.34 → 0.44 | 3.0 → 3.0 |
| | | `1.2.4-stall` (≤, °) | 0.001–0.004 → 0.006 | 0.31–0.39 → 0.42 | 1.5 → 1.5 |
| 1.3 | PROVED, calibration OK (log re-recorded) | `1.3.2-sim` (≤, °) | 0.24–0.29 → 0.32 | 0.33–0.34 → 0.37 | 1.0 → 1.0 |
| | | `1.3.3-replay`, `1.3.4-fix` | 0 | 0 | 0 → 0 |
| 1.4 | PROVED (5 random-boot seeds), calibration OK | `1.4.2-boot-angle` (≤, °) | 0.004–0.024 → 0.034 | 0.003–0.024 → 0.035 | 0.5 → 0.5 |
| | | `1.4.3-fight` (≤, °) | 8.5–10.6 → 11.6 | 8.5–9.2 → 10.2 | 25 → 25 |
| | | `1.4.4-home` (≤, m) | 0.00014 → 0.00016 | 0.00052 → 0.00057 | 0.01 → 0.01 |
| | | `1.4.4-softlimit`, `-refuse`, `-fault` | unchanged | unchanged | unchanged |
| Pro | PROVED, calibration OK | `pro.3-tracking` (≤, °) | 0.12–0.22 → 0.27 | 0.11–1.37 → 2.01 | 4.0 → 4.0 |
| | | `pro.1-fused`, `pro.2-foc` | 0 | 0 | 0 → 0 |

**Drive and vision smoke test** (`tools/devtest_drive_vision.py --runs 3`, 2027 template, all
sanity bounds pass). Drive on the non-FOC drive model: odometry-vs-truth error 0.43–0.46 m
(2026: 0.36–0.43), launch slip 0.30–0.32 m/s (2026: 0.39–0.41), final x 6.59–6.73 m, world tick
1.06–1.07 ms (2026: 1.05–1.08). Vision: a 0.52 m teleport is pulled back to 2.0–3.6 cm within
4 s (2026: 0.6–2.7 cm), 312–315 frames per run (2026: 313–330). About 11 s (drive) and 9.4 s
(vision) wall per run.

1.2–1.4 reference arms now use kG = 0.24 V (was 0.18): the same worked example (8.6 N·m on the
arm, 7.4 A) on the non-FOC Kraken's winding. The arm still holds and moves slightly less tightly
on the non-FOC model (overshoot and stall deviations of ~0.3° instead of ~0), well inside every
limit, so no 1.2/1.3 limit changed.

Why 1.1 moved: the arm's `VoltageOut` now runs FOC off (core code doesn't need Pro), and
Phoenix 26.70 models a non-FOC request with the non-FOC motor; the stator limit then holds less
evenly in the jam (wider spread, a higher sustained peak in some seeds). The gaps to the wrong solutions stay large
(no-current-limit 121–146 A; coast-mode 100–106°).

## 6. Doesn't work yet / open

* **Everything is pre-release.** WPILib has no 2027 beta yet (alpha-8 is the newest, 2026-10-30);
  Phoenix 6, AdvantageKit, PhotonLib and PathPlannerLib are alphas or dev builds, and maple-sim is
  a community port that isn't merged (maple-sim#163). Re-check the SystemCoreTesting table and
  each library at every WPILib release; bump the versions in §1 together.
* **PhotonLib (4.1 onward, not built yet).** 2027's photonlib vendordep no longer brings
  AprilTag, cscore or OpenCV: they are WPILib vendordeps now, so 4.1's materials must add
  `AprilTag.json` and `CameraServer.json` (from the WPILib install's `vendordeps/`) next to
  `photonlib.json`, as `tools/devtest/overlay/vendordeps/` does. The deployed
  `course-field-tags.json` keeps 2026's AprilTagFieldLayout shape; robot code that loads it with
  2027's `Field` needs it converted (the world builds its `Field` in code, `CourseField.tags()`).
  PhotonLib's timestamps are nanoseconds (`captureTimestampNanos`); `getTimestampSeconds()` is
  unchanged.
* **PathPlannerLib 2027.0.0-alpha-4.1 is untested here** (4.4 isn't built): AUTHORING.md's
  `AutoBuilder.configure` snippet uses 2026 names (`getChassisSpeeds`, `ChassisSpeeds`); on 2027
  the template's method is `getChassisVelocities()`. PathPlannerLib's `2027` branch (read
  2026-12-10, `pathplannerlib/.../auto/AutoBuilder.java`) keeps the 2026 shape of `configure`
  with `Supplier<ChassisVelocities>` and `BiConsumer<ChassisVelocities, DriveFeedforwards>`, so
  the port tool's `ChassisSpeeds` → `ChassisVelocities` rename should cover a 2026 call; it
  depends on `CommandsV2.json`. Prove 4.4 before trusting it.
* **Drive constants moved with the non-FOC drive model** (§2): `DriveTruth` (3.3's true kS/kV/kA,
  top speed) and slip numbers differ from 2026. Phase 3–4 chapters built on 2026 must be
  recalibrated on 2027 (§5's devtest numbers show the size of the change).
* **Commands v3** ships with 2027 (`CommandsV3.json`, mutually exclusive with v2). The course
  stays on v2 (spike §8); re-check at the 2027 release.

### What Phase 2 needed (2.1–2.5, M2, ported 2026-12-10)

* **2.1–2.4, M2 (stepped).** Renames, `View`/`Menu` in docs and comments, and two by-hand fixes:
  2.2's rumble (§2 "By hand") and M2's `ButtonValues` bit (§2 "Silent"). 2.3's JUnit tests needed
  nothing beyond the tool (`HAL.initialize()`, `Timer.getTimestamp()`; `SimHooks.stepTiming` still
  takes seconds; no `DriverStationSim` in them) and pass on 2027. The grader's `LoggedStrings`
  (2.3's state history from the log) divides record times by 1000 like `WpilogData`.
* **Stepped runs use the non-FOC motor now.** Every `MotorIO` request is a core one (FOC off), and
  Phoenix 26.70 models those with the non-FOC Kraken, so the stepped world does too
  (`SteppedTalon.foc()` is false, `SteppedDevices` builds `Motor.krakenX60(false)`). At first the
  stepped model kept the FOC set, and the given open-loop shooter (2.1's `ShooterConstants`, 12 V /
  5800 rpm) matched it but ran ~3.6 % hot on the real-time (non-FOC) flywheel of 2.5: 2.5's
  `burst-as-given` scored 3/3 and `open-loop` never got within 30 rpm (CI run 48620823646, NOT
  PROVED). Given code re-derived: open loop 12 V / 6000 rpm and 0.04 V friction, `ArmIOMotorIO`'s
  kG 0.18 → 0.24 (1.2's derivation). Every Phase 2 limit held.
* **2.5 (real time).** The shooter's gains moved to the non-FOC Kraken: kV `12/(6000/60)` (the
  robot page's free speed), kS 0.03 → 0.04 V (the 0.05 N·m coulomb friction shared by two motors:
  0.025 / Kt × R); kP 0.8 kept (recovery 0.035–0.045 s, limit 0.1 s).

### What the second merge, Phase 3 and 5.1–5.4 needed (ported 2026-12-11)

* **Playtest fixes on ported chapters** (1.5 `io-renamed`, M1 `logged-at-build` / `unsafe-order`,
  2.4 `shot-bypasses`): new wrongs through `port_rebase` (only those wrongs: rebasing a chapter's
  other wrongs again would copy 2026 files over port-only edits, see the vendordep note below).
* **1.7**: M1's new step order changed the stand-in robot log; re-recorded on 2027
  (`tools/make_robot_log.py`) and refitted (`tools/fit_arm_sysid.py`). SysId's kG reads lower on
  this log (7.59 kg vs the stand-in's true ~8.1 kg equivalent), so the reference is 2.35° off and
  the limit moved 1.5 → 3.0° (§5).
* **3.1**: POV through `getHID()`, alliance station names, `long-way`'s WRONG.yml.
* **3.2**: the docs explain the gamepad's built-in 0.1 deadband; the grader's setpoint key (§2).
* **3.3**: the drive world is the non-FOC Kraken, so the characterized gains moved: the given
  characterization run on 2027 measures drive kS 0.162 / kV 0.906, steer kS 0.218 / kV 2.611
  (2026's 2.73 would be 6.3 % off DriveTruth at 4 rot/s, over the 6 % limit). Wheel radius and the
  ~61 A slip point are unchanged. `courseScenario -Pchapter=3.3 -Pscenario=drive-ff|steer-ff|wheel-radius`
  on the reference prints them.
* **M3**: the four-argument field-relative conversion by hand.
* **5.1**: nothing beyond renames (the hotspots time with `System.nanoTime`).
* **5.2**: the 6328 excerpts on 2027's math API (`log`/`exp`, `lerp` + clamp; package-info says
  so); the grader compiles the course's copies at its own JDK's release (it said 17).
* **5.3**: `event-fixes/` are whole files and `port_rebase` doesn't know them: 3-way merge each
  onto the port's file by hand (`git merge-file`, base = main's file in the layer below). CI's
  prove doesn't run the event mode; `tools/prove_event.py` does (laptop).
* **5.4**: rewritten for the 2027-only course: the active kit is a 2027 → 2027 dry run
  (`upgrade_kit.py make --from <2027 template> --to <2027 template>`), the reference's vendordeps
  are the template's, `kits/2027/` (the 2026 → 2027 rehearsal) is gone (git history `6c30bc1`),
  and `kits/README.md` says the first real kit is 2027 → 2028. **Careful:** `port_rebase --parts
  materials,reference` copies 2026 files that are new in a layer (the kit's 2026 vendordeps) over
  the port's: regenerate the kit after it.
* **Template (2027)**: `ModuleIOTalonFX` retries all config applies (drive, setPosition, turn, CANcoder) 10 × 0.5 s (matching 3.3), and `Drive.getChassisVelocities()` (2026: `getChassisSpeeds()`) is public for path following.

### What Phase 4 and final 2027 calibration needed (ported 2026-12-11)

* **4.1–4.2 (vision).** `ch4_1/materials/vendordeps/` carries PhotonLib's dev vendordep (`dev-v2027.0.0-alpha-2-90-g36248706`) plus WPILib's `AprilTag.json` and `CameraServer.json`. `FieldTags.load(Path)` parses `course-field-tags.json` into WPILib 2027's `org.wpilib.fields.Field` (`FieldTag` getters `getID()`/`getPose()`). `Vision.java` (4.2, 4.5) uses `Timer.getTimestamp()`. `ch4_2/Decisions.java` divides `DataLogRecord.getTimestamp()` by 1000 (ns → µs).
* **4.3–4.5, M4 (shooting, PathPlanner, auto-align).** `ch4_3/ShootFromAnywhere.java` handles `Optional<Rotation2d>` via `.getAngle().orElse(Rotation2d.ZERO)`. `ch4_4/materials/vendordeps/` swaps in `PathplannerLibSystemCoreAlpha.json` (2027.0.0-alpha-4.1, UTF-8 without BOM); `PathPlannerSeam` calls `drive::getChassisVelocities`. `ch4_5/AutoAlign.java` converts the 4-arg field-relative speeds call to `new ChassisVelocities(...).toRobotRelative(pose.getRotation())`. `ch4_4` and `m4` scenarios pick autos via `AutoChooser.SELECT`, and `4.4.3-alert` reads AdvantageKit's logged WPILib `Alert`s via `RunContext.alerts()` (instead of the removed `SmartDashboard/Alerts` NT table).
* **`LoggedOutputs` (cispeed/M1).** AdvantageKit 27's `LogTable.getTimestamp()` returns nanoseconds; `LoggedOutputs.put()` divides by 1000 to stay in µs.
* **Final 2027 calibration adjustments (all 31 chapters PROVED and CALIBRATED on GitHub Actions, runs `48674048695`, `48685388635`, `48691093948`, `48695906747`):**
  * `M1.1-arm`: `0.6° → 1.0°` (2027 non-FOC arm measured up to `0.65°` on 1/6 hidden calibration runs).
  * `5.4.1-arm`: `1.0° → 1.5°` (2027 non-FOC arm measured `0.98°`, wrong `lost-motion-magic` is `117°`).
  * `3.1` snap hidden seeds: all 5 seeds start on the negative side of ±180° (`-165, -170, -160, -155, -172°`) so snapping to `180°` (`+π` in 2027's wrapped `Rotation2d`) always crosses the wrap boundary and catches `wrong/long-way` on every seed.
  * Every other Phase 1–5 limit held unchanged on 2027.
* **GitHub runners** prove and calibrate the port (§5): `actions/setup-java` with Java 25 (from
  `.java-version`), Ubuntu 24.04 (`ubuntu-latest`); no WPILib install (GradleRIO comes from the
  Gradle plugin portal, WPILib from frcmaven, vendor libraries from their own Maven repos;
  maple-sim is in the world jar). One calibration build failed resolving Spotless's jgit from
  Maven (transient); a rerun is the fix.
* **Recorded grader output** for the automation e2e tests (`automation/tests/record_graded.py`)
  is still 2026 output; the tests pass with it. Re-record on 2027 when a test needs new fields.
* Harmless noise in every run: at startup the world's config poll prints Phoenix "Error -1003:
  CAN frame not received" stack traces until the device is up, and Phoenix 26.70's signal logger
  auto-starts in simulation (`<run dir>/logs/*.hoot`).
* The simulated monotonic clock starts at the OS's steady clock, not 0 (truth `fpgaUs` values
  around 1e11 µs). Stepped runs align it to a whole second (§2); nothing else depends on it.
