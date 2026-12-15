# Syna Threat Model

Status: M0 design document. This is not a security audit; Syna has not been audited.
It uses RFC 2119 keywords (MUST, MUST NOT, SHOULD, SHOULD NOT, MAY) where normative and
is subordinate to `docs/00-decisions.md`. M0 review resolutions are recorded in
`docs/m0-resolutions.md`.

## 1. Purpose and scope

This document defines what Syna v0.1 protects, against whom, and what it does not. It
covers the Android client (Compose UI, Rust core over UniFFI, Keystore, encrypted
storage), the self-hosted Rust server (relay, offline queue, blobs, invites, admin API,
backup), TLS 1.3/HTTPS/WebSocket, 1:1 sessions, groups v1, attachments, multiple saved
servers with explicit switching and optional inactive-server REST sync, and
administration. Federation, multi-device, calls, post-quantum, key transparency,
simultaneous multi-server "ALL", LAN Link, and non-Android clients are out of scope;
future features MUST NOT inherit these claims without review.

## 2. System and trust boundaries

```
[Compose UI] --UniFFI--> [Rust core: keys, protocol, storage]
      |                        |
 Android Keystore      encrypted SQLite/files
      |
 HTTPS REST + WSS events, pinned server identity
      |
[untrusted relay: SQLite ciphertext + metadata, blob ciphertext]
      |
 local admin token / signed admin API -> [server GUI / remote admin]
```

- **B1 UI/core.** The UI makes no cryptographic or authorization decisions; the Rust
  core MUST enforce them and MUST NOT expose raw keys to Kotlin.
- **B2 core/OS.** The core trusts Android Keystore, file-based encryption, the lock
  screen, and an unrooted OS; a rooted or unlocked device is outside the guarantee.
- **B3 client/server.** The server is an untrusted relay for confidentiality and
  integrity, trusted only for availability, conditionally.
- **B4 server/admin/disk.** Administrators operate the service but must not read
  message content; the admin API is a separate boundary. Database and blobs hold
  ciphertext plus metadata; server backups contain the same data plus the server
  identity and TLS private key, sealed by default with Argon2id + AES-256-GCM
  (BKP-01) and protected by a passphrase kept in a separate file.
- **B5 build/release.** APK, server binary, dependencies, and release channel are in the
  integrity trusted base, outside the E2EE claim.

## 3. Assets

- Identity signing/DH keys, session keys, plaintext history, group state, file keys, and
  the at-rest key: impersonation, content, and local-history exposure.
- Server identity key, admin keys/tokens, setup/invite tokens, and the backup
  tree: server control and full metadata/ciphertext exposure.
- Metadata: social graph, recipient sets, group membership, display names, group names,
  user/group/server avatar images, server profile and badge attestations, attachment blob
  IDs, timing, sizes, and IPs; availability.

## 4. Adversaries

| ID | Adversary | Capabilities and goals | In scope |
|---|---|---|---|
| A1 | Passive network | Observes TLS records, IPs, timing, sizes; cannot break TLS 1.3. Goal: traffic analysis. | Yes, partial |
| A2 | Active network | Blocks, delays, reorders, replays, relays, or presents a wrong TLS endpoint; cannot forge the pinned identity or AEAD. Goal: impersonation, downgrade, DoS. | Yes |
| A3 | Malicious server operator | Controls database, blobs, server key, admin API, and code; withholds prekeys, drops/replays, equivocates, stores group-event mirrors. Goal: content, impersonation, graph, DoS. | Yes; content/identity integrity MUST hold |
| A4 | Malicious group member | Authorized to group content; leaks, screenshots, forges names, sends crafted events, replays, escalates. | Yes; role/event integrity MUST hold |
| A5 | Stolen/lost device | Has hardware; locked resists extraction, unlocked/rooted does not. Goal: history, identity, group access. | Yes; no remote wipe/recovery; optional local panic wipe |
| A6 | Compromised OS/root | Reads memory/Keystore use while unlocked, hooks UI, reads notifications, bypasses pinning. | Yes; outside E2EE |
| A7 | Metadata observer | Network, server, host, or legal process. Goal: graph, membership, activity, location. | Yes; metadata is not hidden |
| A8 | Supply chain | Compromised crate, toolchain, CI, signing key, or release channel; AGPL contamination. Goal: backdoor or key theft. | Yes; process controls only |
| A9 | Spam/abuse/Sybil | Leaked invites, many identities, bulk messages, harassment, illegal content, resource exhaustion. | Yes; rate limits/bans only |
| A10 | Coercer/legal authority | Compels unlock, admin cooperation, or disclosure; observes screenshots. | Yes; no duress resistance |

## 5. Assumptions

- Ed25519, X25519, HKDF-SHA256, SHA-256, and AES-256-GCM are secure with fresh
  randomness and domain separation. Implementations use audited, permissively licensed
  Rust crates; no primitive is hand-written and no AGPL library is linked.
- TLS 1.3 is correctly configured; the client verifies the pinned server identity
  before authentication. TLS 0-RTT is not used for auth, registration, or envelopes.
  Hostname-valid certificates are recommended; app-layer server identity pinning is
  mandatory and is the authority for the server identity.
- Android Keystore is hardware-backed where available; the device is locked and
  unrooted; Android auto-backup and adb backup are disabled for app data.
