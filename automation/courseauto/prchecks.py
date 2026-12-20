"""``pr`` checks: what the grader reads from the PR itself (DESIGN §4, plan 07/08/10).

- required pain checkboxes ticked (per pain task);
- proof section filled: non-empty text plus an image/graph link;
- the AI-use checkbox answered ("some code" needs a word on where);
- allowed files: every changed file matches the chapter's globs (+ ``ownFiles`` + ALWAYS_ALLOWED);
- commit messages follow COMMIT_GUIDE (shown, never blocking).

The PR template is generated here too (:func:`render_pr_template`), so the format the grader
parses and the template students fill in can't drift apart. Checkboxes are recognized by hidden
ids (``<!-- pain:units -->``), never by their words, so Hebrew works the same as English.
"""

from __future__ import annotations

import re
from typing import Any, Iterable

from .chapters import Chapter
from .common import code, glob_match, tr

# Files any chapter may change (proof images students commit, personal notes).
ALWAYS_ALLOWED = ["proof/**", "notes/**"]

COMMIT_GUIDE = """\
Commit message guide (the grader shows it on every PR; it never blocks):
1. The subject line says what the commit does, as a command:
   "Add arm gear ratio", not "Added arm gear ratio" or "Adds arm gear ratio".
2. The subject line is at most 72 characters and has no period at the end.
3. Need more words? Leave one blank line after the subject, then write the body.
Merge commits and the course bot's commits are skipped."""

SUBJECT_MAX = 72

MARK_CHAPTER = re.compile(r"<!--\s*courseauto:chapter=([\w.\-]+)\s*-->")
_MARK_ANY = re.compile(r"<!--\s*courseauto:[\w\-]+[^>]*-->")
_CHECKBOX = re.compile(
    r"^\s*[-*+]\s*\[(?P<x>[ xX])\]\s*(?P<label>.*?)\s*<!--\s*(?P<kind>pain|ai):(?P<id>[\w\-]+)[^>]*-->(?P<rest>.*)$")
