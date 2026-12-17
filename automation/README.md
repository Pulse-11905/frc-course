# courseauto: the GitHub side of the course

Python 3.11+ package, **stdlib + PyYAML only**. Pure functions (rendering, state, rules) with unit
tests, plus thin CLIs that the course workflows run as

```bash
PYTHONPATH=<course>/automation python -m courseauto.<module> <command> [options]
```

In the student-repo workflows the course repo is checked out at `.course`, so
`PYTHONPATH=.course/automation`; `course-ops.yml` also checks the pinned course version out at
`.course`; the course repo's other workflows use `automation`. Nothing is installed
(`pyproject.toml` is metadata only).

**Two sides** (DESIGN §6, MENTOR-SETUP.md "Security"). Student repos have **no secrets**: their
workflows (`grade`, `robot-run`, and `notify` for hints and merges) run with a read-only token,
run the grader on the student's code and leave an artifact. Everything that writes to GitHub runs
through `courseauto.ops` with the course GitHub App's installation token — event-driven on Cloud
Run via `courseauto.webhook` (with `course-ops.yml` as a manual `workflow_dispatch` fallback, no
cron): it checks where each artifact came from, validates it as untrusted data and then calls the
modules below as libraries (`grade.report`, `hints.handle_comment`, `materials.unlock_merged`,
`summary.post`, `reviewers.assign`, `review.proof_flow`/`peer_flow`, `robot_run.check_issue`/
`post_result`). The modules' CLIs stay for local runs and tests.

Setting up the org for the first time: **[MENTOR-SETUP.md](MENTOR-SETUP.md)**.

## Tests

```bash
cd course/automation
python -m unittest discover -s tests
```

No network: GitHub is an in-memory fake (`tests/fakes.py`), the Claude API and the Gradle
runner are injected fakes, and grader output is hand-written `results.json` fixtures
(`tests/fixtures/results/`) that follow DESIGN §4 exactly, plus real grader output recorded by
`tests/record_graded.py` (`tests/fixtures/graded/`). The end-to-end tests run the real workflow
YAML with a small local runner (`tests/wfrun.py`) against that fake GitHub: see
**[TESTING.md](TESTING.md)** for every path and how it is tested. `tests/test_workflows.py` parses every
workflow YAML and checks that callers and reusable workflows agree (inputs, secrets, permissions,
the required check name, step outputs, and that every `python -m courseauto...` line parses with
the real CLI).

## Secrets and environment variables

