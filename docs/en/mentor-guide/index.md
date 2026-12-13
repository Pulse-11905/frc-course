# Mentor guide

How to run a cohort. The course does the repetitive work itself: grading, hints, unlocking
chapters, assigning reviewers, the mentor page. Your time goes where a person matters: students
who are stuck, proofs, check-ins and robot safety. Plan on **about 2.6 hours a week for 6
students**.

## Before the cohort {#before}

You need, once:

- **A GitHub organization for the course,** holding the course repo and the template repo.
- **A GitHub App for the course** (`automation/MENTOR-SETUP.md` §3), installed on the org. It
  does everything that needs more than a student's own repo: the checklist and the required check,
  hints, unlocking chapters, reviewers, "grader unsure" alerts, the mentor page. Grading runs
  event-driven on Cloud Run via the App's webhook (`automation/server/README.md`, with the manual
  `course-ops` workflow as a fallback); student repos get **no secrets at all** (they're public,
  and a student can change their own workflows).
- **Two secrets, both in the course repo's `course-ops` environment** (never organization secrets):
    - the App's **private key** (`COURSE_APP_PRIVATE_KEY`);
    - the **Claude API key** (`ANTHROPIC_API_KEY`) for the AI proof review. Without it the AI
      review is skipped with a note, and you read every proof yourself. Set a **monthly spend cap** on it in the
      Claude Console. Expect about $2 per student per month.
- **The docs site and the mentor page** on GitHub Pages: the course repo's `docs.yml` workflow
  publishes both.

The App, the `course-ops` environment and its secrets, and the course repo's rules are one
command: see [Create the course App](app-setup.md) (three steps, about ten minutes).

## Adding a student {#add-student}

Run the setup script once per student, from the course repo's `automation/` folder, with your
own admin token in `COURSE_ADMIN_TOKEN` (for example `export COURSE_ADMIN_TOKEN=$(gh auth token)`;
it stays on your machine):

```
python -m courseauto.setup_student --course-root .. --github <their GitHub login> --name "Noa K" --language he
```

Add `--pro` if the team has Phoenix Pro, and `--dry-run` first to see what it would do without
changing anything. It:

- adds the student to `roster.yml` in the course repo;
- creates `<org>/<student>-robot` from the template;
- gives the student write access, and every teammate read access;
- sets the repo rules: `main` changes only through a PR with the course's `course / grade` check
  green (only the course App can set it), and merges are merge commits only (so the student's
  commits stay on `main`);
- writes the student's `course.yml` (name, language, Pro) and creates the course labels.

Then ask the student to:

1. accept the organization invitation;
2. check their `course.yml` (the script wrote it): `name`, `language`, `pro`;
3. follow [Start here](../index.md).

`roster.yml` is the list of who's in the cohort. Edit it through the setup script, or by hand to
remove someone who left.

## The first session {#first-session}

Plan about 1.5 hours together, in person if you can, with every student's laptop:

