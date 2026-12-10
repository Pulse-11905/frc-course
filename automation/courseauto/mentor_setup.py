"""The mentor's one-time GitHub setup of the course repo (MENTOR-SETUP.md §3), in one command.

    cd automation
    python -m courseauto.mentor_setup --course-root .. [--org ORG] [--code CODE] [--dry-run]

1. **The course App.** With ``--code`` (what GitHub hands back after the App was created from
   ``automation/app-manifest.json`` on the course site's "Create the course App" page) it
   exchanges the code (``POST /app-manifests/{code}/conversions``, unauthenticated, single use,
   valid for an hour). Without one, it opens the same form from a page served on 127.0.0.1 and
   catches the code itself when GitHub redirects back. The App id, slug and private key are kept
   in ``--state-dir`` (default ``~/.pulse-course``, never inside the repo); the key file is
   deleted once it is stored as the environment secret (``--keep-key`` keeps it).
2. **Everything else, idempotently, with the mentor's own token** (``COURSE_ADMIN_TOKEN``, else
   ``gh auth token``; it needs ``repo``, ``workflow`` and ``admin:org``):
   - refuses to go on while the org still has the old org secrets ``COURSE_BOT_TOKEN`` or
     ``ANTHROPIC_API_KEY`` (every student repo could read them);
   - the ``course-ops`` environment, deployment branches: ``main`` only;
   - its secrets ``COURSE_APP_PRIVATE_KEY`` and ``ANTHROPIC_API_KEY`` (``gh secret set --env``:
     gh encrypts them; the Claude key comes from ``COURSE_ANTHROPIC_API_KEY``,
     ``--anthropic-key-file`` or a hidden prompt, never from your shell's own ANTHROPIC_API_KEY);
   - the repo variable ``COURSE_APP_ID``;
   - the tag ``courseRef`` (``v1``) on ``main`` when it doesn't exist (never moved);
   - rulesets ``course-repo-main`` (``main``: PR required, no force push or deletion) and
     ``course-repo-tags`` (``v*``: creation, update, deletion restricted), org admins bypass;
   - fork pull request workflows: approval required for all outside contributors;
   - ``roster.yml``: ``appSlug``/``appId`` (and ``org``, ``courseRepo``, ``mentor`` while they're
     still the placeholders), as a local git commit for you to review and push;
   - waits for the App's installation on the org (opens the install page for you).
   A second run changes nothing. ``--dry-run`` prints every call it would make (reads too) and
   writes nothing: no exchange, no secret, no file, no commit.
"""

from __future__ import annotations

import argparse
import hashlib
import html
import json
import os
import re
import secrets as pysecrets
import subprocess
import sys
import threading
import time
import urllib.parse
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable

from .common import CourseError, load_yaml_text, run_cli
from .gh import GitHub, GitHubError

MANIFEST = Path(__file__).resolve().parent.parent / "app-manifest.json"
ENVIRONMENT = "course-ops"
KEY_SECRET = "COURSE_APP_PRIVATE_KEY"
CLAUDE_SECRET = "ANTHROPIC_API_KEY"
APP_ID_VARIABLE = "COURSE_APP_ID"
FORBIDDEN_ORG_SECRETS = ("COURSE_BOT_TOKEN", "ANTHROPIC_API_KEY")
FORK_PR_POLICY = "all_external_contributors"
BRANCH_RULESET = "course-repo-main"
TAG_RULESET = "course-repo-tags"
DEFAULT_ORG = "Pulse-11905"
PLACEHOLDERS = {"org": "COURSE_ORG", "courseRepo": "COURSE_REPO", "mentor": "mentor-login"}
LOGIN = re.compile(r"^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$")
REPO_NAME = re.compile(r"^[A-Za-z0-9._-]{1,100}$")
ORG_ADMINS = {"actor_id": 1, "actor_type": "OrganizationAdmin", "bypass_mode": "always"}


# ---------------------------------------------------------------------- the manifest

def load_manifest(path: Path = MANIFEST) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def manifest_for(manifest: dict, redirect_url: str, homepage: str | None = None) -> dict:
    m = json.loads(json.dumps(manifest))
    m["redirect_url"] = redirect_url
    if homepage:
        m["url"] = homepage
        m.setdefault("hook_attributes", {})["url"] = homepage
    return m


