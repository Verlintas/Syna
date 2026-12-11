#!/usr/bin/env bash
# Verifies the release-key custody plan and its mechanical checks (SUP-05/06).
#
# An HSM and a platform signing certificate cannot be proven from the
# repository, but the parts that keep them honest can: the plan must exist, the
# APK certificate must stay pinned and checked, the release workflow must keep
# publishing checksums/Sigstore/provenance, and the desktop artifacts must stay
# described as unsigned until they are not.
#
# Usage: scripts/check-release-key-custody.sh
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

python3 - <<'PY' || exit 1
from pathlib import Path

plan = Path("docs/security/release-key-custody.md")
pin = Path("scripts/android-release-signing-cert.sha256")
verify = Path("scripts/verify-apk-release.sh")
release = Path("docs/release.md")
community = Path("docs/community-release.md")
problems: list[str] = []

for path in (plan, pin, verify, release, community):
    if not path.is_file():
        problems.append(f"{path} is missing")

if not problems:
    text = plan.read_text(encoding="utf-8").lower()
    for needle in (
        "offline or hsm",
        "split custody",
        "no copying",
        "continuity",
        "rotation",
        "revocation",
        "unsigned",
    ):
        if needle not in text:
            problems.append(f"release-key-custody.md does not cover {needle!r}")

    pinned_lines = [
        line.strip()
        for line in pin.read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.strip().startswith("#")
    ]
    if not pinned_lines or any(
        len(line) != 64 or any(ch not in "0123456789abcdef" for ch in line)
        for line in pinned_lines
    ):
        problems.append(
            "scripts/android-release-signing-cert.sha256 has no valid SHA-256 fingerprint"
        )

    verifier = verify.read_text(encoding="utf-8")
    if "android-release-signing-cert.sha256" not in verifier:
        problems.append("verify-apk-release.sh no longer checks the pinned certificate")

    if "sigstore" not in release.read_text(encoding="utf-8").lower():
        problems.append("release.md no longer documents Sigstore verification")

    # The unsigned status must stay explicit until platform signing ships.
    for doc in (release, community):
        body = doc.read_text(encoding="utf-8").lower()
        if "unsigned" not in body:
            problems.append(f"{doc} no longer states the unsigned/not-notarized status")

if problems:
    for problem in problems:
        print(f"error: {problem}")
    raise SystemExit(1)
print("release key custody OK: plan, pinned certificate, verifier, Sigstore, unsigned status")
PY