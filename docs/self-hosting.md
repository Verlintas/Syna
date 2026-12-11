# Self-hosting Syna

This is the short operational path for running a Syna relay. It links to the
detailed documents instead of duplicating them. Syna is **pre-release and
unaudited**; do not treat a working relay as a security certification.

## 1. Choose a host and reachability path

You need a host that every Android client can reach over TCP. There is no
built-in NAT traversal, STUN/TURN, rendezvous service, or cloud dependency.

| Situation | Recommended path |
| --- | --- |
| VPS with a public IPv4/IPv6 | Bind the public address and restrict the port with a firewall. |
| Home server behind NAT | VPN overlay (Tailscale/WireGuard) or an L4 TCP tunnel; port forwarding only with a real public address. |
| LAN only | Bind a LAN address; join the phones to the same network/VPN. |
| TLS-terminating HTTP proxy / path prefix | **Not supported.** Android pins the Syna leaf certificate and routes are root-level. |

Read [deployment](deployment.md) and [tunnels](tunnels.md) before exposing a
relay. Keep TLS termination at Syna; a tunnel must forward raw TCP and pass the
WebSocket path `/v1/events`.

## 2. Build or install the relay

From a source checkout:

```sh
cargo build --release -p syna-server
sudo install -m 0755 target/release/syna-server /usr/local/bin/syna-server
```

The Server GUI can produce a native installer containing the relay; see
[Server GUI](server-gui.md). The GUI is a local supervisor, not a remote
administration service. Official macOS DMGs are **unsigned and not notarized**
(no Apple Developer ID); Gatekeeper will warn. Right-click **Open** the app once,
use the documented `xattr` quarantine removal, or build the DMG locally from
source. Windows MSI is unsigned and may show SmartScreen.

Create a dedicated service account and data directory:

```sh
sudo useradd --system --home /var/lib/syna --shell /usr/sbin/nologin syna
sudo install -d -o syna -g syna -m 0700 /var/lib/syna
```

The relay needs write access only to its data directory. TLS keys, the SQLite
database, blobs, avatars, and backups are sensitive; keep them out of world-
readable paths.

## 3. First run and claim

A first start prints a one-time setup code (and a `syna://setup` link when
`SYNA_ADVERTISE_URL` is set). Claim it from the Android client; do not paste the
code into a public channel. Setup codes have a 15-minute TTL and an attempt
lock. See [server](server.md) for ownership and invite details.

Minimal foreground run:

```sh
sudo -u syna env \
  SYNA_BIND=0.0.0.0:8443 \
  SYNA_TLS=1 \
  SYNA_DATA_ROOT=/var/lib/syna \
  SYNA_ADVERTISE_URL=https://relay.example.net:8443 \
  /usr/local/bin/syna-server
```

`SYNA_DATA_ROOT` derives `/var/lib/syna/syna.db`, `/var/lib/syna/tls`,
`/var/lib/syna/blobs`, and `/var/lib/syna/avatars`. An existing deployment can
keep using `SYNA_DB`, `SYNA_TLS_DIR`, `SYNA_BLOBS`, and `SYNA_AVATARS`; each
explicit variable overrides its root-derived default.

`SYNA_ADVERTISE_URL` only controls the printed setup link/QR; it does not change
the listener. The scheme must match TLS (`https` when TLS is on).

### systemd unit

`packaging/syna.service` is the canonical hardened unit. It is quoted below by
`scripts/check-systemd-hardening.sh`, so the copy an operator installs cannot
drift from the file in the repository. Adjust `SYNA_BIND`,
`SYNA_ADVERTISE_URL`, and `RUST_LOG` for the deployment; leave the sandboxing
directives intact unless you understand what each one removes.

