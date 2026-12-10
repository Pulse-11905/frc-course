"""A local stand-in for everything courseauto reaches over the network, for end-to-end tests.

- :class:`FakeNetwork` routes by host: ``api.github.com`` -> :class:`fakes.FakeGitHub`,
  ``api.anthropic.com`` -> a fake Claude (a function of the request body), issue/proof
  attachments -> bytes the test registers. **Any other URL fails the test** (and is recorded).
- :func:`offline` patches courseauto's HTTP transport in this process (for calling a CLI's
  ``main()`` directly) and blocks ``urllib.request.urlopen`` so nothing can leak out.
- :class:`NetServer` serves the same FakeNetwork on 127.0.0.1 for *subprocesses* (the workflow
  runner's ``run:`` steps): :func:`write_shim` writes a ``sitecustomize.py`` that, when its dir is
  first on PYTHONPATH and ``COURSEAUTO_FAKE_NET`` is set, sends courseauto's requests to that
  server (with the original URL in a header) and blocks every other urlopen; with
  ``WFRUN_FAKE_CLOCK`` set it also gives the process a virtual clock (``time.sleep`` returns at
  once and moves ``time.time`` on), so ``course-ops``'s polling schedule runs in a moment.
- :func:`cli` runs a courseauto CLI in-process the way a workflow step does (event file,
  ``GITHUB_*`` env, ``GITHUB_OUTPUT``) and returns (exit code, outputs, step summary, stdout).
"""

from __future__ import annotations

import contextlib
import io
import json
import os
import sys
import tempfile
import threading
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable
from unittest import mock

from fakes import FakeGitHub

ORIGINAL_URL = "X-Courseauto-Original-Url"


class FakeNetwork:
    def __init__(self, github: FakeGitHub | None = None, claude: Callable[[dict, dict], tuple] | None = None):
        self.github = github or FakeGitHub()
        self.claude = claude
        self.files: dict[str, bytes] = {}          # attachment URL -> bytes
        self.claude_requests: list[tuple[dict, dict]] = []
        self.downloads: list[tuple[str, dict]] = []
        self.unexpected: list[str] = []

    def transport(self, method: str, url: str, headers: dict, body: bytes | None):
        u = urllib.parse.urlparse(url)
        if u.netloc == "api.github.com":
            return self.github.transport(method, url, headers, body)
        if u.netloc == "api.anthropic.com" and u.path == "/v1/messages":
            req = json.loads(body)
            self.claude_requests.append((req, dict(headers)))
            if not self.claude:
                self.unexpected.append(f"{method} {url} (no fake Claude)")
                return 599, {}, b'{"error": {"message": "no fake"}}'
            status, resp = self.claude(req, headers)
            return status, {}, json.dumps(resp).encode()
        self.downloads.append((url, dict(headers)))
        if method == "GET" and url in self.files:
            return 200, {}, self.files[url]
        if method == "GET" and u.netloc in ("github.com", "objects.githubusercontent.com",
                                            "private-user-images.githubusercontent.com"):
            return 404, {}, b"Not Found"
        self.unexpected.append(f"{method} {url}")
        return 599, {}, b"unexpected host in a test"


@contextlib.contextmanager
def offline(net: FakeNetwork):
    """Route courseauto's HTTP to ``net`` in this process; block every other urlopen."""
    def blocked(*a, **k):
        raise AssertionError(f"real network call attempted: {a[:1]}")
    import courseauto.gh as gh
    import courseauto.review as review
    with mock.patch.object(gh, "urllib_transport", net.transport), \
            mock.patch.object(review, "urllib_transport", net.transport), \
            mock.patch("urllib.request.urlopen", blocked):
        yield net


def cli(main: Callable, argv: list[str], *, event: dict | None = None, event_name: str = "pull_request",
        repo: str = "test-org/noa-robot", env: dict | None = None, tmp: str | os.PathLike | None = None):
    """Run ``main(argv)`` like a workflow step. Returns (exit code, outputs, summary, stdout+stderr)."""
    from courseauto.common import CourseError
    tmpdir = Path(tmp or tempfile.mkdtemp(prefix="cli-"))
    tmpdir.mkdir(parents=True, exist_ok=True)
    ev = tmpdir / "event.json"
    ev.write_text(json.dumps(event or {}), encoding="utf-8")
    out = tmpdir / "output"
    out.write_text("", encoding="utf-8")
    summ = tmpdir / "summary"
    summ.write_text("", encoding="utf-8")
    base = {"GITHUB_EVENT_PATH": str(ev), "GITHUB_EVENT_NAME": event_name, "GITHUB_REPOSITORY": repo,
            "GITHUB_OUTPUT": str(out), "GITHUB_STEP_SUMMARY": str(summ), "GITHUB_RUN_ID": "777",
            "GITHUB_TOKEN": "ghs_workflow_token"}
    base.update(env or {})
    drop = {k for k, v in base.items() if v is None} | {
        k for k in ("COURSE_BOT_TOKEN", "ANTHROPIC_API_KEY", "COURSE_REPO", "COURSE_DOCS_URL", "GITHUB_API_URL",
                    "MENTOR_PAGE_URL", "MENTOR_PRIVATE_REPO") if k not in base}
    base = {k: v for k, v in base.items() if v is not None}
    buf = io.StringIO()
    with mock.patch.dict(os.environ, base), contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
        for k in drop:
            os.environ.pop(k, None)
        try:
            code = main(argv) or 0
        except CourseError as e:
            print(f"error: {e}")
            code = 2
    from wfrun import _parse_env_file
    return code, _parse_env_file(out), summ.read_text(encoding="utf-8"), buf.getvalue()