- The server host is not compromised beyond A3; administrators use dedicated keys and
  follow backup and break-glass procedures. The append-only audit log is application-
  level and is not tamper-evident against root.
- Users compare safety numbers/QR codes out of band for high assurance; invite links
  travel over an authentic channel. A safety number proves that both sides see the same
  identity keys; it does not prove real-world identity.
- v1 is single-device. The device key is the identity key (`device_id = 0`); the schema
  reserves a separate-device certificate for future multi-device support.
- Display names and group names are signed metadata visible to the server in v1. They
  are not message content and are not indexed or logged by default.

## 6. Security invariants

- **I1 Confidentiality.** The network and server MUST NOT obtain message plaintext,
  session keys, identity private keys, file keys, or the contents of uploaded address
  books. The server MAY see the documented metadata (routing, membership, display
  names, group names, user/group/server avatars, server profile and badges, blob IDs,
  timing, sizes, IPs).
- **I2 Integrity/authenticity.** Recipients MUST detect modification; messages MUST
  bind sender identity and intended recipient/device.
- **I3 Identity binding.** A Syna ID MUST match the first 128 bits of SHA-256(identity
  signing key); identity documents, prekeys, and profiles MUST verify or fail closed.
- **I4 Forward secrecy.** After a ratchet and key deletion, current-state compromise
  MUST NOT reveal earlier messages, except bounded retained skipped keys.
- **I5 Post-compromise recovery.** After an uncompromised DH ratchet, future messages
  SHOULD resist prior state compromise; continuous endpoint compromise defeats this. A
  bounded 1:1 session lifetime with explicit rekey limits how long one established
  session remains current, but it is not PQ forward secrecy: the root ratchet stays
  classical after establishment.
- **I6 Group integrity.** Membership events MUST be signed, authorized, epoch-chained,
  and ordered. The server stores a routing/sync mirror but MUST NOT invent membership.
  Clients MUST verify the event chain. Removed members MUST be excluded from future
  sender fan-out; this is sender-enforced, not cryptographic revocation.
- **I7 At rest.** Client state, history, and keys MUST be encrypted, with the data key
  wrapped by Keystore where available. The server stores ciphertext plus the documented
  metadata; logs MUST NOT contain plaintext, tokens, or secrets.
- **I8 Administration.** The admin API MUST NOT decrypt content. Admin actions MUST be
  authenticated and audited at the application level. Setup tokens MUST be single-use,
  short-lived, and hashed.
- **I9 Fail closed.** Unknown versions/suites, bad signatures, non-canonical encodings,
  failed AEAD tags, and invalid group epochs MUST reject, never fall back silently.
- **I10 No recovery.** Release builds MUST NOT contain backup, export, migration,
  multi-device linking, seed phrases, or hidden recovery. There is no identity-key
  rotation in v1.
- **I11 Retry safety.** Retransmission and idempotent retries MUST NOT reuse a message
  key or duplicate plaintext in the UI.

## 7. What E2EE does not protect

- **Metadata.** The server sees sender/recipient mailboxes, timing, sizes, group IDs and
  epochs, recipient sets, attachment blob IDs, display names, group names, user/group/
  server avatar images, server profile and badges, IPs, and acks. The network sees TLS
  endpoints and traffic shape. There is no sealed sender, mixnet, or fan-out count
  padding in v1. Self-hosting reduces third-party exposure, not metadata.
- **Endpoint compromise.** Malware, root, a compromised OS, an unlocked device,
  accessibility abuse, screenshots, notification previews, and the clipboard can read
  plaintext. Keystore limits extraction, not use by a compromised OS.
- **Clipboard.** Message-body copies set Android 13+ sensitive-clip metadata so the
  system overlay does not preview them, but clipboard managers, root, older Android
  versions, and apps that read the clip can still capture the text. Syna does not claim
  automatic clipboard clearing.
- **Recipients.** A recipient can copy, forward, screenshot, or publish anything; E2EE is
  not DRM and does not prevent leaks by authorized members.
- **Disappearing messages.** Per-chat TTL and burn-after-reading are client-enforced.
  Screenshots, notification previews, modified clients, local backups, and recipients can
  retain content. The server can expire queued ciphertext but cannot recall delivered
  copies. Burn receipts are a coordination mechanism, not proof of deletion.
- **Avatars and server profile.** User, group, and server avatars are server-visible
  metadata in v1; the server can read and serve them. The relay strips common container
  metadata (EXIF/XMP/IPTC/comments and PNG/WebP equivalents) before storing an upload, but
  this is not a content-safety or anonymity guarantee. Identity avatars are served only to
  the owner, a shared live-group member, or a retained envelope contact, which stops
  unrelated members from confirming a Syna ID and reading its picture; the relay still sees
  those relations. Group and server avatar names/bytes remain server-visible. Server badges
  are signed attestations from pinned issuer keys, but they are trust signals, not proof
  that a server is honest, secure, or well moderated. A malicious or compromised server can
  still display misleading UI to its own users.
- **Coercion.** There is no duress mode, hidden volume, or deniability claim. An optional
  user-initiated panic wipe may destroy local keys/history in a later milestone, but it
  is destructive rather than deniable and does not resist coercion.
