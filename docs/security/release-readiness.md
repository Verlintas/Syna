# Security release readiness

Generated from `docs/security/controls.toml` on 2026-12-14. Do not edit by
hand; run `python3 scripts/security-program.py --write-readiness`.

This page answers one question: **what blocks a security claim today, and
what command proves the rest?** It is internal evidence, not an audit.

## Gate readiness

| Gate | Ready | Done | Open |
| --- | --- | --- | --- |
| G0 — Baseline, claims, and documentation truth | yes | 8/8 | 0 |
| G1 — Supply chain and release integrity | no | 11/13 | 2 |
| G2 — Data protection at rest: backup, keys, restore | yes | 7/7 | 0 |
| G3 — Transport and server identity | yes | 12/12 | 0 |
| G4 — Android endpoint hardening | yes | 11/11 | 0 |
| G5 — Metadata and traffic-analysis privacy | no | 6/13 | 7 |
| G6 — Protocol and key lifecycle | no | 12/22 | 10 |
| G7 — Assurance, testing, and operations | no | 18/21 | 3 |

## Blockers

| ID | Phase | Status | Title | Why it is open |
| --- | --- | --- | --- | --- |
| MET-03 | P1 | implemented | Remove sender linkage from relay indexes | Remaining for verified: a v1 1:1 envelope body still carries the sender-bearing plaintext header. MET-13 now stores negotiated v2 envelopes opaquely, but v1 remains the default wire layout, so a full dump can still map a v1 envelope row to its sender. |
| MET-05 | P1 | implemented | Padding and batching parity for 1:1 and MLS | Remaining for verified: an on-device battery delta (<2%/day) and a real-device latency measurement. Lift is size-only: no cover traffic, so message count, sender/recipient set, ciphertext bucket, and coarse timing remain observable. |
| MET-08 | P1 | implemented | Group/profile metadata minimization | Remaining for verified: the unencrypted signed GroupMembership still needs a plaintext groups.name/avatar_id mirror because GET /v1/groups and invite redemption return the current name to wire-compatible clients; the mirror has no index, is never logged, an... |
| PRO-03 | P1 | in-progress | Key deletion and zeroization | Remaining: a crash-dump/backtrace audit of the Android client and a process-kill recovery test harness, so the control stays in-progress. |
| PRO-07 | P1 | implemented | RNG and all-zero checks | Remaining for verified: no hardware or OS attestation for a CSPRNG that silently returns zeros without an error, so detection is limited to getrandom errors and the test-only hook. |
| SUP-05 | P1 | implemented | Release key protection | Requires an HSM/offline token and split custody; the plan and checker exist, the hardware does not. |
| SUP-06 | P1 | implemented | Platform signing | Requires an Apple Developer ID and a Windows code-signing certificate; unsigned status is documented. |
| TST-03 | P1 | implemented | Interop matrix | Requires running old v0.1.0/v0.1.1 binaries against the current tree; emulator-only today. |
| TST-08 | P1 | implemented | Device matrix | Requires real TEE and StrongBox devices, and real legacy-install migration. |
| TST-11 | P1 | implemented | TEE failure-class matrix | Requires real StrongBox/TEE hardware and forced key invalidation on a device. |
| MET-07 | P2 | in-progress | Sealed sender (opt-in, contacts-only) | Remaining: implement the opt-in contacts-only design after MET-03/MET-13, abuse controls, and a default-off toggle exist. |
| MET-09 | P2 | planned | Group membership hiding (research) | Research: hiding the group roster needs blind-signature credentials or per-member fan-out. |
| MET-13 | P2 | implemented | Recipient-encrypted envelope headers | Remaining for verified: multi-device per-device wrapping is unimplemented, and the MET-05/MET-12 size table has not been captured on a real device and relay. Header wrapping also has no forward secrecy because it uses the long-term identity DH key; that is... |
| PQ-02 | P2 | implemented | PQXDH 1:1 handshake (X25519 + ML-KEM-768) | Remaining before verified: FFI/Android wiring, a real-device size/performance budget (PQ-09), and a PQ ratchet (PQ-07). PQXDH alone is not PQ forward secrecy. |
| PQ-03 | P2 | implemented | PQ prekeys and server ordering | Remaining before verified: an end-to-end v2 upload/fetch from the Android/FFI client against a deployed relay and a live rollback drill on real data; the automated suite covers the storage, claim, expiry, quota, deletion, serving, and downgrade invariants. |
| PQ-04 | P2 | implemented | PQ identity and signatures (Ed25519 + ML-DSA-65) | Remaining before verified: a device-level QR/setup-link fetch test (scan a v2 identity on a real device and fetch/verify the dual-signed document), and wiring the Android client to create and publish v2 identity documents and v2 prekey bundles (today it ver... |
| PQ-06 | P2 | planned | MLS PQ ciphersuite pilot | MLS PQ ciphersuites are still a draft with provisional code points; the 2026-12-14 spike is blocked on OpenMLS 0.10's MSRV 1.94.0 and on 0.9.2/0.10 coexistence (docs/security/mls-pq-pilot.md). |
| PQ-09 | P2 | implemented | Performance and size budget | Remaining: on-device battery and low-end-device latency measurement for the PQ handshake. |
| PRO-06 | P2 | implemented | Key transparency / identity continuity | Remaining for verified: Android contact storage and blocking warning UI wiring, and an end-to-end profile/prekey fetch-and-update test on a device. |
| PRO-08 | P2 | implemented | Constant-time and secret handling | Remaining: no memory locking (mlock/madvise) or allocator hygiene, so swapped/coredumped pages are outside this control; the constant-time argument rests on RustCrypto/dalek primitives and on the public-input all-zero shared-secret rejection, not on a forma... |
| MET-10 | P3 | planned | IP unlinkability (research) | Research: IP unlinkability needs an OHTTP gateway or Tor; opt-in only. |
| PQ-07 | P3 | implemented | PQ ratchet / post-compromise security | A true KEM ratchet (SPQR-style) is future protocol work; rekeying only bounds the window. |

## Verify the closed controls

Every `verified` control names a command in `controls.toml`. The whole
programme check is:

```sh
python3 scripts/security-program.py --check
python3 scripts/security-program.py --check-status
python3 scripts/security-program.py --check-readiness
```

Release gate (refuses a claim while a gate is open):

```sh
scripts/check-security-release-gate.sh G0 G2 G3 G4
```

Product checks:

```sh
PATH="$HOME/.cargo/bin:$PATH" cargo test --locked --workspace
cd android && ./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./scripts/restore-drill.sh
./scripts/legacy-interop.sh
./scripts/check-decoder-robustness.sh
./scripts/check-systemd-hardening.sh
./scripts/check-provenance.sh
./scripts/check-release-key-custody.sh
```

## What still requires a human or hardware

- **SUP-05**: Requires an HSM/offline token and split custody; the plan and checker exist, the hardware does not.
- **SUP-06**: Requires an Apple Developer ID and a Windows code-signing certificate; unsigned status is documented.
- **TST-08**: Requires real TEE and StrongBox devices, and real legacy-install migration.
- **TST-11**: Requires real StrongBox/TEE hardware and forced key invalidation on a device.
- **TST-03**: Requires running old v0.1.0/v0.1.1 binaries against the current tree; emulator-only today.
- **PQ-07**: A true KEM ratchet (SPQR-style) is future protocol work; rekeying only bounds the window.
- **PQ-06**: MLS PQ ciphersuites are still a draft with provisional code points; the 2026-12-14 spike is blocked on OpenMLS 0.10's MSRV 1.94.0 and on 0.9.2/0.10 coexistence (docs/security/mls-pq-pilot.md).
- **MET-09**: Research: hiding the group roster needs blind-signature credentials or per-member fan-out.
- **MET-10**: Research: IP unlinkability needs an OHTTP gateway or Tor; opt-in only.

## What this page does not claim

- It is not an external audit and does not make a security guarantee.
- A `verified` control means the named evidence exists and the named test
  passes; it does not mean the design is optimal.
- `implemented` controls are deliberately not counted as done.
