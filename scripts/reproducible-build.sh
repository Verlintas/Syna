#!/usr/bin/env bash
# Reproducible-build environment for Syna release artifacts (SUP-03).
#
# Usage (bash or zsh):
#
#   eval "$(scripts/reproducible-build.sh)"
#   cargo build --release --locked -p syna-server
#
# The script prints `export` statements and does nothing else, so it works the
# same when sourced, eval'd, or called from a Makefile.
#
# It sets:
#   * SOURCE_DATE_EPOCH   from the tagged commit's committer time, so generated
#                         metadata (SBOM timestamp, build-info) is stable;
#   * RUSTFLAGS           with --remap-path-prefix for the workspace root, the
#                         Cargo registry, and the rustc sysroot, so absolute
#                         build paths do not leak into binaries or debug info;
#   * CARGO_INCREMENTAL=0 so the same inputs produce the same object code.
#
# It cannot remove every non-determinism. Known remaining inputs are listed in
# docs/release.md. Do not claim bit-for-bit reproducibility without the
# two-clean-build comparison described there.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

epoch="${SOURCE_DATE_EPOCH:-}"
if ! [[ "$epoch" =~ ^[0-9]+$ ]]; then
    epoch="$(git -C "$ROOT" log -1 --format=%ct HEAD 2>/dev/null || true)"
fi
if ! [[ "$epoch" =~ ^[0-9]+$ ]]; then
    printf 'reproducible-build: cannot determine SOURCE_DATE_EPOCH; set it explicitly\n' >&2
    exit 1
fi
if [[ "$epoch" -lt 1700000000 ]]; then
    printf 'reproducible-build: SOURCE_DATE_EPOCH=%s looks wrong (before 2023-11-14)\n' "$epoch" >&2
    exit 1
fi

cargo_home="${CARGO_HOME:-$HOME/.cargo}"
sysroot="$(rustc --print sysroot 2>/dev/null || true)"

flags="${RUSTFLAGS:-}"
flags="$flags --remap-path-prefix=$ROOT=/syna"
flags="$flags --remap-path-prefix=$cargo_home/registry/src=/cargo/registry/src"
flags="$flags --remap-path-prefix=$cargo_home/git/checkouts=/cargo/git/checkouts"
if [[ -n "$sysroot" ]]; then
    flags="$flags --remap-path-prefix=$sysroot=/rust"
fi
flags="${flags# }"

printf 'export SOURCE_DATE_EPOCH=%q\n' "$epoch"
printf 'export CARGO_INCREMENTAL=0\n'
printf 'export RUSTFLAGS=%q\n' "$flags"
printf 'export SYNA_REPRO_ROOT=%q\n' "$ROOT"
printf 'export SYNA_REPRO_RUSTFLAGS=%q\n' "$flags"