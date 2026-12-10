"""In-memory fake of the GitHub REST endpoints courseauto uses. No network.

Use ``FakeGitHub().client()`` to get a :class:`courseauto.gh.GitHub` wired to it.
"""

from __future__ import annotations

import base64
import hashlib
import json
import re
import urllib.parse

from courseauto.gh import GitHub, git_blob_sha


class FakeGitHub:
    def __init__(self):
        self.comments: dict[tuple[str, int], list[dict]] = {}
        self.labels: dict[tuple[str, int], list[str]] = {}
        self.repo_labels: dict[str, set[str]] = {}
        self.issues: dict[str, list[dict]] = {}
        self.pulls: dict[tuple[str, int], dict] = {}
        self.pull_files: dict[tuple[str, int], list] = {}
        self.pull_commits: dict[tuple[str, int], list] = {}
        self.review_comments: dict[tuple[str, int, int], list] = {}
        self.pulls_list: dict[str, list] = {}
        self.refs: dict[tuple[str, str], str] = {}
        self.commits: dict[str, dict] = {}
        self.trees: dict[str, dict[str, str]] = {}
        self.blobs: dict[str, bytes] = {}
        self.requested_reviewers: list = []
        self.compare: dict[tuple[str, str], str] = {}
        self.runs: dict[str, list] = {}
        self.reruns: list = []
        self.log: list[tuple[str, str, object]] = []
        self.diffs: dict[tuple[str, int], str] = {}
        self.auth: list[tuple[str, str, str | None]] = []      # (method, path, bearer token or None)
        # setup_student: repos, settings, access, rulesets
        self.repos: dict[str, dict] = {}
        self.collaborators: dict[str, dict[str, str]] = {}
        self.team_repos: dict[tuple[str, str], dict[str, str]] = {}
        self.team_members: dict[tuple[str, str], list[str]] = {}
        self.teams: dict[tuple[str, str], int] = {}
        self.rulesets: dict[str, list[dict]] = {}
        self.bypass_tokens: set[str] = set()       # tokens whose user is a ruleset bypass actor
        self._id = 1000

    def client(self) -> GitHub:
        return GitHub("fake-token", transport=self.transport)

    # ------------------------------------------------------------ helpers for tests
    def add_comment(self, repo, number, body, login="github-actions[bot]"):
        self._id += 1
        c = {"id": self._id, "body": body, "user": {"login": login}}
        self.comments.setdefault((repo, number), []).append(c)
        return c

    def branch_files(self, repo, branch) -> dict[str, bytes]:
        sha = self.refs.get((repo, branch))
        if not sha:
            return {}
        tree = self.trees[self.commits[sha]["tree"]]
        return {p: self.blobs[b] for p, b in tree.items()}

    def seed_branch(self, repo, branch, files: dict[str, bytes]):
        tree = {}
        for p, data in files.items():
            s = git_blob_sha(data)
            self.blobs[s] = data
            tree[p] = s
        tid = self._new_tree(tree)
        cid = self._new_commit(tid, [], "seed")
        self.refs[(repo, branch)] = cid

    def _new_tree(self, tree):
        tid = hashlib.sha1(json.dumps(sorted(tree.items())).encode()).hexdigest()
        self.trees[tid] = dict(tree)
        return tid

    def _new_commit(self, tree, parents, message):
        self._id += 1
        cid = hashlib.sha1(f"{tree}{parents}{message}{self._id}".encode()).hexdigest()
        self.commits[cid] = {"tree": tree, "parents": parents, "message": message}
        return cid

    # ------------------------------------------------------------ transport
    def transport(self, method, url, headers, body):
        u = urllib.parse.urlparse(url)
        path = u.path
        q = dict(urllib.parse.parse_qsl(u.query))
        data = json.loads(body) if body else None
        self.log.append((method, path, data))
        auth = headers.get("Authorization") or ""
        self.auth.append((method, path, auth[7:] if auth.startswith("Bearer ") else None))
        status, out = self.route(method, path, q, data, headers)
        if isinstance(out, (bytes, bytearray)):
            return status, {}, bytes(out)
        return status, {}, json.dumps(out).encode() if out is not None else b""

    def _page(self, items, q):
        page, per = int(q.get("page", 1)), int(q.get("per_page", 30))
        return items[(page - 1) * per: page * per]

    def tokens_for(self, method: str, path_re: str) -> set:
        return {t for m, p, t in self.auth if m == method and re.search(path_re, p)}

    def route(self, method, path, q, data, headers):
        mm = re.match(r"^/orgs/([^/]+)/teams/([^/]+)(/.*)?$", path)
        if mm:
            org, team, rest = mm.group(1), mm.group(2), mm.group(3) or ""
            if not rest and method == "GET":
                return 200, {"id": self.teams.setdefault((org, team), 4200 + len(self.teams)), "slug": team}
            m2 = re.match(r"^/memberships/([^/]+)$", rest)
            if m2 and method == "PUT":
                self.team_members.setdefault((org, team), []).append(m2.group(1))
                return 200, {"state": "pending"}
            m2 = re.match(r"^/repos/([^/]+/[^/]+)$", rest)
            if m2 and method == "PUT":
                self.team_repos.setdefault((org, team), {})[m2.group(1)] = data["permission"]
                return 204, None
        if re.match(r"^/orgs/", path):
            return 200, {"id": 42}
        m = re.match(r"^/repos/([^/]+/[^/]+)(/.*)?$", path)
        if not m:
            return 404, {"message": "Not Found"}
        repo, rest = m.group(1), m.group(2) or ""

        # repos: generate from a template, settings, collaborators, rulesets
        if rest == "/generate" and method == "POST":
            new = f"{data['owner']}/{data['name']}"
            if new in self.repos:
                return 422, {"message": "name already exists"}
            self.repos[new] = {"full_name": new, "private": data.get("private"), "template": repo}
            src = self.refs.get((repo, "main"))
            if src:
                self.refs[(new, "main")] = src
            return 201, self.repos[new]
        if rest == "" and method == "PATCH":
            self.repos.setdefault(repo, {"full_name": repo}).update(data)
            return 200, self.repos[repo]
        if rest == "" and method == "GET":
            return (200, self.repos[repo]) if repo in self.repos else (404, {"message": "Not Found"})
        mm = re.match(r"^/collaborators/([^/]+)$", rest)
        if mm and method == "PUT":
            self.collaborators.setdefault(repo, {})[mm.group(1)] = data["permission"]
            return 201, {}
        if rest == "/rulesets" and method == "POST":
            self.rulesets.setdefault(repo, []).append(data)
            return 201, dict(data, id=len(self.rulesets[repo]))

        # comments
        mm = re.match(r"^/issues/(\d+)/comments$", rest)
        if mm:
            n = int(mm.group(1))
            if method == "GET":
                return 200, self._page(self.comments.get((repo, n), []), q)
            c = self.add_comment(repo, n, data["body"])
            return 201, c
        mm = re.match(r"^/issues/comments/(\d+)$", rest)
        if mm and method == "PATCH":
            cid = int(mm.group(1))
            for lst in self.comments.values():
                for c in lst:
                    if c["id"] == cid:
                        c["body"] = data["body"]
                        return 200, c
            return 404, {"message": "no comment"}
        mm = re.match(r"^/issues/(\d+)/labels$", rest)
        if mm:
            n = int(mm.group(1))
            self.labels.setdefault((repo, n), []).extend(data["labels"])
            return 200, [{"name": l} for l in self.labels[(repo, n)]]
        if rest == "/labels" and method == "POST":
            s = self.repo_labels.setdefault(repo, set())
            if data["name"] in s:
                return 422, {"message": "already_exists"}
            s.add(data["name"])
            return 201, data
        if rest == "/issues":
            if method == "POST":
                self._id += 1
                issue = dict(data, number=self._id, html_url=f"https://github.com/{repo}/issues/{self._id}",
                             labels=[{"name": l} for l in data.get("labels", [])], state="open")
                self.issues.setdefault(repo, []).append(issue)
                return 201, issue
            items = self.issues.get(repo, [])
            if q.get("labels"):
                items = [i for i in items if q["labels"] in [l["name"] for l in i.get("labels", [])]]
            if q.get("state") in ("open", "closed"):
                items = [i for i in items if i.get("state", "open") == q["state"]]
            return 200, self._page(items, q)

        # pulls
        if rest == "/pulls" and method == "GET":
            return 200, self._page(self.pulls_list.get(repo, []), q)
        mm = re.match(r"^/pulls/(\d+)$", rest)
        if mm:
            n = int(mm.group(1))
            if "diff" in headers.get("Accept", ""):
                return 200, self.diffs.get((repo, n), "").encode()
            return (200, self.pulls[(repo, n)]) if (repo, n) in self.pulls else (404, {"message": "nf"})
        mm = re.match(r"^/pulls/(\d+)/files$", rest)
        if mm:
            return 200, self._page(self.pull_files.get((repo, int(mm.group(1))), []), q)
        mm = re.match(r"^/pulls/(\d+)/commits$", rest)
        if mm:
            return 200, self._page(self.pull_commits.get((repo, int(mm.group(1))), []), q)
        mm = re.match(r"^/pulls/(\d+)/reviews/(\d+)/comments$", rest)
        if mm:
            return 200, self._page(self.review_comments.get((repo, int(mm.group(1)), int(mm.group(2))), []), q)
        mm = re.match(r"^/pulls/(\d+)/requested_reviewers$", rest)
        if mm:
            self.requested_reviewers.append((repo, int(mm.group(1)), data["reviewers"]))
            return 201, {}

        # compare
        mm = re.match(r"^/compare/([0-9a-f]+)\.\.\.main$", rest)
        if mm:
            st = self.compare.get((repo, mm.group(1)))
            return (200, {"status": st}) if st else (404, {"message": "nf"})

        # actions
        if rest == "/actions/runs":
            return 200, {"workflow_runs": self.runs.get(repo, [])}
        mm = re.match(r"^/actions/runs/(\d+)/rerun$", rest)
        if mm:
            self.reruns.append(int(mm.group(1)))
            return 201, {}

        # contents
        mm = re.match(r"^/contents/(.+)$", rest)
        if mm and method == "GET":
            files = self.branch_files(repo, q.get("ref", "main"))
            p = urllib.parse.unquote(mm.group(1))
            if p not in files:
                return 404, {"message": "nf"}
            return 200, {"content": base64.b64encode(files[p]).decode(), "encoding": "base64", "sha": git_blob_sha(files[p])}

        # git data
        mm = re.match(r"^/git/ref/heads/(.+)$", rest)
        if mm:
            sha = self.refs.get((repo, mm.group(1)))
            return (200, {"object": {"sha": sha}}) if sha else (404, {"message": "Not Found"})
        mm = re.match(r"^/git/commits/([0-9a-f]+)$", rest)
        if mm and method == "GET":
            c = self.commits[mm.group(1)]
            return 200, {"sha": mm.group(1), "tree": {"sha": c["tree"]}, "parents": c["parents"]}
        mm = re.match(r"^/git/trees/([0-9a-f]+)$", rest)
        if mm and method == "GET":
            t = self.trees[mm.group(1)]
            return 200, {"tree": [{"path": p, "type": "blob", "sha": s} for p, s in t.items()]}
        if rest == "/git/blobs" and method == "POST":
            raw = base64.b64decode(data["content"])
            s = git_blob_sha(raw)
            self.blobs[s] = raw
            return 201, {"sha": s}
        if rest == "/git/trees" and method == "POST":
            tree = dict(self.trees[data["base_tree"]]) if data.get("base_tree") else {}
            for e in data["tree"]:
                if e["sha"] is None:
                    tree.pop(e["path"], None)
                else:
                    tree[e["path"]] = e["sha"]
            return 201, {"sha": self._new_tree(tree)}
        if rest == "/git/commits" and method == "POST":
            return 201, {"sha": self._new_commit(data["tree"], data["parents"], data["message"])}
        if rest == "/git/refs" and method == "POST":
            branch = data["ref"].split("refs/heads/", 1)[1]
            if (repo, branch) in self.refs:
                return 422, {"message": "exists"}
            self.refs[(repo, branch)] = data["sha"]
            return 201, {"object": {"sha": data["sha"]}}
        mm = re.match(r"^/git/refs/heads/(.+)$", rest)
        if mm and method == "PATCH":
            auth = headers.get("Authorization") or ""
            token = auth[7:] if auth.startswith("Bearer ") else None
            protected = any(r.get("enforcement") == "active" and any(x["type"] == "pull_request" for x in r["rules"])
                            for r in self.rulesets.get(repo, []))
            if protected and mm.group(1) == "main" and token not in self.bypass_tokens:
                return 422, {"message": "Repository rule violations found\n\nChanges must be made through a pull request."}
            self.refs[(repo, mm.group(1))] = data["sha"]
            return 200, {"object": {"sha": data["sha"]}}
        return 404, {"message": f"fake: no route {method} {path}"}
