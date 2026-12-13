//! Legacy-binary interop harness (TST-03).
//!
//! This program is compiled twice by `scripts/legacy-interop.sh`: once against
//! the core library checked out at `v0.1.0` (an actual legacy client) and once
//! against the current core. It speaks the real relay HTTP API to an external
//! relay binary and runs the v1 flow end to end:
//!
//!   setup -> auth -> invite -> redeem -> bundled prekeys -> SESSION_INIT ->
//!   ratchet text -> fetch -> accept/decrypt -> ack -> reply -> decrypt.
//!
//! It prints `LEGACY_INTEROP_OK ...` on success. Anything else is a failure.
//!
//! Build-time difference: the current `PreKeyBundle` has two extra PQ fields.
//! They are gated behind the `current-core` feature so one source builds
//! against both cores.

use std::time::{SystemTime, UNIX_EPOCH};

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use serde_json::{Value, json};
use syna_core::SynaId;
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::envelope::{Envelope, EnvelopeType};
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::session;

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
    assert_eq!(value.len(), N * 2, "unexpected hex length for {value}");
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
            #[cfg(feature = "current-core")]
            pq_signed_prekey: None,
            #[cfg(feature = "current-core")]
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

struct Relay {
    base: String,
    client: reqwest::Client,
}

impl Relay {
    fn new(base: String) -> Self {
        Self {
            base,
            client: reqwest::Client::builder()
                .timeout(std::time::Duration::from_secs(30))
                .build()
                .expect("http client"),
        }
    }

    async fn get(&self, path: &str, token: Option<&str>) -> Value {
        let mut request = self.client.get(format!("{}{}", self.base, path));
        if let Some(token) = token {
            request = request.bearer_auth(token);
        }
        let response = request.send().await.expect("GET request");
        let status = response.status();
        let body: Value = response.json().await.unwrap_or(Value::Null);
        assert!(status.is_success(), "GET {path} -> {status}: {body}");
        body
    }

    async fn post(&self, path: &str, token: Option<&str>, body: Option<&Value>) -> Value {
        let mut request = self.client.post(format!("{}{}", self.base, path));
        if let Some(token) = token {
            request = request.bearer_auth(token);
        }
        if let Some(body) = body {
            request = request.json(body);
        }
        let response = request.send().await.expect("POST request");
        let status = response.status();
        let body: Value = response.json().await.unwrap_or(Value::Null);
        assert!(status.is_success(), "POST {path} -> {status}: {body}");
        body
    }

    async fn challenge(&self) -> ([u8; 16], [u8; 16], [u8; 32]) {
        let info = self.get("/v1/server", None).await;
        let server_id: [u8; 16] = decode_hex(info["server_id"].as_str().expect("server_id"));
        let fingerprint: [u8; 16] =
            decode_hex(info["fingerprint"].as_str().expect("fingerprint"));
        let nonce: [u8; 32] = decode_hex(info["nonce"].as_str().expect("nonce"));
        (server_id, fingerprint, nonce)
    }

    async fn admit(
        &self,
        path: &str,
        party: &Party,
        code: &str,
        server_id: [u8; 16],
    ) -> Value {
        let mode = if path == "/v1/setup" {
            AdmissionMode::Setup
        } else {
            AdmissionMode::Invite
        };
        let (_, _, nonce) = self.challenge().await;
        let bundle_bytes = party.bundle.to_bytes().expect("bundle bytes");
        let bundle_sha256 = crypto::sha256(&bundle_bytes);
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
        self.post(path, None, Some(&body)).await
    }

    async fn authenticate(
        &self,
        party: &Party,
        server_id: [u8; 16],
        client_nonce: [u8; 32],
    ) -> String {
        let (_, _, server_nonce) = self.challenge().await;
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
        let response = self.post("/v1/auth", None, Some(&body)).await;
        assert!(
            response["expires_at"].as_u64().expect("expires_at") > now_ms(),
            "token must not already be expired"
        );
        response["token"].as_str().expect("token").to_owned()
    }

