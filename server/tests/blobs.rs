//! Encrypted blob store integration tests.
//!
//! These drive the Axum router in-process and cover reservation, upload,
//! recipient grants, authorization, size validation, and quota enforcement.

use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::{Body, Bytes};
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use futures_util::StreamExt;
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
use tokio::sync::mpsc;
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const MAX_BLOB_BYTES: u64 = 100 * 1024 * 1024;
const MAX_LEGACY_BLOB_BYTES: u64 = 16 * 1024 * 1024;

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
    _blobs: TempDir,
    _avatars: TempDir,
    _db: TempDir,
    db_path: std::path::PathBuf,
    state: Arc<AppState>,
    alice: Party,
    bob: Party,
    alice_token: String,
    bob_token: String,
}

async fn test_server() -> TestServer {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let db = tempfile::tempdir().expect("temporary database directory");
    let db_path = db.path().join("syna.db");
    let state = Arc::new(
        AppState::new_with_dirs(
            db_path.to_str().expect("utf-8 database path"),
            None,
            blobs.path(),
            avatars.path(),
        )
        .expect("file-backed server"),
    );
    let server_id = state.server_id();
    let alice = Party::new("Alice", server_id);
    let bob = Party::new("Bob", server_id);

    admit(&state, "/v1/setup", &alice, state.setup_code()).await;

    let alice_nonce = challenge(&state).await;
    let bob_nonce = challenge(&state).await;
    let alice_token = authenticate(&state, &alice, alice_nonce, [0x11; 32]).await;
    let invite = create_invite(&state, &alice_token).await;
    admit(
        &state,
        "/v1/invites/redeem",
        &bob,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    let bob_token = authenticate(&state, &bob, bob_nonce, [0x22; 32]).await;

    TestServer {
        _blobs: blobs,
        _avatars: avatars,
        _db: db,
        db_path,
        state,
        alice,
        bob,
        alice_token,
        bob_token,
    }
}

async fn call(
    state: &Arc<AppState>,
    request: Request<Body>,
) -> (StatusCode, Option<String>, Vec<u8>) {
    let response = app(Arc::clone(state))
        .oneshot(request)
        .await
        .expect("router call");
    let status = response.status();
    let content_type = response
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        .map(str::to_owned);
    let bytes = response
        .into_body()
        .collect()
        .await
        .expect("response body")
        .to_bytes()
        .to_vec();
    (status, content_type, bytes)
}

fn json_request(method: &str, uri: String, token: &str, body: &Value) -> Request<Body> {
    Request::builder()
        .method(method)
        .uri(uri)
        .header(header::CONTENT_TYPE, "application/json")
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .body(Body::from(body.to_string()))
        .expect("HTTP request")
}

fn json_body(bytes: &[u8]) -> Value {
    serde_json::from_slice(bytes).expect("JSON response")
}

async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let response = app(Arc::clone(state))
        .oneshot(
            Request::builder()
                .method("GET")
                .uri("/v1/server")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .expect("router call");
    assert_eq!(response.status(), StatusCode::OK);
    let bytes = response.into_body().collect().await.unwrap().to_bytes();
    let info = json_body(&bytes);
    decode_hex(info["nonce"].as_str().expect("nonce"))
}

async fn admit(state: &Arc<AppState>, path: &str, party: &Party, code: &str) -> Value {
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
    let request = Request::builder()
        .method("POST")
        .uri(path)
        .header(header::CONTENT_TYPE, "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    let (status, _, bytes) = call(state, request).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "{path}: {}",
        String::from_utf8_lossy(&bytes)
    );
    json_body(&bytes)
}

async fn create_invite(state: &Arc<AppState>, token: &str) -> Value {
    let request = Request::builder()
        .method("POST")
        .uri("/v1/invites")
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .body(Body::empty())
        .unwrap();
    let (status, _, bytes) = call(state, request).await;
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
    let request = Request::builder()
        .method("POST")
        .uri("/v1/auth")
        .header(header::CONTENT_TYPE, "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    let (status, _, bytes) = call(state, request).await;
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

async fn reserve(state: &Arc<AppState>, token: &str, size: u64) -> (StatusCode, Value) {
    reserve_with_hash(state, token, size, None).await
}

async fn reserve_with_hash(
    state: &Arc<AppState>,
    token: &str,
    size: u64,
    ciphertext_hash: Option<&str>,
) -> (StatusCode, Value) {
    let mut body = json!({ "ciphertext_size": size });
    if let Some(hash) = ciphertext_hash {
        body["ciphertext_hash"] = json!(hash);
    }
    let request = json_request("POST", "/v1/blobs/reserve".to_owned(), token, &body);
    let (status, _, bytes) = call(state, request).await;
    (status, json_body(&bytes))
}

async fn reserve_chunked(
    state: &Arc<AppState>,
    token: &str,
    size: u64,
    chunk_size: u32,
    chunk_count: u32,
) -> (StatusCode, Value) {
    reserve_chunked_with_hash(state, token, size, chunk_size, chunk_count, None).await
}

async fn reserve_chunked_with_hash(
    state: &Arc<AppState>,
    token: &str,
    size: u64,
    chunk_size: u32,
    chunk_count: u32,
    ciphertext_hash: Option<&str>,
) -> (StatusCode, Value) {
    let mut body = json!({
        "ciphertext_size": size,
        "chunk_size": chunk_size,
        "chunk_count": chunk_count,
    });
    if let Some(hash) = ciphertext_hash {
        body["ciphertext_hash"] = json!(hash);
    }
    let request = json_request("POST", "/v1/blobs/reserve".to_owned(), token, &body);
    let (status, _, bytes) = call(state, request).await;
    (status, json_body(&bytes))
}

/// Uploads one chunk using either or both supported upload-token headers.
async fn upload_chunk_with_auth(
    state: &Arc<AppState>,
    blob_id: &str,
    index: u32,
    bytes: &[u8],
    sha256_hex: Option<&str>,
    authorization: Option<&str>,
    token_header: Option<&str>,
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}/chunks/{index}"))
        .header(header::CONTENT_TYPE, "application/octet-stream");
    if let Some(value) = authorization {
        builder = builder.header(header::AUTHORIZATION, value);
    }
    if let Some(value) = token_header {
        builder = builder.header("X-Syna-Upload-Token", value);
    }
    if let Some(value) = sha256_hex {
        builder = builder.header("X-Syna-Chunk-SHA256", value);
    }
    let request = builder.body(Body::from(bytes.to_vec())).unwrap();
    let (status, _, body) = call(state, request).await;
    let value = if body.is_empty() {
        Value::Null
    } else {
        json_body(&body)
    };
    (status, value)
}

async fn upload_chunk(
    state: &Arc<AppState>,
    blob_id: &str,
    upload_token: &str,
    index: u32,
    bytes: &[u8],
) -> (StatusCode, Value) {
    let sha256 = encode_hex(&crypto::sha256(bytes));
    upload_chunk_with_auth(
        state,
        blob_id,
        index,
        bytes,
        Some(&sha256),
        Some(&format!("Blob {upload_token}")),
        Some(upload_token),
    )
    .await
}

async fn blob_status(
    state: &Arc<AppState>,
    blob_id: &str,
    authorization: Option<&str>,
    token_header: Option<&str>,
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("GET")
        .uri(format!("/v1/blobs/{blob_id}/status"));
    if let Some(value) = authorization {
        builder = builder.header(header::AUTHORIZATION, value);
    }
    if let Some(value) = token_header {
        builder = builder.header("X-Syna-Upload-Token", value);
    }
    let request = builder.body(Body::empty()).unwrap();
    let (status, _, body) = call(state, request).await;
    let value = if body.is_empty() {
        Value::Null
    } else {
        json_body(&body)
    };
    (status, value)
}

async fn complete_blob(
    state: &Arc<AppState>,
    blob_id: &str,
    upload_token: &str,
) -> (StatusCode, Value) {
    complete_blob_with_hash(state, blob_id, upload_token, None).await
}

async fn complete_blob_with_hash(
    state: &Arc<AppState>,
    blob_id: &str,
    upload_token: &str,
    ciphertext_hash: Option<&str>,
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("POST")
        .uri(format!("/v1/blobs/{blob_id}/complete"))
        .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
        .header("X-Syna-Upload-Token", upload_token)
        .header(header::CONTENT_TYPE, "application/octet-stream");
    if let Some(hash) = ciphertext_hash {
        builder = builder.header("X-Syna-Ciphertext-SHA256", hash);
    }
    let request = builder.body(Body::from(Vec::new())).unwrap();
    let (status, _, body) = call(state, request).await;
    let value = if body.is_empty() {
        Value::Null
    } else {
        json_body(&body)
    };
    (status, value)
}

/// Sends DELETE with either or both accepted authentication forms.
async fn cancel_blob_request(
    state: &Arc<AppState>,
    blob_id: &str,
    authorization: Option<&str>,
    token_header: Option<&str>,
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("DELETE")
        .uri(format!("/v1/blobs/{blob_id}"));
    if let Some(value) = authorization {
        builder = builder.header(header::AUTHORIZATION, value);
    }
    if let Some(value) = token_header {
        builder = builder.header("X-Syna-Upload-Token", value);
    }
    let request = builder.body(Body::empty()).unwrap();
    let (status, _, body) = call(state, request).await;
    let value = if body.is_empty() {
        Value::Null
    } else {
        json_body(&body)
    };
    (status, value)
}

async fn ranged_download(
    state: &Arc<AppState>,
    token: &str,
    blob_id: &str,
    range: Option<&str>,
) -> (StatusCode, Option<String>, Vec<u8>) {
    let mut builder = Request::builder()
        .method("GET")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(header::AUTHORIZATION, format!("Bearer {token}"));
    if let Some(value) = range {
        builder = builder.header(header::RANGE, value);
    }
    let request = builder.body(Body::empty()).unwrap();
    let response = app(Arc::clone(state))
        .oneshot(request)
        .await
        .expect("router call");
    let status = response.status();
    let content_range = response
        .headers()
        .get(header::CONTENT_RANGE)
        .and_then(|value| value.to_str().ok())
        .map(str::to_owned);
    let bytes = response
        .into_body()
        .collect()
        .await
        .expect("response body")
        .to_bytes()
        .to_vec();
    (status, content_range, bytes)
}

/// Splits ciphertext into the exact chunk lengths the protocol derives from
/// `plaintext_size`.
fn chunked_ciphertext(plaintext_size: u64) -> (Vec<Vec<u8>>, u64) {
    const CHUNK: u64 = 256 * 1024;
    const TAG: u64 = 16;
    let mut chunks = Vec::new();
    let mut remaining = plaintext_size;
    let mut index = 0_u8;
    while remaining > 0 {
        let plaintext = remaining.min(CHUNK);
        let mut chunk = vec![index; (plaintext + TAG) as usize];
        // Make every chunk distinct and deterministic without depending on
        // the encryption crate.
        for (offset, byte) in chunk.iter_mut().enumerate() {
            *byte = index.wrapping_add(offset as u8);
        }
        chunks.push(chunk);
        remaining -= plaintext;
        index = index.wrapping_add(1);
    }
    let total = chunks.iter().map(|chunk| chunk.len() as u64).sum();
    (chunks, total)
}

async fn upload(
    state: &Arc<AppState>,
    blob_id: &str,
    upload_token: &str,
    bytes: &[u8],
) -> (StatusCode, Value) {
    let request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
        .header(header::CONTENT_TYPE, "application/octet-stream")
        .body(Body::from(bytes.to_vec()))
        .unwrap();
    let (status, _, body) = call(state, request).await;
    let value = if body.is_empty() {
        Value::Null
    } else {
        json_body(&body)
    };
    (status, value)
}

async fn grant(
    state: &Arc<AppState>,
    token: &str,
    blob_id: &str,
    recipients: &[String],
) -> (StatusCode, Value) {
    let body = json!({ "recipients": recipients });
    let request = json_request("POST", format!("/v1/blobs/{blob_id}/grants"), token, &body);
    let (status, _, bytes) = call(state, request).await;
    let value = if bytes.is_empty() {
        Value::Null
    } else {
        json_body(&bytes)
    };
    (status, value)
}

async fn download(
    state: &Arc<AppState>,
    token: &str,
    blob_id: &str,
) -> (StatusCode, Option<String>, Vec<u8>) {
    let request = Request::builder()
        .method("GET")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .body(Body::empty())
        .unwrap();
    call(state, request).await
}

#[tokio::test]
async fn reserve_upload_grant_and_recipient_fetch() {
    let server = test_server().await;
    let ciphertext = b"opaque ciphertext for the blob store".to_vec();

    let (status, reserved) =
        reserve(&server.state, &server.alice_token, ciphertext.len() as u64).await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().expect("blob_id").to_owned();
    let upload_token = reserved["upload_token"]
        .as_str()
        .expect("upload_token")
        .to_owned();
    assert_eq!(blob_id.len(), 32);
    assert!(
        blob_id
            .bytes()
            .all(|byte| byte.is_ascii_hexdigit() && !byte.is_ascii_uppercase())
    );
    assert!(
        reserved["expires_at"].as_u64().expect("expires_at") > now_ms(),
        "reservation must not already be expired"
    );

    // A reserved but uncommitted blob is not downloadable or stored on disk.
    let (status, _, _) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    assert!(!server._blobs.path().join(&blob_id).exists());

    let (status, _) = upload(&server.state, &blob_id, &upload_token, &ciphertext).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert!(server._blobs.path().join(&blob_id).is_file());

    // The owner can always read the exact ciphertext.
    let (status, content_type, bytes) =
        download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        content_type.as_deref(),
        Some("application/octet-stream"),
        "blob response must be opaque bytes"
    );
    assert_eq!(bytes, ciphertext);

    // An unregistered grant is not needed for Bob to be denied.
    let (status, _, error) = download(&server.state, &server.bob_token, &blob_id).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(json_body(&error)["code"], "forbidden");

    let recipients = vec![server.bob.id().to_hex()];
    let (status, _) = grant(&server.state, &server.alice_token, &blob_id, &recipients).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, content_type, bytes) = download(&server.state, &server.bob_token, &blob_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(content_type.as_deref(), Some("application/octet-stream"));
    assert_eq!(bytes, ciphertext);

    let blob_dir = server._blobs.path().to_path_buf();
    drop(server);
    assert!(
        !blob_dir.exists(),
        "the test's temporary blob directory must be removed"
    );
}

#[tokio::test]
async fn upload_requires_matching_token_size_and_reservation_state() {
    let server = test_server().await;
    let ciphertext = b"0123456789abcdef".to_vec();
    let (status, reserved) = reserve(&server.state, &server.alice_token, 16).await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();

    let wrong_token = URL_SAFE_NO_PAD.encode([0x5A_u8; 32]);
    let (status, error) = upload(&server.state, &blob_id, &wrong_token, &ciphertext).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{error}");
    assert_eq!(error["code"], "invalid_upload_token");

    let bearer_request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(
            header::AUTHORIZATION,
            format!("Bearer {}", server.alice_token),
        )
        .body(Body::from(ciphertext.clone()))
        .unwrap();
    let (status, _, _) = call(&server.state, bearer_request).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    let (status, error) = upload(&server.state, &blob_id, &upload_token, &ciphertext[..15]).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "size_mismatch");

    let (status, _) = upload(&server.state, &blob_id, &upload_token, &ciphertext).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, error) = upload(&server.state, &blob_id, &upload_token, &ciphertext).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "blob_already_committed");

    let malformed = "not-a-blob-id";
    let (status, _, error) = download(&server.state, &server.alice_token, malformed).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(json_body(&error)["code"], "invalid_blob_id");
}

