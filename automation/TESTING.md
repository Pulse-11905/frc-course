# Testing the GitHub automation

Everything here runs locally with no network: no GitHub, no Claude API, no Docker. Run from
`course/automation`:

```bash
python -m unittest discover -s tests                         # everything fast (~2 min)
ACTIONLINT=/path/to/actionlint python -m unittest discover -s tests -p test_security.py
cd tests && COURSEAUTO_GRADLE_E2E=1 python -m unittest test_e2e_gradle   # slow: the real grader
```

Needs Python 3.11+, PyYAML, `git`, and `bash` (Git Bash on Windows) for the workflow tests; the
tests that need recorded grader output skip with a note until `tests/record_graded.py` has run.

## The three layers

| Layer | Files | What it proves |
|---|---|---|
| Unit | `test_core.py`, `test_feedback.py`, `test_flows.py`, `test_tools.py` | the pure functions: rendering, state, rules, rotation, WPILOG, similarity, calibration maths |
| Static | `test_workflows.py`, `test_security.py` | the YAML: callers match the reusable workflows, every CLI line parses, step outputs exist, toolchain versions come from one file, security rules (below), actionlint |
| End to end | `test_e2e_grade.py`, `test_e2e_flows.py`, `test_e2e_calibrate.py`, `test_e2e_gradle.py` | each path run the way GitHub runs it: the real workflow YAML, the real CLIs in subprocesses, GitHub-shaped event payloads, a fake GitHub, real grader output |

### The end-to-end harness

- **`tests/wfrun.py`, a small local Actions runner.** It reads the real workflow files, evaluates
  `if:` and `${{ }}` with GitHub's expression rules (loose `==`, `&&`/`||` returning operands,
  object filters like `labels.*.name`, `contains`, `format`, `fromJSON`, `hashFiles`, `success()`
  / `always()`), runs each `run:` in bash with the env GitHub gives a step (`GITHUB_OUTPUT`,
  `GITHUB_EVENT_PATH`, `GITHUB_STEP_SUMMARY`, `RUNNER_TEMP`, job and step `env:`), passes step
  outputs on, evaluates `continue-on-error`, matrices, `needs`, job `outputs`, and follows a
  template caller into the course's reusable workflow with its `with:` inputs, `secrets: inherit`
  and the effective permissions (caller ceiling ∩ job request). `actions/checkout` copies a
  directory the test prepares; setup-* are no-ops; upload-artifact records what it would upload.
  The template callers run with their placeholders filled exactly as `setup_student` fills them.
- **`tests/localgh.py`, the fake network.** `FakeNetwork` routes by host: `api.github.com` →
  `fakes.FakeGitHub` (comments, labels, issues, PRs, Git Data commits and refs, contents, compare,
  actions re-runs, repo generation, collaborators, teams, rulesets with bypass enforcement),
  `api.anthropic.com` → a fake Claude, attachment URLs → bytes the test registers. **Any other URL
  fails the test.** In-process CLI calls use `offline()`; the workflow's subprocesses reach the same
  fake through `NetServer` (127.0.0.1) and a `sitecustomize.py` shim that also blocks every other
  `urlopen`. The fake records which token made each call, so tests assert e.g. "main was updated
  with the bot token" or "the bot token was never used".
- **`tests/stub_gradle.py`** stands in for `./gradlew courseGrade` in the fast tests: it records
  the arguments (so tests see `-Pbaseline`, `-Pevent`, `-Pset`, `-Pseed`) and copies a recorded
  real `-Pout` directory. With nothing recorded it prints a compiler error and exits 1 (the build
  failure path). `test_e2e_gradle.py` runs the real `gradlew` instead.
- **`tests/record_graded.py`** grades real assembled states with the course's init script and
  copies `results.json`, graphs and small logs into `tests/fixtures/graded/<case>/<set>/`. Every
  Gradle/JVM command goes through `pulse-course/gradelock.py` with `--lock`, and waits for free
  memory inside the lock. Re-run it after a grader or chapter change:
  `python automation/tests/record_graded.py --work <scratch> --lock`.
