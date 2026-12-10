"""Render the single checklist comment on a student's PR (plan 09 §1), in English or Hebrew.

Input is the *view*: the grader's results (public, or public+hidden merged), plus the PR checks
(``prChecks``, kind ``pr``) from :mod:`courseauto.prchecks`, plus a few run facts the workflow
adds (``push``, ``graphUrl``/``logUrl`` on each check, ``event``). Output is markdown that
ends with the hidden state marker.

Voice (plan 09): short, plain, specific; points at evidence; never blames; never gives code.
"""

from __future__ import annotations

from typing import Any

from . import state as st
from .chapters import Chapter, docs_url
from .common import COMPARATOR_SYMBOL, code, fmt_num, tr
from .results import BAD, host_stall_note, regression_failed, stall_pause_ms

SYMBOL = {"pass": "✓", "fail": "✗", "error": "✗", "unsure": "?", "skip": "–", "waiting": "–"}

# Hebrew constants below are a MACHINE DRAFT and NEED A HUMAN CHECK (plan 09 §6, DESIGN §7).
# Code, log keys, units and numbers stay in backticks so RTL renders them the right way round.
S = {
    "en": {
        "header": "Chapter {id} — {title}",
        "sub": "push {push} · {sets} · grader {ver} · commit {sha}",
        "public": "public scenarios",
        "hidden": "public + hidden scenarios",
        "build_failed": "**✗ The build failed, so no scenarios ran.** Fix the build first. "
                        "Here is what the compiler said:",
        "all_pass": "**All checks pass.**",
        "to_fix": "**{n} to fix.** Start with the first ✗.",
        "limit": "limit",
        "graph": "graph",
        "log": "log",
        "where": "Where to look:",
        "window": "sim time {w}",
        "hint0": "Stuck? Reply {cmd} for a hint.",
        "hintk": "Hint {k} of 3 used ▸ reply {cmd} for the next one",
        "hint_locked": " (opens after this check fails on {need} pushes; so far {have})",
        "hint3": "All 3 hints used ▸ add the `need help` label and the mentor will look at this PR.",
        "reruns": "Failed on both runs ({runs}). A local rerun with the same seed may differ a little "
                  "(real-time sim).",
        "unsure": "grader unsure (flaky): the two runs disagree ({runs}, limit {limit}). This doesn't "
                  "count against you; the mentor has been told.",
        "unsure_stall": "grader unsure: the machine running the grader paused in every run of this check "
                        "({n} runs, longest pause {ms}), so nothing was measured. This doesn't count "
                        "against you; the mentor has been told.",
        "stall_rerun": "re-run: the machine paused",
        "variation": "hidden scenario: {v}",
        "crash_at": "crashed at sim time {t}",
        "crash": "crashed or timed out",
        "trace": "Stack trace",
        "skip": "skipped",
        "waiting_task": "waiting for task {n}",
        "waiting": "waiting",
        "regression_ok": "Regression ({m} public scenario): ✓",
        "regression_bad": "Regression ({m} public scenario): ✗ {ids}. Something in this PR broke "
                          "earlier work. It doesn't block until the next milestone.",
        "regression_unsure": "Regression ({m} public scenario): ? grader unsure",
        "files_title": "**Files outside this chapter.** These changed, but this chapter doesn't "
                       "touch them:",
        "files_item": "{path}: restore this file to how it is on `main`.",
        "pro": "**Phoenix Pro features in a core chapter:** {list}. Core chapters are graded "
               "without Pro, so the real robot would behave differently from the sim. Use the "
               "non-Pro way here; Pro features belong in the Pro chapter.",
        "nonblocking": "(doesn't block)",
        "hidden_pass": "hidden ✓",
        "hidden_waits": "The hidden scenarios haven't run yet: they run once every public check passes.",
        "ready_waits": "This PR is a draft, so only the public scenarios ran. When every line is green, mark it "
                       "**Ready for review**: the hidden scenarios run then, and they must pass too.",
        "proof": "Proof",
        "footer": "Reply `/hint <task>` (for example `/hint 3`) for a hint on a ✗ line. Measured "
                  "values come from the course world's truth, not from your logs.",
        "event_line": "Event mode: failure {f} injected at {t}.",
        # the grade run's own Summary page (courseauto.grade preview)
        "preview_head": "**Checklist preview from this run.** The course checks this result, then posts the "
                        "checklist on your PR (with graphs and logs) and the check `course / grade`, usually "
                        "within a minute. That check is the one that counts.",
        "preview_pass": "All checks pass.",
        "preview_fix": "{n} to fix.",
        "preview_where": "The checklist is on this run's Summary page: {url}",
    },
    "he": {
        "header": "פרק {id} — {title}",
        "sub": "דחיפה {push} · {sets} · בודק {ver} · קומיט {sha}",
        "public": "תרחישים פומביים",
        "hidden": "תרחישים פומביים + נסתרים",
        "build_failed": "**✗ הבנייה נכשלה, ולכן אף תרחיש לא רץ.** קודם צריך לתקן את הבנייה. "
                        "זה מה שהקומפיילר אמר:",
        "all_pass": "**כל הבדיקות עוברות.**",
        "to_fix": "**{n} לתיקון.** כדאי להתחיל מה־✗ הראשון.",
        "limit": "גבול",
        "graph": "גרף",
        "log": "לוג",
        "where": "איפה להסתכל:",
        "window": "זמן סימולציה {w}",
        "hint0": "תקועים? הגיבו {cmd} כדי לקבל רמז.",
        "hintk": "נוצל רמז {k} מתוך 3 ▸ הגיבו {cmd} לרמז הבא",
        "hint_locked": " (נפתח אחרי שהבדיקה נכשלת ב־{need} דחיפות; עד עכשיו {have})",
        "hint3": "נוצלו כל 3 הרמזים ▸ הוסיפו את התווית `need help` והמנטור יסתכל על ה־PR.",
        "reruns": "נכשל בשתי הריצות ({runs}). ריצה מקומית עם אותו seed יכולה לצאת קצת שונה "
                  "(סימולציה בזמן אמת).",
        "unsure": "הבודק לא בטוח (לא יציב): שתי הריצות לא מסכימות ({runs}, גבול {limit}). זה לא "
                  "נספר נגדכם; המנטור קיבל הודעה.",
        "unsure_stall": "הבודק לא בטוח: המחשב שמריץ את הבודק נעצר בכל הרצה של הבדיקה הזו ({n} הרצות, "
                        "העצירה הארוכה {ms}), ולכן שום דבר לא נמדד. זה לא נספר נגדכם; המנטור קיבל הודעה.",
        "stall_rerun": "הורץ שוב: המחשב נעצר",
        "variation": "תרחיש נסתר: {v}",
        "crash_at": "קרס בזמן סימולציה {t}",
        "crash": "קרס או חרג מהזמן",
        "trace": "Stack trace",
        "skip": "דולג",
        "waiting_task": "מחכה למשימה {n}",
        "waiting": "מחכה",
        "regression_ok": "רגרסיה (התרחיש הפומבי של {m}): ✓",
        "regression_bad": "רגרסיה (התרחיש הפומבי של {m}): ✗ {ids}. משהו ב־PR הזה שבר עבודה "
                          "קודמת. זה לא חוסם עד אבן הדרך הבאה.",
        "regression_unsure": "רגרסיה (התרחיש הפומבי של {m}): ? הבודק לא בטוח",
        "files_title": "**קבצים מחוץ לפרק.** הקבצים האלה השתנו, אבל הפרק הזה לא נוגע בהם:",
        "files_item": "{path}: החזירו את הקובץ למצב שלו ב־`main`.",
        "pro": "**יכולות Phoenix Pro בפרק ליבה:** {list}. פרקי הליבה נבדקים בלי Pro, ולכן "
               "הרובוט האמיתי יתנהג אחרת מהסימולציה. השתמשו כאן בדרך שאינה Pro; היכולות האלה "
               "שייכות לפרק ה־Pro.",
        "nonblocking": "(לא חוסם)",
        "hidden_pass": "נסתר ✓",
        "hidden_waits": "התרחישים הנסתרים עוד לא רצו: הם ירוצו ברגע שכל הבדיקות הפומביות עוברות.",
        "ready_waits": "ה־PR הזה הוא טיוטה, ולכן רצו רק התרחישים הפומביים. כשכל השורות ירוקות, סמנו אותו "
                       "**Ready for review**: אז ירוצו התרחישים הנסתרים, וגם הם צריכים לעבור.",
        "proof": "הוכחה",
        "footer": "הגיבו `/hint <task>` (למשל `/hint 3`) כדי לקבל רמז על שורה עם ✗. הערכים "
                  "הנמדדים באים מהאמת של עולם הקורס, לא מהלוגים שלכם.",
        "event_line": "מצב אירוע: התקלה {f} הוזרקה ב־{t}.",
        "preview_head": "**תצוגה מקדימה של הרשימה מהריצה הזו.** הקורס בודק את התוצאה, ואז מפרסם את הרשימה "
                        "ב־PR שלכם (עם גרפים ולוגים) ואת הבדיקה `course / grade`, בדרך כלל תוך דקה. "
                        "הבדיקה הזו היא הקובעת.",
        "preview_pass": "כל הבדיקות עוברות.",
        "preview_fix": "{n} לתיקון.",
        "preview_where": "הרשימה נמצאת בעמוד ה־Summary של הריצה הזו: {url}",
    },
}

