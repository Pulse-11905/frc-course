"""Record real grader output for the end-to-end tests (tests/fixtures/graded/).

Every case assembles a real student state (template + chapter overlays, DESIGN §3), grades it with
the course's own init script and grader, and copies ``results.json`` + graphs (+ small logs) into
``tests/fixtures/graded/<case>/<set>/``. The fast tests (test_e2e_paths.py) then run the GitHub
side on that real output, so nothing there is hand-written grader JSON.

    python automation/tests/record_graded.py --work <scratch dir> [--only case,case] [--lock]

``--lock`` wraps every JVM-starting command in ``pulse-course/gradelock.py automation --`` (the
shared one-Gradle-at-a-time lock of the build machine). Without a template checkout next to the
course (``../template``) pass ``--template``.

Cases:
  ch0_1-reference            0.1 reference, public + hidden (all pass)
  ch0_1-no-stop              0.1 wrong/no-stop, public (✗ with the recognized pattern)
  ch1_1-missing-inversion    1.1 wrong/missing-inversion, public + hidden (3 ✗, pattern, hidden variation)
  ch1_2-baseline             1.2 reference graded with -Pbaseline=<1.2 start> (before/after graphs)
  ch1_1-regressed            1.1 reference with 0.1's indexer broken again (wrong/no-stop), graded
                             with a course copy whose order.yml marks 0.1 as a milestone, so the
                             grader's real regression run reports it (no milestone is written yet)
  ch1_1-robot-simlog         1.1 robot mode (-Pset=robot) on a simulator log from the grader:
                             what a student gets if they upload a sim log as a "robot run"
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
COURSE = HERE.parent.parent
sys.path.insert(0, str(HERE.parent))

from courseauto import assemble  # noqa: E402
from courseauto.chapters import Course  # noqa: E402

OUT = HERE / "fixtures" / "graded"
MAX_LOG = 600_000       # keep small logs only (fixtures stay small; big ones are dropped from the copy)
LOCK = COURSE.parent.parent / "gradelock.py" if (COURSE.parent.name == "wt") else COURSE.parent / "gradelock.py"


def find_template(arg: str | None) -> Path:
    if arg:
        return Path(arg)
    for p in (COURSE.parent / "template", COURSE.parent.parent / "template"):
        if (p / "build.gradle").exists():
            return p
    raise SystemExit("template repo not found; pass --template")


class Grader:
    def __init__(self, lock: bool):
        self.lock = lock
        self.env = dict(os.environ, ORG_GRADLE_PROJECT_parallel=os.environ.get("ORG_GRADLE_PROJECT_parallel", "1"),
                        JAVA_TOOL_OPTIONS=os.environ.get("JAVA_TOOL_OPTIONS", "-Xms32m"))
        java = shutil.which("java")
        if java and not self.env.get("JAVA_HOME"):
            # gradlew.bat probes `java -version` and reports "not found" when that JVM can't start
            # for lack of memory; with JAVA_HOME set it doesn't probe
            self.env["JAVA_HOME"] = str(Path(java).resolve().parent.parent)

    def _wrap(self, cmd: list[str]) -> list[str]:
        # inside the lock, wait until the machine has memory again, then run the command
        inner = [sys.executable, str(Path(__file__).resolve()), "--exec-after-memory", *cmd]
        return [sys.executable, str(LOCK), "automation", "--", *inner] if self.lock else inner

    def run(self, cmd: list[str], cwd: Path, log: Path) -> int:
        t0 = time.time()
        with open(log, "w", encoding="utf-8") as f:
            r = subprocess.run(self._wrap(cmd), cwd=cwd, stdout=f, stderr=subprocess.STDOUT, env=self.env)
        print(f"   {' '.join(cmd[:3])}... -> {r.returncode} in {time.time() - t0:.0f} s ({log.name})", flush=True)
        return r.returncode

    def grade(self, repo: Path, chapter: str, set_: str, out: Path, extra: list[str] = ()) -> Path:
        exe = str(repo / ("gradlew.bat" if os.name == "nt" else "gradlew"))
        log = out.parent / f"{out.name}.gradle.log"
        for attempt in range(4):
            if out.exists():
                shutil.rmtree(out)
            out.mkdir(parents=True)
            # --no-daemon: don't leave an idle Gradle daemon holding memory on a shared machine
            self.run([exe, "-q", "--no-daemon", "-I", str(COURSE / "gradle" / "course-init.gradle"), "courseGrade",
                      f"-Pchapter={chapter}", f"-Pset={set_}", f"-Pout={out}", *extra], repo, log)
            text = log.read_text(encoding="utf-8", errors="replace")
            if (out / "results.json").exists() or not re.search(
                    r"insufficient memory|daemon has disappeared|OutOfMemory|paging file|JAVA_HOME is not set"
                    r"|Could not reserve|Error occurred during initialization of VM"
                    r"|daemon has been stopped|stop command received", text):
                return out
            print(f"   the JVM died (memory, or another user's `gradlew --stop`; attempt {attempt + 1}); retrying",
                  flush=True)
            time.sleep(60)
        return out


def free_memory_mb() -> float | None:
    """Free commit memory (Windows) / available memory (Linux), MB; None if unknown."""
    try:
        if os.name == "nt":
            out = subprocess.run(["powershell", "-NoProfile", "-Command",
                                  "(Get-CimInstance Win32_OperatingSystem).FreeVirtualMemory"],
                                 capture_output=True, text=True, timeout=30).stdout
            return int(out.strip()) / 1024
        with open("/proc/meminfo") as f:
            for line in f:
                if line.startswith("MemAvailable:"):
                    return int(line.split()[1]) / 1024
    except (OSError, ValueError, subprocess.SubprocessError):
        return None
    return None


def wait_for_memory(need_mb: float = 2000, max_wait_s: int = 1800) -> None:
    waited = 0
    while waited < max_wait_s:
        free = free_memory_mb()
        if free is None or free >= need_mb:
            return
        if waited % 300 == 0:
            print(f"   waiting for memory: {free:.0f} MB free, want {need_mb:.0f}", flush=True)
        time.sleep(30)
        waited += 30


def keep(src: Path, dest: Path) -> None:
    """Copy results.json + graphs + small logs."""
    if dest.exists():
        shutil.rmtree(dest)
    dest.mkdir(parents=True)
    res = json.loads((src / "results.json").read_text(encoding="utf-8"))
    (dest / "results.json").write_text(json.dumps(res, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    for sub in ("graphs", "logs"):
        for p in sorted((src / sub).glob("*")) if (src / sub).is_dir() else []:
            if sub == "logs" and p.stat().st_size > MAX_LOG:
                continue
            (dest / sub).mkdir(exist_ok=True)
            shutil.copy2(p, dest / sub / p.name)
    print(f"   kept {dest.relative_to(HERE)}: " + ", ".join(f"{c['id']}={c['status']}" for c in res["checks"]))


def java_args(repo: Path) -> tuple[list[str], str, str]:
    """(java argfile path list, nativeDir, agentJar) from the courseArgfile output."""
    text = (repo / "build" / "course" / "java.args").read_text(encoding="utf-8")
    cp = re.search(r'-cp\s+"([^"]+)"', text).group(1).replace("\\\\", "\\")
    lib = re.search(r'-Djava\.library\.path="([^"]+)"', text).group(1).replace("\\\\", "\\")
    agent = next(p for p in cp.split(os.pathsep)
                 if re.search(r"[\\/]grader[^\\/]*\.jar$", p) and "sources" not in p)
    return [f"@{repo / 'build' / 'course' / 'java.args'}"], lib, agent


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", required=True)
    ap.add_argument("--template", default=None)
    ap.add_argument("--only", default=None)
    ap.add_argument("--lock", action="store_true")
    args = ap.parse_args()
    course = Course(COURSE)
    template = find_template(args.template)
    work = Path(args.work).resolve()
    work.mkdir(parents=True, exist_ok=True)
    g = Grader(args.lock)
    only = set(args.only.split(",")) if args.only else None

    def want(name, *sets):
        if only is not None and name not in only:
            return False
        # resume: a case whose sets are all recorded already is skipped (delete it to re-record)
        return not (sets and all((OUT / name / st / "results.json").exists() for st in sets))

    def state(name, upto, stage, wrong=None):
        repo = work / name
        assemble.assemble(course, template, upto, stage, repo, wrong, False, True)
        return repo

    if want("ch0_1-reference", "public", "hidden"):
        print("== ch0_1-reference")
        repo = state("ch0_1-reference", "0.1", "reference")
        for s in ("public", "hidden"):
            if not (OUT / "ch0_1-reference" / s / "results.json").exists():
                keep(g.grade(repo, "0.1", s, work / "out" / f"ch0_1-reference-{s}"), OUT / "ch0_1-reference" / s)

    if want("ch0_1-no-stop", "public"):
        print("== ch0_1-no-stop")
        repo = state("ch0_1-no-stop", "0.1", "start", "no-stop")
        keep(g.grade(repo, "0.1", "public", work / "out" / "ch0_1-no-stop-public"), OUT / "ch0_1-no-stop" / "public")

    if want("ch1_1-missing-inversion", "public", "hidden") or want("ch1_1-robot-simlog", "robot"):
        print("== ch1_1-missing-inversion")
        repo = state("ch1_1-missing-inversion", "1.1", "start", "missing-inversion")
        for s in ("public", "hidden"):
            keep(g.grade(repo, "1.1", s, work / "out" / f"ch1_1-missing-inversion-{s}"),
                 OUT / "ch1_1-missing-inversion" / s)
        if want("ch1_1-robot-simlog", "robot"):
            print("== ch1_1-robot-simlog")
            log = next((work / "out" / "ch1_1-missing-inversion-public" / "logs").glob("deploy-*.wpilog"))
            simlog = work / "simlog.wpilog"
            shutil.copy2(log, simlog)
            dest = OUT / "ch1_1-robot-simlog"
            out = g.grade(repo, "1.1", "robot", work / "out" / "ch1_1-robot", [f"-Plog={simlog}"])
            keep(out, dest / "robot")
            # the "uploaded" log, trimmed to its metadata so the fixture stays small
            from courseauto import wpilog
            src = wpilog.read(str(simlog))
            w = wpilog.Writer(src.extra_header)
            for name in src.entries:
                if "Metadata/" in name:
                    e = src.entries[name]
                    w.start(name, e.type, e.metadata or "", ts=0)
                    w.append(name, src.last(name), ts=0)
            (dest / "simlog-metadata.wpilog").write_bytes(w.bytes())

    if want("ch1_2-baseline", "public"):
        print("== ch1_2-baseline")
        start = state("ch1_2-start", "1.2", "start")
        repo = state("ch1_2-reference", "1.2", "reference")
        keep(g.grade(repo, "1.2", "public", work / "out" / "ch1_2-baseline-public", [f"-Pbaseline={start}"]),
             OUT / "ch1_2-baseline" / "public")
        runs = sorted(p.name for p in (repo / "build" / "course" / "runs" / "ch1_2-baseline").glob("*"))
        (OUT / "ch1_2-baseline" / "baseline-runs.json").write_text(json.dumps(runs) + "\n", encoding="utf-8")

    if want("ch1_1-regressed", "public"):
        print("== ch1_1-regressed")
        repo = state("ch1_1-regressed", "1.1", "reference")
        assemble.overlay(course.chapter("0.1").path / "wrong" / "no-stop", repo, assemble.WRONG_META)
        normal = g.grade(repo, "1.1", "public", work / "out" / "ch1_1-regressed-normal")
        # A course copy (chapters only) whose order.yml makes 0.1 a milestone; GradeMain reads
        # chapters/ from --course, the scenario classes come from the grader jar on the classpath.
        fake = work / "course-0_1-milestone"
        if fake.exists():
            shutil.rmtree(fake)
        shutil.copytree(COURSE / "chapters", fake / "chapters")
        order = (fake / "chapters" / "order.yml").read_text(encoding="utf-8")
        order = re.sub(r'(- id: "0\.1"\n(?:    .*\n)*?    milestone: )false', r"\1true", order, count=1)
        assert 'milestone: true' in order.split('- id: "1.1"')[0], "could not mark 0.1 as a milestone"
        (fake / "chapters" / "order.yml").write_text(order, encoding="utf-8")
        argfile, lib, agent = java_args(repo)
        out = work / "out" / "ch1_1-regressed-public"
        if out.exists():
            shutil.rmtree(out)
        out.mkdir(parents=True)
        g.run(["java", *argfile, "-Djava.awt.headless=true", "frccourse.grader.GradeMain",
               "--course", str(fake), "--chapter", "1.1", "--set", "public", "--out", str(out),
               "--project", str(repo), "--argfile", str(repo / "build" / "course" / "java.args"),
               "--nativeDir", lib, "--agentJar", agent], repo, work / "out" / "ch1_1-regressed-java.log")
        keep(out, OUT / "ch1_1-regressed" / "public")
        r = json.loads((normal / "results.json").read_text(encoding="utf-8"))
        print(f"   (with the real order.yml the regression is {r.get('regression')})")
    return 0


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "--exec-after-memory":
        wait_for_memory()
        sys.exit(subprocess.run(sys.argv[2:]).returncode)
    sys.exit(main())
