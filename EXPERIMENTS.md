# Simulation & CI Speed Experiments

Summary of experiments run during course development (2026-12-10 – 2026-12-11) to investigate why CTRE Phoenix 6 simulation runs in wall-clock time and how to speed up CI proving/calibration without caching grading results. All four tracks (`-Pparallel` A/B, `calibeff`, `timewarp`, and `twotier` fidelity) were evaluated on WPILib 2027 and merged onto `main` with their measured defaults (see `BACKLOG.md`).

---

## 1. Phoenix 6 `SimHooks` stepping (`phoenixstep` / `phoenixstep27`)

**Question:** Can CTRE Phoenix 6's simulated `TalonFX` be driven faster than real time using WPILib `SimHooks.pauseTiming()` / `SimHooks.stepTiming()`?

**Method:** Minimal standalone harness stepping a 2.5 s simulated arm move with `SimHooks` paused vs. real-time (`A-0` real time, `B0-*` / `D0-*` stepped with 0 ms sleep, `B5`/`B20` stepped with 5/20 ms sleep, `B1`/`D1-*` stepped 1:1 with 1 ms sleep, `C100`/`C1000` slower than real time), tested on both WPILib 2026 + Phoenix 6 26.3.1 (`phoenixstep`) and WPILib 2027 + Phoenix 6 26.70.0-alpha-2 (`phoenixstep27`).

**Measured results (2.5 s sim duration):**

| Stack | Run | `sim` (s) | `wall` (s) | `ctreClock` (s) | `posSignalTs` (s) | `voltUpdates` | Median `sim` interval (ms) | Median `wall` interval (ms) |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| 2026 (26.3.1) | `A-0` (real time) | 2.498 | 2.498 | 2.498 | 2.499 | 691 | 1.77 | 1.77 |
| 2026 (26.3.1) | `B0-0` (0 ms sleep) | 2.499 | 0.031 | 0.031 | 0.030 | 8 | 269.00 | 1.49 |
| 2026 (26.3.1) | `B5-0` (5× faster) | 2.499 | 0.499 | 0.499 | 0.500 | 285 | 7.00 | 1.40 |
| 2026 (26.3.1) | `B20-0` (20× faster) | 2.499 | 0.125 | 0.125 | 0.124 | 61 | 30.00 | 1.50 |
| 2026 (26.3.1) | `D0-0..9` (10 runs, 0 ms) | 2.499 | 0.015–0.020 | 0.015–0.020 | 0.013–0.020 | 5–10 | 233–363 | 1.48–1.66 |
| 2026 (26.3.1) | `D1-0..9` (10 runs, 1:1) | 2.499 | 2.498–2.499 | 2.498–2.499 | 2.498–2.501 | 658–700 | 2.00 | 1.99–2.00 |
| 2026 (26.3.1) | `PF-0` (paused, fast) | 2.499 | 0.017 | 0.017 | 0.016 | 0 | — | — |
| 2027 (26.70-a2) | `A-0` (real time) | 2.497 | 2.497 | 2.497 | 2.512 | 722 | 1.68 | 1.68 |
| 2027 (26.70-a2) | `B0-0..2` (0 ms sleep) | 2.499 | 0.473–0.487 | 0.473–0.487 | 0.475–0.488 | 217–231 | 10.00 | 1.57–1.98 |
| 2027 (26.70-a2) | `B1-0..2` (1:1) | 2.499 | 2.498–2.499 | 2.498–2.499 | 2.499–2.500 | 634–665 | 2.00 | 2.00 |
| 2027 (26.70-a2) | `C1000-0` (slow) | 2.499 | 4.827 | 4.827 | 4.826 | 843 | 1.00 | 2.47 |

**Conclusion:** On both 2026 and 2027, CTRE's internal clock (`ctreClock`) and signal timestamps (`posSignalTs`) track OS wall-clock time, not WPILib's paused/stepped sim clock. Stepping faster than 1:1 starves the simulated TalonFX control loop (updating every ~1.5–2 ms wall regardless of `SimHooks`). Therefore, any check requiring real Phoenix 6 must run in real time (guarded by `HostStalls` / `PhoenixWatch`), while logic-only checks use the course's stepped `SteppedTalon` model.

