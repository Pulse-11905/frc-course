import datetime as dt
import io
import os
import tempfile
import unittest
import zipfile
from pathlib import Path

from helpers import COURSE, REAL_TEMPLATE, TEMPLATE, course

from courseauto import assemble, calibrate, mentor_page, robot_run, setup_student, similarity, state as st, wpilog
from courseauto.common import CourseError
from fakes import FakeGitHub


def robot_log(runtime="kRoboRIO2", sha="1234567890abcdef", dirty="All changes committed", prefix="/RealMetadata/"):
    w = wpilog.Writer("AdvantageKit")
    for k, v in (("RuntimeType", runtime), ("GitSHA", sha), ("GitDirty", dirty), ("ProjectName", "robot")):
        w.start(prefix + k, "string", ts=0)
        w.append(prefix + k, v, ts=0)
    w.start("/Arm/PositionDegrees", "double", '{"source":"AK"}')
    for i in range(5):
        w.append("/Arm/PositionDegrees", 10.0 * i, ts=20_000 * i)
    w.start("/Arm/Ok", "boolean")
    w.append("/Arm/Ok", True, ts=1)
    w.start("/Names", "string[]")
    w.append("/Names", ["a", "bé"], ts=2)
    w.start("/Ints", "int64[]")
    w.append("/Ints", [1, -2, 3], ts=3)
    return w.bytes()


class WpilogTest(unittest.TestCase):
    def test_spec_examples(self):
        # header with no extra string, from datalog.adoc
        self.assertEqual(wpilog.Writer().bytes(), bytes.fromhex("5750494c4f47000100000000"))
        # "an integer entry (ID=1) value 3 at timestamp 1 second" = 14 bytes, header 0x20
        rec = wpilog._record(1, 1_000_000, (3).to_bytes(8, "little"))
        self.assertEqual(rec, bytes.fromhex("200108" "40420f" "0300000000000000"))
        # start control record for int64 entry "test", ID=1: 32 bytes
        w = wpilog.Writer()
        w.start("test", "int64", ts=1_000_000)
        self.assertEqual(w.bytes()[12:], bytes.fromhex(
            "20001a40420f" "00" "01000000" "04000000" "74657374" "05000000" "696e743634" "00000000"))

    def test_round_trip(self):
        log = wpilog.read_bytes(robot_log())
        self.assertEqual(log.extra_header, "AdvantageKit")
        self.assertEqual(log.last("/RealMetadata/GitSHA"), "1234567890abcdef")
        self.assertEqual([v for _, v in log.values("/Arm/PositionDegrees")], [0.0, 10.0, 20.0, 30.0, 40.0])
        self.assertEqual(log.values("/Arm/PositionDegrees")[-1][0], 80_000)
        self.assertEqual(log.entries["/Arm/PositionDegrees"].metadata, '{"source":"AK"}')
        self.assertIs(log.last("/Arm/Ok"), True)
        self.assertEqual(log.last("/Names"), ["a", "bé"])
        self.assertEqual(log.last("/Ints"), [1, -2, 3])
        self.assertEqual(log.find("GitSHA"), ["/RealMetadata/GitSHA"])
        # filtering and truncated tails
        only = wpilog.read_bytes(robot_log(), names={"/Arm/Ok"})
        self.assertEqual(list(only.data), ["/Arm/Ok"])
        data = robot_log()
        cut = wpilog.read_bytes(data[:-5])
        self.assertNotIn("/Ints", cut.data)
        with self.assertRaises(wpilog.WpilogError):
            wpilog.read_bytes(b"NOTALOG000000")

    def test_finish_and_set_metadata(self):
        w = wpilog.Writer()
        w.start("x", "double")
        w.append("x", 1.5, 10)
        import struct
        w.buf += wpilog._record(0, 11, bytes([2]) + struct.pack("<I", 1) + struct.pack("<I", 2) + b"{}")
        w.finish("x", 12)
        w.buf += wpilog._record(1, 13, struct.pack("<d", 9.0))    # after finish: ignored
        log = wpilog.read_bytes(w.bytes())
        self.assertEqual(log.values("x"), [(10, 1.5)])
        self.assertEqual(log.entries["x"].metadata, "{}")


