# Interop matrix (TST-03)

This page records what the interop suite pins and, just as importantly, what it
cannot pin without old binaries or physical devices. The release model itself
lives in [../compatibility.toml](../compatibility.toml); it is the source of
truth, and the test reads the TOML directly rather than a copied summary.

## What is pinned in-process

| Claim | Where it is asserted |
| --- | --- |
| Every listed release uses envelope version 1 and classic suite 1. | `core/tests/interop.rs::compatibility_data_matches_the_protocol_constants`, `current_generation_pairs_share_the_envelope_and_suite` |
| v0.1.2 is a prekey/SPK generation boundary, not an envelope or prekey-bundle version bump. | `legacy_client_on_a_current_relay_is_opk_only`, `legacy_bundle_wire_version_is_not_a_generation_marker` |
| A version mismatch and a suite mismatch are rejected. | `envelope_version_mismatch_is_rejected`, `envelope_suite_mismatch_is_rejected` |
| Unknown envelope/header CBOR fields are rejected. | `unknown_envelope_and_header_fields_are_rejected` |
| Non-canonical CBOR is rejected. | `non_canonical_envelope_is_rejected` |
| OPK sessions are unchanged across the boundary. | `opk_session_is_unchanged_across_the_generation_boundary` |
| An SPK-only session requires the responder identity DH5; a legacy-style initiation that does not bind it fails. | `legacy_spk_only_initiation_without_dh5_fails_against_a_current_responder` |
| Every release pair marked `supported` or `partial` is named by a test; withdrawn pairs are not presented as evidence. | `every_supported_or_partial_release_pair_is_named_by_a_test` |
| TLS 1.2-only clients are rejected, TLS 1.3 is accepted, mixed clients do not downgrade, 0-RTT is disabled, and the published pin equals the served DER. | `server/tests/tls_hardening.rs` |
| A valid signed hello verifies; missing/tampered signatures fail; a server-ID change under an unchanged pin fails; a changed `server_pub` fails; a fresh key cannot replace the pinned identity. | `server/tests/interop.rs` |

Pair coverage follows the generator: a pair is `withdrawn` if either release is
withdrawn, `supported` when both sides use the same generation, and `partial`
when a legacy and a v0.1.2+ side are mixed. Adding a release to
`compatibility.toml` without adding it to the coverage lists in
`core/tests/interop.rs` fails `every_supported_or_partial_release_pair_is_named_by_a_test`.

## Actual legacy binaries (automated)

`scripts/legacy-interop.sh` builds the **real relay binaries** from the
`v0.1.0` and `v0.1.1` tags and a **real client executable** from the tagged
`core` crate (`scripts/legacy/interop_harness.rs`), then runs the v1 flow
against a live relay: setup, auth, invite, bundle fetch, SESSION_INIT, ratchet
text, fetch, accept/decrypt, ack, reply, and mailbox isolation. The second
bundle fetch is also asserted to be SPK-only.

It runs four directions:

| Client core | Relay binary |
| --- | --- |
| `v0.1.0` | current tree |
| current tree | `v0.1.0` |
| `v0.1.0` | `v0.1.1` |
| current tree | `v0.1.1` |

The current relay defaults to v2-only since server 0.1.7, so the legacy
directions start it with `SYNA_REQUIRE_V2_ENVELOPES=0` (the documented
one-release compatibility opt-out). The script also runs the default relay
against the legacy client and asserts the expected refusal:

```
LEGACY_V1_REJECTED 426 v2_required (default v2-only relay)
```

A passing run prints one line per direction, for example:

```
LEGACY_INTEROP_OK server=335b33b1... fingerprint=ca7ad433... session=1c8ee476... init_seq=1 reply_seq=1
```

This closes the "old relay and old client source" half of the manual gap: the
tagged relay binaries accept and serve the current v1 client, and the tagged
core client completes the full v1 exchange against the current relay. The
harness is not the old APK, so it does not prove the old Android UI, group
wake-up, or profile-refresh behaviour.

## Current Android client against legacy relays

`scripts/android-legacy-onboarding.sh` starts a **real relay binary** from the
`v0.1.0` or `v0.1.1` tag with TLS on the host loopback and runs the opt-in
`LegacyRelayOnboardingInstrumentedTest` on the API 30 emulator. The test uses
the app's process-wide `SynaRepository` (not a standalone client): it pins the
scanned certificate, performs admission with the setup code, authenticates,
and checks the stored server ID, pin, and identity-bound token.

Measured on 2026-12-14:

```
LEGACY_ONBOARD server_url=https://10.0.2.2:62547 server_id=6c7d00bb... \
  tls_pin=50ecfbc0... identity=ebc1ef35... token_present=true   # v0.1.1 relay
LEGACY_ONBOARD server_url=https://10.0.2.2:62711 server_id=5231d623... \
  tls_pin=53c3acef... identity=ebc1ef35... token_present=true   # v0.1.0 relay
```

This exercises the shipped pin/TOFU decision, admission transcript, auth
transcript (the old relay uses the certificate fingerprint as its channel
binding), and identity binding against a legacy server. It does not send a
message or exercise group wake-up.

## Manual gap

The following combinations are not claimed by TST-03 yet:

- **The old Android APK itself.** The current APK is exercised against old
  relays (above), but the tagged APK's onboarding UI, setup-link scanning,
  background refresh, and group wake-up are still a manual release check. A
  2026-12-14 manual attempt with the v0.1.1 APK on API 30 against the current
  relay stopped at "The server public key does not match the server identity
  saved on this device" in the manual-field first-connect path; the tagged core
  client and the current APK paths pass. The old UI path is not claimed.
- **PQ/classical pairs.** Hybrid TLS capability advertisement is covered by
  `server/tests/hardening.rs`; a PQXDH/MLS PQ handshake between old and new
  clients belongs to TST-04/PQ-08 and is not part of this matrix.
- **Backup manifests and ownership-transfer consent.** These are behaviour
  changes at the v0.1.2 boundary, not wire-envelope changes, and need the old
  and new applications to observe the user-visible difference.

Because those checks remain manual, TST-03 is recorded as `implemented`, not
`verified`.
