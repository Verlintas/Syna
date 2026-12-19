# Syna Server — Server and Platform Design

Status: M0 draft. `docs/00-decisions.md` wins. See [deployment.md](deployment.md) for the
shipped M1 listener/NAT behavior; later sections are the design target. Wire-format details (CBOR, canonical
encoding, KDF labels, signatures) are owned by `docs/protocol.md`; this document defines
the platform and API surface. Transport is settled: HTTPS REST under `/v1/*` is
authoritative for every durable request/response operation, and WebSocket `/v1/events` is only
the event channel (`hello`/`auth` plus server events). Groups use a server-side mirror of
signed membership events for routing and offline sync; clients remain the verification
authority. Server profiles, user/group/server avatars, and badge attestations are part of
the platform surface. Avatars are **server-visible metadata, not E2EE**; server badges are
issuer-signed attestations that clients verify against pinned issuer keys.

## 1. Goals and non-goals

**Goals.** Self-hosted only; no privileged reference server. One Rust core (`synad`) runs
headless, in Docker, or GUI-supervised, with the same binary/admin API. Store-and-forward
for 1:1, pairwise-fan-out groups, encrypted attachments (including voice), invites, and
admin. No plaintext message content, contact lists, phone numbers, emails, or passwords on
the server. Signed display names, group names, and the signed server profile are stored and
displayed as metadata, not as message content. User/group/server avatars are stored and
served as server-visible metadata; they are not E2EE. Server badges are stored as exact
issuer-signed attestations and never self-issued. Safe defaults, encrypted backup, tested
upgrades, bounded queues, timeouts, idempotency, no network-path panics.

**Non-goals.** Federation, multi-tenancy, open registration, channels, bots, calls, web
client, multi-device, operator message search, HA, Postgres/S3, push providers, key
transparency, anonymity claims, admin access to message or attachment plaintext.

## 2. Deployment, process, storage

| Mode | Supervision | Config | Logs |
|---|---|---|---|
| Headless | systemd/launchd/Windows service | `config.toml` + flags | journald/stdout, optional file |
| Docker | restart policy + healthcheck | env/flags, `/data` volume | stdout |
| GUI-supervised | Compose Desktop starts `synad` child | GUI-written config | child stdout + rotating file |

Same executable everywhere; the GUI is a supervisor/admin client with headless parity.

**Process.** One process: Tokio; blocking SQLite/blob I/O; client and admin listeners;
SQLite WAL with a single writer; blob store behind a storage trait; background expiry/GC/
checkpoint/metrics/backup tasks. A PID/boot-ID lock prevents shared data dirs. Startup
migrates before listening; shutdown drains writes and checkpoints WAL (<15 s). WAL,
atomic blob renames, and temp files cover crashes.

**Data directories.** `--data-dir` overrides. Refuse group/world-readable dirs, a non-`0600`
identity key, or no durable fsync.

| Platform/mode | Data | Config | Logs |
|---|---|---|---|
| Linux package | `/var/lib/syna` | `/etc/syna/` | journald |
| Linux GUI | `$XDG_DATA_HOME/syna` or `~/.local/share/syna` | `~/.config/syna/` | `~/.local/state/syna/logs/` |
| macOS daemon | `/Library/Application Support/Syna` | same | `/Library/Logs/Syna/` |
| macOS GUI | `~/Library/Application Support/Syna` | same | `~/Library/Logs/Syna/` |
| Windows service | `%ProgramData%\Syna` | same | `%ProgramData%\Syna\logs\` |
| Windows GUI | `%LOCALAPPDATA%\Syna` | same | `%LOCALAPPDATA%\Syna\logs\` |
| Docker | `/data` volume | env/flags | stdout |

The DB holds ciphertext, public keys, signed names, the signed server profile, avatar
metadata, badge attestations, and routing metadata, not plaintext message content or private
keys. Avatar image blobs live in a separate metadata image directory (not the E2EE blob
store) so they cannot be confused with grant-protected attachments. At-rest protection
relies on OS full-disk encryption; no app-level DB encryption is claimed, and avatars are
readable by the server operator.

**Permissions and single-instance lock.** Live data directories are created and reloaded
with `0700`; the database, WAL/SHM/journal sidecars, blobs, avatars, TLS key/certificate,
and backup files are `0600` on Unix. Startup and the maintenance pass re-apply these
modes because SQLite can recreate sidecars. The executable takes an exclusive advisory
lock on `<database>.lock` for its lifetime; a second relay pointed at the same data
directory refuses to start. Nonce keys are bound to a fresh per-process boot epoch, so
handshake nonces issued before a restart cannot be replayed, and owner-transfer nonces
are persisted in SQLite until their signed timestamp window expires.

**Backup and restore.** A backup writes the SQLite snapshot, blobs, avatars, TLS
identity when enabled, and `backup.json`, then seals them into one archive
(`backup.syna-backup`) with Argon2id (64 MiB, t=3, p=1) → HKDF-SHA256 →
AES-256-GCM. The passphrase comes only from an owner-only file named by
`SYNA_BACKUP_PASSPHRASE_FILE`; without it the backup fails closed, and the single
opt-out (`SYNA_BACKUP_UNENCRYPTED=1`) prints a plaintext warning. The plaintext
staging tree is fsynced, sealed, then deleted. It fails closed when the database says
TLS was enabled but no TLS directory is supplied, when the TLS key does not match the
certificate, when referenced blob/avatar trees are missing, or when a copied tree has
fewer files than the database references. A failed run removes the partial
destination (or restores a caller-provided empty directory to empty). The manifest
records `schema`, `complete`, the server ID, the database hash, per-file SHA-256/size
entries, counts, TLS inclusion, layout and schema generations, and a timestamp, and is
authenticated by a separate HMAC key carried inside the encrypted end frame. Treat
the backup as equivalent to the live directory: it contains the server identity seed,
TLS private key, bearer-token digests, and ciphertext. `--verify` and `--restore`
check the manifest MAC, every file hash and count, TLS key/cert pairing, the server
ID, and refuse a database older than its manifest. Restore only into an offline relay
data directory;
after restore, all bearer tokens remain valid until their stored expiry unless the
operator revokes them, setup codes do not survive (a fresh one is generated if the server
is unclaimed), and nonces issued by the pre-restore process are invalid because the boot
epoch changed. Delete or rotate any backup that may have been exposed.

**Ports.** 8443/TCP client API (TLS 1.3 + HTTPS; WebSocket `/v1/events`), default
`127.0.0.1:8443`. 8444/TCP admin API, TLS, loopback by default. 443/TCP optional for ACME
TLS-ALPN-01 or a reverse proxy; 80/TCP optional for HTTP-01/redirect only. No plaintext app
listener. Docker publishes 8443 and, if needed, `127.0.0.1:8444`, never `0.0.0.0:8444` by
default; the container config binds `0.0.0.0` internally, and host publishing controls
exposure.

**M1 reachability.** `SYNA_BIND` is an IP literal plus port; hostnames are not resolved.
The server has no built-in NAT traversal, hole punching, UPnP, or
relay. Without a public address, use router port forwarding plus DDNS, a VPN overlay
(Tailscale/WireGuard), or a TCP/TLS passthrough tunnel. Raw TLS must terminate at Syna:
the M1 client pins the server certificate and auth binds to the server's TLS fingerprint,
so an HTTP reverse proxy that terminates TLS is not supported. The desktop GUI exposes an
advertised URL for setup/invite QR codes and warns about loopback-only binds, missing
public URLs, plaintext HTTP, and TLS-disabled exposure. A non-loopback `SYNA_BIND` with
TLS disabled refuses to start; `SYNA_ALLOW_INSECURE_BIND=1` is the explicit development
override. M1 can run plain HTTP for isolated
development; it is not a supported public deployment.

**M1 logs, redaction, and retention.** Structured application logs are
metadata-minimized, not just filtered by level. Every identity, mailbox, group,
invite, blob, avatar, package, and join-request identifier in a log field is
replaced by a 12-hex-character label derived as
`HMAC-SHA-256(per-boot key, "Syna/v0.1/log-id" || 0 || value)` and truncated.
The key is fresh random memory on each start, so labels group events within one
process run but cannot be correlated across restarts, backups, or with any
persisted hash. Log labels are diagnostics only and never drive routing,
authorization, or rate limits. The executable also scrubs any run of 32 or more
hexadecimal characters on the way to stderr as a last line of defence, so a
missed field or `Display` impl cannot print a raw Syna ID. Bearer and setup
tokens, push endpoint capability URLs, invite codes, message contents, and raw
service names are never logged; the server profile change log records the name
length, not the name.

`RUST_LOG` defaults to `info`. Operators who raise it to `debug` get the same
redaction. Access logging (request lines with source address, path, and status)
is **opt-in** and, when enabled by the operator's proxy or service manager, must
be retained for at most 24 hours; the shipped binary emits no per-request access
line of its own. The systemd unit and GUI supervisor write structured logs to
journald or a rotating file; the deployment guidance is 14 days for application
logs, and operators MUST NOT ship startup output (which carries the one-time
setup code and server ID) to a shared log aggregator.

The owner audit log is hash-chained (see the audit section below) and retained by
count (newest 10,000 rows) **and** by time:
`SYNA_AUDIT_RETENTION_DAYS` defaults to 90 and is clamped to 30–90 days, so a
typo cannot extend it or disable cleanup. The sweep runs at startup and every
five minutes, in bounded 500-row batches. Owner audit rows carry Syna IDs and
bounded metadata JSON because the relay owner must be able to review owner
actions; they never carry IP addresses. The administrative `admin_audit` table
described in the schema section may store `source_ip_hash`; that hash is
derived from the same **per-boot** key and truncated to 32 bits, so it cannot be
correlated across restarts. Hashes written by older releases used a stable
server seed and a full-length digest; they remain in old databases, are
meaningless for correlation, and are not migrated (a migration would have to
retain the linking property to be useful).

**Server identity seed at rest (SRV-09).** With
`SYNA_SERVER_SEED_PASSPHRASE_FILE` set, `server_meta.server_seed` is replaced by
`server_seed_sealed` (Argon2id 64 MiB/t=3/p=1 → AES-256-GCM, label-bound AAD).
The plaintext row is deleted only after the sealed value is durable, and a
missing or wrong passphrase fails closed instead of regenerating the identity.
A world-readable or foreign-owned passphrase file is rejected. The same
passphrase also seals `tls/key.pem` (written as `tls/key.pem.sealed`, with a
legacy plaintext key migrated and removed; a sealed key without a passphrase
fails closed rather than rotating the certificate). This is defence against a
stolen database or key file; a running relay holds both in memory, so volume
encryption and an OS keychain/TPM remain the stronger options.

**Argon2id parameter storage.** Invite and group-invite verifiers record the
cost (`kdf_memory_kib`, `kdf_iterations`, `kdf_parallelism`) they were created
with, so a future cost bump still verifies codes issued before it. Verification
uses the stored values and treats an out-of-range stored value as corruption
rather than as a request for a cheap hash. The one-time owner setup code is
regenerated at every startup with the current cost, so it needs no stored
parameters and no rehash-on-verify path.

**Subpoena and disclosure surface.** A server operator who receives a legal
request can disclose, at most: registration identities and public keys, display
names, group names and rosters, delivery metadata (the 1:1 envelope body's
plaintext sender header, recipient mailbox, message sizes, timestamps, sequence
numbers), attachment/blob metadata, avatar images, invite and ban records, the
owner audit rows above, and any access logs their own deployment enabled. Group
message rows expose the sender only through the keyed `sender_tag` and sealed
`sender_sealed` value, and the relay must hold the sibling
`syna.db.sender-tag.key` file (not a database row) to name a sender. Message bodies, attachment bytes, MLS group ciphertext, and
private keys are ciphertext or absent. Application logs do not
add a second copy of the social graph: they carry per-boot labels and no stable
identifiers, and the relay does not log endpoint URLs, tokens, or IP addresses.
Backups contain the database, blobs, avatars, TLS/server keys, and the
sender-tag key file; operators MUST encrypt backups and treat them as the same
disclosure surface.

**M1 group log retention.** `SYNA_GROUP_LOG_RETENTION_DAYS` sets the relay-side
retention window for group log ciphertext. It defaults to `180`; `0` disables the
sweep. The server sweeps at startup, every five minutes in the executable, and
inside a group append's write transaction. Each pass deletes at most 256 expired
rows, so a large backlog drains gradually instead of stalling the live server.
Only `group_messages` ciphertext rows are removed. The `groups` row, the
`group_members` routing mirror, and `next_group_seq` are preserved, so sequence
numbers never rewind and clients keep their own local group history. New members
only need a recent Welcome; older Welcome rows can expire too. This is bounded
relay history, not server-side burn erasure: it does not recall ciphertext
already delivered to clients, and backups may still contain older rows.

**Sender index minimization (MET-03).** Relay indexes never store a raw sender
Syna ID. `envelopes.sender_tag`, `group_messages.sender_tag`, and
`group_log_sender_usage.sender_tag` hold a 128-bit truncated
`HMAC-SHA256(sender-index-tag-key, "sender\0" || syna_id)`. The per-relay key
is one random 32-byte file beside the database (`syna.db.sender-tag.key`, mode
0600), created on first open and loaded into a per-connection TEMP table; it is
not a `server_meta` row, so a database-only dump cannot recompute tags. A legacy
`server_meta.sender_tag_key` row is moved to the file and deleted on first open.
The tag key and a separately derived AES-256-GCM sealing key are never derived
from a client value. Envelope idempotency is `(mailbox_id, sender_tag,
envelope_id)` and group retry IDs are `(group_id, sender_tag,
client_message_id)`, so deduplication and the per-sender quota still work. The
group fetch response must keep returning the raw `sender_id` to wire-compatible
clients, so each group row also stores `sender_sealed` (nonce + AES-256-GCM
ciphertext of the 16-byte Syna ID) and the relay decrypts it for the response.
Neither the tag nor the sealed value is an index keyed by the raw ID.

The 1:1 envelope *body* still contains the sender in the plaintext CBOR header
the recipient must receive, so this is index/linkage minimization, not sender
hiding; the complete fix is MET-13. A partial table dump that excludes
`server_meta` cannot map a row to a Syna ID, and the same is true of ordinary
query-time views of the row tables. A dump that includes `server_meta` can
recompute tags for candidate IDs and decrypt `sender_sealed`; treat
`server_meta` and backups as key material. An older database is migrated once
inside one transaction: rows are streamed into the new columns, row counts are
verified, and any failure rolls the whole migration back. A database written by
a newer sender-linkage generation is refused (`SenderTagDowngrade`), a
tag-bearing database whose key was lost fails closed, and older binaries cannot
read the new schema because the raw columns and counter table are gone. A
legacy row whose sender cannot be parsed keeps an empty tag, so it remains
fetchable but cannot match a retry from that sender.

**Envelope header confidentiality (MET-13).** When both sides negotiate the
`header-confidentiality` capability, a 1:1 envelope uses the v2 outer layout:
`{routing, wrapped_header, ciphertext}`. The relay sees only the recipient
mailbox, a random message id, the ciphertext size class, and an expiry hint;
the sender, devices, timestamp, session id, ratchet keys, and message kind are
inside a header sealed to the recipient's identity DH key. The relay validates
the routing prefix and framing, checks `routing.mailbox` against the requested
mailbox, bounds a non-zero `expires_at` to the retention window, and stores the
submitted bytes unchanged. It never opens, re-encodes, or logs the sealed
header. `GET /v1/server` includes `header-confidentiality` only for a client
that offers it in `X-Syna-Capabilities`; an unnegotiated client receives the
same capability list as before. The envelope cap is 1 MiB + 2 KiB for v2 (the
same 1 MiB body bucket plus a bounded wrapper allowance) and 1 MiB for v1.
Idempotency and quota continue to use the authenticated uploader through the
keyed `sender_tag` only. A v2 session never downgrades to v1; legacy v1
envelopes still decrypt for the documented sunset window.

**Group log write quota.** A group keeps at most 10,000 live rows and 256 MiB of
ciphertext, and one sender may occupy at most 5,000 rows / 128 MiB of that log.
The per-sender share prevents a single member from denying the log to everyone
else; a sender at its share receives `409 group_sender_quota`, while other
members can still append. A group at the aggregate cap receives
`409 group_log_full`. `group_log_usage` and `group_log_sender_usage` are
maintained by SQLite triggers in the same transaction as every insert/delete,
so an append checks constant-size counters instead of scanning the live log;
retention sweeps and purges update the same counters. The per-sender counter is
keyed by `sender_tag`, never by the Syna ID. The counters are rebuilt once from
existing rows when an older database is upgraded. The group owner can recover
space with `DELETE /v1/groups/{gid}/messages[?up_to_seq=N]`; the optional cutoff
is inclusive and omitting it purges the whole log. The purge is audited, never
rewinds `next_group_seq`, and leaves the group state, membership mirror, and
clients' local history intact. The retention sweep still removes expired rows
automatically.

**Aggregate storage ledger and disk watermark.** `storage_ledger` tracks durable bytes
per identity across queued envelopes (recipient), blobs, avatars (uploader), and MLS
KeyPackages. Group-log ciphertext is charged by sender tag in the separate
`storage_sender_ledger`, and `identity_storage_used` sums both ledgers, so a
group row never needs a Syna ID beside it. SQLite triggers update the ledgers in the
same statement as every insert/delete and abort the write with `507
storage_quota_exceeded` when `SYNA_IDENTITY_STORAGE_BYTES` (default 4 GiB) would be
exceeded. Per-resource caps still apply first. This prevents multiplying the
mailbox/group/blob/avatar caps across many resources. The API preflight sums both
ledgers; the group trigger enforces the sender-tag portion atomically, while the
other resources keep their own trigger check. `SYNA_MIN_FREE_DISK_BYTES` (default 1 GiB)
is a live filesystem watermark checked before envelope, group-log, blob, avatar, and
KeyPackage writes; below it the relay returns `507 relay_storage_full`. The executable
runs a bounded maintenance pass every five minutes (and immediately at startup) that
sweeps expired envelopes, group ciphertext, blob rows/files, KeyPackages, pending
avatars, old invites, and decided group join requests. Each class is limited per pass,
so a large backlog drains gradually. The same pass scans the configured blob and avatar
directories for at most 4,096 entries with no matching database row and an mtime at least
24 hours old, which collects crash-orphaned files without racing an in-progress upload.
Symlinks are skipped and a blob candidate is rechecked under its per-blob write lock
before removal. Both ledgers are rebuilt once when an older database is upgraded and then
kept current by triggers.

**Blob reservation accounting.** A live reservation is charged at least 4 KiB even when
the declared ciphertext is smaller, because each reservation consumes a SQLite row,
chunk metadata, and possibly an inode. One identity may hold at most 1,024 unfinished
reservations; beyond that it receives `409 blob_reservation_quota`. Expired reservations
are swept in bounded batches by the maintenance pass and opportunistically before a new
reservation.

**Avatar pending uploads.** An avatar upload does not become the active avatar
until a signed identity document, group state, or server profile references its
ID and hash. The relay keeps at most four uncommitted uploads per identity,
group, and server, pruning the oldest pending row and file on the next upload.
Pending rows older than one hour are removed by the startup/five-minute sweeper;
a committed (signed-state referenced) avatar is never removed by that sweep.
Deleting an identity or group, or deleting the identity avatar, also removes its
pending files.

### 2.1 TLS, identity, rotation

`rustls`, TLS 1.3 only, 0-RTT/renegotiation off, strong AEAD, HTTP/2 API, HTTP/1.1
WebSocket upgrade. Default: self-signed ECDSA P-256 certificate, rotated every two years,
for private/LAN deployments; public deployments should use ACME or another hostname-valid
certificate. There is exactly one TLS validation model: **app-layer pinning of the Ed25519 server
identity is mandatory**. Hostname-valid certificates (ACME or operator-supplied) are
recommended; self-signed certificates are permitted only with pinning; SPKI pinning is an
optional additional control. A valid certificate never substitutes for the identity pin.

`GET /v1/server` and the WebSocket `hello` return `server_pub`, `server_id`, the canonical
fingerprint, and a signature over the handshake transcript; a missing `server_pub` or an
unverifiable proof is a protocol error. The `hello`/`auth` transcript binds the pinned
fingerprint, server and client nonces, and the TLS exporter (protocol §9). This detects a
TLS-terminating MITM even with an untrusted certificate, but not a compromised server or
malicious invite. Invite and setup links carry the URL, fingerprint, and code; compare
fingerprints out of band when trust is uncertain. ACME is optional (TLS-ALPN-01/DNS-01,
auto-renew); custom certificates are supported.

**Address-change challenge.** The Android server-address preview and apply probe
`GET /v1/server` with a fresh 32-byte `challenge` query parameter (64 hex characters). The
relay adds `client_challenge` to the signed hello transcript when it is present, and rejects
a malformed value with `400 invalid_challenge`. The client verifies the hello with that exact
challenge in addition to the same-server identity and TLS-binding checks. Each preview and
apply generates new randomness; a reviewed preview challenge is never reused. Omitting the
parameter preserves the legacy signed transcript for older clients, but that path remains
replayable and must not be used for an address change. An older relay that ignores the
parameter returns a legacy signature, which the new client rejects for an address change, so
update the relay before moving its address.

**Identity and display.** A 32-byte Ed25519 seed at init, versioned/checksummed, zeroized on
shutdown. It derives
`server_id = H(DS("Syna/v0.1/server-id", server_pub))[0..16]` and
`fingerprint = checksum_encode(H(DS("Syna/v0.1/server-fp", server_pub))[0..16])`.
Fingerprints and Syna IDs render as Crockford base32 groups of five; hexadecimal is a
transport/storage encoding, not a display format. The server's `srv:` ID is the display
form of `server_id` in the same Crockford construction with a distinct `srv:` prefix; the
fingerprint remains a separate value. Invites and setup links pin the fingerprint.

**Server profile.** The server identity has a signed profile separate from the owner's Syna
identity: name (1-10 Unicode scalar values, NFC, no control characters or bidi overrides),
avatar ID and SHA-256, description, owner/admin list, `srv:` ID, fingerprint, and
`profile_version`. The server Ed25519 key signs the canonical profile; the exact signed
bytes are stored. Updates are owner/admin-only, increment `profile_version`, require the
expected current version, and are audited. Claiming ownership, adding/removing an admin, or
transferring ownership re-signs the profile with a version bump in the same transaction.
`GET /v1/server/profile` returns the signed profile and badge attestations;
`PUT /v1/admin/server/profile` updates name, description, and avatar. **M1 note:** the
shipped signed profile has no owner/admin list, so a server-owner transfer changes only
`identities.role` and leaves the signed profile bytes unchanged. The name bound is 10
Unicode scalar values in the DB, API, and UI; Chats rows ellipsize overflow and Server Home
shows the full value. Description is plain text, NFC, 0-500 scalar values / 2,000 UTF-8
bytes, with bidi overrides rejected. Clients keep the highest verified `profile_version` and ignore a lower
one; a restore can serve an older profile, which clients treat as stale rather than as a
rollback.

`ServerHello` carries the profile summary: `name` (max 10 scalar values), `avatar_id`,
`avatar_hash`, and `profile_version`. This supersedes the earlier 64-character
`ServerHello.name` bound; the protocol document must match. A `ServerHello` profile summary
that does not resolve to the current signed profile is stale; the client refetches
`GET /v1/server/profile` and verifies the server signature.

**Rotation.** Server identity rotation is separate from user identity rotation. The old
server key signs a canonical old-to-new proof containing the old and new public keys,
IDs/fingerprints, `effective_at`, and reason; the new key signs the same transcript. New
links pin the new key. Connected clients must verify the proof and require explicit user
confirmation; there is no silent pin change. After rotation the new key re-signs the server
profile with a version bump; the `srv:` ID and fingerprint change, and server-scope avatar
rows are re-scoped to the new `server_id` in the same transaction. Badge attestations bind
the old server identity and are not transferable, so clients show no badge until the issuer
reissues for the new key. Offline clients see a pin mismatch and block
until the operator verifies the new fingerprint out of band. A stolen old key makes
rotation damage control, not recovery. User identity keys do not rotate in v1: reinstalling
without recovery creates a new Syna ID, and the server never treats a new key as the same
identity.

## 3. First run, ownership, invites

**Init.** `synad init --data-dir <dir> --name <name> --bind <addr>` creates the data dir
(`0700`), identity, self-signed TLS, DB, `admin.token` (`0600`), initial signed server
profile (version 1, empty description, no avatar, owner/admin list from `admin_pubkeys` when
configured), and a setup token unless `admin_pubkeys` is configured; it writes `setup.token`
(`0600`) only in that case and starts unclaimed (or
configured if `admin_pubkeys` is set). `--name` is 1-10 Unicode scalar values, NFC, no
control characters or bidi overrides; an invalid name fails init. Refuse a non-empty dir
without `--force`; never print the seed/admin token.

**Setup token.** 10 Crockford-base32 characters total: nine random (45 bits) plus a
checksum, displayed `XXXXX-XXXXX`. TTL 15 min (5–60). One active token; a new one
invalidates the old. Store only an Argon2id hash (m=64 MiB, t=3, p=1) with a 16-byte salt in
a `setup_tokens` row (`token_id`, `hash`, `salt`, `expires_at`, `attempts`, `claimed_at`,
`created_at`). Plaintext lives only in `setup.token`, the GUI, and the clipboard; headless
init prints it once to the console, never to the structured log. The setup QR/link is
`syna://setup?v=1&h=<https-url>&fp=<fingerprint>&c=<code>`; clients claim through that flow,
and the normal join screen never accepts a setup code. **M1 implementation note:** the shipped QR/link format is
`syna://setup?url=<urlencoded-base-url>&code=<code>&mode=setup|invite&fp=<tls-cert-sha256-hex>`.
The `fp` value is the SHA-256 of the TLS leaf certificate, not the 16-byte Syna server
identity fingerprint. See `android/app/src/main/java/com/syna/app/data/SetupLink.kt`.

