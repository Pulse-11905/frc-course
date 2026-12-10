"""Small shared helpers: YAML/JSON IO, language selection, globs, time, workflow outputs."""

from __future__ import annotations

import datetime as _dt
import json
import os
import re
from pathlib import Path
from typing import Any, Iterable

import yaml

LANGS = ("en", "he")

# Paths: automation/ sits inside the course repo; the template repo is a sibling of it.
AUTOMATION_DIR = Path(__file__).resolve().parent.parent
DEFAULT_COURSE_ROOT = AUTOMATION_DIR.parent
DEFAULT_TEMPLATE_ROOT = DEFAULT_COURSE_ROOT.parent / "template"


class CourseError(Exception):
    """A clear, user-facing error (printed without a traceback by the CLIs)."""


# ---------------------------------------------------------------- files

def load_yaml(path: str | os.PathLike) -> Any:
    with open(path, "r", encoding="utf-8") as f:
        return yaml.safe_load(f)


def load_yaml_text(text: str) -> Any:
    return yaml.safe_load(text)


def dump_yaml(data: Any) -> str:
    return yaml.safe_dump(data, allow_unicode=True, sort_keys=False, width=100)


def load_json(path: str | os.PathLike) -> Any:
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)


def write_text(path: str | os.PathLike, text: str) -> None:
    p = Path(path)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(text, encoding="utf-8")


def write_json(path: str | os.PathLike, data: Any) -> None:
    write_text(path, json.dumps(data, indent=2, ensure_ascii=False) + "\n")


# ---------------------------------------------------------------- language

def norm_lang(lang: str | None) -> str:
    lang = (lang or "en").strip().lower()
    return lang if lang in LANGS else "en"


def tr(text: Any, lang: str) -> str:
    """Pick the language from a ``{en: ..., he: ...}`` mapping (falls back to English)."""
    if text is None:
        return ""
    if isinstance(text, str):
        return text
    if isinstance(text, dict):
        v = text.get(lang)
        if not v:
            v = text.get("en")
        if not v:
            v = next((x for x in text.values() if isinstance(x, str) and x), "")
        return str(v)
    return str(text)


def code(s: Any) -> str:
    """Inline code span, safe for values containing backticks.

    Hebrew comments keep code, log keys and numbers in backticks so RTL renders correctly.
    """
    s = str(s)
    if "`" in s:
        return "`` " + s + " ``"
    return "`" + s + "`"


# ---------------------------------------------------------------- numbers

def fmt_num(v: Any) -> str:
    """Short human number: 0.31, 6.1, 312, 1.0 (keeps a decimal on round values < 100)."""
    if v is None:
        return "—"
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, (list, tuple)):
        return "–".join(fmt_num(x) for x in v)
    if not isinstance(v, (int, float)):
        return str(v)
    if isinstance(v, int):
        return str(v)
    a = abs(v)
    if a >= 100:
        s = f"{v:.0f}"
    elif a >= 10:
        s = f"{v:.1f}"
    elif a >= 0.01 or a == 0:
        s = f"{v:.2f}".rstrip("0")
        if s.endswith("."):
            s += "0"
    else:
        s = f"{v:.2g}"
    return s


COMPARATOR_SYMBOL = {"<=": "≤", ">=": "≥", "==": "=", "<": "<", ">": ">", "in": "in"}


def compare(value: float, comparator: str, limit: Any) -> bool:
    if comparator == "<=":
        return value <= limit
    if comparator == ">=":
        return value >= limit
    if comparator == "<":
        return value < limit
    if comparator == ">":
        return value > limit
    if comparator == "==":
        return value == limit
    if comparator == "in":
        if isinstance(limit, (list, tuple)) and len(limit) == 2 and all(
            isinstance(x, (int, float)) for x in limit
        ):
            return limit[0] <= value <= limit[1]
        return value in (limit or [])
    raise ValueError(f"unknown comparator {comparator!r}")


# ---------------------------------------------------------------- globs

_glob_cache: dict[str, re.Pattern] = {}


def glob_to_regex(glob: str) -> re.Pattern:
    """Git-style glob: ``**`` crosses directories, ``*`` and ``?`` don't. A trailing ``/`` means a folder."""
    if glob in _glob_cache:
        return _glob_cache[glob]
    g = glob.strip().lstrip("/")
    if g.endswith("/"):
        g += "**"
    i, out = 0, []
    while i < len(g):
        c = g[i]
        if g.startswith("**/", i):
            out.append("(?:.*/)?")
            i += 3
        elif g.startswith("**", i):
            out.append(".*")
            i += 2
        elif c == "*":
            out.append("[^/]*")
            i += 1
        elif c == "?":
            out.append("[^/]")
            i += 1
        else:
            out.append(re.escape(c))
            i += 1
    pat = re.compile("^" + "".join(out) + "$")
    _glob_cache[glob] = pat
    return pat


def glob_match(path: str, globs: Iterable[str]) -> bool:
    path = path.replace("\\", "/").lstrip("/")
    return any(glob_to_regex(g).match(path) for g in globs if g)


# ---------------------------------------------------------------- time

def utcnow() -> _dt.datetime:
    return _dt.datetime.now(_dt.timezone.utc)


def parse_time(s: str | None) -> _dt.datetime | None:
    if not s:
        return None
    s = s.strip().replace("Z", "+00:00")
    try:
        t = _dt.datetime.fromisoformat(s)
    except ValueError:
        return None
    if t.tzinfo is None:
        t = t.replace(tzinfo=_dt.timezone.utc)
    return t