_COMMENT = re.compile(r"<!--.*?-->", re.S)
_IMAGE = re.compile(
    r"!\[[^\]]*\]\([^)]+\)|<img\s[^>]*src=|https?://\S+\.(?:png|jpe?g|gif|svg|webp)\b|"
    r"https://github\.com/user-attachments/assets/\S+|https://github\.com/[^/\s]+/[^/\s]+/assets/\S+",
    re.I)

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "pain_title": "Pain notes for task {n}",
        "pain_ok": "observations ticked",
        "pain_missing": "{n} required observation(s) not ticked yet. Run the given variant and look "
                        "at its log, then tick what you saw.",
        "proof_title": "Proof",
        "proof_ok": "graph and explanation present",
        "proof_no_text": "the proof section needs your explanation: what differs, and why",
        "proof_no_image": "the proof section needs a graph (drag the image into the PR description)",
        "ai_title": "AI-use box",
        "ai_ok": "answered",
        "ai_missing": "tick one line in the AI-use box (any answer is fine)",
        "ai_where": "you ticked \"some code\": add a few words on where",
        "files_title": "Only this chapter's files changed",
        "files_ok": "",
        "files_bad": "{n} file(s) outside this chapter, listed above",
        "commits_title": "Commit messages",
        "commits_ok": "follow the guide",
        "commits_bad": "{n} commit message(s) don't follow the guide (see the git guide page)",
        "why_long": "subject is {n} characters (max 72)",
        "why_period": "subject ends with a period",
        "why_imperative": "subject should be a command (\"Add …\", not \"{w} …\")",
        "why_blank": "leave a blank line between the subject and the body",
        "why_empty": "empty subject",
        # PR template
        "tpl_intro": "Fill this in as you go (leave the `<!-- ... -->` markers in place; tick a "
                     "box by changing `[ ]` to `[x]`). The grader reads the boxes and the proof "
                     "section; the words are for you, your reviewer and the mentor.",
        "tpl_pain": "Task {n} — {title}: what did you see?",
        "tpl_notes": "Notes, in your own words:",
        "tpl_proof": "Proof",
        "tpl_proof_help": "Write below this line: drag your graph image here and explain it — "
                          "what differs, and why (the cause, not just the symptom). Explain every "
                          "difference you see.",
        "tpl_proof_help_no_graph": "Write your explanation below this line (a graph is not "
                                   "required for this chapter).",
        "tpl_ai": "AI use",
        "tpl_ai_q": "I used an AI assistant for:",
        "tpl_ai_nothing": "nothing",
        "tpl_ai_expl": "explanations",
        "tpl_ai_code": "some code (say where):",
        "tpl_rubric": "Your proof will be read against these questions:",
    },
    "he": {
        "pain_title": "הערות על הבעיה במשימה {n}",
        "pain_ok": "התצפיות סומנו",
        "pain_missing": "{n} תצפיות חובה עדיין לא סומנו. הריצו את הגרסה שקיבלתם, הסתכלו בלוג "
                        "שלה, וסמנו את מה שראיתם.",
        "proof_title": "הוכחה",
        "proof_ok": "יש גרף והסבר",
        "proof_no_text": "בחלק ההוכחה חסר ההסבר שלכם: מה שונה, ולמה",
        "proof_no_image": "בחלק ההוכחה חסר גרף (גררו את התמונה לתיאור ה־PR)",
        "ai_title": "תיבת השימוש ב־AI",
        "ai_ok": "נענתה",
        "ai_missing": "סמנו שורה אחת בתיבת השימוש ב־AI (כל תשובה בסדר)",
        "ai_where": "סימנתם \"קצת קוד\": הוסיפו כמה מילים על איפה",
        "files_title": "השתנו רק קבצים של הפרק הזה",
        "files_ok": "",
        "files_bad": "{n} קבצים מחוץ לפרק, ברשימה למעלה",
        "commits_title": "הודעות קומיט",
        "commits_ok": "לפי המדריך",
        "commits_bad": "{n} הודעות קומיט לא לפי המדריך (ראו את דף מדריך ה־git)",
        "why_long": "שורת הנושא באורך {n} תווים (מקסימום 72)",
        "why_period": "שורת הנושא מסתיימת בנקודה",
        "why_imperative": "שורת הנושא צריכה להיות פקודה (\"Add …\", לא \"{w} …\")",
        "why_blank": "השאירו שורה ריקה בין שורת הנושא לגוף ההודעה",
        "why_empty": "שורת נושא ריקה",
        "tpl_intro": "מלאו את זה תוך כדי עבודה (השאירו את סימוני `<!-- ... -->` במקומם; סמנו "
                     "תיבה על ידי שינוי `[ ]` ל־`[x]`). הבודק קורא את התיבות ואת חלק ההוכחה; "
                     "המילים הן בשבילכם, בשביל מי שעושה לכם review ובשביל המנטור.",
        "tpl_pain": "משימה {n} — {title}: מה ראיתם?",
        "tpl_notes": "הערות, במילים שלכם:",
        "tpl_proof": "הוכחה",
        "tpl_proof_help": "כתבו מתחת לשורה הזו: גררו לכאן את תמונת הגרף והסבירו אותו — מה שונה, "
                          "ולמה (הסיבה, לא רק הסימפטום). הסבירו כל הבדל שאתם רואים.",
        "tpl_proof_help_no_graph": "כתבו את ההסבר שלכם מתחת לשורה הזו (אין חובה לצרף גרף בפרק "
                                   "הזה).",
        "tpl_ai": "שימוש ב־AI",
        "tpl_ai_q": "השתמשתי בעוזר AI בשביל:",
        "tpl_ai_nothing": "כלום",
        "tpl_ai_expl": "הסברים",
        "tpl_ai_code": "קצת קוד (כתבו איפה):",
        "tpl_rubric": "ההוכחה תיקרא לפי השאלות האלה:",
    },
}


def _s(key: str, **kw) -> dict:
    """Both languages at once; the checklist picks one with ``tr``."""
    return {lang: S[lang][key].format(**kw) for lang in S}


