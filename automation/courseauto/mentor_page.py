"""The mentor page (plan 00 §5, plan 12 §6) and the weekly summary issue.

Reads ``roster.yml`` and every student repo (PRs, checklist state markers, labels, progress
file) through :class:`RepoReader` (tests fake it), then writes one static HTML page:

- the table: student (links to the repo), chapter, days on it, pushes / ✗, hints, flags, on robot;
- ⚠ rules: days on chapter > 2× the estimate, no push in 7 days, hint 3 reached, many ✗ pushes
  in a row (``STREAK_WARN``);
- below it: the week's queue (proofs to check, revise suggestions, similarity flags, "grader
  unsure" alerts) and whose milestone check-in is due;
- how far ahead the build is (which chapters exist vs the furthest student).

CLI (mentor-page.yml)::

    python -m courseauto.mentor_page --course-root . --out site/mentor/index.html [--weekly]

The page is published under ``/mentor/`` on the Pages site (see README: Publishing). That site
and the course repo's issues are PUBLIC (the org's repos are public), so similarity flags (plan 10
§2: "no message to the students") never name students there: the page and the weekly issue show
only how many pairs were flagged per chapter. The names go to a weekly issue in a private repo,
``MENTOR_PRIVATE_REPO`` (``--private-repo``), when one is configured.
"""

from __future__ import annotations

import argparse
import datetime as dt
import html
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from . import grade, prchecks, similarity, state as st
from .chapters import Course
from .common import app_login, iso, load_yaml, load_yaml_text, parse_time, run_cli, utcnow, write_text
from .gh import GitHub, GitHubError

HOURS_PER_WEEK = 4.0     # plan 13: about 4 h of work per student per week
DAYS_FACTOR = 2.0        # ⚠ when days on a chapter > 2× its estimate
INACTIVE_DAYS = 7
STREAK_WARN = 4          # ⚠ when this many ✗ pushes in a row
NEED_HELP = "need help"
UNSURE_LABEL = grade.UNSURE_LABEL


class RepoReader:
    """Every GitHub read the mentor page does, in one place (tests replace it with a fake)."""

    def __init__(self, gh: GitHub):
        self.gh = gh

    def prs(self, repo: str) -> list[dict]:
        return self.gh.paginate(f"/repos/{repo}/pulls", {"state": "all"}, limit=300)

    def checklist_state(self, repo: str, number: int) -> dict | None:
        c = self.gh.find_comment(repo, number, st.CHECKLIST_MARKER)
        return st.decode(c.get("body")) if c else None

    def progress(self, repo: str) -> dict:
        raw = self.gh.get_file(repo, grade.PROGRESS_FILE, "main")
        return (load_yaml_text(raw.decode("utf-8")) or {}) if raw else {}

    def robot_labels(self, repo: str) -> list[str]:
        out = []
        for i in self.gh.paginate(f"/repos/{repo}/issues", {"state": "all"}, limit=300):
            for l in i.get("labels") or []:
                n = l.get("name") if isinstance(l, dict) else l
                if n and n.startswith("on-robot:") and n not in out:
                    out.append(n)
        return out

    def diff(self, repo: str, number: int) -> str:
        raw = self.gh.request("GET", f"/repos/{repo}/pulls/{number}", accept="application/vnd.github.diff", raw=True)
        return raw.decode("utf-8", "replace")

    def open_issues(self, repo: str, label: str) -> list[dict]:
        return self.gh.paginate(f"/repos/{repo}/issues", {"state": "open", "labels": label}, limit=100)


@dataclass
class Row:
    github: str
    name: str
    repo: str
    chapter: str | None = None
    chapter_title: str = ""
    days_on: float | None = None
    days_since_push: float | None = None
    pushes: int = 0
    bad: int = 0
    streak: int = 0
    hint_max: int = 0
    hints_used: int = 0
    flags: list[str] = field(default_factory=list)
    on_robot: list[str] = field(default_factory=list)
    warn: dict = field(default_factory=dict)
    pr_url: str | None = None
    merged: list[str] = field(default_factory=list)


