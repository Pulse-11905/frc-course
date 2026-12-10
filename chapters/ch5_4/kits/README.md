# Upgrade kits (course author only)

Not delivered to students: `courseauto` copies only `materials/`, `reference/` and `wrong/`. The
active kit is `materials/upgrade/`, generated; this folder keeps each season's **rehearsal**, the
course's own findings that go into the kit's `KIT.md` ("API changes to expect").

## Each season

1. Port the course (world, grader, template, every chapter) to the new stack first. The kit's `to`
   must be the stack the grader runs on: the same-scenario checks load the world into the
   student's robot.
2. Rehearse on this chapter's **real** start: a student repo at the end of 5.3 on the **old**
   course. The assembled start of the ported course is already on the new stack, so it shows
   nothing:

   ```
   cd course
   python tools/upgrade_kit.py make --from <old template> --to <new template> --out <tmp>/kit
   PYTHONPATH=automation python -m courseauto.assemble --course-root <old course> \
       --template <old template> --upto 5.4 --stage start --out <tmp>/reh
   python tools/upgrade_kit.py apply --repo <tmp>/reh --kit <tmp>/kit
   cd <tmp>/reh && ./gradlew compileJava --continue -PcourseDir=<new course> > build.log 2>&1
   python <course>/tools/upgrade_kit.py breaks --log build.log --repo .
   ```

   Then run the port's rename tool (if the season has one) and build again: what's left is what
   a student fixes by hand. Write it up as `kits/<season>/CHANGES.md`.
3. Make the active kit:
   `python tools/upgrade_kit.py make --from <old template> --to <new template> --changes
   chapters/ch5_4/kits/<season>/CHANGES.md`. Commit, re-prove 5.4, recalibrate.

`prove_chapter.py`'s start state is the assembled one, so for a real kit prove with
`--states reference,wrong:...` and keep the rehearsal as the start's proof.

## Now

The course runs on WPILib 2027 (PORTING.md), and it has no earlier students, so the first real
kit is **2027 → 2028**: `kits/2028/` (the rehearsal on the end of 5.3 of the 2027 course, and its
`CHANGES.md`) once WPILib 2028 and its vendor libraries exist. Until then the active kit
(`materials/upgrade/`) is a dry run made from the 2027 template on both sides, and chapter.yml
keeps `startPasses`. (The 2026 → 2027 rehearsal that fed the port is in git history, commit
`6c30bc1`, `kits/2027/`; it isn't a kit any student meets.)
