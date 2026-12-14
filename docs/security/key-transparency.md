# Key transparency scope (MET-11)

Status: v1 scope decision. This is a design record, not a security claim; Syna
is unaudited. Owner: security programme. Decision date: 2026-12-11.

## Decision

v1 does **not** ship an AKD, Merkle tree, or append-only key directory. The
identity model makes a transparency log mostly redundant for the threat it is
meant to address, and a log without independent witnesses would add cost and a
misleading "transparency" label without adding verification.

v1 ships self-authenticating identity documents, out-of-band safety numbers, and
signed group consistency checkpoints. The residual split-view and withholding
risks are documented below, and the triggers that would reopen this decision are
explicit.

## Why a full log is not justified for v1

- **The Syna ID commits to the signing key.** `SynaId = H(ik_sign)[0..16]`, the
  first 128 bits of SHA-256 over the Ed25519 identity signing key. A client
  recomputes the ID from any identity document it receives and verifies the
  document signature. A relay that substitutes a different key for an existing
  ID must find a second preimage of that 128-bit value (about 2^128 work) or
  forge Ed25519. Truncation gives 64-bit collision resistance for two freely
  chosen keys, which is a birthday bound rather than a targeted substitution; a
  log cannot make the targeted substitution easier to detect than the ID check
  already does.
- **There is no key rotation in v1.** `docs/protocol.md` §2 defines one identity
  signing key for the lifetime of an ID and rejects a same-ID document with a
  different key as an attack. A transparency log earns its keep by making key
  changes auditable and rollback-evident; there are no key changes to log.
- **There is one device.** `device_id = 0` and the device key is `ik_sign`; there
  is no device-certificate graph, no per-device revocation, and no need to
  prove that a set of device keys belongs to one identity.
- **A single-operator log is not transparency.** An AKD operated by the same
  relay that serves the directory only proves that the relay is consistent with
  itself. Meaningful transparency needs independent auditors, witnesses, or
  gossip that reaches parties the relay cannot partition. That infrastructure is
  a separate project and is not a v1 deliverable.
- **Cost and failure modes.** A log adds a second consistency protocol, client
  storage and sync, inclusion/consistency proof verification, and a new
  availability dependency. For a small self-hosted mobile product with no key
  changes, that is complexity without a matching threat reduction.

## What v1 ships instead

| Mechanism | What it proves | Where |
| --- | --- | --- |
| Self-authenticating `IdentityDoc` | The document's `ik_sign` hashes to the claimed `SynaId` and the document is signed by that key. The relay serves the exact signed bytes and cannot rewrite them undetected. | `docs/protocol.md` §2, `core/src/identity.rs`, `core/src/prekey.rs` |
| Safety numbers | Two people who compare the 12-group value out of band share the same view of both identity keys. The value is computed locally from verified keys, never trusted from a link. It is identical for v1 and v2 documents of one identity. | `docs/protocol.md` §2, `core/src/safety.rs` |
| Pinned peer document | A client that pinned the last verified document detects a different validly signed document for the same Syna ID, a rollback, or an equivocation. A legitimate profile update and the v1→v2 upgrade are distinguished from an attack. | `docs/protocol.md` §2, `core/src/identity_pin.rs` |
| Group event hash chain | Within one client, every membership event binds its predecessor, so a fork or replay inside the observed chain is detected. | `docs/protocol.md` §7, `core/src/group.rs` |
| Signed `GroupCheckpoint` exchange | Two members who exchange a checkpoint can detect that the relay showed them different history (`Diverged`) or that one is behind. A divergence names the peer and blocks sends. The relay also publishes `latest_event_hash`, and a mismatch with the local chain is a fork. | `docs/protocol.md` §7, `core/src/consistency.rs`, `core/src/message_body.rs` |

The checkpoint exchange is a peer control message, not a gossip network and not
a log. It is rate-limited, enabled only for MLS groups, and a missing or
unverifiable checkpoint is never treated as a pass.

### Client continuity checks (PRO-06)

The safety number is the stable fingerprint for one identity: it hashes the two
Ed25519 signing keys only, so display-name/avatar/profile changes and the v1→v2
PQ upgrade do not change it. `safety::safety_number_for_documents` takes two
verified `IdentityDoc`s and returns the same 12 groups as
`safety::safety_number` on the raw keys; `core/tests/identity_continuity.rs`
checks all four v1/v2 combinations.

