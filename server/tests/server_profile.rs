//! Signed server profile and server avatar integration tests.
//!
//! These exercise the public profile endpoint, owner-only updates, server
//! avatar commit/replacement behavior, and the default profile created on
//! startup.

use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{HeaderMap, Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::server_identity::{ServerIdentity, server_id_from_public};
use syna_core::server_profile::ServerProfile;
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
    token: Option<String>,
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
        Self {
            identity,
            bundle,
            token: None,
        }
    }

    fn token(&self) -> &str {
        self.token.as_deref().expect("party is authenticated")
    }
}

struct TestServer {
    _blobs: TempDir,
    avatars: TempDir,
    state: Arc<AppState>,
    owner: Party,
    member: Party,
}

async fn test_server() -> TestServer {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    let server_id = state.server_id();
    let mut owner = Party::new("Owner", server_id);
    let mut member = Party::new("Member", server_id);

    admit(&state, "/v1/setup", &owner, state.setup_code()).await;
    owner.token = Some(authenticate(&state, &owner, [0x11; 32]).await);
    let invite = create_invite(&state, owner.token()).await;
    admit(
        &state,
        "/v1/invites/redeem",
        &member,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    member.token = Some(authenticate(&state, &member, [0x22; 32]).await);

    TestServer {
        _blobs: blobs,
        avatars,
        state,
        owner,
        member,
    }
}

async fn call(state: &Arc<AppState>, request: Request<Body>) -> (StatusCode, HeaderMap, Vec<u8>) {
    let response = app(Arc::clone(state))
        .oneshot(request)
        .await
        .expect("router call");
    let status = response.status();
    let headers = response.headers().clone();
    let bytes = response
        .into_body()
        .collect()
        .await
        .expect("response body")
        .to_bytes()
        .to_vec();
    (status, headers, bytes)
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
    decode_hex(json_body(&bytes)["nonce"].as_str().expect("nonce"))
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

async fn get_profile(state: &Arc<AppState>) -> (StatusCode, Value) {
    let (status, _, bytes) = call(
        state,
        Request::builder()
            .method("GET")
            .uri("/v1/server/profile")
            .body(Body::empty())
            .unwrap(),
    )
    .await;
    (status, json_body(&bytes))
}

fn decode_profile(value: &Value) -> ServerProfile {
    let bytes = decode_b64(value["profile"].as_str().expect("profile bytes"));
    ServerProfile::from_bytes(&bytes).expect("valid server profile")
}

async fn put_profile(
    state: &Arc<AppState>,
    token: Option<&str>,
    name: &str,
    avatar: Option<(&str, &str)>,
) -> (StatusCode, Value) {
    let body = json!({
        "name": name,
        "avatar_id": avatar.map(|(id, _)| id),
        "avatar_hash": avatar.map(|(_, hash)| hash),
    });
    let mut builder = Request::builder()
        .method("PUT")
        .uri("/v1/server/profile")
        .header(header::CONTENT_TYPE, "application/json");
    if let Some(token) = token {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    let (status, _, bytes) = call(state, builder.body(Body::from(body.to_string())).unwrap()).await;
    (status, json_body(&bytes))
}

async fn upload_server_avatar(
    state: &Arc<AppState>,
    token: Option<&str>,
    bytes: &[u8],
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("POST")
        .uri("/v1/server/avatar")
        .header(header::CONTENT_TYPE, "application/octet-stream");
    if let Some(token) = token {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    let (status, _, body) = call(state, builder.body(Body::from(bytes.to_vec())).unwrap()).await;
    (status, serde_json::from_slice(&body).unwrap_or(Value::Null))
}

async fn fetch_server_avatar(
    state: &Arc<AppState>,
    avatar_id: &str,
) -> (StatusCode, HeaderMap, Vec<u8>) {
    call(
        state,
        Request::builder()
            .method("GET")
            .uri(format!("/v1/server/avatar/{avatar_id}"))
            .body(Body::empty())
            .unwrap(),
    )
    .await
}

const PNG: &[u8] = &[
    0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00,
];
const JPEG: &[u8] = &[
    0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, b'J', b'F', b'I', b'F', 0x00,
];

async fn wait_for_absence(path: &Path) {
    for _ in 0..100 {
        if !path.exists() {
            return;
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    panic!("file was not removed: {}", path.display());
}

#[tokio::test]
async fn default_profile_is_public_and_signed() {
    let server = test_server().await;
    let (status, body) = get_profile(&server.state).await;
    assert_eq!(status, StatusCode::OK, "{body}");

    let profile = decode_profile(&body);
    profile
        .verify(&server.state.server_public())
        .expect("default profile signature");
    assert_eq!(profile.name, "Syna");
    assert_eq!(profile.profile_version, 1);
    assert!(profile.avatar.is_none());
    assert_eq!(profile.server_id, server.state.server_id());
    assert_eq!(
        profile.server_id,
        server_id_from_public(&server.state.server_public())
    );
    assert_eq!(
        body["server_pub"].as_str().expect("server pub"),
        encode_hex(&server.state.server_public())
    );
    assert_eq!(
        body["server_id"].as_str().expect("server id"),
        encode_hex(&server.state.server_id())
    );

    // The profile is stable until the owner changes it.
    let (_, again) = get_profile(&server.state).await;
    assert_eq!(again["profile"], body["profile"]);
}

#[tokio::test]
async fn owner_uploads_commit_fetch_and_clear_server_avatar() {
    let server = test_server().await;

    // Upload itself is not a commit: the current profile has no avatar.
    let (status, uploaded) =
        upload_server_avatar(&server.state, Some(server.owner.token()), PNG).await;
    assert_eq!(status, StatusCode::OK, "{uploaded}");
    assert_eq!(uploaded["mime"], "image/png");
    let avatar_id = uploaded["avatar_id"]
        .as_str()
        .expect("avatar id")
        .to_owned();
    let avatar_hash = uploaded["avatar_hash"]
        .as_str()
        .expect("avatar hash")
        .to_owned();
    assert_eq!(avatar_hash, encode_hex(&crypto::sha256(PNG)));
    assert_eq!(avatar_id.len(), 32);
    assert_eq!(avatar_hash.len(), 64);

    let (_, body) = get_profile(&server.state).await;
    assert!(decode_profile(&body).avatar.is_none());
    let (status, _, _) = fetch_server_avatar(&server.state, &avatar_id).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "uncommitted avatar must not be public"
    );

    let (status, body) = put_profile(
        &server.state,
        Some(server.owner.token()),
        "Team Syna",
        Some((&avatar_id, &avatar_hash)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let committed = decode_profile(&body);
    committed
        .verify(&server.state.server_public())
        .expect("committed profile signature");
    assert_eq!(committed.name, "Team Syna");
    assert_eq!(committed.profile_version, 2);
    assert_eq!(
        committed.avatar.expect("profile avatar"),
        syna_core::identity::AvatarRef {
            id: decode_hex::<16>(&avatar_id),
            hash: decode_hex::<32>(&avatar_hash),
        }
    );

    // Public fetch works without a bearer token.
    let (status, headers, bytes) = fetch_server_avatar(&server.state, &avatar_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(headers.get(header::CONTENT_TYPE).unwrap(), "image/png");
    assert_eq!(headers.get("x-content-type-options").unwrap(), "nosniff");
    assert_eq!(bytes, PNG);

    let (status, _, _) = fetch_server_avatar(&server.state, &"0".repeat(32)).await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    // Non-owner writes are forbidden.
    let (status, body) = put_profile(
        &server.state,
        Some(server.member.token()),
        "Not Allowed",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
    let (status, body) =
        upload_server_avatar(&server.state, Some(server.member.token()), PNG).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
    let (status, body) = put_profile(&server.state, None, "No Auth", None).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED, "{body}");

    // Invalid images and mismatched references fail before committing.
    let (status, body) =
        upload_server_avatar(&server.state, Some(server.owner.token()), b"not an image").await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["code"], "invalid_avatar");
    let (status, body) = put_profile(
        &server.state,
        Some(server.owner.token()),
        "Bad Hash",
        Some((&avatar_id, &"9".repeat(64))),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["code"], "invalid_avatar_reference");
    let (status, body) = put_profile(
        &server.state,
        Some(server.owner.token()),
        "abcdefghijk",
        Some((&avatar_id, &avatar_hash)),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["code"], "invalid_name");

    let (_, body) = get_profile(&server.state).await;
    assert_eq!(decode_profile(&body).profile_version, 2);

    // Replacement keeps serving the old avatar until the signed profile moves.
    let (status, replacement) =
        upload_server_avatar(&server.state, Some(server.owner.token()), JPEG).await;
    assert_eq!(status, StatusCode::OK, "{replacement}");
    let replacement_id = replacement["avatar_id"]
        .as_str()
        .expect("replacement id")
        .to_owned();
    let replacement_hash = replacement["avatar_hash"]
        .as_str()
        .expect("replacement hash")
        .to_owned();
    assert_ne!(replacement_id, avatar_id);
    let (status, _, bytes) = fetch_server_avatar(&server.state, &avatar_id).await;
    assert_eq!(status, StatusCode::OK, "old avatar remains current");
    assert_eq!(bytes, PNG);
    let (status, _, _) = fetch_server_avatar(&server.state, &replacement_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let old_file = server.avatars.path().join("server").join(&avatar_id);
    assert!(old_file.exists());
    let (status, body) = put_profile(
        &server.state,
        Some(server.owner.token()),
        "Team Syna",
        Some((&replacement_id, &replacement_hash)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(decode_profile(&body).profile_version, 3);
    let (status, _, _) = fetch_server_avatar(&server.state, &avatar_id).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "replaced avatar must be gone"
    );
    wait_for_absence(&old_file).await;
    let (status, headers, bytes) = fetch_server_avatar(&server.state, &replacement_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(headers.get(header::CONTENT_TYPE).unwrap(), "image/jpeg");
    assert_eq!(bytes, JPEG);

    // Clearing removes the signed reference, row, and backing file.
    let replacement_file = server.avatars.path().join("server").join(&replacement_id);
    let (status, body) =
        put_profile(&server.state, Some(server.owner.token()), "Team Syna", None).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let cleared = decode_profile(&body);
    assert_eq!(cleared.profile_version, 4);
    assert!(cleared.avatar.is_none());
    let (status, _, _) = fetch_server_avatar(&server.state, &replacement_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    wait_for_absence(&replacement_file).await;
}

#[tokio::test]
async fn server_profile_migration_and_meta_are_idempotent() {
    let directory = tempfile::tempdir().expect("temporary database directory");
    let database = directory.path().join("server.db");
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");

    for _ in 0..2 {
        let state = AppState::new_with_dirs(
            database.to_str().expect("database path"),
            None,
            blobs.path(),
            avatars.path(),
        )
        .expect("server opens twice");
        drop(state);
    }

    let connection = rusqlite::Connection::open(&database).expect("database opens");
    let tables: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='server_avatars'",
            [],
            |row| row.get(0),
        )
        .expect("table query");
    assert_eq!(tables, 1);
    let profiles: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM server_meta WHERE key = 'server_profile'",
            [],
            |row| row.get(0),
        )
        .expect("profile query");
    assert_eq!(profiles, 1);

    let stored: Vec<u8> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'server_profile'",
            [],
            |row| row.get(0),
        )
        .expect("profile bytes");
    let seed: Vec<u8> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'server_seed'",
            [],
            |row| row.get(0),
        )
        .expect("server seed");
    let identity = ServerIdentity::from_seed(&seed.try_into().expect("32-byte server seed"));
    let profile = ServerProfile::from_bytes(&stored).expect("stored profile decodes");
    profile
        .verify(&identity.public_bytes())
        .expect("persisted profile verifies with the persisted server key");
}
