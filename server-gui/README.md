# Syna Server GUI — M1

A Compose Desktop supervisor for the Rust `syna-server` binary. It starts, stops,
and restarts the server as a local child process, reads the startup lines it
prints to stdout, displays setup and invite codes, tails logs, and stores a small
non-secret local config.

The GUI contains no server, database, or cryptographic logic. It never opens the
SQLite database, never handles identity keys, and never implements a second server.

## Requirements

- JDK 17, including `jpackage` (`java -version`, `jpackage --version`)
- Platform packaging tooling for the host format:
  - macOS: Xcode Command Line Tools (`hdiutil`) for DMG
  - Windows: WiX Toolset 3.x for MSI
  - Linux: `dpkg-deb` and `fakeroot` for deb
- A desktop session for `./gradlew run`
- The Rust server built locally, or a configured path / `SYNA_SERVER_BIN`
- Network access on the first Gradle run to download pinned dependencies

`./gradlew build` and `./gradlew test` do not require a display, `jpackage`, or
the release server binary. Only native packaging needs them.

## Build the server

From the repository root:

```sh
cargo build -p syna-server
# Release binary used by native packaging:
cargo build --release -p syna-server
```

## Build and run the GUI

```sh
cd server-gui
./gradlew build          # compile, test, and assemble; no display needed
./gradlew test           # unit and process-supervision tests
./gradlew run            # opens the desktop window
```

The Gradle wrapper is included with a pinned distribution checksum (Gradle
8.14.3). Kotlin, Compose, and library versions are pinned in
`build.gradle.kts`.

## Package a native installer

Build the release relay first, then package for the current host. Only the
host-native format is configured: DMG on macOS, MSI on Windows, and deb on
Linux. Cross-building the other formats requires that platform's toolchain and
is intentionally not attempted.

```sh
# From the repository root:
cargo build --release --locked -p syna-server

cd server-gui
./gradlew packageReleaseDistributionForCurrentOS
# or the concrete host Release task:
./gradlew packageReleaseDmg     # macOS
./gradlew packageReleaseMsi     # Windows
./gradlew packageReleaseDeb     # Linux

./gradlew verifyReleaseArtifacts
```

`SYNA_SERVER_BINARY` can replace `target/release/syna-server`. Absolute paths
are used as-is; relative paths are resolved from the repository root:

```sh
SYNA_SERVER_BINARY=target/release/syna-server ./gradlew packageReleaseDmg
SYNA_SERVER_BINARY=/opt/syna/bin/syna-server ./gradlew packageReleaseDeb
```

The `prepareBundledServerBinary` task runs automatically for app-image and
installer builds: it is ordered ahead of `prepareAppResources` and is a
dependency of `createDistributable`, `createReleaseDistributable`, the debug and
Release package tasks, and the run tasks. Plain `run`, `build`, and `test` do not
stage it. It copies the relay to
`build/generated/bundled-app-resources/common/syna-server` (Compose's shared
resource subdirectory), and the parent directory is configured as Compose
Desktop's `appResourcesRootDir`; nothing is written into `src/` and no binary is
committed. If the source binary is missing, packaging stops with a message
explaining how to build it or point `SYNA_SERVER_BINARY` at it. The staging task
sets the executable bit on Unix. `jpackage` does not preserve that bit when it
copies app content, so `ensureBundledServerExecutable` restores it in the app
image before installers, `runDistributable`, or `verifyReleaseArtifacts` consume
it; it handles both `main/app` and `main-release/app`.

Artifacts are written under `build/compose/binaries/main-release/`:

| Host | App image | Installer |
|---|---|---|
| macOS | `app/Syna Server.app` | `dmg/Syna Server-1.1.2.dmg` |
| Windows | `app/Syna Server/` | `msi/Syna Server-0.1.2.msi` |
| Linux | `app/Syna Server/` | `deb/syna-server-gui_0.1.2_amd64.deb` |

The debug tasks `packageDmg`, `packageMsi`, and `packageDeb` write under
`build/compose/binaries/main/` and are for development only. Release artifacts
must use `packageReleaseDmg`, `packageReleaseMsi`, or `packageReleaseDeb`.

The installer version comes from `project.version`, which reads
`server/version.properties`. jpackage rejects a macOS
app/DMG version with major zero, so a `0.1.2` project maps to macOS `1.1.2` (the
DMG build version is `syna.server.versionCode`); Windows and Linux keep `0.1.2`.
`verifyReleaseArtifacts` inspects the Release app image under
`build/compose/binaries/main-release/app` for the GUI jar, the bundled relay,
the configured JRE modules, and the absence of databases, TLS keys, GUI config,
backups, or tokens. It writes
`build/reports/server-gui/release-artifacts.txt` and depends on
`createReleaseDistributable` and `ensureBundledServerExecutable`.

