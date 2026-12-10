# Robot prep

**About 0.5 hours** · Phase 1 · You write: the answers to a short quiz

## The pain {#the-pain}

So far every mistake cost you a red check and a rerun. On the real robot, the same mistakes cost
more: an arm on a 60 : 1 gearbox that swings the wrong way, an elevator that drops when the power
goes off, a CAN wire that hides half the robot from your code. Before your first robot run (the
optional part of every milestone, starting with [M1](m1.md)), learn how the people around the
robot stay safe and how to find what's wrong with the hardware.

## What you write, and what's given {#you-write}

- **You write:** your answers in `robot-prep/quiz.md` (or `robot-prep/quiz.he.md` in Hebrew).
- **Given:** the [robot-side guide](../robot-side.md) (the reading), and the quiz file in your
  repo.
- **Files you may change:** `robot-prep/quiz.md`, `robot-prep/quiz.he.md`.

There's no code in this chapter, and no simulation.

## Task 1: Read the robot-side guide {#task-1}

*About 20 minutes.*

Read the [robot-side guide](../robot-side.md) from the top: [safety](../robot-side.md#safety),
[CAN wiring and IDs](../robot-side.md#can), [Phoenix Tuner X](../robot-side.md#tuner),
[breakers and the PDH](../robot-side.md#power), and
[running a milestone on the robot](../robot-side.md#milestone). Read it the way you'll use it: next
to the robot, before you enable it.

Some hardware details in the guide depend on how your team's robot is built (the PDH's CAN
termination, breaker sizes, where the log goes). They're marked **author to confirm**: ask your
mentor how your robot does it.

## Task 2: The quiz {#task-2}

*About 10 minutes.*

Open `robot-prep/quiz.md` (English) or `robot-prep/quiz.he.md` (Hebrew) in your repo. For each
question, tick **exactly one** box by changing `[ ]` to `[x]`. Leave the questions and the
`<!-- q1:a -->` markers alone: the grader reads them. Answer in one of the two files, not both.

Commit, push and open your Robot prep PR. The grader counts the questions that aren't answered
right (no box, two boxes, or the wrong box) and says which ones. Every question has to be right:
each one is something that keeps a person or the robot safe.

## Proof {#proof}

No graph this time. In the PR's proof section, write in two or three sentences:

1. what you'll check before you enable the course robot for the first time;
2. who does what (driver, spotter), and what each of you does if something goes wrong;
3. anything about the robot that's still unclear, for your mentor to answer before your first
   robot run.

## What the grader checks {#grader-checks}

| Check | Task | What it measures | Limit | Runs in |
|---|---|---|---|---|
| `robot-prep.2-quiz` | 2 | quiz questions not answered right (no box, more than one box, or the wrong box) | ≤ 0 questions | public, hidden |

The hidden set runs the same check: a quiz has no seeds.

## Peer-review checklist {#peer-review}

- [ ] Is exactly one box ticked in every question, in one of the two files?
- [ ] Does the PR change only the quiz file?
- [ ] Does the proof name a spotter and the two Driver Station keys?

## Links {#links}

- [The robot-side guide](../robot-side.md)
- [The course robot: CAN IDs](../robot.md#can-ids)
- Phoenix 6 ({{ stack.phoenix }}): [Phoenix Tuner X](https://v6.docs.ctr-electronics.com/en/stable/docs/tuner/index.html)
- [FIRST: Driver Station keyboard shortcuts](https://docs.wpilib.org/en/stable/docs/software/driverstation/driver-station.html)
