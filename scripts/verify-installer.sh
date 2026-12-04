#!/usr/bin/env bash
# Verifies a packaged macOS DMG or Linux DEB produced by the Server GUI release.
#
# Usage:
#   scripts/verify-installer.sh dmg <file> <project-version> <mac-package-version>
#   scripts/verify-installer.sh deb <file> <project-version>
#
# It opens the final installer (not just the intermediate app image), checks the
# bundled relay and launcher, verifies the embedded version, and scans the
# payload for user data, secrets, and R8 mapping files.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$ROOT/scripts/release-common.sh"

FORMAT="${1:-}"
FILE="${2:-}"
PROJECT_VERSION="${3:-}"
MAC_VERSION="${4:-}"

[ -n "$FORMAT" ] && [ -n "$FILE" ] && [ -n "$PROJECT_VERSION" ] \
    || release_fail "usage: $0 <dmg|deb> <file> <project-version> [mac-package-version]"
[ -f "$FILE" ] || release_fail "installer not found: $FILE"

TMP="$(mktemp -d)"
cleanup() {
    if [ -n "${MOUNT_POINT:-}" ]; then
        hdiutil detach "$MOUNT_POINT" >/dev/null 2>&1 \
            || hdiutil detach -force "$MOUNT_POINT" >/dev/null 2>&1 \
            || true
    fi
    rm -rf "$TMP" >/dev/null 2>&1 || true
}
trap cleanup EXIT

case "$FORMAT" in
    dmg)
        release_require_command hdiutil "hdiutil is required to inspect the DMG"
        MOUNT_POINT="$TMP/mnt"
        mkdir -p "$MOUNT_POINT"
        hdiutil attach -nobrowse -readonly -quiet -mountpoint "$MOUNT_POINT" "$FILE"
        APP="$(find "$MOUNT_POINT" -maxdepth 1 -type d -name '*.app' -print -quit)"
        [ -n "$APP" ] || release_fail "DMG does not contain an .app bundle"
        [ -f "$APP/Contents/Info.plist" ] || release_fail "DMG app bundle has no Info.plist"
        [ -x "$APP/Contents/app/resources/syna-server" ] \
            || release_fail "DMG app bundle is missing an executable app/resources/syna-server"
        SHORT_VERSION="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$APP/Contents/Info.plist")"
        [ "$SHORT_VERSION" = "$MAC_VERSION" ] || release_fail \
            "DMG CFBundleShortVersionString is '$SHORT_VERSION', expected '$MAC_VERSION'"
        "$ROOT/scripts/scan-forbidden-files.sh" "$APP"
        ;;
    deb)
        release_require_command dpkg-deb "dpkg-deb is required to inspect the DEB"
        CONTROL_PACKAGE="$(dpkg-deb -f "$FILE" Package)"
        [ "$CONTROL_PACKAGE" = "syna-server-gui" ] || release_fail \
            "DEB package is '$CONTROL_PACKAGE', expected 'syna-server-gui'"
        CONTROL_VERSION="$(dpkg-deb -f "$FILE" Version)"
        # jpackage appends a Debian revision to the numeric package version
        # (0.1.2 is recorded as 0.1.2-1), so accept the bare project version or
        # one numeric revision. PROJECT_VERSION is the package version without
        # a prerelease suffix; allowing only digits after the final hyphen
        # keeps prerelease versions unambiguous (0.1.2-rc.1 is never accepted
        # as 0.1.2 with the revision "rc.1").
        DEB_VERSION_VALID=0
        case "$CONTROL_VERSION" in
            "$PROJECT_VERSION")
                DEB_VERSION_VALID=1
                ;;
            "$PROJECT_VERSION"-*)
                DEB_REVISION="${CONTROL_VERSION#"$PROJECT_VERSION"-}"
                case "$DEB_REVISION" in
                    '' | *[!0-9]*) ;;
                    *) DEB_VERSION_VALID=1 ;;
                esac
                ;;
        esac
        [ "$DEB_VERSION_VALID" -eq 1 ] || release_fail \
            "DEB Version is '$CONTROL_VERSION', expected '$PROJECT_VERSION' or '$PROJECT_VERSION-<numeric revision>'"
        dpkg-deb -x "$FILE" "$TMP/root"
        SERVER="$(find "$TMP/root" -type f -path '*/app/resources/syna-server' -print -quit)"
        [ -n "$SERVER" ] || release_fail "DEB payload is missing app/resources/syna-server"
        [ -x "$SERVER" ] || release_fail "DEB bundled relay is not executable: $SERVER"
        find "$TMP/root" -type f -name '*.desktop' -print -quit | grep -q . \
            || release_fail "DEB payload has no .desktop launcher"
        "$ROOT/scripts/scan-forbidden-files.sh" "$TMP/root"
        ;;
    *)
        release_fail "unsupported installer format '$FORMAT' (expected dmg or deb)"
        ;;
esac

release_note "installer verification OK: $FORMAT $FILE"
