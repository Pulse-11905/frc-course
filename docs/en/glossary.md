# Glossary

The words this course uses, each in a sentence or two. Chapter pages explain each one properly the
first time it comes up; this page is for when you meet it again and want a reminder. The Hebrew
version of this page (language menu, at the top) gives the Hebrew word the course uses for each.

## The course {#course}

- **Chapter:** one unit of the course, done as one pull request. The
  [course map](course-map.md) lists all of them.
- **Task:** a step inside a chapter, numbered (task 1, task 2, ...). A chapter's tasks are commits
  on one branch, not separate PRs.
- **The pain:** the first task of a chapter, where you run something and see the problem
  yourself before you learn the tool that fixes it.
- **You write / given:** every chapter page says exactly which code you write. Everything else is
  given. The [AI-use rule](ai-use.md) protects the "you write" part.
- **Grader:** the program that runs your code in the simulator on every push and posts the
  checklist. It runs in your repo, on GitHub Actions.
- **Check:** one thing the grader measures, with a limit. `1.2.2-hold` is the arm's error while
  holding its targets, at most `1.0°`. Its id is the chapter, the task and a name.
- **Checklist:** the grader's comment on your PR, one line per check, updated on every push.
- **Scenario:** a scripted run in the simulator: boot the robot, press buttons, inject a fault, for
  a set time. Checks measure what happened in a scenario.
- **Public / hidden scenarios:** public ones run on every push, and you can run them yourself.
  Hidden ones run when the PR is Ready for review: the same checks with other seeds, boot
  positions, noise and faults.
- **Seed:** the number that fixes a scenario's random choices, so the same seed gives the same
  run. The checklist shows it; `-Pseed=3` repeats it on your computer.
- **Real-time check:** a check whose run includes Phoenix's motor control running in real time, so
  its number varies a little from run to run.
- **Grader unsure:** a real-time check whose two runs disagreed. It never counts against you; your
  mentor looks at it.
