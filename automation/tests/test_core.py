import unittest

from helpers import COURSE, REAL_COURSE, course, load_results, public_hidden_view  # noqa: F401

from courseauto import common, results, state as st
from courseauto.chapters import Course, docs_link, docs_url, normalize_id
from courseauto.common import CourseError


class CommonTest(unittest.TestCase):
    def test_glob(self):
        g = ["src/main/java/frc/robot/subsystems/arm/**", "build.gradle", "docs/*.md"]
        self.assertTrue(common.glob_match("src/main/java/frc/robot/subsystems/arm/Arm.java", g))
        self.assertTrue(common.glob_match("src/main/java/frc/robot/subsystems/arm/io/ArmIO.java", g))
        self.assertFalse(common.glob_match("src/main/java/frc/robot/Robot.java", g))
        self.assertTrue(common.glob_match("build.gradle", g))
        self.assertTrue(common.glob_match("docs/a.md", g))
        self.assertFalse(common.glob_match("docs/x/a.md", g))
        self.assertTrue(common.glob_match("a/b/c.txt", ["**/c.txt"]))
        self.assertTrue(common.glob_match("c.txt", ["**/c.txt"]))
        self.assertTrue(common.glob_match("proof/x.png", ["proof/"]))

    def test_fmt_num(self):
        self.assertEqual(common.fmt_num(0.31), "0.31")
        self.assertEqual(common.fmt_num(6.1), "6.1")
        self.assertEqual(common.fmt_num(1.0), "1.0")
        self.assertEqual(common.fmt_num(312.4), "312")
        self.assertEqual(common.fmt_num(12.34), "12.3")
        self.assertEqual(common.fmt_num(3), "3")
        self.assertEqual(common.fmt_num(None), "—")
        self.assertEqual(common.fmt_num([1.0, 2.5]), "1.0–2.5")

    def test_compare(self):
        self.assertTrue(common.compare(1, "<=", 1))
        self.assertFalse(common.compare(2, "<=", 1))
        self.assertTrue(common.compare(2, ">=", 1))
        self.assertTrue(common.compare(2, "in", [1, 3]))
        self.assertTrue(common.compare("a", "in", ["a", "b"]))

    def test_tr_and_code(self):
        self.assertEqual(common.tr({"en": "x", "he": "y"}, "he"), "y")
        self.assertEqual(common.tr({"en": "x"}, "he"), "x")
        self.assertEqual(common.code("a`b"), "`` a`b ``")


class ChaptersTest(unittest.TestCase):
    def test_real_order_matches_design(self):
        c = Course(REAL_COURSE)
        expected = ["0.1", "1.1", "1.2", "1.3", "1.4", "pro", "1.5", "1.6", "robot-prep", "M1", "1.7",
                    "2.1", "2.2", "2.3", "2.4", "2.5", "M2", "3.1", "3.2", "3.3", "M3",
                    "4.1", "4.2", "4.3", "4.4", "4.5", "M4", "5.1", "5.2", "5.3", "5.4"]
        self.assertEqual(c.ids, expected)
        self.assertEqual(len(c.core_ids()), 30)
        folders = {e["id"]: e["folder"] for e in c.order}
        self.assertEqual(folders["1.2"], "ch1_2")
        self.assertEqual(folders["robot-prep"], "robot_prep")
        self.assertEqual(folders["M3"], "m3")
        self.assertEqual(folders["pro"], "pro")
        for e in c.order:
            self.assertTrue(e["title"]["en"] and e["title"]["he"], e["id"])
            self.assertIn("hours", e)
            self.assertEqual(bool(e["milestone"]), e["id"].startswith("M"))
        # each core entry unlocks after the previous core entry
        core = c.core_ids()
        for prev, cur in zip(core, core[1:]):
            self.assertEqual(str(c.entry(cur)["unlock"]["after"]), prev)
        self.assertEqual(sum(c.entry(i)["hours"] for i in core), 40)
        self.assertEqual(c.next_chapters("1.4", pro=True), ["pro", "1.5"])
        self.assertEqual(c.next_chapters("1.4", pro=False), ["1.5"])
        self.assertFalse(c.is_blocking("pro"))
        self.assertEqual(c.next_chapters("5.4"), [])

    def test_fixture_chapter_and_missing(self):
        c = course()
        ch = c.chapter("1.2")
        self.assertTrue(ch.exists)
        self.assertEqual(ch.check("1.2.2-hold")["limit"], 1.0)
        self.assertEqual(ch.title("he"), "בקרה על המנוע")
        self.assertEqual([t["n"] for t in ch.pain_tasks()], [1])
        missing = c.chapter("1.3")
        self.assertFalse(missing.exists)
        self.assertEqual(missing.title("en"), "The IO seam and replay")
        self.assertEqual(c.existing(), ["0.1", "1.1", "1.2", "M1", "5.3"])
        with self.assertRaises(CourseError):
            c.chapter("9.9")

    def test_before_and_milestones(self):
        c = course()
        self.assertEqual(c.before("1.5"), ["0.1", "1.1", "1.2", "1.3", "1.4"])
        self.assertEqual(c.before("1.5", pro=True), ["0.1", "1.1", "1.2", "1.3", "1.4", "pro"])
        self.assertEqual(c.latest_milestone_before("5.3"), "M1")
        self.assertIsNone(c.latest_milestone_before("1.2"))

    def test_ids_and_links(self):
        self.assertEqual(normalize_id("m1"), "M1")
        self.assertEqual(normalize_id("PRO"), "pro")
        self.assertEqual(docs_url("https://x.io/course", "he", "ch1_2", "task-3"),
                         "https://x.io/course/he/chapters/ch1_2/#task-3")
        self.assertEqual(docs_link("https://x.io/c/", "en", "chapters/ch1_2.md#motion-magic"),
                         "https://x.io/c/chapters/ch1_2/#motion-magic")