class RobotRunTest(unittest.TestCase):
    BODY = ("### Milestone\n\nM1\n\n### Log (zipped)\n\n[log.zip](https://github.com/user-attachments/files/123/log.zip)\n\n"
            "### Notes\n\n_No response_")

    def test_parse_form(self):
        self.assertEqual(robot_run.parse_form(self.BODY),
                         {"milestone": "M1", "log_url": "https://github.com/user-attachments/files/123/log.zip"})
        self.assertEqual(robot_run.parse_form("nothing")["milestone"], None)

    def test_zip_and_metadata(self):
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w") as z:
            z.writestr("logs/akit_26-01-01.wpilog", robot_log())
            z.writestr("readme.txt", "x")
        name, data = robot_run.extract_wpilog(buf.getvalue())
        self.assertEqual(name, "akit_26-01-01.wpilog")
        meta = robot_run.metadata(wpilog.read_bytes(data))
        self.assertEqual(meta["real"]["RuntimeType"], "kRoboRIO2")
        checks = robot_run.check_metadata(meta, lambda sha: sha == "1234567890abcdef")
        self.assertEqual([c["status"] for c in checks], ["pass", "pass", "pass"])
        with self.assertRaises(CourseError):
            robot_run.extract_wpilog(b"not a zip")

    def test_metadata_failures(self):
        sim = robot_run.metadata(wpilog.read_bytes(robot_log(runtime="kSimulation", dirty="Uncommitted changes")))
        c = {x["id"]: x["status"] for x in robot_run.check_metadata(sim, lambda s: False)}
        self.assertEqual(c, {"real": "fail", "sha": "fail", "clean": "fail"})
        replay = robot_run.metadata(wpilog.read_bytes(robot_log(prefix="ReplayMetadata/")))
        self.assertEqual(replay["real"], {})
        self.assertEqual(robot_run.check_metadata(replay, lambda s: True)[0]["status"], "fail")
        no_slash = robot_run.metadata(wpilog.read_bytes(robot_log(prefix="RealMetadata/", dirty="0")))
        self.assertTrue(all(x["status"] == "pass" for x in robot_run.check_metadata(no_slash, lambda s: True)))

    def test_sha_on_main_and_render(self):
        fake = FakeGitHub()
        fake.compare[("o/r", "abc")] = "ahead"
        fake.compare[("o/r", "def")] = "diverged"
        f = robot_run.sha_on_main_api(fake.client(), "o/r")
        self.assertTrue(f("abc"))
        self.assertFalse(f("def"))
        self.assertFalse(f("999"))
        meta_ok = [{"id": "real", "status": "pass", "value": "kRoboRIO2"},
                   {"id": "sha", "status": "pass", "value": "1234567890abcdef"},
                   {"id": "clean", "status": "pass", "value": "0"}]
        behavior = {"build": {"ok": True}, "checks": [{"id": "M1.1-arm", "status": "pass", "value": 1.2,
                                                      "limit": 3.0, "comparator": "<=", "unit": "deg"}]}
        body, ok = robot_run.render("M1", meta_ok, behavior, "en", course())
        self.assertTrue(ok)
        self.assertIn("`on-robot:M1`", body)
        self.assertIn("Arm self-test — `1.2 deg` (limit `≤ 3.0 deg`)", body)
        body, ok = robot_run.render("M1", meta_ok, None, "he")
        self.assertFalse(ok)                       # no behavior results: no mark
        self.assertIn('dir="rtl"', body)
        behavior["checks"][0]["status"] = "fail"
        self.assertFalse(robot_run.render("M1", meta_ok, behavior, "en", course())[1])


JAVA_A = """
+++ b/src/main/java/frc/robot/subsystems/arm/Arm.java
@@
+  // hold the arm with gravity compensation
+  public void hold(double angleDegrees) {
+    double kG = 0.31; /* tuned */
+    motor.setControl(request.withPosition(angleDegrees / 360.0).withFeedForward(kG * Math.cos(Math.toRadians(angleDegrees))));
+    Logger.recordOutput("Arm/SetpointDegrees", angleDegrees);
+    if (angleDegrees > 90) { angleDegrees = 90; }
+    for (int i = 0; i < 3; i++) { counter++; }
+  }
+  public void stow() { hold(0.0); Logger.recordOutput("Arm/Stowed", true); }
+++ b/README.md
+ this line is not java
"""
JAVA_A_RENAMED = (JAVA_A.replace("hold", "keep").replace("kG", "gravityVolts").replace("0.31", "0.4")
                  .replace("// hold the arm", "// my own comment"))
