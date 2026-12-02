# M0 Consistency Resolutions

Status: working record for the M0 review. These are proposed resolutions to
contradictions found while merging the M0 documents. `docs/00-decisions.md` wins until
this file is accepted and the individual documents are updated. The M0.1 product additions
in `docs/00-decisions.md` §8 (Chats/Contacts/Profile, server profile/badges, avatars,
voice, disappearing messages, motion) supersede the corresponding UI/protocol passages.

Last updated: 2026-11-29

## R1. Transport: HTTPS REST for requests, WebSocket for events

- All request/response operations use HTTPS (HTTP/2) under `/v1/*`: auth, registration,
  prekeys, envelopes, acks, groups, blobs, setup, invites, admin.
- WebSocket `/v1/events` is used only for server-to-client events and liveness. It is not the
  primary request/response channel.
- Rationale: HTTP semantics are easier to test, retry, proxy, rate-limit, and document;
  blobs already need HTTP Range; admin already uses HTTPS.
- REST bodies are JSON. Binary fields use lowercase hex for 16-byte IDs and base64url for
  opaque CBOR envelopes/chunks. The inner envelope remains canonical CBOR; the transport
  does not redefine it.
- WebSocket events: `envelope.available {mailbox_id, seq_range}`,
  `group.event {gid, event_seq}`, `server.notice {code, message}`. Events never carry
  ciphertext.
- One error model: HTTP status + stable string `code` (for example `409 membership_changed`);
  application codes are not WebSocket close codes.

Canonical client endpoints:

```
GET    /v1/server
POST   /v1/auth
POST   /v1/setup
POST   /v1/invites/redeem
PUT    /v1/devices/{device_id}/prekeys
GET    /v1/keys/{syna_id}
GET    /v1/devices/{device_id}/prekeys/count
POST   /v1/envelopes                 (batch, <=100)
GET    /v1/mailboxes/{id}/envelopes  (after_seq, limit <=50)
POST   /v1/mailboxes/{id}/acks       (up_to_seq)
GET    /v1/envelopes/{id}/status
POST   /v1/groups
GET    /v1/groups/{gid}/events       (after_event_seq)
POST   /v1/groups/{gid}/events       (signed add/remove/role/leave/rename)
POST   /v1/blobs                     (returns server-issued blob_id + upload token)
PUT    /v1/blobs/{id}/chunks/{i}
POST   /v1/blobs/{id}/complete
GET    /v1/blobs/{id}/status
GET    /v1/blobs/{id}                (Range; requires grant)
WSS    /v1/events
```

`POST /v1/auth` verifies the same challenge signature as the WebSocket auth and returns the
24-hour bearer token used by REST, blobs, and the event channel. `GET /v1/server` returns
`server_pub`, `server_id`, fingerprint, nonce, versions, suites, and claimed state. The
WebSocket `hello`/`auth` flow remains for the event channel; it may also mint the token, but
there is exactly one token format and one verification path.

## R2. Groups: server-side signed event mirror, client verification

- The server stores signed membership events and a routing mirror
  (`groups`, `group_members`, `membership_events`) so it can fan out, support offline
  clients, and provide admin metadata.
- Clients remain the verification authority: they verify signatures, role authorization,
  `epoch`, `prev_hash`, and `mh`. A malicious server can withhold or partition, but not
  forge events.
- `epoch` starts at 0 with the create event. The server's `event_seq` is storage order; it
  is never used as the protocol epoch and is never included in `mh`, signatures, or AAD.
- The server's `groups.membership_epoch` mirrors the last verified signed event epoch. It
  starts at 0.
- v1 group joining is direct add by an owner/admin. The signed `add` event is submitted to
  the server and fanned out to the new member over 1:1. Group invite links are v1.1.
- `group_sync` is not a 1:1 payload; clients fetch `/v1/groups/{gid}/events`.
- The client chooses fan-out recipients from its verified event log, not merely from the
  server roster. The server only checks the supplied `gid`, `ge`, and optional `mh`
  against its mirror to reject stale sends.
- `POST /v1/envelopes` checks `membership_epoch` for group sends. A stale epoch returns
  `409 membership_changed`; the client re-verifies and re-encrypts.
