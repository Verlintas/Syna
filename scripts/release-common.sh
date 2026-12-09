#!/usr/bin/env bash
# Shared helpers for Syna release scripts. Source this file; do not execute it.

release_fail() {
    printf 'error: %s\n' "$*" >&2
    exit 1
}

release_note() {
    printf '%s\n' "$*"
}

release_root() {
    local candidate="${SYNA_REPO_ROOT:-$(pwd)}"
    git -C "$candidate" rev-parse --show-toplevel 2>/dev/null || printf '%s\n' "$candidate"
}

release_properties_file() {
    printf '%s/android/gradle.properties\n' "${1:-$(release_root)}"
}

release_version_name() {
    local root="${1:-$(release_root)}"
    local value
    value="$(sed -n 's/^syna\.versionName[[:space:]]*=[[:space:]]*//p' \
        "$(release_properties_file "$root")" | tail -n 1 | tr -d '\r' | xargs)"
    [ -n "$value" ] || release_fail "syna.versionName is missing from android/gradle.properties"
    printf '%s\n' "$value"
}

release_version_code() {
    local root="${1:-$(release_root)}"
    local value
    value="$(sed -n 's/^syna\.versionCode[[:space:]]*=[[:space:]]*//p' \
        "$(release_properties_file "$root")" | tail -n 1 | tr -d '\r' | xargs)"
    case "$value" in
        ''|*[!0-9]*) release_fail "syna.versionCode must be a positive integer in android/gradle.properties" ;;
    esac
    [ "$value" -gt 0 ] || release_fail "syna.versionCode must be greater than zero"
    printf '%s\n' "$value"
}

release_server_properties_file() {
    printf '%s/server/version.properties\n' "${1:-$(release_root)}"
}

release_server_version_name() {
    local root="${1:-$(release_root)}"
    local value
    value="$(sed -n 's/^syna\.server\.versionName[[:space:]]*=[[:space:]]*//p' \
        "$(release_server_properties_file "$root")" | tail -n 1 | tr -d '\r' | xargs)"
    [ -n "$value" ] || release_fail "syna.server.versionName is missing from server/version.properties"
    printf '%s\n' "$value"
}

release_server_version_code() {
    local root="${1:-$(release_root)}"
    local value
    value="$(sed -n 's/^syna\.server\.versionCode[[:space:]]*=[[:space:]]*//p' \
        "$(release_server_properties_file "$root")" | tail -n 1 | tr -d '\r' | xargs)"
    case "$value" in
        ''|*[!0-9]*) release_fail "syna.server.versionCode must be a positive integer in server/version.properties" ;;
    esac
    [ "$value" -gt 0 ] || release_fail "syna.server.versionCode must be greater than zero"
    printf '%s\n' "$value"
}

release_sha256_file() {
    if command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | awk '{print $1}'
    elif command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        openssl dgst -sha256 "$1" | awk '{print $NF}'
    fi
}

release_sha256_stdin() {
    if command -v shasum >/dev/null 2>&1; then
        shasum -a 256 | awk '{print $1}'
    elif command -v sha256sum >/dev/null 2>&1; then
        sha256sum | awk '{print $1}'
    else
        openssl dgst -sha256 | awk '{print $NF}'
    fi
}

release_normalize_sha256() {
    tr -d '[:space:]:' | tr 'A-F' 'a-f'
}

release_sdk_dir() {
    local root="${1:-$(release_root)}"
    local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [ -z "$sdk" ] && [ -f "$root/android/local.properties" ]; then
        sdk="$(sed -n 's/^sdk\.dir=//p' "$root/android/local.properties" | tail -n 1)"
    fi
    printf '%s\n' "$sdk"
}

release_find_android_tool() {
    local tool_name="$1"
    local root="${2:-$(release_root)}"
    local sdk candidate
    local matches=()
    sdk="$(release_sdk_dir "$root")"
    [ -n "$sdk" ] || return 1
    for candidate in "$sdk"/build-tools/*/"$tool_name"; do
        if [ -x "$candidate" ]; then
            matches+=("$candidate")
        fi
    done
    [ "${#matches[@]}" -gt 0 ] || return 1
    if printf '1\n2\n' | sort -V >/dev/null 2>&1; then
        printf '%s\n' "${matches[@]}" | sort -V | tail -n 1
    else
        printf '%s\n' "${matches[@]}" | sort | tail -n 1
    fi
}

release_require_android_tool() {
    local tool_name="$1"
    local label="$2"
    local override="${3:-}"
    local root="${4:-$(release_root)}"
    local tool=""
    if [ -n "$override" ]; then
        [ -x "$override" ] || release_fail "$label override is not executable: $override"
        tool="$override"
    else
        tool="$(release_find_android_tool "$tool_name" "$root" || true)"
    fi
    [ -n "$tool" ] || release_fail \
        "$label not found. Install Android build-tools 36 and set ANDROID_HOME (or ANDROID_SDK_ROOT)."
    printf '%s\n' "$tool"
}

release_require_command() {
    command -v "$1" >/dev/null 2>&1 || release_fail "$2"
}

release_assert_clean_tree() {
    local status
    status="$(git -C "$1" status --porcelain=v1 2>/dev/null || true)"
    [ -z "$status" ] || {
        printf '%s\n' "$status" | sed -n '1,20p' >&2
        release_fail "Git working tree is not clean; release verification requires the tagged tree"
    }
}

release_assert_tagged_head() {
    local root="$1"
    local tag="$2"
    local tag_commit head_commit
    tag_commit="$(git -C "$root" rev-parse -q --verify "$tag^{commit}" 2>/dev/null || true)"
    head_commit="$(git -C "$root" rev-parse -q --verify HEAD 2>/dev/null || true)"
    [ -n "$tag_commit" ] || release_fail "tag '$tag' does not exist locally"
    [ -n "$head_commit" ] || release_fail "HEAD is not a commit"
    [ "$tag_commit" = "$head_commit" ] || release_fail \
        "tag '$tag' points at $tag_commit, but HEAD is $head_commit. Build artifacts only from the tagged commit."
    printf '%s\n' "$tag_commit"
}