JAVA_B = """
+++ b/src/main/java/frc/robot/subsystems/arm/Arm.java
+  private final TalonFX leader = new TalonFX(10);
+  private final StatusSignal<Angle> position = leader.getPosition();
+  public Command deploy() {
+    return run(() -> leader.setControl(mm.withPosition(DEPLOY))).until(this::atGoal).withName("Deploy");
+  }
+  public boolean atGoal() { return Math.abs(position.getValueAsDouble() - goal) < TOLERANCE; }
"""


class SimilarityTest(unittest.TestCase):
    def test_normalization(self):
        self.assertNotIn("not java", similarity.added_lines(JAVA_A))
        toks = similarity.tokens('double kG = 0.31; // c\n String s = "x";')
        self.assertEqual(toks, ["double", "ID", "=", "N", ";", "ID", "ID", "=", "S", ";"])

    def test_renamed_copy_is_flagged_different_code_is_not(self):
        flags = similarity.compare({"noa": JAVA_A, "dan": JAVA_A_RENAMED, "lior": JAVA_B})
        self.assertEqual([(f["a"], f["b"]) for f in flags], [("dan", "noa")])
        self.assertGreaterEqual(flags[0]["score"], similarity.THRESHOLD)
        a = similarity.shingles(similarity.tokens(similarity.added_lines(JAVA_A)))
        b = similarity.shingles(similarity.tokens(similarity.added_lines(JAVA_B)))
        self.assertLess(similarity.jaccard(a, b), 0.2)
        self.assertEqual(similarity.compare({"x": "+++ b/A.java\n+int a;", "y": "+++ b/A.java\n+int a;"}), [])


class FakeReader:
    def __init__(self, now):
        self.now = now
        d = lambda days: (now - dt.timedelta(days=days)).isoformat()
        self.data = {
            "test-org/noa-robot": {
                "prs": [{"number": 1, "state": "closed", "merged_at": d(20), "body": "<!-- courseauto:chapter=0.1 -->", "labels": [], "html_url": "u1"},
                        {"number": 2, "state": "closed", "merged_at": d(3), "body": "<!-- courseauto:chapter=1.1 -->",
                         "labels": [{"name": "revise-suggested"}], "html_url": "u2"},
                        {"number": 3, "state": "open", "merged_at": None, "created_at": d(2), "body": "<!-- courseauto:chapter=1.2 -->",
                         "labels": [{"name": "need help"}], "html_url": "u3"}],
                "progress": {"unlocked": ["0.1", "1.1", "1.2"], "merged": ["0.1", "1.1"]},
                "states": {3: {"pushLog": [["a", 1]] * 5, "hints": {"x": 3}, "hintLog": [{}, {}, {}],
                               "lastPushAt": d(1), "chapter": "1.2"}},
                "robot": [], "diffs": {1: JAVA_A, 2: JAVA_A}},
            "test-org/dan-robot": {
                "prs": [{"number": 1, "state": "closed", "merged_at": d(30), "body": "<!-- courseauto:chapter=0.1 -->", "labels": [], "html_url": "v1"},
                        {"number": 2, "state": "closed", "merged_at": d(12), "body": "", "head": {"ref": "ch1_1"}, "labels": [], "html_url": "v2"}],
                "progress": {"unlocked": ["0.1", "1.1", "1.2"], "merged": ["0.1", "1.1"]},
                "states": {}, "robot": ["on-robot:M1"], "diffs": {1: JAVA_A_RENAMED, 2: JAVA_B}},
            "test-org/lior-robot": {"prs": [], "progress": {}, "states": {}, "robot": [], "diffs": {}},
        }

    def prs(self, repo):
        return self.data[repo]["prs"]

    def checklist_state(self, repo, number):
        s = self.data[repo]["states"].get(number)
        if s is None:
            return None
        full = st.new_state()
        full.update(s)
        return full

    def progress(self, repo):
        return self.data[repo]["progress"]

    def robot_labels(self, repo):
        return self.data[repo]["robot"]

    def diff(self, repo, number):
        return self.data[repo]["diffs"][number]

    def open_issues(self, repo, label):
        return [{"title": "Grader unsure: test-org/noa-robot#3", "html_url": "u9"}]


