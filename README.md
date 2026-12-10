<p align="center">
  <img src="Lucency-Melting-framed.png" width="128" alt="Syna logo" />
</p>

<h1 align="center">Syna</h1>

<p align="center">
  <strong>Self-hosted, end-to-end encrypted messaging for small circles.</strong>
</p>

<p align="center">
  <a href="https://syna.software">syna.software</a>
</p>

> **Pre-release security notice:** Syna is not externally audited. Its protocol
> and cryptography are still evolving. Do not use it for sensitive
> communications. The v1 Community release is intentionally unaudited and its
> macOS package is unsigned; an independent audit and Apple notarization are
> post-v1 work.
>
> **License:** Syna is source-available/semi-open. By cloning, building,
> installing, or using it you accept [LICENSE.md](LICENSE.md). Commercial use
> requires a separate license; see [COMMERCIAL_LICENSE.md](COMMERCIAL_LICENSE.md).

Syna is a messenger you can run yourself: one Android client, one Rust relay,
and a desktop server console. The source is developed in public on GitHub as a
**semi-open / source-available** project, and official builds are distributed
through **GitHub Releases**. There are no accounts, phone numbers, email
addresses, cloud APIs, or Google push dependencies.

The relay carries ciphertext and the metadata needed to route it. It does not
hold message plaintext or attachment keys.

---

## Why Syna

- **Self-hosted by design.** The relay is a single Rust binary backed by SQLite.
  No vendor account is required.
- **No account directory.** An identity is an Ed25519 key generated on the
  device. The Syna ID is derived from that key.
- **End-to-end encrypted.** 1:1 sessions use an X3DH-style handshake and a
  Double Ratchet-style session; groups use MLS (RFC 9420).
- **Small-circle friendly.** Invites, owner/admin roles, bans, 50+ member MLS
  groups, and clear server ownership transfer.
- **Single-device v1.** There is deliberately no multi-device linking and no
  account recovery. Losing the device means losing the identity.

## What works today

| Area | Capabilities |
| --- | --- |
| 1:1 messaging | Encrypted text, images, files, voice notes, read receipts, typing indicators, burn-after-reading, replies, edits, reactions, pins, drafts, forwarding, and local search |
| Groups | MLS groups with 50+ members, add/remove, owner/admin roles, owner transfer, invite links with owner/admin approval, verified system-event rows, local burn-after-reading, and group avatars |
| Safety and identity | QR contact exchange, safety-number verification, local nicknames, contact sharing, block/mute/archive, and key-change warnings |
| Relay operations | Signed nonce admission, invite codes, owner-managed bans and audit log, server-owner transfer, active-device limits, bounded group/blob storage, and hot backup/restore |
| Delivery | WebSocket mailbox events, foreground data-sync service, per-server grouped notifications, direct reply/mark-read/archive actions, and optional UnifiedPush wake delivery |
| Local storage | Keystore-encrypted SQLite state, message-level encrypted rows, encrypted attachments, streaming/resumable transfers, and safe cache cleanup |
| Desktop console | Server GUI for setup, TLS, logs, reachability, manual and scheduled local backups, verified restore, English/Simplified Chinese UI, and native DMG/MSI/DEB installers with the relay bundled |

The Android client also supports several saved servers with isolated state,
per-server notification routing, custom themes/wallpapers, six launcher-icon
choices, QR scanning, plain-text 1:1 export, and Android share-target intake.

## Architecture

```text
Android (Kotlin / Compose)
  └── Kotlin data layer
        └── Rust core via UniFFI
              ├── identity, X3DH-style handshake, ratchet
              ├── MLS groups and KeyPackages
              ├── ciphertext envelopes and local search
              └── encrypted state / attachment streams
                        │
                        │ HTTPS + TLS pinning, WebSocket events
                        ▼
                 syna-server (Rust)
                        ├── SQLite WAL relay state
                        ├── opaque envelopes and MLS group log
                        ├── blobs, avatars, TLS identity
                        └── bounded retention and audit records
```

The Server GUI supervises the relay locally. It never holds owner credentials
or message plaintext.

## Quick start

### Requirements

- Rust stable (see `rust-toolchain.toml`)
- JDK 17 and Android SDK/NDK for the Android client
- Gradle is provided through the wrapper

### Run a relay

```sh
cargo build --release -p syna-server
./target/release/syna-server
```

On first start the relay prints a one-time setup code. Claim it from the
Android client. See [deployment and reachability](docs/deployment.md) before
exposing a relay to the internet.

### Build the Android client

```sh
sh android/scripts/build-rust.sh
cd android
./gradlew :app:assembleDebug
```

The APK is written to `android/app/build/outputs/apk/debug/`. Release builds,
signing, and native-library requirements are documented in
[docs/release.md](docs/release.md).

### Use the Server GUI

```sh
cd server-gui
./gradlew run
```

The GUI can also produce a native installer bundle containing the relay. See
[Server GUI](docs/server-gui.md).

### Tests

```sh
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings

cd android
./gradlew :app:testDebugUnitTest :app:lintDebug
# optional real-SQLite recovery tests; use a dedicated test emulator/device
# (the connected task may uninstall the app and clear its private state)
./gradlew :app:connectedDebugAndroidTest

cd ../server-gui
./gradlew test
```

## Security model

- The relay is an **untrusted transport**. It sees routing metadata, public
  profiles, group membership, timing, sizes, and ciphertext, but not message
  plaintext or attachment keys.
