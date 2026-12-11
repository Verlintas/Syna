//! Account reset integration tests.
//!
//! `DELETE /v1/identity` removes one member's server-side identity and owned
//! data after verifying a signed deletion transcript, while refusing the
//! server owner and active group members. These tests drive the Axum router
//! in-process and inspect the SQLite rows directly.

use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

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
use syna_core::group::{GroupId, GroupMember, GroupMembership, GroupRole};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_server::api::{AppState, app};
use tempfile::TempDir;
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const OWNER_CLIENT_NONCE: [u8; 32] = [0x11; 32];
const MEMBER_CLIENT_NONCE: [u8; 32] = [0x22; 32];

const PNG: &[u8] = &[
    0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00,
];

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
}

struct TestServer {
    _db_dir: TempDir,
    db_path: PathBuf,
    blobs: TempDir,
    avatars: TempDir,
    state: Arc<AppState>,
    owner: Party,
    member: Party,
    owner_token: String,
    member_token: String,
}

async fn test_server() -> TestServer {
    let db_dir = tempfile::tempdir().expect("temporary database directory");
    let db_path = db_dir.path().join("syna.db");
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(
            db_path.to_str().expect("UTF-8 database path"),
            None,
            blobs.path(),
            avatars.path(),
        )
        .expect("in-memory server"),
    );
    let server_id = state.server_id();
    let owner = Party::new("Owner", server_id);
    let member = Party::new("Member", server_id);

    admit(&state, "/v1/setup", &owner, state.setup_code()).await;

    let owner_nonce = challenge(&state).await;
    let member_nonce = challenge(&state).await;
    let owner_token = authenticate(&state, &owner, owner_nonce, OWNER_CLIENT_NONCE).await;
    let invite = create_invite(&state, &owner_token).await;
    admit(
        &state,
        "/v1/invites/redeem",
        &member,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    let member_token = authenticate(&state, &member, member_nonce, MEMBER_CLIENT_NONCE).await;

    TestServer {
        _db_dir: db_dir,
        db_path,
        blobs,
        avatars,
        state,
        owner,
        member,
        owner_token,
        member_token,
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

fn row_count(db_path: &Path, sql: &str, id: &str) -> i64 {
    let connection = Connection::open(db_path).expect("open test database");
    connection
        .query_row(sql, [id], |row| row.get(0))
        .expect("count query")
}

fn tombstone_signing_public(db_path: &Path, id: &str) -> Option<Vec<u8>> {
    let connection = Connection::open(db_path).expect("open test database");
    connection
        .query_row(
            "SELECT signing_public FROM deleted_identities WHERE syna_id = ?1",
            [id],
            |row| row.get(0),
        )
        .ok()
}

async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let (status, bytes) = call(state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK);
    decode_hex(json_body(&bytes)["nonce"].as_str().expect("nonce"))
}

async fn attempt_admission(
    state: &Arc<AppState>,
    path: &str,
    party: &Party,
    code: &str,
) -> (StatusCode, Value) {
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
    (status, json_body(&bytes))
}

async fn admit(state: &Arc<AppState>, path: &str, party: &Party, code: &str) {
    let (status, body) = attempt_admission(state, path, party, code).await;
    assert_eq!(status, StatusCode::OK, "{path}: {body}");
}

async fn create_invite(state: &Arc<AppState>, token: &str) -> Value {
    let (status, bytes) = call(state, request("POST", "/v1/invites", Some(token), None)).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "invite create failed: {}",
        String::from_utf8_lossy(&bytes)
    );
    json_body(&bytes)
}

async fn authenticate(
    state: &Arc<AppState>,
    party: &Party,
    server_nonce: [u8; 32],
    client_nonce: [u8; 32],
) -> String {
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
    let (status, bytes) = call(state, request("POST", "/v1/auth", None, Some(&body))).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "auth: {}",
        String::from_utf8_lossy(&bytes)
    );
    json_body(&bytes)["token"]
        .as_str()
        .expect("token")
        .to_owned()
}