#[tokio::test]
async fn reserve_enforces_per_blob_limits_and_owner_quota() {
    let server = test_server().await;

    let (status, error) = reserve(&server.state, &server.alice_token, 0).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(error["code"], "invalid_ciphertext_size");

    let (status, error) = reserve(&server.state, &server.alice_token, MAX_BLOB_BYTES + 1).await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);
    assert_eq!(error["code"], "blob_too_large");

    let (status, error) = reserve(
        &server.state,
        &server.alice_token,
        MAX_LEGACY_BLOB_BYTES + 1,
    )
    .await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);
    assert_eq!(error["code"], "chunked_upload_required");

    // Ten 100 MiB chunked reservations consume 1000 MiB of the 1024 MiB quota.
    let chunk_count = 400;
    for _ in 0..10 {
        let (status, body) = reserve_chunked(
            &server.state,
            &server.alice_token,
            MAX_BLOB_BYTES,
            256 * 1024,
            chunk_count,
        )
        .await;
        assert_eq!(status, StatusCode::OK, "{body}");
    }

    let (status, error) = reserve_chunked(
        &server.state,
        &server.alice_token,
        MAX_BLOB_BYTES,
        256 * 1024,
        chunk_count,
    )
    .await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);
    assert_eq!(error["code"], "quota_exceeded");

    // A different owner has an independent quota.
    let (status, body) = reserve_chunked(
        &server.state,
        &server.bob_token,
        MAX_BLOB_BYTES,
        256 * 1024,
        chunk_count,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
}

