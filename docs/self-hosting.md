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

### systemd example

```ini
[Unit]
Description=Syna relay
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
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ProtectHome=true
ReadWritePaths=/var/lib/syna

[Install]
WantedBy=multi-user.target
```

Then:

```sh
sudo systemctl daemon-reload
sudo systemctl enable --now syna
sudo journalctl -u syna -f
curl --fail --silent https://relay.example.net:8443/healthz
```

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
