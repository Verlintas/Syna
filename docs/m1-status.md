# M1 implementation status

Last updated: 2026-12-02

This document records what the M1 vertical slice actually implements, where it
deviates from the M0 design, and what remains before the **v1 Community** release.
v1 Community is unaudited and its macOS package is unsigned or source-built.
[00-decisions.md](00-decisions.md) remains authoritative for product decisions.

## Implemented

### Core (`core/`, `ffi/`)

- Crockford Syna ID encoding with checksum and human grouping.
- Ed25519 identity, X25519 identity DH key, signed identity documents.
- Signed prekeys, one-time prekeys, verified bundles, expiry checks.
- Canonical CBOR envelopes, AEAD associated data, header validation.
- X3DH-like 1:1 initiation/acceptance and a Double Ratchet-like session.
- Out-of-order skipped keys, replay limits, tamper rejection.
- Session state serialization for encrypted at-rest persistence.
- Challenge-response authentication transcript, server identity derivation, and
  signed server hello.
- Canonical server-owner transfer transcript (`Syna/v0.1/owner-transfer`) with a
  fixed known-answer test and a UniFFI signing helper for Android.
- Safety numbers (12 groups of five digits) and canonical encrypted receipt
  payloads.
- Canonical text/image/file/voice/profile message bodies plus encrypted emoji
  reaction (kind 5, target field 9, emoji field 10) and text-edit (kind 6,
  target field 11, replacement text field 12) control bodies, and chunked
  AES-256-GCM blob encryption with per-file keys. See
  [attachments.md](attachments.md).
- UniFFI bridge exposing identity/profile updates, prekeys, envelope inspection,
  handshake, ratchet, receipts, safety numbers, server-hello verification, auth
  signing, message-body kind peeking, and ID helpers to Kotlin.

### Server (`server/`)

- SQLite WAL schema with identities, mailboxes, envelopes, bearer tokens,
  server metadata, and OPK delivery state.
- Persisted server Ed25519 signing seed. Server ID/fingerprint survive restarts.
- Optional TLS 1.3 termination with rustls, a persisted self-signed certificate,
  a printed SHA-256 fingerprint, and a signed server hello that binds the
  certificate fingerprint to the server identity.
- Owner setup, persistent owner-issued member invites (7-day default TTL,
  Argon2id code hashes, list/revoke, optional multi-use), and per-invite
  redemption that admits many members.
- Challenge-response auth with stateless HMAC server nonces, a bounded one-time
  replay cache, and a 5-minute freshness window.
- 24-hour bearer tokens stored as SHA-256 digests, rotated on re-authentication,
  with expired-token cleanup and 0600 database files.
- Server-owner role transfer through a signed, timestamped, replay-protected
  `POST /v1/owner/transfer`; the role swap is atomic, tokens survive, and the
  authenticated `GET /v1/me` reports the caller's current role. Group ownership
  is separate and unchanged.
- Prekey lookup that yields a one-time prekey only on the first fetch and a valid
  SPK-only bundle afterwards. Prekey rotation resets the OPK state.
- Ciphertext mailbox send/fetch/ack with per-mailbox sequence numbers,
  envelope-ID idempotency, a 1 MiB envelope ceiling, a 30-day TTL, a 1 GiB
  per-identity queue, and a per-identity send token bucket.
- Encrypted attachment blobs: reservation quotas, upload tokens hashed at rest,
  per-recipient grants, atomic file writes, TTL cleanup, and authenticated
  download. `server/BLOBS.md` documents the API.
- Groups: signed membership state/events with owner-led delegated admins,
  epoch and revision rollback checks, owner-signed role changes, admin-signed
  add/remove/rename/avatar updates, signed ownership transfer with the outgoing
  owner demoted to admin, server-side signed membership mirror, bounded MLS logs
  and KeyPackage storage, and group-tagged pairwise ratchet encryption. The
  client fetches the relay's bounded membership-event history, verifies each
  event's signature and actor binding in the Rust core, and renders verified
  add/remove/leave/rename/photo/role/transfer changes as system rows in the
  group timeline. Admin adds/removes, renames, and photo changes keep the signed
  owner unchanged while binding the successor state to the acting admin. Only
  the owner may promote/demote or transfer ownership; the owner and admins may
  manage invite links and approve join requests, and approval still runs the
  existing admin-or-owner signed state plus KeyPackage/MLS add. See
  [groups.md](groups.md) and [mls.md](mls.md).
- WebSocket `/v1/events` mailbox notifications, with bearer authentication and
  per-mailbox broadcast hubs.
- Optional UnifiedPush wake delivery without Google/Firebase:
  `PUT/DELETE /v1/push` stores one active endpoint per identity, validates it as a
  bounded public HTTPS capability URL, and sends content-free wake POSTs for new
  mailbox envelopes, group messages, join requests/decisions, and membership
  changes. Wakes are coalesced (one per 5 s), rate-limited (6/min), never block
  the original append, and never log or return the endpoint. See
  [server.md](server.md) and [protocol.md](protocol.md).
