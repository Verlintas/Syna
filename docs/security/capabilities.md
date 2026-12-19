# Capability and crypto-suite registry

Cryptographic changes need a way to say "this peer can do X" without a flag day
and without a silent downgrade. This page describes the registry in
`core/src/capability.rs`, which is the single place that names suites and
capabilities, and the rules a caller must follow.

## Suites

A suite is the algorithm bundle an envelope is protected with. The identifier is
inside the envelope header and is covered by the transcript, so a peer cannot
change it unnoticed.

| ID | Name | Components | Status |
| --- | --- | --- | --- |
| 1 | `classic` | X25519 X3DH, Ed25519, AES-256-GCM, HKDF-SHA256 | shipped (0.1.x) |
| 2 | `hybrid-x25519-mlkem768` | X25519 + ML-KEM-768 KEM, Ed25519 | core spike (PQ-02), **not default**; relay stores/serves v2 prekeys (PQ-03); Android not wired |
| 3 | `hybrid-pq-signatures` | suite 2 + ML-DSA-65 composite signatures | reserved |

`suite_supported` returns true for suites 1 and 2. Suite 2 is only reachable
through `session::initiate_negotiated`/`initiate_pqxdh` after the `pqxdh`
capability is negotiated and a v2 bundle is fetched; the classic `initiate`
and `accept` APIs reject it. A build that cannot verify ML-DSA-65 must reject
suite 3 rather than treat it as classic, and `suite_name` returns an error for
any id the build does not know.

## Capabilities

Capabilities are optional features that do **not** change the wire format on
their own. They are negotiated as an intersection; an empty intersection is a
decision for the caller (refuse the session, or warn and continue in legacy
mode), never a silent default.

| Bit | Token | Meaning | Shipped |
| --- | --- | --- | --- |
| 0 | `pq-tls` | transport offers `X25519MLKEM768` | relay: yes; client: yes (bundled Conscrypt 2.10.0) |
| 1 | `pqxdh` | PQXDH-style 1:1 handshake (suite 2) | core spike; relay: yes (v2 prekey storage/serving); Android not wired |
| 2 | `pq-signatures` | ML-DSA-65 composite identity signatures | core: yes (identity v2, dual-signed prekeys/profile/hello); relay: yes (v2 profile/hello and dual-signed updates, capability-gated); FFI/Android: verify both and store v2 by default, publish v1 until switched; device QR fetch: not yet |
| 3 | `group-checkpoint` | signed group consistency checkpoints | relay: yes; client: yes |
| 4 | `mls-pq` | MLS PQ ciphersuites (experimental) | no — feasibility spike only, see [mls-pq-pilot.md](mls-pq-pilot.md) |
| 5 | `header-confidentiality` | recipient-encrypted envelope headers | no |
| 6 | `tls-exporter` | peer derives/verifies the RFC 9266 `tls-exporter` channel binding | relay: yes, only when it terminates TLS itself; client: yes by default (Rust transport) whenever the relay advertises it; OkHttp keeps the fingerprint binding for relays that do not |
| 7 | `session-rekey` | peer accepts the authenticated 1:1 rekey marker (PQ-07) | core: yes; FFI/Android: classic rekey wired end to end (suite-2 path exposed and tested, not reachable until PQ prekey storage); relay: not needed (prekey store, not a session endpoint) |

The relay advertises its set in `GET /v1/server` as a comma-separated
`capabilities` string. A test asserts it never lists a capability the relay does
not implement, so the advertisement cannot run ahead of the code.

`pq-tls` means the transport offers the hybrid group; it says nothing about the
E2EE payload, the identity signature (still Ed25519), or forward secrecy. See
[transport](../transport.md) for what hybrid TLS does and does not protect.

## PQXDH gating (suite 2)

`session::initiate_negotiated` is the only selection point:

- v2 bundle + `pqxdh` in the intersection → suite 2 (`initiate_pqxdh`).
- v2 bundle + no `pqxdh` → `SessionError::PqxdhNotNegotiated`, unless the
  caller passes `allow_legacy_override = true` (an explicit downgrade).
- v1 bundle → suite 1, regardless of the peer's claim.
- The classic `session::initiate` rejects a v2 bundle, so there is no accidental
  suite-1 use of PQXDH material.
- A live session stores its suite (session-state key 17). `decrypt` rejects a
  different suite and `accept_replacing` refuses a v1 init while a v2 session
  exists, so a peer cannot silently downgrade after PQXDH.

