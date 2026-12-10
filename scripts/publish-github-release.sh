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
#       [--allow-dirty] [--allow-tag-mismatch] [--allow-unverified-apk]
#       [--allow-unverified-installers] [--dry-run] [--publish]
#
# Options:
#   --draft                     Create a draft release (default).
#   --publish                   Create a public release instead of a draft.
#   --notes <file>              Release notes file. If omitted, a conservative
#                               generated note is written under
#                               build/release-publish/<tag>/.
#   --allow-dirty               Continue when the Git working tree has changes.
#                               Testing only; never use it for a real release.
#   --allow-tag-mismatch        Allow tag != HEAD. Testing only; the default is
#                               to fail because artifacts must come from the tag.
#   --allow-unverified-apk      Skip APK certificate/version verification.
#                               Testing only; never use it for a public release.
#   --allow-unverified-installers
#                               Skip final DMG/MSI/DEB payload verification.
#                               Testing only; never use it for a public release.
#   --dry-run                   Validate inputs and print the exact gh command
#                               without contacting GitHub.
#   -h, --help                  Show this help.
#
# Expected artifacts (built in advance):
#   android/app/build/outputs/community-release/app-release.apk       required
#   android/app/build/outputs/community-release/SHA256SUMS            required
#   android/app/build/outputs/community-release/app-release.aab       optional
#   android/app/build/outputs/community-release/SHA256SUMS.asc        optional
#   android/app/build/outputs/community-release/build-info.json       optional
#   server-gui/build/compose/binaries/main-release/dmg/*.dmg          preferred
#   server-gui/build/compose/binaries/main-release/msi/*.msi          preferred
#   server-gui/build/compose/binaries/main-release/deb/*.deb          preferred
#   server-gui/build/compose/binaries/main/dmg/*.dmg                  fallback (debug)
#   server-gui/build/compose/binaries/main/msi/*.msi                  fallback (debug)
#   server-gui/build/compose/binaries/main/deb/*.deb                  fallback (debug)
#
# Build Release installers with packageReleaseDmg, packageReleaseMsi, or
# packageReleaseDeb. The old debug packageDmg/packageMsi/packageDeb output under
# main/ is accepted only as a backward-compatible fallback.
#
# The script verifies SHA-256 checksums, the APK version/signing certificate,
# and the optional GPG signature before constructing the release command. It
# stages tag-derived asset names and writes a combined SHA256SUMS over the
# published files. A non-draft release requires a GPG signature over that
# combined checksum file (SYNA_GPG_KEY must be set). The CI attach workflow is
# the preferred path and uses Sigstore keyless signing instead.
#
# Exit status:
#   0  the release was created (or the dry run completed)
#   1  validation or publication failed
#   2  invalid usage
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$REPO_ROOT/scripts/release-common.sh"

ANDROID_STAGE="$REPO_ROOT/android/app/build/outputs/community-release"
APK="$ANDROID_STAGE/app-release.apk"
AAB="$ANDROID_STAGE/app-release.aab"
SUMS="$ANDROID_STAGE/SHA256SUMS"
SUMS_SIG="$ANDROID_STAGE/SHA256SUMS.asc"
RELEASE_DESKTOP_ROOT="$REPO_ROOT/server-gui/build/compose/binaries/main-release"
DEBUG_DESKTOP_ROOT="$REPO_ROOT/server-gui/build/compose/binaries/main"

TAG=""
DRAFT=1
ALLOW_DIRTY=0
ALLOW_TAG_MISMATCH=0
ALLOW_UNVERIFIED_APK=0
ALLOW_UNVERIFIED_INSTALLERS=0
DRY_RUN=0
NOTES_FILE=""