#[tokio::test]
async fn grants_validate_ownership_recipients_and_commit_state() {
    let server = test_server().await;
    let (status, reserved) = reserve(&server.state, &server.alice_token, 4).await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();

    let recipients = vec![server.bob.id().to_hex()];
    let (status, error) = grant(&server.state, &server.alice_token, &blob_id, &recipients).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "blob_not_committed");

    let (status, _) = upload(&server.state, &blob_id, &upload_token, b"data").await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, error) = grant(
        &server.state,
        &server.bob_token,
        &blob_id,
        &[server.alice.id().to_hex()],
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{error}");

    let unknown = SynaId::from_bytes([0xEE; 16]).to_hex();
    let (status, error) = grant(
        &server.state,
        &server.alice_token,
        &blob_id,
        &[server.bob.id().to_hex(), unknown],
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND, "{error}");
    assert_eq!(error["code"], "unknown_recipient");

    let duplicate = vec![server.bob.id().to_hex(), server.bob.id().to_hex()];
    let (status, error) = grant(&server.state, &server.alice_token, &blob_id, &duplicate).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "duplicate_recipient");
}

#[tokio::test]
async fn chunked_upload_status_complete_and_ranged_download() {
    let server = test_server().await;
    let (chunks, ciphertext_size) = chunked_ciphertext(600_000);
    assert_eq!(chunks.len(), 3);

    let (status, reserved) = reserve_chunked(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        chunks.len() as u32,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().expect("blob_id").to_owned();
    let upload_token = reserved["upload_token"]
        .as_str()
        .expect("upload_token")
        .to_owned();

    let (status, state) = blob_status(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["ciphertext_size"], ciphertext_size);
    assert_eq!(state["chunk_size"], 256 * 1024);
    assert_eq!(state["chunk_count"], 3);
    assert_eq!(state["received_chunks"], json!([]));
    assert_eq!(state["complete"], false);

    // Upload out of order and exercise each accepted auth form.
    let sha0 = encode_hex(&crypto::sha256(&chunks[0]));
    let (status, error) = upload_chunk_with_auth(
        &server.state,
        &blob_id,
        0,
        &chunks[0],
        Some(&sha0),
        None,
        Some(&upload_token),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");

    let sha1 = encode_hex(&crypto::sha256(&chunks[1]));
    let (status, error) = upload_chunk_with_auth(
        &server.state,
        &blob_id,
        1,
        &chunks[1],
        Some(&sha1),
        Some(&format!("Blob {upload_token}")),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");

    let (status, state) = blob_status(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["received_chunks"], json!([0, 1]));
    assert_eq!(state["complete"], false);

    // Owner bearer auth is also accepted for status.
    let (status, state) = blob_status(
        &server.state,
        &blob_id,
        Some(&format!("Bearer {}", server.alice_token)),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["received_chunks"], json!([0, 1]));

    let wrong_token = URL_SAFE_NO_PAD.encode([0x5A_u8; 32]);
    let (status, error) = blob_status(&server.state, &blob_id, None, Some(&wrong_token)).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{error}");
    assert_eq!(error["code"], "invalid_upload_token");
    let (status, error) = blob_status(
        &server.state,
        &blob_id,
        Some(&format!("Blob {upload_token}")),
        Some(&wrong_token),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{error}");
    assert_eq!(error["code"], "invalid_upload_token");
    let (status, error) = blob_status(
        &server.state,
        &blob_id,
        Some(&format!("Bearer {}", server.bob_token)),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{error}");

    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 2, &chunks[2]).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, state) = blob_status(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["received_chunks"], json!([0, 1, 2]));

    // Nothing is downloadable before completion.
    let (status, _, _) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, state) = blob_status(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["complete"], true);
    assert_eq!(state["state"], "committed");
    assert_eq!(state["received_chunks"], json!([0, 1, 2]));

    // Completion is idempotent, but chunk writes are refused afterwards.
    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, &chunks[0]).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "blob_already_committed");

    assert!(server._blobs.path().join(&blob_id).is_file());
    assert!(
        !server
            ._blobs
            .path()
            .join(format!("{blob_id}.part"))
            .exists(),
        "completed upload must remove partial chunk files"
    );
    let expected: Vec<u8> = chunks.concat();
    assert_eq!(expected.len() as u64, ciphertext_size);

    // Bob has no grant yet.
    let (status, _, _) = ranged_download(&server.state, &server.bob_token, &blob_id, None).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    let recipients = vec![server.bob.id().to_hex()];
    let (status, _) = grant(&server.state, &server.alice_token, &blob_id, &recipients).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, content_range, bytes) =
        ranged_download(&server.state, &server.alice_token, &blob_id, None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(content_range, None);
    assert_eq!(bytes, expected);

    let (status, content_range, bytes) = ranged_download(
        &server.state,
        &server.alice_token,
        &blob_id,
        Some("bytes=0-"),
    )
    .await;
    assert_eq!(status, StatusCode::PARTIAL_CONTENT);
    assert_eq!(
        content_range.as_deref(),
        Some(format!("bytes 0-{}/{ciphertext_size}", ciphertext_size - 1).as_str())
    );
    assert_eq!(bytes, expected);

    let offset = 262_160_u64;
    let (status, content_range, bytes) = ranged_download(
        &server.state,
        &server.bob_token,
        &blob_id,
        Some(&format!("bytes={offset}-")),
    )
    .await;
    assert_eq!(status, StatusCode::PARTIAL_CONTENT);
    assert_eq!(
        content_range.as_deref(),
        Some(format!("bytes {offset}-{}/{ciphertext_size}", ciphertext_size - 1).as_str())
    );
    assert_eq!(bytes, expected[offset as usize..]);

    let (status, content_range, bytes) = ranged_download(
        &server.state,
        &server.alice_token,
        &blob_id,
        Some("bytes=10-19"),
    )
    .await;
    assert_eq!(status, StatusCode::PARTIAL_CONTENT);
    assert_eq!(
        content_range.as_deref(),
        Some(format!("bytes 10-19/{ciphertext_size}").as_str())
    );
    assert_eq!(bytes, expected[10..20]);

    let (status, content_range, bytes) = ranged_download(
        &server.state,
        &server.alice_token,
        &blob_id,
        Some("bytes=-10"),
    )
    .await;
    assert_eq!(status, StatusCode::PARTIAL_CONTENT);
    assert_eq!(
        content_range.as_deref(),
        Some(
            format!(
                "bytes {}-{}/{ciphertext_size}",
                ciphertext_size - 10,
                ciphertext_size - 1
            )
            .as_str()
        )
    );
    assert_eq!(bytes, expected[expected.len() - 10..]);

    for invalid in [
        format!("bytes={ciphertext_size}-"),
        "bytes=abc".to_owned(),
        "bytes=5-3".to_owned(),
        "bytes=0-1,3-4".to_owned(),
    ] {
        let (status, content_range, body) =
            ranged_download(&server.state, &server.alice_token, &blob_id, Some(&invalid)).await;
        assert_eq!(status, StatusCode::RANGE_NOT_SATISFIABLE, "{invalid}");
        assert_eq!(
            content_range.as_deref(),
            Some(format!("bytes */{ciphertext_size}").as_str())
        );
        assert_eq!(json_body(&body)["code"], "invalid_range");
    }
}

