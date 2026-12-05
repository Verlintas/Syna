# Security Policy

Last reviewed: 2026-12-05.

## Project status

Syna is pre-release and has not been independently audited. The M1 tree contains
a real cryptographic core, a relay with TLS certificate pinning, an Android
client, and a server GUI. Internal reviews and protocol known-answer tests exist,
but they are not a substitute for an external audit. The **v1 Community** release
is intentionally unaudited: Android is self-signed and the macOS package is
unsigned/not notarized. Do not use it for real or sensitive communications, and
do not treat any current behavior as a security guarantee. Known deviations and
remediation status are recorded in [docs/m1-status.md](docs/m1-status.md) and
the [security review index](docs/reviews/). External audit and notarization are
post-v1/hardened work.

**v0.1.1 is withdrawn for security-sensitive use.** The published v0.1.1
binaries were rebuilt from post-tag commits and do not correspond to source tag
`v0.1.1` (tag commit `f7c7522`, `versionCode` 2; published APK `versionCode` 3
from `e186a5f`; MSI/DEB from `8935737`). Do not use v0.1.1 for groups with
untrusted members. See the
[v0.1.1 advisory](docs/release-notes/v0.1.1.md) and
[release process](docs/release.md). v0.1.3 is built from tag `v0.1.3` by the
tag-aware release workflows and remains unaudited; see the
[v0.1.3 release notes](docs/release-notes/v0.1.3.md). v0.1.2 has a
bottom-navigation/Archived-chats layout regression and is superseded by v0.1.3
for UI use; its provenance record remains in the
[v0.1.2 release notes](docs/release-notes/v0.1.2.md).

The design acknowledges that the server sees metadata even though message
content is end-to-end encrypted. See the
[threat model](docs/threat-model.md) and
[M0 decisions](docs/00-decisions.md).

## Reporting a vulnerability

Please do not open a public issue for a suspected vulnerability.

**Primary channel: GitHub private vulnerability reporting.**

Open a private advisory here:

<https://github.com/Verlintas/Syna/security/advisories/new>

You can also use the repository's **Security** tab and choose **Report a
vulnerability**. This is a private GitHub advisory visible only to the
maintainers and the reporter until coordinated disclosure.

If the **Report a vulnerability** button is not available, the repository owner
has not enabled private vulnerability reporting yet. In that case:

- do **not** open a public issue or paste exploit details into a discussion;
- use the private channel through which you received the build, if one exists;
- otherwise wait until the advisory channel is enabled and announced with the
  next release.

No security email address is currently published or monitored. Do not send
vulnerability reports to `licensing@syna.software`; it is a licensing contact,
not a security channel. This policy will name a dedicated security mailbox or
public key here only after that channel is actually monitored.

Please include:

- affected version or commit;
- platform and build variant;
- impact and the security property at risk;
- reproduction steps or a proof of concept, using synthetic data;
- whether identity keys, message content, or metadata may be exposed;
- any suggested fix or mitigation.

**Maintainer enablement (repository owner action):** in GitHub, open
**Settings → Code security → Private vulnerability reporting** and enable it.
Then verify that the Security tab shows **Report a vulnerability** while signed
out of a maintainer account. Also enable notifications for security advisories
so a report is not missed. The repository workflow policy checks that this file
does not contain the old placeholder text, but only the owner can enable the
GitHub feature.

## Scope

Reports are especially useful for:

- the Rust core, protocol implementation, and cryptographic boundaries;
- the Rust server, its admin API, storage, backup, and authentication;
- the Android client and Compose Desktop server GUI;
- build, release, and update integrity;
- dependency and supply-chain issues;
- documentation that promises a guarantee the code does not provide.

Lost devices, forgotten identities, and the absence of recovery are deliberate
v1 product decisions, not vulnerabilities
([ADR 0003](docs/adr/0003-identity-no-recovery.md)). Reports about metadata
visible to a self-hosted operator should reference the threat model's stated
boundaries.

## Release and artifact integrity

- Published SHA-256 checksums protect integrity in transit. A checksum is not an
  origin proof by itself: whoever can replace the download can usually replace
  the checksum too.
- CI releases sign the combined `SHA256SUMS` with Sigstore keyless signing; the
  `SHA256SUMS.sigstore.json` bundle binds the checksums to the
  `attach-release-assets.yml` workflow identity and the release tag. Verify the
  certificate identity and OIDC issuer as described in
  [docs/release.md](docs/release.md).
- The Android APK signing certificate SHA-256 is public and committed at
  [scripts/android-release-signing-cert.sha256](scripts/android-release-signing-cert.sha256).
  The private signing key is never in this repository.
- The v0.1.1 assets do not carry that provenance and are withdrawn for
  security-sensitive use.

## Disclosure and bounties

There is no bug bounty and no audit claim. Please allow time for a fix and
coordinated disclosure before publishing details. Good-faith research on your
own test instance is welcome; do not test against other people's servers or
data.
