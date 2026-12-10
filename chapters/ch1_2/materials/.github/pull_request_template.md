<!-- courseauto:chapter=1.2 -->
## 1.2 — Control on the motor

Fill this in as you go. The grader reads the boxes and the proof section; the words are for you, your reviewer and the mentor.

### Task 1 — Feel it: the loop on the main controller: what did you see?
<!-- courseauto:pain task=1 -->
- [ ] with no stalls, the arm settles a little below 45° and stays there <!-- pain:sag required -->
- [ ] when the loop stalls during a move, the arm overshoots its goal or bounces <!-- pain:stall required -->
- [ ] during a stall the voltage stays frozen at its last value <!-- pain:voltage required -->
- [ ] something else (write it in your notes) <!-- pain:other -->

Notes, in your own words:

### Proof
<!-- courseauto:proof -->
<!-- Drag your graph image here and explain it: what differs, and why (the cause, not just the symptom). Explain every difference you see.
Your proof will be read against these questions:
1. Does the graph show the arm's true angle on the stall scenario, the given main-controller PID against the Talon? 2. Does the text say why the main-controller loop overshoots when the robot loop stalls and why the Talon's doesn't (the cause, not just the symptom)? 3. Is any difference left unexplained, for example the small difference between the setpoint and the true angle while moving? -->

### AI use
<!-- courseauto:ai -->
I used an AI assistant for:
- [ ] nothing <!-- ai:nothing -->
- [ ] explanations <!-- ai:explanations -->
- [ ] some code (say where): <!-- ai:code -->
<!-- courseauto:end -->
