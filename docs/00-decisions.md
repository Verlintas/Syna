# Syna — M0 Decisions

Status: living document. This is the single source of truth for M0. If another design
document conflicts with this file, this file wins until it is explicitly updated.

Last updated: 2026-11-29

## 1. Product

- Syna is a security-first, self-hosted, end-to-end encrypted messenger.
- Primary audience for v1: the developer and a small circle of self-hosting users.
  Mass-market growth is not a v1 goal.
- Android client first. No iOS client and no desktop chat client in v1.
- The server is a core product surface, not an optional add-on. Offline delivery,
  groups, attachments, and administration all depend on it. LAN-only chat is not the
  product.
- Conversation model: Telegram-style 1:1 chats plus groups. No channels, no
  Discord-style server/channel hierarchy, no bots in v1.
- Source is published on GitHub as a semi-open / source-available project. The
  server is AGPL-3.0-only; protocol/test vectors are Apache-2.0; docs are
  CC BY 4.0; the Android client/FFI/Server GUI are source-available under a
  proprietary EULA (not OSI open source); the Rust core is dual-licensed
  AGPL-3.0-only or that EULA so the AGPL server remains compliant. Official
  builds are distributed via GitHub Releases; store distribution is out of
  scope for v1. See [`LICENSE.md`](../LICENSE.md) for the component map.
  v1 Community uses a self-signed Android APK and an unsigned macOS DMG (or a
  source build). Google Play, an Apple Developer ID, and notarization are not v1
  requirements; external audit and notarization are post-v1/hardened work.
- The "developer server" / "reference server" is an ordinary self-hosted instance run
  by the developer. It has no protocol privileges and no special client treatment.
- No UX-level accounts: identity is a generated key pair. No phone number, email, or
  password.
- Strict no-recovery policy: release builds provide no backup, no migration, no
  multi-device linking, and no history export. Losing or wiping the device means
  permanently losing the identity and local history.
- Security philosophy: data may be lost, but it must not be stolen. E2EE, encrypted
  storage at rest, fail-closed key handling, and no plaintext logs take priority over
  convenience.

## 2. Architecture

- Client core: Rust (crypto, protocol, storage, networking) exposed to Kotlin via
  UniFFI. Android UI: Kotlin + Jetpack Compose.
- Server core: Rust. Server GUI: Kotlin + Compose Desktop for Windows, Linux, and
  macOS. The GUI supervises a separate Rust server process; the same Rust server also
  runs headless on a VPS or in Docker.
- The Android client and the Compose Desktop server GUI share Kotlin design tokens and
  UI components where practical.
- Server storage v1: SQLite in WAL mode plus a local blob directory. Storage is behind
  an abstraction so Postgres/S3 can be added later for larger deployments.
- Transport: TLS 1.3. Durable request/response operations use HTTPS REST under `/v1/*`;
  WebSocket `/v1/events` carries only auth and server-to-client events. The server has a
  persistent Ed25519 identity key; `GET /v1/server` and the WebSocket `hello` carry
  `server_pub`, `server_id`, and the pinned fingerprint. QUIC is not a v1 requirement.
  TLS, pinning, token binding, invite trust, and DoS requirements are specified in
  [`docs/transport.md`](transport.md).
- Push v1: Android foreground service plus WebSocket and an offline queue, with
  optional UnifiedPush wake delivery through a user-installed distributor (no
  Google/Firebase dependency). FCM is only considered later, if a public reference
  server for non-technical users is ever operated.
- Administration: a one-time setup token binds the first administrator, or admin public
  keys are configured on the server. The server GUI and (later) the Android client
  expose an admin dashboard. Administrators cannot read message content.
- Multi-server: the client supports multiple server profiles and reuses the same Syna
  identity across them. Each server keeps its own contacts, groups, messages,
  sessions, prekeys, token, TLS pin, server profile/avatar, unread state, and local
  chat settings. v1 keeps one active WebSocket connection at a time; switching
  reconnects and fetches queued messages, while inactive servers can opt into REST
  background sync. Simultaneous all-server WebSocket streams are a later feature.
- No federation in v1. The protocol reserves a server identifier so federation is not
  blocked forever.

