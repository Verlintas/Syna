#!/usr/bin/env bash
# Verifies the canonical systemd unit and the copy embedded in the docs.
#
# Why: the hardening directives are only real if the unit operators copy
# actually contains them. A doc snippet drifting from packaging/ is how
# "we added seccomp" becomes "we added seccomp in a file nobody installs".
#
# Checks:
#   1. packaging/syna.service exists and contains every required directive.
#   2. docs/self-hosting.md embeds the same unit between markers, byte for byte.
#   3. If systemd-analyze is available (Linux CI), `systemd-analyze verify`
#      accepts the unit and the exposure level is at or below the threshold.
#
# Usage: scripts/check-systemd-hardening.sh
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
UNIT="$ROOT/packaging/syna.service"
DOC="$ROOT/docs/self-hosting.md"
BEGIN='<!-- BEGIN packaging/syna.service -->'
END='<!-- END packaging/syna.service -->'
MAX_EXPOSURE="${SYNA_MAX_EXPOSURE:-3.0}"

fail() {
    printf 'systemd hardening check failed: %s\n' "$*" >&2
    exit 1
}

[ -f "$UNIT" ] || fail "$UNIT is missing"
[ -f "$DOC" ] || fail "$DOC is missing"

# 1. Required directives. Each one closes a named gap; keep this list in step
#    with the rationale in docs/security-upgrade-checklist.md (OPS-09).
required=(
    "NoNewPrivileges=true"
    "CapabilityBoundingSet="
    "PrivateTmp=true"
    "PrivateDevices=true"
    "ProtectSystem=strict"
    "ProtectHome=true"
    "ReadWritePaths=/var/lib/syna"
    "UMask=0077"
    "MemoryDenyWriteExecute=true"
    "SystemCallArchitectures=native"
    "SystemCallFilter=@system-service"
    "RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX"
    "RestrictSUIDSGID=true"
    "LockPersonality=true"
)
missing=()
for directive in "${required[@]}"; do
    if ! grep -Fqx -- "$directive" "$UNIT"; then
        missing+=("$directive")
    fi
done
if [ "${#missing[@]}" -gt 0 ]; then
    printf 'missing directives in %s:\n' "${UNIT#"$ROOT/"}" >&2
    for directive in "${missing[@]}"; do
        printf '  %s\n' "$directive" >&2
    done
    exit 1
fi

# 2. The docs copy must be byte-identical, so an operator who follows the
#    runbook gets the hardened unit rather than an older snippet.
python3 - "$UNIT" "$DOC" "$BEGIN" "$END" <<'PY' || exit 1
import pathlib
import sys

unit_path, doc_path = sys.argv[1], pathlib.Path(sys.argv[2])
begin, end = sys.argv[3], sys.argv[4]
unit = pathlib.Path(unit_path).read_text(encoding="utf-8")
doc = pathlib.Path(doc_path).read_text(encoding="utf-8")
start = doc.find(begin)
if start == -1:
    raise SystemExit(f'error: {doc_path} is missing the marker {begin}')
stop = doc.find(end, start)
if stop == -1:
    raise SystemExit(f'error: {doc_path} is missing the marker {end}')
embedded = doc[start + len(begin) : stop]
# Strip the fenced code markers the docs use around the snippet.
embedded = embedded.strip("\n")
if embedded.startswith("```"):
    embedded = embedded.split("\n", 1)[1]
if embedded.endswith("```"):
    embedded = embedded.rsplit("\n", 1)[0]
embedded = embedded.strip("\n") + "\n"
if embedded != unit:
    raise SystemExit(
        "error: docs/self-hosting.md unit differs from packaging/syna.service; "
        "regenerate the snippet from the unit file"
    )
PY

# 3. Optional system-level verification, present on Linux CI only.
if command -v systemd-analyze >/dev/null 2>&1; then
    if ! systemd-analyze verify "$UNIT" >/tmp/syna-systemd-verify.log 2>&1; then
        cat /tmp/syna-systemd-verify.log >&2
        fail "systemd-analyze verify rejected the unit"
    fi
    # `security` prints a table and a final exposure line. Parse the overall
    # value and refuse a regression past the threshold.
    exposure="$(systemd-analyze security --offline=yes "$UNIT" 2>/dev/null |
        sed -n 's/.*Overall exposure level for syna.service: \([0-9.]*\).*/\1/p' |
        tail -n 1)"
    if [ -n "$exposure" ]; then
        if ! awk -v value="$exposure" -v max="$MAX_EXPOSURE" 'BEGIN { exit !(value + 0 <= max + 0) }'; then
            fail "exposure level $exposure is worse than the $MAX_EXPOSURE threshold"
        fi
        printf 'systemd exposure level: %s (threshold %s)\n' "$exposure" "$MAX_EXPOSURE"
    fi
fi

printf 'systemd hardening OK: %s (%d required directives)\n' \
    "${UNIT#"$ROOT/"}" "${#required[@]}"