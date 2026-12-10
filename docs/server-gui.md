# Syna Server GUI — Compose Desktop Design

Status: M0 draft. `docs/00-decisions.md` wins. This document covers the desktop server
GUI only; the Android client is separate. The GUI manages the signed server profile and
avatar and displays issuer-signed badges read-only. Avatars are server-visible metadata, not
E2EE; the GUI must say so.

**M1 implementation note.** The shipped GUI is a local supervisor plus a wizard/settings
surface: server binary resolution, database/bind/TLS/blob/avatar directories, advertised
URL, the one-time setup code and QR, logs, process control, and local **Backup now**,
**Restore…**, and scheduled local backups. Backup launches a separate short-lived server
process with `SYNA_BACKUP_DIR` while the relay keeps running. Automatic backups use the same
process on a persisted 1–168 hour schedule while the GUI is open and the relay is RUNNING;
the Backup card shows the enabled state, destination, interval, retention, last/next run, and
last result. The manifest records whether a folder is manual, automatic, or a safety
snapshot; retention prunes only automatic folders. Restore verifies a chosen backup folder (required files, manifest, database
SHA-256/SQLite header, per-file hashes when present, aggregate tree hashes, and parseable
TLS PEM files), requires the relay to be stopped, asks for the typed word `RESTORE`,
writes a raw safety snapshot of every live component that exists (independent of the TLS
switch, relay binary, or SQLite validity), verifies it with the same inspector used for
manual backups, replaces the database, TLS, blob, and avatar paths, and restarts the
relay if it was running. Staged files and directories are fsynced; the restore journal's
`complete` flag is written only after the swaps are durable. The GUI holds a
per-data-directory lock for its lifetime and refuses to start or restore when another
GUI, a recorded relay PID, or a listening endpoint still owns the data. Journals are
versioned and must name only configured live paths and direct `.syna-restore-*` siblings;
orphan copies without a journal are reported, never adopted. Backups are sealed by the relay: the destination holds one
`backup.syna-backup` archive (Argon2id + AES-256-GCM, authenticated) plus the
clear `backup.json`. The GUI never holds the passphrase — it stores only the
path to a mode-0600 passphrase file, passes that path to the child, and redacts
passphrase-, token-, bearer-, and private-key-shaped text from every log line
and backup/restore message. Nothing is ever uploaded. Member invites are created
from the owner client after claim; the GUI does not hold owner credentials. It has no admin API, ACME client,
remote administration, or signed server-profile/avatar/badge editor yet. Its reachability
card documents loopback/public-bind, scheme, and NAT limitations. Later sections describe
the M0 target, not shipped behavior.

## 1. Product goals and non-goals

**Goals.** A GUI-first server for people who are not operators. Install, start a server,
claim it from a phone, and create the first invite without opening a terminal. Windows,
Linux, and macOS. One installer contains the GUI, the Rust server binary, and a bundled
JRE. Calm, modern administration, not a hacker terminal. Accessibility and Chinese/English
localization are requirements. Every GUI capability exists in the headless server and admin
API; the GUI adds supervision, visualization, and safety rails, not hidden powers.

The GUI owns the server-profile editing experience: signed name, avatar, description,
preview, version conflict handling, and audit. It shows issuer-signed badges read-only and
never offers a way to claim, assign, or fabricate one.

**Non-goals.** A chat client, message browsing/search, or any admin view of message content
or attachment plaintext. Editing user avatars or signing user/group profiles. Issuing,
assigning, or altering a server badge.
A fleet manager for many servers. Remote first-run provisioning. Mobile administration.
Kubernetes/HA deployment. Silent firewall changes or silent server upgrades.

## 2. Architecture

### 2.1 Components

Compose Desktop (Kotlin/JVM) draws the UI and supervises a separate Rust `synad` child
process. The GUI does **not** link Rust through JNI and does **not** open SQLite or the blob
directory directly. It is an admin client over the local admin API; the same API is used by
the headless CLI and remote GUI. This keeps crash isolation, one server implementation, and
a clean security boundary.

```
┌──────────────────── Compose Desktop ────────────────────┐
│  Compose UI ── AdminClient ── HTTPS 127.0.0.1:8444      │
│       │                  (local token, TLS)             │
│  Supervisor ── spawn / restart / stop ──┐               │
│  Tray + notifications                    │               │
└──────────────────────────────────────────┼───────────────┘
                                           │ child process
                                    ┌──────▼──────┐
                                    │   synad     │
                                    │ SQLite WAL  │
                                    │ blobs/      │
                                    └─────────────┘
```

The GUI may invoke the bundled `synactl` for offline maintenance (init, restore, backup
verification) after explicit confirmation, but normal administration goes through the
admin API. It never parses the database.

### 2.2 Process supervision

States shown in the UI: `Stopped`, `Starting`, `Running`, `Degraded`, `Unclaimed`,
`CrashLoop`, `Attached`, `Remote`, `Updating`.

- Start: spawn `synad --data-dir <dir> --config <file>`; poll `/readyz` and admin status
  for up to 30 s. Show a determinate startup panel, not a frozen window.
- Crash: restart with backoff 1, 2, 5, 15, 30 s. If five crashes occur in ten minutes,
  enter `CrashLoop`, stop restarting, and show the last redacted log lines plus an export
  diagnostics button. Migration and port-conflict errors do not retry blindly.
- Stop: SIGTERM, wait 15 s, then kill. On Windows, place the child in a Job Object so it
  cannot outlive the GUI; on POSIX use a process group, a supervisor pipe, or a parent-death
  signal so the child exits if the GUI dies.
- Single instance: a lock file plus a local admin probe. A second launch focuses the
  existing window instead of starting a second server. A port conflict offers "change
  port" or "attach to the running server".
- Close window vs Quit: closing hides to the tray and keeps the server running; Quit
  prompts and stops the supervised server. Autostart launches minimized to tray.
- Attach mode: if a server is already running (for example a system service), the GUI
  attaches with the local admin token and disables start/stop controls. Remote mode
  connects to a VPS and never supervises a process.

The GUI reads `admin.token` from the data directory (`0600`; Windows ACL restricted to the
current user) and sends it only over loopback TLS. It is never passed on the command line,
shown in the UI, or written to logs. Local admin TLS also pins the server identity; loopback
alone is not treated as authentication. Remote admin private keys live in the OS keychain
(Windows Credential Manager, macOS Keychain, libsecret), not in a plain file.

### 2.3 Data, logs, and updates

The GUI-managed data directory is per-user (see table). The GUI keeps its own preferences
(window size, language, local labels) beside the server data; it does not duplicate server
state. Logs are the child's stdout/stderr, kept in a bounded in-memory ring and a rotating
file. The Logs screen tails the redacted admin log endpoint; "Export diagnostics" creates a
zip with the manifest, version, recent redacted logs, and disk/health summary. No message
content, tokens, identity seeds, display/group/server names, avatar bytes, profile
documents, or badge attestation bytes are included by default.

