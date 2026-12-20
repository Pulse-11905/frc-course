"""The course's privileged side: everything that needs more than a student repo's own token.

Student repos are public and each student controls their repo's workflow files, so a student
repo holds **no secret**: its workflows run with the default read-only ``GITHUB_TOKEN`` and leave
an artifact for the course. One workflow in the course repo, ``course-ops.yml``, runs this module
with the course GitHub App's short-lived installation token (and the Claude API key). In every
roster repo it lists the artifacts and, for each one:

- ``course-grade`` (the student repo's ``grade.yml`` runner): the grader output. Untrusted: the
  student's own build ran in that job. It is used only when the run is the course's grade
  workflow (the caller file unchanged, the course's reusable workflow at the pinned tag, a PR from
  the same repo whose head is the run's commit) and only after validation (zip entries and sizes,
  ``results.json`` schema, chapter, declared check ids, graph/log paths; every string
  neutralized). Then: the checklist comment, graphs on ``grader-assets``, "grader unsure" alerts,
  and the required check ``course / grade``, a check run only this App can write. It is green only
  for a result that includes the hidden set (or a chapter without one); a public-only result is
  ``action_required`` ("mark Ready for review"), a cancelled run's result is ignored, and a
  public-only result for a PR that is ready by now gets its run re-run (R31).
- ``course-robot-run`` (``robot-run.yml`` runner): robot-mode grader output. The log checks are
  repeated here from the issue itself; only the behavior results come from the artifact.
- ``course-event`` (``notify.yml``, called by ``hint.yml`` and ``next-chapter.yml``): the event
  payload, used only as a pointer (a comment id, a PR number, a review id). Everything is read
  again from the API, so a forged payload can only make the course look at something real again:
  hints (each command answered once), materials + summary + reviewer on a merged PR, AI advice
  (once per proof text, at most ``MAX_AI_REVIEWS`` per PR), peer-review advice (once per review).

Then the artifact is deleted (consumed). Nothing here checks out, builds or runs student code:
artifact files are parsed as JSON or copied as data (graphs and logs to ``grader-assets``).

    python -P -m courseauto.ops poll --course-root .course --roster roster.yml \\
        [--minutes 4 | --cycle 5 [--overlap 4] [--class-hours 13-19 --class-cycle 30]] \\
        [--interval auto] [--repo ORG/name-robot]

How long a run polls (no student repo can ring the course: they hold no token, and GitHub can't
trigger a workflow across repos without one, so the course polls):
- ``--minutes M``: M minutes (0: one pass; a hand-run or ``repository_dispatch``);
- ``--cycle C`` (the schedule, every 5 minutes): until the next wall-clock multiple of C minutes
  (UTC) plus ``--overlap`` (< 5) minutes. The next scheduled run is then already waiting in the
  workflow's concurrency group and starts as this one ends: polling never stops while GitHub's cron
  is less than ``overlap`` late, and with C = 5 at most one run waits, so none is cancelled. With
  ``--class-hours`` (UTC hours like ``13-19`` or ``6-8,13-19``), runs inside them use
  ``--class-cycle`` (e.g. 30): one runner kept for half an hour (no new queue wait behind author
  jobs every 5 minutes); the 5-minute runs that arrive meanwhile replace each other while waiting
  (GitHub shows them as cancelled; harmless). A run never polls past ``MAX_RUN_MINUTES`` (the App
  token lasts an hour).
``--interval auto`` spaces the passes by the roster's size (each pass lists every repo's
artifacts: ``LIST_BUDGET`` calls an hour, at least ``MIN_INTERVAL`` seconds apart); a repo whose
artifact's run hasn't finished yet is looked at again after ``HOT_INTERVAL`` seconds.

Env: COURSE_APP_TOKEN (the App's installation token), ANTHROPIC_API_KEY (optional),
COURSE_REPO (default GITHUB_REPOSITORY), COURSE_DOCS_URL, GITHUB_STEP_SUMMARY.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import io
import datetime as _dt
import json
import math
import os
import re
import tempfile
import time
import traceback
import zipfile
import zlib
from pathlib import Path
from typing import Any

import yaml

from . import (grade, hints, materials, prchecks, results, review, reviewers, robot_run, setup_student,
               state as st, summary)
from .chapters import Chapter, Course, normalize_id
from .common import (CourseError, append_step_summary, docs_base_from_env, iso, load_yaml, neutralize_all,
                     norm_lang, parse_time, run_cli, utcnow)
from .gh import GitHub, GitHubError, download

ARTIFACT_GRADE = "course-grade"
ARTIFACT_ROBOT = "course-robot-run"
ARTIFACT_EVENT = "course-event"
KINDS = (ARTIFACT_GRADE, ARTIFACT_ROBOT, ARTIFACT_EVENT)
CHECK_NAME = setup_student.REQUIRED_CHECK
DEFAULT_BRANCH = "main"
# runner artifacts: the student-repo workflow that must have made them, the course workflow it
# must call, and the event it must run on
RUNNERS = {
    ARTIFACT_GRADE: (".github/workflows/grade.yml", "grade.yml", "pull_request"),
    ARTIFACT_ROBOT: (".github/workflows/robot-run.yml", "robot-run.yml", "issues"),
}
CALLER_JOB_KEYS = {"uses", "with", "if", "permissions", "name"}
CALLER_INPUTS = {"course-repo", "course-ref", "docs-url"}

MAX_ZIP = 60_000_000          # an artifact (zip) we download at all
MAX_UNZIPPED = 150_000_000
MAX_ENTRIES = 2000
MAX_ENTRY = 25_000_000
MAX_JSON = 5_000_000
MAX_PER_REPO = 25             # artifacts handled per repo per pass (a flood only delays its own repo)
MAX_AI_REVIEWS = 5            # proof reviews per PR (each edit with a revise label is one)
GIVE_UP_SECONDS = 3600        # an artifact that keeps failing for an unexpected reason is dropped
MAX_CHECK_TEXT = 60_000       # check-run output fields are limited to 65535 characters
# polling (see the module doc): the App installation's rate limit is 5000 requests an hour
LIST_BUDGET = 3000            # artifact listings an hour, whatever the roster's size
MIN_INTERVAL = 10.0           # seconds between full passes, at least
HOT_INTERVAL = 5.0            # a repo whose artifact's run is still finishing, again after this
MAX_RUN_MINUTES = 50.0        # never poll longer (the App token from create-github-app-token: 1 h)

# The required check's title when a result is complete except for the hidden set (R31). Hebrew is a
# MACHINE DRAFT and NEEDS A HUMAN CHECK.
CHECK_TITLES = {
    "en": {"pass": "All checks pass", "fix": "{n} to fix (see the checklist comment)",
           "ready": "Public checks pass: mark Ready for review to run the hidden checks",
           "running": "Public checks pass: the hidden checks are running"},
    "he": {"pass": "כל הבדיקות עוברות", "fix": "{n} לתיקון (ראו את רשימת הבדיקה)",
           "ready": "הבדיקות הפומביות עוברות: סמנו Ready for review כדי להריץ את הבדיקות הנסתרות",
           "running": "הבדיקות הפומביות עוברות: הבדיקות הנסתרות רצות עכשיו"},
}
# A result that ran only the public set never passes the required check. Not "neutral": GitHub
# counts neutral (and skipped) as a passing required check, so the merge wouldn't be blocked.
WAITING_CONCLUSION = "action_required"
MAX_RUN_ATTEMPTS = 3          # course-ops re-runs a ready PR's public-only run at most this often

VIEW_PREFIX = "courseauto:view:v1"
_VIEW_RE = re.compile(r"<!--\s*courseauto:view:v1\s+([A-Za-z0-9+/=]+)\s*-->")
_SAFE_PART = re.compile(r"^[A-Za-z0-9._+@=\-][A-Za-z0-9._+@=\- ]*$")


class Rejected(CourseError):
    """Untrusted input the course refuses (the artifact is consumed, the reason logged)."""


# ------------------------------------------------------------------ artifacts (pure)

def safe_rel(path: Any) -> bool:
    """A relative path inside the artifact: no absolute paths, drive letters, backslashes, ``..``."""
    if not isinstance(path, str) or not path or len(path) > 300:
        return False
    if path.startswith("/") or "\\" in path or ":" in path:
        return False
    parts = path.split("/")
    return all(p not in ("", ".", "..") and _SAFE_PART.match(p) for p in parts)


def safe_extract(data: bytes, dest: Path) -> list[str]:
    """Unzip an artifact we don't trust: no symlinks, no path tricks, bounded sizes and counts
    (the sizes a zip declares can lie, so reads are bounded too)."""
    try:
        zf = zipfile.ZipFile(io.BytesIO(data))
        infos = zf.infolist()
    except (zipfile.BadZipFile, ValueError) as e:
        raise Rejected(f"the artifact isn't a readable zip ({e})")
    files = [i for i in infos if not i.is_dir()]
    if len(files) > MAX_ENTRIES:
        raise Rejected(f"the artifact has {len(files)} files (limit {MAX_ENTRIES})")
    total = 0
    for i in files:
        if (i.external_attr >> 16) & 0o170000 == 0o120000:
            raise Rejected(f"the artifact holds a symlink: {i.filename!r}")
        if not safe_rel(i.filename):
            raise Rejected(f"unsafe path in the artifact: {i.filename!r}")
        if i.file_size > MAX_ENTRY:
            raise Rejected(f"{i.filename} is too large")
        total += i.file_size
        if total > MAX_UNZIPPED:
            raise Rejected("the artifact is too large unpacked")
    dest = Path(dest).resolve()
    out = []
    actual_total = 0
    for i in files:
        target = (dest / i.filename).resolve()
        if dest not in target.parents:
            raise Rejected(f"unsafe path in the artifact: {i.filename!r}")
        with zf.open(i) as src:
            body = src.read(MAX_ENTRY + 1)
        if len(body) > MAX_ENTRY:
            raise Rejected(f"{i.filename} is too large")
        actual_total += len(body)
        if actual_total > MAX_UNZIPPED:
            raise Rejected("the artifact is too large unpacked")
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(body)
        out.append(i.filename)
    return out


def read_json(path: Path, limit: int = MAX_JSON) -> Any:
    if not path.is_file():
        return None
    if path.stat().st_size > limit:
        raise Rejected(f"{path.name} is too large")
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (ValueError, UnicodeDecodeError) as e:
        raise Rejected(f"{path.name} isn't valid JSON ({e})")


def as_id(value: Any) -> int:
    """A positive integer id from untrusted JSON (no bools, floats, strings of other things)."""
    if isinstance(value, bool) or not isinstance(value, int) or not 0 < value < 2 ** 53:
        raise Rejected(f"not an id: {value!r}")
    return value


def caller_problem(text: bytes | None, target: str, course_repo: str, course_ref: str) -> str | None:
    """Is this a course caller workflow as setup_student writes it? One job that only calls the
    course's ``target`` workflow at the pinned ref, with the course's own inputs and no secrets.
    (Comments, triggers and formatting may differ; nothing that changes what runs may.)"""
    if text is None:
        return "the file is missing"
    try:
        wf = yaml.safe_load(text)
    except yaml.YAMLError:
        return "it isn't valid YAML"
    jobs = wf.get("jobs") if isinstance(wf, dict) else None
    if not isinstance(jobs, dict) or len(jobs) != 1:
        return "it must have exactly one job"
    job = next(iter(jobs.values()))
    if not isinstance(job, dict):
        return "its job isn't a mapping"
    extra = sorted(set(job) - CALLER_JOB_KEYS)
    if extra:
        return f"its job has {', '.join(extra)}"
    want = f"{course_repo}/.github/workflows/{target}@{course_ref}"
    if str(job.get("uses") or "").lower() != want.lower():
        return f"its job must call {want}"
    w = job.get("with") or {}
    if not isinstance(w, dict) or set(w) - CALLER_INPUTS:
        return "its job passes unknown inputs"
    if str(w.get("course-repo", course_repo)).lower() != course_repo.lower():
        return "it points the course workflow at another course repo"
    if str(w.get("course-ref", course_ref)) != course_ref:
        return "it points the course workflow at another course version"
    return None


# A check's message in results.json longer than this is cut (the checklist has a size limit).
MAX_CHECK_MESSAGE = 1000


def validate_results_dir(d: Path, chapter: Chapter, set_: str, *, require_all: bool) -> None:
    """Check and clean one grader output dir in place. A missing results.json is allowed (the
    build failed before the grader could write it; the report synthesizes that from the log)."""
    p = d / "results.json"
    if not p.exists():
        return
    res = read_json(p)
    probs = results.validate(res)
    if probs:
        raise Rejected("results.json: " + "; ".join(probs[:5]))
    if normalize_id(res.get("chapter")) != chapter.id:
        raise Rejected(f"results.json is for chapter {res.get('chapter')!r}, this is {chapter.id}")
    if res.get("set") != set_:
        raise Rejected(f"results.json is for the {res.get('set')!r} set, expected {set_}")
    if not isinstance(res.get("build"), dict):
        raise Rejected("results.json: build is not an object")
    declared = [c["id"] for c in chapter.checks if c.get("id")]
    ids = [c.get("id") for c in res["checks"]]
    if not all(isinstance(i, str) for i in ids) or len(set(ids)) != len(ids):
        raise Rejected("results.json: check ids must be unique strings")
    unknown = [i for i in ids if i not in declared]
    if unknown:
        raise Rejected(f"results.json has checks chapter {chapter.id} doesn't have: {', '.join(unknown[:5])}")
    missing = [i for i in declared if i not in ids]
    if require_all and res["build"].get("ok", True) and missing:
        raise Rejected(f"results.json is missing checks: {', '.join(missing[:5])}")
    kinds = {c["id"]: c.get("kind") for c in chapter.checks if c.get("id")}
    for c in res["checks"]:
        if not isinstance(c, dict):
            raise Rejected("results.json: a check isn't an object")
        for key in ("graph", "log"):
            if c.get(key) is not None and not safe_rel(c[key]):
                raise Rejected(f"results.json: unsafe {key} path {c[key]!r}")
        # the grader's words for a check (an error, or a ✗'s metric note): plain text, shown in the
        # checklist; anything else is not what the grader writes
        msg = c.get("message")
        if msg is not None and not isinstance(msg, str):
            raise Rejected(f"results.json: {c.get('id')}: message is not text")
        if msg is not None and len(msg) > MAX_CHECK_MESSAGE:
            c["message"] = msg[:MAX_CHECK_MESSAGE] + " …"
        # host stalls (results.stall_problems checked the shape): only where chapter.yml says the
        # check runs in a scenario that isn't stepped, whatever kind the result claims
        if (c.get("hostStall") or c.get("stall") is not None) and (
                kinds.get(c["id"]) in ("stepped", "pr") or chapter.check(c["id"]).get("scenario") is None):
            raise Rejected(f"results.json: {c['id']} can't have host-stall data (chapter.yml: "
                           f"{kinds.get(c['id'])}, no real-time scenario)")
    res = neutralize_all(res, skip=("graph", "log", "id"))
    p.write_text(json.dumps(res, ensure_ascii=False), encoding="utf-8")


def encode_view(view: dict | None) -> str:
    if not view:
        return ""
    raw = json.dumps(view, separators=(",", ":"), ensure_ascii=False, sort_keys=True).encode("utf-8")
    text = f"<!-- {VIEW_PREFIX} {base64.b64encode(zlib.compress(raw, 9)).decode('ascii')} -->"
    return text if len(text) <= MAX_CHECK_TEXT else ""


def decode_view(text: str | None) -> dict | None:
    m = _VIEW_RE.search(text or "")
    if not m:
        return None
    try:
        return json.loads(zlib.decompress(base64.b64decode(m.group(1))).decode("utf-8"))
    except (ValueError, zlib.error):
        return None


def has_hidden_set(chapter: Chapter) -> bool:
    """The chapter has a hidden set: some check says ``hidden: true`` in chapter.yml."""
    return any(c.get("hidden") for c in chapter.checks or [])


def needs_hidden(chapter: Chapter, view: dict) -> bool:
    """A result the hidden set should have been part of and wasn't (R31): it can't be green."""
    return has_hidden_set(chapter) and "hidden" not in (view.get("sets") or [])


def proof_hash(body: str | None) -> str:
    proof = (prchecks.section(body or "", "proof") or "").strip()
    return hashlib.sha256(proof.encode("utf-8")).hexdigest()[:16]


# ------------------------------------------------------------------ the dispatcher

class Ops:
    def __init__(self, gh: GitHub, course_root: str | os.PathLike, roster: dict, *, course_repo: str,
                 anthropic_key: str | None = None, docs_base: str | None = None):
        self.gh = gh
        self.course = Course(course_root)
        self.roster = roster or {}
        self.course_repo = course_repo
        self.course_ref = str(self.roster.get("courseRef") or "v1")
        self.key = anthropic_key
        self.docs_base = docs_base
        self.app_id = self.roster.get("appId") or None
        self.app_slug = self.roster.get("appSlug") or None
        self.app_login = f"{self.app_slug}[bot]" if self.app_slug else None
        if self.app_login:
            gh.comment_author = self.app_login
        self._course_sha: str | None = None
        self._students: dict[str, dict] = {}
        self._callers: dict[tuple[str, str, str], str | None] = {}
        self.waiting: set[str] = set()       # repos with an artifact whose run hasn't finished yet
        self.deferred: set[str] = set()      # repos with an artifact kept for retry (5xx/429/error)
        self.throttled = False               # GitHub said 403/429 during the last pass

    # -------------------------------------------------------------- roster
    def repos(self, only: str | None = None) -> list[str]:
        org = self.roster.get("org")
        repos = [f"{org}/{s['github']}-robot" for s in self.roster.get("students") or [] if s.get("github")]
        if only:
            match = [r for r in repos if r.lower() == only.lower()]
            if not match:
                raise CourseError(f"{only} is not a roster repo")
            return match
        return repos

    def student(self, repo: str) -> dict:
        """The student's course.yml and progress file, read from main as data."""
        if repo not in self._students:
            def load(path):
                raw = self.gh.get_file(repo, path, DEFAULT_BRANCH)
                try:
                    data = yaml.safe_load(raw.decode("utf-8")) if raw else None
                except (yaml.YAMLError, UnicodeDecodeError):
                    data = None
                return data if isinstance(data, dict) else {}
            cfg = load("course.yml")
            cfg = {"name": cfg.get("name"), "language": norm_lang(cfg.get("language")), "pro": bool(cfg.get("pro"))}
            self._students[repo] = {"cfg": cfg, "progress": load(grade.PROGRESS_FILE)}
        return self._students[repo]

    # -------------------------------------------------------------- provenance
    def course_sha(self) -> str:
        if self._course_sha is None:
            c = self.gh.get(f"/repos/{self.course_repo}/commits/{self.course_ref}")
            self._course_sha = (c or {}).get("sha") or ""
        return self._course_sha

    def caller_ok(self, repo: str, path: str, target: str, ref: str) -> str | None:
        key = (repo, path, ref)
        if key not in self._callers:
            self._callers[key] = caller_problem(self.gh.get_file(repo, path, ref), target,
                                                self.course_repo, self.course_ref)
        return self._callers[key]

    def verify_run(self, repo: str, run: dict, kind: str) -> None:
        """The artifact's run must be the course's own runner, unchanged: its event, its caller
        file (at the run's commit and on main: a pull_request run uses the merge of both), the
        course workflow it called and that workflow's version."""
        path, target, event = RUNNERS[kind]
        if run.get("event") != event:
            raise Rejected(f"made by a {run.get('event')!r} run, not {event}")
        if str(run.get("path") or "").split("@")[0] != path:
            raise Rejected(f"made by {run.get('path')!r}, not {path}")
        for k in ("repository", "head_repository"):
            if ((run.get(k) or {}).get("full_name") or "").lower() != repo.lower():
                raise Rejected("made by a run from another repository (a fork)")
        refs = run.get("referenced_workflows") or []
        prefix = f"{self.course_repo}/.github/workflows/{target}@".lower()
        if len(refs) != 1 or not str(refs[0].get("path") or "").lower().startswith(prefix):
            raise Rejected(f"the run didn't call the course's {target}")
        want = self.course_sha()
        if not want:
            raise CourseError(f"can't resolve {self.course_repo}@{self.course_ref}")   # kept for a later pass
        run_wf_sha = refs[0].get("sha")
        if run_wf_sha != want and not self._is_recent_course_ancestor(run_wf_sha, want):
            raise Rejected(f"the run used another version of the course's {target} "
                           f"(not {self.course_ref}); push again or re-run it")
        for ref in (run.get("head_sha"), DEFAULT_BRANCH):
            prob = self.caller_ok(repo, path, target, ref)
            if prob:
                raise Rejected(f"{path} (at {str(ref)[:10]}) was changed: {prob}")

    # -------------------------------------------------------------- check runs
    def post_check(self, repo: str, sha: str, ok: bool | str, title: str, summary_md: str,
                   view: dict | None = None, details_url: str | None = None) -> None:
        """``ok``: True (success), False (failure) or a conclusion (e.g. WAITING_CONCLUSION)."""
        conclusion = ok if isinstance(ok, str) else ("success" if ok else "failure")
        body = {"name": CHECK_NAME, "head_sha": sha, "status": "completed", "conclusion": conclusion,
                "output": {"title": title[:200], "summary": st.strip(summary_md)[:MAX_CHECK_TEXT],
                           "text": encode_view(view)}}
        if details_url:
            body["details_url"] = details_url
        self.gh.post(f"/repos/{repo}/check-runs", body)

    def hidden_run_coming(self, repo: str, run: dict) -> bool:
        """Is a newer grade run for the same commit already there (queued, running, or finished
        and waiting for a pass)? GitHub starts one on ready_for_review."""
        r = self.gh.get(f"/repos/{repo}/actions/runs", params={"head_sha": run.get("head_sha"),
                                                              "event": "pull_request", "per_page": 100})
        path = RUNNERS[ARTIFACT_GRADE][0]
        return any((x.get("id") or 0) > (run.get("id") or 0) and str(x.get("path") or "").split("@")[0] == path
                   for x in (r or {}).get("workflow_runs", []))

    def trusted_view(self, repo: str, sha: str) -> dict | None:
        """The last graded view for this commit, from our own check run (students can edit our
        comments, including the state marker; they can't edit an App's check run)."""
        r = self.gh.get(f"/repos/{repo}/commits/{sha}/check-runs", params={"check_name": CHECK_NAME, "per_page": 100})
        mine = [c for c in (r or {}).get("check_runs", []) if self._is_app(c.get("app") or {})]
        for c in sorted(mine, key=lambda c: c.get("id") or 0, reverse=True):
            v = decode_view((c.get("output") or {}).get("text"))
            if v:
                return v
        return None

    def _is_recent_course_ancestor(self, run_sha: str | None, want_sha: str, max_ahead: int = 5) -> bool:
        """Allow an in-flight student run started just before the course tag moved forward,
        as long as ``run_sha`` is a recent ancestor of ``want_sha`` in ``self.course_repo``."""
        if not run_sha or not want_sha:
            return False
        cmp_ = self.gh.request(
            "GET", f"/repos/{self.course_repo}/compare/{run_sha}...{want_sha}", ok=(404, 422)
        )
        if not isinstance(cmp_, dict):
            return False
        return cmp_.get("status") == "ahead" and 1 <= int(cmp_.get("ahead_by") or 0) <= max_ahead

    def _is_app(self, app: dict) -> bool:
        if self.app_id:
            return app.get("id") == self.app_id
        return bool(self.app_slug) and app.get("slug") == self.app_slug

    # -------------------------------------------------------------- handlers
    def handle_grade(self, repo: str, run: dict, art: Path) -> str:
        self.verify_run(repo, run, ARTIFACT_GRADE)
        handoff = read_json(art / "handoff.json") or {}
        if not isinstance(handoff, dict):
            raise Rejected("handoff.json isn't an object")
        prs = run.get("pull_requests") or []
        number = as_id(prs[0]["number"]) if prs else as_id(handoff.get("pr"))
        pr = self.gh.request("GET", f"/repos/{repo}/pulls/{number}", ok=(404,))
        if not isinstance(pr, dict) or "head" not in pr:
            raise Rejected(f"no PR #{number}")
        for side in ("head", "base"):
            if (((pr.get(side) or {}).get("repo") or {}).get("full_name") or "").lower() != repo.lower():
                raise Rejected("the PR comes from another repository (a fork)")
        sha = run.get("head_sha")
        if run.get("conclusion") == "cancelled":
            # a newer run of the same PR replaced it (concurrency group), e.g. Ready for review was
            # clicked while a draft's public-only run was going: never let its leftovers count
            return "superseded: the run was cancelled"
        if (pr.get("head") or {}).get("sha") != sha:
            return "stale: the PR has a newer commit"
        if pr.get("state") != "open":
            return "the PR is closed"
        if (pr.get("base") or {}).get("ref") != DEFAULT_BRANCH:
            return f"not a PR into {DEFAULT_BRANCH}"
        data = self.student(repo)
        cid = grade.detect_chapter(self.course, pr.get("body"), (pr.get("head") or {}).get("ref"), data["progress"])
        chapter = self.course.chapter(cid)
        pr_only = handoff.get("pr_only") is True
        if pr_only:
            last = self.trusted_view(repo, sha)
            if not last:
                return "description edit before this commit was graded; its own run will report"
            try:
                view = grade.view_from_state({"view": last}, cid, sha)
            except CourseError as e:
                return f"description re-check skipped: {e}"
            dirs: dict = {}
        else:
            pub, hid = art / "public", art / "hidden"
            validate_results_dir(pub, chapter, "public", require_all=True)
            validate_results_dir(hid, chapter, "hidden", require_all=False)
            logs = {k: (str(art / f"gradle-{k}.log") if (art / f"gradle-{k}.log").is_file() else None)
                    for k in ("public", "hidden")}
            view = grade.build_view(self.course, cid, str(pub), str(hid) if hid.exists() else None,
                                    logs["public"], logs["hidden"], sha)
            view["commit"] = sha                      # what GitHub says ran, not what the file says
            view = neutralize_all(view, skip=("graph", "log", "id"))   # e.g. the Gradle log excerpt
            dirs = {"public": str(pub), "hidden": str(hid)}
        files = self.gh.paginate(f"/repos/{repo}/pulls/{number}/files")
        commits = self.gh.paginate(f"/repos/{repo}/pulls/{number}/commits")
        body, failed, state = grade.report(
            self.gh, repo=repo, pr_number=number, course=self.course, chapter_id=cid, lang=data["cfg"]["language"],
            view=view, dirs=dirs, pr=pr, files=files, commits=commits, run_id=run.get("id"),
            at=run.get("created_at") or iso(utcnow()), docs_base=self.docs_base, bot=self.gh,
            course_repo=self.course_repo, mentor=self.roster.get("mentor"),
            bot_logins=tuple(x for x in [self.app_login] if x), commit_assets=not pr_only, pr_only=pr_only)
        n_bad = len(results.failing_ids(view))
        titles = CHECK_TITLES.get(data["cfg"]["language"], CHECK_TITLES["en"])
        what = "re-checked the description: " if pr_only else "graded: "
        if failed:
            self.post_check(repo, sha, False, titles["fix"].format(n=max(n_bad, 1)), body, state.get("view"))
            return what + "✗"
        if not needs_hidden(chapter, view):
            self.post_check(repo, sha, True, titles["pass"], body, state.get("view"))
            return what + "pass"
        # public set only (a draft, or a run that started before Ready for review): never green
        note = "pass without the hidden set; "
        if pr.get("draft", False):
            title, note = titles["ready"], note + "waits for Ready for review"
        else:
            title = titles["running"]
            if self.hidden_run_coming(repo, run):
                note += "a newer run of this commit will bring it"
            elif not pr_only and (run.get("run_attempt") or 1) < MAX_RUN_ATTEMPTS:
                # the PR is ready but nothing will run the hidden set: re-run this run (its prepare
                # reads the PR as it is now, so the re-run includes the hidden set)
                self.gh.post(f"/repos/{repo}/actions/runs/{run['id']}/rerun", {})
                note += "re-ran the grade run with the hidden set"
            else:
                title = titles["ready"]
                note += "nothing will run the hidden set; the student pushes again"
        self.post_check(repo, sha, WAITING_CONCLUSION, title, body, state.get("view"),
                        details_url=pr.get("html_url") or f"https://github.com/{repo}/pull/{number}")
        return what + note

    def reject_grade(self, repo: str, run: dict, why: str) -> None:
        """A grade artifact we refused: say so on the PR's required check, so it never sits at
        "waiting" and the student sees why (the check can only fail this way, never pass)."""
        try:
            for p in run.get("pull_requests") or []:
                pr = self.gh.get(f"/repos/{repo}/pulls/{as_id(p.get('number'))}")
                if (pr.get("head") or {}).get("sha") == run.get("head_sha"):
                    self.post_check(repo, run["head_sha"], False, "Not graded",
                                    "The course couldn't use this grade run: " + neutralize_all(why) +
                                    "\n\nThe course's workflow files must stay as the course wrote them.")
        except (CourseError, KeyError, TypeError) as e:
            print(f"warning: couldn't report the rejection: {e}")

    def handle_robot(self, repo: str, run: dict, art: Path) -> str:
        self.verify_run(repo, run, ARTIFACT_ROBOT)
        handoff = read_json(art / "handoff.json")
        if not isinstance(handoff, dict):
            raise Rejected("no handoff.json")
        number = as_id(handoff.get("issue"))
        issue = self.gh.request("GET", f"/repos/{repo}/issues/{number}", ok=(404,))
        if not isinstance(issue, dict) or "number" not in issue or "pull_request" in issue:
            raise Rejected(f"no issue #{number}")
        if "robot-run" not in {l.get("name") for l in issue.get("labels") or []}:
            return "the issue isn't a robot run"
        data = self.student(repo)
        lang = data["cfg"]["language"]
        with tempfile.TemporaryDirectory(prefix="robot-") as d:
            verdict = robot_run.check_issue(self.gh, repo, issue, self.roster, Path(d), self.gh.token)
        behavior = None
        if verdict.get("status") == "checked" and verdict.get("ok"):
            res_dir = art / "results"
            if (res_dir / "results.json").is_file() and handoff.get("sha") == verdict["sha"] \
                    and handoff.get("milestone") == verdict["milestone"]:
                validate_results_dir(res_dir, self.course.chapter(verdict["milestone"]), "robot", require_all=False)
                behavior = results.load(res_dir)
        ok = robot_run.post_result(self.gh, repo, number, verdict, behavior, lang, self.course)
        return f"robot run #{number}: {verdict.get('status')}" + (" (mark earned)" if ok else "")

    def handle_event(self, repo: str, run: dict, art: Path) -> str:
        payload = read_json(art / "event.json", limit=2_000_000)
        if not isinstance(payload, dict):
            raise Rejected("no event.json")
        kind = run.get("event")       # from GitHub, not from the payload
        if kind == "issue_comment":
            return self.on_comment(repo, as_id((payload.get("comment") or {}).get("id")))
        if kind == "pull_request":
            return self.on_pr(repo, as_id((payload.get("pull_request") or {}).get("number")))
        if kind == "pull_request_review":
            return self.on_review(repo, as_id((payload.get("pull_request") or {}).get("number")),
                                  as_id((payload.get("review") or {}).get("id")))
        return f"ignored: a {kind!r} event"

    def on_comment(self, repo: str, comment_id: int) -> str:
        c = self.gh.request("GET", f"/repos/{repo}/issues/comments/{comment_id}", ok=(404,))
        m = re.search(r"/issues/(\d+)$", str((c or {}).get("issue_url") or "")) if isinstance(c, dict) else None
        if not m:
            return f"no comment {comment_id}"
        number = int(m.group(1))
        tag = f"courseauto:reply-to={comment_id} -->"
        if self.gh.find_comments(repo, number, tag):
            return f"comment {comment_id} was already answered"
        issue = self.gh.get(f"/repos/{repo}/issues/{number}")
        trusted = None
        if "pull_request" in (issue or {}):
            pr = self.gh.request("GET", f"/repos/{repo}/pulls/{number}", ok=(404,))
            sha = ((pr or {}).get("head") or {}).get("sha") if isinstance(pr, dict) else None
            if sha:
                trusted = self.trusted_view(repo, sha)
        event = {"action": "created", "issue": issue, "comment": c, "repository": {"full_name": repo}}
        reply = hints.handle_comment(self.gh, event, self.course, self.student(repo)["cfg"]["language"],
                                     self.docs_base, repo, self.roster, trusted_view=trusted)
        return f"comment {comment_id}: " + ("answered" if reply else "not a course command")

    def on_need_help(self, repo: str, pr: dict) -> str:
        number = pr["number"]
        marker = "<!-- courseauto:need-help -->"
        if self.gh.find_comment(repo, number, marker):
            return f"PR #{number} need help already notified"
        mentor = str(self.roster.get("mentor") or "").strip().lstrip("@")
        if not mentor:
            return f"PR #{number} need help (no mentor in roster.yml)"
        lang = self.student(repo)["cfg"]["language"]
        if lang == "he":
            msg = f'<div dir="rtl">\n\n@{mentor} התלמיד הוסיף את התווית `need help` ב־PR הזה.\n\n</div>\n{marker}'
        else:
            msg = f"@{mentor} — the `need help` label was added on this PR.\n{marker}"
        self.gh.comment(repo, number, msg)
        return f"PR #{number} need help: mentioned @{mentor}"

    def on_pr(self, repo: str, number: int) -> str:
        pr = self.gh.request("GET", f"/repos/{repo}/pulls/{number}", ok=(404,))
        if not isinstance(pr, dict) or "number" not in pr:
            return f"no PR #{number}"
        if not pr.get("merged"):
            labels = {(l.get("name") if isinstance(l, dict) else l) for l in pr.get("labels") or []}
            if pr.get("state") == "open" and "need help" in labels:
                return self.on_need_help(repo, pr)
            return f"PR #{number} isn't merged; nothing to do"
        if (pr.get("base") or {}).get("ref") != DEFAULT_BRANCH:
            return f"PR #{number} wasn't merged into {DEFAULT_BRANCH}"
        data = self.student(repo)
        cfg, lang = data["cfg"], data["cfg"]["language"]
        cid = grade.detect_chapter(self.course, pr.get("body"), (pr.get("head") or {}).get("ref"), data["progress"])
        # Materials only the first time this chapter's merge is seen: a later notification for the
        # same PR (a proof edit, a re-run, a forged payload) must never put an old chapter's
        # materials back over the student's newer work.
        if cid not in [str(x) for x in data["progress"].get("merged") or []]:
            materials.unlock_merged(self.gh, self.gh, repo, self.course, pr, cfg, data["progress"])
            self._students.pop(repo, None)          # main changed
        summary.post(self.gh, repo, pr, self.course, lang)
        if not self.gh.find_comment(repo, number, reviewers.MARKER):
            reviewers.assign(self.gh, roster=self.roster, repo=repo, pr=pr, course=self.course, chapter_id=cid,
                             at=iso(utcnow()))
        ai = self.review_proof(repo, pr, self.course.chapter(cid), lang)
        return f"PR #{number} merged: materials, summary, reviewer; AI: {ai}"

    def review_proof(self, repo: str, pr: dict, chapter: Chapter, lang: str) -> str:
        """AI advice on a merged PR's proof: after the merge, then again only when the proof text
        changed on a PR labelled revise / revise-suggested, at most MAX_AI_REVIEWS times."""
        h = proof_hash(pr.get("body"))
        existing = self.gh.find_comment(repo, pr["number"], review.MARKER_PROOF)
        done = 0
        if existing:
            body = existing.get("body") or ""
            m = re.search(r"courseauto:proof-hash=([0-9a-f]+) n=(\d+)", body)
            done = int(m.group(2)) if m else 1
            if m and m.group(1) == h:
                return "already reviewed this proof"
            labels = {l.get("name") for l in pr.get("labels") or []}
            if not labels & {review.LABEL_REVISE, review.LABEL_SUGGEST}:
                return "proof edited without a revise label"
            if done >= MAX_AI_REVIEWS:
                return f"limit of {MAX_AI_REVIEWS} AI reviews reached on this PR"
        org = repo.split("/")[0]
        names = review._names({"repository": {"full_name": repo, "name": repo.split("/")[1], "owner": {"login": org}},
                               "pull_request": pr}, self.roster)
        tag = f"\n<!-- courseauto:proof-hash={h} n={done + 1} -->"
        return review.proof_flow(self.gh, repo, pr, chapter, lang, self.key, names,
                                 fetch=lambda u: download(u, self.gh.token), tag=tag)

    def on_review(self, repo: str, number: int, review_id: int) -> str:
        pr = self.gh.request("GET", f"/repos/{repo}/pulls/{number}", ok=(404,))
        rv = self.gh.request("GET", f"/repos/{repo}/pulls/{number}/reviews/{review_id}", ok=(404,))
        if not isinstance(pr, dict) or not isinstance(rv, dict) or "id" not in rv:
            return f"no review {review_id} on #{number}"
        if str(rv.get("state") or "").upper() == "PENDING":
            return "review not submitted yet"
        if self.gh.find_comments(repo, number, f" review={review_id} -->"):
            return f"review {review_id} already has advice"
        reviewer = ((rv.get("user") or {}).get("login") or "").lower()
        students = {str(s.get("github")).lower() for s in self.roster.get("students") or []}
        if reviewer not in students and reviewer != str(self.roster.get("mentor") or "").lower():
            return f"review by {reviewer}, not a course student; no advice"
        data = self.student(repo)
        cid = grade.detect_chapter(self.course, pr.get("body"), (pr.get("head") or {}).get("ref"), data["progress"])
        org = repo.split("/")[0]
        names = review._names({"repository": {"full_name": repo, "name": repo.split("/")[1], "owner": {"login": org}},
                               "pull_request": pr, "review": rv}, self.roster)
        status = review.peer_flow(self.gh, repo, pr, rv, self.course.chapter(cid), data["cfg"]["language"],
                                  self.key, names)
        return f"review {review_id}: {status}"

    # -------------------------------------------------------------- the loop
    HANDLERS = {ARTIFACT_GRADE: "handle_grade", ARTIFACT_ROBOT: "handle_robot", ARTIFACT_EVENT: "handle_event"}

    def process(self, repo: str, art: dict) -> str | None:
        """One artifact. Returns what happened, or None to keep it for a later pass."""
        run_id = (art.get("workflow_run") or {}).get("id")
        run = self.gh.request("GET", f"/repos/{repo}/actions/runs/{run_id}", ok=(404,))
        if not isinstance(run, dict) or "id" not in run:
            outcome = "its run is gone"
        elif run.get("status") != "completed":
            self.waiting.add(repo)          # uploaded as the run's last step: done in seconds
            return None
        elif (art.get("size_in_bytes") or 0) > MAX_ZIP:
            outcome = "rejected: the artifact is too large"
        else:
            try:
                with tempfile.TemporaryDirectory(prefix="ops-") as d:
                    data = self.gh.request("GET", f"/repos/{repo}/actions/artifacts/{art['id']}/zip", raw=True)
                    if len(data) > MAX_ZIP:
                        raise Rejected("the artifact is too large")
                    safe_extract(data, Path(d))
                    outcome = getattr(self, self.HANDLERS[art["name"]])(repo, run, Path(d))
            except Rejected as e:
                outcome = f"rejected: {e}"
                if art["name"] == ARTIFACT_GRADE:
                    self.reject_grade(repo, run, str(e))
            except GitHubError as e:
                if e.status >= 500 or e.status in (403, 429):
                    print(f"{repo} artifact {art['id']}: GitHub {e.status}; will retry")
                    self.deferred.add(repo)
                    self.throttled = self.throttled or e.status in (403, 429)
                    return None
                outcome = f"failed: {e}"
            except Exception as e:      # a bug, or input we didn't foresee: keep for a while, then drop
                traceback.print_exc()
                started = parse_time(run.get("updated_at") or run.get("created_at"))
                if started and (utcnow() - started).total_seconds() < GIVE_UP_SECONDS:
                    self.deferred.add(repo)
                    return None
                outcome = f"dropped after errors: {e!r}"
        self.gh.request("DELETE", f"/repos/{repo}/actions/artifacts/{art['id']}", ok=(404,))
        return outcome

    def poll_once(self, only: str | None = None, repos: list[str] | None = None) -> list[tuple[str, str, Any, str]]:
        """One pass over the roster's repos (or just ``repos``, e.g. the ones in ``waiting``)."""
        done = []
        self._students.clear()
        self._callers.clear()
        self._course_sha = None
        self.throttled = False
        todo = self.repos(only) if repos is None else [r for r in self.repos(only) if r in set(repos)]
        self.waiting -= set(todo)
        self.deferred -= set(todo)
        for repo in todo:
            try:
                listing = self.gh.get(f"/repos/{repo}/actions/artifacts", params={"per_page": 100})
            except CourseError as e:
                print(f"{repo}: can't list artifacts: {e}")
                self.deferred.add(repo)
                if isinstance(e, GitHubError) and e.status in (403, 429):
                    self.throttled = True
                continue
            arts = [a for a in (listing or {}).get("artifacts", [])
                    if a.get("name") in KINDS and not a.get("expired")]
            for a in sorted(arts, key=lambda a: a.get("id") or 0)[:MAX_PER_REPO]:
                outcome = self.process(repo, a)
                if outcome is not None:
                    print(f"{repo} {a['name']} #{a['id']}: {outcome}")
                    done.append((repo, a["name"], a["id"], outcome))
        return done


