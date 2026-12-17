"""Unlock the next chapter(s) when a chapter PR is merged (plan 07 "Unlock and materials").

- finds the next chapter(s) from ``order.yml`` + the student's ``course.yml`` (``pro``);
- copies ``chapters/<folder>/materials/**`` into the student repo (paths relative to repo root);
- replaces ``.github/pull_request_template.md`` with the next core chapter's template (the
  materials' own copy if it ships one, else generated from chapter.yml in the student's
  language); optional chapters (Pro) get ``.github/PULL_REQUEST_TEMPLATE/<folder>.md``;
- records progress in ``.github/course-progress.yml`` (unlocked / merged ids, and ``delivered``:
  the blob sha of every course file it put on main, which ``courseauto.updates`` compares against);
- commits all of it to ``main`` as the bot in one commit (Git Data API). Idempotent: running it
  twice changes nothing the second time.

A chapter that isn't written yet still unlocks in the progress file; the student gets a note,
and the mentor delivers the materials later with ``materials deliver``.

CLI::

    python -m courseauto.materials unlock  --course-root .course --student-root .   # from the PR event
    (in the course, ``courseauto.ops`` calls ``unlock_merged`` with the App's token)
    python -m courseauto.materials deliver --course-root . --repo ORG/student-robot --chapter 1.3
"""

from __future__ import annotations

import argparse
import os
from pathlib import Path

from . import grade, prchecks
from .chapters import Course
from .common import (CourseError, code, dump_yaml, load_course_yml, load_event, load_yaml_text, norm_lang,
                     run_cli, tr)
from .gh import GitHub, git_blob_sha

PR_TEMPLATE = ".github/pull_request_template.md"
PR_TEMPLATE_HE = ".github/pull_request_template.he.md"   # optional Hebrew copy shipped by materials
PROGRESS = grade.PROGRESS_FILE
SKIP_NAMES = {".DS_Store", "Thumbs.db"}
# Written per student, never "the course's version" of anything (``updates`` leaves them alone).
NOT_COURSE_FILES = {PROGRESS, "course.yml", PR_TEMPLATE, PR_TEMPLATE_HE}
NOT_COURSE_PREFIXES = (".github/PULL_REQUEST_TEMPLATE/",)


def is_course_file(path: str) -> bool:
    return path not in NOT_COURSE_FILES and not path.startswith(NOT_COURSE_PREFIXES)

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "unlocked": "**Chapter {id} ({title}) is unlocked.** Its materials are on `main`: pull, "
                    "then branch from `main` for the new chapter.",
        "optional": "**Optional chapter {id} ({title}) is unlocked too.** Open its PR with the "
                    "`{folder}.md` template; it never blocks the core chapters.",
        "not_built": "**Chapter {id} ({title}) isn't published yet.** You're ahead of the course "
                     "build. Its materials will arrive on `main` automatically. Meanwhile: a robot "
                     "run, the Pro chapter, or an extra peer review.",
        "done": "That was the last chapter. Well done.",
    },
    "he": {
        "unlocked": "**פרק {id} ({title}) נפתח.** החומרים שלו נמצאים ב־`main`: משכו אותם (pull), ואז "
                    "צרו ענף חדש מ־`main` לפרק החדש.",
        "optional": "**גם פרק הרשות {id} ({title}) נפתח.** פתחו את ה־PR שלו עם התבנית "
                    "`{folder}.md`; הוא אף פעם לא חוסם את פרקי הליבה.",
        "not_built": "**פרק {id} ({title}) עוד לא פורסם.** אתם מקדימים את בניית הקורס. החומרים "
                     "יגיעו ל־`main` אוטומטית. בינתיים: הרצה על הרובוט, פרק ה־Pro, או review נוסף.",
        "done": "זה היה הפרק האחרון. כל הכבוד.",
    },
}


def materials_files(course: Course, chapter_id: str) -> dict[str, bytes]:
    ch = course.chapter(chapter_id)
    out: dict[str, bytes] = {}
    mdir = ch.materials_dir
    if not mdir or not mdir.is_dir():
        return out
    for p in sorted(mdir.rglob("*")):
        if p.is_file() and p.name not in SKIP_NAMES:
            out[p.relative_to(mdir).as_posix()] = p.read_bytes()
    return out


