//! MLS group log and KeyPackage service integration tests.
//!
//! These drive the Axum router in-process with real Syna identities. They cover
//! opaque ciphertext ordering, membership authorization, size limits, and the
//! one-time KeyPackage delivery contract.

use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Instant, SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use http_body_util::BodyExt;
use rusqlite::{Connection, params};
use serde_json::{Value, json};
use syna_core::SynaId;
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::group::{
    GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole, SignedGroupState,
    set_group_member_role, transfer_group_owner,
};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_server::api::{AppState, GROUP_MESSAGE_FETCH_PAGE, app};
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

fn decode_b64(value: &str) -> Vec<u8> {
    URL_SAFE_NO_PAD.decode(value).expect("base64url value")
}

struct TestServer {
    state: Arc<AppState>,
    db_path: PathBuf,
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
            _root: root,
        }
    }

    fn open_db(&self) -> Connection {
        Connection::open(&self.db_path).expect("open test database")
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

    TestGroup { group_id }
}

async fn promote_to_admin(server: &TestServer, group: &TestGroup, owner: &Party, target: &Party) {
    let uri = format!("/v1/groups/{}", group.group_id.to_hex());
    let (status, response) = call(
        &server.state,
        request("GET", &uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group fetch failed: {response}");
    let previous =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored state");
    let update = set_group_member_role(
        &owner.identity,
        &previous.to_bytes().expect("state bytes"),
        target.id(),
        GroupRole::Admin,
        now_ms(),
    )
    .expect("owner promotes member");
    let (status, response) = call(
        &server.state,
        request(
            "PUT",
            &uri,
            Some(owner.token()),
            Some(&group_state_body(&update.state, Some(&update.event))),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "promote failed: {response}");
}

fn messages_uri(group: &TestGroup, after_seq: Option<u64>, limit: Option<u32>) -> String {
    let mut uri = format!("/v1/groups/{}/messages", group.group_id.to_hex());
    let mut separator = '?';
    if let Some(after_seq) = after_seq {
        uri.push(separator);
        separator = '&';
        uri.push_str(&format!("after_seq={after_seq}"));
    }
    if let Some(limit) = limit {
        uri.push(separator);
        uri.push_str(&format!("limit={limit}"));
    }
    uri
}

async fn send_message(
    server: &TestServer,
    group: &TestGroup,
    token: &str,
    ciphertext: &[u8],
    epoch: u64,
) -> (StatusCode, Value) {
    let body = json!({
        "ciphertext": encode_b64(ciphertext),
        "epoch": epoch,
    });
    call(
        &server.state,
        request(
            "POST",
            format!("/v1/groups/{}/messages", group.group_id.to_hex()),
            Some(token),
            Some(&body),
        ),
    )
    .await
}

struct SendOptions<'a> {
    kind: &'a str,
    recipient_id: Option<SynaId>,
    message_id: Option<&'a str>,
}

impl Default for SendOptions<'_> {
    fn default() -> Self {
        Self {
            kind: "application",
            recipient_id: None,
            message_id: None,
        }
    }
}

impl<'a> SendOptions<'a> {
    fn kind(kind: &'a str) -> Self {
        Self {
            kind,
            ..Self::default()
        }
    }
}

async fn send_message_with(
    server: &TestServer,
    group: &TestGroup,
    token: &str,
    ciphertext: &[u8],
    epoch: u64,
    options: SendOptions<'_>,
) -> (StatusCode, Value) {
    let body = json!({
        "ciphertext": encode_b64(ciphertext),
        "epoch": epoch,
        "kind": options.kind,
        "recipient_id": options.recipient_id.map(|id| id.to_hex()),
        "message_id": options.message_id,
    });
    call(
        &server.state,
        request(
            "POST",
            format!("/v1/groups/{}/messages", group.group_id.to_hex()),
            Some(token),
            Some(&body),
        ),
    )
    .await
}

async fn fetch_messages(
    server: &TestServer,
    group: &TestGroup,
    token: &str,
    after_seq: Option<u64>,
    limit: Option<u32>,
) -> (StatusCode, Value) {
    call(
        &server.state,
        request(
            "GET",
            messages_uri(group, after_seq, limit),
            Some(token),
            None,
        ),
    )
    .await
}

/// Fetches the group log through `after_seq` pagination until it is exhausted,
/// asserting every page respects the fixed server page cap and advances
/// `after_seq`. A caller-supplied `limit` is only a hint the server ignores.
async fn collect_group_pages(
    server: &TestServer,
    group: &TestGroup,
    token: &str,
    limit: u32,
) -> Vec<Value> {
    let mut messages = Vec::new();
    let mut after_seq = 0_u64;
    loop {
        let (status, response) =
            fetch_messages(server, group, token, Some(after_seq), Some(limit)).await;
        assert_eq!(status, StatusCode::OK, "page fetch failed: {response}");
        let page = response["messages"].as_array().expect("messages array");
        assert!(
            page.len() <= GROUP_MESSAGE_FETCH_PAGE as usize,
            "page of {} messages exceeds the fixed page size",
            page.len()
        );
        if page.is_empty() {
            break;
        }
        for message in page {
            let seq = message["seq"].as_u64().expect("seq");
            assert!(seq > after_seq, "page did not advance after_seq");
            after_seq = seq;
            messages.push(message.clone());
        }
    }
    messages
}

async fn upload_key_packages(
    server: &TestServer,
    token: &str,
    packages: &[Vec<u8>],
) -> (StatusCode, Value) {
    let encoded: Vec<String> = packages.iter().map(|package| encode_b64(package)).collect();
    let body = json!({ "packages": encoded });
    call(
        &server.state,
        request("PUT", "/v1/mls/keypackages", Some(token), Some(&body)),
    )
    .await
}

async fn fetch_key_package(
    server: &TestServer,
    token: &str,
    target: SynaId,
) -> (StatusCode, Value) {
    call(
        &server.state,
        request(
            "GET",
            format!("/v1/mls/keypackages/{}", target.to_hex()),
            Some(token),
            None,
        ),
    )
    .await
}

fn sha256_hex(bytes: &[u8]) -> String {
    encode_hex(&crypto::sha256(bytes))
}

#[tokio::test]
async fn owner_can_purge_group_log_and_members_cannot() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Purge Test", &[member]).await;

    let (status, response) = send_message(&server, &group, member.token(), b"member", 0).await;
    assert_eq!(status, StatusCode::OK, "{response}");
    let (status, response) = send_message(&server, &group, owner.token(), b"owner", 0).await;
    assert_eq!(status, StatusCode::OK, "{response}");

    let uri = format!("/v1/groups/{}/messages", group.group_id.to_hex());
    let (status, response) = call(
        &server.state,
        request("DELETE", &uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{response}");

    let (status, response) = call(
        &server.state,
        request(
            "DELETE",
            format!("{uri}?up_to_seq=1"),
            Some(owner.token()),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{response}");
    assert_eq!(response["purged"], 1);
    let (status, response) = call(
        &server.state,
        request("GET", &uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{response}");
    let remaining = response["messages"].as_array().expect("messages");
    assert_eq!(remaining.len(), 1);
    assert_eq!(remaining[0]["seq"], 2);

    let (status, response) = call(
        &server.state,
        request("DELETE", &uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{response}");
    assert_eq!(response["purged"], 1);
    let (status, response) = call(
        &server.state,
        request("GET", &uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{response}");
    assert!(
        response["messages"]
            .as_array()
            .expect("messages")
            .is_empty()
    );

    // Repeating the purge after recovery is a no-op.
    let (status, response) = call(
        &server.state,
        request("DELETE", &uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{response}");
    assert_eq!(response["purged"], 0);
}

#[tokio::test]
async fn member_can_send_and_fetch_group_messages() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "MLS Team", &[member]).await;

    let first_ciphertext = b"opaque MLS ciphertext number one".to_vec();
    let second_ciphertext: Vec<u8> = (0..=255_u8).cycle().take(300).collect();

    let (status, response) =
        send_message(&server, &group, member.token(), &first_ciphertext, 0).await;
    assert_eq!(status, StatusCode::OK, "member send failed: {response}");
    assert_eq!(response["seq"], 1);

    let (status, response) =
        send_message(&server, &group, owner.token(), &second_ciphertext, 1).await;
    assert_eq!(status, StatusCode::OK, "owner send failed: {response}");
    assert_eq!(response["seq"], 2);

    let (status, response) = fetch_messages(&server, &group, owner.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 2);
    assert_eq!(messages[0]["seq"], 1);
    assert_eq!(messages[0]["sender_id"], member.id().to_hex());
    assert_eq!(messages[0]["epoch"], 0);
    assert_eq!(
        messages[0]["ciphertext"],
        encode_b64(&first_ciphertext),
        "ciphertext must round-trip exactly"
    );
    assert!(messages[0]["created_at"].as_u64().expect("created_at") > 0);
    assert_eq!(messages[1]["seq"], 2);
    assert_eq!(messages[1]["sender_id"], owner.id().to_hex());
    assert_eq!(messages[1]["epoch"], 1);
    assert_eq!(messages[1]["ciphertext"], encode_b64(&second_ciphertext));

    let (status, response) = fetch_messages(&server, &group, member.token(), Some(1), None).await;
    assert_eq!(status, StatusCode::OK, "after_seq fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 1);
    assert_eq!(messages[0]["seq"], 2);

    let (status, response) = fetch_messages(&server, &group, owner.token(), Some(2), None).await;
    assert_eq!(status, StatusCode::OK, "tail fetch failed: {response}");
    assert_eq!(
        response["messages"]
            .as_array()
            .expect("messages array")
            .len(),
        0
    );

    let (status, response) = fetch_messages(&server, &group, owner.token(), None, Some(1)).await;
    assert_eq!(status, StatusCode::OK, "limit fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    // The page size is fixed, so a `limit=1` request still returns both rows.
    assert_eq!(messages.len(), 2);
    assert_eq!(messages[0]["seq"], 1);
}

#[tokio::test]
async fn welcome_is_visible_only_to_recipient() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member", "Outsider"]).await;
    let (owner, member, outsider) = (&parties[0], &parties[1], &parties[2]);
    let group = create_group(&server, owner, "Welcome Visibility", &[member]).await;

    let application = b"application for every member".to_vec();
    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        &application,
        0,
        SendOptions::default(),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "application send failed: {response}"
    );
    assert_eq!(response["seq"], 1);
    assert_eq!(response["duplicate"], false);

    let welcome = b"welcome for member".to_vec();
    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        &welcome,
        0,
        SendOptions {
            kind: "welcome",
            recipient_id: Some(member.id()),
            ..SendOptions::default()
        },
    )
    .await;
    assert_eq!(status, StatusCode::OK, "welcome send failed: {response}");
    assert_eq!(response["seq"], 2);

    let (status, response) = fetch_messages(&server, &group, member.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "recipient fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 2);
    assert_eq!(messages[0]["seq"], 1);
    assert_eq!(messages[0]["kind"], "application");
    assert_eq!(messages[0]["recipient_id"], Value::Null);
    assert_eq!(messages[1]["seq"], 2);
    assert_eq!(messages[1]["kind"], "welcome");
    assert_eq!(messages[1]["recipient_id"], member.id().to_hex());
    assert_eq!(messages[1]["ciphertext"], encode_b64(&welcome));

    let (status, response) = fetch_messages(&server, &group, owner.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "member fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 1);
    assert_eq!(messages[0]["seq"], 1);
    assert_eq!(messages[0]["kind"], "application");

    let (status, response) = fetch_messages(&server, &group, outsider.token(), None, None).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "non-recipient fetch must fail: {response}"
    );
    assert_eq!(response["code"], "forbidden");
}

#[tokio::test]
async fn non_member_can_fetch_own_welcome_but_not_application() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member", "Joiner"]).await;
    let (owner, member, joiner) = (&parties[0], &parties[1], &parties[2]);
    let group = create_group(&server, owner, "Pre-mirror Welcome", &[member]).await;

    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        b"application one",
        0,
        SendOptions::default(),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "application send failed: {response}"
    );
    assert_eq!(response["seq"], 1);

    let welcome = b"welcome before membership mirror";
    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        welcome,
        0,
        SendOptions {
            kind: "welcome",
            recipient_id: Some(joiner.id()),
            ..SendOptions::default()
        },
    )
    .await;
    assert_eq!(status, StatusCode::OK, "welcome send failed: {response}");
    assert_eq!(response["seq"], 2);

    let (status, response) = send_message_with(
        &server,
        &group,
        member.token(),
        b"application two",
        1,
        SendOptions::default(),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "application send failed: {response}"
    );
    assert_eq!(response["seq"], 3);

    let (status, response) = fetch_messages(&server, &group, joiner.token(), None, None).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "Welcome recipient fetch failed: {response}"
    );
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 1);
    assert_eq!(messages[0]["seq"], 2);
    assert_eq!(messages[0]["kind"], "welcome");
    assert_eq!(messages[0]["recipient_id"], joiner.id().to_hex());
    assert_eq!(messages[0]["ciphertext"], encode_b64(welcome));

    let (status, response) = fetch_messages(&server, &group, joiner.token(), Some(1), None).await;
    assert_eq!(status, StatusCode::OK, "after_seq fetch failed: {response}");
    assert_eq!(
        response["messages"]
            .as_array()
            .expect("messages array")
            .len(),
        1
    );

    let (status, response) = fetch_messages(&server, &group, joiner.token(), Some(2), None).await;
    assert_eq!(status, StatusCode::OK, "tail fetch failed: {response}");
    assert_eq!(
        response["messages"]
            .as_array()
            .expect("messages array")
            .len(),
        0
    );

    let (status, response) = fetch_messages(&server, &group, member.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "member fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 2);
    assert_eq!(messages[0]["seq"], 1);
    assert_eq!(messages[0]["kind"], "application");
    assert_eq!(messages[1]["seq"], 3);
    assert_eq!(messages[1]["kind"], "application");
}

#[tokio::test]
async fn message_id_is_idempotent() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Idempotent Sends", &[member]).await;
    let message_id = "0123456789abcdef";
    let ciphertext = b"commit sent once";

    let (status, first) = send_message_with(
        &server,
        &group,
        owner.token(),
        ciphertext,
        0,
        SendOptions {
            message_id: Some(message_id),
            ..SendOptions::kind("commit")
        },
    )
    .await;
    assert_eq!(status, StatusCode::OK, "first send failed: {first}");
    assert_eq!(first["seq"], 1);
    assert_eq!(first["duplicate"], false);

    let (status, second) = send_message_with(
        &server,
        &group,
        owner.token(),
        ciphertext,
        0,
        SendOptions {
            message_id: Some(message_id),
            ..SendOptions::kind("commit")
        },
    )
    .await;
    assert_eq!(status, StatusCode::OK, "retry failed: {second}");
    assert_eq!(
        second["seq"], first["seq"],
        "retry must keep the original seq"
    );
    assert_eq!(second["duplicate"], true);

    let (status, response) = fetch_messages(&server, &group, member.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "fetch failed: {response}");
    assert_eq!(
        response["messages"]
            .as_array()
            .expect("messages array")
            .len(),
        1,
        "an idempotent retry must not append another row"
    );

    let db = server.open_db();
    let rows: i64 = db
        .query_row("SELECT COUNT(*) FROM group_messages", [], |row| row.get(0))
        .expect("count group messages");
    assert_eq!(rows, 1);
}

#[tokio::test]
async fn message_id_conflict_rejected() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Message ID Conflict", &[member]).await;
    let message_id = "deadbeef";
    let original = b"original commit";

    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        original,
        0,
        SendOptions {
            message_id: Some(message_id),
            ..SendOptions::kind("commit")
        },
    )
    .await;
    assert_eq!(status, StatusCode::OK, "first send failed: {response}");
    assert_eq!(response["seq"], 1);

    let conflicts = [
        (
            b"different ciphertext".as_slice(),
            0_u64,
            SendOptions {
                message_id: Some(message_id),
                ..SendOptions::kind("commit")
            },
        ),
        (
            original.as_slice(),
            0_u64,
            SendOptions {
                message_id: Some(message_id),
                ..SendOptions::kind("proposal")
            },
        ),
        (
            original.as_slice(),
            1_u64,
            SendOptions {
                message_id: Some(message_id),
                ..SendOptions::kind("commit")
            },
        ),
        (
            original.as_slice(),
            0_u64,
            SendOptions {
                message_id: Some(message_id),
                recipient_id: Some(member.id()),
                ..SendOptions::kind("commit")
            },
        ),
    ];
    for (ciphertext, epoch, options) in conflicts {
        let (status, response) =
            send_message_with(&server, &group, owner.token(), ciphertext, epoch, options).await;
        assert_eq!(
            status,
            StatusCode::CONFLICT,
            "conflicting retry must fail: {response}"
        );
        assert_eq!(response["code"], "message_id_conflict");
    }

    let (status, response) = fetch_messages(&server, &group, member.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 1);
    assert_eq!(messages[0]["seq"], 1);
    assert_eq!(messages[0]["ciphertext"], encode_b64(original));

    let db = server.open_db();
    let rows: i64 = db
        .query_row("SELECT COUNT(*) FROM group_messages", [], |row| row.get(0))
        .expect("count group messages");
    assert_eq!(rows, 1, "conflicts must not append rows");
}

#[tokio::test]
async fn handshake_kinds_round_trip() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Handshake Kinds", &[member]).await;

    let application = b"application".to_vec();
    let commit = b"commit".to_vec();
    let proposal = b"proposal".to_vec();
    let welcome = b"welcome".to_vec();
    let sends = [
        (
            application.as_slice(),
            0_u64,
            SendOptions::kind("application"),
        ),
        (commit.as_slice(), 1_u64, SendOptions::kind("commit")),
        (proposal.as_slice(), 1_u64, SendOptions::kind("proposal")),
        (
            welcome.as_slice(),
            1_u64,
            SendOptions {
                kind: "welcome",
                recipient_id: Some(member.id()),
                ..SendOptions::default()
            },
        ),
    ];
    for (index, (ciphertext, epoch, options)) in sends.into_iter().enumerate() {
        let expected_seq = index as u64 + 1;
        let (status, response) =
            send_message_with(&server, &group, owner.token(), ciphertext, epoch, options).await;
        assert_eq!(status, StatusCode::OK, "send failed: {response}");
        assert_eq!(response["seq"], expected_seq);
        assert_eq!(response["duplicate"], false);
    }

    let (status, response) = fetch_messages(&server, &group, member.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 4);
    let kinds: Vec<&str> = messages
        .iter()
        .map(|message| message["kind"].as_str().expect("kind"))
        .collect();
    assert_eq!(kinds, ["application", "commit", "proposal", "welcome"]);
    let epochs: Vec<u64> = messages
        .iter()
        .map(|message| message["epoch"].as_u64().expect("epoch"))
        .collect();
    assert_eq!(epochs, [0, 1, 1, 1]);
    assert_eq!(messages[0]["recipient_id"], Value::Null);
    assert_eq!(messages[1]["recipient_id"], Value::Null);
    assert_eq!(messages[2]["recipient_id"], Value::Null);
    assert_eq!(messages[3]["recipient_id"], member.id().to_hex());
    assert_eq!(messages[0]["ciphertext"], encode_b64(&application));
    assert_eq!(messages[1]["ciphertext"], encode_b64(&commit));
    assert_eq!(messages[2]["ciphertext"], encode_b64(&proposal));
    assert_eq!(messages[3]["ciphertext"], encode_b64(&welcome));

    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        b"welcome without recipient",
        1,
        SendOptions::kind("welcome"),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "welcome without recipient must fail: {response}"
    );
    assert_eq!(response["code"], "invalid_recipient_id");

    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        b"unknown kind",
        1,
        SendOptions::kind("handshake"),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "unknown kind must fail: {response}"
    );
    assert_eq!(response["code"], "invalid_message_kind");

    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        b"bad client message ID",
        1,
        SendOptions {
            message_id: Some("NOT-HEX"),
            ..SendOptions::default()
        },
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "invalid message ID must fail: {response}"
    );
    assert_eq!(response["code"], "invalid_message_id");
}

