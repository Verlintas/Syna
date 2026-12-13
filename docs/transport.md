> **M1 implementation note (2026-11-30, updated 2026-12-12).** The Rust relay
> terminates TLS 1.3 with a persisted self-signed certificate. Clients pin the
> SHA-256 certificate fingerprint on first use, verify a signed `ServerHello`,
> and the relay **recomputes and verifies the RFC 9266 exporter** on every
> authenticated request it serves over its own rustls listener (see §11). The
> shipped Android client now sends that exporter by default whenever
> `GET /v1/server` advertises `tls-exporter`; a relay that does not advertise
> it (an older build, or a deployment behind a TLS terminator) keeps the
> certificate-fingerprint binding. A default relay still accepts the legacy
> fingerprint for old clients, and `SYNA_REQUIRE_TLS_EXPORTER=1` rejects it.
> Mailbox notifications use `GET /v1/events` as a TLS WebSocket authenticated
> with the short-lived bearer token; REST polling remains the fallback.
>
> **G3 hardening note (2026-12-10).** The event WebSocket now rejects any
> browser `Origin`, rejects (rather than ignores) any query string so a bearer
> token can never ride in a URL, enforces per-IP + per-identity + global
> connection caps, bounds frame/message size, and adds a server-driven
> ping/idle timeout. The push egress client resolves DNS at connect time and
> drops every non-public address, closing the DNS-rebinding hole. TLS 1.3-only,
> 0-RTT-disabled and pin consistency are asserted by `server/tests/tls_hardening.rs`.
> Relay-side exporter verification and its negative tests are in §11.
>
> **PQ-08 client-measurement note (2026-12-11).** The shipped Android client
> bundles `org.conscrypt:conscrypt-android` 2.10.0, installs it as the top JSSE
> provider, and now offers `X25519MLKEM768`, `X25519`, and `P-256`; the API 30
> emulator negotiated `X25519MLKEM768` for both a raw socket and OkHttp. TLS 1.3
> and certificate pinning still pass. PQ-08 is `verified`. Method, raw handshake
> lines, and the fallback caveat: §3.1.
>
> **PQ-05 device-measurement note (2026-12-13).** The shipped Android client
> offered `pq-signatures`, received the relay's dual-signed v2 `GET /v1/server`
> hello, and verified both Ed25519 and ML-DSA-65 signatures through
> `verifyRelayHelloCore` on the API 30 emulator against the deployed relay
> identity. A v1 answer to the offering client, a tampered PQ signature, a
> changed PQ key, a changed server key, and a changed TLS fingerprint were all
> refused; the setup link carried no PQ material and the client fetched and
> verified the hello after parsing it. PQ-05 is `verified`. Method and raw
> lines: §4.

# Transport Security Baseline

Status: M0 design baseline. Syna has not been implemented or audited. This document
defines what the transport layer must provide and what it explicitly does not provide.
It is subordinate to `docs/00-decisions.md` and complements `docs/protocol.md`,
`docs/server.md`, and `docs/threat-model.md`.

## 1. What the transport layer is for

Syna's message-confidentiality boundary is end-to-end encryption, not TLS. A transport
compromise must not expose message plaintext on its own. The transport layer is still
responsible for:

- authenticating the self-hosted server to the client;
- binding authentication and bearer tokens to the server and device;
- protecting tokens, metadata, and control traffic from network observers;
- preventing downgrade, replay, request smuggling, and resource exhaustion;
- making the invite/setup bootstrap trustworthy enough to pin the right server.

It does not hide metadata from the server, resist a compromised device, provide
anonymity, or replace the E2EE protocol.

## 2. Threat summary

| Adversary | Transport requirement |
|---|---|
| Passive network observer | TLS 1.3 protects control/data records; E2EE protects content. |
| Active MITM without the server identity key | Pin/verify `server_pub` and fingerprint; no silent fallback. |
| Active MITM with a tampered invite | Invite must be authenticated by the inviter or verified out of band; no auto-join. |
| Malicious server | TLS cannot help; E2EE protects content, metadata is exposed. |
| Stolen token | Short-lived, device-bound tokens and revocation; token theft is not message compromise. |
| Device compromise/root | Out of scope; transport cannot protect plaintext on a compromised endpoint. |
| Traffic analysis | Padding/batching limits some size leakage; timing/relationships remain visible. |
| DoS | Handshake/rate/connection limits, timeouts, bounded queues, backpressure. |

## 3. TLS baseline

- TLS 1.3 only. TLS 1.2 and below are rejected. No renegotiation. No 0-RTT for auth,
  registration, setup, invites, or envelopes.
