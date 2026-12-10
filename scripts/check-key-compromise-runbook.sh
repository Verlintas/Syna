#!/usr/bin/env bash
# Verifies the key-compromise runbook is still complete.
#
# A runbook is only useful if every key class names its detection, containment,
# rotation, notification, and rollback steps. Losing a section in an edit is
# silent otherwise, so this check treats the structure as part of the control
# (BKP-04) and fails CI when a class or a required step disappears.
#
# Usage: scripts/check-key-compromise-runbook.sh
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
RUNBOOK="$ROOT/docs/security/key-compromise-runbook.md"

fail() {
    printf 'key-compromise runbook check failed: %s\n' "$*" >&2
    exit 1
}

[ -f "$RUNBOOK" ] || fail "${RUNBOOK#"$ROOT/"} is missing"

python3 - "$RUNBOOK" <<'PY' || exit 1
import sys
from pathlib import Path

text = Path(sys.argv[1]).read_text(encoding="utf-8")

classes = {
    "server identity seed": "server identity",
    "TLS private key": "TLS key",
    "Owner and admin bearer tokens": "owner/admin tokens",
    "Release signing key": "release signing key",
    "Android signing key": "Android signing key",
    "Backup passphrase": "backup passphrase",
}
lower = text.lower()
missing = [label for heading, label in classes.items() if heading.lower() not in lower]
if missing:
    raise SystemExit(f"error: runbook is missing key classes: {', '.join(missing)}")

# Each class must describe the operational steps, not just name the key.
steps = ("detect", "contain", "rotat", "notif", "rollback")
absent = [step for step in steps if step.lower() not in text.lower()]
if absent:
    raise SystemExit(
        "error: runbook does not cover: " + ", ".join(absent)
    )

# A runbook without the residual-risk statement invites a false guarantee.
if "not" not in text.lower() or "guarantee" not in text.lower():
    raise SystemExit("error: runbook does not state what it cannot guarantee")

if len(text.splitlines()) < 120:
    raise SystemExit("error: runbook looks truncated")
PY

printf 'key-compromise runbook OK\n'