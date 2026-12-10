"""Chapter 5.4's season-upgrade kit: make it from two robot projects, apply it, list what broke.

The upgrade is data, never hard-coded. A kit says what a robot project on the *from* stack must
change to be on the *to* stack, and the course makes it from two copies of its own template:

    cd course
    python tools/upgrade_kit.py make --from <old template> --to <new template> \
        [--changes chapters/ch5_4/kits/<name>/CHANGES.md] [--out chapters/ch5_4/materials/upgrade]

writes into ``--out`` (the chapter's materials by default, so students get it as ``upgrade/``):

* ``kit.yml``     the pins on both sides (GradleRIO plugin and version, Java, Gradle wrapper,
                  WPILib install year, ``.wpilib`` project year, every vendordep by uuid) and the
                  vendordeps to remove. The grader's ``5.4.1-versions`` check reads this file.
* ``vendordeps/`` every vendordep of the new stack, whole files.
* ``files/``      build files that differ (``build.gradle``, ``settings.gradle``, the wrapper's
                  properties), whole, at their repo paths.
* ``KIT.md``      the student's page: from/to table, what to copy, and the API changes from
                  ``--changes`` (the course's own findings, see ``breaks`` below).

The two other commands are for the course author, to rehearse a kit on a real student repo (the
start of chapter 5.4 assembled on the old course) before the season:

    python tools/upgrade_kit.py apply  --repo <copy of a student repo> [--kit <kit dir>]
    <build it with the new toolchain, e.g. gradlew compileJava > build.log>
    python tools/upgrade_kit.py breaks --log build.log --repo <the repo> [--top 15]

``apply`` does exactly what the chapter page tells students to do by hand. ``breaks`` groups the
compiler errors by file and by kind (missing package, missing symbol, other) and marks which
files are behind the IO seam (``seam:`` globs in chapters/ch5_4/chapter.yml): the raw material
for the kit's CHANGES.md.

stdlib + PyYAML only.
"""

from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
from collections import Counter, defaultdict
from pathlib import Path

import yaml

COURSE = Path(__file__).resolve().parent.parent
CHAPTER = COURSE / "chapters" / "ch5_4"
DEFAULT_KIT = CHAPTER / "materials" / "upgrade"

# The build files a kit may replace whole (repo-relative). The .wpilib preferences are not one of
# them: they hold the team number, so only their projectYear is a pin.
BUILD_FILES = ["build.gradle", "settings.gradle", "gradle/wrapper/gradle-wrapper.properties"]

GRADLERIO = re.compile(r"""id\s+["']([\w.]*GradleRIO)["']\s+version\s+["']([^"']+)["']""")
JAVA = re.compile(r"JavaVersion\.VERSION_(\d+)")
GRADLE = re.compile(r"distributionUrl=.*gradle-([\w.\-]+?)-(?:bin|all)\.zip")
INSTALL_YEAR = re.compile(r"""String\s+(?:frc|wpilib)Year\s*=\s*['"]([^'"]+)['"]""")


def _read(p: Path) -> str | None:
    return p.read_text(encoding="utf-8") if p.is_file() else None


def _first(rx: re.Pattern, text: str | None, group: int = 1) -> str | None:
    m = rx.search(text or "")
    return m.group(group) if m else None


def vendordeps(project: Path) -> list[dict]:
    out = []
    for f in sorted((project / "vendordeps").glob("*.json")):
        j = json.loads(f.read_text(encoding="utf-8"))
        out.append({"uuid": j.get("uuid"), "name": j.get("name"), "version": j.get("version"),
                    "file": f.name})
    return out


def pins(project: Path) -> dict:
    """What a robot project is built with. The grader (ch5_4 Scenarios) reads the same things."""
    gradle = _read(project / "build.gradle")
    prefs = _read(project / ".wpilib" / "wpilib_preferences.json")
    return {
        "gradlerio": {"plugin": _first(GRADLERIO, gradle, 1), "version": _first(GRADLERIO, gradle, 2)},
        "java": _first(JAVA, gradle),
        "gradle": _first(GRADLE, _read(project / "gradle" / "wrapper" / "gradle-wrapper.properties")),
        "wpilibYear": _first(INSTALL_YEAR, _read(project / "settings.gradle")),
        "projectYear": json.loads(prefs).get("projectYear") if prefs else None,
        "vendordeps": vendordeps(project),
    }