- Affected: `docs/protocol.md` §7/§9, `docs/server.md` §5/§7, `docs/server-gui.md` Groups,
  `docs/ui/*` group-invite open questions.

## R3. Attachments: server-issued IDs and grants

- A blob ID alone is not sufficient to download ciphertext.
- `POST /v1/blobs` reserves an upload and returns a server-issued `blob_id` and upload
  token. This prevents client-chosen ID squatting and collisions.
- `PUT /v1/blobs/{id}/chunks/{i}` is idempotent by the `X-Syna-Chunk-SHA256` header.
- `POST /v1/blobs/{id}/complete` verifies the ciphertext hash and size.
- `POST /v1/envelopes` includes the blob IDs referenced by each recipient envelope. The
  server verifies the uploader owns the committed blob and creates a `blob_grant` for the
  recipient mailbox in the same transaction as the envelope.
- `GET /v1/blobs/{id}` requires a grant for the authenticated mailbox. Grants are not
  deleted on envelope ACK; they expire at blob TTL or when the download is confirmed, so a
  recipient cannot lose access by acking before downloading.
- Store a `blob_chunks` row or persisted bitmap for resume status. Enforce a per-identity
  blob quota (default 1 GiB).
- The file key remains E2EE; the server never sees plaintext, file names, or MIME types.
- Affected: `docs/protocol.md` §8/§9, `docs/server.md` §5/§6, threat model.

## R4. Names are metadata in v1

- The server stores and may display a member's signed display name and a group's name.
  These are metadata, not message content. Message text, attachments, file keys, and
  contact relationships beyond routing remain outside server access.
- Do not claim the server "cannot read names." Do not index or log names by default; admin
  surfaces may show them so moderation is usable.
- v2 may separate signed profiles from identity documents and encrypt group metadata.
- Affected: `docs/00-decisions.md` server section, `docs/threat-model.md` §7,
  `docs/server.md` §1/§7/§13, `docs/server-gui.md` §3/§4,
  `docs/ui/information-architecture.md` SRV-12.

## R5. No identity key rotation in v1

- Syna ID = hash of the identity signing key. Reinstalling without recovery creates a new
  Syna ID, not the same ID with a new key.
- Remove the Signal-style "safety number changed" flow from v1 UI. Replace it with
  "contact unavailable / new identity" copy: the old contact is unreachable; add and
  verify the new Syna ID.
- Keep a blocking server-pin-change flow; server identity rotation is separate.
- Affected: `docs/ui/personas-journeys.md` J7, `docs/ui/information-architecture.md`
  CHT-12, `docs/ui/design-system.md` §8.9, `docs/ui/wireframes.md` cross-screen states.

## R6. Safety number format

- Freeze on the protocol format: 12 groups of five decimal digits (60 digits).
- Update UI copy and accessibility grouping from "8 groups of 4 characters" / "groups of
  four" to 12 groups of five digits.
- Affected: `docs/ui/personas-journeys.md` J7, `docs/ui/design-system.md` accessibility.

## R7. Codes and TTLs

- Setup token: 10 Crockford base32 characters (9 random + checksum), displayed
  `XXXXX-XXXXX`, 15-minute TTL, one use, stored as an Argon2id hash.
- Invite code: 10 Crockford base32 characters, 7-day default TTL, one use, revocable,
  stored as an Argon2id hash.
- Group invite links: v1.1; not exposed in v1.
- Affected: `docs/protocol.md` §9, `docs/server.md` §3, `docs/ui/*`.

## R8. Missing protocol payloads and bounds

Add to `docs/protocol.md`:

- `MessagePayload` for 1:1 ratchet messages: kind (`text`/`attachment`), text, attachment
  descriptor, `reply_to` message ID, created_at. Text max 64 KiB; reply ID 16 bytes.
- `ReceiptPayload` and `TypingPayload` for envelope types 3/4 (optional, privacy default
  off).
- `GroupMessage.body` reuses the message body plus `reply_to`; sender signature covers it.
- Bounds: display name 1-50 Unicode scalar values and max 200 UTF-8 bytes; group name
  1-64 scalar values and max 256 bytes; attachment name max 255 bytes; MIME max 127 bytes.