#[tokio::test]
async fn non_member_cannot_send_or_fetch() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member", "Outsider"]).await;
    let (owner, member, outsider) = (&parties[0], &parties[1], &parties[2]);
    let group = create_group(&server, owner, "Private MLS", &[member]).await;

    let (status, response) =
        send_message(&server, &group, outsider.token(), b"not allowed", 0).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "non-member send must fail: {response}"
    );
    assert_eq!(response["code"], "forbidden");

    let (status, response) = fetch_messages(&server, &group, outsider.token(), None, None).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "non-member fetch must fail: {response}"
    );
    assert_eq!(response["code"], "forbidden");

    let (status, response) = send_message(&server, &group, member.token(), b"allowed", 0).await;
    assert_eq!(status, StatusCode::OK, "member send failed: {response}");
    let (status, response) = fetch_messages(&server, &group, member.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "member fetch failed: {response}");
    assert_eq!(
        response["messages"]
            .as_array()
            .expect("messages array")
            .len(),
        1
    );

    let unknown_group = TestGroup {
        group_id: GroupId::generate().expect("group ID"),
    };
    let (status, response) =
        send_message(&server, &unknown_group, owner.token(), b"nowhere", 0).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "unknown group send must fail: {response}"
    );
}

#[tokio::test]
async fn message_size_limit() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);
    let group = create_group(&server, owner, "Size Limit", &[member]).await;

    let (status, response) = send_message(&server, &group, member.token(), b"", 0).await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "empty ciphertext must fail: {response}"
    );
    assert_eq!(response["code"], "invalid_mls_message");

    let uri = format!("/v1/groups/{}/messages", group.group_id.to_hex());
    let (status, response) = call(
        &server.state,
        request("POST", &uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "empty body must fail: {response}"
    );
    assert_eq!(response["code"], "invalid_mls_message");

    let oversized = vec![0x5a; 1024 * 1024 + 1];
    let (status, response) = send_message(&server, &group, member.token(), &oversized, 0).await;
    assert_eq!(
        status,
        StatusCode::PAYLOAD_TOO_LARGE,
        "oversized message must fail: {response}"
    );
    assert_eq!(response["code"], "message_too_large");

    let maximum = vec![0x5a; 1024 * 1024];
    let (status, response) = send_message(&server, &group, member.token(), &maximum, 0).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "1 MiB message must pass: {response}"
    );
    assert_eq!(response["seq"], 1);

    let (status, response) = fetch_messages(&server, &group, owner.token(), None, None).await;
    assert_eq!(status, StatusCode::OK, "fetch failed: {response}");
    let messages = response["messages"].as_array().expect("messages array");
    assert_eq!(messages.len(), 1);
    assert_eq!(
        decode_b64(messages[0]["ciphertext"].as_str().unwrap()).len(),
        1024 * 1024
    );
}

