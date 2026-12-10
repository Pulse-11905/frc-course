"""Calibrate a chapter's checks (plan 08 §6, §12; DESIGN §8 items 2-3).

For one chapter: assemble the reference and each planted wrong solution, run the grader's hidden
set N times spread across the hidden seeds, then:
- the reference must pass every check on every run;
- each wrong solution must fail every check its ``WRONG.yml`` names, on every run;
- stepped checks must give identical values per seed (determinism);
- for each numeric check: propose a limit = reference extreme + margin (wider than the measured
  spread). For real-time checks the limit must separate *all* reference runs from *all* wrong
  runs; overlap is a calibration failure (plan 14's fallback: grade it against a stepped model);
- a wrong solution's runs grade only the checks its ``WRONG.yml`` names (``-Pchecks``, so only
  their scenarios run): calibration asks only "does it fail these on every run, and how far from
  the reference"; ``tools/prove_chapter.py`` is what checks that it fails exactly those;
- counts the real-time runs the grader discarded because the machine paused (``hostStalls``,
  DESIGN §4): those never give a value, and a check whose every run paused is ``unsure``
  ("host stalled"), which still counts against the reference here.
Writes ``chapters/<folder>/calibration.json``.

    python -m courseauto.calibrate --chapter 1.2 [--runs 100] [--wrong-runs 50] [--work build/calib]

chapter.yml extension read here (optional)::

    calibration: {seeds: [101, 202, 303, 404, 505]}

The grader is run as a subprocess (``gradlew -I <course>/gradle/course-init.gradle courseGrade
-Pchapter=<id> -Pset=hidden -Pseed=<seed> -Pout=<dir> [-Pchecks=<ids>]``); tests inject a fake runner.
"""

from __future__ import annotations

import argparse
import math
import os
import statistics
import subprocess
import sys
from pathlib import Path
from typing import Callable

from . import assemble, results
from .chapters import Course
from .common import DEFAULT_TEMPLATE_ROOT, CourseError, iso, run_cli, utcnow, write_json

DEFAULT_SEEDS = [1001, 1002, 1003, 1004, 1005]
MARGIN_SPREAD = 0.5     # margin >= half the reference spread
MARGIN_REL = 0.10       # ... and >= 10% of the reference extreme
MARGIN_ABS = 1e-6

# (repo, chapter, set, seed, out, checks=None): ``checks`` = grade only these check ids
Runner = Callable[..., dict]


def gradle_runner(course_root: Path) -> Runner:
    init = (course_root / "gradle" / "course-init.gradle").resolve()

    def run(repo: Path, chapter: str, set_: str, seed: int | None, out: Path,
            checks: "list[str] | None" = None) -> dict:
        # absolute: on Windows a bare "gradlew.bat" is looked up next to python, not in cwd
        exe = str(Path(repo).resolve() / ("gradlew.bat" if os.name == "nt" else "gradlew"))
        cmd = [exe, "-I", str(init), "courseGrade", f"-Pchapter={chapter}", f"-Pset={set_}", f"-Pout={out}"]
        if seed is not None:
            cmd.append(f"-Pseed={seed}")
        if checks:
            # an older ref's init script doesn't forward it: then every check is graded, as before
            cmd.append("-Pchecks=" + ",".join(checks))
        out.mkdir(parents=True, exist_ok=True)
        log = out / "gradle.log"
        with open(log, "w", encoding="utf-8") as f:
            subprocess.run(cmd, cwd=repo, stdout=f, stderr=subprocess.STDOUT, check=False)
        return results.load_or_build_failure(out, chapter, set_, str(log))
    return run


def _sig(x: float) -> float:
    if x == 0 or not math.isfinite(x):
        return x
    return round(x, -int(math.floor(math.log10(abs(x)))) + 2)