| OS | GUI data | Logs |
|---|---|---|
| Windows | `%LOCALAPPDATA%\Syna` | `%LOCALAPPDATA%\Syna\logs\` |
| macOS | `~/Library/Application Support/Syna` | `~/Library/Logs/Syna/` |
| Linux | `$XDG_DATA_HOME/syna` or `~/.local/share/syna` | `~/.local/state/syna/logs/` |

Updates are delivered with a signed manifest (Ed25519), version, SHA-256, minimum OS, and
rollout channel. The GUI downloads, verifies, creates a backup, stops the server, installs,
runs migrations, waits for `/readyz`, and rolls back on failure. Security updates may
download automatically but never install without a visible restart prompt.

## 3. First-run wizard

Entry offers: **Set up a new server**, **Connect to an existing server**, **Restore from
backup** (offline maintenance). Existing data directories are detected and offered for
resume; a running local server is attached rather than duplicated. If the server was
initialized with `admin_pubkeys`, the wizard still shows seven steps but replaces the setup
code and claim stages with the configured admin keys instead of a claimable code.

The wizard has exactly seven steps: (1) welcome/language, (2) data folder, (3) network,
(4) TLS, (5) start and setup code, (6) owner claim, (7) first invite and connection test.
Completion is not an eighth step. The setup code screen is step 5; the owner-claim result is
step 6; the invite/connection-test screen is step 7.

### 3.1 Network step

```
┌────────────────────────────────────────────────────────────┐
│ Syna Server                                    Step 3 of 7 │
│ ●──●──●──○──○──○──○                                        │
├────────────────────────────────────────────────────────────┤
│ Where should this server listen?                           │
│                                                            │
│ ( ) This computer only    127.0.0.1:8443    safest         │
│ (•) My local network      192.168.1.20:8443  recommended   │
│ ( ) The public internet   0.0.0.0:8443      needs firewall │
│                                                            │
│ Server name [ Syna Home        ]  9/10                     │
│ Port        [ 8443 ]                                       │
│ Detected: 192.168.1.20, 2001:db8::20                       │
│ ⚠ Public mode needs a firewall and a trusted network.      │
│                                      [ Back ] [ Continue ] │
└────────────────────────────────────────────────────────────┘
```

The wizard never silently binds `0.0.0.0`. It shows the exact bind address, detected LAN
addresses, and a firewall checklist. If the port is busy, it offers another port and
updates the invite URL preview. App-layer fingerprint pinning is mandatory. Hostname-valid
certificates (ACME or operator-supplied) are recommended where practical; self-signed is
acceptable only with pinning and is the simplest LAN default. ACME explains the 443/80
reachability requirement. Custom certificates are an advanced option with a file picker
and validation; SPKI pinning is optional.

The server name is 1–10 Unicode scalar values, NFC, with no control characters or bidi
overrides. The wizard shows a live `n/10` counter, rejects overflow instead of silently
truncating, and creates signed profile version 1. The avatar and description are optional at
init and are edited on the **Server profile** page after setup; the name remains editable
there. Chats rows ellipsize the name, while Server Home shows the full value.

### 3.2 Setup code and owner claim (steps 5–6)

The local GUI already has admin access through the per-install token; these steps bind the
human owner identity, not a password or email address. The first server uses the phone's
onboarding identity; later servers reuse that same identity by default, with isolated
contacts, groups, messages, sessions, and unread state per server.

```
┌────────────────────────────────────────────────────────────┐
│ Setup code                                     Step 5 of 7 │
├────────────────────────────────────────────────────────────┤
│ Open Syna on your phone and scan this code.                │
│                                                            │
│   ┌──────────────────┐     Setup code                      │
│   │ █▀▀▀▀▀█ ▄▀█ █▀▀▀▀ │     K7QM3-XPD9R                    │
│   │ █ ███ █ ▀▄▀ █ ███ │     ⏱ 12:41 remaining              │
│   │ █▄▄▄▄▄█ █▀█ █▄▄▄▄ │     [ Copy ]  [ Regenerate ]       │
│   └──────────────────┘                                     │
│                                                            │
│ Address     https://192.168.1.20:8443                      │
│ Fingerprint 7F3A9-1C2B8-E55D1-4A6C3-9E0F2-7B8C            │
│             (copy)                                         │
│ ⚠ Anyone with this code can become the owner.              │
│ ⚠ Expires in 15 minutes and works once.                    │
│ Waiting for your phone…                                    │
└────────────────────────────────────────────────────────────┘
```

- The code is displayed large, monospace, grouped `XXXXX-XXXXX`, and selectable; the QR
  encodes `syna://setup?v=1&h=<url>&fp=<fingerprint>&c=<code>`. **M1 implementation note:** the shipped QR/link format is
`syna://setup?url=<urlencoded-base-url>&code=<code>&mode=setup|invite&fp=<tls-cert-sha256-hex>`.
The `fp` value is the SHA-256 of the TLS leaf certificate, not the 16-byte Syna server
identity fingerprint. See `server/AVATARS.md` and `android/app/src/main/java/com/syna/app/data/SetupLink.kt`. A screen-reader label
  reads the code character by character. The countdown is text plus a ring, never
  color-only. Fingerprints always render as Crockford base32 groups of five, never hex.
- **Copy** and **Regenerate** are keyboard reachable. Regenerate invalidates the old code
  immediately and resets the countdown; a confirmation explains that the previously shown
  code stops working.
- Warnings are plain: anyone with the code can become owner; it expires; it works once; do
  not show it on a shared screen or stream. The GUI asks the operator to complete setup
  before exposing the server to the internet.
- **Android claim (`ONB-04`/`SRV-00`).** On the phone, the QR opens
  `syna://setup?v=1&h=…&fp=…&c=…`. Syna verifies the fingerprint against `GET /v1/server`,
  shows the server identity and the onboarding identity that will become owner, and asks for
  explicit confirmation before `POST /v1/setup`. A setup code is never accepted by the normal join screen or an invite
  flow. If the camera/QR path is unavailable, the operator can read the code and URL; the
  client still verifies the fingerprint out of band.
- **Step 6 — owner claim.** The wizard polls admin status every two seconds. On claim it
  shows the owner's display name (signed metadata), Syna ID, device ID, and timestamp;
  disables the code; writes an audit entry; and offers the first invite. If the code
  expires, it shows "Expired" and a Regenerate button. If someone else claimed it, it
  explains that an invite is now needed.
- **Break-glass.** If an accidental or malicious claim locks out the host, a local-only
  **Reset owner** / **Unclaim** action is available under Settings → Advanced (and via
  `synactl break-glass`). It requires local admin/filesystem access, typed confirmation,
  and writes an audit entry. It clears the owner binding or returns the server to
  unclaimed mode, revokes sessions, and cannot decrypt messages, blobs, or keys.

### 3.3 First invite and connection test (step 7)

