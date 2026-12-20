# Robot-side guide

Everything in this course works in simulation. This page is for when you take your code to the
**real** course robot: for a milestone's optional robot run, or just to see it move. It's also the
reading for the [Robot prep](chapters/robot_prep.md) chapter.

A real robot can hurt people. An arm swings with the force of a 60 : 1 gearbox, an elevator drops
when it loses power, and a flywheel at 4000 rpm throws whatever touches it. Read the safety part
first, every time you're new to a robot.

This page is written for the {{ stack.year }} control system: the **SystemCore** robot controller
(it replaces the roboRIO) and the {{ stack.year }} Driver Station. Both are pre-release while the
course is on WPILib {{ stack.wpilib }}: where a detail below hasn't been checked on a SystemCore
robot yet, it says **Author to confirm**.

## Safety first {#safety}

### The rules {#rules}

- **Safety glasses on**, for everyone near the robot, whenever it has a battery in it.
- **Never work on a robot that has power.** Before you put your hands inside it, turn off the
  **main breaker** (press its red button) and unplug the battery.
- **Mechanisms move without power, too.** The elevator can drop and the arm can fall when the
  robot turns off. Support them, or lower them to their stops, before you reach underneath. Never
  put a hand under the elevator carriage.
- **Only run code from `main`** that has passed its chapter in sim. The grader already checked it
  against the robot's limits.
- **A mentor's OK** before the first time you enable a robot, and whenever you're unsure.

### Before you enable {#before-enable}

Go through this every time:

1. **Battery:** charged (above about 12.5 V with the robot off), strapped down, connector firmly
   in.
2. **Robot:** wheels off the ground on blocks, unless the test is driving. Arm stowed and resting,
   elevator at the bottom. Nothing loose on the robot or in the shooter.
3. **Area:** clear. Nobody within reach of the arm, the elevator, the shooter or the bumpers. For
   a driving test, the whole area the robot could reach is clear.
4. **Spotter:** a second person whose only job is to watch the robot and shout "stop!". They don't
   hold the laptop and don't touch the robot.
5. **You at the Driver Station know the two keys:**
    - **Enter disables** the robot. Use it for anything unexpected.
    - **Space is the emergency stop.** It disables the robot until the robot controller is restarted. Use
      it when something is wrong and getting worse.

    Keep one hand near them the whole time the robot is enabled.
6. **Say "enabling!" out loud**, wait for the spotter to say "clear", then enable.

### While it's enabled {#while-enabled}

- Watch the robot, not the laptop.
- **Disable first, think second.** Any surprise (a wrong direction, a noise, a smell, a mechanism
  hitting its stop) means Enter, straight away. A disabled robot is never the wrong call.
- Disable before anyone walks up to the robot, even "just for a second".
- If the robot won't disable from the Driver Station, press Space. If that fails too, the
  spotter cuts power at the main breaker, but only if they can reach it without getting near a
  moving mechanism.

## CAN wiring and IDs {#can}

All the course robot's motor controllers and sensors talk over **CAN**: one pair of wires that
runs from device to device, like a chain.

- **Two wires: yellow is CAN High, green is CAN Low.** They're twisted together and go from the
  robot controller through every device, one after another. Yellow always connects to yellow, green to
  green.
- **The chain needs a 120 Ω terminator at each end.** **Author to confirm** whether SystemCore's
  CAN port terminates its end, as the roboRIO's did.
  The far end needs one too: often the PDH (check its termination setting), or a separate
  terminator. **Author to confirm:** where the course robot's far-end termination is, and how the
  PDH's is set.
- **A break in the chain hides every device after it.** If a group of devices disappears at once,
  look at the connection just before the first one that's missing. Loose crimps and connectors
  pulled by a moving mechanism are the usual causes.
