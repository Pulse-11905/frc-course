"""Check the docs sources for the things MkDocs can't: run it before `mkdocs build --strict`.

    python tools/check_docs.py

Errors (exit 1):
  - a page in docs/en/ with no twin in docs/he/, or the other way round;
  - a chapter with no page, or missing from the course map or the nav in mkdocs.yml;
  - a written chapter page (one without the "being written" note) missing a required section id:
    task-1 … task-N, proof, grader-checks, peer-review; or EN and HE with different section ids;
  - when chapters/<folder>/chapter.yml exists: a task with no task-N section, a check id missing
    from the page's "What the grader checks" table, or a hint link whose page or #anchor doesn't
    exist in both languages;
  - the course robot page out of date with robot-spec.yml.

Reported, not errors: Hebrew pages still waiting for a human check, and placeholder chapters.
The rules are in docs/CHAPTER-PAGE-GUIDE.md.
"""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

import yaml

COURSE = Path(__file__).resolve().parent.parent
DOCS = COURSE / "docs"
LANGS = ("en", "he")

# DESIGN.md §2, in course order. chapters/order.yml is the source once it exists.
CHAPTER_FOLDERS = [
    "ch0_1", "ch1_1", "ch1_2", "ch1_3", "ch1_4", "pro", "ch1_5", "ch1_6", "robot_prep", "m1",
    "ch1_7", "ch2_1", "ch2_2", "ch2_3", "ch2_4", "ch2_5", "m2", "ch3_1", "ch3_2", "ch3_3", "m3",
    "ch4_1", "ch4_2", "ch4_3", "ch4_4", "ch4_5", "m4", "ch5_1", "ch5_2", "ch5_3", "ch5_4",
]

MT_MARK = re.compile(r"^!!! \w+ mt\b", re.M)
PLACEHOLDER_MARK = re.compile(r"^!!! \w+ being-written\b", re.M)
ANCHOR = re.compile(r"\{:?[^}\n]*?#([A-Za-z0-9_-]+)[^}\n]*\}|\bid=\"([A-Za-z0-9_-]+)\"")
REQUIRED = ("proof", "grader-checks", "peer-review")

errors: list[str] = []
notes: list[str] = []


def error(msg: str) -> None:
    errors.append(msg)


def anchors(text: str) -> set[str]:
    return {a or b for a, b in ANCHOR.findall(text)}


def section(text: str, anchor: str) -> str:
    """The text of the section whose heading has {#anchor}, up to the next heading of its level."""
    m = re.search(rf"^(#+) .*\{{#{re.escape(anchor)}\}}.*$", text, re.M)
    if not m:
        return ""
    level = len(m.group(1))
    rest = text[m.end():]
    end = re.search(rf"^#{{1,{level}}} ", rest, re.M)
    return rest[: end.start()] if end else rest


def chapter_folders() -> list[str]:
    order = COURSE / "chapters" / "order.yml"
    if not order.exists():
        return CHAPTER_FOLDERS
    found: list[str] = []

    def walk(node: object) -> None:
        if isinstance(node, dict):
            if isinstance(node.get("folder"), str):
                found.append(node["folder"])
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    walk(yaml.safe_load(order.read_text(encoding="utf-8")))
    if not found:
        notes.append("chapters/order.yml has no `folder:` entries; using the DESIGN.md list")
        return CHAPTER_FOLDERS
    return found


def pages(lang: str) -> set[str]:
    root = DOCS / lang
    return {p.relative_to(root).as_posix() for p in root.rglob("*.md")}


def check_pairs() -> None:
    en, he = pages("en"), pages("he")
    for path in sorted(en - he):
        error(f"docs/en/{path} has no Hebrew twin docs/he/{path}")
    for path in sorted(he - en):
        error(f"docs/he/{path} has no English twin docs/en/{path}")
    waiting = sorted(p for p in he if MT_MARK.search((DOCS / "he" / p).read_text(encoding="utf-8")))
    if waiting:
        notes.append(f"{len(waiting)} of {len(he)} Hebrew pages are waiting for a human check")


