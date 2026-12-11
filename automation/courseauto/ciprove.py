"""Prove and calibrate chapters on GitHub's runners (`.github/workflows/prove.yml`, `variance.yml`).

The workflows run from the default branch, but the code under test is any ref of the course repo
(an author's `ci/*` branch, often based on an older commit). So this module (the workflow's copy,
checked out in `.ci/`) never imports the ref's Python: it reads the ref's chapter files with its
own loaders and runs the ref's own tools as subprocesses (`tools/prove_chapter.py`,
`python -m courseauto.assemble`, `gradlew -I <ref>/gradle/course-init.gradle courseGrade`).

    plan       which chapters to prove, and the calibration shards (job matrix outputs); with
               ``--stop-after N`` (variance, nightly calibration) a wrong solution's first N runs only;
               skipped when tools/ci_prove.py planned client-side (prove.yml's ``plan`` input,
               ``plan_for``)
    decide     after those: the sequential stopping rule (calibrate.early_stop) per wrong solution;
               the remaining runs of the marginal ones, on their checks that weren't clear
               (variance.yml / calibrate.yml's ``more`` jobs)
    java       the JDK major version a ref + template build with (a job that had no plan job)
    prove      run the ref's prove_chapter.py --hidden for one chapter; JSON of its verdict
    shard      grade one state (reference or wrong:<name>) for some of a chapter's calibration runs
               (a wrong solution: only the checks its WRONG.yml names, ``-Pchecks``)
    aggregate  merge every job's JSON: calibration analysis (courseauto.calibrate.analyze),
               markdown summary, verdict text (what tools/ci_prove.py prints), result.json

Layout in a job: `.ci/` (this repo at the workflow's commit), `course/` (the ref), `template/`
(robot-template at the requested ref).
"""

from __future__ import annotations

import argparse
import json
import math
import os
import re
import subprocess
import sys
import time
from pathlib import Path

from . import calibrate, results
from .chapters import Course
from .common import COMPARATOR_SYMBOL, CourseError, append_step_summary, compare, fmt_num, load_yaml, run_cli, \
    set_output, write_json, write_text

# Changes under these paths affect only the chapter they name.
CHAPTER_PATH = re.compile(r"^chapters/([^/]+)/(.*)$")
SCENARIO_PATH = re.compile(r"^grader/src/main/java/frccourse/scenarios/([^/]+)/")
# Changes here affect no chapter's grading.
NEUTRAL = re.compile(r"^(docs/|\.github/|automation/(?!courseauto/assemble\.py)|tools/(?!prove_chapter\.py)"
                     r"|mkdocs\.yml$|roster\.yml$|chapters/order\.yml$|[^/]+\.md$|\.gitignore$|\.gitattributes$)")
STACKING = ("materials/", "reference/")   # later chapters assemble on top of these


def _git(repo: Path, *args: str) -> str:
    return subprocess.run(["git", "-C", str(repo), *args], check=True, capture_output=True,
                          text=True).stdout.strip()


# ---------------------------------------------------------------- plan

def changed_chapters(course: Course, files: list[str], template_changed: bool = False) -> list[str]:
    """Pure: the existing chapters a diff touches (in course order).

    A chapter's own folder or scenarios package -> that chapter; its materials/ or reference/ ->
    also every later chapter (they assemble on top of it); shared code (world, grader, gradle,
    assemble, prove_chapter, ...) or a template change -> every chapter. Docs, workflows and other
    automation -> none."""
    existing = course.existing()
    if template_changed:
        return existing
    hit: set[str] = set()
    stack_from: int | None = None
    for f in files:
        m = CHAPTER_PATH.match(f)
        if m and m.group(1) != "order.yml":
            cid = course.by_folder(m.group(1))
            if cid is None:
                continue
            hit.add(cid)
            if m.group(2).startswith(STACKING):
                i = course.index(cid)
                stack_from = i if stack_from is None else min(stack_from, i)
            continue
        m = SCENARIO_PATH.match(f)
        if m:
            cid = course.by_folder(m.group(1))
            if cid is not None:
                hit.add(cid)
            continue
        if NEUTRAL.match(f):
            continue
        return existing
    if stack_from is not None:
        hit |= {c for c in existing if course.index(c) > stack_from}
    return [c for c in existing if c in hit]


def resolve_chapters(course: Course, spec: str, files: list[str] | None, template_changed: bool) -> list[str]:
    spec = (spec or "").strip()
    if spec in ("all-changed", ""):
        return changed_chapters(course, files or [], template_changed)
    if spec == "all":
        return course.existing()
    out = []
    for raw in spec.split(","):
        raw = raw.strip()
        if not raw:
            continue
        if not course.has(raw):
            raise CourseError(f"unknown chapter {raw!r}")
        cid = str(course.entry(raw)["id"])
        if not course.chapter(cid).exists:
            raise CourseError(f"chapter {cid} has no chapter.yml at this ref")
        if cid not in out:
            out.append(cid)
    return out


def wrong_names(course: Course, chapter_id: str) -> list[str]:
    d = course.chapter(chapter_id).path / "wrong"
    return sorted(p.name for p in d.iterdir() if p.is_dir()) if d.is_dir() else []


def wrong_fails(course: Course, chapter_id: str, name: str) -> list[str]:
    p = course.chapter(chapter_id).path / "wrong" / name / "WRONG.yml"
    meta = (load_yaml(p) or {}) if p.exists() else {}
    return [str(x) for x in meta.get("fails") or []]


MAX_JOBS = 256   # GitHub's limit on one job matrix


def first_runs(stop_after: int, seeds: int) -> int:
    """A wrong solution's runs before the stopping rule: at least one per hidden seed (0 = no rule)."""
    return max(stop_after, seeds) if stop_after > 0 else 0


def _batches(cid: str, state: str, total: int, start: int, end: int, size: int, tag: str = "",
             checks: list[str] | None = None) -> list[dict]:
    out = []
    for k, b in enumerate(range(start, end, size)):
        idx = list(range(b, min(end, b + size)))
        out.append({"chapter": cid, "state": state, "total": total, "indices": ",".join(map(str, idx)),
                    "key": f"{cid}-{state.replace(':', '-')}-{tag}{k if tag else b // size}",
                    "checks": ",".join(checks or [])})
    return out


