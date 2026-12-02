#!/usr/bin/env bash
#
# Syna v1 Community GitHub Releases publisher
#
# Publishes already-built community artifacts with `gh release create`. This
# script does not build, sign, notarize, or upload source code, and it never
# stores credentials. It uses the operator's existing `gh` login.
#
# The release is created as a draft by default. Review the assets and notes on
# GitHub, then publish it manually with:
#   gh release edit <tag> --draft=false
#
# Usage:
#   ./scripts/publish-github-release.sh <tag> [--draft] [--notes <file>]
#       [--allow-dirty] [--dry-run] [--publish]
#
# Options:
#   --draft          Create a draft release (default).
#   --publish        Create a public release instead of a draft.
#   --notes <file>   Release notes file. If omitted, a conservative generated
#                    note is written under build/release-publish/<tag>/.
#   --allow-dirty    Continue when the Git working tree has changes. Intended
#                    only for testing; official builds should come from a clean
#                    checkout at the release tag.
#   --dry-run        Validate inputs and print the exact gh command without
#                    contacting GitHub. Tag/auth checks that need GitHub are
#                    skipped with a warning.
#   -h, --help       Show this help.
#
# Expected artifacts (built in advance):
#   android/app/build/outputs/community-release/app-release.apk       required
#   android/app/build/outputs/community-release/SHA256SUMS            required
#   android/app/build/outputs/community-release/app-release.aab       optional
#   android/app/build/outputs/community-release/SHA256SUMS.asc        optional
#   LICENSE.md, COMMERCIAL_LICENSE.md, THIRD_PARTY_NOTICES.md,
#   server/LICENSE                                                     required
#   server-gui/build/compose/binaries/main/dmg/*.dmg                  optional
#   server-gui/build/compose/binaries/main/msi/*.msi                  optional
#   server-gui/build/compose/binaries/main/deb/*.deb                  optional
#
# The script verifies SHA-256 checksums and the optional GPG signature before
# it constructs the release command. A desktop SHA256SUMS, when present under
# server-gui/build/compose/binaries/main/, is verified too, but it is not
# uploaded automatically because its basename collides with the Android file.
# Publish a combined desktop checksum file separately if needed.
#
# Exit status:
#   0  the release was created (or the dry run completed)
#   1  validation or publication failed
#   2  invalid usage
#
# This is release plumbing, not a security audit or a substitute for the
# checklist in docs/community-release.md.
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

ANDROID_STAGE="$REPO_ROOT/android/app/build/outputs/community-release"
APK="$ANDROID_STAGE/app-release.apk"
AAB="$ANDROID_STAGE/app-release.aab"
SUMS="$ANDROID_STAGE/SHA256SUMS"
SUMS_SIG="$ANDROID_STAGE/SHA256SUMS.asc"
DESKTOP_ROOT="$REPO_ROOT/server-gui/build/compose/binaries/main"

TAG=""
DRAFT=1
ALLOW_DIRTY=0
DRY_RUN=0
NOTES_FILE=""

usage() {
    awk 'NR > 2 && /^set -euo pipefail$/ { exit }
         NR > 2 { sub(/^# ?/, ""); print }' "${BASH_SOURCE[0]}"
}

fail() {
    printf 'error: %s\n' "$*" >&2
    exit 1
}

warn() {
    printf 'warning: %s\n' "$*" >&2
}

note() {
    printf '%s\n' "$*"
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --draft)
            DRAFT=1
            shift
            ;;
        --publish)
            DRAFT=0
            shift
            ;;
        --notes)
            [ "$#" -ge 2 ] || fail "--notes requires a file path"
            NOTES_FILE="$2"
            shift 2
            ;;
        --notes=*)
            NOTES_FILE="${1#--notes=}"
            shift
            ;;
        --allow-dirty)
            ALLOW_DIRTY=1
            shift
            ;;
        --dry-run)
            DRY_RUN=1
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        -*)
            fail "unknown option: $1 (see --help)"
            ;;
        *)
            [ -z "$TAG" ] || fail "only one release tag may be given"
            TAG="$1"
            shift
            ;;
    esac
done

if [ -z "$TAG" ]; then
    usage >&2
    exit 2
fi

# Keep this deliberately conservative: an optional leading v, a digit, and
# release-safe characters. A slash or spaces would break tags and file paths.
if ! [[ "$TAG" =~ ^v[0-9][0-9A-Za-z._+-]*$ ]]; then
    fail "invalid tag '$TAG'; expected a release tag such as v1.0.0 or v1.0.0-rc.1"
fi

if ! command -v gh >/dev/null 2>&1; then
    fail "GitHub CLI 'gh' is required; install it from https://cli.github.com/ and run 'gh auth login'"
fi

