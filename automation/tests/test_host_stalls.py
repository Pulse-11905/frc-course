"""Host stalls (DESIGN §4): a results.json whose real-time runs the machine paused in.

``fixtures/results/hoststall.json`` is the real 1.2 public result with the grader's host-stall
fields: ``1.2.4-stall`` is the grader's own output after one run was paused for 300 ms (discarded,
re-run, passed); the three ``moves`` checks are its output when every attempt was paused (unsure,
"host stalled"). The course side validates it strictly, shows "re-run: the machine paused", and
calibration / the CI summaries count the discarded runs.
"""

import copy
import json
import shutil
import tempfile
import unittest
from pathlib import Path

from helpers import REAL_COURSE, RESULTS

from courseauto import calibrate, checklist, ciprove, ops, results, state as st
from courseauto.chapters import Course

FIXTURE = RESULTS / "hoststall.json"


def fixture() -> dict:
    return json.loads(FIXTURE.read_text(encoding="utf-8"))


def by_id(res: dict) -> dict:
    return {c["id"]: c for c in res["checks"]}


class HostStallResultsTest(unittest.TestCase):
    def setUp(self):
        self.course = Course(REAL_COURSE)
        self.ch = self.course.chapter("1.2")

    def ops_validate(self, res: dict) -> dict:
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "public"
            p.mkdir()
            (p / "results.json").write_text(json.dumps(res), encoding="utf-8")
            ops.validate_results_dir(p, self.ch, "public", require_all=True)
            return json.loads((p / "results.json").read_text(encoding="utf-8"))

    def test_fixture_passes_strict_validation(self):
        self.assertEqual(results.validate(fixture()), [])
        cleaned = self.ops_validate(fixture())
        c = by_id(cleaned)
        self.assertTrue(c["1.2.4-stall"]["hostStall"])
        self.assertEqual(c["1.2.3-settle"]["reason"], results.REASON_HOST_STALLED)
        self.assertEqual(cleaned["hostStalls"]["discardedRuns"], 4)

    def test_results_from_older_graders_still_pass(self):
        res = fixture()
        del res["hostStalls"]
        for c in res["checks"]:
            for k in ("hostStall", "stall", "reason"):
                c.pop(k)
            if c["status"] == "unsure":
                c["status"] = "pass"
        self.assertEqual(results.validate(res), [])
        self.ops_validate(res)

    def test_malformed_stall_data_is_rejected(self):
        def broken(change):
            res = fixture()
            change(res, by_id(res))
            return res

        cases = {
            "hostStall not a bool": lambda r, c: c["1.2.4-stall"].update(hostStall="yes"),
            "hostStall without details": lambda r, c: c["1.2.2-hold"].update(hostStall=True, stall=None),
            "hostStall disagrees with discardedRuns": lambda r, c: c["1.2.2-hold"].update(hostStall=True),
            "count as a string": lambda r, c: c["1.2.4-stall"]["stall"].update(discardedRuns="1"),
            "count as a bool": lambda r, c: c["1.2.4-stall"]["stall"].update(discardedRuns=True),
            "negative pause": lambda r, c: c["1.2.4-stall"]["stall"].update(worstGapMs=-1),
            "infinite pause": lambda r, c: c["1.2.4-stall"]["stall"].update(worstGapMs=float("inf")),
            "extra stall key": lambda r, c: c["1.2.4-stall"]["stall"].update(note="<!-- x -->"),
            "missing stall key": lambda r, c: c["1.2.4-stall"]["stall"].pop("gapsOver"),
            "stall on a stepped check": lambda r, c: c["1.2.2-hold"].update(kind="stepped"),
            "unknown reason": lambda r, c: c["1.2.3-settle"].update(reason="cosmic rays"),
            "reason on a pass": lambda r, c: c["1.2.4-stall"].update(reason=results.REASON_HOST_STALLED),
            "host-stalled unsure without hostStall": lambda r, c: c["1.2.3-settle"].update(
                hostStall=False, stall=dict(c["1.2.3-settle"]["stall"], discardedRuns=0)),
            "hostStalls missing": lambda r, c: r.pop("hostStalls"),
            "hostStalls with no discarded run": lambda r, c: r["hostStalls"].update(discardedRuns=0),
            "more discarded than run": lambda r, c: r["hostStalls"].update(discardedRuns=7),
            "hostStalls extra key": lambda r, c: r["hostStalls"].update(who="me"),
            "hostStalls not an object": lambda r, c: r.update(hostStalls=[1]),
            "cpus zero": lambda r, c: r["hostStalls"].update(cpus=0),
            "cpu load over 1": lambda r, c: r["hostStalls"].update(cpuMean=1.5),
            "cpu load as text": lambda r, c: r["hostStalls"].update(cpuMax="high"),
            "phoenix pause missing": lambda r, c: c["1.2.4-stall"]["stall"].pop("phoenixWorstGapMs"),
            "more starved than discarded": lambda r, c: c["1.2.4-stall"]["stall"].update(starvedRuns=2),
            "hostStalls more starved than discarded": lambda r, c: r["hostStalls"].update(starvedRuns=5),
        }
        for name, change in cases.items():
            with self.subTest(name):
                res = broken(change)
                self.assertTrue(results.validate(res), name)
                with self.assertRaises(ops.Rejected):
                    self.ops_validate(res)

    def test_ops_refuses_stall_data_where_chapter_yml_has_no_real_time_scenario(self):
        # results.json may claim any kind; ops reads the kind from chapter.yml
        ch13 = self.course.chapter("1.3")
        stepped = next(c for c in ch13.checks if c.get("kind") == "stepped")
        res = {"schema": 1, "chapter": "1.3", "set": "public", "build": {"ok": True, "message": None},
               "checks": [{"id": stepped["id"], "kind": "realtime", "status": "pass", "value": 0, "hostStall": True,
                           "stall": {"discardedRuns": 1, "worstGapMs": 300.0, "gapsOver": 1, "loopWorstGapMs": 0.0,
                                     "phoenixWorstGapMs": 0.0, "starvedRuns": 0, "thresholdMs": 60.0}, "reason": None}],
               "hostStalls": {"thresholdMs": 60.0, "realtimeRuns": 2, "discardedRuns": 1, "starvedRuns": 0,
                              "worstGapMs": 300.0,
                              "cpus": 4, "cpuMax": None, "cpuMean": None, "loadMax": None}}
        self.assertEqual(results.validate(res), [])
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "results.json").write_text(json.dumps(res), encoding="utf-8")
            with self.assertRaises(ops.Rejected):
                ops.validate_results_dir(Path(d), ch13, "public", require_all=False)

    def test_load_average_may_be_unknown(self):
        res = fixture()
        res["hostStalls"].update(loadMax=None, cpuMax=None, cpuMean=None)
        self.assertEqual(results.validate(res), [])

    def test_merge_adds_up_both_sets(self):
        pub, hid = fixture(), fixture()
        hid["set"] = "hidden"
        hid["hostStalls"] = {"thresholdMs": 60.0, "realtimeRuns": 10, "discardedRuns": 1, "worstGapMs": 120.0}
        v = results.merge(pub, hid)
        self.assertEqual(v["hostStalls"], {"thresholdMs": 60.0, "realtimeRuns": 16, "discardedRuns": 5,
                                           "starvedRuns": 0, "worstGapMs": 301.9})   # the hidden one has no machine data
        hid["hostStalls"].update(cpus=4, cpuMax=0.9, cpuMean=0.7, loadMax=None)
        v = results.merge(fixture(), hid)
        self.assertEqual((v["hostStalls"]["cpus"], v["hostStalls"]["cpuMax"], v["hostStalls"]["cpuMean"],
                          v["hostStalls"]["loadMax"]), (4, 1.0, 0.7, 5.1))
        self.assertIsNone(results.merge_host_stalls(None, None))

    def test_unsure_for_a_host_stall_never_fails_the_job(self):
        v = results.merge(fixture(), None)
        self.assertFalse(results.job_failed(v))
        self.assertEqual(results.unsure_ids(v), ["1.2.3-overshoot", "1.2.3-settle", "1.2.3-tracking"])