def make(src: Path, dst: Path, out: Path, changes: Path | None) -> int:
    a, b = pins(src), pins(dst)
    for side, p in (("--from", a), ("--to", b)):
        if not p["gradlerio"]["version"]:
            print(f"{side}: no GradleRIO plugin in build.gradle", file=sys.stderr)
            return 2
    keep = {d["uuid"] for d in b["vendordeps"]}
    remove = [{k: d[k] for k in ("uuid", "name", "file")} for d in a["vendordeps"] if d["uuid"] not in keep]
    files = [f for f in BUILD_FILES if (dst / f).is_file() and _read(src / f) != _read(dst / f)]

    out.mkdir(parents=True, exist_ok=True)
    for d in ("vendordeps", "files"):
        if (out / d).exists():
            shutil.rmtree(out / d)
    (out / "vendordeps").mkdir()
    for d in b["vendordeps"]:
        shutil.copyfile(dst / "vendordeps" / d["file"], out / "vendordeps" / d["file"])
    for f in files:
        (out / "files" / f).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(dst / f, out / "files" / f)

    kit = {"from": a, "to": b, "remove": remove, "files": files}
    head = ("# The season's upgrade kit (chapter 5.4). Generated by tools/upgrade_kit.py make: don't edit\n"
            "# by hand. The grader's 5.4.1-versions check compares a robot project with `to` and `remove`.\n")
    (out / "kit.yml").write_text(head + yaml.safe_dump(kit, sort_keys=False, allow_unicode=True),
                                 encoding="utf-8", newline="\n")
    notes = changes.read_text(encoding="utf-8").strip() if changes else None
    (out / "KIT.md").write_text(kit_md(kit, notes), encoding="utf-8", newline="\n")
    print(f"wrote {out}: {len(b['vendordeps'])} vendordeps, {len(remove)} to remove, files {files or 'none'}")
    return 0


def kit_md(kit: dict, notes: str | None) -> str:
    a, b = kit["from"], kit["to"]
    rows = [("GradleRIO plugin", f"`{a['gradlerio']['plugin']}` {a['gradlerio']['version']}",
             f"`{b['gradlerio']['plugin']}` {b['gradlerio']['version']}"),
            ("Java", a["java"], b["java"]), ("Gradle (wrapper)", a["gradle"], b["gradle"]),
            ("WPILib install folder (`settings.gradle`)", a["wpilibYear"], b["wpilibYear"]),
            ("`.wpilib` projectYear", a["projectYear"], b["projectYear"])]
    old = {d["uuid"]: d for d in a["vendordeps"]}
    for d in b["vendordeps"]:
        o = old.get(d["uuid"])
        rows.append((f"vendordep {d['name']}", f"{o['version']} (`{o['file']}`)" if o else "(new)",
                     f"{d['version']} (`{d['file']}`)"))
    for d in kit["remove"]:
        rows.append((f"vendordep {d['name']}", f"`{d['file']}`", "(remove)"))
    same = all(x == y for _, x, y in rows)
    lines = [
        "# The season's upgrade kit",
        "",
        "Chapter 5.4. Generated by the course from its own template, before and after its upgrade: the",
        "grader's `5.4.1-versions` check reads `kit.yml` from the course, not from your repo.",
        "",
        "| What | From | To |",
        "|---|---|---|",
        *[f"| {w} | {x} | {y} |" for w, x, y in rows],
        "",
        "## Apply it",
        "",
        "1. `vendordeps/`: copy each file over the one in your `vendordeps/` with the same `uuid` (the",
        "   file name may change). Copy whole files: a vendordep pins every artifact, not just its",
        "   `version` line.",
    ]
    if kit["remove"]:
        lines.append("2. Delete the vendordeps marked \"(remove)\" above.")
    else:
        lines.append("2. Nothing to remove.")
    if kit["files"]:
        lines.append("3. `files/`: replace these with the kit's copies (if you changed one, redo your change on")
        lines.append("   the new file): " + ", ".join(f"`{f}`" for f in kit["files"]) + ".")
    else:
        lines.append("3. No build file changes: `build.gradle` and `settings.gradle` stay as they are.")
    if a["projectYear"] != b["projectYear"]:
        lines.append(f"4. In `.wpilib/wpilib_preferences.json`, set `projectYear` to `{b['projectYear']}` (keep your")
        lines.append("   team number).")
    if a["java"] != b["java"] or a["wpilibYear"] != b["wpilibYear"]:
        lines.append("5. Install the new WPILib release first: it brings the Java and the install folder the build")
        lines.append("   expects.")
    lines += ["", "## API changes to expect", ""]
    if notes:
        lines.append(notes)
    elif same:
        lines += ["None: this kit changes no version. It's a dry run of the upgrade on the course's current",
                  "stack; the first real kit comes with the next WPILib season."]
    else:
        lines.append("Read the release notes of WPILib and of each vendor whose version changed.")
    return "\n".join(lines) + "\n"


def load_kit(kit: Path) -> dict:
    return yaml.safe_load((kit / "kit.yml").read_text(encoding="utf-8"))


def apply(repo: Path, kit_dir: Path) -> int:
    """What the chapter page tells a student to do, done by a script (for rehearsals)."""
    kit = load_kit(kit_dir)
    have = {d["uuid"]: d for d in vendordeps(repo)}
    for d in kit["remove"]:
        if d["uuid"] in have:
            (repo / "vendordeps" / have[d["uuid"]]["file"]).unlink()
            print(f"removed vendordeps/{have[d['uuid']]['file']}")
    for d in kit["to"]["vendordeps"]:
        if d["uuid"] in have and have[d["uuid"]]["file"] != d["file"]:
            (repo / "vendordeps" / have[d["uuid"]]["file"]).unlink(missing_ok=True)
        shutil.copyfile(kit_dir / "vendordeps" / d["file"], repo / "vendordeps" / d["file"])
        print(f"copied vendordeps/{d['file']} ({d['name']} {d['version']})")
    for f in kit["files"]:
        shutil.copyfile(kit_dir / "files" / f, repo / f)
        print(f"copied {f}")
    prefs = repo / ".wpilib" / "wpilib_preferences.json"
    if prefs.is_file() and kit["to"]["projectYear"]:
        j = json.loads(prefs.read_text(encoding="utf-8"))
        if j.get("projectYear") != kit["to"]["projectYear"]:
            j["projectYear"] = kit["to"]["projectYear"]
            prefs.write_text(json.dumps(j, indent=2) + "\n", encoding="utf-8", newline="\n")
            print(f"set .wpilib projectYear {kit['to']['projectYear']}")
    return 0


