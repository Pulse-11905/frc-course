import base64
import json
import unittest

from helpers import FILLED_BODY_12, RESULTS, course

from courseauto import grade, materials, review, reviewers, state as st, summary
from courseauto.common import load_yaml_text
from fakes import FakeGitHub

REPO = "test-org/noa-robot"


def pr_payload(number=7, body=FILLED_BODY_12, ref="ch1_2", sha="abc1234def5678900000000000000000000000000",
               merged=False, labels=()):
    return {"number": number, "body": body, "head": {"ref": ref, "sha": sha}, "draft": False,
            "merged": merged, "user": {"login": "noa"}, "labels": [{"name": l} for l in labels],
            "updated_at": "2027-02-01T12:00:00Z", "html_url": f"https://github.com/{REPO}/pull/{number}"}


class GradeTest(unittest.TestCase):
    def run_report(self, fake, hidden=True, run_id=1, files=None, bot=None):
        c = course()
        view = grade.build_view(c, "1.2", str(RESULTS / "public"), str(RESULTS / "hidden") if hidden else None)
        files = files if files is not None else [{"filename": "src/main/java/frc/robot/subsystems/arm/ArmControl.java"}]
        commits = [{"sha": "a" * 40, "commit": {"message": "Add kG"}, "parents": [{}]}]
        return grade.report(fake.client(), repo=REPO, pr_number=7, course=c, chapter_id="1.2", lang="en",
                            view=view, dirs={"public": str(RESULTS / "public"), "hidden": str(RESULTS / "hidden")},
                            pr=pr_payload(), files=files, commits=commits, run_id=run_id,
                            at="2027-02-01T12:00:00Z", docs_base=None, bot=bot,
                            course_repo="test-org/course", mentor="mentor-user")

    def test_report_end_to_end(self):
        fake = FakeGitHub()
        botfake = FakeGitHub()
        body, failed, state = self.run_report(fake, bot=botfake.client())
        self.assertTrue(failed)
        comments = fake.comments[(REPO, 7)]
        self.assertEqual(len(comments), 1)
        self.assertEqual(comments[0]["body"], body)
        # graphs (all checks) and logs (failing/unsure/error only) on the orphan grader-assets branch
        assets = fake.branch_files(REPO, grade.ASSETS_BRANCH)
        self.assertIn("7/1/hidden/graphs/1.2.2-hold.png", assets)
        self.assertIn("7/1/hidden/logs/hold45-s4711.wpilog", assets)
        self.assertIn("7/1/public/logs/deploy-s1.wpilog", assets)
        self.assertNotIn("7/1/public/logs/hold45-s1.wpilog", assets)        # passing check: no log
        head = fake.refs[(REPO, grade.ASSETS_BRANCH)]
        self.assertEqual(fake.commits[head]["parents"], [])                  # orphan
        self.assertIn("https://raw.githubusercontent.com/test-org/noa-robot/grader-assets/7/1/hidden/graphs/1.2.2-hold.png", body)
        self.assertIn("https://github.com/test-org/noa-robot/raw/grader-assets/7/1/hidden/logs/hold45-s4711.wpilog", body)
        # unsure: public smooth fail outranks hidden unsure here, so no alert
        self.assertEqual(botfake.issues.get("test-org/course", []), [])
        self.assertEqual(st.pushes(state), 1)
        # second run on a new commit updates the same comment; assets branch grows with a parent
        _, _, state2 = self.run_report(fake, run_id=2)
        self.assertEqual(len(fake.comments[(REPO, 7)]), 1)
        self.assertEqual(fake.commits[fake.refs[(REPO, grade.ASSETS_BRANCH)]]["parents"], [head])
        self.assertEqual(len(state2["runs"]), 2)

    def test_unsure_alerts_mentor_once(self):
        fake, botfake = FakeGitHub(), FakeGitHub()
        c = course()
        view = grade.build_view(c, "1.2", str(RESULTS / "hidden"), None)   # hidden as the only set: has unsure
        kw = dict(repo=REPO, pr_number=7, course=c, chapter_id="1.2", lang="en",
                  dirs={"public": str(RESULTS / "hidden")}, pr=pr_payload(), files=[], commits=[],
                  run_id=1, at="2027-02-01T12:00:00Z", bot=botfake.client(), course_repo="test-org/course",
                  mentor="mentor-user")
        grade.report(fake.client(), view=view, **kw)
        issues = botfake.issues["test-org/course"]
        self.assertEqual(len(issues), 1)
        self.assertIn("@mentor-user", issues[0]["body"])
        self.assertIn("1.2.3-smooth", issues[0]["body"])
        self.assertEqual(issues[0]["labels"][0]["name"], "grader-unsure")
        view = grade.build_view(c, "1.2", str(RESULTS / "hidden"), None)
        grade.report(fake.client(), view=view, **kw)
        self.assertEqual(len(botfake.issues["test-org/course"]), 1)       # already notified

    def test_preview_is_the_report_without_github(self):
        """The grade run's own Summary shows the checklist the course will post: same lines, push
        count and hint lines, minus graph/log links and the state marker; nothing is written."""
        import re
        c = course()
        fake = FakeGitHub()
        files = [{"filename": "src/main/java/frc/robot/subsystems/arm/ArmControl.java"},
                 {"filename": "src/main/java/frc/robot/Robot.java"}]
        commits = [{"sha": "a" * 40, "commit": {"message": "Add kG"}, "parents": [{}]}]
        self.run_report(fake, run_id=1, files=files)               # an earlier push on this PR
        state = st.decode(fake.comments[(REPO, 7)][0]["body"])
        before = json.dumps(state, sort_keys=True)
        pr = dict(pr_payload(), head={"ref": "ch1_2", "sha": "b" * 40})
        view = dict(grade.build_view(c, "1.2", str(RESULTS / "public"), str(RESULTS / "hidden")), commit="b" * 40)
        body, failed = grade.preview(c, "1.2", "en", view, pr, files, commits, state, "2027-02-01T13:00:00Z", 2)
        self.assertEqual(json.dumps(state, sort_keys=True), before)        # the caller's state untouched
        fake2 = FakeGitHub()
        fake2.comments[(REPO, 7)] = [dict(fake.comments[(REPO, 7)][0])]
        view2 = dict(grade.build_view(c, "1.2", str(RESULTS / "public"), str(RESULTS / "hidden")), commit="b" * 40)
        posted, failed2, _ = grade.report(
            fake2.client(), repo=REPO, pr_number=7, course=c, chapter_id="1.2", lang="en", view=view2,
            dirs={"public": str(RESULTS / "public"), "hidden": str(RESULTS / "hidden")}, pr=pr, files=files,
            commits=commits, run_id=2, at="2027-02-01T13:00:00Z", commit_assets=False)
        self.assertEqual(failed, failed2)
        self.assertNotIn("courseauto:state", body)
        self.assertIn("push `2`", body)
        self.assertIn("Robot.java", body)                                   # the PR checks ran on the files
        self.assertEqual(body.splitlines(), st.strip(posted).splitlines())
        self.assertIsNone(re.search(r"\[(graph|log)\]\(", body))
        self.assertEqual(len(fake.comments[(REPO, 7)]), 1)                 # preview wrote nothing

    def test_when_the_hidden_set_runs(self):
        """R31: public on every grade run; hidden only when the PR is ready for review (not a draft
        when the run starts; the API wins over the payload) and the run grades code. (grade.yml
        then also waits for a public set with no ✗.)"""
        for action, draft, want in [("opened", False, True), ("opened", True, False),
                                    ("synchronize", False, True), ("synchronize", True, False),
                                    ("ready_for_review", False, True), ("reopened", False, True),
                                    ("edited", False, False), ("labeled", False, False), (None, False, False)]:
            self.assertEqual(grade.runs_hidden(action, draft), want, (action, draft))
        import tempfile
        from localgh import FakeNetwork, cli, offline
        c = course()
        for payload_draft, api_draft, want in [(True, False, "true"), (False, True, "false"),
                                               (True, None, "false"), (False, None, "true")]:
            fake = FakeGitHub()
            pr = dict(pr_payload(), draft=payload_draft)
            if api_draft is not None:
                fake.pulls[(REPO, 7)] = dict(pr, draft=api_draft)
            with tempfile.TemporaryDirectory() as d, offline(FakeNetwork(fake)):
                code, out, _, log = cli(grade.main, ["prepare", "--course-root", str(c.root), "--student-root", d],
                                        event={"action": "synchronize", "pull_request": pr}, repo=REPO)
            self.assertEqual((code, out["run_hidden"]), (0, want), (payload_draft, api_draft, log))

    def test_public_only_results_are_never_green(self):
        """R31: course-ops posts success only for a result that includes the hidden set (or a chapter
        that has none); otherwise action_required, which a required check counts as not passed
        (unlike neutral and skipped, which GitHub, and the fake, count as passed)."""
        from courseauto import ops
        c = course()
        self.assertTrue(ops.has_hidden_set(c.chapter("1.2")))
        self.assertFalse(ops.has_hidden_set(c.chapter("5.3")))           # the fixture's 5.3 has none
        pub = {"sets": ["public"]}
        self.assertTrue(ops.needs_hidden(c.chapter("1.2"), pub))
        self.assertFalse(ops.needs_hidden(c.chapter("1.2"), {"sets": ["public", "hidden"]}))
        self.assertFalse(ops.needs_hidden(c.chapter("5.3"), pub))
        self.assertEqual(ops.WAITING_CONCLUSION, "action_required")
        fake = FakeGitHub()
        from courseauto import setup_student
        fake.rulesets[REPO] = [setup_student.ruleset_body(None)]
        for conclusion, passes in (("success", True), ("neutral", True), ("skipped", True),
                                   ("action_required", False), ("failure", False)):
            fake.check_runs[REPO] = [{"name": ops.CHECK_NAME, "head_sha": "a" * 40, "conclusion": conclusion,
                                      "app": {"id": 1}}]
            self.assertEqual(fake.required_checks_pass(REPO, "a" * 40), passes, conclusion)
        self.assertEqual(set(ops.CHECK_TITLES), {"en", "he"})
        self.assertTrue(all(set(t) == set(ops.CHECK_TITLES["en"]) for t in ops.CHECK_TITLES.values()))

    def test_build_failure_from_gradle_log(self):
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            log = os.path.join(d, "gradle.log")
            with open(log, "w") as f:
                f.write("Arm.java:3: error: cannot find symbol\n")
            view = grade.build_view(course(), "1.2", os.path.join(d, "missing"), None, log, None, "abc")
            self.assertFalse(view["build"]["ok"])
            self.assertIn("cannot find symbol", view["build"]["message"])

    def test_description_edit_reuses_last_run(self):
        fake = FakeGitHub()
        outside = [{"filename": "src/main/java/frc/robot/Robot.java"}]
        self.run_report(fake, hidden=False, files=outside)
        state = st.decode(fake.comments[(REPO, 7)][0]["body"])
        self.assertIn("src/main/java/frc/robot/Robot.java", state["view"]["contract"]["allowedFilesViolations"])
        view = grade.view_from_state(state, "1.2", "abc1234def5678900000000000000000000000000")
        self.assertEqual(view["contract"]["allowedFilesViolations"], [])      # grader's own findings only
        self.assertNotIn("prChecks", view)
        c = course()
        body, failed, state2 = grade.report(
            fake.client(), repo=REPO, pr_number=7, course=c, chapter_id="1.2", lang="en", view=view, dirs={},
            pr=pr_payload(), files=[], commits=[], run_id=2, at="2027-02-01T12:05:00Z", commit_assets=False)
        self.assertEqual(st.pushes(state2), 1)                                 # same commit: same push
        self.assertNotIn("restore this file", body)
        self.assertIn("[graph](https://raw.githubusercontent.com", body)      # links kept from the last run
        from courseauto.common import CourseError
        with self.assertRaises(CourseError):
            grade.view_from_state(st.new_state("1.2"), "1.2", None)

    def test_detect_chapter(self):
        c = course()
        self.assertEqual(grade.detect_chapter(c, "<!-- courseauto:chapter=1.1 -->", "ch1_2", {}), "1.1")
        self.assertEqual(grade.detect_chapter(c, "", "noa/ch1_2-control", {}), "1.2")
        self.assertEqual(grade.detect_chapter(c, "", "m1", {}), "M1")
        self.assertEqual(grade.detect_chapter(c, "", "pro-foc", {}), "pro")
        self.assertEqual(grade.detect_chapter(c, "", "work", {"unlocked": ["0.1", "1.1"], "merged": ["0.1"]}), "1.1")
        self.assertEqual(grade.detect_chapter(c, None, None, None), "0.1")

    def test_baseline_is_the_materials_commit(self):
        """A baselineGraphs chapter's baseline is the commit on the PR's base that delivered its
        materials (not the student's later commits, not an earlier chapter's)."""
        import os
        import shutil
        import subprocess
        import tempfile
        from pathlib import Path
        if not shutil.which("git"):
            self.skipTest("git not installed")
        c = course()
        with tempfile.TemporaryDirectory() as d:
            env = dict(os.environ, GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t@example.com",
                       GIT_COMMITTER_NAME="t", GIT_COMMITTER_EMAIL="t@example.com")

            def git(*a):
                return subprocess.run(["git", *a], cwd=d, capture_output=True, text=True, env=env, check=True)

            def commit(path, text, msg):
                p = Path(d) / path
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(text, encoding="utf-8")
                git("add", "-A")
                git("commit", "-q", "-m", msg)
                return git("rev-parse", "HEAD").stdout.strip()

            git("init", "-q", "-b", "main")
            commit("README.md", "x", "template")
            arm = "src/main/java/frc/robot/subsystems/arm/"
            commit(arm + "ArmConfig.java", "1.1", "Unlock chapter 1.1")
            mats = commit(arm + "ArmControl.java", "stub", "Unlock chapter 1.2")
            base = commit(".github/pull_request_template.md", "t", "Record course progress")
            git("checkout", "-q", "-b", "ch1_2")
            commit(arm + "ArmControl.java", "student", "Hold the arm with kG")
            self.assertEqual(grade.find_baseline(c, "1.2", d, base), mats)
            self.assertEqual(grade.find_baseline(c, "1.2", d, None), git("rev-parse", "HEAD").stdout.strip())
            self.assertIsNone(grade.find_baseline(c, "1.1", d, base))      # no baselineGraphs
            self.assertIsNone(grade.find_baseline(c, "1.2", d, "f" * 40))  # unknown base
        self.assertEqual(grade.materials_paths(c, "1.2"),
                         ["src/main/java/frc/robot/subsystems/arm/ArmControl.java"])


