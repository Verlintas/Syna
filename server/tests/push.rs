//! UnifiedPush endpoint registration and wake-delivery integration tests.
//!
//! These drive the Axum router in-process. Outbound wake requests use the real
//! bounded HTTPS client; the failure/coalescing cases point at the reserved
//! `.invalid` TLD, which never resolves, so no external service is contacted.

use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use syna_core::MessageId;
use syna_core::SynaId;
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::envelope::{
    ENVELOPE_VERSION, Envelope, EnvelopeType, Header, RatchetHeader, SUITE_CLASSIC, V1_DEVICE_ID,
};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_server::api::{AppState, app};
use tempfile::TempDir;
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const FAILURE_WAIT: Duration = Duration::from_secs(10);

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

async fn register_push(
    state: &Arc<AppState>,
    token: &str,
    endpoint: &str,
    instance: Option<&str>,
) -> (StatusCode, Vec<u8>) {
    let body = json!({
        "endpoint": endpoint,
        "instance": instance,
    });
    call(state, request("PUT", "/v1/push", Some(token), Some(&body))).await
}

fn stored_endpoints(database_path: &str) -> Vec<(String, String, Option<String>, i64, i64)> {
    let connection = rusqlite::Connection::open(database_path).expect("open database");
    let mut statement = connection
        .prepare(
            "SELECT syna_id, endpoint, instance, created_at, updated_at
             FROM push_endpoints ORDER BY syna_id",
        )
        .expect("prepare endpoint query");
    statement
        .query_map([], |row| {
            Ok((
                row.get(0)?,
                row.get(1)?,
                row.get(2)?,
                row.get(3)?,
                row.get(4)?,
            ))
        })
        .expect("query endpoints")
        .collect::<Result<_, _>>()
        .expect("collect endpoints")
}

fn failure_count(database_path: &str, syna_id: SynaId) -> i64 {
    let connection = rusqlite::Connection::open(database_path).expect("open database");
    connection
        .query_row(
            "SELECT failure_count FROM push_endpoints WHERE syna_id = ?1",
            [syna_id.to_hex()],
            |row| row.get(0),
        )
        .unwrap_or(0)
}

async fn wait_for_failure(database_path: &str, syna_id: SynaId, expected: i64) -> i64 {
    let started = Instant::now();
    loop {
        let count = failure_count(database_path, syna_id);
        if count >= expected || started.elapsed() >= FAILURE_WAIT {
            return count;
        }
        tokio::time::sleep(Duration::from_millis(25)).await;
    }
}

fn typing_envelope(sender: SynaId, recipient: SynaId, message_id: [u8; 16]) -> Envelope {
    Envelope {
        header: Header {
            version: ENVELOPE_VERSION,
            kind: EnvelopeType::Typing,
            suite: SUITE_CLASSIC,
            sender,
            sender_device: V1_DEVICE_ID,
            recipient,
            recipient_device: V1_DEVICE_ID,
            message_id: MessageId::from_bytes(message_id),
            timestamp: now_ms(),
            group_id: None,
            group_epoch: None,
            membership_hash: None,
            session_id: Some([3_u8; 16]),
            ratchet: Some(RatchetHeader {
                dh_public: [4_u8; 32],
                previous_chain_length: 0,
                message_number: 1,
            }),
            handshake: None,
        },
        ciphertext: vec![5_u8; 24],
        signature: None,
    }
}

async fn send_envelope(
    state: &Arc<AppState>,
    token: &str,
    sender: SynaId,
    recipient: SynaId,
    envelope_id: &str,
) -> (StatusCode, Value) {
    let envelope = typing_envelope(sender, recipient, [7_u8; 16]);
    let body = json!({
        "envelope_id": envelope_id,
        "mailbox_id": recipient.to_hex(),
        "envelope": encode_b64(&envelope.to_bytes().expect("envelope bytes")),
    });
    let (status, bytes) = call(
        state,
        request("POST", "/v1/envelopes", Some(token), Some(&body)),
    )
    .await;
    let body = if bytes.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&bytes).expect("send JSON")
    };
    (status, body)
}

