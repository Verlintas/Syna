//! Real-handshake tests for relay-side RFC 9266 exporter verification (SRV-01).
//!
//! `tls_hardening.rs` drives rustls in memory. This file connects the
//! `syna_core::transport::TlsTransport` client to the relay's own rustls
//! listener and router:
//!
//! * the exporter the client derives equals the exporter the relay recomputes
//!   from the same connection, and the relay accepts the authenticated request;
//! * a mismatched exporter is rejected with `401 exporter_required`;
//! * a certificate-fingerprint binding is rejected when the relay is configured
//!   to require the exporter;
//! * an exporter derived on connection A cannot be replayed on connection B —
//!   the shape of a TLS-terminating proxy that holds the pinned certificate;
//! * `tls-exporter` is advertised only by a relay whose rustls listener is
//!   actually active.

use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::transport::{EXPORTER_LABEL, TlsTransport, TransportError};
use syna_core::transport_binding::BindingPolicy;
use syna_server::api::{AppState, app};
use syna_server::tls;
use tempfile::TempDir;
use tokio::net::TcpListener;
use tokio_rustls::TlsAcceptor;
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;

struct Relay {
    _directory: TempDir,
    material: tls::TlsMaterial,
}

fn relay() -> Relay {
    let directory = tempfile::tempdir().expect("temporary relay directory");
    let material = tls::ensure(&directory.path().join("tls")).expect("relay TLS material");
    Relay {
        _directory: directory,
        material,
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .expect("system clock after epoch")
        .as_millis() as u64
}

fn encode_hex(bytes: &[u8]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len() * 2);
    for &byte in bytes {
        output.push(char::from(DIGITS[usize::from(byte >> 4)]));
        output.push(char::from(DIGITS[usize::from(byte & 0x0f)]));
    }
    output
}

fn decode_hex<const N: usize>(value: &str) -> [u8; N] {
    assert_eq!(value.len(), N * 2, "unexpected hex length");
    let mut output = [0_u8; N];
    for (index, chunk) in value.as_bytes().as_chunks::<2>().0.iter().enumerate() {
        let pair = std::str::from_utf8(chunk).expect("hex text");
        output[index] = u8::from_str_radix(pair, 16).expect("hex byte");
    }
    output
}

fn encode_b64(bytes: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(bytes)
}

struct Party {
    identity: Identity,
    bundle: PreKeyBundle,
}

impl Party {
    fn new(name: &str, server_id: [u8; 16]) -> Self {
        let identity = Identity::generate().expect("generate identity");
        let document = identity
            .document(name, None, 0, now_ms())
            .expect("identity document");
        let signed_prekey =
            SignedPreKeyRecord::create(&identity, 1, now_ms(), now_ms() + 3_600_000)
                .expect("signed prekey");
        let one_time_prekey = OneTimePreKeyRecord::create(&identity, 2).expect("one-time prekey");
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: identity.syna_id(),
            device_id: DEVICE_ID,
            identity_doc: document.to_bytes().expect("identity document bytes"),
            signed_prekey: signed_prekey.public.clone(),
            one_time_prekey: Some(one_time_prekey.public.clone()),
            server_id,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        Self { identity, bundle }
    }
}

struct Harness {
    _relay: Relay,
    _directory: TempDir,
    state: Arc<AppState>,
    address: std::net::SocketAddr,
    server: tokio::task::JoinHandle<()>,
}

async fn harness(binding_policy: BindingPolicy, exporter_active: bool) -> Harness {
    let relay = relay();
    let directory = tempfile::tempdir().expect("temporary database directory");
    let database_path = directory.path().join("syna.db");
    let mut state = AppState::new_with_dirs_and_binding_policy(
        database_path.to_str().expect("database path"),
        Some(relay.material.fingerprint),
        directory.path().join("blobs"),
        directory.path().join("avatars"),
        binding_policy,
    )
    .expect("relay state");
    if exporter_active {
        state.enable_tls_exporter();
    }
    let state = Arc::new(state);

    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let config = Arc::new(tls::server_config(&relay.material).expect("relay server config"));
    let router = app(Arc::clone(&state));
    let server = tokio::spawn(async move {
        let _ = tls::serve(listener, config, router).await;
    });

    Harness {
        _relay: relay,
        _directory: directory,
        state,
        address,
        server,
    }
}

impl Drop for Harness {
    fn drop(&mut self) {
        self.server.abort();
    }
}

fn request(method: &str, uri: &str, body: Option<&Value>) -> Request<Body> {
    let mut builder = Request::builder().method(method).uri(uri);
    let body = match body {
        Some(body) => {
            builder = builder.header("content-type", "application/json");
            Body::from(body.to_string())
        }
        None => Body::empty(),
    };
    builder.body(body).expect("HTTP request")
}

