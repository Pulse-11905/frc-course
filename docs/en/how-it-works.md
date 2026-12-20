# How the course works

Everything happens on GitHub, in **your own repo**. Your mentor creates it for you in the
course's GitHub organization (it's called `<you>-robot`), with the robot project already in it.
You work at your own pace, chapter by chapter, in order.

## One pull request per chapter {#the-loop}

```
chapter unlocks → its files land on main
  → you branch, work, push → the grader posts a checklist on your PR
  → (repeat until every line is green)
  → mark the PR "Ready for review" → the grader also runs the hidden scenarios
  → all green and the proof filled in → you merge → the next chapter unlocks
```

- **The chapter's files arrive by themselves.** When a chapter unlocks, the course bot commits its
  materials to `main`: stubs to fill in, the "before" versions you run in the pain task, and the
  PR description template. It never touches files you edit.
- **You work on a branch.** Pull `main`, make a branch for the chapter, and do its tasks as a few
  small commits ([git guide](git-guide.md#branch)). A chapter's tasks are steps on that one
  branch, not separate PRs.
- **Open the pull request (PR) early,** as a draft. The grader only runs on a PR, so open it after
  your first push and keep pushing to it ([open a pull request](git-guide.md#pr)).
- **Only the chapter's files.** Each chapter page lists the files you may change. The grader flags
  anything else, so an accidental edit somewhere else shows up straight away.

## The checklist {#checklist}

On every push the grader runs the chapter's **public scenarios** in the simulator and posts one
**checklist** comment on your PR. It updates the same comment on every push. You can read it a
little sooner: in the PR's checks, click **Details** next to `grade / run the grader`, then
**Summary**. The same checklist (without the graphs) is there the moment the run ends; the
comment and the check `course / grade` follow within a minute. It looks like this:

```
Chapter 1.2 — Control on the motor          push 4 · public scenarios · grader v1.2.0

✓ 2  Holds 45°            error 0.3° (limit 1.0°)                      [graph]
✗ 3  Smooth moves         overshoot 6.1° (limit 3.0°) on deploy        [graph] [log]
     Where to look: Arm/PositionDegrees vs Arm/SetpointDegrees on the deploy move.
     Hint 1 of 3 ▸ reply "/hint 3" for the next one
– 4  Proof                waiting for task 3

Regression (M1 public scenario): ✓
```

- **Each line is one check:** ✓ or ✗, the number it measured, the limit, a graph, and the run's
  log. The check's name links to its task on the chapter page.
- **On a ✗, "Where to look"** names the log keys to graph and the part of the run where it went
  wrong. Download the log, open it in AdvantageScope and look.
- **Fix the first ✗ first.** Checks only use what the chapter has taught so far, so the first ✗ is
  where you are.
- **The regression line** runs the last milestone you passed. If a later chapter breaks earlier
  work, you see it here and fix it before merging.
- **Files and the PR itself** are checked too: files outside the chapter, the code format
  (Spotless: run `.\gradlew.bat spotlessApply`, or `./gradlew spotlessApply` on macOS/Linux), the
  AI-use checkbox, the proof section and your commit messages (that last line never blocks).

## Hints: a ladder {#hints}

Reply `/hint N` on the PR, where `N` is the task number of the failing check (`/hint 3`). Each
check has three hints, each more specific than the last. **None of them is code.**

| Hint | When you can have it | What it gives |
|---|---|---|
| 0 | always, on a ✗ | the measured value, the graph, where to look |
| 1 | any time | a question about the physics, or "this looks like a known mistake" |
| 2 | after that check has failed on at least 2 pushes | the idea to apply |
| 3 | after it has failed on at least 3 pushes | where to read: a section of the chapter page and an example from a top team's code |
| — | after hint 3, or any time | a person: add the `need help` label |

Waiting for failed pushes stops you reading all the hints at once: each push is an experiment,
and its graph is often the best hint. Your mentor sees which hints you used, and that's fine.

## Stuck? Ask {#need-help}

**Add the `need help` label to your PR.** It tells your mentor straight away, and puts your PR in
their queue. Asking is part of the course, not a failure. Before that, a teammate who has done the
chapter, or the team channel, is often the quickest help.

## "Grader unsure" {#grader-unsure}

Some checks run Phoenix's motor control in real time, so a number varies a little from run to run.
On a ✗ the grader runs it again. If the two runs disagree, the line says **grader unsure** in
place of the ✗. It doesn't count against you and doesn't block you; your mentor is told and looks
at it.

The machine that runs the grader sometimes pauses for a fraction of a second, for reasons that have
nothing to do with your code. The grader notices (the course world's clock skips, or a simulated
motor controller stops following what your code asked for) and throws
that run away: the line then says **re-run: the machine paused**, and the number comes from a run
that didn't pause. If every try paused, the line says **grader unsure** instead, with no number.
A slow robot loop of your own is never mistaken for this.

## Ready for review: the hidden scenarios {#hidden}

When every line is green, mark the PR **Ready for review**. The grader then also runs the
**hidden** scenarios: the same checks with other random seeds, boot positions, noise and faults.
A hidden ✗ tells you what was different ("arm booted at −30°"), never the exact values. Code that
only passes the public runs isn't done yet. While a public line is ✗, the hidden scenarios wait: they
run on the first push after every public line is green.

Exactly when: every push runs the public scenarios. The hidden ones run on a push only when the PR
is *not* a draft and every public line is green, and right after you click **Ready for review**.
A PR you opened without "draft" counts as ready from the start. Each new push needs its own hidden
run, because the check that lets you merge belongs to one commit. Until the hidden scenarios have
run on your last commit, the check `course / grade` isn't green ("Public checks pass: mark Ready
for review…"), so you can't merge yet.

## Merge = next chapter {#merge}

When every check is green and your proof section is filled in, **merge the PR yourself**. The next
chapter's files arrive on `main` within a minute or two. Pull `main`, make a new branch, and go on.

Your repo's rules allow changes to `main` only through a PR with the grader's check green, and only
as merge commits, so your commits stay in the history.

## After the merge {#after-merge}

None of this blocks you:

- **A summary.** The grader posts what you proved, the graphs, and the hints you used.
- **Peer review.** A teammate who has already merged the chapter is asked to
  [review your code](peer-review.md): at least 2 comments tied to code lines.
  Reply to every comment ([when you're the one being reviewed](peer-review.md#being-reviewed)).
- **AI advice on your proof.** An AI reads your proof against the chapter's three questions and
  comments. It sees only the proof text, the graphs and the questions; never your name or your
  repo. It's advice: your mentor makes every final call.
- **`revise`.** If your proof needs work, your mentor adds the `revise` label. Edit the proof
  section in the merged PR's description, and that's it: no new PR.

You'll review teammates' chapters too, once you've merged them. The
[peer review guide](peer-review.md) says how.

## What a proof is {#proof}

A proof is how you show that you **saw** your code work, not just that the checks are green. It
goes in the **proof section** of your PR description, which the chapter's PR template sets up for
you. It has:

- **a graph** from your own run (the chapter says which signals), attached as an image: drag it
  into the PR description;
- **a few sentences**, in English or Hebrew, that say what the graph shows, what's different from
  what you expected or from the "before" run, and **why**: the cause, not just the symptom;
- the chapter's **checkboxes**, ticked honestly.

A good proof leaves no difference unexplained. "It works now" isn't a proof. "The Talon version
holds within 0.4° through every 100 ms stall because its loop runs on the motor controller,
which doesn't stall" is.

The AI and your mentor read it with the chapter's three questions:

1. Does the graph show the right signals?
2. Does the text say what differs, and why: the cause, not just the symptom?
3. Is any difference left unexplained?

## Milestones and the real robot {#milestones}

The four **milestones** (M1–M4) are chapters whose task is a self-test command: one command that
exercises everything so far. In sim a milestone works like any chapter and must pass, with the
full hidden scenario.

Running a milestone **on the real robot** is optional and never blocks you. Any time later, you
deploy the code from `main`, run the self-test on the robot with a mentor there, and attach the log
to a **"Robot run"** issue in your repo. A workflow checks the log and, on a pass, adds an
`on-robot:M1` (M2, ...) label: an "on robot" mark on your mentor's page. The
[robot-side guide](robot-side.md#milestone) has the steps.

At each milestone you also have a short check-in with your mentor ([below](#mentor)).

## Run a chapter's checks on your own computer {#local}

You don't have to push to see a result. From the repo folder, in Windows PowerShell (or the VS Code
terminal):

```
.\gradlew.bat courseGrade "-Pchapter=1.2"
```

Keep the quotes around `"-Pchapter=1.2"` in PowerShell so it doesn't split the flag at the dot
([FAQ](faq.md#ps-chapter-flag)). On macOS or Linux, write `./gradlew` in place of `.\gradlew.bat`;
in Windows `cmd`, write `gradlew`. Change `1.2` to the chapter you're
on. This runs the same public scenarios the grader runs on a push, prints a line per check, and
writes the graphs to `build/course/results/graphs/` and the logs to `build/course/results/logs/`.
To repeat the exact run from a checklist line, add the seed it shows: `-Pseed=3`.

To run one scenario while you work, and get its log:

```
.\gradlew.bat courseScenario "-Pchapter=1.2" -Pscenario=stall
```

The first time, this clones the course repo into `.course/` in your repo (Git ignores it) and builds
the simulator, so it needs a network connection and a few minutes. Locally you get one `pass`/`fail`
line per check and the graphs, which shade where to look on a ✗; hints are only on the PR. If it
can't get the course, push and read the checklist on your PR.

Real-time checks vary a little from run to run, so your local number may differ slightly from the
checklist's. The checklist's number is the one that counts.

## Your settings: `course.yml` {#course-yml}

Your repo's `course.yml` holds:

- `name`: your name, as your mentor's page shows it;
- `language`: `en` or `he`, the language of the grader's comments and hints;
- `pro`: `true` if your team has a Phoenix Pro license. The optional
  [Phoenix Pro chapter](chapters/pro.md) then unlocks next to 1.5. It never blocks you.

Your mentor's setup script writes it. Check it once, in your first session.

## Your mentor {#mentor}

The course does the repetitive work itself: grading, hints, unlocking chapters, assigning
reviewers. Your mentor's time goes where a person matters:

- **when you're stuck:** the `need help` label reaches them straight away;
- **your proofs:** they read a sample each week and every proof at milestones, and decide on
  `revise`;
- **check-ins:** a short check-in at each milestone. They pick one of your merged PRs, point at one
  line or one graph, and ask "why?" If you can't explain it, it's a learning gap to fix, not an
  accusation. The [AI-use page](ai-use.md#check-ins) has the details;
- **the real robot:** they're there whenever you enable it.

Your mentor sees a page with where everyone is, how long they've been on their chapter, the hints
they've used and their flags. It only sees what you've **pushed**:
[push at the end of every session](index.md#push).

## The rules in short {#rules}

- **The code under "You write" is yours.** An AI may explain, not write it
  ([AI-use rule](ai-use.md)).
- **Talking it over with teammates is encouraged; copying their code is not.**
- **Push at the end of every session.**
- **Ask when you're stuck.** The `need help` label is there to be used.
