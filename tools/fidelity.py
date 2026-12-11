"""Two-tier grading's fidelity harness: real Phoenix vs the course's Talon model, check by check.

The fast tier would grade a student's push in stepped mode, on the world's ``SteppedTalon`` behind the
generic ``MotorIO`` (no Phoenix, WPILib simulated time, deterministic); real-time grading on the
Phoenix 6 simulator stays the authoritative gate. This tool measures whether the fast tier can be
trusted: for a chapter's states (the reference and each planted wrong solution) it grades every
real-time scenario twice on the same assembled code and the same seeds,

* real time, as students are graded (``-PperSeed=true -Prerun=false -Pregression=false``), and
* forced stepped (``-PforceMode=stepped``): ScenarioMain runs the same scenario on the model,

then compares each check per (state, seed): the values (against the check's ``fidelity.tol`` in
chapter.yml) and the verdicts (pass/fail against the check's limit). A forced-stepped run reports
which mechanisms the robot code reached through MotorIO and which through Phoenix directly
(``run.json fidelity``); a check on a Phoenix-direct mechanism isn't runnable stepped at all.

chapter.yml, per check (all optional)::

    fidelity:
      uses: [elevator]      # mechanisms the check depends on (drive arm intake elevator indexer shooter leds)
      tol: 0.005            # |stepped - real time| allowed, in the check's unit
      fastTier: true        # trusted for fast-tier grading: a disagreement fails the nightly run (alert)
      runnable: false       # known not to mean anything stepped, with `why` (e.g. it counts calls
      why: "..."            # inside given code the stepped fake replaces)

Commands::

    # one or more (chapter, state) pairs on this machine (each grade: two courseGrade runs)
    python tools/fidelity.py run --chapter 1.4 --states reference,wrong:no-refuse --work <dir> [--template ../template]
         [--set hidden|public] [--seed 1001] [--out <dir>/fid.json]
    python tools/fidelity.py run --pairs '[{"chapter":"1.4","state":"reference"}]' --work <dir> --out <file>
    # CI: the job matrix (chapter x state, packed into at most --max-jobs jobs)
    python tools/fidelity.py plan --chapters nightly|1.4,2.5 [--states all|reference] [--max-jobs 24]
    # the report over every pair's JSON: report.md, fidelity.json; exit 1 if a fastTier check disagrees
    python tools/fidelity.py report --inputs <dir> --out <dir> [--run-url URL]

No results or measurements are cached: every run grades both ways from scratch.
"""

from __future__ import annotations

import argparse
import json
import math
import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "automation"))

from courseauto import assemble, results  # noqa: E402
from courseauto.chapters import Course  # noqa: E402

MODES = ("realtime", "stepped")
# Phase 4 is still being integrated; Pro needs the student's opt-in (not in the core chain)
NIGHTLY_SKIP_PHASES = {4}


# ---------------------------------------------------------------- grading