- Authenticated user avatar upload/fetch/delete, group-scoped owner upload/member
  fetch, and owner-managed server avatar upload/public fetch, with MIME sniffing,
  a 2 MiB cap, and replacement cleanup. See [AVATARS.md](../server/AVATARS.md).
- Signed server profile (name + avatar reference) with monotonic profile version;
  owner-only update, public profile/avatar fetch, and server-key signature
  verification by the Android client.
- Debug-level structured delivery logs; no message plaintext is logged.
- `GET /healthz` and `GET /v1/server`.
- `SYNA_BACKUP_DIR` hot backup: SQLite snapshot, TLS identity, blobs, avatars,
  manifest with a database SHA-256, fsync, and owner-only permissions, sealed by
  default (Argon2id + AES-256-GCM) into `backup.syna-backup` with the passphrase
  read from `SYNA_BACKUP_PASSPHRASE_FILE`. It fails closed on a missing
  passphrase, missing TLS key material, symlinks/special files, and destinations
  inside a source tree, and never shells out to another encryption tool. See
  [backup.md](backup.md).
- Owner-managed identity bans: list/create/revoke, auth/admission rejection, and
  token revocation; banned rows survive identity deletion. Identities that own a
  group cannot be banned, because the owner is required to make group changes.
- Signed server-owner transfer with `POST /v1/owner/transfer` and `GET /v1/me`;
  the old owner becomes a member and the new owner gains owner-only routes.

### Android (`android/`)

- Compose client wired to the real relay and Rust core.
- Onboarding, owner setup, invite join, and identity generation.
- Chats/Contacts/Profile shell, server chip/details, add contact by Syna ID.
- Multiple servers on one identity: add a server with a setup or invite code, switch
  between saved servers, and manage each server's background-delivery setting.
  Contacts, groups, messages, sessions, prekeys, tokens, TLS pins, unread state,
  server profile/avatar, block/mute/archive, reactions and their retry queue,
  and disappearing settings are stored per server. Switching saves the outgoing snapshot, restores the target snapshot,
  rebuilds the API client, re-authenticates, and resumes delivery.
- 1:1 text messaging with optimistic send, a persistent encrypted outbox
  (persist-before-send, resend the same ciphertext), failed-send retry, unread
  counts, clear chat, and restart persistence.
- Foreground and background delivery through a data-sync foreground service,
  WebSocket mailbox events with REST polling fallback, reconnect, mailbox ACK,
  deduplication by sequence, and sender-name notifications with the cached
  contact avatar and conversation deep links. Inactive servers can opt into
  background REST sync, show unread counts in the server switcher, and deliver
  notifications whose deep link switches to the matching server. Notifications
  are grouped per server with one silent InboxStyle summary; child IDs and group
  keys are stable and never contain display names. Notification text never
  includes message content when privacy mode is on. Child notifications for the
  active server also support direct reply, mark-read, and archive actions with
  active-server validation.
- Optional UnifiedPush OS wake via the official Android connector 3.1.0. The app
  selects an installed distributor (for example ntfy), registers one app-wide
  instance, sends its endpoint to the active relay with the bearer token, and
  treats a push as a content-free wake that starts the existing delivery service
  or a bounded sync window. No Google/Firebase dependency and no push payload
  content is parsed. The wake body is unencrypted because it has no content;
  distributors that require RFC8291-encrypted Web Push payloads are not
  supported by this version. With no distributor installed the app stays on
  WebSocket/REST and Settings reports “Push unavailable — foreground service in
  use”. Distributor unregister, identity reset, and saved-server removal remove
  the relay endpoint where practical.
- TLS certificate pinning, first-use pin verification, signed server-hello
  verification, and rejection of a changed certificate. Pin provenance is
  persisted per server (`scanned`, `first_use`, `rotation`, `address_change`)
  and the UI never calls a first-use/TOFU pin verified or pinned; only an
  out-of-band fingerprint comparison is described as strong verification.
- Queued direct and group messages can be cancelled with confirmation. The
  exact encrypted outbox entry and any controls for the same message are
  removed, the bubble becomes `CANCELLED`, and ratchet/MLS state is preserved
  rather than rolled back. In-flight sends are refused.
- A signed group that reaches the terminal zero-member state after a sole
  owner leaves is kept as read-only history: the list row says “Group ended”,
  the chat hides its composer and member actions, and Group Info explains that
  no owner or members remain.
- Read receipts, typing indicators, and safety-number verification.
- QR display and QR scanning for contact exchange.
- Local contact deletion from Contacts or Chat Info: removes the 1:1 chat and
  media, hides the contact, and retains a private profile/ratchet session so
  shared groups and later 1:1 messages keep working. This is not a block.
- Local Mute/Unmute for 1:1 chats and groups, with Off / 1 hour / 8 hours /
  1 week / Always choices, a muted indicator in the conversation list, and
  notification suppression in the foreground service. Timed mutes resume
  automatically; messages still arrive and are stored normally.
- Local Archive/Unarchive for 1:1 chats and groups, with an Archived sheet in
  Chats. Archiving does not delete messages or suppress delivery/notifications.
