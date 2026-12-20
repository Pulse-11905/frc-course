"""``/hint <task>`` and ``/hint <checkId>`` (plan 09 §2-3), plus the ``/event-start`` command.

Gating:
- level 1: any time, on a ✗ check; if the grader recognized a known mistake (``pattern``),
  level 1 is that pattern's text instead of the generic question;
- level 2: only after the check failed on ≥ 2 pushes;
- level 3: only after ≥ 3 (adds the docs link);
- after that: the ``need help`` label.
Every hint given is recorded in the checklist state (the mentor page reads it).

CLI (local runs; in the course, ``courseauto.ops`` calls ``handle_comment`` for the student repo's hint.yml)::

    python -m courseauto.hints comment --course-root .course --student-root .
"""

from __future__ import annotations

import argparse
import os
import re
from pathlib import Path
from typing import Any

from . import checklist, event as event_mod, state as st
from .chapters import Chapter, Course, docs_link
from .common import (docs_base_from_env, CourseError, code, iso, load_course_yml, load_event, load_roster,
                     may_act_for_student, run_cli, tr, utcnow)
from .gh import GitHub
from .results import BAD

GATE = checklist.HINT_GATE
NEED_HELP = "need help"
CMD_RE = re.compile(r"^\s*/(hint|event-start)\b[ \t]*(\S*)", re.I | re.M)

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "head": "**Hint {k} of 3** for {what}",
        "pattern": "This looks like a known mistake:",
        "read": "Where to read:",
        "next_open": "Reply {cmd} again for hint {n}.",
        "next_locked": "Hint {n} opens after this check has failed on {need} pushes (so far {have}). "
                       "Each push's graph is the best clue in the meantime.",
        "last": "That was the last hint. If you're still stuck, add the `need help` label and the "
                "mentor will look at this PR.",
        "locked": "Hint {n} for {what} opens after this check has failed on {need} pushes (so far "
                  "{have}). Try another change, push, and compare the new graph with the last one.",
        "used_all": "All 3 hints for {what} are used. Add the `need help` label and the mentor will "
                    "look at this PR.",
        "passing": "{what} is passing right now, so there's no hint to give.",
        "none_failing": "No ✗ line matches {arg}. Reply `/hint <task>` with the number of a task "
                        "that has a ✗, for example `/hint 3`.",
        "no_run": "The grader hasn't posted a checklist on this PR yet. Push, wait for it, then ask.",
        "no_text": "This check has no written hint at level {k} yet. Add the `need help` label and "
                   "the mentor will help.",
    },
    "he": {
        "head": "**רמז {k} מתוך 3** עבור {what}",
        "pattern": "זה נראה כמו טעות מוכרת:",
        "read": "איפה לקרוא:",
        "next_open": "הגיבו שוב {cmd} לרמז {n}.",
        "next_locked": "רמז {n} נפתח אחרי שהבדיקה נכשלת ב־{need} דחיפות (עד עכשיו {have}). "
                       "בינתיים, הגרף של כל דחיפה הוא הרמז הכי טוב.",
        "last": "זה היה הרמז האחרון. אם אתם עדיין תקועים, הוסיפו את התווית `need help` והמנטור "
                "יסתכל על ה־PR.",
        "locked": "רמז {n} עבור {what} נפתח אחרי שהבדיקה נכשלת ב־{need} דחיפות (עד עכשיו {have}). "
                  "נסו שינוי נוסף, דחפו, והשוו את הגרף החדש לקודם.",
        "used_all": "כל 3 הרמזים עבור {what} נוצלו. הוסיפו את התווית `need help` והמנטור יסתכל על "
                    "ה־PR.",
        "passing": "{what} עוברת כרגע, אז אין רמז לתת.",
        "none_failing": "אין שורת ✗ שמתאימה ל־{arg}. הגיבו `/hint <task>` עם מספר של משימה שיש "
                        "בה ✗, למשל `/hint 3`.",
        "no_run": "הבודק עוד לא פרסם את רשימת הבדיקה ב־PR הזה. דחפו, חכו לה, ואז בקשו.",
        "no_text": "לבדיקה הזו עוד אין רמז כתוב ברמה {k}. הוסיפו את התווית `need help` והמנטור "
                   "יעזור.",
    },
}


def _t(lang: str, key: str, **kw) -> str:
    return S.get(lang, S["en"])[key].format(**kw)


