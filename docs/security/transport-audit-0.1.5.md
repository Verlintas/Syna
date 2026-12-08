# Android transport review — 0.1.5

Scope: the Android client's REST/WebSocket transport (`SynaApi.kt`,
`SynaRepository.kt`), server URL handling, TLS pinning/rotation, release
manifest networking, and background delivery. The relay's rustls configuration
and relevant server tests were also reviewed.

## Verified controls

- **TLS 1.3 relay, modern TLS client.** The relay uses rustls with TLS 1.3 only
  (`server/src/tls.rs`). The Android client now restricts HTTPS calls to
  OkHttp `ConnectionSpec.MODERN_TLS` (TLS 1.2/1.3) instead of inheriting
  platform-dependent legacy protocols.
- **Hostname verification for CA-issued certificates.** Exact certificate pins
  remain the identity for Syna's self-signed relay certificates. If an operator
  installs a CA-issued certificate, the platform hostname verifier is also
  enforced; a pin alone cannot excuse a mismatched public certificate.
- **Certificate pinning.** HTTPS uses a `PinnedTrustManager` that checks
  certificate validity and an exact SHA-256 leaf-certificate fingerprint. A
  mismatch throws `TlsPinMismatchException` before any request or bearer token
  is written; the app never re-pins automatically.
- **Signed hello binding.** `GET /v1/server` is verified against the server's
  Ed25519 identity and the observed certificate fingerprint. A certificate
  rotation is offered only after a credential-free probe verifies the same
  signed server identity; the user must review the new fingerprint.
- **Redirects refused.** Both normal and blob clients have
  `followRedirects(false)` and `followSslRedirects(false)`, so a bearer token
  cannot be redirected to another host or downgraded.
- **Release cleartext is off.** The release manifest sets
  `android:usesCleartextTraffic="false"`. The debug manifest keeps cleartext for
  local development. `SynaApi` additionally refuses to construct an HTTP client
  in a release build.
- **URL hygiene.** Server URLs cannot contain a path, query, fragment, username
  or password. Scheme-less input defaults to HTTPS.
- **Authorization.** Tokens travel in `Authorization: Bearer` headers (REST and
  the WebSocket handshake), not query strings. No token logging was found.
- **Server key handling.** Generated TLS keys are written with owner-only
  permissions; the relay refuses non-loopback plaintext listeners. Relevant
  server tests (`tls::tests`, `auth_rejects_wrong_tls_channel_binding`, backup
  TLS tests) pass.
- **Background delivery type.** On API 34+ the delivery service uses
  `remoteMessaging`, avoiding the Android 15 dataSync six-hour budget; lower
  releases use `dataSync`. A foreground-service start failure stops the service
  instead of crashing the app.
- **Bounded non-streaming responses.** JSON/status/avatar bodies are read through
  a 16 MiB hard cap (64 KiB for error bodies); attachment transfers continue to
  stream directly to disk.

## Residual risks / follow-ups

1. **TLS exporter is not RFC 9266.** Authentication sends the certificate
   fingerprint as the `tls_exporter` value; the relay compares it to its own TLS
   fingerprint. This binds authentication to the pinned server identity, but it
   is not a cryptographic binding to the live TLS channel. The comment in
   `exporterFor` correctly calls this out for the native-networking milestone.
2. **Self-signed certificates skip hostname verification.** Syna's generated
   relay certificate is self-signed and can be reached through FRP/alternate
   hostnames, so exact certificate pinning is the identity check. For a first-use
   (unknown-certificate) connection there is no hostname binding; security
   depends on the user comparing the displayed fingerprint out of band. Keep the
   fingerprint prominent in first-use and rotation UI. CA-issued certificates do
   receive the platform hostname check as well.
3. **Android 9 / API 28 compatibility needs hardware verification.** The relay
   is TLS 1.3-only; API 28 devices may not negotiate TLS 1.3 depending on their
   Conscrypt version. API 30 and API 35 were tested. Either verify API 28 or
   raise the minimum SDK, or let the relay offer TLS 1.2 with modern AEAD suites.
4. **Bounded response reads are now in place.** JSON/status/avatar responses are
   capped at 16 MiB; error bodies at 64 KiB. Attachment transfer already streams
   to disk.
5. **Self-signed certificate rotation is user-driven.** The signed hello and
   Ed25519 identity protect the decision, but the operator must verify the new
   fingerprint through another channel. Do not add automatic re-pinning.

## Test evidence

- `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug`: pass.
- `:app:assembleRelease`: pass (unsigned locally).
- `cargo test -p syna-server --lib`: 105 passed.
- Release manifest inspection: `usesCleartextTraffic=false`; delivery service
  type `0x201` (`dataSync | remoteMessaging`).
- Token audit: 112 Kotlin files, no colour literals outside the theme.
