//! Group invite link and join-request integration tests.
//!
//! A group invite authorizes a pending join request, never direct membership.
//! These tests drive the Axum router in-process with real Syna identities and
//! signed group states, and assert that ordinary members cannot manage links or
//! decide requests while the owner and admins can.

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
    GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole, SignedGroupState,
};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_server::api::{AppState, app};
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const OWNER_CLIENT_NONCE: [u8; 32] = [0x31; 32];
const MEMBER_CLIENT_NONCE: [u8; 32] = [0x32; 32];
const OTHER_CLIENT_NONCE: [u8; 32] = [0x33; 32];
const ADMIN_CLIENT_NONCE: [u8; 32] = [0x34; 32];
const SECOND_CLIENT_NONCE: [u8; 32] = [0x35; 32];
const THIRD_CLIENT_NONCE: [u8; 32] = [0x36; 32];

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

async fn authenticate(state: &Arc<AppState>, party: &Party, client_nonce: [u8; 32]) -> String {
    let server_nonce = challenge(state).await;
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

async fn new_state() -> Arc<AppState> {
    let blobs = tempfile::tempdir().expect("temporary blob directory");
    let avatars = tempfile::tempdir().expect("temporary avatar directory");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory server"),
    );
    // Keep both temp directories alive for the duration of the server.
    std::mem::forget(blobs);
    std::mem::forget(avatars);
    state
}

async fn setup_parties() -> (Arc<AppState>, Party, Party) {
    let state = new_state().await;
    let server_id = state.server_id();
    let mut owner = Party::new("Owner", server_id);
    let mut member = Party::new("Member", server_id);
    admit(&state, "/v1/setup", &owner, state.setup_code()).await;
    owner.token = Some(authenticate(&state, &owner, OWNER_CLIENT_NONCE).await);
    let (status, invite) = call(
        &state,
        request("POST", "/v1/invites", Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "member invite failed: {invite}");
    admit(
        &state,
        "/v1/invites/redeem",
        &member,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    member.token = Some(authenticate(&state, &member, MEMBER_CLIENT_NONCE).await);
    (state, owner, member)
}

async fn register_member(
    state: &Arc<AppState>,
    owner: &Party,
    name: &str,
    nonce: [u8; 32],
) -> Party {
    let mut member = Party::new(name, state.server_id());
    let (status, invite) = call(
        state,
        request("POST", "/v1/invites", Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "member invite failed: {invite}");
    admit(
        state,
        "/v1/invites/redeem",
        &member,
        invite["code"].as_str().expect("invite code"),
    )
    .await;
    member.token = Some(authenticate(state, &member, nonce).await);
    member
}

async fn create_group(state: &Arc<AppState>, owner: &Party, name: &str) -> GroupId {
    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        name,
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, name, owner.id(), created_at).expect("create event");
    create.sign(&owner.identity).expect("signed create event");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("signed state bytes")),
        "event": encode_b64(&create.to_bytes().expect("create event bytes")),
    });
    let (status, response) = call(
        state,
        request("POST", "/v1/groups", Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");
    group_id
}

async fn add_group_member(state: &Arc<AppState>, owner: &Party, group_id: GroupId, member: SynaId) {
    let (status, response) = call(
        state,
        request(
            "GET",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group fetch failed: {response}");
    let current =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored signed state");
    let mut event = GroupEvent::add(
        group_id,
        current.membership.epoch + 1,
        current.membership.revision + 1,
        owner.id(),
        member,
        GroupRole::Member,
        current
            .membership
            .membership_hash()
            .expect("membership hash"),
        now_ms(),
    )
    .expect("add event");
    event.sign(&owner.identity).expect("signed add event");
    let updated = current
        .membership
        .verify_and_apply_event(&event, &owner.identity.signing_public())
        .expect("applied add event");
    let signed = updated.sign(&owner.identity).expect("signed new state");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("signed state bytes")),
        "event": encode_b64(&event.to_bytes().expect("add event bytes")),
    });
    let (status, response) = call(
        state,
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
        "group update failed: {response}"
    );
}