- Define how `ct` is interpreted: `gid=null` -> `MessagePayload`; `gid!=null` ->
  `GroupMessage`; type 3/4 -> receipt/typing.
- Clarify envelope padding: the padded plaintext length is chosen so ciphertext length
  (plaintext + 16-byte tag) equals the bucket; unpadding is canonical.
- Affected: `docs/protocol.md` §5/§6/§7/§8.

## R9. Server identity proof and fingerprint

- Use the protocol definition consistently:
  `fingerprint = checksum_encode(H(DS("Syna/v0.1/server-fp", server_pub))[0..16])`.
- `server_id = H(DS("Syna/v0.1/server-id", server_pub))[0..16]`.
- `GET /v1/server` and the WebSocket `hello` MUST include `server_pub`, `server_id`,
  fingerprint, and a signature over the handshake transcript. Clients pin the fingerprint
  and verify the proof; a missing `server_pub` is a protocol error.
- Server identity rotation, if used, is an explicit signed rotation proof from the old key
  to the new key and requires user confirmation. No silent pin change.
- Affected: `docs/server.md` §2.1, `docs/protocol.md` §9, UI copy.

## R10. Optional panic wipe is not duress resistance

- Keep an optional user-initiated panic/duress wipe as an M3 feature only if explicitly
  enabled. It destroys local keys/history; it does not provide deniability, hidden volumes,
  or resistance to coercion.
- Update threat model wording: no remote wipe/recovery; a user-initiated local wipe may
  exist; it is not a duress claim.
- Affected: `docs/roadmap.md` M3, `docs/threat-model.md` §4/§7/§15.

## R11. Server GUI wizard and names

- Wizard has seven steps: welcome/language, data folder, network, TLS, start + setup code,
  owner claim, first invite + connection test.
- The UI journey's "three steps" is a summary of three phases, not three screens.
- Member list shows display name (metadata) plus Syna ID; group list may show name and ID.
- Fix dashboard examples that use names inconsistent with the "no names" claim; names are
  metadata.
- Add the Android claim flow: `syna://setup?v=1&h=<url>&fp=<fingerprint>&c=<code>`. The
  server GUI displays the code and QR; the client redeems it. Setup codes are never accepted
  by the normal join screen.
- Add a local-only, audited break-glass `reset-owner`/`unclaim` path so an accidental or
  malicious claim cannot permanently lock out the host operator. It cannot decrypt content.
- Affected: `docs/server-gui.md` §3/§4, `docs/ui/personas-journeys.md` J8,
  `docs/ui/information-architecture.md`, `docs/ui/wireframes.md`.

## R12. Product choices

Resolved in M0.1 (see `docs/00-decisions.md` §8): both Coral and Teal accents; Chats /
Contacts / Profile IA; voice and disappearing messages in v1; read receipts/typing off by
default; themes/backgrounds/wallpapers; badge sheet; one active server in v1.

Still open for the owner:

1. First server uses the onboarding identity; later servers create new identities by
   default (current UI hypothesis).
2. Android admin scope in v1: none, overview/invites only, or ban/unban too.
3. Avatar moderation/removal and whether admins can clear a group/server avatar.
4. Server badge verification criteria/process, issuer key rotation, and blue-badge review.
5. Burn fallback when the sender is offline, group completion semantics, and voice codec.
6. Per-chat wallpapers (v1.1), custom background colours, custom accents.
7. ALL multi-server aggregation (v1.1) and LAN Link (v2) scope.
8. Server GUI v1 process model: tray-supervised per-user vs system service.
9. Licensing: server AGPL-3.0 + commercial vs BSL/source-available.

## R13. REST auth, token scope, and ID encoding

- `POST /v1/auth` mints the 24-hour bearer token from the same challenge signature as the
  WebSocket auth. `GET /v1/server` provides `nonce_s`; the client supplies `nonce_c`.
- The token is scoped to one device/session generation and is valid for REST, blob HTTPS,
  and the WebSocket event channel. Device revocation invalidates it. Re-auth rotates it.