#[tokio::test]
async fn chunk_upload_is_idempotent_and_rejects_bad_chunks() {
    let server = test_server().await;
    let (chunks, ciphertext_size) = chunked_ciphertext(300_000);
    assert_eq!(chunks.len(), 2);
    let (status, reserved) = reserve_chunked(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        chunks.len() as u32,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();

    // Same bytes at the same index are idempotent.
    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, &chunks[0]).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, &chunks[0]).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");

    let other_token = URL_SAFE_NO_PAD.encode([0x5B_u8; 32]);
    let sha_for_mismatch = encode_hex(&crypto::sha256(&chunks[1]));
    let (status, error) = upload_chunk_with_auth(
        &server.state,
        &blob_id,
        1,
        &chunks[1],
        Some(&sha_for_mismatch),
        Some(&format!("Blob {upload_token}")),
        Some(&other_token),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{error}");
    assert_eq!(error["code"], "invalid_upload_token");

    // Same index with different bytes conflicts.
    let mut different = chunks[0].clone();
    different[0] ^= 0xFF;
    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, &different).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "chunk_conflict");

    let sha = encode_hex(&crypto::sha256(&chunks[1]));
    let (status, error) = upload_chunk_with_auth(
        &server.state,
        &blob_id,
        1,
        &chunks[1],
        None,
        Some(&format!("Blob {upload_token}")),
        Some(&upload_token),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "invalid_request");

    let (status, error) = upload_chunk_with_auth(
        &server.state,
        &blob_id,
        1,
        &chunks[1],
        Some(&sha.to_uppercase()),
        Some(&format!("Blob {upload_token}")),
        Some(&upload_token),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "invalid_chunk_sha256");

    let wrong_sha = encode_hex(&[0xAA_u8; 32]);
    let (status, error) = upload_chunk_with_auth(
        &server.state,
        &blob_id,
        1,
        &chunks[1],
        Some(&wrong_sha),
        Some(&format!("Blob {upload_token}")),
        Some(&upload_token),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "chunk_sha256_mismatch");

    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 2, &chunks[1]).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "invalid_chunk_index");

    let (status, error) = upload_chunk(
        &server.state,
        &blob_id,
        &upload_token,
        1,
        &chunks[1][..chunks[1].len() - 1],
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "chunk_size_mismatch");

    // The HTTP body limit rejects an oversized chunk before the handler.
    let oversized = vec![0_u8; 256 * 1024 + 16 + 1];
    let request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}/chunks/0"))
        .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
        .header(
            "X-Syna-Chunk-SHA256",
            encode_hex(&crypto::sha256(&oversized)),
        )
        .body(Body::from(oversized))
        .unwrap();
    let (status, _, _) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);

    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, &different).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");

    // A non-received chunk blocks completion.
    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "missing_chunks");
    assert!(
        error["message"]
            .as_str()
            .expect("message")
            .contains("chunk(s): 1")
    );

    // Reject a legacy full PUT once chunks exist.
    let full: Vec<u8> = chunks.concat();
    let request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
        .body(Body::from(full))
        .unwrap();
    let (status, _, body) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::CONFLICT);
    assert_eq!(json_body(&body)["code"], "chunked_upload_in_progress");

    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 1, &chunks[1]).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");

    // The conflicting duplicate never overwrote the accepted first chunk.
    let (status, _, bytes) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(bytes, chunks.concat());
}