`identity_pin::PinnedIdentity` stores the last accepted document plus its
`SHA-256` and the peer's sticky `PqSignatureState`. On each later fetch or
prekey-bundle update the client calls `advance`:

| Result | Meaning | Client action |
| --- | --- | --- |
| `Unchanged` | Exact pinned bytes. | Continue. |
| `ProfileUpdated` | Same identity keys, higher `profile_version`. | Adopt, then show the new name/avatar. |
| `PqUpgraded` | Same keys and profile metadata, document gained ML-DSA-65. | Adopt and keep the sticky upgrade state. |
| `IdentityChanged` | Signing or DH key differs for the same Syna ID. | Fail closed; treat as an attack, never a key update. |
| `Equivocation` | Two different valid documents claim the same profile version. | Fail closed; warn the user. |
| `Rollback` | Older profile version than the pin. | Ignore or fail closed; never downgrade. |
| `Verify(Downgrade)` | v1 document after a v2 document, or v1 under a negotiated PQ peer. | Fail closed. |

The pin is client-local state, not a network protocol. Android stores the
exact document bytes in the contact record, calls the FFI
`advance_identity_pin` (core `PinnedIdentity::advance`) after every prekey-bundle
fetch, and blocks new sends while the outcome is an attack until the user
compares the safety number and accepts the reviewed document. The device proof
is `docs/security/identity-pin-device-proof.md`. It must not be presented as key
transparency: a relay that shows each client one stable view is still
undetected, and a lone client has nothing to compare.

## Residual risk

These are accepted for v1 and must stay in the threat model:

1. **A relay that lies consistently to every client.** If the relay gives each
   client a self-consistent event chain, no client sees a contradiction locally.
   Checkpoints only help when two members compare and the relay cannot prevent
   that comparison.
2. **Withholding and partitioning.** The relay can drop an event, delay it, or
   keep two members from exchanging checkpoints. A client may keep sending on a
   stale view until it learns otherwise. A removed member may not learn about the
   removal from the relay, though senders exclude them from fan-out.
3. **Colluding members.** Group members sign checkpoints with their own keys. A
   member (or a set of members, including a compromised owner/admin key) can
   sign a false view, or collude with the relay. Checkpoints prove what a peer
   signed, not that the peer is honest.
4. **No third-party proof.** A client cannot prove to an outside auditor that the
   view it saw was the only view, because there is no log, no inclusion proof,
   and no witness. "Key transparency" is therefore not a v1 claim.
5. **A lone client has nothing to compare.** Without a second party, checkpoint
   exchange does not run. The identity check still binds the key to the ID, but
   split-view detection needs two observers.
6. **Directory availability.** The relay can withhold an identity document or
   serve an old one. A missing document is a lookup failure, never a reason to
   accept an unsigned or mismatched key. There is no key-change history to roll
   back today; if rotation is added without a log, a rollback of a key update
   would become undetectable.

See `docs/threat-model.md` §10 (group threats) and §16.2 (metadata residual
risks), and the controls `MET-01`, `MET-11`, and `PRO-06` in
`docs/security/controls.toml`.

## Triggers that reopen this decision

A design review is required before any of these ships; a trigger does not
automatically mean "build an AKD", but it invalidates the assumptions above:

1. **Same-ID key rotation, re-registration, or recovery that preserves the ID.**
   The ID would no longer commit to a single key, so clients would need a
   verifiable key history and rollback protection.
2. **Multi-device or device certificates.** Adding per-device keys and
   revocation creates a mutable key set that a directory or log can make
   auditable.
3. **Federation or a shared identity directory.** A second operator, or clients
   that resolve IDs outside one relay, need a cross-operator consistency story.
4. **A requirement to prove consistency to a party outside the group**, such as
   an external auditor, regulator, or bridge.
5. **Any incident where a relay successfully serves a substituted key for an ID**,
   or where members cannot detect a sustained split view with the shipped
   mechanisms.
6. **A change to the identity derivation** (hash truncation, key algorithm, or
   ID encoding) that weakens the binding between `SynaId` and `ik_sign`.

## Verification

The decision is checked by `scripts/check-key-transparency-scope.py`, which
requires the assumptions, shipped mechanisms, residual risks, and reopen
triggers above to remain present. Protocol behaviour is covered by the
consistency and safety tests:

```sh
python3 -I scripts/check-key-transparency-scope.py
cargo test --locked -p syna-core consistency::
cargo test --locked -p syna-core safety::
cargo test --locked -p syna-core --test identity_continuity
```
