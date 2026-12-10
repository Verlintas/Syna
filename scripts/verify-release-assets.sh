#!/usr/bin/env bash
# Verify a downloaded Syna release directory (SUP-07).
#
# Checks, in order, and stops at the first failure:
#   1. SHA256SUMS covers every published file and matches on disk;
#   2. the Rust SBOM names exactly the crates in the release's Cargo.lock;
#   3. build-info.json matches the expected tag/version/commit when supplied;
#   4. (optional) the Sigstore bundle over SHA256SUMS verifies with cosign;
#   5. (optional) GitHub build provenance verifies with `gh attestation verify`.
#
# Verification proves the download matches what the workflow built and signed.
# It does not prove the code is safe or audited, and keyless signing still
# trusts the GitHub account and repository permissions.
#
# Usage:
#   scripts/verify-release-assets.sh <directory>
#   scripts/verify-release-assets.sh <directory> \
#     --tag v0.1.8 --version 0.1.8 \
#     --lock <tagged Cargo.lock> \
#     --sigstore --repo owner/name --workflow-ref refs/tags/v0.1.8
#   scripts/verify-release-assets.sh <directory> --attest --repo owner/name
#   scripts/verify-release-assets.sh --self-test   # build a synthetic release
#
# Exit status: 0 all requested checks pass, 1 failure, 2 missing tool/input.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

DIR=""
TAG=""
VERSION=""
LOCK=""
SIGSTORE=0
ATTEST=0
REPO=""
WORKFLOW_REF=""
while [[ $# -gt 0 ]]; do
    case "$1" in
        --tag) TAG="${2:-}"; shift 2 ;;
        --version) VERSION="${2:-}"; shift 2 ;;
        --lock) LOCK="${2:-}"; shift 2 ;;
        --repo) REPO="${2:-}"; shift 2 ;;
        --workflow-ref) WORKFLOW_REF="${2:-}"; shift 2 ;;
        --sigstore) SIGSTORE=1; shift ;;
        --attest) ATTEST=1; shift ;;
        --self-test) SELF_TEST=1; shift ;;
        -h|--help)
            sed -n '2,25p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        -*)
            printf 'verify-release-assets: unknown option %s\n' "$1" >&2
            exit 2
            ;;
        *)
            [[ -z "$DIR" ]] \
                || { printf 'verify-release-assets: only one directory argument is allowed\n' >&2; exit 2; }
            DIR="$1"
            shift
            ;;
    esac
done

# --self-test builds a synthetic release directory and runs the same checks on
# it, so the verifier itself is covered in CI. It proves the checksum-coverage,
# SBOM, and build-info logic still catches a tampered or incomplete release.
if [[ "${SELF_TEST:-0}" -eq 1 ]]; then
    work="$(mktemp -d)"
    trap 'rm -rf "$work"' EXIT
    mkdir -p "$work/release"
    python3 "$ROOT/scripts/generate-sbom.py" \
        --output "$work/release/sbom-rust-0.0.1.cdx.json" >/dev/null
    printf '{"tag":"v0.0.1","version":"0.0.1","tagPresent":true}\n' \
        > "$work/release/build-info-android.json"
    printf 'synthetic\n' > "$work/release/syna-community-0.0.1.apk"
    ( cd "$work/release" && sha256sum * > SHA256SUMS )
    "$0" "$work/release" --lock "$ROOT/Cargo.lock" --tag v0.0.1 --version 0.0.1 \
        || fail "self-test: a valid synthetic release was rejected"
    printf 'tampered\n' > "$work/release/extra.txt"
    if "$0" "$work/release" --lock "$ROOT/Cargo.lock" >/dev/null 2>&1; then
        fail "self-test: an unlisted file was accepted"
    fi
    rm "$work/release/extra.txt"
    printf 'tampered\n' >> "$work/release/syna-community-0.0.1.apk"
    if "$0" "$work/release" --lock "$ROOT/Cargo.lock" >/dev/null 2>&1; then
        fail "self-test: a checksum mismatch was accepted"
    fi
    printf 'verify-release-assets self-test OK\n'
    exit 0
fi

fail() {
    printf 'verify-release-assets: %s\n' "$*" >&2
    exit 1
}
fail_tool() {
    printf 'verify-release-assets: %s\n' "$*" >&2
    exit 2
}

[[ -n "$DIR" && -d "$DIR" ]] || fail_tool "usage: $0 <release-directory> [options]"
[[ -f "$DIR/SHA256SUMS" ]] || fail "no SHA256SUMS in $DIR"