fn envelope(sender: SynaId, recipient: SynaId) -> Envelope {
    Envelope {
        header: Header {
            version: 1,
            kind: EnvelopeType::Ratchet,
            suite: 1,
            sender,
            sender_device: 0,
            recipient,
            recipient_device: 0,
            message_id: MessageId::from_bytes([4_u8; 16]),
            timestamp: now_ms(),
            group_id: None,
            group_epoch: None,
            membership_hash: None,
            session_id: Some([5_u8; 16]),
            ratchet: Some(RatchetHeader {
                dh_public: [6_u8; 32],
                previous_chain_length: 0,
                message_number: 0,
            }),
            handshake: None,
        },
        ciphertext: b"ciphertext".to_vec(),
        signature: None,
    }
}

async fn send_envelope(
    state: &Arc<AppState>,
    token: &str,
    mailbox_id: SynaId,
    envelope_id: &str,
    envelope: &Envelope,
) {
    let body = json!({
        "envelope_id": envelope_id,
        "mailbox_id": mailbox_id.to_hex(),
        "envelope": encode_b64(&envelope.to_bytes().expect("envelope bytes")),
    });
    let (status, bytes) = call(
        state,
        request("POST", "/v1/envelopes", Some(token), Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "send failed: {}",
        String::from_utf8_lossy(&bytes)
    );
}

async fn create_group(
    state: &Arc<AppState>,
    owner: &Party,
    member: &Party,
    name: &str,
    owner_token: &str,
) -> GroupId {
    let now = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        name,
        0,
        vec![
            GroupMember::new(owner.id(), GroupRole::Owner, now),
            GroupMember::new(member.id(), GroupRole::Member, now),
        ],
        now,
        now,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("signed group state bytes")),
    });
    let (status, bytes) = call(
        state,
        request("POST", "/v1/groups", Some(owner_token), Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "group create failed: {}",
        String::from_utf8_lossy(&bytes)
    );
    group_id
}

async fn upload_avatar(state: &Arc<AppState>, token: &str) -> String {
    let request = Request::builder()
        .method("POST")
        .uri("/v1/avatars")
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .header(header::CONTENT_TYPE, "image/png")
        .body(Body::from(PNG.to_vec()))
        .expect("avatar request");
    let (status, bytes) = call(state, request).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "avatar upload failed: {}",
        String::from_utf8_lossy(&bytes)
    );
    json_body(&bytes)["avatar_id"]
        .as_str()
        .expect("avatar id")
        .to_owned()
}

async fn reserve_and_upload_blob(state: &Arc<AppState>, token: &str, ciphertext: &[u8]) -> String {
    let body = json!({ "ciphertext_size": ciphertext.len() });
    let (status, bytes) = call(
        state,
        request("POST", "/v1/blobs/reserve", Some(token), Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "blob reserve failed: {}",
        String::from_utf8_lossy(&bytes)
    );
    let reserved = json_body(&bytes);
    let blob_id = reserved["blob_id"].as_str().expect("blob_id").to_owned();
    let upload_token = reserved["upload_token"]
        .as_str()
        .expect("upload token")
        .to_owned();
    let request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
        .header(header::CONTENT_TYPE, "application/octet-stream")
        .body(Body::from(ciphertext.to_vec()))
        .expect("blob upload request");
    let (status, bytes) = call(state, request).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "blob upload failed: {}",
        String::from_utf8_lossy(&bytes)
    );
    blob_id
}

