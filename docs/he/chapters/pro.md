# Phoenix Pro: CANcoder משולב ו־FOC

!!! info mt "תרגום מכונה"
    העמוד הזה תורגם במכונה ומחכה לבדיקה של אדם. אם משהו לא ברור או נראה לא נכון, הגרסה האנגלית (בתפריט השפות למעלה) היא הקובעת.

**בערך שעה וחצי (רשות, מחוץ ל־40 השעות)** · שלב 1 · אתם כותבים: גרסת Pro של ה־IO של הזרוע, ואת המעבר אליה

!!! info "רשות"
    הפרק הזה מיועד לקבוצות עם **רישיון Phoenix Pro**. הוא נפתח אחרי 1.4 רק אם ב־`course.yml` שלכם כתוב `pro: true`, רץ לצד 1.5 והפרקים שאחריו, ו**אף פעם לא חוסם** אותם. פרקי הליבה תמיד בודקים את הזרוע בלי Pro.

## הבעיה {#the-pain}

הזרוע שלכם קוראת את ה־CANcoder שלה דרך CAN מאז 1.4. התקנים עם רישיון Pro מציעים שני שדרוגים: ‏CANcoder **משולב** (fused: ה־Talon משלב את הזווית המוחלטת של ה־CANcoder עם חיישן הרוטור המהיר שלו) ו־**FOC** (דרך להפעיל את הליפופים של המנוע שמוציאה יותר מומנט מאותו זרם). האם הם שווים את זה בזרוע הזאת? התשובה הכנה היחידה היא מדידה.

## מה אתם כותבים ומה מקבלים {#you-write}

- **אתם כותבים:** את `ArmIOTalonFXPro` ב־`src/main/java/frc/robot/pro/` (ה־`ArmIOTalonFX` שלכם עם CANcoder משולב ובקשות FOC), וב־`RobotContainer` את הבחירה בו כש־`ProMode.enabled()`.
- **מקבלים:** את `ProMode` ‏(`frc/robot/pro/ProMode.java`): פועל רק כשהבודק של הקורס מריץ את התרחישים של הפרק הזה (`-Dcourse.pro=true`), או ברובוט אמיתי שההתקנים של הזרוע שלו מורשים (`LICENSED_ROBOT`). הסימולציה של Phoenix מפעילה Pro בחינם; רובוט אמיתי בלי רישיונות היה מתנהג אחרת ממה שהסימולציה בדקה, ולכן פרקי הליבה רצים כש־`ProMode` כבוי ומסמנים יכולות Pro בכל מקום מחוץ ל־`frc.robot.pro`.
- **קבצים שמותר לשנות:** `src/main/java/frc/robot/pro/**` ו־`src/main/java/frc/robot/RobotContainer.java`.

## משימה 1: ה־CANcoder המשולב {#task-1}

*בערך 30 דקות.*

### ה־CANcoder המשולב {#fused-cancoder}

עם CANcoder מרוחק (1.4) המיקום של ה־Talon *הוא* המיקום של ה־CANcoder, שמגיע דרך CAN. עם **FusedCANcoder** ה־Talon ממשיך להשתמש בחיישן הרוטור שלו (רזולוציה עדינה, בלי איחור של ה־bus) ומשתמש ב־CANcoder כדי לדעת איפה האפס של הרוטור ולתקן סחיפה. ההגדרות באותה צורה כמו ב־1.4: מקור המשוב, ה־ID של ה־CANcoder, ואותם שני יחסים.

1. העתיקו את ה־`ArmIOTalonFX` שלכם ל־`frc.robot.pro` בשם `ArmIOTalonFXPro` (הוא עדיין מממש את ה־`ArmIO` שלכם), ושנו את מקור המשוב שלו ל־CANcoder המשולב.
2. ב־`RobotContainer`, בנו את הזרוע עם `ArmIOTalonFXPro` ב־REAL וב־SIM כש־`ProMode.enabled()`, ועם ה־`ArmIOTalonFX` שלכם אחרת.

```
./gradlew courseScenario -Pchapter=pro -Pscenario=moves
```

## משימה 2: FOC {#task-2}

*בערך 20 דקות.*

### FOC {#foc}

‏**field-oriented control** מבצע את הקומוטציה של המנוע לפי הזווית המדויקת של הרוטור במקום בשישה צעדים. ל־Kraken זה בערך `15 %` יותר מומנט שיא, וקצת יותר יעילות. ב־Phoenix 6 זה שדה של כל בקשת בקרה (`withEnableFOC(true)`), לא חלק מההגדרות: גרמו לבקשת ה־Motion Magic של הזרוע להשתמש בו.

## משימה 3: הוכחה: Pro מול בלי Pro {#task-3}