- **Every device has an ID.** The course robot's IDs are in the
  [CAN ID table](robot.md#can-ids). They're unique across the whole robot, even between devices of
  different types. Your code finds each device by its ID, so a wrong ID means your code talks to
  the wrong motor, or to nothing.

## Phoenix Tuner X {#tuner}

Phoenix Tuner X is CTRE's app for setting up its devices. Install it from the Microsoft Store (or
CTRE's site) on the laptop you use with the robot. It talks to the devices through the robot
program running on the robot controller; when no robot program is running, Tuner can start a temporary
diagnostic server for you.

Connect the laptop to the robot (USB, Ethernet or the robot's Wi-Fi), open Tuner and pick the
robot. The **Devices** page lists every CTRE device it can see.

### Check the devices {#tuner-devices}

- **Every device in the [CAN ID table](robot.md#can-ids) should be listed**, once. A missing
  device is usually wiring (see above). Two devices with the same ID show as a conflict.
- **Blink** a device to find it on the robot: its LED flashes. Use this to check that ID 21 really
  is the arm motor.

### Set IDs {#tuner-ids}

New CTRE devices come with ID 0. **Add new devices to the bus one at a time,** and give each its
ID from the table before you plug in the next. Two devices with the same ID can't be told apart.

### Firmware {#tuner-firmware}

Every device needs the **{{ stack.year }} Phoenix 6 firmware**, to match the Phoenix 6 {{ stack.phoenix }} library in your
repo. Tuner shows each device's firmware version and can update one device or many at once (field
upgrade). Don't update firmware with the robot enabled.

### Self-test {#tuner-self-test}

The **Self-Test Snapshot** for a device shows what it reports right now: position, velocity,
current, temperature, and any **faults** (such as undervoltage or a hardware fault). Run it on any
device that behaves oddly, before you change code.

For the arm's CANcoder, compare what it reports with the arm's real angle. On the course robot the
magnet offset is in the [robot spec](robot.md#arm). A different robot will have its own: write it
down and tell your mentor.

### Driving a motor from Tuner {#tuner-control}

Tuner can run a motor directly (its control page). Treat this exactly like enabling the robot:
the [safety checklist](#before-enable) applies, and the robot must be enabled from the Driver
Station for the motor to move.

## Breakers and the PDH {#power}

Power goes from the battery, through the **main breaker** (120 A; it's also the robot's on/off
switch), to the **PDH** (REV's Power Distribution Hub). **Author to confirm** the course robot's
power hardware (main breaker rating, PDH rather than another distribution board). The PDH splits it into channels, each
protected by its own breaker or fuse.

- **Each motor controller has its own channel and breaker:** 40 A for each Kraken. **Author to
  confirm** against the course robot's wiring.
- **Small devices** (CANcoders, the Pigeon 2, the CANrange, the CANdle, the radio and the camera
  coprocessor) are powered from smaller breakers or fuses, as your robot's wiring diagram shows.
- **Breakers reset themselves** after they cool down. A breaker that keeps tripping is telling
  you something: usually a mechanism stalled against a stop, pulling far more current than it
  should. Disable, find out why (the current in the log), and fix that. Never swap in a bigger
  breaker.
- **Low battery voltage** (a "brownout") makes the robot turn things off to protect itself. If the
  log shows the voltage dipping under about 7 V, swap the battery before you blame the code.

## Tuner X Swerve Project Generator {#tuner-x-swerve}

In the course, the swerve base (`TunerConstants`, `Drive`, `ModuleIOTalonFX`) is already generated
for you. On a real season robot, you generate it once with **Phoenix Tuner X → Swerve Project
Generator**:

1. Put the robot on blocks so all four wheels spin freely, and confirm all 8 TalonFXs, 4 CANcoders,
   and the Pigeon 2 appear on the CAN bus with unique IDs and matching firmware.
2. In Tuner X, enter the wheel radius, gear ratios, and module positions, then align all four wheels
   straight forward (bevel gears facing the same side) to record the CANcoder magnet offsets.
3. Run the guided azimuth and drive verification tests in Tuner X and export `TunerConstants.java`
   into the robot project (wrapped by AdvantageKit's TalonFX swerve template, just like the course
   template).

## Driver Station, Radio (VH-109) & FMS Pit Checklist {#ds-radio-fms}

Many "code bugs" in the pit are actually networking or Driver Station issues:

- **Radio & networking:** Program the VH-109 radio with the official FRC Radio Configuration
  Utility for your team number. In the pit, connect to the robot's 6 GHz / 2.4 GHz SSID (or
  Ethernet) and verify **Communications** turns green in the Driver Station. If it stays red, check
  Windows firewall rules, disable secondary Wi-Fi/VPN adapters, and verify DHCP / static IP
  (`10.TE.AM.x`).
- **FMS vs. Practice:** On the real field, the **FMS** (Field Management System) overrides your
  Driver Station alliance color and drives the Autonomous → Teleop transition automatically. Always
  read alliance from WPILib's `MatchState.getAlliance()` (never hardcode Blue/Red) and test a full
  timed Practice match in the Driver Station before your first qualification match.
- **DS Log Viewer:** Every match automatically records a Driver Station `.dslog` (battery voltage,
  CAN utilization, packet loss, brownouts, joystick disconnects). Open it after any weird match
  before changing robot code.

## Match Fallbacks: Brownouts & Gyro Loss {#match-fallbacks}

- **Brownouts:** A weak battery or un-limited stall current pulls battery voltage down until the
  controller browns out subsystems. Prevent brownouts with proper stator/supply current limits
  (Phase 1 & 3), and after a match always check the `.dslog` voltage trace alongside the `.wpilog`.
- **Gyro-loss fallback:** Field-relative driving depends on the Pigeon 2. Always bind a driver
  override button (e.g. a toggle or hold) to switch temporarily to **robot-relative** driving if
  the gyro disconnects or resets mid-match—and log a persistent `Alert` when the gyro disconnects.

## Running a milestone on the robot {#milestone}

Every milestone (M1–M4) is a self-test command. It must pass in sim to move on. Running it on the
robot is **optional**, can happen any time later, and earns the milestone an **"on robot"** mark.

### 1. Get the right code {#run-code}

The grader accepts a robot run only if the log shows the robot ran **a commit on your `main`**,
built **clean** (no uncommitted changes).

```
git switch main
git pull
git status          # must say: nothing to commit, working tree clean
```

If `git status` lists any changed file, commit it on a branch or restore it first. A run from a
branch or with local changes won't count.

### 2. Deploy and run {#run-deploy}

1. Plug a USB stick into the robot controller. AdvantageKit writes the log there. **Author to confirm**
   where the course robot's code writes its logs (the template's `Robot` sets the REAL-mode log
   folder).
2. Connect to the robot and deploy: `Ctrl+Shift+P` → **WPILib: Deploy Robot Code**.
3. Set the robot up as the milestone's page describes (on blocks, on carpet, or on the course
   field), and go through the [safety checklist](#before-enable).
4. Start the self-test as the milestone's page says, and watch it the whole way through. Disable
   on anything unexpected; you can always run it again.
5. Disable when it's done.

### 3. Get the log {#run-log}

In AdvantageScope: **File → Download Logs…**, connect to the robot, and download the newest log.
Open it once to check it's the right run. Then zip it (right-click → **Compress to ZIP file**).
A self-test log is far below GitHub's 25 MB attachment limit.

### 4. File the "Robot run" issue {#run-issue}

1. In your repo, go to **Issues → New issue** and choose **Robot run**.
2. Pick the milestone, fill in the form and attach the zip.
3. Submit. A workflow downloads the log and checks it: REAL mode, the commit is on your `main`, the
   build was clean. Then it runs the milestone's behavior checks, with looser limits than in sim.
4. It comments the result on the issue. On a pass, it adds the label `on-robot:M1` (or M2, M3,
   M4), and your mentor's page shows the mark.

If it doesn't pass, the comment says which check and why. Fix what it points to (often the setup,
not the code), run again, and file a new Robot run issue with the new log.
