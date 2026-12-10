# Release transparency checklist

Status: per-release checklist (DOC-04). Every release publishes the same small
set of artifacts so a reviewer can reproduce and verify what shipped. This page
is the checklist; [`docs/release.md`](../release.md) is the full release process
and [`docs/community-release.md`](../community-release.md) is the v1 Community
path.

Publishing these artifacts is **not** an audit and not a security claim. It
makes the release checkable, not trustworthy by itself.

## 1. Artifacts required for every release

| Artifact | Produced by | Where it goes | Notes |
| --- | --- | --- | --- |
| `build-info.json` (per platform) | `scripts/generate-build-info.sh` | Release assets | Tag commit, client/relay versions, Rust/JDK/NDK/Gradle pins, `Cargo.lock` SHA-256, resolved crypto crates, action pins |
| Combined `SHA256SUMS` | `scripts/publish-github-release.sh` | Release assets | Covers every uploaded artifact |
| Sigstore bundle over `SHA256SUMS` | `attach-release-assets.yml` (`cosign`) | Release assets | Binds the checksum file to the workflow identity and tag |
| SBOM / dependency inventory | `scripts/security-inventory.py` (in-tree) and/or a CycloneDX/SPDX generator | Release assets and `docs/security/dependency-inventory.md` | Must match `Cargo.lock` and the Gradle graph |
| Known limitations | This checklist, `docs/security-status.md`, release notes | Release notes | Must state unaudited status and the current gaps |
| Native-library hashes | Release workflow | Release assets | `native-libs-sha256.txt` for the APK |

Android-only:

| Artifact | Notes |
| --- | --- |
| Signed APK + AAB | Self-signed for v1 Community; certificate SHA-256 recorded |
| `apksigner-verify.txt`, `aapt-badging.txt` | Evidence of signer and manifest |
| R8 mapping | Private, never published |

Relay / desktop-only:

| Artifact | Notes |
| --- | --- |
| DMG/MSI/DEB | Unsigned in v1 Community; per-platform checksums |
| Bundled relay binary | Version must equal `server/version.properties` |

## 2. Per-release checklist

- [ ] `./scripts/check-version-consistency.sh` passes.
- [ ] `./scripts/check-release-workflows.sh` passes.
- [ ] `./scripts/check-compatibility.sh` passes (generated page is current).
- [ ] `python3 scripts/security-inventory.py --check` passes.
- [ ] `python3 scripts/security-claims.py` passes.
- [ ] `python3 scripts/security-program.py --check` passes.
- [ ] `build-info.json` records the tag commit, both version numbers, the
      toolchain pins, and the `Cargo.lock` SHA-256.
- [ ] `SHA256SUMS` covers every uploaded file; the Sigstore bundle verifies with
      `cosign verify-blob --bundle ...`.
- [ ] The SBOM / dependency inventory matches `Cargo.lock`; no hand-edited
      package rows.
- [ ] The release notes state **unaudited**, the current known limitations, and
      any pair the compatibility checker marks partial.
- [ ] `docs/security-status.md` is still accurate for this release (the "known
      gaps" list has not silently shrunk).
- [ ] No secret, token, private key, mapping file, or user data is in any
      published artifact.
- [ ] The previous release and its checksums remain available for rollback.

## 3. Verification commands (for a reader of a release)

```sh
# Integrity of the download
sha256sum -c SHA256SUMS

# Provenance of the checksum file
cosign verify-blob \
  --bundle SHA256SUMS.sigstore.json \
  --certificate-identity-regexp 'https://github.com/Verlintas/Syna/.github/workflows/.*' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  SHA256SUMS

# APK signer and manifest (Android)
apksigner verify --print-certs syna-community-<version>.apk
aapt dump badging syna-community-<version>.apk
```

An equal SHA-256 after a rebuild is a bonus, not a reproducibility guarantee;
see `docs/release.md` §11.2.

## 4. What the bundle does and does not prove

- It binds the checksum file to the GitHub Actions workflow identity and tag.
- It does **not** prove the code is correct, audited, or free of backdoors.
- Keyless Sigstore still trusts the GitHub account and workflow; a compromised
  repository or account can produce a valid bundle.
- A self-hosted rebuild by a third party is the strongest independent check, and
  is not required to install.

## 5. Gaps in the current release process

Tracked as controls, not silently accepted:

- No committed SBOM generator; the inventory is generated from the lockfile
  (`SUP-02`, `BASE-01`).
- No build provenance attestation / SLSA level claim yet (`SUP-12`).
- No bit-for-bit reproducible APK guarantee (`SUP-03`).
- No external audit (`DOC-01`/`SECURITY.md`); this checklist must not be read as
  assurance.
