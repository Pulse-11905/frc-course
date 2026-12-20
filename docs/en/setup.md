# Setup

Do this **once**, before chapter 0.1. Most of it is downloads, so start the
WPILib installer first and read on while it runs.

The course is built on the **{{ stack.year }}** FRC software: WPILib {{ stack.wpilib }}, Phoenix 6
({{ stack.phoenix }}) and AdvantageKit {{ stack.advantagekit }}, for the SystemCore robot controller.
These are **pre-release** versions: the course moves to each newer {{ stack.year }} release as it
comes out, the kind of upgrade the last chapter, [5.4 Season upgrade](chapters/ch5_4.md), teaches
you to do. If you finished basicsim26 on this computer, you still need this WPILib: it installs
next to the 2026 one. Check each step anyway.

## What you need {#need}

- **A computer:** Windows 10 or 11 is what the course is tested on, and this page is written for
  it. macOS and Linux work too; where a step differs, the WPILib guide says how.
- **At least 10 GB of free disk space** for WPILib, the Gradle cache and your repo.
- **A GitHub account,** and the invitation to the course's GitHub organization that your mentor
  sent (check your email). **Accept it first:** your repo isn't visible to you until you do.
- **An Xbox-style controller** helps in later chapters (3.2 especially), but isn't needed to start.

## 1. Install WPILib {{ stack.wpilib }} {#wpilib}

Download the **WPILib {{ stack.wpilib }}** installer (a pre-release: it is on the
[WPILib releases page](https://github.com/wpilibsuite/allwpilib/releases), not on the main download
page) and follow the [WPILib installation guide](https://docs.wpilib.org/en/stable/docs/zero-to-robot/step-2/wpilib-setup.html).
On a standard 64-bit Windows laptop, download the **`WPILib_Windows-{{ stack.wpilib }}.iso`** asset
(not Arm64), double-click the `.iso` file to open it, and run `WPILibInstaller.exe` inside.
Choose **Everything** and **Install for this user**. It installs:

- **WPILib VS Code**, a VS Code with the WPILib extension and Java already set up. Look for the red
  **W** icon named **`{{ stack.year }} WPILib VS Code`** in the Start menu or on your desktop — use
  this one for the course, not the plain blue VS Code icon if you have one;
- **Java** (the JDK the robot code is built with);
- **AdvantageScope**, the log viewer you use in every chapter.

## 2. Install Git and sign in to GitHub {#git}

1. Install **Git for Windows** ([GitHub's guide](https://docs.github.com/en/get-started/getting-started-with-git/set-up-git)).
   The defaults are fine.
2. Open **Windows PowerShell** (Start → type `PowerShell`; if a window was already open before you
   installed Git, open a new one so it finds `git`) and tell Git who you are, once (the name and
   email your commits will show):

    ```
    git config --global user.name "Your Name"
    git config --global user.email "you@example.com"
    ```

3. The first time you clone or push, Git opens a browser window to sign in to GitHub. Sign in
   with the account your mentor invited.

## 3. The folder rules (Windows) {#folders}

**Java, Gradle and the robot's native libraries can't load from a folder whose path has
non-English letters in it**, Hebrew included. The build fails with errors that don't say why, such
as `Could not find or load main class`. Two rules prevent it.

### Keep the repo in an English-only path {#ascii-path}

Make a folder with a short, English-only path and no spaces, such as `C:\frc`, and clone into it in
chapter 0.1. Not your Desktop or Documents if your Windows user name has Hebrew letters: those live
under `C:\Users\<your user name>\`.

### If your Windows user name has Hebrew letters: `GRADLE_USER_HOME` {#gradle-user-home}

Gradle keeps its cache (everything it downloads) in your user folder by default. If that folder's
path has Hebrew letters, move the cache to an English-only folder:

1. Open **Start**, type **environment**, and choose **Edit environment variables for your
   account**.
2. Under **User variables**, click **New...**.
3. Variable name: `GRADLE_USER_HOME`. Variable value: `C:\frc\gradle`. Click **OK**, then **OK**.
4. **Close every terminal and VS Code window**, and open them again: programs only see a new
   variable after they restart.
5. Check it, in a new PowerShell window:

    ```
    echo $env:GRADLE_USER_HOME
    ```

    It should print `C:\frc\gradle`.

Not sure whether your user name has Hebrew letters? Open PowerShell and run `echo $env:USERPROFILE`.
Chapter 0.1 also runs a check script (`scripts\check-setup.ps1`) that looks at all three folders
and says exactly what to change, and every build runs the same check (`checkSetup`).

## 4. Phoenix Tuner X (only for the real robot) {#tuner}

You don't need it for the simulator. Before you work on the real robot, install
**Phoenix Tuner X** from the Microsoft Store; the [robot-side guide](robot-side.md#tuner) says
what it's for.

## 5. Check your `course.yml` {#course-yml}

Once you've cloned your repo in chapter 0.1, open `course.yml` at its top. Your mentor's script
wrote it:

- `name`: your name, as your mentor's page shows it;
- `language`: `en` or `he`, the language of the grader's comments and hints;
- `pro`: `true` only if your team has Phoenix Pro.

If something is wrong, ask your mentor to update it on `main` (don't edit `course.yml` in your
chapter 0.1 PR — the grader flags any file outside the chapter).

## You're ready {#ready}

- [ ] I accepted the invitation to the course's organization and can see my `<you>-robot` repo.
- [ ] WPILib {{ stack.wpilib }} is installed, and I open the course in **WPILib VS Code**.
- [ ] Git knows my name and email.
- [ ] I have an English-only folder such as `C:\frc` for the repo.
- [ ] If my Windows user name has Hebrew letters, `GRADLE_USER_HOME` is set to `C:\frc\gradle`.

Now go to [chapter 0.1](chapters/ch0_1.md#task-1): its first task clones your repo, runs the setup
check, builds the project and shows the course robot in the simulator. If something goes wrong,
look in [FAQ and troubleshooting](faq.md#setup).
