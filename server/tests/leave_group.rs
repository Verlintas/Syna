//! Self-leave integration tests for the group mirror.
//!
//! These drive the Axum router in-process with real Syna identities and signed
//! group states. The server verifies the member-signed leave event and successor
//! state against its stored owner-signed state before mutating the mirror.

use std::path::PathBuf;
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use rusqlite::{Connection, OptionalExtension, params};
use serde_json::{Value, json};
use syna_core::SynaId;
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::group::{
    GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole, GroupUpdate, SignedGroupState,
    leave_group,
};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_server::api::{AppState, app};
use tower::ServiceExt;

const DEVICE_ID: u16 = 0;
const PNG: &[u8] = &[
    0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00,
];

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

struct TestServer {
    state: Arc<AppState>,
    db_path: PathBuf,
    avatar_dir: PathBuf,
    _root: tempfile::TempDir,
}

impl TestServer {
    fn new() -> Self {
        let root = tempfile::tempdir().expect("temporary server directory");
        let db_path = root.path().join("syna.sqlite");
        let blob_dir = root.path().join("blobs");
        let avatar_dir = root.path().join("avatars");
        let state = Arc::new(
            AppState::new_with_dirs(
                db_path.to_str().expect("database path"),
                None,
                blob_dir,
                &avatar_dir,
            )
            .expect("in-memory server"),
        );
        Self {
            state,
            db_path,
            avatar_dir,
            _root: root,
        }
    }

    fn open_db(&self) -> Connection {
        Connection::open(&self.db_path).expect("open test database")
    }

    fn avatar_path(&self, avatar_id: &str) -> PathBuf {
        self.avatar_dir.join("groups").join(avatar_id)
    }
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

struct TestGroup {
    group_id: GroupId,
    state: SignedGroupState,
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

async fn onboard(server: &TestServer, names: &[&str]) -> Vec<Party> {
    assert!(!names.is_empty(), "at least one party is required");
    let server_id = server.state.server_id();
    let mut parties: Vec<Party> = names
        .iter()
        .map(|name| Party::new(name, server_id))
        .collect();
    admit(
        &server.state,
        "/v1/setup",
        &parties[0],
        server.state.setup_code(),
    )
    .await;
    let owner_nonce = challenge(&server.state).await;
    parties[0].token =
        Some(authenticate(&server.state, &parties[0], owner_nonce, [0x11; 32]).await);
    let owner_token = parties[0].token().to_owned();
    for (index, party) in parties.iter_mut().enumerate().skip(1) {
        let invite = create_invite(&server.state, &owner_token).await;
        admit(
            &server.state,
            "/v1/invites/redeem",
            party,
            invite["code"].as_str().expect("invite code"),
        )
        .await;
        let nonce = challenge(&server.state).await;
        party.token = Some(
            authenticate(
                &server.state,
                party,
                nonce,
                [u8::try_from(index)
                    .expect("small party index")
                    .saturating_add(0x20); 32],
            )
            .await,
        );
    }
    parties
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

async fn create_group(
    server: &TestServer,
    owner: &Party,
    name: &str,
    members: &[&Party],
) -> TestGroup {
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
    let mut signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, name, owner.id(), created_at).expect("create event");
    create.sign(&owner.identity).expect("signed create event");

    let body = group_state_body(&signed, Some(&create));
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/groups", Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");

