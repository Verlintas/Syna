# ADR 0005: Transport ownership — moving the client TLS/WS stack into Rust

- **Status:** Accepted; stages 1–3 shipped; stage 4 first half shipped 2026-12-12 (the Rust transport is the default whenever the relay advertises `tls-exporter`; OkHttp remains the compatibility fallback). OkHttp sunset and the minimum-client-version gate remain pending.
- **Date:** 2026-12-11 (stage 4 updated 2026-12-12)
- **Source of truth:** [../00-decisions.md](../00-decisions.md)
- **Related controls:** SRV-01 (RFC 9266 exporter binding), SRV-02 (TLS hardening), PQ-08 (hybrid TLS), CLI-07 (network posture)

## Context

Today the Android client uses OkHttp 4.12 for HTTP and the event WebSocket. OkHttp
owns the TLS session, and the app can see only a `Handshake`: TLS version,
cipher suite, and peer certificates. It cannot compute an RFC 9266
`tls-exporter` channel binding, and on API 30 the platform Conscrypt exposes no
per-connection group either (measured; see [../transport.md](../transport.md) §3.1).

The auth transcript already carries a 32-byte `tls_exporter` field
(`core/src/auth.rs`), but the client fills it with the **pinned certificate
fingerprint** (or zeroes in local HTTP development). That binds authentication to
the certificate, not to the TLS channel: a TLS-terminating proxy that holds the
certificate can re-originate the connection, and nothing in the protocol notices.
The relay also cannot verify the value it receives, so it cannot require a real
exporter.

This is the last open item in gate G3 and the reason PQ-08 cannot be closed from
the client side.

## Options

### A. Bundle a Conscrypt that exposes the group, keep OkHttp

`conscrypt-android` 2.9.0 exposes `Conscrypt.getGroupName(SSLSession)`, which
solves *negotiated-group reporting* but **not** the exporter: JSSE has no
`exportKeyingMaterial`. It also replaces the platform provider, which is a
security-sensitive change on its own.

- Closes: PQ-08's client-side group reporting.
- Does not close: SRV-01.

### B. A small Rust TLS/WebSocket client behind the FFI (recommended)

Move transport into `core`/`ffi` using `rustls` + `tokio-tungstenite`, and keep
OkHttp only as a fallback during migration.

- Closes: SRV-01 (the connection exposes `export_keying_material`), PQ-08
  (rustls offers `X25519MLKEM768` and exposes the negotiated group), and
  simplifies pinning (one `ServerCertVerifier` in Rust instead of JSSE trust
  managers).
- Costs: a new FFI surface (request/response streaming, cancellation, timeouts,
  proxy support), duplicate HTTP logic during migration, and a much larger
  audit surface in `core` (TLS, HTTP, WebSocket framing).
- Risk: a bug in the new stack is a total connectivity failure; the migration
  must be feature-flagged and rollback-able per release.

### C. Keep OkHttp; bind auth to a server-chosen per-connection nonce only

The relay already signs a fresh nonce in `GET /v1/server`, and the client signs
the transcript. This detects replayed hellos but not a certificate-holding
terminator, because the nonce is not bound to the TLS channel.

- Cheapest, but does not meet SRV-01's acceptance and must not be described as
  exporter binding.

## Decision

Adopt **B**, in stages, behind a relay capability advertisement. `tls-exporter` binding
may be claimed only while the relay recomputes the exporter on every
authenticated request and rejects a mismatch; that half is in place, and the
capability is advertised only while the relay's own rustls listener is active.
As of stage 4 the shipped client default follows that advertisement: a relay
that offers `tls-exporter` receives a real per-connection exporter, and a relay
that does not keeps the certificate-fingerprint binding. The fallback is still
linked for the remaining sunset step.

## Migration plan

1. **Protocol scaffolding (no behaviour change).**
   - Add `core::transport_binding::TransportBinding` with `Fingerprint`,
     `Exporter`, and `Development` variants.
   - The auth transcript keeps its 32-byte field; the client picks the variant.
   - Relay gains `SYNA_REQUIRE_TLS_EXPORTER=1`: when set, an auth request whose
     binding is not an exporter is rejected with `401 exporter_required`. This
     is a fail-closed deployment switch for operators who terminate TLS in Rust.
   - Capability `tls-exporter` is **not** advertised yet: the relay still cannot
     verify the value, and advertising it would be a lie.
