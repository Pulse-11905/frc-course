"""The grader's memory: hidden HTML-comment markers inside its own checklist comment.

The state is JSON, zlib-compressed and base64-encoded inside one marker, so it can never
contain ``-->`` and survives any re-render of the visible text::

    <!-- courseauto:checklist -->            identifies the checklist comment
    <!-- courseauto:state:v1 eJy... -->      the state

What it holds (plan 07 "where the grader keeps its state", plan 08 §10):
- ``pushLog``: one ``[sha7, bad]`` per graded commit -> pushes, ✗ pushes, ✗ streak;
- ``failed``: per check, the commits on which it failed -> failed pushes per check (hint gating);
- ``hints``: highest hint level given per check, and ``hintLog`` (each hint used, with time);
- ``runs``: run history (commit sha, set, seeds, grader version, failing ids);
- ``view``: the last merged results, so /hint can re-render the checklist without a grader run;
- ``event``: 5.3 event mode; ``unsureNotified``: checks the mentor was already told about.
"""

from __future__ import annotations

import base64
import json
import re
import zlib
from typing import Any

from .results import BAD, is_blocking_failure, regression_failed, seeds as result_seeds

CHECKLIST_MARKER = "<!-- courseauto:checklist -->"
STATE_PREFIX = "courseauto:state:v1"
_STATE_RE = re.compile(r"<!--\s*courseauto:state:v1\s+([A-Za-z0-9+/=_-]+)\s*-->")

MAX_RUNS = 40
MAX_LOG = 400


def new_state(chapter: str | None = None) -> dict:
    return {
        "v": 1, "chapter": chapter, "pushLog": [], "failed": {}, "hints": {}, "hintLog": [],
        "runs": [], "firstPushAt": None, "lastPushAt": None, "event": None, "view": None,
        "unsureNotified": [],
    }


def encode(state: dict) -> str:
    raw = json.dumps(state, separators=(",", ":"), ensure_ascii=False, sort_keys=True).encode("utf-8")
    b = base64.b64encode(zlib.compress(raw, 9)).decode("ascii")
    return f"<!-- {STATE_PREFIX} {b} -->"


def decode(body: str | None) -> dict | None:
    """State from a comment body, or None if the body has no (valid) state marker."""
    if not body:
        return None
    m = _STATE_RE.search(body)
    if not m:
        return None
    try:
        data = json.loads(zlib.decompress(base64.b64decode(m.group(1))).decode("utf-8"))
    except (ValueError, zlib.error):
        return None
    base = new_state()
    base.update(data)
    return base


def load(body: str | None, chapter: str | None = None) -> dict:
    st = decode(body)
    if st is None:
        return new_state(chapter)
    if chapter and not st.get("chapter"):
        st["chapter"] = chapter
    return st


def replace(body: str, state: dict) -> str:
    """Put ``state`` into ``body`` (replacing an old marker, or appending one)."""
    marker = encode(state)
    if _STATE_RE.search(body):
        return _STATE_RE.sub(lambda _m: marker, body, count=1)
    return body.rstrip("\n") + "\n\n" + marker + "\n"


def strip(body: str) -> str:
    return _STATE_RE.sub("", body).rstrip()


# ------------------------------------------------------------------ derived numbers

def pushes(state: dict) -> int:
    return len(state.get("pushLog") or [])


def bad_pushes(state: dict) -> int:
    return sum(1 for _, bad in state.get("pushLog") or [] if bad)


def fail_streak(state: dict) -> int:
    n = 0
    for _, bad in reversed(state.get("pushLog") or []):
        if not bad:
            break
        n += 1
    return n


def failed_pushes(state: dict, check_id: str) -> int:
    return len((state.get("failed") or {}).get(check_id) or [])


def hint_level(state: dict, check_id: str) -> int:
    return int((state.get("hints") or {}).get(check_id) or 0)


def max_hint_level(state: dict) -> int:
    return max([int(v) for v in (state.get("hints") or {}).values()] or [0])


# ------------------------------------------------------------------ updates

def record_run(state: dict, view: dict, sha: str, at: str, run_id: Any = None) -> dict:
    """Fold one grader run (already merged with PR checks) into the state. Idempotent per
    (sha, set): a hidden run on the same commit adds its failures to that same push."""
    sha7 = (sha or "unknown")[:7]
    log = state.setdefault("pushLog", [])
    entries = list(view.get("checks", [])) + list(view.get("prChecks", []))
    bad = (not (view.get("build") or {}).get("ok", True)) or any(is_blocking_failure(c) for c in entries)         or regression_failed(view)
    existing = next((e for e in log if e[0] == sha7), None)
    if existing is None:
        log.append([sha7, 1 if bad else 0])
        if len(log) > MAX_LOG:
            del log[: len(log) - MAX_LOG]
        state["firstPushAt"] = state.get("firstPushAt") or at
        state["lastPushAt"] = at
    elif bad:
        existing[1] = 1
    failed = state.setdefault("failed", {})
    for c in entries:
        if c.get("status") in BAD:
            lst = failed.setdefault(c["id"], [])
            if sha7 not in lst:
                lst.append(sha7)
                del lst[:-20]
    runs = state.setdefault("runs", [])
    runs.append({
        "sha": sha, "set": "+".join(view.get("sets") or [view.get("set") or "public"]),
        "seeds": result_seeds(view), "graderVersion": view.get("graderVersion"), "at": at,
        "run": run_id, "buildOk": bool((view.get("build") or {}).get("ok", True)),
        "fails": [c["id"] for c in entries if c.get("status") in BAD],
        "unsure": [c["id"] for c in entries if c.get("status") == "unsure"],
    })
    del runs[:-MAX_RUNS]
    state["view"] = compact_view(view)
    return state


def record_hint(state: dict, check_id: str, level: int, at: str) -> dict:
    hints = state.setdefault("hints", {})
    hints[check_id] = max(int(hints.get(check_id) or 0), level)
    state.setdefault("hintLog", []).append({"check": check_id, "level": level, "at": at})
    return state


def compact_view(view: dict, max_trace: int = 3000) -> dict:
    """The part of the merged view worth keeping (drops internal keys, trims stack traces)."""
    out = {k: v for k, v in view.items() if not k.startswith("_")}
    checks = []
    for c in view.get("checks", []):
        c = {k: v for k, v in c.items() if v is not None and not k.startswith("_")}
        if isinstance(c.get("stackTrace"), str) and len(c["stackTrace"]) > max_trace:
            c["stackTrace"] = c["stackTrace"][:max_trace] + "\n…"
        checks.append(c)
    out["checks"] = checks
    b = dict(out.get("build") or {})
    if isinstance(b.get("message"), str) and len(b["message"]) > max_trace:
        b["message"] = b["message"][-max_trace:]
    out["build"] = b
    return out
