#!/usr/bin/env bash
# PRO-06 device proof: pin a contact, accept a profile update, and block a
# DH-key rotation until the user verifies the new safety number.
#
# The host peer is scripts/pq04/pqxdh_peer_profile.rs. It owns the relay, invites
# the app, and updates its identity document on command. The app runs on the API
# 30 emulator with the debug APK.
#
# Usage: scripts/android-pro06-device.sh [emulator-serial]
# Prerequisites: the debug app and androidTest APKs for this tree are installed.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SERIAL="${1:-emulator-5556}"
export PATH="$HOME/.cargo/bin:$PATH"

BASE="$(mktemp -d "${TMPDIR:-/tmp}/syna-pro06-device.XXXXXX")"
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

run_phase() {
  local method="$1" marker="$2"
  local output="$BASE/$method.log"
  adb -s "$SERIAL" logcat -c
  adb -s "$SERIAL" shell am instrument -w \
    -e class "com.syna.app.data.Pro06IdentityPinInstrumentedTest#$method" \
    -e pro06ServerUrl "http://10.0.2.2:$PORT" \
    -e pro06InviteCode "$INVITE_CODE" \
    -e pro06InviteId "$INVITE_ID" \
    -e pro06OwnerId "$OWNER_ID" \
    -e pro06ServerId "$SERVER_ID" \
    com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner | tee "$output"
  adb -s "$SERIAL" logcat -d -s Pro06IdentityPin:I | tee -a "$output"
  grep -q 'OK (1 test)' "$output"
  grep -q "$marker" "$output"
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

PEER_DIR="$BASE/peer"
mkdir -p "$PEER_DIR/src"
cp "$ROOT/scripts/pq04/pqxdh_peer_profile.rs" "$PEER_DIR/src/main.rs"
cat >"$PEER_DIR/Cargo.toml" <<EOF
[package]
name = "pqxdh-peer-profile"
version = "0.0.0"
edition = "2024"
publish = false

[dependencies]
syna-core = { path = "$ROOT/core" }
tokio = { version = "1", features = ["macros", "rt-multi-thread"] }
reqwest = { version = "0.12", default-features = false, features = ["json"] }
serde_json = "1"
base64 = "0.22"
EOF
cargo build --manifest-path "$PEER_DIR/Cargo.toml" >/dev/null

READY_FILE="$BASE/ready.json"
UPDATE_FILE="$BASE/update"
UPDATED_FILE="$BASE/updated"
PEER_LOG="$BASE/peer.log"
"$PEER_DIR/target/debug/pqxdh-peer-profile" \
  "http://127.0.0.1:$PORT" "$SETUP_CODE" "$READY_FILE" "$UPDATE_FILE" "$UPDATED_FILE" \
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

adb -s "$SERIAL" shell pm clear com.syna.app.glass >/dev/null
run_phase addContactAndPin PIN_ADD_OK

echo profile >"$UPDATE_FILE"
for _ in $(seq 1 600); do
  [ -f "$UPDATED_FILE" ] && break
  sleep 0.1
done
cat "$UPDATED_FILE"
rm -f "$UPDATED_FILE"
run_phase refreshProfileUpdate PIN_PROFILE_OK

echo rotate >"$UPDATE_FILE"
for _ in $(seq 1 600); do
  [ -f "$UPDATED_FILE" ] && break
  sleep 0.1
done
cat "$UPDATED_FILE"
rm -f "$UPDATED_FILE"
run_phase refreshIdentityChangeBlocksAndVerify PIN_BLOCK_OK

echo exit >"$UPDATE_FILE"
wait "$PEER_PID" || true
PEER_PID=""
echo "PRO-06 device proof passed"
