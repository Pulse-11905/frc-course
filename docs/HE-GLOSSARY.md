# Hebrew terminology: one word per term

For whoever writes or checks Hebrew text in the course: docs pages, `chapter.yml` `he:` fields,
`order.yml` titles, the grader's and `courseauto`'s Hebrew strings. Not part of the site
(`exclude_docs` in `mkdocs.yml`).

**Status: machine draft.** These choices were made by an AI from the existing pages and strings,
to make them consistent with each other. **No Hebrew-speaking person has checked them yet.** A
person who checks a Hebrew page checks it against this list too; if a word here is wrong, change it
**here first**, then everywhere it's used, so the course keeps one word per term.

## How the choices were made

1. **The chapter titles in `chapters/order.yml` win** where they already use a word (טריגרים,
   סופרסטרקצ'ר, פריט המשחק, כיול, ...): students see them in the nav, on the mentor page and in
   every grader comment.
2. **Then what the grader and `courseauto` already say** to students (בודק, קומיט, רשימת הבדיקה,
   תרחישים פומביים, ...), then what most pages already said.
3. **A word the team says in English stays English.** If it's said as a Hebrew word in everyday
   team talk (לוג, קומיט, באג), it's written in Hebrew letters, which also avoids right-to-left
   trouble. If it's a name, an API word or a GitHub button, it stays in Latin letters.
4. **Code, log keys, file names, numbers with units:** always English, in code formatting:
   `Arm/PositionDegrees`, `40 A`, `100 ms`.

## Writing rules

- **Maqaf, not hyphen, after a Hebrew prefix letter** before Latin letters, code or a number:
  ב־`main`, ה־PR, ל־`45°`, ו־FOC. (U+05BE "־". The ASCII hyphen works too, but the course uses
  one of them, and the chapter pages use the maqaf.)
- **RLM before a line that starts with Latin letters or code** (list items, table cells,
  paragraphs). It's U+200F, invisible: type it right before the first backtick or letter. Without
  it the browser may lay the line out left to right. Also before `(` right after Latin text, as in
  "Phoenix 6 ‏(26.x)".
- **Don't end a Hebrew phrase with code in parentheses** (`(FusedCANcoder, FOC)`): write
  "כמו `FusedCANcoder` ו־FOC".
- **Arrows point the reading direction:** ← where English has →. Inside a Latin menu path that
  stays in English, keep → (`File → Connect to Simulator`).
- **Address the student in the plural** (אתם, הריצו, שימו לב). Not "את/ה".
- **The first time a page uses a term that isn't obvious,** add the English in parentheses:
  "ענף (branch)". After that, only the Hebrew.
- **English UI labels stay English and bold**: **Ready for review**, **Files changed**,
  **WPILib: Build Robot Code**.

## The course

| English | Hebrew | Notes |
|---|---|---|
| chapter | פרק | |
| task | משימה | |
| the pain | הבעיה | section title; "pain notes" = התצפיות |
| the tool | הכלי | |
| you write / given | אתם כותבים / מקבלים | section "מה אתם כותבים ומה מקבלים" |
| proof | הוכחה | |
| proof section (of the PR description) | חלק ההוכחה | not "סעיף ההוכחה" |
| grader | הבודק | first time on a page: הבודק (grader) |
| check (one graded measurement) | בדיקה | check id stays code: `1.2.2-hold` |
| checklist (the grader's PR comment) | רשימת הבדיקה | as in 0.1's task 4 title. Not "צ'קליסט" |
| peer-review checklist | רשימת השאלות ל־review | the chapter section title; its id stays `peer-review` |
| scenario | תרחיש | |
| public / hidden (scenarios) | פומבי / נסתר | as the grader says. Not "ציבורי" |
| run (noun) / to run | ריצה / להריץ | grader strings use "הרצה": see the end |
| seed | seed | |
| limit | גבול | |
| hint / hint ladder | רמז / סולם הרמזים | |
| milestone | אבן דרך, אבני דרך | M1–M4 stay as is |
| self-test | בדיקה עצמית | order.yml |
| on-robot mark | סימון "על הרובוט" | the label stays `on-robot:M1` |
| robot run (issue) | הרצה על הרובוט | the issue's form name stays **Robot run** |
| regression (line) | רגרסיה, שורת הרגרסיה | |
| grader unsure | הבודק לא בטוח | as the checklist says; label `grader-unsure` |
| need help (label) | `need help` | always the label name, in code |
| revise (label) | `revise` | |
| check-in | שיחת הסבר (check-in) | not "שיחת בדיקה": בדיקה is a grader check |
| mentor / mentor page | מנטור / עמוד המנטור | |
| AI assistant | עוזר AI | |
| AI-use checkbox | תיבת השימוש ב־AI | |
| course robot / course world | רובוט הקורס / עולם הקורס | |
| simulator / simulation / in sim | סימולטור / סימולציה / בסימולציה | |
| materials (a chapter's files) | החומרים | |
| unlocks (a chapter) | נפתח | |
| optional | רשות | "פרק רשות". Not "אופציונלי" |
| setup | התקנה | |

## Git and GitHub

| English | Hebrew | Notes |
|---|---|---|
| repo | repo | not "מאגר" |
| commit (noun / verb) | קומיט, קומיטים / לעשות קומיט | `git commit` stays code |
| push (noun / verb) | דחיפה / לדחוף | the checklist says "דחיפה 4"; first time on a page: לדחוף (push) |
| pull (verb) | למשוך (pull) | `git pull` stays code |
| branch | ענף | first time: ענף (branch) |
| `main` | `main` | always code |
| pull request | PR, PRs | first time on a page: pull request ‏(PR) |
| merge | מיזוג / למזג | |
| revert | revert | `git revert` |
| review (noun / verb) | review / לעשות review | not "סקירה" |
| reviewer | reviewer | |
| peer review | review של עמיתים | the guide page: "מדריך ה־review" |
| label | תווית | |
| issue | issue | |
| PR template | תבנית ה־PR | |
| CI | CI | |
| the course's GitHub organization | הארגון של הקורס ב־GitHub | |
| draft (PR) | טיוטה | the button stays **Ready for review** |

## Robot code

| English | Hebrew | Notes |
|---|---|---|
| subsystem | subsystem | |
| command | פקודה | the class stays `Command` |
| command factory | command factory | |
| trigger | טריגר, טריגרים | order.yml 2.2 "טריגרים כמצב". Method names stay code |
| binding | binding | |
| composition (of commands) | הרכבת פקודות | order.yml 2.1 |
| state machine | מכונת מצבים | |
| superstructure | סופרסטרקצ'ר | order.yml 2.4 |
| game piece | פריט המשחק | order.yml 2.3. Not "כלי המשחק" |
| interface | ממשק | Java primer: ממשקים (interfaces) |
| annotation | אנוטציה | |
| enum / record / generics | enum / record / generics | |
| IO layer | שכבת ה־IO | |
| inputs (logged) | הקלטים | |
| replay | replay | |
| mode (REAL / SIM / REPLAY) | mode | the values stay code |
| bug | באג | |
| test (unit test) | בדיקת יחידה | |

## Mechanisms and devices

| English | Hebrew | Notes |
|---|---|---|
| intake arm / arm | זרוע האיסוף / הזרוע | |
| elevator | מעלית | |
| indexer | indexer | |
| shooter | משגר | |
| flywheel | גלגל התנופה | |
| drivetrain | מערכת ההנעה | |
| swerve | סוורב | as `robot.md` |
| bumper (of the robot) | באמפר | the controller's **right bumper** stays English |
| device | התקן | |
| motor controller | בקר מנוע | |
| main controller (the roboRIO) | הבקר הראשי | |
| controller (gamepad) / driver | שלט / נהג | |
| CAN bus / CAN ID | CAN bus / מזהה CAN | |
| breaker | מפסק | |
| firmware | קושחה | |
| TalonFX, Kraken, CANcoder, Pigeon 2, CANrange, CANdle | as is | product names |

## Control

| English | Hebrew | Notes |
|---|---|---|
| configuration (config) | הגדרות | "config as data" = הגדרות כנתונים |
| gear ratio | יחס תמסורת | |
| sensor-to-mechanism ratio | יחס חיישן־למנגנון | |
| inversion | היפוך כיוון | |
| neutral mode, brake, coast | neutral mode, brake, coast | |
| current limit | הגבלת זרם | |
| stator current / supply current | זרם ה־stator / זרם ה־supply | |
| status signal | status signal | |
| target (where a move should end) | יעד | |
| setpoint (the loop's reference) | setpoint | |
| error | שגיאה | |
| control loop / the robot's main loop | לולאת בקרה / הלולאה של הרובוט | |
| closed loop | לולאה סגורה | API names stay English: `getClosedLoopReference()` |
| PID, kP, kI, kD | as is | |
| feedforward, kG, kS, kV, kA | as is | |
| gains | gains | not "מקדמים" |
| slot | slot | Slot 0 |
| motion profile | פרופיל תנועה | |
| Motion Magic, cruise velocity | as is | |
| gravity | כוח הכובד | not "כוח המשיכה" |
| stall (a motor pushing but not turning) | תקיעה, תקוע | |
| stall (the main loop freezing, 1.2) | עצירה של הלולאה | |
| hard stop | עצירה קשיחה | |
| homing | homing | |
| zero (position) | אפס | 1.4 "איפה האפס?" |
| soft limit | גבול רך, גבולות רכים | |
| leader / follower | leader / follower | |
| characterization | אפיון | order.yml 1.5 |
| tuning | כיול | order.yml 1.5 "אפיון וכיול". Not "כיוונון" |
| SysId | SysId | |
| live tunables | ערכים שמכווננים בזמן ריצה | |
| odometry | אודומטריה | |
| pose | pose | |
| pose estimator | pose estimator | |
| vision | ראייה | order.yml 4.1 |
| AprilTag | AprilTag | |
| lookup table | טבלת חיפוש | |
| autonomous (period / routine) | אוטונומי | order.yml 4.4 |
| auto-align | יישור אוטומטי | order.yml 4.5 |
| alliance flipping | היפוך לפי הברית | |
| event (competition) | תחרות | order.yml 5.3 "יום תחרות" |

## Logs and tools

| English | Hebrew | Notes |
|---|---|---|
| log | לוג, לוגים | the file type stays code: `.wpilog` |
| log key | מפתח לוג | |
| to log (record) | לרשום ללוג | |
| graph / to plot | גרף / לשרטט | |
| build (noun / verb) | בנייה / לבנות | as the grader says. The command stays **WPILib: Build Robot Code** |
| deploy | deploy | also the arm command `deploy()` |
| enable / disable | enable / disable | the states: פעיל / מושבת |
| AdvantageScope, AdvantageKit, Phoenix Tuner X, Gradle, Spotless | as is | |
| Sim GUI | Sim GUI | |
| terminal | טרמינל | |
| environment variable | משתנה סביבה | |

## Not yet harmonized (needs the author or the owning agent)

These use another word than the list above. They live in files this pass didn't change.

- **`chapters/*/chapter.yml` `he:` fields** (PR checkboxes, review checklists and hints must match
  the page word for word, so the page lines were left as they are):
    - 0.1 hint: "trigger" in Latin letters (list: טריגר).
- **`courseauto` Hebrew strings** (`automation/courseauto/*.py`): "הרצה"/"הרצות" for a run (list:
  ריצה), "עשו pull" (list: למשוך), "רשימה" alone for the checklist (list: רשימת הבדיקה).
- **Chapter pages 1.5–5.4 and the milestones** were being written while this list was made: check
  them against it.