#[tokio::test]
async fn key_package_upload_and_one_time_fetch() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);

    let package = b"opaque MLS KeyPackage bytes".to_vec();
    let (status, response) =
        upload_key_packages(&server, member.token(), std::slice::from_ref(&package)).await;
    assert_eq!(status, StatusCode::OK, "upload failed: {response}");
    assert_eq!(response["stored"], 1);

    let (status, response) = fetch_key_package(&server, owner.token(), member.id()).await;
    assert_eq!(status, StatusCode::OK, "fetch failed: {response}");
    assert_eq!(response["package_id"], sha256_hex(&package));
    assert_eq!(response["package"], encode_b64(&package));

    let (status, response) = fetch_key_package(&server, owner.token(), member.id()).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "a KeyPackage must be one-time: {response}"
    );
    assert_eq!(response["code"], "key_package_unavailable");

    let (status, response) = fetch_key_package(&server, member.token(), member.id()).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "used package must not be served: {response}"
    );

    let (status, response) =
        upload_key_packages(&server, member.token(), std::slice::from_ref(&package)).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "duplicate upload failed: {response}"
    );
    assert_eq!(
        response["stored"], 0,
        "duplicates must be ignored without resetting used_at"
    );
    let (status, _) = fetch_key_package(&server, owner.token(), member.id()).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "a duplicate upload must not resurrect a used package"
    );
}

