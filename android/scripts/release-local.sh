#!/usr/bin/env bash
# Builds a self-signed Android community release and writes SHA-256 checksums.
#
# This script never creates, copies, or stores a keystore. Export all four
# signing variables first (their values are read only from the environment).
# See docs/release.md and docs/community-release.md.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ANDROID_DIR="$ROOT/android"
STAGE="$ANDROID_DIR/app/build/outputs/community-release"

fail() {
    printf 'error: %s\n' "$*" >&2
    exit 1
}

note() {
    printf '%s\n' "$*"
}

# shellcheck disable=SC2016  # Print the literal $HOME for the operator's shell.
KEYTOOL_EXAMPLE='keytool -genkeypair -v \
  -keystore "$HOME/.syna/keys/syna-release.jks" \
  -storetype PKCS12 \
  -alias syna-release \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -dname "CN=Syna Community Release, O=Syna, C=US"'

missing=()
for name in SYNA_KEYSTORE SYNA_KEYSTORE_PASSWORD SYNA_KEY_ALIAS SYNA_KEY_PASSWORD; do
    if [ -z "${!name:-}" ]; then
        missing+=("$name")
    fi
done

if [ "${#missing[@]}" -ne 0 ]; then
    printf 'error: missing release signing value(s): %s\n\n' "${missing[*]}" >&2
    printf 'Generate a keystore once, offline, and keep encrypted backups of it:\n\n' >&2
    printf '%s\n\n' "$KEYTOOL_EXAMPLE" >&2
    printf 'Then export all four values in your shell (never commit them):\n\n' >&2
    # shellcheck disable=SC2016  # The operator copies these literal export lines.
    printf '  export SYNA_KEYSTORE="$HOME/.syna/keys/syna-release.jks"\n' >&2
    printf '  export SYNA_KEYSTORE_PASSWORD="<store password>"\n' >&2
    printf '  export SYNA_KEY_ALIAS="syna-release"\n' >&2
    printf '  export SYNA_KEY_PASSWORD="<key password>"\n\n' >&2
    printf 'With PKCS12, the key password normally equals the store password.\n' >&2
    printf 'This script never generates or stores a keystore.\n' >&2
    exit 2
fi

case "$SYNA_KEYSTORE" in
    /*) KEYSTORE_PATH="$SYNA_KEYSTORE" ;;
    *) KEYSTORE_PATH="$ANDROID_DIR/$SYNA_KEYSTORE" ;;
esac
if [ ! -f "$KEYSTORE_PATH" ] || [ ! -r "$KEYSTORE_PATH" ]; then
    fail "keystore not found or not readable: $KEYSTORE_PATH"
fi
# Gradle resolves a relative SYNA_KEYSTORE against android/; make it explicit.
export SYNA_KEYSTORE="$KEYSTORE_PATH"
# Fail the build if signing unexpectedly becomes incomplete.
export SYNA_REQUIRE_RELEASE_SIGNING=1

if [ -n "${SYNA_GPG_KEY:-}" ] && ! command -v gpg >/dev/null 2>&1; then
    fail "SYNA_GPG_KEY is set but gpg is not installed; install gpg or unset SYNA_GPG_KEY"
fi

if [ -e "$STAGE/SHA256SUMS" ] || [ -e "$STAGE/SHA256SUMS.asc" ]; then
    fail "refusing to overwrite existing checksums in $STAGE; remove that directory to publish a new build"
fi

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] && [ -f "$ANDROID_DIR/local.properties" ]; then
    SDK="$(sed -n 's/^sdk\.dir=//p' "$ANDROID_DIR/local.properties" | tail -n 1)"
fi

latest_build_tool() {
    tool_name="$1"
    [ -n "$SDK" ] || return 1
    matches=()
    for candidate in "$SDK"/build-tools/*/"$tool_name"; do
        if [ -x "$candidate" ]; then
            matches+=("$candidate")
        fi
    done
    [ "${#matches[@]}" -gt 0 ] || return 1
    if printf '1\n2\n' | sort -V >/dev/null 2>&1; then
        printf '%s\n' "${matches[@]}" | sort -V | tail -n 1
    else
        printf '%s\n' "${matches[@]}" | sort | tail -n 1
    fi
}

file_size() {
    if stat -f%z "$1" >/dev/null 2>&1; then
        stat -f%z "$1"
    else
        stat -c%s "$1"
    fi
}

sha256_file() {
    if command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | awk '{print $1}'
    elif command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        openssl dgst -sha256 "$1" | awk '{print $NF}'
    fi
}

cd "$ANDROID_DIR"

note "==> Building signed release (signing values are never printed)"
./gradlew --no-daemon \
    :app:clean \
    :app:testDebugUnitTest \
    :app:lintDebug \
    :app:assembleRelease \
    :app:bundleRelease \
    :app:verifyReleaseConfig

