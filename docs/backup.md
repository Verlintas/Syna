# Server backup and restore

Syna keeps the relay database, TLS identity, encrypted blob files, avatar files,
and the sender-tag key file (`syna.db.sender-tag.key`, mode 0600) on the host. A
backup is only useful if **all five** travel together; the database contains the
server signing seed, the TLS directory contains the private certificate key, and
the sender-tag key is required for group sender delivery and quota accounting.
The key is a sibling file, not a database row, so a database-only dump cannot
recompute sender tags.

Backups are **encrypted by default** and **fail closed**: a backup without a
passphrase is an error, not a plaintext archive. This document describes the
sealed format, the passphrase rules, the restore path, the drill, and the
migration from the older plaintext tree.

## Hot backup

The server takes a consistent SQLite snapshot while it is running. The
destination must be a new or empty directory.

```sh
# 1. Create the passphrase file once, owner-only, one line.
umask 077
printf '%s\n' "$(openssl rand -base64 32)" > /srv/syna/backup.passphrase
chmod 600 /srv/syna/backup.passphrase

# 2. Take a sealed backup.
SYNA_BACKUP_DIR=/srv/syna-backups/2026-12-01 \
SYNA_DATA_ROOT=/srv/syna \
SYNA_TLS=1 \
SYNA_BACKUP_PASSPHRASE_FILE=/srv/syna/backup.passphrase \
  ./syna-server
```

The process performs `VACUUM INTO`, copies the blob/avatar trees and TLS
directory into a **plaintext staging tree**, writes `backup.json`, seals the
whole tree into one authenticated archive, deletes the plaintext copies, fsyncs
everything, prints a summary, and exits without starting the listener.

After a sealed run the destination contains exactly:

| File | Contents |
| --- | --- |
| `backup.syna-backup` | The sealed archive. This is the backup. |
| `backup.json` | The same manifest, in the clear, for retention and pre-restore checks. It holds hashes, counts, the server ID, and layout/schema generations — never key material or file contents. |

Backup mode fails closed when:

- no `SYNA_BACKUP_PASSPHRASE_FILE` is set and `SYNA_BACKUP_UNENCRYPTED=1` was
  not passed (the default is "refuse");
- the passphrase file is a symlink, not a regular file, larger than 64 KiB,
  readable by group/others (mode not `0600`), or owned by another user;
- the destination is inside the blob, avatar, or TLS source tree;
- TLS is enabled but `tls/key.pem` or `tls/cert.pem` is missing, or the pair is
  inconsistent (the key's public half must be the certificate's public key and
  the pair must load as a TLS server configuration);
- a source contains a symlink or special file;
- the live database is not a SQLite file;
- the sender-tag key file beside the database is missing (start the relay once
  to create/migrate it);
- the destination is not new/empty or the database is missing.

Missing blob/avatar directories are treated as empty. This is safe for a relay
with no attachments, but the manifest does not prove that every blob referenced
by the database is present; keep the database, the sender-tag key, and all four
trees together.

### Plaintext mode (explicit, loud, local only)

`SYNA_BACKUP_UNENCRYPTED=1` keeps the plaintext tree and prints a warning that
names what the tree contains. Use it only for a local pre-maintenance copy on
the same host, delete it afterwards, and never move it off the host. The Server
GUI never uses this mode.

## Sealed archive format (v1)

The format is self-contained: restoring needs only `syna-server`, not `age`,
`gpg`, or any other external tool. It is a header, a header tag, then
independently authenticated frames.

```text
magic        8 bytes   b"SYNABKP\0"
version      2 bytes   big-endian, 1
kdf m_kib    4 bytes   big-endian Argon2id memory cost (65536)
kdf t        4 bytes   big-endian Argon2id iterations (3)
kdf p        4 bytes   big-endian Argon2id lanes (1)
salt        16 bytes   random per archive
base_nonce  12 bytes   random per archive
header_tag  16 bytes   AES-256-GCM tag over the header, AAD "SYNA/BKP/1/header"
frames       ...       data frames, then exactly one end frame
```

- **KDF.** `Argon2id(passphrase, salt, 64 MiB, t=3, p=1)` → 32 bytes, the same
  profile the relay uses for setup and invite codes.