def propose_limit(comparator: str, ref: list[float], wrong: list[float]) -> tuple[float | None, list[str]]:
    """Pure decision. ``wrong``: values from wrong solutions that are expected to fail this check."""
    notes: list[str] = []
    if not ref or comparator not in ("<=", "<", ">=", ">"):
        return None, notes
    upper = comparator in ("<=", "<")
    edge = max(ref) if upper else min(ref)
    spread = max(ref) - min(ref)
    margin = max(MARGIN_SPREAD * spread, MARGIN_REL * abs(edge), MARGIN_ABS)
    proposed = edge + margin if upper else edge - margin
    if wrong:
        w_edge = min(wrong) if upper else max(wrong)
        overlap = (w_edge <= edge) if upper else (w_edge >= edge)
        if overlap:
            notes.append(f"overlap: reference {'max' if upper else 'min'} {edge:g} vs wrong "
                         f"{'min' if upper else 'max'} {w_edge:g}")
            return None, notes
        crosses = (proposed >= w_edge) if upper else (proposed <= w_edge)
        if crosses:
            proposed = (edge + w_edge) / 2.0
            notes.append(f"margin squeezed to the midpoint between reference and wrong ({proposed:g})")
    return _sig(proposed), notes


def _stats(vals: list[float]) -> dict:
    if not vals:
        return {"n": 0}
    return {"n": len(vals), "min": min(vals), "max": max(vals), "mean": statistics.fmean(vals),
            "std": statistics.pstdev(vals) if len(vals) > 1 else 0.0}


def stall_summary(runs: list[dict]) -> dict:
    """Host stalls over grader results (or ciprove's run summaries): real-time runs, runs discarded
    because the machine paused, the longest pause, and checks left ``unsure`` by it."""
    out = {"results": len(runs), "realtimeRuns": 0, "discardedRuns": 0, "worstGapMs": 0.0, "unsureHostStalled": 0,
           "cpus": None, "cpuMax": None, "cpuMean": None, "loadMax": None}
    means = []
    for r in runs:
        hs = r.get("hostStalls") or {}
        out["realtimeRuns"] += hs.get("realtimeRuns") or 0
        out["discardedRuns"] += hs.get("discardedRuns") or 0
        out["worstGapMs"] = max(out["worstGapMs"], hs.get("worstGapMs") or 0.0)
        for k in ("cpus", "cpuMax", "loadMax"):
            if hs.get(k) is not None:
                out[k] = hs[k] if out[k] is None else max(out[k], hs[k])
        if hs.get("cpuMean") is not None:
            means.append(hs["cpuMean"])
        out["unsureHostStalled"] += sum(1 for c in r.get("checks") or []
                                        if c.get("status") == "unsure" and c.get("reason") == results.REASON_HOST_STALLED)
    out["cpuMean"] = round(statistics.fmean(means), 3) if means else None
    return out


def _host_stalled(x: tuple) -> bool:
    """(status, value, seed, build_ok, reason): unsure because every attempt paused (no measurement)."""
    return x[0] == "unsure" and x[-1] == results.REASON_HOST_STALLED


