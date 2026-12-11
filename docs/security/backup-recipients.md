# Backup recipients: public-key sealed archives (BKP-07)

Status: **shipped** (suite 1, 2026-12-11) and verified. The original
evaluation is kept below; [What shipped](#what-shipped) records the exact
format, commands, tests, and the one label change from the sketch. Passphrase
sealing (Argon2id + AES-256-GCM) remains the default. This page evaluates and
now specifies the **recipient** mode: seal a backup to a public key so an
operator can take an archive off-host without carrying the passphrase, and so a
future post-quantum recipient can be added without changing the archive format.

## Why a recipient mode

Passphrase sealing has two operational weaknesses:

1. **The passphrase travels with the backup job.** A cron/GUI process needs the
   passphrase file on the same host as the database, so a host compromise
   yields both.
2. **Sharing is all-or-nothing.** Handing a backup to a second operator means
   handing them the passphrase, which also opens every other archive.

A recipient mode separates "who can read this archive" (a public key,
safe to store next to the job) from "who can decrypt it" (a private key kept
offline).

## Options

### A. `age` v1.3 with PQ recipients (`age1pq1`)

- **Pro:** mature tool, standard format, `age1pq1` uses ML-KEM-768 + X25519.
- **Con:** Syna's archive is not a tar stream; the manifest MAC, chunk framing,
  and server-ID binding are part of the security properties. Shelling out to
  `age` would either lose those or require a second container. Adding the `age`
  crate is a large dependency for one mode.
- **Con:** the tool is external; restore would depend on the operator's `age`
  version, not on `syna-server`.

### B. HPKE recipient with `hpke-rs` (recommended)

`hpke-rs 0.7.0` is already in the lock (via OpenMLS). Use it as the KEM:

```
SYNABKP\0 | version | suite_id | recipient_public | ephemeral_public | salt | nonce | AES-256-GCM(chunks)
```

- Key schedule: `HPKE Export(shared_secret, "Syna/BKP/2/hpke-export", 32)`, then
  HKDF-SHA256 with the archive salt and a distinct label for the AES-256-GCM
  key and the manifest MAC; the existing chunked framing and manifest MAC stay,
  keyed from the same export with a second label.
- Suite: `X25519_HKDF_SHA256` now; add a hybrid `X25519+ML-KEM-768` suite when
  `hpke-rs` (or `libcrux`) exposes one, behind a suite id that the archive
  records.
- **Pro:** same binary restores; no external tool; suite id allows a PQ
  migration; the manifest MAC and chunk AAD remain.
- **Con:** we own the container; a bug is a data-loss bug, so the suite needs
  KATs and a restore drill for every suite.

### C. Keep passphrase only

- **Pro:** already shipped and tested.
- **Con:** does not solve the two operational problems above, and a PQ
  recipient remains impossible without a container change.

## Recommendation

Ship **B** as an *additional* recipient mode next to the passphrase mode:

- `syna-server --backup --dir DIR --recipient <hex-public-key>` (or
  `SYNA_BACKUP_RECIPIENT_FILE`).
- The private key stays offline; `--restore` takes
  `--recipient-key <file>` (0600, owner-only), and the same fail-closed rules
  as the passphrase file apply (missing/wrong key is an error, never a silent
  plaintext restore).
- The archive records the suite id; an unknown suite is rejected, not guessed.
- The passphrase mode stays the default for unattended jobs until the recipient
  mode has a tested key-custody story.

## Migration and custody

1. Implement suite `1 = X25519_HKDF_SHA256` with KATs and a restore drill.
2. Document key generation (`syna-server --backup-keygen`), offline storage,
   and the compromise runbook (the key is *decryption-only*; a leak exposes
   every archive it can decrypt, so rotate by re-sealing).
3. Add `2 = X25519+ML-KEM-768` when a reviewed hybrid HPKE suite exists; test
   that a suite-2 archive is rejected by a build that only knows suite 1.
4. Never make a PQ recipient the only copy without a tested restore path.

## What shipped

Implemented in `server/src/recipient.rs` (format and HPKE), `server/src/seal.rs`
(shared framing, `ArchiveKind`, version constants), `server/src/backup.rs`
(recipient mode), `server/src/restore.rs` (mode-directed key selection), and
`server/src/main.rs` (CLI). No new external crate: `hpke-rs` 0.7 and
`hpke-rs-crypto` 0.7 were already in `Cargo.lock` through OpenMLS. The
RustCrypto backend is used, which is the backend OpenMLS already compiles; the
optional libcrux backend stays disabled, so the advisory exceptions in
`deny.toml` remain accurate.

### Format and suite

- Archive version **2**, suite id **1 = X25519_HKDF_SHA256**:
  `DHKEM(X25519, HKDF-SHA256)` + `HKDF-SHA256` + `AES-256-GCM`, HPKE base mode.
- Header: magic, version, suite id, recipient public key, HPKE encapsulated
  ephemeral key, random salt, random base nonce, and a 16-byte GCM header tag.
- Key schedule: HPKE Export 32 bytes under `"Syna/BKP/2/hpke-export"`, then
  `HKDF-SHA256(salt, export, "Syna/BKP/2/encryption")` and
  `HKDF-SHA256(salt, export, "Syna/BKP/2/manifest-mac")`.
- Framing and end frame are the version-1 design, with version-2 AAD labels
  (`"SYNA/BKP/2/frame/"`, `"SYNA/BKP/2/header"`). The manifest MAC is
  `HMAC-SHA256(manifest_key, "SYNA/BKP/2/header/manifest\0" || backup.json)`.
- The version-1 sketch's exporter label `"synа-backup-v1"` was normalized to
  `"Syna/BKP/2/hpke-export"`: the sketch contained a non-ASCII character and
  was inconsistent with the archive version, and the label is now pinned by a
  KAT.

### Commands

```sh
syna-server --backup-keygen --key-file FILE     # 0600 private key, public hex on stdout
syna-server --backup --dir DIR --recipient HEX  # or SYNA_BACKUP_RECIPIENT_FILE
syna-server --restore --from SRC --recipient-key FILE
                                                 # or SYNA_BACKUP_RECIPIENT_KEY_FILE
```

`--backup-keygen` refuses to overwrite an existing file and never prints the
private key. Key files (public and private) are regular files, mode `0600`,
owned by the current user, at most 64 KiB, one hex line — the same rules as the
passphrase file.

### Fail-closed behavior

- Wrong recipient key: `backup recipient key does not match this archive`
  (checked against the header's `recipient_public` before key agreement).
- Tampered header/frame, truncation, trailing data: the same distinct errors as
  version 1, under the version-2 key and AAD.
- Unknown suite: `sealed backup archive uses HPKE suite N, which this build
  does not support`, checked before key agreement.
- Passphrase archive + recipient key: `this backup is passphrase-sealed; ...`.
- Recipient archive + passphrase: `this backup is sealed to a recipient key;
  ...`.
- Missing key: a distinct error; there is no plaintext fallback.

### Tests and evidence

- `cargo test --locked -p syna-server --lib recipient::` — key-schedule and
  manifest-MAC KATs, chunk-AAD KAT, sender/receiver export agreement, round
  trip, wrong key, tampered ciphertext/header, unknown suite, suite-2 downgrade
  (header written directly), truncation, trailing data, frame splicing, key-file
  permissions, and private-key redaction.
- `cargo test --locked -p syna-server --lib backup::` and `restore::` — recipient
  backup round trip, version-2/suite-1 header, version-1 passphrase archive
  unchanged, wrong key, wrong key type, absent key, and tamper.
- `bash scripts/restore-drill.sh` — both modes against a live TLS relay,
  including keygen, wrong key, tamper, key-type mismatch, ambiguity refusal, and
  booting the recipient-restored tree with the same server ID and TLS
  fingerprint.

## Acceptance when implemented

All five items are met and tested as of 2026-12-11:

- A recipient-sealed archive restores with the private key and fails closed
  with a wrong/absent key — unit/integration tests and the drill.
- The container records and validates the suite id; unknown suites are rejected
  — `unknown_suite_is_rejected_before_key_agreement` and
  `suite_two_archive_is_rejected_by_a_suite_one_build`.
- KATs cover key schedule, chunk AAD, and manifest MAC for each implemented
  suite (suite 1) — `key_schedule_and_manifest_mac_kat` and `chunk_aad_kat`.
- The restore drill runs for both passphrase and recipient modes —
  `scripts/restore-drill.sh`.
- Docs state the residual risk: a stolen private key decrypts every archive
  sealed to it, and a stolen archive plus key is the same as a stolen backup —
  the "Residual risk" section in `docs/backup.md` and this page.

Remaining, deliberately out of scope: a hybrid `X25519+ML-KEM-768` suite (id 2)
and a GUI field for a recipient public key. The format already reserves a suite
id and this build rejects suite 2 rather than guessing.

## What this does not do

- It does not encrypt the live database or TLS key at rest (SRV-09).
- It does not add forward secrecy for archived data; re-sealing is the only
  rotation.
- It does not make backups safe to store on an untrusted host without an
  integrity check; the manifest MAC still requires the key.
