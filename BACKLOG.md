# Backlog

Work set aside to ship the course, plus completed CI speed-ups and remaining human-review items.

## CI speed: done and on `main`

- The regression line runs once, not for every state.
- Expected ✗ are not re-run, and the start state stops at its first ✗.
- Plan and report on the client, fewer queue waits, superseded runs are cancelled.
- M1 ends its self-test when it's done.
- Small chapters share one prove job.
- Dependency downloads retry on HTTP 429 and 5xx.
- Logic-only checks in 3.2, 5.3 and 2.5 moved to stepped mode.
- Student grading: hidden scenarios only when the PR is ready for review and public passes, a checklist preview, and continuous `course-ops` polling.
- Calibration and variance efficiency (`calibeff`, merged `59117530`): wrong solutions run only their `WRONG.yml` scenarios, sequential stopping cuts `2.5` ×20 wrong runs 51% (`296 → 145`, `12.9 min`, `0` unsure), sharded nightly calibration, nightly ×50 variance gate.
- Opt-in Linux `libfaketime` time dilation (`timewarp`, merged `fb7545bb`): `-Ptimewarp=N`, `tools/timewarp/cwshim.c`, pinned `libfaketime` sha256. Default stays `1` (`2.5` ×20 stalls at `×2`); opt-in `--timewarp 2` halves `1.2` (`74s → 34s`), `3.3` (`3m41s`), and `5.3` (`8m33s`).
- Two-tier stepped fidelity infrastructure (`twotier`, merged `4469965d`): `TalonBench`, `SteppedDrive`, `Motor.krakenX60Trapezoidal()`, `fidelity.yml`, `ci_prove --fidelity`. First 2027 sweep (`48738505024`) showed 100% verdict agreement on `1.4, 2.5, 3.1, 3.2, 3.3, 5.1, 5.3` at 2.5–4× speedup.
- Side-by-side JVMs (`-Pparallel`): A/B tested on 4-vCPU `ubuntu-latest` (`1.2` and `2.5` ×20 at `parallel=2`). Stalls jumped 8.5–14× and `2.5` hit 2 `unsure`; default stays `cores / 4` (`1` on 4-vCPU CI, `>= 2` on 8+ core workstations).

Measured: 5.3's proof went from 34 to 10.6 min, 3.2's from 9.1 to 3.9, 2.5's from 13.4 to 5.5, and a full 31-chapter prove on `main` (`48738536584`) completes in **45.2 min** (31/31 ALL PROVED).

## Future CI speed-ups (optional)

| Item | State | What's left |
|---|---|---|
| Enable two-tier student pushes (stepped on push, real Phoenix on PR gate) | Fidelity harness + `TalonBench` + nightly `fidelity.yml` are on `main` | Verify remaining 2027 chapters in `fidelity.yml` (after `M1` `w.timeUs()` fix and retry props) before opting chapters into stepped push grading |
| More checks moved to stepped mode | 3.2, 5.3 and 2.5 are done | 1.6, 5.3.1, M1 complete / sysid / safe, 5.1 trace / config / file |
| Prebuilt grader and world jars | An idea only (author jobs already leave runners for students) | |

Decided against (author's call): caching grading results or measurements, for example re-judging from stored values or
a cached baseline series. It invites hard-to-debug stale results. The Gradle dependency cache is fine.

Ruled out: several simulated robots in one JVM. HAL, DriverStation, the scheduler and the Logger are process-wide singletons.

Background: Phoenix 6's simulated TalonFX follows wall time. `SimHooks.pauseTiming` / `stepTiming` don't advance it, so
any check that needs real Phoenix runs in real time. Stepped mode uses the course's own Talon model instead.
Experimental measurements (`phoenixstep`, `libfaketime` time dilation, baseline CI profiling) are recorded in `EXPERIMENTS.md`.

## Needs a person

- **Claude API key**, if you want AI review on student PRs:
  `gh secret set ANTHROPIC_API_KEY --env course-ops --repo Pulse-11905/frc-course`.
- **A human review of the Hebrew text** (`docs/he/`, glossary in `docs/HE-GLOSSARY.md`).
- **Real hardware details**: CAN IDs, gear ratios and camera mounts of the team's robot, for `robot-spec.yml`.
- **Real robot logs** to replace the recorded sim logs in the log-replay chapters.
