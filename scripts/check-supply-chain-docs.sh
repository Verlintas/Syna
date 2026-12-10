#!/usr/bin/env bash
# Policy drift checks for the supply-chain controls (SUP-04, SUP-10).
#
# This is the executable form of the written policy, so the policy cannot rot
# silently when a tracked crypto crate is added to Cargo.lock or a group is
# dropped from the Dependabot config.
#
# Checks:
#   1. every tracked crypto crate named in docs/security/supply-chain.md exists
#      in Cargo.lock (a typo or a removed dependency is caught);
#   2. every tracked crypto crate is listed in the `crypto` Dependabot group
#      pattern, and that group is labelled for manual review;
#   3. the SLA table still has the 72h / 7d / 30d / 90d windows;
#   4. CONTRIBUTING.md still points at the supply-chain policy and the audit
#      command.
#
# Exit status: 0 ok, 1 drift.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

POLICY="docs/security/supply-chain.md"
DEPENDABOT=".github/dependabot.yml"
fail() {
    printf 'supply-chain doc drift: %s\n' "$*" >&2
    exit 1
}

[[ -f "$POLICY" ]] || fail "$POLICY is missing"
[[ -f "$DEPENDABOT" ]] || fail "$DEPENDABOT is missing"

TRACKED=(
    openmls rustls rustls-pki-types aws-lc-rs ed25519-dalek x25519-dalek
    curve25519-dalek aes-gcm chacha20poly1305 ml-kem ml-dsa
    libcrux-sha3 libcrux-chacha20poly1305
)

for crate in "${TRACKED[@]}"; do
    grep -q "name = \"$crate\"" Cargo.lock \
        || fail "tracked crate '$crate' is not in Cargo.lock; update the tracked list in $POLICY"

    # Dependabot patterns are globs, so `rustls*` covers `rustls-pki-types`.
    # Accept a pattern when it is the exact name or a prefix of it.
    found=0
    while IFS= read -r pattern; do
        base="${pattern%%\**}"
        if [[ "$crate" == "$base" || ( ${#base} -ge 4 && "$crate" == "$base"* ) ]]; then
            found=1
            break
        fi
    done < <(awk '
        /^[[:space:]]+crypto:/ { inside = 1; next }
        inside && /^[[:space:]]+patterns:/ { in_patterns = 1; next }
        inside && in_patterns && /^[[:space:]]+- / { gsub(/^[[:space:]]+- "/, ""); gsub(/"$/, ""); print; next }
        inside && in_patterns && !/^[[:space:]]+- / { exit }
    ' "$DEPENDABOT")
    [ "$found" -eq 1 ] \
        || fail "tracked crate '$crate' has no pattern in the Dependabot crypto group"
done

grep -q 'manual-review' "$DEPENDABOT" \
    || fail "the Dependabot crypto group must carry the manual-review label"

for window in '72 hours' '7 days' '30 days' '90 days'; do
    grep -q "$window" "$POLICY" \
        || fail "the SLA table in $POLICY no longer states '$window'"
done

grep -q 'supply-chain.md' CONTRIBUTING.md \
    || fail "CONTRIBUTING.md no longer links the supply-chain policy"
grep -q 'scripts/supply-chain-audit.sh' CONTRIBUTING.md \
    || fail "CONTRIBUTING.md no longer tells contributors to run the audit"
grep -q 'advisory-exceptions.toml' CONTRIBUTING.md \
    || fail "CONTRIBUTING.md no longer points at the advisory exception list"

printf 'supply-chain policy OK (%d tracked crates)\n' "${#TRACKED[@]}"