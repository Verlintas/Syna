#!/usr/bin/env bash
# Legacy-binary interop check (TST-03).
#
# Builds the relay binaries from the v0.1.0 and v0.1.1 tags, builds the current
# relay, and compiles one harness against each core. It then runs the v1 flow
# (setup, auth, invite, bundles, SESSION_INIT, ratchet, ack, reply, mailbox
# isolation) in both directions:
#
#   legacy client (v0.1.x core) -> current relay
#   current client (this tree)  -> v0.1.x relay
#
# The harness is a real executable compiled against the tagged core; the relay
# is the real tagged server binary. This is the automated part of the manual
# gap in docs/security/interop-matrix.md. It does not drive the old APK UI.
#
# Usage: scripts/legacy-interop.sh [--keep]
# Env: SYNA_INTEROP_PROFILE=release|debug (default release)
# Exit: 0 when every direction prints LEGACY_INTEROP_OK.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KEEP=0
if [ "${1:-}" = "--keep" ]; then KEEP=1; fi

TOOLCHAIN_BIN="$HOME/.cargo/bin"
export PATH="$TOOLCHAIN_BIN:$PATH"

# Release by default; CI sets SYNA_INTEROP_PROFILE=debug to keep the job short.
PROFILE="${SYNA_INTEROP_PROFILE:-release}"
if [ "$PROFILE" = "release" ]; then
  BUILD_ARG=--release
  PROFILE_DIR=release
else
  BUILD_ARG=
  PROFILE_DIR=debug
fi

BASE="$(mktemp -d "${TMPDIR:-/tmp}/syna-legacy-interop.XXXXXX")"
PIDS=()
TREES=""

cleanup() {
  for dir in $TREES; do
    git -C "$ROOT" worktree remove --force "$dir" >/dev/null 2>&1 || true
  done
  for pid in "${PIDS[@]:-}"; do
    if [ -n "${pid:-}" ] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
    fi
  done
  if [ "$KEEP" -eq 1 ]; then
    echo "kept: $BASE"
  else
    rm -rf "$BASE"
  fi
}
trap cleanup EXIT

note() { printf '\n== %s ==\n' "$*"; }

free_port() {
  python3 - <<'PY'
import socket
s = socket.socket()
s.bind(("127.0.0.1", 0))
print(s.getsockname()[1])
s.close()
PY
}

tag_worktree() {
  local tag="$1" dir="$BASE/$1"
  if [ ! -d "$dir" ]; then
    git -C "$ROOT" worktree add --detach -q "$dir" "$tag"
  fi
  printf '%s' "$dir"
}

build_harness() {
  local name="$1" core="$2" features="$3" dir="$BASE/harness-$1"
  mkdir -p "$dir/src"
  cp "$ROOT/scripts/legacy/interop_harness.rs" "$dir/src/main.rs"
  cat >"$dir/Cargo.toml" <<EOF
[package]
name = "legacy-interop-harness"
version = "0.0.0"
edition = "2024"
publish = false

[dependencies]
syna-core = { path = "$core" }
tokio = { version = "1", features = ["macros", "rt-multi-thread"] }
reqwest = { version = "0.12", default-features = false, features = ["json"] }
serde_json = "1"
base64 = "0.22"

[features]
current-core = []
EOF
  if [ -n "$features" ]; then
    cargo build --manifest-path "$dir/Cargo.toml" $BUILD_ARG --features "$features"
  else
    cargo build --manifest-path "$dir/Cargo.toml" $BUILD_ARG
  fi
  printf '%s' "$dir/target/$PROFILE_DIR/legacy-interop-harness"
}

