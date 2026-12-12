//! Signed `GET /v1/server` hello tests, including address-change challenges.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::Value;
use syna_core::server_hello::ServerHello;
use syna_server::api::{AppState, app};
use tower::ServiceExt;

const TLS_FINGERPRINT: [u8; 32] = [0x42; 32];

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

struct TestServer {
    state: Arc<AppState>,
    _blobs: tempfile::TempDir,
    _avatars: tempfile::TempDir,
}

fn test_server() -> TestServer {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(
            ":memory:",
            Some(TLS_FINGERPRINT),
            blobs.path(),
            avatars.path(),
        )
        .expect("in-memory server"),
    );
    TestServer {
        state,
        _blobs: blobs,
        _avatars: avatars,
    }
}

async fn call(state: &Arc<AppState>, uri: &str) -> (StatusCode, Value) {
    let request = Request::builder()
        .method("GET")
        .uri(uri)
        .body(Body::empty())
        .expect("HTTP request");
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
    let body = serde_json::from_slice(&bytes).expect("JSON response");
    (status, body)
}

fn verify_hello(info: &Value, challenge: Option<&[u8; 32]>) -> Result<(), String> {
    let server_pub: [u8; 32] = decode_hex(info["server_pub"].as_str().expect("server_pub"));
    let server_id: [u8; 16] = decode_hex(info["server_id"].as_str().expect("server_id"));
    let nonce: [u8; 32] = decode_hex(info["nonce"].as_str().expect("nonce"));
    let tls_fingerprint: [u8; 32] =
        decode_hex(info["tls_fingerprint"].as_str().expect("tls_fingerprint"));
    let signature: [u8; 64] = decode_hex(info["hello_sig"].as_str().expect("hello_sig"));
    ServerHello {
        server_id: &server_id,
        server_pub: &server_pub,
        nonce: &nonce,
        tls_fingerprint: Some(&tls_fingerprint),
        client_challenge: challenge,
        pq_public_key: None,
    }
    .verify(&signature)
    .map_err(|error| error.to_string())
}

#[tokio::test]
async fn legacy_server_info_without_challenge_still_verifies() {
    let server = test_server();
    let (status, info) = call(&server.state, "/v1/server").await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    assert!(
        info.get("challenge").is_none(),
        "an absent challenge must not be echoed"
    );
    verify_hello(&info, None).expect("legacy hello verifies");
    // A legacy hello recorded without a challenge must not satisfy a later
    // address-change probe for any challenge.
    assert!(verify_hello(&info, Some(&[0xaa; 32])).is_err());
}

#[tokio::test]
async fn server_info_signs_a_client_challenge() {
    let server = test_server();
    let challenge_a = [0x11; 32];
    let challenge_b = [0x22; 32];
    let uri = format!("/v1/server?challenge={}", encode_hex(&challenge_a));
    let (status, info) = call(&server.state, &uri).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    assert_eq!(
        info["challenge"].as_str().expect("challenge echo"),
        encode_hex(&challenge_a)
    );
    verify_hello(&info, Some(&challenge_a)).expect("challenge-bound hello verifies");
    // The same response is not valid for another challenge, nor under the old
    // no-challenge transcript.
    assert!(verify_hello(&info, Some(&challenge_b)).is_err());
    assert!(verify_hello(&info, None).is_err());

    // Hex is case-insensitive and the canonical lowercase form is echoed.
    let upper_uri = format!(
        "/v1/server?challenge={}",
        encode_hex(&challenge_a).to_uppercase()
    );
    let (status, upper_info) = call(&server.state, &upper_uri).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {upper_info}");
    assert_eq!(
        upper_info["challenge"].as_str().expect("challenge echo"),
        encode_hex(&challenge_a)
    );
    verify_hello(&upper_info, Some(&challenge_a)).expect("uppercase challenge verifies");
}

