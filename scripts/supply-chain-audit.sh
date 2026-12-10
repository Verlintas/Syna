#!/usr/bin/env bash
# Local and CI entry point for the dependency audit (SUP-01/SUP-08).
#
# What it enforces:
#   1. The advisory exception list and deny.toml are in sync and unexpired
#      (scripts/supply-chain-policy.py --check).
#   2. No build configuration enables the AVX-512 curve25519 backend that
#      RUSTSEC-2026-0620 needs (a condition of that exception).
#   3. `cargo audit` finds no unmaintained/unsound/vulnerable crate outside the
#      dated exception list.
#   4. `cargo deny check` agrees with deny.toml (licenses, sources, bans).
#
# Usage:
#   ./scripts/supply-chain-audit.sh              # audit + deny, fetch the DB
#   ./scripts/supply-chain-audit.sh --offline    # use a warm local DB, no network
#   ./scripts/supply-chain-audit.sh --audit-only
#   ./scripts/supply-chain-audit.sh --deny-only
#
# Exit status: 0 pass, 1 policy/audit failure, 2 missing tool or database.
#
# It never passes silently: if cargo-audit/cargo-deny is missing, or the
# advisory database cannot be found offline, the script fails and says how to
# fix it. CI runs it with network access after installing both tools.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

OFFLINE=0
RUN_AUDIT=1
RUN_DENY=1
for arg in "$@"; do
    case "$arg" in
        --offline) OFFLINE=1 ;;
        --audit-only) RUN_DENY=0 ;;
        --deny-only) RUN_AUDIT=0 ;;
        -h|--help)
            sed -n '2,25p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        *)
            printf 'supply-chain-audit: unknown argument %s\n' "$arg" >&2
            exit 2
            ;;
    esac
done

fail() {
    printf 'supply-chain-audit: %s\n' "$*" >&2
    exit 1
}
fail_tool() {
    printf 'supply-chain-audit: %s\n' "$*" >&2
    exit 2
}

export CARGO_TERM_COLOR=never

printf '==> advisory exception policy\n'
python3 scripts/supply-chain-policy.py --check

printf '==> build configuration guards\n'
# RUSTSEC-2026-0620 is only reachable with the AVX-512 curve25519 backend.
# Syna builds on stable with no target-cpu/backend overrides; fail if that
# changes, because the exception above would stop being true.
if grep -RInE -- 'target-cpu=native|curve25519_dalek_backend|avx512ifma' \
    .cargo scripts .github android server-gui 2>/dev/null \
    | grep -v 'supply-chain-audit.sh' >/dev/null; then
    grep -RInE -- 'target-cpu=native|curve25519_dalek_backend|avx512ifma' \
        .cargo scripts .github android server-gui 2>/dev/null \
        | grep -v 'supply-chain-audit.sh' >&2
    fail "build configuration enables an AVX-512 curve25519 backend; RUSTSEC-2026-0620 is no longer mitigated"
fi
printf 'ok: no AVX-512 curve25519 backend override\n'

if [[ "$RUN_AUDIT" -eq 1 ]]; then
    printf '==> cargo audit\n'
    command -v cargo >/dev/null 2>&1 || fail_tool "cargo is not installed"
    cargo audit --version >/dev/null 2>&1 \
        || fail_tool "cargo-audit is not installed; run: cargo install cargo-audit --locked"

    AUDIT_ARGS=(--deny unmaintained --deny unsound)
    # bash 3.2 on macOS has no mapfile; read the IDs portably.
    while IFS= read -r ignore_arg; do
        [[ -n "$ignore_arg" ]] && AUDIT_ARGS+=("$ignore_arg")
    done < <(python3 scripts/supply-chain-policy.py --audit-ignore-args)

    if [[ "$OFFLINE" -eq 1 ]]; then
        DB=""
        for candidate in \
            "${CARGO_HOME:-$HOME/.cargo}/advisory-db" \
            "${CARGO_HOME:-$HOME/.cargo}"/advisory-dbs/advisory-db-*; do
            if [[ -d "$candidate" ]]; then
                DB="$candidate"
                break
            fi
        done
        [[ -n "$DB" ]] \
            || fail_tool "no local advisory DB for --offline; run once online or unset --offline"
        cargo audit --no-fetch --stale -d "$DB" "${AUDIT_ARGS[@]}"
    else
        cargo audit "${AUDIT_ARGS[@]}"
    fi
fi

if [[ "$RUN_DENY" -eq 1 ]]; then
    printf '==> cargo deny check\n'
    cargo deny --version >/dev/null 2>&1 \
        || fail_tool "cargo-deny is not installed; run: cargo install cargo-deny --locked --version 0.21.0"
    if [[ "$OFFLINE" -eq 1 ]]; then
        cargo deny --offline check
    else
        cargo deny check
    fi
fi

printf 'supply-chain audit OK\n'