#[tokio::test]
async fn legacy_put_still_completes_and_cannot_be_mixed_with_chunks() {
    let server = test_server().await;

    // A legacy reservation has no chunk metadata and takes one PUT.
    let (status, reserved) = reserve(&server.state, &server.alice_token, 4).await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();

    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, b"data").await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "chunked_upload_not_reserved");

    let (status, error) = upload(&server.state, &blob_id, &upload_token, b"data").await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, state) = blob_status(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["complete"], true);
    assert_eq!(state["chunk_count"], 0);
    assert_eq!(state["received_chunks"], json!([]));
    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");

    // A chunked reservation can still use one legacy PUT while no chunk has
    // been stored; once a chunk exists the legacy path is refused above.
    let (chunks, ciphertext_size) = chunked_ciphertext(100_000);
    let (status, reserved) = reserve_chunked(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        1,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let chunked_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let chunked_token = reserved["upload_token"].as_str().unwrap().to_owned();
    let (status, error) =
        upload(&server.state, &chunked_id, &chunked_token, &chunks.concat()).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, error) = complete_blob(&server.state, &chunked_id, &chunked_token).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
}

#[tokio::test]
async fn reservation_validates_chunk_metadata() {
    let server = test_server().await;
    let full = 256 * 1024 + 16;

    let body = json!({ "ciphertext_size": full, "chunk_size": 256 * 1024 });
    let request = json_request(
        "POST",
        "/v1/blobs/reserve".to_owned(),
        &server.alice_token,
        &body,
    );
    let (status, _, bytes) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(json_body(&bytes)["code"], "invalid_chunk_metadata");

    let (status, error) = reserve_chunked(&server.state, &server.alice_token, full, 1024, 1).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "invalid_chunk_size");

    let (status, error) =
        reserve_chunked(&server.state, &server.alice_token, full, 256 * 1024, 0).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "invalid_chunk_count");

    let (status, error) =
        reserve_chunked(&server.state, &server.alice_token, full, 256 * 1024, 2).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "invalid_chunk_count");

    let (status, error) =
        reserve_chunked(&server.state, &server.alice_token, 1, 256 * 1024, 1).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "invalid_chunk_count");

    let (status, error) = reserve_chunked_with_hash(
        &server.state,
        &server.alice_token,
        full,
        256 * 1024,
        1,
        Some("not-a-hash"),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{error}");
    assert_eq!(error["code"], "invalid_ciphertext_hash");
}

#[tokio::test]
async fn legacy_put_streams_body_frames_without_buffering() {
    let server = test_server().await;
    let ciphertext = (0..300_000)
        .map(|value| (value % 251) as u8)
        .collect::<Vec<_>>();
    let (status, reserved) =
        reserve(&server.state, &server.alice_token, ciphertext.len() as u64).await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();

    let frames = ciphertext
        .chunks(64 * 1024)
        .map(|frame| Ok::<_, std::io::Error>(Bytes::copy_from_slice(frame)))
        .collect::<Vec<_>>();
    let request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
        .header(header::CONTENT_TYPE, "application/octet-stream")
        .body(Body::from_stream(futures_util::stream::iter(frames)))
        .unwrap();
    let (status, _, body) = call(&server.state, request).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "{}",
        String::from_utf8_lossy(&body)
    );

    let (status, _, stored) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(stored, ciphertext);
    for entry in std::fs::read_dir(server._blobs.path()).expect("blob directory") {
        let name = entry.expect("blob entry").file_name();
        let name = name.to_string_lossy();
        assert!(
            !name.starts_with('.') && !name.ends_with(".tmp"),
            "streamed upload left temporary file {name}"
        );
    }
}

#[tokio::test]
async fn legacy_put_verifies_whole_ciphertext_hash() {
    let server = test_server().await;
    let ciphertext = b"hash checked legacy ciphertext";
    let digest = crypto::sha256(ciphertext);
    let hash = encode_hex(&digest);

    let (status, reserved) = reserve_with_hash(
        &server.state,
        &server.alice_token,
        ciphertext.len() as u64,
        Some(&hash),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();
    let (status, error) = upload(&server.state, &blob_id, &upload_token, ciphertext).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, _, stored) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(stored, ciphertext);

    let (status, reserved) = reserve_with_hash(
        &server.state,
        &server.alice_token,
        ciphertext.len() as u64,
        Some(&encode_hex(&[0x33_u8; 32])),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let wrong_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let wrong_token = reserved["upload_token"].as_str().unwrap().to_owned();
    let (status, error) = upload(&server.state, &wrong_id, &wrong_token, ciphertext).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "ciphertext_hash_mismatch");
    assert!(!server._blobs.path().join(&wrong_id).exists());
}

#[tokio::test]
async fn legacy_put_rejects_oversized_streams_after_bounded_reads() {
    let server = test_server().await;
    let (status, reserved) = reserve(&server.state, &server.alice_token, 10).await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();

    let polls = Arc::new(AtomicUsize::new(0));
    let counter = Arc::clone(&polls);
    let body = Body::from_stream(
        futures_util::stream::repeat_with(|| {
            Ok::<_, std::io::Error>(Bytes::from_static(&[0x5A; 64 * 1024]))
        })
        .inspect(move |_| {
            counter.fetch_add(1, Ordering::SeqCst);
        }),
    );
    let request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
        .body(body)
        .unwrap();
    let (status, _, response) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(json_body(&response)["code"], "size_mismatch");
    assert!(
        polls.load(Ordering::SeqCst) <= 2,
        "an oversized body must be rejected without draining the stream"
    );
    assert!(!server._blobs.path().join(&blob_id).exists());
    for entry in std::fs::read_dir(server._blobs.path()).expect("blob directory") {
        let name = entry.expect("blob entry").file_name();
        let name = name.to_string_lossy();
        assert!(!name.ends_with(".tmp"), "oversized upload left {name}");
    }

    // A declared length that cannot match the reservation fails before reading.
    let request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{blob_id}"))
        .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
        .header(header::CONTENT_LENGTH, "104857600")
        .body(Body::empty())
        .unwrap();
    let (status, _, response) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(json_body(&response)["code"], "size_mismatch");

    // A large chunked reservation still cannot take the legacy path.
    let large = MAX_LEGACY_BLOB_BYTES + 1;
    let (status, reserved) =
        reserve_chunked(&server.state, &server.alice_token, large, 256 * 1024, 64).await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let large_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let large_token = reserved["upload_token"].as_str().unwrap().to_owned();
    let request = Request::builder()
        .method("PUT")
        .uri(format!("/v1/blobs/{large_id}"))
        .header(header::AUTHORIZATION, format!("Blob {large_token}"))
        .body(Body::empty())
        .unwrap();
    let (status, _, response) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);
    assert_eq!(json_body(&response)["code"], "chunked_upload_required");
}