def st_new():
    return st.new_state("1.2")


class HostStallChecklistTest(unittest.TestCase):
    def setUp(self):
        self.ch = Course(REAL_COURSE).chapter("1.2")

    def render(self, lang: str) -> str:
        v = results.merge(fixture(), None)
        v["prChecks"] = []
        return checklist.render(v, st.new_state("1.2"), self.ch, lang)

    def line(self, body: str, cid: str) -> str:
        task = self.ch.check(cid)["task"]
        title = self.ch.check(cid)["title"]["en"]
        return next(ln for ln in body.splitlines() if f"**{task}** {title}" in ln)

    def test_rerun_and_unsure_lines(self):
        body = self.render("en")
        stall = self.line(body, "1.2.4-stall")
        self.assertTrue(stall.startswith("- ✓"), stall)
        self.assertIn("re-run: the machine paused", stall)
        self.assertNotIn("re-run", self.line(body, "1.2.2-hold"))
        settle = self.line(body, "1.2.3-settle")
        self.assertTrue(settle.startswith("- ?"), settle)
        self.assertIn("the machine running the grader paused in every run of this check (`3` runs, longest pause "
                      "`252 ms`)", settle)
        self.assertIn("doesn't count against you", settle)
        self.assertNotIn("the two runs disagree", settle)
        self.assertIn("**All checks pass.**", body)

    def test_a_talon_pause_shows_its_length(self):
        res = fixture()
        st = by_id(res)["1.2.3-settle"]["stall"]
        st.update(worstGapMs=0.0, phoenixWorstGapMs=304.6)
        v = results.merge(res, None)
        v["prChecks"] = []
        body = checklist.render(v, st_new(), self.ch, "en")
        self.assertIn("longest pause `305 ms`", self.line(body, "1.2.3-settle"))

    def test_hebrew(self):
        body = self.render("he")
        self.assertIn("הורץ שוב: המחשב נעצר", body)
        self.assertIn("המחשב שמריץ את הבודק נעצר בכל הרצה", body)

    def test_a_flaky_unsure_keeps_its_old_text(self):
        res = fixture()
        c = by_id(res)["1.2.2-hold"]
        c.update(status="unsure", runs=[1.2, 0.3], reason=results.REASON_DISAGREE)
        v = results.merge(res, None)
        v["prChecks"] = []
        body = checklist.render(v, st.new_state("1.2"), self.ch, "en")
        self.assertIn("the two runs disagree (`1.2`, `0.3`", self.line(body, "1.2.2-hold"))


