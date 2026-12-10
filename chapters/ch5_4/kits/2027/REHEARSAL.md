# Rehearsal: 2026 course → WPILib 2027 kit (2026-12-10)

Author notes (not delivered). `CHANGES.md` here is the student-facing result, for
`tools/upgrade_kit.py make --changes`.

## Inputs

- Old side: this branch's start of 5.4 (draft base: template + 0.1–1.4 + 5.1–5.3 references + 5.4
  materials), 2026 template `main` (GradleRIO 2026.2.1).
- New side: `template` branch `work/port2027` at 2e36c96 (GradleRIO 2027.0.0-alpha-8, Java 25,
  Gradle 9.4.1, Phoenix 6 26.70.0-alpha-2, AdvantageKit 27.0.0-alpha-7, Commands V2), and the
  course worktree `wt/port2027` (uncommitted, copied) as `-PcourseDir` for `frccourse:world`.
- Built with the WPILib 2027 alpha JDK 25, `compileJava compileTestJava --continue`, javac
  `-Xmaxerrs 2000`.

## Results

| Stage | Errors (unique) | Files |
|---|---|---|
| kit applied (`upgrade_kit.py apply`) | ≥ 98 (javac capped at 100 before `-Xmaxerrs`) | 30 of 48 `.java` files import `edu.wpi.first` |
| + WPILib's importer list only (`port2027.py` with its first list) | 9 | `Drive`, `Module`, `RobotContainer` |
| + the course's own list too (full `port2027.py`) | 2 | `Drive` (`FRCNetComm` imports) |
| + `HAL.report` fixed by hand | 17 | `Module` (Alert ×3, @NoDiscard ×2), `Drive` (Optional angle, @NoDiscard), `TunerConstants` (`CANBus(String,String)`), 5.2's `bugs/` excerpts ×8 |

javac stops at unresolved imports before it attributes method bodies, so each stage shows only
the next layer: the counts are "what the build says next", not totals.

The Phoenix "device needs a `CANBus`" change was applied by the course's list before javac could
report it; the claim comes from PORTING.md §2. The files it touched (diff of the two stages):
`ArmIOTalonFX`, `ArmPidOnRio`, `MotorIOTalonFX`, `Indexer` (0.1's raw TalonFX, outside the
seam), plus `TunerConstants`' bus.

## Findings for the port (wt/port2027)

- `course_replacements.json` renames `.distanceMeters` → `.distance` everywhere, which also hits a
  user field with that name (5.2's `bugs/HopperDepth.java`: the declaration keeps
  `distanceMeters`, the uses become `distance`, 4 errors).
- Its `Alert(...)` rule misses constructor calls split over lines (`drive/Module.java` ×3).
- PORTING.md calls the immutable swerve math "silent"; WPILib's `@NoDiscard` check makes the
  2026-style `state.optimize(...)` / `cosineScale(...)` calls a build error in alpha-8.

## Not done

Fixing every layer to a green 2027 build of the 2026 start, then grading it: that needs the
ported grader (the port branch) and its ported chapters, so it belongs to the port's re-prove of
5.4 (kits/README.md).