- Compose accessibility semantics: 48 dp icon targets, heading navigation,
  tab/radio selection state, field labels, and polite live regions for errors
  and progress. Real-device TalkBack, contrast, large-font layout, and
  localization still need verification.
- Disappearing messages per 1:1 chat or group (Off / 1 hour / 1 day / 7 days),
  plus burn-after-reading (8 seconds / 30 seconds / 2 minutes) in 1:1 chats and
  MLS groups. The lifetime travels inside the encrypted body; 1:1 burn uses
  receipts, group burn deletes local copies with a 24-hour sender fallback, and
  both remove local attachment files.
- Local message actions: long-press Reply/Quote, Copy text, Delete for me, and
  Mark unread in 1:1 and MLS group chats. The optional reply reference (quoted
  author Syna ID plus a <=200-scalar/<=800-byte preview) lives in encrypted
  `MessageBody` key 8. Delete-for-me removes one local row, cached attachment,
  and any pending outbox entry without touching server history or group
  membership. Mark unread is local-only: it never retracts or sends receipts.
- Encrypted emoji reactions in 1:1 and MLS group chats. Six allow-listed emoji
  (`❤️ 👍 😂 😮 😢 🎉`) travel as a `reaction` control body, never as chat rows.
  1:1 targets use the shared 32-hex message `protocolId`; group targets use
  `mls:<groupIdHex>:<seq>` and unlock only after the send response supplies the
  server sequence. Tapping the same emoji removes it, another emoji replaces it,
  and each sender has one reaction per target. Reactions are applied
  optimistically, queued per server as already-encrypted bodies (direct ratchet
  envelopes or MLS ciphertext) when the network is unavailable, retried from
  polling, and pruned with deleted, cleared, expired, or trimmed messages.
  Receiving a reaction never appends a row or notifies; unknown control kinds
  and unknown emoji are dropped. Message bubbles show aggregate chips with a
  count and an accent ring for self, and long-press offers the six-emoji quick
  row in both chat types.
- Text message editing in 1:1 and MLS group chats. The original sender can
  long-press an unexpired outgoing text bubble to edit it; the dialog is
  pre-filled with the current text and enforces the 8,000-scalar / 16,000-byte
  limits. Edits travel as an `edit` control body (kind 6) targeting the same
  1:1 `protocolId` or `mls:<groupIdHex>:<seq>` reference as reactions, never as
  a new chat row. The bubble updates optimistically with a subtle `edited`
  marker, and receiving an edit updates the existing text in place without
  notifying, marking unread, or duplicating a search hit. Queued edits reuse
  their exact ciphertext on retry, drop on permanent 4xx errors, and are pruned
  with deleted, cleared, expired, or evicted target messages and on server
  switch.
- Per-conversation drafts in 1:1 chats and groups. Typed text is saved per
  server after a ~300 ms pause, bounded to the message limits (8,000 Unicode
  scalars / 16,000 UTF-8 bytes), and whitespace-only input removes the entry.
  Chats shows `Draft: …` in the accent color instead of the last-message
  preview; the stored draft is cleared when the composer sends text, an
  attachment, or a voice message (including a failed send with an outbox retry).
- Message forwarding with a searchable multi-select picker of visible
  contacts and joined groups (current conversation excluded, up to 10 targets).
  Targets are forwarded sequentially, and the result reports the success count
  or the failed conversation names without echoing message content. Text is
  re-sent as a normal message with the target's current timer settings and no
  quote.
  Attachments uploaded by this device reuse the encrypted blob and grant it to
  the 1:1 recipient or every current group member; received attachments are
  decrypted locally and re-encrypted into a fresh blob because only the
  uploader can add grants. Missing local attachment files fail with a prompt to
  open the original. Burn-after-reading TTLs and reply references are never
  copied.
- In-conversation search in 1:1 and group chats: local decrypted text and
  attachment file names, capped at 50 newest matches, tap-to-jump with a brief
  bubble highlight; no relay search.
- Local pinned messages per conversation (max 20, newest-pinned first) with a
  header pin count/banner, jump/unpin sheet, and automatic pruning when the
  target is deleted, expired, evicted, or the conversation is cleared. Pins are
  local-only and never sent to the relay.
- Pinned conversations and local contact nicknames, both scoped per server;
  nicknames override the 1:1 display name in Home, chat headers, search, reply
  quotes, and notifications.
- Settings storage view and safe cleanup: shows encrypted attachments,
  decrypted media cache, other cache, avatar cache, and encrypted state size;
  only `cache/` is cleared, never `files/`, keys, or messages.
- Android share-target intake for plain text and a single image/file, with
  active-server/contact/group selection and bounded input. Contact cards are
  shareable as plain text without server metadata.
- Notification permission/channel health in Settings with a permission request
  or app-notification-settings deep link and refresh on resume.
- Six selectable launcher icons via enabled `activity-alias` components, with a
  default Black · Melting icon and Settings previews.
- Verified group system-event rows from the signed event history (“A added B”,
  “B left”, rename/photo/role changes), interleaved with messages.