def resolve_target(view: dict, arg: str) -> tuple[str, dict | None]:
    """Find the check a ``/hint`` refers to. Returns (outcome, check) where outcome is
    ``failing`` | ``passing`` | ``none``."""
    checks = [c for c in view.get("checks", []) if c.get("kind") != "pr"]
    arg = (arg or "").strip()
    if arg:
        by_id = [c for c in checks if c.get("id") == arg]
        if by_id:
            c = by_id[0]
            return ("failing" if c.get("status") in BAD else "passing"), c
        task = [c for c in checks if str(c.get("task")) == arg]
        failing = [c for c in task if c.get("status") in BAD]
        if failing:
            return "failing", failing[0]
        if task:
            return "passing", task[0]
        return "none", None
    failing = [c for c in checks if c.get("status") in BAD]
    return ("failing", failing[0]) if failing else ("none", None)


def hint_text(chapter: Chapter, check: dict, level: int, lang: str, docs_base: str | None) -> tuple[str | None, str | None, bool]:
    """(text, link, is_pattern) for a level. Level 1 is the recognized pattern when there is one."""
    meta = chapter.check(check["id"]) or {}
    if level == 1 and check.get("pattern"):
        pat = (meta.get("patterns") or {}).get(check["pattern"])
        if pat:
            return tr(pat, lang), None, True
    hints = meta.get("hints") or []
    if len(hints) < level:
        return None, None, False
    h = hints[level - 1]
    link = docs_link(docs_base, lang, h.get("link")) if isinstance(h, dict) and h.get("link") else None
    return tr(h, lang), link, False


def decide(state: dict, chapter: Chapter, arg: str, lang: str, at: str,
           docs_base: str | None = None) -> tuple[str, int]:
    """Apply the rules; returns (reply markdown, level given or 0). Mutates ``state`` on a hint."""
    view = state.get("view")
    if not view:
        return _t(lang, "no_run"), 0
    outcome, check = resolve_target(view, arg)
    if outcome == "none":
        return _t(lang, "none_failing", arg=code(arg or "?")), 0
    title = checklist.check_title(check, chapter, lang)
    what = f"{code(check.get('task'))} {title} ({code(check['id'])})" if check.get("task") is not None \
        else f"{title} ({code(check['id'])})"
    if outcome == "passing":
        return _t(lang, "passing", what=what), 0
    current = st.hint_level(state, check["id"])
    nxt = current + 1
    if nxt > 3:
        return _t(lang, "used_all", what=what), 0
    have = st.failed_pushes(state, check["id"])
    if have < GATE[nxt]:
        return _t(lang, "locked", n=nxt, what=what, need=GATE[nxt], have=have), 0
    text, link, is_pattern = hint_text(chapter, check, nxt, lang, docs_base)
    if not text:
        return _t(lang, "no_text", k=nxt), 0
    st.record_hint(state, check["id"], nxt, at)
    cmd = code(f"/hint {check.get('task') if check.get('task') is not None else check['id']}")
    out = [_t(lang, "head", k=nxt, what=what), ""]
    if is_pattern:
        out.append(_t(lang, "pattern"))
    out.append("> " + text.strip().replace("\n", "\n> "))
    if link:
        out += ["", f"{_t(lang, 'read')} {link}"]
    out.append("")
    if nxt >= 3:
        out.append(_t(lang, "last"))
    elif have >= GATE[nxt + 1]:
        out.append(_t(lang, "next_open", cmd=cmd, n=nxt + 1))
    else:
        out.append(_t(lang, "next_locked", n=nxt + 1, need=GATE[nxt + 1], have=have))
    body = "\n".join(out)
    if lang == "he":
        body = '<div dir="rtl">\n\n' + body + "\n\n</div>"
    return body, nxt


def parse_command(body: str) -> tuple[str, str] | None:
    m = CMD_RE.search(body or "")
    if not m:
        return None
    return m.group(1).lower(), m.group(2)


def rerun_latest_grade(gh: GitHub, repo: str, head_sha: str, workflow_name: str = "grade",
                       preferred_run_id: Any = None) -> bool:
    """Re-run the latest real grade run for the PR head so event mode takes effect right away."""
    if preferred_run_id:
        r = gh.request("GET", f"/repos/{repo}/actions/runs/{int(preferred_run_id)}", ok=(404,))
        if isinstance(r, dict) and r.get("head_sha") == head_sha and (r.get("name") or "").lower() == workflow_name:
            gh.request("POST", f"/repos/{repo}/actions/runs/{r['id']}/rerun", {}, ok=(403, 409))
            return True
    runs = gh.get(f"/repos/{repo}/actions/runs", params={"head_sha": head_sha, "per_page": 20})
    for r in (runs or {}).get("workflow_runs", []):
        if (r.get("name") or "").lower() == workflow_name and r.get("event") == "pull_request":
            gh.request("POST", f"/repos/{repo}/actions/runs/{r['id']}/rerun", {}, ok=(403, 409))
            return True
    return False


