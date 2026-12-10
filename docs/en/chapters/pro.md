# Phoenix Pro: fused CANcoder and FOC

**About 1.5 hours (optional, outside the 40 hours)** · Phase 1 · You write: a Pro version of the arm's IO, and the switch to it

!!! info "Optional"
    This chapter is for teams with a **Phoenix Pro license**. It unlocks after 1.4 only if your
    `course.yml` says `pro: true`, runs next to 1.5 and the chapters after it, and **never blocks**
    them. The core chapters always grade the non-Pro arm.

## The pain {#the-pain}

Your arm reads its CANcoder over CAN since 1.4. Pro-licensed devices offer two upgrades: a
**fused** CANcoder (the Talon combines the CANcoder's absolute angle with its own fast rotor
sensor) and **FOC** (a way of driving the motor's windings that gets more torque from the same
current). Are they worth it on this arm? The only honest answer is a measurement.

## What you write, and what's given {#you-write}

- **You write:** `ArmIOTalonFXPro` in `src/main/java/frc/robot/pro/` (your `ArmIOTalonFX` with a
  fused CANcoder and FOC requests), and in `RobotContainer` the choice of it when
  `ProMode.enabled()`.
- **Given:** `ProMode` (`frc/robot/pro/ProMode.java`): on only when the course grader runs this
  chapter's scenarios (`-Dcourse.pro=true`), or on a real robot whose arm devices are licensed
  (`LICENSED_ROBOT`). Phoenix's simulation turns Pro on for free; a real robot without licenses
  would behave differently from what the sim graded, which is why the core chapters run with
  `ProMode` off and flag Pro features anywhere outside `frc.robot.pro`.
- **Files you may change:** `src/main/java/frc/robot/pro/**` and
  `src/main/java/frc/robot/RobotContainer.java`.

## Task 1: The fused CANcoder {#task-1}

*About 30 minutes.*

### The fused CANcoder {#fused-cancoder}

With a remote CANcoder (1.4) the Talon's position *is* the CANcoder's, which arrives over CAN.
With **FusedCANcoder** the Talon keeps using its rotor sensor (fine resolution, no bus delay) and
uses the CANcoder to know where the rotor's zero is and to correct drift. The configuration is
the same shape as 1.4's: the feedback source, the CANcoder's ID, and the same two ratios.

1. Copy your `ArmIOTalonFX` into `frc.robot.pro` as `ArmIOTalonFXPro` (it still implements your
   `ArmIO`), and change its feedback source to the fused CANcoder.
2. In `RobotContainer`, build the arm with `ArmIOTalonFXPro` in REAL and SIM when
   `ProMode.enabled()`, and with your `ArmIOTalonFX` otherwise.

```
./gradlew courseScenario -Pchapter=pro -Pscenario=moves
```

## Task 2: FOC {#task-2}

*About 20 minutes.*

### FOC {#foc}

**Field-oriented control** commutates the motor by its rotor's exact angle instead of in six
steps. For a Kraken that's roughly 15 % more peak torque, and a little more efficiency. In Phoenix
6 it's a field on each control request (`withEnableFOC(true)`), not part of the configuration:
make the arm's Motion Magic request use it.

## Task 3: Proof: Pro against non-Pro {#task-3}

*About 30 minutes.* See [Proof](#proof).

### Comparing Pro with non-Pro {#compare}

Run the `moves` scenario and compare the arm's true angle with `Arm/SetpointDegrees` (the profile),
with Pro and without. The grader does it for you on check `pro.3-tracking`: your Pro run in full
colour, the non-Pro arm (the materials commit, before your Pro IO) faded behind. The same gains now
drive a motor that makes more torque per volt; if tracking got worse, that's where to look.

Be honest about what you see. In the course's simulation the CANcoder has no noise and CAN has no
real delay, so a fused sensor may make little difference here; on a real robot, with a loose
coupling or a busy bus, it can matter more.

## Proof {#proof}

- **The graph:** `World/Arm/AngleDegrees` against `Arm/SetpointDegrees` on the moves, Pro and
  non-Pro (check `pro.3-tracking` draws both).
- **Explain**, in the PR description's proof section:
    1. what the graph shows: the true angle against the profile setpoint, with Pro and without;
    2. what the fused CANcoder and FOC change in how the Talon measures and drives the arm (the
       cause, not just the symptom);
    3. every difference left, including "no visible difference", and why a simulation might not
       show one.
- **Attach it:** drag the image into the proof section of the PR description. This chapter's PR
  uses its own template, `.github/PULL_REQUEST_TEMPLATE/pro.md`, which GitHub doesn't fill in by
  itself: work on a branch named `pro`, and on the "Open a pull request" page add
  `&template=pro.md` to the end of the address (it ends in `?expand=1&template=pro.md`), or paste
  that file into the description.

## What the grader checks {#grader-checks}

| Check | Task | What it measures | Limit | Runs in |
|---|---|---|---|---|
| `pro.1-fused` | 1 | moves during which the arm's Talon wasn't using the fused CANcoder as its feedback (read through the grader's own handle) | ≤ 0 probes | public, hidden |
| `pro.2-foc` | 2 | moves during which the arm's Talon wasn't in an FOC control mode | ≤ 0 probes | public, hidden |
| `pro.3-tracking` | 3 | the true angle against `Arm/SetpointDegrees` while the arm moves, worst moment | ≤ 3.0° | public, hidden |

All three are real-time checks with the random boot from 1.4 and `ProMode` on. Hidden runs use other
seeds: other boot positions and another order of moves.

## Peer-review checklist {#peer-review}

- [ ] Is every Pro feature inside frc.robot.pro, and used only when ProMode.enabled()?
- [ ] Are the ratios still right for the fused sensor (sensor-to-mechanism and rotor-to-sensor)?
- [ ] Does the proof explain the comparison honestly, including where Pro made no visible difference?

## Links {#links}

- [The course robot: the intake arm](../robot.md#arm), [chapter 1.4's remote CANcoder](ch1_4.md#remote-cancoder)
- Phoenix 6 ({{ stack.phoenix }}): [Remote sensors (FusedCANcoder)](https://v6.docs.ctr-electronics.com/en/stable/docs/api-reference/device-specific/talonfx/remote-sensors.html),
  [Phoenix Pro features](https://v6.docs.ctr-electronics.com/en/stable/docs/licensing/licensing.html),
  [Control requests (FOC)](https://v6.docs.ctr-electronics.com/en/stable/docs/api-reference/api-usage/control-requests.html)
- Exemplar: 6328's competition swerve modules run a FusedCANcoder and torque-current FOC
  ([ModuleIOComp.java, lines 54–111](https://github.com/Mechanical-Advantage/RobotCode2025Public/blob/3ea1eb036b2dc06e4ecb14d98bba7f602a1cd62a/src/main/java/org/littletonrobotics/frc2025/subsystems/drive/ModuleIOComp.java#L54-L111)).