- TLS is pinned. A certificate rotation for the same signed server identity
  requires an explicit old/new fingerprint review; a changed server identity is
  rejected.
- Server owner transfer is signed and audited. Group owner transfer and admin
  changes are signed group events, not relay policy.
- Backups are sealed by default into one authenticated archive (Argon2id →
  AES-256-GCM) with a separately authenticated manifest; the passphrase lives in
  a separate owner-only file. A warned `SYNA_BACKUP_UNENCRYPTED=1` opt-out still
  writes a plaintext tree, so keep the passphrase off the backup host. Syna never
  uploads backups.
- UnifiedPush delivers an opaque wake signal. It requires a compatible
  distributor app; without one, Syna falls back to WebSocket/REST delivery.
- Local state is encrypted with Android Keystore-backed keys. Message text is
  never written to plaintext storage.
- **There is no external audit, no account recovery, and no multi-device
  support in v1.** Self-hosting is recommended for users who need the strongest
  trust model.

## Status

Syna **v1 Community 0.1.7** is the current client release on
[GitHub Releases](https://github.com/Verlintas/Syna/releases/tag/v0.1.7):
self-hosted, single-device, end-to-end encrypted, and distributed outside the
app stores. v0.1.7 is a client-only release: the UI detail pass covers composer
layout, interaction feedback, theme/contrast and accessibility foundations, and
the relay stays on v0.1.6. The source is semi-open: the
server/protocol/documentation are open,
while the Android client and Rust core are source-available under their
respective licenses. The Android APK is self-signed; the desktop packages are
unsigned. v1 Community is **not externally audited** and is **not notarized by
Apple**.

The build is code-complete for the v1 Community scope. Follow-up verification
and post-v1 work:

- real-device smoke test and distributor/push end-to-end verification,
- independent security audit and Apple notarization,
- expanded protocol vectors and the Hardened items below.

Post-v1 / Hardened work is tracked separately:

- independent security audit and expanded protocol vectors,
- RFC 9266 TLS exporter and proxy-aware networking,
- atomically claimed one-time-prekey pool,
- message-level blind-index search and lazy conversation loading,
- encrypted off-host backup recipients (PQ-ready) and a passphrase rotation drill,
- real-device UnifiedPush distributor and encrypted-payload paths,
- localization, large-font, and TalkBack verification.

Current details and known deviations live in
[M1 implementation status](docs/m1-status.md); the product decisions are in
[the decision record](docs/00-decisions.md). Client/relay version pairs and the
upgrade matrix are in [the compatibility page](docs/compatibility.html).

## Repository layout

```text
core/        Rust protocol, cryptography, ratchet, MLS, state types
ffi/         UniFFI bridge for Android
server/      Rust relay, storage, TLS, backups, admin APIs
android/     Kotlin client, Compose UI, Android tests
server-gui/  Compose Desktop server console and installers
docs/        Protocol, threat model, decisions, reviews, operations
licenses/    License texts and component map
site/        Static landing page and commercial licensing page
scripts/     Release, security-review, and publishing helpers
icons/       Source artwork for launcher icons
```

## Documentation

- [Documentation index](docs/README.md)
- [Security status: what is protected and what is not](docs/security-status.md)
- [Claims policy](docs/security/claims-policy.md)
- [M0 decisions](docs/00-decisions.md) — the design source of truth
- [M1 implementation status](docs/m1-status.md) — shipped behavior and gaps
- [Protocol specification](docs/protocol.md)
- [Threat model](docs/threat-model.md)
- [Transport security](docs/transport.md)
- [Relay design](docs/server.md)
- [Deployment and reachability](docs/deployment.md)
- [Self-hosting runbook](docs/self-hosting.md)
- [Backup and restore](docs/backup.md)
- [MLS groups](docs/mls.md)
- [Group burn-after-reading](docs/group-burn.md)
- [Attachments and blob API](docs/attachments.md)
- [Release and signing](docs/release.md)
- [Changelog](CHANGELOG.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md)
- [Audit packet](docs/audit-packet.md)
- [Community release checklist](docs/community-release.md)
- [Server GUI](docs/server-gui.md)
- [Security reviews](docs/reviews/)
- [Roadmap](docs/roadmap.md)

## Contributing and licensing

Contribution requirements are in [CONTRIBUTING.md](CONTRIBUTING.md). Security
reports should follow [SECURITY.md](SECURITY.md); do not open a public issue for
a vulnerability.

Syna is a **semi-open / source-available** project. The server is
AGPL-3.0-only; protocol/test vectors are Apache-2.0; docs are CC BY 4.0; the
Android client/FFI/Server GUI use a source-available proprietary EULA (not OSI
open source), and the Rust core is dual-licensed AGPL-3.0-only **or** that EULA
so the AGPL server remains compliant. The license map is in [LICENSE.md](LICENSE.md),
with the current source-available EULA in
[licenses/Syna-Source-Available-1.0.md](licenses/Syna-Source-Available-1.0.md)
and the server text in [server/LICENSE](server/LICENSE). The client/core license
is governed by PRC law with exclusive jurisdiction in Beijing, China; commercial
licensing is at
[licensing@syna.software](mailto:licensing@syna.software). Counsel review is
recommended for your jurisdiction. Official builds are distributed through
GitHub Releases. Do not
redistribute modified builds or use the project commercially without permission.