# javac: "<path>.java:<line>: error: <message>"
ERROR = re.compile(r"^(?P<file>[^\s:][^:]*?\.java|[A-Za-z]:[^:]*?\.java):(?P<line>\d+): error: (?P<msg>.*)$")


def seam_globs() -> list[str]:
    ch = yaml.safe_load((CHAPTER / "chapter.yml").read_text(encoding="utf-8"))
    return list(ch.get("seam") or [])


def glob_rx(glob: str) -> re.Pattern:
    """Java PathMatcher "glob:" semantics (what the grader uses): ** crosses folders, * doesn't."""
    out, i = "", 0
    while i < len(glob):
        if glob.startswith("**", i):
            out, i = out + ".*", i + 2
        elif glob[i] == "*":
            out, i = out + "[^/]*", i + 1
        elif glob[i] == "?":
            out, i = out + "[^/]", i + 1
        else:
            out, i = out + re.escape(glob[i]), i + 1
    return re.compile(out + r"\Z")


def in_seam(rel: str, globs: list[str]) -> bool:
    return any(glob_rx(g).match(rel) for g in globs)


def kind_of(msg: str) -> str:
    if msg.startswith("package ") and msg.endswith("does not exist"):
        return "missing package"
    if msg.startswith("cannot find symbol"):
        return "missing symbol"
    return msg.split(":")[0][:60]


def breaks(log: Path, repo: Path | None, top: int) -> int:
    per_file: dict[str, Counter] = defaultdict(Counter)
    seen = set()  # Gradle prints javac's errors twice (as they come, then in the failure summary)
    for raw in log.read_text(encoding="utf-8", errors="replace").splitlines():
        m = ERROR.match(raw.strip())
        if not m or (m["file"], m["line"], m["msg"]) in seen:
            continue
        seen.add((m["file"], m["line"], m["msg"]))
        f = Path(m["file"])
        rel = f.as_posix()
        if repo is not None:
            try:
                rel = f.resolve().relative_to(repo.resolve()).as_posix()
            except ValueError:
                pass
        per_file[rel][kind_of(m["msg"])] += 1
    if not per_file:
        print("no compile errors in the log")
        return 0
    globs = seam_globs()
    total = sum(sum(c.values()) for c in per_file.values())
    inside = [f for f in per_file if in_seam(f, globs)]
    print(f"{total} errors in {len(per_file)} files ({len(inside)} behind the seam)")
    kinds = Counter()
    for c in per_file.values():
        kinds.update(c)
    print("by kind: " + ", ".join(f"{k} {n}" for k, n in kinds.most_common()))
    print()
    print("| File | Errors | Seam | Kinds |")
    print("|---|---|---|---|")
    for f, c in sorted(per_file.items(), key=lambda kv: -sum(kv[1].values()))[:top]:
        print(f"| `{f}` | {sum(c.values())} | {'yes' if f in inside else 'no'} | "
              + ", ".join(f"{k} {n}" for k, n in c.most_common(3)) + " |")
    if len(per_file) > top:
        print(f"| ({len(per_file) - top} more files) | | | |")
    return 0


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    m = sub.add_parser("make", help="make a kit from two robot projects")
    m.add_argument("--from", dest="src", type=Path, required=True)
    m.add_argument("--to", dest="dst", type=Path, required=True)
    m.add_argument("--out", type=Path, default=DEFAULT_KIT)
    m.add_argument("--changes", type=Path, default=None, help="markdown for KIT.md's 'API changes' section")
    p = sub.add_parser("apply", help="apply a kit to a robot project (rehearsal)")
    p.add_argument("--repo", type=Path, required=True)
    p.add_argument("--kit", type=Path, default=DEFAULT_KIT)
    b = sub.add_parser("breaks", help="group a build log's compile errors by file")
    b.add_argument("--log", type=Path, required=True)
    b.add_argument("--repo", type=Path, default=None)
    b.add_argument("--top", type=int, default=15)
    s = sub.add_parser("pins", help="print a robot project's pins")
    s.add_argument("project", type=Path)
    a = ap.parse_args(argv)
    if a.cmd == "make":
        return make(a.src, a.dst, a.out, a.changes)
    if a.cmd == "apply":
        return apply(a.repo, a.kit)
    if a.cmd == "breaks":
        return breaks(a.log, a.repo, a.top)
    print(yaml.safe_dump(pins(a.project), sort_keys=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
