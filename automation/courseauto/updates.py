"""Course updates after the fact: deliver changed course files to students who already have them.

A student repo holds files the course delivered: the template (at setup) and each unlocked
chapter's materials (on unlock). When the course later fixes one of those files, this module
brings the fix to every student who has it, without touching their own work:

- the **delivery record** (``delivered:`` in ``.github/course-progress.yml``, path -> git blob
  sha) says which version of each course file the course last put on the student's ``main``.
  ``materials`` records it on every unlock; ``setup_student`` (and ``adopt``, for repos made
  before the record existed) at setup;
- the **course's version** of a path is the template's (``templateRepo@main``), replaced by the
  materials of the latest unlocked chapter that ships it (order.yml order), exactly what a
  student unlocking today would get;
- per path, when the course's version differs from what was delivered:

  ========================================  ==================================================
  student's ``main``                        what happens
  ========================================  ==================================================
  already has the course's version          only the record is updated
  still has the delivered version           **delivered**: committed to ``main`` by the bot
  changed or deleted it                     **mentor**: listed in a ``course-update`` issue
  an open PR of theirs changes the path     **mentor** (delivering would conflict with the PR)
  a workflow file, without a workflow token **mentor** (the course App can't write workflows)
  ========================================  ==================================================

After a delivery the bot merges ``main`` into each open PR of the student (GitHub's "update
branch"), tells the student in a short issue (their language) to ``git pull``, and comments on
each updated PR. Notes for students come from ``chapters/updates.yml`` (entries whose ``files``
globs match a delivered path). Running it again changes nothing.

Runs in the course's Cloud Run worker (``course-ops`` → *task: update*; the App's token, no
workflow files) or on the mentor's machine (``COURSE_ADMIN_TOKEN``, which may also deliver
workflow files with ``--workflows``)::

    python -m courseauto.updates plan  --course-root . [--repo ORG/x-robot]          # read-only
    python -m courseauto.updates push  --course-root . [--repo ORG/x-robot] [--workflows]
    python -m courseauto.updates adopt --course-root . --repo ORG/x-robot           # see below

``adopt`` records the student's current files as delivered, for repos created before the record
existed. Only run it while the student hasn't changed course files (e.g. a repo with no work).
"""

from __future__ import annotations

import argparse
import base64
import fnmatch
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

import yaml

from . import grade, materials, setup_student
from .chapters import Course, normalize_id
from .common import CourseError, dump_yaml, load_yaml, norm_lang, run_cli
from .gh import GitHub, GitHubError, git_blob_sha

PROGRESS = grade.PROGRESS_FILE
DEFAULT_BRANCH = "main"
UPDATES_FILE = "chapters/updates.yml"
WORKFLOW_DIR = ".github/workflows/"
is_course_file = materials.is_course_file
STUDENT_MARKER = "<!-- courseauto:course-update -->"
PR_MARKER = "<!-- courseauto:course-update-pr -->"
MENTOR_LABEL = "course-update"
PROGRESS_HEADER = "# Written by the course bot. Don't edit.\n"

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "title": "Course update",
        "intro": "The course fixed files you already have; the fix is on `main`:",
        "pull": "Run `git pull` on `main` before your next branch.",
        "pr_updated": "Your open PR {prs} got the fix too (we merged `main` into it): run `git pull` "
                      "on that branch before you push again.",
        "pr_failed": "We couldn't bring the fix into your open PR {prs}. On that branch run "
                     "`git pull origin main`, then push.",
        "pr_comment": "A course update landed on `main` and we merged it into this branch. Run "
                      "`git pull` before you push again.",
    },
    "he": {
        "title": "עדכון קורס",
        "intro": "הקורס תיקן קבצים שכבר יש לכם; התיקון נמצא ב־`main`:",
        "pull": "הריצו `git pull` על `main` לפני הענף הבא.",
        "pr_updated": "גם ה־PR הפתוח {prs} קיבל את התיקון (מיזגנו אליו את `main`): הריצו `git pull` "
                      "על הענף הזה לפני ה־push הבא.",
        "pr_failed": "לא הצלחנו להכניס את התיקון ל־PR הפתוח {prs}. על הענף הזה הריצו "
                     "`git pull origin main`, ואז push.",
        "pr_comment": "עדכון קורס נכנס ל־`main` ומיזגנו אותו לענף הזה. הריצו `git pull` לפני ה־push הבא.",
    },
}