<!-- BEGIN packaging/syna.service -->
```ini
[Unit]
Description=Syna relay
Documentation=https://github.com/Verlintas/Syna/blob/main/docs/self-hosting.md
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=syna
Group=syna
WorkingDirectory=/var/lib/syna
Environment=SYNA_BIND=0.0.0.0:8443
Environment=SYNA_TLS=1
Environment=SYNA_DATA_ROOT=/var/lib/syna
Environment=SYNA_ADVERTISE_URL=https://relay.example.net:8443
Environment=RUST_LOG=syna_server=info
ExecStart=/usr/local/bin/syna-server
Restart=on-failure
RestartSec=5

# --- Privilege and filesystem confinement -------------------------------
NoNewPrivileges=true
CapabilityBoundingSet=
AmbientCapabilities=
PrivateTmp=true
PrivateDevices=true
ProtectSystem=strict
ProtectHome=true
ProtectProc=invisible
ProcSubset=pid
ReadWritePaths=/var/lib/syna
RestrictSUIDSGID=true
RestrictRealtime=true
RestrictNamespaces=true
LockPersonality=true
UMask=0077

# --- Kernel and syscall surface ----------------------------------------
# The relay has no JIT and no runtime code generation, so W^X is safe.
MemoryDenyWriteExecute=true
SystemCallArchitectures=native
SystemCallFilter=@system-service
SystemCallFilter=~@mount @swap @obsolete @cpu-emulation @debug @raw-io @reboot @module
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX
# Do not set RestrictFileSystems: operators legitimately run the data root on
# ext4, xfs, btrfs, zfs, or an NFS/overlay mount; a narrow list would brick
# valid deployments. Filesystem confinement is ProtectSystem=strict plus
# ReadWritePaths=/var/lib/syna.

[Install]
WantedBy=multi-user.target
```
<!-- END packaging/syna.service -->

Notes on the sandbox:

- `MemoryDenyWriteExecute=true` is safe because the relay has no JIT and no
  runtime code generation. If a future dependency needs W^X, add a narrowly
  scoped exception rather than dropping the directive.
- `SystemCallFilter=@system-service` plus the `~@...` denials removes mount,
  swap, module, reboot, raw I/O, debug, and CPU-emulation syscalls. Audit denials
  with `journalctl -u syna | grep -i seccomp` for a week before raising the
  filter, not after an outage.
- `CapabilityBoundingSet=` is empty: the relay binds a high port and never needs
  a capability. Binding a port below 1024 requires an explicit exception.
- `RestrictFileSystems` is intentionally not set. Operators run the data root on
  ext4, xfs, btrfs, zfs, or an overlay/NFS mount, and a narrow allow-list would
  turn a valid deployment into a boot failure. Filesystem confinement is
  `ProtectSystem=strict` + `ReadWritePaths=/var/lib/syna`.
- `systemd-analyze security syna.service` should report an exposure level at or
  below 3.0 ("OK"); a regression is a review item, not a silent change.

Then:

```sh
sudo install -m 0644 packaging/syna.service /etc/systemd/system/syna.service
sudo systemctl daemon-reload
sudo systemctl enable --now syna
sudo journalctl -u syna -f
curl --fail --silent https://relay.example.net:8443/healthz
```

### Sealing the server identity seed

The relay's Ed25519 seed lives in `syna.db` (`server_meta.server_seed`). To
protect it from a stolen database file, backup, or VM snapshot, set
`SYNA_SERVER_SEED_PASSPHRASE_FILE` to a passphrase file before the first start
with that setting:

```sh
sudo install -m 0600 -o syna -g syna /dev/null /etc/syna/seed.pass
sudo sh -c 'printf "%s\n" "$(openssl rand -base64 32)" > /etc/syna/seed.pass'
sudo chmod 0600 /etc/syna/seed.pass
```

With the variable set, the relay seals the seed with
Argon2id (64 MiB, t=3, p=1) and AES-256-GCM, verifies the passphrase file is a
regular 0600 file owned by the relay user, and deletes the plaintext copy. On
the next start the same passphrase is required: a missing or wrong passphrase
**fails closed** rather than generating a new identity, because a new seed would
break every client pin. Losing the passphrase loses the relay identity — store
it with the same care as the backup passphrase, and never next to the database.

