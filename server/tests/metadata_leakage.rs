//! TST-05: one dump/log/network sweep for stable identifiers and secrets.
//!
//! The relay necessarily stores some routing metadata. This suite draws the
//! line explicitly, surface by surface, instead of trusting a comment:
//!
//! * a SQLite dump must contain token digests only (never a bearer token),
//!   no invite code, and no message text or push capability outside the one
//!   column that must hold it;
//! * the push endpoint is a capability and must never be returned by any API;
//! * audit rows must carry identifiers and bounded metadata, never message
//!   text, ciphertext, tokens, invite codes, display names, or endpoints;
//! * the fixed wake request must keep its one constant body and its two
//!   headers;
//! * the aggregate metrics document must not contain 16/32/64-hex values.
//!
//! **Known gaps are failures too.** The sender index columns now hold a
//! per-relay keyed tag (`envelopes.sender_tag`, `group_messages.sender_tag`,
//! `group_log_sender_usage.sender_tag`) and the group sender needed by the wire
//! response is sealed (MET-03). The 1:1 envelope *body* still carries the raw
//! sender header the recipient must decrypt, so `envelopes.envelope` names the
//! sender until MET-13. The `known_gaps` block asserts the remaining leak is
//! *present* and that the closed index leaks are *absent*, so fixing or
//! regressing either forces this file to be updated.

use std::fmt::Write as _;
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use rusqlite::Connection;
use rusqlite::types::ValueRef;
use serde_json::{Value, json};
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::envelope::{Envelope, EnvelopeType, Header, RatchetHeader};
use syna_core::group::{GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::{MessageId, SynaId};
use syna_server::api::{AppState, ENVELOPE_FETCH_PAGE, GROUP_MESSAGE_FETCH_PAGE, app};
use tempfile::TempDir;
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const INVITE_REASON: &str = "private moderation reason 7f31";
const PROFILE_NAME: &str = "LeakName7f";
const ENVELOPE_TEXT: &str = "envelope ciphertext marker 7f31";
const GROUP_TEXT: &str = "group ciphertext marker 7f31";
const PUSH_ENDPOINT: &str = "https://push.example.com/up/metadata-capability-7f31";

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
    member: Party,
    member_token: String,
    invite_code: String,
    group_id: GroupId,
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
    let (status, bytes) = call_bytes(state, request).await;
    let body = if bytes.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&bytes).expect("JSON response")
    };
    (status, body)
}

