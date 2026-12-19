# Syna Protocol v0.1

Status: M0 implementation draft. **This protocol has not been audited.** It is an
original Syna design; it references public constructions such as X3DH, Double Ratchet,
sender keys, and MLS only conceptually. No Signal, Matrix, or other messenger code,
wire format, or state machine is reused. A future external audit is planned; until then
this document makes no audit, post-quantum, anonymity, or metadata-privacy claim.

This document uses RFC 2119 keywords. It is subordinate to `docs/00-decisions.md`. The
word **Proposed** marks a choice that is implementable but not frozen; all such choices
are collected in §13 for M0 review.

## 1. Conventions and primitives

- `x || y` is concatenation; `x[i..j]` is end-exclusive. Integers are unsigned big-endian
  on the wire (`u8`/`u16`/`u32`/`u64`). `H(x)` is SHA-256.
  `DS(label, data) = ASCII(label) || 0x00 || data`, always starting `Syna/v0.1/`.
- Public keys are 32 bytes, signatures 64, tags 16, raw IDs 16; human IDs add a checksum
  (§2). On REST, 16-byte IDs are lowercase hex and other binary fields are unpadded
  base64url; canonical CBOR remains the inner format (§9). `AEAD_Encrypt` returns
  ciphertext with the tag appended; a failed tag is fatal and MUST NOT mutate session
  state.
- **Canonical CBOR** is RFC 8949 §4.2.1 deterministic encoding: definite lengths,
  shortest integers, map keys sorted by encoded length then bytewise, no floats,
  indefinites, duplicate keys, or trailing bytes. Unknown fields are rejected in v0.1.
  Decoders MUST bound nesting, container sizes, and strings.
- Randomness comes from the OS CSPRNG; failure aborts. Secrets are zeroized and MUST NOT
  appear in logs or analytics. Timestamps are Unix milliseconds, informational, not a
  replay defence; admin timestamps use ±5 minutes.

**M1 implementation note.** The shipped `MessageBody`, `Header`, and `Envelope` decoders
now reject unknown map keys (`cbor::require_allowed_keys`), so the v0.1 unknown-field
rule is enforced on the message path. Canonical ordering, duplicate-key, trailing-byte,
and non-canonical checks are enforced in `core/src/cbor.rs`. A few older document
decoders (`GroupMembership`, `SignedGroupState`, `Receipt`, `ServerProfile`) still ignore
unknown keys; they are versioned documents rather than envelopes, and their version
field is checked, but this is a known gap and not a promise that a future field is safe
to add unnegotiated. `GroupEvent` rejects unknown keys.

**Ciphersuite 0x0001 — `SYNA_CLASSIC_1` (mandatory v1):**

| Function | Primitive | Parameters |
|---|---|---|
| Key agreement | X25519 (RFC 7748) | 32-byte keys; reject all-zero shared secrets |
| Signatures | Ed25519 (RFC 8032) | Strict verification; reject non-canonical `S` |
| KDF | HKDF-SHA256 (RFC 5869) | Extract + Expand; output length ≤ 8160 |
| AEAD | AES-256-GCM (SP 800-38D) | 256-bit key, 96-bit nonce, 128-bit tag |
| Hash | SHA-256 (FIPS 180-4) | 32-byte output |

Suite `0x0002` — `SYNA_HYBRID_1` — is X25519 + ML-KEM-768 with Ed25519
signatures (the capability-gated PQXDH spike, §4.1; not a default). Suite
`0x0003` is reserved for hybrid plus ML-DSA-65 and is rejected until
implemented. No other suite is valid. A receiver MUST reject unoffered suites.

### 1.1 Envelope version and protocol generation

Three different numbers are easy to confuse. They are separate on purpose, and
the compatibility page (`docs/compatibility.toml`) is the release-facing summary
of the same facts.

| Concept | Value | What it means | Where it lives |
| --- | --- | --- | --- |
| Envelope version | `1` | The outer `Header.v` / `Envelope` wire layout. It has been `1` since v0.1.0 and did not change at v0.1.2 or for PQXDH. | `ENVELOPE_VERSION` in `core/src/envelope.rs` |
| Classic ciphersuite | `1` (`SYNA_CLASSIC_1`, `0x0001`) | The v1 suite: X25519, Ed25519, HKDF-SHA256, AES-256-GCM, SHA-256. | `SUITE_CLASSIC` in `core/src/envelope.rs` |
| PQXDH ciphersuite | `2` (`SYNA_HYBRID_1`, `0x0002`) | X25519 + ML-KEM-768 KEM, Ed25519 signatures. Capability-gated spike; not a default. | `SUITE_HYBRID` in `core/src/envelope.rs` |
| Reserved suite | `3` | Hybrid KEM plus ML-DSA-65 composite signatures. Rejected until implemented. | `SUITE_HYBRID_PQ_SIGNATURES` in `core/src/capability.rs` |
| Protocol generation | `v0.1.2` | A prekey/SPK behaviour boundary, not a new envelope. | `current_generation` in `docs/compatibility.toml` |
| Envelope v2 layout | opt-in | A second outer encoding whose inner header is sealed to the recipient's identity DH key. Requires `header-confidentiality`; never a default. `Header.v` stays `1`. | `EnvelopeV2` in `core/src/envelope.rs` |

The **v0.1.2 generation boundary** changed prekey semantics without changing the
envelope: relays began requiring signed prekey/profile updates, SPK-only
sessions gained the responder identity DH5 term, group wakeups moved to
`type=group`, and the backup manifest gained hashes. Envelope version `1` and
suite `1` are unchanged across every listed release. v0.1.0/v0.1.1 are the
`legacy` generation: wire-compatible with each other, only OPK sessions
compatible with v0.1.2+, and v0.1.1 is withdrawn for provenance reasons.

Do not describe the generation boundary as an envelope version bump. A new suite
is a new `suite` value under envelope `1`. An incompatible **replacement** for
the default wire layout is the only thing that may bump `ENVELOPE_VERSION`, and
that requires a new generation row in `docs/compatibility.toml`. MET-13 adds a
capability-negotiated **alternative** outer layout (§6.1). It leaves v1 bytes and
`Header.v` unchanged, is never selected by default, and a v1/v2 mismatch fails
closed, so it does not bump `ENVELOPE_VERSION`. The machine-readable block below
is checked against the source by `scripts/check-protocol-docs.py`:

<!-- BEGIN PROTOCOL-VERSIONS -->
envelope = 1
suite_classic = 1
generation = "v0.1.2"
<!-- END PROTOCOL-VERSIONS -->


## 2. Identity

An identity is an Ed25519 signing key plus a signed X25519 DH key. The separation avoids
conversion and keeps the self-certifying ID bound to the signing key.

```
IdentityDoc = {
  1: 1,                         ; version
  2: ik_sign: bstr .size 32,    ; Ed25519 public key
  3: ik_dh:   bstr .size 32,    ; X25519 public key
  4: device_id: uint,           ; 0 in v1
  5: display_name: tstr,        ; UTF-8, NFC, 1..50 scalar values, <=200 bytes,
                                ; no controls/bidi overrides
  6: avatar_id: bstr16 / null,  ; server-issued avatar reference (§8)
  7: avatar_hash: bstr32 / null, ; H(exact avatar bytes); null iff avatar_id is null
  8: profile_version: uint,     ; starts at 0; +1 per accepted profile update
  9: created_at: u64,
  10: sig: bstr .size 64        ; Ed25519 over keys 1..9
}
```

`idoc_bytes = canonical_cbor(IdentityDoc)`. The signature is:

```
sig = Ed25519.Sign(ik_sign,
        DS("Syna/v0.1/identity-doc", canonical_cbor(IdentityDoc without key 10)))
```

**Syna ID.** Let `raw = H(ik_sign)[0..16]`, and
`check = H(DS("Syna/v0.1/id-checksum", raw))[0..2]`. The 18-byte value `raw || check`
is encoded in lowercase Crockford base32 (`0-9 a-z` without `i l o u`) as 29 characters.
The last character carries 4 significant bits; its unused low bit MUST be zero. The
human form is `syna:xxxxx-xxxxx-xxxxx-xxxxx-xxxxx-xxxx` (groups of five, then four).
On the wire only `raw` (16 bytes) is used. A decoder MUST verify length, alphabet, the
pad bit, and the checksum before display.

**Verification.** A client receiving an identity document MUST (a) recompute `raw` from
`ik_sign` and compare it with the expected Syna ID, (b) verify `sig`, (c) reject
`device_id != 0` in v1, and (d) reject malformed names. A mismatch MUST fail closed. The
DH key is trusted only through the signed document.

### 2.1 Identity document v2 (PQ-04, capability-gated)

A v2 document adds an ML-DSA-65 (FIPS 204) public key and a second signature. It is
produced only when the `pq-signatures` capability is negotiated; `document()` keeps
producing v1 and nothing flips by default.

```
IdentityDocV2 = {
  1: 2,                          ; version
  2: ik_sign: bstr .size 32,     ; Ed25519 public key (unchanged Syna ID)
  3: ik_dh:   bstr .size 32,     ; X25519 public key
  4: device_id: uint,            ; 0
  5: display_name: tstr,         ; same rules as v1
  6: avatar_id: bstr16 / null,
  7: avatar_hash: bstr32 / null,
  8: profile_version: uint,
  9: created_at: u64,
  10: pq_pub: bstr .size 1952,   ; ML-DSA-65 public key
  11: pq_key_id: bstr .size 32,  ; SHA-256(pq_pub)
  12: sig: bstr .size 64,        ; Ed25519 over keys 1..11
  13: pq_sig: bstr .size 3309    ; ML-DSA-65 over keys 1..11
}
sig    = Ed25519.Sign(ik_sign,
           DS("Syna/v0.1/identity-doc-v2", canonical_cbor(keys 1..11)))
pq_sig = ML-DSA-65.Sign(pq_priv,
           DS("Syna/v0.1/identity-doc-v2-pq", canonical_cbor(keys 1..11)))
```

Both signed payloads are **identical** and name both public keys: `ik_sign` at key 2 and
`pq_pub` (plus `pq_key_id`) at keys 10/11. Therefore:

- removing key 12 or key 13 is rejected (both signatures are required);
- replacing `pq_pub` invalidates the Ed25519 signature even if `pq_key_id` is recomputed,
  and replacing `ik_sign` invalidates the ML-DSA signature;
- the Syna ID is still `H(ik_sign)[0..16]`, so IDs, safety numbers, and link identifiers
  do not change between v1 and v2 documents of the same identity;
- `pq_key_id` MUST equal `SHA-256(pq_pub)`; a mismatch is rejected before any signature
  check, so an attacker cannot rename a key on its own.

The ML-DSA-65 signing seed is derived from the Ed25519 seed with
`SHA-256(DS("Syna/v0.1/pq-identity-seed", ik_seed))`, so an existing identity gains the PQ
key without a new secret at rest. This does not make the PQ key independent of the
Ed25519 seed: it protects against a future quantum adversary forging the classical
signature, not against compromise of the device seed.

**Verification order (MUST).** (1) Decode canonical CBOR; reject unknown, duplicate, or
missing keys and any version other than 1 or 2. A v2 document is never reinterpreted as
v1: the version byte is read first, and v1's key 10 is a 64-byte signature whereas v2's
key 10 is the 1952-byte PQ public key. (2) For v2, check lengths, then recompute
`pq_key_id` and reject a mismatch. (3) Check `device_id = 0`, the name, and the avatar
pair. (4) Verify `sig` over DS("identity-doc-v2") for v2 or DS("identity-doc") for v1.
(5) For v2 verify `pq_sig` over DS("identity-doc-v2-pq"). (6) Recompute the Syna ID from
`ik_sign` and compare it with the expected ID. Failing any step fails closed.

**Compatibility and downgrade.** `verify()` accepts v1 and v2 (compatibility mode).
`verify_with_state(state)` carries a sticky per-peer state: a peer starts in
compatibility mode, is promoted after the first valid v2 document, and a later v1
document from that peer is rejected with `downgrade`. A caller that negotiated
`pq-signatures` starts in `required()` state and rejects v1 from the first document. A v1
document MUST NOT carry keys 10–13 in the v2 layout, and a v2 document MUST NOT omit its
PQ material; both are structural errors, not downgrades.

**QR / setup-link budget.** Measured by `core/tests/pq_signatures.rs`: a v1 document is
155 bytes and a v2 document is 5459 bytes, a growth of 5304 bytes (~5.2 KiB), almost all
of it the ML-DSA-65 public key (1952 B) and signature (3309 B). A version-40 QR code at
the lowest error-correction level holds 2953 binary bytes, so a v2 document cannot be
embedded in a QR code or setup link. The setup link carries only the Syna ID
(`syna:xxxxx-…`, 29 characters) plus the pinned server hints; after the scan the client
fetches the exact signed document from `GET /v1/profiles/{syna_id}` (or the prekey
bundle) and verifies it as above. Clients MUST NOT invent a shorter "PQ fingerprint" or
trust a link-provided PQ key before that fetch.

**Profiles.** Display name, avatar ID/hash, and profile version are signed by the identity
key. `profile_version` starts at 0 at registration, and each accepted `PUT /v1/profile`
MUST carry exactly the previous version + 1 and a later `created_at`; clients keep the
highest version and ignore rollback for display. The avatar fields are both null or both
non-null: `avatar_id` is the server-issued §8 avatar reference and `avatar_hash` is
`H(exact image bytes)`. At registration the identity has no server-issued avatar yet, so
the initial document MUST have both avatar fields null; an avatar is uploaded after
registration and referenced by `PUT /v1/profile`. The server MUST reject an update whose
avatar does not resolve to an avatar owned by the identity or whose hash does not match.
The server stores the exact signed `IdentityDoc` as server-visible metadata and serves it
at `GET /v1/profiles/{syna_id}`; it MUST NOT rewrite the signed bytes. Names are not unique
and MUST NOT be used for authorization. Display names and avatars are signed but not
confidential in v1: the server stores the identity document and may display them. They
are server-visible metadata, and the signature prevents forgery, not server read access.
The server MUST NOT use names as identifiers or log them by default.

**No identity-key rotation in v1.** A Syna ID commits to one identity signing key for its
lifetime. v1 has no key-change, key-rotation, or same-ID re-registration flow. A reinstall
or wipe without recovery creates a new identity key and therefore a new Syna ID; contacts
must add and verify the new ID. Because the ID commits to `ik_sign`, a document with a
different `ik_sign` for the same ID is invalid and MUST be treated as an attack, not a key
update. Clients MUST NOT offer a "same contact, new key" flow. Because there is no key
change to log and the ID already commits to the key, v1 does not ship an AKD/Merkle key
directory; see `docs/security/key-transparency.md` for the scope decision, residual risks,
and the rotation/multi-device/federation triggers that would reopen it.

**Safety number.** `H(DS("Syna/v0.1/safety",
canonical_cbor(sorted([(id_a, ik_a), (id_b, ik_b)]))))`, shown as 12 groups of five
decimal digits for out-of-band comparison. A `syna://verify` link MAY carry identity
hints, but the client MUST compute the safety number locally from the verified identity
keys and compare it out of band. It MUST NOT trust a link-provided safety number or an
`n` parameter. A custom URL scheme can be claimed by another app, so link handling is a
convenience and never a security boundary. The number depends only on the two Ed25519
signing keys, so v1 and v2 documents for one identity produce the same value
(`safety::safety_number_for_documents`); display name, avatar, profile version, and the
ML-DSA-65 key are excluded.

**Identity continuity pin.** A client SHOULD store the last verified identity document
for each contact and check every later fetch against it (`identity_pin::PinnedIdentity`).
The same Syna ID with different signing or DH key material is an attack, not a key
update. Two different valid documents with the same `profile_version` are an
equivocation, and an older `profile_version` is a rollback; both MUST fail closed or be
ignored. A higher `profile_version` with unchanged keys is a profile update, and a v2
document replacing a v1 document with unchanged profile metadata is the PQ upgrade. A
v1 document after a v2 document is a downgrade and MUST be rejected. This check is
client-local: it detects inconsistency seen by one client, not a relay that shows every
client a stable view.

**Device key in v1.** v1 uses one device: `device_id = 0`, and the device key is the
identity signing key `ik_sign`. There is no separate device certificate or device signing
key. The server's device row is a future-compatible mirror only. Auth signatures,
`PreKeyBundle.device_id`, and all prekey signatures use `device_id = 0` and `ik_sign`.
Future multi-device device certificates are post-v1 and are not a v1 or v1.1 feature.

## 3. Prekeys

```
SignedPreKey = {
  1: id: u32, 2: pub: bstr .size 32, 3: created_at: u64,
  4: expires_at: u64, 5: sig: bstr .size 64
}
OneTimePreKey = { 1: id: u32, 2: pub: bstr .size 32, 3: sig: bstr .size 64 }
PreKeyBundle = {
  1: version: 1, 2: syna_id: bstr .size 16, 3: device_id: u16,
  4: identity_doc: bstr, 5: spk: SignedPreKey,
  6: opk: OneTimePreKey / null, 7: server_id: bstr .size 16
}
```

Signatures:

```
spk.sig = Ed25519.Sign(ik_sign, DS("Syna/v0.1/spk",
  canonical_cbor({syna_id, device_id, id, pub, created_at, expires_at})))
opk.sig = Ed25519.Sign(ik_sign, DS("Syna/v0.1/opk",
  canonical_cbor({syna_id, device_id, id, pub})))
```

A bundle is valid only if the ID matches `ik_sign`, the identity document verifies, both
prekey signatures verify, the SPK is unexpired (5-minute skew allowed), IDs are non-zero,
and `server_id` matches the pinned server. SPK IDs and OPK IDs MUST NOT be reused. In v1,
`device_id` MUST be 0 and the device key is `ik_sign`; a server that returns a non-zero
device in a v1 bundle is faulty.

### 3.1 PQXDH prekey bundle v2 (additive)

Version 2 keeps keys 1-7 byte-for-byte identical and adds a signed ML-KEM-768
encapsulation key plus an optional one-time PQ prekey:

```
PqSignedPreKey = {
  1: id: u32, 2: ek: bstr .size 1184, 3: created_at: u64,
  4: expires_at: u64, 5: sig: bstr .size 64
}
PqOneTimePreKey = { 1: id: u32, 2: ek: bstr .size 1184, 3: sig: bstr .size 64 }
PreKeyBundleV2 = {
  1: version: 2,
  2: syna_id: bstr .size 16, 3: device_id: u16,
  4: identity_doc: bstr, 5: spk: SignedPreKey,
  6: opk: OneTimePreKey / null, 7: server_id: bstr .size 16,
  8: pq_spk: PqSignedPreKey,
  9: pq_opk: PqOneTimePreKey / null
}
```

Signatures bind the KEM key to the Syna ID and device:

```
pqspk.sig = Ed25519.Sign(ik_sign, DS("Syna/v0.1/pqspk",
  canonical_cbor({1: syna_id, 2: device_id, 3: id,
                  4: ek, 5: created_at, 6: expires_at})))
pqopk.sig = Ed25519.Sign(ik_sign, DS("Syna/v0.1/pqopk",
  canonical_cbor({1: syna_id, 2: device_id, 3: id, 4: ek})))
```

Rules:

- A v1 bundle MUST omit keys 8 and 9. A v1 decoder rejects `version = 2` before
  reading any other field, so an old client fails closed with
  `unsupported_version`; it never interprets the PQ keys as classical material.
- A v2 bundle MUST carry key 8. Key 9 is optional. `device_id` remains `0`;
  PQXDH does not introduce multi-device.
- The PQ signed prekey uses the same 5-minute clock skew and pathological
  validity bound as the classical SPK. It is the **last resort**: the initiator
  uses the one-time PQ prekey when key 9 is present, otherwise the signed PQ
  prekey.
- PQ signed and one-time prekey ids share one field in the handshake, so their
  id spaces are disjoint: signed ids have bit 31 clear; one-time ids have bit 31
  set (`PQ_ONE_TIME_PREKEY_ID_FLAG = 0x8000_0000`). A verifier rejects a signed
  id with the bit set, a one-time id without it, and any wrong-length KEM key.
- ML-KEM-768 sizes are fixed by FIPS 203: `ek = 1184` bytes,
  `ciphertext = 1088` bytes, `shared secret = 32` bytes, seed (`d || z`) = 64
  bytes.
- **Server ordering and storage (PQ-03).** The relay accepts, stores, and
  serves v2 bundles additively; v1 uploads and fetches are byte-for-byte
  unchanged. A v2 bundle is stored with its PQSPK but **without** inline
  one-time prekeys: classical and PQ OPKs live only in relay-side claim pools,
  so a relay rollback that serves the stored bytes verbatim still yields a
  valid PQSPK-only v2 bundle and can never repeat an OPK. The relay advertises
  `pqxdh` in `GET /v1/server` because it can now serve v2. Deploy the relay
  before clients that upload v2. A live drill shows that an older v1-only
  **binary** cannot open a database that has run the current migrations
  (`no such column: sender_id`); roll back by restoring the pre-upgrade backup,
  not by pointing v0.1.2 at the newer database. A current relay retains v1
  bundles for v1 peers throughout. See [server.md](server.md) for the API and
  rollout.

**Rotation and consumption.** The SPK rotates every 7 days; the client should publish a
fresh signed prekey when the relay reports `spk_rotation_due`, and the relay keeps only the
current SPK per identity (it never accumulates old SPK rows). An SPK is accepted with up
to 5 minutes of clock skew around `created_at`/`expires_at`, and a claimed validity longer
than 90 days is rejected so a mis-signed key cannot become an unbounded retention path.
The client publishes a batch of OPKs (the 0.1.7 client sends one inside the bundle; the
additive `one_time_prekeys` batch carries up to 200). The server stores at most 200 unused
OPKs per device, stamps them with a 90-day expiry, and atomically selects and deletes one
OPK per fetch; a lost response loses that OPK, which is acceptable. The client replenishes
when the server reports fewer than 20 (`remaining_opks` / `replenish`). A server MUST NOT
return an OPK twice and MUST NOT make a claimed OPK id claimable again. Prekey fetch
requires authentication and is rate-limited per requester/target to reduce OPK-draining
denial of service (Proposed: 3 fetches per pair per day). An unauthenticated fetch is
rejected with `401 unauthenticated`.

