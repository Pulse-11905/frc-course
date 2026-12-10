# Start here

This course takes you from a beginner simulator (basicsim26) to production robot code: the kind a
top FRC team runs at competition. You build it up in your own repo, one chapter at a time, for one
[course robot](robot.md). Everything can be done in simulation. Running on the real robot is a
bonus, never a requirement.

It's about **40 hours** of hands-on work: 6 phases, 25 chapters, 4 milestones and a short Robot
prep chapter. The [course map](course-map.md) lists them all.

## Your first hour {#first-steps}

1. **Accept the invitation** to the course's GitHub organization that your mentor sent. Your
   repo, `<you>-robot`, is already there, with the robot project in it.
2. **[Set up your computer](setup.md)** (about 1 hour, once): WPILib, Git, and two folder rules
   that save you a day of strange errors on Windows.
3. **Read [how the course works](how-it-works.md)** (10 minutes): one pull request per chapter,
   the grader's checklist, hints, and what a proof is.
4. **Start [chapter 0.1](chapters/ch0_1.md).** Its first task clones your repo, builds it and runs
   the course robot in the simulator.

## How every chapter works {#how-it-works}

Each chapter follows the same three steps:

1. **The pain.** You run something and hit a real problem: the arm slams into its stop, the shot
   falls short, the pose jumps. You write down what you saw.
2. **The tool.** You learn the thing that fixes it, and you write only that. Everything else is
   given.
3. **The proof.** You show a graph or a log from your own run, and explain it in your own words.

A grader runs your code in the simulator on every push and posts a checklist on your pull request:
what it measured, the limit, a graph and the log. [How the course works](how-it-works.md) has the
details.

## Push at the end of every session {#push}

**Before you close your laptop, commit and push**, even if the work isn't finished and the
checklist is red. Your mentor's page only sees what's pushed. Unpushed work looks like you
haven't worked at all, and a red push is far more useful to your mentor than a perfect one they
can't see.

## What you'll have at the end {#the-end}

- **Your own repo with a complete, production-shaped robot codebase** for the course robot:
  configured devices with control on the motor, an IO layer with replay, homing and alerts,
  command groups, a game-piece state machine and a superstructure, a tuned shooter, a
  characterized swerve with vision, autos and auto-align, tests, a pre-match check and the
  season upgrade.
- **About 30 merged pull requests,** each with a proof: graphs and your own explanations.
- **"On robot" marks** for the milestones you ran on the real robot.
- **The habits** a competition team needs: working through pull requests, review, proof by logs,
  and reading other people's code.

## Where to find things {#pages}

<div class="grid cards" markdown>

- **[Setup](setup.md)**

    Install the tools, the folder rules, your Git identity.

- **[How the course works](how-it-works.md)**

    Pull requests, the checklist, hints, milestones, proofs, your mentor.

- **[Course map](course-map.md)**

    Every chapter, its hours, its pain and its tool.

- **[The course robot](robot.md)**

    Parts, gear ratios, CAN IDs and the course field.

- **[AI-use rule and check-ins](ai-use.md)**

    What you may and may not use an AI assistant for.

- **[Git guide](git-guide.md)**

    Branches, small commits, undoing mistakes, pull requests.

- **[Peer review guide](peer-review.md)**

    How to review a teammate's chapter, and how yours is reviewed.

- **[Robot-side guide](robot-side.md)**

    Before you go near the real robot: safety, CAN, Phoenix Tuner, power.

- **[Glossary](glossary.md)**

    The words the course uses, each in one or two sentences.

- **[FAQ and troubleshooting](faq.md)**

    Build errors, Git trouble, the grader, proofs.

</div>

**Mentors:** start with the [mentor guide](mentor-guide/index.md).
