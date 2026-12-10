"""End to end: every other courseauto path, each run the way GitHub runs it. Student-side
workflows run with no secrets and leave an artifact; `act.event` then runs the course repo's
course-ops.yml once, which does the privileged part with the course App's token.

- hints ladder: template hint.yml -> course notify.yml -> course-ops, on real 0.1 grader output
- materials delivery + chapter summary + reviewer: template next-chapter.yml -> course-ops on a merge
- AI review: review CLI on merged / edited PRs and submitted reviews, Claude API faked
- robot run: template robot-run.yml on an issue-form issue, real git checkout of the SHA
- mentor page + similarity: mentor-page.yml's build step on a fake org, real chapter diffs
- setup_student, assemble: their CLIs against the fake API / the real course
"""

import base64
import datetime
import io
import json
import re
import shutil
import tempfile
import unittest
import zipfile
from pathlib import Path

from helpers import REAL_COURSE, REAL_TEMPLATE

from courseauto import (assemble, materials, mentor_page, prchecks, review, reviewers, robot_run, setup_student,
                        state as st, wpilog)
from courseauto.common import load_yaml_text
import e2e_support as E
from fakes import FakeGitHub
from localgh import FakeNetwork, claude_answer, claude_error, cli, offline
from test_e2e_grade import fill_template, publish_pr

PNG = b"\x89PNG\r\n\x1a\n" + b"\0" * 64


@unittest.skipUnless(E.have_tools(), "needs git and bash")
class HintLadderTest(unittest.TestCase):
    """`/hint` on real grader output for 0.1's wrong/no-stop (the grader recognizes `never-stops`)."""

    @unittest.skipUnless(E.have_graded("ch0_1-no-stop"), "run record_graded.py first")
    def test_ladder_over_three_pushes(self):
        tmp = Path(tempfile.mkdtemp(prefix="e2e-hint-"))
        try:
            fake = FakeGitHub()
            net = FakeNetwork(fake)
            s = E.Student(tmp, fake)
            s.write_state("0.1", "start", progress={"unlocked": ["0.1"], "merged": []})
            base = s.commit("Set up course settings")
            E.git(s.dir, "checkout", "-q", "-b", "ch0_1")
            c = E.real_course()
            body = fill_template(prchecks.render_pr_template(c.chapter("0.1"), "en"),
                                 "Only the indexer changed: holding the bumper runs it toward the shooter.")
            act = E.Actions(tmp, net, s.dir, s.repo)
            rec = E.graded("ch0_1-no-stop")
            stops = c.chapter("0.1").check("0.1.2-stops")

            def push(i):
                s.write_state("0.1", "start", "no-stop", progress={"unlocked": ["0.1"], "merged": []},
                              extra={"notes/try.txt": f"try {i}\n"})
                head = s.commit(f"Try the indexer stop again ({i})")
                pr = publish_pr(fake, s, 3, body, base, head, ref="ch0_1", draft=True, updated_at=E.PUSH_TIMES[i])
                act.stub_gradle(s.dir, rec)
                _, ops = act.event("grade", "pull_request", E.pr_event("synchronize", pr, s.repo))
                self.assertEqual(ops.jobs["ops"].result, "success", ops.jobs["ops"].log())
                self.assertEqual(E.course_check(fake, s.repo, head)["conclusion"], "failure")   # 0.1.2-stops fails

            def hint(text, user="noa", user_type="User", on_pr=True, association="COLLABORATOR"):
                mine = lambda: [c for c in fake.comments.get((s.repo, 3), []) if c["user"]["login"] == E.APP_LOGIN
                                and "courseauto:reply-to=" in c["body"]]
                before = len(mine())
                run, ops = act.event("hint", "issue_comment",
                                     E.comment_event(s.repo, 3, text, user=user, user_type=user_type, on_pr=on_pr,
                                                     association=association))
                if "hint/notify" not in run.jobs:          # the caller's `if:` skipped the job
                    return None
                self.assertEqual(run.jobs["hint/notify"].result, "success", run.jobs["hint/notify"].log())
                self.assertEqual(ops.jobs["ops"].result, "success", ops.jobs["ops"].log())
                cs = mine()
                return cs[-1]["body"] if len(cs) > before else ""

            push(1)
            r = hint("/hint 2")
            self.assertIn("**Hint 1 of 3**", r)
            self.assertIn("This looks like a known mistake:", r)
            self.assertIn(stops["patterns"]["never-stops"]["en"], r)           # the recognized pattern
            self.assertIn("Hint 2 opens after this check has failed on 2 pushes (so far 1)", r)
            r = hint("/hint 2")
            self.assertIn("opens after this check has failed on 2 pushes (so far 1)", r)
            push(2)
            r = hint("thanks!\n/hint 0.1.2-stops")
            self.assertIn("**Hint 2 of 3**", r)
            self.assertIn(stops["hints"][1]["en"], r)
            push(3)
            r = hint("/hint 2")
            self.assertIn("**Hint 3 of 3**", r)
            self.assertIn(stops["hints"][2]["en"], r)
            self.assertIn("https://pulse-test.github.io/frc-course/chapters/ch0_1/#task-2", r)
            self.assertIn("need help", r)
            r = hint("/hint 2")
            self.assertIn("All 3 hints", r)
            # bots, strangers (the repo is public) and plain issues never get hints
            self.assertEqual(hint("/hint 2", user="github-actions[bot]", user_type="Bot"), "")
            self.assertEqual(hint("/hint 2", user="mallory", association="NONE"), "")
            self.assertEqual(hint("/event-start", user="mallory", association="CONTRIBUTOR"), "")
            self.assertIsNone(hint("/hint 2", on_pr=False))
            state = E.checklist_state(fake, s.repo, 3)
            self.assertEqual([h["level"] for h in state["hintLog"]], [1, 2, 3])
            self.assertEqual(state["hints"], {"0.1.2-stops": 3})
            self.assertEqual(st.pushes(state), 3)
            self.assertIn("All 3 hints used", E.checklist_body(fake, s.repo, 3))
            self.assertEqual({t for m, _, t in fake.auth if m != "GET"}, {E.APP_TOKEN})   # only the course writes
            # the same comment reported again (a re-run, or a forged notify) is answered once
            ev = E.comment_event(s.repo, 3, "/hint 2", comment_id=777001)
            act.event("hint", "issue_comment", ev)
            act.event("hint", "issue_comment", ev)
            replies = [c for c in fake.comments[(s.repo, 3)] if "reply-to=777001 " in c["body"]]
            self.assertEqual(len(replies), 1)
            self.assertEqual(net.unexpected, [])
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


