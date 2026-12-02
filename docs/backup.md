# Server backup and restore

Syna keeps the relay database, TLS identity, encrypted blob files, and avatar
files on the host. A backup is only useful if **all four** travel together; the
database contains the server signing seed and the TLS directory contains the
private certificate key.

## Hot backup

The server can take a consistent SQLite snapshot while it is running. The
destination must be a new or empty directory.

```sh
SYNA_BACKUP_DIR=/srv/syna-backups/2026-12-01 \
SYNA_DB=/srv/syna/syna.db \
SYNA_TLS=1 SYNA_TLS_DIR=/srv/syna/tls \
SYNA_BLOBS=/srv/syna/blobs \
SYNA_AVATARS=/srv/syna/avatars \
  ./syna-server
```

The process performs `VACUUM INTO`, copies the blob/avatar trees and TLS
directory, writes `backup.json`, applies owner-only permissions, fsyncs the
database and copied files, prints a summary, and exits without starting the
listener. The manifest records the database SHA-256 and file counts.

Backup mode fails closed when:

- the destination is inside the blob, avatar, or TLS source tree;
- TLS is enabled but `tls/key.pem` or `tls/cert.pem` is missing;
- a source contains a symlink or special file;
- the destination is not new/empty or the database is missing.

Missing blob/avatar directories are treated as empty. This is safe for a relay
with no attachments, but the manifest does not prove that every blob referenced
by the database is present; keep the database and all four trees together.

Backups contain the server identity seed and TLS private key. They also snapshot
the `identities.role` owner binding, so restoring an older database rolls server
ownership back to whoever was owner at backup time. If ownership changed after
the backup, coordinate the restored owner with the members out of band before
clients reconnect. This role is the relay owner only; group ownership lives in
each signed group state and follows the same rollback rule.

Store backups with the same access controls as the live server directory;
encrypt them before moving them off the host.

## Restore

1. Stop the relay.
2. Keep the current directory as a rollback copy.
3. Verify `backup.json`'s `database_sha256` against `syna.db`.
4. Replace `syna.db`, `tls/`, `blobs/`, and `avatars/` from the backup.
5. Revoke pre-backup bearer sessions before starting:
   `sqlite3 syna.db "DELETE FROM tokens;"`. This logs every client out once, so
   a stolen pre-backup token cannot be replayed. Review `bans` as well: an older
   database restores the ban list from that point in time and can revive an
   identity banned later.
6. Start the relay with the same paths and check `/healthz`.
7. Verify the server ID and TLS fingerprint match the pre-backup values before
   clients reconnect.

There is no automatic restore command yet; it is a file-level replacement
because the server has no cloud account or recovery service. The Server GUI
**Backup now** action starts this hot-backup mode in a separate short-lived
process while the relay keeps running. An encrypted backup format, scheduling,
retention, and automatic restore remain follow-ups.
