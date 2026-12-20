"""First-class GitHub App webhook server for ``courseauto.ops`` (designed for Cloud Run + Cloud Tasks).

Replaces GitHub Actions cron polling with an event-driven, durable two-stage pipeline:

1. **Fast ingress (``POST /webhook``):**
   - Verifies ``X-Hub-Signature-256`` against ``COURSE_WEBHOOK_SECRET`` (constant-time HMAC).
   - On ``push`` to ``<COURSE_REPO>``: invalidates the in-memory ``roster.yml`` cache.
   - On ``workflow_run.completed``: enqueues a durable HTTP task onto GCP Cloud Tasks and returns
     ``202 Accepted`` in < 0.5 s (never hits GitHub's 10 s webhook timeout, even when Claude proof
     reviews or retries take much longer).
2. **Serialized durable worker (``POST /worker``):**
   - Verifies the Google-signed OIDC Bearer JWT issued for ``CLOUD_RUN_SERVICE_ACCOUNT`` and
     ``CLOUD_RUN_SERVICE_URL`` (rejects unauthenticated or wrong-identity callers with ``401``).
   - Mints/caches a scoped installation token for the course GitHub App.
   - Loads ``roster.yml`` live from ``<COURSE_REPO>@main`` (60 s TTL).
   - Runs ``Ops.poll_once(...)`` under a single-instance lock (paired with Cloud Tasks
     ``--max-concurrent-dispatches=1`` and Cloud Run ``--max-instances=1`` so webhooks and manual
     ``course-ops.yml`` dispatches share one serialized queue).
   - On transient GitHub 5xx/429 or still-finalizing runs: returns ``503`` so Cloud Tasks retries
     automatically with durable exponential backoff (~20 min across 10 attempts, zero cron). On the
     final attempt, logs a structured error and best-effort opens/updates a ``course-ops-alert``
     issue mentioning the mentor.

Environment variables:
    COURSE_APP_ID              Numeric GitHub App ID (e.g. 6159291)
    COURSE_APP_PRIVATE_KEY     GitHub App PEM private key (from Secret Manager)
    COURSE_WEBHOOK_SECRET      Shared HMAC secret configured on the GitHub App
    COURSE_REPO                Course repository ``owner/name`` (default from roster.yml)
    COURSE_ROOT                Path to course checkout with ``chapters/`` and fallback ``roster.yml``
    COURSE_DOCS_URL            Public docs base URL (e.g. https://pulse-11905.github.io/frc-course)
    ANTHROPIC_API_KEY          Optional Claude API key for PR proof / peer review advice
    CLOUD_TASKS_PROJECT        GCP project ID for Cloud Tasks (enables async 202 -> /worker mode)
    CLOUD_TASKS_LOCATION       GCP region of the Cloud Tasks queue (e.g. us-central1)
    CLOUD_TASKS_QUEUE          Cloud Tasks queue name (e.g. pulse-course-ops)
    CLOUD_RUN_SERVICE_URL      Public base URL of this Cloud Run service (OIDC audience & target)
    CLOUD_RUN_SERVICE_ACCOUNT  Runtime service account email allowed to invoke ``POST /worker``
    CLOUD_TASKS_MAX_ATTEMPTS   Queue max-attempts (default 10; used to trigger final-attempt alert)
    PORT                       HTTP listen port (Cloud Run sets 8080)
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import json
import os
import threading
import time
import traceback
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable

import yaml

from .common import CourseError, load_yaml, parse_time, run_cli
from .gh import API, GitHub, GitHubError, Transport, urllib_transport
from . import updates
from .ops import Ops, docs_base_from_env

MAX_BODY_BYTES = 5_000_000
ROSTER_TTL_S = 60.0
TOKEN_REFRESH_MARGIN_S = 300.0
ARTIFACT_LAG_DELAY_S = 2.0
SYNC_ARTIFACT_LAG_DELAYS = (2.0, 3.0)
SYNC_TRANSIENT_RETRY_DELAYS = (2.0, 4.0, 8.0, 16.0)
DEFAULT_MAX_TASK_ATTEMPTS = 10
ALERT_LABEL = "course-ops-alert"
METADATA_TOKEN_URL = (
    "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token"
)

# Exact same least-privilege permission set as course-ops.yml (never workflows/administration)
APP_PERMISSIONS = {
    "actions": "write",
    "checks": "write",
    "contents": "write",
    "issues": "write",
    "pull_requests": "write",
    "metadata": "read",
}


def verify_signature(body: bytes, header: str | None, secret: str) -> bool:
    """Verify GitHub's ``X-Hub-Signature-256: sha256=<hex>`` header in constant time."""
    if not secret or not header or not header.startswith("sha256="):
        return False
    expected = "sha256=" + hmac.new(secret.encode("utf-8"), body, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, header.strip())