The same rules apply to the v2 PQ-OPK pool: at most 200 unused PQ-OPKs per device, a
90-day unused TTL, one atomic claim per fetch, and a claim watermark that makes a
claimed id permanently unclaimable. The client refills the PQ pool with the additive
`pq_one_time_prekeys` batch (up to 200 per request) and replenishes when
`remaining_pq_opks` drops below 20 (`pq_replenish`). The PQSPK rotates like the
classical SPK and is the last resort when the PQ pool is empty; the relay keeps only
the current PQSPK.

If no OPK exists, the server returns `opk: null` plus `remaining_opks: 0`. SPK-only
initiation omits DH3/DH4 but MUST include DH5 (the responder identity DH), so
signed-prekey compromise alone does not reveal the session key. SPK-only still gives weaker
post-compromise protection than a session with a one-time prekey. Local policy MAY require
an OPK and fail with `prekey_unavailable`; if it does, the caller MUST NOT downgrade
silently. A caller can ask the relay to enforce this with `GET /v1/keys/{id}?require_opk=true`,
which fails closed with `409 prekey_unavailable` instead of returning `opk: null`. A lost
prekey response loses that OPK; the initiator MUST NOT retry in a tight loop.

### 3.2 Size and cost budget (PQ-09)

PQ adds bytes in three places, all bounded by `core/tests/pq_budget.rs`:

| Part | Size | Bound |
| --- | --- | --- |
| ML-KEM-768 encapsulation key (`ek`) | 1184 B | pinned FIPS 203 length |
| ML-KEM-768 ciphertext (`ct`) | 1088 B | pinned FIPS 203 length |
| Shared secret | 32 B | pinned |
| v2 bundle worst case (v1 material + PQSPK + one PQ-OPK + signatures) | < 8 KiB | hard test bound |
| Dual-signed v2 prekeys (four ML-DSA-65 signatures) | +13 KiB | relay body limit only; not in a QR |
| v2 identity document (PQ public key + signature) | 5459 B (+5304 B over v1) | exceeds a 2953 B QR; fetch after scan |
| Handshake header growth (`pq_prekey_id` + `pq_ciphertext`) | ~1.1 KiB | 2 KiB hard test bound |

The relay's existing 64 KiB bundle cap is far above the v2 worst case. Measured
on 2026-12-12 on the development host: ML-KEM-768 encaps+decaps completes 100
rounds in ~347 ms (~3.5 ms per round for the pair, debug build). That is a
desktop number, not a phone number; the battery and low-end-device measurement
remains part of PQ-09 and is not claimed. The KEM cost is paid once per session
initiation, not per message; the ratchet stays classical (X25519) after
establishment. PQ-07 bounds how long that state is used but does not add a PQ
ratchet.

### 3.3 Dual-signed prekeys and update transcripts (PQ-04)

When the `pq-signatures` capability is negotiated and the identity document is v2, every
prekey carries a second ML-DSA-65 signature in one additional field. The v1 fields keep
their numbers:

| Object | v2 field | Length |
| --- | --- | --- |
| `SignedPreKey` (v1 keys 1..5) | `6: pq_sig` | 3309 |
| `OneTimePreKey` (v1 keys 1..3) | `4: pq_sig` | 3309 |
| `PqSignedPreKey` (v1 keys 1..5) | `6: pq_sig` | 3309 |
| `PqOneTimePreKey` (v1 keys 1..3) | `4: pq_sig` | 3309 |

The dual-signed transcript is a new payload (both signatures cover it, with different
domain labels) that adds the Ed25519 identity key and `pq_key_id` to the v1 fields:

```
SPK-v2 payload  = {1: syna_id, 2: device_id, 3: id, 4: pub, 5: created_at,
                   6: expires_at, 7: ik_sign, 8: pq_key_id}
OPK-v2 payload  = {1: syna_id, 2: device_id, 3: id, 4: pub, 5: ik_sign, 6: pq_key_id}
PQSPK-v2 payload= SPK-v2 payload with 4: ek
PQOPK-v2 payload= OPK-v2 payload with 4: ek

sig    = Ed25519.Sign(ik_sign, DS("Syna/v0.1/<spk|opk|pqspk|pqopk>-v2", payload))
pq_sig = ML-DSA-65.Sign(pq_priv, DS("Syna/v0.1/<spk|opk|pqspk|pqopk>-v2-pq", payload))
```

Rules:

- Dual-signed prekeys are allowed only in a `PreKeyBundle` v2. The encoder rejects a v1
  bundle whose prekeys carry a PQ signature, so a v1-only decoder never sees an unknown
  field and v1 bundles stay byte-for-byte unchanged.
- If the bundle's identity document is v2, every prekey MUST carry `pq_sig` and both
  signatures MUST verify. A v2 identity with a v1-signed prekey is rejected
  (`missing_pq_signature`), never accepted as a downgrade.
- If the document is v1, a prekey that carries `pq_sig` is rejected
  (`pq_signature_not_allowed`); a v1 identity cannot pretend to be v2.
- Once a peer's v2 bundle has been accepted, a later v1 bundle from that peer is rejected
  by the sticky `PqSignatureState` (`downgrade`).
- The prekey/profile **update transcript** has a v2 form with keys `8: ik_sign` and
  `9: pq_key_id` added to the v1 keys 1..7, signed with `DS("prekey-update-v2")` and
  `DS("prekey-update-v2-pq")`. `PUT /v1/devices/0/prekeys` carries the Ed25519 signature in
  `signature` and the ML-DSA-65 signature in the additive `signature_pq` hex field
  (6618 hex characters). The relay **requires** the dual transcript when the uploaded
  identity document is v2, and refuses a v1-only transcript from a device that already
  published v2 (`401 invalid_prekey_signature`), so the upgrade is sticky on the upload
  path too. A v1 device omits `signature_pq` and its wire bytes are unchanged.
- **Relay pooled signatures (PQ-04).** `one_time_prekeys`, `pq_one_time_prekeys`, and the
  `pq_signed_prekeys` mirror carry a nullable `pq_signature` column. The relay stores the
  ML-DSA-65 signature with every dual-signed key and returns it in the v2 bundle, so a
  served PQ-OPK verifies instead of failing closed. A NULL column means a v1-signed row,
  which is only ever served in the classical view below.

**Dual-document serving (PQ-04).** A v2 identity is not served to a client that did not
negotiate `pq-signatures`. `GET /v1/keys/{id}` and `GET /v1/server/profile` read the
client's offer from the additive `X-Syna-Capabilities` request header. A client that
offers `pq-signatures` receives the stored v2 bundle and the v2 profile; any other client
receives the exact v1 response it received before PQ-04. When an identity upgrades from
v1 to v2, the relay retains its last v1 bundle (`identity_v1_bundles`) and serves that
classical view, with only v1-signed pooled keys, to non-negotiating clients. If the
identity was v2 from its first admission there is no classical view and the relay fails
closed with `409 pq_signatures_required` rather than handing a v1 client a v2 document it
cannot parse.

**Rollout.** The relay must accept and store dual-signed v2 bundles before clients send
them, exactly like PQ-03. The relay parses prekeys with the core types, so deploying the
matching relay build is required; an old relay rejects the new prekey field as
`unknown_field` rather than silently dropping the signature. The FFI exposes v2 identity,
prekey, profile, and hello verification and stores both identity documents. The Android
client keeps the v1 path for a relay that does not advertise `pqxdh`/`pq-signatures`, and
switches to v2 creation and publication only after that advertisement, so no wire default
moves for an old relay or an old peer.

### 3.4 Android client: v2 publish, refill, and use (PQ-02/PQ-03/PQ-04)

A client publishes v2 only after `GET /v1/server` advertises both `pqxdh` and
`pq-signatures`. The decision is sticky per relay: once a v2 bundle was
published, a relay that stops advertising `pqxdh` is not silently downgraded —
the client keeps the v2 material and a failure to serve it is visible.

**Generation and storage.** On admission and on refresh, the client asks the
FFI for `create_prekeys_v2`: the composite identity document, a dual-signed
classical SPK, a dual-signed ML-KEM-768 PQSPK, and a batch of 20 dual-signed
PQ-OPKs (`PQ_OPK_BATCH_SIZE` in `PqxdhPrekeys.kt`). The PQSPK seed and every
PQ-OPK (id, seed, and exact public record) are stored beside the v1 material.
The v1 bundle stays for relays that never advertise `pqxdh`. A v2 bundle does
not carry a new classical one-time prekey; an upgrade keeps the already-pooled
classical OPK and its stored secret, and the KEM contribution plus the
documented SPK-only `DH5` covers the session.

**Upload.** `PUT /v1/devices/0/prekeys` carries the v2 bundle, the ML-DSA-65
`signature_pq` over the v2 update transcript (`prekey-update-v2` /
`prekey-update-v2-pq`), and the additive `pq_one_time_prekeys` batch. A staged
upload is retried with the exact same bundle and secrets after a crash or a
lost `204`, so an SPK/PQSPK id is never reused.

**Rotation and refill.** The classical SPK and PQSPK rotate together on the
7-day schedule (or when the classical one-time key is consumed). The PQ pool
is refilled without rotating the SPKs when the locally stored unused PQ-OPKs
drop below `remaining_pq_opks`/`pq_replenish`'s threshold (20). The relay's
fields describe the fetched peer's pool; fetching the client's own bundle would
claim and waste a key, so the same threshold is applied to the local unused
set. Bundle responses also expose `spk_rotation_due`.

**Use.** A fetched bundle is verified with `verify_prekey_bundle_v2` under the
sticky per-peer rule. A v2 bundle initiates with `initiate_pqxdh_session`
(classic SESSION_INIT, suite 2) or `initiate_session_v2`
(header-confidential), and the peer capability string names `pqxdh`. A v1
bundle uses the classic path. A peer that already showed a v2 artifact cannot
be downgraded to v1, and a suite-2 session is never replaced by suite 1. On
accept, the client resolves the named classical/PQ one-time prekey by id and
uses the stored public record when the relay served a pooled key; the consumed
PQ secret is removed. Settings → Security shows the live session suite beside
the relay identity line.

## 4. 1:1 handshake

Roles: **A** is initiator, **B** is responder. The construction is X3DH-like; the
transcript, labels, fields, and state machine below are Syna's own.

```
A                                      B
|-- GET /v1/keys/{id_B} -------------->|
|<-- PreKeyBundle (SPK, optional OPK) --|
|-- SESSION_INIT (AEAD under SK) ------>|
|-- RATCHET n=0 (RK_A0) --------------->|
|<-- RATCHET (new DH RK_B0) ------------|
```

**DH calculations.** All X25519 outputs are checked for all-zero and rejected.

| DH | Initiator A computes | Responder B computes |
|---|---|---|
| DH1 | `X25519(EK_A_priv, SPK_B_pub)` | `X25519(SPK_B_priv, EK_A_pub)` |
| DH2 | `X25519(IK_A_dh_priv, SPK_B_pub)` | `X25519(SPK_B_priv, IK_A_dh_pub)` |
| DH3 (if OPK) | `X25519(EK_A_priv, OPK_B_pub)` | `X25519(OPK_B_priv, EK_A_pub)` |
| DH4 (if OPK) | `X25519(IK_A_dh_priv, OPK_B_pub)` | `X25519(OPK_B_priv, IK_A_dh_pub)` |
| DH5 (if no OPK) | `X25519(EK_A_priv, IK_B_dh_pub)` | `X25519(IK_B_dh_priv, EK_A_pub)` |

When no one-time prekey is available, A MUST append DH5 so that the responder's
identity DH still contributes to the session key. This preserves the stated
property that signed-prekey compromise alone does not reveal an SPK-only
session. A MUST fail closed with `prekey_unavailable` unless local policy
explicitly allows SPK-only; the default is false.

**Transcript.**

```
T = {
  1: "Syna/v0.1/init", 2: suite: u16,
  3: id_a: bstr16, 4: device_a: u16, 5: H(idoc_a): bstr32,
  6: id_b: bstr16, 7: device_b: u16, 8: H(idoc_b): bstr32,
  9: ek_a_pub: bstr32,
  10: spk_id: u32, 11: spk_pub: bstr32,
  12: opk_id: u32 / null, 13: opk_pub: bstr32 / null,
  14: server_id: bstr16,
  15: init_nonce: bstr32,
  16: rk_a0_pub: bstr32
}
TH_pre = H(DS("Syna/v0.1/transcript", canonical_cbor(T)))
```

**Key derivation.**

```
F    = 0xFF repeated 32 times
IKM  = F || DH1 || DH2 [ || DH3 || DH4 ]       ; with OPK
IKM  = F || DH1 || DH2 || DH5                  ; without OPK
salt = H(DS("Syna/v0.1/x3dh/salt", TH_pre))
PRK  = HKDF-Extract(salt, IKM)
SK   = HKDF-Expand(PRK, DS("Syna/v0.1/x3dh/sk", TH_pre), 32)
session_id = H(DS("Syna/v0.1/session-id", SK || TH_pre))[0..16]
```

**SESSION_INIT.** A generates `EK_A`, `RK_A0` (X25519), and a random 32-byte
`init_nonce`, builds `T`, and sends a type-1 envelope with `hdr.ses = session_id`,
`hdr.hs = {idoc, ek_pub, spk_id, opk_id/null, init_nonce, rk_pub}`, null group/`rh`
fields, `sig = null`, and `ct = AEAD(SK, nonce = HKDF-Expand(SK,
DS("Syna/v0.1/init-nonce", init_nonce), 12), padded InitPayload, AD =
DS("Syna/v0.1/envelope-aad", canonical_cbor(hdr)))`.

`InitPayload = {1: "Syna/v0.1/init-payload", 2: created_at: u64, 3: device_id: u16}`.
In v1 `device_id` is 0 and the device key is `ik_sign`. The public identity document in
`hs` lets B compute DH2 before decrypting. B MUST verify that `hs.idoc` hashes to `T[5]`,
that its Syna ID is `hdr.sid`, and that `hdr.ses` equals its computed session ID.

**First ratchet message.** A derives the initial sending chain:

```
(RK1, CK_A0) = KDF_RK(SK, X25519(RK_A0_priv, SPK_B_pub))
```

and sends a RATCHET envelope with `rh = {dh_pub: RK_A0_pub, pn: 0, n: 0}`. B derives the
same chain with `X25519(SPK_B_priv, RK_A0_pub)`. Initial ratchet state:
A: `send_ratchet_priv = RK_A0_priv`, `recv_ratchet_pub = SPK_B_pub`;
B: `recv_ratchet_pub = RK_A0_pub`, `send_ratchet_priv = SPK_B_priv` until its first send.
When B first sends, it generates `RK_B0` and computes
`(RK2, CK_B0) = KDF_RK(RK1, X25519(RK_B0_priv, RK_A0_pub))`; its header is
`{dh_pub: RK_B0_pub, pn: 0, n: 0}`. A receiving this performs a DH ratchet and generates
its next sending key. Either side may send first after init.

**Failure cases.** A responder MUST reject without state change on ID mismatch, bad
identity/prekey signature, expired SPK, unsupported version/suite, non-canonical CBOR,
AEAD failure, or `session_id` mismatch. If the SPK private key is missing, B drops the
message; A times out, re-fetches, and starts a new handshake with fresh EK/`init_nonce`,
never reusing SK. A retransmitted SESSION_INIT MUST be byte-identical to the original,
including `ct`; a duplicate with the same `session_id` and identical bytes is idempotent,
while the same IDs with different bytes or a different transcript are a conflict.

### 4.1 PQXDH v2 handshake (capability-gated spike)

This is **not** a default. A v2 session is initiated only when:

1. the responder's fetched bundle is v2,
2. this build implements PQXDH (`core/src/pq.rs::supported()`), and
3. the peer advertised the `pqxdh` capability, so the negotiated intersection
   contains `CAPABILITY_PQXDH`.

A v2 bundle without the peer capability is an error, not a fallback. A v1 bundle
always uses the classic path. An explicit caller override
(`initiate_negotiated(..., allow_legacy_override = true)`) is the only way to
use suite 1 with a v2 bundle, and it is visible in the returned session.

**KEM and IKM.** With `(pq_ek, pq_dk)` from the responder's PQ prekey:

```
(pq_ct, ss) = ML-KEM-768.Encaps(pq_ek)
IKM = F || DH1 || DH2 || DH3 || [ || DH4 ] || ss
F   = 0xFF repeated 32 times
```

`DH1..DH4` are exactly the classical v1 values in §4 (same order, same
SPK-only `DH5` term at the DH3 position when no OPK is present). `ss` is 32
bytes appended after the DH terms. ML-KEM decapsulation uses implicit
rejection; a substituted ciphertext therefore yields a different `ss`, a
different transcript/session id, and an AEAD failure.

**Transcript.** `T_v2` is canonical CBOR:

```
T_v2 = {
  1:  "Syna/v2/pqxdh/init",
  2:  suite = 2,
  3:  id_a: bstr16, 4: device_a: u16, 5: idoc_a.version: u64,
  6:  H(idoc_a): bstr32,
  7:  id_b: bstr16, 8: device_b: u16, 9: idoc_b.version: u64,
  10: H(idoc_b): bstr32,
  11: ek_a_pub: bstr32,
  12: spk_id: u32, 13: spk_pub: bstr32,
  14: opk_id: u32 / null, 15: opk_pub: bstr32 / null,
  16: server_id: bstr16, 17: init_nonce: bstr32, 18: rk_a0_pub: bstr32,
  19: bundle_version = 2,
  20: pqspk_id: u32,
  21: H(pqspk_ek): bstr32,
  22: pq_prekey_id: u32,          ; OPK id when used, else pqspk_id
  23: H(pq_prekey_ek): bstr32,    ; the ek actually encapsulated to
  24: H(pq_ct): bstr32
}
TH = H(DS("Syna/v0.1/transcript", canonical_cbor(T_v2)))
```

Both KEM public keys and the ciphertext are hashed into the transcript, and the
ciphertext is also inside the envelope header AAD. Substituting either KEM key
also breaks the Ed25519 signature over `pqspk`/`pqopk` (the signature binds
`syna_id`, `device_id`, id, `ek`, and lifetime).

**Key derivation.** The v2 schedule does not reuse the v1 salt label:

```
PRK = HKDF-Extract(salt = TH, IKM)
SK  = HKDF-Expand(PRK, info = "Syna/v2/pqxdh/sk" || TH, 32)
session_id = H(DS("Syna/v0.1/session-id", SK || TH))[0..16]
```

**SESSION_INIT v2.** The envelope has `suite = 2`, `t = 1`, the same `hdr.ses`,
`hdr.hs` keys 1-6, and the additive handshake fields:

```
HandshakeHeader keys 7: pq_prekey_id: u32
                    8: pq_ciphertext: bstr .size 1088
```

The AEAD is `AES-256-GCM(SK, nonce = HKDF-Expand(SK,
DS("Syna/v0.1/init-nonce", init_nonce), 12), AAD =
DS("Syna/v0.1/envelope-aad", canonical_cbor(hdr)))`, with

```
InitPayload_v2 = {1: "Syna/v2/init-payload", 2: created_at: u64,
                  3: device_id: u16, 4: bundle_version: 2}
```

The first ratchet message and all later messages for a v2 session carry
`suite = 2` and the same classical ratchet construction. A session is bound to
its suite for life: `encrypt` emits that suite and `decrypt` rejects another
one. A v2 session therefore never accepts a v1 envelope, and
`accept_replacing` rejects a v1 init while a v2 session exists.

**Test vectors.** `core/tests/data/mlkem768-fips203-kat.txt` contains official
NIST ACVP ML-KEM-768 FIPS 203 vectors (vsId 42: keyGen tcId 26, encapsulation
tcId 26, decapsulation tcId 86) plus a cross-implementation seed/encaps vector
checked byte-for-byte against OpenSSL 4.1.0, libcrux-ml-kem 0.0.10, and the
`ml-kem` 0.3.3 implementation used by core. `core/tests/pqxdh.rs` runs them plus
the v1/v2 matrix, tamper, exhaustion, and downgrade tests.
`core/src/pq_sig.rs` pins ML-DSA-65 keygen and deterministic signatures from a fixed
seed as known-answer tests; `core/tests/pq_signatures.rs` covers the composite identity,
prekey, profile, and hello strip/swap/downgrade cases and cross-verifies signatures with
aws-lc-rs 1.19.0 in both directions.

**What this does not provide.** PQXDH protects session establishment. The
Double-Ratchet-like root/chain ratchet is still classical, so a future quantum
adversary can derive later root keys after the first ratchet; PQXDH alone is
**not** PQ forward secrecy. Server PQ prekey storage (PQ-03) and the core
composite Ed25519 + ML-DSA-65 identity (PQ-04, §2.1 and §3.3) are implemented
and the Android client now publishes and uses v2 material (§3.4). Relay-side v2
profile/hello signing is PQ-05, and a PQ ratchet remains PQ-07/PQ-10. The
Android rekey path now carries suite 2 when the peer's bundle is v2.

### 4.2 Bounded session lifetime and explicit rekey (PQ-07)

PQXDH establishes a session; it does not stop a quantum adversary that later
compromises the classical root/chain state. The enforceable short-term control
is to bound how long one session is used and to re-establish it explicitly.

**Bounds.** `core/src/session.rs` exposes one pure policy
(`SessionLifetimePolicy::DEFAULT`, also as the constants `MAX_SESSION_AGE_MS`,
`MAX_SESSION_MESSAGES`, `MAX_SESSION_BYTES`):

| Bound | Value |
| --- | --- |
| Age | 30 days from the accepted SESSION_INIT timestamp |
| Ratchet steps | 10,000 (sent + received; receipts/typing count) |
| Plaintext | 8 GiB (sent + received) |

The counters are serialized with the ratchet state (session-state key 18).
`established_at_ms` is the SESSION_INIT timestamp, so both peers agree on the
age. A legacy serialized state without key 18 is stamped at its first new
operation; it is never treated as infinitely old. Once a session is over any
bound, `prepare_encrypt*` returns `SessionError::RekeyRequired` and the state is
unchanged. Decryption keeps working, so in-flight envelopes are not lost; the
send path must rekey rather than silently continue. The client can call
`Session::rekey_required(now_ms)` before a send to surface the prompt.

**Rekey.** A rekey is a fresh X3DH/PQXDH SESSION_INIT between the same peers,
not a custom KEM ratchet. It carries the additive, authenticated marker

```
HandshakeHeader key 9: rekey: 1        ; absent (false) on an ordinary init
```

