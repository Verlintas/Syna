# Key compromise runbook

This runbook covers every long-lived secret a Syna deployment or release
depends on. For each one it states what the secret protects, how a compromise
is detected, how to contain it, how to rotate it, what clients must be told,
and how to roll back if the rotation itself goes wrong.

Read the whole section for the affected key before acting. Several steps are
irreversible from the relay's point of view (clients pin the old value and will
refuse the new one without a notification path), so the order matters.

| Secret | Where it lives | Blast radius if stolen |
| --- | --- | --- |
| Server identity seed (Ed25519) | `server_meta.server_seed` in `syna.db` | an attacker can sign server hellos and profiles as this relay |
| TLS private key | `tls/key.pem` | an active MITM can impersonate the relay to clients that do not pin, and can decrypt captured sessions |
| Owner/admin bearer tokens | `tokens` table in `syna.db` | full owner API access to that relay |
| Release signing key (container/APK attestation, Sigstore identity) | CI secret store, offline machine | an attacker can publish a release that verifies |
| Android signing key | private keystore, `scripts/android-release-signing-cert.sha256` pins the certificate | an attacker can publish an APK that installs as an update |
| Backup passphrase | operator-held file, mode `0600` | every sealed backup becomes readable; the archive contains the server seed and TLS key |

Related documents: [backup and restore](backup.md),
[transport and TLS binding](../transport.md),
[release process](../release.md),
[threat model](../threat-model.md).

## 0. Common first hour

1. **Write down the time.** Every later step refers to "before the incident" —
   that boundary is the moment you learned of the compromise, not the moment
   you rotate.
2. **Preserve evidence.** Copy the affected files and the last 14 days of relay
   logs to an evidence directory before you rotate anything. Rotating destroys
   the only proof of how the key was used.
3. **Stop the bleeding, then decide.** If the host is compromised, take the
   relay offline. If only one file leaked (for example a backup archive on
   object storage), keep the relay up and rotate that one key.
4. **Record the incident** in the same format as
   [OPS-02](../security-upgrade-checklist.md): detection, containment,
   rotation, notification, rollback, and follow-up actions with owners.
5. **Do not restore an old backup to "undo" a compromise.** An old backup
   contains the old seed, the old TLS key, and old tokens. Restoring it puts the
   compromised material back.

## 1. Server identity seed

**Protects.** The relay's Ed25519 identity. `server_id` is derived from the
public key, and clients pin it. The seed signs server hellos, server profiles,
and the setup link.

**Detection.**

- Two different TLS fingerprints or server IDs are observed for the same
  advertised URL.
- A client reports a server-ID change without an operator-announced rotation.
- `server_meta` shows a `server_seed` row that does not match the value the
  operator recorded at provisioning, or the database was modified outside the
  relay (compare `syna.db` mtime against the audit log).
- A backup archive, or a copy of `syna.db`, was readable by someone who should
  not have had it.

**Containment.**

1. Take the relay offline. A relay whose seed is stolen can be cloned
   byte-for-byte; anything it serves from now on is untrusted.
2. Preserve `syna.db` and the logs.
3. Assume every bearer token in that database is compromised and every member
   list is known to the attacker.

**Rotation.** There is no online rotation: the server ID *is* the seed's public
key, and v1 has no identity-continuity proof. Rotation is a deliberate,
announced re-provision:

1. Create a fresh data directory (`SYNA_DATA_ROOT=/srv/syna-new`) and start the
   relay once so it generates a new seed and TLS pair.
2. Record the new `Server ID` and `TLS fingerprint` from startup output.
3. Decide whether data moves with you:
   - **Fresh relay** (recommended after a real compromise): no data moves.
     Members re-admit to the new server with a new setup code or invite.
   - **Data migration**: copy `blobs/`, `avatars/`, and the non-secret parts of
     the database you still trust, and let the new relay re-register members.
     Do not copy `server_meta.server_seed`, `tokens`, or `tls/`.
4. Destroy the old seed and TLS key: stop the old process, then
   `shred -u` the old `syna.db` and `tls/key.pem` (or destroy the volume).
5. Record the new values in the operator's runbook.

**Client notification.** Clients pin the server ID and TLS fingerprint and will
reject the new relay until a human re-adds it. Announce the rotation out of band
(the same channel used for the setup link), with:

- the old and new server IDs,
- the old and new TLS fingerprints,
- the effective time,
- an explicit statement that the change was planned and why.

Never send that announcement through the compromised relay.

**Rollback.** Rotation is one-way by design: putting the old seed back
re-establishes the compromise. If the rotation was a false alarm, the safe
rollback is to keep the new identity and re-admit members, not to restore the
old one. If the new relay is broken for an unrelated reason, restore a backup
taken *after* the rotation.

## 2. TLS private key

**Protects.** The transport between clients and relay. Clients pin the
certificate SHA-256 fingerprint (see [transport.md](../transport.md)).

**Detection.**

- `tls/cert.pem` or `tls/key.pem` mtime changed outside a planned rotation.
- The certificate fingerprint printed at startup differs from the value
  recorded at provisioning.
- A client reports a pin mismatch.
- The TLS directory or a backup archive containing it was exposed.

**Containment.**

1. If the host is not compromised, keep the relay running: an attacker with the
   key still cannot serve clients that pin, so the practical risk is a
   targeted MITM against a client that has not pinned yet.
2. If the key was used against a client (observed MITM, unexpected certificate),
   take the relay offline and treat the relay database as exposed.

**Rotation.**

1. Stop the relay.
2. Move the old pair aside: `mv tls tls-old-$(date +%s)`.
3. Start the relay: `tls::ensure` generates a fresh self-signed pair on first
   start and applies `0600`.
4. Record the new `TLS fingerprint` from startup output.
5. Destroy the old directory (`shred -u tls-old-*/key.pem`, then remove the
   directory).
6. Re-run a backup so the new material is in the latest sealed archive, and
   delete archives that still contain the old key.

**Client notification.** Clients must re-pin. Announce the old and new
fingerprints out of band, before members reconnect, and expect a pin-mismatch
warning on the first connection attempt from a client that has not updated.
Clients that support accepting a new pin should do so only after the operator's
message.

**Rollback.** The old pair is kept until the new one is verified by at least one
client. To roll back within the maintenance window, stop the relay, move the
new `tls` aside, and move the old directory back. After the old key has been
destroyed, rollback means generating another new pair and re-announcing.

## 3. Owner and admin bearer tokens

**Protects.** The owner/admin API surface: invites, bans, member listing, owner
transfer, audit log.

**Detection.**

- An admin action in the audit log that nobody performed.
- A token value appears in a log, a shell history, a screenshot, or a support
  bundle.
- A `tokens` row exists for an identity that was deleted or banned.

**Containment.**

1. Revoke every token: `sqlite3 syna.db "DELETE FROM tokens;"`. Every client is
   logged out once; this is the intended response, not a bug.
2. Review `audit` and `bans` for actions performed with the stolen token, and
   reverse any that were not authorised.
3. If the owner account itself is suspect, transfer ownership to a known-good
   identity with `POST /v1/owner/transfer` from the current owner, or from a
   local shell if the owner is unavailable (see
   [self-hosting.md](../self-hosting.md)).

**Rotation.** Tokens are minted per login; there is no long-lived token to
rotate. Revoking all of them is the rotation. Re-authenticate clients
deliberately, one at a time, and watch the audit log while they do.

**Client notification.** Tell members their sessions were ended and why. Do not
include token values, and do not send the message through a channel you believe
is compromised.

**Rollback.** None needed: revoked tokens cannot be un-revoked, and re-login is
the recovery path. If a legitimate admin lost access, issue a new invite and
re-admit them.

## 4. Release signing key and release identity

**Protects.** The published artifacts: container image signatures, build
attestations, and the checksums published with a release.

**Detection.**

- A release tag, image digest, or attestation exists that no maintainer
  created.
- `gh attestation verify` succeeds for an artifact whose checksum does not
  match the release notes.
- CI logs show a signing step with an unexpected identity.

**Containment.**

1. Do not delete the evidence: keep the forged artifacts and attestations.
2. Mark the release as compromised in the release notes and on the download
   page.
3. Revoke the signing identity (GitHub environment secret, OIDC identity, or
   the offline key) and rotate it.
4. Re-publish the affected release from a clean checkout with the new identity,
   bumping nothing except the build metadata.