**Relay ordering.** The relay is a prekey store, not a session endpoint. It
accepts and serves v2 bundles only when the device uploaded one; a v1 upload is
never rewritten as v2, and a v2 upload is never served as v1. Deploy the relay
first (PQ-03); a client that uploads v2 must still handle a v1-only relay's
`400 unsupported_version` during the rollout window. Rolling the relay back is
safe because stored v2 bundles carry no inline one-time prekeys.

## Session rekey (bit 7, PQ-07)

`CAPABILITY_SESSION_REKEY` gates the additive `HandshakeHeader` key 9 marker.
It is a peer-to-peer capability (the relay does not establish 1:1 sessions), so
the relay's advertised set is unchanged. An ordinary SESSION_INIT omits the
marker and keeps the v1/v2 handshake bytes. A rekey init is sent only when the
intersection contains `session-rekey`; a suite-2 session additionally requires
`pqxdh` and a v2 bundle, otherwise `SessionError::DowngradeRejected`. A
`session-rekey` peer that sends an unmarked init on the rekey accept path is
rejected with `SessionError::RekeyMarkerMissing`, and an older peer never
receives the field it would reject as unknown. This bounds session exposure; it
is not PQ forward secrecy (see `docs/protocol.md` §4.2).

The FFI exposes `session_lifetime_policy`,
`RatchetSession.rekey_required`/`lifetime`, and the three rekey paths
(`initiate_rekey_session`, `accept_rekey_session`,
`accept_rekey_pqxdh_session`); the rekey-specific core errors stay typed. The
relay offer is unchanged: `session-rekey` is peer-to-peer and is not added to
`X-Syna-Capabilities`, so an older relay never sees an unknown token. The
Android client rekeys on `FfiError.RekeyRequired` (persist, send the marked
init, then encrypt the queued message) and accepts a marked init only when the
capability and marker are valid; a peer that sent the marker is the capability
evidence on the accept path. Duplicate/stale rekeys are idempotent; the old session zeroizes
after the new one is accepted. The client now stores PQ prekeys and rekeys
suite 2 when the peer's bundle is v2; a suite-2 init is never downgraded to a
session the build cannot complete.

## PQ composite signatures (bit 2, PQ-04)

`CAPABILITY_PQ_SIGNATURES` gates the v2 identity document and the second signature on
prekeys, the prekey/profile update transcript, server profiles, and server hellos.

- Defaults do not move. `Identity::document`, `SignedPreKeyRecord::create`,
  `ServerProfile::new`, and the classic server hello keep producing v1 bytes; only the
  `*_v2` constructors add ML-DSA-65 material.
- A v1 document verifies in compatibility mode. A v2 document requires **both**
  signatures, and both signed payloads name both public keys, so removing either
  signature or swapping the PQ key fails closed.
- `PqSignatureState` is the sticky per-peer switch: compatibility until a v2 artifact is
  accepted, then `required`. A caller that negotiated the capability starts in
  `required()`, so a peer that claims the capability but sends v1 is rejected on the first
  message, not silently downgraded.
- A v2 identity requires a PQ signature on every prekey it publishes. A v1 identity with a
  PQ-signed prekey is rejected, so neither side can mix generations.
- The Syna ID still derives from Ed25519. QR codes and setup links keep the 29-character
  Syna ID; a v2 identity document is fetched after the scan (see protocol §2.1).
- Negotiation is explicit. A client offers `pq-signatures` in the additive
  `X-Syna-Capabilities` request header; the relay serves v2 profiles and hellos and the
  v2 bundle only when it is offered, and keeps serving v1 to every other client. The
  relay advertises `pq-signatures` because it can sign both encodings, and keeps a
  retained v1 view for peers that upgraded (`identity_v1_bundles`).
- The FFI exposes `verify_identity_doc_v2`, `verify_prekey_bundle_v2`,
  `verify_server_profile_v2`, and `verify_server_hello_v2`; all return whether the
  artifact was composite so the client can keep a sticky per-peer/per-relay flag, and
  accept `require_pq_signatures` to reject a v1 artifact after promotion. Android stores
  the v2 identity document alongside v1, publishes v2 only when the relay advertises
  `pqxdh`/`pq-signatures`, and keeps v1 for a relay that does not.

