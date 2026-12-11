#!/usr/bin/env bash
# TST-11: fail when a TEE failure class loses its documentation row or the
# JVM test that pins it. The matrix lives between the BEGIN/END markers in
# docs/security/android-endpoint.md; the manifest below is the expected set.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
DOC="$ROOT/docs/security/android-endpoint.md"
TEST_DIR="$ROOT/android/app/src/test/java/com/syna/app/security"
BEGIN="<!-- BEGIN TEE-FAILURE-MATRIX -->"
END="<!-- END TEE-FAILURE-MATRIX -->"

# class | test file (without .kt) | test method
ROWS=(
  "TEE-only|KeySecurityLevelTest|teeOnlyDeviceReportsHardwareBackedTee"
  "StrongBox|KeySecurityLevelTest|strongBoxDeviceReportsTheStrongBoxClass"
  "software-backed|KeySecurityLevelTest|softwareBackedKeyIsReportedAsSoftware"
  "auth-bound|KeyBindingMatrixTest|authBindingAppliesWhenNoBackgroundUseExists"
  "locked-device|KeystoreFailureMatrixTest|lockedDeviceWaitsForUnlockInsteadOfRekeying"
  "key invalidation|KeystoreFailureMatrixTest|keyInvalidationFailsClosedWithoutResettingState"
  "StrongBoxUnavailable fallback|KeystoreFailureMatrixTest|strongBoxUnavailableWalksToTheNextConfiguration"
  "migration from state.bin|KeystoreFailureMatrixTest|legacyStateMigrationKeepsTheExistingKey"
)

if [[ ! -f "$DOC" ]]; then
  echo "error: missing ${DOC#"$ROOT"/}" >&2
  exit 1
fi
if ! grep -Fq "$BEGIN" "$DOC" || ! grep -Fq "$END" "$DOC"; then
  echo "error: ${DOC#"$ROOT"/} is missing the TEE failure-matrix markers" >&2
  exit 1
fi

BLOCK="$(mktemp "${TMPDIR:-/tmp}/syna-tee-matrix.XXXXXX")"
trap 'rm -f "$BLOCK"' EXIT
sed -n "/$BEGIN/,/$END/p" "$DOC" > "$BLOCK"

ROW_COUNT="$(grep -c '^| \*\*' "$BLOCK" || true)"
if [[ "$ROW_COUNT" -ne "${#ROWS[@]}" ]]; then
  echo "error: TEE matrix has $ROW_COUNT failure rows, expected ${#ROWS[@]}" >&2
  exit 1
fi

failed=0
for entry in "${ROWS[@]}"; do
  IFS='|' read -r class file test <<< "$entry"
  line="$(grep -F "| **${class}** |" "$BLOCK" || true)"
  if [[ -z "$line" ]]; then
    echo "error: TEE matrix lost the row for '$class'" >&2
    failed=1
    continue
  fi
  # The row must keep a detected-by, user-visible, not-protected, and coverage
  # column, not just the class label.
  if ! awk -F'|' 'NF >= 7 { found = 1 } END { exit(found ? 0 : 1) }' <<< "$line"; then
    echo "error: row '$class' no longer has all matrix columns" >&2
    failed=1
  fi
  if ! grep -Fq "$test" <<< "$line"; then
    echo "error: row '$class' no longer names its test reference '$test'" >&2
    failed=1
  fi
  if ! grep -Fq "JVM" <<< "$line"; then
    echo "error: row '$class' no longer records its JVM coverage" >&2
    failed=1
  fi
  source="$TEST_DIR/$file.kt"
  if [[ ! -f "$source" ]]; then
    echo "error: missing test file ${source#"$ROOT"/}" >&2
    failed=1
    continue
  fi
  if ! grep -Fq "fun ${test}(" "$source"; then
    echo "error: ${source#"$ROOT"/} no longer defines '$test'" >&2
    failed=1
  fi
done

if [[ "$failed" -ne 0 ]]; then
  exit 1
fi

echo "TEE failure-class matrix OK: ${#ROWS[@]} classes, each with a row and a JVM test reference"
