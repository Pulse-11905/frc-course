"""Peer-reviewer assignment on merge (plan 07 §6, plan 10 §5).

Assign a teammate who has already merged that chapter, in rotation (fewest reviews so far, then
longest since their last one, then roster order), never the author, and never the author's
previous reviewer again (no same pair twice in a row). Nobody eligible -> "AI review + mentor
sample".

History lives in each student's ``.github/course-progress.yml`` (``reviews:``), written by the
bot, so the rotation needs one read per student and no database.

CLI (local runs; in the course, ``courseauto.ops`` does this after the unlock)::

    python -m courseauto.reviewers assign --course-root .course
"""

from __future__ import annotations

import argparse
import os
from typing import Iterable

from . import grade
from .chapters import Course
from .common import (CourseError, dump_yaml, iso, load_event, load_yaml, load_yaml_text, run_cli, tr,
                     utcnow)
from .gh import GitHub

MARKER = "<!-- courseauto:reviewer -->"

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "assigned": "@{reviewer}, you've merged chapter {id} already, so you're this PR's peer "
                    "reviewer. It takes about 15 minutes and never blocks anyone. Leave **at least 2 "
                    "comments tied to code lines**, using the chapter checklist:",
        "none": "Nobody else has merged chapter {id} yet, so this PR gets the AI review plus the "
                "mentor's weekly sample instead of a peer review.",
    },
    "he": {
        "assigned": "@{reviewer}, כבר מיזגתם את פרק {id}, אז אתם ה־reviewer של ה־PR הזה. זה "
                    "לוקח בערך 15 דקות ולא חוסם אף אחד. השאירו **לפחות 2 הערות שקשורות לשורות "
                    "קוד**, לפי רשימת השאלות ל־review של הפרק:",
        "none": "אף אחד אחר עוד לא מיזג את פרק {id}, אז ה־PR הזה מקבל review של ה־AI ודגימה "
                "שבועית של המנטור במקום review של חבר צוות.",
    },
}


def pick_reviewer(author: str, eligible: Iterable[str], history: list[dict],
                  roster_order: list[str] | None = None) -> str | None:
    """Pure rotation rule. ``history`` items: {author, reviewer, at (iso), chapter}."""
    roster_order = roster_order or []
    cands = [e for e in eligible if e and e.lower() != author.lower()]
    mine = [h for h in history if h.get("author", "").lower() == author.lower()]
    if mine:
        last = max(mine, key=lambda h: h.get("at") or "")["reviewer"]
        cands = [c for c in cands if c.lower() != (last or "").lower()]
    if not cands:
        return None

    def key(c: str):
        done = [h for h in history if (h.get("reviewer") or "").lower() == c.lower()]
        last_at = max((h.get("at") or "" for h in done), default="")
        pos = roster_order.index(c) if c in roster_order else len(roster_order)
        return (len(done), last_at, pos)

    return sorted(cands, key=key)[0]


def comment_body(reviewer: str | None, chapter, lang: str) -> str:
    t = S.get(lang, S["en"])
    if not reviewer:
        return MARKER + "\n" + t["none"].format(id=f"`{chapter.id}`")
    lines = [MARKER, t["assigned"].format(reviewer=reviewer, id=f"`{chapter.id}`"), ""]
    for item in chapter.data.get("reviewChecklist") or []:
        lines.append(f"- [ ] {tr(item, lang)}")
    return "\n".join(lines)


def read_progress(gh: GitHub, repo: str) -> dict:
    raw = gh.get_file(repo, grade.PROGRESS_FILE, "main")
    return (load_yaml_text(raw.decode("utf-8")) or {}) if raw else {}


def assign(bot: GitHub, *, roster: dict, repo: str, pr: dict, course: Course, chapter_id: str,
           at: str) -> str | None:
    org = roster.get("org") or repo.split("/")[0]
    students = roster.get("students") or []
    author = (pr.get("user") or {}).get("login") or ""
    me = next((s for s in students if f"{org}/{s['github']}-robot".lower() == repo.lower()), None)
    if me:
        author = me["github"]
    eligible, history = [], []
    for s in students:
        prog = read_progress(bot, f"{org}/{s['github']}-robot")
        if chapter_id in [str(x) for x in prog.get("merged") or []] and s["github"] != author:
            eligible.append(s["github"])
        for r in prog.get("reviews") or []:
            history.append(dict(r, author=s["github"]))
    reviewer = pick_reviewer(author, eligible, history, [s["github"] for s in students])
    chapter = course.chapter(chapter_id)
    lang = next((s.get("language") for s in students if s["github"] == reviewer), None) or \
        (me or {}).get("language") or "en"
    number = pr["number"]
    if reviewer:
        bot.request("POST", f"/repos/{repo}/pulls/{number}/requested_reviewers",
                    {"reviewers": [reviewer]}, ok=(422,))
    bot.upsert_comment(repo, number, MARKER, comment_body(reviewer, chapter, lang))
    # record in the author's progress file
    prog = read_progress(bot, repo)
    reviews = list(prog.get("reviews") or [])
    if not any(r.get("chapter") == chapter_id for r in reviews):
        reviews.append({"chapter": chapter_id, "reviewer": reviewer, "at": at, "pr": number})
        prog["reviews"] = reviews
        bot.commit_files(repo, "main", {grade.PROGRESS_FILE: (
            "# Written by the course bot. Don't edit.\n" + dump_yaml(prog)).encode("utf-8")},
            f"Record reviewer for chapter {chapter_id}")
    return reviewer


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.reviewers")
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("assign")
    p.add_argument("--course-root", default=".course")
    p.add_argument("--student-root", default=".")
    p.add_argument("--event", default=None)
    args = ap.parse_args(argv)
    event = load_event(args.event)
    pr = event.get("pull_request") or {}
    if not pr.get("merged"):
        print("PR not merged; no reviewer")
        return 0
    repo = os.environ.get("GITHUB_REPOSITORY")
    course = Course(args.course_root)
    roster = load_yaml(os.path.join(args.course_root, "roster.yml")) or {}
    cid = grade.detect_chapter(course, pr.get("body"), (pr.get("head") or {}).get("ref"),
                               grade.read_progress(args.student_root))
    bot = GitHub.from_env("COURSE_APP_TOKEN")
    if not bot.token:
        raise CourseError("COURSE_APP_TOKEN (the course App's token) is needed to record the reviewer on main")
    r = assign(bot, roster=roster, repo=repo, pr=pr, course=course, chapter_id=cid, at=iso(utcnow()))
    print(f"reviewer: {r or 'none (AI review + mentor sample)'}")
    return 0


if __name__ == "__main__":
    run_cli(main)