HINT_GATE = {1: 0, 2: 2, 3: 3}   # hint level -> failed pushes needed (plan 09 §2)


def s(lang: str, key: str, **kw) -> str:
    table = S.get(lang, S["en"])
    return table.get(key, S["en"][key]).format(**kw)


# ------------------------------------------------------------------ pieces

def check_title(c: dict, chapter: Chapter | None, lang: str) -> str:
    meta = chapter.check(c["id"]) if chapter else None
    if meta and meta.get("title"):
        return tr(meta["title"], lang)
    if c.get("title"):
        return tr(c["title"], lang)
    return c["id"]


def measured(c: dict, lang: str) -> str:
    """`0.31 deg` (limit `≤ 1.0 deg`) — numbers always in backticks (RTL-safe)."""
    v = c.get("value")
    if v is None:
        return ""
    unit = c.get("unit") or ""
    val = code(f"{fmt_num(v)} {unit}".strip())
    lim = c.get("limit")
    if lim is None:
        return val
    sym = COMPARATOR_SYMBOL.get(c.get("comparator") or "", c.get("comparator") or "")
    return f"{val} ({s(lang, 'limit')} {code(f'{sym} {fmt_num(lim)} {unit}'.strip())})"


def links(c: dict, lang: str) -> str:
    out = []
    if c.get("graphUrl"):
        out.append(f"[{s(lang, 'graph')}]({c['graphUrl']})")
    if c.get("logUrl"):
        out.append(f"[{s(lang, 'log')}]({c['logUrl']})")
    return " ".join(out)