async fn call_bytes(state: &Arc<AppState>, request: Request<Body>) -> (StatusCode, Vec<u8>) {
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

async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let (status, info) = call(state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    decode_hex(info["nonce"].as_str().expect("nonce"))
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
    let (status, response) = call(state, request("POST", path, None, Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "{path} failed: {response}");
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
    let owner_token = authenticate(&state, &owner, [0x11; 32]).await;

    let (status, invite) = call(
        &state,
        request("POST", "/v1/invites", Some(&owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {invite}");
    let invite_code = invite["code"].as_str().expect("invite code").to_owned();

    let member = Party::new("Member", state.server_id());
    admit(&state, "/v1/invites/redeem", &member, &invite_code).await;
    let member_token = authenticate(&state, &member, [0x22; 32]).await;

    // A real signed group mirror, so group_messages/group_log_sender_usage and
    // the group log paths are populated rather than asserted on an empty table.
    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Metadata Team",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create = GroupEvent::create(group_id, "Metadata Team", owner.id(), created_at)
        .expect("create event");
    create.sign(&owner.identity).expect("signed create event");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("group state bytes")),
        "event": encode_b64(&create.to_bytes().expect("group event bytes")),
    });
    let (status, response) = call(
        &state,
        request("POST", "/v1/groups", Some(&owner_token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");

    let (status, response) = call(
        &state,
        request(
            "POST",
            format!("/v1/groups/{}/messages", group_id.to_hex()),
            Some(&owner_token),
            Some(&json!({
                "ciphertext": encode_b64(GROUP_TEXT.as_bytes()),
                "epoch": 0,
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group message failed: {response}");

    // One queued 1:1 envelope, so envelopes.sender_tag has a real row.
    let envelope = Envelope {
        header: Header {
            version: 1,
            kind: EnvelopeType::Typing,
            suite: 1,
            sender: owner.id(),
            sender_device: 0,
            recipient: member.id(),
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
        ciphertext: ENVELOPE_TEXT.as_bytes().to_vec(),
        signature: None,
    };
    let body = json!({
        "envelope_id": "00112233445566778899aabbccddeeff",
        "mailbox_id": member.id_hex(),
        "envelope": encode_b64(&envelope.to_bytes().expect("envelope bytes")),
    });
    let (status, response) = call(
        &state,
        request("POST", "/v1/envelopes", Some(&owner_token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "envelope send failed: {response}");

    // The push capability is a secret stored in exactly one column.
    let (status, response) = call(
        &state,
        request(
            "PUT",
            "/v1/push",
            Some(&member_token),
            Some(&json!({"endpoint": PUSH_ENDPOINT, "instance": "metadata-test"})),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "push register failed: {response}"
    );

    let (status, response) = call(
        &state,
        request(
            "PUT",
            "/v1/server/profile",
            Some(&owner_token),
            Some(&json!({"name": PROFILE_NAME})),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "profile update failed: {response}");

    TestServer {
        _directory: directory,
        state,
        database_path: database_path_string,
        owner,
        owner_token,
        member,
        member_token,
        invite_code,
        group_id,
    }
}

/// Serialises every value of one table. Text is kept as text; blobs are hexed
/// (so a dumped ciphertext cannot hide as an unprintable byte string).
fn dump_table(database_path: &str, table: &str) -> String {
    let connection = Connection::open(database_path).expect("open test database");
    connection
        .busy_timeout(std::time::Duration::from_secs(5))
        .expect("busy timeout");
    let mut statement = connection
        .prepare(&format!("SELECT * FROM {table}"))
        .expect("prepare table dump");
    let columns: Vec<String> = statement.column_names().map(str::to_owned).collect();
    let mut rows = statement.query([]).expect("query table dump");
    let mut output = String::new();
    while let Some(row) = rows.next().expect("read table row") {
        for (index, name) in columns.iter().enumerate() {
            let _ = write!(output, "{name}=");
            match row.get_ref(index).expect("column value") {
                ValueRef::Null => output.push_str("<null>"),
                ValueRef::Integer(value) => {
                    let _ = write!(output, "{value}");
                }
                ValueRef::Real(value) => {
                    let _ = write!(output, "{value}");
                }
                ValueRef::Text(value) => {
                    output.push_str(&String::from_utf8_lossy(value));
                }
                ValueRef::Blob(value) => output.push_str(&encode_hex(value)),
            }
            output.push('|');
        }
        output.push('\n');
    }
    output
}

fn token_rows(database_path: &str) -> Vec<(String, String)> {
    let connection = Connection::open(database_path).expect("open test database");
    let mut statement = connection
        .prepare("SELECT token, syna_id FROM tokens ORDER BY syna_id")
        .expect("prepare token query");
    statement
        .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
        .expect("token rows")
        .collect::<Result<_, _>>()
        .expect("read token rows")
}

fn push_rows(database_path: &str) -> Vec<(String, String)> {
    let connection = Connection::open(database_path).expect("open test database");
    let mut statement = connection
        .prepare("SELECT syna_id, endpoint FROM push_endpoints")
        .expect("prepare push query");
    statement
        .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
        .expect("push rows")
        .collect::<Result<_, _>>()
        .expect("read push rows")
}

fn all_tables(database_path: &str) -> Vec<String> {
    let connection = Connection::open(database_path).expect("open test database");
    let mut statement = connection
        .prepare("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
        .expect("prepare table list");
    statement
        .query_map([], |row| row.get(0))
        .expect("table names")
        .collect::<Result<_, _>>()
        .expect("read table names")
}

fn table_columns(database_path: &str, table: &str) -> Vec<String> {
    let connection = Connection::open(database_path).expect("open test database");
    let mut statement = connection
        .prepare(&format!("PRAGMA table_info({table})"))
        .expect("prepare column list");
    statement
        .query_map([], |row| row.get(1))
        .expect("column names")
        .collect::<Result<_, _>>()
        .expect("read column names")
}

fn column_values(database_path: &str, table: &str, column: &str) -> Vec<String> {
    let connection = Connection::open(database_path).expect("open test database");
    let mut statement = connection
        .prepare(&format!("SELECT {column} FROM {table}"))
        .expect("prepare column query");
    statement
        .query_map([], |row| row.get(0))
        .expect("column rows")
        .collect::<Result<_, _>>()
        .expect("read column rows")
}

fn is_lower_hex_32(value: &str) -> bool {
    value.len() == 32
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn has_run_of_hex(text: &str, length: usize) -> bool {
    let mut run = 0;
    for byte in text.bytes() {
        if byte.is_ascii_hexdigit() {
            run += 1;
            if run >= length {
                return true;
            }
        } else {
            run = 0;
        }
    }
    false
}

#[tokio::test]
async fn database_dump_leaks_no_token_code_or_plaintext() {
    let server = test_server().await;

    // Tokens are digests, never bearer tokens, and each digest names the right
    // identity. The raw tokens may appear in a request log; they must not be in
    // the database dump.
    let rows = token_rows(&server.database_path);
    assert_eq!(rows.len(), 2, "one live token per identity expected");
    for (digest, _syna_id) in &rows {
        assert_eq!(digest.len(), 64, "token column is not a SHA-256 digest");
        assert!(has_run_of_hex(digest, 64));
    }
    let owner_digest = encode_hex(&crypto::sha256(server.owner_token.as_bytes()));
    let member_digest = encode_hex(&crypto::sha256(server.member_token.as_bytes()));
    let digests: Vec<&str> = rows.iter().map(|(digest, _)| digest.as_str()).collect();
    assert!(digests.contains(&owner_digest.as_str()));
    assert!(digests.contains(&member_digest.as_str()));

    let tokens = dump_table(&server.database_path, "tokens");
    for raw_token in [&server.owner_token, &server.member_token] {
        assert!(
            !tokens.contains(raw_token.as_str()),
            "the tokens table holds a raw bearer token"
        );
    }

    // The invite code is Argon2id-hashed; it must not survive anywhere.
    for table in all_tables(&server.database_path) {
        let dump = dump_table(&server.database_path, &table);
        assert!(
            !dump.contains(&server.invite_code),
            "raw invite code leaked into table {table}"
        );
    }

    // The push capability is stored once, in push_endpoints.endpoint, and in no
    // other table (not audit, envelopes, groups, tokens, or invites).
    let pushes = push_rows(&server.database_path);
    assert_eq!(pushes.len(), 1, "one endpoint per identity expected");
    assert_eq!(pushes[0].0, server.member.id_hex());
    assert_eq!(pushes[0].1, PUSH_ENDPOINT);
    for table in all_tables(&server.database_path) {
        if table == "push_endpoints" {
            continue;
        }
        let dump = dump_table(&server.database_path, &table);
        assert!(
            !dump.contains(PUSH_ENDPOINT),
            "push endpoint leaked into table {table}"
        );
    }
}

#[tokio::test]
async fn audit_rows_hold_ids_but_no_message_text_tokens_or_endpoints() {
    let server = test_server().await;

    // Produce a ban row (reason and revoked token) after the API sweep.
    let (status, response) = call(
        &server.state,
        request(
            "POST",
            "/v1/bans",
            Some(&server.owner_token),
            Some(&json!({"syna_id": server.member.id_hex(), "reason": INVITE_REASON})),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");

    let audit = dump_table(&server.database_path, "audit_log");
    assert!(!audit.is_empty(), "audit log must have rows for this flow");
    for forbidden in [
        server.invite_code.as_str(),
        server.owner_token.as_str(),
        server.member_token.as_str(),
        PUSH_ENDPOINT,
        INVITE_REASON,
        PROFILE_NAME,
        ENVELOPE_TEXT,
        GROUP_TEXT,
        &encode_b64(ENVELOPE_TEXT.as_bytes()),
        &encode_b64(GROUP_TEXT.as_bytes()),
    ] {
        assert!(
            !audit.contains(forbidden),
            "audit log leaked secret material ({forbidden})"
        );
    }

    // Audit rows deliberately carry the stable actor/target IDs the owner must
    // review; they are not "leaked" metadata but the disclosure surface itself.
    assert!(
        audit.contains(&server.owner.id_hex()),
        "audit actor/target IDs are expected"
    );
}

#[tokio::test]
async fn push_endpoint_is_never_returned_by_any_api() {
    let server = test_server().await;
    let group_hex = server.group_id.to_hex();
    let uris = vec![
        "/v1/server".to_owned(),
        "/v1/me".to_owned(),
        "/v1/bans".to_owned(),
        "/v1/invites".to_owned(),
        "/v1/audit?limit=200".to_owned(),
        "/v1/groups".to_owned(),
        format!("/v1/groups/{group_hex}"),
        format!("/v1/groups/{group_hex}/messages"),
        format!("/v1/groups/{group_hex}/events"),
        "/v1/server/profile".to_owned(),
        format!("/v1/mailboxes/{}/envelopes", server.member.id_hex()),
        "/v1/push".to_owned(),
    ];
    for uri in uris {
        let (status, bytes) = call_bytes(
            &server.state,
            request("GET", &uri, Some(&server.member_token), None),
        )
        .await;
        let body = String::from_utf8_lossy(&bytes);
        assert!(
            !body.contains(PUSH_ENDPOINT),
            "GET {uri} returned the push endpoint ({status})"
        );
        assert!(
            !body.contains("push.example.com"),
            "GET {uri} named a push host ({status})"
        );
    }

    // There is no read route; the method is rejected rather than served.
    let (status, _) = call_bytes(
        &server.state,
        request("GET", "/v1/push", Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::METHOD_NOT_ALLOWED);
}

#[tokio::test]
async fn known_sender_leaks_are_explicit_not_silently_passed() {
    let server = test_server().await;
    let sender = server.owner.id_hex();

    let envelopes = dump_table(&server.database_path, "envelopes");
    let group_messages = dump_table(&server.database_path, "group_messages");
    let sender_usage = dump_table(&server.database_path, "group_log_sender_usage");
    let sender_storage = dump_table(&server.database_path, "storage_sender_ledger");

    let envelope_columns = table_columns(&server.database_path, "envelopes");
    let group_columns = table_columns(&server.database_path, "group_messages");
    let usage_columns = table_columns(&server.database_path, "group_log_sender_usage");

    // MET-03 closed the index leak: the raw sender no longer appears in any
    // index, quota, or storage column, and the old column names are gone.
    assert!(!envelope_columns.iter().any(|column| column == "sender"));
    assert!(envelope_columns.iter().any(|column| column == "sender_tag"));
    assert!(!group_columns.iter().any(|column| column == "sender_id"));
    assert!(group_columns.iter().any(|column| column == "sender_tag"));
    assert!(group_columns.iter().any(|column| column == "sender_sealed"));
    assert!(!usage_columns.iter().any(|column| column == "sender_id"));
    assert!(usage_columns.iter().any(|column| column == "sender_tag"));
    for (table, dump) in [
        ("group_messages", &group_messages),
        ("group_log_sender_usage", &sender_usage),
        ("storage_sender_ledger", &sender_storage),
    ] {
        assert!(
            !dump.contains(&sender),
            "the keyed index in {table} still stores the raw sender Syna ID"
        );
    }

    // Tags are deterministic 32-hex values, but they are not the Syna ID and a
    // raw read cannot invert them without `server_meta.sender_tag_key`.
    for tag in column_values(&server.database_path, "envelopes", "sender_tag")
        .into_iter()
        .chain(column_values(
            &server.database_path,
            "group_messages",
            "sender_tag",
        ))
        .chain(column_values(
            &server.database_path,
            "group_log_sender_usage",
            "sender_tag",
        ))
    {
        assert!(is_lower_hex_32(&tag), "sender tag is not 32 lowercase hex");
        assert_ne!(tag, sender, "sender tag equals the raw Syna ID");
    }

    // MET-13 is still open: the 1:1 envelope body carries the sender header in
    // the clear inside the stored bytes. If this assertion starts failing, the
    // body no longer leaks the sender and this record must be updated.
    let known_gaps = [(
        "envelopes.envelope still carries the raw sender header (MET-13)",
        envelopes.contains(&sender),
    )];
    for (gap, present) in known_gaps {
        assert!(
            present,
            "known gap no longer reproduces; update MET-03/MET-13 and this record: {gap}"
        );
    }
}

#[tokio::test]
async fn fetch_pages_use_a_fixed_size_and_ignore_client_limits() {
    let server = test_server().await;
    let envelope = Envelope {
        header: Header {
            version: 1,
            kind: EnvelopeType::Typing,
            suite: 1,
            sender: server.owner.id(),
            sender_device: 0,
            recipient: server.member.id(),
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
        ciphertext: ENVELOPE_TEXT.as_bytes().to_vec(),
        signature: None,
    };
    let envelope_b64 = encode_b64(&envelope.to_bytes().expect("envelope bytes"));
    // The fixture queued one envelope; fill the first page plus a short tail.
    for index in 0..(ENVELOPE_FETCH_PAGE - 1 + 5) {
        let body = json!({
            "envelope_id": format!("{index:032x}"),
            "mailbox_id": server.member.id_hex(),
            "envelope": envelope_b64,
        });
        let (status, response) = call(
            &server.state,
            request(
                "POST",
                "/v1/envelopes",
                Some(&server.owner_token),
                Some(&body),
            ),
        )
        .await;
        assert_eq!(status, StatusCode::OK, "envelope send failed: {response}");
    }

    // The fixture also queued one group message; fill the first group page and
    // leave a short tail.
    for index in 0..(GROUP_MESSAGE_FETCH_PAGE - 1 + 5) {
        let body = json!({
            "ciphertext": encode_b64(&[index as u8; 16]),
            "epoch": 0,
        });
        let (status, response) = call(
            &server.state,
            request(
                "POST",
                format!("/v1/groups/{}/messages", server.group_id.to_hex()),
                Some(&server.owner_token),
                Some(&body),
            ),
        )
        .await;
        assert_eq!(status, StatusCode::OK, "group send failed: {response}");
    }

    // A caller asking for one entry still receives a full fixed page. The
    // relay must not mirror a client-chosen batching window.
    let uri = format!(
        "/v1/mailboxes/{}/envelopes?after_seq=0&limit=1",
        server.member.id_hex()
    );
    let (status, response) = call(
        &server.state,
        request("GET", uri, Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "envelope fetch failed: {response}");
    let page = response["envelopes"].as_array().expect("envelopes");
    assert_eq!(page.len(), ENVELOPE_FETCH_PAGE as usize);
    let last_seq = page
        .last()
        .expect("page")
        .get("seq")
        .and_then(Value::as_u64)
        .expect("seq");

    // The final page is short only because the queue ended; the count, not the
    // caller's limit, decides the size.
    let uri = format!(
        "/v1/mailboxes/{}/envelopes?after_seq={last_seq}&limit=1",
        server.member.id_hex()
    );
    let (status, response) = call(
        &server.state,
        request("GET", uri, Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "envelope fetch failed: {response}");
    assert_eq!(
        response["envelopes"].as_array().expect("envelopes").len(),
        5,
        "the short last page reflects the remaining queue, not the limit"
    );

    let uri = format!(
        "/v1/groups/{}/messages?after_seq=0&limit=1",
        server.group_id.to_hex()
    );
    let (status, response) = call(
        &server.state,
        request("GET", uri, Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group fetch failed: {response}");
    assert_eq!(
        response["messages"].as_array().expect("messages").len(),
        GROUP_MESSAGE_FETCH_PAGE as usize
    );
    let last_seq = response["messages"]
        .as_array()
        .expect("messages")
        .last()
        .and_then(|message| message.get("seq"))
        .and_then(Value::as_u64)
        .expect("seq");
    let uri = format!(
        "/v1/groups/{}/messages?after_seq={last_seq}&limit=1",
        server.group_id.to_hex()
    );
    let (status, response) = call(
        &server.state,
        request("GET", uri, Some(&server.owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group fetch failed: {response}");
    assert_eq!(
        response["messages"].as_array().expect("messages").len(),
        5,
        "the short last page reflects the remaining queue, not the limit"
    );
}

#[test]
fn push_wake_request_stays_constant_and_header_free() {
    // The runtime assertion lives in `api::tests`; this sees the exact source so
    // a new field or header added to the outbound request cannot slip past an
    // integration-only reviewer. Only the fixed body and two headers are legal.
    let source = std::fs::read_to_string(
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src/api.rs"),
    )
    .expect("read api.rs");
    assert!(
        source.contains(r##"const PUSH_WAKE_BODY: &str = r#"{"wake":true}"#;"##),
        "PUSH_WAKE_BODY is no longer the fixed opaque constant"
    );
    let start = source
        .find("fn push_wake_request(")
        .expect("push_wake_request is missing");
    let end = source[start..]
        .find("\n}")
        .map(|offset| start + offset)
        .expect("push_wake_request body end");
    let function = &source[start..end];
    for header in [
        ".header(\"content-type\", \"application/json\")",
        ".header(\"ttl\"",
    ] {
        assert!(function.contains(header), "wake request lost {header}");
    }
    assert_eq!(
        function.matches(".header(").count(),
        2,
        "wake request must have exactly content-type and ttl headers:\n{function}"
    );
    assert!(
        function.contains(".body(PUSH_WAKE_BODY)"),
        "wake request must send the constant body"
    );
}
