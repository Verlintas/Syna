//! Persistent member-invite integration tests.
//!
//! Invites are owner-created rows hashed with Argon2id. These tests exercise
//! creation, listing, revocation, expiry, use limits, concurrent redemption,
//! restart durability, and at-rest hashing through the real HTTP router.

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
const DEFAULT_INVITE_TTL_MS: u64 = 7 * 24 * 60 * 60 * 1_000;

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
    directory: TempDir,
    state: Arc<AppState>,
    database_path: String,
    owner_token: String,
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
    let (status, response) = admit(&state, "/v1/setup", &owner, state.setup_code(), None).await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");
    let owner_token = authenticate(&state, &owner, [0x11; 32]).await;
    TestServer {
        directory,
        state,
        database_path: database_path_string,
        owner_token,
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

async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let (status, info) = call(state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    decode_hex(info["nonce"].as_str().expect("nonce"))
}

async fn admission_fields(
    state: &Arc<AppState>,
    party: &Party,
    mode: AdmissionMode,
    invite_id: Option<&str>,
) -> (String, String) {
    let nonce = challenge(state).await;
    let bundle_bytes = party.bundle.to_bytes().expect("bundle bytes");
    let bundle_sha256 = crypto::sha256(&bundle_bytes);
    let server_id = state.server_id();
    let invite_id = invite_id.map(|invite_id| decode_hex::<16>(&invite_id.to_ascii_lowercase()));
    let transcript = AdmissionTranscript {
        server_id: &server_id,
        nonce: &nonce,
        mode,
        invite_id: invite_id.as_ref(),
        bundle_sha256: &bundle_sha256,
    };
    let signature = transcript
        .sign(&party.identity)
        .expect("sign admission transcript");
    (encode_hex(&nonce), encode_hex(&signature))
}

async fn authenticate(state: &Arc<AppState>, party: &Party, client_nonce: [u8; 32]) -> String {
    let server_nonce = challenge(state).await;
    let server_id = state.server_id();
    let syna_id = party.identity.syna_id();
    let exporter = [0_u8; 32];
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
    let (status, response) = call(state, request("POST", "/v1/auth", None, Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "auth failed: {response}");
    response["token"].as_str().expect("token").to_owned()
}

async fn admit(
    state: &Arc<AppState>,
    path: &str,
    party: &Party,
    code: &str,
    invite_id: Option<&str>,
) -> (StatusCode, Value) {
    let mode = if path == "/v1/setup" {
        AdmissionMode::Setup
    } else {
        AdmissionMode::Invite
    };
    let (nonce, signature) = admission_fields(state, party, mode, invite_id).await;
    let mut body = json!({
        "bundle": encode_b64(&party.bundle.to_bytes().expect("bundle bytes")),
        "code": code,
        "nonce": nonce,
        "signature": signature,
    });
    if let Some(invite_id) = invite_id {
        body["invite_id"] = json!(invite_id);
    }
    call(state, request("POST", path, None, Some(&body))).await
}

async fn create_invite(
    state: &Arc<AppState>,
    token: &str,
    body: Option<&Value>,
) -> (StatusCode, Value) {
    call(state, request("POST", "/v1/invites", Some(token), body)).await
}

async fn create_default_invite(state: &Arc<AppState>, token: &str) -> Value {
    let (status, invite) = create_invite(state, token, None).await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {invite}");
    invite
}

async fn list_invites(state: &Arc<AppState>, token: &str) -> (StatusCode, Value) {
    call(state, request("GET", "/v1/invites", Some(token), None)).await
}

async fn revoke_invite(state: &Arc<AppState>, token: &str, invite_id: &str) -> (StatusCode, Value) {
    call(
        state,
        request(
            "DELETE",
            format!("/v1/invites/{invite_id}"),
            Some(token),
            None,
        ),
    )
    .await
}

fn listed_invite<'a>(list: &'a Value, invite_id: &str) -> &'a Value {
    list["invites"]
        .as_array()
        .expect("invites array")
        .iter()
        .find(|invite| invite["invite_id"].as_str() == Some(invite_id))
        .unwrap_or_else(|| panic!("invite {invite_id} missing from list: {list}"))
}

fn identity_count(database_path: &str) -> i64 {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .query_row("SELECT COUNT(*) FROM identities", [], |row| row.get(0))
        .expect("identity count")
}