class MaterialsTest(unittest.TestCase):
    def test_plan_unlock(self):
        c = course()
        files, prog, notes = materials.plan_unlock(c, "1.1", False, "en", {"unlocked": ["0.1", "1.1"], "merged": ["0.1"]})
        self.assertIn("src/main/java/frc/robot/subsystems/arm/ArmControl.java", files)
        self.assertEqual(files[".github/pull_request_template.md"], b"<!-- courseauto:chapter=1.2 -->\nOwn template for 1.2\n")
        delivered = prog.pop("delivered")            # the delivery record (courseauto.updates)
        self.assertEqual(set(delivered), {p for p in files if materials.is_course_file(p)})
        self.assertEqual(prog, {"unlocked": ["0.1", "1.1", "1.2"], "merged": ["0.1", "1.1"]})
        self.assertIn("Chapter `1.2` (Control on the motor) is unlocked", notes[0])
        # generated template when the materials don't ship one
        files, _, _ = materials.plan_unlock(c, "0.1", False, "he", {})
        tpl = files[".github/pull_request_template.md"].decode()
        self.assertIn("<!-- courseauto:chapter=1.1 -->", tpl)
        self.assertIn('dir="rtl"', tpl)

    def test_hebrew_template_from_materials(self):
        import shutil, tempfile
        from pathlib import Path
        from courseauto.chapters import Course
        src = Path(__file__).parent / "fixtures" / "course"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "course"
            shutil.copytree(src, root)
            he = root / "chapters" / "ch1_2" / "materials" / ".github" / "pull_request_template.he.md"
            he.write_text("<!-- courseauto:chapter=1.2 -->\nתבנית\n", encoding="utf-8")
            c = Course(root)
            files, _, _ = materials.plan_unlock(c, "1.1", False, "he", {})
            self.assertIn("תבנית", files[".github/pull_request_template.md"].decode())
            self.assertNotIn(materials.PR_TEMPLATE_HE, files)
            files, _, _ = materials.plan_unlock(c, "1.1", False, "en", {})
            self.assertIn("Own template for 1.2", files[".github/pull_request_template.md"].decode())
            self.assertNotIn(materials.PR_TEMPLATE_HE, files)

    def test_pro_and_unbuilt(self):
        c = course()
        files, prog, notes = materials.plan_unlock(c, "1.4", True, "en", {})
        self.assertEqual(prog["unlocked"][-2:], ["pro", "1.5"])
        self.assertEqual(len(notes), 2)
        self.assertTrue(all("isn't published yet" in n for n in notes))
        self.assertEqual(set(files), {materials.PROGRESS})

    def test_unlock_commits_once(self):
        fake = FakeGitHub()
        fake.seed_branch(REPO, "main", {"README.md": b"hi", materials.PROGRESS: b"unlocked: ['0.1', '1.1']\nmerged: ['0.1']\n"})
        bot = fake.client()
        sha, notes = materials.unlock(bot, REPO, course(), "1.1", False, "en")
        self.assertIsNotNone(sha)
        files = fake.branch_files(REPO, "main")
        self.assertIn("src/main/java/frc/robot/subsystems/arm/ArmControl.java", files)
        self.assertEqual(files["README.md"], b"hi")
        self.assertEqual(fake.commits[sha]["message"], "Unlock chapter 1.2")
        prog = load_yaml_text(files[materials.PROGRESS].decode())
        self.assertEqual(prog["merged"], ["0.1", "1.1"])
        sha2, _ = materials.unlock(bot, REPO, course(), "1.1", False, "en")   # idempotent
        self.assertIsNone(sha2)


