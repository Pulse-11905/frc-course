"""Grade-job orchestration, used by ``.github/workflows/grade.yml``.

    python -m courseauto.grade prepare --course-root .course --student-root . [--handoff FILE]
        -> step outputs: chapter, folder, run_hidden, event_failure, language, pr, baseline
           (baseline: for a ``baselineGraphs`` chapter, the commit that delivered its materials,
           which the workflow checks out and passes as ``-Pbaseline``; empty otherwise);
           ``--handoff`` also writes them as JSON for the course side (``courseauto.ops``)
    python -m courseauto.grade public-green --course-root .course --chapter 1.2 --public build/course/public \
        [--public-log gradle-public.log]
        -> step output green: the public grade has no ✗ (grade.yml runs the hidden set only then)
    python -m courseauto.grade preview --course-root .course --student-root . --dir build/course
        -> the checklist as this run sees it, on the run's Summary page (no token, writes
           nothing to GitHub; ``prepare --preview`` saved the PR data it needs)
    python -m courseauto.grade report --course-root .course --student-root . \
        --public build/course/public [--hidden build/course/hidden] \
        [--public-log gradle-public.log] [--hidden-log gradle-hidden.log]
        -> merges results + PR checks, updates state, commits graphs/logs to the orphan
           ``grader-assets`` branch, upserts the checklist comment, pings the mentor on
           ``unsure``; exit 1 on any blocking ✗ (never on ``unsure``).

In the course, ``prepare`` and ``preview`` run in the student repo (read-only token, no secrets)
and the work of ``report`` is done on the course side by ``courseauto.ops`` (``report()`` below)
from the run's artifact. The ``report`` CLI stays for local runs. ``preview`` renders the same
checklist ``report`` posts (``add_pr_checks``), minus graphs and logs, so the student reads it the
moment grading ends; it is a preview only (the student's build ran in that job), the verdict is
the course App's check ``course / grade``.

Env: GITHUB_TOKEN, COURSE_APP_TOKEN (optional: unsure alerts on the course repo),
GITHUB_REPOSITORY, GITHUB_EVENT_PATH, GITHUB_RUN_ID, COURSE_REPO (owner/name of the course
repo), COURSE_DOCS_URL (docs site base).
"""

from __future__ import annotations

import argparse
import copy
import os
import re
import subprocess
from pathlib import Path
from typing import Any

from . import checklist, prchecks, results, state as st
from .chapters import Course, normalize_id
from .common import (docs_base_from_env, CourseError, app_login, append_step_summary, code, iso, load_course_yml,
                     load_event, load_json, load_yaml, norm_lang, parse_time, run_cli, set_output, utcnow,
                     write_json)
from .gh import GitHub

ASSETS_BRANCH = "grader-assets"
PROGRESS_FILE = ".github/course-progress.yml"
UNSURE_LABEL = "grader-unsure"
MAX_ASSET_BYTES = 20_000_000

_BRANCH_PATTERNS = [
    (re.compile(r"(?:^|[/_\-])ch(\d)_(\d)(?:$|[/_\-])", re.I), lambda m: f"{m.group(1)}.{m.group(2)}"),
    (re.compile(r"(?:^|[/_\-])(\d)\.(\d)(?:$|[/_\-])"), lambda m: f"{m.group(1)}.{m.group(2)}"),
    (re.compile(r"(?:^|[/_\-])m([1-4])(?:$|[/_\-])", re.I), lambda m: f"M{m.group(1)}"),
    (re.compile(r"(?:^|[/_\-])robot[-_]prep(?:$|[/_\-])", re.I), lambda m: "robot-prep"),
    (re.compile(r"(?:^|[/_\-])pro(?:$|[/_\-])", re.I), lambda m: "pro"),
]


# ------------------------------------------------------------------ chapter detection