def hint_status(c: dict, state: dict, lang: str) -> str:
    level = st.hint_level(state, c["id"])
    task = c.get("task")
    cmd = code(f"/hint {task}" if task is not None else f"/hint {c['id']}")
    if level >= 3:
        return s(lang, "hint3")
    if level == 0:
        return s(lang, "hint0", cmd=cmd)
    line = s(lang, "hintk", k=level, cmd=cmd)
    need = HINT_GATE[level + 1]
    have = st.failed_pushes(state, c["id"])
    if have < need:
        line += s(lang, "hint_locked", need=need, have=have)
    return line


def first_failing_task(view: dict) -> Any:
    tasks = [c.get("task") for c in view.get("checks", []) if c.get("status") in BAD and c.get("task") is not None]
    return min(tasks, key=_task_key) if tasks else None


def _task_key(t: Any) -> tuple:
    try:
        return (0, float(t))
    except (TypeError, ValueError):
        return (1, 0.0)


def render_check(c: dict, chapter: Chapter | None, state: dict, lang: str, docs_base: str | None,
                 view: dict) -> list[str]:
    status = c.get("status", "skip")
    sym = SYMBOL.get(status, "?")
    task = c.get("task")
    title = check_title(c, chapter, lang)
    if docs_base and chapter is not None and task is not None:
        url = docs_url(docs_base, lang, chapter.folder, f"task-{task}")
        title = f"[{title}]({url})"
    head = f"- {sym} **{task}** {title}" if task is not None else f"- {sym} {title}"
    parts: list[str] = []
    meta = chapter.check(c["id"]) if chapter else None
    unit_meta = (meta or {}).get("unit")
    if unit_meta and not c.get("unit"):
        c = dict(c, unit=unit_meta)

    stall = host_stall_note(c)
    if stall == "unsure":
        st = c.get("stall") or {}
        parts.append(s(lang, "unsure_stall", n=code(fmt_num(st.get("discardedRuns"))),
                       ms=code(f"{fmt_num(stall_pause_ms(st))} ms")))
    elif status == "unsure":
        runs = ", ".join(code(fmt_num(r)) for r in c.get("runs") or [c.get("value")])
        sym_ = COMPARATOR_SYMBOL.get(c.get("comparator") or "", "")
        lim = code(f"{sym_} {fmt_num(c.get('limit'))} {c.get('unit') or ''}".strip())
        parts.append(s(lang, "unsure", runs=runs, limit=lim))
    elif status == "error":
        t = c.get("simTime")
        parts.append(s(lang, "crash_at", t=code(f"{fmt_num(t)} s")) if t is not None else s(lang, "crash"))
    elif status == "skip":
        parts.append(s(lang, "skip"))
    elif status == "waiting":
        wt = c.get("waitingFor")
        if wt is None and c.get("kind") == "pr":
            wt = first_failing_task(view)
        parts.append(s(lang, "waiting_task", n=wt) if wt is not None else s(lang, "waiting"))
    else:
        m = measured(c, lang)
        if m:
            parts.append(m)
        msg = tr(c.get("message"), lang)
        if msg:
            parts.append(msg)
    if c.get("set") == "hidden" and c.get("variation"):
        parts.append(s(lang, "variation", v=code(c["variation"])))
    if status == "pass" and c.get("hiddenStatus") == "pass":
        parts.append(s(lang, "hidden_pass"))
    if c.get("blocking") is False and status in BAD:
        parts.append(s(lang, "nonblocking"))
    if stall == "rerun":
        parts.append(s(lang, "stall_rerun"))
    lk = links(c, lang)
    line = head
    if parts:
        line += " — " + " · ".join(parts)
    if lk:
        line += " · " + lk
    lines = [line]

    # sub-lines
    for d in c.get("details") or []:
        lines.append(f"  - {tr(d, lang)}")
    if status in BAD and c.get("kind") != "pr":
        where = tr((meta or {}).get("whereToLook"), lang)
        win = c.get("window")
        if where or win:
            txt = s(lang, "where") + (" " + where if where else "")
            if isinstance(win, (list, tuple)) and len(win) == 2:
                txt += " (" + s(lang, "window", w=code(f"{fmt_num(win[0])}–{fmt_num(win[1])} s")) + ")"
            lines.append("  - " + txt)
        runs = c.get("runs") or []
        if status == "fail" and c.get("kind") == "realtime" and len(runs) >= 2:
            lines.append("  - " + s(lang, "reruns", runs=", ".join(code(fmt_num(r)) for r in runs)))
        if status == "error" and c.get("stackTrace"):
            trace = str(c["stackTrace"]).replace("```", "'''")
            lines.append(f"  <details><summary>{s(lang, 'trace')}</summary>\n\n  ```text\n"
                         + "\n".join("  " + l for l in trace.splitlines()) + "\n  ```\n  </details>")
        lines.append("  - " + hint_status(c, state, lang))
    return lines


