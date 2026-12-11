//! Owner-managed identity ban integration tests.
//!
//! Bans are additive owner-only rows. They revoke bearer tokens and block
//! authentication and admission without deleting the identity or its group
//! membership mirror rows.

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
use syna_core::group::{
    GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole, SignedGroupState,
};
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

fn decode_b64(value: &str) -> Vec<u8> {
    URL_SAFE_NO_PAD.decode(value).expect("base64url value")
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

async fn auth_body(state: &Arc<AppState>, party: &Party, client_nonce: [u8; 32]) -> Value {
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
    call(state, request("POST", "/v1/auth", None, Some(body))).await
}

async fn authenticate(state: &Arc<AppState>, party: &Party, client_nonce: [u8; 32]) -> String {
    let body = auth_body(state, party, client_nonce).await;
    let (status, response) = post_auth(state, &body).await;
    assert_eq!(status, StatusCode::OK, "auth failed: {response}");
    response["token"].as_str().expect("token").to_owned()
}

async fn create_invite(state: &Arc<AppState>, token: &str) -> Value {
    let (status, response) = call(state, request("POST", "/v1/invites", Some(token), None)).await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {response}");
    response
}

async fn join_member(server: &TestServer) -> (Party, String) {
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
    let token = authenticate(&server.state, &member, [0x22; 32]).await;
    (member, token)
}

async fn create_ban(
    state: &Arc<AppState>,
    token: &str,
    syna_id: &str,
    reason: Option<&str>,
) -> (StatusCode, Value) {
    let mut body = json!({ "syna_id": syna_id });
    if let Some(reason) = reason {
        body["reason"] = json!(reason);
    }
    call(state, request("POST", "/v1/bans", Some(token), Some(&body))).await
}

async fn list_bans(state: &Arc<AppState>, token: &str) -> (StatusCode, Value) {
    call(state, request("GET", "/v1/bans", Some(token), None)).await
}

async fn delete_ban(state: &Arc<AppState>, token: &str, syna_id: &str) -> (StatusCode, Value) {
    call(
        state,
        request("DELETE", format!("/v1/bans/{syna_id}"), Some(token), None),
    )
    .await
}

fn row_count(database_path: &str, sql: &str, params: &[&str]) -> i64 {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .query_row(
            sql,
            rusqlite::params_from_iter(params.iter().copied()),
            |row| row.get(0),
        )
        .expect("count query")
}

fn token_count(database_path: &str, syna_id: &str) -> i64 {
    row_count(
        database_path,
        "SELECT COUNT(*) FROM tokens WHERE syna_id = ?1",
        &[syna_id],
    )
}

fn insert_token(database_path: &str, syna_id: &str, raw_token: &str) {
    let connection = Connection::open(database_path).expect("open test database");
    let digest = encode_hex(&crypto::sha256(raw_token.as_bytes()));
    connection
        .execute(
            "INSERT INTO tokens (token, syna_id, expires_at) VALUES (?1, ?2, ?3)",
            rusqlite::params![digest, syna_id, now_ms().saturating_add(60_000) as i64],
        )
        .expect("insert token");
}

fn group_state_body(state: &SignedGroupState, event: Option<&GroupEvent>) -> Value {
    let mut body = json!({
        "state": encode_b64(&state.to_bytes().expect("signed group state bytes")),
    });
    if let Some(event) = event {
        body["event"] = json!(encode_b64(&event.to_bytes().expect("group event bytes")));
    }
    body
}

async fn create_group_with_member(
    state: &Arc<AppState>,
    owner: &Party,
    owner_token: &str,
    member: &Party,
) -> GroupId {
    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Ban Behavior",
        0,
        vec![
            GroupMember::new(owner.id(), GroupRole::Owner, created_at),
            GroupMember::new(member.id(), GroupRole::Member, created_at),
        ],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, "Ban Behavior", owner.id(), created_at).expect("create event");
    create.sign(&owner.identity).expect("signed create event");
    let body = group_state_body(&signed, Some(&create));
    let (status, response) = call(
        state,
        request("POST", "/v1/groups", Some(owner_token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");
    group_id
}

#[tokio::test]
async fn owner_can_ban_list_and_unban() {
    let server = test_server().await;
    let (member, _member_token) = join_member(&server).await;
    let member_id = member.id_hex();
    let before = now_ms();

    let (status, response) = create_ban(
        &server.state,
        &server.owner_token,
        &member_id,
        Some("harassment"),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");
    assert_eq!(response["banned"], true);

    let (status, response) = list_bans(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK, "ban list failed: {response}");
    let bans = response["bans"].as_array().expect("bans array");
    assert_eq!(bans.len(), 1);
    let ban = &bans[0];
    assert_eq!(ban["syna_id"], member_id);
    assert_eq!(ban["banned_by"], server.owner.id_hex());
    assert!(
        ban["created_at"].as_u64().expect("created_at") >= before,
        "created_at must be the server timestamp"
    );
    assert_eq!(ban["reason"], "harassment");

    let (status, body) = delete_ban(&server.state, &server.owner_token, &member_id).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "unban failed: {body}");
    let (status, response) = list_bans(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert!(response["bans"].as_array().expect("bans array").is_empty());

    let (status, _) = delete_ban(&server.state, &server.owner_token, &member_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn non_owner_cannot_manage_bans() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server).await;
    let owner_id = server.owner.id_hex();

    let (status, response) =
        create_ban(&server.state, &member_token, &owner_id, Some("not allowed")).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member banned: {response}");
    let (status, response) = list_bans(&server.state, &member_token).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member listed: {response}");
    let (status, response) = delete_ban(&server.state, &member_token, &owner_id).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member unbanned: {response}");

    let (status, _) = create_ban(&server.state, "not-a-token", &member.id_hex(), None).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = call(&server.state, request("GET", "/v1/bans", None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = call(
        &server.state,
        request(
            "DELETE",
            format!("/v1/bans/{}", member.id_hex()),
            None,
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    assert_eq!(
        row_count(&server.database_path, "SELECT COUNT(*) FROM bans", &[],),
        0,
        "non-owner requests must not create ban rows"
    );
}

#[tokio::test]
async fn banned_identity_cannot_authenticate_or_redeem() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server).await;
    let member_id = member.id_hex();
    let invite = create_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id").to_owned();
    let invite_code = invite["code"].as_str().expect("invite code").to_owned();

    let (status, response) = create_ban(
        &server.state,
        &server.owner_token,
        &member_id,
        Some("abuse"),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");
    assert_eq!(
        token_count(&server.database_path, &member_id),
        0,
        "ban must delete the identity's bearer tokens"
    );

    // The old token was removed, so it no longer resolves to an identity.
    let bundle_uri = format!("/v1/keys/{member_id}");
    let (status, _) = call(
        &server.state,
        request("GET", &bundle_uri, Some(&member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    // Any token that appears later is still refused with the stable ban error.
    insert_token(&server.database_path, &member_id, "banned-after-ban");
    let (status, response) = call(
        &server.state,
        request("GET", &bundle_uri, Some("banned-after-ban"), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "banned token: {response}");
    assert_eq!(response["code"], "banned");

    // An unauthenticated probe must not distinguish a banned identity from a
    // bad signature.
    let mut probe = auth_body(&server.state, &member, [0x32; 32]).await;
    probe["signature"] = json!("00".repeat(64));
    let (status, response) = post_auth(&server.state, &probe).await;
    assert_eq!(
        status,
        StatusCode::UNAUTHORIZED,
        "unsigned banned probe: {response}"
    );
    assert_ne!(response["code"], "banned");

    // Signature authentication is refused before a token is issued.
    let body = auth_body(&server.state, &member, [0x33; 32]).await;
    let (status, response) = post_auth(&server.state, &body).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "banned auth: {response}");
    assert_eq!(response["code"], "banned");

    // A fresh valid invite cannot re-admit the banned identity.
    let (status, response) = admit(
        &server.state,
        "/v1/invites/redeem",
        &member,
        &invite_code,
        Some(&invite_id),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "banned redeem: {response}");
    assert_eq!(response["code"], "banned");

    // Setup admission refuses before revealing that the server is claimed.
    let (status, response) = admit(&server.state, "/v1/setup", &member, "", None).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "banned setup: {response}");
    assert_eq!(response["code"], "banned");

    // Unbanning restores normal authentication.
    let (status, body) = delete_ban(&server.state, &server.owner_token, &member_id).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "unban failed: {body}");
    let token = authenticate(&server.state, &member, [0x44; 32]).await;
    assert!(!token.is_empty());
}

#[tokio::test]
async fn ban_is_idempotent_and_reason_is_bounded() {
    let server = test_server().await;
    let (member, _member_token) = join_member(&server).await;
    let member_id = member.id_hex();
    let original_reason = "r".repeat(200);

    let (status, response) = create_ban(
        &server.state,
        &server.owner_token,
        &member_id,
        Some(&original_reason),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");

    let (status, response) = create_ban(
        &server.state,
        &server.owner_token,
        &member_id,
        Some("replacement reason"),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "repeat ban failed: {response}");
    assert_eq!(response["banned"], true);

    let (status, response) = list_bans(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    let bans = response["bans"].as_array().expect("bans array");
    assert_eq!(bans.len(), 1, "a repeat ban must not create a second row");
    assert_eq!(bans[0]["reason"], original_reason);
    assert!(
        bans[0]["created_at"].as_u64().expect("created_at") > 0,
        "the ban timestamp is stored in milliseconds"
    );

    let other = Party::new("Other", server.state.server_id());
    let too_long = "x".repeat(201);
    let (status, response) = create_ban(
        &server.state,
        &server.owner_token,
        &other.id_hex(),
        Some(&too_long),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "long reason: {response}");
    assert_eq!(response["code"], "invalid_reason");
    assert_eq!(
        row_count(&server.database_path, "SELECT COUNT(*) FROM bans", &[],),
        1,
        "an overlong reason must not create a row"
    );
}

#[tokio::test]
async fn owner_cannot_ban_self() {
    let server = test_server().await;
    let owner_id = server.owner.id_hex();

    let (status, response) =
        create_ban(&server.state, &server.owner_token, &owner_id, Some("self")).await;
    assert_eq!(status, StatusCode::CONFLICT, "self-ban: {response}");
    assert_eq!(response["code"], "owner_cannot_be_banned");

    let (status, response) = list_bans(&server.state, &server.owner_token).await;
    assert_eq!(status, StatusCode::OK);
    assert!(
        response["bans"].as_array().expect("bans array").is_empty(),
        "the owner must never appear in the ban list"
    );
    assert_eq!(
        row_count(&server.database_path, "SELECT COUNT(*) FROM bans", &[],),
        0
    );

    // The owner's bearer token remains valid.
    let (status, _) = call(
        &server.state,
        request(
            "GET",
            format!("/v1/keys/{owner_id}"),
            Some(&server.owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn ban_does_not_delete_identity_or_group_membership() {
    let server = test_server().await;
    let (member, _member_token) = join_member(&server).await;
    let member_id = member.id_hex();
    let group_id =
        create_group_with_member(&server.state, &server.owner, &server.owner_token, &member).await;
    let group_id_hex = group_id.to_hex();

    let (status, response) = create_ban(
        &server.state,
        &server.owner_token,
        &member_id,
        Some("documented behavior"),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");

    // Current behavior: a ban blocks auth and rejoin, but leaves both the
    // identity row and the group membership mirror intact. The owner can still
    // remove the member from the group through the normal signed group update.
    assert_eq!(
        row_count(
            &server.database_path,
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            &[&member_id],
        ),
        1,
        "ban must not delete the identity row"
    );
    assert_eq!(
        row_count(
            &server.database_path,
            "SELECT COUNT(*) FROM group_members WHERE group_id = ?1 AND syna_id = ?2",
            &[&group_id_hex, &member_id],
        ),
        1,
        "ban must not delete the group membership row"
    );

    let (status, response) = call(
        &server.state,
        request(
            "GET",
            format!("/v1/groups/{group_id_hex}"),
            Some(&server.owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group fetch failed: {response}");
    let signed = SignedGroupState::from_bytes(&decode_b64(
        response["state"].as_str().expect("group state"),
    ))
    .expect("stored signed state");
    assert!(
        signed.membership.has_member(member.id()),
        "the group mirror must still contain the banned member"
    );

    let body = auth_body(&server.state, &member, [0x55; 32]).await;
    let (status, response) = post_auth(&server.state, &body).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "banned auth: {response}");
    assert_eq!(response["code"], "banned");
}

#[tokio::test]
async fn cannot_ban_group_owner() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server).await;
    let member_id = member.id_hex();

    let _group_id =
        create_group_with_member(&server.state, &member, &member_token, &server.owner).await;

    let (status, response) = create_ban(
        &server.state,
        &server.owner_token,
        &member_id,
        Some("group owner"),
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT, "group-owner ban: {response}");
    assert_eq!(response["code"], "group_owner_cannot_be_banned");
    assert_eq!(
        row_count(
            &server.database_path,
            "SELECT COUNT(*) FROM bans WHERE syna_id = ?1",
            &[&member_id],
        ),
        0,
        "a rejected ban must not insert a row"
    );
}
