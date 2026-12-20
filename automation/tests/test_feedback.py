import copy
import re
import unittest

from helpers import FILLED_BODY_12, course, load_results, public_hidden_view

from courseauto import checklist, event, hints, prchecks, results, state as st
from fakes import FakeGitHub

FILES_OK = [{"filename": "src/main/java/frc/robot/subsystems/arm/ArmControl.java", "status": "modified"}]
GOOD_COMMIT = [{"sha": "a" * 40, "commit": {"message": "Add kG to the arm slot"}, "parents": [{}]}]


def full_view(lang_body=FILLED_BODY_12, files=FILES_OK, commits=GOOD_COMMIT, view=None):
    ch = course().chapter("1.2")
    v = view or public_hidden_view()
    entries, outside = prchecks.run_all(ch, lang_body, files, commits, v["checks"])
    v["prChecks"] = entries
    v["contract"]["allowedFilesViolations"] = list(v["contract"]["allowedFilesViolations"]) + outside
    return ch, v


class ChecklistTest(unittest.TestCase):
    def test_english_lines(self):
        ch, v = full_view()
        s = st.new_state("1.2")
        body = checklist.render(v, s, ch, "en", "https://o.github.io/c")
        self.assertTrue(body.startswith(st.CHECKLIST_MARKER))
        self.assertIn("### Chapter 1.2 — Control on the motor", body)
        self.assertIn("public + hidden scenarios", body)
        self.assertIn("grader `v1.2.0`", body)
        # measured vs limit, symbols
        self.assertIn("✗ **2** [Holds 45°](https://o.github.io/c/chapters/ch1_2/#task-2) — `1.7 deg` (limit `≤ 1.0 deg`)", body)
        self.assertIn("hidden scenario: `arm booted at -30°`", body)
        self.assertIn("✗ **3** [Smooth moves]", body)
        # where to look only on ✗, with the window
        self.assertIn("Where to look: `Arm/PositionDegrees` vs `Arm/SetpointDegrees` on the deploy move. (sim time `2.0–4.0 s`)", body)
        # rerun note on a realtime ✗
        self.assertIn("Failed on both runs (`6.1`, `5.9`)", body)
        # crash: stack trace + sim time
        self.assertIn("crashed at sim time `4.2 s`", body)
        self.assertIn("NullPointerException", body)
        self.assertIn("<details><summary>Stack trace</summary>", body)
        # hint status
        self.assertIn("Stuck? Reply `/hint 3` for a hint.", body)
        # contract notes first
        self.assertIn("`src/main/java/frc/robot/Robot.java`: restore this file", body)
        self.assertIn("Phoenix Pro features in a core chapter:** `FusedCANcoder`", body)
        # regression line
        self.assertIn("Regression (`M1` public scenario): ✗ `M1.1-arm`", body)
        # state is embedded and round-trips
        self.assertIsNotNone(st.decode(body))
        # no code fences other than the stack trace
        self.assertEqual(body.count("```text"), 1)

    def test_pass_line_keeps_graph_and_unsure(self):
        ch = course().chapter("1.2")
        v = results.merge(load_results("public"), None)
        v["checks"][0]["graphUrl"] = "https://raw.githubusercontent.com/o/r/grader-assets/5/1/public/graphs/1.2.2-hold.png"
        v["checks"][1]["status"] = "unsure"
        v["checks"][1]["runs"] = [3.4, 2.1]
        v["prChecks"] = []
        body = checklist.render(v, st.new_state("1.2"), ch, "en")
        self.assertIn("✓ **2** Holds 45° — `0.31 deg` (limit `≤ 1.0 deg`) · [graph](https://raw.githubusercontent.com", body)
        self.assertIn("? **3** Smooth moves — grader unsure (flaky): the two runs disagree (`3.4`, `2.1`, limit `≤ 3.0 deg`)", body)
        self.assertIn("the mentor has been told", body)
        self.assertIn("**All checks pass.**", body)
        self.assertFalse(results.job_failed(v))

    def test_failed_check_shows_the_graders_note(self):
        """A ✗'s metric note (results.json message, e.g. robot prep's wrong question) is on its line."""
        ch = course().chapter("1.2")
        v = results.merge(load_results("public"), None)
        v["checks"][0].update(status="fail", value=1.7, message="last step: arm")
        v["prChecks"] = []
        body = checklist.render(v, st.new_state("1.2"), ch, "en")
        self.assertIn("— `1.7 deg` (limit `≤ 1.0 deg`) · last step: arm", body)

    def test_hint_status_levels(self):
        ch, v = full_view()
        s = st.new_state("1.2")
        s["hints"] = {"1.2.3-smooth": 1, "1.2.2-hold": 3}
        s["failed"] = {"1.2.3-smooth": ["a", "b"]}
        body = checklist.render(v, s, ch, "en")
        self.assertIn("Hint 1 of 3 used ▸ reply `/hint 3` for the next one\n", body)
        self.assertIn("All 3 hints used ▸ add the `need help` label", body)
        s["failed"] = {"1.2.3-smooth": ["a"]}
        body = checklist.render(v, s, ch, "en")
        self.assertIn("(opens after this check fails on 2 pushes; so far 1)", body)

    def test_build_failure_first(self):
        ch = course().chapter("1.2")
        v = results.merge(load_results("buildfail.json"), None)
        v["prChecks"] = []
        body = checklist.render(v, st.new_state("1.2"), ch, "en")
        i_build = body.index("The build failed")
        self.assertLess(i_build, body.index("<sub>"))
        self.assertIn("';' expected", body)
        self.assertNotIn("All checks pass", body)
        self.assertTrue(results.job_failed(v))

    def test_hebrew(self):
        ch, v = full_view()
        body = checklist.render(v, st.new_state("1.2"), ch, "he", "https://o.github.io/c")
        self.assertIn('<div dir="rtl">', body)
        self.assertIn("### פרק 1.2 — בקרה על המנוע", body)
        self.assertIn("https://o.github.io/c/he/chapters/ch1_2/#task-2", body)
        self.assertIn("`1.7 deg` (גבול `≤ 1.0 deg`)", body)
        self.assertIn("איפה להסתכל:", body)
        # every number in a measured line is inside backticks (RTL-safe)
        for line in body.splitlines():
            if "גבול" in line and line.startswith("- "):
                stripped = re.sub(r"`[^`]*`", "", line)
                stripped = re.sub(r"\[[^\]]*\]\([^)]*\)", "", stripped)   # links (title text is content)
                stripped = re.sub(r"\*\*\d\*\*", "", stripped)     # task number
                self.assertNotRegex(stripped, r"\d", line)
        self.assertTrue(body.rstrip().endswith("-->"))
        self.assertIsNotNone(st.decode(body))

    def test_event_line(self):
        ch = course().chapter("1.2")
        v = results.merge(load_results("public"), None)
        v["prChecks"] = []
        s = st.new_state("1.2")
        s["event"] = {"startedAt": "2027-03-01T10:00:00Z", "failure": "dead-sensor"}
        self.assertIn("Event mode: failure `dead-sensor`", checklist.render(v, s, ch, "en"))