The whole header is the AEAD associated data, so flipping the marker changes
the AAD and fails authentication; a normal init cannot be reinterpreted as a
rekey, and a rekey cannot be stripped. The marker is emitted only when
`CAPABILITY_SESSION_REKEY` was negotiated, so an older decoder is never sent a
field it would reject as unknown.

- Classic session, v1 bundle: `initiate_rekey` produces a suite-1 init with the
  marker; the responder calls `accept_rekey`.
- Classic session, v2 bundle + `pqxdh`: `initiate_rekey` upgrades to suite 2;
  the responder calls `accept_rekey_pqxdh`.
- Suite-2 session: only suite 2 is accepted. A v1 bundle, a missing `pqxdh`
  capability, or a suite-1 rekey init is rejected with
  `SessionError::DowngradeRejected`. The client MUST show a warning and require
  an explicit decision rather than fall back to classic.
- A peer that does not advertise `session-rekey` is rejected with
  `SessionError::RekeyNotNegotiated`, and an unmarked init on the rekey accept
  path is rejected with `SessionError::RekeyMarkerMissing`.

The new session has a new `session_id`; the old session is retained only for
the in-flight grace window and then dropped. `SessionState` and the X25519
ratchet key zeroize on drop (PRO-03). New traffic is unreadable by the old
session (`PartyMismatch`), while old-session skipped keys keep working if the
caller deliberately keeps it for delayed messages. Ordering and the
skipped-key cache are otherwise the ordinary ratchet rules from §5.

**Client behaviour (FFI/Android).** The FFI exposes the bound and both rekey
directions:

- `session_lifetime_policy()` and `RatchetSession.rekey_required(now_ms)` /
  `RatchetSession.lifetime()` surface the policy without duplicating it in
  Kotlin. `prepare_encrypt*` maps the core bound to `FfiError.RekeyRequired`.
- `initiate_rekey_session(..., peer_capabilities, existing_session_state)`
  returns a marked SESSION_INIT and the fresh session.
  `accept_rekey_session` and `accept_rekey_pqxdh_session` accept the classic and
  suite-2 replacement paths. Rekey-specific failures stay typed:
  `RekeyNotNegotiated`, `RekeyMarkerMissing`, `DowngradeRejected`, plus
  `InitReplay`/`StaleInit` for idempotent duplicates.

The Android client drives the state machine as follows:

1. When `prepareEncrypt` returns `RekeyRequired`, it fetches and verifies the
   peer's current bundle, persists the message, sends the marked SESSION_INIT,
   replaces the stored session, and encrypts the queued message with the new
   session. The relay delivers the init before the message.
2. On the accept side it accepts a marked init only when the `session-rekey`
   capability is negotiated and the marker is valid. A duplicate rekey (same
   session ID) or a replayed/stale init is ignored idempotently. An unmarked
   init is rejected. A suite-2 init is never downgraded to classic; a build
   that cannot decapsulate it leaves the existing session in place rather than
   replacing it with one it cannot complete.
3. The old session is dropped and its `SessionState`/X25519 ratchet key
   zeroize. New traffic is unreadable by the old session.
4. The UI shows a non-alarming "Session refreshed." notice after a
   successful rekey. If the peer cannot rekey, the session stays decrypt-only
   and the client shows a clear warning that new messages wait until the
   contact updates. Neither message claims PQ forward secrecy.

This build stores only classical (v1) prekeys, so the Android client rekeys
suite 1 today; the suite-2 FFI path is covered by tests but is not reachable
until PQ prekey storage is wired.

**What rekeying provides.** Rekeying with fresh X25519 ephemeral keys, a fresh ML-KEM
encapsulation, and fresh root/chain keys bounds the exposure window of a
compromised session to at most the policy above. A compromise of the new
session's root state still exposes that session, and the root ratchet remains
classical, so this is **not** PQ forward secrecy. A true KEM ratchet
(SPQR/Triple-Ratchet-style) remains future work and would replace this bound,
not just shorten it.

## 5. Ratchet

The ratchet is Double Ratchet-like, with Syna's own KDF labels, header, and bounds.

```
KDF_RK(RK, dh_out) ->
  okm = HKDF-SHA256(salt=RK, ikm=dh_out,
                    info=DS("Syna/v0.1/ratchet/root", ""), L=64)
  RK' = okm[0..32]; CK = okm[32..64]

KDF_CK(CK) ->
  MK    = HMAC-SHA256(CK, 0x01)
  CK'   = HMAC-SHA256(CK, 0x02)
  nonce = HMAC-SHA256(CK, 0x03)[0..12]
  return (MK, CK', nonce)
```

`MK` (32 bytes) is the AEAD key; the nonce is unique because each `CK` is used once.
`RatchetHeader = {1: dh_pub: bstr32, 2: pn: u32, 3: n: u32}`. The AAD is the canonical
envelope header (§6), binding `ses`, IDs, `mid`, timestamp, group fields, and `rh`.
`hdr.ses` MUST equal the session ID.

**State.**

```
SessionState {
  session_id[16], peer_id[16], peer_device, role,
  root_key[32], ratchet_epoch: u32,
  send_ck[32]?, send_n: u32, send_ratchet_priv[32], send_ratchet_pub[32],
  recv_ck[32]?, recv_n: u32, recv_ratchet_pub[32],
  previous_send_n: u32,
  skipped: Map<(session_id, ratchet_epoch, dh_pub, n), (MK, expires_at)>,
  used_ratchet_pubs: Set<bstr32>,
  accepted_init: {session_id: bstr16, init_nonce: bstr32, timestamp: u64}?,
  lifetime: {established_at_ms: u64, messages: u64, bytes: u64}?,
  seen_messages: Map<mid, env_hash>, bounded to 4096 entries (LRU)
}
```

`env_hash = H(canonical_cbor(hdr) || ct)` binds the entire envelope for duplicate
detection.

**Sending.** If no sending chain exists, generate a new ratchet keypair, compute
`(root, send_ck) = KDF_RK(root, DH(new_priv, recv_ratchet_pub))`, set
`previous_send_n = send_n`, `send_n = 0`, and publish the new `dh_pub`. For each message,
derive `(MK, next_ck, nonce) = KDF_CK(send_ck)`, replace `send_ck` with `next_ck`,
encrypt with `nonce` and the envelope-header AAD, increment `send_n`, and delete `MK`.
The header uses `pn = previous_send_n` and `n = send_n` before increment.

**Receiving.** On a RATCHET envelope:

1. If `mid` was seen, compare `env_hash` with the stored value. Only an identical
   envelope (header and ciphertext) returns a duplicate acknowledgement; the UI MUST NOT
   receive a duplicate. A different ciphertext or header under the same `mid` is a
   conflict and MUST be rejected without state change.
2. If `rh.dh_pub != recv_ratchet_pub` (or no receive chain), reject if `rh.dh_pub` is in
   `used_ratchet_pubs`; a ratchet public key is single-use per session. Then DH ratchet:
   reject if `rh.pn < recv_n`; otherwise store skipped keys in the current chain up to
   `rh.pn` (bounded) under the pre-ratchet `ratchet_epoch`, derive
   `(root, recv_ck) = KDF_RK(root, DH(send_ratchet_priv, rh.dh_pub))`,
   set `recv_ratchet_pub = rh.dh_pub`, increment `ratchet_epoch`, add `rh.dh_pub` to
   `used_ratchet_pubs`, and set `recv_n = 0`, then generate a new send ratchet, derive
   `(root, send_ck) = KDF_RK(root, DH(new_send_priv, rh.dh_pub))`, set
   `send_ratchet_pub`, `previous_send_n = send_n`, and `send_n = 0`.
3. If `rh.n < recv_n`, use and delete the stored skipped key for
   `(session_id, ratchet_epoch, rh.dh_pub, rh.n)`; if absent, reject as replay/too old.
4. If `rh.n > recv_n`, store keys for the gap under the current session and
   `ratchet_epoch`; reject if it exceeds `MAX_SKIP = 1000` or total skipped would exceed
   `MAX_TOTAL_SKIP = 2000`.
5. Decrypt, verify the tag, delete the key, set `recv_n = rh.n + 1`, and store
   `(mid, env_hash)` in the replay window.

Skipped keys expire after 30 days (Proposed) and are encrypted at rest. A DH ratchet
deletes the old receiving chain, expired/consumed skipped keys, and old root keys.
Out-of-order delivery is normal; skip overflow rejects the offending message and MUST NOT
grow memory without bound. A rejected message does not reset the session.

**Retransmission.** The outbox stores exact ciphertext and `mid` until the server
acknowledges. Retries send identical bytes, never re-encrypting with the same key; a
repeated `mid` with identical `ct` is treated as delivered. At-least-once delivery creates
no duplicate UI messages.

**Persist-before-send (FFI).** `RatchetSession::prepare_encrypt` and
`prepare_encrypt_kind` return both the canonical envelope and the complete
session snapshot after encryption. Callers MUST persist `next_state` (or replace
the stored session record atomically) before the network send. After a crash
between those steps, the retry MUST resend the returned envelope bytes; it must
not encrypt the payload again, which would reuse a chain step. The legacy FFI
`encrypt`/`encrypt_typing`/`encrypt_receipt`/`encrypt_group` methods are
deprecated for send paths because they discard the advanced state. The Android
outbox uses the prepared-state path.

**Session reset.** Reset only on explicit user action or an unrecoverable local state
error. Three consecutive AEAD failures with valid framing MUST NOT trigger an automatic
reset: the server can induce them, so the client marks the session suspect and surfaces a
user-confirmed, rate-limited re-handshake. There is no peer-request reset in v1. A new
handshake creates a new `session_id`; the old session is retained for the in-flight grace
window (bounded by the age/message policy in §4.2) and new sends use the new session.
Unknown `ses` is rejected. SK, root, and chain keys are never reused; lost local state
requires a new handshake. A session that reaches its lifetime bound refuses new
encryption with `RekeyRequired`; the client rekeys explicitly (§4.2) rather than
continuing past the bound.

**Accepted-init replay.** A session retains the `session_id`, `init_nonce`, and envelope
timestamp of the SESSION_INIT that created it (serialized session-state key 16). An
incoming init whose `session_id`/nonce was already accepted is a replay, and one whose
timestamp is older than the accepted init is stale; both MUST be rejected without changing
the advanced ratchet. A genuinely newer init replaces an existing session only through
`session::accept_replacing`, which performs the replay/staleness check and requires an
explicit reset decision. The Android bridge sets that decision only for an init within a
two-minute freshness window and passes the existing serialized session; older inits are
rejected as stale/session-exists. `session::accept` is the first-use path. Legacy serialized
states without key 16 remain loadable and still reject an init carrying their own
`session_id`.

## 6. Envelope

```
Envelope = { 1: hdr: Header, 2: ct: bstr, 3: sig: bstr64 / null }

Header = {
  1: v: u16,                ; 0x0001 = v0.1
  2: t: u8,                 ; 1 init, 2 ratchet message, 3 receipt, 4 typing,
                            ; 5 reserved group-invite (v1.1)
  3: suite: u16,
  4: sid: bstr16,           ; sender Syna ID
  5: did: u16,              ; sender device (0 in v1)
  6: rid: bstr16,           ; recipient Syna ID
  7: rdid: u16,             ; recipient device (0 in v1)
  8: mid: bstr16,           ; random message ID
  9: ts: u64,
  10: gid: bstr16 / null,   ; group ID
  11: ge: u64 / null,       ; group epoch
  12: mh: bstr32 / null,    ; membership hash
  13: ses: bstr16 / null,   ; session ID
  14: rh: RatchetHeader / null,
  15: hs: HandshakeHeader / null
}

HandshakeHeader = {
  1: idoc: bstr, 2: ek_pub: bstr32, 3: spk_id: u32,
  4: opk_id: u32 / null, 5: init_nonce: bstr32, 6: rk_pub: bstr32,
  ; Additive PQXDH fields, present only on a suite-2 init:
  7: pq_prekey_id: u32,        ; absent in v1 headers
  8: pq_ciphertext: bstr .size 1088,
  ; Additive rekey marker, present only on an explicit rekey init (PQ-07):
  9: rekey: 1                 ; absent (implicitly false) otherwise
}
```

Rules: group fields are all null or all set. `rh` and `hs` are mutually exclusive; init
sets `hs`; ratchet/receipt/typing set `rh`; the reserved group-invite type sets neither.
Keys 7 and 8 are emitted only when present, so v1 `HandshakeHeader` bytes are unchanged;
a v1 decoder rejects them as unknown fields. `suite = 2` on an init requires both fields
and an exactly 1088-byte ciphertext; `suite = 1` forbids them. Key 9 is emitted only when
`rekey = 1`, so ordinary v1/v2 init bytes are unchanged; it is authenticated by the
envelope AAD and gated on the `session-rekey` capability (§4.2). `suite = 3` is reserved
and rejected.
`ses` is null only for the reserved group-invite type. In v1, `sig` MUST be null; a
non-null `sig` is valid only for the reserved type 5 (v1.1). `mid` MUST NOT be reused by a
sender for different plaintext. The server-visible idempotency key is `envelope_id` (§9),
not `mid`.

**M1 implementation note.** The shipped `Envelope`/`Header` decoder accepts a well-formed
non-null `sig` and the reserved type 5 when the structural rules pass. The v1 MUST-null
`sig` and MUST-reject-type-5 rules in this section are not enforced yet; this is a known
implementation gap.

### 6.1 Envelope v2: recipient-wrapped header (MET-13, capability-gated)

Envelope v2 is an **alternative outer encoding**, not a replacement and not a
default. A sender emits it only when both peers negotiated
`header-confidentiality` (bit 5). `Header.v` stays `1`: the sealed inner header
is the unchanged v1 `Header`, so the ratchet reads exactly the same fields after
the header is opened. A v1-only peer never receives v2, and a v1/v2 mismatch
fails closed.

```
routing = {
  1: mailbox: bstr16,      ; recipient Syna ID (relay routing)
  2: message_id: bstr16,   ; random per-envelope ID (idempotency)
  3: size_class: uint,     ; padding bucket for ciphertext, in bytes
  4: expires_at: uint      ; relay expiry hint, Unix ms; 0 = relay default
}
wrapped = {
  1: ephemeral_public: bstr32,
  2: nonce: bstr12,
  3: ciphertext_and_tag: bstr   ; padded Header under AES-256-GCM
}
EnvelopeV2 = { 1: routing, 2: wrapped, 3: ciphertext: bstr }
```

**Sealing.** The header plaintext is `canonical_cbor(Header)` followed by zero
padding and a four-byte big-endian `pad_len`, padded to the next multiple of 64
bytes. A fresh X25519 ephemeral key is generated per envelope:

```
ss  = X25519(ephemeral_sk, recipient_identity_dh_pk)
key = HKDF-SHA256(salt = none,
                  ikm  = ss,
                  info = DS("Syna/v0.1/envelope-header",
                            ephemeral_pk || recipient_identity_dh_pk),
                  32)
AAD = DS("Syna/v0.1/envelope-header-aad", canonical_cbor(routing))
wrapped.ciphertext_and_tag = AES-256-GCM(key, nonce, padded_header, AAD)
```

The AAD binds the routing prefix, so a relay cannot swap `mailbox`,
`message_id`, `size_class`, or `expires_at` between envelopes. Opening also
requires `decrypted_header.rid == routing.mailbox` and
`decrypted_header.mid == routing.message_id`; a mismatch is rejected. The body
AEAD is unchanged: `AAD = DS("Syna/v0.1/envelope-aad",
canonical_cbor(decrypted_header))`, so the body remains bound to the full header
and, transitively, to the routing prefix.

**Size class.** `size_class` is the smallest protocol padding bucket that holds
`ciphertext` (see `core/src/padding.rs`). A parser rejects a value that does not
equal the bucket for the ciphertext length, so the relay's quota class cannot be
inconsistent with the stored bytes. The header is padded per 64-byte class;
header length still reveals the coarse header class (a SESSION_INIT header is
larger than a ratchet header), which is recorded as residual metadata.

**Relay acceptance and storage.** The relay accepts either layout on
`POST /v1/envelopes` and detects it structurally (field 2 is a byte string for
v1, a map for v2). For v2 it validates only the routing prefix, the wrapper
framing, and the `size_class`/ciphertext agreement, checks
`routing.mailbox == mailbox_id`, and bounds a non-zero `expires_at` to the relay
retention window. It stores the original bytes unchanged and returns them
unchanged; it never opens the sealed header, re-encodes it, or logs it. The
per-envelope cap is 1 MiB + 2 KiB for v2 (the same 1 MiB body bucket plus a
bounded wrapper allowance) and 1 MiB for v1. Idempotency and quota still use the
authenticated uploader, but only through the keyed `sender_tag` column (MET-03);
the relay does not learn the in-envelope sender.

**Capability advertisement.** `GET /v1/server` lists `header-confidentiality`
only when the client offers it in `X-Syna-Capabilities`. A v1 client that does
not offer it receives the pre-MET-13 capability list byte for byte. The relay
still accepts v2 bytes from any authenticated uploader, so deployment order does
not drop messages.

**Size re-measurement (MET-05/MET-13).** The body stays on the same twelve
ciphertext buckets. The *stored envelope* size is the bucket plus the fixed
outer framing: 143 bytes for a v1 ratchet header and 145 bytes for v1 at
65,536 B and above (CBOR width step), versus 311/315 bytes for a v2 ratchet
envelope. The v2 wrapper therefore shifts every wire boundary by a constant
inside each width class; it does not add a new content class for ordinary
ratchets. `cargo test -p syna-core --test envelope_v2 padding_report_v2`
prints and pins the table, and `scripts/padding-report.sh` runs it with the MLS
report. A SESSION_INIT keeps its own larger 64-byte header class, as it already
did in v1.

**Receipts, typing, and rekey.** `Session::encrypt_kind_envelope_v2` seals
receipt and typing kinds with the same routing prefix, so their headers are
opaque too. `initiate_rekey_envelope_v2`/`accept_rekey_envelope_v2` keep a v2
session v2 across a bounded-lifetime rekey; a v1 session never accepts a v2
rekey through that path, and a v2 session never emits a v1 rekey.

**Capability and downgrade rules.**

- `initiate_envelope_v2` and `accept_envelope_v2` require
  `CAPABILITY_HEADER_CONFIDENTIALITY`; without it they fail with
  `header-confidentiality is not negotiated` and do not fall back to v1.
- A v2 session (`Session::header_confidentiality() == true`) accepts only
  `EnvelopeV2` and emits only v2. A v1 session accepts only `Envelope` and
  emits only v1. Either mismatch is `EnvelopeVersionMismatch`.
- A v2 envelope does not parse as a v1 `Envelope` (the outer shape differs), and
  a v1 envelope does not parse as `EnvelopeV2`. Re-encoding one as the other is
  rejected.
- The setting is fixed at session creation and serialized with the ratchet
  state (session-state key 19, additive; v1 state bytes are unchanged). There is
  no per-message toggle.
- The relay MUST NOT downgrade or rewrite a v2 envelope. A stripped capability
  is detectable only by the peer checkpoint/gossip controls; the core refuses
  the downgrade at the session boundary in the meantime. The Android client
  keeps a sticky per-relay upgrade marker: once a v2 session exists, a relay
  that stops advertising the capability fails a new session closed with a
  visible warning instead of silently using v1.

**What the relay still sees.** Recipient mailbox, the opaque random
`message_id`, the ciphertext size class, `expires_at`, receive timing, and the
connection IP. It does **not** see the sender or recipient device, timestamp,
session ID, ratchet public key/counters, group fields, or message kind from the
header. The body and header are both unreadable. Header wrapping uses the
recipient's long-term identity DH key, so the header has **no forward secrecy**;
the body keeps the ratchet's forward secrecy. Multi-device would require
per-device wrapping and is not implemented.

**Migration.** v1 remains the default and stays byte-for-byte identical; the
relay stores v1 exactly as before. The relay accepts and serves v2 opaquely and
advertises the capability only to clients that offer it. Android selects v2 for
new 1:1 sessions when the relay advertises it, sends every kind through the
session's layout, and refuses a v1 envelope or init once a v2 session exists.
Legacy v1 envelopes keep decrypting for the documented sunset window; stored v1
bytes are never rewritten. Multi-device per-device wrapping and the real-device
traffic-shape capture remain open (MET-13 is `implemented`, not `verified`).

**Payload dispatch.** For `t = 2`, `3`, or `4`, `ct` decrypts to a padded `Payload`. The
payload union carries an explicit type tag inside the AEAD plaintext; receivers MUST NOT
infer the payload type from the envelope alone:

```
Payload = {
  1: pv: u16,        ; payload-union version, 1 in v0.1
  2: tag: u16,       ; 1 message, 2 group-message, 3 receipt, 4 typing,
                     ; 5 group-invite (v1.1), 6 group-event (v1.1),
                     ; 7 group-sync (v1.1)
  3: body: bstr      ; canonical CBOR of the tagged body
}
```

`body` is `MessagePayload` for tag 1, `GroupMessage` (§7) for tag 2, `ReceiptPayload` for
tag 3, and `TypingPayload` for tag 4. Tags 5-7 are reserved and MUST be rejected in v1.
The envelope and payload MUST agree: `t=2, gid=null` requires tag 1; `t=2, gid!=null`
requires tag 2; `t=3` requires tag 3; `t=4` requires tag 4. In v1, `t=3` and `t=4` MUST
have `gid=null`; a group receipt or typing indicator carries its `gid` inside the E2EE
payload and is delivered over a 1:1 session. Unknown `pv` or `tag`, a mismatch, or extra
fields fails closed. Type 1 uses `InitPayload` directly and is not wrapped in `Payload`.

**M1 implementation note.** Shipped `RATCHET` message plaintext is raw canonical
`MessageBody` bytes, padded directly; there is no `Payload`/`MessagePayload` wrapper and
no `TypingPayload` (typing is an empty ratchet plaintext). Dispatch trusts the envelope
type and does not check an inner payload tag. The shipped 1:1 receipt is
`{1: version, 2: [mid…]}` with IDs sorted and deduplicated (at most 256), not
`ReceiptPayload {gid, mid, state, created_at}`; group receipts are not implemented. The
payload-union, padding, and receipt-state rules in this section remain the target.
`core/tests/wire_vectors.rs` covers the shipped `MessageBody`, envelope, and receipt
bytes.

**Message payloads.** The message body is shared by 1:1 and group messages:

```
MessageBody = {
  1: version: u64,                     ; 1
  2: kind: u64,                        ; 0 text, 1 image, 2 file, 3 voice, 4 profile,
                                       ; 5 reaction, 6 edit
  3: text: tstr / null,                ; UTF-8, <=64 KiB
  4: attachment: AttachmentDescriptor / null,
  5: profile: bstr / null,             ; signed IdentityDoc for profile updates
  6: expires_in_ms: u64,               ; optional send-time TTL
  7: burn_after_read_ms: u64,          ; optional 8000/30000/120000
  8: reply: ReplyRef / null,           ; optional; text/image/file/voice only
  9: reaction_target: tstr,            ; reaction control target
  10: reaction_emoji: tstr,            ; allow-listed reaction emoji
  11: edit_target: tstr,               ; edit control target
  12: edit_text: tstr                  ; replacement text, normal text limits
}

ReplyRef = {
  1: sender: bstr16,                   ; Syna ID of the quoted message's author
  2: preview: tstr                     ; <=200 Unicode scalars and <=800 UTF-8 bytes
}

MessagePayload = {
  1: body: MessageBody,
  2: created_at: u64
}

ReceiptPayload = {
  1: gid: bstr16 / null,               ; null for 1:1, group ID for a group receipt
  2: mid: bstr16,                      ; target message
  3: state: tstr,                      ; "delivered", "opened", or "read"
  4: created_at: u64
}

TypingPayload = {
  1: gid: bstr16 / null,               ; null for 1:1, group ID for group typing
  2: state: tstr,                      ; "start" or "stop"
  3: created_at: u64
}
```

For `kind = "text"`, `text` is non-null and `attachment` is null. For
`kind = "attachment"`, `attachment` is non-null and `text` is null. For
`kind = "voice"`, `text` is null, `attachment` is non-null, the descriptor's
`duration_ms` is non-null and at most 300000, `plaintext_size` is at most 10 MiB, and
`mime` is `audio/mp4` (AAC) or `audio/ogg` (Opus) (§8). Key 8 is an optional
`ReplyRef` for text, image, file, and voice bodies; it is omitted (or null) for
messages that are not replies and MUST be rejected on profile updates. `sender`
is the 16-byte Syna ID of the quoted message's author. `preview` is one line of
plain text, at most 200 Unicode scalar values and 800 UTF-8 bytes, with control
characters and bidi overrides rejected. The preview is carried inside the
encrypted body; the client does not look the quoted message up on the server.
`created_at` is the sender's send time; it is informational and not a trusted
clock. Text above 64 KiB SHOULD use an attachment. Clients MUST reject a message
that exceeds these bounds or has an inconsistent kind.

**Control bodies.** `kind = 5` is an encrypted emoji reaction and `kind = 6` is
an encrypted text edit. Both carry a stable target reference (`protocolId` for
1:1 messages and `mls:<groupIdHex>:<seq>` for MLS group messages) and never
become chat rows. Reaction targets are bounded printable-ASCII references and
the emoji must be one of the six allow-listed values. Edit bodies carry the
replacement text in key 12 with the same non-empty 8,000-scalar / 16,000-byte
limits as normal text, and MUST NOT carry text key 3, an attachment, profile
document, reply, expiry, burn, or reaction fields. Only the message's original
sender may edit it, and only text messages are editable; receivers ignore edits
whose target is missing, expired, deleted, not a text message, or authored by a
different sender.

**M1 implementation note.** The shipped `MessageBody` caps text at 8,000 Unicode scalars
and 16,000 UTF-8 bytes, and accepts `expires_in_ms` in 1 ms..7 days. The §6 64 KiB text
limit and three-value per-chat TTL set are target rules, not the shipped limits;
`burn_after_read_ms` already accepts only 8000/30000/120000. Reply-reference bounds are
enforced.

**Local message actions.** Delete-for-me and mark-unread are device-local UI
actions with no server endpoint. Delete-for-me removes exactly one local message
row, its cached attachment plaintext, and any pending outbox entry for that
message; it does not delete server history, change group membership, or affect
another device. Editing text sends an encrypted `edit` control body from the
original sender, updates the local bubble immediately, and keeps the message's
id, timestamp, reply reference, reactions, and unread state. The show-edited
marker is local UI only. Mark-unread sets the newest incoming message's local read flag
to false so the conversation reappears unread; it does not retract a receipt
that was already sent and does not send a new receipt. Opening the conversation
again clears the flag through the normal local `markRead` path.

**Disappearing messages.** `expires_in_ms` and `burn_after_read_ms` are optional and
mutually exclusive. `expires_in_ms` is one of:

- **Per-chat TTL** (`expires_in_ms`): one of 3600000, 86400000, or 604800000 (1 hour,
  1 day, 7 days). The sender starts the timer at send; both sides delete the local message
  (including cached attachment/voice plaintext) at `send_time + expires_in_ms`, where the
  receiver uses the sender's `MessagePayload.created_at` (or `GroupMessage.ts`) and
  deletes immediately if it is already expired. Expiry is local and best-effort: clock
  skew can shift it, and there is no synchronized-deletion guarantee. No receipt is
  required. For TTL, the sender MUST set the server envelope `ttl_seconds` so queued
  ciphertext expires no earlier than the disappearing deadline plus a queue margin; the
  server TTL bounds the queue only.
- **Burn-after-reading** (`burn_after_read_ms`): one of 8000, 30000, or 120000. The
  timer starts when the recipient opens the message. On open, the recipient starts a
  local timer, deletes the local plaintext at expiry, and sends a normal `Receipt` for
  that message (message IDs only); the receipt is sent even when general read receipts
  are disabled. The sender starts its own timer when that receipt arrives and deletes at
  expiry. If no receipt arrives, the sender deletes 24 hours after send. Group burn is
  not implemented in M1; group messages carrying burn metadata are rejected. Burn
  requires the recipient to send the minimal receipt for that message; it does not enable
  general read receipts. The recipient's local deletion is independent of the sender's
  copy. The envelope TTL is independent of the opened timer.

An unknown value outside the allowed sets is invalid. Disappearing
settings are inside the E2EE body; the server does not read them. It sees only the
envelope `ttl_seconds` the sender chose. The server cannot recall delivered copies; burn
is a client-enforced deletion, not DRM. Screenshots, notification previews, modified
clients, and recipients can retain content (§12).

**M1 implementation note.** Burn currently uses the existing message-ID `Receipt`
payload rather than the `opened`/`delivered`/`read` state machine below. The recipient
sends one normal receipt for a burn message even when read receipts are off; the sender
treats any receipt naming that message as `opened`.

**Receipt and typing semantics.** HTTP acceptance or a server `seq` means only that the
server stored an envelope; it is not proof of device delivery. A `delivered` receipt is
sent by the recipient client after successful decryption and durable local commit; an
`opened` receipt is sent when the user opens a burn message and starts its burn timer; a
`read` receipt is sent only when read receipts are enabled and the user opens the
message. `opened` is not a general read receipt: it is required for burn, is sent only
for a burn message, and does not enable read receipts for other messages. The sender
learns device delivery only from a client receipt, never from a server ACK. Receipt states
are monotonic per state: `delivered` precedes `opened`/`read`, each state is sent at most
once per message, duplicates are ignored, and a received `opened` or `read` implies
delivery even if the `delivered` receipt was lost. A client MUST NOT send a receipt in
response to a `ReceiptPayload` or `TypingPayload`, so there are no receipt-for-receipt
loops.

In a group, a receipt is sent 1:1 to the original sender with `gid` set and `mid` naming
the logical `GroupMessage.mid` (not the per-envelope `hdr.mid`); each member sends its own
receipt and the sender aggregates them. A
group receipt MUST NOT be fanned out to the whole group. Group typing is optional 1:1
fan-out with `gid` set; it MUST NOT be sent to removed members. Receipts and typing are
opt-in and off by default. A client with receipts/typing disabled MUST NOT send `read` or
`opened` receipts or typing; because burn requires receipts, burn is unavailable in that
state. Such a client MUST tolerate receiving receipts/typing and MAY discard them after
decryption. Typing is ephemeral and never
persisted; a
client sends at most one `start` per 5 seconds per conversation, sends `stop` after 10
seconds of inactivity, and never acknowledges typing. A typing indicator MUST NOT trigger
a new handshake by itself; if no 1:1 session exists, it is dropped. Group receipts and
typing do not change group membership state.

**AAD and signatures.**

```
AAD = DS("Syna/v0.1/envelope-aad", canonical_cbor(hdr))
```

The AEAD tag authenticates `AAD`; v1 messages have no sender signature. The reserved
type-5 envelope and payload tag 5 are both unassigned in v0.1, and v1 receivers MUST reject
them. If v1.1 defines a group invite, it MUST choose one canonical representation and
define its signature domain; a non-null `sig` outside that representation is invalid.

**Padding and sizes.** For `t = 2`/`3`/`4`, let `payload = canonical_cbor(Payload)`; for
`t = 1`, let `payload = canonical_cbor(InitPayload)`. Choose the smallest bucket `B` in
`{512, 1024, 2048, 4096, 8192, 16384, 32768, 65536, 131072, 262144, 524288, 1048576}`
such that `B >= 16 + 4 + len(payload)`. Set `pad_len = B - 16 - 4 - len(payload)` and

```
padded = payload || 0x00*pad_len || u32be(pad_len)
ct     = AEAD_Encrypt(..., padded, AAD)
```

so `len(ct) = len(padded) + 16 = B`. Unpadding reads the last four bytes, verifies
`pad_len`, verifies every pad byte is zero, and verifies the remaining bytes are canonical
CBOR for the expected payload type. A length that is not a bucket is invalid. Headers are
capped at 16 KiB; the total envelope at 1 MiB + 16 KiB. SESSION_INIT uses 512 or 1024
bytes; group copies SHOULD share a bucket (Proposed).

**MLS padding.** MLS application messages use the same twelve buckets. Before
encrypting, the client sets the group's outgoing OpenMLS `padding_size` to the
smallest bucket `B` such that `B >= len(MessageBody) + 128`, a conservative
bound on MLS content framing, the Ed25519 signature, and the AEAD tag. OpenMLS
pads the encrypted content to the next multiple of `B`, so the ciphertext is
exactly `B`. The serialized MLS message is that bucket plus 62–64 bytes of MLS
version, wire format, group ID, epoch, sender-data, and length fields; the fixed
overhead is content-independent and observable. Padding is inside the
ciphertext and is not part of the MLS group context, so it may vary per message
and receivers ignore it. MLS handshake private messages (proposal and commit)
are padded to a fixed 512-byte block instead and can land on multiples such as
1536 bytes that are outside the twelve-bucket set. Welcomes are HPKE-encrypted
group info and are not covered by this block padding, so Welcome size still
tracks the group state. The 128-byte framing bound makes the largest MLS
application payload 1 MiB − 128 B; larger bodies must use attachments.

**Send jitter.** Clients delay every outgoing 1:1 envelope and MLS message by a
uniform random 0–500 ms before the HTTP request. The same path covers group
messages, receipts, typing indicators, and retries. The delay is cancellable
with the calling coroutine. It is always on in production and replaced by a
no-delay implementation in unit tests; it is a fixed metadata trade-off rather
than a user setting. `core/tests/traffic_shape.rs` measures the uniform policy
from a deterministic sample (no sleep) and `./scripts/traffic-shape.sh` prints
the operator report; `docs/security/traffic-analysis.md` records what remains
manual and what the relay still sees.

**Message IDs.** `mid` is 16 random bytes unique per sender. For a 1:1 message (`t=2`,
`gid=null`, tag 1), `hdr.mid` is the message ID. For a group message, `GroupMessage.mid`
(§7) is the logical group message ID shared by every fan-out copy, while `hdr.mid` is the
per-envelope ID. A receiver dedupes a group message by the inner `GroupMessage.mid` after
decryption. Receivers keep a 4096-entry replay window (LRU) keyed by `(hdr.mid, env_hash)`
(§5); senders keep it until ack. IDs are not secrets. The server uses the separate
`envelope_id` for idempotency and never relies on `mid`.

## 7. Groups v1

Groups use pairwise fan-out over 1:1 sessions plus signed membership events. There is no
group key, sender key, or tree ratchet. The protocol maximum is 100 members; a server MAY
configure a lower cap, which it advertises in `ServerHello.max_group_members` (§9).
Clients MUST enforce the lower cap, and UI MUST NOT imply an unlimited group size. Each
message is encrypted separately to each member device.

The server stores the signed membership events and a routing/sync mirror so it can route
group fan-out and serve offline clients. Clients remain the verification authority.

**Group state.** `GroupState { gid[16], epoch, mh[32], owner, name,
profile: GroupProfile / null, members: Map<SynaID, Role>, events }`. Roles are
`owner=1`, `admin=2`, `member=3`; exactly one per
member. `gid` is 16 random bytes bound in the create event. Owner/admin authority is the
actor's identity key; v1 has no separate group signing keys. `epoch` starts at 0 with the
create event and increments by one per accepted event. The server also assigns a per-group
`event_seq` in storage order; `event_seq` is a sync cursor only and MUST NOT be included
in `mh`, event hashes, signatures, or envelope AAD.

**Membership event.**

```
GroupEvent = {
  1: "Syna/v0.1/group-event",
  2: gid: bstr16, 3: epoch: u64, 4: prev_hash: bstr32,
  5: action: u8,       ; 1 create, 2 add, 3 remove, 4 update-name,
                       ; 5 update-avatar, 6 leave, 7 transfer-owner,
                       ; 8 role-change
  6: actor: bstr16,
  7: changes: [ {1: id: bstr16, 2: role: u8 / null} ],
  8: name: tstr / null, ; UTF-8, NFC, 1..64 scalar values, <=256 bytes,
                        ; no controls/bidi overrides
  9: created_at: u64, 10: nonce: bstr16,
  11: sig: bstr64
}
```

For `create`, `epoch=0`, `prev_hash` is 32 zero bytes, `actor` is the owner, and
`changes` lists the owner plus initial members. The server MUST reject a `create` whose
`gid` already exists, and clients MUST reject a second create for a known `gid`; the event
binds `gid` to the creator as owner. For `add`, it lists
new members. For `remove`, `leave`, `role_change`, and `transfer_owner`, exactly one
change identifies the target; `role` is the new role only for role_change. `leave`
requires `actor == target`. `rename` sets `name` with no changes. Group `name` is signed
but server-visible metadata in v1; the signature prevents forgery, not server read access,
and the server MUST NOT log it by default.

Signatures:

```
sig = Ed25519.Sign(actor_ik, DS("Syna/v0.1/group-event",
        canonical_cbor(GroupEvent without key 11)))
event_hash = H(DS("Syna/v0.1/group-event-hash",
        canonical_cbor(GroupEvent without key 11)))
mh_0 = event_hash(create)
mh_n = H(DS("Syna/v0.1/group-mh", mh_{n-1} || event_hash_n))
prev_hash_n = event_hash_{n-1}
```

**Authorization.**

| Action | Owner | Admin | Member |
|---|---|---|---|
| create | creator only | — | — |
| add | yes | yes | no |
| remove member | yes | yes | no |
| remove admin | yes | no | no |
| remove owner | no (transfer only) | no | no |
| rename | yes | yes | no |
| promote/demote admin | yes | no | no |
| transfer owner | yes | no | no |
| leave | no (transfer first) | yes | yes |

The owner cannot be removed; one owner exists. `remove` cannot target the actor
(use `leave`), and an admin cannot remove another admin or the owner. An admin may add
only `member`; only the owner may add an `admin`. A role_change cannot create an owner;
ownership moves only via `transfer_owner`, which MUST name a different current member and
demotes the old owner to `admin`. Invalid targets, duplicates, unknown roles, and
unauthorized actors are rejected.

**v0.1 delegated-admin implementation note.** The shipped signed-state format differs
from the target sketch above: `GroupEvent` key 5 is action `8` for a role change, key 7
is the target, and key 8 carries the new `admin`/`member` role. An owner-signed
role-change promotes or demotes a current non-owner member and is the only way other than
`transfer_owner` to move between admin and member. Admin-managed adds, removes, renames,
and avatar changes keep the signed state owner unchanged but sign the successor state
with the acting admin key. Verifiers use a dedicated admin transition that binds the
event and successor state to that admin key, requires the actor to be an admin in the
previous state, restricts the action to the delegated set, requires the successor owner
to stay unchanged, and checks that applying the event yields exactly the successor.
Normal owner-state verification remains unchanged and rejects admin signatures.

**v0.1 group bootstrap and repair policy.** A new member with no trusted
previous state MUST NOT accept an admin-signed first-sync state on its own.
The only accepted bootstrap is a complete signed event chain from a
`create` event to the relay's current state, verified by
`verify_group_state_chain` (FFI `verify_group_bootstrap_chain`): the first
event MUST be the owner-signed `create` event for the caller-supplied,
authenticated expected owner; event sequences MUST be contiguous from 1;
every event signature MUST bind to the Syna ID derived from its actor key;
every transition MUST apply cleanly; and the final signed state MUST equal the
state produced by the chain with a valid successor signature. The expected
owner must be the owner that signed `create`; if ownership was transferred and
the caller only knows the current owner, the chain has no trusted anchor and
fails closed. A relay that omits, prunes, reorders, or replays any event fails
closed. Bare invite codes carry no authenticated owner and therefore cannot
bootstrap a new group; use a full invite link or obtain a trusted predecessor.
When a stored predecessor exists, clients MUST verify the stored-to-current
transition (owner, admin, leave, or transfer) instead of a standalone
admin-signed state.

The former admin-signed bootstrap verifier is retained only as a bounded
`verify_group_admin_state` helper with a REQUIRED authenticated expected owner;
it still does not authenticate the rest of the roster and MUST NOT be used for
new-group bootstrap.

Owner state repair MUST require a trusted owner-signed predecessor, the signed
`leave` or `transfer_owner` event, and the public keys that verify both the
predecessor and the transition signer. The successor membership must equal
`previous + event`; only then may the current owner re-sign it with a no-op
name event. A relay-supplied state alone MUST NOT be re-signed. The old
three-argument repair entry point is fail-closed and returns
`UnverifiedRepair`.

**v0.1 group event-history policy.** Before storing or rendering relay-supplied
membership history, clients MUST verify the complete chain from the signed
`create` event to the locally trusted current signed state with
`verify_group_event_chain` (FFI `verify_group_event_chain`). The verifier
requires contiguous server sequences starting at 1, an owner-signed `create`
event, a valid signature on every event bound to the Syna ID derived from its
actor key, every `previous_hash`/epoch/revision transition to apply cleanly,
and the final signed state to equal the chain result and carry the last event
actor's signature. A replayed event at a new sequence, reordered or missing
events, a tampered transition, or a forged/stale final state fails closed; the
client hides or removes history that cannot be chained instead of displaying
it. Per-event signature checks remain a fast path for mapping metadata only
after the full chain passes.

The terminal zero-member state produced by a sole owner's self-leave is a valid
chain endpoint. It has no owner, and FFI `GroupInfo.owner_id_hex` is absent
with an empty member list; normal non-empty states still require exactly one
owner.

**v0.1 transfer implementation note.** In the shipped format `GroupEvent` key 5 is
action `7` for `transfer_owner` and key 7 is the target. Because normal owner-state
verification binds the state signature to the state's owner, the outgoing owner signs
both the transfer event and the successor state. Verifiers use a dedicated transfer
transition that binds both signatures to the previous owner key, requires the event actor
to be the previous state owner, requires the target to be a different current member,
checks that applying the event yields exactly the submitted successor, and requires
`old owner -> admin` plus `target -> owner`. Normal owner-signed state verification
remains unchanged and rejects the transfer successor. No MLS commit or Welcome is
required for the transfer itself; subsequent membership commits may be submitted by the
new owner or an admin, as checked against the server's member mirror.

**M1 implementation note:** the shipped server profile is signed by the
persistent server Ed25519 key and stores name + avatar reference; the server
avatar is served publicly only after the profile commits it. The shipped group
avatar is embedded in the signed
`GroupMembership` (optional keys 9/10) with action `update-avatar`; the separate
`GroupProfile` design below remains the target for a future revision.

**Group profile.** Group display name, avatar, and profile version are mirrored in a
signed metadata document independent of the membership chain:

```
GroupProfile = {
  1: gid: bstr16,
  2: name: tstr,                ; UTF-8, NFC, 1..64 scalar values, <=256 bytes,
                                ; no controls/bidi overrides
  3: avatar_id: bstr16 / null,
  4: avatar_hash: bstr32 / null,
  5: version: u64,              ; starts at 1; +1 per accepted profile update
  6: actor: bstr16,
  7: created_at: u64,
  8: sig: bstr64
}
sig = Ed25519.Sign(actor_ik, DS("Syna/v0.1/group-profile",
        canonical_cbor(GroupProfile without key 8)))
```

`name` MUST equal the current name in the verified membership log (the latest create or
`rename` event); a name change still uses the signed `rename` event, and the profile is
re-signed afterward. A profile whose name disagrees is stale and MUST be rejected by
clients and by the server (`409 profile_conflict`). The first profile for a group has
version 1 and later updates increment by one; clients keep the highest version for a
`gid` and ignore rollback. `avatar_id`/`avatar_hash` follow the §8 avatar rules and must
resolve to an avatar owned by the signing actor or already referenced by the group's
current profile. The actor MUST be an owner or admin in
the verified membership log; clients verify the actor role and signature and MUST NOT
apply a profile signed by a member or a removed admin. The signed profile is metadata,
not part of `mh` or the membership chain, and does not change `epoch`. The server stores
the exact signed bytes and serves them at `GET /v1/groups/{gid}/profile`; it MUST NOT
alter them. `PUT /v1/groups/{gid}/profile` accepts only an owner/admin-signed profile for
the current `gid` and version. If no profile has been stored, `GET` returns `404` and
clients use the membership-log name with a generated group glyph.

**Verification and server mirror.** Accept only a log starting with a valid create where
every event has `epoch = previous + 1`, `prev_hash = event_hash(previous)`, a valid actor
signature, an authorized actor, valid targets, and matching `mh`. A gap requests
`GET /v1/groups/{gid}/events?after_event_seq=...` (§9). Different events at the same
epoch are a fork: mark `FORKED`, stop sending, warn, and do not choose automatically. v1
has no automatic fork resolution.

The server stores the exact signed event bytes plus a routing mirror (`groups`,
`group_members`, `membership_events`). It assigns `event_seq` in storage order and mirrors
the last accepted signed epoch in `groups.membership_epoch`, starting at 0. The mirror is
not authoritative: clients verify signatures, role authorization, `epoch`, `prev_hash`,
and `mh`. A malicious server can withhold or partition events but cannot forge them. The
server MUST NOT alter signed event bytes.

