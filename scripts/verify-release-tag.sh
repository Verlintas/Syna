#!/usr/bin/env bash
# Fails unless a release tag and the checked-out commit are the same tree.
#
# Usage:
#   scripts/verify-release-tag.sh <tag> [--require-head] [--require-version]
#       [--require-clean] [--require-notes] [--allow-lightweight]
#
# The tag must be an annotated tag. Signed tags are strongly recommended; a
# missing local public key only produces a warning, because CI checkout images
# do not normally carry release-manager keys.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$ROOT/scripts/release-common.sh"

TAG=""
REQUIRE_HEAD=0
REQUIRE_VERSION=0
REQUIRE_CLEAN=0
REQUIRE_NOTES=0
ALLOW_LIGHTWEIGHT=0

while [ "$#" -gt 0 ]; do
    case "$1" in
        --require-head) REQUIRE_HEAD=1 ;;
        --require-version) REQUIRE_VERSION=1 ;;
        --require-clean) REQUIRE_CLEAN=1 ;;
        --require-notes) REQUIRE_NOTES=1 ;;
        --allow-lightweight) ALLOW_LIGHTWEIGHT=1 ;;
        -h|--help)
            sed -n '2,12p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        -*)
            release_fail "unknown option: $1"
            ;;
        *)
            [ -z "$TAG" ] || release_fail "only one tag may be given"
            TAG="$1"
            ;;
    esac
    shift
done

[ -n "$TAG" ] || release_fail "usage: $0 <tag> [options]"
printf '%s' "$TAG" | grep -Eq '^(server-)?v[0-9]+\.[0-9]+\.[0-9]+([-.][0-9A-Za-z0-9.-]+)?$' \
    || release_fail "invalid release tag '$TAG'; expected v<client> or server-v<server>"

git -C "$ROOT" rev-parse -q --verify "refs/tags/$TAG" >/dev/null 2>&1 \
    || release_fail "tag '$TAG' does not exist locally"

TAG_TYPE="$(git -C "$ROOT" cat-file -t "refs/tags/$TAG")"
TAG_OBJECT="$(git -C "$ROOT" rev-parse "$TAG")"
TAG_COMMIT="$(git -C "$ROOT" rev-parse "$TAG^{commit}")"
HEAD_COMMIT="$(git -C "$ROOT" rev-parse HEAD)"

if [ "$TAG_TYPE" != "tag" ] && [ "$ALLOW_LIGHTWEIGHT" -eq 0 ]; then
    release_fail "tag '$TAG' is lightweight; create an annotated release tag (git tag -a)"
fi

if [ -n "${GITHUB_SHA:-}" ] && [ "$GITHUB_SHA" != "$TAG_OBJECT" ] && [ "$GITHUB_SHA" != "$TAG_COMMIT" ]; then
    release_fail "workflow SHA $GITHUB_SHA is neither tag object $TAG_OBJECT nor tag commit $TAG_COMMIT"
fi

if [ "$REQUIRE_HEAD" -eq 1 ] && [ "$HEAD_COMMIT" != "$TAG_COMMIT" ]; then
    release_fail "HEAD $HEAD_COMMIT does not match $TAG^{commit} $TAG_COMMIT"
fi

if [ "$REQUIRE_CLEAN" -eq 1 ]; then
    release_assert_clean_tree "$ROOT"
fi

if [ "$REQUIRE_VERSION" -eq 1 ]; then
    "$ROOT/scripts/check-version-consistency.sh" "$TAG"
fi

if [ "$REQUIRE_NOTES" -eq 1 ]; then
    case "$TAG" in
        server-v*)
            VERSION="${TAG#server-v}"
            NOTES="$ROOT/docs/release-notes/server-v$VERSION.md"
            ;;
        *)
            VERSION="${TAG#v}"
            NOTES="$ROOT/docs/release-notes/v$VERSION.md"
            ;;
    esac
    [ -s "$NOTES" ] \
        || release_fail "release notes are missing or empty: ${NOTES#"$ROOT/"}"
fi

if command -v git >/dev/null 2>&1; then
    if ! git -C "$ROOT" tag -v "$TAG" >/dev/null 2>&1; then
        printf 'warning: tag %s is not verifiably signed locally (missing key or unsigned tag)\n' "$TAG" >&2
    else
        printf 'tag signature verified: %s\n' "$TAG"
    fi
fi

printf 'release-tag OK: tag=%s commit=%s\n' "$TAG" "$TAG_COMMIT"
