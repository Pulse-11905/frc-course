# Peer review guide

Reading other people's code is half of working on a team. In this course you review a teammate's
chapter after they merge it, and a teammate reviews yours.

## How it works {#how}

- **Who:** when someone merges a chapter, the course bot asks a teammate who has **already merged
  that chapter** to review it, taking turns. You never review yourself, and never the same person
  twice in a row. If nobody has done the chapter yet, an AI review and your mentor cover it.
- **When:** a review never blocks anyone. The PR is already merged. Do it while
  the chapter is still fresh for both of you.
- **Your first review** is in chapter [0.1](chapters/ch0_1.md): the course's sample PR, which has
  a few planted problems for you to find.

## Doing a review {#doing}

1. Open the PR you were asked to review, then its **Files changed** tab.
2. Open the chapter's page and find its **peer-review checklist**. Go through it line by line.
   Typical lines: "Are units in names or types?", "Is anything left commented out?", "Does each
   command's name say what it does?"
3. **Leave at least 2 comments tied to lines of code.** Hover over a line and click the blue
   **+** to comment on it, then click **Start a review** (or **Add review comment**). An approval
   with nothing to say doesn't count as a review.
4. Read the proof too. Does the graph show what the text says?
5. Click **Finish your review** (top right) → **Comment** (or **Approve**, if you have no
   concerns), with one or two sentences on the whole PR, then **Submit review**. Comments added
   with **Start a review** stay *Pending* (invisible to everyone else) until you submit.

You can write in English or Hebrew. Code names and log keys stay in English either way.

## What makes a good comment {#good-comments}

Same voice as the grader: **short, plain, specific. Name the thing; never blame the person.**

| Instead of | Write |
|---|---|
| "This is wrong." | "`setpoint` is in rotations here but degrees in `goTo()`. Which one is it?" |
| "Bad name." | "`doStuff()` runs intake and then stow. Would `intakeThenStow()` say that?" |
| "Looks good!" (only) | "Nice: the current limit has a comment saying why 40 A. Line 52 has a leftover `System.out`." |
| "Why didn't you use X?" | "I used X here and it saved the debounce. Did you try it? Curious why not." |

- **Ask a question when you're not sure.** You might be the one who's wrong, and a question
  invites an answer rather than a defense.
- **Point at the evidence**, the same way the grader does: a line, a log key, a graph.
- **Say what's good, too,** when it is. That's how your teammate learns what to keep doing.
- **Don't rewrite their code in the comment.** Say what you noticed; let them decide how to fix
  it.

## When you're the one being reviewed {#being-reviewed}

- **Reply to every comment**: what you did about it, or why you think it's fine as it is.
- If a review finds a real bug, say so in your reply and tell your mentor; they'll say whether it
  needs a short follow-up PR.
- A review is about the code, not about you. The reviewer was in your place one chapter ago.

## What happens to reviews {#after}

The AI review also reads peer reviews and points out empty ones. Your mentor sees which students
review well. Good reviewers are often the ones asked to help the next group.
