"""courseauto.mentor_setup against a fake GitHub: the dry run, a full run and a second run that
changes nothing, the refusal while old org secrets exist, the local manifest page, and the
manifest kept in step with the course site's page and course-ops.yml."""

import functools
import json
import re
import shutil
import subprocess
import tempfile
import threading
import unittest
import unittest.mock
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from helpers import REAL_COURSE, placeholder_roster_text

from courseauto import mentor_setup as ms
from courseauto.common import load_yaml_text
from fakes import FakeGitHub
from localgh import FakeNetwork, cli, offline

ORG = "pulse-test"
REPO = f"{ORG}/frc-course"
PEM = "-----BEGIN RSA PRIVATE KEY-----\nMIIfake\n-----END RSA PRIVATE KEY-----\n"
MENTOR_TOKEN = "ghp_mentor_admin"


class SetupGitHub(FakeGitHub):
    """FakeGitHub plus the org/repo settings endpoints mentor_setup uses."""

    def __init__(self):
        super().__init__()
        self.user = "lavi-mentor"
        self.org_secrets: list[str] = []
        self.installations: list[dict] = []
        self.conversions: dict[str, dict] = {}       # manifest code -> what the exchange returns
        self.install_on_create = True                # the mentor clicks "Install" right away
        self.environments: dict[tuple, dict] = {}
        self.branch_policies: dict[tuple, list] = {}
        self.env_secrets: dict[tuple, dict[str, str]] = {}
        self.variables: dict[str, dict[str, str]] = {}
        self.tags: dict[tuple, str] = {}
        self.repo_rulesets: dict[str, list[dict]] = {}
        self.fork_policy: dict[str, str] = {}

    def add_manifest_code(self, code, app_id=987654, slug="pulse-test-course", owner=ORG):
        self.conversions[code] = {"id": app_id, "slug": slug, "owner": {"login": owner}, "pem": PEM,
                                  "html_url": f"https://github.com/apps/{slug}", "client_secret": "cs",
                                  "webhook_secret": None}

    def writes(self):
        return [(m, p) for m, p, _ in self.log if m != "GET"]

    def route(self, method, path, q, data, headers):
        if path == "/user":
            return 200, {"login": self.user}
        m = re.match(r"^/app-manifests/([^/]+)/conversions$", path)
        if m and method == "POST":
            conv = self.conversions.pop(m.group(1), None)
            if not conv:
                return 404, {"message": "Not Found"}
            if self.install_on_create:
                self.installations.append({"id": 1, "app_id": conv["id"], "app_slug": conv["slug"],
                                           "repository_selection": "all",
                                           "permissions": dict(ms.load_manifest()["default_permissions"])})
            return 201, conv
        m = re.match(r"^/orgs/([^/]+)/(actions/secrets|installations)$", path)
        if m and method == "GET":
            if m.group(2) == "installations":
                return 200, {"total_count": len(self.installations), "installations": self.installations}
            return 200, {"total_count": len(self.org_secrets), "secrets": [{"name": n} for n in self.org_secrets]}
        m = re.match(r"^/repos/([^/]+/[^/]+)(/.*)?$", path)
        if not m:
            return super().route(method, path, q, data, headers)
        repo, rest = m.group(1), m.group(2) or ""
        mm = re.match(r"^/environments/([^/]+)(/.*)?$", rest)
        if mm:
            env, sub = (repo, mm.group(1)), mm.group(2) or ""
            if sub == "" and method == "GET":
                return (200, self.environments[env]) if env in self.environments else (404, {"message": "Not Found"})
            if sub == "" and method == "PUT":
                self.environments[env] = {"name": env[1], **data}
                return 200, self.environments[env]
            if env not in self.environments:
                return 404, {"message": "Not Found"}
            if sub == "/deployment-branch-policies":
                lst = self.branch_policies.setdefault(env, [])
                if method == "POST":
                    lst.append(dict(data, id=len(lst) + 1))
                    return 200, lst[-1]
                return 200, {"total_count": len(lst), "branch_policies": lst}
            if sub == "/secrets" and method == "GET":
                names = self.env_secrets.get(env, {})
                return 200, {"total_count": len(names), "secrets": [{"name": n} for n in names]}
        mm = re.match(r"^/actions/variables(?:/([^/]+))?$", rest)
        if mm:
            vs = self.variables.setdefault(repo, {})
            if method == "GET":
                n = mm.group(1)
                return (200, {"name": n, "value": vs[n]}) if n in vs else (404, {"message": "Not Found"})
            if method == "POST":
                if data["name"] in vs:
                    return 409, {"message": "Already exists"}
                vs[data["name"]] = data["value"]
                return 201, {}
            if method == "PATCH":
                vs[mm.group(1)] = data["value"]
                return 204, None
        mm = re.match(r"^/git/ref/tags/(.+)$", rest)
        if mm and method == "GET":
            sha = self.tags.get((repo, mm.group(1)))
            return (200, {"ref": f"refs/tags/{mm.group(1)}", "object": {"sha": sha}}) if sha else (404, {"message": "Not Found"})
        if rest == "/git/refs" and method == "POST" and data["ref"].startswith("refs/tags/"):
            t = data["ref"][len("refs/tags/"):]
            if (repo, t) in self.tags:
                return 422, {"message": "Reference already exists"}
            self.tags[(repo, t)] = data["sha"]
            return 201, {"ref": data["ref"], "object": {"sha": data["sha"]}}
        mm = re.match(r"^/rulesets(?:/(\d+))?$", rest)
        if mm:
            lst = self.repo_rulesets.setdefault(repo, [])
            if method == "GET" and not mm.group(1):
                return 200, [{"id": r["id"], "name": r["name"], "target": r["target"]} for r in lst]
            if method == "POST":
                # what GitHub returns has extra defaults; OrganizationAdmin comes back without an id
                stored = json.loads(json.dumps(data))
                stored["id"] = len(lst) + 1
                stored["source_type"] = "Repository"
                for a in stored["bypass_actors"]:
                    if a["actor_type"] == "OrganizationAdmin":
                        a["actor_id"] = None
                for r in stored["rules"]:
                    if r["type"] == "update":
                        r["parameters"] = {"update_allows_fetch_and_merge": False}
                lst.append(stored)
                return 201, stored
            r = next((x for x in lst if x["id"] == int(mm.group(1))), None)
            if r is None:
                return 404, {"message": "Not Found"}
            if method == "GET":
                return 200, r
            if method == "PUT":
                r.update(json.loads(json.dumps(data)))
                return 200, r
        if rest == "/actions/permissions/fork-pr-contributor-approval":
            if method == "GET":
                return 200, {"approval_policy": self.fork_policy.get(repo, "first_time_contributors")}
            self.fork_policy[repo] = data["approval_policy"]
            return 204, None
        if rest == "" and method == "GET" and repo in self.repos:
            return 200, self.repos[repo]
        return super().route(method, path, q, data, headers)


