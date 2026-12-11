#!/usr/bin/env bash
# Two-clean-build comparison for the Rust relay (SUP-03).
#
# Builds `syna-server` twice from the same source with the reproducible-build
# environment and compares the binary hashes. A difference means the release
# pipeline cannot yet promise that a rebuild matches the shipped binary, so the
# check fails instead of printing "looks reproducible".
#
# Usage:
#   scripts/verify-reproducible-relay.sh            # full comparison
#   scripts/verify-reproducible-relay.sh --keep     # keep both target dirs
#
# Cost: two full release builds of the workspace dependency graph (several
# minutes on a laptop). CI should run it on a schedule or on release branches,
# not on every pull request.
#
# Scope: the Rust relay binary only. The Android APK, DMG/MSI/DEB packaging and
# the host C compiler used by aws-lc-rs are separate, documented gaps
# (docs/release.md section 11.2).
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

keep=0
[ "${1:-}" = "--keep" ] && keep=1

if [ -n "$(git status --porcelain)" ]; then
    printf 'warning: working tree is dirty; the comparison still holds for this tree,\n' >&2
    printf '         but the result is not attributable to a commit.\n' >&2
fi

eval "$("$ROOT/scripts/reproducible-build.sh")"
export CARGO_INCREMENTAL=0

workdir="$(mktemp -d "${TMPDIR:-/tmp}/syna-repro.XXXXXX")"
cleanup() {
    if [ "$keep" -eq 1 ]; then
        printf 'kept: %s\n' "$workdir"
    else
        rm -rf "$workdir"
    fi
}
trap cleanup EXIT

echo "build 1/2 ..."
CARGO_TARGET_DIR="$workdir/a" cargo build --quiet --release --locked -p syna-server
echo "build 2/2 ..."
CARGO_TARGET_DIR="$workdir/b" cargo build --quiet --release --locked -p syna-server

first="$workdir/a/release/syna-server"
second="$workdir/b/release/syna-server"
for binary in "$first" "$second"; do
    [ -f "$binary" ] || { printf 'error: missing %s\n' "$binary" >&2; exit 1; }
done

hash_of() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        shasum -a 256 "$1" | awk '{print $1}'
    fi
}

first_hash="$(hash_of "$first")"
second_hash="$(hash_of "$second")"

printf 'build 1 sha256: %s\n' "$first_hash"
printf 'build 2 sha256: %s\n' "$second_hash"

if [ "$first_hash" != "$second_hash" ]; then
    printf 'REPRODUCIBILITY FAILED: the two builds differ.\n' >&2
    printf 'Investigate before claiming reproducible builds; see docs/release.md 11.2.\n' >&2
    exit 1
fi

printf 'reproducible relay build OK: two clean builds are byte-identical\n'