- **Key separation.** HKDF-SHA256 expands that key into an encryption key
  (`info = "Syna/BKP/1/encryption"`) and a manifest-authentication key
  (`info = "Syna/BKP/1/manifest-mac"`). No AES key is ever used as an HMAC key.
- **Frames.** Each frame is `4-byte big-endian ciphertext length` followed by
  AES-256-GCM ciphertext+tag. A data frame carries up to 1 MiB of the plaintext
  stream and uses `base_nonce XOR frame_index`. The additional data binds the
  direction and the index (`"SYNA/BKP/1/frame/" || "d" || index`), so
  reordering, truncation, duplication, or splicing a frame from another archive
  fails authentication.
- **End frame.** 40 bytes of plaintext — the total plaintext length as a
  big-endian `u64` plus the 32-byte manifest MAC — encrypted with
  `base_nonce XOR (u64::MAX - 1)`. Anything after it is rejected as trailing
  data.
- **Manifest authentication.** The sealer writes
  `HMAC-SHA256(manifest_key, "SYNA/BKP/1/header/manifest\0" || backup.json)`.
  Restore recomputes it over the extracted `backup.json` and compares. A
  manifest swapped after sealing — even by someone who has the archive but not
  the passphrase — fails closed.
- **Header authentication.** The header is authenticated before any frame is
  written, so altered KDF parameters or a downgraded version are detected
  without a wrong-passphrase oracle. KDF parameters are range-checked *before*
  hashing, so a hostile archive cannot ask for 1 GiB of Argon2 memory.

The plaintext stream that gets sealed is a canonical entry framing, not a tar
file: `"SYNATREE"`, one byte of kind (`f` file, `d` directory), a `u32`
little-endian name length, a `u64` little-endian body length, the name, and the
body. Restore refuses absolute paths, `..`, empty segments, duplicate entries,
and anything that is not a regular file. A tar file from another tool is
rejected with a clear error rather than half-extracted.

## Public-key (recipient) sealed archives (BKP-07)

Passphrase mode keeps the secret on the host that takes the backup. Recipient
mode is an **additional** mode: the backup job holds only an X25519 public key,
and the private key that opens the archive stays offline. Passphrase mode
remains the default and version-1 archives keep restoring exactly as before.

### Key generation and custody

```sh
# Once, on an offline machine or a removable medium:
umask 077
syna-server --backup-keygen --key-file /media/offline/syna-recipient.key
```

The command prints a **loud warning** and the recipient **public** key in hex.
The private key is written only to the new owner-only file (mode `0600`) and is
never printed. The file is created with `O_EXCL`: an existing key is never
overwritten. Keep the private key offline; the public key is safe to store next
to the backup job.

### Taking a recipient-sealed backup

```sh
# Public key as hex on the command line:
SYNA_BACKUP_DIR=/srv/syna-backups/2026-12-11 \
SYNA_DATA_ROOT=/srv/syna \
SYNA_TLS=1 \
  syna-server --backup --dir /srv/syna-backups/2026-12-11 \
               --recipient <64-hex-public-key>

# Or from a mode-0600 file whose first line is the hex key:
SYNA_BACKUP_RECIPIENT_FILE=/srv/syna/recipient.pub ...
```

`SYNA_BACKUP_RECIPIENT_FILE` is validated like the passphrase file: a regular
file (not a symlink), owned by the current user, mode `0600`, at most 64 KiB,
one line. Supplying both a passphrase file and a recipient is refused as
ambiguous; supplying neither is refused unless `SYNA_BACKUP_UNENCRYPTED=1` is
acknowledged. A recipient is ignored (with a warning) in plaintext mode.

### Restoring

```sh
syna-server --restore --from /srv/syna-backups/2026-12-11/backup.syna-backup \
            --dir /srv/syna-restored \
            --recipient-key /media/offline/syna-recipient.key
# Equivalent environment form:
#   SYNA_BACKUP_RECIPIENT_KEY_FILE=/media/offline/syna-recipient.key
```

The private key file has the same owner-only rules. The archive header selects
the mode: a recipient archive is never opened with a passphrase and a
passphrase archive is never opened with a recipient key. Supplying both keys is
allowed; the archive's recorded mode picks one, and there is no fallback.

