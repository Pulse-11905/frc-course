"""Variance and nightly calibration: the sequential stopping rule (calibrate.early_stop), the first
runs / decide / remaining runs plan (ciprove), and how the report shows it. Pure: recorded values
and synthetic grader results, no Gradle, no git."""

import json
import types
import unittest

from helpers import FIXTURES, REAL_COURSE

from courseauto import calibrate, ciprove
from courseauto.chapters import Course

RECORDED = FIXTURES / "variance" / "ch1_2-x50.json"


def check(cid, status, value, runs=None, seed=1001):
    return {"id": cid, "status": status, "value": value, "runs": runs if runs is not None else [value], "seed": seed}


def result(checks, index=0, seed=1001):
    return {"index": index, "seed": seed, "secs": 10.0, "build": {"ok": True}, "checks": checks}


class Recorded:
    """1.2 x50 as variance.yml measured it (every attempt, in shard order): reference runs one value
    each; a wrong solution's real-time ✗ comes with its rerun (2 values per run)."""

    def __init__(self):
        self.data = json.loads(RECORDED.read_text(encoding="utf-8"))
        self.chapter = types.SimpleNamespace(id="1.2", checks=self.data["checks"])
        self.kind = {c["id"]: c["kind"] for c in self.data["checks"]}
        att = self.data["attempts"]
        n = len(next(iter(att.values()))["reference"])
        self.ref = [result([check(k, "pass", v["reference"][i]) for k, v in att.items()], i) for i in range(n)]

    def wrong(self, name, start=0, count=10):
        fails = self.data["wrongFails"][name]
        per = {}
        for k in fails:
            vals = self.data["attempts"][k]["wrong"][name]
            step = 2 if self.kind[k] == "realtime" else 1
            per[k] = [vals[i:i + step] for i in range(0, len(vals), step)]
        n = min(len(v) for v in per.values())
        return [result([check(k, "fail", per[k][i][0], per[k][i]) for k in fails], i)
                for i in range(start, min(n, start + count))]


class EarlyStopRecordedTest(unittest.TestCase):
    """On real measurements: the wrong solutions far from the reference stop at 10, the marginal
    ones don't, and the decision is the same whichever 10 consecutive runs it sees."""

    STOPS = {"foc-default": True, "missing-kg": True, "setpoint-rotations": True,
             "aggressive-mm": False, "no-kv": False, "rio-pid-kg": False}

    def test_decisions(self):
        rec = Recorded()
        for name, stops in self.STOPS.items():
            fails = rec.data["wrongFails"][name]
            for start in range(0, 40, 10):
                runs = rec.wrong(name, start)
                if len(runs) < 10:
                    continue
                dec = calibrate.early_stop(rec.chapter, rec.ref, runs, fails)
                self.assertEqual(dec["stop"], stops, f"{name} runs {start}..{start + 9}: {dec}")
                self.assertEqual(dec["n"], 10)

    def test_marginal_reasons(self):
        rec = Recorded()
        # no-kv's settle time: 1.38 s at best vs the reference's 0.96 s, a 0.42 s gap under 5x the
        # reference's 0.15 s spread: the pair the 50 runs are for
        dec = calibrate.early_stop(rec.chapter, rec.ref, rec.wrong("no-kv"), rec.data["wrongFails"]["no-kv"])
        self.assertFalse(dec["checks"]["1.2.3-settle"]["clear"])
        self.assertIn("5 x its spread", dec["checks"]["1.2.3-settle"]["why"])
        self.assertTrue(dec["checks"]["1.2.3-tracking"]["clear"])      # 18° vs ≤ 1°: clear
        self.assertEqual(calibrate.still_open(dec), ["1.2.3-settle"])  # the rest of its runs grade only this
        # rio-pid-kg: far from the reference, but its own spread is wide (overshoot 6° … 23°)
        dec = calibrate.early_stop(rec.chapter, rec.ref, rec.wrong("rio-pid-kg"), rec.data["wrongFails"]["rio-pid-kg"])
        self.assertIn("near half-spread", dec["checks"]["1.2.3-overshoot"]["why"])
        text = calibrate.stop_text("rio-pid-kg", dec, 50)
        self.assertTrue(text.startswith("wrong/rio-pid-kg: all 50 runs (marginal after 10:"), text)
        self.assertIn("1.2.3-tracking clear", text)
        dec = calibrate.early_stop(rec.chapter, rec.ref, rec.wrong("missing-kg"), rec.data["wrongFails"]["missing-kg"])
        self.assertTrue(calibrate.stop_text("missing-kg", dec, 50).startswith(
            "wrong/missing-kg: stopped early at 10 of 50 runs"))

    def test_a_short_or_incomplete_reference_never_stops(self):
        rec = Recorded()
        runs = rec.wrong("setpoint-rotations")
        fails = rec.data["wrongFails"]["setpoint-rotations"]
        self.assertTrue(calibrate.early_stop(rec.chapter, rec.ref, runs, fails)["stop"])
        dec = calibrate.early_stop(rec.chapter, rec.ref, runs, fails, ref_complete=False)
        self.assertFalse(dec["stop"])
        self.assertIsNone(calibrate.still_open(dec))      # undecided: the rest of the runs grade every target


