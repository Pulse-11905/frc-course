"""Tests for course hardening, security, reliability, and updatability fixes (P01-P14)."""

from __future__ import annotations

import json
import unittest

import helpers  # noqa: F401  (sys.path)
from courseauto import hints, mentor_page, ops, prchecks, review, setup_student, state as st, updates, webhook
from courseauto.chapters import Course
from courseauto.gh import GitHub, git_blob_sha
from fakes import FakeGitHub
from helpers import REAL_COURSE


class HardeningTests(unittest.TestCase):
    def setUp(self):
        self.course = Course(REAL_COURSE)

    # P01: trusted_view anchors chapter and view against comment tampering
    def test_hints_anchors_to_trusted_view(self):
        fake = FakeGitHub()
        gh = fake.client()
        repo = "org/s-robot"
        # Tampered checklist claims chapter 0.1 with empty view, while trusted_view says 1.1 with a failing check
        ch11 = self.course.chapter("1.1")
        real_check = next(c for c in ch11.data.get("checks", []) if c.get("hints"))
        cid = real_check["id"]
        tampered_state = {
            "chapter": "0.1",
            "pushes": 3,
            "failedPushes": {cid: 2},
            "view": {"chapter": "0.1", "checks": []},
        }
        body = st.CHECKLIST_MARKER + "\n" + st.encode(tampered_state)
        gh.comment(repo, 1, body)
        trusted = {
            "chapter": "1.1",
            "set": "public",
            "checks": [{"id": cid, "status": "fail", "task": real_check.get("task", 2)}],
        }
        event = {
            "issue": {"number": 1, "pull_request": {}, "user": {"login": "s"}},
            "comment": {"id": 99, "body": "/hint", "user": {"login": "s", "type": "User"},
                        "created_at": "2026-12-20T12:00:00Z"},
            "repository": {"full_name": repo},
        }
        reply = hints.handle_comment(gh, event, self.course, "en", repo=repo, trusted_view=trusted)
        self.assertIsNotNone(reply)
        self.assertIn(cid, reply)
        updated = gh.find_comment(repo, 1, st.CHECKLIST_MARKER)
        saved = st.load(updated["body"])
        self.assertEqual(saved["chapter"], "1.1")
        self.assertEqual(saved["view"]["chapter"], "1.1")

    # P03: mentor_page include_similarity=False skips diff calls
    def test_mentor_page_skips_similarity_diffs_when_disabled(self):
        class CountingReader:
            def __init__(self):
                self.diff_calls = 0

            def prs(self, repo):
                return [{
                    "number": 1, "state": "closed", "merged_at": "2026-12-19T12:00:00Z",
                    "body": "<!-- courseauto:chapter=0.1 -->", "head": {"ref": "ch0-1"},
                    "html_url": f"https://example/{repo}/pull/1", "labels": [],
                }]

            def progress(self, repo):
                return {"unlocked": ["0.1", "1.1"]}

            def checklist_state(self, repo, number):
                return None

            def robot_labels(self, repo):
                return []

            def diff(self, repo, number):
                self.diff_calls += 1
                return "diff --git a/x b/x\n+hello\n"

            def open_issues(self, repo, label):
                return []

        roster = {
            "org": "Pulse-test", "courseRepo": "frc-course",
            "students": [{"github": "a", "name": "A"}, {"github": "b", "name": "B"}],
        }
        reader = CountingReader()
        now = mentor_page.utcnow()
        _, queue = mentor_page.collect(reader, roster, self.course, now, include_similarity=False)
        self.assertEqual(reader.diff_calls, 0)
        self.assertEqual(queue["similar"], [])

        reader2 = CountingReader()
        mentor_page.collect(reader2, roster, self.course, now, include_similarity=True)
        self.assertEqual(reader2.diff_calls, 2)

    # P04: call_claude retries transient 429/529 and succeeds
    def test_call_claude_retries_transient_errors(self):
        calls = []
        sleeps = []

        def transport(method, url, headers, body):
            calls.append(len(calls) + 1)
            if len(calls) == 1:
                return 429, {"Retry-After": "1"}, b'{"error":{"message":"rate limited"}}'
            if len(calls) == 2:
                return 529, {}, b'{"error":{"message":"overloaded"}}'
            return 200, {}, json.dumps({"content": [{"type": "text", "text": "{}"}]}).encode("utf-8")

        resp = review.call_claude({"model": "test"}, "sk-test", transport=transport, sleep=sleeps.append)
        self.assertEqual(len(calls), 3)
        self.assertEqual(sleeps, [1.0, 4.0])
        self.assertIn("content", resp)

    # P05: webhook retries enqueue once and alerts on failure
    def test_webhook_enqueue_retries_once_then_alerts(self):
        alerts = []
        sleeps = []
        attempts = []

        def failing_enqueuer(payload):
            attempts.append(payload)
            raise RuntimeError("cloud tasks unavailable")

        tokens = webhook.TokenCache(1, "pem", transport=lambda *a, **k: (200, {}, b"{}"))
        app = webhook.WebhookApp(
            course_root=REAL_COURSE,
            webhook_secret="sec",
            tokens=tokens,
            course_repo="Pulse-test/frc-course",
            enqueuer=failing_enqueuer,
            sleep=sleeps.append,
        )
        app.alert_mentor_error = lambda target, reason, **kw: alerts.append((target, reason))
        payload = {
            "action": "completed",
            "repository": {"full_name": "Pulse-test/a-robot"},
            "installation": {"id": 42},
        }
        with self.assertRaises(RuntimeError):
            app.handle_event("workflow_run", payload, delivery="del-1")
        self.assertEqual(len(attempts), 2)
        self.assertEqual(sleeps, [1.0])
        self.assertEqual(len(alerts), 1)
        self.assertEqual(alerts[0][0], "Pulse-test/a-robot")

    # P06: fill_placeholders respects courseRef
    def test_setup_student_respects_course_ref(self):
        tpl = "uses: COURSE_ORG/COURSE_REPO/.github/workflows/grade.yml@v1\nwith:\n  course-ref: v1\n"
        out = setup_student.fill_placeholders(tpl, "Pulse-11905", "frc-course", "v2")
        self.assertIn("Pulse-11905/frc-course/.github/workflows/grade.yml@v2", out)
        self.assertIn("course-ref: v2", out)

    # P07: ops._is_recent_course_ancestor accepts recent ancestor and rejects diverged/far commits
    def test_ops_recent_course_ancestor_grace(self):
        class CmpGh:
            def __init__(self, resp):
                self.resp = resp

            def request(self, method, path, **kw):
                return self.resp

        o = ops.Ops(CmpGh({"status": "ahead", "ahead_by": 2}), REAL_COURSE,
                    {"org": "Pulse-test", "courseRepo": "frc-course", "students": []},
                    course_repo="Pulse-test/frc-course")
        self.assertTrue(o._is_recent_course_ancestor("oldsha", "newsha"))

        o_far = ops.Ops(CmpGh({"status": "ahead", "ahead_by": 10}), REAL_COURSE,
                        {"org": "Pulse-test", "courseRepo": "frc-course", "students": []},
                        course_repo="Pulse-test/frc-course")
        self.assertFalse(o_far._is_recent_course_ancestor("oldsha", "newsha"))

        o_div = ops.Ops(CmpGh({"status": "diverged", "ahead_by": 1}), REAL_COURSE,
                        {"org": "Pulse-test", "courseRepo": "frc-course", "students": []},
                        course_repo="Pulse-test/frc-course")
        self.assertFalse(o_div._is_recent_course_ancestor("badsha", "newsha"))

    # P11: updates.decide safely deletes removed course files if untouched, routes to mentor if modified
    def test_updates_decide_handles_removed_course_files(self):
        old_sha = git_blob_sha(b"old-vendordep")
        edited_sha = git_blob_sha(b"student-edited")
        versions = {}  # file was removed from course
        record = {"vendordeps/OldLib.json": old_sha, "vendordeps/EditedLib.json": old_sha}
        on_main = {"vendordeps/OldLib.json": old_sha, "vendordeps/EditedLib.json": edited_sha}
        deliver, recorded, mentor = updates.decide(versions, on_main, record, [], workflows=False)
        self.assertEqual(deliver, ["vendordeps/OldLib.json"])
        self.assertEqual(recorded, [])
        self.assertEqual(len(mentor), 1)
        self.assertEqual(mentor[0][0], "vendordeps/EditedLib.json")

    # P14: prchecks.section falls back to ### Proof / ### הוכחה heading if HTML marker deleted
    def test_prchecks_proof_heading_fallback(self):
        body_en = "## 0.1\n\n### Proof\nMy indexer runs at 4V and moves the ball in the graph.\n\n### AI use\n- [x] nothing"
        sec_en = prchecks.section(body_en, "proof")
        self.assertIsNotNone(sec_en)
        has_text, _ = prchecks.proof_status(sec_en)
        self.assertTrue(has_text)
        self.assertNotIn("nothing", sec_en)

        body_he = "## 0.1\n\n### הוכחה\nהאינדקסר מריץ 4 וולט ומעביר את הכדור קדימה בגרף.\n\n### שימוש ב־AI\n- [x] כלום"
        sec_he = prchecks.section(body_he, "proof")
        self.assertIsNotNone(sec_he)
        has_text_he, _ = prchecks.proof_status(sec_he)
        self.assertTrue(has_text_he)


if __name__ == "__main__":
    unittest.main()
