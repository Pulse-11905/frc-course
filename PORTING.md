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
  `menu()`/`view()`.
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
* `TalonFX`/`CANcoder`/`Pigeon2` have no bus-less constructor: `new TalonFX(id, new CANBus())`.
  The world's devices and the robot's must be on the **same** bus object kind: everything uses
  the default `new CANBus()` (the template's `TunerConstants.kCANBus` too; 2026's `"rio"` name is
  gone with the roboRIO).

### What to expect
On a real end-of-5.3 student repo (the 5.4 rehearsal, `kits/2027/REHEARSAL.md` on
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
`HAL.initialize(500, 0)` → `HAL.initialize()`, `SwerveModulePosition.distanceMeters` →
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

For chapter N (folder `chX_Y`), on top of a 2027 foundation (this commit or later):

1. `python tools/port2027.py chapters/chX_Y grader/src/main/java/frccourse/scenarios/chX_Y`
   (and any world/grader file the chapter added). It is idempotent: run it again after merging.
2. Fix what the compiler reports (§2 "By hand"). Check each **silent** item in §2 against the
   chapter's code: µs vs ns, Xbox numbers written as literals instead of `Xbox.*`, FOC vs non-FOC
   motor constants (kG, kV derived from the motor), wrapped `Rotation2d` angles,
   `RobotContainer`'s four deadband lines.
3. Given/stub files that construct Phoenix devices: `new TalonFX(id, new CANBus())`; never a
   named bus.
4. Materials, references and wrongs must be **Spotless-formatted** again (the renames change
   import order, and Spotless 8.6 / google-java-format 1.28 format switch arrows differently from
   the 2026 template's): `./gradlew spotlessApply` in the course repo formats every
   `chapters/**/*.java` with the students' exact Spotless setup.
5. A chapter that ships a WPILOG (replay) regenerates it on 2027 (AdvantageKit 27 rejects µs
   logs).
6. Prove and calibrate exactly as AUTHORING.md §7–8 say, with `JAVA_HOME` = a JDK 25 (the WPILib
   install's). Compare the new `proposedLimit`s with the 2026 ones and record both (§5 table).
7. Docs: `simulateJava` → `run`; Start/Back buttons → Menu/View; any 2026 version number.

## 5. Re-proved chapters and recalibrated limits

`prove_chapter.py --hidden` and `courseauto.calibrate --runs 6 --wrong-runs 3` on the laptop
(Windows 11, JDK 25.0.4.1). Reference ranges are over the calibration runs; "2026" is the last
2026 calibration (commit 64f0660).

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
  the template's method is `getChassisVelocities()` and PathPlannerLib's API may differ.
* **Drive constants moved with the non-FOC drive model** (§2): `DriveTruth` (3.3's true kS/kV/kA,
  top speed) and slip numbers differ from 2026. Phase 3–4 chapters built on 2026 must be
  recalibrated on 2027 (§5's devtest numbers show the size of the change).
* **Commands v3** ships with 2027 (`CommandsV3.json`, mutually exclusive with v2). The course
  stays on v2 (spike §8); re-check at the 2027 release.
* **GitHub runners**: not run from here (local commits only). What the runner needs:
  `actions/setup-java` with Java 25, Ubuntu 24.04 (`ubuntu-latest`); no WPILib install
  (GradleRIO comes from the Gradle plugin portal, WPILib from frcmaven, vendor libraries from
  their own Maven repos; maple-sim is in the world jar).
* Harmless noise in every run: at startup the world's config poll prints Phoenix "Error -1003:
  CAN frame not received" stack traces until the device is up, and Phoenix 26.70's signal logger
  auto-starts in simulation (`<run dir>/logs/*.hoot`).
* The simulated monotonic clock starts at the OS's steady clock, not 0 (truth `fpgaUs` values
  around 1e11 µs). Nothing depends on it starting at 0.
