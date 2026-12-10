The course rehearsed this kit on a repo at the end of chapter 5.3 (the course's own reference).
Applying the kit stops **30 of its 48 Java files** from compiling: every file that imports WPILib,
because WPILib's packages moved from `edu.wpi.first.*` to `org.wpilib.*`.

**Step 1: the package renames, everywhere.** WPILib's project importer in VS Code rewrites the
imports (`edu.wpi.first.*` to `org.wpilib.*`, `wpilibj2.command` to `command2`, ...). Import into
a new folder, then copy `src/` back over yours and look at the diff before you commit: it's a
rename, nothing else. After it, the course's first build stopped at **9 errors in 3 files**.

**Step 2: what the compiler points at.** In the order the course met them (the compiler stops at
one layer; fixing it shows the next):

| What changed | Where it broke in the course's repo | Behind the seam? |
|---|---|---|
| `HAL.report(...)` is gone: `UsageReporting.reportUsage(resource, data)` | `drive/Drive.java` | given drive code |
| `SwerveModuleState` is `SwerveModuleVelocity` (`speedMetersPerSecond` is `velocity`); `ChassisSpeeds` is `ChassisVelocities` | `drive/Drive.java`, `drive/Module.java`, `commands/DriveCommands.java` | WPILib math, not a vendor |
| AdvantageKit 27: `LoggedDashboardChooser` is `LoggedNetworkChooser` (`addDefaultOption`/`addOption` are `addDefault`/`add`) | `RobotContainer.java` | logging, not a device |
| Constants and enum values lost their `k`: `Rotation2d.kZero` is `ZERO`, `DebounceType.kRising` is `RISING`; `Alert(text, AlertType)` is `Alert(id, text, Level)` | `drive/Module.java`, `Drive.java`, `Elevator.java`, `PreMatchCheck.java` | WPILib |
| `optimize()` and `cosineScale()` return a new object instead of changing it: the build stops on the ignored result | `drive/Module.java` | WPILib math |
| `Translation2d.getAngle()` returns an `Optional` | `drive/Drive.java` | WPILib math |
| **Phoenix 6: every device needs its CAN bus** (`new TalonFX(id, new CANBus())`); the `CANBus` constructor that took a log file is gone | `ArmIOTalonFX`, `MotorIOTalonFX`, the given `ArmPidOnRio`, `generated/TunerConstants.java`, **and `indexer/Indexer.java`** | all behind the seam, **except the indexer**: chapter 0.1's raw TalonFX |

The last row is this chapter's point: the one vendor change touched only IO classes, plus the one
mechanism that still owns its motor.

**Changes the compiler can't see.** These compile and behave differently; check each one:

- **Time is in nanoseconds.** `RobotController.getFPGATime()` (microseconds) is gone; the new
  clocks return nanoseconds. A timestamp off by 1000 makes vision and odometry quietly wrong.
- **Gamepads have a 0.1 stick deadband by default.** If your drive applies its own deadband, set
  the controller's to 0, or the two add up.
- **Xbox buttons are renumbered, 0-based**, and Start/Back are Menu/View. Code that uses the named
  buttons is fine; a button written as a number now means a different button.
- Logs from last season don't replay: AdvantageKit 27 refuses a log with microsecond timestamps.

Release notes: [WPILib 2027](https://docs.wpilib.org/en/latest/docs/yearly-overview/yearly-changelog.html),
[Phoenix 6](https://v6.docs.ctr-electronics.com/en/latest/docs/yearly-changes/index.html),
[AdvantageKit](https://github.com/Mechanical-Advantage/AdvantageKit/releases).
