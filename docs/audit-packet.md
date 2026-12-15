# Syna external audit preparation packet

**Status: unaudited.** This packet prepares an independent review of the planned
**v1 Community** release. It is not an audit report and does not claim that any
external review, paid audit, or Apple notarization has happened.

- **Product scope:** Syna v1 Community: a self-hosted, single-device, Android +
  Rust end-to-end encrypted messenger.
- **Audit status:** no paid external security audit has been performed. The
  project has internal review reports and tests only; see
  [previous reviews](#8-previous-internal-reviews-and-remediation-status).
- **Release integrity:** Android artifacts are self-signed/unsigned as described
  in [docs/release.md](release.md); macOS Server GUI packages are unsigned and
  **not notarized by Apple**. The free publishing path is
  [the community release checklist](community-release.md). The Rust relay
  builds byte-for-byte reproducibly today
  ([`scripts/verify-reproducible-relay.sh`](../scripts/verify-reproducible-relay.sh),
  verified 2026-12-11); APKs and desktop installers are not yet bit-for-bit
  reproducible. Each release ships a deterministic CycloneDX SBOM,
  `build-info.json`, checksums, a Sigstore signature, and SLSA build provenance;
  see [release.md §11](release.md#11-sbom-provenance-and-reproducible-builds).
- **Packet date:** 2026-12-11. Freeze and record the exact tree before a review:
  run `git rev-parse HEAD`, `git status --porcelain`, `git describe --tags
  --always`, record `sha256sum Cargo.lock`, and archive the tree or record a
  tree hash in the audit engagement.

This packet is written for an external auditor or a skilled reviewer who knows
Rust, Kotlin/Android, TLS, and messaging protocols but has not read Syna. It
points to the authoritative documents, the code an auditor should start with,
the checks that can be reproduced locally, and the limitations that must not be
mistaken for solved properties.

## 1. How to use this packet

1. Read the [threat model](threat-model.md), then this packet's scope and known
   limitations. Agree on assets, adversaries, and non-goals before reading code.
2. Freeze the tree and build it using [section 6](#6-build-and-test). Record
   toolchain, dependency, and artifact hashes.
3. Run [`scripts/security-review.sh`](../scripts/security-review.sh) for the
   reproducible local baseline, then reproduce the control programme itself with
   [section 6.6](#66-reproduce-the-programme). Treat a green run as a starting
   point, not as audit evidence.
4. Review the [suggested targets](#10-suggested-review-targets) and the
   [previous remediation record](#8-previous-internal-reviews-and-remediation-status).
5. Report findings in the [deliverable format](#11-deliverable-format), using
   synthetic data on your own test instance. Follow
   [SECURITY.md](../SECURITY.md) for disclosure.

## 2. System overview

```text
Android client (Kotlin / Compose)
  UI and data layer
    └── UniFFI ──> Rust core: identity, X3DH-style 1:1, ratchet, MLS,
                   envelopes, message bodies, blob crypto, safety numbers
    ├── Android Keystore: wrapping keys / message-hash key
    ├── encrypted SQLite state and encrypted attachment files
    └── HTTPS REST + WSS events, pinned server identity
                         │
                         ▼
              syna-server (Rust, SQLite WAL)
                ├── opaque envelopes and MLS group log
                ├── blobs, avatars, TLS identity
                ├── invites, bans, audit log, backups
                └── optional UnifiedPush wake delivery
                         ▲
                         │ local-only supervision
              Server GUI (Compose Desktop)

Optional: UnifiedPush distributor ── wake ──> Android app
```

The relay is an **untrusted transport** for confidentiality and integrity. It
sees ciphertext plus the documented metadata, and is trusted only for
availability, conditionally. The Server GUI supervises the local relay; it does
not hold owner credentials, open the database, or handle message plaintext.
UnifiedPush is optional: a user-installed distributor receives an opaque wake
signal, not message content.

### 2.1 Components

| Component | Location | Role | Security notes |
|---|---|---|---|
| Android client | [`android/`](../android/) | Compose UI, networking, local state, notifications, push registration | UI makes no cryptographic/authorization decisions; core enforces them. Local state and attachments are encrypted; message-index metadata is partly plaintext. |
| Rust core | [`core/src/`](../core/src/) | Identity, prekeys, 1:1 session/ratchet, MLS, envelopes, message bodies, blob crypto, safety numbers | `#![forbid(unsafe_code)]`; cryptographic primitives come from Rust crates; protocol decoders are strict. |
| UniFFI bridge | [`ffi/src/lib.rs`](../ffi/src/lib.rs) | Kotlin-to-Rust API | Must not expose raw private keys to Kotlin; review boundary conversions and error behavior. |
| Relay | [`server/src/`](../server/src/) | Axum HTTP/WebSocket relay, SQLite WAL, blobs, avatars, invites, bans, admin API, backup | Holds ciphertext and metadata; admin API must never decrypt or expose client keys. Structured logs use per-boot labels, the owner audit log is hash-chained and bounded, and `/v1/ops/metrics` is aggregate-only (`failed_admissions_per_min` and peers; inert unless `SYNA_OPS_METRICS=1`). |
| Server GUI | [`server-gui/`](../server-gui/) | Compose Desktop supervisor, setup wizard, logs, local backup/restore, DMG/MSI/DEB packaging | Local admin token, loopback supervision, no owner credentials or message content. Packages are unsigned. |
| UnifiedPush path | [`android/.../UnifiedPushRegistration.kt`](../android/app/src/main/java/com/syna/app/UnifiedPushRegistration.kt), [`server/src/api.rs`](../server/src/api.rs) | Optional wake delivery through a user-installed distributor | Distributor sees endpoint, timing, and wake frequency; wake body is a fixed opaque constant and the request carries only `content-type`/`ttl`. `DELETE /v1/push` is the relay-side disable switch; the endpoint is never returned by an API. No encrypted Web Push payload support in v1. |
| Build/release | [`.github/workflows/`](../.github/workflows/), [`android/app/build.gradle.kts`](../android/app/build.gradle.kts), [`docs/release.md`](release.md) | CI, signing, checksums, SBOM notes | Build/release is inside the integrity trusted base and outside the E2EE claim. |

### 2.2 Trust boundaries

The authoritative boundary descriptions are in
[threat-model.md §2](threat-model.md#2-system-and-trust-boundaries) and
[transport.md](transport.md).

| ID | Boundary | What is trusted | What is not |
|---|---|---|---|
| B1 | UI ↔ core | The Rust core enforces crypto and authorization; the UI passes intent and displays verified state | Compromised UI/OS can read what is displayed; UI code is not an authorization boundary |
| B2 | Core ↔ OS/device | Android Keystore, file-based encryption, lock screen, unrooted OS | Rooted/unlocked devices, malware, accessibility abuse, screenshots, notification readers |
| B3 | Client ↔ relay | TLS 1.3, pinned server identity, signed server hello, E2EE | Relay confidentiality/integrity for message plaintext; server honesty for metadata and availability |
| B4 | Server ↔ admin/disk | Administrator operates the host; local admin token is owner-equivalent for host operations | Admins must not read content; host root can read ciphertext, metadata, backups, and tamper with app-level audit logs |
| B5 | Build/release ↔ user | Locked toolchain, pinned dependencies, signing key, distribution channel | A compromised dependency, CI, signing key, or release channel defeats the design |
| B6 | App ↔ push distributor | App treats a push as a content-free wake; relay sends an opaque body | External distributor sees endpoint and timing; it is not trusted with message content, and v1 does not use encrypted push payloads |

### 2.3 Main flows to trace

- **Onboarding/setup:** setup/invite link → TLS fingerprint pin → `GET /v1/server`
  identity proof → signed admission transcript → owner/member registration.
- **Authentication:** server nonce + client nonce + certificate-fingerprint
  binding → signed transcript → 24-hour bearer token stored as a SHA-256 digest.
- **1:1 message:** identity/prekey fetch → X3DH-style handshake → ratchet
  encryption → envelope queue → recipient fetch/ack/decrypt.
- **Group message:** signed membership state/event chain → MLS KeyPackage/welcome
  and commits → group message log → client verification and MLS decrypt.
- **Attachment:** reserve blob → chunk encryption/upload → complete/grant →
  recipient download/range → verify/decrypt to a short-lived cache.
- **Admin/backup:** local admin token or signed remote admin request → server
  audit log; backup seals the tree (Argon2id + AES-256-GCM) with the server
  identity and TLS key inside, or writes a plaintext tree only on an explicit,
  warned opt-out.
- **Push:** authenticated endpoint registration → relay validates URL → wake POST
  through distributor → app fetches over its normal authenticated channel.

## 3. Scope

### 3.1 In scope for this packet

| Area | Code / documents | Review questions |
|---|---|---|
| Android client | [`android/app/src/main/java/com/syna/app/`](../android/app/src/main/java/com/syna/app/) | UI/core boundary, Keystore use, encrypted SQLite, attachment cache, notifications, TLS pinning, onboarding, push registration |
| Rust core and FFI | [`core/src/`](../core/src/), [`core/tests/`](../core/tests/), [`ffi/src/lib.rs`](../ffi/src/lib.rs) | Canonical decoding, key lifecycle, X3DH/ratchet, MLS, group state, message bodies, blob crypto, safety numbers |
| Relay | [`server/src/`](../server/src/), [`server/tests/`](../server/tests/) | Authentication/authorization, envelope/mailbox isolation, groups, invites, blobs, avatars, push SSRF, admin API, backup, audit log |
| Server GUI | [`server-gui/src/`](../server-gui/src/) | Local token handling, process supervision, backup/restore path safety, packaged relay lookup, unsigned artifacts |
| Protocol and claims | [`docs/protocol.md`](protocol.md), [`docs/transport.md`](transport.md), [`docs/server.md`](server.md), [`docs/threat-model.md`](threat-model.md), [`README.md`](../README.md), [`SECURITY.md`](../SECURITY.md) | Whether documented guarantees match the shipped behavior; metadata and non-goal claims |
| Build/release | [`docs/release.md`](release.md), [`docs/community-release.md`](community-release.md), [`.github/workflows/`](../.github/workflows/) | Signing, checksums, dependency inventory, artifact verification, reproducible-build limits |
| Local review tooling | [`scripts/security-review.sh`](../scripts/security-review.sh) | Reproducibility and completeness of the automated baseline; it is not audit evidence by itself |

### 3.2 Out of scope for v1 Community claims

These are deliberate non-goals or post-v1 work. Their absence must not be
reported as a vulnerability unless the code or documentation claims otherwise.

- Federation, multi-device linking, device certificates, and simultaneous
  all-server event streams.
- Calls/video, channels/bots, large public groups, and a web client.
- Post-quantum cryptography, harvest-now-decrypt-later resistance, and key
  transparency.
- Anonymity, sealed sender, mixnet/traffic-analysis resistance, and metadata
  hiding from the relay or network.
- Account recovery, seed phrases, cloud backup, remote wipe, and identity-key
  rotation/revocation.
- Google/Firebase push; encrypted-payload UnifiedPush distributors in v1.
- Third-party UnifiedPush distributor implementations, Android OS/Keystore
  internals, the host OS, and the operator's network/TLS CA infrastructure.
- Paid external audit and Apple Developer ID signing/notarization. These are
  optional post-v1 work, not current guarantees.

## 4. Assets and security properties

| Asset | Required property | Where it lives | Notes |
|---|---|---|---|
| Message and attachment plaintext, file keys, session keys | Confidentiality, integrity, forward secrecy | Device memory and encrypted core/session state; ciphertext at relay | Relay must not obtain plaintext or file/session keys. Ratchet/MLS provide content protection; metadata remains visible. |
| Identity signing/DH keys, device credential | Authenticity, no impersonation, no accidental export | Android Keystore or encrypted state; private keys never exported | No recovery or rotation in v1. Loss is permanent; theft allows impersonation. |
| Group signed state and MLS epoch secrets | Integrity, authorization, epoch ordering, removal exclusion | Signed group events/state on device; MLS state on members; relay mirror | Clients verify signatures, epochs, previous hashes, and MLS sender. Relay must not invent membership. Removal is sender-enforced, not cryptographic revocation of past content. |
| Local state and attachments | At-rest confidentiality/integrity; safe cleanup | Encrypted SQLite `state.db`, encrypted `.enc` attachments, short-lived plaintext cache | Message index stores some metadata in clear (peer/group, timestamp, direction, kind, expiry). Root or a copied database can recover the social graph and timing. |
| Relay metadata | Bounded exposure, no plaintext leakage | SQLite tables, logs, audit log, blobs/avatars | Includes routing, membership, display/group/server names, avatars, blob IDs, timing, sizes, IPs. Metadata is **not** hidden. Logs must not contain plaintext, tokens, or secrets. |
| Server identity, admin keys/tokens, setup/invite codes | Server authenticity, least privilege, revocation | Server data directory; token digests in SQLite; invite code hashes | Admin API is separate from client auth. Setup/invite tokens are hashed, time-limited, and rate-limited. |
| Server backups | Confidentiality of server keys and metadata; recoverability | Sealed archive chosen by the operator, passphrase in a separate file | Contains database, blobs, avatars, TLS private key, and server identity seed, sealed with Argon2id + AES-256-GCM and a separately authenticated manifest (BKP-01/BKP-02). A warned plaintext opt-out still exists and must not be used off-host. |
| Release artifacts and signing keys | Integrity, authenticity, update ordering | APK/AAB, DMG/MSI/DEB, checksums, signing key outside the repo | No in-app updater. Android release signing is separate from debug; macOS packages are unsigned/not notarized. Build/release compromise defeats the design. |

The corresponding invariants (I1–I11) and residual risks are in
[threat-model.md §5–§7](threat-model.md#5-assumptions). Do not restate an
invariant as an audit result without testing the implementation.

## 5. Threat model summary

The full model is [docs/threat-model.md](threat-model.md); it is subordinate to
[the M0 decision record](00-decisions.md). In brief:

| ID | Adversary | In scope? | Primary goal |
|---|---|---|---|
| A1 | Passive network observer | Partial | Traffic analysis of TLS records, IPs, timing, sizes |
| A2 | Active network attacker | Yes | Impersonation, downgrade, blocking, replay, DoS |
| A3 | Malicious relay operator | Yes | Content, impersonation, graph, equivocation, DoS; content/identity integrity must hold |
| A4 | Malicious group member | Yes | Leak content, forge events, replay, escalate roles |
| A5 | Stolen/lost device | Yes | History, identity, group access; locked resists extraction, unlocked/rooted does not |
| A6 | Compromised OS/root | Yes | Read plaintext/Keystore use, hook UI, bypass pinning; outside E2EE |
| A7 | Metadata observer | Yes | Social graph, membership, activity, location |
| A8 | Supply chain | Yes | Backdoored dependency/toolchain/CI/signing key/release channel |
| A9 | Spam/abuse/Sybil | Yes | Resource exhaustion, harassment, illegal content; rate limits/bans only |
| A10 | Coercer/legal authority | Yes | Unlock, admin cooperation, disclosure, screenshots; no duress resistance |

Key assumptions: Ed25519/X25519/HKDF-SHA256/SHA-256/AES-256-GCM are secure with
fresh randomness and domain separation; TLS 1.3 is correct; the device is locked
and unrooted; the host is not compromised beyond a malicious operator; users
compare safety numbers out of band for high assurance; v1 is single-device.
Security invariants include I1 confidentiality, I2 integrity/authenticity, I3
identity binding, I4 forward secrecy, I5 post-compromise recovery, I6 group
integrity, I7 at rest, I8 administration, I9 fail closed, I10 no recovery, and
I11 retry safety.

Residual risks explicitly accepted in the model include metadata exposure,
endpoint compromise, clipboard/screenshot/notification leakage, disappearing
messages being client-enforced, no deniability, no anonymity, no post-quantum
protection, no recovery, and no protection from a modified client or a
compromised release channel.

## 6. Build and test

### 6.1 Prerequisites

| Tool | Version / requirement | Source |
|---|---|---|
| Rust | Stable via [`rust-toolchain.toml`](../rust-toolchain.toml); workspace `rust-version = "1.91"` | [`Cargo.toml`](../Cargo.toml) |
| JDK | 17 | [docs/release.md §1](release.md#1-prerequisites) |
| Android SDK | platform 36, build-tools 36 | [docs/release.md §1](release.md#1-prerequisites) |
| Android NDK | 27.0.12077973, or `SYNA_NDK_PATH` | [docs/release.md §1](release.md#1-prerequisites) |
| Android Rust targets | `aarch64-linux-android`, `x86_64-linux-android` | [docs/release.md §1](release.md#1-prerequisites) |
| Gradle | wrapper only; no global Gradle | [`android/gradlew`](../android/gradlew), [`server-gui/gradlew`](../server-gui/gradlew) |
| macOS packaging | Xcode Command Line Tools / `hdiutil`, `jpackage` from JDK 17 | [docs/server-gui.md §6.1](server-gui.md#61-m1-implementation-note-native-packaging) |

Initial dependency resolution needs network access. After the Cargo and Gradle
caches are warmed, the local review script runs offline by default. Do not give
an auditor production message data, a production signing keystore, or live
server tokens.

### 6.2 Rust workspace

From the repository root:

```sh
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

For a frozen review, add `--locked` to `clippy` and `test` so Cargo cannot update
[`Cargo.lock`](../Cargo.lock). Do not rely on test counts recorded in this packet
or in `m1-status.md`; run the commands on the frozen tree and archive the
output. The security programme's per-control commands are in
[`docs/security/controls.toml`](security/controls.toml) and can be listed with
`python3 scripts/security-program.py`.

### 6.3 Android client

```sh
export ANDROID_HOME="$HOME/Library/Android/sdk"   # macOS example
export ANDROID_SDK_ROOT="$ANDROID_HOME"
rustup target add aarch64-linux-android x86_64-linux-android
./android/scripts/build-rust.sh

cd android
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The debug APK is under `android/app/build/outputs/apk/debug/`. The Rust Android
libraries are generated and are not committed; rebuild them after changes to
`core/` or `ffi/`. `assembleDebug` alone does not prove the native bridge works
on a device.

Optional release packaging (unsigned locally, or signed only if the operator
provides a release keystore outside the repository):

```sh
cd android
./gradlew :app:assembleRelease :app:bundleRelease :app:verifyReleaseConfig
```

Do not use a production signing key for an audit build. See
[docs/release.md §3 and §5](release.md#3-signing) for signing variables and
artifact checks; the free community signing/checksum path is
[`android/scripts/release-local.sh`](../android/scripts/release-local.sh) as
described in [community-release.md](community-release.md).

**Instrumentation caveat.** `./gradlew :app:connectedDebugAndroidTest` requires
a dedicated emulator or device. The Android Gradle Plugin may uninstall the app
after the run and clear its private state. The local review script deliberately
does **not** run this task. The checked-in instrumentation suite covers
close/reopen, a forced `save_in_progress` marker, and a real separate-process
SIGKILL after the first server batch but before the final snapshot/meta
transaction; it is not a power-loss or media-failure test.

### 6.4 Relay and server GUI

Run the relay tests as part of `cargo test --workspace`; for focused work:

```sh
cargo test -p syna-server
cargo build --release -p syna-server
./target/release/syna-server
```

The first start prints a one-time setup code. Review
[deployment and reachability](deployment.md) and
[self-hosting](self-hosting.md) before exposing a relay. Do not point an audit
build at other people's servers.

Server GUI tests do not need a display or native packaging tools:

```sh
cd server-gui
./gradlew test
```

Native macOS DMG packaging, after building the release relay:

```sh
cargo build --release --locked -p syna-server
cd server-gui
./gradlew packageReleaseDmg          # or packageReleaseDistributionForCurrentOS
./gradlew verifyReleaseArtifacts
```

Artifacts are under `server-gui/build/compose/binaries/main-release/`. The DMG is
unsigned and not notarized; Gatekeeper blocks a downloaded unsigned app until
the operator explicitly opens it. `verifyReleaseArtifacts` checks the Release
app image for the GUI, bundled relay, executable bit, runtime modules, and
absence of databases, TLS keys, GUI config, backups, and tokens. The debug
`packageDmg` task writes under `main/` and is development-only. See
[docs/server-gui.md §6.1](server-gui.md#61-m1-implementation-note-native-packaging)
and [`server-gui/README.md`](../server-gui/README.md).

### 6.5 Local automated baseline

```sh
bash -n scripts/security-review.sh
./scripts/security-review.sh
```

The script:

- runs `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets
  -- -D warnings`, and `cargo test --workspace` when Rust is available;
- runs Android `testDebugUnitTest`, `lintDebug`, and `assembleDebug` when the
  Gradle wrapper and an Android SDK are present;
- runs `server-gui` tests;
- runs `cargo audit --no-fetch` only when `cargo audit` is installed and a local
  advisory database exists, and `cargo deny check` only when `cargo-deny` is
  installed and a `deny.toml` exists; otherwise it skips them;
- writes a timestamped report and per-check logs under
  `build/security-review/<UTC timestamp>/`;
- exits non-zero at the end if any required check failed, while continuing past
  safe failures.

By default it sets `CARGO_NET_OFFLINE=true` and passes `--offline` to Gradle. Set
`SYNA_SECURITY_REVIEW_ALLOW_NETWORK=1` only when intentionally resolving
dependencies. The script does not start a relay, use a device/emulator, or
require secrets. A pass is not an audit result.

**Current baseline (2026-12-02).** A full run of the script passes the Rust
format/Clippy/test checks, server-GUI tests, Android JVM unit tests, and
`assembleDebug`, but `:app:lintDebug` reports one `ForegroundServiceType` error
at [`SynaDeliveryService.kt:917`](../android/app/src/main/java/com/syna/app/SynaDeliveryService.kt)
even though
[`AndroidManifest.xml`](../android/app/src/main/AndroidManifest.xml) declares
`foregroundServiceType="dataSync"` for that service. Reproduce and resolve this
before calling the tree lint-clean; the script records the failure and exits
non-zero rather than hiding it.

### 6.6 Reproduce the programme

The security programme is executable, not just prose. `controls.toml` is the
single source of truth for phase, status, owner, evidence, tests, and waivers;
the phased plan in the checklist is generated from it. Run these from the
repository root and archive the output with the review record:

```sh
python3 scripts/security-program.py                 # gate/status report
python3 scripts/security-program.py --check         # CI: ids, evidence, waivers, generated plan
python3 scripts/security-program.py --gate G7       # refuse to ship while a claimed gate is open
python3 scripts/security-inventory.py --check       # dependency inventory matches the locked tree
python3 scripts/generate-sbom.py --output build/sbom/syna-rust.cdx.json
python3 scripts/generate-sbom.py --check build/sbom/syna-rust.cdx.json
./scripts/check-security-release-gate.sh G0 G1 G2 G3 G4 G5
./scripts/check-audit-packet.sh                     # this packet still names the current controls/tooling
./scripts/check-ops-runbooks.sh
./scripts/check-supply-chain-docs.sh
python3 scripts/supply-chain-policy.py --check
./scripts/supply-chain-audit.sh                     # cargo audit + cargo deny, required in CI
./scripts/scan-server-logs.sh --self-test           # log-leak detector fixtures
bash scripts/restore-drill.sh                       # encrypted backup/restore drill
./scripts/verify-reproducible-relay.sh              # relay builds byte-for-byte
cargo test --locked -p syna-server --test metadata_leakage
cargo test --locked -p syna-server --test log_redaction
cargo test --locked -p syna-server --test audit
cargo test --locked -p syna-server --test ops_metrics
cargo test --locked -p syna-server --test push
cargo test --locked -p syna-server --test dos
```

`docs/security-program.md` explains the gate/waiver rules. The release-facing
form is `scripts/check-security-release-gate.sh` (or `--gate`); CI runs the
checker set in the `release-metadata` job. A control marked `verified` without
an existing evidence path, a test command, or a met acceptance criterion fails
`--check`, so the packet cannot silently outrun the tree.

## 7. Repository map for reviewers

| Path | Contents |
|---|---|
| [`core/src/`](../core/src/) | Protocol, crypto, identity, prekeys, session/ratchet, MLS, groups, envelopes, message bodies, blobs, safety numbers |
| [`core/tests/`](../core/tests/) | Known-answer vectors, negative/tamper tests, ratchet/session resilience, group events/admin/transfer/leave, MLS, blob chunk vectors |
| [`ffi/src/lib.rs`](../ffi/src/lib.rs) | UniFFI surface; Kotlin boundary |
| [`server/src/api.rs`](../server/src/api.rs) | HTTP/WebSocket routes, auth, groups, push, admin API, setup/invites |
| [`server/src/api/`](../server/src/api/) | Blob, avatar, server-profile route implementations |
| [`server/src/store.rs`](../server/src/store.rs) | SQLite schema, transactions, quotas, rate limits, audit log |
| [`server/src/tls.rs`](../server/src/tls.rs) | TLS 1.3 termination and certificate identity |
| [`server/src/backup.rs`](../server/src/backup.rs) | Hot backup and manifest |
| [`server/tests/`](../server/tests/) | Auth, admission, invites, groups, MLS, blobs, push, bans, audit, backup-adjacent behavior |
| [`android/app/src/main/java/com/syna/app/data/`](../android/app/src/main/java/com/syna/app/data/) | Networking, repository, encrypted state DB, attachments, push registration, setup links |
| [`android/app/src/androidTest/`](../android/app/src/androidTest/) | Real-SQLite instrumentation tests |
| [`server-gui/src/main/kotlin/dev/syna/servergui/`](../server-gui/src/main/kotlin/dev/syna/servergui/) | Supervisor, config, backup/restore, UI |
| [`docs/`](.) | Design, protocol, threat model, operations, reviews |
| [`.github/workflows/`](../.github/workflows/) | CI and release workflows |

## 8. Previous internal reviews and remediation status

These are internal, read-only reviews and maintainer remediation records, not
independent audits. The remediation record is authoritative for what the
maintainers believe is fixed; an external reviewer should re-test the claims.

| Record | What it covers | Status |
|---|---|---|
| [`2026-12-02-security-audit-3.md`](reviews/2026-12-02-security-audit-3.md) | Third security/privacy review: encrypted SQLite snapshot, TLS identity binding, blob limits/contract, keyed message hash, push/invite/group findings | P0/P1 findings recorded as fixed; P2 items tracked. The report itself is a snapshot of the tree as reviewed, not the fixed tree. |
| [`2026-11-30-audit/p0-progress.md`](reviews/2026-11-30-audit/p0-progress.md) | P0/P1 fix log, constants, tests, and known boundaries from the first audit cycle | Main remediation record; includes audit-3 fixes, SQLite instrumentation, blob cancel, push hardening, and remaining boundaries. |
| [`2026-12-01-security-audit-2.md`](reviews/2026-12-01-security-audit-2.md) | Second security review | Earlier findings/remediation context. |
| [`2026-11-30-audit/`](reviews/2026-11-30-audit/) | First audit package: consolidated findings, security, functional gaps, tests, verification | Earlier snapshot; not current. |
| [`m1-status.md`](m1-status.md) | Implemented behavior, deviations, verification, pre-v1 gaps | Tracks the remaining P2/pre-v1 items and the audit-3 remediation summary. |

Audit 3's summary records F1 (state snapshot) as P0 and F2–F5 as P1, with a
remediation status header pointing to `p0-progress.md`. `m1-status.md` states
that the audit-3 P0/P1 findings are fixed and that remaining P2 items are
tracked. This packet does not independently re-verify those fixes. Specific
claims worth re-testing are listed in [section 10](#10-suggested-review-targets).

## 9. Known limitations and audit focus

These are accepted v1 limitations or explicitly tracked gaps. They are listed
so a reviewer does not spend time “discovering” a documented tradeoff, and so a
finding can focus on whether the implementation exceeds or misstates it.

| # | Limitation | Impact / why it matters | Where to start |
|---|---|---|---|
| 1 | Authentication binds to the TLS certificate fingerprint, not an RFC 9266 per-connection exporter | No TLS-terminating proxy support; channel binding is weaker than the M0 target. Auth still binds server ID and fresh nonces, but the deviation must not be described as complete transport hardening. | [transport.md](transport.md), [m1-status.md](m1-status.md#deviations-from-the-design), `SynaApi.kt`, `SynaRepository.kt`, `server/src/api.rs` |
| 2 | Best-effort single one-time prekey (OPK) | A racing sender can receive a bundle with no OPK and fall back; there is no atomic server-side OPK pool/replenishment yet. | [m1-status.md](m1-status.md#deviations-from-the-design), `core/src/prekey.rs`, `server/src/api.rs`, `server/src/store.rs` |
| 3 | Plaintext message-index metadata | A database reader sees server ID, peer/group ID, timestamp, direction, kind, expiry, and ciphertext length. The HMAC payload hash prevents offline confirmation of guessed text but does not hide the graph or timing. | [threat-model.md §7.1](threat-model.md#71-local-state-database-metadata), `EncryptedStateDatabase.kt`, `StateMessageRows.kt` |
| 4 | No blind index and no lazy per-conversation loading | Search uses locally decrypted messages and the client reconstructs history on load; the metadata/privacy and performance tradeoffs remain. | [m1-status.md](m1-status.md#deviations-from-the-design), `android/.../data/Search.kt`, `EncryptedStateDatabase.kt` |
| 5 | Backup passphrase is the single point of failure | Backups are sealed by default (Argon2id + AES-256-GCM, manifest MAC); there is no recovery path for a lost passphrase, and the warned `SYNA_BACKUP_UNENCRYPTED=1` opt-out can still produce a plaintext tree. PQ-ready recipients are not shipped (BKP-07). | [backup.md](backup.md), [key-compromise-runbook.md](security/key-compromise-runbook.md), [threat-model.md §12](threat-model.md#12-backup-and-restore), `server/src/seal.rs` |
| 6 | UnifiedPush distributor and encrypted-payload limits | A user-installed distributor sees the endpoint, timing, and wake frequency. The wake body is opaque, but distributors that require RFC 8291 encrypted Web Push payloads are unsupported. Push endpoint validation is literal-host based; DNS rebinding is an accepted v1 limitation (egress/resolution-time checks are future work). | [m1-status.md](m1-status.md#deviations-from-the-design), [server.md](server.md), `server/src/api.rs`, `server/tests/push.rs`, `UnifiedPushRegistration.kt`, `SynaPushService.kt` |
| 7 | Accessibility and localization are incomplete | Real-device TalkBack, large-font/layout verification, and Android string extraction remain. This is a release/UX gap, not a cryptographic boundary. | [m1-status.md](m1-status.md#before-v1-community-is-complete), [accessibility review](reviews/2026-12-01-accessibility-review.md) |
| 8 | No external audit | There is no independent assurance, no paid audit, and no Apple notarization. Internal reviews and tests must not be presented as an audit. | [SECURITY.md](../SECURITY.md), [roadmap](roadmap.md#m5--hardened-release-v11-optional) |
| 9 | Sender linkage in relay indexes | `envelopes.sender_tag`, `group_messages.sender_tag`, and `group_log_sender_usage.sender_tag` hold a 128-bit keyed tag; the group fetch field is served from a non-indexed AES-GCM value. A database-only dump cannot map a row to a Syna ID because the key is the sibling `syna.db.sender-tag.key` file, not a `server_meta` row; a dump/backup including that file can recompute tags, and the default v1 1:1 envelope body still carries the plaintext sender header. `SYNA_REQUIRE_V2_ENVELOPES=1` refuses v1 at the edge. MET-03 (index minimization) is implemented; MET-13 (sender-bearing header inside the plaintext envelope) is the remaining complete fix. `server/tests/metadata_leakage.rs` asserts the smaller remaining gap is present so it cannot be mistaken for solved. | [server.md](server.md), [security/controls.toml](security/controls.toml), `server/tests/metadata_leakage.rs` |

Accepted design limits that are **not** vulnerabilities by themselves: single
device, no identity recovery/rotation, no multi-device, no federation, no calls,
no post-quantum protection, no anonymity/sealed sender, no traffic-analysis
resistance, client-enforced disappearing messages, and server-visible metadata
(including avatars and names). See [threat-model.md §7 and §15](threat-model.md#7-what-e2ee-does-not-protect).

## 10. Suggested review targets

Start with the highest-value boundaries and the newest code. The file lists are
starting points, not an exhaustive taint analysis. Existing tests are noted so a
reviewer can distinguish “tested” from “proven.”

| Target | Why review it | Start here | Existing evidence / suggested tests |
|---|---|---|---|
| Protocol decoders | Parser bugs, canonicalization, length/overflow, downgrade, unknown-field handling | `core/src/cbor.rs`, `envelope.rs`, `message_body.rs`, `identity.rs`, `prekey.rs`, `group.rs`, `ffi/src/lib.rs` | `core/tests/vectors.rs`, `wire_vectors.rs`, `control_vectors.rs`, `group_event_vectors.rs`, `transcript_vectors.rs`; add fuzz/property tests for nested maps, duplicate keys, non-minimal integers, oversized arrays, version/suite confusion |
| Ratchet and MLS | Forward secrecy, replay/reorder, skipped-key bounds, state transactionality, MLS epoch/commit authorization | `core/src/session.rs`, `mls.rs`, `core/tests/session_resilience.rs`, `mls.rs`, `ratchet_vectors.rs` | Replay/tamper/skipped-key tests; review state commit ordering, key deletion/zeroization, OpenMLS 0.9.2 use, sender/epoch validation, commit/application authorization |
| Group signed state | Forgery, rollback/fork, bootstrap trust, admin delegation, removal, ownership transfer | `core/src/group.rs`, `owner_transfer.rs`, `server/src/api.rs` group routes, `server/src/store.rs` | `core/tests/group_admin.rs`, `group_owner_transfer.rs`, `group_leave.rs`, `group_repair.rs`, `server/tests/groups.rs`, `group_invites.rs`; test predecessor/successor mismatch, changed owner/roster on first sync, stale epoch, cross-group request IDs |
| TLS and pin rotation | Server impersonation, first-use trust, certificate rotation, server-ID derivation, proxy behavior | `server/src/tls.rs`, `core/src/server_hello.rs`, `server_identity.rs`, Android `SynaApi.kt`, `SynaRepository.kt` | Signed hello and pin tests; forged-hello test with copied IDs but a different Ed25519 key; rotation probe and confirmation tests; explicit TLS-terminating-proxy rejection |
| Blob chunk/cancel | Chunk integrity, completion races, quota/cancel, range handling, memory/DoS, resumability | `core/src/blob.rs`, `server/src/api/blobs.rs`, `server/src/store.rs`, `LocalAttachmentStore.kt`, `BlobTransfer.kt` | `core/tests/blob_chunk_vectors.rs`, `server/tests/blobs.rs`; concurrent complete/cancel, same-size corrupted chunk, missing chunk after resume, 409 reconciliation, 16 MiB legacy cap, grant/quota release |
| State DB migrations/HMAC | Crash consistency, snapshot rollback/resurrection, AAD, keyed hash, schema migration, plaintext metadata | `EncryptedStateDatabase.kt`, `EncryptedStateRows.kt`, `StateMessageRows.kt`, `SecureStateStore.kt`, `StateMigrations.kt`; `androidTest/.../EncryptedStateDatabaseInstrumentedTest.kt`, `androidTest/.../EncryptedStateDatabaseProcessKillInstrumentedTest.kt` | First/incremental save, delete-without-resurrection, corrupt-live-row promotion, stuck marker, schema markers, and separate-process SIGKILL recovery; add a v2→v3 keyed-hash fixture, tamper/rollback, and metadata-minimization tests |
| Push SSRF and lifecycle | Blind internal probing, redirects, DNS rebinding, endpoint leakage, ban/delete races, wake metadata | `server/src/api.rs` push routes and validator, `server/tests/push.rs`, `UnifiedPushRegistration.kt`, `SynaPushService.kt` | Literal-host rejection is tested; add resolution-time checks/egress assumptions, redirects, endpoint retirement, ban/delete race, opaque wake body, no stable mailbox/group ID, registration rate limit |
| Admin and invite authorization | Privilege escalation, token theft/replay, setup/invite abuse, break-glass, audit gaps | `server/src/api.rs`, `server/src/store.rs`, `core/src/admission.rs`, `group.rs`; `server/tests/auth.rs`, `invites.rs`, `group_invites.rs`, `bans.rs`, `audit.rs`, `owner_transfer.rs` | Nonce replay/TTL, token hashing/rotation, role checks inside the same transaction, Argon2 invite/setup paths, audit redaction, local-only break-glass, owner-transfer preconditions |
| Metadata and load assurance | What a database dump, log, push request, or metrics scrape exposes; whether the documented rate/concurrency caps hold under a flood | `server/tests/metadata_leakage.rs`, `server/tests/log_redaction.rs`, `server/tests/dos.rs`, `server/tests/ops_metrics.rs`, `scripts/scan-server-logs.sh` | Token digests only, capability URL never returned, audit rows carry IDs but no content, sender index columns hold keyed tags while the envelope body is recorded as a known MET-13 gap; blob/invite/auth/WebSocket caps and group-log quota return the documented 4xx/5xx in bounded time |
| Server GUI | Local token handling, process spawning, backup/restore path traversal/symlinks, packaged binary resolution, unsigned artifacts | `server-gui/src/main/kotlin/dev/syna/servergui/core/`, `ui/`, `server-gui/build.gradle.kts` | `server-gui/src/test/` covers config, supervisor, backup/restore, reachability, QR, localization, contrast; add adversarial path/symlink cases, token/log leakage checks, packaged-artifact inspection |

## 11. Deliverable format

Ask for a written report plus a patch or precise fix direction. A useful finding
contains:

```text
ID:            short stable identifier
Severity:      P0 / P1 / P2
Title:         one sentence
Component:     file(s), subsystem, commit/tree
Status:        confirmed / likely / needs-info
Preconditions: attacker position, keys, network, user action
Impact:        asset and security property at risk
Evidence:      code path, line references, test output, packet capture
Reproduction:  minimal steps with synthetic data and a test instance
Suggested fix: patch or concrete design change
Regression:    test that would fail before the fix and pass after
Residual risk: what remains after the fix
```

Use the same severity convention as the internal reviews:

- **P0:** security/privacy/data-loss issue requiring immediate remediation.
- **P1:** concrete abuse path or correctness failure with material impact.
- **P2:** hardening, local-threat, or UX/trust issue.

Also report **positive findings** (properties that held under review) and
**test gaps/false confidence** (tests that do not exercise the claimed path).
Do not include real user data, production tokens, private keys, or message
content in the report. Test only your own instance with synthetic data; do not
run DoS or exploitation attempts against other people's servers.

Disclosure and contact are in [SECURITY.md](../SECURITY.md). In summary:

- Do not open a public issue for a suspected vulnerability.
- Preferred: GitHub private vulnerability reporting under the Security tab once
  it is enabled for the repository.
- If that is unavailable: use the private channel through which the build was
  provided. Do not include secrets or real message content in the first message.
- There is no bug bounty and no audit claim. Allow time for a fix and coordinated
  disclosure before publishing details.

The policy is a placeholder: a monitored security contact and, if practical, a
public key must be published before the first public release. Until then, the
private build channel is the only contact path stated by the project.

## 12. Dependency, SBOM, provenance, and supply-chain evidence

The machine state is [`security/controls.toml`](security/controls.toml)
(SUP-01..SUP-13); the written policy is
[docs/security/supply-chain.md](security/supply-chain.md). Unlike the older draft
of this packet, these checks are **required CI jobs**, not optional local tools.

- **Inventory.** `Cargo.lock` is authoritative for the Rust workspace;
  [`security/dependency-inventory.md`](security/dependency-inventory.md) is
  generated by `scripts/security-inventory.py` and `--check` fails when the lock
  changes without it. The Gradle wrappers and build files pin the JVM inputs.
- **Advisory and license policy.** [`deny.toml`](../deny.toml) is committed and
  enforced by `cargo deny check`; accepted advisories live only in
  [`security/advisory-exceptions.toml`](security/advisory-exceptions.toml), with
  owner, mitigation, and an expiry date. `scripts/supply-chain-audit.sh` runs
  `cargo audit` and `cargo deny`; `scripts/supply-chain-policy.py --check`
  rejects a stale exception or a hand-edited deny block. A missing tool or
  advisory database is a failure, not a silent pass.
- **SBOM.** `scripts/generate-sbom.py` emits a deterministic CycloneDX 1.5
  document from `Cargo.lock`. CI runs `--check`; the attach workflow runs
  `--verify` against the tagged lock, publishes `sbom-rust-<version>.cdx.json`,
  lists it in `SHA256SUMS`, and covers it with the Sigstore signature. The
  Android/native component list is still a Gradle dependency dump, recorded as a
  SUP-02 gap rather than presented as a complete SBOM.
- **Provenance (SUP-12).** The attach workflow publishes SLSA build provenance
  with `actions/attest-build-provenance` for every staged asset and verifies its
  own attestation with `gh attestation verify` before creating the draft. To
  verify a downloaded asset:

  ```sh
  gh attestation verify <asset> --repo <owner>/<repo>
  ```

- **Reproducible builds.** The Rust relay is verified byte-for-byte on
  macOS/aarch64 with Rust 1.91.0 by
  [`scripts/verify-reproducible-relay.sh`](../scripts/verify-reproducible-relay.sh);
  `.github/workflows/reproducible.yml` re-runs it weekly and on `release/**`.
  APKs and desktop installers are **not** reproducible yet because packaging
  embeds timestamps/signing blocks and `aws-lc-rs` compiles host C/assembly; do
  not claim otherwise. `scripts/generate-build-info.sh` records the lock hash,
  versions, and toolchain inputs, and the attach workflow re-checks them.

Reproduction commands:

```sh
# Rust inventory, policy, and SBOM (all required in CI)
./scripts/supply-chain-audit.sh
python3 scripts/supply-chain-policy.py --check
python3 scripts/security-inventory.py --check
python3 scripts/generate-sbom.py --output build/sbom/syna-rust.cdx.json
python3 scripts/generate-sbom.py --check build/sbom/syna-rust.cdx.json

# Android release dependency graph (inventory input, not a CycloneDX SBOM yet)
cd android
./gradlew :app:dependencies --configuration releaseRuntimeClasspath \
  > ../syna-android-dependencies.txt

# Server GUI runtime graph
cd ../server-gui
./gradlew dependencies --configuration runtimeClasspath \
  > ../syna-server-gui-dependencies.txt
```

Artifact verification, checksum/signature publication, and installer limits are
in [docs/release.md §6–§7 and §11](release.md#6-verifying-artifacts).

## 13. Audit logistics and checklist

- [ ] Freeze commit/tree; record `git rev-parse HEAD`, status, `Cargo.lock`
      hash, Gradle wrapper version, JDK/NDK/Rust versions.
- [ ] Agree on scope, non-goals, test environment, and disclosure channel.
- [ ] Build the Rust workspace, Android debug app, and server GUI from the
      frozen tree; record any deviations.
- [ ] Run `scripts/security-review.sh`; archive its report and logs.
- [ ] Run `python3 scripts/security-program.py --check` and the release gate
      (`scripts/check-security-release-gate.sh`); archive the output.
- [ ] Map each threat-model invariant to code and at least one test or manual
      check; note gaps rather than assuming coverage.
- [ ] Review the targets in [section 10](#10-suggested-review-targets), then
      follow data flows across FFI, HTTP, SQLite, and release packaging.
- [ ] Produce findings in the [deliverable format](#11-deliverable-format),
      including positive findings and test gaps.
- [ ] Deliver a patch or precise fix direction, plus regression tests.
- [ ] Follow [SECURITY.md](../SECURITY.md) for disclosure; do not publish
      details before coordinated disclosure.

## Appendix A: minimal reviewer command sequence

```sh
# From the repository root, after installing the prerequisites:
cargo fmt --all -- --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked

bash -n scripts/security-review.sh
./scripts/security-review.sh

cd android
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

cd ../server-gui
./gradlew test
```

This sequence is also what the local review script automates (with offline
defaults and per-check logs). It does not include device, emulator, relay, or
packaging smoke tests; those are separate, manual review activities.