- `rustls` in the Rust core/server. No OpenSSL, no platform `TrustManager` accept-all,
  no global "ignore certificate errors" switch.
- AEAD suites are restricted to the v1 ciphersuite; weak curves/hashes are rejected.
- The client MUST verify the server's Ed25519 identity (`server_pub`) and pinned
  fingerprint in addition to the TLS handshake. TLS is the channel; the Syna server
  identity is the authentication root.
- `GET /v1/server` and the WebSocket `hello` MUST include `server_pub`, `server_id`,
  fingerprint, nonce, versions, suites, and a signature over the transcript. A missing
  or invalid proof is a hard failure.
- Hostname-valid certificates (ACME or a real CA) are recommended for public servers.
  Self-signed certificates are acceptable only when the app-layer pin is enforced and
  the certificate/key matches the pinned identity. "Self-signed" never means "skip
  verification."
- A self-signed certificate is not the server identity. If an attacker steals the TLS
  key but not the Ed25519 server key, the hello signature still fails.
- If a reverse proxy terminates TLS, the app-layer pin and server signature still
  apply in the target design. `X-Forwarded-For` is trusted only from an explicit proxy
  allowlist. Document that the proxy sees metadata.
- **M1 limitation:** the shipped Android client and server authenticate against the
  server's own TLS certificate fingerprint. An HTTP proxy that terminates TLS is
  therefore unsupported in M1; use TCP/TLS passthrough, port forwarding, or a VPN
  overlay until a proxy-aware transport binding is implemented.

## 3.1 Post-quantum hybrid key exchange

**Status (2026-12-11).** End to end on the tested baseline. The Rust relay
offers `X25519MLKEM768` first, and the Android client now bundles
`org.conscrypt:conscrypt-android` 2.10.0, installs it as the top JSSE provider,
and requests `X25519MLKEM768 > X25519 > P-256`. On the API 30 arm64 emulator
both the raw socket and the app's OkHttp 4.12 client offered `0x11ec`, and the
relay selected it. PQ-08 is `verified`; the limitations below still apply.

### Server offer

- Offer order, most preferred first: `X25519MLKEM768` (draft-ietf-tls-ecdhe-mlkem),
  `X25519`, `secp256r1`. The order is pinned in `server/src/tls.rs`
  (`KX_GROUP_ORDER`) and asserted by `cargo test -p syna-server --lib tls::`.
- The provider is `rustls::crypto::aws_lc_rs::default_provider()` with only
  `kx_groups` overridden; cipher suites, signature algorithms, and the RNG stay
  on the aws-lc-rs defaults.
- TLS 1.3 only. `TLS12` is never enabled and the negotiation tests assert the
  negotiated version is TLS 1.3.
- The startup log prints the configured offer order:

  ```
  TLS key exchange offer: x25519mlkem768 > x25519 > secp256r1
  ```

  It does **not** log a per-connection negotiated group. rustls 0.23.48 exposes
  `CommonState::negotiated_key_exchange_group()` after the handshake, but
  `axum_server::bind_rustls` 0.9 does not hand the `ServerConnection` to Syna
  code, so a per-connection server log needs a custom acceptor. Treat the offer
  line as configuration evidence, not proof of what a given client negotiated.
- Per-connection proof is collected at the client boundary: `openssl s_client
  -groups X25519MLKEM768` negotiates `0x11ec`, and the tap below records the
  actual ClientHello/ServerHello bytes.

### Android client measurement (API 30, 2026-12-11)

Method:

- Relay: `SYNA_DATA_ROOT=/tmp/syna-test SYNA_TLS=1 SYNA_BIND=127.0.0.1:9450`.
- Transparent tap, no TLS termination:
  `scripts/pq08-tls-tap.py --listen 127.0.0.1:9451 --upstream 127.0.0.1:9450`.
  The emulator reaches the host as `10.0.2.2:9451`, so the client still pins the
  relay's real certificate.
- Device probe: `Pq08TlsProbeInstrumentedTest` (debug APK), run with
  `scripts/android-pq08-probe.sh https://10.0.2.2:9451 <pin> <serial>`. It uses
  the app's OkHttp 4.12 stack with `ConnectionSpec.MODERN_TLS` and the app's
  pinned trust manager, plus one raw `SSLSocket` handshake for session
  introspection.
- Device: emulator `test30`, Android 11 (API 30), arm64. Bundled provider
  `Conscrypt` 2.10.0 (`org.conscrypt.OpenSSLProvider`) is the top JSSE provider;
  the platform `AndroidOpenSSL` (`com.android.org.conscrypt.OpenSSLProvider`,
  version `1.0`) remains present but is not selected.

Implementation:

- `SynaApplication.onCreate` calls `SynaTls.install()` before the repository or
  any TLS client is created. It calls `Conscrypt.checkAvailability()`,
  `Security.insertProviderAt(Conscrypt.newProvider(), 1)` and records the
  provider version.
- `SynaApi` keeps its existing pinned `X509TrustManager` and hostname verifier;
  only the socket factory changes. `SynaTls.configureNamedGroups` calls
  `Conscrypt.setNamedGroups(factory, ["X25519MLKEM768", "X25519", "P-256"])`
  (OkHttp 4.12 has no `ConnectionSpec` named-group knob). A thin tracking
  factory records the socket so `Conscrypt.getGroupName` can report the
  negotiated group.
- If the bundled provider cannot be loaded, or Conscrypt rejects the hybrid
  group name, `SynaTls` logs a warning, requests classical groups, and leaves
  the platform provider in place. That path is reported as classical fallback,
  never as hybrid.

Observed on all five Android connections (raw socket, OkHttp, first-use probe,
pinned request, wrong-pin attempt), identical group offer:

```
CLIENT_HELLO offered_groups=[X25519MLKEM768(0x11ec), x25519(0x001d), secp256r1(0x0017)] key_shares=[X25519MLKEM768(0x11ec) share=1216B, x25519(0x001d) share=32B] supported_versions=[0x0304, 0x0303] sni=None
SERVER_HELLO version=0x0304 cipher=TLS_AES_128_GCM_SHA256 key_exchange_group=X25519MLKEM768(0x11ec) compression=0x00
```

The raw-socket connection offers TLS 1.3 only (`supported_versions=[0x0304]`);
the OkHttp connections also advertise 1.2 and negotiate 1.3.

Client-side group evidence from the same run:

```
RAW_HANDSHAKE protocol=TLSv1.3 cipher=TLS_AES_128_GCM_SHA256 session_class=org.conscrypt.Java8ExtendedSSLSession negotiated_group=X25519MLKEM768 peer_certificates=[b33cf569a072a5a35e2f51911e30ddc0f121272cf41152e938a8a9570cbceed4]
OKHTTP_HANDSHAKE tls=TLS_1_3 cipher=TLS_AES_128_GCM_SHA256 peer_certificates=[]
OKHTTP_GROUP=X25519MLKEM768
PINNED_SERVER_INFO id=3ac0bb710c1844c61a3ed829f5f68796 tls_fingerprint=b33cf569a072a5a35e2f51911e30ddc0f121272cf41152e938a8a9570cbceed4 negotiated_group=X25519MLKEM768
```

`SSLSession` still exposes no group method; `Conscrypt.getGroupName(SSLSocket)`
is the client API evidence and the tap is the wire evidence. The probe asserts
both: `SynaTls.bundledProviderActive`, and the negotiated group for the raw
socket, the OkHttp client, and the pinned `SynaApi` client.

End-to-end properties that did pass on the device:

- TLS 1.3: OkHttp reported `TLS_1_3`; the tap saw ServerHello `0x0304`.
- Pin: the probe's observed certificate SHA-256 equals the relay's pin, the
  pinned `GET /v1/server` returned the same `tls_fingerprint`, and a request
  with a wrong pin failed with `TlsPinMismatchException` before any request was
  written.
- No TLS 1.2: the relay is TLS 1.3-only and the client never negotiated below
  it.

Control through the same tap, showing the relay is not the limitation:

```
openssl -groups X25519MLKEM768 -> offered [X25519MLKEM768(0x11ec) share=1216B]; SERVER_HELLO key_exchange_group=X25519MLKEM768(0x11ec)
openssl -groups X25519        -> offered [x25519(0x001d) share=32B];                SERVER_HELLO key_exchange_group=x25519(0x001d)
```

What a user or operator can and cannot conclude:

- **Can:** the connection used TLS 1.3, the pinned certificate matched, and the
  key exchange was hybrid `X25519MLKEM768` when `Conscrypt.getGroupName` and the
  tap both report `0x11ec`.
- **Cannot:** conclude that authentication or the E2EE payload is
  post-quantum. The TLS certificate signature remains ECDSA P-256 and Syna's
  Ed25519 server identity is unchanged and classical.
- Hybrid is **key exchange only**. It protects the TLS handshake against a
  future quantum adversary that records ciphertext today. It does not change
  Syna's end-to-end encryption, which keeps its own key schedule (PQXDH/PQ
  identity are separate controls).
- **Classical fallback remains honest but silent on the wire.** A middlebox
  that drops the hybrid group, or a build where the bundled provider cannot
  load, produces `X25519`; the client logs the fallback but the user sees no
  warning and the handshake does not fail. A future relay-side
  hybrid-required policy would see the explicit offer and reject a
  classical-only client rather than having the downgrade hidden by Syna.
