"""The grader's ``results.json`` (DESIGN §4): load, validate, merge public + hidden, decide pass/fail."""

from __future__ import annotations

import math
import os
import re
from pathlib import Path
from typing import Any

from .common import CourseError, load_json

SCHEMA = 1
STATUSES = ("pass", "fail", "unsure", "skip", "error", "waiting")
BAD = ("fail", "error")           # fail the job (unless the entry says blocking: false)
KINDS = ("realtime", "stepped", "contract", "pr")
SEVERITY = {"error": 5, "fail": 4, "unsure": 3, "waiting": 2, "skip": 1, "pass": 0}
# why a check is ``unsure`` (graders before host-stall detection leave ``reason`` out)
REASON_HOST_STALLED = "host stalled"      # the machine paused in every run of it: no measurement left
REASON_DISAGREE = "runs disagree"         # a real-time ✗ whose rerun passed (or crashed)
REASONS = (REASON_HOST_STALLED, REASON_DISAGREE)
# a check's ``stall`` and the result's ``hostStalls`` (DESIGN §4): exactly these keys
STALL_KEYS = {"discardedRuns": int, "worstGapMs": float, "gapsOver": int, "loopWorstGapMs": float,
              "phoenixWorstGapMs": float, "starvedRuns": int, "thresholdMs": float}
# the machine (cpus; system CPU load 0..1, max and mean; 1-minute load average, null on Windows)
HOST_STALLS_KEYS = {"thresholdMs": float, "realtimeRuns": int, "discardedRuns": int, "starvedRuns": int,
                    "worstGapMs": float,
                    "cpus": int, "cpuMax": "float?", "cpuMean": "float?", "loadMax": "float?"}
MAX_STALL_MS = 3_600_000.0
MAX_STALL_COUNT = 100_000


def validate(res: dict) -> list[str]:
    """Return a list of problems (empty = ok). Lenient on extra keys."""
    probs = []
    if not isinstance(res, dict):
        return ["results is not an object"]
    if res.get("schema") != SCHEMA:
        probs.append(f"schema {res.get('schema')!r} != {SCHEMA}")
    for k in ("chapter", "set", "build", "checks"):
        if k not in res:
            probs.append(f"missing {k}")
    if not isinstance(res.get("checks", []), list):
        probs.append("checks is not a list")
    for c in res.get("checks") or []:
        if "id" not in c:
            probs.append("check without id")
        if c.get("status") not in STATUSES:
            probs.append(f"{c.get('id')}: bad status {c.get('status')!r}")
    probs += stall_problems(res)
    return probs


def _typed(value, want) -> bool:
    """A JSON number of the wanted kind: an int for counts (not a bool), any finite number for ms."""
    if isinstance(value, bool):
        return False
    if want == "float?":
        return value is None or _typed(value, float)
    if want is int:
        return isinstance(value, int) and 0 <= value <= MAX_STALL_COUNT
    return isinstance(value, (int, float)) and math.isfinite(value) and 0 <= value <= MAX_STALL_MS


def _shape(obj, keys: dict, where: str) -> list[str]:
    if not isinstance(obj, dict):
        return [f"{where} is not an object"]
    if set(obj) != set(keys):
        return [f"{where} must have exactly {sorted(keys)}"]
    return [f"{where}.{k} is not a valid {'count' if t is int else 'number'}"
            for k, t in keys.items() if not _typed(obj[k], t)]