def make_app_jwt(app_id: str | int, private_key_pem: str, now: float | None = None) -> str:
    """Sign a short-lived RS256 GitHub App JWT (valid 9 minutes)."""
    import jwt

    ts = int(now if now is not None else time.time())
    payload = {"iat": ts - 60, "exp": ts + 540, "iss": str(app_id)}
    token = jwt.encode(payload, private_key_pem, algorithm="RS256")
    return token.decode("utf-8") if isinstance(token, bytes) else token


def make_google_oidc_verifier(expected_audience: str, expected_email: str) -> Callable[[str | None], bool]:
    """Return a verifier for Cloud Tasks / Cloud Run Google-signed OIDC Bearer JWTs."""
    aud = expected_audience.rstrip("/")
    email = expected_email.strip().lower()

    def verify(auth_header: str | None) -> bool:
        if not auth_header or not auth_header.startswith("Bearer "):
            return False
        token = auth_header[7:].strip()
        if not token:
            return False
        try:
            from google.auth.transport import requests as google_requests
            from google.oauth2 import id_token

            claims = id_token.verify_oauth2_token(token, google_requests.Request(), audience=aud)
        except Exception as e:
            print(f"[worker] OIDC token rejected: {type(e).__name__}: {e}", flush=True)
            return False
        return (
            claims.get("email_verified") is True
            and str(claims.get("email") or "").strip().lower() == email
        )

    return verify


