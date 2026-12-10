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
- sequential stopping (``early_stop``): after its first ``--stop-after`` runs (default 10) a wrong
  solution stops if every check it targets is far from the reference and from the limit on every
  attempt so far (the rule is in ``early_stop``'s docstring); otherwise, a marginal pair, it runs
  all ``--wrong-runs``. The reference always runs its full count, before any wrong solution;
- counts the real-time runs the grader discarded because the machine paused (``hostStalls``,
  DESIGN §4): those never give a value, and a check whose every run paused is ``unsure``
  ("host stalled"), which still counts against the reference here.
Writes ``chapters/<folder>/calibration.json``.

    python -m courseauto.calibrate --chapter 1.2 [--runs 100] [--wrong-runs 50] [--stop-after 10]
        [--work build/calib]

chapter.yml extension read here (optional)::

    calibration: {seeds: [101, 202, 303, 404, 505]}

The grader is run as a subprocess (``gradlew -I <course>/gradle/course-init.gradle courseGrade
-Pchapter=<id> -Pset=hidden -Pseed=<seed> -Pout=<dir> -Pregression=false [-Pchecks=<ids>]``); tests inject a fake
runner.
"""

from __future__ import annotations

import argparse
import math
import os
import random
import statistics
import subprocess
import sys
import time
from pathlib import Path
from typing import Callable

from . import assemble, results
from .chapters import Course
from .common import DEFAULT_TEMPLATE_ROOT, CourseError, compare, iso, run_cli, utcnow, write_json

DEFAULT_SEEDS = [1001, 1002, 1003, 1004, 1005]
MARGIN_SPREAD = 0.5     # margin >= half the reference spread
MARGIN_REL = 0.10       # ... and >= 10% of the reference extreme
MARGIN_ABS = 1e-6
# Sequential stopping of a wrong solution (early_stop): its first STOP_AFTER runs, then stop only if
# every targeted check is clear by both factors below; else it runs its full count.
STOP_AFTER = 10
STOP_REF_SPREADS = 5.0    # gap to the reference's extreme >= 5x the reference's whole spread
STOP_NEAR_SPREADS = 3.0   # past the limit by >= 3x the wrong's own near-side half-spread

# (repo, chapter, set, seed, out, checks=None): ``checks`` = grade only these check ids
Runner = Callable[..., dict]

# A build that died downloading dependencies (HTTP 429 / 5xx) is built again after these pauses.
RESOLUTION_TRIES = 4
RESOLUTION_BACKOFF_S = (30, 90, 180)


def gradle_runner(course_root: Path) -> Runner:
    init = (course_root / "gradle" / "course-init.gradle").resolve()

    def run(repo: Path, chapter: str, set_: str, seed: int | None, out: Path,
            checks: "list[str] | None" = None) -> dict:
        # absolute: on Windows a bare "gradlew.bat" is looked up next to python, not in cwd
        exe = str(Path(repo).resolve() / ("gradlew.bat" if os.name == "nt" else "gradlew"))
        # calibration never reads the regression line (an older ref's grader ignores the flag)
        cmd = [exe, "-I", str(init), "courseGrade", f"-Pchapter={chapter}", f"-Pset={set_}", f"-Pout={out}",
               "-Pregression=false"]
        if seed is not None:
            cmd.append(f"-Pseed={seed}")
        if checks:
            # an older ref's init script doesn't forward it: then every check is graded, as before
            cmd.append("-Pchecks=" + ",".join(checks))
        out.mkdir(parents=True, exist_ok=True)
        log = out / "gradle.log"
        for attempt in range(RESOLUTION_TRIES):
            with open(log, "w", encoding="utf-8") as f:
                subprocess.run(cmd, cwd=repo, stdout=f, stderr=subprocess.STDOUT, check=False)
            res = results.load_or_build_failure(out, chapter, set_, str(log))
            if attempt + 1 == RESOLUTION_TRIES or not results.transient_resolution_failure(
                    res, log.read_text(encoding="utf-8", errors="replace")):
                return res
            pause = RESOLUTION_BACKOFF_S[attempt] * random.uniform(1, 1.5)
            print(f"[calibrate] the build failed downloading dependencies (rate limit or server error); "
                  f"building again in {pause:.0f} s", flush=True)
            time.sleep(pause)
        return res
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
        report["wrong"][name] = {"fails": fails, "runs": len(wrong_runs.get(name) or []),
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


def attempt_values(runs: list[dict], cid: str) -> list[float]:
    """Every measured value of ``cid`` over grader results, the grader's rerun of a real-time ✗
    included (``runs``: the reported value is only the first attempt)."""
    out: list[float] = []
    for r in runs:
        for c in r.get("checks") or []:
            if c.get("id") == cid:
                out += [v for v in (c.get("runs") or [c.get("value")])
                        if isinstance(v, (int, float)) and not isinstance(v, bool)]
    return out


def _has_value(run: dict, cid: str, missing: bool = False) -> bool:
    """Does an attempt of ``cid`` in this grader result have a number (``missing``: lack one)?"""
    for c in run.get("checks") or []:
        if c.get("id") == cid:
            for v in (c.get("runs") or [c.get("value")]):
                num = isinstance(v, (int, float)) and not isinstance(v, bool)
                if num != missing:
                    return True
    return False


def early_stop(chapter, ref_runs: list[dict], wrong_runs: list[dict], fails: list[str],
               ref_complete: bool = True) -> dict:
    """Pure: may a wrong solution stop after the runs it has made (its first STOP_AFTER), or is it
    a marginal pair that needs its full count? Each check it targets must be **clear**:

    - every one of its runs reported the check as ``fail`` (no pass, unsure, error or missing run),
      and every attempt's value (reruns included) is on the failing side of chapter.yml's limit;
    - with R = every attempt of the reference (its full count, from this same calibration) and
      W = the wrong's attempts, for a ``<=`` check (mirrored for ``>=``):
      gap = min(W) - max(R) > 0 and gap >= STOP_REF_SPREADS x (max(R) - min(R)): the wrong's
      closest value is far outside the reference's whole range;
      beyond = min(W) - limit > 0 and beyond >= STOP_NEAR_SPREADS x (median(W) - min(W)): the
      wrong's own near tail would have to stretch 3x past what its runs so far show to reach the
      limit (for normal noise, 10 runs' median - min is about 1.5 sigma, so the limit is >= 4.5
      sigma past the closest run so far; 40 more runs reach about 0.7 sigma further);
    - the check has a numeric limit and a <=, <, >=, > comparator, and the reference passed it on
      every run;
    - or: no attempt of any of its runs had a value at all (a ✗ the grader couldn't measure, e.g. a
      fault that never happens: it fails whatever the limit). A mix of values and no-values is
      never clear.

    ``ref_complete``: the reference ran its full count (a missing reference shard: never stop).
    Returns {"stop", "n", "checks": {id: {"clear", "why", ...numbers}}}."""
    meta = {c["id"]: c for c in chapter.checks}
    targets = wrong_targets(chapter, fails) or []
    checks: dict[str, dict] = {}
    for cid in targets:
        m = meta[cid]
        comp, limit = m.get("comparator"), m.get("limit")
        row: dict = {"clear": False}
        checks[cid] = row
        if comp not in ("<=", "<", ">=", ">") or not isinstance(limit, (int, float)) or isinstance(limit, bool):
            row["why"] = "no numeric limit"
            continue
        statuses = [c.get("status") for r in wrong_runs for c in r.get("checks") or [] if c.get("id") == cid]
        if len(statuses) < len(wrong_runs) or any(st != "fail" for st in statuses):
            row["why"] = f"not a clean fail on every run ({len(statuses)}/{len(wrong_runs)} reported: " \
                         f"{sorted(set(map(str, statuses)))})"
            continue
        ref_status = [c.get("status") for r in ref_runs for c in r.get("checks") or [] if c.get("id") == cid]
        if not ref_status or any(st != "pass" for st in ref_status):
            row["why"] = "the reference didn't pass it on every run"
            continue
        ref, w = attempt_values(ref_runs, cid), attempt_values(wrong_runs, cid)
        if not w and not any(_has_value(r, cid) for r in wrong_runs):
            # every attempt a ✗ with no value (the grader couldn't measure it: the thing the check
            # times never happened). It fails whatever the limit; one measured run would undo this.
            row["clear"] = True
            row["why"] = f"no value on any attempt of {len(wrong_runs)} runs (unmeasurable: fails whatever the limit)"
            continue
        if not ref or not w or any(_has_value(r, cid, missing=True) for r in wrong_runs):
            row["why"] = "no values" if not ref or not w else "some attempts had no value, some did"
            continue
        if any(compare(v, comp, limit) for v in w):
            row["why"] = "an attempt passed the limit"
            continue
        upper = comp in ("<=", "<")
        sign = 1.0 if upper else -1.0
        r_edge = max(ref) if upper else min(ref)
        w_near = min(w) if upper else max(w)
        ref_spread = max(ref) - min(ref)
        near_half = abs(statistics.median(w) - w_near)
        gap = sign * (w_near - r_edge)
        beyond = sign * (w_near - limit)
        row.update({"gap": gap, "refSpread": ref_spread, "beyondLimit": beyond, "nearHalfSpread": near_half})
        if gap <= 0 or gap < STOP_REF_SPREADS * ref_spread:
            row["why"] = f"gap {gap:.3g} to the reference < {STOP_REF_SPREADS:g} x its spread {ref_spread:.3g}"
        elif beyond <= 0 or beyond < STOP_NEAR_SPREADS * near_half:
            row["why"] = f"{beyond:.3g} past the limit < {STOP_NEAR_SPREADS:g} x its near half-spread {near_half:.3g}"
        else:
            row["clear"] = True
            row["why"] = (f"gap {gap:.3g} >= {STOP_REF_SPREADS:g} x reference spread {ref_spread:.3g}; "
                          f"{beyond:.3g} past the limit >= {STOP_NEAR_SPREADS:g} x near half-spread {near_half:.3g}")
    stop = bool(targets) and bool(wrong_runs) and ref_complete and all(c["clear"] for c in checks.values())
    why = None if stop else ("the reference didn't run its full count" if not ref_complete else
                             "no targeted check" if not targets else None)
    return {"stop": stop, "n": len(wrong_runs), "checks": checks, **({"why": why} if why else {})}


def still_open(dec: dict) -> list[str] | None:
    """The targeted checks that weren't clear (the rest of the runs grade only these: a clear check
    stops at the first runs, a marginal one gets the full count). None: grade every target (also when
    the decision couldn't be made: the reference incomplete, no targets)."""
    if dec.get("why"):
        return None
    return [k for k, c in (dec.get("checks") or {}).items() if not c.get("clear")] or None


def stop_text(name: str, dec: dict | None, total: int) -> str:
    """'wrong/x: stopped early at 10 of 50 runs (...)' or 'wrong/x: all 50 runs (marginal: ...)'."""
    if not dec:
        return f"wrong/{name}: all {total} runs"
    if dec.get("stop"):
        return (f"wrong/{name}: stopped early at {dec['n']} of {total} runs (every targeted check clear: "
                + "; ".join(f"{k}: {c['why']}" for k, c in dec["checks"].items()) + ")")
    why = dec.get("why") or "; ".join(f"{k}: {c['why']}" for k, c in dec["checks"].items() if not c["clear"])
    clear = [k for k, c in dec["checks"].items() if c["clear"]]
    return (f"wrong/{name}: all {total} runs (marginal after {dec['n']}: {why})"
            + (f"; {', '.join(clear)} clear, so graded on the first {dec['n']} only" if clear and not dec.get("why") else ""))


def seeds_for(chapter) -> list[int]:
    cal = chapter.data.get("calibration") or {}
    return list(cal.get("seeds") or DEFAULT_SEEDS)


def plan_runs(seeds: list[int], total: int) -> list[int]:
    """Spread ``total`` runs across seeds, round-robin."""
    return [seeds[i % len(seeds)] for i in range(max(total, len(seeds)))]


def calibrate(course: Course, chapter_id: str, runner: Runner, work: Path, template: Path,
              runs: int = 100, wrong_runs: int = 50, assembler=None, log=print, stop_after: int = STOP_AFTER) -> dict:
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
    wrong_runs_by, wrong_fails, stops = {}, {}, {}
    n0 = max(stop_after, len(seeds)) if stop_after > 0 else 0     # every seed before deciding
    for name in assemble.wrong_names(course, chapter_id):
        meta = assemble.wrong_meta(course, chapter_id, name)
        wrong_fails[name] = [str(x) for x in meta.get("fails") or []]
        targets = wrong_targets(chapter, wrong_fails[name])
        d = work / "wrong" / name / "repo"
        assembler(course, template, chapter_id, "start", d, name, False, True)
        plan = plan_runs(seeds, wrong_runs)
        got: list[dict] = []
        for i, seed in enumerate(plan):
            got.append(runner(d, chapter_id, "hidden", seed, work / "wrong" / name / f"run{i}", checks=targets))
            if n0 and len(got) == n0 < len(plan):
                stops[name] = early_stop(chapter, ref_runs, got, wrong_fails[name])
                if stops[name]["stop"]:
                    break
                targets = still_open(stops[name]) or targets
        wrong_runs_by[name] = got
        log(stop_text(name, stops.get(name), len(plan)))
    report = analyze(chapter, ref_runs, wrong_runs_by, wrong_fails)
    for name, dec in stops.items():
        report["wrong"][name]["earlyStop"] = dec
    versions = sorted({str(r.get("graderVersion")) for r in ref_runs if r.get("graderVersion")})
    report.update({"date": iso(utcnow()), "seeds": seeds, "runs": runs, "wrongRuns": wrong_runs, "stopAfter": n0,
                   "graderVersion": versions[-1] if versions else None})
    return report


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.calibrate")
    ap.add_argument("--chapter", required=True)
    ap.add_argument("--course-root", default=None)
    ap.add_argument("--template", default=str(DEFAULT_TEMPLATE_ROOT))
    ap.add_argument("--runs", type=int, default=100)
    ap.add_argument("--wrong-runs", type=int, default=50)
    ap.add_argument("--stop-after", type=int, default=STOP_AFTER,
                    help="a wrong solution's runs before the stopping rule (0 = always --wrong-runs)")
    ap.add_argument("--work", default="build/calibrate")
    ap.add_argument("--out", default=None, help="default chapters/<folder>/calibration.json")
    args = ap.parse_args(argv)
    course = Course(args.course_root)
    report = calibrate(course, args.chapter, gradle_runner(course.root), Path(args.work) / args.chapter,
                       Path(args.template), args.runs, args.wrong_runs, stop_after=args.stop_after)
    out = Path(args.out) if args.out else course.chapter(args.chapter).path / "calibration.json"
    write_json(out, report)
    print(f"wrote {out}: {'OK' if report['ok'] else 'CALIBRATION FAILED'}")
    print("  " + stall_line(report))
    for name, w in report["wrong"].items():
        print("  " + stop_text(name, w.get("earlyStop"), args.wrong_runs if w.get("earlyStop") else w["runs"]))
    for cid, c in report["checks"].items():
        print(f"  {cid}: limit {c['currentLimit']} -> proposed {c['proposedLimit']}  " +
              ("; ".join(c["problems"]) if c["problems"] else "ok"))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    run_cli(main)