2. **Rust HTTP client (behind `--features rust-transport`).**
   - `rustls` 0.23.48 + `tokio-tungstenite`; reuse the relay's KX order and
     pinning verifier.
   - Expose one FFI call per request with streaming bodies and cancellation.
   - Run the full protocol test suite against both stacks (differential).
3. **Exporter binding (relay half shipped 2026-12-12).**
   - Client computes `export_keying_material(b"syna-tls-exporter", nonce, 32)`
     and sends it as the binding. The canonical ASCII label lives in
     `core::transport::EXPORTER_LABEL`; an earlier draft of this ADR contained
     a Cyrillic `а` (U+0430) homoglyph, which is not used.
   - The relay's own `tokio-rustls` + `hyper-util` listener keeps each
     `ServerConnection` alive for the connection and recomputes the exporter
     for the auth nonce on every authenticated request; mismatch or a value
     from another connection is `401 exporter_required`.
   - Capability `tls-exporter` is advertised only when that listener is active,
     so the advertisement cannot outrun the verifier. Legacy fingerprint
     bindings remain accepted unless `SYNA_REQUIRE_TLS_EXPORTER=1`.
4. **Default and sunset.**
   - ~~Make the Rust stack the default for one release with the OkHttp
     fallback.~~ Shipped 2026-12-12: `chooseAuthTransport` selects Rust for
     HTTPS connections with a pin whenever the relay advertises the exact
     `tls-exporter` capability, and keeps OkHttp for relays that do not. A
     Rust failure logs and shows a non-fatal warning, then retries the
     fingerprint path. The user-facing `rustTransportEnabled` setting is
     removed; only the debug-only test override remains.
   - Then remove the fallback. Old clients keep fingerprint binding until the
     minimum supported version moves; a default relay keeps accepting
     fingerprint bindings while it advertises, and `SYNA_REQUIRE_TLS_EXPORTER=1`
     makes it reject them. The relay logs the binding kind at startup and per
     auth failure.

## Rollback

- The selection follows the relay capability, not a release flag; a debug-only
  override and the fallback stack stay linked until the sunset.
- A relay that rejects the new binding is detected at startup by the client
  (capability + first auth), which falls back with a visible warning rather than
  locking the user out.
- No database migration is involved; the change is transport-only.

## Consequences

- **Positive:** real channel binding, one TLS implementation to audit, PQ
  negotiation and group reporting in one place, simpler pinning.
- **Negative:** substantial new FFI and networking code in the audited core; a
  second HTTP stack during migration; more build/NDK surface.
- **Neutral:** the E2EE payload, metadata visibility, and relay behaviour are
  unchanged. This does not make the relay blind to who sends what (that is
  MET-13).

## What must be true before this is "done"

- ~~The relay verifies a real exporter on every authenticated request and
  rejects a fingerprint-only binding when the client claims the capability.~~
  Shipped: the relay recomputes the exporter from its rustls connection on every
  authenticated request and rejects a mismatch; `SYNA_REQUIRE_TLS_EXPORTER=1`
  rejects fingerprint and development bindings.
- ~~A MITM that terminates TLS with the pinned certificate is detected in an
  integration test.~~ Shipped: `server/tests/tls_exporter.rs` derives the
  exporter on connection A and sends it on connection B; the relay rejects it.
- ~~The shipped client default sends a real exporter to a relay that
  advertises the capability.~~ Shipped 2026-12-12:
  `AuthTransportPolicyTest` proves the default selection, and
  `server/tests/tls_exporter.rs` proves the same Rust transport derives the
  exporter on the live connection and that the relay accepts it; the Android
  repository falls back with a visible warning only when the Rust connection
  fails.
- PQ-08's client side negotiates `X25519MLKEM768` on the supported device
  matrix, with a documented fallback.
- The OkHttp path is removed and the minimum supported client version is
  bumped in [../compatibility.toml](../compatibility.toml). Not required for
  the default flip: the client follows the capability, so old relays keep the
  fingerprint binding and old clients keep working against a default relay.
