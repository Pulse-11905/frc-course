# Start here

This course takes you from a beginner simulator (basicsim26) to production robot code: the kind a
top FRC team runs at competition. You build it up in your own repo, one chapter at a time, for one
[course robot](robot.md). Everything can be done in simulation. Running on the real robot is a
bonus, never a requirement.

It's about **40 hours** of hands-on work: 6 phases, 25 chapters, 4 milestones and a short Robot
prep chapter. The [course map](course-map.md) lists them all.

## How every chapter works {#how-it-works}

Each chapter follows the same three steps:

1. **The pain.** You run something and hit a real problem: the arm slams into its stop, the shot
   falls short, the pose jumps. You write down what you saw.
2. **The tool.** You learn the thing that fixes it, and you write only that. Everything else is
   given.
3. **The proof.** You show a graph or a log from your own run, and explain it in your own words.

## How the course runs {#the-loop}

Everything happens on GitHub, in **your own repo**. Your mentor creates it for you in the course's
GitHub organization (it's called `<you>-robot`), with the robot project already in it.

- **One pull request (PR) per chapter.** When a chapter unlocks, its files land on `main` by
  themselves (a commit from the course bot). You make a branch, do the chapter's tasks as a few
  small commits, and open a PR.
- **The grader checks every push.** It runs the chapter's public scenarios in the simulator and
  posts one **checklist** comment on your PR. Each line is one check: ✓ or ✗, the number it
  measured, the limit, a graph and the run's log. It updates the same comment on every push.
- **On a ✗, the checklist says where to look:** which log keys to graph, and when in the run it
  went wrong. Open that log in AdvantageScope and look.
- **Hints, when you want them.** Reply `/hint N` on the PR, where `N` is the task number of the
  failing check. Each check has three hints, each more specific than the last, and none of them is
  code. You can have hint 1 any time; hint 2 after that check has failed on at least 2 pushes;
  hint 3 after at least 3. Your mentor sees which hints you used, and that's fine.
- **Stuck anyway? Add the `need help` label** to your PR. It tells your mentor straight away.
  Asking is part of the course, not a failure.
- **"Grader unsure"** on a line means the simulator gave two different answers on two runs. It
  doesn't count against you, and it doesn't block you. Your mentor is told and looks at it.
- **Ready for review.** When every line is green, mark the PR **Ready for review**. The grader
  then also runs the **hidden** scenarios: the same checks with other random seeds, boot positions
  and faults. A hidden ✗ tells you what was different ("arm booted at −30°").
- **Merge = next chapter.** When every check is green and your proof section is filled in, merge
  the PR. The next chapter's files arrive on `main` within a minute or two.
- **After the merge** the grader posts a short summary of what you proved. A teammate who has
  already done the chapter is asked to [review your code](peer-review.md), and an AI reads your
  proof and gives advice. Neither blocks you. If your proof needs work, you'll get a `revise`
  label: edit the proof section in the merged PR's description, and that's it. No new PR.

Your repo's `course.yml` holds your name (as your mentor's page shows it), your language
(`language: en` or `language: he`, for the grader's comments and hints) and `pro: true` if your
team has Phoenix Pro.

## Push at the end of every session {#push}

**Before you close your laptop, commit and push**, even if the work isn't finished and the
checklist is red. Your mentor's page only sees what's pushed. Unpushed work looks like you
haven't worked at all, and a red push is far more useful to your mentor than a perfect one they
can't see.

## Setup (about 1 hour, once) {#setup}

The course is built on the **2026** FRC software: WPILib 2026, Phoenix 6 (26.x) and AdvantageKit
26. It moves to the 2027 software (and SystemCore) once CTRE releases Phoenix 6 for 2027. That
upgrade is also what the last chapter, [5.4 Season upgrade](chapters/ch5_4.md), teaches you to do.

1. **Install WPILib 2026** with its VS Code, from the
   [WPILib installation guide](https://docs.wpilib.org/en/stable/docs/zero-to-robot/step-2/wpilib-setup.html).
   It installs Java, the simulator and **AdvantageScope**, which you use in every chapter.
2. **Install Git** and sign in to GitHub ([GitHub's guide](https://docs.github.com/en/get-started/getting-started-with-git/set-up-git)).
   Accept the invitation to the course organization that your mentor sent.
3. **Clone your repo.** Keep it in a folder whose path has only English letters and no spaces,
   such as `C:\frc\`. Some build tools trip over other characters in a path, including a Windows
   user name in Hebrew.

    ```
    git clone https://github.com/<org>/<you>-robot.git
    ```

4. **Build it.** Open the folder in the WPILib VS Code, press `Ctrl+Shift+P`, run
   **WPILib: Build Robot Code**, and wait for `BUILD SUCCESSFUL`.
5. **Run it in sim.** `Ctrl+Shift+P` → **WPILib: Simulate Robot Code**. Then open AdvantageScope
   and connect with **File → Connect to Simulator** to see the course robot. Chapter
   [0.1](chapters/ch0_1.md) walks you through this as its first task.

If you finished basicsim26, all of this will look familiar.

## Run a chapter's checks on your own computer {#local}

You don't have to push to see a result. From the repo folder, in a terminal:

```
./gradlew courseGrade -Pchapter=1.2 -Pset=public
```

On Windows in `cmd`, write `gradlew` in place of `./gradlew`. Change `1.2` to the chapter you're
on. This runs the same public scenarios the grader runs on a push, and writes the results, graphs
and logs to your build folder. To repeat the exact run from a checklist line, add the seed it
shows, as in `-Pseed=3`.

!!! note
    The first time, the command clones the course repo into `.course/` (git ignores it) and builds
    the simulator, so it needs a network connection and a few minutes. It prints one `pass`/`fail`
    line per check; the graphs shade where to look on a ✗. Hints are only on the PR. If it can't
    get the course, push and read the checklist on your PR.

Real-time checks (motors under Phoenix's control) vary a little from run to run, so your local
number may differ slightly from the checklist's. The checklist's number is the one that counts.

## What a proof is {#proof}

A proof is how you show that you **saw** your code work, not just that the checks are green. It
goes in the **proof section** of your PR description, which the chapter's PR template sets up for
you. It has:

- **a graph** from your own run (the chapter says which signals), attached as an image;
- **a few sentences**, in English or Hebrew, that say what the graph shows, what's different from
  what you expected or from the "before" run, and **why**: the cause, not just the symptom;
- the chapter's **checkboxes**, ticked honestly.

A good proof leaves no difference unexplained. "It works now" isn't a proof. "The Talon version
holds within 0.4° through every 100 ms stall because its loop runs on the motor controller,
which doesn't stall" is.

An AI reads your proof after you merge and gives advice using the chapter's three questions: does
the graph show the right signals, does the text say what differs and why, and is any difference
left unexplained? It only sees the proof text, the graphs and the questions; never your name or
your repo. It's advice: your mentor makes every final call.

## Rules worth reading now {#rules}

- [The AI-use rule and check-ins](ai-use.md): what you may and may not use an AI assistant for.
- [Git guide](git-guide.md): branches, small commits, undoing mistakes, PRs.
- [Peer review guide](peer-review.md): how to review a teammate's chapter.
- [Robot-side guide](robot-side.md): before you go near the real robot.