def warnings(days_on: float | None, hours: float, days_since_push: float | None, hint_max: int,
             streak: int) -> dict:
    est_days = hours * 7.0 / HOURS_PER_WEEK if hours else None
    return {
        "days": bool(days_on is not None and est_days and days_on > DAYS_FACTOR * est_days),
        "inactive": bool(days_since_push is not None and days_since_push >= INACTIVE_DAYS),
        "hint3": hint_max >= 3,
        "streak": streak >= STREAK_WARN,
    }


def pr_chapter(course: Course, pr: dict, state: dict | None = None) -> str | None:
    cid = prchecks.chapter_from_body(pr.get("body"))
    if cid and course.has(cid):
        return cid
    if state and state.get("chapter"):
        return state["chapter"]
    for pat, fn in grade._BRANCH_PATTERNS:
        m = pat.search((pr.get("head") or {}).get("ref") or "")
        if m and course.has(fn(m)):
            return fn(m)
    return None


def _days(a: dt.datetime | None, b: dt.datetime) -> float | None:
    return None if a is None else max(0.0, (b - a).total_seconds() / 86400.0)


def collect(reader: RepoReader, roster: dict, course: Course, now: dt.datetime,
            *, include_similarity: bool = True) -> tuple[list[Row], dict]:
    org = roster.get("org") or "COURSE_ORG"
    rows: list[Row] = []
    queue: dict[str, list] = {"proofs": [], "revise": [], "similar": [], "unsure": [], "checkins": [],
                              "needHelp": []}
    merged_by_chapter: dict[str, dict[str, tuple[str, int]]] = {}
    week_ago = now - dt.timedelta(days=7)
    for s in roster.get("students") or []:
        repo = f"{org}/{s['github']}-robot"
        row = Row(github=s["github"], name=s.get("name") or s["github"], repo=repo)
        try:
            prs = reader.prs(repo)
            progress = reader.progress(repo)
        except GitHubError as e:
            print(f"warning: skipping {repo} ({e})")
            row.flags.append("repo unreachable")
            rows.append(row)
            continue
        merged = [str(x) for x in progress.get("merged") or []]
        unlocked = [str(x) for x in progress.get("unlocked") or [course.first()]]
        chap_of: dict[int, str | None] = {}
        merge_time: dict[str, dt.datetime] = {}
        for pr in prs:
            cid = pr_chapter(course, pr)
            chap_of[pr["number"]] = cid
            if pr.get("merged_at") and cid:
                merge_time[cid] = parse_time(pr["merged_at"])
                if cid not in merged:
                    merged.append(cid)
                merged_by_chapter.setdefault(cid, {})[s["github"]] = (repo, pr["number"])
                if parse_time(pr["merged_at"]) >= week_ago:
                    queue["proofs"].append({"student": row.name, "chapter": cid, "url": pr.get("html_url"),
                                            "milestone": course.has(cid) and course.entry(cid).get("milestone", False)})
            labels = {(l.get("name") if isinstance(l, dict) else l) for l in pr.get("labels") or []}
            if "revise" in labels and cid:
                row.flags.append(f"revise ({cid})")
            if "revise-suggested" in labels and cid:
                row.flags.append(f"revise? ({cid})")
                queue["revise"].append({"student": row.name, "chapter": cid, "url": pr.get("html_url")})
            if NEED_HELP in labels and pr.get("state") == "open":
                row.flags.append(NEED_HELP)
                queue["needHelp"].append({"student": row.name, "chapter": cid, "url": pr.get("html_url")})
        row.merged = merged
        current = next((c for c in course.core_ids() if c in unlocked and c not in merged), None)
        if current is None:
            current = next((c for c in course.core_ids() if c not in merged), None)
        row.chapter = current
        if current:
            row.chapter_title = course.chapter(current).title("en")
            open_prs = [p for p in prs if p.get("state") == "open" and chap_of.get(p["number"]) == current]
            state = None
            if open_prs:
                pr = max(open_prs, key=lambda p: p.get("created_at") or "")
                row.pr_url = pr.get("html_url")
                state = reader.checklist_state(repo, pr["number"])
            if state:
                row.pushes, row.bad, row.streak = st.pushes(state), st.bad_pushes(state), st.fail_streak(state)
                row.hint_max = st.max_hint_level(state)
                row.hints_used = len(state.get("hintLog") or [])
            after = (course.entry(current).get("unlock") or {}).get("after")
            start = merge_time.get(str(after)) if after else None
            if start is None:
                start = parse_time(str(s.get("started"))) if s.get("started") else None
            row.days_on = _days(start, now)
            last_push = parse_time((state or {}).get("lastPushAt"))
            candidates = [t for t in [last_push, *merge_time.values()] if t]
            if not candidates and s.get("started"):
                candidates = [parse_time(str(s["started"]))]
            row.days_since_push = _days(max(candidates), now) if candidates else None
            row.warn = warnings(row.days_on, course.chapter(current).hours, row.days_since_push,
                                row.hint_max, row.streak)
        row.on_robot = sorted(l.split(":", 1)[1] for l in reader.robot_labels(repo))
        done_checkins = {str(x) for x in s.get("checkins") or []}
        for m in merged:
            if course.has(m) and course.entry(m).get("milestone") and m not in done_checkins:
                queue["checkins"].append({"student": row.name, "milestone": m})
        rows.append(row)

    # similarity per chapter (merged diffs only; skipped on routine refreshes when include_similarity=False)
    for cid, by_student in (merged_by_chapter.items() if include_similarity else ()):
        if len(by_student) < 2:
            continue
        diffs = {}
        for student, (repo, number) in by_student.items():
            try:
                diffs[student] = reader.diff(repo, number)
            except Exception as e:  # one unreadable diff shouldn't kill the page
                print(f"warning: diff {repo}#{number}: {e}")
        for f in similarity.compare(diffs):
            queue["similar"].append(dict(f, chapter=cid))
    course_repo = f"{org}/{roster.get('courseRepo') or 'COURSE_REPO'}"
    try:
        queue["unsure"] = [{"title": i.get("title"), "url": i.get("html_url")}
                           for i in reader.open_issues(course_repo, UNSURE_LABEL)]
    except Exception as e:
        print(f"warning: unsure alerts: {e}")
    return rows, queue


