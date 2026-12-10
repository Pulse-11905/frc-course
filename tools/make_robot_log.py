"""Record chapter 1.7's stand-in robot log (chapters/ch1_7/materials/robot-logs/reference-robot-m1.wpilog).

Plan 03 / 14: until the author records the real course robot running M1, chapter 1.7 uses a
perturbed-sim stand-in, labelled as such. This is it: milestone M1's reference (its self-test on the
driver's Back button) driven through the ``record`` scenario of ``frccourse.scenarios.ch1_7``, in a
real-time world whose arm is ``Scenarios.STAND_IN`` (heavier and worn: more friction, a lossy
gearbox) instead of the sim's. Its inputs carry the fixed ``ArmIOInputs`` names and the SysId test
states, so the SysId tool and 1.7's check read it like a robot log.

    cd course
    PYTHONPATH=automation python tools/make_robot_log.py [--template ../template] [--work <dir>]

Rerun it when M1's reference, the world or the ``record`` scenario changes, then recalibrate 1.7 (its
check replays this file). Replace it with a real robot log once one exists (and say so in the log
folder's README and on the chapter page).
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

OUT = ROOT / "chapters" / "ch1_7" / "materials" / "robot-logs" / "reference-robot-m1.wpilog"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--template", default=str(ROOT.parent / "template"))
    ap.add_argument("--work", default=None, help="scratch folder (default: a temp dir)")
    args = ap.parse_args()
    work = Path(args.work or tempfile.mkdtemp(prefix="ch1_7-record-"))
    repo = work / "repo"
    course = Course(ROOT)
    assemble.assemble(course, Path(args.template), "M1", "reference", repo, None, False, True)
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
           "--folder", "ch1_7", "--scenario", "record", "--seed", "1", "--runDir", str(run_dir), "--checks", ""]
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
