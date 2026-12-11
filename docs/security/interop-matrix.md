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

## Manual gap

The following combinations cannot be exercised honestly in-process on this
branch, so they are **not** claimed by TST-03 yet:

- **Actual v0.1.0/v0.1.1 binaries.** The legacy client is simulated by the one
  code path that differs at the boundary: an SPK-only initiation that does not
  bind responder identity DH5. Running the old APK/relay binaries, including
  their prekey/profile refresh and group-wakeup behaviour, is a manual release
  check.
- **Android client ↔ relay pairs.** The Rust suite exercises the relay and core
  library. The client's own pin/rotation/identity-binding logic is covered by
  JVM tests (`ServerIdentityBindingTest`, `TlsPinRotationTest`) but not by a
  real device talking to an old relay.
- **PQ/classical pairs.** Hybrid TLS capability advertisement is covered by
  `server/tests/hardening.rs`; a PQXDH/MLS PQ handshake between old and new
  clients belongs to TST-04/PQ-08 and is not part of this matrix.
- **Backup manifests and ownership-transfer consent.** These are behaviour
  changes at the v0.1.2 boundary, not wire-envelope changes, and need the old
  and new applications to observe the user-visible difference.

Because those checks remain manual, TST-03 is recorded as `implemented`, not
`verified`.
