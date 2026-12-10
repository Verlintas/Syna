# Contributing

Syna is a security-first project. Read
[docs/00-decisions.md](docs/00-decisions.md) first; it is the single source of
truth for M0. If another document or a patch conflicts with it, the decisions
document wins until it is explicitly updated.

## Docs first

- Start product, protocol, server, and security changes in the relevant design
  document, not in code.
- Protocol changes require specification text and test vectors before
  implementation.
- Record durable architecture reversals in a new ADR under `docs/adr/`, and
  update the [documentation index](docs/README.md).
- Keep threat-model consequences explicit. If a change weakens a guarantee,
  say so.

## Licensing

- Syna is semi-open/source-available on GitHub. The server is AGPL-3.0-only;
  protocol/test vectors are Apache-2.0; docs are CC BY 4.0; the Android
  client/FFI/Server GUI use the source-available Syna EULA; the Rust core is
  dual-licensed AGPL-3.0-only or that EULA so the AGPL server is compliant.
- Read [LICENSE.md](LICENSE.md) and
  [docs/licensing.md](docs/licensing.md). The client/core EULA is the current
  source-available license; do not assume OSI open-source rights. The
  governing-law and commercial-contact fields still need completion.
- Do not add GPL or AGPL code to the source-available client/core. In
  particular, libsignal is not permitted. AGPL-compatible dependencies are
  acceptable only in the AGPL server.
- Do not copy code from another project unless its license is compatible with
  the component's license and the source/provenance is recorded.
- By submitting a contribution, you agree that it can be distributed under the
  component's license and grant the project the rights described in the EULA.
  Sign off commits with `git commit -s` under the [DCO](DCO). Only submit work
  you have the right to license.

## No secrets or sensitive data

- Never commit private keys, tokens, passwords, invite codes, signing material,
  personal data, or real message content.
- Use synthetic fixtures in tests and examples.
- Do not add plaintext logging of messages, identifiers, keys, or network
  metadata. Secrets must be zeroized and stored with restrictive permissions.

## Quality bar

Before opening a pull request, run:

```sh
cargo fmt --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

Also:

- keep the main branch buildable and testable;
- add tests for security-relevant behavior, including negative cases;
- avoid panics, unbounded queues, and blocking calls in network-facing paths;
- use timeouts, backpressure, idempotency, and graceful shutdown where
  relevant;
- update documentation when behavior or guarantees change;
- justify every new dependency and have its security and license reviewed. The
  M0 workspace deliberately has none.

## Supply chain rules

The full policy is [docs/security/supply-chain.md](docs/security/supply-chain.md).
The rules that apply to every pull request:

- **Run the audit.** `./scripts/supply-chain-audit.sh` (or at least
  `cargo audit` + `cargo deny check`) must pass. CI runs it as a required job.
- **No unmaintained crates.** `cargo deny` fails on unmaintained/unsound crates.
  Accepted advisories live only in
  [docs/security/advisory-exceptions.toml](docs/security/advisory-exceptions.toml)
  with a reason, an owner, and an expiry; edit that file and run
  `python3 scripts/supply-chain-policy.py --sync`.
- **Explain the lockfile diff.** A `Cargo.lock` change must say which crates
  moved and why. A new dependency needs its purpose, license, and maintenance
  status in the PR description.
- **Crypto crates are never a silent upgrade.** A bump of `openmls*`,
  `rustls*`, `aws-lc-rs`, `ed25519-dalek`, `x25519-dalek`,
  `curve25519-dalek`, `aes-gcm`, `chacha20poly1305`, `ml-kem`, `ml-dsa`,
  `libcrux-*`, or `hpke-rs*` needs a crypto reviewer and the relevant tests
  (TLS negotiation, MLS vectors, or protocol round-trips) in the same PR.
  Dependabot groups these separately; do not auto-merge them.
- **Respect the SLA.** High-severity advisories: 7 days. Critical or exploited:
  72 hours. Medium: 30 days. Low/unmaintained: 90 days. Details and the
  emergency-release path are in the supply-chain policy.
- **Regenerate the SBOM** when `Cargo.lock` changes:
  `python3 scripts/generate-sbom.py --output build/sbom/syna-rust.cdx.json`.
  CI fails if it is stale.
- **Do not pin a yanked version.** Fix forward or drop the dependency.
- **Do not add a second TLS/crypto stack.** OpenSSL, `native-tls`, `ring`-and-
  `aws-lc-rs` side by side, or a platform trust-all `TrustManager` are declined
  by `deny.toml`.

## Pull requests

Keep changes focused and explain the security impact. CI must pass. Do not
report vulnerabilities in a public pull request; follow
[SECURITY.md](SECURITY.md) instead.