    for (index, member) in members.iter().enumerate() {
        let current = &signed.membership;
        let mut add = GroupEvent::add(
            group_id,
            current.epoch + 1,
            current.revision + 1,
            owner.id(),
            member.id(),
            GroupRole::Member,
            current.membership_hash().expect("membership hash"),
            created_at + 1 + index as u64,
        )
        .expect("add event");
        add.sign(&owner.identity).expect("signed add event");
        let updated = current
            .verify_and_apply_event(&add, &owner.identity.signing_public())
            .expect("applied add event");
        signed = updated.sign(&owner.identity).expect("signed new state");
        let body = group_state_body(&signed, Some(&add));
        let (status, response) = call(
            &server.state,
            request(
                "PUT",
                format!("/v1/groups/{group_id}"),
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
    }

    TestGroup {
        group_id,
        state: signed,
    }
}

/// Builds a signed leave update without the core's current-member/owner checks.
///
/// The server must reject these defense-in-depth cases itself.
fn crafted_leave(identity: &Identity, previous: &SignedGroupState, now_ms: u64) -> GroupUpdate {
    let current = &previous.membership;
    let epoch = current.epoch + 1;
    let revision = current.revision + 1;
    let mut event = GroupEvent::leave(
        current.group_id,
        epoch,
        revision,
        identity.syna_id(),
        current.membership_hash().expect("membership hash"),
        now_ms,
    )
    .expect("leave event");
    event.sign(identity).expect("signed leave event");
    let mut membership = current.clone();
    membership.epoch = epoch;
    membership.revision = revision;
    membership.updated_at = now_ms.max(membership.updated_at);
    let state = SignedGroupState::sign_leave(&membership, identity, &event)
        .expect("signed leave successor state");
    GroupUpdate { state, event }
}

fn leave_body(update: &GroupUpdate) -> Value {
    json!({
        "state": encode_b64(&update.state.to_bytes().expect("successor state bytes")),
        "event": encode_b64(&update.event.to_bytes().expect("leave event bytes")),
    })
}

async fn post_leave(
    server: &TestServer,
    group_id: GroupId,
    token: &str,
    body: &Value,
) -> (StatusCode, Value) {
    call(
        &server.state,
        request(
            "POST",
            format!("/v1/groups/{}/leave", group_id.to_hex()),
            Some(token),
            Some(body),
        ),
    )
    .await
}

async fn fetch_group(server: &TestServer, group_id: GroupId, token: &str) -> (StatusCode, Value) {
    call(
        &server.state,
        request(
            "GET",
            format!("/v1/groups/{}", group_id.to_hex()),
            Some(token),
            None,
        ),
    )
    .await
}

async fn list_groups(server: &TestServer, token: &str) -> (StatusCode, Value) {
    call(
        &server.state,
        request("GET", "/v1/groups", Some(token), None),
    )
    .await
}

async fn upload_group_avatar(
    server: &TestServer,
    group_id: GroupId,
    token: &str,
) -> (StatusCode, Value) {
    let request = Request::builder()
        .method("POST")
        .uri(format!("/v1/groups/{}/avatars", group_id.to_hex()))
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .header(header::CONTENT_TYPE, "image/png")
        .body(Body::from(PNG.to_vec()))
        .expect("avatar upload request");
    let response = app(Arc::clone(&server.state))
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
    let value = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
    (status, value)
}

fn stored_group_row(server: &TestServer, group_id: GroupId) -> Option<(i64, i64, Vec<u8>)> {
    server
        .open_db()
        .query_row(
            "SELECT epoch, revision, state FROM groups WHERE group_id = ?1",
            params![group_id.to_hex()],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()
        .expect("group row")
}

fn stored_group_state(server: &TestServer, group_id: GroupId) -> Option<SignedGroupState> {
    stored_group_row(server, group_id)
        .map(|(_, _, bytes)| SignedGroupState::from_bytes(&bytes).expect("stored signed state"))
}

fn stored_group_event(
    server: &TestServer,
    group_id: GroupId,
) -> Option<(Option<Vec<u8>>, Option<String>)> {
    server
        .open_db()
        .query_row(
            "SELECT event, event_actor FROM groups WHERE group_id = ?1",
            params![group_id.to_hex()],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()
        .expect("group event row")
}

fn stored_group_actor_public(server: &TestServer, group_id: GroupId) -> Option<Vec<u8>> {
    server
        .open_db()
        .query_row(
            "SELECT event_actor_public FROM groups WHERE group_id = ?1",
            params![group_id.to_hex()],
            |row| row.get(0),
        )
        .optional()
        .expect("group actor public row")
        .flatten()
}

fn stored_member_ids(server: &TestServer, group_id: GroupId) -> Vec<String> {
    let db = server.open_db();
    let mut statement = db
        .prepare("SELECT syna_id FROM group_members WHERE group_id = ?1 ORDER BY syna_id")
        .expect("prepare member query");
    let rows = statement
        .query_map(params![group_id.to_hex()], |row| row.get::<_, String>(0))
        .expect("query members");
    rows.map(|row| row.expect("member row")).collect()
}

fn sorted_ids(ids: &[SynaId]) -> Vec<String> {
    let mut values: Vec<String> = ids.iter().map(SynaId::to_hex).collect();
    values.sort();
    values
}

fn stored_group_avatar_ids(server: &TestServer, group_id: GroupId) -> Vec<String> {
    let db = server.open_db();
    let mut statement = db
        .prepare("SELECT avatar_id FROM group_avatars WHERE group_id = ?1 ORDER BY avatar_id")
        .expect("prepare avatar query");
    let rows = statement
        .query_map(params![group_id.to_hex()], |row| row.get::<_, String>(0))
        .expect("query avatars");
    rows.map(|row| row.expect("avatar row")).collect()
}

#[tokio::test]
async fn member_can_leave_and_mirror_updates() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Leave Test", &[member]).await;

    let update = leave_group(
        &member.identity,
        &group.state.to_bytes().expect("group state bytes"),
        now_ms(),
    )
    .expect("member leave");
    assert_eq!(
        update.state.membership.epoch,
        group.state.membership.epoch + 1
    );
    assert_eq!(
        update.state.membership.revision,
        group.state.membership.revision + 1
    );
    assert!(!update.state.membership.has_member(member.id()));

    let (status, response) = post_leave(
        &server,
        group.group_id,
        member.token(),
        &leave_body(&update),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "member leave failed: {response}"
    );

    let expected_epoch = i64::try_from(group.state.membership.epoch).unwrap() + 1;
    let expected_revision = i64::try_from(group.state.membership.revision).unwrap() + 1;
    let expected_event = update.event.to_bytes().expect("leave event bytes");
    let (epoch, revision, state_bytes) =
        stored_group_row(&server, group.group_id).expect("group row retained");
    assert_eq!(epoch, expected_epoch);
    assert_eq!(revision, expected_revision);
    let stored = SignedGroupState::from_bytes(&state_bytes).expect("stored state");
    assert_eq!(stored, update.state);
    assert_eq!(stored.membership.epoch, update.state.membership.epoch);
    assert_eq!(stored.membership.revision, update.state.membership.revision);
    assert_eq!(stored.membership.members.len(), 1);
    assert!(!stored.membership.has_member(member.id()));
    assert_eq!(
        stored_member_ids(&server, group.group_id),
        vec![owner.id().to_hex()],
        "group_members mirror must drop the leaving member"
    );
    assert_eq!(
        stored_group_event(&server, group.group_id).expect("group event row retained"),
        (Some(expected_event.clone()), Some(member.id().to_hex())),
        "the member-signed leave event and caller actor must be stored verbatim"
    );
    assert_eq!(
        stored_group_actor_public(&server, group.group_id),
        Some(member.identity.signing_public().to_vec()),
        "the leave actor signing key must be stored with the event"
    );

    let (status, response) = fetch_group(&server, group.group_id, owner.token()).await;
    assert_eq!(status, StatusCode::OK, "owner fetch failed: {response}");
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("fetched state");
    assert_eq!(fetched, update.state);
    assert_eq!(
        response["event"],
        encode_b64(&expected_event),
        "leave response must return the leave event for client verification"
    );
    assert_eq!(response["event_actor"], member.id().to_hex());
    assert_eq!(
        response["event_actor_public"],
        encode_hex(&member.identity.signing_public()),
        "the leave response must expose the actor signing public key"
    );

    let (status, _) = fetch_group(&server, group.group_id, member.token()).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "a departed member must not fetch the group"
    );

    let (status, response) = list_groups(&server, member.token()).await;
    assert_eq!(status, StatusCode::OK, "member list failed: {response}");
    assert!(
        !response["groups"]
            .as_array()
            .expect("groups array")
            .iter()
            .any(|entry| entry["group_id"] == group.group_id.to_hex())
    );
    let (status, response) = list_groups(&server, owner.token()).await;
    assert_eq!(status, StatusCode::OK, "owner list failed: {response}");
    assert!(
        response["groups"]
            .as_array()
            .expect("groups array")
            .iter()
            .any(|entry| entry["group_id"] == group.group_id.to_hex())
    );
}

#[tokio::test]
async fn legacy_group_without_event_still_returns_state() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner"]).await;
    let owner = &parties[0];
    let group = create_group(&server, owner, "Legacy", &[]).await;

    // Simulate a row created before events were retained.
    server
        .open_db()
        .execute(
            "UPDATE groups
             SET event = NULL, event_actor = NULL, event_actor_public = NULL
             WHERE group_id = ?1",
            params![group.group_id.to_hex()],
        )
        .expect("clear retained event");
    assert_eq!(
        stored_group_event(&server, group.group_id).expect("legacy group row"),
        (None, None)
    );

    let (status, response) = fetch_group(&server, group.group_id, owner.token()).await;
    assert_eq!(status, StatusCode::OK, "legacy fetch failed: {response}");
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("legacy stored state");
    assert_eq!(fetched, group.state);
    assert!(response.get("event").is_none());
    assert!(response.get("event_actor").is_none());
    assert!(response.get("event_actor_public").is_none());
}

#[tokio::test]
async fn legacy_group_without_actor_public_still_returns_state() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner"]).await;
    let owner = &parties[0];
    let group = create_group(&server, owner, "Legacy Actor Key", &[]).await;