### Version-2 archive format

```text
magic              8 bytes   b"SYNABKP\0"
version            2 bytes   big-endian, 2
suite_id           2 bytes   big-endian, 1 = X25519_HKDF_SHA256
recipient_public  32 bytes   the X25519 public key the archive is sealed to
ephemeral_public  32 bytes   HPKE encapsulated key (sender ephemeral public)
salt              16 bytes   random, per archive
base_nonce        12 bytes   random, per archive
header_tag        16 bytes   AES-256-GCM tag over the header
frames             ...       data frames, then exactly one end frame
```

- **Suite.** `1 = X25519_HKDF_SHA256`: HPKE base mode with
  `DHKEM(X25519, HKDF-SHA256)`, `HKDF-SHA256`, and `AES-256-GCM`, using
  `hpke-rs` 0.7 with the RustCrypto backend (already in the lock through
  OpenMLS). No HPKE code is hand-rolled.
- **Key schedule.** HPKE Export of 32 bytes under
  `"Syna/BKP/2/hpke-export"`, then
  `HKDF-SHA256(salt, export, "Syna/BKP/2/encryption")` and
  `HKDF-SHA256(salt, export, "Syna/BKP/2/manifest-mac")`. The encryption key is
  never used as an HMAC key.
- **Framing.** The version-1 framing is unchanged (1 MiB data frames,
  `base_nonce XOR index`, 40-byte end frame with the plaintext length and
  manifest MAC). The AAD labels are version-2 specific
  (`"SYNA/BKP/2/frame/"`, `"SYNA/BKP/2/header"`), so frames cannot be spliced
  between versions or between two recipient archives.
- **Manifest MAC.** The end frame carries
  `HMAC-SHA256(manifest_key, "SYNA/BKP/2/header/manifest\0" || backup.json)`.
  Restore recomputes it over the extracted manifest.
- **Suite/version validation.** The reader checks the magic, version, and suite
  id *before* any key agreement. A version-2 archive with suite 2 is rejected
  by this suite-1-only build; it is never guessed or downgraded.

`backup.json` records `"seal_mode": "recipient"` for recipient archives so an
operator knows which key to fetch. It still contains no key material. Passphrase
archives keep their existing manifest bytes and version 1.

### Residual risk

- The private key is **decryption-only**, but a stolen private key decrypts
  **every** archive sealed to it. A stolen archive plus its key is the same as
  a stolen backup.
- There is no forward secrecy and no re-keying of existing archives. Rotate by
  generating a new pair and re-sealing; destroy the old private key only after
  the new archives are verified.
- The recipient mode does not change the archive's integrity story: the
  manifest MAC still requires the key, and a tampered archive fails closed.
- A lost private key means a lost backup; there is no recovery path, by design.

## Why not `age`

`age` is not a server dependency, is not installed on the relay hosts this
release targets, and shelling out to it would make restore depend on a binary
outside the relay package. The sealed format is therefore self-contained and is
opened by `syna-server --restore`. See BKP-07 below for the post-quantum
recipient evaluation.

## Passphrase handling

| Rule | Why |
| --- | --- |
| Only a file is read (`SYNA_BACKUP_PASSPHRASE_FILE`), never an environment value or an argument | process arguments and environment are visible to other local users and often end up in shell history or `ps` |
| The file must be `0600`, owned by the relay user, a regular file | a group-readable passphrase defeats the archive |
| Only the first line is used | editors add trailing newlines; a multi-line file is a mistake, and a whole-file read would silently include it |
| The value is zeroized after use | the passphrase should not linger in a heap dump |
| Store it separately from the archive | one stolen directory should not contain both halves |

The relay never prints the passphrase and never writes it to a log or a
manifest. A lost passphrase means a lost backup: there is no recovery path, by
design.

## Restore

Restore verifies before it writes anything.

```sh
# Verify only (unpacks into a scratch directory, checks everything, discards it).
SYNA_BACKUP_PASSPHRASE_FILE=/srv/syna/backup.passphrase \
  ./syna-server --verify --from /srv/syna-backups/2026-12-01/backup.syna-backup

# Verify and write the plaintext tree to a new directory.
SYNA_BACKUP_PASSPHRASE_FILE=/srv/syna/backup.passphrase \
  ./syna-server --restore --from /srv/syna-backups/2026-12-01/backup.syna-backup \
                 --dir /srv/syna-restored
```