def detect_chapter(course: Course, body: str | None, branch: str | None,
                   progress: dict | None) -> str:
    """PR body marker > branch name > the lowest unlocked, unmerged core chapter."""
    cid = prchecks.chapter_from_body(body)
    if cid and course.has(cid):
        return normalize_id(cid)
    for pat, fn in _BRANCH_PATTERNS:
        m = pat.search(branch or "")
        if m and course.has(fn(m)):
            return normalize_id(fn(m))
    progress = progress or {}
    merged = {str(x) for x in progress.get("merged") or []}
    unlocked = [str(x) for x in progress.get("unlocked") or [course.first()]]
    for cid in course.core_ids():
        if cid in unlocked and cid not in merged:
            return cid
    return course.first()


def read_progress(student_root: str | os.PathLike) -> dict:
    p = Path(student_root) / PROGRESS_FILE
    return (load_yaml(p) or {}) if p.exists() else {}


# ------------------------------------------------------------------ assets (graphs + logs)

def asset_prefix(pr: int, run: Any) -> str:
    return f"{pr}/{run}"


def raw_url(repo: str, path: str) -> str:
    return f"https://raw.githubusercontent.com/{repo}/{ASSETS_BRANCH}/{path}"


def download_url(repo: str, path: str) -> str:
    return f"https://github.com/{repo}/raw/{ASSETS_BRANCH}/{path}"


def collect_assets(view: dict, dirs: dict[str, str | None], repo: str, prefix: str) -> dict[str, bytes]:
    """Read graph PNGs (every check) and logs (failing/unsure/error checks only) from the result
    dirs, set ``graphUrl``/``logUrl`` on each check, and return the files to commit."""
    files: dict[str, bytes] = {}
    for c in view.get("checks", []):
        base = dirs.get(c.get("set") or "public") or dirs.get("public")
        if not base:
            continue
        for key, url_key, want in (("graph", "graphUrl", True),
                                   ("log", "logUrl", c.get("status") in ("fail", "error", "unsure"))):
            rel = c.get(key)
            if not rel or not want:
                continue
            src = Path(base) / rel
            if not src.is_file() or src.stat().st_size > MAX_ASSET_BYTES:
                continue
            dest = f"{prefix}/{c.get('set') or 'public'}/{rel}".replace("\\", "/")
            files[dest] = src.read_bytes()
            c[url_key] = raw_url(repo, dest) if key == "graph" else download_url(repo, dest)
    return files


# ------------------------------------------------------------------ mentor alert on "unsure"

def notify_unsure(bot: GitHub, course_repo: str, mentor: str | None, repo: str, pr: int,
                  check_ids: list[str], view: dict) -> None:
    """One issue per (repo, PR) on the course repo, labelled grader-unsure, mentioning the mentor.
    Later unsure checks on the same PR become comments on that issue."""
    title = f"Grader unsure: {repo}#{pr}"
    bot.ensure_label(course_repo, UNSURE_LABEL, "fbca04", "the grader couldn't tell (flaky real-time check)")
    lines = []
    for c in view.get("checks", []):
        if c["id"] in check_ids:
            runs = ", ".join(str(r) for r in c.get("runs") or [c.get("value")])
            why = ""
            if c.get("reason") == results.REASON_HOST_STALLED:
                st = c.get("stall") or {}
                why = (f" — host stalled: the runner paused in every run ({st.get('discardedRuns')} discarded, "
                       f"longest {results.stall_pause_ms(st)} ms); re-run the grade, nothing to recalibrate")
            lines.append(f"- `{c['id']}` runs {runs} (limit {c.get('comparator')} {c.get('limit')}), "
                         f"seed {c.get('seed')}, commit `{(view.get('commit') or '')[:7]}`{why}")
    body = (f"{'@' + mentor + ' ' if mentor else ''}The grader was unsure on "
            f"https://github.com/{repo}/pull/{pr}:\n\n" + "\n".join(lines) +
            "\n\nThe student isn't blocked by these. If one keeps flaking, recalibrate its limit.")
    existing = None
    for issue in bot.paginate(f"/repos/{course_repo}/issues", {"state": "open", "labels": UNSURE_LABEL}):
        if issue.get("title") == title:
            existing = issue
            break
    if existing:
        bot.comment(course_repo, existing["number"], body)
    else:
        bot.post(f"/repos/{course_repo}/issues", {"title": title, "body": body, "labels": [UNSURE_LABEL]})