# ------------------------------------------------------------------ the course's version
@dataclass
class Version:
    """One path's course version: its blob sha, git mode, and a way to get its bytes."""
    sha: str
    mode: str
    load: Callable[[], bytes]
    source: str          # "template" or a chapter id


class Template:
    """``templateRepo@main``'s files (fetched once per run, contents on demand)."""

    def __init__(self, gh: GitHub, repo: str, ref: str = DEFAULT_BRANCH):
        self.gh, self.repo = gh, repo
        head = gh.get_ref_sha(repo, ref)
        if not head:
            raise CourseError(f"template {repo} has no {ref}")
        tree_sha = gh.get(f"/repos/{repo}/git/commits/{head}")["tree"]["sha"]
        tree = gh.get(f"/repos/{repo}/git/trees/{tree_sha}", params={"recursive": "1"}) or {}
        self.entries = {t["path"]: (t["sha"], t.get("mode") or "100644")
                        for t in tree.get("tree", []) if t.get("type") == "blob"}
        self._data: dict[str, bytes] = {}

    def read(self, path: str) -> bytes:
        if path not in self._data:
            sha = self.entries[path][0]
            blob = self.gh.get(f"/repos/{self.repo}/git/blobs/{sha}") or {}
            self._data[path] = base64.b64decode(blob.get("content") or "")
        return self._data[path]


def course_versions(course: Course, template: Template, unlocked: list[str], *, org: str,
                    course_repo: str, course_ref: str = "v1") -> dict[str, Version]:
    """What a student who unlocked ``unlocked`` should have, path by path (course files only)."""
    out: dict[str, Version] = {}
    for path, (sha, mode) in template.entries.items():
        if not is_course_file(path):
            continue
        if path in setup_student.CALLER_WORKFLOWS:     # setup fills the course's coordinates in
            data = setup_student.fill_placeholders(template.read(path).decode("utf-8"), org,
                                                   course_repo, course_ref).encode("utf-8")
            out[path] = Version(git_blob_sha(data), mode, lambda d=data: d, "template")
        else:
            out[path] = Version(sha, mode, lambda p=path: template.read(p), "template")
    have = {normalize_id(i) for i in unlocked}
    for cid in course.ids:                             # order.yml order: later chapters win
        if cid not in have or not course.chapter(cid).exists:
            continue
        for path, data in materials.materials_files(course, cid).items():
            if is_course_file(path):
                out[path] = Version(git_blob_sha(data), out[path].mode if path in out else "100644",
                                    lambda d=data: d, cid)
    return out


# ------------------------------------------------------------------ one student
@dataclass
class Result:
    repo: str
    delivered: list[str] = field(default_factory=list)
    recorded: list[str] = field(default_factory=list)         # record caught up, no file change
    mentor: list[tuple[str, str]] = field(default_factory=list)  # (path, why)
    prs_updated: list[int] = field(default_factory=list)
    prs_failed: list[int] = field(default_factory=list)
    commit: str | None = None
    note: str | None = None

    def summary(self) -> str:
        parts = [f"{len(self.delivered)} delivered"]
        if self.recorded:
            parts.append(f"{len(self.recorded)} recorded")
        if self.mentor:
            parts.append(f"{len(self.mentor)} for the mentor")
        if self.prs_updated or self.prs_failed:
            parts.append(f"PRs updated {self.prs_updated or '-'} failed {self.prs_failed or '-'}")
        return f"{self.repo}: " + ", ".join(parts)


def read_main(gh: GitHub, repo: str) -> tuple[dict[str, str], dict, dict]:
    """(path -> blob sha on main, progress file, course.yml) of a student repo."""
    head = gh.get_ref_sha(repo, DEFAULT_BRANCH)
    if not head:
        raise CourseError(f"{repo} has no {DEFAULT_BRANCH}")
    tree_sha = gh.get(f"/repos/{repo}/git/commits/{head}")["tree"]["sha"]
    tree = gh.get(f"/repos/{repo}/git/trees/{tree_sha}", params={"recursive": "1"}) or {}
    files = {t["path"]: t["sha"] for t in tree.get("tree", []) if t.get("type") == "blob"}

    def load(path: str) -> dict:
        raw = gh.get_file(repo, path, DEFAULT_BRANCH)
        try:
            data = yaml.safe_load(raw.decode("utf-8")) if raw else None
        except (yaml.YAMLError, UnicodeDecodeError):
            data = None
        return data if isinstance(data, dict) else {}
    return files, load(PROGRESS), load("course.yml")


