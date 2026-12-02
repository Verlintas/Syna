# Glossary

Terms used across Syna design documents.

## Identity and trust

**Syna ID** — A human-friendly identifier derived from an identity public key:
the first 128 bits of SHA-256(identity public key), plus a checksum. Self-certifying:
a client can verify that a fetched key matches the ID.

**Identity key** — The long-term Ed25519 key pair that signs the user's profile,
prekeys, and device credentials. In v1 the identity key lives on the single Android
device.

**Device key** — A key pair representing one device. In v1 the identity signing key is the
device key (`device_id = 0`); future multi-device versions add signed device certificates.

**Display name / profile** — A signed blob containing a nickname and optional avatar.
Not unique. Names can collide; the Syna ID and safety number disambiguate.

**Safety number** — A short fingerprint derived from both parties' identity keys,
used for out-of-band verification.

**TOFU** — Trust On First Use. The first key seen for a contact is remembered; later
changes are flagged.

**Key transparency** — A verifiable log that lets clients detect server key
substitution. Planned for v2; not in v1.

**Server identity key** — A persistent Ed25519 key pair owned by a Syna server. Its
fingerprint is included in invite links and pinned by clients.

**`server_pub`** — The server's Ed25519 public key. `GET /v1/server` and the WebSocket
hello include it with `server_id` and the pinned fingerprint; clients verify the
signature before trusting the endpoint.

**`srv:` ID** — The human display form of a server identity, using the same Crockford
encoding as a Syna ID but a distinct prefix. It is not the owner's `syna:` ID.

**Server profile** — A server-signed document with the server name (max 10 characters),
avatar, description, owner/admin list, `srv:` ID, fingerprint, and version.

**Server badge** — A signed attestation about a server: gold for the developer/reference
server, blue for a verified server. The server cannot self-issue one; clients verify the
issuer signature against pinned keys. A badge is a trust signal, not a security guarantee.

**Onboarding identity** — The identity generated on first launch. The first server joined
uses it; additional server profiles create new identities by default.

**No key rotation (v1)** — A Syna ID is bound to the identity signing key. Reinstalling
without recovery creates a new Syna ID; there is no same-ID key-change flow in v1.

**Reference server / developer server** — An ordinary self-hosted server run by the
developer as a convenience. It has no protocol privileges.

## Protocol

**Prekey bundle** — The public keys a server returns so a new session can be
established: identity key, signed prekey, optional one-time prekey, and signatures.

**Signed prekey (SPK)** — A medium-term X25519 public key signed by the identity key.

**One-time prekey (OPK)** — A single-use X25519 public key consumed during session
setup to improve forward secrecy.

**Handshake** — The initial key agreement that creates a shared root key. Syna uses an
X3DH-like construction with its own transcript and info strings.

**Ratchet** — The state machine that advances keys per message and per DH round,
providing forward secrecy and post-compromise security. Syna uses a Double Ratchet-like
design.

**Root key / chain key / message key** — Ratchet key hierarchy. Message keys are
deleted after use; skipped keys are bounded and expire.

**Envelope** — The routing wrapper around an encrypted payload. Contains version,
type, sender/recipient IDs, message ID, timestamp, group metadata, ciphertext, padding,
and signatures where applicable.

**MessagePayload** — The versioned plaintext union inside a 1:1 ratchet envelope: text,
attachment descriptor, reply reference, and created_at.

**Envelope ID** — A server-visible 16-byte idempotency key for `POST /v1/envelopes`.
Distinct from the E2EE `mid`, which stays inside the ciphertext for client replay
detection.

**Mailbox** — The server-side queue for a recipient identity. Stores ciphertext
envelopes until delivered and acknowledged, subject to TTL and size limits.

**ACK** — Delivery acknowledgement that lets the server delete a delivered envelope.

**Group fan-out** — v1 group design: the sender encrypts a copy for each member over
the existing 1:1 session. No group key exists.

**Membership event** — A signed statement that creates a group or changes its member
list or roles. Clients verify the signature and the membership epoch/hash.