```
┌────────────────────────────────────────────────────────────┐
│ Create invite                                  Step 7 of 7 │
├────────────────────────────────────────────────────────────┤
│ Role Member      Expires [ 7 days ▾ ]      Uses 1          │
│ ┌──────────────────┐  syna://invite?v=1&h=...              │
│ │ QR               │  [ Copy link ]  [ Save QR ]           │
│ └──────────────────┘                                       │
│ ⚠ Anyone with this link can join once.                     │
│ ⚠ Shown only now; revoke and recreate if lost.             │
│                                             [ Done ]       │
└────────────────────────────────────────────────────────────┘
```

Invite role is member-only in v1; the code is 10 Crockford characters, expires after 7 days,
and `max_uses` is fixed at 1. The link carries only URL, fingerprint, invite ID, and code
(`syna://invite?v=1&h=…&fp=…&i=…&c=…`). The code/link is shown once; the server stores only
a hash, so the GUI cannot re-display it later. The operator can revoke and recreate. The
connection test checks local health, the HTTPS `GET /v1/server` identity proof (server_pub,
server_id, fingerprint, signature), TLS handshake, admin auth, and port listening, then shows
step-by-step phone instructions and the LAN/public URL. It does not need a client WebSocket.
The GUI cannot prove external reachability from the phone's network; it says so and offers a
"Test again" button. NAT, port forwarding, IPv6, and reverse-proxy notes are inline. A setup
code is never accepted here; this screen creates a normal member invite.

## 4. Dashboard

```
┌──────────────────────────────────────────────────────────────────────┐
│ (S) Syna Home [Gold] ● Running v0.1.0 7F3A9-… [Backup] [+Invite]     │
├──────────────┬───────────────────────────────────────────────────────┤
│ Overview   ● │ Overview                                              │
│ Profile      │ ┌────────────┐ ┌────────────┐ ┌────────────┐          │
│ Invites   3  │ │ Members 12 │ │ Groups   3 │ │ Envelopes  │          │
│ Members  12  │ │ Devices 12 │ │ Active  2  │ │ 24h   312  │          │
│ Bans      0  │ └────────────┘ └────────────┘ └────────────┘          │
│ Groups    3  │ Counts are metadata, not message content.             │
│ Storage      │ Queued 47 · Storage 1.2 GB                            │
│ Logs         │ Alerts                                                │
│ Backup       │ ⚠ Last backup 9 days ago          [ Back up now ]     │
│ Settings     │ ⚠ TLS certificate expires in 21 days                  │
│ Updates      │ ✓ Disk 38% used                                       │
│              │ Recent admin activity                                 │
│              │ 10:42 Invite created   you (local)                    │
│              │ 10:39 Member banned    7F3A9-1C2B8…                  │
│              │ [ Invite someone ] [ Open logs ] [ Run backup ]       │
└──────────────┴───────────────────────────────────────────────────────┘
```

Navigation: Overview, Profile, Invites, Members, Bans, Groups, Storage, Logs, Backup,
Settings, Updates. Reports are a sub-tab under Bans. The top bar shows the server avatar,
name (max 10 scalar values, ellipsized if needed), gold/blue/no badge, state, version, and
fingerprint prefix in Crockford groups of five, plus the two primary actions. A state pill
distinguishes Running, Degraded, Unclaimed, CrashLoop, Attached, and Remote. Badges are
read-only and always paired with a text label, never color alone.

**Overview.** Status/uptime/version; member and device counts; active invites; groups;
queued envelopes; storage used; avatar storage; alerts for backup age, disk >80%,
certificate expiry, update availability, crash loop, and clock skew. The server identity
card shows avatar, name, `srv:` ID, fingerprint, profile version, and badge. Recent admin
activity is audit metadata, not message activity. No graph of who talks to whom. Any
"messages" or "envelopes" count is an envelope/metadata count, never a content count; label
it as such.

**Server profile.** Reachable from the navigation and the server identity card. Local admin
and remote owner/admin may edit; other roles see it read-only. The page has:

```
┌────────────────────────────────────────────────────────────┐
│ Server profile                                             │
├────────────────────────────────────────────────────────────┤
│ (S) [ Change avatar ] [ Remove ]                           │
│     JPEG/PNG/WebP · square · 64–4096 px · max 2 MiB        │
│                                                            │
│ Name        [ Syna Home        ]  9/10                     │
│ Description [ Optional, shown on Server Home             ] │
│             [                                            ] │
│                                                            │
│ srv:xxxxx-xxxxx-…   Fingerprint xxxxx-xxxxx-…              │
│ Badge  [ Gold · Developer server ]  read-only              │
│                                                            │
│ Preview  (S) Syna Home [Gold]  ·  Server Home card         │
│                                                            │
│ Last edited by you (local) · v7 · 2026-11-30 10:42         │
│                                      [ Cancel ] [ Save ]   │
└────────────────────────────────────────────────────────────┘
```

- **Avatar.** File picker accepts JPEG/PNG/WebP up to 2 MiB, square crop with zoom and
  keyboard nudging, 64–4096 px output, local preview before upload. The GUI re-encodes the
  crop to a square image and strips metadata; the server validates the uploaded bytes. The
  server avatar is shown in the header and dashboard; a generated server monogram is the
  fallback. The GUI verifies the fetched image hash against the signed profile before
  display. Avatar images are server-visible metadata, not E2EE; the page says so and warns
  that owners/admins and the host can see them.
- **Name and description.** Name is 1–10 Unicode scalar values with a live `n/10` counter
  (count scalars, not UTF-16 units); overflow is rejected with inline copy, not silently
  truncated. Description is optional, 0–500 scalar values / 2,000 UTF-8 bytes, plain text
  with no bidi overrides; links are not auto-linked. The preview shows the client chip/row
  treatment (name ellipsized) and the Server Home card (full name) before saving.
- **Save semantics.** Save validates name/description locally, uploads a new avatar via
  `POST /v1/admin/avatars` if changed, then calls `PUT /v1/admin/server/profile` with name,
  description, avatar ID, and `expected_version`; the server signs the new profile,
  increments `profile_version`, and audits the old/new name, description hash, avatar hash,
  actor, version, and source. A stale version returns `409 profile_conflict`; the GUI
  reloads, shows the remote change, and asks before overwriting. Unsaved changes trigger a
  discard confirmation. A failed profile save leaves an uploaded but unreferenced avatar to
  be GC'd; the page explains this only in Details.
- **Identity and badges.** `srv:` ID, fingerprint, and profile version are read-only,
  copyable, and rendered in Crockford groups of five. Gold/blue/no-badge is a read-only
  attestation display; the compact chip shows gold over blue, and the details may list all
  valid attestations. The page states that clients verify pinned issuer keys, the server
  cannot self-issue, and verification criteria are TBD. An invalid, expired, removed, or
  unknown-issuer attestation shows a warning and does not count as a gold/blue badge; a
  separate valid attestation still displays its own kind. Badge files are installed only
  from Settings → Advanced (local-only file picker or `synactl badge install`) after
  validation and audit; there is no "verify my server" or "request badge" action in v1. The
  owner/admin list is not editable here; it is managed with admin keys under Settings.
