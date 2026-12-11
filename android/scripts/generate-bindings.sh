#!/bin/sh
# Regenerates the UniFFI Kotlin bindings checked into the Android app.
set -eu

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

# `rust-transport` must stay enabled for both the library build and the
# bindgen run: Cargo unifies features per invocation, and without it the
# regenerated dylib loses ffi::RustTransport and the Android bindings would
# silently drop the class (SRV-01).
cargo build -p syna-ffi --features rust-transport
case "$(uname -s)" in
    Darwin) LIBRARY="$ROOT/target/debug/libsyna_ffi.dylib" ;;
    *) LIBRARY="$ROOT/target/debug/libsyna_ffi.so" ;;
esac

rm -rf "$ROOT/android/app/src/main/java/com/syna/core"
cargo run -p syna-ffi --features "bindgen rust-transport" --bin uniffi-bindgen -- generate \
    --library "$LIBRARY" \
    --language kotlin \
    --out-dir "$ROOT/android/app/src/main/java" \
    --no-format

# The generated file name does not affect Kotlin, but a stable name is easier
# to review.
BINDINGS="$ROOT/android/app/src/main/java/com/syna/core/SynaFfi.kt"
mv "$ROOT/android/app/src/main/java/com/syna/core/syna_ffi.kt" "$BINDINGS"

# UniFFI's --no-format output keeps trailing spaces. Strip them through a
# temporary file so the command works with both BSD/macOS and GNU sed.
STRIPPED="$(mktemp "${TMPDIR:-/tmp}/syna-ffi.XXXXXX")"
sed -e 's/[[:space:]]*$//' "$BINDINGS" > "$STRIPPED"
cat "$STRIPPED" > "$BINDINGS"
rm -f "$STRIPPED"

echo "Kotlin bindings regenerated."