@unittest.skipUnless(E.have_tools(), "needs git and bash")
class MaterialsDeliveryTest(unittest.TestCase):
    """A merged 0.1 PR: next-chapter.yml delivers 1.1's materials as one bot commit; main then
    equals DESIGN §3's "start of 1.1" (template + 0.1 reference + 1.1 materials)."""

    def test_merge_unlocks_the_next_chapter(self):
        tmp = Path(tempfile.mkdtemp(prefix="e2e-mat-"))
        try:
            fake = FakeGitHub()
            fake.rulesets["pulse-test/noa-robot"] = [setup_student.ruleset_body(E.APP_ID)]   # the App may bypass
            net = FakeNetwork(fake)
            s = E.Student(tmp, fake)
            s.write_state("0.1", "reference", progress={"unlocked": ["0.1"], "merged": []})
            merge = s.commit("Merge pull request #3 from noa/ch0_1")
            s.publish_main()                                       # main right after the merge
            c = E.real_course()
            body = fill_template(prchecks.render_pr_template(c.chapter("0.1"), "en"),
                                 "Only the indexer changed: holding the bumper runs it toward the shooter.")
            pr = E.pr_object(s.repo, 3, body=body, head_ref="ch0_1", head_sha=merge, merged=True)
            fake.pulls[(s.repo, 3)] = pr
            # the checklist the grade job left on the PR (the summary reads it)
            state = st.new_state("0.1")
            state["pushLog"] = [["abc1234", 1], ["def5678", 0]]
            state["hints"] = {"0.1.2-stops": 1}
            state["view"] = {"checks": [{"id": "0.1.2-spins", "task": 2, "status": "pass",
                                         "graphUrl": "https://raw.githubusercontent.com/x/y/grader-assets/3/1/public/graphs/0.1.2-spins.png"}]}
            fake.add_comment(s.repo, 3, st.CHECKLIST_MARKER + "\n" + st.encode(state), E.APP_LOGIN)
            # a student's own comment carrying the marker (forged state) is never read as ours
            forged = st.new_state("0.1")
            forged["pushLog"] = [["fffffff", 0]]
            fake.add_comment(s.repo, 3, st.CHECKLIST_MARKER + "\n" + st.encode(forged), "noa")
            act = E.Actions(tmp, net, s.dir, s.repo, anthropic_key=None)
            run, ops = act.event("next-chapter", "pull_request", E.pr_event("closed", pr, s.repo))
            job = run.jobs["notify/notify"]
            self.assertEqual(job.result, "success", job.log())
            self.assertEqual(job.permissions, {})
            self.assertEqual(ops.jobs["ops"].result, "success", ops.jobs["ops"].log())
            main = fake.branch_files(s.repo, "main")
            head = fake.refs[(s.repo, "main")]
            msgs, sha = [], head
            while sha:
                msgs.append(fake.commits[sha]["message"])
                sha = (fake.commits[sha]["parents"] or [None])[0]
            self.assertEqual(msgs, ["Record reviewer for chapter 0.1", "Unlock chapter 1.1", "seed"])
            self.assertEqual(fake.tokens_for("PATCH", r"/git/refs/heads/main$"), {E.APP_TOKEN})
            # main == assemble("1.1", start), apart from the bot's own files and course.yml
            with tempfile.TemporaryDirectory() as d:
                assemble.assemble(c, REAL_TEMPLATE, "1.1", "start", Path(d) / "s", force=True)
                want = E.tree_files(Path(d) / "s")
            skip = {materials.PROGRESS, materials.PR_TEMPLATE, "course.yml"}
            norm = lambda b: b.replace(b"\r\n", b"\n")
            other = ("ctre_sim/", "logs/", ".github/workflows/")     # the callers setup_student filled in
            want = {k: norm(v) for k, v in want.items() if k not in skip and not k.startswith(other)}
            got = {k: norm(v) for k, v in main.items() if k not in skip and not k.startswith(other)}
            self.assertEqual(sorted(set(want) ^ set(got)), [])
            self.assertEqual([k for k in want if want[k] != got[k]], [])
            tpl = main[materials.PR_TEMPLATE].decode("utf-8")
            self.assertEqual(prchecks.chapter_from_body(tpl), "1.1")
            prog = load_yaml_text(main[materials.PROGRESS].decode("utf-8"))
            self.assertEqual(prog, {"unlocked": ["0.1", "1.1"], "merged": ["0.1"],
                                    "reviews": [{"chapter": "0.1", "reviewer": None, "at": prog["reviews"][0]["at"],
                                                 "pr": 3}]})
            comments = [x["body"] for x in fake.comments[(s.repo, 3)]]
            self.assertTrue(any("**Chapter `1.1` (The device) is unlocked.**" in b for b in comments), comments)
            summ = next(b for b in comments if "<!-- courseauto:summary -->" in b)
            self.assertIn(c.chapter("0.1").data["summary"]["en"], summ)
            self.assertIn("**Pushes:** `2` (`1` with a ✗)", summ)
            self.assertIn("[graph](https://raw.githubusercontent.com/", summ)
            rv = next(b for b in comments if reviewers.MARKER in b)
            self.assertIn("AI review plus the mentor's weekly sample", rv)     # nobody else merged 0.1
            # re-running the job (GitHub re-run) changes nothing on main, and posts nothing twice
            n = len(fake.comments[(s.repo, 3)])
            act.event("next-chapter", "pull_request", E.pr_event("closed", pr, s.repo))
            self.assertEqual(fake.refs[(s.repo, "main")], head)
            self.assertEqual(len(fake.comments[(s.repo, 3)]), n)
            self.assertEqual(net.unexpected, [])
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

    def test_unmerged_close_does_nothing(self):
        tmp = Path(tempfile.mkdtemp(prefix="e2e-mat-"))
        try:
            fake = FakeGitHub()
            net = FakeNetwork(fake)
            pr = E.pr_object("pulse-test/noa-robot", 3, body="", head_ref="ch0_1", head_sha="a" * 40, state="closed")
            act = E.Actions(tmp, net, tmp, "pulse-test/noa-robot")
            run = act.caller("next-chapter", "pull_request", E.pr_event("closed", pr, "pulse-test/noa-robot"))
            self.assertEqual({k: v.result for k, v in run.jobs.items()}, {"notify": "skipped"})
            self.assertEqual(fake.artifacts.get("pulse-test/noa-robot", []), [])
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

    def test_pro_and_unwritten_chapters(self):
        """After 1.4 with `pro: true`: the Pro chapter's own PR template, and 1.5 (not written yet)
        unlocks in the progress file with a note."""
        fake = FakeGitHub()
        fake.seed_branch("pulse-test/dan-robot", "main", {"README.md": b"x"})
        net = FakeNetwork(fake)
        c = E.real_course()
        with tempfile.TemporaryDirectory() as d, offline(net):
            Path(d, "course.yml").write_text("name: Dan\nlanguage: he\npro: true\n", encoding="utf-8")
            pr = E.pr_object("pulse-test/dan-robot", 12, body="<!-- courseauto:chapter=1.4 -->", head_ref="ch1_4",
                             head_sha="a" * 40, merged=True)
            code, _, _, out = cli(materials.main, ["unlock", "--course-root", str(REAL_COURSE), "--student-root", d],
                                  event=E.pr_event("closed", pr, "pulse-test/dan-robot"), repo="pulse-test/dan-robot",
                                  env={"COURSE_APP_TOKEN": E.APP_TOKEN})
        self.assertEqual(code, 0, out)
        main = fake.branch_files("pulse-test/dan-robot", "main")
        self.assertIn(".github/PULL_REQUEST_TEMPLATE/pro.md", main)
        if (REAL_COURSE / "chapters/ch1_5/chapter.yml").exists():   # 1.5 written: its core template
            self.assertIn(materials.PR_TEMPLATE, main)
        else:                                                         # not written: no core template yet
            self.assertNotIn(materials.PR_TEMPLATE, main)
        for f in (REAL_COURSE / "chapters/pro/materials").rglob("*"):
            if f.is_file() and ".github" not in f.parts:
                self.assertIn(f.relative_to(REAL_COURSE / "chapters/pro/materials").as_posix(), main)
        prog = load_yaml_text(main[materials.PROGRESS].decode())
        self.assertEqual(prog["unlocked"][-2:], ["pro", "1.5"])
        note = fake.comments[("pulse-test/dan-robot", 12)][0]["body"]
        self.assertIn('dir="rtl"', note)
        if not (REAL_COURSE / "chapters/ch1_5/chapter.yml").exists():
            self.assertIn("עוד לא פורסם", note)                 # 1.5 isn't published yet (Hebrew)

    def test_deliver_catch_up(self):
        fake = FakeGitHub()
        fake.seed_branch("pulse-test/noa-robot", "main", {materials.PROGRESS: b"unlocked: ['0.1', '1.1']\nmerged: ['0.1']\n"})
        with offline(FakeNetwork(fake)):
            code, _, _, out = cli(materials.main, ["deliver", "--course-root", str(REAL_COURSE), "--repo",
                                                   "pulse-test/noa-robot", "--chapter", "1.1"],
                                  env={"COURSE_APP_TOKEN": E.APP_TOKEN})
        self.assertEqual(code, 0, out)
        main = fake.branch_files("pulse-test/noa-robot", "main")
        mats = REAL_COURSE / "chapters/ch1_1/materials"
        for f in mats.rglob("*"):
            rel = f.relative_to(mats).as_posix()
            if f.is_file() and not rel.startswith(".github/"):
                self.assertEqual(main[rel], f.read_bytes())
        # the English PR template the materials ship (the Hebrew copy is for Hebrew students only)
        self.assertEqual(main[materials.PR_TEMPLATE], (mats / materials.PR_TEMPLATE).read_bytes())
        self.assertNotIn(materials.PR_TEMPLATE_HE, main)