def analyze(chapter, ref_runs: list[dict], wrong_runs: dict[str, list[dict]], wrong_fails: dict[str, list[str]]) -> dict:
    """Pure: turn grader results into the calibration report."""
    meta = {c["id"]: c for c in chapter.checks}
    ids = list(meta) or sorted({c["id"] for r in ref_runs for c in r.get("checks", [])})
    report = {"chapter": chapter.id, "checks": {}, "wrong": {}, "ok": True}
    # index values
    def collect(runs):
        by: dict[str, list[tuple]] = {}
        for r in runs:
            build_ok = (r.get("build") or {}).get("ok", True)
            for c in r.get("checks", []):
                by.setdefault(c["id"], []).append((c.get("status"), c.get("value"), c.get("seed"), build_ok,
                                                   c.get("reason")))
        return by
    ref = collect(ref_runs)
    wro = {n: collect(rs) for n, rs in wrong_runs.items()}
    for r in ref_runs:
        if not (r.get("build") or {}).get("ok", True):
            report["ok"] = False
            report.setdefault("problems", []).append("reference build failed: " + str((r.get("build") or {}).get("message"))[:300])
            break
    for cid in ids:
        m = meta.get(cid, {})
        kind = m.get("kind")
        comp = m.get("comparator")
        probs: list[str] = []
        rv = ref.get(cid, [])
        if not rv:
            probs.append("no reference runs reported this check")
        # a check left unsure because the machine paused in every attempt measured nothing: it is no
        # verdict on the code, so it doesn't count against the reference (or a wrong), unless so many
        # runs were lost that the calibration can't conclude
        stalled = [x for x in rv if _host_stalled(x)]
        bad = [x[0] for x in rv if x[0] != "pass" and not _host_stalled(x)]
        if bad:
            probs.append(f"reference not all-pass: {len(bad)}/{len(rv)} runs were {sorted(set(bad))}")
        if rv and len(stalled) * 2 > len(rv):
            probs.append(f"reference: {len(stalled)}/{len(rv)} runs measured nothing (the machine paused in every "
                         f"attempt): too few to calibrate")
        ref_vals = [v for _, v, *_ in rv if isinstance(v, (int, float))]
        if kind == "stepped":
            per_seed: dict = {}
            for _, v, seed, *_ in rv:
                per_seed.setdefault(seed, set()).add(v)
            nd = [s for s, vs in per_seed.items() if len(vs) > 1]
            if nd:
                probs.append(f"stepped check not deterministic for seeds {nd}")
        w_vals: list[float] = []
        w_stats = {}
        for name, fails in wrong_fails.items():
            if cid not in fails:
                continue
            wv = wro.get(name, {}).get(cid, [])
            not_failed = [x[0] for x in wv if x[0] not in ("fail", "error") and not _host_stalled(x)]
            w_stalled = sum(1 for x in wv if _host_stalled(x))
            if wv and w_stalled * 2 > len(wv):
                probs.append(f"wrong/{name}: {w_stalled}/{len(wv)} runs measured nothing (the machine paused in "
                             f"every attempt): too few to calibrate")
            vals = [v for _, v, *_ in wv if isinstance(v, (int, float))]
            w_vals += vals
            w_stats[name] = dict(_stats(vals), failedAll=bool(wv) and not not_failed)
            if not wv:
                probs.append(f"wrong/{name}: no runs reported this check")
            elif not_failed:
                probs.append(f"wrong/{name}: did not fail on {len(not_failed)}/{len(wv)} runs")
        proposed, notes = propose_limit(comp, ref_vals, w_vals)
        if any(n.startswith("overlap") for n in notes):
            probs.append(notes[0] + (" (real-time: use the stepped Talon model fallback)" if kind == "realtime" else ""))
            notes = notes[1:]
        report["checks"][cid] = {
            "kind": kind, "comparator": comp, "currentLimit": m.get("limit"), "proposedLimit": proposed,
            "reference": _stats(ref_vals), "wrong": w_stats, "notes": notes, "problems": probs,
            "ok": not probs,
        }
        if probs:
            report["ok"] = False
    report["hostStalls"] = {"reference": stall_summary(ref_runs),
                            "wrong": {n: stall_summary(rs) for n, rs in wrong_runs.items()}}
    report["hostStalls"]["discardedRuns"] = (report["hostStalls"]["reference"]["discardedRuns"]
                                             + sum(w["discardedRuns"] for w in report["hostStalls"]["wrong"].values()))
    for name, fails in wrong_fails.items():
        missing = [f for f in fails if f not in report["checks"]]
        report["wrong"][name] = {"fails": fails,
                                 "ok": all(report["checks"].get(f, {}).get("wrong", {}).get(name, {}).get("failedAll")
                                           for f in fails) and not missing,
                                 "unknownChecks": missing}
        if not report["wrong"][name]["ok"]:
            report["ok"] = False
    return report


def stall_line(report: dict) -> str:
    """One line: real-time runs discarded for host stalls (reference / wrong)."""
    hs = report.get("hostStalls") or {}
    ref = hs.get("reference") or {}
    wrong = list((hs.get("wrong") or {}).values())
    w_d = sum(w.get("discardedRuns") or 0 for w in wrong)
    w_n = sum(w.get("realtimeRuns") or 0 for w in wrong)
    worst = max([ref.get("worstGapMs") or 0] + [w.get("worstGapMs") or 0 for w in wrong])
    unsure = (ref.get("unsureHostStalled") or 0) + sum(w.get("unsureHostStalled") or 0 for w in wrong)
    return (f"host stalls: {ref.get('discardedRuns', 0)} of {ref.get('realtimeRuns', 0)} reference and {w_d} of "
            f"{w_n} wrong real-time runs discarded (longest pause {worst:.0f} ms); "
            f"{unsure} check results unsure because every attempt paused" + machine_text([ref] + wrong))