class MentorPageTest(unittest.TestCase):
    def test_warning_rules(self):
        w = mentor_page.warnings(days_on=9, hours=2, days_since_push=1, hint_max=3, streak=4)
        self.assertEqual(w, {"days": True, "inactive": False, "hint3": True, "streak": True})
        w = mentor_page.warnings(days_on=2, hours=2, days_since_push=7, hint_max=1, streak=3)
        self.assertEqual(w, {"days": False, "inactive": True, "hint3": False, "streak": False})
        self.assertFalse(mentor_page.warnings(7.0, 2, None, 0, 0)["days"])       # exactly 2× is not over
        self.assertTrue(mentor_page.warnings(7.1, 2, None, 0, 0)["days"])

    def test_collect_and_render(self):
        now = dt.datetime(2027, 2, 1, tzinfo=dt.timezone.utc)
        import yaml
        roster = yaml.safe_load((COURSE / "roster.yml").read_text(encoding="utf-8"))
        rows, queue = mentor_page.collect(FakeReader(now), roster, course(), now)
        by = {r.github: r for r in rows}
        noa, dan, lior = by["noa"], by["dan"], by["lior"]
        self.assertEqual(noa.chapter, "1.2")
        self.assertAlmostEqual(noa.days_on, 3, places=3)
        self.assertEqual((noa.pushes, noa.bad, noa.streak, noa.hint_max), (5, 5, 5, 3))
        self.assertTrue(noa.warn["hint3"] and noa.warn["streak"])
        self.assertIn("need help", noa.flags)
        self.assertIn("revise? (1.1)", noa.flags)
        self.assertEqual(dan.chapter, "1.2")
        self.assertAlmostEqual(dan.days_on, 12, places=3)
        self.assertTrue(dan.warn["days"] and dan.warn["inactive"])
        self.assertEqual(dan.on_robot, ["M1"])
        self.assertEqual(lior.chapter, "0.1")
        self.assertEqual([p["chapter"] for p in queue["proofs"]], ["1.1"])
        self.assertEqual(queue["revise"][0]["url"], "u2")
        self.assertEqual(queue["similar"][0]["chapter"], "0.1")
        self.assertEqual(queue["unsure"][0]["url"], "u9")
        build = mentor_page.build_status(course(), rows)
        self.assertEqual(build["builtThrough"], "1.2")
        self.assertEqual(build["furthest"], "1.2")
        self.assertEqual(build["ahead"], 0)
        html = mentor_page.render_html(rows, queue, build, now)
        self.assertIn('<a href="https://github.com/test-org/noa-robot">Noa</a>', html)
        self.assertIn('<td class="warn">3 ⚠</td>', html)
        self.assertIn("12, inactive 12 ⚠", html)
        self.assertIn("M1 ✓", html)
        self.assertIn("worth a look", html)
        self.assertIn("The build is <b>0</b> chapter(s) ahead.", html)
        weekly = mentor_page.render_weekly(rows, queue, build, now, "https://o.github.io/c/mentor/")
        self.assertIn("| Noa | 1.2 | 3 | 5 / 5 ⚠ | 3 ⚠ |", weekly)
        self.assertIn("- [ ] grader unsure: u9", weekly)

    def test_html_escapes(self):
        now = dt.datetime(2027, 2, 1, tzinfo=dt.timezone.utc)
        row = mentor_page.Row(github="x", name="<script>", repo="o/x-robot")
        html = mentor_page.render_html([row], {k: [] for k in ("proofs", "revise", "similar", "unsure", "checkins", "needHelp")},
                                       {"builtCount": 0, "total": 30, "ahead": None}, now)
        self.assertNotIn("<script>", html)


