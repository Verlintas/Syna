#!/usr/bin/env bash
#
# Syna local security review
#
# Runs the checks an auditor can reproduce on a workstation without secrets or
# an emulator. The script is intentionally non-destructive to source files:
# formatting is check-only, Rust and Gradle outputs go to their normal ignored
# build directories, and the report is written under build/security-review/.
#
# Usage:
#   ./scripts/security-review.sh
#
# Environment:
#   SYNA_SECURITY_REVIEW_ALLOW_NETWORK=1
#       Allow Cargo and Gradle to resolve/download dependencies. By default the
#       script runs offline and expects a warmed Cargo registry/cache and Gradle
#       cache. This is a review convenience, not a claim that a fresh machine can
#       build without network once.
#   CARGO_HOME, ANDROID_HOME, ANDROID_SDK_ROOT
#       Honored as usual. android/local.properties sdk.dir is used when neither
#       Android variable is set.
#
# Exit status:
#   0  every required check passed (optional checks may have warnings/skips)
#   1  at least one required check failed
#
# This is an automated local check, not an external security audit. It does not
# run connectedDebugAndroidTest, start the relay, or exercise a device.
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/.." && pwd)"
cd "$REPO_ROOT"

STAMP="$(date -u '+%Y%m%dT%H%M%SZ')"
REPORT_ROOT="$REPO_ROOT/build/security-review"
REPORT_DIR="$REPORT_ROOT/$STAMP"
RESULTS="$REPORT_DIR/results.tsv"
ENVIRONMENT="$REPORT_DIR/environment.txt"
REPORT="$REPORT_DIR/report.md"
mkdir -p "$REPORT_DIR"
: > "$RESULTS"

OFFLINE=1
if [[ "${SYNA_SECURITY_REVIEW_ALLOW_NETWORK:-0}" == "1" ]]; then
    OFFLINE=0
else
    export CARGO_NET_OFFLINE=true
fi

GRADLE_FLAGS=(--no-daemon --console=plain)
if [[ "$OFFLINE" -eq 1 ]]; then
    GRADLE_FLAGS+=(--offline)
fi

REQUIRED_FAILED=0
TOTAL=0
PASSED=0
FAILED=0
SKIPPED=0

record() {
    local name="$1"
    local requirement="$2"
    local result="$3"
    local detail="${4:-}"
    detail="${detail//$'\t'/ }"
    detail="${detail//$'\n'/ }"
    printf '%s\t%s\t%s\t%s\n' "$name" "$requirement" "$result" "$detail" >> "$RESULTS"
    TOTAL=$((TOTAL + 1))
    case "$result" in
        pass) PASSED=$((PASSED + 1)) ;;
        fail)
            FAILED=$((FAILED + 1))
            if [[ "$requirement" == "required" ]]; then
                REQUIRED_FAILED=1
            fi
            ;;
        skip) SKIPPED=$((SKIPPED + 1)) ;;
    esac
}

run_check() {
    local name="$1"
    local requirement="$2"
    shift 2
    local log="$REPORT_DIR/${name}.log"
    local status
    printf '==> %-30s ' "$name"
    if "$@" >"$log" 2>&1; then
        status=0
    else
        status=$?
    fi
    if [[ "$status" -eq 0 ]]; then
        record "$name" "$requirement" pass "exit 0"
        printf 'PASS\n'
        return 0
    fi
    record "$name" "$requirement" fail "exit $status; log: ${log#"$REPO_ROOT"/}"
    printf 'FAIL (exit %s)\n' "$status"
    tail -n 25 "$log" | sed 's/^/    /'
    return 0
}

skip_check() {
    local name="$1"
    local requirement="$2"
    local reason="$3"
    record "$name" "$requirement" skip "$reason"
    printf '==> %-30s SKIP (%s)\n' "$name" "$reason"
}

gradle_run() {
    local dir="$1"
    shift
    (
        cd "$dir"
        ./gradlew "$@" "${GRADLE_FLAGS[@]}"
    )
}

GIT_HEAD="$(git rev-parse --short HEAD 2>/dev/null || echo unknown)"
GIT_STATUS_COUNT="$(git status --porcelain 2>/dev/null | wc -l | tr -d ' ')"
ANDROID_SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$ANDROID_SDK" && -f "$REPO_ROOT/android/local.properties" ]]; then
    ANDROID_SDK="$(sed -n 's/^sdk\.dir=//p' "$REPO_ROOT/android/local.properties" | tail -n 1)"
