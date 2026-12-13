# Envelope header confidentiality (MET-13)

Status: core, relay, and Android wired (envelope v2 wire format,
capability-gated session init/ratchet/rekey, relay opaque storage and
advertisement, client selection and downgrade refusal, size-class
re-measurement); multi-device wrapping and the real-device traffic capture
remain. This page records the problem, the options, and the shipped format. Do
not claim "the relay cannot see who sent what" until every deployment stores v2
opaquely and clients send it by default; v1 remains the default.

## Problem

A 1:1 envelope is canonical CBOR:

```
{ 1: header, 2: ciphertext, 3: null }
```

`header` is **plaintext** and carries `sender`, `sender_device`, `recipient`,
`recipient_device`, `message_id`, `timestamp`, `group_id`/`group_epoch` when
present, `session_id`, and the ratchet public key and counters. Only
`ciphertext` is AEAD-protected. The relay stores the whole envelope and must
route it, so today a database dump names every sender, recipient, and timing,
even though the message body is unreadable.

Removing the relay index column (MET-03) does not fix this: the sender is in
the bytes the recipient must receive.

## What the relay actually needs

To route and account, the relay needs only:

- the **recipient mailbox** (or group id for group fan-out),
- a **sequence number** it assigns,
- the **ciphertext length** (for quotas and size classes),
- the **message id** for idempotency (may be derived, not read),
- an expiry.

It does **not** need the sender, the recipient device, the timestamp (it
assigns `received_at`), the ratchet public key, or the session id.

## Options

### A. Recipient-wrapped header (recommended)

Encrypt the header to the recipient's long-term X25519 key with a sealed-box
construction (X25519 + HKDF + ChaCha20-Poly1305), and keep only a routing
prefix in the clear:

```
envelope = {
  routing: { mailbox, message_id, size_class, expires_hint },
  wrapped_header: bytes,   // AEAD(header, key=KDF(recipient_pk, ephemeral_sk))
  ciphertext: bytes,
}
```

- **Pro:** the relay cannot read sender, device, timestamp, or session; the
  recipient can still build the ratchet transcript, because it decrypts the
  header before `Session::decrypt`.
- **Pro:** the AAD no longer needs the header in the clear; bind the routing
  prefix and the wrapped blob instead.
- **Con:** the recipient must be able to derive the key *before* authenticating
  the sender, so the header key must not depend on session state. Use the
  recipient's identity DH key (already in the identity document) plus a fresh
  ephemeral key per envelope.
- **Con:** adds ~48 bytes plus padding per envelope; header is small, so the
  cost is a size-class step, not a new bucket.

### B. Move the header into the AEAD payload

Put the header inside `ciphertext` and keep only `{mailbox, message_id}` in the
clear. The recipient decrypts, parses, then runs the ratchet.

- **Pro:** simplest cryptographically; no new key derivation.
- **Con:** the AEAD key is derived from the session, and the session needs the
  header (ratchet public, counters) to derive that key. This is circular for
  ratchet messages. It works for the **init** message only if the initiator
  pre-derives from the bundle, which the protocol already does; later messages
  need a header-bound nonce.
- **Con:** the relay loses `session_id`, which it currently uses to group
  messages for rate limiting.

### C. Sealed sender (Signal-style)