def build_status(course: Course, rows: list[Row]) -> dict:
    existing = course.existing()
    core = course.core_ids()
    built_through = None
    for cid in core:
        if cid in existing:
            built_through = cid
        else:
            break
    positions = [core.index(r.chapter) for r in rows if r.chapter in core]
    furthest = core[max(positions)] if positions else None
    ahead = None
    if furthest is not None:
        bt = core.index(built_through) if built_through else -1
        ahead = bt - core.index(furthest)
    return {"existing": existing, "builtThrough": built_through, "furthest": furthest, "ahead": ahead,
            "total": len(core), "builtCount": len([c for c in core if c in existing])}


# ------------------------------------------------------------------ rendering

def _e(x: Any) -> str:
    return html.escape(str(x)) if x is not None else ""


def _cell(text: str, warn: bool) -> str:
    return f'<td class="warn">{text} ⚠</td>' if warn else f"<td>{text}</td>"


def similarity_summary(similar: list[dict]) -> list[str]:
    """Flag counts per chapter, without names (safe for public pages)."""
    by: dict[str, int] = {}
    for f in similar:
        by[str(f["chapter"])] = by.get(str(f["chapter"]), 0) + 1
    return [f"{cid}: {n} pair(s) flagged" for cid, n in by.items()]


PRIVATE_NOTE = {True: "Who: see this week's private similarity issue.",
                False: "This page is public, so names aren't shown. Set the MENTOR_PRIVATE_REPO repository variable "
                       "(a private repo) to get them in a weekly private issue."}