async fn call(state: &Arc<AppState>, request: Request<Body>) -> (StatusCode, Vec<u8>) {
    let response = app(Arc::clone(state))
        .oneshot(request)
        .await
        .expect("router call");
    let status = response.status();
    let bytes = response
        .into_body()
        .collect()
        .await
        .expect("response body")
        .to_bytes()
        .to_vec();
    (status, bytes)
}

async fn challenge_in_process(state: &Arc<AppState>) -> [u8; 32] {
    let (status, bytes) = call(
        state,
        Request::builder()
            .method("GET")
            .uri("/v1/server")
            .body(Body::empty())
            .expect("challenge request"),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let body: Value = serde_json::from_slice(&bytes).expect("JSON challenge");
    decode_hex(body["nonce"].as_str().expect("server nonce"))
}

async fn admit(state: &Arc<AppState>, party: &Party) {
    let nonce = challenge_in_process(state).await;
    let bundle_bytes = party.bundle.to_bytes().expect("bundle bytes");
    let bundle_sha256 = crypto::sha256(&bundle_bytes);
    let server_id = state.server_id();
    let signature = AdmissionTranscript {
        server_id: &server_id,
        nonce: &nonce,
        mode: AdmissionMode::Setup,
        invite_id: None,
        bundle_sha256: &bundle_sha256,
    }
    .sign(&party.identity)
    .expect("sign admission transcript");
    let body = json!({
        "bundle": encode_b64(&bundle_bytes),
        "code": state.setup_code(),
        "nonce": encode_hex(&nonce),
        "signature": encode_hex(&signature),
    });
    let (status, bytes) = call(state, request("POST", "/v1/setup", Some(&body))).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "setup: {}",
        String::from_utf8_lossy(&bytes)
    );
}

fn auth_body(
    state: &Arc<AppState>,
    party: &Party,
    server_nonce: &[u8; 32],
    exporter: &[u8; 32],
) -> Value {
    let client_nonce = [0x42_u8; 32];
    let syna_id = party.identity.syna_id();
    let signature = AuthTranscript {
        server_id: &state.server_id(),
        syna_id: &syna_id,
        device_id: DEVICE_ID,
        server_nonce,
        client_nonce: &client_nonce,
        tls_exporter: exporter,
    }
    .sign(&party.identity)
    .expect("sign auth transcript");
    json!({
        "syna_id": syna_id.to_hex(),
        "device_id": DEVICE_ID,
        "nonce_s": encode_hex(server_nonce),
        "nonce_c": encode_hex(&client_nonce),
        "tls_exporter": encode_hex(exporter),
        "signature": encode_hex(&signature),
    })
}

async fn tls_challenge(client: &mut TlsTransport) -> ([u8; 32], Value) {
    let response = client.get("/v1/server").await.expect("GET /v1/server");
    assert_eq!(response.status, 200);
    let body: Value = serde_json::from_slice(&response.body).expect("JSON challenge");
    let nonce = decode_hex(body["nonce"].as_str().expect("server nonce"));
    (nonce, body)
}

async fn tls_auth(
    client: &mut TlsTransport,
    state: &Arc<AppState>,
    party: &Party,
    server_nonce: &[u8; 32],
    exporter: &[u8; 32],
) -> (u16, Value) {
    let body = auth_body(state, party, server_nonce, exporter);
    let response = client
        .post_json("/v1/auth", body.to_string().as_bytes())
        .await
        .expect("POST /v1/auth");
    let body = if response.body.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&response.body).expect("JSON auth response")
    };
    (response.status, body)
}

/// Derives the exporter from the server side of a real handshake using the
/// relay's own `server_config`.
async fn server_exporter(material: &tls::TlsMaterial) -> [u8; 32] {
    let context = [0x91_u8; 32];
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let config = Arc::new(tls::server_config(material).expect("relay server config"));
    let (sender, receiver) = tokio::sync::oneshot::channel();

    tokio::spawn(async move {
        let (tcp, _) = listener.accept().await.expect("accept TCP");
        let stream = TlsAcceptor::from(config)
            .accept(tcp)
            .await
            .expect("TLS handshake");
        let exporter: [u8; 32] = stream
            .get_ref()
            .1
            .export_keying_material([0_u8; 32], EXPORTER_LABEL, Some(&context))
            .expect("server exporter");
        sender.send(exporter).expect("send exporter");
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    });

    let client = TlsTransport::connect("localhost", address.port(), material.fingerprint)
        .await
        .expect("Rust client connects to the relay config");
    assert_eq!(
        client.negotiated_group().as_deref(),
        Some("X25519MLKEM768"),
        "the relay must keep offering the hybrid group first"
    );
    let client_exporter = client.exporter(&context).expect("client exporter");
    let server_exporter = receiver.await.expect("server exporter result");
    assert_eq!(
        client_exporter, server_exporter,
        "the exporter must match across the relay's real TLS configuration"
    );
    client_exporter
}

