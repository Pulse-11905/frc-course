# Building a chapter: the recipe

For whoever builds a chapter (person or agent). Follow it literally. The worked examples are
**`chapters/ch1_1`** (a full Phase 1 chapter: pain checkboxes, three real-time scenarios, a fault,
instrumented contract checks, four planted wrong solutions, patterns) and **`chapters/ch0_1`**
(the smallest complete chapter). Interfaces: `../DESIGN.md` (wins on interfaces). Content:
`../plan/` (wins on content). The simulator: `world/README.md`. The grader and its Java API:
`grader/README.md`. The page format: `docs/CHAPTER-PAGE-GUIDE.md`.

## 0. What you produce

```
chapters/<folder>/
├─ chapter.yml            metadata, tasks, checks (+ limits), hints, patterns, rubric, review list
├─ materials/             files the bot commits to main when the chapter unlocks
├─ reference/             overlay: what a good student writes (builds on the previous reference)
├─ wrong/<name>/          overlays: planted mistakes, each with WRONG.yml + README.md
└─ calibration.json       written by courseauto.calibrate
grader/src/main/java/frccourse/scenarios/<folder>/Scenarios.java
docs/en/chapters/<folder>.md, docs/he/chapters/<folder>.md
```

A student repo at "start of chapter N" = `template/` + for every earlier chapter (materials +
reference) + N's materials. "Reference at N" adds N's reference. `courseauto.assemble` builds
these; so **your reference must build on the previous chapter's reference**, and your materials
must apply cleanly onto it. That's the course's integration test.

## 1. Read the plan, decide the checks

From `plan/03-content-phases.md` (the chapter's row: pain → tool, they write, proof) and its task
table in `plan/04`, `05` or `06` ("Given" and "Grader checks" columns). For each grader check
decide:

* **kind**: `realtime` (Phoenix sim; motors under the Talon's own control: arm, elevator,
  flywheel, drive), `stepped` (deterministic; commands, triggers, state machines on fake MotorIOs),
  `contract` (structure: instrumented counts in a scenario, or a source scan), or `pr` (courseauto
  does these itself: pain checkboxes, proof, AI box, allowed files, commits; **don't** list them in
  `checks`).
* **one number and one limit**, measured against the **world's truth** (plan 08 §1).
* **which world features** it may use: only what the course has taught so far (world/README.md
  table: random boot from 1.4, noisy sensor from 2.2 task 3, collisions from 2.4, ...).
* **the hidden variations**: other seeds varying timing, positions, noise, faults. Never a
  feature not taught yet.
* **the wrong solutions** (1–2 at least) that must fail it, and the **pattern** each leaves in the
  data.

## 2. `chapter.yml`

Copy `chapters/ch1_1/chapter.yml` and edit. Schema: DESIGN §3, plus these optional keys:
`ownFiles`, `proof.task`, `event` (5.3), `calibration.seeds` (the hidden seeds; use 3, e.g.
`[1001, 1002, 1003]`, to keep CI time down), `robotLimit` on a check (milestone robot runs),
`studentTests` (5.2: checks that run the student's own JUnit tests, below), `seam` (5.4: the IO
seam's globs, read by `5.4.1-seam` and `tools/upgrade_kit.py breaks`), `startPasses` (a reason
string: the start state may pass every check, e.g. 5.4 with a dry-run kit; `prove_chapter.py`
then reports it instead of a mismatch). Rules:

* Every human text is `{en: ..., he: ...}`; Hebrew is a machine draft (comment at the top says
  so). Code names, log keys and units stay in English inside Hebrew, in backticks.
* `id` and `folder` from DESIGN §2. `title`, `hours`, `phase` as in `chapters/order.yml`.
* `allowedFiles`: exact paths when you can (1.1 allows only `Arm.java`), globs otherwise. Given
  files are never in it.
* `tasks`: one per plan task, `n` from 1. A pain (observation) task has `pain: true` and
  `painCheckboxes` (`id`, en, he, `required: true` for the ones that must be ticked); the PR
  template renders them.
* `checks`: id `<chapter>.<task>-<slug>` (unique course-wide), `task`, `kind`, `scenario` (the
  Java scenario name; omit for a source-only contract), `title`, `unit`, `comparator` (`<=`, `>=`,
  `==`, `in`), `limit` (a first guess; calibration sets it), `hidden: true` (almost always),
  `graph.keys` (the log keys the graph shows), `whereToLook` (log keys + the part of the run),
  exactly **3 hints** (question about the physics → the idea to apply → where to read, with a
  `link: "chapters/<folder>.md#<section-id>"`; **no code in any hint**), and `patterns` (id → the
  sentence shown at hint level 1; the Java metric returns the id).
* `proof`: `task`, `needsGraph`, `rubric` (the three rubric questions in this chapter's words).
* `summary`, `reviewChecklist` (peer-review lines; the docs page repeats them).
* `studentTests: {package: frc.robot.bugs}` (5.2): grade the student's own tests. When the key is
  there (the init script only looks for a line starting `studentTests:`; the value names the tested
  package for readers), `courseGrade` first runs the init script's `courseTestClasspath`, which
  compiles the student's tests and writes `build/course/test.classpath`. A contract check then calls
  `frccourse.grader.tests.StudentTests.run(variant, sourcesDir, testClasses)`: it compiles a folder
  of sources with the student's class names (5.2: the materials' buggy copy, the reference's fixed
  copy) in front of the student's classes and runs the listed test classes against them (results per
  test method, cached per variant for the whole grade). `ch5_2`'s `Scenarios` is the example.

## 3. `materials/`

Only files students never edit, plus stubs with fixed names that they fill in:

* the chapter's given code (constants, helpers, the "pain" variants as separate classes);
* the stub the student edits (fixed class/method names, fixed **log keys**: the grader reads
  them; say so in the stub's comments);
* `src/main/java/frc/robot/MechanismBindings.java` when the chapter adds or changes a given
  mechanism's buttons: it's course-owned, **every chapter's materials replace it whole**, so copy
  the previous chapter's version and add to it (the student's own bindings live in
  `RobotContainer`);