#[tokio::test]
async fn blob_upload_rate_limit_is_per_identity_and_shared() {
    let server = test_server().await;
    let (status, legacy) = reserve(&server.state, &server.alice_token, 1).await;
    assert_eq!(status, StatusCode::OK, "{legacy}");
    let legacy_id = legacy["blob_id"].as_str().unwrap().to_owned();
    let legacy_token = legacy["upload_token"].as_str().unwrap().to_owned();

    let mut limited = false;
    for _ in 0..900 {
        let (status, body) = reserve(&server.state, &server.alice_token, 1).await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            assert_eq!(body["code"], "rate_limited");
            limited = true;
            break;
        }
        assert_eq!(status, StatusCode::OK, "{body}");
    }
    assert!(limited, "a sustained reserve burst must be rate limited");

    // Legacy upload and complete share the reservation bucket.
    let (status, error) = upload(&server.state, &legacy_id, &legacy_token, b"x").await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{error}");
    assert_eq!(error["code"], "rate_limited");
    let (status, error) = complete_blob(&server.state, &legacy_id, &legacy_token).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{error}");
    assert_eq!(error["code"], "rate_limited");

    let (status, body) = reserve(&server.state, &server.bob_token, 1).await;
    assert_eq!(status, StatusCode::OK, "{body}");
}

#[tokio::test]
async fn concurrent_legacy_uploads_are_bounded_per_identity() {
    let server = test_server().await;
    let mut targets = Vec::new();
    for _ in 0..3 {
        let (status, reserved) = reserve(&server.state, &server.alice_token, 4).await;
        assert_eq!(status, StatusCode::OK, "{reserved}");
        targets.push((
            reserved["blob_id"].as_str().unwrap().to_owned(),
            reserved["upload_token"].as_str().unwrap().to_owned(),
        ));
    }
    let third = targets.pop().expect("third reservation");

    let (started_tx, mut started_rx) = mpsc::unbounded_channel::<()>();
    let mut senders = Vec::new();
    let mut handles = Vec::new();
    for (blob_id, upload_token) in targets {
        let (sender, receiver) = mpsc::unbounded_channel::<Result<Bytes, std::io::Error>>();
        sender
            .send(Ok(Bytes::from_static(b"a")))
            .expect("queue first body frame");
        senders.push(sender);
        let started = started_tx.clone();
        let stream = futures_util::stream::unfold(
            (receiver, Some(started)),
            |(mut receiver, mut started)| async move {
                let item = receiver.recv().await?;
                if let Some(started) = started.take() {
                    let _ = started.send(());
                }
                Some((item, (receiver, started)))
            },
        );
        let state = Arc::clone(&server.state);
        handles.push(tokio::spawn(async move {
            let request = Request::builder()
                .method("PUT")
                .uri(format!("/v1/blobs/{blob_id}"))
                .header(header::AUTHORIZATION, format!("Blob {upload_token}"))
                .body(Body::from_stream(stream))
                .unwrap();
            call(&state, request).await
        }));
    }
    for _ in 0..2 {
        // Generous bound: the workspace runs test binaries in parallel and a
        // loaded host can take seconds to poll the first body frame. The
        // assertion is that the upload starts at all.
        tokio::time::timeout(Duration::from_secs(120), started_rx.recv())
            .await
            .expect("upload starts")
            .expect("upload started");
    }

    let (status, error) = upload(&server.state, &third.0, &third.1, b"data").await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{error}");
    assert_eq!(error["code"], "busy");

    for sender in senders {
        sender
            .send(Ok(Bytes::from_static(b"bcd")))
            .expect("finish body");
    }
    for handle in handles {
        let (status, _, body) = handle.await.expect("upload task");
        assert_eq!(
            status,
            StatusCode::NO_CONTENT,
            "{}",
            String::from_utf8_lossy(&body)
        );
    }
}

#[tokio::test]
async fn complete_rehashes_chunk_files_and_allows_repair() {
    let server = test_server().await;
    let (chunks, ciphertext_size) = chunked_ciphertext(300_000);
    let expected = chunks.concat();
    let (status, reserved) = reserve_chunked(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        chunks.len() as u32,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();
    for (index, chunk) in chunks.iter().enumerate() {
        let (status, error) =
            upload_chunk(&server.state, &blob_id, &upload_token, index as u32, chunk).await;
        assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    }

    let part_dir = server._blobs.path().join(format!("{blob_id}.part"));
    let mut corrupted = std::fs::read(part_dir.join("0")).expect("chunk 0");
    corrupted[0] ^= 0xFF;
    std::fs::write(part_dir.join("0"), &corrupted).expect("corrupt chunk 0 in place");

    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "chunk_data_mismatch");
    assert!(
        !server._blobs.path().join(&blob_id).is_file(),
        "a hash mismatch must not commit a blob"
    );
    let (status, state) = blob_status(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["received_chunks"], json!([1]));

    // Re-uploading the damaged index repairs the upload.
    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, &chunks[0]).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, _, stored) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(stored, expected);
}

#[tokio::test]
async fn idempotent_chunk_put_repairs_missing_and_corrupted_files() {
    let server = test_server().await;
    let (chunks, ciphertext_size) = chunked_ciphertext(300_000);
    let expected = chunks.concat();
    let (status, reserved) = reserve_chunked(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        chunks.len() as u32,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();
    for (index, chunk) in chunks.iter().enumerate() {
        let (status, error) =
            upload_chunk(&server.state, &blob_id, &upload_token, index as u32, chunk).await;
        assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    }

    let part_dir = server._blobs.path().join(format!("{blob_id}.part"));
    let mut corrupted = std::fs::read(part_dir.join("0")).expect("chunk 0");
    corrupted[0] ^= 0x01;
    std::fs::write(part_dir.join("0"), &corrupted).expect("corrupt chunk 0");
    std::fs::remove_file(part_dir.join("1")).expect("remove chunk 1");

    for (index, chunk) in chunks.iter().enumerate() {
        let (status, error) =
            upload_chunk(&server.state, &blob_id, &upload_token, index as u32, chunk).await;
        assert_eq!(
            status,
            StatusCode::NO_CONTENT,
            "idempotent repair failed: {error}"
        );
    }
    assert_eq!(
        std::fs::read(part_dir.join("0")).expect("repaired chunk 0"),
        chunks[0]
    );
    assert_eq!(
        std::fs::read(part_dir.join("1")).expect("repaired chunk 1"),
        chunks[1]
    );

    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, _, stored) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(stored, expected);
}