| Name | Kind | Where | Used for |
|---|---|---|---|
| `COURSE_APP_PRIVATE_KEY` | **environment secret** of `course-ops` (course repo, `main` only) | `course-ops.yml`, `mentor-page.yml` | minted into `COURSE_APP_TOKEN` by `actions/create-github-app-token` with an explicit permission list |
| `COURSE_APP_TOKEN` | the App's installation token (1 h) | `courseauto.ops`, `mentor_page` | everything that writes: comments, labels, the `course / grade` check run, `grader-assets`, materials commits to `main` (ruleset bypass), "grader unsure" issues, re-runs, deleting consumed artifacts |
| `ANTHROPIC_API_KEY` | **environment secret** of `course-ops` | `course-ops.yml` only | AI advice on proofs and peer reviews (`review`). Optional: without it the AI part is skipped with a note. Set a monthly spend cap in the Claude Console. |
| `COURSE_ADMIN_TOKEN` | the mentor's own token, on the mentor's machine only (default for `mentor_setup`: `gh auth token`) | `mentor_setup`, `setup_student`, `materials deliver` | creating repos, rulesets, writing the caller workflows |
| `COURSE_APP_LOGIN` | optional env | | limits "our" comments to that author (`ops` and `mentor_page` take it from `roster.yml` `appSlug`) |
| `COURSE_APP_ID` | repo **variable** | course repo | the App's ID for `create-github-app-token` (also `appId` in `roster.yml`) |
| `COURSE_OPS_CLASS_HOURS` | repo **variable** (optional) | course repo | UTC hours (`12-19`) during which scheduled `calibrate.yml` and `fidelity.yml` skip automatically so author QA never crowds class runners |
| `GITHUB_TOKEN` | built in | every workflow | student repos: read only (`prepare` reads the PR's comments; `robot_run check` the compare API); course repo: `mentor-page`'s gh-pages push |
| `GITHUB_REPOSITORY`, `GITHUB_EVENT_PATH`, `GITHUB_RUN_ID`, `GITHUB_OUTPUT`, `GITHUB_STEP_SUMMARY` | built in | | event payload, outputs, job summary |
| `COURSE_REPO` | set by grade.yml from its input | | `owner/name` of the course repo, for unsure alerts |
| `COURSE_DOCS_URL` | set from the `docs-url` input | | base URL of the docs site; checklist and hint links go to `<base>/[he/]chapters/<folder>/#task-N`. Empty: `https://<owner>.github.io/<course-repo>` from `COURSE_REPO` |
| `MENTOR_PAGE_URL` | set by mentor-page.yml | | link in the weekly summary issue |
| `MENTOR_PRIVATE_REPO` | repo **variable** (optional) | course repo | `owner/name` of a **private** repo: the weekly similarity issue with names goes there. The mentor page and the course repo's issues are public, so without it they show only counts |
| `AUTHOR_MAX_PARALLEL`, `CALIBRATE_MAX_PARALLEL` | org or repo **variables** (optional) | course repo | the cap of each author matrix (`prove`, `variance`: default 6 / 8) and of `calibrate`/`fidelity` (default 4): lower `AUTHOR_MAX_PARALLEL` during class so students' grade jobs find free runners (MENTOR-SETUP "Author jobs and class hours") |
| `TEMPLATE_REPO` | repo **variable** (optional) | course repo | calibrate.yml: `owner/name` of the template repo (default `<owner>/robot-template`) |
| `PYTHONPATH` | | | `.course/automation` or `automation` |

## The CLIs

All CLIs print a clear one-line `error: ...` and exit 2 on a known problem (missing chapter,
bad roster, GitHub error).

### `grade` (grade.yml)
```
python -m courseauto.grade prepare --course-root .course --student-root . [--event FILE] [--chapter ID]
        [--handoff FILE] [--preview FILE]
python -m courseauto.grade public-green --course-root .course --chapter ID --public DIR [--public-log FILE]
python -m courseauto.grade preview --course-root .course --student-root . [--chapter ID] [--dir build/course]
python -m courseauto.grade report  --course-root .course --student-root . [--chapter ID]
        --public DIR [--public-log FILE] [--hidden DIR] [--hidden-log FILE] [--from-state]
```
- `public-green` sets output `green`: the public grade has no ✗ (build, blocking check, regression
  line). grade.yml runs the hidden set on a ready PR only then (without the regression line, which
  ran with the public set); the checklist then says the hidden scenarios wait (`hiddenWaits`).
- `prepare` works out the chapter (PR-body marker `<!-- courseauto:chapter=1.2 -->` > branch name
  like `ch1_2`/`m1`/`pro` > the lowest unlocked unmerged chapter in `.github/course-progress.yml`)
  and sets outputs `chapter`, `folder`, `exists`, `run_hidden` (see below), `event_failure`
  (5.3 event mode), `language`, `pr`, `pr_only` (the event is a description edit). `--preview`
  also saves what `preview` needs and can't read later (it gets no token): the PR's files and
  commits and the checklist state, read before the student's build runs.
- **When the hidden set runs** (`grade.runs_hidden` + `public-green`): every grade run (`opened`,
  `synchronize`, `reopened`, `ready_for_review`; never `edited`) runs the public set. The hidden
  set runs only when the PR is **ready for review**, i.e. not a draft *when the run starts*
  (`prepare` reads the PR from the API; the payload's flag only if it can't, so a re-run follows
  the PR's current state), **and** the public set has no ✗. A draft never runs it (the checklist
  says to mark the PR Ready for review: `readyWaits`); `ready_for_review` runs public then hidden
  on the same commit (nothing is reused); a push to a ready PR whose public set passes runs it
  again, because `course / grade` is per commit.
- **Only a result with the hidden set is green** (`ops.needs_hidden`): a result that ran the public
  set only, with no ✗, posts `course / grade` as `action_required` (not `neutral`: GitHub counts
  neutral and skipped as a passing required check), titled "Public checks pass: mark Ready for
  review to run the hidden checks" on a draft, or "…: the hidden checks are running" on a PR that
  is ready by now (EN/HE, `details_url` = the PR). A chapter with no `hidden: true` check is
  green on its public set. So clicking Ready for review never leaves a stale green check to merge
  on. The ready_for_review run grades public then hidden; a cancelled run (a newer one of the PR
  replaced it, e.g. Ready for review clicked mid-run) is ignored; if a public-only result arrives
  for a PR that is ready now and no newer grade run of that commit exists, course-ops re-runs the
  run (its `prepare` reads the PR now, so it includes the hidden set; at most 3 attempts), so the
  student never has to push again.
- `preview` (grade.yml's last step before the upload) writes the checklist exactly as the course
  will post it (`add_pr_checks` + `checklist.render`: same lines, push count, hint lines), minus
  graphs and logs, to the run's **Summary** page, and a `::notice` with the link to the log. The
  student reads it the moment grading ends; the course's comment and `course / grade` follow
  within a minute or so. A preview only: the student's build ran in that job, so nothing in it is
  trusted, and it writes nothing to GitHub. (A check run from the grade job would need
  `checks: write` there, which the student's code could then use too; it would only be the
  `github-actions` app's, never the required check, so it adds nothing the Summary doesn't.)
- `report` (in the course: `courseauto.ops` calls `report()` on the artifact) loads `results.json` (or synthesizes a build failure from the Gradle log when the
  grader never wrote one), merges public + hidden (a check shows its hidden run when that run is
  worse), adds the PR checks, updates the state, commits graphs (every check) and logs (failing,
  unsure, error checks) to the orphan `grader-assets` branch at `<pr>/<run_id>/<set>/<path>`,
  links them by raw URL, upserts the checklist comment, opens/updates a `grader-unsure` issue on
  the course repo mentioning the mentor, writes the job summary. **Exit 1 on any blocking ✗**
  (`fail`/`error`); `unsure` never fails the job; the commit-message line never blocks.
- `--from-state`: description edits re-run only the PR checks and reuse the last grader results
  from the state (no Gradle). If the full run for a newer commit hasn't finished, it exits 0 and
  leaves the result to that run.

### `ops` (`courseauto.webhook` on Cloud Run, and manual fallback `course-ops.yml`)
```
python -P -m courseauto.ops poll --course-root .course --roster roster.yml [--repo ORG/x-robot]
        [--minutes M] [--interval auto]
python -m courseauto.webhook --course-root . [--host 0.0.0.0] [--port 8080]
```
In production, `courseauto.webhook` runs on Cloud Run (see `automation/server/README.md`, deployed
automatically by `deploy-webhook.yml` whenever `v1` moves) and handles `workflow_run.completed`
and `push` events in real time with bounded backoff retries and zero cron polling. `course-ops.yml`
has no `schedule:` trigger; it stays as a manual `workflow_dispatch` fallback (`--minutes 0` for
one pass, or a positive number of minutes for temporary polling if the webhook server is ever
unavailable).

For every roster repo: lists the Actions artifacts `course-grade`, `course-robot-run`,
`course-event`, handles each one whose run has finished, then deletes it (consumed). Runner
artifacts must come from the course's runner: event `pull_request`/`issues`, path
`.github/workflows/grade.yml`/`robot-run.yml`, same repo (no fork), `referenced_workflows` = the
course's workflow at the commit of `roster.yml` `courseRef` (default `v1`), and the caller file
(at the run's commit and on `main`) one job calling exactly that, no secrets. Content is
validated (`safe_extract`, `validate_results_dir`, `neutralize_all`); `course-event` payloads are
pointers only (comment id, PR number, review id), re-read from the API. Grade results become the
checklist comment and the check run `course / grade` (the last graded view rides in the check
run's `output.text`, so a description edit re-checks from there, never from the student-editable
comment); a refused grade artifact becomes a failing "Not graded" check. AI proof reviews: once per
proof text (hash in the comment's hidden tag), re-reviews only with a `revise`/`revise-suggested`
label, at most `MAX_AI_REVIEWS` (5) per PR; peer advice once per review id; each `/hint` comment
answered once (`<!-- courseauto:reply-to=ID -->`). `--minutes 0`: one pass. Exit 2 only on setup
errors (no token, unknown `--repo`); a bad artifact is logged in the job summary, never a failed job.

### `hints` (hint.yml → notify.yml → ops)
```
python -m courseauto.hints comment --course-root .course --student-root . [--event FILE]
```
`/hint <task>` or `/hint <checkId>`: level 1 any time on a ✗ check (the recognized mistake
`pattern` text instead of the generic question when there is one), level 2 after the check
failed on ≥ 2 pushes, level 3 after ≥ 3 (with the docs link), then the `need help` label. Each
hint is recorded in the state; the checklist re-renders with the new hint status line.
`/event-start` (chapter 5.3) starts event mode and re-runs the latest grade run.

### `materials` (next-chapter.yml → notify.yml → ops; `deliver` by the mentor)
```
python -m courseauto.materials unlock  --course-root .course --student-root . [--event FILE] [--dry-run]
python -m courseauto.materials deliver --course-root . --repo ORG/student-robot --chapter 1.3 [--chapter ...]
        [--language en|he] [--pro] [--dry-run]
```
On merge: next chapter(s) from `order.yml` + `course.yml` `pro`; copies
`chapters/<folder>/materials/**`; replaces `.github/pull_request_template.md` (materials' own copy,
else generated from chapter.yml in the student's language); optional chapters get
`.github/PULL_REQUEST_TEMPLATE/<folder>.md`; updates `.github/course-progress.yml`; one bot commit
to `main` via the Git Data API; idempotent. A chapter that isn't written yet unlocks in the
progress file and the student gets a note; `deliver` is the mentor's catch-up command.

Every unlock also records `delivered:` in the progress file (path -> git blob sha of each course
file it put on `main`), which `updates` compares against.

### `updates` (course-ops *task: update* → the worker; `--workflows` by the mentor)
```
python -m courseauto.updates plan  --course-root . [--roster roster.yml] [--repo ORG/student-robot]
python -m courseauto.updates push  --course-root . [--repo ...] [--workflows]
python -m courseauto.updates adopt --course-root . --repo ORG/student-robot [--dry-run]
```
Brings changed course files to students who already have them. The course's version of a path is
the template's (`templateRepo@main`, caller workflows with the course's coordinates filled in),
replaced by the materials of the latest unlocked chapter that ships it. Per path: unchanged since
delivery → nothing; the student already has the new version → record it; the student's `main`
still has the delivered version and no open PR touches it → commit it to `main` (one bot commit,
with the record), then "update branch" on each open PR, a "Course update" issue for the student
(notes from `chapters/updates.yml`) and a comment on each updated PR; anything else (changed or
deleted by the student, touched by an open PR, a workflow file without `--workflows`, a file the
course never delivered there) → a `course-update` issue for the mentor on the course repo (one
per student repo, a new comment only when its list changes). Idempotent. `setup_student` records
the template's files at setup; `adopt` does it for older repos (only while the student hasn't
changed course files).

### `summary` (ops, on a merge)
```
python -m courseauto.summary post --course-root .course --student-root . [--event FILE]
```
The closing comment on a merged PR: what they proved (`summary` in chapter.yml), the graphs, hints
used, pushes, and the on-robot status for milestones.

### `reviewers` (ops, on a merge)
```
python -m courseauto.reviewers assign --course-root .course --student-root . [--event FILE]
```
A teammate who has merged the chapter, in rotation (fewest reviews, then longest since the last,
then roster order), never the author, never the author's previous reviewer again; else a note
"AI review plus the mentor's weekly sample". History: `reviews:` in each student's progress file.

### `review` (ops: on a merge, a proof edit, a submitted review)
```
python -m courseauto.review proof --course-root .course --student-root . [--event FILE]
python -m courseauto.review peer  --course-root .course --student-root . [--event FILE]
```
Claude Messages API over `urllib`: `POST https://api.anthropic.com/v1/messages`, model
`claude-opus-5-5`, `anthropic-version: 2023-06-01`, effort `medium`, JSON-schema output. The system
prompt is the fixed instructions plus the chapter rubric with `cache_control: ephemeral` (the
rubric prefix is shared by every student; short rubrics may be under the minimum cacheable size,
which is harmless). Sent: the proof text (comments, links, @mentions, roster names/logins and
repo names scrubbed) and up to 4 proof images as base64. Never sent: names, logins, repo names.
Output: advice comment (`<!-- courseauto:ai-review -->`) and the `revise-suggested` label when
any rubric answer is "no" (proof images are fetched only from GitHub attachment hosts; an API
failure, `max_tokens` or refusal is a note in the job summary, never a failed job). Peer: counts line-tied review comments (< 2 is flagged in a comment
carrying `<!-- courseauto:peer-review reviewer=... lineComments=N ok=... -->`).

### `robot_run` (robot-run.yml runs `check` + the grader; ops repeats `check_issue` and posts)
```
python -m courseauto.robot_run check  --course-root .course --student-root . --out DIR [--event FILE]
python -m courseauto.robot_run report --course-root .course --student-root . --out DIR --results DIR
```
`check` parses the issue form, downloads the zip, extracts the largest `.wpilog`, reads
AdvantageKit metadata with the pure-Python WPILOG reader (`courseauto.wpilog`, WPILib datalog spec
1.0) and checks `RealMetadata/RuntimeType` ∈ {`kRoboRIO`, `kRoboRIO2`, `kSystemCore`},
`RealMetadata/GitSHA` is on `main` (compare API: `ahead`/`identical`), `RealMetadata/GitDirty` ∈
{`0`, `false`, `All changes committed`, `clean`}. Outputs `ok`, `milestone`, `sha`, `log`. The
workflow then runs the grader's robot mode on that commit; `report` comments and adds
`on-robot:<M>` when the log checks and every behavior check pass (at least one: a milestone with no
robot-log checks earns nothing). Only `https://github.com/.../files/...` attachment links are
fetched; a `GitSHA` that isn't a hex commit id fails the check and never reaches the outputs.

### `mentor_page` (mentor-page.yml)
```
python -m courseauto.mentor_page --course-root . --out site/mentor/index.html [--weekly] [--page-url URL]
```
Reads `roster.yml` and each student repo through one `RepoReader` class; writes the static page
(table, ⚠ rules, queue, check-ins due, how far ahead the build is); runs `similarity` on merged
diffs per chapter (similarity flags never name students on the public page or weekly issue, only
counts per chapter; with `--private-repo` / `MENTOR_PRIVATE_REPO` a weekly issue with the pairs
goes to that private repo). `--weekly` also opens the summary issue on the course repo. ⚠ rules:
days on chapter > 2 × (hours × 7 / 4 h-per-week); no push in 7 days; hint 3 reached;
4+ ✗ pushes in a row (`STREAK_WARN`).

### `mentor_setup`
```
cd automation && python -m courseauto.mentor_setup --course-root .. [--org ORG] [--repo NAME] [--code CODE]
        [--private-key FILE --app-id N --app-slug SLUG] [--anthropic-key-file FILE] [--state-dir DIR] [--dry-run]
```
The one-time setup of MENTOR-SETUP.md §3 (§3a). Creates the course App from `app-manifest.json`
(GitHub's manifest flow: the course site's *Create the course App* page, or a form it serves on
`localhost` when there's no `--code`), exchanges the code, keeps the App id/slug and, until it's
stored, the private key under `--state-dir` (default `~/.pulse-course`, refused inside the repo).
Then, with the mentor's token: refuses while org secrets `COURSE_BOT_TOKEN`/`ANTHROPIC_API_KEY`
exist; the `course-ops` environment (branch policy `main` only), its two secrets (`gh secret set
--env`; the Claude key from `COURSE_ANTHROPIC_API_KEY`, `--anthropic-key-file` or a hidden
prompt), the variable `COURSE_APP_ID`, the `courseRef` tag on `main` if missing, the rulesets
`course-repo-main` and `course-repo-tags`, fork-PR approval for all outside contributors,
`roster.yml` `appSlug`/`appId` as a local commit, and a wait for the App's installation.
Idempotent (a second run makes no write); `--dry-run` prints every call, reads included, and
writes nothing (not even the single-use code exchange).

### `setup_student`
```
COURSE_ADMIN_TOKEN=$(gh auth token) python -m courseauto.setup_student --course-root . --github LOGIN --name "Name" [--language en|he] [--pro]
        [--started YYYY-MM-DD] [--dry-run]
```
Appends to `roster.yml` (text append; comments survive), generates `<org>/<login>-robot` from the
template, sets merge-commits-only, gives the student write and the student team read, adds the
ruleset (PR required, required status check `course / grade` from the course App only
(`integration_id` = `appId`), merge method `merge` only, no force-push or deletion; the App and org
owners may bypass), commits `course.yml`, the first chapter's PR template
in the student's language and the four caller workflows with `COURSE_ORG/COURSE_REPO` replaced,
creates the labels. `--dry-run` prints every API call and changes nothing.

### `assemble`
```
python -m courseauto.assemble --upto 1.2 --stage start|reference [--wrong NAME] --out DIR
        [--course-root .] [--template ../template] [--pro] [--force]
```
DESIGN §3 states. A missing chapter is a clear error naming the missing file.

### `calibrate` (calibrate.yml runs the same analysis sharded: `courseauto.ciprove plan --mode calibrate`, `decide`, `aggregate`)
```
python -m courseauto.calibrate --chapter 1.2 [--runs 100] [--wrong-runs 50] [--stop-after 10]
        [--course-root .] [--template ../template] [--work build/calibrate] [--out FILE]
```
Assembles the reference and every `wrong/<name>`, runs `gradlew -I gradle/course-init.gradle
courseGrade -Pchapter=<id> -Pset=hidden -Pseed=<seed> -Pout=<dir>` across the hidden seeds
(`calibration.seeds` in chapter.yml, default 1001–1005), then: reference all-pass; each wrong
fails every check its `WRONG.yml` names on every run; stepped checks identical per seed; a
proposed limit = reference extreme + max(½ spread, 10 %), squeezed to the midpoint if it would
cross a wrong run; **overlap between reference and wrong runs is a calibration failure** (for
real-time checks the report points at the stepped-model fallback). Writes
`chapters/<folder>/calibration.json`; exit 1 on failure.

Cheaper without measuring less: a wrong solution grades only the checks its `WRONG.yml` names
(`-Pchecks`, so only their scenarios run; `prove_chapter.py` is what checks it fails exactly
those), and **sequential stopping** (`early_stop`): the reference runs its full count first; a
wrong solution runs `--stop-after` runs (at least one per seed), then stops only if every check it
targets is clear on every attempt so far (each run a clean `fail`, no attempt inside the limit, gap
to the reference's extreme ≥ 5× the reference's spread, and past the limit by ≥ 3× the wrong's own
median-to-nearest spread; or a ✗ with no value on every attempt, which fails whatever the
limit). Otherwise it runs the rest of `--wrong-runs`, grading only the checks
that weren't clear. Nothing is reused from earlier runs. `report.wrong.<name>.earlyStop` records
each decision and its numbers.

### Libraries (no CLI)
`chapters` (order.yml/chapter.yml, tolerates unwritten chapters), `results` (results.json),
`state` (markers), `checklist` (rendering), `prchecks` (PR checks + the PR template), `event`
(5.3), `similarity`, `wpilog`, `gh` (REST client + Git Data commits), `common`.

## Interfaces other parts rely on

### What the grader must produce
`results.json` exactly as DESIGN §4. Also relied on here:
- `graph` and `log` are paths **relative to the `-Pout` dir**;
- `contract.proFeatures` is a list of strings (shown verbatim in backticks);
- `variation` is a short English phrase (shown in backticks, also in Hebrew comments);
- if the build fails before `courseGrade` can write `results.json`, courseauto synthesizes a
  build-failure result from the Gradle output (compiler `error:` lines + "What went wrong");
- robot mode (`-Pset=robot -Plog=<file>`) writes the same schema; `-Pevent=<failureId>` is passed
  on 5.3 runs while event mode is on.

### chapter.yml keys read beyond DESIGN §3 (all optional)
| key | used by | meaning |
|---|---|---|
| `ownFiles` | prchecks | extra globs always allowed in this chapter's diff |
| `proof.task` | prchecks | the task number the "Proof" line belongs to |
| `event: {task, minutes, failures: [{id, en, he}]}` | event (5.3 only) | the hidden failure list |
| `calibration: {seeds: [...]}` | calibrate | hidden seeds to spread runs over |

Files any chapter may change (`prchecks.ALWAYS_ALLOWED`): `proof/**`, `notes/**`.

### The PR template format (generated by `prchecks.render_pr_template`)
```
<!-- courseauto:chapter=1.2 -->
<!-- courseauto:pain task=1 -->      then  - [ ] label <!-- pain:<id> required -->
<!-- courseauto:proof -->            the proof section, up to the next courseauto marker
<!-- courseauto:ai -->               then  - [ ] ... <!-- ai:nothing|explanations|code -->
<!-- courseauto:end -->
```
Checkboxes are matched by the hidden ids, never by their words, so Hebrew works the same.
`required` comes from chapter.yml (deleting a line counts as unticked). A materials folder may ship
its own `.github/pull_request_template.md`; it must keep these markers.

### Commit-message guide (`prchecks.COMMIT_GUIDE`, shown, never blocking)
1. The subject says what the commit does, as a command: "Add arm gear ratio", not "Added …"/"Adds …".
2. The subject is at most 72 characters, with no period at the end.
3. More words: one blank line after the subject, then the body.
Merge commits and the bot's commits are skipped; Hebrew subjects get rules 2–3 only.

### State marker
`<!-- courseauto:checklist -->` identifies the comment; `<!-- courseauto:state:v1 <base64(zlib(JSON))> -->`
holds `pushLog` ([sha7, bad] per graded commit), `failed` (check → commits it failed on),
`hints`, `hintLog`, `runs` (sha, set, seeds, graderVersion, run id, fails, unsure), `view` (last
merged results, for re-rendering), `event`, `unsureNotified`. Survives re-rendering; the mentor
page decodes it.

### Files and branches in a student repo
- `.github/course-progress.yml` (bot-written): `unlocked`, `merged`, `reviews`;
- `grader-assets` (orphan branch): `<pr>/<run_id>/<public|hidden>/graphs/...` and `.../logs/...`;
- labels: `need help`, `revise`, `revise-suggested`, `robot-run`, `on-robot:M1..M4`;
  course repo: `grader-unsure`, `weekly-summary`.

### Publishing (Pages from the `gh-pages` branch)
`docs.yml` builds MkDocs into `site/`, runs `./gradlew :world:publish -PmavenRepoDir=$PWD/site/maven`,
and force-publishes `site/` to `gh-pages` **except `/mentor/`**. `mentor-page.yml` writes
`site/mentor/index.html` and publishes only `/mentor/`. Both share the `gh-pages` concurrency
group, so they never race. Nothing in `docs/` may use the `mentor/` path.

## Feedback voice and Hebrew
Every student-facing string lives in a module-level `S = {"en": ..., "he": ...}` table. Short,
plain, specific, never blaming, points at evidence, never gives code (plan 09). **Every Hebrew
string is a machine draft marked "NEEDS A HUMAN CHECK"** in its module. Hebrew comments are
wrapped in `<div dir="rtl">` and keep code, log keys and numbers in backticks.
