"""Prove a chapter end to end (DESIGN §8 items 1-3, AUTHORING.md step 7).

Assembles the chapter's start state, its reference and every wrong/<name>, grades each with the
course's init script, and checks:

* the start state builds and the chapter's own checks are not all green (unless chapter.yml has
  ``startPasses: <reason>``, e.g. 5.4 with a dry-run upgrade kit: then it's reported, not a mismatch);
* the reference passes every check (public, and hidden with --hidden), and its public grade's
  regression line (the latest milestone's public scenarios) passes;
* each wrong solution fails exactly the checks its WRONG.yml names (public set);
* a chapter with ``event:`` (5.3): each event failure, as tools/prove_event.py proves it.

The reference is graded first; if it doesn't pass (or breaks the regression line), the chapter
stops there: NOT PROVED, the other states not graded.

For a chapter with ``baselineGraphs: true`` the reference is graded with ``-Pbaseline=<the start
state>`` (the materials commit), so its graphs show the "before" faded behind the "after".

    PYTHONPATH=automation python tools/prove_chapter.py --chapter 1.1 --work <scratch dir>
        [--template ../template] [--hidden] [--states start,reference,wrong:no-current-limit]

Only the reference's public grade runs the regression line; the start state is graded with
``-Prerun=false -PfailFast=true`` (it only has to show one ✗) and each wrong solution with
``-PnoRerun=<its WRONG.yml fails>`` (an expected ✗ needn't be confirmed; any other ✗ is still rerun).

Prints one line per check and state, the time each grade took, and exits 1 on any mismatch.
Results stay in <work>/<state>-<set>/ (results.json, graphs, logs) for tools/render_checklist.py.
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "automation"))

from courseauto import assemble, results  # noqa: E402
from courseauto.chapters import Course  # noqa: E402


def grade(repo: Path, chapter: str, set_: str, out: Path, extra: list[str] | None = None) -> tuple[dict, float]:
    init = ROOT / "gradle" / "course-init.gradle"
    exe = str(repo / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    out.mkdir(parents=True, exist_ok=True)
    t0 = time.time()
    log_path = out.parent / (out.name + ".gradle.log")
    for pause in (30, 90, 180, None):
        with open(log_path, "w", encoding="utf-8") as log:
            subprocess.run([exe, "-q", "-I", str(init), "courseGrade", f"-Pchapter={chapter}", f"-Pset={set_}",
                            f"-Pout={out}"] + (extra or []), cwd=repo, stdout=log, stderr=subprocess.STDOUT,
                           check=False)
        res = results.load_or_build_failure(out, chapter, set_, str(log_path))
        # a build that died downloading dependencies (Maven Central's HTTP 429, a 5xx) says nothing
        # about the chapter: build again after a pause
        if pause is None or not results.transient_resolution_failure(
                res, log_path.read_text(encoding="utf-8", errors="replace")):
            break
        print(f"   (the build failed downloading dependencies; building again in {pause} s)", flush=True)
        time.sleep(pause)
    return res, time.time() - t0


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("--chapter", required=True)
    ap.add_argument("--work", required=True)
    ap.add_argument("--template", default=str(ROOT.parent / "template"))
    ap.add_argument("--hidden", action="store_true", help="also grade the reference's hidden set")
    ap.add_argument("--states", default=None, help="comma list: start, reference, wrong:<name>")
    args = ap.parse_args()
    course = Course(ROOT)
    ch = course.chapter(args.chapter)
    work = Path(args.work)
    wrongs = assemble.wrong_names(course, ch.id)
    states = args.states.split(",") if args.states else ["start", "reference"] + [f"wrong:{w}" for w in wrongs]
    # the reference first: if it doesn't pass, nothing else can be judged, so the chapter stops there
    states.sort(key=lambda s: 0 if s == "reference" else 1)
    ok = True
    assembled: set[str] = set()
    start_repo = work / "repo-start"
    stopped = False
    for st in states:
        kind, _, name = st.partition(":")
        repo = work / ("repo-" + st.replace(":", "-"))
        stage = "reference" if kind == "reference" else "start"
        extra = []
        if kind == "reference" and ch.data.get("baselineGraphs") and "start" in states:
            # the start state (the materials commit) is the reference's graphs' "before"
            assemble.assemble(course, Path(args.template), ch.id, "start", start_repo, None, False, True)
            assembled.add("start")
            extra = [f"-Pbaseline={start_repo}"]
        if st not in assembled:
            assemble.assemble(course, Path(args.template), ch.id, stage, repo, name or None, False, True)
        sets = ["public", "hidden"] if (kind == "reference" and args.hidden) else ["public"]
        for set_ in sets:
            # the regression line (the latest milestone's public scenarios on this code) is read only
            # on the reference's public grade; everywhere else it would be minutes of runs nobody reads
            reads_regression = kind == "reference" and set_ == "public"
            flags = (extra if set_ == "public" else []) + ([] if reads_regression else ["-Pregression=false"])
            # a ✗ the state is meant to have needn't be confirmed by the real-time rerun: the start
            # state only has to show one (stop there), a wrong solution the ones its WRONG.yml names
            # (any other ✗ is still rerun, as for a student)
            if kind == "start":
                flags += ["-Prerun=false", "-PfailFast=true"]
            elif kind == "wrong":
                expect_fail = [str(x) for x in assemble.wrong_meta(course, ch.id, name).get("fails") or []]
                if expect_fail:
                    flags.append("-PnoRerun=" + ",".join(expect_fail))
            res, secs = grade(repo, ch.id, set_, work / f"{st.replace(':', '-')}-{set_}", flags)
            # a check the grader left unsure because the machine paused in every attempt measured
            # nothing: grade that state again (twice at most) rather than call the chapter wrong
            for again in range(2):
                stalled = [c["id"] for c in res.get("checks") or []
                           if c.get("status") == "unsure" and c.get("reason") == "host stalled"]
                if reads_regression and (res.get("regression") or {}).get("status") == "unsure":
                    stalled.append("the regression line")    # results.json doesn't say why: assume a pause
                if not stalled:
                    break
                print(f"== {ch.id} {st} {set_}: {', '.join(stalled)} measured nothing (the machine paused in every "
                      f"attempt); grading again")
                res, more = grade(repo, ch.id, set_, work / f"{st.replace(':', '-')}-{set_}", flags)
                secs += more
            print(f"== {ch.id} {st} {set_}: {secs:.0f} s (grader {res.get('durationSec')} s)")
            if not (res.get("build") or {}).get("ok", True):
                print("   BUILD FAILED:\n" + str(res["build"].get("message"))[:2000])
                ok = False
                stopped = stopped or kind == "reference"
                if stopped:
                    break
                continue
            failed = []
            for c in res["checks"]:
                print(f"   {c['status']:<7} {c['id']:<22} {c.get('value')!s:<12} {c.get('comparator')} {c.get('limit')}"
                      + (f"   ({c['variation']})" if c.get("variation") else "")
                      + (f"   pattern={c['pattern']}" if c.get("pattern") else "")
                      + (f"   [host stall: {(c.get('stall') or {}).get('discardedRuns')} run(s) discarded"
                         + (", every attempt paused]" if c.get("reason") == "host stalled" else ", re-run]")
                         if c.get("hostStall") else ""))
                if c["status"] in ("fail", "error"):
                    failed.append(c["id"])
            if res.get("contract", {}).get("proFeatures"):
                print("   proFeatures: " + ", ".join(res["contract"]["proFeatures"]))
            hs = res.get("hostStalls") or {}
            if hs.get("discardedRuns"):
                print(f"   host stalls: {hs['discardedRuns']} of {hs.get('realtimeRuns')} real-time runs discarded "
                      f"(the machine paused, longest {hs.get('worstGapMs')} ms) and run again")
            if kind == "reference":
                bad = [c["id"] for c in res["checks"] if c["status"] != "pass"]
                if bad:
                    print(f"   MISMATCH: the reference doesn't pass {bad}")
                    ok = False
                    stopped = True
                reg = res.get("regression")
                if reads_regression and reg:
                    print(f"   regression ({reg.get('milestone')} public scenarios): {reg.get('status')}"
                          + (f" {reg.get('failed')}" if reg.get("failed") else ""))
                    if reg.get("status") != "pass":
                        print(f"   MISMATCH: the reference breaks the regression line ({reg.get('milestone')})")
                        ok = False
                        stopped = True
                if ch.id != "pro" and res.get("contract", {}).get("proFeatures"):
                    print("   MISMATCH: the reference uses Pro features in a core chapter")
                    ok = False
                if stopped:
                    break
            elif kind == "start":
                if not failed and ch.data.get("startPasses"):
                    print(f"   ok: the start state passes every check (startPasses: {ch.data['startPasses']})")
                elif not failed:
                    print("   MISMATCH: the start state passes every check (nothing for the student to do?)")
                    ok = False
            else:
                expect = sorted(str(x) for x in assemble.wrong_meta(course, ch.id, name).get("fails") or [])
                if sorted(failed) != expect:
                    print(f"   MISMATCH: fails {sorted(failed)}, WRONG.yml says {expect}")
                    ok = False
                else:
                    print(f"   ok: fails exactly {expect}")
        if stopped:
            rest = states[states.index(st) + 1:]
            print(f"== {ch.id}: the reference doesn't pass, so the rest isn't judged"
                  + (f" (skipped: {', '.join(rest)})" if rest else ""))
            break
    # 5.3's event mode (chapter.yml `event:`): the reference fails what each failure names with
    # -Pevent=<id>, and the reference + event-fixes/<id>/ passes (tools/prove_event.py)
    if ch.data.get("event") and (not args.states or "event" in states) and not stopped:
        from prove_event import prove_events

        ok = prove_events(course, ch, Path(args.template), work, args.hidden) and ok
    print("PROVED" if ok else "NOT PROVED")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
