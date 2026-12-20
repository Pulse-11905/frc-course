"""Add a student: roster entry + ``<org>/<student>-robot`` from the template, with access and rules.

    python -m courseauto.setup_student --course-root . --github noa-k --name "Noa K" \
        --language he [--pro] [--dry-run]

Steps (each is one REST call or a few; ``--dry-run`` prints them and touches nothing, not even
roster.yml):
1. append the student to ``roster.yml`` (text append, so the file's comments survive);
2. ``POST /repos/{org}/{template}/generate`` -> ``{org}/{github}-robot`` (public);
3. repo settings: merge commits only, delete branches on merge, issues on;
4. access: the student gets write; the student team (all teammates) gets read; the student
   joins that team;
5. branch ruleset on the default branch: PR required, required status check ``course / grade``
   **from the course App only** (``integration_id``: a check with that name from anything else,
   e.g. a student's own workflow token, doesn't count), merge method ``merge`` only, no
   force-push/deletion; the course App may bypass (it commits the materials to ``main``);
6. one commit (Git Data API) writing ``course.yml`` (name, language, pro) and replacing the
   ``COURSE_ORG/COURSE_REPO`` placeholders in the 4 caller workflows, and the progress file
   recording every course file on main as delivered (``courseauto.updates``' delivery record);
7. labels: need help, revise, revise-suggested, robot-run, on-robot:M1..M4.

Runs on the mentor's machine, never in a workflow: needs COURSE_ADMIN_TOKEN (the mentor's own
token, e.g. ``gh auth token``: admin on the org's repos, the ``workflow`` scope because it edits
workflow files, and team membership rights). No org secret holds such a token.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import re
import time
from pathlib import Path

from .chapters import Course
from .common import CourseError, dump_yaml, norm_lang, run_cli
from .gh import GitHub

# posted by the course App (courseauto.ops) on the PR head, never by a student-repo workflow
REQUIRED_CHECK = "course / grade"
CALLER_WORKFLOWS = [".github/workflows/grade.yml", ".github/workflows/next-chapter.yml",
                    ".github/workflows/robot-run.yml", ".github/workflows/hint.yml"]
LABELS = [("need help", "d73a4a", "puts this PR in the mentor's queue"),
          ("revise", "e99695", "mentor: please revise the proof (never blocks)"),
          ("revise-suggested", "d93f0b", "AI suggests revising the proof (mentor decides)"),
          ("robot-run", "5319e7", "a milestone log from the real robot"),
          *[(f"on-robot:M{i}", "0e8a16", "milestone run on the real robot") for i in range(1, 5)]]
GITHUB_LOGIN = re.compile(r"^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$")


def roster_entry(github: str, name: str, language: str, pro: bool, started: str) -> str:
    entry = [{"github": github, "name": name, "language": language, "pro": pro, "started": started,
              "checkins": []}]
    text = dump_yaml(entry)
    return "".join("  " + l + "\n" for l in text.splitlines())


def add_to_roster_text(text: str, github: str, name: str, language: str, pro: bool, started: str) -> str:
    data = load_yaml_text_safe(text)
    for s in data.get("students") or []:
        if str(s.get("github")).lower() == github.lower():
            raise CourseError(f"{github} is already in roster.yml")
    if not re.search(r"^students:\s*(\[\])?\s*$", text, re.M):
        raise CourseError("roster.yml needs a top-level 'students:' list")
    text = re.sub(r"^students:\s*\[\]\s*$", "students:", text, flags=re.M)
    if not text.endswith("\n"):
        text += "\n"
    # append at the end: 'students:' is the last key by convention (checked below)
    new = text + roster_entry(github, name, language, pro, started)
    check = load_yaml_text_safe(new)
    if not any(s.get("github") == github for s in check.get("students") or []):
        raise CourseError("'students:' must be the last key in roster.yml to append safely")
    return new


def load_yaml_text_safe(text: str) -> dict:
    import yaml
    return yaml.safe_load(text) or {}


def course_yml(name: str, language: str, pro: bool) -> str:
    return (
        "# Your course settings. The grader reads this file.\n"
        f"name: {json.dumps(name, ensure_ascii=False)}   # shown on the mentor page\n"
        f"language: {language}          # en | he: the language of the grader's comments and hints\n"
        f"pro: {'true' if pro else 'false'}             # true unlocks the optional Phoenix Pro chapter after 1.4\n"
    )


def ruleset_body(app_id: int | None) -> dict:
    """The main-branch ruleset. ``app_id``: the course App, which alone may report the required
    check and may bypass the PR rule (materials commits)."""
    check: dict = {"context": REQUIRED_CHECK}
    if app_id:
        check["integration_id"] = int(app_id)
    body = {
        "name": "course-main",
        "target": "branch",
        "enforcement": "active",
        "conditions": {"ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []}},
        "rules": [
            {"type": "deletion"},
            {"type": "non_fast_forward"},
            {"type": "pull_request", "parameters": {
                "required_approving_review_count": 0, "dismiss_stale_reviews_on_push": False,
                "require_code_owner_review": False, "require_last_push_approval": False,
                "required_review_thread_resolution": False, "allowed_merge_methods": ["merge"]}},
            {"type": "required_status_checks", "parameters": {
                "strict_required_status_checks_policy": False,
                "required_status_checks": [check]}},
        ],
        # org owners (the mentor: `materials deliver`, fixing a repo by hand); never students
        "bypass_actors": [{"actor_id": 1, "actor_type": "OrganizationAdmin", "bypass_mode": "always"}],
    }
    if app_id:
        body["bypass_actors"].append({"actor_id": int(app_id), "actor_type": "Integration", "bypass_mode": "always"})
    return body


def fill_placeholders(text: str, org: str, course_repo: str, course_ref: str = "v1") -> str:
    out = text.replace("COURSE_ORG/COURSE_REPO", f"{org}/{course_repo}").replace("COURSE_ORG", org)
    if course_ref and course_ref != "v1":
        out = re.sub(r"(@)v1(\b)", lambda m: f"{m.group(1)}{course_ref}{m.group(2)}", out)
        out = re.sub(r"(course-ref:\s*)v1(\b)", lambda m: f"{m.group(1)}{course_ref}{m.group(2)}", out)
    return out


class DryRun:
    """Stands in for GitHub: prints each call, returns plausible empty answers."""

    def __init__(self):
        self.calls = []
        self.token = "dry-run"

    def request(self, method, path, body=None, **kw):
        self.calls.append((method, path, body))
        print(f"{method} {path}" + (f"  {json.dumps(body, ensure_ascii=False)[:300]}" if body is not None else ""))
        if method == "GET" and "/teams/" in path:
            return {"id": 0}
        return {}

    def get(self, path, **kw):
        return self.request("GET", path, **kw)

    def post(self, path, body=None, **kw):
        return self.request("POST", path, body, **kw)

    def put(self, path, body=None, **kw):
        return self.request("PUT", path, body, **kw)

    def patch(self, path, body, **kw):
        return self.request("PATCH", path, body, **kw)

    def get_file(self, repo, path, ref=None):
        self.calls.append(("GET", f"/repos/{repo}/contents/{path}", None))
        print(f"GET /repos/{repo}/contents/{path}")
        return b"uses: COURSE_ORG/COURSE_REPO/.github/workflows/grade.yml@v1\n"

    def commit_files(self, repo, branch, files, message, **kw):
        print(f"COMMIT {repo}@{branch}: {message}: {', '.join(sorted(files))}")
        self.calls.append(("COMMIT", repo, sorted(files)))
        return "dry-run"

    def ensure_label(self, repo, name, color="ededed", description=""):
        self.request("POST", f"/repos/{repo}/labels", {"name": name, "color": color, "description": description})


def first_pr_template(course, language: str) -> bytes | None:
    """Chapter 0.1's PR template in the student's language (the materials' own copy if it ships one)."""
    if course is None:
        return None
    from . import materials, prchecks
    first = course.first()
    mats = materials.materials_files(course, first)
    own = (mats.get(materials.PR_TEMPLATE_HE) if language == "he" else None) or mats.get(materials.PR_TEMPLATE)
    return own or prchecks.render_pr_template(course.chapter(first), language).encode("utf-8")


def setup(gh, roster: dict, *, github: str, name: str, language: str, pro: bool,
          wait: float = 2.0, course=None) -> str:
    org = roster.get("org")
    course_repo = roster.get("courseRepo")
    template = roster.get("templateRepo")
    if not (org and course_repo and template):
        raise CourseError("roster.yml needs org, courseRepo and templateRepo")
    if not GITHUB_LOGIN.match(github):
        raise CourseError(f"{github!r} doesn't look like a GitHub login")
    repo = f"{org}/{github}-robot"
    course_ref = str(roster.get("courseRef") or "v1").strip()
    existing_repo = None if isinstance(gh, DryRun) else gh.request("GET", f"/repos/{repo}", ok=(404,))
    repo_existed = isinstance(existing_repo, dict) and bool(existing_repo.get("full_name"))
    if not repo_existed:
        gh.post(f"/repos/{org}/{template}/generate", {
            "owner": org, "name": f"{github}-robot", "private": False, "include_all_branches": False,
            "description": f"{name}'s robot code for the course"})
        # template generation is asynchronous: wait for main to exist
        if not isinstance(gh, DryRun):
            for _ in range(30):
                if gh.get_ref_sha(repo, "main"):
                    break
                time.sleep(wait)
            else:
                raise CourseError(f"{repo} has no main branch after generation")
    gh.patch(f"/repos/{repo}", {"allow_merge_commit": True, "allow_squash_merge": False,
                                "allow_rebase_merge": False, "delete_branch_on_merge": True,
                                "has_issues": True, "has_wiki": False})
    gh.put(f"/repos/{repo}/collaborators/{github}", {"permission": "push"})
    team = roster.get("studentTeam")
    if team:
        gh.put(f"/orgs/{org}/teams/{team}/memberships/{github}", {"role": "member"})
        gh.put(f"/orgs/{org}/teams/{team}/repos/{repo}", {"permission": "pull"})
    # The setup commit goes to main BEFORE the ruleset exists: afterwards only a bypass actor may
    # update main directly, and the token running setup (e.g. a mentor's admin token) may not be one.
    # If retrying on an already-configured repo (e.g. after a roster.yml commit failure), skip the
    # initial setup commit so we never overwrite a student's later chapter template or settings.
    already_configured = repo_existed and (gh.get_file(repo, "course.yml", "main") is not None)
    if not already_configured:
        files = {"course.yml": course_yml(name, language, pro).encode("utf-8")}
        tpl = first_pr_template(course, language)
        if tpl:
            files[".github/pull_request_template.md"] = tpl
        for wf in CALLER_WORKFLOWS:
            raw = gh.get_file(repo, wf, "main")
            if raw is not None:
                files[wf] = fill_placeholders(raw.decode("utf-8"), org, course_repo, course_ref).encode("utf-8")
        if course is not None and not isinstance(gh, DryRun):
            # the delivery record (``courseauto.updates``): every course file main will hold
            from . import updates
            _, files[updates.PROGRESS] = updates.adopt_record(
                gh, repo, course, updates.Template(gh, f"{org}/{template}"),
                org=org, course_repo=course_repo, course_ref=course_ref, pending=files,
            )
        gh.commit_files(repo, "main", files, "Set up course settings")
    if not roster.get("appId"):
        print("warning: roster.yml has no appId: the ruleset can't pin the required check to the course App")
    existing_rulesets = (
        (gh.request("GET", f"/repos/{repo}/rulesets", ok=(404,)) or []) if repo_existed else []
    )
    if not any(isinstance(r, dict) and r.get("name") == "course-main" for r in existing_rulesets):
        gh.post(f"/repos/{repo}/rulesets", ruleset_body(roster.get("appId")))
    for lname, color, desc in LABELS:
        gh.ensure_label(repo, lname, color, desc)
    return repo


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.setup_student")
    ap.add_argument("--course-root", default=".")
    ap.add_argument("--github", required=True)
    ap.add_argument("--name", required=True)
    ap.add_argument("--language", default="en", choices=["en", "he"])
    ap.add_argument("--pro", action="store_true")
    ap.add_argument("--started", default=dt.date.today().isoformat())
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args(argv)
    roster_path = Path(args.course_root) / "roster.yml"
    text = roster_path.read_text(encoding="utf-8")
    roster = load_yaml_text_safe(text)
    new_text = add_to_roster_text(text, args.github, args.name, norm_lang(args.language), args.pro, args.started)
    if args.dry_run:
        print(f"--- roster.yml would get:\n{new_text[len(text):]}")
        setup(DryRun(), roster, github=args.github, name=args.name, language=norm_lang(args.language), pro=args.pro,
              course=Course(args.course_root))
        return 0
    gh = GitHub.from_env("COURSE_ADMIN_TOKEN")
    if not gh.token:
        raise CourseError("set COURSE_ADMIN_TOKEN to your own admin token (e.g. `gh auth token`; "
                          "admin on the org, with the workflow scope)")
    repo = setup(gh, roster, github=args.github, name=args.name, language=norm_lang(args.language), pro=args.pro,
                 course=Course(args.course_root))
    roster_path.write_text(new_text, encoding="utf-8")
    print(f"created {repo}; added {args.github} to roster.yml (commit and push it)")
    return 0


if __name__ == "__main__":
    run_cli(main)
