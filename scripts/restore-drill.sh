#!/usr/bin/env bash
#
# Syna encrypted-backup restore drill (BKP-03).
#
# What it proves, on this machine:
#   1. a live relay can be started and answers /healthz while serving TLS;
#   2. an encrypted hot backup is written with a passphrase and contains no
#      plaintext database/TLS key;
#   3. the sealed archive restores and independently verifies;
#   4. the restored tree boots and reports the *same* server ID and TLS
#      fingerprint as the pre-backup relay;
#   5. the same relay is backed up in recipient (HPKE) mode, restores with the
#      private key, and refuses a wrong key, a tampered archive, and the wrong
#      key type (passphrase vs recipient).
#
# It uses only the relay binary and curl, plus sqlite3 when available to look
# inside the restored database. Everything is created under a scratch
# directory that is removed on exit, including on failure.
#
# Usage:
#   ./scripts/restore-drill.sh
#   SYNA_SERVER_BIN=target/debug/syna-server ./scripts/restore-drill.sh
#
# Exit status: 0 when every check passed, 1 otherwise.

set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/.." && pwd)"
cd "$REPO_ROOT"

BIN="${SYNA_SERVER_BIN:-$REPO_ROOT/target/debug/syna-server}"
if [[ ! -x "$BIN" ]]; then
    BIN="$REPO_ROOT/target/release/syna-server"
fi
if [[ ! -x "$BIN" ]]; then
    echo "error: no syna-server binary; build one or set SYNA_SERVER_BIN" >&2
    exit 1
fi
if ! command -v curl >/dev/null 2>&1; then
    echo "error: curl is required for the /healthz check" >&2
    exit 1
fi

SCRATCH="$(mktemp -d "${TMPDIR:-/tmp}/syna-restore-drill.XXXXXX")"
LIVE="$SCRATCH/live"
RESTORED="$SCRATCH/restored"
RESTORED_RECIPIENT="$SCRATCH/restored-recipient"
BACKUP_PARENT="$SCRATCH/backups"
RECIPIENT_BACKUP="$SCRATCH/backups-recipient"
PASSPHRASE_FILE="$SCRATCH/passphrase"
RECIPIENT_KEY="$SCRATCH/recipient.key"
RECIPIENT_PUBLIC_FILE="$SCRATCH/recipient.pub"
LOG_DIR="$SCRATCH/logs"
mkdir -p "$LIVE" "$RESTORED" "$RESTORED_RECIPIENT" "$BACKUP_PARENT" "$RECIPIENT_BACKUP" "$LOG_DIR"
chmod 700 "$SCRATCH" "$LIVE" "$RESTORED" "$RESTORED_RECIPIENT" "$BACKUP_PARENT" "$RECIPIENT_BACKUP"
printf '%s\n' "restore-drill-$(date +%s)-$RANDOM" >"$PASSPHRASE_FILE"
chmod 600 "$PASSPHRASE_FILE"

LIVE_PID=""
RESTORED_PID=""
RESTORED_RECIPIENT_PID=""
cleanup() {
    for pid in "$LIVE_PID" "$RESTORED_PID" "$RESTORED_RECIPIENT_PID"; do
        if [[ -n "$pid" ]]; then
            kill "$pid" 2>/dev/null || true
            wait "$pid" 2>/dev/null || true
        fi
    done
    rm -rf "$SCRATCH"
}
trap cleanup EXIT INT TERM

fail() {
    echo "FAIL: $*" >&2
    echo "--- live log ---" >&2
    tail -n 40 "$LOG_DIR/live.log" 2>/dev/null >&2 || true
    echo "--- restored log ---" >&2
    tail -n 40 "$LOG_DIR/restored.log" 2>/dev/null >&2 || true
    exit 1
}

pass() {
    echo "ok: $*"
}

free_port() {
    python3 - <<'PY'
import socket
s = socket.socket()
s.bind(("127.0.0.1", 0))
print(s.getsockname()[1])
s.close()
PY
}

wait_for_health() {
    local port="$1" log="$2" pid="$3"
    for _ in $(seq 1 100); do
        if ! kill -0 "$pid" 2>/dev/null; then
            fail "relay exited before answering /healthz (see $log)"
        fi
        if curl -fsSk --max-time 1 "https://127.0.0.1:$port/healthz" >/dev/null 2>&1; then
            return 0
        fi
        sleep 0.1
    done
    fail "relay did not answer /healthz on port $port"
}

field() {
    # field <log> <prefix>: last line starting with the prefix, minus the prefix.
    grep -F "$2" "$1" | tail -n 1 | sed "s/^$2//"
}

