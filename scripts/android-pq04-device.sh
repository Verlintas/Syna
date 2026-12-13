#!/usr/bin/env bash
# PQ-04 device proof: the shipped client fetches a QR Syna ID's v2 bundle,
# verifies the dual-signed document/PQ prekeys, and initiates a suite-2 session
# that a host v2 peer accepts and decrypts.
#
# The host peer is scripts/pq04/pqxdh_peer.rs, compiled against this tree's
# core. It owns the relay, creates the invite, and verifies the app's SESSION_INIT
# and first ratchet message. The app runs on the API 30 emulator.
#
# Usage: scripts/android-pq04-device.sh [emulator-serial]
# Prerequisites: the debug app and androidTest APKs for this tree are installed
#                (`:app:installDebug :app:installDebugAndroidTest`).
# Exit: 0 when the probe prints PQXDH_ANDROID_SEND_OK and the peer prints
#       PQXDH_PEER_OK.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SERIAL="${1:-emulator-5556}"
export PATH="$HOME/.cargo/bin:$PATH"

BASE="$(mktemp -d "${TMPDIR:-/tmp}/syna-pq04-device.XXXXXX")"
RELAY_PID=""
PEER_PID=""
cleanup() {
  for pid in "$PEER_PID" "$RELAY_PID"; do
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
    fi
  done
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

json_field() {
  python3 - "$1" "$2" <<'PY'
import json, sys
print(json.load(open(sys.argv[1]))[sys.argv[2]])
PY
}

if ! adb devices | grep -q "^$SERIAL[[:space:]]*device"; then
  echo "emulator $SERIAL is not running" >&2
  exit 1
fi

(cd "$ROOT" && cargo build --locked -p syna-server >/dev/null)

PORT="$(free_port)"
RUN="$BASE/run"
mkdir -p "$RUN"
RELAY_LOG="$BASE/relay.log"
(
  cd "$RUN"
  SYNA_DB="$RUN/syna.db" SYNA_TLS=0 SYNA_BIND="127.0.0.1:$PORT" \
    "$ROOT/target/debug/syna-server" >"$RELAY_LOG" 2>&1
) &
RELAY_PID=$!

READY=0
for _ in $(seq 1 200); do
  if grep -q '^Setup code: ' "$RELAY_LOG" 2>/dev/null &&
    curl -fsS "http://127.0.0.1:$PORT/healthz" >/dev/null 2>&1; then
    READY=1
    break
  fi
  if ! kill -0 "$RELAY_PID" 2>/dev/null; then
    echo "relay exited early:" >&2
    sed 's/^/  /' "$RELAY_LOG" >&2
    exit 1
  fi
  sleep 0.1
done
if [ "$READY" -ne 1 ]; then
  echo "relay did not become ready:" >&2
  sed 's/^/  /' "$RELAY_LOG" >&2
  exit 1
fi
SETUP_CODE="$(sed -n 's/^Setup code: //p' "$RELAY_LOG" | head -1)"
SERVER_ID="$(sed -n 's/^Server ID: //p' "$RELAY_LOG" | head -1)"

# Build the host peer against this tree's core.
PEER_DIR="$BASE/peer"
mkdir -p "$PEER_DIR/src"
cp "$ROOT/scripts/pq04/pqxdh_peer.rs" "$PEER_DIR/src/main.rs"
cat >"$PEER_DIR/Cargo.toml" <<EOF
[package]
name = "pqxdh-peer"
version = "0.0.0"
edition = "2024"
publish = false

[dependencies]
syna-core = { path = "$ROOT/core" }
tokio = { version = "1", features = ["macros", "rt-multi-thread", "time"] }
reqwest = { version = "0.12", default-features = false, features = ["json"] }
serde_json = "1"
base64 = "0.22"
EOF
cargo build --manifest-path "$PEER_DIR/Cargo.toml" >/dev/null
PEER_BIN="$PEER_DIR/target/debug/pqxdh-peer"
READY_FILE="$BASE/ready.json"
GO_FILE="$BASE/go"
PEER_LOG="$BASE/peer.log"
"$PEER_BIN" "http://127.0.0.1:$PORT" "$SETUP_CODE" "$READY_FILE" "$GO_FILE" \
  >"$PEER_LOG" 2>&1 &
PEER_PID=$!

for _ in $(seq 1 600); do
  [ -f "$READY_FILE" ] && break
  if ! kill -0 "$PEER_PID" 2>/dev/null; then
    echo "host peer exited early:" >&2
    sed 's/^/  /' "$PEER_LOG" >&2
    exit 1
  fi
  sleep 0.1
done
if [ ! -f "$READY_FILE" ]; then
  echo "host peer did not become ready:" >&2
  sed 's/^/  /' "$PEER_LOG" >&2
  exit 1
fi
OWNER_ID="$(json_field "$READY_FILE" owner_id)"
INVITE_CODE="$(json_field "$READY_FILE" invite_code)"
INVITE_ID="$(json_field "$READY_FILE" invite_id)"
echo "host peer owner=$OWNER_ID relay=$SERVER_ID"

# A clean app state makes the probe deterministic and forces a fresh v2
# identity instead of reusing the identity from an earlier legacy probe.
adb -s "$SERIAL" shell pm clear com.syna.app.glass >/dev/null
adb -s "$SERIAL" logcat -c
OUTPUT="$BASE/instrument.log"
adb -s "$SERIAL" shell am instrument -w \
  -e class com.syna.app.data.Pq04PqxdhDeviceProbeInstrumentedTest \
  -e pq04ServerUrl "http://10.0.2.2:$PORT" \
  -e pq04InviteCode "$INVITE_CODE" \
  -e pq04InviteId "$INVITE_ID" \
  -e pq04OwnerId "$OWNER_ID" \
  -e pq04ServerId "$SERVER_ID" \
  com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUTPUT"
adb -s "$SERIAL" logcat -d -s Pq04PqxdhProbe:I | tee -a "$OUTPUT"
grep -q 'PQXDH_ANDROID_SEND_OK' "$OUTPUT"
grep -q 'OK (1 test)' "$OUTPUT"

touch "$GO_FILE"
if ! wait "$PEER_PID"; then
  PEER_PID=""
  echo "host peer failed:" >&2
  cat "$PEER_LOG" >&2
  exit 1
fi
PEER_PID=""
cat "$PEER_LOG"
grep -q 'PQXDH_PEER_OK' "$PEER_LOG"
echo "PQ-04 device proof passed"