#[tokio::test]
async fn expired_key_package_not_served() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);

    let package = b"soon expired KeyPackage".to_vec();
    let (status, response) =
        upload_key_packages(&server, member.token(), std::slice::from_ref(&package)).await;
    assert_eq!(status, StatusCode::OK, "upload failed: {response}");

    {
        let db = server.open_db();
        let changed = db
            .execute("UPDATE mls_key_packages SET expires_at = 0", [])
            .expect("expire key packages");
        assert_eq!(changed, 1);
    }

    let (status, response) = fetch_key_package(&server, owner.token(), member.id()).await;
    assert_eq!(
        status,
        StatusCode::NOT_FOUND,
        "expired KeyPackage must not be served: {response}"
    );
    assert_eq!(response["code"], "key_package_unavailable");

    let db = server.open_db();
    let remaining: i64 = db
        .query_row("SELECT COUNT(*) FROM mls_key_packages", [], |row| {
            row.get(0)
        })
        .expect("count key packages");
    assert_eq!(remaining, 0, "fetch must sweep expired KeyPackage rows");
}

#[tokio::test]
async fn group_creation_quota_is_enforced_before_the_mirror_is_written() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner"]).await;
    let owner = &parties[0];
    let created_at = now_ms();
    {
        let db = server.open_db();
        for index in 0..100_u32 {
            let group_id = format!("{index:032x}");
            db.execute(
                "INSERT INTO groups
                    (group_id, name, epoch, revision, membership_hash, state,
                     updated_at, next_group_seq)
                 VALUES (?1, 'Prefilled', 0, 0, ?2, ?3, ?4, 1)",
                params![
                    group_id,
                    [0_u8; 32].as_slice(),
                    b"state".as_slice(),
                    i64::try_from(created_at).unwrap()
                ],
            )
            .expect("insert prefilled group");
            db.execute(
                "INSERT INTO group_members (group_id, syna_id, role) VALUES (?1, ?2, 1)",
                params![group_id, owner.id().to_hex()],
            )
            .expect("insert prefilled owner row");
        }
    }

    let group_id = GroupId::generate().expect("group ID");
    let membership = GroupMembership::new(
        group_id,
        "Over Quota",
        0,
        vec![GroupMember::new(owner.id(), GroupRole::Owner, created_at)],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create =
        GroupEvent::create(group_id, "Over Quota", owner.id(), created_at).expect("create event");
    create.sign(&owner.identity).expect("signed create event");
    let body = group_state_body(&signed, Some(&create));
    let (status, response) = call(
        &server.state,
        request("POST", "/v1/groups", Some(owner.token()), Some(&body)),
    )
    .await;

    assert_eq!(status, StatusCode::CONFLICT, "quota response: {response}");
    assert_eq!(response["code"], "group_quota");
    let db = server.open_db();
    let mirror_rows: i64 = db
        .query_row(
            "SELECT COUNT(*) FROM groups WHERE group_id = ?1",
            params![group_id.to_hex()],
            |row| row.get(0),
        )
        .expect("count rejected group");
    assert_eq!(mirror_rows, 0, "quota rejection must not create a mirror");
}

