//! Regression tests for relay storage, fetch, prekey-update, and avatar
//! hardening added by the 2026-12-04 audit.

use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::envelope::{Envelope, EnvelopeType, EnvelopeV2, Header, RatchetHeader};
use syna_core::identity::{AvatarRef, Identity, IdentityDoc};
use syna_core::prekey::{
    OneTimePreKeyRecord, PQ_ONE_TIME_PREKEY_ID_FLAG, PREKEY_BUNDLE_VERSION,
    PREKEY_BUNDLE_VERSION_V2, PqOneTimePreKey, PqOneTimePreKeyRecord, PqSignedPreKey,
    PqSignedPreKeyRecord, PreKeyBundle, PrekeyUpdateKind, PrekeyUpdateTranscript,
    SignedPreKeyRecord,
};
use syna_core::{MessageId, SynaId};
use syna_server::api::{AppState, StorageLimits, app, counters};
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

async fn call(state: &Arc<AppState>, request: Request<Body>) -> (StatusCode, Value, Vec<u8>) {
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
    let body = if bytes.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&bytes).unwrap_or(Value::Null)
    };
    (status, body, bytes)
}

struct Party {
    identity: Identity,
    bundle: PreKeyBundle,
    token: String,
}

struct TestEnv {
    _blobs: tempfile::TempDir,
    _avatars: tempfile::TempDir,
    blob_dir: std::path::PathBuf,
    avatar_dir: std::path::PathBuf,
    state: Arc<AppState>,
    owner: Party,
}