async fn grant_blob(state: &Arc<AppState>, token: &str, blob_id: &str, recipient: SynaId) {
    let body = json!({ "recipients": [recipient.to_hex()] });
    let (status, bytes) = call(
        state,
        request(
            "POST",
            format!("/v1/blobs/{blob_id}/grants"),
            Some(token),
            Some(&body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "blob grant failed: {}",
        String::from_utf8_lossy(&bytes)
    );
}

fn signed_deletion_body(
    state: &Arc<AppState>,
    party: &Party,
    nonce: [u8; 32],
    timestamp: u64,
    action: &str,
) -> Value {
    let server_id = state.server_id();
    let syna_id = party.id();
    let transcript = DeletionTranscript {
        server_id: &server_id,
        syna_id: &syna_id,
        nonce: &nonce,
        timestamp,
        action,
    };
    let signature = transcript
        .sign(&party.identity)
        .expect("sign deletion transcript");
    json!({
        "nonce": encode_hex(&nonce),
        "timestamp": timestamp,
        "signature": encode_hex(&signature),
        "action": action,
    })
}

async fn fresh_deletion_body(state: &Arc<AppState>, party: &Party) -> Value {
    let nonce = challenge(state).await;
    signed_deletion_body(state, party, nonce, now_ms(), "delete")
}

async fn fresh_retry_body(state: &Arc<AppState>, party: &Party) -> Value {
    let mut body = fresh_deletion_body(state, party).await;
    body["syna_id"] = json!(party.id().to_hex());
    body
}

async fn body_without_signature(state: &Arc<AppState>) -> Value {
    let nonce = challenge(state).await;
    json!({
        "nonce": encode_hex(&nonce),
        "timestamp": now_ms(),
        "action": "delete",
    })
}

async fn delete_identity(
    state: &Arc<AppState>,
    token: &str,
    body: &Value,
) -> (StatusCode, Vec<u8>) {
    call(
        state,
        request("DELETE", "/v1/identity", Some(token), Some(body)),
    )
    .await
}

async fn assert_identity_usable(server: &TestServer, party: &Party, token: &str) {
    let uri = format!("/v1/mailboxes/{}/envelopes", party.id().to_hex());
    let (status, bytes) = call(&server.state, request("GET", &uri, Some(token), None)).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "identity must remain usable: {}",
        String::from_utf8_lossy(&bytes)
    );
}

#[tokio::test]
async fn member_without_groups_deletes_identity() {
    let server = test_server().await;
    let member_id = server.member.id().to_hex();
    send_envelope(
        &server.state,
        &server.owner_token,
        server.member.id(),
        "00000000000000000000000000000001",
        &envelope(server.owner.id(), server.member.id()),
    )
    .await;
    let bundle_uri = format!("/v1/keys/{member_id}");
    let (status, _) = call(
        &server.state,
        request("GET", &bundle_uri, Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "member bundle must be servable");
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM opk_state WHERE syna_id = ?1",
            &member_id
        ),
        1,
        "bundle fetch must create opk_state"
    );

    let deletion_body = fresh_deletion_body(&server.state, &server.member).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &deletion_body).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "delete failed: {}",
        String::from_utf8_lossy(&body)
    );
    assert!(body.is_empty(), "204 response must have an empty body");

    let uri = format!("/v1/mailboxes/{member_id}/envelopes");
    let (status, body) = call(
        &server.state,
        request("GET", &uri, Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert_eq!(json_body(&body)["code"], "unauthenticated");

    let uri = format!("/v1/keys/{member_id}");
    let (status, body) = call(
        &server.state,
        request("GET", &uri, Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND, "{body:?}");
    assert_eq!(json_body(&body)["code"], "not_found");

    for sql in [
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
        "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
        "SELECT COUNT(*) FROM envelopes WHERE mailbox_id = ?1",
        "SELECT COUNT(*) FROM tokens WHERE syna_id = ?1",
        "SELECT COUNT(*) FROM opk_state WHERE syna_id = ?1",
    ] {
        assert_eq!(row_count(&server.db_path, sql, &member_id), 0, "{sql}");
    }
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            &server.owner.id().to_hex()
        ),
        1,
        "the owner identity must remain"
    );
}

#[tokio::test]
async fn deleted_identity_cannot_reregister_with_cached_bundle() {
    let server = test_server().await;
    let member_id = server.member.id().to_hex();
    let signing_public = server.member.identity.signing_public();

    let deletion_body = fresh_deletion_body(&server.state, &server.member).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &deletion_body).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "delete failed: {}",
        String::from_utf8_lossy(&body)
    );
    assert_eq!(
        tombstone_signing_public(&server.db_path, &member_id),
        Some(signing_public.to_vec()),
        "the tombstone must retain the deleted signing key"
    );

    // The old signed bundle is cached client-side and still verifies. Owner
    // setup must refuse to resurrect the tombstoned Syna ID.
    let (status, response) = attempt_admission(
        &server.state,
        "/v1/setup",
        &server.member,
        server.state.setup_code(),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "tombstoned setup was accepted: {response}"
    );
    assert_eq!(response["code"], "identity_deleted");

    // A freshly created, otherwise-valid invite must not re-admit the old ID.
    let invite = create_invite(&server.state, &server.owner_token).await;
    let invite_id = invite["invite_id"].as_str().expect("invite_id");
    let (status, response) = attempt_admission(
        &server.state,
        "/v1/invites/redeem",
        &server.member,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "tombstoned redemption was accepted: {response}"
    );
    assert_eq!(response["code"], "identity_deleted");

    for sql in [
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
        "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
    ] {
        assert_eq!(row_count(&server.db_path, sql, &member_id), 0, "{sql}");
    }
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM deleted_identities WHERE syna_id = ?1",
            &member_id
        ),
        1,
        "the tombstone must not be deleted by a rejected registration"
    );
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            &server.owner.id().to_hex()
        ),
        1,
        "the owner identity must remain"
    );

    let connection = Connection::open(&server.db_path).expect("open test database");
    let uses: i64 = connection
        .query_row(
            "SELECT uses FROM invites WHERE invite_id = ?1",
            [invite_id],
            |row| row.get(0),
        )
        .expect("invite row");
    assert_eq!(uses, 0, "a rejected redemption must not consume the invite");
}

