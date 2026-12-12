//! Resource-exhaustion regression tests for the relay API.
//!
//! These drive the Axum router in-process and cover the envelope size ceiling
//! and per-identity send token bucket. Nonce replay/expiry tests live in the
//! `api` unit tests where the signing key is available.

use std::io;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use axum::body::{Body, Bytes};
use axum::extract::ConnectInfo;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use futures_util::stream;
use http_body_util::BodyExt;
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
use syna_server::api::{AppState, app};
use tempfile::TempDir;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
#[cfg(unix)]
use tokio::net::{UnixListener, UnixStream};
use tokio::sync::mpsc;
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const ENVELOPE_LIMIT_BYTES: usize = 1024 * 1024;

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

struct TestEnv {
    _directory: Option<TempDir>,
    _blobs: TempDir,
    _avatars: TempDir,
    state: Arc<AppState>,
    party: Party,
    token: String,
    database_path: String,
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

async fn test_env() -> TestEnv {
    build_env(":memory:").await
}

/// A file-backed server, for tests that need a second SQLite connection (to
/// seed identities directly or to sit at a quota boundary) while the relay is
/// running.
async fn file_env() -> TestEnv {
    let directory = tempfile::tempdir().expect("temporary server directory");
    let path = directory.path().join("syna.db");
    let path = path.to_str().expect("database path").to_owned();
    let mut env = build_env(&path).await;
    env._directory = Some(directory);
    env
}

async fn build_env(database_path: &str) -> TestEnv {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(database_path, None, blobs.path(), avatars.path())
            .expect("relay server"),
    );
    let party = Party::new("Owner", state.server_id());
    let (status, info) = call(&state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    let admission_nonce: [u8; 32] = decode_hex(info["nonce"].as_str().expect("nonce"));
    let bundle_bytes = party.bundle.to_bytes().expect("bundle bytes");
    let bundle_sha256 = crypto::sha256(&bundle_bytes);
    let server_id = state.server_id();
    let admission_signature = AdmissionTranscript {
        server_id: &server_id,
        nonce: &admission_nonce,
        mode: AdmissionMode::Setup,
        invite_id: None,
        bundle_sha256: &bundle_sha256,
    }
    .sign(&party.identity)
    .expect("sign admission transcript");
    let body = json!({
        "bundle": encode_b64(&bundle_bytes),
        "code": state.setup_code(),
        "nonce": encode_hex(&admission_nonce),
        "signature": encode_hex(&admission_signature),
    });
    let (status, response) = call(&state, request("POST", "/v1/setup", None, Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");

    let (status, response) = call(&state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {response}");
    let server_nonce: [u8; 32] = decode_hex(response["nonce"].as_str().expect("nonce"));
    let client_nonce = [0x33_u8; 32];
    let exporter = [0_u8; 32];
    let syna_id = party.identity.syna_id();
    let transcript = AuthTranscript {
        server_id: &state.server_id(),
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
    let (status, response) = call(&state, request("POST", "/v1/auth", None, Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "auth failed: {response}");
    let token = response["token"].as_str().expect("token").to_owned();

    TestEnv {
        _directory: None,
        _blobs: blobs,
        _avatars: avatars,
        state,
        party,
        token,
        database_path: database_path.to_owned(),
    }
}

fn connection(env: &TestEnv) -> rusqlite::Connection {
    let connection = rusqlite::Connection::open(&env.database_path).expect("open test database");
    connection
        .busy_timeout(Duration::from_secs(5))
        .expect("busy timeout");
    connection
}

/// Seeds an already-generated identity and bearer token without running the
/// Argon2 admission path. Rate-limit tests care about the limiter, not about
/// onboarding cost, and a flood test may need hundreds of identities.
fn install_member(env: &TestEnv, party: &Party, token: &str) {
    let bundle = party.bundle.to_bytes().expect("bundle bytes");
    let connection = connection(env);
    connection
        .execute(
            "INSERT INTO identities (syna_id, bundle, role, created_at)
             VALUES (?1, ?2, 'member', ?3)",
            rusqlite::params![party.identity.syna_id().to_hex(), bundle, now_ms() as i64],
        )
        .expect("insert identity");
    connection
        .execute(
            "INSERT INTO tokens (token, syna_id, expires_at) VALUES (?1, ?2, ?3)",
            rusqlite::params![
                encode_hex(&crypto::sha256(token.as_bytes())),
                party.identity.syna_id().to_hex(),
                i64::MAX
            ],
        )
        .expect("insert token");
}

async fn onboard_member(env: &TestEnv, name: &str) -> (Party, String) {
    let (status, invite) = call(
        &env.state,
        request("POST", "/v1/invites", Some(&env.token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {invite}");
    let code = invite["code"].as_str().expect("invite code").to_owned();
    let party = Party::new(name, env.state.server_id());
    let bundle_bytes = party.bundle.to_bytes().expect("bundle bytes");
    let bundle_sha256 = crypto::sha256(&bundle_bytes);
    let (status, info) = call(&env.state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    let admission_nonce: [u8; 32] = decode_hex(info["nonce"].as_str().expect("nonce"));
    let server_id = env.state.server_id();
    let signature = AdmissionTranscript {
        server_id: &server_id,
        nonce: &admission_nonce,
        mode: AdmissionMode::Invite,
        invite_id: None,
        bundle_sha256: &bundle_sha256,
    }
    .sign(&party.identity)
    .expect("sign admission transcript");
    let body = json!({
        "bundle": encode_b64(&bundle_bytes),
        "code": code,
        "nonce": encode_hex(&admission_nonce),
        "signature": encode_hex(&signature),
    });
    let (status, response) = call(
        &env.state,
        request("POST", "/v1/invites/redeem", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "invite redeem failed: {response}");

    let (status, info) = call(&env.state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    let server_nonce: [u8; 32] = decode_hex(info["nonce"].as_str().expect("nonce"));
    let client_nonce = [0x44_u8; 32];
    let exporter = [0_u8; 32];
    let syna_id = party.identity.syna_id();
    let signature = AuthTranscript {
        server_id: &server_id,
        syna_id: &syna_id,
        device_id: DEVICE_ID,
        server_nonce: &server_nonce,
        client_nonce: &client_nonce,
        tls_exporter: &exporter,
    }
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
    let (status, response) = call(&env.state, request("POST", "/v1/auth", None, Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "auth failed: {response}");
    let token = response["token"].as_str().expect("token").to_owned();
    (party, token)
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

#[tokio::test]
async fn oversize_envelope_rejected() {
    let env = test_env().await;
    let mailbox = env.party.identity.syna_id();
    let oversized = vec![0_u8; ENVELOPE_LIMIT_BYTES + 1];
    let body = json!({
        "envelope_id": "00000000000000000000000000000001",
        "mailbox_id": mailbox.to_hex(),
        "envelope": encode_b64(&oversized),
    });
    let started = Instant::now();
    let (status, response) = call(
        &env.state,
        request("POST", "/v1/envelopes", Some(&env.token), Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::PAYLOAD_TOO_LARGE,
        "oversize envelope was not rejected: {response}"
    );
    assert_eq!(response["code"], "envelope_too_large");
    assert!(
        started.elapsed() < Duration::from_secs(2),
        "oversize rejection took {:?}",
        started.elapsed()
    );

    // A short malformed CBOR header that claims a huge indefinite/64-bit size
    // must fail on the decoder, not allocate or scan the claimed length.
    let malformed = vec![0x9b, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff];
    let body = json!({
        "envelope_id": "00000000000000000000000000000002",
        "mailbox_id": mailbox.to_hex(),
        "envelope": encode_b64(&malformed),
    });
    let started = Instant::now();
    let (status, response) = call(
        &env.state,
        request("POST", "/v1/envelopes", Some(&env.token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");
    assert_eq!(response["code"], "invalid_envelope");
    assert!(
        started.elapsed() < Duration::from_secs(2),
        "malformed CBOR rejection took {:?}",
        started.elapsed()
    );
}

#[tokio::test]
async fn envelope_id_must_be_bounded_lowercase_hex() {
    let env = test_env().await;
    let mailbox = env.party.identity.syna_id();
    let encoded = encode_b64(
        &envelope(mailbox, mailbox)
            .to_bytes()
            .expect("envelope bytes"),
    );
    for envelope_id in [
        "a".repeat(65),
        "A".repeat(32),
        "not-hex".to_owned(),
        String::new(),
    ] {
        let body = json!({
            "envelope_id": envelope_id,
            "mailbox_id": mailbox.to_hex(),
            "envelope": encoded,
        });
        let (status, response) = call(
            &env.state,
            request("POST", "/v1/envelopes", Some(&env.token), Some(&body)),
        )
        .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");
        assert_eq!(response["code"], "invalid_envelope_id");
    }
}

#[tokio::test]
async fn two_senders_can_deliver_the_same_envelope_id() {
    let env = test_env().await;
    let (member, member_token) = onboard_member(&env, "Member").await;
    let mailbox = member.identity.syna_id();
    let envelope_id = "00112233445566778899aabbccddeeff";
    for (token, sender) in [
        (env.token.as_str(), env.party.identity.syna_id()),
        (member_token.as_str(), mailbox),
    ] {
        let body = json!({
            "envelope_id": envelope_id,
            "mailbox_id": mailbox.to_hex(),
            "envelope": encode_b64(&envelope(sender, mailbox).to_bytes().unwrap()),
        });
        let (status, response) = call(
            &env.state,
            request("POST", "/v1/envelopes", Some(token), Some(&body)),
        )
        .await;
        assert_eq!(status, StatusCode::OK, "{response}");
    }
    let (status, response) = call(
        &env.state,
        request(
            "GET",
            format!("/v1/mailboxes/{}/envelopes", mailbox.to_hex()),
            Some(&member_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{response}");
    let envelopes = response["envelopes"].as_array().expect("envelopes");
    assert_eq!(envelopes.len(), 2);
    let senders: Vec<SynaId> = envelopes
        .iter()
        .map(|entry| {
            Envelope::from_bytes(
                &URL_SAFE_NO_PAD
                    .decode(entry["envelope"].as_str().expect("envelope"))
                    .expect("base64"),
            )
            .expect("envelope")
            .header
            .sender
        })
        .collect();
    assert!(senders.contains(&env.party.identity.syna_id()));
    assert!(senders.contains(&mailbox));

    let mut changed = envelope(env.party.identity.syna_id(), mailbox);
    changed.ciphertext = b"different content".to_vec();
    let body = json!({
        "envelope_id": envelope_id,
        "mailbox_id": mailbox.to_hex(),
        "envelope": encode_b64(&changed.to_bytes().unwrap()),
    });
    let (status, response) = call(
        &env.state,
        request("POST", "/v1/envelopes", Some(&env.token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT, "{response}");
    assert_eq!(response["code"], "envelope_id_conflict");
}

#[tokio::test]
async fn send_rate_limit_rejected() {
    let env = test_env().await;
    let mailbox = env.party.identity.syna_id();
    let encoded = encode_b64(
        &envelope(mailbox, mailbox)
            .to_bytes()
            .expect("envelope bytes"),
    );
    let mut rejected = false;
    for index in 0..500_u32 {
        let body = json!({
            "envelope_id": format!("{index:032x}"),
            "mailbox_id": mailbox.to_hex(),
            "envelope": encoded,
        });
        let (status, response) = call(
            &env.state,
            request("POST", "/v1/envelopes", Some(&env.token), Some(&body)),
        )
        .await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            assert_eq!(response["code"], "rate_limited");
            assert!(
                index >= 150,
                "burst must cover a 100-member fan-out, got {index}"
            );
            rejected = true;
            break;
        }
        assert_eq!(status, StatusCode::OK, "send {index} failed: {response}");
    }
    assert!(rejected, "500 sends never hit the rate limit");
}

// ---------------------------------------------------------------------------
// TST-09: bounded floods for each documented cap.
// ---------------------------------------------------------------------------

async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let (status, info) = call(state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    decode_hex(info["nonce"].as_str().expect("nonce"))
}

async fn auth_body(state: &Arc<AppState>, party: &Party) -> Value {
    let server_nonce = challenge(state).await;
    let server_id = state.server_id();
    let syna_id = party.identity.syna_id();
    let client_nonce = [0x55_u8; 32];
    let exporter = [0_u8; 32];
    let signature = AuthTranscript {
        server_id: &server_id,
        syna_id: &syna_id,
        device_id: DEVICE_ID,
        server_nonce: &server_nonce,
        client_nonce: &client_nonce,
        tls_exporter: &exporter,
    }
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

/// One held legacy upload: the request has consumed an upload slot and is
/// waiting for the rest of its 4-byte body.
struct HeldUpload {
    handle: tokio::task::JoinHandle<(StatusCode, Value)>,
    sender: mpsc::UnboundedSender<Result<Bytes, io::Error>>,
    started: mpsc::UnboundedReceiver<()>,
}

async fn reserve_blob(state: &Arc<AppState>, token: &str, size: u64) -> (String, String) {
    let (status, response) = call(
        state,
        request(
            "POST",
            "/v1/blobs/reserve",
            Some(token),
            Some(&json!({"ciphertext_size": size})),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "reserve failed: {response}");
    (
        response["blob_id"].as_str().expect("blob id").to_owned(),
        response["upload_token"]
            .as_str()
            .expect("upload token")
            .to_owned(),
    )
}

fn start_upload(state: &Arc<AppState>, blob_id: String, upload_token: String) -> HeldUpload {
    let (sender, receiver) = mpsc::unbounded_channel::<Result<Bytes, io::Error>>();
    sender
        .send(Ok(Bytes::from_static(b"a")))
        .expect("queue first body frame");
    let (started_tx, started) = mpsc::unbounded_channel::<()>();
    let stream = stream::unfold(
        (receiver, Some(started_tx)),
        |(mut receiver, mut started)| async move {
            let item = receiver.recv().await?;
            if let Some(started) = started.take() {
                let _ = started.send(());
            }
            Some((item, (receiver, started)))
        },
    );
    let state = Arc::clone(state);
    let handle = tokio::spawn(async move {
        let request = Request::builder()
            .method("PUT")
            .uri(format!("/v1/blobs/{blob_id}"))
            .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
            .body(Body::from_stream(stream))
            .expect("upload request");
        call(&state, request).await
    });
    HeldUpload {
        handle,
        sender,
        started,
    }
}

async fn wait_started(mut upload: HeldUpload, index: usize) -> HeldUpload {
    // Race the start signal against the request finishing early. A request that
    // is rejected before it polls the body (rate limit, quota, reservation) must
    // fail with its status and body instead of hanging until the timeout.
    match tokio::time::timeout(Duration::from_secs(30), upload.started.recv()).await {
        Ok(Some(())) => upload,
        Ok(None) => panic!("upload {index} finished before reading its body"),
        Err(_) => {
            // Abort instead of awaiting: a request that never polls its body is
            // exactly the deadlock this diagnostic is looking for.
            upload.handle.abort();
            panic!("upload {index} never started within 30 s");
        }
    }
}

async fn release(upload: HeldUpload) -> StatusCode {
    upload
        .sender
        .send(Ok(Bytes::from_static(b"bcd")))
        .expect("finish body");
    drop(upload.sender);
    let (status, body) = upload.handle.await.expect("upload task");
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");
    status
}

async fn upload_small(
    state: &Arc<AppState>,
    blob_id: &str,
    upload_token: &str,
    body: &[u8],
) -> (StatusCode, Value) {
    call(
        state,
        Request::builder()
            .method("PUT")
            .uri(format!("/v1/blobs/{blob_id}"))
            .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
            .body(Body::from(body.to_vec()))
            .expect("upload request"),
    )
    .await
}

#[tokio::test(flavor = "multi_thread", worker_threads = 8)]
async fn concurrent_blob_uploads_are_bounded_per_identity() {
    let env = test_env().await;
    let (first_id, first_token) = reserve_blob(&env.state, &env.token, 4).await;
    let (second_id, second_token) = reserve_blob(&env.state, &env.token, 4).await;
    let first = start_upload(&env.state, first_id, first_token);
    let second = start_upload(&env.state, second_id, second_token);
    let first = wait_started(first, 0).await;
    let second = wait_started(second, 1).await;

    let (third_id, third_token) = reserve_blob(&env.state, &env.token, 4).await;
    let (status, body) = upload_small(&env.state, &third_id, &third_token, b"data").await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{body}");
    assert_eq!(body["code"], "busy");

    release(first).await;
    release(second).await;
    let (status, body) = upload_small(&env.state, &third_id, &third_token, b"data").await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 8)]
async fn concurrent_blob_uploads_are_bounded_globally() {
    let env = file_env().await;
    let mut tokens = vec![env.token.clone()];
    for index in 0..4 {
        let party = Party::new(&format!("Blob Owner {index}"), env.state.server_id());
        let token = format!("global-blob-token-{index}");
        install_member(&env, &party, &token);
        tokens.push(token);
    }

    // Four owners x the per-identity cap of two fills the global eight slots.
    let mut held = Vec::new();
    for token in tokens.iter().take(4) {
        for _ in 0..2 {
            let (blob_id, upload_token) = reserve_blob(&env.state, token, 4).await;
            let upload = start_upload(&env.state, blob_id, upload_token);
            let index = held.len();
            held.push(wait_started(upload, index).await);
        }
    }

    let fifth = Party::new("Blob Owner Four", env.state.server_id());
    let fifth_token = "global-blob-token-4".to_owned();
    install_member(&env, &fifth, &fifth_token);
    let (blob_id, upload_token) = reserve_blob(&env.state, &fifth_token, 4).await;
    let (status, body) = upload_small(&env.state, &blob_id, &upload_token, b"data").await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{body}");
    assert_eq!(body["code"], "busy");

    for upload in held {
        release(upload).await;
    }
}

#[tokio::test]
async fn invite_redemption_global_flood_is_bounded() {
    let env = test_env().await;
    let body = json!({
        "bundle": "AAAA",
        "code": "wrong",
        "nonce": "00".repeat(32),
        "signature": "00".repeat(64),
    });
    for attempt in 0..30 {
        let (status, response) = call(
            &env.state,
            request("POST", "/v1/invites/redeem", None, Some(&body)),
        )
        .await;
        assert_eq!(
            status,
            StatusCode::BAD_REQUEST,
            "attempt {attempt}: {response}"
        );
        assert_eq!(response["code"], "invalid_bundle");
    }
    let (status, response) = call(
        &env.state,
        request("POST", "/v1/invites/redeem", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{response}");
    assert_eq!(response["code"], "rate_limited");
}

#[tokio::test]
async fn invite_redemption_per_invite_flood_is_bounded() {
    let env = test_env().await;
    let (status, invite) = call(
        &env.state,
        request("POST", "/v1/invites", Some(&env.token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{invite}");
    let invite_id = invite["invite_id"].as_str().expect("invite id").to_owned();
    let body = json!({
        "bundle": "AAAA",
        "code": "wrong",
        "nonce": "00".repeat(32),
        "signature": "00".repeat(64),
        "invite_id": invite_id,
    });
    // The per-invite bucket and the global bucket share a burst today, so the
    // global check answers first at exhaustion. The named shape is still
    // bounded at 30 attempts and does not consume or invalidate the invite.
    for attempt in 0..30 {
        let (status, response) = call(
            &env.state,
            request("POST", "/v1/invites/redeem", None, Some(&body)),
        )
        .await;
        assert_eq!(
            status,
            StatusCode::BAD_REQUEST,
            "attempt {attempt}: {response}"
        );
        assert_eq!(response["code"], "invalid_bundle");
    }
    let (status, response) = call(
        &env.state,
        request("POST", "/v1/invites/redeem", None, Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{response}");
    assert_eq!(response["code"], "rate_limited");
}

#[tokio::test]
async fn auth_global_flood_is_bounded() {
    let env = file_env().await;
    let mut parties = Vec::new();
    for index in 0..21 {
        let party = Party::new(&format!("Auth Flood {index}"), env.state.server_id());
        install_member(&env, &party, &format!("auth-flood-token-{index}"));
        parties.push(party);
    }

    let mut rejected = None;
    for attempt in 0..400 {
        let body = auth_body(&env.state, &parties[attempt % 20]).await;
        let (status, response) = post_auth(&env.state, &body).await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            assert_eq!(response["code"], "rate_limited");
            rejected = Some(attempt);
            break;
        }
        assert_eq!(status, StatusCode::OK, "attempt {attempt}: {response}");
    }
    let rejected = rejected.expect("400 signed authentications never hit the global cap");
    assert!(
        rejected >= 250,
        "the global auth burst is smaller than documented: rejected at {rejected}"
    );

    // An identity that has never authenticated gets the same 429: the global
    // bucket, not a per-identity bucket, is refusing the request.
    let body = auth_body(&env.state, &parties[20]).await;
    let (status, response) = post_auth(&env.state, &body).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{response}");
    assert_eq!(response["code"], "rate_limited");
}

#[tokio::test]
async fn auth_per_ip_flood_is_bounded_and_isolated() {
    let env = test_env().await;
    let ip_a: SocketAddr = "203.0.113.7:40000".parse().expect("test address");
    let ip_b: SocketAddr = "203.0.113.8:40000".parse().expect("test address");
    let body = json!({
        "syna_id": "00".repeat(16),
        "device_id": 1,
        "nonce_s": "00".repeat(32),
        "nonce_c": "00".repeat(32),
        "tls_exporter": "00".repeat(32),
        "signature": "00".repeat(64),
    });
    let request_from = |ip| {
        Request::builder()
            .method("POST")
            .uri("/v1/auth")
            .header(header::CONTENT_TYPE, "application/json")
            .extension(ConnectInfo(ip))
            .body(Body::from(body.to_string()))
            .expect("auth request")
    };
    for attempt in 0..60 {
        let (status, response) = call(&env.state, request_from(ip_a)).await;
        assert_eq!(
            status,
            StatusCode::BAD_REQUEST,
            "attempt {attempt}: {response}"
        );
    }
    let (status, response) = call(&env.state, request_from(ip_a)).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{response}");
    assert_eq!(response["code"], "rate_limited");
    let message = response["message"].as_str().expect("message");
    assert!(message.contains("authentication rate limit"), "{message}");

    let (status, response) = call(&env.state, request_from(ip_b)).await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "another source IP must keep its own bucket: {response}"
    );
}

/// A real loopback listener, because axum refuses a WebSocket handshake without
/// hyper's `OnUpgrade` extension; `tower::oneshot` alone cannot open a socket.
struct WsServer {
    address: SocketAddr,
    task: tokio::task::JoinHandle<()>,
}

impl Drop for WsServer {
    fn drop(&mut self) {
        self.task.abort();
    }
}

async fn start_ws_server(env: &TestEnv) -> WsServer {
    let listener = TcpListener::bind("127.0.0.1:0")
        .await
        .expect("bind loopback listener");
    let address = listener.local_addr().expect("listener address");
    let app = app(Arc::clone(&env.state)).into_make_service_with_connect_info::<SocketAddr>();
    let task = tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });
    WsServer { address, task }
}

/// Writes one WebSocket handshake and returns the response status code. The
/// generic stream lets the global-cap test use a Unix socket, where the relay
/// has no peer IP and therefore skips the per-IP dimension.
async fn handshake_status<S>(stream: &mut S, host: &str, token: &str) -> u16
where
    S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin,
{
    let key = encode_b64(&crypto::random_bytes::<16>().expect("random key"));
    let request = format!(
        "GET /v1/events HTTP/1.1\r\nHost: {host}\r\nAuthorization: Bearer {token}\r\n\
         Connection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\n\
         Sec-WebSocket-Key: {key}\r\n\r\n"
    );
    stream
        .write_all(request.as_bytes())
        .await
        .expect("write handshake");
    let mut buffer = Vec::new();
    let mut chunk = [0_u8; 1024];
    loop {
        let read = stream.read(&mut chunk).await.expect("read handshake");
        assert!(read > 0, "relay closed before responding");
        buffer.extend_from_slice(&chunk[..read]);
        if let Some(end) = buffer.windows(4).position(|window| window == b"\r\n\r\n") {
            let head = String::from_utf8_lossy(&buffer[..end]);
            return head
                .lines()
                .next()
                .and_then(|line| line.split_whitespace().nth(1))
                .and_then(|code| code.parse().ok())
                .expect("HTTP status code");
        }
    }
}

/// Performs one handshake and returns the status line code plus the still-open
/// stream. A 101 keeps the server-side connection (and its slot) alive.
async fn ws_handshake(server: &WsServer, token: &str) -> (u16, TcpStream) {
    let mut stream = TcpStream::connect(server.address)
        .await
        .expect("connect to loopback relay");
    let status = handshake_status(&mut stream, &server.address.to_string(), token).await;
    (status, stream)
}

/// A Unix-socket listener: no peer IP, so the global WebSocket cap can be
/// reached without first hitting the per-IP cap from 127.0.0.1.
#[cfg(unix)]
struct UnixWsServer {
    _directory: TempDir,
    path: std::path::PathBuf,
    task: tokio::task::JoinHandle<()>,
}

#[cfg(unix)]
impl Drop for UnixWsServer {
    fn drop(&mut self) {
        self.task.abort();
    }
}

#[cfg(unix)]
async fn start_unix_ws_server(env: &TestEnv) -> UnixWsServer {
    let directory = tempfile::tempdir().expect("temporary socket directory");
    let path = directory.path().join("relay.sock");
    let listener = UnixListener::bind(&path).expect("bind Unix listener");
    let app = app(Arc::clone(&env.state)).into_make_service();
    let task = tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });
    UnixWsServer {
        _directory: directory,
        path,
        task,
    }
}

#[cfg(unix)]
async fn unix_ws_handshake(server: &UnixWsServer, token: &str) -> (u16, UnixStream) {
    let mut stream = UnixStream::connect(&server.path)
        .await
        .expect("connect to Unix relay");
    let status = handshake_status(&mut stream, "localhost", token).await;
    (status, stream)
}

async fn wait_for_ws_slot(server: &WsServer, token: &str) -> TcpStream {
    for _ in 0..40 {
        let (status, stream) = ws_handshake(server, token).await;
        if status == 101 {
            return stream;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    panic!("no WebSocket slot was released within two seconds");
}

#[tokio::test]
async fn websocket_connections_are_bounded_per_identity_and_release() {
    let env = test_env().await;
    let server = start_ws_server(&env).await;
    let mut held = Vec::new();
    for index in 0..4 {
        let (status, stream) = ws_handshake(&server, &env.token).await;
        assert_eq!(status, 101, "connection {index}");
        held.push(stream);
    }
    let (status, _stream) = ws_handshake(&server, &env.token).await;
    assert_eq!(status, 429, "the fifth identity connection must be refused");

    drop(held);
    let _stream = wait_for_ws_slot(&server, &env.token).await;
}

#[tokio::test]
async fn websocket_connections_are_bounded_per_ip() {
    let env = file_env().await;
    let server = start_ws_server(&env).await;
    let mut tokens = vec![env.token.clone()];
    for index in 0..4 {
        let party = Party::new(&format!("WS Peer {index}"), env.state.server_id());
        let token = format!("ws-ip-token-{index}");
        install_member(&env, &party, &token);
        tokens.push(token);
    }

    let mut held = Vec::new();
    for token in tokens.iter().take(4) {
        for _ in 0..4 {
            let (status, stream) = ws_handshake(&server, token).await;
            assert_eq!(status, 101);
            held.push(stream);
        }
    }
    // A fifth identity from 127.0.0.1 has no per-identity history but the
    // address already owns sixteen sockets.
    let (status, _stream) = ws_handshake(&server, &tokens[4]).await;
    assert_eq!(
        status, 429,
        "the seventeenth peer connection must be refused"
    );
    drop(held);
}

#[cfg(unix)]
#[tokio::test]
async fn websocket_connections_are_bounded_globally() {
    let env = file_env().await;
    let server = start_unix_ws_server(&env).await;
    let mut tokens = Vec::with_capacity(257);
    for index in 0..257 {
        let party = Party::new(&format!("WS Identity {index}"), env.state.server_id());
        let token = format!("ws-global-token-{index}");
        install_member(&env, &party, &token);
        tokens.push(token);
    }

    let mut held = Vec::with_capacity(1024);
    for token in tokens.iter().take(256) {
        for _ in 0..4 {
            let (status, stream) = unix_ws_handshake(&server, token).await;
            assert_eq!(
                status, 101,
                "the global budget should admit 1024 connections"
            );
            held.push(stream);
        }
    }
    let (status, _stream) = unix_ws_handshake(&server, &tokens[256]).await;
    assert_eq!(
        status, 503,
        "the 1025th connection must be refused by the global cap"
    );
    drop(held);

    for _ in 0..40 {
        let (status, _stream) = unix_ws_handshake(&server, &tokens[0]).await;
        if status == 101 {
            return;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    panic!("dropping sockets did not release a global slot");
}

async fn create_group(env: &TestEnv, name: &str) -> GroupId {
    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        name,
        0,
        vec![GroupMember::new(
            env.party.identity.syna_id(),
            GroupRole::Owner,
            created_at,
        )],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership
        .sign(&env.party.identity)
        .expect("signed group state");
    let mut event = GroupEvent::create(group_id, name, env.party.identity.syna_id(), created_at)
        .expect("group create event");
    event
        .sign(&env.party.identity)
        .expect("signed create event");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("group state bytes")),
        "event": encode_b64(&event.to_bytes().expect("group event bytes")),
    });
    let (status, response) = call(
        &env.state,
        request("POST", "/v1/groups", Some(&env.token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");
    group_id
}

async fn post_group_message(env: &TestEnv, group_id: GroupId, text: &[u8]) -> (StatusCode, Value) {
    call(
        &env.state,
        request(
            "POST",
            format!("/v1/groups/{}/messages", group_id.to_hex()),
            Some(&env.token),
            Some(&json!({"ciphertext": encode_b64(text), "epoch": 0})),
        ),
    )
    .await
}

#[tokio::test]
async fn group_log_quota_exhaustion_returns_documented_status() {
    let env = file_env().await;
    let group_id = create_group(&env, "Quota Team").await;
    let group_hex = group_id.to_hex();
    let connection = connection(&env);

    // One real append gives the test the per-relay sender tag without needing
    // the key; the quota rows are then forced to their caps directly.
    let (status, response) = post_group_message(&env, group_id, b"seed").await;
    assert_eq!(
        status,
        StatusCode::OK,
        "seed group message failed: {response}"
    );
    let sender_tag: String = connection
        .query_row(
            "SELECT sender_tag FROM group_messages WHERE group_id = ?1
             ORDER BY seq DESC LIMIT 1",
            rusqlite::params![group_hex],
            |row| row.get(0),
        )
        .expect("read sender tag");

    // Sit exactly at the aggregate byte cap; the next append is refused before
    // the insert, with the documented 409.
    connection
        .execute(
            "INSERT INTO group_log_usage (group_id, rows, bytes) VALUES (?1, 0, ?2)
             ON CONFLICT(group_id) DO UPDATE SET bytes = excluded.bytes",
            rusqlite::params![group_hex, 256_i64 * 1024 * 1024],
        )
        .expect("fill group log usage");
    let (status, response) = post_group_message(&env, group_id, b"one more").await;
    assert_eq!(status, StatusCode::CONFLICT, "{response}");
    assert_eq!(response["code"], "group_log_full");

    // Reset the aggregate and sit at the per-sender row share instead.
    connection
        .execute(
            "UPDATE group_log_usage SET bytes = 0 WHERE group_id = ?1",
            rusqlite::params![group_hex],
        )
        .expect("reset group log usage");
    connection
        .execute(
            "INSERT INTO group_log_sender_usage (group_id, sender_tag, rows, bytes)
             VALUES (?1, ?2, 5000, 0)
             ON CONFLICT(group_id, sender_tag) DO UPDATE SET rows = excluded.rows",
            rusqlite::params![group_hex, sender_tag],
        )
        .expect("fill sender usage");
    let (status, response) = post_group_message(&env, group_id, b"one more").await;
    assert_eq!(status, StatusCode::CONFLICT, "{response}");
    assert_eq!(response["code"], "group_sender_quota");
}