#[tokio::test]
async fn relay_tls_config_exports_the_same_keying_material_on_both_ends() {
    let relay = relay();
    let exporter = server_exporter(&relay.material).await;
    assert_ne!(exporter, [0_u8; 32]);
    assert_ne!(exporter, relay.material.fingerprint);
}

#[tokio::test]
async fn a_mitm_certificate_is_rejected_before_http() {
    let pinned = relay();
    let other = relay();
    assert_ne!(pinned.material.fingerprint, other.material.fingerprint);

    // Serve `other`'s certificate but pin `pinned`'s: this is the MITM shape at
    // the relay's own TLS configuration level.
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let config = Arc::new(tls::server_config(&other.material).expect("other config"));
    tokio::spawn(async move {
        let (tcp, _) = listener.accept().await.expect("accept TCP");
        let _ = TlsAcceptor::from(config).accept(tcp).await;
    });

    let error = TlsTransport::connect("localhost", address.port(), pinned.material.fingerprint)
        .await
        .expect_err("a different certificate must be rejected");
    assert!(
        matches!(error, TransportError::PinMismatch),
        "expected a pin mismatch, got {error:?}"
    );
}

#[tokio::test]
async fn the_relay_accepts_the_exporter_derived_from_the_connection() {
    let harness = harness(BindingPolicy::AllowFingerprint, true).await;
    let owner = Party::new("Owner", harness.state.server_id());
    admit(&harness.state, &owner).await;

    let mut client = TlsTransport::connect(
        "localhost",
        harness.address.port(),
        harness._relay.material.fingerprint,
    )
    .await
    .expect("Rust client connects");
    assert_eq!(client.protocol_version().as_deref(), Some("TLSv1_3"));
    assert_eq!(client.negotiated_group().as_deref(), Some("X25519MLKEM768"));

    let (nonce, info) = tls_challenge(&mut client).await;
    assert_eq!(nonce.len(), 32, "the nonce is 32 bytes of hex");
    assert!(
        info["capabilities"]
            .as_str()
            .is_some_and(|value| value.split(',').any(|token| token == "tls-exporter")),
        "the relay advertises tls-exporter only when its own TLS listener is active"
    );

    let exporter = client.exporter(&nonce).expect("client exporter");
    assert_ne!(exporter, [0_u8; 32]);
    assert_ne!(exporter, harness._relay.material.fingerprint);

    let (status, response) = tls_auth(&mut client, &harness.state, &owner, &nonce, &exporter).await;
    assert_eq!(status, 200, "auth: {response}");
    assert!(
        response["token"]
            .as_str()
            .is_some_and(|token| !token.is_empty())
    );
}

#[tokio::test]
async fn a_mismatched_exporter_is_rejected_with_exporter_required() {
    let harness = harness(BindingPolicy::AllowFingerprint, true).await;
    let owner = Party::new("Owner", harness.state.server_id());
    admit(&harness.state, &owner).await;

    let mut client = TlsTransport::connect(
        "localhost",
        harness.address.port(),
        harness._relay.material.fingerprint,
    )
    .await
    .expect("Rust client connects");
    let (nonce, _) = tls_challenge(&mut client).await;
    let mut wrong = client.exporter(&nonce).expect("client exporter");
    wrong[0] ^= 0x01;

    let (status, response) = tls_auth(&mut client, &harness.state, &owner, &nonce, &wrong).await;
    assert_eq!(status, 401, "auth: {response}");
    assert_eq!(response["code"], "exporter_required");
}

#[tokio::test]
async fn a_fingerprint_binding_is_rejected_when_the_relay_requires_the_exporter() {
    let harness = harness(BindingPolicy::RequireExporter, true).await;
    let owner = Party::new("Owner", harness.state.server_id());
    admit(&harness.state, &owner).await;

    let mut client = TlsTransport::connect(
        "localhost",
        harness.address.port(),
        harness._relay.material.fingerprint,
    )
    .await
    .expect("Rust client connects");
    let (nonce, info) = tls_challenge(&mut client).await;
    assert!(
        info["capabilities"]
            .as_str()
            .is_some_and(|value| value.split(',').any(|token| token == "tls-exporter")),
        "the relay must advertise the capability it enforces: {info}"
    );

    let (status, response) = tls_auth(
        &mut client,
        &harness.state,
        &owner,
        &nonce,
        &harness._relay.material.fingerprint,
    )
    .await;
    assert_eq!(status, 401, "auth: {response}");
    assert_eq!(response["code"], "exporter_required");
}