Redemption is one transaction: checksum → `token_id` → constant-time Argon2id →
TTL/attempt/claimed check → nonce verification → identity signature (the identity key
authenticates device 0) → owner identity/device/mailbox → mark claimed → re-sign the server
profile with the owner/admin list and a version bump → delete file → audit. `POST /v1/setup` must include the single-use nonce from `GET /v1/server` and the
signed registration payload; the server consumes the nonce atomically and rejects replay.
Limit 5/min and 20/hour per IP plus a global budget; five failed setup attempts invalidate
the token. 45 random bits are safe only while online guessing is rate-limited and the global
budget is enforced. The **first client to redeem becomes owner**; normal operation has
exactly one owner, and transfer requires the current owner's signed action. Only local
break-glass can clear or replace the binding. Android clients expose this as the
claim-server flow (`ONB-04`/`SRV-00`), not as a normal invite.

**M1 implementation note.** The shipped verifier lives in `server_meta` as
`setup_code_salt`, `setup_code_hash` (Argon2id, 16-byte salt), and
`setup_code_created_at`; the raw code is never persisted. The code is 10 Crockford
characters with 48 random bits and no checksum. TTL is 15 minutes. Setup attempts are
limited by a global bucket (burst 10 / 10 per minute) and a per-source-IP bucket
(30/min); trivially malformed or oversized codes are rejected before hashing and do not
consume a permanent failure lock, so an attacker cannot lock claiming without spending
the rate budget. There is no persistent setup-attempt lock to carry across restarts.
An unclaimed restart rotates the code and prints the new one; a claimed restart keeps
no setup verifier. The signed admission transcript and single-use nonce described above
are implemented. The headless server prints the setup code to stdout once; treat
startup logs as secret and do not ship them to a shared log aggregator.

**Server-owner transfer (M1).** The relay owner role lives in
`identities.role` (`owner`/`member`) and is separate from MLS group ownership. The current
owner transfers it with `POST /v1/owner/transfer` and both a bearer token and a fresh
Ed25519 signature. The signed transcript is canonical CBOR
`{1: server_id bstr16, 2: from bstr16, 3: to bstr16, 4: timestamp u64, 5: nonce bstr32}`
under `DS("Syna/v0.1/owner-transfer", …)`. The request body is
`{"syna_id", "timestamp", "nonce", "signature"}` (target Syna ID, Unix milliseconds,
32-byte nonce, 128-hex signature). The server requires the timestamp within five minutes,
consumes the nonce once from a bounded in-memory replay cache only after the signature and
owner-role checks pass, then swaps both roles in one SQLite transaction (old owner first so
the partial unique owner index is never violated). The target must be a current, unbanned
member and cannot be the caller. Tokens are identity-bound and are not deleted. Responses:
`200 {"owner_id","previous_owner_id"}`; `400 invalid_transfer_signature`;
`403 forbidden` for a non-owner; `409 owner_transfer_invalid` for self, unknown, deleted, or
banned targets; `409 transfer_replay` for a reused nonce. Transfer is immediate, the old
owner becomes a member, and only the new owner can transfer it back. The authenticated
`GET /v1/me` returns `{"syna_id","role"}` so either client can refresh its role without
waiting for token expiry; there is no member-directory endpoint. Group ownership and group
membership are untouched: the old server owner may still own a group and must use the
separate future group-transfer flow to move it. Owner account deletion remains blocked while
the identity is the server owner and, after a server transfer, while it still owns any group
(the existing `groups_pending` rule).

**Unclaimed mode.** Only `GET /v1/server` (profile summary: name, avatar ID/hash, profile
version, versions, fingerprints, claimed=false), `POST /v1/setup`, and `/healthz`. Avatar
image fetch, `GET /v1/server/profile`, auth, invites, envelopes, blobs, and admin mutations
return `503 server_unclaimed` until claimed. LAN/public bind is allowed for claiming, but
warn against leaving it exposed. A restart keeps the identity and unexpired token;
regenerate locally via the GUI or `synactl setup-token --regenerate`.

**`admin_pubkeys`/break-glass.** Config may list trusted Ed25519 keys; if non-empty at
first init, no setup token by default (`--setup-token` forces one), the first key is owner,
the rest admins. Each still needs an identity/device registered through an invite. If both
modes exist, keys are always trusted; the token claims ownership only if none exists.
`synactl break-glass` is local-only, requires data-dir access, refuses while the server
holds the lock, and supports `reset-owner`, `unclaim`, `reset-setup-token`, `add-admin`,
`remove-admin`, `disable-remote-admin`, `rotate-local-token`, `badge install|remove`,
`show-status`, `verify-db`, and `export-audit`. The local admin API exposes the same
`reset-owner`/`unclaim` operations for an attached local server (loopback only).
`reset-owner` clears the owner binding so the
host can claim again; `unclaim` returns the server to unclaimed mode and revokes sessions.
Both are audited, require explicit confirmation, and cannot decrypt envelopes or blobs.
Filesystem access is host control.

**Invites.** Random `invite_id`; a 10-character Crockford code (same alphabet/checksum) with
45 random bits; inviter; 7-day TTL; `max_uses = 1`; bound identity/device after redemption.
Store an Argon2id hash with a per-invite salt. Link
`syna://invite?v=1&h=<https-url>&fp=<fingerprint>&i=<id>&c=<code>`; the link carries only
URL, fingerprint, invite ID, and code. **M1 implementation note:** the shipped QR/link format is
`syna://setup?url=<urlencoded-base-url>&code=<code>&mode=setup|invite&fp=<tls-cert-sha256-hex>`.
The `fp` value is the SHA-256 of the TLS leaf certificate, not the 16-byte Syna server
identity fingerprint. See `android/app/src/main/java/com/syna/app/data/SetupLink.kt`. `POST /v1/invites/redeem` verifies the nonce and
signed registration payload and consumes the invite atomically. The code is shown once; the
server cannot re-display it, so a lost link means revoke/recreate. Role is `member` only in
v1; admin rights come from `admin_pubkeys`, break-glass, or a local owner, never a shareable
invite. Member invites accept optional `max_uses` 1..100. Invite-only is default; no open
registration.