def stall_problems(res: dict) -> list[str]:
    """The host-stall fields (DESIGN §4), when present, strictly: a result from a grader before them
    has none and is fine; one that has them must be well-formed and consistent."""
    probs: list[str] = []
    any_stalled = False
    for c in res.get("checks") or []:
        if not isinstance(c, dict):
            continue
        cid = c.get("id")
        hs = c.get("hostStall", False)
        if not isinstance(hs, bool):
            probs.append(f"{cid}: hostStall must be true or false")
            continue
        st = c.get("stall")
        if st is not None:
            p = _shape(st, STALL_KEYS, f"{cid}: stall")
            probs += p
            if p:
                continue
            if c.get("kind") in ("stepped", "pr"):
                probs.append(f"{cid}: a {c.get('kind')} check has no host-stall data")
            if st["starvedRuns"] > st["discardedRuns"]:
                probs.append(f"{cid}: more starved runs than discarded runs")
            if hs != (st["discardedRuns"] > 0):
                probs.append(f"{cid}: hostStall must say whether stall.discardedRuns > 0")
        elif hs:
            probs.append(f"{cid}: hostStall without stall details")
        any_stalled = any_stalled or hs
        reason = c.get("reason")
        if reason is not None:
            if reason not in REASONS:
                probs.append(f"{cid}: bad reason {reason!r}")
            elif c.get("status") != "unsure":
                probs.append(f"{cid}: a reason is only given for unsure")
            elif reason == REASON_HOST_STALLED and not hs:
                probs.append(f"{cid}: unsure for a host stall without hostStall")
            elif reason == REASON_HOST_STALLED and c.get("value") is not None and not c.get("runs"):
                probs.append(f"{cid}: a host-stalled check has a value but no run")
    if "hostStalls" in res and res["hostStalls"] is not None:
        top = res["hostStalls"]
        p = _shape(top, HOST_STALLS_KEYS, "hostStalls")
        probs += p
        if not p:
            if top["cpus"] < 1:
                probs.append("hostStalls: cpus must be at least 1")
            if any(top[k] is not None and top[k] > 1 for k in ("cpuMax", "cpuMean")):
                probs.append("hostStalls: CPU load is a fraction (0..1)")
            if top["starvedRuns"] > top["discardedRuns"]:
                probs.append("hostStalls: more starved runs than discarded runs")
            if top["discardedRuns"] > top["realtimeRuns"]:
                probs.append("hostStalls: more runs discarded than run")
            if any_stalled and top["discardedRuns"] < 1:
                probs.append("hostStalls: a check was re-run for a host stall but no run was discarded")
    elif any_stalled:
        probs.append("a check was re-run for a host stall but hostStalls is missing")
    return probs


def stall_pause_ms(st: dict | None) -> float | None:
    """The longest pause a check's ``stall`` saw: the physics thread's or a Talon's."""
    if not st:
        return None
    return max(st.get("worstGapMs") or 0, st.get("phoenixWorstGapMs") or 0)


def host_stall_note(c: dict) -> str | None:
    """``rerun`` (a run was discarded and the check re-run), ``unsure`` (every run paused) or None."""
    if not c.get("hostStall"):
        return None
    return "unsure" if c.get("status") == "unsure" and c.get("reason") == REASON_HOST_STALLED else "rerun"


def merge_host_stalls(*parts: dict | None) -> dict | None:
    """Add up results' ``hostStalls`` (public + hidden); None when none has it."""
    have = [p for p in parts if isinstance(p, dict)]
    if not have:
        return None
    def mx(k):
        vals = [p.get(k) for p in have if p.get(k) is not None]
        return max(vals) if vals else None
    out = {"thresholdMs": have[0].get("thresholdMs"),
           "realtimeRuns": sum(p.get("realtimeRuns") or 0 for p in have),
           "discardedRuns": sum(p.get("discardedRuns") or 0 for p in have),
           "starvedRuns": sum(p.get("starvedRuns") or 0 for p in have),
           "worstGapMs": max(p.get("worstGapMs") or 0 for p in have)}
    if all("cpus" in p for p in have):
        out.update(cpus=mx("cpus"), cpuMax=mx("cpuMax"), cpuMean=mx("cpuMean"), loadMax=mx("loadMax"))
    return out


def load(path: str | os.PathLike) -> dict:
    p = Path(path)
    if p.is_dir():
        p = p / "results.json"
    res = load_json(p)
    probs = validate(res)
    if probs:
        raise CourseError(f"{p}: invalid results.json: " + "; ".join(probs))
    res.setdefault("contract", {"allowedFilesViolations": [], "proFeatures": []})
    res.setdefault("regression", None)
    res["_dir"] = str(p.parent)
    return res


def load_or_build_failure(path: str | os.PathLike, chapter: str, set_: str,
                          gradle_log: str | None = None, commit: str | None = None) -> dict:
    """Load results.json; if the grader never wrote one (the build broke before it could),
    synthesize a build-failure result from the tail of the Gradle output."""
    p = Path(path)
    if (p / "results.json").exists() or (p.is_file() and p.exists()):
        return load(p)
    msg = "The grader produced no results."
    if gradle_log and os.path.exists(gradle_log):
        with open(gradle_log, "r", encoding="utf-8", errors="replace") as f:
            lines = f.read().splitlines()
        msg = "\n".join(extract_build_error(lines))
    return {
        "schema": SCHEMA, "chapter": chapter, "set": set_, "graderVersion": None, "commit": commit,
        "build": {"ok": False, "message": msg},
        "contract": {"allowedFilesViolations": [], "proFeatures": []},
        "checks": [], "regression": None, "durationSec": None, "_dir": str(p),
    }


