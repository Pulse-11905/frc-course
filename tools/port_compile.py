"""Compile every state of a chapter on the port (PORTING.md §4 step 5).

    python tools/port_compile.py --chapter 2.3 [start reference wrong:<name> allwrongs test]
        [--template ../portmain-template] [--lock <pulse-course>/gradelock.py --who portmain]

For each state: assemble it (courseauto.assemble) into a scratch folder, run
`gradlew compileJava compileTestJava spotlessCheck` there with the course's init script, print
OK or the compiler's output, and delete the folder. States default to start, reference and every
wrong; `test` also runs the reference's unit tests (a chapter whose students write JUnit tests).
On the shared laptop every Gradle command must go through the lock: pass --lock and --who.
JAVA_HOME must point at a JDK 25 (the WPILib 2027 install's).
"""
import argparse
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile

import yaml

COURSE = pathlib.Path(__file__).resolve().parent.parent


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--chapter", required=True)
    ap.add_argument("states", nargs="*")
    ap.add_argument("--template", default=None)
    ap.add_argument("--lock", default=None)
    ap.add_argument("--who", default="port")
    ap.add_argument("--scratch", default=None)
    a = ap.parse_args()

    template = pathlib.Path(a.template) if a.template else COURSE.parent / (COURSE.name + "-template")
    if not template.exists():
        template = pathlib.Path(os.environ.get("COURSE_TEMPLATE_DIR", COURSE.parent / "template"))
    order = yaml.safe_load((COURSE / "chapters/order.yml").read_text(encoding="utf-8"))["chapters"]
    folder = next(c["folder"] for c in order if c["id"] == a.chapter)
    states = a.states or ["start", "reference", "allwrongs"]
    if "allwrongs" in states:
        states.remove("allwrongs")
        wd = COURSE / "chapters" / folder / "wrong"
        states += ["wrong:" + p.name for p in sorted(wd.iterdir()) if p.is_dir()] if wd.exists() else []
    env = dict(os.environ, PYTHONPATH=str(COURSE / "automation"))
    scratch = pathlib.Path(a.scratch or tempfile.mkdtemp(prefix="port-compile-"))
    gradlew = "gradlew.bat" if os.name == "nt" else "gradlew"
    fails = []
    for s in states:
        out = scratch / (folder + "_" + s.replace(":", "_"))
        shutil.rmtree(out, ignore_errors=True)
        args = [sys.executable, "-m", "courseauto.assemble", "--upto", a.chapter, "--out", str(out),
                "--template", str(template), "--force"] + (["--pro"] if a.chapter == "pro" else [])
        if s.startswith("wrong:"):
            args += ["--stage", "start", "--wrong", s[6:]]
        else:
            args += ["--stage", "reference" if s == "test" else s]
        r = subprocess.run(args, env=env, capture_output=True, text=True)
        if r.returncode:
            print(f"[{s}] ASSEMBLE FAILED\n{r.stdout}\n{r.stderr}")
            fails.append(s)
            continue
        tasks = ["test"] if s == "test" else ["compileJava", "compileTestJava", "spotlessCheck"]
        cmd = [str(out / gradlew), "-q", "-I", str(COURSE / "gradle/course-init.gradle"), "-p", str(out)] + tasks
        if a.lock:
            cmd = [sys.executable, a.lock, a.who, "--"] + cmd
        r = subprocess.run(cmd, env=env, capture_output=True, text=True, cwd=out)
        print(f"[{s}] {'OK' if r.returncode == 0 else 'FAILED'}", flush=True)
        if r.returncode:
            fails.append(s)
            print("\n".join(l for l in (r.stdout + r.stderr).splitlines() if "JAVA_TOOL_OPTIONS" not in l)[-6000:])
        shutil.rmtree(out, ignore_errors=True)
    if not a.scratch:
        shutil.rmtree(scratch, ignore_errors=True)
    print("FAILED: " + " ".join(fails) if fails else "ALL OK")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