def _fit(build, shard_size: int, most: int, max_jobs: int) -> list[dict]:
    """build(size) with the smallest size >= shard_size whose matrix fits GitHub's limit."""
    size = max(1, shard_size)
    while True:
        out = build(size)
        if len(out) <= max_jobs or size >= most:
            return out
        size += 1


def plan_shards(course: Course, chapters: list[str], runs: int, wrong_runs: int, shard_size: int,
                stop_after: int = 0, max_jobs: int = MAX_JOBS) -> list[dict]:
    """Pure: one matrix entry per (chapter, state, batch of run indices). ``stop_after`` > 0: a wrong
    solution gets only its first runs (``first_runs``) here; ``decide`` plans the rest. The batch
    grows past ``shard_size`` if the matrix would exceed GitHub's ``max_jobs``."""
    def build(size: int) -> list[dict]:
        out = []
        for cid in chapters:
            seeds = len(calibrate.seeds_for(course.chapter(cid)))
            states = [("reference", runs)] + [(f"wrong:{w}", wrong_runs) for w in wrong_names(course, cid)]
            for state, total in states:
                total = max(total, seeds)
                n0 = first_runs(stop_after, seeds) if state != "reference" else 0
                out += _batches(cid, state, total, 0, min(total, n0) if n0 else total, size)
        return out
    return _fit(build, shard_size, max(runs, wrong_runs, 1), max_jobs)


def decide(course: Course, plan: dict, shards: list[dict], max_jobs: int = MAX_JOBS) -> dict:
    """Pure: the sequential stopping rule after the first runs (``plan["shards"]``, results in
    ``shards``). Per wrong solution that ran fewer than its total: calibrate.early_stop against the
    reference's full count from this same run; not stopped -> its remaining runs, grading only the
    targeted checks that weren't clear. Returns {"shards": [...], "decisions": {chapter: {wrong: ...}}}."""
    stop_after = int(plan.get("stopAfter") or 0)
    if stop_after <= 0:
        return {"shards": [], "decisions": {}}
    runs: dict[tuple, list] = {}
    errors: set[tuple] = set()
    for s in shards:
        runs.setdefault((s["chapter"], s["state"]), []).extend(s.get("runs") or [])
        if s.get("error"):
            errors.add((s["chapter"], s["state"]))
    planned: dict[tuple, int] = {}
    totals: dict[tuple, int] = {}
    for e in plan.get("shards") or []:
        k = (e["chapter"], e["state"])
        planned[k] = planned.get(k, 0) + len(e["indices"].split(","))
        totals[k] = int(e["total"])
    decisions: dict[str, dict] = {}
    pending = []
    for cid in plan.get("chapters") or []:
        if (cid, "reference") not in planned:
            continue
        ch = course.chapter(cid)
        ref = sorted(runs.get((cid, "reference"), []), key=lambda r: r.get("index", 0))
        ref_complete = len(ref) >= planned[(cid, "reference")] and (cid, "reference") not in errors
        for w in wrong_names(course, cid):
            k = (cid, f"wrong:{w}")
            done, total = planned.get(k, 0), totals.get(k, 0)
            if done >= total:
                continue
            got = sorted(runs.get(k, []), key=lambda r: r.get("index", 0))
            if len(got) < done or k in errors:
                dec = {"stop": False, "n": len(got), "checks": {},
                       "why": f"only {len(got)} of its first {done} runs reported"}
            else:
                dec = calibrate.early_stop(ch, ref, got, wrong_fails(course, cid, w), ref_complete)
            decisions.setdefault(cid, {})[w] = dec
            if not dec["stop"]:
                pending.append((cid, k[1], total, done, calibrate.still_open(dec)))

    def build(size: int) -> list[dict]:
        out = []
        for cid, state, total, done, checks in pending:
            out += _batches(cid, state, total, done, total, size, "more", checks)
        return out
    most = max([p[2] for p in pending] + [1])
    return {"shards": _fit(build, int(plan.get("shardSize") or 5), most, max_jobs), "decisions": decisions}


JAVA_DECL = re.compile(r"JavaVersion\.VERSION_(\d+)|JavaLanguageVersion\.of\((\d+)\)|options\.release\s*=\s*(\d+)")
DEFAULT_JAVA = 17


def java_version(*build_files: Path) -> int:
    """The JDK the ref's builds ask for (2026 stack: 17; the 2027 port: 25): the highest version any
    of these files declares (a ``.java-version`` file or a build script), else 17."""
    found = []
    for f in build_files:
        if f.is_file() and f.name == ".java-version":
            v = f.read_text(encoding="utf-8").strip()
            if v.isdigit():
                found.append(int(v))
        elif f.is_file():
            for m in JAVA_DECL.finditer(f.read_text(encoding="utf-8", errors="replace")):
                found.append(int(next(g for g in m.groups() if g)))
    return max(found, default=DEFAULT_JAVA)


# Rough seconds of a prove on a GitHub runner (one scenario JVM at a time): what packing goes by.
SECS_REALTIME, SECS_STEPPED, SECS_STATE, SECS_JOB = 30, 8, 20, 90
PACK_MIN_SECS = 600     # a packed job may run this long, or as long as the longest chapter


