//! Server-visible avatar integration tests.
//!
//! Avatars are authenticated metadata: upload is limited to image bytes,
//! replacement removes the previous file, and fetch requires a bearer token.

use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::group::{GroupId, GroupMember, GroupMembership, GroupRole};
use syna_core::identity::{AvatarRef, Identity};
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, PrekeyUpdateKind,
    PrekeyUpdateTranscript, SignedPreKeyRecord,
};
use syna_server::api::{AppState, app};
use tempfile::TempDir;
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const MAX_AVATAR_BYTES: usize = 2 * 1024 * 1024;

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
    _blobs: TempDir,
    avatars: TempDir,
    state: Arc<AppState>,
    alice: Party,
    bob: Party,
    alice_token: String,
    bob_token: String,
}

async fn test_server() -> TestServer {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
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
        avatars,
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

const PNG: &[u8] = &[
    0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00,
];
const JPEG: &[u8] = &[
    0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, b'J', b'F', b'I', b'F', 0x00,
];
const WEBP: &[u8] = b"RIFF\x0c\x00\x00\x00WEBPVP8 ";

async fn upload(state: &Arc<AppState>, token: Option<&str>, bytes: &[u8]) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("POST")
        .uri("/v1/avatars")
        .header(header::CONTENT_TYPE, "application/octet-stream");
    if let Some(token) = token {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    let request = builder.body(Body::from(bytes.to_vec())).unwrap();
    let (status, _, body) = call(state, request).await;
    let value = serde_json::from_slice(&body).unwrap_or(Value::Null);
    (status, value)
}

async fn fetch(
    state: &Arc<AppState>,
    token: Option<&str>,
    owner_hex: &str,
    avatar_id: &str,
) -> (StatusCode, Option<String>, Vec<u8>) {
    let mut builder = Request::builder()
        .method("GET")
        .uri(format!("/v1/avatars/{owner_hex}/{avatar_id}"));
    if let Some(token) = token {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    call(state, builder.body(Body::empty()).unwrap()).await
}

#[test]
fn startup_removes_only_stale_avatar_temporaries() {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let stale = avatars.path().join("deadbeef.tmp");
    let keep = avatars.path().join("deadbeef");
    std::fs::write(&stale, b"partial").unwrap();
    std::fs::write(&keep, PNG).unwrap();

    AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
        .expect("in-memory server");

    assert!(!stale.exists(), "stale upload temp must be removed");
    assert!(keep.exists(), "regular avatar files must be kept");
}

#[tokio::test]
async fn upload_and_fetch_round_trip() {
    let server = test_server().await;
    let owner = server.alice.identity.syna_id().to_hex();

    let (status, body) = upload(&server.state, Some(&server.alice_token), PNG).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let avatar_id = body["avatar_id"].as_str().expect("avatar id");
    assert_eq!(avatar_id.len(), 32);
    assert_eq!(body["mime"], "image/png");
    assert_eq!(body["avatar_hash"], encode_hex(&crypto::sha256(PNG)));

    // An upload is pending until the signed identity document references it.
    let (status, _, _) = fetch(&server.state, Some(&server.bob_token), &owner, avatar_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let avatar_hash = body["avatar_hash"].as_str().expect("avatar hash");
    let (status, response) = commit_avatar(&server, avatar_id, avatar_hash, 1).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    // The owner may always read the current avatar.
    let (status, content_type, bytes) =
        fetch(&server.state, Some(&server.alice_token), &owner, avatar_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(content_type.as_deref(), Some("image/png"));
    assert_eq!(bytes, PNG);

    // An unrelated relay member gets the same 404 as an unknown avatar.
    let (status, _, _) = fetch(&server.state, Some(&server.bob_token), &owner, avatar_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    // A shared group is the co-member relation the protocol allows.
    let _group_id = create_group_with_members(&server, &[server.bob.identity.syna_id()]).await;
    let (status, content_type, bytes) =
        fetch(&server.state, Some(&server.bob_token), &owner, avatar_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(content_type.as_deref(), Some("image/png"));
    assert_eq!(bytes, PNG);

    let (status, _, _) = fetch(&server.state, None, &owner, avatar_id).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    let (status, _, _) = fetch(
        &server.state,
        Some(&server.alice_token),
        &owner,
        &"0".repeat(32),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn upload_strips_exif_before_hashing_and_storing() {
    let server = test_server().await;
    let owner = server.alice.identity.syna_id().to_hex();

    let exif_payload = b"Exif\0\0GPSLatitude=51.5N;GPSLongitude=0.1W";
    let mut jpeg = vec![0xFF, 0xD8, 0xFF, 0xE1];
    jpeg.extend_from_slice(&u16::try_from(exif_payload.len() + 2).unwrap().to_be_bytes());
    jpeg.extend_from_slice(exif_payload);
    jpeg.extend_from_slice(&[0xFF, 0xD9]);
    let sanitized = [0xFF_u8, 0xD8, 0xFF, 0xD9];

    let (status, body) = upload(&server.state, Some(&server.alice_token), &jpeg).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(
        body["avatar_hash"],
        encode_hex(&crypto::sha256(&sanitized)),
        "the signed hash must commit to the sanitized bytes"
    );
    assert_ne!(body["avatar_hash"], encode_hex(&crypto::sha256(&jpeg)));

    let avatar_id = body["avatar_id"].as_str().expect("avatar id");
    let avatar_hash = body["avatar_hash"].as_str().expect("avatar hash");
    let (status, response) = commit_avatar(&server, avatar_id, avatar_hash, 1).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    let (status, _, bytes) =
        fetch(&server.state, Some(&server.alice_token), &owner, avatar_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(bytes, sanitized, "stored bytes must not carry EXIF");
}

#[tokio::test]
async fn owner_member_directory_omits_profile_metadata() {
    let server = test_server().await;
    let request = Request::builder()
        .method("GET")
        .uri("/v1/members")
        .header(
            header::AUTHORIZATION,
            format!("Bearer {}", server.alice_token),
        )
        .body(Body::empty())
        .unwrap();
    let (status, _, bytes) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::OK);
    let body = json_body(&bytes);
    let members = body["members"].as_array().expect("member array");
    assert!(!members.is_empty());
    for member in members {
        assert!(member["syna_id"].is_string());
        assert!(member["role"].is_string());
        assert!(member.get("created_at").is_some());
        for field in ["display_name", "avatar_id", "avatar_hash"] {
            assert!(
                member.get(field).is_none(),
                "owner member view must not expose {field}: {member}"
            );
        }
    }
}

#[tokio::test]
async fn validates_auth_size_and_image_signature() {
    let server = test_server().await;

    let (status, _) = upload(&server.state, None, PNG).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    let (status, body) = upload(&server.state, Some(&server.alice_token), b"not an image").await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["code"], "invalid_avatar");

    let (status, _) = upload(
        &server.state,
        Some(&server.alice_token),
        &vec![0_u8; MAX_AVATAR_BYTES + 1],
    )
    .await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);

    let (status, _) = upload(&server.state, Some(&server.alice_token), b"").await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);

    let (status, body) = upload(&server.state, Some(&server.alice_token), JPEG).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["mime"], "image/jpeg");

    let (status, body) = upload(&server.state, Some(&server.alice_token), WEBP).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["mime"], "image/webp");
}

#[tokio::test]
async fn replacement_removes_previous_avatar() {
    let server = test_server().await;
    let owner = server.alice.identity.syna_id().to_hex();

    let (_, first) = upload(&server.state, Some(&server.alice_token), PNG).await;
    let first_id = first["avatar_id"].as_str().unwrap().to_owned();
    let first_hash = first["avatar_hash"].as_str().unwrap().to_owned();
    let (status, response) = commit_avatar(&server, &first_id, &first_hash, 1).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    // A new upload is pending and must not displace the signed first avatar.
    let (_, second) = upload(&server.state, Some(&server.alice_token), JPEG).await;
    let second_id = second["avatar_id"].as_str().unwrap().to_owned();
    let second_hash = second["avatar_hash"].as_str().unwrap().to_owned();
    assert_ne!(first_id, second_id);
    let (status, _, bytes) =
        fetch(&server.state, Some(&server.alice_token), &owner, &first_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(bytes, PNG);
    let (status, _, _) = fetch(&server.state, Some(&server.alice_token), &owner, &second_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let (status, response) = commit_avatar(&server, &second_id, &second_hash, 2).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    let (status, _, _) = fetch(&server.state, Some(&server.alice_token), &owner, &first_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let (status, content_type, bytes) =
        fetch(&server.state, Some(&server.alice_token), &owner, &second_id).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(content_type.as_deref(), Some("image/jpeg"));
    assert_eq!(bytes, JPEG);

    let files = std::fs::read_dir(server.avatars.path())
        .unwrap()
        .filter_map(Result::ok)
        .filter(|entry| entry.path().is_file())
        .count();
    assert_eq!(files, 1, "the replaced avatar file must be deleted");
}

#[tokio::test]
async fn pending_uploads_are_pruned_without_touching_the_committed_avatar() {
    let server = test_server().await;
    let owner = server.alice.identity.syna_id().to_hex();
    let (_, committed) = upload(&server.state, Some(&server.alice_token), PNG).await;
    let committed_id = committed["avatar_id"].as_str().unwrap().to_owned();
    let committed_hash = committed["avatar_hash"].as_str().unwrap().to_owned();
    let (status, response) = commit_avatar(&server, &committed_id, &committed_hash, 1).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    let mut pending = Vec::new();
    for _ in 0..6 {
        let (status, body) = upload(&server.state, Some(&server.alice_token), JPEG).await;
        assert_eq!(status, StatusCode::OK, "{body}");
        pending.push(body["avatar_id"].as_str().expect("avatar id").to_owned());
    }

    // Four pending rows fit beside the committed avatar; the two oldest pending
    // files are pruned on later uploads.
    let root = server.avatars.path();
    assert!(root.join(&committed_id).is_file());
    assert!(!root.join(&pending[0]).exists());
    assert!(!root.join(&pending[1]).exists());
    for avatar_id in &pending[2..] {
        assert!(root.join(avatar_id).is_file(), "{avatar_id} must survive");
    }
    let files = std::fs::read_dir(root)
        .unwrap()
        .filter_map(Result::ok)
        .filter(|entry| entry.path().is_file())
        .count();
    assert_eq!(files, 5, "one committed plus four pending files");

    let (status, _, bytes) = fetch(
        &server.state,
        Some(&server.alice_token),
        &owner,
        &committed_id,
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(bytes, PNG);
}

#[tokio::test]
async fn repeated_avatar_uploads_are_rate_limited() {
    let server = test_server().await;
    let mut limited = false;
    for index in 0..240_u32 {
        let (status, body) = upload(&server.state, Some(&server.alice_token), PNG).await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            assert_eq!(body["code"], "rate_limited");
            assert!(index >= 150, "burst should allow normal profile edits");
            limited = true;
            break;
        }
        assert_eq!(status, StatusCode::OK, "upload {index}: {body}");
    }
    assert!(limited, "repeated avatar writes never hit the rate limit");
}

async fn create_group_with_members(server: &TestServer, members: &[syna_core::SynaId]) -> GroupId {
    let created_at = now_ms();
    let mut roster = vec![GroupMember::new(
        server.alice.identity.syna_id(),
        GroupRole::Owner,
        created_at,
    )];
    for member in members {
        roster.push(GroupMember::new(*member, GroupRole::Member, created_at));
    }
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Avatar Audience",
        0,
        roster,
        created_at,
        created_at,
        0,
    )
    .expect("group membership");
    let signed = membership
        .sign(&server.alice.identity)
        .expect("signed state");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("group state bytes")),
    });
    let request = Request::builder()
        .method("POST")
        .uri("/v1/groups")
        .header(header::CONTENT_TYPE, "application/json")
        .header(
            header::AUTHORIZATION,
            format!("Bearer {}", server.alice_token),
        )
        .body(Body::from(body.to_string()))
        .unwrap();
    let (status, _, bytes) = call(&server.state, request).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "group create failed: {}",
        String::from_utf8_lossy(&bytes)
    );
    group_id
}

async fn put_bundle(
    state: &Arc<AppState>,
    token: &str,
    identity: &Identity,
    bundle: &PreKeyBundle,
) -> (StatusCode, Value) {
    let bundle_bytes = bundle.to_bytes().expect("bundle bytes");
    let info_request = Request::builder()
        .method("GET")
        .uri("/v1/server")
        .body(Body::empty())
        .unwrap();
    let (_, _, info_bytes) = call(state, info_request).await;
    let info: Value = serde_json::from_slice(&info_bytes).expect("server info");
    let nonce: [u8; 32] = decode_hex(info["nonce"].as_str().expect("nonce"));
    let update_kind = PrekeyUpdateKind::Prekey;
    let new_hash = crypto::sha256(&bundle_bytes);
    let signature = PrekeyUpdateTranscript {
        server_id: &state.server_id(),
        syna_id: &identity.syna_id(),
        device_id: DEVICE_ID,
        nonce: &nonce,
        update_kind,
        bundle_sha256: &new_hash,
        clear_one_time_prekey: false,
    }
    .sign(identity)
    .expect("prekey update signature");
    let body = json!({
        "bundle": encode_b64(&bundle_bytes),
        "nonce": encode_hex(&nonce),
        "signature": encode_hex(&signature),
        "update_kind": update_kind.as_str(),
    });
    let request = Request::builder()
        .method("PUT")
        .uri("/v1/devices/0/prekeys")
        .header(header::CONTENT_TYPE, "application/json")
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .body(Body::from(body.to_string()))
        .unwrap();
    let (status, _, bytes) = call(state, request).await;
    (
        status,
        serde_json::from_slice(&bytes).unwrap_or(Value::Null),
    )
}

async fn commit_avatar(
    server: &TestServer,
    avatar_id: &str,
    avatar_hash: &str,
    profile_version: u64,
) -> (StatusCode, Value) {
    let document = server
        .alice
        .identity
        .document(
            "Alice",
            Some(AvatarRef {
                id: decode_hex::<16>(avatar_id),
                hash: decode_hex::<32>(avatar_hash),
            }),
            profile_version,
            now_ms(),
        )
        .expect("avatar identity document");
    let bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: server.alice.identity.syna_id(),
        device_id: DEVICE_ID,
        identity_doc: document.to_bytes().expect("document bytes"),
        signed_prekey: server.alice.bundle.signed_prekey.clone(),
        one_time_prekey: server.alice.bundle.one_time_prekey.clone(),
        server_id: server.state.server_id(),
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    put_bundle(
        &server.state,
        &server.alice_token,
        &server.alice.identity,
        &bundle,
    )
    .await
}

#[tokio::test]
async fn profile_bundle_version_cannot_roll_back() {
    let server = test_server().await;
    let now = now_ms();
    let document = server
        .alice
        .identity
        .document("Alice", None, 2, now)
        .expect("updated profile document");
    let signed_prekey =
        SignedPreKeyRecord::create(&server.alice.identity, 21, now, now + 3_600_000)
            .expect("signed prekey");
    let one_time_prekey =
        OneTimePreKeyRecord::create(&server.alice.identity, 22).expect("one-time prekey");
    let bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: server.alice.identity.syna_id(),
        device_id: DEVICE_ID,
        identity_doc: document.to_bytes().expect("document bytes"),
        signed_prekey: signed_prekey.public.clone(),
        one_time_prekey: Some(one_time_prekey.public.clone()),
        server_id: server.state.server_id(),
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };

    let (status, body) = put_bundle(
        &server.state,
        &server.alice_token,
        &server.alice.identity,
        &bundle,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");

    let (status, body) = put_bundle(
        &server.state,
        &server.alice_token,
        &server.alice.identity,
        &bundle,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "equal version: {body}");

    let (status, body) = put_bundle(
        &server.state,
        &server.alice_token,
        &server.alice.identity,
        &server.alice.bundle,
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "profile_rollback");
}

#[tokio::test]
async fn delete_removes_avatar_and_is_idempotent() {
    let server = test_server().await;
    let owner = server.alice.identity.syna_id().to_hex();

    let (_, body) = upload(&server.state, Some(&server.alice_token), PNG).await;
    let avatar_id = body["avatar_id"].as_str().unwrap().to_owned();

    let request = Request::builder()
        .method("DELETE")
        .uri("/v1/avatars")
        .body(Body::empty())
        .unwrap();
    let (status, _, _) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    let request = Request::builder()
        .method("DELETE")
        .uri("/v1/avatars")
        .header(
            header::AUTHORIZATION,
            format!("Bearer {}", server.alice_token),
        )
        .body(Body::empty())
        .unwrap();
    let (status, _, _) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, _, _) = fetch(&server.state, Some(&server.alice_token), &owner, &avatar_id).await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let request = Request::builder()
        .method("DELETE")
        .uri("/v1/avatars")
        .header(
            header::AUTHORIZATION,
            format!("Bearer {}", server.alice_token),
        )
        .body(Body::empty())
        .unwrap();
    let (status, _, _) = call(&server.state, request).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(
        std::fs::read_dir(server.avatars.path())
            .unwrap()
            .filter_map(Result::ok)
            .filter(|entry| entry.path().is_file())
            .count(),
        0
    );
}