# ------------------------------------------------------------------ whole comment

def _order(entries: list[dict]) -> list[dict]:
    def key(c):
        t = c.get("task")
        return (_task_key(t) if t is not None else (2, 0.0), 1 if c.get("kind") == "pr" else 0)
    return sorted(entries, key=key)


def render(view: dict, state: dict, chapter: Chapter | None, lang: str = "en",
           docs_base: str | None = None, include_state: bool = True) -> str:
    lang = lang if lang in S else "en"
    chapter_id = view.get("chapter") or (chapter.id if chapter else "?")
    title = chapter.title(lang) if chapter else chapter_id
    out: list[str] = [st.CHECKLIST_MARKER]
    out.append("### " + s(lang, "header", id=chapter_id, title=title))
    sets = s(lang, "hidden") if "hidden" in (view.get("sets") or []) else s(lang, "public")
    ver = code("v" + str(view["graderVersion"])) if view.get("graderVersion") else code("?")
    sha = code((view.get("commit") or "")[:7] or "?")
    out.append(s(lang, "sub", push=code(view.get("push") or st.pushes(state) or 1), sets=sets, ver=ver, sha=sha))
    out.append("")

    build = view.get("build") or {}
    if not build.get("ok", True):
        out.append(s(lang, "build_failed"))
        out.append("")
        msg = (build.get("message") or "").replace("```", "'''")
        out.append("```text\n" + msg.strip() + "\n```")
        out.append("")

    entries = list(view.get("checks", [])) + list(view.get("prChecks", []))
    n_bad = sum(1 for c in entries if c.get("status") in BAD and c.get("blocking", True) is not False)
    n_bad += 1 if regression_failed(view) else 0
    if build.get("ok", True):
        out.append(s(lang, "all_pass") if n_bad == 0 else s(lang, "to_fix", n=n_bad))
        out.append("")
        if view.get("hiddenWaits"):
            out.append(s(lang, "hidden_waits"))
            out.append("")
        if view.get("readyWaits"):
            out.append(s(lang, "ready_waits"))
            out.append("")

    contract = view.get("contract") or {}
    files = contract.get("allowedFilesViolations") or []
    if files:
        out.append(s(lang, "files_title"))
        for p in files:
            out.append("- " + s(lang, "files_item", path=code(p)))
        out.append("")
    pro = contract.get("proFeatures") or []
    if pro and (chapter is None or chapter.id != "pro"):
        out.append(s(lang, "pro", list=", ".join(code(p) for p in pro)))
        out.append("")

    for c in _order(entries):
        out.extend(render_check(c, chapter, state, lang, docs_base, view))
    out.append("")

    reg = view.get("regression")
    if reg and reg.get("milestone") and reg.get("status") not in (None, "skip"):
        m = code(reg["milestone"])
        if reg["status"] == "pass":
            out.append(s(lang, "regression_ok", m=m))
        elif reg["status"] == "unsure":
            out.append(s(lang, "regression_unsure", m=m))
        else:
            ids = ", ".join(code(i) for i in reg.get("failed") or []) or ""
            out.append(s(lang, "regression_bad", m=m, ids=ids))
        out.append("")

    ev = (state or {}).get("event")
    if ev and ev.get("startedAt") and ev.get("failure"):
        out.append(s(lang, "event_line", f=code(ev["failure"]), t=code(ev["startedAt"])))
        out.append("")

    out.append(f"<sub>{s(lang, 'footer')}</sub>")
    body = "\n".join(out)
    if lang == "he":
        body = st.CHECKLIST_MARKER + '\n<div dir="rtl">\n\n' + body.replace(st.CHECKLIST_MARKER + "\n", "", 1) + "\n\n</div>"
    if include_state:
        body = st.replace(body, state)
    return body
