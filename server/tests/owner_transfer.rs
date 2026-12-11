//! Server-owner role transfer integration tests.
//!
//! These drive the Axum router in-process and inspect SQLite rows directly.
//! Server ownership is the relay `identities.role` value; it is unrelated to
//! MLS/group ownership, which must remain unchanged by a transfer.

use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use rusqlite::Connection;
use serde_json::{Value, json};
use syna_core::SynaId;
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::deletion::DeletionTranscript;
use syna_core::group::{GroupId, GroupMember, GroupMembership, GroupRole};
use syna_core::identity::Identity;
use syna_core::owner_transfer::OwnerTransferTranscript;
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

    fn id(&self) -> SynaId {
        self.identity.syna_id()
    }

    fn id_hex(&self) -> String {
        self.id().to_hex()
    }
}

struct TestServer {
    _directory: TempDir,
    state: Arc<AppState>,
    database_path: String,
    owner: Party,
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
        _directory: directory,
        state,
        database_path: database_path_string,
        owner,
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

async fn authenticate(state: &Arc<AppState>, party: &Party, client_nonce: [u8; 32]) -> String {
    let server_nonce = challenge(state).await;
    let server_id = state.server_id();
    let syna_id = party.id();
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

async fn create_invite(state: &Arc<AppState>, token: &str) -> Value {
    let (status, response) = call(state, request("POST", "/v1/invites", Some(token), None)).await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {response}");
    response
}

async fn join_member(server: &TestServer, client_nonce: u8) -> (Party, String) {
    let invite = create_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id");
    let code = invite["code"].as_str().expect("invite code");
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
    let token = authenticate(&server.state, &member, [client_nonce; 32]).await;
    (member, token)
}

fn signed_transfer_body(
    state: &Arc<AppState>,
    signer: &Party,
    from: SynaId,
    to: SynaId,
    timestamp: u64,
    nonce: [u8; 32],
) -> Value {
    let server_id = state.server_id();
    let transcript = OwnerTransferTranscript {
        server_id: &server_id,
        from: &from,
        to: &to,
        timestamp,
        nonce: &nonce,
    };
    let signature = transcript
        .sign(&signer.identity)
        .expect("sign owner transfer");
    json!({
        "syna_id": to.to_hex(),
        "timestamp": timestamp,
        "nonce": encode_hex(&nonce),
        "signature": encode_hex(&signature),
    })
}

fn fresh_transfer_body(state: &Arc<AppState>, signer: &Party, to: SynaId) -> Value {
    let nonce = crypto::random_bytes::<32>().expect("random nonce");
    signed_transfer_body(state, signer, signer.id(), to, now_ms(), nonce)
}

async fn transfer(state: &Arc<AppState>, token: &str, body: &Value) -> (StatusCode, Value) {
    call(
        state,
        request("POST", "/v1/owner/transfer", Some(token), Some(body)),
    )
    .await
}

async fn me(state: &Arc<AppState>, token: &str) -> (StatusCode, Value) {
    call(state, request("GET", "/v1/me", Some(token), None)).await
}

fn role_of(database_path: &str, syna_id: &str) -> String {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .query_row(
            "SELECT role FROM identities WHERE syna_id = ?1",
            [syna_id],
            |row| row.get(0),
        )
        .expect("identity role")
}

fn token_count(database_path: &str, syna_id: &str) -> i64 {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .query_row(
            "SELECT COUNT(*) FROM tokens WHERE syna_id = ?1",
            [syna_id],
            |row| row.get(0),
        )
        .expect("token count")
}

fn group_role(database_path: &str, group_id: GroupId, syna_id: &str) -> i64 {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .query_row(
            "SELECT role FROM group_members WHERE group_id = ?1 AND syna_id = ?2",
            rusqlite::params![group_id.to_hex(), syna_id],
            |row| row.get(0),
        )
        .expect("group role")
}

async fn ban_identity(state: &Arc<AppState>, token: &str, syna_id: &str) {
    let (status, response) = call(
        state,
        request(
            "POST",
            "/v1/bans",
            Some(token),
            Some(&json!({ "syna_id": syna_id })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");
}

fn deletion_body(state: &Arc<AppState>, party: &Party, nonce: [u8; 32], timestamp: u64) -> Value {
    let server_id = state.server_id();
    let syna_id = party.id();
    let transcript = DeletionTranscript {
        server_id: &server_id,
        syna_id: &syna_id,
        nonce: &nonce,
        timestamp,
        action: "delete",
    };
    let signature = transcript
        .sign(&party.identity)
        .expect("sign deletion transcript");
    json!({
        "syna_id": syna_id.to_hex(),
        "nonce": encode_hex(&nonce),
        "timestamp": timestamp,
        "signature": encode_hex(&signature),
        "action": "delete",
    })
}

async fn delete_identity(state: &Arc<AppState>, token: &str, party: &Party) {
    let nonce = challenge(state).await;
    let body = deletion_body(state, party, nonce, now_ms());
    let (status, response) = call(
        state,
        request("DELETE", "/v1/identity", Some(token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "delete failed: {response}");
}

async fn create_group(server: &TestServer, member: &Party) -> GroupId {
    let now = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Ownership Transfer",
        0,
        vec![
            GroupMember::new(server.owner.id(), GroupRole::Owner, now),
            GroupMember::new(member.id(), GroupRole::Member, now),
        ],
        now,
        now,
        0,
    )
    .expect("initial membership");
    let signed = membership
        .sign(&server.owner.identity)
        .expect("signed state");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("signed group state bytes")),
    });
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/groups", Some(&server.owner_token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");
    group_id
}

fn assert_invalid_target(status: StatusCode, response: &Value) {
    assert_eq!(status, StatusCode::CONFLICT, "body: {response}");
    assert_eq!(response["code"], "owner_transfer_invalid");
}

#[tokio::test]
async fn owner_can_transfer_and_roles_swap() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;
    let body = fresh_transfer_body(&server.state, &server.owner, member.id());
    let (status, response) = transfer(&server.state, &server.owner_token, &body).await;
    assert_eq!(status, StatusCode::OK, "transfer failed: {response}");
    assert_eq!(response["owner_id"], member.id_hex());
    assert_eq!(response["previous_owner_id"], server.owner.id_hex());
    assert_eq!(
        role_of(&server.database_path, &server.owner.id_hex()),
        "member"
    );
    assert_eq!(role_of(&server.database_path, &member.id_hex()), "owner");
    assert_eq!(token_count(&server.database_path, &member.id_hex()), 1);

    let (status, old_role) = me(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(old_role["role"], "member");
    let (status, new_role) = me(&server.state, &member_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(new_role["role"], "owner");
}

#[tokio::test]
async fn non_owner_cannot_transfer() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;
    // A member can sign anything it likes; the endpoint refuses it before the
    // signature is considered.
    let body = fresh_transfer_body(&server.state, &member, server.owner.id());
    let (status, response) = transfer(&server.state, &member_token, &body).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "body: {response}");
    assert_eq!(response["code"], "forbidden");
    assert_eq!(
        role_of(&server.database_path, &server.owner.id_hex()),
        "owner"
    );
    assert_eq!(role_of(&server.database_path, &member.id_hex()), "member");

    let (status, _) = transfer(&server.state, "not-a-token", &body).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn transfer_rejects_self_unknown_banned_and_deleted_targets() {
    let server = test_server().await;
    let (banned, banned_token) = join_member(&server, 0x22).await;
    let (deleted, deleted_token) = join_member(&server, 0x33).await;
    let (valid, valid_token) = join_member(&server, 0x44).await;

    let self_body = fresh_transfer_body(&server.state, &server.owner, server.owner.id());
    let (status, response) = transfer(&server.state, &server.owner_token, &self_body).await;
    assert_invalid_target(status, &response);

    let unknown = SynaId::from_bytes([0xEE; 16]);
    let unknown_body = fresh_transfer_body(&server.state, &server.owner, unknown);
    let (status, response) = transfer(&server.state, &server.owner_token, &unknown_body).await;
    assert_invalid_target(status, &response);

    ban_identity(&server.state, &server.owner_token, &banned.id_hex()).await;
    let banned_body = fresh_transfer_body(&server.state, &server.owner, banned.id());
    let (status, response) = transfer(&server.state, &server.owner_token, &banned_body).await;
    assert_invalid_target(status, &response);

    delete_identity(&server.state, &deleted_token, &deleted).await;
    let deleted_body = fresh_transfer_body(&server.state, &server.owner, deleted.id());
    let (status, response) = transfer(&server.state, &server.owner_token, &deleted_body).await;
    assert_invalid_target(status, &response);

    assert_eq!(
        role_of(&server.database_path, &server.owner.id_hex()),
        "owner"
    );
    assert_eq!(role_of(&server.database_path, &banned.id_hex()), "member");
    assert_eq!(role_of(&server.database_path, &valid.id_hex()), "member");

    // A failed transfer must not prevent a later valid one.
    let valid_body = fresh_transfer_body(&server.state, &server.owner, valid.id());
    let (status, response) = transfer(&server.state, &server.owner_token, &valid_body).await;
    assert_eq!(status, StatusCode::OK, "valid transfer failed: {response}");
    assert_eq!(role_of(&server.database_path, &valid.id_hex()), "owner");
    let (status, role) = me(&server.state, &valid_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(role["role"], "owner");
    let (status, _) = me(&server.state, &banned_token).await;
    assert_eq!(
        status,
        StatusCode::UNAUTHORIZED,
        "ban revoked the old token"
    );
}

#[tokio::test]
async fn transfer_signature_and_timestamp_are_enforced() {
    let server = test_server().await;
    let (member, _member_token) = join_member(&server, 0x22).await;
    let now = now_ms();

    let mut tampered = fresh_transfer_body(&server.state, &server.owner, member.id());
    tampered["signature"] = json!(format!("00{}", "11".repeat(63)));
    let (status, response) = transfer(&server.state, &server.owner_token, &tampered).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "body: {response}");
    assert_eq!(response["code"], "invalid_transfer_signature");

    let nonce = crypto::random_bytes::<32>().expect("random nonce");
    let wrong_signer = signed_transfer_body(
        &server.state,
        &member,
        server.owner.id(),
        member.id(),
        now,
        nonce,
    );
    let (status, response) = transfer(&server.state, &server.owner_token, &wrong_signer).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "body: {response}");
    assert_eq!(response["code"], "invalid_transfer_signature");

    let stale_nonce = crypto::random_bytes::<32>().expect("random nonce");
    let stale = signed_transfer_body(
        &server.state,
        &server.owner,
        server.owner.id(),
        member.id(),
        now.saturating_sub(6 * 60 * 1_000),
        stale_nonce,
    );
    let (status, response) = transfer(&server.state, &server.owner_token, &stale).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "body: {response}");
    assert_eq!(response["code"], "invalid_transfer_signature");

