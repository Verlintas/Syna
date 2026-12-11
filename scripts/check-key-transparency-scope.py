#!/usr/bin/env python3
"""Check the MET-11 key-transparency decision record (documentation control).

The control is a scope decision, so the "test" is a content check: the record
must keep the v1 assumptions, the shipped mechanisms, the residual risks, and the
triggers that reopen the decision. It must also stay linked from the control
register. This is not a security proof; it stops the decision from silently
shrinking.
"""

from __future__ import annotations

import re
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RECORD = ROOT / "docs" / "security" / "key-transparency.md"
REGISTER = ROOT / "docs" / "security" / "controls.toml"

REQUIRED = {
    "the ID commits to the key": r"H\(ik_sign\)\[0\.\.16\]",
    "no key rotation in v1": r"no key rotation in v1",
    "single device": r"one device|single device|device_id = 0",
    "no AKD shipped in v1": r"does not ship an AKD",
    "no Merkle log shipped in v1": r"Merkle",
    "shipped checkpoint exchange": r"GroupCheckpoint",
    "shipped safety numbers": r"Safety numbers|safety numbers",
    "residual consistent liar": r"lies consistently to every client",
    "residual withholding": r"Withholding",
    "residual colluding members": r"Colluding members",
    "residual no third-party proof": r"No third-party proof",
    "residual lone client": r"[Ll]one client has nothing to compare",
    "revisit on rotation": r"Same-ID key rotation",
    "revisit on multi-device": r"Multi-device or device certificates",
    "revisit on federation": r"Federation or a shared identity directory",
    "link to MET-11": r"MET-11",
    "link to threat model": r"docs/threat-model\.md",
}


def fail(message: str) -> None:
    print(f"error: {message}", file=sys.stderr)
    raise SystemExit(1)


def main() -> None:
    if not RECORD.is_file():
        fail(f"missing {RECORD.relative_to(ROOT)}")
    text = RECORD.read_text(encoding="utf-8")
    # Markdown emphasis and code ticks must not hide a required phrase; keep
    # underscores because protocol identifiers use them.
    normalized = re.sub(r"[*`]", "", text)

    missing = [
        label for label, pattern in REQUIRED.items() if not re.search(pattern, normalized)
    ]
    if missing:
        fail("key-transparency decision is incomplete: " + ", ".join(missing))

    register = tomllib.loads(REGISTER.read_text(encoding="utf-8"))
    controls = {
        str(entry.get("id")): entry for entry in register.get("controls", [])
    }
    entry = controls.get("MET-11")
    if entry is None:
        fail("MET-11 is missing from docs/security/controls.toml")
    evidence = [str(item) for item in entry.get("evidence", [])]
    if "docs/security/key-transparency.md" not in evidence:
        fail("MET-11 evidence does not list docs/security/key-transparency.md")
    if entry.get("status") not in {"verified", "implemented"}:
        fail(f"MET-11 status is {entry.get('status')!r}, expected verified or implemented")

    print(
        "key-transparency scope: decision, shipped mechanisms, residual risks, "
        "and revisit triggers present; MET-11 evidence links the record"
    )


if __name__ == "__main__":
    main()