# ------------------------------------------------------------------ baseline ("before" graphs)

def materials_paths(course: Course, chapter_id: str) -> list[str]:
    """Repo paths the chapter's materials deliver, without the PR templates (every unlock rewrites
    those)."""
    ch = course.chapter(chapter_id)
    mats = ch.path / "materials" if ch.exists else None
    if not mats or not mats.is_dir():
        return []
    return sorted(p.relative_to(mats).as_posix() for p in mats.rglob("*")
                  if p.is_file() and not p.relative_to(mats).as_posix().startswith(".github/"))


def find_baseline(course: Course, chapter_id: str, student_root: str | os.PathLike,
                  base: str | None, git=None) -> str | None:
    """The materials commit of a ``baselineGraphs`` chapter: the newest commit on the PR's base
    (at its merge-base with the PR head) that touched the chapter's materials. That's the commit
    the course bot made on unlock (prove_chapter.py grades the same "start" state). None when the
    chapter has no baseline graphs, ships no materials, or git can't tell."""
    ch = course.chapter(chapter_id)
    if not ch.exists or not ch.data.get("baselineGraphs"):
        return None
    paths = materials_paths(course, chapter_id)
    if not paths:
        return None
    git = git or (lambda *a: subprocess.run(["git", *a], cwd=student_root, capture_output=True, text=True,
                                            check=False))
    start = "HEAD"
    if base:
        mb = git("merge-base", "HEAD", base)
        if mb.returncode != 0 or not mb.stdout.strip():
            return None
        start = mb.stdout.strip()
    out = git("log", "-1", "--format=%H", start, "--", *paths)
    sha = out.stdout.strip() if out.returncode == 0 else ""
    return sha or None


# ------------------------------------------------------------------ prepare

# The pull_request actions that grade code (template grade.yml's triggers; ``edited`` is a
# description edit: no Gradle at all, the course re-checks the PR part).
CODE_ACTIONS = ("opened", "synchronize", "reopened", "ready_for_review")


def runs_hidden(action: str | None, draft_now: bool) -> bool:
    """Whether a grade run includes the hidden set (R31), before the public result is known.
    The PR must be *ready for review*: not a draft when the run starts (``draft_now``, read from
    the API, so a re-run follows the PR's current state, not its old payload), and the run must
    grade code. grade.yml then also waits for a public set with no ✗ (``public-green``). So: every
    push runs the public set; the hidden set runs on the pushes that could be merged, i.e. a ready
    PR whose public set passes, and on ``ready_for_review`` itself (public first, then hidden)."""
    return action in CODE_ACTIONS and not draft_now


