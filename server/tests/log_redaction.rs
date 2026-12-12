//! Metadata-privacy tests for structured logs.
//!
//! Two layers protect the log surface:
//!
//! 1. a source scan that rejects any `tracing` field carrying a raw identifier
//!    instead of a [`syna_server::redact::log_id`] label, so a new debug line
//!    cannot reintroduce the leak; and
//! 2. a runtime capture that enables the `debug` level operators set with
//!    `RUST_LOG` and drives representative owner/member operations, then
//!    asserts that no raw 32-hex Syna ID, invite ID, or bearer token appears in
//!    the formatted output.
//!
//! The source scan is intentionally textual: it needs to fail when a developer
//! writes an unredacted field, and it must not depend on the operation being
//! reachable from a test.

use std::collections::VecDeque;
use std::io::Write;
use std::sync::{Arc, Mutex};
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
use syna_core::group::{GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_server::api::{AppState, app};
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
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        Self { identity, bundle }
    }

    fn id_hex(&self) -> String {
        self.identity.syna_id().to_hex()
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
    response["token"].as_str().expect("token").to_owned()
}

/// A `MakeWriter` that appends every formatted line to one shared buffer.
#[derive(Clone, Default)]
struct CaptureWriter(Arc<Mutex<Vec<u8>>>);

impl Write for CaptureWriter {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        self.0
            .lock()
            .expect("capture lock")
            .extend_from_slice(bytes);
        Ok(bytes.len())
    }

    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

impl<'a> tracing_subscriber::fmt::MakeWriter<'a> for CaptureWriter {
    type Writer = CaptureWriter;

    fn make_writer(&'a self) -> Self::Writer {
        self.clone()
    }
}

#[test]
fn tracing_fields_never_carry_raw_identifiers() {
    let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src");
    let mut directories = VecDeque::from([root]);
    let mut offenders = Vec::new();
    while let Some(directory) = directories.pop_front() {
        for entry in std::fs::read_dir(&directory).expect("read source directory") {
            let path = entry.expect("directory entry").path();
            if path.is_dir() {
                directories.push_back(path);
                continue;
            }
            if path.extension().is_none_or(|extension| extension != "rs") {
                continue;
            }
            let text = std::fs::read_to_string(&path).expect("read source file");
            for invocation in tracing_invocations(&text) {
                if let Some(field) = raw_identifier_field(invocation) {
                    offenders.push(format!("{}: {field}", path.display()));
                }
            }
        }
    }
    assert!(
        offenders.is_empty(),
        "raw identifiers in tracing fields (wrap them in `crate::redact::log_id`):\n{}",
        offenders.join("\n")
    );
}

/// Every `tracing::{trace,debug,info,warn,error}!` invocation, with balanced
/// parentheses, so multi-line field lists are inspected as one unit.
fn tracing_invocations(source: &str) -> Vec<&str> {
    const MACROS: [&str; 5] = [
        "tracing::trace!",
        "tracing::debug!",
        "tracing::info!",
        "tracing::warn!",
        "tracing::error!",
    ];
    let mut found = Vec::new();
    for macro_name in MACROS {
        let mut cursor = 0;
        while let Some(relative) = source[cursor..].find(macro_name) {
            let start = cursor + relative;
            let open = start + macro_name.len();
            let mut depth = 0_i32;
            let mut end = None;
            for (offset, character) in source[open..].char_indices() {
                match character {
                    '(' => depth += 1,
                    ')' => {
                        depth -= 1;
                        if depth == 0 {
                            end = Some(open + offset + 1);
                            break;
                        }
                    }
                    _ => {}
                }
            }
            if let Some(end) = end {
                found.push(&source[start..end]);
                cursor = end;
            } else {
                cursor = open;
            }
        }
    }
    found
}

/// Returns the offending field pattern when a tracing field names an
/// identifier or secret without going through the redaction helper.
fn raw_identifier_field(invocation: &str) -> Option<String> {
    const ID_FIELDS: [&str; 10] = [
        "syna_id",
        "group_id",
        "invite_id",
        "mailbox_id",
        "package_id",
        "request_id",
        "blob_id",
        "file_id",
        "avatar_id",
        "server_id",
    ];
    const SECRET_FIELDS: [&str; 5] = ["token", "endpoint", "url", "secret", "code"];
    for field in ID_FIELDS.iter().chain(SECRET_FIELDS.iter()) {
        for pattern in [
            format!("{field} = %"),
            format!("{field} = ?"),
            format!("%{field},"),
            format!("%{field})"),
        ] {
            if invocation.contains(&pattern) {
                return Some(pattern);
            }
        }
    }
    None
}

