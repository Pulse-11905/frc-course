"""MkDocs hook (mkdocs.yml `hooks:`): the FRC software versions in page text come from one place.

Pages write `{{ stack.wpilib }}`, `{{ stack.phoenix }}`, ... and the values live in mkdocs.yml under
`extra.stack`. The yearly upgrade (2026 -> 2027 and on) changes mkdocs.yml, not every page.
An unknown name fails the build, so a typo can't reach the site.

The syntax matches mkdocs-macros, so the pages keep working if the site ever switches to it.
"""

from __future__ import annotations

import re

from mkdocs.exceptions import PluginError

PLACEHOLDER = re.compile(r"\{\{\s*stack\.([A-Za-z0-9_]+)\s*\}\}")


def on_page_markdown(markdown, page, config, files):  # noqa: ARG001 (MkDocs hook signature)
    stack = (config.extra or {}).get("stack") or {}

    def value(match: re.Match) -> str:
        name = match.group(1)
        if name not in stack:
            raise PluginError(
                f"{page.file.src_uri}: {{{{ stack.{name} }}}} isn't in extra.stack in mkdocs.yml "
                f"(known: {', '.join(sorted(stack))})"
            )
        return str(stack[name])

    return PLACEHOLDER.sub(value, markdown)