    async fn fetch_bundle(&self, token: &str, syna_id: SynaId) -> PreKeyBundle {
        let uri = format!("/v1/keys/{}", syna_id.to_hex());
        let response = self.get(&uri, Some(token)).await;
        let bytes = decode_b64(response["bundle"].as_str().expect("bundle"));
        PreKeyBundle::from_bytes(&bytes).expect("prekey bundle")
    }

    async fn send_envelope(
        &self,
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
        let response = self.post("/v1/envelopes", Some(token), Some(&body)).await;
        response["seq"].as_u64().expect("seq")
    }

    async fn fetch_mailbox(
        &self,
        token: &str,
        mailbox_id: SynaId,
        after_seq: u64,
    ) -> Vec<(u64, Envelope)> {
        let uri = format!(
            "/v1/mailboxes/{}/envelopes?after_seq={after_seq}&limit=50",
            mailbox_id.to_hex()
        );
        let response = self.get(&uri, Some(token)).await;
        response["envelopes"]
            .as_array()
            .expect("envelopes array")
            .iter()
            .map(|item| {
                (
                    item["seq"].as_u64().expect("seq"),
                    Envelope::from_bytes(&decode_b64(
                        item["envelope"].as_str().expect("envelope"),
                    ))
                    .expect("relayed envelope"),
                )
            })
            .collect()
    }

    async fn ack_mailbox(&self, token: &str, mailbox_id: SynaId, up_to_seq: u64) -> usize {
        let body = json!({ "up_to_seq": up_to_seq });
        let uri = format!("/v1/mailboxes/{}/acks", mailbox_id.to_hex());
        let response = self.post(&uri, Some(token), Some(&body)).await;
        response["acked"].as_u64().expect("acked") as usize
    }
}

