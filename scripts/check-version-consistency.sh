#!/usr/bin/env bash
# Verifies that the single release version source is internally consistent.
#
# android/gradle.properties is authoritative for both the Android client and
# the Server GUI. A release tag must be v<versionName>.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$ROOT/scripts/release-common.sh"

TAG="${1:-}"
VERSION="$(release_version_name "$ROOT")"
CODE="$(release_version_code "$ROOT")"

if ! printf '%s' "$VERSION" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+([-.][0-9A-Za-z0-9.-]+)?$'; then
    release_fail "syna.versionName '$VERSION' is not a release version such as 0.1.2 or 0.1.2-rc.1"
fi

if grep -Eq '^[[:space:]]*version[[:space:]]*=[[:space:]]*"' "$ROOT/server-gui/build.gradle.kts"; then
    release_fail "server-gui/build.gradle.kts hardcodes a version; it must read android/gradle.properties"
fi

if [ ! -f "$ROOT/docs/release-notes/v$VERSION.md" ]; then
    printf 'warning: no release notes at docs/release-notes/v%s.md\n' "$VERSION" >&2
fi

if [ -n "$TAG" ]; then
    [ "$TAG" = "v$VERSION" ] || release_fail \
        "tag '$TAG' does not match syna.versionName '$VERSION' (expected tag v$VERSION)"
fi

printf 'version-consistency OK: versionName=%s versionCode=%s' "$VERSION" "$CODE"
if [ -n "$TAG" ]; then
    printf ' tag=%s' "$TAG"
fi
printf '\n'
