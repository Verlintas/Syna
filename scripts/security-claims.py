#!/usr/bin/env python3
"""Fail on security claims that are not qualified or allow-listed (BASE-03/DOC-02).

What is scanned
---------------
* Claim surfaces: ``README.md``, ``SECURITY.md``, ``docs/security-status.md``,
  ``docs/release-notes-template.md``, ``docs/release-notes/*.md`` and
  ``site/*.html``.
* Documentation: ``docs/*.md`` and ``docs/security/*.md``.
* Android user-visible strings: ``res/values/strings.xml`` and Kotlin string
  literals under ``android/app/src/main``.

Rules
-----
1. An **absolute** word (``secure``, ``anonymous``, ``guarantee``, ...) is a
   claim wherever it appears. It passes when the claim's own sentence carries a
   limiting qualifier ("unaudited", "not a ... guarantee"), when a page-level
   status is in the immediate window, or when the line matches a justified
   allow-list entry.
2. A **descriptive** word (``encrypted``, ``end-to-end``, ``private``, ...) is a
   claim on a claim surface. The whole page must state that the build is
   unaudited/pre-release; otherwise the line fails unless allow-listed.
3. A positive **security-audit** statement fails unless negated. Audit-log
   sentences ("admin actions are audited") are not security claims and are
   recognised separately.
4. Every allow-list entry must match at least one line, so the list cannot rot.

Usage::

    python3 scripts/security-claims.py          # check (CI)
    python3 scripts/security-claims.py --list   # print the allow-list
"""

from __future__ import annotations

import re
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ALLOWLIST = ROOT / "docs" / "security" / "claims-allowlist.toml"

QUALIFIER = re.compile(
    r"unaudited|not audited|not been audited|no external audit|no independent audit"
    r"|pre-release|prerelease|no guarantee|not a guarantee|cannot guarantee"
    r"|do not use|not production-ready|not production ready",
    re.IGNORECASE,
)
NEGATION = re.compile(
    r"\b(not|no|never|cannot|can't|does not|do not|doesn't|don't|isn't|is not"
    r"|without|none|nothing|non-goals?|fails? closed|will not|won't|must not|may not"
    r"|residual|accepted risk|out of scope|outside the|beyond the"
    r"|limited|limitation|weaker|partial|not full"
    r"|does not guarantee|cannot guarantee)\b",
    re.IGNORECASE,
)
ABSOLUTE = re.compile(
    r"(?<![\w-])(secure|secured|unbreakable|military-grade|military grade|anonymous"
    r"|anonymity|guarantee|guaranteed|fully private|completely private"
    r"|nobody can read|no one can read|cannot be read|can not be read"
    r"|zero-knowledge|watertight|tamper-proof|tamperproof)\b",
    re.IGNORECASE,
)
DESCRIPTIVE = re.compile(
    r"\b(encrypt(?:ed|ion|s|ing)?|end-to-end|e2ee|private|privacy)\b",
    re.IGNORECASE,
)
AUDIT_CLAIM = re.compile(
    r"\b(?:independently|externally|security|code|protocol|cryptography"
    r"|implementation|codebase)\s+(?:\w+\s+)?audited\b"
    r"|\b(?:has|have|is|was|are|been)\s+(?:been\s+)?(?:independently\s+|externally\s+)?audited\b",
    re.IGNORECASE,
)
AUDIT_LOG_CONTEXT = re.compile(
    r"\b(audit[- ]log|logs?|actions?|records?|events?|append-only|operations?"
    r"|mutations?|requests?|break-glass|admin)\b",
    re.IGNORECASE,
)
AUDITED_NEGATED = re.compile(
    r"unaudited|\b(?:not|never|no|non-?|without)\b[^.]{0,24}\baudited\b",
    re.IGNORECASE,
)

SURFACES = (
    "README.md",
    "SECURITY.md",
    "docs/security-status.md",
    "docs/release-notes-template.md",
)
SURFACE_GLOBS = ("site/*.html", "docs/release-notes/*.md")
DOC_GLOBS = ("docs/*.md", "docs/security/*.md")
EXEMPT_PREFIXES = ("docs/reviews/",)

MAX_LOCAL_WINDOW = 3


