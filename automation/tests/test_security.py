"""Security checks on the workflows and on courseauto's handling of student-controlled input.

Static (every workflow file, course + template callers):
- student-side workflows (template callers, course grade/robot-run/notify): no secret, no
  environment, no write permission; secrets appear only in course-repo jobs in the protected
  `course-ops` environment, which never check out another repo or run Gradle; the App token is
  minted with an explicit permission list without workflows/administration;
- no ``${{ ... }}`` inside a ``run:`` script (expression injection): values reach the shell via env;
- no ``pull_request_target`` / ``workflow_run`` (they run with secrets on untrusted refs);
- every job has an explicit ``permissions:`` (job or workflow level), never ``write-all``;
- a job that runs the student's Gradle build has no token in its job-level env and checks the
  student's code out with ``persist-credentials: false``;
- ``actionlint`` (when installed, or ``ACTIONLINT=<path>``) reports nothing, also with the template
  callers pointed at the course's reusable workflows locally (so inputs/secrets are cross-checked).

Runtime: the token never leaves GitHub hosts (downloads, redirects), step outputs can't be
injected, robot-run SHAs and proof image URLs are validated.
"""

import os
import re
import shutil
import subprocess
import tempfile
import unittest
import urllib.request
from pathlib import Path

import yaml

from helpers import REAL_COURSE, REAL_TEMPLATE

from courseauto import common, gh, review, robot_run, setup_student

COURSE_WF = sorted((REAL_COURSE / ".github" / "workflows").glob("*.yml"))
TEMPLATE_WF = sorted((REAL_TEMPLATE / ".github" / "workflows").glob("*.yml"))


def load(p):
    return yaml.safe_load(p.read_text(encoding="utf-8"))


def on(wf):
    return wf.get("on", wf.get(True)) or {}


