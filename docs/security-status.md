# Syna security status

**Syna is unaudited pre-release software.** It has not had an independent
security audit. Do not use it for sensitive communications yet. This page is the
honest one-page answer to "what does Syna protect, and what does it not?".

Last reviewed: 2026-12-14 · client 0.1.7 / relay 0.1.6.

## At a glance

| Question | Answer |
| --- | --- |
| Are messages encrypted end to end? | Yes. Messages and attachments are encrypted on the device; the relay stores ciphertext. |
| Can the relay read message content? | No. It can read the metadata listed below. |
| Does the relay hide who talks to whom? | Not by default. A negotiated envelope v2 hides the sender-bearing 1:1 header, but the relay still sees the recipient mailbox, group membership, timing, sizes, and IPs; v1 remains the default. |
| Is there an external audit? | No. Internal reviews and tests are not an external audit. |
| Are backups encrypted? | Yes by default: a passphrase archive (Argon2id + AES-256-GCM) or a recipient-sealed archive. A plaintext tree requires an explicit opt-out and prints a warning. |
| Is there post-quantum protection? | Partial and negotiated, not the default: hybrid TLS, PQXDH v2 1:1 establishment, ML-DSA-65 relay identity, and PQ prekeys are used when the relay advertises the capabilities and both peers support them. A v1 peer or relay stays classical-only, and there is no PQ ratchet. |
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
  Android Keystore-backed keys. Chat-list previews use a blind index, so the
  index itself does not store searchable plaintext. Android backup and device
  transfer are disabled.
- **Server identity** is pinned: the client checks the signed server identity
  and fingerprint before authenticating, and a changed identity is rejected.
  When both sides negotiate PQ signatures, the hello and profile are dual-signed
  with Ed25519 and ML-DSA-65; a relay that offers the capability cannot fall
  back to a v1 document.
- **Contact identity continuity.** The client pins the exact signed identity
  document per contact. A legitimate profile update or v1→v2 upgrade advances
  the pin; a changed DH or signing key, a rollback, an equivocation, or a
  downgrade sets a warning and blocks new sends until the user compares the
  safety number and accepts the reviewed document.
- **The relay cannot forge messages.** Content integrity comes from the
  end-to-end protocol, not from trusting the relay.
- **Deletion is best effort on the device.** Disappearing messages and group burn
  expire local copies; a recipient can always keep a copy.

## What is not protected

- **Metadata.** By default the relay sees sender and recipient IDs, group IDs
  and epochs, membership, display names, group names, avatars, server profile,
  attachment blob IDs, timing, sizes, and IPs. A negotiated v2 envelope hides
  the sender-bearing 1:1 header from the relay, and the relay stores v2 bytes
  opaquely, but v1 remains the default and the recipient mailbox, group
  fan-out, timing, sizes, and IPs remain visible. There is no mixnet or cover
  traffic.
- **Endpoint compromise.** Malware, root, an unlocked device, a malicious
  accessibility service, screenshots, notification previews, and clipboard
  readers can see plaintext. Keystore limits key extraction, not key use.
- **Compromised recipients.** A recipient can screenshot, forward, or publish
  anything. E2EE is not DRM.
- **Metadata hiding in groups.** MLS groups fan out through the relay, so the
  relay sees the roster and each fan-out copy. Full membership hiding is not
  implemented.
- **Post-quantum adversaries.** TLS hybrid key exchange, PQXDH v2 1:1
  establishment, ML-DSA-65 relay identity, and PQ prekeys protect the stages
  that negotiate them. A pair gets them only when the relay advertises
  `pqxdh`/`pq-signatures` and both peers support them; a v1 peer or relay gets
  classical-only protection, and the Security row says so. There is no
  post-quantum ratchet: a recorded classical-only session, or a session whose
  later compromise exposes classical ratchet state, is not covered against a
  future quantum computer.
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
- **Server backups and host root.** A backup contains the server identity seed,
  TLS private key, sender-tag key file, bearer-token digests, ciphertext, and
  metadata. It is sealed by default, so an off-host archive needs the passphrase
  or recipient private key; a host root during a backup run can still read the
  live database, the running relay, and the passphrase/key files.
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
2. The post-quantum work is negotiated, not the default: a v1 peer or relay gets
   classical-only protection, the device-level v2 upload/fetch proof is still
   pending, and there is no post-quantum ratchet.
3. Relay 0.1.7 defaults to v2-only envelopes and requires client 0.1.7 or
   later; older clients get `426 v2_required`. The one-release compatibility
   opt-out `SYNA_REQUIRE_V2_ENVELOPES=0` still accepts v1 when a mixed fleet
   needs it, and group membership/fan-out remain visible to the relay. Sealed
   delivery tokens exist behind `SYNA_SEALED_SENDER=1`, but the Android token
   exchange/UX is not wired, so the default still authenticates the sender.
4. Key transparency ships as identity pins, signed checkpoints, and safety
   numbers, not as an append-only public log. A relay that serves a consistent
   split view is limited by out-of-band comparison, not by a global log.
5. TLS channel binding uses a per-connection RFC 9266 exporter by default when
   the relay advertises `tls-exporter`; a relay that does not keeps the
   certificate-fingerprint fallback. The relay verifies the exporter on every
   authenticated request.
6. Classical one-time prekeys are best-effort; the PQ prekey pool uses an
   atomic claim. A relay can still exhaust or withhold prekey material.
7. Keystore security level and device posture are surfaced in Settings, but
   keys are not auth-bound and no attestation is verified.
8. Padding and a uniform send delay reduce size and timing leakage; there is no
   cover traffic, so count, recipients, bucket, and coarse timing remain
   observable.

## What you should do

- Run your own relay, or use one run by someone you trust with metadata.
- Compare safety numbers out of band for high-value contacts.
- Keep the backup passphrase or recipient private key off the relay host, and
  do not use the plaintext opt-out unless you have another control.
- Keep the device locked and patched, and do not use a rooted device.
- Treat the current release as test software, not as a security product.

## How this page stays true

This page is checked by `python3 scripts/security-claims.py` (no unqualified
claim), and its claims are tied to the threat model and the control register.
If the code and this page disagree, the code wins and this page is a bug. The
policy for what may be claimed is in
[claims-policy.md](security/claims-policy.md).
