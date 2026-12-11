#!/usr/bin/env bash
# MET-05 measurement: print the MLS ciphertext-size distribution across the
# shared 1:1/MLS padding buckets. The test fails if a message stops landing on a
# bucket, so a regression is visible even when stdout is captured.
set -euo pipefail
cd "$(dirname "$0")/.."
cargo test --locked -p syna-core --lib padding_report -- --nocapture
