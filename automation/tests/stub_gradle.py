"""Stand-in for ``./gradlew ... courseGrade`` in the fast workflow tests (the slow ones run the real
grader). It records its arguments and copies a recorded real grader output into ``-Pout``.

Environment:
  FAKE_GRADER_DIR   dir with one subdir per set (public/, hidden/, robot/), each a recorded -Pout
                    (tests/fixtures/graded/<case>); a missing set = "the build failed"
  -Pchecks=a,b      the copied results.json keeps only those checks (as the grader would grade)
  FAKE_GRADER_LOG   JSON-lines file: one {"args", "cwd", "baseline_files"} per call
  FAKE_GRADER_RULES optional JSON list [{"file": path, "contains": text, "dir": dir}]: the first
                    rule whose file (relative to cwd) contains the text picks the recorded dir
                    instead of FAKE_GRADER_DIR (calibration: reference vs wrong solutions)
"""

import json
import os
import shutil
import sys
from pathlib import Path


def main(argv):
    props = {}
    for a in argv:
        if a.startswith("-P") and "=" in a:
            k, v = a[2:].split("=", 1)
            props[k] = v
    cwd = Path.cwd()
    rec = {"args": argv, "cwd": str(cwd), "props": props}
    if props.get("baseline"):
        b = Path(props["baseline"])
        rec["baseline_files"] = sorted(p.relative_to(b).as_posix() for p in b.rglob("*.java")) if b.is_dir() else None
    src = Path(os.environ.get("FAKE_GRADER_DIR", "."))
    for r in json.loads(os.environ.get("FAKE_GRADER_RULES") or "[]"):
        p = cwd / r["file"]
        if p.exists() and r["contains"] in p.read_text(encoding="utf-8", errors="replace"):
            src = Path(r["dir"])
            break
    rec["recorded"] = str(src)     # the recording this call copies (which state it graded)
    log = os.environ.get("FAKE_GRADER_LOG")
    if log:
        with open(log, "a", encoding="utf-8") as f:
            f.write(json.dumps(rec) + "\n")
    if "courseGrade" not in argv:
        return 0
    set_ = props.get("set", "public")
    out = Path(props.get("out", "build/course/results"))
    if not out.is_absolute():
        out = cwd / out
    data = src / set_
    if not data.is_dir():
        print("> Task :compileJava FAILED")
        print("src/main/java/frc/robot/Robot.java:12: error: ';' expected")
        print("* What went wrong:\nExecution failed for task ':compileJava'.")
        print("BUILD FAILED in 3s")
        return 1
    out.mkdir(parents=True, exist_ok=True)
    shutil.copytree(data, out, dirs_exist_ok=True)
    if props.get("seed") or props.get("checks"):
        p = out / "results.json"
        res = json.loads(p.read_text(encoding="utf-8"))
        if props.get("checks"):     # -Pchecks: the grader grades only these
            only = props["checks"].split(",")
            res["checks"] = [c for c in res.get("checks", []) if c.get("id") in only]
        for c in res.get("checks", []) if props.get("seed") else []:
            c["seed"] = int(props["seed"])
        p.write_text(json.dumps(res), encoding="utf-8")
    print("BUILD SUCCESSFUL")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
