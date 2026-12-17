"""A tiny GitHub REST client on ``urllib`` plus the helpers the workflows share.

Tests inject a fake ``transport`` (see tests/fakes.py); nothing here talks to the network
unless a real token-backed client is used from a workflow.
"""

from __future__ import annotations

import base64
import hashlib
import json
import os
import time
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Callable, Iterable, Optional

from .common import CourseError

API = "https://api.github.com"

# transport(method, url, headers, body_bytes) -> (status, headers_dict, body_bytes)
Transport = Callable[[str, str, dict, Optional[bytes]], tuple]


class GitHubError(CourseError):
    def __init__(self, status: int, method: str, path: str, body: Any):
        self.status = status
        self.body = body
        msg = body.get("message") if isinstance(body, dict) else str(body)[:300]
        super().__init__(f"GitHub {method} {path} -> {status}: {msg}")


MAX_RESPONSE_BYTES = 600_000_000


class _NoCrossHostAuth(urllib.request.HTTPRedirectHandler):
    """urllib copies every header (Authorization included) onto a redirect. Attachment and image
    URLs redirect to other hosts (signed storage URLs), so drop credentials when the host
    changes, and never follow a redirect off https."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        new = super().redirect_request(req, fp, code, msg, headers, newurl)
        if new is None:
            return None
        old_host = urllib.parse.urlparse(req.full_url).hostname
        u = urllib.parse.urlparse(new.full_url)
        if u.scheme != "https" and urllib.parse.urlparse(req.full_url).scheme == "https":
            return None          # don't follow: the 3xx surfaces as an HTTPError
        if u.hostname != old_host:
            for k in list(new.headers):
                if k.lower() in ("authorization", "x-api-key"):
                    del new.headers[k]
            for k in list(new.unredirected_hdrs):
                if k.lower() in ("authorization", "x-api-key"):
                    del new.unredirected_hdrs[k]
        return new


_opener = urllib.request.build_opener(_NoCrossHostAuth)


def urllib_transport(method: str, url: str, headers: dict, body: Optional[bytes],
                     max_bytes: int = MAX_RESPONSE_BYTES):
    req = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with _opener.open(req, timeout=60) as r:
            data = r.read(max_bytes + 1)
            return r.status, dict(r.headers), data
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers or {}), e.read()


class GitHub:
    """Minimal REST client. ``token`` may be None (anonymous, public reads only)."""

    def __init__(self, token: str | None = None, api: str = API, transport: Transport | None = None,
                 comment_author: str | None = None):
        self.token = token
        self.api = api.rstrip("/")
        self.transport = transport or urllib_transport
        self.calls: list[tuple[str, str]] = []
        # Set on the course's privileged side (the App's login): course comments are found only
        # among the comments that login wrote. Students can post a comment carrying a course
        # marker (e.g. a forged checklist state); it must never be read or edited as ours.
        self.comment_author = comment_author

    @classmethod
    def from_env(cls, *names: str) -> "GitHub":
        """First non-empty env var of ``names`` (default: COURSE_APP_TOKEN, GITHUB_TOKEN).
        ``COURSE_APP_LOGIN`` (when set) limits course comments to that author."""
        names = names or ("COURSE_APP_TOKEN", "GITHUB_TOKEN")
        author = os.environ.get("COURSE_APP_LOGIN") or None
        for n in names:
            if os.environ.get(n):
                return cls(os.environ[n], os.environ.get("GITHUB_API_URL", API), comment_author=author)
        return cls(None, os.environ.get("GITHUB_API_URL", API), comment_author=author)

    # ---------------------------------------------------------- core
    def request(self, method: str, path: str, body: Any = None, *, params: dict | None = None,
                accept: str = "application/vnd.github+json", raw: bool = False,
                ok: Iterable[int] = ()) -> Any:
        url = path if path.startswith("http") else self.api + path
        if params:
            url += ("&" if "?" in url else "?") + urllib.parse.urlencode(params)
        headers = {
            "Accept": accept,
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "courseauto",
        }
        if self.token:
            headers["Authorization"] = f"Bearer {self.token}"
        data = None
        if body is not None:
            data = json.dumps(body).encode("utf-8")
            headers["Content-Type"] = "application/json"
        self.calls.append((method, path))
        for attempt in range(3):
            status, rheaders, rbody = self.transport(method, url, headers, data)
            if status in (502, 503, 504) and attempt < 2:
                time.sleep(2 * (attempt + 1))
                continue
            break
        if raw:
            if status >= 400 and status not in ok:
                raise GitHubError(status, method, path, rbody[:300])
            return rbody
        parsed: Any = None
        if rbody:
            try:
                parsed = json.loads(rbody.decode("utf-8"))
            except (ValueError, UnicodeDecodeError):
                parsed = rbody.decode("utf-8", "replace")
        if status >= 400 and status not in ok:
            raise GitHubError(status, method, path, parsed)
        return parsed

    def get(self, path, **kw):
        return self.request("GET", path, **kw)

    def post(self, path, body=None, **kw):
        return self.request("POST", path, body if body is not None else {}, **kw)

    def patch(self, path, body, **kw):
        return self.request("PATCH", path, body, **kw)

    def put(self, path, body=None, **kw):
        return self.request("PUT", path, body if body is not None else {}, **kw)

    def delete(self, path, **kw):
        return self.request("DELETE", path, **kw)

    def paginate(self, path: str, params: dict | None = None, limit: int = 1000) -> list:
        params = dict(params or {})
        params.setdefault("per_page", 100)
        out: list = []
        page = 1
        while len(out) < limit:
            params["page"] = page
            items = self.get(path, params=params)
            if isinstance(items, dict):  # e.g. search results
                items = items.get("items") or items.get("workflow_runs") or []
            if not items:
                break
            out.extend(items)
            if len(items) < params["per_page"]:
                break
            page += 1
        return out[:limit]

    # ---------------------------------------------------------- comments / labels
    def is_ours(self, c: dict) -> bool:
        """A comment the course wrote (any author when ``comment_author`` isn't set)."""
        if not self.comment_author:
            return True
        return ((c.get("user") or {}).get("login") or "").lower() == self.comment_author.lower()

    def find_comment(self, repo: str, number: int, marker: str) -> dict | None:
        for c in self.paginate(f"/repos/{repo}/issues/{number}/comments"):
            if marker in (c.get("body") or "") and self.is_ours(c):
                return c
        return None

    def find_comments(self, repo: str, number: int, marker: str) -> list[dict]:
        return [c for c in self.paginate(f"/repos/{repo}/issues/{number}/comments")
                if marker in (c.get("body") or "") and self.is_ours(c)]

    def upsert_comment(self, repo: str, number: int, marker: str, body: str,
                       existing: dict | None = None) -> dict:
        existing = existing or self.find_comment(repo, number, marker)
        if existing:
            return self.patch(f"/repos/{repo}/issues/comments/{existing['id']}", {"body": body})
        return self.post(f"/repos/{repo}/issues/{number}/comments", {"body": body})

    def comment(self, repo: str, number: int, body: str) -> dict:
        return self.post(f"/repos/{repo}/issues/{number}/comments", {"body": body})

    def add_labels(self, repo: str, number: int, labels: list[str]) -> Any:
        return self.post(f"/repos/{repo}/issues/{number}/labels", {"labels": labels})

    def ensure_label(self, repo: str, name: str, color: str = "ededed", description: str = "") -> None:
        self.request("POST", f"/repos/{repo}/labels",
                     {"name": name, "color": color, "description": description}, ok=(422,))

    # ---------------------------------------------------------- git data
    def get_ref_sha(self, repo: str, branch: str) -> str | None:
        r = self.request("GET", f"/repos/{repo}/git/ref/heads/{branch}", ok=(404, 409))
        if not isinstance(r, dict) or "object" not in r:
            return None
        return r["object"]["sha"]

    def commit_files(self, repo: str, branch: str, files: dict[str, bytes | None], message: str,
                     *, orphan_if_missing: bool = False, skip_if_unchanged: bool = True,
                     author: dict | None = None, modes: dict[str, str] | None = None) -> str | None:
        """Commit ``files`` (path -> bytes, or None to delete) onto ``branch`` via the Git Data API.

        A file keeps its current git mode (e.g. ``100755`` for ``gradlew``); ``modes`` sets it.

        - branch missing and ``orphan_if_missing``: creates it as an orphan (no parents);
        - ``skip_if_unchanged``: compares git blob shas with the current tree and returns None
          when nothing would change (this is what makes ``materials`` idempotent).
        Returns the new commit sha, or None when nothing was committed.
        """
        for attempt in range(2):
            head = self.get_ref_sha(repo, branch)
            if head is None and not orphan_if_missing:
                raise CourseError(f"branch {branch} not found in {repo}")
            base_tree = None
            current: dict[str, str] = {}
            current_modes: dict[str, str] = {}
            if head:
                commit = self.get(f"/repos/{repo}/git/commits/{head}")
                base_tree = commit["tree"]["sha"]
                if skip_if_unchanged or modes is not None:
                    tree = self.get(f"/repos/{repo}/git/trees/{base_tree}", params={"recursive": "1"})
                    blobs = [t for t in tree.get("tree", []) if t.get("type") == "blob"]
                    current = {t["path"]: t["sha"] for t in blobs} if skip_if_unchanged else {}
                    current_modes = {t["path"]: t.get("mode") or "100644" for t in blobs}
            entries = []
            for path, content in sorted(files.items()):
                path = path.replace("\\", "/").lstrip("/")
                if content is None:
                    if path in current or not skip_if_unchanged:
                        entries.append({"path": path, "mode": "100644", "type": "blob", "sha": None})
                    continue
                if skip_if_unchanged and current.get(path) == git_blob_sha(content):
                    continue
                blob = self.post(f"/repos/{repo}/git/blobs", {
                    "content": base64.b64encode(content).decode("ascii"), "encoding": "base64"})
                mode = (modes or {}).get(path) or current_modes.get(path) or "100644"
                entries.append({"path": path, "mode": mode, "type": "blob", "sha": blob["sha"]})
            if not entries:
                return None
            tree_body: dict = {"tree": entries}
            if base_tree:
                tree_body["base_tree"] = base_tree
            new_tree = self.post(f"/repos/{repo}/git/trees", tree_body)
            commit_body: dict = {"message": message, "tree": new_tree["sha"], "parents": [head] if head else []}
            if author:
                commit_body["author"] = author
            new_commit = self.post(f"/repos/{repo}/git/commits", commit_body)
            sha = new_commit["sha"]
            if head is None:
                r = self.request("POST", f"/repos/{repo}/git/refs",
                                 {"ref": f"refs/heads/{branch}", "sha": sha}, ok=(422,))
            else:
                r = self.request("PATCH", f"/repos/{repo}/git/refs/heads/{branch}",
                                 {"sha": sha, "force": False}, ok=(422,))
            if isinstance(r, dict) and r.get("object"):
                return sha
            # 422: someone moved the branch underneath us; retry once from the new head.
            if attempt == 1:
                raise CourseError(f"could not update {branch} in {repo} (concurrent update)")
        return None

    def get_file(self, repo: str, path: str, ref: str | None = None) -> bytes | None:
        params = {"ref": ref} if ref else None
        r = self.request("GET", f"/repos/{repo}/contents/{path}", params=params, ok=(404,))
        if not isinstance(r, dict) or "content" not in r:
            return None
        return base64.b64decode(r["content"])


def git_blob_sha(content: bytes) -> str:
    h = hashlib.sha1()
    h.update(b"blob " + str(len(content)).encode() + b"\0")
    h.update(content)
    return h.hexdigest()


# Hosts that may receive the workflow's GITHUB_TOKEN when downloading (attachments, images).
TOKEN_HOSTS = ("github.com", "api.github.com")
# Hosts courseauto downloads student-supplied files from at all (issue/PR attachments).
ATTACHMENT_HOSTS = ("github.com", "objects.githubusercontent.com", "private-user-images.githubusercontent.com",
                    "user-images.githubusercontent.com", "raw.githubusercontent.com")


def is_attachment_url(url: str) -> bool:
    """An https URL on a GitHub attachment host. Student-written URLs (proof images, robot-run
    logs) are fetched only from these, so a PR body can't make the runner fetch other hosts."""
    u = urllib.parse.urlparse(url or "")
    return u.scheme == "https" and (u.hostname or "") in ATTACHMENT_HOSTS and not u.username and not u.port


def download(url: str, token: str | None = None, max_bytes: int = 50_000_000,
             transport: Transport | None = None) -> bytes:
    """Download a URL (issue attachments, images). Tries anonymously first, then with the token,
    but only on a GitHub host (TOKEN_HOSTS): the token never goes to a URL a student wrote that
    points anywhere else. Redirects to other hosts drop the token (see urllib_transport)."""
    transport = transport or urllib_transport
    if urllib.parse.urlparse(url or "").scheme != "https":
        raise CourseError(f"not an https URL: {url}")
    if (urllib.parse.urlparse(url).hostname or "") not in TOKEN_HOSTS:
        token = None
    last = None
    for tok in (None, token) if token else (None,):
        headers = {"User-Agent": "courseauto", "Accept": "*/*"}
        if tok:
            headers["Authorization"] = f"Bearer {tok}"
        status, _, body = transport("GET", url, headers, None)
        if status < 400:
            if len(body) > max_bytes:
                raise CourseError(f"file too large ({len(body)} bytes): {url}")
            return body
        last = status
    raise CourseError(f"download failed ({last}): {url}")