# ------------------------------------------------------------------ how long and how often (pure)

def parse_hours(spec: str | None) -> list[tuple[int, int]]:
    """``"13-19"`` or ``"6-8,13-19"`` (UTC hours, end exclusive; ``"22-2"`` wraps midnight)."""
    out = []
    for part in (spec or "").replace(" ", "").split(","):
        if not part:
            continue
        m = re.fullmatch(r"(\d{1,2})-(\d{1,2})", part)
        if not m or not all(0 <= int(x) <= 24 for x in m.groups()):
            raise CourseError(f"class hours must look like 13-19 or 6-8,13-19 (UTC hours), not {part!r}")
        out.append((int(m.group(1)), int(m.group(2))))
    return out


def in_hours(hours: list[tuple[int, int]], t: float) -> bool:
    h = _dt.datetime.fromtimestamp(t, _dt.timezone.utc).hour
    return any((a <= h < b) if a <= b else (h >= a or h < b) for a, b in hours)


def poll_until(start: float, *, minutes: float = 0, cycle: float = 0, overlap: float = 4,
               class_hours: list[tuple[int, int]] | None = None, class_cycle: float = 0) -> float:
    """When a run started at ``start`` (epoch seconds) stops polling (see the module doc)."""
    if class_hours and class_cycle > 0 and in_hours(class_hours, start):
        cycle = class_cycle
    if cycle > 0:
        c = cycle * 60
        end = (math.floor(start / c) + 1) * c + overlap * 60
    else:
        end = start + minutes * 60
    return min(end, start + MAX_RUN_MINUTES * 60)