* a spec test for new constants (`src/test/java/frc/robot/<Thing>SpecTest.java`, like
  `ArmSpecTest`): the constants must match `RobotSpec.course()`;
* the PR templates, rendered by courseauto (keep its markers; DESIGN §9.9):

  ```
  cd course/automation
  python -c "from courseauto.chapters import Course; from courseauto.prchecks import render_pr_template as r; c=Course('..').chapter('1.1'); open('../chapters/ch1_1/materials/.github/pull_request_template.md','w',encoding='utf-8',newline='\n').write(r(c,'en')); open('../chapters/ch1_1/materials/.github/pull_request_template.he.md','w',encoding='utf-8',newline='\n').write(r(c,'he'))"
  ```

  (`materials` delivers the `.he.md` copy as `pull_request_template.md` to Hebrew students.) Shipping
  no template is fine too: courseauto generates one from chapter.yml.

Fixing materials after students have them: change the file here, add a note to
`chapters/updates.yml` (matched by path, both languages), move `v1`, then run the `update` task
(automation/MENTOR-SETUP.md §10). Students who haven't touched the file get it on `main`; the
mentor is told about the rest. So keep course-owned files course-owned: a student edit there
turns every later fix into mentor work.

Java files must already be **Spotless-formatted** (google-java-format): CI runs `spotlessCheck`
and a formatting failure fails the build. Format by assembling a repo and running `./gradlew
spotlessApply` there, then copy the files back.

## 4. `reference/`