class PrChecksTest(unittest.TestCase):
    def test_template_round_trip(self):
        ch = course().chapter("1.2")
        for lang in ("en", "he"):
            tpl = prchecks.render_pr_template(ch, lang)
            self.assertEqual(prchecks.chapter_from_body(tpl), "1.2")
            boxes = prchecks.parse_checkboxes(tpl)
            self.assertEqual(set(boxes), {"pain:sags", "pain:bounces", "pain:other", "ai:nothing",
                                          "ai:explanations", "ai:code"})
            entries, _ = prchecks.run_all(ch, tpl, FILES_OK, GOOD_COMMIT, [])
            by = {e["id"]: e for e in entries}
            self.assertEqual(by["1.2.1-pain"]["status"], "fail")
            self.assertEqual(by["1.2-proof"]["status"], "fail")        # template help text doesn't count
            self.assertEqual(by["1.2-ai-use"]["status"], "fail")
            self.assertEqual(by["1.2-files"]["status"], "pass")
            self.assertEqual(by["1.2-commits"]["status"], "pass")
        self.assertIn('dir="rtl"', prchecks.render_pr_template(ch, "he"))
        self.assertIn("1. Does the graph show", prchecks.render_pr_template(ch, "en"))
        # needsGraph: false chapters don't ask the student to drag a graph image
        tpl01 = prchecks.render_pr_template(course().chapter("0.1"), "en")
        self.assertNotIn("drag your graph image", tpl01.lower())
        self.assertIn("not required", tpl01)

    def test_filled_body_passes(self):
        ch = course().chapter("1.2")
        entries, outside = prchecks.run_all(ch, FILLED_BODY_12, FILES_OK, GOOD_COMMIT, [])
        self.assertEqual({e["id"]: e["status"] for e in entries},
                         {"1.2.1-pain": "pass", "1.2-files": "pass", "1.2-ai-use": "pass",
                          "1.2-commits": "pass", "1.2-proof": "pass"})
        self.assertEqual(outside, [])

    def test_pain_missing_required(self):
        ch = course().chapter("1.2")
        body = FILLED_BODY_12.replace("- [x] it bounces", "- [ ] it bounces")
        e = prchecks.pain_checks(ch, prchecks.parse_checkboxes(body))[0]
        self.assertEqual(e["status"], "fail")
        self.assertIn("1 required observation", e["message"]["en"])
        # deleting the line counts as unticked too
        body = "\n".join(l for l in FILLED_BODY_12.splitlines() if "pain:bounces" not in l)
        self.assertEqual(prchecks.pain_checks(ch, prchecks.parse_checkboxes(body))[0]["status"], "fail")

    def test_proof_rules(self):
        self.assertEqual(prchecks.proof_status("<!-- help -->\n"), (False, False))
        self.assertEqual(prchecks.proof_status("![g](https://x/y.png)"), (False, True))
        self.assertEqual(prchecks.proof_status("The arm holds because the Talon runs the loop."), (True, False))
        self.assertEqual(prchecks.proof_status('<img src="https://github.com/user-attachments/assets/x"> five words of real text'),
                         (True, True))
        ch = course().chapter("1.2")
        no_img = FILLED_BODY_12.replace("![graph](https://github.com/user-attachments/assets/1234-abcd)", "")
        e = prchecks.proof_check(ch, no_img, [])
        self.assertEqual(e["status"], "fail")
        self.assertIn("needs a graph", e["message"]["en"])
        # waiting while a grader check of an earlier task fails
        e = prchecks.proof_check(ch, "", [{"id": "x", "task": 3, "status": "fail", "kind": "realtime"}])
        self.assertEqual((e["status"], e["waitingFor"]), ("waiting", 3))
        # needsGraph: false
        ch01 = course().chapter("0.1")
        body = "<!-- courseauto:proof -->\nOnly the roller change is in this PR, nothing else."
        self.assertEqual(prchecks.proof_check(ch01, body, [])["status"], "pass")

    def test_ai_box(self):
        ch = course().chapter("1.2")
        code_no_where = FILLED_BODY_12.replace("- [x] explanations", "- [ ] explanations").replace(
            "- [ ] some code (say where): <!-- ai:code -->", "- [x] some code (say where): <!-- ai:code -->")
        e = prchecks.ai_check(ch, prchecks.parse_checkboxes(code_no_where))
        self.assertEqual(e["status"], "fail")
        with_where = code_no_where.replace("<!-- ai:code -->", "<!-- ai:code --> the slot config in ArmIO")
        self.assertEqual(prchecks.ai_check(ch, prchecks.parse_checkboxes(with_where))["status"], "pass")
        next_line = code_no_where.replace("<!-- ai:code -->\n", "<!-- ai:code -->\n  the gravity type line\n")
        self.assertEqual(prchecks.ai_check(ch, prchecks.parse_checkboxes(next_line))["status"], "pass")

    def test_allowed_files(self):
        ch = course().chapter("1.2")
        files = FILES_OK + [{"filename": "src/main/java/frc/robot/Robot.java"},
                            {"filename": "proof/hold.png"},
                            {"filename": "src/main/java/frc/robot/subsystems/arm/New.java",
                             "previous_filename": "src/main/java/frc/robot/Old.java"}]
        self.assertEqual(prchecks.outside_files(ch, files),
                         ["src/main/java/frc/robot/Robot.java", "src/main/java/frc/robot/Old.java"])
        ch.data["ownFiles"] = ["src/main/java/frc/robot/Robot.java"]
        try:
            self.assertEqual(prchecks.outside_files(ch, files), ["src/main/java/frc/robot/Old.java"])
        finally:
            del ch.data["ownFiles"]

    def test_commit_guide(self):
        ok = ["Add arm gear ratio", "Fix inversion", "fix: add brake mode", "Set current limit to 40 A",
              "Need a faster loop", "Bring the arm home first", "Log the setpoint"]
        bad = {"Added arm gear ratio": "command", "Adds arm gear ratio": "command", "Fixing stuff": "command",
               "Add arm gear ratio.": "period", "x" * 73: "72", "Add a\nbody without blank": "blank line"}
        for m in ok:
            self.assertEqual(prchecks.commit_problems(m), [], m)
        for m, why in bad.items():
            probs = prchecks.commit_problems(m)
            self.assertTrue(probs and any(why in p["en"] for p in probs), (m, probs))
        self.assertEqual(prchecks.commit_problems("הוספתי יחס העברה"), [])   # Hebrew: only length/period rules
        ch = course().chapter("1.2")
        commits = [{"sha": "1" * 40, "commit": {"message": "Merge branch 'main' into ch1_2"}, "parents": [{}, {}]},
                   {"sha": "2" * 40, "commit": {"message": "Unlock chapter 1.2"}, "author": {"login": "course-bot"}, "parents": [{}]},
                   {"sha": "3" * 40, "commit": {"message": "Updated stuff."}, "parents": [{}]}]
        e = prchecks.commits_check(ch, commits, ["course-bot"])
        self.assertEqual(e["status"], "fail")
        self.assertFalse(e["blocking"])
        self.assertEqual(len(e["details"]), 1)
        self.assertIn("`3333333`", e["details"][0]["en"])
        self.assertIn("72", prchecks.COMMIT_GUIDE)


