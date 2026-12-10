<!-- courseauto:chapter=5.1 -->
## 5.1 — Performance

Fill this in as you go. The grader reads the boxes and the proof section; the words are for you, your reviewer and the mentor.

### Task 1 — Feel it: the loop overruns when the robot shoots: what did you see?
<!-- courseauto:pain task=1 -->
- [ ] LoggedRobot/UserCodeMS goes over 20 ms only while a shot button is held <!-- pain:when required -->
- [ ] the console prints "Loop time of 0.02s overrun" during the shots <!-- pain:console required -->
- [ ] the log alone doesn't say which part of the loop is slow <!-- pain:which required -->
- [ ] something else (write it in your notes) <!-- pain:other -->

Notes, in your own words:

### Task 2 — Trace the loop and find the hotspots: what did you see?
<!-- courseauto:pain task=2 -->
- [ ] in my notes: both hotspots, each with its file, method and line, and what it waits for <!-- pain:hotspots required -->
- [ ] in my notes: how many milliseconds each one costs per loop, from my LoopTrace sections <!-- pain:costs required -->
- [ ] I found something slow that isn't one of the two (say what) <!-- pain:more -->

Notes, in your own words:

### Proof
<!-- courseauto:proof -->
<!-- Drag your graph image here and explain it: what differs, and why (the cause, not just the symptom). Explain every difference you see.
Your proof will be read against these questions:
1. Does the proof show LoggedRobot/UserCodeMS and the traced sections before and after the fix, on the same shots? 2. Does the text name both hotspots, say why each blocks the loop (what it waits for) and where the work moved to? 3. Is anything left unexplained, such as a loop that is still slow after the fix, or a change in the flywheel's spin-up? -->

### AI use
<!-- courseauto:ai -->
I used an AI assistant for:
- [ ] nothing <!-- ai:nothing -->
- [ ] explanations <!-- ai:explanations -->
- [ ] some code (say where): <!-- ai:code -->
<!-- courseauto:end -->
