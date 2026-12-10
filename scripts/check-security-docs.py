#!/usr/bin/env python3
"""Check that the G0 documentation set is present, linked, and honest (DOC-01/03/04/05).

This is a link-and-section checker, not a prose quality check. It fails when:

* a required page is missing;
* a required threat-model section (PQ, metadata, backups, TLS exporter,
  Keystore, programme non-coverage) disappears;
* `docs/README.md` or `README.md` stop linking the user-facing status page;
* the transparency checklist stops naming the release artifacts;
* `docs/release.md` stops linking the transparency checklist;
* the upgrade runbook stops covering both upgrade orders and rollback.

Usage:
    python3 scripts/check-security-docs.py
"""

from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
errors: list[str] = []

PAGES = {
    "docs/security-status.md": (
        "what is protected",
        "what is not protected",
        "unaudited",
        "post-quantum",
        "backups are plaintext",
    ),
    "docs/security/claims-policy.md": (
        "what may be claimed",
        "be claimed",
        "python3 scripts/security-claims.py",
    ),
    "docs/security/upgrade-runbooking.md": (
        "relay-first",
        "client-first",
        "rollback",
        "generation boundary",
    ),
    "docs/security/transparency.md": (
        "sbom",
        "checksums",
        "sigstore",
        "build-info",
        "known limitations",
    ),
    "docs/security/dependency-inventory.md": (
        "android client",
        "rust relay",
        "resolved cryptographic crates",
        "cargo.lock",
    ),
    "docs/threat-model.md": (),
    "docs/security/claims-allowlist.toml": (),
}

THREAT_SECTIONS = (
    "post-quantum status",
    "metadata residual risks",
    "backup encryption status",
    "tls exporter and channel-binding limits",
    "keystore security level and strongbox limits",
    "what this programme does not cover",
)


def read(relative: str) -> str:
    path = ROOT / relative
    if not path.is_file():
        errors.append(f"missing {relative}")
        return ""
    return path.read_text(encoding="utf-8")


for relative, needles in PAGES.items():
    text = read(relative)
    lowered = text.lower()
    for needle in needles:
        if needle.lower() not in lowered:
            errors.append(f"{relative} no longer contains {needle!r}")

threat = read("docs/threat-model.md").lower()
for section in THREAT_SECTIONS:
    if section not in threat:
        errors.append(f"docs/threat-model.md no longer covers {section!r}")

readme = read("README.md")
if "docs/security-status.md" not in readme:
    errors.append("README.md does not link docs/security-status.md")

index = read("docs/README.md")
for link in (
    "security-status.md",
    "security/claims-policy.md",
    "security/upgrade-runbooking.md",
    "security/transparency.md",
    "security/dependency-inventory.md",
):
    if link not in index:
        errors.append(f"docs/README.md does not link {link}")

release = read("docs/release.md")
if "security/transparency.md" not in release:
    errors.append("docs/release.md does not link docs/security/transparency.md")

status = read("docs/security-status.md").lower()
if "unaudited" not in status:
    errors.append("docs/security-status.md does not state that Syna is unaudited")

if "pq" in status and "not" not in status:
    errors.append("docs/security-status.md mentions PQ without a limitation")

if errors:
    for error in errors:
        print(f"error: {error}", file=sys.stderr)
    print(f"security docs check FAILED ({len(errors)} error(s))", file=sys.stderr)
    sys.exit(1)
print("security docs OK: status, claims, upgrade, transparency, inventory, threat model")