def cmd_prepare(args) -> int:
    event = load_event(args.event)
    pr = event.get("pull_request") or {}
    course = Course(args.course_root)
    progress = read_progress(args.student_root)
    cid = args.chapter or detect_chapter(course, pr.get("body"), (pr.get("head") or {}).get("ref"), progress)
    ch = course.chapter(cid)
    cfg = load_course_yml(Path(args.student_root) / "course.yml")
    event_failure = ""
    number = pr.get("number")
    repo = os.environ.get("GITHUB_REPOSITORY")
    state = st.load(None, cid)
    files: list = []
    commits: list = []
    if number and repo and os.environ.get("GITHUB_TOKEN"):
        gh = GitHub.from_env("GITHUB_TOKEN")      # honors GITHUB_API_URL (GHES, tests)
        try:
            # the PR as it is now: a re-run (5.3's /event-start, "Re-run jobs") reuses the old payload
            now = gh.request("GET", f"/repos/{repo}/pulls/{number}", ok=(404,))
            if isinstance(now, dict) and isinstance(now.get("draft"), bool):
                pr = dict(pr, draft=now["draft"], body=now.get("body", pr.get("body")))
        except CourseError as e:
            print(f"warning: couldn't read PR #{number}; using the event's draft flag: {e}")
        c = gh.find_comment(repo, number, st.CHECKLIST_MARKER)
        state = st.load(c.get("body") if c else None, cid)
        ev = state.get("event") or {}
        if ev.get("failure") and not ev.get("passedAt"):
            event_failure = ev["failure"]
        if args.preview and event.get("action") != "edited":
            # read now, before the student's build runs: the preview step gets no token
            try:
                files = gh.paginate(f"/repos/{repo}/pulls/{number}/files")
                commits = gh.paginate(f"/repos/{repo}/pulls/{number}/commits")
            except CourseError as e:
                print(f"warning: the checklist preview won't have the PR's files and commits: {e}")
    run_hidden = bool(pr) and runs_hidden(event.get("action"), bool(pr.get("draft", False)))
    set_output("chapter", cid)
    set_output("folder", ch.folder)
    set_output("exists", "true" if ch.exists else "false")
    set_output("run_hidden", "true" if run_hidden else "false")
    set_output("event_failure", event_failure)
    set_output("language", cfg["language"])
    set_output("pr", str(number or ""))
    set_output("pr_only", "true" if event.get("action") == "edited" else "false")
    base = args.base if args.base is not None else (pr.get("base") or {}).get("sha")
    baseline = find_baseline(course, cid, args.student_root, base) or ""
    set_output("baseline", baseline)
    if args.handoff:
        # what this run decided, for the course side: a hint only (ops re-derives the chapter and
        # the PR from the API and treats every field here as untrusted)
        write_json(args.handoff, {"v": 1, "chapter": cid, "pr": number, "action": event.get("action"),
                                  "pr_only": event.get("action") == "edited", "run_hidden": run_hidden,
                                  "event_failure": event_failure, "head_sha": (pr.get("head") or {}).get("sha"),
                                  "baseline": baseline})
    if args.preview:
        # for ``preview`` only (never uploaded: the course re-reads all of it from the API)
        write_json(args.preview, {"v": 1, "chapter": cid, "language": cfg["language"], "pr": pr, "files": files,
                                  "commits": commits, "state": state})
    return 0


def cmd_public_green(args) -> int:
    """grade.yml: the hidden set runs (on a ready PR) only when the public grade has no ✗ (a build
    failure, a blocking check, the regression line): until then it would add nothing to the verdict."""
    view = build_view(Course(args.course_root), args.chapter, args.public, None, args.public_log)
    green = not results.job_failed(view)
    set_output("green", "true" if green else "false")
    print("public set: " + ("no ✗, the hidden set runs" if green else "a ✗, the hidden set waits until it passes"))
    return 0


# ------------------------------------------------------------------ report

def build_view(course: Course, chapter_id: str, public_dir: str | None, hidden_dir: str | None,
               public_log: str | None = None, hidden_log: str | None = None,
               commit: str | None = None) -> dict:
    pub = results.load_or_build_failure(public_dir, chapter_id, "public", public_log, commit) if public_dir else None
    hid = None
    if hidden_dir and (Path(hidden_dir).exists() or (hidden_log and os.path.exists(hidden_log))):
        hid = results.load_or_build_failure(hidden_dir, chapter_id, "hidden", hidden_log, commit)
    view = results.merge(pub, hid)
    view["chapter"] = view.get("chapter") or chapter_id
    if commit and not view.get("commit"):
        view["commit"] = commit
    return view


def view_from_state(state: dict, chapter_id: str, commit: str | None) -> dict:
    """PR-description edits (ticking boxes, writing the proof) re-check only the PR side: reuse the
    last grader results kept in the state instead of re-running Gradle."""
    last = dict(state.get("view") or {})
    if not last:
        raise CourseError("no earlier grader run on this PR to reuse")
    view = {k: v for k, v in last.items() if k not in ("prChecks", "push")}
    view["checks"] = [dict(c) for c in last.get("checks", [])]
    view["contract"] = {k: list(v) for k, v in (last.get("graderContract") or last.get("contract") or {}).items()}
    if last.get("chapter") and normalize_id(last["chapter"]) != normalize_id(chapter_id):
        raise CourseError("the last grader run is for another chapter")
    view["chapter"] = view.get("chapter") or chapter_id
    if last.get("commit") and commit and last["commit"] != commit:
        raise CourseError("the last grader run is for another commit")
    return view