## 3. Identity and cryptography

- Identity: Ed25519 identity key. A Syna ID is the first 128 bits of
  SHA-256(identity public key) plus a checksum, encoded in a human-friendly alphabet.
  The ID is self-certifying: a client can verify that a fetched public key matches the
  ID.
- Display name and profile are signed by the identity key. Names are not unique. There
  is no global username registry and no global username search. Exact-ID lookup, QR
  codes, and invite links are the discovery mechanisms. In v1 the server stores display
  names, group names, and avatars as metadata; message content and file keys remain E2EE.
  v2 may separate signed profiles from identity documents and encrypt group metadata.
- Safety numbers are 12 groups of five decimal digits. v1 has no identity-key rotation:
  a reinstall without recovery creates a new Syna ID, and the old contact is
  unreachable until the new identity is added and verified.
- 1:1 protocol: an X3DH-like initial handshake plus a Double Ratchet-like state
  machine. The wire format, transcript, and state machine are Syna's own. Only
  well-reviewed primitives and libraries are used.
- Groups v1: **MLS (RFC 9420)** for 50+ member groups. Each message is encrypted
  once and stored once in a per-group, server-ordered message log; the server sees
  group IDs, sender IDs, epochs, sequence numbers, ciphertext sizes, and timing, but
  no group secrets. MLS credentials are the existing Syna identity keys; ratchet trees
  travel in Welcomes. Direct add by the owner uses one-time MLS KeyPackages fetched
  from the relay. Pairwise fan-out remains only as a legacy/small-group fallback
  during migration. Group invite links and ownership transfer remain later work.
  See [mls.md](mls.md).
- Attachments: the sender generates a random file key, encrypts the file in AEAD
  chunks, uploads ciphertext blobs, and distributes the file key inside the 1:1 or
  group message. The server issues blob IDs/upload tokens, stores only ciphertext, and
  creates recipient grants at envelope send; a blob ID alone does not authorize a
  download.
- Contact verification: safety numbers / QR verification. The self-certifying Syna ID
  prevents server key substitution for initial contact; a matching safety number proves
  both sides see the same identity keys, not who the person is in real life. Key
  transparency is a v2 feature.
- Contact deletion is local-only. It removes the 1:1 conversation and media from this
  device and hides the contact from Contacts, but keeps a private hidden profile and
  ratchet session so shared groups and later 1:1 messages still work. It does not remove
  server-side identity, group membership, or the other person's copy, and it is not a
  block.
- Blocking is local-only. Direct envelopes from a blocked contact are decrypted to keep
  the ratchet synchronized, then discarded without storage, notifications, or typing UI.
  Shared group messages still arrive, and the other person is not notified. Report and
  server-side moderation are not implemented in M1.
- Crypto agility: the protocol and envelope are versioned, with a named ciphersuite.
  A post-quantum hybrid is planned after the classical protocol is audited. No
  post-quantum claim is made for v1.
- No hand-written cryptographic primitives. Use audited crates. Do not use libsignal
  or other AGPL libraries in the closed client.
- A protocol specification and test vectors must exist before implementation. An
  external audit is planned after v1; no audit claim is made before it happens.

## 4. Server

- Self-hosted only in v1. The reference server is a normal instance, not a privileged
  central service.
- Server features: 1:1 relay, group fan-out with a signed-event routing mirror,
  offline queue, encrypted attachments with recipient grants, invites, account
  deletion and group leave, admin dashboard/API, backup and restore.
- Server must not store message plaintext, uploaded address books, phone numbers, email
  addresses, passwords, or readable message logs. Display names and group names are
  signed metadata and may be stored/displayed for administration in v1.
- The server inevitably sees metadata: who sends to which mailbox, when, message sizes,
  group membership, display names, group names, user/group/server avatars, server
  profile/badges, attachment blob IDs, and IP addresses. The goal is minimization,
  self-hosting, and honesty, not a claim of zero metadata.
- TLS 1.3. Server identity key and fingerprint are included in invites; clients pin the
  fingerprint. Self-signed certificates are acceptable when the app-layer server
  identity is pinned; hostname-valid certificates are recommended. ACME is optional.