- Local plain-text 1:1 chat export through SAF, with a plaintext warning and no
  attachment bytes/keys in the transcript.
- Dynamic launcher shortcuts for up to four recent conversations, including
  cold start and cross-server navigation.
- Local Block/Unblock in Chat Info: blocked direct envelopes are decrypted to
  keep the ratchet synchronized and then discarded without storage or
  notification. Group messages and group membership are unaffected. The block
  list is local; report/moderation endpoints are not implemented.
- Signed display-name and avatar profile updates: bundle rebinding, contact
  refresh, verified avatar download, and server-visible metadata changes without
  rotating identity keys.
- User avatars: server storage under `SYNA_AVATARS`, authenticated upload/fetch/
  delete, 2 MiB JPEG/PNG/WebP validation, 512 px client fit/re-encode without
  cropping the full frame, hash
  binding in the signed identity document, and avatar display in chats, contacts,
  profile, chat info, and group member lists. Contacts store the highest signed
  `profile_version` and ignore rolled-back name/avatar updates. Chat Info can
  refetch a contact's bundle and avatar on demand. Profile fan-out is queued per
  peer until the envelope is accepted and retried on sync/reconnect, so an
  offline member does not permanently miss a profile change.
- Server setup/invite QR from the desktop GUI, including TLS fingerprint
  pinning before the first HTTPS request.
- Encrypted image/file attachments: pick, encrypt, upload, grant, download,
  verify, and render. Local copies are AES-256-GCM encrypted under an Android
  Keystore key; previews/open use a short-lived decrypted cache via `FileProvider`.
- v1 groups: create, rename, add/remove members, owner-signed promote/demote
  with confirmation warnings, admin member/name/photo/invite management, signed
  membership sync, owner-to-member ownership transfer with typed confirmation
  and an admin demotion, legacy pairwise fan-out and MLS message fan-out for new
  groups, sender labels, unread state, group info, Owner/Admin/Member labels,
  owner/admin invite links with join-request approval and retry add, and
  owner-or-admin group avatars with verified hash caching.
- Encrypted voice messages: 5-minute/10 MiB recording cap, blob encryption and
  grants, waveform playback with progress/seek, 1x/1.5x/2x speed, single-player
  coordination, and explicit failure state in 1:1 and group chats.
- Full-screen chat-info photo viewer with pinch/double-tap zoom, bounded pan,
  SAF save, and FileProvider share without extra storage permission.
- Encrypted local state with Android Keystore AES-256-GCM; backups disabled.
- Themes, appearances, patterns, built-in/custom chat wallpapers, whole-UI
  scaling, and a full-screen chat info page.

### Server GUI (`server-gui/`)

- Compose Desktop first-run wizard and settings for binary, database, bind,
  TLS, blob/avatar storage, and advertised URL; local hot backup via
  `SYNA_BACKUP_DIR` with an explicit private-key warning.
- Supervises the Rust server, parses startup output, redacts codes from logs,
  shows server ID/fingerprint, and keeps an in-memory log.
- Displays setup/invite codes with reveal controls and a `syna://setup` QR that
  carries the server URL, mode, code, and TLS fingerprint.
- Reachability/NAT guidance for loopback, advertised URL, TLS/scheme, and the
  lack of built-in tunneling. A **Test URL** probe fetches `/v1/server` through
  the public endpoint, compares the certificate fingerprint and server ID, and
  sends no credentials. The headless server prints an optional `syna://setup`
  link when `SYNA_ADVERTISE_URL` is set.

## Deviations from the design

