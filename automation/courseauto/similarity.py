"""Quiet copy signal for the mentor page (plan 10 §2).

For each chapter, compare every student's merged diff with every other student's diff of the
same chapter: keep only added Java lines, strip comments, replace string/number literals and
identifiers with placeholders (so renaming doesn't hide copying), cut into token shingles and
take the Jaccard index. Everyone solves the same tasks, so the threshold is loose (only very
similar pairs show up) and the result goes to the mentor page only, never to students.
"""

from __future__ import annotations

import itertools
import re

SHINGLE = 8           # tokens per shingle
THRESHOLD = 0.75      # Jaccard at or above this is "worth a look"
MIN_SHINGLES = 25     # tiny diffs say nothing

JAVA_KEYWORDS = set("""
abstract assert boolean break byte case catch char class const continue default do double else
enum extends final finally float for goto if implements import instanceof int interface long
native new package private protected public return short static strictfp super switch
synchronized this throw throws transient try void volatile while var record yield sealed permits
true false null
""".split())

_TOKEN = re.compile(r"[A-Za-z_$][\w$]*|\d[\w.]*|\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|==|!=|<=|>=|&&|\|\||->|::|\S")


def added_lines(diff: str, exts: tuple[str, ...] = (".java",)) -> str:
    """Added lines of a unified diff, only for files with these extensions."""
    out, keep = [], False
    for line in (diff or "").splitlines():
        if line.startswith("+++ "):
            path = line[4:].strip()
            keep = path.endswith(exts)
            continue
        if line.startswith("diff --git") or line.startswith("--- "):
            continue
        if keep and line.startswith("+"):
            out.append(line[1:])
    return "\n".join(out)


def strip_comments(code: str) -> str:
    code = re.sub(r"/\*.*?\*/", " ", code, flags=re.S)
    code = re.sub(r"//[^\n]*", " ", code)
    return code


def tokens(code: str) -> list[str]:
    out = []
    for t in _TOKEN.findall(strip_comments(code)):
        if t[0] in "\"'":
            out.append("S")
        elif t[0].isdigit():
            out.append("N")
        elif t[0].isalpha() or t[0] in "_$":
            out.append(t if t in JAVA_KEYWORDS else "ID")
        else:
            out.append(t)
    return out


def shingles(toks: list[str], k: int = SHINGLE) -> set[tuple[str, ...]]:
    return {tuple(toks[i:i + k]) for i in range(max(0, len(toks) - k + 1))}


def jaccard(a: set, b: set) -> float:
    if not a or not b:
        return 0.0
    return len(a & b) / len(a | b)


def compare(diffs: dict[str, str], threshold: float = THRESHOLD) -> list[dict]:
    """``diffs``: student -> unified diff text. Returns flagged pairs, most similar first."""
    sh = {s: shingles(tokens(added_lines(d))) for s, d in diffs.items()}
    flags = []
    for a, b in itertools.combinations(sorted(sh), 2):
        if len(sh[a]) < MIN_SHINGLES or len(sh[b]) < MIN_SHINGLES:
            continue
        score = jaccard(sh[a], sh[b])
        if score >= threshold:
            flags.append({"a": a, "b": b, "score": round(score, 3)})
    return sorted(flags, key=lambda f: -f["score"])
