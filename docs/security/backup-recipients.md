# Backup recipients: public-key sealed archives (BKP-07)

Status: design proposal, not implemented. The current sealed archive is
passphrase-based (Argon2id + AES-256-GCM). This page evaluates a **recipient**
mode: seal a backup to a public key so an operator can take an archive off-host
without carrying the passphrase, and so a future post-quantum recipient can be
added without changing the archive format.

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

- Key schedule: `HPKE Export(shared_secret, "synа-backup-v1", 32)` → AES-256-GCM
  key; the existing chunked framing and manifest MAC stay, keyed from the same
  export with a second label.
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

## Acceptance when implemented

- A recipient-sealed archive restores with the private key and fails closed
  with a wrong/absent key.
- The container records and validates the suite id; unknown suites are rejected.
- KATs cover key schedule, chunk AAD, and manifest MAC for each suite.
- The restore drill runs for both passphrase and recipient modes.
- Docs state the residual risk: a stolen private key decrypts every archive
  sealed to it, and a stolen archive plus key is the same as a stolen backup.

## What this does not do

- It does not encrypt the live database or TLS key at rest (SRV-09).
- It does not add forward secrecy for archived data; re-sealing is the only
  rotation.
- It does not make backups safe to store on an untrusted host without an
  integrity check; the manifest MAC still requires the key.