#[tokio::test]
async fn key_package_upload_limits() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner"]).await;
    let owner = &parties[0];

    let (status, response) = upload_key_packages(&server, owner.token(), &[]).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "empty upload: {response}");
    assert_eq!(response["code"], "invalid_key_package");

    let too_many: Vec<Vec<u8>> = (0..=100).map(|index| vec![index as u8]).collect();
    let (status, response) = upload_key_packages(&server, owner.token(), &too_many).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "too many: {response}");
    assert_eq!(response["code"], "invalid_key_package");

    let (status, response) = upload_key_packages(&server, owner.token(), &[Vec::new()]).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "empty package: {response}");
    assert_eq!(response["code"], "invalid_key_package");

    let oversized = vec![0x42; 64 * 1024 + 1];
    let (status, response) = upload_key_packages(&server, owner.token(), &[oversized]).await;
    assert_eq!(
        status,
        StatusCode::BAD_REQUEST,
        "oversized package: {response}"
    );
    assert_eq!(response["code"], "invalid_key_package");

    let aggregate = vec![vec![0x11; 64 * 1024]; 20];
    let (status, response) = upload_key_packages(&server, owner.token(), &aggregate).await;
    assert_eq!(
        status,
        StatusCode::PAYLOAD_TOO_LARGE,
        "aggregate limit: {response}"
    );
    assert_eq!(response["code"], "key_package_upload_too_large");

    let batch: Vec<Vec<u8>> = (0..100)
        .map(|index| format!("key-package-{index}").into_bytes())
        .collect();
    let (status, response) = upload_key_packages(&server, owner.token(), &batch).await;
    assert_eq!(status, StatusCode::OK, "100 packages must pass: {response}");
    assert_eq!(response["stored"], 100);

    let (status, response) = upload_key_packages(&server, owner.token(), &batch).await;
    assert_eq!(status, StatusCode::OK, "duplicate batch: {response}");
    assert_eq!(response["stored"], 0);
}