- **Motion and accessibility.** Avatar preview crossfades/scales over 160–200 ms; badge
  changes take 120 ms; reduced-motion disables both. Security warnings (invalid badge,
  fingerprint mismatch) appear immediately with no entrance animation. Every avatar has a
  text alternative; the counter, crop handles, save state, and badge status are announced;
  focus order is avatar → name → description → preview → save, and 200% zoom does not clip
  primary actions.

**Invites.** Table of invite ID, creator, created, expires, uses/max, status. Create opens
the modal above; revoke is immediate. Empty state explains invite-only admission and offers
create.

**Members.** Avatar where available (generated monogram fallback), display name (signed
metadata), Syna ID (short, copyable), status, device count, joined, last seen, group count.
Actions: ban/unban, revoke sessions, view groups, view audit. Avatars are server-visible
metadata fetched through the admin API; they are not E2EE and are never used as identity.
The server stores signed display names as metadata and the admin member list is the only
server-wide directory; ordinary users see only a member count and server metadata in Server
Home. Group members see only their own group's roster. Names are not unique and
not an identity; the Syna ID remains the authoritative identifier. Account deletion is
client-initiated (SET-12/SRV-10 copy: permanent, no recovery, contacts see an unavailable/new
identity); the admin list shows only the resulting tombstone metadata. Destructive actions
require confirmation.

**Bans.** Display name (metadata), Syna ID, reason, actor, time; unban. A note states that
banning stops future delivery and revokes sessions but cannot erase messages already on
recipients' devices.

**Groups.** Group avatar where available (generated group glyph fallback), group name
(signed metadata), group ID, member count, profile version, epoch, state, created. Names are
metadata, not verification; they are not unique. The hard cap is 100 members, but the server
may be configured lower; show the effective cap. Archive stops activity; delete removes
server metadata and retires the group avatar after a grace period, and never deletes client
history. Server-owner only for delete metadata. Admins can preview a group avatar in the report view, but whether an admin
may clear a group avatar is an open question; owner/admins may replace it through the group
profile in a client.

**Storage.** Database size, E2EE blob usage, avatar image count/bytes (separate from the
blob quota), free disk, per-identity blob quota summary, pending uploads, backup size, GC
button. No attachment file names or content. Avatar images are server-visible metadata and
may be previewed; they are included in backups and GC'd after the 30-day retirement grace.
Warn before GC.

**Logs.** Live tail, level filter, text search, pause, export diagnostics. Lines are
redacted by the server; the GUI does not fetch ciphertext or tokens. A banner explains logs
contain metadata and may include truncated IDs. Display/group/server names, avatar image
bytes/paths, and badge attestation bytes are not logged by default and are not shown in the
log tail. Profile edits and badge installs appear as audit entries with hashes/versions,
never image bytes or descriptions.

**Backup.** Last/next backup, destination, size, verification status; create now with a
passphrase or generated recovery key (shown once, copy/print guidance); progress and
failure details. Backups include E2EE blobs, avatar images, signed server/group profiles,
and badge attestations; avatars are server-visible metadata, not E2EE. Backups exclude live
bearer, session, and setup tokens. Restore is offline: the GUI stops the server, enters
maintenance mode, runs `synactl restore`, and requires typed confirmation plus a pre-restore
copy. Restore revokes sessions and rotates tokens; warn that it can resurrect
ciphertext/metadata deleted after the backup, restore an older profile version, or restore
a replaced avatar/badge attestation.

**M1 restore implementation note.** The shipped Backup card on Overview verifies a chosen folder
read-only: `backup.json`, `syna.db`, `tls/key.pem` and `tls/cert.pem` when the manifest
declares TLS, file counts, and the database SHA-256. Restore refuses overlapping source and
live paths, requires the supervised relay to be stopped (the UI offers to stop and continue,
then restarts it), requires the typed word `RESTORE`, and writes a timestamped safety
backup beside the live database before replacing anything. The live database is copied to a
temporary file and moved atomically; TLS, blob, and avatar trees are staged and swapped
with owner-only permissions. The backup source is never written to. Unlike the target above,
this is a file-level restore: it does not run `synactl`, revoke sessions or tokens, rotate
keys, or verify avatar hashes, and the safety backup is not passphrase-encrypted. A failure
partway through can leave the database restored while some trees are not; the pre-restore
safety backup is the rollback path.

**M1 automatic-backup implementation note.** The Backup card configures automatic local
backups with a start/stop switch, a destination parent folder (native directory chooser),
an interval of 1–168 hours with 12-hour, daily, and weekly presets, and retention of the
newest 1–30 backups. The schedule is stored in `server-gui.json` with the last run, next run,
last outcome, and last message, and it is disabled by default. A scheduler ticks every 20
seconds; it runs `ServerSupervisor.backup` only when the GUI is running, the supervised relay
is `RUNNING`, the persisted next-run instant is due, and no manual or automatic backup is in
flight. When a backup is disabled, has no destination, or has never been scheduled, it does
not run immediately: the first run is one full interval after the schedule is saved or
discovered. A due schedule waits for the relay rather than being discarded. Failures are
recorded and shown on the card and in the log; they do not stop the relay, and the next run is
still scheduled. Retention runs only after a successful backup and only inside the configured
destination parent. It deletes direct child directories whose name exactly matches
`syna-backup-yyyyMMdd-HHmmss` and that contain a `backup.json` manifest; symlinks, partial
folders, unrelated names, and everything outside the parent are left alone. Automatic backups
are local, unencrypted, and may contain the TLS private key and identity seed. They are not
uploaded, and closing the GUI stops the schedule; this is not a service or autostart.

**M1 accessibility implementation note.** The Compose UI sets a semantics heading on the
screen title and on the major section titles: Overview, Logs, Settings, Server status,
Pairing, Local server, Public reachability, Security boundary, Backup, Automatic backups,
Restore, Server output, Problems, Execution, Binary detection, Storage & network, GUI
configuration, Live output, and each wizard step. Changing status text is a polite live
region so it is announced without interrupting the screen reader: manual and automatic
backup running, completed, or failed; scheduler waiting, last result, next run, and
scheduler/retention/destination errors; restore verification, progress, completion, and
failure; process and configuration errors; and save confirmations. Every `Switch` carries
an explicit accessible name because its visible label is a sibling `Text` (**Enable
automatic backups**, **Enable TLS 1.3**, **Auto-scroll logs**), and text fields retain
their Material label and supporting text. Ambiguous or compact controls carry content
descriptions: copy buttons identify their field, the destination and restore folder
choosers name their purpose, restore cancel/close name the restore flow, stop/restart name
the server, and dismiss names the notice. The decorative Syna mark is hidden from
assistive technology, the QR image has a text alternative, the interval presets are a
selectable radio group, and compact click targets (choice chips, copy/reveal actions,
sidebar tabs) are at least 44 dp high without changing typography. The inline restore
confirmation exposes a pane title, and its cancel and close actions are labelled. M1 has
no Compose modal dialogs or bottom sheets; the folder pickers are native OS dialogs with
their own dialog semantics.

