"""A small local runner for this repo's GitHub Actions workflows (a tiny `act`, no Docker).

It runs the *real* workflow YAML: job/step ``if:`` conditions and ``${{ }}`` expressions are
evaluated with the GitHub expression rules (the subset the course workflows use), every ``run:``
step runs in bash with the env GitHub would give it (job env, step env, ``GITHUB_OUTPUT``,
``GITHUB_EVENT_PATH``, ...), step outputs flow into later steps, and a template caller workflow
is followed into the course's reusable workflow with its ``with:`` inputs and ``secrets:
inherit``. ``uses:`` steps are emulated: checkouts copy/point at local directories the test
prepares, setup-* steps are no-ops, upload-artifact records what it would upload (with the
bytes, so a test can hand them to the fake GitHub) and download-artifact hands a later job the
run's uploads (``name`` or ``pattern``, ``merge-multiple``); an ``include``-only matrix runs one
job per entry (in order, in the one workspace); ``actions/create-github-app-token`` returns
the test's App token only when it got an app id and a private key. Secrets: ``Context.secrets``
are the repo's own (for a student repo: none); a job with ``environment: X`` also gets
``Context.env_secrets[X]``, as GitHub does.

What it does NOT do: containers, real actions, network, ``pip install`` (PyYAML must be
installed), GitHub's permission enforcement (the effective permissions are computed and
returned so tests can assert on them).

    run = run_caller(TEMPLATE/".github/workflows/grade.yml", "pull_request", event, ctx)
    run.jobs["grade"].steps["prep"].outputs["chapter"]
"""

from __future__ import annotations

import fnmatch
import hashlib
import json
import math
import os
import re
import shutil
import subprocess
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

import yaml

# ====================================================================== expressions


class ExprError(Exception):
    pass


_TOKEN = re.compile(r"""
    \s*(?:
      (?P<num>-?\d+(?:\.\d+)?(?:[eE][-+]?\d+)?|0x[0-9a-fA-F]+)
    | (?P<str>'(?:[^']|'')*')
    | (?P<op>==|!=|<=|>=|&&|\|\||[!<>()\[\],.*])
    | (?P<id>[A-Za-z_][A-Za-z0-9_-]*)
    )""", re.X)


def _tokens(s: str) -> list[tuple[str, Any]]:
    out, i = [], 0
    while i < len(s):
        if s[i:].strip() == "":
            break
        m = _TOKEN.match(s, i)
        if not m or m.end() == i:
            raise ExprError(f"can't parse expression at {s[i:]!r}")
        i = m.end()
        if m.group("num") is not None:
            t = m.group("num")
            out.append(("lit", int(t, 16) if t.startswith("0x") else float(t)))
        elif m.group("str") is not None:
            out.append(("lit", m.group("str")[1:-1].replace("''", "'")))
        elif m.group("op") is not None:
            out.append(("op", m.group("op")))
        else:
            ident = m.group("id")
            low = ident.lower()
            if low in ("true", "false"):
                out.append(("lit", low == "true"))
            elif low == "null":
                out.append(("lit", None))
            else:
                out.append(("id", ident))
    out.append(("end", None))
    return out


class _Filtered(list):
    """Result of an object filter (``a.*.b``)."""


def _num(v: Any) -> float:
    if v is None:
        return 0.0
    if isinstance(v, bool):
        return 1.0 if v else 0.0
    if isinstance(v, (int, float)):
        return float(v)
    if isinstance(v, str):
        s = v.strip()
        if s == "":
            return 0.0
        try:
            return float(int(s, 16)) if s.lower().startswith("0x") else float(s)
        except ValueError:
            return math.nan
    return math.nan


def truthy(v: Any) -> bool:
    if v is None or v is False:
        return False
    if isinstance(v, (int, float)) and not isinstance(v, bool):
        return not (v == 0 or math.isnan(v))
    if isinstance(v, str):
        return v != ""
    return True


def _eq(a: Any, b: Any) -> bool:
    if isinstance(a, str) and isinstance(b, str):
        return a.casefold() == b.casefold()
    if type(a) is type(b) and not isinstance(a, (int, float, str, bool)) and a is not None:
        return a is b
    if isinstance(a, (dict, list)) or isinstance(b, (dict, list)):
        return a is b
    x, y = _num(a), _num(b)
    return x == y


