# Mentor setup: the GitHub organization, once per course

This is the one-time setup for the GitHub side. About an hour. After that, adding a student is one
command (step 8) and the weekly routine is at the end.

Placeholders used below and in the files:
- `COURSE_ORG`: your organization's login, e.g. `pulse-11905-course`;
- `COURSE_REPO`: the course repo's name, e.g. `frc-course`;
- the template repo is called `robot-template` here (set `templateRepo` in `roster.yml` if not).

## 1. The organization
1. Create a GitHub organization (the **Free** plan is enough: every repo is public, so Actions
   minutes are free).
2. Settings → Actions → General:
   - "Allow all actions and reusable workflows" (or at least: GitHub's own actions,
     `gradle/actions/*`, and reusable workflows from `COURSE_ORG/COURSE_REPO`);
   - Workflow permissions: leave the default; every workflow asks for exactly what it needs.

## 2. Teams
Create two teams in the org:
- `course-students`: every student joins it (setup does it). It gets **read** on every student
  repo, so teammates can review each other.
- `course-bot`: only the bot account. It gets **write** on student repos and is the ruleset's
  **bypass** actor, so the bot can commit chapter materials straight to `main`.

## 3. The bot account and `COURSE_BOT_TOKEN`
1. Create a separate GitHub account for the bot (e.g. `pulse-course-bot`), make it an org member
   and put it in `course-bot`. Make it an **org owner** (simplest), or give it admin on the course
   and template repos and permission to create repos.
2. As the bot, create a token. Either:
   - **classic PAT** with scopes `repo`, `workflow`, `admin:org`; or
   - **fine-grained PAT**, resource owner = the org, all repositories, with repository
     permissions Administration (RW), Contents (RW), Issues (RW), Pull requests (RW), Workflows (RW),
     Metadata (R), and organization permission Members (RW).
   The `workflow` scope is needed because setup edits the workflow files in each new repo.
3. Org → Settings → Secrets and variables → Actions → **New organization secret**:
   `COURSE_BOT_TOKEN`, repository access: all repositories.
4. Put the bot's login in `roster.yml` as `bot:` (its commits are skipped by the commit-message check).

## 4. The Claude API key (`ANTHROPIC_API_KEY`)
1. In the Claude Console, create an API key for the course and set a **monthly spend cap**
   (plan 13: about $2 per student per month; e.g. $20 for 6 students).
2. Org secret `ANTHROPIC_API_KEY`, all repositories.
Without it, everything still works; the AI advice on proofs and peer reviews is skipped with a
note, and you read proofs yourself in the weekly batch.

## 5. The course repo
1. Create `COURSE_ORG/COURSE_REPO` (public) and push `pulse-course/course/` to it.
2. Edit `roster.yml`: `org: COURSE_ORG`, `courseRepo: COURSE_REPO`, `mentor:` your login, `bot:`,
   the two team slugs; **delete the two example students**.
3. Tag the version the student repos pin: `git tag v1 && git push origin v1`. To ship a fix to all
   students later, move the tag: `git tag -f v1 && git push -f origin v1` (breaking changes get `v2`
   and a template update).
4. Settings → Pages: source "Deploy from a branch", branch `gh-pages`, folder `/ (root)`. The
   branch appears after the first run of the `docs` workflow (run it by hand once:
   Actions → docs → Run workflow). The site then has:
   - `/` the course website (English and Hebrew),
   - `/maven/` the world library,
   - `/mentor/` your page (updated hourly by `mentor-page`).
5. Optional repo variable `TEMPLATE_REPO` = `COURSE_ORG/robot-template` (calibration's default is
   exactly that).
6. Optional but recommended: create a **private** repo (e.g. `COURSE_ORG/mentor-notes`; free
   orgs can have private repos) and set the course repo variable `MENTOR_PRIVATE_REPO` to it. The
   mentor page and the course repo's issues are public, so similarity flags there show only counts
   per chapter; the weekly issue naming the pairs goes to this private repo.

## 6. The template repo
1. Create `COURSE_ORG/robot-template` (public), push `pulse-course/template/` to it, and tick
   Settings → **Template repository**.
2. Leave `COURSE_ORG/COURSE_REPO` in its four workflow files as it is: setup replaces it in each
   student's copy. (If you'd rather fill them in once here, do; setup then has nothing to replace.)

## 7. Labels on the course repo
The workflows create what they need (`grader-unsure`, `weekly-summary`) on first use. Watch the
course repo (Watch → All activity) so "grader unsure" alerts and the weekly issue reach you by
email.

