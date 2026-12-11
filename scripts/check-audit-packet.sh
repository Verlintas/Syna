#!/usr/bin/env bash
# TST-10: keep docs/audit-packet.md tied to the controls and tooling it claims.
#
# An audit packet rots the same way a checklist does: a release process changes,
# the SBOM or provenance path moves, and the packet keeps describing the old
# tree. This checker treats the current control register, the executable
# checkers, and the honest limitations as part of the packet, so deleting one is
# a CI failure in the `release-metadata` job.
#
# It deliberately checks for stale claims too: the pre-2026-12-11 packet said no
# SBOM or deny.toml existed and that reproducible builds were not verified.
# Those statements are now false and must not return.
#
# Usage: scripts/check-audit-packet.sh
# Exit status: 0 current, 1 missing/stale.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

PACKET="docs/audit-packet.md"
[[ -f "$PACKET" ]] || {
    printf 'audit packet: %s is missing\n' "$PACKET" >&2
    exit 1
}

python3 - "$PACKET" <<'PY' || exit 1
import sys
from pathlib import Path

packet = Path(sys.argv[1])
text = packet.read_text(encoding="utf-8")
lower = text.lower()
problems: list[str] = []

# Each entry is "what the packet would stop saying" -> the exact current name.
required = {
    "the programme generator": "scripts/security-program.py",
    "the machine-readable control register": "docs/security/controls.toml",
    "the release gate": "scripts/check-security-release-gate.sh",
    "the SBOM generator": "scripts/generate-sbom.py",
    "the dependency inventory checker": "scripts/security-inventory.py",
    "the supply-chain audit": "scripts/supply-chain-audit.sh",
    "the supply-chain policy checker": "scripts/supply-chain-policy.py",
    "the local review baseline": "scripts/security-review.sh",
    "the operator log scan": "scripts/scan-server-logs.sh",
    "the restore drill": "scripts/restore-drill.sh",
    "the reproducible relay check": "scripts/verify-reproducible-relay.sh",
    "the build-info generator": "scripts/generate-build-info.sh",
    "the committed deny policy": "deny.toml",
    "the expiring advisory exceptions": "advisory-exceptions.toml",
    "the supply-chain policy page": "docs/security/supply-chain.md",
    "the metadata-leakage suite": "server/tests/metadata_leakage.rs",
    "the DoS/load suite": "server/tests/dos.rs",
    "the audit hash chain": "hash-chained",
    "the metrics endpoint": "SYNA_OPS_METRICS",
    "the metrics counter": "failed_admissions_per_min",
    "the push disable switch": "DELETE /v1/push",
    "SLSA build provenance": "attest-build-provenance",
    "the known sender-at-rest gap": "MET-03",
    "the unverified-audit disclaimer": "unaudited",
    "the reproduce section": "reproduce the programme",
}
for label, needle in required.items():
    if needle.lower() not in lower:
        problems.append(f"{packet}: no longer mentions {label} ({needle!r})")

# The packet must point at files that still exist, not just quote their names.
for path in [
    "scripts/security-program.py",
    "scripts/check-security-release-gate.sh",
    "scripts/generate-sbom.py",
    "scripts/security-inventory.py",
    "scripts/supply-chain-audit.sh",
    "scripts/supply-chain-policy.py",
    "scripts/security-review.sh",
    "scripts/scan-server-logs.sh",
    "scripts/restore-drill.sh",
    "scripts/verify-reproducible-relay.sh",
    "scripts/generate-build-info.sh",
    "deny.toml",
    "docs/security/advisory-exceptions.toml",
    "docs/security/controls.toml",
    "docs/security/supply-chain.md",
    "server/tests/metadata_leakage.rs",
    "server/tests/dos.rs",
    ".github/workflows/ci.yml",
]:
    if not Path(path).is_file():
        problems.append(f"{packet}: referenced path is missing: {path}")

# Stale statements from the pre-audit-3 packet must not reappear.
stale = {
    "no SBOM is committed": "the SBOM is generated and published by the release tools",
    "no committed `deny.toml`": "deny.toml is committed and required in CI",
    "does not claim bit-for-bit reproducible builds": "the Rust relay is verified byte-for-byte",
    "cargo audit and cargo deny are optional local tools": "both run in required CI",
}
for phrase, why in stale.items():
    if phrase.lower() in lower:
        problems.append(f"{packet}: stale claim {phrase!r}; {why}")

if problems:
    for problem in problems:
        print(f"audit packet drift: {problem}", file=sys.stderr)
    sys.exit(1)

print(f"audit packet OK: {packet} names the current programme controls and tooling")
PY