class SetupStudentTest(unittest.TestCase):
    ROSTER = "# comment kept\norg: o\ncourseRepo: course\ntemplateRepo: robot-template\nstudentTeam: s\nbotTeam: b\nstudents:\n"

    def test_roster_append_keeps_comments(self):
        new = setup_student.add_to_roster_text(self.ROSTER, "noa-k", "נועה", "he", False, "2027-01-10")
        self.assertTrue(new.startswith("# comment kept"))
        import yaml
        data = yaml.safe_load(new)
        self.assertEqual(data["students"][0]["name"], "נועה")
        with self.assertRaises(CourseError):
            setup_student.add_to_roster_text(new, "NOA-K", "x", "en", False, "d")
        new2 = setup_student.add_to_roster_text(self.ROSTER.replace("students:\n", "students: []\n"), "a", "A", "en", True, "d")
        self.assertTrue(yaml.safe_load(new2)["students"][0]["pro"])

    def test_dry_run_calls(self):
        import yaml
        dry = setup_student.DryRun()
        import contextlib
        with contextlib.redirect_stdout(io.StringIO()):
            repo = setup_student.setup(dry, yaml.safe_load(self.ROSTER), github="noa-k", name="Noa", language="he", pro=True,
                                       course=course())
        self.assertEqual(repo, "o/noa-k-robot")
        paths = [(c[0], c[1]) for c in dry.calls]
        self.assertIn(("POST", "/repos/o/robot-template/generate"), paths)
        self.assertIn(("PUT", "/repos/o/noa-k-robot/collaborators/noa-k"), paths)
        self.assertIn(("PUT", "/orgs/o/teams/s/repos/o/noa-k-robot"), paths)
        rules = next(c[2] for c in dry.calls if c[1] == "/repos/o/noa-k-robot/rulesets")
        types = [r["type"] for r in rules["rules"]]
        self.assertIn("pull_request", types)
        pr_rule = next(r for r in rules["rules"] if r["type"] == "pull_request")
        self.assertEqual(pr_rule["parameters"]["allowed_merge_methods"], ["merge"])
        rsc = next(r for r in rules["rules"] if r["type"] == "required_status_checks")
        self.assertEqual(rsc["parameters"]["required_status_checks"], [{"context": "course / grade"}])
        commit = next(c for c in dry.calls if c[0] == "COMMIT")
        self.assertIn("course.yml", commit[2])
        self.assertIn(".github/workflows/grade.yml", commit[2])
        self.assertIn(".github/pull_request_template.md", commit[2])
        settings = next(c[2] for c in dry.calls if c[0] == "PATCH")
        self.assertFalse(settings["allow_squash_merge"])

    def test_course_yml_and_placeholders(self):
        import yaml
        y = yaml.safe_load(setup_student.course_yml('Noa "K"', "he", True))
        self.assertEqual(y, {"name": 'Noa "K"', "language": "he", "pro": True})
        self.assertEqual(setup_student.fill_placeholders("uses: COURSE_ORG/COURSE_REPO/.github/x@v1", "org", "c"),
                         "uses: org/c/.github/x@v1")
        with self.assertRaises(CourseError):
            setup_student.setup(setup_student.DryRun(), yaml.safe_load(self.ROSTER), github="bad name!", name="x",
                                language="en", pro=False)

    def test_real_template_course_yml_parses(self):
        p = REAL_TEMPLATE / "course.yml"
        if p.exists():
            import yaml
            y = yaml.safe_load(p.read_text(encoding="utf-8"))
            self.assertIn(y["language"], ("en", "he"))