def plan_unlock(course: Course, merged_id: str | None, pro: bool, lang: str, progress: dict,
                only: list[str] | None = None) -> tuple[dict[str, bytes], dict, list[str]]:
    """Pure: which files to commit and what to tell the student.

    ``merged_id`` None + ``only`` = deliver those chapters (mentor catch-up)."""
    t = S.get(lang, S["en"])
    # keep every other key (``reviews:`` is the reviewer rotation's history; dropping it here
    # wiped that history on every merge)
    progress = dict(progress or {}, unlocked=list((progress or {}).get("unlocked") or [course.first()]),
                    merged=list((progress or {}).get("merged") or []))
    if merged_id and merged_id not in progress["merged"]:
        progress["merged"].append(merged_id)
    nxt = only if only is not None else course.next_chapters(merged_id, pro)
    files: dict[str, bytes] = {}
    notes: list[str] = []
    if merged_id and not nxt and only is None and course.is_blocking(merged_id):
        notes.append(t["done"])
    for cid in nxt:
        ch = course.chapter(cid)
        if cid not in progress["unlocked"]:
            progress["unlocked"].append(cid)
        blocking = course.is_blocking(cid)
        if not ch.exists:
            notes.append(t["not_built"].format(id=code(cid), title=ch.title(lang)))
            continue
        mats = materials_files(course, cid)
        own_tpl = mats.pop(PR_TEMPLATE, None)
        own_he = mats.pop(PR_TEMPLATE_HE, None)
        if lang == "he" and own_he:
            own_tpl = own_he
        tpl = own_tpl or prchecks.render_pr_template(ch, lang).encode("utf-8")
        if blocking:
            files[PR_TEMPLATE] = tpl
        else:
            files[f".github/PULL_REQUEST_TEMPLATE/{ch.folder}.md"] = tpl
        files.update(mats)
        key = "unlocked" if blocking else "optional"
        notes.append(t[key].format(id=code(cid), title=ch.title(lang), folder=ch.folder))
    # the delivery record (``courseauto.updates``): which version of each course file is on main
    delivered = dict(progress.get("delivered") or {})
    delivered.update({p: git_blob_sha(data) for p, data in files.items() if is_course_file(p)})
    if delivered:
        progress["delivered"] = delivered
    files[PROGRESS] = ("# Written by the course bot. Don't edit.\n" + dump_yaml(progress)).encode("utf-8")
    return files, progress, notes


def unlock(bot: GitHub, repo: str, course: Course, merged_id: str | None, pro: bool, lang: str,
           only: list[str] | None = None) -> tuple[str | None, list[str]]:
    raw = bot.get_file(repo, PROGRESS, "main")
    progress = (load_yaml_text(raw.decode("utf-8")) or {}) if raw else {}
    files, progress, notes = plan_unlock(course, merged_id, pro, lang, progress, only)
    ids = [i for i in progress["unlocked"] if i not in progress["merged"]]
    msg = "Unlock chapter " + ", ".join(ids) if ids else "Record course progress"
    sha = bot.commit_files(repo, "main", files, msg, skip_if_unchanged=True)
    return sha, notes


NOTE_MARKER = "<!-- courseauto:unlock -->"


def unlock_merged(gh: GitHub, bot: GitHub, repo: str, course: Course, pr: dict, cfg: dict,
                  progress: dict) -> tuple[str | None, list[str]]:
    """Everything a merged chapter PR unlocks: the commit to main, then the note on the PR (once:
    a re-run finds its earlier note)."""
    merged = grade.detect_chapter(course, pr.get("body"), (pr.get("head") or {}).get("ref"), progress)
    sha, notes = unlock(bot, repo, course, merged, cfg["pro"], cfg["language"])
    print(f"merged {merged}; commit {sha or '(nothing to change)'}")
    if notes and not gh.find_comment(repo, pr["number"], NOTE_MARKER):
        body = "\n\n".join(notes)
        if cfg["language"] == "he":
            body = '<div dir="rtl">\n\n' + body + "\n\n</div>"
        gh.comment(repo, pr["number"], NOTE_MARKER + "\n" + body)
    return sha, notes


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.materials")
    sub = ap.add_subparsers(dest="cmd", required=True)
    u = sub.add_parser("unlock", help="on merge of a chapter PR (reads the pull_request event)")
    u.add_argument("--course-root", default=".course")
    u.add_argument("--student-root", default=".")
    u.add_argument("--event", default=None)
    u.add_argument("--dry-run", action="store_true")
    d = sub.add_parser("deliver", help="deliver specific chapters' materials (mentor catch-up)")
    d.add_argument("--course-root", default=".")
    d.add_argument("--repo", required=True)
    d.add_argument("--chapter", action="append", required=True)
    d.add_argument("--language", default=None)
    d.add_argument("--pro", action="store_true")
    d.add_argument("--dry-run", action="store_true")
    args = ap.parse_args(argv)
    course = Course(args.course_root)
    if args.cmd == "unlock":
        event = load_event(args.event)
        pr = event.get("pull_request") or {}
        if not pr.get("merged"):
            print("PR not merged; nothing to unlock")
            return 0
        cfg = load_course_yml(Path(args.student_root) / "course.yml")
        repo = os.environ.get("GITHUB_REPOSITORY") or (event.get("repository") or {}).get("full_name")
        progress = grade.read_progress(args.student_root)
        if args.dry_run:
            merged = grade.detect_chapter(course, pr.get("body"), (pr.get("head") or {}).get("ref"), progress)
            files, progress, notes = plan_unlock(course, merged, cfg["pro"], cfg["language"], progress)
            print("\n".join(sorted(files)))
            print("\n".join(notes))
            return 0
        bot = GitHub.from_env("COURSE_APP_TOKEN")
        if not bot.token:
            raise CourseError("COURSE_APP_TOKEN (the course App's token) is needed to commit to main")
        unlock_merged(bot, bot, repo, course, pr, cfg, progress)
        return 0
    lang = norm_lang(args.language)
    if args.dry_run:
        files, _, notes = plan_unlock(course, None, args.pro, lang, {}, args.chapter)
        print("\n".join(sorted(files)))
        return 0
    bot = GitHub.from_env("COURSE_APP_TOKEN", "COURSE_ADMIN_TOKEN")
    sha, _ = unlock(bot, args.repo, course, None, args.pro, lang, args.chapter)
    print(f"commit {sha or '(nothing to change)'}")
    return 0


if __name__ == "__main__":
    run_cli(main)