    // Simulate a row migrated from a build that retained event/actor but not
    // the actor signing public key.
    server
        .open_db()
        .execute(
            "UPDATE groups SET event_actor_public = NULL WHERE group_id = ?1",
            params![group.group_id.to_hex()],
        )
        .expect("clear retained actor public key");
    assert_eq!(stored_group_actor_public(&server, group.group_id), None);

    let (status, response) = fetch_group(&server, group.group_id, owner.token()).await;
    assert_eq!(status, StatusCode::OK, "legacy fetch failed: {response}");
    let fetched =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("legacy stored state");
    assert_eq!(fetched, group.state);
    assert!(response.get("event_actor_public").is_none());
    assert_eq!(response["event_actor"], owner.id().to_hex());
}

#[tokio::test]
async fn leave_response_includes_actor_public_key() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Leave Actor Key", &[member]).await;

    let update = leave_group(
        &member.identity,
        &group.state.to_bytes().expect("group state bytes"),
        now_ms(),
    )
    .expect("member leave");
    let (status, response) = post_leave(
        &server,
        group.group_id,
        member.token(),
        &leave_body(&update),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "member leave failed: {response}"
    );

    let (status, response) = fetch_group(&server, group.group_id, owner.token()).await;
    assert_eq!(status, StatusCode::OK, "owner fetch failed: {response}");
    let expected_public = encode_hex(&member.identity.signing_public());
    assert_eq!(response["event_actor"], member.id().to_hex());
    assert_eq!(response["event_actor_public"], expected_public);
    assert_eq!(expected_public.len(), 64);
    assert!(expected_public.bytes().all(|byte| byte.is_ascii_hexdigit()));
    assert_eq!(
        stored_group_actor_public(&server, group.group_id),
        Some(member.identity.signing_public().to_vec())
    );
}

