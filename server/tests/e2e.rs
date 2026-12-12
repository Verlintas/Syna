//! End-to-end M1 relay test with real Syna core identities and sessions.
//!
//! The test drives the Axum router in-process with `tower::ServiceExt::oneshot`
//! and covers admission, authentication, prekey delivery, encrypted mailbox
//! traffic in both directions, and mailbox authorization.

use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use syna_core::SynaId;
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::envelope::{Envelope, EnvelopeType};
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, PrekeyUpdateKind,
    PrekeyUpdateTranscript, SignedPreKeyRecord,
};
use syna_core::session;
use syna_server::api::{AppState, app};
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const ALICE_CLIENT_NONCE: [u8; 32] = [0x11; 32];
const BOB_CLIENT_NONCE: [u8; 32] = [0x22; 32];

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

/// State a device keeps locally across admission, auth, and session setup.
struct Party {
    identity: Identity,
    doc: IdentityDoc,
    signed_prekey: SignedPreKeyRecord,
    one_time_prekey: OneTimePreKeyRecord,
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
            doc,
            signed_prekey,
            one_time_prekey,
            bundle,
            token: None,
        }
    }

    fn token(&self) -> &str {
        self.token.as_deref().expect("party is authenticated")
    }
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

/// Calls GET /v1/server and checks the pinned server identity fields.
async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let (status, info) = call(state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    let server_id: [u8; 16] = decode_hex(info["server_id"].as_str().expect("server_id"));
    let fingerprint: [u8; 16] = decode_hex(info["fingerprint"].as_str().expect("fingerprint"));
    assert_eq!(server_id, state.server_id());
    assert_eq!(fingerprint, state.fingerprint());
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
    let (status, response) = call(state, request("POST", path, None, Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "{path} failed: {response}");
    response
}

async fn create_invite(state: &Arc<AppState>, token: &str) -> Value {
    let (status, response) = call(state, request("POST", "/v1/invites", Some(token), None)).await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {response}");
    response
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
    let (status, response) = call(state, request("POST", "/v1/auth", None, Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "auth failed: {response}");
    assert!(
        response["expires_at"].as_u64().expect("expires_at") > now_ms(),
        "token must not already be expired"
    );
    response["token"].as_str().expect("token").to_owned()
}

async fn fetch_bundle(state: &Arc<AppState>, token: &str, syna_id: SynaId) -> PreKeyBundle {
    let uri = format!("/v1/keys/{}", syna_id.to_hex());
    let (status, response) = call(state, request("GET", uri, Some(token), None)).await;
    assert_eq!(status, StatusCode::OK, "bundle fetch failed: {response}");
    let bytes = decode_b64(response["bundle"].as_str().expect("bundle"));
    PreKeyBundle::from_bytes(&bytes).expect("prekey bundle")
}

async fn send_envelope(
    state: &Arc<AppState>,
    token: &str,
    mailbox_id: SynaId,
    envelope_id: &str,
    envelope: &Envelope,
) -> u64 {
    let body = json!({
        "envelope_id": envelope_id,
        "mailbox_id": mailbox_id.to_hex(),
        "envelope": encode_b64(&envelope.to_bytes().expect("envelope bytes")),
    });
    let (status, response) = call(
        state,
        request("POST", "/v1/envelopes", Some(token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "send failed: {response}");
    response["seq"].as_u64().expect("seq")
}

struct FetchedEnvelope {
    seq: u64,
    envelope: Envelope,
}

async fn fetch_mailbox(
    state: &Arc<AppState>,
    token: &str,
    mailbox_id: SynaId,
    after_seq: u64,
) -> Vec<FetchedEnvelope> {
    let uri = format!(
        "/v1/mailboxes/{}/envelopes?after_seq={after_seq}&limit=50",
        mailbox_id.to_hex()
    );
    let (status, response) = call(state, request("GET", uri, Some(token), None)).await;
    assert_eq!(status, StatusCode::OK, "fetch failed: {response}");
    response["envelopes"]
        .as_array()
        .expect("envelopes array")
        .iter()
        .map(|item| FetchedEnvelope {
            seq: item["seq"].as_u64().expect("seq"),
            envelope: Envelope::from_bytes(&decode_b64(
                item["envelope"].as_str().expect("envelope"),
            ))
            .expect("relayed envelope"),
        })
        .collect()
}

async fn ack_mailbox(
    state: &Arc<AppState>,
    token: &str,
    mailbox_id: SynaId,
    up_to_seq: u64,
) -> usize {
    let body = json!({ "up_to_seq": up_to_seq });
    let uri = format!("/v1/mailboxes/{}/acks", mailbox_id.to_hex());
    let (status, response) = call(state, request("POST", uri, Some(token), Some(&body))).await;
    assert_eq!(status, StatusCode::OK, "ack failed: {response}");
    response["acked"].as_u64().expect("acked") as usize
}

#[tokio::test]
async fn m1_relay_end_to_end() {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    let _avatars = avatars;
    let server_id = state.server_id();
    let mut alice = Party::new("Alice", server_id);
    let mut bob = Party::new("Bob", server_id);

    // 1. Owner setup.
    let alice_admission = admit(&state, "/v1/setup", &alice, state.setup_code()).await;
    assert_eq!(alice_admission["role"], "owner");
    assert_eq!(
        alice_admission["syna_id"],
        alice.identity.syna_id().to_hex()
    );

    // 2. Issue both challenges before authenticating either party, then create
    // an owner invite and admit Bob. This only works if the server keeps
    // multiple pending nonces.
    let alice_nonce = challenge(&state).await;
    let bob_nonce = challenge(&state).await;
    assert_ne!(
        alice_nonce, bob_nonce,
        "each /v1/server call must issue a distinct nonce"
    );
    alice.token = Some(authenticate(&state, &alice, alice_nonce, ALICE_CLIENT_NONCE).await);
    let invite = create_invite(&state, alice.token()).await;
    let bob_admission = admit(
        &state,
        "/v1/invites/redeem",
        &bob,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    assert_eq!(bob_admission["role"], "member");
    assert_eq!(bob_admission["syna_id"], bob.identity.syna_id().to_hex());
    bob.token = Some(authenticate(&state, &bob, bob_nonce, BOB_CLIENT_NONCE).await);

    // The owner sees the bounded member directory; a member does not.
    let (status, members) = call(
        &state,
        request("GET", "/v1/members", Some(alice.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "member list failed: {members}");
    let members = members["members"].as_array().expect("members");
    assert_eq!(members.len(), 2);
    for member in members {
        assert!(
            member.get("display_name").is_none() && member.get("avatar_id").is_none(),
            "the owner view must not expose profile metadata: {member}"
        );
    }
    assert_eq!(members[0]["syna_id"], alice.identity.syna_id().to_hex());
    assert_eq!(members[0]["role"], "owner");
    assert_eq!(members[1]["syna_id"], bob.identity.syna_id().to_hex(),);
    assert_eq!(members[1]["role"], "member");
    let (status, _) = call(
        &state,
        request("GET", "/v1/members", Some(bob.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);

    // 3. The first bundle fetch includes Bob's OPK; the next one is SPK-only.
    let first_bundle = fetch_bundle(&state, alice.token(), bob.identity.syna_id()).await;
    assert_eq!(first_bundle.syna_id, bob.identity.syna_id());
    assert_eq!(
        first_bundle.one_time_prekey.as_ref(),
        Some(&bob.one_time_prekey.public),
        "first bundle fetch must include the stored one-time prekey"
    );
    first_bundle
        .verify(&server_id, now_ms())
        .expect("first bundle verifies");

    let second_bundle = fetch_bundle(&state, alice.token(), bob.identity.syna_id()).await;
    assert!(
        second_bundle.one_time_prekey.is_none(),
        "second bundle fetch must be SPK-only"
    );
    assert_eq!(second_bundle.signed_prekey, first_bundle.signed_prekey);
    second_bundle
        .verify(&server_id, now_ms())
        .expect("second bundle verifies");

    // A profile-only re-upload of the same bundle must not re-serve the OPK.
    let bundle_bytes = bob.bundle.to_bytes().expect("bundle bytes");
    let (_, info) = call(&state, request("GET", "/v1/server", None, None)).await;
    let update_nonce: [u8; 32] = decode_hex(info["nonce"].as_str().expect("nonce"));
    let update_hash = crypto::sha256(&bundle_bytes);
    let update_signature = PrekeyUpdateTranscript {
        server_id: &server_id,
        syna_id: &bob.identity.syna_id(),
        device_id: DEVICE_ID,
        nonce: &update_nonce,
        update_kind: PrekeyUpdateKind::Prekey,
        bundle_sha256: &update_hash,
        clear_one_time_prekey: false,
    }
    .sign(&bob.identity)
    .expect("prekey update signature");
    let same_bundle = json!({
        "bundle": encode_b64(&bundle_bytes),
        "nonce": encode_hex(&update_nonce),
        "signature": encode_hex(&update_signature),
        "update_kind": "prekey",
    });
    let (status, response) = call(
        &state,
        request(
            "PUT",
            "/v1/devices/0/prekeys",
            Some(bob.token()),
            Some(&same_bundle),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{response}");
    let third_bundle = fetch_bundle(&state, alice.token(), bob.identity.syna_id()).await;
    assert!(
        third_bundle.one_time_prekey.is_none(),
        "profile update must not re-serve a consumed one-time prekey"
    );

    // 4. Alice initiates a session and sends SESSION_INIT plus a ratchet text.
    let initiation = session::initiate(
        &alice.identity,
        &alice.doc,
        &first_bundle,
        &server_id,
        now_ms(),
    )
    .expect("initiate session");
    let session_id = initiation.session.session_id();
    let mut alice_session = initiation.session;

    let init_seq = send_envelope(
        &state,
        alice.token(),
        bob.identity.syna_id(),
        "a11ce000000000000000000000000001",
        &initiation.envelope,
    )
    .await;
    assert_eq!(init_seq, 1);

    let text = alice_session
        .encrypt(b"hello bob over the relay", now_ms())
        .expect("encrypt first message");
    let text_seq = send_envelope(
        &state,
        alice.token(),
        bob.identity.syna_id(),
        "a11ce000000000000000000000000002",
        &text,
    )
    .await;
    assert_eq!(text_seq, init_seq + 1);

    let fetched = fetch_mailbox(&state, bob.token(), bob.identity.syna_id(), 0).await;
    assert_eq!(fetched.len(), 2);
    assert_eq!(fetched[0].seq, init_seq);
    assert_eq!(fetched[0].envelope.header.kind, EnvelopeType::Init);
    assert_eq!(fetched[1].seq, text_seq);
    assert_eq!(fetched[1].envelope.header.kind, EnvelopeType::Ratchet);

    let mut bob_session = session::accept(
        &bob.identity,
        &bob.doc,
        &bob.signed_prekey,
        Some(&bob.one_time_prekey),
        &fetched[0].envelope,
        &server_id,
        now_ms(),
    )
    .expect("accept session init");
    assert_eq!(bob_session.session_id(), session_id);
    assert_eq!(
        bob_session
            .decrypt(&fetched[1].envelope)
            .expect("decrypt first message"),
        b"hello bob over the relay"
    );

    let acked = ack_mailbox(&state, bob.token(), bob.identity.syna_id(), text_seq).await;
    assert_eq!(acked, 2);
    assert!(
        fetch_mailbox(&state, bob.token(), bob.identity.syna_id(), 0)
            .await
            .is_empty(),
        "acked envelopes must be removed"
    );

    // 5. Bob replies through the relay; Alice fetches and decrypts it.
    let reply = bob_session
        .encrypt(b"hello alice over the relay", now_ms())
        .expect("encrypt reply");
    let reply_seq = send_envelope(
        &state,
        bob.token(),
        alice.identity.syna_id(),
        "b0b00000000000000000000000000001",
        &reply,
    )
    .await;
    assert_eq!(reply_seq, 1);

    let inbox = fetch_mailbox(&state, alice.token(), alice.identity.syna_id(), 0).await;
    assert_eq!(inbox.len(), 1);
    assert_eq!(inbox[0].seq, reply_seq);
    assert_eq!(
        alice_session
            .decrypt(&inbox[0].envelope)
            .expect("decrypt reply"),
        b"hello alice over the relay"
    );
    let acked = ack_mailbox(&state, alice.token(), alice.identity.syna_id(), reply_seq).await;
    assert_eq!(acked, 1);

    // 6. Mailboxes are private: Alice cannot read (or ack) Bob's mailbox.
    let uri = format!(
        "/v1/mailboxes/{}/envelopes",
        bob.identity.syna_id().to_hex()
    );
    let (status, response) = call(&state, request("GET", uri, Some(alice.token()), None)).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "isolation failed: {response}"
    );
    assert_eq!(response["code"], "forbidden");

    let body = json!({ "up_to_seq": reply_seq });
    let uri = format!("/v1/mailboxes/{}/acks", bob.identity.syna_id().to_hex());
    let (status, _) = call(
        &state,
        request("POST", uri, Some(alice.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
}
