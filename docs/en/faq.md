# FAQ and troubleshooting

Look for your problem here first. If it isn't here, or the fix doesn't work, ask in the team
channel or add the `need help` label to your PR. If you think the course itself is wrong (a check,
a hint, a page, a translation), tell your mentor: it gets fixed for the next student too.

## Setup and building {#setup}

### The build fails with "Could not find or load main class", or says a folder has non-ASCII letters {#non-ascii}

A folder in the path has non-English letters, usually Hebrew: your repo's folder, your Windows
user folder, or Gradle's folder. Follow [the folder rules](setup.md#folders): clone into a plain
folder such as `C:\frc`, and if your Windows user name has Hebrew letters, set `GRADLE_USER_HOME`
to `C:\frc\gradle`. Then close every terminal and VS Code window, open them again, and run
`powershell -ExecutionPolicy Bypass -File scripts\check-setup.ps1` from the repo folder: it says
which folder is still the problem.

### The first build takes a long time {#slow-first-build}

The first build downloads WPILib, the vendor libraries and the course simulator, so it needs the
internet and can take several minutes. Later builds use the cache and take seconds. If it stops
with a network error, run it again.

### `gradlew` isn't recognized {#gradlew}

Run it from the repo folder (the one with `build.gradle` in it). In Windows PowerShell and in the
VS Code terminal write `.\gradlew.bat`; in `cmd` write `gradlew`; on macOS or Linux write
`./gradlew`.

### PowerShell says `Task '.1' not found` on `courseGrade` or `courseScenario` {#ps-chapter-flag}

Windows PowerShell splits `-Pchapter=0.1` at the dot into `-Pchapter=0` and `.1`. Put quotes around
the flag: `.\gradlew.bat courseGrade "-Pchapter=0.1"` (or `"-Pchapter=1.1"`).

### The checklist says the format check failed (Spotless) {#spotless}

Your code isn't in the course's format. Building on your computer formats it for you; or run
`.\gradlew.bat spotlessApply` (on macOS or Linux: `./gradlew spotlessApply`). Then commit the files
it changed and push. CI only checks the format, it never changes your code.

### AdvantageScope doesn't show the robot {#advantagescope}

- Is the simulation running? **WPILib: Simulate Robot Code** in VS Code, and wait until the Sim
  GUI window opens.
- In AdvantageScope: **File → Connect to Simulator**.
- In the **3D Field** tab, drag `RealOutputs/World/RobotPose3d` onto the **Poses** list (pick
  **Course Bot**), then drag `RealOutputs/World/ComponentPoses` onto that robot row in **Poses**
  so it attaches as components.
- If the robot is a plain box, run `.\scripts\setup-advantagescope.cmd` once, then close and reopen
  AdvantageScope. Chapter [0.1](chapters/ch0_1.md#task-1) has the steps.

### Nothing moves in sim when I press a button {#enable}

The robot has to be **enabled**: in the Sim GUI, set **Robot State** to **Teleoperated**. Check
that the Sim GUI sees your controller (drag it to **Joystick 0**), or drag **Keyboard 0** to
**Joystick 0** (open **DS → Keyboard 0 Settings** to map keys to buttons; in WPILib
{{ stack.year }}, buttons are 0-based and Right Bumper is button 10).

## Git and GitHub {#git}

### I can't see my repo, or `git clone` says "repository not found" {#no-repo}

Accept the invitation to the course's organization (it came by email, or open the organization's
page on GitHub while signed in). Check that Git is signed in with the same GitHub account your
mentor invited.

### My push to `main` was rejected {#push-main}

That's the repo's rules: `main` changes only through a PR. Move your work to a branch and push
that:

```
git switch -c ch1-2
git push -u origin ch1-2
```

Then open a PR from the branch. Your local `main` still has those commits too. While you're on the
new branch, `git branch -f main origin/main` puts your `main` back the way GitHub has it, without
touching your files.