- Setup token: one-time 10-character Crockford base32 code (9 random + checksum),
  displayed `XXXXX-XXXXX`, 15-minute default TTL, stored only as an Argon2id hash. The
  server GUI displays it prominently with a QR code and a `syna://setup` link; headless
  mode prints it and writes a 0600 file. The first client to redeem it becomes the
  owner. A local-only, audited break-glass `reset-owner`/`unclaim` path prevents a
  mistaken claim from permanently locking out the host.
- Invite codes: 10-character Crockford base32, 7-day default TTL, revocable,
  stored only as an Argon2id hash; `max_uses` defaults to 1 and can be raised to 100.
  The server owner creates, lists, and revokes invites from the authenticated client.
  Group invite links are v1: redemption creates a pending request; an owner or
  admin approves it and completes the signed state/KeyPackage/MLS add. Direct add
  remains available.
- Admin API: a local token for the server GUI and remote Ed25519-signed requests from
  administrator identities. Admin actions are audited. A local break-glass CLI path
  exists. Remote admins cannot change admin keys, download/restore backups, rotate the
  server identity, or change network/TLS settings.
- Backup: encrypted server backup (Argon2id + AEAD) containing the database, blobs, and
  server identity key. Live bearer/session/setup tokens are excluded and rotated on
  restore. Restore and migration are documented and tested; restore may resurrect
  deleted ciphertext/metadata.
- Abuse controls: invite codes, rate limits, optional proof of work, block/report, and
  bans. Open registration is off by default.
- Server v1 does not implement federation, video calls, channels, bots, or large public
  communities. Voice messages are attachments and are implemented in v1.

## 5. UI and UX

- UI research is part of M0. Design happens before implementation, not after.
- Working hypothesis: Telegram's information architecture + Signal's restraint + a
  distinct Syna brand accent. Familiar core flows, distinctive details.
- Android IA: Chats / Contacts / Profile. There is no Server tab; the server chip and
  each Chat Info page open Server Home/Server profile. A server-wide member list is
  admin-only; ordinary users see only their groups' member lists. See §8.1.
- Dark-first design, but the default follows the system theme. Body text around 16sp.
  Inter/Manrope for Latin and Noto Sans SC for Chinese. 16-18dp corner radius. One
  accent color. No glassmorphism and no fake "military-grade" badges.
- Security is visible when relevant but not noisy. The no-recovery warning is shown once
  and stated plainly. No analytics or tracking.
- Read receipts and typing indicators are off by default; users can enable them. Group
  receipts/typing exposure remains a v1.x scope detail.
- v1 has no same-ID key-change warning. A reinstall is a new identity; the UI presents
  "contact unavailable / new identity" and requires adding and verifying the new Syna
  ID.
- Setup codes are displayed by the server GUI and redeemed by the client through a
  dedicated claim flow (`syna://setup`); they are never accepted by the normal join
  screen.
- Server GUI: calm, modern administration, not a hacker terminal. Seven-step first-run
  wizard, setup-code display, dashboard, invites, members, bans, storage, logs, backup.
- Accessibility, Chinese/English localization, and performance baselines are
  requirements, not polish.

## 6. Quality bar

- Production-grade process: specification, tests, CI, fuzzing, audit, documentation,
  and signed releases.
- CI: formatting, clippy with warnings denied, tests, dependency audit. Android and
  server GUI builds are added in M1/M2. Protocol known-answer vectors are part of the
  test suite.
- No panics in network-facing paths. Timeouts, backpressure, idempotency, rate limits,
  and graceful shutdown are required.
- Secrets are zeroized. No plaintext logging. TLS and server pinning. Least privilege.
- Every milestone has a definition of done. The main branch is always buildable and
  testable.
- Scope can be cut. Quality cannot.

## 7. Non-goals for v1

Calls and video, federation, web client, multi-device, channels/bots, large groups,
group invite links (v1.1), post-quantum cryptography, key transparency, FCM/OEM push,
iOS/desktop chat clients, cloud backup, account recovery, message export, and LAN-first
operation.

## 8. M0.1 additions (accepted 2026-11-30)

These extend the v1 decisions above and are authoritative for the UI/protocol updates that
follow.

### 8.1 Navigation and server visibility

