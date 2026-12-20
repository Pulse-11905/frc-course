# Git guide

The short version of what chapter [0.1](chapters/ch0_1.md) needs, and what you'll use in every
chapter after it. The commands work in the VS Code terminal. VS Code's **Source Control** panel
(`Ctrl+Shift+G`) does the same things with buttons.

## Start a chapter on a branch {#branch}

Never work on `main`. The course bot commits each chapter's files there, and your repo only
accepts changes to `main` through a PR.

```
git switch main
git pull
git switch -c ch1-2
```

`git pull` first, so your branch starts from the newest `main`, with this chapter's files in it.
Name the branch after the chapter.

## Small commits {#commits}

A commit is one change you could describe in one line. A task is usually one to three commits.

```
git status                      # what changed?
git diff                        # the changes themselves
git add src/main/java/frc/robot/subsystems/arm/ArmIOTalonFX.java
git commit -m "Set arm gear ratio and inversion"
git push                        # the first time: git push -u origin ch1-2
```

`git add` only the files that belong to this change. `git add .` is how unrelated edits sneak into
a PR. Check `git status` before every commit.

Before you push, format the code, because the grader checks formatting first (in Windows PowerShell;
on macOS or Linux use `./gradlew spotlessApply`):

```
.\gradlew.bat spotlessApply
```

## Commit messages {#messages}

- **The subject says what the commit does, as a command:** "Add indexer run command",
  not "added stuff" or "fixed".
- **72 characters at most** in the subject, no full stop at the end.
- **One change per commit.** If the subject needs "and" to join two unrelated things, make it two
  commits.
- **Need to say why?** Leave a blank line after the subject and write a short body.

```
Limit arm stator current to 40 A

The arm pulled over 100 A when it hit the hard stop in the stall
scenario. 40 A still holds it against gravity at full extension.
```

The grader checks your commit messages against this guide, starting in chapter 0.1.

## Undo a mistake {#undo}

**A file you changed by accident, not committed yet:**

```
git restore path/to/File.java
```

This throws away your changes to that file. It can't be undone, so look at `git diff` first.

**A file you changed and already committed on your branch**, which the PR shouldn't touch. Put it
back the way `main` has it, then commit that:

```
git restore --source=main path/to/File.java
git commit -m "Restore File.java" path/to/File.java
```

This is what the checklist's "restore this file" note asks for.

**A whole commit that was wrong, already pushed:**

```
git log --oneline               # find the commit's id, such as 3f2a9c1
git revert 3f2a9c1
```

`git revert` makes a new commit that undoes the old one. Your history stays honest, and nothing
you've pushed is rewritten. Don't use `git push --force` in this course.

## Open a pull request {#pr}

1. Push your branch. GitHub shows a **Compare & pull request** button on your repo's page.
2. The PR template is filled in for you. Keep its structure and leave the `<!-- courseauto:... -->`
   comment lines untouched: the pain checkboxes (when the chapter has them), the proof section and
   the AI-use checkbox are read by the grader. Tick a box by changing `- [ ]` to `- [x]`.
3. Open it as a **draft** while you work: click the small dropdown arrow next to **Create pull
   request** and choose **Create draft pull request**. The grader runs the public scenarios on
   every push.
4. When every line is green, click **Ready for review**. The hidden scenarios run then.
5. When they're green and the proof is written, click **Merge pull request** (a merge commit, which
   keeps your commits on `main`). The next chapter arrives on `main`.

## Answer review notes {#review}

The grader's checklist and your reviewers leave notes. Answer each one:

- **Fix it in a new commit**, and push. Don't rewrite old commits.
- **Reply to the comment** to say what you did, or why you think it's fine as it is. A reason is
  a fine answer.
- If a note makes no sense to you, ask in the comment. That's what it's for.

## Working on a shared team repo {#team-git}

In this course you work alone in `<you>-robot`. During build season, 4–7 programmers share **one**
robot repository and merge branches into `main` every day. Two habits prevent almost every season
Git emergency:

**1. Sync your branch with `main` before opening (or updating) a PR:**

```powershell
git fetch origin
git merge origin/main
```

Do this often on long-lived branches so your branch stays close to `main`.

**2. Resolve a merge conflict calmly (never delete someone else's code blindly):**

When two branches edit the same lines (usually `RobotContainer.java` or `Constants.java`), Git
pauses the merge and marks the conflicting lines with `<<<<<<<`, `=======`, and `>>>>>>>`:

1. Open the conflicted file in VS Code (it highlights **Current Change** vs **Incoming Change** and
   lets you keep one or **Accept Both Changes**).
2. Remove all `<<<<<<<` / `=======` / `>>>>>>>` markers and make sure the combined code makes sense.
3. Build and test (`.\gradlew.bat test`) to verify the merged code compiles and passes.
4. Finish the merge commit and push:

```powershell
git add <resolved-file>
git commit
git push
```
