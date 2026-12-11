# `frccourse:grader`: scenarios, checks and the grade orchestrator

The grader runs a chapter's **scenarios** against a student's robot project (unchanged, in its own
repo), measures each **check** against the world's truth, and writes `results.json` (DESIGN §4),
one PNG graph per check and the runs' WPILOG logs. `courseauto` turns that into the PR checklist.

Read `course/AUTHORING.md` for the whole recipe of a chapter; this file is the grader's reference.
The worked examples are `src/main/java/frccourse/scenarios/ch0_1` (one real-time scenario, two
checks, two patterns) and `.../ch1_1` (three scenarios, a fault, instrumented call counting,
patterns recognized from the data).

```
src/main/java/frccourse/
  grader/GradeMain.java          the orchestrator (one JVM per grade, no HAL)
  grader/run/ScenarioMain.java   one scenario run (its own JVM: HAL + robot + world)
  grader/api/                    what chapter authors use (Chapter, ScenarioSpec, DsScript, ...)
  grader/instrument/             the call-counting Java agent
  grader/sim/MotorIOBridge.java  stepped mode: fake MotorIO for the student's interface
  grader/graph/, log/, source/   PNGs, WPILOG reading, source scans
  scenarios/<folder>/Scenarios.java   one class per chapter
```

## Running it

The init script `course/gradle/course-init.gradle` adds the tasks to any robot project (the
course repo is included as a composite build, so the grader and world always come from this
checkout):

```
./gradlew -I <course>/gradle/course-init.gradle courseGrade -Pchapter=1.1 -Pset=public -Pout=<dir>
         [-Pseed=N] [-Pevent=<failureId>] [-Pparallel=N] [-Pbaseline=<checked-out materials commit>]
         [-Pregression=false] [-Prerun=false] [-PnoRerun=<check ids>] [-PfailFast=true]
         [-Pchecks=<check ids>]
./gradlew -I <course>/gradle/course-init.gradle courseGrade -Pchapter=M1 -Pset=robot -Plog=<file> -Pout=<dir>
./gradlew -I <course>/gradle/course-init.gradle courseScenario -Pchapter=1.1 -Pscenario=jam [-Pseed=1001 -Pset=hidden]
```

Chapter builders: `PYTHONPATH=automation python tools/prove_chapter.py --chapter 1.1 --hidden
--work <dir>` assembles and grades the start state, the reference and every wrong solution and
checks them against WRONG.yml (for a `baselineGraphs` chapter it grades the reference with
`-Pbaseline=<the start state>`, so the graphs show the before/after); `tools/render_checklist.py`
shows the resulting PR comment. On a machine short of memory, run them with
`ORG_GRADLE_PROJECT_parallel=1` (one scenario JVM at a time) and `JAVA_TOOL_OPTIONS=-Xms32m`.

In a student repo (the template) the same work is one command, no `-I`:
`./gradlew courseGrade -Pchapter=1.1` (and `courseScenario`); the template's `build.gradle`
finds a course checkout (`-PcourseDir`, `COURSE_DIR`, `.course`, `../course`; else it clones the
course repo named in `.github/workflows/grade.yml` into `.course/`) and runs a nested build with
the init script.