def render_html(rows: list[Row], queue: dict, build: dict, now: dt.datetime, private: bool = False) -> str:
    out = ["<!DOCTYPE html>", '<html lang="en"><head><meta charset="utf-8">',
           '<meta name="viewport" content="width=device-width, initial-scale=1">',
           "<title>Course: mentor page</title>",
           "<style>body{font-family:system-ui,sans-serif;margin:2rem;max-width:72rem}"
           "table{border-collapse:collapse;width:100%}th,td{border-bottom:1px solid #ddd;padding:.4rem .6rem;"
           "text-align:left;vertical-align:top}th{background:#f6f6f6}td.warn{font-weight:bold;color:#a40}"
           "small{color:#666}h2{margin-top:2rem}</style></head><body>",
           "<h1>Mentor page</h1>", f"<p><small>Updated {_e(iso(now))} (hourly).</small></p>",
           "<table><thead><tr><th>Student</th><th>Chapter</th><th>Days on it</th><th>Pushes / ✗</th>"
           "<th>Hints</th><th>Flags</th><th>On robot</th></tr></thead><tbody>"]
    for r in rows:
        w = r.warn or {}
        days = "—" if r.days_on is None else f"{r.days_on:.0f}"
        if w.get("inactive") and r.days_since_push is not None:
            days += f", inactive {r.days_since_push:.0f}"
        chap = f"{_e(r.chapter)} {_e(r.chapter_title)}" if r.chapter else "done"
        if r.pr_url:
            chap = f'<a href="{_e(r.pr_url)}">{chap}</a>'
        out.append("<tr>"
                   f'<td><a href="https://github.com/{_e(r.repo)}">{_e(r.name)}</a></td>'
                   f"<td>{chap}</td>"
                   + _cell(_e(days), bool(w.get("days") or w.get("inactive")))
                   + _cell(f"{r.pushes} / {r.bad}", bool(w.get("streak")))
                   + _cell(str(r.hint_max), bool(w.get("hint3")))
                   + f"<td>{_e(', '.join(r.flags) or '—')}</td>"
                   f"<td>{_e(' '.join(m + ' ✓' for m in r.on_robot) or '—')}</td></tr>")
    out.append("</tbody></table>")
    out.append("<p><small>⚠: days on a chapter over 2× its estimate (at 4 h/week), no push in 7 days, "
               f"hint 3 reached, or {STREAK_WARN}+ ✗ pushes in a row.</small></p>")

    def section(title: str, items: list[str]) -> None:
        out.append(f"<h2>{_e(title)}</h2>")
        out.append("<ul>" + "".join(f"<li>{i}</li>" for i in items) + "</ul>" if items else "<p>—</p>")

    section("This week's queue: proofs to check",
            [f'{_e(p["student"])}: <a href="{_e(p["url"])}">{_e(p["chapter"])}</a>'
             + (" <b>(milestone: read closely)</b>" if p.get("milestone") else "") for p in queue["proofs"]])
    section("Revise suggestions (AI)", [f'{_e(p["student"])}: <a href="{_e(p["url"])}">{_e(p["chapter"])}</a>'
                                         for p in queue["revise"]])
    section("Need help", [f'{_e(p["student"])}: <a href="{_e(p["url"])}">{_e(p["chapter"])}</a>'
                          for p in queue["needHelp"]])
    section("Similarity flags (worth a look, never shown to students)",
            [_e(x) for x in similarity_summary(queue["similar"])]
            + ([_e(PRIVATE_NOTE[private])] if queue["similar"] else []))
    section("Grader unsure alerts", [f'<a href="{_e(i["url"])}">{_e(i["title"])}</a>' for i in queue["unsure"]])
    section("Check-ins due", [f'{_e(c["student"])}: {_e(c["milestone"])}' for c in queue["checkins"]])
    out.append("<h2>How far ahead the build is</h2>")
    ahead = build.get("ahead")
    out.append(f"<p>Chapters built: {build['builtCount']} of {build['total']} "
               f"(in order through {_e(build.get('builtThrough') or 'none')}). "
               f"Furthest student: {_e(build.get('furthest') or '—')}. "
               + (f"The build is <b>{ahead}</b> chapter(s) ahead." if ahead is not None and ahead >= 0 else
                  f"<b>A student is {-ahead} chapter(s) past the build.</b>" if ahead is not None else "")
               + "</p>")
    out.append("</body></html>")
    return "\n".join(out) + "\n"


