//! Bearer-token integration tests.
//!
//! These drive the Axum router in-process and verify that tokens are stored
//! hashed, re-authentication rotates prior tokens, and expired tokens are
//! rejected and removed.

use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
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
use syna_server::api::{AppState, app};
use tempfile::TempDir;
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;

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
        let doc = identity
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
            identity_doc: doc.to_bytes().expect("identity document bytes"),
            signed_prekey: signed_prekey.public.clone(),
            one_time_prekey: Some(one_time_prekey.public.clone()),
            server_id,
        };
        Self { identity, bundle }
    }
}

struct TestServer {
    _directory: TempDir,
    state: Arc<AppState>,
    database_path: String,
    owner: Party,
    token: String,
}

async fn test_server() -> TestServer {
    let directory = tempfile::tempdir().expect("temporary server directory");
    let database_path = directory.path().join("syna.db");
    let database_path_string = database_path.to_str().expect("database path").to_owned();
    let state = Arc::new(
        AppState::new_with_dirs(
            &database_path_string,
            None,
            directory.path().join("blobs"),
            directory.path().join("avatars"),
        )
        .expect("file-backed server"),
    );
    let owner = Party::new("Owner", state.server_id());
    admit(&state, "/v1/setup", &owner, state.setup_code()).await;
    let token = authenticate(&state, &owner).await;
    TestServer {
        _directory: directory,
        state,
        database_path: database_path_string,
        owner,
        token,
    }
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

fn json_body(bytes: &[u8]) -> Value {
    serde_json::from_slice(bytes).expect("JSON response")
}

fn request(method: &str, uri: &str, token: Option<&str>, body: Option<&Value>) -> Request<Body> {
    let mut builder = Request::builder().method(method).uri(uri);
    if let Some(token) = token {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    let body = match body {
        Some(body) => {
            builder = builder.header(header::CONTENT_TYPE, "application/json");
            Body::from(body.to_string())
        }
        None => Body::empty(),
    };
    builder.body(body).expect("HTTP request")
}

async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let (status, bytes) = call(
        state,
        Request::builder()
            .method("GET")
            .uri("/v1/server")
            .body(Body::empty())
            .unwrap(),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    decode_hex(json_body(&bytes)["nonce"].as_str().expect("nonce"))
}

async fn admission_fields(
    state: &Arc<AppState>,
    party: &Party,
    mode: AdmissionMode,
) -> (String, String) {
    let nonce = challenge(state).await;
    let bundle_bytes = party.bundle.to_bytes().expect("bundle bytes");
    let bundle_sha256 = crypto::sha256(&bundle_bytes);
    let server_id = state.server_id();
    let transcript = AdmissionTranscript {
        server_id: &server_id,
        nonce: &nonce,
        mode,
        invite_id: None,
        bundle_sha256: &bundle_sha256,
    };
    let signature = transcript
        .sign(&party.identity)
        .expect("sign admission transcript");
    (encode_hex(&nonce), encode_hex(&signature))
}

async fn admit(state: &Arc<AppState>, path: &str, party: &Party, code: &str) {
    let mode = if path == "/v1/setup" {
        AdmissionMode::Setup
    } else {
        AdmissionMode::Invite
    };
    let (nonce, signature) = admission_fields(state, party, mode).await;
    let body = json!({
        "bundle": encode_b64(&party.bundle.to_bytes().expect("bundle bytes")),
        "code": code,
        "nonce": nonce,
        "signature": signature,
    });
    let (status, bytes) = call(state, request("POST", path, None, Some(&body))).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "{path}: {}",
        String::from_utf8_lossy(&bytes)
    );
}

async fn auth_body(state: &Arc<AppState>, party: &Party) -> Value {
    let server_nonce = challenge(state).await;
    let server_id = state.server_id();
    let syna_id = party.identity.syna_id();
    let exporter = [0_u8; 32];
    let client_nonce = [0x42_u8; 32];
    let transcript = AuthTranscript {
        server_id: &server_id,
        syna_id: &syna_id,
        device_id: DEVICE_ID,
        server_nonce: &server_nonce,
        client_nonce: &client_nonce,
        tls_exporter: &exporter,
    };
    let signature = transcript
        .sign(&party.identity)
        .expect("sign auth transcript");
    json!({
        "syna_id": syna_id.to_hex(),
        "device_id": DEVICE_ID,
        "nonce_s": encode_hex(&server_nonce),
        "nonce_c": encode_hex(&client_nonce),
        "tls_exporter": encode_hex(&exporter),
        "signature": encode_hex(&signature),
    })
}

async fn post_auth(state: &Arc<AppState>, body: &Value) -> (StatusCode, Value) {
    let (status, bytes) = call(state, request("POST", "/v1/auth", None, Some(body))).await;
    let body = if bytes.is_empty() {
        Value::Null
    } else {
        json_body(&bytes)
    };
    (status, body)
}

async fn authenticate(state: &Arc<AppState>, party: &Party) -> String {
    let body = auth_body(state, party).await;
    let (status, response) = post_auth(state, &body).await;
    assert_eq!(status, StatusCode::OK, "auth: {response}");
    response["token"].as_str().expect("token").to_owned()
}

async fn fetch_self(state: &Arc<AppState>, party: &Party, token: &str) -> StatusCode {
    let uri = format!("/v1/keys/{}", party.identity.syna_id().to_hex());
    call(state, request("GET", &uri, Some(token), None)).await.0
}

fn stored_tokens(database_path: &str) -> Vec<String> {
    let connection = rusqlite::Connection::open(database_path).expect("open database");
    let mut statement = connection
        .prepare("SELECT token FROM tokens")
        .expect("prepare token query");
    statement
        .query_map([], |row| row.get(0))
        .expect("query tokens")
        .collect::<Result<_, _>>()
        .expect("collect tokens")
}

#[tokio::test]
async fn token_is_hashed_at_rest() {
    let server = test_server().await;
    let stored = stored_tokens(&server.database_path);
    let digest = encode_hex(&crypto::sha256(server.token.as_bytes()));
    assert_eq!(stored.len(), 1);
    assert_eq!(stored[0], digest);
    assert!(!stored.iter().any(|value| value == &server.token));
}

#[tokio::test]
async fn auth_rejects_stored_document_identity_mismatch() {
    let server = test_server().await;
    let attacker = Identity::generate().expect("attacker identity");
    let attacker_doc = attacker
        .document("Attacker", None, 0, now_ms())
        .expect("attacker document");
    let mut tampered = server.owner.bundle.clone();
    tampered.identity_doc = attacker_doc.to_bytes().expect("document bytes");
    let tampered = tampered.to_bytes().expect("tampered bundle");
    let connection = rusqlite::Connection::open(&server.database_path).expect("open database");
    connection
        .execute(
            "UPDATE identities SET bundle = ?1 WHERE syna_id = ?2",
            rusqlite::params![tampered, server.owner.identity.syna_id().to_hex()],
        )
        .expect("tamper stored bundle");
    drop(connection);

    let server_nonce = challenge(&server.state).await;
    let client_nonce = [0x55_u8; 32];
    let exporter = [0_u8; 32];
    let syna_id = server.owner.identity.syna_id();
    let signature = AuthTranscript {
        server_id: &server.state.server_id(),
        syna_id: &syna_id,
        device_id: DEVICE_ID,
        server_nonce: &server_nonce,
        client_nonce: &client_nonce,
        tls_exporter: &exporter,
    }
    .sign(&attacker)
    .expect("attacker signature");
    let body = json!({
        "syna_id": syna_id.to_hex(),
        "device_id": DEVICE_ID,
        "nonce_s": encode_hex(&server_nonce),
        "nonce_c": encode_hex(&client_nonce),
        "tls_exporter": encode_hex(&exporter),
        "signature": encode_hex(&signature),
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/auth", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED, "{response:?}");
}

#[tokio::test]
async fn reauthentication_invalidates_previous_token() {
    let server = test_server().await;
    let previous = server.token.clone();
    let current = authenticate(&server.state, &server.owner).await;
    assert_ne!(previous, current);
    assert_eq!(
        fetch_self(&server.state, &server.owner, &previous).await,
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        fetch_self(&server.state, &server.owner, &current).await,
        StatusCode::OK
    );
    assert_eq!(stored_tokens(&server.database_path).len(), 1);
}

#[tokio::test]
async fn expired_token_is_rejected() {
    let server = test_server().await;
    let connection = rusqlite::Connection::open(&server.database_path).expect("open database");
    let updated = connection
        .execute("UPDATE tokens SET expires_at = 1", [])
        .expect("expire token");
    assert_eq!(updated, 1);
    drop(connection);

    assert_eq!(
        fetch_self(&server.state, &server.owner, &server.token).await,
        StatusCode::UNAUTHORIZED
    );
    assert!(stored_tokens(&server.database_path).is_empty());
}

#[tokio::test]
async fn auth_burst_is_rate_limited() {
    let server = test_server().await;
    let mut rejected_at = None;
    for attempt in 0..64 {
        let body = auth_body(&server.state, &server.owner).await;
        let (status, response) = post_auth(&server.state, &body).await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            assert_eq!(response["code"], "rate_limited");
            let message = response["message"].as_str().expect("rate limit message");
            assert!(
                message.contains("authentication rate limit"),
                "unexpected rate limit message: {message}"
            );
            rejected_at = Some(attempt);
            break;
        }
        assert_eq!(
            status,
            StatusCode::OK,
            "attempt {attempt} failed: {response}"
        );
    }
    let rejected_at = rejected_at.expect("repeated auth never hit the rate limit");
    assert!(
        rejected_at >= 10,
        "auth burst is too small: rejected at attempt {rejected_at}"
    );
}

#[tokio::test]
async fn rate_limited_auth_does_not_consume_nonce() {
    let server = test_server().await;
    let mut rejected_body = None;
    for attempt in 0..64 {
        let body = auth_body(&server.state, &server.owner).await;
        let (status, response) = post_auth(&server.state, &body).await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            assert_eq!(response["code"], "rate_limited");
            rejected_body = Some(body);
            break;
        }
        assert_eq!(
            status,
            StatusCode::OK,
            "attempt {attempt} failed: {response}"
        );
    }
    let rejected_body = rejected_body.expect("auth never hit the rate limit");

    // The bucket refills one token per second. Waiting longer than that must
    // let the exact signed nonce from the rejected request through; if the 429
    // had consumed it, this retry would fail with 401 instead.
    tokio::time::sleep(Duration::from_millis(1_100)).await;
    let (status, response) = post_auth(&server.state, &rejected_body).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "rate-limited nonce was consumed: {response}"
    );
    assert!(response["token"].is_string());
}