def open_prs(gh: GitHub, repo: str) -> list[dict]:
    """The student's open PRs into main from their own repo, each with ``_files`` (paths touched)."""
    out = []
    for pr in gh.paginate(f"/repos/{repo}/pulls", {"state": "open"}, limit=100):
        if ((pr.get("base") or {}).get("ref")) != DEFAULT_BRANCH:
            continue
        if (((pr.get("head") or {}).get("repo") or {}).get("full_name") or "").lower() != repo.lower():
            continue
        files = set()
        for f in gh.paginate(f"/repos/{repo}/pulls/{pr['number']}/files", limit=3000):
            files.add(f.get("filename"))
            if f.get("previous_filename"):
                files.add(f["previous_filename"])
        out.append(dict(pr, _files=files))
    return out


def unlocked_of(course: Course, progress: dict) -> list[str]:
    return [str(i) for i in (progress.get("unlocked") or [course.first()])]


def decide(versions: dict[str, Version], on_main: dict[str, str], record: dict[str, str],
           prs: list[dict], *, workflows: bool) -> tuple[list[str], list[str], list[tuple[str, str]]]:
    """Pure: (deliver, record only, for the mentor) for every course path, including safe
    deletions of files previously delivered that are no longer part of the course."""
    deliver, recorded, mentor = [], [], []
    for path in sorted(versions):
        new = versions[path].sha
        cur, had = on_main.get(path), record.get(path)
        if new == had:
            continue                                  # the course hasn't changed it since delivery
        if cur == new:
            recorded.append(path)                     # the student already has it
            continue
        if had is None and cur is not None:
            mentor.append((path, "the student has this file, but the course never delivered it here"))
            continue
        if had is not None and cur != had:
            mentor.append((path, "the student deleted it" if cur is None else "the student changed it"))
            continue
        touching = [pr["number"] for pr in prs if path in pr["_files"]]
        if touching:
            mentor.append((path, "open PR " + ", ".join(f"#{n}" for n in touching) + " changes it"))
            continue
        if path.startswith(WORKFLOW_DIR) and not workflows:
            mentor.append((path, "a workflow file: run `courseauto.updates push --workflows` from the "
                                 "mentor's machine"))
            continue
        deliver.append(path)
    # Files previously delivered by the course that no longer exist in template/materials
    for path in sorted(set(record) - set(versions)):
        if not is_course_file(path):
            continue
        cur, had = on_main.get(path), record.get(path)
        if cur is None:
            recorded.append(path)                     # already deleted on student's main
            continue
        if cur != had:
            mentor.append((path, "removed by the course, but the student changed it"))
            continue
        touching = [pr["number"] for pr in prs if path in pr["_files"]]
        if touching:
            mentor.append((path, "removed by the course, but open PR " + ", ".join(f"#{n}" for n in touching) + " changes it"))
            continue
        if path.startswith(WORKFLOW_DIR) and not workflows:
            mentor.append((path, "removed workflow file: run `courseauto.updates push --workflows` from the "
                                 "mentor's machine"))
            continue
        deliver.append(path)
    return deliver, recorded, mentor


def notes_for(paths: list[str], lang: str, course_root: Path) -> list[str]:
    """Authors' notes (``chapters/updates.yml``) whose ``files`` globs match a delivered path."""
    entries = load_yaml(course_root / UPDATES_FILE) or []
    if isinstance(entries, dict):
        entries = entries.get("updates") or []
    out = []
    for e in entries:
        globs = e.get("files") or []
        if any(fnmatch.fnmatch(p, g) for p in paths for g in globs):
            text = e.get(lang) or e.get("en")
            if text and text.strip() not in out:
                out.append(text.strip())
    return out


def student_note(lang: str, paths: list[str], notes: list[str], updated: list[int], failed: list[int],
                 removed: set[str] | None = None) -> str:
    t = S.get(lang, S["en"])
    removed = removed or set()
    tag = " (הוסר)" if lang == "he" else " (removed)"
    lines = [STUDENT_MARKER, t["intro"], ""]
    lines += [f"- `{p}`{tag if p in removed else ''}" for p in paths]
    if notes:
        lines += [""] + notes
    lines += ["", t["pull"]]
    if updated:
        lines += ["", t["pr_updated"].format(prs=", ".join(f"#{n}" for n in updated))]
    if failed:
        lines += ["", t["pr_failed"].format(prs=", ".join(f"#{n}" for n in failed))]
    body = "\n".join(lines)
    return f'<div dir="rtl">\n\n{body}\n\n</div>' if lang == "he" else body


