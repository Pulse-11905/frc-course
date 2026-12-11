# Backlog

Work set aside to ship the course. Every item below is parked on a branch on `origin` (`parked/*`), so nothing is lost by
deleting local checkouts. Merge one by rebasing it on `main`, proving it (`tools/ci_prove.py`) and opening a PR.

## CI speed: done and on `main`

- The regression line runs once, not for every state.
- Expected ✗ are not re-run, and the start state stops at its first ✗.
- Plan and report on the client, fewer queue waits, superseded runs are cancelled.
- M1 ends its self-test when it's done.
- Small chapters share one prove job.
- Dependency downloads retry on HTTP 429 and 5xx.
- Logic-only checks in 3.2, 5.3 and 2.5 moved to stepped mode.
- Student grading: hidden scenarios only when the PR is ready for review and public passes, a checklist preview, and continuous `course-ops` polling.

Measured: 5.3's proof went from 34 to 10.6 min, 3.2's from 9.1 to 3.9, and 2.5's from 13.4 to 5.5.

## Parked CI speed-ups

| Item | Branch | State | What's left |
|---|---|---|---|
| Side-by-side scenario JVMs | already on `main` as a mechanism (`-Pparallel`, start barrier); the default stays 1 | The A/B (variance at parallel 1 vs 2 vs 3 on 1.2, 2.5, 3.3) was dispatched but never collected | Run the A/B. If the verdicts and value spreads match, raise the default. Expected ÷2–2.5 on real-time chapters |
| Calibration and variance efficiency | `parked/calibeff` | Built: a wrong solution runs only its scenarios, sequential stopping, sharded nightly calibration, variance ×50 as a nightly gate | Prove it once and merge |
| Time dilation (libfaketime ×2–×4 for real-time Phoenix scenarios) | `parked/timewarp` | `-Ptimewarp=N`, `tools/timewarp/cwshim.c` (fixes `pthread_cond_clockwait`), pinned libfaketime by sha256. Works at ×2 and ×4 on Linux; ×8 degrades | Variance A/B at ×1, ×2 and ×4 on the real-time chapters, then turn on ×2 |
| Two-tier grading (stepped course Talon model for pushes, real Phoenix as the gate, a nightly fidelity check) | `parked/twotier` | Fidelity harness, Talon bench, `fidelity.yml`, `ci_prove --fidelity` | Run the nightly fidelity on every chapter and fix the drifts. A student push would drop from about 5 to about 1.5 min |
| More checks moved to stepped mode | none | 3.2, 5.3 and 2.5 are done | 1.6, 5.3.1, M1 complete / sysid / safe, 5.1 trace / config / file |
| Prebuilt grader and world jars | none | An idea only (author jobs already leave runners for students) | |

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