/// A relay that terminates TLS itself can require a real exporter binding and
/// reject the shipped certificate-fingerprint (and development) bindings
/// (SRV-01). It still cannot recompute the exporter until transport moves into
/// Rust, so an exporter-shaped value is accepted and the docs say so.
#[tokio::test]
async fn requiring_an_exporter_rejects_fingerprint_and_development_bindings() {
    static ENV_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _guard = ENV_LOCK.lock().unwrap_or_else(|error| error.into_inner());
    let previous = std::env::var_os("SYNA_REQUIRE_TLS_EXPORTER");
    // SAFETY: the variable is process-global; this test serializes it.
    unsafe { std::env::set_var("SYNA_REQUIRE_TLS_EXPORTER", "1") };

    let directory = tempfile::tempdir().expect("temporary server directory");
    let database_path = directory.path().join("syna.db");
    let database_path_string = database_path.to_str().expect("database path").to_owned();
    let fingerprint = [0x11_u8; 32];
    let state = Arc::new(
        AppState::new_with_dirs(
            &database_path_string,
            Some(fingerprint),
            directory.path().join("blobs"),
            directory.path().join("avatars"),
        )
        .expect("file-backed server"),
    );
    let owner = Party::new("Owner", state.server_id());
    admit(&state, "/v1/setup", &owner, state.setup_code()).await;

    async fn auth_with_exporter(
        state: &Arc<AppState>,
        party: &Party,
        exporter: [u8; 32],
    ) -> (StatusCode, Value) {
        let server_nonce = challenge(state).await;
        let client_nonce = [0x42_u8; 32];
        let syna_id = party.identity.syna_id();
        let transcript = AuthTranscript {
            server_id: &state.server_id(),
            syna_id: &syna_id,
            device_id: DEVICE_ID,
            server_nonce: &server_nonce,
            client_nonce: &client_nonce,
            tls_exporter: &exporter,
        };
        let signature = transcript.sign(&party.identity).expect("sign transcript");
        let body = json!({
            "syna_id": syna_id.to_hex(),
            "device_id": DEVICE_ID,
            "nonce_s": encode_hex(&server_nonce),
            "nonce_c": encode_hex(&client_nonce),
            "tls_exporter": encode_hex(&exporter),
            "signature": encode_hex(&signature),
        });
        post_auth(state, &body).await
    }

    let (status, response) = auth_with_exporter(&state, &owner, [0_u8; 32]).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED, "{response:?}");
    assert_eq!(response["code"], "exporter_required");

    let (status, response) = auth_with_exporter(&state, &owner, fingerprint).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED, "{response:?}");
    assert_eq!(response["code"], "exporter_required");

    // Exporter-shaped: non-zero and not the pin. Accepted as a binding, with
    // the documented limitation that the relay cannot verify it yet.
    let (status, response) = auth_with_exporter(&state, &owner, [0x22_u8; 32]).await;
    assert_eq!(status, StatusCode::OK, "{response:?}");
    assert!(
        response["token"]
            .as_str()
            .is_some_and(|token| !token.is_empty())
    );

    // SAFETY: serialized by ENV_LOCK.
    unsafe {
        match previous {
            Some(value) => std::env::set_var("SYNA_REQUIRE_TLS_EXPORTER", value),
            None => std::env::remove_var("SYNA_REQUIRE_TLS_EXPORTER"),
        }
    }
}
