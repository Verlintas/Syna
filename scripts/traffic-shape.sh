#!/usr/bin/env bash
# MET-12 operator report: ciphertext-size distribution across the shared 1:1/MLS
# padding buckets, plus the deterministic send-jitter policy distribution.
#
# The MLS table comes from scripts/padding-report.sh (the MET-05 regression
# test). The second command is the MET-12 gate: it measures the 1:1 bucket path,
# re-measures the MLS wire path, asserts both reach the same monotonic bucket
# set, and samples the documented 0-500 ms jitter policy without sleeping.
#
# Attach the stdout to the audit packet. It measures Syna ciphertext, not TLS
# records or packets; see docs/security/traffic-analysis.md for what remains
# manual (a real device/relay capture).
set -euo pipefail
cd "$(dirname "$0")/.."

echo "== MET-12: MLS ciphertext distribution (scripts/padding-report.sh) =="
./scripts/padding-report.sh

echo
echo "== MET-12: shared bucket set and send-jitter gate =="
cargo test --locked -p syna-core --test traffic_shape -- --nocapture

echo
echo "Manual follow-up remains: capture real TLS records on a device/relay pair"
echo "and record message/recipient counts and coarse timing; see"
echo "docs/security/traffic-analysis.md."