class ReviewersTest(unittest.TestCase):
    """Rotation over a sequence of merges, with history in each student's progress file."""

    def test_rotation_over_a_term(self):
        fake = FakeGitHub()
        roster = {"org": "pulse-test", "students": [{"github": g, "language": "en"} for g in ("noa", "dan", "lior", "maya")]}
        for g in ("noa", "dan", "lior", "maya"):
            fake.seed_branch(f"pulse-test/{g}-robot", "main", {materials.PROGRESS: b"merged: ['0.1']\n"})
        c = E.real_course()
        picks = []
        with offline(FakeNetwork(fake)):
            for i, author in enumerate(["noa", "dan", "noa", "lior", "noa", "maya", "noa"]):
                pr = E.pr_object(f"pulse-test/{author}-robot", 10 + i, body="<!-- courseauto:chapter=0.1 -->",
                                 head_ref="ch0_1", head_sha="a" * 40, merged=True, author=author)
                # each merge is its own chapter record for the author: use a fresh chapter id per round
                r = reviewers.assign(fake.client(), roster=roster, repo=f"pulse-test/{author}-robot", pr=pr,
                                     course=c, chapter_id="0.1", at=f"2027-02-0{i + 1}T00:00:00Z")
                picks.append((author, r))
                # forget this round's record so the next merge of the same author records again
                prog = load_yaml_text(fake.branch_files(f"pulse-test/{author}-robot", "main")[materials.PROGRESS].decode())
                for rv in prog.get("reviews") or []:
                    rv["chapter"] = f"done-{i}"
                fake.seed_branch(f"pulse-test/{author}-robot", "main", {materials.PROGRESS: E.dump_yaml(prog).encode()})
        for author, r in picks:
            self.assertNotEqual(author, r)
        noa = [r for a, r in picks if a == "noa"]
        self.assertTrue(all(a != b for a, b in zip(noa, noa[1:])), noa)        # never the same pair twice in a row
        counts = {g: sum(1 for _, r in picks if r == g) for g in ("noa", "dan", "lior", "maya")}
        self.assertLessEqual(max(counts.values()) - min(v for k, v in counts.items() if k != "noa"), 2, counts)
        self.assertIn(("pulse-test/noa-robot", 10, [picks[0][1]]), fake.requested_reviewers)