The files a good student ends up with: the stub filled in, plus any student-owned file the
chapter touches (e.g. 0.1's `RobotContainer.java`). Copy the previous chapter's reference version
of a file before editing it. Clear, commented the way the course wants students to write. It must
pass every check, public and hidden, on every calibration seed.

## 5. `wrong/<name>/`

Each planted mistake is a full overlay (the files differ from the reference only by the mistake),
plus:

* `WRONG.yml`: `fails: ["<checkId>", ...]` = **exactly** the checks it fails (calibration and the
  end-to-end proof hold you to it) and `pattern: <id>` when the grader should recognize it;
* `README.md`: one line saying what's wrong.

At least two per chapter; one per check is better. 1.1 has `missing-inversion`,
`no-current-limit`, `coast-mode`, `slow-getters`. A mistake can legitimately fail a second check
(1.1's `missing-inversion` also fails `1.1.3-brake`, because deploy swings the arm the wrong way):
list it.

## 6. The scenarios package

`grader/src/main/java/frccourse/scenarios/<folder>/Scenarios.java`; the API is in
`grader/README.md`. Per scenario: mode, world features, the DS script with `mark(...)`s for the
moments metrics need, and the variations (`v.uniform`/`v.pick`/`v.chance`, nominal = public). Per
check: a metric returning a `Measurement` with a `window` (where to look), a `Graph` (measured vs
truth/setpoint, `limitLine` when the y axis is the measured quantity) and a `pattern` when the data
shows a known mistake. Guidelines from 1.1:

* Compare the robot's reading with truth allowing latency (`Metrics.maxLaggedError`); never
  require the robot's 20 ms samples to equal the 1 kHz truth.
* Currents: use a sustained peak (`Metrics.sustainedPeakAbs`, 100 ms), not a 1 ms spike from a
  rigid stop.
* Make a metric fail loudly (`+∞` with a `note`) when the scenario couldn't set up what it
  measures (1.1's brake check when the arm never swung down), instead of passing by accident.
* Leave ≥ 0.5 s after enable before measuring (the first enabled loop is slow, spike pitfall 6).
* Add `countRefreshesFrom(...)` for "one refresh per loop"-style contracts; put counters in
  **given** code for "don't call this slow thing" contracts and log them under `Course/...`.
* A chapter about logs can grade **AdvantageKit replay** instead of a simulation:
  `s.replay("materials/<log>.wpilog")` (grader/README.md "Replay mode"; 1.3 is the example). Every
  input of the source log is copied into the replayed log whether the code reads it or not, so
  grade what the code *does* with it: an output it computes, or a `Course/...` value given code
  logs (1.3's `Course/Arm/PositionDegrees`).
* Script moves so they don't trip given automation by accident (from 1.3 on, `ArmAutoStow` stows
  an arm left deployed for 2 s: move sets leave "deploy" out, `ArmMoves.NO_DEPLOY`; from 2.1 on it
  stows only an arm no command owns, so a command that holds the arm down isn't cancelled).
  Phase 2 scenarios wait on the world's state, not fixed times (`Phase2.home`, `start`,
  `startSafe`).
* Phoenix 6 requests default to `EnableFOC = true` and the simulator grants Pro: core code (the
  template's drive, 0.1 on) sends `withEnableFOC(false)`; only the Pro chapter turns it on. The Pro
  scan flags a FOC-capable request that doesn't turn it off.

Build: `cd course && ./gradlew build`.

## 7. Prove it (DESIGN §8 items 1–3)

One command does all of it (assembles start, reference and every wrong solution, grades each,
compares the failures with each WRONG.yml, prints a line per check with timings, exits 1 on any
mismatch):

```
cd course
PYTHONPATH=automation python tools/prove_chapter.py --chapter 1.1 --hidden --work $TMP/prove-1.1
```

What it runs, by hand, from `course/automation` (Python 3.11+, PyYAML), with scratch folders
outside the repo:

```
export PYTHONPATH=. PYTHONUTF8=1
python -m courseauto.assemble --upto 1.1 --stage start     --out $TMP/start --force
python -m courseauto.assemble --upto 1.1 --stage reference --out $TMP/ref   --force
python -m courseauto.assemble --upto 1.1 --stage start --wrong no-current-limit --out $TMP/w1 --force
cd $TMP/ref && ./gradlew -I <course>/gradle/course-init.gradle courseGrade -Pchapter=1.1 -Pset=public -Pout=$TMP/ref-out
                ./gradlew -I <course>/gradle/course-init.gradle courseGrade -Pchapter=1.1 -Pset=hidden -Pout=$TMP/ref-hidden
```

* **start**: your chapter's checks ✗ (that's where the student begins); earlier chapters' work
  intact.
* **reference**: every check ✓, public and hidden, and no Pro features in a core chapter (the
  scan flags Pro classes, an explicit `EnableFOC = true`, and FOC-capable requests that leave FOC at
  its default).
* **each wrong**: ✗ on exactly its `WRONG.yml` checks.
* Render the checklist from the results and read it, in both languages (this is what the PR
  comment will say; `--pr-body` adds the pain-box, proof and AI-box lines from a PR description):

  ```
  cd course
  python tools/render_checklist.py --chapter 1.1 --public $TMP/ref-out --hidden $TMP/ref-hidden --lang en
  python tools/render_checklist.py --chapter 1.1 --public $TMP/start-out --lang he \
      --pr-body chapters/ch1_1/materials/.github/pull_request_template.he.md
  ```

* Look at every graph (`<out>/graphs/*.png`): would a student see the problem?

`courseScenario -Pchapter=<id> -Pscenario=<name>` runs one scenario while you iterate; the run's
folder (`build/course/runs/...`) has `console.log`, `run.json`, `truth.csv` (every 10 ms) and
`robot.wpilog`.

## 8. Calibrate (DESIGN §8 item 2, plan 08 §6)

```
cd course
PYTHONPATH=automation python -m courseauto.calibrate --chapter 1.1 --runs 6 --wrong-runs 3 \
    --template ../template --work $TMP/calib
```

It writes `chapters/<folder>/calibration.json`, exits 1 on a calibration failure (reference not
all-pass, a wrong not failing what it names, stepped non-determinism, real-time overlap between
reference and wrong). Then:

1. copy each `proposedLimit` into chapter.yml (keep count limits like `0` exact; round to a
   readable number on the safe side of the proposal);
2. update the "What the grader checks" table on **both** docs pages;
3. commit chapter.yml, calibration.json and the docs together.

A few runs per seed is enough while building; the nightly `calibrate.yml` repeats it for every
chapter with 100 reference runs and up to 50 per wrong solution (the sequential stopping and
targeting described under "Prove on GitHub"), sharded into one job per chapter × state × batch of
runs (`python tools/ci_prove.py --nightly --chapters 1.4` runs it for one chapter on your branch).
It reports each chapter's calibration and plan 14's real-time gate, and limits get revisited from
that.

## Prove on GitHub

Steps 7 and 8 run on GitHub's free runners (4 cores, 16 GB, one job per chapter and per
calibration batch, in parallel) instead of your machine. From any checkout or worktree of the
course repo, on any branch, with `gh` logged in:

```
python tools/ci_prove.py --chapters 2.1,2.2               # prove_chapter.py --hidden per chapter
python tools/ci_prove.py --chapters 2.1 --calibrate       # + calibration (6 reference / 3 per wrong runs)
python tools/ci_prove.py --chapters all-changed           # what your branch changed since main
python tools/ci_prove.py --chapters 2.1 --template-dir ../template   # with your template commit
python tools/ci_prove.py --variance 50 --chapters 1.2     # plan 14's real-time variation gate
```

Variance ×50 is a nightly / release gate, not something to run on every change: the nightly
calibration runs the same gate for every chapter. Run it by hand when you change a real-time check,
its scenario or its limit, or before a release. It measures everything in that run (nothing is
reused from earlier runs) but spends where it matters: the reference always runs its 50; each wrong
solution grades only the checks its WRONG.yml names (their scenarios); and after its first 10 runs
a wrong solution stops if every check it targets is clear: its closest value is at least 5× the
reference's spread away from the reference and past the limit by at least 3× its own near-side
half-spread, or it had no value on any attempt (`courseauto.calibrate.early_stop`). A marginal pair runs all 50 (`--stop-after 0`:
every wrong solution runs all of them). The summary says which stopped early, at how many runs, and why.

It pushes your **committed** HEAD to `ci/<branch>-<sha>` (scratch branches, force-pushed), runs
`.github/workflows/prove.yml` (or `variance.yml`) from main against that ref, waits, and prints the
same lines `prove_chapter.py` prints, then the calibration lines (measured min … max per state,
proposed limit). Exit code 0 only if every chapter is PROVED (and calibrated); 1 = not proved;
3 = the result couldn't be read (GitHub API trouble; says nothing about the chapters): collect it
later with `python tools/ci_prove.py --fetch <run id>`. Every agent shares one token's 5000 API
calls an hour, so it polls the run once every 60-90 s and sleeps when the budget runs low; don't
add your own `gh run watch` loops. For a list of chapters it plans on your machine (needs PyYAML)
and the run is a single round of jobs, small chapters packed into one job; it then gathers the
jobs' `res-*` artifacts and writes the verdict itself (`--server-plan`, or `all-changed`, uses the
workflow's plan and report jobs, whose summary page has the tables and `prove-result` artifact has
`result.json`). A newer run of the same branch, chapters and mode cancels an older one still going.
`work-prove-<chapter>` has each state's results, graphs and logs. `--no-wait` just dispatches.
The reference is graded first and a reference that fails stops the chapter; the start state stops
at its first ✗, and only the reference's public grade runs the milestone regression line (which
must pass). The JDK follows what the ref's and the template's `build.gradle`
declare (17 on the 2026 stack, 25 on the 2027 port; `--java N` overrides), so the port proves the
same way: `python tools/ci_prove.py --chapters 0.1 --template-dir <the port's template worktree>`
(pushes it as a `ci/*` branch of robot-template). If your branch doesn't have
`tools/ci_prove.py` yet, run it from a main checkout's path: it works on the current directory.

## 9. The docs pages

`docs/CHAPTER-PAGE-GUIDE.md`, literally. English first, then Hebrew (same section ids, same check
ids, the "machine translation" note under the title). Every hint `link` anchor must exist in both.
Then:

```
cd course
python tools/render_robot_spec.py && python tools/check_docs.py && mkdocs build --strict -d site
```