def auto_interval(n_repos: int) -> float:
    """Seconds between full passes: each lists every repo's artifacts, within LIST_BUDGET an hour."""
    return max(MIN_INTERVAL, math.ceil(max(n_repos, 1) * 3600 / LIST_BUDGET))


def poll_loop(ops: "Ops", only: str | None, until: float, interval: float, *, hot_interval: float = HOT_INTERVAL,
              clock=None, sleep=None) -> tuple[list, int]:
    """Full passes every ``interval`` seconds until ``until``; in between, the repos whose artifact's
    run was still finishing, every ``hot_interval``. Slows to a minute after GitHub throttles.
    Returns (what was handled, passes)."""
    clock, sleep = clock or time.time, sleep or time.sleep
    done: list = []
    passes = 0
    next_full = clock()
    hot: list[str] = []
    while True:
        now = clock()
        if now >= next_full or not hot:
            done += ops.poll_once(only)
            next_full = now + (max(interval, 60.0) if ops.throttled else interval)
        else:
            done += ops.poll_once(only, repos=hot)
        passes += 1
        hot = sorted(ops.waiting)
        wake = min(next_full, clock() + hot_interval) if hot and not ops.throttled else next_full
        if wake >= until:
            return done, passes
        sleep(max(0.0, wake - clock()))


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.ops", description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("poll", help="handle every waiting student artifact (repeat for --minutes or a --cycle)")
    p.add_argument("--course-root", default=".", help="the course checkout (chapters, at the pinned version)")
    p.add_argument("--roster", default=None, help="roster.yml (default: <course-root>/roster.yml)")
    p.add_argument("--minutes", type=float, default=0, help="keep polling this long (0: one pass)")
    p.add_argument("--cycle", type=float, default=0,
                   help="poll until the next multiple of this many minutes (UTC) plus --overlap (0: use --minutes)")
    p.add_argument("--overlap", type=float, default=4, help="minutes past the cycle's end (under 5)")
    p.add_argument("--class-hours", default="", help="UTC hours that use --class-cycle, e.g. 13-19 or 6-8,13-19")
    p.add_argument("--class-cycle", type=float, default=0, help="the cycle inside --class-hours (e.g. 30)")
    p.add_argument("--interval", default="auto", help="seconds between passes, or auto (by the roster's size)")
    p.add_argument("--repo", default="", help="only this roster repo")
    args = ap.parse_args(argv)
    hours = parse_hours(args.class_hours)
    if not 0 <= args.overlap < 5:
        raise CourseError("--overlap must be at least 0 and under 5 minutes (the schedule's period)")
    token = os.environ.get("COURSE_APP_TOKEN")
    if not token:
        raise CourseError("COURSE_APP_TOKEN (the course App's installation token) is not set")
    roster = load_yaml(args.roster or Path(args.course_root) / "roster.yml") or {}
    course_repo = os.environ.get("COURSE_REPO") or os.environ.get("GITHUB_REPOSITORY") or \
        f"{roster.get('org')}/{roster.get('courseRepo')}"
    os.environ.setdefault("COURSE_REPO", course_repo)
    gh = GitHub(token, os.environ.get("GITHUB_API_URL", "https://api.github.com"))
    ops = Ops(gh, args.course_root, roster, course_repo=course_repo,
              anthropic_key=os.environ.get("ANTHROPIC_API_KEY") or None, docs_base=docs_base_from_env())
    only = args.repo or None
    n_repos = len(ops.repos(only))
    try:
        interval = auto_interval(n_repos) if str(args.interval).strip() in ("", "auto") else float(args.interval)
    except ValueError:
        raise CourseError(f"--interval must be a number of seconds or auto, not {args.interval!r}")
    start = time.time()
    until = poll_until(start, minutes=args.minutes, cycle=args.cycle, overlap=args.overlap,
                       class_hours=hours, class_cycle=args.class_cycle)
    done, passes = poll_loop(ops, only, until, interval)
    lines = ["| repo | artifact | outcome |", "|---|---|---|"] + [
        f"| {r} | {k} #{i} | {o.replace('|', '/')} |" for r, k, i, o in done]
    end = _dt.datetime.fromtimestamp(until, _dt.timezone.utc).strftime("%H:%M:%S")
    when = (f"{passes} passes over {n_repos} repos, every {interval:g} s until {end} UTC"
            if passes > 1 else f"one pass over {n_repos} repos")
    append_step_summary(("\n".join(lines) if done else "Nothing waiting.") + f"\n\n<sub>{when}</sub>")
    return 0


if __name__ == "__main__":
    run_cli(main)
