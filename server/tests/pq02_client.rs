//! PQ-02/PQ-03 client round trip against the real relay.
//!
//! The FFI generates a v2 bundle, a PQSPK, and a batch of PQ one-time prekeys;
//! the relay admits, stores, and serves them; a different local identity then
//! fetches the served bundle and establishes a suite-2 session with the owner's
//! exact PQ secrets. This exercises the same FFI entry points the Android
//! client calls, not a hand-built core bundle.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use syna_core::crypto;
use syna_core::prekey::{PQ_ONE_TIME_PREKEY_ID_FLAG, PreKeyBundle};
use syna_ffi::{
    accept_session, create_local_identity, initiate_pqxdh_session, sign_admission,
    verify_prekey_bundle_v2,
};
use syna_server::api::{AppState, app};
use tower::ServiceExt;

fn encode_hex(bytes: &[u8]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len() * 2);
    for &byte in bytes {
        output.push(char::from(DIGITS[usize::from(byte >> 4)]));
        output.push(char::from(DIGITS[usize::from(byte & 0x0f)]));
    }
    output
}

fn encode_b64(bytes: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(bytes)
}

fn decode_b64(value: &str) -> Vec<u8> {
    URL_SAFE_NO_PAD.decode(value).expect("base64url value")
}

fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .expect("system clock after epoch")
        .as_millis() as u64
}