- Never describe a connection as post-quantum without the negotiated group.

Remaining risks and work:

- A middlebox that drops the unknown hybrid group still causes classical
  fallback; this is a deployment risk, not a Syna bug. There is no pinned
  hybrid-only fallback mode today.
- Bundling the provider adds native-library size and an update burden
  (`org.conscrypt:conscrypt-android` 2.10.0, kept in `libs.versions.toml`).
- The Android release APK must keep the provider classes; the AAR's consumer
  ProGuard rules (`-keep class org.conscrypt.**`) are part of the build.

## 4. Server identity and rotation

- `server_id = H(DS("Syna/v0.1/server-id", server_pub))[0..16]`.
- `fingerprint = checksum_encode(H(DS("Syna/v0.1/server-fp", server_pub))[0..16])`,
  displayed as Crockford base32 groups of five.
- Invite links pin the fingerprint. The client fetches `server_pub`, verifies the
  fingerprint and the hello signature, and only then sends credentials.
- Server identity rotation requires an old-key-signed proof over the new key and a
  fingerprint, plus explicit user confirmation. No silent pin change. Offline clients
  must verify the proof out of band or re-join; a changed pin is blocking.
- A stolen old server key can sign a rotation; rotation is damage control, not
  recovery. Document this.

**Envelope header confidentiality (MET-13, capability-gated).** The client
offers `header-confidentiality` in `X-Syna-Capabilities` on `GET /v1/server`.
A relay that can accept and serve v2 envelopes echoes the token in its
capability list; an old relay ignores the offer and keeps the v1 response. The
transport does not change: `POST /v1/envelopes` and mailbox `GET` carry the
v2 bytes base64url-encoded exactly like v1, and the relay stores and returns
them unchanged. The Android send path chooses v2 for a new 1:1 session only
when the relay advertised the capability, and every later message, receipt,
typing indicator, and rekey follows the session's fixed layout. A v2 session
refuses v1 bytes and a v1 init cannot replace it; the client shows
`HEADER_CONFIDENTIALITY_DOWNGRADE_WARNING` instead of silently downgrading.
The v2 envelope cap is 1 MiB + 2 KiB, so a maximum-bucket body still fits the
bounded wrapper allowance.

**Composite server hello (PQ-05, capability-gated).** A client that offers
`pq-signatures` in `X-Syna-Capabilities` receives a v2 `GET /v1/server`
response: the ML-DSA-65 server public key (`pq_server_pub`) and a second
signature (`pq_hello_sig`) over the same canonical transcript that the Ed25519
`hello_sig` covers. The ML-DSA-65 key is derived from the persisted Ed25519
server seed with a domain-separated SHA-256 (`pq-server-identity-seed`), so a
restart reconstructs the same identity and no new secret is stored. A client
verifies both signatures and treats a v1 hello after a v2 one as a downgrade; a
client that does not offer the capability receives the v1 response unchanged.

- **Protected:** forging the server identity today for a future quantum adversary
  requires breaking ML-DSA-65 as well as Ed25519. A relay cannot strip the PQ
  key or signature, or swap either key, because both signatures cover both
  public keys, and it cannot silently downgrade a promoted client to v1.
- **Not protected:** the TLS certificate signature remains classical (ECDSA
  P-256), the hybrid key exchange is key exchange only, the E2EE payload keeps
  its own PQXDH schedule (PQ-03/PQ-04), and device compromise is out of scope.
  The TLS pin is a second, independent layer: recomputing `server_id` and the
  fingerprint from `server_pub` still rejects a changed key under an unchanged
  pin.

### Device measurement (API 30, 2026-12-13)

Method:

- Relay: debug `syna-server` from this tree on a byte-copy of the deployed data
  root (`SYNA_DATA_ROOT=/tmp/pq05-relay-data`, copied from `/tmp/syna-test` so
  the deployed tree stays untouched), `SYNA_TLS=1 SYNA_BIND=127.0.0.1:9450`. The
  copy keeps the deployed server identity: `Server ID
  3ac0bb710c1844c61a3ed829f5f68796`, `TLS fingerprint b33cf569…`.
- Device: emulator `test30`, Android 11 (API 30), arm64; debug APK
  (`com.syna.app.glass`).
- Probe: `Pq05ServerHelloProbeInstrumentedTest`, run with
  `scripts/android-pq05-probe.sh https://10.0.2.2:9450 <pin> v2 emulator-5556`.
  It calls `verifyRelayHelloCore`, the function `SynaRepository.verifyRelayHello`
  uses, and never verifies a signature itself.
