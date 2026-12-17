"""Unit tests for the Cloud Run + Cloud Tasks GitHub App webhook server (courseauto.webhook)."""

import hashlib
import hmac
import json
import threading
import unittest
import urllib.error
import urllib.request
from http.server import ThreadingHTTPServer
from unittest import mock

import fakes
from helpers import REAL_COURSE

from courseauto import webhook

ROSTER_BYTES = (
    "org: Pulse-11905\ncourseRepo: frc-course\ntemplateRepo: robot-template\n"
    "courseRef: v1\nmentor: laviRZ\nappSlug: pulse-11905-course\nappId: 6159291\n"
    "students:\n  - github: laviRZ\n    name: Lavi\n    language: en\n    pro: false\n"
).encode("utf-8")


def sign(body: bytes, secret: str) -> str:
    return "sha256=" + hmac.new(secret.encode("utf-8"), body, hashlib.sha256).hexdigest()


class WebhookUnitTest(unittest.TestCase):
    def test_verify_signature(self):
        body = b'{"zen":"keep it event-driven"}'
        sec = "super-secret-token"
        good = sign(body, sec)
        self.assertTrue(webhook.verify_signature(body, good, sec))
        self.assertFalse(webhook.verify_signature(body, good[:-1] + ("0" if good[-1] != "0" else "1"), sec))
        self.assertFalse(webhook.verify_signature(body, "sha1=abc", sec))
        self.assertFalse(webhook.verify_signature(body, None, sec))
        self.assertFalse(webhook.verify_signature(body, good, ""))

    def test_token_cache_mints_and_reuses_until_margin(self):
        calls = []

        def transport(method, url, headers, body):
            calls.append((method, url, json.loads(body.decode("utf-8")) if body else None))
            if url.endswith("/app/installations?per_page=20"):
                return 200, {}, json.dumps([{"id": 99, "account": {"login": "Pulse-11905"}}]).encode("utf-8")
            return 201, {}, json.dumps({
                "token": f"ghs_tok_{len(calls)}",
                "expires_at": "2027-01-01T01:00:00Z",
            }).encode("utf-8")

        now = [1798761600.0]  # 2027-01-01T00:00:00Z
        cache = webhook.TokenCache(
            6159291,
            "fake-pem",
            transport=transport,
            clock=lambda: now[0],
            jwt_signer=lambda app_id, pem, ts: f"jwt-{app_id}",
        )
        self.assertEqual(cache.default_installation_id("Pulse-11905"), 99)
        self.assertEqual(cache.get(99), "ghs_tok_2")
        now[0] += 1800  # 30 min left (> 5 min margin) -> cached
        self.assertEqual(cache.get(99), "ghs_tok_2")
        self.assertEqual(len(calls), 2)
        self.assertEqual(calls[1][2]["permissions"], webhook.APP_PERMISSIONS)
        self.assertNotIn("workflows", calls[1][2]["permissions"])
        self.assertNotIn("administration", calls[1][2]["permissions"])
        now[0] += 1600  # < 5 min left -> refreshes
        self.assertEqual(cache.get(99), "ghs_tok_3")
        self.assertEqual(len(calls), 3)

    def test_async_cloud_tasks_ingress_returns_202_immediately(self):
        queued = []
        tokens = mock.MagicMock()
        app = webhook.WebhookApp(
            course_root=REAL_COURSE,
            webhook_secret="sec",
            tokens=tokens,
            course_repo="Pulse-11905/frc-course",
            enqueuer=lambda p: (queued.append(p) or "projects/p/locations/l/queues/q/tasks/t1"),
        )
        st, body = app.handle_event(
            "workflow_run",
            {
                "action": "completed",
                "repository": {"full_name": "Pulse-11905/laviRZ-robot"},
                "installation": {"id": 42},
            },
            delivery="deliv-123",
        )
        self.assertEqual(st, 202)
        self.assertTrue(body["queued"])
        self.assertEqual(body["task"], "projects/p/locations/l/queues/q/tasks/t1")
        self.assertEqual(
            queued,
            [{"kind": "workflow_run", "repo": "Pulse-11905/laviRZ-robot", "installation_id": 42, "delivery": "deliv-123"}],
        )
        # Fast ingress must not call GitHub API before responding
        tokens.get.assert_not_called()

    def test_worker_handles_workflow_run_and_manual_sweep(self):
        fake = fakes.FakeGitHub()
        fake.files_at[("Pulse-11905/frc-course", "main")] = {"roster.yml": ROSTER_BYTES}
        tokens = mock.MagicMock()
        tokens.get.return_value = "ghs_install_tok"
        tokens.default_installation_id.return_value = 42
        sleeps = []
        app = webhook.WebhookApp(
            course_root=REAL_COURSE,
            webhook_secret="sec",
            tokens=tokens,
            course_repo="Pulse-11905/frc-course",
            transport=fake.transport,
            sleep=sleeps.append,
        )
        # workflow_run first attempt absorbs 1 short lag sleep when 0 artifacts
        st, body = app.handle_worker(
            {"kind": "workflow_run", "repo": "Pulse-11905/laviRZ-robot", "installation_id": 42},
            retry_count=0,
        )
        self.assertEqual(st, 200)
        self.assertEqual(body["repo"], "Pulse-11905/laviRZ-robot")
        self.assertEqual(sleeps, [webhook.ARTIFACT_LAG_DELAY_S])

        # manual full-roster sweep resolves default installation id and does not sleep
        sleeps.clear()
        st2, body2 = app.handle_worker({"kind": "manual", "repo": ""}, retry_count=0)
        self.assertEqual(st2, 200)
        self.assertEqual(body2["repo"], "all-roster")
        self.assertEqual(sleeps, [])
        tokens.default_installation_id.assert_called_once_with("Pulse-11905")

    def test_worker_runs_a_course_update(self):
        fake = fakes.FakeGitHub()
        fake.files_at[("Pulse-11905/frc-course", "main")] = {"roster.yml": ROSTER_BYTES}
        tokens = mock.MagicMock()
        tokens.get.return_value = "ghs_install_tok"
        tokens.default_installation_id.return_value = 42
        app = webhook.WebhookApp(course_root=REAL_COURSE, webhook_secret="sec", tokens=tokens,
                                 course_repo="Pulse-11905/frc-course", transport=fake.transport)
        with mock.patch.object(webhook.updates, "run", return_value=[]) as run:
            st, body = app.handle_worker({"kind": "update", "repo": "Pulse-11905/laviRZ-robot"})
        self.assertEqual((st, body["kind"]), (200, "update"))
        args, kw = run.call_args
        self.assertEqual(kw["only"], "Pulse-11905/laviRZ-robot")
        self.assertEqual(kw["course_repo"], "Pulse-11905/frc-course")
        self.assertFalse(kw["dry_run"])
        self.assertNotIn("workflows", kw)          # the App can't write workflow files

    def test_worker_returns_503_on_transient_5xx_and_alerts_mentor_on_final_attempt(self):
        fake = fakes.FakeGitHub()
        fake.files_at[("Pulse-11905/frc-course", "main")] = {"roster.yml": ROSTER_BYTES}
        base_transport = fake.transport

        def flaky_transport(method, url, headers, body):
            if "/actions/artifacts" in url and method == "GET":
                return 502, {}, b'{"message":"Bad Gateway"}'
            return base_transport(method, url, headers, body)

        tokens = mock.MagicMock()
        tokens.get.return_value = "ghs_install_tok"
        app = webhook.WebhookApp(
            course_root=REAL_COURSE,
            webhook_secret="sec",
            tokens=tokens,
            course_repo="Pulse-11905/frc-course",
            transport=flaky_transport,
            sleep=lambda _: None,
            max_task_attempts=3,
        )
        # Early attempt: 503, no mentor issue opened yet
        st0, body0 = app.handle_worker(
            {"kind": "workflow_run", "repo": "Pulse-11905/laviRZ-robot", "installation_id": 42, "delivery": "d1"},
            retry_count=0,
        )
        self.assertEqual(st0, 503)
        self.assertTrue(body0["deferred"])
        self.assertEqual(fake.issues.get("Pulse-11905/frc-course", []), [])

        # Final attempt (retry_count = max_task_attempts - 1 = 2): 503 AND opens course-ops-alert issue
        st2, _ = app.handle_worker(
            {"kind": "workflow_run", "repo": "Pulse-11905/laviRZ-robot", "installation_id": 42, "delivery": "d1"},
            retry_count=2,
        )
        self.assertEqual(st2, 503)
        issues = fake.issues.get("Pulse-11905/frc-course", [])
        self.assertEqual(len(issues), 1)
        self.assertIn("@laviRZ", issues[0]["body"])
        self.assertIn("Pulse-11905/laviRZ-robot", issues[0]["title"])
        self.assertIn(webhook.ALERT_LABEL, [lb["name"] for lb in issues[0]["labels"]])

    def test_sync_mode_filters_and_retries(self):
        fake = fakes.FakeGitHub()
        fake.files_at[("Pulse-11905/frc-course", "main")] = {"roster.yml": ROSTER_BYTES}
        tokens = mock.MagicMock()
        tokens.get.return_value = "ghs_install_tok"
        sleeps = []
        app = webhook.WebhookApp(
            course_root=REAL_COURSE,
            webhook_secret="sec",
            tokens=tokens,
            course_repo="Pulse-11905/frc-course",
            transport=fake.transport,
            sleep=sleeps.append,
        )

        # ping
        st, body = app.handle_event("ping", {"zen": "hi"})
        self.assertEqual((st, body["ok"]), (200, True))

        # non-completed workflow_run ignored without minting a token
        st, body = app.handle_event("workflow_run", {
            "action": "in_progress",
            "repository": {"full_name": "Pulse-11905/laviRZ-robot"},
            "installation": {"id": 42},
        })
        self.assertEqual(st, 200)
        self.assertIn("ignored", body)
        tokens.get.assert_not_called()

        # non-roster repo ignored
        st, body = app.handle_event("workflow_run", {
            "action": "completed",
            "repository": {"full_name": "Pulse-11905/unrelated-repo"},
            "installation": {"id": 42},
        })
        self.assertEqual(st, 200)
        self.assertIn("not in roster", body["ignored"])

        # roster repo workflow_run.completed in sync mode -> lag retries
        st, body = app.handle_event("workflow_run", {
            "action": "completed",
            "repository": {"full_name": "Pulse-11905/laviRZ-robot"},
            "installation": {"id": 42},
        })
        self.assertEqual(st, 200)
        self.assertEqual(body["repo"], "Pulse-11905/laviRZ-robot")
        self.assertEqual(sleeps, list(webhook.SYNC_ARTIFACT_LAG_DELAYS))

        # push to frc-course invalidates live roster cache
        self.assertIsNotNone(app._roster_cache)
        st, body = app.handle_event("push", {"repository": {"full_name": "Pulse-11905/frc-course"}})
        self.assertEqual((st, body["action"]), (200, "roster-cache-cleared"))
        self.assertIsNone(app._roster_cache)

    def test_http_server_health_hmac_and_worker_oidc_auth(self):
        fake = fakes.FakeGitHub()
        fake.files_at[("Pulse-11905/frc-course", "main")] = {"roster.yml": ROSTER_BYTES}
        tokens = mock.MagicMock()
        tokens.get.return_value = "ghs_install_tok"
        tokens.default_installation_id.return_value = 42
        app = webhook.WebhookApp(
            course_root=REAL_COURSE,
            webhook_secret="my-secret",
            tokens=tokens,
            course_repo="Pulse-11905/frc-course",
            transport=fake.transport,
            sleep=lambda _: None,
            enqueuer=lambda p: "task-1",
            worker_verifier=lambda auth: auth == "Bearer valid-oidc-jwt",
        )
        srv = ThreadingHTTPServer(("127.0.0.1", 0), webhook.make_handler(app))
        port = srv.server_address[1]
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            for path in ("/", "/health"):
                with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}") as r:
                    self.assertEqual(r.status, 200)
                    info = json.loads(r.read())
                    self.assertTrue(info["ok"])
                    self.assertTrue(info["queue"])

            # Bad webhook signature -> 401
            payload = b'{"zen":"ok"}'
            req = urllib.request.Request(
                f"http://127.0.0.1:{port}/webhook",
                data=payload,
                headers={"X-GitHub-Event": "ping", "X-Hub-Signature-256": "sha256=deadbeef"},
            )
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(req)
            self.assertEqual(ctx.exception.code, 401)
            ctx.exception.close()

            # Valid webhook signature -> 200 ping
            req2 = urllib.request.Request(
                f"http://127.0.0.1:{port}/webhook",
                data=payload,
                headers={"X-GitHub-Event": "ping", "X-Hub-Signature-256": sign(payload, "my-secret")},
            )
            with urllib.request.urlopen(req2) as r:
                self.assertEqual(r.status, 200)
                self.assertEqual(json.loads(r.read())["event"], "ping")

            # Worker without OIDC token -> 401
            wreq_bad = urllib.request.Request(
                f"http://127.0.0.1:{port}/worker",
                data=b'{"kind":"manual","repo":""}',
                headers={"Content-Type": "application/json"},
            )
            with self.assertRaises(urllib.error.HTTPError) as ctx2:
                urllib.request.urlopen(wreq_bad)
            self.assertEqual(ctx2.exception.code, 401)
            ctx2.exception.close()

            # Worker with valid OIDC token -> 200
            wreq_ok = urllib.request.Request(
                f"http://127.0.0.1:{port}/worker",
                data=b'{"kind":"manual","repo":""}',
                headers={
                    "Content-Type": "application/json",
                    "Authorization": "Bearer valid-oidc-jwt",
                    "X-CloudTasks-TaskRetryCount": "0",
                },
            )
            with urllib.request.urlopen(wreq_ok) as r:
                self.assertEqual(r.status, 200)
                self.assertEqual(json.loads(r.read())["repo"], "all-roster")
        finally:
            srv.shutdown()
            srv.server_close()


if __name__ == "__main__":
    unittest.main()