- A live bearer token on a stolen unlocked device is device compromise; do not claim the
  token is relay-proof by itself.
- REST/JSON: 16-byte IDs are lowercase hex (32 characters); Syna IDs use the human
  `syna:` Crockford form at the UI/API display boundary. Opaque CBOR is base64url.
- Server storage uses hex TEXT or BLOB consistently; do not mix.
- Error responses use HTTP status + stable string `code`; reserve numeric `1000`-series
  only for application errors inside CBOR, not WebSocket close codes.

## R14. Envelope idempotency, ack, and fetch

- The server-visible idempotency key is `envelope_id` (16-byte hex), supplied in
  `POST /v1/envelopes`; the client `mid` remains inside the E2EE envelope for replay
  detection.
- Acks are contiguous `{up_to_seq}`; no arbitrary seq sets. Acks are monotonic and
  idempotent.
- Fetch limit: 50 envelopes or 4 MiB per response; cursor by `after_seq`. The protocol's
  1-100 limit is replaced by 50/4 MiB.
- Dedupe retention: 7 days for send; 24 hours for ordinary idempotency; 7 days for admin.
- Duplicate `envelope_id` with different bytes is `409 conflict`; same bytes returns the
  original seq.
- Affected: `docs/protocol.md` §9, `docs/server.md` §5/§6.

## R15. Attachments: grants, chunk state, quotas

- Use server-issued blob IDs and upload tokens; no client-chosen IDs.
- Add `blob_chunks(blob_id, chunk_index, chunk_sha256, received_at, size, PK(blob_id,
  chunk_index))` or an equivalent persisted bitmap.
- `X-Syna-Chunk-SHA256` is required on chunk PUT; same chunk hash is idempotent, different
  bytes are `409`.
- Grants are created at envelope send and expire at blob TTL or confirmed download; do not
  delete on ACK.
- Add per-identity blob quota accounting; default 1 GiB. Enforce on reserve and complete.
- Affected: `docs/protocol.md` §8/§9, `docs/server.md` §5/§6/§7.

## R16. Setup, claim, and owner recovery

- Setup token: 10 chars total, `XXXXX-XXXXX`, 15 minutes, one active token, Argon2id hash,
  salt, token_id, attempts, claimed_at. Add a `setup_tokens` table.
- Registration/setup/invite redemption signatures include the nonce from `GET /v1/server`
  and the invite/setup token; the server consumes the nonce atomically and rejects replay.
- Invite `max_uses` is fixed at 1 in v1; multi-use is deferred.
- Link fields: `syna://invite?v=1&h=<url>&fp=<fingerprint>&i=<id>&c=<code>` and
  `syna://setup?v=1&h=<url>&fp=<fingerprint>&c=<code>`. The fingerprint commits to
  `server_pub`; do not require `server_pub` in the link.
- Add Android `ONB-04 Claim server` / `SRV-00` flow. The setup code is displayed by the
  desktop GUI and redeemed by the client; it is never accepted by the normal join screen.
- Add local-only break-glass `reset-owner`/`unclaim`, audited, no content access. This
  prevents a mistaken or malicious first claim from permanently locking out the host.
- Affected: `docs/protocol.md` §9, `docs/server.md` §3/§5, `docs/server-gui.md` §3,
  `docs/ui/information-architecture.md`, `docs/ui/wireframes.md`.

## R17. Admin API and server identity

- Admin request signature: canonical CBOR `{version, method, path_and_query, timestamp,
  nonce, body_sha256, key_id}`; server normalizes path/query. No ad-hoc text block.
- `GET /v1/server` and WS `hello` include `server_pub`; clients verify the fingerprint and
  signature. Identity rotation requires a signed old-to-new proof and explicit user
  confirmation.
- State exactly one TLS validation model: app-layer pinning of the server identity is
  mandatory; hostname-valid certificates are recommended; SPKI pinning is optional. Do not
  claim both "self-signed is fine" and "certificate must be hostname-valid."
- The local-vs-remote admin permission matrix in `server.md` is normative; the protocol
  references it. Remote admins cannot change admin keys, download/restore backups, rotate
  server identity, or change network/TLS.