def machine_text(summaries: list[dict]) -> str:
    """'; runner: 4 CPUs, CPU load mean 0.62 / max 1.0, load average max 5.1' (what was recorded)."""
    have = [s for s in summaries if s.get("cpus")]
    if not have:
        return ""
    def mx(k):
        vals = [s[k] for s in have if s.get(k) is not None]
        return max(vals) if vals else None
    means = [s["cpuMean"] for s in have if s.get("cpuMean") is not None]
    parts = [f"{mx('cpus')} CPUs"]
    if means:
        parts.append(f"CPU load mean {statistics.fmean(means):.2f} / max {mx('cpuMax'):.2f}")
    if mx("loadMax") is not None:
        parts.append(f"load average max {mx('loadMax'):.1f}")
    return "; runner: " + ", ".join(parts)


def wrong_targets(chapter, fails: list[str]) -> list[str] | None:
    """The checks a planted wrong solution's calibration runs grade: the ones its WRONG.yml says it
    fails (and chapter.yml has). None = every check (it names none that exist: analyze reports that)."""
    known = {c["id"] for c in chapter.checks}
    return [f for f in fails if f in known] or None


def seeds_for(chapter) -> list[int]:
    cal = chapter.data.get("calibration") or {}
    return list(cal.get("seeds") or DEFAULT_SEEDS)


def plan_runs(seeds: list[int], total: int) -> list[int]:
    """Spread ``total`` runs across seeds, round-robin."""
    return [seeds[i % len(seeds)] for i in range(max(total, len(seeds)))]


def calibrate(course: Course, chapter_id: str, runner: Runner, work: Path, template: Path,
              runs: int = 100, wrong_runs: int = 50, assembler=None, log=print) -> dict:
    chapter = course.chapter(chapter_id)
    if not chapter.exists:
        raise CourseError(f"chapter {chapter_id} isn't written yet")
    assembler = assembler or assemble.assemble
    seeds = seeds_for(chapter)
    work = Path(work)
    ref_dir = work / "reference" / "repo"
    assembler(course, template, chapter_id, "reference", ref_dir, None, False, True)
    ref_runs = []
    for i, seed in enumerate(plan_runs(seeds, runs)):
        ref_runs.append(runner(ref_dir, chapter_id, "hidden", seed, work / "reference" / f"run{i}"))
    log(f"reference: {len(ref_runs)} runs")
    wrong_runs_by, wrong_fails = {}, {}
    for name in assemble.wrong_names(course, chapter_id):
        meta = assemble.wrong_meta(course, chapter_id, name)
        wrong_fails[name] = [str(x) for x in meta.get("fails") or []]
        targets = wrong_targets(chapter, wrong_fails[name])
        d = work / "wrong" / name / "repo"
        assembler(course, template, chapter_id, "start", d, name, False, True)
        wrong_runs_by[name] = [runner(d, chapter_id, "hidden", seed, work / "wrong" / name / f"run{i}", checks=targets)
                               for i, seed in enumerate(plan_runs(seeds, wrong_runs))]
        log(f"wrong/{name}: {len(wrong_runs_by[name])} runs")
    report = analyze(chapter, ref_runs, wrong_runs_by, wrong_fails)
    versions = sorted({str(r.get("graderVersion")) for r in ref_runs if r.get("graderVersion")})
    report.update({"date": iso(utcnow()), "seeds": seeds, "runs": runs, "wrongRuns": wrong_runs,
                   "graderVersion": versions[-1] if versions else None})
    return report


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.calibrate")
    ap.add_argument("--chapter", required=True)
    ap.add_argument("--course-root", default=None)
    ap.add_argument("--template", default=str(DEFAULT_TEMPLATE_ROOT))
    ap.add_argument("--runs", type=int, default=100)
    ap.add_argument("--wrong-runs", type=int, default=50)
    ap.add_argument("--work", default="build/calibrate")
    ap.add_argument("--out", default=None, help="default chapters/<folder>/calibration.json")
    args = ap.parse_args(argv)
    course = Course(args.course_root)
    report = calibrate(course, args.chapter, gradle_runner(course.root), Path(args.work) / args.chapter,
                       Path(args.template), args.runs, args.wrong_runs)
    out = Path(args.out) if args.out else course.chapter(args.chapter).path / "calibration.json"
    write_json(out, report)
    print(f"wrote {out}: {'OK' if report['ok'] else 'CALIBRATION FAILED'}")
    print("  " + stall_line(report))
    for cid, c in report["checks"].items():
        print(f"  {cid}: limit {c['currentLimit']} -> proposed {c['proposedLimit']}  " +
              ("; ".join(c["problems"]) if c["problems"] else "ok"))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    run_cli(main)