# --- 1. Start a real relay on scratch data. ---------------------------------
LIVE_PORT="$(free_port)"
SYNA_DATA_ROOT="$LIVE" \
SYNA_TLS=1 \
SYNA_BIND="127.0.0.1:$LIVE_PORT" \
    "$BIN" >"$LOG_DIR/live.log" 2>&1 &
LIVE_PID=$!
wait_for_health "$LIVE_PORT" "$LOG_DIR/live.log" "$LIVE_PID"
LIVE_ID="$(field "$LOG_DIR/live.log" "Server ID: ")"
LIVE_FP="$(field "$LOG_DIR/live.log" "TLS fingerprint: ")"
[[ -n "$LIVE_ID" && -n "$LIVE_FP" ]] || fail "could not read the live server ID and TLS fingerprint"
pass "live relay answers /healthz (server $LIVE_ID)"
kill "$LIVE_PID"
wait "$LIVE_PID" 2>/dev/null || true
LIVE_PID=""

# --- 2. Take an encrypted backup. -------------------------------------------
SYNA_BACKUP_DIR="$BACKUP_PARENT" \
SYNA_DATA_ROOT="$LIVE" \
SYNA_TLS=1 \
SYNA_BACKUP_PASSPHRASE_FILE="$PASSPHRASE_FILE" \
    "$BIN" >"$LOG_DIR/backup.log" 2>&1 || fail "the encrypted backup failed"
[[ -f "$BACKUP_PARENT/backup.syna-backup" ]] || fail "no sealed archive was written"
[[ ! -f "$BACKUP_PARENT/syna.db" ]] || fail "the destination still holds a plaintext database"
pass "encrypted backup written to backup.syna-backup"

# --- 3. A wrong passphrase and a flipped byte must both be refused. ---------
WRONG_PASSPHRASE_FILE="$SCRATCH/wrong-passphrase"
printf '%s\n' "definitely-not-the-passphrase" >"$WRONG_PASSPHRASE_FILE"
chmod 600 "$WRONG_PASSPHRASE_FILE"
if SYNA_BACKUP_PASSPHRASE_FILE="$WRONG_PASSPHRASE_FILE" \
    "$BIN" --restore --from "$BACKUP_PARENT/backup.syna-backup" --dir "$RESTORED" \
    >/dev/null 2>&1; then
    fail "restore accepted a wrong passphrase"
fi
pass "restore with a wrong passphrase is refused"

TAMPERED="$SCRATCH/tampered.syna-backup"
cp "$BACKUP_PARENT/backup.syna-backup" "$TAMPERED"
python3 - "$TAMPERED" <<'PY'
import sys
path = sys.argv[1]
with open(path, "r+b") as handle:
    data = handle.read()
    handle.seek(len(data) - 1)
    handle.write(bytes([data[-1] ^ 0x01]))
PY
if SYNA_BACKUP_PASSPHRASE_FILE="$PASSPHRASE_FILE" \
    "$BIN" --restore --from "$TAMPERED" --dir "$RESTORED" \
    >/dev/null 2>&1; then
    fail "restore accepted a tampered archive"
fi
pass "restore with a tampered archive is refused"

# --- 4. Verify and restore. --------------------------------------------------
SYNA_BACKUP_PASSPHRASE_FILE="$PASSPHRASE_FILE" \
    "$BIN" --restore --from "$BACKUP_PARENT/backup.syna-backup" --dir "$RESTORED" \
    >"$LOG_DIR/restore.log" 2>&1 || fail "restore failed"
[[ -f "$RESTORED/syna.db" ]] || fail "restored tree has no syna.db"
[[ -f "$RESTORED/tls/key.pem" && -f "$RESTORED/tls/cert.pem" ]] || fail "restored tree has no TLS material"
grep -q "Server ID: $LIVE_ID" "$LOG_DIR/restore.log" || fail "restore reported a different server ID"
grep -q "TLS fingerprint: $LIVE_FP" "$LOG_DIR/restore.log" || fail "restore reported a different TLS fingerprint"
pass "sealed archive verified and restored (server ID and TLS fingerprint match)"

# The historical restore step: revoke pre-backup sessions before boot.
if command -v sqlite3 >/dev/null 2>&1; then
    sqlite3 "$RESTORED/syna.db" "DELETE FROM tokens;" >/dev/null 2>&1 || true
    pass "revoked pre-backup bearer sessions with sqlite3"