class AiReviewTest(unittest.TestCase):
    """review CLI with the Claude API faked (never the real API)."""

    @classmethod
    def setUpClass(cls):
        cls.root = Path(tempfile.mkdtemp(prefix="e2e-review-course-"))
        shutil.copytree(REAL_COURSE / "chapters", cls.root / "chapters")
        (cls.root / "roster.yml").write_text(
            "org: pulse-test\nmentor: mentor-login\nstudents:\n  - {github: noa, name: Noa Levi, language: en}\n"
            "  - {github: dan, name: Dan, language: en}\n", encoding="utf-8")

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.root, ignore_errors=True)

    def run_review(self, kind, event, net, key="sk-ant-fake"):
        with tempfile.TemporaryDirectory() as d, offline(net):
            return cli(review.main, [kind, "--course-root", str(self.root), "--student-root", d],
                       event=event, repo="pulse-test/noa-robot",
                       env={"ANTHROPIC_API_KEY": key} if key else {"ANTHROPIC_API_KEY": None})

    def proof_pr(self, proof):
        c = E.real_course()
        body = fill_template(prchecks.render_pr_template(c.chapter("1.1"), "en"), proof)
        return E.pr_object("pulse-test/noa-robot", 4, body=body, head_ref="noa/ch1_1", head_sha="a" * 40, merged=True,
                           author="noa")

    def test_merged_proof_gets_advice_and_label(self):
        fake = FakeGitHub()
        ans = {"right_signals": "yes", "explains_cause": "no", "nothing_unexplained": "yes", "revise": True,
               "comment": "Your graph shows `Arm/PositionDegrees` falling at `1.2 s`. What is the motor doing then?"}
        net = FakeNetwork(fake, claude=claude_answer(ans))
        img = "https://github.com/user-attachments/assets/1b2c3d4e-noa"
        net.files[img] = PNG
        proof = (f"![graph]({img})\n![x](https://evil.example/steal.png)\n"
                 "Noa here (noa on GitHub, pulse-test/noa-robot): the arm now turns the right way, see @dan's review.")
        pr = self.proof_pr(proof)
        code, _, summary, out = self.run_review("proof", E.pr_event("closed", pr, "pulse-test/noa-robot"), net)
        self.assertEqual(code, 0, out)
        req, headers = net.claude_requests[0]
        self.assertEqual(req["model"], "claude-opus-5-5")
        self.assertEqual(req["output_config"]["format"]["type"], "json_schema")
        self.assertEqual(req["output_config"]["effort"], "medium")
        self.assertNotIn("temperature", req)
        self.assertEqual({k.lower(): v for k, v in headers.items()}["x-api-key"], "sk-ant-fake")
        sent = json.dumps(req).lower()
        for secret in ("noa", "pulse-test", "@dan", "evil.example", "user-attachments"):
            self.assertNotIn(secret, sent.replace("anomal", ""))
        self.assertEqual(sum(1 for b in req["messages"][0]["content"] if b["type"] == "image"), 1)
        # only the GitHub attachment was fetched; nothing went to the other host, no token anywhere off GitHub
        self.assertEqual([u for u, _ in net.downloads], [img])
        self.assertEqual(net.unexpected, [])
        comment = fake.comments[("pulse-test/noa-robot", 4)][0]["body"]
        self.assertIn("What is the motor doing then?", comment)
        self.assertEqual(fake.labels[("pulse-test/noa-robot", 4)], ["revise-suggested"])

    def test_api_failures_never_fail_the_job(self):
        for claude in (claude_error(529, "Overloaded"), claude_answer({}, stop_reason="max_tokens"),
                       claude_answer({}, stop_reason="refusal")):
            fake = FakeGitHub()
            net = FakeNetwork(fake, claude=claude)
            pr = self.proof_pr("The arm turns the right way now because the motor is inverted in the config.")
            code, _, summary, out = self.run_review("proof", E.pr_event("closed", pr, "pulse-test/noa-robot"), net)
            self.assertEqual(code, 0, out)
            self.assertIn("AI review didn't run this time", summary)
            self.assertNotIn(("pulse-test/noa-robot", 4), fake.labels)
        # peer review: the line-comment count is still posted when the API is down
        fake = FakeGitHub()
        net = FakeNetwork(fake, claude=claude_error(500, "boom"))
        pr = self.proof_pr("x")
        fake.review_comments[("pulse-test/noa-robot", 4, 77)] = [{"path": "A.java", "line": 3, "body": "units?"}]
        code, _, _, out = self.run_review("peer", E.review_event(pr, "pulse-test/noa-robot", 77, "dan", "LGTM"), net)
        self.assertEqual(code, 0, out)
        self.assertIn("lineComments=1 ok=false", fake.comments[("pulse-test/noa-robot", 4)][0]["body"])
        # a stranger's review on the public repo: no AI call (cost), no comment
        n = len(net.claude_requests)
        code, _, _, out = self.run_review("peer", E.review_event(pr, "pulse-test/noa-robot", 78, "mallory", "nice",
                                                                association="NONE"), net)
        self.assertEqual(code, 0, out)
        self.assertEqual(len(net.claude_requests), n)
        self.assertEqual(len(fake.comments[("pulse-test/noa-robot", 4)]), 1)

    def test_edit_triggers_rereview_only_with_revise_label(self):
        fake = FakeGitHub()
        ans = {"right_signals": "yes", "explains_cause": "yes", "nothing_unexplained": "yes", "revise": False,
               "comment": "Clear."}
        net = FakeNetwork(fake, claude=claude_answer(ans))
        old = self.proof_pr("The arm turns the right way now.")
        new = self.proof_pr("The arm turns the right way now because the motor output is inverted in the config.")
        ev = E.pr_event("edited", dict(new, labels=[{"name": "revise-suggested"}]), "pulse-test/noa-robot",
                        changes={"body": {"from": old["body"]}})
        self.run_review("proof", ev, net)
        self.assertEqual(len(net.claude_requests), 1)
        ev_nolabel = E.pr_event("edited", new, "pulse-test/noa-robot", changes={"body": {"from": old["body"]}})
        code, _, _, out = self.run_review("proof", ev_nolabel, net)
        self.assertEqual(len(net.claude_requests), 1, out)
        self.assertIn("No changes suggested.", fake.comments[("pulse-test/noa-robot", 4)][0]["body"])

    def test_no_key_skips_with_a_note(self):
        fake = FakeGitHub()
        net = FakeNetwork(fake)
        code, _, summary, _ = self.run_review("proof", E.pr_event("closed", self.proof_pr("x y z w v u"), "pulse-test/noa-robot"),
                                              net, key=None)
        self.assertEqual(code, 0)
        self.assertIn("no `ANTHROPIC_API_KEY`", summary)
        self.assertEqual(net.claude_requests, [])


def robot_log(runtime="kRoboRIO2", sha="", dirty="All changes committed") -> bytes:
    w = wpilog.Writer("AdvantageKit")
    for k, v in (("RuntimeType", runtime), ("GitSHA", sha), ("GitDirty", dirty), ("ProjectName", "robot")):
        w.start("/RealMetadata/" + k, "string", ts=0)
        w.append("/RealMetadata/" + k, v, ts=0)
    return w.bytes()


def zipped(name: str, data: bytes) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        z.writestr(name, data)
    return buf.getvalue()


