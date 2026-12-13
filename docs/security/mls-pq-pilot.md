# MLS post-quantum ciphersuite pilot (PQ-06)

Status: **spike complete, not shippable.** Production stays on
`MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519` (code point `0x0001`). No PQ
ciphersuite and no provisional code point is compiled into a shipped build, and
this page is not a claim of post-quantum protection for group messages.

This page records what was tested on 2026-12-14, the exact blockers, the
measured cost, and what has to change before the pilot can become a feature.

## 1. Decision

- The default ciphersuite, default features, `ENVELOPE_VERSION`, and every
  version number are unchanged by this spike.
- A `mls-pq` cargo feature that selects the PQ ciphersuite was **not** added.
  It cannot be added to this workspace today (see §2): OpenMLS 0.9.2 and
  0.10.0-rc.x cannot coexist in one dependency graph, and 0.10.0-rc.x requires
  a toolchain the workspace does not pin.
- The only PQ-capable artefact is a throwaway harness outside the repository
  (`$TMPDIR/mls-pq-probe`), so no provisional code point enters `Cargo.lock`
  or the supply-chain inventory.

## 2. Blockers (exact, verified)

### 2.1 MSRV 1.94.0 versus the pinned 1.91.0

`openmls 0.10.0-rc.1` and `0.10.0-rc.2` declare `rust-version = "1.94.0"`, as
do `openmls_traits 0.7.0-rc.x`, `openmls_rust_crypto 0.7.0-rc.x`,
`openmls_basic_credential 0.7.0-rc.x`, and
`openmls_serialization_helpers 0.1.1-rc.x`. The workspace pins
`rust-toolchain.toml` = 1.91.0 and `rust-version = "1.91"`. Cargo refuses the
build:

```text
error: rustc 1.91.0 is not supported by the following packages:
  openmls@0.10.0-rc.1 requires rustc 1.94.0
  openmls_basic_credential@0.7.0-rc.1 requires rustc 1.94.0
  openmls_memory_storage@0.7.0-rc.1 requires rustc 1.94.0
  openmls_rust_crypto@0.7.0-rc.1 requires rustc 1.94.0
  openmls_serialization_helpers@0.1.1-rc.2 requires rustc 1.94.0
  openmls_traits@0.7.0-rc.1 requires rustc 1.94.0
Either upgrade rustc or select compatible dependency versions with
`cargo update <name>@<current-ver> --precise <compatible-ver>`
```

No 0.9.x release up to 0.9.2 requires more than 1.91.0, so this is a new floor
introduced by the 0.10 line. Bumping the workspace toolchain is a release
decision and was deliberately **not** taken here.

Note for the retry: the MSRV is a *declared* gate, not a language-feature
requirement. With `--ignore-rust-version` the 0.10.0-rc.1 crate graph compiles
on 1.91.0, and on `rustc 1.100.1` `syna-core` compiles and passes its whole
MLS suite with **no source changes** (§4.4). The retry is therefore a
toolchain-policy change plus the two resolution problems below, not a port.

### 2.2 OpenMLS 0.9.2 and 0.10.0-rc.x cannot coexist

A feature-flagged dual-provider build (keep 0.9.2 for the shipped path, add
0.10 behind `mls-pq`) is not possible in one lockfile. Renaming the 0.10
dependency does not help: Cargo allows two versions of a crate only when they
are semver-incompatible, and `openmls_serialization_helpers` `0.1.0` and
`0.1.1-rc.2` are both `0.1.x`:

```text
error: failed to select a version for `openmls_serialization_helpers`.
    ... required by package `openmls v0.10.0-rc.1`
   versions that meet the requirements `^0.1.1-rc.1` are: 0.1.1-rc.2, 0.1.1-rc.1
  previously selected package `openmls_serialization_helpers v0.1.0`
    ... which satisfies dependency `openmls_serialization_helpers = "^0.1.0"` of package `openmls v0.9.2`
```

`^0.1.0` excludes pre-releases, so 0.9.2 is pinned to `0.1.0` and 0.10.0-rc.x
to `0.1.1-rc.x`. The migration is therefore all-or-nothing per workspace, or
the spike lives in a detached workspace.

### 2.3 Workspace resolution: `links = "sqlite3"` conflict