async fn test_env(limits: StorageLimits) -> TestEnv {
    test_env_for(
        Identity::generate().expect("identity"),
        limits,
        |state, identity| {
            let doc = identity.document("Owner", None, 0, now_ms()).unwrap();
            let spk =
                SignedPreKeyRecord::create(identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
            let opk = OneTimePreKeyRecord::create(identity, 2).unwrap();
            PreKeyBundle {
                version: PREKEY_BUNDLE_VERSION,
                syna_id: identity.syna_id(),
                device_id: DEVICE_ID,
                identity_doc: doc.to_bytes().unwrap(),
                signed_prekey: spk.public,
                one_time_prekey: Some(opk.public),
                server_id: state.server_id(),
                pq_signed_prekey: None,
                pq_one_time_prekey: None,
            }
        },
    )
    .await
}

async fn test_env_v2_only() -> TestEnv {
    let identity = Identity::generate().expect("identity");
    test_env_for_mode(
        identity,
        StorageLimits::default(),
        true,
        false,
        |state, identity| {
            let doc = identity
                .document_v2("Owner", None, 0, now_ms())
                .expect("v2 document");
            let spk = SignedPreKeyRecord::create_v2(identity, 1, now_ms(), now_ms() + 3_600_000)
                .expect("SPK");
            let pqspk =
                PqSignedPreKeyRecord::create_v2(identity, 1, now_ms(), now_ms() + 3_600_000)
                    .expect("PQSPK");
            let pqopk = PqOneTimePreKeyRecord::create_v2(identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2)
                .expect("PQ-OPK");
            PreKeyBundle {
                version: PREKEY_BUNDLE_VERSION_V2,
                syna_id: identity.syna_id(),
                device_id: DEVICE_ID,
                identity_doc: doc.to_bytes().unwrap(),
                signed_prekey: spk.public,
                one_time_prekey: None,
                server_id: state.server_id(),
                pq_signed_prekey: Some(pqspk.public),
                pq_one_time_prekey: Some(pqopk.public),
            }
        },
    )
    .await
}

async fn test_env_sealed() -> TestEnv {
    let identity = Identity::generate().expect("identity");
    test_env_for_mode(
        identity,
        StorageLimits::default(),
        true,
        true,
        |state, identity| {
            let doc = identity
                .document_v2("Owner", None, 0, now_ms())
                .expect("v2 document");
            let spk = SignedPreKeyRecord::create_v2(identity, 1, now_ms(), now_ms() + 3_600_000)
                .expect("SPK");
            let pqspk =
                PqSignedPreKeyRecord::create_v2(identity, 1, now_ms(), now_ms() + 3_600_000)
                    .expect("PQSPK");
            let pqopk = PqOneTimePreKeyRecord::create_v2(identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2)
                .expect("PQ-OPK");
            PreKeyBundle {
                version: PREKEY_BUNDLE_VERSION_V2,
                syna_id: identity.syna_id(),
                device_id: DEVICE_ID,
                identity_doc: doc.to_bytes().unwrap(),
                signed_prekey: spk.public,
                one_time_prekey: None,
                server_id: state.server_id(),
                pq_signed_prekey: Some(pqspk.public),
                pq_one_time_prekey: Some(pqopk.public),
            }
        },
    )
    .await
}

/// Registers `identity` with `bundle` (v1 or v2) and returns an authenticated
/// environment. The bundle is built inside so it can bind `state.server_id()`.
async fn test_env_for<F>(identity: Identity, limits: StorageLimits, build: F) -> TestEnv
where
    F: FnOnce(&Arc<AppState>, &Identity) -> PreKeyBundle,
{
    test_env_for_mode(identity, limits, false, false, build).await
}

async fn test_env_for_mode<F>(
    identity: Identity,
    limits: StorageLimits,
    v2_only: bool,
    sealed: bool,
    build: F,
) -> TestEnv
where
    F: FnOnce(&Arc<AppState>, &Identity) -> PreKeyBundle,
{
    let blobs = tempfile::tempdir().expect("blob dir");
    let avatars = tempfile::tempdir().expect("avatar dir");
    let blob_dir = blobs.path().to_path_buf();
    let avatar_dir = avatars.path().to_path_buf();
    let mut state =
        AppState::new_with_dirs_and_limits(":memory:", None, &blob_dir, &avatar_dir, 180, limits)
            .expect("in-memory server");
    state.set_require_v2_envelopes(v2_only);
    state.set_sealed_sender_enabled(sealed);
    let state = Arc::new(state);
    let bundle = build(&state, &identity);
    let bundle_bytes = bundle.to_bytes().unwrap();
    let (_, info, _) = call(&state, request("GET", "/v1/server", None, None)).await;
    let nonce: [u8; 32] = decode_hex(info["nonce"].as_str().unwrap());
    let hash = crypto::sha256(&bundle_bytes);
    let signature = AdmissionTranscript {
        server_id: &state.server_id(),
        nonce: &nonce,
        mode: AdmissionMode::Setup,
        invite_id: None,
        bundle_sha256: &hash,
    }
    .sign(&identity)
    .unwrap();
    let (status, response, _) = call(
        &state,
        request(
            "POST",
            "/v1/setup",
            None,
            Some(&json!({
                "bundle": encode_b64(&bundle_bytes),
                "code": state.setup_code(),
                "nonce": encode_hex(&nonce),
                "signature": encode_hex(&signature),
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "setup failed: {response}");

    let (_, info, _) = call(&state, request("GET", "/v1/server", None, None)).await;
    let server_nonce: [u8; 32] = decode_hex(info["nonce"].as_str().unwrap());
    let client_nonce = [0x33_u8; 32];
    let exporter = [0_u8; 32];
    let syna_id = identity.syna_id();
    let signature = AuthTranscript {
        server_id: &state.server_id(),
        syna_id: &syna_id,
        device_id: DEVICE_ID,
        server_nonce: &server_nonce,
        client_nonce: &client_nonce,
        tls_exporter: &exporter,
    }
    .sign(&identity)
    .unwrap();
    let (status, response, _) = call(
        &state,
        request(
            "POST",
            "/v1/auth",
            None,
            Some(&json!({
                "syna_id": syna_id.to_hex(),
                "device_id": DEVICE_ID,
                "nonce_s": encode_hex(&server_nonce),
                "nonce_c": encode_hex(&client_nonce),
                "tls_exporter": encode_hex(&exporter),
                "signature": encode_hex(&signature),
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "auth failed: {response}");
    let token = response["token"].as_str().unwrap().to_owned();
    TestEnv {
        _blobs: blobs,
        _avatars: avatars,
        blob_dir,
        avatar_dir,
        state,
        owner: Party {
            identity,
            bundle,
            token,
        },
    }
}

fn envelope(sender: SynaId, recipient: SynaId, ciphertext_len: usize) -> Envelope {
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
        ciphertext: vec![7_u8; ciphertext_len],
        signature: None,
    }
}

async fn send_envelope(env: &TestEnv, index: u32, ciphertext_len: usize) -> (StatusCode, Value) {
    let mailbox = env.owner.identity.syna_id();
    let bytes = envelope(mailbox, mailbox, ciphertext_len)
        .to_bytes()
        .unwrap();
    let (status, body, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/envelopes",
            Some(&env.owner.token),
            Some(&json!({
                "envelope_id": format!("{index:032x}"),
                "mailbox_id": mailbox.to_hex(),
                "envelope": encode_b64(&bytes),
            })),
        ),
    )
    .await;
    (status, body)
}

fn signed_bundle_update(
    state: &Arc<AppState>,
    identity: &Identity,
    bundle: &PreKeyBundle,
    kind: &str,
    clear_opk: bool,
    nonce: [u8; 32],
) -> Value {
    let bundle_bytes = bundle.to_bytes().unwrap();
    let new_hash = crypto::sha256(&bundle_bytes);
    let signature = PrekeyUpdateTranscript {
        server_id: &state.server_id(),
        syna_id: &identity.syna_id(),
        device_id: DEVICE_ID,
        nonce: &nonce,
        update_kind: PrekeyUpdateKind::parse(kind).unwrap(),
        bundle_sha256: &new_hash,
        clear_one_time_prekey: clear_opk,
    }
    .sign(identity)
    .unwrap();
    json!({
        "bundle": encode_b64(&bundle_bytes),
        "nonce": encode_hex(&nonce),
        "signature": encode_hex(&signature),
        "update_kind": kind,
        "clear_one_time_prekey": clear_opk,
    })
}

async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let (_, info, _) = call(state, request("GET", "/v1/server", None, None)).await;
    decode_hex(info["nonce"].as_str().unwrap())
}

/// Fetches a bundle as a client that offered `pq-signatures`.
///
/// PQ-04 serves the stored v2 bundle only to a negotiating client; every test
/// using this helper is exercising the negotiated (upgraded) view.
async fn fetch_bundle_response(env: &TestEnv, uri: &str) -> (StatusCode, Value) {
    let mut request = request("GET", uri, Some(&env.owner.token), None);
    request.headers_mut().insert(
        "x-syna-capabilities",
        "pq-signatures".parse().expect("header value"),
    );
    let (status, body, _) = call(&env.state, request).await;
    (status, body)
}

#[tokio::test]
async fn prekey_fetch_reports_pool_state_and_fails_closed_on_request() {
    let env = test_env(StorageLimits::default()).await;
    let uri = format!("/v1/keys/{}", env.owner.identity.syna_id().to_hex());

    // The owner's bundle OPK is seeded into the pool and claimed once.
    let (status, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["remaining_opks"], 0);
    assert_eq!(body["replenish"], true);
    let first = PreKeyBundle::from_bytes(
        &URL_SAFE_NO_PAD
            .decode(body["bundle"].as_str().unwrap())
            .unwrap(),
    )
    .unwrap();
    assert!(first.one_time_prekey.is_some());

    // The pool is now empty: the plain fetch is an explicit `opk: null`, and a
    // caller that requires an OPK gets the documented 409 instead.
    let (status, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["remaining_opks"], 0);
    let second = PreKeyBundle::from_bytes(
        &URL_SAFE_NO_PAD
            .decode(body["bundle"].as_str().unwrap())
            .unwrap(),
    )
    .unwrap();
    assert!(second.one_time_prekey.is_none());

    let (status, body) = fetch_bundle_response(&env, &format!("{uri}?require_opk=true")).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "prekey_unavailable");
}

#[tokio::test]
async fn prekey_batch_upload_refills_the_pool() {
    let env = test_env(StorageLimits::default()).await;
    let identity = &env.owner.identity;
    let current = &env.owner.bundle;
    let uri = format!("/v1/keys/{}", identity.syna_id().to_hex());
    let (_, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(body["remaining_opks"], 0);

    // Upload five fresh OPKs in the additive batch alongside the bundle.
    let batch: Vec<String> = (10..=14)
        .map(|prekey_id| {
            let prekey = OneTimePreKeyRecord::create(identity, prekey_id).unwrap();
            encode_b64(&syna_core::cbor::encode(&prekey.public.to_value().unwrap()).unwrap())
        })
        .collect();
    let mut body = signed_bundle_update(
        &env.state,
        identity,
        current,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    body["one_time_prekeys"] = json!(batch);
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    // Each fetch claims exactly one key and the remaining count falls.
    let mut claimed = Vec::new();
    for expected_remaining in (0..5).rev() {
        let (status, body) = fetch_bundle_response(&env, &uri).await;
        assert_eq!(status, StatusCode::OK, "{body}");
        assert_eq!(body["remaining_opks"], expected_remaining);
        let bundle = PreKeyBundle::from_bytes(
            &URL_SAFE_NO_PAD
                .decode(body["bundle"].as_str().unwrap())
                .unwrap(),
        )
        .unwrap();
        claimed.push(bundle.one_time_prekey.expect("pooled key").id);
    }
    claimed.sort_unstable();
    assert_eq!(claimed, vec![10, 11, 12, 13, 14]);
    let (status, body) = fetch_bundle_response(&env, &format!("{uri}?require_opk=true")).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "prekey_unavailable");
}

/// Returns a v2 bundle for the env owner, reusing its current SPK and document.
fn v2_bundle_for(
    env: &TestEnv,
    pq_signed: PqSignedPreKey,
    pq_one_time: Option<PqOneTimePreKey>,
    one_time: Option<syna_core::prekey::OneTimePreKey>,
) -> PreKeyBundle {
    let current = &env.owner.bundle;
    PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION_V2,
        syna_id: current.syna_id,
        device_id: DEVICE_ID,
        identity_doc: current.identity_doc.clone(),
        signed_prekey: current.signed_prekey.clone(),
        one_time_prekey: one_time,
        server_id: env.state.server_id(),
        pq_signed_prekey: Some(pq_signed),
        pq_one_time_prekey: pq_one_time,
    }
}

fn decode_bundle_body(body: &Value) -> PreKeyBundle {
    PreKeyBundle::from_bytes(
        &URL_SAFE_NO_PAD
            .decode(body["bundle"].as_str().expect("bundle field"))
            .expect("base64 bundle"),
    )
    .expect("canonical bundle")
}

#[tokio::test]
async fn v2_prekey_upload_and_fetch_round_trip() {
    let env = test_env(StorageLimits::default()).await;
    let identity = &env.owner.identity;
    let pqspk = PqSignedPreKeyRecord::create(identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
    let pqopk = PqOneTimePreKeyRecord::create(identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2).unwrap();
    let v2 = v2_bundle_for(&env, pqspk.public.clone(), Some(pqopk.public.clone()), None);
    let body = signed_bundle_update(
        &env.state,
        identity,
        &v2,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    let uri = format!("/v1/keys/{}", identity.syna_id().to_hex());
    let (status, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["remaining_pq_opks"], 0);
    assert_eq!(body["pq_replenish"], true);
    let fetched = decode_bundle_body(&body);
    assert_eq!(fetched.version, PREKEY_BUNDLE_VERSION_V2);
    assert!(fetched.is_pqxdh());
    assert_eq!(fetched.pq_signed_prekey, Some(pqspk.public));
    assert_eq!(fetched.pq_one_time_prekey, Some(pqopk.public));

    // An exhausted PQ pool still serves v2 with the PQSPK last resort; it is
    // never downgraded to v1 material.
    let (status, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let fetched = decode_bundle_body(&body);
    assert_eq!(fetched.version, PREKEY_BUNDLE_VERSION_V2);
    assert!(fetched.pq_signed_prekey.is_some());
    assert!(fetched.pq_one_time_prekey.is_none());
    assert_eq!(body["remaining_pq_opks"], 0);

    let (status, body) = fetch_bundle_response(&env, &format!("{uri}?require_pq_opk=true")).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "pq_prekey_unavailable");
}

#[tokio::test]
async fn v2_prekey_upload_rejects_bad_pq_signatures_and_bindings() {
    let env = test_env(StorageLimits::default()).await;
    let identity = &env.owner.identity;
    let pqspk = PqSignedPreKeyRecord::create(identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
    let pqopk = PqOneTimePreKeyRecord::create(identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2).unwrap();
    let valid = v2_bundle_for(&env, pqspk.public.clone(), Some(pqopk.public.clone()), None);

    // A tampered PQSPK public key breaks the identity signature.
    let mut tampered = valid.clone();
    tampered.pq_signed_prekey.as_mut().unwrap().public[0] ^= 1;
    let body = signed_bundle_update(
        &env.state,
        identity,
        &tampered,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");

    // A tampered PQ-OPK signature is rejected too.
    let mut tampered = valid.clone();
    tampered.pq_one_time_prekey.as_mut().unwrap().signature[0] ^= 1;
    let body = signed_bundle_update(
        &env.state,
        identity,
        &tampered,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");

    // The PQSPK signature binds the Syna ID and device; a key signed by a
    // different identity cannot be smuggled into this bundle.
    let other = Identity::generate().unwrap();
    let foreign = PqSignedPreKeyRecord::create(&other, 1, now_ms(), now_ms() + 3_600_000).unwrap();
    let mut tampered = valid.clone();
    tampered.pq_signed_prekey = Some(foreign.public);
    let body = signed_bundle_update(
        &env.state,
        identity,
        &tampered,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");

    // PQXDH remains device 0 only, matching the core verifier.
    let mut tampered = valid;
    tampered.device_id = 1;
    let body = signed_bundle_update(
        &env.state,
        identity,
        &tampered,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");
}

#[tokio::test]
async fn v2_pq_opk_batch_refills_the_pool() {
    let env = test_env(StorageLimits::default()).await;
    let identity = &env.owner.identity;
    let pqspk = PqSignedPreKeyRecord::create(identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
    let v2 = v2_bundle_for(&env, pqspk.public.clone(), None, None);
    let body = signed_bundle_update(
        &env.state,
        identity,
        &v2,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    let batch: Vec<String> = (0..5)
        .map(|offset| {
            let prekey =
                PqOneTimePreKeyRecord::create(identity, PQ_ONE_TIME_PREKEY_ID_FLAG | (10 + offset))
                    .unwrap();
            encode_b64(&syna_core::cbor::encode(&prekey.public.to_value().unwrap()).unwrap())
        })
        .collect();
    let mut body = signed_bundle_update(
        &env.state,
        identity,
        &v2,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    body["pq_one_time_prekeys"] = json!(batch);
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    let uri = format!("/v1/keys/{}", identity.syna_id().to_hex());
    let mut claimed = Vec::new();
    for expected_remaining in (0..5).rev() {
        let (status, body) = fetch_bundle_response(&env, &uri).await;
        assert_eq!(status, StatusCode::OK, "{body}");
        assert_eq!(body["remaining_pq_opks"], expected_remaining);
        let bundle = decode_bundle_body(&body);
        assert_eq!(bundle.version, PREKEY_BUNDLE_VERSION_V2);
        claimed.push(bundle.pq_one_time_prekey.expect("pooled PQ key").id);
    }
    claimed.sort_unstable();
    assert_eq!(
        claimed,
        (10..15)
            .map(|offset| PQ_ONE_TIME_PREKEY_ID_FLAG | offset)
            .collect::<Vec<_>>()
    );
    let (status, body) = fetch_bundle_response(&env, &format!("{uri}?require_pq_opk=true")).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "pq_prekey_unavailable");
}

#[tokio::test]
async fn v1_bundle_cannot_carry_pq_one_time_prekeys() {
    let env = test_env(StorageLimits::default()).await;
    let identity = &env.owner.identity;
    let prekey = PqOneTimePreKeyRecord::create(identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 9).unwrap();
    let batch = [encode_b64(
        &syna_core::cbor::encode(&prekey.public.to_value().unwrap()).unwrap(),
    )];
    let mut body = signed_bundle_update(
        &env.state,
        identity,
        &env.owner.bundle,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    body["pq_one_time_prekeys"] = json!(batch);
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");
    assert_eq!(response["code"], "invalid_bundle");
}

#[tokio::test]
async fn v2_device_cannot_be_downgraded_to_v1() {
    let env = test_env(StorageLimits::default()).await;
    let identity = &env.owner.identity;
    let pqspk = PqSignedPreKeyRecord::create(identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
    let v2 = v2_bundle_for(&env, pqspk.public.clone(), None, None);
    let body = signed_bundle_update(
        &env.state,
        identity,
        &v2,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    let v1 = env.owner.bundle.clone();
    let body = signed_bundle_update(
        &env.state,
        identity,
        &v1,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::CONFLICT, "{response}");
    assert_eq!(response["code"], "prekey_version_rollback");

    // The device still serves v2.
    let uri = format!("/v1/keys/{}", identity.syna_id().to_hex());
    let (status, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(decode_bundle_body(&body).version, PREKEY_BUNDLE_VERSION_V2);
}

#[tokio::test]
async fn v1_client_still_gets_a_v1_bundle() {
    let env = test_env(StorageLimits::default()).await;
    let uri = format!("/v1/keys/{}", env.owner.identity.syna_id().to_hex());
    let (status, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["remaining_pq_opks"], 0);
    assert_eq!(body["pq_replenish"], false);
    let fetched = decode_bundle_body(&body);
    assert_eq!(fetched.version, PREKEY_BUNDLE_VERSION);
    assert!(!fetched.is_pqxdh());
    assert!(fetched.pq_signed_prekey.is_none());
    assert!(fetched.pq_one_time_prekey.is_none());
    assert!(fetched.one_time_prekey.is_some());
}

#[tokio::test]
async fn v2_pq_signed_prekey_rotation_cannot_roll_back() {
    let env = test_env(StorageLimits::default()).await;
    let identity = &env.owner.identity;
    let first = PqSignedPreKeyRecord::create(identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
    let second = PqSignedPreKeyRecord::create(identity, 2, now_ms(), now_ms() + 3_600_000).unwrap();
    let v2 = v2_bundle_for(&env, second.public.clone(), None, None);
    let body = signed_bundle_update(
        &env.state,
        identity,
        &v2,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    // A lower PQSPK generation is a rollback even when the classical SPK is
    // unchanged.
    let rollback = v2_bundle_for(&env, first.public, None, None);
    let body = signed_bundle_update(
        &env.state,
        identity,
        &rollback,
        "prekey",
        false,
        challenge(&env.state).await,
    );
    let (status, response) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::CONFLICT, "{response}");
    assert_eq!(response["code"], "prekey_rollback");

    // The current generation is still served.
    let uri = format!("/v1/keys/{}", identity.syna_id().to_hex());
    let (status, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(
        decode_bundle_body(&body).pq_signed_prekey,
        Some(second.public)
    );
}

#[tokio::test]
async fn v2_setup_is_normalized_and_retry_is_idempotent() {
    let identity = Identity::generate().unwrap();
    let env = test_env_for(identity, StorageLimits::default(), |state, identity| {
        let doc = identity.document("Owner", None, 0, now_ms()).unwrap();
        let spk = SignedPreKeyRecord::create(identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
        let opk = OneTimePreKeyRecord::create(identity, 2).unwrap();
        let pqspk =
            PqSignedPreKeyRecord::create(identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
        let pqopk =
            PqOneTimePreKeyRecord::create(identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2).unwrap();
        PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: identity.syna_id(),
            device_id: DEVICE_ID,
            identity_doc: doc.to_bytes().unwrap(),
            signed_prekey: spk.public,
            one_time_prekey: Some(opk.public),
            server_id: state.server_id(),
            pq_signed_prekey: Some(pqspk.public),
            pq_one_time_prekey: Some(pqopk.public),
        }
    })
    .await;
    let identity = &env.owner.identity;
    let uri = format!("/v1/keys/{}", identity.syna_id().to_hex());
    let (status, body) = fetch_bundle_response(&env, &uri).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let fetched = decode_bundle_body(&body);
    assert_eq!(fetched.version, PREKEY_BUNDLE_VERSION_V2);
    assert!(fetched.one_time_prekey.is_some());
    assert!(fetched.pq_one_time_prekey.is_some());

    // The stored v2 bundle is normalized (no inline one-time prekeys). A lost
    // admission response must still be retryable with the original upload.
    let bundle_bytes = env.owner.bundle.to_bytes().unwrap();
    let nonce = challenge(&env.state).await;
    let hash = crypto::sha256(&bundle_bytes);
    let signature = AdmissionTranscript {
        server_id: &env.state.server_id(),
        nonce: &nonce,
        mode: AdmissionMode::Setup,
        invite_id: None,
        bundle_sha256: &hash,
    }
    .sign(identity)
    .unwrap();
    let (status, response, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/setup",
            None,
            Some(&json!({
                "bundle": encode_b64(&bundle_bytes),
                "code": "",
                "nonce": encode_hex(&nonce),
                "signature": encode_hex(&signature),
            })),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "idempotent setup retry failed: {response}"
    );
    assert_eq!(response["role"], "owner");
}

async fn put_bundle(env: &TestEnv, body: &Value) -> (StatusCode, Value) {
    let (status, body, _) = call(
        &env.state,
        request(
            "PUT",
            "/v1/devices/0/prekeys",
            Some(&env.owner.token),
            Some(body),
        ),
    )
    .await;
    (status, body)
}

#[tokio::test]
async fn aggregate_storage_ledger_rejects_cross_resource_growth() {
    let env = test_env(StorageLimits {
        identity_bytes: 10_000,
        min_free_disk_bytes: 0,
    })
    .await;
    let (status, body) = send_envelope(&env, 1, 8 * 1024).await;
    assert_eq!(status, StatusCode::OK, "first envelope: {body}");
    let (status, body) = send_envelope(&env, 2, 8 * 1024).await;
    assert_eq!(
        status,
        StatusCode::INSUFFICIENT_STORAGE,
        "second envelope must exceed the aggregate budget: {body}"
    );
    assert_eq!(body["code"], "storage_quota_exceeded");
}

#[tokio::test]
async fn tiny_blob_reservations_are_charged_a_minimum_unit() {
    let env = test_env(StorageLimits {
        identity_bytes: 5_000,
        min_free_disk_bytes: 0,
    })
    .await;
    let (status, body, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/blobs/reserve",
            Some(&env.owner.token),
            Some(&json!({"ciphertext_size": 1})),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "first tiny reservation: {body}");
    let (status, body, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/blobs/reserve",
            Some(&env.owner.token),
            Some(&json!({"ciphertext_size": 1})),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::INSUFFICIENT_STORAGE,
        "4 KiB accounting must make the second tiny reservation exceed 5 KiB: {body}"
    );
    assert_eq!(body["code"], "storage_quota_exceeded");
}

#[tokio::test]
async fn disk_watermark_refuses_new_writes() {
    let env = test_env(StorageLimits {
        identity_bytes: 4 * 1024 * 1024 * 1024,
        min_free_disk_bytes: u64::MAX,
    })
    .await;
    let (status, body, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/blobs/reserve",
            Some(&env.owner.token),
            Some(&json!({"ciphertext_size": 1024})),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::INSUFFICIENT_STORAGE, "{body}");
    assert_eq!(body["code"], "relay_storage_full");
}

#[tokio::test]
async fn envelope_fetch_stops_at_the_byte_budget() {
    let env = test_env(StorageLimits::default()).await;
    for index in 0..5 {
        let (status, body) = send_envelope(&env, index, 900 * 1024).await;
        assert_eq!(status, StatusCode::OK, "send {index}: {body}");
    }
    let mailbox = env.owner.identity.syna_id();
    let (status, body, _) = call(
        &env.state,
        request(
            "GET",
            &format!("/v1/mailboxes/{}/envelopes?limit=50", mailbox.to_hex()),
            Some(&env.owner.token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let envelopes = body["envelopes"].as_array().unwrap();
    assert_eq!(
        envelopes.len(),
        4,
        "a 4 MiB page must not return five 900 KiB envelopes"
    );
}

#[tokio::test]
async fn prekey_updates_require_signature_and_reject_rollbacks() {
    let env = test_env(StorageLimits::default()).await;
    let identity = &env.owner.identity;
    let current = &env.owner.bundle;
    let doc = IdentityDoc::from_bytes(&current.identity_doc).unwrap();

    // No signature/nonce is rejected before any mutation.
    let (status, body) = put_bundle(
        &env,
        &json!({"bundle": encode_b64(&current.to_bytes().unwrap())}),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["code"], "invalid_prekey_signature");

    // A signed profile update at a higher version succeeds.
    let profile = identity
        .document("Owner Renamed", None, doc.profile_version + 1, now_ms())
        .unwrap();
    let mut updated = current.clone();
    updated.identity_doc = profile.to_bytes().unwrap();
    let nonce = challenge(&env.state).await;
    let signed_body = signed_bundle_update(&env.state, identity, &updated, "prekey", false, nonce);
    let (status, response) = put_bundle(&env, &signed_body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    // A lost 204 retry of the same profile bundle at the same version is an
    // idempotent success, even with a fresh nonce/signature.
    let nonce = challenge(&env.state).await;
    let idempotent_body =
        signed_bundle_update(&env.state, identity, &updated, "profile", false, nonce);
    let (status, response) = put_bundle(&env, &idempotent_body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    // A lost prekey-upload response retries the same generation; equal key ids
    // with identical public material are idempotent.
    let nonce = challenge(&env.state).await;
    let prekey_replay =
        signed_bundle_update(&env.state, identity, &updated, "prekey", false, nonce);
    let (status, response) = put_bundle(&env, &prekey_replay).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");

    // A changed document at the same profile version is still a rollback.
    let changed = identity
        .document(
            "Owner Renamed Again",
            None,
            doc.profile_version + 1,
            now_ms(),
        )
        .unwrap();
    let mut changed_bundle = updated.clone();
    changed_bundle.identity_doc = changed.to_bytes().unwrap();
    let nonce = challenge(&env.state).await;
    let changed_body = signed_bundle_update(
        &env.state,
        identity,
        &changed_bundle,
        "profile",
        false,
        nonce,
    );
    let (status, body) = put_bundle(&env, &changed_body).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "profile_rollback");

    // Replaying the same nonce is rejected.
    let (status, body) = put_bundle(&env, &signed_body).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "replay");

    // A fresh signature over the old profile version is a rollback.
    let nonce = challenge(&env.state).await;
    let old_body = signed_bundle_update(&env.state, identity, current, "prekey", false, nonce);
    let (status, body) = put_bundle(&env, &old_body).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "profile_rollback");

    // A decreasing signed-prekey generation is rejected even at a new profile
    // version.
    let now = now_ms();
    let low_spk = SignedPreKeyRecord::create(identity, 0, now, now + 3_600_000).unwrap();
    let profile = identity
        .document("Owner v3", None, doc.profile_version + 3, now)
        .unwrap();
    let mut rollback_prekey = updated.clone();
    rollback_prekey.identity_doc = profile.to_bytes().unwrap();
    rollback_prekey.signed_prekey = low_spk.public;
    let nonce = challenge(&env.state).await;
    let body = signed_bundle_update(
        &env.state,
        identity,
        &rollback_prekey,
        "prekey",
        false,
        nonce,
    );
    let (status, body) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "prekey_rollback");

    // Stripping the OPK requires the signed clear flag.
    let profile = identity
        .document("Owner v4", None, doc.profile_version + 4, now)
        .unwrap();
    let mut stripped = updated.clone();
    stripped.identity_doc = profile.to_bytes().unwrap();
    stripped.one_time_prekey = None;
    let nonce = challenge(&env.state).await;
    let body = signed_bundle_update(&env.state, identity, &stripped, "prekey", false, nonce);
    let (status, body) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "opk_clear_requires_signature");

    let nonce = challenge(&env.state).await;
    let body = signed_bundle_update(&env.state, identity, &stripped, "prekey", true, nonce);
    let (status, body) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");
}

const PNG: &[u8] = &[
    0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, b'I', b'H', b'D', b'R',
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
];

#[tokio::test]
async fn clearing_avatar_through_a_signed_document_removes_the_image() {
    let env = test_env(StorageLimits::default()).await;
    let (status, body, _) = call(
        &env.state,
        request("POST", "/v1/avatars", Some(&env.owner.token), None),
    )
    .await;
    assert_ne!(status, StatusCode::OK, "{body}");
    let response = app(Arc::clone(&env.state))
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/avatars")
                .header(header::AUTHORIZATION, format!("Bearer {}", env.owner.token))
                .body(Body::from(PNG.to_vec()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let bytes = response.into_body().collect().await.unwrap().to_bytes();
    let avatar: Value = serde_json::from_slice(&bytes).unwrap();
    let avatar_id = decode_hex::<16>(avatar["avatar_id"].as_str().unwrap());
    let avatar_hash = decode_hex::<32>(avatar["avatar_hash"].as_str().unwrap());

    let doc = IdentityDoc::from_bytes(&env.owner.bundle.identity_doc).unwrap();
    let committed = env
        .owner
        .identity
        .document(
            "Owner",
            Some(AvatarRef {
                id: avatar_id,
                hash: avatar_hash,
            }),
            doc.profile_version + 1,
            now_ms(),
        )
        .unwrap();
    let mut bundle = env.owner.bundle.clone();
    bundle.identity_doc = committed.to_bytes().unwrap();
    let nonce = challenge(&env.state).await;
    let body = signed_bundle_update(
        &env.state,
        &env.owner.identity,
        &bundle,
        "profile",
        false,
        nonce,
    );
    let (status, body) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");

    let avatar_uri = format!(
        "/v1/avatars/{}/{}",
        env.owner.identity.syna_id().to_hex(),
        avatar["avatar_id"].as_str().unwrap()
    );
    let (status, _, _) = call(
        &env.state,
        request("GET", &avatar_uri, Some(&env.owner.token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "committed avatar must be served");

    let cleared = env
        .owner
        .identity
        .document("Owner", None, doc.profile_version + 2, now_ms())
        .unwrap();
    let mut bundle = env.owner.bundle.clone();
    bundle.identity_doc = cleared.to_bytes().unwrap();
    let nonce = challenge(&env.state).await;
    let body = signed_bundle_update(
        &env.state,
        &env.owner.identity,
        &bundle,
        "profile",
        false,
        nonce,
    );
    let (status, body) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");
    let (status, _, _) = call(
        &env.state,
        request("GET", &avatar_uri, Some(&env.owner.token), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "clearing the signed avatar must remove the served image"
    );
}

fn make_old(path: &std::path::Path) {
    // `set_modified` needs a writable handle on Windows; do not truncate.
    let file = std::fs::OpenOptions::new()
        .write(true)
        .open(path)
        .expect("open file for timestamp");
    file.set_modified(SystemTime::now() - Duration::from_secs(2 * 24 * 60 * 60))
        .expect("set old modification time");
}

#[tokio::test]
async fn maintenance_collects_only_old_unreferenced_files() {
    let env = test_env(StorageLimits::default()).await;
    let old_blob = "ab".repeat(16);
    let fresh_blob = "cd".repeat(16);
    let old_avatar = "ef".repeat(16);
    let fresh_avatar = "01".repeat(16);

    let old_blob_path = env.blob_dir.join(&old_blob);
    let fresh_blob_path = env.blob_dir.join(&fresh_blob);
    std::fs::write(&old_blob_path, b"orphaned ciphertext").unwrap();
    std::fs::write(&fresh_blob_path, b"in-progress ciphertext").unwrap();
    make_old(&old_blob_path);

    let old_avatar_path = env.avatar_dir.join(&old_avatar);
    let fresh_avatar_path = env.avatar_dir.join(&fresh_avatar);
    std::fs::write(&old_avatar_path, PNG).unwrap();
    std::fs::write(&fresh_avatar_path, PNG).unwrap();
    make_old(&old_avatar_path);

    // A live reservation and a live avatar row must survive even when their
    // files have an old mtime for some unrelated reason.
    let (status, reserved, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/blobs/reserve",
            Some(&env.owner.token),
            Some(&json!({"ciphertext_size": 1024})),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "reserve failed: {reserved}");
    let referenced_blob = reserved["blob_id"].as_str().unwrap();
    let referenced_blob_path = env.blob_dir.join(referenced_blob);
    std::fs::write(&referenced_blob_path, vec![0_u8; 1024]).unwrap();
    make_old(&referenced_blob_path);

    let response = app(Arc::clone(&env.state))
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/avatars")
                .header(header::AUTHORIZATION, format!("Bearer {}", env.owner.token))
                .body(Body::from(PNG.to_vec()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let bytes = response.into_body().collect().await.unwrap().to_bytes();
    let avatar: Value = serde_json::from_slice(&bytes).unwrap();
    let referenced_avatar = avatar["avatar_id"].as_str().unwrap();
    let referenced_avatar_path = env.avatar_dir.join(referenced_avatar);
    make_old(&referenced_avatar_path);

    env.state.maintenance().await;

    assert!(
        !old_blob_path.exists(),
        "old unreferenced blob must be swept"
    );
    assert!(
        fresh_blob_path.exists(),
        "a fresh file must survive the safety age window"
    );
    assert!(
        referenced_blob_path.exists(),
        "a blob with a live reservation must never be swept"
    );
    assert!(
        !old_avatar_path.exists(),
        "old unreferenced avatar must be swept"
    );
    assert!(
        fresh_avatar_path.exists(),
        "a fresh avatar must survive the safety age window"
    );
    assert!(
        referenced_avatar_path.exists(),
        "an avatar with a pending row must never be swept"
    );
}

/// PQ-01/PQ-03: the relay advertises only capabilities it actually implements.
/// PQXDH is advertised because the relay now stores and serves v2 bundles; PQ
/// signatures, MLS PQ, and header confidentiality remain unimplemented.
#[tokio::test]
async fn server_info_advertises_only_implemented_capabilities() {
    let blob_dir = tempfile::tempdir().expect("blob dir");
    let avatar_dir = tempfile::tempdir().expect("avatar dir");
    let state = Arc::new(
        AppState::new_with_dirs_and_limits(
            ":memory:",
            None,
            blob_dir.path(),
            avatar_dir.path(),
            180,
            StorageLimits::default(),
        )
        .expect("state"),
    );

    let (status, info, _) = call(
        &state,
        request("GET", "/v1/server", None, None::<&serde_json::Value>),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    let capabilities = info["capabilities"].as_str().expect("capabilities string");
    let parsed = syna_core::capability::Capabilities::parse(capabilities)
        .expect("capabilities are a known token list");
    assert!(parsed.supports(syna_core::capability::CAPABILITY_PQ_TLS));
    assert!(parsed.supports(syna_core::capability::CAPABILITY_GROUP_CHECKPOINT));
    assert!(
        parsed.supports(syna_core::capability::CAPABILITY_PQXDH),
        "the relay serves v2 bundles, so it may advertise pqxdh: {capabilities}"
    );
    assert!(
        parsed.supports(syna_core::capability::CAPABILITY_PQ_SIGNATURES),
        "the relay serves v2 profiles/hellos and dual-signed updates, so it may \
         advertise pq-signatures: {capabilities}"
    );
    for unimplemented in [
        syna_core::capability::CAPABILITY_MLS_PQ,
        syna_core::capability::CAPABILITY_HEADER_CONFIDENTIALITY,
    ] {
        assert!(
            !parsed.supports(unimplemented),
            "relay must not advertise an unimplemented capability: {capabilities}"
        );
    }
}

#[tokio::test]
async fn v2_only_mode_rejects_v1_envelopes_and_v1_bundles() {
    let env = test_env_v2_only().await;

    // v1 envelope: 426 before any parsing/address check.
    let v2_required_before = counters().v2_required_total();
    let (status, body) = send_envelope(&env, 1, 128).await;
    assert_eq!(status, StatusCode::UPGRADE_REQUIRED, "{body}");
    assert_eq!(body["code"], "v2_required");
    assert!(counters().v2_required_total() > v2_required_before);

    // A non-negotiating client cannot fetch a v1 view.
    let uri = format!("/v1/keys/{}", env.owner.identity.syna_id().to_hex());
    let (status, body, _) = call(
        &env.state,
        request("GET", &uri, Some(&env.owner.token), None),
    )
    .await;
    assert_eq!(status, StatusCode::UPGRADE_REQUIRED, "{body}");

    // A v1 prekey update is refused before signature/state work.
    let identity = &env.owner.identity;
    let v1_doc = identity.document("Owner", None, 1, now_ms()).unwrap();
    let v1_spk = SignedPreKeyRecord::create(identity, 3, now_ms(), now_ms() + 3_600_000).unwrap();
    let v1_bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: identity.syna_id(),
        device_id: DEVICE_ID,
        identity_doc: v1_doc.to_bytes().unwrap(),
        signed_prekey: v1_spk.public,
        one_time_prekey: None,
        server_id: env.state.server_id(),
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    let body = signed_bundle_update(
        &env.state,
        identity,
        &v1_bundle,
        "profile",
        false,
        challenge(&env.state).await,
    );
    let (status, body) = put_bundle(&env, &body).await;
    assert_eq!(status, StatusCode::UPGRADE_REQUIRED, "{body}");

    // A v2 envelope is accepted and stored opaquely.
    let header = envelope(
        env.owner.identity.syna_id(),
        env.owner.identity.syna_id(),
        128,
    )
    .header;
    let v2 =
        EnvelopeV2::seal(&header, &env.owner.identity.dh_public(), vec![9_u8; 128], 0).unwrap();
    let (status, body, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/envelopes",
            Some(&env.owner.token),
            Some(&json!({
                "envelope_id": "00000000000000000000000000000002",
                "mailbox_id": env.owner.identity.syna_id().to_hex(),
                "envelope": encode_b64(&v2.to_bytes().unwrap()),
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
}

#[tokio::test]
async fn v2_only_mode_rejects_v1_setup_before_verification() {
    let blobs = tempfile::tempdir().expect("blob dir");
    let avatars = tempfile::tempdir().expect("avatar dir");
    let mut state = AppState::new_with_dirs_and_limits(
        ":memory:",
        None,
        blobs.path(),
        avatars.path(),
        180,
        StorageLimits::default(),
    )
    .expect("in-memory server");
    state.set_require_v2_envelopes(true);
    let state = Arc::new(state);
    let identity = Identity::generate().unwrap();
    let doc = identity.document("Owner", None, 0, now_ms()).unwrap();
    let spk = SignedPreKeyRecord::create(&identity, 1, now_ms(), now_ms() + 3_600_000).unwrap();
    let opk = OneTimePreKeyRecord::create(&identity, 2).unwrap();
    let bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: identity.syna_id(),
        device_id: DEVICE_ID,
        identity_doc: doc.to_bytes().unwrap(),
        signed_prekey: spk.public,
        one_time_prekey: Some(opk.public),
        server_id: state.server_id(),
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    let bytes = bundle.to_bytes().unwrap();
    let (_, info, _) = call(&state, request("GET", "/v1/server", None, None)).await;
    let nonce: [u8; 32] = decode_hex(info["nonce"].as_str().unwrap());
    let signature = AdmissionTranscript {
        server_id: &state.server_id(),
        nonce: &nonce,
        mode: AdmissionMode::Setup,
        invite_id: None,
        bundle_sha256: &crypto::sha256(&bytes),
    }
    .sign(&identity)
    .unwrap();
    let (status, body, _) = call(
        &state,
        request(
            "POST",
            "/v1/setup",
            None,
            Some(&json!({
                "bundle": encode_b64(&bytes),
                "code": state.setup_code(),
                "nonce": encode_hex(&nonce),
                "signature": encode_hex(&signature),
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::UPGRADE_REQUIRED, "{body}");
    assert_eq!(body["code"], "v2_required");
}

fn sealed_v2_envelope(
    sender: SynaId,
    recipient: SynaId,
    dh_public: &[u8; 32],
    nonce: u8,
) -> Vec<u8> {
    let mut header = envelope(sender, recipient, 0).header;
    header.message_id = MessageId::from_bytes([nonce; 16]);
    EnvelopeV2::seal(&header, dh_public, vec![nonce; 128], 0)
        .unwrap()
        .to_bytes()
        .unwrap()
}

async fn post_sealed(
    env: &TestEnv,
    token: &str,
    envelope_id: &str,
    mailbox: SynaId,
    bytes: &[u8],
) -> (StatusCode, Value) {
    let (status, body, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/sealed/envelopes",
            None,
            Some(&json!({
                "token": token,
                "envelope_id": envelope_id,
                "mailbox_id": mailbox.to_hex(),
                "envelope": encode_b64(bytes),
            })),
        ),
    )
    .await;
    (status, body)
}

#[tokio::test]
async fn sealed_delivery_tokens_are_single_use_and_v2_only() {
    let env = test_env_sealed().await;
    let owner = env.owner.identity.syna_id();
    let (status, issued, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/sealed/tokens",
            Some(&env.owner.token),
            Some(&json!({ "count": 2 })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{issued}");
    let tokens: Vec<String> = issued["tokens"]
        .as_array()
        .unwrap()
        .iter()
        .map(|value| value.as_str().unwrap().to_owned())
        .collect();
    assert_eq!(tokens.len(), 2);

    let bytes = sealed_v2_envelope(owner, owner, &env.owner.identity.dh_public(), 1);
    let (status, body) = post_sealed(&env, &tokens[0], "aa", owner, &bytes).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let seq = body["seq"].as_u64().unwrap();
    // The same token + envelope id + bytes is an idempotent retry.
    let (status, body) = post_sealed(&env, &tokens[0], "aa", owner, &bytes).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["seq"].as_u64().unwrap(), seq);
    // A different envelope with the used token is rejected.
    let other = sealed_v2_envelope(owner, owner, &env.owner.identity.dh_public(), 2);
    let (status, body) = post_sealed(&env, &tokens[0], "bb", owner, &other).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["code"], "sealed_token_used");
    // A v1 envelope is refused even with a valid token.
    let v1 = envelope(owner, owner, 64).to_bytes().unwrap();
    let (status, body) = post_sealed(&env, &tokens[1], "cc", owner, &v1).await;
    assert_eq!(status, StatusCode::UPGRADE_REQUIRED, "{body}");
    assert_eq!(body["code"], "v2_required");
    // Unknown token.
    let unknown = encode_b64(&[0xEE_u8; 32]);
    let (status, body) = post_sealed(&env, &unknown, "dd", owner, &bytes).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED, "{body}");
    assert_eq!(body["code"], "invalid_sealed_token");
}

#[tokio::test]
async fn sealed_tokens_revoke_and_capability_gate() {
    let env = test_env_sealed().await;
    let owner = env.owner.identity.syna_id();
    let (status, issued, _) = call(
        &env.state,
        request(
            "POST",
            "/v1/sealed/tokens",
            Some(&env.owner.token),
            Some(&json!({ "count": 1 })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{issued}");
    let token = issued["tokens"][0].as_str().unwrap().to_owned();
    let (status, _, _) = call(
        &env.state,
        request("DELETE", "/v1/sealed/tokens", Some(&env.owner.token), None),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let bytes = sealed_v2_envelope(owner, owner, &env.owner.identity.dh_public(), 3);
    let (status, body) = post_sealed(&env, &token, "ee", owner, &bytes).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED, "{body}");

    // Capability is advertised only to a client that offers sealed-sender.
    let plain = request("GET", "/v1/server", None, None);
    let (_, plain_info, _) = call(&env.state, plain).await;
    assert!(
        !plain_info["capabilities"]
            .as_str()
            .unwrap()
            .contains("sealed-sender")
    );
    let mut offered = request("GET", "/v1/server", None, None);
    offered
        .headers_mut()
        .insert("x-syna-capabilities", "sealed-sender".parse().unwrap());
    let (_, offered_info, _) = call(&env.state, offered).await;
    assert!(
        offered_info["capabilities"]
            .as_str()
            .unwrap()
            .contains("sealed-sender")
    );
}