### Bundled relay location

The relay is inside the app resources, not the JVM classpath:

- macOS: `Syna Server.app/Contents/app/resources/syna-server`
- Linux/Windows: `lib/app/resources/syna-server` (`.exe` on Windows)
- Development run: `run` does not set `compose.application.resources.dir`, so it
  keeps using the repository build.

`ServerBinaryResolver` checks `compose.application.resources.dir`, then the
application class location and `jpackage.app-path`, and looks for
`syna-server` (or `syna-server.exe`) there. This makes a packaged install
self-contained; `./gradlew run` still uses the repository build.

### Signing and distribution caveats

Local packages are unsigned. The build does not create Developer ID, Authenticode,
GPG, or notarization credentials.

- macOS: an unsigned `Syna Server.app` is blocked by Gatekeeper when copied from
  a DMG downloaded from the internet. For local testing, right-click **Open** or
  remove quarantine with `xattr -dr com.apple.quarantine "/Applications/Syna Server.app"`.
  Public distribution needs a Developer ID certificate, hardened runtime,
  notarization, and stapling.
- Windows: unsigned MSI/EXE builds trigger SmartScreen warnings and have no
  publisher reputation. Public distribution needs Authenticode signing; the MSI
  is configured for a per-user install.
- Linux: the deb is not signed and there is no APT repository metadata. Install
  it explicitly with `sudo apt install ./syna-server-gui_0.1.2_amd64.deb` or
  `sudo dpkg -i ...`; distributions should add a signed package repository.

The GUI has no auto-update, OS service installation, tray icon, or autostart.
Packages install a desktop app only; closing it stops the supervised relay, and
uninstalling the package leaves per-user server data untouched.

## Server binary discovery

The GUI tries these sources in order:

1. The configured path from the wizard or **Settings**.
2. `SYNA_SERVER_BIN`.
3. The bundled app resources, normally
   `Contents/app/resources/syna-server` on macOS or
   `lib/app/resources/syna-server` on Linux/Windows.
4. `<repo>/target/debug/syna-server`.
5. `<repo>/target/release/syna-server`.

The repository root is found by walking up from the working directory and the
application class location until both `Cargo.toml` and `server/Cargo.toml` exist.
Missing configured paths fall through to the next source. In an installed app the
repository is normally absent, so the bundled resource is used; a configured
path or `SYNA_SERVER_BIN` still overrides it.

If no binary is found, the wizard cannot continue and the dashboard shows the
full search order with each candidate's status.

## First run

The three-step wizard configures the binary, database path, bind address, and
TLS certificate directory. TLS 1.3 is enabled by default with a generated
self-signed certificate. Starting the server displays the values the server
printed:

- **Setup code** — shown openly with a copy button. Anyone with it can claim the
  unclaimed server.
- **Invite code** — masked until **Reveal**, then copyable. The invite is only
  printed when the server is already claimed and an unused invite exists.
- **Owner already claimed / invite already used** — shown as reported by the
  server; no fake invite-creation control is offered.
- **TLS fingerprint** — the SHA-256 of the served certificate. Compare it with
  the fingerprint shown in the Android client after the first connection.
- **Setup QR** — shown when an advertised URL is configured. The QR contains the
  server URL, setup/invite code, mode, and TLS fingerprint so the Android client
  can pin before its first request. Invite QRs stay hidden until Reveal.

Codes are displayed in five-character groups for readability. **Copy** copies the
exact server value, without the display space, preserving case.

## One data root and migration

The wizard and Settings both offer an optional **Data root**. When set, the GUI
derives `syna.db`, `tls/`, `blobs/`, and `avatars/` under that folder and passes
the same paths to the server. Leaving it blank keeps the older per-component
paths, so existing configs are not rewritten.

Changing the root does not silently start with an empty database. If an existing
database is present and the new root has no database, **Save** is blocked until
you either point the paths back or use **Data migration**. Migration:

1. requires the relay to be stopped;
2. rejects a target inside the live TLS/blob/avatar trees and a non-empty target;
3. writes a small database + TLS safety copy under the GUI config directory;
4. copies and verifies every file, then moves the verified copy into place;
5. updates `server-gui.json`; the old data is left untouched.

If the existing database is at a custom path, use **Choose database** in the
migration card. The GUI treats the selected `syna.db`'s parent as the legacy
layout root and reads sibling `tls/`, `blobs/`, and `avatars/` folders. Leave the
field blank to migrate the paths already saved in the config.

The old folder is never deleted automatically. Remove it only after confirming
the relay starts and serves messages from the new root.

## Configuration

Non-secret GUI settings are stored as JSON:

| OS | Path |
|---|---|
| macOS | `~/Library/Application Support/Syna/server-gui/server-gui.json` |
| Linux | `$XDG_CONFIG_HOME/syna/server-gui/server-gui.json` or `~/.config/syna/server-gui/server-gui.json` |
| Windows | `%APPDATA%\Syna\server-gui\server-gui.json` |

`SYNA_GUI_CONFIG_DIR` overrides the directory (useful for testing and packaged
deployments). If `server-gui.json` is missing but an existing Syna database is
found at the default location, the working directory, `data/syna.db`,
`SYNA_DATA_ROOT/syna.db`, or `SYNA_DB`, the wizard pre-fills that database and
its sibling/`SYNA_*` data paths. The file is never auto-written; review the paths
before starting.

The file contains only non-secret preferences: `schemaVersion`, `storageRoot`,
`databasePath`, `bindAddress`, `tlsEnabled`, `tlsDirectory`, `blobDirectory`,
`avatarDirectory`, `advertisedUrl`, `serverBinaryPath`, `wizardCompleted`,
`language`, and the automatic-backup schedule/status fields. Avatar storage is
passed to the server as `SYNA_AVATARS`. It never contains pairing codes, tokens,
keys, or logs. On POSIX systems the directory is written with `0700` and the
file with `0600` permissions; on Windows the GUI applies an owner-only ACL when
the filesystem supports it. A config file that is a symlink, is not owned by the
current user, or is group/world-writable is not trusted and the GUI starts from
defaults with a warning.

Relative and `~` paths are converted to absolute paths when saved, so a later
launch from a different working directory cannot re-resolve them somewhere else.

Default TLS certificate, blob, and avatar directories are siblings of the
database under the per-user data directory (`tls/`, `blobs/`, and `avatars/`). The TLS private key is written
with owner-only permissions; back up `cert.pem`/`key.pem` and the SQLite database
together if clients have pinned the certificate.

Default database locations:

| OS | Default database |
|---|---|
| macOS | `~/Library/Application Support/Syna/syna.db` |
| Linux | `$XDG_DATA_HOME/syna/syna.db` or `~/.local/share/syna/syna.db` |
| Windows | `%LOCALAPPDATA%\Syna\syna.db` |

The parent directory is created before launch. Relative paths and a leading `~`
are resolved by the GUI to an absolute path before it is passed to the server.

## M1 scope

Working surfaces:

- Three-step first-run wizard with binary detection.
- Start, stop, and restart; process ID, phase, and uptime.
- Setup code display, copy, and a scannable setup/invite QR that includes the
  advertised URL, mode, code, and TLS fingerprint.
- Server ID, effective database path, bind address, TLS fingerprint and
  certificate path, binary source, config path, and copy buttons.
- In-memory logs with auto-scroll, copy, and clear.
- Settings for binary path, database path, bind address, TLS, blob/avatar storage,
  and the advertised setup-QR URL.
- **Test URL** probes the advertised endpoint from the GUI host, validates
  `/v1/server`, the server ID, and the public TLS certificate fingerprint, and
  never sends tokens or pairing codes.
- **Backup now** launches a separate short-lived server process and writes a
  timestamped local backup folder (SQLite snapshot, TLS, blobs, avatars). The
  folder contains private keys and is not encrypted or uploaded by Syna.
  Backups and restores are serialized, so only one data operation runs at a time.
  The GUI verifies the database SHA-256/SQLite header, manifest counts, per-file
  hashes when the server records them, aggregate tree hashes, and TLS PEM files,
  and records whether the folder is a manual, automatic, or safety backup.
- **Automatic backups** (optional) run on a persisted interval while the GUI and
  relay are running, keep a bounded number of automatic `syna-backup-*` folders,
  and report the last result. They use the same operation gate as manual backup
  and restore. Retention never deletes manual backups or safety snapshots.
- **Restore…** verifies the manifest, database SHA-256/header, per-file hashes,
  aggregate tree hashes, and TLS material. It first writes a raw safety snapshot
  of every live component that exists (database, TLS, blobs, avatars) without
  requiring the relay binary or a readable SQLite database, verifies that
  snapshot with the same inspector used for manual backups, stops the relay,
  replaces the database/TLS/blobs/avatars, and restarts when requested. Every
  component is staged before the swap, staged trees are re-hashed, each file and
  destination directory is fsynced, and the journal's `complete` flag is written
  only after the data is durable. A failure rolls the replaced components back,
  and an interrupted swap is recovered on the next start. Live paths must not
  overlap or traverse symlinked/dangling components, and recovery refuses
  journals that do not describe the configured live paths.