**M1 localization implementation note.** `ui/UiStrings.kt` holds a typed
`StringKey` catalogue with English and Simplified Chinese resources, indexed
`%n$s`/`%n$d` templates, and English fallback for a missing entry. The persisted
`LanguagePreference` (`SYSTEM`, `ENGLISH`, `SIMPLIFIED_CHINESE`) is stored as
`language` in `server-gui.json` (config schema 4); `SYSTEM` maps any `zh` locale
to Simplified Chinese and otherwise uses English. Settings → Language updates the
preference immediately. `SynaApp` provides the selected bundle through
`LocalUiStrings`, so screen titles, process status and actions, logs, settings,
backup/restore and automatic-backup copy, wizard steps, notices, QR
alternatives, native folder-chooser titles, and every `contentDescription` or
pane title recompose without restarting the supervised server or changing
backup/restore scheduling. Backup timestamps and uptime strings use the selected
locale. Third-party server stdout/tracing lines, raw process/exception and config
validation details, backup-manifest diagnostics, and OS-provided dialog text
remain in their source language; their headings, status labels, and surrounding
guidance are localized.
Tests cover key completeness in both languages, English fallback, system-locale
resolution, format templates, and config round-trip/default behavior.

**M1 contrast and focus note.** Small-text tokens are measured on both `Surface`
(`#1B1715`) and `Background` (`#12100F`): `Text` is 15.3:1 / 16.3:1, `Muted` 6.5:1 /
6.9:1, and `Faint` is now `#95887F` at 5.2:1 / 5.5:1 (4.7:1 on `SurfaceRaised`), passing
WCAG AA while staying dimmer than `Muted` so metadata hierarchy is preserved. Status
continues to pair color with a text label (`Stopped`, `Running`, `Needs attention`) and
selected chips add a dot, so state is not color-only. Custom selectable controls (sidebar
tabs, choice chips, copy/reveal and other small actions) draw a 2 dp `FocusRing`
(`#5AA9FF`, 7.3:1 on `Surface`) inset 2 dp, driven by `onFocusChanged`; the ring is
distinct from Coral selection and Gold warnings. When a restore folder verifies, the
confirmation scrolls into view through `BringIntoViewRequester` without moving keyboard
focus; the visible **Focus RESTORE field** action moves focus to the typed confirmation
on request, so auto-focus cannot steal input focus. The interval preset row wraps with
`FlowRow`, and `DetailRow` stacks its label above the value when the font scale is 1.3x or
higher or the card is narrower than 320 dp; the automatic-backup interval and retention
fields stack under the same rule, so large text is not clipped. A unit test guards the
`Faint` and focus-ring contrast floors. Remaining gaps: semantics reach the
platform desktop accessibility bridge (VoiceOver/Narrator/Orca) but there is no Android
TalkBack surface, and there is still no automated semantics or keyboard-interaction test
in the build; focus and large-text behavior need manual checks on each OS.

**Settings.** Link to Server profile (name/avatar/description live there), bind
address/port, TLS mode/certificate, invite-only, retention, rate limits, optional proof of
work, remote admin, admin keys, backup schedule, language/theme, autostart. Items that need
a restart are labeled; changing bind/TLS shows a connectivity warning and a rollback timer.
Owner-only settings are disabled for remote admins, not merely hidden. Settings → Advanced
includes the local-only, audited **Reset owner** / **Unclaim** break-glass actions and
**Install badge attestation** / **Remove local attestation** (file picker; never a
self-issue control). Badge installation is unavailable remotely and to remote admins.

**Updates.** Current/latest version, channel, check, changelog link, signature status,
install. Install always offers a backup and shows the stop/migrate/health sequence. Headless
instructions are shown for operators who manage the server elsewhere.

**Permissions and destructive actions.** The local-versus-remote matrix in `server.md` §8 is
normative. Local GUI with the local token is owner-equivalent because filesystem access
already controls the host; it can do everything except read messages. Remote owner gets
day-to-day operations but not backup create/download/restore, identity rotation, admin-key
changes, network/TLS changes, or badge installation. Remote admin gets invites, members,
bans, groups, reports, storage, logs, audit reads, and server-profile edits per the normative
matrix. Both see display/group/server names and avatars only as metadata. Badges are
read-only in every role; no GUI path signs, assigns, or edits an attestation. Destructive actions
(ban, revoke all sessions, delete group metadata, rotate identity, restore, reset owner,
unclaim, delete server data) require a typed server name or `DELETE`, explain the
consequence, optionally create a backup, and are audited. The GUI never offers "view
messages" because the admin API has no such endpoint.

## 5. Remote administration

A remote GUI connects to a VPS running `synad` with the same admin API. Only one server
connection is active at a time in v1; switching profiles reconnects. Scope:

- Enable remote admin locally: Settings → Remote access, bind `0.0.0.0:8444` (or a VPN
  interface), confirm TLS/fingerprint, add an admin public key. Prefer WireGuard/Tailscale
  or an IP allowlist; exposing 8444 to the internet increases the attack surface.
- Connect: URL, full fingerprint in Crockford base32 groups of five (paste or QR), admin
  key from the OS keychain. The GUI pins the fingerprint and rejects mismatch before sending
  a signature. Requests are Ed25519-signed over canonical CBOR
  `{version, method, path_and_query, timestamp, nonce, body_sha256, key_id}`, bound to
  `server_id`, with normalized path/query, ±300 s skew, and a nonce cache, as specified in
  `server.md` §4/§8.
- Remote admins cannot add/remove admins, change admin keys, create/download/restore
  backups, rotate identity, change network/TLS, or enable remote admin. Those remain
  local-only. Remote first-run provisioning is out of scope: the admin key must be enrolled
  locally, via config, or via break-glass before the first remote connection.
- Remote admin screens show display/group/server names, avatars, signed profiles, and badge
  attestations as metadata, never message content, ciphertext, or E2EE blob bytes. Avatar
  images are server-visible metadata, not grant-protected attachments. Offline behavior:
  read-only cached counts are allowed for a short grace period, but mutations require a live
  authenticated connection. No admin private key is exported by the GUI; a lost key is
  replaced by another admin or locally.

## 6. Packaging and platform behavior

### 6.1 M1 implementation note: native packaging

The current Gradle build uses Compose Desktop `nativeDistributions` to package only the
host format: DMG on macOS, MSI on Windows, and deb on Linux. It sets `packageName` to
`Syna Server`, `packageVersion` from the project version, vendor `Syna`, a short
description, and the copyright line. Cross-platform packaging is not attempted because
it requires the other platform's `jpackage` toolchain.