class EarlyStopRuleTest(unittest.TestCase):
    def setUp(self):
        self.ch = types.SimpleNamespace(id="x", checks=[
            {"id": "up", "kind": "realtime", "comparator": "<=", "limit": 1.0},
            {"id": "down", "kind": "realtime", "comparator": ">=", "limit": 10.0},
            {"id": "flag", "kind": "contract", "comparator": "==", "limit": 1}])
        self.ref = [result([check("up", "pass", 0.2 + 0.01 * i), check("down", "pass", 12.0 + 0.1 * i),
                            check("flag", "pass", 1)], i) for i in range(20)]

    def wrong(self, cid, vals, status="fail"):
        return [result([check(cid, status, v, [v, v])], i) for i, v in enumerate(vals)]

    def test_clear_upper_and_lower(self):
        # ref up 0.20..0.39 (spread 0.19): wrong at 3.0..3.1 -> gap 2.6 >= 0.95, 2.0 past the limit >= 3 x 0.05
        dec = calibrate.early_stop(self.ch, self.ref, self.wrong("up", [3.0 + 0.01 * i for i in range(10)]), ["up"])
        self.assertTrue(dec["stop"], dec)
        # mirrored: ref down 12.0..13.9 (spread 1.9); wrong 1.0..1.9 -> gap 10.1 >= 9.5, 8.1 past >= 3 x 0.45
        dec = calibrate.early_stop(self.ch, self.ref, self.wrong("down", [1.0 + 0.1 * i for i in range(10)]), ["down"])
        self.assertTrue(dec["stop"], dec)
        self.assertAlmostEqual(dec["checks"]["down"]["gap"], 10.1)

    def test_not_clear(self):
        wide = [2.0] + [9.0] * 9                              # far from the reference, but a long near tail
        dec = calibrate.early_stop(self.ch, self.ref, self.wrong("up", wide), ["up"])
        self.assertFalse(dec["stop"])
        self.assertIn("near half-spread", dec["checks"]["up"]["why"])
        near = [1.5] * 10                                     # gap 1.11 >= 5 x 0.19, no spread of its own
        self.assertTrue(calibrate.early_stop(self.ch, self.ref, self.wrong("up", near), ["up"])["stop"])
        close = [1.2] * 10                                    # gap 0.81 < 5 x 0.19
        self.assertIn("5 x its spread", calibrate.early_stop(self.ch, self.ref, self.wrong("up", close),
                                                             ["up"])["checks"]["up"]["why"])
        once = self.wrong("up", [3.0] * 10)
        once[4]["checks"][0].update(status="pass", value=0.5, runs=[0.5])     # one run passed
        self.assertFalse(calibrate.early_stop(self.ch, self.ref, once, ["up"])["stop"])
        for st in ("unsure", "error"):
            runs = self.wrong("up", [3.0] * 10)
            runs[7]["checks"][0]["status"] = st
            self.assertFalse(calibrate.early_stop(self.ch, self.ref, runs, ["up"])["stop"], st)
        missing = self.wrong("up", [3.0] * 10)
        missing[3]["checks"] = []                              # a run that didn't report it
        self.assertFalse(calibrate.early_stop(self.ch, self.ref, missing, ["up"])["stop"])
        rerun_passed = self.wrong("up", [3.0] * 10)
        rerun_passed[2]["checks"][0]["runs"] = [3.0, 0.9]     # an attempt inside the limit
        self.assertFalse(calibrate.early_stop(self.ch, self.ref, rerun_passed, ["up"])["stop"])
        # no numeric comparator; nothing targeted; the reference not passing
        self.assertFalse(calibrate.early_stop(self.ch, self.ref, self.wrong("flag", [0] * 10), ["flag"])["stop"])
        self.assertFalse(calibrate.early_stop(self.ch, self.ref, self.wrong("up", [3.0] * 10), ["nope"])["stop"])
        bad_ref = [dict(r, checks=[dict(c, status="fail") if c["id"] == "up" and r["index"] == 3 else c
                                   for c in r["checks"]]) for r in self.ref]
        self.assertFalse(calibrate.early_stop(self.ch, bad_ref, self.wrong("up", [3.0] * 10), ["up"])["stop"])

    def test_unmeasurable(self):
        # every attempt a fail with no value (the grader couldn't measure it): clear whatever the limit
        none = [result([check("up", "fail", None, [])], i) for i in range(10)]
        dec = calibrate.early_stop(self.ch, self.ref, none, ["up"])
        self.assertTrue(dec["stop"], dec)
        self.assertIn("no value on any attempt", dec["checks"]["up"]["why"])
        # a mix of measured and unmeasured runs: never clear
        mixed = none[:9] + [result([check("up", "fail", 3.0, [3.0, 3.0])], 9)]
        self.assertFalse(calibrate.early_stop(self.ch, self.ref, mixed, ["up"])["stop"])
        mixed2 = self.wrong("up", [3.0] * 10)
        mixed2[5]["checks"][0]["runs"] = [3.0, None]
        self.assertFalse(calibrate.early_stop(self.ch, self.ref, mixed2, ["up"])["stop"])

    def test_every_target_must_be_clear(self):
        runs = [result([check("up", "fail", 3.0, [3.0, 3.0]), check("down", "fail", 9.9, [9.9, 9.9])], i)
                for i in range(10)]
        dec = calibrate.early_stop(self.ch, self.ref, runs, ["up", "down"])
        self.assertFalse(dec["stop"])
        self.assertEqual(calibrate.still_open(dec), ["down"])