def add_pr_checks(view: dict, state: dict, chapter, pr: dict, files: list, commits: list, at: str,
                  bot_logins: tuple = (), pr_only: bool = False) -> None:
    """The PR side of the checklist (files, PR template, commits; 5.3's event line) into the view,
    in place, and the state's chapter. Shared by the course's report and the run's preview, so the
    two show the same lines."""
    from . import event as event_mod

    # grade.yml runs the hidden set on a ready PR only once the public one has no ✗: say why it's missing
    view["hiddenWaits"] = (not pr.get("draft", False) and "hidden" not in (view.get("sets") or ["hidden"])
                           and results.job_failed({k: v for k, v in view.items() if k != "prChecks"}))
    # a draft never runs the hidden set (R31): say what makes it run
    view["readyWaits"] = bool(pr.get("draft", False)) and "hidden" not in (view.get("sets") or ["hidden"])
    entries, outside = prchecks.run_all(chapter, pr.get("body") or "", files, commits,
                                        view.get("checks", []), bot_logins)
    view["prChecks"] = entries
    con = view.setdefault("contract", {"allowedFilesViolations": [], "proFeatures": []})
    view["graderContract"] = {k: list(v or []) for k, v in con.items()}
    for p in outside:
        if p not in con.setdefault("allowedFilesViolations", []):
            con["allowedFilesViolations"].append(p)
    state["chapter"] = chapter.id
    ev_entry = event_mod.evaluate(state, view, chapter, push_time=at, pr_only=pr_only)
    if ev_entry:
        view["prChecks"].append(ev_entry)


def preview(course: Course, chapter_id: str, lang: str, view: dict, pr: dict, files: list, commits: list,
            state: dict, at: str, run_id: Any = None, docs_base: str | None = None,
            bot_logins: tuple = ()) -> tuple[str, bool]:
    """The checklist exactly as ``report`` would render it for this run (same PR checks, push
    count and hint lines from the state as it stood when the run started), without touching
    GitHub: no graphs or logs (the course commits those), no state marker. Returns (markdown,
    blocking ✗)."""
    chapter = course.chapter(chapter_id)
    state = copy.deepcopy(state) if state else st.load(None, chapter_id)
    add_pr_checks(view, state, chapter, pr, files, commits, at, bot_logins)
    st.record_run(state, view, view.get("commit") or (pr.get("head") or {}).get("sha") or "", at, run_id)
    view["push"] = st.pushes(state)
    body = checklist.render(view, state, chapter, lang, docs_base, include_state=False)
    return body, results.job_failed(view)


def report(gh: GitHub, *, repo: str, pr_number: int, course: Course, chapter_id: str, lang: str,
           view: dict, dirs: dict, pr: dict, files: list, commits: list, run_id: Any,
           at: str, docs_base: str | None = None, bot: GitHub | None = None,
           course_repo: str | None = None, mentor: str | None = None,
           bot_logins: tuple = (), commit_assets: bool = True, pr_only: bool = False) -> tuple[str, bool, dict]:
    """Everything after the grader ran. Returns (comment body, job_failed, state)."""
    chapter = course.chapter(chapter_id)
    existing = gh.find_comment(repo, pr_number, st.CHECKLIST_MARKER)
    state = st.load(existing.get("body") if existing else None, chapter_id)
    add_pr_checks(view, state, chapter, pr, files, commits, at, bot_logins, pr_only=pr_only)
    if not pr_only and run_id:
        state["lastGradeRunId"] = run_id

    sha = view.get("commit") or (pr.get("head") or {}).get("sha") or ""
    if commit_assets:
        try:
            files_ = collect_assets(view, dirs, repo, asset_prefix(pr_number, run_id))
            if files_:
                gh.commit_files(repo, ASSETS_BRANCH, files_, f"Grader assets for #{pr_number} run {run_id}",
                                orphan_if_missing=True, skip_if_unchanged=False)
        except CourseError as e:  # graphs are nice to have; never fail the run over them
            print(f"warning: could not commit grader assets: {e}")
            for c in view.get("checks", []):
                c.pop("graphUrl", None)
                c.pop("logUrl", None)

    st.record_run(state, view, sha, at, run_id)
    view["push"] = st.pushes(state)
    state["view"] = st.compact_view(view)

    unsure = [i for i in results.unsure_ids(view) if i not in state.get("unsureNotified", [])]
    if unsure and bot and course_repo:
        try:
            notify_unsure(bot, course_repo, mentor, repo, pr_number, unsure, view)
            state.setdefault("unsureNotified", []).extend(unsure)
        except CourseError as e:
            print(f"warning: could not alert the mentor: {e}")

    body = checklist.render(view, state, chapter, lang, docs_base)
    gh.upsert_comment(repo, pr_number, st.CHECKLIST_MARKER, body, existing)
    return body, results.job_failed(view), state


