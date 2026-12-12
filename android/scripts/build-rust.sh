#!/bin/sh
# Builds the Rust core for Android and copies the shared libraries into jniLibs.
#
# The release NDK is pinned. A local experiment with another NDK is possible by
# setting SYNA_ALLOW_NDK_MISMATCH=1, but release artifacts must use the pinned
# revision recorded here and in docs/release.md.
set -eu

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$ANDROID_HOME" ]; then
    echo "ANDROID_HOME or ANDROID_SDK_ROOT must point at the Android SDK" >&2
    exit 1
fi

NDK_VERSION="27.0.12077973"
NDK="${SYNA_NDK_PATH:-$ANDROID_HOME/ndk/$NDK_VERSION}"
if [ ! -d "$NDK" ]; then
    echo "Android NDK not found at $NDK; install NDK $NDK_VERSION or set SYNA_NDK_PATH" >&2
    exit 1
fi

NDK_REVISION="$(sed -n 's/^Pkg\.Revision[[:space:]]*=[[:space:]]*//p' "$NDK/source.properties" 2>/dev/null | tr -d '\r' | tail -n 1)"
if [ "$NDK_REVISION" != "$NDK_VERSION" ] && [ "${SYNA_ALLOW_NDK_MISMATCH:-0}" != "1" ]; then
    echo "Android NDK at $NDK has revision '${NDK_REVISION:-unknown}', expected $NDK_VERSION." >&2
    echo "Install the pinned NDK, set SYNA_NDK_PATH to it, or set SYNA_ALLOW_NDK_MISMATCH=1 for a non-release experiment." >&2
    exit 1
fi

CARGO="${CARGO:-$HOME/.cargo/bin/cargo}"
if [ ! -x "$CARGO" ]; then
    CARGO="cargo"
fi

HOST_TAG="darwin-x86_64"
case "$(uname -s)" in
    Linux) HOST_TAG="linux-x86_64" ;;
esac
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
API=26

build_target() {
    rust_target="$1"
    abi="$2"
    clang_prefix="$3"
    # Cargo's linker key is the uppercased target; cc-rs looks up the
    # target-specific compiler under the lowercased, underscore form. The
    # rustls/aws-lc-rs provider compiles C and assembly, so both are needed.
    target_env="$(printf '%s' "$rust_target" | tr '[:lower:]-' '[:upper:]_')"
    target_underscore="$(printf '%s' "$rust_target" | tr '-' '_')"

    export "CARGO_TARGET_${target_env}_LINKER=$TOOLCHAIN/${clang_prefix}${API}-clang"
    export "CC_${target_underscore}=$TOOLCHAIN/${clang_prefix}${API}-clang"
    export "AR_${target_underscore}=$TOOLCHAIN/llvm-ar"

    # `rust-transport` exposes ffi::RustTransport (ADR 0005, SRV-01). Since
    # stage 4 it carries the default auth exchange whenever the relay advertises
    # `tls-exporter`; OkHttp remains the compatibility fallback.
    "$CARGO" build --locked -p syna-ffi --release --target "$rust_target" \
        --features rust-transport
    mkdir -p "$ROOT/android/app/src/main/jniLibs/$abi"
    cp "$ROOT/target/$rust_target/release/libsyna_ffi.so" \
        "$ROOT/android/app/src/main/jniLibs/$abi/libsyna_ffi.so"
}

cd "$ROOT"
echo "Using Android NDK $NDK_REVISION from $NDK"
build_target aarch64-linux-android arm64-v8a aarch64-linux-android
build_target x86_64-linux-android x86_64 x86_64-linux-android
echo "Rust Android libraries updated."