def to_str(v: Any) -> str:
    if v is None:
        return ""
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, float):
        return str(int(v)) if v.is_integer() else repr(v)
    if isinstance(v, (dict, list)):
        return json.dumps(v, indent=2)
    return str(v)


class Evaluator:
    def __init__(self, contexts: dict, functions: dict[str, Callable]):
        self.ctx = {k.lower(): v for k, v in contexts.items()}
        self.fn = {k.lower(): v for k, v in functions.items()}

    def eval(self, expr: str) -> Any:
        self.t = _tokens(expr)
        self.i = 0
        v = self._or()
        if self.t[self.i][0] != "end":
            raise ExprError(f"trailing tokens in {expr!r}")
        return v

    def _peek(self, kind=None, val=None):
        k, v = self.t[self.i]
        return (kind is None or k == kind) and (val is None or v == val)

    def _take(self, kind=None, val=None):
        if not self._peek(kind, val):
            raise ExprError(f"expected {val or kind}, got {self.t[self.i]}")
        tok = self.t[self.i]
        self.i += 1
        return tok

    def _or(self):
        v = self._and()
        while self._peek("op", "||"):
            self.i += 1
            r = self._and()
            v = v if truthy(v) else r
        return v

    def _and(self):
        v = self._cmp()
        while self._peek("op", "&&"):
            self.i += 1
            r = self._cmp()
            v = r if truthy(v) else v
        return v

    def _cmp(self):
        v = self._unary()
        while self._peek("op") and self.t[self.i][1] in ("==", "!=", "<", "<=", ">", ">="):
            op = self.t[self.i][1]
            self.i += 1
            r = self._unary()
            if op == "==":
                v = _eq(v, r)
            elif op == "!=":
                v = not _eq(v, r)
            else:
                if isinstance(v, str) and isinstance(r, str):
                    a, b = v.casefold(), r.casefold()
                else:
                    a, b = _num(v), _num(r)
                v = {"<": a < b, "<=": a <= b, ">": a > b, ">=": a >= b}[op]
        return v

    def _unary(self):
        if self._peek("op", "!"):
            self.i += 1
            return not truthy(self._unary())
        return self._postfix()

    def _primary(self):
        k, v = self.t[self.i]
        if k == "lit":
            self.i += 1
            return v
        if k == "op" and v == "(":
            self.i += 1
            r = self._or()
            self._take("op", ")")
            return r
        if k == "id":
            self.i += 1
            if self._peek("op", "("):
                self.i += 1
                args = []
                if not self._peek("op", ")"):
                    args.append(self._or())
                    while self._peek("op", ","):
                        self.i += 1
                        args.append(self._or())
                self._take("op", ")")
                f = self.fn.get(v.lower())
                if f is None:
                    raise ExprError(f"unknown function {v}()")
                return f(*args)
            if v.lower() not in self.ctx:
                raise ExprError(f"unknown context {v!r}")
            return self.ctx[v.lower()]
        raise ExprError(f"unexpected {self.t[self.i]}")

    def _postfix(self):
        v = self._primary()
        while True:
            if self._peek("op", "."):
                self.i += 1
                if self._peek("op", "*"):
                    self.i += 1
                    v = _Filtered(self._star(v))
                    continue
                name = self._take("id")[1]
                v = self._prop(v, name)
            elif self._peek("op", "["):
                self.i += 1
                key = self._or()
                self._take("op", "]")
                v = self._prop(v, key)
            else:
                return v

    @staticmethod
    def _star(v):
        if isinstance(v, dict):
            return list(v.values())
        if isinstance(v, list):
            return list(v)
        return []

    @staticmethod
    def _prop(v, name):
        if isinstance(v, _Filtered):
            return _Filtered(x for x in (Evaluator._prop(i, name) for i in v) if x is not None)
        if isinstance(v, dict):
            if isinstance(name, str):
                for k in v:
                    if isinstance(k, str) and k.casefold() == name.casefold():
                        return v[k]
            return None
        if isinstance(v, list) and isinstance(name, (int, float)) and not isinstance(name, bool):
            i = int(name)
            return v[i] if 0 <= i < len(v) else None
        return None