## 8. Adding a student
From a clone of the course repo, with the bot token in your shell:

```bash
export COURSE_BOT_TOKEN=...            # the bot's token (never commit it)
export PYTHONPATH=automation
python -m courseauto.setup_student --course-root . --github noa-k --name "Noa K" --language he --dry-run
python -m courseauto.setup_student --course-root . --github noa-k --name "Noa K" --language he
git commit -am "Add Noa to the roster" && git push
```

`--dry-run` prints every API call first. Add `--pro` for a team with Phoenix Pro licenses. The
script creates `COURSE_ORG/noa-k-robot` from the template, gives Noa write and the team read,
sets the rules (changes reach `main` only through a PR with `grade / grade` green; merge commits
only), writes `course.yml` and her first PR template in her language, fills in the workflow
placeholders and creates the labels.

The student accepts the org invitation from their email, clones their repo, and starts chapter 0.1.

## 9. When a chapter isn't built yet
A student who merges ahead of the build gets a note; their progress file already lists the next
chapter as unlocked. When the chapter lands in the course repo (and `v1` moves), deliver its
materials:

```bash
python -m courseauto.materials deliver --course-root . --repo COURSE_ORG/noa-k-robot --chapter 2.1 --language he
```

## The weekly routine (about 2.6 h/week for 6 students, plan 11)
- **Monday:** the `weekly-summary` issue arrives: the table, proofs to read, "revise?"
  suggestions, similarity flags, unsure alerts and check-ins due. Tick items off in the issue.
- **Proofs:** read the AI's advice on each merged PR. Confirm a suggestion by replacing
  `revise-suggested` with `revise`, or just remove it. The student edits the proof section; that
  triggers a fresh AI review; you remove `revise` when it's good. Nothing is ever blocked.
- **"need help":** the label puts the PR on your page and in the weekly issue; answer on the PR.
- **"grader unsure":** an issue on the course repo, one per PR. The student isn't blocked. If one
  check keeps flaking, re-run calibration for its chapter (Actions → calibrate → chapter).
- **Check-ins:** after each milestone, 10 minutes per student ("explain your PR"). When done, add
  the milestone to that student's `checkins:` in `roster.yml`, and it leaves the "due" list.
- **Similarity flags:** worth a look, never an accusation (plan 10). Students never see them.

## Security: what a student can reach

Student repos run their workflows on `pull_request` from branches the student pushes, and a PR
may change `.github/workflows/*` too. So **every org secret shared with student repos is readable
by any student who wants it** (a workflow step in their own PR can print it). The course
workflows keep the bot token out of the student's Gradle build (it's only in the steps that call
GitHub), but that doesn't stop an edited workflow. Before real students:
- share `COURSE_BOT_TOKEN` with as few repos as possible, and prefer a **fine-grained token
  limited to the student repos and the course repo** over an org-owner classic PAT; rotate it
  between cohorts;
- give `ANTHROPIC_API_KEY` a low monthly spend cap (it is readable the same way);
- the longer-term fix is to move the privileged steps (materials commit, reviewer history,
  unsure alerts) to a workflow in the course repo or a GitHub App, so student repos need no
  org secret at all.

## First live run: check these once

The local tests (TESTING.md) can't check GitHub itself. On the first student PR, confirm:
- the checklist comment and labels appear (the jobs ask only for `pull-requests: write`, not
  `issues: write`, for PR comments and labels);
- `/event-start` re-runs the grade run (needs `actions: write` in `hint`);
- a robot-run zip and a proof image attached by drag and drop can be downloaded by the workflow;
- the required check shows as `grade / grade`.

## Troubleshooting
- **No checklist on a PR:** Actions tab of the student repo → `grade`. A red "Set up" step usually
  means the `@v1` tag is missing on the course repo, or the placeholders weren't replaced.
- **Materials didn't arrive:** `next-chapter` → `materials` job. "Resource not accessible" means
  `COURSE_BOT_TOKEN` is missing or the bot isn't in `course-bot` (ruleset bypass).
- **Required check never reports:** the ruleset's required check must be exactly `grade / grade`
  (the template's job id `grade` / the course workflow's job name `grade`).
- **Hebrew looks wrong:** every Hebrew string is a machine draft; fix it in the module's `S["he"]`
  table (comments) or in chapter.yml (hints, rubrics) and move the tag.