What `courseGrade` does: builds the robot once, writes `build/course/java.args` (classpath + the
desktop natives' `java.library.path`), then `GradeMain`:

1. reads `chapters/<folder>/chapter.yml` (checks, limits, `calibration.seeds`) and the chapter's
   `Scenarios` class;
2. **public set**: every non-`pr` check, seed 1, nominal variation. **hidden set**: the checks with
   `hidden: true`, every seed in `calibration.seeds` (default 1001–1005), or only `-Pseed`. Each
   check reports its worst seed. `-Pchecks=a,b` grades only those checks, so only their scenarios
   run (calibration and variance run a planted wrong solution on the checks its WRONG.yml names);
3. one JVM per (scenario, seed), each in a fresh working directory
   `build/course/runs/<folder>-<set>/<scenario>-s<seed>/` (Phoenix keeps device config in
   `<cwd>/ctre_sim`), `-Pparallel` at a time (default: cores / 4, 1 to 4). Side by side (`-Pparallel` above 1) they run
   in waves with synchronized starts (`run/StartBarrier`: each real-time JVM waits, world and Phoenix
   up and robot constructed, until the whole wave is ready, so no run is graded while another JVM
   starts up; `-PstartBarrier=false`: a plain pool);
   A real-time run brings the world and the Phoenix sim up first and waits until the devices
   answer, then constructs the robot (whose constructor configures its devices: Phoenix's
   `apply` waits only 0.1 s by default, and on a cold CI runner a sim that wasn't up yet made it
   fail silently), then has the world re-read the devices' configuration. `run.json` records each
   mechanism Talon's configuration as the script starts (`devices`), and the grader keeps every
   run's `console.log` and `run.json` next to its log (`logs/<scenario>-s<seed>.*`);
   A real-time run also measures its own robot-loop period: on an overloaded machine the loop can
   run every 100 ms or worse, and then Phoenix's simulated devices stop enabling their outputs and
   the mechanisms stall whatever the code. Such a run is **starved** (median loop over 35 ms, or
   over 20 % of loops longer than 60 ms, loops the scenario stalled on purpose left out; `run.json`
   `loopPeriod`, `starved`). Starvation is one form of **host stall** and follows the same policy
   (step 4, "Host stalls" below): the run is discarded and re-run, up to 3 runs in all; with none
   left the check is `unsure` with the reason. A scenario that slows the loop on purpose says
   `allowSlowLoop()`;
   A scenario JVM that dies from a signal without a result (exit 134/139: the native sim libraries
   crashing, seen in CI as `free(): invalid pointer` as Phoenix's CAN bus comes up) is launched
   again, at most twice; the crashed attempt's output is kept as `console-crash<n>.log`;
4. compares each value with its limit. A **real-time ✗ is re-run once**: both fail = `fail`, they
   disagree = `unsure` (`reason: "runs disagree"`; the student isn't blocked; `runs` lists both
   values). A crash, a timeout or a metric exception = `error`, with the stack trace and the sim time.
   **Host stalls** come first: a real-time run in which the machine paused inside a check's graded
   window (or that was starved, step 3) is discarded for that check and the scenario runs again, up to 3 runs in all (and the same
   for the ✗ rerun); a check with no run left is `unsure` with `reason: "host stalled"`, never pass
   or fail (see "Host stalls" below). Proving only (`tools/prove_chapter.py`; a student's grade
   never passes them): `-Prerun=false` turns the ✗ rerun off (the start state, whose ✗ are
   expected), `-PnoRerun=<ids>` turns it off for those checks (a wrong solution's WRONG.yml `fails`;
   any other ✗ is still rerun), and `-PfailFast=true` stops at the first ✗ (source-only checks
   first, then stepped and replay scenarios, then real-time ones, a pool-full at a time; the checks
   never run are `skip`);
5. source-only contract checks, and `contract.proFeatures` (Pro-only classes and flags in
   `src/main/java` outside the Pro chapter's package `frc/robot/pro/`, including FOC-capable
   control requests that leave `EnableFOC` at its default `true`; the whole scan is skipped for
   the `pro` chapter);
6. **regression**: the latest milestone before this chapter (order.yml) whose chapter.yml exists
   is graded on its public set; `{milestone, status, failed}`. `-Pregression=false` skips it
   (`regression: null`): it is the same runs on every set, so a student's grade runs it with the
   public set only, and calibration, variance and a prove's start state, wrong solutions and hidden
   sets never run it (prove_chapter checks it on the reference's public grade);
7. graphs (`graphs/<checkId>.png`), logs (`logs/<scenario>-s<seed>.wpilog`, relative paths) and
   `results.json`. With `-Pbaseline=<dir>` and `baselineGraphs: true`, the baseline (the
   materials commit, checked out in `<dir>`) runs each scenario once and its series are drawn
   faded as "before: ...".

`graderVersion` is `GraderVersion.VERSION` (= `courseVersion` in `course/build.gradle`; `./gradlew
check` fails if they differ).

## Writing a chapter's scenarios

One class, `frccourse.scenarios.<folder>.Scenarios implements ChapterScenarios`:

```java
public final class Scenarios implements ChapterScenarios {
  @Override
  public void define(Chapter c) {
    c.scenario("jam", (s, v) -> {                          // name = chapter.yml `scenario:`
      double at = v.uniform(60, 40, 85, "jammed at %.0f°"); // public: 60; hidden: random + described
      s.realtime()                                         // or .stepped()
          .world(w -> w.gamePieces(false))                 // only features taught so far
          .script(ds -> ds
              .enable().waitS(0.5)
              .fault(new Fault.ArmJam(at))
              .mark("deploy").press(Xbox.A)
              .waitS(3.0).mark("end"));
    });
    c.metric("1.1.3-current", run -> {                     // = chapter.yml check id
      double[] p = Metrics.sustainedPeakAbs(run, "Arm/StatorCurrentAmps", run.markS("deploy"), run.markS("end"), 0.1);
      Measurement m = Measurement.of(p[0])
          .window(p[1] - 0.4, p[1] + 0.4)                  // where to look (s since enable)
          .graph(new Graph("Arm stator current", "current (A)")
              .add(run.truth("Arm/StatorCurrentAmps"), Graph.Style.TRUTH)
              .limitLine(true));
      return p[0] > 100 ? m.pattern("no-limit") : m;       // chapter.yml patterns: id
    });
  }
}
```

**Java declares the metric and the comparator's direction; chapter.yml holds the limit.**
Calibration rewrites limits in chapter.yml without recompiling.

### `ScenarioSpec`

| Method | Meaning |
|---|---|
| `realtime()` | Phoenix 6 sim, the Talon's own onboard control, physics on its own 1 ms thread. Small run-to-run variation. Default. |
| `stepped()` | Deterministic: WPILib simulated time, the world steps between robot loops, mechanisms on fake `MotorIO`s (see below). |
| `world(b -> ...)` | `World.Builder` feature flags (world/README.md). The seed is set for you. |
| `script(ds -> ...)` | The driver-station timeline. |
| `countRefreshesFrom("frc.robot.subsystems.arm")` | Count `refreshAll`/`refresh` calls from that package per robot loop (`run.loops()`). |
| `motorIO("frc.robot.util.MotorIO")` | Stepped: the interface to fake (default shown). |
| `allowSlowLoop()` | Real time: the loop is slow on purpose (planted hotspots), so don't treat it as an overloaded machine. |
| `timeoutS(90)` | Hard limit for the whole run (→ `error`, "timed out", with where the robot thread was). |
| `robotClass("frc.robot.Robot")` | The robot class to construct. |
| `property("course.pro", "true")` | A system property for the robot program (`-D` on the scenario JVM). The Pro chapter turns `ProMode` on with it. |
| `replay("materials/replay/x.wpilog")` | Replay mode instead of a simulation (see "Replay mode" below); the path is relative to the chapter folder. |

### `DsScript` (times are seconds; in stepped mode waits are whole 20 ms loops)

`enable()`, `enableAutonomous()`, `disable()`, `waitS(s)`, `waitUntil(what, world -> bool,
timeoutS)` (on timeout the mark `"<what>:timeout"` is set and the script goes on), `press(button)`
(held 0.1 s), `hold(button)`, `release(button)`, `hold(port, button)`, `axis(port, axis, value)`,
`pov(port, degrees)` (the d-pad: `Xbox.POV_UP`, ..., `Xbox.POV_CENTER` to let go; from 3.1), `mark(name)`, `stallOnce(ms)`, `stallEvery(periodS, ms)` (main-loop stalls, real time),
`fault(Fault)`, `clearFault(Fault)`, `world(what, world -> ...)`,
`waitUntilLogged(what, key, value -> bool, notBeforeS, timeoutS)` (real time only: until the
robot's AdvantageKit output `key` changes to an accepted value at least `notBeforeS` after the step
starts; the harness adds its own `LogDataReceiver` before the robot is constructed,
`run/LoggedOutputs`; M1 ends its self-test run on `SelfTest/Step` = `done`), `deadline(s)` (no later
wait goes past `s` from now: a run that ends early on a condition still ends no later than the old
fixed wait). Buttons and axes: `Xbox.*`
(driver = port 0, operator = port 1). The controller layout is fixed by the course (template
`RobotContainer` javadoc, `MechanismBindings`).

### `Variation` (hidden sets)

The same factory builds the public and the hidden runs. `v.uniform(nominal, lo, hi, format)`,
`v.pick(format, nominal, options...)`, `v.chance(p, note)`, `v.note(text)`: public runs get the
nominal value; hidden runs draw from the seed and add a few English words each, joined into
`variation` ("jammed at 72°, button held 1.4 s"). World randomizations (e.g. `randomBoot`) add
their own words ("arm booted at 37°"). Draw in a fixed order. `v.event()` is 5.3's `-Pevent`.

### `RunContext` (what a metric sees; times in seconds since the first enable)

* Truth: `run.truth(channel)` (10 ms), `run.truth(channel, from, to, step)`, `run.truthAt(channel,
  t)`. Channels: world/README.md. **Grade against truth**; the robot's own log is late and
  sampled every 20 ms.
* The robot's WPILOG: `run.logged("Arm/PositionDegrees")` (a key as the student logs it, sampled
  at every loop; null if absent), `run.loggedChanges(key)` (only the values written: a status
  signal at the loop's rate sometimes arrives a loop late, and resampling would show that loop's
  stale repeat as 20 ms of error; 1.5 and M1 track `Arm/SetpointDegrees` this way),
  `run.loggedText(key)` (a string key's values in order, e.g. `Arm/SysIdState`, `SelfTest/Step`),
  `run.alerts()` (every WPILib `Alert` as AdvantageKit logs it: group, type, text, when it was up),
  `run.log()` for anything else (`WpilogData.texts`, `textArrays` too).
* `run.markS(name)`, `run.hasMark(name)`, `run.marks()` (every mark in order, e.g. 1.2's
  `move:<i>:<deg>`), `run.endS()`, `run.events("shot")`, `run.loops()`
  (per-loop `refreshAllCalls`, `refreshCalls`, `enabled`), `run.world()` (the world after the run),
  `run.variation()`.
* Replay runs: `run.sourceLog()` (the log that was replayed), `run.sourceLogged(key)`,
  `run.logged(data, key)`, `run.isReplay()`; there's no truth.
* `TimeSeries`: `max()`, `min()`, `maxAbs()`, `mean()`, `at(t)`, `window(a, b)`, `map(label, f)`.
* `DriveMetrics` (Phases 3–4): `poseError(run, "Odometry/Robot", maxLagS)`, `maxPoseError(...)`,
  `poseErrorAt(...)`: a logged Pose2d vs the true pose. The log reader decodes AdvantageKit's
  `struct:Pose2d` into `<key>/x`, `/y`, `/rotation` (rad), so `run.logged("Odometry/Robot/x")`
  works. Worked example: `scenarios/devtest` (world/README.md, "Smoke test").
* `Metrics`: `maxLaggedError(run, measured, channel, maxLagS, from, to)` (reported vs truth,
  allowing latency), `sustainedPeakAbs(run, channel, from, to, averageS)`, `peakAbs(...)`,
  `slope(x, y)` (pattern recognition: ±1 = right units, −1 = inverted, ≈ gear ratio = rotor units).

### `Measurement` and `Graph`

`Measurement.of(value)` (`+∞`/NaN = "couldn't measure" → fail) `.window(a, b)` `.pattern(id)`
`.graph(g)` `.note(text)` (what this run did, in a few words: which step, which question, which
collision; on a ✗ it becomes the check's results.json `message`, printed under the console line and
shown in the PR checklist, so write it for the student) `.graded(a, b)` (optional: the span the value
depends on; a host stall outside it doesn't discard the run; default the whole enabled run). A graph is series against sim time with a style:
`MEASURED` (solid blue: what the robot reports), `TRUTH` (black dashed), `SETPOINT` (green
dashed), `OTHER`. `limitLine(true)` draws the check's limit (only when the y axis is the measured
quantity). The grader titles it with the check id, PASS/FAIL, value vs limit, seed and variation,
and shades the window.

### Patterns (common mistakes)

A metric may return `pattern("<id>")`; the grader reports it only if the check's `patterns:` in
chapter.yml has that id and the check didn't pass, and courseauto shows its text at hint level 1.
Recognize mistakes from the data, the way each planted wrong solution leaves a signature: e.g. the
reported angle moves 60× faster than truth = `no-gear-ratio`; slope −1 = `inverted`; peak current
far above any limit = `no-limit`. Every `wrong/<name>/WRONG.yml` `pattern:` should be recognized.

### Contract checks

Kind `contract` in chapter.yml = structure, not behavior (plan 08 §1). Two flavors:

* **Counted in a scenario** (has `scenario:`): a metric like any other, usually over
  `run.loops()` (instrumentation) or a given file's own counter in the log. 1.1's `1.1.4-refresh`
  ("one refreshAll per loop") and `1.1.4-slow` (calls to the given slow getters while enabled).
* **Source only** (no `scenario:`): `c.contract(id, src -> Measurement.of(...))` with
  `SourceTree`: `src.find(regex, glob)` / `src.count(...)` (comments stripped), `src.files(glob)`,
  `src.code(path)`. Runs in `GradeMain`, no simulation. E.g. "enum `GamePiece` has these states".
  `c.contract(id, (src, chapterDir) -> ...)` also gets `chapters/<folder>` of the grader's own
  course checkout (1.7 reads its robot log there, never the student's copy). A source-only check
  may return a graph; `GradeMain` draws it like any other (1.7's log-vs-sim graph).

The Pro-feature scan (`source/ProFeatures`) is automatic.

### Instrumentation (counting calls)

`ScenarioMain` runs with `-javaagent:<grader jar>`. The agent (`instrument/Agent`, ASM) adds one
static call at the start of Phoenix's `BaseStatusSignal.refreshAll`/`waitForAll` and
`StatusSignal.refresh`. `CallCounter` counts only calls made on the robot's main thread from the
package named by `countRefreshesFrom`, attributing Phoenix-internal calls (a refreshing getter, an
overload delegating) once to the student code that started them. The harness snapshots the counts
at the top of every `robotPeriodic` (`CourseHooks.loopHook`). To count something else that is
**given** code (a slow helper, a planted hotspot), put the counter in the given code itself and
log it under `Course/...` (see 1.1's `ArmSlowReads`): plan 08 §4, "count calls, don't time them".

The agent can also **lose a configuration on purpose** (chapter 1.4's `boot-config`): a scenario
with `property("course.failConfigApply", "<package>:<n>")` makes the first `n` calls to Phoenix's
`TalonFXConfigurator.apply(TalonFXConfiguration…)` from that package return `RxTimeout` without
applying anything (`instrument/ConfigFaults`), the way a device that doesn't answer at boot does.

### Stepped mode and `MotorIO`

In a stepped scenario the grader sets `CourseHooks.motorIOFactory` to `canId -> fake MotorIO`
backed by the world's `SteppedTalon` for that CAN ID, built as a `java.lang.reflect.Proxy` of the
student's interface (`motorIO(...)`, default `frc.robot.util.MotorIO`), matched **by method
name**. The given `MotorIO` (chapter 1.4's materials, `frc.robot.util`) uses these names
(`MotorIOBridge` javadoc has the table): `updateInputs(inputs)` (fills public fields `connected,
positionRot, velocityRps, appliedVolts, statorCurrentAmps, supplyCurrentAmps, tempCelsius` when
present), `setVoltage`, `setDutyCycle`, `setPosition(rot[, slot[, ffVolts]])`, `setVelocity(...)`,
`setMotionMagic(...)`, `stop()`, `follow(leaderId, opposed)`, `resetPosition(rot)`,
`enableSoftLimits(enable)`, `configure(TalonFXConfiguration)` and `stepped()` (an escape hatch
for given code). Mechanisms get their MotorIO from `MotorIO.create(canId)`, which uses
`CourseHooks.motorIOFactory` when it is set. Configuration reaches the fake the way it reaches a
real Talon, through `configure(TalonFXConfiguration)`: `sim/TalonConfigs` translates the parts
the `SteppedTalon` models (ratio, inversion, neutral mode, stator and supply limits, soft limits,
Motion Magic, continuous wrap, slots 0–2 with arm-cosine / elevator-static gravity and their
StaticFeedforwardSign); a `SteppedTalon.Config` is accepted too. What the model does and doesn't
do, and how it was checked against Phoenix: `SteppedTalon`'s javadoc and "Two tiers" below.

A CAN ID that nothing in the world is wired to gets a Talon of its own that moves nothing (its
rotor stays still), the way Phoenix's simulator answers for any ID in real time: 5.3's event fix
"the elevator leader is now 33" graded on a robot without that failure.

Stepped results are bit-identical per seed (calibration checks this).

## Two tiers: the fidelity harness and the Talon bench

The fast tier (CI-SPEEDUP #10, not switched on: no student grade changes) would grade a student's
push stepped, on the course's Talon model, and keep real-time Phoenix grading as the gate. Two tools
say whether the model can be trusted:

* **The fidelity harness** (`tools/fidelity.py`, nightly `.github/workflows/fidelity.yml`,
  `tools/ci_prove.py --fidelity --chapters 1.4,2.5`). For a chapter's reference and each wrong
  solution it runs `courseGrade` twice on the same code and seeds: real time (`-PperSeed=true
  -Prerun=false -Pregression=false`) and **forced stepped** (`-PforceMode=stepped`: ScenarioMain
  runs the real-time scenario stepped; real-time-only script steps, `stallOnce`/`stallEvery`, do
  nothing). It reports per check whether the verdicts agree for every state and seed, the largest
  |stepped − real time| against chapter.yml `fidelity.tol`, and whether the check is runnable
  stepped at all. A forced-stepped run lists in run.json `fidelity` the mechanisms the robot reached
  through `MotorIO` (modelled), through the given swerve IO (`bridged`: with
  `-Dcourse.steppedDrive=true` the agent serves `ModuleIOTalonFX` / `GyroIOPigeon2` from the
  stepped world, `sim/SteppedDrive`, configured from the robot's own TunerConstants), course-
  substituted (2.1's `ArmIOMotorIO` for the student's `ArmIOTalonFX`) or **Phoenix-direct**
  (nothing simulates them stepped: the student's own `ArmIOTalonFX` up to 1.7, before 2.1's
  `ArmIOMotorIO` exists; the template's `Indexer` before 2.1). chapter.yml, per check:

  ```yaml
  fidelity: {uses: [elevator], tol: 0.005}   # mechanisms the check depends on; |Δ| allowed
  # fastTier: true   once trusted: the nightly run fails (alerts) when this check drifts
  ```

* **The Talon bench** (`frccourse.grader.run.TalonBench`, any template project's
  `build/course/java.args`): the same configurations and control-request objects, every 20 ms, to
  a Phoenix sim TalonFX in the real-time world and to the `SteppedTalon` in a stepped world, on the
  course's own mechanisms; it prints and graphs the differences in truth and in what the Talon
  reports. Black-box only: it is how the model's current limits (Phoenix limits with the non-FOC
  Kraken), supply limit, request/follower latency and neutral handling were matched.

## Host stalls (real-time runs)

GitHub's standard runners sometimes pause the whole machine for 100–350 ms. A real-time run that
paused measured the pause, not the student's code, so the grader throws that measurement away and
runs the scenario again (`run/HostStalls`, `GradeMain.runClean`):

* **Detection** (every real-time run, in `run.json` `hostStall`, per check and for the run): the
  world's 1 kHz physics thread records every tick that came ≥ 20 ms late (`World.tickGaps()`, plus
  the wall time it never simulated, `worldLostMs`); the loop hook records robot-loop gaps ≥ 40 ms.
  A **host stall** is a physics gap more than **60 ms** over its 1 ms period that overlaps the
  check's graded window (`Measurement.graded`, else enable → end). The physics thread runs apart
  from the robot, so a slow or blocking robot loop is never a host stall: it stays the student's ✗.
  Robot-loop gaps over 80 ms are reported (`loopWorstGapMs`) as the detail of what a pause did.
* **Phoenix's own simulator threads** can starve while the robot loop and the physics run on time
  (seen in 3.3: a drive Talon's applied volts stuck or at 0 mid-launch). `run/PhoenixWatch`, a
  light 20 Hz thread (a 100 Hz version that raised signal rates made Phoenix busier and itself
  caused physics-only pauses on GitHub), compares each robot Talon's last applied request (the robot's own handle, found by
  the agent at `ParentDevice`'s constructor, `instrument/PhoenixDevices`) with what the device
  reports through the world's handle (`run/CommandWatch`, pure): the device sends no status for
  more than 60 ms (ControlMode is sent at 50 Hz; its firmware sim isn't running; any request), or it reports itself disabled or
  neutral, or (open-loop `VoltageOut`/`DutyCycleOut`) its applied voltage sits frozen far from the
  command with no current/soft/hard limit active. Only while the robot is enabled (past 0.5 s),
  with an active request, and no fault injected on that motor. A stretch longer than 80 ms (a loop
  plus 60 ms) is a host stall too (`phoenixWorstGapMs`; `stalls` names the Talon and why).
  Checked locally by suspending the JVM's native threads for 300 ms: physics and the robot loop
  ran on, the arm overshot 0.21° instead of 0.004°, and the run was discarded ("Talon 21 status
  stale", 305 ms); normal runs show status ages up to ~11 ms.
* **The machine**: each run records `host` (CPUs, system CPU load max/mean, 1-minute load average
  where the OS has one, the JVM's stop-the-world GC pauses); results.json `hostStalls` carries the
  CPU/load maxima, and the CI summaries print them, to tell whether the runner is CPU-starved. A
  physics stall that overlaps a GC pause is labelled so in `hostStall.stalls` (and on the console).
* **The robot's own configuration calls**: while the robot's code is inside a Talon configuration
  call (`TalonFXConfigurator.apply`/`refresh`; the agent times them, `instrument/ConfigCalls`) it
  waits on Phoenix's sim, and on GitHub the world's physics thread and the Talons' control stalled
  behind it (5.1's planted per-loop applies: those wrongs "paused" 3-4 times as often as the
  reference). Physics gaps and Talon mismatches overlapping such a call (+0.2 s) are explained.
* **Explained gaps**: stalls the scenario injects on purpose (`DsScript.stallOnce/stallEvery`; the
  loop hook marks the window around its own sleep, `run.json` `injectedStalls`) never count, and
  neither do robot-loop gaps in the first 0.5 s after an enable (the first loop is slow, spike
  pitfall 6). 1.2's `stall` scenario grades exactly as before.
* **Starvation** (step 3, `ScenarioMain.loopHealth`): a robot loop too slow all along (median over
  35 ms, or over 20 % of loops over 60 ms) is the other form; the run is discarded for every check
  (`stall.starvedRuns`, `hostStalls.starvedRuns`), unless the scenario `allowSlowLoop()`.
* **Policy** (`GradeMain`): each check takes its first run without a host stall; while a check has
  none, the scenario runs again, up to 3 runs in all. The ✗ rerun follows the same rule. If every
  run paused: `unsure`, `reason: "host stalled"`, no value. A crash or timeout in a run that paused
  is discarded the same way. Stepped and replay runs are never affected.
* **Reported**: per check `hostStall` (a run of it was discarded), `stall` (`discardedRuns`,
  `worstGapMs`, `gapsOver`, `loopWorstGapMs`, `phoenixWorstGapMs`, `starvedRuns`, `thresholdMs`),
  `reason` (and `message`: paused, or too slow, in every attempt);
  `hostStalls` for the whole grade (DESIGN §4). The PR checklist says "re-run: the machine paused"; calibration and the CI
  prove/variance summaries count the discarded runs.

## Time dilation (Linux CI, `-Ptimewarp=N`)

A real-time scenario spends most of its wall time waiting for simulated time to pass. On a Linux
CI runner, `-Ptimewarp=N` (or `ORG_GRADLE_PROJECT_timewarp`, `COURSE_TIMEWARP`; the workflows'
`timewarp` input, `tools/ci_prove.py --timewarp N`) runs each **real-time scenario JVM** under
libfaketime at N× real speed, so a 20 s scenario takes 20/N s of the runner's time:

* `GradeMain` sets, for that JVM only, `LD_PRELOAD=<course>/tools/timewarp/build/cwshim.so:libfaketime.so.1`,
  `FAKETIME="+0 xN"`, `FAKETIME_NO_CACHE=1`, and removes `FAKETIME_DONT_FAKE_MONOTONIC` (with it,
  waits stay real while clocks run fast: the experiment's hangs). The Gradle daemon, `GradeMain`,
  stepped and replay runs are never dilated.
* libfaketime (pinned: Ubuntu 24.04's `0.9.10-2.1` build, fetched by sha256 and unpacked into
  `tools/timewarp/build/` on any runner image; `ubuntu-latest` is 26.04 now, whose own package is an
  unvalidated 2024 snapshot that wraps `sem_clockwait` itself, which the shim would then convert twice)
  fakes every clock and relative wait, but not the
  glibc 2.30+ waits with an absolute deadline on a chosen clock (`pthread_cond_clockwait`,
  `pthread_mutex_clocklock`, ...) that libstdc++'s `condition_variable` uses, and with them WPILib's HAL
  notifier (every robot loop) and Phoenix 6's sim threads: stock libfaketime hangs them.
  `tools/timewarp/cwshim.c` (preloaded first) converts those deadlines to the real clock.
  `tools/timewarp/setup.sh N` fetches that libfaketime, builds the shim and checks a 1 s sleep at xN;
  the workflows run it when `timewarp` isn't 1.
* What the program sees is unchanged: the same simulated time, the same 20 ms loops, the same
  Phoenix control (the experiment: Phoenix clock / FPGA = JVM / FPGA = 1.0000 at x2 and x4, Motion
  Magic done at 0.845–0.849 s vs 0.840–0.850 s in real time, 125 of 125 Notifier calls). What
  changes is the **cost of CPU work**: every CPU millisecond now takes N simulated milliseconds, as if
  the machine were N times slower, and each JVM needs about N times the cores per real second.
* **Students' own runs stay in real time**: Windows and macOS never dilate (`results.json`
  `timewarp.reason` says so), and nothing in the template or `grade.yml` asks for it.

**Self-check (infrastructure gate).** Every dilated run checks itself, and a failure stops the
whole grade as an infrastructure error (exit 70, no `results.json`, `infrastructure-error.txt` in
the out folder; the workflows' "Time-dilation gate" step fails the job), never a student ✗:
before the robot is constructed, a 20 ms WPILib Notifier for 0.4 s (count within 25 % of the
expected, median period within 10 %: it never fires without the shim, and runs at a multiple of its
period if the shim and libfaketime disagree on the rate) and the `Thread.sleep` that times it (an
undilated wait takes N× as long), up to 3 tries against a host stall; at the script's end
(also after a robot crash or a timeout) `currentTimeMillis`, the FPGA clock and Phoenix's clock
each within 1 % of the JVM's `nanoTime` over the run; and in `GradeMain` the JVM's uptime over the
real seconds the process lived within 0.75–1.1× N (about 1 = the preload silently didn't load). A
dilated run that never got through its check (no result, hung in the probe, the sim never came up)
counts as broken too. `run.json` `timewarp`, `results.json` `timewarp` (`rate`, `runs`,
`realRateMin/Max`).

**Which clock the host-stall thresholds are in.** Every detector above (physics tick gaps, the
robot-loop gaps and the starvation guard, PhoenixWatch's status ages, 3.3's `FullCycleMS` spans and
`Drive/DroppedSeconds`) reads the JVM's, the FPGA's or Phoenix's clock, so under dilation they are
judged in **simulated time**, with the same numbers, and that is right: what corrupts a
measurement is simulated time passing while a thread didn't run, and a real pause of P ms is
exactly an N·P ms simulated one. The guarantee is the same at any rate (no unflagged gap over 60
ms of simulated time); the price is that real pauses of 60/N ms already count, so more runs are
discarded. Scaling the thresholds by N would let N·60 ms simulated stalls through. What the
sim-time guards can't see is a slowdown under their thresholds: robot code that takes 3 ms of CPU
per loop takes 12 ms of simulated time at x4 (control latency, a later reaction). That is
**real-time CPU headroom**: `run.json` `loopPeriod.userCodeMsP50/P95` and `fullCycleMsP50/P95` (the
robot's own work per loop, in simulated ms) and `jvm.cores` (the JVM's real CPU from `/proc`, in
cores), summed in `results.json` `machine` (`jvmCoresMean/Max`, `parallel`), measure it; the A/B below decides
how much is safe.

## Replay mode (chapter 1.3)

A scenario built with `s.replay("materials/replay/arm-autostow.wpilog")` runs the student's robot
program in AdvantageKit **REPLAY** on that log instead of a simulation: no world, no script,
deterministic (chapter.yml kind `stepped`; calibration checks the values are identical). How:

1. `GradeMain` copies the chapter's own copy of the log (`chapters/<folder>/<path>`, never the
   student's) into the run folder as `replay-source.wpilog` and sets `AKIT_LOG_PATH` to it
   (AdvantageKit's `LogFileUtil.findReplayLog()` reads that variable).
2. `ScenarioMain` sets `-Dcourse.simMode=REPLAY` (chapter 1.3's given `Constants` reads it; an
   older `Constants` fails with a clear error), constructs the robot and starts it. AdvantageKit
   runs the loops as fast as it can, replays the driver station and every logged input, and calls
   `System.exit(0)` at the end of the log.
3. A shutdown hook renames AdvantageKit's `replay-source_sim.wpilog` to `robot.wpilog` and runs the
   metrics: `run.log()` is what the student's code wrote while replaying (its outputs are under
   `/ReplayOutputs/`, the re-logged inputs at the root), `run.sourceLog()` the original (its
   outputs under `/RealOutputs/`). Times are seconds since the first enable in the original.

Students run the same thing with `./gradlew courseScenario -Pchapter=1.3 -Pscenario=replay` and
open `logs/replay-s1.wpilog` next to the given log in AdvantageScope. The given log is recorded by
`tools/make_replay_log.py` (1.3's `record` scenario on the course's own code).

## Robot mode (`-Pset=robot`)

Milestones' optional robot runs: `c.robotLog(checkId, log -> Measurement)` measures the robot's
own WPILOG (no truth). The limit is chapter.yml `robotLimit` if present (looser), else `limit`.
Checks without a robot metric are left out of the robot results.

## How calibration calls it

`courseauto.calibrate` assembles the reference and each `wrong/<name>` (DESIGN §3), runs
`courseGrade -Pset=hidden -Pseed=<seed> -Pout=<dir>` round-robin over `calibration.seeds`, and
writes `chapters/<folder>/calibration.json`: the reference must pass everything, each wrong
must fail what its WRONG.yml names, stepped values must be identical per seed, and it proposes a
limit = reference extreme + margin. Copy the proposed limits into chapter.yml and the docs table
(see AUTHORING.md).

## Harness self-test

`frccourse.scenarios.selftest` checks the machinery itself (not a chapter) on a new machine or
runner, against any robot project built from the template:

```
./gradlew -I <course>/gradle/course-init.gradle courseArgfile
java @build/course/java.args -javaagent:<the grader jar> frccourse.grader.run.ScenarioMain \
    --folder selftest --scenario stepped --seed 1 --runDir build/course/selftest --checks selftest-stepped
```

`stepped` runs WPILib simulated time with a stepped world (the arm's Motion Magic to 45° on the
fake Talon; the value is bit-identical every run); `realtime` (`--checks selftest-tick`) runs the
Phoenix sim with the 1 ms physics thread (mean tick ≈ 1 ms). Results in `run.json`.

## Tests

`./gradlew :grader:test` (API pieces that don't need HAL). The end-to-end proof is grading the
assembled reference and wrong solutions (AUTHORING.md, "Prove it").