#[tokio::test]
async fn non_member_cannot_leave() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member", "Outsider"]).await;
    let (owner, member, outsider) = (&parties[0], &parties[1], &parties[2]);
    let group = create_group(&server, owner, "Leave Test", &[member]).await;

    let update = crafted_leave(&outsider.identity, &group.state, now_ms());
    let (status, response) = post_leave(
        &server,
        group.group_id,
        outsider.token(),
        &leave_body(&update),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "non-member leave accepted: {response}"
    );
    assert_eq!(response["code"], "not_group_member");

    let stored = stored_group_state(&server, group.group_id).expect("group row retained");
    assert_eq!(stored, group.state);
    assert_eq!(
        stored_member_ids(&server, group.group_id),
        sorted_ids(&[owner.id(), member.id()])
    );
}

#[tokio::test]
async fn owner_with_other_members_cannot_leave() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Leave Test", &[member]).await;

    // The core refuses to build this leave; craft signed bytes directly so the
    // server's own defense-in-depth owner check is exercised.
    let update = crafted_leave(&owner.identity, &group.state, now_ms());
    let (status, response) =
        post_leave(&server, group.group_id, owner.token(), &leave_body(&update)).await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "owner leave with remaining members accepted: {response}"
    );
    assert_eq!(response["code"], "owner_transfer_required");

    let stored = stored_group_state(&server, group.group_id).expect("group row retained");
    assert_eq!(stored, group.state);
    assert_eq!(
        stored_member_ids(&server, group.group_id),
        sorted_ids(&[owner.id(), member.id()])
    );
}