def expected_prove_secs(course: Course, chapter_id: str) -> int:
    """Pure, rough: a prove of ``chapter_id`` as tools/prove_chapter.py runs it (reference public +
    its regression line + hidden seeds, the start state to its first ✗, each wrong solution's public
    set), without the job's own setup (SECS_JOB)."""
    def scenarios(cid: str, hidden: bool) -> tuple[int, int]:
        kinds: dict[str, str] = {}
        for c in course.chapter(cid).checks:
            if c.get("scenario") and c.get("kind") != "pr" and (c.get("hidden") or not hidden):
                kinds[c["scenario"]] = "realtime" if c.get("kind") == "realtime" or kinds.get(c["scenario"]) == "realtime" \
                    else "stepped"
        rt = sum(1 for k in kinds.values() if k == "realtime")
        return rt, len(kinds) - rt

    def secs(rt: int, st: int, times: int = 1) -> int:
        return times * (rt * SECS_REALTIME + st * SECS_STEPPED) + SECS_STATE

    ch = course.chapter(chapter_id)
    rt, st = scenarios(chapter_id, False)
    total = secs(rt, st)                                             # reference public
    m = course.latest_milestone_before(chapter_id)
    if m and course.chapter(m).exists:
        total += secs(*scenarios(m, False)) - SECS_STATE             # its regression line
    hrt, hst = scenarios(chapter_id, True)
    total += secs(hrt, hst, len(calibrate.seeds_for(ch)))            # reference hidden
    total += secs(min(rt, 1), min(st, 1))                            # start: to the first ✗
    total += len(wrong_names(course, chapter_id)) * secs(rt, st)     # each wrong, public
    if ch.data.get("event"):
        n = len((ch.data["event"] or {}).get("failures") or [])
        total += 4 * n * secs(rt, st)                                # 5.3: reference + fixed, both sets
    return total


def pack(course: Course, chapters: list[str], min_secs: int = PACK_MIN_SECS) -> list[str]:
    """Pure: chapters into prove jobs (comma lists), first-fit decreasing on expected seconds: small
    chapters share a job (one checkout, JDK and Gradle setup, one queue slot) as long as the job isn't
    longer than the longest chapter alone (or ``min_secs``). Job order follows the course."""
    est = {c: expected_prove_secs(course, c) for c in chapters}
    cap = max([min_secs, *est.values()])
    bins: list[list[str]] = []
    load: list[int] = []
    for c in sorted(chapters, key=lambda x: -est[x]):
        for i, b in enumerate(bins):
            if load[i] + est[c] <= cap:
                b.append(c)
                load[i] += est[c]
                break
        else:
            bins.append([c])
            load.append(est[c])
    for b in bins:
        b.sort(key=chapters.index)
    bins.sort(key=lambda b: chapters.index(b[0]))
    return [",".join(b) for b in bins]


def plan_for(course: Course, chapters: list[str], mode: str, calibrate: bool, runs: int, wrong_runs: int,
             shard_size: int, packed: bool = False, stop_after: int = 0) -> dict:
    """Pure: the jobs for resolved chapters: ``prove`` (one job per chapter, or with ``packed`` per
    comma list of chapters, see ``pack``) and calibration ``shards``. Also what tools/ci_prove.py
    sends as prove.yml's ``plan`` input (no plan job; it packs)."""
    if mode == "variance":
        if len(chapters) != 1:
            raise CourseError("variance: give exactly one chapter")
        return {"prove": [], "shards": plan_shards(course, chapters, runs, runs, shard_size, stop_after)}
    if mode == "calibrate":
        # the nightly calibration: every chapter's reference and wrong solutions, no prove
        return {"prove": [], "shards": plan_shards(course, chapters, runs, wrong_runs, shard_size, stop_after)}
    return {"prove": pack(course, chapters) if packed else list(chapters),
            "shards": plan_shards(course, chapters, runs, wrong_runs, shard_size) if calibrate else []}


def cmd_java(args) -> int:
    """Print the JDK major version for a job that had no plan job (prove.yml's ``plan`` input)."""
    if str(args.java or "auto").strip() not in ("", "auto"):
        java = int(args.java)
    else:
        course_root, template = Path(args.course_root), Path(args.template)
        java = java_version(course_root / ".java-version", course_root / "build.gradle", template / "build.gradle")
    if args.out:
        write_text(args.out, f"{java}" + chr(10))
    print(java)
    return 0


def cmd_plan(args) -> int:
    course_root = Path(args.course_root)
    course = Course(course_root)
    files: list[str] = []
    template_changed = False
    base = None
    if args.chapters.strip() in ("all-changed", ""):
        base = _git(course_root, "merge-base", "HEAD", args.base)
        files = [f for f in _git(course_root, "diff", "--name-only", base, "HEAD").splitlines() if f]
        if args.template:
            t = Path(args.template)
            template_changed = _git(t, "rev-parse", "HEAD") != _git(t, "rev-parse", args.template_base)
    chapters = resolve_chapters(course, args.chapters, files, template_changed)
    calib = str(args.calibrate).lower() in ("true", "1", "yes")
    stop_after = max(0, args.stop_after) if args.mode in ("variance", "calibrate") else 0
    planned = plan_for(course, chapters, args.mode, calib, args.runs, args.wrong_runs, args.shard_size,
                       stop_after=stop_after)
    shards, prove = planned["shards"], planned["prove"]
    calib = calib or args.mode == "calibrate"
    sha = _git(course_root, "rev-parse", "HEAD")
    tsha = _git(Path(args.template), "rev-parse", "HEAD") if args.template else ""
    if str(args.java or "auto").strip() in ("", "auto"):
        java = java_version(course_root / ".java-version", course_root / "build.gradle",
                            *([Path(args.template) / "build.gradle"] if args.template else []))
    else:
        java = int(args.java)
    set_output("java", str(java))
    set_output("chapters", json.dumps(prove))
    set_output("shards", json.dumps(shards))
    set_output("sha", sha)
    set_output("template_sha", tsha)
    set_output("plan", json.dumps({"mode": args.mode, "chapters": chapters, "shards": shards, "sha": sha,
                                   "templateSha": tsha, "calibrate": calib, "runs": args.runs,
                                   "wrongRuns": args.runs if args.mode == "variance" else args.wrong_runs,
                                   "stopAfter": stop_after, "shardSize": args.shard_size}))
    lines = [f"course {sha[:10]}, template {tsha[:10]}, Java {java}"]
    if base:
        lines.append(f"all-changed: diff against merge-base {base[:10]} ({len(files)} files"
                     + (", template differs from its main" if template_changed else "") + ")")
    lines.append("chapters: " + (", ".join(chapters) or "(none)"))
    lines.append(f"calibration shards: {len(shards)}" + (
        f" (each wrong solution's first {stop_after} runs, at least one per seed; then the stopping rule)"
        if stop_after else ""))
    print("\n".join(lines))
    append_step_summary("### Plan\n\n" + "\n".join("- " + ln for ln in lines))
    return 0