The environment forms `SYNA_RESTORE_FROM` and `SYNA_RESTORE_DIR` are equivalent
to `--from` and `--dir`. Then:

1. Stop the relay.
2. Keep the current directory as a rollback copy.
3. Revoke pre-backup bearer sessions before starting:
   `sqlite3 /srv/syna-restored/syna.db "DELETE FROM tokens;"`. This logs every
   client out once, so a stolen pre-backup token cannot be replayed. Review
   `bans` as well: an older database restores the ban list from that point in
   time and can revive an identity banned later.
4. Point the relay at the restored directory (`SYNA_DATA_ROOT`) and start it.
5. Check `/healthz` and confirm the server ID and TLS fingerprint printed at
   startup match the pre-backup values before clients reconnect.

### What restore verifies

Restore fails closed — with a distinct error per class — when:

- the archive is not a sealed Syna archive, has an unsupported version, has an
  unknown HPKE suite, has implausible KDF parameters, or has trailing data;
- the passphrase is wrong (`backup passphrase is wrong or the archive header
  was altered`) or a frame is damaged (`sealed backup archive is damaged or the
  passphrase is wrong`);
- a recipient archive is offered a passphrase, or a passphrase archive is
  offered a recipient key (the archive's recorded mode is authoritative);
- the recipient private key does not match the archive's `recipient_public`
  (`backup recipient key does not match this archive`), or the HPKE header tag
  does not verify (`backup recipient key is wrong or the archive header was
  altered`);
- the extracted `backup.json` does not match the authenticated manifest MAC;
- the manifest is missing, incomplete, or has a schema newer than this relay
  understands (a **schema downgrade is refused**: an older relay cannot be
  pointed at a newer backup, and a newer backup cannot be silently truncated);
- `syna.db` is missing, is not SQLite, fails `PRAGMA integrity_check`, or its
  SHA-256 differs from the manifest;
- any file listed in the manifest is missing, has a different size, or has a
  different SHA-256, or the tree contains a file the manifest does not list;
- the blob or avatar file count differs from the manifest;
- the TLS key does not match the certificate, or the pair does not load as a
  TLS server configuration;
- the database's server ID differs from the manifest's `server_id`;
- the database's `layout_generation` or `schema_generation` differs from the
  manifest (a snapshot taken from a different on-disk layout, or a database
  swapped for an older file);
- the database says TLS is enabled but the backup has no TLS material, or the
  reverse.

Restore also warns (without blocking) when the backup rolls relay ownership
back to a previous owner, has members but no owner binding, or was unencrypted.

The `identities.role` owner binding is a snapshot: restoring an older database
rolls server ownership back to whoever was owner at backup time. If ownership
changed after the backup, coordinate the restored owner with the members out of
band before clients reconnect. This role is the relay owner only; group
ownership lives in each signed group state and follows the same rollback rule.

## Restore drill (BKP-03, BKP-07)

`scripts/restore-drill.sh` is the scripted drill. It runs entirely on a
workstation with no network access:

```sh
cargo build -p syna-server
./scripts/restore-drill.sh
```

It creates a scratch directory, starts a real relay with TLS on a free loopback
port, waits for `/healthz`, records the server ID and TLS fingerprint, stops the
relay, takes an encrypted backup, then asserts that:

1. the sealed archive exists and no plaintext database was left in the
   destination;
2. restore with a **wrong passphrase** is refused;
3. restore with a **tampered archive** is refused;
4. restore with the right passphrase verifies the manifest and reports the same
   server ID and TLS fingerprint;
5. the restored tree boots and answers `/healthz` with the same identity;
6. `--backup-keygen` writes a mode-`0600` private key, prints only the public
   key, and refuses to overwrite an existing key;
7. the same live relay is sealed to the recipient public key and the archive
   header says version 2 / suite 1;
8. a wrong recipient key, a tampered recipient archive, and the wrong key type
   (passphrase vs recipient) are all refused;
9. a passphrase+recipient backup is refused as ambiguous;
10. the recipient archive restores with the private key, reports the same server
    ID and TLS fingerprint, and the restored tree boots with the same identity.

The scratch directory is removed on exit, including on failure, and the relay
processes are killed. `sqlite3` is optional; without it the drill skips the
token-revocation step with a message.

## Server GUI

The Server GUI **Backup now** and automatic backup actions start this hot-backup
mode in a separate short-lived process while the relay keeps running. The GUI:

- never stores the passphrase, only the **path** to the passphrase file
  (`backupPassphraseFile` in `server-gui.json`, which holds no secret);
- passes only that path to the child, never the value;
- redacts passphrase-, token-, bearer-, and private-key-shaped text from every
  log line, backup output line, and restore message;
- treats a non-zero exit *and* a failed re-verification as a failed backup.

A GUI backup without a passphrase file fails with the relay's own
fail-closed error, which the Backup card shows verbatim. Recipient mode is
currently a CLI/operator path; the GUI has no field for a recipient public key,
so it keeps using passphrase mode.

## Migration from a plaintext backup tree

Backups written before sealed backups existed (or with
`SYNA_BACKUP_UNENCRYPTED=1`) are plaintext directories with `backup.json`. They
are still readable:

- `syna-server --restore --from <dir> --dir <target>` refuses them unless
  `SYNA_RESTORE_UNENCRYPTED=1` is set, so a plaintext copy cannot be used
  silently;
- the manifest schema stays readable: version 1 trees (no `layout_generation`,
  no `schema_generation`) verify with a warning rather than an error;
- the Server GUI's inspector still accepts a version-1 plaintext tree.

Recommended migration:

1. Take one sealed backup and verify it with `--verify`.
2. Confirm the drill passes on that archive.
3. Delete the plaintext trees from any off-host location, and shred them where
   the filesystem supports it.

`SYNA_BACKUP_UNENCRYPTED=1` remains available for a local pre-maintenance copy,
but it is not a supported off-host format.

## Retention and off-host storage

- The sealed archive is safe to copy off-host: it contains no readable
  database, server seed, TLS key, or blob.
- Keep at least one copy on a different machine from the passphrase (or the
  recipient private key).
- `syna-backup-*` folders are what the GUI's retention pass manages. Manual and
  safety snapshots are never pruned automatically.
- Do not back up the passphrase file or the recipient private key with the
  archive.
- If the passphrase, the archive, or the relay's identity keys are suspected
  compromised, follow [security/key-compromise-runbook.md](security/key-compromise-runbook.md)
  before taking another backup.

## Backup recipients and post-quantum migration (BKP-07)

`age` 1.3+ ships post-quantum recipients (`age1pq1`, ML-KEM-768 + X25519). The
evaluation for Syna:

| Option | Status | Reason |
| --- | --- | --- |
| `age` with PQ recipients | **not shipped** | adds an external binary to the restore path; the relay's restore must work from the relay package alone |
| sealed archive v1 (Argon2id + AES-256-GCM) | **shipped** | classical confidentiality and integrity, self-contained, tested, restorable with `syna-server --restore`; still the default |
| sealed archive v2 with suite `1 = X25519_HKDF_SHA256` | **shipped** | classical HPKE recipient mode, `hpke-rs` 0.7 (already in the lock), self-contained, KAT-tested and drilled |
| sealed archive v2 with a hybrid `X25519+ML-KEM-768` suite | **planned** | needs a reviewed hybrid HPKE suite behind a new suite id; a suite-2 archive is already rejected by this suite-1-only build |

Rules for any future recipient:

1. Never make the only copy of a backup depend on an experimental recipient.
2. Ship the recovery path in the same release as the writing path, and test
   both directions in `scripts/restore-drill.sh`.
3. Version the archive and record the suite id so a reader can refuse an
   unknown recipient instead of guessing. A new suite is a new id, never a
   change to an existing one.
4. Keep a classical recovery path (passphrase or suite 1) until the PQ path has
   survived at least one full release cycle with a successful drill.

Recipient mode is an additional mode, not a replacement: passphrase archives
remain version 1 and restore unchanged, and passphrase mode remains the default
for unattended jobs until key custody has a tested operational story.
