<!-- courseauto:quiz robot-prep -->
# Robot prep quiz

Read the "Robot-side guide" page on the course site first.
Then answer here: **tick exactly one box per question** by changing `[ ]` to `[x]`, commit, and
open your Robot prep PR. Don't change the questions or the `<!-- q1:a -->` markers at the end of
each line: the grader reads them. Answer in this file or in `quiz.he.md` (Hebrew), not both.

## 1. You need to reach inside the robot to fix a loose wire. What do you do first?

- [ ] Disable the robot from the Driver Station. <!-- q1:a -->
- [x] Turn off the main breaker and unplug the battery. <!-- q1:b -->
- [ ] Press Space on the Driver Station. <!-- q1:c -->
- [ ] Ask the spotter to keep an eye on the robot. <!-- q1:d -->

## 2. The robot is off and you want to reach under the elevator. What's true?

- [ ] It's safe: with no power, nothing on the robot can move. <!-- q2:a -->
- [ ] It's safe once the breakers have cooled down. <!-- q2:b -->
- [x] The carriage can drop and the arm can fall without power: lower them to their stops or support them first, and never put a hand under the carriage. <!-- q2:c -->

## 3. What is the spotter's job while the robot is enabled?

- [x] To watch the robot and shout "stop!", and nothing else: they don't hold the laptop or touch the robot. <!-- q3:a -->
- [ ] To hold the laptop so the driver can watch the robot. <!-- q3:b -->
- [ ] To hold the robot still while it runs. <!-- q3:c -->

## 4. The arm starts moving the wrong way while you test. What do you do?

- [x] Disable straight away (Enter), then work out why. <!-- q4:a -->
- [ ] Let it reach its hard stop, then disable. <!-- q4:b -->
- [ ] Change the code while it runs and deploy again. <!-- q4:c -->

## 5. What does Space do on the Driver Station?

- [ ] It enables the robot. <!-- q5:a -->
- [x] It disables the robot until you press Enter. <!-- q5:b -->
- [ ] It's the emergency stop: the robot stays disabled until the robot controller is restarted. <!-- q5:c -->

## 6. Several CAN devices disappear from Phoenix Tuner at the same time. Where do you look first?

- [ ] At the CAN IDs in the code. <!-- q6:a -->
- [x] At the wiring just before the first device that's missing in the chain. <!-- q6:b -->
- [ ] At each missing device's firmware version. <!-- q6:c -->

## 7. You add a new CTRE motor controller to the robot. How do you give it its ID?

- [ ] Plug in all the new devices, then set their IDs in Tuner. <!-- q7:a -->
- [ ] Nothing to do: every device comes with the ID it needs. <!-- q7:b -->
- [x] It comes with ID 0: add new devices to the bus one at a time and give each its ID from the robot's CAN ID table before you plug in the next. <!-- q7:c -->

## 8. A breaker keeps tripping when the arm runs. What do you do?

- [x] Disable, find out why from the current in the log (often a mechanism stalled on a stop), and fix that. <!-- q8:a -->
- [ ] Put in a bigger breaker. <!-- q8:b -->
- [ ] Keep running: breakers reset themselves. <!-- q8:c -->

## 9. Which robot run earns a milestone's "on robot" mark?

- [ ] Any run, from any branch, as long as the self-test finishes. <!-- q9:a -->
- [x] A run of a commit on your `main`, built with no uncommitted changes. <!-- q9:b -->
- [ ] The last code deployed to the robot, whoever deployed it. <!-- q9:c -->