| Area | M1 behavior | Required for production |
| --- | --- | --- |
| Transport | TLS 1.3, pinned self-signed cert, signed hello; auth binds to a per-connection RFC 9266 exporter by default when the relay advertises `tls-exporter`, and to the certificate fingerprint for relays that do not. TLS-terminating HTTP proxies are unsupported; use port forwarding, a VPN overlay, or TCP/TLS passthrough | Remove the fingerprint fallback and add proxy-aware transport |
| Events | WebSocket mailbox events for the active server in a foreground service, REST polling fallback, configurable REST background sync for inactive servers, and optional UnifiedPush wake delivery (requires a user-installed distributor; content-free payloads; no Google/Firebase) | Simultaneous all-server event streams, distributor availability UX, and resolution-time SSRF/egress checks for push endpoints |
| Payloads | Canonical `MessageBody` union for text/image/file/voice/profile with optional encrypted `ReplyRef` (key 8), sent as raw canonical bytes with no `Payload`/`MessagePayload` wrapper; typing is empty plaintext; receipts are `{1: version, 2: [mid…]}` sorted and deduplicated; payloads are padded to 12 canonical buckets (512 B–1 MiB) inside the AEAD plaintext; 1:1 messages support burn-after-reading (8 s/30 s/2 min) with mandatory receipts, and MLS groups support local-only burn with a 24 h sender fallback | Implement the §6 payload union, `ReceiptPayload` state, `TypingPayload`, group receipt aggregation, and server-side burn erasure |
| Decoder strictness | Strict v1 decoders reject unknown map keys at every wire layer (message body, header, envelope, group event, identity document, prekey bundle), reject a non-null v1 envelope `sig`, and reject reserved type 5; unsupported versions still return a distinct version error | External protocol fuzzing and broader known-answer coverage |
| Prekeys | One SPK + one OPK, best-effort first fetch | OPK pool, atomic claim, replenishment, multi-device |
| Admission | Persistent owner-issued invites with Argon2id hashes, signed nonce-bound admission, 7-day default TTL, list/revoke, and `max_uses` 1..100 | Server-GUI invite management, remote admin, invite audit UI, and idempotent retry after a lost admission response |
| Reset account | Signed `DELETE /v1/identity` with owner/group preconditions, hard deletion, local wipe only after server success, typed `RESET`, and the device credential when configured; server-owner transfer is available first from Server details | Tombstone/180-day purge, strict idempotency after a lost response, group leave, and a retry path for a failed local wipe |
| Server identity | Seed stored in SQLite | Documented rotation/compromise procedure in `docs/security/key-compromise-runbook.md`; seed still in the database (OS keychain/HSM wrapping open under SRV-09) |
| Storage | Indexed encrypted SQLite row store: AES-GCM rows for flat meta, per-server state, and per-message `ChatMessage` JSON; a last-good snapshot that is advanced to an exact copy of live in the same final transaction that clears the save marker; schema v3 with transactional v1→v2 message-row and v2→v3 keyed-hash migrations; per-server SHA-256 change detection and per-message HMAC-SHA256 `payload_hash` under a separate non-exportable Keystore key (`Syna/state/message-hash/v1` domain); batched saves with a recovery marker; 5,000-message cap per server. Message ids/peer/timestamp/outgoing/kind/expiry are plaintext index metadata (documented leak). Android instrumentation tests run against real SQLite for first/incremental save, message-row AAD, close/reopen, delete without snapshot resurrection, corrupt-live-row promotion, stuck save-marker recovery, schema markers, and a separate-process SIGKILL after the first server batch (last-good promotion, no partial rows) | A v2→v3 keyed-hash migration fixture, a blind index for message text search, plaintext-metadata threat-model sign-off, and lazy per-conversation loading instead of reconstructing every message on load |
| Multiple servers | One identity with isolated per-server snapshots, switcher/add/manage UI, configurable REST background sync for inactive servers, and per-server grouped notifications; only the active server keeps a WebSocket | Simultaneous all-server WebSocket streams and a server-management console |
| Identity profiles | Signed profile-update message plus prekey-bundle rebind; the server rejects a lower `profile_version` on bundle upload | Dedicated `PUT /v1/profile` with full server-side avatar ownership and version checks; Unicode normalization |
| Avatars | One user, group, and server-visible avatar, MIME/size checked, no server transcode; Android fits the complete frame into a square with a dimmed background instead of cropping | Interactive pan/zoom fit, decoder-side dimension validation, moderation policy |
| Wallpaper | Built-in backgrounds plus app-private custom photo | Hardened media import and thumbnail generation |
| Groups | MLS (RFC 9420) for new groups: identity-key credentials, one-time KeyPackages, single-copy group message log with rate/row/byte caps, multi-group state snapshots, add/welcome, application messages carrying raw `MessageBody` bytes (no sender-signed `GroupMessage`/`body_hash` wrapper), owner-led delegated admins with owner-signed promote/demote, admin-signed add/remove/rename/avatar state, owner/admin removal of ordinary members, member self-remove proposals with owner auto-commit, signed owner-to-member ownership transfer (outgoing owner becomes admin, new owner controls subsequent commits), client-enforced owner-or-admin commits, signer identity from MLS, local-only group burn-after-reading (8 s/30 s/2 min, sender 24 h fallback), and owner/admin-managed group invite links with a server-side join-request queue (redemption never grants membership; approval still runs the admin-or-owner signed state and KeyPackage/MLS add) | Legacy pairwise groups need migration, target `GroupMessage` wrapper or a revised §7, group receipt aggregation, and server-side burn erase guarantees; older clients must upgrade before relying on commit-manager enforcement |
| Attachments | Encrypted images/files work; shipped descriptor keys 1-9 (`blob_id`, `key`, 4-byte `nonce_prefix`, plaintext/ciphertext size, `plaintext_sha256`, `mime`, `file_name`, `duration_ms`); fixed 256 KiB chunks with nonce `nonce_prefix || u64be(index)` and AAD `u64be(index) || u64be(plaintext_size)`; 25 MiB client cap; Rust chunk/session APIs and Android upload/download stream one chunk at a time with resumable chunk state and Range downloads (legacy single-PUT relays fall back to a streamed body); unfinished reservations can be cancelled with `DELETE /v1/blobs/{id}` and release quota immediately, with committed/granted blobs protected | §8 target descriptor and tagged chunk AAD, thumbnails, quotas in UI, and device E2E for chunk-resume and Range downloads |
| Contacts | Delete is local-only: hides the contact, removes 1:1 history, and keeps a hidden profile/session for shared groups and later messages. Block is a separate local direct-message discard list | Report policy and server-side moderation controls |
| Recovery | None | None in v1 by design |

