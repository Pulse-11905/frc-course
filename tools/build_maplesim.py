"""Rebuild world/libs/maplesim-java-0.4.0-beta-wpilib2027a8.jar from source (see world/libs/README.md).

    python tools/build_maplesim.py [--work <scratch dir>]

Needs git and a JDK 25 (JAVA_HOME, e.g. WPILib 2027's C:/Users/Public/wpilib/2027_alpha7/jdk).
On the course's shared machine, wrap it in gradelock.py like any Gradle run.
"""
import argparse
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile

REPO = "https://github.com/Grim-Raid/maple-sim.git"
COMMIT = "010480056b7e5144e341fd826ac2e75a1666d84b"
OUT = pathlib.Path(__file__).resolve().parents[1] / "world" / "libs" / "maplesim-java-0.4.0-beta-wpilib2027a8.jar"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", default=None)
    a = ap.parse_args()
    work = pathlib.Path(a.work or tempfile.mkdtemp(prefix="maplesim-"))
    src = work / "maple-sim"
    if not src.exists():
        subprocess.run(["git", "clone", "--branch", "wpilib-2027-alpha-7", REPO, str(src)], check=True)
    subprocess.run(["git", "-C", str(src), "fetch", "origin", COMMIT], check=False)
    subprocess.run(["git", "-C", str(src), "checkout", "--detach", COMMIT], check=True)
    project = src / "project"
    gradlew = project / ("gradlew.bat" if os.name == "nt" else "gradlew")
    subprocess.run([str(gradlew), "jar", "-x", "spotlessCheck", "-x", "spotlessApply"],
                   cwd=project, check=True, shell=(os.name == "nt"))
    shutil.copyfile(project / "build" / "libs" / "project.jar", OUT)
    print(f"wrote {OUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