- Downgrade case: `scripts/pq05-hello-tap.py --mode strip` terminates TLS with
  the relay's own certificate and key (so the pin still matches) and removes
  `pq_server_pub`/`pq_hello_sig` from `GET /v1/server`; the probe then runs with
  `pq05Expect v1` against `https://10.0.2.2:9451`.

Observed v2 hello and the verification result:

```
SERVER_INFO server_id=3ac0bb710c1844c61a3ed829f5f68796 fingerprint=42f56ba63f2f1bf89c4b89e27c26b598 capabilities=pq-tls,pqxdh,pq-signatures,group-checkpoint,tls-exporter tls_fingerprint=b33cf569a072a5a35e2f51911e30ddc0f121272cf41152e938a8a9570cbceed4 pq_server_pub_hex=3904 pq_hello_sig_hex=6618 hello_sig_hex=128
VERIFY_OK upgraded=true ed25519=ok ml_dsa_65=ok
IDENTITY_BINDING_OK server_pub derives server_id and fingerprint
```

`pq_server_pub_hex=3904` and `pq_hello_sig_hex=6618` are hex lengths: the
1952-byte ML-DSA-65 key and the 3309-byte signature.

Negative cases on the device, all fail closed:

```
DOWNGRADE_REJECTED v1 hello after promotion -> IllegalStateException: The relay offered PQ signatures but sent a v1 hello.
TAMPERED_PQ_SIGNATURE_REJECTED tampered pq_hello_sig -> Protocol: reason=ML-DSA-65 signature verification failed
CHANGED_PQ_KEY_REJECTED changed pq_server_pub -> Protocol: reason=signature verification failed
CHANGED_TLS_FINGERPRINT_REJECTED changed TLS fingerprint -> Protocol: reason=signature verification failed
CHANGED_SERVER_KEY_REJECTED changed server_pub -> IllegalStateException: The server's signed identity fields do not match its public key.
V1_TO_V2_CLIENT_REJECTED v1 hello to an offering client -> IllegalStateException: The relay offered PQ signatures but sent a v1 hello.
```

The last line is the tap run: the stripped response still carried the v1
`hello_sig` (128 hex) and the relay's own `capabilities` list, and the client
refused it because it offered `pq-signatures`. A `--mode passthrough` run
through the same tap verified `upgraded=true`, so the refusal is caused by the
removed fields, not by the proxy.

Setup-link path (PQ-04 QR budget, fetch-after-scan):

```
SETUP_LINK length=141 link=syna://setup?url=https%3A%2F%2F10.0.2.2%3A9450&code=…&mode=setup&fp=b33cf569…
SETUP_LINK_FETCH_OK link_bytes=141 fetched_pq_server_pub_hex=3904 fetched_pq_hello_sig_hex=6618
```

The probe builds the link with the app's `buildSetupLink`, asserts its query is
exactly `url`, `code`, `mode`, `fp`, that it contains neither `server_pub` nor
any PQ field, and that it stays under 512 bytes; then it parses the link with
`parseSetupLink`, pins `fp`, fetches `GET /v1/server`, and verifies the
dual-signed hello. The PQ material is fetched after the scan and is never
carried by the link.

What this proves and what it does not:

- **Proved on the device:** the shipped client offers `pq-signatures`, the relay
  answers with a dual-signed v2 hello, both signatures verify through the app's
  Rust FFI path, `server_pub` re-derives the declared `server_id` and
  fingerprint under the unchanged pin, and every downgrade/tamper variant above
  is refused.
- **Not proved:** the TLS certificate signature is still classical (ECDSA
  P-256), and the E2EE payload keeps its own PQXDH schedule. This is
  server-identity hardening, not post-quantum confidentiality. The negative
  cases are locally modified copies of a genuine response plus one
  TLS-terminating test proxy; no real hostile relay was deployed.

## 5. Authentication and tokens

- Authentication is challenge-response with a server nonce, client nonce, and the
  TLS exporter (RFC 9266), signed by the device/identity key. There are no passwords.
- If the TLS exporter is unavailable, fail closed. Do not fall back to a certificate
  hash or a weaker transcript.
- The current v1 draft uses a 24-hour bearer token. That is acceptable only for the
  small-circle v1 pilot if the token is stored in Keystore and never logged. The M1
  production target is:
  - a short-lived access token (for example 15 minutes);
  - a device-bound refresh token or DPoP-style proof of possession;
  - revocation on device removal, ban, or token rotation;
  - no token in URLs, logs, notifications, or crash reports.
- A stolen bearer token must not allow message decryption. It may allow metadata
  access, queue fetches, or spam until revoked; document that limitation.