---

## 2. Linux `libfaketime` time dilation (`faketime/r2`, branch `parked/timewarp`)

**Question:** Can `LD_PRELOAD` time dilation speed up real-time Phoenix 6 scenarios on Linux CI runners without breaking trajectories or hanging JVM shutdown?

**Method:** Tested `libfaketime` 0.9.10-2.1 on Linux (`FAKETIME="+0 xN"`, `FAKETIME_NO_CACHE=1`), comparing plain `libfaketime` (`ft-*`), `FAKETIME_DONT_FAKE_MONOTONIC` (`ft-x2-dontFakeMono`), and `libfaketime` paired with a small C shim (`tools/timewarp/cwshim.c` on `parked/timewarp`) that fixes `pthread_cond_clockwait`.

**Key findings:**
- Plain `libfaketime` (`ft-x1`, `ft-x2`) hangs on JVM shutdown (`exitHang=1`, killed at 25 s timeout with `rc=-9`) and produces 0 voltage updates.
- Setting `FAKETIME_DONT_FAKE_MONOTONIC` eliminates the hang, but defeats time dilation (`realSpeedup=0.9978`, `loopRealSec=2.505 s`). **Never set `FAKETIME_DONT_FAKE_MONOTONIC`.**
- With `cwshim.c` + `FAKETIME="+0 xN"` + `FAKETIME_NO_CACHE=1`, `shim-x2` and `shim-x4` complete cleanly with zero hangs and trajectories matching native within ~4 ms; `shim-x8` degrades (`voltUpd` drops from ~835 to 647, `voltMedSimMs` doubles from 1.00 to 1.98 ms, `settled1deg` shifts from 0.784 s to 0.802 s).

**Measured table (`faketime/r2/summary.md`):**