- **`tests/e2e_support.py`**: GitHub-shaped event payloads (`pull_request`, `issue_comment`,
  `issues`, `pull_request_review`, `schedule`, `workflow_dispatch`, trimmed to the fields that
  matter), a `Student` (a real git repo built from `assemble` states + its mirror in the fake
  GitHub), and `Actions` (wfrun + fake network + stub grader for one workspace).

## Each path, and how it is tested

| Path | Test | How |
|---|---|---|
| Grade, before/after graphs | `GradeWorkflowTest.test_baseline_graphs_through_the_workflow`; slow: `RealGraderWorkflowTest.test_grade_with_baseline` | A student repo with the bot's "Unlock chapter 1.2" commit and a student branch on top. The template `grade` caller runs on a `synchronize` payload: `prepare` must output the materials commit (not the student's), the baseline step must make a worktree whose files equal `chapters/ch1_2/materials`, the grader must get `-Pbaseline=<that dir>`. Recorded output: 1.2's reference graded with `-Pbaseline` (`baseline-runs.json` lists the grader's "before" runs). Slow: the same with the real grader and init script. |
| Grade, no baseline / build failure | `test_no_baseline_for_chapters_without_baseline_graphs` | 0.1 has no `baselineGraphs`: empty output, step skipped, no flag. The stub's compiler error becomes the "build failed" checklist and a failed job. |
| Grade, description edit | `test_description_edit_rechecks_only_the_pr` | `opened` (public + hidden on real 0.1 output) then `edited` with `changes.body`: `pr_only`, no Gradle, the separate concurrency group, same push count, the checklist goes green. |
| Regression | `RegressionTest` | Real output: 1.1's reference with 0.1's indexer broken again, graded with a course copy whose `order.yml` marks 0.1 a milestone (no milestone is written yet), so the grader's own regression run fails `0.1.2-stops`. The report must fail the job and say so. |
| Grader unsure | `UnsureAlertTest` (+ unit tests) | The alert issue goes to the course repo with the bot token; the checklist with the workflow token. |
| Event mode (5.3) | `EventModeTest` | Full round through the `grade` and `hint` callers: push 1, `/event-start` (state + re-run via the actions API), the re-run with the original payload gets `-Pevent=<id>` and stays "running", a fix pushed at +4 min whose grading ends at +11 min must pass in `4m 00s`. 5.3 isn't written, so the course checkout uses the fixture course's 5.3. |
| Hints ladder | `HintLadderTest` | Real 0.1 wrong/no-stop output (the grader recognizes `never-stops`) over three real pushes through the `grade` caller, `/hint` comments through the `hint` caller: level 1 is the pattern text, level 2 opens after 2 failed pushes, level 3 after 3 with the docs link, then "all used"; bot comments, strangers' comments (the repo is public) and plain issues get nothing. |
| Materials delivery, summary, reviewer | `MaterialsDeliveryTest` | A merged 0.1 PR through the `next-chapter` caller: one bot commit to `main` (past a ruleset, bypass token) after which `main` equals `assemble 1.1 start` file for file; the progress file; the summary from the PR's state; the reviewer note; a re-run changes nothing. Also: Pro after 1.4 (its own template under `PULL_REQUEST_TEMPLATE/`), an unwritten chapter (Hebrew note), `materials deliver`, an unmerged close. |
| Reviewers | `ReviewersTest` (+ unit tests) | Seven merges across four students against the fake org: never self, never the same pair twice in a row, balanced. |
| AI review | `AiReviewTest` (+ unit tests) | `review proof/peer` on `closed`/`edited`/`submitted` payloads, Claude faked: request shape (`claude-opus-5-5`, `output_config.format` JSON schema, effort), nothing identifying sent (names, logins, repo, @mentions, URLs), images fetched only from GitHub attachment hosts, the label; 5xx / `max_tokens` / `refusal` never fail the job; no key = a note; a stranger's review gets no AI call and no comment. The real API is never called. |
| Robot run | `RobotRunTest` | The `robot-run` caller on an `issues` payload whose body is rendered from the real issue form: download (fake attachment), metadata, `git checkout` of that SHA in a real repo, the grader's robot mode (stub), the label. Rejected: a real simulator log (recorded from the grader), zero behavior checks (real robot-mode output), corrupt zips/logs, a GitSHA that isn't a commit id or carries a newline, non-GitHub links, unlabeled issues, an issue opened by someone other than the student or mentor. |
| Nightly calibration | `CalibrateWorkflowTest`; slow: `test_calibrate_small` | `calibrate.yml` on `schedule` (no inputs → 100 reference runs, 50 per wrong solution) and on `workflow_dispatch` for one chapter, with the stub grader choosing recorded output by the assembled source; the matrix, seeds, `calibration.json`, the artifact, a failing calibration failing the job. Slow: real grader, 3 runs, prints the time per run to size the nightly job. |
| Similarity, mentor page | `MentorPageTest`, `MentorPageWorkflowTest` | Real diffs (assembled chapter states): a renamed copy is flagged, a different solution isn't; public outputs show only counts, names go to the private repo's issue; the weekly issue only on the Monday cron or `weekly: true`. The gh-pages publish step needs the network and is skipped. |
| setup_student | `SetupStudentTest` | Against the fake org with the real template: generated repo, settings, access, labels, `course.yml`, placeholders, Hebrew first PR template; the setup commit happens before the ruleset (a non-bypass token can run it); `--dry-run` touches nothing. |
| assemble | `AssembleCliTest` (+ unit tests) | The CLI on the real course: start/reference/wrong states, the materials files, the missing-chapter error. |