def form_body(milestone: str, url: str) -> str:
    """The issue body GitHub renders from the real issue form: `### <label>` then the answer."""
    form = load_yaml_text((REAL_TEMPLATE / ".github/ISSUE_TEMPLATE/robot-run.yml").read_text(encoding="utf-8"))
    answers = {"milestone": milestone, "log": f"[log.zip]({url})", "notes": "_No response_"}
    parts = [f"### {b['attributes']['label']}\n\n{answers[b['id']]}" for b in form["body"] if b["type"] != "markdown"]
    return "\n\n".join(parts)


@unittest.skipUnless(E.have_tools(), "needs git and bash")
class RobotRunTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="e2e-robot-"))
        self.fake = FakeGitHub()
        self.net = FakeNetwork(self.fake)
        self.s = E.Student(self.tmp, self.fake)
        self.s.write_state("0.1", "reference", progress={"unlocked": ["0.1"], "merged": []})
        self.sha = self.s.commit("Merge pull request #3 from noa/ch0_1")
        (self.s.dir / "README.md").write_text("later work\n")
        self.later = self.s.commit("Later work on main")
        self.fake.compare[(self.s.repo, self.sha)] = "ahead"
        self.act = E.Actions(self.tmp, self.net, self.s.dir, self.s.repo)
        self.url = "https://github.com/user-attachments/files/123456/log.zip"
        self.rec = self.tmp / "rec"
        (self.rec / "robot").mkdir(parents=True)
        res = {"schema": 1, "chapter": "M1", "set": "robot", "graderVersion": "1.0.0", "build": {"ok": True},
               "contract": {"allowedFilesViolations": [], "proFeatures": []},
               "checks": [{"id": "M1.1-arm", "task": 1, "kind": "realtime", "status": "pass", "value": 1.4,
                           "limit": 3.0, "comparator": "<=", "unit": "deg", "variation": "robot log"}]}
        (self.rec / "robot" / "results.json").write_text(json.dumps(res), encoding="utf-8")

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def issue(self, body, labels=("robot-run",)):
        return E.issue_event(self.s.repo, 21, body, labels=labels)

    def robot(self, event):
        run, ops = self.act.event("robot-run", "issues", event)
        self.assertEqual(ops.jobs["ops"].result, "success", ops.jobs["ops"].log())
        return run

    def test_real_log_earns_the_mark(self):
        self.net.files[self.url] = zipped("logs/akit_27-02-01.wpilog", robot_log(sha=self.sha))
        self.act.stub_gradle(self.s.dir, self.rec)
        run = self.robot(self.issue(form_body("M1", self.url)))
        job = run.jobs["robot-run/robot-run"]
        self.assertEqual(job.result, "success", job.log())
        check = job.step("check").outputs
        self.assertEqual((check["ok"], check["milestone"], check["sha"]), ("true", "M1", self.sha))
        # the workflow checked out exactly the commit the robot ran
        self.assertEqual(E.git(self.s.dir, "rev-parse", "HEAD"), self.sha)
        call = self.act.grader_calls()[0]["props"]
        self.assertEqual((call["chapter"], call["set"]), ("M1", "robot"))
        self.assertTrue(call["log"].endswith("robot.wpilog"))
        self.assertEqual(self.fake.labels[(self.s.repo, 21)], ["on-robot:M1"])
        self.assertIn("**On-robot mark earned:** `on-robot:M1`", self.fake.comments[(self.s.repo, 21)][0]["body"])
        self.assertEqual(job.permissions, {"contents": "read", "issues": "read"})
        self.assertEqual({t for m, _, t in self.fake.auth if m != "GET"}, {E.APP_TOKEN})
        # the attachment was fetched anonymously first; the token only ever went to github.com
        for url, headers in self.net.downloads:
            if "Authorization" in headers:
                self.assertTrue(url.startswith("https://github.com/"))
        self.assertEqual(self.net.unexpected, [])

    @unittest.skipUnless(E.have_graded("ch1_1-robot-simlog"), "run record_graded.py first")
    def test_simulator_log_is_rejected(self):
        """A log the grader wrote in simulation (real AdvantageKit metadata) is not a robot run."""
        data = (E.graded("ch1_1-robot-simlog") / "simlog-metadata.wpilog").read_bytes()
        meta = robot_run.metadata(wpilog.read_bytes(data))
        self.assertEqual(meta["real"].get("RuntimeType"), "kSimulation")
        self.net.files[self.url] = zipped("sim.wpilog", data)
        job = self.robot(self.issue(form_body("M1", self.url))).jobs["robot-run/robot-run"]
        self.assertEqual(job.step("check").outputs["ok"], "false")
        self.assertEqual(self.act.grader_calls(), [])                         # no Gradle for a bad log
        body = self.fake.comments[(self.s.repo, 21)][0]["body"]
        self.assertIn("✗ REAL mode (`RuntimeType` = `kSimulation`)", body)
        self.assertNotIn((self.s.repo, 21), self.fake.labels)

    @unittest.skipUnless(E.have_graded("ch1_1-robot-simlog"), "run record_graded.py first")
    def test_zero_behavior_checks_earn_nothing(self):
        """The grader's robot mode on a chapter with no robot-log checks returns zero checks: that
        must not award the mark (before the fix it did)."""
        self.net.files[self.url] = zipped("a.wpilog", robot_log(sha=self.sha))
        # real robot-mode output with zero checks (recorded on 1.1, before M1 was written: relabel it)
        rec = self.tmp / "rec0" / "robot"
        rec.mkdir(parents=True)
        res = json.loads((E.graded("ch1_1-robot-simlog") / "robot" / "results.json").read_text(encoding="utf-8"))
        self.assertEqual(res["checks"], [])
        (rec / "results.json").write_text(json.dumps(dict(res, chapter="M1")), encoding="utf-8")
        self.act.stub_gradle(self.s.dir, rec.parent)
        job = self.robot(self.issue(form_body("M1", self.url))).jobs["robot-run/robot-run"]
        self.assertEqual(job.result, "success", job.log())
        self.assertNotIn((self.s.repo, 21), self.fake.labels)
        self.assertIn("no on-robot behavior checks yet", self.fake.comments[(self.s.repo, 21)][0]["body"])

    def test_hostile_and_broken_inputs(self):
        cases = {
            "corrupt log": (zipped("x.wpilog", b"NOTALOG000000"), "zip with a readable"),
            "not a zip": (b"PK nope", "zip with a readable"),
            "sha not hex": (zipped("x.wpilog", robot_log(sha="main")), "✗ Code from a commit on `main`"),
            "sha with newline": (zipped("x.wpilog", robot_log(sha=self.sha + "\nok=true")), "✗ Code from a commit"),
        }
        for name, (data, expect) in cases.items():
            with self.subTest(name):
                self.fake.comments.clear()
                self.fake.compare[(self.s.repo, "main")] = "identical"
                self.net.files[self.url] = data
                job = self.robot(self.issue(form_body("M1", self.url))).jobs["robot-run/robot-run"]
                self.assertEqual(job.result, "success", job.log())
                self.assertEqual(job.step("check").outputs.get("ok"), "false", job.log())
                self.assertEqual(job.step("check").outputs.get("sha", ""), "")
                self.assertIn(expect, self.fake.comments[(self.s.repo, 21)][0]["body"])
        # a log link that isn't a GitHub attachment is never fetched
        self.fake.comments.clear()
        body = form_body("M1", "https://evil.example/log.zip")
        self.robot(self.issue(body))
        self.assertFalse(any("evil.example" in u for u, _ in self.net.downloads))
        self.assertIn("couldn't find a zipped log", self.fake.comments[(self.s.repo, 21)][0]["body"])
        # someone else opening the form on the public repo: nothing is downloaded or run
        self.fake.comments.clear()
        n = len(self.net.downloads)
        self.net.files[self.url] = zipped("a.wpilog", robot_log(sha=self.sha))
        job = self.robot(E.issue_event(self.s.repo, 21, form_body("M1", self.url), user="mallory",
                                       association="NONE")).jobs["robot-run/robot-run"]
        self.assertEqual(job.step("check").outputs.get("ok"), "false")
        self.assertEqual(len(self.net.downloads), n)
        self.assertEqual(self.fake.comments, {})
        # issues without the label don't run at all
        run = self.act.caller("robot-run", "issues", self.issue(body, labels=("question",)))
        self.assertEqual(run.jobs["robot-run"].result, "skipped")