Suite 3 (`hybrid-pq-signatures`) remains reserved: these signatures protect identities and
prekey metadata, not envelope contents, and `suite_supported(SUITE_HYBRID_PQ_SIGNATURES)` is
still `false`.

## Rules for callers

1. **Parse, do not guess.** `Capabilities::parse` rejects unknown and duplicate
   tokens. Dropping what you do not understand turns a downgrade into a default.
2. **Negotiate by intersection.** `Capabilities::negotiate` never invents a
   capability and never keeps one the peer did not offer.
3. **Require what you depend on.** `Capabilities::require(bit)` is the
   enforcement point; a feature that needs `pqxdh` must fail closed when the
   intersection lacks it, with a warning the user can see.
4. **Never reuse a suite id or bit.** Removed values are reserved forever.
5. **Advertise only shipped capabilities.** `relay_capabilities` and the client
   equivalent must track the implementation, and a test should pin it.

## Rollout checklist for a new capability

- [ ] Add the bit and token; add a test for parse/render/unknown/duplicate.
- [ ] Implement the feature behind the capability check, with the legacy path
      still working.
- [ ] Advertise it only after the feature is tested; update this table.
- [ ] Add a downgrade test: a peer that claims the capability but omits the
      payload must be rejected, not silently downgraded.
- [ ] Record the control in [controls.toml](controls.toml) with evidence.

## What this does not do

- It does not negotiate **for** the caller; a caller that ignores the
  intersection gets no protection from this module.
- It does not make the relay honest. Capabilities are claims; a malicious peer
  can lie about them, and only the protocol transcript (suite inside the
  signature) makes a lie detectable in the cases where that matters.
- It does not implement any algorithm. It records what exists.


## Dual-stack matrix and sunset (PQ-10)

A pair uses PQ only where **both** sides negotiated it. The matrix the client
and relay must follow:

| Client | Relay | Result |
| --- | --- | --- |
| v1 (no capability) | any | Classical: fingerprint binding, v1 envelopes, v1 identity/prekeys. The UI says "relay identity: classical only". |
| PQ-capable, relay advertises only TLS hybrid | old relay | Classical E2EE: hybrid protects the transport key exchange only. Not a PQ message claim. |
| PQ-capable | advertises `pq-signatures` | v2 server hello/profile dual-signed; client is sticky (a later v1 artifact is a downgrade). |
| PQ-capable | advertises `pqxdh` + v2 bundle | Suite 2 1:1 session; rekey stays suite 2. |
| PQ-capable | advertises `header-confidentiality` | Envelope v2 (wrapped header) when both sides enable it. |
| PQ-capable | advertises `tls-exporter` | Rust transport with a per-connection exporter. |

Rules:

- **Never claim PQ message protection for a pair that negotiated classical
  only.** Hybrid TLS protects the handshake, not the E2EE payload; PQXDH
  protects establishment, not a PQ ratchet.
- **Minimum supported client:** server 0.1.7 defaults to v2-only envelopes and
  requires client 0.1.7 or later; older clients are refused with
  `426 v2_required` and listed as incompatible in
  [compatibility.toml](../compatibility.toml). `SYNA_REQUIRE_V2_ENVELOPES=0`
  is the one-release compatibility opt-out.
- **Sunset:** v2-only is the default for new envelopes since server 0.1.7.
  Remove the opt-out and retire v1 send support after one further release;
  v1 read support may last one more release, with a removal date announced in
  the release notes.
- **Default in server 0.1.7:** the relay refuses v1 setup/invite bundles, v1
  prekey updates, non-negotiating bundle fetches, and v1 envelopes with
  `426 v2_required`. Client 0.1.7 and later negotiate v2 envelopes. The
  one-release opt-out `SYNA_REQUIRE_V2_ENVELOPES=0` is documented in
  [v2-default-rollout.md](v2-default-rollout.md); the canary metric is
  `v2_required_total`.
- **Downgrade:** a client that accepted a v2 artifact is sticky. A relay that
  stops advertising a capability is visible as a downgrade and must be surfaced,
  not silently followed.
- **Sealed sender (`sealed-sender`, MET-07):** relay-only opt-in
  (`SYNA_SEALED_SENDER=1`), advertised only to a client that offers it. It lets
  a sender present a recipient-issued single-use token instead of a bearer
  token for a v2 envelope. Client token exchange/UX is pending; default off.