class AssembleTest(unittest.TestCase):
    def test_start_reference_wrong(self):
        c = course()
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "s"
            applied = assemble.assemble(c, TEMPLATE, "1.2", "start", out)
            self.assertEqual(applied, ["template", "0.1 materials", "0.1 reference", "1.1 materials", "1.1 reference",
                                       "1.2 materials"])
            arm = out / "src/main/java/frc/robot/subsystems/arm/ArmControl.java"
            self.assertIn("control stub", arm.read_text())
            self.assertIn("void run()", (out / "src/main/java/frc/robot/subsystems/indexer/Indexer.java").read_text())
            self.assertTrue((out / ".github/pull_request_template.md").exists())
            self.assertTrue((out / "build.gradle").exists())
            with self.assertRaises(CourseError):
                assemble.assemble(c, TEMPLATE, "1.2", "start", out)            # not empty
            assemble.assemble(c, TEMPLATE, "1.2", "reference", out, force=True)
            self.assertIn("reference", arm.read_text())
            assemble.assemble(c, TEMPLATE, "1.2", "start", out, wrong="missing-kg", force=True)
            self.assertIn("no kG", arm.read_text())
            self.assertFalse((out / "WRONG.yml").exists())
            self.assertFalse((out / "README.md").exists())

    def test_git_template_leaves_out_ignored_files(self):
        import shutil, subprocess
        if not shutil.which("git"):
            self.skipTest("git not installed")
        with tempfile.TemporaryDirectory() as d:
            tpl = Path(d) / "tpl"
            shutil.copytree(TEMPLATE, tpl)
            (tpl / ".gitignore").write_text("ctre_sim/\nlogs/\n")
            env = dict(os.environ, GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t@e", GIT_COMMITTER_NAME="t",
                       GIT_COMMITTER_EMAIL="t@e")
            subprocess.run(["git", "init", "-q"], cwd=tpl, check=True)
            subprocess.run(["git", "add", "-A"], cwd=tpl, check=True, env=env)
            subprocess.run(["git", "commit", "-qm", "t"], cwd=tpl, check=True, env=env)
            (tpl / "ctre_sim").mkdir()
            (tpl / "ctre_sim" / "TalonFX - 010 - 0 - ext.dat").write_bytes(b"sim state")
            (tpl / "logs").mkdir()
            (tpl / "logs" / "a.wpilog").write_bytes(b"x")
            (tpl / "NewFile.java").write_text("class X {}")      # new, not ignored: kept
            out = Path(d) / "s"
            assemble.assemble(course(), tpl, "0.1", "start", out)
            self.assertFalse((out / "ctre_sim").exists())
            self.assertFalse((out / "logs").exists())
            self.assertTrue((out / "NewFile.java").exists())
            self.assertTrue((out / "build.gradle").exists())
            self.assertFalse((out / ".git").exists())

    def test_errors(self):
        c = course()
        with tempfile.TemporaryDirectory() as d:
            with self.assertRaisesRegex(CourseError, "chapter 1.3 .* isn't written yet"):
                assemble.assemble(c, TEMPLATE, "1.5", "start", Path(d) / "x")
            with self.assertRaisesRegex(CourseError, "no wrong solution 'nope'.*missing-kg, no-motion-magic"):
                assemble.layers(c, "1.2", "start", "nope")
            with self.assertRaisesRegex(CourseError, "template repo not found"):
                assemble.assemble(c, Path(d) / "none", "1.2", "start", Path(d) / "y")
        self.assertEqual(assemble.wrong_names(c, "1.2"), ["missing-kg", "no-motion-magic"])
        self.assertEqual(assemble.wrong_meta(c, "1.2", "missing-kg"), {"fails": ["1.2.2-hold"], "pattern": "missing-kg"})


def fake_results(values: dict, seed):
    checks = []
    for cid, (status, value) in values.items():
        checks.append({"id": cid, "status": status, "value": value, "seed": seed})
    return {"schema": 1, "chapter": "1.2", "set": "hidden", "graderVersion": "1.2.0",
            "build": {"ok": True}, "checks": checks}