#[tokio::test(flavor = "multi_thread")]
async fn debug_logs_carry_no_raw_identifiers_or_tokens() {
    let capture = CaptureWriter::default();
    let subscriber = tracing_subscriber::fmt::Subscriber::builder()
        .with_writer(capture.clone())
        .with_max_level(tracing::Level::TRACE)
        .with_ansi(false)
        .finish();
    tracing::subscriber::set_global_default(subscriber).expect("install capture subscriber");

    let directory = tempfile::tempdir().expect("temporary server directory");
    let database_path = directory.path().join("syna.db");
    let state = Arc::new(
        AppState::new_with_dirs(
            database_path.to_str().expect("database path"),
            None,
            directory.path().join("blobs"),
            directory.path().join("avatars"),
        )
        .expect("file-backed server"),
    );

    // Unclaimed startup logs the setup code. A redaction regression must not
    // put it in structured output, only on stdout from `main`.
    let owner = Party::new("Owner", state.server_id());
    let setup_code = state.setup_code().to_owned();
    admit(&state, "/v1/setup", &owner, &setup_code).await;
    let owner_token = authenticate(&state, &owner, [0x11; 32]).await;

    let (status, invite) = call(
        &state,
        request("POST", "/v1/invites", Some(&owner_token), None),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "invite create failed: {invite}");
    let invite_id = invite["invite_id"].as_str().expect("invite id").to_owned();
    let invite_code = invite["code"].as_str().expect("invite code").to_owned();

    let member = Party::new("Member", state.server_id());
    admit(&state, "/v1/invites/redeem", &member, &invite_code).await;
    let member_token = authenticate(&state, &member, [0x22; 32]).await;
    let member_id = member.id_hex();

    // A push registration and a signed group mirror exercise the two remaining
    // surfaces named by TST-05: the capability URL and group routing.
    let push_endpoint = "https://push.example.com/up/log-redaction-capability";
    let (status, response) = call(
        &state,
        request(
            "PUT",
            "/v1/push",
            Some(&member_token),
            Some(&json!({"endpoint": push_endpoint, "instance": "log-test"})),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::NO_CONTENT,
        "push register failed: {response}"
    );

    let created_at = now_ms();
    let group_id = GroupId::generate().expect("group ID");
    let group_name = "Log Team Secret Name";
    let membership = GroupMembership::new(
        group_id,
        group_name,
        0,
        vec![GroupMember::new(
            owner.identity.syna_id(),
            GroupRole::Owner,
            created_at,
        )],
        created_at,
        created_at,
        0,
    )
    .expect("initial membership");
    let signed = membership.sign(&owner.identity).expect("signed state");
    let mut create = GroupEvent::create(group_id, group_name, owner.identity.syna_id(), created_at)
        .expect("create event");
    create.sign(&owner.identity).expect("signed create event");
    let body = json!({
        "state": encode_b64(&signed.to_bytes().expect("group state bytes")),
        "event": encode_b64(&create.to_bytes().expect("group event bytes")),
    });
    let (status, response) = call(
        &state,
        request("POST", "/v1/groups", Some(&owner_token), Some(&body)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group create failed: {response}");
    let group_hex = group_id.to_hex();
    let (status, response) = call(
        &state,
        request(
            "POST",
            format!("/v1/groups/{group_hex}/messages"),
            Some(&owner_token),
            Some(&json!({
                "ciphertext": encode_b64(b"group ciphertext log marker"),
                "epoch": 0,
            })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "group message failed: {response}");

    // A signed server-profile rename is logged by length only, never by name.
    let server_name = "SecSrvName";
    let (status, response) = call(
        &state,
        request(
            "PUT",
            "/v1/server/profile",
            Some(&owner_token),
            Some(&json!({ "name": server_name })),
        ),
    )
    .await;
    assert_eq!(
        status,
        StatusCode::OK,
        "server profile update failed: {response}"
    );

    // Ban and unban exercise identity-scoped debug lines.
    let (status, response) = call(
        &state,
        request(
            "POST",
            "/v1/bans",
            Some(&owner_token),
            Some(&json!({ "syna_id": member_id, "reason": "log redaction test" })),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED, "ban failed: {response}");
    let (status, _) = call(
        &state,
        request(
            "DELETE",
            format!("/v1/bans/{member_id}"),
            Some(&owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    // Revoking the invite logs a (redacted) invite ID.
    let (status, _) = call(
        &state,
        request(
            "DELETE",
            format!("/v1/invites/{invite_id}"),
            Some(&owner_token),
            None,
        ),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let output =
        String::from_utf8(capture.0.lock().expect("capture lock").clone()).expect("UTF-8 logs");
    assert!(
        output.contains("created member invite")
            && output.contains("recorded identity ban")
            && output.contains("updated server profile"),
        "the capture saw no representative debug output:\n{output}"
    );
    assert!(
        output.contains("group="),
        "the capture saw no group message line:\n{output}"
    );
    let mut secrets = vec![
        owner.id_hex(),
        member_id,
        invite_id,
        invite_code,
        owner_token,
        member_token,
        push_endpoint.to_owned(),
        group_hex,
        group_name.to_owned(),
        server_name.to_owned(),
        setup_code,
        encode_hex(&state.server_id()),
    ];
    secrets.retain(|secret| !secret.is_empty());
    for secret in secrets {
        assert!(
            !output.contains(&secret),
            "log output leaked a raw identifier or token ({secret}):\n{output}"
        );
    }
    assert!(
        output.contains("invite=") && output.contains("identity="),
        "the redacted labels are missing:\n{output}"
    );
}
