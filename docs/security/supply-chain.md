# Supply chain and release integrity (G1)

Status: policy and tooling, 2026-12-10. Syna is unaudited. This page defines how
dependency risk, update timing, and release integrity are handled; it is not a
claim that they are solved.

Machine state for these controls is
[`security/controls.toml`](controls.toml) (SUP-01..SUP-13). The gate definition
is in [`../security-program.md`](../security-program.md).

## 1. Required dependency checks

Two checks run as required CI jobs and are reproducible locally:

```sh
./scripts/supply-chain-audit.sh                 # cargo audit + cargo deny
cargo deny check                               # deny.toml only
python3 scripts/supply-chain-policy.py --check # exception list hygiene
```

- `cargo audit` fails on **vulnerable** and **unmaintained/unsound** crates.
- `cargo deny check` enforces `deny.toml`: advisories, banned crates (no second
  TLS stack, no unmaintained PEM parser), crates.io-only sources, licenses, and
  wildcard bans.
- Accepted advisories live only in
  [`advisory-exceptions.toml`](advisory-exceptions.toml), which is dated,
  owner-assigned, and expiring. `deny.toml`'s `ignore` block is generated from
  it; editing the block by hand fails `--check`.
- An expired exception, an exception for a crate no longer in `Cargo.lock`, or a
  stale generated block fails the build. Accepted risk cannot become permanent
  by neglect.
- A **new** advisory with no exception fails the build even if the crate is
  only a transitive dependency. That is deliberate: the exception needs a
  written mitigation first.

Local runs never pass silently. If `cargo-audit`, `cargo-deny`, or the advisory
database is unavailable, `scripts/supply-chain-audit.sh` exits non-zero and says
what to install.

## 2. Security upgrade SLA (SUP-04)

Tracked crates: `openmls` (+ `openmls_*`), `rustls`, `rustls-pki-types`,
`aws-lc-rs`, `ed25519-dalek`, `x25519-dalek`, `curve25519-dalek`, `aes-gcm`,
`chacha20poly1305`, `ml-kem`, `ml-dsa`, `libcrux-*`.

| Severity / kind | Target to a fixed release | Notes |
| --- | --- | --- |
| Critical or actively exploited (CVSS ≥ 9.0, known exploitation) | **72 hours** | Emergency release; may ship with the Android client alone if the relay is unaffected. |
| High (CVSS 7.0–8.9) | **7 days** | Or a dated exception with a mitigation if no fixed release exists. |
| Medium (CVSS 4.0–6.9) | **30 days** | |
| Low / unmaintained / informational | **90 days** | Unmaintained means "replace the crate", not "wait". |
| Yanked version | **Immediately** | Fix forward or drop the dependency; do not keep a yanked pin. |

Rules that go with the windows:

- **Crypto crates are never auto-merged.** See §5.
- An exception is only valid with a written mitigation and an expiry
  (`advisory-exceptions.toml`); the expiry is the SLA clock.
- If the upstream fix requires a stack bump (for example OpenMLS 0.10.x), the
  clock still runs: land the bump or record an explicit, dated waiver.
- An emergency release still runs CI, `supply-chain-audit.sh`, and the tag
  provenance checks. "Emergency" shortens review time; it does not remove the
  audit or the signed tag.
- The person who opens the upgrade PR is named as `owner` on the exception it
  closes, and removes the exception in the same PR.

## 3. Lockfile diff rule

`Cargo.lock` changes are reviewed, not ignored:

- The PR must say **which crates changed and why**. A lockfile diff with no
  explanation is sent back.
- A version bump of a tracked crypto crate needs a reviewer from the
  crypto-review group (or a maintainer acting as one) and the CI test runs
  listed in the control.
- A **new** dependency needs: purpose, license, maintenance status, and why an
  existing crate cannot do the job. The M0 rule "justify every new dependency"
  still applies.
- A removed dependency needs no ceremony, but if it removes an advisory
  exception, deleting the exception is part of the same PR.
- Regenerate the SBOM (`scripts/generate-sbom.py --output`) in the same PR; CI
  fails otherwise.

## 4. Update automation (SUP-10)

