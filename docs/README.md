# Syna Documentation

This is the index for the M0 documentation set. It covers product and security
decisions, the protocol and server design, UI research, and architecture
decision records (ADRs).

[docs/00-decisions.md](00-decisions.md) is the single source of truth. If any
other document conflicts with it, the decisions document wins until it is
explicitly updated. Documents that describe a proposal are not final merely
because they are listed here.

## Core documents

| Document | Contents |
| --- | --- |
| [00-decisions.md](00-decisions.md) | M0 product, architecture, identity, server, UI, and quality decisions. |
| [m1-status.md](m1-status.md) | Implemented M1 scope, deviations, verification evidence, and remaining gaps. |
| [deployment.md](deployment.md) | Listener, LAN/public/VPN/L4 deployment paths, NAT limits, and certificate pinning. |
| [self-hosting.md](self-hosting.md) | End-to-end self-hosting runbook: install, systemd, TLS, invites, backup/restore, upgrades, verification, and troubleshooting. |
| [tunnels.md](tunnels.md) | Support matrix and keyword-oriented guide for ChmlFrp, frp, nps, ngrok, SSH, VPNs, and proxies. |
| [backup.md](backup.md) | Sealed (Argon2id + AES-256-GCM) hot backup, manifest and restore verification, restore drill, and ownership/token caveats. |
| [release.md](release.md) | Android signing, release builds, APK/AAB verification, checksums, and self-hosted distribution. |
| [compatibility.html](compatibility.html) | Generated client/relay compatibility matrix, protocol version, and upgrade guidance. |
| [security-upgrade-checklist.md](security-upgrade-checklist.md) | Internal security hardening plan: PQ migration, metadata, backups, client/server, supply chain, and operations. |
| [security/supply-chain.md](security/supply-chain.md) | G1 supply-chain policy: dependency audit, upgrade SLA, release integrity, SBOM, provenance, and verification. |
| [security-status.md](security-status.md) | Honest one-page "what is protected / what is not", linked from the README. |
| [security/claims-policy.md](security/claims-policy.md) | What may be claimed, what needs a test or audit, and the review rule. |
| [security/upgrade-runbooking.md](security/upgrade-runbooking.md) | Client-first vs relay-first upgrades, generation boundaries, and rollback matrix. |
| [security/transparency.md](security/transparency.md) | Per-release SBOM, checksums, Sigstore bundle, build-info, and known-limitations checklist. |
| [security/dependency-inventory.md](security/dependency-inventory.md) | Generated client/relay versions, toolchain pins, and resolved cryptographic crates. |
| [security-program.md](security-program.md) | How the security programme runs: gates, control register, definition of done. |
| [security/programme-status.md](security/programme-status.md) | Generated gate/phase status: what is verified, what is open, and how to reproduce it. |
| [security/release-readiness.md](security/release-readiness.md) | Generated release view: gate readiness, every open blocker with its reason, and the exact verification commands. |
| [security/capabilities.md](security/capabilities.md) | Crypto-suite and capability registry: suite ids, negotiation rules, rollout checklist, and what a capability claim does not prove. |
| [security/envelope-header-confidentiality.md](security/envelope-header-confidentiality.md) | MET-13 design: why the sender is visible today, three options, recommended recipient-wrapped header format, downgrade protection, and migration. |
| [security/pq04-device-proof.md](security/pq04-device-proof.md) | PQ-04 device proof: QR Syna ID to dual-signed v2 bundle fetch and a header-confidential suite-2 message accepted by a host v2 peer. |
| [security/identity-pin-device-proof.md](security/identity-pin-device-proof.md) | PRO-06 device proof: contact document pin, accepted profile update, and a DH-rotation warning that blocks send until safety-number verification. |
| [security/v2-default-rollout.md](security/v2-default-rollout.md) | MET-13 release decision: canary metric, minimum client version, v2-only default sequence, rollback, and acceptance. |
| [security/interop-matrix.md](security/interop-matrix.md) | TST-03: tagged v0.1.0/v0.1.1 relay binaries and APK onboarding, what is pinned in-process, and the remaining manual gaps. |
| [security/crash-dump-audit.md](security/crash-dump-audit.md) | PRO-03: crash/log/backtrace audit, process-kill recovery evidence, and the residual memory-dump risk. |
| [security/mls-pq-pilot.md](security/mls-pq-pilot.md) | PQ-06: OpenMLS PQ ciphersuite feasibility, measured sizes/latency, and the MSRV/lockfile blockers. |
| [security/traffic-analysis.md](security/traffic-analysis.md) | MET-05/MET-12: padding buckets, send jitter, measured residual size/timing leakage, and the capture plan. |
| [security/key-transparency.md](security/key-transparency.md) | MET-11/PRO-06: identity pins, signed checkpoints, safety numbers, and why v1 has no transparency log. |
| [security/release-key-custody.md](security/release-key-custody.md) | SUP-05: signing-key custody, HSM/offline-token plan, and the unsigned fallback. |
| [security/backup-recipients.md](security/backup-recipients.md) | BKP-07 design: public-key (HPKE) sealed backups, suite ids, key custody, migration, and acceptance. |
| [security/sealed-sender.md](security/sealed-sender.md) | MET-07 decision: what the relay sees, Signal-style vs blind-credential designs, prerequisites, and why v1 keeps the current model. |
| [adr/0005-transport-ownership.md](adr/0005-transport-ownership.md) | SRV-01 migration: why OkHttp cannot produce an RFC 9266 exporter, the Rust-transport options, staged rollout, rollback, and acceptance. |
| [security/android-endpoint.md](security/android-endpoint.md) | G4 Android endpoint hardening: Keystore level, binding matrix, posture, clipboard/notification policy. |
| [security/decoder-fuzzing.md](security/decoder-fuzzing.md) | Decoder fuzzing: deterministic gate, cargo-fuzz targets, and the scheduled campaign. |
| [security/key-compromise-runbook.md](security/key-compromise-runbook.md) | What to do when a server seed, TLS key, owner/admin token, release signing key, Android signing key, or backup passphrase is compromised: detection, containment, rotation, notification, rollback. |
| [community-release.md](community-release.md) | Free v1 release checklist: self-signed APK, unsigned macOS/Windows/Linux packages, checksums, and platform warnings. |
| [audit-packet.md](audit-packet.md) | External-review/audit preparation packet: scope, trust boundaries, build/test commands, known gaps, and suggested focus areas. |
| [attachments.md](attachments.md) | Encrypted attachment message body, chunk format, limits, and relay API. |
| [groups.md](groups.md) | Groups v1 membership, signed events, server mirror, and limits. |
| [../server/BLOBS.md](../server/BLOBS.md) | Implemented encrypted attachment upload, grants, download, and limits. |
| [../server/AVATARS.md](../server/AVATARS.md) | Implemented user avatar upload, fetch, delete, validation, and storage. |
| [m0-resolutions.md](m0-resolutions.md) | Accepted M0 consistency resolutions for transport, groups, blobs, names, codes, and claim flow. |
| [threat-model.md](threat-model.md) | Assets, adversaries, trust boundaries, guarantees, and accepted risks. |
| [transport.md](transport.md) | TLS 1.3, server pinning, token binding, invite trust, DoS, and metadata boundary. |
| [protocol.md](protocol.md) | Wire format, identity, handshake, ratchet, envelopes, groups, and test-vector plan. |
| [server.md](server.md) | Server responsibilities, APIs, storage, operations, backup, and abuse controls. |
| [server-gui.md](server-gui.md) | Compose Desktop server GUI, process model, first-run flow, and administration surfaces. |
| [group-burn.md](group-burn.md) | Group burn-after-reading behavior, sender fallback, and deletion limits. |
| [mls.md](mls.md) | MLS group protocol, KeyPackages, commits, and implementation notes. |
| [licensing.md](licensing.md) | Semi-open licensing split: server AGPL-3.0-only, client/FFI/GUI source-available EULA, core dual AGPL/EULA, protocol Apache-2.0, docs CC BY 4.0; PRC law/Beijing courts; licensing@syna.software. |
| [../LICENSE.md](../LICENSE.md) | Component license map and links to the client/core EULA, AGPL server text, Apache-2.0, and CC BY 4.0. |
| [roadmap.md](roadmap.md) | Milestones and definitions of done. |
| [glossary.md](glossary.md) | Terms used across product, protocol, and security documents. |