# ---------------------------------------------------------------- prove

def collect_prove(work: Path) -> list[dict]:
    """The results.json of every state/set prove_chapter.py graded (``<work>/<state>-<set>/``)."""
    out = []
    for d in sorted(work.glob("*-*")):
        if not d.is_dir() or d.name.startswith("repo-"):
            continue
        state, _, set_ = d.name.rpartition("-")
        if set_ not in ("public", "hidden"):
            continue
        state = "wrong:" + state[len("wrong-"):] if state.startswith("wrong-") else state
        res = results.load_or_build_failure(d, "?", set_, str(d.parent / (d.name + ".gradle.log")))
        out.append({"state": state, "set": set_, "build": _build(res), "durationSec": res.get("durationSec"),
                    "hostStalls": res.get("hostStalls"), "timewarp": res.get("timewarp"), "machine": res.get("machine"),
                    "checks": [_check(c) for c in res.get("checks") or []]})
    return out


def _build(res: dict) -> dict:
    b = res.get("build") or {}
    return {"ok": b.get("ok", True), "message": (str(b.get("message"))[:3000] if b.get("message") else None)}


def _check(c: dict) -> dict:
    return {k: c.get(k) for k in ("id", "kind", "status", "value", "limit", "comparator", "unit", "seed", "runs",
                                  "variation", "pattern", "hostStall", "stall", "reason")}


def cmd_prove(args) -> int:
    """One chapter, or a packed comma list of chapters one after the other (each in <work>/<id>/)."""
    chapters = [c.strip() for c in args.chapter.split(",") if c.strip()]
    if len(chapters) == 1:
        return prove_one(args, chapters[0], Path(args.work), Path(args.out))
    for cid in chapters:
        prove_one(args, cid, Path(args.work) / cid, Path(args.out).with_name(f"prove-{cid}.json"))
    return 0


def prove_one(args, chapter: str, work: Path, out: Path) -> int:
    course_root = Path(args.course_root).resolve()
    work = work.resolve()
    env = dict(os.environ, PYTHONPATH=str(course_root / "automation"), PYTHONUTF8="1")
    cmd = [sys.executable, "-u", str(course_root / "tools" / "prove_chapter.py"), "--chapter", chapter,
           "--work", str(work), "--template", str(Path(args.template).resolve())]
    if not args.public_only:
        cmd.append("--hidden")
    t0 = time.time()
    lines: list[str] = []
    proc = subprocess.Popen(cmd, cwd=course_root, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding="utf-8", errors="replace")
    for line in proc.stdout:
        sys.stdout.write(line)
        sys.stdout.flush()
        lines.append(line.rstrip("\n"))
    rc = proc.wait()
    secs = time.time() - t0
    last = next((ln.strip() for ln in reversed(lines) if ln.strip()), "")
    report = {"chapter": chapter, "rc": rc, "proved": rc == 0 and last == "PROVED", "secs": round(secs, 1),
              "log": "\n".join(lines), "states": collect_prove(work)}
    write_json(out, report)
    return 0   # the verdict is the aggregate job's; this job only fails if it couldn't run at all


# ---------------------------------------------------------------- shard

def cmd_shard(args) -> int:
    course_root = Path(args.course_root).resolve()
    template = Path(args.template).resolve()
    course = Course(course_root)
    ch = course.chapter(args.chapter)
    seeds = calibrate.seeds_for(ch)
    plan = calibrate.plan_runs(seeds, args.total)
    kind, _, name = args.state.partition(":")
    work = Path(args.work).resolve()
    repo = work / "repo"
    env = dict(os.environ, PYTHONPATH=str(course_root / "automation"), PYTHONUTF8="1")
    t0 = time.time()
    # a wrong solution grades only the checks it should fail (their scenarios): calibration and
    # variance read nothing else of it; prove_chapter.py checks it fails exactly those
    targets = calibrate.wrong_targets(ch, wrong_fails(course, ch.id, name)) if kind == "wrong" else None
    if kind == "wrong" and (args.checks or "").strip():
        # decide's remaining runs: only the targeted checks that weren't clear after the first runs
        targets = [c for c in args.checks.split(",") if c.strip()]
    report = {"chapter": args.chapter, "state": args.state, "total": args.total, "seeds": seeds, "runs": [],
              "checks": targets, "error": None}
    cmd = [sys.executable, "-m", "courseauto.assemble", "--course-root", str(course_root), "--template",
           str(template), "--upto", args.chapter, "--stage", "reference" if kind == "reference" else "start",
           "--out", str(repo), "--force"] + (["--wrong", name] if kind == "wrong" else [])
    p = subprocess.run(cmd, env=env, capture_output=True, text=True)
    print(p.stdout + p.stderr)
    if p.returncode != 0:
        report["error"] = "assemble failed: " + (p.stdout + p.stderr)[-2000:]
    else:
        runner = calibrate.gradle_runner(course_root)
        for i in (int(x) for x in args.indices.split(",") if x.strip()):
            seed = plan[i]
            r0 = time.time()
            res = runner(repo, ch.id, "hidden", seed, work / f"run{i}", checks=targets)
            run = {"index": i, "seed": seed, "secs": round(time.time() - r0, 1), "build": _build(res),
                   "durationSec": res.get("durationSec"), "graderVersion": res.get("graderVersion"),
                   "hostStalls": res.get("hostStalls"), "timewarp": res.get("timewarp"), "machine": res.get("machine"),
                   "checks": [_check(c) for c in res.get("checks") or []]}
            report["runs"].append(run)
            hs = run["hostStalls"] or {}
            print(f"{args.state} run {i} seed {seed}: {run['secs']:.0f} s  " + "  ".join(
                f"{c['id']}={fmt_num(c['value'])}({c['status']})" for c in run["checks"])
                + (f"  [host stalls: {hs['discardedRuns']} run(s) discarded]" if hs.get("discardedRuns") else ""),
                flush=True)
    report["secs"] = round(time.time() - t0, 1)
    write_json(args.out, report)
    return 0


