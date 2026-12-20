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
   - Workflow permissions: **Read repository contents and packages permissions** (the default
     for new orgs); every workflow asks for exactly what it needs, and the student-side ones ask
     only to read.

## 2. Teams
Create one team in the org:
- `course-students`: every student joins it (setup does it). It gets **read** on every student
  repo, so teammates can review each other.

(There is no bot account and no bot team any more: the course GitHub App, §3, does that work.)

## 3. The course GitHub App (instead of a bot token)
Everything privileged runs with a short-lived installation token of a GitHub App that belongs to
the org — event-driven on Cloud Run (`courseauto.webhook`, see `automation/server/README.md`), with
`course-ops.yml` kept as a manual fallback (`workflow_dispatch`, no cron). Student repos hold **no
secret at all** (see "Security" below for why).

### 3a. The quick way: one command (about 10 minutes)

`courseauto.mentor_setup` does all of this section (and the `v1` tag of §5.3 and the Claude key of
§4.2) from the App manifest `automation/app-manifest.json`, idempotently. You need: the course repo
pushed (§5.1, so do that first) and a clone of it; to be an **owner** of the org; `gh` logged in as
you (`gh auth login`, then `gh auth refresh -s workflow,admin:org`); Python 3.11+ with PyYAML.

1. **Create the App.** On the course site: *For mentors → Create the course App*
   (`docs/en/mentor-guide/app-setup.md`), check the org name and click **Create the App on
   GitHub**, then **Create GitHub App** on the page GitHub shows (the permissions below are filled
   in; change the name if it's taken). GitHub sends you back with a code (single use, one hour) and
   the page shows the command with it. No site yet? Skip this step: run the command without
   `--code` and it serves the same form on `localhost` and catches the code itself.
2. **Run the command** from your clone (`--dry-run` first prints every call and changes nothing):
   ```bash
   cd automation
   python -m courseauto.mentor_setup --course-root .. --org COURSE_ORG --code <code>
   ```
   It opens the App's install page: choose **All repositories**, click **Install**; it waits for
   that. It asks for the course's Claude API key without echoing it (or reads
   `COURSE_ANTHROPIC_API_KEY` / `--anthropic-key-file`; never your shell's own
   `ANTHROPIC_API_KEY`; Enter skips it). It then, with **your** token:
   - **refuses to start** while the org has the secret `COURSE_BOT_TOKEN` or `ANTHROPIC_API_KEY`
     (step 6 below): it prints the `gh secret delete … --org` commands and changes nothing;
   - exchanges the code (`POST /app-manifests/{code}/conversions`) and keeps the App id, slug and
     private key in `~/.pulse-course/` (never in the repo; the key file is deleted once stored);
   - creates the `course-ops` environment (deployment branches: `main` only) and sets its secrets
     `COURSE_APP_PRIVATE_KEY` and `ANTHROPIC_API_KEY` (`gh secret set --env`), and the repo
     variable `COURSE_APP_ID`;
   - creates the tag `v1` (`courseRef`) on `main` if it doesn't exist (it never moves it);
   - creates the rulesets `course-repo-main` and `course-repo-tags` (step 7) and sets fork pull
     request approval for all outside collaborators (step 8);
   - writes `appSlug`/`appId` into `roster.yml` (and `org`, `courseRepo`, `mentor` while they're
     still the placeholders) and **commits it locally**.
3. **Review and push** that commit (`git show`, `git push`), then run `course-ops` once by hand
   (§5.5).

Run it again any time: it changes only what isn't right (a loosened ruleset, a changed variable)
and says "nothing to change" otherwise. If it stops with "NOT DONE: the App isn't installed",
install it from the printed link and run it again without `--code`. If the code expired after the
App was created, generate a private key in the App's settings and run it with
`--private-key FILE --app-id N --app-slug SLUG`.

What it can't do for you: install the App (GitHub has no API for that; it opens the page), make
the Claude key and its spend cap (§4.1), and delete old org secrets (it tells you to).

### 3b. By hand (the fallback)

The same, click by click.