#[tokio::test]
async fn delete_then_retry_without_bearer_returns_204() {
    let server = test_server().await;
    let member_id = server.member.id().to_hex();

    let deletion_body = fresh_deletion_body(&server.state, &server.member).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &deletion_body).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "delete failed: {}",
        String::from_utf8_lossy(&body)
    );
    let tombstone_key = tombstone_signing_public(&server.db_path, &member_id);
    assert_eq!(
        tombstone_key,
        Some(server.member.identity.signing_public().to_vec())
    );

    // The original bearer token is now revoked. A fresh signed transcript that
    // names the deleted ID must complete the idempotent retry.
    let retry_body = fresh_retry_body(&server.state, &server.member).await;
    let (status, body) = call(
        &server.state,
        request("DELETE", "/v1/identity", None, Some(&retry_body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "retry failed: {}",
        String::from_utf8_lossy(&body)
    );
    assert!(body.is_empty(), "204 response must have an empty body");

    assert_eq!(
        tombstone_signing_public(&server.db_path, &member_id),
        tombstone_key,
        "retry must not change the tombstone"
    );
    for sql in [
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
        "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
    ] {
        assert_eq!(row_count(&server.db_path, sql, &member_id), 0, "{sql}");
    }
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM deleted_identities WHERE syna_id = ?1",
            &member_id
        ),
        1
    );
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            &server.owner.id().to_hex()
        ),
        1,
        "the owner identity must remain"
    );
}

#[tokio::test]
async fn retry_for_unknown_identity_returns_401() {
    let server = test_server().await;
    let unknown = Party::new("Unknown", server.state.server_id());
    let unknown_id = unknown.id().to_hex();
    let body = fresh_retry_body(&server.state, &unknown).await;

    let (status, response) = call(
        &server.state,
        request("DELETE", "/v1/identity", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let error = json_body(&response);
    assert_eq!(
        error["code"], "unauthenticated",
        "unknown IDs must return the original missing-token error: {error}"
    );
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM deleted_identities WHERE syna_id = ?1",
            &unknown_id
        ),
        0,
        "an unknown ID must not gain a tombstone from a retry"
    );
}

#[tokio::test]
async fn retry_with_tampered_signature_returns_401() {
    let server = test_server().await;
    let member_id = server.member.id().to_hex();

    let deletion_body = fresh_deletion_body(&server.state, &server.member).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &deletion_body).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "delete failed: {}",
        String::from_utf8_lossy(&body)
    );
    let tombstone_key = tombstone_signing_public(&server.db_path, &member_id);
    assert!(tombstone_key.is_some());

    let retry_body = fresh_retry_body(&server.state, &server.member).await;
    let mut signature = decode_hex::<64>(
        retry_body["signature"]
            .as_str()
            .expect("signature in retry body"),
    );
    signature[0] ^= 0x01;
    let mut tampered = retry_body;
    tampered["signature"] = json!(encode_hex(&signature));

    let (status, response) = call(
        &server.state,
        request(
            "DELETE",
            "/v1/identity",
            Some("invalid-or-revoked-token"),
            Some(&tampered),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let error = json_body(&response);
    assert_eq!(
        error["code"], "unauthenticated",
        "a bad retry signature must return the original auth error: {error}"
    );
    assert_eq!(
        tombstone_signing_public(&server.db_path, &member_id),
        tombstone_key
    );
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            &member_id
        ),
        0
    );
}

