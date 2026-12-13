# Mentor guide

Welcome. You do not need to know every chapter before students start, and you do not need a
terminal or Git CLI to run a cohort day to day.

The course automates the repetitive parts — grading, checklists, hints, unlocking chapters, rotating
peer reviewers, AI proof review, and the hourly mentor dashboard — so your time goes where a person
actually matters: coaching stuck students, reading proofs, running check-ins, and supervising robot
safety. Plan on **about 2.6 hours a week for 6 students**.

## Roles and access {#roles}

Day-to-day mentoring happens entirely in the browser on GitHub:

| Role | Access needed | What you do |
|---|---|---|
| **Co-mentor / lead** | **Write** access on `frc-course` (and read on student repos via the org) | Add students in the browser (**Actions → Add student**), answer `need help`, review proofs, run milestone check-ins, trigger a manual `course-ops` pass if needed |
| **Org owner** | **Owner** of the GitHub organization (one-time setup) | Initial org/App setup ([Create the course App](app-setup.md)), deploying/updating the Cloud Run webhook, moving the `v1` tag to ship course fixes |

## Before the cohort (one-time, org owner) {#before}

If your organization is already set up, skip straight to [Adding a student](#add-student). Setting
up a new organization takes once:

- **A GitHub organization for the course,** holding the course repo (`frc-course`) and the template
  repo (`robot-template`).
- **Two GitHub Apps installed on the org** (`automation/MENTOR-SETUP.md` §3):
    - **Course grading App (`pulse-11905-course`):** posts checklists and the required `course / grade`
      check, answers `/hint`, unlocks chapters, assigns reviewers, opens "grader unsure" alerts,
      and builds the mentor page. Runs event-driven on Cloud Run + Cloud Tasks
      (`automation/server/README.md`, with the manual `course-ops` workflow as a fallback). Student
      repos hold **no secrets at all**.
    - **Student-admin App (`pulse-11905-student-admin`):** isolated to the `main`-only
      `student-admin` environment so co-mentors can add students from the GitHub web UI without
      giving the grading App admin or workflow-edit permissions.
- **Two secrets in the course repo's `course-ops` environment** (never organization secrets):
    - the grading App's **private key** (`COURSE_APP_PRIVATE_KEY`);
    - the **Claude API key** (`ANTHROPIC_API_KEY`) for AI proof review. Without it, AI review is
      skipped with a note and you read every proof yourself. Set a **monthly spend cap** in the
      Claude Console (expect about $2 per student per month).
- **The docs site and mentor page** on GitHub Pages (`docs.yml` and `mentor-page.yml`).

For first-time setup, follow [Create the course App](app-setup.md) (three steps, about ten minutes).

## Adding a student {#add-student}

### In the browser (no CLI, no git, no org-owner access)

Anyone with **Write** access to `frc-course` can onboard a student in under a minute:

1. Open the course repo on GitHub → **Actions** → **Add student** → **Run workflow**.
2. Fill in the form:
    - **`github`**: the student's exact GitHub username (e.g. `noa-k`).
    - **`name`**: display name shown on the mentor page and comments (e.g. `Noa K`).
    - **`language`**: `en` (English) or `he` (Hebrew) — sets their feedback and PR template language.
    - **`pro`**: check only if the team has Phoenix Pro licenses (unlocks the optional Pro chapter after 1.4).
    - **`dry_run`**: optionally check first to preview every API call without creating anything.
3. Click the green **Run workflow** button and wait ~15 seconds for it to turn green.

The workflow automatically:

- creates `<org>/<student>-robot` from `robot-template` (merge commits only, issues on);
- gives the student write access, gives the `course-students` team read access, and invites the student to the team;
- protects `main` with a ruleset requiring a PR and a green `course / grade` check from the course App only;
- commits their `course.yml`, chapter 0.1's PR template in their language, and the four grading workflows;
- creates the course labels (`need help`, `revise`, `revise-suggested`, `robot-run`, `on-robot:M1..M4`);
- appends the student to `roster.yml` on `main` (which immediately refreshes Cloud Run's roster cache).

Open the finished run's **Summary** to copy the link to their new repo, then send the student these
three steps:

1. Accept the organization invitation in their email (or at `github.com/<org>`).
2. Check `course.yml` in their repo (`name`, `language`, `pro`).
3. Follow [Start here](../index.md).

??? note "Alternative: adding a student from the command line (org owner)"
    From the course repo's `automation/` folder with your own admin token (`export COURSE_ADMIN_TOKEN=$(gh auth token)`):

    ```bash
    python -m courseauto.setup_student --course-root .. --github <their GitHub login> --name "Noa K" --language he
    git commit -am "Add Noa K to roster" && git push
    ```

    Add `--pro` for Phoenix Pro and `--dry-run` to preview first.

### Updating or removing a student

- **Change language or Phoenix Pro:** edit `course.yml` directly in the student's repo (in GitHub's
  web editor or via a PR). The grader reads it on every run.
- **Record a completed milestone check-in:** open `roster.yml` in `frc-course` in GitHub's web
  editor and add the milestone (e.g. `M1`) to that student's `checkins:` list.
- **Remove a student who left:** delete their entry from `roster.yml` in `frc-course`. Their repo
  stays archived/untouched, and they leave the mentor page on the next hourly refresh.

## The first session {#first-session}

Plan about 1.5 hours together, in person if you can, with every student's laptop:

1. **Setup.** Everyone works through [Setup](../setup.md). Watch for Windows user names with
   Hebrew letters: those students need `GRADLE_USER_HOME` before their first build. Most first-day
   problems are in [FAQ and troubleshooting](../faq.md#setup).
2. **How the course works.** Walk through [How the course works](../how-it-works.md) in 10
   minutes: one PR per chapter, the checklist, `/hint`, the `need help` label, proofs, check-ins.
3. **The two habits that matter most:** push at the end of every session (the mentor page only sees
   what's pushed), and follow the [AI-use rule](../ai-use.md) (the "you write" code is theirs).
4. **Start chapter 0.1 together,** up to the first green build in sim. The rest of 0.1 they can do
   at home.

The first student through each chapter has no teammate to review them: the AI reviews their code
and the chapter is in your weekly sample. From the second student on, reviewers rotate among those
who have merged it.

## How to coach {#coaching}

The course is built so students diagnose their own robot from evidence rather than copying fixes.
Four habits keep that working:

1. **Read the PR before opening their laptop.** Check the latest checklist comment, the failing
   graph/log link, and which hints they already used.
2. **Point at evidence, never at code.** Name a log key, a graph feature, or a section of the
   chapter page ("look at `Arm/PositionDeg` right after 1.5 s" — not "change line 42 to `kG`").
3. **Treat `revise` as normal engineering review.** A `revise` label never blocks a student's next
   chapter; frame it as "your proof needs one more sentence explaining *why*", not as a failure.
4. **Let the hint ladder work first.** If a student asks for help right after their first red push,
   point them to `/hint <task>` before stepping in.

## Your week {#week}

### What reaches you {#what-reaches-you}

- **Right away, through GitHub notifications** (email or the app):
    - a **`need help`** label on a student's PR mentions you on that PR;
    - a **`grader-unsure`** alert mentions you on the course repo;
    - a **`course-ops-alert`** issue mentions you if the webhook queue ever exhausts all retries
      during a long GitHub outage.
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
| `course-ops-alert` | the webhook worker, on `frc-course`, if retries exhausted during an outage | Run **Actions → `course-ops` → Run workflow** (`minutes: 0`) once GitHub recovers, then close the issue. |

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
5. Add the milestone (e.g. `M1`) to their `checkins:` in `roster.yml` so they leave the "due" list.

Over the course that's 40 minutes per student. Students know the rule from the
[AI-use page](../ai-use.md).

## Robot runs {#robot-runs}

Robot runs are optional and never block anyone. Be there for safety, especially the first time a
student enables a robot. The [robot-side guide](../robot-side.md) is what students read; hold
them to its checklist. The workflow checks the log (REAL mode, a commit on `main`, a clean build,
looser behavior limits) and adds the `on-robot` label itself.

## Quick operations troubleshooting {#ops-trouble}

Everything below can be fixed straight from GitHub's browser UI:

- **Checklist comment hasn't appeared after a student's `grade` run finished:** the student can
  always read the instant preview in the `grade` run's **Summary**. If the bot comment or
  `course / grade` check is still missing after ~30 seconds, open `frc-course` → **Actions →
  `course-ops` → Run workflow** (`minutes: 0`) to enqueue a fresh pass immediately.
- **Required check says "Not graded … was changed":** the student's PR modified one of the
  `.github/workflows/*.yml` files. Have them restore that file from `main` and push again.
- **Required check stays yellow ("Action required") on a passing PR:** the PR is still a **Draft**
  — ask the student to click **Ready for review** so the hidden checks run.
- **`course-ops-alert` issue opened on `frc-course`:** GitHub had a transient outage longer than
  the webhook queue's retry window (~20 min). Click **Actions → `course-ops` → Run workflow**
  (`minutes: 0`) once GitHub is back, then close the alert issue.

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
