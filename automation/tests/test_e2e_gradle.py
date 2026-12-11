"""Slow end to end, opt-in: the real grader inside the real workflows (no stubs).

    COURSEAUTO_GRADLE_E2E=1 python -m unittest test_e2e_gradle      (from automation/tests)

Every Gradle step runs under the build machine's gradelock (pulse-course/gradelock.py) when it
exists, one scenario JVM at a time (ORG_GRADLE_PROJECT_parallel=1). Expect 10-30 minutes.

- grade.yml on a 1.2 PR: prepare finds the materials commit, the baseline step makes a git
  worktree of it, the real courseGrade runs with -Pbaseline (the init script builds the baseline
  and GradeMain runs it as "before"), report posts the checklist and commits the graphs;
- calibrate.yml dispatched for 0.1 with 3 reference runs and 1 run per wrong solution and seed,
  on the real template: a real calibration.json, and the time per run (printed) to size the
  nightly 100-run job against its 360-minute timeout.
"""

import json
import os
import shutil
import tempfile
import time
import unittest
from pathlib import Path

from helpers import REAL_COURSE, REAL_TEMPLATE

from courseauto import grade, prchecks
import e2e_support as E
from fakes import FakeGitHub
from localgh import FakeNetwork
from test_e2e_grade import PROOF, fill_template, publish_pr

SLOW = os.environ.get("COURSEAUTO_GRADLE_E2E") == "1"


def gradle_env(act: E.Actions):
    act.ctx.env.update({"ORG_GRADLE_PROJECT_parallel": "1", "JAVA_TOOL_OPTIONS": "-Xms32m",
                        "GRADLE_OPTS": "-Dorg.gradle.daemon=false"})
    java = shutil.which("java")
    if java and not os.environ.get("JAVA_HOME"):
        act.ctx.env["JAVA_HOME"] = str(Path(java).resolve().parent.parent)


@unittest.skipUnless(SLOW, "set COURSEAUTO_GRADLE_E2E=1 (runs the real grader, 10-30 min)")
@unittest.skipUnless(E.have_tools(), "needs git and bash")
class RealGraderWorkflowTest(unittest.TestCase):
    def test_grade_with_baseline(self):
        tmp = Path(tempfile.mkdtemp(prefix="e2e-gradle-"))
        fake = FakeGitHub()
        net = FakeNetwork(fake)
        s = E.Student(tmp, fake)
        s.write_state("1.1", "reference", progress={"unlocked": ["0.1", "1.1"], "merged": ["0.1"]})
        s.commit("Merge pull request #2 from noa/ch1_1")
        s.write_state("1.2", "start", progress={"unlocked": ["0.1", "1.1", "1.2"], "merged": ["0.1", "1.1"]})
        mats = s.commit("Unlock chapter 1.2")
        E.git(s.dir, "checkout", "-q", "-b", "ch1_2")
        s.write_state("1.2", "reference", progress={"unlocked": ["0.1", "1.1", "1.2"], "merged": ["0.1", "1.1"]})
        head = s.commit("Hold the arm with kG")
        body = fill_template(prchecks.render_pr_template(E.real_course().chapter("1.2"), "en"), PROOF)
        pr = publish_pr(fake, s, 7, body, mats, head, ref="ch1_2", draft=True)
        act = E.Actions(tmp, net, s.dir, s.repo, lock=True,
                        checkouts={E.COURSE_REPO: lambda dest, w=None: E.course_copy(dest, full=True)})
        gradle_env(act)
        t0 = time.time()
        run, ops = act.event("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
        job = run.jobs["grade/grade"]
        self.assertEqual(ops.jobs["ops"].result, "success", ops.jobs["ops"].log())
        print(f"\nreal grade of 1.2 with baseline: {time.time() - t0:.0f} s")
        log = job.step("Run the public scenarios").stdout
        self.assertEqual(job.step("prep").outputs["baseline"], mats)
        self.assertIn("[baseline]", log + (s.dir / "build/course/gradle-public.log").read_text(errors="replace"))
        runs = sorted(p.name for p in (s.dir / "build/course/runs/ch1_2-baseline").glob("*"))
        res = json.loads((s.dir / "build/course/public/results.json").read_text(encoding="utf-8"))
        self.assertEqual(runs, sorted({c["scenario"] for c in res["checks"]}))
        self.assertEqual(job.result, "success", job.log())
        # a draft: public set only, so never green (R31); every public check passed
        self.assertEqual(E.course_check(fake, s.repo, head)["conclusion"], "action_required",
                         E.checklist_body(fake, s.repo, 7))
        self.assertIn("**All checks pass.**", E.checklist_body(fake, s.repo, 7))
        assets = fake.branch_files(s.repo, grade.ASSETS_BRANCH)
        self.assertTrue(any(k.endswith(".png") for k in assets))
        self.assertEqual(net.unexpected, [])
        shutil.rmtree(tmp, ignore_errors=True)

    def test_calibrate_small(self):
        tmp = Path(tempfile.mkdtemp(prefix="e2e-gradle-cal-"))
        ws = tmp / "course"
        E.course_copy(ws, full=True)

        def template(dest, w=None):
            shutil.copytree(REAL_TEMPLATE, dest, ignore=shutil.ignore_patterns(".git", "build", ".gradle", "ctre_sim", "logs"))
        act = E.Actions(tmp, FakeNetwork(FakeGitHub()), ws, "pulse-test/frc-course", lock=True, secrets={},
                        checkouts={"pulse-test/robot-template": template})
        gradle_env(act)
        t0 = time.time()
        run = act.workflow("calibrate", "workflow_dispatch", {}, inputs={"chapter": "0.1", "runs": 3, "wrong-runs": 1})
        secs = time.time() - t0
        job = run.jobs["calibrate"]
        rep = json.loads((ws / "build/calibration/0.1/calibration.json").read_text(encoding="utf-8"))
        n = 3 + 3 * len(rep["wrong"])
        print(f"\nreal calibration of 0.1: {n} grader runs in {secs:.0f} s = {secs / n:.0f} s/run; "
              f"the nightly 100 + 50/wrong would take ~{secs / n * (100 + 50 * len(rep['wrong'])) / 60:.0f} min "
              "on this machine")
        self.assertEqual(job.result, "success", job.log()[-4000:])
        self.assertTrue(rep["ok"], json.dumps(rep, indent=1))
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()