| metric | native | ft-x1 | ft-x2 | ft-x2-dontFakeMono | shim-x1 | shim-x2 | shim-x4 | shim-x8 |
|---|---|---|---|---|---|---|---|---|
| completed | 1 [1..1] | 1 [1..1] | 1 [1..1] | 1 [1..1] | 1 [1..1] | 1 [1..1] | 1 [1..1] | 1 [1..1] |
| exitHang | 0 [0..0] | 1 [1..1] | 1 [1..1] | 0 [0..0] | 0 [0..0] | 0 [0..0] | 0 [0..0] | 0 [0..0] |
| realSpeedup | 0.9998 [0.9998..0.9999] | 0.9998 [0.9998..0.9998] | 1.999 [1.999..1.999] | 0.9978 [0.9977..0.9979] | 0.9998 [0.9998..0.9998] | 1.999 [1.999..1.999] | 3.997 [3.997..3.997] | 7.989 [7.989..7.989] |
| procWall | 4.636 [4.593..4.789] | 25.01 [25.01..25.01] | 25.01 [25.01..25.01] | 5.039 [5.004..5.074] | 4.601 [4.59..4.605] | 2.434 [2.415..2.448] | 1.349 [1.342..1.357] | 0.7832 [0.7778..0.7863] |
| loopRealSec | 2.507 [2.5..2.531] | 2.501 [2.501..2.501] | 1.25 [1.25..1.25] | 2.505 [2.505..2.506] | 2.5 [2.5..2.5] | 1.251 [1.251..1.251] | 0.6255 [0.6254..0.6255] | 0.3129 [0.3129..0.3129] |
| simSec | 2.506 [2.5..2.531] | 2.5 [2.5..2.5] | 2.5 [2.5..2.5] | 2.5 [2.5..2.5] | 2.5 [2.5..2.5] | 2.5 [2.5..2.5] | 2.5 [2.5..2.5] | 2.5 [2.5..2.5] |
| profileDone | 0.8427 [0.84..0.849] | - | - | 0.844 [0.8396..0.8484] | 0.8458 [0.84..0.85] | 0.8482 [0.847..0.849] | 0.8464 [0.845..0.847] | 0.8606 [0.8582..0.8622] |
| settled1deg | 0.7843 [0.781..0.791] | - | - | 0.785 [0.78..0.79] | 0.7874 [0.781..0.793] | 0.79 [0.789..0.791] | 0.7882 [0.786..0.789] | 0.8015 [0.8002..0.8032] |
| finalDeg | 71.14 [-3.97..89.92] | -21.78 [-21.78..-21.78] | -21.78 [-21.78..-21.78] | 89.92 [89.92..89.92] | 89.92 [89.92..89.92] | 89.92 [89.92..89.92] | 89.92 [89.92..89.92] | 89.92 [89.92..89.92] |
| voltUpd | 661.4 [2..842] | 0 [0..0] | 0 [0..0] | 445.5 [401..490] | 834.2 [818..852] | 836.2 [821..852] | 763.6 [759..769] | 647 [639..654] |
| voltMedSimMs | 1.013 [1..1.064] | - | - | 2.342 [2..2.684] | 1 [1..1] | 1 [1..1] | 1.003 [1.002..1.004] | 1.984 [1.979..1.988] |
| loopP99Ms | 1.016 [1.009..1.019] | 1.018 [1.017..1.019] | 1.041 [1.03..1.052] | 6.226 [6.009..6.442] | 1.017 [1.016..1.018] | 1.034 [1.029..1.039] | 1.064 [1.053..1.069] | 1.192 [1.175..1.203] |
| notifMaxMs | 20.04 [20.02..20.06] | - | - | 25.93 [22.84..29.01] | 20.04 [20.03..20.05] | 20.1 [20.08..20.13] | 20.19 [20.14..20.25] | 20.38 [20.31..20.5] |
| safepointMaxMs | 0.08962 [0.05916..0.1436] | 0.09451 [0.07271..0.1163] | 0.2796 [0.2414..0.3178] | 5.075 [4.162..5.987] | 0.1078 [0.06694..0.1413] | 0.2065 [0.1033..0.3404] | 0.4114 [0.2886..0.4827] | 0.5438 [0.4694..0.68] |
| errLines | 0 [0..0] | 0 [0..0] | 0 [0..0] | 0 [0..0] | 0 [0..0] | 0 [0..0] | 0 [0..0] | 0 [0..0] |

---

## 3. Baseline CI timing breakdown (`fable-ci`)

Before the `cispeed` and `steppedlogic` changes landed on `main`, profiling GitHub Actions `ubuntu-latest` (4-CPU) prove runs showed:

| Chapter | Total JVM time | Scenario runs | Per-scenario breakdown (mean JVM vs. sim time) | Runner CPU load |
|---|---:|---:|---|---|
| 1.2 | 760 s | 47 | `hold`: 14.4 s (9.6 s sim + 4.8 s overhead); `moves`: 16.6 s (12.5 s + 4.1 s); `stall`: 17.8 s (12.1 s + 5.7 s) | mean 0.133 (max 0.268), peak 0.413 (max 0.588), loadMax 2.04 |
| 2.5 | 770 s | 33 | `recovery`: 16.0 s (11.2 s sim + 4.7 s overhead); `burst`: 18.7 s (14.1 s + 4.7 s) | — |
| 5.3 | 1671 s | 74 | `precheck`: 24.7 s (17.0 s sim + 7.7 s overhead); `match`: 20.9 s (15.5 s + 5.3 s) | — |

**Impact of landed optimizations (`cispeed` + `steppedlogic`):**
- Eliminated redundant regression runs and re-runs of expected failures; packed small chapters into shared jobs; moved logic-only checks in 2.5, 3.2, and 5.3 to stepped mode; added Gradle dependency caching (`setup-gradle`) and 429/5xx download retries.
- Measured prove-time reductions: **5.3** 34 → 10.6 min, **3.2** 9.1 → 3.9 min, **2.5** 13.4 → 5.5 min.