## UI and UX

| Document | Contents |
| --- | --- |
| [ui/competitive-analysis.md](ui/competitive-analysis.md) | Competitive research and the visual/interaction direction. |
| [ui/personas-journeys.md](ui/personas-journeys.md) | Target users and core journeys. |
| [ui/information-architecture.md](ui/information-architecture.md) | Navigation, screen hierarchy, and content structure. |
| [ui/design-system.md](ui/design-system.md) | Tokens, typography, color, spacing, components, and accessibility. |
| [ui/motion.md](ui/motion.md) | Motion tokens, micro-interactions, reduced motion, and Compose implementation. |
| [ui/themes.md](ui/themes.md) | Theme presets, background patterns, custom wallpapers, badge sheet, and ALL/LAN future scope. |
| [ui/pinned-messages.md](ui/pinned-messages.md) | Device-local pinned messages for 1:1 and group chats, including storage, cap, pruning, and UI. |
| [ui/wireframes.md](ui/wireframes.md) | Wireframes and flow-level layouts. |

## Reviews

| Document | Contents |
| --- | --- |
| [reviews/2026-11-30-audit/README.md](reviews/2026-11-30-audit/README.md) | 2026-11-30 independent functional, security, and architecture audit; raw reports, code verification, and prioritized plan. |
| [reviews/2026-11-30-design-review.md](reviews/2026-11-30-design-review.md) | 2026-11-30 external design review (protocol, client/server architecture, frontier comparison), with verification in `reviews/2026-11-30-audit/design-review-verification.md`. |
| [reviews/2026-11-30-audit/p0-progress.md](reviews/2026-11-30-audit/p0-progress.md) | Authoritative remediation status, fixed findings, test evidence, and known boundaries. |
| [reviews/2026-12-02-security-audit-3.md](reviews/2026-12-02-security-audit-3.md) | Third internal security/privacy review of push, invites, group roles, blobs, TLS, and the encrypted state DB. |
| [reviews/2026-12-01-accessibility-review.md](reviews/2026-12-01-accessibility-review.md) | Android and Server GUI accessibility review and verification. |
| [reviews/2026-12-01-ux-review.md](reviews/2026-12-01-ux-review.md) | UX resilience review of error, key-change, MLS, search, and onboarding states. |

## Architecture decision records

| ADR | Decision |
| --- | --- |
| [adr/0001-rust-kotlin-architecture.md](adr/0001-rust-kotlin-architecture.md) | Rust core with a Kotlin/Compose Android client via UniFFI. |
| [adr/0002-server-gui-compose-desktop.md](adr/0002-server-gui-compose-desktop.md) | Compose Desktop server GUI supervising a separate Rust server process. |
| [adr/0003-identity-no-recovery.md](adr/0003-identity-no-recovery.md) | No identity recovery, backup, migration, or multi-device linking in v1. |
| [adr/0004-push-foreground-service.md](adr/0004-push-foreground-service.md) | Android delivery via a foreground service, WebSocket, and server offline queue. |

## Conventions

- Start design changes in the relevant document before changing code.
- Update this index when adding or renaming a document.
- ADR status values are proposed, accepted, superseded, or rejected. An
  accepted ADR can still leave implementation details open, as noted in the
  record.
- Protocol changes require an updated specification and test vectors before
  implementation.
