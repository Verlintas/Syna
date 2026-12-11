//! Signed, nonce-bound setup and invite admission tests.
//!
//! A self-signed prekey bundle is public, so registration must also prove
//! control of the identity key over a fresh server nonce. These tests reject
//! missing signatures, replayed nonces, wrong server bindings, wrong modes and
//! invites, and bundle-hash substitutions.

use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use rusqlite::Connection;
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
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        Self { identity, bundle }
    }

    fn bundle_bytes(&self) -> Vec<u8> {
        self.bundle.to_bytes().expect("bundle bytes")
    }
}

struct TestServer {
    directory: TempDir,
    state: Arc<AppState>,
    database_path: String,
}

impl TestServer {
    fn restart(&mut self) {
        self.state = Arc::new(
            AppState::new_with_dirs(
                &self.database_path,
                None,
                self.directory.path().join("blobs"),
                self.directory.path().join("avatars"),
            )
            .expect("reopened file-backed server"),
        );
    }
}

async fn fresh_server() -> TestServer {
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
    TestServer {
        directory,
        state,
        database_path: database_path_string,
    }
}

fn request(
    method: &str,
    uri: impl AsRef<str>,
    token: Option<&str>,
    body: Option<&Value>,
) -> Request<Body> {
    let mut builder = Request::builder().method(method).uri(uri.as_ref());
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

async fn call(state: &Arc<AppState>, request: Request<Body>) -> (StatusCode, Value) {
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
        .to_bytes();
    let body = if bytes.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&bytes).expect("JSON response")
    };
    (status, body)
}

