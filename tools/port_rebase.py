"""Carry a chapter written on the 2026 stack onto the 2027 port by a 3-way merge per file
(PORTING.md §4 step 1).

    python tools/port_rebase.py --chapter 2.1 [--from main] [--template ../portmain-template]
        [--parts materials,reference,wrong] [--dry-run]

A chapter's overlay files (materials/, reference/, wrong/<name>/) are mostly edits of a file an
earlier layer already has (the template's, or an earlier chapter's reference). Copying the 2026
overlay over the port would throw away what the port changed in that file (renames, kG, deadband
lines, ...). So for every overlay file this takes

    base   = the file as the 2026 stack had it just before this layer (--from: course and template)
    theirs = the 2026 overlay file (--from)
    ours   = the file as the PORT has it just before this layer (this working tree + --template)

and writes `git merge-file ours base theirs` into the overlay: the chapter's edits replayed on the
port's file. A file no earlier layer has (new in this chapter) is copied as is. Layers are done in
assembly order (materials, then reference, then each wrong), each on the result of the one before.
Conflicts are left marked (`<<<<<<< port` / `>>>>>>> 2026`) and listed; fix them by hand. Then run
tools/port2027.py on the chapter (the merged-in 2026 lines still say edu.wpi.first, CANBus-less
constructors, ...) and the course build's spotlessApply. Binary files (a .wpilog) are copied from
--from untouched: regenerate them on 2027 (PORTING.md §4 step 5).

The "before this layer" rule is courseauto.assemble's: template + (materials + reference) of every
earlier chapter in order.yml (Pro only for Pro itself) + this chapter's materials (for reference
and wrongs). A wrong is written as the reference with a mistake planted, so for a wrong the
chapter's own reference counts as the layer below (base = the 2026 reference, ours = the port's).
"""
from __future__ import annotations

import argparse
import pathlib
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "automation"))
from courseauto.chapters import Course  # noqa: E402

META = {"WRONG.yml", "WRONG.yaml", "README.md", "README.txt", "README"}


def git_show(repo: pathlib.Path, ref: str, path: str) -> bytes | None:
    r = subprocess.run(["git", "-C", str(repo), "show", f"{ref}:{path}"], capture_output=True)
    return r.stdout if r.returncode == 0 else None


def git_ls(repo: pathlib.Path, ref: str, path: str) -> list[str]:
    r = subprocess.run(["git", "-C", str(repo), "ls-tree", "-r", "--name-only", ref, "--", path],
                       capture_output=True, text=True)
    return [l for l in r.stdout.splitlines() if l]


def default_template() -> pathlib.Path:
    for p in (ROOT.parent / f"{ROOT.name}-template", ROOT.parent / "template"):
        if (p / "build.gradle").is_file():
            return p
    return ROOT.parent / "template"


def is_binary(b: bytes) -> bool:
    return b"\0" in b[:8192]


class Side:
    """One stack's files: the 2026 one read from a git ref, the port's from the working trees."""

    def __init__(self, course_root, template_root, ref=None):
        self.course, self.template, self.ref = course_root, template_root, ref

    def read(self, layer_dir: str | None, rel: str) -> bytes | None:
        if layer_dir is None:  # the template
            if self.ref:
                return git_show(self.template, self.ref, rel)
            p = self.template / rel
        else:
            if self.ref:
                return git_show(self.course, self.ref, f"{layer_dir}/{rel}")
            p = self.course / layer_dir / rel
        return p.read_bytes() if p.is_file() else None


def prior_layers(course: Course, cid: str, part: str) -> list[str | None]:
    """Layer dirs (course-relative; None = template) applied before ``part`` of chapter ``cid``."""
    out: list[str | None] = [None]
    for e in course.before(cid, pro=(cid == "pro")):
        f = course.chapter(e).folder
        out += [f"chapters/{f}/materials", f"chapters/{f}/reference"]
    if part != "materials":
        out.append(f"chapters/{course.chapter(cid).folder}/materials")
    return out


def lookup(side: Side, layers: list[str | None], rel: str) -> bytes | None:
    for layer in reversed(layers):
        b = side.read(layer, rel)
        if b is not None:
            return b
    return None


def merge(ours: bytes, base: bytes, theirs: bytes) -> tuple[bytes, int]:
    with tempfile.TemporaryDirectory() as td:
        td = pathlib.Path(td)
        for n, b in (("port", ours), ("base", base), ("2026", theirs)):
            (td / n).write_bytes(b)
        r = subprocess.run(["git", "merge-file", "-p", "-L", "port", "-L", "2026 base", "-L", "2026",
                            str(td / "port"), str(td / "base"), str(td / "2026")], capture_output=True)
        return r.stdout, r.returncode


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--chapter", required=True)
    ap.add_argument("--from", dest="ref", default="main", help="the 2026 ref, in both repos (default main)")
    ap.add_argument("--template", type=pathlib.Path, default=None,
                    help="the port's template checkout (default: <this>-template beside, else ../template); "
                         "--from is read from the same repo")
    ap.add_argument("--parts", default="materials,reference,wrong")
    ap.add_argument("--dry-run", action="store_true")
    a = ap.parse_args(argv)
    template = (a.template or default_template()).resolve()
    course = Course(ROOT)
    ch = course.chapter(a.chapter)
    old, port = Side(ROOT, template, a.ref), Side(ROOT, template, None)
    cdir = f"chapters/{ch.folder}"

    parts = []
    for p in a.parts.split(","):
        if p == "wrong":
            names = sorted({f.split("/")[3] for f in git_ls(ROOT, a.ref, f"{cdir}/wrong/")})
            parts += [("wrong", f"{cdir}/wrong/{n}") for n in names]
        else:
            parts.append((p, f"{cdir}/{p}"))

    conflicts, n = [], 0
    for part, layer in parts:
        layers = prior_layers(course, ch.id, part)
        for path in git_ls(ROOT, a.ref, layer + "/"):
            rel = path[len(layer) + 1:]
            if part == "wrong" and rel in META:
                continue
            theirs = git_show(ROOT, a.ref, path)
            # A wrong is the reference with a mistake planted: diff it against the reference.
            search = layers + [f"{cdir}/reference"] if part == "wrong" else layers
            base, ours = lookup(old, search, rel), lookup(port, search, rel)
            dest = ROOT / path
            if is_binary(theirs) or base is None or ours is None:
                out, rc = theirs, 0
                how = "binary, copied" if is_binary(theirs) else ("new file" if base is None else "gone on the port?")
            elif base == theirs:
                out, rc, how = ours, 0, "unchanged from the layer below"
            else:
                out, rc = merge(ours, base, theirs)
                how = f"{rc} CONFLICT(S)" if rc else "merged"
            n += 1
            if rc:
                conflicts.append(path)
            print(f"{how:>30}  {path}")
            if not a.dry_run:
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(out)
    print(f"{n} file(s); {len(conflicts)} with conflicts" + (":" if conflicts else ""))
    for c in conflicts:
        print("  " + c)
    print("next: python tools/port2027.py " + cdir + " grader/src/main/java/frccourse/scenarios/" + ch.folder
          + ", fix the conflicts, then ./gradlew spotlessApply")
    return 1 if conflicts else 0


if __name__ == "__main__":
    sys.exit(main())
