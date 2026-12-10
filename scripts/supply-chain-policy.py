#!/usr/bin/env python3
"""Keep the advisory exception list and cargo-deny/cargo-audit in agreement.

State lives in docs/security/advisory-exceptions.toml. This script:

    --sync    rewrite the generated ignore block in deny.toml from that file
    --check   fail if the block is stale, an exception is expired, or it names
              a crate/version that is no longer in Cargo.lock
    --audit-ignore-args
              print `--ignore ID` arguments for cargo audit

Exit status: 0 ok, 1 policy violation, 2 usage error.

A local run never "passes silently": if a required file is missing or
malformed, the script fails and says what to do.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import re
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXCEPTIONS = ROOT / "docs" / "security" / "advisory-exceptions.toml"
DENY = ROOT / "deny.toml"
LOCK = ROOT / "Cargo.lock"

BEGIN = "# BEGIN GENERATED ADVISORY EXCEPTIONS (scripts/supply-chain-policy.py --sync)"
END = "# END GENERATED ADVISORY EXCEPTIONS"

REQUIRED_FIELDS = (
    "id",
    "crate",
    "version",
    "added",
    "expires",
    "owner",
    "advisory",
    "reason",
)


class Problem(Exception):
    pass


def parse_date(value: str, field: str, entry_id: str) -> dt.date:
    try:
        return dt.date.fromisoformat(value)
    except ValueError as error:
        raise Problem(f"{entry_id}: {field} {value!r} is not YYYY-MM-DD") from error


def load_exceptions() -> list[dict[str, str]]:
    if not EXCEPTIONS.is_file():
        raise Problem(f"missing exception file: {EXCEPTIONS.relative_to(ROOT)}")
    try:
        data = tomllib.loads(EXCEPTIONS.read_text(encoding="utf-8"))
    except tomllib.TOMLDecodeError as error:
        raise Problem(f"{EXCEPTIONS.relative_to(ROOT)}: {error}") from error
    entries = data.get("exceptions")
    if not isinstance(entries, list):
        raise Problem(f"{EXCEPTIONS.relative_to(ROOT)} has no [[exceptions]] array")
    return entries


def load_lock() -> set[tuple[str, str]]:
    if not LOCK.is_file():
        raise Problem("Cargo.lock is missing")
    data = tomllib.loads(LOCK.read_text(encoding="utf-8"))
    return {
        (package.get("name", ""), package.get("version", ""))
        for package in data.get("package", [])
    }


def validate(entries: list[dict[str, str]], lock: set[tuple[str, str]]) -> list[str]:
    problems: list[str] = []
    today = dt.date.today()
    seen: set[tuple[str, str, str]] = set()
    for index, entry in enumerate(entries):
        label = entry.get("id") or f"exception #{index + 1}"
        for field in REQUIRED_FIELDS:
            if not str(entry.get(field, "")).strip():
                problems.append(f"{label}: missing or empty field {field!r}")
        if problems and any(label in problem for problem in problems[-len(REQUIRED_FIELDS):]):
            continue
        if not re.fullmatch(r"RUSTSEC-\d{4}-\d{4}", entry["id"]):
            problems.append(f"{label}: id is not RUSTSEC-YYYY-NNNN")
        if not entry["advisory"].startswith("https://rustsec.org/advisories/"):
            problems.append(f"{label}: advisory must link https://rustsec.org/advisories/")
        purl = (entry["crate"], entry["version"])
        if purl not in lock:
            problems.append(
                f"{label}: {purl[0]} {purl[1]} is not in Cargo.lock; "
                "delete the stale exception or fix the version"
            )
        key = (entry["id"], purl[0], purl[1])
        if key in seen:
            problems.append(
                f"{label}: duplicate exception for {entry['id']} {purl[0]} {purl[1]}"
            )
        seen.add(key)
        try:
            added = parse_date(entry["added"], "added", label)
            expires = parse_date(entry["expires"], "expires", label)
        except Problem as error:
            problems.append(str(error))
            continue
        if expires <= today:
            problems.append(
                f"{label}: exception expired on {expires} ({today}); "
                "upgrade the crate or renew with a reviewed reason"
            )
        if expires < added:
            problems.append(f"{label}: expires {expires} is before added {added}")
        if len(entry["reason"].strip().split()) < 8:
            problems.append(f"{label}: reason is too short to be a real justification")
    return problems


def render_block(entries: list[dict[str, str]]) -> str:
    lines = [BEGIN]
    if not entries:
        lines.append("ignore = []")
    else:
        lines.append("ignore = [")
        for entry in sorted(entries, key=lambda item: (item["crate"], item["id"])):
            reason = " ".join(entry["reason"].split())
            reason = reason.replace('"', "'")
            lines.append("    {")
            lines.append(f'        id = "{entry["id"]}",')
            lines.append(f'        reason = "{reason}",')
            lines.append(f'        expiry = "{entry["expires"]}",')
            lines.append("    },")
        lines.append("]")
    lines.append(END)
    return "\n".join(lines)


def current_block() -> str | None:
    if not DENY.is_file():
        raise Problem("deny.toml is missing")
    text = DENY.read_text(encoding="utf-8")
    if BEGIN not in text or END not in text:
        raise Problem(
            "deny.toml has no generated advisory block; add the BEGIN/END markers"
        )
    start = text.index(BEGIN)
    end = text.index(END) + len(END)
    return text[start:end]


def sync() -> None:
    entries = load_exceptions()
    block = render_block(entries)
    text = DENY.read_text(encoding="utf-8")
    if BEGIN not in text or END not in text:
        raise Problem(
            "deny.toml has no generated advisory block; add the BEGIN/END markers"
        )
    start = text.index(BEGIN)
    end = text.index(END) + len(END)
    DENY.write_text(text[:start] + block + text[end:], encoding="utf-8")
    print(f"synced {DENY.relative_to(ROOT)} from {EXCEPTIONS.relative_to(ROOT)}")


def check() -> int:
    entries = load_exceptions()
    problems = validate(entries, load_lock())
    expected = render_block(entries)
    actual = current_block()
    if expected != actual:
        problems.append(
            "deny.toml advisory block is stale; run "
            "python3 scripts/supply-chain-policy.py --sync"
        )
    if problems:
        for problem in problems:
            print(f"supply-chain policy error: {problem}", file=sys.stderr)
        return 1
    print(
        f"supply-chain policy OK ({len(entries)} advisory exception(s), "
        f"{len(load_lock())} locked packages)"
    )
    return 0


def audit_ignore_args() -> int:
    entries = load_exceptions()
    for entry in sorted(entries, key=lambda item: item["id"]):
        print(f"--ignore={entry['id']}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--sync", action="store_true")
    group.add_argument("--check", action="store_true")
    group.add_argument("--audit-ignore-args", action="store_true")
    group.add_argument("--json", action="store_true", help="print parsed exceptions")
    args = parser.parse_args()
    try:
        if args.sync:
            sync()
            return 0
        if args.check:
            return check()
        if args.audit_ignore_args:
            return audit_ignore_args()
        print(json.dumps(load_exceptions(), indent=2, sort_keys=True))
        return 0
    except Problem as error:
        print(f"supply-chain policy error: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())