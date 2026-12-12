# Syna security status

**Syna is unaudited pre-release software.** It has not had an independent
security audit. Do not use it for sensitive communications yet. This page is the
honest one-page answer to "what does Syna protect, and what does it not?".

Last reviewed: 2026-12-10 · client 0.1.7 / relay 0.1.6.

## At a glance

| Question | Answer |
| --- | --- |
| Are messages encrypted end to end? | Yes. Messages and attachments are encrypted on the device; the relay stores ciphertext. |
| Can the relay read message content? | No. It can read the metadata listed below. |
| Does the relay hide who talks to whom? | No: the relay sees sender and recipient, group membership, timing, sizes, and IPs. |
| Is there an external audit? | No. Internal reviews and tests are not an external audit. |
| Are backups encrypted? | Not by default. Server backups are plaintext file trees; encrypt them before moving them off-host. |
| Is there post-quantum protection? | No. Not for transport, not for message content. |
| Is there account recovery or multi-device? | No. Losing the device loses the identity. |

## What is protected

- **Message and attachment content** is encrypted on the sending device and
  decrypted only on the recipient's device. The relay stores ciphertext and
  cannot decrypt it with its own keys.
- **Identity keys and session keys** are generated on the device and are not
  exported to the relay. The Syna ID is derived from the identity signing key,
  so a document with a different key for the same ID is rejected.
- **Group membership changes** are signed by the acting owner/admin and are
  verified by clients. A malicious relay cannot silently invent membership.
- **Local state** (message rows, attachment cache) is encrypted at rest with
  Android Keystore-backed keys. Android backup and device transfer are disabled.
- **Server identity** is pinned: the client checks the signed server identity
  and fingerprint before authenticating, and a changed identity is rejected.
- **The relay cannot forge messages.** Content integrity comes from the
  end-to-end protocol, not from trusting the relay.
- **Deletion is best effort on the device.** Disappearing messages and group burn
  expire local copies; a recipient can always keep a copy.

## What is not protected

- **Metadata.** The relay sees sender and recipient IDs, group IDs and epochs,
  membership, display names, group names, avatars, server profile, attachment
  blob IDs, timing, sizes, and IPs. The network sees TLS endpoints and traffic
  shape. There is no sealed sender, mixnet, or cover traffic.
- **Endpoint compromise.** Malware, root, an unlocked device, a malicious
  accessibility service, screenshots, notification previews, and clipboard
  readers can see plaintext. Keystore limits key extraction, not key use.
- **Compromised recipients.** A recipient can screenshot, forward, or publish
  anything. E2EE is not DRM.
- **Metadata hiding in groups.** MLS groups fan out through the relay, so the
  relay sees the roster and each fan-out copy. Full membership hiding is not
  implemented.
- **Post-quantum adversaries.** A recorded session could be decrypted by a future
  quantum computer. TLS hybrid key exchange, PQXDH, PQ identity, and a PQ
  ratchet are all post-v1 work and are **not** present.
- **TLS channel binding.** The shipped client authenticates with a
  per-connection RFC 9266 exporter by default when the relay advertises
  `tls-exporter`; the relay recomputes and verifies it on the connection that
  carries the request. A relay that does not advertise the capability keeps the
  pinned certificate fingerprint, so a TLS-terminating proxy is not a supported
  deployment for those relays.
- **Hardware-backed key guarantees.** Keys use Android Keystore where available,
  but Syna does not require StrongBox or an auth-bound key, does not verify key
  attestation, and does not detect a software-backed Keystore. A rooted or
  compromised OS is outside the guarantee.
- **Compromised or malicious server operator.** They can withhold, delay, or
  partition messages, and they see all of the metadata above. They still cannot
  forge message content or identity signatures without client keys.
- **Server backups and host root.** Backups are plaintext and include the server
  identity and TLS keys; a host root can read ciphertext, metadata, and the audit
  log.
- **Deletion and old media.** Deleting a message or account removes rows and
  unlinks files; it does not securely overwrite freed pages, the WAL, filesystem
  snapshots, or backups.
- **Availability and abuse.** A self-hosted relay can be blocked, seized, or
  overloaded. Invites and rate limits reduce abuse; they do not eliminate it.

## Current known gaps

The full list with acceptance criteria is the
[security checklist](security-upgrade-checklist.md); the risk narrative is the
[threat model](threat-model.md). The most user-relevant gaps today:

1. No external audit and no Apple notarization.
2. No encryption for server backups by default.
3. TLS channel binding uses a per-connection RFC 9266 exporter by default when
   the relay advertises `tls-exporter`; a relay that does not keeps the
   certificate-fingerprint fallback. The relay verifies the exporter on every
   authenticated request.
4. One-time prekeys are best-effort, not an atomic pool.
5. No post-quantum protection anywhere.
6. Local message index stores peer/group IDs and timestamps in clear.
7. Keystore security level is not surfaced and keys are not auth-bound.
8. No key transparency, sealed sender, or traffic-analysis resistance.

## What you should do

- Run your own relay, or use one run by someone you trust with metadata.
- Compare safety numbers out of band for high-value contacts.
- Encrypt server backups yourself before moving them off-host.
- Keep the device locked and patched, and do not use a rooted device.
- Treat the current release as test software, not as a security product.

## How this page stays true

This page is checked by `python3 scripts/security-claims.py` (no unqualified
claim), and its claims are tied to the threat model and the control register.
If the code and this page disagree, the code wins and this page is a bug. The
policy for what may be claimed is in
[claims-policy.md](security/claims-policy.md).
