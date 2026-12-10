"""Mechanical part of the 2026 -> 2027 port of a chapter's Java files (see PORTING.md).

    python tools/port2027.py <dir-or-file> [...]          rewrite in place
    python tools/port2027.py --check <dir-or-file> [...]  list what would change, exit 1 if any

Applies, in order, to every *.java file:
1. tools/port2027/wpilib_java_replacements.json: the WPILib VS Code importer's own Java rewrite
   list (vscode-wpilib v2027.0.0-alpha-8, resources/java_replacements.json, BSD license), applied
   exactly as the importer does (each regex in file order, globally, on the whole file).
2. tools/port2027/course_replacements.json: what the importer doesn't cover but this course needs
   (Phoenix 6 26.70, AdvantageKit 27, PhotonLib 2027, the course's own renames). Same format.

It's text substitution: it can't fix semantic changes (nanosecond timestamps, Optional angles,
immutable kinematics, ...). PORTING.md lists those; the compiler finds the rest.
"""
import json
import pathlib
import re
import sys

HERE = pathlib.Path(__file__).resolve().parent / "port2027"
LISTS = [HERE / "wpilib_java_replacements.json", HERE / "course_replacements.json"]


def load_rules():
    """[(applies_to_2026_files_only, [(regex, replacement), ...]), ...]"""
    out = []
    for i, path in enumerate(LISTS):
        rules = []
        for group in json.loads(path.read_text(encoding="utf-8")):
            if not group["fileMatcher"].endswith("*.java"):
                continue
            for r in group["replacements"]:
                # JavaScript replacement syntax ($1) -> Python (\g<1>)
                to = re.sub(r"\$(\d)", r"\\g<\1>", r["to"])
                rules.append((re.compile(r["from"]), to))
        out.append((i == 0, rules))
    return out


def dedupe_imports(text):
    seen = set()
    lines = []
    for line in text.split("\n"):
        if line.startswith("import ") and line.endswith(";"):
            if line in seen:
                continue
            seen.add(line)
        lines.append(line)
    return "\n".join(lines)


def port_text(text, rule_lists):
    # The importer's list is for 2026 sources (it isn't idempotent: e.g. its DriverStation import
    # rule re-expands on a second run), so it only runs on files still naming edu.wpi.first.
    for only_2026, rules in rule_lists:
        if only_2026 and "edu.wpi.first" not in text:
            continue
        for pattern, to in rules:
            text = pattern.sub(to, text)
    return dedupe_imports(text)


def java_files(paths):
    for p in paths:
        p = pathlib.Path(p)
        if p.is_file() and p.suffix == ".java":
            yield p
        elif p.is_dir():
            yield from sorted(x for x in p.rglob("*.java") if "build" not in x.parts)


def main(argv):
    check = "--check" in argv
    paths = [a for a in argv if a != "--check"]
    if not paths:
        print(__doc__)
        return 2
    rules = load_rules()
    changed = 0
    for f in java_files(paths):
        old = f.read_text(encoding="utf-8")
        new = port_text(old, rules)
        if new != old:
            changed += 1
            print(("would change " if check else "ported ") + str(f))
            if not check:
                f.write_text(new, encoding="utf-8", newline="")
    print(f"{changed} file(s) {'to change' if check else 'changed'}")
    return 1 if (check and changed) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