async fn run(base: String, setup_code: String) {
    let relay = Relay::new(base);
    let (server_id, fingerprint, _) = relay.challenge().await;
    let mut alice = Party::new("Alice", server_id);
    let mut bob = Party::new("Bob", server_id);

    // 1. Owner setup.
    let alice_admission = relay
        .admit("/v1/setup", &alice, &setup_code, server_id)
        .await;
    assert_eq!(alice_admission["role"], "owner", "setup role: {alice_admission}");
    assert_eq!(
        alice_admission["syna_id"],
        alice.identity.syna_id().to_hex()
    );

    // 2. Authenticate Alice and issue an owner invite.
    alice.token = Some(
        relay
            .authenticate(&alice, server_id, ALICE_CLIENT_NONCE)
            .await,
    );
    let invite = relay.post("/v1/invites", Some(alice.token()), None).await;
    let invite_code = invite["code"].as_str().expect("invite code").to_owned();

    // 3. Bob redeems the invite and authenticates.
    let bob_admission = relay
        .admit("/v1/invites/redeem", &bob, &invite_code, server_id)
        .await;
    assert_eq!(bob_admission["role"], "member", "redeem role: {bob_admission}");
    assert_eq!(bob_admission["syna_id"], bob.identity.syna_id().to_hex());
    bob.token = Some(relay.authenticate(&bob, server_id, BOB_CLIENT_NONCE).await);

    // 4. The first bundle fetch carries Bob's OPK and verifies.
    let first_bundle = relay.fetch_bundle(alice.token(), bob.identity.syna_id()).await;
    assert_eq!(first_bundle.syna_id, bob.identity.syna_id());
    assert!(
        first_bundle.one_time_prekey.is_some(),
        "first bundle fetch must include the stored one-time prekey"
    );
    first_bundle
        .verify(&server_id, now_ms())
        .expect("first bundle verifies");

    // The second fetch is SPK-only, on the legacy relay and the current one.
    let second_bundle = relay.fetch_bundle(alice.token(), bob.identity.syna_id()).await;
    assert!(
        second_bundle.one_time_prekey.is_none(),
        "second bundle fetch must be SPK-only"
    );
    assert_eq!(second_bundle.signed_prekey, first_bundle.signed_prekey);
    second_bundle
        .verify(&server_id, now_ms())
        .expect("second bundle verifies");

    // 5. Alice initiates a session and sends SESSION_INIT plus a ratchet text.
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

    let init_seq = relay
        .send_envelope(
            alice.token(),
            bob.identity.syna_id(),
            "a1",
            &initiation.envelope,
        )
        .await;
    let text = alice_session
        .encrypt(b"hello bob over the relay", now_ms())
        .expect("encrypt first message");
    let text_seq = relay
        .send_envelope(
            alice.token(),
            bob.identity.syna_id(),
            "a2",
            &text,
        )
        .await;
    assert_eq!(text_seq, init_seq + 1);

    // 6. Bob fetches, accepts, decrypts, then acknowledges.
    let fetched = relay
        .fetch_mailbox(bob.token(), bob.identity.syna_id(), 0)
        .await;
    assert_eq!(fetched.len(), 2, "bob must see init + ratchet");
    assert_eq!(fetched[0].0, init_seq);
    assert_eq!(fetched[0].1.header.kind, EnvelopeType::Init);
    assert_eq!(fetched[1].0, text_seq);
    assert_eq!(fetched[1].1.header.kind, EnvelopeType::Ratchet);

    let mut bob_session = session::accept(
        &bob.identity,
        &bob.doc,
        &bob.signed_prekey,
        Some(&bob.one_time_prekey),
        &fetched[0].1,
        &server_id,
        now_ms(),
    )
    .expect("accept session init");
    assert_eq!(bob_session.session_id(), session_id);
    assert_eq!(
        bob_session
            .decrypt(&fetched[1].1)
            .expect("decrypt first message"),
        b"hello bob over the relay"
    );
    let acked = relay
        .ack_mailbox(bob.token(), bob.identity.syna_id(), text_seq)
        .await;
    assert_eq!(acked, 2);
    assert!(
        relay
            .fetch_mailbox(bob.token(), bob.identity.syna_id(), 0)
            .await
            .is_empty(),
        "acked envelopes must be removed"
    );

    // 7. Bob replies; Alice fetches and decrypts.
    let reply = bob_session
        .encrypt(b"hello alice over the relay", now_ms())
        .expect("encrypt reply");
    let reply_seq = relay
        .send_envelope(
            bob.token(),
            alice.identity.syna_id(),
            "b1",
            &reply,
        )
        .await;
    let inbox = relay
        .fetch_mailbox(alice.token(), alice.identity.syna_id(), 0)
        .await;
    assert_eq!(inbox.len(), 1);
    assert_eq!(inbox[0].0, reply_seq);
    assert_eq!(
        alice_session
            .decrypt(&inbox[0].1)
            .expect("decrypt reply"),
        b"hello alice over the relay"
    );
    let acked = relay
        .ack_mailbox(alice.token(), alice.identity.syna_id(), reply_seq)
        .await;
    assert_eq!(acked, 1);

    // 8. Mailboxes stay private.
    let uri = format!("/v1/mailboxes/{}/envelopes", bob.identity.syna_id().to_hex());
    let response = relay
        .client
        .get(format!("{}{}", relay.base, uri))
        .bearer_auth(alice.token())
        .send()
        .await
        .expect("isolation request");
    assert_eq!(
        response.status(),
        reqwest::StatusCode::FORBIDDEN,
        "mailbox isolation failed"
    );

    println!(
        "LEGACY_INTEROP_OK server={} fingerprint={} session={} init_seq={} reply_seq={}",
        encode_hex(&server_id),
        encode_hex(&fingerprint),
        encode_hex(&session_id),
        init_seq,
        reply_seq
    );
}

#[tokio::main]
async fn main() {
    let mut args = std::env::args().skip(1);
    let base = args.next().expect("usage: interop_harness <base-url> <setup-code>");
    let setup_code = args.next().expect("usage: interop_harness <base-url> <setup-code>");
    run(base.trim_end_matches('/').to_owned(), setup_code).await;
}
