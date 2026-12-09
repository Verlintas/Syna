#!/usr/bin/env bash
# Fails when docs/compatibility.html is not the exact output of
# docs/compatibility.toml. Run scripts/generate-compatibility.py after editing.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
exec python3 "$ROOT/scripts/generate-compatibility.py" --check
