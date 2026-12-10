#!/usr/bin/env bash
# Operator log-scan for MET-04: fail if a real relay log leaks an identifier,
# token, push endpoint, or setup/invite code.
#
# The relay already redacts structured fields and scrubs 32+ hex runs before
# stderr, and `server/tests/log_redaction.rs` proves that at the source and in a
# live capture. This script is the *operational* companion: an operator can run
# it against a real journal export or a rotated log file and get a nonzero exit
# if anything identity-shaped slipped through (for example a proxy access log
# the relay does not control).
#
# Usage:
#   scripts/scan-server-logs.sh <file> [file ...]
#   scripts/scan-server-logs.sh -            # read standard input
#   scripts/scan-server-logs.sh --self-test  # prove the detector on fixtures
#
# What it flags (any hit is a failure):
#   * 32 (or more) hex characters — a Syna/mailbox/group/invite/blob ID;
#   * a `syna:` human ID;
#   * a bearer token: `Bearer <value>` or a standalone long token;
#   * a UnifiedPush endpoint URL (http(s) URL with a path or query that looks
#     like a capability) — the endpoint is a secret;
#   * a setup or invite code: a 10-character Crockford base32 token that is not
#     part of a longer word.
#
# Exit status: 0 clean, 1 leak found, 2 usage/self-test failure.
#
# This is a heuristic scan, not a parser. A hit is meant to be inspected, not
# blindly trusted; a clean run means "no obvious leak", not "provably clean".
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

usage() {
    sed -n '2,30p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

# The pattern set is kept in one place so --self-test and a real scan agree.
# Each entry is a "label<TAB>extended-regex". Lines are scanned with grep -E.
patterns() {
    cat <<'PATTERNS'
32-hex identifier	(^|[^0-9a-fA-F])[0-9a-fA-F]{32,}([^0-9a-fA-F]|$)
syna human ID	syna:[0-9a-z]{5}-[0-9a-z]{5}-[0-9a-z]{5}-[0-9a-z]{5}-[0-9a-z]{5}-[0-9a-z]{4}
bearer token	[Aa]uthorization:[[:space:]]*[Bb]earer[[:space:]]+[A-Za-z0-9._~+/=-]{16,}|\b[Bb]earer[[:space:]]+[A-Za-z0-9._~+/=-]{24,}
push endpoint URL	https?://[^[:space:]"]+/[^[:space:]"]{8,}
setup or invite code	(^|[^0-9a-z])[0-9a-hjkmnp-tv-z]{10}([^0-9a-z]|$)
PATTERNS
}

# scan_stream <label> <source>; <source> is a path or "-" for standard input.
# Reading the pattern list from a process substitution keeps the loop on this
# shell, and grep reads the log from <source> rather than from the function's
# own stdin, so the counts are never lost to a redirected descriptor.
scan_stream() {
    local label="$1"
    local source="$2"
    local hits=0
    local pattern count
    while IFS=$'\t' read -r name regex; do
        [[ -z "$name" ]] && continue
        count="$(grep -Ec -- "$regex" "$source" || true)"
        if [[ "${count:-0}" -gt 0 ]]; then
            printf '%s: %s hit(s) of %s\n' "$label" "$count" "$name" >&2
            # Show the matching lines with the secret masked, so the report
            # itself does not become a second leak.
            grep -E -- "$regex" "$source" | sed -E \
                -e 's/[0-9a-fA-F]{32,}/<redacted-hex>/g' \
                -e 's/syna:[0-9a-z-]+/<redacted-syna-id>/g' \
                -e 's/([Bb]earer[[:space:]]+)[A-Za-z0-9._~+/=-]+/\1<redacted-token>/g' \
                -e 's#(https?://[^/[:space:]"]+)/[^[:space:]"]+#\1/<redacted-path>#g' \
                | head -n 5 | sed 's/^/    /' >&2
            hits=$((hits + count))
        fi
    done < <(patterns)
    printf '%s\n' "$hits"
}

self_test() {
    local work
    work="$(mktemp -d)"

    # A clean line that looks like a metrics sample must pass.
    cat > "$work/clean.log" <<'CLEAN'
2026-12-11T10:00:00Z INFO failed_admissions_per_min=0 ws_connections_current=12
2026-12-11T10:00:01Z INFO relay started, kx=x25519mlkem768 > x25519 > secp256r1
2026-12-11T10:00:02Z DEBUG opened event socket current=3 total=41
CLEAN

    # Each fixture must be caught.
    local id_token=0abcdef0123456789abcdef0123456789
    printf 'leaked identity %s\n' "$id_token" > "$work/hex.log"
    printf 'header Authorization: Bearer AbCdEf0123456789AbCdEf0123456789\n' > "$work/token.log"
    printf 'wake posted to https://push.example.com/abcdef0123456789abcdef012\n' > "$work/endpoint.log"
    printf 'setup code abcde23456 printed to the journal\n' > "$work/code.log"
    printf 'joined as syna:abcde-23456-fghjk-mnpqr-stvwx-y234\n' > "$work/human.log"

    local failures=0
    local clean_hits
    clean_hits="$(scan_stream "clean" "$work/clean.log")"
    if [[ "$clean_hits" -ne 0 ]]; then
        printf 'self-test: clean fixture was flagged (%s hits)\n' "$clean_hits" >&2
        failures=$((failures + 1))
    fi
    local fixture
    for fixture in hex token endpoint code human; do
        local hits
        hits="$(scan_stream "$fixture" "$work/$fixture.log")"
        if [[ "$hits" -le 0 ]]; then
            printf 'self-test: %s fixture was NOT flagged\n' "$fixture" >&2
            failures=$((failures + 1))
        fi
    done

    rm -rf "$work"
    if [[ "$failures" -ne 0 ]]; then
        printf 'scan-server-logs self-test FAILED\n' >&2
        return 2
    fi
    printf 'scan-server-logs self-test OK: clean passes, all leak fixtures are caught\n'
    return 0
}

main() {
    if [[ $# -eq 0 ]]; then
        usage >&2
        return 2
    fi
    if [[ "$1" == "--self-test" ]]; then
        self_test
        return $?
    fi
    if [[ "$1" == "-h" || "$1" == "--help" ]]; then
        usage
        return 0
    fi

    local total=0
    local file
    for file in "$@"; do
        local hits
        if [[ "$file" == "-" ]]; then
            hits="$(scan_stream "<stdin>" "-")"
        elif [[ -f "$file" ]]; then
            hits="$(scan_stream "$file" "$file")"
        else
            printf 'scan-server-logs: no such file: %s\n' "$file" >&2
            return 2
        fi
        total=$((total + hits))
    done

    if [[ "$total" -gt 0 ]]; then
        printf 'scan-server-logs: FAIL — %s suspicious match(es); inspect the lines above\n' "$total" >&2
        return 1
    fi
    printf 'scan-server-logs: OK — no IDs, tokens, endpoints, or codes found\n'
    return 0
}

main "$@"