#[tokio::test]
async fn whole_ciphertext_hash_is_persisted_and_verified() {
    let server = test_server().await;
    let (chunks, ciphertext_size) = chunked_ciphertext(300_000);
    let expected = chunks.concat();
    let expected_digest = crypto::sha256(&expected);
    let expected_hash = encode_hex(&expected_digest);
    let wrong_hash = encode_hex(&[0x7A_u8; 32]);

    let (status, reserved) = reserve_chunked_with_hash(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        chunks.len() as u32,
        Some(&expected_hash),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();
    for (index, chunk) in chunks.iter().enumerate() {
        let (status, error) =
            upload_chunk(&server.state, &blob_id, &upload_token, index as u32, chunk).await;
        assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    }
    let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, _, stored) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(stored, expected);

    let connection = rusqlite::Connection::open(&server.db_path).expect("open test database");
    let persisted: Vec<u8> = connection
        .query_row(
            "SELECT ciphertext_sha256 FROM blobs WHERE id = ?1",
            rusqlite::params![&blob_id],
            |row| row.get(0),
        )
        .expect("persisted ciphertext hash");
    assert_eq!(persisted, expected_digest.to_vec());

    // A wrong reservation hash fails completion and clears the chunks so the
    // uploader can start over.
    let (status, reserved) = reserve_chunked_with_hash(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        chunks.len() as u32,
        Some(&wrong_hash),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let wrong_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let wrong_token = reserved["upload_token"].as_str().unwrap().to_owned();
    for (index, chunk) in chunks.iter().enumerate() {
        let (status, error) =
            upload_chunk(&server.state, &wrong_id, &wrong_token, index as u32, chunk).await;
        assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    }
    let (status, error) = complete_blob(&server.state, &wrong_id, &wrong_token).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "ciphertext_hash_mismatch");
    assert!(!server._blobs.path().join(&wrong_id).is_file());
    let (status, state) = blob_status(&server.state, &wrong_id, None, Some(&wrong_token)).await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["received_chunks"], json!([]));

    // A hash supplied only at completion is verified too; a wrong value keeps
    // the verified chunks so the caller can retry with the right hash.
    let (status, reserved) = reserve_chunked(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        chunks.len() as u32,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let header_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let header_token = reserved["upload_token"].as_str().unwrap().to_owned();
    for (index, chunk) in chunks.iter().enumerate() {
        let (status, error) = upload_chunk(
            &server.state,
            &header_id,
            &header_token,
            index as u32,
            chunk,
        )
        .await;
        assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    }
    let (status, error) =
        complete_blob_with_hash(&server.state, &header_id, &header_token, Some(&wrong_hash)).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "ciphertext_hash_mismatch");
    let (status, state) = blob_status(&server.state, &header_id, None, Some(&header_token)).await;
    assert_eq!(status, StatusCode::OK, "{state}");
    assert_eq!(state["received_chunks"], json!([0, 1]));

    let (status, error) = complete_blob_with_hash(
        &server.state,
        &header_id,
        &header_token,
        Some(&expected_hash),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, _, stored) = download(&server.state, &server.alice_token, &header_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(stored, expected);
}

#[tokio::test]
async fn expired_reservation_removes_partial_chunks() {
    let server = test_server().await;
    let (chunks, ciphertext_size) = chunked_ciphertext(300_000);
    let (status, reserved) = reserve_chunked(
        &server.state,
        &server.alice_token,
        ciphertext_size,
        256 * 1024,
        chunks.len() as u32,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();
    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, &chunks[0]).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let part_dir = server._blobs.path().join(format!("{blob_id}.part"));
    assert!(part_dir.join("0").is_file());

    // Expire the reservation out from under the server, then let the next
    // reservation's lazy sweep remove the row and partial directory.
    {
        let connection = rusqlite::Connection::open(&server.db_path).expect("open test database");
        connection
            .execute(
                "UPDATE blobs SET expires_at = 0 WHERE id = ?1",
                rusqlite::params![blob_id],
            )
            .expect("expire blob");
    }
    let (status, body) = reserve(&server.state, &server.alice_token, 1).await;
    assert_eq!(status, StatusCode::OK, "{body}");

    assert!(!part_dir.exists(), "expiry must remove partial chunk files");
    assert!(!server._blobs.path().join(&blob_id).exists());
    let (status, _) = blob_status(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let connection = rusqlite::Connection::open(&server.db_path).expect("open test database");
    let rows: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM blob_chunks WHERE blob_id = ?1",
            rusqlite::params![blob_id],
            |row| row.get(0),
        )
        .expect("count chunks");
    assert_eq!(rows, 0);
}

#[tokio::test]
async fn cancel_partial_chunked_upload_removes_state_and_releases_quota() {
    let server = test_server().await;
    let mut reservations = Vec::new();
    for _ in 0..10 {
        let (status, reserved) = reserve_chunked(
            &server.state,
            &server.alice_token,
            MAX_BLOB_BYTES,
            256 * 1024,
            400,
        )
        .await;
        assert_eq!(status, StatusCode::OK, "{reserved}");
        reservations.push((
            reserved["blob_id"].as_str().unwrap().to_owned(),
            reserved["upload_token"].as_str().unwrap().to_owned(),
        ));
    }
    let (blob_id, upload_token) = reservations.remove(0);
    let chunk = vec![0x5A_u8; 256 * 1024 + 16];
    let (status, error) = upload_chunk(&server.state, &blob_id, &upload_token, 0, &chunk).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let part_dir = server._blobs.path().join(format!("{blob_id}.part"));
    assert!(part_dir.join("0").is_file());
    // A crash can also leave a legacy stream temporary file in the root.
    let temp_path = server
        ._blobs
        .path()
        .join(format!(".{blob_id}.deadbeef.tmp"));
    std::fs::write(&temp_path, b"interrupted legacy upload").expect("temporary file");

    let (status, body) = cancel_blob_request(
        &server.state,
        &blob_id,
        Some(&format!("Blob {upload_token}")),
        Some(&upload_token),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");

    assert!(!part_dir.exists(), "cancel must remove the chunk directory");
    assert!(
        !server._blobs.path().join(&blob_id).exists(),
        "cancel must remove the final blob file"
    );
    assert!(!temp_path.exists(), "cancel must remove stream temp files");

    let (status, _) = blob_status(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _, _) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, error) = upload(&server.state, &blob_id, &upload_token, &chunk).await;
    assert_eq!(status, StatusCode::NOT_FOUND, "{error}");

    let connection = rusqlite::Connection::open(&server.db_path).expect("open test database");
    let blob_rows: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM blobs WHERE id = ?1",
            rusqlite::params![&blob_id],
            |row| row.get(0),
        )
        .expect("count blobs");
    assert_eq!(blob_rows, 0);
    let chunk_rows: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM blob_chunks WHERE blob_id = ?1",
            rusqlite::params![&blob_id],
            |row| row.get(0),
        )
        .expect("count chunks");
    assert_eq!(chunk_rows, 0);

    // The reservation row was the quota charge, so the space is immediately
    // available again without waiting for the seven-day expiry.
    let (status, reserved) = reserve_chunked(
        &server.state,
        &server.alice_token,
        MAX_BLOB_BYTES,
        256 * 1024,
        400,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
}

