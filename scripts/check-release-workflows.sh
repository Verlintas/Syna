#!/usr/bin/env bash
# Enforces the checked-in release workflow policy.
#
# - every third-party action is pinned to a full 40-character commit SHA;
# - release uploads never clobber and never publish a non-draft release;
# - R8 mapping files are not uploaded as public workflow artifacts;
# - release jobs use the protected release environment and tag/version guards;
# - toolchain and Gradle wrapper inputs are pinned;
# - the security policy is not a placeholder.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
fail() {
    printf 'release-workflow policy error: %s\n' "$*" >&2
    exit 1
}

shopt -s nullglob
WORKFLOWS=("$ROOT"/.github/workflows/*.yml)
[ "${#WORKFLOWS[@]}" -gt 0 ] || fail "no workflows found"

for workflow in "${WORKFLOWS[@]}"; do
    if grep -q -- '--clobber' "$workflow"; then
        fail "$(basename "$workflow") uses --clobber; published/draft assets must never be overwritten"
    fi
    if grep -qi 'mapping\.txt' "$workflow"; then
        fail "$(basename "$workflow") references mapping.txt; R8 mapping is private release material"
    fi
    while IFS= read -r line; do
        uses="$(printf '%s\n' "$line" | sed -E 's/^[[:space:]]*uses:[[:space:]]*//; s/[[:space:]]*#.*$//; s/[[:space:]]*$//')"
        case "$uses" in
            ./*) continue ;;
        esac
        if ! printf '%s' "$uses" | grep -Eq '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+@[0-9a-f]{40}$'; then
            fail "$(basename "$workflow") has an action that is not pinned to a commit SHA: $uses"
        fi
    done < <(grep -E '^[[:space:]]*uses:' "$workflow" || true)
done

ANDROID="$ROOT/.github/workflows/android-release.yml"
ATTACH="$ROOT/.github/workflows/attach-release-assets.yml"
DESKTOP="$ROOT/.github/workflows/server-gui-release.yml"
CI="$ROOT/.github/workflows/ci.yml"

CACHE_ACTION='actions/cache@5a3ec84eff668545956fd18022155c47e93e2684 # v4.2.3'
NDK_URL='https://dl.google.com/android/repository/android-ndk-r27-linux.zip'
NDK_SHA1='5e5cd517bdb98d7e0faf2c494a3041291e71bdcc'
CACHE_KEY='android-ndk-27.0.12077973-${{ runner.os }}'

for workflow in "$CI" "$ANDROID"; do
    grep -Fq "$CACHE_ACTION" "$workflow" \
        || fail "$(basename "$workflow") must cache the pinned NDK with the verified actions/cache pin"
    grep -Fq "$CACHE_KEY" "$workflow" \
        || fail "$(basename "$workflow") must use the pinned NDK cache key"
    grep -q 'source.properties' "$workflow" \
        || fail "$(basename "$workflow") must validate the downloaded NDK source.properties"
    grep -Fq 'Pkg\.Revision' "$workflow" \
        || fail "$(basename "$workflow") must compare Pkg.Revision to NDK_VERSION"
    grep -q 'is incomplete' "$workflow" \
        || fail "$(basename "$workflow") must fail clearly on an incomplete NDK install"
    grep -Fq "$NDK_URL" "$workflow" \
        || fail "$(basename "$workflow") must download the pinned Android NDK archive"
    grep -Fq "$NDK_SHA1" "$workflow" \
        || fail "$(basename "$workflow") must verify the pinned Android NDK SHA-1"
    grep -q 'sha1sum' "$workflow" \
        || fail "$(basename "$workflow") must verify the NDK archive checksum"
done
[ "$(grep -Fc "$NDK_URL" "$ANDROID")" -ge 2 ] \
    || fail "android-release.yml must install the pinned NDK in both unsigned and signed jobs"
if grep -q 'sdkmanager' "$CI" "$ANDROID"; then
    fail "Android CI/release workflows must not rely on sdkmanager for the pinned NDK"
fi

for workflow in "$ANDROID" "$DESKTOP"; do
    [ "$(grep -c 'Restore annotated tag ref after checkout' "$workflow")" -ge 2 ] \
        || fail "$(basename "$workflow") must restore the annotated tag in both the provenance and packaging/signing jobs"
    grep -q 'git fetch --force origin' "$workflow" \
        || fail "$(basename "$workflow") must restore the remote tag ref after checkout"
    grep -Fq 'refs/tags/${TAG}:refs/tags/${TAG}' "$workflow" \
        || fail "$(basename "$workflow") must force-fetch the annotated tag object"
    grep -Fq 'git cat-file -t "refs/tags/${TAG}"' "$workflow" \
        || fail "$(basename "$workflow") must assert the restored tag object type is 'tag'"
    grep -Fq "if: startsWith(github.ref, 'refs/tags/')" "$workflow" \
        || fail "$(basename "$workflow") must restore the tag object only for tag refs"
done
grep -A3 'name: Re-verify the release tag in the signing job' "$ANDROID" \
    | grep -q 'shell: bash' \
    || fail "android-release.yml must run the signing-job tag re-verification with bash"
grep -A3 'name: Re-verify the release tag in the packaging job' "$DESKTOP" \
    | grep -q 'shell: bash' \
    || fail "server-gui-release.yml must run the packaging-job tag re-verification with bash"

grep -Eq 'environment: release|name: release' "$ANDROID" \
    || fail "android-release.yml must put signing jobs behind the release environment"
grep -q 'verify-release-tag.sh' "$ANDROID" \
    || fail "android-release.yml must verify the tag and version before signing"
grep -q 'verify-apk-release.sh' "$ANDROID" \
    || fail "android-release.yml must verify the APK certificate and version"
grep -q -- '--no-build-cache' "$ANDROID" \
    || fail "android-release.yml must disable the Gradle build cache"

grep -q 'isDraft' "$ATTACH" \
    || fail "attach-release-assets.yml must refuse to modify a published release"
grep -q 'head_sha' "$ATTACH" \
    || fail "attach-release-assets.yml must verify run head commits"
grep -q -- '--draft' "$ATTACH" \
    || fail "attach-release-assets.yml must create drafts only"
grep -q 'cosign' "$ATTACH" \
    || fail "attach-release-assets.yml must publish a Sigstore signature over SHA256SUMS"
grep -q 'actions/attest-build-provenance@' "$ATTACH" \
    || fail "attach-release-assets.yml must publish build provenance attestations (SUP-12)"
grep -q 'gh attestation verify' "$ATTACH" \
    || fail "attach-release-assets.yml must verify its own build provenance attestation"
grep -q 'attestations: write' "$ATTACH" \
    || fail "attach-release-assets.yml must grant attestations: write for provenance"
grep -q 'generate-sbom.py' "$ATTACH" \
    || fail "attach-release-assets.yml must verify the release SBOM against the tag lockfile"
grep -Eq 'environment: release|name: release' "$ATTACH" \
    || fail "attach-release-assets.yml must run behind the protected release environment"
grep -q 'id-token: write' "$ATTACH" \
    || fail "attach-release-assets.yml must request an OIDC token for Sigstore"

# SUP-01/SUP-08/SUP-02: dependency audit and SBOM are required CI jobs.
grep -q 'name: Supply chain audit' "$CI" \
    || fail "ci.yml must expose a required supply-chain audit job"
grep -q 'scripts/supply-chain-audit.sh' "$CI" \
    || fail "the supply-chain job must run scripts/supply-chain-audit.sh"
grep -q 'cargo install cargo-audit --locked' "$CI" \
    || fail "the supply-chain job must install cargo-audit"
grep -q 'cargo install cargo-deny --locked' "$CI" \
    || fail "the supply-chain job must install cargo-deny"
[ -f "$ROOT/deny.toml" ] \
    || fail "deny.toml is missing; cargo-deny has no policy"
grep -q 'generate-sbom.py' "$CI" \
    || fail "ci.yml must regenerate the SBOM and check it is reproducible"
grep -q 'verify-release-assets.sh --self-test' "$CI" \
    || fail "ci.yml must self-test the release asset verifier"
grep -q 'generate-sbom.py' "$ANDROID" \
    || fail "android-release.yml must attach the Rust SBOM to the signed stage"
grep -q 'generate-sbom.py' "$DESKTOP" \
    || fail "server-gui-release.yml must attach the Rust SBOM to the installer stage"

# SUP-09: fuzz smoke workflow with pinned action SHAs and bounded runs.
FUZZ="$ROOT/.github/workflows/fuzz.yml"
[ -f "$FUZZ" ] || fail "fuzz.yml smoke workflow is missing"
grep -q 'cargo fuzz run' "$FUZZ" \
    || fail "fuzz.yml must actually run cargo fuzz"
grep -q 'max_total_time' "$FUZZ" \
    || fail "fuzz.yml must bound each target's run time"
grep -Eq 'fuzz/corpus|fuzz-artifacts' "$FUZZ" \
    || fail "fuzz.yml must upload corpus/crash artifacts"

# SUP-10: update automation must keep crypto crates in their own group.
DEPENDABOT="$ROOT/.github/dependabot.yml"
[ -f "$DEPENDABOT" ] || fail "dependabot.yml is missing"
grep -q 'crypto:' "$DEPENDABOT" \
    || fail "dependabot.yml must group crypto crates separately (no silent crypto upgrade)"
grep -q 'manual-review' "$DEPENDABOT" \
    || fail "dependabot.yml must label crypto updates for manual review"

# SUP-03/SUP-07: reproducibility helper and the release verifier must exist.
[ -x "$ROOT/scripts/reproducible-build.sh" ] \
    || fail "scripts/reproducible-build.sh is missing or not executable"
[ -x "$ROOT/scripts/verify-release-assets.sh" ] \
    || fail "scripts/verify-release-assets.sh is missing or not executable"

grep -q 'cargo test --locked' "$DESKTOP" \
    || fail "server-gui-release.yml must run cargo tests with --locked"
grep -q 'cargo build --release --locked' "$DESKTOP" \
    || fail "server-gui-release.yml must build the relay with --locked"
grep -q 'gradlew test' "$DESKTOP" \
    || fail "server-gui-release.yml must run Gradle tests before packaging"
grep -A2 'name: Run Server GUI tests' "$DESKTOP" | grep -q "if: runner.os != 'Windows'" \
    || fail "server-gui-release.yml must skip the POSIX-specific Server GUI tests on Windows"
for step in \
    'Install pinned Rust toolchain' \
    'Run Rust tests with locked dependencies' \
    'Build relay binary with locked dependencies'; do
    grep -A2 "name: $step" "$DESKTOP" | grep -q 'shell: bash' \
        || fail "server-gui-release.yml step '$step' must use shell: bash"
done
grep -q 'packageReleaseDmg' "$DESKTOP" \
    || fail "server-gui-release.yml must package the Release DMG"
grep -q 'packageReleaseMsi' "$DESKTOP" \
    || fail "server-gui-release.yml must package the Release MSI"
grep -q 'packageReleaseDeb' "$DESKTOP" \
    || fail "server-gui-release.yml must package the Release DEB"
grep -q 'main-release' "$DESKTOP" \
    || fail "server-gui-release.yml must use main-release artifacts"
if grep -Eq 'gradle_task: package(Dmg|Msi|Deb)$' "$DESKTOP"; then
    fail "server-gui-release.yml still uses debug packageDmg/packageMsi/packageDeb tasks"
fi

for wrapper in \
    "$ROOT/android/gradle/wrapper/gradle-wrapper.properties" \
    "$ROOT/server-gui/gradle/wrapper/gradle-wrapper.properties"; do
    grep -Eq '^distributionSha256Sum=[0-9a-f]{64}$' "$wrapper" \
        || fail "$(basename "$(dirname "$(dirname "$wrapper")")") Gradle wrapper has no distributionSha256Sum"
done

grep -Eq '^channel = "[0-9]+\.[0-9]+\.[0-9]+"$' "$ROOT/rust-toolchain.toml" \
    || fail "rust-toolchain.toml must pin an exact Rust version"

[ -s "$ROOT/scripts/android-release-signing-cert.sha256" ] \
    || fail "the expected APK signing certificate fingerprint is missing"

if grep -qi 'placeholder policy' "$ROOT/SECURITY.md"; then
    fail "SECURITY.md still contains the placeholder policy"
fi

[ -f "$ROOT/site/wrangler.toml" ] || fail "site/wrangler.toml is missing"
[ -f "$ROOT/site/.assetsignore" ] || fail "site/.assetsignore is missing"

printf 'release-workflow policy OK (%d workflows)\n' "${#WORKFLOWS[@]}"