class SummaryTest(unittest.TestCase):
    def test_render(self):
        c = course()
        s = st.new_state("1.2")
        s["view"] = {"checks": [{"id": "1.2.2-hold", "status": "pass", "graphUrl": "https://raw/g.png"}]}
        s["hints"] = {"1.2.3-smooth": 2}
        s["pushLog"] = [["a", 1], ["b", 0]]
        body = summary.render(c.chapter("1.2"), s, "en")
        self.assertIn("### Chapter 1.2 done — Control on the motor", body)
        self.assertIn("**What you proved:** Your arm holds", body)
        self.assertIn("[graph](https://raw/g.png)", body)
        self.assertIn("`1.2.3-smooth`: up to hint 2", body)
        self.assertIn("**Pushes:** `2` (`1` with a ✗)", body)
        self.assertNotIn("On robot", body)
        m1 = summary.render(c.chapter("M1"), st.new_state("M1"), "he", on_robot=True)
        self.assertIn("`on-robot:M1`", m1)
        self.assertIn('dir="rtl"', m1)
        self.assertIn("not yet", summary.render(c.chapter("M1"), st.new_state("M1"), "en", on_robot=False))


class ReviewersTest(unittest.TestCase):
    def test_rotation_rules(self):
        h = []
        self.assertIsNone(reviewers.pick_reviewer("noa", [], h))
        self.assertIsNone(reviewers.pick_reviewer("noa", ["noa"], h))               # never self
        self.assertEqual(reviewers.pick_reviewer("noa", ["dan", "lior"], h, ["noa", "dan", "lior"]), "dan")
        # fewest reviews first
        h = [{"author": "x", "reviewer": "dan", "at": "2027-01-01"}]
        self.assertEqual(reviewers.pick_reviewer("noa", ["dan", "lior"], h), "lior")
        # never the same pair twice in a row
        h = [{"author": "noa", "reviewer": "lior", "at": "2027-01-02"},
             {"author": "x", "reviewer": "dan", "at": "2027-01-01"}]
        self.assertEqual(reviewers.pick_reviewer("noa", ["dan", "lior"], h), "dan")
        self.assertIsNone(reviewers.pick_reviewer("noa", ["lior"], h))
        # tie on counts -> least recently assigned
        h = [{"author": "a", "reviewer": "dan", "at": "2027-01-05"}, {"author": "b", "reviewer": "lior", "at": "2027-01-01"}]
        self.assertEqual(reviewers.pick_reviewer("noa", ["dan", "lior"], h), "lior")

    def test_assign_flow(self):
        fake = FakeGitHub()
        roster = {"org": "test-org", "students": [{"github": "noa", "language": "he"},
                                                  {"github": "dan", "language": "en"},
                                                  {"github": "lior", "language": "en"}]}
        fake.seed_branch("test-org/noa-robot", "main", {materials.PROGRESS: b"merged: ['0.1', '1.1', '1.2']\n"})
        fake.seed_branch("test-org/dan-robot", "main", {materials.PROGRESS: b"merged: ['0.1', '1.1', '1.2']\nreviews: [{chapter: '1.1', reviewer: lior, at: '2027-01-01'}]\n"})
        fake.seed_branch("test-org/lior-robot", "main", {materials.PROGRESS: b"merged: ['0.1', '1.1']\n"})
        pr = pr_payload(number=3, merged=True)
        r = reviewers.assign(fake.client(), roster=roster, repo="test-org/noa-robot", pr=pr, course=course(),
                             chapter_id="1.2", at="2027-02-01T00:00:00Z")
        self.assertEqual(r, "dan")
        self.assertEqual(fake.requested_reviewers, [("test-org/noa-robot", 3, ["dan"])])
        self.assertIn("@dan", fake.comments[("test-org/noa-robot", 3)][0]["body"])
        self.assertIn("Are units in names or types?", fake.comments[("test-org/noa-robot", 3)][0]["body"])
        prog = load_yaml_text(fake.branch_files("test-org/noa-robot", "main")[materials.PROGRESS].decode())
        self.assertEqual(prog["reviews"][0]["reviewer"], "dan")
        # nobody eligible
        r = reviewers.assign(fake.client(), roster=roster, repo="test-org/lior-robot", pr=pr_payload(number=4, merged=True),
                             course=course(), chapter_id="1.1", at="t")
        self.assertIn(r, ("noa", "dan"))
        r = reviewers.assign(fake.client(), roster={"org": "test-org", "students": roster["students"][:1]},
                             repo="test-org/noa-robot", pr=pr_payload(number=5, merged=True), course=course(),
                             chapter_id="1.2", at="t")
        self.assertIsNone(r)
        self.assertIn("ודגימה שבועית של המנטור", fake.comments[("test-org/noa-robot", 5)][0]["body"])
        self.assertIn("AI review plus the mentor's weekly sample", reviewers.comment_body(None, course().chapter("1.2"), "en"))