class HintsTest(unittest.TestCase):
    def setUp(self):
        self.ch = course().chapter("1.2")
        self.state = st.new_state("1.2")
        v = public_hidden_view()
        v["prChecks"] = []
        st.record_run(self.state, v, "c1" * 20, "2027-01-01T00:00:00Z")

    def test_ladder_with_gating(self):
        s = self.state
        # 1.2.2-hold failed on 1 push, has pattern missing-kg -> level 1 is the pattern text
        reply, lvl = hints.decide(s, self.ch, "2", "en", "2027-01-01T01:00:00Z")
        self.assertEqual(lvl, 1)
        self.assertIn("This looks like a known mistake", reply)
        self.assertIn("isn't compensating for gravity", reply)
        self.assertIn("Hint 2 opens after this check has failed on 2 pushes (so far 1)", reply)
        # level 2 locked
        reply, lvl = hints.decide(s, self.ch, "2", "en", "t")
        self.assertEqual(lvl, 0)
        self.assertIn("opens after this check has failed on 2 pushes (so far 1)", reply)
        # second failing push -> level 2
        st.record_run(s, s["view"], "c2" * 20, "2027-01-02T00:00:00Z")
        reply, lvl = hints.decide(s, self.ch, "1.2.2-hold", "en", "t")
        self.assertEqual(lvl, 2)
        self.assertIn("The Talon can hold a position by itself", reply)
        reply, lvl = hints.decide(s, self.ch, "2", "en", "t")
        self.assertEqual(lvl, 0)                       # 3 needs ≥3 failed pushes
        st.record_run(s, s["view"], "c3" * 20, "2027-01-03T00:00:00Z")
        reply, lvl = hints.decide(s, self.ch, "2", "en", "t", docs_base="https://o.github.io/c")
        self.assertEqual(lvl, 3)
        self.assertIn("https://o.github.io/c/chapters/ch1_2/#position-control", reply)
        self.assertIn("need help", reply)
        reply, lvl = hints.decide(s, self.ch, "2", "en", "t")
        self.assertEqual(lvl, 0)
        self.assertIn("All 3 hints", reply)
        self.assertEqual([h["level"] for h in s["hintLog"]], [1, 2, 3])
        self.assertEqual(st.max_hint_level(s), 3)

    def test_generic_level1_without_pattern_and_passing(self):
        reply, lvl = hints.decide(self.state, self.ch, "1.2.3-smooth", "he", "t")
        self.assertEqual(lvl, 1)
        self.assertIn("כשהזרוע מגיעה ליעד", reply)
        self.assertIn('dir="rtl"', reply)
        reply, lvl = hints.decide(self.state, self.ch, "9", "en", "t")
        self.assertEqual(lvl, 0)
        self.assertIn("No ✗ line matches `9`", reply)
        s = st.new_state("1.2")
        v = load_results("public")
        v["prChecks"] = []
        st.record_run(s, v, "d" * 40, "t")
        reply, lvl = hints.decide(s, self.ch, "2", "en", "t")
        self.assertIn("passing right now", reply)
        self.assertEqual(hints.decide(st.new_state("1.2"), self.ch, "2", "en", "t")[1], 0)

    def test_task_arg_picks_first_failing_check_of_task(self):
        outcome, c = hints.resolve_target(self.state["view"], "3")
        self.assertEqual((outcome, c["id"]), ("failing", "1.2.3-smooth"))
        self.assertEqual(hints.parse_command("thanks!\n/hint 3"), ("hint", "3"))
        self.assertEqual(hints.parse_command("/event-start"), ("event-start", ""))
        self.assertIsNone(hints.parse_command("no command"))

    def test_handle_comment_updates_checklist(self):
        fake = FakeGitHub()
        gh = fake.client()
        repo = "o/noa-robot"
        body = checklist.render(self.state["view"], self.state, self.ch, "en")
        fake.add_comment(repo, 5, body)
        event = {"issue": {"number": 5, "pull_request": {}}, "repository": {"full_name": repo},
                 "comment": {"body": "/hint 3", "created_at": "2027-01-01T02:00:00Z", "user": {"login": "noa"}}}
        reply = hints.handle_comment(gh, event, course(), "en")
        self.assertIn("Hint 1 of 3", reply)
        comments = fake.comments[(repo, 5)]
        self.assertEqual(len(comments), 2)
        new_state = st.decode(comments[0]["body"])
        self.assertEqual(new_state["hints"], {"1.2.3-smooth": 1})
        self.assertIn("Hint 1 of 3 used ▸ reply `/hint 3`", comments[0]["body"])
        # not a command / not a PR
        self.assertIsNone(hints.handle_comment(gh, dict(event, comment={"body": "hi"}), course(), "en"))
        self.assertIsNone(hints.handle_comment(gh, dict(event, issue={"number": 5}), course(), "en"))


