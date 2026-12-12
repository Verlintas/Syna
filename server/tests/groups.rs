//! Group mirror integration tests.
//!
//! These drive the Axum router in-process with real Syna identities and signed
//! group states. The server verifies signatures, enforces owner-only updates,
//! mirrors membership for routing, and never sees group message plaintext.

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
use syna_core::group::{
    GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole, GroupUpdate, SignedGroupState,
    leave_group, repair_owned_group_state_verified, set_group_member_role, transfer_group_owner,
};
use syna_core::identity::{AvatarRef, Identity};
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_server::api::{AppState, app};
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const OWNER_CLIENT_NONCE: [u8; 32] = [0x11; 32];
const MEMBER_CLIENT_NONCE: [u8; 32] = [0x22; 32];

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

    fn id(&self) -> SynaId {
        self.identity.syna_id()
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

async fn call_raw(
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

async fn upload_group_avatar(
    state: &Arc<AppState>,
    group_id: GroupId,
    token: &str,
    bytes: &[u8],
) -> (StatusCode, Value) {
    let request = Request::builder()
        .method("POST")
        .uri(format!("/v1/groups/{}/avatars", group_id.to_hex()))
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .header(header::CONTENT_TYPE, "image/png")
        .body(Body::from(bytes.to_vec()))
        .unwrap();
    let (status, _, body) = call_raw(state, request).await;
    let value = serde_json::from_slice(&body).unwrap_or(Value::Null);
    (status, value)
}

async fn fetch_group_avatar(
    state: &Arc<AppState>,
    group_id: GroupId,
    avatar_id: &str,
    token: &str,
) -> (StatusCode, Option<String>, Vec<u8>) {
    let request = Request::builder()
        .method("GET")
        .uri(format!(
            "/v1/groups/{}/avatars/{avatar_id}",
            group_id.to_hex()
        ))
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .body(Body::empty())
        .unwrap();
    call_raw(state, request).await
}

async fn challenge(state: &Arc<AppState>) -> [u8; 32] {
    let (status, info) = call(state, request("GET", "/v1/server", None, None)).await;
    assert_eq!(status, StatusCode::OK, "server info failed: {info}");
    decode_hex(info["nonce"].as_str().expect("nonce"))
}

async fn admit(state: &Arc<AppState>, path: &str, party: &Party, code: &str) {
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
    let syna_id = party.id();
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
    response["token"].as_str().expect("token").to_owned()
}

fn group_state_body(state: &SignedGroupState, event: Option<&GroupEvent>) -> Value {
    let mut body = json!({
        "state": encode_b64(&state.to_bytes().expect("signed group state bytes")),
    });
    if let Some(event) = event {
        body["event"] = json!(encode_b64(&event.to_bytes().expect("group event bytes")));
    }
    body
}

fn admin_successor(
    previous: &SignedGroupState,
    admin: &Identity,
    event: &GroupEvent,
) -> SignedGroupState {
    let updated = previous
        .membership
        .apply_event(event)
        .expect("admin event applies");
    SignedGroupState::sign_admin(&updated, admin, event).expect("admin signs successor")
}

fn same_members_next_revision(
    previous: &SignedGroupState,
    admin: &Identity,
    event: &GroupEvent,
) -> SignedGroupState {
    let mut membership = previous.membership.clone();
    membership.epoch = event.epoch;
    membership.revision = event.revision;
    SignedGroupState::sign_admin(&membership, admin, event)
        .expect("admin signs structurally matching state")
}

#[tokio::test]
async fn signed_group_mirror_flow() {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    let _avatars = avatars;
    let server_id = state.server_id();
    let mut owner = Party::new("Owner", server_id);
    let mut member = Party::new("Member", server_id);

    admit(&state, "/v1/setup", &owner, state.setup_code()).await;
    let owner_nonce = challenge(&state).await;
    let member_nonce = challenge(&state).await;
    owner.token = Some(authenticate(&state, &owner, owner_nonce, OWNER_CLIENT_NONCE).await);
    let invite = create_invite(&state, owner.token()).await;
    admit(
        &state,
        "/v1/invites/redeem",
        &member,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    member.token = Some(authenticate(&state, &member, member_nonce, MEMBER_CLIENT_NONCE).await);

    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Core Team",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, "Core Team", owner.id(), created_at).expect("create event");
    create.sign(&owner.identity).expect("signed create event");

    let body = group_state_body(&signed, Some(&create));
    let (status, response) = call(
        &state,
        request("POST", "/v1/groups", Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");
    assert_eq!(response["group_id"], group_id.to_hex());
    assert_eq!(
        response["event"],
        encode_b64(&create.to_bytes().expect("create event bytes")),
        "create response must return the retained create event"
    );
    assert_eq!(response["event_actor"], owner.id().to_hex());
    assert_eq!(
        response["event_actor_public"],
        encode_hex(&owner.identity.signing_public()),
        "the owner create event public key must be returned"
    );

    let uri = format!("/v1/groups/{group_id}");
    let (status, _) = call(&state, request("GET", &uri, Some(member.token()), None)).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "a non-member must not fetch the group"
    );
    let history_uri = format!("/v1/groups/{group_id}/events/history");
    let (status, _) = call(
        &state,
        request("GET", &history_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "a non-member must not fetch the member event history"
    );

    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK, "owner fetch failed: {response}");
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored signed state");
    assert_eq!(fetched, signed);

    let add = {
        let mut event = GroupEvent::add(
            group_id,
            membership.epoch + 1,
            membership.revision + 1,
            owner.id(),
            member.id(),
            GroupRole::Member,
            membership.membership_hash().expect("membership hash"),
            created_at + 1,
        )
        .expect("add event");
        event.sign(&owner.identity).expect("signed add event");
        event
    };
    let updated = membership
        .verify_and_apply_event(&add, &owner.identity.signing_public())
        .expect("applied add event");
    let updated_signed = updated.sign(&owner.identity).expect("signed new state");
    let body = group_state_body(&updated_signed, Some(&add));
    let (status, response) = call(
        &state,
        request("PUT", &uri, Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "group update failed: {response}"
    );

    let (status, response) = call(&state, request("GET", &uri, Some(member.token()), None)).await;
    assert_eq!(status, StatusCode::OK, "member fetch failed: {response}");
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored signed state");
    assert_eq!(fetched, updated_signed);
    assert!(fetched.membership.has_member(member.id()));
    assert_eq!(
        response["event"],
        encode_b64(&add.to_bytes().expect("add event bytes")),
        "owner update must retain the latest event"
    );
    assert_eq!(response["event_actor"], owner.id().to_hex());
    assert_eq!(
        response["event_actor_public"],
        encode_hex(&owner.identity.signing_public()),
        "the owner update event public key must be returned"
    );
    fetched
        .verify(&owner.identity.signing_public())
        .expect("member verifies owner signature");

    let (status, response) = call(
        &state,
        request("GET", "/v1/groups", Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group list failed: {response}");
    let listed = response["groups"]
        .as_array()
        .expect("groups array")
        .iter()
        .find(|group| group["group_id"] == group_id.to_hex())
        .expect("listed group");
    // MET-01: the summary carries a checkpoint equal to the hash of the latest
    // signed event the member just verified, so a client can compare it with
    // its own view and notice a split view.
    let checkpoint = listed["latest_event_hash"]
        .as_str()
        .expect("latest_event_hash");
    assert_eq!(
        checkpoint,
        encode_hex(&add.event_hash().expect("event hash")),
        "relay checkpoint must equal the hash of the stored signed event"
    );

    // Group avatar upload/fetch is group-scoped and owner-only.
    const PNG: &[u8] = &[
        0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00,
    ];
    let (status, upload) = upload_group_avatar(&state, group_id, member.token(), PNG).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "non-owner upload: {upload}");
    let (status, response) =
        upload_group_avatar(&state, group_id, owner.token(), b"not an image").await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{response}");
    let (status, upload) = upload_group_avatar(&state, group_id, owner.token(), PNG).await;
    assert_eq!(status, StatusCode::OK, "owner upload: {upload}");
    let avatar_id = upload["avatar_id"].as_str().expect("avatar id").to_owned();
    let avatar_hash = upload["avatar_hash"]
        .as_str()
        .expect("avatar hash")
        .to_owned();
    let avatar = AvatarRef {
        id: decode_hex::<16>(&avatar_id),
        hash: decode_hex::<32>(&avatar_hash),
    };
    let (status, content_type, bytes) =
        fetch_group_avatar(&state, group_id, &avatar_id, member.token()).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(content_type.as_deref(), Some("image/png"));
    assert_eq!(bytes, PNG);

    let mut avatar_event = GroupEvent::update_avatar(
        updated.group_id,
        updated.epoch,
        updated.revision + 1,
        owner.id(),
        Some(avatar),
        updated.membership_hash().expect("membership hash"),
        created_at + 3,
    )
    .expect("avatar event");
    avatar_event
        .sign(&owner.identity)
        .expect("signed avatar event");
    let with_avatar = updated
        .verify_and_apply_event(&avatar_event, &owner.identity.signing_public())
        .expect("applied avatar event");
    let with_avatar_signed = with_avatar
        .sign(&owner.identity)
        .expect("signed avatar state");
    let body = group_state_body(&with_avatar_signed, Some(&avatar_event));
    let (status, response) = call(
        &state,
        request("PUT", &uri, Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "avatar commit: {response}");
    let (status, response) = call(&state, request("GET", &uri, Some(member.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored signed state");
    assert_eq!(fetched.membership.avatar, Some(avatar));

    // An avatar uploaded for one group must not be fetchable through another.
    let other_id = GroupId::generate().expect("second group ID");
    let other_membership = GroupMembership::new(
        other_id,
        "Other Team",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("second group membership");
    let other_state = other_membership
        .sign(&owner.identity)
        .expect("signed second state");
    let mut other_create =
        GroupEvent::create(other_id, "Other Team", owner.id(), created_at).expect("create");
    other_create.sign(&owner.identity).expect("signed create");
    let (status, response) = call(
        &state,
        request(
            "POST",
            "/v1/groups",
            Some(owner.token()),
            Some(&group_state_body(&other_state, Some(&other_create))),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "second group create: {response}");
    let (status, _, _) = fetch_group_avatar(&state, other_id, &avatar_id, owner.token()).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "cross-group avatar fetch must fail"
    );
    let (status, _, _) = fetch_group_avatar(&state, other_id, &avatar_id, member.token()).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "a non-member of the group must not fetch its avatar"
    );

    let mut clear_event = GroupEvent::update_avatar(
        with_avatar.group_id,
        with_avatar.epoch,
        with_avatar.revision + 1,
        owner.id(),
        None,
        with_avatar.membership_hash().expect("membership hash"),
        created_at + 4,
    )
    .expect("clear avatar event");
    clear_event
        .sign(&owner.identity)
        .expect("signed clear event");
    let cleared = with_avatar
        .verify_and_apply_event(&clear_event, &owner.identity.signing_public())
        .expect("applied clear event");
    let cleared_signed = cleared.sign(&owner.identity).expect("signed clear state");
    let body = group_state_body(&cleared_signed, Some(&clear_event));
    let (status, response) = call(
        &state,
        request("PUT", &uri, Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "clear avatar: {response}");
    let (status, _, _) = fetch_group_avatar(&state, group_id, &avatar_id, member.token()).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "cleared avatar must disappear"
    );

    // Rolling back to the old signed state must fail even though its signature
    // is valid and it is the exact previously stored bytes.
    let body = group_state_body(&signed, None);
    let (status, _) = call(
        &state,
        request("PUT", &uri, Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT);

    // A tampered signed state must never be stored.
    let other_group = GroupId::generate().expect("second group ID");
    let other_membership = GroupMembership::new(
        other_group,
        "Other Team",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("second membership");
    let mut tampered = other_membership
        .sign(&owner.identity)
        .expect("second signed state");
    tampered.signature[0] ^= 1;
    let body = group_state_body(&tampered, None);
    let (status, response) = call(
        &state,
        request("POST", "/v1/groups", Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "tampered state accepted: {response}"
    );

    // A non-owner cannot replace the group even with a self-signed state that
    // names the caller as the new owner.
    let stolen = GroupMembership::new(
        group_id,
        "Stolen Team",
        updated.epoch + 1,
        vec![
            GroupMember::new(member.id(), GroupRole::Owner, created_at + 2),
            GroupMember::new(owner.id(), GroupRole::Member, created_at),
        ],
        created_at,
        created_at + 2,
        updated.revision + 1,
    )
    .expect("member-signed replacement");
    let body = group_state_body(&stolen.sign(&member.identity).expect("signed"), None);
    let (status, _) = call(
        &state,
        request("PUT", &uri, Some(member.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
}

#[tokio::test]
async fn group_event_history_flow() {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    let _avatars = avatars;
    let server_id = state.server_id();
    let mut owner = Party::new("History Owner", server_id);
    let mut member = Party::new("History Member", server_id);

    admit(&state, "/v1/setup", &owner, state.setup_code()).await;
    let owner_nonce = challenge(&state).await;
    let member_nonce = challenge(&state).await;
    owner.token = Some(authenticate(&state, &owner, owner_nonce, OWNER_CLIENT_NONCE).await);
    let invite = create_invite(&state, owner.token()).await;
    admit(
        &state,
        "/v1/invites/redeem",
        &member,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    member.token = Some(authenticate(&state, &member, member_nonce, MEMBER_CLIENT_NONCE).await);

    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "History Team",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, "History Team", owner.id(), created_at).expect("create event");
    create.sign(&owner.identity).expect("signed create event");
    let body = group_state_body(&signed, Some(&create));
    let (status, response) = call(
        &state,
        request("POST", "/v1/groups", Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");

    let add = {
        let mut event = GroupEvent::add(
            group_id,
            membership.epoch + 1,
            membership.revision + 1,
            owner.id(),
            member.id(),
            GroupRole::Member,
            membership.membership_hash().expect("membership hash"),
            created_at + 1,
        )
        .expect("add event");
        event.sign(&owner.identity).expect("signed add event");
        event
    };
    let updated = membership
        .verify_and_apply_event(&add, &owner.identity.signing_public())
        .expect("applied add event");
    let updated_signed = updated.sign(&owner.identity).expect("signed add state");
    let body = group_state_body(&updated_signed, Some(&add));
    let (status, response) = call(
        &state,
        request(
            "PUT",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(owner.token()),
            Some(&body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "group add failed: {response}"
    );

    let rename = {
        let mut event = GroupEvent::update_name(
            group_id,
            updated.epoch,
            updated.revision + 1,
            owner.id(),
            "History Team Renamed",
            updated.membership_hash().expect("membership hash"),
            created_at + 2,
        )
        .expect("rename event");
        event.sign(&owner.identity).expect("signed rename event");
        event
    };
    let renamed = updated
        .verify_and_apply_event(&rename, &owner.identity.signing_public())
        .expect("applied rename event");
    let renamed_signed = renamed.sign(&owner.identity).expect("signed rename state");
    let body = group_state_body(&renamed_signed, Some(&rename));
    let (status, response) = call(
        &state,
        request(
            "PUT",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(owner.token()),
            Some(&body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "group rename failed: {response}"
    );

    let history_uri = format!("/v1/groups/{}/events/history", group_id.to_hex());
    let (status, history) = call(
        &state,
        request("GET", &history_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "history failed: {history}");
    assert_eq!(history["latest_event_seq"], 3);
    let events = history["events"].as_array().expect("events array");
    assert_eq!(events.len(), 3);
    assert_eq!(
        events
            .iter()
            .map(|event| event["event_seq"].as_u64().expect("event seq"))
            .collect::<Vec<_>>(),
        vec![1, 2, 3]
    );
    assert_eq!(
        decode_b64(events[0]["event"].as_str().expect("create bytes")),
        create.to_bytes().expect("create event bytes")
    );
    assert_eq!(
        decode_b64(events[1]["event"].as_str().expect("add bytes")),
        add.to_bytes().expect("add event bytes")
    );
    assert_eq!(
        decode_b64(events[2]["event"].as_str().expect("rename bytes")),
        rename.to_bytes().expect("rename event bytes")
    );
    assert_eq!(events[2]["event_actor"], owner.id().to_hex());
    assert_eq!(
        events[2]["event_actor_public"],
        encode_b64(&owner.identity.signing_public())
    );
    for event in events {
        assert!(
            event["created_at"].as_u64().expect("created_at") >= created_at,
            "server timestamp must be present"
        );
    }

    let (status, page) = call(
        &state,
        request(
            "GET",
            format!("{history_uri}?after_event_seq=1&limit=1"),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "history page failed: {page}");
    assert_eq!(page["latest_event_seq"], 3);
    let events = page["events"].as_array().expect("events array");
    assert_eq!(events.len(), 1);
    assert_eq!(events[0]["event_seq"], 2);

    let (status, page) = call(
        &state,
        request(
            "GET",
            format!("{history_uri}?after_event_seq=0&limit=0"),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "history clamp failed: {page}");
    assert_eq!(
        page["events"].as_array().expect("events array").len(),
        1,
        "limit 0 must clamp to one event"
    );

    let (status, page) = call(
        &state,
        request(
            "GET",
            format!("{history_uri}?after_event_seq=0&limit=1000"),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "history clamp failed: {page}");
    assert_eq!(
        page["events"].as_array().expect("events array").len(),
        3,
        "limit above 100 must clamp to 100"
    );

    let events_uri = format!("/v1/groups/{}/events", group_id.to_hex());
    let (status, combined) = call(
        &state,
        request(
            "GET",
            format!("{events_uri}?after_event_seq=2&limit=100"),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "combined events failed: {combined}");
    assert_eq!(combined["latest_event_seq"], 3);
    let stored_state =
        SignedGroupState::from_bytes(&decode_b64(combined["state"].as_str().expect("state")))
            .expect("combined state");
    assert_eq!(stored_state, renamed_signed);
    assert_eq!(
        combined["event"],
        encode_b64(&rename.to_bytes().expect("rename event bytes"))
    );
    assert_eq!(combined["event_actor"], owner.id().to_hex());
    assert_eq!(
        combined["event_actor_public"],
        encode_hex(&owner.identity.signing_public())
    );
    let events = combined["events"].as_array().expect("events array");
    assert_eq!(events.len(), 1);
    assert_eq!(events[0]["event_seq"], 3);

    let leave = leave_group(
        &member.identity,
        &renamed_signed.to_bytes().expect("group state bytes"),
        now_ms(),
    )
    .expect("member leave");
    let leave_body = json!({
        "state": encode_b64(&leave.state.to_bytes().expect("leave state bytes")),
        "event": encode_b64(&leave.event.to_bytes().expect("leave event bytes")),
    });
    let (status, response) = call(
        &state,
        request(
            "POST",
            format!("/v1/groups/{}/leave", group_id.to_hex()),
            Some(member.token()),
            Some(&leave_body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "member leave failed: {response}"
    );

    let (status, history) = call(
        &state,
        request("GET", &history_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "history after leave failed: {history}"
    );
    assert_eq!(history["latest_event_seq"], 4);
    let events = history["events"].as_array().expect("events array");
    assert_eq!(events.len(), 4);
    assert_eq!(events[3]["event_seq"], 4);
    assert_eq!(events[3]["event_actor"], member.id().to_hex());
    assert_eq!(
        events[3]["event_actor_public"],
        encode_b64(&member.identity.signing_public())
    );
    assert_eq!(
        decode_b64(events[3]["event"].as_str().expect("leave bytes")),
        leave.event.to_bytes().expect("leave event bytes")
    );

    let (status, response) = call(
        &state,
        request("GET", &history_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "a removed member must not read history: {response}"
    );

    let (status, response) = call(
        &state,
        request(
            "GET",
            format!("{events_uri}?after_event_seq=3"),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "combined after leave: {response}");
    assert_eq!(response["latest_event_seq"], 4);
    let events = response["events"].as_array().expect("events array");
    assert_eq!(events.len(), 1);
    assert_eq!(events[0]["event_seq"], 4);

    let (status, response) = call(
        &state,
        request(
            "DELETE",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "solo owner delete failed: {response}"
    );
    let (status, _) = call(
        &state,
        request("GET", &history_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "history must be gone with the deleted group"
    );
}

#[tokio::test]
async fn group_owner_transfer_flow() {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    let _avatars = avatars;
    let server_id = state.server_id();
    let mut owner = Party::new("Transfer Owner", server_id);
    let mut member = Party::new("Transfer Member", server_id);
    let mut stranger = Party::new("Transfer Stranger", server_id);

    admit(&state, "/v1/setup", &owner, state.setup_code()).await;
    let owner_nonce = challenge(&state).await;
    owner.token = Some(authenticate(&state, &owner, owner_nonce, OWNER_CLIENT_NONCE).await);
    for (index, party) in [&mut member, &mut stranger].into_iter().enumerate() {
        let invite = create_invite(&state, owner.token()).await;
        admit(
            &state,
            "/v1/invites/redeem",
            party,
            invite["code"].as_str().expect("invite code"),
        )
        .await;
        let nonce = challenge(&state).await;
        party.token = Some(
            authenticate(
                &state,
                party,
                nonce,
                [u8::try_from(index).expect("small index") + 0x31; 32],
            )
            .await,
        );
    }

    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Transfer Team",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, "Transfer Team", owner.id(), created_at).expect("create");
    create.sign(&owner.identity).expect("signed create");
    let (status, response) = call(
        &state,
        request(
            "POST",
            "/v1/groups",
            Some(owner.token()),
            Some(&group_state_body(&signed, Some(&create))),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");
    let uri = format!("/v1/groups/{group_id}");

    let mut add = GroupEvent::add(
        group_id,
        membership.epoch + 1,
        membership.revision + 1,
        owner.id(),
        member.id(),
        GroupRole::Member,
        membership.membership_hash().expect("membership hash"),
        created_at + 1,
    )
    .expect("add event");
    add.sign(&owner.identity).expect("signed add");
    let added_membership = membership
        .verify_and_apply_event(&add, &owner.identity.signing_public())
        .expect("applied add");
    let added = added_membership
        .sign(&owner.identity)
        .expect("signed added state");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&added, Some(&add))),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "add failed: {response}");

    // A non-owner cannot submit a transfer, even with a well-formed event.
    let mut stolen_event = GroupEvent::transfer_owner(
        group_id,
        added_membership.epoch + 1,
        added_membership.revision + 1,
        member.id(),
        owner.id(),
        added_membership.membership_hash().expect("membership hash"),
        created_at + 2,
    )
    .expect("stolen transfer event");
    stolen_event
        .sign(&member.identity)
        .expect("stolen signature");
    let stolen_body = json!({
        "state": encode_b64(&added.to_bytes().expect("state")),
        "event": encode_b64(&stolen_event.to_bytes().expect("event")),
    });
    let (status, response) = call(
        &state,
        request("PUT", &uri, Some(member.token()), Some(&stolen_body)),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "non-owner transfer accepted: {response}"
    );

    // A target that is not a current member is rejected before any write.
    let unknown_successor = GroupMembership::new(
        group_id,
        "Transfer Team",
        added_membership.epoch + 1,
        vec![
            GroupMember::new(owner.id(), GroupRole::Admin, created_at),
            GroupMember::new(member.id(), GroupRole::Member, created_at + 1),
            GroupMember::new(stranger.id(), GroupRole::Owner, created_at + 2),
        ],
        created_at,
        created_at + 2,
        added_membership.revision + 1,
    )
    .expect("unknown-target successor");
    let mut unknown_event = GroupEvent::transfer_owner(
        group_id,
        added_membership.epoch + 1,
        added_membership.revision + 1,
        owner.id(),
        stranger.id(),
        added_membership.membership_hash().expect("membership hash"),
        created_at + 2,
    )
    .expect("unknown transfer event");
    unknown_event
        .sign(&owner.identity)
        .expect("signed unknown transfer");
    let unknown_state =
        SignedGroupState::sign_transfer(&unknown_successor, &owner.identity, &unknown_event)
            .expect("transfer-signed unknown successor");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&unknown_state, Some(&unknown_event))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "unknown transfer target accepted: {response}"
    );
    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let stored =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored state");
    assert_eq!(
        stored, added,
        "rejected transfer must not change the mirror"
    );

    // A valid transfer event with a successor signed by the target instead of
    // the outgoing owner is rejected.
    let transfer = transfer_group_owner(
        &owner.identity,
        &added.to_bytes().expect("state bytes"),
        member.id(),
        created_at + 3,
    )
    .expect("valid transfer");
    let mut wrong_state = transfer.clone();
    wrong_state.state = transfer
        .state
        .membership
        .sign(&member.identity)
        .expect("target-signed successor state");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&wrong_state.state, Some(&transfer.event))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "target-signed transfer state accepted: {response}"
    );

    // The outgoing owner signs the event and successor state; the server
    // accepts exactly that transition and swaps member roles atomically after
    // the target member records consent.
    let (status, response) = call(
        &state,
        request(
            "POST",
            format!("/v1/groups/{}/ownership/accept", group_id.to_hex()),
            Some(member.token()),
            None,
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "target consent failed: {response}"
    );
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&transfer.state, Some(&transfer.event))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "transfer failed: {response}"
    );
    transfer
        .verify_transfer(&added, &owner.identity.signing_public())
        .expect("local transfer verification");

    let (status, response) = call(&state, request("GET", &uri, Some(member.token()), None)).await;
    assert_eq!(status, StatusCode::OK, "new owner fetch failed: {response}");
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored successor");
    assert_eq!(fetched, transfer.state);
    assert_eq!(response["event_actor"], owner.id().to_hex());
    assert_eq!(
        response["event_actor_public"],
        encode_hex(&owner.identity.signing_public())
    );
    assert_eq!(
        fetched.membership.owner().map(|member| member.syna_id),
        Some(member.id())
    );
    assert_eq!(
        fetched.membership.role_of(owner.id()),
        Some(GroupRole::Admin)
    );
    assert_eq!(
        fetched.membership.role_of(member.id()),
        Some(GroupRole::Owner)
    );
    assert_eq!(
        fetched
            .membership
            .members
            .iter()
            .filter(|member| member.role == GroupRole::Owner)
            .count(),
        1
    );

    // The outgoing owner is no longer the stored owner, so it cannot submit
    // any owner update, including another transfer.
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&transfer.state, Some(&transfer.event))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "former owner update accepted: {response}"
    );

    // The new owner re-signs the transfer successor (as the Android sync does)
    // and can then rename the group.
    let repaired = repair_owned_group_state_verified(
        &member.identity,
        &added.to_bytes().expect("predecessor state bytes"),
        &transfer.state.to_bytes().expect("transfer state bytes"),
        &transfer.event.to_bytes().expect("transfer event bytes"),
        &owner.identity.signing_public(),
        &owner.identity.signing_public(),
        created_at + 4,
    )
    .expect("new owner repairs state");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(member.token()),
            Some(&group_state_body(&repaired.state, Some(&repaired.event))),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "repair failed: {response}");
    let mut rename = GroupEvent::update_name(
        group_id,
        repaired.state.membership.epoch,
        repaired.state.membership.revision + 1,
        member.id(),
        "Transferred Team",
        repaired
            .state
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 5,
    )
    .expect("rename event");
    rename.sign(&member.identity).expect("signed rename");
    let renamed = repaired
        .state
        .membership
        .verify_and_apply_event(&rename, &member.identity.signing_public())
        .expect("applied rename");
    let renamed_signed = renamed.sign(&member.identity).expect("signed rename state");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(member.token()),
            Some(&group_state_body(&renamed_signed, Some(&rename))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "new owner rename failed: {response}"
    );

    // The new owner transfers ownership back. The old admin then leaves.
    let back = transfer_group_owner(
        &member.identity,
        &renamed_signed.to_bytes().expect("state bytes"),
        owner.id(),
        created_at + 6,
    )
    .expect("transfer back");
    let (status, response) = call(
        &state,
        request(
            "POST",
            format!("/v1/groups/{}/ownership/accept", group_id.to_hex()),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "back-transfer consent failed: {response}"
    );
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(member.token()),
            Some(&group_state_body(&back.state, Some(&back.event))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "transfer back failed: {response}"
    );
    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let restored =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("restored state");
    assert_eq!(
        restored.membership.owner().map(|member| member.syna_id),
        Some(owner.id())
    );
    assert_eq!(
        restored.membership.role_of(member.id()),
        Some(GroupRole::Admin)
    );

    let leave = leave_group(
        &member.identity,
        &restored.to_bytes().expect("state bytes"),
        created_at + 7,
    )
    .expect("admin leave");
    let leave_body = json!({
        "state": encode_b64(&leave.state.to_bytes().expect("leave state")),
        "event": encode_b64(&leave.event.to_bytes().expect("leave event")),
    });
    let (status, response) = call(
        &state,
        request(
            "POST",
            format!("/v1/groups/{group_id}/leave"),
            Some(member.token()),
            Some(&leave_body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "former admin leave failed: {response}"
    );
    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let final_state =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("final state");
    assert_eq!(final_state.membership.members.len(), 1);
    assert_eq!(
        final_state.membership.owner().map(|member| member.syna_id),
        Some(owner.id())
    );
}

#[tokio::test]
async fn group_admin_delegation_flow() {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    let _avatars = avatars;
    let server_id = state.server_id();
    let mut owner = Party::new("Admin Flow Owner", server_id);
    let mut admin = Party::new("Admin Flow Admin", server_id);
    let mut member = Party::new("Admin Flow Member", server_id);
    let mut extra = Party::new("Admin Flow Extra", server_id);

    admit(&state, "/v1/setup", &owner, state.setup_code()).await;
    let owner_nonce = challenge(&state).await;
    owner.token = Some(authenticate(&state, &owner, owner_nonce, OWNER_CLIENT_NONCE).await);
    for (index, party) in [&mut admin, &mut member, &mut extra]
        .into_iter()
        .enumerate()
    {
        let invite = create_invite(&state, owner.token()).await;
        admit(
            &state,
            "/v1/invites/redeem",
            party,
            invite["code"].as_str().expect("invite code"),
        )
        .await;
        let nonce = challenge(&state).await;
        party.token = Some(
            authenticate(
                &state,
                party,
                nonce,
                [u8::try_from(index).expect("small index") + 0x41; 32],
            )
            .await,
        );
    }

    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Delegated Team",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let mut signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, "Delegated Team", owner.id(), created_at).expect("create");
    create.sign(&owner.identity).expect("signed create");
    let (status, response) = call(
        &state,
        request(
            "POST",
            "/v1/groups",
            Some(owner.token()),
            Some(&group_state_body(&signed, Some(&create))),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");
    let uri = format!("/v1/groups/{group_id}");

    // Owner adds the first admin.
    let mut add_admin = GroupEvent::add(
        group_id,
        signed.membership.epoch + 1,
        signed.membership.revision + 1,
        owner.id(),
        admin.id(),
        GroupRole::Admin,
        signed
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 1,
    )
    .expect("add admin event");
    add_admin.sign(&owner.identity).expect("signed add admin");
    let after_admin = signed
        .membership
        .verify_and_apply_event(&add_admin, &owner.identity.signing_public())
        .expect("applied add admin");
    signed = after_admin
        .sign(&owner.identity)
        .expect("signed admin state");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&signed, Some(&add_admin))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "add admin failed: {response}"
    );

    // Admin adds an ordinary member with an admin-signed successor state.
    let mut add_member = GroupEvent::add(
        group_id,
        signed.membership.epoch + 1,
        signed.membership.revision + 1,
        admin.id(),
        member.id(),
        GroupRole::Member,
        signed
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 2,
    )
    .expect("admin add event");
    add_member.sign(&admin.identity).expect("signed admin add");
    let admin_added = admin_successor(&signed, &admin.identity, &add_member);
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&admin_added, Some(&add_member))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "admin add member failed: {response}"
    );
    let (status, response) = call(&state, request("GET", &uri, Some(member.token()), None)).await;
    assert_eq!(status, StatusCode::OK, "member fetch failed: {response}");
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored admin state");
    assert_eq!(fetched, admin_added);
    assert_eq!(response["event_actor"], admin.id().to_hex());
    assert_eq!(
        response["event_actor_public"],
        encode_hex(&admin.identity.signing_public())
    );
    assert_eq!(
        fetched.membership.owner().map(|entry| entry.syna_id),
        Some(owner.id())
    );
    assert_eq!(
        fetched.membership.role_of(admin.id()),
        Some(GroupRole::Admin)
    );
    assert_eq!(
        fetched.membership.role_of(member.id()),
        Some(GroupRole::Member)
    );
    assert!(matches!(
        fetched.verify(&owner.identity.signing_public()),
        Err(syna_core::group::GroupError::InvalidSignature)
    ));

    // Admin adds a second ordinary member, then removes it.
    let mut add_extra = GroupEvent::add(
        group_id,
        fetched.membership.epoch + 1,
        fetched.membership.revision + 1,
        admin.id(),
        extra.id(),
        GroupRole::Member,
        fetched
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 3,
    )
    .expect("admin add extra");
    add_extra.sign(&admin.identity).expect("signed add extra");
    let with_extra = admin_successor(&admin_added, &admin.identity, &add_extra);
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&with_extra, Some(&add_extra))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "add extra failed: {response}"
    );

    let mut remove_extra = GroupEvent::remove(
        group_id,
        with_extra.membership.epoch + 1,
        with_extra.membership.revision + 1,
        admin.id(),
        extra.id(),
        with_extra
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 4,
    )
    .expect("admin remove extra");
    remove_extra
        .sign(&admin.identity)
        .expect("signed remove extra");
    let without_extra = admin_successor(&with_extra, &admin.identity, &remove_extra);
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&without_extra, Some(&remove_extra))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "admin remove failed: {response}"
    );
    assert!(!without_extra.membership.has_member(extra.id()));

    // Admin renames and changes the group photo.
    let mut rename = GroupEvent::update_name(
        group_id,
        without_extra.membership.epoch,
        without_extra.membership.revision + 1,
        admin.id(),
        "Delegated Team Renamed",
        without_extra
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 5,
    )
    .expect("admin rename");
    rename.sign(&admin.identity).expect("signed admin rename");
    let renamed = admin_successor(&without_extra, &admin.identity, &rename);
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&renamed, Some(&rename))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "admin rename failed: {response}"
    );
    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored renamed state");
    assert_eq!(fetched.membership.name, "Delegated Team Renamed");

    const PNG: &[u8] = &[
        0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00,
    ];
    let (status, upload) = upload_group_avatar(&state, group_id, admin.token(), PNG).await;
    assert_eq!(status, StatusCode::OK, "admin avatar upload: {upload}");
    let avatar = AvatarRef {
        id: decode_hex::<16>(upload["avatar_id"].as_str().expect("avatar id")),
        hash: decode_hex::<32>(upload["avatar_hash"].as_str().expect("avatar hash")),
    };
    let mut update_avatar = GroupEvent::update_avatar(
        group_id,
        fetched.membership.epoch,
        fetched.membership.revision + 1,
        admin.id(),
        Some(avatar),
        fetched
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 6,
    )
    .expect("admin avatar event");
    update_avatar
        .sign(&admin.identity)
        .expect("signed admin avatar");
    let with_avatar = admin_successor(&renamed, &admin.identity, &update_avatar);
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&with_avatar, Some(&update_avatar))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "admin avatar update failed: {response}"
    );
    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored avatar state");
    assert_eq!(fetched.membership.avatar, Some(avatar));

    // Admin cannot remove another admin or the owner. The submitted successor
    // is structurally valid so the server reaches the policy check.
    let mut remove_owner = GroupEvent::remove(
        group_id,
        fetched.membership.epoch + 1,
        fetched.membership.revision + 1,
        admin.id(),
        owner.id(),
        fetched
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 7,
    )
    .expect("admin remove owner");
    remove_owner
        .sign(&admin.identity)
        .expect("signed remove owner");
    let fake_remove_owner =
        same_members_next_revision(&with_avatar, &admin.identity, &remove_owner);
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&fake_remove_owner, Some(&remove_owner))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "admin removed owner: {response}"
    );

    // Admin cannot change roles or transfer ownership.
    let mut promote = GroupEvent::role_change(
        group_id,
        fetched.membership.epoch + 1,
        fetched.membership.revision + 1,
        admin.id(),
        member.id(),
        GroupRole::Admin,
        fetched
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 7,
    )
    .expect("admin promote");
    promote.sign(&admin.identity).expect("signed admin promote");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&with_avatar, Some(&promote))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "admin role change allowed: {response}"
    );

    let mut transfer = GroupEvent::transfer_owner(
        group_id,
        fetched.membership.epoch + 1,
        fetched.membership.revision + 1,
        admin.id(),
        member.id(),
        fetched
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 7,
    )
    .expect("admin transfer");
    transfer
        .sign(&admin.identity)
        .expect("signed admin transfer");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&with_avatar, Some(&transfer))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "admin transfer allowed: {response}"
    );

    // A plain member cannot rename or add a member.
    let mut member_rename = GroupEvent::update_name(
        group_id,
        fetched.membership.epoch,
        fetched.membership.revision + 1,
        member.id(),
        "Member rename",
        fetched
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 8,
    )
    .expect("member rename");
    member_rename
        .sign(&member.identity)
        .expect("signed member rename");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(member.token()),
            Some(&group_state_body(&with_avatar, Some(&member_rename))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "member rename allowed: {response}"
    );

    // The owner has already verified the admin-signed successor locally. It
    // re-signs that trusted membership with a no-op owner update so the next
    // role change is an ordinary owner-signed state. (The verified core repair
    // helper intentionally supports only leave/transfer transitions, not
    // chained admin updates.)
    let mut owner_update = GroupEvent::update_name(
        group_id,
        with_avatar.membership.epoch,
        with_avatar.membership.revision + 1,
        owner.id(),
        "Delegated Team Re-signed",
        with_avatar
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 8,
    )
    .expect("owner no-op update");
    owner_update
        .sign(&owner.identity)
        .expect("signed owner no-op update");
    let owner_membership = with_avatar
        .membership
        .apply_event(&owner_update)
        .expect("apply owner no-op update");
    let repaired = GroupUpdate {
        state: owner_membership
            .sign(&owner.identity)
            .expect("owner-signed state"),
        event: owner_update,
    };
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&repaired.state, Some(&repaired.event))),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "repair failed: {response}");
    let promoted = set_group_member_role(
        &owner.identity,
        &repaired.state.to_bytes().expect("repaired bytes"),
        member.id(),
        GroupRole::Admin,
        created_at + 9,
    )
    .expect("owner promotes member");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&promoted.state, Some(&promoted.event))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "owner promote failed: {response}"
    );
    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored promoted state");
    assert_eq!(
        fetched.membership.role_of(member.id()),
        Some(GroupRole::Admin)
    );

    // The original admin now cannot remove the second admin.
    let mut remove_admin = GroupEvent::remove(
        group_id,
        fetched.membership.epoch + 1,
        fetched.membership.revision + 1,
        admin.id(),
        member.id(),
        fetched
            .membership
            .membership_hash()
            .expect("membership hash"),
        created_at + 10,
    )
    .expect("admin remove admin");
    remove_admin
        .sign(&admin.identity)
        .expect("signed remove admin");
    let fake_remove_admin =
        same_members_next_revision(&promoted.state, &admin.identity, &remove_admin);
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(admin.token()),
            Some(&group_state_body(&fake_remove_admin, Some(&remove_admin))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "admin removed admin: {response}"
    );

    // Owner demotes the promoted admin back to member.
    let demoted = set_group_member_role(
        &owner.identity,
        &promoted.state.to_bytes().expect("promoted bytes"),
        member.id(),
        GroupRole::Member,
        created_at + 11,
    )
    .expect("owner demotes member");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&demoted.state, Some(&demoted.event))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "owner demote failed: {response}"
    );
    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored demoted state");
    assert_eq!(
        fetched.membership.role_of(member.id()),
        Some(GroupRole::Member)
    );
    assert_eq!(
        fetched.membership.owner().map(|entry| entry.syna_id),
        Some(owner.id())
    );
}

#[tokio::test]
async fn group_mirror_rejects_new_unregistered_members() {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    let _avatars = avatars;
    let server_id = state.server_id();
    let mut owner = Party::new("Roster Owner", server_id);
    let stranger = Party::new("Never Admitted", server_id).id();
    admit(&state, "/v1/setup", &owner, state.setup_code()).await;
    let owner_nonce = challenge(&state).await;
    owner.token = Some(authenticate(&state, &owner, owner_nonce, OWNER_CLIENT_NONCE).await);

    let created_at = now_ms();
    let unknown_group = GroupId::generate().expect("group ID");
    let unknown_membership = GroupMembership::new(
        unknown_group,
        "Unknown Roster",
        0,
        vec![
            GroupMember::new(owner.id(), GroupRole::Owner, created_at),
            GroupMember::new(stranger, GroupRole::Member, created_at),
        ],
        created_at,
        created_at,
        0,
    )
    .expect("membership with an unregistered member");
    let unknown_signed = unknown_membership
        .sign(&owner.identity)
        .expect("signed unknown roster");
    let mut unknown_create =
        GroupEvent::create(unknown_group, "Unknown Roster", owner.id(), created_at)
            .expect("create event");
    unknown_create
        .sign(&owner.identity)
        .expect("signed create event");
    let (status, response) = call(
        &state,
        request(
            "POST",
            "/v1/groups",
            Some(owner.token()),
            Some(&group_state_body(&unknown_signed, Some(&unknown_create))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "unregistered member create was accepted: {response}"
    );
    assert_eq!(response["code"], "unknown_group_member");

    // A normal owner-only group can be created, but adding an unregistered
    // identity through an update is rejected and leaves the mirror unchanged.
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Roster",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, "Roster", owner.id(), created_at).expect("create event");
    create.sign(&owner.identity).expect("signed create event");
    let (status, response) = call(
        &state,
        request(
            "POST",
            "/v1/groups",
            Some(owner.token()),
            Some(&group_state_body(&signed, Some(&create))),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "create failed: {response}");

    let uri = format!("/v1/groups/{group_id}");
    let mut add = GroupEvent::add(
        group_id,
        membership.epoch + 1,
        membership.revision + 1,
        owner.id(),
        stranger,
        GroupRole::Member,
        membership.membership_hash().expect("membership hash"),
        created_at + 1,
    )
    .expect("add event");
    add.sign(&owner.identity).expect("signed add");
    let updated = membership
        .verify_and_apply_event(&add, &owner.identity.signing_public())
        .expect("applied add");
    let updated_signed = updated.sign(&owner.identity).expect("signed successor");
    let (status, response) = call(
        &state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&updated_signed, Some(&add))),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "unregistered member update was accepted: {response}"
    );
    assert_eq!(response["code"], "unknown_group_member");
    let (status, response) = call(&state, request("GET", &uri, Some(owner.token()), None)).await;
    assert_eq!(status, StatusCode::OK);
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored state");
    assert_eq!(
        fetched, signed,
        "rejected update must not change the mirror"
    );
}
