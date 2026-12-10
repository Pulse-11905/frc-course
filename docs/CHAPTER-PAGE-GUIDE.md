# How to write a chapter page

For whoever builds a chapter (person or agent). This file is not part of the site
(`exclude_docs` in `mkdocs.yml`).

Each chapter has two pages, same structure, same section ids:

- English: `docs/en/chapters/<folder>.md`
- Hebrew: `docs/he/chapters/<folder>.md`

`<folder>` is the chapter's folder from DESIGN.md §2 (`ch1_2`, `robot_prep`, `m1`, `pro`, ...).
Both files already exist as placeholders. **Overwrite them**, and delete the
`!!! note being-written` block: that block is how `tools/check_docs.py` tells a placeholder from
a written page.

The text comes from the plan: the chapter's row in `plan/03-content-phases.md` (pain → tool, they
write, proof) and its task table in `plan/04`, `05` or `06`. The checks, hints and rubric come
from `chapters/<folder>/chapter.yml`. The page and `chapter.yml` must agree.

## Voice

The same as basicsim26 and the grader: **short, plain, specific, second person, never blaming.**

- "You", present tense. "Run the stall scenario. Watch `Arm/PositionDegrees`." Not "the student
  should".
- Name the exact thing: the log key, the file, the method, the number. Not "check the logs".
- Explain a new word the first time it appears, in one sentence.
- **Never give the answer.** The page teaches the tool and points at evidence. It never shows the
  code the student writes for the task. A code example may show an API's shape on a *different*
  mechanism or with made-up names, never the task's solution. (Hints follow the same rule, and
  never contain code at all.)
- No "simply", "just", "obviously", "easy".

## The structure

In this order. Section ids in `{#...}` are fixed: the grader's checklist and hints link to them,
so they must be exactly these, in both languages.

````markdown
# 1.2 Control on the motor

**About 2 hours** · Phase 1 · You write: the arm's control requests and slot config

## The pain {#the-pain}

Two or three sentences: what goes wrong, in the student's words. No tool names yet.

## What you write, and what's given {#you-write}