**Capability and suite registry (PQ-01).** `core::capability` is the single
registry for envelope suites and negotiated capabilities, including
`group-checkpoint` (below) and the reserved PQ entries. The relay advertises
only what it implements in `GET /v1/server` (`capabilities`), and negotiation is
intersection-only with unknown tokens rejected. See
[security/capabilities.md](security/capabilities.md).

**Consistency checkpoint (MET-01).** A relay can serve two members different
histories ("split view") or silently withhold a removal. `GROUP /v1/groups`
includes `latest_event_hash`, the hash of the latest signed membership event the
relay holds (`GroupEvent::event_hash`, domain-separated over the unsigned bytes).
`core::consistency::GroupCheckpoint` packages `(group_id, epoch, revision,
event_hash)` and can be signed by a member, so peers can compare what they
observed without exchanging the log. `GroupCheckpoint::compare` returns `Match`,
`Behind`, or `Diverged`; same epoch and revision with different hashes is
`Diverged` and must be surfaced as a fork, not auto-resolved.

A checkpoint travels as an encrypted `MessageBody` control kind `checkpoint`
(wire kind `7`, appended after `edit`; no existing number is reused):

```
CheckpointBody = {
  1: 1,                      ; MESSAGE_BODY_VERSION
  2: 7,                      ; MessageKind::Checkpoint
  3: null, 4: null, 5: null, ; text, attachment, profile
  13: bstr,                  ; canonical GroupCheckpoint document, <= 256 bytes
  14: bstr16,                ; signer Syna ID
  15: bstr64                 ; Ed25519 signature over DS("group-checkpoint", 13)
}
GroupCheckpoint = {
  1: 1,                      ; CHECKPOINT_VERSION
  2: bstr16,                 ; group_id
  3: u64,                    ; epoch
  4: u64,                    ; revision
  5: bstr32                  ; latest_event_hash
}
```

The receiver decodes with the authenticated envelope or MLS sender
(`from_bytes_for_sender`), rejects a body whose embedded signer differs,
resolves the signer's Ed25519 identity document or prekey bundle, verifies the
signature, and then compares group, epoch, revision, and event hash. A signature
failure or missing value is "unverifiable": it cannot clear a warning.
`Diverged` (including a checkpoint for another group) sets the same
`consistencyDiverged` flag as a relay mismatch, names the peer in the warning,
and blocks every send path; `Match` clears a fork reported by that same peer;
`Behind` is informational only.

**Rollout and capability gate.** The control kind is additive: an old client
returns `UnsupportedKind` and drops the body as a control message instead of
displaying its bytes. A sender emits checkpoints only for MLS-enabled groups,
which require a checkpoint-capable build to create or join, and only when the
build's conservative `PEER_CHECKPOINT_EXCHANGE_ENABLED` flag is on. Sending is
rate-limited to one new checkpoint per group per five minutes and is skipped
when the latest event hash was already sent.

**Honesty.** Peer comparison detects a relay that shows different histories to
different members, or rolls one back, once those members exchange checkpoints.
It does not detect a relay that partitions every client consistently and
prevents any comparison, and it cannot detect collusion or a compromised member
key. It is not a transparency log, and a single client still has nothing to
compare against. A missing or unverifiable checkpoint is never treated as a
pass. `docs/security/key-transparency.md` records why v1 ships this exchange
rather than an AKD/Merkle log, the residual split-view/collusion/withholding
risks, and the triggers that would reopen the decision.

**Group message.**

```
GroupMessage = {
  1: "Syna/v0.1/group-message",
  2: gid: bstr16, 3: epoch: u64, 4: mh: bstr32,
  5: mid: bstr16, 6: ts: u64, 7: sender: bstr16,
  8: body: MessageBody,        ; §6, includes the optional reply reference
  9: body_hash: bstr32,
  10: sig: bstr64
}
body_hash = H(DS("Syna/v0.1/group-body", canonical_cbor(body)))
sig = Ed25519.Sign(sender_ik, DS("Syna/v0.1/group-message",
        canonical_cbor(GroupMessage without key 10)))
```

`body` is the shared `MessageBody` from §6, so group messages support the same optional
`ReplyRef` without a second schema. `GroupMessage.mid` MUST be identical in every fan-out copy of the message,
and recipients dedupe on it after decryption; `hdr.mid` remains the per-envelope ID. The
pairwise AEAD authenticates the sender to each recipient; the signature
lets recipients detect a sender showing different bodies to different members. A recipient
MUST verify the signature, `body_hash`, membership at `epoch`, matching envelope
`gid/ge/mh`, and dedupe by inner `mid`.

**M1 implementation note.** New M1 groups use MLS (RFC 9420) instead of the pairwise
fan-out below, and the MLS application plaintext is the raw canonical `MessageBody`
bytes; the sender-signed `GroupMessage`/`body_hash` wrapper above is not implemented.
MLS authenticates the application message and sender credential, but the cross-member
body-hash comparison described here is absent. The legacy pairwise core path tags ratchet
envelopes with the group routing fields and carries the same raw `MessageBody`, not
`GroupMessage`. Signed membership `GroupEvent`/`SignedGroupState` objects are implemented
and covered by `core/tests/group_event_vectors.rs`.

**M1 MLS processing policy.** Clients MUST process inbound MLS membership messages
with an authorization policy built from the verified signed group state, never with
the relay's `kind` label alone. The policy names the signed owner, the signed admins,
and the signed roster. A staged Commit is merged only when the MLS-authenticated
committer is the owner or an admin; it never removes the owner; an admin is removed
only by the owner; and its adds/removes match the signed successor roster. A remove
target must be absent from that roster and an add target present in it, so an
MLS-only membership change is rejected. Queued proposals are checked under the same
owner/admin/roster rules before they are stored. The raw no-policy entry points are
named `*_unverified` and are for tests and low-level tooling only; the public FFI
processing API requires either an owner-only policy or a full owner + admin + roster
policy. A plain member's structurally valid Commit MUST be rejected by both the
authorized and full-policy paths.

**M1 profile update binding.** A `profile` body embeds a self-signed identity
document. Receivers MUST decode profile updates with the MLS- or envelope-
authenticated sender and reject a document whose Syna ID differs from that sender
(FFI `decode_message_body_for_sender`). A forwarded third-party document is not a
valid profile update for the forwarding sender.

**M1 group invite links.** The shipped group invite is relay control data, not a
new envelope or encrypted group control message. The relay stores an
Argon2id-hashed 10-character code and a queue of join requests; redeeming a link
only creates a pending request. It never adds membership and never authorizes
`POST /v1/groups/{gid}/events` or an MLS commit. The approving owner's or
admin's client still signs the owner- or admin-authorized membership update and
produces the MLS commit/welcome; approval is recorded separately with that
actor as `decided_by`.
The optional link is
`syna://group?v=1&h=<urlencoded-base-url>&fp=<tls-cert-sha256>&gid=<32hex>&c=<code>`;
it carries only the relay URL, TLS fingerprint, group ID, and code, and a client
must never treat the link as authority beyond the already pinned TLS channel.

**Fan-out.** For each member device other than the sender, encrypt the same `GroupMessage`
as a RATCHET payload in that member's 1:1 session, performing a handshake first if
needed. The sender chooses recipients from its verified event log at the target epoch,
not from a server-supplied roster; the server mirror is at most a consistency check, and
a mismatch triggers a re-sync. Group messages use the post-event epoch.

v1 does not send membership events as ratchet payloads. Signed `GroupEvent` bytes go to
the server, which notifies the group with `group.event`; clients fetch the log over REST.
The type-6 `group-event` and type-7 `group-sync` payload tags are reserved for v1.1. If a
future version carries an event in a ratchet envelope, the envelope `ge`/`mh` MUST refer
to the pre-event state (`event.epoch - 1`) in which the actor is authorized, while the
event itself carries the new `epoch`. v1 group message envelopes carry the post-event
`ge`/`mh`; v1 membership events have no envelope.

Failed sessions retry with backoff; one unreachable member does not block others. After
applying a remove at epoch E, an honest sender MUST NOT encrypt epoch > E messages to the
removed member. Removal is sender-enforced, not server-enforced: a malicious sender or a
compromised server can continue to deliver to a removed member. Removed members retain
past messages/file keys; v1 cannot revoke them, and their clients reject later epochs.

**Join and history.** A new member is added by a signed `add` event from an owner or
admin. The server stores the event; the new member fetches the log from create to current
via `GET /v1/groups/{gid}/events`, verifies the chain, fetches the current
`GET /v1/groups/{gid}/profile` if present, then receives future fan-out. The M1
implementation adds server-side group invite links and a pending join-request
queue (see the M1 note below), but those never change membership: joining is
still a direct owner- or admin-signed add. There are no server-issued bearer group tokens.
v1 does not backfill past messages by default; an inviter MAY send a bounded
recent-history bundle (Proposed). The server sees fan-out recipient sets, group
IDs, epochs, sizes, timing, and group names (metadata), but no message plaintext.

There is no server-wide member directory. Ordinary users see only their groups and the
members named in their verified event logs; key lookup is by exact Syna ID.

**Encrypted group invites (v1.1).** The type-5 envelope, the `GroupInvite` payload, and
server-issued bearer group tokens remain reserved for v1.1 and MUST NOT be accepted in v1.
M1's server-side invite link and join-request queue are relay control data, not a type-5
envelope or `GroupInvite` payload; they never carry membership authority. An owner or
admin still adds a member directly with a signed `add` event.

## 8. Attachments

A sender generates a random 32-byte file key and 8-byte file nonce per file, encrypts
256 KiB plaintext chunks independently, and uploads ciphertext. The file key travels only
in the E2EE message.

```
AttachmentDescriptor = {
  1: blob_id: bstr16,       ; server-issued at reservation
  2: file_key: bstr32, 3: file_nonce: bstr8,
  4: plaintext_size: u64, 5: ciphertext_size: u64,
  6: chunk_size: u32, 7: chunk_count: u32,
  8: plaintext_hash: bstr32, 9: ciphertext_hash: bstr32,
  10: name: tstr,           ; UTF-8, NFC, 1..255 bytes, no controls
  11: mime: tstr,           ; ASCII, 1..127 bytes
  12: duration_ms: u32 / null ; voice only; 1..300000; null otherwise
}
```

Senders MUST enforce these bounds before encryption, and recipients MUST reject a
descriptor outside them. For chunk `i` of length `L` (last chunk may be shorter):

```
nonce = file_nonce || u32be(i)                         ; 12 bytes
ad = DS("Syna/v0.1/blob-chunk", canonical_cbor({
       blob_id, i, chunk_count, L, plaintext_size }))
ct_i = AEAD_Encrypt(file_key, nonce, plaintext_i, ad)
```

`plaintext_hash = H(file_plaintext)` and `ciphertext_hash = H(ct_0 || ... || ct_n)`.
`blob_id` is 16 random bytes issued by the server at reservation; clients MUST NOT choose
or reuse one. The server verifies `ciphertext_hash` and the total size at completion;
recipients verify each chunk tag, then both hashes. A wrong hash deletes the download.

**M1 implementation note.** The shipped descriptor is keys 1-9: `1: blob_id`, `2: key`
(32 B), `3: nonce_prefix` (4 B), `4: plaintext_size`, `5: ciphertext_size`,
`6: plaintext_sha256`, `7: mime`, `8: file_name` (nullable), `9: duration_ms` (nullable).
Chunks are fixed 256 KiB; the nonce is `nonce_prefix || u64be(index)` and the AAD is
`DS("Syna/v0.1/blob-chunk", u64be(index) || u64be(plaintext_size))`. The §8
`file_nonce`/`chunk_size`/`chunk_count`/`ciphertext_hash` fields and tagged per-chunk AAD
are not implemented. Upload and download buffer the whole file; chunked/resumable upload,
ranges, and the §8 descriptor are future work. Shipped image/file descriptor and
envelope bytes are covered by `core/tests/wire_vectors.rs`; chunk nonce/AAD/hash vectors
are still missing.

**Upload.** `POST /v1/blobs` requires the bearer token and carries
`{ciphertext_size, chunk_size, chunk_count, ciphertext_hash}`. It returns a server-issued
`{blob_id, upload_token, expires_at}`. The upload token is scoped to that one blob and
the uploading identity and is presented as `X-Syna-Upload-Token` on chunk and complete
requests. It expires at blob TTL or completion.

`PUT /v1/blobs/{id}/chunks/{i}` carries the raw ciphertext chunk, the upload token, and a
required `X-Syna-Chunk-SHA256` header containing the lowercase hex SHA-256 of the chunk
bytes. The server persists a `blob_chunks(blob_id, chunk_index, chunk_sha256, size,
received_at, PK(blob_id, chunk_index))` row or an equivalent durable bitmap. A repeated
chunk index with the same hash is idempotent; the same index with different bytes or hash
is `409 conflict`; a missing header is `400 invalid_request`. `POST
/v1/blobs/{id}/complete` verifies that every chunk is present, checks the total hash and
size, marks the blob committed, and is idempotent. `GET /v1/blobs/{id}/status` requires
the uploader's bearer token or upload token and returns its state plus the received-chunk
bitmap for resume.

**Grants and download.** A blob ID alone is not sufficient to download. `POST
/v1/envelopes` includes the blob IDs referenced by each recipient envelope. In the same
transaction as each envelope, the server verifies that the sender owns a committed blob
and creates a `blob_grant` for the recipient mailbox. `GET /v1/blobs/{id}` requires both
the bearer token and a grant for the authenticated mailbox; without one it returns `404
not_found` to avoid a blob-existence oracle. Range requests are supported; recipients
SHOULD request chunk-aligned ranges and resume from the persisted chunk bitmap.

Grants are not deleted on envelope ACK. They expire at blob TTL or after a confirmed
download, so a recipient cannot lose access by acking before downloading. The server marks
a grant confirmed when the union of successful Range responses covers the full ciphertext
and MAY then expire it after a short grace period; a partial download remains authorized
until TTL. Group fan-out creates one grant per recipient mailbox for the same blob.

**Quotas and limits.** Each identity has a default 1 GiB blob quota, counting reserved
and committed blobs it owns; the quota is enforced at reservation and completion. A group
attachment is uploaded once and charged once to the uploader. The v1 limits are 100 MiB
per file, 256 KiB chunks, and 400 chunks (Proposed); voice messages are additionally
limited to 10 MiB and 5 minutes. Exceeding a limit returns `413 too_large` or `507
quota_exceeded`.

**Voice messages.** A voice message sets `MessageBody.kind = "voice"`, `text = null`, and
a non-null `AttachmentDescriptor` whose `duration_ms` is present (1..300000) and whose
`mime` is `audio/mp4` (AAC) or `audio/ogg` (Opus). `duration_ms` MUST be null for
`"text"` and `"attachment"` messages. The plaintext audio is at most 10 MiB and 300000 ms
(5 minutes); senders MUST enforce this, and recipients reject a larger or longer voice
message. Recording, pause, seek, and playback speed are client UI. The audio bytes and the
MIME/duration live only in the E2EE descriptor and ciphertext; the server sees a blob of
the same chunked-ciphertext form as any attachment and does not receive a voice flag, its
duration, or its codec; blob size and timing remain metadata. The server therefore cannot
enforce the voice-specific cap; clients do. Voice messages are charged to the same blob
quota as attachments.

**Avatars (server-visible metadata).** User, group, and server avatars are images stored
by the server and served to authenticated clients. They are not E2EE: the server can
read, store, serve, and moderate the image bytes. Clients MUST NOT use avatars or profile
text for message content, and the protocol makes no avatar confidentiality or E2EE claim.

`POST /v1/avatars` requires the bearer token and a raw image body with
`Content-Type: image/jpeg`, `image/png`, or `image/webp`. The local Server GUI MAY upload a
server-owned avatar with its local admin token through the same endpoint; remote callers
use a bearer token. The client crops to a square
before upload and SHOULD strip EXIF/GPS metadata. The server validates the declared type
and magic bytes, rejects SVG, HTML, and any other media (`415 unsupported_media`), rejects
an image over 2 MiB (`413 avatar_too_large`), and enforces square dimensions of 64..4096
pixels per side (Proposed; outside the range is `400 invalid_request`). Before hashing, it
removes container metadata without re-encoding (JPEG APP1/APP3–APP15/COM, PNG
`eXIf`/`tEXt`/`zTXt`/`iTXt`/`tIME`, WebP `EXIF`/`XMP`); a clean file is stored byte-for-byte.
It stores the resulting bytes and returns `{avatar_id, avatar_hash, content_type}`,
where `avatar_id` is a server-issued random 16-byte ID and `avatar_hash` is `H(stored image
bytes)`. The client MUST verify that the returned hash matches the bytes it will reference
(identical to the uploaded bytes when no metadata was removed). `GET /v1/avatars/{id}`
requires the bearer token, returns the exact bytes with
the stored `Content-Type` and `ETag: "<avatar_hash hex>"`, supports
`If-None-Match`/`304`, and sends `Cache-Control: private, max-age=86400` (Proposed).
There are no blob grants for avatars. Identity avatars are fetchable only by the owner, a
shared live-group member, or an identity with a retained envelope exchange; every other
caller gets `404`. Group avatars are fetchable only by active
group members; the current server avatar is public via `GET /v1/server/avatar`. Unknown or
unauthorized IDs return `404 not_found` to avoid an existence oracle. SVG/HTML content is
never served.

Avatar references are bound by the signed profile that contains them: clients verify
`avatar_hash` against the fetched bytes and use the signed `avatar_id`. In any profile,
`avatar_id` and `avatar_hash` are both null or both non-null. A user profile may
reference only an avatar uploaded by that identity. A group profile may reference an
avatar uploaded by the signing owner/admin, or keep the group's current avatar when
another owner/admin re-signs the profile. The server profile may reference only an avatar
uploaded by an owner/admin and recorded as server-owned; an owner/admin upload becomes
server-owned when an accepted `ServerProfile` first references it, and a local Server GUI
upload is server-owned immediately. An avatar that does not resolve is a profile error and
MUST NOT be displayed. If an avatar is absent, unavailable,
or fails hash verification, clients show the generated Syna Glyph, group glyph, or server
monogram rather than untrusted bytes. An avatar referenced by a current profile is retained
until the profile changes or the group/server is deleted, even if the uploader later
deletes the identity; unreferenced uploads are bounded to four pending rows per
identity/group/server and removed after one hour by the relay sweeper. Uploads share the
per-identity authenticated-write bucket (200 burst / 300 per minute in the M1 server),
fetch is rate-limited per identity, and the pending cap is separate from the 1 GiB
message-blob quota. Avatar bytes are not message blobs and are not counted against the
1 GiB blob quota.

The server avatar uses the same upload and fetch surface. `GET /v1/server/avatar` MAY be
called without authentication and returns the current server avatar bytes (server
branding is public metadata), or `404` if none; it uses `Cache-Control: public,
max-age=86400` and the same ETag. The signed `ServerProfile` carries the corresponding
`avatar_id`/`avatar_hash` (§9). The server cannot accept an avatar reference that is not a
server-owned upload.

**Security.** Download requires authentication plus a grant; the file key remains the
confidentiality boundary. The server sees blob IDs, ciphertext sizes, the uploader, the
grant recipient mailboxes, IPs, and timing. It does not see plaintext, file names, MIME
types, or file keys, because the descriptor is inside the E2EE message. Group attachments
upload once and fan out the same descriptor; no plaintext or key reaches the server.
Avatars are the deliberate exception: they are server-visible metadata, not E2EE content.

## 9. Server API

All request/response operations use HTTPS (HTTP/2) under `/v1/*`. WebSocket `/v1/events` is
used only for server-to-client events and liveness; it is not a request/response channel.
The server is an untrusted relay: it validates framing, auth, routing, quotas, and TTLs,
never message content.

**REST encoding.** Bodies are JSON. 16-byte IDs (Syna IDs, group IDs, mailbox IDs,
envelope IDs, blob IDs, avatar IDs) are lowercase hex, 32 characters, including in paths.
`device_id` is a decimal integer. Public keys, signatures, nonces, hashes, and opaque
canonical-CBOR values (`Envelope`, `PreKeyBundle`, `GroupEvent`, `IdentityDoc`,
`GroupProfile`, `ServerProfile`, `ServerBadge`) are unpadded base64url. Four transports
are deliberately not JSON: avatar `POST` bodies and avatar `GET` responses are raw image
bytes, blob chunk `PUT` bodies are raw ciphertext, and blob `GET` responses are raw
ciphertext. The `X-Syna-Chunk-SHA256` header is lowercase hex.
Timestamps are Unix milliseconds. The inner canonical CBOR is unchanged; JSON does not
redefine it. Unknown JSON fields are rejected. The server stores 16-byte IDs in one
representation consistently (hex TEXT or BLOB) and never mixes them. Human `syna:` IDs are
a display form; REST paths and bodies use raw hex.

**TLS and server identity.** TLS 1.3 carries HTTPS and WebSocket. TLS 0-RTT is not used
for auth, registration, setup, invite redemption, or envelope submission. App-layer
pinning of the server identity is mandatory: the client MUST compare the server
fingerprint with the value from the invite/setup link, QR code, or manual entry before
authentication. Hostname-valid certificates are recommended; self-signed certificates are
acceptable only with app-layer pinning; SPKI pinning is optional. Certificate validation
alone is never the server-identity check.

At setup the server generates an Ed25519 key `server_pub`.

```
server_id  = H(DS("Syna/v0.1/server-id", server_pub))[0..16]
fingerprint = checksum_encode(H(DS("Syna/v0.1/server-fp", server_pub))[0..16])
```

`checksum_encode` is the §2 16-byte-plus-checksum construction: 18 bytes (`raw || check`)
encoded as 29 lowercase Crockford base32 characters and displayed in groups of five
(`xxxxx-xxxxx-xxxxx-xxxxx-xxxxx-xxxx`). On REST, `server_id` is lowercase hex; the
fingerprint is never displayed as hex.

`GET /v1/server` and the WebSocket `hello` return the same `ServerHello` object:

