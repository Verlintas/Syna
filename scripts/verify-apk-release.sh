#!/usr/bin/env bash
# Verifies a signed release APK against the committed public certificate
# fingerprint and the single version source.
#
# Usage:
#   scripts/verify-apk-release.sh <apk> [versionName] [versionCode] [output-dir]
#
# Requires apksigner and aapt from the Android SDK build-tools. The expected
# certificate SHA-256 in scripts/android-release-signing-cert.sha256 is public
# information; the private key is never in this repository.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$ROOT/scripts/release-common.sh"

APK="${1:-}"
EXPECTED_NAME="${2:-$(release_version_name "$ROOT")}"
EXPECTED_CODE="${3:-$(release_version_code "$ROOT")}"
OUT_DIR="${4:-}"
EXPECTED_FILE="$ROOT/scripts/android-release-signing-cert.sha256"

[ -n "$APK" ] || release_fail "usage: $0 <apk> [versionName] [versionCode] [output-dir]"
[ -f "$APK" ] || release_fail "APK not found: $APK"
[ -f "$EXPECTED_FILE" ] || release_fail "expected signing certificate file is missing: $EXPECTED_FILE"

APKSIGNER="${APKSIGNER:-$(release_require_android_tool apksigner 'apksigner' '' "$ROOT")}"
export AAPT="${AAPT:-$(release_require_android_tool aapt 'aapt' '' "$ROOT")}"

if [ -n "$OUT_DIR" ]; then
    mkdir -p "$OUT_DIR"
fi

"$ROOT/scripts/check-apk-contents.sh" "$APK" "$EXPECTED_NAME" "$EXPECTED_CODE" "$OUT_DIR"

EXPECTED="$(grep -v '^[[:space:]]*#' "$EXPECTED_FILE" | grep -v '^[[:space:]]*$' | head -n 1 | release_normalize_sha256)"
[ -n "$EXPECTED" ] || release_fail "no expected certificate fingerprint in $EXPECTED_FILE"

VERIFY_OUTPUT="$("$APKSIGNER" verify --verbose --print-certs "$APK")"
printf '%s\n' "$VERIFY_OUTPUT" | grep -q '^Verifies$' \
    || release_fail "apksigner reports that $APK does not verify"
printf '%s\n' "$VERIFY_OUTPUT" | grep -qE 'Verified using v[23] scheme .*: true' \
    || release_fail "APK is not signed with APK Signature Scheme v2 or v3"

ACTUAL="$(printf '%s\n' "$VERIFY_OUTPUT" | awk -F': ' '/certificate SHA-256 digest/ {print $NF; exit}' | release_normalize_sha256)"
[ -n "$ACTUAL" ] || release_fail "apksigner did not report a signing certificate SHA-256"
[ "$ACTUAL" = "$EXPECTED" ] || release_fail \
    "APK signing certificate mismatch: got $ACTUAL, expected $EXPECTED (see scripts/android-release-signing-cert.sha256)"

if [ -n "$OUT_DIR" ]; then
    printf '%s\n' "$VERIFY_OUTPUT" > "$OUT_DIR/apksigner-verify.txt"
    printf '%s\n' "$EXPECTED" > "$OUT_DIR/signing-cert-sha256.txt"
fi

release_note "APK release verification OK: $APK"
release_note "  version: $EXPECTED_NAME ($EXPECTED_CODE)"
release_note "  signing certificate SHA-256: $EXPECTED"