PNG = (RESULTS / "public" / "graphs" / "1.2.2-hold.png").read_bytes()


class ReviewTest(unittest.TestCase):
    def fake_api(self, answer, capture):
        def transport(method, url, headers, body):
            capture.append((url, headers, json.loads(body)))
            resp = {"type": "message", "stop_reason": "end_turn",
                    "content": [{"type": "thinking", "thinking": ""}, {"type": "text", "text": json.dumps(answer)}]}
            return 200, {}, json.dumps(resp).encode()
        return transport

    def test_request_shape_and_privacy(self):
        ch = course().chapter("1.2")
        proof = review.scrub("@dan said Noa's arm in test-org/noa-robot sags. See https://x.y/z", ["Noa", "noa-robot", "test-org/noa-robot"])
        self.assertNotIn("Noa", proof)
        self.assertNotIn("noa-robot", proof)
        self.assertNotIn("@dan", proof)
        self.assertNotIn("https://", proof)
        self.assertEqual(review.scrub("Dan saw danger", ["Dan"]), "[name] saw danger")
        body = review.build_proof_request(ch, proof, [("image/png", PNG)], "he")
        self.assertEqual(body["model"], "claude-opus-5-5")
        self.assertEqual(body["system"][-1]["cache_control"], {"type": "ephemeral"})
        self.assertIn("Hebrew", body["system"][0]["text"])
        self.assertIn("Arm/PositionDegrees", body["system"][1]["text"])
        img = body["messages"][0]["content"][0]
        self.assertEqual(img["source"]["media_type"], "image/png")
        self.assertEqual(base64.b64decode(img["source"]["data"]), PNG)
        self.assertEqual(body["output_config"]["format"]["type"], "json_schema")
        self.assertNotIn("temperature", body)
        self.assertNotIn("thinking", body)

    def test_proof_flow(self):
        fake = FakeGitHub()
        cap = []
        ans = {"right_signals": "yes", "explains_cause": "no", "nothing_unexplained": "yes", "revise": True,
               "comment": "Your graph shows the stall at `2.1 s`. What is the Talon doing during it?"}
        pr = pr_payload(merged=True)
        status = review.proof_flow(fake.client(), REPO, pr, course().chapter("1.2"), "en", "sk-test", ["noa", "Noa"],
                                   transport=self.fake_api(ans, cap), fetch=lambda u: PNG)
        self.assertEqual(status, "revise")
        url, headers, sent = cap[0]
        self.assertEqual(url, "https://api.anthropic.com/v1/messages")
        self.assertEqual(headers["anthropic-version"], "2023-06-01")
        self.assertEqual(headers["x-api-key"], "sk-test")
        dumped = json.dumps(sent)
        self.assertNotIn("noa", dumped.lower().replace("anomal", ""))
        self.assertNotIn("test-org", dumped)
        c = fake.comments[(REPO, 7)][0]["body"]
        self.assertIn("AI advice on your proof", c)
        self.assertIn("What is the Talon doing", c)
        self.assertIn("Does the text say what differs, and why? no", c)
        self.assertEqual(fake.labels[(REPO, 7)], ["revise-suggested"])

    def test_no_key_and_empty_proof(self):
        fake = FakeGitHub()
        ch = course().chapter("1.2")
        self.assertEqual(review.proof_flow(fake.client(), REPO, pr_payload(merged=True), ch, "en", None, []), "skipped")
        self.assertEqual(fake.comments, {})
        empty = pr_payload(merged=True, body="<!-- courseauto:proof -->\n<!-- courseauto:ai -->")
        self.assertEqual(review.proof_flow(fake.client(), REPO, empty, ch, "en", "k", []), "empty")

    def test_should_review(self):
        self.assertTrue(review.should_review_proof({"action": "closed", "pull_request": {"merged": True}}))
        self.assertFalse(review.should_review_proof({"action": "closed", "pull_request": {"merged": False}}))
        old = FILLED_BODY_12
        new = FILLED_BODY_12.replace("holds during the stall", "holds during the 100 ms stall")
        ev = {"action": "edited", "changes": {"body": {"from": old}},
              "pull_request": {"merged": True, "body": new, "labels": [{"name": "revise"}]}}
        self.assertTrue(review.should_review_proof(ev))
        ev["pull_request"]["labels"] = []
        self.assertFalse(review.should_review_proof(ev))
        ev["pull_request"]["labels"] = [{"name": "revise"}]
        ev["pull_request"]["body"] = old.replace("- [x] explanations", "- [ ] explanations")   # proof unchanged
        self.assertFalse(review.should_review_proof(ev))

    def test_peer_review(self):
        fake = FakeGitHub()
        fake.review_comments[(REPO, 7, 99)] = [{"path": "A.java", "line": 3, "body": "units?"},
                                               {"path": "A.java", "line": None, "original_line": None, "body": "general"}]
        cap = []
        status = review.peer_flow(fake.client(), REPO, pr_payload(), {"id": 99, "user": {"login": "dan"}, "body": "LGTM"},
                                  course().chapter("1.2"), "en", "k", ["dan"],
                                  transport=self.fake_api({"comment": "You asked about units on line 3.", "covers_checklist": False}, cap))
        self.assertEqual(status, "thin")
        c = fake.comments[(REPO, 7)][0]["body"]
        self.assertIn("lineComments=1 ok=false", c)
        self.assertIn("has 1 comment(s) tied to code lines", c)
        self.assertNotIn("dan", json.dumps(cap[0][2]))
        self.assertEqual(review.peer_flow(fake.client(), REPO, pr_payload(), {"id": 1, "user": {"login": "noa"}},
                                          course().chapter("1.2"), "en", None, []), "self")

    def test_render_hebrew_and_refusal(self):
        body, revise = review.render_proof_advice({"right_signals": "yes", "explains_cause": "yes",
                                                   "nothing_unexplained": "yes", "revise": False, "comment": "טוב"}, "he")
        self.assertFalse(revise)
        self.assertIn('dir="rtl"', body)
        self.assertIn("אין שינויים מוצעים", body)
        from courseauto.common import CourseError
        with self.assertRaises(CourseError):
            review.parse_answer({"stop_reason": "refusal", "content": []})


