"""Shared setup for the end-to-end tests (test_e2e_*.py).

- real course content: ``Course(REAL_COURSE)``, ``assemble`` states from the real template;
- real grader output recorded by ``record_graded.py`` (``graded(case)``);
- GitHub event payloads with the shapes GitHub's webhooks send (trimmed to the fields that
  matter; see docs.github.com "Webhook events and payloads");
- :class:`Student`: a real git repo for one student + the matching fake GitHub repo;
- :class:`Actions`: runs a template caller / course workflow with ``wfrun`` against a fake
  network server, a ``sitecustomize`` shim and a stub ``gradlew`` (or the real one). A student
  repo has no secrets: ``caller`` runs the student side (read-only token) and registers the run
  and its artifacts in the fake GitHub the way GitHub would; ``ops`` then runs the course
  repo's ``course-ops.yml`` (the App token, the ``course-ops`` environment's secrets) once;
  ``event`` does both.
"""

from __future__ import annotations

import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

import yaml

from helpers import HERE, REAL_COURSE, REAL_TEMPLATE

from courseauto import assemble, materials, setup_student, state as st
from courseauto.chapters import Course
from courseauto.common import dump_yaml
from fakes import FakeGitHub
from localgh import FakeNetwork, NetServer, write_shim
import wfrun

GRADED = HERE / "fixtures" / "graded"
ORG = "pulse-test"
COURSE_REPO = f"{ORG}/frc-course"
WORKFLOW_TOKEN = "ghs_fake_workflow_token"          # a student repo's GITHUB_TOKEN
COURSE_WORKFLOW_TOKEN = "ghs_fake_course_workflow_token"
# the course GitHub App (course-ops.yml mints its installation token)
APP_ID = 4242001
APP_SLUG = "pulse-test-course"
APP_LOGIN = f"{APP_SLUG}[bot]"
APP_TOKEN = "ghs_fake_app_installation_token"
APP_PRIVATE_KEY = "-----BEGIN RSA PRIVATE KEY-----\nfake\n-----END RSA PRIVATE KEY-----"
ANTHROPIC_KEY = "sk-ant-fake-course-key"
COURSE_SHA = "c0" * 20                                # the course repo's v1 tag
CALLERS = ("grade", "hint", "next-chapter", "robot-run")
OPS_ENVIRONMENT = "course-ops"


def secrets_for(repo: str, environment: str | None = None, anthropic_key: str | None = ANTHROPIC_KEY) -> dict:
    """The secrets a job in ``repo`` (in ``environment``) receives, configured as MENTOR-SETUP.md
    says: no organization secret at all; the App's private key and the Claude key are secrets of
    the course repo's `course-ops` environment (deployment branch: main)."""
    if repo.lower() == COURSE_REPO.lower() and environment == OPS_ENVIRONMENT:
        out = {"COURSE_APP_PRIVATE_KEY": APP_PRIVATE_KEY}
        if anthropic_key:
            out["ANTHROPIC_API_KEY"] = anthropic_key
        return out
    return {}


def roster_text(students=("noa",), mentor: str = "mentor-login", languages: dict | None = None) -> str:
    """The course roster for the fake org (what setup_student and the mentor maintain)."""
    lines = [f"org: {ORG}", "courseRepo: frc-course", "templateRepo: robot-template", "courseRef: v1",
             f"mentor: {mentor}", f"appSlug: {APP_SLUG}", f"appId: {APP_ID}", "studentTeam: course-students",
             "students:"]
    for g in students:
        lang = (languages or {}).get(g, "en")
        lines.append(f"  - {{github: {g}, name: {g.title()}, language: {lang}, pro: false, started: '2027-01-10', checkins: []}}")
    return "\n".join(lines) + "\n"


def setup_fake(fake: FakeGitHub) -> FakeGitHub:
    """The org as MENTOR-SETUP.md leaves it: the App's identity, the course's v1 tag."""
    fake.token_logins[APP_TOKEN] = APP_LOGIN
    fake.token_apps[APP_TOKEN] = {"id": APP_ID, "slug": APP_SLUG}
    fake.commit_refs[(COURSE_REPO, "v1")] = COURSE_SHA
    return fake


def filled_caller(name: str) -> str:
    text = (REAL_TEMPLATE / ".github" / "workflows" / f"{name}.yml").read_text(encoding="utf-8")
    return setup_student.fill_placeholders(text, ORG, COURSE_REPO.split("/")[1])