1. Org → Settings → Developer settings → GitHub Apps → **New GitHub App**:
   - name: e.g. `pulse-course` (its comments appear as `pulse-course[bot]`); homepage: the
     course's docs site;
   - **Webhook**: initially untick **Active** while creating the App; once the Cloud Run webhook
     server (`automation/server/README.md`) is deployed, enable **Active**, point the URL at
     `<cloud-run-url>/webhook`, subscribe to **Push** and **Workflow run**, and set the shared
     HMAC secret;
   - **Repository permissions**, exactly these:
     | permission | access | used for |
     |---|---|---|
     | Actions | Read and write | list/download/delete the student repos' `course-*` artifacts; re-run a grade run (5.3 `/event-start`) |
     | Checks | Read and write | the required check `course / grade` |
     | Contents | Read and write | materials and progress commits to `main`, the `grader-assets` branch |
     | Issues | Read and write | comments, labels, robot runs, "grader unsure" and weekly issues |
     | Pull requests | Read and write | PR comments and labels, reviewer requests |
     | Metadata | Read-only | (always) |
     Leave everything else at *No access*: in particular **Workflows** and **Administration**
     (the App can't change workflow files or settings) and every organization permission;
   - "Where can this GitHub App be installed?": **Only on this account**.
2. Create it, note the **App ID** (a number, not a secret), then **Generate a private key**
   (a `.pem` file downloads). Keep the file only until step 5, then delete it.
3. Install the App on the org: **All repositories** (new student repos are covered automatically)
   or, if you prefer, *Only select repositories*: the course repo, every `*-robot` repo and the
   private mentor repo (then add each new student repo after setup).
4. Put the App in `roster.yml`: `appSlug:` (the App's URL name, e.g. `pulse-course`) and `appId:`
   (the number). Setup makes it the only source of the required check and the ruleset's bypass
   actor (materials commits), so the old `bot`/`botTeam` keys are gone.
5. Course repo → Settings → **Environments** → New environment `course-ops`:
   - **Deployment branches and tags: Selected branches → `main` only** (so only workflows on
     `main`, which only you can change, ever get the secrets);
   - environment secret `COURSE_APP_PRIVATE_KEY` = the whole `.pem` file's text;
   - (§4) environment secret `ANTHROPIC_API_KEY`.
   Course repo → Settings → Secrets and variables → Actions → **Variables**: `COURSE_APP_ID` = the
   App ID. Optional variables: `COURSE_REF` (default `v1`, the tag students are pinned to; keep it
   equal to `courseRef` in `roster.yml`),
   `COURSE_DOCS_URL`.
6. **Organization secrets: none.** If an older setup created `COURSE_BOT_TOKEN` or
   `ANTHROPIC_API_KEY` as organization secrets, **delete them**, and revoke the old bot token
   (it was readable by every student). If you ever must add an org secret, set its repository
   access to *Selected repositories* (the course repo only), never *All repositories*.
7. Course repo → Settings → Rules: a **branch** ruleset on `main` (PR required, no force push) and
   a **tag** ruleset on `v*` (restrict creations, updates and deletions), each with **only you**
   as bypass actor. The App has `contents: write` everywhere it's installed; these keep it (or
   anyone holding its token) from changing the course code and the tag that `course-ops` and
   every student run use.
8. Course repo → Settings → Actions → General → "Fork pull request workflows from outside
   collaborators": **Require approval for all outside collaborators** (the course repo is public).

Setup (§8) runs on your machine with **your own** token, never in a workflow:
`export COURSE_ADMIN_TOKEN=$(gh auth token)` (it needs admin on the org's repos and the `workflow`
scope: `gh auth refresh -s workflow,admin:org`).

## 4. The Claude API key (`ANTHROPIC_API_KEY`)
1. In the Claude Console, create an API key for the course and set a **monthly spend cap**
   (plan 13: about $2 per student per month; e.g. $20 for 6 students).
2. Store it as an **environment secret of `course-ops`** in the course repo (§3.5), nowhere else.
   Only the `course-ops` job sees it; it never runs student code. Each PR gets at most 5 AI proof
   reviews (one per proof text) and each submitted review one peer advice.
Without it, everything still works; the AI advice on proofs and peer reviews is skipped with a
note, and you read proofs yourself in the weekly batch.

## 5. The course repo
1. Create `COURSE_ORG/COURSE_REPO` (public) and push `pulse-course/course/` to it.
2. Edit `roster.yml`: `org: COURSE_ORG`, `courseRepo: COURSE_REPO`, `mentor:` your login, `appSlug:` + `appId:` (§3;
   `mentor_setup` writes these five), the student team slug; **delete the two example students**.
3. Tag the version the student repos pin: `git tag v1 && git push origin v1` (`mentor_setup`, §3a,
   does it when the tag doesn't exist yet). To ship a fix to all
   students later, move the tag: `git tag -f v1 && git push -f origin v1` (breaking changes get `v2`
   and a template update).
4. Settings → Pages: source "Deploy from a branch", branch `gh-pages`, folder `/ (root)`. The
   branch appears after the first run of the `docs` workflow (run it by hand once:
   Actions → docs → Run workflow). The site then has:
   - `/` the course website (English and Hebrew),
   - `/maven/` the world library,
   - `/mentor/` your page (updated hourly by `mentor-page`).
5. **Webhook & manual fallback:**
   - Run **Actions → `course-ops` → Run workflow** once by hand (`minutes: 0`) and check it ends
     green: that proves the App ID, key, and installation.
   - For real-time grading (no cron polling), deploy the Cloud Run webhook server
     (`automation/server/README.md` and `.github/workflows/deploy-webhook.yml`), then enable the
     App's webhook (`push` + `workflow_run`) pointing at `<cloud-run-url>/webhook`. A student's
     checklist and required `course / grade` check then arrive within seconds of their `grade`
     run finishing (and they also see the same checklist preview immediately in the run's
     **Summary**).
   - `course-ops.yml` has **no cron schedule**: it stays enabled purely as the manual mentor
     escape hatch (**Actions → course-ops → Run workflow**, `minutes: 0` for one pass, or a number
     of minutes for temporary polling if the webhook server is ever offline) and an optional
     `repository_dispatch` (`course-event`) target.
6. Optional repo variable `TEMPLATE_REPO` = `COURSE_ORG/robot-template` (calibration's default is
   exactly that).
7. Optional but recommended: create a **private** repo (e.g. `COURSE_ORG/mentor-notes`; free
   orgs can have private repos) and set the course repo variable `MENTOR_PRIVATE_REPO` to it. The
   mentor page and the course repo's issues are public, so similarity flags there show only counts
   per chapter; the weekly issue naming the pairs goes to this private repo.

## 6. The template repo
1. Create `COURSE_ORG/robot-template` (public), push `pulse-course/template/` to it, and tick
   Settings → **Template repository**.
2. Leave `COURSE_ORG/COURSE_REPO` in its four workflow files as it is: setup replaces it in each
   student's copy. (If you'd rather fill them in once here, do; setup then has nothing to replace.)
   Don't add anything to those files: the course grades only runs of the caller exactly as
   setup wrote it (one job calling the course workflow at the pinned tag, no secrets).

## 7. Labels on the course repo
The workflows create what they need (`grader-unsure`, `weekly-summary`) on first use. Watch the
course repo (Watch → All activity) so "grader unsure" alerts and the weekly issue reach you by
email.

## 8. Adding a student

### Option A: One-click GitHub GUI (recommended — no CLI, no git, no org-owner access)
Anyone with **Write** access to `COURSE_ORG/COURSE_REPO` can add a student directly in the browser:

1. Open **Actions → Add student → Run workflow** (`add-student.yml`).
2. Fill in `github` (their GitHub username), `name` (display name), `language` (`en` or `he`), and
   `pro` (Phoenix Pro). Tick `dry_run` first if you want a preview without creating anything.
3. Click **Run workflow**. The workflow runs inside the `main`-only `student-admin` environment
   using the separate `student-admin` GitHub App (`automation/student-admin-manifest.json`),
   provisions `<org>/<student>-robot`, commits the `roster.yml` update to `main` (which
   immediately refreshes Cloud Run's roster cache), and prints the repo link in the run summary.

### Option B: From the command line (org owner)
From a clone of the course repo, with your own admin token in your shell:

```bash
export COURSE_ADMIN_TOKEN=$(gh auth token)   # your own token; never stored anywhere else
export PYTHONPATH=automation
python -m courseauto.setup_student --course-root . --github noa-k --name "Noa K" --language he --dry-run
python -m courseauto.setup_student --course-root . --github noa-k --name "Noa K" --language he
git commit -am "Add Noa to the roster" && git push
```

`--dry-run` prints every API call first. Add `--pro` for a team with Phoenix Pro licenses. The
script creates `COURSE_ORG/noa-k-robot` from the template, gives Noa write and the team read,
sets the rules (changes reach `main` only through a PR with `course / grade` green, and only the
course App may report that check; merge commits only; the App may bypass for materials), writes
`course.yml` and her first PR template in her language, fills in the workflow placeholders and
creates the labels.

The student accepts the org invitation from their email, clones their repo, and starts chapter 0.1.

## 9. When a chapter isn't built yet
A student who merges ahead of the build gets a note; their progress file already lists the next
chapter as unlocked. When the chapter lands in the course repo (and `v1` moves), deliver its
materials:

```bash
python -m courseauto.materials deliver --course-root . --repo COURSE_ORG/noa-k-robot --chapter 2.1 --language he
# with COURSE_ADMIN_TOKEN set (you're an admin, so main's ruleset lets you through)
```

## 10. Fixing a file students already have (course updates)
When you fix the template (`robot-template` `main`) or the materials of a chapter students have
already unlocked, `courseauto.updates` brings the fix to them without touching their own work. It
compares three versions of each course file: what the course delivered (recorded in the student's
`.github/course-progress.yml`), what is on their `main` now, and the course's current version.

- **The student hasn't touched the file:** the bot commits the new version to their `main`, merges
  `main` into their open PRs (GitHub's "update branch"), and opens a short "Course update" issue
  in their language: run `git pull`.
- **The student changed it, an open PR of theirs changes it, or it's a workflow file:** nothing
  is changed; you get a `course-update` issue on the course repo listing the files and why. Bring
  the fix in by hand (with the student, or a PR into their `main`). Once the file matches the
  course's version, the next run records it.

The release order: fix it in the template or the chapter's `materials/`, add a note for students
to `chapters/updates.yml` (optional; matched by file), move `v1` (the worker runs the course at
`v1`), then **Actions → `course-ops` → Run workflow** with *task* `update-plan` (shows what would
happen, changes nothing) and then `update`. *repo* narrows it to one student.

Workflow files (`.github/workflows/*`) need a token with the `workflow` scope, which the course
App deliberately lacks. Deliver them from your machine:

```bash
python -m courseauto.updates push --course-root . --workflows [--repo COURSE_ORG/noa-k-robot]
# with COURSE_ADMIN_TOKEN set (gh auth token, with the workflow scope)
```

Repos created before the delivery record existed have none: `plan` says so, and
`python -m courseauto.updates adopt --course-root . --repo COURSE_ORG/noa-k-robot` records their
current files as delivered. Only adopt a repo whose student hasn't changed course files yet (e.g.
no work yet); otherwise their changes would count as the course's version.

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

## What a student waits for after a push

1. **The `grade` run in their repo** (a GitHub runner; it queues only when the org's 20
   concurrent jobs are all busy, see "Author jobs and class hours" below): about a minute of
   setup, the public scenarios, then the hidden ones when the PR is ready for review.
2. **The checklist preview**, the moment that run ends: the PR's checks list shows
   `grade / run the grader`; its **Details** link opens the run, whose **Summary** has the same
   checklist the course is about to post (without graphs), and the log's last notice links there.
   It's written with no token and is only a preview: the student's own build ran in that job.
3. **The course's answer**: GitHub delivers `workflow_run.completed` directly to the Cloud Run
   webhook server (`courseauto.webhook`), which verifies the HMAC signature, checks the artifact,
   commits the graphs, and posts the checklist comment and required check `course / grade` within
   a few seconds (no cron polling, no extra Actions runner needed). If the webhook ever hits a
   transient GitHub 5xx/429 or artifact-listing lag, it retries with exponential backoff; a
   mentor can also run **Actions → `course-ops` → Run workflow** (`minutes: 0`) at any time.

The preview is deliberately not a check run: that would need `checks: write` for the job that
runs the student's code (so the student's code could write check runs too), and it could still
never be the required check (the ruleset accepts `course / grade` from the course App only).

### Author jobs and class hours

Every job in the org shares one pool of runners: on GitHub Free, **20 jobs at once** across all
the org's repos, with no priorities. A `prove` run with `--calibrate` can take 12 of them
(6 prove + 6 calibration shards), two authors' runs more, and then a student's `grade` job and
the next `course-ops` run wait in the same queue (a measured `prove` run spent about half of its
1780 s queueing). Concurrency groups don't help: they only serialize runs, and a group keeps one waiting
run, so they can't hold a queue of author runs. What there is:

| Option | Cost | What it does |
|---|---|---|
| **Run author proving in another account** (the course in `COURSE_ORG`, `prove`/`variance` in the authors' own org or a fork there) | free | each org has its own 20-job pool: students and `course-ops` never wait for an author. The best fix when the course goes live. |
| **`AUTHOR_MAX_PARALLEL`** (org or course-repo variable; default 6, variance 8) | free | the cap of each author matrix (`prove`'s prove and calibrate jobs, `variance`'s runs). Before class: `gh variable set AUTHOR_MAX_PARALLEL --body 2 --org COURSE_ORG` (6 students + `course-ops` + 2 + 2 leaves room); after: `gh variable delete …`. A variable can't follow the clock by itself (no workflow token may change variables), so setting it is part of the class routine. |
| **`CALIBRATE_MAX_PARALLEL`** (default 4) | free | the weekly `calibrate` and nightly `fidelity` matrices; they run at 01:23 / 02:15 UTC, off class hours, and skip automatically during `COURSE_OPS_CLASS_HOURS`. |
| **`COURSE_OPS_CLASS_HOURS`** (UTC hours, e.g. `12-19`) | free | scheduled `calibrate` and `fidelity` runs skip automatically inside these UTC hours so author QA never competes with class. |
| Runner groups / larger runners | paid (Team or Enterprise; larger runners are billed per minute even for public repos) | a pool reserved for student repos. |
| A self-hosted runner for author jobs only (a runner group limited to the course repo's `prove`/`variance`/`calibrate`) | free, a machine to keep running | moves author load off the shared pool. Never let student repos (or fork PRs of the public course repo) use it: student code would run on that machine. |

## Security: what a student can reach

**The threat.** Student repos are public, each student has write access to their own repo, and a
PR runs the workflow files of its own branch. So a student controls everything that runs in their
repo, `.github/` included: any secret a student repo can see, a student can print. Until December
2026 the student repos received `COURSE_BOT_TOKEN` (an org-owner PAT) and `ANTHROPIC_API_KEY`
through `secrets: inherit`; that is what this design removes.

**The design** (DESIGN §6):
- **Student repos have no secrets.** Their four workflows (`grade`, `robot-run`, `hint`,
  `next-chapter`) ask only to read (`hint`/`next-chapter`: no token permission at all) and pass no
  secrets. `grade` and `robot-run` run the course's grader on the student's code (that's untrusted
  code, but it now sits next to nothing worth stealing) and upload the results as an artifact;
  `hint` and `next-chapter` upload only the event (`notify.yml`).
- **All privileged work runs in `courseauto.ops`** — live on Cloud Run (`courseauto.webhook`,
  with secrets in GCP Secret Manager) and via the manual fallback `course-ops.yml` in the course
  repo's `course-ops` environment (secrets for `main` only), using the course App's installation
  token (one hour, the five permissions in §3, nothing that can touch workflows or settings) and
  the Claude key. It never checks out or runs student code. For each artifact it:
  - checks **where it came from**: a `course-grade` artifact counts only from a `pull_request` run
    of `.github/workflows/grade.yml` in that same repo (not a fork) that called the course's
    `grade.yml` at the pinned tag's commit, with the caller file exactly as setup wrote it (one
    job, the course workflow, the course's inputs, no secrets) both at the run's commit and on
    `main`; and only for the PR whose head is that commit (same for `course-robot-run`);
  - **validates the content as untrusted data**: zip entries (no symlinks, `..`, absolute paths;
    size and count limits), `results.json` (schema, the PR's chapter, the set, only the chapter's
    declared checks and all of them, safe graph/log paths), and every string is neutralized
    before it reaches a comment (no `<!--`/`-->`, no @mentions), so it can't forge the hidden state
    marker or ping anyone;
  - re-reads everything else from the API: the PR (head, base, body, files), the comment behind a
    `/hint`, the review, the robot-run issue (and repeats the robot log checks itself). A
    `course-event` payload is only a pointer; a forged one can only make the course look at
    something real again (each `/hint` is answered once, each review advised once, each proof
    text reviewed by the AI once, at most 5 times per PR);
  - posts the result and the **required check `course / grade`** as a check run. The ruleset
    accepts that check **only from the App** (`integration_id`), so a check a student's own
    workflow posts with the same name doesn't count.
- A refused artifact turns the check red with the reason ("the course couldn't use this grade
  run: …"); it never passes.
- The AI review sends the proof as data in the user message (the rubric and instructions are in
  the system prompt); the model's answer is posted as text, neutralized like the grader's.
- **Student-editable things are advice, not authority.** A student can edit any comment and label
  in their own repo (write access), including the course's checklist comment and its hidden state.
  That state only drives hints and the mentor page (trust by default, plan 10). The merge gate
  reads the App's own check run, which students can't edit.

**What is left** (accepted, plan 10 "Locking the grader" is deliberately not part of the course):
- The grader runs the student's code in the same JVM and Gradle build that writes
  `results.json`. A student who writes code to fake a result (e.g. a shutdown hook that rewrites
  the file) gets a "pass" for that chapter. It's visible in their PR diff, `build.gradle` and
  workflow changes fail the allowed-files check, and the check-ins are there for exactly this.
- A student can always mislead the course about their own repo (edit labels, comments, robot-run
  logs). None of it reaches another student, the course repo or a secret.
- If the App's private key ever leaks (a mentor's laptop, a compromised course repo `main`),
  rotate it in the App settings; it can do what the five permissions allow on the repos it's
  installed on, but not change workflows, settings or members.

Before real students: confirm §3.6 (no org secrets; the old bot token revoked) and §3.7 (the
course repo's `main` protected).

## First live run: check these once

The local tests (TESTING.md) can't check GitHub itself. On the first student PR, confirm:
- the webhook answers: the checklist comment (by `<appSlug>[bot]`) and the check
  `course / grade` appear within seconds of the student's `grade` run finishing, the run's
  **Summary** already showed the checklist preview (the log ends with a "Checklist preview"
  notice), and the GitHub App's **Advanced → Recent Deliveries** tab shows `200 OK`;
- the run object of a student `grade` run lists the course's `grade.yml` under
  `referenced_workflows` (`gh api repos/ORG/x-robot/actions/runs/ID --jq .referenced_workflows`)
  with the commit of the `v1` tag: `courseauto.ops` relies on it;
- `/event-start` re-runs the grade run (the App's `actions: write`);
- a robot-run zip and a proof image attached by drag and drop can be downloaded by the App's token
  (private-repo attachments may need a browser session);
- the ruleset shows the required check `course / grade` with the App as its source, and a PR
  can't be merged before it's green; a draft whose public checks pass shows it as "Action
  required" ("Public checks pass: mark Ready for review…"), and after **Ready for review** it
  turns green only once the hidden run reports;
- a test PR that edits `.github/workflows/grade.yml` gets a red "Not graded" check.

## Troubleshooting
- **No checklist on a PR:** the `grade` run's Summary shows the preview even when the course
  side is behind. Then the student repo's Actions tab → `grade` (it must end green: a
  red "Set up" step usually means the `@v1` tag is missing on the course repo, or the placeholders
  weren't replaced). Then the course repo's Actions tab → `course-ops`: its summary lists each
  artifact it handled and what happened ("rejected: …" says why). A red "Get the course App's
  installation token" step means `COURSE_APP_ID`, the `course-ops` environment's
  `COURSE_APP_PRIVATE_KEY`, or the App's installation on the org is missing.
- **"Not graded … was changed":** the student's PR edits a course workflow file. Ask them to
  restore it from `main`.
- **"another version of the course's grade.yml":** the `v1` tag moved while the run was going;
  the student pushes again (or re-runs the `grade` run).
- **Materials didn't arrive:** `course-ops` summary for that repo. "Repository rule violations"
  means the ruleset's bypass list lacks the App (`appId` in `roster.yml` when setup ran).
- **Required check never reports:** the ruleset's required check must be exactly
  `course / grade` with the course App as its source.
- **Hebrew looks wrong:** every Hebrew string is a machine draft; fix it in the module's `S["he"]`
  table (comments) or in chapter.yml (hints, rubrics) and move the tag.
- **Mentor page privacy:** `mentor-page.yml` uploads `site/mentor/index.html` as a workflow
  artifact by default instead of publishing student names/streaks to unauthenticated, search-indexed
  public `gh-pages`. Download it from **Actions → `mentor-page` → Artifacts** (note: on a public
  repo, signed-in GitHub users can still access Actions artifacts; configure `MENTOR_PRIVATE_REPO`
  for strictly private mentor reporting). Set `MENTOR_PAGE_PUBLIC=true` only if you intentionally
  want a public `/mentor/` page.
- **WPILib 2027 alpha / PhotonLib snapshot pruned:** `world/build.gradle` and `ch4_1` pin a
  PhotonLib dev snapshot (`dev-v2027.0.0-alpha-2-90-g36248706`). If PhotonVision prunes that
  snapshot from `maven.photonvision.org/repository/snapshots`, bump `photonVersion` in
  `world/build.gradle` and `chapters/ch4_1/materials/vendordeps/photonlib.json` to the newest
  compatible 2027 snapshot/release (or publish the cached Maven artifacts into `docs.yml`'s
  `site/maven`), re-prove `4.1`–`4.5`, and deliver the vendordep update via `courseauto.updates`.