[`.github/dependabot.yml`](../../.github/dependabot.yml) opens grouped PRs:

- **`crypto`** — tracked crates above, one PR at a time, no auto-merge, manual
  review required. This is the "no silent crypto upgrade" split.
- **`rust-runtime`** — non-crypto runtime crates.
- **`rust-build`** — build/dev tooling.
- **`github-actions`** — pinned action SHAs.
- **`gradle`** — Android and Server GUI dependencies.

Dependabot only opens PRs; the required CI jobs (including
`supply-chain-audit.sh`) decide whether they can merge. Auto-merge is disabled
for `crypto`, and version updates for tracked crypto crates are pinned to the
same major unless the PR says otherwise.

## 5. Release key protection (SUP-05)

Current state: the Android signing keystore is supplied to CI through the
protected `release` environment (`SYNA_KEYSTORE_BASE64`, passwords, alias) and
is never committed; the expected certificate fingerprint is pinned in
`scripts/android-release-signing-cert.sha256`. The desktop installers are
**unsigned** on macOS and Windows in the Community track.

Target state, and the blocker for each:

| Item | Target | Blocker |
| --- | --- | --- |
| Android signing key | Offline or HSM-held, split custody, documented rotation | Owner action: no HSM is provisioned. The current key lives with the project owner. |
| New Android signing key | A new key is a **new app identity**; users must uninstall/reinstall | Product decision; not scheduled |
| Server/release signing key | Offline or HSM, rotation plan | Owner action |
| Compromise runbook | Covered by BKP-04, not this gate | BKP-04 is `planned` |

Do not describe the current key handling as "HSM-protected" or "split custody".
It is a GitHub environment secret, which is better than a committed key and
worse than an HSM.

## 6. Platform signing (SUP-06)

- **macOS:** the DMG is unsigned and unnotarized in the Community track.
  Notarization needs an Apple Developer ID certificate and an App Store Connect
  API key, neither of which exists in this repository. Gatekeeper behaviour and
  the right-click-Open workaround are documented in
  [`../release.md`](../release.md).
- **Windows:** the MSI is unsigned; Authenticode needs a code-signing
  certificate.
- When those secrets exist, the release workflow can gate the notarization and
  signing steps on them. Until then the honest statement is "unsigned
  installer, verify the SHA-256 and the Sigstore signature over `SHA256SUMS`".

## 7. Verification UX (SUP-07)

Every release publishes a `SHA256SUMS` file, a Sigstore bundle over it, and
build provenance attestations. A user can verify without trusting the download
page:

```sh
# 1. checksum
sha256sum -c SHA256SUMS

# 2. Sigstore signature over the checksum file
cosign verify-blob \
  --bundle SHA256SUMS.sigstore.json \
  --certificate-identity "https://github.com/<owner>/<repo>/.github/workflows/attach-release-assets.yml@refs/tags/<tag>" \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  SHA256SUMS

# 3. build provenance
gh attestation verify <asset> \
  --repo <owner>/<repo> \
  --signer-workflow <owner>/<repo>/.github/workflows/attach-release-assets.yml
```

Verification **does not** prove the code is safe or audited. Keyless Sigstore
and GitHub attestations trust the GitHub account, the repository permissions,
and the workflow definition at the tagged commit. A compromised maintainer
account can sign a malicious release. Treat the workflow file and the tag
history as part of the trust root.

The automated verifier is the attach workflow itself: it verifies the
downloaded checksums, `build-info.json`, the SBOM, the APK certificate, and its
own attestation before it creates a draft. There is no separate end-user CLI
yet; the commands above are the documented path.

## 8. Reproducible builds (SUP-03)

`scripts/reproducible-build.sh` pins the inputs it can (commit-time
`SOURCE_DATE_EPOCH`, `CARGO_INCREMENTAL=0`, `--remap-path-prefix`). Bit-for-bit
reproducibility is **not** claimed: Gradle packaging, installer tooling, and the
host C compiler used by `aws-lc-rs` remain inputs. The known list is in
[`../release.md`](../release.md#112-reproducible-build-expectations). A
two-clean-build comparison is the acceptance test, and it is not automated yet.