#!/usr/bin/env bash
# Builds a self-signed Android community release and writes SHA-256 checksums.
#
# This script never creates, copies, or stores a keystore. Export all four
# signing variables first (their values are read only from the environment).
# See docs/release.md and docs/community-release.md.
#
# It rebuilds the Android native libraries when they are missing or older than
# the Rust sources, verifies the signed APK certificate against
# scripts/android-release-signing-cert.sha256, inspects the APK for both native
# ABIs, and records the native-library hashes.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$ROOT/scripts/release-common.sh"

ANDROID_DIR="$ROOT/android"
STAGE="$ANDROID_DIR/app/build/outputs/community-release"
VERSION_NAME="$(release_version_name "$ROOT")"
VERSION_CODE="$(release_version_code "$ROOT")"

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
    release_fail "keystore not found or not readable: $KEYSTORE_PATH"
fi
# Gradle resolves a relative SYNA_KEYSTORE against android/; make it explicit.
export SYNA_KEYSTORE="$KEYSTORE_PATH"
# Fail the build if signing unexpectedly becomes incomplete.
export SYNA_REQUIRE_RELEASE_SIGNING=1

if [ -n "${SYNA_GPG_KEY:-}" ] && ! command -v gpg >/dev/null 2>&1; then
    release_fail "SYNA_GPG_KEY is set but gpg is not installed; install gpg or unset SYNA_GPG_KEY"
fi

if [ -e "$STAGE/SHA256SUMS" ] || [ -e "$STAGE/SHA256SUMS.asc" ]; then
    release_fail "refusing to overwrite existing checksums in $STAGE; remove that directory to publish a new build"
fi
mkdir -p "$STAGE"

SDK="$(release_sdk_dir "$ROOT")"
[ -n "$SDK" ] || release_fail \
    "Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT (or android/local.properties)."
export ANDROID_HOME="${ANDROID_HOME:-$SDK}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$SDK}"
APKSIGNER="$(release_require_android_tool apksigner 'apksigner' "${APKSIGNER:-}" "$ROOT")"
AAPT="$(release_require_android_tool aapt 'aapt' "${AAPT:-}" "$ROOT")"
export APKSIGNER AAPT

# Tag/version guard. A local build before the tag exists is allowed, but a build
# made from an existing tag must match it exactly.
if [ -n "${SYNA_RELEASE_TAG:-}" ]; then
    "$ROOT/scripts/verify-release-tag.sh" "$SYNA_RELEASE_TAG" \
        --require-head --require-version --require-clean
elif TAG_AT_HEAD="$(git -C "$ROOT" describe --tags --exact-match HEAD 2>/dev/null)"; then
    "$ROOT/scripts/verify-release-tag.sh" "$TAG_AT_HEAD" \
        --require-head --require-version --require-clean
else
    release_note "warning: HEAD is not tagged; the CI release guard will require tag v$VERSION_NAME at publication time" >&2
fi

native_is_stale() {
    local so="$1"
    local path
    for path in core/src ffi/src; do
        if find "$ROOT/$path" -type f -newer "$so" -print -quit | grep -q .; then
            return 0
        fi
    done
    for path in Cargo.toml Cargo.lock rust-toolchain.toml core/Cargo.toml ffi/Cargo.toml; do
        if [ "$ROOT/$path" -nt "$so" ]; then
            return 0
        fi
    done
    return 1
}

native_stale=0
for abi in arm64-v8a x86_64; do
    so="$ANDROID_DIR/app/src/main/jniLibs/$abi/libsyna_ffi.so"
    if [ ! -s "$so" ] || native_is_stale "$so"; then
        native_stale=1
    fi
done

if [ "$native_stale" -eq 1 ]; then
    release_note "==> Android native libraries are missing or older than the Rust sources; rebuilding"
    "$ROOT/android/scripts/build-rust.sh"
fi

for abi in arm64-v8a x86_64; do
    so="$ANDROID_DIR/app/src/main/jniLibs/$abi/libsyna_ffi.so"
    [ -s "$so" ] || release_fail "native library is missing after build: $so"
    if native_is_stale "$so"; then
        release_fail "native library is still older than the Rust sources: $so. Re-run android/scripts/build-rust.sh."
    fi
done

cd "$ANDROID_DIR"

release_note "==> Building signed release $VERSION_NAME ($VERSION_CODE); signing values are never printed"
./gradlew --no-daemon --no-build-cache -Dorg.gradle.caching=false \
    :app:clean \
    :app:testDebugUnitTest \
    :app:lintDebug \
    :app:assembleRelease \
    :app:bundleRelease \
    :app:verifyReleaseConfig

