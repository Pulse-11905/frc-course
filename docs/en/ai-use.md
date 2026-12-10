# The AI-use rule and check-ins

You'll have AI assistants around: Copilot, ChatGPT, Claude. They're useful for learning, and the
course doesn't ban them. It asks one thing: **the code you're learning, you write.**

## The rule {#rule}

| Allowed | Not allowed |
|---|---|
| asking it to explain a concept, an error message or a graph | having it write the code under "you write" for the task you're on |
| asking it questions about your own code | pasting its explanation in as your proof |
| using it for anything given or outside the task (git, setup, tooling) | |

Each chapter page says what you write. Everything else is fair game.

**Why:** the point of each chapter is the skill, not the green checklist. At the first event,
you're the one who has to fix the arm in ten minutes between matches, with no assistant that
knows your robot. Code an AI wrote for you teaches you nothing you can use there.

## The checkbox in every PR {#checkbox}

Every chapter's PR template has this checkbox. Tick the one that's true:

- [ ] I used an AI assistant for: **nothing**
- [ ] I used an AI assistant for: **explanations**
- [ ] I used an AI assistant for: **some code** (say where)

Ticking "some code" is fine. Nobody is punished for it. It tells your mentor what to ask you about
at your next check-in, so you get help with exactly the part you didn't write yourself.

## Check-ins: "explain your PR" {#check-ins}

At each of the four milestones (M1–M4) you have a **10-minute check-in** with your mentor, in
person or on a call.

- Your mentor opens one of your PRs merged since the last check-in, points at **one line or one
  graph**, and asks "why?" You don't know ahead of time which one.
- If you ticked "some code", they'll ask about that part.
- **If you can't explain it, that's a learning gap, not an accusation.** Your mentor marks the
  chapter to revisit, and you rework the explanation (and the code, if needed) in a short
  follow-up PR.

The best way to prepare is to understand each PR when you merge it. If you can explain your proof
out loud, you're ready.

## Working with teammates {#teammates}

- **Talking it over is encouraged:** explaining an idea to a teammate, debugging together, asking
  in the team channel.
- **Copying another student's code is not.** Everyone solves the same tasks, so some similarity
  is normal, but a copied chapter teaches you nothing.

## Your proof is read by an AI {#ai-review}

After you merge, an AI reads your proof against the chapter's three questions and leaves advice
on the PR. It receives only the proof text, your graphs and the questions: never your name or
your repo's name. It can suggest a `revise` label; your mentor decides. It also reads peer reviews
and points out empty ones.