- **You write:** `ArmIOTalonFX.setPosition()`, the Slot 0 config. (Exactly the plan's "They
  write". This is what the AI-use rule protects.)
- **Given:** the main-controller PID version (`ArmPidOnRio`), the stall scenario, the target
  angles.
- **Files you may change:** `src/main/java/frc/robot/subsystems/arm/**`. (= `allowedFiles` in
  chapter.yml; the grader flags anything else.)

## Task 1: Feel the stall {#task-1}

*About 15 minutes.*

What to run, what to graph (log keys in code: `Arm/PositionDegrees`), what to write down.
For a pain task: which PR checkboxes to tick, word for word as chapter.yml's `painCheckboxes`.

## Task 2: Move the loop onto the Talon {#task-2}

*About 35 minutes.*

What to build, in steps. The idea, explained. Links to the vendor docs for the API.

### Java: interfaces {#java-interfaces}

(A Java primer goes inside the task that first needs it. See "Java primers" below.)

## Task 3: ... {#task-3}

## Proof {#proof}

- **The graph:** which log keys, which scenario, before and after if the chapter has a baseline.
- **Explain:** the chapter's three rubric questions, in this chapter's words (= `proof.rubric`).
- How to attach it (drag the image into the PR description's proof section).

## What the grader checks {#grader-checks}

| Check | Task | What it measures | Limit | Runs in |
|---|---|---|---|---|
| `1.2.2-hold` | 2 | error holding 45° through the stalls | ≤ 1.0° | public, hidden |
| `1.2.3-overshoot` | 3 | overshoot on the deploy move | ≤ 3.0° | public, hidden |

Hidden runs use other seeds and variations: say which kinds (boot position, noise, faults), never
the exact values.

## Peer-review checklist {#peer-review}

- [ ] Are units in names or types?
- [ ] (= `reviewChecklist` in chapter.yml, same lines, same order)

## Links {#links}

- [The course robot: the arm](../robot.md#arm)
- Vendor docs, pinned to the version the course uses. Write the version as
  `{{ stack.phoenix }}`, `{{ stack.wpilib }}`, `{{ stack.advantagekit }}` (values in mkdocs.yml
  `extra.stack`), so the yearly upgrade changes one place: "Phoenix 6 ({{ stack.phoenix }}): ...".
- Exemplars from top-team code, pinned to a commit (from `plan/notes/`). Hint 3 links here.
````

### The parts, one by one

- **Title:** `# <id> <title>` with the title from `chapter.yml` (`title.en` / `title.he`).
  Milestones: `# M1: <title>`. Robot prep and Pro: just the title.
- **Meta line:** the hours from `chapter.yml`, the phase, and the one-line "you write".
- **The pain:** a short scene, not a lecture. The tool is named only after the student has felt
  the problem.
- **Tasks:** one `##` section per task in `chapter.yml`, numbered the same, `{#task-N}` with N
  the task's `n`. Title after the colon = the task's `title`. Each starts with the time estimate
  from the plan's task table. The grader links each checklist line to `#task-N`.
- **Proof:** what to graph and what to explain. Never a sample explanation.
- **What the grader checks:** one row per check in `chapter.yml` (`checks`), with its id in code
  (`` `1.2.2-hold` ``), its task, a plain description, the comparator and limit with the unit, and
  whether it runs in public, hidden or both. `tools/check_docs.py` fails if a check id is missing.
  **Calibration can change limits:** when it rewrites a limit in `chapter.yml`, update the table
  in both languages.
- **Peer-review checklist:** the `reviewChecklist` lines from `chapter.yml`, as task-list items
  (`- [ ]`).
- **Links:** robot spec sections, the [git guide](en/git-guide.md) where relevant, pinned vendor
  docs and exemplars.

### Milestones, Robot prep, Pro

- **Milestones (M1–M4):** the same structure. Task 1 is the self-test command. Add a
  `## On the robot (optional) {#on-robot}` section before Proof: the robot setup (on blocks, on
  carpet, on the course field), how to start the self-test, what the robot-run workflow checks
  and its looser limits, and a link to [the robot-side guide](en/robot-side.md#milestone).
- **Robot prep:** its reading is the [robot-side guide](en/robot-side.md); the page says to read
  it, then explains the quiz (where the quiz file is, how it's graded). Don't copy the guide.
- **Pro:** say at the top that it's optional, needs a Phoenix Pro license and `pro: true` in
  `course.yml`, and never blocks the core chapters.

## Section ids and links

- **Fixed ids:** `the-pain`, `you-write`, `task-1` … `task-N`, `proof`, `grader-checks`,
  `peer-review`, `links`, plus `on-robot` for milestones. `tools/check_docs.py` requires
  `task-1`, `proof`, `grader-checks` and `peer-review` on every written page, and the same set of
  ids in English and Hebrew.
- **Any other section a hint links to** gets an explicit id too: lowercase ASCII words joined
  with `-`, such as `{#motion-magic}`. Write the same id on the Hebrew heading. (Hebrew headings
  without an explicit id get Hebrew ids, which won't match.)
- **Hint links** in `chapter.yml` are written relative to the language folder:
  `link: "chapters/ch1_2.md#motion-magic"`. `tools/check_docs.py` checks the page and the id exist
  in both languages.
- **Links between pages** are relative Markdown links to `.md` files: `../robot.md#can-ids`,
  `ch1_1.md#task-2`. MkDocs checks them in `--strict` mode.
- **Don't re-explain the course mechanics** on a chapter page; link them:
  `../how-it-works.md#local` (run the checks on your computer), `#hints`, `#proof`,
  `#grader-unsure`, `#milestones`; `../setup.md#folders` (the Windows folder rules);
  `../glossary.md`; `../faq.md`.

## Java primers

Java ideas are taught inside the task that first needs them, never as a separate chapter. The
plan puts them here:

| Idea | Chapter, task | Section id |
|---|---|---|
| interfaces | 1.3 task 2 | `java-interfaces` |
| annotations | 1.3 task 3 | `java-annotations` |
| enums with data, records | 2.3 | `java-enums`, `java-records` |
| generics | 5.2 | `java-generics` |

A primer is a `###` section inside the task: what the idea is in two or three sentences, one
small example that isn't the task's answer, and (1.3 only) the 5-minute exercise the plan
mentions. Later chapters link back to it rather than repeating it.

## Images

Graphs and screenshots go in `docs/assets/chapters/<folder>/`, shared by both languages. Link them
from either page as `../../assets/chapters/<folder>/<name>.png`. Use English in images (log keys
and axes are English anyway). Keep GIFs short and small, like basicsim26's.

## The Hebrew page

The Hebrew page is a translation of the English page, made after it, and kept in step with it.

1. **Same structure, same section ids, same check ids, same order.**
2. **Directly under the title**, this note, exactly:

    ```markdown
    !!! info mt "תרגום מכונה"
        העמוד הזה תורגם במכונה ומחכה לבדיקה של אדם. אם משהו לא ברור או נראה לא נכון, הגרסה האנגלית (בתפריט השפות למעלה) היא הקובעת.
    ```

    A Hebrew-speaking person removes it after checking the page against the English. Never
    remove it yourself. When you change an English page whose Hebrew was already checked, update
    the Hebrew and put the note back.
3. **Code names, log keys, file names, units and numbers stay in English, in code formatting:**
   `Arm/PositionDegrees`, `` `45°` ``, `` `100 ms` ``. That keeps them left-to-right inside
   right-to-left text. A number with a unit in Hebrew prose goes in code (`` `40 A` ``).
4. **Don't wrap code in parentheses at the end of a Hebrew phrase**; the brackets can display
   the wrong way round. Write "כמו `FusedCANcoder` ו־FOC" rather than "(`FusedCANcoder`, FOC)".
5. **Arrows point the reading direction:** use ← in Hebrew where English has →.
6. **One Hebrew word per term: use [HE-GLOSSARY.md](HE-GLOSSARY.md).** It says, for each term,
   the Hebrew word or "keep in English" (PR, review, setpoint, Motion Magic, SysId stay English;
   commit is קומיט, push is דחיפה/לדחוף, the checklist is רשימת הבדיקה, ...), plus the writing
   rules: a maqaf (־), not a hyphen, after a prefix letter before Latin or code (ב־`main`,
   ה־PR), and an RLM (U+200F) before a line that starts with Latin or code. If the word you need
   isn't there, add it there. Explain a term in Hebrew the first time if it isn't obvious.
7. PR checkbox text and hint text come from `chapter.yml`'s `he:` fields: use the same words on
   the page.

## Before you finish

```
python tools/render_robot_spec.py
python tools/check_docs.py
mkdocs build --strict -d site
```

All three must pass with no errors and no warnings. Then read both pages in the built site
(`mkdocs serve`): the English for sense, the Hebrew for right-to-left layout.