#[tokio::test]
async fn owner_creates_lists_and_revokes_invite() {
    let server = test_server().await;
    let (status, invite) = create_invite(
        &server.state,
        &server.owner_token,
        Some(&json!({ "max_uses": 3 })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {invite}");
    let invite_id = invite["invite_id"].as_str().expect("invite_id").to_owned();
    let code = invite["code"].as_str().expect("code");
    assert_eq!(invite_id.len(), 32);
    assert!(invite_id.bytes().all(|byte| byte.is_ascii_hexdigit()));
    assert_eq!(code.len(), 10);
    assert_eq!(invite["max_uses"], 3);
    let created_at = invite["created_at"].as_u64().expect("created_at");
    let expires_at = invite["expires_at"].as_u64().expect("expires_at");
    assert!(expires_at > created_at);
    assert!(
        expires_at.saturating_sub(created_at) >= DEFAULT_INVITE_TTL_MS - 1_000,
        "default TTL must be seven days"
    );

    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK, "invite list failed: {list}");
    let listed = listed_invite(&list, &invite_id);
    assert_eq!(listed["created_at"], created_at);
    assert_eq!(listed["expires_at"], expires_at);
    assert_eq!(listed["max_uses"], 3);
    assert_eq!(listed["uses"], 0);
    assert_eq!(listed["status"], "active");

    let (status, body) = revoke_invite(&server.state, &server.owner_token, &invite_id).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "revoke failed: {body}");
    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(listed_invite(&list, &invite_id)["status"], "revoked");

    let (status, _) = revoke_invite(&server.state, &server.owner_token, &"0".repeat(32)).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn non_owner_cannot_create_or_list() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id");
    let code = invite["code"].as_str().expect("code");

    let member = Party::new("Member", server.state.server_id());
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &member,
        code,
        Some(invite_id),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "member admit failed: {response}");
    let member_token = authenticate(&server.state, &member, [0x22; 32]).await;

    let (status, response) = create_invite(&server.state, &member_token, None).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "member created invite: {response}"
    );
    let (status, response) = list_invites(&server.state, &member_token).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "member listed invites: {response}"
    );
    let (status, response) = revoke_invite(&server.state, &member_token, invite_id).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "member revoked invite: {response}"
    );

    let (status, _) = list_invites(&server.state, "not-a-token").await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = call(&server.state, request("GET", "/v1/invites", None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn multiple_invites_admit_multiple_members() {
    let server = test_server().await;
    let first = create_default_invite(&server.state, &server.owner_token).await;
    let second = create_default_invite(&server.state, &server.owner_token).await;
    let first_id = first["invite_id"].as_str().expect("first invite_id");
    let second_code = second["code"].as_str().expect("second code");
    let second_display_code = format!(
        "{}-{}",
        second_code[..5].to_uppercase(),
        second_code[5..].to_uppercase()
    );

    let alice = Party::new("Alice", server.state.server_id());
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &alice,
        first["code"].as_str().expect("first code"),
        Some(first_id),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "first redeem failed: {response}");
    assert_eq!(response["role"], "member");
    assert_eq!(response["syna_id"], alice.identity.syna_id().to_hex());

    let bob = Party::new("Bob", server.state.server_id());
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &bob,
        &second_display_code,
        None,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "second redeem failed: {response}");
    assert_eq!(response["role"], "member");
    assert_eq!(response["syna_id"], bob.identity.syna_id().to_hex());

    assert_eq!(identity_count(&server.database_path), 3);
    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(listed_invite(&list, first_id)["status"], "used");
    assert_eq!(
        listed_invite(
            &list,
            second["invite_id"].as_str().expect("second invite_id")
        )["status"],
        "used"
    );
}

#[tokio::test]
async fn expired_invite_rejected() {
    let server = test_server().await;
    let (status, invite) = create_invite(
        &server.state,
        &server.owner_token,
        Some(&json!({ "expires_in_ms": 0 })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {invite}");
    let invite_id = invite["invite_id"].as_str().expect("invite_id");
    let code = invite["code"].as_str().expect("code");
    assert_eq!(invite["expires_at"], invite["created_at"]);

    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(listed_invite(&list, invite_id)["status"], "expired");

    let member = Party::new("Expired", server.state.server_id());
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &member,
        code,
        Some(invite_id),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(response["code"], "invalid_invite");
    assert_eq!(identity_count(&server.database_path), 1);
}

#[tokio::test]
async fn revoked_invite_rejected() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id");
    let code = invite["code"].as_str().expect("code");
    let (status, body) = revoke_invite(&server.state, &server.owner_token, invite_id).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "revoke failed: {body}");

    let member = Party::new("Revoked", server.state.server_id());
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &member,
        code,
        Some(invite_id),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(response["code"], "invalid_invite");
    assert_eq!(identity_count(&server.database_path), 1);

    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(listed_invite(&list, invite_id)["status"], "revoked");
}