#[tokio::test]
async fn push_registration_requires_a_bearer_token() {
    let server = test_server().await;
    let body = json!({"endpoint": "https://push.example.com/up/abc"});
    let (status, _) = call(&server.state, request("PUT", "/v1/push", None, Some(&body))).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = call(&server.state, request("DELETE", "/v1/push", None, None)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert!(stored_endpoints(&server.database_path).is_empty());
}

#[tokio::test]
async fn push_registration_rejects_ssrf_shaped_endpoints() {
    let server = test_server().await;
    for endpoint in [
        "http://push.example.com/up",
        "https://user:secret@push.example.com/up",
        "https://push.example.com/up#fragment",
        "https://localhost/up",
        "https://printer.local/up",
        "https://metadata.google.internal/up",
        "https://127.0.0.1/up",
        "https://10.1.2.3/up",
        "https://192.168.1.10/up",
        "https://169.254.169.254/latest/meta-data",
        "https://[::1]/up",
        "https://[fe80::1]/up",
    ] {
        let (status, bytes) =
            register_push(&server.state, &server.member_token, endpoint, None).await;
        assert_eq!(
            status,
            StatusCode::BAD_REQUEST,
            "{endpoint}: {}",
            String::from_utf8_lossy(&bytes)
        );
        let body: Value = serde_json::from_slice(&bytes).expect("error JSON");
        assert_eq!(body["code"], "invalid_push_endpoint");
    }
    assert!(stored_endpoints(&server.database_path).is_empty());
}

#[tokio::test]
async fn push_registration_is_rate_limited_per_identity() {
    let server = test_server().await;
    for index in 0..10 {
        let (status, bytes) = register_push(
            &server.state,
            &server.member_token,
            &format!("https://push.example.com/up/rate-{index}"),
            None,
        )
        .await;
        assert_eq!(
            status,
            StatusCode::NO_CONTENT,
            "registration {index}: {}",
            String::from_utf8_lossy(&bytes)
        );
    }
    let (status, bytes) = register_push(
        &server.state,
        &server.member_token,
        "https://push.example.com/up/rate-overflow",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    let body: Value = serde_json::from_slice(&bytes).expect("rate-limit JSON");
    assert_eq!(body["code"], "rate_limited");

    // DELETE shares the same per-identity bucket.
    let (status, _) = call(
        &server.state,
        request("DELETE", "/v1/push", Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);

    // Another identity still has its own budget.
    let (status, _) = register_push(
        &server.state,
        &server.owner_token,
        "https://push.example.com/up/owner-rate",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
}

#[tokio::test]
async fn banning_an_identity_removes_its_endpoint_and_revokes_registration() {
    let server = test_server().await;
    let endpoint = "https://push.example.com/up/banned-capability";
    let (status, _) = register_push(&server.state, &server.member_token, endpoint, None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(stored_endpoints(&server.database_path).len(), 1);

    let body = json!({
        "syna_id": server.member.identity.syna_id().to_hex(),
        "reason": "push test",
    });
    let (status, bytes) = call(
        &server.state,
        request("POST", "/v1/bans", Some(&server.owner_token), Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CREATED,
        "ban: {}",
        String::from_utf8_lossy(&bytes)
    );
    assert!(
        stored_endpoints(&server.database_path).is_empty(),
        "ban must delete the endpoint row in its transaction"
    );

    // The ban also revokes the bearer token, so the stale registration request
    // cannot authenticate. The store-level recheck covers the narrower race
    // where a request authenticated just before the ban commits.
    let (status, _) = register_push(&server.state, &server.member_token, endpoint, None).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert!(stored_endpoints(&server.database_path).is_empty());
}

#[tokio::test]
async fn push_registration_rejects_an_unknown_identity() {
    let server = test_server().await;
    let unknown = SynaId::from_bytes([0xEE_u8; 16]).to_hex();
    let token = "unknown-identity-token".to_owned();
    let token_digest = encode_hex(&crypto::sha256(token.as_bytes()));
    // Insert a valid-looking but orphaned token row: the token lookup succeeds
    // and the in-transaction identity recheck must still reject registration.
    rusqlite::Connection::open(&server.database_path)
        .expect("open database")
        .execute(
            "INSERT INTO tokens (token, syna_id, expires_at) VALUES (?1, ?2, ?3)",
            rusqlite::params![token_digest, unknown, i64::MAX],
        )
        .expect("insert orphaned token");

    let (status, bytes) = register_push(
        &server.state,
        &token,
        "https://push.example.com/up/unknown",
        None,
    )
    .await;
    assert_eq!(
        status,
        StatusCode::UNAUTHORIZED,
        "unknown identity: {}",
        String::from_utf8_lossy(&bytes)
    );
    assert!(stored_endpoints(&server.database_path).is_empty());
}

#[tokio::test]
async fn push_registration_is_one_endpoint_per_identity_and_relay() {
    let server = test_server().await;
    let first = "https://push.example.com/up/first";
    let (status, _) =
        register_push(&server.state, &server.member_token, first, Some("ntfy-a")).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let rows = stored_endpoints(&server.database_path);
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].0, server.member.identity.syna_id().to_hex());
    assert_eq!(rows[0].1, first);
    assert_eq!(rows[0].2.as_deref(), Some("ntfy-a"));
    let created_at = rows[0].3;

    tokio::time::sleep(Duration::from_millis(2)).await;
    let second = "https://push.example.com/up/second";
    let (status, _) = register_push(&server.state, &server.member_token, second, None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let rows = stored_endpoints(&server.database_path);
    assert_eq!(
        rows.len(),
        1,
        "re-registration must replace the old endpoint"
    );
    assert_eq!(rows[0].1, second);
    assert_eq!(rows[0].2, None);
    assert_eq!(rows[0].3, created_at);
    assert!(rows[0].4 >= created_at);

    // A second identity can keep its own endpoint on the same relay.
    let (status, _) = register_push(
        &server.state,
        &server.owner_token,
        "https://push.example.com/up/owner",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(stored_endpoints(&server.database_path).len(), 2);

    // No endpoint is deleted by another identity's DELETE.
    let (status, _) = call(
        &server.state,
        request("DELETE", "/v1/push", Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let rows = stored_endpoints(&server.database_path);
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].0, server.owner.identity.syna_id().to_hex());
}

/// Registers a second endpoint and asserts the row rotates in one identity-scoped
/// record, then removes it. This is the `PUT /v1/push` half of endpoint
/// rotation: a distributor-issued replacement never leaves two active rows.
#[tokio::test]
async fn push_endpoint_rotation_replaces_the_stored_capability() {
    let server = test_server().await;
    let identity = server.member.identity.syna_id().to_hex();
    let first = "https://push.example.com/up/rotation-first";
    let (status, _) = register_push(&server.state, &server.member_token, first, Some("ntfy")).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let second = "https://push.example.com/up/rotation-second";
    let (status, _) =
        register_push(&server.state, &server.member_token, second, Some("ntfy")).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let rows = stored_endpoints(&server.database_path);
    assert_eq!(rows.len(), 1, "rotation must leave one endpoint row");
    assert_eq!(rows[0].0, identity);
    assert_eq!(rows[0].1, second, "the newer endpoint must win");
    assert!(!rows[0].1.contains("rotation-first"));

    // Disable is the relay-side half of the switch and is idempotent.
    for _ in 0..2 {
        let (status, _) = call(
            &server.state,
            request("DELETE", "/v1/push", Some(&server.member_token), None),
        )
        .await;
        assert_eq!(status, StatusCode::NO_CONTENT);
    }
    assert!(
        stored_endpoints(&server.database_path).is_empty(),
        "disable must leave no capability behind"
    );
}

#[tokio::test]
async fn push_endpoint_is_never_returned_by_the_api() {
    let server = test_server().await;
    let endpoint = "https://push.example.com/up/capability-secret";
    let (status, _) = register_push(&server.state, &server.member_token, endpoint, None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    // There is no read endpoint. A GET must not disclose the stored URL.
    let (status, bytes) = call(
        &server.state,
        request("GET", "/v1/push", Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::METHOD_NOT_ALLOWED);
    assert!(!String::from_utf8_lossy(&bytes).contains(endpoint));

    // Other identity-scoped APIs do not include it either.
    let (status, bytes) = call(
        &server.state,
        request("GET", "/v1/me", Some(&server.member_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert!(!String::from_utf8_lossy(&bytes).contains("push"));
}

#[tokio::test]
async fn push_failure_never_breaks_envelope_send() {
    let server = test_server().await;
    let recipient = server.member.identity.syna_id();
    let (status, _) = register_push(
        &server.state,
        &server.member_token,
        "https://push.invalid/up",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, body) = send_envelope(
        &server.state,
        &server.owner_token,
        server.owner.identity.syna_id(),
        recipient,
        "e0000000000000000000000000000001",
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["seq"], 1);

    let failures = wait_for_failure(&server.database_path, recipient, 1).await;
    assert_eq!(failures, 1, "the outbound failure was not recorded");
    assert_eq!(
        stored_endpoints(&server.database_path).len(),
        1,
        "one transient failure must keep the endpoint registered"
    );
    let last_failure: Option<i64> = rusqlite::Connection::open(&server.database_path)
        .expect("open database")
        .query_row(
            "SELECT last_failure_at FROM push_endpoints WHERE syna_id = ?1",
            [recipient.to_hex()],
            |row| row.get(0),
        )
        .expect("failure timestamp");
    assert!(last_failure.is_some_and(|value| value > 0));
}

#[tokio::test]
async fn burst_wakes_are_coalesced_to_one_attempt() {
    let server = test_server().await;
    let recipient = server.member.identity.syna_id();
    let (status, _) = register_push(
        &server.state,
        &server.member_token,
        "https://push.invalid/up",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    for index in 0..5_u8 {
        let (status, body) = send_envelope(
            &server.state,
            &server.owner_token,
            server.owner.identity.syna_id(),
            recipient,
            &format!("{index:032x}"),
        )
        .await;
        assert_eq!(status, StatusCode::OK, "{body}");
    }
    let failures = wait_for_failure(&server.database_path, recipient, 1).await;
    assert_eq!(failures, 1, "coalescing did not suppress the burst");
    tokio::time::sleep(Duration::from_millis(250)).await;
    assert_eq!(
        failure_count(&server.database_path, recipient),
        1,
        "a coalesced burst produced more than one wake attempt"
    );
}

#[tokio::test]
async fn unregister_is_idempotent_and_stops_wakes() {
    let server = test_server().await;
    let recipient = server.member.identity.syna_id();
    let (status, _) = register_push(
        &server.state,
        &server.member_token,
        "https://push.invalid/up",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    for _ in 0..2 {
        let (status, _) = call(
            &server.state,
            request("DELETE", "/v1/push", Some(&server.member_token), None),
        )
        .await;
        assert_eq!(status, StatusCode::NO_CONTENT);
    }
    assert!(stored_endpoints(&server.database_path).is_empty());

    let (status, _) = send_envelope(
        &server.state,
        &server.owner_token,
        server.owner.identity.syna_id(),
        recipient,
        "e0000000000000000000000000000002",
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    tokio::time::sleep(Duration::from_millis(250)).await;
    assert_eq!(failure_count(&server.database_path, recipient), 0);
}