#[tokio::test]
async fn cancel_is_idempotent_and_never_touches_another_blob() {
    let server = test_server().await;
    let (status, first) = reserve(&server.state, &server.alice_token, 4).await;
    assert_eq!(status, StatusCode::OK, "{first}");
    let first_id = first["blob_id"].as_str().unwrap().to_owned();
    let first_token = first["upload_token"].as_str().unwrap().to_owned();
    let (status, second) = reserve(&server.state, &server.alice_token, 4).await;
    assert_eq!(status, StatusCode::OK, "{second}");
    let second_id = second["blob_id"].as_str().unwrap().to_owned();
    let second_token = second["upload_token"].as_str().unwrap().to_owned();

    // Either upload-token header form works; a repeated cancel is 204.
    let (status, _) = cancel_blob_request(
        &server.state,
        &first_id,
        Some(&format!("Blob {first_token}")),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, _) = cancel_blob_request(&server.state, &first_id, None, Some(&first_token)).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, _) = blob_status(&server.state, &first_id, None, Some(&first_token)).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _) = blob_status(&server.state, &second_id, None, Some(&second_token)).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "cancel must not delete another blob"
    );

    let wrong_token = URL_SAFE_NO_PAD.encode([0x5C_u8; 32]);
    let (status, error) =
        cancel_blob_request(&server.state, &second_id, None, Some(&wrong_token)).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{error}");
    assert_eq!(error["code"], "invalid_upload_token");
    let (status, error) = cancel_blob_request(
        &server.state,
        &second_id,
        Some(&format!("Bearer {}", server.bob_token)),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{error}");
    assert_eq!(error["code"], "forbidden");
    let (status, _) = blob_status(&server.state, &second_id, None, Some(&second_token)).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "denied cancels must not mutate the blob"
    );

    // An authenticated caller cancelling an absent blob gets an idempotent 204.
    let absent = "00000000000000000000000000000000";
    let (status, _) = cancel_blob_request(
        &server.state,
        absent,
        Some(&format!("Bearer {}", server.alice_token)),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, _) = cancel_blob_request(&server.state, absent, None, Some(&wrong_token)).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    // The owner bearer token can cancel an uncommitted reservation too.
    let (status, _) = cancel_blob_request(
        &server.state,
        &second_id,
        Some(&format!("Bearer {}", server.alice_token)),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, _) = blob_status(&server.state, &second_id, None, Some(&second_token)).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn cancel_after_completion_respects_upload_tokens_and_grants() {
    let server = test_server().await;
    let (chunks, ciphertext_size) = chunked_ciphertext(100_000);
    let expected = chunks.concat();

    let reserve_one = || async {
        let (status, reserved) = reserve_chunked(
            &server.state,
            &server.alice_token,
            ciphertext_size,
            256 * 1024,
            chunks.len() as u32,
        )
        .await;
        assert_eq!(status, StatusCode::OK, "{reserved}");
        let blob_id = reserved["blob_id"].as_str().unwrap().to_owned();
        let upload_token = reserved["upload_token"].as_str().unwrap().to_owned();
        let (status, error) =
            upload_chunk(&server.state, &blob_id, &upload_token, 0, &chunks[0]).await;
        assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
        let (status, error) = complete_blob(&server.state, &blob_id, &upload_token).await;
        assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
        (blob_id, upload_token)
    };

    // Completed, ungranted: a stale upload token cannot destroy it.
    let (blob_id, upload_token) = reserve_one().await;
    let (status, error) =
        cancel_blob_request(&server.state, &blob_id, None, Some(&upload_token)).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "blob_already_committed");
    assert!(server._blobs.path().join(&blob_id).is_file());

    // The owner may delete a committed blob while no recipient holds a grant.
    let (status, _) = cancel_blob_request(
        &server.state,
        &blob_id,
        Some(&format!("Bearer {}", server.alice_token)),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, _, _) = download(&server.state, &server.alice_token, &blob_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    assert!(!server._blobs.path().join(&blob_id).exists());

    // A completed and granted blob can never be deleted, even by its owner.
    let (granted_id, granted_token) = reserve_one().await;
    let recipients = vec![server.bob.id().to_hex()];
    let (status, _) = grant(&server.state, &server.alice_token, &granted_id, &recipients).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, error) =
        cancel_blob_request(&server.state, &granted_id, None, Some(&granted_token)).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "blob_already_committed");
    let (status, error) = cancel_blob_request(
        &server.state,
        &granted_id,
        Some(&format!("Bearer {}", server.alice_token)),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "blob_granted");
    let (status, _, stored) = download(&server.state, &server.bob_token, &granted_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(stored, expected);
    assert!(server._blobs.path().join(&granted_id).is_file());

    // A legacy single-PUT completion has the same policy.
    let (status, reserved) = reserve(&server.state, &server.alice_token, 4).await;
    assert_eq!(status, StatusCode::OK, "{reserved}");
    let legacy_id = reserved["blob_id"].as_str().unwrap().to_owned();
    let legacy_token = reserved["upload_token"].as_str().unwrap().to_owned();
    let (status, error) = upload(&server.state, &legacy_id, &legacy_token, b"data").await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{error}");
    let (status, error) =
        cancel_blob_request(&server.state, &legacy_id, None, Some(&legacy_token)).await;
    assert_eq!(status, StatusCode::CONFLICT, "{error}");
    assert_eq!(error["code"], "blob_already_committed");
    let (status, _) = cancel_blob_request(
        &server.state,
        &legacy_id,
        Some(&format!("Bearer {}", server.alice_token)),
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
}