def new_app_url(org: str, state: str) -> str:
    return (f"https://github.com/organizations/{urllib.parse.quote(org)}/settings/apps/new?"
            + urllib.parse.urlencode({"state": state}))


def install_url(slug: str) -> str:
    return f"https://github.com/apps/{slug}/installations/new"


def form_page(org: str, manifest: dict, state: str) -> str:
    return f"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>Create the course GitHub App</title></head>
<body style="font-family: system-ui, sans-serif; max-width: 42em; margin: 3em auto; line-height: 1.5">
<h1>Create the course GitHub App</h1>
<p>This sends the course App's settings (<code>automation/app-manifest.json</code>: five repository
permissions, no webhook) to GitHub for the organization <b>{html.escape(org)}</b>. GitHub shows
them; check the name and click <b>Create GitHub App</b> there. GitHub then sends you back here
and the setup goes on in your terminal.</p>
<form method="post" action="{html.escape(new_app_url(org, state))}">
<input type="hidden" name="manifest" value="{html.escape(json.dumps(manifest))}">
<button type="submit" style="font-size: 1.2em; padding: .5em 1.2em">Create the App on GitHub</button>
</form>
</body></html>
"""


class ManifestServer:
    """The manifest form on http://localhost:<port>/ and the redirect target /callback."""

    def __init__(self, org: str, manifest: dict, homepage: str | None = None, port: int = 0):
        self.state = pysecrets.token_urlsafe(16)
        self.code: str | None = None
        self.done = threading.Event()
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                u = urllib.parse.urlparse(self.path)
                q = dict(urllib.parse.parse_qsl(u.query))
                if u.path == "/":
                    self._send(200, form_page(org, outer.manifest, outer.state))
                elif u.path == "/callback":
                    if q.get("state") != outer.state or not q.get("code"):
                        self._send(400, "<p>This link doesn't belong to this setup run (state mismatch).</p>")
                        return
                    outer.code = q["code"]
                    self._send(200, "<h1>The App is created.</h1><p>Back to the terminal: the setup goes on "
                                    "there. You can close this tab.</p>")
                    outer.done.set()
                else:
                    self._send(404, "not found")

            def _send(self, status, body):
                data = body.encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *a):
                pass

        self.httpd = ThreadingHTTPServer(("127.0.0.1", port), Handler)
        self.port = self.httpd.server_address[1]
        self.url = f"http://localhost:{self.port}/"
        self.manifest = manifest_for(manifest, f"http://localhost:{self.port}/callback", homepage)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.httpd.shutdown()
        self.httpd.server_close()

    def wait(self, timeout: float) -> str | None:
        self.done.wait(timeout)
        return self.code


def manifest_flow(org: str, manifest: dict, *, homepage: str | None, open_browser: bool,
                  timeout: float = 1800) -> str:
    with ManifestServer(org, manifest, homepage) as srv:
        print(f"Open {srv.url} and click \"Create the App on GitHub\", then \"Create GitHub App\" on GitHub.")
        if open_browser:
            webbrowser.open(srv.url)
        code = srv.wait(timeout)
    if not code:
        raise CourseError("no answer from GitHub (the App wasn't created). Run the command again, or use the "
                          "course site's \"Create the course App\" page and pass --code")
    return code


# ---------------------------------------------------------------------- GitHub access

class NoNetwork:
    """A dry run without a token: every read finds nothing."""
    token = None

    def request(self, method, path, body=None, **kw):
        raise GitHubError(404, method, path, {"message": "dry run without a token: not read"})


class Ops:
    """Reads go to GitHub (printed in a dry run); writes are made, or only printed in a dry run."""

    def __init__(self, gh, dry: bool, secret_setter: Callable[[str, str, str, str], None]):
        self.gh = gh
        self.dry = dry
        self.secret_setter = secret_setter
        self.changes: list[str] = []

    def read(self, path: str, params: dict | None = None) -> Any:
        if self.dry:
            print(f"GET {path}" + (f"?{urllib.parse.urlencode(params)}" if params else ""))
        try:
            return self.gh.request("GET", path, params=params)
        except GitHubError as e:
            if e.status == 404:
                return None
            raise

    def write(self, method: str, path: str, body: Any, what: str) -> Any:
        self.changes.append(what)
        if self.dry:
            print(f"{method} {path}" + (f"  {json.dumps(body, ensure_ascii=False)}" if body is not None else ""))
            return {}
        print(f"  change: {what}")
        return self.gh.request(method, path, body)

    def set_secret(self, repo: str, env: str, name: str, value: str, what: str) -> None:
        self.changes.append(what)
        if self.dry:
            print(f"gh secret set {name} --env {env} --repo {repo}  (value: {what})")
            return
        print(f"  change: secret {name} ({what})")
        self.secret_setter(repo, env, name, value)

    def ok(self, what: str) -> None:
        print(f"  ok: {what}")


