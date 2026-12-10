#!/usr/bin/env bash
# Runs the deterministic decoder-robustness harness in CI.
#
# Why not only cargo-fuzz: libFuzzer needs a nightly toolchain and a long budget,
# so it cannot be a required gate on every pull request. This harness gives a
# fast, deterministic, dependency-free gate that runs on the pinned stable
# toolchain, and it fails closed on a panic, a hang, or a budget overrun.
#
# Layering:
#   * every pull request: this harness (seconds)
#   * scheduled / nightly: the same corpus with `cargo fuzz` once a nightly
#     toolchain is available (see docs/security/decoder-fuzzing.md)
#
# Usage: scripts/check-decoder-robustness.sh
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# `--locked` keeps CI honest: a lockfile change must be committed deliberately.
exec cargo run --quiet --locked -p syna-core --example decoder_robustness