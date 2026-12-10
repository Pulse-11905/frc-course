"""Prove a chapter's event mode (5.3; DESIGN §9.5, plan 08 §13).

For every failure in chapter.yml ``event.failures``:

1. the chapter's reference, graded with ``-Pevent=<id>``, must fail exactly the checks the failure
   names in ``fails:`` (the failure is real and the grader sees it);
2. the reference plus ``chapters/<folder>/event-fixes/<id>/`` (a fix a student could push within
   the time box), graded with ``-Pevent=<id>``, must pass every check.

    PYTHONPATH=automation python tools/prove_event.py --chapter 5.3 --work <dir> [--hidden] [--template ../template]

``tools/prove_chapter.py`` runs this too for a chapter with ``event:`` (so ``ci_prove.py`` proves it
on GitHub), with the same ``--hidden``.
``--hidden`` grades the hidden set too (CI passes ``-Pevent`` to both sets while the event runs).
Prints one line per check and exits 1 on any mismatch. The fixes are graded with the event on
only: some event fixes are meant to be reverted after the event (a replaced controller's new CAN
ID), which the chapter page says.
"""

from __future__ import annotations

import argparse
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "automation"))
sys.path.insert(0, str(ROOT / "tools"))

from courseauto import assemble  # noqa: E402
from courseauto.chapters import Course  # noqa: E402
from prove_chapter import grade  # noqa: E402


def prove_events(course: Course, ch, template: Path, work: Path, hidden: bool, only: str | None = None) -> bool:
    """Prove every failure of ``ch``'s ``event.failures`` (see the module doc). True if all hold."""
    ev = ch.data.get("event") or {}
    failures = [f for f in ev.get("failures") or [] if not only or f["id"] == only]
    if not failures:
        print(f"chapter {ch.id} has no event.failures")
        return False
    ok = True
    for f in failures:
        fid = f["id"]
        expect = sorted(str(x) for x in f.get("fails") or [])
        fix_dir = ch.path / "event-fixes" / fid
        for state in ("reference", "fixed"):
            repo = work / f"repo-event-{fid}-{state}"
            assemble.assemble(course, template, ch.id, "reference", repo, None, False, True)
            if state == "fixed":
                if not fix_dir.is_dir():
                    print(f"   MISSING: {fix_dir}")
                    ok = False
                    continue
                assemble.overlay(fix_dir, repo)
            for gset in ("public", "hidden") if hidden else ("public",):
                # nothing here reads the regression line (prove_chapter checks it on the reference), and
                # the ✗ the failure is meant to cause needn't be confirmed by the real-time rerun
                flags = [f"-Pevent={fid}", "-Pregression=false"]
                if state == "reference" and expect:
                    flags.append("-PnoRerun=" + ",".join(expect))
                res, secs = grade(repo, ch.id, gset, work / f"event-{fid}-{state}-{gset}", flags)
                print(f"== {ch.id} event {fid}, {state}, {gset}: {secs:.0f} s")
                if not (res.get("build") or {}).get("ok", True):
                    print("   BUILD FAILED:\n" + str(res["build"].get("message"))[:2000])
                    ok = False
                    continue
                failed = set()
                for c in res["checks"]:
                    print(f"   {c['status']:<7} {c['id']:<22} {c.get('value')!s:<12} {c.get('comparator')} "
                          f"{c.get('limit')}  seed={c.get('seed')}"
                          + (f"   ({c['variation']})" if c.get("variation") else "")
                          + (f"   pattern={c['pattern']}" if c.get("pattern") else ""))
                    if c["status"] in ("fail", "error", "unsure"):
                        failed.add(c["id"])
                want = expect if state == "reference" else []
                if sorted(failed) != want:
                    print(f"   MISMATCH: fails {sorted(failed)}, expected {want}")
                    ok = False
                else:
                    print(f"   ok: fails exactly {want}")
            shutil.rmtree(repo / "build" / "course" / "runs", ignore_errors=True)
    print("EVENT PROVED" if ok else "EVENT NOT PROVED")
    return ok


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("--chapter", required=True)
    ap.add_argument("--work", required=True)
    ap.add_argument("--template", default=str(ROOT.parent / "template"))
    ap.add_argument("--only", default=None, help="one failure id")
    ap.add_argument("--hidden", action="store_true", help="grade the hidden set too")
    args = ap.parse_args()
    course = Course(ROOT)
    ok = prove_events(course, course.chapter(args.chapter), Path(args.template), Path(args.work), args.hidden,
                      args.only)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