usage() {
    awk 'NR > 2 && /^set -euo pipefail$/ { exit }
         NR > 2 { sub(/^# ?/, ""); print }' "${BASH_SOURCE[0]}"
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
            [ "$#" -ge 2 ] || release_fail "--notes requires a file path"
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
        --allow-tag-mismatch)
            ALLOW_TAG_MISMATCH=1
            shift
            ;;
        --allow-unverified-apk)
            ALLOW_UNVERIFIED_APK=1
            shift
            ;;
        --allow-unverified-installers)
            ALLOW_UNVERIFIED_INSTALLERS=1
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
            release_fail "unknown option: $1 (see --help)"
            ;;
        *)
            [ -z "$TAG" ] || release_fail "only one release tag may be given"
            TAG="$1"
            shift
            ;;
    esac
done

if [ -z "$TAG" ]; then
    usage >&2
    exit 2
fi

printf '%s' "$TAG" | grep -Eq '^v[0-9][0-9A-Za-z._+-]*$' \
    || release_fail "invalid tag '$TAG'; expected a release tag such as v1.0.0 or v1.0.0-rc.1"

release_require_command gh "GitHub CLI 'gh' is required; install it from https://cli.github.com/ and run 'gh auth login'"
release_require_command python3 "python3 is required to stage combined checksums"
git -C "$REPO_ROOT" rev-parse --git-dir >/dev/null 2>&1 || release_fail "not inside a Git repository"

VERSION_NAME="$(release_version_name "$REPO_ROOT")"
VERSION_CODE="$(release_version_code "$REPO_ROOT")"
"$REPO_ROOT/scripts/check-version-consistency.sh" "$TAG"

STATUS="$(git -C "$REPO_ROOT" status --porcelain=v1 2>/dev/null || true)"
if [ -n "$STATUS" ]; then
    if [ "$ALLOW_DIRTY" -eq 0 ]; then
        printf '%s\n' "$STATUS" | sed -n '1,20p' >&2
        release_fail "Git working tree is not clean; commit/stash changes or pass --allow-dirty for a test run"
    fi
    printf 'warning: Git working tree is dirty; continuing because --allow-dirty was given\n' >&2
fi

if git -C "$REPO_ROOT" rev-parse -q --verify "refs/tags/$TAG" >/dev/null 2>&1; then
    TAG_TYPE="$(git -C "$REPO_ROOT" cat-file -t "refs/tags/$TAG")"
    if [ "$TAG_TYPE" != "tag" ]; then
        if [ "$DRY_RUN" -eq 0 ]; then
            release_fail "tag '$TAG' is lightweight; create an annotated release tag (git tag -a)"
        fi
        printf 'warning: tag %s is lightweight; use an annotated tag for a real release\n' "$TAG" >&2
    fi
    TAG_COMMIT="$(git -C "$REPO_ROOT" rev-parse -q --verify "$TAG^{commit}" 2>/dev/null || true)"
    HEAD_COMMIT="$(git -C "$REPO_ROOT" rev-parse -q --verify HEAD 2>/dev/null || true)"
    if [ -n "$TAG_COMMIT" ] && [ -n "$HEAD_COMMIT" ] && [ "$TAG_COMMIT" != "$HEAD_COMMIT" ]; then
        if [ "$ALLOW_TAG_MISMATCH" -eq 0 ]; then
            release_fail "tag '$TAG' points at $TAG_COMMIT but HEAD is $HEAD_COMMIT.
Release artifacts must be built from the tagged commit. Pass --allow-tag-mismatch only for a test run."
        fi
        printf 'warning: tag %s does not point at HEAD; continuing only because --allow-tag-mismatch was given\n' "$TAG" >&2
    fi
elif [ "$DRY_RUN" -eq 1 ]; then
    printf 'warning: tag %s does not exist locally; a dry run does not need it, but a real run does\n' "$TAG" >&2
else
    release_fail "tag '$TAG' does not exist locally. Create and push the tag first:
  git tag -a '$TAG' -m 'Syna $TAG Community'
  git push origin '$TAG'
The tag must point at the commit used to build these artifacts."
fi