#[tokio::test]
async fn concurrent_key_package_fetch_returns_one() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let (owner, member) = (&parties[0], &parties[1]);

    let package = b"single-use concurrent KeyPackage".to_vec();
    let (status, response) =
        upload_key_packages(&server, member.token(), std::slice::from_ref(&package)).await;
    assert_eq!(status, StatusCode::OK, "upload failed: {response}");

    let first = fetch_key_package(&server, owner.token(), member.id());
    let second = fetch_key_package(&server, owner.token(), member.id());
    let (first, second) = tokio::join!(first, second);

    let successes = [&first, &second]
        .iter()
        .filter(|(status, _)| *status == StatusCode::OK)
        .count();
    let unavailable = [&first, &second]
        .iter()
        .filter(|(status, _)| *status == StatusCode::NOT_FOUND)
        .count();
    assert_eq!(successes, 1, "exactly one concurrent fetch must succeed");
    assert_eq!(unavailable, 1, "the other fetch must observe no package");

    let (status, response) = [first, second]
        .into_iter()
        .find(|(status, _)| *status == StatusCode::OK)
        .expect("one successful fetch");
    assert_eq!(status, StatusCode::OK);
    assert_eq!(response["package"], encode_b64(&package));
}

// This tests the relay's untrusted `kind` label policy only. An MLS Commit is
// an encrypted private message, so the relay cannot inspect its inner type; the
// client-side owner check is covered by
// `core/tests/mls.rs::authorized_processing_rejects_member_commit`.
#[tokio::test]
async fn member_cannot_submit_mls_commit_or_welcome() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let owner = &parties[0];
    let member = &parties[1];
    let group = create_group(&server, owner, "Commit policy", &[member]).await;

    let commit = send_message_with(
        &server,
        &group,
        member.token(),
        b"member commit",
        0,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(commit.0, StatusCode::FORBIDDEN, "{}", commit.1);

    let welcome = send_message_with(
        &server,
        &group,
        member.token(),
        b"member welcome",
        0,
        SendOptions {
            kind: "welcome",
            recipient_id: Some(owner.id()),
            message_id: None,
        },
    )
    .await;
    assert_eq!(welcome.0, StatusCode::FORBIDDEN, "{}", welcome.1);

    let owner_commit = send_message_with(
        &server,
        &group,
        owner.token(),
        b"owner commit",
        0,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(owner_commit.0, StatusCode::OK, "{}", owner_commit.1);
}

#[tokio::test]
async fn admin_can_submit_mls_commit_or_welcome() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Promoted Admin"]).await;
    let owner = &parties[0];
    let admin = &parties[1];
    let group = create_group(&server, owner, "Admin commit policy", &[admin]).await;

    let member_before = send_message_with(
        &server,
        &group,
        admin.token(),
        b"member commit before promotion",
        0,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(
        member_before.0,
        StatusCode::FORBIDDEN,
        "{}",
        member_before.1
    );

    promote_to_admin(&server, &group, owner, admin).await;

    let admin_commit = send_message_with(
        &server,
        &group,
        admin.token(),
        b"admin commit",
        1,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(admin_commit.0, StatusCode::OK, "{}", admin_commit.1);

    let admin_welcome = send_message_with(
        &server,
        &group,
        admin.token(),
        b"admin welcome",
        1,
        SendOptions {
            kind: "welcome",
            recipient_id: Some(owner.id()),
            message_id: None,
        },
    )
    .await;
    assert_eq!(admin_welcome.0, StatusCode::OK, "{}", admin_welcome.1);

    let owner_commit = send_message_with(
        &server,
        &group,
        owner.token(),
        b"owner commit",
        2,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(owner_commit.0, StatusCode::OK, "{}", owner_commit.1);
}

#[tokio::test]
async fn fifty_member_group_log_pagination_and_owner_commits() {
    const MEMBER_COUNT: usize = 49;
    const AUTHENTICATED_PARTIES: usize = 8;
    const MESSAGE_COUNT: usize = 220;
    const PAGE_LIMIT: u32 = 23;

    let started = Instant::now();
    let server = TestServer::new();
    let names: Vec<String> = (0..AUTHENTICATED_PARTIES)
        .map(|index| format!("Load Party {index}"))
        .collect();
    let name_refs: Vec<&str> = names.iter().map(String::as_str).collect();
    let parties = onboard(&server, &name_refs).await;
    let owner = &parties[0];
    let senders = &parties[1..];

    let mirror_only: Vec<Party> = (senders.len()..MEMBER_COUNT)
        .map(|index| Party::new(&format!("Mirror Member {index}"), server.state.server_id()))
        .collect();
    // These parties never authenticate, but the relay still needs an identity
    // row before a new group mirror may name them. Insert the registration rows
    // directly so this pagination/load test does not spend 41 Argon2 admissions.
    {
        let db = server.open_db();
        for member in &mirror_only {
            db.execute(
                "INSERT INTO identities (syna_id, bundle, role, created_at)
                 VALUES (?1, ?2, 'member', ?3)",
                params![member.id().to_hex(), b"mirror-only bundle", now_ms() as i64],
            )
            .expect("register mirror-only member");
        }
    }
    let mut all_members: Vec<&Party> = senders.iter().collect();
    all_members.extend(mirror_only.iter());
    assert_eq!(all_members.len(), MEMBER_COUNT);

    let group = create_group(&server, owner, "Fifty Member Load", &all_members).await;
    {
        let db = server.open_db();
        let members: i64 = db
            .query_row(
                "SELECT COUNT(*) FROM group_members WHERE group_id = ?1",
                [group.group_id.to_hex()],
                |row| row.get(0),
            )
            .expect("count group members");
        assert_eq!(members, 50, "owner plus 49 mirrored members");
    }

    let authors: Vec<&Party> = parties.iter().collect();
    let mut expected = Vec::with_capacity(MESSAGE_COUNT);
    let mut sends_per_author = vec![0_usize; authors.len()];
    for index in 0..MESSAGE_COUNT {
        let author_index = index % authors.len();
        let sender = authors[author_index];
        let ciphertext = format!("fifty-member load message {index:04}").into_bytes();
        let epoch = u64::try_from(index / 25).expect("small epoch");
        let (status, response) =
            send_message(&server, &group, sender.token(), &ciphertext, epoch).await;
        assert_eq!(status, StatusCode::OK, "send {index} failed: {response}");
        assert_eq!(response["seq"], index as u64 + 1);
        assert_eq!(response["duplicate"], false);
        sends_per_author[author_index] += 1;
        expected.push((sender.id(), ciphertext));
    }
    assert!(
        sends_per_author.iter().all(|count| *count > 0),
        "every authenticated party must send at least one message"
    );

    // after_seq pagination returns every row exactly once, in order.
    let messages = collect_group_pages(&server, &group, owner.token(), PAGE_LIMIT).await;
    assert_eq!(messages.len(), MESSAGE_COUNT);
    for (index, message) in messages.iter().enumerate() {
        let (sender, ciphertext) = &expected[index];
        assert_eq!(message["seq"].as_u64(), Some(index as u64 + 1));
        assert_eq!(message["sender_id"], sender.to_hex());
        assert_eq!(message["ciphertext"], encode_b64(ciphertext));
        assert_eq!(message["kind"], "application");
    }

    // The route uses a fixed page size; a caller-supplied limit (including
    // zero or a huge value) cannot change it.
    let (status, response) =
        fetch_messages(&server, &group, owner.token(), None, Some(1_000)).await;
    assert_eq!(status, StatusCode::OK, "max limit fetch failed: {response}");
    assert_eq!(
        response["messages"]
            .as_array()
            .expect("messages array")
            .len(),
        GROUP_MESSAGE_FETCH_PAGE as usize,
        "limit above the fixed page must not enlarge it"
    );
    let (status, response) = fetch_messages(&server, &group, owner.token(), None, Some(0)).await;
    assert_eq!(
        status,
        StatusCode::OK,
        "zero limit fetch failed: {response}"
    );
    assert_eq!(
        response["messages"]
            .as_array()
            .expect("messages array")
            .len(),
        GROUP_MESSAGE_FETCH_PAGE as usize,
        "limit zero is ignored, not clamped"
    );
    let (status, response) =
        fetch_messages(&server, &group, owner.token(), Some(200), Some(50)).await;
    assert_eq!(status, StatusCode::OK, "tail page failed: {response}");
    let tail = response["messages"].as_array().expect("messages array");
    assert_eq!(tail.len(), MESSAGE_COUNT - 200);
    assert_eq!(tail[0]["seq"], 201);
    assert_eq!(tail[tail.len() - 1]["seq"], MESSAGE_COUNT as u64);

    // Membership commits and Welcomes stay owner-only at 50 members.
    let member = &senders[0];
    let epoch = MESSAGE_COUNT as u64 / 25;
    let (status, response) = send_message_with(
        &server,
        &group,
        member.token(),
        b"member commit at fifty members",
        epoch,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "member commit must fail: {response}"
    );
    assert_eq!(response["code"], "forbidden");

    let (status, response) = send_message_with(
        &server,
        &group,
        member.token(),
        b"member welcome at fifty members",
        epoch,
        SendOptions {
            kind: "welcome",
            recipient_id: Some(mirror_only[0].id()),
            message_id: None,
        },
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "member welcome must fail: {response}"
    );
    assert_eq!(response["code"], "forbidden");

    let commit_seq = MESSAGE_COUNT as u64 + 1;
    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        b"owner commit at fifty members",
        epoch,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "owner commit failed: {response}");
    assert_eq!(response["seq"], commit_seq);

    let (status, response) = send_message_with(
        &server,
        &group,
        owner.token(),
        b"owner welcome at fifty members",
        epoch,
        SendOptions {
            kind: "welcome",
            recipient_id: Some(mirror_only[0].id()),
            message_id: None,
        },
    )
    .await;
    assert_eq!(status, StatusCode::OK, "owner welcome failed: {response}");
    assert_eq!(response["seq"], commit_seq + 1);

    let (status, response) = fetch_messages(
        &server,
        &group,
        member.token(),
        Some(MESSAGE_COUNT as u64),
        Some(10),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "post-commit fetch failed: {response}"
    );
    let after = response["messages"].as_array().expect("messages array");
    assert_eq!(
        after.len(),
        1,
        "member sees the commit but not another member's Welcome"
    );
    assert_eq!(after[0]["seq"], commit_seq);
    assert_eq!(after[0]["kind"], "commit");

    {
        let db = server.open_db();
        let rows: i64 = db
            .query_row("SELECT COUNT(*) FROM group_messages", [], |row| row.get(0))
            .expect("count group messages");
        assert_eq!(rows, (MESSAGE_COUNT + 2) as i64);
    }
    eprintln!(
        "fifty-member server log: {MESSAGE_COUNT} messages + commit/welcome in {:?}",
        started.elapsed()
    );
}

#[tokio::test]
async fn key_package_live_quota_is_bounded() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Member"]).await;
    let member = &parties[1];
    let mut counter = 0_u32;
    for _ in 0..10 {
        let packages: Vec<Vec<u8>> = (0..100)
            .map(|_| {
                let mut package = vec![0_u8; 128];
                package[0..4].copy_from_slice(&counter.to_be_bytes());
                counter += 1;
                package
            })
            .collect();
        let (status, response) = upload_key_packages(&server, member.token(), &packages).await;
        assert_eq!(status, StatusCode::OK, "batch upload failed: {response}");
    }
    let overflow: Vec<Vec<u8>> = (0..2)
        .map(|_| {
            let mut package = vec![0_u8; 128];
            package[0..4].copy_from_slice(&counter.to_be_bytes());
            counter += 1;
            package
        })
        .collect();
    let (status, response) = upload_key_packages(&server, member.token(), &overflow).await;
    assert_eq!(status, StatusCode::CONFLICT, "quota: {response}");
    assert_eq!(response["code"], "key_package_quota");
}

#[tokio::test]
async fn ownership_transfer_grants_admin_mls_commit_authority() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Transfer Owner", "Transfer Member"]).await;
    let owner = &parties[0];
    let member = &parties[1];
    let group = create_group(&server, owner, "MLS transfer", &[member]).await;

    let member_commit = send_message_with(
        &server,
        &group,
        member.token(),
        b"member commit before transfer",
        0,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(
        member_commit.0,
        StatusCode::FORBIDDEN,
        "{}",
        member_commit.1
    );

    let uri = format!("/v1/groups/{}", group.group_id.to_hex());
    let (status, response) = call(
        &server.state,
        request("GET", &uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group fetch failed: {response}");
    let previous =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored state");
    let transfer = transfer_group_owner(
        &owner.identity,
        &previous.to_bytes().expect("state bytes"),
        member.id(),
        now_ms(),
    )
    .expect("owner transfer");
    let (status, response) = call(
        &server.state,
        request(
            "POST",
            format!("/v1/groups/{}/ownership/accept", group.group_id.to_hex()),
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
        &server.state,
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

    // Mirror roles moved atomically with the signed state.
    let (status, response) = call(
        &server.state,
        request("GET", &uri, Some(member.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "new owner fetch failed: {response}");
    let successor =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored successor");
    assert_eq!(
        successor.membership.owner().map(|member| member.syna_id),
        Some(member.id())
    );
    assert_eq!(
        successor.membership.role_of(owner.id()),
        Some(GroupRole::Admin)
    );

    // The previous owner is now an admin, so it may still submit commits and
    // welcomes; the new owner can as well.
    let old_owner_commit = send_message_with(
        &server,
        &group,
        owner.token(),
        b"old owner admin commit",
        1,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(old_owner_commit.0, StatusCode::OK, "{}", old_owner_commit.1);
    let old_owner_welcome = send_message_with(
        &server,
        &group,
        owner.token(),
        b"old owner admin welcome",
        1,
        SendOptions {
            kind: "welcome",
            recipient_id: Some(member.id()),
            message_id: None,
        },
    )
    .await;
    assert_eq!(
        old_owner_welcome.0,
        StatusCode::OK,
        "{}",
        old_owner_welcome.1
    );

    let new_owner_commit = send_message_with(
        &server,
        &group,
        member.token(),
        b"new owner commit",
        1,
        SendOptions::kind("commit"),
    )
    .await;
    assert_eq!(new_owner_commit.0, StatusCode::OK, "{}", new_owner_commit.1);
    let new_owner_welcome = send_message_with(
        &server,
        &group,
        member.token(),
        b"new owner welcome",
        1,
        SendOptions {
            kind: "welcome",
            recipient_id: Some(owner.id()),
            message_id: None,
        },
    )
    .await;
    assert_eq!(
        new_owner_welcome.0,
        StatusCode::OK,
        "{}",
        new_owner_welcome.1
    );
}

/// Applies the owner-signed membership remove transition that the relay mirror
/// uses to authorize later requests.
async fn remove_member(server: &TestServer, group: &TestGroup, owner: &Party, target: &Party) {
    let uri = format!("/v1/groups/{}", group.group_id.to_hex());
    let (status, response) = call(
        &server.state,
        request("GET", &uri, Some(owner.token()), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group fetch failed: {response}");
    let previous =
        SignedGroupState::from_bytes(&decode_b64(response["state"].as_str().expect("state")))
            .expect("stored state");
    let current = &previous.membership;
    let mut event = GroupEvent::remove(
        group.group_id,
        current.epoch + 1,
        current.revision + 1,
        owner.id(),
        target.id(),
        current.membership_hash().expect("membership hash"),
        now_ms(),
    )
    .expect("remove event");
    event.sign(&owner.identity).expect("signed remove event");
    let updated = current
        .verify_and_apply_event(&event, &owner.identity.signing_public())
        .expect("applied remove event")
        .sign(&owner.identity)
        .expect("signed successor state");
    let body = group_state_body(&updated, Some(&event));
    let (status, response) = call(
        &server.state,
        request("PUT", &uri, Some(owner.token()), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT, "remove failed: {response}");
}

#[tokio::test]
async fn removed_member_cannot_send_or_fetch_after_removal() {
    let server = TestServer::new();
    let parties = onboard(&server, &["Owner", "Bob", "Carol"]).await;
    let owner = &parties[0];
    let bob = &parties[1];
    let carol = &parties[2];
    let group = create_group(&server, owner, "Removal Test", &[bob, carol]).await;

    // Before removal Bob is an ordinary member and may append ciphertext.
    let (status, response) = send_message(&server, &group, bob.token(), b"before", 0).await;
    assert_eq!(status, StatusCode::OK, "member send failed: {response}");

    remove_member(&server, &group, owner, bob).await;

    // The relay re-checks the membership mirror, so the removed member can no
    // longer append even though the old token is still valid.
    let (status, response) = send_message(&server, &group, bob.token(), b"after", 1).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "removed member must not send: {response}"
    );
    let (status, response) = fetch_messages(&server, &group, bob.token(), None, None).await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "removed member must not read the log: {response}"
    );
    let (status, response) = call(
        &server.state,
        request(
            "GET",
            format!("/v1/groups/{}", group.group_id.to_hex()),
            Some(bob.token()),
            None,
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::FORBIDDEN,
        "removed member must not read state: {response}"
    );

    // A remaining member keeps working after the same transition.
    let (status, response) = send_message(&server, &group, carol.token(), b"after", 1).await;
    assert_eq!(status, StatusCode::OK, "member send failed: {response}");
}
