import copy
import json
import os
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))  # so `python -m unittest discover -s tests` finds courseauto

FIXTURES = HERE / "fixtures"
COURSE = FIXTURES / "course"
TEMPLATE = FIXTURES / "template"
RESULTS = FIXTURES / "results"
REAL_COURSE = HERE.parent.parent          # course/


def _find_template() -> Path:
    """The template checkout: $COURSE_TEMPLATE_DIR (or $COURSE_TEMPLATE), else a sibling of the
    course repo. A git worktree of the course at pulse-course/wt/<name> first looks for a
    template worktree beside it, wt/<name>-template (a port branch must test against its own
    template, not main's), then pulse-course/template."""
    env = os.environ.get("COURSE_TEMPLATE_DIR") or os.environ.get("COURSE_TEMPLATE")
    if env:
        return Path(env)
    for p in (REAL_COURSE.parent / f"{REAL_COURSE.name}-template",
              REAL_COURSE.parent / "template", REAL_COURSE.parent.parent / "template"):
        if (p / ".github").is_dir():
            return p
    return REAL_COURSE.parent / "template"


REAL_TEMPLATE = _find_template()


ROSTER_PLACEHOLDERS = {"org": "COURSE_ORG", "courseRepo": "COURSE_REPO", "mentor": "mentor-login",
                       "appSlug": "course-app-slug", "appId": "0"}


def placeholder_roster_text() -> str:
    """The real roster.yml with its setup keys back to the placeholders a fresh course ships with:
    the real file carries this organization's values once mentor_setup ran, and the tests set
    their own (pulse-test, a fake App)."""
    import re
    text = (REAL_COURSE / "roster.yml").read_text(encoding="utf-8")
    for key, value in ROSTER_PLACEHOLDERS.items():
        text = re.sub(rf"^{key}: .*$", f"{key}: {value}", text, count=1, flags=re.M)
    return text

from courseauto.chapters import Course  # noqa: E402


def course():
    return Course(COURSE)


def load_results(name):
    from courseauto import results
    return results.load(RESULTS / name)


def public_hidden_view():
    from courseauto import results
    return results.merge(results.load(RESULTS / "public"), results.load(RESULTS / "hidden"))


FILLED_BODY_12 = """<!-- courseauto:chapter=1.2 -->
## 1.2 — Control on the motor
### Task 1 — The stall: what did you see?
<!-- courseauto:pain task=1 -->
- [x] the arm sags during the stall <!-- pain:sags required -->
- [x] it bounces after the stall <!-- pain:bounces required -->
- [ ] something else <!-- pain:other -->

Notes: it dropped about 10 degrees.

### Proof
<!-- courseauto:proof -->
<!-- help text -->
![graph](https://github.com/user-attachments/assets/1234-abcd)
The motor-controlled arm holds during the stall because the Talon closes the loop itself,
while the roboRIO PID stopped updating for 100 ms.

### AI use
<!-- courseauto:ai -->
- [ ] nothing <!-- ai:nothing -->
- [x] explanations <!-- ai:explanations -->
- [ ] some code (say where): <!-- ai:code -->
<!-- courseauto:end -->
"""