Even with the MSRV gate removed, the full workspace does not resolve. OpenMLS
declares its optional `openmls_sqlite_storage 0.4.0-rc.2` dependency, which
requires `rusqlite ^0.41` (`libsqlite3-sys 0.39`), while `syna-server` pins
`rusqlite 0.43` (`libsqlite3-sys 0.40`). Both link the native library
`sqlite3`, so Cargo rejects the graph:

```text
package `libsqlite3-sys` links to the native library `sqlite3`, but it conflicts
with a previous package which links to `sqlite3` as well:
package `libsqlite3-sys v0.40.0` ... which satisfies dependency `rusqlite = "^0.43"` of package `syna-server`
```

Resolver-level fixes (a local `[patch]` of `openmls_sqlite_storage`, or moving
`syna-server` to `rusqlite 0.41`) are supply-chain decisions, not a spike.

## 3. Tested versions

| Component | Tested | Notes |
| --- | --- | --- |
| `openmls` | 0.10.0-rc.1, 0.10.0-rc.2 | no 0.10.0 final on the registry; 0.9.2 is the latest 0.9 |
| `openmls_traits` / `openmls_rust_crypto` / `openmls_basic_credential` | 0.7.0-rc.1 / 0.7.0-rc.2 | |
| `hpke-rs` (transitive) | 0.8.1 / 0.8.2 | the `DeriveKeyPair` change in §5.1 |
| Toolchain | 1.91.0 (pinned), 1.100.1 (stable) | 1.94.0 is the declared MSRV |
| Feature | `draft-ietf-mls-pq-ciphersuites` | gate for every PQ ciphersuite |
| Ciphersuite | `MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519` = **0x004F** | KEM is `XWingKemDraft6` |

**Correction to the checklist:** the PQ-06 text said draft-08 code point
`0x0010`. That code point is not in OpenMLS. The X-Wing hybrid suite the
checklist names is `0x004F`, documented upstream as "TBD1 (provisional code
point)", with `0x004E` as its AES-256/SHA-384 sibling. Any earlier note that
names `0x0010` is wrong.

## 4. Spike results

Harness: a detached crate mirroring `MlsClient`'s shapes (BasicCredential over
the 16-byte Syna ID, Ed25519 signer from `SignatureKeyPair::from_raw`, ratchet
tree in the Welcome, one owner adds `N-1` members in one commit, every new
member joins from the same Welcome). Release profile, macOS aarch64 dev host,
one run per size (a single run, not a distribution). Sizes are
TLS-serialized bytes on the wire.

### 4.1 Commit and Welcome size and latency

| Members | Suite | Commit B | Welcome B | Commit ms | Welcome+join ms | App msg B |
| --- | --- | --- | --- | --- | --- | --- |
| 2 | 0x0001 | 699 | 803 | 0.71 | 0.34 | 150 |
| 2 | 0x004F | 5,440 | 5,447 | 0.34 | 0.27 | 150 |
| 10 | 0x0001 | 3,098 | 3,687 | 0.76 | 3.21 | 150 |
| 10 | 0x004F | 30,357 | 30,086 | 1.38 | 5.17 | 150 |
| 100 | 0x0001 | 29,034 | 34,049 | 6.15 | 273.87 | 150 |
| 100 | 0x004F | 273,144 | 268,657 | 18.28 | 387.75 | 150 |

- Handshake cost grows **7.9×–9.8×**, and the growth is per leaf: the leaf
  encryption key is an ML-KEM-768 + X25519 hybrid public key, so both the
  ratchet tree and every Add proposal carry it.
- Application messages are **unchanged** (150 B both suites). The suite adds no
  per-message overhead for Syna's payload sizes; all growth is in the
  handshake, the Welcome, and stored state.
- A 100-member Welcome of 268 KB must be delivered as one blob through the
  relay's existing per-message limits; PQ-09's size budget needs a new bound.
- Debug-profile `fifty_member_group_churn_and_snapshots_stay_usable`:
  8.09 s classical versus 30.88 s PQ (≈3.8×).

### 4.2 Persistence / restart

The provider storage map was snapshotted exactly as `MlsClient::export_state`
does (canonical CBOR over the `MemoryStorage` key/value map, version 2),
restored into a fresh provider, and the group reloaded:

```text
persistence suite=0x0001 entries=12 bytes=9605  epoch_before=1 epoch_after=1 members=2
persistence suite=0x004f entries=12 bytes=38880 epoch_before=1 epoch_after=1 members=2
```

Both suites round-trip with the epoch and roster intact. Stored state for a
100-member group grows from 110,200 B to 600,170 B (≈5.4×), because every
member's hybrid KEM private key is in provider storage. `MLS_STATE_VERSION`
stays 2: the ciphersuite lives in the MLS group context, not in Syna's CBOR
wrapper, so no new snapshot version is needed and no migration code is required
for the wrapper itself.

### 4.3 Cross-suite rejection

| Attack | Result |
| --- | --- |
| Classical group, PQ KeyPackage in `add_members` | rejected: "The add proposal's ciphersuite or protocol version do not match the ones in the group context." |
| PQ group, classical KeyPackage in `add_members` | rejected: same error |
| Classical group processes a PQ commit | rejected: "An error occurred during AEAD decryption." |
| Default build (feature off) decodes a PQ Welcome or KeyPackage | rejected: `UnknownValue(79)` / `DecodingError("79 is not a valid ciphersuite value")` |
| PQ build loads a classical-suite group snapshot | accepted; the group keeps suite `0x0001` from its group context |

The last row is the important compatibility property and the reason the gate
must be a capability bit, not a state version: a PQ-capable build can still
read and operate classical groups, so a mixed fleet degrades per group rather
than per client. It also means an in-place suite change is impossible — MLS
fixes a group's ciphersuite for its lifetime, so migrating an existing group
means a new group and a `ReInit`-style move, not an update.

### 4.4 API compatibility

`syna-core`'s MLS module needed **no source change** for 0.10.0-rc.2. With the
four OpenMLS crates moved to `0.7.0-rc.2`/`0.10.0-rc.2` and the
`draft-ietf-mls-pq-ciphersuites` feature enabled, on `rustc 1.100.1`:

- `cargo check -p syna-core --lib` passes;
- `cargo test -p syna-core --test mls --test mls_load` passes all 23 tests
  (2/50-member groups, policy enforcement, tampered Welcome rejection,
  snapshot round-trip) with the shipped constant;
- the same 23 tests pass with `CIPHERSUITE` flipped to `0x004F`, i.e. Syna's
  whole group engine works on the PQ suite unchanged.

This is the one genuinely encouraging result: the blocker is the toolchain and
packaging policy, not Syna's MLS code.

## 5. Risks

| Risk | Why it matters | Mitigation / status |
| --- | --- | --- |
| Provisional code point | `0x004F` is "TBD1" in `draft-ietf-mls-pq-ciphersuites`. A renumbering strands every pilot group. | Never ship it to users; treat pilot state as disposable. Gate on the RFC/final assignment. |
| PQ `DeriveKeyPair` changed in this very line | [openmls#2282](https://github.com/openmls/openmls/issues/2282) (open, 2026-10-15): hpke-rs 0.8 changed `DeriveKeyPair` for ML-KEM and X-Wing from unlabeled `SHAKE256(ikm, Nsk)` to `SHAKE256.LabeledDerive(...)`, so 0.9.x and main derive different PQ key pairs. Upstream reports `PublicKeyMismatch` / `PathMismatch` when a Welcome or self-update crosses builds, and asks for shipped code points to keep the old rule. | Syna has never shipped a PQ group, so nothing is stranded today. But a pilot started now can be stranded by the *fix*: state produced by 0.10.0-rc.x may not be readable by the release that resolves #2282. Do not persist pilot group state. Related: [#2265](https://github.com/openmls/openmls/pull/2265), [#2274](https://github.com/openmls/openmls/pull/2274). |
| X-Wing is `draft-06` | `HpkeKemType::XWingKemDraft6` (`0x647a`). Later X-Wing drafts changed the combiner, so a peer on another draft cannot interop even at the same MLS code point. | Pin the draft version in any interop matrix; expect a wire break. |
| MSRV 1.94 | Toolchain bump is a release decision (CI pin, Android NDK image, `rust-toolchain.toml`, `BASE-01` inventory, reproducibility). | Not taken. See §6. |
| Dependency-graph collisions | §2.2 and §2.3. | Detached spike only. |
| Size/DoS | 268 KB Welcome and 273 KB commit at 100 members; 600 KB stored state. | PQ-09 must set new bounds and padding buckets before this ships. |
| No second implementation | Only OpenMLS was exercised; no interop peer. | Required before `verified` (see `docs/security/interop-matrix.md`). |
| No downgrade test yet | A peer that claims `mls-pq` must not silently fall back to `0x0001`. | Capability bit 4 exists and is advertised as `no`; the test is part of the retry, not done. |
| Provisional ciphertext at rest | PQ state is larger and contains hybrid KEM secrets; the snapshot is still plaintext-until-encrypted. | Unchanged from today: callers must encrypt snapshots at rest. |

## 6. Conditions to retry

All of these, in order:

1. `openmls 0.10.0` (or later) is published with a **final** code point for the
   ML-KEM-768 + X25519 suite, and openmls#2282 is resolved (the derivation rule
   for whatever code point ships is fixed).