- **Hint:** a nudge on a failing check, asked for with `/hint N`. Three per check, more specific
  each time, never code. See [hints](how-it-works.md#hints).
- **Proof:** a graph from your own run plus your explanation of what it shows and why, in the PR
  description. See [what a proof is](how-it-works.md#proof).
- **Rubric:** the three questions every proof is read with: right signals? what differs and why?
  anything unexplained?
- **Milestone (M1–M4):** a chapter whose task is a self-test command for everything so far. Must
  pass in sim; on the robot it's optional.
- **On-robot mark:** the `on-robot:M1` (M2, ...) label, added when a milestone's self-test log
  from the real robot passes.
- **Regression line:** a checklist line that reruns the last milestone you passed, so a change that
  breaks earlier work shows up straight away.
- **Check-in:** a short conversation with your mentor at each milestone, explaining one line or graph from
  your merged PRs.
- **Mentor page:** the page your mentor reads: where each student is, for how long, hints used,
  flags. It only sees what's pushed.
- **`course.yml`:** the settings file in your repo: your name, your language, Phoenix Pro.
- **Course world / course robot:** the simulator's model of the [course robot](robot.md) and the
  course field. Its log keys start with `World/`: that's the truth your code is checked against.

## Git and GitHub {#git}

- **Repo (repository):** a project folder with its full history. Yours is `<you>-robot`.
- **Commit:** one saved change, with a message that says what it does
  ([commit messages](git-guide.md#messages)).
- **Branch:** a line of commits separate from `main`. One per chapter.
- **`main`:** the main branch. Changes reach it only through a merged PR.
- **Push / pull:** send your commits to GitHub / get new commits from it.
- **Pull request (PR):** a request to merge a branch into `main`, where the grader, reviewers and
  your mentor comment.
- **Merge:** bring a PR's commits into `main`. In this course, merging unlocks the next chapter.
- **Revert:** a new commit that undoes an earlier one ([undo a mistake](git-guide.md#undo)).
- **Review:** reading someone's PR and commenting on specific lines. See the
  [peer review guide](peer-review.md).
- **Label:** a tag on a PR: `need help`, `revise`, `on-robot:M1`, ...
- **CI (continuous integration):** checks that run on every push: here, the build, the format
  check and the grader.
- **Spotless:** the code formatter. `.\gradlew.bat spotlessApply` (`./gradlew spotlessApply` on
  macOS/Linux) formats your code; CI fails a PR whose format is off.

## Robot code {#robot-code}

- **Subsystem:** the code for one mechanism (the arm, the elevator), which owns its motors.
- **Command:** an action the robot runs, which requires subsystems. A **command factory** is a
  method that builds and returns a new command.
- **Trigger / binding:** a trigger is a condition (a button, a sensor); a binding connects it to a
  command (`whileTrue`, `onTrue`).
- **Composition:** building bigger commands from smaller ones: sequence, parallel, deadline, race.
  Chapter [2.1](chapters/ch2_1.md).
- **State machine:** code that is always in exactly one named state and moves between states by
  rules. Chapter [2.3](chapters/ch2_3.md).
- **Superstructure:** the code that coordinates several mechanisms so they never collide.
  Chapter [2.4](chapters/ch2_4.md).
- **IO layer:** the part of a subsystem that talks to hardware, behind an interface, so the same
  logic runs on the real robot, in sim, and in replay. Chapter [1.3](chapters/ch1_3.md).
- **Interface, annotation, enum, record, generics:** Java ideas, each taught inside the task that
  first needs it ([interfaces](chapters/ch1_3.md#java-interfaces),
  [annotations](chapters/ch1_3.md#java-annotations)).
- **Mode (REAL / SIM / REPLAY):** what the robot program is running against: the real robot, the
  simulator, or a log.

## Devices and control {#control}

- **TalonFX, Kraken:** the motor controller and the motor on the course robot's mechanisms.
- **CANcoder:** an absolute encoder: it knows its angle when the robot boots. Chapter
  [1.4](chapters/ch1_4.md).
- **CAN bus, CAN ID:** the wire the devices talk on, and each device's number on it
  ([CAN IDs](robot.md#can-ids)).
- **Configuration (config):** a device's settings, written once as data (gear ratio, inversion,
  current limits). Chapter [1.1](chapters/ch1_1.md).
- **Gear ratio / sensor-to-mechanism ratio:** how many motor turns make one mechanism turn.
- **Inversion:** which way counts as positive. The course's rule: positive is up.
- **Neutral mode (brake / coast):** what the motor does when it isn't driven: resists motion, or
  spins freely.
- **Stator current / supply current:** the current in the motor's windings (torque and heat) / the
  current drawn from the battery.
- **Current limit:** a cap on current that protects the motor, the breakers and the battery.
- **Status signal:** a value a Phoenix device reports, such as position or current, refreshed
  together with `refreshAll`.
- **Setpoint:** where you want the mechanism to be.
- **Closed loop:** control that measures the error from the setpoint and corrects it. **PID** is
  the usual kind: kP for the error, kI for its sum, kD for its rate of change.
- **Feedforward:** the voltage you know you'll need before there's any error: **kG** holds against
  gravity, **kS** overcomes friction, **kV** keeps it moving, **kA** accelerates it.
- **Slot:** one set of gains stored on the motor controller (Slot 0, 1, 2).
- **Motion Magic:** Phoenix's motion profile: the Talon plans a smooth move with a cruise velocity
  and an acceleration, and follows it. Chapter [1.2](chapters/ch1_2.md#motion-magic).
- **Homing:** finding a mechanism's zero at boot, for example by driving gently into a hard stop.
  Chapter [1.4](chapters/ch1_4.md).
- **Hard stop / soft limit:** the physical end of travel / a limit in code that stops the motor
  before it, valid only once the mechanism is homed.
- **Follower:** a motor that copies another motor's output. The elevator's second motor is an
  opposed follower: it turns the other way. Chapter [1.4](chapters/ch1_4.md).
- **Stall:** a motor pushing but not turning; or, in 1.2, the robot's main loop freezing for a
  moment.
- **SysId:** WPILib's tool that measures a mechanism's feedforward gains from test runs.
  Chapter [1.5](chapters/ch1_5.md).
- **Phoenix Pro, FOC, fused CANcoder:** paid Phoenix features. The core course doesn't use them;
  the [Pro chapter](chapters/pro.md) does.
- **Swerve, odometry, pose:** the drivetrain where each wheel steers; the estimate of where the
  robot is from its wheels and gyro; that position and heading on the field.
- **Pose estimator, AprilTag:** code that blends odometry with camera sightings of AprilTags (the
  square markers on the field). Chapter [4.1](chapters/ch4_1.md).

## Logs and tools {#tools}

- **Log:** a file (`.wpilog`) with every value the robot recorded, over time.
- **Log key:** a value's name in the log, such as `Arm/PositionDegrees`. Keys are case-sensitive
  and stay in English.
- **AdvantageScope:** the app for viewing logs and the live robot: graphs, the 3D field.
- **AdvantageKit:** the logging library the robot project uses: it records every input, which
  makes replay possible.
- **Replay:** running your code again on a log's recorded inputs, to see what it decided and why.
  Chapter [1.3](chapters/ch1_3.md).
- **Phoenix Tuner X:** CTRE's app for setting up and testing devices on the real robot
  ([robot-side guide](robot-side.md#tuner)).
- **Gradle, `.\gradlew.bat`:** the build tool, and the script that runs it in your repo
  (`gradlew` in Windows `cmd`, `./gradlew` on macOS/Linux).
- **Deploy:** send your robot code to the real robot. (In chapters 1.1–1.2, `deploy()` is also the
  arm command that lowers it.)
- **Enable / disable:** let the robot's motors move / stop them all. In sim you enable from the
  Sim GUI.
