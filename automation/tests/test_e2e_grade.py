"""End to end: the grade path, run through the real workflows with wfrun, real courseauto CLIs in
subprocesses, a fake GitHub and real recorded grader output. The student side (template caller ->
course grade.yml) runs the grader with a read-only token and leaves the `course-grade` artifact;
the course side (course-ops.yml -> courseauto.ops, the App token) posts everything.

Covers: before/after (baseline) graphs, a regression of an earlier chapter, a build failure, a
description edit (PR checks only, no Gradle), the grader-unsure alert, and 5.3 event mode.
"""

import json
import shutil
import tempfile
import unittest
from pathlib import Path

from helpers import RESULTS, REAL_COURSE, COURSE as FIXTURE_COURSE

from courseauto import grade, prchecks, results, state as st
from courseauto.chapters import Course
import e2e_support as E
from fakes import FakeGitHub
from localgh import FakeNetwork, cli, offline

REPO = f"{E.ORG}/noa-robot"


def fill_template(tpl: str, proof: str | None = None, ai: str = "explanations") -> str:
    """What a student does to the PR template: tick the required observations and one AI box,
    write the proof under the proof marker."""
    out = []
    for line in tpl.splitlines():
        if "- [ ]" in line and ("required -->" in line or f"<!-- ai:{ai} -->" in line):
            line = line.replace("- [ ]", "- [x]", 1)
        out.append(line)
        if "<!-- courseauto:proof -->" in line and proof:
            out.append(proof)
    return "\n".join(out) + "\n"


PROOF = ("![graph](https://github.com/user-attachments/assets/7f3c-arm-hold)\n"
         "Before, the arm sagged under gravity; now kG holds it at the setpoint and Motion Magic "
         "shapes each move, so the error stays small.")


def changed_files(s: E.Student, base: str, head: str) -> list[dict]:
    out = []
    for line in E.git(s.dir, "diff", "--name-status", base, head).splitlines():
        status, path = line.split("\t", 1)
        out.append({"filename": path.split("\t")[-1], "status": {"M": "modified", "A": "added", "D": "removed"}.get(status[0], "modified")})
    return out


def publish_pr(fake: FakeGitHub, s: E.Student, number: int, body: str, base: str, head: str, *, ref: str,
               draft=False, updated_at=E.PUSH_TIMES[0], message="Hold the arm with kG") -> dict:
    pr = E.pr_object(s.repo, number, body=body, head_ref=ref, head_sha=head, base_sha=base, draft=draft,
                     updated_at=updated_at)
    fake.pulls[(s.repo, number)] = dict(pr)
    fake.pull_files[(s.repo, number)] = changed_files(s, base, head)
    fake.pull_commits[(s.repo, number)] = [{"sha": head, "commit": {"message": message}, "parents": [{}],
                                            "author": {"login": s.login}}]
    return pr


