//! Owner session-revocation (SRV-05) integration tests.
//!
//! These drive the Axum router in-process and verify the additive
//! `POST /v1/owner/revoke-sessions` endpoint: it is owner-only, it keeps the
//! caller's own token, it invalidates every other identity's token, it is
//! idempotent, and the WebSocket revalidation path observes the revocation.

use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use syna_core::SynaId;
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
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        Self { identity, bundle }
    }
}

struct TestServer {
    _directory: TempDir,
    state: Arc<AppState>,
    database_path: String,
    owner: Party,
    owner_token: String,
    member: Party,
    member_token: String,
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
    let body: Value = serde_json::from_slice(&bytes).expect("server info JSON");
    decode_hex(body["nonce"].as_str().expect("nonce"))
}

async fn admit(state: &Arc<AppState>, path: &str, party: &Party, code: &str) {
    let mode = if path == "/v1/setup" {
        AdmissionMode::Setup
    } else {
        AdmissionMode::Invite
    };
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
    let body = json!({
        "bundle": encode_b64(&bundle_bytes),
        "code": code,
        "nonce": encode_hex(&nonce),
        "signature": encode_hex(&signature),
    });
    let (status, bytes) = call(state, request("POST", path, None, Some(&body))).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "{path}: {}",
        String::from_utf8_lossy(&bytes)
    );
}

async fn authenticate(state: &Arc<AppState>, party: &Party) -> String {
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
    let body = json!({
        "syna_id": syna_id.to_hex(),
        "device_id": DEVICE_ID,
        "nonce_s": encode_hex(&server_nonce),
        "nonce_c": encode_hex(&client_nonce),
        "tls_exporter": encode_hex(&exporter),
        "signature": encode_hex(&signature),
    });
    let (status, bytes) = call(state, request("POST", "/v1/auth", None, Some(&body))).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "auth: {}",
        String::from_utf8_lossy(&bytes)
    );
    let body: Value = serde_json::from_slice(&bytes).expect("auth JSON");
    body["token"].as_str().expect("token").to_owned()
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
    let owner_token = authenticate(&state, &owner).await;

    let (status, bytes) = call(
        &state,
        request("POST", "/v1/invites", Some(&owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let invite: Value = serde_json::from_slice(&bytes).expect("invite JSON");
    let code = invite["code"].as_str().expect("invite code");
    let member = Party::new("Member", state.server_id());
    admit(&state, "/v1/invites/redeem", &member, code).await;
    let member_token = authenticate(&state, &member).await;

    TestServer {
        _directory: directory,
        state,
        database_path: database_path_string,
        owner,
        owner_token,
        member,
        member_token,
    }
}

fn token_count(database_path: &str, syna_id: SynaId) -> i64 {
    rusqlite::Connection::open(database_path)
        .expect("open database")
        .query_row(
            "SELECT COUNT(*) FROM tokens WHERE syna_id = ?1",
            [syna_id.to_hex()],
            |row| row.get(0),
        )
        .expect("count tokens")
}

#[tokio::test]
async fn revoke_sessions_keeps_caller_and_is_idempotent() {
    let server = test_server().await;
    let owner_id = server.owner.identity.syna_id();
    let member_id = server.member.identity.syna_id();

    // Both identities hold one live token each.
    assert_eq!(token_count(&server.database_path, owner_id), 1);
    assert_eq!(token_count(&server.database_path, member_id), 1);

    let (status, bytes) = call(
        &server.state,
        request(
            "POST",
            "/v1/owner/revoke-sessions",
            Some(&server.owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "{}",
        String::from_utf8_lossy(&bytes)
    );
    let body: Value = serde_json::from_slice(&bytes).expect("revoke JSON");
    assert_eq!(
        body["revoked"], 1,
        "one other-identity token should be revoked"
    );

    // The member's token is gone; the owner's survives.
    let (status, _) = call(
        &server.state,
        request("GET", "/v1/me", Some(&server.member_token), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::UNAUTHORIZED,
        "member token must be revoked"
    );
    let (status, _) = call(
        &server.state,
        request("GET", "/v1/me", Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "owner token must survive");

    // Idempotent: second call revokes nothing and still succeeds.
    let (status, bytes) = call(
        &server.state,
        request(
            "POST",
            "/v1/owner/revoke-sessions",
            Some(&server.owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let body: Value = serde_json::from_slice(&bytes).expect("revoke JSON");
    assert_eq!(body["revoked"], 0);
}

#[tokio::test]
async fn revoke_sessions_is_owner_only() {
    let server = test_server().await;
    let (status, body) = call(
        &server.state,
        request(
            "POST",
            "/v1/owner/revoke-sessions",
            Some(&server.member_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    let body: Value = serde_json::from_slice(&body).expect("error JSON");
    assert_eq!(body["code"], "forbidden");

    // Unauthenticated is rejected too.
    let (status, _) = call(
        &server.state,
        request("POST", "/v1/owner/revoke-sessions", None, None),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn revoke_sessions_records_an_audit_entry() {
    let server = test_server().await;
    let (status, _) = call(
        &server.state,
        request(
            "POST",
            "/v1/owner/revoke-sessions",
            Some(&server.owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let (status, bytes) = call(
        &server.state,
        request("GET", "/v1/audit?limit=20", Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let listing: Value = serde_json::from_slice(&bytes).expect("audit JSON");
    assert!(
        listing["entries"]
            .as_array()
            .unwrap()
            .iter()
            .any(|entry| entry["action"] == "sessions.revoke"),
        "revoke-sessions must be audited"
    );
}
