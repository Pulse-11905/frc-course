"""courseauto.ciprove: which chapters a diff touches, calibration shards, the report (no Gradle, no git)."""

import unittest

from helpers import REAL_COURSE

from courseauto import ciprove
from courseauto.chapters import Course


def run(cid, checks, secs=10.0, seed=1001):
    return {"index": 0, "seed": seed, "secs": secs, "build": {"ok": True},
            "checks": [{"id": k, "status": s, "value": v, "seed": seed} for k, (s, v) in checks.items()]}


class CiProveTest(unittest.TestCase):
    def setUp(self):
        self.c = Course(REAL_COURSE)

    def test_changed_chapters(self):
        cc = lambda files, t=False: ciprove.changed_chapters(self.c, files, t)  # noqa: E731
        later = [x for x in self.c.existing() if self.c.index(x) > self.c.index("1.2")]
        self.assertEqual(cc(["chapters/ch1_2/chapter.yml"]), ["1.2"])
        self.assertEqual(cc(["chapters/ch1_2/wrong/missing-kg/x.java"]), ["1.2"])
        self.assertEqual(cc(["chapters/ch1_2/reference/src/A.java"]), ["1.2"] + later)
        self.assertEqual(cc(["grader/src/main/java/frccourse/scenarios/ch1_3/Scenarios.java"]), ["1.3"])
        self.assertEqual(cc(["docs/en/chapters/ch1_1.md", ".github/workflows/prove.yml", "STATUS.md",
                             "chapters/order.yml", "automation/courseauto/review.py"]), [])
        self.assertEqual(cc(["world/src/main/java/X.java"]), self.c.existing())
        self.assertEqual(cc(["automation/courseauto/assemble.py"]), self.c.existing())
        self.assertEqual(cc([], True), self.c.existing())

    def test_resolve_and_shards(self):
        self.assertEqual(ciprove.resolve_chapters(self.c, "1.1, 0.1,1.1", None, False), ["1.1", "0.1"])
        with self.assertRaises(Exception):
            ciprove.resolve_chapters(self.c, "9.9", None, False)
        shards = ciprove.plan_shards(self.c, ["1.1"], 7, 3, 3)
        ref = [s for s in shards if s["state"] == "reference"]
        self.assertEqual([s["indices"] for s in ref], ["0,1,2", "3,4,5", "6"])
        wrongs = {s["state"] for s in shards} - {"reference"}
        self.assertEqual(wrongs, {f"wrong:{w}" for w in ciprove.wrong_names(self.c, "1.1")})
        self.assertEqual(len({s["key"] for s in shards}), len(shards))

    def test_pack_small_chapters_into_one_job(self):
        ex = self.c.existing()
        jobs = ciprove.pack(self.c, ex)
        flat = [c for j in jobs for c in j.split(",")]
        self.assertEqual(sorted(flat), sorted(ex))                     # every chapter exactly once
        est = {c: ciprove.expected_prove_secs(self.c, c) for c in ex}
        cap = max([ciprove.PACK_MIN_SECS, *est.values()])
        for j in jobs:
            self.assertLessEqual(sum(est[c] for c in j.split(",")), cap, j)
        self.assertLess(len(jobs), len(ex))
        self.assertEqual(ciprove.pack(self.c, ["1.2"]), ["1.2"])
        plan = ciprove.plan_for(self.c, ["1.2", "1.7"], "prove", False, 6, 3, 3)
        self.assertEqual(plan["prove"], ["1.2", "1.7"])                # the plan job doesn't pack

    def test_report_and_gate(self):
        ch = self.c.chapter("0.1")
        ids = [k["id"] for k in ch.checks]
        names = ciprove.wrong_names(self.c, "0.1")
        expected = ciprove.plan_shards(self.c, ["0.1"], 3, 3, 3)
        good = {i: ("pass", 0.0 if "stops" in i else 12.0) for i in ids}
        shards = [{"chapter": "0.1", "state": "reference", "secs": 30,
                   "runs": [run("0.1", good, seed=s) for s in (1001, 1002, 1003)]}]
        for w in names:
            fails = ciprove.wrong_fails(self.c, "0.1", w)
            vals = {i: (("fail", 11.0 if "stops" in i else 0.0) if i in fails else good[i]) for i in ids}
            shards.append({"chapter": "0.1", "state": f"wrong:{w}", "secs": 40,
                           "runs": [run("0.1", vals, seed=s) for s in (1001, 1002, 1003)]})
        calib = ciprove.calibration_reports(self.c, shards, expected)
        self.assertTrue(calib["0.1"]["ok"], calib["0.1"])
        self.assertEqual(calib["0.1"]["shardSecsMax"], 40)
        plan = {"mode": "variance", "chapters": ["0.1"], "shards": expected, "sha": "abc", "templateSha": "def"}
        md, txt, ok = ciprove.render({"ref": "main"}, plan, {}, calib, self.c)
        self.assertTrue(ok)
        self.assertIn("VARIANCE GATE PASSED", txt)
        # a missing shard is a problem, and a prove that failed makes the whole thing fail
        calib = ciprove.calibration_reports(self.c, shards[:1], expected)
        self.assertFalse(calib["0.1"]["ok"])
        plan["mode"] = "prove"
        plan["calibrate"] = True
        md, txt, ok = ciprove.render({"ref": "main"}, plan, {"0.1": {"proved": False, "secs": 5, "log": "NOT PROVED",
                                                                    "states": []}}, calib, self.c)
        self.assertFalse(ok)
        self.assertIn("NOT PROVED", md)


if __name__ == "__main__":
    unittest.main()