# ------------------------------------------------------------------ parsing the PR body

def parse_checkboxes(body: str) -> dict[str, dict]:
    """``{"pain:units": {"checked": True, "label": ..., "rest": ...}, "ai:code": {...}}``."""
    out: dict[str, dict] = {}
    lines = (body or "").splitlines()
    for i, line in enumerate(lines):
        m = _CHECKBOX.match(line)
        if not m:
            continue
        rest = m.group("rest").strip()
        if not rest and i + 1 < len(lines):  # "say where" may go on the next line
            nxt = lines[i + 1].strip()
            if nxt and not nxt.startswith(("- [", "* [", "<!--", "#")):
                rest = nxt
        out[f"{m.group('kind')}:{m.group('id')}"] = {
            "checked": m.group("x") in "xX", "label": m.group("label"), "rest": _COMMENT.sub("", rest).strip()}
    return out


_PROOF_HEADING = re.compile(r"^\s*#{2,3}\s+(?:Proof|הוכחה)\s*$", re.M | re.I)
_NEXT_HEADING = re.compile(r"^\s*#{2,3}\s+", re.M)


def section(body: str, name: str) -> str | None:
    """Text after ``<!-- courseauto:<name> -->`` up to the next courseauto marker.
    For ``proof``, falls back to the ``### Proof`` / ``### הוכחה`` heading if a student
    accidentally deleted the HTML marker."""
    body = body or ""
    m = re.search(r"<!--\s*courseauto:" + re.escape(name) + r"\b[^>]*-->", body)
    if m:
        rest = body[m.end():]
        n = _MARK_ANY.search(rest)
        return rest[: n.start()] if n else rest
    if name == "proof":
        hm = _PROOF_HEADING.search(body)
        if hm:
            rest = body[hm.end():]
            stops = [p.start() for p in (_MARK_ANY.search(rest), _NEXT_HEADING.search(rest)) if p]
            return rest[: min(stops)] if stops else rest
    return None


def proof_status(text: str | None) -> tuple[bool, bool]:
    """(has_text, has_image) for a proof section."""
    if text is None:
        return False, False
    has_image = bool(_IMAGE.search(text))
    t = _COMMENT.sub("", text)
    t = _IMAGE.sub("", t)
    t = re.sub(r"!\[[^\]]*\]|\[[^\]]*\]\([^)]*\)|<[^>]+>", " ", t)
    t = re.sub(r"^\s*#+.*$", " ", t, flags=re.M)   # headings
    words = re.findall(r"\w+", t, flags=re.U)
    return len(words) >= 5, has_image


def chapter_from_body(body: str | None) -> str | None:
    m = MARK_CHAPTER.search(body or "")
    return m.group(1) if m else None


# ------------------------------------------------------------------ checks

def pain_checks(chapter: Chapter, boxes: dict[str, dict]) -> list[dict]:
    out = []
    for t in chapter.pain_tasks():
        n = t.get("n")
        required = [b for b in t.get("painCheckboxes") or [] if b.get("required")]
        missing = [b for b in required if not boxes.get(f"pain:{b['id']}", {}).get("checked")]
        out.append({
            "id": f"{chapter.id}.{n}-pain", "task": n, "kind": "pr",
            "status": "fail" if missing else "pass",
            "title": {lang: tr(t.get("title"), lang) or S[lang]["pain_title"].format(n=n) for lang in S},
            "message": _s("pain_missing", n=len(missing)) if missing else _s("pain_ok"),
        })
    return out


def proof_check(chapter: Chapter, body: str, other_entries: Iterable[dict]) -> dict:
    proof = chapter.proof
    needs_graph = proof.get("needsGraph", True) is not False
    has_text, has_image = proof_status(section(body, "proof"))
    ok = has_text and (has_image or not needs_graph)
    entry = {"id": f"{chapter.id}-proof", "task": proof.get("task"), "kind": "pr",
             "title": _s("proof_title")}
    if ok:
        entry.update(status="pass", message=_s("proof_ok"))
        return entry
    failing = [c for c in other_entries if c.get("status") in ("fail", "error") and c.get("kind") != "pr"]
    if failing:
        tasks = [c.get("task") for c in failing if c.get("task") is not None]
        entry.update(status="waiting", waitingFor=min(tasks) if tasks else None)
        return entry
    msgs = []
    if not has_text:
        msgs.append(_s("proof_no_text"))
    if needs_graph and not has_image:
        msgs.append(_s("proof_no_image"))
    entry.update(status="fail", message={lang: "; ".join(m[lang] for m in msgs) for lang in S})
    return entry