## 10. Done when (DESIGN §8)

1. Materials apply cleanly onto the previous chapter's reference; the assembled repo builds
   (`./gradlew build` runs the spec tests too).
2. The reference passes every check, public and hidden (calibration OK, limits committed).
3. Each wrong solution fails exactly the checks its WRONG.yml names.
4. EN and HE pages, hints, rubric exist; `check_docs.py` and the strict MkDocs build pass.
5. Recorded in `STATUS.md`. "Played as a student" and "Hebrew checked by a person" stay open for
   the author.

## Phase 3–4 authoring notes (drive and vision)

The worlds: `world/README.md`, "Drivetrain (v3)" and "Vision (v4)". The working example of drive and
vision checks: `grader/.../scenarios/devtest` (+ `tools/devtest_drive_vision.py`, which also shows
how to run a scenario N times and read the spread).

**Given in the template** (students start Phase 3 with it): the CTRE swerve wrapped in AdvantageKit's
TalonFX-template IO (`Drive`, `Module`, `ModuleIOTalonFX`, `GyroIOPigeon2`, `PhoenixOdometryThread`),
the same code in REAL and SIM (the world drives the Phoenix devices); `DriveCommands.joystickDrive`
(field-relative from the robot's own heading, **no alliance flip**); `TunerConstants` with the
**nominal** values (wheel radius 0.0508 m, slip current 120 A, drive kV 0.81 / kP 0.2: catalog
guesses); `Drive.sysIdQuasistatic/Dynamic`, `getWheelRadiusCharacterizationPositions()`,
`getFFCharacterizationVelocity()`, `addVisionMeasurement(...)`; `vendordeps/maple-sim.json` (the
world's simulator; robot code never imports it); odometry starts at the scenario's intended start
pose in SIM (`CourseHooks.simStartPose()`). Logged: `Odometry/Robot` (the ghost),
`SwerveStates/*`, `Drive/Module<i>/*`, `Drive/Gyro/*`; truth `World/RobotPose3d`, `World/Drive/*`.

| Chapter | Materials add | Student writes | World features | Check against |
|---|---|---|---|---|
| 3.1 | the angle set for snap-to-angle; the pain variant | drive command with heading hold + snap, the alliance helper (all flipping lives here) | default drive | `Drive/HeadingDegrees` truth while strafing; red/blue: `DriverStationSim` alliance + mirrored truth |
| 3.2 | CANdle wrapper, the timed driver course, `DriverProfile`, `Automation` | control layer (curves, slow mode, LEDs, overrides); the arrival rumble is 2.2's | default | requested speeds (`SwerveChassisSpeeds/Setpoints`), `World.leds()`, arm truth |
| 3.3 | the characterization commands (AdvantageKit template's `feedforwardCharacterization` / `wheelRadiusCharacterization`, trimmed from the template), slip logging | gains, wheel radius, slip current limit in `TunerConstants` | default (`bumps` off) | `DriveTruth.of(spec)` (kS/kV/kA, wheel radius, slip current), `Drive/MaxSlipMps` on a launch, `DriveMetrics.maxPoseError(run, "Odometry/Robot", …)` |
| M3 | — | — | default | a 3 m square: odometry vs truth, end point |
| 4.1 | `vendordeps/photonlib.json` (`dev-v2027.0.0-alpha-2-90-g36248706`) + `AprilTag.json` + `CameraServer.json`, AdvantageKit's `VisionIO`/`VisionIOPhotonVision`, `src/main/deploy/course-field-tags.json` | camera transforms, the measurement pipeline | `vision(true)`, `driveOptions(o -> o.bumps(...))` for a 2:30 drift run | `DriveMetrics.poseError` over the run, with vs without vision |
| 4.2 | — | std-dev rules, rejection rules with logged reasons | `Fault.VisionBadFrames` (each kind), `CameraDead` | `world.vision().frames()` (every bad frame and when) vs the robot's logged rejections; no jump in `Odometry/Robot` |
| 4.3 | the shot script | the lookup table | default; `inPickupZone(null)` if it drives | `shot` events (the shot model already uses the true pose) |
| 4.4 | `vendordeps/PathplannerLibSystemCoreAlpha.json` (2027.0.0-alpha-4.1), `AutoBuilder.configure` in `PathPlannerSeam`, `src/main/deploy/pathplanner/` | autos, named commands, chooser | `startPoseNoise(...)`, `vision(true)` | truth path vs the path file; N runs on both alliances |
| 4.5 | — | drive-to-pose + gated shot | `vision(true)` | time-to-score from marks and `shot` events |

**True values for checks** (no simulation needed): `DriveTruth.of(RobotSpec.course())` (wheel
radius, drive/steer kS kV kA in the template's units, slip current, top speed), `CourseField.tags()`,
`CourseField.cameras(spec)` (`robotToCamera`), `VisionGeometry.visibleTags(...)`. During a run:
`run.world().mapleDrive()` (`trueValues()`, `distanceM()`, `maxSlipMps()`, `gyroYawDeg()`),
`run.world().nominalStartPose()`, `run.world().drive().startPose()` (the real, noisy one),
`run.world().vision().frames()`. The robot's logged Pose2d keys are readable as `<key>/x`, `/y`,
`/rotation` (the grader decodes `struct:Pose2d`); `DriveMetrics` compares them with truth, allowing
the one-loop lag.

**PathPlannerLib 2027.0.0-alpha-4.1** builds against the template (checked). As built, 4.4 keeps all of it
in a given `auto/PathPlannerSeam` (`configure(drive, AllianceFlip::isRed)`, `registerCommand`,
`auto`) and uses `Drive.getChassisVelocities()` (public in the 2027 template and 3.3/4.4 `Drive`):

```java
private static final double ROBOT_MASS_KG = 52.0;   // robot-spec robot.massKg
private static final double ROBOT_MOI = 6.41;       // m·(L²+W²)/12 for the 0.86 m bumpers (= the world's body)
private static final double WHEEL_COF = 1.2;        // robot-spec drivetrain.wheelCoefFriction
private static final RobotConfig PP_CONFIG =
    new RobotConfig(ROBOT_MASS_KG, ROBOT_MOI,
        new ModuleConfig(TunerConstants.FrontLeft.WheelRadius,
            TunerConstants.kSpeedAt12Volts.in(MetersPerSecond), WHEEL_COF,
            DCMotor.getKrakenX60Foc(1).withReduction(TunerConstants.FrontLeft.DriveMotorGearRatio),
            TunerConstants.FrontLeft.SlipCurrent, 1),
        getModuleTranslations());
// in the constructor:
FlippingUtil.fieldSizeX = 8.0;                      // the course field, not the season's
FlippingUtil.fieldSizeY = 6.0;                      // (+ symmetryType to match 3.1's helper)
AutoBuilder.configure(this::getPose, this::setPose, this::getChassisVelocities, this::runVelocity,
    new PPHolonomicDriveController(new PIDConstants(5.0, 0.0, 0.0), new PIDConstants(5.0, 0.0, 0.0)),
    PP_CONFIG, () -> /* 3.1's alliance helper */ false, this);
```

**Real time, drive**: script inputs (sticks) land at a random phase of the 20 ms robot loop, so a
metric that depends on *when* the robot started or stopped moving varies by up to one loop's travel
(≈ 9 cm at 4.3 m/s; the smoke test's final-x spread is 5.7 cm over 10 runs). Grade errors relative
to the truth of the same run (odometry vs truth, path-following error, heading error) rather than
absolute end positions, or end with the robot stopped by its own logic (drive-to-pose). Leave
≥ 0.5 s after enable before the first input.

## Conventions (keep the course consistent)

* **Units in names**: `PositionDegrees`, `VelocityDegPerSec`, `StatorCurrentAmps`, `HeightMeters`.
  Angles in degrees from horizontal, positive up. SI otherwise.
* **Log keys** the grader reads are fixed by the chapter that introduces them and never renamed:
  `Arm/PositionDegrees`, `Arm/VelocityDegPerSec`, `Arm/StatorCurrentAmps`, `Arm/SupplyCurrentAmps`,
  `Arm/AppliedVolts`, `Arm/TempCelsius` (1.1). World truth in the robot log: `World/...`. Course
  instrumentation: `Course/...`.
* **Controller layout**. Driver (port 0): left stick drive, right stick X turn, Start reset
  heading, right bumper (held) indexer (0.1), A arm deploy, Y arm stow (1.1), B / X / left bumper
  arm to 45° / 20° / 75° (1.2; from 2.4 the student's superstructure INTAKE / STOW / SHOOT_LOW),
  Back the M1 self-test (M1, the student's binding), left trigger intake and right trigger shoot
  (2.1, the student's), left stick click flywheel toggle (2.2, the student's), right stick click
  superstructure SHOOT_HIGH (2.4, the student's), POV up (held) snap to the nearest set angle
  (3.1, the student's), POV down slow mode on / off (3.2, the student's; a toggle because a held
  d-pad direction can't be combined with the held snap), POV left (held) aim and shoot from
  anywhere (4.3, the student's `ShootFromAnywhere`), POV right (held) auto-align and the gated
  shot (4.5, the student's `AutoAlign`). Operator (port 1): A / Y elevator low /
  high, X home, right bumper (held) manual up (1.4), Back the arm's SysId tests (1.5), left bumper
  (held) intake roller, B (held) shooter spin-up (the high shot's speed; from 5.1 `PrepareShot`: the
  selected shot at the shot table's speed), left / right trigger select the low / high shot
  (2.1), Start `Burst.low` (2.5, the student's), left stick click M2's whole cycle (`toggleOnTrue`,
  the student's), right stick click automation off / on and left stick Y the arm by hand (3.2,
  the student's; the manual arm asks the interlock too), POV up the given shot sweep (4.3, the
  student's binding). From 2.4 the given direct arm / elevator
  buttons and the auto-stow ask the student's interlock first; from 3.2 the auto-stow also stands
  down while `Automation` is off; from 4.3 / 4.5 so do the aim and auto-align. Free so far:
  operator POV down / left / right, right stick Y and X axes. Later chapters pick free buttons and document them in `MechanismBindings`' javadoc,
  `RobotContainer`'s javadoc and on their page. Grader scripts press the d-pad with
  `ds.pov(port, Xbox.POV_UP)` ... `Xbox.POV_CENTER`.
* **CAN IDs and every constant** come from `robot-spec.yml`; a spec test pins each given constants
  class to it.
* **Real time vs stepped**: if a check grades the Talon's onboard control, it's real time. If it
  grades coordination (commands, triggers, state), it's stepped, on the generic MotorIO.

## Which chapter introduces which file

What the template starts with, and who adds or changes each file. "Decided" rows are built;
"planned" rows are this file's proposal for the chapters not built yet (follow them unless the plan
says otherwise, and update this table when you build the chapter).

| File (under `src/main/java/frc/robot/` unless shown) | Introduced by | Edited by students in | Status |
|---|---|---|---|
| `build.gradle`, `settings.gradle`, `gradle/`, `gradlew*`, `vendordeps/` (Phoenix 6, AdvantageKit, commands v2, maple-sim for the world), `.wpilib/`, `.gitignore`, `AdvantageKit-License.md` | template | 5.4 (upgrade) | decided |
| `course.yml`, `.github/` (workflows, robot-run form, PR template) | template (setup_student fills it) | never | decided |
| `scripts/check-setup.ps1`, `.sh`, `scripts/setup-advantagescope.cmd`, `assets/Robot_CourseBot/` | template | never | decided |
| `Main.java`, `Robot.java` (AdvantageKit LoggedRobot, metadata RuntimeType/GitSHA/GitDirty, REAL/SIM/REPLAY) | template | never | decided |
| `Constants.java` (mode) | template; replaced by 1.3 materials (`simMode` reads `-Dcourse.simMode`, so the grader can start REPLAY headless) and 1.5 materials (`tuningMode`) | 1.5 (only `tuningMode`; must be `false` in a PR) | decided (1.3, 1.5) |
| `CourseHooks.java` (the only course hook) | template | never | decided |
| `BuildConstants.java` | generated (gversion, git-ignored) | never | decided |
| `RobotContainer.java` | template | 0.1 (indexer), 1.3 (builds the arm with its IO by mode, passes it to `MechanismBindings`), Pro (the Pro arm IO when `ProMode.enabled()`; core references can't name `ProMode`, so a Pro student keeps that line by hand), M1 (driver Back = `SelfTest.m1`; every later reference keeps it: M1 is the regression line), 2.1 (driver triggers = `Scoring`; `ArmIOMotorIO` in SIM when `steppedGrading()`), 2.2 (sensor triggers, the arrival action, left stick click `toggleOnTrue`), 2.3 (the `GamePieceTracker`), 2.4 (builds the `Superstructure`, `mechanisms.setInterlock(...)`, driver X / B / left bumper / right stick click = STOW / INTAKE / SHOOT_LOW / SHOOT_HIGH; the arrival action is rumble only), 2.5 (operator Start = `Burst.low`), M2 (operator left stick click `toggleOnTrue(Scoring.cycle(...))`), 3.1 (driver POV up = `DriveCommands.snapToNearest`, Start resets to `AllianceFlip.apply(Rotation2d.kZero)`), 3.2 (slow mode: a `boolean` flipped by driver POV down, read through a `Trigger` by every drive command; `Leds` default NO_PIECE, HAS_PIECE on 2.2's debounced `hasPiece`, MANUAL while automation is off; operator right stick click = `Automation.toggle`; operator left stick Y = `arm.manual(stick, superstructure::checkArm...)`), 3.3 (`DriveCharacterization.addTo(autoChooser, drive)`), M3 (the "Square Test" chooser option), 4.1 (builds `Vision` by mode, fed to `drive::addVisionMeasurement`), 4.3 (the `HighShot` lambda over `Scoring.shoot(..., alsoReady)`; driver POV left (held) = `ShootFromAnywhere`, operator POV up = `ShotSweep`), 4.4 (`PathPlannerSeam.configure(drive, AllianceFlip::isRed)`, the "Intake" / "Shoot" named commands, the chooser: "Do nothing" by default with its alert, "Two Piece", "Timed", then 3.3's and M3's options), 4.5 (driver POV right (held) = `AutoAlign.alignAndShoot`), M4 (the "AlignAndShoot" named command, the "Two Piece Vision" option), ... | decided (through M4) |
| `MechanismBindings.java` (given mechanisms + their buttons) | template (empty) | never: replaced whole by materials of 1.1, 1.2, 1.3, 1.4, 1.5 (operator Back = `ArmSysId.all()`, found by reflection until the student's `Arm` has `runCharacterization(double)`), 2.1 (keeps everything before it; adds the intake roller, shooter and `ShotSelector`, operator left bumper / B / triggers, and starts `CommandTimeline`), 2.4 (keeps 2.1's; every direct arm / elevator button and the auto-stow ask the `Interlock` first, a refusal runs nothing and is logged as `Superstructure/Refusals` / `Superstructure/RefusedReason`; driver B / X / left bumper are no longer bound here), 3.2 (keeps 2.4's; the auto-stow also waits for `Automation.enabled()`; `DriverCourse.install()`), 5.1 (keeps 2.4's; operator B (held) = `PrepareShot` for the selected shot instead of the fixed high-shot spin-up), ... | decided (template, 1.1–1.5, 2.1, 2.4, 3.2, 5.1) |
| `subsystems/drive/*`, `commands/DriveCommands.java`, `generated/TunerConstants.java`, `util/PhoenixUtil.java` (CTRE swerve wrapped in a drive IO, AdvantageKit-style; basic field-relative stick drive) | template (config applies retried 10 × 0.5 s, `getChassisVelocities()` public); 3.3 materials replace `Drive`, `Module` (steer characterization) and `ModuleIOTalonFX`; 4.4 materials replace `Drive` (3.3's, `getChassisVelocities()` public for PathPlanner) | 3.1, 3.2 (`DriveCommands`: heading hold, snap, the driver profile, the automation switch), 3.3 (`TunerConstants`: measured gains, wheel radius, slip current; student-owned from 3.3) | decided |
| `subsystems/indexer/IndexerConstants.java` | template; replaced by 2.1 materials (+ the CANrange) | never | decided |
| `subsystems/indexer/Indexer.java` (motor handle stub) | template; replaced by 2.1 materials (the given indexer on `MotorIO` + `PieceSensorIO`: same `run()` / `stop()`, plus `feed()`, `hasPiece()`, `velocityRps()`) | 0.1 | decided |
| `src/test/java/frc/robot/RobotSpecTest.java` | template; replaced by 3.3 materials (the wheel radius is the student's measured one, no longer pinned) | never | decided |
| `subsystems/arm/ArmConstants.java`, `ArmSlowReads.java` (instrumented), `src/test/.../ArmSpecTest.java` | 1.1 materials | never | decided |
| `subsystems/arm/Arm.java` (raw TalonFX stub, given `deploy()`/`stow()`) | 1.1 materials | 1.1 (config, signals), 1.2 (control: `public Command goTo(double)`, `deploy()`, `stow()` on Motion Magic; logs `Arm/SetpointDegrees`), 1.3 (split into IO: `Arm(ArmIO)`), 3.2 (`manual(DoubleSupplier stick, DoublePredicate allowed)`: the operator's override, every step asked of `allowed`) | decided |
| `subsystems/arm/ArmConstants.java` | 1.1 materials | never: replaced by 1.2 (target angles 45°/20°/75°) and 1.4 (CANcoder magnet offset, ratio) materials | decided |
| `subsystems/arm/ArmPidOnRio.java` (main-controller PID pain variant). 1.2's `MechanismBindings` runs it for every arm button until the student's `Arm` has a `goTo(double)` (a reflection check, so the start state builds); B/X/left bumper = 45°/20°/75° | 1.2 materials | never | decided (1.2) |
| `replay/arm-autostow.wpilog` (the misbehaving log, made by `tools/make_replay_log.py`) + `commands/ArmAutoStow.java` (bound by 1.3's `MechanismBindings`; logs `ArmAutoStow/Stow`; from 2.1's `MechanismBindings` on the binding fires only while no command owns the arm, so a scoring command waiting at the floor isn't cancelled; from 2.4's it also asks the interlock) | 1.3 materials | 1.3 task 4 (the fix) | decided (1.3; gate 2.1, 2.4) |
| `subsystems/arm/ArmIO.java` (+ `@AutoLog ArmIOInputs` with fixed fields `connected, positionDegrees, velocityDegPerSec, appliedVolts, statorCurrentAmps, supplyCurrentAmps, tempCelsius, setpointDegrees`), `ArmIOTalonFX.java`, the replay IO (`new ArmIO() {}`) | 1.3 reference (students write them) | 1.4 (`ArmIOTalonFX`: CANcoder) | decided (1.3) |
| `util/MotorIO.java` (+ `@AutoLog MotorIOInputs`, `MotorIO.create(canId)` by mode), `util/MotorIOTalonFX.java` (generic, method names per `grader/README.md` "Stepped mode"; config calls retried) | 1.4 materials (handed over after 1.3, not 1.3's reference); `MotorIOTalonFX` replaced by 5.1 materials (the same + `configure()` counted as `Course/Perf/ConfigApplies` and 15 ms long in sim) | never | decided (1.4, 5.1) |
| `subsystems/elevator/ElevatorConstants.java`, `Elevator.java` on `MotorIO` (stub: config, moves, `manualUp()`, empty `home()`, logs `Elevator/HeightMeters`, `Elevator/Homed`, `Elevator/HomingFault`); `src/test/.../ElevatorSpecTest.java`; operator controller (port 1) bindings: A low, Y high, X home, right bumper manual up | 1.4 materials | 1.4 (follower, homing, soft limits, refusal, fault) | decided (1.4) |
| `pro/ProMode.java` (Pro on only for the Pro chapter's scenarios, `-Dcourse.pro=true`, or a licensed real robot) | Pro materials | never | decided (Pro) |
| `pro/ArmIOTalonFXPro.java` (FusedCANcoder + FOC; the core chapters' Pro scan skips `frc/robot/pro/`) | Pro reference (students write it) | Pro | decided (Pro) |
| `util/LoggedTunableNumber.java` (6328-style; NT under `/Tuning/` only in tuning mode), `commands/ArmSysId.java` (the four tests in a safe 20°–100° range, `Arm/SysIdState`) | 1.5 materials | never | decided (1.5) |
| arm code: `Arm.runCharacterization(double)`, tunable kP/kD/Motion Magic pushed on change, SysId-fitted Slot 0 (1.5); debounced `Arm/Connected` from `CanBus.status`, the disconnect `Alert`, hold-on-enable (1.6) | 1.5, 1.6 reference (students write it) | 1.5, 1.6 | decided (1.5, 1.6) |
| `util/CanBus.java` (`status(canId, refreshStatus)`: unchanged on a robot, `RxTimeout` in sim while the world has the device unplugged; world/README.md "Faults") | 1.6 materials | never | decided (1.6) |
| `robot-prep/quiz.md`, `robot-prep/quiz.he.md` (multiple choice, `<!-- qN:x -->` markers) | Robot prep materials | Robot prep | decided |
| `commands/SelfTest.java` (`SelfTest/Step`: home, elevator, arm, moves, sysid, done) + its binding (driver Back) in `RobotContainer` | M1 reference (students write it) | M1 | decided (M1) |
| `robot-logs/reference-robot-m1.wpilog` (perturbed-sim stand-in, `tools/make_robot_log.py`) + `robot-logs/README.md` | 1.7 materials | never | decided (1.7) |
| `subsystems/leds/*` (CANdle; reports its colour to `World.leds()` in sim; logs `Leds/Color`) | 3.2 materials | never (3.2 binds it) | decided (3.2) |
| `commands/SnapAngles.java` (0°, 90°, 180°, 270°) | 3.1 materials | never | decided (3.1) |
| `util/AllianceFlip.java` (`isRed()`, `apply(...)` for points, rotations, poses: all flipping lives here; read every call, never cached; 4.4's PathPlanner flip uses it) | 3.1 materials (stub with fixed names) | 3.1 | decided (3.1) |
| `DriverProfile.java` (deadband, exponent, acceleration limit, slow-mode scale), `commands/DriverCourse.java` (the timed driver course, SIM only, `DriverCourse/LapSeconds`), `util/Automation.java` (the automatic-features switch, `Automation/Enabled`) | 3.2 materials | never | decided (3.2) |
| `commands/DriveCharacterization.java` (drive / steer feedforward and wheel radius runs, the launch test, in the auto chooser) | 3.3 materials | never | decided (3.3) |
| `commands/SquareTest.java` (stub: `NAME`, `m3(drive)`, `side(n)`, `done()`; logs `SquareTest/Side`, `SquareTest/Done`) | M3 materials | M3 | decided (M3) |
| `subsystems/arm/ArmIOMotorIO.java` (the arm on `MotorIO` for the grader's stepped runs, `steppedGrading()`; implements 1.5's `setVoltage` / `setPid` / `setMotionMagic`) | 2.1 materials | never | decided (2.1) |
| `subsystems/intake/*` (`IntakeRoller`, `IntakeConstants`), `subsystems/indexer/PieceSensorIO.java` (the CANrange behind an IO; the world's sensor in stepped runs) | 2.1 materials | never | decided (2.1) |
| `subsystems/shooter/*` (`Shooter`: two Krakens, open-loop `spinUp(rpm)`, `atSpeed()`; `ShooterConstants`) | 2.1 materials; `Shooter.java` replaced by 5.1 materials (a teammate's version of 2.5's reference: the leader's configuration applied in `periodic()` while it spins, `setGoalRpm(rpm)` for `PrepareShot`) | 2.5 (`Shooter.java`: velocity control on the Talon, kS / kV / kP, the debounced `ready()` gate, `Shooter/GoalRpm`, `Shooter/Ready`), 5.1 (configure once at boot, `LoopTrace/...` sections) | decided (2.1, 2.5, 5.1) |
| `commands/ShotSelector.java` (operator triggers, `ShotSelector/High`), `util/CommandTimeline.java` (`Commands/<name>`, `CommandStarts/<name>`), `src/test/java/frc/robot/Phase2SpecTest.java` | 2.1 materials | never | decided (2.1) |
| `commands/Scoring.java` (stub: `intake`, `shoot`, `shootSelected`) | 2.1 materials | 2.1, 2.3 (asks the tracker), 2.4 (moves through the superstructure), 2.5 (waits for `shooter.ready()`), M2 (`cycle`: intake, hold `HOLD_S`, the selected shot), 4.3 (`shoot(..., BooleanSupplier alsoReady)`: the feed also waits for it; the old `shoot` passes `() -> true`) | decided (2.1–M2, 4.3) |
| `commands/FlywheelToggle.java` (the boolean-field toggle pain), `util/Feedback.java` (`pieceArrived`: rumble + `Feedback/PieceArrivals`) | 2.2 materials | never | decided (2.2) |
| `src/test/java/frc/robot/SimTime.java` (simulated time for unit tests), `teammate/GamePieceTracker.java.txt` (a teammate's breaking change, task 5) | 2.3 materials | never | decided (2.3) |
| `gamepiece/*` (`GamePiece` enum, `ShotSetpoint` record, `GamePieceTracker`) + `src/test/java/frc/robot/gamepiece/*` (4+ tests on `SimTime`) | 2.3 reference (students write them) | 2.3 | decided (2.3) |
| `superstructure/Interlock.java` (`checkArm(deg)` / `checkElevator(m)`: empty = allowed, else why; `Interlock.NONE`) | 2.4 materials | never | decided (2.4) |
| `superstructure/Superstructure.java` (named `Goal`s, safe routes as commands that require the arm and the elevator, implements `Interlock`) | 2.4 reference (students write it) | 2.4 | decided (2.4) |
| `commands/Burst.java` (`low(shooter, indexer)`: a magazine shot at the low shot's speed; given waiting only once) | 2.5 materials | 2.5 (every ball waits for `ready()`) | decided (2.5) |
| `util/LoopTracer.java` (`LoopTrace/<section>Ms`), `util/ShotTable.java` (reads `src/main/deploy/shot-table.json`; `Course/Perf/ShotTableLoads`, 10 ms in sim) + `src/main/deploy/shot-table.json` | 5.1 materials | never | decided (5.1) |
| `commands/PrepareShot.java` (operator B: spin up for the selected shot at the table's speed; the materials read the table every `execute()`) | 5.1 materials | 5.1 (the table read once, at boot) | decided (5.1) |
| `bugs/*` (`HopperDepth`, `TurnLimit`, `RobotState`: FRC 6328 excerpts at their buggy commits, MIT, `package-info.java`) + test stubs `src/test/java/frc/robot/bugs/*Test.java`; graded through `studentTests:` | 5.2 materials | 5.2 (the fixes, a test per excerpt, the generic helper `Cases.java`) | decided (5.2) |
| `vendordeps/photonlib.json` (`dev-v2027.0.0-alpha-2-90-g36248706`), `AprilTag.json`, `CameraServer.json`, `subsystems/vision/VisionIO.java` / `VisionIOPhotonVision.java` (cameras `front` / `back`, REAL = SIM), `FieldTags.java`, `src/main/deploy/course-field-tags.json`, `src/test/.../VisionSpecTest.java` | 4.1 materials | never | decided (4.1) |
| `subsystems/vision/Vision.java`, `VisionConstants.java` (camera mounts, the measurement pipeline stamped with the capture time) | 4.1 materials (stubs) | 4.1, 4.2 (`VisionTrust` std devs and rejections, logged through the given `VisionDecisionLog` / `RejectReason` / `VisionLimits`), 4.5 (`secondsSinceAccepted()`) | decided (4.1, 4.2, 4.5) |
| `commands/HighShot.java` (how Phase 4 asks for the high shot: `at(rpm, alsoReady)`, `at(rpm)`, `at(DoubleSupplier)` deferred), `commands/ShotSweep.java`, `subsystems/shooter/ShotConstants.java` (the goal, the sweep's RPMs) | 4.3 materials | never (the student makes a `HighShot` in `RobotContainer`) | decided (4.3) |
| `subsystems/shooter/ShotTable.java` (distance → RPM; the grader calls `rpmFor`), `commands/ShootFromAnywhere.java` (aim + the table's shot; stands down while automation is off). Not 5.1's `util/ShotTable` (the low / high shots' speeds from `shot-table.json`) | 4.3 materials (stubs) | 4.3 | decided (4.3) |
| `vendordeps/PathplannerLibSystemCoreAlpha.json` (2027.0.0-alpha-4.1), `auto/PathPlannerSeam.java` (the only PathPlannerLib import: `configure`, `registerCommand`, `auto`), `commands/TimedAuto.java` (the pain), `src/main/deploy/pathplanner/settings.json`; `Drive.java` replaced by 3.3's with `getChassisVelocities()` public | 4.4 materials | 4.4 (`src/main/deploy/pathplanner/**`: paths and autos), M4 ("Two Piece Vision") | decided (4.4, M4) |
| `commands/AutoAlignConstants.java` (the scoring pose, tolerances, vision freshness), `commands/AutoAlign.java` (stub: drive-to-pose, gates logged as `AutoAlign/Gates/*`, `AutoAlign/Ready`, the gated `HighShot`; stands down while automation is off) | 4.5 materials | 4.5 | decided (4.5) |
| `src/main/deploy/sim-config.json` (the arm's mass, centre of mass, friction, viscous drag, gearbox efficiency; read only by 1.7's check) | 1.7 materials | 1.7 | decided (1.7) |