The same setting also seals the **TLS private key**: a new key is written as
`tls/key.pem.sealed`, an existing `tls/key.pem` is migrated and removed, and a
sealed key with no passphrase configured fails closed instead of regenerating
the certificate (which would break every client pin). The certificate itself is
public and stays in `cert.pem`.

This protects data at rest. It does not protect a running relay (the seed and
key are in memory), and it is not a substitute for volume encryption or an OS
keychain/TPM; those remain the stronger option for unattended starts.

### Disk encryption and key custody

The relay's data directory contains the Ed25519 server identity seed, the TLS
private key, every queued ciphertext, and the SQLite database. A stolen disk is
a stolen relay identity unless the data is encrypted at rest:

- Put `/var/lib/syna` on LUKS2 (Linux), ZFS native encryption, or an equivalent
  full-volume scheme. Prefer a detached header and a TPM2-bound key for
  unattended boot, with a recovery passphrase stored separately.
- Keep the TLS key and database on the encrypted volume; never on a world-
  readable path or a synced folder.
- `UMask=0077` in the unit plus the relay's own 0600/0700 checks keep files
  private, but file permissions are not a substitute for volume encryption.
- Backups must be sealed before they leave the host; see [backup](backup.md)
  and BKP-01. A plaintext backup tree defeats disk encryption.
- Record which host holds which key, and test a restore before you need it.

If `SYNA_TLS=1` and the TLS directory is empty, the relay generates a
self-signed certificate. The client trusts it only through the setup QR/pin or
an explicit first-use confirmation. Losing or replacing the certificate breaks
existing pins; review the client's certificate-rotation flow before changing it.

## 4. Firewall and listener

- Allow only the relay port from the intended networks.
- Do not expose the relay on plaintext HTTP outside loopback.
- The binary accepts an IP literal, not a hostname, for `SYNA_BIND`.
- No `PROXY` protocol or trusted forwarding headers in v1; put a TCP/VPN path in
  front if needed.
- The Android client uses HTTPS and a WebSocket; long-lived connections must not
  be buffered or timed out by an intermediary.

### Disk and host hardening (SRV-07)

The data root holds the SQLite database, blobs, avatars, TLS key/certificate,
and the server identity seed. Treat the whole directory as secret material:

- **Dedicated user, owner-only permissions.** Run as the non-root `syna` service
  account created above; the data root is `0700` and the relay re-applies
  `0600` to the database and TLS key on every start. Never run the relay as
  root after the bind, and never place the data root in a world-readable path.
- **Full-disk encryption.** Enable FDE (LUKS on Linux, FileVault on macOS,
  BitLocker on Windows) for the volume that holds `SYNA_DATA_ROOT`, and for the
  backup destination volume. Host or disk theft must not yield the database,
  blobs, or the TLS/identity keys in cleartext. FDE does not protect a running,
  unlocked host; combine it with the sandboxing below.
- **Firewall.** Default-deny inbound except the relay port from the intended
  networks; accept nothing else on the host. Keep the admin/GUI listener on
  loopback (see [server](server.md) §12).
- **systemd sandboxing.** The concrete `[Service]` unit hardening
  (`SystemCallFilter`, `RestrictAddressFamilies`, `MemoryDenyWriteExecute`,
  empty `CapabilityBoundingSet`, `UMask=0077`, etc.) is tracked as **OPS-09** and
  maintained with the reference unit; keep this page's guidance in sync with
  that unit rather than defining a second copy here.

## 5. Invites, members, and moderation

- The server owner claims the relay; members join with an invite code.
- Group invite links create a **pending join request**. The group owner must
  approve it and complete the KeyPackage/MLS add; a link never bypasses the
  signed group state.
- Server bans and audit entries are owner-visible in Server details/the GUI.
  Banning a group owner is refused so the group cannot become unmanageable.
- Server-owner transfer is signed and audited. Group-owner transfer is a signed
  group event; the outgoing owner becomes an admin. Back up the relay before
  changing ownership so rollback behavior is understood.

## 6. Backups and restore

Use the relay's hot-backup mode rather than copying a live SQLite file. Backups
are encrypted by default and need a passphrase file:

```sh
# Once: a passphrase file the relay user can read, and nobody else.
sudo install -d -m 700 -o syna -g syna /var/lib/syna/secrets
sudo -u syna sh -c 'umask 077; openssl rand -base64 32 > /var/lib/syna/secrets/backup.passphrase'

# Every backup: the relay writes backup.syna-backup, a sealed archive.
sudo -u syna env \
  SYNA_BACKUP_DIR=/var/backups/syna/$(date +%Y%m%d-%H%M%S) \
  SYNA_DATA_ROOT=/var/lib/syna \
  SYNA_TLS=1 \
  SYNA_BACKUP_PASSPHRASE_FILE=/var/lib/syna/secrets/backup.passphrase \
  /usr/local/bin/syna-server
```

The destination holds `backup.syna-backup` (Argon2id + AES-256-GCM, authenticated,
with a per-file manifest hash) and a clear `backup.json` for retention and
pre-restore checks. The archive contains the database, blobs, avatars, and TLS
key/certificate, so it is still sensitive — but it is not readable without the
passphrase. **Keep the passphrase file off the backup host.** A backup without a
passphrase fails closed; there is no silent plaintext off-host backup.

> **SRV-10 / BKP-01.** The relay never moves a plaintext backup off-host on its
> own: writing a plaintext backup tree elsewhere is the operator's explicit
> action, and the encrypted off-host archive (age/Argon2id or envelope
> encryption, separate key, manifest hash) is tracked as **BKP-01**. Do not move
> a plaintext backup tree off the host; it contains the TLS and server identity
> private keys and the full message ciphertext.

Restore is file-level and needs a maintenance window:

1. Stop the relay.
2. Keep the current directory as a rollback copy.
3. Verify and unpack:
   `SYNA_BACKUP_PASSPHRASE_FILE=… syna-server --restore --from <archive> --dir <new-dir>`.
   It checks the manifest MAC, every file hash, the TLS key/cert pairing, the
   server ID, and the layout/schema generations before writing anything.
4. Replace the database, TLS, blobs, and avatars together.
5. Revoke pre-backup sessions (`DELETE FROM tokens;`) and review the restored ban
   list and owner row.
6. Start the relay and check `/healthz`; verify the server ID and TLS fingerprint
   match what clients expect before announcing the restore.

`./scripts/restore-drill.sh` exercises steps 3–6 end to end on a scratch
directory. See [backup and restore](backup.md) for the format, the fail-closed
rules, the plaintext migration path, and the owner/token rollback caveats, and
[key compromise runbook](security/key-compromise-runbook.md) for a lost or
leaked passphrase.

## 7. Upgrades

1. Take a fresh backup.
2. Stop the relay.
3. Replace the binary (or install the new GUI package).
4. Start the relay and watch logs; database migrations run on open.
5. Check `/healthz`, server ID, and TLS fingerprint.
6. Smoke-test one client send/receive and attachment before reopening to users.

Keep the previous binary and backup until the new version has been exercised.
Never roll back the database by copying an old file over a newer schema without
reading the backup/restore notes; schema downgrades are rejected.

## 8. Verification checklist

- [ ] TLS 1.3 only; no plaintext listener outside loopback.
- [ ] Setup code claimed; owner controls confirmed.
- [ ] Invite/join and a member send/receive verified from a second device.
- [ ] Attachment upload/download works and the relay storage quota is understood.
- [ ] `/healthz` responds; logs contain no tokens, plaintext, or endpoint URLs.
- [ ] Encrypted backup created, verified with `--verify`, and restored with
      `./scripts/restore-drill.sh` (or on a spare host).
- [ ] Owner transfer/rollback, ban/unban, and group admin behavior understood.
- [ ] Disk, memory, and backup retention monitored; the host is patched.
- [ ] Users know Syna is unaudited and single-device; losing the phone loses the
      identity.

## 8.1 Self-hosting monitoring with the OPS counters