- Admin authentication is separate: local GUI uses a 0600 loopback token; remote admins
  use Ed25519-signed requests bound to `server_id`, method, normalized path/query,
  timestamp, nonce, and body hash. Local and remote permission matrices are enforced
  server-side.

## 6. Invite and setup trust

- Invite and setup links always open a preview. Never auto-join.
- A server invite should be authenticated by the inviter's Syna identity, including
  `server_pub`, URL, expiry, and invite-code hash. The recipient verifies the inviter
  signature and can compare the inviter's safety number out of band. This prevents a
  network attacker from swapping the server key or URL in transit.
- The current v1 invite link only pins the server fingerprint; it is not yet
  inviter-signed. Until that hardening lands, the recipient must verify the fingerprint
  out of band. Treat this as an M1 security item, not a solved property.
- A setup code is a local bootstrap secret. The desktop GUI displays it with a QR and
  short TTL; the phone redeems it through `syna://setup`, verifies the fingerprint, and
  claims owner. The GUI then shows the owner's Syna ID/fingerprint and asks the operator
  to confirm. A local-only audited `reset-owner`/`unclaim` path handles a mistaken or
  malicious claim.
- Codes are one-time, rate-limited, hashed at rest, excluded from logs, and cleared from
  clipboard/recents where possible.

## 7. Metadata boundary

- TLS hides content from the network path, not from the server.
- The server sees routing, recipient sets, group membership, display names, group names,
  blob IDs, timing, sizes, and IPs. Padding buckets reduce length leakage but not
  relationships or timing.
- There is no sealed sender, mixnet, or anonymity claim in v1. If a user needs stronger
  metadata protection, use a trusted self-hosted server, a VPN/Tor transport, or wait
  for a future privacy feature.
- Do not describe TLS or E2EE as "metadata-private."

## 8. HTTP/WebSocket hardening

- HTTP/2 with bounded header/body sizes, request timeouts, idle timeouts, and per-IP and
  per-identity rate limits. Protect against HTTP/2 Rapid Reset-style floods.
- WebSocket: bounded frame/message sizes, ping/pong, idle timeout, per-connection
  outbound queue, backpressure, connection caps, and close codes that do not collide
  with application error strings.
- No plaintext HTTP listener. Admin listener is loopback by default, separate from the
  client listener, and off the public internet unless explicitly enabled. **M1 exception:**
  the development server can run plain HTTP and the Android dev build permits cleartext
  for local testing; the UI warns and this is not a supported public deployment.
- Reject browser `Origin` on admin endpoints; validate `Host`; no cookies/CORS for the
  admin API.
- Reverse proxies must be explicitly trusted; forwarded headers are ignored otherwise.
- Blob Range requests are chunk-aligned and bounded; uploads are resumable and
  idempotent by chunk hash.

## 9. Test matrix (M1 acceptance)

- Wrong pinned fingerprint, missing `server_pub`, invalid hello signature.
- Expired/self-signed/wrong-hostname certificate with and without a valid pin.
- TLS exporter missing or mismatched; downgrade attempt; 0-RTT rejection.
- Replayed auth nonce and replayed envelope; duplicate envelope id.
- Stolen/expired/revoked bearer token; token not present in logs.
- Tampered invite link/QR; setup-code race and owner confirmation/reset.
- MITM proxy with a valid TLS certificate but wrong Syna server key.
- HTTP/2 rapid reset, slowloris, oversized headers/bodies, WebSocket frame flood,
  connection exhaustion.
- Reverse-proxy header spoofing and admin origin checks.
- Android network security config: cleartext disabled; no global trust-all. **M1
  exception:** development builds permit cleartext for local HTTP servers with a visible
  warning.
- Clock skew and certificate expiry behavior.

## 10. Open questions

- Access-token lifetime and DPoP vs per-request signatures.
- Invite-signature format and whether the server also signs the invite.
- Default TLS mode for public self-hosting: ACME-by-default vs self-signed + pin.
- Reverse-proxy support matrix and trusted-header configuration.
- Server identity rotation UX for offline clients.
- Whether v1 ships Tor/VPN guidance or only documents the metadata boundary.

## 11. RFC 9266 exporter binding — gap and paths (SRV-01)

**Current state (2026-12-12, stage 4).** Auth is challenge-response signed by
the device identity key. When the relay terminates TLS itself, the
`tls_exporter` field of the auth transcript is a real RFC 9266 channel binding:
the relay derives `export_keying_material(b"syna-tls-exporter", server_nonce,
32)` from the accepted connection, recomputes it for every `POST /v1/auth` on
that same connection, and compares it with the signed value in constant time.
A mismatch is `401 exporter_required`. The relay advertises the `tls-exporter`
capability exactly while its own rustls listener is active.