class MentorPageTest(unittest.TestCase):
    """mentor_page CLI over a fake org: real merged diffs (from the chapter overlays) drive the
    similarity flags; the weekly issue goes to the course repo."""

    def diff_of(self, upto, stage_a, stage_b, wrong=None, rename=None):
        c = E.real_course()
        with tempfile.TemporaryDirectory() as d:
            a, b = Path(d) / "a", Path(d) / "b"
            assemble.assemble(c, REAL_TEMPLATE, upto, stage_a, a, force=True)
            assemble.assemble(c, REAL_TEMPLATE, upto, stage_b, b, wrong=wrong, force=True)
            out = []
            for p in sorted(b.rglob("*.java")):
                rel = p.relative_to(b).as_posix()
                old = (a / rel).read_text(encoding="utf-8") if (a / rel).exists() else ""
                new = p.read_text(encoding="utf-8")
                if old != new:
                    if rename:
                        for x, y in rename.items():
                            new = re.sub(rf"\b{x}\b", y, new)
                    import difflib
                    out += list(difflib.unified_diff(old.splitlines(), new.splitlines(), f"a/{rel}", f"b/{rel}",
                                                     lineterm=""))
            return "\n".join(out) + "\n"

    def test_page_weekly_issue_and_similarity(self):
        fake = FakeGitHub()
        org = "pulse-test"
        ref = self.diff_of("1.1", "start", "reference")
        renamed = self.diff_of("1.1", "start", "reference",
                               rename={"statorCurrent": "statorAmps", "velocity": "speed", "temperature": "temp"})
        # a genuinely different solution (another chapter's code); a planted wrong solution would
        # be a near-copy of the reference and rightly flagged
        other = self.diff_of("1.2", "start", "reference")
        self.assertGreater(len(ref), 500)
        for i, (g, d) in enumerate((("noa", ref), ("dan", renamed), ("lior", other))):
            repo = f"{org}/{g}-robot"
            fake.pulls_list[repo] = [{"number": 2, "state": "closed", "merged_at": "2027-02-01T10:00:00Z",
                                      "body": "<!-- courseauto:chapter=1.1 -->", "labels": [], "head": {"ref": "ch1_1"},
                                      "html_url": f"https://github.com/{repo}/pull/2", "created_at": "2027-01-25T00:00:00Z"}]
            fake.diffs[(repo, 2)] = d
            fake.seed_branch(repo, "main", {materials.PROGRESS: b"unlocked: ['0.1', '1.1', '1.2']\nmerged: ['0.1', '1.1']\n"})
        fake.issues[f"{org}/frc-course"] = [{"number": 5, "title": "Grader unsure: pulse-test/noa-robot#3",
                                             "html_url": "https://github.com/pulse-test/frc-course/issues/5",
                                             "labels": [{"name": "grader-unsure"}], "state": "open"}]
        with tempfile.TemporaryDirectory() as d:
            root = Path(d) / "course"
            shutil.copytree(REAL_COURSE / "chapters", root / "chapters")
            (root / "roster.yml").write_text(
                "org: pulse-test\ncourseRepo: frc-course\nmentor: mentor-login\nstudents:\n"
                + "".join(f"  - {{github: {g}, name: {g.title()}, language: en, started: '2027-01-10', checkins: []}}\n"
                          for g in ("noa", "dan", "lior")), encoding="utf-8")
            out = Path(d) / "site/mentor/index.html"
            for private in (None, f"{org}/mentor-notes"):
                with offline(FakeNetwork(fake)):
                    code, _, _, log = cli(mentor_page.main, ["--course-root", str(root), "--out", str(out), "--weekly"],
                                          event={"schedule": "0 6 * * 1"}, event_name="schedule",
                                          repo=f"{org}/frc-course",
                                          env={"COURSE_APP_TOKEN": E.APP_TOKEN, "MENTOR_PRIVATE_REPO": private,
                                               "MENTOR_PAGE_URL": "https://pulse-test.github.io/frc-course/mentor/"})
                self.assertEqual(code, 0, log)
                html = out.read_text(encoding="utf-8")
                issue = fake.issues[f"{org}/frc-course"][-1]
                self.assertEqual(issue["labels"][0]["name"], "weekly-summary")
                self.assertIn("@mentor-login", issue["body"])
                self.assertIn("https://pulse-test.github.io/frc-course/mentor/", issue["body"])
                self.assertIn("grader unsure: https://github.com/pulse-test/frc-course/issues/5", issue["body"])
                # public outputs: a count per chapter, never who
                sim = html.split("Similarity flags")[1].split("Grader unsure")[0]
                self.assertIn("1.1: 1 pair(s) flagged", sim)
                for who in ("noa", "dan", "lior", "Noa", "Dan"):
                    self.assertNotIn(who, sim)
                    self.assertNotIn(f"{who} /", issue["body"])
        # the names go only to the private repo's issue: the renamed copy, not the different solution
        priv = fake.issues[f"{org}/mentor-notes"]
        self.assertEqual(len(priv), 1)
        self.assertIn("1.1: dan / noa", priv[0]["body"])
        self.assertNotIn("lior", priv[0]["body"])
        self.assertEqual(fake.tokens_for("POST", r"/mentor-notes/issues$"), {E.APP_TOKEN})


