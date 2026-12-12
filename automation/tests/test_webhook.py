"""Unit tests for the Cloud Run GitHub App webhook server (courseauto.webhook)."""

import hashlib
import hmac
import json
import threading
import unittest
import urllib.error
import urllib.request
from http.server import ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import fakes
from helpers import REAL_COURSE

from courseauto import webhook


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
            calls.append((method, url, json.loads(body.decode("utf-8"))))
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
        self.assertEqual(cache.get(99), "ghs_tok_1")
        now[0] += 1800  # 30 min left (> 5 min margin) -> cached
        self.assertEqual(cache.get(99), "ghs_tok_1")
        self.assertEqual(len(calls), 1)
        self.assertEqual(calls[0][2]["permissions"], webhook.APP_PERMISSIONS)
        self.assertNotIn("workflows", calls[0][2]["permissions"])
        self.assertNotIn("administration", calls[0][2]["permissions"])
        now[0] += 1600  # < 5 min left -> refreshes
        self.assertEqual(cache.get(99), "ghs_tok_2")
        self.assertEqual(len(calls), 2)

    def test_handle_event_filters_and_processes_workflow_run(self):
        fake = fakes.FakeGitHub()
        fake.files_at[("Pulse-11905/frc-course", "main")] = {
            "roster.yml": (
                "org: Pulse-11905\ncourseRepo: frc-course\ntemplateRepo: robot-template\n"
                "courseRef: v1\nmentor: laviRZ\nappSlug: pulse-11905-course\nappId: 6159291\n"
                "students:\n  - github: laviRZ\n    name: Lavi\n    language: en\n    pro: false\n"
            ).encode("utf-8"),
        }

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

        # roster repo workflow_run.completed -> polls that repo (with 1 retry when 0 artifacts)
        st, body = app.handle_event("workflow_run", {
            "action": "completed",
            "repository": {"full_name": "Pulse-11905/laviRZ-robot"},
            "installation": {"id": 42},
        })
        self.assertEqual(st, 200)
        self.assertEqual(body["repo"], "Pulse-11905/laviRZ-robot")
        self.assertEqual(body["handled"], [])
        self.assertEqual(sleeps, [webhook.ARTIFACT_RETRY_DELAY_S])

        # push to frc-course invalidates live roster cache
        self.assertIsNotNone(app._roster_cache)
        st, body = app.handle_event("push", {"repository": {"full_name": "Pulse-11905/frc-course"}})
        self.assertEqual((st, body["action"]), (200, "roster-cache-cleared"))
        self.assertIsNone(app._roster_cache)

    def test_http_server_healthz_and_hmac_rejection(self):
        tokens = mock.MagicMock()
        app = webhook.WebhookApp(
            course_root=REAL_COURSE,
            webhook_secret="my-secret",
            tokens=tokens,
            course_repo="Pulse-11905/frc-course",
        )
        srv = ThreadingHTTPServer(("127.0.0.1", 0), webhook.make_handler(app))
        port = srv.server_address[1]
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/healthz") as r:
                self.assertEqual(r.status, 200)
                self.assertTrue(json.loads(r.read())["ok"])

            # Bad signature -> 401
            payload = b'{"zen":"ok"}'
            req = urllib.request.Request(
                f"http://127.0.0.1:{port}/webhook",
                data=payload,
                headers={"X-GitHub-Event": "ping", "X-Hub-Signature-256": "sha256=deadbeef"},
            )
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(req)
            self.assertEqual(ctx.exception.code, 401)

            # Valid signature -> 200
            req2 = urllib.request.Request(
                f"http://127.0.0.1:{port}/webhook",
                data=payload,
                headers={"X-GitHub-Event": "ping", "X-Hub-Signature-256": sign(payload, "my-secret")},
            )
            with urllib.request.urlopen(req2) as r:
                self.assertEqual(r.status, 200)
                self.assertEqual(json.loads(r.read())["event"], "ping")
        finally:
            srv.shutdown()
            srv.server_close()


if __name__ == "__main__":
    unittest.main()
