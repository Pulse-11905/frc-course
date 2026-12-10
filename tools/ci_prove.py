"""Prove (and calibrate) chapters on GitHub's runners instead of this machine (AUTHORING.md "Prove on GitHub").

Run it from any checkout or worktree of the course repo (any branch, any base). It:

1. pushes the current HEAD (committed work only) to ``ci/<label>-<shortsha>`` on the course repo
   (force-pushed: ci/* branches are scratch; nothing else is ever force-pushed);
2. optionally pushes a template checkout's HEAD the same way to the template repo
   (``--template-dir``), or uses an existing template ref (``--template-ref``, default main);
3. dispatches ``prove.yml`` (or ``variance.yml`` with ``--variance N``) on the default branch with
   that ref and a unique request id in the run name (that's how it finds its own run among many
   agents' runs), waits for it (one API call a minute: many agents share one token's rate limit),
   downloads the run's single result
   artifact and prints the verdict: the same lines ``tools/prove_chapter.py`` prints locally, per
   chapter, then the calibration / variance-gate lines.

Exit code 0 iff every chapter is PROVED (and calibrated / gate passed, when asked).
Needs ``git`` and ``gh`` (logged in, scopes repo + workflow). Stdlib only.

    python tools/ci_prove.py --chapters 2.1,2.2                  # prove (--hidden), ~10-20 min
    python tools/ci_prove.py --chapters 2.1 --calibrate          # + calibration (6 ref / 3 per wrong)
    python tools/ci_prove.py --chapters all-changed              # what this branch changed vs main
    python tools/ci_prove.py --chapters 2.1 --template-dir ../template   # with a template branch
    python tools/ci_prove.py --variance 50 --chapters 1.2        # plan 14's real-time gate
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import uuid
from pathlib import Path

COURSE_REPO = "Pulse-11905/frc-course"
TEMPLATE_REPO = "Pulse-11905/robot-template"


def run(cmd: list[str], cwd: str | None = None, check: bool = True, capture: bool = True) -> str:
    p = subprocess.run(cmd, cwd=cwd, capture_output=capture, text=True, encoding="utf-8", errors="replace")
    if check and p.returncode != 0:
        raise SystemExit(f"failed ({p.returncode}): {' '.join(cmd)}\n{(p.stdout or '')}{(p.stderr or '')}")
    return (p.stdout or "").strip()


def label_of(top: str) -> str:
    branch = run(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=top)
    if branch == "HEAD":
        branch = Path(top).name
    return re.sub(r"[^A-Za-z0-9._-]+", "-", branch).strip("-.") or "work"


def push_ci(top: str, repo: str, label: str) -> tuple[str, str]:
    """Push HEAD of the checkout at ``top`` to ci/<label>-<short> on ``repo``. Returns (branch, sha)."""
    sha = run(["git", "rev-parse", "HEAD"], cwd=top)
    branch = f"ci/{label}-{sha[:7]}"
    assert branch.startswith("ci/")    # the only branches this tool force-pushes
    if run(["git", "status", "--porcelain", "--untracked-files=no"], cwd=top):
        print(f"warning: {top} has uncommitted changes; only the commit {sha[:10]} is proved", flush=True)
    print(f"pushing {sha[:10]} -> {repo} {branch}", flush=True)
    run(["git", "push", "--force", "--quiet", f"https://github.com/{repo}.git", f"{sha}:refs/heads/{branch}"],
        cwd=top)
    return branch, sha


def find_run(repo: str, workflow: str, request_id: str, timeout: float = 180) -> dict:
    t0 = time.time()
    while time.time() - t0 < timeout:
        out = run(["gh", "run", "list", "-R", repo, "-w", workflow, "-e", "workflow_dispatch", "-L", "100",
                   "--json", "databaseId,displayTitle,url,status"])
        for r in json.loads(out or "[]"):
            if request_id in (r.get("displayTitle") or ""):
                return r
        time.sleep(4)
    raise SystemExit(f"dispatched, but no {workflow} run with request id {request_id} showed up in {timeout:.0f} s")


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--chapters", required=True, help='comma list (1.1,1.2), "all" or "all-changed"')
    ap.add_argument("--calibrate", action="store_true", help="also calibrate on the hidden seeds")
    ap.add_argument("--runs", type=int, default=None, help="calibration: reference runs (default 6); variance: see --variance")
    ap.add_argument("--wrong-runs", type=int, default=3, help="calibration runs per wrong solution")
    ap.add_argument("--shard-size", type=int, default=None, help="runs per CI job (prove 3, variance 5)")
    ap.add_argument("--variance", type=int, metavar="N", default=None,
                    help="run variance.yml instead: the reference and each wrong N times (one chapter)")
    ap.add_argument("--label", default=None, help="ci branch label (default: the current branch name)")
    ap.add_argument("--template-dir", default=None, help="push this template checkout's HEAD and use it")
    ap.add_argument("--template-ref", default="main", help="an existing robot-template ref (default main)")
    ap.add_argument("--ref", default=None, help="use this existing course ref instead of pushing HEAD")
    ap.add_argument("--java", default="auto", help="JDK major version for CI (default: what build.gradle declares)")
    ap.add_argument("--repo", default=COURSE_REPO)
    ap.add_argument("--template-repo", default=TEMPLATE_REPO)
    ap.add_argument("--out", default=None, help="where to put the downloaded result (default: a temp folder)")
    ap.add_argument("--no-wait", action="store_true", help="dispatch, print the run URL and exit")
    args = ap.parse_args()

    top = run(["git", "rev-parse", "--show-toplevel"])
    label = args.label or label_of(top)
    if args.ref:
        ref = args.ref
    else:
        ref, _ = push_ci(top, args.repo, label)
    template_ref = args.template_ref
    if args.template_dir:
        ttop = run(["git", "rev-parse", "--show-toplevel"], cwd=args.template_dir)
        template_ref, _ = push_ci(ttop, args.template_repo, args.label or label_of(ttop))

    rid = "req-" + uuid.uuid4().hex[:10]
    if args.variance:
        workflow, artifact = "variance.yml", "variance-result"
        fields = {"ref": ref, "chapter": args.chapters, "template_ref": template_ref, "runs": str(args.variance),
                  "shard_size": str(args.shard_size or 5), "java": args.java, "request_id": rid}
    else:
        workflow, artifact = "prove.yml", "prove-result"
        fields = {"ref": ref, "chapters": args.chapters, "template_ref": template_ref,
                  "calibrate": "true" if args.calibrate else "false", "runs": str(args.runs or 6),
                  "wrong_runs": str(args.wrong_runs), "shard_size": str(args.shard_size or 3), "java": args.java,
                  "request_id": rid}
    cmd = ["gh", "workflow", "run", workflow, "-R", args.repo, "--ref", "main"]
    for k, v in fields.items():
        cmd += ["-f", f"{k}={v}"]
    run(cmd)
    r = find_run(args.repo, workflow, rid)
    run_id = str(r["databaseId"])
    print(f"{workflow} run: {r['url']}", flush=True)
    if args.no_wait:
        return 0

    out = Path(args.out) if args.out else Path(tempfile.gettempdir()) / "ci_prove" / run_id
    out.mkdir(parents=True, exist_ok=True)
    print("waiting for it ...", flush=True)
    t0 = time.time()
    conclusion, last = None, ""
    while conclusion is None:
        time.sleep(60)
        st = run(["gh", "api", f"repos/{args.repo}/actions/runs/{run_id}", "--jq", ".status + \" \" + (.conclusion // \"\")"],
                 check=False)
        status, _, concl = st.partition(" ")
        if status == "completed":
            conclusion = concl or "unknown"
        elif status and status != last:
            print(f"  {status} ({(time.time() - t0) / 60:.0f} min)", flush=True)
            last = status
    rc = 0 if conclusion == "success" else 1
    print(f"run finished after {(time.time() - t0) / 60:.1f} min ({conclusion})", flush=True)

    dl = subprocess.run(["gh", "run", "download", run_id, "-R", args.repo, "-n", artifact, "-D", str(out / "result")],
                        capture_output=True, text=True)
    verdict = out / "result" / "verdict.txt"
    if dl.returncode != 0 or not verdict.exists():
        print(f"no {artifact} artifact ({dl.stderr.strip()}); failed jobs' log tail:")
        failed = run(["gh", "run", "view", run_id, "-R", args.repo, "--log-failed"], check=False)
        print("\n".join(failed.splitlines()[-80:]))
        print(f"\nNOT PROVED (run {r['url']})")
        return 1
    print(verdict.read_text(encoding="utf-8"))
    res = json.loads((out / "result" / "result.json").read_text(encoding="utf-8"))
    print(f"(full result: {out / 'result'}; graphs/logs: the run's work-prove-<chapter> artifacts)")
    return 0 if res.get("ok") and rc == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
