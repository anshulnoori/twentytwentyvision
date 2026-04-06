#!/usr/bin/env python3

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

MARKER_RE = re.compile(r"^(\s*//)\s+\?(?=[A-Za-z0-9_}])")
SKIP_DIRS = {".git", ".gradle", ".idea", "build", "target", "node_modules", "out"}


def iter_kotlin_files(repo_root: Path):
    for path in repo_root.rglob("*.kt"):
        if any(part in SKIP_DIRS for part in path.parts):
            continue
        yield path


def normalize_markers(text: str) -> tuple[str, bool]:
    changed = False
    lines = text.splitlines(keepends=True)
    fixed_lines: list[str] = []

    for line in lines:
        fixed = MARKER_RE.sub(r"\1?", line)
        if fixed != line:
            changed = True
        fixed_lines.append(fixed)

    return "".join(fixed_lines), changed


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Fix Stonecutter marker spacing in Kotlin files."
    )
    parser.add_argument(
        "--check",
        action="store_true",
        help="Do not write files; exit non-zero if fixes are needed.",
    )
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parent.parent
    changed_files: list[Path] = []

    for path in iter_kotlin_files(repo_root):
        source = path.read_text(encoding="utf-8")
        fixed, changed = normalize_markers(source)
        if not changed:
            continue

        changed_files.append(path)
        if not args.check:
            path.write_text(fixed, encoding="utf-8")

    if not changed_files:
        print("Stonecutter markers OK")
        return 0

    for path in changed_files:
        print(path.relative_to(repo_root))

    if args.check:
        print("Stonecutter marker spacing issues found")
        return 1

    print(f"Fixed Stonecutter markers in {len(changed_files)} file(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