def ai_check(chapter: Chapter, boxes: dict[str, dict]) -> dict:
    ai = {k: v for k, v in boxes.items() if k.startswith("ai:")}
    ticked = [k for k, v in ai.items() if v["checked"]]
    entry = {"id": f"{chapter.id}-ai-use", "task": None, "kind": "pr", "title": _s("ai_title")}
    if not ticked:
        entry.update(status="fail", message=_s("ai_missing"))
    elif "ai:code" in ticked and not ai["ai:code"]["rest"]:
        entry.update(status="fail", message=_s("ai_where"))
    else:
        entry.update(status="pass", message=_s("ai_ok"))
    return entry


def outside_files(chapter: Chapter, changed: Iterable[dict | str]) -> list[str]:
    """Changed paths (``pulls/{n}/files`` items or plain strings) outside the allowed globs."""
    allowed = chapter.allowed_files + chapter.own_files + ALWAYS_ALLOWED
    bad = []
    for f in changed:
        paths = [f] if isinstance(f, str) else [f.get("filename"), f.get("previous_filename")]
        for p in paths:
            if p and not glob_match(p, allowed) and p not in bad:
                bad.append(p)
    return bad


def files_check(chapter: Chapter, outside: list[str]) -> dict:
    return {"id": f"{chapter.id}-files", "task": None, "kind": "pr", "title": _s("files_title"),
            "status": "fail" if outside else "pass",
            "message": _s("files_bad", n=len(outside)) if outside else None}


_PAST_OK = {"need", "embed", "feed", "speed", "seed", "shed", "bleed", "proceed", "succeed", "exceed"}
_ING_OK = {"bring", "string", "ping", "ring", "sing", "spring", "swing", "log"}
_VERBS = {"add", "fix", "update", "change", "remove", "make", "use", "set", "move", "rename",
          "implement", "create", "improve", "tune", "configure", "refactor", "clean", "delete",
          "replace", "test", "log", "handle", "write", "read", "apply", "enable", "disable", "limit",
          "invert", "home", "zero", "tidy", "revert", "bump", "hold", "run", "stop", "start", "wire",
          "connect", "reduce", "increase", "call", "return", "switch", "split", "merge", "format",
          "document", "simplify", "clamp", "check", "guard", "map", "bind", "load", "save", "sort"}


def commit_problems(message: str) -> list[dict]:
    lines = (message or "").splitlines()
    subject = lines[0].strip() if lines else ""
    probs = []
    if not subject:
        return [_s("why_empty")]
    if len(subject) > SUBJECT_MAX:
        probs.append(_s("why_long", n=len(subject)))
    if subject.endswith(".") and not subject.endswith("..."):
        probs.append(_s("why_period"))
    first = re.sub(r"^[\w\-]+(\([^)]*\))?!?:\s*", "", subject)  # tolerate "fix: add ..."
    w = (first.split() or [""])[0]
    wl = w.lower().strip(",.:;")
    if wl.isascii() and wl.isalpha():
        bad = ((wl.endswith("ed") and len(wl) > 3 and wl not in _PAST_OK)
               or (wl.endswith("ing") and len(wl) > 4 and wl not in _ING_OK)
               or (wl.endswith("s") and (wl[:-1] in _VERBS or (wl.endswith("es") and wl[:-2] in _VERBS))))
        if bad:
            probs.append(_s("why_imperative", w=w))
    if len(lines) > 1 and lines[1].strip():
        probs.append(_s("why_blank"))
    return probs