run_direction() {
  local label="$1" relay_bin="$2" harness_bin="$3"
  local port db cwd log
  port="$(free_port)"
  db="$BASE/db-$port.db"
  cwd="$BASE/run-$port"
  log="$BASE/relay-$port.log"
  mkdir -p "$cwd"

  note "$label"
  (
    cd "$cwd"
    SYNA_DB="$db" SYNA_BIND="127.0.0.1:$port" SYNA_TLS=0 \
      SYNA_REQUIRE_V2_ENVELOPES=0 "$relay_bin" >"$log" 2>&1
  ) &
  local pid=$!
  PIDS+=("$pid")

  local ready=0
  for _ in $(seq 1 100); do
    if grep -q '^Setup code: ' "$log" 2>/dev/null &&
      curl -fsS "http://127.0.0.1:$port/healthz" >/dev/null 2>&1; then
      ready=1
      break
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "relay exited early; log:"
      sed 's/^/  /' "$log"
      return 1
    fi
    sleep 0.1
  done
  if [ "$ready" -ne 1 ]; then
    echo "relay did not become ready; log:"
    sed 's/^/  /' "$log"
    return 1
  fi

  local code
  code="$(sed -n 's/^Setup code: //p' "$log" | head -1)"
  "$harness_bin" "http://127.0.0.1:$port" "$code"

  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
}

run_v2_only_reject() {
  local port db cwd log code output
  port="$(free_port)"
  db="$BASE/db-v2only-$port.db"
  cwd="$BASE/run-v2only-$port"
  log="$BASE/relay-v2only-$port.log"
  mkdir -p "$cwd"
  note "legacy client -> current relay default (v2-only): expect 426"
  (
    cd "$cwd"
    SYNA_DB="$db" SYNA_BIND="127.0.0.1:$port" SYNA_TLS=0 \
      "$NEW_RELAY" >"$log" 2>&1
  ) &
  local pid=$!
  PIDS+=("$pid")
  for _ in $(seq 1 100); do
    if grep -q '^Setup code: ' "$log" 2>/dev/null &&
      curl -fsS "http://127.0.0.1:$port/healthz" >/dev/null 2>&1; then
      break
    fi
    sleep 0.1
  done
  code="$(sed -n 's/^Setup code: //p' "$log" | head -1)"
  if output="$("$LEGACY_HARNESS" "http://127.0.0.1:$port" "$code" 2>&1)"; then
    echo "legacy v1 client unexpectedly succeeded against default v2-only relay" >&2
    return 1
  fi
  echo "$output" | grep -q 'v2_required' || {
    echo "default v2-only refusal did not return v2_required:" >&2
    echo "$output" >&2
    return 1
  }
  echo "LEGACY_V1_REJECTED 426 v2_required (default v2-only relay)"
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
}

note "building relays and harnesses"
V010="$(tag_worktree v0.1.0)"
V011="$(tag_worktree v0.1.1)"
TREES="$V010 $V011"
(cd "$V010" && cargo build --locked -p syna-server $BUILD_ARG)
(cd "$V011" && cargo build --locked -p syna-server $BUILD_ARG)
(cd "$ROOT" && cargo build --locked -p syna-server $BUILD_ARG)

NEW_RELAY="$ROOT/target/$PROFILE_DIR/syna-server"
OLD010_RELAY="$V010/target/$PROFILE_DIR/syna-server"
OLD011_RELAY="$V011/target/$PROFILE_DIR/syna-server"

LEGACY_HARNESS="$(build_harness legacy "$V010/core" "")"
CURRENT_HARNESS="$(build_harness current "$ROOT/core" "current-core")"

run_direction "legacy v0.1.0 client -> current relay" "$NEW_RELAY" "$LEGACY_HARNESS"
run_direction "current client -> v0.1.0 relay" "$OLD010_RELAY" "$CURRENT_HARNESS"
run_direction "legacy v0.1.0 client -> v0.1.1 relay" "$OLD011_RELAY" "$LEGACY_HARNESS"
run_direction "current client -> v0.1.1 relay" "$OLD011_RELAY" "$CURRENT_HARNESS"

run_v2_only_reject

note "all legacy interop directions passed"
