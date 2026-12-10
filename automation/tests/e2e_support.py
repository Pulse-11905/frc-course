"""Shared setup for the end-to-end tests (test_e2e_*.py).

- real course content: ``Course(REAL_COURSE)``, ``assemble`` states from the real template;
- real grader output recorded by ``record_graded.py`` (``graded(case)``);
- GitHub event payloads with the shapes GitHub's webhooks send (trimmed to the fields that
  matter; see docs.github.com "Webhook events and payloads");
- :class:`Student`: a real git repo for one student + the matching fake GitHub repo;
- :class:`Actions`: runs a template caller / course workflow with ``wfrun`` against a fake
  network server, a ``sitecustomize`` shim and a stub ``gradlew`` (or the real one).
"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from helpers import HERE, REAL_COURSE, REAL_TEMPLATE

from courseauto import assemble, materials, state as st
from courseauto.chapters import Course
from courseauto.common import dump_yaml
from fakes import FakeGitHub
from localgh import FakeNetwork, NetServer, write_shim
import wfrun

GRADED = HERE / "fixtures" / "graded"
ORG = "pulse-test"
COURSE_REPO = f"{ORG}/frc-course"
BOT_TOKEN = "ghp_fake_bot_token"
WORKFLOW_TOKEN = "ghs_fake_workflow_token"
PUSH_TIMES = ["2027-02-01T10:00:00Z", "2027-02-01T11:00:00Z", "2027-02-01T12:00:00Z", "2027-02-01T13:00:00Z",
              "2027-02-01T14:00:00Z", "2027-02-01T15:00:00Z"]


def real_course() -> Course:
    return Course(REAL_COURSE)


def graded(case: str) -> Path:
    return GRADED / case


def have_graded(*cases: str) -> bool:
    return all(any((GRADED / c).rglob("results.json")) for c in cases)


def have_tools() -> bool:
    return bool(shutil.which("git")) and wfrun.bash() is not None


# ---------------------------------------------------------------------- event payloads

def repository(repo: str) -> dict:
    owner, name = repo.split("/")
    return {"id": 1, "name": name, "full_name": repo, "private": False, "default_branch": "main",
            "owner": {"login": owner, "type": "Organization"}, "html_url": f"https://github.com/{repo}"}


def pr_object(repo: str, number: int, *, body: str, head_ref: str, head_sha: str, base_sha: str = "",
              author: str = "noa", draft: bool = False, merged: bool = False, state: str = "open",
              labels=(), updated_at: str = PUSH_TIMES[0], title: str = "Chapter work") -> dict:
    return {"url": f"https://api.github.com/repos/{repo}/pulls/{number}", "id": 9000 + number,
            "number": number, "state": "closed" if merged else state, "title": title, "body": body,
            "draft": draft, "merged": merged, "merged_at": updated_at if merged else None,
            "user": {"login": author, "type": "User"}, "labels": [{"name": l} for l in labels],
            "head": {"ref": head_ref, "sha": head_sha, "repo": {"full_name": repo}},
            "base": {"ref": "main", "sha": base_sha, "repo": {"full_name": repo}},
            "updated_at": updated_at, "created_at": PUSH_TIMES[0],
            "html_url": f"https://github.com/{repo}/pull/{number}"}


def pr_event(action: str, pr: dict, repo: str, changes: dict | None = None) -> dict:
    ev = {"action": action, "number": pr["number"], "pull_request": pr, "repository": repository(repo),
          "sender": {"login": pr["user"]["login"], "type": "User"}}
    if changes is not None:
        ev["changes"] = changes
    return ev


def comment_event(repo: str, number: int, body: str, *, user: str = "noa", user_type: str = "User",
                  at: str = PUSH_TIMES[1], on_pr: bool = True, association: str = "COLLABORATOR") -> dict:
    issue = {"number": number, "title": "Chapter work", "user": {"login": "noa"}, "state": "open",
             "html_url": f"https://github.com/{repo}/{'pull' if on_pr else 'issues'}/{number}"}
    if on_pr:
        issue["pull_request"] = {"url": f"https://api.github.com/repos/{repo}/pulls/{number}"}
    return {"action": "created", "issue": issue, "repository": repository(repo),
            "comment": {"id": 555000 + number, "body": body, "created_at": at, "author_association": association,
                        "user": {"login": user, "type": user_type}},
            "sender": {"login": user, "type": user_type}}


def issue_event(repo: str, number: int, body: str, *, labels=("robot-run",), action: str = "opened",
                title: str = "Robot run: M1", user: str = "noa", association: str = "COLLABORATOR") -> dict:
    return {"action": action, "issue": {"number": number, "title": title, "body": body, "state": "open",
                                        "labels": [{"name": l} for l in labels], "user": {"login": user},
                                        "author_association": association,
                                        "html_url": f"https://github.com/{repo}/issues/{number}"},
            "repository": repository(repo), "sender": {"login": "noa", "type": "User"}}


def review_event(pr: dict, repo: str, review_id: int, reviewer: str, body: str, association: str = "MEMBER") -> dict:
    return {"action": "submitted", "review": {"id": review_id, "body": body, "state": "commented",
                                              "author_association": association,
                                              "user": {"login": reviewer, "type": "User"}},
            "pull_request": pr, "repository": repository(repo), "sender": {"login": reviewer}}


# ---------------------------------------------------------------------- a student's repo

def git(cwd, *args, check=True) -> str:
    env = dict(os.environ, GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t@example.com", GIT_COMMITTER_NAME="t",
               GIT_COMMITTER_EMAIL="t@example.com", GIT_CONFIG_NOSYSTEM="1")
    r = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True, env=env, check=False)
    if check and r.returncode != 0:
        raise RuntimeError(f"git {args}: {r.stderr}")
    return r.stdout.strip()


def tree_files(root: Path) -> dict[str, bytes]:
    out = {}
    for p in sorted(root.rglob("*")):
        rel = p.relative_to(root)
        if p.is_file() and not any(part in (".git", "build", ".gradle") for part in rel.parts):
            out[rel.as_posix()] = p.read_bytes()
    return out


class Student:
    """One student: a real git repo on disk (what actions/checkout gives the workflow) and the same
    repo in the fake GitHub (what the API sees)."""

    def __init__(self, tmp: Path, fake: FakeGitHub, login: str = "noa", language: str = "en", pro: bool = False,
                 name: str = "Noa"):
        self.login, self.language, self.pro, self.name = login, language, pro, name
        self.repo = f"{ORG}/{login}-robot"
        self.dir = Path(tmp) / f"{login}-robot"
        self.fake = fake
        self.dir.mkdir(parents=True)
        git(self.dir, "init", "-q", "-b", "main")
        # what a workflow run leaves in the workspace never gets committed (the template's
        # .gitignore says the same; this also covers repos built without the template)
        (self.dir / ".git" / "info").mkdir(parents=True, exist_ok=True)
        (self.dir / ".git" / "info" / "exclude").write_text(".course/\nbuild/\n", encoding="utf-8")
        self.course = real_course()

    def course_yml(self) -> bytes:
        return (f'name: "{self.name}"\nlanguage: {self.language}\npro: {"true" if self.pro else "false"}\n').encode()

    def write_state(self, upto: str, stage: str, wrong: str | None = None, extra: dict | None = None,
                    progress: dict | None = None) -> None:
        """Replace the working tree with an assembled course state (keeps .git)."""
        with tempfile.TemporaryDirectory() as d:
            assemble.assemble(self.course, REAL_TEMPLATE, upto, stage, Path(d) / "s", wrong, self.pro, True)
            for p in list(self.dir.iterdir()):
                if p.name == ".git":
                    continue
                shutil.rmtree(p) if p.is_dir() else p.unlink()
            shutil.copytree(Path(d) / "s", self.dir, dirs_exist_ok=True,
                            ignore=shutil.ignore_patterns("build", ".gradle", "ctre_sim", "logs"))
        (self.dir / "course.yml").write_bytes(self.course_yml())
        if progress is not None:
            (self.dir / materials.PROGRESS).parent.mkdir(parents=True, exist_ok=True)
            (self.dir / materials.PROGRESS).write_text("# Written by the course bot. Don't edit.\n" + dump_yaml(progress),
                                                       encoding="utf-8")
        for rel, data in (extra or {}).items():
            p = self.dir / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(data if isinstance(data, bytes) else data.encode("utf-8"))

    def commit(self, message: str) -> str:
        git(self.dir, "add", "-A")
        git(self.dir, "commit", "-q", "--allow-empty", "-m", message)
        return git(self.dir, "rev-parse", "HEAD")

    def publish_main(self) -> None:
        """Mirror the local main branch's tree into the fake GitHub repo."""
        cur = git(self.dir, "rev-parse", "--abbrev-ref", "HEAD")
        git(self.dir, "checkout", "-q", "main")
        self.fake.seed_branch(self.repo, "main", tree_files(self.dir))
        git(self.dir, "checkout", "-q", cur)


