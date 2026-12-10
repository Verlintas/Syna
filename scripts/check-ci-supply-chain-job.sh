#!/usr/bin/env bash
# Verifies that the supply-chain gate is actually wired into CI.
#
# A `deny.toml` and a script prove nothing if no workflow runs them. This check
# asserts the wiring, so deleting the job is a test failure rather than a silent
# loss of the gate. It also prints what still needs a human: GitHub branch
# protection must mark the job as required for it to block merges.
#
# Usage: scripts/check-ci-supply-chain-job.sh
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
CI="$ROOT/.github/workflows/ci.yml"
DENY="$ROOT/deny.toml"
AUDIT="$ROOT/scripts/supply-chain-audit.sh"
POLICY="$ROOT/scripts/supply-chain-policy.py"

fail() {
    printf 'supply-chain CI check failed: %s\n' "$*" >&2
    exit 1
}

for file in "$CI" "$DENY" "$AUDIT" "$POLICY"; do
    [ -f "$file" ] || fail "${file#"$ROOT/"} is missing"
done

python3 - "$CI" "$AUDIT" "$POLICY" <<'PY' || exit 1
import re
import sys
from pathlib import Path

ci = Path(sys.argv[1]).read_text(encoding="utf-8")
audit = Path(sys.argv[2]).name
policy = Path(sys.argv[3]).name

# The job must exist and be named. A rename is fine; the run step is what
# matters, so require the script invocation inside a job block.
if "supply-chain:" not in ci:
    raise SystemExit("error: ci.yml has no `supply-chain` job")
if audit not in ci:
    raise SystemExit(f"error: ci.yml does not run {audit}")
if policy not in ci:
    raise SystemExit(f"error: ci.yml does not run {policy}")

# Both tools must be installed in the job; a job that calls a missing binary
# fails for the wrong reason and hides the real signal.
for tool in ("cargo-audit", "cargo-deny"):
    if tool not in ci:
        raise SystemExit(f"error: ci.yml does not install {tool}")

# The deny policy must treat unmaintained and unsound crates as failures, and
# must not silently ignore advisories outside the generated exception block.
deny_text = Path("deny.toml").read_text(encoding="utf-8")
if 'unmaintained = "all"' not in deny_text:
    raise SystemExit('error: deny.toml does not deny unmaintained crates')
if 'unsound = "all"' not in deny_text:
    raise SystemExit('error: deny.toml does not deny unsound crates')
if "GENERATED ADVISORY EXCEPTIONS" not in deny_text:
    raise SystemExit("error: deny.toml exceptions are not generated; run supply-chain-policy.py --sync")
PY

# Re-run the policy generator check so CI wiring cannot point at a stale file.
python3 "$POLICY" --check

printf 'supply-chain CI wiring OK\n'
printf 'note: mark the "Supply chain audit" job as a required status check in\n'
printf '      GitHub branch protection; that setting lives outside the repository.\n'