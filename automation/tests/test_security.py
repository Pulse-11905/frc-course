"""Security checks on the workflows and on courseauto's handling of student-controlled input.

Static (every workflow file, course + template callers):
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


if __name__ == "__main__":
    unittest.main()
