# ADR 0002: Compose Desktop server GUI supervising the Rust server

- **Status:** Accepted for v1; process and packaging details remain open
- **Date:** 2026-11-29
- **Source of truth:** [../00-decisions.md](../00-decisions.md)
- **Related:** [0001](0001-rust-kotlin-architecture.md)

## Context

Self-hosters need a calm, modern way to install, configure, and operate the
server, including first-run setup, invites, members, storage, logs, and
backups. Some also run the server headless on a VPS or in Docker. The GUI must
not become a second server implementation, and administrators must not gain
access to message plaintext.

The server core is Rust. The desktop GUI has to run on Windows, Linux, and
macOS, and should share Kotlin design tokens and components with the Android
client where practical.

## Decision

1. Build the server GUI in Kotlin with Compose Desktop for Windows, Linux, and
   macOS.
2. Keep the Rust server as a standalone binary. On desktop installs the GUI
   supervises it as a child process: start, stop, restart, status, and log
   surfacing.
3. The same Rust binary runs headless without the GUI.
4. The GUI talks to the server through a local authenticated admin channel
   using a per-install local token. Remote administration uses Ed25519-signed
   requests from administrator identities. No admin path decrypts or exposes
   message content.
5. The GUI owns the first-run wizard, setup-token display, dashboard, invites,
   members, bans, storage, logs, and backup/restore UI.
6. The exact IPC transport, installer layout, update mechanism, port handling,
   and crash-recovery behavior are M1/M2 work recorded in
   [../server-gui.md](../server-gui.md).

## Consequences

- The GUI and server have separate crash domains. A GUI failure does not stop
  message delivery, and a server crash can be surfaced and restarted by the
  supervisor.
- Headless parity forces administrative operations into the server API rather
  than GUI-only code, which also makes them testable.
- Three-platform packaging and a JVM runtime increase release engineering work.
- Child-process lifecycle, log capture, local token storage, shutdown, and
  upgrade behavior require careful design.
- The GUI must remain least-privilege. Local token file permissions and
  rotation are security-relevant.
- Kotlin design tokens and components can be shared with Android, but the two
  apps should not share presentation logic blindly.

## Alternatives considered

- **Embedded server via JNI:** one process and simpler launch, but couples crash
  domains, complicates headless parity, and puts a Rust runtime behind a JVM
  boundary.
- **Tauri, Electron, or a local web admin:** familiar web UI, but adds a
  browser runtime and attack surface, and fits native desktop administration
  less well.
- **Rust-native GUI (egui, Slint):** one language, but less mature design
  systems and less UI component reuse with Android.
- **Web admin only:** simplest to ship, but fails the desktop first-run and
  offline local-administration experience and is a weaker fit for the product.