    let future_nonce = crypto::random_bytes::<32>().expect("random nonce");
    let future = signed_transfer_body(
        &server.state,
        &server.owner,
        server.owner.id(),
        member.id(),
        now + 6 * 60 * 1_000,
        future_nonce,
    );
    let (status, response) = transfer(&server.state, &server.owner_token, &future).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "body: {response}");
    assert_eq!(response["code"], "invalid_transfer_signature");

    let (status, response) = call(
        &server.state,
        request(
            "POST",
            "/v1/owner/transfer",
            Some(&server.owner_token),
            Some(&json!({ "timestamp": now })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "body: {response}");
    assert_eq!(response["code"], "invalid_transfer_signature");

    assert_eq!(
        role_of(&server.database_path, &server.owner.id_hex()),
        "owner"
    );
    assert_eq!(role_of(&server.database_path, &member.id_hex()), "member");
}

#[tokio::test]
async fn owner_transfer_nonce_cannot_replay() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;
    let timestamp = now_ms();
    let forward_nonce = [0xA5_u8; 32];
    let forward = signed_transfer_body(
        &server.state,
        &server.owner,
        server.owner.id(),
        member.id(),
        timestamp,
        forward_nonce,
    );
    let (status, response) = transfer(&server.state, &server.owner_token, &forward).await;
    assert_eq!(status, StatusCode::OK, "first transfer failed: {response}");

    // Transfer back, which makes the original signer the owner again while the
    // original signed timestamp may still be inside the five-minute window.
    let back_nonce = [0xB6_u8; 32];
    let back = signed_transfer_body(
        &server.state,
        &member,
        member.id(),
        server.owner.id(),
        now_ms(),
        back_nonce,
    );
    let (status, response) = transfer(&server.state, &member_token, &back).await;
    assert_eq!(status, StatusCode::OK, "transfer back failed: {response}");
    assert_eq!(
        role_of(&server.database_path, &server.owner.id_hex()),
        "owner"
    );

    let (status, response) = transfer(&server.state, &server.owner_token, &forward).await;
    assert_eq!(status, StatusCode::CONFLICT, "body: {response}");
    assert_eq!(response["code"], "transfer_replay");
    assert_eq!(
        role_of(&server.database_path, &server.owner.id_hex()),
        "owner"
    );
    assert_eq!(role_of(&server.database_path, &member.id_hex()), "member");
}

