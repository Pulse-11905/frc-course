"""The grader's ``results.json`` (DESIGN §4): load, validate, merge public + hidden, decide pass/fail."""

from __future__ import annotations

import os
from pathlib import Path
from typing import Any

from .common import CourseError, load_json

SCHEMA = 1
STATUSES = ("pass", "fail", "unsure", "skip", "error", "waiting")
BAD = ("fail", "error")           # fail the job (unless the entry says blocking: false)
KINDS = ("realtime", "stepped", "contract", "pr")
SEVERITY = {"error": 5, "fail": 4, "unsure": 3, "waiting": 2, "skip": 1, "pass": 0}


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
    return probs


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