git rev-parse --git-dir >/dev/null 2>&1 || fail "not inside a Git repository"

# A clean tree is required for a real release. Untracked files count too: a
# stray source file or local artifact can mean the tag does not describe what
# was built.
STATUS="$(git status --porcelain=v1 2>/dev/null || true)"
if [ -n "$STATUS" ]; then
    if [ "$ALLOW_DIRTY" -eq 0 ]; then
        printf '%s\n' "$STATUS" | sed -n '1,20p' >&2
        fail "Git working tree is not clean; commit/stash changes or pass --allow-dirty for a test run"
    fi
    warn "Git working tree is dirty; continuing because --allow-dirty was given"
fi

if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null 2>&1; then
    TAG_COMMIT="$(git rev-parse -q --verify "$TAG^{commit}" 2>/dev/null || true)"
    HEAD_COMMIT="$(git rev-parse -q --verify HEAD 2>/dev/null || true)"
    if [ -n "$TAG_COMMIT" ] && [ -n "$HEAD_COMMIT" ] && [ "$TAG_COMMIT" != "$HEAD_COMMIT" ]; then
        warn "tag '$TAG' does not point at HEAD; verify the tag matches the artifacts you built"
    fi
elif [ "$DRY_RUN" -eq 1 ]; then
    warn "tag '$TAG' does not exist locally; a dry run does not need it, but a real run does"
else
    fail "tag '$TAG' does not exist locally. Create and push the tag first:
  git tag -a '$TAG' -m 'Syna $TAG Community'
  git push origin '$TAG'
The tag must point at the commit used to build these artifacts."
fi

if [ "$DRY_RUN" -eq 1 ]; then
    note "==> Dry run: skipping GitHub authentication and remote-release checks"
else
    if ! gh auth status >/dev/null 2>&1; then
        fail "gh is not authenticated; run 'gh auth login' or set GH_TOKEN, then retry"
    fi
    if gh release view "$TAG" >/dev/null 2>&1; then
        fail "a GitHub release for '$TAG' already exists; this script never overwrites or clobbers releases"
    fi
fi

if [ -z "$NOTES_FILE" ]; then
    NOTES_FILE="$REPO_ROOT/build/release-publish/$TAG/release-notes.md"
    mkdir -p "$(dirname -- "$NOTES_FILE")"
    {
        printf '# Syna %s Community\n\n' "$TAG"
        cat <<'DEFAULT_NOTES'
v1 Community build. **Unaudited.** The Android APK is self-signed;
desktop packages are unsigned and macOS is not notarized.

Verify `SHA256SUMS` (and `SHA256SUMS.asc` when present) before
installing. v1 has no account recovery and no multi-device support.
See `docs/community-release.md` and `SECURITY.md` in the repository.
DEFAULT_NOTES
    } > "$NOTES_FILE"
    note "==> Generated default release notes: $NOTES_FILE"
    warn "replace the generated notes with curated release notes before publishing the release"