# ---------------------------------------------------------------------- running workflows

STUB_GRADLEW = """#!/bin/sh
# test stub (tests/stub_gradle.py): records the args, copies recorded grader output into -Pout
exec "{python}" "{stub}" "$@"
"""


def course_copy(dest: Path, with_: dict | None = None, full: bool = False) -> None:
    """What `actions/checkout` of the course repo gives: the parts courseauto needs (or all)."""
    if dest.exists():
        shutil.rmtree(dest)
    if full:
        shutil.copytree(REAL_COURSE, dest, ignore=shutil.ignore_patterns(".git", "build", ".gradle", "__pycache__",
                                                                          "site", "wt"))
        return
    dest.mkdir(parents=True)
    for part in ("automation", "chapters", "gradle", ".github"):
        shutil.copytree(REAL_COURSE / part, dest / part, ignore=shutil.ignore_patterns("__pycache__", "build", "tests"))
    for f in ("roster.yml", "settings.gradle", "build.gradle"):
        if (REAL_COURSE / f).exists():
            shutil.copy2(REAL_COURSE / f, dest / f)


class Actions:
    """Run workflows for a workspace against a FakeNetwork (served over HTTP to the step processes)."""

    def __init__(self, tmp: Path, net: FakeNetwork, workspace: Path, repository: str, *, secrets: dict | None = None,
                 checkouts: dict | None = None, skip_steps=(), real_gradle: bool = False, lock: bool = False):
        self.tmp = Path(tmp)
        self.net = net
        self.shim = write_shim(self.tmp / "shim")
        self.grader_log = self.tmp / "grader-calls.jsonl"
        self.ctx = wfrun.Context(
            workspace=Path(workspace), repository=repository, course_dir=REAL_COURSE,
            checkouts=checkouts if checkouts is not None else {COURSE_REPO: course_copy},
            secrets=secrets if secrets is not None else {"COURSE_BOT_TOKEN": BOT_TOKEN},
            env={"WFRUN_SHIM": self.shim, "FAKE_GRADER_LOG": str(self.grader_log),
                 "PYTHONIOENCODING": "utf-8", "PYTHONUTF8": "1"},
            skip_steps=tuple(skip_steps), token=WORKFLOW_TOKEN, temp=self.tmp / "runner")
        if lock:
            lockpy = REAL_COURSE.parent.parent / "gradelock.py" if REAL_COURSE.parent.name == "wt" \
                else REAL_COURSE.parent / "gradelock.py"

            def wrap(step, argv):
                if "gradlew" in (step.get("run") or "") or "courseauto.calibrate" in (step.get("run") or ""):
                    return [sys.executable, str(lockpy), "automation", "--", *argv]
                return argv
            self.ctx.step_wrapper = wrap
        self.real_gradle = real_gradle

    def stub_gradle(self, workspace: Path, recorded: Path | None, rules: list | None = None) -> None:
        stub = HERE / "stub_gradle.py"
        for name in ("gradlew",):
            (workspace / name).write_text(STUB_GRADLEW.format(python=Path(sys.executable).as_posix(),
                                                              stub=stub.as_posix()), encoding="utf-8", newline="\n")
        if (workspace / ".git").exists():   # keep the stub out of later student commits
            if git(workspace, "ls-files", "gradlew", check=False):
                git(workspace, "update-index", "--skip-worktree", "gradlew", check=False)
            else:
                with open(workspace / ".git" / "info" / "exclude", "a", encoding="utf-8") as f:
                    f.write("gradlew\n")
        self.ctx.env["FAKE_GRADER_DIR"] = str(recorded or self.tmp / "nothing-recorded")
        self.ctx.env["FAKE_GRADER_RULES"] = json.dumps(rules or [])

    def grader_calls(self) -> list[dict]:
        if not self.grader_log.exists():
            return []
        return [json.loads(l) for l in self.grader_log.read_text(encoding="utf-8").splitlines() if l.strip()]

    def caller(self, name: str, event_name: str, event: dict) -> wfrun.WorkflowRun:
        """Run the template's caller workflow as a student repo has it: placeholders filled by
        setup_student (COURSE_ORG/COURSE_REPO -> pulse-test/frc-course)."""
        from courseauto import setup_student
        text = (REAL_TEMPLATE / ".github" / "workflows" / f"{name}.yml").read_text(encoding="utf-8")
        filled = self.tmp / "callers" / f"{name}.yml"
        filled.parent.mkdir(parents=True, exist_ok=True)
        filled.write_text(setup_student.fill_placeholders(text, ORG, COURSE_REPO.split("/")[1]), encoding="utf-8")
        with NetServer(self.net) as srv:
            self.ctx.env["COURSEAUTO_FAKE_NET"] = str(srv.port)
            return wfrun.Runner(self.ctx).run_caller(filled, event_name, event)

    def workflow(self, name: str, event_name: str, event: dict, inputs: dict | None = None) -> wfrun.WorkflowRun:
        with NetServer(self.net) as srv:
            self.ctx.env["COURSEAUTO_FAKE_NET"] = str(srv.port)
            return wfrun.Runner(self.ctx).run_workflow(REAL_COURSE / ".github" / "workflows" / f"{name}.yml",
                                                       event_name, event, inputs)


def checklist_state(fake: FakeGitHub, repo: str, number: int) -> dict | None:
    for c in fake.comments.get((repo, number), []):
        if st.CHECKLIST_MARKER in c["body"]:
            return st.decode(c["body"])
    return None


def checklist_body(fake: FakeGitHub, repo: str, number: int) -> str:
    for c in fake.comments.get((repo, number), []):
        if st.CHECKLIST_MARKER in c["body"]:
            return c["body"]
    return ""
