"""The "Robot run" issue form (plan 07 Milestones, plan 08 §9, plan 10 §4).

1. ``check``: parse the issue form, download the attached zip, pull the ``.wpilog`` out, read
   AdvantageKit's metadata and check: REAL mode (``RealMetadata/RuntimeType`` is a real
   robot runtime), ``GitSHA`` is a commit on ``main``, ``GitDirty`` says a clean build.
   Writes the log to ``--out`` and step outputs: ok, milestone, sha, log.
2. The workflow then runs the grader's robot mode on that commit:
   ``./gradlew -I <course>/gradle/course-init.gradle courseGrade -Pchapter=M1 -Pset=robot
   -Plog=<file> -Pout=<dir>``
3. ``report``: comment the metadata checks + behavior checks on the issue; on a full pass add
   the label ``on-robot:M1`` (the mentor page and chapter summary read it).

In the course, steps 1-2 run in the student repo with a read-only token (``check`` comments
nothing and writes ``--handoff``); step 3 is the course side (``courseauto.ops``): it repeats
``check_issue`` itself, takes only the behavior results from the run's artifact, and posts with
``post_result``. The ``report`` CLI stays for local runs.
"""

from __future__ import annotations

import argparse
import io
import os
import re
import zipfile
from pathlib import Path
from typing import Callable

from . import results as res_mod, wpilog
from .chapters import Course
from .checklist import SYMBOL, measured
from .common import (CourseError, code, load_course_yml, load_event, load_json, load_roster, may_act_for_student,
                     run_cli, set_output, tr, write_json)
from .gh import GitHub, download

MILESTONES = ("M1", "M2", "M3", "M4")
REAL_RUNTIMES = ("SYSTEMCORE", "kRoboRIO", "kRoboRIO2", "kSystemCore")  # 2027 enum name first; 2026 logs too
CLEAN_VALUES = ("0", "false", "all changes committed", "clean")
MARKER = "<!-- courseauto:robot-run -->"
SHA_RE = re.compile(r"^[0-9a-fA-F]{7,40}$")
LOG_URL_RE = re.compile(
    r"(https://github\.com/(?:user-attachments/files/\d+/[^\s)\]]+|[^/\s]+/[^/\s]+/files/\d+/[^\s)\]]+))")

S = {  # Hebrew = MACHINE DRAFT, NEEDS A HUMAN CHECK
    "en": {
        "head": "### Robot run: {m}",
        "meta": "**Log checks**",
        "real": "REAL mode (`RuntimeType` = {v})",
        "sha": "Code from a commit on `main` ({v})",
        "clean": "Clean build (`GitDirty` = {v})",
        "behavior": "**Behavior checks** (looser limits than sim)",
        "pass": "**On-robot mark earned:** {label}. Nice work.",
        "fail": "Not this time. Each ✗ above says what to look at; a new run can go in a new issue.",
        "missing": "missing",
        "no_log": "I couldn't find a zipped log in the issue. Drag the `.zip` with the `.wpilog` "
                  "into the \"Log\" box and edit the issue.",
        "no_ms": "Pick the milestone (M1–M4) in the form.",
        "bad_zip": "The attachment isn't a zip with a readable `.wpilog` inside.",
        "no_checks": "This milestone has no on-robot behavior checks yet, so there's nothing to award a "
                     "mark for. The mentor has the log.",
        "not_run": "The behavior checks didn't run (the grader produced no results for this log).",
    },
    "he": {
        "head": "### הרצה על הרובוט: {m}",
        "meta": "**בדיקות הלוג**",
        "real": "מצב REAL (`RuntimeType` = {v})",
        "sha": "קוד מקומיט ב־`main` ({v})",
        "clean": "בנייה נקייה (`GitDirty` = {v})",
        "behavior": "**בדיקות התנהגות** (גבולות רחבים יותר מבסימולציה)",
        "pass": "**התקבל סימון על הרובוט:** {label}. עבודה יפה.",
        "fail": "לא הפעם. כל ✗ למעלה אומר על מה להסתכל; אפשר להעלות הרצה חדשה ב־issue חדש.",
        "missing": "חסר",
        "no_log": "לא מצאתי לוג מכווץ ב־issue. גררו את קובץ ה־`.zip` עם ה־`.wpilog` לתיבת "
                  "\"Log\" וערכו את ה־issue.",
        "no_ms": "בחרו את אבן הדרך (M1–M4) בטופס.",
        "bad_zip": "הקובץ המצורף אינו zip עם `.wpilog` קריא בתוכו.",
        "no_checks": "לאבן הדרך הזו עוד אין בדיקות התנהגות על הרובוט, אז אין על מה לתת סימון. הלוג "
                     "אצל המנטור.",
        "not_run": "בדיקות ההתנהגות לא רצו (הבודק לא הפיק תוצאות ללוג הזה).",
    },
}