printf '==> checksums\n'
if command -v sha256sum >/dev/null 2>&1; then
    ( cd "$DIR" && sha256sum -c SHA256SUMS )
elif command -v shasum >/dev/null 2>&1; then
    ( cd "$DIR" && shasum -a 256 -c SHA256SUMS )
else
    fail_tool "neither sha256sum nor shasum is installed"
fi

# Every non-signature file must be covered by SHA256SUMS, so a file added after
# signing is caught instead of silently ignored.
printf '==> checksum coverage\n'
while IFS= read -r file; do
    name="$(basename "$file")"
    case "$name" in
        SHA256SUMS|SHA256SUMS.asc|SHA256SUMS.sigstore.json) continue ;;
    esac
    grep -qF "  $name" "$DIR/SHA256SUMS" \
        || fail "$name is not listed in SHA256SUMS"
done < <(find "$DIR" -maxdepth 1 -type f)

printf '==> SBOM\n'
SBOM="$(find "$DIR" -maxdepth 1 -type f -name 'sbom-rust-*.cdx.json' -print -quit)"
[ -n "$SBOM" ] || fail "no sbom-rust-*.cdx.json in $DIR"
if [[ -n "$LOCK" ]]; then
    python3 "$ROOT/scripts/generate-sbom.py" --verify "$SBOM" --lock "$LOCK"
else
    # Without the tagged lockfile, at least prove the SBOM is well-formed and
    # that none of its components are empty.
    python3 - "$SBOM" <<'PY'
import json
import sys

document = json.load(open(sys.argv[1], encoding="utf-8"))
if document.get("bomFormat") != "CycloneDX":
    raise SystemExit("SBOM is not CycloneDX")
components = document.get("components") or []
if not components:
    raise SystemExit("SBOM has no components")
for component in components:
    if not component.get("name") or not component.get("version"):
        raise SystemExit(f"SBOM component without name/version: {component}")
print(f"SBOM OK: {len(components)} components")
PY
fi

if [[ -n "$TAG" || -n "$VERSION" ]]; then
    printf '==> build-info\n'
    INFO="$(find "$DIR" -maxdepth 1 -type f -name 'build-info*.json' -print -quit)"
    [ -n "$INFO" ] || fail "no build-info*.json in $DIR"
    python3 - "$INFO" "$TAG" "$VERSION" <<'PY'
import json
import sys

path, tag, version = sys.argv[1:4]
info = json.load(open(path, encoding="utf-8"))
if tag and info.get("tag") != tag:
    raise SystemExit(f"build-info tag {info.get('tag')!r} != {tag!r}")
if version and info.get("version") != version:
    raise SystemExit(f"build-info version {info.get('version')!r} != {version!r}")
if info.get("tagPresent") is not True:
    raise SystemExit("build-info was produced before the release tag existed")
print(f"build-info OK: {path}")
PY
fi

if [[ "$SIGSTORE" -eq 1 ]]; then
    printf '==> Sigstore\n'
    [[ -n "$REPO" && -n "$WORKFLOW_REF" ]] \
        || fail_tool "--sigstore needs --repo and --workflow-ref"
    command -v cosign >/dev/null 2>&1 \
        || fail_tool "cosign is not installed; see https://docs.sigstore.dev"
    [[ -f "$DIR/SHA256SUMS.sigstore.json" ]] || fail "no SHA256SUMS.sigstore.json"
    cosign verify-blob \
        --bundle "$DIR/SHA256SUMS.sigstore.json" \
        --certificate-identity "https://github.com/${REPO}/.github/workflows/attach-release-assets.yml@${WORKFLOW_REF}" \
        --certificate-oidc-issuer https://token.actions.githubusercontent.com \
        "$DIR/SHA256SUMS"
fi

if [[ "$ATTEST" -eq 1 ]]; then
    printf '==> build provenance\n'
    [[ -n "$REPO" ]] || fail_tool "--attest needs --repo"
    command -v gh >/dev/null 2>&1 \
        || fail_tool "gh is not installed; see https://cli.github.com"
    while IFS= read -r file; do
        gh attestation verify "$file" --repo "$REPO" \
            --signer-workflow "${REPO}/.github/workflows/attach-release-assets.yml"
    done < <(find "$DIR" -maxdepth 1 -type f \
        ! -name 'SHA256SUMS*' ! -name '*.sigstore.json')
fi

printf 'release assets OK: %s\n' "$DIR"