**Group event mirror** — The server's routing/sync copy of signed group membership
events. Clients verify the event chain; the server cannot forge membership.

**Group invite (v1.1)** — A bearer link to join a group. Not exposed in v1; v1 uses
direct add by an owner/admin.

**Blob grant** — A server-side authorization row that lets a specific recipient mailbox
download a ciphertext blob. A blob ID alone is not a capability.

**Epoch** — A monotonically increasing group state version. In v1 it identifies a
membership snapshot for fan-out and ordering; it is not a group key epoch.

**TTL (disappearing)** — A per-chat timer that starts when a message is sent; both sides
delete locally at expiry. The server expires queued ciphertext but cannot recall delivered
copies.

**Burn-after-reading** — A per-message timer that starts when the recipient opens the
message. The recipient sends a read/burn receipt so the sender can delete; group members
time independently. Client-enforced, not DRM.

**Avatar** — A user/group/server image. In v1 avatars are server-visible metadata, with a
generated Syna Glyph / group glyph / server monogram fallback.

**Theme preset** — A base appearance (Graphite, Pure Black, Paper White, System) combined
with an accent (Coral or Teal). Custom background colours are optional; custom accents are
deferred.

**Wallpaper** — A local-only chat background image or pattern. It is never uploaded to the
server and is stored encrypted at rest; v1 is global, per-chat wallpapers are v1.1.

**Badge sheet** — The bottom sheet opened by tapping a server badge. It shows the issuer,
`srv:` ID, fingerprint, date, scope, and what the badge does not mean.

**ALL** — A future v1.1 mode that receives multiple server profiles simultaneously in one
Chats list. v1 keeps one active connection at a time.

**LAN Link** — A future v2 serverless LAN discovery/messaging mode. It is a separate
transport and threat model, not a v1 toggle.

## Storage and operations

**At-rest encryption** — Encryption of local client storage with keys protected by
Android Keystore/StrongBox and user authentication.

**Setup token** — A one-time code shown by the server GUI or headless console. The
first client to redeem it becomes the server owner.

**Invite code** — A code or link that lets a new user join a server. Separate from the
setup token.

**Admin API** — The server API used by the server GUI and administrator clients.
Authenticated by a local token or by Ed25519 signatures from administrator identities.

**Break-glass** — Local server access (CLI or GUI) that can recover administrative
control if an administrator device is lost.

**Headless mode** — Running the Rust server without the desktop GUI, typically on a
VPS or in Docker.

**Server GUI** — The Kotlin/Compose Desktop application that supervises a local server
and provides a dashboard on Windows, Linux, and macOS.

## Push and networking

**HTTPS REST** — The request/response transport for `/v1/*` operations.

**WebSocket events** — The `/v1/events` channel for auth and server-to-client notifications
(`envelope.available`, `group.event`, `server.notice`); it does not carry ciphertext.

**Foreground service** — An Android service with a persistent notification that keeps
the WebSocket connection alive. v1 push mechanism.

**UnifiedPush** — An open push standard where a separate distributor app maintains the
system connection. Optional v1.1 upgrade.

**FCM** — Firebase Cloud Messaging. Not used in v1; possible later only for a public
reference server.

**Pin / pinning** — Remembering a server's identity fingerprint and refusing to
connect silently if it changes.

## Quality and process

**M0-M4** — Design, vertical slice, groups/attachments, hardening/admin, audit/release.

**Definition of done** — The explicit exit criteria for a milestone, including tests,
docs, and security checks.

**Threat model** — The document that states assets, adversaries, trust boundaries,
assumptions, and non-goals.

**Panic wipe** — An optional user-initiated local wipe of keys/history. Destructive, not
deniability or duress resistance.

**Append-only audit** — The server admin log is append-only relative to the application;
it is not root-tamper-evident.

**Test vector / KAT** — Known-answer test: fixed inputs and expected outputs used to
verify protocol and cryptographic implementations.

**Fuzzing** — Automated testing with malformed or random inputs to find crashes and
parsing bugs.

**SBOM** — Software bill of materials: a machine-readable list of dependencies and
versions shipped in a release.