APK="$ANDROID_DIR/app/build/outputs/apk/release/app-release.apk"
AAB="$ANDROID_DIR/app/build/outputs/bundle/release/app-release.aab"
[ -f "$APK" ] || release_fail "signed APK not found at $APK (release signing did not produce app-release.apk)"
[ -f "$AAB" ] || release_fail "signed AAB not found at $AAB (release signing did not produce a signed bundle)"

release_note "==> Verifying APK certificate, version, and native libraries"
"$ROOT/scripts/verify-apk-release.sh" "$APK" "$VERSION_NAME" "$VERSION_CODE" "$STAGE"

if [ -e "$STAGE/SHA256SUMS" ] || [ -e "$STAGE/SHA256SUMS.asc" ]; then
    release_fail "refusing to overwrite existing checksums in $STAGE; remove that directory to publish a new build"
fi

cp -f "$APK" "$STAGE/app-release.apk"
cp -f "$AAB" "$STAGE/app-release.aab"

release_note "==> Writing reproducible build metadata"
"$ROOT/scripts/generate-build-info.sh" "$STAGE/build-info.json" "v$VERSION_NAME" "$VERSION_NAME" "android"

(
    cd "$STAGE"
    : > SHA256SUMS
    for artifact in \
        app-release.apk \
        app-release.aab \
        build-info.json \
        native-libs-sha256.txt \
        signing-cert-sha256.txt \
        apksigner-verify.txt \
        aapt-badging.txt; do
        [ -f "$artifact" ] || release_fail "staged release file is missing: $STAGE/$artifact"
        printf '%s  %s\n' "$(release_sha256_file "$artifact")" "$artifact" >> SHA256SUMS
    done
)

if command -v unzip >/dev/null 2>&1; then
    AAB_ENTRIES="$(unzip -Z1 "$STAGE/app-release.aab")"
    if ! printf '%s\n' "$AAB_ENTRIES" | grep -qx 'META-INF/MANIFEST.MF'; then
        release_fail "AAB has no META-INF/MANIFEST.MF; it is not a signed bundle"
    fi
    if ! printf '%s\n' "$AAB_ENTRIES" | grep -qE '^META-INF/[^/]+\.(RSA|DSA|EC)$'; then
        release_fail "AAB has no JAR signature block; it is not a signed bundle"
    fi
    if printf '%s\n' "$AAB_ENTRIES" | grep -Eiq \
        '(^|/)([^/]+\.(db|sqlite|sqlite3|db-wal|db-shm|db-journal|jks|keystore|p12|pfx|pem|key|token|env)|mapping\.txt|configuration\.txt|seeds\.txt|usage\.txt|server-gui\.json)$'; then
        printf '%s\n' "$AAB_ENTRIES" | grep -Ei \
            '(^|/)([^/]+\.(db|sqlite|sqlite3|db-wal|db-shm|db-journal|jks|keystore|p12|pfx|pem|key|token|env)|mapping\.txt|configuration\.txt|seeds\.txt|usage\.txt|server-gui\.json)$' >&2
        release_fail "AAB contains a forbidden user-data, secret, or debug file"
    fi
    release_note "==> Signed AAB contains META-INF/MANIFEST.MF and a JAR signature block"
else
    release_fail "unzip is required to verify the AAB signature block"
fi

if [ -n "${SYNA_GPG_KEY:-}" ]; then
    release_note "==> Signing SHA256SUMS with GPG key $SYNA_GPG_KEY"
    gpg --batch --yes --local-user "$SYNA_GPG_KEY" \
        --armor --detach-sign --output "$STAGE/SHA256SUMS.asc" "$STAGE/SHA256SUMS"
    gpg --verify "$STAGE/SHA256SUMS.asc" "$STAGE/SHA256SUMS"
else
    release_note "==> GPG signing skipped (SYNA_GPG_KEY is not set); SHA256SUMS is unsigned"
fi

APK_SHA="$(release_sha256_file "$STAGE/app-release.apk")"
AAB_SHA="$(release_sha256_file "$STAGE/app-release.aab")"
CERT_SHA="$(cat "$STAGE/signing-cert-sha256.txt")"

release_note ""
release_note "Community release artifacts ($VERSION_NAME, versionCode $VERSION_CODE)"
release_note "  source APK:  $APK"
release_note "  source AAB:  $AAB"
release_note "  staged APK:  $STAGE/app-release.apk"
release_note "  staged AAB:  $STAGE/app-release.aab"
release_note "  checksums:   $STAGE/SHA256SUMS"
release_note "  build info:  $STAGE/build-info.json"
release_note "  native libs: $STAGE/native-libs-sha256.txt"
release_note "  APK SHA-256: $APK_SHA"
release_note "  AAB SHA-256: $AAB_SHA"
release_note "  signing certificate SHA-256: $CERT_SHA"
if [ -f "$STAGE/SHA256SUMS.asc" ]; then
    release_note "  GPG signature: $STAGE/SHA256SUMS.asc"
fi
