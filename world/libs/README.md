# maple-sim for WPILib 2027 (world v3's drivetrain)

`maplesim-java-0.4.0-beta-wpilib2027a8.jar` is maple-sim built from source for WPILib
2027.0.0-alpha-8. maple-sim has **no release for WPILib 2027** (its newest, v0.4.0-beta, is built
on 2026.2.1, and 2026 jars don't load on 2027: every WPILib package moved from `edu.wpi.first` to
`org.wpilib`). The source is the open port PR
[Shenzhen-Robotics-Alliance/maple-sim#163](https://github.com/Shenzhen-Robotics-Alliance/maple-sim/pull/163)
("Port to WPILib 2027.0.0-alpha-7"; its head also moves the build to alpha-8):

| | |
|---|---|
| repo | https://github.com/Grim-Raid/maple-sim (branch `wpilib-2027-alpha-7`) |
| commit | `010480056b7e5144e341fd826ac2e75a1666d84b` ("Port the Gradle build to WPILib 2027.0.0-alpha-8") |
| built with | its own Gradle wrapper (9.4.1), GradleRIO 2027.0.0-alpha-8, WPILib's JDK 25.0.4.1 |
| command | `cd project && ./gradlew jar -x spotlessCheck -x spotlessApply` → `build/libs/project.jar` |
| license | MIT (`LICENSE-maple-sim.md`, copied from the repo) |

Rebuild it with `python tools/build_maplesim.py` (clones, checks out the commit, builds, copies the
jar here). `world/build.gradle` compiles against this jar and packs its classes into the world jar,
so robot projects get maple-sim through `frccourse:world` and need no maple-sim vendordep.

**Replace it** with the official artifact as soon as maple-sim publishes a 2027 release: put its
Maven repo and `org.ironmaple:maplesim-java:<version>` back in `world/build.gradle` (as the 2026
build had it), delete this folder, and rerun `MapleSimDriveTest` and `tools/devtest_drive_vision.py`.