@unittest.skipUnless(E.have_tools(), "needs git and bash")
class MentorPageWorkflowTest(unittest.TestCase):
    def test_weekly_only_on_monday_schedule(self):
        tmp = Path(tempfile.mkdtemp(prefix="e2e-mentor-"))
        try:
            fake = FakeGitHub()
            net = FakeNetwork(fake)
            ws = tmp / "course"
            E.course_copy(ws)
            (ws / "roster.yml").write_text("org: pulse-test\ncourseRepo: frc-course\nstudents: []\n", encoding="utf-8")
            act = E.Actions(tmp, net, ws, "pulse-test/frc-course", checkouts={},
                            skip_steps=("Publish to gh-pages under /mentor/",))
            # the course repo's course-ops environment holds the App key; the App id is a variable
            act.ctx.env_secrets = {"course-ops": {"COURSE_APP_PRIVATE_KEY": E.APP_PRIVATE_KEY}}
            act.ctx.vars = {"COURSE_APP_ID": str(E.APP_ID)}
            act.ctx.app_token = E.APP_TOKEN
            run = act.workflow("mentor-page", "schedule", {"schedule": "17 * * * *"})
            job = run.jobs["mentor-page"]
            self.assertEqual(job.result, "success", job.log())
            self.assertEqual(job.permissions, {"contents": "write", "issues": "write"})
            self.assertTrue((ws / "site/mentor/index.html").exists())
            self.assertNotIn("pulse-test/frc-course", fake.issues)
            run = act.workflow("mentor-page", "schedule", {"schedule": "0 6 * * 1"})
            self.assertEqual(run.jobs["mentor-page"].result, "success", run.jobs["mentor-page"].log())
            self.assertEqual(len(fake.issues["pulse-test/frc-course"]), 1)
            act.workflow("mentor-page", "workflow_dispatch", {"inputs": {"weekly": True}}, inputs={"weekly": True})
            self.assertEqual(len(fake.issues["pulse-test/frc-course"]), 2)
            self.assertEqual(fake.tokens_for("POST", r"/issues$"), {E.APP_TOKEN})
            self.assertEqual(net.unexpected, [])
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


class SetupStudentTest(unittest.TestCase):
    """setup_student against the fake org: the new repo's files, access, ruleset and labels."""

    def org(self):
        fake = FakeGitHub()
        files = E.tree_files(REAL_TEMPLATE)
        fake.seed_branch("pulse-test/robot-template", "main", {k: v for k, v in files.items()
                                                                if not k.startswith(("ctre_sim/", "logs/", ".wpilib/"))})
        return fake

    def roster(self, d):
        root = Path(d) / "course"
        shutil.copytree(REAL_COURSE / "chapters", root / "chapters")
        text = (REAL_COURSE / "roster.yml").read_text(encoding="utf-8")
        text = text.replace("org: COURSE_ORG", "org: pulse-test").replace("courseRepo: COURSE_REPO", "courseRepo: frc-course")
        text = text.replace("appId: 0", f"appId: {E.APP_ID}")
        (root / "roster.yml").write_text(text, encoding="utf-8")
        return root

    def test_new_student_repo(self):
        fake = self.org()
        with tempfile.TemporaryDirectory() as d, offline(FakeNetwork(fake)):
            root = self.roster(d)
            # a mentor's admin token: NOT a ruleset bypass actor
            code, _, _, out = cli(setup_student.main, ["--course-root", str(root), "--github", "maya-r", "--name",
                                                       "מאיה", "--language", "he"],
                                  env={"COURSE_ADMIN_TOKEN": "ghp_mentor_admin", "GITHUB_TOKEN": None})
            self.assertEqual(code, 0, out)
            roster = load_yaml_text((root / "roster.yml").read_text(encoding="utf-8"))
            self.assertEqual(roster["students"][-1]["github"], "maya-r")
            self.assertTrue((root / "roster.yml").read_text(encoding="utf-8").startswith("# ====="))
        repo = "pulse-test/maya-r-robot"
        main = fake.branch_files(repo, "main")
        self.assertEqual(load_yaml_text(main["course.yml"].decode()), {"name": "מאיה", "language": "he", "pro": False})
        for wf in setup_student.CALLER_WORKFLOWS:
            text = main[wf].decode()
            self.assertNotIn("COURSE_", text)
            self.assertIn("pulse-test/frc-course/.github/workflows/", text)
        tpl = main[".github/pull_request_template.md"].decode()
        self.assertEqual(prchecks.chapter_from_body(tpl), "0.1")
        self.assertIn('dir="rtl"', tpl)
        self.assertEqual(fake.repos[repo]["allow_squash_merge"], False)
        self.assertEqual(fake.collaborators[repo], {"maya-r": "push"})
        self.assertEqual(fake.team_repos[("pulse-test", "course-students")][repo], "pull")
        rules = fake.rulesets[repo][0]
        # the course App alone may bypass (materials) and alone may report the required check
        self.assertEqual(rules["bypass_actors"], [
            {"actor_id": 1, "actor_type": "OrganizationAdmin", "bypass_mode": "always"},
            {"actor_id": E.APP_ID, "actor_type": "Integration", "bypass_mode": "always"}])
        req = next(r for r in rules["rules"] if r["type"] == "required_status_checks")
        self.assertEqual(req["parameters"]["required_status_checks"],
                         [{"context": "course / grade", "integration_id": E.APP_ID}])
        # no org secret is involved: the callers pass none
        for wf in setup_student.CALLER_WORKFLOWS:
            for job in load_yaml_text(main[wf].decode())["jobs"].values():
                self.assertNotIn("secrets", job)
        # the setup commit landed before the ruleset (an admin token isn't a bypass actor)
        order = [(m, p) for m, p, _ in fake.log if p in (f"/repos/{repo}/rulesets", f"/repos/{repo}/git/refs/heads/main")]
        self.assertEqual(order, [("PATCH", f"/repos/{repo}/git/refs/heads/main"), ("POST", f"/repos/{repo}/rulesets")])
        self.assertEqual(len(fake.repo_labels[repo]), len(setup_student.LABELS))

    def test_dry_run_touches_nothing(self):
        fake = self.org()
        with tempfile.TemporaryDirectory() as d, offline(FakeNetwork(fake)):
            root = self.roster(d)
            before = (root / "roster.yml").read_text(encoding="utf-8")
            code, _, _, out = cli(setup_student.main, ["--course-root", str(root), "--github", "maya-r", "--name", "Maya",
                                                       "--dry-run"], env={"COURSE_ADMIN_TOKEN": None, "GITHUB_TOKEN": None})
            self.assertEqual(code, 0, out)
            self.assertEqual((root / "roster.yml").read_text(encoding="utf-8"), before)
        self.assertEqual(fake.log, [])
        self.assertIn("POST /repos/pulse-test/robot-template/generate", out)