2. A release decision raises the workspace MSRV to `>= 1.94` (or OpenMLS lowers
   it): `rust-toolchain.toml`, `Cargo.toml` `rust-version`, the CI pin,
   `scripts/security-inventory.py` expectations, and reproducibility all move
   together. Until then nothing can depend on 0.10.
3. The `sqlite3` links conflict is resolved — either upstream
   `openmls_sqlite_storage` moves to `rusqlite 0.43`, or `syna-server`'s
   `rusqlite` is reconciled by a reviewed change. A `[patch]` of the storage
   crate is the last resort and needs a supply-chain review.
4. The dependency bump is a single atomic change (0.9.2 → 0.10.x for all four
   OpenMLS crates), because §2.2 makes coexistence impossible. Keep the
   ciphersuite constant at `0x0001` in that change; the PQ suite is a separate,
   later step behind `mls-pq`.
5. Then, and only then: add the `mls-pq` feature, gate it on capability bit 4
   (`mls-pq`), and land the acceptance tests — 2/10/100-member commit/Welcome
   size and latency as asserted bounds, restart/persistence across a suite
   boundary, cross-suite rejection, the downgrade test, and interop with a
   second implementation.

## 7. Reproduce

The harness is deliberately not committed (it would put a provisional code
point in the dependency graph). To re-run:

```sh
# 1. Detached probe crate, outside the workspace.
mkdir -p "$TMPDIR/mls-pq-probe/src" && cd "$TMPDIR/mls-pq-probe"
cat > Cargo.toml <<'EOF'
[package]
name = "mls-pq-probe"
version = "0.0.0"
edition = "2021"

[features]
default = []
pq = ["openmls/draft-ietf-mls-pq-ciphersuites",
      "openmls_rust_crypto/draft-ietf-mls-pq-ciphersuites"]

[dependencies]
openmls = "=0.10.0-rc.1"
openmls_traits = "=0.7.0-rc.1"
openmls_rust_crypto = "=0.7.0-rc.1"
openmls_basic_credential = "=0.7.0-rc.1"
EOF
# (probe source: group create/add/join, snapshot round-trip, cross-suite negatives)

# 2. The MSRV blocker.
RUSTUP_TOOLCHAIN=1.91.0 cargo build            # fails: requires rustc 1.94.0
RUSTUP_TOOLCHAIN=1.91.0 cargo build --ignore-rust-version --features pq  # compiles

# 3. Syna's own engine against 0.10, in a scratch copy of the workspace.
#    Bump the four OpenMLS crates, then:
RUSTUP_TOOLCHAIN=stable cargo test -p syna-core --test mls --test mls_load
```

## 8. What this page does not claim

- It does not make Syna's group messages post-quantum. The shipped MLS suite is
  still `0x0001`, and PQXDH protects 1:1 establishment only.
- It does not ship an experimental code point, and no `mls-pq` capability is
  advertised (`docs/security/capabilities.md`, bit 4 remains `no`).
- It is not an audit. The measurements come from one development host, one
  implementation, and one run per size.

See also: [capabilities](capabilities.md),
[controls](controls.toml), [MLS design](../mls.md),
[security upgrade checklist](../security-upgrade-checklist.md) PQ-06.