class StagedPlanTest(unittest.TestCase):
    def setUp(self):
        self.c = Course(REAL_COURSE)
        self.wrongs = ciprove.wrong_names(self.c, "0.1")          # no-stop, wrong-button

    def test_first_runs_then_decide(self):
        first = ciprove.plan_shards(self.c, ["0.1"], 50, 50, 5, stop_after=10)
        ref = [s for s in first if s["state"] == "reference"]
        self.assertEqual(len(ref), 10)                              # the reference: its full count
        self.assertEqual(ref[-1]["indices"], "45,46,47,48,49")
        for w in self.wrongs:
            mine = [s for s in first if s["state"] == f"wrong:{w}"]
            self.assertEqual([s["indices"] for s in mine], ["0,1,2,3,4", "5,6,7,8,9"])
            self.assertTrue(all(s["total"] == 50 and s["checks"] == "" for s in mine))
        # without the rule (prove +calibrate): every run up front
        self.assertEqual(len(ciprove.plan_shards(self.c, ["0.1"], 50, 50, 5)), 30)
        # at least one run per seed before deciding
        self.assertEqual(ciprove.first_runs(2, 3), 3)
        self.assertEqual(ciprove.first_runs(0, 3), 0)

        plan = {"mode": "variance", "chapters": ["0.1"], "shards": first, "stopAfter": 10, "shardSize": 5}
        ok_ref = [result([check("0.1.2-spins", "pass", 15.0 + 0.01 * i), check("0.1.2-stops", "pass", 0.01 * (i % 3))],
                         i) for i in range(50)]
        no_stop = [result([check("0.1.2-stops", "fail", 11.0 + 0.01 * i, [11.0, 11.01])], i) for i in range(10)]
        # wrong-button: 0 revolutions most runs, but one run spun 9.5 (limit ≥ 10): its near tail is wide
        button = [result([check("0.1.2-spins", "fail", v, [v, v])], i)
                  for i, v in enumerate([0.0] * 9 + [9.5])]
        shards = [{"chapter": "0.1", "state": "reference", "runs": ok_ref[:25]},
                  {"chapter": "0.1", "state": "reference", "runs": ok_ref[25:]},
                  {"chapter": "0.1", "state": "wrong:no-stop", "runs": no_stop},
                  {"chapter": "0.1", "state": "wrong:wrong-button", "runs": button}]
        res = ciprove.decide(self.c, plan, shards)
        self.assertTrue(res["decisions"]["0.1"]["no-stop"]["stop"])
        self.assertFalse(res["decisions"]["0.1"]["wrong-button"]["stop"])
        more = res["shards"]
        self.assertEqual({s["state"] for s in more}, {"wrong:wrong-button"})
        self.assertEqual(more[0]["indices"], "10,11,12,13,14")
        self.assertEqual(more[-1]["indices"], "45,46,47,48,49")
        self.assertEqual({s["checks"] for s in more}, {"0.1.2-spins"})
        keys = [s["key"] for s in first + more]
        self.assertEqual(len(set(keys)), len(keys))

        # a missing reference shard: nobody stops
        res2 = ciprove.decide(self.c, plan, shards[1:])
        self.assertEqual({s["state"] for s in res2["shards"]}, {"wrong:no-stop", "wrong:wrong-button"})
        self.assertIn("full count", res2["decisions"]["0.1"]["no-stop"]["why"])
        # a wrong solution whose first runs didn't all report: it runs the rest
        res3 = ciprove.decide(self.c, plan, shards[:2] + [dict(shards[2], runs=no_stop[:7]), shards[3]])
        self.assertIn("only 7 of its first 10", res3["decisions"]["0.1"]["no-stop"]["why"])
        # no rule: nothing to decide
        self.assertEqual(ciprove.decide(self.c, dict(plan, stopAfter=0), shards), {"shards": [], "decisions": {}})

        # the report: every run counted, the stop shown, a missing decide is a problem
        button_rest = [result([check("0.1.2-spins", "fail", 0.0, [0.0, 0.0])], i) for i in range(10, 50)]
        all_shards = shards + [{"chapter": "0.1", "state": "wrong:wrong-button", "runs": button_rest}]
        calib = ciprove.calibration_reports(self.c, all_shards, first + more, res["decisions"], 10)
        rep = calib["0.1"]
        self.assertTrue(rep["ok"], rep.get("problems"))
        self.assertEqual(rep["wrongRuns"], 50)
        self.assertEqual(rep["wrong"]["no-stop"]["runs"], 10)
        self.assertEqual(rep["wrong"]["wrong-button"]["runs"], 50)
        self.assertTrue(rep["wrong"]["no-stop"]["earlyStop"]["stop"])
        md, txt, ok = ciprove.render({"ref": "x"}, plan, {}, calib, self.c)
        self.assertTrue(ok)
        self.assertIn("wrong/no-stop: stopped early at 10 of 50 runs", txt)
        self.assertIn("wrong/wrong-button: all 50 runs (marginal after 10", txt)
        self.assertIn("Sequential stopping", md)
        broken = ciprove.calibration_reports(self.c, shards, first, None, 10)
        self.assertFalse(broken["0.1"]["ok"])
        self.assertTrue(any("no stopping decision" in p for p in broken["0.1"]["problems"]))

    def test_matrix_fits_githubs_limit(self):
        every = self.c.existing()
        first = ciprove.plan_shards(self.c, every, 100, 50, 5, stop_after=10)
        self.assertLessEqual(len(first), ciprove.MAX_JOBS)
        n_wrongs = sum(len(ciprove.wrong_names(self.c, c)) for c in every)
        runs = sum(len(s["indices"].split(",")) for s in first)
        self.assertEqual(runs, 100 * len(every) + 10 * n_wrongs)     # nothing dropped, only bigger batches
        small = ciprove.plan_shards(self.c, ["0.1"], 50, 50, 5, stop_after=10, max_jobs=6)
        self.assertLessEqual(len(small), 6)
        self.assertEqual(sum(len(s["indices"].split(",")) for s in small), 50 + 10 + 10)


if __name__ == "__main__":
    unittest.main()
