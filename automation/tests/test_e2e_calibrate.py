"""End to end: calibrate.yml (the nightly 100-run calibration), run with wfrun on the real course.

The grader is stubbed (tests/stub_gradle.py) with real recorded output: the reference's hidden
set and 0.1's wrong/no-stop. The stub picks the recording by looking at the assembled repo's
source, so the workflow, the CLI, assemble, the run plan and the analysis are all real. The slow
variant with the real grader is in test_e2e_gradle.py.
"""

import json
import os
import shutil
import tempfile
import unittest
from pathlib import Path

from helpers import REAL_COURSE, REAL_TEMPLATE

import e2e_support as E
from fakes import FakeGitHub
from localgh import FakeNetwork

STUB_BAT = '@"{python}" "{stub}" %*\r\n'


def template_with_stub(dest: Path, with_=None):
    if dest.exists():
        shutil.rmtree(dest)
    shutil.copytree(REAL_TEMPLATE, dest, ignore=shutil.ignore_patterns(".git", "build", ".gradle", "ctre_sim", "logs"))
    stub = (E.HERE / "stub_gradle.py").as_posix()
    import sys
    (dest / "gradlew").write_text(E.STUB_GRADLEW.format(python=Path(sys.executable).as_posix(), stub=stub),
                                  encoding="utf-8", newline="\n")
    (dest / "gradlew.bat").write_text(STUB_BAT.format(python=sys.executable, stub=stub), encoding="utf-8", newline="")


@unittest.skipUnless(E.have_tools(), "needs git and bash")
@unittest.skipUnless(E.have_graded("ch0_1-reference", "ch0_1-no-stop"), "run record_graded.py first")
class CalibrateWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="e2e-cal-"))
        self.ws = self.tmp / "course"
        E.course_copy(self.ws)
        # only 0.1 written: the nightly matrix then has one chapter (the others are calibrated the same way)
        for d in (self.ws / "chapters").iterdir():
            if d.is_dir() and d.name != "ch0_1":
                shutil.rmtree(d)
        # recorded output per state: the stub matches on the assembled source
        rec = self.tmp / "rec"
        ref = E.graded("ch0_1-reference")
        shutil.copytree(ref, rec / "reference")
        shutil.copytree(E.graded("ch0_1-no-stop") / "public", rec / "no-stop" / "hidden")
        # wrong-button: the reference's hidden run with 0.1.2-spins failing (nothing spins on A)
        shutil.copytree(ref / "hidden", rec / "wrong-button" / "hidden")
        p = rec / "wrong-button" / "hidden" / "results.json"
        res = json.loads(p.read_text(encoding="utf-8"))
        for c in res["checks"]:
            if c["id"] == "0.1.2-spins":
                c.update(status="fail", value=0.0, runs=[0.0, 0.0])
        p.write_text(json.dumps(res), encoding="utf-8")
        idx = "src/main/java/frc/robot/subsystems/indexer/Indexer.java"
        rc = "src/main/java/frc/robot/RobotContainer.java"
        self.rules = [{"file": idx, "contains": "Planted mistake: run() sets the voltage once", "dir": str(rec / "no-stop")},
                      {"file": rc, "contains": "driver.a().whileTrue(indexer.run())", "dir": str(rec / "wrong-button")}]
        self.rec = rec

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def actions(self):
        act = E.Actions(self.tmp, FakeNetwork(FakeGitHub()), self.ws, "pulse-test/frc-course",
                        checkouts={"pulse-test/robot-template": template_with_stub}, secrets={})
        act.ctx.env["FAKE_GRADER_DIR"] = str(self.rec / "reference")
        act.ctx.env["FAKE_GRADER_RULES"] = json.dumps(self.rules)
        return act

    def test_dispatch_one_chapter(self):
        act = self.actions()
        run = act.workflow("calibrate", "workflow_dispatch", {"inputs": {"chapter": "0.1", "runs": 3, "wrong-runs": 1}},
                           inputs={"chapter": "0.1", "runs": 3, "wrong-runs": 1})
        self.assertEqual(run.jobs["chapters"].outputs["list"], '["0.1"]')
        job = run.jobs["calibrate"]
        self.assertEqual(job.result, "success", job.log())
        self.assertEqual(job.name, "calibrate 0.1")
        self.assertEqual(job.permissions, {"contents": "read"})
        calls = act.grader_calls()
        self.assertEqual(len(calls), 3 + 3 + 3)        # 3 reference runs, each wrong once per seed
        seeds = sorted(int(c["props"]["seed"]) for c in calls[:3])
        self.assertEqual(seeds, [1001, 1002, 1003])                  # calibration.seeds in chapter.yml
        self.assertTrue(all(c["props"]["set"] == "hidden" for c in calls))
        rep = json.loads((self.ws / "build/calibration/0.1/calibration.json").read_text(encoding="utf-8"))
        self.assertTrue(rep["ok"], json.dumps(rep, indent=1))
        self.assertEqual(rep["runs"], 3)
        self.assertTrue(rep["wrong"]["no-stop"]["ok"] and rep["wrong"]["wrong-button"]["ok"])
        self.assertTrue(rep["checks"]["0.1.2-stops"]["wrong"]["no-stop"]["failedAll"])
        self.assertEqual({k: job.uploads[0][k] for k in ("name", "files")}, {"name": "calibration-0.1", "files": ["calibration.json"]})

    def test_nightly_schedule_runs_100(self):
        """The cron path: no inputs, so 100 reference runs and up to 50 per wrong solution: both wrong
        solutions are far from the reference and the limit on their first 10 runs, so they stop there."""
        act = self.actions()
        run = act.workflow("calibrate", "schedule", {"schedule": "0 2 * * *"})
        self.assertEqual(run.jobs["chapters"].outputs["list"], '["0.1"]')
        job = run.jobs["calibrate"]
        self.assertEqual(job.result, "success", job.log()[-3000:])
        step = job.step("Calibrate")
        self.assertEqual((step.env["RUNS"], step.env["WRONG_RUNS"]), ("100", "50"))
        calls = act.grader_calls()
        self.assertEqual(len(calls), 100 + 10 + 10)
        rep = json.loads((self.ws / "build/calibration/0.1/calibration.json").read_text(encoding="utf-8"))
        self.assertEqual(rep["checks"]["0.1.2-spins"]["reference"]["n"], 100)
        self.assertTrue(rep["ok"])
        self.assertTrue(rep["wrong"]["no-stop"]["earlyStop"]["stop"])
        self.assertEqual(rep["wrong"]["no-stop"]["runs"], 10)
        self.assertIn("wrong/no-stop: stopped early at 10 of 50 runs", job.log())

    def test_a_failing_calibration_fails_the_job(self):
        act = self.actions()
        # the reference regresses: 0.1.2-stops fails on the reference too
        act.ctx.env["FAKE_GRADER_DIR"] = str(self.rec / "no-stop")
        act.ctx.env["FAKE_GRADER_RULES"] = "[]"
        run = act.workflow("calibrate", "workflow_dispatch", {}, inputs={"chapter": "0.1", "runs": 3, "wrong-runs": 1})
        job = run.jobs["calibrate"]
        self.assertEqual(job.result, "failure")
        self.assertIn("CALIBRATION FAILED", job.log())
        self.assertEqual(job.uploads[0]["files"], ["calibration.json"])     # uploaded even on failure


if __name__ == "__main__":
    unittest.main()
