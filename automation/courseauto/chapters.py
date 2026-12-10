"""Load ``chapters/order.yml`` and each ``chapters/<folder>/chapter.yml``.

Chapters that are not written yet simply have no folder (or no chapter.yml); everything here
tolerates that: ``Course.chapter(id)`` returns a stub with the order.yml metadata and
``exists = False``.
"""

from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from .common import DEFAULT_COURSE_ROOT, CourseError, load_yaml, tr

PRO_ID = "pro"


@dataclass
class Chapter:
    id: str
    folder: str
    data: dict = field(default_factory=dict)  # chapter.yml merged over the order.yml entry
    exists: bool = False
    path: Path | None = None

    # ------------------------------------------------------------ simple fields
    def title(self, lang: str) -> str:
        return tr(self.data.get("title"), lang) or self.id

    @property
    def hours(self) -> float:
        return float(self.data.get("hours") or 0)

    @property
    def phase(self) -> int:
        return int(self.data.get("phase") or 0)

    @property
    def milestone(self) -> bool:
        return bool(self.data.get("milestone"))

    @property
    def allowed_files(self) -> list[str]:
        return list(self.data.get("allowedFiles") or [])

    @property
    def own_files(self) -> list[str]:
        """Optional ``ownFiles``: files the student created earlier that this chapter may touch."""
        return list(self.data.get("ownFiles") or [])

    @property
    def tasks(self) -> list[dict]:
        return list(self.data.get("tasks") or [])

    @property
    def checks(self) -> list[dict]:
        return list(self.data.get("checks") or [])

    def task(self, n: Any) -> dict | None:
        for t in self.tasks:
            if str(t.get("n")) == str(n):
                return t
        return None

    def check(self, check_id: str) -> dict | None:
        for c in self.checks:
            if c.get("id") == check_id:
                return c
        return None

    def pain_tasks(self) -> list[dict]:
        return [t for t in self.tasks if t.get("pain")]

    @property
    def proof(self) -> dict:
        return dict(self.data.get("proof") or {})

    @property
    def materials_dir(self) -> Path | None:
        return self.path / "materials" if self.path else None

    def __repr__(self) -> str:  # pragma: no cover
        return f"Chapter({self.id!r}, exists={self.exists})"


class Course:
    """The course repo's chapter list. ``root`` is the course repo root."""

    def __init__(self, root: str | os.PathLike | None = None):
        self.root = Path(root) if root else DEFAULT_COURSE_ROOT
        order_path = self.root / "chapters" / "order.yml"
        if not order_path.exists():
            raise CourseError(f"missing {order_path}")
        order = load_yaml(order_path) or {}
        self.order: list[dict] = list(order.get("chapters") or [])
        if not self.order:
            raise CourseError(f"{order_path} has no chapters")
        self._cache: dict[str, Chapter] = {}
        self._by_id = {str(e["id"]): e for e in self.order}

    # ------------------------------------------------------------ lookup
    @property
    def ids(self) -> list[str]:
        return [str(e["id"]) for e in self.order]

    def core_ids(self) -> list[str]:
        """The strict sequence (everything that blocks), i.e. without optional entries."""
        return [str(e["id"]) for e in self.order if not (e.get("unlock") or {}).get("requires")]

    def entry(self, chapter_id: str) -> dict:
        chapter_id = normalize_id(chapter_id)
        if chapter_id not in self._by_id:
            raise CourseError(f"unknown chapter {chapter_id!r} (not in order.yml)")
        return self._by_id[chapter_id]

    def has(self, chapter_id: str) -> bool:
        return normalize_id(chapter_id) in self._by_id

    def by_folder(self, folder: str) -> str | None:
        for e in self.order:
            if e.get("folder") == folder:
                return str(e["id"])
        return None

    def chapter(self, chapter_id: str) -> Chapter:
        chapter_id = normalize_id(chapter_id)
        if chapter_id in self._cache:
            return self._cache[chapter_id]
        e = self.entry(chapter_id)
        folder = e["folder"]
        cdir = self.root / "chapters" / folder
        yml = cdir / "chapter.yml"
        data = dict(e)
        exists = yml.exists()
        if exists:
            loaded = load_yaml(yml) or {}
            data.update(loaded)
            if str(loaded.get("id", chapter_id)) != chapter_id:
                raise CourseError(f"{yml}: id {loaded.get('id')!r} doesn't match order.yml {chapter_id!r}")
        ch = Chapter(id=chapter_id, folder=folder, data=data, exists=exists, path=cdir)
        self._cache[chapter_id] = ch
        return ch

    def existing(self) -> list[str]:
        return [i for i in self.ids if self.chapter(i).exists]

    def index(self, chapter_id: str) -> int:
        return self.ids.index(normalize_id(chapter_id))

    # ------------------------------------------------------------ unlock rules
    def first(self) -> str:
        return self.ids[0]

    def next_chapters(self, merged_id: str, pro: bool = False) -> list[str]:
        """Chapters that unlock when ``merged_id`` is merged (core next + optional ones)."""
        merged_id = normalize_id(merged_id)
        out = []
        for e in self.order:
            u = e.get("unlock") or {}
            if str(u.get("after")) != merged_id:
                continue
            req = u.get("requires")
            if req == "pro" and not pro:
                continue
            out.append(str(e["id"]))
        return out

    def is_blocking(self, chapter_id: str) -> bool:
        u = self.entry(chapter_id).get("unlock") or {}
        return u.get("blocking", True) is not False

    def before(self, chapter_id: str, pro: bool = False) -> list[str]:
        """Every chapter a student has merged before starting ``chapter_id`` (order.yml order).

        Optional chapters are included only when ``pro`` is set and they unlock earlier.
        """
        target = self.index(chapter_id)
        out = []
        for i, e in enumerate(self.order[:target]):
            req = (e.get("unlock") or {}).get("requires")
            if req == "pro" and not pro:
                continue
            out.append(str(e["id"]))
        return out

    def latest_milestone_before(self, chapter_id: str) -> str | None:
        prev = [i for i in self.before(chapter_id) if self.entry(i).get("milestone")]
        return prev[-1] if prev else None


def normalize_id(chapter_id: Any) -> str:
    s = str(chapter_id).strip()
    low = s.lower()
    if low in ("pro", "robot-prep"):
        return low
    if low.startswith("m") and low[1:].isdigit():
        return "M" + low[1:]
    return s


def docs_url(base: str | None, lang: str, folder: str, anchor: str | None = None) -> str | None:
    """Link to a chapter page on the docs site (mkdocs-static-i18n: en at root, he under /he/)."""
    if not base:
        return None
    base = base.rstrip("/")
    prefix = "he/" if lang == "he" else ""
    url = f"{base}/{prefix}chapters/{folder}/"
    if anchor:
        url += "#" + anchor.lstrip("#")
    return url


def docs_link(base: str | None, lang: str, link: str) -> str | None:
    """Turn a chapter.yml hint ``link`` like ``chapters/ch1_2.md#motion-magic`` into a site URL."""
    if not base or not link:
        return None
    if link.startswith("http"):
        return link
    path, _, anchor = link.partition("#")
    path = path.lstrip("/")
    if path.endswith(".md"):
        path = path[:-3] + "/"
    prefix = "he/" if lang == "he" else ""
    url = f"{base.rstrip('/')}/{prefix}{path}"
    return url + ("#" + anchor if anchor else "")