#[tokio::test]
async fn old_owner_loses_owner_endpoints_and_new_owner_gains_them() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;

    let (status, _) = call(
        &server.state,
        request("GET", "/v1/bans", Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);

    let body = fresh_transfer_body(&server.state, &server.owner, member.id());
    let (status, response) = transfer(&server.state, &server.owner_token, &body).await;
    assert_eq!(status, StatusCode::OK, "transfer failed: {response}");

    let (status, response) = call(
        &server.state,
        request("GET", "/v1/bans", Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "old owner listed bans: {response}"
    );
    assert_eq!(response["code"], "forbidden");
    let (status, response) = call(
        &server.state,
        request("GET", "/v1/bans", Some(&member_token), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "new owner could not list bans: {response}"
    );

    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites", Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "old owner created invite: {response}"
    );
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/invites", Some(&member_token), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "new owner could not create invite: {response}"
    );

    let profile_body = json!({ "name": "NewOwner" });
    let (status, response) = call(
        &server.state,
        request(
            "PUT",
            "/v1/server/profile",
            Some(&server.owner_token),
            Some(&profile_body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "old owner edited profile: {response}"
    );
    let (status, response) = call(
        &server.state,
        request(
            "PUT",
            "/v1/server/profile",
            Some(&member_token),
            Some(&profile_body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "new owner could not edit profile: {response}"
    );
}

#[tokio::test]
async fn tokens_survive_transfer_and_me_reports_new_role() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;
    let owner_tokens_before = token_count(&server.database_path, &server.owner.id_hex());
    let member_tokens_before = token_count(&server.database_path, &member.id_hex());
    assert_eq!(owner_tokens_before, 1);
    assert_eq!(member_tokens_before, 1);

    let body = fresh_transfer_body(&server.state, &server.owner, member.id());
    let (status, response) = transfer(&server.state, &server.owner_token, &body).await;
    assert_eq!(status, StatusCode::OK, "transfer failed: {response}");

    assert_eq!(
        token_count(&server.database_path, &server.owner.id_hex()),
        owner_tokens_before,
        "transfer must not delete old-owner tokens"
    );
    assert_eq!(
        token_count(&server.database_path, &member.id_hex()),
        member_tokens_before,
        "transfer must not delete new-owner tokens"
    );

    let (status, old_me) = me(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(old_me["syna_id"], server.owner.id_hex());
    assert_eq!(old_me["role"], "member");
    let (status, new_me) = me(&server.state, &member_token).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(new_me["syna_id"], member.id_hex());
    assert_eq!(new_me["role"], "owner");

    // Both old and new tokens still authenticate for their own mailbox.
    for (party, token) in [
        (&server.owner, &server.owner_token),
        (&member, &member_token),
    ] {
        let uri = format!("/v1/mailboxes/{}/envelopes", party.id_hex());
        let (status, response) = call(&server.state, request("GET", &uri, Some(token), None)).await;
        assert_eq!(status, StatusCode::OK, "mailbox failed: {response}");
    }
}

#[tokio::test]
async fn transfer_does_not_change_group_roles() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;
    let group_id = create_group(&server, &member).await;
    assert_eq!(
        group_role(&server.database_path, group_id, &server.owner.id_hex()),
        1
    );
    assert_eq!(
        group_role(&server.database_path, group_id, &member.id_hex()),
        3
    );

    let body = fresh_transfer_body(&server.state, &server.owner, member.id());
    let (status, response) = transfer(&server.state, &server.owner_token, &body).await;
    assert_eq!(status, StatusCode::OK, "transfer failed: {response}");

    assert_eq!(
        role_of(&server.database_path, &server.owner.id_hex()),
        "member"
    );
    assert_eq!(role_of(&server.database_path, &member.id_hex()), "owner");
    // Server ownership changed, but the group owner is still the original owner.
    assert_eq!(
        group_role(&server.database_path, group_id, &server.owner.id_hex()),
        1
    );
    assert_eq!(
        group_role(&server.database_path, group_id, &member.id_hex()),
        3
    );

    let uri = format!("/v1/groups/{}", group_id.to_hex());
    for token in [&server.owner_token, &member_token] {
        let (status, response) = call(&server.state, request("GET", &uri, Some(token), None)).await;
        assert_eq!(status, StatusCode::OK, "group read failed: {response}");
    }

    // The old server owner no longer needs a server transfer to delete, but the
    // existing group-ownership precondition still blocks deletion.
    let nonce = challenge(&server.state).await;
    let deletion = deletion_body(&server.state, &server.owner, nonce, now_ms());
    let (status, response) = call(
        &server.state,
        request(
            "DELETE",
            "/v1/identity",
            Some(&server.owner_token),
            Some(&deletion),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT, "body: {response}");
    assert_eq!(response["code"], "groups_pending");
}
