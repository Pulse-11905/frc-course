"""First-class GitHub App webhook server for ``courseauto.ops`` (designed for Cloud Run).

Replaces GitHub Actions cron polling (``course-ops.yml``) with real-time event-driven handling:
when a student repo's workflow finishes (``grade.yml``, ``next-chapter.yml``, ``hint.yml``,
``robot-run.yml``), GitHub delivers ``workflow_run.completed`` directly to this server, which:

1. Verifies ``X-Hub-Signature-256`` against ``COURSE_WEBHOOK_SECRET`` (constant-time HMAC).
2. Mints (and caches) a scoped installation token for the ``pulse-11905-course`` GitHub App.
3. Loads ``roster.yml`` live from ``<COURSE_REPO>@main`` (cached 60 s, invalidated on push to
   ``<COURSE_REPO>``) so adding students works immediately without redeploying.
4. Runs ``Ops.poll_once(only=repo)`` under a per-repo lock (with bounded backoff retries for
   GitHub artifact-listing lag or transient 5xx/429 errors; deploy with ``--max-instances=1`` so
   the per-repo lock serializes all runs for a repo).

Environment variables:
    COURSE_APP_ID           Numeric GitHub App ID (e.g. 6159291)
    COURSE_APP_PRIVATE_KEY  GitHub App PEM private key (from Secret Manager)
    COURSE_WEBHOOK_SECRET   Shared HMAC secret configured on the GitHub App
    COURSE_REPO             Course repository ``owner/name`` (default from roster.yml)
    COURSE_ROOT             Path to course checkout with ``chapters/`` and fallback ``roster.yml``
    COURSE_DOCS_URL         Public docs base URL (e.g. https://pulse-11905.github.io/frc-course)
    ANTHROPIC_API_KEY       Optional Claude API key for PR proof / peer review advice
    PORT                    HTTP listen port (Cloud Run sets 8080)
"""

from __future__ import annotations

import argparse
import datetime as _dt
import hashlib
import hmac
import json
import os
import threading
import time
import traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable

import yaml

from .common import CourseError, load_yaml, parse_time, run_cli
from .gh import API, GitHub, GitHubError, Transport, urllib_transport
from .ops import Ops, docs_base_from_env

MAX_BODY_BYTES = 5_000_000
ROSTER_TTL_S = 60.0
TOKEN_REFRESH_MARGIN_S = 300.0
ARTIFACT_LAG_DELAYS = (2.0, 3.0)
TRANSIENT_RETRY_DELAYS = (2.0, 4.0, 8.0, 16.0)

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
    """Stateless-friendly webhook processor backed by ``courseauto.ops.Ops``."""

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

    def handle_event(self, event_name: str, payload: dict[str, Any]) -> tuple[int, dict[str, Any]]:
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
            # 1) Artifact listing lag behind workflow_run.completed (short bounded retries)
            if not done and canonical not in ops.waiting and canonical not in ops.deferred and not ops.throttled:
                for delay in ARTIFACT_LAG_DELAYS:
                    self.sleep(delay)
                    done += ops.poll_once(only=canonical)
                    if done or canonical in ops.waiting or canonical in ops.deferred or ops.throttled:
                        break
            # 2) Transient 5xx/429 or still-finalizing run (bounded exponential backoff)
            if canonical in ops.waiting or canonical in ops.deferred or ops.throttled:
                for delay in TRANSIENT_RETRY_DELAYS:
                    self.sleep(delay)
                    done += ops.poll_once(only=canonical)
                    if canonical not in ops.waiting and canonical not in ops.deferred and not ops.throttled:
                        break
            still_deferred = canonical in ops.waiting or canonical in ops.deferred or ops.throttled

        handled = [{"repo": r, "artifact": k, "id": aid, "outcome": out} for r, k, aid, out in done]
        if still_deferred:
            return 503, {"ok": False, "repo": canonical, "handled": handled, "deferred": True}
        return 200, {"ok": True, "repo": canonical, "handled": handled}


def make_handler(app: WebhookApp) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        def _send(self, status: int, body: dict[str, Any]) -> None:
            raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self) -> None:
            if self.path in ("/", "/health"):
                self._send(200, {"ok": True, "service": "pulse-course-ops", "courseRepo": app.course_repo})
            else:
                self._send(404, {"ok": False, "error": "not found"})

        def do_POST(self) -> None:
            if self.path not in ("/", "/webhook", "/api/webhook"):
                self._send(404, {"ok": False, "error": "not found"})
                return
            try:
                length = int(self.headers.get("Content-Length") or "0")
            except ValueError:
                self._send(400, {"ok": False, "error": "invalid Content-Length"})
                return
            if length <= 0 or length > MAX_BODY_BYTES:
                self._send(413 if length > MAX_BODY_BYTES else 400, {"ok": False, "error": "invalid body size"})
                return
            body = self.rfile.read(length)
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
                status, resp = app.handle_event(event_name, payload)
                print(
                    f"[webhook] delivery={delivery} event={event_name} status={status} resp={json.dumps(resp)}",
                    flush=True,
                )
                self._send(status, resp)
            except Exception as e:
                traceback.print_exc()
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
    return WebhookApp(
        course_root=root,
        webhook_secret=webhook_secret,
        tokens=tokens,
        course_repo=os.environ.get("COURSE_REPO") or None,
        anthropic_key=os.environ.get("ANTHROPIC_API_KEY") or None,
        docs_base=docs_base_from_env(),
        api=os.environ.get("GITHUB_API_URL", API),
    )


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.webhook", description="GitHub App webhook server for courseauto.ops")
    ap.add_argument("--course-root", default=None, help="course directory containing chapters/ and roster.yml")
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=int(os.environ.get("PORT", "8080")))
    args = ap.parse_args(argv)
    app = build_from_env(args.course_root)
    server = ThreadingHTTPServer((args.host, args.port), make_handler(app))
    print(f"[webhook] listening on {args.host}:{args.port} for {app.course_repo}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    run_cli(main)