#[tokio::test]
async fn server_info_rejects_malformed_challenge() {
    let server = test_server();
    let malformed = [
        String::new(),
        "abc".to_owned(),
        "00".repeat(31),
        "00".repeat(33),
        "zz".repeat(32),
    ];
    for value in malformed {
        let uri = format!("/v1/server?challenge={value}");
        let (status, body) = call(&server.state, &uri).await;
        assert_eq!(
            status,
            StatusCode::BAD_REQUEST,
            "challenge {value:?} must be rejected: {body}"
        );
        assert_eq!(body["code"], "invalid_challenge");
    }

    let challenge = "00".repeat(32);
    for uri in [
        format!("/v1/server?challenge={challenge}&challenge={challenge}"),
        "/v1/server?challenge=%zz".to_owned(),
    ] {
        let (status, body) = call(&server.state, &uri).await;
        assert_eq!(
            status,
            StatusCode::BAD_REQUEST,
            "{uri} must be rejected: {body}"
        );
        assert_eq!(body["code"], "invalid_challenge");
    }
}

/// SRV-02 certificate-rotation path: rotating the TLS certificate (a new
/// fingerprint) must not change the Ed25519 server identity. A client that
/// trusts the unchanged `server_pub`/`server_id` can validate the new
/// fingerprint from the signed hello without re-adding the server.
///
/// This drives the real startup path twice over one database: the first run
/// mints/persists the server seed and publishes fingerprint A; the second run
/// reuses the same seed (same `server_pub`, same `server_id`) but is given a
/// different pinned fingerprint B. The `X-TLS-Fingerprint`/hello proof for B is
/// signed by the unchanged identity and verifies, and the identity is byte
/// identical across the two boots.
#[tokio::test]
async fn certificate_rotation_keeps_the_ed25519_identity() {
    let directory = tempfile::tempdir().expect("tempdir");
    let database_path = directory.path().join("syna.db");
    let database_path = database_path.to_str().expect("db path");

    let fingerprint_a = [0x11_u8; 32];
    let fingerprint_b = [0x22_u8; 32];

    // First boot: persist the server seed and publish fingerprint A.
    let (info_a, server_pub_a, server_id_a) = {
        let blobs = tempfile::tempdir().expect("blobs a");
        let avatars = tempfile::tempdir().expect("avatars a");
        let state = Arc::new(
            AppState::new_with_dirs(
                database_path,
                Some(fingerprint_a),
                blobs.path(),
                avatars.path(),
            )
            .expect("first boot"),
        );
        let (status, info) = call(&state, "/v1/server").await;
        assert_eq!(status, StatusCode::OK, "server info A failed: {info}");
        assert_eq!(
            info["tls_fingerprint"].as_str().expect("fingerprint a"),
            encode_hex(&fingerprint_a),
            "the first boot must publish fingerprint A"
        );
        verify_hello(&info, None).expect("hello A verifies under the identity");
        let server_pub: [u8; 32] = decode_hex(info["server_pub"].as_str().expect("server_pub"));
        let server_id: [u8; 16] = decode_hex(info["server_id"].as_str().expect("server_id"));
        (info, server_pub, server_id)
    };

    // Second boot on the same database: same seed, rotated certificate B.
    let blobs = tempfile::tempdir().expect("blobs b");
    let avatars = tempfile::tempdir().expect("avatars b");
    let state = Arc::new(
        AppState::new_with_dirs(
            database_path,
            Some(fingerprint_b),
            blobs.path(),
            avatars.path(),
        )
        .expect("second boot"),
    );
    let (status, info_b) = call(&state, "/v1/server").await;
    assert_eq!(status, StatusCode::OK, "server info B failed: {info_b}");
    assert_eq!(
        info_b["tls_fingerprint"].as_str().expect("fingerprint b"),
        encode_hex(&fingerprint_b),
        "rotation must publish the new fingerprint B"
    );
    // The signed hello binds fingerprint B to the same Ed25519 identity, so an
    // unchanged-trust client accepts the rotation.
    verify_hello(&info_b, None).expect("hello B verifies under the unchanged identity");
    let server_pub_b: [u8; 32] = decode_hex(info_b["server_pub"].as_str().expect("server_pub b"));
    let server_id_b: [u8; 16] = decode_hex(info_b["server_id"].as_str().expect("server_id b"));
    assert_eq!(
        server_pub_b, server_pub_a,
        "the Ed25519 identity must be unchanged across a certificate rotation"
    );
    assert_eq!(
        server_id_b, server_id_a,
        "the server_id must be unchanged across a certificate rotation"
    );
    assert_ne!(
        info_a["tls_fingerprint"], info_b["tls_fingerprint"],
        "the fingerprints must actually differ, or this proves nothing"
    );
}
