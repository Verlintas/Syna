# Changelog

All notable changes to Syna are recorded here. Syna is **source-available /
semi-open**, not OSI open source; see [LICENSE.md](LICENSE.md) and
[docs/licensing.md](docs/licensing.md) for component licenses.

The v1 line is the **Community** release track: official builds are distributed
through GitHub Releases, the Android APK is self-signed by the operator, and the
desktop packages are unsigned. v1 Community is **not externally audited** and
macOS is **not notarized**. See [SECURITY.md](SECURITY.md) and the
[audit packet](docs/audit-packet.md) before relying on a build.

## 0.1.3 — 2026-12-05

`syna.versionName=0.1.3`, `syna.versionCode=5`, tag `v0.1.3`. This is a UI-only
patch release. It fixes the layout regressions in 0.1.2 and supersedes 0.1.2 for
UI use; protocol, storage, and compatibility behavior are unchanged.

### Fixed

- Android: the bottom navigation no longer fills the screen.
- Android: the Archived chats sheet no longer nests infinite scroll.
- Android: the Reset account confirmation is reachable at 200% font.
- Android: Change address, Transfer ownership, Ban, Leave server, Transfer
  group, and Reset handle the IME and scrolling correctly.
- Android: the Mute, Disappearing messages, and Export dialogs scroll instead of
  clipping on short displays.
- Android: the wallpaper and voice-note sheets scroll instead of clipping.
- Android: info action pills wrap instead of clipping at large font sizes.
- Android: the primary button grows with its label instead of clipping.

## 0.1.2 — 2026-12-04

`syna.versionName=0.1.2`, `syna.versionCode=4`, tag `v0.1.2`. Release assets are
built and attached by the tag-aware Android and Server GUI release workflows.

### Added

- Release tooling now stages tag-derived asset names, writes a `build-info.json`
  with the Rust/JDK/NDK/Gradle versions, `Cargo.lock` SHA-256, workflow run, and
  action commit pins, and verifies DMG/MSI/DEB payloads for the bundled relay
  and forbidden files.
- The Android and Server GUI release workflows verify that the workflow ref is
  the release tag, the checked-out commit equals the tag commit, and
  `syna.versionName` equals the tag without `v` before any signing or packaging.
- `scripts/android-release-signing-cert.sha256` commits the public APK signing
  certificate SHA-256; release builds fail if `apksigner --print-certs` differs.
- Android: change a saved server's address without losing local identity, token,
  contacts, groups, messages, sessions, drafts, pins, or unread state. The new
  address must prove the same signed server identity; a changed TLS certificate
  requires explicit review and re-pin. HTTP address changes are refused.
- Android: a group that loses its owner and all members becomes a read-only
  "Group ended" history instead of a broken or empty group.
- Server: `GET /v1/server` accepts an optional client challenge bound into the
  signed hello. The Android address-change flow uses a fresh challenge for each
  preview/apply so a replayed old hello fails; the no-challenge path remains
  legacy-compatible.
- Android: review a joined or claimed server before admission. The preview shows
  the signed server name, Syna ID, identity fingerprint, and TLS fingerprint.
- Android: App lock can require the device screen lock after leaving the app.
- Android: burn-after-reading messages stay behind a tap-to-view cover until the
  recipient opens them; scrolling past a message no longer starts its timer.
- Android: pasting a `syna://setup` link into onboarding or Add server fills the
  address, code, mode, TLS pin, and invite ID automatically.
- Android: onboarding primary actions stay fixed at the bottom, so they remain
  reachable on foldable screens and at large font/display sizes.
- Android: a direct text message that cannot reach the relay stays in the
  persistent outbox and is marked as queued instead of failed.
- Android: Message info shows exact time, direction, delivery state, relay
  sequence, edit time, disappearing/burn expiry, attachment details, and
  protocol IDs for any message.
- Android: Server details can leave the active relay after a typed
  confirmation; local data for that server is removed and another saved server
  is selected, or onboarding returns to the server step when it was the last.
- Android: Group member rows open a read-only profile with avatar, name, role,
  Syna ID, join time, and local verification state.
- Android: the Chats bottom tab shows the active server's aggregate unread
  count with a compact badge.
- Android: the loading mark has a slow, bounded pulse instead of a static
  placeholder.