def check_chapter_list(folders: list[str]) -> None:
    mkdocs = (COURSE / "mkdocs.yml").read_text(encoding="utf-8")
    placeholders = []
    for folder in folders:
        for lang in LANGS:
            page = DOCS / lang / "chapters" / f"{folder}.md"
            if not page.exists():
                error(f"missing chapter page docs/{lang}/chapters/{folder}.md")
            course_map = (DOCS / lang / "course-map.md").read_text(encoding="utf-8")
            if f"(chapters/{folder}.md)" not in course_map:
                error(f"docs/{lang}/course-map.md doesn't link chapters/{folder}.md")
        if f"chapters/{folder}.md" not in mkdocs:
            error(f"mkdocs.yml nav doesn't list chapters/{folder}.md")
        en_page = DOCS / "en" / "chapters" / f"{folder}.md"
        if en_page.exists() and PLACEHOLDER_MARK.search(en_page.read_text(encoding="utf-8")):
            placeholders.append(folder)
    if placeholders:
        notes.append(f"{len(placeholders)} of {len(folders)} chapter pages are placeholders")


def check_chapter_page(folder: str) -> None:
    texts = {}
    for lang in LANGS:
        page = DOCS / lang / "chapters" / f"{folder}.md"
        if not page.exists():
            return
        texts[lang] = page.read_text(encoding="utf-8")
    if PLACEHOLDER_MARK.search(texts["en"]):
        return
    found = {lang: anchors(text) for lang, text in texts.items()}
    for lang in LANGS:
        where = f"docs/{lang}/chapters/{folder}.md"
        if PLACEHOLDER_MARK.search(texts[lang]):
            error(f"{where} is still a placeholder but the English page is written")
            continue
        for anchor in REQUIRED:
            if anchor not in found[lang]:
                error(f"{where} has no {{#{anchor}}} section")
        if "task-1" not in found[lang]:
            error(f"{where} has no {{#task-1}} section")
    if found["en"] != found["he"]:
        only_en = sorted(found["en"] - found["he"])
        only_he = sorted(found["he"] - found["en"])
        error(f"chapters/{folder}.md: section ids differ between EN and HE "
              f"(only EN: {only_en}, only HE: {only_he})")

    spec_path = COURSE / "chapters" / folder / "chapter.yml"
    if not spec_path.exists():
        return
    spec = yaml.safe_load(spec_path.read_text(encoding="utf-8")) or {}
    for task in spec.get("tasks", []) or []:
        anchor = f"task-{task.get('n')}"
        for lang in LANGS:
            if anchor not in found[lang]:
                error(f"docs/{lang}/chapters/{folder}.md has no {{#{anchor}}} (chapter.yml task "
                      f"{task.get('n')})")
    for check in spec.get("checks", []) or []:
        cid = str(check.get("id"))
        for lang in LANGS:
            if f"`{cid}`" not in section(texts[lang], "grader-checks"):
                error(f"docs/{lang}/chapters/{folder}.md: check `{cid}` isn't in the "
                      f"grader-checks table")
        for hint in check.get("hints", []) or []:
            link = (hint or {}).get("link") if isinstance(hint, dict) else None
            if link:
                check_link(link, f"chapters/{folder}/chapter.yml check {cid}")


def check_link(link: str, where: str) -> None:
    """A docs link as chapter.yml writes it: a path under docs/<lang>/, with an optional #anchor."""
    path, _, anchor = link.partition("#")
    for lang in LANGS:
        page = DOCS / lang / path
        if not page.exists():
            error(f"{where}: hint link {link} -> docs/{lang}/{path} doesn't exist")
        elif anchor and anchor not in anchors(page.read_text(encoding="utf-8")):
            error(f"{where}: hint link {link} -> no #{anchor} in docs/{lang}/{path}")


def check_robot_page() -> None:
    result = subprocess.run(
        [sys.executable, str(COURSE / "tools" / "render_robot_spec.py"), "--check"],
        capture_output=True, text=True, encoding="utf-8",
    )
    if result.returncode != 0:
        error((result.stdout + result.stderr).strip() or "the robot page is out of date")


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    folders = chapter_folders()
    check_pairs()
    check_chapter_list(folders)
    for folder in folders:
        check_chapter_page(folder)
    check_robot_page()
    for note in notes:
        print(f"note: {note}")
    for msg in errors:
        print(f"error: {msg}")
    print(f"{len(errors)} error(s)")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
