"""AI advice on a merged PR's proof, and on peer reviews (plan 09 §4-5, plan 12 decisions).

Claude Messages API over raw HTTP (stdlib only): ``POST https://api.anthropic.com/v1/messages``,
model ``claude-opus-5-5``. The request carries **only** the proof text, the proof's graph images
(base64) and the chapter rubric: never the student's name, login or repo name. The rubric goes
in the system prompt with ``cache_control`` so repeated reviews of a chapter reuse the cache.

Output: one advisory comment that points at evidence and never writes the explanation for the
student, plus the ``revise-suggested`` label when any rubric answer is "no" (the mentor converts
it to ``revise`` or clears it). Peer reviews with fewer than 2 line-tied comments are flagged.
No ``ANTHROPIC_API_KEY`` -> the AI part is skipped with a note in the job log/summary.

CLI (local runs; in the course, ``courseauto.ops`` calls ``proof_flow`` / ``peer_flow``)::

    python -m courseauto.review proof --course-root .course --student-root .   # merged / edited PR
    python -m courseauto.review peer  --course-root .course --student-root .   # pull_request_review
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import re
import time
from pathlib import Path
from typing import Any, Callable

from . import grade, prchecks
from .chapters import Chapter, Course
from .common import CourseError, append_step_summary, load_course_yml, load_event, neutralize, run_cli, tr
from .gh import GitHub, download, is_attachment_url, urllib_transport

API_URL = "https://api.anthropic.com/v1/messages"
MODEL = "claude-opus-5-5"
ANTHROPIC_VERSION = "2023-06-01"
MAX_IMAGES = 4
MAX_IMAGE_BYTES = 3_700_000          # stays under the API's per-image limit after base64
MIN_LINE_COMMENTS = 2
MARKER_PROOF = "<!-- courseauto:ai-review -->"
MARKER_PEER = "<!-- courseauto:peer-review"
LABEL_SUGGEST = "revise-suggested"
LABEL_REVISE = "revise"

SYSTEM_PROOF = """\
You review short written proofs from high-school students in an FRC robot-programming course.
Each proof is a graph from the student's own simulator run plus their explanation of it.
Your comment is advice; a mentor makes every final call.

Rules for your comment:
- Point at the evidence: name the signal, the moment in the run, or the sentence you mean.
- Ask the question that leads the student to the cause. Never write the explanation for them,
  never give code, never state the answer they are missing.
- Short, plain and specific. Never blame. At most 120 words.
- Code names, log keys and units stay in English inside backticks.
- Write the comment in {language}. The student may have written in English or Hebrew.