class EventTest(unittest.TestCase):
    def setUp(self):
        self.ch = course().chapter("5.3")

    def view(self, status):
        return {"build": {"ok": True}, "checks": [{"id": "5.3.2-fixed", "task": 2, "status": status}]}

    def test_pick_is_deterministic(self):
        a = event.pick_failure(self.ch, "o/noa-robot")
        self.assertEqual(a, event.pick_failure(self.ch, "o/noa-robot"))
        picks = {event.pick_failure(self.ch, f"o/s{i}-robot") for i in range(30)}
        self.assertEqual(picks, {"dead-sensor", "wrong-can-id"})

    def test_flow_within_and_late(self):
        s = st.new_state("5.3")
        e = event.evaluate(s, self.view("fail"), self.ch, "2027-01-01T10:00:00Z")
        self.assertEqual(e["status"], "fail")
        self.assertIn("/event-start", e["message"]["en"])
        started, ev = event.start(s, self.ch, "o/noa-robot", "2027-01-01T10:00:00Z")
        self.assertTrue(started)
        self.assertFalse(event.start(s, self.ch, "o/noa-robot", "2027-01-01T10:03:00Z")[0])
        e = event.evaluate(s, self.view("fail"), self.ch, "2027-01-01T10:04:00Z")
        self.assertEqual(e["status"], "fail")
        self.assertIn("push your fix by `2027-01-01T10:10:00Z`", e["message"]["en"])
        e = event.evaluate(s, self.view("pass"), self.ch, "2027-01-01T10:06:12Z")
        self.assertEqual(e["status"], "pass")
        self.assertIn("`6m 12s`", e["message"]["en"])
        # late round
        s2 = st.new_state("5.3")
        event.start(s2, self.ch, "o/dan-robot", "2027-01-01T10:00:00Z")
        e = event.evaluate(s2, self.view("pass"), self.ch, "2027-01-01T10:14:00Z")
        self.assertEqual(e["status"], "fail")
        self.assertIn("over the 10-minute limit", e["message"]["en"])
        # restart after a finished round
        self.assertTrue(event.start(s2, self.ch, "o/dan-robot", "2027-01-01T11:00:00Z")[0])
        self.assertEqual(s2["event"]["rounds"], 2)
        self.assertIsNone(event.evaluate(s, self.view("pass"), course().chapter("1.2"), "t"))

    def test_event_start_comment_reruns_grade(self):
        fake = FakeGitHub()
        repo = "o/noa-robot"
        s = st.new_state("5.3")
        fake.add_comment(repo, 9, st.CHECKLIST_MARKER + "\n" + st.encode(s))
        fake.pulls[(repo, 9)] = {"number": 9, "head": {"sha": "f" * 40}}
        fake.runs[repo] = [{"id": 555, "name": "grade", "event": "pull_request"}]
        ev = {"issue": {"number": 9, "pull_request": {}}, "repository": {"full_name": repo},
              "comment": {"body": "/event-start", "created_at": "2027-01-01T10:00:00Z", "user": {"login": "noa"}}}
        reply = hints.handle_comment(fake.client(), ev, course(), "en")
        self.assertIn("Event mode is on", reply)
        self.assertEqual(fake.reruns, [555])
        saved = st.decode(fake.comments[(repo, 9)][0]["body"])
        self.assertEqual(saved["event"]["startedAt"], "2027-01-01T10:00:00Z")


if __name__ == "__main__":
    unittest.main()