APK="$ANDROID_DIR/app/build/outputs/apk/release/app-release.apk"
AAB="$ANDROID_DIR/app/build/outputs/bundle/release/app-release.aab"
[ -f "$APK" ] || fail "signed APK not found at $APK (release signing did not produce app-release.apk)"
[ -f "$AAB" ] || fail "signed AAB not found at $AAB (release signing did not produce a signed bundle)"

if [ -e "$STAGE/SHA256SUMS" ] || [ -e "$STAGE/SHA256SUMS.asc" ]; then
    fail "refusing to overwrite existing checksums in $STAGE; remove that directory to publish a new build"
fi
mkdir -p "$STAGE"
cp -f "$APK" "$STAGE/app-release.apk"
cp -f "$AAB" "$STAGE/app-release.aab"

APKSIGNER="$(latest_build_tool apksigner || true)"
if [ -n "$APKSIGNER" ]; then
    note "==> Verifying APK signature with $APKSIGNER"
    "$APKSIGNER" verify --verbose --print-certs "$STAGE/app-release.apk" \
        | tee "$STAGE/apksigner-verify.txt"
    FINGERPRINT="$(awk -F': ' '/certificate SHA-256 digest/ {print $NF; exit}' \
        "$STAGE/apksigner-verify.txt")"
    [ -n "$FINGERPRINT" ] || fail "apksigner did not report a signing certificate"
    printf '%s\n' "$FINGERPRINT" > "$STAGE/signing-cert-sha256.txt"
else
    note "warning: apksigner not found under the Android SDK; APK signature was not verified"
fi

AAPT="$(latest_build_tool aapt || true)"
if [ -n "$AAPT" ]; then
    note "==> Recording APK badging with $AAPT"
    "$AAPT" dump badging "$STAGE/app-release.apk" > "$STAGE/aapt-badging.txt"
    if ! grep -E '^(package:|sdkVersion:|targetSdkVersion:|application-label:)' \
        "$STAGE/aapt-badging.txt"; then
        note "warning: aapt did not report the expected package/SDK lines"
    fi
else
    note "warning: aapt not found under the Android SDK; APK badging was not checked"
fi

if command -v unzip >/dev/null 2>&1; then
    AAB_ENTRIES="$(unzip -Z1 "$STAGE/app-release.aab")"
    if ! printf '%s\n' "$AAB_ENTRIES" | grep -qx 'META-INF/MANIFEST.MF'; then
        fail "AAB has no META-INF/MANIFEST.MF; it is not a signed bundle"
    fi
    if ! printf '%s\n' "$AAB_ENTRIES" | grep -qE '^META-INF/[^/]+\.(RSA|DSA|EC)$'; then
        fail "AAB has no JAR signature block; it is not a signed bundle"
    fi
    note "==> Signed AAB contains META-INF/MANIFEST.MF and a JAR signature block"
else
    note "warning: unzip not found; AAB signature block was not checked"
fi

APK_SHA="$(sha256_file "$STAGE/app-release.apk")"
AAB_SHA="$(sha256_file "$STAGE/app-release.aab")"
printf '%s  %s\n' "$APK_SHA" "app-release.apk" > "$STAGE/SHA256SUMS"
printf '%s  %s\n' "$AAB_SHA" "app-release.aab" >> "$STAGE/SHA256SUMS"

if [ -n "${SYNA_GPG_KEY:-}" ]; then
    command -v gpg >/dev/null 2>&1 \
        || fail "SYNA_GPG_KEY is set but gpg is not installed; install gpg or unset SYNA_GPG_KEY"
    note "==> Signing SHA256SUMS with GPG key $SYNA_GPG_KEY"
    gpg --batch --yes --local-user "$SYNA_GPG_KEY" \
        --armor --detach-sign --output "$STAGE/SHA256SUMS.asc" "$STAGE/SHA256SUMS"
    gpg --verify "$STAGE/SHA256SUMS.asc" "$STAGE/SHA256SUMS"
else
    note "==> GPG signing skipped (SYNA_GPG_KEY is not set); SHA256SUMS is unsigned"
fi

note ""
note "Community release artifacts"
note "  source APK:  $APK"
note "  source AAB:  $AAB"
note "  staged APK:  $STAGE/app-release.apk ($(file_size "$STAGE/app-release.apk") bytes)"
note "  staged AAB:  $STAGE/app-release.aab ($(file_size "$STAGE/app-release.aab") bytes)"
note "  checksums:   $STAGE/SHA256SUMS"
note "  APK SHA-256: $APK_SHA"
note "  AAB SHA-256: $AAB_SHA"
if [ -f "$STAGE/signing-cert-sha256.txt" ]; then
    note "  signing certificate SHA-256: $(cat "$STAGE/signing-cert-sha256.txt")"
fi
if [ -f "$STAGE/SHA256SUMS.asc" ]; then
    note "  GPG signature: $STAGE/SHA256SUMS.asc"
fi