- Android: long 1:1 and group chats show an animated jump-to-latest control when
  the user has scrolled away from the newest message.
- Android: the 1:1 header shows an animated three-dot typing indicator instead
  of a static ellipsis.
- Android: opening a chat, chat info, group info, Server details, or the main
  phase now uses a directional fade/slide transition; sheets and dialogs keep the
  Material close animation.
- Android: the server owner can open a bounded member directory with signed
  display names, roles, join time, and Syna IDs. The relay endpoint returns no
  message content or contact lists.
- Android: Server details is now a full-screen page with its own back action and
  background tap shielding, instead of a modal bottom sheet.
- Android: adding a contact now fetches and verifies the signed prekey bundle
  first, then shows name, avatar, Syna ID, and existing-contact state for
  confirmation before writing anything local.
- Android layout: group composer grows with multiline text; profile actions use
  a 2x2 48dp grid; the home header collapses secondary actions into an overflow
  menu; bottom sheets and long metadata scroll; jump-to-latest clears the IME;
  headers respect display cutouts and large font scales; fatal/app-lock/detail
  screens remain recoverable on short displays.
- Android: Server details explains what the relay can see (account/routing
  metadata, IP, encrypted envelope retention) and what remains unreadable.
- Android: shared motion tokens now drive tab changes, bottom navigation
  selection, list insert/remove, bubble reflow, and primary-button press
  feedback.

### Changed

- Read receipts and typing indicators now default to on for new and migrated
  settings. They remain user-configurable under Settings.
- Android keeps an open chat, composer, and draft scoped to the server where it
  was opened. Switching servers cannot route a draft, read receipt, or message
  to the new server.
- Group invite links carry the inviter's trusted owner ID; a new member pins it
  through redemption and uses it for the first admin-signed bootstrap state.
- Android: TLS certificate pin provenance is shown honestly (scanned from invite
  / first use — unverified / changed certificate reviewed / address changed
  reviewed); the old "Pinned" and "TLS 1.3" overclaims are gone.
- Android: queued messages can be cancelled before they send; cancelling preserves
  the ratchet state and does not delete referenced attachments.
- Release tooling: the Server GUI release workflow uses the Release packaging
  tasks (`packageReleaseDmg`/`Msi`/`Deb`) and `main-release` artifacts; the
  bundled relay is verified executable in the final DMG/DEB.

### Security

- MLS leaves are now bound to the Syna ID derived from their Ed25519 signing
  key. Adding a member requires the expected Syna ID, and Welcome/Commit leaves,
  add/update proposals, commit update paths, and application senders are
  validated against that binding and the signed roster.
- A replayed `SESSION_INIT` or an init older than the accepted session can no
  longer reset an established 1:1 ratchet. A genuinely fresh init can replace a
  session only inside a short freshness window.
- Android no longer attributes inactive-server background-sync messages to the
  active server, keeps shared attachment blobs for forwarded copies, and keeps
  inactive-server upload staging across restarts.
- Server GUI restores now stage and journal every component, roll back on
  failure, recover interrupted swaps, reject overlapping live paths, and
  serialize backup with restore.
- Server aggregate storage counters/ledger, bounded garbage collection including
  an orphan scan, registered-member enforcement for new group states, and
  in-transaction role rechecks reduce storage and authorization drift. The
  documented bearer-only purge/delete residual remains.
- A non-loopback relay bind without TLS now refuses to start unless
  `SYNA_ALLOW_INSECURE_BIND=1` is set explicitly.
- Release signing runs behind a protected `release` environment and verifies
  the tag commit, `syna.versionName`, and the committed APK certificate
  fingerprint. CI no longer uploads the R8 mapping file as a public workflow
  artifact.
- CI publishes Sigstore-signed checksums for attached release assets and stages
  a `build-info.json`; checksum integrity is documented separately from origin
  authentication. Final DMG/MSI/DEB payloads are opened and scanned for
  forbidden data, secret, and debug files.
- The website now states that the relay sees ciphertext plus routing metadata
  and links the threat model; HSTS and Permissions-Policy headers are configured.

### Known limitations

## v0.1.1 Community — 2026-12-02

### Security

