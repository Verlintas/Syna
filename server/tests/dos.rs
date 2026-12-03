//! Resource-exhaustion regression tests for the relay API.
//!
//! These drive the Axum router in-process and cover the envelope size ceiling
//! and per-identity send token bucket. Nonce replay/expiry tests live in the
//! `api` unit tests where the signing key is available.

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
use syna_core::envelope::{Envelope, EnvelopeType, Header, RatchetHeader};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::{MessageId, SynaId};
use syna_server::api::{AppState, app};
use tempfile::TempDir;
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
        };
        Self { identity, bundle }
    }
}

struct TestEnv {
    _blobs: TempDir,
    _avatars: TempDir,
    state: Arc<AppState>,
    party: Party,
    token: String,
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
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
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
        _blobs: blobs,
        _avatars: avatars,
        state,
        party,
        token,
    }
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
            &format!("/v1/mailboxes/{}/envelopes", mailbox.to_hex()),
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
