# v2-default rollout plan (MET-13)

Status: **prepared, not enabled by default.** This page is the release decision
and operator runbook for turning the current capability-gated v2 layout into the
relay default. It does not move a version, tag, or the default in this tree.

## Where the tree is today

- A current client offers `header-confidentiality`; a relay that accepts it
  advertises the capability and stores v2 envelopes opaquely.
- A current 1:1 session is v2 when both sides negotiate it. The relay still
  accepts v1 from older clients, so a default deployment can hold v1 rows whose
  plaintext header names the sender.
- `SYNA_REQUIRE_V2_ENVELOPES=1` is the canary switch. It refuses v1 setup,
  v1 prekey updates, non-negotiating fetches, and v1 envelopes with
  `426 v2_required`; v2 paths continue to work.
- The sender-tag key is a 0600 sibling file. A database-only dump cannot
  recompute tags; a backup/host copy containing the key still can.

## What "default v2" means

It means a relay release that sets the v2-only policy **on by default**, so a
new 1:1 envelope cannot be v1 at all. It is not the same as the current
capability negotiation: old clients will be refused with `426 v2_required` and
must upgrade. That is a deliberate minimum-client-version change.

## Prerequisites before the default flips

1. **Minimum client version.** The compatibility matrix names 0.1.7 (the
   current client) as the minimum for a v2-only relay. Older releases are not
   supported against that relay, even where their wire format is otherwise
   readable. The release notes and download page must say so before the default
   changes.
2. **Canary evidence.** Run one relay with
   `SYNA_REQUIRE_V2_ENVELOPES=1` for at least one release cycle. Watch the
   aggregate `v2_required_total` counter in `GET /v1/ops/metrics` (loopback or
   private peer, `SYNA_OPS_METRICS=1`). A non-zero count means clients older
   than the minimum are still active; do not flip the default yet.
3. **Drain and inspect.** Confirm the relay has no live v1 envelopes to serve.
   A v2-only relay must not keep a v1 queue for a client that can no longer
   fetch it. Existing v1 rows can be delivered before the flip, or retained only
   for a documented read window with an explicit exception.
4. **Backup and key custody.** Take a sealed backup after the sender-tag key is
   in its sibling file. The restore drill must pass in both passphrase and
   recipient modes; the key file is part of the backup, and losing it fails
   closed.
5. **Release mechanics.** A default flip is a server release with its own
   version/tag (`server-v*`), not a client rebuild. Do not move a published tag.
   The client-only release path stays independent.

## Rollout sequence

1. Merge the v2-only switch and the canary metric; keep the default off.
2. Enable the switch on one canary relay; monitor `v2_required_total` and the
   426 rate. Keep the switch off everywhere else.
3. When the canary has no v1 refusals for a full release cycle, publish the
   server release with the default on. Keep an explicit operator opt-out for one
   release (the inverse switch must be documented and tested before shipping).
4. Update the compatibility page and README minimum version in the same release.
5. After one further release, remove the opt-out and retire v1 send support
   entirely. v1 **read** support may last one more release, with a removal date.

## Rollback

- Before the default flips: unset `SYNA_REQUIRE_V2_ENVELOPES` on the canary.
- After the default flips: the release must expose an explicit opt-out that
  restores v1 acceptance. Restoring an older binary is not a rollback path on a
  newer schema (see `docs/server.md`); restore the pre-upgrade backup or use the
  documented opt-out.
- A rollback never rewrites the sender-tag key or merges it back into the
  database.

## Acceptance for the default release

- A fresh relay with only minimum-version clients stores no v1 envelope rows.
- A stored v2 envelope plus a database-only dump cannot name the sender; the
  sender-tag key is outside the database.
- A v1 client receives `426 v2_required` and a clear upgrade message.
- The compatibility page names the minimum client and does not omit older
  releases; it marks them unsupported against a v2-only relay.
- The canary metric, backup/restore, and rollback opt-out are tested in CI and
  the restore drill.

## What this does not claim

- It does not provide a post-quantum ratchet, sealed sender, multi-device
  per-device wrapping, or group-membership hiding.
- It does not make a key-file-inclusive host/backup copy safe to publish: the
  key is key material and must be protected like the server seed.
