#!/usr/bin/env bash
# MET-05/MET-13 measurement: print the MLS ciphertext-size distribution and the
# v1/v2 1:1 envelope overhead across the shared padding buckets. The tests fail
# if a message stops landing on a bucket or the v2 wrapper overhead drifts, so a
# regression is visible even when stdout is captured.
set -euo pipefail
cd "$(dirname "$0")/.."
cargo test --locked -p syna-core --lib padding_report -- --nocapture
cargo test --locked -p syna-core --test envelope_v2 padding_report_v2 -- --nocapture
