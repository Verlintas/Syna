#!/usr/bin/env bash
# Checks APK identity, version, ABIs, and native-library contents.
#
# Usage:
#   scripts/check-apk-contents.sh <apk> [versionName] [versionCode] [output-dir]
#
# The expected version defaults to android/gradle.properties. When an output
# directory is given, aapt badging and native-library SHA-256 hashes are written
# there. This script does not verify the signing certificate; use
# scripts/verify-apk-release.sh for a release artifact.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$ROOT/scripts/release-common.sh"

APK="${1:-}"
EXPECTED_NAME="${2:-$(release_version_name "$ROOT")}"
EXPECTED_CODE="${3:-$(release_version_code "$ROOT")}"
OUT_DIR="${4:-}"

[ -n "$APK" ] || release_fail "usage: $0 <apk> [versionName] [versionCode] [output-dir]"
[ -f "$APK" ] || release_fail "APK not found: $APK"
release_require_command unzip "unzip is required to inspect the APK"

if [ -n "$OUT_DIR" ]; then
    mkdir -p "$OUT_DIR"
fi

AAPT="${AAPT:-$(release_require_android_tool aapt 'aapt' '' "$ROOT")}"
BADGING="$("$AAPT" dump badging "$APK")"
ACTUAL_PACKAGE="$(printf '%s\n' "$BADGING" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1)"
ACTUAL_NAME="$(printf '%s\n' "$BADGING" | sed -n "s/^package:.*versionName='\([^']*\)'.*/\1/p" | head -n 1)"
ACTUAL_CODE="$(printf '%s\n' "$BADGING" | sed -n "s/^package:.*versionCode='\([0-9][0-9]*\)'.*/\1/p" | head -n 1)"
[ "$ACTUAL_PACKAGE" = "com.syna.app" ] || release_fail \
    "APK applicationId is '$ACTUAL_PACKAGE', expected 'com.syna.app'"
[ -n "$ACTUAL_NAME" ] || release_fail "aapt did not report a versionName for $APK"
[ -n "$ACTUAL_CODE" ] || release_fail "aapt did not report a versionCode for $APK"
[ "$ACTUAL_NAME" = "$EXPECTED_NAME" ] || release_fail \
    "APK versionName is '$ACTUAL_NAME', expected '$EXPECTED_NAME' (tag/version mismatch)"
[ "$ACTUAL_CODE" = "$EXPECTED_CODE" ] || release_fail \
    "APK versionCode is '$ACTUAL_CODE', expected '$EXPECTED_CODE'"

if [ -n "$OUT_DIR" ]; then
    printf '%s\n' "$BADGING" > "$OUT_DIR/aapt-badging.txt"
fi

ENTRIES="$(unzip -Z1 "$APK")"
for ABI in arm64-v8a x86_64; do
    LIB="lib/$ABI/libsyna_ffi.so"
    printf '%s\n' "$ENTRIES" | grep -qx "$LIB" \
        || release_fail "APK is missing $LIB; rebuild Android native libraries with android/scripts/build-rust.sh"
done

if printf '%s\n' "$ENTRIES" | grep -Eiq \
    '(^|/)([^/]+\.(db|sqlite|sqlite3|db-wal|db-shm|db-journal|jks|keystore|p12|pfx|pem|key|token|env)|mapping\.txt|configuration\.txt|seeds\.txt|usage\.txt|server-gui\.json)$'; then
    printf '%s\n' "$ENTRIES" | grep -Ei \
        '(^|/)([^/]+\.(db|sqlite|sqlite3|db-wal|db-shm|db-journal|jks|keystore|p12|pfx|pem|key|token|env)|mapping\.txt|configuration\.txt|seeds\.txt|usage\.txt|server-gui\.json)$' >&2
    release_fail "APK contains a forbidden user-data, secret, or debug file"
fi

if [ -n "$OUT_DIR" ]; then
    : > "$OUT_DIR/native-libs-sha256.txt"
    for ABI in arm64-v8a x86_64; do
        LIB="lib/$ABI/libsyna_ffi.so"
        HASH="$(unzip -p "$APK" "$LIB" | release_sha256_stdin)"
        [ -n "$HASH" ] || release_fail "could not hash $LIB from the APK"
        printf '%s  %s\n' "$HASH" "$LIB" >> "$OUT_DIR/native-libs-sha256.txt"
    done
fi

release_note "APK contents OK: $APK ($EXPECTED_NAME, versionCode $EXPECTED_CODE, arm64-v8a/x86_64 native libraries)"