def load_allowlist() -> list[dict[str, str]]:
    if not ALLOWLIST.is_file():
        print(f"error: missing {ALLOWLIST.relative_to(ROOT)}", file=sys.stderr)
        raise SystemExit(1)
    try:
        data = tomllib.loads(ALLOWLIST.read_text(encoding="utf-8"))
    except tomllib.TOMLDecodeError as problem:
        print(f"error: {ALLOWLIST.relative_to(ROOT)}: {problem}", file=sys.stderr)
        raise SystemExit(1)
    entries = data.get("allow", [])
    for index, entry in enumerate(entries):
        for key in ("path", "pattern", "reason"):
            if not str(entry.get(key, "")).strip():
                print(
                    f"error: claims allow-list entry {index} is missing {key}",
                    file=sys.stderr,
                )
                raise SystemExit(1)
    return entries


def ui_strings(path: Path) -> list[tuple[int, str]]:
    """User-visible text only: XML string bodies and Kotlin string literals."""
    text = path.read_text(encoding="utf-8", errors="replace")
    rows: list[tuple[int, str]] = []
    if path.suffix == ".xml":
        for number, line in enumerate(text.splitlines(), 1):
            match = re.search(r">([^<>]{4,})<", line)
            if match:
                rows.append((number, match.group(1)))
        return rows
    for number, line in enumerate(text.splitlines(), 1):
        for match in re.finditer(r'"((?:[^"\\]|\\.){4,300})"', line):
            literal = match.group(1)
            # Identifiers, log tags, and format strings are not UI copy.
            if re.fullmatch(r"[A-Za-z0-9_.\-/:]+", literal):
                continue
            rows.append((number, literal))
    return rows


def targets():
    seen: set[Path] = set()

    def emit(path: Path, surface: bool, ui: bool):
        if path in seen or not path.is_file():
            return None
        seen.add(path)
        if str(path.relative_to(ROOT)).startswith(EXEMPT_PREFIXES):
            return None
        return path, ("ui" if ui else "surface" if surface else "doc")

    for name in SURFACES:
        result = emit(ROOT / name, True, False)
        if result:
            yield result
    for pattern in SURFACE_GLOBS:
        for path in sorted(ROOT.glob(pattern)):
            result = emit(path, True, False)
            if result:
                yield result
    for pattern in DOC_GLOBS:
        for path in sorted(ROOT.glob(pattern)):
            result = emit(path, False, False)
            if result:
                yield result
    android = ROOT / "android" / "app" / "src" / "main"
    for path in sorted(android.rglob("strings.xml")):
        result = emit(path, False, True)
        if result:
            yield result
    for path in sorted(android.rglob("*.kt")):
        result = emit(path, False, True)
        if result:
            yield result


def paragraph_text(lines: list[str], index: int) -> tuple[str, int]:
    """Returns the paragraph containing `index` and the offset of that line."""
    start = index
    while start > 0 and lines[start - 1].strip():
        start -= 1
    end = index
    while end + 1 < len(lines) and lines[end + 1].strip():
        end += 1
    text = "\n".join(lines[start : end + 1])
    offset = sum(len(line) + 1 for line in lines[start:index])
    return text, offset


def sentence_window(text: str, position: int) -> tuple[str, int]:
    """Returns the claim's sentence and the claim's offset inside it."""
    left = max(0, position - 320)
    right = min(len(text), position + 320)
    window = text[left:right]
    local = position - left
    boundaries = [match.start() for match in re.finditer(r"(?<=[.!?])\s+", window)]
    before = [point for point in boundaries if point < local]
    after = [point for point in boundaries if point > local]
    start = before[-1] + 1 if before else 0
    end = after[0] if after else len(window)
    return window[start:end], local - start


def claim_clause(sentence: str, position: int) -> str:
    """The part of the sentence that governs the claim.

    A negation only qualifies a claim it precedes: "not a security guarantee"
    qualifies, but "secure, with no metadata" does not. Splitting a comma list
    is wrong here because "not a security, moderation, or E2EE guarantee" is
    one negation over a list.
    """
    return sentence[:position]


