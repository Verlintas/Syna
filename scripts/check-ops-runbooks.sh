#!/usr/bin/env bash
# Verifies the operational runbooks still cover the controls that depend on them.
#
# OPS-02..OPS-08 are documentation-and-process controls. They rot silently: a
# section is deleted, a link breaks, or an alert rule loses its threshold. This
# checker treats the required sections as part of the control, so a deletion is
# a CI failure rather than a discovery during an incident.
#
# Usage: scripts/check-ops-runbooks.sh
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

python3 - <<'PY' || exit 1
from pathlib import Path

problems: list[str] = []


def require(path: str, needles: list[str], label: str) -> None:
    file = Path(path)
    if not file.is_file():
        problems.append(f"{label}: {path} is missing")
        return
    text = file.read_text(encoding="utf-8")
    for needle in needles:
        if needle.lower() not in text.lower():
            problems.append(f"{label}: {path} does not mention {needle!r}")


# OPS-02 incident response: the key-compromise runbook is the IR runbook.
require(
    "docs/security/key-compromise-runbook.md",
    ["detect", "contain", "rotat", "notif", "rollback", "what this runbook cannot guarantee"],
    "OPS-02",
)

# OPS-03 monitoring: metrics endpoint plus alert rules with thresholds.
require(
    "docs/self-hosting.md",
    ["SYNA_OPS_METRICS", "alert", "for:", "severity"],
    "OPS-03",
)
require(
    "docs/server.md",
    ["/v1/ops/metrics", "failed_admissions_per_min", "certificate_expiry_seconds"],
    "OPS-03",
)

# OPS-04 backup retention and offsite custody.
require(
    "docs/backup.md",
    ["retention", "off-host", "passphrase"],
    "OPS-04",
)

# OPS-05 self-hosting hardening guide.
require(
    "docs/self-hosting.md",
    ["systemd", "luks2", "firewall", "dedicated service account", "0700"],
    "OPS-05",
)

# OPS-06 disclosure process.
require(
    "SECURITY.md",
    ["reporting a vulnerability", "disclosure", "scope"],
    "OPS-06",
)

# OPS-07 user guidance: honest security status.
require(
    "docs/security-status.md",
    ["not protected", "unaudited", "metadata"],
    "OPS-07",
)

# OPS-08 rollback.
require(
    "docs/release.md",
    ["rollback", "versioncode", "compatibility"],
    "OPS-08",
)

if problems:
    for problem in problems:
        print(f"error: {problem}")
    raise SystemExit(1)
print("ops runbooks OK: incident, monitoring, backup custody, hardening, disclosure, user guidance, rollback")
PY