def grade(repo: Path, chapter: str, set_: str, out: Path, extra: list[str]) -> tuple[dict, float]:
    init = ROOT / "gradle" / "course-init.gradle"
    exe = str(repo / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    out.mkdir(parents=True, exist_ok=True)
    t0 = time.time()
    log_path = out.parent / (out.name + ".gradle.log")
    with open(log_path, "w", encoding="utf-8") as log:
        subprocess.run([exe, "-q", "-I", str(init), "courseGrade", f"-Pchapter={chapter}", f"-Pset={set_}",
                        f"-Pout={out}"] + extra, cwd=repo, stdout=log, stderr=subprocess.STDOUT, check=False)
    return results.load_or_build_failure(out, chapter, set_, str(log_path)), time.time() - t0


def run_pair(course: Course, template: Path, chapter: str, state: str, work: Path, set_: str,
             seed: str | None) -> dict:
    """Grade one (chapter, state) both ways; return the pair's JSON (per check, per seed, per mode)."""
    ch = course.chapter(chapter)
    kind, _, name = state.partition(":")
    tag = f"{ch.folder}-{state.replace(':', '-')}"
    repo = work / ("repo-" + tag)
    stage = "reference" if kind == "reference" else "start"
    assemble.assemble(course, template, ch.id, stage, repo, name or None, ch.id == "pro", True)
    pair = {"chapter": ch.id, "state": state, "set": set_, "seed": seed, "grades": {}}
    for mode in MODES:
        extra = ["-PperSeed=true", "-Prerun=false", "-Pregression=false"]
        if seed:
            extra.append(f"-Pseed={seed}")
        if mode == "stepped":
            extra.append("-PforceMode=stepped")
        res, secs = grade(repo, ch.id, set_, work / f"{tag}-{mode}", extra)
        print(f"== {ch.id} {state} {mode}: {secs:.0f} s (grader {res.get('durationSec')} s)", flush=True)
        build = res.get("build") or {}
        pair["grades"][mode] = {
            "seconds": round(secs, 1),
            "graderSeconds": res.get("durationSec"),
            "build": {"ok": build.get("ok", True), "message": (build.get("message") or "")[:2000] or None},
            "hostStalls": res.get("hostStalls"),
            "checks": [{k: c.get(k) for k in ("id", "kind", "status", "value", "limit", "comparator", "unit",
                                               "scenario", "perSeed", "message")}
                       for c in res.get("checks") or []],
        }
        for c in res.get("checks") or []:
            print(f"   {c.get('id'):28s} {mode:8s} {c.get('status'):7s} {c.get('value')}", flush=True)
    shutil_rm(repo)
    return pair


def shutil_rm(p: Path) -> None:
    import shutil
    shutil.rmtree(p, ignore_errors=True)


def cmd_run(args) -> int:
    course = Course(ROOT)
    work = Path(args.work)
    work.mkdir(parents=True, exist_ok=True)
    if args.pairs:
        pairs = json.loads(args.pairs)
    else:
        if not args.chapter:
            raise SystemExit("--chapter or --pairs")
        states = args.states.split(",") if args.states else all_states(course, args.chapter)
        pairs = [{"chapter": args.chapter, "state": s} for s in states]
    out = []
    for p in pairs:
        try:
            out.append(run_pair(course, Path(args.template), p["chapter"], p["state"], work, args.set, args.seed))
        except Exception as e:  # one broken state must not lose the others
            out.append({"chapter": p["chapter"], "state": p["state"], "error": f"{type(e).__name__}: {e}"})
            print(f"== {p['chapter']} {p['state']}: ERROR {e}", flush=True)
    dest = Path(args.out) if args.out else work / "fidelity-pairs.json"
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(json.dumps(out, indent=1) + "\n", encoding="utf-8")
    print(f"wrote {dest}")
    return 0


# ---------------------------------------------------------------- planning

def all_states(course: Course, chapter: str) -> list[str]:
    return ["reference"] + [f"wrong:{w}" for w in assemble.wrong_names(course, chapter)]


def has_realtime(ch) -> bool:
    return any(c.get("kind") == "realtime" for c in ch.checks)


def nightly_chapters(course: Course) -> list[str]:
    out = []
    for cid in course.existing():
        ch = course.chapter(cid)
        if ch.phase in NIGHTLY_SKIP_PHASES or cid == "pro" or not has_realtime(ch):
            continue
        out.append(cid)
    return out


def cmd_plan(args) -> int:
    course = Course(ROOT)
    chapters = nightly_chapters(course) if args.chapters in ("nightly", "all") else \
        [course.chapter(c).id for c in args.chapters.split(",") if c.strip()]
    pairs = []
    for cid in chapters:
        states = ["reference"] if args.states == "reference" else all_states(course, cid)
        pairs += [{"chapter": cid, "state": s} for s in states]
    n = max(1, min(args.max_jobs, len(pairs)))
    jobs = [{"key": f"job{i + 1:02d}", "pairs": json.dumps(pairs[i::n])} for i in range(n)] if pairs else []
    plan = {"chapters": chapters, "pairs": len(pairs), "jobs": len(jobs)}
    text = json.dumps(jobs)
    gh_out = os.environ.get("GITHUB_OUTPUT")
    if gh_out:
        with open(gh_out, "a", encoding="utf-8") as f:
            f.write(f"jobs={text}\nplan={json.dumps(plan)}\n")
    print(json.dumps(plan))
    print(text)
    return 0


# ---------------------------------------------------------------- comparing

def fid_cfg(course: Course, chapter: str, check_id: str) -> dict:
    try:
        c = course.chapter(chapter).check(check_id) or {}
    except Exception:
        c = {}
    return c.get("fidelity") or {}


def runnable(uses: list[str] | None, fid: dict | None) -> tuple[bool | None, str]:
    """Is the check runnable on the model in this forced-stepped run? (None: can't tell)."""
    if not fid:
        return None, "no device report (the scenario isn't real time, or the run failed early)"
    direct = fid.get("phoenixDirect") or {}
    sub = fid.get("substituted") or []
    if uses is not None:  # declared (an empty list: the check needs no simulated mechanism)
        hit = [u for u in uses if u in direct]
        if hit:
            return False, "Phoenix-direct: " + ", ".join(f"{u} {direct[u]}" for u in hit)
        notes = [f"{u} course-substituted" for u in uses if u in sub]
        return True, "; ".join(notes)
    if direct:
        return None, "undeclared uses; Phoenix-direct here: " + ", ".join(direct)
    return True, ""


def verdict(status: str | None) -> str | None:
    return status if status in ("pass", "fail") else None


def compare_pair(course: Course, pair: dict) -> list[dict]:
    """One row per (check, seed): both modes' status and value, delta, runnable, agreement."""
    rows = []
    g = pair.get("grades") or {}
    rt = {c["id"]: c for c in (g.get("realtime") or {}).get("checks") or []}
    st = {c["id"]: c for c in (g.get("stepped") or {}).get("checks") or []}
    for cid, rc in rt.items():
        sc = st.get(cid)
        rseeds = {s["seed"]: s for s in rc.get("perSeed") or []}
        sseeds = {s["seed"]: s for s in (sc or {}).get("perSeed") or []}
        if not rseeds:
            continue  # contract-only check (no scenario): same in both modes by construction
        if any(s.get("mode") not in (None, "realtime") for s in rseeds.values()):
            continue  # a stepped or replay scenario: already the fast tier
        cfg = fid_cfg(course, pair["chapter"], cid)
        tol = cfg.get("tol")
        for seed, r in sorted(rseeds.items()):
            s = sseeds.get(seed) or {}
            ok, why = runnable(cfg.get("uses"), s.get("fidelity"))
            if cfg.get("runnable") is False:
                ok, why = False, cfg.get("why") or "chapter.yml: not runnable stepped"
            rv, sv = r.get("value"), s.get("value")
            delta = sv - rv if isinstance(rv, (int, float)) and isinstance(sv, (int, float)) else None
            rvd, svd = verdict(r.get("status")), verdict(s.get("status"))
            rows.append({
                "chapter": pair["chapter"], "state": pair["state"], "check": cid, "seed": seed,
                "unit": rc.get("unit"), "limit": rc.get("limit"), "comparator": rc.get("comparator"),
                "realtime": {"status": r.get("status"), "value": rv, "reason": r.get("reason"), "error": r.get("error")},
                "stepped": {"status": s.get("status"), "value": sv, "error": s.get("error")},
                "delta": delta, "tol": tol,
                "withinTol": within_tol(rv, sv, tol, rc.get("limit"), rvd is not None and rvd == svd),
                "agree": None if rvd is None or svd is None else rvd == svd,
                "runnable": ok, "why": why, "variation": r.get("variation"),
                "fastTier": bool(cfg.get("fastTier")), "uses": cfg.get("uses"),
            })
    return rows


FAR = 5  # a drift can't matter when both values sit this many tolerances from the limit, same side


def within_tol(rv, sv, tol, limit, agree: bool) -> bool | None:
    """|stepped - real time| <= tol, or both values far (FAR x tol) from the limit on the same side."""
    if not isinstance(rv, (int, float)) or not isinstance(sv, (int, float)) or tol is None:
        return None
    if abs(sv - rv) <= float(tol):
        return True
    if agree and isinstance(limit, (int, float)):
        return min(abs(rv - limit), abs(sv - limit)) > FAR * float(tol)
    return False


def summarize(rows: list[dict]) -> list[dict]:
    """Per check, over every state and seed."""
    by: dict[tuple, list[dict]] = {}
    for r in rows:
        by.setdefault((r["chapter"], r["check"]), []).append(r)
    out = []
    for (cid, check), rs in by.items():
        judged = [r for r in rs if r["agree"] is not None]
        agree = sum(1 for r in judged if r["agree"])
        deltas = [abs(r["delta"]) for r in rs if r["delta"] is not None]
        run_flags = {r["runnable"] for r in rs}
        runnable_ = False if False in run_flags else (None if None in run_flags else True)
        tol = rs[0]["tol"]
        within = [r["withinTol"] for r in rs if r["withinTol"] is not None]
        if runnable_ is False:
            status = "not runnable"
        elif not judged:
            status = "no verdicts"
        elif agree == len(judged) and within and sum(within) < len(within):
            status = "agrees, values drift past tol"
        elif agree == len(judged) and len(judged) == len(rs):
            status = "agrees"
        elif agree == len(judged):
            status = "agrees (some runs unsure/error)"
        else:
            status = "disagrees"
        out.append({
            "chapter": cid, "check": check, "unit": rs[0]["unit"], "uses": rs[0]["uses"],
            "runs": len(rs), "judged": len(judged), "agree": agree, "status": status,
            "runnable": runnable_, "why": sorted({r["why"] for r in rs if r["why"]}),
            "maxAbsDelta": max(deltas) if deltas else None, "tol": tol,
            "withinTol": None if not within else sum(within), "fastTier": rs[0]["fastTier"],
            "disagreements": [f"{r['state']} s{r['seed']}: real time {r['realtime']['status']} {fmt(r['realtime']['value'])}"
                              f" vs stepped {r['stepped']['status']} {fmt(r['stepped']['value'])}"
                              for r in rs if r["agree"] is False][:8],
        })
    return out


def fmt(v) -> str:
    if v is None:
        return "–"
    if isinstance(v, float):
        if math.isnan(v):
            return "NaN"
        return f"{v:.4g}"
    return str(v)


def render(summary: list[dict], pairs: list[dict], meta: dict) -> str:
    lines = ["# Fidelity: real Phoenix vs the course's Talon model", ""]
    if meta.get("runUrl"):
        lines.append(f"Run: {meta['runUrl']}  ")
    lines.append(f"Ref: `{meta.get('ref')}`, template `{meta.get('templateRef')}`, set `{meta.get('set')}`. "
                 f"{len(pairs)} (chapter, state) pairs.")
    lines.append("")
    lines.append("A verdict agrees when the forced-stepped run passes/fails the check's limit exactly as the "
                 "real-time run on the same code and seed did. Δ = stepped − real time.")
    lines.append("")
    lines.append("| Chapter | Check | Uses | Runnable stepped | Verdicts agree | max \\|Δ\\| | tol | within tol | Status |")
    lines.append("|---|---|---|---|---|---|---|---|---|")
    for s in summary:
        run_txt = {True: "yes", False: "no", None: "?"}[s["runnable"]]
        if s["why"]:
            run_txt += " (" + "; ".join(s["why"])[:120] + ")"
        flag = " **fast tier**" if s["fastTier"] else ""
        lines.append(f"| {s['chapter']} | `{s['check']}`{flag} | {', '.join(s['uses'] or []) or '–'} | {run_txt} | "
                     f"{s['agree']}/{s['judged']}" + (f" (of {s['runs']})" if s['judged'] != s['runs'] else "")
                     + f" | {fmt(s['maxAbsDelta'])} {s['unit'] or ''} | {fmt(s['tol'])} | "
                     f"{'–' if s['withinTol'] is None else str(s['withinTol']) + '/' + str(s['runs'])} | {s['status']} |")
    dis = [s for s in summary if s["disagreements"]]
    if dis:
        lines += ["", "## Disagreements", ""]
        for s in dis:
            lines.append(f"- {s['chapter']} `{s['check']}`:")
            lines += [f"  - {d}" for d in s["disagreements"]]
    errs = [p for p in pairs if p.get("error")]
    bad_builds = [(p, m) for p in pairs for m, g in (p.get("grades") or {}).items() if not g["build"]["ok"]]
    if errs or bad_builds:
        lines += ["", "## Pairs that didn't grade", ""]
        lines += [f"- {p['chapter']} {p['state']}: {p['error']}" for p in errs]
        lines += [f"- {p['chapter']} {p['state']} ({m}): build failed" for p, m in bad_builds]
    lines += ["", "## Time", "", "| Chapter | State | real time s | stepped s |", "|---|---|---|---|"]
    for p in pairs:
        g = p.get("grades") or {}
        lines.append(f"| {p['chapter']} | {p['state']} | {(g.get('realtime') or {}).get('seconds', '–')} | "
                     f"{(g.get('stepped') or {}).get('seconds', '–')} |")
    return "\n".join(lines) + "\n"


def cmd_report(args) -> int:
    course = Course(ROOT)
    pairs = []
    for f in sorted(Path(args.inputs).rglob("*.json")):
        try:
            data = json.loads(f.read_text(encoding="utf-8"))
        except (ValueError, OSError):
            continue
        if isinstance(data, list) and all(isinstance(x, dict) and "state" in x for x in data):
            pairs += data
    pairs.sort(key=lambda p: (course.index(p["chapter"]) if course.has(p["chapter"]) else 999, p["state"]))
    rows = [r for p in pairs for r in compare_pair(course, p)]
    summary = summarize(rows)
    meta = {"runUrl": args.run_url, "ref": args.ref, "templateRef": args.template_ref,
            "set": pairs[0].get("set") if pairs else None}
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    md = render(summary, pairs, meta)
    (out / "report.md").write_text(md, encoding="utf-8")
    alerts = [s for s in summary if s["fastTier"] and (s["status"] != "agrees" or
                                                       (s["withinTol"] is not None and s["withinTol"] < s["runs"]))]
    (out / "fidelity.json").write_text(json.dumps({"meta": meta, "summary": summary, "rows": rows,
                                                   "alerts": [a["check"] for a in alerts]}, indent=1) + "\n",
                                       encoding="utf-8")
    # tools/ci_prove.py --fidelity reads these two, like a prove run's
    alert_line = "\nALERT: fast-tier checks drifted: " + ", ".join(a["check"] for a in alerts) + "\n" if alerts else ""
    (out / "verdict.txt").write_text(md + alert_line, encoding="utf-8")
    (out / "result.json").write_text(json.dumps({"ok": not alerts, "alerts": [a["check"] for a in alerts]}) + "\n",
                                     encoding="utf-8")
    print(md)
    summ = os.environ.get("GITHUB_STEP_SUMMARY")
    if summ:
        with open(summ, "a", encoding="utf-8") as f:
            f.write(md)
    if alerts:
        print("ALERT: fast-tier checks drifted from real Phoenix: " + ", ".join(a["check"] for a in alerts))
        return 1
    return 0


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--chapter")
    r.add_argument("--states", help="comma list: reference, wrong:<name> (default: reference + every wrong)")
    r.add_argument("--pairs", help='JSON list of {"chapter","state"} (CI)')
    r.add_argument("--work", required=True)
    r.add_argument("--template", default=str(ROOT.parent / "template"))
    r.add_argument("--set", default="hidden", choices=["hidden", "public"])
    r.add_argument("--seed", default=None, help="only this seed")
    r.add_argument("--out", default=None)
    p = sub.add_parser("plan")
    p.add_argument("--chapters", default="nightly")
    p.add_argument("--states", default="all", choices=["all", "reference"])
    p.add_argument("--max-jobs", type=int, default=24)
    rep = sub.add_parser("report")
    rep.add_argument("--inputs", required=True)
    rep.add_argument("--out", required=True)
    rep.add_argument("--run-url", default=None)
    rep.add_argument("--ref", default=None)
    rep.add_argument("--template-ref", default=None)
    args = ap.parse_args()
    return {"run": cmd_run, "plan": cmd_plan, "report": cmd_report}[args.cmd](args)


if __name__ == "__main__":
    sys.exit(main())