- Backups MUST NOT include live bearer tokens, session tokens, or setup tokens; rotate
  them on restore. Document that restore can resurrect deleted ciphertext/metadata.
- Affected: `docs/protocol.md` §9, `docs/server.md` §2/§4/§8/§11, threat model §12.

## R18. Group invite scope and group UI

- Group invite links are v1.1. v1 uses direct add by an owner/admin.
- Remove or mark v1.1 the protocol's `GroupInvite` envelope type and server bearer group
  invite tokens. The v1 UI has no group join-request flow.
- The server's `invite`/`join` pending states are v1.1; v1 uses signed `add` and `remove`
  events with the new member's client receiving the event log over 1:1.
- Affected: `docs/protocol.md` §6/§7, `docs/server.md` §7, `docs/ui/*` open questions.

## R19. Server member directory and admin visibility

- Ordinary users do not get a server-wide member directory. The Server tab shows a member
  count and server metadata; a full member list is admin-only. Group members see only
  their group's member list.
- Admin member rows show display name (metadata) + Syna ID; group rows may show name + ID.
- This avoids a global user directory and enumeration surface.
- Affected: `docs/ui/information-architecture.md` §4/§6/§9, `docs/ui/wireframes.md` server
  details, `docs/server.md` §8, `docs/server-gui.md` §4.

## R20. Server schema and operational fixes

- Add `setup_tokens`; add `blob_chunks`; add `envelope_id` uniqueness; store exact signed
  event bytes plus hash; `groups.membership_epoch DEFAULT 0`; enforce invite `max_uses=1`
  and member-only role; index `(mailbox_id, seq)` and `(group_id, event_seq)`; clarify
  queue caps per identity vs mailbox/device.
- Align protocol/server rate limits and TTLs; state that 45-bit codes depend on online
  rate limiting and a global budget.
- Add `X-Syna-Chunk-SHA256` and upload reservation; add per-identity blob quota.
- Affected: `docs/server.md` §3/§5/§6/§9.

## R21. Fingerprint display and terminology

- Canonical display: Crockford base32 groups of five, same checksum encoding as Syna ID;
  server GUI hex examples are replaced.
- Use "onboarding identity" in UI copy; "setup identity" is incorrect.
- Affected: `docs/server-gui.md` §3.2, `docs/ui/wireframes.md` §5.

## R22. Account lifecycle

- `Delete identity & data` calls `DELETE /v1/identity` with a fresh identity signature
  and explicit confirmation. It deletes the server identity, mailbox, queued ciphertext,
  prekeys, pending uploads, sessions, and grants, and removes group memberships; it is
  rejected while the identity is an active group member or the server owner (leave or
  transfer first). A minimal tombstone may remain under retention policy.
- `Leave server` removes the local profile/history from the device but does not delete
  the server identity; the UI tells the user to use Delete identity & data first if
  server-side deletion is intended.
- Local keys, database, and cached media are destroyed. Messages already delivered
  cannot be recalled. UI copy must state these limits.
- Affected: `docs/ui/information-architecture.md` SRV-10/SET-12,
  `docs/ui/wireframes.md`, `docs/server.md`, `docs/protocol.md`, `docs/roadmap.md`.

## R23. `syna://verify` must compute locally

- Do not trust a safety number carried in a link or QR. `syna://verify` may identify the
  contact and server, but the client MUST compute the safety number from the local
  identity keys and compare it locally. Remove `n` from the URI or ignore it.
- A custom `syna://` scheme can be claimed by another app; it is a convenience, not a
  security boundary. Always preview and verify.
- Affected: `docs/ui/information-architecture.md` §8, `docs/protocol.md`,
  `docs/threat-model.md`.

## R24. Threat-model claim corrections

- I1/I7: the server stores ciphertext plus listed metadata; it does not receive an uploaded
  address book, but it does see routing recipient sets, group membership, display names,
  group names, IPs, timing, and sizes.
- Restore can resurrect deleted ciphertext/metadata; backups are sensitive.
- Optional panic wipe is not deniability or duress resistance.
- Affected: `docs/threat-model.md` §6/§7/§12/§15.
