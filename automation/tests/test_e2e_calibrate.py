"""End to end: calibrate.yml (the nightly calibration and real-time gate), run with wfrun on the
real course: plan -> runs (one job per chapter x state x batch) -> decide (the stopping rule) ->
more -> report, with artifacts passed between the jobs as GitHub does.

The grader is stubbed (tests/stub_gradle.py) with real recorded output: the reference's hidden
set and 0.1's wrong/no-stop. The stub picks the recording by looking at the assembled repo's
source, so the workflow, the CLIs, assemble, the run plan, the stopping rule and the analysis are
all real. The slow variant with the real grader is in test_e2e_gradle.py.
"""

import json
import os
import shutil
import stat
import sys
import tempfile
import unittest
from pathlib import Path

from helpers import REAL_COURSE, REAL_TEMPLATE

import e2e_support as E
from fakes import FakeGitHub
from localgh import FakeNetwork

STUB_BAT = '@"{python}" "{stub}" %*\r\n'


def _rm(p: Path) -> None:
    """rmtree that also removes git's read-only object files (Windows)."""
    def onexc(func, path, _exc):
        os.chmod(path, stat.S_IWRITE)
        func(path)
    if p.exists():
        shutil.rmtree(p, onexc=onexc) if sys.version_info >= (3, 12) else shutil.rmtree(p, onerror=onexc)


def _commit(dest: Path) -> None:
    """A checkout is a git repo (the plan reads HEAD's sha)."""
    E.git(dest, "init", "-q")
    E.git(dest, "add", "-A")
    E.git(dest, "commit", "-q", "-m", "checkout", "--no-gpg-sign")


def template_with_stub(dest: Path, with_=None, stub=True):
    _rm(dest)
    shutil.copytree(REAL_TEMPLATE, dest, ignore=shutil.ignore_patterns(".git", "build", ".gradle", "ctre_sim", "logs"))
    if stub:
        s = (E.HERE / "stub_gradle.py").as_posix()
        (dest / "gradlew").write_text(E.STUB_GRADLEW.format(python=Path(sys.executable).as_posix(), stub=s),
                                      encoding="utf-8", newline="\n")
        (dest / "gradlew.bat").write_text(STUB_BAT.format(python=sys.executable, stub=s), encoding="utf-8", newline="")
    _commit(dest)


def course_checkout(src: Path, full: bool = False):
    """actions/checkout of this repo (`.ci/` and `course/`): the given course copy, as a git repo."""
    def checkout(dest: Path, with_=None):
        _rm(dest)
        shutil.copytree(src, dest, ignore=shutil.ignore_patterns(".git", "build", ".gradle", "__pycache__"))
        shutil.copy2(REAL_COURSE / ".python-version", dest / ".python-version")
        _commit(dest)
    return checkout


def result_of(run) -> dict:
    up = next(u for u in run.jobs["report"].uploads if u["name"] == "calibration-result")
    return {f: d for f, d in up["data"].items()}


