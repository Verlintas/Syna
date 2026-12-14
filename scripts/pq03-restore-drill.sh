#!/usr/bin/env bash
# PQ-03 restore drill: a v2 identity/prekey bundle survives an encrypted backup
# and restore, and the restored relay serves it as a valid v2 bundle.
#
# This is the single-machine "stored bytes live" check left by the rollback
# drill. It does not claim a binary rollback on a newer schema (see
# docs/server.md); it proves the v2 storage survives the supported restore path.
#
# Usage: scripts/pq03-restore-drill.sh
# Exit: 0 when the restored relay serves the same v2 bundle.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export PATH="$HOME/.cargo/bin:$PATH"

BASE="$(mktemp -d "${TMPDIR:-/tmp}/syna-pq03-restore.XXXXXX")"
LIVE="$BASE/live"
RESTORED="$BASE/restored"
BACKUPS="$BASE/backups"
PASS="$BASE/passphrase"
mkdir -p "$LIVE" "$RESTORED" "$BACKUPS"
chmod 700 "$BASE" "$LIVE" "$RESTORED" "$BACKUPS"
printf '%s\n' "pq03-restore-$(date +%s)-$RANDOM" >"$PASS"
chmod 600 "$PASS"

PIDS=()
cleanup() {
  for pid in "${PIDS[@]:-}"; do
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
    fi
  done
  rm -rf "$BASE"
}
trap cleanup EXIT INT TERM

free_port() {
  python3 - <<'PY'
import socket
s = socket.socket()
s.bind(("127.0.0.1", 0))
print(s.getsockname()[1])
s.close()
PY
}

wait_health() {
  local port="$1" log="$2" pid="$3"
  for _ in $(seq 1 200); do
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "relay exited:" >&2
      sed 's/^/  /' "$log" >&2
      exit 1
    fi
    if curl -fsS "http://127.0.0.1:$port/healthz" >/dev/null 2>&1; then
      return 0
    fi
    sleep 0.1
  done
  echo "relay did not answer /healthz" >&2
  exit 1
}

build_helpers() {
  local dir="$BASE/tools"
  mkdir -p "$dir/src/bin"
  cp "$ROOT/scripts/pq04/pqxdh_peer_profile.rs" "$dir/src/main.rs"
  cp "$ROOT/scripts/pq03/verify_bundle.rs" "$dir/src/bin/verify.rs"
  cat >"$dir/Cargo.toml" <<EOF
[package]
name = "pq03-tools"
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
  cargo build --manifest-path "$dir/Cargo.toml" >/dev/null
  echo "$dir"
}

(cd "$ROOT" && cargo build --locked -p syna-server >/dev/null)
BIN="$ROOT/target/debug/syna-server"
TOOLS="$(build_helpers)"

# 1. Live relay with a real v2 owner and bundle.
PORT="$(free_port)"
(
  cd "$LIVE"
  SYNA_DB="$LIVE/syna.db" SYNA_TLS=0 SYNA_BIND="127.0.0.1:$PORT" "$BIN" \
    >"$BASE/live.log" 2>&1
) &
LIVE_PID=$!
PIDS+=("$LIVE_PID")
wait_health "$PORT" "$BASE/live.log" "$LIVE_PID"
SETUP_CODE="$(sed -n 's/^Setup code: //p' "$BASE/live.log" | head -1)"
SERVER_ID="$(sed -n 's/^Server ID: //p' "$BASE/live.log" | head -1)"
"$TOOLS/target/debug/pq03-tools" "http://127.0.0.1:$PORT" "$SETUP_CODE" \
  "$BASE/ready.json" "$BASE/update" "$BASE/updated" >"$BASE/peer.log" 2>&1 &
PEER_PID=$!
PIDS+=("$PEER_PID")
for _ in $(seq 1 600); do
  [ -f "$BASE/ready.json" ] && break
  sleep 0.1
done
[ -f "$BASE/ready.json" ] || { sed 's/^/  /' "$BASE/peer.log" >&2; exit 1; }
OWNER="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["owner_id"])' "$BASE/ready.json")"
TOKEN="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["token"])' "$BASE/ready.json")"
kill "$PEER_PID" 2>/dev/null || true
wait "$PEER_PID" 2>/dev/null || true
kill "$LIVE_PID"
wait "$LIVE_PID" 2>/dev/null || true
echo "live v2 owner=$OWNER server=$SERVER_ID"

# 2. Encrypted backup and restore.
SYNA_DATA_ROOT="$LIVE" SYNA_TLS=0 SYNA_BACKUP_DIR="$BACKUPS" \
  SYNA_BACKUP_PASSPHRASE_FILE="$PASS" "$BIN" >"$BASE/backup.log" 2>&1
[ -f "$BACKUPS/backup.syna-backup" ] || { echo "no archive" >&2; exit 1; }
SYNA_BACKUP_PASSPHRASE_FILE="$PASS" \
  "$BIN" --restore --from "$BACKUPS/backup.syna-backup" --dir "$RESTORED" \
  >"$BASE/restore.log" 2>&1
grep -q "Server ID: $SERVER_ID" "$BASE/restore.log"

# 3. Boot the restored relay and fetch the v2 bundle.
RPORT="$(free_port)"
(
  cd "$RESTORED"
  SYNA_DB="$RESTORED/syna.db" SYNA_TLS=0 SYNA_BIND="127.0.0.1:$RPORT" "$BIN" \
    >"$BASE/restored.log" 2>&1
) &
RESTORED_PID=$!
PIDS+=("$RESTORED_PID")
wait_health "$RPORT" "$BASE/restored.log" "$RESTORED_PID"
"$TOOLS/target/debug/verify" "http://127.0.0.1:$RPORT" "$OWNER" "$TOKEN" | tee "$BASE/verify.log"
grep -q 'PQ03_BUNDLE_OK version=2' "$BASE/verify.log"
echo "PQ-03 restore drill passed"