def cmd_report(args) -> int:
    event = load_event(args.event)
    pr = event.get("pull_request") or {}
    repo = os.environ.get("GITHUB_REPOSITORY") or args.repo
    if not pr or not repo:
        raise CourseError("report needs a pull_request event and GITHUB_REPOSITORY")
    number = pr["number"]
    gh = GitHub.from_env("GITHUB_TOKEN")
    fresh = gh.get(f"/repos/{repo}/pulls/{number}")
    course = Course(args.course_root)
    cid = args.chapter or detect_chapter(course, fresh.get("body"), (fresh.get("head") or {}).get("ref"),
                                         read_progress(args.student_root))
    lang = load_course_yml(Path(args.student_root) / "course.yml")["language"]
    commit = (fresh.get("head") or {}).get("sha")
    if args.from_state:
        if event.get("action") == "edited" and "body" not in (event.get("changes") or {}):
            print("PR edit didn't touch the description; nothing to re-check")
            return 0
        c = gh.find_comment(repo, number, st.CHECKLIST_MARKER)
        try:
            view = view_from_state(st.load(c.get("body") if c else None, cid), cid, commit)
        except CourseError as e:
            # The full grader run for this commit is still going; it will post the real result.
            print(f"description re-check skipped: {e}")
            return 0
    else:
        view = build_view(course, cid, args.public, args.hidden, args.public_log, args.hidden_log, commit)
    files = gh.paginate(f"/repos/{repo}/pulls/{number}/files")
    commits = gh.paginate(f"/repos/{repo}/pulls/{number}/commits")
    roster = _roster(args.course_root)
    bot = GitHub.from_env("COURSE_APP_TOKEN") if os.environ.get("COURSE_APP_TOKEN") else None
    # The push time is the PR's updated_at *in the event* (when the push happened), not now: a
    # re-run (event mode's /event-start re-runs the last grade run) keeps its old push time, and
    # the grading time itself never counts against 5.3's 10 minutes.
    pushed_at = pr.get("updated_at") or fresh.get("updated_at") or iso(utcnow())
    body, failed, _ = report(
        gh, repo=repo, pr_number=number, course=course, chapter_id=cid, lang=norm_lang(lang), view=view,
        dirs={"public": args.public, "hidden": args.hidden}, pr=fresh, files=files, commits=commits,
        run_id=os.environ.get("GITHUB_RUN_ID", "local"), at=pushed_at,
        docs_base=docs_base_from_env(), bot=bot,
        course_repo=os.environ.get("COURSE_REPO"), mentor=roster.get("mentor"),
        bot_logins=tuple(x for x in [app_login(roster)] if x), commit_assets=not args.from_state,
        pr_only=bool(args.from_state))
    append_step_summary(body)
    if failed:
        print("Grade: at least one ✗ (see the checklist comment on the PR).")
    return 1 if failed else 0


def run_url() -> str:
    """This run's page (its Summary tab shows the step summaries)."""
    server = os.environ.get("GITHUB_SERVER_URL") or "https://github.com"
    repo, run = os.environ.get("GITHUB_REPOSITORY"), os.environ.get("GITHUB_RUN_ID")
    return f"{server}/{repo}/actions/runs/{run}" if repo and run else ""