fi

{
    echo "timestamp_utc=$STAMP"
    echo "repo=$REPO_ROOT"
    echo "git_head=$GIT_HEAD"
    echo "git_status_entries=$GIT_STATUS_COUNT"
    echo "offline=$OFFLINE"
    echo "cargo=$(cargo --version 2>/dev/null || echo missing)"
    echo "rustc=$(rustc --version 2>/dev/null || echo missing)"
    echo "java=$(java -version 2>&1 | head -n 1 || echo missing)"
    echo "android_sdk=${ANDROID_SDK:-unset}"
} > "$ENVIRONMENT"

printf 'Syna local security review\n'
printf 'Report directory: %s\n' "$REPORT_DIR"
printf 'Network mode: %s\n\n' "$([[ "$OFFLINE" -eq 1 ]] && echo offline || echo online-allowed)"

# Rust workspace ------------------------------------------------------------
if command -v cargo >/dev/null 2>&1 && command -v rustc >/dev/null 2>&1; then
    run_check "cargo-fmt" required cargo fmt --all -- --check
    run_check "cargo-clippy" required cargo clippy --workspace --all-targets --locked -- -D warnings
    run_check "cargo-test" required cargo test --workspace --locked
else
    record "rust-toolchain" required fail "cargo or rustc not found in PATH"
    printf '==> %-30s FAIL (cargo or rustc not found in PATH)\n' "rust-toolchain"
fi

# Server GUI ----------------------------------------------------------------
if [[ -x "$REPO_ROOT/server-gui/gradlew" ]]; then
    run_check "server-gui-test" required gradle_run server-gui test
else
    skip_check "server-gui-test" required "server-gui/gradlew not found"
fi

# Android JVM/lint/assemble ------------------------------------------------
if [[ ! -x "$REPO_ROOT/android/gradlew" ]]; then
    for check in android-unit-test android-lint android-assemble; do
        skip_check "$check" required "android/gradlew not found"
    done
elif [[ -z "$ANDROID_SDK" || ! -d "$ANDROID_SDK" ]]; then
    for check in android-unit-test android-lint android-assemble; do
        skip_check "$check" required \
            "Android SDK not configured (ANDROID_HOME/ANDROID_SDK_ROOT/android/local.properties)"
    done
else
    run_check "android-unit-test" required \
        gradle_run android :app:testDebugUnitTest
    run_check "android-lint" required \
        gradle_run android :app:lintDebug
    run_check "android-assemble" required \
        gradle_run android :app:assembleDebug
fi

# Optional supply-chain tools ----------------------------------------------
# Cargo subcommands may live in $CARGO_HOME/bin without being on PATH, so ask
# Cargo rather than probing for a bare cargo-audit/cargo-deny executable.
if cargo audit --version >/dev/null 2>&1; then
    ADVISORY_DB="${CARGO_HOME:-$HOME/.cargo}/advisory-db"
    if [[ -d "$ADVISORY_DB" ]]; then
        run_check "cargo-audit" optional cargo audit --no-fetch
    else
        skip_check "cargo-audit" optional \
            "no local advisory DB at $ADVISORY_DB; refusing a network fetch"
    fi
else
    skip_check "cargo-audit" optional "cargo-audit not installed"
fi

if cargo deny --version >/dev/null 2>&1; then
    if [[ -f "$REPO_ROOT/deny.toml" ]]; then
        # cargo deny fetches its advisory DB regardless of CARGO_NET_OFFLINE,
        # so pass --offline explicitly in the offline review mode.
        if [[ "$OFFLINE" -eq 1 ]]; then
            run_check "cargo-deny" optional cargo deny --offline check
        else
            run_check "cargo-deny" optional cargo deny check
        fi
    else
        skip_check "cargo-deny" optional "cargo-deny installed but no deny.toml"
    fi
else
    skip_check "cargo-deny" optional "cargo-deny not installed"
fi

if command -v python3 >/dev/null 2>&1; then
    run_check "supply-chain-policy" required \
        python3 scripts/supply-chain-policy.py --check
else
    skip_check "supply-chain-policy" required "python3 not installed"
fi