# A build that failed only because a repository answered "too many requests" or a server error
# while Gradle resolved dependencies (Maven Central rate-limits CI runners): worth building again.
TRANSIENT_RESOLUTION = re.compile(
    r"(Could not (?:resolve|GET|HEAD|download)[^\n]*|Received status code|status code) [^\n]*?\b(429|50[0-4])\b"
    r"|Too Many Requests|429 Too Many|Connection reset|Read timed out|Remote host terminated the handshake")


def transient_resolution_failure(res: dict, log_text: str) -> bool:
    """The grade's build failed while downloading dependencies (HTTP 429/5xx, a dropped connection):
    the robot code wasn't even compiled, so build again after a pause rather than report it."""
    return not (res.get("build") or {}).get("ok", True) and bool(TRANSIENT_RESOLUTION.search(log_text or ""))


def extract_build_error(lines: list[str], tail: int = 40) -> list[str]:
    """Keep the useful part of a Gradle failure: compiler errors, then 'What went wrong'."""
    errs = [l for l in lines if ": error:" in l or l.startswith("e: ")]
    out = []
    if errs:
        out.extend(errs[:15])
    for i, l in enumerate(lines):
        if l.startswith("* What went wrong"):
            out.extend(lines[i:i + 8])
            break
    if not out:
        out = lines[-tail:]
    return out


def merge(public: dict | None, hidden: dict | None) -> dict:
    """One combined result. A check shows its hidden run when that run is worse."""
    if public is None and hidden is None:
        raise CourseError("no results to merge")
    if hidden is None:
        out = dict(public)
        out["sets"] = ["public"]
        for c in out.get("checks", []):
            c.setdefault("set", "public")
        return out
    if public is None:
        out = dict(hidden)
        out["sets"] = ["hidden"]
        for c in out.get("checks", []):
            c.setdefault("set", "hidden")
        return out
    out = dict(public)
    out["sets"] = ["public", "hidden"]
    out["build"] = public["build"] if not public["build"].get("ok") else hidden["build"]
    hid = {c["id"]: c for c in hidden.get("checks", [])}
    checks = []
    seen = set()
    for c in public.get("checks", []):
        c = dict(c, set="public")
        h = hid.get(c["id"])
        if h is not None:
            seen.add(c["id"])
            if SEVERITY.get(h.get("status"), 0) > SEVERITY.get(c.get("status"), 0):
                c = dict(h, set="hidden", publicStatus=c.get("status"))
            else:
                c["hiddenStatus"] = h.get("status")
        checks.append(c)
    for h in hidden.get("checks", []):
        if h["id"] not in seen:
            checks.append(dict(h, set="hidden"))
    out["checks"] = checks
    # contract findings are a union
    con = {"allowedFilesViolations": [], "proFeatures": []}
    for r in (public, hidden):
        for k in con:
            for v in (r.get("contract") or {}).get(k) or []:
                if v not in con[k]:
                    con[k].append(v)
    out["contract"] = con
    out["regression"] = hidden.get("regression") or public.get("regression")
    hs = merge_host_stalls(public.get("hostStalls"), hidden.get("hostStalls"))
    if hs is not None:
        out["hostStalls"] = hs
    out["durationSec"] = (public.get("durationSec") or 0) + (hidden.get("durationSec") or 0)
    out["_dirs"] = {"public": public.get("_dir"), "hidden": hidden.get("_dir")}
    return out


def is_blocking_failure(entry: dict) -> bool:
    return entry.get("status") in BAD and entry.get("blocking", True) is not False


def regression_failed(view: dict) -> bool:
    """The regression line is a ✗ (an earlier milestone's public scenario broke)."""
    reg = view.get("regression") or {}
    return bool(reg.get("milestone")) and reg.get("status") in BAD


def job_failed(view: dict) -> bool:
    """The grade job fails on any ✗ (fail/error) except non-blocking lines; ``unsure`` never fails.
    A ✗ on the regression line counts: the PR broke earlier work."""
    if not (view.get("build") or {}).get("ok", True):
        return True
    if regression_failed(view):
        return True
    for c in view.get("checks", []) + view.get("prChecks", []):
        if is_blocking_failure(c):
            return True
    return False


def failing_ids(view: dict) -> list[str]:
    return [c["id"] for c in view.get("checks", []) + view.get("prChecks", []) if c.get("status") in BAD]


def unsure_ids(view: dict) -> list[str]:
    return [c["id"] for c in view.get("checks", []) if c.get("status") == "unsure"]


def seeds(res: dict) -> list[Any]:
    out = []
    for c in res.get("checks", []):
        s = c.get("seed")
        if s is not None and s not in out:
            out.append(s)
    return out