#[tokio::test]
async fn retry_with_replayed_nonce_returns_401() {
    let server = test_server().await;
    let member_id = server.member.id().to_hex();

    let deletion_body = fresh_deletion_body(&server.state, &server.member).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &deletion_body).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "delete failed: {}",
        String::from_utf8_lossy(&body)
    );
    let retry_body = fresh_retry_body(&server.state, &server.member).await;

    let (status, body) = call(
        &server.state,
        request("DELETE", "/v1/identity", None, Some(&retry_body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "first retry failed: {}",
        String::from_utf8_lossy(&body)
    );

    let (status, response) = call(
        &server.state,
        request("DELETE", "/v1/identity", None, Some(&retry_body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::UNAUTHORIZED,
        "replayed retry nonce was accepted: {}",
        String::from_utf8_lossy(&response)
    );
    assert_eq!(json_body(&response)["code"], "invalid_nonce");
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM deleted_identities WHERE syna_id = ?1",
            &member_id
        ),
        1
    );
}

#[tokio::test]
async fn owner_cannot_delete_identity() {
    let server = test_server().await;
    let owner_id = server.owner.id().to_hex();

    let unsigned = body_without_signature(&server.state).await;
    let (status, body) = delete_identity(&server.state, &server.owner_token, &unsigned).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert_eq!(json_body(&body)["code"], "invalid_deletion_signature");

    let deletion_body = fresh_deletion_body(&server.state, &server.owner).await;
    let (status, body) = delete_identity(&server.state, &server.owner_token, &deletion_body).await;
    assert_eq!(status, StatusCode::CONFLICT);
    let error = json_body(&body);
    assert_eq!(error["code"], "owner_transfer_required");
    assert_eq!(
        error["message"],
        "Transfer server ownership before deleting your identity."
    );

    let uri = format!("/v1/keys/{owner_id}");
    let (status, _) = call(
        &server.state,
        request("GET", &uri, Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "owner identity must still work");
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            &owner_id
        ),
        1
    );
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
            &owner_id
        ),
        1
    );
}

#[tokio::test]
async fn group_member_cannot_delete_identity() {
    let server = test_server().await;
    let member_id = server.member.id().to_hex();
    create_group(
        &server.state,
        &server.owner,
        &server.member,
        "Core Team",
        &server.owner_token,
    )
    .await;
    create_group(
        &server.state,
        &server.owner,
        &server.member,
        "Travel",
        &server.owner_token,
    )
    .await;

    let unsigned = body_without_signature(&server.state).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &unsigned).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let error = json_body(&body);
    assert_eq!(error["code"], "invalid_deletion_signature");
    let message = error["message"].as_str().expect("message");
    assert!(!message.contains("Core Team"), "{message}");
    assert!(!message.contains("Travel"), "{message}");

    let deletion_body = fresh_deletion_body(&server.state, &server.member).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &deletion_body).await;
    assert_eq!(status, StatusCode::CONFLICT);
    let error = json_body(&body);
    assert_eq!(error["code"], "groups_pending");
    let message = error["message"].as_str().expect("message");
    assert!(message.contains("Core Team"), "{message}");
    assert!(message.contains("Travel"), "{message}");

    let uri = format!("/v1/mailboxes/{member_id}/envelopes");
    let (status, _) = call(
        &server.state,
        request("GET", &uri, Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "member identity must still work");
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            &member_id
        ),
        1
    );
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
            &member_id
        ),
        1
    );
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM group_members WHERE syna_id = ?1",
            &member_id
        ),
        2
    );
}

#[tokio::test]
async fn delete_removes_avatar_and_blob_files() {
    let server = test_server().await;
    let member_id = server.member.id().to_hex();
    let avatar_id = upload_avatar(&server.state, &server.member_token).await;
    let blob_id = reserve_and_upload_blob(
        &server.state,
        &server.member_token,
        b"member-owned ciphertext",
    )
    .await;

    let avatar_path = server.avatars.path().join(&avatar_id);
    let blob_path = server.blobs.path().join(&blob_id);
    assert!(avatar_path.is_file(), "avatar file must be stored");
    assert!(blob_path.is_file(), "blob file must be stored");

    let deletion_body = fresh_deletion_body(&server.state, &server.member).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &deletion_body).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "delete failed: {}",
        String::from_utf8_lossy(&body)
    );

    assert!(!avatar_path.exists(), "avatar file must be removed");
    assert!(!blob_path.exists(), "blob file must be removed");
    for sql in [
        "SELECT COUNT(*) FROM avatars WHERE owner = ?1",
        "SELECT COUNT(*) FROM blobs WHERE owner = ?1",
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
        "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
    ] {
        assert_eq!(row_count(&server.db_path, sql, &member_id), 0, "{sql}");
    }
}

