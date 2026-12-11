"""Prove (and calibrate) chapters on GitHub's runners instead of this machine (AUTHORING.md "Prove on GitHub").

Run it from any checkout or worktree of the course repo (any branch, any base). It:

1. pushes the current HEAD (committed work only) to ``ci/<label>-<shortsha>`` on the course repo
   (force-pushed: ci/* branches are scratch; nothing else is ever force-pushed);
2. optionally pushes a template checkout's HEAD the same way to the template repo
   (``--template-dir``), or uses an existing template ref (``--template-ref``, default main);
3. dispatches ``prove.yml`` (or ``variance.yml`` with ``--variance N``, ``calibrate.yml`` with
   ``--nightly``) on the default branch with
   that ref and a unique request id in the run name (how it finds its own run among many agents').
   For prove.yml with a list of chapters it plans here (the chapters at that commit, this tool's own
   courseauto; needs PyYAML) and passes the jobs as the ``plan`` input, so the run is one queue wait
   (no plan job before and no report job after); ``--server-plan`` or ``all-changed`` plan on
   GitHub. A newer run of the same branch label, chapters and mode cancels an older one (``group``);
4. waits, reading only the run itself every 60-90 s (every agent shares one token's 5000 calls an
   hour; when fewer than 300 are left it sleeps until the limit resets), then downloads the run's
   single result artifact (or, when it planned here, aggregates the jobs' ``res-*`` artifacts itself
   with ``courseauto.ciprove aggregate``) and prints the verdict: the same lines
   ``tools/prove_chapter.py`` prints locally, per chapter, then the calibration / variance-gate lines.

Exit codes: 0 every chapter PROVED (and calibrated / gate passed, when asked); 1 not proved (or the
run failed without a result); 3 the result couldn't be read (GitHub API trouble): nothing is known
about the chapters, collect it later with ``--fetch <run id>``. Needs ``git`` and ``gh`` (logged in,
scopes repo + workflow); planning and aggregating here also need PyYAML (else GitHub does both).

    python tools/ci_prove.py --chapters 2.1,2.2                  # prove (--hidden)
    python tools/ci_prove.py --chapters 2.1 --calibrate          # + calibration (6 ref / 3 per wrong)
    python tools/ci_prove.py --chapters all-changed              # what this branch changed vs main
    python tools/ci_prove.py --chapters 2.1 --template-dir ../template   # with a template commit
    python tools/ci_prove.py --variance 50 --chapters 1.2        # plan 14's real-time gate (nightly/release)
    python tools/ci_prove.py --nightly --chapters 1.4            # the nightly calibration (100 / up to 50)
    python tools/ci_prove.py --fidelity --chapters 1.4,2.5       # two-tier: real Phoenix vs the model
    python tools/ci_prove.py --fetch 48534229022                 # wait for / read an existing run
    python tools/ci_prove.py --chapters 1.2 --workflow-ref pushed # the workflow + tooling of this branch too
    python tools/ci_prove.py --variance 20 --chapters 1.2 --timewarp 4   # real-time scenarios at x4 (Linux runners)
"""

from __future__ import annotations

import argparse
import json
import os
import random
import re
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
from pathlib import Path

COURSE_REPO = "Pulse-11905/frc-course"
TEMPLATE_REPO = "Pulse-11905/robot-template"
MIN_REMAINING = 300          # leave this many core API calls for everyone else
POLL = (60, 90)              # seconds between run polls (jittered)
EXIT_NOT_PROVED, EXIT_UNKNOWN = 1, 3
RATE_HINTS = ("rate limit", "HTTP 429", "secondary rate", "abuse detection")
TRANSIENT_HINTS = ("HTTP 500", "HTTP 502", "HTTP 503", "HTTP 504", "timeout", "timed out", "connection",
                   "EOF", "TLS handshake", "could not resolve", "no such host")


class ApiError(Exception):
    pass


def log(msg: str) -> None:
    print(msg, flush=True)


def run(cmd: list[str], cwd: str | None = None, check: bool = True) -> str:
    p = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if check and p.returncode != 0:
        raise SystemExit(f"failed ({p.returncode}): {' '.join(cmd)}\n{p.stdout or ''}{p.stderr or ''}")
    return (p.stdout or "").strip()


# ---------------------------------------------------------------- GitHub API, gently