- **Modified clients.** There is no attestation. A modified APK or malicious member
  client can exfiltrate plaintext, and the server cannot detect it; users trust the
  release signing key and distribution channel.
- **Availability/censorship.** The server can drop, delay, ban, or withhold prekeys; a
  self-hosted instance can be blocked or seized, with no federation fallback.
- **Server equivocation.** A malicious server can partition groups, withhold signed
  events, or show different messages to different members. Signed group messages and
  event chains enable out-of-band comparison, but there is no transparency log or
  consensus.
- **Identity loss.** Losing the identity key loses the identity permanently. Anyone who
  obtains it can impersonate that Syna ID indefinitely in v1; there is no rotation or
  revocation service. A reinstall creates a new Syna ID, not the same ID with a new key.
- **Safety-number scope.** A matching safety number proves key continuity for the
  compared identity keys; it does not prove who the person is in real life, and it
  cannot detect a compromised endpoint.
- **Spam/abuse.** E2EE prevents content scanning; invite-only registration, rate limits,
  blocks, and bans reduce abuse but do not eliminate it.
- **Resource exhaustion.** The relay enforces per-mailbox, per-group, per-blob, and
  per-avatar caps plus an aggregate per-identity storage ledger, a 4 KiB minimum blob
  reservation charge, constant-time maintained group-log counters, bounded background GC
  (including an age-gated orphan-file scan), per-IP and global unauthenticated buckets,
  4 MiB message-fetch pages, and a free-disk watermark. New group-mirror members must be
  currently registered on the relay and a mirror is capped at 256 members, bounding group
  fan-out and push work. These bound accidental and single-identity exhaustion but cannot
  stop a Sybil with many identities, a hostile host operator, or a network flood from
  consuming resources; those remain residual availability risks.
- **Post-quantum and supply chain.** v1 is vulnerable to harvest-now-decrypt-later.
  Power/timing/traffic side channels are not fully mitigated, and a compromised
  dependency, CI system, or release key defeats the design.
- **Audit integrity.** The server audit log is append-only relative to the application;
  a host root can tamper with it.
- **Deletion and old media.** Message ACK, retention, group purge, identity deletion, and
  blob/avatar expiry delete SQLite rows and unlink files; they do not securely overwrite
  freed pages, the WAL, filesystem snapshots, or backups. A bounded orphan sweep removes
  old unreferenced files, but a host operator, backup, or forensic image can retain
  deleted ciphertext and metadata. Bearer-only group purge and solo-owner delete rely on
  the short-lived bearer token plus an in-transaction role recheck; they do not require a
  fresh signature in v0.1.2.

### 7.1 Local state database metadata

Schema 4 blind-indexes the local message table (MET-02). Message JSON is still
sealed with AES-GCM, and the exact `peer_id`/group id, timestamp, direction,
kind, read state, and expiry now live only inside the sealed `ChatMessage`. The
clear index contains:

- `server_id` and `message_id` (needed for the row key and snapshot copies);
- `peer_bidx = trunc64(HMAC-SHA256(serverSubkey, "peer" || peer_id))` and, for a
  group row, `group_bidx = trunc64(HMAC-SHA256(serverSubkey, "group" ||
  group_id))`, where `serverSubkey = HMAC-SHA256(indexKey, domain ||
  server_id)`;
- `time_bucket = floor(timestamp / 6 h) * 6 h`;
- the keyed `payload_hash`.

The index key is a separate non-exportable Keystore HMAC key
(`syna-state-blind-index-v1`), not the data key and not the message-hash key.
Because the subkey is bound to `server_id`, the same peer on two servers
produces unrelated tags; two servers' rows cannot be joined by the local index.
Truncation to 64 bits is intentional: two different ids collide with
probability about `2^-64` per comparison, and a store with `n` conversations
has a birthday collision probability near `n^2 / 2^65` (about `3e-15` for one
million). A collision merges two local conversation buckets; it does not reveal
either id.

**What still leaks.** Equality and frequency remain visible. A copied database,
root, filesystem backup, or forensic access can still see how many rows exist,
which rows share a conversation (same `peer_bidx`/`group_bidx`), how many
messages each conversation has, and how many fall in each six-hour bucket. It
can therefore infer activity volume and approximate daily/nightly timing, but
not exact timestamps, direction, kind, read state, expiry, or the raw peer/group
id. The `server_id` itself is clear, so rows from the same store remain grouped
by server. The HMAC `payload_hash` still prevents offline confirmation of
guessed message text from the stored hash. Six-hour buckets also make ordering
within a bucket approximate: the chat list uses the newest bucket (message id
as a tie-breaker), and a conversation page can contain a few out-of-order
messages from the same bucket. Dropped pre-v4 tables may remain in SQLite free
pages on media that ignores overwrites; `secure_delete` is enabled and the
normal Keystore/sandbox protections still apply, but a forensic copy taken
before the pages are reused is outside the app's control.