def render_weekly(rows: list[Row], queue: dict, build: dict, now: dt.datetime, page_url: str | None,
                  private: bool = False) -> str:
    lines = [f"Course summary for the week ending {now.date().isoformat()}.", ""]
    if page_url:
        lines += [f"Mentor page: {page_url}", ""]
    lines += ["| Student | Chapter | Days on it | Pushes / ✗ | Hints | Flags | On robot |",
              "|---|---|---|---|---|---|---|"]
    for r in rows:
        w = r.warn or {}
        d = "—" if r.days_on is None else f"{r.days_on:.0f}"
        lines.append(f"| {r.name} | {r.chapter or 'done'} | {d}{' ⚠' if w.get('days') or w.get('inactive') else ''}"
                     f" | {r.pushes} / {r.bad}{' ⚠' if w.get('streak') else ''} | {r.hint_max}"
                     f"{' ⚠' if w.get('hint3') else ''} | {', '.join(r.flags) or '—'} | "
                     f"{' '.join(m + ' ✓' for m in r.on_robot) or '—'} |")
    lines += ["", "**Queue**", ""]
    lines += [f"- [ ] proof {p['chapter']} ({p['student']}): {p['url']}" for p in queue["proofs"]]
    lines += [f"- [ ] revise? {p['chapter']} ({p['student']}): {p['url']}" for p in queue["revise"]]
    lines += [f"- [ ] need help {p['chapter']} ({p['student']}): {p['url']}" for p in queue["needHelp"]]
    lines += [f"- [ ] similar {x}" for x in similarity_summary(queue["similar"])]
    if queue["similar"]:
        lines.append(f"  ({PRIVATE_NOTE[private]})")
    lines += [f"- [ ] grader unsure: {i['url']}" for i in queue["unsure"]]
    lines += [f"- [ ] check-in {c['milestone']}: {c['student']}" for c in queue["checkins"]]
    if build.get("ahead") is not None:
        lines += ["", f"Build: {build['builtCount']}/{build['total']} chapters; {build['ahead']} ahead of the furthest student."]
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.mentor_page")
    ap.add_argument("--course-root", default=".")
    ap.add_argument("--out", default="site/mentor/index.html")
    ap.add_argument("--weekly", action="store_true", help="also open the weekly summary issue")
    ap.add_argument("--no-similarity", action="store_true",
                    help="skip cross-student diff fetching (saves GitHub API quota on routine refreshes)")
    ap.add_argument("--page-url", default=os.environ.get("MENTOR_PAGE_URL"))
    ap.add_argument("--private-repo", default=os.environ.get("MENTOR_PRIVATE_REPO") or None,
                    help="owner/name of a PRIVATE repo for the weekly similarity issue (names)")
    args = ap.parse_args(argv)
    course = Course(args.course_root)
    roster = load_yaml(Path(args.course_root) / "roster.yml") or {}
    gh = GitHub.from_env("COURSE_APP_TOKEN", "GITHUB_TOKEN")
    gh.comment_author = gh.comment_author or app_login(roster)   # only the course's own checklist counts
    now = utcnow()
    rows, queue = collect(RepoReader(gh), roster, course, now,
                          include_similarity=not args.no_similarity or args.weekly)
    build = build_status(course, rows)
    private = bool(args.private_repo)
    write_text(args.out, render_html(rows, queue, build, now, private))
    print(f"wrote {args.out} ({len(rows)} students)")
    if args.weekly:
        repo = os.environ.get("GITHUB_REPOSITORY") or f"{roster.get('org')}/{roster.get('courseRepo')}"
        mentor = roster.get("mentor")
        body = (f"@{mentor}\n\n" if mentor else "") + render_weekly(rows, queue, build, now, args.page_url, private)
        gh.ensure_label(repo, "weekly-summary", "1d76db", "weekly course summary")
        gh.post(f"/repos/{repo}/issues", {"title": f"Week of {now.date().isoformat()}: course summary",
                                          "body": body, "labels": ["weekly-summary"]})
        if private and queue["similar"]:
            pairs = "\n".join(f"- [ ] {f['chapter']}: {f['a']} / {f['b']} ({f['score']:.2f})" for f in queue["similar"])
            gh.post(f"/repos/{args.private_repo}/issues", {
                "title": f"Week of {now.date().isoformat()}: similarity flags",
                "body": (f"@{mentor}\n\n" if mentor else "") + "Worth a look, never an accusation (plan 10 §2). "
                        "Students never see this.\n\n" + pairs + "\n"})
    return 0


if __name__ == "__main__":
    run_cli(main)