### My PR changes a file it shouldn't {#extra-file}

The checklist lists files outside the chapter. Put each one back the way `main` has it:
[undo a mistake](git-guide.md#undo).

### The next chapter's files aren't in my branch {#new-materials}

They land on `main`, not on your branch. Start each chapter from a fresh `main`:
`git switch main`, `git pull`, then make the new branch ([git guide](git-guide.md#branch)).

## The grader {#grader}

### There's no checklist on my PR {#no-checklist}

The grader runs only on a PR, a minute or so after each push; a newer push cancels a run still in
progress. Look at the PR's **Checks** tab, or the repo's **Actions** tab, to see whether it's
running. If the build failed, the checklist says so and shows the compiler's message.

### It passes on my computer but fails on the PR {#local-vs-pr}

- Did you push? The grader checks what's on GitHub, not on your laptop.
- Real-time checks vary a little from run to run. If the number is close to the limit, your code
  is close to the edge: give it more margin. If the two runs disagree, the line says
  [grader unsure](how-it-works.md#grader-unsure) and doesn't block you.
- Use the seed from the checklist line to repeat that exact run: `-Pseed=3`.

### The public scenarios pass, but a hidden one fails {#hidden-fails}

The hidden scenarios change what the public ones keep fixed: boot position, timing, noise, faults.
The ✗ line says what was different ("arm booted at −30°"). Ask yourself what your code assumes
that this breaks. That's usually the lesson of the chapter.

### `/hint` says the next hint is locked {#hint-locked}

Hint 2 opens after the check has failed on 2 pushes, hint 3 after 3. Try a change, push, and
compare the new graph with the last one. Or add the `need help` label at any time.

### The regression line has a ✗ {#regression}

Something in this PR broke a milestone you'd already passed. The check blocks merge until you fix
it, so track it down while you still remember what you changed.

### "Grader unsure" {#unsure}

The check ran twice and the runs disagreed, or the machine running the grader paused in every
try. It doesn't count against you, and your mentor has been told. Carry on.

### "re-run: the machine paused" {#machine-paused}

The grader's machine paused while your check ran, so that run was thrown away and the scenario ran
again. The number on the line comes from a run that didn't pause. Nothing to do.

## Proofs and reviews {#proofs}

### How do I attach a graph? {#attach-graph}

Take a screenshot of the graph in AdvantageScope, or download the grader's graph from the
checklist, and drag the image into the proof section of the PR description while editing it.

### I got a `revise` label {#revise}

Your mentor thinks the proof is missing something: the comment says which of the
[three questions](how-it-works.md#proof). Edit the proof section of that merged PR's description.
No new PR, and you're never held back.

### I was asked to review a PR {#asked-to-review}

You've merged that chapter, so you know it. Follow the chapter's peer-review checklist and the
[peer review guide](peer-review.md): leave at least 2 comments on specific lines.

### Can I use ChatGPT, Copilot or Claude? {#ai}

To explain things, yes. To write the code under "You write", no. The
[AI-use rule](ai-use.md) has the details, and why.

## The course {#course}

### The Hebrew page says something different from the English {#hebrew}

The Hebrew pages are machine-translated and waiting for a human check. The English page is the
reference. Tell your mentor what was wrong, so it's fixed.

### I'm behind / I haven't pushed for a while {#behind}

Push what you have, even if it's red, and tell your mentor. Days on a chapter don't count against
you; the mentor page only flags them so your mentor knows to ask whether you need help.

### The next chapter "isn't published yet" {#not-built}

You're ahead of the course's build. Its materials arrive on `main` by themselves when they're
ready. Meanwhile: run a milestone on the robot, do the Pro chapter if your team has Pro, or review
a teammate's PR.

### Do I need the real robot? {#robot}

No. Everything is graded in simulation. Running a milestone on the real robot is optional and earns
an "on robot" mark ([robot-side guide](robot-side.md)).
