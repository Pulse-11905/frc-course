"""Developer smoke test for world v3 (drive, maple-sim) and v4 (vision, PhotonLib): not a chapter.

Assembles the template (plus, for vision, tools/devtest/overlay: the photonlib vendordep and a
minimal vision pipeline), builds it once with the course's init script, then runs the
``frccourse.scenarios.devtest`` scenarios N times each with ScenarioMain (one JVM and one fresh
working directory per run, like the grader) and prints every metric with its run-to-run spread
and the wall time per run.

    cd course
    python tools/devtest_drive_vision.py --work <scratch> [--runs 10] [--scenarios drive,vision]
           [--template ../template] [--no-overlay]

Exit 1 if a run errors or a sanity bound fails (odometry error, vision convergence, tick rate).
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import statistics
import subprocess
import sys
import time
from pathlib import Path

COURSE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(COURSE / "automation"))
from courseauto.assemble import overlay  # noqa: E402

CHECKS = {
    "drive": ["devtest-ghost", "devtest-ghost-end", "devtest-final-x", "devtest-slip", "devtest-tick"],
    "vision": ["devtest-vision-before", "devtest-vision-after", "devtest-vision-frames"],
}
# sanity bounds: (metric, comparator, limit)
BOUNDS = [
    ("devtest-tick", "<=", 1.3),
    ("devtest-ghost", "<=", 1.0),
    ("devtest-slip", ">=", 0.2),          # the template's 120 A slip current slips on a launch
    ("devtest-vision-before", ">=", 0.3),
    ("devtest-vision-after", "<=", 0.15),
    ("devtest-vision-frames", ">=", 100),
]


def assemble(template: Path, out: Path, with_overlay: bool) -> None:
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    overlay(template, out, skip_names={".course"})
    for junk in ("ctre_sim", "logs", ".course"):
        shutil.rmtree(out / junk, ignore_errors=True)
    if with_overlay:
        overlay(COURSE / "tools" / "devtest" / "overlay", out)


def gradle(project: Path, *args: str) -> None:
    wrapper = project / ("gradlew.bat" if os.name == "nt" else "gradlew")
    cmd = [str(wrapper), "-I", str(COURSE / "gradle" / "course-init.gradle"), *args]
    if os.name != "nt":
        cmd = ["sh", *cmd]
    subprocess.run(cmd, cwd=project, check=True)


def native_dir(argfile: Path) -> str:
    for line in argfile.read_text(encoding="utf-8").splitlines():
        if line.startswith("-Djava.library.path="):
            return line.split("=", 1)[1].strip('"').replace("\\\\", "\\")
    raise SystemExit("no java.library.path in " + str(argfile))


def run_once(project: Path, scenario: str, i: int, seed: int) -> tuple[dict, float]:
    argfile = project / "build" / "course" / "java.args"
    run_dir = project / "build" / "course" / "devtest" / f"{scenario}-{i}"
    shutil.rmtree(run_dir, ignore_errors=True)
    run_dir.mkdir(parents=True)
    deploy = project / "src" / "main" / "deploy"
    if deploy.is_dir():
        shutil.copytree(deploy, run_dir / "src" / "main" / "deploy")
    env = dict(os.environ)
    nd = native_dir(argfile)
    env["PATH"] = nd + os.pathsep + env.get("PATH", "")
    env["LD_LIBRARY_PATH"] = nd
    env.pop("HALSIM_EXTENSIONS", None)
    java = Path(os.environ.get("JAVA_HOME", "")) / "bin" / ("java.exe" if os.name == "nt" else "java")
    cmd = [str(java) if java.exists() else "java", f"@{argfile}", "-Djava.awt.headless=true",
           "frccourse.grader.run.ScenarioMain", "--folder", "devtest", "--scenario", scenario,
           "--seed", str(seed), "--runDir", str(run_dir), "--checks", ",".join(CHECKS[scenario])]
    t0 = time.monotonic()
    with open(run_dir / "console.log", "w", encoding="utf-8", errors="replace") as log:
        subprocess.run(cmd, cwd=run_dir, env=env, stdout=log, stderr=subprocess.STDOUT)
    wall = time.monotonic() - t0
    rj = run_dir / "run.json"
    return (json.loads(rj.read_text(encoding="utf-8")) if rj.exists() else {"error": "no run.json"}), wall


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", required=True)
    ap.add_argument("--template", default=str(COURSE.parent / "template"))
    ap.add_argument("--runs", type=int, default=10)
    ap.add_argument("--scenarios", default="drive,vision")
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--no-overlay", action="store_true", help="plain template (drive only)")
    ap.add_argument("--skip-build", action="store_true")
    a = ap.parse_args(argv)
    project = Path(a.work).resolve() / "robot"
    scenarios = [s for s in a.scenarios.split(",") if s]
    if a.no_overlay and "vision" in scenarios:
        raise SystemExit("vision needs the overlay (photonlib + a vision IO)")
    if not a.skip_build:
        assemble(Path(a.template).resolve(), project, not a.no_overlay)
        gradle(project, "courseArgfile", "-q")

    failed = False
    for scen in scenarios:
        values: dict[str, list[float]] = {c: [] for c in CHECKS[scen]}
        walls, ticks_max = [], []
        for i in range(a.runs):
            rj, wall = run_once(project, scen, i, a.seed)
            walls.append(wall)
            if rj.get("error"):
                print(f"[{scen} #{i}] ERROR {rj['error']}\n{rj.get('stackTrace') or ''}")
                failed = True
                continue
            ticks_max.append(rj.get("worldMaxTickMs", float("nan")))
            line = []
            for c in CHECKS[scen]:
                ch = rj["checks"].get(c, {})
                if ch.get("error") or ch.get("value") is None:
                    print(f"[{scen} #{i}] {c}: {ch.get('error') or 'no value'}")
                    failed = True
                    continue
                values[c].append(ch["value"])
                line.append(f"{c}={ch['value']:.4f}")
            print(f"[{scen} #{i}] {wall:.1f} s  " + "  ".join(line), flush=True)
        print(f"\n== {scen}: {len(walls)} runs, wall {min(walls):.1f}-{max(walls):.1f} s "
              f"(mean {statistics.mean(walls):.1f} s), world max tick {max(ticks_max or [0]):.1f} ms")
        for c, vs in values.items():
            if not vs:
                continue
            sd = statistics.stdev(vs) if len(vs) > 1 else 0.0
            print(f"   {c:24s} min {min(vs):.4f}  max {max(vs):.4f}  spread {max(vs) - min(vs):.4f}  sd {sd:.4f}")
            for name, cmp, lim in BOUNDS:
                if name != c:
                    continue
                bad = [v for v in vs if (v > lim if cmp == "<=" else v < lim)]
                if bad:
                    print(f"   !! {c} {cmp} {lim} fails on {len(bad)} run(s): {bad}")
                    failed = True
        print()
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