- **Withdrawn for security-sensitive use.** The published v0.1.1 binaries do
  not correspond to source tag `v0.1.1`. The tag commit `f7c7522` records
  `versionCode` 2, while the published APK is `versionCode` 3 built from
  post-tag commit `e186a5f`; the published MSI/DEB were built from post-tag
  commit `8935737`. Do not treat the assets as reproducible from the tag and do
  not use v0.1.1 for groups with untrusted members. See
  [docs/release-notes/v0.1.1.md](docs/release-notes/v0.1.1.md).

### Fixed

- Android first-server claim after a fresh install or after removing the last
  saved server. The connect flow now accepts the initial server identity while
  still verifying the TLS pin and signed server hello. The published APK is
  `versionCode` 3; the tag tree records `versionCode` 2 (see the Security
  advisory above).

### Changed

- Use the Syna three-ring mark for the Android in-app brand mark, Android
  notification icon, and the Server GUI sidebar and wizard mark. The old chat
  bubble and letter-tile placeholders are gone.
- Use the Syna mark for the Server GUI macOS/Windows/Linux app and installer
  icons and the desktop window icon. The default Kotlin packaging icon is gone.
- Remove stale "M1" labels and the incorrect "no TLS" claim from the Server
  GUI; its footer now describes relay supervision, storage/TLS configuration,
  and local backups accurately.

## v0.1.0 Community — 2026-12-02

### Added

- End-to-end encrypted 1:1 messaging with an X3DH-style handshake and a Double
  Ratchet-style session, plus MLS (RFC 9420) groups for small circles.
- Android client built with Kotlin and Jetpack Compose, with a self-hosted Rust
  relay, a Compose Desktop server console, and native DMG/MSI/DEB installers
  that bundle the relay.
- Self-hosted relay operations: signed admission, invite codes, owner-managed
  bans and audit log, owner transfer, bounded storage, and local backup/restore.
- GitHub Releases distribution for v1 Community artifacts: signed Android
  APK/AAB, unsigned desktop packages, SHA-256 checksum files, and optional GPG
  signatures over the Android checksum file.
- Release tooling and metadata: `scripts/publish-github-release.sh`,
  [release notes template](docs/release-notes-template.md),
  [third-party notices](THIRD_PARTY_NOTICES.md), and the
  [community release checklist](docs/community-release.md).

### Changed

- Official builds are distributed through GitHub Releases instead of an app
  store; there is no Play Store, App Store, Microsoft Store, or hosted package
  repository for v1.
- Component licensing is split: the Android client, FFI bridge, and Server GUI
  are source-available under the Syna Source-Available License; the Rust core is
  dual-licensed AGPL-3.0-only or that EULA; the server is AGPL-3.0-only; the
  protocol is Apache-2.0; documentation is CC BY 4.0. Counsel review is
  recommended for commercial use.

### Security

- Message content and attachment keys remain on the client; the relay carries
  ciphertext and routing metadata, not plaintext.
- TLS certificate pinning, Android Keystore-backed local encryption, encrypted
  SQLite rows, and `allowBackup=false` limit local and transport exposure.
- **No external security audit has been performed.** Internal reviews and
  automated checks are not an audit. See the
  [audit packet](docs/audit-packet.md) and
  [M1 implementation status](docs/m1-status.md) for scope and known gaps.
- The Android APK is signed with the operator's own key; desktop packages are
  unsigned. macOS is not notarized and Windows packages are not Authenticode
  signed. Users should verify published checksums before installing.

### Known limitations

- Unaudited cryptography and protocol implementation; do not use for sensitive
  communications in v1.
- Single-device v1: no multi-device linking, account recovery, key escrow, or
  hosted backup. Losing the device means losing the identity.
- The relay sees metadata such as routing identifiers, group membership, timing,
  sizes, and ciphertext lengths. v1 does not claim anonymity or traffic-analysis
  resistance.
- UnifiedPush wake delivery requires a compatible distributor; without one,
  Syna falls back to WebSocket/REST delivery.
- Accessibility, localization, and large-font verification are incomplete.
- No automatic updates. Android upgrades require the same signing key and a
  higher `versionCode`; desktop users reinstall the previous package to roll
  back.
- v1 Community does not include an external audit, Apple Developer ID or
  notarization, Authenticode, GPG-signed Linux repository metadata, or a hosted
  package repository.

For the shipped behavior, deviations, and remaining release gates, see
[M1 implementation status](docs/m1-status.md), the
[audit packet](docs/audit-packet.md), and the
[community release checklist](docs/community-release.md).