def org_with_course():
    fake = SetupGitHub()
    fake.repos[REPO] = {"full_name": REPO, "permissions": {"admin": True}}
    fake.seed_branch(REPO, "main", {"README.md": b"course\n"})
    return fake


def git(root, *args):
    subprocess.run(["git", "-C", str(root), *args], check=True, capture_output=True, text=True)


def course_checkout(d):
    root = Path(d) / "course"
    root.mkdir()
    (root / "roster.yml").write_text(placeholder_roster_text(), encoding="utf-8")
    git(root, "init", "-q", "-b", "main")
    git(root, "config", "user.email", "mentor@example.invalid")
    git(root, "config", "user.name", "Mentor")
    git(root, "add", "roster.yml")
    git(root, "commit", "-q", "-m", "course")
    return root


def head(root):
    return subprocess.run(["git", "-C", str(root), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()


class Secrets:
    """Stands in for `gh secret set`: records values and shows the names to the fake GitHub."""

    def __init__(self, fake):
        self.fake = fake
        self.calls = []

    def __call__(self, repo, env, name, value):
        self.calls.append((repo, env, name, value))
        self.fake.env_secrets.setdefault((repo, env), {})[name] = value


class MentorSetupTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = course_checkout(self.tmp.name)
        self.state = Path(self.tmp.name) / "state"
        self.fake = org_with_course()
        self.secrets = Secrets(self.fake)

    def tearDown(self):
        self.tmp.cleanup()

    def run_setup(self, *extra, env=None):
        main = functools.partial(ms.main, secret_setter=self.secrets, interactive=False)
        argv = ["--course-root", str(self.root), "--org", ORG, "--repo", "frc-course", "--state-dir", str(self.state),
                "--no-browser", "--wait", "0", *extra]
        e = {"COURSE_ADMIN_TOKEN": MENTOR_TOKEN, "GITHUB_TOKEN": None, "COURSE_ANTHROPIC_API_KEY": None}
        e.update(env or {})
        net = FakeNetwork(self.fake)
        with offline(net):
            code, _, _, out = cli(main, argv, env=e)
        self.assertEqual(net.unexpected, [], out)
        return code, out

    def test_dry_run_prints_every_call_and_changes_nothing(self):
        self.fake.add_manifest_code("abc123")
        roster_before = (self.root / "roster.yml").read_text(encoding="utf-8")
        commit_before = head(self.root)
        code, out = self.run_setup("--code", "abc123", "--dry-run",
                                   env={"COURSE_ANTHROPIC_API_KEY": "sk-ant-course"})
        self.assertEqual(code, 0, out)
        for line in ("GET /orgs/pulse-test/actions/secrets",
                     "POST /app-manifests/abc123/conversions",
                     f"PUT /repos/{REPO}/environments/course-ops",
                     f"POST /repos/{REPO}/environments/course-ops/deployment-branch-policies",
                     f"gh secret set COURSE_APP_PRIVATE_KEY --env course-ops --repo {REPO}",
                     f"gh secret set ANTHROPIC_API_KEY --env course-ops --repo {REPO}",
                     f"POST /repos/{REPO}/actions/variables",
                     f'POST /repos/{REPO}/git/refs  {{"ref": "refs/tags/v1"',
                     f'POST /repos/{REPO}/rulesets  {{"name": "course-repo-main"',
                     f'POST /repos/{REPO}/rulesets  {{"name": "course-repo-tags"',
                     f'PUT /repos/{REPO}/actions/permissions/fork-pr-contributor-approval  '
                     '{"approval_policy": "all_external_contributors"}',
                     "roster.yml: appSlug: <app-slug>",
                     "https://github.com/apps/<app-slug>/installations/new",
                     "nothing was changed"):
            self.assertIn(line, out)
        self.assertNotIn("sk-ant-course", out)
        # only reads reached GitHub; the single-use code is still unused
        self.assertEqual(self.fake.writes(), [])
        self.assertIn("abc123", self.fake.conversions)
        self.assertEqual(self.secrets.calls, [])
        self.assertEqual((self.root / "roster.yml").read_text(encoding="utf-8"), roster_before)
        self.assertEqual(head(self.root), commit_before)
        self.assertFalse(self.state.exists())

    def test_dry_run_without_a_token_reads_nothing(self):
        main = functools.partial(ms.main, secret_setter=self.secrets, interactive=False)
        with offline(FakeNetwork(self.fake)), unittest.mock.patch.object(ms, "admin_token", return_value=None):
            code, _, _, out = cli(main, ["--course-root", str(self.root), "--org", ORG, "--repo", "frc-course",
                                         "--state-dir", str(self.state), "--dry-run"],
                                  env={"COURSE_ADMIN_TOKEN": None, "GITHUB_TOKEN": None})
        self.assertEqual(code, 0, out)
        self.assertEqual(self.fake.log, [])
        self.assertIn("org secrets not checked", out)
        self.assertIn("the manifest flow would open a form posting to https://github.com/organizations/pulse-test/"
                      "settings/apps/new", out)

    def test_full_run_then_a_second_run_changes_nothing(self):
        self.fake.add_manifest_code("abc123")
        code, out = self.run_setup("--code", "abc123", env={"COURSE_ANTHROPIC_API_KEY": "sk-ant-course"})
        self.assertEqual(code, 0, out)
        f = self.fake
        self.assertEqual(f.environments[(REPO, "course-ops")]["deployment_branch_policy"],
                         {"protected_branches": False, "custom_branch_policies": True})
        self.assertEqual([(p["name"], p["type"]) for p in f.branch_policies[(REPO, "course-ops")]], [("main", "branch")])
        self.assertEqual(self.secrets.calls, [(REPO, "course-ops", "COURSE_APP_PRIVATE_KEY", PEM),
                                              (REPO, "course-ops", "ANTHROPIC_API_KEY", "sk-ant-course")])
        self.assertEqual(f.variables[REPO], {"COURSE_APP_ID": "987654"})
        self.assertEqual(f.tags[(REPO, "v1")], f.refs[(REPO, "main")])
        main_rs, tag_rs = f.repo_rulesets[REPO]
        self.assertEqual((main_rs["name"], main_rs["target"]), ("course-repo-main", "branch"))
        self.assertEqual({r["type"] for r in main_rs["rules"]}, {"deletion", "non_fast_forward", "pull_request"})
        self.assertEqual(tag_rs["conditions"]["ref_name"]["include"], ["refs/tags/v*"])
        self.assertEqual({r["type"] for r in tag_rs["rules"]}, {"creation", "update", "deletion"})
        for rs in (main_rs, tag_rs):     # only org admins (the mentor) bypass; never the App
            self.assertEqual([a["actor_type"] for a in rs["bypass_actors"]], ["OrganizationAdmin"])
        self.assertEqual(f.fork_policy[REPO], "all_external_contributors")
        # every write used the mentor's own token; the exchange used none
        self.assertEqual({t for m, p, t in f.auth if m != "GET" and not p.startswith("/app-manifests/")},
                         {MENTOR_TOKEN})
        self.assertEqual(f.tokens_for("POST", r"^/app-manifests/"), {None})
        # roster.yml: committed locally for the mentor to review; placeholders filled
        roster = load_yaml_text((self.root / "roster.yml").read_text(encoding="utf-8"))
        self.assertEqual((roster["appSlug"], roster["appId"]), ("pulse-test-course", 987654))
        self.assertEqual((roster["org"], roster["courseRepo"], roster["mentor"]), (ORG, "frc-course", "lavi-mentor"))
        self.assertTrue((self.root / "roster.yml").read_text(encoding="utf-8").startswith("# ====="))
        log = subprocess.run(["git", "-C", str(self.root), "log", "--format=%s", "-2", "--name-only"],
                             capture_output=True, text=True).stdout
        self.assertIn("Name the course App pulse-test-course in roster.yml", log)
        self.assertEqual(subprocess.run(["git", "-C", str(self.root), "status", "--porcelain"],
                                        capture_output=True, text=True).stdout, "")
        self.assertIn("git push", out)
        # no secret is ever in the repo or the output; the key file is gone once stored
        self.assertNotIn("MIIfake", out)
        self.assertNotIn("sk-ant-course", out)
        for p in self.root.rglob("*"):
            if p.is_file() and ".git" not in p.parts:
                self.assertNotIn("PRIVATE KEY", p.read_text(encoding="utf-8", errors="replace"))
        self.assertEqual(list(self.state.glob("*.pem")), [])
        st = json.loads((self.state / "pulse-test-course-app.json").read_text(encoding="utf-8"))
        self.assertEqual(st["app"]["id"], 987654)
        self.assertNotIn("MIIfake", json.dumps(st))

        # second run: no code, the same Claude key in the shell -> nothing changes
        writes, commit = len(f.writes()), head(self.root)
        code, out = self.run_setup(env={"COURSE_ANTHROPIC_API_KEY": "sk-ant-course"})
        self.assertEqual(code, 0, out)
        self.assertEqual(f.writes()[writes:], [])
        self.assertEqual(len(self.secrets.calls), 2)
        self.assertEqual(head(self.root), commit)
        self.assertIn("nothing to change", out)
        # and a third without any key at hand: still nothing
        code, out = self.run_setup()
        self.assertEqual((code, f.writes()[writes:], len(self.secrets.calls)), (0, [], 2), out)

    def test_drift_is_repaired(self):
        self.fake.add_manifest_code("abc123")
        self.assertEqual(self.run_setup("--code", "abc123", "--skip-claude-key")[0], 0)
        f = self.fake
        f.repo_rulesets[REPO][1]["rules"] = [{"type": "deletion"}]          # someone loosened the tag rules
        f.variables[REPO]["COURSE_APP_ID"] = "1"
        f.fork_policy[REPO] = "first_time_contributors"
        writes = len(f.writes())
        code, out = self.run_setup()
        self.assertEqual(code, 0, out)
        self.assertEqual(f.writes()[writes:], [
            ("PATCH", f"/repos/{REPO}/actions/variables/COURSE_APP_ID"),
            ("PUT", f"/repos/{REPO}/rulesets/2"),
            ("PUT", f"/repos/{REPO}/actions/permissions/fork-pr-contributor-approval")])
        self.assertEqual({r["type"] for r in f.repo_rulesets[REPO][1]["rules"]}, {"creation", "update", "deletion"})

    def test_refuses_while_old_org_secrets_exist(self):
        self.fake.add_manifest_code("abc123")
        self.fake.org_secrets = ["COURSE_BOT_TOKEN", "ANTHROPIC_API_KEY", "SOMETHING_ELSE"]
        code, out = self.run_setup("--code", "abc123")
        self.assertEqual(code, 2, out)
        self.assertIn("ANTHROPIC_API_KEY, COURSE_BOT_TOKEN", out)
        self.assertIn("gh secret delete COURSE_BOT_TOKEN --org pulse-test", out)
        self.assertIn("revoke the old bot token", out)
        self.assertEqual(self.fake.writes(), [])
        self.assertIn("abc123", self.fake.conversions)       # the code still works after they're deleted
        self.fake.org_secrets = ["SOMETHING_ELSE"]
        code, out = self.run_setup("--code", "abc123", "--skip-claude-key")
        self.assertEqual(code, 0, out)

    def test_not_installed_yet_ends_with_the_install_link(self):
        self.fake.add_manifest_code("abc123")
        self.fake.install_on_create = False
        code, out = self.run_setup("--code", "abc123", "--skip-claude-key")
        self.assertEqual(code, 1, out)
        self.assertIn("https://github.com/apps/pulse-test-course/installations/new", out)
        self.assertIn("NOT DONE", out)
        self.fake.installations.append({"app_id": 987654, "repository_selection": "all", "permissions": {}})
        writes = len(self.fake.writes())
        code, out = self.run_setup()
        self.assertEqual(code, 0, out)
        self.assertEqual(self.fake.writes()[writes:], [])

    def test_app_on_the_wrong_account_is_refused(self):
        self.fake.add_manifest_code("abc123", owner="someone-else")
        code, out = self.run_setup("--code", "abc123")
        self.assertEqual(code, 2, out)
        self.assertIn("created on someone-else, not on pulse-test", out)
        self.assertEqual([w for w in self.fake.writes() if not w[1].startswith("/app-manifests/")], [])

    def test_state_dir_inside_the_repo_is_refused(self):
        self.state = self.root / "keys"
        code, out = self.run_setup("--dry-run")
        self.assertEqual(code, 2, out)
        self.assertIn("inside the course repo", out)


class ManifestPageTest(unittest.TestCase):
    """The local form GitHub's manifest flow starts from, and its redirect back."""

    def test_form_and_callback(self):
        manifest = ms.load_manifest()
        with ms.ManifestServer(ORG, manifest) as srv:
            page = urllib.request.urlopen(f"http://127.0.0.1:{srv.port}/", timeout=10).read().decode()
            action = re.search(r'action="([^"]+)"', page).group(1).replace("&amp;", "&")
            self.assertTrue(action.startswith("https://github.com/organizations/pulse-test/settings/apps/new?state="))
            self.assertEqual(urllib.parse.parse_qs(urllib.parse.urlparse(action).query)["state"], [srv.state])
            import html
            sent = json.loads(html.unescape(re.search(r'name="manifest" value="([^"]+)"', page).group(1)))
            self.assertEqual(sent["redirect_url"], f"http://localhost:{srv.port}/callback")
            self.assertEqual(sent["default_permissions"], manifest["default_permissions"])
            # a redirect with another run's state is refused
            with self.assertRaises(urllib.error.HTTPError) as e:
                urllib.request.urlopen(f"http://127.0.0.1:{srv.port}/callback?code=x&state=wrong", timeout=10)
            self.assertEqual(e.exception.code, 400)
            e.exception.close()
            self.assertIsNone(srv.wait(0))
            urllib.request.urlopen(f"http://127.0.0.1:{srv.port}/callback?code=thecode&state={srv.state}", timeout=10)
            self.assertEqual(srv.wait(5), "thecode")


class ManifestInStepTest(unittest.TestCase):
    """automation/app-manifest.json is the one source: the site page carries a copy, and course-ops
    asks the App for exactly its permissions."""

    def test_manifest(self):
        m = ms.load_manifest()
        self.assertEqual(m["default_permissions"], {"actions": "write", "checks": "write", "contents": "write",
                                                    "issues": "write", "pull_requests": "write",
                                                    "metadata": "read"})
        self.assertEqual(m["default_events"], [])
        self.assertIs(m["hook_attributes"]["active"], False)
        self.assertIs(m["public"], False)
        self.assertLessEqual(len(m["name"]), 34)
        self.assertNotIn("redirect_url", m)        # the page or the CLI sets it

    def test_site_page_carries_the_same_manifest(self):
        page = (REAL_COURSE / "docs/en/mentor-guide/app-setup.md").read_text(encoding="utf-8")
        block = re.search(r'<script type="application/json" id="course-app-manifest">\s*(.*?)\s*</script>',
                          page, re.S).group(1)
        self.assertEqual(json.loads(block), ms.load_manifest())
        self.assertIn("https://github.com/organizations/", page)
        self.assertIn("courseauto.mentor_setup", page)

    def test_course_ops_asks_for_the_manifest_permissions(self):
        wf = (REAL_COURSE / ".github/workflows/course-ops.yml").read_text(encoding="utf-8")
        asked = dict(re.findall(r"permission-([a-z-]+):\s*(\w+)", wf))
        want = {k.replace("_", "-"): v for k, v in ms.load_manifest()["default_permissions"].items() if k != "metadata"}
        self.assertEqual(asked, want)


if __name__ == "__main__":
    unittest.main()