def utc(hhmmss: str, day: str = "2027-02-01") -> float:
    import datetime as dt
    return dt.datetime.fromisoformat(f"{day}T{hhmmss}+00:00").timestamp()


class OpsPollTest(unittest.TestCase):
    """course-ops' polling schedule (courseauto.ops: poll_until, poll_loop): how long a run polls,
    how often, and that GitHub's 5-minute schedule then covers every minute without cancelling."""

    def test_until(self):
        from courseauto import ops
        self.assertEqual(ops.poll_until(utc("10:02:30"), cycle=5, overlap=4), utc("10:09:00"))
        self.assertEqual(ops.poll_until(utc("10:09:20"), cycle=5, overlap=4), utc("10:14:00"))
        self.assertEqual(ops.poll_until(utc("10:02:30"), minutes=0), utc("10:02:30"))     # one pass
        self.assertEqual(ops.poll_until(utc("10:02:30"), minutes=4), utc("10:06:30"))
        hours = ops.parse_hours("13-19")
        self.assertEqual(ops.poll_until(utc("14:03:00"), cycle=5, class_hours=hours, class_cycle=30), utc("14:34:00"))
        self.assertEqual(ops.poll_until(utc("12:59:00"), cycle=5, class_hours=hours, class_cycle=30), utc("13:04:00"))
        # never past the App token's hour
        self.assertEqual(ops.poll_until(utc("10:00:10"), cycle=120, overlap=4), utc("10:50:10"))
        wrap = ops.parse_hours("6-8, 22-2")
        self.assertTrue(all(ops.in_hours(wrap, utc(t)) for t in ("06:00:00", "07:59:59", "22:00:00", "01:30:00")))
        self.assertFalse(any(ops.in_hours(wrap, utc(t)) for t in ("08:00:00", "02:00:00", "13:00:00")))
        for bad in ("13", "13-25", "1pm-3pm", "13-19;20-21"):
            with self.assertRaises(Exception):
                ops.parse_hours(bad)

    def test_interval_scales_with_the_roster(self):
        from courseauto import ops
        self.assertEqual([ops.auto_interval(n) for n in (1, 6, 8, 20, 60)], [10, 10, 10, 24, 72])
        # what a full hour of passes costs stays within the budget at any roster size
        for n in (1, 6, 20, 60, 200):
            self.assertLessEqual(n * 3600 / ops.auto_interval(n), ops.LIST_BUDGET)

    def simulate(self, *, cycle=0, minutes=0, class_cycle=0, class_hours="", delays=lambda k: 0, setup=40,
                 hours=6):
        """GitHub's side: a cron tick every 5 min (each possibly late), one concurrency group with
        cancel-in-progress false (one run, at most one waiting; a newer waiting run cancels the
        older one); a started run polls from `setup` seconds after its start until poll_until.
        Returns (polling intervals, cancelled runs)."""
        from courseauto import ops
        hrs = ops.parse_hours(class_hours)
        t0 = utc("08:00:00")
        ticks = sorted(t0 + k * 300 + delays(k) for k in range(hours * 12))
        running_until, pending, cancelled, polls = None, None, 0, []

        def start(at):
            begin = at + setup
            end = ops.poll_until(begin, minutes=minutes, cycle=cycle, overlap=4, class_hours=hrs,
                                 class_cycle=class_cycle)
            polls.append((begin, end))
            return end
        for t in ticks:
            while running_until is not None and pending is not None and running_until <= t:
                running_until, pending = start(running_until), None
            if running_until is not None and running_until <= t:
                running_until = None
            if running_until is None:
                running_until = start(t)
            else:
                cancelled += pending is not None
                pending = t
        return polls, cancelled

    @staticmethod
    def gaps(polls):
        return [b[0] - a[1] for a, b in zip(polls, polls[1:])]

    def test_schedule_covers_every_minute_without_cancelling(self):
        late = lambda k: (k * 97) % 211                      # cron up to 3.5 min late, irregularly
        polls, cancelled = self.simulate(cycle=5)
        self.assertEqual(cancelled, 0)
        self.assertEqual(max(self.gaps(polls)), 40)           # only each new run's own setup
        polls, cancelled = self.simulate(cycle=5, delays=late)
        self.assertEqual(cancelled, 0)
        self.assertEqual(max(self.gaps(polls)), 40)
        # the old schedule (4 minutes from each start): a 1-minute gap every 5 minutes on time,
        # and more than 2 minutes with the same late cron
        old, _ = self.simulate(minutes=4)
        self.assertEqual(min(self.gaps(old)), 60)
        old, _ = self.simulate(minutes=4, delays=late)
        self.assertGreater(max(self.gaps(old)), 120)

    def test_class_hours_keep_one_runner(self):
        polls, cancelled = self.simulate(cycle=5, class_cycle=30, class_hours="9-11")
        long_runs = [p for p in polls if p[1] - p[0] > 20 * 60]
        self.assertGreaterEqual(len(long_runs), 3)              # 09:00-11:00 in half-hour runs
        self.assertGreater(cancelled, 0)                       # waiting 5-minute runs replaced
        self.assertLessEqual(max(self.gaps(polls)), 40)

    def test_loop_rechecks_a_finishing_run_and_backs_off_when_throttled(self):
        from courseauto import ops

        class FakeOps:
            def __init__(self):
                self.calls, self.waiting, self.throttled = [], set(), False
                self.finishing_until = 7.0       # the repo's artifact's run completes at t=7

            def poll_once(self, only=None, repos=None):
                self.calls.append((now[0], None if repos is None else list(repos)))
                self.waiting = {"o/noa-robot"} if now[0] < self.finishing_until else set()
                return [("o/noa-robot", "course-grade", 1, "graded")] if now[0] >= self.finishing_until \
                    and not any(c[0] >= self.finishing_until for c in self.calls[:-1]) else []
        now = [0.0]

        def sleep(s):
            now[0] += s
        f = FakeOps()
        done, passes = ops.poll_loop(f, None, 30.0, 10.0, clock=lambda: now[0], sleep=sleep)
        self.assertEqual([c[0] for c in f.calls], [0.0, 5.0, 10.0, 20.0])
        self.assertEqual(f.calls[1][1], ["o/noa-robot"])        # a quick look at that repo only
        self.assertEqual((len(done), passes), (1, 4))
        # GitHub throttles: the next full pass waits a minute, with no quick looks meanwhile
        f2 = FakeOps()
        f2.finishing_until = 1e9
        now[0] = 0.0
        orig = f2.poll_once

        def throttled(only=None, repos=None):
            r = orig(only, repos)
            f2.throttled = True
            return r
        f2.poll_once = throttled
        ops.poll_loop(f2, None, 100.0, 10.0, clock=lambda: now[0], sleep=sleep)
        self.assertEqual([c[0] for c in f2.calls], [0.0, 60.0])

    def test_unfinished_runs_are_kept_and_looked_at_again(self):
        from courseauto import ops
        fake = FakeGitHub()
        fake.add_run(REPO, {"id": 5, "status": "in_progress", "event": "pull_request"}, {"course-grade": b"zip"})
        o = ops.Ops(fake.client(), RESULTS.parent / "course", {"org": "test-org", "students": [
            {"github": "noa"}, {"github": "dan"}]}, course_repo="test-org/course")
        self.assertEqual(o.poll_once(), [])
        self.assertEqual(o.waiting, {REPO})
        self.assertEqual(len(fake.artifacts[REPO]), 1)                       # kept
        fake.auth.clear()
        o.poll_once(repos=sorted(o.waiting))
        self.assertEqual([p for m, p, _ in fake.auth if p.endswith("/actions/artifacts")],
                         [f"/repos/{REPO}/actions/artifacts"])               # only that repo


if __name__ == "__main__":
    unittest.main()