**Rotation.** Use the procedure in [release.md](../release.md). Publish the new
public key or identity, and keep the old one published as *revoked* so verifiers
can distinguish old-but-genuine artifacts from new forgeries.

**Client notification.** Publish a security advisory naming the affected
versions and the new verification values, and state explicitly that artifacts
signed with the revoked key must not be installed.

**Rollback.** A release cannot be un-published from caches. Rollback means
re-publishing under a new version with the new key and marking the old version
as revoked.

## 5. Android signing key

**Protects.** APK/AAB authenticity and update continuity. The certificate
SHA-256 is pinned in `scripts/android-release-signing-cert.sha256` and verified
by `scripts/verify-apk-release.sh`.

**Detection.**

- An APK is published whose certificate hash differs from the pinned value.
- Play Console or a distributor reports an upload from an unknown account.
- The keystore, its password, or the CI secret is exposed.

**Containment.**

1. Treat every APK signed with that key as potentially forged from the moment
   of exposure.
2. Rotate the key and use Android's key-rotation (APK Signature Scheme v3) if
   the original key is still under control; if it is not, the package name must
   change or the distributor must be asked to reset the upload key.
3. Update `scripts/android-release-signing-cert.sha256` and
   `docs/release.md` with the new fingerprint in the same commit as the first
   artifact signed with it.

**Client notification.** Announce the new certificate fingerprint and the
minimum version users must install. Users cannot silently update across a
different signing identity, so the message must tell them to uninstall and
reinstall from the official source, and must warn that any build signed with
the old key after the incident is not ours.

**Rollback.** Keep the old key available only if it is confirmed uncompromised
and the rotation was procedural. If the key leaked, there is no rollback: the
old identity is permanently untrusted.

## 6. Backup passphrase

**Protects.** Every sealed backup archive: the database (including the server
seed), the TLS key, blobs, and avatars.

**Detection.**

- The passphrase file was readable by another account, committed to a
  repository, pasted into a ticket, or stored next to the archives.
- An archive appears in a location the operator did not put it.

**Containment.**

1. Assume every archive sealed with that passphrase is readable by the
   attacker.
2. Treat the server seed and TLS key as compromised and follow sections 1 and 2
   for the *newest* archive, because the archive contains them.
3. Remove the exposed archives from shared storage after copying them to an
   evidence location.

**Rotation.**

1. Generate a new passphrase file (`umask 077`, `0600`).
2. Take a fresh sealed backup with the new passphrase and verify it with
   `syna-server --verify`.
3. Delete every archive sealed with the old passphrase, or re-seal from a
   trusted plaintext tree if one still exists locally. Re-sealing is only safe
   if the tree itself was never exposed.
4. Run `scripts/restore-drill.sh` to confirm the new passphrase restores.

**Client notification.** None for members: the passphrase is an operator
secret. Inform the operations team and the incident record.

**Rollback.** Keep the previous passphrase file until the new one has restored
successfully at least once. Two passphrases are safer than one lost archive.

## 7. After any rotation

- Re-run `scripts/restore-drill.sh`; a rotation that breaks restore is not
  finished.
- Take a fresh sealed backup, verify it, and confirm the old archives are gone.
- Update the operator's recorded server ID, TLS fingerprint, and passphrase
  location.
- Write the follow-up actions (what would have detected this sooner) into the
  incident record, and file any new control in
  [security/controls.toml](controls.toml).

## 8. What this runbook cannot guarantee

- **No detection of a quiet key theft.** A seed or TLS key copied without use
  produces no log line; the detection steps only catch evidence of use or
  custody loss. Compare recorded fingerprints on a schedule instead.
- **No protection against a compromised host.** Root on the relay can rewrite
  the audit chain, the binaries, and this runbook. Rotate from a known-clean
  machine and treat host output as untrusted.
- **No recovery of a lost server identity or Android signing key.** There is no
  escrow by design; losing either means re-provisioning the relay or shipping a
  new application identity.
- **No client notification channel outside Syna itself.** Members learn about a
  rotation from the operator through a channel the operator trusts; Syna cannot
  prove the notice is genuine.
- **No guarantee that a rotation restores trust.** Clients that pinned the old
  value reject the new one until the announced rotation path is followed.