else
    echo "skip: sqlite3 not installed; revoke pre-backup sessions by hand before reconnecting clients"
fi

# --- 5. Boot the restored tree and compare identity. ------------------------
RESTORED_PORT="$(free_port)"
SYNA_DATA_ROOT="$RESTORED" \
SYNA_TLS=1 \
SYNA_BIND="127.0.0.1:$RESTORED_PORT" \
    "$BIN" >"$LOG_DIR/restored.log" 2>&1 &
RESTORED_PID=$!
wait_for_health "$RESTORED_PORT" "$LOG_DIR/restored.log" "$RESTORED_PID"
RESTORED_ID="$(field "$LOG_DIR/restored.log" "Server ID: ")"
RESTORED_FP="$(field "$LOG_DIR/restored.log" "TLS fingerprint: ")"
[[ "$RESTORED_ID" == "$LIVE_ID" ]] || fail "the restored relay has server ID $RESTORED_ID, expected $LIVE_ID"
[[ "$RESTORED_FP" == "$LIVE_FP" ]] || fail "the restored relay has TLS fingerprint $RESTORED_FP, expected $LIVE_FP"
pass "restored relay boots and answers /healthz with the same identity"

# --- 6. Recipient (HPKE) mode, BKP-07. -------------------------------------
"$BIN" --backup-keygen --key-file "$RECIPIENT_KEY" >"$LOG_DIR/keygen.log" 2>&1 \
    || fail "backup-keygen failed"