def update_student(gh: GitHub, repo: str, course: Course, template: Template, *, org: str, course_repo: str,
                   course_ref: str = "v1", workflows: bool = False, dry_run: bool = False) -> Result:
    res = Result(repo)
    on_main, progress, cfg = read_main(gh, repo)
    lang = norm_lang(cfg.get("language"))
    record = dict(progress.get("delivered") or {})
    versions = course_versions(course, template, unlocked_of(course, progress), org=org,
                               course_repo=course_repo, course_ref=course_ref)
    prs = open_prs(gh, repo)
    deliver, recorded, mentor = decide(versions, on_main, record, prs, workflows=workflows)
    if not record:
        mentor = [("*", "no delivery record: run `courseauto.updates adopt` if the student hasn't changed "
                        "course files yet")] + mentor
        deliver = []
    res.delivered, res.recorded, res.mentor = deliver, recorded, mentor
    if dry_run or not (deliver or recorded):
        return res
    files: dict[str, bytes | None] = {p: (versions[p].load() if p in versions else None) for p in deliver}
    for p in deliver + recorded:
        if p in versions:
            record[p] = versions[p].sha
        else:
            record.pop(p, None)
    files[PROGRESS] = (PROGRESS_HEADER + dump_yaml(dict(progress, delivered=record))).encode("utf-8")
    modes = {p: versions[p].mode for p in deliver if p in versions}
    msg = ("Course update: " + ", ".join(deliver)) if deliver else "Record course files"
    res.commit = gh.commit_files(repo, DEFAULT_BRANCH, files, msg, skip_if_unchanged=True, modes=modes)
    if not deliver:
        return res
    t = S.get(lang, S["en"])
    for pr in prs:
        try:     # GitHub merges main into the PR branch (202); a conflict or missing right is a 4xx
            gh.put(f"/repos/{repo}/pulls/{pr['number']}/update-branch",
                   {"expected_head_sha": (pr.get("head") or {}).get("sha")})
        except GitHubError as e:
            print(f"{repo}: couldn't update PR #{pr['number']}: {e.status}")
            res.prs_failed.append(pr["number"])
            continue
        res.prs_updated.append(pr["number"])
        gh.comment(repo, pr["number"], PR_MARKER + "\n" + t["pr_comment"])
    removed = {p for p in deliver if p not in versions}
    res.note = student_note(lang, deliver, notes_for(deliver, lang, course.root), res.prs_updated,
                            res.prs_failed, removed=removed)
    gh.post(f"/repos/{repo}/issues", {"title": t["title"], "body": res.note})
    return res


# ------------------------------------------------------------------ the mentor
def mentor_body(res: Result, mentor_login: str | None) -> str:
    marker = f"<!-- courseauto:course-update-mentor repo={res.repo} -->"
    lines = [marker, (f"@{mentor_login} " if mentor_login else "") +
             f"A course update couldn't reach these files in `{res.repo}` by itself:", ""]
    lines += [f"- `{p}`: {why}" for p, why in res.mentor]
    lines += ["", "Bring the course's version in by hand (with the student, or a PR into their `main`). "
                  "Once the file matches the course's version, the next update run records it.",
              "", "`python -m courseauto.updates plan --repo " + res.repo + "` shows the current state."]
    return "\n".join(lines)


def tell_mentor(gh: GitHub, course_repo: str, res: Result, mentor_login: str | None) -> None:
    """One open issue per student repo; a new comment only when the list changed."""
    body = mentor_body(res, mentor_login)
    marker = body.splitlines()[0]
    for issue in gh.paginate(f"/repos/{course_repo}/issues", {"state": "open", "labels": MENTOR_LABEL}, limit=200):
        if marker in (issue.get("body") or ""):
            last = gh.paginate(f"/repos/{course_repo}/issues/{issue['number']}/comments", limit=1000)
            latest = (last[-1].get("body") if last else issue.get("body")) or ""
            if latest.strip() != body.strip():
                gh.comment(course_repo, issue["number"], body)
            return
    gh.ensure_label(course_repo, MENTOR_LABEL, "fbca04", "a course update needs the mentor")
    gh.post(f"/repos/{course_repo}/issues", {"title": f"Course update needs you: {res.repo}", "body": body,
                                             "labels": [MENTOR_LABEL]})


