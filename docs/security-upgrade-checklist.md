# Syna security upgrade checklist — 2026-12-10

Status: internal planning document. No item here is a claim that Syna is
audited or "secure". External audit is intentionally **out of scope for this
list** (currently unavailable); the goal is to close the gaps that do not
require an auditor and to make the tree audit-ready.

Current baseline: v0.1.7 Android client, v0.1.6 Rust relay. Known accepted gaps
are tracked in [audit-packet.md](audit-packet.md#9-known-limitations-and-audit-focus),
[m1-status.md](m1-status.md), and [threat-model.md](threat-model.md).

## How to use this list

- **P0** — do before describing the build as security-hardened, target 30 days.
- **P1** — next 1–3 months; high value, contained design.
- **P2** — 3–6 months; protocol/privacy work with migration cost.
- **P3** — 6–12 months or research; not a release blocker.
- **Ongoing** — process that must never regress.
- Effort: **S** (days), **M** (1–3 weeks), **L** (multi-week / protocol change).
- Every item needs a test or an operational acceptance check; "implemented" is
  not acceptance.

## 0. Baseline facts to keep true

- [ ] **BASE-01 Version and dependency inventory.** Record client/relay
  versions, Rust toolchain, NDK, JDK, and resolved cryptographic crates in every
  release build info. Current lock includes `openmls 0.9.2`,
  `ed25519-dalek 2.2.0`, `x25519-dalek 2.0.1/3.0.0`, `aes-gcm 0.10.3`,
  `rustls 0.23.46`, `rustls-pemfile 2.2.0` (unmaintained), `aws-lc-rs 1.19.0`,
  `hpke-rs 0.7.0`, `libcrux-sha3 0.0.10`,
  `libcrux-chacha20poly1305 0.0.9`. Move `rustls` to >=0.23.48 and replace
  `rustls-pemfile` with `rustls-pki-types` `PemObject`; see SUP-11.
- [ ] **BASE-02 Envelope and generation model.** Keep `ENVELOPE_VERSION = 1`
  explicit; do not call the v0.1.2 prekey/SPK change a new envelope version.
  Document protocol generation vs envelope version in `docs/protocol.md`.
- [ ] **BASE-03 No security claim without evidence.** UI, README, release notes,
  and the compatibility page must say "unaudited / pre-release" until an
  external audit exists. Remove any wording that implies a guarantee.

## 0.1 Current-tree audit notes (2026-12-10)

These are concrete observations from the current tree, not roadmap items. They
tell the checklist where the first hours should go.

- `core/src/auth.rs` carries a 32-byte `tls_exporter`, but Android currently
  passes the pinned certificate fingerprint bytes (`exporterFor`) and core uses
  zero bytes for local HTTP. That is **not** a per-connection RFC 9266 exporter.
  SRV-01 is P0, not a nice-to-have.
- `rustls-pemfile 2.2.0` is unmaintained (RUSTSEC-2025-0134). Migrate to
  `rustls-pki-types` `PemObject`; keep PEM parsing in one module.
- `openmls 0.9.2` is exactly the patched release for GHSA-94v4-rg25-x625 and
  GHSA-p276-g3f3-wwgh. Keep the exact pin, watch the 2026 advisory cadence, and
  plan the 0.10.x bump separately.
- `rustls 0.23.46` has the October 2026 fixes; 0.23.48+ is preferred and makes
  `X25519MLKEM768` the preferred key exchange. Treat TLS hybrid as a config +
  test item, not a PQ-protocol claim.
- Android at-rest keys are Keystore AES-GCM but are **not** auth-bound and do
  not attempt StrongBox. `setUserAuthenticationRequired` /
  `setUnlockedDeviceRequired` are absent; see CLI-01/CLI-03.
- WebSocket auth currently risks bearer tokens in query strings; see SRV-11.
- The systemd unit has `ProtectSystem`/`NoNewPrivileges` but no syscall,
  namespace, device, or capability restrictions; see OPS-09.
- There is no `fuzz/` target directory, no SBOM, no build attestation, and no
  required `cargo audit`/`cargo deny` job; see SUP-01/02/09 and TST-01.
- MLS now pads application messages into the same 512 B–1 MB buckets as 1:1
  (`padding_size` chosen per message), proposal/commit private messages use a
  512-byte block (Welcomes are not block-padded), sends carry a 0–500 ms
  jitter, and fetch pages are fixed at 50/100. Group fan-out still leaks
  message count, sender/recipients, bucket, and coarse timing. See MET-05.
- Envelope and group rows persist stable sender identity; logs retain IDs for
  ~14 days and the audit log stores `source_ip_hash`. See MET-03/MET-04.
  **Update (2026-12-10, MET-04 Phase 0):** application log fields now carry
  per-boot redacted labels instead of raw IDs, the executable scrubs 32+ hex
  runs at the stderr boundary, and owner-audit retention is 30–90 days by time
  as well as 10k rows. `source_ip_hash` is a target-schema column (not shipped);
  the sanctioned derivation is a per-boot, truncated fingerprint.
  **Update (2026-12-12, MET-03):** envelope and group *index* columns now hold
  per-relay keyed sender tags (plus a non-indexed sealed value for the group
  fetch field), so a partial dump or query view without `server_meta` cannot
  name a sender. The 1:1 envelope body still carries the plaintext sender
  header until MET-13; the key is now a sibling file, so a database-only dump
  cannot recompute tags, but a full backup/host copy including the key still can.
- Group name/avatar and a plaintext `group_members` mirror are relay-visible;
  MLS plus server fan-out cannot hide the roster. See MET-08/MET-09.
- Existing useful primitives: 512 B–1 MB padding, signed epoch chain with
  `FORKED` detection, opaque `{"wake":true}` push, hashed audit IPs.

## A. Post-quantum and crypto agility

Order matters: **TLS hybrid now → PQXDH 1:1 → PQ identity/prekeys → MLS pilot →
PQ ratchet**. Do not make a custom ratchet or experimental MLS the critical
path. PQ TLS protects transport only; Syna's E2EE payloads remain classical
until PQXDH/PQ signatures land, and PQXDH alone is **not** PQ forward secrecy.

- [ ] **PQ-01 Crypto suite registry and capability bits.** `Envelope.suite`
  exists but parsing hard-rejects anything except `SUITE_CLASSIC=1`. Register
  suite `2 = X25519+ML-KEM-768 / Ed25519` and reserve `3 = hybrid + ML-DSA-65`.
  Add a signed capability field to identity/prekey updates and a server-known
  per-device `pq_capable` bit derived from the uploaded bundle version. Bind the
  suite ID and identity-doc version into the handshake transcript.
  Files: `core/src/envelope.rs`, `core/src/identity.rs`, `core/src/prekey.rs`,
  `core/src/session.rs`, `core/src/mls.rs`, `ffi/src/lib.rs`.
  Acceptance: tampered suite rejects; cross-suite replay rejects; a known
  PQ-capable peer never silently negotiates suite 1 without an explicit legacy
  override; old clients receive only v1 bundles.
- [ ] **PQ-02 PQXDH 1:1 handshake (X25519 + ML-KEM-768).** Add a signed ML-KEM
  PQSPK (last resort) plus optional one-time PQ prekeys to `PreKeyBundle` v2.
  Initiation: `(ct, ss) = ML-KEM-768.Encaps(pqspk)`; keep Syna's current IKM
  order `F || DH1 || DH2 || DH3 || [DH4] || ss`, then HKDF with
  `info="Syna/v2/pqxdh/sk"` and the transcript hash. Put `pq_prekey_id` and
  `pq_ciphertext` in `HandshakeHeader`; hash the KEM public key and ciphertext
  into the transcript/AAD. Sign the KEM public key with the identity key.
  Files: `core/src/session.rs`, `core/src/prekey.rs`, `core/src/envelope.rs`,
  `ffi/src/lib.rs`, `android/.../SynaRepository.kt`, server prekey routes.
  Acceptance: ML-KEM-768 KATs; both-direction init; tampered ct/ek/id rejects;
  OPK and PQ-OPK exhaustion paths; last-resort key rotation; v1↔v2 matrix; no
  silent fallback after a v2 session is established.
- [x] **PQ-03 PQ prekeys and server ordering.** Server must parse/store v2
  bundles **before** clients ship; add PQ prekey IDs, signatures, quotas,
  replenishment, and expiry. Do not duplicate KEM implementations across core
  and server. Coordinate with PRO-01 atomic OPK pool.
  Acceptance: fetch/replenish/expiry tests; old bundle rejection rules;
  migration ordering documented.
  Landed: the relay verifies/stores/serves v2 bundles using core types only
  (`PqSignedPreKey`, `PqOneTimePreKey`), keeps one current PQSPK plus a
  200-key/90-day PQ-OPK pool with a `DELETE … RETURNING` claim and claim
  watermark, reports `remaining_pq_opks`/`pq_replenish`, refuses v2→v1
  downgrades, and stores v2 without inline one-time prekeys so a rollback serves
  a valid last-resort v2 bundle. Server-before-client ordering and rollback are
  documented in `docs/server.md`. Closeout: Android/FFI end-to-end is recorded
  in `docs/security/pq04-device-proof.md`; the live rollback drill shows a
  v0.1.2 binary cannot open a current database (`no such column: sender_id`),
  so restore is the supported path, and `scripts/pq03-restore-drill.sh` proves
  a v2 identity/PQSPK survives an encrypted backup/restore and is served as a
  valid v2 bundle.
- [x] **PQ-04 PQ identity and signatures (Ed25519 + ML-DSA-65).** Identity doc
  v2 carries both public keys and **both** signatures; cross-bind both keys in
  both signed payloads so an attacker cannot strip one. Keep the Syna ID
  derived from Ed25519 to avoid breaking IDs/QRs; bind the PQ key via
  `pq_key_id`. For X.509 consider RFC 10073 composite OID; for CBOR use dual
  signatures with a version byte. Sign prekeys, profile updates, and server
  hello with both.
  Files: `core/src/identity.rs`, `prekey.rs`, `server_profile.rs`,
  `server_hello.rs`, `auth.rs`; Android verification UI.
  Acceptance: removing either signature rejects; swapping PQ key while keeping
  Ed25519 sig rejects; v1 docs only in explicit compatibility mode; sticky
  per-peer upgrade (once v2 seen, refuse v1); QR/setup-link size budget.
  Note: ML-DSA-65 signatures (~3.3 KB) and public keys (~1.9 KB) make identity
  docs/QRs large; fetch PQ material after scan instead of embedding it.
  Landed: core identity document v2 carries `pq_pub` (1952 B), `pq_key_id`
  (`SHA-256(pq_pub)`), and both signatures over one payload that names both
  public keys; the Syna ID stays Ed25519-derived and the PQ seed is derived
  from the Ed25519 seed. `PqSignatureState` gives the sticky per-peer upgrade
  and rejects v1 after v2. Dual-signed v2 prekeys, the update transcript,
  server profiles, and server hellos verify both signatures and reject a
  missing PQ signature or a v1-signed prekey under a v2 identity. ML-DSA-65
  wrappers and KATs use the RustCrypto `ml-dsa` 0.1.1 already in the lock
  (pure Rust, no new build toolchain) and cross-verify with aws-lc-rs 1.19.0; `core/tests/pq_signatures.rs` covers
  strip/swap/downgrade and pins the 5459 B v2 document (5304 B growth, over the
  2953 B QR capacity, so the link carries only the Syna ID and the client
  fetches after scan). Remaining for `verified`: Android/FFI verification and
  storage, relay-side v2 profile/hello/update signing and dual-document
  serving (including a `pq_signature` column for pooled one-time prekeys), and
  an end-to-end QR/setup-link fetch test on a device.
- [ ] **PQ-05 PQ server identity/hello.** Add ML-DSA-65 to the relay's signed
  server hello alongside Ed25519; keep the TLS pin binding and rotation lineage.
  Old clients verify v1; upgraded clients refuse a downgraded v1 hello.
  Files: `core/src/server_hello.rs`, `server/src/tls.rs`, `api.rs`.
  Acceptance: dual-signature hello; pin+PQ key binding survives rotation;
  downgrade test.
- [ ] **PQ-06 MLS PQ ciphersuite pilot.** Keep production on
  `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`. Pilot
  `MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519` (code point **0x004F**,
  upstream "TBD1, provisional" — an earlier note here said 0x0010, which is
  not an OpenMLS code point) only after identity v2; OpenMLS 0.10.x
  provisional code points are **not stable** and 0.10 rc PQ group state may
  not survive upgrades. Wait for RFC/final release before default; do not
  ship rc code points to users.
  Spike 2026-12-14 (openmls 0.10.0-rc.1/rc.2): **not shippable**, three hard
  blockers. (1) 0.10.0-rc.x declares MSRV 1.94.0, so the pinned 1.91.0
  toolchain refuses the build; the MSRV is a declared gate, not a language
  requirement — on rustc 1.100.1 `syna-core` compiles and passes all 23 MLS
  tests unchanged, including with `CIPHERSUITE` flipped to 0x004F. (2) 0.9.2
  and 0.10.0-rc.x cannot coexist in one lockfile
  (`openmls_serialization_helpers` `^0.1.0` vs `^0.1.1-rc.1`, both `0.1.x`),
  so a feature-flagged dual-provider build is impossible. (3) The full
  workspace does not resolve: `openmls_sqlite_storage` needs `rusqlite ^0.41`
  (`libsqlite3-sys` 0.39) while `syna-server` pins `rusqlite 0.43`
  (`libsqlite3-sys` 0.40), and both link native `sqlite3`. Measured on the
  spike: 2/10/100-member commit 699/3,098/29,034 B → 5,440/30,357/273,144 B
  (7.9–9.8×), Welcome 803/3,687/34,049 B → 5,447/30,086/268,657 B, 100-member
  commit 6.15 ms → 18.28 ms and 99 joins 273.9 ms → 387.8 ms, application
  messages unchanged at 150 B, stored state 110,200 B → 600,170 B at 100
  members with `MLS_STATE_VERSION` still 2. Cross-suite rejection holds in
  both directions and a feature-off build cannot decode 0x004F
  (`UnknownValue(79)`). Upstream risk: [openmls#2282](https://github.com/openmls/openmls/issues/2282)
  changed PQ `DeriveKeyPair` in this line, so a pilot group created now can be
  stranded by the fix; X-Wing is still `draft-06`. Details and retry
  conditions: [security/mls-pq-pilot.md](security/mls-pq-pilot.md).
  Acceptance: 2/10/100-member commit/Welcome size+latency, restart/persistence,
  cross-suite rejection, downgrade test, second-implementation interop if
  available.
- [x] **PQ-07 PQ ratchet / post-compromise security.** PQXDH protects
  establishment only; after the first X25519 root ratchet a quantum adversary
  can derive future root/chain keys. Do **not** invent a custom KEM ratchet.
  Short term: enforce a 1:1 session age/byte cap (e.g. 7–30 days or 10k
  messages) and re-establish via PQXDH with an explicit rekey message. Long
  term: evaluate SPQR/Triple Ratchet-style designs. No UI claim of PQ forward
  secrecy until implemented and tested.
  Acceptance: session expiry forces rekey; ordering/skipped-key behavior
  survives; no downgrade after PQ established.
  Landed: `SessionLifetimePolicy::DEFAULT` bounds a session at 30 days,
  10,000 ratchet steps, or 8 GiB and `prepare_encrypt*` refuses new traffic
  with `SessionError::RekeyRequired`; `initiate_rekey`/`accept_rekey` and
  `initiate_rekey`/`accept_rekey_pqxdh` establish a fresh session with the
  authenticated `HandshakeHeader` key 9 marker, gated on
  `CAPABILITY_SESSION_REKEY`. A suite-2 session never rekeys to classic
  (`DowngradeRejected`), the old session's state zeroizes on drop, and
  ordering/skipped keys survive. `core/tests/pq07_rekey.rs` covers every
  acceptance case. Remaining for `verified`: a true KEM ratchet / SPQR-style
  design and FFI/Android rekey wiring; rekeying bounds exposure but is **not**
  PQ forward secrecy.
- [x] **PQ-08 TLS hybrid X25519MLKEM768.** Upgrade to `rustls >=0.23.48`
  (0.23.46 has the October 2026 fixes, but 0.23.48 prefers hybrid regardless of
  features). Build the provider explicitly with KX order
  `X25519MLKEM768, X25519, P-256`; keep TLS 1.3 only. On Android, OkHttp 4.12
  delegates to platform Conscrypt, which does not offer hybrid, so the app
  bundles `org.conscrypt:conscrypt-android` 2.10.0, installs it at JSSE
  priority 1 in `SynaApplication.onCreate`, and calls
  `Conscrypt.setNamedGroups` while keeping the existing pinned trust manager.
  Log the negotiated group; do not assume.
  Acceptance: hybrid-only client connects; X25519-only client connects; packet
  capture shows hybrid key share; pinning tests pass; no TLS 1.2; documented
  silent-fallback/middlebox risk. **Verified 2026-12-11 (API 30 emulator):** the
  bundled client offers `X25519MLKEM768 > X25519 > P-256`; the raw socket,
  OkHttp, and the pinned client all negotiate `X25519MLKEM768` (`0x11ec`, 1216B
  key share) as seen by both `Conscrypt.getGroupName` and the transparent tap;
  pinning, TLS 1.3, and wrong-pin rejection pass. The platform-only X25519
  fallback and middlebox risk remain documented in
  [transport.md](transport.md) §3.1.
- [ ] **PQ-09 Performance and size budget.** Benchmark ML-KEM/ML-DSA on mid-range
  devices, handshake +2–6 KB per bundle/KeyPackage and +3.3 KB per ML-DSA
  signature; set max sizes, padding buckets, and DoS limits. PQ must not become
  a new memory/CPU exhaustion path.
- [ ] **PQ-10 Dual-stack migration and claims.** Capability bits, old/new
  matrix, minimum supported client, sunset date, and a "PQ not negotiated"
  warning. Never claim PQ protection for a pair that negotiated classical only,
  and never claim PQ forward secrecy from PQXDH alone.
- [ ] **PQ-11 PQ dependency review.** Current lock has `ml-kem 0.3.3` via
  OpenMLS; evaluate `0.3.7` or libcrux `>=0.0.4` and avoid RustCrypto `ml-dsa`
  `<0.1.0-rc.4` (timing/verification issues). Stay on `ed25519-dalek`/
  `x25519-dalek` 2.x for the identity path until the PQ work lands. Pin, audit,
  and test RNG failure behavior.
- [ ] **PQ-12 Server-order rollout.** Add server-side v2 bundle parsing/storage
  and feature flags before any client sends v2; define a rollback that does not
  strand PQ sessions. Test old-server/new-client and new-server/old-client.

## B. Protocol and key lifecycle

- [x] **PRO-01 Atomic OPK claim pool.** Replace best-effort single OPK fetch with
  server-side atomic claim, replenish below a threshold, expire unused keys, and
  return an explicit `prekey_unavailable` rather than silently falling back.
  Files: `server/src/api.rs`, `server/src/store.rs`, `core/src/prekey.rs`.
  Acceptance: racing senders never get the same OPK; SPK-only downgrade test.
  Landed: a per-device `one_time_prekeys` pool claimed by one `DELETE … RETURNING`
  under `BEGIN IMMEDIATE`; `GET /v1/keys/{id}` returns `remaining_opks`,
  `replenish`, `spk_expires_at`, `spk_rotation_due`, and accepts
  `?require_opk=true` for an explicit `409 prekey_unavailable`; unused OPKs expire
  after 90 days, at most 200 per device, and a claimed id can never be re-uploaded.
- [ ] **PRO-02 SPK rotation and retention.** Enforce the 7-day rotation, retain
  old private keys only for the documented overlap, and test clock skew.
  Landed: the relay keeps only the current SPK and reports `spk_rotation_due` after
  7 days; verification accepts the documented 5-minute skew past expiry and rejects
  a pathological validity longer than `SPK_MAX_VALIDITY_MS` (200 years). The
  deprecated 30-day old-SPK overlap was documented
  but never implemented (the relay stores one SPK), so "retention" is bounded to
  the current key; this matches the shipped single-SPK wire format.
- [ ] **PRO-03 Key deletion and zeroization.** Delete used message keys and old
  ratchet state; zeroize secrets; audit for secrets in logs/crash dumps; test
  process-kill recovery.
  Landed: used message keys/nonces and old chains are already zeroized on the
  advance/eviction paths; the derived `sk` copy used for root folding is now
  `Zeroizing`, and the FFI `IdentitySecrets`/`PreKeyMaterial` records redact
  secrets in `Debug` instead of printing them. Remaining work (tracked as
  `in-progress`): a full crash-dump/backtrace audit across the Android client and
  a process-kill recovery test harness.
- [ ] **PRO-04 Replay, ordering, and skipped-key bounds.** Property tests for
  out-of-order, replay, forged headers, and skipped-key eviction; keep the
  1,000/chain and 2,000 total bounds.
- [x] **PRO-05 Group revocation reality check.** Document that removal is
  sender-enforced and old epoch secrets can decrypt old messages. Evaluate a
  cryptographic revocation/key-update design; add an explicit "removed member"
  warning if full revocation is not possible.
  Landed: `docs/groups.md` has the full table (new messages no longer reach the
  member; pre-removal messages remain decryptable; the relay re-checks the
  mirror on every group endpoint). The removal dialog and the verified remove
  system event both state "This member can still read messages sent before
  their removal." Tests pin both directions: a removed member cannot decrypt
  post-removal messages, an archived pre-removal state still decrypts old ones,
  and the relay rejects the removed member's send. Full cryptographic
  revocation/remote erasure is out of scope and recorded as such. The control
  is `verified` as the reality check the acceptance criterion asks for; it is
  not a claim that removal erases history.
- [ ] **PRO-06 Key transparency / identity continuity.** Ship the continuity
  mechanisms the MET-11 decision allows (safety numbers, checkpoints, pinned
  documents); a full append-only log/AKD remains a later decision. See MET-07.
  Landed: the MET-11 decision rules out an AKD for v1. Core now derives the
  safety number from verified documents (`safety::safety_number_for_documents`),
  so v1 and v2 documents of one identity produce the same value, and
  `identity_pin::PinnedIdentity` keeps the last accepted document plus the
  sticky PQ state. It distinguishes a profile update and the v1→v2 upgrade
  from a different validly signed document for the same Syna ID, an
  equivocation at one `profile_version`, a rollback, and a v2→v1 downgrade.
  `core/tests/identity_continuity.rs` covers all four v1/v2 safety-number
  combinations and every pin outcome. Android stores the exact document per
  contact, advances the pin through the FFI after every bundle fetch, and blocks
  sends on `identity_changed`/rollback/equivocation/downgrade until the user
  verifies the new safety number. `scripts/android-pro06-device.sh` proves the
  first pin, an accepted profile update, a DH-rotation warning that blocks send,
  and the post-verification send on the API 30 emulator; recorded in
  `docs/security/identity-pin-device-proof.md`.
- [ ] **PRO-07 RNG and all-zero checks.** Test getrandom failure, all-zero
  X25519/ML-KEM secrets, low-order points, and rejection behavior; never
  generate keys from a degraded RNG.
  Landed: `crypto::random_bytes` has a `#[cfg(test)]` thread-local failure hook
  serialized by a test mutex. `crypto::tests::rng_failure_never_yields_key_material`
  proves that X25519, Ed25519, AEAD, identity, ML-DSA-65, ML-KEM key generation,
  and ML-KEM encapsulation all return `CryptoError::Random` and produce no key
  material while the hook is armed, and recover after it is dropped. The
  existing all-zero and low-order X25519 rejection stays; ML-KEM now also has an
  implicit-rejection test proving an all-zero ciphertext never yields an
  all-zero shared secret. Remaining for `verified`: no hardware or OS
  attestation for a CSPRNG that silently returns zeros; only a `getrandom`
  error and the test-only hook are detected.
- [ ] **PRO-08 Constant-time and secret handling.** Keep `forbid(unsafe_code)`
  where possible; review scoped FFI; no secret-dependent branches in new PQ
  code; no secrets in `Debug`/logs; memory locking where practical.
  Landed: `core/src` keeps `#![forbid(unsafe_code)]` and the FFI crate does too.
  Handshake/root DH temporaries and the unused `kdf_chain` HMAC output are now
  `Zeroizing`; the FFI session-state and blob/attachment records redact their
  key material in `Debug`. The PQ-04/PQ-02 audit found no `Debug` on
  `PqSigningKeyPair`, `PqKemKeyPair`, `PqSignedPreKeyRecord`, or
  `PqOneTimePreKeyRecord`; ML-DSA and ML-KEM seeds are returned in `Zeroizing`
  storage, and the derived PQ identity seed and generation seeds are zeroized.
  The PQ wrappers do not branch on secret bytes: ML-DSA signing is deterministic,
  ML-KEM decapsulation uses FIPS 203 implicit rejection, and the only
  secret-dependent comparison in the KEM is inside the dependency.
  `core/tests/secret_hygiene.rs` fails a new `Debug` derive on a secret-bearing
  type (now including the PQ types and seed fields) and fails a secret field
  formatted into an error. Remaining before `verified`: memory
  locking/allocator hygiene, a formal secret-independent-branch review of the
  wrapper code, and the Android crash-dump audit (PRO-03).
- [ ] **PRO-09 Decoder fuzzing.** Add persistent fuzz targets for CBOR,
  envelope, message body, prekey bundle, identity doc, group event, and MLS
  wire objects; run a bounded corpus in CI.
- [x] **PRO-10 Protocol versioning.** Add explicit generation/feature bits and
  tests for unknown fields, downgrade, and mixed-version behavior.
  Landed: envelope version, generation, and capability bits are documented as
  separate knobs in `docs/protocol.md` §1.1/§10. `core/tests/versioning.rs`
  covers unknown envelope/header/body fields, unknown `MessageKind`, envelope
  version and suite mismatch, version-2 group state/event rejection without
  mutation, and a capability downgrade after negotiation. Unknown fields remain
  ignored in four older document decoders (`GroupMembership`,
  `SignedGroupState`, `Receipt`, `ServerProfile`); that gap is documented.

## C. Metadata and traffic-analysis privacy

Syna already has some useful primitives: 512 B–1 MB padding buckets, a signed
group epoch chain with `FORKED` detection, an opaque `{"wake":true}` push, and
hashed audit IPs. Most work below extends those rather than inventing a new
system. A key identity nuance: a Syna ID is `H(ik_sign)` and v1 has no key
rotation, so a relay cannot substitute a key for an existing ID without failing
the ID check. The real residual risks are **split-view/withholding**, **metadata
at rest**, and **traffic shape**—not key substitution.

- [ ] **MET-01 Signed consistency checkpoints for groups and profiles.**
  `prev_hash` detects inconsistency only within one client. Add a `(gid, epoch,
  event_hash)` checkpoint and a profile/prekey checkpoint that clients compare
  on the next exchange; mismatch sets `FORKED`, blocks sends, and warns.
  Files: `core/src/group.rs`, `core/src/identity.rs`, `server/src/api.rs`,
  `android/.../GroupSystemEvents.kt`, `SynaRepository.kt`.
  Acceptance: a proxy serving divergent event logs is detected; concurrent-epoch
  false positives are handled; compare with at least two peers where possible.
- [ ] **MET-02 Blind-index local metadata.** Schema v4: `peer_bidx =
  trunc64(HMAC(per-server Keystore key, peer_id))`; keep a coarse 6 h
  `time_bucket` in the index, exact timestamp inside AES-GCM payload; lazy-load
  conversations; scope search to the open/recent window.
  Files: `EncryptedStateDatabase.kt`, `StateMessageRows.kt`, `SecureStateStore.kt`,
  `Search.kt`, `Models.kt`.
  Acceptance: a copied DB does not reveal peer IDs or exact timing; migration
  rolls back to snapshot on failure; equality/frequency leakage is documented.
  Status: schema 4, the transactional migration, and the index-only
  summary/window queries are implemented and JVM-tested. Remaining: the
  chat-list composables still read the fully hydrated in-memory state, and the
  real SQLite migration plus a raw copied-file read need the instrumented
  device test, so this control is `implemented`, not `verified`.
- [x] **MET-03 Remove sender linkage from relay indexes.** Envelope and group
  rows index the stable sender (`envelopes.sender`, `group_messages.sender_id`,
  `group_log_sender_usage`) for idempotency and quota. Replace the *indexing*
  with a per-relay keyed tag so a leaked table dump without `server_meta` does
  not name senders, and keep the quota ledger explicitly separate.
  Files: `server/src/store.rs`, `server/src/api.rs`, `server/src/db.rs`.
  Acceptance: a dump of the row tables alone cannot map a row to a Syna ID;
  quota/idempotency tests still pass; migration documented.
  **Scope limit (2026-12-11):** the 1:1 envelope *body* itself carries the
  sender in the plaintext CBOR header the recipient must receive, so removing
  the column does not hide the sender from a full database dump. The complete
  fix is MET-13; MET-03 only reduces what a partial dump or a query-time
  operator view exposes. Do not claim "the relay cannot see who sent what"
  before MET-13 ships.
  **Implemented (2026-12-12):** `sender_tag` columns hold a 128-bit
  `HMAC-SHA256` tag under the sibling `syna.db.sender-tag.key` file (mode 0600,
  migrated out of `server_meta` on first open); the group fetch field is served
  from a non-indexed AES-GCM `sender_sealed` value; `storage_sender_ledger` keeps
  group quota separate. The one-transaction migration backfills legacy
  rows, verifies counts, rolls back on failure, refuses a newer generation, and
  fails closed if the key is lost. The key is a 0600 sibling file, not a
  `server_meta` row, so a database-only dump cannot recompute tags; a host or
  backup copy including the key file still can.
  **Opt-in (2026-12-15):** `SYNA_REQUIRE_V2_ENVELOPES=1` refuses v1
  setup/invite bundles, v1 prekey updates, non-negotiating fetches, and v1
  envelopes with `426 v2_required`. This prepares the v1 sunset without moving
  the default.
  **Verified (2026-12-15):** index minimization is done for its stated
  acceptance. The default still accepts a v1 body with a plaintext sender, and a
  key-file-inclusive host dump still maps; the complete sender-hiding claim is
  MET-13, which remains `implemented`.
- [ ] **MET-13 Recipient-encrypted envelope headers.** The 1:1 header
  (sender, kind, message id, ratchet public key) is canonical CBOR in the clear
  inside the stored envelope so the relay can route and the recipient can
  decrypt. Move the sender-bearing fields into the AEAD-protected content, or
  wrap the header to the recipient's long-term key, leaving only the routing
  minimum (recipient mailbox, sequence, size class) visible.
  Files: `core/src/envelope.rs`, `core/src/session.rs`, `server/src/api.rs`,
  `android/.../SynaRepository.kt`.
  Acceptance: a stored envelope plus a full database dump does not reveal the
  sender; legacy envelopes remain decryptable; envelope version or a capability
  bit gates the new format and old clients keep working until the sunset.
  **Landed:** server 0.1.7 defaults to v2-only envelopes: v1 setup/prekey
  bundles, non-negotiating fetches, and v1 envelopes get `426 v2_required`.
  `v2_required_total` measures refusals for the one-release opt-out
  `SYNA_REQUIRE_V2_ENVELOPES=0`. With the sibling sender-tag key file, a
  database-only dump has neither a sender body nor the tag key. The rollout,
  minimum client 0.1.7, rollback, and acceptance are in
  `docs/security/v2-default-rollout.md`. Accepted residuals: header wrapping
  uses the long-term identity DH (no header forward secrecy); a physical-device
  size capture belongs to MET-05/MET-12; per-device wrapping is required only if
  multi-device is added (not in v1). The control is `verified` for its stated
  acceptance.
- [ ] **MET-04 Log, retention, and IP minimization.** Default logs must contain
  no Syna ID, mailbox/group ID, path IDs, or tokens; access logs opt-in and
  ≤24 h; IP hash keyed per boot and truncated; audit retention 30–90 days;
  `GET /v1/admin/logs` redacts IDs; document the subpoena surface.
  Files: `server/src/main.rs`, `server/src/api.rs`, `server/src/store.rs`,
  `docs/server.md`.
  Acceptance: log-scan tests for IDs/tokens; retention config; admin view
  redaction.
- [ ] **MET-05 Padding and batching parity for 1:1 and MLS.** MLS currently uses
  `padding_size(0)` while 1:1 uses 12 buckets; group fan-out reveals N and
  sub-second timing. Put both through the same size buckets, add randomized
  0–500 ms send jitter, fixed-size fetch pages with last-page padding, and no
  cover traffic by default. Measure battery/latency.
  Files: `core/src/mls.rs`, `core/src/session.rs`, send path, `SynaRepository.kt`.
  Acceptance: size-distribution test, battery delta <2%/day, documented
  residual (recipient count still visible).
  **Update (2026-12-11, MET-05 implemented):** 1:1 and MLS application messages
  share the twelve ciphertext buckets (`core/src/padding.rs`); MLS sets
  OpenMLS `padding_size` per message so the ciphertext is exactly the bucket,
  with a fixed 62–64 B framing prefix on the wire. Handshake proposal/commit
  private messages use a fixed 512 B block; Welcomes are not block-padded.
  Android delays every `sendEnvelope` and
  `sendGroupMlsMessage` by 0–500 ms. Envelope and group fetch pages are fixed
  at 50/100 and ignore the caller's `limit`. Size-distribution and page tests
  pass; on-device battery (`<2%/day`) and real-device latency remain unmeasured,
  so the control stays `implemented`.
- [ ] **MET-06 Push metadata.** Keep the opaque wake, add fixed-size bodies, no
  server/mailbox/group/message IDs, coalescing, endpoint rotation ≤30 days and
  on reinstall, and a full disable switch. Document that the distributor sees
  endpoint/timing/frequency/IP.
  Files: `server/src/api.rs`, `PushRegistration.kt`, `SynaPushService.kt`,
  `docs/adr/0004-push-foreground-service.md`.
  Acceptance: no stable IDs in wake/URL; rotation test; disable path.
- [ ] **MET-07 Sealed sender (opt-in, contacts-only).** Treat as P1, not P0:
  in a small self-hosted circle the relay still sees recipient, timing, sizes,
  and IP, so one-sided anonymity is limited. If shipped, use short-lived sender
  certificates + recipient delivery tokens, non-contacts rejected, token
  rotation on block, and per-token rate limits.
  Files: `core/src/envelope.rs`, `core/src/prekey.rs`, `server/src/api.rs`,
  `SynaApi.kt`, `PushRegistration.kt`.
  Acceptance: relay cannot learn sender for opted-in messages; abuse controls
  tested; docs state the small-anonymity-set limitation.
  **Landed (2026-12-19):** opt-in relay tokens and `POST /v1/sealed/envelopes`
  (token-only, v2-only, single-use, expiry, revocation, rate limit, capability
  gated; stored under `sealed:<token-hash>`). Android token exchange/UX,
  block-revokes-tokens wiring, and a device-level unlinkability test remain;
  status is `implemented`, not `verified`.
- [ ] **MET-08 Group/profile metadata minimization.** Move group name/avatar
  into the signed encrypted group state where possible; relay stores opaque
  bytes/hash; avatars served only to members; strip EXIF; prune profile history
  to current + 30 days; remove plaintext names from admin views.
  Files: `core/src/group.rs`, `server/src/api/avatars.rs`, `server/src/api.rs`,
  `Models.kt`, `docs/groups.md`.
  Acceptance: no name index/plaintext group name in relay DB; avatar access
  control; EXIF test.
  **Update (2026-12-12, MET-08 implemented):** identity/group/server uploads
  are container-sanitized before hashing (JPEG APP1/APP3–APP15/COM, PNG
  `eXIf`/text/time chunks, WebP `EXIF`/`XMP`; pixel data copied, no re-encode).
  Identity avatar fetch is limited to the owner, a live group co-member, or a
  retained envelope contact; group avatars stay member-only (`404` otherwise).
  The owner `/v1/members` view no longer returns display names or avatar
  references, group names are never logged, and group rename/avatar event
  history is pruned to the newest 1,000 events and 30 days while the current
  signed state is retained. `groups.name`/avatar columns still mirror the
  unencrypted signed state because `GET /v1/groups` and invite redemption need
  the current name for wire compatibility; the mirror has no index, is never
  logged, and is never exposed to a non-member. Removing it needs a protocol
  change, so the control is `implemented`, not `verified`.
- [ ] **MET-09 Group membership hiding (research).** Full hiding needs
  Signal-style anonymous credentials or per-member fan-out; MLS under server
  fan-out cannot hide the roster. Keep as P2/XL; document that membership and
  sender are still relay-visible until then.
- [ ] **MET-10 IP unlinkability (research).** Evaluate OHTTP (RFC 9458) or Tor
  for an opt-in path; the relay then sees the gateway IP only. Document latency,
  gateway trust, and the small-anonymity-set caveat. Do not call the default
  path anonymous.
- [ ] **MET-11 Key transparency scope.** Do **not** build a full AKD/Merkle
  directory for v1: the ID commits the key and there is no rotation. Build
  checkpoints + gossip + safety-number UX instead; revisit a log only if key
  rotation or multi-device is added.
- [ ] **MET-12 Traffic-analysis test harness.** Measure size/timing leakage in a
  lab and track regressions when adding PQ, attachments, or MLS padding. Cover
  traffic is not a default recommendation; batching + padding + optional delay
  is the cost point for a small mobile product.

## D. Android client and endpoint

- [ ] **CLI-01 Keystore security level.** Read `KeyInfo.getSecurityLevel()` and
  require TEE/StrongBox where the threat model demands it; warn when keys are
  software-backed. Add a settings/diagnostic status.
- [ ] **CLI-02 Key attestation.** Evaluate Android key attestation for local
  integrity; do not make a remote server trust claim that a self-hosted operator
  cannot verify. At minimum, detect downgrade to software keys.
- [ ] **CLI-03 At-rest key protection.** Bind the data key to user
  authentication where appropriate; rate-limit app-lock attempts; document
  loss-of-device behavior. Keep no-recovery as a product decision.
- [ ] **CLI-04 Device posture.** Detect rooted/unlocked/debuggable builds and
  warn; do not pretend this is a hard boundary. Define minimum patch level.
- [ ] **CLI-05 Screen/notification/clipboard.** Keep `FLAG_SECURE`; suppress
  sensitive notification previews; use Android 13+ sensitive clipboard flags;
  disable recents thumbnails on API 33+; document screenshots and accessibility
  abuse. Add tests for each surface.
- [ ] **CLI-06 Duress/panic wipe (optional).** Decide whether to add a
  destructive panic wipe; document that it is not deniability and does not
  resist coercion. Do not ship it as a security guarantee without UX review.
- [ ] **CLI-07 Network posture.** Cleartext off in release; TLS pinning;
  WebSocket TLS; certificate rotation UX; no silent TOFU; proxy support plan.
- [ ] **CLI-08 Attachment cache lifecycle.** Secure deletion, short-lived
  plaintext cache, no world-readable files, no backup of decrypted media.
- [ ] **CLI-09 Release build hygiene.** R8/release manifest, no debug keys, no
  logging of secrets, no exported components, verified `networkSecurityConfig`.
- [ ] **CLI-10 Security UX.** Make "unaudited", key-change, verification, and
  metadata warnings visible without overwhelming normal users.
- [ ] **CLI-11 Key binding matrix.** Test TEE, StrongBox, software-backed, and
  auth-bound keys separately; keep a non-auth-bound wrapping key for background
  sync if auth-bound keys would break delivery. Surface the active security
  level in Settings → Security.

## E. Server, transport, and administration

- [ ] **SRV-01 RFC 9266 TLS exporter binding.** Replace certificate-fingerprint
  binding with a per-connection exporter (or a signed channel binding) and add
  tests; keep certificate pinning as a second layer. Evaluate moving transport
  into Rust for Android.
- [ ] **SRV-02 TLS hardening.** TLS 1.3 only, hybrid PQ where available, cert
  rotation, pin-change review, no 0-RTT auth, proxy-aware deployment.
- [ ] **SRV-03 Push SSRF/DNS rebinding.** Resolve and validate egress at send
  time; block redirects/private ranges; sign wake payloads; rate-limit
  registration; retry/dead-endpoint policy.
- [ ] **SRV-04 Quotas, rate limits, and Argon2.** Benchmark Argon2id parameters;
  keep per-IP/per-identity/global buckets; test concurrent blob uploads and
  invite redemption; stream legacy uploads instead of buffering 100 MiB.
- [ ] **SRV-05 Token/session lifecycle.** Hashed tokens, rotation, revocation on
  ban/delete/restore, idempotent retry; test races (ban vs register, delete vs
  push).
- [ ] **SRV-06 Audit log integrity.** Add a hash chain or append-only sink;
  document that host root can tamper; retention/redaction tests.
- [ ] **SRV-07 Host hardening.** systemd sandboxing (`NoNewPrivileges`,
  `ProtectSystem`, `PrivateTmp`, seccomp where possible), dedicated user,
  disk encryption, file permissions, firewall, TLS key 0600.
- [ ] **SRV-08 Admin API and break-glass.** Local-token scope, CSRF/origin
  checks, rate limits, audit every admin action, documented recovery.
- [ ] **SRV-09 Server identity key protection.** Move server signing key to an
  OS keychain/HSM or encrypted file; document rotation/compromise procedure.
- [ ] **SRV-10 Backup path encryption.** See BKP-01; ensure the relay never
  writes plaintext backups off-host by default.
- [ ] **SRV-11 WebSocket auth placement.** Keep the bearer token in the
  `Authorization` header (current client); never move it to a query string
  where proxies/logs can capture it. Add `Origin` allow-listing, connection
  caps, idle timeouts, and max frame sizes. Test the UnifiedPush wake path with
  the same rules.
- [ ] **SRV-12 Argon2 parameter migration.** Store verifier parameters; rehash on
  successful verify when params are below current target; add owner "revoke all
  sessions"; keep the Argon2 semaphore to avoid CPU spikes. Current target is
  Argon2id 64 MiB / t=3 / p=1; benchmark before raising.

## F. Backup and key management

- [ ] **BKP-01 Encrypted off-host backups.** Wrap the backup tree in an
  authenticated encrypted archive (age/Argon2id or envelope encryption);
  separate the passphrase/key from the backup; include the manifest hash.
- [ ] **BKP-02 Manifest signing and restore verification.** Sign the manifest;
  verify database SHA-256, file counts, TLS key/cert pairing, and server ID
  before restore; reject schema downgrades.
- [ ] **BKP-03 Restore drills.** Automate a restore into a scratch host and
  smoke-test login, send/receive, attachments, groups, and owner/admin state.
- [ ] **BKP-04 Key compromise runbook.** Cover server identity, TLS key, admin
  key, release signing key, and Android signing key; define rotation,
  revocation, client notification, and rollback.
- [ ] **BKP-05 Server GUI secrets.** Store admin tokens/keys in the OS keychain
  where possible; no plaintext tokens in logs/config; redact diagnostics.
- [ ] **BKP-06 Android export.** If chat export exists, make the plaintext
  warning explicit; never include keys or tokens; consider encrypted export.
- [ ] **BKP-07 PQ-ready backup recipients.** Age v1.3+ supports PQ recipients
  (`age1pq1`); evaluate for long-lived off-host backups and document the
  compatibility/restore tooling. Never make the only backup copy depend on an
  experimental recipient without a tested recovery path.

## G. Supply chain and release integrity

- [ ] **SUP-01 Mandatory dependency audit in CI.** Add `cargo audit` (pinned
  advisory DB) and `cargo deny` (`deny.toml`) as required jobs; fail on
  high/critical; allow documented exceptions with expiry.
- [ ] **SUP-02 SBOM per release.** Generate CycloneDX/SPDX for Rust, Gradle, and
  native libraries; publish with checksums; diff between releases.
- [ ] **SUP-03 Reproducible builds.** Pin toolchains/NDK/Gradle, verify
  artifact hashes from a clean build, document non-reproducible inputs.
- [ ] **SUP-04 Security upgrade SLA.** Track OpenMLS/rustls/aws-lc-rs/
  ed25519-dalek/x25519-dalek/aes-gcm; define patch windows and an emergency
  release path.
- [ ] **SUP-05 Release key protection.** Offline/HSM signing, split custody,
  rotation plan, APK signing key continuity (a new key is a new app identity).
- [ ] **SUP-06 Platform signing.** macOS Developer ID + notarization when
  feasible; Windows Authenticode; document unsigned fallback.
- [ ] **SUP-07 Verification UX.** Publish Sigstore identity/OIDC issuer and
  checksum instructions; add an automated verifier for release assets.
- [ ] **SUP-08 Dependency policy.** `cargo-deny` for licenses/sources/
  unmaintained crates; exclude unknown registries; review new dependencies.
- [ ] **SUP-09 Fuzz/property tests in CI.** Bounded fuzz smoke plus full
  periodic runs; store corpus and crash artifacts.
- [ ] **SUP-10 Update automation.** Dependabot/Renovate with review, lockfile
  updates, and a "no silent crypto upgrade" rule.
- [ ] **SUP-11 Remove unmaintained crates.** Migrate `rustls-pemfile` to
  `rustls-pki-types` `PemObject`; run `cargo deny` unmaintained checks; keep an
  allow-list with expiry for accepted advisories.
- [ ] **SUP-12 Build provenance attestations.** Add GitHub artifact
  attestations / SLSA provenance alongside Sigstore; verify with `gh attestation
  verify` in the release checklist. Document that keyless OIDC still trusts the
  GitHub account.
- [ ] **SUP-13 Upgrade rustls.** Move to >=0.23.48 for the October 2026 fixes
  and preferred `X25519MLKEM768`; add a negotiation test and a fallback test.

## H. Testing and assurance

- [ ] **TST-01 Wire-decoder fuzzing.** CBOR, envelope, message body, prekey,
  identity, group event, MLS; malformed/oversized/nested inputs.
- [ ] **TST-02 Ratchet property tests.** Out-of-order, replay, skipped keys,
  ratchet reset, crash/restart, forged headers.
- [ ] **TST-03 Interop matrix.** Old/new client/relay combinations, downgrade
  attempts, capability negotiation, PQ/classical pairs.
  Landed: `scripts/legacy-interop.sh` builds the real v0.1.0/v0.1.1 relay
  binaries and a client from the tagged core, then runs setup/auth/invite/
  prekeys/SESSION_INIT/ratchet/ack/reply/mailbox isolation in both directions;
  `scripts/android-legacy-onboarding.sh` runs the shipped APK's repository
  against the same tagged relays on the API 30 emulator. Remaining: the tagged
  APK's own UI/group wake-up, PQ/classical pairs (TST-04/PQ-08), and the
  user-visible backup-manifest/ownership-transfer difference.
- [ ] **TST-04 PQ KATs.** Hybrid handshake, signatures, prekeys, TLS group
  negotiation, RNG failure.
- [ ] **TST-05 Metadata leakage tests.** Scan DB/logs/network for peer IDs,
  timestamps, tokens, plaintext, stable push IDs.
- [ ] **TST-06 Backup tests.** Encryption, tamper detection, restore, schema
  downgrade, key loss.
- [ ] **TST-07 Android instrumentation.** Keystore, DB crash/snapshot, app lock,
  screenshot protection, notification preview, clipboard flags.
- [ ] **TST-08 Device matrix.** API 28/30/35+, TEE/StrongBox/software, patched/
  unpatched, large font/TalkBack (security UX).
- [ ] **TST-09 DoS/load tests.** Blob concurrency, invite redemption, MLS
  fan-out, push registration, auth floods.
- [ ] **TST-10 Audit-readiness packet.** Keep threat model, SBOM, test evidence,
  known gaps, and reproduction commands current (not an audit itself).
- [ ] **TST-11 TEE failure-class matrix.** Cover TEE-only, StrongBox, software
  keys, auth-bound keys, and known Keystore/KeyMint failure classes; test
  migration from `state.bin`, crash recovery, and key-invalidation behavior.

## I. Operations and incident response

- [ ] **OPS-01 Patch SLA and CVE watch.** Subscribe to RustSec, OpenMLS,
  rustls, Android bulletins; define 7/30/90-day windows by severity.
- [ ] **OPS-02 Incident response runbook.** Key compromise, server seizure,
  lost device, malicious relay, backup theft, supply-chain compromise.
- [ ] **OPS-03 Monitoring/alerting.** Auth failures, quota exhaustion, backup
  failures, TLS pin changes, unusual admin actions; no secret contents in
  alerts.
- [ ] **OPS-04 Backup retention/offsite.** Encrypted, tested, access-controlled;
  document restore time and ownership rollback.
- [ ] **OPS-05 Self-hosting hardening guide.** systemd, firewall, TLS, disk
  encryption, least privilege, log retention, no public admin port.
- [ ] **OPS-06 Disclosure process.** Keep private vulnerability reporting
  enabled; publish advisory template and response targets.
- [ ] **OPS-07 User guidance.** High-risk use, safety numbers, metadata
  expectations, screenshot/notification/clipboard limits, no recovery.
- [ ] **OPS-08 Rollback plan.** Keep previous binary/APK/backup; schema
  downgrade rejection; client/server rollback matrix.
- [ ] **OPS-09 systemd sandbox specifics.** Add
  `SystemCallFilter=@system-service`, `SystemCallArchitectures=native`,
  `RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX`, `MemoryDenyWriteExecute`,
  `PrivateDevices`, empty `CapabilityBoundingSet`, and `UMask=0077`; record
  `systemd-analyze security` before/after. Verify no JIT or FFI needs W+X.
- [ ] **OPS-10 Monitoring and alerting.** Add loopback-only counters for failed
  admissions/min, WebSocket churn, backup age/failure, disk %, certificate
  expiry, and auth-failure spikes. No identities or message metadata in labels.

## J. Documentation and transparency

- [ ] **DOC-01 Update threat model.** Add PQ, metadata, backup encryption,
  key transparency, and the exact limits of TLS/exporter binding.
- [ ] **DOC-02 Claims policy.** No "secure", "private", or "anonymous" claim
  without a matching test/audit; keep "unaudited" visible.
- [ ] **DOC-03 Compatibility and upgrade runbooks.** Keep the HTML compatibility
  checker, release notes, and operational checklists current.
- [ ] **DOC-04 Transparency artifacts.** Publish SBOM, checksums, Sigstore
  bundle, build info, and known limitations per release.
- [ ] **DOC-05 User-facing security status.** A short "what is protected / what
  is not" page linked from the app and README.

## Phased plan

Phase and status are machine state in
[security/controls.toml](security/controls.toml); the table below is generated
from it by `scripts/security-program.py --sync`. Gates (G0–G7) and the
definition of done are in [security-program.md](security-program.md).

<!-- BEGIN GENERATED PHASED PLAN (scripts/security-program.py --sync) -->

Generated from `docs/security/controls.toml`. Do not edit by hand; run
`python3 scripts/security-program.py --sync`. Every checklist control
appears in exactly one phase below.

### Phase 0 — next 30 days, no protocol break

| Gate | Controls |
| --- | --- |
| G0 — Baseline, claims, and documentation truth | `BASE-01`, `BASE-02`, `BASE-03`, `DOC-02` |
| G1 — Supply chain and release integrity | `SUP-01`, `SUP-02`, `SUP-08`, `SUP-11`, `SUP-13` |
| G2 — Data protection at rest: backup, keys, restore | `BKP-01`, `BKP-02` |
| G3 — Transport and server identity | `SRV-02`, `SRV-03`, `SRV-04`, `SRV-05`, `SRV-10`, `SRV-11` |
| G4 — Android endpoint hardening | `CLI-01`, `CLI-03`, `CLI-04`, `CLI-05`, `CLI-07`, `CLI-09`, `CLI-10`, `CLI-11` |
| G5 — Metadata and traffic-analysis privacy | `MET-04`, `MET-06` |
| G6 — Protocol and key lifecycle | `PQ-08`, `PRO-09` |
| G7 — Assurance, testing, and operations | `OPS-09`, `OPS-10`, `TST-01` |

32/32 done in this phase.

### Phase 1 — 1–3 months, contained design work

| Gate | Controls |
| --- | --- |
| G0 — Baseline, claims, and documentation truth | `DOC-01`, `DOC-03`, `DOC-04`, `DOC-05` |
| G1 — Supply chain and release integrity | `SUP-03`, `SUP-04`, `SUP-05`, `SUP-06`, `SUP-07`, `SUP-09`, `SUP-10`, `SUP-12` |
| G2 — Data protection at rest: backup, keys, restore | `BKP-03`, `BKP-04`, `BKP-05`, `BKP-06` |
| G3 — Transport and server identity | `SRV-01`, `SRV-06`, `SRV-07`, `SRV-09`, `SRV-12` |
| G4 — Android endpoint hardening | `CLI-08` |
| G5 — Metadata and traffic-analysis privacy | `MET-01`, `MET-02`, `MET-03`, `MET-05`, `MET-08`, `MET-11`, `MET-12` |
| G6 — Protocol and key lifecycle | `PRO-01`, `PRO-02`, `PRO-03`, `PRO-04`, `PRO-07`, `PRO-10` |
| G7 — Assurance, testing, and operations | `OPS-01`, `OPS-02`, `OPS-03`, `OPS-04`, `OPS-05`, `OPS-06`, `OPS-07`, `OPS-08`, `TST-02`, `TST-03`, `TST-05`, `TST-06`, `TST-07`, `TST-08`, `TST-09`, `TST-10`, `TST-11` |

44/52 done in this phase.

### Phase 2 — 3–6 months, protocol/privacy migration

| Gate | Controls |
| --- | --- |
| G2 — Data protection at rest: backup, keys, restore | `BKP-07` |
| G5 — Metadata and traffic-analysis privacy | `MET-07`, `MET-09`, `MET-13` |
| G6 — Protocol and key lifecycle | `PQ-01`, `PQ-02`, `PQ-03`, `PQ-04`, `PQ-05`, `PQ-06`, `PQ-09`, `PQ-10`, `PQ-11`, `PQ-12`, `PRO-05`, `PRO-06`, `PRO-08` |
| G7 — Assurance, testing, and operations | `TST-04` |

12/18 done in this phase.

### Phase 3 — 6–12 months, research and default flips

| Gate | Controls |
| --- | --- |
| G5 — Metadata and traffic-analysis privacy | `MET-10` |
| G6 — Protocol and key lifecycle | `PQ-07` |

0/2 done in this phase.

<!-- END GENERATED PHASED PLAN -->

## Exit criteria for "security-hardened" (internal)

- No known high/critical dependency advisories; CI audit/deny/SBOM green.
- `rustls >=0.23.48`; no unmaintained `rustls-pemfile`; TLS hybrid negotiated
  and logged; TLS exporter binding implemented and tested.
- Encrypted backups and a successful restore drill on a clean host.
- Fuzz targets run in CI; no known decoder crash/DoS.
- Metadata leakage test passes for DB, logs, push, sender linkage, and network;
  consistency checkpoints detect split-view logs.
- PQXDH 1:1 tested with old/new interop and downgrade protection; PQ identity
  signatures tested; PQ claims match the actual negotiated suite (no PQ forward
  secrecy claim from PQXDH alone).
- Keystore security level, StrongBox/auth-binding behavior, and device posture
  surfaced to users; TEE failure matrix tested.
- Threat model, claims, and user guidance updated; no unqualified "secure".
- External audit is still required before any external security claim.

## Explicit non-goals / accepted risks for now

- No external audit, no certification, no Apple notarization yet.
- No deniability, duress resistance, anonymity network, or sealed sender until
  designed; do not claim them. If sealed sender ships, it is opt-in and
  contacts-only, not anonymity.
- No multi-device, identity recovery, or key rotation in v1; a full AKD/Merkle
  key-transparency log is therefore not a v1 goal—use checkpoints and gossip.
- No full group-membership hiding under MLS server fan-out; the relay still sees
  membership and sender metadata until a much larger redesign.
- Metadata is visible to the relay by design; reducing it is a roadmap item, not
  a current guarantee.
- Backups are sealed by default since BKP-01 (Argon2id + AES-256-GCM); a
  passphrase-less plaintext backup requires an explicit, warned opt-out and must
  not be the only copy. PQ-ready recipients are not shipped (BKP-07).
- PQ protection is not present until PQ-02/PQ-04/PQ-06 ship; do not claim it
  from TLS hybrid alone. PQXDH protects establishment, not a PQ ratchet or PQ
  forward secrecy.

## References

- [Threat model](threat-model.md)
- [Audit packet and known limitations](audit-packet.md)
- [M1 status and remaining gates](m1-status.md)
- [Transport and TLS binding](transport.md)
- [Backup and restore](backup.md)
- [Release process](release.md)
- [Compatibility checker](compatibility.html)
- [Security policy](../SECURITY.md)
- [OpenMLS security advisories](https://github.com/openmls/openmls/security/advisories)
- [RustSec advisory database](https://rustsec.org/advisories)
- [NIST IR 8547 final](https://csrc.nist.gov/pubs/ir/8547/final)
- [Signal PQXDH](https://signal.org/docs/specifications/pqxdh/)
- [Signal SPQR](https://signal.org/blog/spqr/)
- [RFC 10073 composite ML-DSA](https://www.rfc-editor.org/rfc/rfc10073.html)
- [MLS PQ ciphersuites draft](https://datatracker.ietf.org/doc/draft-ietf-mls-pq-ciphersuites/)
- [rustls defaults and PQ](https://rustls.dev/docs/rustls/manual/_05_defaults/index.html)
- [Conscrypt](https://github.com/google/conscrypt)
- [Android Security Bulletins](https://source.android.com/docs/security/bulletin)
- [Android key attestation](https://source.android.com/docs/security/features/keystore)
- [RFC 9266 TLS exporter](https://www.rfc-editor.org/rfc/rfc9266.html)
- [age PQ recipients](https://github.com/FiloSottile/age/releases/tag/v1.3.0)
- [CipherSweet leakage notes](https://ciphersweet.paragonie.com/security)