class ResultsTest(unittest.TestCase):
    def test_load_and_validate(self):
        r = load_results("public")
        self.assertEqual(r["chapter"], "1.2")
        self.assertEqual(results.validate({"schema": 2}), ["schema 2 != 1", "missing chapter", "missing set",
                                                           "missing build", "missing checks"])

    def test_merge_shows_worse_hidden(self):
        v = public_hidden_view()
        by = {c["id"]: c for c in v["checks"]}
        self.assertEqual(by["1.2.2-hold"]["status"], "fail")
        self.assertEqual(by["1.2.2-hold"]["set"], "hidden")
        self.assertEqual(by["1.2.2-hold"]["publicStatus"], "pass")
        self.assertEqual(by["1.2.3-smooth"]["status"], "fail")     # public fail beats hidden unsure
        self.assertEqual(by["1.2.3-cmd"]["status"], "error")
        self.assertEqual(v["sets"], ["public", "hidden"])
        self.assertIn("FusedCANcoder", v["contract"]["proFeatures"])
        self.assertTrue(results.job_failed(v))

    def test_unsure_does_not_fail_job(self):
        v = {"build": {"ok": True}, "checks": [{"id": "a", "status": "unsure"}, {"id": "b", "status": "pass"}],
             "prChecks": [{"id": "c", "status": "fail", "blocking": False}]}
        self.assertFalse(results.job_failed(v))
        v["checks"].append({"id": "d", "status": "fail"})
        self.assertTrue(results.job_failed(v))

    def test_build_failure_synthesized(self):
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            log = os.path.join(d, "g.log")
            with open(log, "w") as f:
                f.write("> Task :compileJava\nArm.java:3: error: cannot find symbol\n* What went wrong:\nCompilation failed\n")
            r = results.load_or_build_failure(os.path.join(d, "none"), "1.2", "public", log)
            self.assertFalse(r["build"]["ok"])
            self.assertIn("cannot find symbol", r["build"]["message"])
            self.assertTrue(results.job_failed(r))

    def test_a_build_that_died_downloading_dependencies_is_transient(self):
        log = ("> Could not resolve org.eclipse.jgit:org.eclipse.jgit:6.7.0.\n"
               "   > Could not GET 'https://repo.maven.apache.org/maven2/x.pom'. Received status code 429 from "
               "server: Too Many Requests")
        failed = {"build": {"ok": False}}
        self.assertTrue(results.transient_resolution_failure(failed, log))
        self.assertTrue(results.transient_resolution_failure(failed, "Could not GET 'x'. Received status code 503"))
        self.assertFalse(results.transient_resolution_failure(failed, "Arm.java:3: error: cannot find symbol"))
        self.assertFalse(results.transient_resolution_failure({"build": {"ok": True}}, log))

    def test_hidden_set_waits_for_a_green_public_set(self):
        # grade.yml's public-green step: the hidden set runs on a ready PR only when the public has no ✗
        import contextlib, io, json, os, tempfile
        from unittest import mock
        from courseauto import checklist, grade
        from helpers import RESULTS
        with tempfile.TemporaryDirectory() as d:
            out = os.path.join(d, "out")
            for name, want in (("public", "false"), ("hidden", "false")):
                with mock.patch.dict(os.environ, {"GITHUB_OUTPUT": out}), contextlib.redirect_stdout(io.StringIO()):
                    grade.main(["public-green", "--course-root", str(COURSE), "--chapter", "1.2",
                                "--public", str(RESULTS / name)])
                with open(out, encoding="utf-8") as f:
                    self.assertTrue(f.read().strip().endswith("green=" + want), name)
                os.remove(out)
            green = os.path.join(d, "green")
            os.makedirs(green)
            r = load_results("public")
            r["checks"] = [dict(c, status="pass") for c in r["checks"]]
            r["regression"] = None
            with open(os.path.join(green, "results.json"), "w", encoding="utf-8") as f:
                json.dump(r, f)
            with mock.patch.dict(os.environ, {"GITHUB_OUTPUT": out}), contextlib.redirect_stdout(io.StringIO()):
                grade.main(["public-green", "--course-root", str(COURSE), "--chapter", "1.2", "--public", green])
            with open(out, encoding="utf-8") as f:
                self.assertTrue(f.read().strip().endswith("green=true"))
        # the checklist says why there is no hidden run
        v = results.merge(load_results("public"), None)
        body = checklist.render(dict(v, hiddenWaits=True), {}, course().chapter("1.2"), "en", include_state=False)
        self.assertIn("hidden scenarios haven't run yet", body)
        self.assertNotIn("hidden scenarios haven't run yet",
                         checklist.render(v, {}, course().chapter("1.2"), "en", include_state=False))