#[tokio::test]
async fn sole_owner_leave_deletes_group_mirror() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner"]).await;
    let owner = &parties[0];
    let group = create_group(&server, owner, "Solo", &[]).await;

    let (status, upload) = upload_group_avatar(&server, group.group_id, owner.token()).await;
    assert_eq!(status, StatusCode::OK, "avatar upload failed: {upload}");
    let avatar_id = upload["avatar_id"].as_str().expect("avatar id").to_owned();
    assert_eq!(
        stored_group_avatar_ids(&server, group.group_id),
        vec![avatar_id.clone()]
    );
    assert!(server.avatar_path(&avatar_id).exists());

    let update = leave_group(
        &owner.identity,
        &group.state.to_bytes().expect("group state bytes"),
        now_ms(),
    )
    .expect("sole owner leave");
    assert!(update.state.membership.members.is_empty());

    let (status, response) =
        post_leave(&server, group.group_id, owner.token(), &leave_body(&update)).await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "sole owner leave failed: {response}"
    );

    assert!(
        stored_group_row(&server, group.group_id).is_none(),
        "terminal zero-member group row must be deleted"
    );
    assert!(stored_member_ids(&server, group.group_id).is_empty());
    assert!(stored_group_avatar_ids(&server, group.group_id).is_empty());
    assert!(
        !server.avatar_path(&avatar_id).exists(),
        "group avatar file must be removed"
    );

    let (status, _) = fetch_group(&server, group.group_id, owner.token()).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, response) = list_groups(&server, owner.token()).await;
    assert_eq!(status, StatusCode::OK, "group list failed: {response}");
    assert!(
        response["groups"]
            .as_array()
            .expect("groups array")
            .is_empty()
    );
}

#[tokio::test]
async fn tampered_state_or_event_rejected() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Leave Test", &[member]).await;
    let update = leave_group(
        &member.identity,
        &group.state.to_bytes().expect("group state bytes"),
        now_ms(),
    )
    .expect("member leave");

    let mut tampered_event = update.event.clone();
    tampered_event.timestamp += 1;
    let body = json!({
        "state": encode_b64(&update.state.to_bytes().expect("state bytes")),
        "event": encode_b64(&tampered_event.to_bytes().expect("event bytes")),
    });
    let (status, response) = post_leave(&server, group.group_id, member.token(), &body).await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "tampered event accepted: {response}"
    );
    assert_eq!(response["code"], "invalid_group_event");
    assert_eq!(
        stored_group_state(&server, group.group_id).expect("group row retained"),
        group.state
    );

    let mut tampered_state = update.state.clone();
    tampered_state.membership.name = "Mallory".to_owned();
    let body = json!({
        "state": encode_b64(&tampered_state.to_bytes().expect("state bytes")),
        "event": encode_b64(&update.event.to_bytes().expect("event bytes")),
    });
    let (status, response) = post_leave(&server, group.group_id, member.token(), &body).await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "tampered state accepted: {response}"
    );
    assert_eq!(response["code"], "invalid_group_state");
    assert_eq!(
        stored_group_state(&server, group.group_id).expect("group row retained"),
        group.state
    );
    assert_eq!(
        stored_member_ids(&server, group.group_id),
        sorted_ids(&[owner.id(), member.id()])
    );
}