The bundled JRE starts from Compose's defaults (`java.base`, `java.desktop`, `java.logging`,
`jdk.crypto.ec`) and adds the modules reported by `./gradlew suggestRuntimeModules`:
`java.instrument`, `java.net.http`, and `jdk.unsupported`. These cover Compose/Skiko,
kotlinx.serialization/coroutines, the JDK HTTP client used by reachability checks, and ZXing.

Prerequisites: JDK 17 with `jpackage`, the Rust toolchain, and the host packaging tools
(Xcode Command Line Tools/`hdiutil` on macOS, WiX Toolset 3.x on Windows, `dpkg-deb` and
`fakeroot` on Linux). The `Server GUI release` GitHub workflow is configured to build all three formats on
native runners on `v*` tags or manual dispatch, installs WiX/fakeroot, runs the
Release packaging tasks and `verifyReleaseArtifacts`, and uploads the
DMG/MSI/DEB with SHA-256 checksums. The workflow does not sign or notarize; that
is the v1 Community policy (see the signing caveats below). Build and package
from a clean checkout:

```sh
cargo build --release --locked -p syna-server

cd server-gui
./gradlew test
./gradlew build
./gradlew packageReleaseDistributionForCurrentOS
# Equivalent host task: packageReleaseDmg, packageReleaseMsi, or packageReleaseDeb
./gradlew verifyReleaseArtifacts
```

`SYNA_SERVER_BINARY` overrides `target/release/syna-server`; a relative value is resolved
from the repository root. The `prepareBundledServerBinary` task copies the relay to
`build/generated/bundled-app-resources/common/syna-server` (Compose's shared resource
subdirectory), and that parent directory is wired to `appResourcesRootDir`. The app-image,
installer, and run tasks for both debug and Release builds depend on it, and it is
ordered before `prepareAppResources` in those graphs, so a missing binary fails packaging
with an actionable message rather than producing an app that cannot start the relay.
Plain `run` does not stage it. The task sets the executable bit on Unix; because
`jpackage` drops the mode when copying app content, `ensureBundledServerExecutable` restores
it in the app image before installers and the smoke check run; the shared fixer handles
both `main/app` and `main-release/app`. No binary, database, TLS key, GUI config,
backup, or token is written into `src/` or committed.

Inside the app image the relay is at `Contents/app/resources/syna-server` on macOS and
`lib/app/resources/syna-server` (`.exe` on Windows) on Linux/Windows. `ServerBinaryResolver`
checks the `compose.application.resources.dir` system property, then application class and
`jpackage.app-path` fallbacks, before falling back to a repository build. Its full order is:
configured path, `SYNA_SERVER_BIN`, bundled app resources, `<repo>/target/debug/syna-server`,
then `<repo>/target/release/syna-server`.

Artifacts are under `build/compose/binaries/main-release/`:

| Host | App image | Installer |
|---|---|---|
| macOS | `app/Syna Server.app` | `dmg/Syna Server-1.1.2.dmg` |
| Windows | `app/Syna Server/` | `msi/Syna Server-0.1.2.msi` |
| Linux | `app/Syna Server/` | `deb/syna-server-gui_0.1.2_amd64.deb` |

The debug tasks `packageDmg`, `packageMsi`, and `packageDeb` write under
`build/compose/binaries/main/` and are for development only; release artifacts
must be produced with `packageReleaseDmg`, `packageReleaseMsi`, or
`packageReleaseDeb`.

`project.version` supplies the version from `server/version.properties`. jpackage
rejects macOS app/DMG versions with major
zero, so the macOS short version maps `0.1.2` to `1.1.2` (the DMG build version
is `syna.server.versionCode`); Windows and Linux keep `0.1.2`.

`verifyReleaseArtifacts` depends on `createReleaseDistributable` and
`ensureBundledServerExecutable` and inspects the Release app image under
`build/compose/binaries/main-release/app` for a jar containing
`dev/syna/servergui/MainKt.class`, the bundled relay with its executable bit,
every required runtime module, and the absence of `syna.db`, `server-gui.json`,
`admin.token`, `key.pem`, `backup.json`, and R8 mapping files. It writes
`build/reports/server-gui/release-artifacts.txt`.

These are v1 Community packages: unsigned, or carrying only the ad-hoc signature
`jpackage` may apply. No Apple Developer ID, notarization, Authenticode
certificate, hosted package repository, or paid external audit is required to
publish them. M1 has no auto-update, OS service installation, tray icon, or
autostart. Closing the GUI stops the supervised relay, and uninstalling leaves
per-user data alone. The tray, updater, service, and signed-channel behavior
below remains target work, not current behavior.

### 6.2 v1 Community signing and Gatekeeper

**macOS.** The DMG and app are not Developer ID signed and not notarized. A
downloaded build is quarantined by macOS, so the first launch shows a message
such as "Apple could not verify 'Syna Server' is free of malware" and offers
**Move to Trash** / **Done**. The user can verify the SHA-256, then right-click
(or Control-click) the app and choose **Open**, confirm **Open**, or use
**System Settings → Privacy & Security → Open Anyway**. For a downloaded app
already in `/Applications`, the quarantine flag can be removed explicitly:

```sh
# Compare this value with the published SHA-256 before trusting the download.
shasum -a 256 "syna-server-macos-0.1.2.dmg"
xattr -dr com.apple.quarantine "/Applications/Syna Server.app"
open "/Applications/Syna Server.app"
```

Only remove quarantine after verifying the checksum and trusting the download
channel. The cleanest path is to build from source on the same Mac, which avoids
the download quarantine entirely:

```sh
cargo build --release --locked -p syna-server
cd server-gui
./gradlew packageReleaseDmg verifyReleaseArtifacts
```

**Windows.** The MSI has no Authenticode signature. SmartScreen may show
"Windows protected your PC"; choose **More info → Run anyway** only after
verifying the SHA-256. The install is per-user and does not require elevation.

**Linux.** The DEB is unsigned and has no APT repository metadata; that is
normal for a community build. Verify the SHA-256 and install with
`sudo apt install ./syna-server-linux-0.1.2.deb` or `sudo dpkg -i ...`.

**Optional hardening (post-v1).** A hardened macOS build can add Developer ID
signing, hardened runtime, notarization, and stapling; Windows can add
Authenticode/EV or Azure Trusted Signing; Linux can add GPG-signed repository
metadata. None of that is required for the v1 Community release, and none of it
substitutes for the external security audit.

| Platform | Formats | Install location | Signing (v1 Community / optional hardened) |
|---|---|---|---|
| Windows 10/11 x64 | MSI (WiX), EXE bootstrapper | `%LOCALAPPDATA%\Programs\Syna` per-user | Unsigned + SmartScreen warning / Authenticode or EV |
| macOS 12+ arm64/x64 | DMG, app bundle | `/Applications/Syna Server.app` | Unsigned or ad-hoc + Gatekeeper Open Anyway / Developer ID, hardened runtime, notarization, stapling |
| Linux x64 (arm64 later) | deb, rpm, tar.gz | `/opt/syna` + desktop entry | Unsigned DEB + SHA-256 / GPG-signed repository metadata |