# ---------------------------------------------------------------- decide

def _read_inputs(folder: Path) -> tuple[dict, list[dict], dict | None]:
    """prove-*.json, shard-*.json and decide*.json under ``folder``."""
    proves: dict[str, dict] = {}
    shards: list[dict] = []
    dec = None
    for f in sorted(Path(folder).rglob("*.json")):
        data = json.loads(f.read_text(encoding="utf-8"))
        if f.name.startswith("prove-"):
            proves[data["chapter"]] = data
        elif f.name.startswith("shard-"):
            shards.append(data)
        elif f.name.startswith("decide"):
            dec = data
    return proves, shards, dec


def cmd_decide(args) -> int:
    course = Course(Path(args.course_root))
    plan = json.loads(Path(args.plan).read_text(encoding="utf-8"))
    _, shards, _ = _read_inputs(Path(args.inputs))
    res = decide(course, plan, shards)
    write_json(args.out, res)
    set_output("shards", json.dumps(res["shards"]))
    lines = []
    for cid, ws in res["decisions"].items():
        for w, dec in ws.items():
            total = next((int(e["total"]) for e in plan["shards"] if e["chapter"] == cid and e["state"] == f"wrong:{w}"), 0)
            lines.append(f"{cid} " + calibrate.stop_text(w, dec, total))
    lines.append(f"remaining-run shards: {len(res['shards'])}")
    print("\n".join(lines))
    append_step_summary("### Sequential stopping\n\n" + "\n".join("- " + ln for ln in lines))
    return 0


# ---------------------------------------------------------------- aggregate