def reply_marker(comment_id) -> str:
    """Hidden tag on every reply: the course side answers each command once, even when the same
    comment is reported again."""
    return f"<!-- courseauto:reply-to={int(comment_id)} -->\n"


def handle_comment(gh: GitHub, event: dict, course: Course, lang: str, docs_base: str | None = None,
                   repo: str | None = None, roster: dict | None = None,
                   trusted_view: dict | None = None) -> str | None:
    """Handle one issue_comment event. Returns the reply posted (or None if not a command).
    With a ``roster``, only the repo's student, the PR's author or the mentor may use the
    commands: the repos are public, and anyone else's ``/hint`` would use up the student's hints
    (or ``/event-start`` start their clock). When ``trusted_view`` (from the immutable App check
    run) is supplied, chapter and check results are anchored to it so editing the checklist
    comment cannot spoof failing checks or switch chapters."""
    issue = event.get("issue") or {}
    comment = event.get("comment") or {}
    if "pull_request" not in issue:
        return None
    cmd = parse_command(comment.get("body") or "")
    if not cmd:
        return None
    if (comment.get("user") or {}).get("type") == "Bot":
        return None
    repo = repo or (event.get("repository") or {}).get("full_name")
    if roster is not None and not may_act_for_student(
            (comment.get("user") or {}).get("login"), repo, roster,
            also=((issue.get("user") or {}).get("login"),), association=comment.get("author_association")):
        print(f"{(comment.get('user') or {}).get('login')} isn't this PR's student or the mentor; ignored")
        return None
    number = issue["number"]
    tag = reply_marker(comment.get("id")) if comment.get("id") else ""
    existing = gh.find_comment(repo, number, st.CHECKLIST_MARKER)
    state = st.load(existing.get("body") if existing else None)
    if trusted_view and isinstance(trusted_view, dict):
        if trusted_view.get("chapter"):
            state["chapter"] = trusted_view["chapter"]
        state["view"] = trusted_view
    if not existing or not state.get("chapter"):
        reply = _t(lang, "no_run")
        gh.comment(repo, number, tag + reply)
        return reply
    chapter = course.chapter(state["chapter"])
    at = comment.get("created_at") or iso(utcnow())
    name, arg = cmd
    if name == "event-start":
        if event_mod.config(chapter) is None:
            reply = event_mod.S.get(lang, event_mod.S["en"])["not_here"]
        else:
            owner = (event.get("repository") or {}).get("full_name") or repo
            started, ev = event_mod.start(state, chapter, owner, at)
            if started:
                reply = event_mod.started_reply(ev, lang)
            else:
                reply = event_mod.S.get(lang, event_mod.S["en"])["already"].format(t=code(ev.get("startedAt")))
            _rewrite_checklist(gh, repo, number, existing, state, chapter, lang, docs_base)
            if started:
                pr = gh.get(f"/repos/{repo}/pulls/{number}")
                rerun_latest_grade(gh, repo, (pr.get("head") or {}).get("sha", ""),
                                   preferred_run_id=state.get("lastGradeRunId"))
        gh.comment(repo, number, tag + reply)
        return reply
    reply, level = decide(state, chapter, arg, lang, at, docs_base)
    if level:
        _rewrite_checklist(gh, repo, number, existing, state, chapter, lang, docs_base)
    gh.comment(repo, number, tag + reply)
    return reply


def _rewrite_checklist(gh, repo, number, existing, state, chapter, lang, docs_base) -> None:
    view = state.get("view")
    if view:
        body = checklist.render(view, state, chapter, lang, docs_base)
    else:
        body = st.replace(existing["body"], state)
    gh.upsert_comment(repo, number, st.CHECKLIST_MARKER, body, existing)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.hints")
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("comment", help="handle an issue_comment event (/hint, /event-start)")
    p.add_argument("--course-root", default=".course")
    p.add_argument("--student-root", default=".")
    p.add_argument("--event", default=None)
    args = ap.parse_args(argv)
    event = load_event(args.event)
    lang = load_course_yml(Path(args.student_root) / "course.yml")["language"]
    gh = GitHub.from_env("GITHUB_TOKEN")
    reply = handle_comment(gh, event, Course(args.course_root), lang,
                           docs_base_from_env(), os.environ.get("GITHUB_REPOSITORY"), load_roster(args.course_root))
    print(reply or "not a course command; nothing to do")
    return 0


if __name__ == "__main__":
    run_cli(main)