class WorkflowStaticTest(unittest.TestCase):
    def test_no_expressions_in_scripts(self):
        for p in COURSE_WF + TEMPLATE_WF:
            for jid, job in load(p)["jobs"].items():
                for step in job.get("steps") or []:
                    self.assertNotIn("${{", step.get("run") or "", f"{p.name}:{jid}:{step.get('name')}")

    def test_no_privileged_triggers(self):
        for p in COURSE_WF + TEMPLATE_WF:
            trig = on(load(p))
            self.assertNotIn("pull_request_target", trig, p.name)
            self.assertNotIn("workflow_run", trig, p.name)

    def test_permissions_are_explicit(self):
        for p in COURSE_WF + TEMPLATE_WF:
            wf = load(p)
            for jid, job in wf["jobs"].items():
                perms = job.get("permissions", wf.get("permissions"))
                if "uses" in job:          # a caller job: the workflow-level block is the ceiling
                    perms = wf.get("permissions")
                self.assertIsNotNone(perms, f"{p.name}:{jid} has no permissions block")
                self.assertNotIn(perms, ("write-all", "read-all"), f"{p.name}:{jid}")

    def test_student_builds_see_no_tokens(self):
        for p in COURSE_WF:
            for jid, job in load(p)["jobs"].items():
                steps = job.get("steps") or []
                if not any("gradlew" in (s.get("run") or "") for s in steps) or p.stem in ("calibrate", "docs"):
                    continue          # calibrate/docs build the course's own code
                env = job.get("env") or {}
                for k, v in env.items():
                    self.assertNotRegex(str(v), r"secrets\.|github\.token", f"{p.name}:{jid} env {k}")
                for s in steps:
                    if "gradlew" in (s.get("run") or ""):
                        self.assertNotRegex(yaml.safe_dump(s.get("env") or {}), r"secrets\.|github\.token",
                                            f"{p.name}:{jid}:{s.get('name')}")
                checkout = next(s for s in steps if "actions/checkout" in str(s.get("uses"))
                                and not (s.get("with") or {}).get("repository"))
                self.assertIs(checkout["with"].get("persist-credentials"), False, f"{p.name}:{jid}")

    def test_actionlint(self):
        exe = os.environ.get("ACTIONLINT") or shutil.which("actionlint")
        if not exe:
            self.skipTest("actionlint not installed (set ACTIONLINT=<path>)")
        r = subprocess.run([exe, "-no-color", *map(str, COURSE_WF)], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        # the callers, filled in as setup_student does and pointed at the reusables locally
        with tempfile.TemporaryDirectory() as d:
            wfd = Path(d) / ".github" / "workflows"
            wfd.mkdir(parents=True)
            subprocess.run(["git", "init", "-q", d], check=True)
            for p in COURSE_WF:
                shutil.copy2(p, wfd / p.name)
            for p in TEMPLATE_WF:
                text = setup_student.fill_placeholders(p.read_text(encoding="utf-8"), "pulse-test", "frc-course")
                text = re.sub(r"pulse-test/frc-course/\.github/workflows/([\w-]+\.yml)@v1", r"./.github/workflows/\1", text)
                (wfd / f"caller-{p.name}").write_text(text, encoding="utf-8")
            r = subprocess.run([exe, "-no-color"], cwd=d, capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)


STUDENT_SIDE = ("grade", "robot-run", "notify")      # course workflows that run inside student repos
PRIVILEGED_ENV = "course-ops"
ADMIN_ENV = "student-admin"


class SecretScopingTest(unittest.TestCase):
    """Where secrets may appear at all (DESIGN §6, MENTOR-SETUP.md "Security")."""

    def test_student_side_has_no_secrets_and_writes_nothing(self):
        """Every workflow that runs in a student repo: no secret referenced or passed on, no
        environment, and a token that can't write (the student controls these files anyway; the
        point is that nothing worth stealing is ever there)."""
        student = [(p, load(p)) for p in TEMPLATE_WF] + [(p, load(p)) for p in COURSE_WF if p.stem in STUDENT_SIDE]
        for p, wf in student:
            text = p.read_text(encoding="utf-8")
            self.assertNotRegex(text, r"secrets\.|secrets:\s*inherit|COURSE_BOT_TOKEN|ANTHROPIC|PRIVATE_KEY", p.name)
            self.assertNotIn("secrets", (on(wf).get("workflow_call") or {}), p.name)
            levels = [wf.get("permissions") or {}]
            for jid, job in wf["jobs"].items():
                self.assertNotIn("environment", job, f"{p.name}:{jid}")
                self.assertNotIn("secrets", job, f"{p.name}:{jid}")
                levels.append(job.get("permissions") or {})
            for perms in levels:
                self.assertIsInstance(perms, dict, p.name)
                self.assertNotIn("write", perms.values(), f"{p.name}: {perms}")

    def test_secrets_only_in_the_course_ops_environment(self):
        """In the course repo, a secret is referenced only by jobs that run in a protected
        `main`-only environment (`course-ops` for grading/mentor-page, `student-admin` for
        one-click student provisioning), and those jobs never check out another repo or run a
        Gradle build: no student code ever runs next to a secret."""
        seen = {}
        for p in COURSE_WF:
            wf = load(p)
            for jid, job in wf["jobs"].items():
                text = yaml.safe_dump(job)
                if "secrets." not in text:
                    continue
                env = job.get("environment")
                seen[p.stem] = env
                self.assertIn(env, (PRIVILEGED_ENV, ADMIN_ENV), f"{p.name}:{jid}")
                for s in job.get("steps") or []:
                    self.assertNotIn("gradlew", s.get("run") or "", f"{p.name}:{jid}")
                    w = s.get("with") or {}
                    if "actions/checkout" in str(s.get("uses")):
                        self.assertIn(w.get("repository", "${{ github.repository }}"), ("${{ github.repository }}",),
                                      f"{p.name}:{jid} checks out another repo")
                        self.assertIs(w.get("persist-credentials"), False, f"{p.name}:{jid}")
                    if "secrets." in yaml.safe_dump(s):
                        uses = str(s.get("uses") or "")
                        self.assertTrue(uses.startswith("actions/create-github-app-token@") or "courseauto.ops" in (s.get("run") or ""),
                                        f"{p.name}:{jid}:{s.get('name')} gets a secret")
        self.assertEqual(seen, {"course-ops": PRIVILEGED_ENV, "mentor-page": PRIVILEGED_ENV, "add-student": ADMIN_ENV})

    def test_only_prepare_gets_the_grade_jobs_token(self):
        """grade.yml: the read-only token reaches `prepare` (before the student's build runs) and
        nothing else; the checklist preview, written after the build, gets none and can't write
        (a student-side check run would only ever be the `github-actions` app's anyway)."""
        job = load(REAL_COURSE / ".github/workflows/grade.yml")["jobs"]["grade"]
        with_token = [s.get("id") or s.get("name") for s in job["steps"]
                      if "github.token" in yaml.safe_dump(s.get("env") or {})]
        self.assertEqual(with_token, ["prep"])
        preview = next(s for s in job["steps"] if "courseauto.grade preview" in (s.get("run") or ""))
        self.assertNotRegex(yaml.safe_dump(preview), r"token|secrets")
        self.assertNotIn("checks", job["permissions"])

    def test_ops_runs_python_without_the_working_directory_on_sys_path(self):
        steps = load(REAL_COURSE / ".github/workflows/course-ops.yml")["jobs"]["ops"]["steps"]
        run = next(s["run"] for s in steps if "courseauto.ops" in (s.get("run") or ""))
        self.assertIn("python -P -m courseauto.ops", run)

    def test_no_bot_token_anywhere(self):
        """The org-owner PAT is gone: nothing refers to it any more."""
        for p in COURSE_WF + TEMPLATE_WF + sorted((REAL_COURSE / "automation" / "courseauto").glob("*.py")):
            text = p.read_text(encoding="utf-8")
            if p.name == "mentor_setup.py":
                # names it only to refuse to run while the old org secret still exists
                self.assertIn('FORBIDDEN_ORG_SECRETS = ("COURSE_BOT_TOKEN", "ANTHROPIC_API_KEY")', text)
                self.assertNotRegex(text, r"environ[^\n]*COURSE_BOT_TOKEN")
                continue
            self.assertNotIn("COURSE_BOT_TOKEN", text, p.name)

    def test_app_token_permissions_are_explicit(self):
        """Every App token is minted with an explicit list of permissions (never the App's full
        set), and the grading App (`COURSE_APP_PRIVATE_KEY`) can never change workflow files,
        repo administration, secrets, or org members. Only the isolated `add-student` workflow
        uses the separate `STUDENT_ADMIN_APP_PRIVATE_KEY` for provisioning."""
        for p in COURSE_WF:
            for jid, job in load(p)["jobs"].items():
                for s in job.get("steps") or []:
                    if "create-github-app-token" in str(s.get("uses")):
                        w = s.get("with") or {}
                        perms = {k: v for k, v in w.items() if k.startswith("permission-")}
                        self.assertTrue(perms, f"{p.name}:{jid}")
                        self.assertNotIn("permission-secrets", perms, f"{p.name}:{jid}")
                        self.assertNotIn("permission-organization-administration", perms, f"{p.name}:{jid}")
                        if p.stem == "add-student":
                            self.assertIn("STUDENT_ADMIN_APP_PRIVATE_KEY", str(w.get("private-key") or ""))
                            self.assertNotIn("COURSE_APP_PRIVATE_KEY", str(w.get("private-key") or ""))
                            continue
                        for bad in ("permission-workflows", "permission-administration", "permission-members"):
                            self.assertNotIn(bad, perms, f"{p.name}:{jid}")


class ProvenanceRulesTest(unittest.TestCase):
    """courseauto.ops: what counts as the course's own runner, and what an artifact may contain."""

    def caller(self, name):
        text = (REAL_TEMPLATE / ".github" / "workflows" / f"{name}.yml").read_text(encoding="utf-8")
        return setup_student.fill_placeholders(text, "pulse-test", "frc-course")

    def test_the_template_callers_pass_and_any_change_to_what_runs_fails(self):
        from courseauto import ops
        for name in ("grade", "robot-run"):
            self.assertIsNone(ops.caller_problem(self.caller(name).encode(), f"{name}.yml", "pulse-test/frc-course", "v1"))
        good = self.caller("grade")
        bad = {
            "secrets: inherit": good + "    secrets: inherit\n",
            "another job": good + "  extra:\n    runs-on: ubuntu-latest\n    steps: [{run: echo}]\n",
            "another ref": good.replace("grade.yml@v1", "grade.yml@main"),
            "another course": good.replace("course-repo: pulse-test/frc-course", "course-repo: noa/frc-course"),
            "another version": good.replace("course-ref: v1", "course-ref: old"),
            "unknown input": good.replace("course-ref: v1}", "course-ref: v1, evil: x}"),
            "steps instead": "on: pull_request\njobs:\n  grade:\n    runs-on: ubuntu-latest\n    steps: [{run: echo}]\n",
            "not yaml": "jobs: [",
        }
        for why, text in bad.items():
            self.assertIsNotNone(ops.caller_problem(text.encode(), "grade.yml", "pulse-test/frc-course", "v1"), why)
        self.assertIsNotNone(ops.caller_problem(None, "grade.yml", "pulse-test/frc-course", "v1"))

    def test_artifact_paths(self):
        from courseauto import ops
        for ok in ("public/results.json", "public/graphs/0.1.2-spins.png", "gradle-public.log", "handoff.json"):
            self.assertTrue(ops.safe_rel(ok), ok)
        for bad in ("../x", "/etc/passwd", "a/../../b", "C:/x", "a\b", "", "a//b", "./a", ".", 5, None):
            self.assertFalse(ops.safe_rel(bad), bad)

    def test_ids_from_untrusted_json(self):
        from courseauto import ops
        self.assertEqual(ops.as_id(12), 12)
        for bad in (True, 0, -3, 1.5, "12", None, 2 ** 60):
            with self.assertRaises(ops.Rejected):
                ops.as_id(bad)

    def test_neutralize(self):
        self.assertEqual(common.neutralize("<!-- courseauto:state:v1 x --> @mentor"),
                         "&lt;!-- courseauto:state:v1 x --&gt; @\u200bmentor")
        self.assertEqual(common.neutralize("a@b.c and `x`"), "a@\u200bb.c and `x`")


class TokenHandlingTest(unittest.TestCase):
    def test_download_sends_the_token_only_to_github(self):
        seen = []

        def transport(method, url, headers, body):
            seen.append((url, headers.get("Authorization")))
            return 404, {}, b""
        for url in ("https://evil.example/x.png", "https://github.com.evil.example/x",
                    "https://objects.githubusercontent.com/x"):
            with self.assertRaises(common.CourseError):
                gh.download(url, "secret-token", transport=transport)
        self.assertTrue(all(auth is None for _, auth in seen), seen)
        seen.clear()
        with self.assertRaises(common.CourseError):
            gh.download("https://github.com/user-attachments/files/1/log.zip", "secret-token", transport=transport)
        self.assertEqual([a for _, a in seen], [None, "Bearer secret-token"])     # anonymous first
        with self.assertRaises(common.CourseError):
            gh.download("http://github.com/x", "t", transport=transport)

    def test_redirects_drop_credentials_across_hosts(self):
        h = gh._NoCrossHostAuth()
        req = urllib.request.Request("https://github.com/user-attachments/files/1/log.zip",
                                     headers={"Authorization": "Bearer secret", "User-Agent": "x"})
        same = h.redirect_request(req, None, 302, "Found", {}, "https://github.com/other")
        self.assertEqual(same.get_header("Authorization"), "Bearer secret")
        other = h.redirect_request(req, None, 302, "Found", {}, "https://objects.githubusercontent.com/signed?x=1")
        self.assertIsNone(other.get_header("Authorization"))
        self.assertIsNone(h.redirect_request(req, None, 302, "Found", {}, "http://github.com/plain"))

    def test_attachment_urls(self):
        ok = ["https://github.com/user-attachments/assets/abc", "https://private-user-images.githubusercontent.com/1/x.png"]
        bad = ["http://github.com/user-attachments/assets/abc", "https://evil.example/a.png", "https://user@github.com/x",
               "https://github.com:8443/x", "file:///etc/passwd", "javascript:alert(1)"]
        self.assertTrue(all(gh.is_attachment_url(u) for u in ok))
        self.assertFalse(any(gh.is_attachment_url(u) for u in bad))


class OutputInjectionTest(unittest.TestCase):
    def test_multiline_values_cannot_inject_outputs(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "out"
            out.write_text("")
            old = os.environ.get("GITHUB_OUTPUT")
            os.environ["GITHUB_OUTPUT"] = str(out)
            try:
                common.set_output("sha", "abc\n__EOF__\nok=true\nghadelimiter_x")
                common.set_output("ok", "false")
            finally:
                if old is None:
                    del os.environ["GITHUB_OUTPUT"]
                else:
                    os.environ["GITHUB_OUTPUT"] = old
            from wfrun import _parse_env_file
            outs = _parse_env_file(out)
        self.assertEqual(outs["ok"], "false")
        self.assertEqual(outs["sha"], "abc\n__EOF__\nok=true\nghadelimiter_x")

    def test_robot_sha_must_be_a_commit_id(self):
        calls = []
        ok = lambda s: calls.append(s) or True
        meta = {"real": {"RuntimeType": "kRoboRIO2", "GitDirty": "0"}}
        for sha in ("main", "HEAD~1", "--output=/tmp/x", "abc\nok=true", "../../x", ""):
            meta["real"]["GitSHA"] = sha
            self.assertEqual(robot_run.check_metadata(meta, ok)[1]["status"], "fail", sha)
        self.assertEqual(calls, [])                      # never even asked GitHub about them
        meta["real"]["GitSHA"] = "0123456789abcdef0123456789abcdef01234567"
        self.assertEqual(robot_run.check_metadata(meta, ok)[1]["status"], "pass")

    def test_proof_images_only_from_github(self):
        text = ("![a](https://github.com/user-attachments/assets/1) ![b](http://169.254.169.254/latest/meta-data) "
                "<img src=\"https://evil.example/x.png\">")
        self.assertEqual([u for u in review.image_urls(text) if gh.is_attachment_url(u)],
                         ["https://github.com/user-attachments/assets/1"])


class AuditRegressionTest(unittest.TestCase):
    def test_pr_only_rejects_chapter_swap(self):
        from courseauto import grade
        state = {"view": {"chapter": "0.1", "commit": "abc123", "checks": []}}
        with self.assertRaises(common.CourseError):
            grade.view_from_state(state, "1.2", "abc123")
        v = grade.view_from_state(state, "0.1", "abc123")
        self.assertEqual(v["chapter"], "0.1")

    def test_pr_only_cannot_pass_event_mode(self):
        from courseauto import event
        from courseauto.chapters import Course
        ch = Course(REAL_COURSE).chapter("5.3")
        state = {"event": {"startedAt": "2027-01-10T10:00:00Z", "minutes": 10, "failure": "dead-arm-sensor"}}
        view = {"build": {"ok": True}, "checks": [{"id": "5.3.2-arm", "status": "pass"}]}
        res_pr_only = event.evaluate(state, view, ch, "2027-01-10T10:02:00Z", pr_only=True)
        self.assertEqual(res_pr_only["status"], "fail")
        self.assertNotIn("passedAt", state["event"])
        res_real = event.evaluate(state, view, ch, "2027-01-10T10:02:00Z", pr_only=False)
        self.assertEqual(res_real["status"], "pass")

    def test_safe_extract_enforces_actual_cumulative_size(self):
        import io, zipfile
        from courseauto import ops
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            zf.writestr("a.txt", b"x" * 600)
            zf.writestr("b.txt", b"y" * 600)
        old = ops.MAX_UNZIPPED
        ops.MAX_UNZIPPED = 1000
        try:
            with tempfile.TemporaryDirectory() as d:
                with self.assertRaises(ops.Rejected):
                    ops.safe_extract(buf.getvalue(), Path(d))
        finally:
            ops.MAX_UNZIPPED = old

    def test_pro_merge_does_not_say_done(self):
        from courseauto import materials
        from courseauto.chapters import Course
        c = Course(REAL_COURSE)
        _, _, notes = materials.plan_unlock(c, "pro", True, "en", {"unlocked": ["0.1", "pro"], "merged": []})
        self.assertEqual(notes, [])

    def test_mentor_page_skips_unreachable_repo(self):
        import datetime as dt
        from courseauto import mentor_page
        from courseauto.chapters import Course
        class BrokenReader:
            def prs(self, repo):
                raise gh.GitHubError(404, "GET", f"/repos/{repo}/pulls", "Not Found")
            def progress(self, repo):
                return {}
        roster = {"org": "test-org", "students": [{"github": "missing", "name": "Missing"}]}
        rows, _ = mentor_page.collect(BrokenReader(), roster, Course(REAL_COURSE), dt.datetime(2027, 1, 15, tzinfo=dt.timezone.utc))
        self.assertEqual(len(rows), 1)
        self.assertIn("repo unreachable", rows[0].flags)


if __name__ == "__main__":
    unittest.main()