# Optional operator log scan (MET-04). The relay's own tests prove redaction at
# the source; this scans whatever logs exist on this host so an operator can
# catch a leak that slipped past (for example a reverse-proxy access log).
# SYNA_LOG_SCAN_PATHS is a space-separated list of files or globs; when unset
# the known default locations are tried and the check is skipped if none exist.
if [[ -x "$REPO_ROOT/scripts/scan-server-logs.sh" ]]; then
    LOG_SCAN_TARGETS=()
    for candidate in ${SYNA_LOG_SCAN_PATHS:-}; do
        LOG_SCAN_TARGETS+=("$candidate")
    done
    if [[ ${#LOG_SCAN_TARGETS[@]} -eq 0 ]]; then
        for candidate in /var/log/syna/*.log "$HOME/.local/state/syna"/*.log; do
            [[ -f "$candidate" ]] && LOG_SCAN_TARGETS+=("$candidate")
        done
    fi
    if [[ ${#LOG_SCAN_TARGETS[@]} -eq 0 ]]; then
        skip_check "server-log-scan" optional \
            "no relay log files found; set SYNA_LOG_SCAN_PATHS to scan a journal export"
    else
        run_check "server-log-scan" optional \
            "$REPO_ROOT/scripts/scan-server-logs.sh" "${LOG_SCAN_TARGETS[@]}"
    fi
else
    skip_check "server-log-scan" optional "scripts/scan-server-logs.sh not found"
fi

# Report --------------------------------------------------------------------
{
    echo "# Syna local security review"
    echo
    echo "- Generated (UTC): \`$STAMP\`"
    echo "- Repository: \`$REPO_ROOT\`"
    echo "- Git HEAD: \`$GIT_HEAD\`"
    echo "- Working-tree entries at start: $GIT_STATUS_COUNT"
    echo "- Network mode: $([[ "$OFFLINE" -eq 1 ]] && echo "offline" || echo "online-allowed")"
    echo "- Tool: \`scripts/security-review.sh\`"
    echo
    echo "> This is an automated local check, **not an external security audit**."
    echo "> It does not prove the absence of vulnerabilities and does not exercise"
    echo "> a device, emulator, live relay, or third-party push distributor."
    echo
    echo "## Checks"
    echo
    echo "| Check | Requirement | Result | Detail |"
    echo "| --- | --- | --- | --- |"
    while IFS=$'\t' read -r name requirement result detail; do
        [[ -z "${name:-}" ]] && continue
        detail="${detail//|/\\|}"
        # shellcheck disable=SC2016  # backticks are Markdown, not shell
        printf '| `%s` | %s | **%s** | %s |\n' "$name" "$requirement" "$result" "$detail"
    done < "$RESULTS"
    echo
    echo "Summary: $PASSED passed, $FAILED failed, $SKIPPED skipped ($TOTAL checks)."
    echo
    echo "## Environment"
    echo
    echo '```text'
    cat "$ENVIRONMENT"
    echo '```'
    echo
    echo "## Coverage notes"
    echo
    echo "- Android checks are skipped when no SDK is configured. The Android"
    echo "  instrumentation task \`connectedDebugAndroidTest\` is deliberately not run:"
    echo "  it needs a dedicated emulator/device and the Android Gradle Plugin may"
    echo "  uninstall the app and clear its private state after the run."
    echo "- Server GUI tests do not build a DMG/MSI/DEB. Native packaging is covered"
    echo "  separately in \`docs/release.md\` and \`docs/server-gui.md\`."
    echo "- \`cargo audit\` only runs when it is installed and a local advisory database"
    echo "  exists; the script does not fetch one. \`cargo deny\` only runs when it is"
    echo "  installed and a \`deny.toml\` exists."
    echo "- A green result means only that these automated checks passed on this"
    echo "  machine at this commit/tree. Review the logs in this directory for details."
    echo
    if [[ "$REQUIRED_FAILED" -ne 0 ]]; then
        echo "## Result: FAIL"
        echo
        echo "At least one required check failed. See the logs beside this report."
    else
        echo "## Result: PASS"
        echo
        echo "Every required check that could run passed. Optional and conditional"
        echo "checks that were skipped are listed above."
    fi
} > "$REPORT"

printf '\nReport: %s\n' "$REPORT"
if [[ "$REQUIRED_FAILED" -ne 0 ]]; then
    printf 'Result: FAIL — at least one required check failed.\n'
    exit 1
fi
printf 'Result: PASS — all required checks that could run passed.\n'
