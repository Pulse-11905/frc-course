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
`[1001, 1002, 1003]`, to keep CI time down), `robotLimit` on a check (milestone robot runs). Rules:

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
* **reference**: every check ✓, public and hidden.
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

A few runs per seed is enough while building; the nightly `calibrate.yml` repeats it with 100
reference runs and 50 per wrong, and limits get revisited from that.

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

## Conventions (keep the course consistent)

* **Units in names**: `PositionDegrees`, `VelocityDegPerSec`, `StatorCurrentAmps`, `HeightMeters`.
  Angles in degrees from horizontal, positive up. SI otherwise.
* **Log keys** the grader reads are fixed by the chapter that introduces them and never renamed:
  `Arm/PositionDegrees`, `Arm/VelocityDegPerSec`, `Arm/StatorCurrentAmps`, `Arm/SupplyCurrentAmps`,
  `Arm/AppliedVolts`, `Arm/TempCelsius` (1.1). World truth in the robot log: `World/...`. Course
  instrumentation: `Course/...`.
* **Controller layout** (driver, port 0): left stick drive, right stick X turn, Start reset
  heading, right bumper (held) indexer (0.1), A arm deploy, Y arm stow (1.1). Later chapters pick
  free buttons and document them in `MechanismBindings`' javadoc and on their page.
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
| `build.gradle`, `settings.gradle`, `gradle/`, `gradlew*`, `vendordeps/` (Phoenix 6, AdvantageKit, commands v2), `.wpilib/`, `.gitignore`, `AdvantageKit-License.md` | template | 5.4 (upgrade) | decided |
| `course.yml`, `.github/` (workflows, robot-run form, PR template) | template (setup_student fills it) | never | decided |
| `scripts/check-setup.ps1`, `.sh`, `scripts/setup-advantagescope.cmd`, `assets/Robot_CourseBot/` | template | never | decided |
| `Main.java`, `Robot.java` (AdvantageKit LoggedRobot, metadata RuntimeType/GitSHA/GitDirty, REAL/SIM/REPLAY) | template | never | decided |
| `Constants.java` (mode) | template | never | decided |
| `CourseHooks.java` (the only course hook) | template | never | decided |
| `BuildConstants.java` | generated (gversion, git-ignored) | never | decided |
| `RobotContainer.java` | template | 0.1 (indexer), then any chapter that binds its own commands (2.1, 2.2, 3.2, ...) | decided |
| `MechanismBindings.java` (given mechanisms + their buttons) | template (empty) | never: replaced whole by materials of 1.1, 1.2, 1.4, 2.1, ... | decided (template, 1.1) |
| `subsystems/drive/*`, `commands/DriveCommands.java`, `generated/TunerConstants.java`, `util/PhoenixUtil.java` (CTRE swerve wrapped in a drive IO, AdvantageKit-style; basic field-relative stick drive) | template | 3.1 (drive command, alliance helper), 3.3 (characterization, limits) | decided |
| `subsystems/indexer/IndexerConstants.java` | template | never | decided |
| `subsystems/indexer/Indexer.java` (motor handle stub) | template | 0.1 | decided |
| `src/test/java/frc/robot/RobotSpecTest.java` | template | never | decided |
| `subsystems/arm/ArmConstants.java`, `ArmSlowReads.java` (instrumented), `src/test/.../ArmSpecTest.java` | 1.1 materials | never | decided |
| `subsystems/arm/Arm.java` (raw TalonFX stub, given `deploy()`/`stow()`) | 1.1 materials | 1.1 (config, signals), 1.2 (control), 1.3 (split into IO) | decided (1.1) |
| `subsystems/arm/ArmPidOnRio.java` (main-controller PID pain variant), stall bindings in `MechanismBindings` | 1.2 materials | never | planned |
| the misbehaving log + `commands/ArmAutoStow.java` | 1.3 materials | 1.3 task 4 (the fix) | planned |
| `subsystems/arm/ArmIO.java`, `ArmIOTalonFX.java`, `ArmIOInputs` (`@AutoLog`), replay IO | 1.3 reference (students write them) | 1.4+ | planned |
| `util/MotorIO.java`, `util/MotorIOTalonFX.java` (generic, method names per `grader/README.md` "Stepped mode") | 1.4 materials (handed over after 1.3) | never | planned |
| `subsystems/elevator/*` on `MotorIO` | 1.4 materials | 1.4 (follower, homing) | planned |
| `util/LoggedTunableNumber.java`, SysId hookup | 1.5 materials | 1.5 | planned |
| `subsystems/leds/*` (CANdle; reports its colour to `World.leds()` in sim) | 3.2 materials | 3.2 | planned |
| intake roller, indexer `feed()`/`hasPiece()`, shooter `spinUp()`, elevator `low()`/`high()` on `MotorIO` | 2.1 materials (replacing the student's 0.1 indexer by the given one) | 2.x coordination only | planned |
| `vendordeps/photonlib.json` + vision IO | 4.1 materials | 4.1, 4.2 | planned |
| `vendordeps/PathplannerLib.json`, `src/main/deploy/pathplanner/` | 4.4 materials | 4.4 | planned |
| `src/main/deploy/sim-config.json` (1.7's fitted parameters, read only by 1.7's checks) | 1.7 materials | 1.7 | planned |