## Verification performed

- `cargo fmt --check`
- `cargo clippy --workspace --all-targets -- -D warnings`
- `cargo test --workspace`
- `cargo test -p syna-server --test push` (endpoint registration, SSRF
  rejection, unauthorized access, coalescing, push failure isolation)
- `./gradlew :app:assembleDebug`
- `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug`
  (including pure UnifiedPush validation/status tests)
- `./gradlew :app:connectedDebugAndroidTest` on emulator-5554 (API 35):
  8/8 real-SQLite instrumentation tests passed, covering empty/first-save
  round trip, incremental message-row AAD, WAL close/reopen, message deletion
  without snapshot resurrection, corrupt-live-row promotion, stuck
  `save_in_progress` recovery, schema/recovery markers, and a real separate
  process SIGKILL after the first server batch but before the final
  snapshot/meta transaction. The killed process left `save_in_progress=1` and a
  partially updated live row; reopening promoted the baseline snapshot (A/C),
  not the partial target (B/C or B/D). This is not a power-loss/media-failure
  test. Run this task on a dedicated test emulator/device: the Android Gradle
  Plugin may uninstall the app after the connected run and clear its private
  state.
- `cd server-gui && ./gradlew test`
- Current tree: **487 Rust tests, 433 Android JVM tests, and 98 server-GUI tests, 0 failures**; formatting, Clippy, and Android lint are clean.
- Two Android emulators on one local relay over HTTPS with a pinned certificate:
  - owner setup and invite join;
  - contact exchange, bidirectional encrypted text;
  - read receipts and safety-number verification;
  - server restart, app restart, continued ratchet;
  - offline send failure and manual retry;
  - encrypted image attachment upload/download and server-stored ciphertext;
  - group creation, member sync, bidirectional group text/image/voice, group info,
    owner-set group avatar propagation to the member, and signed avatar clearing;
  - foreground-service delivery, sender-name notification with the cached
    contact/group avatar as the large icon, deep link, and per-chat mute
    notification suppression;
  - a second relay added to the same identity, contacts/groups/messages/server
    profiles isolated per server, switch-back restoration, per-server background
    delivery while another server stayed active, unread counts in the switcher,
    notification deep link switching to the source server, and persistence across
    process restarts;
  - server identity and TLS certificate stable across restarts; reconnect refuses a
    changed server ID or identity fingerprint; TLS 1.3 succeeds and TLS 1.2 is
    rejected with a protocol-version alert;
  - changed TLS certificate rejected by the pin, then restored successfully;
  - auth re-issued after token deletion using the certificate-binding exporter;
  - local contact deletion from Contacts and Chat Info, hidden-profile group
    continuity, and automatic re-surfacing after a new 1:1 message;
  - owner editing server name/photo and a member receiving the signed profile
    name and server avatar in the server chip;
  - avatar upload, encrypted profile propagation to the other emulator, verified
    fetch/render, process-restart persistence, and avatar removal;
  - an 8000 px source image downscaled before upload without an OOM, deleted
    avatar cache automatically refetched, stale cache files pruned, and the
    server rejecting a rolled-back `profile_version`;
  - owner-managed bans: create/list/unban from Server details, a real member
    losing its token and showing `Offline` with `identity is banned`, then
    reconnecting after unban;
  - profile edit while the relay was stopped, followed by automatic profile
    upload and delivery after the relay restarted;
  - a local hot backup produced a SQLite snapshot and file set while the relay
    kept running, with the private-key warning shown in the Server GUI;
  - multi-server notification grouping: a background child and its silent
    per-server summary shared one hashed group key, with the correct server and
    conversation titles;
  - server-owner transfer A→B→A: the SQLite owner row moved, A lost the owner
    buttons, B gained them after the 30 s role refresh, B could open Bans, then
    the reverse transfer restored A;
  - group image burn: an 8 s burn `syna-test.png` was visible on B and vanished
    after roughly 8–11 s, while A kept the sender copy;
  - reply quotes in 1:1 and group chats, local delete-for-me, and mark-unread
    with the Home unread badge;
  - per-chat draft persistence and a text forward from Ren3 to BurnTestGroup;
  - the in-app Chat Info photo viewer opened a group image with filename,
    Close, Share, and Save actions;
  - notification child `dumpsys` shows three actions (reply, mark read,
    archive); the action policies are JVM-tested, but the shade tap UI was not
    automated;
- The server database was inspected during the run; only ciphertext envelopes
  were present, and ACKs removed delivered rows.

## 2026-11-30 audit remediation

The first P0 batch from the independent audit is implemented and verified:

- Ratchet decryption is transactional; a forged or replayed envelope cannot
  advance or poison the session state.
- Android uses a persistent encrypted outbox: session state and ciphertext are
  stored before the network call, and retries resend the same envelope.