def rate_core() -> tuple[int, int]:
    """(remaining, reset epoch) of the core REST limit. /rate_limit itself doesn't count against it."""
    p = subprocess.run(["gh", "api", "rate_limit", "--jq", ".resources.core | \"\\(.remaining) \\(.reset)\""],
                       capture_output=True, text=True)
    try:
        rem, reset = p.stdout.split()
        return int(rem), int(reset)
    except ValueError:
        return 10**6, 0      # couldn't tell: don't block on it


def wait_for_budget(need: int = MIN_REMAINING) -> None:
    rem, reset = rate_core()
    if rem >= need:
        return
    secs = max(0, reset - time.time()) + random.uniform(5, 30)
    log(f"  GitHub API budget low ({rem} calls left, shared by every agent); sleeping {secs / 60:.0f} min "
        f"until it resets at {time.strftime('%H:%M', time.localtime(reset))}")
    time.sleep(secs)


def gh(args: list[str], tries: int = 8) -> str:
    """Run a gh command that calls the API: waits out the rate limit, retries transient errors."""
    delay = 15.0
    last = ""
    for _ in range(tries):
        wait_for_budget()
        p = subprocess.run(["gh", *args], capture_output=True, text=True, encoding="utf-8", errors="replace")
        if p.returncode == 0:
            return (p.stdout or "").strip()
        last = (p.stderr or p.stdout or "").strip()
        if any(h.lower() in last.lower() for h in RATE_HINTS):
            wait_for_budget(need=10**9)          # sleep until the reset
            continue
        if any(h.lower() in last.lower() for h in TRANSIENT_HINTS):
            time.sleep(delay)
            delay = min(delay * 2, 300)
            continue
        raise ApiError(f"gh {' '.join(args)}: {last}")
    raise ApiError(f"gh {' '.join(args)}: gave up after {tries} tries: {last}")


# ---------------------------------------------------------------- push, dispatch, find

def label_of(top: str) -> str:
    branch = run(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=top)
    if branch == "HEAD":
        branch = Path(top).name
    return re.sub(r"[^A-Za-z0-9._-]+", "-", branch).strip("-.") or "work"


def push_ci(top: str, repo: str, label: str) -> str:
    """Push HEAD of the checkout at ``top`` to ci/<label>-<short> on ``repo`` (git, not the REST API)."""
    sha = run(["git", "rev-parse", "HEAD"], cwd=top)
    branch = f"ci/{label}-{sha[:7]}"
    assert branch.startswith("ci/")    # the only branches this tool force-pushes
    if run(["git", "status", "--porcelain", "--untracked-files=no"], cwd=top):
        log(f"warning: {top} has uncommitted changes; only the commit {sha[:10]} is proved")
    log(f"pushing {sha[:10]} -> {repo} {branch}")
    run(["git", "push", "--force", "--quiet", f"https://github.com/{repo}.git", f"{sha}:refs/heads/{branch}"],
        cwd=top)
    return branch


def dispatch(repo: str, workflow: str, fields: dict[str, str], workflow_ref: str = "main") -> str:
    """Dispatch and return the run id. gh >= 2.87 prints the run's URL; else one list call (retried).
    ``workflow_ref``: where the workflow file and its tooling (``.ci``) come from (main, or a ci/* branch)."""
    assert workflow_ref == "main" or workflow_ref.startswith("ci/")
    cmd = ["workflow", "run", workflow, "-R", repo, "--ref", workflow_ref]
    for k, v in fields.items():
        cmd += ["-f", f"{k}={v}"]
    out = gh(cmd, tries=3)
    m = re.search(r"/actions/runs/(\d+)", out)
    if m:
        return m.group(1)
    rid = fields["request_id"]
    for _ in range(6):
        time.sleep(10)
        runs = json.loads(gh(["run", "list", "-R", repo, "-w", workflow, "-e", "workflow_dispatch", "-L", "40",
                              "--json", "databaseId,displayTitle"]) or "[]")
        for r in runs:
            if rid in (r.get("displayTitle") or ""):
                return str(r["databaseId"])
    raise ApiError(f"dispatched, but no {workflow} run named with {rid} showed up; look in the Actions tab")


def get_run(repo: str, run_id: str) -> dict:
    # Right after a dispatch GitHub's run API can answer 404 for a run that exists (it lags a few
    # seconds behind `gh workflow run`'s printed URL); treat early 404s as "not visible yet".
    for attempt in range(6):
        try:
            return json.loads(gh(["api", f"repos/{repo}/actions/runs/{run_id}", "--jq",
                                  "{status, conclusion, path, html_url, name, display_title}"]))
        except ApiError as e:
            if "404" not in str(e) or attempt == 5:
                raise
            time.sleep(20)
    raise AssertionError("unreachable")


