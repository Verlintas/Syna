//! TST-03 server-side interop checks: the signed server hello.
//!
//! `docs/compatibility.toml` promises that the signed hello binds the server
//! ID, public key, nonce, and TLS fingerprint, and that a certificate rotation
//! keeps the Ed25519 identity. The TLS properties themselves are asserted in
//! `tls_hardening.rs`; this module pins the identity half:
//!
//! * a valid hello verifies against the pinned public key, ID, and pin;
//! * a missing or tampered signature fails closed;
//! * changing the declared server ID under an unchanged pin fails;
//! * changing the server public key fails;
//! * a fresh key that signs its own hello cannot replace the pinned identity,
//!   even when it copies the stored ID and pin.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::Value;
use syna_core::crypto::{self, ED25519_SIGNATURE_LEN};
use syna_core::server_hello::ServerHello;
use syna_core::server_identity::server_id_from_public;
use syna_server::api::{AppState, app};
use tower::ServiceExt;

const TLS_FINGERPRINT: [u8; 32] = [0x42; 32];

fn decode_hex<const N: usize>(value: &str) -> Result<[u8; N], String> {
    if value.len() != N * 2 {
        return Err(format!("unexpected hex length {}", value.len()));
    }
    let mut output = [0_u8; N];
    for (index, chunk) in value.as_bytes().as_chunks::<2>().0.iter().enumerate() {
        let pair = std::str::from_utf8(chunk).map_err(|_| "hex is not UTF-8")?;
        output[index] = u8::from_str_radix(pair, 16).map_err(|_| "hex digit")?;
    }
    Ok(output)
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

#[derive(Clone, Debug)]
struct Hello {
    server_id: [u8; 16],
    server_pub: [u8; 32],
    nonce: [u8; 32],
    tls_fingerprint: [u8; 32],
    signature: [u8; ED25519_SIGNATURE_LEN],
}

#[derive(Clone, Debug)]
struct PinnedIdentity {
    server_id: [u8; 16],
    server_pub: [u8; 32],
    tls_fingerprint: [u8; 32],
}

fn parse_hello(info: &Value) -> Result<Hello, String> {
    let field = |name: &str| -> Result<&str, String> {
        info.get(name)
            .and_then(Value::as_str)
            .ok_or_else(|| format!("missing {name}"))
    };
    Ok(Hello {
        server_id: decode_hex(field("server_id")?)?,
        server_pub: decode_hex(field("server_pub")?)?,
        nonce: decode_hex(field("nonce")?)?,
        tls_fingerprint: decode_hex(field("tls_fingerprint")?)?,
        // A client that requires a signed hello must fail when the field is
        // absent; the server always sends it, so only a hostile/stale relay
        // omits it.
        signature: decode_hex(field("hello_sig")?)?,
    })
}

fn verify_hello(hello: &Hello) -> Result<(), String> {
    ServerHello {
        server_id: &hello.server_id,
        server_pub: &hello.server_pub,
        nonce: &hello.nonce,
        tls_fingerprint: Some(&hello.tls_fingerprint),
        client_challenge: None,
        pq_public_key: None,
    }
    .verify(&hello.signature)
    .map_err(|error| error.to_string())
}

/// Mirrors the Android `requireServerIdentityBinding`: derive the ID from the
/// key, then require both the declared and saved values to match.
fn verify_pinned(hello: &Hello, pinned: &PinnedIdentity) -> Result<(), String> {
    if hello.tls_fingerprint != pinned.tls_fingerprint {
        return Err("the TLS certificate pin changed".to_owned());
    }
    if hello.server_pub != pinned.server_pub {
        return Err("the server public key changed".to_owned());
    }
    if server_id_from_public(&hello.server_pub) != hello.server_id {
        return Err("the signed identity fields do not match the public key".to_owned());
    }
    if hello.server_id != pinned.server_id {
        return Err("the server ID changed under an unchanged pin".to_owned());
    }
    verify_hello(hello)
}

fn pinned(hello: &Hello) -> PinnedIdentity {
    PinnedIdentity {
        server_id: hello.server_id,
        server_pub: hello.server_pub,
        tls_fingerprint: hello.tls_fingerprint,
    }
}

async fn live_hello() -> (Hello, PinnedIdentity) {
    let server = test_server();
    let (status, info) = call(&server.state, "/v1/server").await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    let hello = parse_hello(&info).expect("parse signed hello");
    let pinned = pinned(&hello);
    (hello, pinned)
}

#[tokio::test]
async fn signed_hello_verifies_against_the_pinned_identity_and_certificate() {
    let (hello, pinned) = live_hello().await;
    assert_eq!(hello.tls_fingerprint, TLS_FINGERPRINT);
    assert_eq!(hello.server_id, server_id_from_public(&hello.server_pub));
    verify_hello(&hello).expect("valid hello verifies");
    verify_pinned(&hello, &pinned).expect("valid hello matches the pinned identity");
}

#[tokio::test]
async fn missing_hello_signature_fails_closed() {
    let server = test_server();
    let (status, mut info) = call(&server.state, "/v1/server").await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    let object = info.as_object_mut().expect("server info object");
    object.remove("hello_sig");
    assert!(
        parse_hello(&info).is_err(),
        "a client that requires a signed hello must reject a response with no signature"
    );
}

#[tokio::test]
async fn invalid_hello_signature_is_rejected() {
    let (mut hello, _) = live_hello().await;
    hello.signature[0] ^= 1;
    assert!(
        verify_hello(&hello).is_err(),
        "a tampered hello signature must not verify"
    );
}

#[tokio::test]
async fn server_id_change_under_an_unchanged_pin_is_rejected() {
    let (mut hello, pinned) = live_hello().await;
    hello.server_id = [0xaa; 16];
    assert_eq!(
        hello.tls_fingerprint, pinned.tls_fingerprint,
        "the pin is deliberately unchanged"
    );
    assert!(
        verify_hello(&hello).is_err(),
        "the server ID must be derived from the signing key"
    );
    let error = verify_pinned(&hello, &pinned).expect_err("a changed server ID must fail");
    assert!(
        error.contains("public key") || error.contains("server ID"),
        "unexpected rejection reason: {error}"
    );
}

#[tokio::test]
async fn changed_server_public_key_is_rejected() {
    let (mut hello, pinned) = live_hello().await;
    let attacker = crypto::Ed25519KeyPair::generate().expect("attacker key");
    hello.server_pub = attacker.public_bytes();
    assert!(
        verify_hello(&hello).is_err(),
        "a changed server_pub must not verify under the declared server ID"
    );
    let error = verify_pinned(&hello, &pinned).expect_err("a changed server_pub must fail");
    assert!(
        error.contains("public key"),
        "unexpected rejection reason: {error}"
    );
}

#[tokio::test]
async fn fresh_key_signed_hello_cannot_replace_the_pinned_identity() {
    let (trusted, pinned) = live_hello().await;

    // The attacker controls the pinned TLS certificate but not the saved
    // Ed25519 identity. They mint a fresh key, copy the saved server ID and
    // pin into the transcript, and sign it themselves. The signature is valid
    // for the new key; only deriving the identity from the key and comparing
    // it with the saved value distinguishes the substitution.
    let attacker = crypto::Ed25519KeyPair::generate().expect("attacker key");
    let attacker_pub = attacker.public_bytes();
    let attacker_id = server_id_from_public(&attacker_pub);
    let nonce = trusted.nonce;
    let tls_fingerprint = trusted.tls_fingerprint;
    let forged = ServerHello {
        // A copied server ID would fail `verify` because it does not match the
        // attacker key, so the attacker uses the ID derived from their own key.
        server_id: &attacker_id,
        server_pub: &attacker_pub,
        nonce: &nonce,
        tls_fingerprint: Some(&tls_fingerprint),
        client_challenge: None,
        pq_public_key: None,
    };
    let signature = attacker.sign(&crypto::domain_separator(
        "server-hello",
        &forged.signing_bytes().expect("signing bytes"),
    ));
    forged
        .verify(&signature)
        .expect("the forged hello is cryptographically valid for the attacker key");

    let forged_hello = Hello {
        server_id: attacker_id,
        server_pub: attacker_pub,
        nonce,
        tls_fingerprint,
        signature,
    };
    let error = verify_pinned(&forged_hello, &pinned)
        .expect_err("a fresh key must not replace the pinned identity");
    assert!(
        error.contains("public key"),
        "the rejection must name the changed identity key: {error}"
    );
}
