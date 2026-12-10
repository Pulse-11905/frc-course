"""Record chapter 1.3's given log (chapters/ch1_3/materials/replay/arm-autostow.wpilog).

The log is what the plan calls "a log of the arm misbehaving, recorded by the course's reference
code": chapter 1.3's start state plus the reference's arm IO layer, still running the given, buggy
``ArmAutoStow`` (that is exactly ``chapters/ch1_3/wrong/still-buggy``), driven through the ``record``
scenario of ``frccourse.scenarios.ch1_3`` in the real-time world. Its inputs carry the fixed
``ArmIOInputs`` names (``Arm/PositionDegrees``, ...), so a student's IO layer can replay it.

    cd course
    PYTHONPATH=automation python tools/make_replay_log.py [--template ../template] [--work <dir>]

Rerun it whenever the arm's reference, the world or the ``record`` script changes, then re-prove and
recalibrate 1.3 (the replay checks compare against this file). The recording is real time, so two
recordings differ slightly; the checks only rely on what's in the file you commit.
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "automation"))

from courseauto import assemble  # noqa: E402
from courseauto.chapters import Course  # noqa: E402

OUT = ROOT / "chapters" / "ch1_3" / "materials" / "replay" / "arm-autostow.wpilog"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--template", default=str(ROOT.parent / "template"))
    ap.add_argument("--work", default=None, help="scratch folder (default: a temp dir)")
    args = ap.parse_args()
    work = Path(args.work or tempfile.mkdtemp(prefix="ch1_3-record-"))
    repo = work / "repo"
    course = Course(ROOT)
    assemble.assemble(course, Path(args.template), "1.3", "start", repo, "still-buggy", False, True)
    init = ROOT / "gradle" / "course-init.gradle"
    gradlew = str(repo / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    subprocess.run([gradlew, "-q", "-I", str(init), "courseArgfile"], cwd=repo, check=True)
    def grader_jar():
        return next((j for j in (ROOT / "grader" / "build" / "libs").glob("grader-*.jar")
                     if "sources" not in j.name and "javadoc" not in j.name), None)
    agent = grader_jar()
    if agent is None:
        subprocess.run([str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")), "-q", ":grader:jar"],
                       cwd=ROOT, check=True)
        agent = grader_jar()
    run_dir = work / "run"
    shutil.rmtree(run_dir, ignore_errors=True)
    run_dir.mkdir(parents=True)
    java = Path(os.environ.get("JAVA_HOME", "")) / "bin" / "java"
    cmd = [str(java) if java.parent.is_dir() else "java", f"@{repo / 'build' / 'course' / 'java.args'}",
           f"-javaagent:{agent}", "-Djava.awt.headless=true", "frccourse.grader.run.ScenarioMain",
           "--folder", "ch1_3", "--scenario", "record", "--seed", "1", "--runDir", str(run_dir), "--checks", ""]
    env = dict(os.environ)
    env.pop("HALSIM_EXTENSIONS", None)
    native = repo / "build" / "jni" / "release"
    key = next((k for k in env if k.upper() == "PATH"), "PATH")
    env[key] = env.get(key, "") + os.pathsep + str(native)
    env["LD_LIBRARY_PATH"] = str(native)
    subprocess.run(cmd, cwd=run_dir, env=env, check=False)
    log = run_dir / "robot.wpilog"
    if not log.is_file():
        print((run_dir / "run.json").read_text(encoding="utf-8") if (run_dir / "run.json").exists() else "no run.json")
        print("recording failed: no robot.wpilog in " + str(run_dir))
        return 1
    OUT.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(log, OUT)
    print(f"wrote {OUT} ({OUT.stat().st_size // 1024} KiB) from {run_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