```
ServerHello = {
  1: server_pub: bstr32,
  2: server_id: bstr16,
  3: fingerprint: tstr,       ; display form above
  4: nonce_s: bstr32,
  5: time: u64,
  6: versions: [u16],
  7: suites: [u16],
  8: claimed: bool,
  9: max_group_members: u16,  ; 1..100
  10: name: tstr,              ; UTF-8, NFC, 1..10 scalar values, <=40 bytes,
                              ; no controls/bidi overrides
  11: avatar_id: bstr16 / null,
  12: avatar_hash: bstr32 / null,
  13: profile_version: u64,
  14: sig: bstr64
}
sig = Ed25519.Sign(server_key,
  DS("Syna/v0.1/server-hello", canonical_cbor(ServerHello without key 14)))
```

The client MUST recompute `server_id` and the fingerprint from `server_pub`, compare the
fingerprint with its pin, verify `sig`, and reject a missing or inconsistent
`server_pub`. `nonce_s` is 32 random bytes, valid 5 minutes, single-use, and consumed
atomically by the next auth, setup, or registration request. A client MUST reject a
`nonce_s` it has already used, one older than 5 minutes, or one presented for a different
`server_id`. A missing `server_pub` is a protocol error. The `name`, `avatar_id`/`avatar_hash`,
and `profile_version` fields are a signed cached projection of the `ServerProfile` below;
the signed profile is authoritative if they differ, and a client SHOULD fetch the profile
when `profile_version` changes. `avatar_id` and `avatar_hash` are both null or both
non-null.

**Client challenge for address-change probes.** An address-change preview or apply adds
`?challenge=<64 lowercase hex>` to `GET /v1/server`. The value is a fresh 32-byte random
value generated for that probe; it is never reused from a reviewed preview. When present,
the server signs the same `ServerHello` transcript extended with
`client_challenge: bstr32`. In the shipped M1 encoding the signed map is the canonical CBOR
text map `{server_id, server_pub, nonce, tls_fingerprint}`, with `client_challenge` added
only when supplied. A client MUST verify the hello with the exact challenge it sent and MUST
reject a signature made for another challenge, including one made over the legacy transcript.
The relay rejects a present but malformed challenge (not exactly 64 hex characters) with
`400 invalid_challenge`. The response MAY echo `challenge` for diagnostics, but the signed
transcript is authoritative.
When the query parameter is absent the server produces the exact legacy four-field
`{server_id, server_pub, nonce, tls_fingerprint}` transcript, so existing clients and stored
signatures remain compatible. That no-challenge path is replayable by a party able to record
and re-serve an old hello with an unexpired nonce; it is retained only for compatibility and
the address-change flow MUST use the client-challenge extension.

**Composite server hello (PQ-04/PQ-05).** When the client and server negotiate
`pq-signatures`, the core signed transcript gains `pq_public: bstr .size 1952` and
`pq_key_id: bstr .size 32`, and both keys sign the same map:

```
payload = {server_id, server_pub, nonce, tls_fingerprint,
           [client_challenge], pq_public, pq_key_id}
sig    = Ed25519.Sign(server_key, DS("Syna/v0.1/server-hello", payload))
pq_sig = ML-DSA-65.Sign(server_pq, DS("Syna/v0.1/server-hello-v2-pq", payload))
```

The Ed25519 signature covers `pq_public` and the PQ signature covers `server_pub`, so
neither can be stripped or swapped. A v2 hello is rejected by the v1 verifier
(`pq_signature_required`); the client MUST verify both. As with identity documents, the
first v2 hello promotes the pinned server to v2 and a later v1 hello is rejected
(`downgrade`).

The ML-DSA-65 server key is derived from the persisted Ed25519 server seed with
`DS("Syna/v0.1/pq-server-identity-seed", seed_signing)`, so a restart reproduces the same
composite identity and no additional secret is stored. The TLS pin binding remains a second,
independent layer: the client still recomputes `server_id` and the fingerprint from
`server_pub`, compares the fingerprint with its pin, and rejects a hello whose
`server_pub` or `pq_public` changed under an unchanged pin. A client that never offers
`pq-signatures` keeps the v1 response byte for byte; the relay never infers the capability.

Negotiation is carried on the request: a client that offers `pq-signatures` in
`X-Syna-Capabilities` receives the v2 transcript fields in the `GET /v1/server` response
as `pq_server_pub` (1952-byte ML-DSA-65 key, hex) and `pq_hello_sig` (3309-byte signature,
hex), beside the existing `hello_sig`. A client that omits the header receives the classic
response with neither field, byte-for-byte unchanged. `GET /v1/server` advertises
`pq-signatures` in `capabilities` only because the relay can sign both encodings.

**Server profile.** The server's name, avatar, description, and admin list are published
in a signed profile:

```
ServerProfile = {
  1: version: 1,               ; profile schema version
  2: server_pub: bstr32,
  3: server_id: bstr16,
  4: name: tstr,               ; UTF-8, NFC, 1..10 scalar values, <=40 bytes,
                               ; no controls/bidi overrides
  5: avatar_id: bstr16 / null,
  6: avatar_hash: bstr32 / null,
  7: description: tstr,        ; UTF-8, NFC, 0..256 bytes, no controls
  8: admin_ids: [bstr16],      ; current owner/admin Syna IDs, sorted by raw bytes, unique
  9: profile_version: u64,
  10: created_at: u64,
  11: updated_at: u64,
  12: sig: bstr64
}
sig = Ed25519.Sign(server_key,
  DS("Syna/v0.1/server-profile", canonical_cbor(ServerProfile without key 12)))
```

`profile_version` starts at 1 and increments by exactly one on every accepted change to
`name`, avatar, `description`, or `admin_ids`; clients keep the highest version and ignore
rollback. `avatar_id`/`avatar_hash` follow §8 and MUST resolve to a server-owned avatar
uploaded by an owner/admin; both are null if there is no avatar. `admin_ids` is
informational metadata for display: the server's admin table remains the authorization
authority, and clients MUST NOT grant authority from this list. The signature proves the
server key published the values, not that they are honest or moderated. A client verifies
`server_pub`/`server_id` against its pin and verifies the signature before accepting a
profile; a mismatch fails closed.

**Core v2 profile signature (PQ-04).** The `syna-core` `ServerProfile` type that clients
verify carries a second, additive signature layout. v1 keeps keys 1..8 exactly
(`1: version`, `2: server_id`, `3: name`, `4/5: avatar`, `6: profile_version`,
`7: updated_at`, `8: Ed25519 sig` over keys 1..7). v2 sets `1: 2` and adds
`9: server_pub bstr32`, `10: pq_pub bstr1952`, `11: pq_key_id bstr32`,
`12: pq_sig bstr3309`; both signatures cover keys 1..7 plus 9..11:

```
sig    = Ed25519.Sign(server_key, DS("Syna/v0.1/server-profile-v2", keys 1..7,9..11))
pq_sig = ML-DSA-65.Sign(server_pq, DS("Syna/v0.1/server-profile-v2-pq", keys 1..7,9..11))
```

`server_pub` is repeated in the signed payload so the PQ signature binds the Ed25519 key,
and `pq_pub`/`pq_key_id` bind the PQ key into the Ed25519 signature. A v2 profile requires
both; a v1 profile with PQ fields is rejected, and a promoted peer rejects a later v1
profile. The relay derives the v2 encoding from the stored v1 profile fields (same
`profile_version`, name, and avatar), so the two documents can never disagree, and serves
it only to a client that offered `pq-signatures`; every other client keeps receiving the
v1 profile.

`GET /v1/server/profile` requires auth and returns the exact signed `ServerProfile` plus
the server's badge attestations:

```
GET /v1/server/profile
  -> {"profile": base64url(ServerProfile),
      "badges": [base64url(ServerBadge), ...]}
```

The `badges` array is part of the profile response, not the `ServerProfile` signature;
each attestation is independently signed and may be invalid, in which case clients ignore
it. `PUT /v1/admin/server/profile` is an owner/admin admin-API request that updates
`name`, `avatar_id`/`avatar_hash`, and `description`:

```
PUT /v1/admin/server/profile
  {"name": tstr, "avatar_id": hex16 / null,
   "description": tstr, "profile_version": u64}
  -> {"profile": base64url(ServerProfile)}
```

The server checks the admin request signature and role, rejects a stale or equal
`profile_version` with `409 profile_conflict`, verifies that the avatar is a server-owned
upload, increments the version, updates `updated_at`, re-signs with the server key, and
returns the new profile. Changes to `admin_ids` follow the §9 admin-key permission rules
(remote admins cannot change admin keys) and also increment `profile_version`. The server
MUST NOT accept a profile update from an unauthenticated or
non-admin caller. Server-profile updates are rate-limited (Proposed: 10 per server per
hour).

**Server badges.** A badge is a signed attestation by a pinned issuer, not a server
self-claim:

```
ServerBadge = {
  1: version: 1,
  2: kind: u8,                  ; 1 = gold developer, 2 = blue verified
  3: issuer_key_id: bstr16,
  4: issuer_pub: bstr32,        ; Ed25519 issuer key
  5: subject_server_id: bstr16,
  6: issued_at: u64,
  7: expires_at: u64 / null,
  8: statement: tstr,           ; UTF-8, 1..512 bytes, informational
  9: sig: bstr64
}
sig = Ed25519.Sign(issuer_key,
  DS("Syna/v0.1/server-badge", canonical_cbor(ServerBadge without key 9)))
```

The server stores badges as opaque signed attestations; it cannot self-issue one and MUST
reject or omit an attestation whose `issuer_pub` equals its own `server_pub`. Clients
verify `kind`, `issuer_key_id`, `issuer_pub`, `subject_server_id`, `issued_at`,
`expires_at`, and `sig` against issuer keys pinned in the app build. A badge with an
unknown issuer key, a key that does not match the pinned key ID and allowed kind, a wrong
subject, an invalid signature, an expired `expires_at`, a future `issued_at` beyond
5 minutes, or a self-issued badge is treated as absent; `expires_at = null` means no
expiry. Clients show no badge rather than an error. The profile response may carry zero or
more badges; clients MAY display at most one, preferring gold. Badges are not covered by
the `ServerProfile` signature and are not E2EE, moderation, or honesty guarantees. The
protocol defines only the attestation format
and client verification; how badges are applied for or granted is left open (§13).

**Server identity rotation.** A server identity change MUST be an explicit signed
old-to-new proof, never a silent pin change:

```
ServerRotation = {
  1: old_server_pub: bstr32, 2: new_server_pub: bstr32,
  3: old_server_id: bstr16, 4: new_server_id: bstr16,
  5: new_fingerprint: tstr,
  6: not_before: u64, 7: not_after: u64, 8: nonce: bstr16,
  9: old_sig: bstr64, 10: new_sig: bstr64
}
```

Both signatures cover keys 1..8 under `DS("Syna/v0.1/server-rotation")`. The client
verifies both keys, both IDs, the new fingerprint, and the validity window, then displays
the old and new fingerprints and requires explicit user confirmation. Until confirmation,
the client MUST refuse to authenticate to the new identity. A server that cannot produce
the old-key signature is a new identity, not a rotation. The proof is distributed out of
band (for example by the server GUI or QR code).

**Authentication and bearer tokens.** `POST /v1/auth` and the WebSocket `auth` message
verify the same challenge signature:

```
AuthRequest = {
  syna_id: bstr16, device_id: u16,
  nonce_s: bstr32, nonce_c: bstr32, tls_exporter: bstr32,
  sig: bstr64
}
sig = Ed25519.Sign(ik_sign,
  DS("Syna/v0.1/auth", canonical_cbor({
    server_id, syna_id, device_id, nonce_s, nonce_c, tls_exporter})))
```

`nonce_s` is the unexpired value from `GET /v1/server` or WS `hello`; `nonce_c` is 32
fresh random bytes. `tls_exporter` is the 32-byte RFC 9266 exporter for the connection. If
the exporter is unavailable, authentication MUST fail closed; there is no certificate-hash
fallback. The server verifies the identity document, signature, nonce freshness, and TLS
binding, and consumes `nonce_s` atomically. In v1 `device_id` is 0 and the device key is
`ik_sign`. The verifier MUST derive `SynaId::from_public_key(ik_sign)` and reject the
transcript unless it equals the `syna_id` named in the signed payload. The same binding is
required by the owner-transfer and deletion transcript verifiers: the verifying key must
derive the transcript's `from`/`syna_id` field, so a valid signature by another key cannot
be repurposed for a different identity. A defense-in-depth check that an account's stored
identity document/key equals the transcript key belongs in the server authentication path.

`POST /v1/auth` returns `{token, expires_at}`. The token is 32 random bytes, base64url,
stored hashed, valid 24 hours, and bound to one identity, device (`device_id = 0`), and
session generation. It is the single bearer credential for REST, blob HTTPS, and the
WebSocket event channel: `Authorization: Bearer <token>`. Device revocation invalidates
it; re-authentication rotates it. There is one token format and one token verification
path. Clients SHOULD re-authenticate before expiry; an expired or revoked token returns
`401 unauthenticated`. A live token on a stolen unlocked device is device compromise; the
token is not relay-proof by itself.

**WebSocket event channel.** `/v1/events` is only for events and liveness. The server sends
`hello` (`ServerHello`). The client then sends either the signed `AuthRequest` above or
`{token}` for an existing token. Signed auth returns `auth_ok {token, expires_at}` and
mints the same token format as `POST /v1/auth`; token auth returns `auth_ok {expires_at}`.
A failed auth closes the socket. WebSocket close codes are transport-level only (`1000`
normal, `1008` policy, `1011` internal); application errors are `server.notice` messages
with the §10 string codes, never close codes.

After authentication the server sends only:

```
envelope.available {mailbox_id: hex16, seq_range: [first, last]}
group.event      {gid: hex16, event_seq: u64}
server.notice    {code: string, message: string}
```

Events never carry ciphertext or plaintext. `envelope.available` is a hint; the client
fetches envelopes over REST. `group.event` tells the client to fetch events after its last
`event_seq`. `server.notice` reports token expiry, maintenance, or policy changes. On token
expiry the server sends `server.notice {code: "unauthenticated"}` and closes; the client
re-authenticates. WebSocket ping/pong provides liveness.

**UnifiedPush wake channel (optional, non-Google).** A client that has a UnifiedPush
distributor may register its endpoint with `PUT /v1/push`:

```
PUT    /v1/push      {"endpoint": "https://…", "instance": "…"?}   (bearer)
DELETE /v1/push                                                     (bearer)
```

The endpoint is replacement-keyed by identity, so one identity has at most one active
endpoint per relay. Registration is HTTPS-only, ≤2048 bytes, without userinfo or a
fragment, with a public host: localhost/private/link-local IP literals, `.local` names,
and obvious metadata hosts are rejected. The relay never returns the endpoint in any
response and never logs it in full. DNS rebinding cannot be solved by hostname checks
alone and requires resolution-time checks or an egress policy.

On a new mailbox envelope, group message, group join request/decision, or signed group
change, the relay makes a bounded best-effort HTTPS POST (3 s timeout, no redirects) with
no message content:

```
{"server_id": hex16, "mailbox_id": hex16, "ttl": 300}
{"server_id": hex16, "group_id":  hex16, "ttl": 300}
```

Wake requests are coalesced to at most one per endpoint per 5 seconds, rate-limited to 6
per minute per identity with one in flight, and capped at 32 concurrent requests relay-wide.
Failure updates diagnostic counters and never fails the original append. The payload is
only a hint: the client still fetches envelopes/group ciphertext over authenticated REST,
and its existing WebSocket/REST delivery remains the fallback when no distributor is
installed. The wake body is unencrypted because it carries no content; this requires a
distributor that accepts plain wake posts (for example ntfy with anonymous write access to
its `up*` topics). Distributors that require RFC8291 Web Push encryption need the
connector's `pubKeySet` (public key plus auth secret) stored on the relay and a Web Push
encryption implementation, which this version does not provide. A distributor app must be
installed by the user; UnifiedPush is not available on all devices and Syna bundles no
Google Play Services or Firebase component.

**Canonical client endpoints.**

```
GET    /v1/server
GET    /v1/server/profile            (signed ServerProfile + badges)
GET    /v1/server/avatar             (public server avatar; 404 if none)
POST   /v1/auth
POST   /v1/setup
POST   /v1/invites/redeem
PUT    /v1/devices/{device_id}/prekeys
GET    /v1/keys/{syna_id}
GET    /v1/devices/{device_id}/prekeys/count
PUT    /v1/profile                   (signed IdentityDoc; profile_version +1)
GET    /v1/profiles/{syna_id}
POST   /v1/avatars                   (JPEG/PNG/WebP <=2 MiB; avatar_id/hash)
GET    /v1/avatars/{id}              (authenticated; no grant)
POST   /v1/envelopes                 (batch, <=100)
GET    /v1/mailboxes/{id}/envelopes  (after_seq; fixed page 50)
POST   /v1/mailboxes/{id}/acks       (up_to_seq)
GET    /v1/envelopes/{id}/status
POST   /v1/groups
GET    /v1/groups/{gid}/events       (after_event_seq)
GET    /v1/groups/{gid}/messages     (after_seq; fixed page 100)
POST   /v1/groups/{gid}/messages     (MLS application/commit/proposal/welcome)
POST   /v1/groups/{gid}/events       (signed add/remove/role/leave/rename)
PUT    /v1/groups/{gid}/profile      (signed GroupProfile; owner/admin)
GET    /v1/groups/{gid}/profile
POST   /v1/blobs                     (returns server-issued blob_id + upload token)
PUT    /v1/blobs/{id}/chunks/{i}
POST   /v1/blobs/{id}/complete
GET    /v1/blobs/{id}/status
GET    /v1/blobs/{id}                (Range; requires grant)
WSS    /v1/events
```

Both message-fetch endpoints use a fixed page (50 envelopes, 100 MLS
messages). The `limit` parameter is still accepted for older clients but is
ignored, so the page shape depends only on the queue, not on caller policy. A
full page can be shortened by the 4 MiB response cap, and the last page of a
queue is short.

Account lifecycle adds:

```
DELETE /v1/identity
POST   /v1/groups/{gid}/leave        (alias for a signed leave event)
POST   /v1/owner/transfer            (owner bearer + signed transfer transcript)
GET    /v1/me                        (authenticated identity's current relay role)
PUT    /v1/push                      (register UnifiedPush wake endpoint)
DELETE /v1/push                      (remove UnifiedPush wake endpoint)
```

**Owner-managed identity bans (M1).** The owner can block an identity from
authenticating or redeeming an invite:

```
GET    /v1/bans                      (owner bearer; newest first)
POST   /v1/bans                      { "syna_id": hex16, "reason": tstr? }
DELETE /v1/bans/{syna_id}
```

`POST` is idempotent and caps `reason` at 200 characters; a repeat keeps the
original row. Bans are checked before identity lookup in `/v1/auth` and before
invite/setup registration, and all bearer tokens for the identity are deleted in
the same transaction. Enforcement returns `403 {"code":"banned"}`. A ban does
not delete the identity, mailbox, or group membership, so the owner should
remove the member from groups separately. The server owner cannot be banned.

Admin API adds:

```
PUT    /v1/admin/server/profile      (owner/admin; name/avatar/description)
```

The admin API is separate under `/v1/admin/*` and is described below.

**Registration and setup.** Registration is invite-only. The setup token is exactly 10
Crockford base32 characters total (9 random + 1 checksum), displayed `XXXXX-XXXXX`, valid
15 minutes, one use, and stored only as an Argon2id hash with salt, `token_id`, and an
attempt count. Exactly one setup token is active. The first successful redemption binds
the owner identity, which is the initial administrator. The setup code is never accepted
by the normal join screen. Invite codes are 10 Crockford base32 characters (9 random + 1
checksum), displayed `XXXXX-XXXXX`, valid 7 days by default, one use (`max_uses = 1`),
revocable, and stored as an Argon2id hash.

`POST /v1/setup` and `POST /v1/invites/redeem` take the same registration body; only the
code class and the resulting role differ:

```
RegistrationRequest = {
  "syna_id": hex16,
  "device_id": 0,
  "idoc": base64url(IdentityDoc),
  "signed_prekey": base64url(SignedPreKey),
  "one_time_prekeys": [base64url(OneTimePreKey), ...],
  "nonce_s": base64url32,
  "admission_id": hex16 / null,   ; required for an invite, null/absent for setup
  "code": "XXXXX-XXXXX",
  "sig": base64url64
}
```

The identity document carries the identity public keys, `device_id`, display name,
avatar ID/hash, and profile version. The request also carries the SPK and 0-100 OPKs. The
signature binds all registration material:

```
reg_material = H(DS("Syna/v0.1/reg-material",
  canonical_cbor({idoc, signed_prekey, one_time_prekeys})))
token_hash = H(DS("Syna/v0.1/reg-token", utf8(normalized_code)))
sig = Ed25519.Sign(ik_sign, DS("Syna/v0.1/register",
  canonical_cbor({server_id, syna_id, device_id, nonce_s,
                  admission_id, token_hash, reg_material})))
```

`normalized_code` removes hyphens and uppercases the Crockford characters. `token_hash`
commits to the presented code without placing the code itself in the signed transcript.
The server verifies the Syna ID, identity document, profile bounds, prekey signatures and
expiry, signature, nonce freshness, ban state, and code validity, then consumes the nonce
and the code atomically in one transaction. An already-consumed nonce is `409 replay`. A
code that is unknown, expired, revoked, or consumed by another identity is `404
setup_invalid`/`404 invite_invalid`. A fresh signed retry with the same consumed code and
identical registration material for the same identity is idempotent and may return a
rotated token; a different identity or different material is `409 conflict`.

**M1 implementation note.** The shipped admission body is
`{bundle, code, nonce, signature, invite_id?}`, where `bundle` is the base64url
canonical `PreKeyBundle` and `nonce` is the 64-hex single-use value from
`GET /v1/server`. The 128-hex Ed25519 `signature` covers
`AdmissionTranscript = canonical_cbor({server_id, nonce, mode, invite_id,
bundle_sha256})` under `DS("Syna/v0.1/admit-identity", …)`, with `mode` 1 for setup
and 2 for invite and `bundle_sha256 = SHA-256(exact bundle bytes)`. The server verifies
the bundle, code hash, and document/ID match before consuming the nonce and registering.
The multi-OPK registration payload and `token_hash` transcript above are the target
shape, not yet shipped.

`POST /v1/setup` succeeds only while the server is unclaimed and returns
`{token, expires_at, server_id, role: "owner", identity_id, device_id, mailbox_id}`.
`POST /v1/invites/redeem` succeeds after the server is claimed and returns the same shape
with `role: "member"`. The returned token is the normal 24-hour bearer token. The server
creates the v1 device row as a future-compatible mirror with `device_id = 0`; there is no
separate device key.

