"""Render the grader's PR checklist comment from results.json folders, the way a PR would show it.

For chapter builders proving a chapter end to end (AUTHORING.md step 7): no GitHub needed.

    PYTHONPATH=automation python tools/render_checklist.py --chapter 1.1 --public <out> [--hidden <out>]
        [--lang en|he] [--pr-body FILE] [--docs-base URL]

PR-side lines (pain boxes, proof, AI box) are added when --pr-body is given (e.g. the chapter's
rendered PR template, filled in or not); allowed files and commits need a real PR and are left out.
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "automation"))

from courseauto import checklist, grade, prchecks  # noqa: E402
from courseauto import state as st  # noqa: E402
from courseauto.chapters import Course  # noqa: E402


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("--chapter", required=True)
    ap.add_argument("--public", required=True)
    ap.add_argument("--hidden")
    ap.add_argument("--lang", default="en")
    ap.add_argument("--pr-body")
    ap.add_argument("--docs-base", default="https://example.github.io/course")
    args = ap.parse_args()
    course = Course(ROOT)
    chapter = course.chapter(args.chapter)
    view = grade.build_view(course, chapter.id, args.public, args.hidden)
    if args.pr_body:
        body = Path(args.pr_body).read_text(encoding="utf-8")
        boxes = prchecks.parse_checkboxes(body)
        entries = prchecks.pain_checks(chapter, boxes)
        entries.append(prchecks.ai_check(chapter, boxes))
        entries.append(prchecks.proof_check(chapter, body, view.get("checks", []) + entries))
        view["prChecks"] = entries
    print(checklist.render(view, st.new_state(chapter.id), chapter, args.lang, args.docs_base, include_state=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