- **JRE.** A `jlink` runtime with only the required modules is bundled. Compose/Skia native
  libraries are per OS/arch. No system Java is required. The installer and updater replace
  the runtime with the app.
- **Windows.** Per-user install avoids UAC for the app; the server runs as that user. A
  first LAN/public bind triggers the Windows Firewall prompt or shows exact rule
  instructions; the GUI does not silently add a rule. Tray icon and login autostart.
- **macOS.** DMG drag-install; Gatekeeper first-launch guidance for the unsigned
  community build (Open Anyway or quarantine removal after checksum verification);
  Developer ID signing and notarization are optional hardened-build work. Menu-bar item;
  LaunchAgent for autostart; data under Application Support; no privileged helper in v1.
  If a system-wide service is desired, use the headless package and attach.
- **Linux.** deb/rpm integrate a desktop entry and optional systemd user unit; tar.gz is
  portable. AppIndicator is used when available; GNOME may require the AppIndicator
  extension, otherwise the GUI falls back to a normal window and notifications. Package
  manager updates are preferred; tar.gz self-update uses the signed manifest.
- **Firewall.** Guidance covers Windows Defender Firewall, the macOS application firewall,
  and ufw/firewalld. The GUI never silently changes a firewall rule.
- **Auto-update.** Signed manifest + TLS; download, verify SHA-256 and signature, backup,
  stop, install, migrate, health-check, rollback. Linux deb/rpm defer to the package
  manager where possible. No silent install of a security update without a restart notice;
  no update without a recoverable backup for GUI-managed servers.
- **Tray.** Status (running/degraded/stopped), Open, Copy active invite (only while shown),
  Backup now, Open logs, Quit. Notifications for crash, backup failure, certificate
  expiry, and update. Tray is a convenience, never the only path to an action.
- **Accessibility.** Keyboard-only wizard and dashboard; visible focus; screen-reader
  labels for QR/code/status; fingerprints announced as Crockford groups of five; setup codes
  read character by character; avatar images have text alternatives and the crop dialog is
  keyboard operable; the profile name counter and badge status are announced; badges are
  labeled Gold, Blue, or None in text; contrast targets; 200% zoom without clipping; reduced
  motion; no color-only state; errors announced. Target WCAG 2.2 AA for the desktop UI.
- **Motion.** Use the design-system tokens: avatar preview crossfade/scale 160–200 ms, badge
  change 120 ms, most transitions 120–240 ms. Respect reduced motion. Security states (pin
  mismatch, invalid badge, auth failure) appear immediately and never animate in.
- **Localization.** English and Simplified Chinese from day one; all strings externalized;
  Inter/Manrope with Noto Sans SC fallback; layouts tolerate 30–40% expansion; localized
  dates/numbers/pluralization; server logs stay English for support. A language switch
  applies without restart where practical.

## 7. Error and empty states

| Situation | UI behavior |
|---|---|
| No invites/members/groups/bans | Explainer + primary action; no dead end |
| Server unclaimed | Banner; open setup-code screen; explain owner bootstrap |
| Setup code expired/claimed | Expired state + Regenerate; claimed state shows owner display name/Syna ID/time and invite path |
| Setup code entered in normal join | Reject with "use Claim server"; never redeem a setup token through the invite path |
| Android claim fails | Explain fingerprint mismatch, expiry, or network; keep the server unclaimed; no silent retry |
| Break-glass needed | Local-only Reset owner/Unclaim with typed confirmation and audit; explain it cannot decrypt content |
| Server unreachable | State card, last error, retry; attach/remote switch; no endless spinner |
| Avatar too large / unsupported / non-square | Keep the crop dialog open, show the exact limit and accepted types, never save a partial profile |
| Profile name empty/over 10 or description over 256 bytes | Inline error with counter, disable Save, preserve the draft |
| Profile version conflict (`409 profile_conflict`) | Reload the signed profile, show the remote change, require explicit overwrite; never silently discard |
| Profile edit not permitted | Read-only page with "owner/admin required"; no disabled-looking editable controls |
| Avatar fetch fails | Generated monogram/glyph fallback with alt text; do not show a broken image |
| Badge invalid / expired / unknown issuer | Warning card, no Gold/Blue badge, explain that clients verify pinned issuer keys; never offer a local override |
| Badge file rejected | Fail closed, keep the current badges, show the stable error code, write an audit entry |
| Port in use | Offer another port or attach to the running server |
| TLS/fingerprint mismatch | Block connection; show expected vs received in Crockford groups of five; never "continue anyway" |
| Remote auth failed/version mismatch | Explain key/role/version; link to local enrollment; no retry loop |
| Disk low / backup overdue / cert expiring | Alert card with action and runbook link |
| Migration failure/crash loop | Stop restarting; show redacted diagnostics; offer backup/restore |
| Backup decrypt/verify failure | Fail closed; keep the original; explain passphrase/key; no partial restore |
| Restore completed | Warn that deleted ciphertext/metadata, an older profile, or a replaced avatar/badge can reappear and sessions/tokens were rotated |
| Update signature/hash failure | Refuse install; keep current version; audit event |
| Clock skew | Warn that auth/signatures may fail; show server/client time |
| Empty logs | "No events yet"; check filters; no fake rows |

Errors use plain language first, the HTTP status and stable string code second, and a
copyable diagnostic ID. WebSocket close codes are transport-only and are never presented as
application errors. Stack traces and paths are behind "Details". Retry actions are explicit;
the UI never silently retries a destructive operation.

## 8. Acceptance criteria

1. On each OS, a fresh install reaches a claimed server and first invite in under 10
   minutes without a terminal, following the seven wizard steps.
2. The seven-step wizard numbers steps 1–7 correctly and is fully keyboard operable; screen
   readers announce the setup code character by character, the QR purpose, fingerprints as
   Crockford groups of five, the countdown, and errors; 200% zoom does not clip primary
   actions.
3. Setup code is 10 Crockford characters shown `XXXXX-XXXXX`, large, copyable, with a QR for
   `syna://setup?v=1&h=…&fp=…&c=…` and a countdown; Regenerate invalidates the old code; a
   used/expired code cannot be reused; the normal join screen rejects setup codes.
4. Android claim works by QR or manual URL/code: the client verifies `server_pub` and the
   fingerprint, confirms the onboarding identity that becomes owner, and redeems through
   `POST /v1/setup`. Claim updates the wizard within 2 seconds, disables the code, shows the
   display name + Syna ID/device/time, and writes an audit entry.
5. Closing the window keeps the supervised server running in the tray; Quit stops it;
   autostart starts minimized; no orphan `synad` process remains after quit/crash.
