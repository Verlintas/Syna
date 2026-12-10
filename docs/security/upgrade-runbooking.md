# Upgrade runbook: client and relay

Status: operational runbook (DOC-03). The generated
[compatibility checker](../compatibility.html) answers *which pairs are
compatible*; this page answers *in what order to upgrade, and how to roll back*.
It is the operational companion to
[`docs/compatibility.toml`](../compatibility.toml), the `self-hosting` §7
upgrade steps, and [`docs/backup.md`](../backup.md).

The source of truth for version pairs stays `docs/compatibility.toml`; do not
edit this page to describe a pair the checker does not list. Run
`./scripts/check-compatibility.sh` after any change.

## 1. The two orderings

The safe order depends on whether the change is additive or a boundary.

| Situation | Order | Why |
| --- | --- | --- |
| Ordinary release, same prekey/SPK generation | **Relay first, then client** | The relay accepts old clients; new clients then get new relay features. |
| Relay-only release (config, storage, performance) | **Relay first**, clients unchanged | No wire change; see v0.1.6. |
| Client-only release (UI, cadence) | **Client first**, relay unchanged | No relay change; see v0.1.7. |
| A documented generation boundary (currently v0.1.2) | **Both sides together**, after a backup | Legacy and v0.1.2+ differ in SPK-only sessions, prekey/profile refresh, group wakeups, and backup manifests. |
| Future server-gated feature (for example PQ v2 bundles) | **Relay first**, feature off; then client; then enable | The relay must parse/store new material before any client sends it (`PQ-12`). |
| Withdrawn release (v0.1.1) | **Replace both**, do not mix | Published binaries do not match the tag. |

When in doubt, take the pair from the compatibility checker and upgrade both
sides to it rather than reasoning about a mixed pair.

## 2. Before any upgrade

1. Take a fresh hot backup and keep the previous backup
   ([backup.md](../backup.md)).
2. Record the current pair: client version/code, relay version/code, and the
   `build-info.json` of both artifacts.
3. Confirm the target pair is `Compatible` in the checker, and read the target
   release notes for migrations.
4. Keep the previous binary/installer and the previous APK. A rollback needs
   both, not only the data.
5. Note the server ID and TLS fingerprint so a changed identity is obvious
   afterwards.

## 3. Relay-first upgrade

1. Stop the relay (or the Server GUI that supervises it).
2. Replace the binary or install the new GUI package. Keep the old one.
3. Start the relay; SQLite migrations run on open. Watch the startup log for the
   schema and hardware profile.
4. Check `/healthz`, the server ID, and the TLS fingerprint.
5. Smoke-test one send/receive, one attachment, and one group message from an
   existing client before reopening to users.
6. Only then upgrade clients.

Rollback: stop the relay, restore the pre-upgrade binary **and** the backup taken
in §2. Do not copy an old database file over a newer schema; schema downgrades
are rejected by design. If the new relay already migrated the database, the
backup is the rollback path.

## 4. Client-first upgrade

Use this only for a client-only release (for example v0.1.7 against a v0.1.6
relay).

1. Confirm the relay version is unchanged and still supported by the new client
   in the checker.
2. Distribute the new APK; keep the previous APK available.
3. Smoke-test one send/receive and one attachment on a test device first.
4. Watch for key-change or pin warnings on first launch; they indicate a
   different install identity, not a normal upgrade.

Rollback: reinstall the previous APK. The client state schema is forward-only
for the shipped release; if a newer client migrated local state, roll back by
restoring the device backup, not by downgrading in place. Because app backup is
disabled by design, "previous APK + same identity" is only safe when the local
state schema did not change. The release notes state whether it did.

## 5. Generation-boundary upgrade (v0.1.2 and later boundaries)

1. Take a backup with the **old** relay.
2. Stop the relay.
3. Upgrade the relay to the target version, keeping the old binary.
4. Start the relay and verify `/healthz`, server ID, and fingerprint.
5. Upgrade clients to the same generation.
6. Test the specific boundary items: an OPK session, an SPK-only session,
   prekey/profile refresh, a group wakeup, and a backup/restore.
7. Keep the old backup until a restore has been exercised.

Do not leave a legacy/v0.1.2+ mix if you rely on SPK-only sessions, prekey or
profile refresh, group wakeups, or v0.1.2+ backups. OPK sessions alone remain
compatible, which is exactly the partial-compatibility case the checker marks.

## 6. Rollback matrix

| Change | Can you roll back in place? | Correct rollback |
| --- | --- | --- |
| Relay binary, same schema | Yes, swap the binary | Stop, restore the old binary, start |
| Relay binary, new schema | No | Stop, restore the old binary **and** the pre-upgrade backup |
| Client, same state schema | Yes, reinstall the old APK | Reinstall the APK |
| Client, new state schema | No | Restore the device backup; a downgrade cannot read newer state |
| Generation boundary | No mixed pair | Restore both sides and the backup |
| Server identity rotation | Only with the signed old-to-new proof | Follow the rotation proof and explicit user confirmation; a silent pin change is an attack |
| Key compromise | No rollback of exposed material | Follow the incident runbook; rotate keys and notify users out of band |

## 7. What "done" looks like

- Both sides run the pair the checker calls `Compatible`, or a documented
  `Partially compatible` pair is expected and understood.
- `/healthz`, server ID, and TLS fingerprint match the pre-upgrade record.
- One send/receive, one attachment, and one group message succeeded.
- The previous binary, previous APK, and pre-upgrade backup are retained.
- The release notes and `docs/compatibility.toml` describe the pair; the
  generated checker is current (`./scripts/check-compatibility.sh`).

## 8. Known limits of this runbook

- The checker describes wire compatibility, not data-migration compatibility;
  read the release notes for storage changes.
- There is no in-app updater, so the client upgrade is a manual APK install.
- Server identity rotation is never a normal upgrade; see
  [transport.md](../transport.md).
- This runbook does not cover host hardening or disaster recovery; see
  [self-hosting.md](../self-hosting.md) and [backup.md](../backup.md).