- Group messages validate the sender against the current signed member list and
  epoch; a partial prepare failure sends to no one.
- Bearer tokens are stored as SHA-256 digests, rotated on re-authentication, and
  old plaintext rows are removed on upgrade.
- Authentication uses stateless HMAC nonces with a bounded replay cache.
- Envelopes have a 30-day TTL, a 1 MiB ceiling, a 1 GiB per-identity queue, and
  per-identity send rate limiting.
- `DELETE /v1/identity` requires a fresh identity signature in addition to the
  bearer token and refuses server owners and active group members. Android's
  Reset account flow uses typed confirmation plus the device credential when
  one is configured, and keeps local data on failure.
- Server details exposes owner-only **Transfer ownership** with a manual Syna ID,
  typed `TRANSFER`, the device credential when configured, immediate local
  demotion, and a `GET /v1/me` refresh at the existing profile-sync interval so
  the promoted member becomes owner without a new polling loop. Group ownership
  is not transferred by this action.
- Admission is multi-member: the owner creates persistent invites from the
  authenticated client (`POST /v1/invites`, list/revoke), codes are stored as
  Argon2id hashes, and redemption is an atomic `uses` increment. Setup and invite
  requests carry a single-use `GET /v1/server` nonce plus an Ed25519
  `AdmissionTranscript` binding server, mode, invite ID, and bundle hash. The
  legacy one-invite-per-process flag is gone.
- Group members can leave through a signed `Leave` event and
  `POST /v1/groups/{id}/leave`; the local group stays as read-only history.
  Owners with remaining members must transfer ownership or remove them first.
  Group responses carry the latest event and actor signing key so remaining
  members can verify a leave even after the leaver deletes their identity. The
  owner client automatically re-signs a member-signed successor state, and new
  members fetch the owner bundle when it is not yet in Contacts.
- Group ownership transfer is signed by the outgoing owner and verified through
  the dedicated event-plus-successor transition. The server swaps the member
  mirror atomically, so the old owner becomes an admin that may still manage
  members, invites, and join requests while the new owner gains owner-only
  role, transfer, and delete controls. The client shows an owner-only
  **Transfer ownership** action with a member picker (self excluded), a warning
  that the outgoing owner becomes admin, and typed `TRANSFER` confirmation; sync
  verifies the transfer and the new owner re-signs the successor before using
  owner controls.
- Group role management is owner-only: Group Info shows Promote on ordinary
  members and Demote on admins, each behind a warning that explains the gained
  or lost admin controls. Admin-signed member adds/removes, renames, and photo
  changes are verified through the dedicated admin transition; ordinary members
  see read-only management, and stale or already-applied role changes surface an
  error instead of silently overwriting newer state. Group Info exposes invite
  links and pending join requests to owners and admins; approval records the
  deciding manager and then runs the existing admin-or-owner add/welcome path,
  with a Retry add action while an approved request waits for membership.
- Identity deletion writes a tombstone that blocks re-registration with a cached
  bundle and makes a lost-204 retry idempotent with a fresh signature and nonce.
- Cross-ratchet out-of-order messages are retained via `previous_chain_length`
  skipped keys, and used ratchet public keys are tracked for bounded replay defense.
- A profile-only bundle re-upload no longer resets one-time-prekey delivery; a
  consumed OPK stays consumed until the client rotates it.
- Three-member groups are verified end to end (owner + two members, fan-out,
  automatic member discovery, member leave, owner repair, and rename).
- MLS groups for 50+ members are live for new groups: one-time KeyPackages,
  Welcome/Commit log, single-copy application messages, owner removal, and member
  self-remove proposals. Legacy pairwise groups require migration.
- A changed contact signing key clears the verified badge and shows a blocking-style
  warning in Chat Info until the safety number is compared again.
- Local search results can open the conversation anchored at the matching message.
- UX hardening: in-chat errors, key-change banners, MLS joining/repair states,
  searchable member pickers, scrollable onboarding, and retained removed-group
  history. See [UX review](reviews/2026-12-01-ux-review.md).
- The Servers sheet can remove an inactive server's local state after confirmation;
  the server account and other servers are untouched.
- Group Info can clear local group history without leaving the group or changing
  server membership.
- Android's encrypted state store is a SQLite row database (`state.db`) with
  per-server and per-message AES-GCM rows, a last-good snapshot advanced
  atomically with each successful save, and transactional v1→v3 migrations;
  legacy `state.bin` data is migrated once and retained as a fallback.
- Local attachments are stored as AES-256-GCM `.enc` files under an Android
  Keystore key and decrypted into `cacheDir/syna-open` only when the UI opens
  them. The cache is cleared when the app backgrounds or the chat closes; files
  are materialized on tap, and corrupt copies are replaced by a re-download.
  Legacy plaintext attachment files migrate in the background on startup or on first use.
- Session payloads are padded to 12 canonical buckets inside the AEAD plaintext;
  malformed padding is rejected without advancing the ratchet.