- Android navigation is **Chats / Contacts / Profile**. There is no Server tab.
- Chats mixes DMs and groups for the active server. The top bar carries a small server
  chip (avatar, name, connection state, badge); tapping it opens **Server Home**.
- Every DM/group **Chat Info** page has a **Server** section: server avatar, name,
  `srv:` ID, fingerprint, connection state, **View server profile**, **Manage server**
  (owner/admin only), **What this server can see**, and **Leave server**.
- Profile contains the identity card (avatar, name, Syna ID/QR), Servers list, Settings,
  Security Center, App lock, No-recovery notice, and About.
- Chats rows show the chat avatar and name; a small server name (max 10 characters) plus
  a badge follows the name. The full server identity lives in Chat Info / Server Home.
- Android admin is limited; the Compose Desktop Server GUI remains the complete
  administration surface.

### 8.2 Server profile and identity

- Server identity is a separate Ed25519 `srv:` identity; it is not the owner's Syna ID.
- `srv:` uses the same Crockford display encoding as `syna:` but a distinct prefix.
- A server has a signed profile: name (1-10 Unicode scalar values), avatar, description,
  owner/admin list, `srv:` ID, fingerprint, and version. The server key signs it.
- Server name is limited to 10 characters in the profile and in Chats rows; overflow is
  ellipsized in UI, full value in Server Home.
- Server profile is managed by the owner/admin in the Server GUI; Android shows it
  read-only except for limited admin actions.
- Server badges are signed attestations, not self-claims:
  - **Gold**: developer/reference server, signed by the developer release key.
  - **Blue**: verified server, signed by the Syna verification key.
  - No badge: ordinary self-hosted server.
  - The server cannot assign badges to itself. Clients verify the attestation against
    pinned issuer keys shipped in the app; an invalid signature shows no badge.
  - The verification application/process is TBD; ordinary users have no application
    channel in v1. A server badge attests the operator's identity, service health, and
    maintenance capability. It is **not** a security certification, not a claim that
    the server is unhackable, and not a claim that its DMs or groups are safe.
    Message security comes from the protocol. Users who need the strongest trust
    should self-host their own server.
  - Contact verification is separate: it is a local safety-number comparison, not a
    server badge. UI copy should say "safety number verified" rather than implying
    server or account verification.

### 8.3 Avatars

- User, group, and server avatars are supported in v1, with a generated Syna Glyph /
  group glyph / server monogram fallback.
- Avatars are **server-visible metadata** in v1: the server stores the image and serves
  it to authenticated clients. They are not E2EE; this must be stated in the privacy
  panel. E2EE avatars are a v2 possibility.
- User avatar: uploaded by the user, complete frame fitted into a square canvas over a dimmed
  edge-to-edge copy (no automatic destructive crop), JPEG/PNG/WebP input, max 2 MiB;
  referenced by a signed profile update.
- Group avatar: uploaded by owner/admin; referenced by a signed group profile update.
  M1 is owner-only and embeds the signed avatar reference in `GroupMembership`; the
  separate owner/admin `GroupProfile` remains the target design.
- Server avatar: uploaded by owner/admin; referenced by the signed server profile.
- Group chats show the group avatar in the header/list and member avatars in messages;
  Chat Info/Server Home show the server avatar. The Chats row shows the chat avatar plus
  the small server name/badge.

### 8.4 Voice and disappearing messages

- Voice messages ship in v1 (M2 implementation): audio attachment with `kind: "voice"`,
  `duration_ms`, and an audio MIME type. Recording/playback is Android UI; the server
  stores ciphertext only.
- Disappearing messages ship in v1 with both modes:
  - **Per-chat TTL**: timer starts at send; 1h/1d/7d; both sides delete at expiry; the
    server envelope TTL covers the queue.
  - **Burn-after-reading**: timer starts when the recipient opens the message; 8s/30s/2m;
    the recipient sends a read/burn receipt, and the sender deletes after the receipt or
    a fallback. Group burn is per member (M1 ships 1:1 burn; group burn remains a gap).
- Burn mode sends exactly one minimal read receipt for that message even when general
  read receipts are disabled. TTL does not require receipts.