async fn fetch_group_state(
    state: &Arc<AppState>,
    party: &Party,
    group_id: GroupId,
) -> SignedGroupState {
    let (status, response) = call(
        state,
        request(
            "GET",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(party.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group fetch failed: {response}");
    SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
        .expect("stored signed state")
}

async fn add_group_member_with_role(
    state: &Arc<AppState>,
    owner: &Party,
    group_id: GroupId,
    member: SynaId,
    role: GroupRole,
) {
    let current = fetch_group_state(state, owner, group_id).await;
    let mut event = GroupEvent::add(
        group_id,
        current.membership.epoch + 1,
        current.membership.revision + 1,
        owner.id(),
        member,
        role,
        current
            .membership
            .membership_hash()
            .expect("membership hash"),
        now_ms(),
    )
    .expect("add event");
    event.sign(&owner.identity).expect("signed add event");
    let updated = current
        .membership
        .verify_and_apply_event(&event, &owner.identity.signing_public())
        .expect("applied add event");
    let signed = updated.sign(&owner.identity).expect("signed new state");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("signed state bytes")),
        "event": encode_b64(&event.to_bytes().expect("add event bytes")),
    });
    let (status, response) = call(
        state,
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
        "group update failed: {response}"
    );
}

async fn admin_add_group_member(
    state: &Arc<AppState>,
    admin: &Party,
    group_id: GroupId,
    member: SynaId,
) {
    let current = fetch_group_state(state, admin, group_id).await;
    let mut event = GroupEvent::add(
        group_id,
        current.membership.epoch + 1,
        current.membership.revision + 1,
        admin.id(),
        member,
        GroupRole::Member,
        current
            .membership
            .membership_hash()
            .expect("membership hash"),
        now_ms(),
    )
    .expect("admin add event");
    event.sign(&admin.identity).expect("signed admin add event");
    let updated = current
        .membership
        .apply_event(&event)
        .expect("applied admin add event");
    let signed = SignedGroupState::sign_admin(&updated, &admin.identity, &event)
        .expect("signed admin state");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("signed state bytes")),
        "event": encode_b64(&event.to_bytes().expect("add event bytes")),
    });
    let (status, response) = call(
        state,
        request(
            "PUT",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(admin.token()),
            Some(&body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "admin group update failed: {response}"
    );
}

async fn owner_create_group_invite(
    state: &Arc<AppState>,
    owner: &Party,
    group_id: GroupId,
    max_uses: Option<u32>,
    expires_in_ms: Option<u64>,
) -> Value {
    let mut body = json!({});
    if let Some(max_uses) = max_uses {
        body["max_uses"] = json!(max_uses);
    }
    if let Some(expires_in_ms) = expires_in_ms {
        body["expires_in_ms"] = json!(expires_in_ms);
    }
    let (status, response) = call(
        state,
        request(
            "POST",
            format!("/v1/groups/{}/invites", group_id.to_hex()),
            Some(owner.token()),
            Some(&body),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "group invite create failed: {response}"
    );
    response
}

async fn redeem_group_invite(
    state: &Arc<AppState>,
    party: &Party,
    group_id: GroupId,
    code: &str,
) -> (StatusCode, Value) {
    call(
        state,
        request(
            "POST",
            format!("/v1/groups/{}/invites/redeem", group_id.to_hex()),
            Some(party.token()),
            Some(&json!({ "code": code })),
        ),
    )
    .await
}

async fn list_join_requests(
    state: &Arc<AppState>,
    party: &Party,
    group_id: GroupId,
    status: &str,
) -> (StatusCode, Value) {
    call(
        state,
        request(
            "GET",
            format!(
                "/v1/groups/{}/join-requests?status={status}",
                group_id.to_hex()
            ),
            Some(party.token()),
            None,
        ),
    )
    .await
}

#[tokio::test]
async fn admin_manages_group_invites_and_join_requests() {
    let (state, owner, requester) = setup_parties().await;
    let admin = register_member(&state, &owner, "Admin", ADMIN_CLIENT_NONCE).await;
    let member = register_member(&state, &owner, "Member", SECOND_CLIENT_NONCE).await;
    let other = register_member(&state, &owner, "Other", THIRD_CLIENT_NONCE).await;
    let group_id = create_group(&state, &owner, "Admin Invite Team").await;
    add_group_member_with_role(&state, &owner, group_id, admin.id(), GroupRole::Admin).await;
    add_group_member_with_role(&state, &owner, group_id, member.id(), GroupRole::Member).await;

    let invite_uri = format!("/v1/groups/{}/invites", group_id.to_hex());

    // An ordinary group member still cannot manage links or requests.
    let (status, response) = call(
        &state,
        request("POST", &invite_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member create: {response}");
    let (status, response) = call(
        &state,
        request("GET", &invite_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member list: {response}");
    let (status, response) = list_join_requests(&state, &member, group_id, "pending").await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "member join-request list: {response}"
    );

    // The admin creates and lists the link; the audit row names the admin.
    let created = owner_create_group_invite(&state, &admin, group_id, Some(2), None).await;
    let code = created["code"].as_str().expect("code").to_owned();
    let invite_id = created["invite_id"].as_str().expect("invite id").to_owned();
    let (status, listing) = call(
        &state,
        request("GET", &invite_uri, Some(admin.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "admin list: {listing}");
    assert_eq!(listing["invites"][0]["status"], "active");

    // Member revoke is forbidden even for a link the admin created.
    let revoke_uri = format!("/v1/groups/{}/invites/{invite_id}", group_id.to_hex());
    let (status, response) = call(
        &state,
        request("DELETE", &revoke_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member revoke: {response}");

    // Two relay members request to join. Approval only records the decision.
    let (status, first) = redeem_group_invite(&state, &requester, group_id, &code).await;
    assert_eq!(status, StatusCode::OK, "first redeem: {first}");
    let first_request = first["request_id"]
        .as_str()
        .expect("first request id")
        .to_owned();
    let (status, second) = redeem_group_invite(&state, &other, group_id, &code).await;
    assert_eq!(status, StatusCode::OK, "second redeem: {second}");
    let second_request = second["request_id"]
        .as_str()
        .expect("second request id")
        .to_owned();

    let (status, pending) = list_join_requests(&state, &admin, group_id, "pending").await;
    assert_eq!(status, StatusCode::OK, "admin pending: {pending}");
    assert_eq!(pending["requests"].as_array().expect("requests").len(), 2);

    let approve_uri = format!(
        "/v1/groups/{}/join-requests/{first_request}/approve",
        group_id.to_hex()
    );
    let reject_uri = format!(
        "/v1/groups/{}/join-requests/{second_request}/reject",
        group_id.to_hex()
    );
    let (status, response) = call(
        &state,
        request("POST", &approve_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member approve: {response}");
    let (status, response) = call(
        &state,
        request("POST", &reject_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member reject: {response}");

    let (status, approved) = call(
        &state,
        request("POST", &approve_uri, Some(admin.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "admin approve: {approved}");
    assert_eq!(approved["status"], "approved");
    let (status, idempotent) = call(
        &state,
        request("POST", &approve_uri, Some(admin.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "repeat admin approve: {idempotent}");
    assert_eq!(idempotent["status"], "approved");

    // The approval is durable but does not add membership. The request stays
    // available for the client's Retry add until the admin-signed add lands.
    let (status, all) = list_join_requests(&state, &admin, group_id, "all").await;
    assert_eq!(status, StatusCode::OK, "admin all: {all}");
    let decided = all["requests"]
        .as_array()
        .expect("requests")
        .iter()
        .find(|request| request["request_id"] == first_request)
        .expect("approved request");
    assert_eq!(decided["status"], "approved");
    assert_eq!(decided["decided_by"], admin.id().to_hex());
    let current = fetch_group_state(&state, &admin, group_id).await;
    assert!(
        !current.membership.has_member(requester.id()),
        "approval must not add group membership"
    );

    let (status, rejected) = call(
        &state,
        request("POST", &reject_uri, Some(admin.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "admin reject: {rejected}");
    assert_eq!(rejected["status"], "rejected");
    let (status, all) = list_join_requests(&state, &admin, group_id, "all").await;
    assert_eq!(status, StatusCode::OK, "admin all after reject: {all}");
    let rejected_request = all["requests"]
        .as_array()
        .expect("requests")
        .iter()
        .find(|request| request["request_id"] == second_request)
        .expect("rejected request");
    assert_eq!(rejected_request["status"], "rejected");
    assert_eq!(rejected_request["decided_by"], admin.id().to_hex());

    // The admin completes the ordinary admin-signed add after approval.
    admin_add_group_member(&state, &admin, group_id, requester.id()).await;
    let current = fetch_group_state(&state, &admin, group_id).await;
    assert!(
        current.membership.has_member(requester.id()),
        "admin-signed add must add the approved member"
    );
    let (status, all) = list_join_requests(&state, &admin, group_id, "all").await;
    assert_eq!(status, StatusCode::OK, "admin all after add: {all}");
    let decided = all["requests"]
        .as_array()
        .expect("requests")
        .iter()
        .find(|request| request["request_id"] == first_request)
        .expect("approved request after add");
    assert_eq!(
        decided["status"], "approved",
        "approval remains recorded after the client add"
    );

    // The admin cannot use the solo-owner delete path.
    let (status, response) = call(
        &state,
        request(
            "DELETE",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(admin.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT, "admin delete: {response}");
    assert_eq!(response["code"], "group_not_empty");
    let (status, _) = call(
        &state,
        request(
            "GET",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(admin.token()),
            None,
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "group must survive the admin delete"
    );

    // The admin revokes the link; revocation is scoped and audited.
    let (status, _) = call(
        &state,
        request("DELETE", &revoke_uri, Some(admin.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "admin revoke");
    let (status, listing) = call(
        &state,
        request("GET", &invite_uri, Some(admin.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "admin list after revoke: {listing}");
    assert_eq!(listing["invites"][0]["status"], "revoked");

    // Audit rows use the admin actor and never contain the raw code.
    let (status, audit) = call(
        &state,
        request("GET", "/v1/audit?limit=200", Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "audit: {audit}");
    let entries = audit["entries"].as_array().expect("audit entries");
    for action in [
        "group.invite.create",
        "group.invite.revoke",
        "group.join.approve",
        "group.join.reject",
    ] {
        let entry = entries
            .iter()
            .find(|entry| entry["action"] == action)
            .unwrap_or_else(|| panic!("missing audit action {action}"));
        assert_eq!(
            entry["actor"],
            admin.id().to_hex(),
            "audit action {action} must name the admin actor"
        );
    }
    assert!(
        !audit.to_string().contains(&code),
        "audit must never contain a raw group invite code"
    );
}

#[tokio::test]
async fn group_invite_lifecycle_approval_and_audit() {
    let (state, owner, member) = setup_parties().await;
    let other = register_member(&state, &owner, "Other", OTHER_CLIENT_NONCE).await;
    let group_id = create_group(&state, &owner, "Invite Team").await;
    let invite_uri = format!("/v1/groups/{}/invites", group_id.to_hex());

    // A regular relay member who is not a group manager cannot create or list links.
    let (status, response) = call(
        &state,
        request("POST", &invite_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member create: {response}");
    let (status, response) = call(
        &state,
        request("GET", &invite_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member list: {response}");

    let created = owner_create_group_invite(&state, &owner, group_id, None, None).await;
    let code = created["code"].as_str().expect("code").to_owned();
    let invite_id = created["invite_id"].as_str().expect("invite id").to_owned();
    assert_eq!(code.len(), 10, "group invite code is 10 Crockford chars");
    assert_eq!(created["max_uses"], 1);

    let (status, listing) = call(
        &state,
        request("GET", &invite_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "owner list: {listing}");
    assert_eq!(listing["invites"][0]["status"], "active");
    assert_eq!(listing["invites"][0]["uses"], 0);
    assert!(
        !listing.to_string().contains(&code),
        "invite listing must not expose the raw code"
    );
    assert!(listing["invites"][0].get("code").is_none());
    assert!(listing["invites"][0].get("code_hash").is_none());

    // Redemption creates one pending request and is idempotent while pending.
    let (status, redeemed) = redeem_group_invite(&state, &member, group_id, &code).await;
    assert_eq!(status, StatusCode::OK, "redeem: {redeemed}");
    assert_eq!(redeemed["status"], "pending");
    assert_eq!(redeemed["name"], "Invite Team");
    assert_eq!(redeemed["owner_id"], owner.id().to_hex());
    let request_id = redeemed["request_id"]
        .as_str()
        .expect("request id")
        .to_owned();
    let (status, again) = redeem_group_invite(&state, &member, group_id, &code).await;
    assert_eq!(status, StatusCode::OK, "duplicate redeem: {again}");
    assert_eq!(again["request_id"], request_id);
    let (status, listing) = call(
        &state,
        request("GET", &invite_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        listing["invites"][0]["uses"], 1,
        "a repeated pending redemption must not spend another use"
    );

    // A regular relay member who is not a group manager cannot list or decide requests.
    let (status, response) = list_join_requests(&state, &member, group_id, "pending").await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "member request list: {response}"
    );
    let approve_uri = format!(
        "/v1/groups/{}/join-requests/{request_id}/approve",
        group_id.to_hex()
    );
    let (status, response) = call(
        &state,
        request("POST", &approve_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member approve: {response}");

    let (status, pending) = list_join_requests(&state, &owner, group_id, "pending").await;
    assert_eq!(status, StatusCode::OK, "owner requests: {pending}");
    assert_eq!(pending["requests"].as_array().expect("requests").len(), 1);
    assert_eq!(pending["requests"][0]["syna_id"], member.id().to_hex());
    assert_eq!(pending["requests"][0]["status"], "pending");

    // Reject the first request, then approve a second link.
    let reject_uri = format!(
        "/v1/groups/{}/join-requests/{request_id}/reject",
        group_id.to_hex()
    );
    let (status, rejected) = call(
        &state,
        request("POST", &reject_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "reject: {rejected}");
    assert_eq!(rejected["status"], "rejected");
    let (status, response) = call(
        &state,
        request("POST", &approve_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "approve after reject: {response}"
    );

    let second = owner_create_group_invite(&state, &owner, group_id, Some(2), None).await;
    let second_code = second["code"].as_str().expect("second code");
    let (status, second_request) =
        redeem_group_invite(&state, &member, group_id, second_code).await;
    assert_eq!(status, StatusCode::OK, "second redeem: {second_request}");
    let second_request_id = second_request["request_id"]
        .as_str()
        .expect("second request id");
    let approve_second = format!(
        "/v1/groups/{}/join-requests/{second_request_id}/approve",
        group_id.to_hex()
    );
    let (status, approved) = call(
        &state,
        request("POST", &approve_second, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "approve: {approved}");
    assert_eq!(approved["syna_id"], member.id().to_hex());
    assert_eq!(approved["status"], "approved");
    let (status, idempotent) = call(
        &state,
        request("POST", &approve_second, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "repeat approve: {idempotent}");
    assert_eq!(idempotent["status"], "approved");
    let reject_second = format!(
        "/v1/groups/{}/join-requests/{second_request_id}/reject",
        group_id.to_hex()
    );
    let (status, response) = call(
        &state,
        request("POST", &reject_second, Some(owner.token()), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "reject after approve: {response}"
    );

    let (status, response) = call(
        &state,
        request(
            "POST",
            format!(
                "/v1/groups/{}/join-requests/{}/approve",
                group_id.to_hex(),
                "00".repeat(16)
            ),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND, "unknown request: {response}");

    // Approval alone never changes membership. A manager still has to commit the
    // signed add; once they do, a new invite redemption reports membership.
    add_group_member(&state, &owner, group_id, member.id()).await;
    let third = owner_create_group_invite(&state, &owner, group_id, None, None).await;
    let (status, response) = redeem_group_invite(
        &state,
        &member,
        group_id,
        third["code"].as_str().expect("third code"),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "already-member redeem: {response}"
    );
    assert_eq!(response["code"], "already_group_member");

    // Revocation is scoped to the group and reflected in the manager listing.
    let third_invite_id = third["invite_id"].as_str().expect("third invite id");
    let revoke_uri = format!("/v1/groups/{}/invites/{invite_id}", group_id.to_hex());
    let (status, response) = call(
        &state,
        request("DELETE", &revoke_uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "member revoke: {response}");
    let (status, _) = call(
        &state,
        request("DELETE", &revoke_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let fourth = owner_create_group_invite(&state, &owner, group_id, None, None).await;
    let fourth_code = fourth["code"].as_str().expect("fourth code").to_owned();
    let fourth_invite_id = fourth["invite_id"].as_str().expect("fourth invite id");
    let (status, _) = call(
        &state,
        request(
            "DELETE",
            format!(
                "/v1/groups/{}/invites/{fourth_invite_id}",
                group_id.to_hex()
            ),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, listing) = call(
        &state,
        request("GET", &invite_uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let invites = listing["invites"].as_array().expect("invites");
    let find = |id: &str| {
        invites
            .iter()
            .find(|invite| invite["invite_id"] == id)
            .expect("listed invite")
    };
    assert_eq!(find(&invite_id)["status"], "revoked");
    assert_eq!(find(third_invite_id)["status"], "active");
    assert_eq!(find(fourth_invite_id)["status"], "revoked");
    let (status, response) = redeem_group_invite(&state, &other, group_id, &fourth_code).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "revoked redeem: {response}");
    assert_eq!(response["code"], "invalid_group_invite");

    // Audit rows use identifiers and metadata only, never the raw code.
    let (status, audit) = call(
        &state,
        request("GET", "/v1/audit?limit=200", Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "audit: {audit}");
    let actions: Vec<&str> = audit["entries"]
        .as_array()
        .expect("audit entries")
        .iter()
        .filter_map(|entry| entry["action"].as_str())
        .collect();
    for expected in [
        "group.invite.create",
        "group.invite.revoke",
        "group.join.approve",
        "group.join.reject",
    ] {
        assert!(
            actions.contains(&expected),
            "missing audit action {expected}"
        );
    }
    assert!(
        !audit.to_string().contains(&code),
        "audit must never contain a raw group invite code"
    );
    assert!(
        !audit.to_string().contains(second_code),
        "audit must never contain a raw group invite code"
    );
    assert!(
        !audit.to_string().contains(&fourth_code),
        "audit must never contain a raw group invite code"
    );

    // Manager listing shares a bounded management bucket. Repeated polling must
    // eventually return 429 rather than allowing unlimited DB work.
    let mut owner_limited = false;
    for _ in 0..100 {
        let (status, response) = list_join_requests(&state, &owner, group_id, "pending").await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            assert_eq!(response["code"], "rate_limited");
            owner_limited = true;
            break;
        }
        assert_eq!(status, StatusCode::OK, "manager listing: {response}");
    }
    assert!(
        owner_limited,
        "owner join-request listing must be rate-limited"
    );
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn concurrent_redeem_cannot_exceed_max_uses() {
    let (state, owner, first) = setup_parties().await;
    let second = register_member(&state, &owner, "Second", OTHER_CLIENT_NONCE).await;
    let group_id = create_group(&state, &owner, "Race Team").await;
    let invite = owner_create_group_invite(&state, &owner, group_id, Some(1), None).await;
    let code = invite["code"].as_str().expect("code").to_owned();

    let (first_result, second_result) = tokio::join!(
        redeem_group_invite(&state, &first, group_id, &code),
        redeem_group_invite(&state, &second, group_id, &code),
    );
    let statuses = [first_result.0, second_result.0];
    assert_eq!(
        statuses
            .iter()
            .filter(|status| **status == StatusCode::OK)
            .count(),
        1,
        "exactly one concurrent redemption may spend the single use: {first_result:?} {second_result:?}"
    );
    assert_eq!(
        statuses
            .iter()
            .filter(|status| **status == StatusCode::FORBIDDEN)
            .count(),
        1,
        "the loser must get invalid_group_invite: {first_result:?} {second_result:?}"
    );
    let (status, listing) = call(
        &state,
        request(
            "GET",
            format!("/v1/groups/{}/invites", group_id.to_hex()),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(listing["invites"][0]["uses"], 1);
}

#[tokio::test]
async fn group_invite_expiry_uses_and_rate_limit() {
    let (state, owner, member) = setup_parties().await;
    let other = register_member(&state, &owner, "Other", OTHER_CLIENT_NONCE).await;
    let group_id = create_group(&state, &owner, "Limited Team").await;

    // A single-use invite admits exactly one pending request.
    let single = owner_create_group_invite(&state, &owner, group_id, Some(1), None).await;
    let single_code = single["code"].as_str().expect("code");
    let single_invite_id = single["invite_id"].as_str().expect("invite id");
    let (status, response) = redeem_group_invite(&state, &member, group_id, single_code).await;
    assert_eq!(status, StatusCode::OK, "first use: {response}");
    let single_request_id = response["request_id"].as_str().expect("request id");
    let (status, response) = redeem_group_invite(&state, &other, group_id, single_code).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "second use: {response}");
    assert_eq!(response["code"], "invalid_group_invite");
    let (status, listing) = call(
        &state,
        request(
            "GET",
            format!("/v1/groups/{}/invites", group_id.to_hex()),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(listing["invites"][0]["uses"], 1);
    assert_eq!(listing["invites"][0]["status"], "used");

    // Revoking a link expires its undecided requests, so a manager cannot
    // approve a request whose link no longer admits anyone.
    let (status, _) = call(
        &state,
        request(
            "DELETE",
            format!(
                "/v1/groups/{}/invites/{single_invite_id}",
                group_id.to_hex()
            ),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, all_requests) = list_join_requests(&state, &owner, group_id, "all").await;
    assert_eq!(status, StatusCode::OK, "all requests: {all_requests}");
    let expired = all_requests["requests"]
        .as_array()
        .expect("requests")
        .iter()
        .find(|request| request["request_id"] == single_request_id)
        .expect("revoked request");
    assert_eq!(expired["status"], "expired");
    let (status, response) = call(
        &state,
        request(
            "POST",
            format!(
                "/v1/groups/{}/join-requests/{single_request_id}/approve",
                group_id.to_hex()
            ),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "approve expired request: {response}"
    );

    // Expiry is rechecked at redemption and at manager listing.
    let short = owner_create_group_invite(&state, &owner, group_id, Some(10), Some(1)).await;
    tokio::time::sleep(std::time::Duration::from_millis(5)).await;
    let (status, response) = redeem_group_invite(
        &state,
        &other,
        group_id,
        short["code"].as_str().expect("code"),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "expired redeem: {response}");
    let (status, listing) = call(
        &state,
        request(
            "GET",
            format!("/v1/groups/{}/invites", group_id.to_hex()),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert!(
        listing["invites"]
            .as_array()
            .expect("invites")
            .iter()
            .any(|invite| invite["status"] == "expired")
    );

    // An unknown group is not an oracle: both IDs are valid but absent.
    let unknown = GroupId::generate().expect("unknown group ID");
    let (status, response) = redeem_group_invite(&state, &other, unknown, "ABCDE12345").await;
    assert_eq!(status, StatusCode::NOT_FOUND, "unknown group: {response}");

    // A burst of redemption attempts is bounded per identity. With no active
    // invite, requests never reach Argon2, so this measures only the bucket.
    let fresh_group = create_group(&state, &owner, "Rate Limit Team").await;
    let mut limited = false;
    for _ in 0..20 {
        let (status, response) =
            redeem_group_invite(&state, &other, fresh_group, "ABCDE12345").await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            assert_eq!(response["code"], "rate_limited");
            limited = true;
            break;
        }
        assert_eq!(status, StatusCode::FORBIDDEN, "unexpected: {response}");
    }
    assert!(limited, "group invite redemption must be rate-limited");

    // Unauthenticated redemption is rejected before any invite work.
    let (status, _) = call(
        &state,
        request(
            "POST",
            format!("/v1/groups/{}/invites/redeem", fresh_group.to_hex()),
            None,
            Some(&json!({ "code": "ABCDE12345" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
}