def zip_bytes(files: dict[str, bytes]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for name, data in files.items():
            z.writestr(name, data)
    return buf.getvalue()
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


_comment_ids = iter(range(555000, 10 ** 9))


def comment_event(repo: str, number: int, body: str, *, user: str = "noa", user_type: str = "User",
                  at: str = PUSH_TIMES[1], on_pr: bool = True, association: str = "COLLABORATOR",
                  comment_id: int | None = None) -> dict:
    issue = {"number": number, "title": "Chapter work", "user": {"login": "noa"}, "state": "open",
             "html_url": f"https://github.com/{repo}/{'pull' if on_pr else 'issues'}/{number}"}
    if on_pr:
        issue["pull_request"] = {"url": f"https://api.github.com/repos/{repo}/pulls/{number}"}
    return {"action": "created", "issue": issue, "repository": repository(repo),
            "comment": {"id": comment_id or next(_comment_ids), "body": body, "created_at": at, "author_association": association,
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
        """Replace the working tree with an assembled course state (keeps .git). The caller
        workflows have their placeholders filled, as setup_student leaves them."""
        with tempfile.TemporaryDirectory() as d:
            assemble.assemble(self.course, REAL_TEMPLATE, upto, stage, Path(d) / "s", wrong, self.pro, True)
            for p in list(self.dir.iterdir()):
                if p.name == ".git":
                    continue
                shutil.rmtree(p) if p.is_dir() else p.unlink()
            shutil.copytree(Path(d) / "s", self.dir, dirs_exist_ok=True,
                            ignore=shutil.ignore_patterns("build", ".gradle", "ctre_sim", "logs"))
        (self.dir / "course.yml").write_bytes(self.course_yml())
        for name in CALLERS:
            wf = self.dir / ".github" / "workflows" / f"{name}.yml"
            wf.parent.mkdir(parents=True, exist_ok=True)
            wf.write_text(filled_caller(name), encoding="utf-8", newline="\n")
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
                 checkouts: dict | None = None, skip_steps=(), real_gradle: bool = False, lock: bool = False,
                 students=("noa",), anthropic_key: str | None = ANTHROPIC_KEY, course: Path | None = None):
        self.tmp = Path(tmp)
        self.net = net
        setup_fake(net.github)
        self.shim = write_shim(self.tmp / "shim")
        self.grader_log = self.tmp / "grader-calls.jsonl"
        self.roster = roster_text(students)
        # the main-branch ruleset setup_student gives every student repo
        net.github.rulesets.setdefault(repository, [setup_student.ruleset_body(APP_ID)])
        self.anthropic_key = anthropic_key
        self.course_src = course            # a course copy to use instead of the real one (fixtures)
        self.next_run = 4242
        self.ctx = wfrun.Context(
            workspace=Path(workspace), repository=repository, course_dir=REAL_COURSE,
            checkouts=checkouts if checkouts is not None else {COURSE_REPO: course_copy},
            # a student repo has no secrets at all (MENTOR-SETUP.md: they live in the course
            # repo's course-ops environment)
            secrets=secrets if secrets is not None else secrets_for(repository),
            env_secrets={OPS_ENVIRONMENT: secrets_for(repository, OPS_ENVIRONMENT)},
            env={"WFRUN_SHIM": self.shim, "FAKE_GRADER_LOG": str(self.grader_log),
                 "PYTHONIOENCODING": "utf-8", "PYTHONUTF8": "1"},
            skip_steps=tuple(skip_steps), token=WORKFLOW_TOKEN, temp=self.tmp / "runner",
            token_hook=lambda tok, perms: net.github.scoped_tokens.__setitem__(tok, (repository, dict(perms))))
        if lock:
            lockpy = REAL_COURSE.parent.parent / "gradelock.py" if REAL_COURSE.parent.name == "wt" \
                else REAL_COURSE.parent / "gradelock.py"

            def wrap(step, argv):
                run = step.get("run") or ""
                if "gradlew" in run or "courseauto.calibrate" in run or "courseauto.ciprove shard" in run:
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

    def caller(self, name: str, event_name: str, event: dict, text: str | None = None) -> wfrun.WorkflowRun:
        """Run a student repo's workflow ``.github/workflows/<name>.yml``: by default the
        template's caller as setup_student fills it in (COURSE_ORG/COURSE_REPO ->
        pulse-test/frc-course); ``text`` = the student's own version of that file. Then register
        the run, its artifacts and the event's objects in the fake GitHub, as GitHub would."""
        text = text if text is not None else filled_caller(name)
        filled = self.tmp / "callers" / f"{name}.yml"
        filled.parent.mkdir(parents=True, exist_ok=True)
        filled.write_text(text, encoding="utf-8")
        self.register_objects(event_name, event)
        self.ctx.run_id = str(self.next_run)
        self.next_run += 1
        with NetServer(self.net) as srv:
            self.ctx.env["COURSEAUTO_FAKE_NET"] = str(srv.port)
            run = wfrun.Runner(self.ctx).run_caller(filled, event_name, event)
        self.register_run(name, text, event_name, event, run)
        return run

    # ---------------------------------------------------------------- GitHub's side of a run
    def register_objects(self, event_name: str, event: dict) -> None:
        """The comment / review / issue the event is about exists on GitHub too."""
        fake, repo = self.net.github, self.ctx.repository
        if event_name == "issue_comment":
            c, n = event["comment"], event["issue"]["number"]
            if not any(x["id"] == c["id"] for x in fake.comments.get((repo, n), [])):
                fake.add_comment(repo, n, c["body"], c["user"]["login"], comment_id=c["id"],
                                 user_type=c["user"].get("type"), association=c.get("author_association", "NONE"),
                                 created_at=c.get("created_at") or PUSH_TIMES[0])
        elif event_name == "pull_request_review":
            r, n = event["review"], event["pull_request"]["number"]
            fake.reviews[(repo, n, r["id"])] = dict(r, state=str(r.get("state") or "commented").upper())
            fake.pulls.setdefault((repo, n), event["pull_request"])
        elif event_name == "issues":
            issue = dict(event["issue"])
            lst = fake.issues.setdefault(repo, [])
            lst[:] = [i for i in lst if i.get("number") != issue["number"]] + [issue]

    def register_run(self, name: str, text: str, event_name: str, event: dict, run: wfrun.WorkflowRun) -> dict:
        fake, repo = self.net.github, self.ctx.repository
        wf = yaml.safe_load(text) or {}
        targets = sorted({j["uses"].split("/.github/workflows/")[1].split("@")[0]
                          for j in (wf.get("jobs") or {}).values() if isinstance(j, dict) and "uses" in j})
        pr = event.get("pull_request") or {}
        if pr:
            head = (pr.get("head") or {}).get("sha")
        else:
            head = fake.refs.get((repo, "main")) or "0" * 40
        # the files GitHub ran from: the student's .github at that commit, this workflow as run
        files = {p.relative_to(self.ctx.workspace).as_posix(): p.read_bytes()
                 for p in (self.ctx.workspace / ".github").rglob("*") if p.is_file()} \
            if (self.ctx.workspace / ".github").is_dir() else {}
        files[f".github/workflows/{name}.yml"] = text.encode("utf-8")
        fake.files_at[(repo, head)] = files
        if (repo, "main") not in fake.refs:     # a repo made from the template has the callers on main
            fake.seed_branch(repo, "main", {f".github/workflows/{n}.yml": filled_caller(n).encode() for n in CALLERS})
        results = [j.result for j in run.jobs.values()]
        obj = {
            "id": int(self.ctx.run_id), "name": wf.get("name") or name, "path": f".github/workflows/{name}.yml",
            "event": event_name, "status": "completed",
            "conclusion": "failure" if "failure" in results else ("success" if "success" in results else "skipped"),
            "head_sha": head, "head_branch": (pr.get("head") or {}).get("ref") or "main",
            "repository": {"full_name": repo},
            "head_repository": {"full_name": ((pr.get("head") or {}).get("repo") or {}).get("full_name") or repo},
            "referenced_workflows": [{"path": f"{COURSE_REPO}/.github/workflows/{t}@v1", "sha": COURSE_SHA,
                                      "ref": "refs/tags/v1"} for t in targets],
            "pull_requests": [{"number": pr["number"]}] if pr and event_name == "pull_request" else [],
            "created_at": pr.get("updated_at") or PUSH_TIMES[0], "run_attempt": int(self.ctx.run_attempt),
        }
        arts = {}
        for job in run.jobs.values():
            for u in job.uploads:
                arts[u["name"]] = zip_bytes(u.get("data") or {})
        return fake.add_run(repo, obj, arts)

    def ops(self, extra_secrets: dict | None = None, *, event_name: str = "workflow_dispatch",
            inputs: dict | None = None, vars: dict | None = None, clock: float | None = None) -> wfrun.WorkflowRun:
        """The course repo's course-ops.yml: by default one pass (workflow_dispatch, minutes 0).
        ``event_name="schedule"`` runs the scheduled poll with ``vars`` (repo variables) on a
        virtual clock starting at ``clock`` (epoch seconds; the shim's WFRUN_FAKE_CLOCK)."""
        ws = self.tmp / "course-ops"
        if ws.exists():
            shutil.rmtree(ws)
        ws.mkdir(parents=True)
        (ws / "roster.yml").write_text(self.roster, encoding="utf-8")
        shutil.copy2(REAL_COURSE / ".python-version", ws / ".python-version")
        src = self.course_src

        def course_checkout(dest, with_):
            course_copy(dest, with_)
            if src is not None:          # e.g. the fixture course's chapters (5.3 isn't written yet)
                shutil.rmtree(dest / "chapters")
                shutil.copytree(src / "chapters", dest / "chapters")
        env_secrets = dict(secrets_for(COURSE_REPO, OPS_ENVIRONMENT, self.anthropic_key), **(extra_secrets or {}))
        env = dict(self.ctx.env)
        if clock is not None:
            env["WFRUN_FAKE_CLOCK"] = str(clock)
        ctx = wfrun.Context(
            workspace=ws, repository=COURSE_REPO, course_dir=REAL_COURSE,
            checkouts={"": None, COURSE_REPO: course_checkout}, secrets=secrets_for(COURSE_REPO),
            env_secrets={OPS_ENVIRONMENT: env_secrets},
            vars=dict({"COURSE_APP_ID": str(APP_ID)}, **(vars or {})), env=env, token=COURSE_WORKFLOW_TOKEN,
            temp=self.tmp / "ops-runner", app_token=APP_TOKEN, run_id="9900")
        if event_name == "schedule":
            event, wf_inputs = {"schedule": "*/5 * * * *", "repository": repository(COURSE_REPO)}, {}
        else:
            wf_inputs = {"minutes": "0", "repo": "", **(inputs or {})}
            event = {"inputs": wf_inputs, "repository": repository(COURSE_REPO),
                     "sender": {"login": "mentor-login", "type": "User"}}
        with NetServer(self.net) as srv:
            ctx.env["COURSEAUTO_FAKE_NET"] = str(srv.port)
            return wfrun.Runner(ctx).run_workflow(REAL_COURSE / ".github" / "workflows" / "course-ops.yml",
                                                  event_name, event, wf_inputs)

    def event(self, name: str, event_name: str, event: dict, text: str | None = None):
        """The student-side run, then the course side's pass over what it left."""
        run = self.caller(name, event_name, event, text)
        return run, self.ops()

    def workflow(self, name: str, event_name: str, event: dict, inputs: dict | None = None) -> wfrun.WorkflowRun:
        with NetServer(self.net) as srv:
            self.ctx.env["COURSEAUTO_FAKE_NET"] = str(srv.port)
            return wfrun.Runner(self.ctx).run_workflow(REAL_COURSE / ".github" / "workflows" / f"{name}.yml",
                                                       event_name, event, inputs)


def checklist_body(fake: FakeGitHub, repo: str, number: int, author: str | None = APP_LOGIN) -> str:
    """The course's checklist comment (by the App; ``author=None``: anyone's, for CLI-level tests)."""
    for c in fake.comments.get((repo, number), []):
        if st.CHECKLIST_MARKER in c["body"] and (author is None or c["user"]["login"] == author):
            return c["body"]
    return ""


def checklist_state(fake: FakeGitHub, repo: str, number: int, author: str | None = APP_LOGIN) -> dict | None:
    body = checklist_body(fake, repo, number, author)
    return st.decode(body) if body else None


def course_check(fake: FakeGitHub, repo: str, sha: str) -> dict | None:
    """The newest `course / grade` check run the course App posted on a commit."""
    from courseauto import ops
    runs = [c for c in fake.check_runs.get(repo, []) if c["head_sha"] == sha and c["name"] == ops.CHECK_NAME
            and c["app"]["id"] == APP_ID]
    return runs[-1] if runs else None


def inject_artifact(act: "Actions", artifact: str, files: dict | None = None, *, workflow: str = "grade",
                    event_name: str = "pull_request", pr: dict | None = None, raw_zip: bytes | None = None,
                    **run_fields) -> dict:
    """An artifact on a run that looks exactly like the course's own runner (provenance passes):
    the files are what the student's code could still write from inside that job. ``run_fields``
    override the run (e.g. a fork, another course version, another workflow)."""
    fake, repo = act.net.github, act.ctx.repository
    head = (pr or {}).get("head", {}).get("sha") or fake.refs.get((repo, "main")) or "0" * 40
    fake.files_at.setdefault((repo, head), {f".github/workflows/{n}.yml": filled_caller(n).encode() for n in CALLERS})
    if (repo, "main") not in fake.refs:
        fake.seed_branch(repo, "main", {f".github/workflows/{n}.yml": filled_caller(n).encode() for n in CALLERS})
    run = {"id": act.next_run, "name": workflow, "path": f".github/workflows/{workflow}.yml", "event": event_name,
           "status": "completed", "conclusion": "success", "head_sha": head, "head_branch": "x",
           "repository": {"full_name": repo}, "head_repository": {"full_name": repo},
           "referenced_workflows": [{"path": f"{COURSE_REPO}/.github/workflows/{workflow}.yml@v1", "sha": COURSE_SHA,
                                     "ref": "refs/tags/v1"}],
           "pull_requests": [{"number": pr["number"]}] if pr else [], "created_at": PUSH_TIMES[2], "run_attempt": 1}
    run.update(run_fields)
    act.next_run += 1
    data = raw_zip if raw_zip is not None else zip_bytes(
        {k: (v.encode("utf-8") if isinstance(v, str) else v) for k, v in (files or {}).items()})
    return fake.add_run(repo, run, {artifact: data})