def iso(t: _dt.datetime) -> str:
    return t.astimezone(_dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


# ---------------------------------------------------------------- workflow plumbing

def set_output(name: str, value: Any) -> None:
    """Write a step output (``$GITHUB_OUTPUT``); prints it when run locally."""
    if not isinstance(value, str):
        value = json.dumps(value)
    path = os.environ.get("GITHUB_OUTPUT")
    if path:
        with open(path, "a", encoding="utf-8") as f:
            if "\n" in value or "\r" in value:
                # a random delimiter, so a value can never end the block early and inject outputs
                import uuid
                delim = f"ghadelimiter_{uuid.uuid4()}"
                f.write(f"{name}<<{delim}\n{value}\n{delim}\n")
            else:
                f.write(f"{name}={value}\n")
    else:
        print(f"::output {name}={value}")


def append_step_summary(markdown: str) -> None:
    path = os.environ.get("GITHUB_STEP_SUMMARY")
    if path:
        with open(path, "a", encoding="utf-8") as f:
            f.write(markdown + "\n")


def load_event(path: str | None = None) -> dict:
    path = path or os.environ.get("GITHUB_EVENT_PATH")
    if not path or not os.path.exists(path):
        return {}
    return load_json(path)


def split_repo(full: str) -> tuple[str, str]:
    if not full or "/" not in full:
        raise CourseError(f"expected owner/repo, got {full!r}")
    owner, repo = full.split("/", 1)
    return owner, repo


def docs_base_from_env() -> str | None:
    """COURSE_DOCS_URL, else the course repo's Pages address from COURSE_REPO (owner/name)."""
    url = os.environ.get("COURSE_DOCS_URL") or ""
    if url:
        return url.rstrip("/")
    repo = os.environ.get("COURSE_REPO") or ""
    if "/" in repo:
        owner, name = repo.split("/", 1)
        return f"https://{owner.lower()}.github.io/{name}"
    return None


def load_course_yml(path: str | os.PathLike) -> dict:
    """The student's ``course.yml`` (name, language, pro). Missing file -> defaults."""
    p = Path(path)
    data = load_yaml(p) if p.exists() else {}
    data = data or {}
    data["language"] = norm_lang(data.get("language"))
    data["pro"] = bool(data.get("pro", False))
    return data


def load_roster(course_root: str | os.PathLike) -> dict:
    p = Path(course_root) / "roster.yml"
    return (load_yaml(p) or {}) if p.exists() else {}


def student_of_repo(roster: dict, repo: str | None) -> str | None:
    """The roster student whose repo this is (``<org>/<github>-robot``), or None."""
    org = roster.get("org") or ""
    for s in roster.get("students") or []:
        if f"{org}/{s.get('github')}-robot".lower() == (repo or "").lower():
            return str(s["github"])
    return None


def app_login(roster: dict) -> str | None:
    """The course App's bot login (``<appSlug>[bot]``): it authors every course comment and the
    materials commits. Falls back to the older ``bot:`` key."""
    slug = (roster or {}).get("appSlug")
    if slug:
        return f"{slug}[bot]"
    return (roster or {}).get("bot") or None


# ---------------------------------------------------------------- untrusted text

def neutralize(text: Any) -> Any:
    """Make student-controlled (or model-written) text safe to put into a course comment: it can't
    open or close an HTML comment (so it can't forge a hidden ``<!-- courseauto:... -->`` marker
    such as the checklist state) and it can't @-mention anyone."""
    if not isinstance(text, str):
        return text
    text = text.replace("<!--", "&lt;!--").replace("-->", "--&gt;")
    return re.sub(r"@(?=[A-Za-z0-9])", "@​", text)    # a zero-width space breaks the mention


def neutralize_all(obj: Any, skip: tuple = ()) -> Any:
    """``neutralize`` every string in a JSON-like value (keys starting with ``_`` and ``skip`` keys
    are left alone: internal paths)."""
    if isinstance(obj, str):
        return neutralize(obj)
    if isinstance(obj, list):
        return [neutralize_all(x, skip) for x in obj]
    if isinstance(obj, dict):
        return {k: (v if (isinstance(k, str) and (k.startswith("_") or k in skip)) else neutralize_all(v, skip))
                for k, v in obj.items()}
    return obj


TRUSTED_ASSOCIATIONS = ("OWNER", "MEMBER", "COLLABORATOR")


def may_act_for_student(login: str | None, repo: str | None, roster: dict, *, also: tuple = (),
                        association: str | None = None) -> bool:
    """Student repos are public: anyone on GitHub can comment on a PR or open an issue there. A
    course command (``/hint``, ``/event-start``, a robot run) counts only from the repo's student,
    the mentor, or ``also`` (e.g. the PR's author). Without a roster entry for the repo (local
    runs, tests), fall back to GitHub's author_association: org members and collaborators."""
    login = (login or "").lower()
    if not login:
        return False
    student = student_of_repo(roster, repo)
    people = {x.lower() for x in (student, roster.get("mentor"), *also) if x}
    if login in people:
        return True
    if student is None:
        return (association or "").upper() in TRUSTED_ASSOCIATIONS
    return False


def run_cli(main) -> None:
    """Run a CLI ``main`` and turn CourseError into a clean message + exit code 2."""
    import sys

    try:
        code_ = main()
    except CourseError as e:
        print(f"error: {e}", file=sys.stderr)
        sys.exit(2)
    sys.exit(code_ or 0)