def gh_secret_setter(token: str | None) -> Callable[[str, str, str, str], None]:
    """``gh secret set NAME --env ENV --repo REPO`` with the value on stdin (gh encrypts it)."""
    def set_secret(repo, env, name, value):
        e = dict(os.environ)
        if token:
            e["GH_TOKEN"] = token
        try:
            r = subprocess.run(["gh", "secret", "set", name, "--env", env, "--repo", repo], input=value,
                               text=True, capture_output=True, env=e)
        except FileNotFoundError:
            raise CourseError("the GitHub CLI `gh` isn't installed (https://cli.github.com): it encrypts the secrets")
        if r.returncode:
            raise CourseError(f"gh secret set {name} failed: {(r.stderr or r.stdout).strip()}")
    return set_secret


def admin_token(required: bool) -> str | None:
    tok = os.environ.get("COURSE_ADMIN_TOKEN")
    if tok:
        return tok
    try:
        r = subprocess.run(["gh", "auth", "token"], capture_output=True, text=True)
        if r.returncode == 0 and r.stdout.strip():
            return r.stdout.strip()
    except FileNotFoundError:
        pass
    if required:
        raise CourseError("no token: run `gh auth login` (then `gh auth refresh -s workflow,admin:org`), "
                          "or set COURSE_ADMIN_TOKEN to your own admin token")
    return None


# ---------------------------------------------------------------------- local state (never in the repo)