def parse_form(body: str) -> dict:
    """Issue-form body -> {milestone, log_url}. Robust to heading wording."""
    body = body or ""
    ms = None
    m = re.search(r"###\s*Milestone[^\n]*\n+\s*(M[1-4])\b", body, re.I)
    if m:
        ms = m.group(1).upper()
    else:
        m = re.search(r"\b(M[1-4])\b", body)
        ms = m.group(1) if m else None
    urls = LOG_URL_RE.findall(body)
    zips = [u for u in urls if u.lower().endswith(".zip")] or urls
    return {"milestone": ms, "log_url": zips[0] if zips else None}


def extract_wpilog(zip_bytes: bytes) -> tuple[str, bytes]:
    try:
        zf = zipfile.ZipFile(io.BytesIO(zip_bytes))
    except zipfile.BadZipFile:
        raise CourseError("bad zip")
    logs = [i for i in zf.infolist() if i.filename.lower().endswith(".wpilog") and not i.is_dir()]
    if not logs:
        raise CourseError("no .wpilog in zip")
    best = max(logs, key=lambda i: i.file_size)
    max_log = 500_000_000
    if best.file_size > max_log:
        raise CourseError("log too large")
    with zf.open(best) as f:
        data = f.read(max_log + 1)
    if len(data) > max_log:
        raise CourseError("log too large")
    return Path(best.filename).name, data


def metadata(log: wpilog.WpiLog) -> dict:
    """AdvantageKit metadata. Real-robot runs log under ``RealMetadata/``; replays under
    ``ReplayMetadata/`` (both with or without a leading slash)."""
    out = {"real": {}, "replay": {}}
    for name in log.entries:
        n = name.lstrip("/")
        for prefix, key in (("RealMetadata/", "real"), ("ReplayMetadata/", "replay")):
            if n.startswith(prefix):
                out[key][n[len(prefix):]] = log.last(name)
    return out


def check_metadata(meta: dict, sha_on_main: Callable[[str], bool]) -> list[dict]:
    """Three log checks; each {id, status, value}."""
    real = meta.get("real") or {}
    rt = real.get("RuntimeType")
    sha = real.get("GitSHA")
    dirty = real.get("GitDirty")
    checks = [{"id": "real", "status": "pass" if rt in REAL_RUNTIMES else "fail", "value": rt}]
    on_main = bool(sha) and bool(SHA_RE.match(str(sha))) and sha_on_main(str(sha))
    checks.append({"id": "sha", "status": "pass" if on_main else "fail", "value": sha})
    clean = dirty is not None and str(dirty).strip().lower() in CLEAN_VALUES
    checks.append({"id": "clean", "status": "pass" if clean else "fail", "value": dirty})
    return checks


def sha_on_main_api(gh: GitHub, repo: str) -> Callable[[str], bool]:
    def f(sha: str) -> bool:
        r = gh.request("GET", f"/repos/{repo}/compare/{sha}...main", ok=(404, 422))
        return isinstance(r, dict) and r.get("status") in ("ahead", "identical")
    return f