class StateTest(unittest.TestCase):
    def test_round_trip_and_survives_rerender(self):
        s = st.new_state("1.2")
        s["hints"]["x"] = 2
        s["view"] = {"checks": [{"id": "a", "stackTrace": "--> tricky -->", "status": "error"}]}
        body = "hello\n" + st.encode(s)
        back = st.decode(body)
        self.assertEqual(back["hints"], {"x": 2})
        self.assertEqual(back["view"]["checks"][0]["stackTrace"], "--> tricky -->")
        # visible text re-rendered: the marker is replaced, not duplicated
        s["hints"]["x"] = 3
        body2 = st.replace("new visible text\n" + st.encode(back), s)
        self.assertEqual(body2.count("courseauto:state:v1"), 1)
        self.assertEqual(st.decode(body2)["hints"]["x"], 3)
        self.assertIsNone(st.decode("no marker"))
        self.assertIsNone(st.decode("<!-- courseauto:state:v1 !!!notbase64 -->"))
        self.assertEqual(st.load(None, "1.2")["chapter"], "1.2")

    def test_record_run_counts(self):
        s = st.new_state("1.2")
        bad = {"build": {"ok": True}, "checks": [{"id": "a", "status": "fail"}, {"id": "b", "status": "pass"}]}
        good = {"build": {"ok": True}, "checks": [{"id": "a", "status": "pass"}, {"id": "b", "status": "pass"}]}
        st.record_run(s, bad, "sha1aaaaaa", "2027-01-01T00:00:00Z")
        st.record_run(s, bad, "sha1aaaaaa", "2027-01-01T00:01:00Z")   # same commit (hidden run): same push
        self.assertEqual(st.pushes(s), 1)
        self.assertEqual(st.failed_pushes(s, "a"), 1)
        st.record_run(s, bad, "sha2bbbbbb", "2027-01-02T00:00:00Z")
        self.assertEqual(st.failed_pushes(s, "a"), 2)
        self.assertEqual(st.fail_streak(s), 2)
        st.record_run(s, good, "sha3cccccc", "2027-01-03T00:00:00Z")
        self.assertEqual(st.fail_streak(s), 0)
        self.assertEqual((st.pushes(s), st.bad_pushes(s)), (3, 2))
        self.assertEqual(s["firstPushAt"], "2027-01-01T00:00:00Z")
        self.assertEqual(s["lastPushAt"], "2027-01-03T00:00:00Z")
        self.assertEqual(len(s["runs"]), 4)
        # a public pass then a hidden fail on the same commit marks that push bad
        st.record_run(s, bad, "sha3cccccc", "2027-01-03T00:05:00Z")
        self.assertEqual(st.fail_streak(s), 3)
        # round trip after all that
        self.assertEqual(st.decode(st.encode(s))["pushLog"], s["pushLog"])

    def test_record_run_keeps_history_fields(self):
        s = st.new_state("1.2")
        st.record_run(s, public_hidden_view(), "abc1234def", "2027-01-01T00:00:00Z", 77)
        run = s["runs"][-1]
        self.assertEqual(run["set"], "public+hidden")
        self.assertEqual(run["graderVersion"], "1.2.0")
        self.assertEqual(sorted(run["seeds"]), [1, 4711])
        self.assertEqual(run["run"], 77)
        self.assertIn("1.2.2-hold", run["fails"])
        self.assertIn("1.2.3-smooth", run["fails"])


if __name__ == "__main__":
    unittest.main()
