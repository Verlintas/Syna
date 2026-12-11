#!/usr/bin/env bash
# Verifies the release provenance pipeline is still wired (SUP-12).
#
# A GitHub artifact attestation is only useful if the workflow that publishes a
# release actually requests the permission, runs the pinned action over every
# staged asset, and verifies its own attestation before creating the draft. A
# deletion or a floating tag would silently remove the evidence, so this check
# treats the wiring as part of the control.
#
# It also asserts the docs state the trust limitation: keyless OIDC still trusts
# the GitHub account that ran the workflow.
#
# Usage: scripts/check-provenance.sh
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

python3 - <<'PY' || exit 1
from pathlib import Path

workflow = Path(".github/workflows/attach-release-assets.yml")
release = Path("docs/release.md")
audit = Path("docs/audit-packet.md")
problems: list[str] = []

for path in (workflow, release, audit):
    if not path.is_file():
        problems.append(f"{path} is missing")

if not problems:
    text = workflow.read_text(encoding="utf-8")
    # Permission, pinned action, and self-verification.
    if "attestations: write" not in text:
        problems.append("attach-release-assets.yml does not grant `attestations: write`")
    action = "actions/attest-build-provenance@"
    if action not in text:
        problems.append("attach-release-assets.yml does not run actions/attest-build-provenance")
    else:
        # The action must be pinned to a full commit SHA, not a tag.
        import re

        pins = re.findall(r"actions/attest-build-provenance@([0-9a-f]+)", text)
        if not pins or any(len(pin) != 40 for pin in pins):
            problems.append(
                "actions/attest-build-provenance must be pinned to a 40-character commit SHA"
            )
    if "gh attestation verify" not in text:
        problems.append("attach-release-assets.yml does not verify its own attestation")
    # Attest every staged asset, not a hard-coded file list that can drift.
    if "release-assets/out/*" not in text and "release-assets/out" not in text:
        problems.append("attestation step does not target the staged release assets")

    docs = release.read_text(encoding="utf-8")
    if "attestation" not in docs.lower():
        problems.append("release.md does not document attestations")
    if "github account" not in docs.lower():
        problems.append(
            "release.md does not state that keyless OIDC still trusts the GitHub account"
        )

if problems:
    for problem in problems:
        print(f"error: {problem}")
    raise SystemExit(1)
print("release provenance wiring OK: pinned action, attestations permission, self-verification, documented OIDC trust")
PY