6. A server crash restarts with backoff; five crashes in ten minutes stop the loop and
   show diagnostics.
7. Local attach and remote attach work; wrong token returns 401; wrong fingerprint is
   shown in Crockford groups of five and rejected before any admin request is sent.
8. Remote admin permissions match the normative matrix in `server.md` §8; display/group/
   server names, avatars, signed profiles, and badge attestations are metadata-only; a
   remote admin may edit the server profile per the matrix but cannot install badges;
   sensitive actions are unavailable remotely and enforced server-side even if the UI is
   bypassed.
9. Destructive actions require typed confirmation and are audited; no screen or API
   exposes message content, ciphertext, or blob bytes.
10. Backup create/verify and offline restore work; backups include E2EE blobs, avatar
    images, signed server/group profiles, and badge attestations but exclude live
    bearer/session/setup tokens; restore revokes sessions, rotates tokens, verifies avatar
    hashes, and warns that deleted data, an older profile version, or a replaced avatar/badge
    can reappear; a failed update rolls back and the server returns to the previous healthy
    version.
11. Community installers may be unsigned (macOS may carry only an ad-hoc
    signature); they bundle the JRE and run without a system Java installation;
    uninstall leaves user data unless explicitly removed. Optional hardened
    builds may add platform signing/notarization.
12. English and Chinese layouts do not truncate primary actions; dates/numbers localize.
13. Firewall/port-conflict guidance is shown; the app never silently opens a firewall.
14. No analytics, telemetry, or crash upload happens without explicit opt-in.
15. Local-only break-glass **Reset owner** and **Unclaim** work with typed confirmation and
    audit, recover an accidental/malicious claim, cannot decrypt content, and are not
    available to remote admins.
16. The Members screen shows avatar or monogram plus display name (metadata) + Syna ID;
    Groups shows avatar or glyph plus group name + ID; the header/dashboard shows the server
    avatar; ordinary users see only a member count/metadata, never a server-wide directory;
    group members see only their own group roster.
17. Envelope/message counters are labeled metadata counts, not content counts, and no screen
    graphs who talks to whom.
18. Account deletion and group leave flows use the SET-12/SRV-10 copy: permanent, no
    recovery, contacts see an unavailable/new identity, group history is not recalled, and
    the server rejects deleting an owner or active group member with a clear code.
19. API failures display the HTTP status and stable string code; WebSocket close codes are
    never presented as application errors.
20. Server profile editing: owner/admin can change name (1–10 scalar values, live counter),
    description (0–256 bytes), and avatar (picker, square crop, preview) and save;
    the server signs the profile, bumps `profile_version`, and writes an audit entry. Other
    roles see a read-only page. A stale version shows the conflict without silent overwrite.
21. Avatar validation: JPEG/PNG/WebP only, max 2 MiB, square, 64–4096 px; SVG, HTML,
    animated images, oversize, and non-square files are rejected with stable error codes;
    upload/fetch require authentication; fetch returns the SHA-256 ETag and private cache
    headers, and the GUI verifies the bytes against the signed avatar hash; a missing avatar
    falls back to the server monogram. The page says avatars are server-visible metadata, not
    E2EE.
22. Badges: the GUI shows Gold, Blue, or None read-only; no control self-issues, assigns, or
    edits a badge; invalid/expired/unknown-issuer attestations are excluded from the badge
    display and produce a warning; attestations install only from a local signed file or
    `synactl` with audit, and clients remain the verifiers. No user application channel
    exists.
23. The Chats row server name/badge treatment is previewed and is a client/UI-side display;
    the desktop GUI does not become a chat client and exposes no message content. The server
    name is ellipsized in compact rows and shown in full on Server Home/Profile.
24. Profile, avatar, and badge surfaces are keyboard and screen-reader operable, localized
    in English/Chinese, readable at 200% zoom, and respect reduced motion; security states
    are immediate; failures show plain language, the stable code, and a copyable diagnostic
    ID.

## 9. Open questions

1. Should the GUI install a system service (server runs without login) or remain
   tray-supervised per-user in v1? A service needs an elevated helper and a different
   security model.
2. Auto-update mechanics per format, signing certificate timeline, and whether Linux
   packages should ever self-update outside the package manager.
3. Remote admin bootstrap without local access: one-time admin enrollment token, enrollment
   link, or strictly break-glass/config?
4. Linux tray reliability across GNOME/KDE; AppIndicator extension fallback and packaging
   dependency.
5. Windows arm64 and Linux arm64 timelines; universal macOS binary size vs two builds.
6. Whether one GUI should manage multiple servers (v1 says one active connection) and how
   profiles would work.
7. Backup passphrase/recovery-key UX, printing, and restore on a machine with no existing
   install.
8. Localization scope beyond zh/en and who maintains translations.
9. Opt-in crash/diagnostic upload; default remains local-only.
10. How much of the Android design-token system is shared, and where Compose Desktop needs
    its own components.
11. Whether to expose a read-only terminal/log console for headless parity or keep the GUI
    strictly API-driven.
12. Exact remote-admin session timeout and re-auth behavior for sensitive read screens.
13. Name-metadata moderation: whether an admin may hide/redact a display or group name, how
    long old names are retained, and how the UI warns that names are not identities.
14. Break-glass UX boundaries: local notification/export of reset-owner/unclaim, whether
    unclaim preserves identities and blobs, and how to prevent a second accidental claim.
15. Android claim-link compatibility and fallback when the QR/custom scheme is unavailable;
    which onboarding identity is offered for later server profiles.
16. Restore UX for rollback: how to warn that deleted ciphertext/metadata can reappear, how
    token rotation is communicated, and how stale clients are forced to re-authenticate.
17. Account-deletion/leave UX details: owner transfer before deletion, group-roster
    notifications, and how the 180-day tombstone is explained without implying recovery.
18. Avatar moderation: whether admins may clear/remove a group or server avatar, how reports
    show avatars, whether the uploader/scope owner is notified, how long replaced images are
    retained, and whether the GUI ever offers a takedown action.
19. Badge process: verification criteria and who reviews blue badges, issuer-key rotation and
    revocation, attestation expiry, local removal versus issuer revocation, how pinned issuer
    keys reach old app versions, and whether the GUI may show an unverified attestation at
    all.
20. Voice: final codec/MIME allowlist, maximum duration/size, whether declared MIME/duration
    metadata is acceptable, and how the GUI (if at all) surfaces storage by media kind.
21. Disappearing/burn: sender fallback duration, group burn completion, receipt-disabled
    behavior, and the server queue-TTL mapping versus offline windows.
22. Server profile: exact description bounds and CBOR shape, whether remote admins should edit
    branding, whether any profile field is visible before authentication, and how the
    `rename` event and group-profile versions reconcile.
23. Avatar serving: server-side re-encode/EXIF stripping, separate image origin/CDN, cache
    lifetime after replacement, and deletion of avatars owned by deleted identities or
    removed admins.