The shipped Android client now follows that advertisement. It selects the Rust
transport by default for an HTTPS connection with a pinned SHA-256 fingerprint
when the relay lists the exact `tls-exporter` token, derives the exporter from
the live connection, and signs the transcript with it. A relay that does not
advertise the capability keeps the OkHttp path, whose `tls_exporter` field is
the static pinned certificate fingerprint (`SynaRepository.exporterFor(...)`).
That is the compatibility boundary:

- **Old relay (no advertisement):** the default client keeps the fingerprint
  binding. Nothing changes for it, and no version gate is needed.
- **New relay (advertises `tls-exporter`):** the default client sends a
  per-connection exporter, and the relay verifies it against the connection
  that carries the auth request. A fingerprint binding from an old client is
  still accepted under the default `SYNA_REQUIRE_TLS_EXPORTER` policy;
  `SYNA_REQUIRE_TLS_EXPORTER=1` makes the relay fail closed (`401
  exporter_required`) for fingerprint and development bindings.
- **Rust failure:** the client logs and shows a non-fatal warning, then retries
  the unchanged OkHttp fingerprint path rather than locking the user out (ADR
  0005 rollback). Cancellation is never swallowed.

The user-facing `Settings.rustTransportEnabled` switch is gone. A debug-only
override remains for tests; see "Android wiring" below.

**Why it is hard to fix in the current Android stack.** An RFC 9266 exporter is
obtained from the finished handshake (`SSL_get_peer_finished` / the Java
`SSLSession` "tls-exporter" channel binding, available on Android 13+/Conscrypt).
OkHttp does not expose that value on a per-connection basis; its `Handshake`
object exposes the peer certificate but not the exporter. Deriving one would
require intercepting the `SSLSocket`/`SSLSession` before OkHttp wraps it.

**The two viable paths.**

1. **Move transport into the Rust core (preferred, clean).** Terminate TLS inside
   the Rust client (rustls, already a dependency of the core/FFI) so the same
   code that runs the handshake exports the RFC 9266 value and feeds it into the
   `AuthTranscript`. This removes OkHttp from the security-critical path, makes
   the exporter a true per-connection binding, and keeps one crypto provider.
   Cost: a new Rust networking surface (connect, HTTP/1.1 + WebSocket framing,
   certificate pinning) behind the FFI, and an Android transport shim.
2. **Java-side channel binding.** Keep OkHttp but install a custom `SSLSocket`
   factory / `Conscrypt` provider that captures the `SSLSession` and reads the
   `tls-exporter` channel binding after the handshake, then pass those 32 bytes
   into `exporterFor`. Cheaper, but couples to Conscrypt availability and the
   Android API level, and still lives inside the OkHttp lifecycle.

**Server-side boundary (step 1 shipped).** `core::transport_binding`
classifies the received value as `development` (all-zero), `certificate-
fingerprint` (equals the pin), or `tls-exporter` (anything else). The relay
accepts both legacy forms by default, and `SYNA_REQUIRE_TLS_EXPORTER=1` makes
it **fail closed** (`401 exporter_required`) for development and fingerprint
bindings — the switch an operator uses after moving transport into Rust.

**Relay-side verification (step 3 shipped).** `axum-server` could not hand the
`rustls::ServerConnection` to a handler, so `server/src/tls.rs` now owns the
accept loop: `tokio-rustls` finishes the TLS 1.3 handshake, `hyper-util` serves
the unchanged Axum router, and each request carries a `TlsExporter` handle plus
`ConnectInfo`. The handle shares the live `ServerConnection` with the
connection's IO wrapper; `export_keying_material` is called on demand, after the
handshake, with the server nonce the client used. `authenticate` recomputes the
value for every authenticated request on that connection and compares it in
constant time; it never reuses a value across connections. `tls-exporter` is
advertised exactly when this listener is active (`AppState::enable_tls_exporter`),
so the advertisement cannot run ahead of the verifier. Legacy fingerprint and
development bindings stay accepted unless the operator sets
`SYNA_REQUIRE_TLS_EXPORTER=1`; advertising the capability does not silently break
old clients. With the policy set, an exporter-shaped value on a connection the
relay cannot verify is rejected as well, so the requirement never falls back to
trusting an unproven value.