- These are client-enforced features, not DRM. Screenshots, modified clients,
  notification previews, and recipients can retain content. The server cannot recall
  delivered copies; it only expires queued ciphertext. This must be documented.
- Read receipts/typing remain off by default; burn forces the minimal receipt needed for
  its own message.

### 8.5 Motion

- Global UI uses the design-system motion tokens: 120-240ms for most transitions,
  crossfade/scale for avatar changes, 120ms badge appearance, 200ms server switch.
- Security states (server pin change, new identity, key errors) do not animate in; they
  appear immediately.
- Respect reduced-motion settings; no looping animation except indeterminate progress.

### 8.6 Themes, backgrounds, and wallpapers

- Keep **both** Syna Coral and Syna Teal as selectable accent themes.
- Base appearance presets: **Graphite** (default), **Pure Black**, **Paper White**,
  **System**. Optional v1.1 presets: Midnight Navy, Warm Sand, Forest (pending contrast
  validation). A custom background colour picker is supported if it can preserve contrast;
  custom accent colours are deferred.
- Chat background patterns: none, dots, grid, waves, noise. Patterns are low-contrast
  (roughly 2-6% opacity), never interfere with text, and are rendered as static tiles.
- Custom chat wallpaper: pick an image from the device, crop, and apply an adjustable
  dim/blur overlay. The image is stored locally, encrypted at rest, and never uploaded.
- v1 applies the wallpaper globally per device. Per-chat wallpapers are v1.1.
- Theme/background changes crossfade over roughly 240ms. Do not animate or parallax the
  wallpaper during scrolling. Respect contrast and reduced-motion settings.
- Server GUI keeps its calm admin surface; the mobile appearance settings do not need to
  restyle the desktop dashboard.

### 8.7 Badge interaction and ambient motion

- Gold/blue badges carry a very slow 6-8s low-contrast sheen in chat rows, Server Profile,
  and the badge sheet. It is a surface highlight, not a pulse; reduced motion disables it.
- Badge colours are fixed across themes: blue `#5AA9FF`, gold `#F0B429`, with fixed
  foregrounds. Light themes must not darken badge colours. The chat-header verified
  indicator is a circular check; server badges are rounded squares; the check is a centred
  SVG, not a baseline text glyph.
- Tapping a badge opens a bottom sheet explaining:
  - badge kind (gold developer / blue verified),
  - issuer and subject `srv:` ID,
  - server fingerprint,
  - issued date and scope,
  - what the badge does **not** mean (it does not grant message access, prove an audit,
    or guarantee moderation).
- Invalid or missing attestation shows no badge; the Server Profile shows an
  "unverified" state and a warning if a previously seen badge disappears.
- No badge animation is ever the only signal; the text/legend must be accessible.

### 8.8 Multi-server "ALL" and LAN Link (future)

- v1 keeps one active WebSocket connection at a time while saving multiple servers;
  switching is fast and explicit, and inactive servers can opt into REST background
  sync. The same identity may be admitted to several servers.
- **ALL** (receive all server profiles simultaneously plus a unified Chats list) is a
  v1.1 feature: it requires multiple authenticated WebSocket connections, a single
  foreground service managing them, per-server notification channels, battery/DoS
  controls, and strict per-server state isolation. It is not a v1 toggle.
- **LAN Link** (serverless LAN discovery/messaging) is a separate transport and threat
  model; it is a v2 exploration, not a v1 feature. Do not add a dead toggle in v1.
- If ALL ships, Chats rows keep server name/badge labels; the server chip becomes an
  aggregate filter; per-server contacts, groups, messages, sessions, and unread state
  remain isolated even when the same identity is used.

### 8.9 UI feedback round 2

- Custom wallpaper applies only to the **Chat conversation** surface, not the Chats
  list. The Chats list uses the base theme and, at most, a very subtle static pattern.
- Background patterns: None, Dots, Grid, Waves, Noise, Crosshatch, Rings. Keep the set
  small; patterns are static and low-contrast.
- The Chats server chip has a fixed width (roughly 180dp); the server name ellipsizes and
  the badge/chevron keep their slots. It no longer grows with the server name.