def render(milestone: str, meta_checks: list[dict], behavior: dict | None, lang: str,
           course: Course | None = None) -> tuple[str, bool]:
    t = S.get(lang, S["en"])
    out = [MARKER, t["head"].format(m=milestone), "", t["meta"]]
    for c in meta_checks:
        v = code(c["value"]) if c.get("value") not in (None, "") else t["missing"]
        if c["id"] == "sha" and c.get("value"):
            v = code(str(c["value"])[:10])
        out.append(f"- {SYMBOL[c['status']]} " + t[c["id"]].format(v=v))
    ok = all(c["status"] == "pass" for c in meta_checks)
    if behavior is not None:
        out += ["", t["behavior"]]
        chapter = course.chapter(milestone) if course else None
        if not (behavior.get("build") or {}).get("ok", True):
            ok = False
            out.append("- ✗ build: " + code((behavior["build"].get("message") or "")[:200]))
        elif not behavior.get("checks"):
            ok = False      # zero behavior checks is not a pass: never award the mark blind
            out.append("- – " + t["no_checks"])
        for c in behavior.get("checks", []):
            meta = chapter.check(c["id"]) if chapter else None
            title = tr((meta or {}).get("title"), lang) or c["id"]
            m = measured(c, lang)
            out.append(f"- {SYMBOL.get(c.get('status'), '?')} {title}" + (f" — {m}" if m else ""))
            if c.get("status") in res_mod.BAD:
                ok = False
    elif ok:
        ok = False  # metadata fine but no behavior results: never award the mark blind
        out += ["", t["not_run"]]
    out += ["", t["pass"].format(label=code(f"on-robot:{milestone}")) if ok else t["fail"]]
    body = "\n".join(out)
    if lang == "he":
        body = MARKER + '\n<div dir="rtl">\n\n' + body.replace(MARKER + "\n", "", 1) + "\n\n</div>"
    return body, ok


# ------------------------------------------------------------------ CLI

def check_issue(gh: GitHub, repo: str, issue: dict, roster: dict, out: Path,
                token: str | None = None) -> dict:
    """Parse the form, download the log, check its metadata. Posts nothing; returns a verdict:
    ``status`` ignored (not the student's issue) | no_ms | no_log | bad_zip | checked, and for
    ``checked``: milestone, checks, ok, sha (a validated commit id or ""), log (the saved file).
    Both sides call it: the student repo's runner (to know what to grade) and the course side
    (which repeats it itself rather than trusting the runner's answer)."""
    form = parse_form(issue.get("body") or "")
    author = (issue.get("user") or {}).get("login")
    if not may_act_for_student(author, repo, roster, association=issue.get("author_association")):
        # public repo: anyone can open an issue with the form; only the student's runs count
        print(f"robot run issue by {author}, not this repo's student or the mentor; ignored")
        return {"status": "ignored"}
    if form["milestone"] not in MILESTONES:
        return {"status": "no_ms"}
    if not form["log_url"]:
        return {"status": "no_log"}
    try:
        name, data = extract_wpilog(download(form["log_url"], token))
        meta = metadata(wpilog.read_bytes(data))
    except (CourseError, wpilog.WpilogError, zipfile.BadZipFile, EOFError, OSError) as e:
        # a corrupt or truncated upload gets the "not a readable log" answer, not a crashed job
        print(f"log not usable: {e}")
        return {"status": "bad_zip", "milestone": form["milestone"]}
    out = Path(out)
    out.mkdir(parents=True, exist_ok=True)
    log_path = out / "robot.wpilog"
    log_path.write_bytes(data)
    checks = check_metadata(meta, sha_on_main_api(gh, repo))
    sha = str((meta.get("real") or {}).get("GitSHA") or "")
    return {"status": "checked", "milestone": form["milestone"], "checks": checks, "meta": meta,
            "ok": all(c["status"] == "pass" for c in checks),
            "sha": sha if SHA_RE.match(sha) else "",     # log content: never let it shape anything else
            "log": str(log_path)}