For a single self-hosted relay, the built-in aggregate counters (OPS-10) are
enough to alert on the failure modes that matter without a full telemetry
stack. Start the relay with `SYNA_OPS_METRICS=1` and scrape only over loopback:

```sh
curl -s http://127.0.0.1:8443/v1/ops/metrics
```

The endpoint returns JSON (see [server.md § 10.1](server.md#101-loopback-operational-counters-ops10)).
It reports only totals and one-minute windows: failed admissions, auth failures,
WebSocket current/total churn, queued envelope count, group-log bytes, disk free
percent, backup age, and certificate-expiry seconds. It never reports an
identity, mailbox/group ID, per-peer message count, or endpoint. Leave
`SYNA_OPS_METRICS` unset to remove the surface entirely (the route answers `404`).

A minimal Prometheus rule set that works against a JSON exporter of this
document (the field names match the keys below) is:

```yaml
groups:
  - name: syna-relay
    rules:
      - alert: SynaAdmissionFlood
        expr: syna_failed_admissions_per_min > 30
        for: 5m
        labels: { severity: warning }
        annotations:
          summary: "Many failed admissions in the last minute"
          description: "Possible invite/setup brute force on the relay; check the firewall and logs."

      - alert: SynaAuthFailureSpike
        expr: syna_auth_failures_per_min > 30
        for: 5m
        labels: { severity: warning }
        annotations:
          summary: "Authentication failure spike"
          description: "A burst of failed logins; verify no credential-stuffing and that tokens are not leaked."

      - alert: SynaDiskLow
        expr: syna_disk_free_percent < 10
        for: 15m
        labels: { severity: critical }
        annotations:
          summary: "Relay storage below 10% free"
          description: "Durable writes will start failing at the watermark; free space or grow the volume."

      - alert: SynaBackupStale
        expr: syna_backup_age_seconds > 90000
        for: 30m
        labels: { severity: warning }
        annotations:
          summary: "No successful backup in over 25 hours"
          description: "Check the backup job and its passphrase file; run ./scripts/restore-drill.sh after fixing."

      - alert: SynaCertExpiringSoon
        expr: syna_certificate_expiry_seconds < 1209600
        for: 1h
        labels: { severity: warning }
        annotations:
          summary: "Relay TLS certificate expires within 14 days"
          description: "Rotate the certificate for the same server identity; clients verify the new fingerprint out of band."

      - alert: SynaWebsocketSaturation
        expr: syna_ws_connections_current > 900
        for: 10m
        labels: { severity: info }
        annotations:
          summary: "Event sockets near the global cap"
          description: "Approaching MAX_WS_CONNECTIONS; a client reconnect loop can look like this."
```

Adapt the metric names to whatever your exporter emits; the counters themselves
are stable and identifier-free.

## 9. Troubleshooting

| Symptom | Check |
| --- | --- |
| Client cannot connect | Listener/firewall, advertised URL, TLS pin, and whether a proxy is terminating TLS. |
| WebSocket disconnects | Idle timeouts/buffering in a tunnel; use raw TCP and allow `/v1/events`. |
| Certificate changed warning | Verify the new fingerprint out of band; only trust a rotation for the same signed server identity. A changed identity must be re-added. |
| `database is locked` / slow writes | Check disk health and free space; do not run two relays on one database. |
| Backup fails | Destination must be new/empty and outside the live data trees; TLS requires both key and certificate. |
| Attachment upload fails | Check disk/quota and the server's 16 MiB legacy cap; large files require the chunk path. |
| Owner cannot reset/leave | Transfer ownership or remove remaining members first; see [groups](groups.md). |
| Push does not arrive | UnifiedPush needs a compatible distributor; without one the foreground WebSocket/REST path is used. This is not a server failure. |

## 10. What this guide does not provide

No automatic updates, no remote administration service, no cloud backup, no
account recovery, and no multi-device linking. The relay is not hardened for
hostile multi-tenant use without an operator-managed egress/firewall policy.
For the trust model and known gaps, read [threat model](threat-model.md),
[transport](transport.md), [M1 status](m1-status.md), and the
[security reviews](reviews/).