## Security checks (`test_security.py`)

- No `${{ }}` inside any `run:` script (course workflows and template callers); values reach the
  shell through `env:`.
- No `pull_request_target` or `workflow_run` triggers.
- Every job has an explicit `permissions:`; jobs that run the student's Gradle build have no
  token in their job env and check the code out with `persist-credentials: false`.
- `actionlint` (if `ACTIONLINT` or `actionlint` on PATH) passes on the course workflows, and on the
  template callers filled in and pointed at the reusable workflows locally, so inputs and secrets
  are cross-checked. Note: actionlint's shellcheck integration only runs if `shellcheck` is on
  PATH.
- Downloads send the token only to `github.com`, anonymously first; redirects to another host
  drop it; proof images and robot logs come only from GitHub attachment hosts.
- Course commands come only from the people they belong to (the repos are public): `/hint` and
  `/event-start` from the repo's student, the PR's author or the mentor; robot runs from the
  student or the mentor; AI advice only on reviews by roster students (tested end to end above).
- Step outputs use a random heredoc delimiter, so a value can't inject other outputs; a robot
  log's GitSHA must be a hex commit id before it is used anywhere.

## Why not `act`

`act` needs a running Docker daemon. Docker Desktop is installed on the build machine but its
engine isn't running, and starting its VM would take several GB on a 16 GB machine shared by
several agents. `wfrun` covers what `act` would check here (expressions, conditions, outputs,
env, the caller → reusable hop) without containers. What neither checks: GitHub's real
permission enforcement, concurrency cancellation, rulesets, Pages, the hosted runner image. Those
are listed for the first live run in MENTOR-SETUP.md.

## Measured on the build machine (2026-12-10)

`test_e2e_gradle` with the real grader, one scenario JVM at a time: grade.yml on a 1.2 PR with
the baseline took 146 s; a 0.1 calibration took 34 s per grader run (9 runs). The nightly
default (100 reference runs + 50 per wrong solution) is about 200 runs for 0.1 (~2 h here), but
300 for 1.1 (4 wrong solutions) and 350 for 1.4 (5), at roughly a minute per run for those
chapters' scenarios: that is at or over `calibrate.yml`'s 360-minute timeout (GitHub's job limit is
also 6 h). Before relying on the nightly job, split each chapter's matrix entry per state
(reference / each wrong solution) or lower `wrong-runs` for chapters with many wrong solutions.

## What still needs a live GitHub

- That `pull-requests: write` (without `issues: write`) is enough for PR comments and labels
  from `GITHUB_TOKEN` (GitHub's docs say either permission works for PR comments).
- That a `GITHUB_TOKEN` with `actions: write` may re-run the grade run (`/event-start`).
- Attachment downloads from issue forms and PR bodies (private-repo attachments may need a
  browser session rather than a token).
- The required status check name `grade / grade` in the ruleset.