Judge the proof against the three rubric questions given below. Answer each with
"yes", "no" or "unclear". Set "revise" to true when any answer is "no"."""

SYSTEM_PEER = """\
You give advice to a high-school student who wrote a peer code review in an FRC robot-programming
course. The review should follow the chapter's review checklist and tie comments to code lines.
Say which checklist items the review covered well and which it skipped, pointing at the reviewer's
own comments. Short, plain, never blaming, at most 100 words, no code. Write in {language}."""

PROOF_SCHEMA = {
    "type": "object",
    "properties": {
        "right_signals": {"type": "string", "enum": ["yes", "no", "unclear"]},
        "explains_cause": {"type": "string", "enum": ["yes", "no", "unclear"]},
        "nothing_unexplained": {"type": "string", "enum": ["yes", "no", "unclear"]},
        "revise": {"type": "boolean"},
        "comment": {"type": "string"},
    },
    "required": ["right_signals", "explains_cause", "nothing_unexplained", "revise", "comment"],
    "additionalProperties": False,
}

PEER_SCHEMA = {
    "type": "object",
    "properties": {"comment": {"type": "string"}, "covers_checklist": {"type": "boolean"}},
    "required": ["comment", "covers_checklist"],
    "additionalProperties": False,
}

LANG_NAME = {"en": "English", "he": "Hebrew"}

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "head": "**AI advice on your proof** (advice only; the mentor decides)",
        "q1": "Does the graph show the right signals?",
        "q2": "Does the text say what differs, and why?",
        "q3": "Is every difference explained?",
        "suggest": "Suggested label: `revise-suggested`. Edit the proof section of this PR's "
                   "description; the edit triggers a fresh review. You're not blocked.",
        "fine": "No changes suggested.",
        "peer_head": "**AI advice on this review** (advice only)",
        "peer_thin": "This review has {n} comment(s) tied to code lines; a review counts with at "
                     "least {m}. Add comments on the specific lines you're asking about.",
        "skipped": "AI review skipped: no `ANTHROPIC_API_KEY` is set for this repo. The mentor "
                   "reads the proof in the weekly batch.",
        "no_proof": "The proof section is empty, so there was nothing for the AI to read.",
        "failed": "AI review didn't run this time ({why}). Nothing is blocked; the mentor reads the "
                  "proof in the weekly batch.",
    },
    "he": {
        "head": "**עצות AI על ההוכחה שלכם** (עצה בלבד; המנטור מחליט)",
        "q1": "האם הגרף מראה את האותות הנכונים?",
        "q2": "האם הטקסט אומר מה שונה, ולמה?",
        "q3": "האם כל הבדל מוסבר?",
        "suggest": "תווית מוצעת: `revise-suggested`. ערכו את חלק ההוכחה בתיאור ה־PR; העריכה "
                   "מפעילה review חדש. זה לא חוסם אתכם.",
        "fine": "אין שינויים מוצעים.",
        "peer_head": "**עצות AI על ה־review הזה** (עצה בלבד)",
        "peer_thin": "ב־review הזה יש {n} הערות שקשורות לשורות קוד; review נחשב עם לפחות {m}. "
                     "הוסיפו הערות על השורות הספציפיות שאתם שואלים עליהן.",
        "skipped": "ה־AI לא קרא את ההוכחה: לא הוגדר `ANTHROPIC_API_KEY` ל־repo. המנטור יקרא את "
                   "ההוכחה בבדיקה השבועית.",
        "no_proof": "חלק ההוכחה ריק, אז לא היה ל־AI מה לקרוא.",
        "failed": "ה־AI לא קרא את ההוכחה הפעם ({why}). שום דבר לא חסום; המנטור יקרא את ההוכחה "
                  "בבדיקה השבועית.",
    },
}

ANSWER = {"en": {"yes": "yes", "no": "no", "unclear": "unclear"},
          "he": {"yes": "כן", "no": "לא", "unclear": "לא ברור"}}


# ------------------------------------------------------------------ request building (pure)

def sniff_image(data: bytes) -> str | None:
    if data.startswith(b"\x89PNG"):
        return "image/png"
    if data.startswith(b"\xff\xd8"):
        return "image/jpeg"
    if data[:6] in (b"GIF87a", b"GIF89a"):
        return "image/gif"
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    return None


def image_urls(text: str) -> list[str]:
    urls = re.findall(r"!\[[^\]]*\]\(([^)\s]+)", text or "")
    urls += re.findall(r"<img\s[^>]*src=[\"']([^\"']+)", text or "", re.I)
    urls += re.findall(r"(https://github\.com/user-attachments/assets/[\w\-]+)", text or "")
    out = []
    for u in urls:
        if u not in out:
            out.append(u)
    return out


def scrub(text: str, names: list[str]) -> str:
    """Remove names/logins/repo names and @mentions from free text before it leaves GitHub."""
    text = re.sub(r"<!--.*?-->", "", text or "", flags=re.S)
    text = re.sub(r"https?://\S+", "[link]", text)
    text = re.sub(r"@[\w\-]+", "@someone", text)
    for n in sorted({n for n in names if n and len(n) >= 2}, key=len, reverse=True):
        text = re.sub(r"(?<![\w-])" + re.escape(n) + r"(?![\w-])", "[name]", text, flags=re.I)
    return text.strip()


def rubric_text(chapter: Chapter, lang: str) -> str:
    rubric = tr(chapter.proof.get("rubric"), "en")
    keys = chapter.data.get("proofKeys") or []
    out = [f"Chapter: {chapter.id} ({chapter.title('en')})", "Rubric for this chapter:", rubric or
           "1. Does the graph show the right signals? 2. Does the text say what differs, and why "
           "(the cause, not just the symptom)? 3. Is any difference left unexplained?"]
    if keys:
        out.append("Log keys the graph should show: " + ", ".join(keys))
    return "\n".join(out)


def build_proof_request(chapter: Chapter, proof_text: str, images: list[tuple[str, bytes]],
                        lang: str) -> dict:
    system = [
        {"type": "text", "text": SYSTEM_PROOF.format(language=LANG_NAME.get(lang, "English"))},
        {"type": "text", "text": rubric_text(chapter, lang), "cache_control": {"type": "ephemeral"}},
    ]
    content: list[dict] = []
    for media, data in images[:MAX_IMAGES]:
        content.append({"type": "image", "source": {"type": "base64", "media_type": media,
                                                    "data": base64.b64encode(data).decode("ascii")}})
    content.append({"type": "text", "text": "The student's proof text:\n<proof>\n" + proof_text + "\n</proof>"})
    return {
        "model": MODEL, "max_tokens": 16000, "system": system,
        "output_config": {"effort": "medium", "format": {"type": "json_schema", "schema": PROOF_SCHEMA}},
        "messages": [{"role": "user", "content": content}],
    }


def build_peer_request(chapter: Chapter, review_text: str, comments: list[dict], lang: str) -> dict:
    checklist = "\n".join("- " + tr(i, "en") for i in chapter.data.get("reviewChecklist") or [])
    system = [
        {"type": "text", "text": SYSTEM_PEER.format(language=LANG_NAME.get(lang, "English"))},
        {"type": "text", "text": f"Chapter {chapter.id} review checklist:\n{checklist or '(none)'}",
         "cache_control": {"type": "ephemeral"}},
    ]
    lines = [f"Review summary:\n{review_text or '(empty)'}", "", "Line comments:"]
    for c in comments:
        lines.append(f"- {c.get('path')}:{c.get('line') or c.get('original_line')}: {c.get('body')}")
    return {
        "model": MODEL, "max_tokens": 8000, "system": system,
        "output_config": {"effort": "medium", "format": {"type": "json_schema", "schema": PEER_SCHEMA}},
        "messages": [{"role": "user", "content": "\n".join(lines)}],
    }


# ------------------------------------------------------------------ calling the API

CLAUDE_RETRY_STATUSES = (429, 500, 502, 503, 504, 529)
CLAUDE_RETRY_DELAYS_S = (2.0, 4.0, 8.0)


def call_claude(body: dict, api_key: str, transport: Callable | None = None,
                *, sleep: Callable[[float], None] = time.sleep) -> dict:
    transport = transport or urllib_transport
    headers = {"content-type": "application/json", "x-api-key": api_key,
               "anthropic-version": ANTHROPIC_VERSION, "user-agent": "courseauto"}
    payload = json.dumps(body).encode("utf-8")
    last_err: Exception | None = None
    for attempt in range(len(CLAUDE_RETRY_DELAYS_S) + 1):
        try:
            status, resp_headers, raw = transport("POST", API_URL, headers, payload)
        except (OSError, TimeoutError) as e:
            last_err = e
            if attempt < len(CLAUDE_RETRY_DELAYS_S):
                sleep(CLAUDE_RETRY_DELAYS_S[attempt])
                continue
            raise CourseError(f"Claude API network error: {e}") from e
        if status in CLAUDE_RETRY_STATUSES and attempt < len(CLAUDE_RETRY_DELAYS_S):
            delay = CLAUDE_RETRY_DELAYS_S[attempt]
            ra = (
                next((v for k, v in resp_headers.items() if str(k).lower() == "retry-after"), None)
                if isinstance(resp_headers, dict) else None
            )
            if ra is not None:
                try:
                    delay = min(max(float(ra), 0.5), 15.0)
                except ValueError:
                    pass
            sleep(delay)
            continue
        try:
            data = json.loads(raw.decode("utf-8"))
        except ValueError:
            raise CourseError(f"Claude API returned {status}, not JSON")
        if status >= 400:
            err = data.get("error") if isinstance(data, dict) else None
            raise CourseError(f"Claude API error {status}: {(err or {}).get('message') if isinstance(err, dict) else err}")
        return data
    raise CourseError(f"Claude API failed after retries: {last_err}")


def parse_answer(resp: dict) -> dict:
    if resp.get("stop_reason") == "refusal":
        raise CourseError("the model declined to review this proof")
    if resp.get("stop_reason") == "max_tokens":
        raise CourseError("the model's answer was cut off (max_tokens)")
    texts = [b.get("text", "") for b in resp.get("content", []) if b.get("type") == "text"]
    text = "".join(texts).strip()
    try:
        return json.loads(text)
    except ValueError:
        m = re.search(r"\{.*\}", text, re.S)
        if m:
            return json.loads(m.group(0))
        raise CourseError("could not parse the model's answer")


# ------------------------------------------------------------------ rendering (pure)

def render_proof_advice(ans: dict, lang: str) -> tuple[str, bool]:
    t = S.get(lang, S["en"])
    a = ANSWER.get(lang, ANSWER["en"])
    revise = bool(ans.get("revise")) or "no" in (ans.get("right_signals"), ans.get("explains_cause"),
                                                 ans.get("nothing_unexplained"))
    # the model read student-written text: its words are posted as data, never as markup that
    # could forge a course marker or ping someone
    lines = [MARKER_PROOF, t["head"], "", neutralize((ans.get("comment") or "").strip()), "",
             f"- {t['q1']} {a.get(ans.get('right_signals'), '?')}",
             f"- {t['q2']} {a.get(ans.get('explains_cause'), '?')}",
             f"- {t['q3']} {a.get(ans.get('nothing_unexplained'), '?')}", "",
             t["suggest"] if revise else t["fine"]]
    body = "\n".join(lines)
    if lang == "he":
        body = MARKER_PROOF + '\n<div dir="rtl">\n\n' + body.replace(MARKER_PROOF + "\n", "", 1) + "\n\n</div>"
    return body, revise


def line_comment_count(comments: list[dict]) -> int:
    return sum(1 for c in comments if (c.get("line") or c.get("original_line") or c.get("position")) is not None
               and (c.get("body") or "").strip())


def render_peer_advice(n_line: int, ans: dict | None, lang: str, reviewer: str, review_id: int | None = None) -> str:
    t = S.get(lang, S["en"])
    ok = n_line >= MIN_LINE_COMMENTS
    rid = f" review={int(review_id)}" if review_id is not None else ""
    lines = [f"{MARKER_PEER} reviewer={reviewer} lineComments={n_line} ok={'true' if ok else 'false'}{rid} -->",
             t["peer_head"], ""]
    if not ok:
        lines += [t["peer_thin"].format(n=n_line, m=MIN_LINE_COMMENTS), ""]
    if ans and ans.get("comment"):
        lines.append(neutralize(ans["comment"].strip()))
    body = "\n".join(lines)
    if lang == "he":
        body = body.replace(t["peer_head"], '<div dir="rtl">\n\n' + t["peer_head"], 1) + "\n\n</div>"
    return body


# ------------------------------------------------------------------ flows

def proof_flow(gh: GitHub, repo: str, pr: dict, chapter: Chapter, lang: str, api_key: str | None,
               names: list[str], transport: Callable | None = None, fetch: Callable | None = None,
               tag: str = "") -> str:
    """Returns a status string; posts the advice comment and label. ``tag`` (hidden markup) goes
    right after the marker: the course side records which proof text it reviewed."""
    t = S.get(lang, S["en"])
    proof = prchecks.section(pr.get("body") or "", "proof")
    if not api_key:
        append_step_summary(t["skipped"])
        print(t["skipped"])
        return "skipped"
    if not proof or not prchecks.proof_status(proof)[0]:
        gh.upsert_comment(repo, pr["number"], MARKER_PROOF, MARKER_PROOF + tag + "\n" + t["no_proof"])
        return "empty"
    fetch = fetch or (lambda u: download(u, os.environ.get("GITHUB_TOKEN")))
    images = []
    for u in [u for u in image_urls(proof) if is_attachment_url(u)][:MAX_IMAGES]:
        try:
            data = fetch(u)
        except CourseError as e:
            print(f"warning: {e}")
            continue
        media = sniff_image(data)
        if media and len(data) <= MAX_IMAGE_BYTES:
            images.append((media, data))
    body = build_proof_request(chapter, scrub(proof, names), images, lang)
    try:
        ans = parse_answer(call_claude(body, api_key, transport))
    except CourseError as e:   # advice only: an API problem must not fail the job or hide anything
        note = t["failed"].format(why=str(e)[:200])
        append_step_summary(note)
        print(f"warning: {note}")
        return "error"
    comment, revise = render_proof_advice(ans, lang)
    comment = comment.replace(MARKER_PROOF, MARKER_PROOF + tag, 1)
    gh.upsert_comment(repo, pr["number"], MARKER_PROOF, comment)
    if revise:
        gh.ensure_label(repo, LABEL_SUGGEST, "d93f0b", "AI suggests revising the proof (mentor decides)")
        gh.add_labels(repo, pr["number"], [LABEL_SUGGEST])
    return "revise" if revise else "ok"


def proof_section_changed(event: dict) -> bool:
    old = ((event.get("changes") or {}).get("body") or {}).get("from")
    if old is None:
        return False
    new = (event.get("pull_request") or {}).get("body") or ""
    return (prchecks.section(old, "proof") or "").strip() != (prchecks.section(new, "proof") or "").strip()


def should_review_proof(event: dict) -> bool:
    pr = event.get("pull_request") or {}
    if not pr.get("merged"):
        return False
    action = event.get("action")
    if action == "closed":
        return True
    if action == "edited":
        labels = {l.get("name") for l in pr.get("labels") or []}
        return bool(labels & {LABEL_REVISE, LABEL_SUGGEST}) and proof_section_changed(event)
    return False


def peer_flow(gh: GitHub, repo: str, pr: dict, review: dict, chapter: Chapter, lang: str,
              api_key: str | None, names: list[str], transport: Callable | None = None) -> str:
    reviewer = (review.get("user") or {}).get("login") or "?"
    if reviewer == (pr.get("user") or {}).get("login"):
        return "self"
    comments = gh.paginate(f"/repos/{repo}/pulls/{pr['number']}/reviews/{review['id']}/comments")
    n = line_comment_count(comments)
    ans = None
    if api_key:
        clean = [dict(path=c.get("path"), line=c.get("line") or c.get("original_line"),
                      body=scrub(c.get("body") or "", names)) for c in comments]
        try:
            ans = parse_answer(call_claude(build_peer_request(chapter, scrub(review.get("body") or "", names),
                                                              clean, lang), api_key, transport))
        except CourseError as e:   # the line-comment count still gets posted
            print(f"warning: AI advice on the review skipped: {e}")
    gh.comment(repo, pr["number"], render_peer_advice(n, ans, lang, reviewer, review.get("id")))
    return "ok" if n >= MIN_LINE_COMMENTS else "thin"


def _names(event: dict, roster: dict) -> list[str]:
    repo = event.get("repository") or {}
    names = [repo.get("full_name"), repo.get("name"), (repo.get("owner") or {}).get("login")]
    for k in ("pull_request", "review", "sender", "comment"):
        names.append(((event.get(k) or {}).get("user") or {}).get("login"))
    names.append((event.get("sender") or {}).get("login"))
    for s in roster.get("students") or []:
        names += [s.get("github"), s.get("name"), f"{s.get('github')}-robot"]
        names += (s.get("name") or "").split()
    return [n for n in names if n]


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.review")
    ap.add_argument("kind", choices=["proof", "peer"])
    ap.add_argument("--course-root", default=".course")
    ap.add_argument("--student-root", default=".")
    ap.add_argument("--event", default=None)
    args = ap.parse_args(argv)
    event = load_event(args.event)
    pr = event.get("pull_request") or {}
    repo = os.environ.get("GITHUB_REPOSITORY") or (event.get("repository") or {}).get("full_name")
    course = Course(args.course_root)
    cid = grade.detect_chapter(course, pr.get("body"), (pr.get("head") or {}).get("ref"),
                               grade.read_progress(args.student_root))
    chapter = course.chapter(cid)
    lang = load_course_yml(Path(args.student_root) / "course.yml")["language"]
    roster_path = Path(args.course_root) / "roster.yml"
    from .common import load_yaml
    roster = (load_yaml(roster_path) or {}) if roster_path.exists() else {}
    names = _names(event, roster)
    gh = GitHub.from_env("GITHUB_TOKEN")
    key = os.environ.get("ANTHROPIC_API_KEY") or None
    if args.kind == "proof":
        if not should_review_proof(event):
            print("no proof review needed for this event")
            return 0
        print("proof review:", proof_flow(gh, repo, pr, chapter, lang, key, names))
    else:
        if event.get("action") != "submitted" or not event.get("review"):
            print("not a submitted review")
            return 0
        reviewer = ((event["review"].get("user") or {}).get("login") or "").lower()
        students = {str(s.get("github")).lower() for s in roster.get("students") or []}
        known = reviewer in students or reviewer == str(roster.get("mentor") or "").lower() or (
            not students and (event["review"].get("author_association") or "").upper()
            in ("OWNER", "MEMBER", "COLLABORATOR"))
        if not known:   # public repos: a stranger's review gets no AI call (cost) and no comment
            print(f"review by {reviewer}, not a course student; no advice")
            return 0
        print("peer review:", peer_flow(gh, repo, pr, event["review"], chapter, lang, key, names))
    return 0


if __name__ == "__main__":
    run_cli(main)