if [ "$DRY_RUN" -eq 1 ]; then
    release_note "==> Dry run: skipping GitHub authentication and remote-release checks"
else
    if ! gh auth status >/dev/null 2>&1; then
        release_fail "gh is not authenticated; run 'gh auth login' or set GH_TOKEN, then retry"
    fi
    if gh release view "$TAG" >/dev/null 2>&1; then
        release_fail "a GitHub release for '$TAG' already exists; this script never overwrites or clobbers releases"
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
    release_note "==> Generated default release notes: $NOTES_FILE"
    printf 'warning: replace the generated notes with curated release notes before publishing the release\n' >&2
else
    case "$NOTES_FILE" in
        /*) ;;
        *) NOTES_FILE="$REPO_ROOT/$NOTES_FILE" ;;
    esac
    [ -f "$NOTES_FILE" ] || release_fail "release notes file not found: $NOTES_FILE"
    [ -s "$NOTES_FILE" ] || release_fail "release notes file is empty: $NOTES_FILE"
fi

# Required Android artifacts -------------------------------------------------
[ -f "$APK" ] || release_fail "Android APK not found: $APK
Build it first with ./android/scripts/release-local.sh (see docs/community-release.md)."
[ -f "$SUMS" ] || release_fail "Android checksum file not found: $SUMS
Build it first with ./android/scripts/release-local.sh (see docs/community-release.md)."

SHA_TOOL=()
if command -v shasum >/dev/null 2>&1; then
    SHA_TOOL=(shasum -a 256)
elif command -v sha256sum >/dev/null 2>&1; then
    SHA_TOOL=(sha256sum)
else
    release_fail "neither 'shasum' nor 'sha256sum' is available for checksum verification"
fi

verify_checksums() {
    local directory="$1"
    local checksum_file="$2"
    local checksum_name
    checksum_name="$(basename -- "$checksum_file")"
    release_note "==> Verifying checksums in $directory/$checksum_name"
    if ! ( cd "$directory" && "${SHA_TOOL[@]}" -c "$checksum_name" ); then
        release_fail "checksum verification failed for $checksum_file"
    fi
}

verify_checksums "$ANDROID_STAGE" "$SUMS"
if ! grep -Eq '(^|[[:space:]])\*?app-release\.apk$' "$SUMS"; then
    release_fail "SHA256SUMS does not cover app-release.apk; rebuild with android/scripts/release-local.sh"
fi

if [ -f "$SUMS_SIG" ]; then
    release_require_command gpg "SHA256SUMS.asc exists but gpg is not installed; install gpg or remove the signature"
    release_note "==> Verifying GPG signature: $SUMS_SIG"
    ( cd "$ANDROID_STAGE" && gpg --verify "$(basename -- "$SUMS_SIG")" "$(basename -- "$SUMS")" ) \
        || release_fail "GPG signature verification failed for $SUMS_SIG"
fi

TMP_VERIFY="$(mktemp -d)"
trap 'rm -rf "$TMP_VERIFY"' EXIT
if [ "$ALLOW_UNVERIFIED_APK" -eq 0 ]; then
    release_note "==> Verifying APK version, native ABIs, and signing certificate"
    APKSIGNER="${APKSIGNER:-}" AAPT="${AAPT:-}" \
        "$REPO_ROOT/scripts/verify-apk-release.sh" "$APK" "$VERSION_NAME" "$VERSION_CODE" "$TMP_VERIFY"
else
    printf 'warning: skipping APK certificate/version verification because --allow-unverified-apk was given\n' >&2
fi

if [ -f "$ANDROID_STAGE/build-info.json" ]; then
    LOCK_SHA="$(release_sha256_file "$REPO_ROOT/Cargo.lock")"
    python3 - "$ANDROID_STAGE/build-info.json" "$TAG" "$VERSION_NAME" "$LOCK_SHA" <<'PY'
import json
import sys

path, tag, version, lock_sha = sys.argv[1:5]
with open(path, encoding="utf-8") as handle:
    info = json.load(handle)
problems = []
if info.get("tag") != tag:
    problems.append(f"tag {info.get('tag')!r} != {tag!r}")
if info.get("version") != version:
    problems.append(f"version {info.get('version')!r} != {version!r}")
if info.get("cargoLockSha256") != lock_sha:
    problems.append("Cargo.lock SHA-256 does not match this tree")
if problems:
    raise SystemExit(f"{path}: " + "; ".join(problems))
if info.get("tagPresent") is not True:
    print("warning: build-info was generated before the release tag existed; rebuild from the tag for provenance", file=sys.stderr)
else:
    print(f"build-info OK: {path}")
PY
fi

# Optional desktop artifacts -------------------------------------------------
# Prefer Release packaging (main-release/); fall back to the old debug output
# under main/ only when no Release installer exists for that format.
desktop_format_dir() {
    local format="$1"
    if compgen -G "$RELEASE_DESKTOP_ROOT/$format/*.$format" >/dev/null; then
        printf '%s\n' "$RELEASE_DESKTOP_ROOT/$format"
        return 0
    fi
    if compgen -G "$DEBUG_DESKTOP_ROOT/$format/*.$format" >/dev/null; then
        printf 'warning: no Release .%s under %s; falling back to the debug artifact under %s\n' \
            "$format" "$RELEASE_DESKTOP_ROOT/$format" "$DEBUG_DESKTOP_ROOT/$format" >&2
        printf '%s\n' "$DEBUG_DESKTOP_ROOT/$format"
        return 0
    fi
    printf '%s\n' "$RELEASE_DESKTOP_ROOT/$format"
}

shopt -s nullglob
MISSING_DESKTOP=()
VERSION_BASE="${VERSION_NAME%%-*}"
IFS=. read -r VERSION_MAJOR VERSION_MINOR VERSION_PATCH <<< "$VERSION_BASE"
MAC_PACKAGE_VERSION="$((VERSION_MAJOR + 1)).$VERSION_MINOR.$VERSION_PATCH"
for format in dmg msi deb; do
    FORMAT_DIR="$(desktop_format_dir "$format")"
    FILES=("$FORMAT_DIR"/*."$format")
    if [ "${#FILES[@]}" -eq 0 ]; then
        MISSING_DESKTOP+=("$format")
        continue
    fi
    if [ "${#FILES[@]}" -gt 1 ]; then
        release_fail "multiple .$format files found under $FORMAT_DIR; publish one per format"
    fi
    if [ "$ALLOW_UNVERIFIED_INSTALLERS" -eq 0 ]; then
        case "$format" in
            dmg)
                if [ "$(uname -s)" = "Darwin" ]; then
                    "$REPO_ROOT/scripts/verify-installer.sh" dmg "${FILES[0]}" \
                        "$VERSION_NAME" "$MAC_PACKAGE_VERSION"
                else
                    printf 'warning: cannot open a DMG on this host; the CI macOS job verifies it\n' >&2
                fi
                ;;
            deb)
                if command -v dpkg-deb >/dev/null 2>&1; then
                    "$REPO_ROOT/scripts/verify-installer.sh" deb "${FILES[0]}" "$VERSION_BASE"
                else
                    printf 'warning: dpkg-deb is unavailable; the CI Linux job verifies the DEB\n' >&2
                fi
                ;;
            msi)
                if command -v pwsh >/dev/null 2>&1; then
                    pwsh -NoProfile -File "$REPO_ROOT/scripts/verify-installer-msi.ps1" \
                        -Msi "${FILES[0]}" -ExpectedVersion "$VERSION_BASE"
                else
                    printf 'warning: PowerShell is unavailable; the CI Windows job verifies the MSI\n' >&2
                fi
                ;;
        esac
    else
        printf 'warning: skipping %s installer verification because --allow-unverified-installers was given\n' "$format" >&2
    fi
done
if [ "${#MISSING_DESKTOP[@]}" -gt 0 ]; then
    printf 'warning: missing desktop format(s): %s (desktop artifacts are optional, but v1 Community normally publishes all three)\n' \
        "${MISSING_DESKTOP[*]}" >&2
fi

DESKTOP_SUMS=""
DESKTOP_SUMS_ROOT=""
if [ -f "$RELEASE_DESKTOP_ROOT/SHA256SUMS" ]; then
    DESKTOP_SUMS="$RELEASE_DESKTOP_ROOT/SHA256SUMS"
    DESKTOP_SUMS_ROOT="$RELEASE_DESKTOP_ROOT"
elif [ -f "$DEBUG_DESKTOP_ROOT/SHA256SUMS" ]; then
    DESKTOP_SUMS="$DEBUG_DESKTOP_ROOT/SHA256SUMS"
    DESKTOP_SUMS_ROOT="$DEBUG_DESKTOP_ROOT"
    printf 'warning: using debug desktop SHA256SUMS from %s; Release packaging writes under %s\n' \
        "$DEBUG_DESKTOP_ROOT" "$RELEASE_DESKTOP_ROOT" >&2
fi
if [ -n "$DESKTOP_SUMS" ]; then
    verify_checksums "$DESKTOP_SUMS_ROOT" "$DESKTOP_SUMS"
else
    release_note "==> No desktop SHA256SUMS under $RELEASE_DESKTOP_ROOT or $DEBUG_DESKTOP_ROOT (desktop checksums are not attached from this path)"
fi

# Stage tag-derived asset names ---------------------------------------------
STAGE="$REPO_ROOT/build/release-publish/$TAG/assets"
rm -rf "$STAGE"
mkdir -p "$STAGE"
cp "$APK" "$STAGE/syna-community-$VERSION_NAME.apk"
if [ -f "$AAB" ]; then
    cp "$AAB" "$STAGE/syna-community-$VERSION_NAME.aab"
else
    printf 'warning: Android AAB not found: %s (optional; the APK is the installable artifact)\n' "$AAB" >&2
fi
for format in dmg msi deb; do
    FORMAT_DIR="$(desktop_format_dir "$format")"
    FILES=("$FORMAT_DIR"/*."$format")
    [ "${#FILES[@]}" -eq 1 ] || continue
    case "$format" in
        dmg) NAME="syna-server-macos-$VERSION_NAME.dmg" ;;
        msi) NAME="syna-server-windows-$VERSION_NAME.msi" ;;
        deb) NAME="syna-server-linux-$VERSION_NAME.deb" ;;
    esac
    cp "${FILES[0]}" "$STAGE/$NAME"
done
for notice in LICENSE.md COMMERCIAL_LICENSE.md THIRD_PARTY_NOTICES.md server/LICENSE; do
    [ -f "$REPO_ROOT/$notice" ] || release_fail "required notice file not found: $REPO_ROOT/$notice"
    cp "$REPO_ROOT/$notice" "$STAGE/"
done
for extra in build-info.json native-libs-sha256.txt signing-cert-sha256.txt apksigner-verify.txt aapt-badging.txt; do
    if [ -f "$ANDROID_STAGE/$extra" ]; then
        cp "$ANDROID_STAGE/$extra" "$STAGE/"
    fi
done
# SUP-02: publish the Rust SBOM next to the binaries. Regenerate it from the
# tagged Cargo.lock when the Android stage did not produce one, so a local
# release path cannot silently ship without an SBOM.
SBOM="$ANDROID_STAGE/sbom-rust-$VERSION_NAME.cdx.json"
if [ ! -f "$SBOM" ]; then
    release_note "==> Generating Rust SBOM for $VERSION_NAME"
    python3 "$REPO_ROOT/scripts/generate-sbom.py" \
        --output "$STAGE/sbom-rust-$VERSION_NAME.cdx.json"
    python3 "$REPO_ROOT/scripts/generate-sbom.py" --verify \
        "$STAGE/sbom-rust-$VERSION_NAME.cdx.json" --lock "$REPO_ROOT/Cargo.lock"
else
    cp "$SBOM" "$STAGE/"
    python3 "$REPO_ROOT/scripts/generate-sbom.py" --verify \
        "$STAGE/sbom-rust-$VERSION_NAME.cdx.json" --lock "$REPO_ROOT/Cargo.lock"
fi

python3 - "$STAGE" <<'PY'
import hashlib
import sys
from pathlib import Path

stage = Path(sys.argv[1])
lines = []
for path in sorted(stage.iterdir()):
    if not path.is_file() or path.name in {"SHA256SUMS", "SHA256SUMS.asc"}:
        continue
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    lines.append(f"{digest}  {path.name}\n")
(stage / "SHA256SUMS").write_text("".join(lines), encoding="utf-8")
print((stage / "SHA256SUMS").read_text(encoding="utf-8"), end="")
for line in lines:
    digest, name = line.split("  ", 1)
    actual = hashlib.sha256((stage / name.strip()).read_bytes()).hexdigest()
    if actual != digest:
        raise SystemExit(f"checksum mismatch for {name.strip()}")
PY

( cd "$STAGE" && "${SHA_TOOL[@]}" -c SHA256SUMS )

if [ -n "${SYNA_GPG_KEY:-}" ]; then
    release_require_command gpg "SYNA_GPG_KEY is set but gpg is not installed"
    release_note "==> Signing combined SHA256SUMS with GPG key $SYNA_GPG_KEY"
    gpg --batch --yes --local-user "$SYNA_GPG_KEY" \
        --armor --detach-sign --output "$STAGE/SHA256SUMS.asc" "$STAGE/SHA256SUMS"
    ( cd "$STAGE" && gpg --verify SHA256SUMS.asc SHA256SUMS )
elif [ "$DRAFT" -eq 0 ]; then
    release_fail "a non-draft release requires a checksum signature. Set SYNA_GPG_KEY to sign the combined SHA256SUMS,
or use the CI attach workflow (Sigstore keyless signing) and review the draft there."
else
    printf 'warning: SHA256SUMS is unsigned; the draft must be signed before publishing it\n' >&2
fi

ASSETS=()
for asset in "$STAGE"/*; do
    ASSETS+=("$asset")
done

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

release_note ""
release_note "==> Release assets (${#ASSETS[@]})"
for asset in "${ASSETS[@]}"; do
    release_note "    $asset"
done
release_note "==> Release notes: $NOTES_FILE"

print_gh_command() {
    printf 'gh'
    local argument
    for argument in "${GH_ARGS[@]}"; do
        printf ' %q' "$argument"
    done
    printf '\n'
}

release_note ""
if [ "$DRY_RUN" -eq 1 ]; then
    release_note "==> Dry run command (not executed):"
    print_gh_command
    release_note ""
    release_note "Dry run complete; no release was created and no GitHub API was contacted."
else
    if [ "$DRAFT" -eq 1 ]; then
        release_note "==> Creating draft release '$TAG'"
    else
        release_note "==> Creating public release '$TAG'"
    fi
    RELEASE_URL="$(gh "${GH_ARGS[@]}")" || release_fail "gh release create failed"
    release_note ""
    release_note "Release URL: $RELEASE_URL"
fi

cat <<'EOF'

Remaining manual checks:
  1. Open the release, confirm the tag, title, notes, and every asset.
  2. Verify the APK signing certificate and combined SHA256SUMS; verify SHA256SUMS.asc when present.
  3. Confirm build-info.json records the tagged commit and Cargo.lock hash.
  4. Check the v1 Community warnings: unaudited, self-signed Android, unsigned desktop, no notarization.
  5. Never attach a keystore, server data, R8 mapping file, or files not intended for public download.
  6. For a draft, publish only after approval: gh release edit <tag> --draft=false
EOF