#[test]
fn old_group_schema_gains_avatar_columns() {
    let directory = tempfile::tempdir().unwrap();
    let database = directory.path().join("old.db");
    {
        let connection = rusqlite::Connection::open(&database).unwrap();
        connection
            .execute_batch(
                "CREATE TABLE groups (
                    group_id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    epoch INTEGER NOT NULL,
                    revision INTEGER NOT NULL,
                    membership_hash BLOB NOT NULL,
                    state BLOB NOT NULL,
                    updated_at INTEGER NOT NULL
                ) STRICT;",
            )
            .unwrap();
    }
    let blobs = tempfile::tempdir().unwrap();
    let avatars = tempfile::tempdir().unwrap();
    AppState::new_with_dirs(
        database.to_str().unwrap(),
        None,
        blobs.path(),
        avatars.path(),
    )
    .unwrap();

    let connection = rusqlite::Connection::open(&database).unwrap();
    let mut statement = connection.prepare("PRAGMA table_info(groups)").unwrap();
    let columns: Vec<String> = statement
        .query_map([], |row| row.get::<_, String>(1))
        .unwrap()
        .collect::<Result<_, _>>()
        .unwrap();
    assert!(columns.contains(&"avatar_id".to_owned()));
    assert!(columns.contains(&"avatar_hash".to_owned()));
    assert!(columns.contains(&"event".to_owned()));
    assert!(columns.contains(&"event_actor".to_owned()));
    let group_avatars: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='group_avatars'",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(group_avatars, 1);
}
