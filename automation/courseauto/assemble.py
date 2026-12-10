"""Build a student repo state on disk from the template + chapter overlays (DESIGN §3).

    python -m courseauto.assemble --upto 1.2 --stage start|reference [--wrong <name>] --out <dir>
        [--course-root .] [--template ../template] [--pro] [--force]

"Start of chapter N"  = template + for each earlier chapter (materials + reference) + N's materials.
"Reference at N"      = start + N's reference.
"Wrong <name> at N"   = start + N's ``wrong/<name>/`` (its WRONG.yml / README are not copied).
Optional chapters (Pro) are layered in only with ``--pro``. Missing chapters are a clear error,
except the ones in ``TEMP_SKIP_UNWRITTEN`` (temporary, see there).
"""

from __future__ import annotations

import argparse
import shutil
import sys
from pathlib import Path

from .chapters import Course
from .common import DEFAULT_TEMPLATE_ROOT, CourseError, load_yaml, run_cli

IGNORE_DIRS = {".git", "build", ".gradle", "bin", "out", "__pycache__"}
WRONG_META = {"WRONG.yml", "WRONG.yaml", "README.md", "README.txt", "README"}

# TEMPORARY (INTEGRATION-NOTES.md, "5.1 and 5.2 on main"): Phase 5 landed on main before Phases 3
# and 4, so the states of 5.1 and later are assembled without them. Each chapter listed here is
# left out of a state while it isn't written (no chapters/<folder>/chapter.yml), with a warning;
# a written one is layered in as usual, and the target chapter itself is never skipped. Delete
# this set (and its use in layers()) once Phases 3 and 4 are on main.
TEMP_SKIP_UNWRITTEN = frozenset({"3.1", "3.2", "3.3", "M3", "4.1", "4.2", "4.3", "4.4", "4.5", "M4"})


def overlay(src: Path, dest: Path, skip_names: set[str] = frozenset()) -> list[str]:
    """Copy every file under ``src`` onto ``dest`` (overwriting). Returns relative paths copied."""
    copied = []
    for p in sorted(src.rglob("*")):
        rel = p.relative_to(src)
        if any(part in IGNORE_DIRS for part in rel.parts):
            continue
        if p.is_dir() or (len(rel.parts) == 1 and p.name in skip_names):
            continue
        target = dest / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(p, target)
        copied.append(rel.as_posix())
    return copied


def template_files(template: Path) -> list[str] | None:
    """The template's files as git sees them (tracked + new, minus .gitignore'd), or None when
    it isn't a git checkout. A template working copy that has been built or simulated holds
    ctre_sim/, logs/, networktables.json, ...: those must not leak into assembled states."""
    import subprocess
    if not (template / ".git").exists():
        return None
    try:
        r = subprocess.run(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                           cwd=template, capture_output=True, check=False)
    except OSError:
        return None
    if r.returncode != 0:
        return None
    return [p for p in r.stdout.decode("utf-8").split("\0") if p and (template / p).is_file()]


def copy_template(template: Path, dest: Path) -> None:
    files = template_files(template)
    if files is None:
        overlay(template, dest)
        return
    for rel in files:
        target = dest / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(template / rel, target)


def layers(course: Course, upto: str, stage: str, wrong: str | None = None,
           pro: bool = False) -> list[tuple[str, Path]]:
    """The ordered overlays (label, dir) for a state. Raises CourseError on anything missing."""
    if stage not in ("start", "reference"):
        raise CourseError("--stage must be start or reference")
    if wrong and stage != "start":
        raise CourseError("--wrong goes on top of the start state; use --stage start")
    target = course.chapter(upto)
    out: list[tuple[str, Path]] = []
    for cid in course.before(upto, pro) + [upto]:
        ch = course.chapter(cid)
        if not ch.exists and cid != upto and cid in TEMP_SKIP_UNWRITTEN:
            print(f"assemble: leaving out unwritten chapter {cid} (TEMP_SKIP_UNWRITTEN)", file=sys.stderr)
            continue
        if not ch.exists:
            raise CourseError(f"chapter {cid} ({ch.folder}) isn't written yet: chapters/{ch.folder}/chapter.yml "
                              f"is missing, so the state at {upto} can't be assembled")
        mats = ch.path / "materials"
        if mats.is_dir():
            out.append((f"{cid} materials", mats))
        if cid != upto or stage == "reference":
            ref = ch.path / "reference"
            if not ref.is_dir():
                raise CourseError(f"chapter {cid} has no reference/ overlay (chapters/{ch.folder}/reference)")
            out.append((f"{cid} reference", ref))
    if wrong:
        w = target.path / "wrong" / wrong
        if not w.is_dir():
            have = sorted(p.name for p in (target.path / "wrong").glob("*") if p.is_dir()) \
                if (target.path / "wrong").is_dir() else []
            raise CourseError(f"chapter {upto} has no wrong solution {wrong!r} (have: {', '.join(have) or 'none'})")
        out.append((f"{upto} wrong/{wrong}", w))
    return out


def wrong_names(course: Course, chapter_id: str) -> list[str]:
    ch = course.chapter(chapter_id)
    d = ch.path / "wrong" if ch.path else None
    return sorted(p.name for p in d.iterdir() if p.is_dir()) if d and d.is_dir() else []


def wrong_meta(course: Course, chapter_id: str, name: str) -> dict:
    p = course.chapter(chapter_id).path / "wrong" / name / "WRONG.yml"
    return (load_yaml(p) or {}) if p.exists() else {}


def assemble(course: Course, template: Path, upto: str, stage: str, out: Path, wrong: str | None = None,
             pro: bool = False, force: bool = False) -> list[str]:
    template = Path(template)
    out = Path(out)
    if not template.is_dir() or not any(p for p in template.iterdir() if p.name != ".git"):
        raise CourseError(f"template repo not found or empty: {template}")
    plan = layers(course, upto, stage, wrong, pro)
    if out.exists() and any(out.iterdir()):
        if not force:
            raise CourseError(f"{out} is not empty (use --force to replace it)")
        shutil.rmtree(out)
    out.mkdir(parents=True, exist_ok=True)
    copy_template(template, out)
    applied = ["template"]
    for label, d in plan:
        overlay(d, out, WRONG_META if "wrong/" in label else frozenset())
        # materials may ship a Hebrew PR template; `materials` delivers one of the two, never both
        (out / ".github" / "pull_request_template.he.md").unlink(missing_ok=True)
        applied.append(label)
    return applied


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.assemble")
    ap.add_argument("--upto", required=True)
    ap.add_argument("--stage", choices=["start", "reference"], default="reference")
    ap.add_argument("--wrong", default=None)
    ap.add_argument("--out", required=True)
    ap.add_argument("--course-root", default=None)
    ap.add_argument("--template", default=str(DEFAULT_TEMPLATE_ROOT))
    ap.add_argument("--pro", action="store_true")
    ap.add_argument("--force", action="store_true")
    args = ap.parse_args(argv)
    applied = assemble(Course(args.course_root), Path(args.template), args.upto, args.stage, Path(args.out),
                       args.wrong, args.pro, args.force)
    print("assembled " + args.out + ": " + " + ".join(applied))
    return 0


if __name__ == "__main__":
    run_cli(main)