fn request(
    method: &str,
    uri: impl AsRef<str>,
    token: Option<&str>,
    capabilities: Option<&str>,
    body: Option<&Value>,
) -> Request<Body> {
    let mut builder = Request::builder().method(method).uri(uri.as_ref());
    if let Some(token) = token {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    if let Some(capabilities) = capabilities {
        builder = builder.header("x-syna-capabilities", capabilities);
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

async fn challenge(state: &Arc<AppState>) -> (String, [u8; 32]) {
    let (status, body) = call(state, request("GET", "/v1/server", None, None, None)).await;
    assert_eq!(status, StatusCode::OK, "GET /v1/server failed: {body}");
    let capabilities = body["capabilities"].as_str().expect("capabilities");
    assert!(
        capabilities.split(',').any(|token| token == "pqxdh"),
        "the relay must advertise pqxdh: {capabilities}"
    );
    assert!(
        capabilities
            .split(',')
            .any(|token| token == "pq-signatures"),
        "the relay must advertise pq-signatures: {capabilities}"
    );
    let nonce = body["nonce"].as_str().expect("server nonce").to_owned();
    let mut bytes = [0_u8; 32];
    for (index, chunk) in nonce.as_bytes().as_chunks::<2>().0.iter().enumerate() {
        bytes[index] =
            u8::from_str_radix(std::str::from_utf8(chunk).unwrap(), 16).expect("hex nonce");
    }
    (nonce, bytes)
}

#[tokio::test]
async fn android_ffi_v2_bundle_is_uploaded_served_and_establishes_suite_two() {
    let blobs = tempfile::tempdir().expect("blob dir");
    let avatars = tempfile::tempdir().expect("avatar dir");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    let server_id = state.server_id();
    let server_hex = encode_hex(&server_id);
    let now = now_ms();

    // Bob runs the same FFI generation path the Android client uses.
    let bob = create_local_identity("Bob".to_owned(), now).expect("create Bob");
    let first_pq_opk = PQ_ONE_TIME_PREKEY_ID_FLAG | 1;
    let material = bob
        .create_prekeys_v2(
            server_hex.clone(),
            1,
            2,
            3,
            first_pq_opk,
            2,
            now,
            86_400_000,
        )
        .expect("v2 prekeys");
    assert!(material.one_time_prekey_secret.is_none());

    // Admission uploads the v2 bundle (this is itself a v2 prekey upload).
    let (admission_nonce_hex, admission_nonce) = challenge(&state).await;
    let digest = crypto::sha256(&material.bundle);
    let admission_signature = sign_admission(
        bob.clone(),
        server_id.to_vec(),
        admission_nonce.to_vec(),
        "setup".to_owned(),
        None,
        digest.to_vec(),
    )
    .expect("admission signature");
    let (status, body) = call(
        &state,
        request(
            "POST",
            "/v1/setup",
            None,
            None,
            Some(&json!({
                "bundle": encode_b64(&material.bundle),
                "code": state.setup_code(),
                "nonce": admission_nonce_hex,
                "signature": encode_hex(&admission_signature),
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "v2 setup failed: {body}");

    // Authenticate the owner so the additive prekey update and fetch work.
    let (auth_nonce_hex, auth_nonce) = challenge(&state).await;
    let auth_signature = bob
        .sign_auth(
            server_hex.clone(),
            auth_nonce.to_vec(),
            vec![0x42_u8; 32],
            vec![0_u8; 32],
        )
        .expect("auth signature");
    let (status, body) = call(
        &state,
        request(
            "POST",
            "/v1/auth",
            None,
            None,
            Some(&json!({
                "syna_id": bob.syna_id_hex(),
                "device_id": 0,
                "nonce_s": auth_nonce_hex,
                "nonce_c": "42".repeat(32),
                "tls_exporter": "00".repeat(32),
                "signature": encode_hex(&auth_signature),
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "auth failed: {body}");
    let token = body["token"].as_str().expect("token").to_owned();

    // A refill adds a second PQ one-time prekey batch without rotating the SPK.
    let refill = bob
        .refill_pq_one_time_prekeys(
            material.bundle.clone(),
            server_hex.clone(),
            PQ_ONE_TIME_PREKEY_ID_FLAG | 10,
            2,
        )
        .expect("PQ refill");
    let (update_nonce_hex, update_nonce) = challenge(&state).await;
    let digest = crypto::sha256(&refill.bundle);
    let signature = bob
        .sign_prekey_update_v2(
            server_hex.clone(),
            update_nonce.to_vec(),
            "prekey".to_owned(),
            digest.to_vec(),
            false,
        )
        .expect("v2 update signature");
    let pq_batch: Vec<String> = refill
        .pq_one_time_prekeys
        .iter()
        .map(|item| encode_b64(&item.public))
        .collect();
    let (status, body) = call(
        &state,
        request(
            "PUT",
            "/v1/devices/0/prekeys",
            Some(&token),
            None,
            Some(&json!({
                "bundle": encode_b64(&refill.bundle),
                "signature": encode_hex(&signature.ed25519),
                "signature_pq": encode_hex(&signature.pq),
                "nonce": update_nonce_hex,
                "update_kind": "prekey",
                "pq_one_time_prekeys": pq_batch,
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "v2 update failed: {body}");

    // A non-negotiating fetch must not receive an unparseable v2 bundle.
    let (status, body) = call(
        &state,
        request(
            "GET",
            format!("/v1/keys/{}", bob.syna_id_hex()),
            Some(&token),
            None,
            None,
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "a v2 identity must require pq-signatures: {body}"
    );

    // The negotiating fetch returns a v2 bundle with a pooled PQ-OPK and the
    // relay's remaining/replenish signals.
    let (status, body) = call(
        &state,
        request(
            "GET",
            format!("/v1/keys/{}", bob.syna_id_hex()),
            Some(&token),
            Some("pq-signatures"),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "v2 fetch failed: {body}");
    let fetched = decode_b64(body["bundle"].as_str().expect("bundle"));
    let parsed = PreKeyBundle::from_bytes(&fetched).expect("served v2 bundle");
    assert!(parsed.is_pqxdh());
    assert!(parsed.pq_signed_prekey.is_some());
    let pq_opk_probe = parsed.pq_one_time_prekey.as_ref().expect("pooled PQ-OPK");
    assert!(body["remaining_pq_opks"].as_u64().is_some());
    assert_eq!(
        body["pq_replenish"], true,
        "the small pool must ask for a refill"
    );
    let info = verify_prekey_bundle_v2(fetched.clone(), server_hex.clone(), now, true)
        .expect("served v2 bundle verifies");
    assert!(info.pq_signatures);

    // Alice fetches the served bundle and initiates suite 2; Bob accepts with
    // the exact PQ seed/public record generated above.
    let alice = create_local_identity("Alice".to_owned(), now).expect("create Alice");
    let initiation = initiate_pqxdh_session(alice, fetched.clone(), server_hex.clone(), now)
        .expect("PQXDH initiation");
    assert_eq!(initiation.session().suite().expect("suite"), 2);

    let pq_material = material
        .pq_one_time_prekeys
        .iter()
        .chain(refill.pq_one_time_prekeys.iter())
        .find(|item| item.id == pq_opk_probe.id)
        .expect("served PQ-OPK secret");
    let bob_session = accept_session(
        bob,
        fetched,
        server_hex,
        material.signed_prekey_secret.clone(),
        material.one_time_prekey_secret.clone(),
        None,
        Some(material.pq_signed_prekey_secret.clone()),
        Some(pq_material.secret.clone()),
        Some(pq_material.public.clone()),
        initiation.envelope(),
        now,
        None,
    )
    .expect("PQXDH accept");
    assert_eq!(bob_session.suite().expect("suite"), 2);

    let envelope = initiation
        .session()
        .encrypt(b"v2 relay round trip".to_vec(), now + 1)
        .expect("encrypt");
    assert_eq!(
        bob_session.decrypt(envelope).expect("decrypt"),
        b"v2 relay round trip".to_vec()
    );
}
