"""Prove (and calibrate) chapters on GitHub's runners instead of this machine (AUTHORING.md "Prove on GitHub").

Run it from any checkout or worktree of the course repo (any branch, any base). It:

1. pushes the current HEAD (committed work only) to ``ci/<label>-<shortsha>`` on the course repo
   (force-pushed: ci/* branches are scratch; nothing else is ever force-pushed);
2. optionally pushes a template checkout's HEAD the same way to the template repo
   (``--template-dir``), or uses an existing template ref (``--template-ref``, default main);
3. dispatches ``prove.yml`` (or ``variance.yml`` with ``--variance N``, ``calibrate.yml`` with
   ``--nightly``) on the default branch with
   that ref and a unique request id in the run name (how it finds its own run among many agents');
4. waits, reading only the run itself every 60-90 s (every agent shares one token's 5000 calls an
   hour; when fewer than 300 are left it sleeps until the limit resets), then downloads the run's
   single result artifact and prints the verdict: the same lines ``tools/prove_chapter.py`` prints
   locally, per chapter, then the calibration / variance-gate lines.

Exit codes: 0 every chapter PROVED (and calibrated / gate passed, when asked); 1 not proved (or the
run failed without a result); 3 the result couldn't be read (GitHub API trouble): nothing is known
about the chapters, collect it later with ``--fetch <run id>``. Needs ``git`` and ``gh`` (logged in,
scopes repo + workflow). Stdlib only.

    python tools/ci_prove.py --chapters 2.1,2.2                  # prove (--hidden)
    python tools/ci_prove.py --chapters 2.1 --calibrate          # + calibration (6 ref / 3 per wrong)
    python tools/ci_prove.py --chapters all-changed              # what this branch changed vs main
    python tools/ci_prove.py --chapters 2.1 --template-dir ../template   # with a template commit
    python tools/ci_prove.py --variance 50 --chapters 1.2        # plan 14's real-time gate (nightly/release)
    python tools/ci_prove.py --nightly --chapters 1.4            # the nightly calibration (100 / up to 50)
    python tools/ci_prove.py --fetch 48534229022                 # wait for / read an existing run
    python tools/ci_prove.py --chapters 1.2 --workflow-ref pushed # the workflow + tooling of this branch too
"""

from __future__ import annotations

import argparse
import json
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


# ---------------------------------------------------------------- collect

def collect(repo: str, run_id: str, out: Path) -> int:
    try:
        r = wait_run(repo, run_id)
        wf = r.get("path") or r.get("name") or ""
        artifact = ("variance-result" if "variance" in wf else "calibration-result" if "calibrate" in wf
                    else "prove-result")
        dest = out / "result"
        res_file = dest / "result.json"
        # never report a result an earlier run left in --out (it once passed for this run's)
        shutil.rmtree(dest, ignore_errors=True)
        for _ in range(4):
            if res_file.exists():
                break
            wait_for_budget()
            dl = subprocess.run(["gh", "run", "download", run_id, "-R", repo, "-n", artifact, "-D", str(dest)],
                                capture_output=True, text=True, encoding="utf-8", errors="replace")
            if dl.returncode != 0:
                err = (dl.stderr or dl.stdout or "").strip()
                if any(h.lower() in err.lower() for h in RATE_HINTS + TRANSIENT_HINTS):
                    wait_for_budget(need=10**9) if any(h.lower() in err.lower() for h in RATE_HINTS) else time.sleep(30)
                    continue
                if "no valid artifacts" in err.lower() or "no artifact" in err.lower() or "not found" in err.lower():
                    log(f"the run has no {artifact} artifact (it failed before reporting): {r['html_url']}")
                    try:
                        jobs = json.loads(gh(["api", f"repos/{repo}/actions/runs/{run_id}/jobs?per_page=100",
                                              "--jq", "[.jobs[] | select(.conclusion != \"success\" and "
                                                      ".conclusion != \"skipped\") | .name + \": \" + "
                                                      "(.conclusion // .status)]"]))
                        for j in jobs:
                            log("  " + j)
                    except ApiError:
                        pass
                    log("\nNOT PROVED (no result)")
                    return EXIT_NOT_PROVED
                raise ApiError(err)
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
        if args.nightly:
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
            if args.stop_after is not None:
                fields["stop_after"] = str(args.stop_after)
        else:
            workflow = "prove.yml"
            fields = {"ref": ref, "chapters": args.chapters, "template_ref": template_ref,
                      "calibrate": "true" if args.calibrate else "false", "runs": str(args.runs or 6),
                      "wrong_runs": str(args.wrong_runs or 3), "shard_size": str(args.shard_size or 3),
                      "java": args.java, "request_id": rid}
        wf_ref = ref if args.workflow_ref == "pushed" else args.workflow_ref
        if wf_ref != "main" and not wf_ref.startswith("ci/"):
            ap.error("--workflow-ref: main, pushed, or a ci/* branch")
        try:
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
    return collect(args.repo, run_id, out)


if __name__ == "__main__":
    sys.exit(main())