@unittest.skipUnless(E.have_tools(), "needs git and bash")
class GradeWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="e2e-grade-"))
        self.fake = FakeGitHub()
        self.net = FakeNetwork(self.fake)

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def assertNoStrayNetwork(self):
        self.assertEqual(self.net.unexpected, [])

    def assertOps(self, ops):
        job = ops.jobs["ops"]
        self.assertEqual(job.result, "success", job.log())
        return job

    # ------------------------------------------------------------------ baseline / before-after graphs
    def student_at_12(self):
        s = E.Student(self.tmp, self.fake)
        s.write_state("1.1", "reference", progress={"unlocked": ["0.1", "1.1"], "merged": ["0.1"]})
        s.commit("Merge pull request #2 from noa/ch1_1")
        s.write_state("1.2", "start", progress={"unlocked": ["0.1", "1.1", "1.2"], "merged": ["0.1", "1.1"]})
        mats = s.commit("Unlock chapter 1.2")                     # the bot's materials commit
        s.publish_main()
        E.git(s.dir, "checkout", "-q", "-b", "ch1_2")
        s.write_state("1.2", "reference", progress={"unlocked": ["0.1", "1.1", "1.2"], "merged": ["0.1", "1.1"]})
        head = s.commit("Hold the arm with kG")
        return s, mats, head

    @unittest.skipUnless(E.have_graded("ch1_2-baseline"), "run record_graded.py first")
    def test_baseline_graphs_through_the_workflow(self):
        s, mats, head = self.student_at_12()
        c = E.real_course()
        body = fill_template(prchecks.render_pr_template(c.chapter("1.2"), "en"), PROOF)
        pr = publish_pr(self.fake, s, 7, body, mats, head, ref="ch1_2", draft=True)
        act = E.Actions(self.tmp, self.net, s.dir, s.repo)
        act.stub_gradle(s.dir, E.graded("ch1_2-baseline"))
        run, ops = act.event("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
        self.assertOps(ops)
        job = run.jobs["grade/grade"]
        prep = job.step("prep").outputs
        self.assertEqual((prep["chapter"], prep["folder"], prep["run_hidden"], prep["pr_only"]),
                         ("1.2", "ch1_2", "false", "false"), job.log())
        self.assertEqual(prep["baseline"], mats)                  # the materials commit, not the student's
        self.assertEqual(job.step("baseline").outcome, "success", job.log())
        calls = act.grader_calls()
        self.assertEqual(len(calls), 1, calls)                     # draft PR: public set only
        p = calls[0]["props"]
        self.assertEqual((p["chapter"], p["set"]), ("1.2", "public"))
        bdir = Path(p["baseline"])
        self.assertEqual(bdir.resolve(), (s.dir / "build/baseline-src").resolve())
        # the "before" tree is the materials commit: the stub (not the student's code) of ArmControl
        mats_arm = (REAL_COURSE / "chapters/ch1_2/materials").rglob("*.java")
        for f in mats_arm:
            rel = f.relative_to(REAL_COURSE / "chapters/ch1_2/materials")
            self.assertEqual((bdir / rel).read_bytes().replace(b"\r\n", b"\n"),
                             f.read_bytes().replace(b"\r\n", b"\n"), rel)
            if (REAL_COURSE / "chapters/ch1_2/reference" / rel).exists():     # a file the student changes
                self.assertNotEqual((bdir / rel).read_bytes(), (s.dir / rel).read_bytes(), rel)
        self.assertEqual(job.result, "success", job.log())
        body = E.checklist_body(self.fake, s.repo, 7)
        self.assertIn("### Chapter 1.2 — Control on the motor", body)
        self.assertIn("**All checks pass.**", body)
        self.assertIn("This PR is a draft, so only the public scenarios ran.", body)    # R31
        check = E.course_check(self.fake, s.repo, head)
        # a draft ran the public set only: every check passes, but the required check isn't green
        # (R31: only a result with the hidden set can be; drafts can't merge anyway)
        self.assertEqual((check["conclusion"], check["app"]["id"]), ("action_required", E.APP_ID))
        self.assertEqual(check["output"]["title"], "Public checks pass: mark Ready for review to run the hidden checks")
        self.assertEqual(check["details_url"], f"https://github.com/{s.repo}/pull/7")
        self.assertFalse(self.fake.required_checks_pass(s.repo, head))
        assets = self.fake.branch_files(s.repo, grade.ASSETS_BRANCH)
        rec = json.loads((E.graded("ch1_2-baseline") / "public" / "results.json").read_text(encoding="utf-8"))
        for chk in rec["checks"]:
            if chk.get("graph"):
                self.assertIn(f"7/4242/public/{chk['graph']}", assets)
                self.assertIn(grade.raw_url(s.repo, f"7/4242/public/{chk['graph']}"), body)
        # the grader really ran a baseline ("before") run per scenario when this was recorded
        runs = json.loads((E.graded("ch1_2-baseline") / "baseline-runs.json").read_text())
        self.assertEqual(sorted(runs), sorted({c["scenario"] for c in rec["checks"]}))
        # least privilege: the student side only reads, and never writes anything to GitHub
        self.assertEqual(job.permissions, {"contents": "read", "pull-requests": "read"})
        self.assertEqual(job.concurrency["group"], f"grade-{s.repo}-7-run")
        writes = {t for m, _, t in self.fake.auth if m != "GET"}
        self.assertEqual(writes, {E.APP_TOKEN})                    # every write is the course side's
        self.assertEqual(self.fake.tokens_for("POST", r"/git/"), {E.APP_TOKEN})
        self.assertEqual(job.uploads[0]["name"], "course-grade")
        self.assertIn("public/results.json", job.uploads[0]["files"])
        self.assertIn("handoff.json", job.uploads[0]["files"])
        self.assertFalse(any(f.startswith("baseline-src/") for f in job.uploads[0]["files"]))
        self.assertNotIn("preview.json", job.uploads[0]["files"])  # the course re-reads the PR itself
        self.assertEqual(self.fake.artifacts[s.repo], [])          # consumed
        self.assertPreview(job, body)
        self.assertNoStrayNetwork()

    PREVIEW_STEP = "Checklist preview (this run's Summary page)"

    def assertPreview(self, job, posted: str):
        """The grade run's Summary has the checklist the course posted (same lines, push and sets,
        minus graph/log links), written with no token, and the log's notice links to it."""
        import re
        step = job.step(self.PREVIEW_STEP)
        self.assertEqual(step.outcome, "success", job.log())
        self.assertFalse(any("TOKEN" in k for k in step.env), step.env)
        self.assertIn("Checklist preview from this run.", job.summary)
        unlink = lambda t: re.sub(r" · \[(graph|log)\]\([^)]*\)( \[log\]\([^)]*\))?", "", t)
        lines = lambda t: [unlink(l) for l in st.strip(t).splitlines() if l.startswith(("- ", "push ", "**"))]
        self.assertEqual(lines(job.summary.split("\n\n", 1)[1]), lines(posted))
        self.assertNotIn("courseauto:state", job.summary)
        self.assertRegex(step.stdout, r"::notice title=Checklist preview::.*"
                                      r"https://github\.com/pulse-test/noa-robot/actions/runs/\d+")

    def test_no_baseline_for_chapters_without_baseline_graphs(self):
        s = E.Student(self.tmp, self.fake)
        s.write_state("0.1", "start", progress={"unlocked": ["0.1"], "merged": []})
        base = s.commit("Set up course settings")
        E.git(s.dir, "checkout", "-q", "-b", "ch0_1")
        s.write_state("0.1", "reference", progress={"unlocked": ["0.1"], "merged": []})
        head = s.commit("Stop the indexer when B is released")
        c = E.real_course()
        pr = publish_pr(self.fake, s, 3, fill_template(prchecks.render_pr_template(c.chapter("0.1"), "en")), base, head,
                        ref="ch0_1", draft=True)
        act = E.Actions(self.tmp, self.net, s.dir, s.repo)
        act.stub_gradle(s.dir, None)          # nothing recorded = the build fails
        run, ops = act.event("grade", "pull_request", E.pr_event("opened", pr, s.repo))
        self.assertOps(ops)
        job = run.jobs["grade/grade"]
        self.assertEqual(job.step("prep").outputs["baseline"], "")
        self.assertEqual(job.step("baseline").outcome, "skipped")
        self.assertNotIn("baseline", act.grader_calls()[0]["props"])
        # build failure: synthesized from the Gradle log, shown first; the required check fails
        self.assertEqual(job.result, "success", job.log())        # the runner did its job
        self.assertEqual(E.course_check(self.fake, s.repo, head)["conclusion"], "failure")
        self.assertFalse(self.fake.required_checks_pass(s.repo, head))
        body = E.checklist_body(self.fake, s.repo, 3)
        self.assertIn("The build failed", body)
        self.assertIn("';' expected", body)
        self.assertIn("The build failed", job.summary)               # the run's Summary says it first
        self.assertNoStrayNetwork()

    # ------------------------------------------------------------------ description edits
    @unittest.skipUnless(E.have_graded("ch0_1-reference"), "run record_graded.py first")
    def test_description_edit_rechecks_only_the_pr(self):
        s = E.Student(self.tmp, self.fake)
        s.write_state("0.1", "start", progress={"unlocked": ["0.1"], "merged": []})
        base = s.commit("Set up course settings")
        E.git(s.dir, "checkout", "-q", "-b", "ch0_1")
        s.write_state("0.1", "reference", progress={"unlocked": ["0.1"], "merged": []})
        head = s.commit("Stop the indexer when B is released")
        c = E.real_course()
        empty = prchecks.render_pr_template(c.chapter("0.1"), "en")
        pr = publish_pr(self.fake, s, 3, empty, base, head, ref="ch0_1")
        act = E.Actions(self.tmp, self.net, s.dir, s.repo)
        act.stub_gradle(s.dir, E.graded("ch0_1-reference"))
        run, ops = act.event("grade", "pull_request", E.pr_event("opened", pr, s.repo))
        self.assertOps(ops)
        job = run.jobs["grade/grade"]
        self.assertEqual(job.step("prep").outputs["run_hidden"], "true")
        self.assertEqual([x["props"]["set"] for x in act.grader_calls()], ["public", "hidden"])
        # behavior passes, the PR description is empty
        self.assertEqual(E.course_check(self.fake, s.repo, head)["conclusion"], "failure")
        state1 = E.checklist_state(self.fake, s.repo, 3)
        self.assertTrue(all(c_["status"] == "pass" for c_ in state1["view"]["checks"]))
        self.assertNotIn("Ready for review", E.checklist_body(self.fake, s.repo, 3))  # opened ready: hidden ran
        # the run's own Summary already said so (the empty template's PR-check ✗ lines included)
        self.assertPreview(job, E.checklist_body(self.fake, s.repo, 3))
        self.assertIn("to fix", job.summary)
        # the student fills in the description: an `edited` event, no Gradle, same push
        filled = fill_template(empty, "Only the indexer's stop changed: B released now stops the roller.")
        self.fake.pulls[(s.repo, 3)]["body"] = filled
        ev = E.pr_event("edited", dict(pr, body=filled), s.repo, changes={"body": {"from": empty}})
        run2, ops2 = act.event("grade", "pull_request", ev)
        self.assertOps(ops2)
        job2 = run2.jobs["grade/grade"]
        self.assertEqual(job2.step("prep").outputs["pr_only"], "true")
        self.assertEqual(len(act.grader_calls()), 2)     # no new grader run
        self.assertEqual(job2.concurrency["group"], f"grade-{s.repo}-3-edit")
        self.assertEqual(job2.result, "success", job2.log())
        self.assertEqual(job2.uploads[0]["files"], ["handoff.json"])
        self.assertEqual(job2.step(self.PREVIEW_STEP).outcome, "skipped")      # nothing new to show
        self.assertEqual(E.course_check(self.fake, s.repo, head)["conclusion"], "success")
        self.assertTrue(self.fake.required_checks_pass(s.repo, head))
        state2 = E.checklist_state(self.fake, s.repo, 3)
        self.assertEqual(st.pushes(state2), 1)
        self.assertIn("**All checks pass.**", E.checklist_body(self.fake, s.repo, 3))
        self.assertNoStrayNetwork()


    # ------------------------------------------------------------------ draft / ready for review (R31)
    READY = "Public checks pass: mark Ready for review to run the hidden checks"
    RUNNING = "Public checks pass: the hidden checks are running"
    NUDGE = "mark it **Ready for review**"

    def ready_case(self):
        """A 0.1 PR opened as a draft, all of whose checks pass (public and hidden)."""
        s = E.Student(self.tmp, self.fake)
        s.write_state("0.1", "start", progress={"unlocked": ["0.1"], "merged": []})
        base = s.commit("Set up course settings")
        E.git(s.dir, "checkout", "-q", "-b", "ch0_1")
        s.write_state("0.1", "reference", progress={"unlocked": ["0.1"], "merged": []})
        head = s.commit("Stop the indexer when B is released")
        body = fill_template(prchecks.render_pr_template(E.real_course().chapter("0.1"), "en"),
                             "Only the indexer's stop changed: B released now stops the roller.")
        pr = publish_pr(self.fake, s, 3, body, base, head, ref="ch0_1", draft=True)
        act = E.Actions(self.tmp, self.net, s.dir, s.repo)
        act.stub_gradle(s.dir, E.graded("ch0_1-reference"))
        return s, head, pr, act

    def sets(self, act):
        return [x["props"]["set"] for x in act.grader_calls()]

    def mine(self, repo, head):
        return [c for c in self.fake.check_runs.get(repo, []) if c["head_sha"] == head and c["app"]["id"] == E.APP_ID]

    def ready(self, s):
        """The student clicks Ready for review (GitHub's PR object changes at once)."""
        self.fake.pulls[(s.repo, 3)]["draft"] = False

    @unittest.skipUnless(E.have_graded("ch0_1-reference"), "run record_graded.py first")
    def test_hidden_set_runs_only_when_ready_for_review(self):
        """Draft pushes: public only, a required check that isn't green, and the checklist says what
        makes the hidden set run. Ready for review: public then hidden on the same commit, green. A
        re-run of the draft-time run after the PR became ready follows the PR as it is now (the
        API), not the old payload."""
        s, head, pr, act = self.ready_case()
        # a draft push
        run, ops = act.event("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
        self.assertOps(ops)
        job = run.jobs["grade/grade"]
        self.assertEqual(job.step("prep").outputs["run_hidden"], "false")
        self.assertEqual(self.sets(act), ["public"])
        posted = E.checklist_body(self.fake, s.repo, 3)
        self.assertIn("**All checks pass.**", posted)
        self.assertIn(self.NUDGE, posted)
        self.assertIn(self.NUDGE, job.summary)                     # the run's own preview says it too
        self.assertPreview(job, posted)
        check = E.course_check(self.fake, s.repo, head)
        self.assertEqual((check["conclusion"], check["output"]["title"]), ("action_required", self.READY))
        self.assertFalse(self.fake.required_checks_pass(s.repo, head))
        # Ready for review: GitHub's ready_for_review run grades public, then hidden, on the same commit
        self.ready(s)
        run, ops = act.event("grade", "pull_request", E.pr_event("ready_for_review", dict(pr, draft=False), s.repo))
        self.assertOps(ops)
        self.assertEqual(run.jobs["grade/grade"].step("prep").outputs["run_hidden"], "true")
        self.assertEqual(self.sets(act), ["public", "public", "hidden"])
        posted = E.checklist_body(self.fake, s.repo, 3)
        self.assertIn("public + hidden scenarios", posted)
        self.assertNotIn(self.NUDGE, posted)
        self.assertEqual(E.course_check(self.fake, s.repo, head)["conclusion"], "success")
        self.assertTrue(self.fake.required_checks_pass(s.repo, head))
        self.assertEqual(st.pushes(E.checklist_state(self.fake, s.repo, 3)), 1)   # one commit, one push
        self.assertEqual(self.fake.reruns, [])
        # "Re-run jobs" on the draft-time run: GitHub sends the old payload (draft: true)
        run, ops = act.event("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
        self.assertOps(ops)
        self.assertEqual(run.jobs["grade/grade"].step("prep").outputs["run_hidden"], "true")
        self.assertEqual(self.sets(act)[-2:], ["public", "hidden"])
        self.assertTrue(self.fake.required_checks_pass(s.repo, head))
        # back to draft (converted_to_draft doesn't grade), then a push: public only, not green
        self.fake.pulls[(s.repo, 3)]["draft"] = True
        run, ops = act.event("grade", "pull_request", E.pr_event("synchronize", dict(pr, draft=False), s.repo))
        self.assertEqual(run.jobs["grade/grade"].step("prep").outputs["run_hidden"], "false")
        self.assertEqual(self.sets(act)[-1], "public")
        self.assertEqual(E.course_check(self.fake, s.repo, head)["conclusion"], "action_required")
        self.assertFalse(self.fake.required_checks_pass(s.repo, head))
        self.assertNoStrayNetwork()

    @unittest.skipUnless(E.have_graded("ch0_1-reference"), "run record_graded.py first")
    def test_ready_clicked_while_the_draft_run_is_going(self):
        """The race: the draft's public-only run is still going when Ready for review is clicked.
        GitHub starts the ready_for_review run in the same concurrency group, which cancels the
        draft run; the cancelled run's artifact (upload-artifact runs on always()) must never
        count, whichever order course-ops sees the two in. No second push needed."""
        s, head, pr, act = self.ready_case()
        act.caller("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
        draft_run = self.fake.runs[s.repo][-1]
        draft_run["conclusion"] = "cancelled"                       # cancelled by the next run
        self.ready(s)
        # course-ops passes while the ready_for_review run is still going
        going = {"id": act.next_run, "path": ".github/workflows/grade.yml", "event": "pull_request",
                 "status": "in_progress", "head_sha": head, "run_attempt": 1}
        act.next_run += 1
        self.fake.add_run(s.repo, going)
        job = act.ops().jobs["ops"]
        self.assertIn("superseded: the run was cancelled", job.summary)
        self.assertEqual(self.mine(s.repo, head), [])               # nothing posted from the draft run
        self.assertEqual(self.fake.reruns, [])
        self.assertEqual(self.fake.artifacts[s.repo], [])          # consumed
        # the ready_for_review run ends: public + hidden, green
        going["status"], going["conclusion"] = "completed", "cancelled"   # (the placeholder: stands in for it)
        act.caller("grade", "pull_request", E.pr_event("ready_for_review", dict(pr, draft=False), s.repo))
        self.assertOps(act.ops())
        self.assertEqual(self.sets(act), ["public", "public", "hidden"])
        self.assertEqual([c["conclusion"] for c in self.mine(s.repo, head)], ["success"])
        self.assertTrue(self.fake.required_checks_pass(s.repo, head))
        # the same, with both artifacts waiting in one pass (the cancelled one is older)
        s.write_state("0.1", "reference", progress={"unlocked": ["0.1"], "merged": []},
                      extra={"notes/n.txt": "x\n"})
        head2 = s.commit("Note what changed")
        act.stub_gradle(s.dir, E.graded("ch0_1-reference"))         # write_state put the real gradlew back
        self.fake.pulls[(s.repo, 3)]["head"]["sha"] = head2
        pr2 = dict(pr, draft=False, head=dict(pr["head"], sha=head2))
        act.caller("grade", "pull_request", E.pr_event("synchronize", pr2, s.repo))
        self.fake.runs[s.repo][-1]["conclusion"] = "cancelled"
        act.caller("grade", "pull_request", E.pr_event("synchronize", pr2, s.repo))
        job = act.ops().jobs["ops"]
        self.assertIn("superseded", job.summary)
        self.assertEqual([c["conclusion"] for c in self.mine(s.repo, head2)], ["success"])
        self.assertNoStrayNetwork()

    @unittest.skipUnless(E.have_graded("ch0_1-reference"), "run record_graded.py first")
    def test_draft_run_handled_after_ready_for_review(self):
        """The other race: the draft run finished just before Ready for review was clicked, and
        course-ops handles it after. Its result is public-only on a now-ready PR: not green,
        "the hidden checks are running" while GitHub's ready_for_review run is there; and if no
        newer run of the commit exists, course-ops re-runs the grade run itself (whose prepare
        reads the PR as it is now), so the student never has to push again."""
        s, head, pr, act = self.ready_case()
        act.caller("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
        draft_id = self.fake.runs[s.repo][-1]["id"]
        self.ready(s)
        # (a) GitHub's ready_for_review run is queued: wait for it
        queued = {"id": act.next_run, "path": ".github/workflows/grade.yml", "event": "pull_request",
                  "status": "queued", "head_sha": head, "run_attempt": 1}
        act.next_run += 1
        self.fake.add_run(s.repo, queued)
        self.assertOps(act.ops())
        check = E.course_check(self.fake, s.repo, head)
        self.assertEqual((check["conclusion"], check["output"]["title"]), ("action_required", self.RUNNING))
        self.assertFalse(self.fake.required_checks_pass(s.repo, head))
        self.assertEqual(self.fake.reruns, [])
        self.assertNotIn(self.NUDGE, E.checklist_body(self.fake, s.repo, 3))     # not a draft any more
        # (b) no newer run of this commit (say GitHub never started one): course-ops re-runs it
        self.fake.runs[s.repo].remove(queued)
        self.fake.pulls[(s.repo, 3)]["draft"] = True
        act.caller("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))     # a draft-time run
        stale_id = self.fake.runs[s.repo][-1]["id"]
        self.ready(s)
        self.assertOps(act.ops())
        self.assertEqual(self.fake.reruns, [stale_id])
        self.assertEqual(self.fake.tokens_for("POST", r"/rerun$"), {E.APP_TOKEN})
        self.assertEqual(E.course_check(self.fake, s.repo, head)["output"]["title"], self.RUNNING)
        # GitHub re-runs it with the ORIGINAL payload (draft: true); prepare reads the PR now
        act.ctx.run_attempt = "2"
        run, ops = act.event("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
        self.assertEqual(run.jobs["grade/grade"].step("prep").outputs["run_hidden"], "true")
        self.assertEqual(self.sets(act)[-2:], ["public", "hidden"])
        self.assertEqual(E.course_check(self.fake, s.repo, head)["conclusion"], "success")
        self.assertTrue(self.fake.required_checks_pass(s.repo, head))
        self.assertEqual(self.fake.reruns, [stale_id])                 # nothing more
        # a re-run that can't bring the hidden set (attempts used up) asks for a push instead
        act.ctx.run_attempt = str(9)
        self.fake.pulls[(s.repo, 3)]["draft"] = True
        act.caller("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
        self.ready(s)
        self.assertOps(act.ops())
        self.assertEqual(self.fake.reruns, [stale_id])
        self.assertEqual(E.course_check(self.fake, s.repo, head)["output"]["title"], self.READY)
        del draft_id
        self.assertNoStrayNetwork()


class RegressionTest(unittest.TestCase):
    """A later chapter breaking an earlier one: real grader output where the regression run of
    the previous milestone fails (record_graded.py marks 0.1 as a milestone in a course copy,
    since no milestone chapter is written yet)."""

    @unittest.skipUnless(E.have_graded("ch1_1-regressed"), "run record_graded.py first")
    def test_regression_blocks_and_says_what_broke(self):
        rec = E.graded("ch1_1-regressed") / "public"
        raw = json.loads((rec / "results.json").read_text(encoding="utf-8"))
        reg = raw["regression"]
        self.assertEqual(reg["milestone"], "0.1")
        self.assertEqual(reg["status"], "fail")
        self.assertIn("0.1.2-stops", reg["failed"])
        self.assertTrue(all(c["status"] == "pass" for c in raw["checks"]))     # 1.1 itself passes
        fake = FakeGitHub()
        net = FakeNetwork(fake)
        c = E.real_course()
        body = fill_template(prchecks.render_pr_template(c.chapter("1.1"), "en"),
                             "![g](https://github.com/user-attachments/assets/1) The arm now goes the right way "
                             "and brakes because inversion and brake mode are set.")
        fake.pulls[(REPO, 4)] = E.pr_object(REPO, 4, body=body, head_ref="ch1_1", head_sha="b" * 40)
        fake.pull_files[(REPO, 4)] = [{"filename": "src/main/java/frc/robot/subsystems/arm/Arm.java"}]
        fake.pull_commits[(REPO, 4)] = [{"sha": "b" * 40, "commit": {"message": "Invert the arm motor"}, "parents": [{}]}]
        ev = E.pr_event("synchronize", fake.pulls[(REPO, 4)], REPO)
        with tempfile.TemporaryDirectory() as d, offline(net):
            code, _, summary, out = cli(grade.main, ["report", "--course-root", str(REAL_COURSE), "--student-root", d,
                                                     "--public", str(rec)], event=ev, repo=REPO)
        self.assertEqual(code, 1, out)                              # a regression ✗ blocks the merge
        body = E.checklist_body(fake, REPO, 4, author=None)
        self.assertIn("Regression (`0.1` public scenario): ✗ `0.1.2-stops`", body)
        self.assertNotIn("All checks pass", body)
        self.assertIn("1 to fix", body.replace("**", ""))
        state = E.checklist_state(fake, REPO, 4, author=None)
        self.assertEqual(state["pushLog"][-1][1], 1)                # counted as a ✗ push
        self.assertEqual(net.unexpected, [])


class EventModeTest(unittest.TestCase):
    """5.3 event mode end to end: /event-start -> the grade run is re-run with -Pevent -> a fix
    pushed within 10 minutes passes, measured from the push, not from when grading finished."""

    def results_dir(self, root: Path, status: str) -> Path:
        d = root / status / "public"
        d.mkdir(parents=True)
        res = {"schema": 1, "chapter": "5.3", "set": "public", "graderVersion": "1.0.0", "commit": None,
               "build": {"ok": True, "message": None}, "contract": {"allowedFilesViolations": [], "proFeatures": []},
               "checks": [{"id": "5.3.2-fixed", "task": 2, "kind": "realtime", "status": status,
                           "value": 1 if status == "pass" else 0, "limit": 1, "comparator": "==", "unit": None,
                           "scenario": "match", "seed": 1, "variation": None, "runs": [1], "graph": None,
                           "log": None, "pattern": None, "window": None, "simTime": None, "stackTrace": None}],
               "regression": None, "durationSec": 30}
        (d / "results.json").write_text(json.dumps(res), encoding="utf-8")
        return d.parent

    @unittest.skipUnless(E.have_tools(), "needs git and bash")
    def test_event_round(self):
        tmp = Path(tempfile.mkdtemp(prefix="e2e-event-"))
        try:
            fake = FakeGitHub()
            net = FakeNetwork(fake)
            s = E.Student(tmp, fake)
            (s.dir / "course.yml").write_bytes(s.course_yml())
            base = s.commit("Start 5.3")
            E.git(s.dir, "checkout", "-q", "-b", "ch5_3")
            (s.dir / "src").mkdir()
            (s.dir / "src/Robot.java").write_text("class Robot {}\n")
            head1 = s.commit("Run the event checklist")
            body = ("<!-- courseauto:chapter=5.3 -->\n<!-- courseauto:proof -->\nThe robot recovers because the code "
                    "now checks the sensor before using it.\n<!-- courseauto:ai -->\n- [x] nothing <!-- ai:nothing -->\n"
                    "<!-- courseauto:end -->\n")

            def course_with_53(dest, with_=None):     # real automation + the fixture course's 5.3
                E.course_copy(dest)
                shutil.rmtree(dest / "chapters")
                shutil.copytree(FIXTURE_COURSE / "chapters", dest / "chapters")
                shutil.copy2(FIXTURE_COURSE / "roster.yml", dest / "roster.yml")

            act = E.Actions(tmp, net, s.dir, s.repo, checkouts={E.COURSE_REPO: course_with_53}, course=FIXTURE_COURSE)

            def grade_run(pr_):
                run, ops = act.event("grade", "pull_request", E.pr_event("synchronize", pr_, s.repo))
                self.assertEqual(ops.jobs["ops"].result, "success", ops.jobs["ops"].log())
                return run.jobs["grade/grade"]
            fail = self.results_dir(tmp / "rec", "fail")
            ok = self.results_dir(tmp / "rec", "pass")
            # push 1 at 10:00: event not started yet
            pr = publish_pr(fake, s, 9, body, base, head1, ref="ch5_3", draft=True, updated_at="2027-03-01T10:00:00Z")
            act.stub_gradle(s.dir, fail)
            job = grade_run(pr)
            self.assertEqual(job.step("prep").outputs["event_failure"], "")
            self.assertIn("reply `/event-start`", E.checklist_body(fake, s.repo, 9))
            # /event-start at 10:05 (the comment bumps the PR's updated_at, as GitHub does)
            first_run = fake.runs[s.repo][0]["id"]
            fake.pulls[(s.repo, 9)]["updated_at"] = "2027-03-01T10:05:30Z"
            hrun, hops = act.event("hint", "issue_comment",
                                   E.comment_event(s.repo, 9, "/event-start", at="2027-03-01T10:05:00Z"))
            hjob = hrun.jobs["hint/notify"]
            self.assertEqual(hjob.result, "success", hjob.log())
            self.assertEqual(hjob.permissions, {})                 # the student side only rings the bell
            self.assertEqual(hops.jobs["ops"].result, "success", hops.jobs["ops"].log())
            self.assertEqual(fake.reruns, [first_run])             # the course App re-runs the grade run
            self.assertEqual(fake.tokens_for("POST", r"/rerun$"), {E.APP_TOKEN})
            failure = E.checklist_state(fake, s.repo, 9)["event"]["failure"]
            self.assertIn(failure, ("dead-sensor", "wrong-can-id"))
            # the re-run: GitHub re-runs with the ORIGINAL event payload (push 1, 10:00)
            job = grade_run(pr)
            self.assertEqual(job.step("prep").outputs["event_failure"], failure)
            self.assertIn(f"-Pevent={failure}", act.grader_calls()[-1]["args"])
            self.assertIn("push your fix by `2027-03-01T10:15:00Z`", E.checklist_body(fake, s.repo, 9))
            # push 2 at 10:09 fixes it; grading finishes at 10:16 (updated_at moved on meanwhile)
            (s.dir / "src/Robot.java").write_text("class Robot { /* handle the fault */ }\n")
            head2 = s.commit("Handle the dead sensor")
            pr2 = publish_pr(fake, s, 9, body, base, head2, ref="ch5_3", draft=True, updated_at="2027-03-01T10:09:00Z")
            fake.pulls[(s.repo, 9)]["updated_at"] = "2027-03-01T10:16:00Z"
            act.stub_gradle(s.dir, ok)
            job = grade_run(pr2)
            self.assertIn(f"-Pevent={failure}", act.grader_calls()[-1]["args"])
            body_now = E.checklist_body(fake, s.repo, 9)
            self.assertIn("fixed in `4m 00s` (limit 10 min)", body_now, body_now)
            self.assertEqual(E.course_check(fake, s.repo, head2)["conclusion"], "success", body_now)
            # once passed, later runs don't inject the fault any more
            self.assertEqual(E.checklist_state(fake, s.repo, 9)["event"]["passedAt"], "2027-03-01T10:09:00Z")
            job = grade_run(pr2)
            self.assertEqual(job.step("prep").outputs["event_failure"], "")
            self.assertEqual(net.unexpected, [])
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


class UnsureAlertTest(unittest.TestCase):
    def test_unsure_goes_to_the_course_repo_with_the_app_token(self):
        fake = FakeGitHub()
        net = FakeNetwork(fake)
        fake.pulls[(REPO, 7)] = E.pr_object(REPO, 7, body="<!-- courseauto:chapter=1.2 -->", head_ref="ch1_2",
                                           head_sha="c" * 40)
        ev = E.pr_event("synchronize", fake.pulls[(REPO, 7)], REPO)
        with tempfile.TemporaryDirectory() as d, offline(net):
            code, _, _, out = cli(grade.main, ["report", "--course-root", str(FIXTURE_COURSE), "--student-root", d,
                                               "--chapter", "1.2", "--public", str(RESULTS / "hidden")],
                                  event=ev, repo=REPO, env={"COURSE_APP_TOKEN": E.APP_TOKEN,
                                                            "COURSE_REPO": "test-org/course"})
        issues = fake.issues["test-org/course"]
        self.assertEqual(len(issues), 1, out)
        self.assertIn("@mentor-user", issues[0]["body"])
        self.assertEqual(fake.tokens_for("POST", r"^/repos/test-org/course/issues$"), {E.APP_TOKEN})
        self.assertEqual(fake.tokens_for("POST", r"^/repos/%s/issues/7/comments$" % REPO), {"ghs_workflow_token"})


if __name__ == "__main__":
    unittest.main()
