#!/usr/bin/env bash
# Release gate for the security programme.
#
# A release may only claim that a gate is closed when every control in it is
# `verified`, `waived`, or `not-applicable`. This script is the enforcement
# point; `scripts/security-program.py --gate Gx` is the underlying check.
#
# It is deliberately NOT wired into the release workflows yet: gates G1–G5 are
# still open, and a required gate would block every release for the wrong
# reason. Enable it per release by adding one step, as described in
# docs/release.md:
#
#   - name: Security gate
#     run: ./scripts/check-security-release-gate.sh
#
# Usage:
#   scripts/check-security-release-gate.sh            # the default P0 gates
#   scripts/check-security-release-gate.sh G0 G2      # explicit gates
#   SYNA_SECURITY_GATES="G0 G2" scripts/check-security-release-gate.sh
#
# Exit status: 0 every requested gate is ready, 1 otherwise.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
PROGRAMME="$ROOT/scripts/security-program.py"

# Default: the gates a Phase-0 "hardened build" would claim. G1–G5 are the
# security-shaped gates; G6 and G7 are opt-in because most of their controls
# are Phase 1–3 work that no 0.1.x release should be blocked on.
DEFAULT_GATES="G0 G1 G2 G3 G4 G5"

if [ "$#" -gt 0 ]; then
    GATES="$*"
else
    GATES="${SYNA_SECURITY_GATES:-$DEFAULT_GATES}"
fi

if [ ! -f "$PROGRAMME" ]; then
    printf 'error: %s is missing\n' "${PROGRAMME#"$ROOT/"}" >&2
    exit 1
fi

failed=0
for gate in $GATES; do
    if python3 "$PROGRAMME" --gate "$gate" >/dev/null 2>&1; then
        printf 'ok:   %s ready\n' "$gate"
    else
        printf 'FAIL: %s is not ready\n' "$gate"
        python3 "$PROGRAMME" --gate "$gate" 2>&1 | sed 's/^/      /'
        failed=1
    fi
done

if [ "$failed" -ne 0 ]; then
    cat >&2 <<'EOF'

A release cannot claim a gate that still has open controls. Either close the
listed controls (with evidence and a test in docs/security/controls.toml), or
record an expiring waiver with a reason, or drop the claim from the release
notes. Do not mark a control verified to make this pass.
EOF
    exit 1
fi

printf 'security release gate OK (%s)\n' "$GATES"