Conversations are listed from an index-only summary that decrypts at most the
newest row per conversation; unread counts still come from the sealed `read` and
direction fields held in memory. Opening a chat renders pages read through
`conversationWindow`, and scrolling to the top asks for one older page keyed by
the oldest `(time_bucket, message_id)`; the newest page is refreshed when the
sealed message list changes. Search is not encrypted: the chat screen searches
the open conversation, and global search reads only a recent 30-day window
through `searchRecent` rather than scanning all history. No searchable-encryption
scheme is claimed. These reads bound what the UI decrypts; the repository still
hydrates the whole local state at startup for the rest of the app, so the same
process memory holds every decrypted message it held before. The migration from
v1-v3 is transactional: the upgrade renames the old message tables to staging
names, decrypts and validates each row, writes live and snapshot rows with the
blind index, verifies row counts, drops the staging tables, and only then writes
the v4 marker. Any failure rolls back the whole transaction, including the
last-good snapshot; a mixed legacy/v4 database is rejected rather than read, and
a downgrade by an older build is refused. An instrumented test fabricates a real
v3 database, migrates it on a device, asserts that a copied `state.db` contains
no peer/group id, exact timestamp, direction, kind, or staging table, and proves
that a corrupt legacy row rolls back with no partial v4 rows and retries cleanly.
The relay separately sees routing and group metadata described in section 7.

## 8. Key lifecycle

| Key | Lifecycle |
|---|---|
| Identity keys (Ed25519 signing, X25519 DH) | Generated first launch; private in Keystore if possible, else encrypted under the Keystore-wrapped data key; never exported. Signing signs identity docs, prekeys, group events/messages, and auth; DH serves X3DH and is signed in the identity doc. No rotation in v1; a new key is a new Syna ID. Destroy on wipe. |
| Device key | v1: the identity signing key acts as the device key with `device_id = 0`. The server device row is a future-compatible mirror. Future multi-device adds a signed device certificate; not v1. |
| Signed prekey (X25519) | Generated on device, signed by identity key, published. Rotate every 7 days (Proposed); retain old private 30 days; destroy after overlap. |
| One-time prekeys (X25519) | Current M1 publishes one signed OPK with the bundle and the server marks it served on fetch; a racing sender can receive no OPK and falls back. Target: a batch of 100, atomically claimed per sender, replenished below 20 and expired after 90 days. |
| Session keys (root/chain, message, skipped) | Derived per session/message. Delete old root/chain on DH ratchet; delete message keys after use; skipped keys max 1,000/chain, 2,000 total, 30 days (Proposed); delete session on reset after grace. A 1:1 session is bounded (30 days / 10,000 steps / 8 GiB) and refuses new encryption with `RekeyRequired`; an explicit rekey establishes a fresh session and the old state zeroizes on drop (PQ-07). |
| Group authority | Identity signing keys sign membership events; the server stores the signed state/event log and MLS commit/application ciphertext as a routing mirror. MLS epoch secrets exist only on member devices; the server has no group plaintext key. Clients verify the signed chain and MLS sender. |
| Attachment file key | Random 32 bytes per file, distributed in the E2EE message; delete working copy after save. |
| At-rest database key | Random 32 bytes wrapped by Android Keystore; rotate only on reinstall; never export; destroy on wipe. |
| Server identity and admin keys | Server Ed25519 generated at setup, 0600, included in backup; rotation is an explicit signed old-to-new proof and requires client confirmation. Admin Ed25519 keys are registered at setup or by the owner; local GUI token is random and 0600. Revoke by removing the key; rotate on suspicion; audit. |
| Server profile and badge issuer keys | The server key signs its profile (name, avatar, description, admins, version). Developer/verification badge issuers are pinned keys shipped in the app; a badge is accepted only if the attestation signature verifies. Issuer key rotation requires an app update or signed key-rotation chain. A server cannot self-issue a badge. |
| Backup/setup/invite material | Server backups are sealed by default into a single Argon2id + AES-256-GCM archive (BKP-01) that includes the server identity/TLS keys; the passphrase is read from an owner-only file and never stored with the archive. A warned `SYNA_BACKUP_UNENCRYPTED=1` opt-out still writes a plaintext tree with owner-only permissions, so operators must not treat it as off-host-safe. Setup/invite tokens are random and hashed; setup has a 15-minute TTL with global and per-source-IP rate buckets (malformed input cannot permanently lock claiming), invites default to 7 days and are revocable. Live bearer/session/setup tokens should be revoked on restore. |

## 9. Recovery and loss model

Syna has **strict no-recovery**: no seed phrase, cloud backup, export, migration,
multi-device linking, or support override. Release builds MUST NOT contain a hidden
recovery path. There is no remote wipe.

For users, losing or wiping the device loses the Syna ID, history, session keys, and
group roles. Contacts see an unreachable ID; queued messages expire. The identity cannot
be re-registered without the private key. The only path is a new identity with new keys,
ID, safety-number verification, and re-invitation. If a group owner loses the device,
the group cannot be administered; create a new group. A stolen unlocked device exposes
history and allows impersonation; there is no remote wipe.

An optional user-initiated panic/duress wipe may exist as an M3 opt-in feature. It
destroys local keys and history. It is not a hidden volume, deniability, or duress
resistance, and it can cause irreversible data loss if triggered accidentally.

For server admins, an encrypted backup requires the passphrase; losing it loses the
backup. Losing the server identity key changes the fingerprint and forces every client
to re-pin. Restoring an old backup can resurrect deleted ciphertext/metadata. After a
compromise, assume metadata and ciphertext were exposed, rotate server/admin keys, and
notify users out of band.