def wait_run(repo: str, run_id: str) -> dict:
    t0 = time.time()
    last = None
    while True:
        r = get_run(repo, run_id)
        if r["status"] == "completed":
            log(f"run finished after {(time.time() - t0) / 60:.1f} min of waiting ({r['conclusion']})")
            return r
        if r["status"] != last:
            log(f"  {r['status']} ({(time.time() - t0) / 60:.0f} min)")
            last = r["status"]
        time.sleep(random.uniform(*POLL))


# ---------------------------------------------------------------- plan here (no plan job)

TOOLING = Path(__file__).resolve().parent.parent / "automation"   # this tool's own courseauto


def remote_sha(repo: str, ref: str) -> str | None:
    """The commit ``ref`` names on ``repo`` (git ls-remote: no REST API call), or ``ref`` if it is a sha."""
    if re.fullmatch(r"[0-9a-f]{40}", ref):
        return ref
    out = run(["git", "ls-remote", f"https://github.com/{repo}.git", ref], check=False)
    for line in out.splitlines():
        sha, _, name = line.partition("\t")
        if name in (ref, f"refs/heads/{ref}", f"refs/tags/{ref}", f"refs/tags/{ref}^{{}}"):
            return sha
    return None


def extract_chapters(top: str, repo: str, sha: str, dest: Path) -> None:
    """``chapters/`` of commit ``sha`` into ``dest`` (fetched from ``repo`` if this checkout lacks it)."""
    import io
    import tarfile
    if subprocess.run(["git", "cat-file", "-e", f"{sha}^{{commit}}"], cwd=top, capture_output=True).returncode != 0:
        run(["git", "fetch", "--quiet", f"https://github.com/{repo}.git", sha], cwd=top)
    data = subprocess.run(["git", "archive", "--format=tar", sha, "chapters"], cwd=top, capture_output=True,
                          check=True).stdout
    with tarfile.open(fileobj=io.BytesIO(data)) as t:
        t.extractall(dest, filter="data")


def client_plan(top: str, repo: str, sha: str, template_sha: str | None, spec: str, calibrate: bool, runs: int,
                wrong_runs: int, shard_size: int) -> dict | None:
    """prove.yml's ``plan`` input, worked out here from the chapters at ``sha`` with this tool's own
    courseauto (as the plan job would with the workflow's). None: let the workflow plan
    (``all-changed`` needs the merge-base; no PyYAML here; an unknown template ref)."""
    if spec.strip() in ("", "all-changed") or not template_sha:
        return None
    try:
        sys.path.insert(0, str(TOOLING))
        from courseauto import ciprove  # noqa: PLC0415
        from courseauto.chapters import Course  # noqa: PLC0415
        with tempfile.TemporaryDirectory(prefix="ci_prove_plan_") as d:
            extract_chapters(top, repo, sha, Path(d))
            course = Course(d)
            chapters = ciprove.resolve_chapters(course, spec, None, False)
            try:
                jobs = ciprove.plan_for(course, chapters, "prove", calibrate, runs, wrong_runs, shard_size, packed=True)
            except TypeError:     # an older courseauto: one job per chapter
                jobs = ciprove.plan_for(course, chapters, "prove", calibrate, runs, wrong_runs, shard_size)
    except Exception as e:   # noqa: BLE001 - any trouble: the workflow plans, as before
        log(f"(planning on GitHub instead: {type(e).__name__}: {str(e)[:200]})")
        return None
    return {"mode": "prove", "chapters": chapters, "prove": jobs["prove"], "shards": jobs["shards"], "sha": sha,
            "templateSha": template_sha, "calibrate": calibrate, "runs": runs, "wrongRuns": wrong_runs}


# ---------------------------------------------------------------- collect