**Invite and setup links.** Links use these fields:

```
syna://invite?v=1&h=<url>&fp=<fingerprint>&i=<id>&c=<code>
syna://setup?v=1&h=<url>&fp=<fingerprint>&c=<code>
```

**M1 implementation note:** the shipped QR/link format is
`syna://setup?url=<urlencoded-base-url>&code=<code>&mode=setup|invite&fp=<tls-cert-sha256-hex>`.
The `fp` value is the SHA-256 of the TLS leaf certificate, not the 16-byte Syna server
identity fingerprint. See `server/AVATARS.md` and `android/app/src/main/java/com/syna/app/data/SetupLink.kt`.

`h` is the percent-encoded HTTPS base URL, `fp` is the §9 Crockford fingerprint, `i` is
the invite ID as 32 lowercase hex characters (not the inviter's Syna ID), and `c` is the
code. The invite preview fetches the inviter, role, and expiry from the server. The
fingerprint commits to `server_pub`; links do not carry `server_pub`. The client fetches
`GET /v1/server`, verifies that `server_pub` derives `server_id` and `fp`, and only then
redeems. Setup links are for the Android claim flow (ONB-04 / SRV-00); the setup code is
displayed by the server GUI and redeemed by the client, never by the normal join screen.
All `syna://` links are untrusted input: another app can claim the scheme, so the
fingerprint check, not the link handler, is the security boundary.

**Owner recovery.** A local-only, audited break-glass command
`reset-owner`/`unclaim` lets the host operator clear a mistaken or malicious first claim.
It requires filesystem or console access, bypasses the remote admin API, invalidates the
current owner/admin sessions and tokens, and cannot decrypt content or restore client keys.
It is not a remote recovery path.

**Prekeys.** Prekey endpoints require the bearer token; `GET /v1/keys/{syna_id}` is
authenticated so unauthenticated clients cannot drain OPKs.

```
PUT /v1/devices/{device_id}/prekeys
  X-Syna-Capabilities: pq-signatures                    ; optional client offer
  {"bundle": base64url(PreKeyBundle),
   "nonce": hex64, "signature": hex128,
   "signature_pq": hex6618,                             ; v2 transcript signature
   "update_kind": "prekey" | "profile", "clear_one_time_prekey": bool,
   "one_time_prekeys": [base64url(OneTimePreKey), ...],       ; additive batch
   "pq_one_time_prekeys": [base64url(PqOneTimePreKey), ...]}  ; v2 additive batch
  -> 204

GET /v1/keys/{syna_id}[?require_opk=true][&require_pq_opk=true]
  X-Syna-Capabilities: pq-signatures       ; optional; v2 document when offered
  -> {"bundle": base64url(PreKeyBundle),   ; at most one OPK of each kind
      "remaining_opks": n, "replenish": bool,
      "remaining_pq_opks": n, "pq_replenish": bool,
      "spk_expires_at": u64, "spk_rotation_due": bool}

GET /v1/devices/{device_id}/prekeys/count
  -> {"opk_count": n, "spk_expires_at": u64}
```

`device_id` MUST be 0 in v1. Upload and count are allowed only for the authenticated
device; upload validates signatures and stores at most 200 unused OPKs per device for 90
days, dropping the oldest ids beyond the cap. The additive `one_time_prekeys` batch is
backward compatible: 0.1.7 clients omit it and still store the OPK embedded in `bundle`.
`GET /v1/keys/{syna_id}` claims one OPK with a single transactional `DELETE ... RETURNING`;
two concurrent senders never receive the same key, and a claimed id is never claimable
again even if a client re-signs a stale batch. If none exists the bundle carries `opk: null`
and `remaining_opks: 0`; the initiator applies the §3 fail-closed policy, or passes
`require_opk=true` to receive `409 prekey_unavailable`. Prekey fetch is rate-limited per
requester/target (Proposed: 3 per pair per day). A lost OPK response loses that OPK; the
initiator must re-fetch subject to the limit or fail, not downgrade.

A v2 upload uses the same route and body with a v2 `bundle` and the ML-DSA-65 update
signature in `signature_pq`; the relay also accepts the additive `pq_one_time_prekeys`
batch (up to 200 canonical `PqOneTimePreKey` values) and the PQ-OPK inside `bundle`. The
PQ pool follows the same 200-key/90-day/atomic-claim rules and reports
`remaining_pq_opks` / `pq_replenish`; `require_pq_opk=true` fails closed with
`409 pq_prekey_unavailable` instead of a PQSPK-only last resort. The relay serves the
stored v2 bundle only to a client that offered `pq-signatures`; other clients get the
retained classical view, or `409 pq_signatures_required` when the identity never had one.
A v2 device cannot be downgraded to a v1 bundle (`409 prekey_version_rollback`), and a v2
identity document cannot be replaced by a v1 one through an update.

**Profiles and avatars.** Avatar upload and fetch use the §8 surface:

```
POST /v1/avatars
  Content-Type: image/jpeg | image/png | image/webp
  body: raw image, <=2 MiB
  -> {"avatar_id": hex16, "avatar_hash": base64url32,
      "content_type": tstr}

GET /v1/avatars/{id}
  -> raw image bytes, Content-Type, ETag, Cache-Control
```

Both require the bearer token; the local Server GUI may use its local admin token for a
server-owned avatar upload. There are no grants; any authenticated identity may fetch
an avatar ID it is given. `GET /v1/server/avatar` is the unauthenticated public alias for
the current server avatar. Avatar validation, dimensions, limits, cache headers, and
ownership rules are in §8.

A profile update is the full signed identity document:

```
PUT /v1/profile
  {"profile": base64url(IdentityDoc)}
  -> {"profile": base64url(IdentityDoc), "updated_at": u64}

GET /v1/profiles/{syna_id}
  -> {"profile": base64url(IdentityDoc), "updated_at": u64}
```

`PUT /v1/profile` requires auth; the authenticated identity MUST match the document's
`ik_sign`/Syna ID. The server verifies the identity-document signature, name bounds,
avatar ownership and hash, and that `profile_version` is exactly the stored version + 1
with a later `created_at`. It stores and returns the exact signed bytes and MUST NOT rewrite
them. An identical retry is idempotent; a stale, equal, or conflicting version or
different bytes at the same version is `409 profile_conflict`; an unresolvable avatar is
`400 invalid_request`. Profile updates are rate-limited (Proposed: 10 per identity per
hour). `GET /v1/profiles/{syna_id}` requires auth, returns the current signed document,
and is exact-ID only: there is no profile search or directory. Profiles are
server-visible metadata; the server may display name/avatar but MUST NOT use them for
authorization and MUST NOT log them by default. Clients MUST NOT put message plaintext in
profile fields.

**Groups.** Group events are submitted and fetched over REST.

```
POST /v1/groups
  {"event": base64url(GroupEvent)}       ; create, epoch 0
  -> {"gid": hex16, "event_seq": u64, "epoch": 0}

GET /v1/groups/{gid}/events?after_event_seq=<u64>&limit=<n>
  -> {"events": [{"event_seq": u64, "event": base64url(GroupEvent)}],
      "next_after_event_seq": u64, "has_more": bool}

POST /v1/groups/{gid}/events
  {"event": base64url(GroupEvent)}       ; signed add/remove/role/leave/rename/transfer
  -> {"event_seq": u64, "epoch": u64}
```

The server verifies the event signature and `gid`, checks the actor against its mirror,
rejects a `create` with an existing `gid`, stores the exact signed bytes, and assigns
`event_seq` in storage order. `event_seq` is only a sync cursor; it never enters `mh`,
event hashes, signatures, or envelope AAD. A stale or competing event returns `409
membership_changed` or `409 conflict`; the client re-fetches and re-verifies. Event fetch
is limited to 100 events or 4 MiB per response. A removed member may fetch up to and
including its removal event. `POST /v1/groups/{gid}/leave` takes the same
`{"event": base64url(GroupEvent)}` body with action `leave` and is an alias for
`/events`.

Group display metadata uses a separate signed profile:

```
PUT /v1/groups/{gid}/profile
  {"profile": base64url(GroupProfile)}
  -> {"profile": base64url(GroupProfile), "updated_at": u64}

GET /v1/groups/{gid}/profile
  -> {"profile": base64url(GroupProfile), "updated_at": u64}
```

`PUT` requires auth and a valid `GroupProfile` signature by an actor who is owner/admin
in the server mirror; the actor's role is not trusted from the document. The server
verifies the `gid`, the version (first profile is 1, otherwise stored version + 1), that
`name` matches the current membership-log name (otherwise `409 profile_conflict`; a name
change still requires the signed `rename` event), and that the avatar is owned by the
actor or unchanged from the current profile. A non-owner/admin is `403 forbidden`; a stale
version or name is `409 profile_conflict`. The server stores the exact signed bytes and
MUST NOT alter them. Group-profile updates are rate-limited (Proposed: 10 per group per
hour). `GET` is visible to current members and to a former member up to its removal event.
Clients verify the signature, actor role in their verified event log, name against the
log, avatar hash, and monotonic version; an invalid or unauthorized profile MUST NOT be
applied. Group profiles are server-visible metadata and do not change `epoch` or `mh`.

`POST /v1/envelopes` checks a group send's `gid`, `ge`, and optional `mh` against the
mirror. A stale `ge` returns `409 membership_changed`; the client re-verifies the log and
re-encrypts with fresh ratchet state, a new `mid`, and a new `envelope_id`. The client
chooses fan-out recipients from its verified event log, not from a server roster. The
server is a routing mirror, not a verification authority. There is no server-wide member
directory endpoint; key lookup is by exact Syna ID and group events are visible only to
members and former members with a verified event.

**Envelopes and mailboxes.** A mailbox is one recipient Syna ID in v1 (`device_id = 0`).
`POST /v1/envelopes` is a batch of at most 100 items:

```
POST /v1/envelopes
{"envelopes": [
  {"envelope_id": hex16, "mailbox_id": hex16,
   "ttl_seconds": u32, "blob_ids": [hex16, ...],
   "envelope": base64url(Envelope)}
]}
-> {"accepted": [{"envelope_id": hex16, "seq": u64,
                  "accepted_at": u64, "expires_at": u64}],
     "rejected": [{"envelope_id": hex16, "status": u16, "code": tstr,
                   "retry_after": u64 / null}]}
```

`envelope_id` is a client-generated 16 random-byte server-visible idempotency key; `mid`
remains inside the E2EE envelope for client replay detection. The batch is per-item, not
atomic: each item is validated and committed independently, so a full or banned mailbox does
not block delivery to other group members. The response reports accepted and rejected items;
the client retries a rejected item with the same `envelope_id` and ciphertext. A request-level
failure (malformed batch, authentication, or size) rejects the whole request; an item-level
failure rejects only that item. Idempotent duplicates are not errors. Idempotency is scoped
to `(mailbox_id, sender_tag, envelope_id)`, so another sender reusing the same
visible id is an independent message and both are delivered; the id is 1..64 lowercase hex
and its bytes count toward the mailbox quota. The server checks
`mailbox_id` against `hdr.rid`, the authenticated identity against `hdr.sid`, `did`/`rdid`
against 0, size, version, suite, and group `gid`/`ge`/`mh`. It may decode the outer `Header` for routing and group checks but
MUST NOT decrypt or interpret `ct`. It assigns a per-mailbox `seq` in arrival order and
creates blob grants in the same transaction.

A duplicate `(sender_tag, envelope_id)` with identical envelope bytes, mailbox, and
`blob_ids` returns the original `seq`. The same `envelope_id` with different bytes or
mailbox is `409 conflict`. Envelope send dedupe is retained 7 days; after that, a retry is
not idempotent, and clients MUST NOT retry an envelope send after the dedupe window.
Other request idempotency keys are retained 24 hours; admin request idempotency is retained
7 days. Client replay and skipped-key state is independent of this server retention: a
duplicate delivered after the server dedupe window is rejected by the client, not accepted
as a new message.

```
GET /v1/mailboxes/{id}/envelopes?after_seq=<u64>&limit=<n>
  -> {"envelopes": [{"seq": u64, "envelope_id": hex16,
                     "envelope": base64url(Envelope),
                     "received_at": u64, "expires_at": u64}],
      "next_after_seq": u64, "has_more": bool}

POST /v1/mailboxes/{id}/acks
  {"up_to_seq": u64}
  -> {"up_to_seq": u64}

GET /v1/envelopes/{envelope_id}/status
  -> {"envelope_id": hex16, "mailbox_id": hex16, "seq": u64,
      "state": "pending"|"acked"|"expired", "expires_at": u64}
```

Fetch and ack require the authenticated mailbox to match `{id}`. Fetch returns ascending
`seq` and uses a fixed page of 50 envelopes, capped at 4 MiB per response. A
client-supplied `limit` is accepted for compatibility but ignored, so the page
shape cannot mirror a caller-chosen batching window. The 4 MiB byte cap can end
a page before 50 entries when individual envelopes are large, and the final
page of a queue is short because the queue ended; neither can be padded without
changing the response framing. The cursor is `after_seq`. Acks are contiguous and monotonic: `up_to_seq` acknowledges every
`seq <= up_to_seq`, is idempotent, and is sent only after durable local commit. A duplicate
ack is `200`, not a `replay` error. Ack does not delete blob grants; the server may delete
acked envelopes. Status is per recipient envelope and is visible only to the sender: a
group message may be `acked` for some members and `expired` for an offline member who did
not return before TTL.

**Ordering, retries, TTL.** Per-mailbox `seq` is the only ordering guarantee; ratchet
counters handle cryptographic order. Retries use 1 s–5 min jittered backoff; retry 5xx and
timeouts, not other 4xx except `429 rate_limited` and `503 unavailable` with
`Retry-After`. TTL default is 30 days, maximum 90 (Proposed). Queues hold at most 10,000
envelopes or 1 GiB per identity (Proposed); otherwise `507 queue_full`. Expired envelopes
are marked `expired` in status, then deleted. Only ciphertext and metadata are stored;
bodies are never logged.

**Server-owner transfer (M1).** The relay owner role (`identities.role`) is separate from
MLS group ownership. The current owner submits
`{"syna_id", "timestamp", "nonce", "signature"}` to `POST /v1/owner/transfer` with its
bearer token. `signature` is Ed25519 over
`DS("Syna/v0.1/owner-transfer", canonical_cbor({1: server_id bstr16, 2: from bstr16,
3: to bstr16, 4: timestamp u64, 5: nonce bstr32}))`. The target must be a current unbanned
member other than the caller; the timestamp must be within five minutes. The server
consumes the 32-byte client nonce once from a bounded replay cache after signature and
role checks, then promotes the target and demotes the old owner in one transaction. Tokens
are identity-bound and survive. Success returns
`{"owner_id","previous_owner_id"}`; failures are `400 invalid_transfer_signature`,
`403 forbidden`, `409 owner_transfer_invalid`, or `409 transfer_replay`. `GET /v1/me`
returns `{"syna_id","role"}` for the authenticated identity. Group roles and membership are
unchanged by this endpoint.

**Account deletion and leave.** `DELETE /v1/identity` requires a valid bearer token plus
a fresh identity signature over a canonical deletion transcript containing `server_id`,
`syna_id`, a single-use nonce, a timestamp, and the action. It is idempotent and returns
`204`. It is rejected with `409 groups_pending` while the identity is an active group
member and `409 owner_transfer_required` while it is the server owner; the client must
leave/transfer first. A server-owner transfer only clears the relay-owner precondition; an
identity that still owns a group remains blocked by `groups_pending` until the separate
group transfer or leave flow completes. On success the server erases the profile/display
name and user
avatar references, revokes sessions and devices, deletes the mailbox, queued envelopes,
prekeys, pending uploads, and grants, and marks the identity as a tombstone. Avatars
referenced by a current group/server profile are retained until replaced or the
group/server is deleted (§8). Committed blobs uploaded by the identity expire at TTL;
grants held by other recipients continue until TTL or confirmed download. The tombstone
keeps the Syna ID and public key while referenced by signed group history and gets a purge
review after 180 days. The server cannot rewrite signed
group logs or delete copies held by other members; those members see an unreachable
identity. The client MUST delete local keys and history as part of the same user action.
There is no recovery, and deleting on the server does not delete recipients' copies.
`POST /v1/groups/{gid}/leave` is the explicit leave alias described above.

**Admin boundary.** The local admin API is a Unix socket or loopback listener with a 0600
token for Compose Desktop. Remote admin requests are Ed25519-signed by an allowlisted
admin key over canonical CBOR:

```
AdminRequest = {
  1: version: 1,
  2: server_id: bstr16,
  3: method: tstr,
  4: path_and_query: tstr,
  5: timestamp: u64,
  6: nonce: bstr16,
  7: body_sha256: bstr32,
  8: key_id: bstr16
}
sig = Ed25519.Sign(admin_key, DS("Syna/v0.1/admin", canonical_cbor(AdminRequest)))
```

The signature and key ID travel in `X-Syna-Admin-Signature` (base64url) and
`X-Syna-Admin-Key-Id` (hex); the timestamp and nonce travel in
`X-Syna-Admin-Timestamp` (decimal Unix milliseconds) and `X-Syna-Admin-Nonce`
(base64url). The client signs the normalized path and query: an absolute
path beginning `/`, query parameters sorted by name then value, percent-encoded with
uppercase hex, and a SHA-256 of the exact body bytes. The server applies the same
normalization, rejects ambiguous or non-normalized forms, checks `server_id` to prevent
cross-server replay, checks `timestamp` within ±300 s, and keeps a nonce cache.

Remote admins cannot change admin keys, download or restore backups, rotate the server
identity, or change network/TLS settings; the local-vs-remote permission matrix in
`docs/server.md` is normative. Admin endpoints expose metadata, invites, bans, storage,
backups, and audit logs, and MUST NOT expose envelope/blob plaintext, client keys, or
decryption endpoints. Actions are append-only audited (actor, action, target, time,
result) with no content. The local break-glass CLI can reset admin keys/tokens and
reset-owner/unclaim but cannot decrypt.

**Backup.** Server backups are encrypted with Argon2id + AEAD and contain the database,
blobs, server identity key, admin configuration, and audit log. They MUST NOT contain live
bearer tokens, session tokens, or setup tokens; those are rotated on restore. A restore can
resurrect deleted ciphertext and metadata, and old backups remain sensitive.

## 10. Errors, versioning, and crypto agility

| HTTP | `code` | Meaning | Retry |
|---|---|---|---|
| 400 | `invalid_request` | Malformed JSON/CBOR, field, or size | No |
| 400 | `invalid_challenge` | Address-change `challenge` is not exactly 64 hex characters | No |
| 400 | `unsupported_version` | Unknown `v`, suite, or endpoint version | No |
| 400 | `bad_signature` | Invalid identity, prekey, event, profile, badge, or admin signature | No |
| 400 | `invalid_transfer_signature` | Malformed, stale, or unverifiable server-owner transfer transcript | No |
| 400 | `badge_invalid` | Malformed badge in the admin badge store; clients ignore invalid badges | No |
| 401 | `unauthenticated` | Missing/expired token or bad auth signature | Re-auth |
| 403 | `forbidden` | Authenticated but not allowed | No |
| 404 | `not_found` | Unknown identity, profile, avatar, blob, envelope, or grant | No |
| 404 | `invite_invalid` | Unknown, expired, or used invite | No |
| 404 | `setup_invalid` | Unknown, expired, used, or already-claimed setup token | No |
| 409 | `conflict` | `envelope_id` or chunk reuse with different bytes; duplicate registration | No |
| 409 | `profile_conflict` | Stale/equal profile version or group-profile name mismatch | Re-fetch profile |
| 409 | `membership_changed` | Stale group epoch or competing event | Re-sync/re-encrypt |
| 409 | `group_full` | Group member cap reached | No |
| 409 | `groups_pending` | Active group membership must be left before identity deletion | Leave groups |
| 409 | `owner_transfer_required` | Server owner must transfer before identity deletion | Transfer |
| 409 | `owner_transfer_invalid` | Server-owner transfer target is self, unknown, deleted, or banned | No |
| 409 | `transfer_replay` | Server-owner transfer nonce was already used | No |
| 409 | `prekey_unavailable` | No OPK; SPK-only disallowed or SPK expired | Re-fetch |
| 409 | `pq_prekey_unavailable` | No PQ-OPK; PQSPK-only last resort disallowed | Re-fetch |
| 426 | `v2_required` | Relay runs the opt-in v2-only mode and the client used a v1 bundle or envelope | Upgrade the client |
| 401 | `invalid_sealed_token` | Sealed delivery token is unknown, expired, or for another mailbox | Obtain a fresh token |
| 409 | `sealed_token_used` | Sealed delivery token was already used with a different envelope id | Use a fresh token |
| 429 | `sealed_token_quota` | Recipient has too many active sealed tokens or asked for too many | Revoke or wait for expiry |
| 409 | `prekey_version_rollback` | A v2 device tried to publish a v1 bundle | No |
| 409 | `replay` | Replayed nonce, code, or message | No |
| 413 | `too_large` | Envelope, header, blob, or batch limit | No |
| 413 | `avatar_too_large` | Avatar over 2 MiB or over the dimension limit | No |
| 415 | `unsupported_media` | Avatar is not JPEG/PNG/WebP, including SVG/HTML | No |
| 429 | `rate_limited` | Rate limit exceeded; `Retry-After` | Yes |
| 500 | `internal` | Server fault | Yes |
| 503 | `unavailable` | Overload or maintenance; `Retry-After` | Yes |
| 507 | `queue_full` | Recipient identity queue full | Later |
| 507 | `mailbox_full` | Recipient mailbox/device queue full | Later |
| 507 | `quota_exceeded` | Per-identity blob quota exceeded | No |

Error responses are JSON `{"code": "...", "message": "...", "request_id": "..."}`. `code`
is stable and is what clients branch on; `message` is human-readable and not stable.
`Retry-After` is present for `429` and `503`. An idempotent duplicate ack or envelope
retry returns `200` with the original result; a genuine replay (nonce, code, or
ciphertext) returns `409 replay`.

The numeric `1000`-series identifiers are not HTTP statuses or WebSocket close codes in
v0.1. They are reserved only for in-band application errors encoded inside canonical CBOR
if a future peer-to-peer operation defines them. They MUST NOT be used as WebSocket close
codes; WebSocket close codes remain transport-level (`1000`, `1008`, `1011`).

**Versioning.** `v = 0x0001` is v0.1; the `/v1` HTTP path is the major transport version.
Reject a different major. v0.1 rejects unknown fields; a future minor may add negotiated
optional fields once both sides advertise support. Any non-optional wire change requires a
major version. `suite` is in the transcript and AAD, so it cannot change without a
different SK or AEAD failure. Clients use a local allowlist and MUST NOT accept a
server/peer downgrade.

The three version-like numbers are deliberately independent (also §1.1):

| Knob | Where it is checked | What a mismatch does |
| --- | --- | --- |
| `ENVELOPE_VERSION` (`Header.v`) | `Header::from_value` checks key 1 before any other v1 field rule | `UnsupportedVersion`. It does not try the v1 shape or fall back. |
| Protocol generation (`v0.1.2`) | Release metadata and `docs/compatibility.toml`, not the wire | A peer cannot negotiate it away. It describes a prekey/SPK behaviour boundary, not an envelope. |
| Capability bits (`Capabilities`) | `core/src/capability.rs`, intersection only | An unknown token, duplicate token, or undefined bit is an error; an empty intersection makes `require` fail. The caller never receives a capability the peer did not advertise. |
| `MESSAGE_BODY_VERSION` / kind | `MessageBody::from_value` | Unknown body version or kind 8+ is `UnsupportedVersion`/`UnsupportedKind`; the body is dropped, not displayed. |
| Group state/event `version` | `GroupMembership::validate` and `GroupEvent::from_value` | `UnsupportedVersion` before signature verification or apply; the local state is unchanged. |

**Mixed-version behaviour, exactly.**

- A v1 client receiving a future envelope (`Header.v != 1`) rejects it with
  `UnsupportedVersion`; it does not decode the rest of the map first. The same
  happens for suite 3 or an unknown suite, so a newer suite cannot be treated as
  classic. Suite 2 is parsed only as PQXDH: it is never interpreted with the v1
  key schedule, and a v2 bundle/init is rejected by the classic APIs (see §3.1
  and §4.1). A relay that has not implemented PQ-03 rejects a v2 bundle upload
  with `unsupported_version`; a PQ-03 relay accepts it and serves v2 to v2
  peers without ever rewriting it as v1 (§3.1).
- An unknown envelope field, unknown nested header field, unknown `MessageBody`
  field, or an unknown `MessageKind` is rejected. There is no "ignore and
  continue" path on the message decoders.
- A group state or event with a different `version` is rejected with
  `UnsupportedVersion`; no event is applied and the membership hash stays the
  same. Group state has no partial-apply path.
- Capability negotiation is an intersection. Once a peer and this build agree on
  a bit, a later advertisement that drops it produces a new intersection without
  the bit, and `require` fails. There is no sticky "we already had it" fallback
  and no default-on capability.
- MLS group state is not versioned in the Syna envelope; every member of an MLS
  group must run a build that understands the same MLS ciphersuite. A mixed
  build set cannot join the same group, and the `GroupMembership.version` field
  gates the signed roster, not the MLS key schedule.
- A future additive feature uses a capability bit (negotiated) or a new message
  kind/body version (rejected by old clients as above). Only an incompatible
  envelope layout may bump `ENVELOPE_VERSION`, and that requires a new
  generation row in `docs/compatibility.toml`.

Tests for this policy live in `core/tests/versioning.rs`; the capability parser
has its own unit tests in `core/src/capability.rs`.

**Agility.** New suites require a registry value, transcript, vectors, and audit. A
session never changes suite mid-stream. Suite 2 is the X25519+ML-KEM-768 PQXDH
spike; it has its own transcript and is capability-gated off by default. It is
not a PQ ratchet and does not by itself justify a post-quantum secrecy claim.
No home-grown primitive or unauthenticated encryption.

## 11. Test-vector plan

Test vectors are checked in as named Rust constants in integration tests with fixed inputs
and hex outputs; a published JSON manifest may mirror them. Tests never generate expected
values.

**M1 implementation note.** `core/tests/vectors.rs` ships fixed known-answer tests for
RFC 8032 Ed25519 test 1, RFC 7748 X25519 test 1, NIST AES-256-GCM cases 13/14, canonical
CBOR bytes, Syna ID derivation/human encoding, and server ID/fingerprint derivation.
`core/tests/transcript_vectors.rs` adds the canonical payload, domain-separated signing
bytes, and Ed25519 signature for auth, admission, and identity-deletion transcripts.
`core/tests/group_event_vectors.rs` locks create/add event bytes, signatures, the event
construction input, and the membership hash chain.

`core/tests/wire_vectors.rs` adds fixed regression vectors for the encrypted wire formats:
canonical `MessageBody` CBOR for text with reply and TTL, text with burn, image and file
attachment descriptors, and a signed profile body; canonical `Header` and `Envelope` bytes
plus the exact `envelope-aad` input for 1:1 and group-routed ratchet envelopes; the shipped
receipt payload (version plus sorted, deduplicated message IDs); and the fixed signed
`IdentityDoc` carried by a profile body. The vectors cover optional-key omission in
`MessageBody`, and reject a reordered non-canonical body, a tampered envelope header, a
tampered ciphertext, and a ciphertext opened under the wrong AAD. Expected values are
checked-in constants generated once from the fixed inputs shown in the test; they still
need independent review before the protocol freezes. Tests never generate expected bytes
or signatures at run time.

`core/tests/control_vectors.rs` adds fixed regression and negative vectors for the
optional reply and the reaction/edit control bodies. Positive vectors lock canonical
`MessageBody` bytes for text with reply and TTL, image with reply, plain text that omits
keys 6-12, a reaction against a fixed `mls:<groupIdHex>:<seq>` target for each of the six
allow-listed emoji plus a direct `protocolId` target, and an edit with a fixed target and
replacement text. Each asserts hardcoded hex, decode/re-encode byte equality, top-level
key order, `version = 1`, and kind 0/1/5/6, plus the nested `ReplyRef` (keys 1-2) and
`AttachmentDescriptor` (keys 1-9) key order. Negative vectors reject unknown or empty
reaction emoji, missing/empty/oversized (>96-byte) reaction targets, forbidden text,
attachment, profile, reply, TTL, burn, and cross-kind fields on reactions and edits,
replies on profile bodies, missing or oversized edit targets/text, and reordered,
non-shortest-integer, or trailing-byte CBOR. The text/reply/TTL and bare attachment cases
in `wire_vectors.rs` are not repeated byte-for-byte; this file uses distinct fixed inputs.

`core/tests/ratchet_vectors.rs` adds fixed session and ratchet known-answer tests. It locks
the X3DH transcript hash `TH_pre`, `SK`, `session_id`, the `init-nonce` AEAD nonce, and the
initial root/send chain for fixed Alice/Bob identity and DH secrets, signed-prekey and
one-time-prekey secrets/IDs, `EK_A`/`RK_A0`, `init_nonce`, server ID, timestamps, and a fixed
SESSION_INIT envelope; `session::accept` must accept that envelope and reproduce the
serialized responder state byte-for-byte. `SK` and `TH_pre` have no public accessor; the
test recomputes them from the documented inputs and checks the derived `session_id` and
initial state against `accept`. It also locks the first ratchet message key, next
chain key, nonce, header fields, exact AAD, and fixed ciphertext; a three-message 1:1
sequence spanning two DH ratchets with fixed message keys, nonces, headers, ciphertexts,
and post-operation state hashes; canonical session-state bytes/hashes and round-trip for
fixed initiator, responder, and send-ready states; and rejection without state change of a
wrong session ID, wrong AAD, tampered header/ciphertext, and replay (including replay after
state restore). Because `session::initiate` draws random `EK_A`/`RK_A0`/`init_nonce`/`mid`
and `Session::encrypt` draws a fresh `mid` (and a DH ratchet keypair when starting a sending
chain) with no test-RNG injection, the fixed SESSION_INIT envelope is assembled from fixed
`EK_A`/`RK_A0`/`init_nonce` inputs using the documented KDF and validated by `accept`; the
multi-message envelopes are captured once from production encryption and frozen.
Encryption-side tests assert the deterministic message keys, nonces, header fields, AAD
construction, and state hashes; the random 16-byte `mid` and fresh ratchet public keys remain
non-deterministic on the wire.

**Still open before v1.** Deterministic test-RNG injection for `session::initiate` and
`Session::encrypt`, so production SESSION_INIT and ratchet wire bytes can be regenerated
without freezing captured envelopes; out-of-order/skipped-key and replay-window boundary
vectors; and group-tagged ratchet vectors. The `Payload` union wrapper, `MessagePayload`,
`TypingPayload`, and `GroupMessage` are not implemented in the current core, so their
fixed bytes/signatures and the §6 receipt `gid`/`state`/`created_at` form remain
unshipped; the shipped receipt is `{1: version, 2: [mid…]}` sorted and deduplicated, and
typing is an empty ratchet payload. New M1 groups use MLS application messages carrying
raw `MessageBody` bytes, not `GroupMessage`. The current `MessageBody` and
`AttachmentDescriptor` layouts also differ from the §6/§8 schemas
(for example, the descriptor has keys 1-9 with `key`, `nonce_prefix`, `mime`, `file_name`,
and `duration_ms`, not the chunk/ciphertext-hash fields in §8); `expires_in_ms` accepts
1 ms..7 days instead of the three §6 values; text is capped at 8,000 scalars/16,000 bytes
rather than 64 KiB; and unknown map fields are not rejected. The v1 null-`sig` rule and the
rejection of reserved type 5 are also not enforced by the envelope decoder. Schema
reconciliation and then vectors are required. Padding/unpadding, attachment chunk
nonce/AAD/hashes, production-`initiate` SESSION_INIT regenerated from injected test RNG
(the fixed vector here is assembled from fixed inputs and checked by `accept`), target
`GroupMessage` signature/body hash, `GroupProfile`, server hello/rotation, and
`ServerProfile`/`ServerBadge` vectors also remain. Control-body gaps also remain:
receiver-side author/state authorization for edits and reaction aggregation are client
policy with no vectors, the fixed targets are opaque strings rather than
reference-construction vectors, and group-routed (MLS application) control bodies have no
separate vectors; the body decoder also still ignores an unknown control map field instead
of rejecting it.

- **Primitive vectors:** RFC 7748 X25519 (including all-zero rejection), RFC 8032
  Ed25519, RFC 5869 HKDF-SHA256 cases, and NIST AES-256-GCM CAVP vectors. Add Wycheproof
  cases where available.
- **Syna known-answer tests:** ID derivation/checksum/base32 round-trip; server
  fingerprint display and `server_id`; identity-document signature with avatar ID/hash and
  `PUT /v1/profile` version increments/rollback; avatar byte hash, ETag, and
  media-type/dimension rejection; SPK/OPK signatures; X3DH `SK`, `TH_pre`, and `session_id`,
  initial ratchet root/chain, per-message `(MK, CK, nonce)`, and a fixed
  multi-message/multi-DH-ratchet sequence (shipped in `core/tests/ratchet_vectors.rs`);
  envelope canonical bytes and AAD; payload-union tags and
  every v1 body (`MessagePayload`, `GroupMessage`, `ReceiptPayload`, `TypingPayload`);
  voice `AttachmentDescriptor` with `duration_ms`; `MessageBody` TTL/burn `disappearing`
  settings and the `opened` receipt; burn sender/group completion transitions including
  the 24-hour fallback; padding/unpadding; group event hash chain and `mh`;
  group message signature/body hash; `GroupProfile` signature, actor authorization, and
  version; group leave/transfer authorization; attachment chunk nonce/AAD/hashes and
  upload-token/grant records; server hello and rotation signatures; `ServerProfile`
  signature with avatar/profile version; `ServerBadge` verification for gold/blue,
  wrong/unknown issuer, wrong subject, expiry, and self-issue; auth, setup/register, and
  admin request signatures; REST ID and base64url round-trips.
- **Negative tests:** wrong ID, invalid signature, expired SPK, reused OPK, non-canonical
  CBOR, wrong AAD, wrong session ID, replayed `mid`, replayed `mid` with different `ct`,
  reused ratchet `dh_pub`, over-skip, epoch gap/fork, removed member envelope,
  unauthorized role change, `leave` with actor != target, `transfer_owner` without
  demotion, unknown or mismatched payload tag, receipt-for-receipt, oversized/deep CBOR,
  bad padding, wrong blob hash, missing blob grant, missing `X-Syna-Chunk-SHA256`,
  duplicate `envelope_id` with different bytes, replayed setup nonce/code, non-normalized
  admin path, and cross-server admin replay. Profiles/avatars: SVG/HTML or wrong-magic
  avatar, over 2 MiB, non-square/out-of-range dimensions, avatar hash or ownership
  mismatch, `profile_version` rollback, stale group-profile name/version, unauthorized
  group-profile actor, unauthorized server-profile update, badge signed by the server key
  or a wrong pin. Voice/disappearing: voice without `duration_ms`, over 5 minutes or
  10 MiB, invalid audio MIME, burn with receipts disabled, invalid disappearing
  mode/seconds, and invalid receipt state.
- **Error KATs:** every §10 `code` maps to its documented HTTP status; duplicate ack and
  idempotent envelope retry are `200`; genuine replay is `409 replay`; WebSocket close
  codes are transport-level only.
- **Property/fuzz:** CBOR and envelope parsers; payload-union dispatch; ratchet state
  machine with arbitrary reordering/duplication/drops; group event logs with arbitrary
  interleavings; attachment manifest and range resume. Properties include: every
  in-window message decrypts once, no key reuse, duplicate `mid` never yields duplicate
  plaintext, an unknown payload tag never dispatches, and a valid group log has a unique
  `mh`.
- **Integration:** Rust core against a test server over HTTPS and WebSocket, including
  group event log sync/pagination, the setup/register claim flow, and blob grant
  enforcement; Kotlin only through UniFFI. CI runs formatting, clippy with warnings denied,
  tests, dependency audit, and vectors. Fuzzing runs continuously on parser and
  state-machine targets.

## 12. Security considerations

Not audited. These are design requirements, not proofs.

- **Randomness and secrets.** Use the OS CSPRNG, fail closed, zeroize secrets, use
  constant-time crates, and keep secrets out of logs/crashes. FFI secret input
  buffers, serialized session values, and KDF intermediates are held in
  zeroizing wrappers, and decoded session snapshots are wiped on every exit
  path.
- **Nonce reuse.** Ratchet and chunk keys are one-use; init nonces derive from fresh SK
  and random `init_nonce`, and repeats are rejected. Never reuse a key after a failed
  send; retry exact ciphertext.
- **Replay and DoS.** Bounds on skipped keys, message numbers, CBOR size, envelope size,
  fetch limits (50 envelopes or 4 MiB), and fan-out prevent memory exhaustion. The server
  rate-limits auth, prekeys, sends, and blobs. A malicious server can still drop, delay,
  or induce AEAD failures; those are availability and session-reset nuisances, not
  confidentiality breaks.
- **Key compromise.** Identity compromise allows impersonation and group-event forgery;
  v1 has no rotation or revocation, and a reinstall is a new Syna ID. Session compromise
  is bounded by the ratchet except retained skipped keys. SPK compromise alone does not
  reveal past sessions. A live 24-hour bearer token on a stolen unlocked device is device
  compromise; it is bound to the device/session generation but is not relay-proof.
- **Group split view.** Sender signatures let members compare content/logs out of band,
  but a malicious server can partition or withhold events; no transparency log or
  consensus. Removed-member exclusion is sender-enforced, so a malicious sender can keep
  sending to a removed member.
- **Metadata.** Server sees mailboxes, recipient sets, group membership, group IDs/epochs,
  display names, group names, user/group/server avatars, the server name/description/admin
  list, server-profile and badge attestations, blob grants, timing, sizes, IPs, acks.
  Names and avatars are signed but server-visible metadata in v1; the server may display
  them and does not claim it cannot read them. Padding hides lengths within buckets, not
  relationships/volume; fan-out reveals recipient count.
- **Attachments.** A blob ID is not a bearer capability. Download requires authentication
  plus a server-issued grant created at envelope send; grants expire at blob TTL or after
  a confirmed download, not on ACK. The file key is the confidentiality boundary; the
  server sees ciphertext, sizes, uploader, and grant recipients. Voice is an attachment
  with an E2EE descriptor; the server does not receive a voice flag, duration, or codec,
  though ciphertext size and timing remain metadata.
- **Avatars, profiles, and badges.** User, group, and server avatars; display names,
  group names, descriptions, and the server admin list; and badge attestations are
  server-visible metadata, not E2EE. The server can read, store, serve, replace, or
  withhold them and can log access. A signed profile binds the name/avatar to an identity
  or server key, and the avatar hash detects substituted bytes, but this does not hide the
  image from the server or prove the metadata is honest. Server badges verify only against
  pinned issuer keys and are absent if invalid; a server cannot self-issue one, and a
  badge is not a security, moderation, or E2EE guarantee. Clients MUST NOT use profiles or
  avatars to carry message plaintext.
- **Disappearing messages.** TTL and burn are client-enforced local deletion policies,
  not DRM or server recall. A modified client, screenshot, notification preview, backup,
  or recipient can retain content. TTL uses sender timestamps and local clocks, so skew
  can shift deletion. Burn receipts coordinate deletion but are not proof of it: the
  sender deletes on the `opened` receipt or the 24-hour fallback, and group burn waits for
  all members at the send epoch or the per-member fallback (Proposed). The server expires
  queued ciphertext at envelope TTL only; it cannot delete delivered copies. Burn requires
  receipts for that message, and the `opened` receipt reveals that the message was opened.
- **Server trust.** The server is trusted for routing/availability, not content. Mandatory
  app-layer fingerprint pinning plus the signed `GET /v1/server`/`hello` proof prevents
  silent substitution. Server identity rotation requires a signed old-to-new proof and
  explicit user confirmation. A compromised server key or modified client defeats this.
- **Backup and restore.** Server backups exclude live bearer, session, and setup tokens,
  which are rotated on restore. A restore can resurrect deleted ciphertext and metadata;
  old backups remain sensitive.
- **Licensing and supply chain.** The closed client MUST NOT link AGPL libraries,
  including libsignal. Dependencies are pinned, audited, permissive; releases signed. No
  audit or PQ claim is made before independent verification.

## 13. Open questions for M0 review

1. **CBOR layout.** Freeze every payload map key, nested `hdr`, canonical ordering, and
   unknown-field policy beyond the schemas fixed in §6-§9.
2. **Transcript/KDF.** Confirm `T`, labels, HKDF salt/info, and `session_id`; freeze KATs.
3. **Prekeys.** Confirm per-OPK versus batch signatures and the upload format; confirm
   SPK-only default (currently fail closed) and the per-pair fetch limit or a ticket
   alternative.
4. **Key retention.** Confirm SPK, skipped-key, and session-grace timers.
5. **Group forks.** Auto-resolve, owner-signed repair, or permanent `FORKED`? v1 currently
   has no automatic resolution.
6. **Group lifecycle.** Confirm the per-server cap below the protocol maximum of 100,
   owner transfer/leave edge cases, admin removal, and new-member history.
7. **Group mirror.** Define server retention/pruning of signed events and `event_seq`, and
   how clients detect withheld events beyond request-and-compare.
8. **Attachments.** Confirm 100 MiB/256 KiB/400-chunk limits, upload-token TTL, and exact
   grant-confirmation tracking for partial Range downloads.
9. **Padding/timing.** Buckets are fixed in §6; decide delay/batching and same-bucket
   fan-out.
10. **Server rotation.** Define how the old-to-new proof is distributed, its overlap
    window, and how clients offline during rotation learn the new fingerprint.
11. **Admin API.** Confirm audit retention, break-glass procedure, setup-token attempt
    limits, metadata export, and the normative local/remote matrix in `server.md`.
12. **Queue policy.** Confirm envelope TTLs, per-identity caps, banned recipients, and
    behavior when a mailbox is full.
13. **Multi-device.** Define device certificates, device IDs, per-device sessions, and
    fan-out. This is post-v1; v1 uses `device_id = 0` and `ik_sign`.
14. **PQ migration.** Choose hybrid suite IDs/transcript; no v1 claim.
15. **Backup format.** Freeze Argon2id parameters, AEAD framing, restore/rollback, and
    token rotation on restore.
16. **Encrypted group invites (v1.1).** If an encrypted invite is still wanted on top of
    the shipped server-side invite link and join queue, choose envelope type 5 or payload
    tag 5, then define its signature domain, expiry, use semantics, and whether a server
    bearer token is used.
17. **Envelope retry details.** Per-item results are fixed; confirm backoff/retry limits for
    partial group fan-out and how long a rejected item may be retried.
18. **Receipts/typing.** Defaults are fixed off; burn forces only the minimal `opened`
    receipt. Decide whether group receipts/typing are exposed in v1.x or deferred.
19. **Names metadata.** Name lengths are fixed; confirm retention and admin search/display
    policy for server-visible display names, group names, and server profile text.
20. **Account deletion.** Confirm tombstone retention after `DELETE /v1/identity`, how
    group logs represent a deleted identity, and whether leave-before-delete is required.
21. **REST schema freeze.** Generate and freeze an OpenAPI schema for the §9 JSON bodies,
    status codes, and error model.
22. **Invite binding.** Add an inviter-signed server invite (transport hardening) or
    document out-of-band fingerprint verification as the v1 requirement.
23. **Server badges.** Define the issuer application/verification process, blue-badge
    review, issuer key rotation, and how pinned issuer keys are updated; v0.1 defines only
    the attestation format and client verification and has no application channel.
24. **Avatar moderation and limits.** Confirm report/remove policy, whether admins can
    clear a user/group/server avatar, retention of unreferenced uploads, final
    dimension/size limits, upload/fetch rate limits, cache TTL, and the per-identity
    avatar cap.
25. **Burn fallback and group completion.** Confirm the 24-hour sender fallback, deletion
    on the next receipt, and whether group completion is all members at the send epoch or
    a per-member fallback; define behavior for members removed after send.
26. **Voice codec and duration.** Confirm the `audio/mp4`/AAC and `audio/ogg`/Opus profiles,
    the 5-minute/10 MiB cap, and whether other audio types are accepted in a later version.
27. **Server profile update permissions.** Confirm which owner/admin surfaces may call
    `PUT /v1/admin/server/profile`, whether remote admins are included (the draft currently
    permits owner/admin), audit requirements, profile-update rate limits, and whether
    Android admin gets this action.