**Group invites and the join queue.** A group invite is separate from member
admission and does not create a relay identity. The current group owner or an
admin can create, list, or revoke one (`POST/GET /v1/groups/{gid}/invites`,
`DELETE /v1/groups/{gid}/invites/{invite_id}`). Codes are 10 Crockford
characters stored as Argon2id digests with a per-invite salt; TTL defaults to
7 days (1..30 accepted) and uses to 1 (1..100 accepted). An authenticated relay
member redeems a code through `POST /v1/groups/{gid}/invites/redeem`, which
creates a pending `group_join_requests` row and never adds group membership.
The owner or an admin reviews pending requests and approves or rejects them;
`decided_by` records that actor. Approval only records the decision; the
manager's client must then submit the signed membership update and MLS
commit/welcome through the existing admin-or-owner add path. Pending requests
are unique per group and identity, expire with their link, and are rate-limited
per redeeming identity.
The shipped link is
`syna://group?v=1&h=<urlencoded-base-url>&fp=<tls-cert-sha256>&gid=<32hex>&c=<code>`;
clients compare the link's server URL and fingerprint with the already connected
server and never use the link to switch servers or replace the pin. See
[groups.md](groups.md#group-invite-links-and-join-requests).

**Safe defaults.** Invite-only registration; client/admin bind `127.0.0.1:8443`/`:8444`;
remote admin off; 15-min single-use setup token; 7-day single-use member invites; 24-hour
bearer tokens; 30-day envelopes; 256-member groups (clients should target 100); 1 MiB
envelopes; 100 MiB attachments (1 GiB cap); 10 MiB voice attachments with a 5-minute
declared-duration ceiling; 1 GiB queue per identity, 1 GiB blob quota per identity, and a
4 GiB aggregate durable-storage budget per identity across envelopes, group logs, blobs,
avatars, and KeyPackages; 4 KiB minimum blob-reservation accounting; 1 GiB free-disk
watermark that refuses new durable writes; avatars JPEG/PNG/WebP, square,
64-4096 px, max 2 MiB, at most 20 active and 40 MiB total per identity; server profile name
max 10 scalar values; group profile name max 64 scalar values; metadata-only logs kept 14
days; four connections per device.

## 4. Authentication

**Keys and registration.** One Ed25519 identity key per user. v1 has no separate device
signing key: the identity key authenticates the single device, addressed as `device_id = 0`
(stored as the text `'0'`). `devices.pubkey` is a future-compatible mirror of the identity
public key. v1 ships one device per identity; the schema reserves device IDs, but separate
device keys and device certificates are post-v1 multi-device work. The server derives the
Syna ID and rejects a mismatch.

`POST /v1/setup` (first owner) and `POST /v1/invites/redeem` (member) accept the same
registration body:

| Field | Meaning |
|---|---|
| `syna_id` | Self-certifying ID; `identity_pub` is derived from `idoc` |
| `idoc` | Identity document signed by the identity key; includes display name/profile metadata |
| `device_id` | Fixed to `"0"` in v1; future devices get other IDs |
| `signed_prekey`, `one_time_prekeys[]` | SPK and a bounded OPK batch, signed by the identity key |
| `nonce_s` | Single-use nonce from `GET /v1/server` |
| `admission_id` | Invite ID for `/v1/invites/redeem`; null/absent for `/v1/setup` |
| `code` | Setup or invite code, normalized before hashing |
| `sig` | Registration signature by the identity key over `server_id`, `syna_id`, `device_id`, `nonce_s`, `admission_id`, token hash, and registration material |

**M1 implementation note.** The shipped body is `{bundle, code, nonce, signature,
invite_id?}`. `bundle` is the base64url canonical `PreKeyBundle`; `nonce` is the
64-hex single-use value from `GET /v1/server`; `signature` is 128 hex characters over
`canonical_cbor({server_id, nonce, mode, invite_id, bundle_sha256})` under
`DS("Syna/v0.1/admit-identity", …)`, where `mode` is 1 for setup / 2 for invite and
`bundle_sha256` hashes the exact decoded bundle bytes. The server verifies the bundle,
code hash, and ID/document match, consumes the nonce once, then registers the identity.
The multi-OPK batch and `token_hash` transcript above remain the target shape.

The response is `{identity_id, device_id, mailbox_id, role}` where `role` is `owner` or
`member`, plus an initial 24-hour bearer token and the server identity proof
(`server_pub`, `server_id`, fingerprint, signature). The token has the same format and
verification path as `POST /v1/auth`. The server verifies the ID, document, profile and
display-name bounds, signatures, nonce, token validity, and ban state; one transaction
consumes the nonce and the setup/invite token atomically, checks uniqueness, and creates
identity/device/mailbox/prekeys. A duplicate by the same identity is idempotent only if it
already consumed that token; otherwise `409 conflict`. No password, email, or phone exists.

**Device authentication.** `POST /v1/auth` is authoritative. `GET /v1/server` returns
`server_pub`, `server_id`, the fingerprint, and a single-use `nonce_s` valid for 5 minutes;
the client verifies the pin and server signature, then posts
`{syna_id, device_id: "0", nonce_s, nonce_c, sig}` where `sig` is made by the identity key
over the transcript containing `nonce_s`, `nonce_c`, and the TLS exporter. The server checks
the signature, device binding, nonce freshness/atomic consumption, revocation, and ban, then
returns the bearer token and expiry. Unknown devices get a generic `401 unauthenticated`;
failures are limited per device/IP with persisted lockouts. WebSocket `hello`/`auth` is only
the event-channel handshake: it verifies the same challenge and may mint the same token, but
it never carries envelope, group, blob, or admin requests. Prekey upload, signed-profile
update, and revocation require an identity signature (device 0), not just a bearer token.
The shipped `PUT /v1/devices/0/prekeys` body is `{bundle, nonce, signature,
signature_pq?, update_kind?, clear_one_time_prekey?, one_time_prekeys?,
pq_one_time_prekeys?}`. `nonce`
is a fresh 64-hex server
nonce from
`GET /v1/server`; `signature` is 128 hex characters over
`canonical_cbor({server_id, syna_id, device_id, nonce, update_kind, bundle_sha256,
clear_opk})` under `DS("Syna/v0.1/prekey-update", …)`, where `update_kind` is `prekey`
(default) or `profile`, `bundle_sha256` hashes the exact decoded bundle, and `clear_opk`
is 0/1. When the uploaded identity document is v2, `signature_pq` (hex-encoded
ML-DSA-65) over the v2 transcript is required and the v1-only form is rejected; the
stored v2 document also makes the upgrade sticky, so a later v1 document is refused.
The server consumes the nonce once and rejects a stale/equal profile version
(with a rollback on any changed document), a decreasing signed-prekey or one-time-prekey
id, and `Some(OPK) -> None` unless the signed `clear_one_time_prekey` flag is set.
`one_time_prekeys?` is an additive batch of canonical `OneTimePreKey` values, each signed
by the identity key; 0.1.7 clients omit it and the server stores the OPK embedded in
`bundle`. The relay keeps at most 200 unused OPKs per device for 90 days and never makes a
claimed id claimable again.

**PQXDH (v2) prekeys.** The relay accepts a `PreKeyBundle` v2 additively: the v2 fields
are verified against the identity document exactly like v1 (`pqspk` and `pqopk` signatures
bind the Syna ID and device 0), and v1 uploads are unchanged. A v2 bundle may also carry
`pq_one_time_prekeys?`, an additive batch of canonical `PqOneTimePreKey` values (at most
200 per request) signed by the identity key. The relay stores:
- the current **PQSPK** only (`pq_signed_prekeys`, one row per identity), and
- a bounded **PQ-OPK** pool (`pq_one_time_prekeys`): at most 200 unused keys per device,
  a 90-day unused TTL, oldest-id eviction, and a `pq_max_claimed_id` watermark so a
  claimed id can never be re-uploaded.

Both one-time pools use one `DELETE … RETURNING` claim inside `BEGIN IMMEDIATE`, so two
racing senders never receive the same classical or PQ key. The stored v2 bundle is
normalized to omit inline one-time prekeys (both kinds live only in the pools); this is
what makes a relay rollback safe. A v2 device cannot be downgraded to a v1 bundle
(`409 prekey_version_rollback`), and a v1 bundle cannot carry PQ one-time prekeys.
Identity deletion removes the PQSPK and PQ-OPK rows with the rest of the identity.

**Dual-signed prekeys and documents (PQ-04).** `one_time_prekeys`,
`pq_one_time_prekeys`, and `pq_signed_prekeys` gained a nullable `pq_signature BLOB`
column (an in-place `ALTER TABLE` migration for existing databases). Every insert path
writes the ML-DSA-65 signature when the uploaded prekey carries one, and the claim path
returns it, so a served dual-signed OPK or PQ-OPK verifies instead of failing closed.
A NULL row is v1-signed and is only served to a client that did not negotiate
`pq-signatures`. The upload transcript is verified with `signature_pq` when the uploaded
identity document is v2, and a v1-only signature is refused once the stored document is
v2. The relay rejects a v2 bundle that names a v1 identity document, so a stored v2
bundle can never be served unverifiable.

The relay serves dual documents by capability. `GET /v1/keys/{id}`, `PUT
/v1/devices/0/prekeys`, `GET /v1/server`, and `GET /v1/server/profile` read the additive
`X-Syna-Capabilities` request header; only a client offering `pq-signatures` receives v2
bytes. When an identity upgrades, the last v1 bundle is retained in
`identity_v1_bundles` and served, with v1-signed pooled keys, to every non-negotiating
client. An identity that was v2 from its first admission has no classical view: the
relay answers `409 pq_signatures_required` instead of serving bytes the client cannot
parse. The server profile needs no second row: the v2 encoding is derived from the stored
v1 profile fields (same version, name, and avatar) and is recomputed per negotiated
request. The v1 profile stays the canonical stored document, so existing tools and
avatars are unchanged.

**Rollout and rollback.** Deploy the relay **before** clients that upload v2. A relay
that accepts v2 advertises `pqxdh` in `GET /v1/server`; a v1-only relay rejects a v2
upload with `400 unsupported_version`, so a new client must be able to fall back to v1
until its relay is upgraded. Rolling the **binary** back to a v1-only release on a
database that has already run the current migrations is not supported: a live drill
with the v0.1.2 relay on a v2 data directory stops at startup with
`no such column: sender_id` because schema changes are forward-only. Roll back by
restoring the pre-upgrade backup (or keep the newer relay); do not point an older
binary at a newer database. The stored-bytes property still matters for a compatible
build: the v2 bundle contains the PQSPK and no inline one-time prekeys, so a relay that
serves the stored bytes verbatim returns a valid last-resort v2 bundle and cannot
repeat an OPK. v1 peers keep receiving their retained v1 bundles from a current relay.

**Sealed delivery tokens (MET-07, opt-in, default off).** With
`SYNA_SEALED_SENDER=1` a recipient can call `POST /v1/sealed/tokens` with its
bearer token to issue up to 20 single-use 32-byte tokens (only SHA-256 stored,
7-day expiry; 200 active max). A sender presents one to
`POST /v1/sealed/envelopes` without a bearer token; the relay requires a v2
envelope, validates routing, redeems the token atomically, and stores the
envelope under `sealed:<token-hash>` rather than a sender tag. The token is the
contact allowlist; blocking is implemented by `DELETE /v1/sealed/tokens` to
revoke unused tokens. Unknown/expired tokens return `401 invalid_sealed_token`;
a used token with a different envelope id returns `409 sealed_token_used`;
identical retries return the original sequence. Per-IP delivery rate is 30
burst / 30 per minute. `GET /v1/server` advertises `sealed-sender` only when
the feature is enabled and the client offers it. Android token exchange and
UX are not wired yet.

**v2-only default (server 0.1.7, MET-13).** The 0.1.7 relay refuses v1 at the
edge by default: v1 setup/invite bundles and v1 prekey updates get
`426 v2_required`, a non-negotiating client cannot fetch a bundle, and a v1
envelope send gets `426 v2_required` before the body is parsed. v2 admission,
prekey updates, fetches with `pq-signatures`, and v2 envelopes keep working, so
client 0.1.7 is unaffected. `SYNA_REQUIRE_V2_ENVELOPES=0` is the one-release
compatibility opt-out for a mixed fleet; set it only with the backup/upgrade
runbook in `docs/security/v2-default-rollout.md`. The startup log states the
policy, and `v2_required_total` in `/v1/ops/metrics` counts refusals for a
canary. A relay upgraded from 0.1.6 may still hold old v1 rows; drain them or
keep the opt-out until old clients have upgraded.

Identity key rotation does not exist in v1; a new key is a new Syna ID. The update path
is also served by the per-identity send bucket.

`GET /v1/keys/{syna_id}` claims one OPK with a single `DELETE … RETURNING` transaction so
two racing senders cannot receive the same key. The response adds `remaining_opks`,
`replenish`, `remaining_pq_opks`, `pq_replenish`, `spk_expires_at`, and
`spk_rotation_due` beside `bundle`; 0.1.7 clients ignore the new fields. A client that
offered `pq-signatures` receives the stored v2 bundle: the PQSPK is always present, the
PQ-OPK is claimed from its pool when available, and the bundle is never rewritten as v1.
A client that did not offer it receives the retained v1 view (or
`409 pq_signatures_required` if there is none). For a v1 bundle, `remaining_pq_opks` is 0
and `pq_replenish` is false. An empty pool yields `opk: null` / `pq_opk: null` with zero
remaining counts; a caller may pass `?require_opk=true` (classical) or
`?require_pq_opk=true` (v2) to fail closed with `409 prekey_unavailable` /
`409 pq_prekey_unavailable` instead.

**Client API surface.** Canonical durable operations (JSON over HTTPS; binary encodings per
§5):

```
GET    /v1/server
GET    /v1/server/profile            (signed profile + badges; auth)
GET    /v1/server/avatar             (current server avatar; public)
POST   /v1/avatars                   (upload; returns avatar_id + hash)
GET    /v1/avatars/{avatar_id}       (auth; image bytes, hash/ETag)
PUT    /v1/profile                   (signed identity profile; device 0)
POST   /v1/auth
POST   /v1/setup
POST   /v1/invites/redeem
GET    /v1/bans                      (owner)
GET    /v1/members                   (owner; ids, roles, join times only)
POST   /v1/bans                      (owner)
DELETE /v1/bans/{syna_id}            (owner)
GET    /v1/audit                     (owner; bounded newest-first audit history)
POST   /v1/owner/transfer            (owner + signed transfer transcript)
GET    /v1/me                        (authenticated identity's current relay role)
PUT    /v1/devices/{device_id}/prekeys
GET    /v1/keys/{syna_id}
GET    /v1/devices/{device_id}/prekeys/count
POST   /v1/envelopes                 (batch, <=100)
GET    /v1/mailboxes/{id}/envelopes  (after_seq, limit <=50)
POST   /v1/mailboxes/{id}/acks       (up_to_seq)
GET    /v1/envelopes/{id}/status
POST   /v1/groups
GET    /v1/groups/{gid}/profile      (signed group profile; active members)
PUT    /v1/groups/{gid}/profile      (signed profile update; owner/admin)
GET    /v1/groups/{gid}/events       (latest state + bounded event history)
GET    /v1/groups/{gid}/events/history (bounded event history; members only)
POST   /v1/groups/{gid}/events       (signed add/remove/role/rename)
POST   /v1/groups/{gid}/leave        (signed leave, actor == target)
POST   /v1/groups/{gid}/invites      (group owner/admin; create 10-char invite code)
GET    /v1/groups/{gid}/invites      (group owner/admin; metadata only)
DELETE /v1/groups/{gid}/invites/{invite_id} (group owner/admin; revoke)
POST   /v1/groups/{gid}/invites/redeem (relay member; creates pending request)
GET    /v1/groups/{gid}/join-requests (group owner/admin; pending or all)
POST   /v1/groups/{gid}/join-requests/{request_id}/approve (owner/admin decision)
POST   /v1/groups/{gid}/join-requests/{request_id}/reject (owner/admin decision)
DELETE /v1/identity
POST   /v1/blobs/reserve
PUT    /v1/blobs/{id}                (legacy single-request upload)
DELETE /v1/blobs/{id}                (cancel reservation / ungranted blob)
PUT    /v1/blobs/{id}/chunks/{i}
POST   /v1/blobs/{id}/complete
GET    /v1/blobs/{id}/status
GET    /v1/blobs/{id}                (Range; requires grant)
WSS    /v1/events
```

REST bodies are JSON. Sixteen-byte IDs are lowercase hex (32 characters); opaque CBOR
envelopes/chunks and signatures are base64url strings; integers are JSON numbers and
timestamps are Unix milliseconds. The inner envelope remains canonical CBOR; transport
encoding does not redefine it. Storage uses hex `TEXT` or `BLOB` consistently and never mixes
representations for the same field.

**Profiles.** `PUT /v1/profile` submits a complete identity document re-signed by the
identity key, with `profile_version + 1` and a later `created_at`; it may change the display
name and reference an avatar owned by that identity. The request carries `avatar_id` beside
the signed document; the server verifies the signature, version monotonicity, name bounds,
and that the avatar exists, belongs to identity scope, and its SHA-256 equals the signed
`avatar_hash`. `avatar_hash` is the signed binding; `avatar_id` is an API locator, not an
additional trust claim, and `avatar_id: null` clears the avatar. Registration starts with a
null avatar; avatars are added after authentication. The server stores the exact signed document and mirrors the display name,
profile version, and avatar hash. `GET /v1/keys/{syna_id}` returns the current signed
document plus an `avatar_id` locator when present; clients verify the fetched image against
the signed `avatar_hash`.
`PUT /v1/groups/{gid}/profile` accepts a signed group profile from an owner/admin, verifies the
actor's role against the membership mirror, the signature, monotonic `profile_version`, the
1-64 scalar/256-byte name bounds, and an avatar in group scope, then stores the exact bytes
and mirrors `groups.name` for the wire-compatible group list. Clients verify group profiles
themselves; the server mirror is routing/display metadata, not authority. Both profile
endpoints return `409 profile_conflict` for a stale version, `422 invalid_profile` for
bounds, and `403 avatar_not_owned`/`422 avatar_hash_mismatch` for a bad avatar reference.
Exact profile CBOR is protocol-owned.

**Group/profile metadata residual (MET-08).** The shipped signed `GroupMembership` is
signed but not encrypted, so its name and avatar reference sit in `groups.state`, with a
plaintext `groups.name`/`groups.avatar_id` mirror because `GET /v1/groups` and invite
redemption return the current name to wire-compatible clients. That mirror has no index,
is never logged, and is never returned to a non-member. Historical rename/avatar events are
pruned with the 30-day event window; the current value stays in the signed state. Removing
the plaintext mirror needs a protocol change and is the remaining MET-08 item. The
owner-visible `GET /v1/members` directory returns only `syna_id`, `role`, and `created_at`;
display names and avatar references stay in the identity document.

**Avatars.** Avatars are **server-visible metadata, not E2EE**. The M1
implementation currently uses `GET /v1/avatars/{syna_id}/{avatar_id}`,
`DELETE /v1/avatars`, and an `avatar_hash` response field; see
[../server/AVATARS.md](../server/AVATARS.md) for the shipped API. The design
below remains the target shape. The server receives the
image bytes, validates and stores them, and serves them to authenticated clients.
`POST /v1/avatars` accepts `image/jpeg`, `image/png`, or `image/webp` only, at most 2 MiB, square,
64-4096 px per side; it rejects SVG, HTML, animated images, mismatched magic bytes, trailing
polyglot data where detectable, and decompression bombs. Validation uses a memory-safe
decoder with a pixel cap. Before hashing and storing, the relay removes container metadata
without re-encoding: JPEG APP1/APP3–APP15/COM segments (EXIF, XMP, IPTC, comments), PNG
`eXIf`/`tEXt`/`zTXt`/`iTXt`/`tIME` chunks, and WebP `EXIF`/`XMP` chunks. APP0 (JFIF),
APP2 (ICC), and pixel data are preserved. A file with no removable metadata is stored
byte-for-byte, so a client that already strips EXIF locally still sees the same
`avatar_hash`. Uploads are bound to the authenticated identity and a scope (`identity`, `group`, or `server`); group/server
uploads require owner/admin authority at upload time and are re-checked when a signed
profile references them. The admin listener exposes `POST /v1/admin/avatars` for the Server
GUI's server-scope uploads; it applies the same validation, records the local-token/remote-key
actor, and returns the same shape. Return `{avatar_id, sha256 (lowercase hex), content_type,
width, height}`; signed CBOR profile fields carry the raw 32-byte hash. Fetch is authenticated
only:
`GET /v1/avatars/{avatar_id}` and the convenience
`GET /v1/server/avatar` return the image with `ETag: "<sha256>"`,
`X-Content-Type-Options: nosniff`, and an inline image disposition. Avatar-by-ID responses
use `Cache-Control: private, max-age=86400, immutable`; the changing server-avatar alias uses
`Cache-Control: private, max-age=300` and revalidates with the ETag. Fetching clients hash
the bytes and compare with the signed profile `avatar_hash`; the ETag is a cache validator,
not a trust anchor. There are no blob grants
and no public/CDN caching. Unknown,
purged (`deleted`), or unauthorized avatars return `404 avatar_not_found` to avoid an
existence oracle; `retired` avatars remain fetchable until their cache grace ends. Group
avatars are visible to active group members, the current server avatar is public, and
identity avatars are served only to the owner, a live group co-member, or an identity with a
retained envelope exchange on this relay. Every other authenticated member gets `404`, so the
endpoint cannot be used to confirm a Syna ID or read a stranger's picture; the relay can
still infer the contact/co-membership relation from the same envelope and group rows.
Replacing a profile avatar marks the old image `retired`, keeps it for 30 days for cached
clients, then GCs it; avatars do not count against the E2EE blob quota but have a separate
40 MiB/identity and 20-active-avatar cap. Upload limits: 5/min and 20/day per identity. A profile update that
references an avatar the actor does not own, or whose hash does not match, returns
`403 avatar_not_owned` or `422 avatar_hash_mismatch`.

**Server badges.** A badge is an issuer-signed `ServerBadge` attestation, never a server
self-claim. Kinds are `gold` (developer/reference server, signed by the developer release key) and
`blue` (verified server, signed by the Syna verification key); no badge is displayed
otherwise. Issuer public keys are pinned in the Android app; the server cannot issue or
assign a badge, and an admin cannot grant one. `GET /v1/server/profile` returns the exact
attestation bytes alongside the signed profile; `ServerHello` never asserts a badge, so a
client fetches and verifies the profile before showing one. The server stores them in `server_badges`.
It embeds the same pinned issuer public keys as the app for advisory verification; a known
issuer with a bad signature is rejected, an unknown issuer is stored as `unverified`, and
the `server_badges.status` column is advisory local state, not a badge claim. Clients remain
the final verifiers, showing no badge for an invalid, expired, or unknown-issuer
attestation. The compact UI shows one badge chip, gold taking precedence over blue; profile
details may list all valid attestations. Removed attestations are excluded from
`GET /v1/server/profile` and retained only for audit. Installation is local-only: a bounded
(≤64 KiB) canonical-CBOR attestation file is installed through the local admin API or
`synactl badge install`, never through a remote admin, network fetch, or self-service
endpoint; the server validates structure, subject `server_id`, kind, issuer, and signature
where known, stores the exact bytes, and audits every install/removal. The verification
criteria, review process, revocation, and issuer-key rotation are TBD; ordinary users have
no badge application channel in v1. A badge is a UI trust signal, not an E2EE,
identity, or moderation guarantee.

**Sessions.** A 32-byte bearer token, 24-hour TTL, SHA-256 at rest, sent in
`Authorization: Bearer` (never a URL). The token is scoped to one device/session generation
and is valid for REST, blob HTTPS, and the WebSocket event channel; device revocation
invalidates it and re-authentication rotates it. Max four per device. A stolen live token on
an unlocked device is device compromise; the token is not relay-proof by itself. The
24-hour bearer is the v1 pilot; the M1 production target in `docs/transport.md` is a
short-lived access token plus a device-bound refresh or DPoP proof.

**Admin auth.** Local: `admin.token` (32 bytes, `0600`), constant-time compared, loopback
`127.0.0.1:8444`; Unix socket (`0600`) or restricted Windows named pipe is an alternative.
Never in argv/logs; no cookies/CORS; reject browser `Origin`; validate `Host` against DNS
rebinding. Remote: an enrolled Ed25519 admin key, off by default, explicit bind. Each request
signs canonical CBOR, bound to the server identity through the signature domain:

```
sig = Ed25519.Sign(admin_key,
  DS("Syna/v0.1/admin-request", server_id) ||
  canonical_cbor({
    version: 1, method, path_and_query, timestamp, nonce,
    body_sha256, key_id
  }))
```

`path_and_query` is normalized before signing: percent-decode only unreserved characters,
remove dot segments, preserve path case, sort query parameters by name then value, and reject
duplicate names; no fragment. The same normalization runs on verification. Headers carry
`key_id`, timestamp, nonce, and signature; `body_sha256` is checked first. Reject ±300 s
skew, nonces seen in the last 10 minutes (persisted cache), revoked keys, and non-TLS.
Optional IP allowlist; 5/min/IP and 20/hour/key failure lockout. The local-versus-remote
permission matrix in §8 is normative. Remote admins cannot change admin keys, create,
download, or restore backups, rotate the server identity, or change network/TLS; those
remain local-only, containing a stolen key instead of granting permanent ownership.

**Errors.** One model: HTTP status plus a stable string `code` (for example
`409 membership_changed`, `409 conflict`, `409 identity_deleted`,
`409 profile_conflict`, `409 profile_required`, `413 avatar_too_large`,
`415 avatar_type_unsupported`, `422 invalid_profile`, `429 rate_limited`). Application codes
are not WebSocket close codes; WebSocket close codes are transport-only and never encode API
error semantics. Numeric `1000`-series application codes, if any, exist only inside CBOR
payloads.

**Replay.** TLS 1.3, 0-RTT off, single-use nonces, timestamp windows, 24-hour tokens,
idempotency keys. Ordinary traffic is not per-request signed; a stolen live token on a
compromised device is device compromise.

## 5. Data model

SQLite 3.37+ `STRICT`, foreign keys, WAL, `synchronous=FULL` default (configurable
`NORMAL` with documented tradeoff), 5 s busy timeout. UTC Unix ms; random 128-bit IDs.
Server storage uses lowercase hex `TEXT` for 16-byte IDs and `BLOB` for keys, hashes, and
ciphertext; do not mix representations. No plaintext message bodies, E2EE blob plaintext,
contact lists, or private keys are stored. Signed display names, group names, the signed
server profile, avatar images, badge attestations, and declared voice MIME/duration are
stored as metadata, not message content; they are not indexed or searchable by default.
Multi-row mutations are transactional; embedded forward-only migrations.

The SQL below is the target data-model sketch; v0.1.2 implements the subset enforced by
`server/src/store.rs`. In particular, the shipped `blob_grants` table stores only
`(blob_id, syna_id)` and inherits the blob row's single `expires_at`; it has no
`downloaded_at` or `confirmed_at` column, and no download-confirmation endpoint exists.
Where this sketch and the **Retention/TTL** table differ, the table describes v0.1.2.

```sql
PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON; PRAGMA busy_timeout=5000;

CREATE TABLE identities (
 id TEXT PRIMARY KEY, pubkey BLOB NOT NULL UNIQUE,
 profile BLOB,                           -- signed profile document; NULL when deleted
 display_name TEXT,                      -- signed name; metadata, NULL when deleted
 profile_version INTEGER NOT NULL DEFAULT 0,
 avatar_hash BLOB,                       -- mirror of the signed avatar hash
 status TEXT NOT NULL DEFAULT 'active',
 blob_quota_bytes INTEGER NOT NULL DEFAULT 1073741824,
 blob_used_bytes INTEGER NOT NULL DEFAULT 0,
 created_at INTEGER NOT NULL, last_seen_at INTEGER,
 banned_at INTEGER, ban_reason TEXT,
 CHECK(display_name IS NULL
       OR (length(display_name) BETWEEN 1 AND 50
           AND length(CAST(display_name AS BLOB)) BETWEEN 1 AND 200)),
 CHECK(avatar_hash IS NULL OR length(avatar_hash) = 32)
) STRICT;

-- ID and signing public key only. Retained for 180 days for audit and signed
-- group-history verification; blocks re-registration of the same Syna ID.
CREATE TABLE deleted_identities (
 syna_id TEXT PRIMARY KEY,
 signing_public BLOB NOT NULL,
 deleted_at INTEGER NOT NULL,
 purge_after INTEGER NOT NULL
) STRICT;

CREATE TABLE avatars (
 id TEXT PRIMARY KEY,                     -- server-issued; never client-chosen
 owner_identity_id TEXT REFERENCES identities(id) ON DELETE SET NULL,
 scope_type TEXT NOT NULL CHECK(scope_type IN ('identity','group','server')),
 scope_id TEXT NOT NULL,                  -- Syna ID, group ID, or server_id
                                           -- owner_identity_id is uploader/owner; NULL after
                                           -- tombstone purge for group/server scope
 content_type TEXT NOT NULL
   CHECK(content_type IN ('image/jpeg','image/png','image/webp')),
 size_bytes INTEGER NOT NULL CHECK(size_bytes BETWEEN 1 AND 2097152),
 width INTEGER NOT NULL CHECK(width BETWEEN 64 AND 4096),
 height INTEGER NOT NULL CHECK(height BETWEEN 64 AND 4096),
 sha256 BLOB NOT NULL CHECK(length(sha256) = 32),
 blob_path TEXT NOT NULL UNIQUE,          -- avatars/ path, not the E2EE blob store
 state TEXT NOT NULL DEFAULT 'active'
   CHECK(state IN ('active','retired','deleted')),
 created_at INTEGER NOT NULL, deleted_at INTEGER,
 -- retired: no current profile reference but fetchable for the cache grace period
 -- deleted: purged/erased and no longer served
 CHECK(width = height)
) STRICT;

CREATE TABLE devices (
 identity_id TEXT NOT NULL REFERENCES identities(id) ON DELETE CASCADE,
 device_id TEXT NOT NULL DEFAULT '0',     -- v1 single device; future devices get IDs
 pubkey BLOB NOT NULL,                    -- mirror of identity pubkey in v1
 label BLOB,
 created_at INTEGER NOT NULL, last_seen_at INTEGER,
 revoked_at INTEGER, session_generation INTEGER NOT NULL DEFAULT 0,
 PRIMARY KEY(identity_id, device_id)
) STRICT;

CREATE TABLE prekeys (
 identity_id TEXT NOT NULL,
 device_id TEXT NOT NULL,
 prekey_id INTEGER NOT NULL, kind TEXT NOT NULL, -- spk|opk|pqspk|pqopk
 pubkey BLOB NOT NULL, signature BLOB,
 created_at INTEGER NOT NULL, expires_at INTEGER, consumed_at INTEGER,
 PRIMARY KEY(identity_id, device_id, prekey_id),
 FOREIGN KEY(identity_id, device_id)
   REFERENCES devices(identity_id, device_id) ON DELETE CASCADE
) STRICT;

CREATE TABLE mailboxes (
 id TEXT PRIMARY KEY,
 identity_id TEXT NOT NULL REFERENCES identities(id) ON DELETE CASCADE,
 device_id TEXT NOT NULL,
 next_seq INTEGER NOT NULL DEFAULT 1, acked_seq INTEGER NOT NULL DEFAULT 0,
 quota_bytes INTEGER NOT NULL, used_bytes INTEGER NOT NULL DEFAULT 0,
 created_at INTEGER NOT NULL,
 UNIQUE(identity_id, device_id),
 FOREIGN KEY(identity_id, device_id)
   REFERENCES devices(identity_id, device_id) ON DELETE CASCADE
) STRICT;

CREATE TABLE setup_tokens (
 token_id TEXT PRIMARY KEY,
 hash BLOB NOT NULL, salt BLOB NOT NULL,
 expires_at INTEGER NOT NULL,
 attempts INTEGER NOT NULL DEFAULT 0,
 claimed_at INTEGER, created_at INTEGER NOT NULL
) STRICT;

-- One active UnifiedPush wake endpoint per identity and relay. The endpoint is
-- a capability URL and never appears in logs or API responses. `failure_count`
-- counts consecutive failed wake POSTs; a successful wake clears it and
-- `first_failure_at`. The row is retired after 10 consecutive failures or a
-- failure streak older than 7 days, and the client must register again.
CREATE TABLE push_endpoints (
 syna_id TEXT PRIMARY KEY,
 endpoint TEXT NOT NULL CHECK(length(endpoint) BETWEEN 1 AND 2048),
 instance TEXT CHECK(instance IS NULL OR length(instance) BETWEEN 1 AND 128),
 created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
 last_success_at INTEGER, last_failure_at INTEGER, first_failure_at INTEGER,
 failure_count INTEGER NOT NULL DEFAULT 0 CHECK(failure_count >= 0)
) STRICT;

CREATE TABLE envelopes (
 envelope_id TEXT PRIMARY KEY,            -- client-supplied 16-byte idempotency key
 mailbox_id TEXT NOT NULL REFERENCES mailboxes(id) ON DELETE CASCADE,
 seq INTEGER NOT NULL,
 sender_tag TEXT NOT NULL,               -- per-relay keyed tag; never the Syna ID (MET-03)
 group_id TEXT REFERENCES groups(id) ON DELETE SET NULL,
 group_epoch INTEGER,                     -- mirrored membership epoch, not protocol state
 group_mh BLOB,                          -- optional membership head supplied on send
 kind TEXT NOT NULL, ciphertext BLOB NOT NULL, size_bytes INTEGER NOT NULL,
 created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
 delivered_at INTEGER, acked_at INTEGER,
 state TEXT NOT NULL DEFAULT 'queued',
 UNIQUE(mailbox_id, seq)
) STRICT;

CREATE TABLE groups (
 id TEXT PRIMARY KEY,
 creator_id TEXT NOT NULL REFERENCES identities(id),
 name TEXT NOT NULL,                     -- mirror of signed profile name; metadata
 profile_version INTEGER NOT NULL DEFAULT 0,
 membership_epoch INTEGER NOT NULL DEFAULT 0,
 mh BLOB,                                -- last verified signed-event hash
 max_members INTEGER NOT NULL DEFAULT 100,
 state TEXT NOT NULL DEFAULT 'active',
 created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
 CHECK(length(name) BETWEEN 1 AND 64),
 CHECK(length(CAST(name AS BLOB)) BETWEEN 1 AND 256),
 CHECK(max_members BETWEEN 2 AND 100)
) STRICT;

-- Bounded signed membership-event history for the group sync cursor. The
-- groups row retains the newest event for older clients; this table is the
-- ordered log exposed by GET /v1/groups/{gid}/events/history.
CREATE TABLE group_event_log (
 group_id TEXT NOT NULL,
 event_seq INTEGER NOT NULL CHECK(event_seq > 0), -- per-group storage order only
 event BLOB NOT NULL,                    -- exact signed GroupEvent bytes
 event_actor TEXT NOT NULL,              -- lowercase hex Syna ID
 event_actor_public BLOB NOT NULL,       -- Ed25519 signing key used for the event
 created_at INTEGER NOT NULL,
 PRIMARY KEY(group_id, event_seq)
) STRICT;

CREATE TABLE group_profiles (
 group_id TEXT PRIMARY KEY REFERENCES groups(id) ON DELETE CASCADE,
 profile_cbor BLOB NOT NULL,             -- exact signed profile bytes
 name TEXT NOT NULL,
 avatar_id TEXT REFERENCES avatars(id) ON DELETE SET NULL,
 avatar_hash BLOB,
 profile_version INTEGER NOT NULL CHECK(profile_version >= 1),
 updated_by TEXT NOT NULL REFERENCES identities(id),
 signature BLOB NOT NULL,
 created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
 CHECK(length(name) BETWEEN 1 AND 64),
 CHECK(length(CAST(name AS BLOB)) BETWEEN 1 AND 256),
 CHECK(avatar_hash IS NULL OR length(avatar_hash) = 32),
 CHECK(length(profile_cbor) BETWEEN 1 AND 65536)
) STRICT;

CREATE TABLE server_profile (
 server_id TEXT PRIMARY KEY,
 profile_cbor BLOB NOT NULL,             -- exact signed ServerProfile bytes
 profile_version INTEGER NOT NULL CHECK(profile_version >= 1),
 name TEXT NOT NULL,
 description TEXT NOT NULL DEFAULT '',
 avatar_id TEXT REFERENCES avatars(id) ON DELETE SET NULL,
 avatar_hash BLOB,
 owner_id TEXT REFERENCES identities(id),
 admin_ids_json TEXT NOT NULL DEFAULT '[]', -- mirror of the signed admin list
 updated_by TEXT REFERENCES identities(id),
 signature BLOB NOT NULL,
 created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
 CHECK(length(name) BETWEEN 1 AND 10),
 CHECK(length(CAST(name AS BLOB)) <= 80),
 CHECK(length(CAST(description AS BLOB)) <= 256),
 CHECK(avatar_hash IS NULL OR length(avatar_hash) = 32),
 CHECK(length(profile_cbor) BETWEEN 1 AND 65536)
) STRICT;

CREATE TABLE server_badges (
 id TEXT PRIMARY KEY,
 server_id TEXT NOT NULL,                  -- may be a previous identity after rotation
 kind TEXT NOT NULL CHECK(kind IN ('gold','blue')),
 issuer_key_id TEXT NOT NULL,
 issuer_pubkey BLOB,
 attestation_cbor BLOB NOT NULL,         -- exact issuer-signed bytes, <=64 KiB
 attestation_sha256 BLOB NOT NULL UNIQUE CHECK(length(attestation_sha256) = 32),
 issued_at INTEGER, expires_at INTEGER,
 status TEXT NOT NULL DEFAULT 'unverified'
   CHECK(status IN ('unverified','valid','invalid','expired','revoked','removed')),
 installed_by TEXT, installed_at INTEGER NOT NULL,
 verified_at INTEGER, removed_by TEXT, removed_at INTEGER, notes TEXT,
 CHECK(length(attestation_cbor) BETWEEN 1 AND 65536)
) STRICT;

CREATE TABLE group_members (
 group_id TEXT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
 identity_id TEXT NOT NULL REFERENCES identities(id),
 role TEXT NOT NULL CHECK(role IN ('owner','admin','member')),
 status TEXT NOT NULL CHECK(status IN ('active','removed')),
 joined_at INTEGER, updated_at INTEGER NOT NULL,
 updated_by TEXT REFERENCES identities(id),
 PRIMARY KEY(group_id, identity_id)
) STRICT;

CREATE TABLE membership_events (
 id TEXT PRIMARY KEY,
 group_id TEXT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
 event_seq INTEGER NOT NULL,              -- server storage order only
 epoch INTEGER NOT NULL,                   -- signed protocol epoch
 actor_id TEXT NOT NULL REFERENCES identities(id),
 event_type TEXT NOT NULL
   CHECK(event_type IN ('create','add','remove','role','leave','rename','transfer_owner')),
 target_id TEXT REFERENCES identities(id),
 event_cbor BLOB NOT NULL,                -- exact signed event bytes, including signature
 event_hash BLOB NOT NULL,
 prev_hash BLOB,
 created_at INTEGER NOT NULL,
 UNIQUE(group_id, event_seq),
 UNIQUE(group_id, event_hash)
) STRICT;

CREATE TABLE invites (
 id TEXT PRIMARY KEY, code_hash BLOB NOT NULL, code_salt BLOB NOT NULL,
 inviter_id TEXT NOT NULL REFERENCES identities(id),
 role TEXT NOT NULL DEFAULT 'member' CHECK(role = 'member'),
 max_uses INTEGER NOT NULL DEFAULT 1 CHECK(max_uses = 1),
 uses INTEGER NOT NULL DEFAULT 0 CHECK(uses >= 0 AND uses <= max_uses),
 created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
 revoked_at INTEGER, bound_identity_id TEXT, bound_device_id TEXT,
 failed_attempts INTEGER NOT NULL DEFAULT 0, last_attempt_at INTEGER
) STRICT;

CREATE TABLE group_invites (
 invite_id TEXT PRIMARY KEY,
 group_id TEXT NOT NULL,
 code_salt BLOB NOT NULL, code_hash BLOB NOT NULL,
 created_by TEXT NOT NULL,
 created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
 max_uses INTEGER NOT NULL CHECK(max_uses BETWEEN 1 AND 100),
 uses INTEGER NOT NULL DEFAULT 0,
 revoked_at INTEGER
) STRICT;

CREATE TABLE group_join_requests (
 request_id TEXT PRIMARY KEY,
 group_id TEXT NOT NULL, syna_id TEXT NOT NULL, invite_id TEXT NOT NULL,
 created_at INTEGER NOT NULL,
 status TEXT NOT NULL CHECK(status IN ('pending','approved','rejected','expired')),
 decided_by TEXT, decided_at INTEGER
) STRICT;

-- One pending request per group and identity; decided rows leave the index.
CREATE UNIQUE INDEX group_join_requests_pending
 ON group_join_requests(group_id, syna_id) WHERE status = 'pending';

CREATE TABLE blobs (
 id TEXT PRIMARY KEY,                     -- server-issued, not client-chosen
 uploader_id TEXT NOT NULL REFERENCES identities(id),
 upload_token_hash BLOB NOT NULL,
 upload_token_expires_at INTEGER NOT NULL,
 size_bytes INTEGER NOT NULL, chunk_size INTEGER NOT NULL, chunk_count INTEGER NOT NULL,
 ciphertext_sha256 BLOB,                  -- optional whole-ciphertext hash
 state TEXT NOT NULL, created_at INTEGER NOT NULL,
 committed_at INTEGER, expires_at INTEGER NOT NULL
) STRICT;

CREATE TABLE blob_chunks (
 blob_id TEXT NOT NULL REFERENCES blobs(id) ON DELETE CASCADE,
 chunk_index INTEGER NOT NULL,
 chunk_sha256 BLOB NOT NULL,
 received_at INTEGER NOT NULL,
 size INTEGER NOT NULL,
 PRIMARY KEY(blob_id, chunk_index)
) STRICT;

CREATE TABLE blob_media (
 blob_id TEXT PRIMARY KEY REFERENCES blobs(id) ON DELETE CASCADE,
 kind TEXT NOT NULL CHECK(kind = 'voice'),
 declared_mime TEXT NOT NULL,             -- client-supplied metadata, not trusted
 duration_ms INTEGER NOT NULL,            -- client-supplied; bounded, not verified
 created_at INTEGER NOT NULL,
 CHECK(length(declared_mime) BETWEEN 1 AND 127),
 CHECK(duration_ms BETWEEN 1 AND 300000)
) STRICT;

CREATE TABLE blob_grants (
 blob_id TEXT NOT NULL REFERENCES blobs(id) ON DELETE CASCADE,
 mailbox_id TEXT NOT NULL REFERENCES mailboxes(id) ON DELETE CASCADE,
 granted_at INTEGER NOT NULL,
 expires_at INTEGER NOT NULL,
 downloaded_at INTEGER,
 confirmed_at INTEGER,
 PRIMARY KEY(blob_id, mailbox_id)
) STRICT;

CREATE TABLE admin_audit (
 id INTEGER PRIMARY KEY AUTOINCREMENT,
 actor_type TEXT NOT NULL, actor_id TEXT, action TEXT NOT NULL,
 target_type TEXT, target_id TEXT, request_id TEXT,
 source_ip_hash BLOB, details_json TEXT, created_at INTEGER NOT NULL
) STRICT;
```

`admin_audit` is the target admin API's table, not shipped in v1. When it is
implemented, `source_ip_hash` MUST be produced by
`server/src/redact.rs::ip_fingerprint`: a keyed hash under the per-boot log key,
truncated to 8 hex characters. It is for abuse correlation within one process
run only. Rows written by an older build that hashed the address with the
stable server seed or stored a full 32-byte digest are left untouched; they
cannot be re-linked to current fingerprints and MUST NOT be treated as a
continuing identity trail (migration note, 2026-12-10).

CREATE TABLE reports (
 id TEXT PRIMARY KEY,
 reporter_id TEXT NOT NULL REFERENCES identities(id),
 reported_id TEXT NOT NULL REFERENCES identities(id),
 reported_avatar_id TEXT REFERENCES avatars(id) ON DELETE SET NULL,
 category TEXT NOT NULL, evidence_blob_id TEXT REFERENCES blobs(id),
 note_ciphertext BLOB, state TEXT NOT NULL,
 created_at INTEGER NOT NULL, resolved_at INTEGER,
 resolved_by TEXT, resolution_note TEXT
) STRICT;
```

Auxiliary tables: `sessions(id, identity_id, device_id, token_hash, session_generation,
expires_at, revoked_at)`; `admin_keys(identity_id, pubkey, role, added_by, revoked_at)`;
`idempotency(identity_id, device_id, key, request_hash, response_code, response_blob,
expires_at, PK(identity_id,device_id,key))`; `nonces(scope, hash, subject_id, purpose,
expires_at, used_at, PK(scope,hash))`; and `server_meta(key, value, updated_at)`. A
`setup_tokens` row is the only active setup token when `claimed_at IS NULL`; the transaction
enforces at most one. `server_profile` has exactly one row for the `server_id`;
`group_profiles` has at most one current row per group and is separate from the membership
event log; `avatars` rows are server-issued metadata images referenced by signed profiles;
`server_badges` keeps exact attestation bytes and never substitutes for client-side
verification; after identity rotation, old rows may remain under the previous `server_id`
for audit but are not served for the current profile. Avatar images live under `avatars/`,
not `blobs/`, and are never referenced by `blob_grants`.

**Indexes.** `UNIQUE(mailbox_id, seq)` and `UNIQUE(group_id, event_seq)` are mandatory and
serve the fetch/sync cursors; do not drop them. Additional indexes: expiry
`envelopes(expires_at)`/`blobs(state, expires_at)` and
`group_messages(created_at)` for bounded retention sweeps; member views
`devices(identity_id, revoked_at)`, `group_members(group_id, status)` and
`(identity_id, status)`; blob grants `(mailbox_id, expires_at)`; avatar scope/GC
`avatars(scope_type, scope_id, state)` and `avatars(owner_identity_id, state)`;
`server_badges(server_id, status)`; `reports(reported_avatar_id)`; setup-token expiry; plus
invite, session, and audit-time indexes. Audit is append-only relative to the application;
triggers reject UPDATE/DELETE, but this is not tamper-evident against root.

**Retention/TTL.**

| Data | Default |
|---|---|
| Queued/delivered envelope | 30 days (config 7/30/90) |
| Acked envelope | row deleted by ACK; SQLite pages/WAL are not securely zeroed |
| Group log ciphertext | 180 days by default (`SYNA_GROUP_LOG_RETENTION_DAYS`; `0` disables); bounded 256-row sweeps; clients keep local history |
| Group event history | latest 1,000 signed events and at most 30 days per group; oldest pruned on append; current signed state always retained; deleted with the group |
| Pending blob | 24 h |
| Committed blob | 7 days from reservation (`BLOB_TTL_MS`); sweep deletes row, grants, and files |
| Blob grant | inherits the blob `expires_at`; no per-grant `downloaded_at` in v0.1.2 |
| Setup token | 15 min; row purged 24 h after claim/expiry |
| One-time prekey (server pool) | 90 days unused; claimed keys are deleted immediately; at most 200 per device |
| PQ one-time prekey (v2 server pool) | 90 days unused; claimed keys are deleted immediately; at most 200 per device; claimed ids cannot be re-uploaded |
| Signed prekey (server mirror) | Current key only; rotation reported after 7 days, expiry accepted within 5-minute skew, claimed validity capped at 90 days |
| PQ signed prekey (v2 server mirror) | Current PQSPK only; same 7-day rotation signal and 5-minute skew; removed with the identity |
| Invite | 7-day TTL; bounded background pruning 30 days after expiry/revocation |
| Group invite | 7-day default TTL (1..30); uses 1..100; pending requests expire with their link; rows pruned 30 days after expiry/revocation |
| Group join request | pending expires with its link; decided rows pruned 30 days after decision time in bounded batches |
| Session | 24 h; purge 7 days after revoke |
| Auth/admin nonce | 15 min; admin replay cache 10 min |
| Idempotency | 24 h; send dedupe 7 days; admin 7 days |
| Deleted identity tombstone | ID/pubkey only; purge review after 180 days |
| Avatar | active while referenced; pending uploads pruned after 1 h; replaced avatar row/file removed after commit |
| Server/group profile | current signed row; no history beyond audit metadata (180 days) |
| Badge attestation | until replaced/expired; retain exact bytes 180 days after removal for audit |
| Voice blob media metadata | with the blob row; purged with the committed/pending blob |
| Audit log (owner actions) | newest 10,000 rows **and** 30–90 days (`SYNA_AUDIT_RETENTION_DAYS`, default 90; clamped) |
| Admin audit / report | 180 days |
| Logs | 14 days (application); access logs opt-in and ≤24 h; may hold redacted per-boot labels only |

Deletion in every row above is logical deletion: SQLite `DELETE` removes the row from the
live database, but freed pages, the WAL, filesystem snapshots, and backups are not
securely overwritten. File removal is `unlink`, not media sanitization. The relay therefore
does not claim cryptographic erasure, zeroization of historical pages, or deletion from an
operator's backups. A bounded orphan sweep removes only old (>= 24 h) blob/avatar files
with no live database row; it deliberately leaves fresh files alone so an upload in
progress is not collected.

**Idempotency.** Mutations carry `Idempotency-Key`; store request hash + response for 24 h
(send dedupe 7 days, admin 7 days). Same key with a different body returns
`409 idempotency_conflict`; the same key and body returns the stored response.
`envelope_id` is a client-supplied 1..64 lowercase hex key, scoped to
`(mailbox_id, sender_tag, envelope_id)`: a retry from the same sender with
identical bytes returns the original acceptance (mailbox `seq`), while the same id from a
different sender is an independent message and both are delivered. The same sender reusing
an id with different bytes returns `409 envelope_id_conflict`. The stored id counts toward
the mailbox byte quota. Group retry ids are scoped to `(group_id, sender_tag,
client_message_id)`, so one member cannot consume or suppress another member's retry key.
`sender_tag` is the per-relay keyed tag described in §2; the raw sender is never the
idempotency key.
Acks are idempotent by `up_to_seq`; chunk uploads by `X-Syna-Chunk-SHA256`; blob
completion by `blob_id` and total hash.

## 6. Message lifecycle

**Send.** The client chooses recipients from its verified group event log, then encrypts per
recipient device: one envelope for 1:1, one per active group member via pairwise sessions.
`POST /v1/envelopes` accepts ≤100 envelopes with `envelope_id`, `mailbox_id`, `kind`,
ciphertext, TTL, optional `blob_ids`, and, for group sends, `gid`, `ge` (the signed
membership epoch), and optional `mh`. `envelope_id` is the server-visible idempotency key;
the client `mid` stays inside the E2EE envelope for replay detection. The server validates the bearer token/device, ban,
size, mailbox, rate, quota, blob ownership, and for group sends checks `gid`/`ge`/`mh`
against its mirror. A stale epoch returns `409 membership_changed`; the client re-verifies
the event log and re-encrypts. A committed blob must belong to the uploader, and a grant for
each recipient mailbox is created in the same transaction as the envelope. Group fan-out
returns per-recipient status: an unreachable, banned, removed, or over-quota mailbox does not
block other members; the sender UI shows partial delivery and a later batch can retry failed
recipients (same envelope IDs dedupe). Banned/removed members are filtered and returned
`skipped`. One `BEGIN IMMEDIATE` transaction allocates per-mailbox `seq`, inserts accepted
envelopes, updates usage, inserts blob grants, and updates blob quota accounting.

**Disappearing messages.** TTL and burn are client-enforced features, not DRM or server-side
deletion. The disappearing descriptor (mode, timer, message expiry, receipt policy) lives
inside the E2EE payload; the server sees only the requested envelope TTL and normal envelope
metadata. The sender maps the visible mode to a queue TTL so an offline recipient can still
fetch the ciphertext:

| Mode | Client lifetime | Requested server queue TTL |
|---|---|---|
| Ordinary | none | 30 days default (config 7/30/90) |
| Per-chat TTL | 1 h / 1 d / 7 d from send | `min(TTL + 24 h, configured max)`, never below 24 h |
| Burn after reading | 8 s / 30 s / 2 min from recipient open | configured max (30 d default); the burn clock starts only on open |
| Burn fallback | sender fallback if no receipt (proposed 7 days) | configured max; fallback is client-side; duration is open |

The server validates the requested TTL against the configured range and purges queued
ciphertext at `expires_at`; it does not parse the disappearing descriptor, start or stop a
timer, recall delivered copies, or claim that a message was deleted on recipient devices. A
recipient client discards a fetched message whose in-payload expiry has passed; queue
retention does not extend the displayed lifetime. A
burn receipt is an ordinary E2EE envelope with the normal queue, ack, and rate-limit path;
the server sees only its timing and size. Burn forces the minimal receipt for its own
message even when ordinary read receipts are off; it does not enable typing or ordinary
receipts. The recipient's client must be willing to send that receipt; if receipts are
disabled entirely, the sender must not offer burn. TTL does not require receipts. Group burn
is per member: each member's open produces a receipt, and the sender deletes its local copy
after all required receipts or the fallback. Server queue retention can outlive the client's
displayed expiry until GC; backups taken before deletion can restore it. None of this is a
server-side content-deletion guarantee.

**Voice.** Voice is a normal encrypted attachment with a server-visible declared media
profile. `POST /v1/blobs` may include `media: {kind: "voice", mime, duration_ms}`. The server
accepts only an allowlisted audio MIME (`audio/ogg`, `audio/mp4`, or `audio/webm` in v1;
codec parameters and final allowlist are protocol-owned), at most 10 MiB, and a
`duration_ms` in 1..300000. It stores these fields in `blob_media` and creates the normal
grant at envelope send. It does not decode, transcode, inspect, or waveform-analyze the
ciphertext, and it cannot verify the declared duration or MIME; both are client-supplied
metadata used only for bounds and abuse controls. The recipient re-validates the decrypted
audio, actual duration, and size in the client. Voice blobs use the same chunk, hash, quota,
grant, and TTL rules as other attachments and are not special-cased in the envelope or
download path. The privacy panel must state that the server sees that a blob is a voice
message plus its declared MIME and duration, not the audio content.

**Queue/deliver.** Per-device queue. The M1 relay's actual WebSocket payloads are
`{"type":"envelope","seq":N}`, `{"type":"group","group_id":"<32hex>","seq":N}`,
`{"type":"resync"}` after a lag, and `{"type":"unauthenticated"}` immediately before a
token/ban revalidation close; group and mailbox cursors are never mixed. WebSocket events are only
`envelope.available {mailbox_id, seq_range}`, `group.event {gid, event_seq}`, and
`server.notice {code, message}`; they never carry ciphertext, avatar bytes, or profile
documents. Profile changes are fetched over REST on reconnect and when Server Home/Chat Info
opens; `server.notice {code: "server_profile_changed"}` is an optional hint. Reconnect/resume
therefore equals an initial REST fetch, and notifications coalesce.
`GET /v1/mailboxes/{id}/envelopes?after_seq=&limit=50` checks ownership, marks delivered, and caps
at 50 envelopes or 4 MiB per response.

**Push wake (UnifiedPush).** Android may register a UnifiedPush endpoint so a relay can
wake a sleeping app without Google/Firebase. The client sends
`PUT /v1/push {"endpoint": url, "instance": label?}` with its bearer token; the entry is
replaced per identity, so a relay stores at most one active endpoint per identity.
`DELETE /v1/push` removes it. The endpoint is a capability URL: it is never logged in
full, never included in logs, and never returned by any API (there is no `GET /v1/push`).
Deleting or banning an identity removes its endpoint row in the same transaction.
PUT and DELETE share a per-identity registration bucket: a burst of 10 changes and a
sustained 30 per 10 minutes. Exceeding either limit returns `429 rate_limited`.

Registration validates the URL before storage: HTTPS only, at most 2048 bytes, no
userinfo, no fragment, a public host, and no localhost/private/link-local IP literal,
`.local`-style name, or obvious metadata service (`metadata.google.internal`,
`metadata.goog`, `instance-data`, `169.254.169.254`, `[::1]`, and equivalents). IPv4
special-use ranges and IPv6 unique-local/link-local/documentation/6to4/Teredo ranges
are rejected. A hostname cannot be fully checked without resolving it, so DNS
rebinding to a private address remains possible; a deployment that needs that
guarantee must add resolution-time address checks or an egress firewall. Relays should
not be run on networks where an authenticated user can reach sensitive internal
HTTPS services.

Registration and replacement run in an immediate database transaction that rechecks
the identity exists, is not banned, and is not deleted before writing the row. A
request authenticated just before a concurrent ban or deletion therefore cannot
recreate an endpoint after that ban or deletion commits. A banned identity gets
`403 banned`; an identity that is gone (deleted or unknown) gets `401`. The endpoint
URL is still never returned, even in an error.

A new envelope in a mailbox, a new group message, a group join request/decision, or a
signed group membership change triggers a best-effort wake. The POST body is exactly
`{"wake":true}` and contains no server, mailbox, group, sender, message, or timing
identifiers; a `ttl` header of 300 seconds accompanies it. It never contains message
text, ciphertext, sender/group names, or attachment metadata. Sending uses an async
client with a 3-second total timeout (2-second connect), no redirects, and
`https_only`. Each identity is coalesced to at most one wake per 5 seconds, rate-limited
to a 6-request burst and 6 per minute, and has at most one in-flight wake; at most 32
outbound wakes run relay-wide. Failures increment the endpoint's consecutive-failure
counter and update `last_failure_at`, but never fail or delay the original envelope or
group append. A success clears the counter. After 10 consecutive failures, or when the
current failure streak began more than 7 days ago, the relay deletes the endpoint row
and requires a fresh registration; a single transient failure does not retire it.
Retired or unregistered endpoints receive no further wakes. `failure_count`,
`first_failure_at`, `last_failure_at`, and `last_success_at` are diagnostic fields only:
they are never returned by an API and never include the endpoint URL. Wake payloads
are hints only: the app still fetches and decrypts over its authenticated
WebSocket/REST path, so a push cannot duplicate or replace a notification.

**Push metadata and endpoint rotation (MET-06).** The wake request is fixed:
`PUSH_WAKE_BODY` is the 13-byte constant `{"wake":true}`, with a fixed
`content-type` and `ttl: 300` and *no other headers*. A unit test builds the
request and asserts the header set, body length, and absence of identity,
server, mailbox, group, or message values. The distributor therefore learns the
device endpoint (the capability URL), wake timing and frequency, and the
source IP of the relay's outbound POST — and nothing about who or what triggered
the wake. That residual is documented in
[threat-model.md](threat-model.md) §11 and [adr/0004](adr/0004-push-foreground-service.md);
the app still uses the foreground-service WebSocket path when UnifiedPush is
absent or disabled, so disabling pushes changes the delivery mechanism, not the
ability to receive messages.

Endpoint rotation: the client registers a **new** endpoint whenever the
distributor issues one (reinstall, provider update, distributor re-registration)
and replaces the old row in one transaction; the relay retires an endpoint after
10 consecutive failures or a 7-day failure streak. Operators and client
implementers SHOULD also force re-registration at least every 30 days. The
`DELETE /v1/push` route is the server-side disable path and is idempotent.

**Push disable switch (client).** Settings → Notifications → **Push wakeups**
turns the relay endpoint off: `SynaRepository.updateSettings` detects the
transition, calls `DELETE /v1/push` for the active session, clears the
registration memo, and leaves the foreground service as the delivery path.
Turning it back on registers again immediately. `PushDeliveryPolicy` holds the
pure decisions and `PushDeliveryPolicyTest` covers the transitions, including
"disable even when no endpoint is cached locally" (the relay may hold one from
an earlier launch).

The wake POST is deliberately unencrypted because it carries no message content. This
works with distributors that accept plain wake bodies, such as ntfy with anonymous write
access to its `up*` topics. A distributor that requires RFC8291 Web Push encryption would
need the connector's per-instance `pubKeySet` (P-256 public key and 16-byte auth secret)
stored on the relay and a Web Push encryption implementation; Syna's current registration
contract sends only the endpoint URL, so it does not claim interoperability with
encrypted-payload-only distributors. Distributor apps are user-installed; UnifiedPush is
not available on every Android device and Syna bundles no Google Play Services or Firebase
component. Endpoint rows live in SQLite and therefore in server backups; treat the
database and its backups as capability material and protect them accordingly.

Client contract: a client should call `DELETE /v1/push` when signing out, switching
accounts, or clearing local state, and register again whenever UnifiedPush issues a new
endpoint or the old one stops waking. The wake body is opaque and must not be used to
route, render, or fetch a specific mailbox or group; it only signals that the client
should connect and fetch through its authenticated channels.

**Ack/delete.** `POST /v1/mailboxes/{id}/acks {"up_to_seq":44}` deletes queued envelope
rows up to the inclusive sequence. This is logical deletion: SQLite freelist pages, the
WAL, filesystem snapshots, and backups are not securely zeroed, so the relay does not
claim cryptographic erasure. Acks do **not** delete blob grants. Acks are
monotonic/idempotent; the client must only ack durably stored contiguous data. The
shipped M1 API has no `/v1/envelopes/{id}/status` endpoint; clients use fetch/ack cursors.

**Offline/order.** TTL-bounded accumulation; reconnect uses the `acked_seq` cursor; retries
use exponential backoff + jitter, honor `Retry-After`, and reuse idempotency keys. Pull is
authoritative. Ordering is per mailbox by server `seq`; cross-sender order is undefined;
group order uses in-ciphertext IDs, not clocks. If a device is removed, its queued ciphertext
is deleted after the ban/revocation policy in §9.

**Fan-out.** Before a group send the client fetches `/v1/groups/{gid}/events` after its
cursor, verifies the signed chain, and selects recipients from that verified log rather than
from a server roster. A stale `membership_epoch` returns `409 membership_changed` with the
current mirror; the client re-verifies and re-encrypts. This closes the removal race at one
encryption pass for ≤100 members.

**Attachments.** `POST /v1/blobs/reserve` reserves an upload and returns a
server-issued `blob_id` and scoped upload token; clients cannot choose or reuse
IDs. A resumable client sends
`{ciphertext_size, chunk_size, chunk_count}`; `chunk_size` is exactly 262144
plaintext bytes, `chunk_count` is `1..=400`, and the ciphertext total must fit
the chunk count (each full chunk adds a 16-byte tag). It may also send
`ciphertext_hash`, the lowercase-hex SHA-256 of the whole ciphertext; the hash
is optional for compatibility, is verified at completion, and is persisted. A
legacy client sends only `{ciphertext_size}` and is limited to 16 MiB; larger
attachments must reserve chunk metadata and use chunked upload. The response is
`{blob_id, upload_token, expires_at}`. A voice upload additionally carries the
declared `media` profile from the voice paragraph; ordinary files do not carry a
server-visible MIME type or filename. The upload token is presented as
`Authorization: Blob <upload_token>` and/or `X-Syna-Upload-Token: <token>` on
the legacy PUT, chunk PUT, status, and complete calls; both headers must match
when both are sent. The token never authorizes download and stops authorizing
chunk writes at completion (status and complete remain idempotent). Status and
complete also accept the owner's bearer token. v1 uses 256 KiB plaintext
chunks, at most 400 chunks, and at most
100 MiB per file. Reservation, legacy PUT, chunk PUT, and complete share a
per-identity upload rate bucket (512-token burst, 600 tokens/minute; chunk PUTs
cost 0.25 and the other calls cost one) and bounded upload concurrency (two
disk-writing uploads per identity, eight relay-wide); excess requests return
`429 rate_limited` or `429 busy` before large body work.
`PUT /v1/blobs/{id}/chunks/{i}` carries raw ciphertext and a
required lowercase-hex `X-Syna-Chunk-SHA256` of the body. Every non-final chunk
is exactly 262160 ciphertext bytes; the final chunk is the remainder of
`ciphertext_size`. The same index and hash is idempotent after re-reading and
repairing the stored file, different bytes at an index return
`409 chunk_conflict`, an index at or above `chunk_count` returns
`400 invalid_chunk_index`, bodies over 262160 bytes return `413`, and chunks are
rejected after completion with `409 blob_already_committed`. Rows in
`blob_chunks(blob_id, chunk_index, chunk_sha256, size, received_at)` record
resume state. `GET /v1/blobs/{id}/status` returns
`{ciphertext_size, chunk_count, chunk_size, received_chunks, complete, state,
expires_at}`, where `received_chunks` is a sorted index list. `POST
/v1/blobs/{id}/complete` takes no body (an optional
`X-Syna-Ciphertext-SHA256` header may supply the whole hash), verifies every
index and size, re-hashes each chunk file against its recorded digest, streams
the chunks into a temporary file while checking the whole hash when known,
atomically renames the final `<blob_id>`, and marks the blob committed; success
and repeated completion are `204`. A missing or same-size mutated chunk file is
removed with its row and returns `409 chunk_data_mismatch` or `409
missing_chunks`; a whole-hash mismatch returns `409 ciphertext_hash_mismatch`.
The legacy `PUT /v1/blobs/{id}` streams the body to a temporary file (no 100 MiB
in-memory buffer), enforces the 16 MiB legacy cap with `413
chunked_upload_required`, and still completes in one request while no chunk has
been stored; mixing modes returns `409 chunked_upload_in_progress`.
`DELETE /v1/blobs/{id}` takes the same upload-token headers (or the owner's
bearer token) and cancels an unfinished reservation, deleting its chunk rows,
files, and quota charge immediately instead of waiting for the seven-day TTL.
An upload token can only cancel before completion (`409 blob_already_committed`
after it), and a blob with any recipient grant is never deleted (`409
blob_granted`); the owner bearer token may delete only an ungranted committed
blob. A repeated or expired cancel is `204` after valid syntax, so clients can
retry safely. The per-identity quota counts reserved and committed blobs the
identity owns; a successful cancel releases that count immediately.
Grants are created only when the envelope is accepted, never at upload or
download time. `GET /v1/blobs/{id}` requires a
grant for the authenticated mailbox (otherwise `403` for an authenticated
non-grantee, or `404 not_found` for a missing/reserved/expired blob), streams
from the stored file, and never uses user filenames. Without `Range` it returns
`200` with the full ciphertext. `Range: bytes=N-`, `bytes=N-M`, and `bytes=-N`
return `206`, `Content-Range: bytes <start>-<end>/<size>`, and a span-sized
`Content-Length`; unsatisfiable or malformed ranges return `416` with
`Content-Range: bytes */<size>` and JSON `{"code":"invalid_range"}`. A `200`
answer to a ranged request means the relay ignored `Range` and the client must
restart from zero. Grants survive envelope ACK and expire with the blob's
`expires_at`, which is fixed at reservation (7 days). v0.1.2 does not record a
per-recipient download timestamp, so it cannot shorten or extend a grant after a
confirmed full download; the scheduled expiry sweep deletes the blob, its
grants, and its files together. A blob ID alone is not a download capability.
The server cannot scan ciphertext; it enforces size/hash/quota/rate and the
declared voice bounds only. It never sees file
names or file keys and sees no MIME type for ordinary attachments; the declared
voice MIME/duration is the documented metadata exception, is not trusted for
security, and is visible to the server operator. The detailed wire contract and
error codes are in `server/BLOBS.md`.

**Account lifecycle.** `POST /v1/groups/{gid}/leave` submits a signed `leave` event with
`actor == target`; the server verifies and mirrors it, marks the member removed, and advances
`membership_epoch` to the signed event epoch. The last owner cannot leave without
`transfer_owner`. `DELETE /v1/identity` requires a fresh identity signature (not only a
bearer token) and explicit confirmation; it is rejected with `409 groups_pending` while the
identity is an active group member, or `409 owner_transfer_required` while it is the server
owner. A server-owner transfer moves only the relay role: after it the old owner is a member
but is still refused with `409 groups_pending` while it owns or joins a group, because group
ownership still requires the separate group transfer flow. The deletion body may include an
optional lowercase-hex `syna_id`. Because a successful
deletion revokes the bearer token, a client that lost the `204` may retry with a fresh nonce
and `syna_id` but no bearer token; the server verifies the same signed transcript against the
retained tombstone signing key and returns `204` without further mutation. Missing or invalid
signatures and unknown IDs return the original authentication `401`; stale timestamps and
replayed nonces are also rejected with `401` after signature verification. Deletion
soft-deletes the identity into a tombstone that keeps only the Syna ID, the 32-byte Ed25519
signing public key, `deleted_at`, and `purge_after = deleted_at + 180 days`:
profile, display name, and identity-scope avatars are erased immediately, sessions and
devices are revoked, and mailboxes, queued ciphertext, prekeys, and pending uploads are
deleted; blob grants held by that identity are revoked. Any later owner setup or invite
redemption presenting the same Syna ID is rejected with `409 identity_deleted`, even if the
caller still has the old signed bundle, and the tombstone is not removed. A member's signed
leave event is mirrored with the actor's signing public key so remaining members can verify
it after the bundle is gone. Group/server avatars the identity uploaded remain bound to the
group/server scope and stay referenced by the signed profile until an owner/admin replaces
them; their uploader reference is cleared when the tombstone is purged.
Committed blobs uploaded by it expire at the reservation TTL; grants held by other
recipients remain valid only until that same blob expiry, because v0.1.2 has no separate
per-grant or downloaded-at expiry. The tombstone keeps the Syna ID and public key for audit and signed
group history, is retained while referenced, and gets a purge review after 180 days. The UI
must say this is permanent, that contacts see an unavailable/new identity, and that group
history is not recalled.

**Bearer-only destructive group actions.** Identity deletion requires a signed deletion
transcript, but `DELETE /v1/groups/{gid}/messages` (log purge) and
`DELETE /v1/groups/{gid}` (solo-owner delete) are authenticated by the ordinary 24-hour
bearer token only in v0.1.2. A stolen token could therefore purge a group log before it
expires. Both endpoints charge the shared send bucket, recheck the caller's live owner role
inside the same immediate SQLite transaction as the delete, and write an audit row; the
solo-owner delete additionally requires that the caller is the only member. Adding a signed
action or recent-reauthentication proof is deferred because the shipped Android client does
not send one for these calls. This is a documented residual, not a claim of two-factor
confirmation. Group update, leave, invite revoke/decision, and avatar upload also recheck
the manager role inside their mutation transaction.

**Limits/backpressure.**

| Resource | Limit | Exceed |
|---|---|---|
| Envelope (v1) | 1 MiB body (+16 KiB header) | `413` |
| Envelope (v2) | 1 MiB body bucket + 2 KiB wrapper allowance | `413 envelope_too_large` |
| Envelope id | 1..64 lowercase hex; bytes count toward mailbox quota | `400 invalid_envelope_id` |
| Batch | 100 envelopes | `413 too_large` |
| Fetch | 50 envelopes / 4 MiB per response | Paginate with `after_seq` |
| Attachment | 100 MiB default, 1 GiB cap | `413` |
| Voice attachment | 10 MiB; declared duration 1-300000 ms; audio MIME allowlist | `413 too_large` / `422 invalid_media` |
| Avatar | 2 MiB; square 64-4096 px; JPEG/PNG/WebP only | `413` / `415 avatar_type_unsupported` / `422 avatar_dimensions` |
| Avatar uploads | 4 uncommitted per identity/group/server, 1 h pending TTL; shared write bucket 200 burst / 300 min | `429 rate_limited`; older pending rows are pruned |
| Server profile | name 10 scalar values; description 0-256 bytes | `422 invalid_profile` |
| Group profile | name 64 scalar values / 256 bytes | `422 invalid_profile` |
| Blob chunk | 256 KiB per chunk, 400 chunks | `413 too_large` |
| Legacy blob PUT | 16 MiB; larger requires chunked upload | `413 chunked_upload_required` |
| Blob upload | 512-token burst, 600 tokens/min (chunk PUT 0.25); 2 concurrent per identity, 8 relay-wide | `429 rate_limited` / `429 busy` |
| Blob quota | 1 GiB per identity (reserve + complete); each reservation charges at least 4 KiB | `507 quota_exceeded` |
| Live blob reservations | 1,024 unfinished per identity | `409 blob_reservation_quota` |
| Aggregate identity storage | 4 GiB default across envelopes, group logs, blobs, avatars, KeyPackages | `507 storage_quota_exceeded` |
| Free disk watermark | 1 GiB default; durable writes refused below it | `507 relay_storage_full` |
| Group | 256 members in core; clients target 100; server config may be lower | `409 group_full` |
| Groups owned per identity | 100 live groups; delete/leave/transfer frees a slot | `409 group_quota` |
| Group log | 10,000 rows / 256 MiB per group; 5,000 rows / 128 MiB per sender; owner `DELETE /v1/groups/{gid}/messages` recovers | `409 group_log_full` / `409 group_sender_quota` |
| Authenticated writes | prekey PUT, avatar writes, group state updates share the per-identity send bucket (200 burst / 300 per min) | `429 rate_limited` |
| Send rate | 200 burst / 300 per min per identity (covers a 100-member fan-out) | `429 rate_limited` + `Retry-After` |
| Authenticated reads | 60 burst / 120 per min per identity for envelope/group/event pages | `429 rate_limited` + `Retry-After` |
| Setup | 10/min global and 30/min per source IP; malformed/oversized codes never lock claiming | `429 rate_limited` + `Retry-After` |
| Invite redemption | 30/min global, 120/min per source IP, plus per-invite bucket | `429 rate_limited` + `Retry-After` |
| Authentication | 300 burst / 600 per min relay-wide, 60 burst / 120 per min per source IP, plus per-identity bucket | `429 rate_limited` + `Retry-After` |
| Message fetch page | 50 envelopes or 100 group rows, additionally capped at 4 MiB ciphertext | Paginate with `after_seq` |
| WebSocket | 1,024 relay-wide, 4 per identity; token/ban revalidated every 30 s | `503 websocket_full` / transport close |
| Connections/device | 4 | Oldest closed (transport close) |
| Queue per identity (aggregate) | 10,000 envelopes / 1 GiB | `507 queue_full` |
| Queue per mailbox/device | 5,000 envelopes / 512 MiB | `507 mailbox_full` |
| WS outbound | 256 notifications / 1 MiB | Coalesce, then transport close |

Queue caps are enforced twice: the per-identity aggregate is authoritative across all of an
identity's mailboxes, and each mailbox/device also has a smaller cap so one device cannot
starve the others. Both are configurable, but the mailbox cap must not exceed the identity
cap. Backpressure: bounded per-connection queue, global write semaphore, SQLite single-writer
serialization, disk watermark (reject uploads >90%), connection cap. Overload prefers HTTP
`503` + `Retry-After` over unbounded memory; WebSocket close codes are transport-only.
Header/body/idle timeouts handle slowloris.

## 7. Groups

Groups are metadata plus pairwise fan-out. There is no group key. The server stores a
routing/sync mirror of signed membership events (`groups`, `group_members`,
`group_event_log`) plus the current signed `group_profiles` row so it can fan out,
support offline clients, and show admin metadata.
Clients remain the verification authority: they verify signatures, role authorization,
`epoch`, `prev_hash`, and `mh`. A malicious server can withhold or partition events, but it
cannot forge them.

**Creation.** `POST /v1/groups` contains the signed `create` event and the creator-signed
group profile at version 1. The server verifies identities, signatures, and that the create
event's group name matches the profile name, rejects a duplicate create for the same group ID
with `409 conflict`, makes the creator owner, adds the initial members as active (v1 direct
add), stores the exact signed event and profile bytes plus hashes, and sets
`membership_epoch = 0`,
`mh = event_hash`, `event_seq = 1`. `epoch` starts at 0 with the create event. Core
enforces a hard cap of 256 members; clients should target 100 and server configuration may
set a lower cap. One identity may own at most
100 live groups; creating another is rejected with `409 group_quota` before any group or
membership row is written. Only current owner rows in `group_members` count, so deleting a
group or transferring/leaving ownership frees a slot.

**Membership.** v1 uses direct add by an owner/admin. The signed `add` event is submitted to
`POST /v1/groups/{gid}/events`; the server validates the actor's role against the mirror,
updates `group_members`, stores the event, and the adding client fans the event log out to
the new member over 1:1. The new member syncs with
`GET /v1/groups/{gid}/events?after_event_seq=` and verifies the chain from `create`. There is
no signed `invite` or `join` membership state. The M1 relay does keep a separate
server-side invite link and pending join-request queue (see **Group invites and
the join queue** above); approval only records the owner's decision, and the
signed `add` event remains the only membership transition. New members do not
automatically receive past messages.

**Group mirror membership.** A group create or update may add an identity to the relay's
`group_members` routing mirror only when that Syna ID is currently registered on the same
relay. A new unregistered ID is rejected with `400 unknown_group_member`; the signed state
is not stored. Existing mirror rows are not revalidated on upgrade, so a group created by an
older relay keeps working even if one historical member has since been deleted or was never
registered. The mirror is also capped at 256 members, matching the core limit, to bound
fan-out and per-recipient wake work. All current members are expected to be relay
identities: a group message is appended once to this relay's log, so a member who cannot
authenticate here cannot fetch it.

**Ownership transfer consent and relay-owner recovery.** A group ownership transfer is
refused with `409 transfer_consent_required` unless the named target first authenticated
to `POST /v1/groups/{gid}/ownership/accept`; consent is scoped to the group/member, valid
for 24 hours, and consumed by the accepted transfer. This prevents an owner from forcing
ownership on an unwilling member. A relay owner cannot ban an identity that owns a group
with other members, because that would leave the group without an owner. The relay owner
can instead call `POST /v1/groups/{gid}/archive` (server-owner bearer token). Archiving
removes group ciphertext, invites, pending join requests, and group avatars, makes the
group invisible and unwritable to members, and preserves the signed state/member rows as
recovery evidence. A self-created solo group is not a ban shield: only groups with more
than one member block a ban.

**Event history.** `GET /v1/groups/{gid}/events` returns the latest signed state/event
(the same `state`, `event`, `event_actor`, `event_actor_public`, and `updated_at` fields as
`GET /v1/groups/{gid}`) plus a page of the signed event log. `GET
/v1/groups/{gid}/events/history` returns only the history page. Both accept
`after_event_seq` (exclusive cursor, default `0`) and `limit` (default `50`, clamped to
`1..=100`) and require a current group member; removed members and outsiders receive `403
forbidden`, and an unknown group returns `404 not_found`. A non-member can fetch only their
own Welcome through `GET /v1/groups/{gid}/messages`; event history is never exposed outside
the current membership. The history response is:

```json
{
  "events": [
    {
      "event_seq": 1,
      "event": "<base64url exact signed GroupEvent bytes>",
      "event_actor": "<lowercase hex Syna ID>",
      "event_actor_public": "<base64url Ed25519 signing key>",
      "created_at": 1700000000000
    }
  ],
  "latest_event_seq": 1
}
```

`event_seq` is per-group storage order only. It is not the protocol epoch and is not covered
by signatures; clients still verify `prev_hash`, epoch, revision, role, and the event
signature against `event_actor_public`, then bind `event_actor` to the Syna ID learned
through the authenticated group path. `latest_event_seq` is the newest retained sequence, or
`0` when no event has been logged. Create, add, rename/update, remove, and leave events are
appended in the same SQLite transaction as the `groups`/`group_members` mirror update, so a
rejected or rolled-back state change leaves no history row.

**Event-log retention.** Each group keeps at most 1,000 signed events and at
most 30 days of them. Appending an event deletes rows beyond the row cap and
rows older than `GROUP_EVENT_RETENTION_MS` in the same transaction; the current
signed state (`groups.state`) and the latest event are never pruned. Sequences
remain monotonic and are never reused. Deleting a group, including a sole
owner's leave-and-delete, removes its event rows immediately. The time bound
also bounds the relay's profile history: rename and avatar events carry the
historical display name and avatar reference, and older rows are the only place
that history lived. A client whose cursor falls behind the retained window
resyncs the current state rather than replaying a gap. On upgrade, a group whose
`groups` row still has a latest event with actor metadata gets one seed row
(`event_seq = 1`); later events continue from `2`. A legacy row whose latest
event lacks actor metadata is not seeded because clients could not verify it.

**Future system messages.** A system notice can carry `{gid, event_seq}` inside its encrypted
payload or as a lightweight hint. The client fetches with its last verified cursor
(`after_event_seq`), deduplicates by `(gid, event_seq)`, and renders only after signature and
chain verification. If the cursor has fallen behind the retained 1,000-row window, the client
falls back to a full group sync. The relay never writes message plaintext into this table:
only the exact signed membership-event bytes and the actor identity/signing key are stored.

**Epoch and order.** `event_seq` is storage order only and is never used as the protocol
epoch, in `mh`, in signatures, or in AAD. `groups.membership_epoch` mirrors the epoch of the
last verified signed event and defaults to 0; `groups.mh` mirrors the last event hash.
Clients verify `prev_hash`/`mh`, signatures, and role authorization. On a group send the
server checks the supplied `gid`, `ge`, and optional `mh`; a stale epoch returns
`409 membership_changed` and the client re-verifies and re-encrypts.

**Group profile.** A group has a signed profile containing name (1-64 Unicode scalar values,
max 256 UTF-8 bytes), avatar ID/hash, `profile_version`, `updated_by`, and timestamps. `PUT /v1/groups/{gid}/profile` accepts the owner/admin-signed
document; the server verifies the actor's role against the mirror, the signature, a strictly
increasing version, name bounds, and that the avatar is owned by the actor in group scope. It
stores the exact signed bytes in `group_profiles`, bumps `groups.profile_version`, mirrors
`groups.name`, and returns the accepted profile. `GET /v1/groups/{gid}/profile` is available
to active members. Clients verify the profile with the actor key and role derived from the
verified membership event log; the server mirror is for routing and admin display, not
authority. Profile changes do not advance `membership_epoch` and are not part of the
membership hash chain. Clients keep the highest verified `profile_version` and ignore a
lower one. The existing signed `rename` event remains accepted and mirrored for event-log
compatibility only when paired with a matching signed profile update; a bare rename returns
`409 profile_required`. New clients use `PUT /v1/groups/{gid}/profile`, and the server
rejects a profile update that would lower `profile_version`. The exact `rename`/profile
version interaction is protocol-owned. Group avatars are server-visible metadata, uploaded
by an owner/admin and served only to active group members, with a generated group glyph
fallback.

**Roles/events.** Owner/admin/member. The owner promotes/demotes, removes anyone except the
owner (transfer first), transfers ownership, and deletes; `transfer_owner` makes the target
owner and demotes the old owner to admin. Admins add/remove members and update the signed
group profile; a legacy `rename` event must be paired with a matching profile update. Members
leave. A `leave` event requires `actor == target`; the last owner cannot leave without
transfer. Events are signed, chained (`prev_hash`/`event_hash`), and assigned `event_seq`;
the server validates authorization, stores the exact signed bytes plus hash, updates
`group_members`, and advances `membership_epoch` to the signed event epoch. Invalid or
duplicate events are rejected without advancing the mirror.

**Removal/deletion.** Removal marks `removed`, advances the epoch, and excludes the member
from fan-out. There is no cryptographic removal: removed members keep past messages and
pairwise sessions; the UI says "removed", not "messages revoked"; re-adding requires a new
signed add at a later epoch. Deleting a group marks it `deleted`, stops sends, retires the
group avatar under the §5 retention rule, and purges membership metadata after 30 days;
clients keep local history.

Group names and avatar references/hashes are signed server-visible metadata; the image
bytes themselves are server-visible but bound by the signed hash, not signed directly. The
server sees group IDs, names, avatars, member identities, roles, epochs, join/leave/remove
events, timing, per-recipient envelope sizes, and declared voice MIME/duration; it does not
see message text, attachment plaintext, file keys, or contact relationships beyond routing.

## 8. Admin API

Separate admin listener on 8444, loopback by default. Metadata only: signed display names,
group names, the signed server profile, avatar images, badge attestations, IDs, counts,
timestamps, and sizes are visible; there is no route for envelope ciphertext, E2EE
attachment/voice blob bytes, prekeys, message text, or file keys. Avatar images are
server-visible metadata, not E2EE attachments; `GET /v1/admin/avatars/{id}` returns the same
hash-validated bytes/ETag as the client endpoint and is never publicly cached. The admin
member list is the only server-wide member directory; ordinary clients never receive one.
Android Server Home shows a member count and server metadata. Group members see only their own group's roster from the signed
event log.

| Endpoint | Purpose | Permission |
|---|---|---|
| `GET /v1/admin/status`; `POST .../setup/regenerate` | Status/setup token | admin; local for regenerate |
| `GET/PUT /v1/admin/server/profile` | Signed server profile; update name/description/avatar with version CAS and audit | owner/admin |
| `GET /v1/admin/avatars/{id}` | Avatar metadata/image for member, group, and server rows | admin |
| `POST /v1/admin/avatars` | Upload a server-scope avatar for the Server GUI | owner/admin |
| `POST /v1/admin/server/badges`; `DELETE .../{id}` | Install/remove exact attestation bytes; never assigns a badge | local only, audited |
| `GET/POST /v1/admin/invites`; `DELETE .../{id}` | List/create/revoke | admin |
| `GET /v1/admin/members`; `GET .../{id}`; `POST .../{id}/ban`, `/unban`, `/revoke-sessions` | List includes avatar locator, display name (metadata) + Syna ID; details/moderation | admin |
| `GET /v1/admin/groups`; `GET .../{id}`; `POST .../{id}/archive`; `DELETE .../{id}` | Group avatar/name/ID metadata, profile version; archive/delete | admin; owner for delete |
| `GET /v1/admin/reports`; `POST .../{id}/resolve` | Reports | admin |
| `GET /v1/admin/storage`; `POST .../gc`; `GET .../logs`; `GET .../audit` | Usage/GC/redacted logs | admin |
| `GET/PUT /v1/admin/settings` | Safe settings, excluding network/TLS for remote callers | owner |
| `POST /v1/admin/backup`; `GET /v1/admin/backup/{id}`; `POST /v1/admin/restore` | Create/download/restore | local only |
| `GET/POST/DELETE /v1/admin/admins`; `POST .../server/rotate-identity` | Admin keys/identity rotation | local owner |
| `POST /v1/admin/owner/reset`; `POST /v1/admin/server/unclaim` | Break-glass owner reset/unclaim | local only, audited |

**M1 implementation note.** The separate admin listener/admin API above is the
target design, not shipped. The shipped owner client can manage invites and
identity bans through `/v1/invites` and `/v1/bans`; identity bans reject auth
and admission and revoke tokens but do not remove group membership. Hot backup
is available on the client listener through `SYNA_BACKUP_DIR` (see
[backup.md](backup.md)); Server GUI starts it as a separate short-lived process.
There is no remote admin API, scheduled backup, restore endpoint, or server badge
issuer in v1.

**Admin API and break-glass (SRV-08) — not applicable in v1.** v1 ships no
remote admin API: the Server GUI is a local supervisor, and every administrative
action (claim, invite, ban, owner transfer, group management) is an
authenticated owner request on the normal API, audited and rate-limited by the
same code paths. There is therefore no separate admin token, CSRF surface, or
break-glass endpoint to secure. If a remote admin API is ever added it must
carry local-token scoping, `Origin` checks, per-token rate limits, an audit row
per action, and the recovery procedure in
[security/key-compromise-runbook.md](security/key-compromise-runbook.md).

**Owner audit log (M1).** The shipped client listener exposes
`GET /v1/audit?limit=50` to the server owner's bearer token. It returns the newest
recorded owner and identity actions first:

```json
{
  "entries": [
    {
      "id": 42,
      "actor": "00112233445566778899aabbccddeeff",
      "action": "server.profile.update",
      "target": null,
      "created_at": 1764547200000,
      "metadata": { "profile_version": 2 }
    }
  ]
}
```

`limit` defaults to 50 and is clamped to 1..=200. There is no cursor or time
filter in v1; callers request a bounded page and read the newest first. A
non-owner, including a member or a former owner after a transfer, receives
`403 forbidden`; a missing or expired token receives `401 unauthenticated`.

Recorded actions are `invite.create`, `invite.revoke`, `ban.create`,
`ban.remove`, `owner.transfer`, `server.profile.update`, and `identity.delete`.
The actor is the Syna ID that performed the action; the target is the affected
invite ID, Syna ID, or new owner. Self-deletion records the deleted Syna ID as
both actor and target. `server.profile.update` has no target and keeps only the
new profile version in `metadata`. Rejected mutations are not recorded, and an
already-active repeat ban adds no row. Each recorded mutation and its audit row
share one SQLite transaction, so a failed mutation does not leave a misleading
entry.

Retention is bounded by row count, not time: the newest 10,000 rows are kept and
older rows are pruned in the same transaction as each insert. Deleting an
identity does not delete prior audit rows. The log is owner-visible history for
the running application; it is not an append-only trigger-enforced ledger and is
not tamper-evident against filesystem or root access. Backups may include it.

Privacy: rows store identifiers, the fixed action name, a timestamp, and at most
1 KiB of optional JSON metadata. They never store message content, envelope or
attachment ciphertext, prekeys, bearer or setup tokens, raw invite codes, IP
addresses, ban reasons, server/group/display names, or avatar bytes. An invite
row names only the random `invite_id`; the redeemable code remains absent from
storage just as it is absent from the `invites` table.

**Storage and moderation limits.** Group log rows are capped at 10,000 live rows
per group and 256 MiB of ciphertext; group posts share the per-identity send
bucket. Relay group ciphertext is retained for 180 days by default and older
rows are swept in bounded batches (`SYNA_GROUP_LOG_RETENTION_DAYS`; `0`
disables). Client devices keep their local group history; the relay copy is
bounded, not a second archive. Retention deletes ciphertext rows only and never
rewinds `next_group_seq`, so appends continue after cleanup. It is not
server-side burn erasure, does not recall delivered ciphertext, and does not
promise removal from backups. One identity may own at most 100 live groups
(`409 group_quota`); deleting a group or leaving/transferring ownership frees a
slot. KeyPackages are capped at 1,000 live rows per identity with a 30-day expiry.
`/v1/auth` runs the ban check only after signature verification, so an
unauthenticated caller cannot probe ban state. An identity that owns a group
cannot be banned (`409 group_owner_cannot_be_banned`) because group changes
require the owner. Bans still do not purge queued envelopes or group history;
unbanning restores access to that backlog.

`PUT /v1/admin/server/profile` accepts `{name, description, avatar_id, expected_version}`;
`avatar_id: null` clears the avatar. It validates name/description bounds, the avatar scope
and ownership, and the expected profile version, then returns the newly signed profile with
the bumped version. A stale version is `409 profile_conflict`; bad bounds are `422
invalid_profile`; a bad avatar is `403 avatar_not_owned`/`422 avatar_hash_mismatch`. The
change is audited with the old/new name, description hash, avatar hash, and version.

The local-versus-remote matrix is normative; the protocol references it. Local admin is
owner-equivalent because filesystem access already controls the host, but it still has no
message-content route.

| Capability | Local admin | Remote owner | Remote admin |
|---|---|---|---|
| Status, members, groups, invites, reports, storage, logs, audit | Yes | Yes | Yes |
| Ban/unban, revoke sessions, archive group, resolve report | Yes | Yes | Yes |
| Create/revoke invites | Yes | Yes | Yes |
| Server profile edit (name/description/avatar) | Yes | Yes | Yes |
| Avatar metadata/image reads for admin lists | Yes | Yes | Yes |
| Install/remove badge attestation | Yes | No | No |
| Issue or assign a server badge | No | No | No |
| Delete group metadata | Yes | Yes | No |
| Safe settings (retention, rates, PoW) | Yes | Yes | No |
| Network/TLS, remote-admin toggle, admin keys | Yes | No | No |
| Setup token regenerate, reset owner/unclaim | Yes | No | No |
| Backup create/download/restore | Yes | No | No |
| Server identity rotation | Yes | No | No |
| Envelope ciphertext, E2EE attachment/voice blobs, message content | No | No | No |
| Avatar images and signed profile/badge attestations (metadata) | Yes | Yes | Yes |

All mutations and log/audit reads are audited; details use IDs and redact tokens, codes,
ciphertext, raw IPs, display/group/server names, and avatar bytes by default. The exception
is the server-profile audit record, which keeps the old/new name, description hash, avatar
hash, and profile version so a branding change can be reviewed; it never keeps image bytes
or the full description. Badge installs record the attestation hash, issuer ID, kind, and
actor. Avatar images and signed profiles are metadata, not message content: admins may view
them, but no
admin route returns E2EE envelope or attachment ciphertext. Badges are read-only in the
admin API; no admin can mint, alter, or assign one. Limits: 100 req/s local, 20 req/s remote,
tighter on failures/backup/GC. Remote owner gets day-to-day work but not sensitive local-only
actions; remote admin gets moderation/invites and profile edits, not admin keys,
backup/restore, identity rotation, badge installation, or network settings. The GUI disables
disallowed actions; the server enforces the same matrix even if the UI is bypassed.

## 9. Abuse, moderation, legal

- **Admission/rate limits.** Invite-only. Setup and invite codes are 10 Crockford
  characters (45 random bits plus checksum), Argon2id-hashed, single-use, and revocable;
  setup is 15 minutes with one active token, invites are 7 days with `max_uses = 1`. The
  45-bit space is safe only with online rate limiting and a global budget. Per
  IP/identity/device/endpoint token buckets with `Retry-After`: setup redemption 5/min and
  20/hour/IP plus a global budget, invite redemption/registration 5/hour/IP, auth
  10/min/device, sends 60/min burst 30 and 5,000/day, reports 5/day/identity. NAT fairness
  is imperfect; tune by load test.
- **Optional PoW.** `POST /v1/pow/challenge` returns a seed, expiry, and adaptive difficulty
  (18–22 leading zero bits); the client submits a nonce where `SHA-256(seed||nonce)` meets
  the target. Bound to invite + coarse IP prefix, 10 min, single-use. It raises scripted
  cost, but is not a CAPTCHA and does not defeat many-IP attackers.
- **Block/report.** Blocking is client-side (discard locally), so no server block list.
  Reports store category and optional encrypted evidence; E2EE means admins cannot read it.
  Reports may reference a `reported_avatar_id` (user, group, or server avatar); for a
  group/server avatar, `reported_id` is the uploader and the avatar row carries the scope.
  The admin report view may show the image because avatars are server-visible metadata.
  Reports guide metadata/pattern review, not content moderation. Do not promise review.
- **Avatar moderation (open).** Whether an admin may clear/remove a group or server avatar,
  whether the uploader or scope owner must be notified, and how a replaced image is retained
  are unresolved. Until decided, there is no admin avatar-delete or clear endpoint; a report
  can flag an avatar for review, and the owner/admin may replace it through the normal
  profile update. Server and group avatars are owner/admin-managed; user avatars are
  self-managed. Enforcement must not be described as content scanning or as E2EE
  verification.
- **Voice/avatar abuse.** Avatar uploads are 5/min and 20/day per identity, max 2 MiB, and
  never accept SVG/HTML or animated images. Voice uploads are capped at 10 MiB and a declared
  duration of 5 minutes; the declared MIME/duration is untrusted metadata used for bounds,
  not content verification. Repeated invalid uploads return `429`/`422` and may be audited.
- **Bans.** Set `banned`, revoke sessions, reject auth/sends, stop delivery, purge queued
  envelopes after 7 days. Reason is operator metadata; unban is possible. Ban evasion via a
  new identity is mitigated only by invites/IP limits; no device fingerprinting in v1.
- **Legal/privacy.** The operator is data controller. The server can disclose metadata (who
  to which mailbox, when, sizes, names, group membership, IPs), signed server/group profiles,
  server-visible avatar images, badge attestations, declared voice MIME/duration, and
  ciphertext, never plaintext message content or plaintext voice. Avatars are not E2EE and
  must not be described as such. Answer lawful requests honestly within the operator's
  jurisdiction; no warrant-canary claim. Server-side content scanning is incompatible with
  E2EE and absent. Retention §5; backups may contain ciphertext/metadata and avatar images
  deleted after the snapshot, and restoring one can resurrect them, so backup access is
  sensitive and retention policy must cover backups. Disappearing and burn modes cannot
  delete copies already delivered to a recipient, and the server retains queued ciphertext
  until its envelope TTL or GC; do not claim server-side content deletion.

## 10. Observability

**Logs.** Structured JSON to stdout and optionally a rotating file: time, level, event,
request_id, method/path (no query secrets), status, latency, component, truncated/hashed
identity or mailbox IDs. Never log tokens, codes, seeds, ciphertext, message IDs, display
names, group names, server names, avatar image bytes, avatar paths, badge attestation bytes,
or raw IPs at info level; debug security events use a truncated IP or hash. Names, avatar
IDs/hashes, and profile versions are metadata in storage but are not part of the default log
stream. Profile edits and badge installs write structured audit entries with IDs, hashes,
and versions, never image bytes, descriptions, or attestation content.

**Metrics/health.** Prometheus text on the admin listener `/metrics`, loopback by default:
connections, auth failures, envelopes queued/delivered/acked/expired, bytes, blobs, avatar
uploads/fetches/bytes, server/group profile updates, badge installs/validation failures,
rate-limit hits, SQLite errors, backups, queue depth, disk, WAL size, latency histograms; no
per-user labels. Any "messages" counter is a count of envelopes and is labeled as metadata, not
message content. `/healthz` is minimal liveness; `/readyz` checks SQLite/blob writability,
identity, migrations, and disk watermark. Audit is append-only and trigger-protected, but
only tamper-evident relative to the application, not against root.

### 10.1 Loopback operational counters (OPS-10)

The relay ships a small, aggregate-only counters endpoint for self-hosters who
want alerting without a full Prometheus stack. It is **inert by default**:

- It answers `GET /v1/ops/metrics` only when the operator sets
  `SYNA_OPS_METRICS=1`. Without that variable the route returns `404`, exactly
  like an unknown path, so an unconfigured relay has no metrics surface.
- Even when enabled it refuses any request whose peer address is not loopback or
  a private (RFC 1918 / ULA / link-local) address, and it refuses requests that
  carry an `Origin` header (a browser on the relay host cannot read it). A
  refused peer gets `403`.
- The document is JSON of aggregate counters and gauges only. It contains **no**
  identities, mailbox/group/message IDs, sender linkage, per-peer message
  counts, or push endpoints. `server/tests/ops_metrics.rs` asserts the route is
  `404` when disabled, that a rejected bearer token moves the auth-failure
  counter, and that the document carries no identifier-shaped string.

The fields are (all aggregate):

| Field | Meaning |
| --- | --- |
| `failed_admissions_total` | failed setup/invite admissions (guesses plus refusals) |
| `failed_admissions_per_min` | failed admissions in the current one-minute slot |
| `v2_required_total` | v1 requests refused by the opt-in v2-only mode |
| `auth_failures_total` / `auth_failures_per_min` | failed authentications, total and per minute |
| `ws_connections_total` / `ws_connections_current` | WebSocket connections ever opened / open now |
| `ws_rejected_total` | WebSocket handshakes refused by a cap |
| `envelope_queued` | queued ciphertext envelopes (a metadata count, not content) |
| `group_log_bytes` | aggregate retained group ciphertext bytes |
| `backups_failed_total` | failed backup attempts |
| `disk_free_percent` | free percent on the storage filesystem (`null` if unknown) |
| `backup_age_seconds` | seconds since the last successful backup (`null` if never) |
| `certificate_expiry_seconds` | seconds until the served TLS certificate expires (`null` without TLS) |

These are scraped over the loopback interface (for example `curl
http://127.0.0.1:8443/v1/ops/metrics` with `SYNA_OPS_METRICS=1`). A sample
Prometheus alert block is in
[self-hosting.md § Self-hosting monitoring](self-hosting.md#81-self-hosting-monitoring-with-the-ops-counters).
The endpoint is a convenience for a single self-hosted relay, not a multi-tenant
telemetry pipeline.

## 11. Backup, restore, upgrade

**Format.** `SYNABK1` magic, CBOR header (version, KDF params, salt, nonce, time, server
fingerprint, schema version, manifest hash), then an XChaCha20-Poly1305 stream of a
zstd-compressed tar. Header is AEAD associated data; manifest lists every file + SHA-256.
Contents: SQLite snapshot (including signed server/group profiles, avatar metadata, voice
media metadata, and badge attestations), E2EE blobs, the `avatars/` image directory, server
identity key, TLS material, admin public-key configuration, and settings. Avatar images are
**not E2EE**; they are included as server-visible metadata and are protected only by the
encrypted backup envelope. Backups **must not** include live bearer tokens, session tokens,
or setup tokens. The local admin token is not archived; it is rotated on restore. Argon2id
(m=64 MiB, t=3, p=1 default, up to 256 MiB) with a 16-byte salt; key is an operator
passphrase (min 12 chars) or a generated 256-bit recovery key shown once in base32. No
recovery of passphrase/key. The archive is sensitive because it contains ciphertext,
server-visible avatars/profile data, and metadata even though message content remains
encrypted.

**Snapshot.** Quiesce writes, wait for in-flight transactions, `VACUUM INTO` the DB,
hardlink/copy blobs and `avatars/`, verify stored avatar SHA-256 values, fsync, resume; fail
rather than produce an inconsistent archive. GUI default daily; headless via cron/systemd
timer or `synactl backup`. Keep 7 daily + 4 weekly outside the data dir.

**Restore.** Offline/local only: stop server, decrypt to temp, verify manifest/hashes, reject
a backup schema newer than the binary, migrate, fsync, atomic rename. Restore the `avatars/`
directory with the database and verify each referenced avatar hash; a missing avatar fails
the restore rather than serving a broken profile. Refuse a non-empty target without
`--force`; keep a pre-restore copy. The identity key preserves the fingerprint, so clients
reconnect without new invites. On restore, revoke all sessions and setup tokens, invalidate
outstanding live tokens, and regenerate the local admin token; invite hashes are retained
but should be reviewed. A restore is a point-in-time rollback: it can resurrect ciphertext,
server-visible avatars, old profile versions, and removed badge attestations that were
deleted or replaced after the snapshot, and it cannot recover data that was never backed up.
Clients may see an older `profile_version` or avatar hash after restore; cache validators
(`ETag` = SHA-256) prevent mixing image bytes with the wrong signed hash.

**Drill/upgrade.** CI restores a fixture and verifies start, fingerprint, migrations, admin
login, counts, cursor, blob hashes, avatar hashes, server/group profile versions, and badge
attestation bytes; quarterly manual drill. Default RPO = backup interval
(24 h); target RTO <15 min for a small instance. Embedded forward-only migrations; refuse a
schema newer than the binary; downgrade requires `--allow-downgrade` + verified backup and is
unsupported. V1 upgrades are stop–replace–start, no rolling upgrade; the GUI update flow
adds backup and rollback.

## 12. Security hardening

- **Network/TLS.** Loopback default; LAN/public explicit with a firewall checklist. Admin
  loopback unless remote admin is deliberately enabled. Docker publishes 8443 only and binds
  8444 to `127.0.0.1`. Reverse proxies must be explicitly trusted for `X-Forwarded-For`.
  TLS 1.3 only, 0-RTT/weak suites off, no plaintext app port; cert and identity keys
  separate; pinning mandatory.
- **Least privilege/filesystem.** Dedicated `syna` user, never root after bind. systemd:
  `NoNewPrivileges`, `ProtectSystem=strict`, `ProtectHome`, `PrivateTmp`,
  `RestrictAddressFamilies`, `MemoryDenyWriteExecute`, strict `ReadWritePaths`. Docker:
  non-root, read-only rootfs, no socket, dropped caps, `/data` only. Windows service account
  + ACLs; macOS LaunchDaemon user, not root. Data `0700`, secrets/blobs `0600`, blob and
  avatar paths from validated server-issued IDs, `O_NOFOLLOW`, core dumps off.
- **Secrets/input.** Zeroize keys/tokens where possible; never log them, pass them in argv,
  or include them in crash reports; panic hook redacts. Bounded bodies, timeouts, JSON/CBOR
  depth limits, canonical encoding, fuzzed parsers, parameterized SQL, bounded WS frames,
  origin checks, no cookies/CORS. Avatar uploads use an allowlist, magic/dimension checks,
  a pixel cap, and a memory-safe image decoder; SVG/HTML and animated images are rejected,
  paths come from server-issued IDs, and responses set `nosniff`/private cache headers.
- **Dependencies/DoS.** Committed `Cargo.lock`, `cargo-deny`/`cargo-audit`, pinned Actions,
  SBOM, signed releases, audited crypto. Rate limits, quotas, PoW, invite-only, connection
  caps, queue bounds, disk watermarks, fail-closed on DB/blob errors.

## 13. Threat model mapping

| Threat | Impact | Mitigations | Residual |
|---|---|---|---|
| Host compromise | Metadata/ciphertext, drop, key theft | Minimal data, FDE, hardening, encrypted backups, rotation | Metadata (names, avatars, profile/badges) exposed; drop unpreventable; rotation is damage control |
| Malicious admin | Bans, deletion, metadata browsing | No content API, audit, local/remote split | Metadata/moderation abuse (names, avatars, profile); root can evade app-level audit |
| Server-visible avatars/profile | Avatar/identity disclosure, impersonation, abusive images | Auth-only fetch, hash-bound signed profiles, image type/size checks, explicit non-E2EE notice | Operator/host can view images; images may contain personal data; no content scanning |
| Forged/self-issued badge | False trust signal | Issuer-signed attestations, pinned app keys, client verification, no self-issue or admin-assign path, local audited install | Compromised issuer key, stale app pins, social engineering; verification process TBD |
| Malicious image upload | Parser exploit, XSS, resource exhaustion | JPEG/PNG/WebP allowlist, magic/dimension/pixel caps, SVG/HTML rejection, `nosniff`, memory-safe decoder | Client-side decoder bugs; sophisticated polyglots |
| Disappearing false expectation | Users believe content is deleted everywhere | Client-enforced timers, explicit limits, queue TTL only, burn receipts | Delivered copies, screenshots, modified clients, backups |
| Voice metadata | Declared MIME/duration leakage | Minimal server-visible fields, no decode, bounds only | Server sees voice nature and duration; metadata is unverified |
| TLS MITM | Interception | TLS 1.3 + pinned identity proof bound to exporter | Malicious invite or ignored warning |
| Replay/device theft | Duplicate actions, impersonation | Single-use nonces, short sessions, device revocation, idempotency | Stolen live token ≈ compromised device |
| Spam/Sybil/DoS | Resource abuse, outage | Invite-only, Argon2id codes, rate limits, PoW, quotas, backpressure | Leaked invites; bandwidth exhaustion; E2EE blocks content filtering |
| Backup theft | Ciphertext/metadata/avatar disclosure | Argon2id + XChaCha20-Poly1305, strong key, offsite | Weak passphrase or compromised operator host |
| Restore/rollback | Deleted ciphertext/metadata/avatars/profiles reappear | Point-in-time semantics, token rotation, operator warning | Deletion is not durable across a restore |
| Metadata correlation | Social-graph/timing leakage | Minimization, retention limits, no plaintext logs | Inherent to a relay; names, avatars, profiles, and badges are metadata |
| Legal/supply chain | Disclosure, backdoored build | No plaintext message content; ciphertext + metadata; locked deps, audit, signed releases | Jurisdiction; build-host compromise; server-visible avatars/profile disclosed |

## 14. Open questions

Resolved and no longer open: the HTTPS REST/WebSocket split (§4) and the server-side
signed-membership-event mirror (§7) are fixed. The remaining items are implementation or
product decisions.

1. Exact CBOR envelope, canonical encoding, signature transcripts, KDF labels, registration/
   profile document schema, and prekey payload shapes (protocol-owned).
2. Group fan-out: partial delivery/retry UX at the 100-member cap, epoch re-encryption
   latency, event-log retention/compaction after group deletion, and whether admins may
   edit or redact group names.
3. Multi-device: device certificates, migration from v1 `device_id = 0`, prekey fan-out,
   and how multi-device interacts with one-active-connection.
4. Push when Android kills the foreground service; exact UnifiedPush path.
5. Blob operations: exact confirmed-download Range-union accounting, reservation expiry,
   quota eviction, and GC under disk pressure.
6. Storage-scale limits and the Postgres/S3 storage-trait boundary.
7. Backup/restore UX: key handling, restore on a clean machine, rollback/deletion-
   resurrection warnings, and how token rotation is communicated.
8. Server identity rotation: overlap window, offline-client verification, pin-change UX,
   and emergency recovery if the old key is lost.
9. Remote admin bootstrap/enrollment without local access; ACME challenge/port UX; remote
   admin session timeout and re-auth for sensitive reads.
10. Name metadata: retention, moderation, display-name changes, and whether v2 encrypts
    group metadata; account-deletion tombstone duration.
11. Retention/deletion across backups; rate-limit and queue-cap tuning; licensing;
    reserving a server identifier for future federation.
12. Avatar moderation: whether admins may clear/remove a group or server avatar, how
    reports reference avatars, uploader/owner notification, old-image retention, and
    whether v1 re-encodes images to strip EXIF or leaves that to the client.
13. Badge process: verification criteria, who reviews blue badges, issuer-key rotation and
    revocation, attestation expiry, whether a local admin may remove (not revoke) an
    attestation, and how pinned issuer keys are updated in old app versions.
14. Voice: final codec/MIME allowlist, max duration, whether declared MIME/duration
    metadata leakage is acceptable, waveform/preview handling, and duration accuracy
    expectations.
15. Disappearing/burn: sender fallback duration, group burn completion (all receipts vs
    per-member), receipt-disabled behavior, server TTL mapping versus offline windows, and
    whether the server should learn a coarse disappearing class.
16. Server/group profile details: exact CBOR shape and signature domains, description
    bounds, `rename`-event versus group-profile version reconciliation, whether remote admins
    may edit branding, and which profile fields remain visible before authentication beyond
    the `ServerHello` summary.
17. Avatar serving: whether to add re-encoding, a separate image origin/CDN, admin-only
    avatar history, and deletion semantics for avatars owned by deleted identities or
    removed admins.