*בערך 30 דקות.* ראו [הוכחה](#proof).

### השוואת Pro מול בלי Pro {#compare}

הריצו את תרחיש ה־`moves` והשוו את הזווית האמיתית של הזרוע ל־`Arm/SetpointDegrees` (הפרופיל), עם Pro ובלי. הבודק עושה את זה בשבילכם בבדיקה `pro.3-tracking`: הריצה שלכם עם Pro בצבע מלא, והזרוע בלי Pro (הקומיט של החומרים, לפני ה־IO של Pro) דהויה מאחוריה. אותם gains מפעילים עכשיו מנוע שמוציא יותר מומנט לכל וולט; אם המעקב החמיר, שם צריך לחפש.

היו כנים לגבי מה שאתם רואים. בסימולציה של הקורס ל־CANcoder אין רעש ול־CAN אין איחור אמיתי, כך שחיישן משולב עשוי לעשות כאן הבדל קטן; ברובוט אמיתי, עם צימוד רופף או bus עמוס, זה יכול להשפיע יותר.

## הוכחה {#proof}

- **הגרף:** ‏`World/Arm/AngleDegrees` מול `Arm/SetpointDegrees` בתנועות, עם Pro ובלי (בדיקה `pro.3-tracking` משרטטת את שניהם).
- **הסבירו**, בחלק ההוכחה של תיאור ה־PR:
    1. מה הגרף מראה: הזווית האמיתית מול ה־setpoint של הפרופיל, עם Pro ובלי;
    2. מה ה־CANcoder המשולב ו־FOC משנים באיך שה־Talon מודד ומניע את הזרוע (הסיבה, לא רק הסימפטום);
    3. כל הבדל שנשאר, כולל "אין הבדל נראה לעין", ולמה סימולציה עלולה לא להראות אותו.
- **צרפו:** גררו את התמונה לחלק ההוכחה בתיאור ה־PR ל־PR של הפרק הזה יש תבנית משלו, `.github/PULL_REQUEST_TEMPLATE/pro.md`, ו־GitHub לא ממלא אותה לבד: עבדו בענף בשם `pro`, ובעמוד "Open a pull request" הוסיפו `&template=pro.md` לסוף הכתובת (היא תיגמר ב־`?expand=1&template=pro.md`), או הדביקו את הקובץ הזה לתיאור.

## מה הבודק בודק {#grader-checks}

| בדיקה | משימה | מה היא מודדת | גבול | רצה ב־ |
|---|---|---|---|---|
| `pro.1-fused` | 1 | תנועות שבהן ה־Talon של הזרוע לא השתמש ב־CANcoder המשולב בתור המשוב שלו (נקרא דרך ה־handle של הבודק עצמו) | `≤ 0` בדיקות | פומבי, נסתר |
| `pro.2-foc` | 2 | תנועות שבהן ה־Talon של הזרוע לא היה ב־control mode של FOC | `≤ 0` בדיקות | פומבי, נסתר |
| `pro.3-tracking` | 3 | הזווית האמיתית מול `Arm/SetpointDegrees` בזמן שהזרוע זזה, הרגע הגרוע ביותר | `≤ 3.0°` | פומבי, נסתר |

כל השלוש הן בדיקות בזמן אמת עם האתחול האקראי מ־1.4 וכש־`ProMode` פועל. ריצות נסתרות משתמשות ב־seeds אחרים: מקומות אתחול אחרים וסדר אחר של תנועות.

## רשימת השאלות ל־review {#peer-review}

- [ ] האם כל יכולת Pro נמצאת בתוך frc.robot.pro, ומשמשת רק כש־ProMode.enabled()?
- [ ] האם היחסים עדיין נכונים לחיישן המשולב (sensor-to-mechanism ו־rotor-to-sensor)?
- [ ] האם ההוכחה מסבירה את ההשוואה ביושר, כולל איפה Pro לא עשה הבדל נראה לעין?

## קישורים {#links}

- [רובוט הקורס: זרוע האיסוף](../robot.md#arm), [ה־CANcoder המרוחק של פרק 1.4](ch1_4.md#remote-cancoder)
- ‏Phoenix 6 ‏({{ stack.phoenix }}): [חיישנים מרוחקים (FusedCANcoder)](https://v6.docs.ctr-electronics.com/en/stable/docs/api-reference/device-specific/talonfx/remote-sensors.html), [יכולות Phoenix Pro](https://v6.docs.ctr-electronics.com/en/stable/docs/licensing/licensing.html), [בקשות בקרה (FOC)](https://v6.docs.ctr-electronics.com/en/stable/docs/api-reference/api-usage/control-requests.html)
- דוגמה: מודולי הסוורב התחרותיים של 6328 רצים עם FusedCANcoder ו־FOC של torque-current ‏([ModuleIOComp.java, שורות 54–111](https://github.com/Mechanical-Advantage/RobotCode2025Public/blob/3ea1eb036b2dc06e4ecb14d98bba7f602a1cd62a/src/main/java/org/littletonrobotics/frc2025/subsystems/drive/ModuleIOComp.java#L54-L111)).