A sender-hiding certificate (Signal's sealed-sender design) plus per-recipient delivery tokens.

- **Pro:** hides the sender from the relay entirely, including at send time.
- **Con:** needs a sender-certificate distribution channel, delivery tokens,
  abuse controls, and a much larger change. It also gives little in a small
  self-hosted circle where the relay still sees recipient, timing, and size.
  Keep as MET-07, opt-in and contacts-only.

## Recommendation

Ship **A** as envelope version 2, gated by the `header-confidentiality`
capability (bit 5 in the registry). Keep version 1 readable for a documented
sunset window.

### Wire sketch

```
routing = { 1: mailbox (16), 2: message_id (16), 3: size_class (uint),
            4: expires_at (uint) }            // CBOR, plaintext
wrapped = { 1: ephemeral_public (32), 2: nonce (12),
            3: ciphertext_and_tag (header || padding) }
envelope_v2 = { 1: routing, 2: wrapped, 3: ciphertext }
```

- `header` keeps its current CBOR for the ratchet; it is encrypted, not
  redesigned, so `Session` changes are small (parse from decrypted bytes).
- The wrapper is bound to `routing` as AAD, so a relay cannot swap the routing
  prefix between envelopes.
- Padding: pad the header to the next 64-byte class so header size does not
  identify the message kind (text vs receipt vs typing).
- Group messages: MLS already encrypts the sender inside `PrivateMessage`; the
  group envelope header should carry only the group id and epoch. MET-03
  (2026-12-12) already replaced `group_messages.sender_id` with a keyed
  `sender_tag` plus a non-indexed sealed value for the wire field, so this part
  can ship independently.

### Downgrade protection

- A version-2 envelope must be rejected if the client advertised the capability
  and then receives version 1 for the same session, with a visible warning.
- The relay must not "helpfully" downgrade; a server that strips the capability
  is detectable only by the peer's checkpoint/gossip (MET-01), which is why
  these ship together.

## Migration

1. Implement v2 parse/encode and the wrapper in `core`, with KAT vectors.
2. Relay accepts both versions, stores v2 opaquely, and never inspects the
   wrapped header. Add `header-confidentiality` only after the relay is
   deployed.
3. Android sends v2 when every group/session member advertised the capability;
   otherwise v1 with a warning.
4. Sunset: after two releases, refuse v1 for new sessions; keep read support for
   a further release.
5. Backfill: old envelopes stay v1; do not rewrite stored bytes, they are
   authenticated.

## Open questions

- **Header key and forward secrecy.** Wrapping to the recipient's identity DH
  key gives no forward secrecy for the header. Is that acceptable given the body
  is already forward-secret? Recommendation: yes, but document it.
- **Multi-device.** v1 is single-device; if multi-device ever ships, the header
  must be wrapped per device or use a per-identity key with per-device
  ratchets.
- **Idempotency.** Deriving `message_id` from the ciphertext keeps it unlinkable
  but requires the relay to accept a client-provided id; keep the current
  client-supplied id but do not treat it as identity.
- **Size classes.** Adding a wrapper shifts sizes; re-measure the padding
  buckets (MET-05) so the new format does not undo the traffic-analysis work.

## Acceptance when implemented

- A database dump plus the relay's own logs cannot name the sender of a stored
  v2 envelope.
- Legacy v1 envelopes still decrypt for the documented window.
- A downgrade from v2 to v1 after agreement fails closed and warns.
- Padding classes are re-measured; tests assert no size-class regression.

## Implementation status (core, relay, Android)

`core/src/envelope.rs` implements `EnvelopeV2`, `Routing`, `WrappedHeader`, the
64-byte header padding, the X25519 + HKDF-SHA256 + AES-256-GCM wrapper with
routing CBOR as AAD, `envelope_wire_version`, and
`EnvelopeV2::relay_routing` (routing-only validation that never opens the sealed
header). `core/src/session.rs` adds `initiate_envelope_v2`/`accept_envelope_v2`,
`Session::encrypt_kind_envelope_v2`/`decrypt_envelope_v2` (ratchet, receipt, and
typing), and v2 rekey/init-replacement paths, requires
`CAPABILITY_HEADER_CONFIDENTIALITY`, and rejects any v1/v2 mix. The flag and the
peer identity DH key are serialized under session-state key 19; v1 state bytes
are unchanged.

`server/src/api.rs` detects the outer layout, accepts v2 bytes on
`POST /v1/envelopes`, validates only the routing prefix/framing/size class and
mailbox, bounds the expiry hint, stores the original bytes, and serves them
unchanged. It advertises `header-confidentiality` in `GET /v1/server` only to a
client that offers it. `server/src/store.rs` keeps the sender linkage to the
keyed `sender_tag` and adds a bounded 2 KiB wrapper allowance on top of the
1 MiB body cap.

The FFI adds v2 session init/accept/rekey, `inspect_envelope_v2`,
`is_envelope_v2`, `decrypt_v2`, `decrypt_receipt_v2`, and transparent v2
encryption for every session kind; Android selects v2 for a new session from
the relay capability, keeps a sticky upgrade marker, and refuses a v1 envelope
or init once a v2 session exists with a visible warning.

`core/tests/envelope_v2.rs` covers the capability gate, two-way init/ratchet,
receipts/typing, rekey, tampering, wrong recipient, v1↔v2 parsing and session
rejection, size classes, state round trips, and the re-measured wrapper
overhead; `core/src/envelope.rs` pins deterministic routing/wrapped/digest
vectors. Server tests cover opaque storage/serving, the size cap, both
capability-advertisement modes, and a v2 init + ratchet that decrypts on the
recipient after passing through the relay. FFI tests cover the v2 session,
receipt, typing, and rekey paths; Android JVM tests pin the capability policy
and downgrade refusal.

The acceptance above is **not** fully met: multi-device per-device wrapping is
unimplemented, and the MET-05/MET-12 size classes have been re-measured
deterministically but not captured on a real device and relay. Accordingly
`docs/security/controls.toml` records MET-13 as `implemented`, not `verified`.