**Client-side Rust transport (step 2 spike).** `core::transport`, built only
with `--features rust-transport`, terminates TLS 1.3 with rustls using the
relay's key-exchange order (`X25519MLKEM768 > X25519 > P-256`) and a custom
`ServerCertVerifier` that compares the served certificate DER against the
SHA-256 pin. A deliberately small HTTP/1.1 client keeps one connection open for
`GET /v1/server` and `POST /v1/auth`; that is what lets
`export_keying_material(b"syna-tls-exporter", server_nonce, 32)` describe the
same channel the signed transcript is sent on. The label is the ASCII constant
`core::transport::EXPORTER_LABEL`; an earlier draft of ADR 0005 contained a
Cyrillic homoglyph, which is not used.

The differential tests prove, over real loopback sockets and the relay's real
`tls::server_config`, that:

- the client negotiates `X25519MLKEM768` and TLS 1.3;
- the exporter read by `TlsTransport` equals
  `ServerConnection::export_keying_material` on the server side of the same
  connection;
- a wrong pin or a MITM certificate is rejected as `PinMismatch` before any
  HTTP request is written;
- the hand-written HTTP client reaches the real relay router served over TLS;
- the relay accepts `POST /v1/auth` when the signed value equals the exporter it
  recomputes from that connection, and returns `401 exporter_required` for a
  byte-flipped value, for a certificate-fingerprint binding when
  `SYNA_REQUIRE_TLS_EXPORTER=1`, and for a value derived on a **different**
  connection (the TLS-terminating-proxy replay);
- `tls-exporter` appears in `GET /v1/server` only when the relay's rustls
  listener is active.

`ffi/src/lib.rs` exposes the blocking `RustTransport` object
(`connect`, `negotiated_group`, `exporter`, `get`, `post_json`) behind the
`rust-transport` feature so Android can drive the auth flow without OkHttp.

**Android wiring (stage 4, 2026-12-12).** The feature is built for the Android
targets: `android/scripts/build-rust.sh` passes `--features rust-transport`, and
`android/scripts/generate-bindings.sh` builds and runs bindgen with the same
feature so `com.syna.core.RustTransport` stays in the checked-in
`android/app/src/main/java/com/syna/core/SynaFfi.kt`. OkHttp, the envelope
version, and the response/auth JSON are unchanged; the Rust path reuses
`SynaApi.encodeAuthRequest` and the same `ApiException` mapping.

Selection is a pure, unit-tested policy
(`android/app/src/main/java/com/syna/app/data/AuthTransportPolicy.kt`):

- **Rust (default whenever it can bind the channel):** the URL is HTTPS, a
  pinned SHA-256 fingerprint exists, and the relay's `GET /v1/server`
  `capabilities` list contains the exact `tls-exporter` token;
- **OkHttp + fingerprint binding:** plain HTTP, no pinned fingerprint yet, or a
  relay that does not advertise `tls-exporter` (old relays and TLS-terminating
  deployments);
- a debug-only override
  (`System.getProperty("syna.transport.rust") == "1"` or
  `SYNA_RUST_TRANSPORT=1`, honored only when `BuildConfig.DEBUG`) exercises the
  Rust path against a relay that does not advertise the capability yet. There is
  no user-facing switch; old saves that contain `rustTransportEnabled` are
  ignored by the state codec.

The Rust exchange opens one pinned connection, fetches `GET /v1/server`, derives
`export_keying_material(b"syna-tls-exporter", server_nonce, 32)`, asserts the
value is neither the pin nor all-zero, signs the transcript with it, and posts
`POST /v1/auth` on the same connection. Any Rust failure (other than
cancellation) logs, shows a non-fatal notice, and retries the unchanged OkHttp
fingerprint path, so a relay that rejects the new binding cannot lock the user
out (ADR 0005 rollback). `AuthTransportPolicyTest` covers the
capability/override matrix; the Rust differential and relay tests additionally
prove the exporter differs from the certificate pin and that the relay accepts
only the value derived from the live connection.

**What remains.** Both halves of SRV-01 have shipped: the relay recomputes the
exporter from its own TLS session on every authenticated request, rejects a
mismatch or a replay from another connection, and advertises `tls-exporter`
only then; the default Android client now sends that exporter to any relay
that advertises it. The remaining stage-4 sunset work does not gate this
control:

- remove the OkHttp fallback and the fingerprint binding from the client;
- bump the minimum supported client version in
  [compatibility.toml](compatibility.toml) at that point. The default flip
  itself needs no version gate: the capability advertisement is the gate, so
  old relays keep the fingerprint path and old clients remain accepted by a
  default relay.

The migration plan (options, stages, rollback, acceptance) is
[ADR 0005](adr/0005-transport-ownership.md). SRV-01 is `verified`: a
recomputed exporter is checked on every authenticated request, with positive,
mismatch, fingerprint-policy, old-client compatibility, and cross-connection
replay tests, and the default client selects that path.
