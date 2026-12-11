//! Owner-visible audit log integration tests.
//!
//! These drive the real Axum router and inspect the SQLite rows directly. The
//! audit log is bounded, owner-only, and records identifiers rather than
//! message content or other secret material.

use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use rusqlite::Connection;
use serde_json::{Value, json};
use syna_core::MessageId;
use syna_core::SynaId;
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::deletion::DeletionTranscript;
use syna_core::envelope::{Envelope, EnvelopeType, Header, RatchetHeader};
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

async fn get_audit(state: &Arc<AppState>, token: Option<&str>, query: &str) -> (StatusCode, Value) {
    call(
        state,
        request("GET", format!("/v1/audit{query}"), token, None),
    )
    .await
}

fn find_entry<'a>(entries: &'a Value, action: &str) -> &'a Value {
    entries["entries"]
        .as_array()
        .expect("entries array")
        .iter()
        .find(|entry| entry["action"] == action)
        .unwrap_or_else(|| panic!("missing audit action {action}: {entries}"))
}

fn signed_transfer_body(
    state: &Arc<AppState>,
    signer: &Party,
    to: SynaId,
    nonce: [u8; 32],
) -> Value {
    let server_id = state.server_id();
    let timestamp = now_ms();
    let from = signer.id();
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

async fn transfer_owner(state: &Arc<AppState>, token: &str, body: &Value) -> (StatusCode, Value) {
    call(
        state,
        request("POST", "/v1/owner/transfer", Some(token), Some(body)),
    )
    .await
}

fn deletion_body(state: &Arc<AppState>, party: &Party, nonce: [u8; 32]) -> Value {
    let server_id = state.server_id();
    let syna_id = party.id();
    let timestamp = now_ms();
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
    let body = deletion_body(state, party, nonce);
    let (status, response) = call(
        state,
        request("DELETE", "/v1/identity", Some(token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "delete failed: {response}");
}

fn insert_bulk_audit_rows(database_path: &str, actor: &str, count: u32) {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .busy_timeout(Duration::from_secs(5))
        .expect("busy timeout");
    let transaction = connection.unchecked_transaction().expect("transaction");
    for index in 0..count {
        transaction
            .execute(
                "INSERT INTO audit_log (actor, action, target, created_at, metadata)
                 VALUES (?1, 'test.bulk', ?2, ?3, NULL)",
                rusqlite::params![actor, format!("bulk-{index}"), i64::from(index)],
            )
            .expect("bulk audit insert");
    }
    transaction.commit().expect("commit bulk audit rows");
}

type AuditRow = (i64, String, String, Option<String>, i64, Option<String>);

fn audit_rows(database_path: &str) -> Vec<AuditRow> {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .busy_timeout(Duration::from_secs(5))
        .expect("busy timeout");
    let mut statement = connection
        .prepare(
            "SELECT id, actor, action, target, created_at, metadata
             FROM audit_log ORDER BY id",
        )
        .expect("audit query");
    statement
        .query_map([], |row| {
            Ok((
                row.get(0)?,
                row.get(1)?,
                row.get(2)?,
                row.get(3)?,
                row.get(4)?,
                row.get(5)?,
            ))
        })
        .expect("audit rows")
        .collect::<Result<Vec<_>, _>>()
        .expect("read audit rows")
}

#[tokio::test]
async fn owner_actions_are_audited_with_actor_and_target() {
    let server = test_server().await;
    let (member, _member_token) = join_member(&server, 0x22).await;

    let invite = create_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id").to_owned();
    let (status, _) = call(
        &server.state,
        request(
            "DELETE",
            format!("/v1/invites/{invite_id}"),
            Some(&server.owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, response) = call(
        &server.state,
        request(
            "POST",
            "/v1/bans",
            Some(&server.owner_token),
            Some(&json!({ "syna_id": member.id_hex(), "reason": "audit test ban" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");
    let (status, response) = call(
        &server.state,
        request(
            "DELETE",
            format!("/v1/bans/{}", member.id_hex()),
            Some(&server.owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "unban failed: {response}");

    let (status, response) = call(
        &server.state,
        request(
            "PUT",
            "/v1/server/profile",
            Some(&server.owner_token),
            Some(&json!({ "name": "Renamed" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "profile update failed: {response}");

    let (status, body) = get_audit(&server.state, Some(&server.owner_token), "?limit=200").await;
    assert_eq!(status, StatusCode::OK, "audit read failed: {body}");
    let entries = body["entries"].as_array().expect("entries array");
    assert!(!entries.is_empty());

    let invite_entry = find_entry(&body, "invite.create");
    assert_eq!(invite_entry["actor"], server.owner.id_hex());
    assert_eq!(invite_entry["target"], invite_id);

    let revoke_entry = find_entry(&body, "invite.revoke");
    assert_eq!(revoke_entry["actor"], server.owner.id_hex());
    assert_eq!(revoke_entry["target"], invite_id);

    let ban_entry = find_entry(&body, "ban.create");
    assert_eq!(ban_entry["actor"], server.owner.id_hex());
    assert_eq!(ban_entry["target"], member.id_hex());

    let unban_entry = find_entry(&body, "ban.remove");
    assert_eq!(unban_entry["actor"], server.owner.id_hex());
    assert_eq!(unban_entry["target"], member.id_hex());

    let profile_entry = find_entry(&body, "server.profile.update");
    assert_eq!(profile_entry["actor"], server.owner.id_hex());
    assert!(profile_entry["target"].is_null());
    assert_eq!(profile_entry["metadata"]["profile_version"], 2);

    // Newest first: the profile update is the most recent owner action.
    assert_eq!(entries[0]["action"], "server.profile.update");
}

#[tokio::test]
async fn non_owner_cannot_read_the_audit_log() {
    let server = test_server().await;
    let (_member, member_token) = join_member(&server, 0x22).await;

    let (status, body) = get_audit(&server.state, None, "").await;
    assert_eq!(status, StatusCode::UNAUTHORIZED, "body: {body}");

    let (status, body) = get_audit(&server.state, Some(&member_token), "").await;
    assert_eq!(status, StatusCode::FORBIDDEN, "body: {body}");
}

#[tokio::test]
async fn audit_rows_contain_no_secret_material() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;
    let invite = create_invite(&server.state, &server.owner_token).await;
    let code = invite["code"].as_str().expect("invite code").to_owned();
    let endpoint = "https://push.example.com/up/audit-capability-7f31";
    let (status, response) = call(
        &server.state,
        request(
            "PUT",
            "/v1/push",
            Some(&member_token),
            Some(&json!({ "endpoint": endpoint })),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "push register failed: {response}"
    );
    let message_text = "audit ciphertext marker 7f31";
    let envelope = Envelope {
        header: Header {
            version: 1,
            kind: EnvelopeType::Typing,
            suite: 1,
            sender: server.owner.id(),
            sender_device: 0,
            recipient: member.id(),
            recipient_device: 0,
            message_id: MessageId::from_bytes([9_u8; 16]),
            timestamp: now_ms(),
            group_id: None,
            group_epoch: None,
            membership_hash: None,
            session_id: Some([8_u8; 16]),
            ratchet: Some(RatchetHeader {
                dh_public: [7_u8; 32],
                previous_chain_length: 0,
                message_number: 0,
            }),
            handshake: None,
        },
        ciphertext: message_text.as_bytes().to_vec(),
        signature: None,
    };
    let (status, response) = call(
        &server.state,
        request(
            "POST",
            "/v1/envelopes",
            Some(&server.owner_token),
            Some(&json!({
                "envelope_id": "00112233445566778899aabbccddeeff",
                "mailbox_id": member.id_hex(),
                "envelope": encode_b64(&envelope.to_bytes().expect("envelope bytes")),
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "envelope send failed: {response}");
    let reason = "private moderation reason 7f31";
    let (status, response) = call(
        &server.state,
        request(
            "POST",
            "/v1/bans",
            Some(&server.owner_token),
            Some(&json!({ "syna_id": member.id_hex(), "reason": reason })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");
    let (status, response) = call(
        &server.state,
        request(
            "PUT",
            "/v1/server/profile",
            Some(&server.owner_token),
            Some(&json!({ "name": "PrivName" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "profile update failed: {response}");

    let connection = Connection::open(&server.database_path).expect("open test database");
    let columns: Vec<String> = connection
        .prepare("PRAGMA table_info(audit_log)")
        .expect("table info")
        .query_map([], |row| row.get::<_, String>(1))
        .expect("columns")
        .collect::<Result<_, _>>()
        .expect("read columns");
    assert_eq!(
        columns.iter().map(String::as_str).collect::<Vec<_>>(),
        [
            "id",
            "actor",
            "action",
            "target",
            "created_at",
            "metadata",
            // Integrity columns: a hash of the previous entry and this entry.
            "prev_hash",
            "entry_hash",
        ]
    );

    let rows = audit_rows(&server.database_path);
    let serialized = rows
        .iter()
        .map(|(id, actor, action, target, created_at, metadata)| {
            format!(
                "{id}|{actor}|{action}|{}|{created_at}|{}",
                target.as_deref().unwrap_or(""),
                metadata.as_deref().unwrap_or("")
            )
        })
        .collect::<Vec<_>>()
        .join("\n");
    assert!(!serialized.contains(&code), "raw invite code leaked");
    assert!(!serialized.contains(endpoint), "push endpoint leaked");
    assert!(!serialized.contains(message_text), "message text leaked");
    assert!(
        !serialized.contains(&encode_b64(message_text.as_bytes())),
        "message ciphertext leaked"
    );
    assert!(!serialized.contains(reason), "ban reason leaked");
    assert!(
        !serialized.contains(&server.owner_token),
        "bearer token leaked"
    );
    assert!(!serialized.contains("PrivName"), "server name leaked");
    assert!(!serialized.contains("E2EE"), "no ciphertext field expected");
}

#[tokio::test]
async fn limit_is_clamped_and_entries_are_newest_first() {
    let server = test_server().await;
    insert_bulk_audit_rows(&server.database_path, &server.owner.id_hex(), 250);

    let (status, body) = get_audit(&server.state, Some(&server.owner_token), "?limit=2").await;
    assert_eq!(status, StatusCode::OK, "body: {body}");
    let entries = body["entries"].as_array().expect("entries array");
    assert_eq!(entries.len(), 2);
    assert_eq!(entries[0]["target"], "bulk-249");
    assert_eq!(entries[1]["target"], "bulk-248");

    let (status, body) = get_audit(&server.state, Some(&server.owner_token), "?limit=0").await;
    assert_eq!(status, StatusCode::OK, "body: {body}");
    let entries = body["entries"].as_array().expect("entries array");
    assert_eq!(entries.len(), 1, "limit 0 clamps up to 1");
    assert_eq!(entries[0]["target"], "bulk-249");

    let (status, body) = get_audit(&server.state, Some(&server.owner_token), "?limit=9999").await;
    assert_eq!(status, StatusCode::OK, "body: {body}");
    let entries = body["entries"].as_array().expect("entries array");
    assert_eq!(entries.len(), 200, "limit clamps down to 200");
    assert_eq!(entries[0]["target"], "bulk-249");
    assert_eq!(entries[199]["target"], "bulk-50");

    let (status, body) = get_audit(&server.state, Some(&server.owner_token), "").await;
    assert_eq!(status, StatusCode::OK, "body: {body}");
    assert_eq!(
        body["entries"].as_array().expect("entries array").len(),
        50,
        "default page size is 50"
    );
}

#[tokio::test]
async fn owner_transfer_is_audited_and_old_owner_is_forbidden() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;
    let nonce = crypto::random_bytes::<32>().expect("random nonce");
    let body = signed_transfer_body(&server.state, &server.owner, member.id(), nonce);
    let (status, response) = transfer_owner(&server.state, &server.owner_token, &body).await;
    assert_eq!(status, StatusCode::OK, "transfer failed: {response}");

    let (status, body) = get_audit(&server.state, Some(&member_token), "?limit=10").await;
    assert_eq!(status, StatusCode::OK, "new owner audit failed: {body}");
    let entry = find_entry(&body, "owner.transfer");
    assert_eq!(entry["actor"], server.owner.id_hex());
    assert_eq!(entry["target"], member.id_hex());

    let (status, body) = get_audit(&server.state, Some(&server.owner_token), "").await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "former owner must lose audit access: {body}"
    );
}

#[tokio::test]
async fn identity_deletion_is_audited() {
    let server = test_server().await;
    let (member, member_token) = join_member(&server, 0x22).await;
    delete_identity(&server.state, &member_token, &member).await;

    let (status, body) = get_audit(&server.state, Some(&server.owner_token), "?limit=200").await;
    assert_eq!(status, StatusCode::OK, "audit read failed: {body}");
    let entry = find_entry(&body, "identity.delete");
    assert_eq!(entry["actor"], member.id_hex());
    assert_eq!(entry["target"], member.id_hex());
}