#[tokio::test]
async fn an_old_client_fingerprint_binding_is_accepted_while_the_relay_advertises() {
    // Stage 4 flips the *new* client default, but an old client that still
    // sends the pinned fingerprint must not be locked out by a relay that only
    // advertises the capability. Rejection requires the explicit
    // `SYNA_REQUIRE_TLS_EXPORTER=1` policy above, which is why the minimum
    // supported client version does not have to move in the same release.
    let harness = harness(BindingPolicy::AllowFingerprint, true).await;
    let owner = Party::new("Owner", harness.state.server_id());
    admit(&harness.state, &owner).await;

    let mut client = TlsTransport::connect(
        "localhost",
        harness.address.port(),
        harness._relay.material.fingerprint,
    )
    .await
    .expect("Rust client connects");
    let (nonce, info) = tls_challenge(&mut client).await;
    assert!(
        info["capabilities"]
            .as_str()
            .is_some_and(|value| value.split(',').any(|token| token == "tls-exporter")),
        "the relay advertises tls-exporter here: {info}"
    );

    let (status, response) = tls_auth(
        &mut client,
        &harness.state,
        &owner,
        &nonce,
        &harness._relay.material.fingerprint,
    )
    .await;
    assert_eq!(status, 200, "old-client auth: {response}");
    assert!(
        response["token"]
            .as_str()
            .is_some_and(|token| !token.is_empty())
    );
}

#[tokio::test]
async fn an_exporter_from_another_connection_cannot_be_replayed() {
    let harness = harness(BindingPolicy::AllowFingerprint, true).await;
    let owner = Party::new("Owner", harness.state.server_id());
    admit(&harness.state, &owner).await;

    // Connection A: the attacker (or a TLS-terminating proxy) derives the
    // exporter for a valid server nonce.
    let mut first = TlsTransport::connect(
        "localhost",
        harness.address.port(),
        harness._relay.material.fingerprint,
    )
    .await
    .expect("first Rust client connects");
    let (nonce, _) = tls_challenge(&mut first).await;
    let stolen = first.exporter(&nonce).expect("export from connection A");

    // Connection B: the same transcript arrives on a different TLS connection,
    // which is what a proxy that holds the pinned certificate can produce.
    let mut second = TlsTransport::connect(
        "localhost",
        harness.address.port(),
        harness._relay.material.fingerprint,
    )
    .await
    .expect("second Rust client connects");
    let (status, response) = tls_auth(&mut second, &harness.state, &owner, &nonce, &stolen).await;
    assert_eq!(status, 401, "auth: {response}");
    assert_eq!(response["code"], "exporter_required");

    // Control: the same identity authenticates on connection B with B's own
    // exporter and a fresh nonce, so the rejection above is the channel
    // mismatch, not a broken signature or a burned nonce.
    let (fresh, _) = tls_challenge(&mut second).await;
    let own = second.exporter(&fresh).expect("export from connection B");
    assert_ne!(own, stolen, "each connection must have its own exporter");
    let (status, response) = tls_auth(&mut second, &harness.state, &owner, &fresh, &own).await;
    assert_eq!(status, 200, "auth: {response}");
}

#[tokio::test]
async fn the_relay_advertises_tls_exporter_only_with_the_new_path() {
    async fn capabilities(exporter_active: bool) -> String {
        let directory = tempfile::tempdir().expect("temporary database directory");
        let database_path = directory.path().join("syna.db");
        let mut state = AppState::new_with_dirs(
            database_path.to_str().expect("database path"),
            Some([0x11_u8; 32]),
            directory.path().join("blobs"),
            directory.path().join("avatars"),
        )
        .expect("relay state");
        if exporter_active {
            state.enable_tls_exporter();
        }
        let (status, bytes) = call(
            &Arc::new(state),
            Request::builder()
                .method("GET")
                .uri("/v1/server")
                .body(Body::empty())
                .expect("server info request"),
        )
        .await;
        assert_eq!(status, StatusCode::OK);
        let body: Value = serde_json::from_slice(&bytes).expect("JSON server info");
        body["capabilities"]
            .as_str()
            .expect("capability string")
            .to_owned()
    }

    let inactive = capabilities(false).await;
    assert!(
        !inactive.split(',').any(|token| token == "tls-exporter"),
        "a relay without the rustls listener must not advertise tls-exporter: {inactive}"
    );
    let active = capabilities(true).await;
    assert!(
        active.split(',').any(|token| token == "tls-exporter"),
        "the rustls listener must advertise tls-exporter: {active}"
    );
}

#[tokio::test]
async fn the_relay_still_exposes_the_shared_kx_order() {
    assert_eq!(
        tls::KX_GROUP_ORDER,
        ["x25519mlkem768", "x25519", "secp256r1"]
    );
}
