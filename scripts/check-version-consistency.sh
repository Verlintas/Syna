#!/usr/bin/env bash
# Verifies that the release version sources are internally consistent.
#
# android/gradle.properties is authoritative for the Android client.
# server/version.properties is authoritative for the Rust relay and its
# desktop console. The two versions move independently: a client tag is
# v<clientVersion>, a server tag is server-v<serverVersion>.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$ROOT/scripts/release-common.sh"

TAG="${1:-}"
CLIENT_VERSION="$(release_version_name "$ROOT")"
CLIENT_CODE="$(release_version_code "$ROOT")"
SERVER_VERSION="$(release_server_version_name "$ROOT")"
SERVER_CODE="$(release_server_version_code "$ROOT")"

if ! printf '%s' "$CLIENT_VERSION" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+([-.][0-9A-Za-z0-9.-]+)?$'; then
    release_fail "syna.versionName '$CLIENT_VERSION' is not a release version such as 0.1.2 or 0.1.2-rc.1"
fi
if ! printf '%s' "$SERVER_VERSION" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+([-.][0-9A-Za-z0-9.-]+)?$'; then
    release_fail "syna.server.versionName '$SERVER_VERSION' is not a release version such as 0.1.2 or 0.1.2-rc.1"
fi

if grep -Eq '^[[:space:]]*version[[:space:]]*=[[:space:]]*"' "$ROOT/server-gui/build.gradle.kts"; then
    release_fail "server-gui/build.gradle.kts hardcodes a version; it must read server/version.properties"
fi

if [ -n "$TAG" ]; then
    case "$TAG" in
        server-v*)
            [ "$TAG" = "server-v$SERVER_VERSION" ] || release_fail \
                "tag '$TAG' does not match syna.server.versionName '$SERVER_VERSION' (expected tag server-v$SERVER_VERSION)"
            NOTES="$ROOT/docs/release-notes/server-v$SERVER_VERSION.md"
            ;;
        v*)
            [ "$TAG" = "v$CLIENT_VERSION" ] || release_fail \
                "tag '$TAG' does not match syna.versionName '$CLIENT_VERSION' (expected tag v$CLIENT_VERSION)"
            NOTES="$ROOT/docs/release-notes/v$CLIENT_VERSION.md"
            ;;
        *)
            release_fail "tag '$TAG' must be v<clientVersion> or server-v<serverVersion>"
            ;;
    esac
    if [ ! -f "$NOTES" ]; then
        printf 'warning: no release notes at %s\n' "${NOTES#"$ROOT/"}" >&2
    fi
fi

printf 'version-consistency OK: client=%s (%s) server=%s (%s)' \
    "$CLIENT_VERSION" "$CLIENT_CODE" "$SERVER_VERSION" "$SERVER_CODE"
if [ -n "$TAG" ]; then
    printf ' tag=%s' "$TAG"
fi
printf '\n'