async fn server_nonce(state: &Arc<AppState>) -> [u8; 32] {
    let (status, info) = call(state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    decode_hex(info["nonce"].as_str().expect("nonce"))
}

async fn admission_fields(
    state: &Arc<AppState>,
    identity: &Identity,
    bundle_sha256: [u8; 32],
    mode: AdmissionMode,
    invite_id: Option<[u8; 16]>,
    signing_server_id: [u8; 16],
) -> (String, String) {
    let nonce = server_nonce(state).await;
    let transcript = AdmissionTranscript {
        server_id: &signing_server_id,
        nonce: &nonce,
        mode,
        invite_id: invite_id.as_ref(),
        bundle_sha256: &bundle_sha256,
    };
    let signature = transcript
        .sign(identity)
        .expect("sign admission transcript");
    (encode_hex(&nonce), encode_hex(&signature))
}

async fn signed_fields(
    state: &Arc<AppState>,
    party: &Party,
    mode: AdmissionMode,
    invite_id: Option<[u8; 16]>,
) -> (String, String) {
    let bundle_sha256 = crypto::sha256(&party.bundle_bytes());
    admission_fields(
        state,
        &party.identity,
        bundle_sha256,
        mode,
        invite_id,
        state.server_id(),
    )
    .await
}

async fn setup_body(state: &Arc<AppState>, party: &Party) -> Value {
    let bundle = party.bundle_bytes();
    let (nonce, signature) = signed_fields(state, party, AdmissionMode::Setup, None).await;
    json!({
        "bundle": encode_b64(&bundle),
        "code": state.setup_code(),
        "nonce": nonce,
        "signature": signature,
    })
}

async fn authenticate(state: &Arc<AppState>, party: &Party, client_nonce: [u8; 32]) -> String {
    let nonce = server_nonce(state).await;
    let server_id = state.server_id();
    let syna_id = party.identity.syna_id();
    let exporter = [0_u8; 32];
    let transcript = AuthTranscript {
        server_id: &server_id,
        syna_id: &syna_id,
        device_id: DEVICE_ID,
        server_nonce: &nonce,
        client_nonce: &client_nonce,
        tls_exporter: &exporter,
    };
    let signature = transcript
        .sign(&party.identity)
        .expect("sign auth transcript");
    let body = json!({
        "syna_id": syna_id.to_hex(),
        "device_id": DEVICE_ID,
        "nonce_s": encode_hex(&nonce),
        "nonce_c": encode_hex(&client_nonce),
        "tls_exporter": encode_hex(&exporter),
        "signature": encode_hex(&signature),
    });
    let (status, response) = call(state, request("POST", "/v1/auth", None, Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "auth failed: {response}");
    response["token"].as_str().expect("token").to_owned()
}

async fn create_invite(state: &Arc<AppState>, token: &str) -> Value {
    let (status, invite) = call(state, request("POST", "/v1/invites", Some(token), None)).await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {invite}");
    invite
}

fn identity_count(database_path: &str) -> i64 {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .query_row("SELECT COUNT(*) FROM identities", [], |row| row.get(0))
        .expect("identity count")
}

fn invite_uses(database_path: &str, invite_id: &str) -> i64 {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .query_row(
            "SELECT uses FROM invites WHERE invite_id = ?1",
            [invite_id],
            |row| row.get(0),
        )
        .expect("invite uses")
}

#[tokio::test]
async fn setup_requires_signature() {
    let server = fresh_server().await;
    let party = Party::new("Missing Signature", server.state.server_id());
    let bundle = party.bundle_bytes();
    let nonce = server_nonce(&server.state).await;
    let body = json!({
        "bundle": encode_b64(&bundle),
        "code": server.state.setup_code(),
        "nonce": encode_hex(&nonce),
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "response: {response}");
    assert_eq!(response["code"], "invalid_admission");
    assert_eq!(identity_count(&server.database_path), 0);

    let body = json!({
        "bundle": encode_b64(&bundle),
        "code": server.state.setup_code(),
        "nonce": encode_hex(&nonce),
        "signature": "00".repeat(63),
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "response: {response}");
    assert_eq!(response["code"], "invalid_admission");
    assert_eq!(identity_count(&server.database_path), 0);
}

#[tokio::test]
async fn setup_rejects_replayed_nonce() {
    let server = fresh_server().await;
    let party = Party::new("Replay", server.state.server_id());
    let body = setup_body(&server.state, &party).await;

    // Force the first registration transaction to roll back after the nonce is
    // consumed, leaving the server unclaimed with the nonce already burned.
    let connection = Connection::open(&server.database_path).expect("open test database");
    connection
        .execute(
            "INSERT INTO mailboxes (syna_id, next_seq) VALUES (?1, 1)",
            [party.identity.syna_id().to_hex()],
        )
        .expect("conflicting mailbox");
    drop(connection);

    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::INTERNAL_SERVER_ERROR, "{response}");
    assert_eq!(identity_count(&server.database_path), 0);

    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT, "response: {response}");
    assert_eq!(response["code"], "replay");
    assert_eq!(identity_count(&server.database_path), 0);
}

#[tokio::test]
async fn setup_rejects_wrong_server_id() {
    let server = fresh_server().await;
    let party = Party::new("Wrong Server", server.state.server_id());
    let bundle = party.bundle_bytes();
    let bundle_sha256 = crypto::sha256(&bundle);
    let (nonce, signature) = admission_fields(
        &server.state,
        &party.identity,
        bundle_sha256,
        AdmissionMode::Setup,
        None,
        [0xAA; 16],
    )
    .await;
    let body = json!({
        "bundle": encode_b64(&bundle),
        "code": server.state.setup_code(),
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "response: {response}");
    assert_eq!(response["code"], "invalid_admission");
    assert_eq!(identity_count(&server.database_path), 0);
}

#[tokio::test]
async fn invite_accepts_signed_admission() {
    let server = fresh_server().await;
    let owner = Party::new("Owner", server.state.server_id());
    let body = setup_body(&server.state, &owner).await;
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");
    let owner_token = authenticate(&server.state, &owner, [0x11; 32]).await;

    let invite = create_invite(&server.state, &owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite id");
    let invite_id_bytes = decode_hex::<16>(invite_id);
    let member = Party::new("Member", server.state.server_id());
    let bundle = member.bundle_bytes();
    let (nonce, signature) = signed_fields(
        &server.state,
        &member,
        AdmissionMode::Invite,
        Some(invite_id_bytes),
    )
    .await;
    let body = json!({
        "bundle": encode_b64(&bundle),
        "code": invite["code"].as_str().expect("invite code"),
        "invite_id": invite_id,
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "redeem failed: {response}");
    assert_eq!(response["role"], "member");
    assert_eq!(identity_count(&server.database_path), 2);

    // A second invite redeemed by code only signs `invite_id = null`.
    let second_invite = create_invite(&server.state, &owner_token).await;
    let second_member = Party::new("Code Only", server.state.server_id());
    let (nonce, signature) =
        signed_fields(&server.state, &second_member, AdmissionMode::Invite, None).await;
    let body = json!({
        "bundle": encode_b64(&second_member.bundle_bytes()),
        "code": second_invite["code"].as_str().expect("invite code"),
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "code-only redeem failed: {response}"
    );
    assert_eq!(identity_count(&server.database_path), 3);
}

#[tokio::test]
async fn invite_rejects_wrong_mode_or_invite_id() {
    let server = fresh_server().await;
    let owner = Party::new("Owner", server.state.server_id());
    let body = setup_body(&server.state, &owner).await;
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");
    let owner_token = authenticate(&server.state, &owner, [0x11; 32]).await;
    let invite = create_invite(&server.state, &owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite id");
    let invite_id_bytes = decode_hex::<16>(invite_id);
    let other_invite = [0x5A; 16];
    let member = Party::new("Wrong Binding", server.state.server_id());
    let bundle = member.bundle_bytes();

    for (mode, signed_invite, name) in [
        (AdmissionMode::Setup, Some(invite_id_bytes), "wrong mode"),
        (AdmissionMode::Invite, Some(other_invite), "wrong invite id"),
        (AdmissionMode::Invite, None, "missing invite id"),
    ] {
        let (nonce, signature) = signed_fields(&server.state, &member, mode, signed_invite).await;
        let body = json!({
            "bundle": encode_b64(&bundle),
            "code": invite["code"].as_str().expect("invite code"),
            "invite_id": invite_id,
            "nonce": nonce,
            "signature": signature,
        });
        let (status, response) = call(
            &server.state,
            request("POST", "/v1/invites/redeem", None, Some(&body)),
        )
        .await;
        assert_eq!(
            status,
            StatusCode::BAD_REQUEST,
            "{name} was not rejected: {response}"
        );
        assert_eq!(response["code"], "invalid_admission", "{name}");
    }
    assert_eq!(identity_count(&server.database_path), 1);
}

#[tokio::test]
async fn setup_retry_after_lost_response_returns_owner() {
    let mut server = fresh_server().await;
    let owner = Party::new("Retry Owner", server.state.server_id());
    let body = setup_body(&server.state, &owner).await;
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");
    assert_eq!(response["role"], "owner");
    assert_eq!(identity_count(&server.database_path), 1);

    // A lost response retry does not need the setup code, even when the client
    // sends the wrong one, because the registered owner bundle is unchanged.
    let bundle = owner.bundle_bytes();
    let (nonce, signature) = signed_fields(&server.state, &owner, AdmissionMode::Setup, None).await;
    let retry = json!({
        "bundle": encode_b64(&bundle),
        "code": "WRONG-CODE",
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&retry)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "retry failed: {response}");
    assert_eq!(response["syna_id"], owner.identity.syna_id().to_hex());
    assert_eq!(response["role"], "owner");
    assert_eq!(identity_count(&server.database_path), 1);

    // The same retry must also work after a restart, where the server starts
    // claimed and keeps no setup verifier at all.
    server.restart();
    let (nonce, signature) = signed_fields(&server.state, &owner, AdmissionMode::Setup, None).await;
    let retry_after_restart = json!({
        "bundle": encode_b64(&bundle),
        "code": "",
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&retry_after_restart)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "retry after restart failed: {response}"
    );
    assert_eq!(response["role"], "owner");
    assert_eq!(identity_count(&server.database_path), 1);
}

#[tokio::test]
async fn setup_retry_with_different_bundle_is_rejected() {
    let server = fresh_server().await;
    let mut owner = Party::new("Changed Bundle", server.state.server_id());
    let body = setup_body(&server.state, &owner).await;
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");

    // Keep the same Syna ID but replace the one-time prekey so the stored
    // bundle bytes no longer match the retry.
    owner.bundle.one_time_prekey = Some(
        OneTimePreKeyRecord::create(&owner.identity, 99)
            .expect("replacement one-time prekey")
            .public,
    );
    let bundle = owner.bundle_bytes();
    let (nonce, signature) = signed_fields(&server.state, &owner, AdmissionMode::Setup, None).await;
    let retry = json!({
        "bundle": encode_b64(&bundle),
        "code": server.state.setup_code(),
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&retry)),
    )
    .await;
    assert_ne!(status, StatusCode::OK, "different bundle was admitted");
    assert_eq!(status, StatusCode::CONFLICT);
    assert_eq!(response["code"], "conflict");
    assert_eq!(identity_count(&server.database_path), 1);
}

#[tokio::test]
async fn invite_retry_after_lost_response_returns_member() {
    let server = fresh_server().await;
    let owner = Party::new("Owner", server.state.server_id());
    let body = setup_body(&server.state, &owner).await;
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");
    let owner_token = authenticate(&server.state, &owner, [0x21; 32]).await;
    let invite = create_invite(&server.state, &owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite id");
    let invite_id_bytes = decode_hex::<16>(invite_id);
    let code = invite["code"].as_str().expect("invite code");

    let member = Party::new("Retry Member", server.state.server_id());
    let bundle = member.bundle_bytes();
    let (nonce, signature) = signed_fields(
        &server.state,
        &member,
        AdmissionMode::Invite,
        Some(invite_id_bytes),
    )
    .await;
    let redeem = json!({
        "bundle": encode_b64(&bundle),
        "code": code,
        "invite_id": invite_id,
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&redeem)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "redeem failed: {response}");
    assert_eq!(response["role"], "member");
    assert_eq!(identity_count(&server.database_path), 2);
    assert_eq!(invite_uses(&server.database_path, invite_id), 1);

    // The invite is now fully used, but an exact member retry still succeeds
    // and must not consume another use.
    let (nonce, signature) = signed_fields(
        &server.state,
        &member,
        AdmissionMode::Invite,
        Some(invite_id_bytes),
    )
    .await;
    let retry = json!({
        "bundle": encode_b64(&bundle),
        "code": "WRONG-CODE",
        "invite_id": invite_id,
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&retry)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "retry failed: {response}");
    assert_eq!(response["syna_id"], member.identity.syna_id().to_hex());
    assert_eq!(response["role"], "member");
    assert_eq!(identity_count(&server.database_path), 2);
    assert_eq!(invite_uses(&server.database_path, invite_id), 1);
}

#[tokio::test]
async fn invite_retry_with_wrong_identity_is_rejected() {
    let server = fresh_server().await;
    let owner = Party::new("Owner", server.state.server_id());
    let body = setup_body(&server.state, &owner).await;
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");
    let owner_token = authenticate(&server.state, &owner, [0x22; 32]).await;
    let invite = create_invite(&server.state, &owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite id");
    let invite_id_bytes = decode_hex::<16>(invite_id);
    let code = invite["code"].as_str().expect("invite code");

    let mut member = Party::new("Member", server.state.server_id());
    let bundle = member.bundle_bytes();
    let (nonce, signature) = signed_fields(
        &server.state,
        &member,
        AdmissionMode::Invite,
        Some(invite_id_bytes),
    )
    .await;
    let redeem = json!({
        "bundle": encode_b64(&bundle),
        "code": code,
        "invite_id": invite_id,
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&redeem)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "redeem failed: {response}");
    assert_eq!(invite_uses(&server.database_path, invite_id), 1);

    // Same Syna ID but changed bundle bytes must not take the idempotent path.
    member.bundle.one_time_prekey = Some(
        OneTimePreKeyRecord::create(&member.identity, 77)
            .expect("replacement one-time prekey")
            .public,
    );
    let changed_bundle = member.bundle_bytes();
    let (nonce, signature) = signed_fields(
        &server.state,
        &member,
        AdmissionMode::Invite,
        Some(invite_id_bytes),
    )
    .await;
    let changed_retry = json!({
        "bundle": encode_b64(&changed_bundle),
        "code": code,
        "invite_id": invite_id,
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&changed_retry)),
    )
    .await;
    assert_ne!(status, StatusCode::OK, "changed bundle was admitted");
    assert_eq!(response["code"], "invalid_invite");

    // A different identity also cannot reuse the consumed invite.
    let impostor = Party::new("Impostor", server.state.server_id());
    let (nonce, signature) = signed_fields(
        &server.state,
        &impostor,
        AdmissionMode::Invite,
        Some(invite_id_bytes),
    )
    .await;
    let impostor_retry = json!({
        "bundle": encode_b64(&impostor.bundle_bytes()),
        "code": code,
        "invite_id": invite_id,
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&impostor_retry)),
    )
    .await;
    assert_ne!(status, StatusCode::OK, "wrong identity was admitted");
    assert_eq!(response["code"], "invalid_invite");
    assert_eq!(identity_count(&server.database_path), 2);
    assert_eq!(invite_uses(&server.database_path, invite_id), 1);
}

#[tokio::test]
async fn idempotent_retry_still_requires_valid_nonce_signature() {
    let server = fresh_server().await;
    let owner = Party::new("Nonce Check", server.state.server_id());
    let body = setup_body(&server.state, &owner).await;
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");

    // Replaying the original nonce must fail even though the bundle now matches.
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "replay was admitted: {response}"
    );
    assert_eq!(response["code"], "replay");
    assert_eq!(identity_count(&server.database_path), 1);

    // A fresh nonce with a signature over the wrong bundle hash is rejected.
    let bundle = owner.bundle_bytes();
    let (nonce, signature) = admission_fields(
        &server.state,
        &owner.identity,
        [0xAA; 32],
        AdmissionMode::Setup,
        None,
        server.state.server_id(),
    )
    .await;
    let forged = json!({
        "bundle": encode_b64(&bundle),
        "code": server.state.setup_code(),
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&forged)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "forged signature was admitted: {response}"
    );
    assert_eq!(response["code"], "invalid_admission");
    assert_eq!(identity_count(&server.database_path), 1);
}

#[tokio::test]
async fn admission_bundle_hash_mismatch_rejected() {
    let server = fresh_server().await;
    let party = Party::new("Wrong Bundle", server.state.server_id());
    let bundle = party.bundle_bytes();
    let (nonce, signature) = admission_fields(
        &server.state,
        &party.identity,
        [0xFF; 32],
        AdmissionMode::Setup,
        None,
        server.state.server_id(),
    )
    .await;
    let body = json!({
        "bundle": encode_b64(&bundle),
        "code": server.state.setup_code(),
        "nonce": nonce,
        "signature": signature,
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/setup", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "response: {response}");
    assert_eq!(response["code"], "invalid_admission");
    assert_eq!(identity_count(&server.database_path), 0);
    drop(server.directory);
}