class AssembleCliTest(unittest.TestCase):
    def test_states_on_the_real_course(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "s"
            code, _, _, log = cli(assemble.main, ["--upto", "1.2", "--stage", "start", "--out", str(out),
                                                  "--course-root", str(REAL_COURSE), "--template", str(REAL_TEMPLATE)])
            self.assertEqual(code, 0, log)
            self.assertIn("template + 0.1 reference + 1.1 materials + 1.1 reference + 1.2 materials", log)
            for f in (REAL_COURSE / "chapters/ch1_2/materials").rglob("*.java"):
                rel = f.relative_to(REAL_COURSE / "chapters/ch1_2/materials")
                self.assertEqual((out / rel).read_bytes(), f.read_bytes())
            code, _, _, log = cli(assemble.main, ["--upto", "1.2", "--stage", "start", "--wrong", "missing-kg", "--out",
                                                  str(out), "--force", "--course-root", str(REAL_COURSE),
                                                  "--template", str(REAL_TEMPLATE)])
            self.assertEqual(code, 0, log)
            self.assertFalse((out / "WRONG.yml").exists())
            unwritten = _first_unwritten()
            if unwritten is None:
                return  # every chapter is written: nothing left to refuse
            cid, folder = unwritten
            code, _, _, log = cli(assemble.main, ["--upto", cid, "--out", str(Path(d) / "t"),
                                                  "--course-root", str(REAL_COURSE), "--template", str(REAL_TEMPLATE)])
            self.assertEqual(code, 2)
            self.assertIn(f"chapter {cid} ({folder}) isn't written yet", log)


@unittest.skipUnless(E.have_tools(), "needs git and bash")
class CourseOpsScheduleTest(unittest.TestCase):
    """The scheduled course-ops run (on a virtual clock): it polls until the next 5-minute mark plus
    4 minutes (so the next scheduled run, already waiting, takes over), every 10 s for a small
    roster, handles what a student run left exactly once, and keeps a runner for half an hour
    inside COURSE_OPS_CLASS_HOURS."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="e2e-sched-"))
        self.fake = FakeGitHub()
        self.net = FakeNetwork(self.fake)
        self.s = E.Student(self.tmp, self.fake)
        self.s.write_state("0.1", "start", progress={"unlocked": ["0.1"], "merged": []})
        base = self.s.commit("Set up course settings")
        E.git(self.s.dir, "checkout", "-q", "-b", "ch0_1")
        self.s.write_state("0.1", "reference", progress={"unlocked": ["0.1"], "merged": []})
        self.head = self.s.commit("Stop the indexer when B is released")
        body = fill_template(prchecks.render_pr_template(E.real_course().chapter("0.1"), "en"))
        self.pr = publish_pr(self.fake, self.s, 3, body, base, self.head, ref="ch0_1", draft=True)
        self.act = E.Actions(self.tmp, self.net, self.s.dir, self.s.repo)
        self.act.stub_gradle(self.s.dir, None)            # a build failure is enough here

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def lists(self):
        return [p for m, p, _ in self.fake.auth if m == "GET" and p.endswith("/actions/artifacts")]

    def test_scheduled_run_polls_into_the_next_one(self):
        self.act.caller("grade", "pull_request", E.pr_event("synchronize", self.pr, self.s.repo))
        start = datetime.datetime(2027, 2, 1, 10, 2, 30, tzinfo=datetime.timezone.utc).timestamp()
        run = self.act.ops(event_name="schedule", clock=start)
        job = run.jobs["ops"]
        self.assertEqual(job.result, "success", job.log())
        step = job.step("Handle what the student repos reported")
        self.assertEqual((step.env["CYCLE"], step.env["MINUTES"], step.env["INTERVAL"], step.env["CLASS_HOURS"]),
                         ("5", "0", "auto", ""))
        self.assertIn("every 10 s until 10:09:00 UTC", job.summary)
        passes = int(re.search(r"(\d+) passes over 1 repos", job.summary).group(1))
        self.assertEqual(passes, 39)                          # 10:02:30 .. 10:08:50, 10 s apart
        self.assertEqual(len(self.lists()), passes)           # one listing per pass, nothing else polled
        self.assertEqual(E.course_check(self.fake, self.s.repo, self.head)["conclusion"], "failure")
        self.assertEqual(len([c for c in self.fake.check_runs[self.s.repo] if c["app"]["id"] == E.APP_ID]), 1)
        self.assertEqual(self.fake.artifacts[self.s.repo], [])
        self.assertEqual(self.net.unexpected, [])

    def test_class_hours_keep_the_runner_for_half_an_hour(self):
        start = datetime.datetime(2027, 2, 1, 14, 3, 0, tzinfo=datetime.timezone.utc).timestamp()
        run = self.act.ops(event_name="schedule", clock=start, vars={"COURSE_OPS_CLASS_HOURS": "13-19",
                                                                      "COURSE_OPS_INTERVAL": "30"})
        job = run.jobs["ops"]
        self.assertEqual(job.result, "success", job.log())
        self.assertIn("every 30 s until 14:34:00 UTC", job.summary)
        self.assertEqual(len(self.lists()), 62)               # 14:03:00 .. 14:33:30
        # a hand-run (and a repository_dispatch ring) is still one pass
        self.fake.auth.clear()
        job = self.act.ops().jobs["ops"]
        self.assertIn("one pass over 1 repos", job.summary)
        self.assertEqual(len(self.lists()), 1)


def _first_unwritten():
    """The first chapter in order.yml whose folder has no chapter.yml yet, or None."""
    import yaml
    order = yaml.safe_load((REAL_COURSE / "chapters/order.yml").read_text(encoding="utf-8"))
    for ch in order["chapters"]:
        if not (REAL_COURSE / "chapters" / ch["folder"] / "chapter.yml").exists():
            return str(ch["id"]), ch["folder"]
    return None


if __name__ == "__main__":
    unittest.main()