#[tokio::test]
async fn wrong_group_or_actor_rejected() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group_a = create_group(&server, owner, "Group A", &[member]).await;
    let group_b = create_group(&server, owner, "Group B", &[member]).await;

    let update = leave_group(
        &member.identity,
        &group_a.state.to_bytes().expect("group state bytes"),
        now_ms(),
    )
    .expect("member leave");

    let (status, response) = post_leave(
        &server,
        group_b.group_id,
        member.token(),
        &leave_body(&update),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "wrong-group leave accepted: {response}"
    );
    assert_eq!(response["code"], "group_mismatch");
    assert_eq!(
        stored_group_state(&server, group_b.group_id).expect("group B row retained"),
        group_b.state
    );

    let (status, response) = post_leave(
        &server,
        group_a.group_id,
        owner.token(),
        &leave_body(&update),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "wrong-actor leave accepted: {response}"
    );
    assert_eq!(response["code"], "group_event_mismatch");
    assert_eq!(
        stored_group_state(&server, group_a.group_id).expect("group A row retained"),
        group_a.state
    );
    assert_eq!(
        stored_member_ids(&server, group_a.group_id),
        sorted_ids(&[owner.id(), member.id()])
    );
}

#[tokio::test]
async fn replay_old_leave_rejected() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Leave Test", &[member]).await;

    let old_update = leave_group(
        &member.identity,
        &group.state.to_bytes().expect("group state bytes"),
        now_ms(),
    )
    .expect("member leave");

    // Move the group to a newer revision without removing the member, then
    // replay the now-stale leave against the old previous hash.
    let current = &group.state.membership;
    let mut rename = GroupEvent::update_name(
        group.group_id,
        current.epoch,
        current.revision + 1,
        owner.id(),
        "Renamed",
        current.membership_hash().expect("membership hash"),
        now_ms(),
    )
    .expect("rename event");
    rename.sign(&owner.identity).expect("signed rename event");
    let renamed = current
        .verify_and_apply_event(&rename, &owner.identity.signing_public())
        .expect("applied rename");
    let renamed_signed = renamed.sign(&owner.identity).expect("signed rename state");
    let body = group_state_body(&renamed_signed, Some(&rename));
    let (status, response) = call(
        &server.state,
        request(
            "PUT",
            format!("/v1/groups/{}", group.group_id),
            Some(owner.token()),
            Some(&body),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "rename failed: {response}");

    let (status, response) = post_leave(
        &server,
        group.group_id,
        member.token(),
        &leave_body(&old_update),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::CONFLICT,
        "stale leave accepted: {response}"
    );
    assert_eq!(response["code"], "membership_changed");

    let (epoch, revision, _) =
        stored_group_row(&server, group.group_id).expect("group row retained");
    assert_eq!(
        epoch,
        i64::try_from(renamed_signed.membership.epoch).unwrap()
    );
    assert_eq!(
        revision,
        i64::try_from(renamed_signed.membership.revision).unwrap()
    );
    assert_eq!(
        stored_group_state(&server, group.group_id).expect("group row retained"),
        renamed_signed
    );
    assert_eq!(
        stored_member_ids(&server, group.group_id),
        sorted_ids(&[owner.id(), member.id()])
    );
}