**Break-glass.** A local-only CLI path exists for admin lockout. It requires filesystem
or console access, bypasses the normal admin API, and can reset admin public keys, the
local token, or the owner claim. It MUST be audited, confirm interactively, and MUST NOT
decrypt content or export client keys. There is no remote break-glass. If the host is
lost, the backup passphrase and server identity key are the only recovery materials.

## 10. Group threats

| Threat | Mitigation | Residual risk |
|---|---|---|
| Forged add/remove/role event | Actor Ed25519 signature; role authorization against prior epoch; `prev_hash` chain; client verification | Compromised owner/admin key can forge |
| Replay of old membership event | Monotonic epoch, previous-hash and membership-hash checks; duplicate epochs rejected | Server can withhold events and cause stale state |
| Rollback/fork | One event per epoch; conflicting epoch marks group `FORKED` and stops sending; the relay publishes a `latest_event_hash` checkpoint, and members exchange signed `GroupCheckpoint` control messages so a peer mismatch is caught and blocks sends | No transparency log; a relay that partitions every client consistently and prevents any checkpoint exchange is undetected, and a compromised member key can sign a false view |
| Admin impersonation | Names are not authoritative; UI shows Syna ID/safety number; role badges only from verified events | Users may not verify; screenshots mislead |
| Removed member reads future messages | Sender removes member before fan-out; pairwise encryption excludes them; no group key | Sender-enforced, not cryptographic revocation; past messages/file keys remain |
| Fan-out metadata | Shared 512 B–1 MiB size buckets, 0–500 ms send jitter, fixed fetch pages, self-hosting | Server sees N envelopes per group/epoch, sender, recipients, bucket, timing; infers activity and coarse content class |
| Replay/reorder | Ratchet counters/skipped keys, message-ID dedupe, epoch/hash checks | Traffic analysis remains |
| Invite leakage | Bearer invite, TTL, single use, optional approval | Anyone with the link before expiry can join |
| Server membership mirror abuse | Clients verify signed events; server cannot forge; fork detection | Server can withhold or partition events |

## 11. Push and notification metadata

v1 uses an Android foreground service, a persistent WebSocket, and an offline queue.
Optional UnifiedPush delivery sends an opaque wake body (`{"wake":true}`) through a
user-installed distributor; there is no Google/Firebase dependency. The distributor
sees the device endpoint, connection timing, and wake frequency, but not message
content, sender, or mailbox/group IDs; registration is bound to the authenticated
identity and dead endpoints retire. OS notifications may show sender and preview text;
the default SHOULD hide content on the lock screen. Notification listeners,
accessibility services, and malware can read them. WebSocket connections reveal IP,
connection times, and activity to the server and network; Doze/reconnect patterns add
timing metadata.

MET-06 narrows this further without pretending it removes the residual. The wake
POST is a fixed 13-byte body with only `content-type` and `ttl`; the relay adds no
identity, server, mailbox, group, message, or endpoint value to it, and the wake
request and endpoint are never logged. Wakes are coalesced per endpoint (at most
one per 5 seconds) and rate-limited, so frequency is a signal of *activity*, not of
message count. The distributor still observes the capability endpoint, wake timing
and frequency, the relay host's outbound IP, and the constant body/TTL; it learns
nothing about who or what triggered a wake. The client endpoint is rotated on
reinstall, distributor re-registration, and at least every 30 days, and the relay
retires endpoints after 10 consecutive failures or a 7-day failure streak. The
relay-side disable path (`DELETE /v1/push`) is complete, and Settings →
Notifications → **Push wakeups** removes the endpoint from the relay
(`SynaRepository.applyPushPreference`) so the distributor stops seeing wake
timing. Disabling the distributor stops wakes and leaves foreground-service
WebSocket/REST delivery working.

Relay logs are not a second copy of this metadata: application log fields carry
per-boot redacted labels rather than raw Syna, mailbox, group, invite, or blob IDs,
and the executable scrubs any 32-hex run before it reaches journald or a file. Log
labels cannot be correlated across restarts, and no endpoint URL, token, or IP is
logged by the relay. Retained logs are a deployment concern: application logs are
bounded to 14 days, access logging is opt-in and limited to 24 hours, and owner
audit rows are capped at 10,000 and 30–90 days.

## 12. Backup and restore

Client auto-backup and adb backup MUST be disabled; there is no app export. Local
wallpapers and avatar crops are client-side appearance data; wallpapers are never uploaded
to the server and are stored encrypted at rest. Keystore keys are non-exportable where
supported, but root can copy the encrypted database and attack it offline. Server backups
are plaintext file trees (database, blobs, avatars, TLS key/certificate) with owner-only
permissions; they contain the server identity seed, TLS private key, admin
configuration, and audit log. Since BKP-01 the relay seals the whole tree into one
authenticated archive before it leaves the hot-backup staging directory: Argon2id
(64 MiB, t=3, p=1) derives keys through HKDF-SHA256, the payload is AES-256-GCM in
~1 MiB frames with the frame index and count bound as AAD, and `backup.json` is
authenticated by a separate HMAC-SHA256 key carried inside the encrypted end frame.
The backup process fails closed without a passphrase (only an explicit, warned
`SYNA_BACKUP_UNENCRYPTED=1` opt-out writes a plaintext tree), when the database says
TLS was enabled but TLS material is omitted, when referenced blob/avatar trees are
missing, or when a partial destination would otherwise look complete; `backup.json`
records the schema, server ID, database hash, schema/layout generations, and per-file
SHA-256/size. Restore verifies the manifest MAC, every file hash and count, TLS
key/cert pairing, the server ID, and rejects a database older than its manifest.
Restoring reuses bearer-token digests
until their stored expiry, so revoke all live bearer/session tokens after restore; setup
codes do not survive (a fresh code is generated only for an unclaimed server), and
nonces issued before restore are invalid because the nonce key is bound to a per-process
boot epoch. Backups contain sensitive metadata and server-visible avatar/profile images
even though message content is ciphertext. Restore can resurrect deleted
ciphertext/metadata from an older snapshot; document this. Theft of a backup exposes
metadata and the server key. Restore/rollback are documented and tested; old backups
remain sensitive forever.