# ------------------------------------------------------------------ all students
def run(gh: GitHub, course: Course, roster: dict, *, course_repo: str, only: str | None = None,
        workflows: bool = False, dry_run: bool = False, log: Callable[[str], None] = print) -> list[Result]:
    org, tpl = roster.get("org"), roster.get("templateRepo")
    if not (org and tpl):
        raise CourseError("roster.yml needs org and templateRepo")
    repos = [f"{org}/{s['github']}-robot" for s in roster.get("students") or [] if s.get("github")]
    if only:
        repos = [r for r in repos if r.lower() == only.lower()]
        if not repos:
            raise CourseError(f"{only} is not a roster repo")
    template = Template(gh, f"{org}/{tpl}")
    course_name = course_repo.split("/", 1)[1] if "/" in course_repo else course_repo
    course_ref = str(roster.get("courseRef") or "v1").strip()
    results = []
    for repo in repos:
        try:
            res = update_student(gh, repo, course, template, org=org, course_repo=course_name,
                                 course_ref=course_ref, workflows=workflows, dry_run=dry_run)
        except CourseError as e:
            log(f"{repo}: {e}")
            continue
        log(res.summary())
        for p in res.delivered:
            log(f"  deliver  {p}")
        for p, why in res.mentor:
            log(f"  mentor   {p}: {why}")
        if res.mentor and not dry_run:
            tell_mentor(gh, course_repo, res, roster.get("mentor"))
        results.append(res)
    return results


def adopt_record(gh: GitHub, repo: str, course: Course, template: Template, *, org: str, course_repo: str,
                 course_ref: str = "v1", pending: dict[str, bytes] | None = None) -> tuple[list[str], bytes]:
    """The progress file with every course file on main (plus ``pending``, files about to be
    committed with it) recorded as delivered; only paths not recorded yet. -> (added, file)."""
    on_main, progress, _ = read_main(gh, repo)
    on_main = dict(on_main, **{p: git_blob_sha(d) for p, d in (pending or {}).items()})
    record = dict(progress.get("delivered") or {})
    versions = course_versions(course, template, unlocked_of(course, progress), org=org,
                               course_repo=course_repo, course_ref=course_ref)
    added = sorted(p for p in versions if p in on_main and p not in record)
    record.update({p: on_main[p] for p in added})
    return added, (PROGRESS_HEADER + dump_yaml(dict(progress, delivered=record))).encode("utf-8")


def adopt(gh: GitHub, repo: str, course: Course, template: Template, *, org: str, course_repo: str,
          course_ref: str = "v1", dry_run: bool = False) -> list[str]:
    """Record the student's current course files as delivered (only paths not recorded yet)."""
    added, data = adopt_record(gh, repo, course, template, org=org, course_repo=course_repo, course_ref=course_ref)
    if added and not dry_run:
        gh.commit_files(repo, DEFAULT_BRANCH, {PROGRESS: data}, "Record course files", skip_if_unchanged=True)
    return added


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.updates", description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name, help_ in (("plan", "show what an update would do (read-only)"),
                        ("push", "deliver changed course files to students"),
                        ("adopt", "record a repo's current course files as delivered")):
        p = sub.add_parser(name, help=help_)
        p.add_argument("--course-root", default=".")
        p.add_argument("--roster", default=None, help="roster.yml (default: the course root's)")
        p.add_argument("--repo", default=None, required=name == "adopt", help="only this student repo")
        if name == "push":
            p.add_argument("--workflows", action="store_true",
                           help="also deliver workflow files (needs a token with the workflow scope)")
        if name == "adopt":
            p.add_argument("--dry-run", action="store_true")
    args = ap.parse_args(argv)
    root = Path(args.course_root)
    course = Course(root)
    roster = load_yaml(Path(args.roster) if args.roster else root / "roster.yml") or {}
    only = (args.repo or "").strip() or None
    course_repo = os.environ.get("COURSE_REPO") or f"{roster.get('org')}/{roster.get('courseRepo')}"
    gh = GitHub.from_env("COURSE_APP_TOKEN", "COURSE_ADMIN_TOKEN", "GITHUB_TOKEN")
    if args.cmd == "adopt":
        org = roster.get("org")
        template = Template(gh, f"{org}/{roster.get('templateRepo')}")
        added = adopt(gh, only, course, template, org=org, course_repo=roster.get("courseRepo"),
                      dry_run=args.dry_run)
        print(f"{only}: {'would record' if args.dry_run else 'recorded'} {len(added)} course files")
        return 0
    run(gh, course, roster, course_repo=course_repo, only=only,
        workflows=getattr(args, "workflows", False), dry_run=args.cmd == "plan")
    return 0


if __name__ == "__main__":
    run_cli(main)
