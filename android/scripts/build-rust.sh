#!/bin/sh
# Builds the Rust core for Android and copies the shared libraries into jniLibs.
set -eu

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$ANDROID_HOME" ]; then
    echo "ANDROID_HOME or ANDROID_SDK_ROOT must point at the Android SDK" >&2
    exit 1
fi

NDK="${SYNA_NDK_PATH:-$ANDROID_HOME/ndk/27.0.12077973}"
if [ ! -d "$NDK" ]; then
    echo "Android NDK not found at $NDK; set SYNA_NDK_PATH" >&2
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
    target_env="$(printf '%s' "$rust_target" | tr '[:lower:]-' '[:upper:]_')"

    export "CARGO_TARGET_${target_env}_LINKER=$TOOLCHAIN/${clang_prefix}${API}-clang"
    export "CC_${target_env}=$TOOLCHAIN/${clang_prefix}${API}-clang"
    export "AR_${target_env}=$TOOLCHAIN/llvm-ar"

    "$CARGO" build -p syna-ffi --release --target "$rust_target"
    mkdir -p "$ROOT/android/app/src/main/jniLibs/$abi"
    cp "$ROOT/target/$rust_target/release/libsyna_ffi.so" \
        "$ROOT/android/app/src/main/jniLibs/$abi/libsyna_ffi.so"
}

cd "$ROOT"
build_target aarch64-linux-android arm64-v8a aarch64-linux-android
build_target x86_64-linux-android x86_64 x86_64-linux-android
echo "Rust Android libraries updated."