def _command_text(s: str) -> str:
    """Escape a workflow-command message (``::notice::``)."""
    return s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def cmd_preview(args) -> int:
    """Write the checklist preview to this run's Summary and a one-line notice to the log. Never
    fails the job (the course side decides; a broken preview must not look like a verdict)."""
    d = Path(args.dir)
    data = load_json(d / "preview.json") if (d / "preview.json").is_file() else {}
    event = load_event(args.event)
    pr = data.get("pr") or event.get("pull_request") or {}
    course = Course(args.course_root)
    cid = args.chapter or data.get("chapter") or detect_chapter(
        course, pr.get("body"), (pr.get("head") or {}).get("ref"), read_progress(args.student_root))
    lang = norm_lang(data.get("language") or load_course_yml(Path(args.student_root) / "course.yml")["language"])
    head = (pr.get("head") or {}).get("sha")
    hid = d / "hidden"
    view = build_view(course, cid, str(d / "public"), str(hid),
                      str(d / "gradle-public.log"), str(d / "gradle-hidden.log"), head)
    roster = _roster(args.course_root)
    body, failed = preview(course, cid, lang, view, pr, data.get("files") or [], data.get("commits") or [],
                           data.get("state") or {}, pr.get("updated_at") or iso(utcnow()),
                           run_id=os.environ.get("GITHUB_RUN_ID", "local"), docs_base=docs_base_from_env(),
                           bot_logins=tuple(x for x in [app_login(roster)] if x))
    head_line = checklist.s(lang, "preview_head")
    if lang == "he":
        head_line = f'<div dir="rtl">\n\n{head_line}\n\n</div>'
    append_step_summary(head_line + "\n\n" + body)
    n_bad = len(results.failing_ids(view))
    verdict = checklist.s(lang, "preview_fix", n=max(n_bad, 1)) if failed else checklist.s(lang, "preview_pass")
    print(f"::notice title=Checklist preview::{_command_text(verdict + ' ' + checklist.s(lang, 'preview_where', url=run_url()))}")
    return 0


def _roster(course_root: str) -> dict:
    p = Path(course_root) / "roster.yml"
    return (load_yaml(p) or {}) if p.exists() else {}


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.grade", description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name in ("prepare", "preview", "report"):
        p = sub.add_parser(name)
        p.add_argument("--course-root", default=".course")
        p.add_argument("--student-root", default=".")
        p.add_argument("--event", default=None, help="event JSON (default $GITHUB_EVENT_PATH)")
        p.add_argument("--chapter", default=None, help="override chapter detection")
        if name == "prepare":
            p.add_argument("--base", default=None,
                           help="the PR's base commit (default: from the event); for the baseline")
            p.add_argument("--handoff", default=None, help="also write the outputs here as JSON (for ops)")
            p.add_argument("--preview", default=None,
                           help="also save the PR data the checklist preview needs here (JSON)")
        if name == "preview":
            p.add_argument("--dir", default="build/course",
                           help="the run's grader dir: public/, hidden/, gradle-*.log, preview.json")
        if name == "report":
            p.add_argument("--repo", default=None)
            p.add_argument("--public", default=None)
            p.add_argument("--hidden", default=None)
            p.add_argument("--public-log", default=None)
            p.add_argument("--hidden-log", default=None)
            p.add_argument("--from-state", action="store_true",
                           help="PR description edited: re-run only the PR checks, reuse the last grader results")
    p = sub.add_parser("public-green")
    p.add_argument("--course-root", default=".course")
    p.add_argument("--chapter", required=True)
    p.add_argument("--public", required=True)
    p.add_argument("--public-log", default=None)
    args = ap.parse_args(argv)
    return {"prepare": cmd_prepare, "preview": cmd_preview, "report": cmd_report,
            "public-green": cmd_public_green}[args.cmd](args)


if __name__ == "__main__":
    run_cli(main)