---

## 4. WPILib 2027 CI speed-up A/Bs & rollout (merged on `main`)

### 4a. Side-by-side JVMs (`-Pparallel` A/B on 4-vCPU `ubuntu-latest`)

| Chapter | Runs | Setting | Longest shard | Stalls | Unsure | Verdict |
|---|---:|---|---:|---:|---:|---|
| 1.2 | ×20 | `parallel=1` (default) | 7m41s | 2 / 522 | 0 | PASSED |
| 1.2 | ×20 | `parallel=2` (`48728161456`) | 7m36s | 31 / 551 (14×) | 0 | CPU max 1.00, load avg 5.0 |
| 2.5 | ×20 | `parallel=1` (default) | 7m47s | 1 / 41 (ref) | 0 | PASSED |
| 2.5 | ×20 | `parallel=2` (`48728183989`) | 6m12s | 10 / 49 (8.5×) | 2 | FAILED (2 unsure) |

**Decision:** Keep default `parallel = cores / 4` (`1` on 4-vCPU CI runners, `>= 2` on 8+ core workstations); `-Pparallel` remains opt-in.

### 4b. Calibration & variance efficiency (`calibeff`, merged `59117530`)

- Wrong solutions run only the scenarios listed in `WRONG.yml`; sequential stopping trims wrong runs once a failure is established; nightly calibration is sharded; variance ×50 runs as a nightly gate.
- Measured on `2.5` ×20 (`48729938241`): **PASSED** in **12.9 min**, cutting wrong scenario runs **51%** (`296 → 145`, `0` unsure).

### 4c. Linux `libfaketime` time dilation on 2027 (`timewarp`, merged `fb7545bb`)

Ported `tools/timewarp/cwshim.c` + `Timewarp.java` (`org.wpilib.system.{Notifier,RobotController}`) into `prove.yml` and `variance.yml`:

| Run | Speed | Result | Timing / stalls |
|---|---|---|---|
| `1.2` ×20 (`48731979334`) | `×2` | **PASSED** | mean run `74s → 34s` (**2.2×**), longest shard `7m41s → 4m09s`, 1.4% stalls, 0 unsure |
| `3.3` + `5.3` prove (`48733877974`) | `×2` | **ALL PROVED** | `3.3` `3m41s`, `5.3` `8m33s` (`0/24` stalls) |
| `1.2` ×20 (`48731996938`) | `×4` | **FAILED** | 75% stalls, 211 unsure |
| `2.5` ×20 (`48733850869`) | `×2` | **FAILED** | 24% host stalls around `t ≈ 8.5–10s`, 16 unsure, 1/20 ref dropped burst shot |

**Decision:** Merged with `default: "1"` (opt-in `--timewarp 2` for fast author proves on compatible chapters; never default while multi-mechanism `2.5` stalls at `×2`).

### 4d. Two-tier stepped fidelity sweep (`twotier`, merged `4469965d`)

- Ported `TalonBench`, `SteppedDrive`, `Motor.krakenX60Trapezoidal()`, `SteppedWorldTest`, and `fidelity.yml` (`CALIBRATE_MAX_PARALLEL`).
- Full 16-chapter 2027 nightly fidelity sweep + `TalonBench` (`48738505024`, `38m38s`): **100% verdict agreement** on `1.4` (5/5, 30/30, 3× faster), `2.5` (3/3, 15/15, 4×), `3.1` (5/5 via `SteppedDrive`, 12/12, 4×), `3.2` (3/3, 12/12, 2.5×), `3.3` (5/5, 15/15, 4×), `5.1` (3/3 runnable, 15/15, 4×), `5.3` (2/2, 9/9, 2.7×). `M1` initially yielded 0/0 verdicts due to wall-clock `System.nanoTime()` in `m1/Scenarios.java` (fixed to `w.timeUs()`).
- Full 31-chapter prove on `main` (`4469965d`, run `48738536584`): **ALL PROVED (31/31)** in **45.2 min** (0 failures).