class CloudTasksEnqueuer:
    """Enqueues durable HTTP tasks onto GCP Cloud Tasks using Cloud Run's metadata token."""

    def __init__(
        self,
        *,
        project: str,
        location: str,
        queue: str,
        service_url: str,
        service_account: str,
        clock: Callable[[], float] | None = None,
    ):
        self.project = project
        self.location = location
        self.queue = queue
        self.service_url = service_url.rstrip("/")
        self.service_account = service_account
        self.clock = clock or time.time
        self._lock = threading.Lock()
        self._access_token: tuple[str, float] | None = None

    def _get_access_token(self) -> str:
        with self._lock:
            now = self.clock()
            if self._access_token and self._access_token[1] - now > 60.0:
                return self._access_token[0]
            req = urllib.request.Request(METADATA_TOKEN_URL, headers={"Metadata-Flavor": "Google"})
            with urllib.request.urlopen(req, timeout=10) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            tok = data["access_token"]
            exp = now + float(data.get("expires_in", 3600))
            self._access_token = (tok, exp)
            return tok

    def __call__(self, payload: dict[str, Any]) -> str:
        url = (
            f"https://cloudtasks.googleapis.com/v2/projects/{self.project}"
            f"/locations/{self.location}/queues/{self.queue}/tasks"
        )
        body_b64 = base64.b64encode(json.dumps(payload, separators=(",", ":")).encode("utf-8")).decode("ascii")
        task_req = {
            "task": {
                "dispatchDeadline": "300s",
                "httpRequest": {
                    "httpMethod": "POST",
                    "url": f"{self.service_url}/worker",
                    "headers": {"Content-Type": "application/json"},
                    "body": body_b64,
                    "oidcToken": {
                        "serviceAccountEmail": self.service_account,
                        "audience": self.service_url,
                    },
                },
            }
        }
        tok = self._get_access_token()
        req = urllib.request.Request(
            url,
            data=json.dumps(task_req).encode("utf-8"),
            headers={"Authorization": f"Bearer {tok}", "Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=10) as resp:
            created = json.loads(resp.read().decode("utf-8"))
        return str(created.get("name") or "")


class TokenCache:
    """Caches scoped GitHub App installation access tokens per installation ID."""

    def __init__(
        self,
        app_id: str | int,
        private_key_pem: str,
        *,
        api: str = API,
        transport: Transport | None = None,
        clock: Callable[[], float] | None = None,
        jwt_signer: Callable[[str | int, str, float], str] | None = None,
    ):
        self.app_id = str(app_id)
        self.private_key_pem = private_key_pem
        self.api = api.rstrip("/")
        self.transport = transport or urllib_transport
        self.clock = clock or time.time
        self.jwt_signer = jwt_signer or make_app_jwt
        self._lock = threading.Lock()
        self._tokens: dict[int, tuple[str, float]] = {}
        self._default_inst_id: int | None = None

    def default_installation_id(self, owner: str | None = None) -> int:
        with self._lock:
            if self._default_inst_id is not None:
                return self._default_inst_id
            now = self.clock()
            app_jwt = self.jwt_signer(self.app_id, self.private_key_pem, now)
            gh_app = GitHub(app_jwt, self.api, transport=self.transport)
            insts = gh_app.get("/app/installations", params={"per_page": 20}) or []
            if owner:
                for inst in insts:
                    if ((inst.get("account") or {}).get("login") or "").lower() == owner.lower():
                        self._default_inst_id = int(inst["id"])
                        return self._default_inst_id
            if len(insts) == 1:
                self._default_inst_id = int(insts[0]["id"])
                return self._default_inst_id
            raise CourseError(f"couldn't resolve GitHub App installation ID for owner {owner!r}")

    def get(self, installation_id: int) -> str:
        with self._lock:
            hit = self._tokens.get(installation_id)
            now = self.clock()
            if hit and hit[1] - now > TOKEN_REFRESH_MARGIN_S:
                return hit[0]
            app_jwt = self.jwt_signer(self.app_id, self.private_key_pem, now)
            gh_app = GitHub(app_jwt, self.api, transport=self.transport)
            resp = gh_app.post(
                f"/app/installations/{int(installation_id)}/access_tokens",
                {"permissions": APP_PERMISSIONS},
            )
            token = resp["token"]
            exp_dt = parse_time(resp.get("expires_at"))
            expires = exp_dt.timestamp() if exp_dt else (now + 3600.0)
            self._tokens[installation_id] = (token, expires)
            return token


class WebhookApp:
    """Webhook ingress + serialized Cloud Tasks worker backed by ``courseauto.ops.Ops``."""

    def __init__(
        self,
        *,
        course_root: str | Path,
        webhook_secret: str,
        tokens: TokenCache,
        course_repo: str | None = None,
        anthropic_key: str | None = None,
        docs_base: str | None = None,
        api: str = API,
        transport: Transport | None = None,
        clock: Callable[[], float] | None = None,
        sleep: Callable[[float], None] | None = None,
        enqueuer: Callable[[dict[str, Any]], str] | None = None,
        worker_verifier: Callable[[str | None], bool] | None = None,
        max_task_attempts: int = DEFAULT_MAX_TASK_ATTEMPTS,
    ):
        self.course_root = Path(course_root)
        self.webhook_secret = webhook_secret
        self.tokens = tokens
        self.fallback_roster = load_yaml(self.course_root / "roster.yml") or {}
        self.course_repo = (
            course_repo
            or os.environ.get("COURSE_REPO")
            or f"{self.fallback_roster.get('org')}/{self.fallback_roster.get('courseRepo')}"
        )
        self.anthropic_key = anthropic_key
        self.docs_base = docs_base
        self.api = api.rstrip("/")
        self.transport = transport
        self.clock = clock or time.time
        self.sleep = sleep or time.sleep
        self.enqueuer = enqueuer
        self.worker_verifier = worker_verifier
        self.max_task_attempts = max(1, int(max_task_attempts))
        self._roster_lock = threading.Lock()
        self._roster_cache: tuple[dict, float] | None = None
        self._repo_locks_guard = threading.Lock()
        self._repo_locks: dict[str, threading.Lock] = {}

    def _repo_lock(self, repo: str) -> threading.Lock:
        key = repo.lower()
        with self._repo_locks_guard:
            lock = self._repo_locks.get(key)
            if lock is None:
                lock = threading.Lock()
                self._repo_locks[key] = lock
            return lock

    def invalidate_roster(self) -> None:
        with self._roster_lock:
            self._roster_cache = None

    def load_roster(self, gh: GitHub) -> dict:
        """Fetch live ``roster.yml`` from ``<course_repo>@main`` (cached for ROSTER_TTL_S)."""
        now = self.clock()
        with self._roster_lock:
            if self._roster_cache and now - self._roster_cache[1] < ROSTER_TTL_S:
                return self._roster_cache[0]
        try:
            raw = gh.get_file(self.course_repo, "roster.yml", "main")
            if raw:
                parsed = yaml.safe_load(raw.decode("utf-8")) or {}
                if isinstance(parsed, dict) and parsed.get("org"):
                    with self._roster_lock:
                        self._roster_cache = (parsed, now)
                    return parsed
        except (CourseError, yaml.YAMLError, UnicodeDecodeError) as e:
            print(f"warning: couldn't fetch live roster.yml from {self.course_repo}: {e}", flush=True)
        return self.fallback_roster

    def _alert_mentor_exhausted(self, gh: GitHub, roster: dict, target: str, delivery: str) -> None:
        """Best-effort alert on ``<course_repo>`` when durable Cloud Tasks retries are exhausted."""
        mentor = (roster.get("mentor") or "").strip()
        marker = f"<!-- courseauto:ops-alert target={target} -->"
        mention = f"@{mentor} " if mentor else ""
        body = (
            f"{marker}\n"
            f"{mention}Cloud Tasks exhausted all {self.max_task_attempts} retry attempts for `{target}`"
            + (f" (delivery `{delivery}`)" if delivery else "")
            + ".\n\n"
            "An artifact is still waiting after repeated transient failures (GitHub 5xx/429 or an "
            "unexpected error). Check Cloud Run logs for `pulse-course-ops`, then run "
            "**Actions → `course-ops` → Run workflow** once the outage clears."
        )
        try:
            open_issues = gh.get(
                f"/repos/{self.course_repo}/issues",
                params={"state": "open", "labels": ALERT_LABEL, "per_page": 50},
            ) or []
            for issue in open_issues:
                if marker in (issue.get("body") or ""):
                    gh.post(f"/repos/{self.course_repo}/issues/{issue['number']}/comments", {"body": body})
                    return
            gh.request(
                "POST",
                f"/repos/{self.course_repo}/labels",
                {"name": ALERT_LABEL, "color": "d93f0b", "description": "Deferred course-ops grading alert"},
                ok=(422,),
            )
            gh.post(
                f"/repos/{self.course_repo}/issues",
                {
                    "title": f"course-ops: retries exhausted for {target}",
                    "body": body,
                    "labels": [ALERT_LABEL],
                },
            )
        except Exception as e:
            print(f"[worker] ERROR failed to post mentor alert for {target}: {e}", flush=True)

    def alert_mentor_error(self, target: str, reason: str, delivery: str = "",
                           installation_id: int | None = None) -> None:
        """Best-effort alert when an unhandled worker crash exhausts retries or enqueue fails."""
        try:
            inst_id = installation_id
            if not isinstance(inst_id, int):
                owner = self.course_repo.split("/")[0] if "/" in self.course_repo else None
                inst_id = self.tokens.default_installation_id(owner)
            gh = GitHub(self.tokens.get(inst_id), self.api, transport=self.transport)
            roster = self.fallback_roster
            mentor = str(roster.get("mentor") or "").strip().lstrip("@")
            mention = f"@{mentor} — " if mentor else ""
            marker = f"<!-- courseauto:ops-alert target={target} -->"
            body = (
                f"{marker}\n"
                f"{mention}course-ops hit an unrecovered error for `{target}`"
                + (f" (delivery `{delivery}`)" if delivery else "")
                + f":\n\n`{reason[:400]}`\n\n"
                "Check Cloud Run logs for `pulse-course-ops`, then run "
                "**Actions → `course-ops` → Run workflow** once resolved."
            )
            open_issues = gh.get(
                f"/repos/{self.course_repo}/issues",
                params={"state": "open", "labels": ALERT_LABEL, "per_page": 50},
            ) or []
            for issue in open_issues:
                if marker in (issue.get("body") or ""):
                    gh.post(f"/repos/{self.course_repo}/issues/{issue['number']}/comments", {"body": body})
                    return
            gh.request(
                "POST",
                f"/repos/{self.course_repo}/labels",
                {"name": ALERT_LABEL, "color": "d93f0b", "description": "Deferred course-ops grading alert"},
                ok=(422,),
            )
            gh.post(
                f"/repos/{self.course_repo}/issues",
                {"title": f"course-ops: error for {target}", "body": body, "labels": [ALERT_LABEL]},
            )
        except Exception as e:
            print(f"[worker] ERROR failed to post error alert for {target}: {e}", flush=True)

    def handle_event(
        self, event_name: str, payload: dict[str, Any], *, delivery: str = ""
    ) -> tuple[int, dict[str, Any]]:
        """Process a verified GitHub webhook event. Returns ``(http_status, json_body)``."""
        if event_name == "ping":
            return 200, {"ok": True, "event": "ping"}

        repo_name = ((payload.get("repository") or {}).get("full_name") or "").strip()
        if event_name == "push":
            if repo_name.lower() == self.course_repo.lower():
                self.invalidate_roster()
                return 200, {"ok": True, "event": "push", "action": "roster-cache-cleared"}
            return 200, {"ok": True, "ignored": f"push on {repo_name}"}

        if event_name != "workflow_run":
            return 200, {"ok": True, "ignored": f"event {event_name}"}

        action = payload.get("action")
        if action != "completed":
            return 200, {"ok": True, "ignored": f"workflow_run.{action}"}

        inst_id = (payload.get("installation") or {}).get("id")
        if not repo_name or not isinstance(inst_id, int):
            return 400, {"ok": False, "error": "missing repository.full_name or installation.id"}

        if self.enqueuer is not None:
            task_payload = {
                "kind": "workflow_run",
                "repo": repo_name,
                "installation_id": inst_id,
                "delivery": delivery,
            }
            try:
                task_name = self.enqueuer(task_payload)
            except Exception as first_err:
                self.sleep(1.0)
                try:
                    task_name = self.enqueuer(task_payload)
                except Exception as e:
                    print(f"[webhook] CRITICAL enqueue failed for {repo_name} delivery={delivery}: {e}", flush=True)
                    self.alert_mentor_error(
                        repo_name, f"Cloud Tasks enqueue failed: {type(e).__name__}: {e}",
                        delivery=delivery, installation_id=inst_id,
                    )
                    raise first_err from e
            return 202, {"ok": True, "queued": True, "repo": repo_name, "task": task_name}

        # Synchronous fallback (local dev / unit tests without Cloud Tasks)
        return self._run_sync(repo_name, inst_id)

    def _run_sync(self, repo_name: str, inst_id: int) -> tuple[int, dict[str, Any]]:
        token = self.tokens.get(inst_id)
        gh = GitHub(token, self.api, transport=self.transport)
        roster = self.load_roster(gh)
        ops = Ops(
            gh,
            self.course_root,
            roster,
            course_repo=self.course_repo,
            anthropic_key=self.anthropic_key,
            docs_base=self.docs_base,
        )
        roster_repos = {r.lower(): r for r in ops.repos()}
        canonical = roster_repos.get(repo_name.lower())
        if not canonical:
            return 200, {"ok": True, "ignored": f"{repo_name} not in roster"}

        with self._repo_lock(canonical):
            done = ops.poll_once(only=canonical)
            if not done and canonical not in ops.waiting and canonical not in ops.deferred and not ops.throttled:
                for delay in SYNC_ARTIFACT_LAG_DELAYS:
                    self.sleep(delay)
                    done += ops.poll_once(only=canonical)
                    if done or canonical in ops.waiting or canonical in ops.deferred or ops.throttled:
                        break
            if canonical in ops.waiting or canonical in ops.deferred or ops.throttled:
                for delay in SYNC_TRANSIENT_RETRY_DELAYS:
                    self.sleep(delay)
                    done += ops.poll_once(only=canonical)
                    if canonical not in ops.waiting and canonical not in ops.deferred and not ops.throttled:
                        break
            still_deferred = canonical in ops.waiting or canonical in ops.deferred or ops.throttled

        handled = [{"repo": r, "artifact": k, "id": aid, "outcome": out} for r, k, aid, out in done]
        if still_deferred:
            return 503, {"ok": False, "repo": canonical, "handled": handled, "deferred": True}
        return 200, {"ok": True, "repo": canonical, "handled": handled}

    def handle_worker(self, payload: dict[str, Any], *, retry_count: int = 0) -> tuple[int, dict[str, Any]]:
        """Execute a Cloud Tasks worker payload (serialized by queue + single-instance lock)."""
        kind = str(payload.get("kind") or "workflow_run").strip()
        repo_name = str(payload.get("repo") or "").strip()
        delivery = str(payload.get("delivery") or "").strip()
        inst_id = payload.get("installation_id")
        if not isinstance(inst_id, int):
            owner = self.course_repo.split("/")[0] if "/" in self.course_repo else None
            inst_id = self.tokens.default_installation_id(owner)

        token = self.tokens.get(inst_id)
        gh = GitHub(token, self.api, transport=self.transport)
        roster = self.load_roster(gh)
        ops = Ops(
            gh,
            self.course_root,
            roster,
            course_repo=self.course_repo,
            anthropic_key=self.anthropic_key,
            docs_base=self.docs_base,
        )

        canonical: str | None = None
        if repo_name:
            roster_repos = {r.lower(): r for r in ops.repos()}
            canonical = roster_repos.get(repo_name.lower())
            if not canonical:
                return 200, {"ok": True, "ignored": f"{repo_name} not in roster"}

        target_label = canonical or "all-roster"
        if kind == "update":
            # A course update (``courseauto.updates``): idempotent, so a retry after an error is safe.
            # Never workflow files: the App can't write them (the mentor's machine can).
            with self._repo_lock(target_label):
                results = updates.run(gh, ops.course, roster, course_repo=self.course_repo, only=canonical,
                                      dry_run=bool(payload.get("dry_run")))
            return 200, {"ok": True, "kind": "update", "results": [r.summary() for r in results]}

        with self._repo_lock(target_label):
            done = ops.poll_once(only=canonical)
            # On the initial webhook attempt, absorb a 1-2 s artifact-listing lag in place
            if (
                kind == "workflow_run"
                and retry_count == 0
                and not done
                and not ops.waiting
                and not ops.deferred
                and not ops.throttled
            ):
                self.sleep(ARTIFACT_LAG_DELAY_S)
                done += ops.poll_once(only=canonical)
            still_deferred = bool(ops.waiting or ops.deferred or ops.throttled)

        handled = [{"repo": r, "artifact": k, "id": aid, "outcome": out} for r, k, aid, out in done]
        if still_deferred:
            if retry_count >= self.max_task_attempts - 1:
                print(
                    f"[worker] ERROR retries exhausted ({retry_count + 1}/{self.max_task_attempts}) "
                    f"for {target_label} waiting={sorted(ops.waiting)} deferred={sorted(ops.deferred)} "
                    f"throttled={ops.throttled}",
                    flush=True,
                )
                self._alert_mentor_exhausted(gh, roster, target_label, delivery)
            return 503, {
                "ok": False,
                "repo": target_label,
                "handled": handled,
                "deferred": True,
                "retryCount": retry_count,
            }
        return 200, {"ok": True, "repo": target_label, "handled": handled}


def make_handler(app: WebhookApp) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        def _send(self, status: int, body: dict[str, Any]) -> None:
            raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def _read_json_body(self) -> tuple[bytes, dict[str, Any]] | None:
            try:
                length = int(self.headers.get("Content-Length") or "0")
            except ValueError:
                self._send(400, {"ok": False, "error": "invalid Content-Length"})
                return None
            if length <= 0 or length > MAX_BODY_BYTES:
                self._send(413 if length > MAX_BODY_BYTES else 400, {"ok": False, "error": "invalid body size"})
                return None
            body = self.rfile.read(length)
            return body, {}

        def do_GET(self) -> None:
            if self.path in ("/", "/health"):
                self._send(
                    200,
                    {
                        "ok": True,
                        "service": "pulse-course-ops",
                        "courseRepo": app.course_repo,
                        "queue": app.enqueuer is not None,
                    },
                )
            else:
                self._send(404, {"ok": False, "error": "not found"})

        def do_POST(self) -> None:
            if self.path == "/worker":
                self._handle_worker_post()
                return
            if self.path not in ("/", "/webhook", "/api/webhook"):
                self._send(404, {"ok": False, "error": "not found"})
                return
            read = self._read_json_body()
            if read is None:
                return
            body, _ = read
            sig = self.headers.get("X-Hub-Signature-256")
            if not verify_signature(body, sig, app.webhook_secret):
                self._send(401, {"ok": False, "error": "invalid signature"})
                return
            try:
                payload = json.loads(body.decode("utf-8"))
                if not isinstance(payload, dict):
                    raise ValueError("JSON root must be an object")
            except (UnicodeDecodeError, ValueError) as e:
                self._send(400, {"ok": False, "error": f"invalid JSON: {e}"})
                return
            event_name = (self.headers.get("X-GitHub-Event") or "").strip()
            delivery = (self.headers.get("X-GitHub-Delivery") or "").strip()
            try:
                status, resp = app.handle_event(event_name, payload, delivery=delivery)
                print(
                    f"[webhook] delivery={delivery} event={event_name} status={status} resp={json.dumps(resp)}",
                    flush=True,
                )
                self._send(status, resp)
            except Exception as e:
                traceback.print_exc()
                self._send(500, {"ok": False, "error": f"{type(e).__name__}: {e}"})

        def _handle_worker_post(self) -> None:
            if app.worker_verifier is None or not app.worker_verifier(self.headers.get("Authorization")):
                self._send(401, {"ok": False, "error": "unauthorized worker request"})
                return
            read = self._read_json_body()
            if read is None:
                return
            body, _ = read
            try:
                payload = json.loads(body.decode("utf-8"))
                if not isinstance(payload, dict):
                    raise ValueError("JSON root must be an object")
            except (UnicodeDecodeError, ValueError) as e:
                self._send(400, {"ok": False, "error": f"invalid JSON: {e}"})
                return
            try:
                retry_count = int(self.headers.get("X-CloudTasks-TaskRetryCount") or "0")
            except ValueError:
                retry_count = 0
            task_name = (self.headers.get("X-CloudTasks-TaskName") or "").strip()
            try:
                status, resp = app.handle_worker(payload, retry_count=retry_count)
                print(
                    f"[worker] task={task_name} retry={retry_count} status={status} resp={json.dumps(resp)}",
                    flush=True,
                )
                self._send(status, resp)
            except Exception as e:
                traceback.print_exc()
                if retry_count >= app.max_task_attempts - 1:
                    target = str(payload.get("repo") or "all-roster").strip() or "all-roster"
                    delivery = str(payload.get("delivery") or "").strip()
                    inst_id = payload.get("installation_id")
                    print(
                        f"[worker] ERROR unhandled crash on final attempt ({retry_count + 1}/{app.max_task_attempts}) "
                        f"for {target}: {type(e).__name__}: {e}",
                        flush=True,
                    )
                    app.alert_mentor_error(
                        target, f"{type(e).__name__}: {e}",
                        delivery=delivery,
                        installation_id=inst_id if isinstance(inst_id, int) else None,
                    )
                self._send(500, {"ok": False, "error": f"{type(e).__name__}: {e}"})

        def log_message(self, fmt: str, *args: Any) -> None:
            # Structured logs are printed by do_POST; suppress noisy default stderr access logs for health checks
            if args and (str(args[0]).startswith("GET /health ") or str(args[0]).startswith("GET / ")):
                return
            print(f"[http] {self.address_string()} - {fmt % args}", flush=True)

    return Handler


def build_from_env(course_root: str | Path | None = None) -> WebhookApp:
    root = Path(course_root or os.environ.get("COURSE_ROOT") or ".")
    app_id = (os.environ.get("COURSE_APP_ID") or "").strip()
    private_key = (os.environ.get("COURSE_APP_PRIVATE_KEY") or "").strip()
    webhook_secret = (os.environ.get("COURSE_WEBHOOK_SECRET") or "").strip()
    if not app_id or not private_key or not webhook_secret:
        raise CourseError("COURSE_APP_ID, COURSE_APP_PRIVATE_KEY, and COURSE_WEBHOOK_SECRET must be set")
    # Support single-line escaped newlines if passed via env var
    if "\\n" in private_key and "\n" not in private_key:
        private_key = private_key.replace("\\n", "\n")
    tokens = TokenCache(app_id, private_key, api=os.environ.get("GITHUB_API_URL", API))

    ct_project = (os.environ.get("CLOUD_TASKS_PROJECT") or "").strip()
    ct_location = (os.environ.get("CLOUD_TASKS_LOCATION") or "").strip()
    ct_queue = (os.environ.get("CLOUD_TASKS_QUEUE") or "").strip()
    service_url = (os.environ.get("CLOUD_RUN_SERVICE_URL") or "").strip()
    service_sa = (os.environ.get("CLOUD_RUN_SERVICE_ACCOUNT") or "").strip()
    max_attempts = int(os.environ.get("CLOUD_TASKS_MAX_ATTEMPTS") or str(DEFAULT_MAX_TASK_ATTEMPTS))

    enqueuer = None
    worker_verifier = None
    if ct_project and ct_location and ct_queue and service_url and service_sa:
        enqueuer = CloudTasksEnqueuer(
            project=ct_project,
            location=ct_location,
            queue=ct_queue,
            service_url=service_url,
            service_account=service_sa,
        )
        worker_verifier = make_google_oidc_verifier(service_url, service_sa)

    return WebhookApp(
        course_root=root,
        webhook_secret=webhook_secret,
        tokens=tokens,
        course_repo=os.environ.get("COURSE_REPO") or None,
        anthropic_key=os.environ.get("ANTHROPIC_API_KEY") or None,
        docs_base=docs_base_from_env(),
        api=os.environ.get("GITHUB_API_URL", API),
        enqueuer=enqueuer,
        worker_verifier=worker_verifier,
        max_task_attempts=max_attempts,
    )


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.webhook", description="GitHub App webhook server for courseauto.ops")
    ap.add_argument("--course-root", default=None, help="course directory containing chapters/ and roster.yml")
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=int(os.environ.get("PORT", "8080")))
    args = ap.parse_args(argv)
    app = build_from_env(args.course_root)
    server = ThreadingHTTPServer((args.host, args.port), make_handler(app))
    mode = "cloud-tasks" if app.enqueuer else "sync"
    print(f"[webhook] listening on {args.host}:{args.port} for {app.course_repo} (mode={mode})", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    run_cli(main)