def interpolate(text: str, ev: Evaluator) -> str:
    """Replace every ``${{ expr }}`` in a string."""
    def rep(m):
        return to_str(ev.eval(m.group(1)))
    return re.sub(r"\$\{\{(.*?)\}\}", rep, text, flags=re.S)


def deep_interpolate(obj: Any, ev: Evaluator) -> Any:
    if isinstance(obj, str):
        # one whole-string expression (keeps its type); not "${{ a }}/${{ b }}"
        m = re.fullmatch(r"\s*\$\{\{((?:(?!\}\}).)*)\}\}\s*", obj, flags=re.S)
        if m:
            v = ev.eval(m.group(1))
            return v
        return interpolate(obj, ev)
    if isinstance(obj, dict):
        return {k: deep_interpolate(v, ev) for k, v in obj.items()}
    if isinstance(obj, list):
        return [deep_interpolate(v, ev) for v in obj]
    return obj


def _contains(hay, needle):
    if isinstance(hay, list):
        return any(_eq(x, needle) for x in hay)
    return to_str(needle).casefold() in to_str(hay).casefold()


def _format(fmt, *args):
    out = to_str(fmt)
    out = out.replace("{{", "\0").replace("}}", "\1")
    for i, a in enumerate(args):
        out = out.replace("{" + str(i) + "}", to_str(a))
    return out.replace("\0", "{").replace("\1", "}")


def base_functions(workspace: Path) -> dict[str, Callable]:
    def hash_files(*patterns):
        files = []
        for p in patterns:
            for f in sorted(workspace.glob(to_str(p))):
                if f.is_file():
                    files.append(f)
        if not files:
            return ""
        h = hashlib.sha256()
        for f in files:
            h.update(hashlib.sha256(f.read_bytes()).digest())
        return h.hexdigest()

    return {
        "contains": _contains,
        "startsWith": lambda a, b: to_str(a).casefold().startswith(to_str(b).casefold()),
        "endsWith": lambda a, b: to_str(a).casefold().endswith(to_str(b).casefold()),
        "format": _format,
        "join": lambda a, sep=",": to_str(sep).join(to_str(x) for x in a) if isinstance(a, list) else to_str(a),
        "toJSON": lambda v: json.dumps(v, indent=2),
        "fromJSON": lambda s: json.loads(to_str(s)),
        "hashFiles": hash_files,
    }


# ====================================================================== running


@dataclass
class StepResult:
    id: str | None
    name: str
    outcome: str = "skipped"        # success | failure | skipped
    conclusion: str = "skipped"
    outputs: dict = field(default_factory=dict)
    stdout: str = ""
    env: dict = field(default_factory=dict)
    script: str = ""


@dataclass
class JobResult:
    id: str
    name: str
    result: str = "skipped"          # success | failure | skipped
    steps: dict = field(default_factory=dict)       # id or name -> StepResult
    order: list = field(default_factory=list)
    permissions: dict = field(default_factory=dict)
    concurrency: Any = None
    uploads: list = field(default_factory=list)
    outputs: dict = field(default_factory=dict)
    summary: str = ""
    max_parallel: Any = None         # strategy.max-parallel, evaluated

    def step(self, key: str) -> StepResult:
        return self.steps[key]

    def log(self) -> str:
        return "\n".join(f"--- {s.name} [{s.outcome}]\n{s.stdout}" for s in self.order)


@dataclass
class WorkflowRun:
    path: Path
    jobs: dict = field(default_factory=dict)


@dataclass
class Context:
    """What the simulated runner provides. ``workspace`` is GITHUB_WORKSPACE (the student repo for
    student workflows, the course repo for the course's own); ``checkouts`` maps a checkout's
    ``repository`` input (or "" for the default) to a local directory to copy in (``None`` = the
    workspace is already that checkout)."""
    workspace: Path
    repository: str
    checkouts: dict = field(default_factory=dict)
    secrets: dict = field(default_factory=dict)
    vars: dict = field(default_factory=dict)
    env: dict = field(default_factory=dict)          # extra process env (fake network, PATH, ...)
    run_id: str = "4242"
    run_attempt: str = "1"
    token: str = "ghs_fake_workflow_token"
    skip_steps: tuple = ()                           # step names to skip (e.g. network publish)
    step_wrapper: Callable[[dict, list], list] | None = None   # (step, argv) -> argv (e.g. the gradle lock)
    temp: Path | None = None
    course_dir: Path | None = None                   # where `COURSE_ORG/COURSE_REPO/...@v1` resolves
    env_secrets: dict = field(default_factory=dict)  # environment name -> its secrets
    app_token: str | None = None                     # what create-github-app-token hands out
    token_hook: Callable[[str, dict], None] | None = None   # (token, job permissions) at job start