def _num(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def _mm(vals: list) -> str:
    vals = [v for v in vals if _num(v)]
    if not vals:
        return "—"
    lo, hi = min(vals), max(vals)
    return fmt_num(lo) if lo == hi else f"{fmt_num(lo)} … {fmt_num(hi)}"


def calibration_reports(course: Course, shards: list[dict], expected: list[dict],
                        decisions: dict | None = None, stop_after: int = 0) -> dict[str, dict]:
    """Group shard JSONs per chapter and run calibrate.analyze on them. ``expected``: every planned
    shard (the first runs and decide's remaining ones); ``decisions``: decide's per wrong solution
    (None with ``stop_after``: the decide job reported nothing)."""
    by_ch: dict[str, dict[str, list]] = {}
    problems: dict[str, list[str]] = {}
    secs: dict[str, list[float]] = {}
    for s in shards:
        by_ch.setdefault(s["chapter"], {}).setdefault(s["state"], []).extend(
            dict(r, chapter=s["chapter"], set="hidden") for r in s.get("runs") or [])
        secs.setdefault(s["chapter"], []).append(float(s.get("secs") or 0))
        if s.get("error"):
            problems.setdefault(s["chapter"], []).append(f"{s['state']}: {s['error'][:300]}")
    want: dict[tuple, int] = {}
    totals: dict[tuple, int] = {}
    for e in expected:
        want[(e["chapter"], e["state"])] = want.get((e["chapter"], e["state"]), 0) + len(e["indices"].split(","))
        totals[(e["chapter"], e["state"])] = int(e.get("total") or 0)
    out = {}
    for cid in sorted({e["chapter"] for e in expected}, key=course.index):
        ch = course.chapter(cid)
        states = by_ch.get(cid, {})
        probs = list(problems.get(cid, []))
        for (c, st), n in want.items():
            if c == cid and len(states.get(st, [])) < n:
                probs.append(f"{st}: {len(states.get(st, []))}/{n} runs reported (a job failed or was cancelled)")
        names = wrong_names(course, cid)
        fails = {w: wrong_fails(course, cid, w) for w in names}
        stops = (decisions or {}).get(cid) or {}
        for w in names:
            k = (cid, f"wrong:{w}")
            if want.get(k, 0) < totals.get(k, 0) and w not in stops:
                probs.append(f"wrong:{w}: ran {want.get(k, 0)} of {totals[k]} runs and no stopping decision was "
                             f"reported (the decide job failed?)")
        rep = calibrate.analyze(ch, states.get("reference", []), {w: states.get(f"wrong:{w}", []) for w in names},
                                fails)
        if probs:
            rep.setdefault("problems", []).extend(probs)
            rep["ok"] = False
        seeds_runs = [r.get("secs") or 0 for st in states.values() for r in st]
        rep.update({"seeds": calibrate.seeds_for(ch),
                    "runs": max(len(states.get("reference", [])), want.get((cid, "reference"), 0)),
                    "wrongRuns": max([totals.get((cid, f"wrong:{w}"), 0) for w in names] or [0]),
                    "stopAfter": stop_after,
                    "graderVersion": next((r.get("graderVersion") for st in states.values() for r in st
                                           if r.get("graderVersion")), None),
                    "shardSecsMax": max(secs.get(cid) or [0]), "shardSecsSum": round(sum(secs.get(cid) or []), 1),
                    "runSecsMean": round(sum(seeds_runs) / len(seeds_runs), 1) if seeds_runs else None,
                    "wrongFails": fails,
                    "attempts": attempts(ch, states, fails)})
        for w, dec in stops.items():
            if w in rep["wrong"]:
                rep["wrong"][w]["earlyStop"] = dec
        out[cid] = rep
    return out


def attempts(ch, states: dict[str, list], fails: dict[str, list[str]]) -> dict:
    """Every measured value per check, including the grader's rerun of a real-time ✗ (``runs``):
    the reported value is only the first attempt, and a rerun can land on the other side."""
    def vals(runs: list, cid: str) -> list[float]:
        out = []
        for r in runs:
            for c in r.get("checks") or []:
                if c.get("id") == cid:
                    out += [v for v in (c.get("runs") or [c.get("value")]) if _num(v)]
        return out
    res = {}
    for c in ch.checks:
        cid = c["id"]
        res[cid] = {"reference": vals(states.get("reference", []), cid),
                    "wrong": {w: vals(states.get(f"wrong:{w}", []), cid) for w, f in fails.items() if cid in f}}
    return res


def _st(vals: list[float]) -> dict:
    return {"n": len(vals), "min": min(vals), "max": max(vals)} if vals else {"n": 0}


def separation(course: Course, cid: str, rep: dict) -> list[dict]:
    """Per numeric check: the plan-14 gate (a limit fits between every reference and every wrong run),
    over every attempt (reruns included)."""
    ch = course.chapter(cid)
    rows = []
    for c in ch.checks:
        cr = rep["checks"].get(c["id"]) or {}
        comp, limit = c.get("comparator"), c.get("limit")
        att = (rep.get("attempts") or {}).get(c["id"])
        if att is not None:
            ref = _st(att["reference"])
            wrongs = {w: _st(v) for w, v in att["wrong"].items() if v}
        else:
            ref = cr.get("reference") or {}
            wrongs = {w: s for w, s in (cr.get("wrong") or {}).items() if s.get("n")}
        upper = comp in ("<=", "<")
        row = {"id": c["id"], "kind": c.get("kind"), "comparator": comp, "limit": limit, "reference": ref,
               "wrong": wrongs, "proposedLimit": cr.get("proposedLimit"), "separable": None,
               "currentLimitSeparates": None}
        if comp in ("<=", "<", ">=", ">") and ref.get("n") and wrongs:
            r_edge = ref["max"] if upper else ref["min"]
            w_edge = min(s["min"] for s in wrongs.values()) if upper else max(s["max"] for s in wrongs.values())
            row["separable"] = (w_edge > r_edge) if upper else (w_edge < r_edge)
            row["gap"] = (w_edge - r_edge) if upper else (r_edge - w_edge)
            if _num(limit):
                row["currentLimitSeparates"] = compare(r_edge, comp, limit) and not compare(w_edge, comp, limit)
        rows.append(row)
    return rows


def render(meta: dict, plan: dict, proves: dict[str, dict], calib: dict[str, dict], course: Course) -> tuple[str, str, bool]:
    """Markdown summary, verdict text, overall ok."""
    mode = plan.get("mode", "prove")
    md: list[str] = []
    txt: list[str] = []
    ok = True
    head = (f"{mode} of `{meta.get('ref')}` ({(plan.get('sha') or '')[:10]}), template `{meta.get('templateRef')}` "
            f"({(plan.get('templateSha') or '')[:10]})")
    md += [f"## {head}", "", f"Run: {meta.get('runUrl', '')}", ""]
    txt += [head, f"run: {meta.get('runUrl', '')}", ""]
    chapters = plan.get("chapters") or []
    if not chapters:
        md.append("No chapter to run (all-changed found nothing).")
        txt.append("no chapter to run")
    if mode == "calibrate" and chapters:
        md += ["| Chapter | Calibration | real-time gate | runner time (longest shard / total) |", "|---|---|---|---|"]
        for cid in chapters:
            c = calib.get(cid)
            gate = c and all(r["separable"] is not False for r in separation(course, cid, c) if r["kind"] == "realtime")
            md.append(f"| {cid} | {'OK' if c and c['ok'] else '**FAILED**'} | {'PASSED' if gate else '**FAILED**'} | "
                      + (f"{_dur(c['shardSecsMax'])} / {_dur(c['shardSecsSum'])}" if c else "—") + " |")
        md.append("")
    if mode == "prove" and chapters:
        md += ["| Chapter | Prove | prove time | Calibration | calibration time (longest shard / total) |",
               "|---|---|---|---|---|"]
        for cid in chapters:
            p = proves.get(cid)
            c = calib.get(cid)
            pv = "—" if p is None else ("PROVED" if p["proved"] else "**NOT PROVED**")
            if p is None:
                pv = "**MISSING** (job failed)"
            cv = "—" if not plan.get("calibrate") else ("OK" if c and c["ok"] else "**FAILED**")
            md.append(f"| {cid} | {pv} | {_dur(p and p.get('secs'))} | {cv} | "
                      + (f"{_dur(c['shardSecsMax'])} / {_dur(c['shardSecsSum'])}" if c else "—") + " |")
            if p is None or not p["proved"]:
                ok = False
            if plan.get("calibrate") and not (c and c["ok"]):
                ok = False
        md.append("")
    for cid in chapters:
        ch = course.chapter(cid)
        p = proves.get(cid)
        c = calib.get(cid)
        if mode == "prove":
            txt.append(f"===== {cid} prove ({_dur(p and p.get('secs'))})")
            txt.append(p["log"] if p else "MISSING: the prove job produced no result (see the run's logs)")
            md += [f"### {cid}: " + ("PROVED" if p and p["proved"] else "NOT PROVED"), ""]
            if p:
                txt.append("  " + stall_text("prove", prove_stalls(p)))
                md += [stall_text("Prove", prove_stalls(p)) + ".", ""]
            ref_h = _values(p, "reference", "hidden")
            ref_p = _values(p, "reference", "public")
            md += ["| Check | kind | limit | reference public | reference hidden (prove) |"
                   + (" calibration reference | wrong (should fail) | proposed | |" if c else ""),
                   "|---|---|---|---|---|" + ("---|---|---|---|" if c else "")]
            for chk in ch.checks:
                cid_ = chk["id"]
                row = (f"| `{cid_}` | {chk.get('kind')} | {COMPARATOR_SYMBOL.get(chk.get('comparator'), '')} "
                       f"{fmt_num(chk.get('limit'))} | {ref_p.get(cid_, '—')} | {ref_h.get(cid_, '—')} |")
                if c:
                    cr = c["checks"].get(cid_) or {}
                    ref = cr.get("reference") or {}
                    w = "; ".join(f"{n}: {fmt_num(s.get('min'))} … {fmt_num(s.get('max'))}"
                                  for n, s in (cr.get("wrong") or {}).items() if s.get("n"))
                    row += (f" {fmt_num(ref.get('min'))} … {fmt_num(ref.get('max'))} (n={ref.get('n', 0)}) | {w or '—'} "
                            f"| {fmt_num(cr.get('proposedLimit'))} | {'ok' if cr.get('ok') else '**' + '; '.join(cr.get('problems') or []) + '**'} |")
                md.append(row)
            md.append("")
            if p and not p["proved"]:
                bad = [ln for ln in p["log"].splitlines() if "MISMATCH" in ln or "BUILD FAILED" in ln or "Traceback" in ln]
                if bad:
                    md += ["```", *bad[:20], "```", ""]
        if c:
            if mode == "calibrate":
                ok = ok and c["ok"]
            each = (f"each wrong up to {c['wrongRuns']} runs (stops after its first {c['stopAfter']} when clear)"
                    if c.get("stopAfter") else f"each wrong {c['wrongRuns']} runs")
            txt.append(f"===== {cid} calibration: {'OK' if c['ok'] else 'CALIBRATION FAILED'} "
                       f"(reference {c['runs']} runs, {each}, seeds {c['seeds']}; "
                       f"longest shard {_dur(c['shardSecsMax'])}, total {_dur(c['shardSecsSum'])}, "
                       f"mean run {_dur(c.get('runSecsMean'))})")
            stop_lines = [calibrate.stop_text(n, w.get("earlyStop"), c["wrongRuns"]) for n, w in c["wrong"].items()
                          if w.get("earlyStop")] if c.get("stopAfter") else []
            txt += ["  " + ln for ln in stop_lines]
            for k, cr in c["checks"].items():
                ref = cr.get("reference") or {}
                txt.append(f"  {k}: limit {cr['currentLimit']} -> proposed {cr['proposedLimit']}  "
                           f"[ref {_mm([ref.get('min'), ref.get('max')])}"
                           + "".join(f"; {n} {_mm([s.get('min'), s.get('max')])}" for n, s in (cr.get('wrong') or {}).items()
                                     if s.get('n')) + "]  "
                           + ("; ".join(cr["problems"]) if cr["problems"] else "ok"))
            txt.append("  " + calibrate.stall_line(c))
            for pr in c.get("problems") or []:
                txt.append("  PROBLEM: " + pr)
            if mode in ("variance", "calibrate"):
                rows = separation(course, cid, c)
                gate_rows = [r for r in rows if r["kind"] == "realtime"]
                # the gate: every real-time check that some wrong solution targets is separable
                gate = all(r["separable"] is not False for r in gate_rows)
                ok = ok and gate
                md += [f"### {cid}: real-time variation gate (plan 14) " + ("PASSED" if gate else "**FAILED**")
                       + ("" if mode == "variance" else ", calibration " + ("OK" if c["ok"] else "**FAILED**")), "",
                       f"{c['runs']} reference runs, " + (
                           f"up to {c['wrongRuns']} runs per wrong solution (sequential stopping after the first "
                           f"{c['stopAfter']}, below)" if c.get("stopAfter") else
                           f"{c['wrongRuns']} runs per wrong solution") + f", hidden seeds "
                       f"{c['seeds']}. Values are every attempt (n counts the grader's reruns of a real-time ✗ too; "
                       f"runs discarded for a host stall give no value). " + calibrate.stall_line(c) + ".",
                       ""] + (["Sequential stopping (a wrong solution's checks far from the reference and the "
                               "limit stop after its first runs; marginal ones run the full count):", ""]
                              + ["- " + ln for ln in stop_lines] + [""] if stop_lines else []) + [
                       "| Check | kind | limit | reference min … max (n) | wrong min … max (n) | separable | gap "
                       "| current limit separates | proposed |",
                       "|---|---|---|---|---|---|---|---|---|"]
                for r in rows:
                    ref = r["reference"]
                    w = "; ".join(f"{n}: {fmt_num(s['min'])} … {fmt_num(s['max'])} ({s['n']})" for n, s in r["wrong"].items())
                    md.append(f"| `{r['id']}` | {r['kind']} | {COMPARATOR_SYMBOL.get(r['comparator'], '')} "
                              f"{fmt_num(r['limit'])} | {fmt_num(ref.get('min'))} … {fmt_num(ref.get('max'))} "
                              f"({ref.get('n', 0)}) | {w or '—'} | {_yn(r['separable'])} | {fmt_num(r.get('gap'))} "
                              f"| {_yn(r['currentLimitSeparates'])} | {fmt_num(r['proposedLimit'])} |")
                    if r["kind"] == "realtime":
                        txt.append(f"  GATE {r['id']}: ref {fmt_num(ref.get('min'))}..{fmt_num(ref.get('max'))} "
                                   f"vs wrong {w or '-'} -> separable {_yn(r['separable'])}, current limit "
                                   f"{fmt_num(r['limit'])} separates {_yn(r['currentLimitSeparates'])}")
                md.append("")
                if mode == "calibrate" and c.get("problems"):
                    md += ["Calibration problems:", "", *("- " + x for x in c["problems"]), ""]
                txt.append(f"  real-time gate: {'PASSED' if gate else 'FAILED'}")
            elif plan.get("calibrate") and c.get("problems"):
                md += ["Calibration problems:", "", *("- " + x for x in c["problems"]), ""]
        txt.append("")
    if mode == "prove":
        txt.append("ALL PROVED" + (" AND CALIBRATED" if plan.get("calibrate") else "") if ok
                   else "NOT ALL PROVED" + (" / CALIBRATED" if plan.get("calibrate") else ""))
    elif mode == "calibrate":
        txt.append("ALL CALIBRATED, REAL-TIME GATE PASSED" if ok else "CALIBRATION OR REAL-TIME GATE FAILED")
    else:
        txt.append("VARIANCE GATE PASSED" if ok else "VARIANCE GATE FAILED")
    return "\n".join(md), "\n".join(txt), ok


def prove_stalls(p: dict | None) -> dict:
    """Host stalls over a prove's graded states (calibrate.stall_summary's shape)."""
    return calibrate.stall_summary((p or {}).get("states") or [])


def stall_text(label: str, hs: dict) -> str:
    return (f"{label}: {hs.get('discardedRuns', 0)} of {hs.get('realtimeRuns', 0)} real-time runs discarded for host "
            f"stalls (longest pause {fmt_num(hs.get('worstGapMs'))} ms), {hs.get('unsureHostStalled', 0)} checks "
            f"unsure because every attempt paused" + calibrate.machine_text([hs]))


def _values(p: dict | None, state: str, set_: str) -> dict[str, str]:
    for s in (p or {}).get("states") or []:
        if s["state"] == state and s["set"] == set_:
            if not s["build"]["ok"]:
                return {}
            return {c["id"]: f"{fmt_num(c['value'])} {'✓' if c['status'] == 'pass' else c['status']}" for c in s["checks"]}
    return {}


def _dur(secs) -> str:
    if not _num(secs):
        return "—"
    m, s = divmod(int(round(secs)), 60)
    return f"{m}m{s:02d}s" if m else f"{s}s"


def _yn(v) -> str:
    return "—" if v is None else ("yes" if v else "NO")


def cmd_aggregate(args) -> int:
    course = Course(Path(args.course_root))
    plan = json.loads(Path(args.plan).read_text(encoding="utf-8"))
    proves, shards, dec = _read_inputs(Path(args.inputs))
    stop_after = int(plan.get("stopAfter") or 0)
    expected = (plan.get("shards") or []) + ((dec or {}).get("shards") or [])
    calib = calibration_reports(course, shards, expected, (dec or {}).get("decisions") if dec or not stop_after else None,
                                stop_after) if plan.get("shards") else {}
    meta = {"ref": args.ref, "templateRef": args.template_ref, "runUrl": args.run_url}
    md, txt, ok = render(meta, plan, proves, calib, course)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    write_json(out / "result.json", {"ok": ok, "mode": plan.get("mode"), **meta, "sha": plan.get("sha"),
                                     "templateSha": plan.get("templateSha"), "chapters": plan.get("chapters"),
                                     "prove": proves, "calibration": calib,
                                     "variance": {cid: separation(course, cid, rep) for cid, rep in calib.items()}
                                     if plan.get("mode") in ("variance", "calibrate") else None})
    if plan.get("mode") == "calibrate":
        # one calibration.json per chapter, as courseauto.calibrate writes it locally
        for cid, rep in calib.items():
            write_json(out / "calibration" / cid / "calibration.json",
                       {k: v for k, v in rep.items() if k != "attempts"})
    write_text(out / "summary.md", md + "\n")
    write_text(out / "verdict.txt", txt + "\n")
    append_step_summary(md)
    print(txt)
    return 0 if ok else 1


# ---------------------------------------------------------------- CLI

def main(argv: list[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser(prog="courseauto.ciprove")
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("plan")
    p.add_argument("--course-root", required=True)
    p.add_argument("--template", default=None)
    p.add_argument("--chapters", default="all-changed")
    p.add_argument("--base", default="origin/main", help="all-changed: diff from the merge-base with this")
    p.add_argument("--template-base", default="origin/main")
    p.add_argument("--mode", choices=["prove", "variance", "calibrate"], default="prove")
    p.add_argument("--calibrate", default="false")
    p.add_argument("--runs", type=int, default=6)
    p.add_argument("--wrong-runs", type=int, default=3)
    p.add_argument("--shard-size", type=int, default=3)
    p.add_argument("--stop-after", type=int, default=0,
                   help="variance/calibrate: a wrong solution's first runs before the stopping rule (0 = all)")
    p.add_argument("--java", default="auto", help="JDK major version, or auto (from the build scripts)")
    p = sub.add_parser("java")
    p.add_argument("--course-root", required=True)
    p.add_argument("--template", required=True)
    p.add_argument("--java", default="auto", help="a version (kept), or auto")
    p.add_argument("--out", default=None, help="also write it to this file (.java-version)")
    p = sub.add_parser("prove")
    p.add_argument("--course-root", required=True)
    p.add_argument("--template", required=True)
    p.add_argument("--chapter", required=True)
    p.add_argument("--work", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--public-only", action="store_true")
    p = sub.add_parser("shard")
    p.add_argument("--course-root", required=True)
    p.add_argument("--template", required=True)
    p.add_argument("--chapter", required=True)
    p.add_argument("--state", required=True, help="reference | wrong:<name>")
    p.add_argument("--total", type=int, required=True, help="runs of this state in the whole calibration")
    p.add_argument("--indices", required=True, help="comma list of run indices this shard does")
    p.add_argument("--checks", default="", help="a wrong solution: grade only these (default: its WRONG.yml fails)")
    p.add_argument("--work", required=True)
    p.add_argument("--out", required=True)
    p = sub.add_parser("decide")
    p.add_argument("--course-root", required=True)
    p.add_argument("--plan", required=True, help="the plan job's plan JSON (a file)")
    p.add_argument("--inputs", required=True, help="folder with the first runs' shard-*.json")
    p.add_argument("--out", required=True, help="decide.json: the remaining shards and every decision")
    p = sub.add_parser("aggregate")
    p.add_argument("--course-root", required=True)
    p.add_argument("--plan", required=True, help="the plan job's plan JSON (a file)")
    p.add_argument("--inputs", required=True, help="folder with every prove-*.json and shard-*.json")
    p.add_argument("--out", required=True)
    p.add_argument("--ref", default="")
    p.add_argument("--template-ref", default="")
    p.add_argument("--run-url", default="")
    args = ap.parse_args(argv)
    return {"plan": cmd_plan, "java": cmd_java, "prove": cmd_prove, "shard": cmd_shard, "decide": cmd_decide,
            "aggregate": cmd_aggregate}[args.cmd](args)


if __name__ == "__main__":
    run_cli(main)