def post_result(gh: GitHub, repo: str, number: int, verdict: dict, behavior: dict | None, lang: str,
                course: Course | None = None) -> bool:
    """The issue comment (and the ``on-robot:<M>`` label on a full pass). Returns the pass."""
    t = S.get(lang, S["en"])
    status = verdict.get("status")
    if status == "ignored":
        return False
    if status in ("no_ms", "no_log", "bad_zip"):
        gh.upsert_comment(repo, number, MARKER, MARKER + "\n" + t[status])
        return False
    body, ok = render(verdict["milestone"], verdict["checks"], behavior if verdict.get("ok") else None, lang, course)
    gh.upsert_comment(repo, number, MARKER, body)
    if ok:
        label = f"on-robot:{verdict['milestone']}"
        gh.ensure_label(repo, label, "0e8a16", "milestone run on the real robot")
        gh.add_labels(repo, number, [label])
    return ok


def cmd_check(args) -> int:
    """The student repo's runner (read-only token): decide whether to run the robot-mode grader.
    It comments nothing; the course side posts the verdict."""
    event = load_event(args.event)
    issue = event.get("issue") or {}
    repo = os.environ.get("GITHUB_REPOSITORY")
    gh = GitHub.from_env("GITHUB_TOKEN")
    set_output("ok", "false")
    verdict = check_issue(gh, repo, issue, load_roster(args.course_root), Path(args.out),
                          os.environ.get("GITHUB_TOKEN"))
    handoff = {"v": 1, "issue": issue.get("number"), "status": verdict["status"],
               "milestone": verdict.get("milestone"), "sha": verdict.get("sha", ""), "ok": bool(verdict.get("ok"))}
    if args.handoff:
        write_json(args.handoff, handoff)
    if verdict["status"] != "checked":
        return 0
    write_json(Path(args.out) / "meta-checks.json", {"milestone": verdict["milestone"], "checks": verdict["checks"],
                                                     "meta": verdict["meta"]})
    set_output("milestone", verdict["milestone"])
    set_output("sha", verdict["sha"])
    set_output("log", verdict["log"])
    set_output("ok", "true" if verdict["ok"] else "false")
    return 0


def cmd_report(args) -> int:
    event = load_event(args.event)
    issue = event.get("issue") or {}
    repo = os.environ.get("GITHUB_REPOSITORY")
    lang = load_course_yml(Path(args.student_root) / "course.yml")["language"]
    gh = GitHub.from_env("GITHUB_TOKEN")
    mc = load_json(Path(args.out) / "meta-checks.json")
    behavior = None
    rp = Path(args.results) / "results.json" if args.results else None
    if rp and rp.exists():
        behavior = res_mod.load(rp)
    body, ok = render(mc["milestone"], mc["checks"], behavior, lang, Course(args.course_root))
    gh.upsert_comment(repo, issue["number"], MARKER, body)
    if ok:
        label = f"on-robot:{mc['milestone']}"
        gh.ensure_label(repo, label, "0e8a16", "milestone run on the real robot")
        gh.add_labels(repo, issue["number"], [label])
    return 0


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.robot_run")
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name in ("check", "report"):
        p = sub.add_parser(name)
        p.add_argument("--course-root", default=".course")
        p.add_argument("--student-root", default=".")
        p.add_argument("--event", default=None)
        p.add_argument("--out", default="build/robot-run")
        if name == "report":
            p.add_argument("--results", default=None, help="grader output dir (robot set)")
        else:
            p.add_argument("--handoff", default=None, help="write the verdict as JSON (for the course side)")
    args = ap.parse_args(argv)
    return cmd_check(args) if args.cmd == "check" else cmd_report(args)


if __name__ == "__main__":
    run_cli(main)