def bash() -> str | None:
    for c in ([os.environ.get("WFRUN_BASH")] if os.environ.get("WFRUN_BASH") else []) + [
            r"C:\Program Files\Git\bin\bash.exe", shutil.which("bash")]:
        if c and Path(c).exists():
            return c
    return None


def _parse_env_file(path: Path) -> dict:
    out = {}
    if not path.exists():
        return out
    lines = path.read_text(encoding="utf-8").splitlines()
    i = 0
    while i < len(lines):
        line = lines[i]
        m = re.match(r"^([^=<]+)<<(.+)$", line)
        if m:
            name, delim = m.group(1), m.group(2)
            val = []
            i += 1
            while i < len(lines) and lines[i] != delim:
                val.append(lines[i])
                i += 1
            out[name] = "\n".join(val)
        elif "=" in line:
            k, v = line.split("=", 1)
            out[k] = v
        i += 1
    return out


def _on(wf: dict) -> dict:
    trig = wf.get("on", wf.get(True))
    if isinstance(trig, str):
        return {trig: None}
    if isinstance(trig, list):
        return {t: None for t in trig}
    return trig or {}


def triggers(wf: dict, event_name: str, event: dict) -> bool:
    """Does this workflow's `on:` fire for (event_name, action)?"""
    on = _on(wf)
    if event_name not in on:
        return False
    spec = on[event_name] or {}
    types = spec.get("types") if isinstance(spec, dict) else None
    if types and event.get("action") not in types:
        return False
    return True


LEVEL = {"none": 0, "read": 1, "write": 2}


def effective_permissions(caller: dict | str | None, job: dict | str | None) -> dict:
    def norm(p):
        if p is None:
            return None
        if p == "read-all":
            return {k: "read" for k in ("contents", "pull-requests", "issues", "actions", "checks", "statuses")}
        if p == "write-all":
            return {k: "write" for k in ("contents", "pull-requests", "issues", "actions", "checks", "statuses")}
        return dict(p)
    c, j = norm(caller), norm(job)
    if j is None:
        return c or {}
    if c is None:
        return j
    return {k: (v if LEVEL[v] <= LEVEL[c.get(k, "none")] else c.get(k, "none")) for k, v in j.items()}