class State:
    def __init__(self, directory: Path, org: str, dry: bool):
        self.dir = directory
        self.path = directory / f"{org.lower()}-course-app.json"
        self.dry = dry
        self.data: dict = json.loads(self.path.read_text(encoding="utf-8")) if self.path.exists() else {}

    def key_path(self, slug: str) -> Path:
        return self.dir / f"{slug}.private-key.pem"

    def save(self) -> None:
        if self.dry:
            return
        self.dir.mkdir(parents=True, exist_ok=True)
        self.path.write_text(json.dumps(self.data, indent=2) + "\n", encoding="utf-8")

    def save_key(self, slug: str, pem: str) -> Path:
        p = self.key_path(slug)
        if not self.dry:
            self.dir.mkdir(parents=True, exist_ok=True)
            fd = os.open(p, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(pem)
        return p


def fingerprint(value: str) -> str:
    return hashlib.sha256(value.strip().encode("utf-8")).hexdigest()


# ---------------------------------------------------------------------- the steps

def check_org_secrets(ops: Ops, org: str) -> None:
    r = None
    try:
        r = ops.read(f"/orgs/{org}/actions/secrets", {"per_page": 100})
    except GitHubError as e:
        if e.status == 403:
            raise CourseError("your token can't list the org's secrets: run `gh auth refresh -s admin:org` "
                              "(you must be an owner of the org)")
        raise
    if r is None:
        if not ops.dry:
            raise CourseError(f"can't read {org}'s secrets: is {org} an organization you own?")
        print("  (dry run without a token: org secrets not checked)")
        return
    found = sorted(s["name"] for s in r.get("secrets") or [] if s.get("name") in FORBIDDEN_ORG_SECRETS)
    if found:
        cmds = "; ".join(f"gh secret delete {n} --org {org}" for n in found)
        raise CourseError(
            f"the organization still has the secret(s) {', '.join(found)}: every student repo could read them. "
            f"Delete them first ({cmds}, or Org settings -> Secrets and variables -> Actions)"
            + (", and revoke the old bot token on GitHub" if "COURSE_BOT_TOKEN" in found else "")
            + ". Then run this again: nothing was changed.")
    ops.ok("no course secrets at org level")


def exchange_code(code: str, gh_api: str) -> dict:
    if not re.fullmatch(r"[A-Za-z0-9._-]{1,100}", code):
        raise CourseError("that doesn't look like a code from GitHub's redirect (?code=...)")
    try:
        return GitHub(None, gh_api).post(f"/app-manifests/{code}/conversions")
    except GitHubError as e:
        if e.status in (404, 422):
            raise CourseError("GitHub didn't accept the code: it works once and only for an hour. If the App was "
                              "created, generate a private key in its settings and run again with --private-key "
                              "FILE --app-id N --app-slug SLUG; otherwise create the App again") from e
        raise


def get_app(args, ops: Ops, state: State, manifest: dict, org: str, homepage: str) -> tuple[dict, str | None]:
    """(app {id, slug}, private key text or None)."""
    code = args.code
    if not code and not args.private_key and not state.data.get("app"):
        if ops.dry:
            print(f"(no App yet: the manifest flow would open a form posting to {new_app_url(org, '<state>')})")
            code = "<code>"
        else:
            code = manifest_flow(org, manifest, homepage=homepage, open_browser=not args.no_browser)
    if code:
        if ops.dry:
            ops.write("POST", f"/app-manifests/{code}/conversions", None, "exchange the manifest code")
            return {"id": state.data.get("app", {}).get("id", "<app id>"),
                    "slug": state.data.get("app", {}).get("slug", "<app-slug>")}, None
        conv = exchange_code(code, ops.gh.api)
        owner = ((conv.get("owner") or {}).get("login") or "")
        if owner.lower() != org.lower():
            raise CourseError(f"the App was created on {owner or 'another account'}, not on {org}: delete it in "
                              f"its settings and create it from the {org} form")
        app = {"id": int(conv["id"]), "slug": conv["slug"], "html_url": conv.get("html_url")}
        pem = conv["pem"]
        state.data["app"] = app
        key = state.save_key(app["slug"], pem)
        state.save()
        ops.changes.append("create the App")
        print(f"  change: created the App {app['slug']} (id {app['id']}); its private key is in {key} "
              "(outside the repo)")
        return app, pem
    if args.private_key:
        pem = Path(args.private_key).read_text(encoding="utf-8")
        if "PRIVATE KEY" not in pem:
            raise CourseError(f"{args.private_key} isn't a private key (.pem)")
        old = state.data.get("app") or {}
        app_id = args.app_id or old.get("id")
        slug = args.app_slug or old.get("slug")
        if not (app_id and slug):
            raise CourseError("with --private-key, also give --app-id and --app-slug (the App's settings page)")
        state.data["app"] = {"id": int(app_id), "slug": slug}
        state.save()
        return state.data["app"], pem
    app = state.data["app"]
    key = state.key_path(app["slug"])
    pem = key.read_text(encoding="utf-8") if key.exists() else None
    ops.ok(f"the App {app['slug']} (id {app['id']}), from {state.path}")
    return app, pem


def ensure_environment(ops: Ops, repo: str) -> None:
    env = ops.read(f"/repos/{repo}/environments/{ENVIRONMENT}")
    policy = (env or {}).get("deployment_branch_policy") or {}
    if not env or policy.get("protected_branches") is not False or policy.get("custom_branch_policies") is not True:
        ops.write("PUT", f"/repos/{repo}/environments/{ENVIRONMENT}",
                  {"deployment_branch_policy": {"protected_branches": False, "custom_branch_policies": True}},
                  f"environment {ENVIRONMENT}: deployment branches = selected")
    else:
        ops.ok(f"environment {ENVIRONMENT}")
    have = ops.read(f"/repos/{repo}/environments/{ENVIRONMENT}/deployment-branch-policies") if env else None
    policies = (have or {}).get("branch_policies") or []
    if any(p.get("name") == "main" and p.get("type", "branch") == "branch" for p in policies):
        ops.ok(f"{ENVIRONMENT}: branch main")
    else:
        ops.write("POST", f"/repos/{repo}/environments/{ENVIRONMENT}/deployment-branch-policies",
                  {"name": "main", "type": "branch"}, f"{ENVIRONMENT}: only branch main gets its secrets")
    extra = [p.get("name") for p in policies if not (p.get("name") == "main" and p.get("type", "branch") == "branch")]
    if extra:
        print(f"  WARNING: {ENVIRONMENT} also allows {', '.join(map(str, extra))}: remove them (repo Settings -> "
              f"Environments -> {ENVIRONMENT}) so only main gets the secrets")


def ensure_secrets(ops: Ops, state: State, repo: str, pem: str | None, claude_key: str | None) -> None:
    have = ops.read(f"/repos/{repo}/environments/{ENVIRONMENT}/secrets", {"per_page": 100})
    names = {s["name"] for s in (have or {}).get("secrets") or []}
    done = state.data.setdefault("secrets", {})
    for name, value, what in ((KEY_SECRET, pem, "the App's private key"),
                              (CLAUDE_SECRET, claude_key, "the Claude API key")):
        slot = f"{repo}:{name}"
        if value is None:
            if name in names:
                ops.ok(f"secret {name}")
            elif name == KEY_SECRET and not ops.dry:
                raise CourseError(f"{name} isn't set and there's no private key here: generate one in the App's "
                                  "settings and run again with --private-key FILE")
            elif name == KEY_SECRET:
                ops.set_secret(repo, ENVIRONMENT, name, "", f"{what}, from the manifest exchange")
            else:
                print(f"  skipped: secret {name} (no key given: the AI proof review stays off; set "
                      f"COURSE_ANTHROPIC_API_KEY or use --anthropic-key-file and run again)")
            continue
        if name in names and done.get(slot) == fingerprint(value):
            ops.ok(f"secret {name}")
            continue
        ops.set_secret(repo, ENVIRONMENT, name, value, what)
        if not ops.dry:
            done[slot] = fingerprint(value)
            state.save()


def ensure_variable(ops: Ops, repo: str, name: str, value: str) -> None:
    v = ops.read(f"/repos/{repo}/actions/variables/{name}")
    if v is None:
        ops.write("POST", f"/repos/{repo}/actions/variables", {"name": name, "value": value},
                  f"variable {name} = {value}")
    elif str(v.get("value")) != value:
        ops.write("PATCH", f"/repos/{repo}/actions/variables/{name}", {"name": name, "value": value},
                  f"variable {name}: {v.get('value')} -> {value}")
    else:
        ops.ok(f"variable {name} = {value}")


def ensure_tag(ops: Ops, repo: str, tag: str, branch: str = "main") -> None:
    if ops.read(f"/repos/{repo}/git/ref/tags/{tag}"):
        ops.ok(f"tag {tag} (left where it is)")
        return
    ref = ops.read(f"/repos/{repo}/git/ref/heads/{branch}")
    sha = ((ref or {}).get("object") or {}).get("sha")
    if not sha:
        if not ops.dry:
            raise CourseError(f"{repo} has no {branch} branch: push the course to it first (MENTOR-SETUP.md §5.1)")
        sha = f"<{branch} sha>"
    ops.write("POST", f"/repos/{repo}/git/refs", {"ref": f"refs/tags/{tag}", "sha": sha}, f"tag {tag} on {branch}")


def branch_ruleset() -> dict:
    return {
        "name": BRANCH_RULESET, "target": "branch", "enforcement": "active",
        "conditions": {"ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []}},
        "rules": [
            {"type": "deletion"},
            {"type": "non_fast_forward"},
            {"type": "pull_request", "parameters": {
                "required_approving_review_count": 0, "dismiss_stale_reviews_on_push": False,
                "require_code_owner_review": False, "require_last_push_approval": False,
                "required_review_thread_resolution": False}},
        ],
        "bypass_actors": [dict(ORG_ADMINS)],
    }


def tag_ruleset() -> dict:
    return {
        "name": TAG_RULESET, "target": "tag", "enforcement": "active",
        "conditions": {"ref_name": {"include": ["refs/tags/v*"], "exclude": []}},
        "rules": [{"type": "creation"}, {"type": "update"}, {"type": "deletion"}],
        "bypass_actors": [dict(ORG_ADMINS)],
    }


def covers(actual: Any, want: Any) -> bool:
    """``actual`` (what GitHub returns, with its extra defaults) has everything in ``want``."""
    if isinstance(want, dict):
        return isinstance(actual, dict) and all(covers(actual.get(k), v) for k, v in want.items())
    if isinstance(want, list):
        return (isinstance(actual, list) and len(actual) == len(want)
                and all(any(covers(a, w) for a in actual) for w in want))
    return actual == want


def _actors(lst) -> set:
    # GitHub may report the OrganizationAdmin actor without its id
    return {(a.get("actor_type"), None if a.get("actor_type") == "OrganizationAdmin" else a.get("actor_id"),
             a.get("bypass_mode")) for a in lst or []}


def ruleset_matches(actual: dict, want: dict) -> bool:
    w = {k: v for k, v in want.items() if k != "bypass_actors"}
    return covers(actual, w) and _actors(actual.get("bypass_actors")) == _actors(want["bypass_actors"])


def ensure_rulesets(ops: Ops, repo: str) -> None:
    existing = ops.read(f"/repos/{repo}/rulesets", {"includes_parents": "false", "per_page": 100}) or []
    for want in (branch_ruleset(), tag_ruleset()):
        found = next((r for r in existing if r.get("name") == want["name"]), None)
        if not found:
            ops.write("POST", f"/repos/{repo}/rulesets", want, f"ruleset {want['name']}")
            continue
        full = ops.read(f"/repos/{repo}/rulesets/{found['id']}") or {}
        if ruleset_matches(full, want):
            ops.ok(f"ruleset {want['name']}")
        else:
            ops.write("PUT", f"/repos/{repo}/rulesets/{found['id']}", want, f"ruleset {want['name']} (updated)")


def ensure_fork_approval(ops: Ops, repo: str) -> None:
    path = f"/repos/{repo}/actions/permissions/fork-pr-contributor-approval"
    cur = ops.read(path)
    if (cur or {}).get("approval_policy") == FORK_PR_POLICY:
        ops.ok("fork PR workflows need approval for all outside contributors")
    else:
        ops.write("PUT", path, {"approval_policy": FORK_PR_POLICY},
                  "fork PR workflows: require approval for all outside contributors")


def check_installation(ops: Ops, org: str, app: dict, manifest: dict, *, wait: float, open_browser: bool,
                       interval: float = 5.0) -> bool:
    url = install_url(app["slug"])
    if ops.dry:
        ops.read(f"/orgs/{org}/installations", {"per_page": 100})
        print(f"(then: install the App on {org} at {url}, All repositories)")
        return True
    opened = False
    deadline = time.monotonic() + wait
    while True:
        r = ops.read(f"/orgs/{org}/installations", {"per_page": 100}) or {}
        inst = next((i for i in r.get("installations") or [] if i.get("app_id") == app["id"]), None)
        if inst:
            break
        if not opened:
            print(f"  -> install the App on {org}: {url}  (choose All repositories). Waiting for it...")
            if open_browser:
                webbrowser.open(url)
            opened = True
        if time.monotonic() >= deadline:
            print(f"  NOT DONE: the App isn't installed on {org} yet. Install it at {url} (All repositories); "
                  "running this command again then checks it (everything else is done).")
            return False
        time.sleep(interval)
    if inst.get("repository_selection") != "all":
        print("  note: the App is installed on selected repositories only: add every new student repo to it "
              "(MENTOR-SETUP.md §3.3), or switch the installation to All repositories")
    want = manifest["default_permissions"]
    got = inst.get("permissions") or {}
    if got and got != want:
        print(f"  WARNING: the installation's permissions {got} differ from the manifest's {want}: "
              "accept the App's permission update in the org's installed Apps")
    ops.ok(f"the App is installed on {org}")
    return True


# ---------------------------------------------------------------------- roster.yml

def roster_with_app(text: str, *, slug: str, app_id: int, org: str, course_repo: str, mentor: str | None) -> str:
    data = load_yaml_text(text) or {}
    new = text
    wanted = {"appSlug": slug, "appId": str(app_id)}
    for key, placeholder in PLACEHOLDERS.items():
        value = {"org": org, "courseRepo": course_repo, "mentor": mentor}[key]
        if value and str(data.get(key)) == placeholder:
            wanted[key] = value
    for key, value in wanted.items():
        new, n = re.subn(rf"^{key}:[^\n]*$", f"{key}: {value}", new, count=1, flags=re.M)
        if not n:
            raise CourseError(f"roster.yml has no top-level '{key}:' line")
    check = load_yaml_text(new) or {}
    if str(check.get("appSlug")) != slug or int(check.get("appId") or 0) != int(app_id):
        raise CourseError("couldn't write appSlug/appId into roster.yml cleanly")
    return new


def git(root: Path, *args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["git", "-C", str(root), *args], capture_output=True, text=True)


def ensure_roster(ops: Ops, root: Path, *, slug: str, app_id, org: str, course_repo: str, mentor: str | None) -> bool:
    """Writes roster.yml and commits it locally; True when there's a new commit to push."""
    path = root / "roster.yml"
    text = path.read_text(encoding="utf-8")
    if ops.dry and not str(app_id).isdigit():
        print(f"roster.yml: appSlug: {slug}, appId: {app_id} (a local commit to review and push)")
        ops.changes.append("roster.yml")
        return False
    new = roster_with_app(text, slug=slug, app_id=int(app_id), org=org, course_repo=course_repo, mentor=mentor)
    if new == text:
        ops.ok("roster.yml has the App")
        return False
    old = load_yaml_text(text) or {}
    if old.get("appId") and int(old["appId"]) != int(app_id):
        print(f"  note: roster.yml had another App (id {old['appId']}); it now names {slug} (id {app_id})")
    diff = [f"  {l}" for l in new.splitlines() if l not in text.splitlines()]
    ops.changes.append("roster.yml")
    if ops.dry:
        print("roster.yml would get (a local commit to review and push):\n" + "\n".join(diff))
        return False
    dirty = git(root, "status", "--porcelain", "--", "roster.yml")
    path.write_text(new, encoding="utf-8")
    print("  change: roster.yml:\n" + "\n".join(diff))
    if dirty.returncode or dirty.stdout.strip():
        print("  note: roster.yml had uncommitted changes (or this isn't a git checkout): written, not committed")
        return False
    r = git(root, "commit", "-q", "-m", f"Name the course App {slug} in roster.yml", "--", "roster.yml")
    if r.returncode:
        print(f"  note: couldn't commit roster.yml ({(r.stderr or r.stdout).strip()}): commit it yourself")
        return False
    return True


# ---------------------------------------------------------------------- where

def parse_remote(url: str) -> tuple[str, str] | None:
    m = re.search(r"github\.com[:/]([^/]+)/([^/]+?)(?:\.git)?/?$", url or "")
    return (m.group(1), m.group(2)) if m else None


def resolve_target(args, roster: dict, root: Path) -> tuple[str, str]:
    r_org = roster.get("org") if roster.get("org") != PLACEHOLDERS["org"] else None
    r_repo = roster.get("courseRepo") if roster.get("courseRepo") != PLACEHOLDERS["courseRepo"] else None
    remote = parse_remote(git(root, "remote", "get-url", "origin").stdout.strip())
    org = args.org or r_org or (remote[0] if remote else None)
    repo = args.repo or r_repo or (remote[1] if remote else None)
    if not org or not repo:
        raise CourseError("which course repo? Pass --org ORG --repo NAME (or set org/courseRepo in roster.yml)")
    if r_org and r_org.lower() != org.lower():
        raise CourseError(f"roster.yml says org: {r_org}, but you asked for {org}")
    if r_repo and r_repo != repo:
        raise CourseError(f"roster.yml says courseRepo: {r_repo}, but you asked for {repo}")
    if not LOGIN.match(org) or not REPO_NAME.match(repo):
        raise CourseError(f"{org}/{repo} isn't a GitHub repo name")
    return org, repo


def read_claude_key(args, ops: Ops, interactive: bool) -> str | None:
    if args.anthropic_key_file:
        return Path(args.anthropic_key_file).read_text(encoding="utf-8").strip() or None
    if os.environ.get("COURSE_ANTHROPIC_API_KEY"):
        return os.environ["COURSE_ANTHROPIC_API_KEY"].strip()
    if interactive and not ops.dry and not args.skip_claude_key:
        import getpass
        v = getpass.getpass("Claude API key for the course (made for it, with a monthly spend cap; "
                            "Enter to keep the current one or skip): ").strip()
        return v or None
    return None


# ---------------------------------------------------------------------- main

def run(args, *, secret_setter=None, interactive: bool | None = None) -> int:
    root = Path(args.course_root).resolve()
    roster_text = (root / "roster.yml").read_text(encoding="utf-8")
    roster = load_yaml_text(roster_text) or {}
    org, course_repo = resolve_target(args, roster, root)
    repo = f"{org}/{course_repo}"
    state_dir = Path(args.state_dir).expanduser().resolve()
    if state_dir == root or root in state_dir.parents:
        raise CourseError(f"--state-dir {state_dir} is inside the course repo: the private key must stay out of it")
    manifest = load_manifest()
    homepage = args.homepage or f"https://{org.lower()}.github.io/{course_repo}/"
    dry = args.dry_run
    token = admin_token(required=not dry)
    gh = GitHub(token) if token else NoNetwork()
    ops = Ops(gh, dry, secret_setter or gh_secret_setter(token))
    state = State(state_dir, org, dry)
    interactive = sys.stdin.isatty() if interactive is None else interactive
    print(f"Course repo {repo}" + ("  (dry run: nothing is changed)" if dry else ""))

    me = ops.read("/user") or {}
    check_org_secrets(ops, org)
    info = ops.read(f"/repos/{repo}")
    if info is None and not dry:
        raise CourseError(f"{repo} doesn't exist (or your token can't see it): push the course first "
                          "(MENTOR-SETUP.md §5.1)")
    if info and not (info.get("permissions") or {}).get("admin", True):
        raise CourseError(f"your token isn't an admin of {repo}")

    app, pem = get_app(args, ops, state, manifest, org, homepage)
    claude_key = read_claude_key(args, ops, interactive)

    ensure_environment(ops, repo)
    ensure_secrets(ops, state, repo, pem, claude_key)
    if pem and not dry and not args.keep_key and state.key_path(app["slug"]).exists():
        state.key_path(app["slug"]).unlink()
        print(f"  deleted the local private key {state.key_path(app['slug'])} (it's in {KEY_SECRET} now; "
              "--keep-key keeps it)")
    ensure_variable(ops, repo, APP_ID_VARIABLE, str(app["id"]))
    ensure_tag(ops, repo, str(roster.get("courseRef") or "v1"))
    ensure_rulesets(ops, repo)
    ensure_fork_approval(ops, repo)
    committed = ensure_roster(ops, root, slug=app["slug"], app_id=app["id"], org=org, course_repo=course_repo,
                              mentor=me.get("login"))
    installed = check_installation(ops, org, app, manifest, wait=args.wait, open_browser=not args.no_browser)

    print()
    if dry:
        print(f"dry run: {len(ops.changes)} change(s) would be made; nothing was changed")
        return 0
    print("nothing to change: everything was already set up" if not ops.changes else
          f"done: {len(ops.changes)} change(s)")
    if committed:
        print("roster.yml is committed locally: review it (`git show`) and push it (`git push`).")
    if not installed:
        return 1
    print(f"Next: Actions -> course-ops -> Run workflow (minutes 0) in {repo}, and check it ends green.")
    return 0


def main(argv: list[str] | None = None, *, secret_setter=None, interactive: bool | None = None) -> int:
    ap = argparse.ArgumentParser(prog="courseauto.mentor_setup",
                                 description="The course App and the course repo's one-time GitHub setup.")
    ap.add_argument("--course-root", default=".", help="the course repo checkout (has roster.yml)")
    ap.add_argument("--org", help="the course organization (default: roster.yml, else the git remote)")
    ap.add_argument("--repo", help="the course repo's name (default: roster.yml, else the git remote)")
    ap.add_argument("--code", help="the code from GitHub's redirect after creating the App from the manifest")
    ap.add_argument("--private-key", help="fallback: an App private key (.pem) you generated yourself")
    ap.add_argument("--app-id", type=int, help="with --private-key: the App's id")
    ap.add_argument("--app-slug", help="with --private-key: the App's slug")
    ap.add_argument("--anthropic-key-file", help="a file holding the course's Claude API key")
    ap.add_argument("--skip-claude-key", action="store_true", help="don't ask for the Claude API key")
    ap.add_argument("--state-dir", default=str(Path.home() / ".pulse-course"),
                    help="where the App id and (until stored) its private key are kept; never inside the repo")
    ap.add_argument("--homepage", help="the App's homepage (default: the course's Pages address)")
    ap.add_argument("--keep-key", action="store_true", help="keep the local private key file after storing it")
    ap.add_argument("--wait", type=float, default=600, help="seconds to wait for the App's installation")
    ap.add_argument("--no-browser", action="store_true", help="print the links instead of opening them")
    ap.add_argument("--dry-run", action="store_true", help="print every call; change nothing")
    args = ap.parse_args(argv)
    return run(args, secret_setter=secret_setter, interactive=interactive)


if __name__ == "__main__":
    run_cli(main)