def is_skipped_commit(c: dict, bot_logins: Iterable[str] = ()) -> bool:
    msg = (c.get("commit") or {}).get("message") or c.get("message") or ""
    if len(c.get("parents") or []) > 1 or msg.startswith("Merge "):
        return True
    login = ((c.get("author") or {}) or {}).get("login") or ""
    if login.endswith("[bot]") or login in set(bot_logins):
        return True
    return False


def commits_check(chapter: Chapter, commits: list[dict], bot_logins: Iterable[str] = ()) -> dict:
    details = []
    n_bad = 0
    for c in commits:
        if is_skipped_commit(c, bot_logins):
            continue
        msg = (c.get("commit") or {}).get("message") or c.get("message") or ""
        probs = commit_problems(msg)
        if probs:
            n_bad += 1
            subj = msg.splitlines()[0] if msg else ""
            sha = (c.get("sha") or "")[:7]
            details.append({lang: f"{code(sha)} {code(subj[:80])}: " + "; ".join(p[lang] for p in probs)
                            for lang in S})
    return {"id": f"{chapter.id}-commits", "task": None, "kind": "pr", "blocking": False,
            "title": _s("commits_title"), "status": "fail" if n_bad else "pass",
            "message": _s("commits_bad", n=n_bad) if n_bad else _s("commits_ok"),
            "details": details[:10]}


def run_all(chapter: Chapter, body: str, changed_files: list, commits: list,
            grader_checks: list[dict], bot_logins: Iterable[str] = ()) -> tuple[list[dict], list[str]]:
    """All PR checks. Returns (entries, outside_files)."""
    boxes = parse_checkboxes(body or "")
    entries = pain_checks(chapter, boxes)
    outside = outside_files(chapter, changed_files)
    entries.append(files_check(chapter, outside))
    entries.append(ai_check(chapter, boxes))
    entries.append(commits_check(chapter, commits, bot_logins))
    entries.append(proof_check(chapter, body or "", list(grader_checks) + entries))
    return entries, outside


# ------------------------------------------------------------------ the PR template

def render_pr_template(chapter: Chapter, lang: str) -> str:
    t = S.get(lang, S["en"])
    out = [f"<!-- courseauto:chapter={chapter.id} -->"]
    if lang == "he":
        out.append('<div dir="rtl">\n')
    out.append(f"## {chapter.id} — {chapter.title(lang)}\n")
    out.append(t["tpl_intro"] + "\n")
    for task in chapter.pain_tasks():
        n = task.get("n")
        out.append(f"### {t['tpl_pain'].format(n=n, title=tr(task.get('title'), lang))}")
        out.append(f"<!-- courseauto:pain task={n} -->")
        for b in task.get("painCheckboxes") or []:
            req = " required" if b.get("required") else ""
            out.append(f"- [ ] {tr(b, lang)} <!-- pain:{b['id']}{req} -->")
        out.append("")
        out.append(t["tpl_notes"])
        out.append("")
    out.append(f"### {t['tpl_proof']}")
    out.append("<!-- courseauto:proof -->")
    rubric = tr(chapter.proof.get("rubric"), lang)
    needs_graph = chapter.proof.get("needsGraph", True) is not False
    help_ = t["tpl_proof_help"] if needs_graph else t["tpl_proof_help_no_graph"]
    if rubric:
        help_ += "\n" + t["tpl_rubric"] + "\n" + rubric
    out.append("<!-- " + help_.replace("--", "—") + " -->")
    out.append("")
    out.append(f"### {t['tpl_ai']}")
    out.append("<!-- courseauto:ai -->")
    out.append(t["tpl_ai_q"])
    out.append(f"- [ ] {t['tpl_ai_nothing']} <!-- ai:nothing -->")
    out.append(f"- [ ] {t['tpl_ai_expl']} <!-- ai:explanations -->")
    out.append(f"- [ ] {t['tpl_ai_code']} <!-- ai:code -->")
    out.append("<!-- courseauto:end -->")
    if lang == "he":
        out.append("\n</div>")
    return "\n".join(out) + "\n"