class HostStallSummaryTest(unittest.TestCase):
    def setUp(self):
        self.c = Course(REAL_COURSE)

    def test_calibration_counts_discarded_runs(self):
        ch = self.c.chapter("1.2")
        clean = fixture()
        for x in clean["checks"]:
            x.update(status="pass", value=0.1, runs=[0.1], hostStall=False, reason=None,
                     stall=dict(x["stall"], discardedRuns=0))
        clean["hostStalls"] = {"thresholdMs": 60.0, "realtimeRuns": 3, "discardedRuns": 0, "worstGapMs": 0.0}
        rerun = copy.deepcopy(clean)
        rerun["hostStalls"] = {"thresholdMs": 60.0, "realtimeRuns": 4, "discardedRuns": 1, "worstGapMs": 310.0}
        report = calibrate.analyze(ch, [clean, rerun], {}, {})
        hs = report["hostStalls"]
        self.assertEqual(hs["reference"]["discardedRuns"], 1)
        self.assertEqual(hs["reference"]["realtimeRuns"], 7)
        self.assertEqual(hs["reference"]["unsureHostStalled"], 0)
        self.assertEqual(hs["discardedRuns"], 1)
        self.assertIn("host stalls: 1 of 7 reference", calibrate.stall_line(report))
        # every attempt paused in one run of two: that run measured nothing (no verdict on the code)
        report = calibrate.analyze(ch, [clean, fixture()], {}, {})
        self.assertTrue(report["ok"], report)
        self.assertIn("3 check results unsure", calibrate.stall_line(report))
        # ... but when most runs measured nothing, calibration can't conclude
        report = calibrate.analyze(ch, [clean, fixture(), fixture()], {}, {})
        self.assertFalse(report["ok"])
        self.assertIn("2/3 runs measured nothing", " ".join(report["checks"]["1.2.3-settle"]["problems"]))
        # a real unsure (the runs disagree) still counts against the reference
        flaky = copy.deepcopy(clean)
        flaky["checks"][0].update(status="unsure", reason=results.REASON_DISAGREE)
        self.assertFalse(calibrate.analyze(ch, [clean, flaky], {}, {})["ok"])

    def test_ci_summary_reports_discarded_runs(self):
        res = fixture()
        run = {"index": 0, "seed": 1001, "secs": 60, "build": {"ok": True}, "hostStalls": res["hostStalls"],
               "checks": [ciprove._check(c) for c in res["checks"]]}
        self.assertTrue(run["checks"][-1]["hostStall"])
        expected = ciprove.plan_shards(self.c, ["1.2"], 1, 1, 1)
        shards = [{"chapter": "1.2", "state": s["state"], "secs": 60, "runs": [dict(run)]} for s in expected]
        n_ref = sum(1 for s in expected if s["state"] == "reference")
        calib = ciprove.calibration_reports(self.c, shards, expected)
        self.assertEqual(calib["1.2"]["hostStalls"]["reference"]["discardedRuns"], 4 * n_ref)
        self.assertEqual(calib["1.2"]["hostStalls"]["discardedRuns"], 4 * len(shards))
        plan = {"mode": "variance", "chapters": ["1.2"], "shards": expected, "sha": "abc", "templateSha": "def"}
        md, txt, _ = ciprove.render({"ref": "main"}, plan, {}, calib, self.c)
        line = f"host stalls: {4 * n_ref} of {6 * n_ref} reference"
        self.assertIn(line, txt)
        self.assertIn(line, md)
        prove = {"proved": True, "secs": 5, "log": "PROVED",
                 "states": [{"state": "reference", "set": "public", "build": {"ok": True}, "hostStalls": res["hostStalls"],
                             "checks": [ciprove._check(c) for c in res["checks"]]}]}
        plan = {"mode": "prove", "chapters": ["1.2"], "shards": [], "sha": "abc", "templateSha": "def"}
        md, txt, _ = ciprove.render({"ref": "main"}, plan, {"1.2": prove}, {}, self.c)
        self.assertIn("prove: 4 of 6 real-time runs discarded for host stalls", txt)
        self.assertIn("3 checks unsure because every attempt paused; runner: 4 CPUs, CPU load mean 0.62 / max 1.00, "
                      "load average max 5.1", txt)


if __name__ == "__main__":
    unittest.main()
