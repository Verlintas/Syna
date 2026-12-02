# Roadmap

No dates are promised here. Each milestone has an exit criterion; scope can be cut, but
the quality bar does not move.

## M0 — Design and skeleton

Deliverables:

- `docs/00-decisions.md` (single source of truth)
- `docs/m0-resolutions.md` (consistency resolutions)
- `docs/threat-model.md`
- `docs/transport.md`
- `docs/protocol.md`
- `docs/server.md`
- `docs/server-gui.md`
- `docs/ui/competitive-analysis.md`
- `docs/ui/personas-journeys.md`
- `docs/ui/information-architecture.md`
- `docs/ui/design-system.md`
- `docs/ui/motion.md`
- `docs/ui/themes.md`
- `docs/ui/wireframes.md`
- `docs/licensing.md`, `docs/roadmap.md`, `docs/glossary.md`
- Architecture decision records under `docs/adr/`
- Repository skeleton: Rust workspace (`core`, `server`), placeholder Android and
  server GUI directories, CI
- Threat model, protocol spec, and test-vector plan reviewed

Exit criteria:

- Docs are internally consistent and reviewed by the project owner.
- `cargo fmt --check`, `cargo clippy --workspace --all-targets -- -D warnings`, and
  `cargo test --workspace` pass.
- A UI direction is chosen from the research; no implementation starts before that.
- Open questions in the decisions doc are resolved or explicitly deferred.

## M1 — Vertical slice

Rust core:

- Syna ID, Ed25519 identity, X25519 prekeys
- 1:1 handshake and ratchet state machine
- CBOR envelope, padding, replay/ordering handling
- RFC/NIST test vectors and protocol known-answer tests
- Local encrypted storage interface

Server:

- TLS 1.3 and server identity pinning per `docs/transport.md`
  (`server_pub`/fingerprint proof, fail-closed exporter, no accept-all verifier)
- Setup token (10-char), owner binding, invite codes, `syna://setup`
- Device challenge-response authentication and REST bearer tokens
- Prekey directory
- Mailbox, offline queue, ACK, TTL, envelope-id idempotency
- `DELETE /v1/identity` and group leave lifecycle
- HTTPS REST transport plus WebSocket events
- SQLite schema, `setup_tokens`, migrations
- Minimal structured logs and health check

Server GUI:

- First-run wizard
- Setup code and QR display
- Start/stop/restart, tray, logs
- Overview, invites, members

Android:

- Onboarding and identity generation
- Chats / Contacts / Profile shell (no Server tab)
- Claim server via `syna://setup` code/QR (ONB-04/SRV-00)
- Join server by invite code/QR
- Add contact by QR/exact ID
- 1:1 text messaging
- Foreground service and reconnect
- Local encrypted storage
- Basic settings and no-recovery warning

Exit criteria:

- Two Android devices and one VPS complete: join, add contact, send/receive, go
  offline, reconnect, restart without losing local history.
- The server database contains no message plaintext.
- Protocol test vectors pass in CI.
- A demo script and a short security note are checked in.

## M2 — Groups, attachments, notifications

- Group creation, signed membership events with a server-side routing/sync mirror,
  pairwise fan-out, direct add by owner/admin
- Group invite links deferred to v1.1
- Group member list, owner/admin roles, leave/kick
- Image/file attachments with client-side encryption, server-issued blob IDs, and
  recipient grants
- Voice messages (audio attachment, duration, record/play)
- Read receipts and typing indicators (optional, privacy-aware, default off)
- Disappearing messages: per-chat TTL plus burn-after-reading
- User/group/server avatars (server-visible metadata; generated fallback)
- Chats / Contacts / Profile IA, Chat Info Server section, server name + gold/blue badge
- Server profile: name (1-10 chars), avatar, description, `srv:` ID, fingerprint
- Badge verification bottom sheet and optional ambient shimmer
- Themes: Coral/Teal, Graphite/Pure Black/Paper White/System, pattern presets
- Local custom wallpaper (crop, dim/blur, encrypted at rest)
- Search, chat list polish, message states, motion polish
- Server GUI: profile/avatar, members (display name + Syna ID), bans, storage, backup, logs
- Foreground-service notification polish and battery guidance
- Server rate limits and invite controls

Exit criteria:

- A five-person group works across devices, including offline delivery and removal.
- Attachments are unreadable to the server; a blob ID without a grant fails.
- A banned member cannot rejoin with the same identity.
- Server backup and restore are tested.

## M3 — Hardening and administration

- Android Keystore/StrongBox integration and at-rest encryption
- Screenshot protection, clipboard handling, notification privacy
- Fail-closed key gate; optional user-initiated panic wipe (destructive, not
  deniability/duress resistance)
- Server backup encryption, restore drill, upgrade migrations, token rotation on restore
- Android admin overview as a stretch feature (desktop server GUI remains primary)
- Account-deletion/leave UX hardening and retention audit
- Avatar moderation/reporting and server badge verification process
- Multiple server profiles and switching
- Rate limiting, optional proof of work, report/block flows
- Design spike for ALL multi-server aggregation and LAN Link (not implemented)
- Threat-model checklist, fuzz targets, dependency audit
- External audit preparation

Exit criteria:

- Security checklist has no unresolved critical items.
- Fuzz targets run in CI or nightly.
- Backup/restore and upgrade paths are documented and tested.
- No plaintext secrets in logs or crash reports.

## M4 — Community release (v1.0)

- Performance pass: startup, scrolling, image loading, battery
- Packaging: Windows MSI/EXE, macOS DMG, Linux deb/rpm/tar.gz
- Self-signed Android APK/AAB and unsigned macOS DMG (or source build)
- GitHub Releases publication with checksums and signatures
- SHA-256 checksums and a detached signature over the checksum file
- SBOM/dependency inventory and reproducible-build notes
- Self-host, admin, audit-packet, and release documentation
- Beta with a small circle

Exit criteria:

- A self-signed APK and an unsigned macOS artifact (or source-build path) are
  published on GitHub Releases with checksums.
- A new self-hoster can follow the guide and run a server without the
  developer's help.
- The release is honestly labelled **unaudited**; no Apple/Google review or
  external audit is claimed.
- No internally known critical/high finding remains unfixed.

## M5 — Hardened release (v1.1, optional)

- External independent security audit and remediation
- Apple Developer ID signing and notarization (only if the project decides to
  pay for it)
- RFC 9266 TLS exporter / transport hardening
- Atomic OPK pool and broader protocol fuzzing/KATs
- Blind-index search, lazy conversation loading, encrypted off-host backups
- Real-device UnifiedPush distributor and encrypted-payload paths
- Full accessibility, localization, and large-font pass

Exit criteria:

- Audit report is published or summarized with fixes.
- Signed/notarized artifacts are available where the platform requires them.
- No open audit critical/high findings.

## Non-goals for v1

Calls/video, federation, web client, multi-device, channels/bots, large groups,
group invite links (v1.1), post-quantum cryptography, key transparency, FCM/OEM push,
iOS/desktop chat clients, cloud backup, account recovery, message export, LAN-first
operation, simultaneous multi-server ALL (v1.1), LAN Link (v2), per-chat wallpapers
(v1.1).
