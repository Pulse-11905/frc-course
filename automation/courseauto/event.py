"""5.3 event mode (plan 08 §13).

The student comments ``/event-start`` on the 5.3 PR. We record the comment's time in the
checklist state and pick a failure from the chapter's hidden list, deterministically per student.
Later grader runs on that PR pass ``-Pevent=<failureId>`` (``grade prepare`` reads it from the
state). The task passes if a push whose grader run is clean lands within ``minutes`` (default 10)
of the start, measured from push timestamps.

chapter.yml extension used here (5.3 only)::

    event:
      task: 2                    # the task this line belongs to
      minutes: 10
      failures:                  # the hidden list
        - {id: dead-sensor, en: ..., he: ...}
        - {id: wrong-can-id, en: ..., he: ...}
"""

from __future__ import annotations

import hashlib

from .chapters import Chapter
from .common import code, iso, parse_time
from .results import is_blocking_failure

DEFAULT_MINUTES = 10

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "title": "Event: fix it within {m} minutes",
        "not_started": "reply {cmd} on this PR when you're ready; the clock starts then",
        "running": "clock started at {t}; push your fix by {d}",
        "passed": "fixed in {e} (limit {m} min)",
        "late": "fixed in {e}, over the {m}-minute limit. Reply {cmd} to start a new round.",
        "expired": "more than {m} minutes since {t}. Reply {cmd} to start a new round.",
        "started_reply": "**Event mode is on.** Something has gone wrong with the robot between "
                         "matches. The grader is re-running this PR with the fault in place; open the "
                         "new run's log when the checklist updates. You have {m} minutes: push a fix "
                         "by {d}.",
        "already": "Event mode is already running (started {t}).",
        "not_here": "Event mode only exists in chapter 5.3.",
    },
    "he": {
        "title": "אירוע: לתקן תוך {m} דקות",
        "not_started": "הגיבו {cmd} ב־PR הזה כשאתם מוכנים; השעון מתחיל אז",
        "running": "השעון התחיל ב־{t}; דחפו תיקון עד {d}",
        "passed": "תוקן תוך {e} (גבול {m} דקות)",
        "late": "תוקן תוך {e}, מעבר לגבול של {m} דקות. הגיבו {cmd} כדי להתחיל סבב חדש.",
        "expired": "עברו יותר מ־{m} דקות מאז {t}. הגיבו {cmd} כדי להתחיל סבב חדש.",
        "started_reply": "**מצב אירוע פעיל.** משהו השתבש ברובוט בין המשחקים. הבודק מריץ מחדש את "
                         "ה־PR עם התקלה; פתחו את הלוג של הריצה החדשה כשרשימת הבדיקה מתעדכנת. יש לכם {m} "
                         "דקות: דחפו תיקון עד {d}.",
        "already": "מצב אירוע כבר פעיל (התחיל ב־{t}).",
        "not_here": "מצב אירוע קיים רק בפרק 5.3.",
    },
}

CMD = "`/event-start`"


def config(chapter: Chapter) -> dict | None:
    ev = chapter.data.get("event")
    return ev if isinstance(ev, dict) and ev.get("failures") else None


def pick_failure(chapter: Chapter, student_key: str) -> str:
    """Deterministic per student (and chapter): same student, same failure, every round."""
    failures = config(chapter)["failures"]
    h = int(hashlib.sha256(f"{student_key}|{chapter.id}".encode("utf-8")).hexdigest(), 16)
    f = failures[h % len(failures)]
    return f["id"] if isinstance(f, dict) else str(f)


def start(state: dict, chapter: Chapter, student_key: str, at: str) -> tuple[bool, dict]:
    """Start (or restart after a finished/expired round). Returns (started_now, event_state)."""
    cfg = config(chapter)
    if cfg is None:
        return False, {}
    ev = state.get("event") or {}
    minutes = float(cfg.get("minutes", DEFAULT_MINUTES))
    if ev.get("startedAt") and not ev.get("passedAt"):
        t0, t1 = parse_time(ev["startedAt"]), parse_time(at)
        if t0 and t1 and (t1 - t0).total_seconds() <= minutes * 60:
            return False, ev
    ev = {"startedAt": at, "failure": pick_failure(chapter, student_key), "minutes": minutes,
          "passedAt": None, "rounds": int((state.get("event") or {}).get("rounds", 0)) + 1}
    state["event"] = ev
    return True, ev


def _fmt_elapsed(sec: float) -> str:
    m, s = divmod(int(round(sec)), 60)
    return f"{m}m {s:02d}s"


def evaluate(state: dict, view: dict, chapter: Chapter, push_time: str | None, pr_only: bool = False) -> dict | None:
    """The event line for the checklist (None outside event chapters). Updates ``state['event']``."""
    cfg = config(chapter)
    if cfg is None:
        return None
    minutes = float(cfg.get("minutes", DEFAULT_MINUTES))
    m = f"{minutes:g}"
    entry = {"id": f"{chapter.id}-event", "task": cfg.get("task"), "kind": "pr",
             "title": {k: S[k]["title"].format(m=m) for k in S}}
    ev = state.get("event") or {}
    if not ev.get("startedAt"):
        entry.update(status="fail", message={k: S[k]["not_started"].format(cmd=CMD) for k in S})
        return entry
    t0 = parse_time(ev["startedAt"])
    if ev.get("passedAt"):
        el = (parse_time(ev["passedAt"]) - t0).total_seconds()
        ok = el <= minutes * 60
        key = "passed" if ok else "late"
        entry.update(status="pass" if ok else "fail",
                     message={k: S[k][key].format(e=code(_fmt_elapsed(el)), m=m, cmd=CMD) for k in S})
        return entry
    tp = parse_time(push_time)
    grader = [c for c in view.get("checks", [])]
    clean = (view.get("build") or {}).get("ok", True) and grader and not any(is_blocking_failure(c) for c in grader)
    if not pr_only and tp and t0 and tp >= t0 and clean:
        ev["passedAt"] = iso(tp)
        state["event"] = ev
        return evaluate(state, view, chapter, push_time, pr_only=pr_only)
    deadline = iso(t0.fromtimestamp(t0.timestamp() + minutes * 60, t0.tzinfo))
    if tp and t0 and (tp - t0).total_seconds() > minutes * 60:
        entry.update(status="fail", message={k: S[k]["expired"].format(m=m, t=code(ev["startedAt"]), cmd=CMD)
                                             for k in S})
    else:
        entry.update(status="fail", message={k: S[k]["running"].format(t=code(ev["startedAt"]), d=code(deadline))
                                             for k in S})
    return entry


def started_reply(ev: dict, lang: str) -> str:
    t0 = parse_time(ev["startedAt"])
    deadline = iso(t0.fromtimestamp(t0.timestamp() + float(ev.get("minutes", DEFAULT_MINUTES)) * 60, t0.tzinfo))
    return S.get(lang, S["en"])["started_reply"].format(m=f"{float(ev.get('minutes', 10)):g}", d=code(deadline))