## 13. Server administrator trust

Administrators are trusted for availability and operations, not confidentiality. They
see metadata including display names, group names, user/group/server avatars, server
profile/badges, routing, membership, timing, sizes, and IPs; they manage
invites/bans/storage, restore backups, and read audit logs. The
admin API MUST NOT expose envelope or attachment plaintext, client private keys, or
decryption endpoints. A host-level admin can read ciphertext, modify server code, and
collude with a network observer, withhold prekeys, or equivocate; they still cannot forge
E2EE messages or identity signatures without client keys. Clients MUST NOT rely on
server honesty for content integrity. The audit log is application-level, not
root-tamper-evident. Admin keys, least privilege, audit, and break-glass limit misuse but
do not make an operator trustworthy.

## 14. Review checklist for future changes

- [ ] Are assets, adversaries, and invariants updated here and in `docs/protocol.md`?
- [ ] Crypto: domain separation, transcript/AAD, nonce uniqueness, zeroization, key
      lifecycle, and no accidental export/backup.
- [ ] Protocol: canonical CBOR, payload union, size limits, replay/reorder/skip bounds,
      downgrade rejection, group event authorization/epoch/fork checks, removed-member
      exclusion, device-certificate model.
- [ ] Server/client: authn/authz, idempotency, rate limits, TTL/queue caps, audit logs,
      plaintext-free logs, setup-claim ownership, and safe notifications/clipboard/backup.
- [ ] Metadata: display/group names, avatars, server profile/badges, blob IDs, recipient
      sets, IPs, and retention are documented and minimized; no zero-metadata claim.
- [ ] Disappearing messages: TTL/burn are client-enforced, server queue TTL is correct,
      and no deletion/DRM claim exceeds the implementation.
- [ ] Supply chain/tests: permissive licenses (no AGPL), pinned/audited dependencies,
      signed release, KAT/negative/fuzz/property/interop tests.
- [ ] Claims: no-recovery, single-device, no key rotation, no audit/PQ/anonymity/metadata
      claim without evidence; panic wipe is not duress resistance.
- [ ] Post-quantum: does the change claim PQ protection for a path that is still
      classical (TLS, payload, identity, or ratchet)? See §16.
- [ ] Metadata: does the change add a field the relay or local DB can link, and is
      it in the §16 residual-risk list?
- [ ] Backups: does the change imply backups are encrypted when §12/§16 say they
      are plaintext by default?

## 15. Non-goals and residual risk

Syna does not hide metadata, resist compromised endpoints, provide anonymity or
censorship resistance, recover lost identities, support multiple devices, resist
coercion, moderate content, or resist post-quantum adversaries. It claims no deniability,
traffic-analysis resistance, or audit status. User/group/server avatars are server-visible
metadata in v1, not E2EE. Disappearing messages are client-enforced and are not DRM.
Server badges are signed attestations, not a security or moderation guarantee. An optional
panic wipe destroys local data but provides no deniability. Self-hosting moves trust to the
operator and network path; it does not remove it. These residual risks are accepted for v1
and MUST be stated in user documentation.

## 16. Programme status and residual risks (2026-12-10)

This section records the security state that the
[security programme](security-program.md) is closing. It is the reference for
[BASE-02](security-upgrade-checklist.md), [DOC-01](security-upgrade-checklist.md),
and [DOC-05](security-upgrade-checklist.md); the user-facing summary is
[security-status.md](security-status.md). Nothing here is a new guarantee.

### 16.1 Post-quantum status

Three layers are separate, and only the first has any work planned soon. Do not
collapse them into a "post-quantum" claim.

| Layer | Today | What a future control would change | Claim allowed today |
| --- | --- | --- | --- |
| TLS transport | Hybrid `X25519MLKEM768` key exchange preferred, with classical `X25519` fallback. Relay `rustls 0.23.48`; Android bundles Conscrypt 2.10.0 and offers the hybrid group. | `PQ-08`/`SUP-13` closed 2026-12-11; future work is hybrid-required policy and middlebox detection. | Hybrid key exchange only, not PQ authentication or E2EE. |
| E2EE payload (1:1) | X3DH-style X25519 handshake and double ratchet; Ed25519 identity. PQXDH (suite 2) is capability-gated and off by default. | `PQ-02` (PQXDH with ML-KEM-768 prekeys), `PQ-04` (dual Ed25519 + ML-DSA-65 identity), `PQ-07` (bounded session lifetime and explicit rekey; a true KEM ratchet remains future work). | No PQ claim, no PQ forward-secrecy claim. |
| Groups (MLS) | `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`. | `PQ-06` pilot of `MLS_128_MLKEM768X25519_...` (code point `0x004F`) after identity v2; provisional code points are not stable, and the 2026-12-14 spike is blocked on the OpenMLS 0.10 MSRV and dependency coexistence ([mls-pq-pilot](security/mls-pq-pilot.md)). | No PQ group claim. |