class CalibrateTest(unittest.TestCase):
    def test_propose_limit(self):
        lim, notes = calibrate.propose_limit("<=", [0.30, 0.34, 0.40], [1.5, 1.9])
        self.assertEqual(lim, 0.45)                         # max 0.40 + max(0.5*0.10, 0.04)
        self.assertEqual(notes, [])
        lim, notes = calibrate.propose_limit("<=", [0.3, 1.0], [1.2])
        self.assertAlmostEqual(lim, 1.1)                    # squeezed to the midpoint
        self.assertIn("squeezed", notes[0])
        lim, notes = calibrate.propose_limit("<=", [0.3, 1.3], [1.2])
        self.assertIsNone(lim)
        self.assertIn("overlap", notes[0])
        lim, _ = calibrate.propose_limit(">=", [10.0, 11.0], [2.0])
        self.assertEqual(lim, 9.0)
        self.assertEqual(calibrate.propose_limit("==", [1, 1], []), (None, []))

    def test_analyze_and_calibrate_with_fake_runner(self):
        c = course()
        ref_vals = {"1.2.2-hold": [0.30, 0.36], "1.2.3-smooth": [1.0, 1.4], "1.2.3-cmd": [1, 1]}

        asked = []

        def runner(repo, chapter, set_, seed, out, checks=None):
            src = (repo / "src/main/java/frc/robot/subsystems/arm/ArmControl.java").read_text()
            i = 0 if seed == 11 else 1
            if "no kG" in src:
                vals = {"1.2.2-hold": ("fail", 2.0 + i), "1.2.3-smooth": ("pass", 1.2), "1.2.3-cmd": ("pass", 1)}
            elif "position only" in src:
                vals = {"1.2.2-hold": ("pass", 0.3), "1.2.3-smooth": ("fail", 5.0 + i), "1.2.3-cmd": ("pass", 1)}
            else:
                vals = {k: ("pass", v[i]) for k, v in ref_vals.items()}
            asked.append(("no kG" in src, "position only" in src, checks))
            # the grader grades only -Pchecks
            return fake_results({k: v for k, v in vals.items() if checks is None or k in checks}, seed)

        with tempfile.TemporaryDirectory() as d:
            rep = calibrate.calibrate(c, "1.2", runner, Path(d), TEMPLATE, runs=4, wrong_runs=2, log=lambda *_: None)
        self.assertTrue(rep["ok"], rep)
        self.assertEqual(rep["seeds"], [11, 22])
        hold = rep["checks"]["1.2.2-hold"]
        self.assertEqual(hold["reference"]["n"], 4)
        self.assertEqual(hold["proposedLimit"], 0.396)        # 0.36 + 10%
        self.assertTrue(hold["wrong"]["missing-kg"]["failedAll"])
        self.assertTrue(rep["wrong"]["no-motion-magic"]["ok"])
        self.assertEqual(rep["checks"]["1.2.3-cmd"]["proposedLimit"], 1.1)    # stepped: same value every run
        self.assertEqual(rep["checks"]["1.2.3-cmd"]["wrong"], {})
        # the reference grades every check; each wrong solution only what its WRONG.yml says it fails
        self.assertEqual({a[2] for a in asked if not a[0] and not a[1]}, {None})
        self.assertEqual({tuple(a[2]) for a in asked if a[0]}, {("1.2.2-hold",)})
        self.assertEqual({tuple(a[2]) for a in asked if a[1]}, {("1.2.3-smooth",)})

    def test_wrong_targets(self):
        ch = course().chapter("1.2")
        self.assertEqual(calibrate.wrong_targets(ch, ["1.2.3-smooth", "9.9-nope"]), ["1.2.3-smooth"])
        self.assertIsNone(calibrate.wrong_targets(ch, ["9.9-nope"]))     # nothing known: grade everything
        self.assertIsNone(calibrate.wrong_targets(ch, []))

    def test_analyze_failures(self):
        ch = course().chapter("1.2")
        ref = [fake_results({"1.2.2-hold": ("pass", 0.3), "1.2.3-smooth": ("fail", 3.5), "1.2.3-cmd": ("pass", 1)}, 11),
               fake_results({"1.2.2-hold": ("pass", 0.9), "1.2.3-smooth": ("pass", 1.0), "1.2.3-cmd": ("pass", 2)}, 11)]
        wrong = {"missing-kg": [fake_results({"1.2.2-hold": ("unsure", 0.8)}, 11)],
                 "no-motion-magic": [fake_results({"1.2.3-smooth": ("fail", 5.0)}, 11)]}
        fails = {"missing-kg": ["1.2.2-hold"], "no-motion-magic": ["1.2.3-smooth"]}
        rep = calibrate.analyze(ch, ref, wrong, fails)
        self.assertFalse(rep["ok"])
        probs = rep["checks"]
        self.assertTrue(any("reference not all-pass" in p for p in probs["1.2.3-smooth"]["problems"]))
        self.assertTrue(any("did not fail" in p for p in probs["1.2.2-hold"]["problems"]))
        self.assertTrue(any("overlap" in p and "stepped Talon model" in p for p in probs["1.2.2-hold"]["problems"]))
        self.assertTrue(any("not deterministic" in p for p in probs["1.2.3-cmd"]["problems"]))
        self.assertFalse(rep["wrong"]["missing-kg"]["ok"])
        self.assertTrue(rep["wrong"]["no-motion-magic"]["ok"])

    def test_plan_runs(self):
        self.assertEqual(calibrate.plan_runs([1, 2, 3], 5), [1, 2, 3, 1, 2])
        self.assertEqual(calibrate.plan_runs([1, 2, 3], 1), [1, 2, 3])


if __name__ == "__main__":
    unittest.main()