def locally_qualified(lines: list[str], index: int, position: int = 0) -> bool:
    # Qualification is sentence-scoped for "unaudited"/"pre-release" and
    # clause-scoped for negations, so "no metadata" two clauses away cannot
    # excuse an unrelated "secure" claim.
    text, offset = paragraph_text(lines, index)
    sentence, claim_offset = sentence_window(text, offset + position)
    if QUALIFIER.search(sentence):
        return True
    if NEGATION.search(claim_clause(sentence, claim_offset)):
        return True
    # A page-level status ("unaudited") in the immediate window also qualifies.
    start = max(0, index - MAX_LOCAL_WINDOW)
    end = min(len(lines), index + MAX_LOCAL_WINDOW + 1)
    return bool(QUALIFIER.search("\n".join(lines[start:end])))


def audited_is_positive(line: str) -> bool:
    if AUDITED_NEGATED.search(line):
        return False
    if AUDIT_LOG_CONTEXT.search(line):
        return False
    return bool(AUDIT_CLAIM.search(line))


def main() -> int:
    allowlist = load_allowlist()
    used = [False] * len(allowlist)
    problems: list[str] = []
    android_pages = 0
    android_qualified = 0

    for path, kind in targets():
        relative = str(path.relative_to(ROOT))
        entries = [
            (index, entry)
            for index, entry in enumerate(allowlist)
            if path.match(str(entry["path"]))
        ]

        if kind == "ui":
            rows = ui_strings(path)
            lines = [text for _number, text in rows]
            number_of = [number for number, _text in rows]
            page_text = path.read_text(encoding="utf-8", errors="replace")
        else:
            lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
            number_of = list(range(1, len(lines) + 1))
            page_text = "\n".join(lines)

        page_qualified = bool(QUALIFIER.search(page_text))
        page_has_claims = bool(DESCRIPTIVE.search(page_text))
        if kind == "ui":
            android_pages += 1
            android_qualified += 1 if page_qualified else 0
        elif kind == "surface" and page_has_claims and not page_qualified:
            problems.append(
                f"{relative}: claim surface makes encryption/privacy claims but "
                "does not state anywhere that the build is unaudited/pre-release"
            )

        for index, text in enumerate(lines):
            stripped = text.strip()
            if not stripped:
                continue
            matched = None
            for entry_index, entry in entries:
                if re.search(str(entry["pattern"]), text):
                    matched = entry_index
                    break

            bad: list[str] = []
            absolute = ABSOLUTE.search(text)
            if absolute and not locally_qualified(lines, index, absolute.start()):
                bad.append(f"absolute claim {absolute.group(0)!r}")
            descriptive = DESCRIPTIVE.search(text)
            if kind == "surface" and descriptive and not page_qualified:
                bad.append(f"claim word {descriptive.group(0)!r} with no page-level status")
            if audited_is_positive(text):
                bad.append("positive security-audit claim")

            if matched is not None:
                used[matched] = True
            elif bad:
                problems.append(
                    f"{relative}:{number_of[index]}: {'; '.join(bad)} — {stripped[:140]}"
                )

    # The app is one UI, not one page per Kotlin file: require at least one
    # unaudited/pre-release statement somewhere in the Android UI strings.
    if android_pages and not android_qualified:
        problems.append(
            "android/app/src/main: no unaudited/pre-release statement in any UI string"
        )

    for index, entry in enumerate(allowlist):
        if not used[index]:
            problems.append(
                f"{ALLOWLIST.relative_to(ROOT)}: entry {entry['path']!r} / "
                f"{entry['pattern']!r} no longer matches any line"
            )

    if problems:
        for problem in problems:
            print(f"error: {problem}", file=sys.stderr)
        print(f"security claims FAILED ({len(problems)} problem(s))", file=sys.stderr)
        print(
            "Fix the copy, add an 'unaudited' qualifier, or add a justified "
            f"entry to {ALLOWLIST.relative_to(ROOT)}.",
            file=sys.stderr,
        )
        return 1
    print(
        f"security claims OK: {len(allowlist)} justified exception(s); "
        f"{android_qualified} Android UI file(s) carry the pre-release status"
    )
    return 0


if __name__ == "__main__":
    if "--list" in sys.argv[1:]:
        for entry in load_allowlist():
            print(f"{entry['path']}: {entry['pattern']} — {entry['reason']}")
        raise SystemExit(0)
    sys.exit(main())