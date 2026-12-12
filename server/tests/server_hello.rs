//! Signed `GET /v1/server` hello tests, including address-change challenges.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::Value;
use syna_core::crypto::CryptoError;
use syna_core::pq_sig::{MLDSA65_PUBLIC_LEN, MLDSA65_SIGNATURE_LEN, PqSignatureState};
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
    call_with_capabilities(state, uri, None).await
}

/// Issues a `GET /v1/server` request, optionally offering client capabilities in
/// the additive `X-Syna-Capabilities` header.
async fn call_with_capabilities(
    state: &Arc<AppState>,
    uri: &str,
    capabilities: Option<&str>,
) -> (StatusCode, Value) {
    let mut builder = Request::builder().method("GET").uri(uri);
    if let Some(value) = capabilities {
        builder = builder.header("x-syna-capabilities", value);
    }
    let request = builder.body(Body::empty()).expect("HTTP request");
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

/// The fields of a negotiated v2 `GET /v1/server` response, parsed into fixed
/// arrays so a test can tamper with exactly one field.
#[derive(Clone)]
struct V2Hello {
    server_pub: [u8; 32],
    server_id: [u8; 16],
    nonce: [u8; 32],
    tls_fingerprint: [u8; 32],
    pq_public: [u8; MLDSA65_PUBLIC_LEN],
    signature: [u8; 64],
    pq_signature: [u8; MLDSA65_SIGNATURE_LEN],
}

impl V2Hello {
    fn from_info(info: &Value) -> Self {
        Self {
            server_pub: decode_hex(info["server_pub"].as_str().expect("server_pub")),
            server_id: decode_hex(info["server_id"].as_str().expect("server_id")),
            nonce: decode_hex(info["nonce"].as_str().expect("nonce")),
            tls_fingerprint: decode_hex(info["tls_fingerprint"].as_str().expect("tls_fingerprint")),
            pq_public: decode_hex(info["pq_server_pub"].as_str().expect("pq_server_pub")),
            signature: decode_hex(info["hello_sig"].as_str().expect("hello_sig")),
            pq_signature: decode_hex(info["pq_hello_sig"].as_str().expect("pq_hello_sig")),
        }
    }

    fn hello<'a>(&'a self, challenge: Option<&'a [u8; 32]>) -> ServerHello<'a> {
        ServerHello {
            server_id: &self.server_id,
            server_pub: &self.server_pub,
            nonce: &self.nonce,
            tls_fingerprint: Some(&self.tls_fingerprint),
            client_challenge: challenge,
            pq_public_key: Some(&self.pq_public),
        }
    }

    fn verify(&self, challenge: Option<&[u8; 32]>) -> Result<(), String> {
        self.hello(challenge)
            .verify_dual_with_state(
                &self.signature,
                &self.pq_signature,
                PqSignatureState::required(),
            )
            .map(|_| ())
            .map_err(|error| error.to_string())
    }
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

/// PQ-05: the v2 hello is capability-gated. A classic client sees the exact v1
/// response, a lookalike token does not negotiate v2, and a client that offers
/// `pq-signatures` receives both signatures over the v2 transcript.
#[tokio::test]
async fn capability_gates_the_v2_hello() {
    let server = test_server();

    let (status, v1) = call(&server.state, "/v1/server").await;
    assert_eq!(status, StatusCode::OK, "v1 server info failed: {v1}");
    assert!(v1.get("pq_server_pub").is_none());
    assert!(v1.get("pq_hello_sig").is_none());
    verify_hello(&v1, None).expect("classic client still verifies v1");

    for token in ["pq-tls", "pq-signatures-v2", ""] {
        let (status, info) = call_with_capabilities(&server.state, "/v1/server", Some(token)).await;
        assert_eq!(status, StatusCode::OK);
        assert!(
            info.get("pq_server_pub").is_none(),
            "capability token {token:?} must not negotiate v2"
        );
        assert!(info.get("pq_hello_sig").is_none());
        verify_hello(&info, None).expect("non-negotiating client verifies v1");
    }

    let (status, v2) =
        call_with_capabilities(&server.state, "/v1/server", Some("pq-tls,pq-signatures")).await;
    assert_eq!(status, StatusCode::OK, "v2 server info failed: {v2}");
    let hello = V2Hello::from_info(&v2);
    hello
        .verify(None)
        .expect("v2 hello verifies both signatures");
    assert_eq!(hello.server_id, server.state.server_id());
    assert_eq!(hello.server_pub, server.state.server_public());
}

/// PQ-05: every field of the v2 transcript is signed by both keys. Changing
/// the TLS pin, server ID, Ed25519 key, ML-DSA-65 key, nonce, or either
/// signature invalidates verification.
#[tokio::test]
async fn v2_hello_binds_every_signed_field() {
    let server = test_server();
    let (_, info) =
        call_with_capabilities(&server.state, "/v1/server", Some("pq-signatures")).await;
    let hello = V2Hello::from_info(&info);
    hello.verify(None).expect("baseline v2 hello verifies");

    let mut wrong_pin = hello.clone();
    wrong_pin.tls_fingerprint[0] ^= 1;
    assert!(
        wrong_pin.verify(None).is_err(),
        "a changed TLS fingerprint under an unchanged pin must fail"
    );

    let mut changed_id = hello.clone();
    changed_id.server_id[0] ^= 1;
    assert!(changed_id.verify(None).is_err(), "changed server ID");

    let mut changed_pub = hello.clone();
    changed_pub.server_pub[0] ^= 1;
    assert!(changed_pub.verify(None).is_err(), "changed Ed25519 key");

    let mut changed_pq = hello.clone();
    changed_pq.pq_public[0] ^= 1;
    assert!(
        changed_pq.verify(None).is_err(),
        "changed ML-DSA-65 key; the Ed25519 signature covers it"
    );

    let mut changed_nonce = hello.clone();
    changed_nonce.nonce[0] ^= 1;
    assert!(changed_nonce.verify(None).is_err(), "changed nonce");

    let mut tampered_ed = hello.clone();
    tampered_ed.signature[0] ^= 1;
    assert!(tampered_ed.verify(None).is_err(), "tampered Ed25519 sig");

    let mut tampered_pq = hello.clone();
    tampered_pq.pq_signature[0] ^= 1;
    assert!(tampered_pq.verify(None).is_err(), "tampered ML-DSA sig");
}

/// PQ-05: a challenge-bound v2 hello cannot be replayed for another challenge,
/// under the legacy no-challenge transcript, or onto another probe's nonce.
#[tokio::test]
async fn v2_hello_cannot_be_replayed_across_probes() {
    let server = test_server();
    let challenge_a = [0x11; 32];
    let challenge_b = [0x22; 32];
    let uri_a = format!("/v1/server?challenge={}", encode_hex(&challenge_a));
    let (_, info_a) = call_with_capabilities(&server.state, &uri_a, Some("pq-signatures")).await;
    let hello_a = V2Hello::from_info(&info_a);
    hello_a
        .verify(Some(&challenge_a))
        .expect("challenge-bound v2 hello verifies");

    assert!(
        hello_a.verify(Some(&challenge_b)).is_err(),
        "a hello recorded for challenge A must not verify for B"
    );
    assert!(
        hello_a.verify(None).is_err(),
        "a challenge-bound hello must not verify under the legacy transcript"
    );

    // A no-challenge v2 hello cannot satisfy a challenge-bound probe.
    let (_, info_none) =
        call_with_capabilities(&server.state, "/v1/server", Some("pq-signatures")).await;
    let hello_none = V2Hello::from_info(&info_none);
    hello_none.verify(None).expect("legacy v2 hello verifies");
    assert!(hello_none.verify(Some(&challenge_a)).is_err());

    // A signature from one probe cannot be replayed onto another probe's nonce.
    let mut replayed = hello_a.clone();
    replayed.nonce = hello_none.nonce;
    assert!(
        replayed.verify(Some(&challenge_a)).is_err(),
        "a v2 hello must bind the server nonce"
    );
}

/// PQ-05: a client that negotiated `pq-signatures` refuses a v1 hello (sticky
/// downgrade), while a v1-only client keeps working.
#[tokio::test]
async fn a_v2_client_refuses_a_v1_hello_but_a_v1_client_still_works() {
    let server = test_server();

    let (status, v1) = call(&server.state, "/v1/server").await;
    assert_eq!(status, StatusCode::OK);
    verify_hello(&v1, None).expect("v1-only client still works");

    let server_pub: [u8; 32] = decode_hex(v1["server_pub"].as_str().expect("server_pub"));
    let server_id: [u8; 16] = decode_hex(v1["server_id"].as_str().expect("server_id"));
    let nonce: [u8; 32] = decode_hex(v1["nonce"].as_str().expect("nonce"));
    let tls_fingerprint: [u8; 32] =
        decode_hex(v1["tls_fingerprint"].as_str().expect("tls_fingerprint"));
    let signature: [u8; 64] = decode_hex(v1["hello_sig"].as_str().expect("hello_sig"));
    let v1_hello = ServerHello {
        server_id: &server_id,
        server_pub: &server_pub,
        nonce: &nonce,
        tls_fingerprint: Some(&tls_fingerprint),
        client_challenge: None,
        pq_public_key: None,
    };
    assert!(matches!(
        v1_hello.verify_with_state(&signature, PqSignatureState::required()),
        Err(CryptoError::PqDowngrade)
    ));

    // A v2 hello is never accepted by the classic verifier either.
    let (_, v2) = call_with_capabilities(&server.state, "/v1/server", Some("pq-signatures")).await;
    let v2_hello = V2Hello::from_info(&v2);
    assert!(matches!(
        v2_hello.hello(None).verify(&v2_hello.signature),
        Err(CryptoError::PqSignatureRequired)
    ));
}

/// PQ-05: the derived ML-DSA-65 key is stable across restarts from the same
/// persisted server seed and differs for a different seed, with no new storage.
#[tokio::test]
async fn negotiated_pq_key_is_stable_across_restarts_and_distinct_per_seed() {
    let directory = tempfile::tempdir().expect("tempdir");
    let database_path = directory.path().join("syna.db");
    let database_path = database_path.to_str().expect("db path");

    let info_a = {
        let blobs = tempfile::tempdir().expect("blobs a");
        let avatars = tempfile::tempdir().expect("avatars a");
        let state = Arc::new(
            AppState::new_with_dirs(
                database_path,
                Some(TLS_FINGERPRINT),
                blobs.path(),
                avatars.path(),
            )
            .expect("first boot"),
        );
        let (status, info) =
            call_with_capabilities(&state, "/v1/server", Some("pq-signatures")).await;
        assert_eq!(status, StatusCode::OK, "first boot failed: {info}");
        V2Hello::from_info(&info)
            .verify(None)
            .expect("first boot v2 hello verifies");
        info
    };

    // Restart on the same database: same seed, same composite identity.
    let info_b = {
        let blobs = tempfile::tempdir().expect("blobs b");
        let avatars = tempfile::tempdir().expect("avatars b");
        let state = Arc::new(
            AppState::new_with_dirs(
                database_path,
                Some(TLS_FINGERPRINT),
                blobs.path(),
                avatars.path(),
            )
            .expect("second boot"),
        );
        let (status, info) =
            call_with_capabilities(&state, "/v1/server", Some("pq-signatures")).await;
        assert_eq!(status, StatusCode::OK, "second boot failed: {info}");
        V2Hello::from_info(&info)
            .verify(None)
            .expect("second boot v2 hello verifies");
        info
    };
    assert_eq!(
        info_a["pq_server_pub"], info_b["pq_server_pub"],
        "the ML-DSA-65 key must be reconstructed from the persisted seed"
    );
    assert_eq!(info_a["server_pub"], info_b["server_pub"]);

    // A different database mints a different seed and therefore a different
    // PQ key, even though the label and derivation are identical.
    let other_directory = tempfile::tempdir().expect("other tempdir");
    let other_database = other_directory.path().join("syna.db");
    let other_database = other_database.to_str().expect("other db path");
    let blobs = tempfile::tempdir().expect("blobs c");
    let avatars = tempfile::tempdir().expect("avatars c");
    let other = Arc::new(
        AppState::new_with_dirs(
            other_database,
            Some(TLS_FINGERPRINT),
            blobs.path(),
            avatars.path(),
        )
        .expect("other boot"),
    );
    let (status, info_c) =
        call_with_capabilities(&other, "/v1/server", Some("pq-signatures")).await;
    assert_eq!(status, StatusCode::OK, "other boot failed: {info_c}");
    V2Hello::from_info(&info_c)
        .verify(None)
        .expect("other boot v2 hello verifies");
    assert_ne!(
        info_a["pq_server_pub"], info_c["pq_server_pub"],
        "a different server seed must derive a different ML-DSA-65 key"
    );
}