#[tokio::test]
async fn grants_to_other_blobs_are_removed() {
    let server = test_server().await;
    let ciphertext = b"owner-owned ciphertext";
    let blob_id = reserve_and_upload_blob(&server.state, &server.owner_token, ciphertext).await;
    grant_blob(
        &server.state,
        &server.owner_token,
        &blob_id,
        server.member.id(),
    )
    .await;

    let blob_path = server.blobs.path().join(&blob_id);
    assert!(blob_path.is_file(), "owner blob file must be stored");
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM blob_grants WHERE syna_id = ?1",
            &server.member.id().to_hex()
        ),
        1
    );

    let deletion_body = fresh_deletion_body(&server.state, &server.member).await;
    let (status, body) = delete_identity(&server.state, &server.member_token, &deletion_body).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "delete failed: {}",
        String::from_utf8_lossy(&body)
    );

    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM blob_grants WHERE syna_id = ?1",
            &server.member.id().to_hex()
        ),
        0,
        "the deleted identity's grant must be removed"
    );
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM blobs WHERE id = ?1",
            &blob_id
        ),
        1,
        "another owner's blob must remain"
    );
    assert!(blob_path.is_file(), "another owner's blob file must remain");

    let uri = format!("/v1/blobs/{blob_id}");
    let (status, _) = call(
        &server.state,
        request("GET", &uri, Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "owner can still download the blob");
}

#[tokio::test]
async fn missing_signature_rejected() {
    let server = test_server().await;
    let nonce = challenge(&server.state).await;
    let unsigned = json!({
        "nonce": encode_hex(&nonce),
        "timestamp": now_ms(),
        "action": "delete",
    });

    let (status, body) = delete_identity(&server.state, &server.member_token, &unsigned).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert_eq!(json_body(&body)["code"], "invalid_deletion_signature");
    assert_identity_usable(&server, &server.member, &server.member_token).await;

    // A rejected unsigned request must not burn the nonce.
    let signed = signed_deletion_body(&server.state, &server.member, nonce, now_ms(), "delete");
    let (status, body) = delete_identity(&server.state, &server.member_token, &signed).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "signed retry failed: {}",
        String::from_utf8_lossy(&body)
    );
}

#[tokio::test]
async fn tampered_signature_rejected() {
    let server = test_server().await;
    let body = fresh_deletion_body(&server.state, &server.member).await;
    let mut signature = decode_hex::<64>(
        body["signature"]
            .as_str()
            .expect("signature in deletion body"),
    );
    signature[0] ^= 0x01;
    let mut tampered = body;
    tampered["signature"] = json!(encode_hex(&signature));

    let (status, body) = delete_identity(&server.state, &server.member_token, &tampered).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert_eq!(json_body(&body)["code"], "invalid_deletion_signature");
    assert_identity_usable(&server, &server.member, &server.member_token).await;
    assert_eq!(
        row_count(
            &server.db_path,
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            &server.member.id().to_hex()
        ),
        1
    );
}

#[tokio::test]
async fn replayed_nonce_rejected() {
    let server = test_server().await;
    let body = fresh_deletion_body(&server.state, &server.owner).await;

    let (status, response) = delete_identity(&server.state, &server.owner_token, &body).await;
    assert_eq!(status, StatusCode::CONFLICT);
    assert_eq!(json_body(&response)["code"], "owner_transfer_required");

    let (status, response) = delete_identity(&server.state, &server.owner_token, &body).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert_eq!(json_body(&response)["code"], "invalid_nonce");
    assert_identity_usable(&server, &server.owner, &server.owner_token).await;
}

#[tokio::test]
async fn stale_timestamp_rejected() {
    let server = test_server().await;
    let nonce = challenge(&server.state).await;
    let stale_timestamp = now_ms().saturating_sub(6 * 60 * 1_000);
    let body = signed_deletion_body(
        &server.state,
        &server.member,
        nonce,
        stale_timestamp,
        "delete",
    );

    let (status, response) = delete_identity(&server.state, &server.member_token, &body).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert_eq!(json_body(&response)["code"], "stale_deletion");
    assert_identity_usable(&server, &server.member, &server.member_token).await;
}