class Runner:
    def __init__(self, ctx: Context):
        self.ctx = ctx
        self.bash = bash()
        if not self.bash:
            raise RuntimeError("bash not found (set WFRUN_BASH)")
        self.tmp = Path(ctx.temp or tempfile.mkdtemp(prefix="wfrun-"))
        self.tmp.mkdir(parents=True, exist_ok=True)

    # ------------------------------------------------------------------ public
    def run_workflow(self, path: Path, event_name: str, event: dict, inputs: dict | None = None,
                     caller_permissions: Any = None, only_jobs: list[str] | None = None) -> WorkflowRun:
        wf = yaml.safe_load(Path(path).read_text(encoding="utf-8"))
        run = WorkflowRun(Path(path))
        self.artifacts: list[dict] = []          # this run's uploads, for download-artifact
        needs_ctx: dict = {}
        jobs = wf.get("jobs") or {}
        # declared inputs with defaults (workflow_call / workflow_dispatch)
        on = _on(wf)
        declared = {}
        for k in ("workflow_call", "workflow_dispatch"):
            spec = on.get(k) if isinstance(on, dict) else None
            for name, d in ((spec or {}).get("inputs") or {}).items():
                declared[name] = (d or {}).get("default")
        full_inputs = dict(declared, **(inputs or {}))
        wf_perms = wf.get("permissions")
        for jid in self._order(jobs):
            if only_jobs and jid not in only_jobs:
                continue
            job = jobs[jid]
            res = self._run_job(jid, job, event_name, event, full_inputs, needs_ctx,
                                effective_permissions(caller_permissions, job.get("permissions", wf_perms)),
                                wf_env=wf.get("env") or {})
            run.jobs[jid] = res
            needs_ctx[jid] = {"result": res.result, "outputs": res.outputs}
        return run

    def run_caller(self, path: Path, event_name: str, event: dict) -> WorkflowRun:
        """Run a template caller: evaluate each job's `if:`, then the reusable workflow it calls.
        (A job with steps, e.g. one a student added, runs as an ordinary job.)"""
        wf = yaml.safe_load(Path(path).read_text(encoding="utf-8"))
        out = WorkflowRun(Path(path))
        if not triggers(wf, event_name, event):
            return out
        for jid, job in (wf.get("jobs") or {}).items():
            ev = self._evaluator(event_name, event, {}, {}, {}, {})
            if "uses" not in job:
                out.jobs[jid] = self._run_job(jid, job, event_name, event, {}, {},
                                              effective_permissions(None, job.get("permissions", wf.get("permissions"))),
                                              wf_env=wf.get("env") or {})
                continue
            cond = job.get("if")
            if cond is not None and not truthy(self._cond(cond, ev, job_level=True)):
                out.jobs[jid] = JobResult(jid, jid, "skipped")
                continue
            uses = job["uses"]
            m = re.match(r"^[^/]+/[^/]+/\.github/workflows/([\w-]+\.yml)@.+$|^\./\.github/workflows/([\w-]+\.yml)$", uses)
            if not m:
                raise ExprError(f"can't resolve {uses}")
            target = (self.ctx.course_dir or Path(".")) / ".github" / "workflows" / (m.group(1) or m.group(2))
            with_ = deep_interpolate(job.get("with") or {}, ev)
            sub = self.run_workflow(target, event_name, event, with_, wf.get("permissions"))
            for rj, r in sub.jobs.items():
                out.jobs[f"{jid}/{rj}"] = r
        return out

    # ------------------------------------------------------------------ jobs
    @staticmethod
    def _order(jobs: dict) -> list[str]:
        done, order = set(), []
        while len(order) < len(jobs):
            progressed = False
            for jid, job in jobs.items():
                if jid in done:
                    continue
                needs = job.get("needs") or []
                needs = [needs] if isinstance(needs, str) else needs
                if all(n in done for n in needs):
                    order.append(jid)
                    done.add(jid)
                    progressed = True
            if not progressed:
                raise ExprError("job dependency cycle")
        return order

    def _evaluator(self, event_name, event, inputs, steps, env, needs, matrix=None, job_status="success"):
        repo = self.ctx.repository
        gh = {
            "event_name": event_name, "event": event, "repository": repo,
            "repository_owner": repo.split("/")[0], "run_id": self.ctx.run_id,
            "run_attempt": self.ctx.run_attempt, "token": self.ctx.token, "workspace": str(self.ctx.workspace),
            "ref": event.get("ref") or "refs/heads/main", "sha": (event.get("after") or ""),
            "action": "__run", "actor": (event.get("sender") or {}).get("login", ""),
            "server_url": "https://github.com",
        }
        if event_name == "schedule":
            gh["schedule"] = event.get("schedule")
        steps_ctx = {k: {"outputs": v.outputs, "outcome": v.outcome, "conclusion": v.conclusion}
                     for k, v in steps.items() if v.id}
        funcs = base_functions(self.ctx.workspace)
        funcs.update({
            "success": lambda: job_status == "success",
            "failure": lambda: job_status == "failure",
            "always": lambda: True,
            "cancelled": lambda: False,
        })
        return Evaluator({"github": gh, "inputs": inputs, "secrets": getattr(self, "_job_secrets", self.ctx.secrets),
                          "vars": self.ctx.vars,
                          "steps": steps_ctx, "env": env, "needs": needs, "matrix": matrix or {},
                          "runner": {"temp": str(self.tmp / "runner-temp"), "os": "Linux"},
                          "job": {"status": job_status}, "strategy": {}}, funcs)

    @staticmethod
    def _cond(cond: Any, ev: Evaluator, job_level=False) -> Any:
        if isinstance(cond, bool):
            return cond
        s = str(cond).strip()
        m = re.fullmatch(r"\$\{\{(.*)\}\}", s, flags=re.S)
        if m:
            s = m.group(1)
        if not re.search(r"\b(success|failure|always|cancelled)\s*\(", s):
            s = f"success() && ({s})"
        return ev.eval(s)

    def _run_job(self, jid, job, event_name, event, inputs, needs, permissions, wf_env) -> JobResult:
        res = JobResult(jid, str(job.get("name") or jid), permissions=permissions)
        base_ev = self._evaluator(event_name, event, inputs, {}, {}, needs)
        if job.get("if") is not None and not truthy(self._cond(job["if"], base_ev, True)):
            res.result = "skipped"
            return res
        matrix_list = [None]
        strat = job.get("strategy") or {}
        if strat.get("matrix"):
            mat = deep_interpolate(strat["matrix"], base_ev)
            keys = [k for k in mat if k not in ("include", "exclude")]
            combos = [{}]
            for k in keys:
                combos = [dict(c, **{k: v}) for c in combos for v in mat[k]]
            if not keys and mat.get("include"):
                combos = [dict(c) for c in mat["include"]]   # an include-only matrix: one job per entry
            matrix_list = combos
        # GitHub evaluates strategy.max-parallel with github/needs/vars/inputs (wfrun runs the
        # matrix one after another; the value is recorded for tests)
        max_parallel = deep_interpolate(strat.get("max-parallel"), base_ev)
        results = []
        for matrix in matrix_list:
            results.append(self._run_one(jid, job, event_name, event, inputs, needs, permissions, wf_env, matrix))
        for r in results + [res]:
            r.max_parallel = max_parallel
        if len(results) == 1:
            return results[0]
        res.result = "failure" if any(r.result == "failure" for r in results) else "success"
        res.steps = {f"{i}:{k}": v for i, r in enumerate(results) for k, v in r.steps.items()}
        res.order = [s for r in results for s in r.order]
        res.uploads = [u for r in results for u in r.uploads]
        res.matrix_runs = results  # type: ignore[attr-defined]
        return res

    def _run_one(self, jid, job, event_name, event, inputs, needs, permissions, wf_env, matrix) -> JobResult:
        # the job's secrets: the repo's own, plus its environment's (GitHub creates an unknown
        # environment empty, so naming one gives nothing)
        env_name = job.get("environment")
        env_name = env_name.get("name") if isinstance(env_name, dict) else env_name
        self._job_secrets = dict(self.ctx.secrets, **(self.ctx.env_secrets.get(env_name) or {}))
        if self.ctx.token_hook:
            self.ctx.token_hook(self.ctx.token, permissions)
        try:
            return self._run_one_inner(jid, job, event_name, event, inputs, needs, permissions, wf_env, matrix)
        finally:
            del self._job_secrets

    def _run_one_inner(self, jid, job, event_name, event, inputs, needs, permissions, wf_env, matrix) -> JobResult:
        name_ev = self._evaluator(event_name, event, inputs, {}, {}, needs, matrix)
        res = JobResult(jid, interpolate(str(job.get("name") or jid), name_ev), permissions=permissions)
        res.concurrency = deep_interpolate(job.get("concurrency"), name_ev)
        env = {}
        for k, v in dict(wf_env, **(job.get("env") or {})).items():
            env[k] = to_str(deep_interpolate(v, self._evaluator(event_name, event, inputs, {}, env, needs, matrix)))
        ws = self.ctx.workspace
        gh_dir = self.tmp / f"gh-{jid}-{abs(hash(json.dumps(matrix, sort_keys=True)))}"
        if gh_dir.exists():
            shutil.rmtree(gh_dir)
        gh_dir.mkdir(parents=True)
        (self.tmp / "runner-temp").mkdir(exist_ok=True)
        event_path = gh_dir / "event.json"
        event_path.write_text(json.dumps(event), encoding="utf-8")
        summary = gh_dir / "summary.md"
        summary.touch()
        status = "success"
        steps: dict[str, StepResult] = {}
        for i, step in enumerate(job.get("steps") or []):
            sname = step.get("name") or step.get("uses") or (step.get("run") or "").strip().splitlines()[0]
            sr = StepResult(step.get("id"), str(sname))
            ev = self._evaluator(event_name, event, inputs, steps, env, needs, matrix, status)
            cond = step.get("if", "success()")
            run_it = truthy(self._cond(cond, ev)) and sname not in self.ctx.skip_steps
            if run_it:
                step_env = dict(env)
                for k, v in (step.get("env") or {}).items():
                    step_env[k] = to_str(deep_interpolate(v, ev))
                ok = self._exec_step(step, sr, ev, step_env, gh_dir, event_name, event_path, summary, res)
                sr.outcome = "success" if ok else "failure"
                coe = deep_interpolate(step.get("continue-on-error", False), ev)
                sr.conclusion = "success" if ok or truthy(coe) else "failure"
                if sr.conclusion == "failure":
                    status = "failure"
            res.order.append(sr)
            steps[step.get("id") or f"__{i}"] = sr
            res.steps[step.get("id") or sname] = sr
        res.result = status
        res.summary = summary.read_text(encoding="utf-8")
        ev = self._evaluator(event_name, event, inputs, steps, env, needs, matrix, status)
        res.outputs = {k: to_str(deep_interpolate(v, ev)) for k, v in (job.get("outputs") or {}).items()}
        return res

    # ------------------------------------------------------------------ steps
    def _exec_step(self, step, sr, ev, env, gh_dir, event_name, event_path, summary, res) -> bool:
        uses = step.get("uses")
        with_ = deep_interpolate(step.get("with") or {}, ev)
        if uses:
            return self._uses(uses, with_, res, sr)
        script = interpolate(step["run"], ev)       # expressions are substituted BEFORE the shell runs
        sr.script = script
        if re.fullmatch(r"\s*python -m pip install[^\n]*\s*", script):
            sr.stdout = "(pip install skipped by wfrun: PyYAML is installed locally)"
            return True
        out_file = gh_dir / f"out-{len(res.order)}"
        out_file.touch()
        env_file = gh_dir / f"env-{len(res.order)}"
        env_file.touch()
        full_env = dict(os.environ)
        for k in list(full_env):
            if k.startswith(("GITHUB_", "COURSE_")) or k in ("ANTHROPIC_API_KEY", "MENTOR_PRIVATE_REPO"):
                del full_env[k]
        full_env.update(self.ctx.env)
        full_env.update({
            "CI": "true", "GITHUB_ACTIONS": "true", "GITHUB_EVENT_NAME": event_name,
            "GITHUB_EVENT_PATH": str(event_path), "GITHUB_REPOSITORY": self.ctx.repository,
            "GITHUB_REPOSITORY_OWNER": self.ctx.repository.split("/")[0],
            "GITHUB_RUN_ID": self.ctx.run_id, "GITHUB_RUN_ATTEMPT": self.ctx.run_attempt,
            "GITHUB_SERVER_URL": "https://github.com",
            "GITHUB_WORKSPACE": str(self.ctx.workspace), "GITHUB_OUTPUT": str(out_file),
            "GITHUB_ENV": str(env_file), "GITHUB_STEP_SUMMARY": str(summary),
            "RUNNER_TEMP": str(self.tmp / "runner-temp"), "RUNNER_OS": "Linux",
        })
        full_env.update(env)
        if "PYTHONPATH" in env and self.ctx.env.get("WFRUN_SHIM"):
            full_env["PYTHONPATH"] = self.ctx.env["WFRUN_SHIM"] + os.pathsep + env["PYTHONPATH"]
        script_file = gh_dir / f"step-{len(res.order)}.sh"
        script_file.write_text(script, encoding="utf-8", newline="\n")
        shell = step.get("shell", "bash")
        argv = [self.bash, "--noprofile", "--norc", "-eo", "pipefail", str(script_file)] if shell == "bash" \
            else [self.bash, "-e", str(script_file)]
        if self.ctx.step_wrapper:
            argv = self.ctx.step_wrapper(step, argv)
        sr.env = env
        p = subprocess.run(argv, cwd=self.ctx.workspace, env=full_env, capture_output=True, text=True,
                           encoding="utf-8", errors="replace")
        sr.stdout = p.stdout + p.stderr
        sr.outputs = _parse_env_file(out_file)
        return p.returncode == 0

    def _uses(self, uses: str, with_: dict, res: JobResult, sr: StepResult) -> bool:
        name = uses.split("@")[0]
        if name == "actions/checkout":
            repo = with_.get("repository") or ""
            path = with_.get("path") or "."
            src = self.ctx.checkouts.get(repo, self.ctx.checkouts.get("*"))
            dest = (self.ctx.workspace / path).resolve()
            sr.outputs = {"ref": to_str(with_.get("ref"))}
            sr.stdout = f"checkout {repo or self.ctx.repository}@{with_.get('ref')} -> {path}"
            res.checkouts = getattr(res, "checkouts", []) + [dict(with_)]   # type: ignore[attr-defined]
            if src is None:
                return True
            if callable(src):
                src(dest, with_)
                return True
            if dest == Path(src).resolve():
                return True
            if dest.exists():
                shutil.rmtree(dest)
            shutil.copytree(src, dest, ignore=shutil.ignore_patterns(".git", "build", ".gradle"))
            return True
        if name == "actions/upload-artifact":
            # one path or several (one per line, `*` in the last part); names are relative to the
            # least common ancestor of the search paths, as upload-artifact@v4 does
            specs = [line.strip() for line in to_str(with_.get("path")).splitlines() if line.strip()]
            found, anchors = [], []
            for spec in specs:
                full = self.ctx.workspace / spec
                if "*" in spec:
                    anchors.append(full.parent)
                    found += [p for p in full.parent.glob(full.name) if p.is_file()]
                elif full.is_dir():
                    anchors.append(full if len(specs) == 1 else full.parent)
                    found += [p for p in full.rglob("*") if p.is_file()]
                else:
                    anchors.append(full.parent)
                    if full.is_file():
                        found.append(full)
            path = Path(os.path.commonpath([str(a) for a in anchors])) if anchors else self.ctx.workspace
            files = sorted({p.relative_to(path).as_posix() for p in found})
            if not files and to_str(with_.get("if-no-files-found")) == "error":
                sr.stdout = f"upload {with_.get('name')}: no files found"
                return False
            res.uploads.append({"name": to_str(with_.get("name")), "files": files,
                                "data": {f: (path / f).read_bytes() for f in files}})
            if files:
                getattr(self, "artifacts", []).append(res.uploads[-1])
            sr.stdout = f"upload {with_.get('name')}: {len(files)} files"
            return True
        if name == "actions/download-artifact":
            # this run's artifacts by `name` or `pattern`; merge-multiple puts every file in `path`,
            # else each artifact in path/<name>/ (as download-artifact@v4 does)
            import fnmatch
            want_name, pattern = to_str(with_.get("name")), to_str(with_.get("pattern"))
            dest = self.ctx.workspace / (to_str(with_.get("path")) or ".")
            got = [a for a in getattr(self, "artifacts", [])
                   if (a["name"] == want_name if want_name else fnmatch.fnmatch(a["name"], pattern or "*"))]
            merge = truthy(with_.get("merge-multiple")) or bool(want_name)
            for a in got:
                for f, data in a["data"].items():
                    target = (dest if merge else dest / a["name"]) / f
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(data)
            sr.stdout = f"download {want_name or pattern}: {len(got)} artifacts"
            return bool(got) or not want_name
        if name == "actions/create-github-app-token":
            res.app_token_requests = getattr(res, "app_token_requests", []) + [dict(with_)]  # type: ignore[attr-defined]
            if not to_str(with_.get("app-id")) or not to_str(with_.get("private-key")) or not self.ctx.app_token:
                sr.stdout = "create-github-app-token: no app id or private key"
                return False
            sr.outputs = {"token": self.ctx.app_token}
            sr.stdout = "create-github-app-token: installation token"
            return True
        if name in ("actions/setup-python", "actions/setup-java", "gradle/actions/setup-gradle"):
            sr.stdout = f"{name}: using the local toolchain"
            return True
        raise ExprError(f"wfrun can't emulate {uses}")