def download(repo: str, run_id: str, selector: list[str], dest: Path) -> bool:
    """gh run download with ``selector`` (-n NAME / -p PATTERN) into ``dest``; False: no such artifact."""
    for _ in range(4):
        wait_for_budget()
        dl = subprocess.run(["gh", "run", "download", run_id, "-R", repo, *selector, "-D", str(dest)],
                            capture_output=True, text=True, encoding="utf-8", errors="replace")
        if dl.returncode == 0:
            return True
        err = (dl.stderr or dl.stdout or "").strip()
        if any(h.lower() in err.lower() for h in RATE_HINTS + TRANSIENT_HINTS):
            wait_for_budget(need=10**9) if any(h.lower() in err.lower() for h in RATE_HINTS) else time.sleep(30)
            continue
        if "no valid artifacts" in err.lower() or "no artifact" in err.lower() or "not found" in err.lower():
            return False
        raise ApiError(err)
    raise ApiError(f"couldn't download {' '.join(selector)}")


def aggregate_here(top: str, repo: str, run: dict, inputs: Path, dest: Path, ref: str, template_ref: str) -> bool:
    """The report job's work, here: courseauto.ciprove aggregate over the res-* artifacts (False: none)."""
    plan_file = next(inputs.rglob("plan.json"), None)
    if plan_file is None:
        return False
    plan = json.loads(plan_file.read_text(encoding="utf-8"))
    with tempfile.TemporaryDirectory(prefix="ci_prove_course_") as d:
        extract_chapters(top, repo, plan["sha"], Path(d))
        env = dict(os.environ, PYTHONPATH=str(TOOLING), PYTHONUTF8="1")
        p = subprocess.run([sys.executable, "-m", "courseauto.ciprove", "aggregate", "--course-root", d, "--plan",
                            str(plan_file), "--inputs", str(inputs), "--out", str(dest), "--ref", ref,
                            "--template-ref", template_ref, "--run-url", run.get("html_url") or ""],
                           env=env, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if not (dest / "result.json").exists():
        raise ApiError(f"aggregating the results here failed: {(p.stderr or p.stdout)[-1500:]}")
    return True


def failed_jobs(repo: str, run_id: str) -> None:
    try:
        jobs = json.loads(gh(["api", f"repos/{repo}/actions/runs/{run_id}/jobs?per_page=100",
                              "--jq", "[.jobs[] | select(.conclusion != \"success\" and "
                                      ".conclusion != \"skipped\") | .name + \": \" + "
                                      "(.conclusion // .status)]"]))
        for j in jobs:
            log("  " + j)
    except ApiError:
        pass


def collect(repo: str, run_id: str, out: Path, client: bool = False, ref: str = "", template_ref: str = "") -> int:
    """Wait for the run and print its verdict: its prove-result / variance-result artifact, or (``client``:
    tools/ci_prove.py planned it, so there is no report job) the res-* artifacts aggregated here."""
    try:
        r = wait_run(repo, run_id)
        if r.get("conclusion") == "cancelled":
            log("the run was cancelled (a newer run of the same branch label and chapters supersedes it, or by hand)")
        wf = r.get("path") or r.get("name") or ""
        artifact = ("variance-result" if "variance" in wf else "calibration-result" if "calibrate" in wf
                    else "fidelity-result" if "fidelity" in wf else "prove-result")
        dest = out / "result"
        res_file = dest / "result.json"
        # never report a result an earlier run left in --out (it once passed for this run's)
        shutil.rmtree(dest, ignore_errors=True)
        got = False if client else download(repo, run_id, ["-n", artifact], dest)
        if not got and artifact == "prove-result":
            inputs = out / "in"
            shutil.rmtree(inputs, ignore_errors=True)
            title = r.get("display_title") or ""
            if download(repo, run_id, ["-p", "res-*"], inputs):
                m = re.search(r" @ (\S+)", title)
                got = aggregate_here(run_cwd(), repo, r, inputs, dest, ref or (m.group(1) if m else ""),
                                     template_ref or "main")
        if not got:
            log(f"the run has no {artifact} (it failed before reporting): {r['html_url']}")
            failed_jobs(repo, run_id)
            log("\nNOT PROVED (no result)")
            return EXIT_NOT_PROVED
        if not res_file.exists():
            raise ApiError(f"couldn't download {artifact}")
        verdict = dest / "verdict.txt"
        print(verdict.read_text(encoding="utf-8"))
        res = json.loads(res_file.read_text(encoding="utf-8"))
        log(f"(full result: {dest}; per-chapter results, graphs and logs: the run's work-* artifacts, {r['html_url']})")
        return 0 if res.get("ok") else EXIT_NOT_PROVED
    except ApiError as e:
        log(f"\nCOULDN'T READ THE RESULT (GitHub API: {str(e)[:300]}). This says nothing about the chapters.\n"
            f"Collect it later with:  python tools/ci_prove.py --fetch {run_id}")
        return EXIT_UNKNOWN


def run_cwd() -> str:
    """A git checkout to read commits from: the current one, else this tool's own."""
    top = run(["git", "rev-parse", "--show-toplevel"], check=False)
    return top or str(Path(__file__).resolve().parent.parent)


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--chapters", help='comma list (1.1,1.2), "all" or "all-changed"')
    ap.add_argument("--calibrate", action="store_true", help="also calibrate on the hidden seeds")
    ap.add_argument("--runs", type=int, default=None, help="calibration: reference runs (default 6)")
    ap.add_argument("--wrong-runs", type=int, default=None,
                    help="calibration runs per wrong solution (default 3; --nightly 50)")
    ap.add_argument("--shard-size", type=int, default=None, help="runs per CI job (prove 3, variance 5)")
    ap.add_argument("--stop-after", type=int, default=None, metavar="N",
                    help="variance / --nightly: each wrong solution's runs before the stopping rule (workflow "
                         "default 10; 0 = every wrong solution runs all of them)")
    ap.add_argument("--nightly", action="store_true",
                    help="run calibrate.yml instead (the nightly calibration and real-time gate) for --chapters "
                         "(\"all\" = every chapter): --runs (default 100) reference runs, up to --wrong-runs (50)")
    ap.add_argument("--variance", type=int, metavar="N", default=None,
                    help="run variance.yml instead: the reference and each wrong N times (one chapter)")
    ap.add_argument("--fidelity", action="store_true",
                    help="run fidelity.yml instead: grade --chapters real time and forced stepped (tools/fidelity.py)")
    ap.add_argument("--fidelity-states", default="all", choices=["all", "reference"])
    ap.add_argument("--fidelity-set", default="hidden", choices=["hidden", "public"])
    ap.add_argument("--max-jobs", type=int, default=24, help="fidelity: at most this many jobs")
    ap.add_argument("--fetch", metavar="RUN_ID", default=None, help="just wait for / read an existing run's verdict")
    ap.add_argument("--label", default=None, help="ci branch label (default: the current branch name)")
    ap.add_argument("--template-dir", default=None, help="push this template checkout's HEAD and use it")
    ap.add_argument("--template-ref", default="main", help="an existing robot-template ref (default main)")
    ap.add_argument("--ref", default=None, help="use this existing course ref instead of pushing HEAD")
    ap.add_argument("--java", default="auto", help="JDK major version for CI (default: what the ref declares)")
    ap.add_argument("--repo", default=COURSE_REPO)
    ap.add_argument("--template-repo", default=TEMPLATE_REPO)
    ap.add_argument("--out", default=None, help="where to put the downloaded result (default: a temp folder)")
    ap.add_argument("--no-wait", action="store_true", help="dispatch, print the run URL and exit")
    ap.add_argument("--server-plan", action="store_true",
                    help="let prove.yml's plan and report jobs plan and summarize (default: plan here and "
                         "aggregate the jobs' res-* artifacts here, two queue waits fewer)")
    ap.add_argument("--parallel", type=int, default=None,
                    help="variance: scenario JVMs at once per grade (ORG_GRADLE_PROJECT_parallel; default the grader's)")
    ap.add_argument("--timewarp", default=None, metavar="N",
                    help="real-time scenario JVMs at N x real speed on the runners (libfaketime; grader README "
                         "'Time dilation'); default: the workflow's (1 = real time)")
    ap.add_argument("--workflow-ref", default="main",
                    help="run the workflow file and its tooling (courseauto.ciprove: plan, shards, summary) from "
                         "this ref: main (default), or 'pushed' = the ci/* branch of this HEAD, to try tooling "
                         "changes before they are on main")
    args = ap.parse_args()

    if args.fetch:
        run_id = args.fetch
    else:
        if not args.chapters:
            ap.error("--chapters is required (or --fetch <run id>)")
        top = run(["git", "rev-parse", "--show-toplevel"])
        ref = args.ref or push_ci(top, args.repo, args.label or label_of(top))
        template_ref = args.template_ref
        if args.template_dir:
            ttop = run(["git", "rev-parse", "--show-toplevel"], cwd=args.template_dir)
            template_ref = push_ci(ttop, args.template_repo, args.label or label_of(ttop))
        rid = "req-" + uuid.uuid4().hex[:10]
        # a newer run of the same branch label, chapters and mode cancels an older one still going
        group = f"{args.label or label_of(top)}|{args.chapters}|" + (
            f"variance{args.variance}p{args.parallel or ''}" if args.variance else "calibrate" if args.calibrate else "prove")
        if args.timewarp:
            group += f"|warp{args.timewarp}"   # an A/B's arms at different rates run side by side
        extra: dict[str, str] = {"timewarp": str(args.timewarp)} if args.timewarp and not args.fidelity else {}
        if args.fidelity:
            workflow = "fidelity.yml"
            fields = {"ref": ref, "chapters": args.chapters, "states": args.fidelity_states, "set": args.fidelity_set,
                      "template_ref": template_ref, "max_jobs": str(args.max_jobs), "request_id": rid}
        elif args.nightly:
            workflow = "calibrate.yml"
            fields = {"ref": ref, "chapters": "" if args.chapters == "all" else args.chapters,
                      "template_ref": template_ref, "runs": str(args.runs or 100),
                      "wrong_runs": str(args.wrong_runs or 50), "shard_size": str(args.shard_size or 5),
                      "java": args.java, "request_id": rid}
            if args.stop_after is not None:
                fields["stop_after"] = str(args.stop_after)
        elif args.variance:
            workflow = "variance.yml"
            fields = {"ref": ref, "chapter": args.chapters, "template_ref": template_ref,
                      "runs": str(args.variance), "shard_size": str(args.shard_size or 5), "java": args.java,
                      "request_id": rid}
            extra["group"] = group
            if args.parallel:
                extra["parallel"] = str(args.parallel)
            if args.stop_after is not None:
                extra["stop_after"] = str(args.stop_after)
        else:
            workflow = "prove.yml"
            fields = {"ref": ref, "chapters": args.chapters, "template_ref": template_ref,
                      "calibrate": "true" if args.calibrate else "false", "runs": str(args.runs or 6),
                      "wrong_runs": str(args.wrong_runs or 3), "shard_size": str(args.shard_size or 3),
                      "java": args.java, "request_id": rid}
            extra["group"] = group
            sha = remote_sha(args.repo, ref) if args.ref else run(["git", "rev-parse", "HEAD"], cwd=top)
            plan = None if args.server_plan or not sha else client_plan(
                top, args.repo, sha, remote_sha(args.template_repo, template_ref), args.chapters, args.calibrate,
                args.runs or 6, args.wrong_runs or 3, args.shard_size or 3)
            if plan:
                extra["plan"] = json.dumps(plan, separators=(",", ":"))
                log(f"planned here: prove jobs {' | '.join(plan['prove']) or '-'}; "
                    f"{len(plan['shards'])} calibration shard(s)")
        wf_ref = ref if args.workflow_ref == "pushed" else args.workflow_ref
        if wf_ref != "main" and not wf_ref.startswith("ci/"):
            ap.error("--workflow-ref: main, pushed, or a ci/* branch")
        try:
            try:
                run_id = dispatch(args.repo, workflow, {**fields, **extra}, wf_ref)
            except ApiError as e:
                if not extra or "unexpected inputs" not in str(e).lower():
                    raise
                if args.timewarp:
                    # never fall back to real time silently when a rate was asked for
                    raise ApiError(f"the workflow at {wf_ref} takes no timewarp input (try --workflow-ref pushed)")
                # the workflow at wf_ref predates these inputs: plan, report and never cancel there
                log("(the workflow at " + wf_ref + " takes no plan/group/parallel input: running it the old way)")
                extra = {}
                run_id = dispatch(args.repo, workflow, fields, wf_ref)
        except ApiError as e:
            log(f"couldn't dispatch or find the run: {e}")
            return EXIT_UNKNOWN
        log(f"{workflow} run: https://github.com/{args.repo}/actions/runs/{run_id}")
        if args.no_wait:
            log(f"collect it with:  python tools/ci_prove.py --fetch {run_id}")
            return 0
    out = Path(args.out) if args.out else Path(tempfile.gettempdir()) / "ci_prove" / run_id
    out.mkdir(parents=True, exist_ok=True)
    log(f"waiting for run {run_id} (one API call every {POLL[0]}-{POLL[1]} s) ...")
    if args.fetch:
        return collect(args.repo, run_id, out)
    return collect(args.repo, run_id, out, client="plan" in extra, ref=ref, template_ref=template_ref)


if __name__ == "__main__":
    sys.exit(main())
