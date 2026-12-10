# The robot log for chapter 1.7

`reference-robot-m1.wpilog` is **not a real robot log yet**. It's a **perturbed-sim stand-in**: the
course's own M1 reference self-test, recorded in the course simulator with an arm that differs from
the sim's (heavier, more friction, a lossy gearbox), because no physical course robot has been
recorded yet. The course author replaces it with a log from the real course robot once one exists.

Treat it as a robot log: use its `Arm/...` inputs, `Arm/SysIdState` and `SelfTest/Step`. (Being
recorded in sim, it also carries `World/...` truth keys and SIM metadata, which a real robot log
doesn't have; they show the same arm the inputs do.)

If you ran M1 on a real robot yourself, your own log is a better one to learn from: fit it the same
way. The grader checks your `sim-config.json` against this file.