#[tokio::test]
async fn used_invite_rejected() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id");
    let code = invite["code"].as_str().expect("code");
    assert_eq!(invite["max_uses"], 1);

    let first = Party::new("First", server.state.server_id());
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &first,
        code,
        Some(invite_id),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "first redeem failed: {response}");

    let second = Party::new("Second", server.state.server_id());
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &second,
        code,
        Some(invite_id),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(response["code"], "invalid_invite");
    assert_eq!(identity_count(&server.database_path), 2);

    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    let listed = listed_invite(&list, invite_id);
    assert_eq!(listed["uses"], 1);
    assert_eq!(listed["status"], "used");

    let (status, low) = create_invite(
        &server.state,
        &server.owner_token,
        Some(&json!({ "max_uses": 0 })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(low["max_uses"], 1);
    let (status, high) = create_invite(
        &server.state,
        &server.owner_token,
        Some(&json!({ "max_uses": 1_000 })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(high["max_uses"], 100);
}

#[tokio::test]
async fn oversized_bundle_rejected_before_argon2() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id");

    let body = json!({
        "bundle": "A".repeat(100 * 1024),
        "code": "definitely-wrong",
        "invite_id": invite_id,
        "nonce": "00".repeat(32),
        "signature": "00".repeat(64),
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::PAYLOAD_TOO_LARGE,
        "oversized bundle was not rejected first: {response}"
    );
    assert_eq!(response["code"], "bundle_too_large");
    assert_eq!(identity_count(&server.database_path), 1);

    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(listed_invite(&list, invite_id)["uses"], 0);

    let body = json!({
        "bundle": "AAAA",
        "code": "x".repeat(65),
        "nonce": "00".repeat(32),
        "signature": "00".repeat(64),
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");
    assert_eq!(response["code"], "invalid_invite");
}

#[tokio::test]
async fn invalid_invite_id_shape_rejected() {
    let server = test_server().await;
    let party = Party::new("Invalid Shape", server.state.server_id());
    let bundle = encode_b64(&party.bundle.to_bytes().expect("bundle bytes"));

    for invite_id in [
        String::new(),
        "0".repeat(31),
        "g".repeat(32),
        "0".repeat(33),
    ] {
        let body = json!({
            "bundle": bundle,
            "code": "whatever",
            "invite_id": invite_id,
            "nonce": "00".repeat(32),
            "signature": "00".repeat(64),
        });
        let (status, response) = call(
            &server.state,
            request("POST", "/v1/invites/redeem", None, Some(&body)),
        )
        .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "response: {response}");
        assert_eq!(response["code"], "invalid_invite_id");
    }
    assert_eq!(identity_count(&server.database_path), 1);
}

#[tokio::test]
async fn uppercase_invite_id_is_normalized() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id");
    let code = invite["code"].as_str().expect("code");
    let uppercase_id = invite_id.to_ascii_uppercase();

    let member = Party::new("Uppercase", server.state.server_id());
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &member,
        code,
        Some(&uppercase_id),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "uppercase invite ID was not normalized: {response}"
    );
    assert_eq!(identity_count(&server.database_path), 2);
}

#[tokio::test]
async fn code_only_redemption_still_works() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let code = invite["code"].as_str().expect("code");
    let invite_id = invite["invite_id"].as_str().expect("invite_id");

    let member = Party::new("Code Only", server.state.server_id());
    let (status, response) = admit(&server.state, "/v1/invites/redeem", &member, code, None).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "code-only redeem failed: {response}"
    );
    assert_eq!(response["role"], "member");
    assert_eq!(response["syna_id"], member.identity.syna_id().to_hex());
    assert_eq!(identity_count(&server.database_path), 2);

    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    let listed = listed_invite(&list, invite_id);
    assert_eq!(listed["uses"], 1);
    assert_eq!(listed["status"], "used");
}

#[tokio::test]
async fn redemption_rate_limit_rejected() {
    let server = test_server().await;
    // Tiny malformed bundles fail after the cheap size checks, so each attempt
    // charges the bucket without running Argon2.
    let body = json!({
        "bundle": "AAAA",
        "code": "wrong",
        "nonce": "00".repeat(32),
        "signature": "00".repeat(64),
    });
    for attempt in 0..30 {
        let (status, response) = call(
            &server.state,
            request("POST", "/v1/invites/redeem", None, Some(&body)),
        )
        .await;
        assert_eq!(
            status,
            StatusCode::BAD_REQUEST,
            "attempt {attempt} was limited early: {response}"
        );
        assert_eq!(response["code"], "invalid_bundle");
    }
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites/redeem", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{response}");
    assert_eq!(response["code"], "rate_limited");
}

