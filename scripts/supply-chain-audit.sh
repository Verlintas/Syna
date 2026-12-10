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
#   ./scripts/supply-chain-audit.sh --self-test  # prove the audit fails on a known-bad entry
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
SELF_TEST=0
for arg in "$@"; do
    case "$arg" in
        --offline) OFFLINE=1 ;;
        --audit-only) RUN_DENY=0 ;;
        --deny-only) RUN_AUDIT=0 ;;
        --self-test) SELF_TEST=1 ;;
        -h|--help)
            sed -n '2,26p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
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

# --self-test: prove the audit fails on a known-bad advisory entry. It copies
# the warm local advisory DB, appends one synthetic vulnerable advisory for a
# crate that is in Cargo.lock (sha2), and asserts `cargo audit` exits non-zero
# against it. This is the negative test that a "passes silently" regression
# would break; it never touches the real database or the lockfile.
if [[ "$SELF_TEST" -eq 1 ]]; then
    command -v cargo >/dev/null 2>&1 || fail_tool "cargo is not installed"
    cargo audit --version >/dev/null 2>&1 \
        || fail_tool "cargo-audit is not installed; run: cargo install cargo-audit --locked"
    SOURCE_DB=""
    for candidate in \
        "${CARGO_HOME:-$HOME/.cargo}/advisory-db" \
        "${CARGO_HOME:-$HOME/.cargo}"/advisory-dbs/advisory-db-*; do
        if [[ -d "$candidate" ]]; then
            SOURCE_DB="$candidate"
            break
        fi
    done
    [[ -n "$SOURCE_DB" ]] \
        || fail_tool "no local advisory DB for --self-test; run once online first"
    WORK="$(mktemp -d)"
    trap 'rm -rf "$WORK"' EXIT
    cp -R "$SOURCE_DB" "$WORK/db"
    mkdir -p "$WORK/db/crates/sha2"
    cat > "$WORK/db/crates/sha2/RUSTSEC-2026-9999.md" <<'ADVISORY'
```toml
[advisory]
id = "RUSTSEC-2026-9999"
package = "sha2"
date = "2026-01-01"
url = "https://example.invalid/known-bad-self-test"
categories = ["vulnerability"]

[versions]
patched = [">= 999.0.0"]
```

# Synthetic known-bad advisory (self-test only)

Inserted by `supply-chain-audit.sh --self-test` to prove the audit fails closed.
ADVISORY
    printf '==> self-test: audit must FAIL on the injected advisory\n'
    if cargo audit --no-fetch --stale -d "$WORK/db" >"$WORK/out.txt" 2>&1; then
        cat "$WORK/out.txt" >&2
        fail "self-test failed: cargo audit passed despite a known-bad advisory (it is degrading silently)"
    fi
    if ! grep -q 'RUSTSEC-2026-9999' "$WORK/out.txt"; then
        cat "$WORK/out.txt" >&2
        fail "self-test failed: audit failed for the wrong reason (injected advisory not reported)"
    fi
    printf 'self-test ok: audit rejects the injected advisory\n'
    exit 0
fi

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
