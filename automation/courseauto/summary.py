"""The closing comment on a merged chapter PR (plan 09 §7): what they proved, the graphs,
hints used, and the "on robot" mark status (milestones). It's also the mentor page's entry.

CLI (local runs; in the course, ``courseauto.ops`` does this after the unlock)::

    python -m courseauto.summary post --course-root .course --student-root .
"""

from __future__ import annotations

import argparse
import os
from pathlib import Path

from . import state as st
from .chapters import Chapter, Course
from .checklist import check_title
from .common import code, load_course_yml, load_event, run_cli, tr
from .gh import GitHub

MARKER = "<!-- courseauto:summary -->"

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "head": "### Chapter {id} done — {title}",
        "proved": "**What you proved:**",
        "graphs": "**Graphs:**",
        "hints": "**Hints used:**",
        "no_hints": "none",
        "hint_item": "{check}: up to hint {k}",
        "pushes": "**Pushes:** {n} ({bad} with a ✗)",
        "robot_yes": "**On robot:** ✓ {label}",
        "robot_no": "**On robot:** not yet. Whenever the robot is ready, open a \"Robot run\" issue "
                    "with the zipped self-test log (optional, never blocks).",
        "review": "A teammate will review this PR, and the AI leaves advice on your proof. "
                  "Neither blocks you.",
    },
    "he": {
        "head": "### פרק {id} הושלם — {title}",
        "proved": "**מה הוכחתם:**",
        "graphs": "**גרפים:**",
        "hints": "**רמזים שנוצלו:**",
        "no_hints": "אין",
        "hint_item": "{check}: עד רמז {k}",
        "pushes": "**דחיפות:** {n} ({bad} עם ✗)",
        "robot_yes": "**על הרובוט:** ✓ {label}",
        "robot_no": "**על הרובוט:** עוד לא. כשהרובוט מוכן, פתחו issue מסוג \"Robot run\" עם לוג "
                    "הבדיקה העצמית מכווץ (רשות, אף פעם לא חוסם).",
        "review": "חבר או חברה לצוות יעשו review ל־PR הזה, וה־AI ישאיר עצות על ההוכחה. אף אחד "
                  "מהם לא חוסם אתכם.",
    },
}


def render(chapter: Chapter, state: dict, lang: str, on_robot: bool | None = None) -> str:
    t = S.get(lang, S["en"])
    out = [MARKER, t["head"].format(id=chapter.id, title=chapter.title(lang)), ""]
    proved = tr(chapter.data.get("summary"), lang)
    if proved:
        out += [t["proved"] + " " + proved, ""]
    view = state.get("view") or {}
    graphs = [c for c in view.get("checks", []) if c.get("graphUrl")]
    if graphs:
        out.append(t["graphs"])
        for c in graphs:
            sym = "✓" if c.get("status") == "pass" else "?"
            out.append(f"- {sym} {check_title(c, chapter, lang)}: [{'graph' if lang == 'en' else 'גרף'}]({c['graphUrl']})")
        out.append("")
    hints = state.get("hints") or {}
    if hints:
        items = [t["hint_item"].format(check=code(k), k=v) for k, v in sorted(hints.items())]
        out.append(t["hints"] + " " + "; ".join(items))
    else:
        out.append(t["hints"] + " " + t["no_hints"])
    out.append("")
    out.append(t["pushes"].format(n=code(st.pushes(state)), bad=code(st.bad_pushes(state))))
    out.append("")
    if chapter.milestone:
        out.append(t["robot_yes"].format(label=code(f"on-robot:{chapter.id}")) if on_robot else t["robot_no"])
        out.append("")
    out.append(t["review"])
    body = "\n".join(out)
    if lang == "he":
        body = MARKER + '\n<div dir="rtl">\n\n' + body.replace(MARKER + "\n", "", 1) + "\n\n</div>"
    return body


def has_on_robot(gh: GitHub, repo: str, milestone: str) -> bool:
    issues = gh.get(f"/repos/{repo}/issues", params={"labels": f"on-robot:{milestone}", "state": "all", "per_page": 1})
    return bool(issues)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.summary")
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("post")
    p.add_argument("--course-root", default=".course")
    p.add_argument("--student-root", default=".")
    p.add_argument("--event", default=None)
    args = ap.parse_args(argv)
    event = load_event(args.event)
    pr = event.get("pull_request") or {}
    if not pr.get("merged"):
        print("PR not merged; no summary")
        return 0
    repo = os.environ.get("GITHUB_REPOSITORY")
    gh = GitHub.from_env("GITHUB_TOKEN")
    lang = load_course_yml(Path(args.student_root) / "course.yml")["language"]
    post(gh, repo, pr, Course(args.course_root), lang)
    return 0


def post(gh: GitHub, repo: str, pr: dict, course: Course, lang: str) -> str | None:
    """Upsert the summary comment on a merged PR from its checklist state."""
    c = gh.find_comment(repo, pr["number"], st.CHECKLIST_MARKER)
    state = st.load(c.get("body") if c else None)
    if not state.get("chapter"):
        print("no checklist state on this PR; no summary")
        return None
    chapter = course.chapter(state["chapter"])
    on_robot = has_on_robot(gh, repo, chapter.id) if chapter.milestone else None
    body = render(chapter, state, lang, on_robot)
    gh.upsert_comment(repo, pr["number"], MARKER, body)
    return body


if __name__ == "__main__":
    run_cli(main)