#[tokio::test]
async fn invalid_redemption_flood_does_not_consume_valid_invite() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id").to_owned();
    let code = invite["code"].as_str().expect("code").to_owned();
    let flood = Party::new("Flood", server.state.server_id());

    for index in 0..10 {
        let wrong_code = format!("wrong-{index}");
        let named_invite = (index % 2 == 0).then_some(invite_id.as_str());
        let (status, response) = admit(
            &server.state,
            "/v1/invites/redeem",
            &flood,
            &wrong_code,
            named_invite,
        )
        .await;
        assert_eq!(
            status,
            StatusCode::FORBIDDEN,
            "invalid attempt {index} was not rejected generically: {response}"
        );
        assert_eq!(response["code"], "invalid_invite");
    }
    assert_eq!(identity_count(&server.database_path), 1);

    let member = Party::new("After Flood", server.state.server_id());
    let (status, response) = admit(&server.state, "/v1/invites/redeem", &member, &code, None).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "flood consumed or corrupted the valid invite: {response}"
    );
    assert_eq!(identity_count(&server.database_path), 2);

    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    let listed = listed_invite(&list, &invite_id);
    assert_eq!(listed["uses"], 1);
    assert_eq!(listed["status"], "used");
}

#[tokio::test]
async fn concurrent_redeem_still_atomic() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id").to_owned();
    let code = invite["code"].as_str().expect("code").to_owned();
    let server_id = server.state.server_id();

    let mut handles = Vec::new();
    for index in 0..6 {
        let state = Arc::clone(&server.state);
        let invite_id = invite_id.clone();
        let code = code.clone();
        handles.push(tokio::spawn(async move {
            let party = Party::new(&format!("Concurrent {index}"), server_id);
            admit(
                &state,
                "/v1/invites/redeem",
                &party,
                &code,
                Some(&invite_id),
            )
            .await
        }));
    }

    let mut admitted = 0;
    let mut rejected = 0;
    for handle in handles {
        let (status, response) = handle.await.expect("redeem task");
        if status == StatusCode::OK {
            admitted += 1;
            assert_eq!(response["role"], "member");
        } else {
            assert!(
                status == StatusCode::FORBIDDEN || status == StatusCode::TOO_MANY_REQUESTS,
                "unexpected result: {response}"
            );
            rejected += 1;
        }
    }
    assert_eq!(admitted, 1, "max_uses=1 must admit exactly one identity");
    assert_eq!(rejected, 5);
    assert_eq!(identity_count(&server.database_path), 2);

    let (status, list) = list_invites(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    let listed = listed_invite(&list, &invite_id);
    assert_eq!(listed["uses"], 1);
    assert_eq!(listed["status"], "used");
}

#[tokio::test]
async fn restart_keeps_invites() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id").to_owned();
    let code = invite["code"].as_str().expect("code").to_owned();

    let TestServer {
        directory,
        state,
        database_path,
        owner_token,
    } = server;
    drop(state);

    let state = Arc::new(
        AppState::new_with_dirs(
            &database_path,
            None,
            directory.path().join("blobs"),
            directory.path().join("avatars"),
        )
        .expect("reopened server"),
    );
    assert!(state.claimed());
    let (status, list) = list_invites(&state, &owner_token).await;
    assert_eq!(status, StatusCode::OK, "invite list after restart: {list}");
    assert_eq!(listed_invite(&list, &invite_id)["status"], "active");

    let member = Party::new("After Restart", state.server_id());
    let (status, response) = admit(
        &state,
        "/v1/invites/redeem",
        &member,
        &code,
        Some(&invite_id),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "redeem after restart: {response}");
    let (status, list) = list_invites(&state, &owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(listed_invite(&list, &invite_id)["status"], "used");
}

#[tokio::test]
async fn code_is_not_stored_raw() {
    let server = test_server().await;
    let invite = create_default_invite(&server.state, &server.owner_token).await;
    let code = invite["code"].as_str().expect("code").to_owned();
    let invite_id = invite["invite_id"].as_str().expect("invite_id");

    let connection = Connection::open(&server.database_path).expect("open test database");
    let columns: Vec<String> = {
        let mut statement = connection
            .prepare("SELECT name FROM pragma_table_info('invites')")
            .expect("invite columns");
        statement
            .query_map([], |row| row.get(0))
            .expect("invite columns")
            .collect::<Result<_, _>>()
            .expect("invite columns")
    };
    assert!(!columns.iter().any(|column| column == "code"));
    assert!(columns.iter().any(|column| column == "code_salt"));
    assert!(columns.iter().any(|column| column == "code_hash"));

    let (salt, hash): (Vec<u8>, Vec<u8>) = connection
        .query_row(
            "SELECT code_salt, code_hash FROM invites WHERE invite_id = ?1",
            [invite_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .expect("invite hash row");
    assert_eq!(salt.len(), 16);
    assert_eq!(hash.len(), 32);
    assert_ne!(salt.as_slice(), code.as_bytes());
    assert_ne!(hash.as_slice(), code.as_bytes());
    assert!(!String::from_utf8_lossy(&hash).contains(&code));
    let matches: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM invites WHERE code_salt = ?1 OR code_hash = ?1",
            [code.as_bytes()],
            |row| row.get(0),
        )
        .expect("raw code query");
    assert_eq!(matches, 0, "the raw invite code must not be stored");
}
