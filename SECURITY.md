# Security Policy

## Project status

Syna is pre-release and has not been independently audited. The M1 tree contains
a real cryptographic core, a relay with TLS 1.3 certificate pinning, an Android
client, and a server GUI. Internal reviews and protocol known-answer tests exist,
but they are not a substitute for an external audit. The **v1 Community** release
is intentionally unaudited: Android is self-signed and the macOS package is
unsigned/not notarized. Do not use it for real or sensitive communications, and
do not treat any current behavior as a security guarantee. Known deviations and
remediation status are recorded in [docs/m1-status.md](docs/m1-status.md) and
the [security review index](docs/reviews/). External audit and notarization are
post-v1/hardened work.

The design acknowledges that the server sees metadata even though message
content is end-to-end encrypted. See the
[threat model](docs/threat-model.md) and
[M0 decisions](docs/00-decisions.md).

## Reporting a vulnerability

Please do not open a public issue for a suspected vulnerability.

- **Preferred:** use GitHub private vulnerability reporting ("Report a
  vulnerability" under the Security tab) once it is enabled for this
  repository.
- **If that is unavailable:** contact the maintainer through the private
  channel used to provide your build. Do not include secrets or real message
  content in the first message.

This is a placeholder policy. A monitored security contact and, if practical,
a public key will be published before the first public release.

Please include:

- affected version or commit;
- platform and build variant;
- impact and the security property at risk;
- reproduction steps or a proof of concept, using synthetic data;
- whether identity keys, message content, or metadata may be exposed;
- any suggested fix or mitigation.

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

## Disclosure and bounties

There is no bug bounty and no audit claim. Please allow time for a fix and
coordinated disclosure before publishing details. Good-faith research on your
own test instance is welcome; do not test against other people's servers or
data.