**PQXDH is establishment-only.** Even after `PQ-02`, the first X25519 root
ratchet replaces the PQ-derived secret; a future quantum adversary could derive
later root/chain keys. A harvest-now-decrypt-later adversary is not stopped for
message content until a PQ ratchet ships and is tested. `ml-kem 0.3.3` and the
`libcrux*` crates are present in `Cargo.lock` for OpenMLS/HKDF internals; a
resolved crate is not a protocol feature and not a claim.

**PQ-07 bounded exposure.** A 1:1 session is capped at 30 days, 10,000 ratchet
steps (sent + received), or 8 GiB of plaintext; past any bound
`Session::prepare_encrypt` returns `RekeyRequired` and the client must perform
an explicit, authenticated rekey (`HandshakeHeader` key 9, gated on
`session-rekey`). The new session uses fresh X25519 ephemeral keys, a fresh
ML-KEM encapsulation, and fresh root/chain keys; the old session's state and
ratchet key zeroize on drop, and a suite-2 session never silently rekeys to
classic. This bounds how long a compromised session stays current. It does
**not** provide PQ forward secrecy or post-compromise security against a
quantum adversary: each new session is still established with PQXDH and then
advanced by the classical root ratchet, and a compromise of the new session's
root state exposes that session. The FFI and Android client now drive both
directions (initiate on `RekeyRequired`, accept only a valid capability and
marker, zeroize the old session, ignore duplicate/stale rekeys, and warn
without a PQ claim); the Android client rekeys suite 1 because it stores only
classical prekeys. A true KEM ratchet / SPQR-style design remains future work
(the control stays `implemented`, not `verified`).

### 16.2 Metadata residual risks

Metadata is not encrypted, and the programme does not try to make the relay
metadata-free. The residual risks a reviewer must keep in view:

- **Split-view / withholding.** A malicious relay can show different group
  event logs or profiles to different members, or withhold events. `prev_hash`
  detects inconsistency only within one client's chain. Members now exchange
  signed `GroupCheckpoint` control messages (`MET-01`), so two members who see
  different history detect the fork and stop sending. A client also pins the
  last verified identity document for each contact (`PRO-06`), so a relay that
  serves two different valid documents for one Syna ID, a rollback, or a v2→v1
  downgrade is detected by that client. There is still no transparency log or
  gossip network (`PRO-06`): a relay that partitions every client
  consistently, or blocks the peer exchange, is not detected, and a client
  cannot prove consistency to a third party. The v1 scope decision, residual
  risks, and reopen triggers are in
  `docs/security/key-transparency.md` (`MET-11`).
- **Linkage at rest.** Group-message and envelope indexes no longer persist a
  stable sender identity: `envelopes.sender_tag`, `group_messages.sender_tag`,
  and `group_log_sender_usage.sender_tag` hold a per-relay keyed
  `HMAC-SHA256` tag (`MET-03`). The group fetch wire field is served by
  decrypting a non-indexed sealed sender, and group-log/storage quota counters
  use the same tag. A partial dump or ordinary query view of the row tables
  therefore cannot map a row to a Syna ID without the sibling
  `syna.db.sender-tag.key` file; a dump that includes that file, or the running
  relay, can recompute tags for candidate IDs and decrypt the sealed group
  sender. A negotiated `MET-13` v2 1:1 envelope seals the sender-bearing header
  to the recipient, so those rows do not expose a sender even in a full dump; a
  relay can also run `SYNA_REQUIRE_V2_ENVELOPES=1` to refuse v1 at the edge. v1
  remains the default and its
  plaintext CBOR header still maps 1:1 ciphertext to a sender. Contact and
  co-membership graphs also remain inferable from routing, `group_members`, and
  the envelope body. The Android state DB stores peer/group IDs, timestamps,
  direction, kind, and expiry in clear, so a copied database reveals the social
  graph and timing even without plaintext (§7.1, `MET-02`).
- **Membership visibility.** MLS groups fan out through the relay, so the relay
  sees the exact recipient set per message, the roster, group name/avatar, and
  fan-out counts. Full membership hiding (unlinkable or credential-based
  membership) or per-member fan-out is out of scope (`MET-09`). The v1 signed
  `GroupMembership` is not encrypted, so the current name/avatar are also in the
  relay DB (a plaintext mirror for `GET /v1/groups` and invite redemption), with
  no index and no non-member access; historical rename/avatar events are pruned
  after 30 days. Removing that mirror needs a protocol change and is the
  remaining `MET-08` item. Identity avatars are limited to the owner, a shared
  group member, or a retained envelope contact, but the relay still learns the
  relation from the same rows; a brand-new contact shows the glyph until the
  first message or shared group.
- **Push and presence.** The relay and a UnifiedPush distributor see wake timing
  and frequency, the device endpoint, and connection patterns; the wake body is
  opaque (`{"wake":true}`), not encrypted content. There is no cover traffic by
  default, and adding it is not a v1 goal.
