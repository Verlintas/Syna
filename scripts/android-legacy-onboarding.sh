#!/usr/bin/env bash
# TST-03 device probe: the current APK onboards against a real legacy relay.
#
# Builds the relay binary from a release tag (default v0.1.1), starts it with
# TLS on the host loopback, then runs the opt-in instrumented probe on the
# emulator. The probe uses the app's own SynaRepository path (pin, admission,
# auth, identity binding) rather than a standalone HTTP client.
#
# The legacy Rust harness already covers tagged core <-> tagged/current relay.
# This closes the client half of the TST-03 manual gap on an emulator.
#
# Usage: scripts/android-legacy-onboarding.sh [emulator-serial] [tag]
# Exit: 0 when the probe prints LEGACY_ONBOARD and the runner reports OK.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SERIAL="${1:-emulator-5556}"
TAG="${2:-v0.1.1}"
export PATH="$HOME/.cargo/bin:$PATH"

BASE="$(mktemp -d "${TMPDIR:-/tmp}/syna-legacy-android.XXXXXX")"
RELAY_PID=""
TREE=""
cleanup() {
  if [ -n "$RELAY_PID" ] && kill -0 "$RELAY_PID" 2>/dev/null; then
    kill "$RELAY_PID" 2>/dev/null || true
    wait "$RELAY_PID" 2>/dev/null || true
  fi
  if [ -n "$TREE" ]; then
    git -C "$ROOT" worktree remove --force "$TREE" >/dev/null 2>&1 || true
  fi
  rm -rf "$BASE"
}
trap cleanup EXIT

free_port() {
  python3 - <<'PY'
import socket
s = socket.socket()
s.bind(("127.0.0.1", 0))
print(s.getsockname()[1])
s.close()
PY
}

if ! adb devices | grep -q "^$SERIAL[[:space:]]*device"; then
  echo "emulator $SERIAL is not running" >&2
  exit 1
fi

TREE="$BASE/$TAG"
git -C "$ROOT" worktree add --detach -q "$TREE" "$TAG"
(cd "$TREE" && cargo build --locked --release -p syna-server >/dev/null)

PORT="$(free_port)"
RUN="$BASE/run"
mkdir -p "$RUN"
LOG="$BASE/relay.log"
(
  cd "$RUN"
  SYNA_DB="$RUN/syna.db" SYNA_TLS=1 SYNA_TLS_DIR="$RUN/tls" \
    SYNA_BIND="127.0.0.1:$PORT" "$TREE/target/release/syna-server" >"$LOG" 2>&1
) &
RELAY_PID=$!

READY=0
for _ in $(seq 1 200); do
  if grep -q '^Setup code: ' "$LOG" 2>/dev/null &&
    curl -fkS "https://127.0.0.1:$PORT/healthz" >/dev/null 2>&1; then
    READY=1
    break
  fi
  if ! kill -0 "$RELAY_PID" 2>/dev/null; then
    echo "legacy relay exited early:" >&2
    sed 's/^/  /' "$LOG" >&2
    exit 1
  fi
  sleep 0.1
done
if [ "$READY" -ne 1 ]; then
  echo "legacy relay did not become ready:" >&2
  sed 's/^/  /' "$LOG" >&2
  exit 1
fi

CODE="$(sed -n 's/^Setup code: //p' "$LOG" | head -1)"
SERVER_ID="$(sed -n 's/^Server ID: //p' "$LOG" | head -1)"
PIN="$(sed -n 's/^TLS fingerprint: //p' "$LOG" | head -1)"
echo "legacy relay $TAG on 127.0.0.1:$PORT server=$SERVER_ID pin=$PIN"

OUTPUT="$BASE/instrument.log"
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am instrument -w \
  -e class com.syna.app.data.LegacyRelayOnboardingInstrumentedTest \
  -e legacyServerUrl "https://10.0.2.2:$PORT" \
  -e legacySetupCode "$CODE" \
  -e legacyServerId "$SERVER_ID" \
  -e legacyPin "$PIN" \
  com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUTPUT"
adb -s "$SERIAL" logcat -d -s LegacyRelayProbe:I | tee -a "$OUTPUT"

grep -q 'LEGACY_ONBOARD' "$OUTPUT"
grep -q 'OK (1 test)' "$OUTPUT"
echo "legacy Android onboarding passed"
