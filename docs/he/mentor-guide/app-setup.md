# יצירת ה־App של הקורס

!!! info mt "תרגום מכונה"
    העמוד הזה תורגם במכונה ומחכה לבדיקה של אדם. אם משהו לא ברור או נראה לא נכון, הגרסה האנגלית (בתפריט השפות למעלה) היא הקובעת.

ההגדרה החד־פעמית של הקורס ב־GitHub: ה־GitHub App של הקורס, ה־environment בשם `course-ops` עם שני
הסודות שלו, משתנה ה־id של ה־App, הכללים שמגנים על ה־repo של הקורס, וה־tag ‏`v1`. זה שלושה צעדים
ובערך עשר דקות. אותם צעדים ביד נמצאים ב־`automation/MENTOR-SETUP.md` §3, אם תצטרכו אותם.

!!! note "הכפתור נמצא בגרסה האנגלית"
    הטופס שיוצר את ה־App נמצא בגרסה האנגלית של העמוד הזה (בתפריט השפות למעלה). אפשר גם לדלג
    עליו: הפקודה בצעד 2, בלי `--code`, פותחת את אותו טופס מהמחשב שלכם.

## לפני שמתחילים {#before}

- ה־repo של הקורס נמצא ב־GitHub, בארגון של הקורס (`MENTOR-SETUP.md` §5.1), ויש לכם clone שלו.
- אתם **owner** של הארגון.
- ה־GitHub CLI מחובר בשמכם, עם ההרשאות שההגדרה צריכה:
  `gh auth login`, ואז `gh auth refresh -s workflow,admin:org`.
- Python 3.11 ומעלה, עם PyYAML ‏(`pip install pyyaml`).
- מפתח ה־Claude API של הקורס, אם יש לכם (`MENTOR-SETUP.md` §4: מפתח שנוצר בשביל הקורס, עם תקרת
  הוצאה חודשית). הפקודה מבקשת אותו בלי להציג אותו. אפשר גם לדלג ולהוסיף אותו אחר כך.
- לארגון **אין** סודות בשם `COURSE_BOT_TOKEN` או `ANTHROPIC_API_KEY` (הגדרה ישנה יצרה אותם, וכל
  repo של תלמיד יכול היה לקרוא אותם). אם יש, הפקודה עוצרת בלי לשנות כלום ואומרת איך למחוק אותם.

## 1. יוצרים את ה־App ב־GitHub {#create}

בגרסה האנגלית של העמוד: בודקים את שם הארגון ולוחצים **Create the App on GitHub**. ‏GitHub מציג את
ההגדרות של ה־App כבר ממולאות: חמש הרשאות repository ‏(Actions, ‏Checks, ‏Contents, ‏Issues ו־Pull
requests: קריאה וכתיבה; Metadata: קריאה), ניתן להתקנה רק בארגון הזה (ה־webhook מתחיל כבוי עד
שפורסים את שרת ה־Cloud Run לפי `automation/server/README.md`). משנים את השם אם
GitHub אומר שהוא תפוס, ולוחצים **Create GitHub App**. ‏GitHub מחזיר אתכם לעמוד עם קוד שעובד פעם
אחת, בתוך שעה.

## 2. מריצים את הפקודה {#run}

מתוך ה־clone של ה־repo של הקורס (העמוד מציג אותה עם הקוד שלכם):

```
cd automation
python -m courseauto.mentor_setup --course-root .. --org Pulse-11905 --code <הקוד מ־GitHub>
```

היא פותחת בדפדפן את עמוד ההתקנה של ה־App: בוחרים **All repositories** ולוחצים **Install**.
הפקודה מחכה לזה ועושה את כל השאר בעצמה ([למטה](#what)).

## 3. דוחפים את roster.yml {#push}

הפקודה עושה commit ל־`roster.yml` (השם וה־id של ה־App) ב־clone שלכם, בלי push. מסתכלים עליו
(`git show`) ודוחפים (`git push`). אחר כך, ב־repo של הקורס: **Actions → course-ops → Run workflow**
(minutes `0`) כדי לוודא שההתקנה עובדת, ועוקבים אחרי `automation/server/README.md` כדי לחבר את
ה־webhook של Cloud Run (אירועי `push` ו־`workflow_run`) לבדיקה מיידית בלי cron.

## מה הפקודה עושה {#what}

עם ההתחברות שלכם ל־GitHub ‏(`gh auth token`), ורק אחרי שבדקה שאין לארגון סודות ישנים של הקורס:

- הופכת את הקוד ל־id, לשם ולמפתח הפרטי של ה־App, ושומרת אותם ב־`~/.pulse-course/` במחשב שלכם,
  אף פעם לא ב־repo;
- יוצרת ב־repo של הקורס את ה־environment ‏`course-ops`, פתוח רק לענף `main`;
- שומרת את המפתח הפרטי של ה־App ‏(`COURSE_APP_PRIVATE_KEY`) ואת מפתח Claude ‏(`ANTHROPIC_API_KEY`)
  כסודות של ה־environment הזה, ואז מוחקת את קובץ המפתח המקומי;
- מגדירה את משתנה ה־repo ‏`COURSE_APP_ID`;
- יוצרת את ה־tag ‏`v1` על `main`, אם הוא עוד לא קיים;
- מוסיפה ל־repo של הקורס שני rulesets: שינויים ב־`main` רק דרך pull request (בלי force push ובלי
  מחיקה), ורק owners של הארגון יכולים ליצור, להזיז או למחוק tag ‏`v*`;
- דורשת אישור לפני ש־workflows רצים על pull requests של תורמים מבחוץ;
- כותבת את ה־App ל־`roster.yml` ועושה לו commit ב־clone שלכם;
- פותחת את עמוד ההתקנה של ה־App ומחכה עד שהוא מותקן.

הרצה נוספת לא משנה שום דבר שכבר נכון, ומתקנת את מה שלא. עם `--dry-run` רואים כל קריאה שהיא הייתה
עושה, בלי לשנות כלום.

## מה נשאר ביד {#by-hand}

- התקנת ה־App בארגון: אין לזה API ב־GitHub. הפקודה פותחת את העמוד.
- יצירת מפתח ה־Claude API ותקרת ההוצאה שלו ב־Claude Console.
- כל מה שמחוץ ל־§3 של `MENTOR-SETUP.md`: הארגון עצמו, צוות התלמידים, Pages, ה־repo של התבנית.

## אם משהו משתבש {#trouble}

- **"The organization still has the secret(s) …":** מוחקים אותם (הפקודה מדפיסה איך), ומבטלים את
  ה־token הישן של הבוט בהגדרות של מי שיצר אותו. אחר כך מריצים שוב עם אותו קוד, אם עברה פחות משעה.
- **"GitHub didn't accept the code":** קוד עובד פעם אחת ולמשך שעה. אם ה־App קיים, פותחים את
  ההגדרות שלו, **Generate a private key**, ומריצים
  `python -m courseauto.mentor_setup --course-root .. --private-key <file.pem> --app-id <id> --app-slug <name>`.
- **"NOT DONE: the App isn't installed":** מתקינים מהקישור שהפקודה הדפיסה, ומריצים שוב (בלי קוד).
- **לעשות הכול ביד:** `automation/MENTOR-SETUP.md` §3.