- 1:1 chats support burn-after-reading (8 seconds/30 seconds/2 minutes). The
  recipient's first view fixes its local deletion time and sends one minimal
  receipt; the sender starts its own deletion timer when that receipt arrives
  (or 24 hours after send if none arrives). Read receipts stay off by default.
- Read receipts and typing indicators are off by default and can be enabled in
  Settings; no receipt is sent merely by opening a chat.
- Chat Info and Group Info index local media, files, and links. Notifications now
  route every new message per server/conversation with bounded persisted dedupe.
  Local search lists matching messages with a context snippet, newest first.
- Authentication has a per-identity token bucket on top of stateless nonces, and
  CBOR decoding rejects non-canonical input.
- The owner setup code is verified against a persisted Argon2id salt/hash with a
  15-minute TTL, 10-attempt lock, pre-hash short-circuit, and a global setup
  bucket. An unclaimed restart rotates the code; the raw code exists only in
  process memory for the startup line.
- Release builds refuse cleartext HTTP; debug builds keep a local-HTTP overlay.
  HTTPS first use without a scanned fingerprint requires an explicit
  trust-on-first-use confirmation. `FLAG_SECURE` is enabled globally.

## 2026-12-02 audit-3 remediation

The third internal review is recorded in
`docs/reviews/2026-12-02-security-audit-3.md`. Its P0 and P1 findings are fixed:

- The encrypted SQLite store now advances its last-good snapshot in the same
  final transaction that clears the save marker; a crash or corrupt live row
  promotes a coherent previous state and cannot resurrect deleted or burned
  content.
- Per-message `payload_hash` is a Keystore-backed HMAC-SHA256, not an unkeyed
  digest of plaintext JSON. Incremental message rows also use the dedicated
  message AAD version, not the database schema version; a regression test now
  guards that boundary.
- Normal TLS connections derive the server ID and identity fingerprint from the
  signed hello's `serverPub`; copying the stored IDs with a different Ed25519 key
  is rejected.
- Legacy blob `PUT` streams to disk under a 16 MiB cap, with per-identity upload
  rate/concurrency limits. Chunk completion rehashes every chunk, and optional
  whole-ciphertext hashes are verified.
- Android treats blob-completion conflicts as failures, reconciles missing
  chunks through `/status`, verifies staging hashes before reuse, and cleans
  stale upload files.
- The admin bootstrap verifier checks the signed event against the successor
  owner, target, role, name, and avatar; full roster authenticity still requires
  the signed predecessor chain.
- Push wake bodies are opaque, registration rechecks bans/identity inside the
  transaction, registrations are rate-limited, and endpoints retire after
  repeated failures. The Android registration memo is invalidated on server
  loss, and approved-but-not-added join requests can be retried.

Remaining audit-3 P2 items are tracked in the review report and the pre-v1 list
below.

See `docs/reviews/2026-11-30-audit/p0-progress.md` for constants, tests, and
known boundaries. The remaining work is the pre-v1 list below.

## Before v1 Community is complete

v1 Community is deliberately **unaudited** and **not notarized by Apple**.
These are the remaining release gates for a self-hosted community build:

1. Produce a self-signed Android APK/AAB with published SHA-256 checksums and a
   detached signature over the checksum file; publish the unsigned macOS DMG
   (or the source-build path) with Gatekeeper instructions.
2. Run a real-device smoke test on Android and a macOS GUI smoke test on a Mac;
   cover send/receive, one attachment, one group, TLS pinning, and a restart.
3. Keep the audit packet, dependency/SBOM inventory, and automated security
   checks current; fix any internally known critical/high finding before release.
4. Keep the README and release notes explicit that the community build is
   unaudited and that macOS packages are unsigned.

## Before v1.1 Hardened is complete

These items are intentionally post-v1 and should not block the community
release:

1. Commission an external independent security audit and expand protocol
   fuzzing and known-answer coverage (X3DH/ratchet/SESSION_INIT, padding,
   payload unions, attachment chunk nonce/AAD, and target group-message vectors).
2. Replace the certificate-fingerprint auth binding with a per-connection
   RFC 9266 TLS exporter, ideally by moving client transport into Rust, and add
   proxy-aware transport support.
3. Add a blind index for message-text search and lazy per-conversation loading.
4. Replace best-effort OPK delivery with a server-side atomically claimed OPK
   pool, and finish voice transcription.
5. Ship a PQ-ready backup recipient and a rotation drill for the backup
   passphrase; the sealed Argon2id + AES-256-GCM archive itself is now the
   supported off-host format (BKP-01..BKP-03, BKP-07).
6. Finish UnifiedPush deployment hardening: distributor-selection UX, real
   distributor and lock-screen E2E, encrypted-payload distributor support,
   resolution-time SSRF/egress checks, and simultaneous all-server event streams.
7. Complete the accessibility/localization pass: real-device TalkBack checks,
   large-font layouts, and Android string extraction.
8. Expand server management (remove/disable a server, per-server storage
   controls) and finish the aggregate multi-server inbox.
9. Add Apple Developer ID signing/notarization only if the project decides to
   pay for it; self-signed Android distribution and unsigned macOS artifacts are
   the supported free path.