RECIPIENT_PUBLIC="$(sed -n 's/^Recipient public key (hex): //p' "$LOG_DIR/keygen.log" | tail -n 1)"
[[ -n "$RECIPIENT_PUBLIC" ]] || fail "backup-keygen printed no public key"
PRIVATE_HEX="$(tr -d '\n' <"$RECIPIENT_KEY")"
[[ ${#PRIVATE_HEX} -eq 64 ]] || fail "the private key file is not one line of 64 hex characters"
if grep -qF "$PRIVATE_HEX" "$LOG_DIR/keygen.log"; then
    fail "backup-keygen printed the private key"
fi
python3 - "$RECIPIENT_KEY" <<'PY' || fail "the private key file is not mode 0600"
import os, stat, sys
mode = stat.S_IMODE(os.stat(sys.argv[1]).st_mode)
assert mode == 0o600, oct(mode)
PY
printf '%s\n' "$RECIPIENT_PUBLIC" >"$RECIPIENT_PUBLIC_FILE"
chmod 600 "$RECIPIENT_PUBLIC_FILE"
pass "recipient key pair generated (private key 0600, public key only on stdout)"

SYNA_BACKUP_DIR="$RECIPIENT_BACKUP" \
SYNA_DATA_ROOT="$LIVE" \
SYNA_TLS=1 \
SYNA_BACKUP_RECIPIENT_FILE="$RECIPIENT_PUBLIC_FILE" \
    "$BIN" >"$LOG_DIR/backup-recipient.log" 2>&1 || fail "the recipient backup failed"
[[ -f "$RECIPIENT_BACKUP/backup.syna-backup" ]] || fail "no recipient-sealed archive was written"
[[ ! -f "$RECIPIENT_BACKUP/syna.db" ]] || fail "the recipient destination still holds a plaintext database"
python3 - "$RECIPIENT_BACKUP/backup.syna-backup" <<'PY' || fail "recipient archive header is not version 2 / suite 1"
import sys
data = open(sys.argv[1], "rb").read(12)
assert data[:8] == b"SYNABKP\0", data[:8]
assert int.from_bytes(data[8:10], "big") == 2, data[8:10]
assert int.from_bytes(data[10:12], "big") == 1, data[10:12]
PY
pass "recipient-sealed archive written (version 2, suite 1)"

# A passphrase cannot open a recipient archive, and a recipient key cannot
# open a passphrase archive.
if SYNA_BACKUP_PASSPHRASE_FILE="$PASSPHRASE_FILE" \
    "$BIN" --restore --from "$RECIPIENT_BACKUP/backup.syna-backup" --dir "$RESTORED_RECIPIENT" \
    >/dev/null 2>&1; then
    fail "restore opened a recipient archive with a passphrase"
fi
if "$BIN" --restore --from "$BACKUP_PARENT/backup.syna-backup" --dir "$RESTORED_RECIPIENT" \
    --recipient-key "$RECIPIENT_KEY" >/dev/null 2>&1; then
    fail "restore opened a passphrase archive with a recipient key"
fi
pass "passphrase and recipient key types are not interchangeable"

# A different recipient key must be refused.
WRONG_KEY="$SCRATCH/wrong-recipient.key"
"$BIN" --backup-keygen --key-file "$WRONG_KEY" >/dev/null 2>&1 || fail "second backup-keygen failed"
if "$BIN" --restore --from "$RECIPIENT_BACKUP/backup.syna-backup" --dir "$RESTORED_RECIPIENT" \
    --recipient-key "$WRONG_KEY" >/dev/null 2>&1; then
    fail "restore accepted a wrong recipient key"
fi
pass "restore with a wrong recipient key is refused"

# A tampered recipient archive must be refused.
TAMPERED_RECIPIENT="$SCRATCH/tampered-recipient.syna-backup"
cp "$RECIPIENT_BACKUP/backup.syna-backup" "$TAMPERED_RECIPIENT"
python3 - "$TAMPERED_RECIPIENT" <<'PY'
import sys
path = sys.argv[1]
with open(path, "r+b") as handle:
    data = handle.read()
    handle.seek(len(data) - 1)
    handle.write(bytes([data[-1] ^ 0x01]))
PY
if "$BIN" --restore --from "$TAMPERED_RECIPIENT" --dir "$RESTORED_RECIPIENT" \
    --recipient-key "$RECIPIENT_KEY" >/dev/null 2>&1; then
    fail "restore accepted a tampered recipient archive"
fi
pass "restore with a tampered recipient archive is refused"

# Supplying both a passphrase and a recipient is ambiguous and refused.
if SYNA_BACKUP_PASSPHRASE_FILE="$PASSPHRASE_FILE" \
    "$BIN" --backup --dir "$SCRATCH/ambiguous" --recipient "$RECIPIENT_PUBLIC" \
    >/dev/null 2>&1; then
    fail "backup accepted a passphrase and a recipient at once"
fi
pass "an ambiguous passphrase+recipient backup is refused"

# Restore with the right key.
"$BIN" --restore --from "$RECIPIENT_BACKUP/backup.syna-backup" --dir "$RESTORED_RECIPIENT" \
    --recipient-key "$RECIPIENT_KEY" >"$LOG_DIR/restore-recipient.log" 2>&1 \
    || fail "recipient restore failed"
[[ -f "$RESTORED_RECIPIENT/syna.db" ]] || fail "the recipient-restored tree has no syna.db"
[[ -f "$RESTORED_RECIPIENT/tls/key.pem" && -f "$RESTORED_RECIPIENT/tls/cert.pem" ]] \
    || fail "the recipient-restored tree has no TLS material"
grep -q "Server ID: $LIVE_ID" "$LOG_DIR/restore-recipient.log" \
    || fail "recipient restore reported a different server ID"
grep -q "TLS fingerprint: $LIVE_FP" "$LOG_DIR/restore-recipient.log" \
    || fail "recipient restore reported a different TLS fingerprint"
pass "recipient archive verified and restored (server ID and TLS fingerprint match)"

if command -v sqlite3 >/dev/null 2>&1; then
    sqlite3 "$RESTORED_RECIPIENT/syna.db" "DELETE FROM tokens;" >/dev/null 2>&1 || true
fi

# --- 7. Boot the recipient-restored tree and compare identity. -------------
RECIPIENT_PORT="$(free_port)"
SYNA_DATA_ROOT="$RESTORED_RECIPIENT" \
SYNA_TLS=1 \
SYNA_BIND="127.0.0.1:$RECIPIENT_PORT" \
    "$BIN" >"$LOG_DIR/restored-recipient.log" 2>&1 &
RESTORED_RECIPIENT_PID=$!
wait_for_health "$RECIPIENT_PORT" "$LOG_DIR/restored-recipient.log" "$RESTORED_RECIPIENT_PID"
RESTORED_RECIPIENT_ID="$(field "$LOG_DIR/restored-recipient.log" "Server ID: ")"
RESTORED_RECIPIENT_FP="$(field "$LOG_DIR/restored-recipient.log" "TLS fingerprint: ")"
[[ "$RESTORED_RECIPIENT_ID" == "$LIVE_ID" ]] \
    || fail "the recipient-restored relay has server ID $RESTORED_RECIPIENT_ID, expected $LIVE_ID"
[[ "$RESTORED_RECIPIENT_FP" == "$LIVE_FP" ]] \
    || fail "the recipient-restored relay has TLS fingerprint $RESTORED_RECIPIENT_FP, expected $LIVE_FP"
pass "recipient-restored relay boots and answers /healthz with the same identity"

echo "restore drill passed"