# ---------------------------------------------------------------------- for subprocesses

class NetServer:
    """FakeNetwork over HTTP on 127.0.0.1 (for workflow steps that run in a subprocess)."""

    def __init__(self, net: FakeNetwork):
        self.net = net
        self.lock = threading.Lock()
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def _go(self):
                n = int(self.headers.get("Content-Length") or 0)
                body = self.rfile.read(n) if n else None
                url = self.headers.get(ORIGINAL_URL) or ""
                headers = {k: v for k, v in self.headers.items()
                           if k.lower() not in (ORIGINAL_URL.lower(), "host", "content-length", "connection",
                                                "accept-encoding")}
                # urllib title-cases header names; courseauto reads e.g. "Accept"/"Authorization"
                with outer.lock:
                    try:
                        status, _, data = outer.net.transport(self.command, url, headers, body)
                    except Exception as e:  # a bug in a fake: surface it, don't hang the client
                        outer.net.unexpected.append(f"fake crashed on {self.command} {url}: {e!r}")
                        status, data = 598, repr(e).encode()
                self.send_response(status)
                self.send_header("Content-Length", str(len(data or b"")))
                self.end_headers()
                if data:
                    self.wfile.write(data)

            do_GET = do_POST = do_PATCH = do_PUT = do_DELETE = _go

            def log_message(self, *a):
                pass

        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.httpd.shutdown()
        self.httpd.server_close()


SHIM = '''\
# Written by tests/localgh.py: routes courseauto's HTTP to the test's fake network server.
import os
_port = os.environ.get("COURSEAUTO_FAKE_NET")
if _port:
    import urllib.error
    import urllib.request
    _urlopen = urllib.request.urlopen

    def _transport(method, url, headers, body):
        h = dict(headers)
        h["%(hdr)s"] = url
        req = urllib.request.Request("http://127.0.0.1:" + _port + "/", data=body, method=method, headers=h)
        try:
            with _urlopen(req, timeout=60) as r:
                return r.status, dict(r.headers), r.read()
        except urllib.error.HTTPError as e:
            return e.code, dict(e.headers or {}), e.read()

    def _blocked(*a, **k):
        raise RuntimeError("real network blocked in tests: %%r" %% (a[:1],))

    urllib.request.urlopen = _blocked
    try:
        import courseauto.gh as _gh
        _gh.urllib_transport = _transport
        import courseauto.review as _rv
        _rv.urllib_transport = _transport
    except ImportError:
        pass

# WFRUN_FAKE_CLOCK=<epoch seconds>: time.time() starts there and time.sleep() only moves it on, so
# a polling loop (courseauto.ops) runs its whole schedule in a moment
_clock = os.environ.get("WFRUN_FAKE_CLOCK")
if _clock:
    import time as _time
    _now = [float(_clock)]
    _time.time = lambda: _now[0]

    def _sleep(seconds):
        _now[0] += max(0.0, float(seconds))
    _time.sleep = _sleep
''' % {"hdr": ORIGINAL_URL}


def write_shim(directory: str | os.PathLike) -> str:
    d = Path(directory)
    d.mkdir(parents=True, exist_ok=True)
    (d / "sitecustomize.py").write_text(SHIM, encoding="utf-8")
    return str(d)


# ---------------------------------------------------------------------- fake Claude

def claude_answer(answer: dict, stop_reason: str = "end_turn") -> Callable[[dict, dict], tuple]:
    def f(req, headers):
        return 200, {"id": "msg_fake", "type": "message", "role": "assistant", "model": req.get("model"),
                     "stop_reason": stop_reason,
                     "content": [{"type": "thinking", "thinking": "", "signature": "x"},
                                 {"type": "text", "text": json.dumps(answer)}],
                     "usage": {"input_tokens": 10, "output_tokens": 10}}
    return f


def claude_error(status: int, message: str) -> Callable[[dict, dict], tuple]:
    def f(req, headers):
        return status, {"type": "error", "error": {"type": "api_error", "message": message}}
    return f