- **Logs and IPs.** Default logs avoid content and names, but source IPs are
  hashed and retained for a bounded audit window; the host operator and legal
  process can still correlate (`MET-04`).
- **Local network and traffic shape.** 1:1 envelope ciphertexts and MLS
  application ciphertexts now use the same twelve buckets (512 B, 1 KiB, …,
  1 MiB), so a small group message and a small 1:1 message have the same
  ciphertext length class (`MET-05`). MLS adds a fixed 62–64-byte framing
  prefix on the wire, and MLS proposal/commit private messages use a separate
  512-byte block padding (Welcomes are HPKE-encrypted group info and are not
  block-padded), so application vs handshake and Welcome size remain
  distinguishable. Sends carry a
  uniform random 0–500 ms delay (also on receipts, typing, and retries), which
  blunts sub-second correlation but is **not cover traffic**: the relay still
  sees message count, sender and recipient/roster, ciphertext bucket, and
  coarse and relative timing, and an observer can still correlate messages
  that fall in the same bucket. Message-fetch pages are fixed at 50 envelopes
  and 100 MLS messages; the final page of a queue is short, and the 4 MiB byte
  cap can shorten a page of large ciphertexts. Padding reduces size leakage; it
  does not remove it (`MET-05`). `core/tests/traffic_shape.rs` and
  `./scripts/traffic-shape.sh` measure the deterministic size and jitter
  distributions as a regression gate; `docs/security/traffic-analysis.md`
  records the residual leaks (count, recipients, bucket, timing, TLS/packet
  boundaries) and the manual device/relay capture that remains (`MET-12`).

### 16.3 Backup encryption status

Server backups are **plaintext file trees** (SQLite database, blobs, avatars,
TLS key/certificate, server identity seed, admin config, audit log) with
owner-only permissions. `backup.json` records the schema, server ID, database
hash, and per-file SHA-256/size, and the process fails closed on missing
material — but there is no authenticated archive or passphrase layer (`BKP-01`
is not shipped). Operators MUST encrypt the backup directory before moving it
off-host. Restoring an old backup can resurrect deleted ciphertext and metadata,
and the backup remains sensitive forever. Client backups are disabled; there is
no app export. Do not describe Syna backups as encrypted by default.

### 16.4 TLS exporter and channel-binding limits

Authentication binds the signed identity transcript to a 32-byte value. The
shipped Android default derives a real RFC 9266 per-connection exporter whenever
the relay advertises `tls-exporter`, and the relay recomputes it from the
connection that carries the auth request, rejecting a mismatch or a value
replayed from another connection (`SRV-01`). A relay that does not advertise
the capability, or a Rust connection that fails, keeps the pinned certificate
fingerprint (core uses zero bytes for local HTTP) with a visible, non-fatal
warning. Certificate pinning plus the signed `ServerHello` still authenticate
the server identity and prevent silent impersonation; they do not make the
fingerprint fallback equivalent to an exporter. The address-change preview uses
a client-challenge extension because the no-challenge legacy transcript is
replayable within its nonce window. The fingerprint fallback is a compatibility
path for old relays and is removed at the OkHttp sunset, not the default for a
relay that can verify an exporter.

### 16.5 Keystore security level and StrongBox limits

At-rest keys are non-exportable Keystore AES-GCM/HMAC keys. New keys try
StrongBox first and fall back to the normal provider, request
`setUnlockedDeviceRequired(true)` when the platform can satisfy it, and are
**not** bound to user authentication: the delivery service decrypts state while
the UI lock overlay is up, so an auth-bound key would stop background receipt.
That decision is recorded in `KeyBindingMatrix.decideAuthBinding` (`CLI-03`,
`CLI-11`).

The protection level is read back (`KeyInfo.getSecurityLevel()` on API 31+,
`isInsideSecureHardware()` below) and surfaced in Settings → Security, with a
mixed key set reporting the weakest key (`CLI-01`). The level is **advisory**:
Syna does not refuse to run on a software-backed Keystore, because the key is
still non-exportable and app-sandboxed, and refusing would lock a user out of an
identity that has no recovery path. A device may therefore run with a
software-backed key; the user is warned rather than silently protected.

Key attestation is not implemented (`CLI-02`, `planned`), so nothing here is
proof of the hardware to a remote peer. The app trusts the locked, unrooted OS;
a compromised OS can use keys even when it cannot extract them. No
"hardware-backed" claim is made for a specific device.

### 16.6 What this programme does not cover

The [security programme](security-program.md) deliberately does not:

- perform or substitute for an external audit, certification, or penetration
  test (the goal is audit-readiness, not assurance);
- implement post-quantum protection, a PQ ratchet, key transparency, sealed
  sender, an anonymity network, or traffic-analysis resistance;
- hide group membership or sender identity from the relay;
- make server backups encrypted by default (that is `BKP-01`, tracked
  separately);
- add multi-device, identity recovery, or key rotation;
- harden the host OS, the operator's network, or the Android platform beyond
  what the client can enforce;
- promise that a control marked `verified` is free of defects: a test can be
  weak, and the register records evidence, not proof.

A gate closing means the listed controls have evidence and tests, not that Syna
is "secure". External audit remains a prerequisite for any external security
claim.