1. **Setup.** Everyone works through [Setup](../setup.md). Watch for Windows user names with
   Hebrew letters: those students need `GRADLE_USER_HOME` before their first build. Most first-day
   problems are in [FAQ and troubleshooting](../faq.md#setup).
2. **How the course works.** Walk through [How the course works](../how-it-works.md) in 10
   minutes: one PR per chapter, the checklist, `/hint`, the `need help` label, proofs, check-ins.
3. **The two rules that matter most:** push at the end of every session (your page only sees what's
   pushed), and the [AI-use rule](../ai-use.md) (the "you write" code is theirs).
4. **Start chapter 0.1 together,** up to the first green build in sim. The rest of 0.1 they can do
   at home.

The first student through each chapter has no teammate to review them: the AI reviews their code
and the chapter is in your weekly sample. From the second student on, reviewers rotate among those
who have merged it.

## Your week {#week}

### What reaches you {#what-reaches-you}

- **Right away, through GitHub notifications** (email or the app):
    - a **`need help`** label on a student's PR mentions you on that PR;
    - a **`grader-unsure`** alert mentions you on the course repo.
- **Once a week, an issue in the course repo** with the week's summary and queue: proofs to
  check, `revise-suggested` labels, similarity flags, "grader unsure" alerts, and whose
  milestone check-in is due. GitHub emails it to you.
- **Any time, the mentor page** ([below](#mentor-page)).

### The weekly load {#load}

For 6 students, about 18 merged PRs a week:

| Item | How it reaches you | Time a week |
|---|---|---|
| Proofs | weekly batch: the AI's flagged ones plus a random sample | 25 min |
| Peer-review quality | a glance at the list | 5 min |
| `need help` requests | the queue, about 3 a week × 10 min | 30 min |
| "Grader unsure" alerts | rerun or clear | 10 min |
| Similarity flags | rare | 5 min |
| Check-ins | 4 per student over 10 weeks, 10 min each (average) | 25 min |
| Optional robot runs | supervising safety at milestones (average; only when the robot works) | 25 min |
| Fixing the course | a check, hint or translation a student found wrong | 30 min |
| **Total** | | **about 2.6 h** |

Check-ins and robot runs come in bursts around milestones, not evenly. Without the AI proof
review the total is about 3.4 h, because you'd read every proof.

**To cut it further:**

- **Two fixed help slots a week**, in place of answering `need help` as it comes. Students post in
  the team channel first; a teammate often answers.
- **Group check-ins:** 3 students, 30 minutes, each explaining one PR to the others.
- **Seniors as reviewers:** second-year students take peer review and the first round of
  `need help`. This also covers you being away.

## Reading the mentor page {#mentor-page}

The [mentor page](../mentor/) updates every hour. It only sees what students have **pushed**,
which is why every student is told to push at the end of every session.

| Column | What it shows |
|---|---|
| Student | their name, linking to their repo |
| Chapter | the chapter they're on |
| Days on it | days since that chapter unlocked |
| Pushes / ✗ | pushes on this chapter, and how many had a ✗ |
| Hints | hints used on this chapter |
| Flags | `need help`, `revise` (with the chapter), similarity |
| On robot | milestones with an "on robot" mark |

**⚠ marks** are added automatically when:

- days on a chapter are more than twice its estimate;
- there's been no push for 7 days;
- a student reached hint 3;
- many pushes in a row had a ✗.

A ⚠ is a prompt to talk to the student, not a problem in itself. Some chapters are hard.

Below the table: the week's queue (proofs, `revise-suggested`, similarity flags, "grader unsure")
and whose check-in is due. To see detail, click the student, then their PRs: each has the
checklist with graphs, the hints used, the AI's advice and the chapter summary.

## Labels {#labels}

| Label | Who adds it | What you do |
|---|---|---|
| `need help` | the student, on their PR | Read the checklist and the hints they've had, then help: point at evidence (a log key, a graph, a part of the chapter page), not at the fix. Remove the label when they're moving again. |
| `revise-suggested` | the AI proof review, after merge | Read the proof. If the AI is right, change it to `revise`; if not, remove it. |
| `revise` | you | The student edits the proof section of the merged PR's description. Each edit gets a fresh AI review. Remove the label when the proof is good. The student is never held back by it. |
| `grader-unsure` | the grader, when a real-time check's two runs disagreed or the grading machine paused in every attempt | See [below](#grader-unsure). |
| `on-robot:M1` … `on-robot:M4` | the robot-run workflow, on a passing Robot run issue | Nothing. Your page shows it. Remove it only if you know the run wasn't real. |

## Proofs {#proofs}

Each week, read the proofs the AI flagged and a random sample of the rest. At milestones, read
every proof since the last one. The AI's questions are the chapter's rubric:

1. Does the graph show the right signals?
2. Does the text say what differs, and why: the cause, not just the symptom?
3. Is any difference left unexplained?

A "no" to any of them is a `revise`. Write one sentence saying which question, never the answer.

## "Grader unsure" {#grader-unsure}

Real-time checks (Phoenix's motor control running in real time) vary a little run to run. On a ✗
the grader reruns once. If the two runs disagree, the line says "grader unsure" in place of a ✗,
the student is **not** blocked, and you get an alert.

1. Open the alert's PR and look at both runs' values against the limit.
2. **Rerun the grading job** (the workflow run's **Re-run jobs** button).
3. If it passes now and both values were near the limit, clear it: it was the simulator's
   variation, and the student's code is fine.
4. If it's clearly failing, tell the student what the checklist shows; it's a real ✗.
5. **If the same check is unsure for several students,** its limit has too little margin. Open an
   issue on the course repo: that check needs recalibrating.

## Similarity flags {#similarity}

Every hour the mentor-page job compares each merged chapter's diff with other students' diffs for
the same chapter. Very similar ones appear on your page as "worth a look". Students get no message.

- Everyone solves the same tasks with the same stubs, so some similarity is normal. The threshold
  is loose on purpose.
- Open both diffs. Same structure and names is common; same mistakes, same odd comments and same
  typos are not.
- If it looks copied, **have a private conversation.** The student redoes the chapter, with no
  penalty beyond the time. Never raise it in public.

## Check-ins {#check-ins}

At each milestone (M1–M4), 10 minutes per student, in person or on a call. The weekly issue says
whose is due.

1. Open one of the student's PRs merged since their last check-in. Pick it yourself; they don't
   know which one ahead of time.
2. Point at **one line or one graph** and ask "why?"
3. If they ticked "some code" in a PR's AI-use checkbox, ask about that part.
4. **If they can't explain it, it's a learning gap, not an accusation.** Mark the chapter to
   revisit (put `revise` on that PR, with a comment saying what to rework), and they redo the
   explanation, and the code if needed, in a short follow-up PR.

Over the course that's 40 minutes per student. Students know the rule from the
[AI-use page](../ai-use.md).

## Robot runs {#robot-runs}

Robot runs are optional and never block anyone. Be there for safety, especially the first time a
student enables a robot. The [robot-side guide](../robot-side.md) is what students read; hold
them to its checklist. The workflow checks the log (REAL mode, a commit on `main`, a clean build,
looser behavior limits) and adds the `on-robot` label itself.

## Hebrew pages and the human check {#hebrew}

All fixed text is written in English first: course pages, check messages, where-to-look notes,
hints, rubrics. The Hebrew is a **machine translation**, and each Hebrew page starts with a note
saying it's waiting for a human check. The rule:

- **A Hebrew-speaking person checks each page** against the English, section by section, and
  removes the note at the top when it's done. Chapter texts in `chapter.yml` (hints, check
  messages, rubrics) get the same check.
- **Code names, log keys, units and numbers stay in English**, in code formatting, so they read
  the right way round in right-to-left text.
- **Until it's checked, the English wins.** If a student finds the Hebrew unclear or wrong, the
  English is the reference. Ask them to open an issue on the course repo, so it's fixed for the
  next student.
- A chapter isn't finished until its Hebrew has been checked. `STATUS.md` in the course repo
  records which have been.
- **One Hebrew word per term.** `docs/HE-GLOSSARY.md` in the course repo fixes the Hebrew the
  course uses for each technical term (or says to keep it in English). Whoever checks a page checks
  it against that list too, and changes the list (not just one page) if a word is wrong.

## When something in the course is wrong {#course-bugs}

Students will find checks, hints or translations that are wrong, especially in the first year.
That's the "fixing the course" line in the load table. Ask them to open an issue on the course
repo with the PR link. A check that gave a wrong ✓ or ✗ is the most urgent kind: fix it and rerun
it on the affected commits (every run records its commit, seeds and grader version, so you can).