else
    case "$NOTES_FILE" in
        /*) ;;
        *) NOTES_FILE="$REPO_ROOT/$NOTES_FILE" ;;
    esac
    [ -f "$NOTES_FILE" ] || fail "release notes file not found: $NOTES_FILE"
    [ -s "$NOTES_FILE" ] || fail "release notes file is empty: $NOTES_FILE"
fi

# Required Android artifacts -------------------------------------------------
if [ ! -f "$APK" ]; then
    fail "Android APK not found: $APK
Build it first with ./android/scripts/release-local.sh (see docs/community-release.md)."
fi
if [ ! -f "$SUMS" ]; then
    fail "Android checksum file not found: $SUMS
Build it first with ./android/scripts/release-local.sh (see docs/community-release.md)."
fi

ASSETS=("$APK")
if [ -f "$AAB" ]; then
    ASSETS+=("$AAB")
else
    warn "Android AAB not found: $AAB (optional; the APK is the installable artifact)"
fi
if [ -f "$SUMS_SIG" ]; then
    ASSETS+=("$SUMS_SIG")
else
    note "==> SHA256SUMS.asc not present; the Android checksum file is unsigned"
fi
ASSETS+=("$SUMS")
for notice in "$REPO_ROOT/LICENSE.md" "$REPO_ROOT/COMMERCIAL_LICENSE.md" "$REPO_ROOT/THIRD_PARTY_NOTICES.md" "$REPO_ROOT/server/LICENSE"; do
    [ -f "$notice" ] || fail "required notice file not found: $notice"
    ASSETS+=("$notice")
done

# Optional desktop artifacts -------------------------------------------------
shopt -s nullglob
MISSING_DESKTOP=()
for format in dmg msi deb; do
    FILES=("$DESKTOP_ROOT/$format"/*."$format")
    if [ "${#FILES[@]}" -eq 0 ]; then
        MISSING_DESKTOP+=("$format")
        continue
    fi
    if [ "${#FILES[@]}" -gt 1 ]; then
        warn "multiple .$format files found; attaching all of them:"
        printf '  %s\n' "${FILES[@]}" >&2
    fi
    ASSETS+=("${FILES[@]}")
done
if [ "${#MISSING_DESKTOP[@]}" -gt 0 ]; then
    warn "missing desktop format(s): ${MISSING_DESKTOP[*]} (desktop artifacts are optional, but v1 Community normally publishes a DMG)"
fi

# Checksums ------------------------------------------------------------------
SHA_TOOL=()
if command -v shasum >/dev/null 2>&1; then
    SHA_TOOL=(shasum -a 256)
elif command -v sha256sum >/dev/null 2>&1; then
    SHA_TOOL=(sha256sum)
else
    fail "neither 'shasum' nor 'sha256sum' is available for checksum verification"
fi

verify_checksums() {
    local directory="$1"
    local checksum_file="$2"
    local checksum_name
    checksum_name="$(basename -- "$checksum_file")"
    note "==> Verifying checksums in $directory/$checksum_name"
    if ! ( cd "$directory" && "${SHA_TOOL[@]}" -c "$checksum_name" ); then
        fail "checksum verification failed for $checksum_file"
    fi
}

verify_checksums "$ANDROID_STAGE" "$SUMS"
if ! grep -Eq '(^|[[:space:]])\*?app-release\.apk$' "$SUMS"; then
    warn "SHA256SUMS does not mention app-release.apk; check that it covers the published APK"
fi

if [ -f "$SUMS_SIG" ]; then
    if command -v gpg >/dev/null 2>&1; then
        note "==> Verifying GPG signature: $SUMS_SIG"
        if ! ( cd "$ANDROID_STAGE" && gpg --verify "$(basename -- "$SUMS_SIG")" "$(basename -- "$SUMS")" ); then
            fail "GPG signature verification failed for $SUMS_SIG"
        fi
    else
        warn "SHA256SUMS.asc exists but gpg is not installed; the signature was not verified"
    fi
fi

DESKTOP_SUMS="$DESKTOP_ROOT/SHA256SUMS"
if [ -f "$DESKTOP_SUMS" ]; then
    verify_checksums "$DESKTOP_ROOT" "$DESKTOP_SUMS"
    warn "desktop SHA256SUMS verified but not uploaded automatically (basename collision with the Android file);"
    warn "publish a combined desktop checksum file separately if you want one on the release page"
else
    note "==> No desktop SHA256SUMS at $DESKTOP_SUMS (desktop checksums are not attached)"
fi

# Build and run the gh command ----------------------------------------------
TITLE="Syna $TAG Community"
GH_ARGS=(release create "$TAG")
for asset in "${ASSETS[@]}"; do
    GH_ARGS+=("$asset")
done
GH_ARGS+=(--title "$TITLE" --notes-file "$NOTES_FILE" --verify-tag)
if [ "$DRAFT" -eq 1 ]; then
    GH_ARGS+=(--draft)
fi

note ""
note "==> Release assets (${#ASSETS[@]})"
for asset in "${ASSETS[@]}"; do
    note "    $asset"
done
note "==> Release notes: $NOTES_FILE"

print_gh_command() {
    printf 'gh'
    local argument
    for argument in "${GH_ARGS[@]}"; do
        printf ' %q' "$argument"
    done
    printf '\n'
}

note ""
if [ "$DRY_RUN" -eq 1 ]; then
    note "==> Dry run command (not executed):"
    print_gh_command
    note ""
    note "Dry run complete; no release was created and no GitHub API was contacted."
else
    if [ "$DRAFT" -eq 1 ]; then
        note "==> Creating draft release '$TAG'"
    else
        note "==> Creating public release '$TAG'"
    fi
    RELEASE_URL="$(gh "${GH_ARGS[@]}")" || fail "gh release create failed"
    note ""
    note "Release URL: $RELEASE_URL"
fi

cat <<'EOF'

Remaining manual checks:
  1. Open the release, confirm the tag, title, notes, and every asset.
  2. Verify the APK signing certificate and SHA-256; verify SHA256SUMS.asc when present.
  3. Confirm the artifacts came from the tagged commit and the expected versionCode/versionName.
  4. Check the v1 Community warnings: unaudited, self-signed Android, unsigned desktop, no notarization.
  5. Add a combined desktop checksum file if the release includes DMG/MSI/DEB artifacts.
  6. For a draft, publish only after approval: gh release edit <tag> --draft=false
  7. Keep the previous release, checksums, and Android mapping file for rollback.
  8. Never attach a keystore, server data, or files not intended for public download.
EOF