- Reachability and NAT guidance: loopback-only binds, missing advertised URLs,
  plaintext HTTP, and TLS-disabled exposure are called out. The GUI explains
  that Syna has no built-in NAT traversal and that HTTP proxies terminating TLS
  are unsupported because clients pin the Syna certificate. Official download
  links for ChmlFrp, frp, and Tailscale open in the system browser; no
  third-party tunnel binary is bundled.

Not present in the GUI (some exist in the owner client or headless server):

- Invite creation/rotation, member management, and bans; the owner Android
  client handles these.
- Remote administration, health/attach mode, updates, and audit history.
- Health/attach mode, updates, or audit history.
- Tray, autostart, crash auto-restart, single-instance focus, auto-update, OS
  service installation, or a signed update channel. Native DMG/MSI/deb packaging
  is present, but packages are local/unsigned builds.

There are intentionally no disabled or fake controls for those features.

## Security limits

- **Network exposure.** The GUI can bind the server beyond loopback, but it does
  not configure a firewall, router port forwarding, DDNS, or a VPN. It also does
  not implement NAT traversal or a relay. Use a trusted LAN, a VPN overlay, or
  explicit port forwarding; keep TLS enabled.
- **Local trust.** Anyone who can use this desktop session can start, stop, and
  read the supervised server's stdout. There is no GUI login.
- **Process trust.** The configured binary is executed directly with the current
  user's privileges. Point it only at a trusted `syna-server` build.
- **No secrets at rest.** Pairing codes remain in memory only. They are cleared
  from the model when the process stops, and code values are redacted from the
  in-memory log panel and copied logs.
- **Masked invite.** Invite codes are hidden until explicitly revealed. Setup codes
  are displayed openly because that is their purpose in the claim flow.
- **Self-signed TLS by default.** The GUI passes `SYNA_TLS=1` and a certificate
  directory to the server. The certificate is self-signed; clients must compare
  and pin its fingerprint. Disabling TLS is warned about and should only be used
  on a trusted local network. The default bind is loopback; binding beyond
  loopback exposes the server to other machines.
- **No persistence of logs.** Logs are bounded to the last 3,000 lines in memory.
- **Child lifetime and ownership.** Closing the GUI stops the supervised server
  (SIGTERM, then a forced kill after a short grace period: five seconds for Stop,
  two seconds on window close). A hard JVM crash or operating-system kill may
  leave the child process running; the next launch detects the relay PID or a
  listening endpoint and refuses to start another relay or restore over it. The
  GUI also holds an exclusive per-data-directory lock for its lifetime, so two
  GUI processes cannot replay or replace the same journal. The child receives a
  sanitized environment: inherited `SYNA_*` mode overrides are dropped and
  reported in the logs.
- **Clipboard.** Copy buttons place plain text on the system clipboard. Clear it
  after handling a setup or invite code when appropriate.
- **No telemetry.** The GUI does not collect or upload data.

## Tests

```sh
./gradlew test
```

The tests cover:

- Startup parsing for unclaimed, claimed, invite-used, ANSI-colored, and malformed
  output.
- Pairing-code redaction and display grouping.
- Config JSON round-trip and malformed-config fallback.
- Binary-resolution order, including the bundled app-resources candidate.
- A real child-process integration test using a fake executable: parsed startup
  state, redacted logs, stop, and clearing codes.
- Backup verification/restore plans, per-file and per-tree hashes, TLS/header
  checks, scheduled-backup due calculations, automatic-only retention, config
  migration, and config read-merge-write concurrency.
- Restore journal version/path/ownership validation, no-adoption of orphan
  copies, world-writable live parents, fsync ordering, safety-snapshot coverage
  and exit-zero verification failures, and restart-result reporting.
- Per-data-directory locking, recorded-relay/PID and listening-endpoint
  detection, single-pass recovery coordination, sanitized child environments,
  dangling-symlink rejection, startup timeout parsing, and URL userinfo/scheme
  validation.

The current suite has 151 tests.

## Source map

```text
src/main/kotlin/dev/syna/servergui/
  Main.kt                    window and application lifecycle
  core/AppConfig.kt          non-secret settings and atomic JSON persistence
  core/PlatformPaths.kt      per-user config/data locations
  core/ServerBinaryResolver.kt
  core/StartupOutputParser.kt
  core/ServerSupervisor.kt   child process, state, bounded redacted logs
  core/DataOwnership.kt      per-data-directory lock, relay PID/bind probes, env isolation
  core/Durability.kt         fsync seams for journal and staged restore data
  core/RecoveryCoordinator.kt single startup/operation recovery pass
  core/SafetySnapshot.kt     raw pre-restore copy of every live component
  core/OutputText.kt         ANSI stripping, redaction, display grouping
  ui/                        theme, components, wizard, dashboard, logs, settings
```