- Profile removes the redundant top-right settings icon. Settings are the rows inside
  Profile. Profile also removes the duplicate Servers card/list; server switching happens
  from the Chats/Contacts server chip, and server profile/management from Chat Info or
  Server Home.
- Add a discoverable **Reset account** flow in Profile: it deletes the server identity
  (after group/owner preconditions), local keys, history, wallpapers, and settings, then
  returns to onboarding. Typed confirmation; irreversible; no recovery.
- Badges get a very slow constant shimmer (about 6-8s, low contrast) in the server
  profile and chat rows; reduced motion disables it. On light themes, badge foreground
  and background tokens must be explicit so gold/blue never disappear.
- Delivery/read state is shown only below the **last outgoing message** in a conversation
  (or after the last outgoing run), as a quiet "Sent"/"Seen" line. No per-bubble ticks.
  Group delivery details live in message info.
- Timestamps use a WeChat-style gap rule: show a centered timestamp only when at least
  five minutes have passed since the previous message (or at a day/date boundary). While
  messages are continuous, no per-message timestamp is shown. Exact time remains in
  message info and accessibility metadata.
- Voice waveform animates only during recording or playback; idle voice bubbles are
  static. Play/pause toggles the animation; reduced motion keeps a static progress bar.
- The Chat header's three-dot action opens a full **Chat Info** page with media/files,
  members, server section, verification, mute, disappearing settings, and block/report.
  Tapping the name/avatar opens a lightweight profile sheet instead.
- Additional accent presets: Indigo and Amber, alongside Coral and Teal. Base appearance
  presets remain Graphite/Pure Black/Paper White/System, with optional Midnight/Sand/
  Forest. Custom accents remain deferred.
- Appearance also offers text size (Small/Default/Large) and density
  (Comfortable/Compact). This is bounded UI scaling, not free-form layout editing.
- Gold developer badges use the same check glyph as blue verified badges; colour is the
  only difference. Badge glyphs are centred SVG checkmarks, not baseline-shifted font
  characters.
- Voice playback uses a play icon that changes to pause while playing, and back to play
  when paused/stopped. Idle waveforms are static.
- On light themes, the device frame and all surfaces use light-theme tokens; badge
  colours are fixed across themes and must not be darkened. No component may fall back to
  a dark token merely because it lacks a light override.
- The Chats server chip opens an anchored dropdown directly below the chip (not a bottom
  sheet), listing profiles with avatar, name, badge, identity short ID, and connection
  state. Selecting one switches the active profile. ALL remains a v1.1 mode and is not a
  v1 row/toggle.

## 9. Open decisions and M0 resolutions

The consistency fixes accepted during M0 review are recorded in
[`docs/m0-resolutions.md`](m0-resolutions.md). That file resolves transport, group
mirroring, blob grants, name metadata, setup codes, claim flow, and related schema/API
details.

Remaining product decisions:

- Both Coral and Teal are retained; custom accent colours are deferred.
- Theme/background details: custom background contrast limits, per-chat wallpapers,
  wallpaper encryption/backup, and pattern asset ownership.
- Badge ambient shimmer intensity and the exact verification-sheet copy.
- ALL multi-server aggregation (v1.1) and LAN Link (v2) scope.
- The onboarding identity is reused across saved servers with isolated per-server state.
  Creating a deliberately separate identity for a server remains a future option.
- Android admin scope in v1: none, overview/invites only, or ban/unban too.
- Avatar moderation: report/remove policy and whether admins can clear a group/server
  avatar.
- Server badge verification criteria/process, issuer key rotation, and how the blue
  badge is reviewed; ordinary users have no application channel.
- Group burn completion semantics (M1 ships a 24-hour sender fallback for 1:1), and
  voice codec/bitrate details (the 5-minute cap is fixed).
- Server GUI v1 process model: tray-supervised per-user vs system service.
- Licensing text: server AGPL-3.0 + commercial vs source-available; client EULA.
- Code signing / macOS notarization timeline and certificates.

Still-open technical details:

- Freeze CBOR schema/KDF labels and add protocol known-answer vectors.
- Final SQLite schema/indexes, blob layout, backup archive format.
- Server identity rotation UX and ACME behavior.
- Multi-device / post-quantum / key-transparency design (post-v1).