@unittest.skipUnless(E.have_tools(), "needs git and bash")
@unittest.skipUnless(E.have_graded("ch0_1-reference", "ch0_1-no-stop"), "run record_graded.py first")
class CalibrateWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="e2e-cal-"))
        self.src = self.tmp / "course-src"
        E.course_copy(self.src)
        # only 0.1 written: the nightly matrix then has one chapter (the others are calibrated the same way)
        for d in (self.src / "chapters").iterdir():
            if d.is_dir() and d.name != "ch0_1":
                shutil.rmtree(d)
        self.ws = self.tmp / "ws"
        self.ws.mkdir()
        # recorded output per state: the stub matches on the assembled source
        rec = self.tmp / "rec"
        ref = E.graded("ch0_1-reference")
        shutil.copytree(ref, rec / "reference")
        shutil.copytree(E.graded("ch0_1-no-stop") / "public", rec / "no-stop" / "hidden")
        # wrong-button: the reference's hidden run with 0.1.2-spins failing (nothing spins on A)
        shutil.copytree(ref / "hidden", rec / "wrong-button" / "hidden")
        self.set_button("fail")
        idx = "src/main/java/frc/robot/subsystems/indexer/Indexer.java"
        rc = "src/main/java/frc/robot/RobotContainer.java"
        self.rules = [{"file": idx, "contains": "Planted mistake: run() sets the voltage once", "dir": str(rec / "no-stop")},
                      {"file": rc, "contains": "driver.a().whileTrue(indexer.run())", "dir": str(rec / "wrong-button")}]
        self.rec = rec

    def set_button(self, status):
        p = self.tmp / "rec" / "wrong-button" / "hidden" / "results.json"
        res = json.loads(p.read_text(encoding="utf-8"))
        for c in res["checks"]:
            if c["id"] == "0.1.2-spins":
                c.update(status=status, value=0.0, runs=[0.0, 0.0])
        p.write_text(json.dumps(res), encoding="utf-8")

    def tearDown(self):
        _rm(self.tmp)

    def actions(self):
        act = E.Actions(self.tmp, FakeNetwork(FakeGitHub()), self.ws, "pulse-test/frc-course", secrets={},
                        checkouts={"": course_checkout(self.src), "pulse-test/robot-template": template_with_stub})
        act.ctx.env["FAKE_GRADER_DIR"] = str(self.rec / "reference")
        act.ctx.env["FAKE_GRADER_RULES"] = json.dumps(self.rules)
        return act

    def calls_by_state(self, act) -> dict:
        """Grader calls per state: the recording the stub picked for each (by the assembled source)."""
        out: dict = {}
        for c in act.grader_calls():
            if "courseGrade" in c["args"]:
                out.setdefault(Path(c["recorded"]).name, []).append(c["props"])
        return out

    def test_dispatch_one_chapter(self):
        act = self.actions()
        inputs = {"chapters": "0.1", "runs": 3, "wrong_runs": 1}
        run = act.workflow("calibrate", "workflow_dispatch", {"inputs": inputs}, inputs=inputs)
        self.assertEqual(run.jobs["plan"].result, "success", run.jobs["plan"].log())
        plan = json.loads(run.jobs["plan"].outputs["plan"])
        self.assertEqual((plan["mode"], plan["chapters"], plan["stopAfter"]), ("calibrate", ["0.1"], 10))
        runs = run.jobs["runs"]
        self.assertEqual(runs.result, "success", runs.log()[-3000:])
        self.assertEqual([r.name for r in runs.matrix_runs],
                         ["runs 0.1-reference-0", "runs 0.1-wrong-no-stop-0", "runs 0.1-wrong-wrong-button-0"])
        self.assertEqual(runs.permissions, {"contents": "read"})
        self.assertEqual(runs.max_parallel, 6)                        # no CALIBRATE_MAX_PARALLEL set
        self.assertEqual(run.jobs["decide"].outputs["shards"], "[]")   # 3 runs per wrong (one per seed): no more
        self.assertEqual(run.jobs["more"].result, "skipped")
        report = run.jobs["report"]
        self.assertEqual(report.result, "success", report.log()[-3000:])
        by = self.calls_by_state(act)
        self.assertEqual({k: len(v) for k, v in by.items()}, {"reference": 3, "no-stop": 3, "wrong-button": 3})
        self.assertEqual(sorted(int(p["seed"]) for p in by["reference"]), [1001, 1002, 1003])  # calibration.seeds
        self.assertTrue(all(p["set"] == "hidden" for v in by.values() for p in v))
        # the reference grades everything; a wrong solution only what its WRONG.yml names
        self.assertTrue(all("checks" not in p for p in by["reference"]))
        self.assertEqual({p["checks"] for p in by["no-stop"]}, {"0.1.2-stops"})
        self.assertEqual({p["checks"] for p in by["wrong-button"]}, {"0.1.2-spins"})
        files = result_of(run)
        rep = json.loads(files["calibration/0.1/calibration.json"])
        self.assertTrue(rep["ok"], json.dumps(rep, indent=1))
        self.assertEqual(rep["runs"], 3)
        self.assertTrue(rep["wrong"]["no-stop"]["ok"] and rep["wrong"]["wrong-button"]["ok"])
        self.assertTrue(rep["checks"]["0.1.2-stops"]["wrong"]["no-stop"]["failedAll"])
        self.assertIn("ALL CALIBRATED, REAL-TIME GATE PASSED", files["verdict.txt"].decode("utf-8"))

    def test_nightly_schedule(self):
        """The cron path: no inputs, so 100 reference runs and up to 50 per wrong solution; both
        wrong solutions are far from the reference and the limit on their first 10 runs, so they
        stop there."""
        act = self.actions()
        act.ctx.vars["CALIBRATE_MAX_PARALLEL"] = "3"
        run = act.workflow("calibrate", "schedule", {"schedule": "23 1 * * *"})
        plan = json.loads(run.jobs["plan"].outputs["plan"])
        self.assertEqual((plan["runs"], plan["wrongRuns"], plan["stopAfter"], plan["chapters"]), (100, 50, 10, ["0.1"]))
        self.assertEqual(run.jobs["runs"].max_parallel, 3)            # the org/repo variable caps it
        self.assertEqual(len(run.jobs["runs"].matrix_runs), 20 + 2 + 2)          # 5 runs per job
        self.assertEqual(run.jobs["runs"].result, "success", run.jobs["runs"].log()[-3000:])
        self.assertEqual(run.jobs["decide"].outputs["shards"], "[]", run.jobs["decide"].log())
        self.assertEqual(run.jobs["more"].result, "skipped")
        by = self.calls_by_state(act)
        self.assertEqual({k: len(v) for k, v in by.items()}, {"reference": 100, "no-stop": 10, "wrong-button": 10})
        self.assertEqual(run.jobs["report"].result, "success", run.jobs["report"].log()[-3000:])
        files = result_of(run)
        rep = json.loads(files["calibration/0.1/calibration.json"])
        self.assertEqual(rep["checks"]["0.1.2-spins"]["reference"]["n"], 100)
        self.assertTrue(rep["ok"])
        self.assertTrue(rep["wrong"]["no-stop"]["earlyStop"]["stop"])
        verdict = files["verdict.txt"].decode("utf-8")
        self.assertIn("wrong/no-stop: stopped early at 10 of 50 runs", verdict)
        self.assertIn("stopped early at 10", files["summary.md"].decode("utf-8"))

    def test_a_marginal_wrong_runs_the_rest_on_its_open_checks(self):
        """wrong-button's spin check comes back `unsure` (not a clean ✗): no early stop, so its
        remaining runs happen in `more`, on that check; the calibration then fails (it didn't fail
        on every run), and the job with it."""
        self.set_button("unsure")
        act = self.actions()
        inputs = {"chapters": "0.1", "runs": 6, "wrong_runs": 12, "stop_after": 3, "shard_size": 3}
        run = act.workflow("calibrate", "workflow_dispatch", {"inputs": inputs}, inputs=inputs)
        dec = json.loads(run.jobs["decide"].outputs["shards"])
        self.assertEqual({d["state"] for d in dec}, {"wrong:wrong-button"})
        self.assertEqual([d["indices"] for d in dec], ["3,4,5", "6,7,8", "9,10,11"])
        self.assertEqual({d["checks"] for d in dec}, {"0.1.2-spins"})
        more = run.jobs["more"]
        self.assertEqual(more.result, "success", more.log()[-3000:])
        self.assertEqual([r.name for r in more.matrix_runs][0], "more 0.1-wrong-wrong-button-more0")
        by = self.calls_by_state(act)
        self.assertEqual({k: len(v) for k, v in by.items()}, {"reference": 6, "no-stop": 3, "wrong-button": 12})
        report = run.jobs["report"]
        self.assertEqual(report.result, "failure")
        verdict = result_of(run)["verdict.txt"].decode("utf-8")
        self.assertIn("CALIBRATION OR REAL-TIME GATE FAILED", verdict)
        self.assertIn("wrong/wrong-button: all 12 runs (marginal after 3", verdict)
        self.assertIn("wrong/no-stop: stopped early at 3 of 12 runs", verdict)

    def test_a_failing_calibration_fails_the_job(self):
        act = self.actions()
        # the reference regresses: 0.1.2-stops fails on the reference too
        act.ctx.env["FAKE_GRADER_DIR"] = str(self.rec / "no-stop")
        act.ctx.env["FAKE_GRADER_RULES"] = "[]"
        inputs = {"chapters": "0.1", "runs": 3, "wrong_runs": 1}
        run = act.workflow("calibrate", "workflow_dispatch", {}, inputs=inputs)
        report = run.jobs["report"]
        self.assertEqual(report.result, "failure")
        self.assertIn("CALIBRATION OR REAL-TIME GATE FAILED", report.log())
        self.assertIn("calibration/0.1/calibration.json", result_of(run))     # uploaded even on failure


if __name__ == "__main__":
    unittest.main()
