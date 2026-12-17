# Syna server v0.1.7 — v2-only relay default

> **Release status — 2026-12-17.** Server v0.1.7 is a **server-only release**;
> the Android client stays at v0.1.7. It defaults the relay to v2 envelopes and
> requires client 0.1.7 or later. `SYNA_REQUIRE_V2_ENVELOPES=0` is the
> one-release compatibility opt-out for a mixed fleet.

Self-hosted, end-to-end encrypted messaging for small circles. One Android
client, one Rust relay, and a desktop server console.

> **Unaudited pre-release.** Syna v1 Community has not had an external security
> audit. Do not use it for sensitive communications. The Android APK is
> self-signed and the desktop packages are unsigned.

## Highlights

- **v2-only default (MET-13).** New relays refuse v1 setup/invite bundles, v1
  prekey updates, non-negotiating bundle fetches, and v1 envelopes with
  `426 v2_required`. v2 admission, prekey, fetch, and envelope paths continue to
  work for client 0.1.7.
- **Compatibility opt-out.** `SYNA_REQUIRE_V2_ENVELOPES=0` keeps v1 acceptance
  for one release while a mixed fleet upgrades. The startup log prints the
  active envelope policy.
- **Canary metric.** `v2_required_total` in `/v1/ops/metrics` counts refused v1
  requests (still aggregate-only and loopback/private-peer gated).
- **Sender-tag key outside the database (MET-03).** The relay stores the
  32-byte sender-tag key in `syna.db.sender-tag.key` (mode 0600), migrates an
  old `server_meta` row on first open, and fails closed if the file is missing.
  Backups include the key file and restore verifies it.
- **Compatibility page.** Older clients are marked incompatible with relay
  0.1.7; the client minimum is 0.1.7. Every release from 0.1.0 remains listed.

## Upgrade notes

1. Back up the 0.1.6 data directory with a sealed backup before upgrading.
2. Upgrade the Android client to 0.1.7 or later before starting relay 0.1.7
   if your users are all on the current client.
3. If you have a mixed fleet, start with `SYNA_REQUIRE_V2_ENVELOPES=0` and
   watch `v2_required_total` after removing the opt-out.
4. Old v1 rows from 0.1.6 are not rewritten; drain them or keep the opt-out
   until old clients have upgraded.
5. Restore requires the `syna.db.sender-tag.key` file as well as the database.

## Artifacts

Server packages only (`server-v0.1.7`); no Android APK is rebuilt for this
release. Verify checksums and the Sigstore bundle using the usual release
transparency checklist.
