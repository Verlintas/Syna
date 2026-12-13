//! PQ-04 device peer: a v2 owner that publishes a PQXDH bundle, invites the
//! Android app, and then accepts/decrypts the app's suite-2 session.
//!
//! The script starts it before the instrumented probe. It writes a ready file
//! with the owner Syna ID and invite, waits for the `go` file, fetches its
//! mailbox, accepts the SESSION_INIT (v1 or header-confidential v2), and
//! decrypts the first ratchet message. It prints `PQXDH_PEER_OK` on success.
//!
//! This is a test peer, not a product client. It uses the real core types so the
//! document, prekeys, admission/auth transcripts, and session are the same wire
//! objects the app uses.

use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use serde_json::{Value, json};
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::capability::Capabilities;
use syna_core::crypto;
use syna_core::envelope::{
    Envelope, EnvelopeType, EnvelopeV2, EnvelopeWireVersion, envelope_wire_version,
};
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::prekey::{
    PQ_ONE_TIME_PREKEY_ID_FLAG, PqOneTimePreKeyRecord, PqSignedPreKeyRecord,
    PREKEY_BUNDLE_VERSION_V2, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::session;

const DEVICE_ID: u16 = 0;
const CLIENT_NONCE: [u8; 32] = [0x44; 32];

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
        let mut request = self
            .client
            .get(format!("{}{}", self.base, path))
            .header("X-Syna-Capabilities", "pqxdh,pq-signatures,header-confidentiality");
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
        let mut request = self
            .client
            .post(format!("{}{}", self.base, path))
            .header("X-Syna-Capabilities", "pqxdh,pq-signatures,header-confidentiality");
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

    async fn challenge(&self) -> ([u8; 16], [u8; 32]) {
        let info = self.get("/v1/server", None).await;
        let server_id: [u8; 16] = decode_hex(info["server_id"].as_str().expect("server_id"));
        let nonce: [u8; 32] = decode_hex(info["nonce"].as_str().expect("nonce"));
        (server_id, nonce)
    }
}

struct Owner {
    identity: Identity,
    doc: IdentityDoc,
    signed_prekey: SignedPreKeyRecord,
    pq_signed_prekey: PqSignedPreKeyRecord,
    pq_one_time_prekey: PqOneTimePreKeyRecord,
    bundle: PreKeyBundle,
    token: Option<String>,
}

impl Owner {
    fn new(server_id: [u8; 16]) -> Self {
        let identity = Identity::generate().expect("generate identity");
        let doc = identity
            .document_v2("PQXDH Owner", None, 0, now_ms())
            .expect("v2 identity document");
        let signed_prekey =
            SignedPreKeyRecord::create_v2(&identity, 1, now_ms(), now_ms() + 3_600_000)
                .expect("dual-signed prekey");
        let pq_signed_prekey =
            PqSignedPreKeyRecord::create_v2(&identity, 1, now_ms(), now_ms() + 86_400_000)
                .expect("dual-signed PQ prekey");
        let pq_one_time_prekey =
            PqOneTimePreKeyRecord::create_v2(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 1)
                .expect("dual-signed PQ one-time prekey");
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: identity.syna_id(),
            device_id: DEVICE_ID,
            identity_doc: doc.to_bytes().expect("identity document bytes"),
            signed_prekey: signed_prekey.public.clone(),
            one_time_prekey: None,
            server_id,
            pq_signed_prekey: Some(pq_signed_prekey.public.clone()),
            pq_one_time_prekey: Some(pq_one_time_prekey.public.clone()),
        };
        Self {
            identity,
            doc,
            signed_prekey,
            pq_signed_prekey,
            pq_one_time_prekey,
            bundle,
            token: None,
        }
    }

    fn token(&self) -> &str {
        self.token.as_deref().expect("owner is authenticated")
    }
}

async fn setup(
    relay: &Relay,
    owner: &mut Owner,
    code: &str,
    server_id: [u8; 16],
) -> ([u8; 16], Value) {
    let (challenged_id, nonce) = relay.challenge().await;
    assert_eq!(challenged_id, server_id, "server id changed between calls");
    let bundle_bytes = owner.bundle.to_bytes().expect("v2 bundle bytes");
    let bundle_sha256 = crypto::sha256(&bundle_bytes);
    let transcript = AdmissionTranscript {
        server_id: &server_id,
        nonce: &nonce,
        mode: AdmissionMode::Setup,
        invite_id: None,
        bundle_sha256: &bundle_sha256,
    };
    let signature = transcript
        .sign(&owner.identity)
        .expect("sign admission transcript");
    let body = json!({
        "bundle": encode_b64(&bundle_bytes),
        "code": code,
        "nonce": encode_hex(&nonce),
        "signature": encode_hex(&signature),
    });
    let admission = relay.post("/v1/setup", None, Some(&body)).await;
    assert_eq!(admission["role"], "owner", "setup role: {admission}");

    let (_, server_nonce) = relay.challenge().await;
    let syna_id = owner.identity.syna_id();
    let exporter = [0_u8; 32];
    let transcript = AuthTranscript {
        server_id: &server_id,
        syna_id: &syna_id,
        device_id: DEVICE_ID,
        server_nonce: &server_nonce,
        client_nonce: &CLIENT_NONCE,
        tls_exporter: &exporter,
    };
    let signature = transcript
        .sign(&owner.identity)
        .expect("sign auth transcript");
    let body = json!({
        "syna_id": syna_id.to_hex(),
        "device_id": DEVICE_ID,
        "nonce_s": encode_hex(&server_nonce),
        "nonce_c": encode_hex(&CLIENT_NONCE),
        "tls_exporter": encode_hex(&exporter),
        "signature": encode_hex(&signature),
    });
    let auth = relay.post("/v1/auth", None, Some(&body)).await;
    owner.token = Some(auth["token"].as_str().expect("token").to_owned());
    let invite = relay.post("/v1/invites", Some(owner.token()), None).await;
    (server_id, invite)
}

async fn wait_for_go(path: &PathBuf) {
    for _ in 0..1800 {
        if path.exists() {
            return;
        }
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    panic!("timed out waiting for {}", path.display());
}

async fn accept_and_decrypt(
    relay: &Relay,
    owner: &Owner,
    server_id: [u8; 16],
) -> (bool, Vec<u8>) {
    let uri = format!(
        "/v1/mailboxes/{}/envelopes?after_seq=0&limit=50",
        owner.identity.syna_id().to_hex()
    );
    let response = relay.get(&uri, Some(owner.token())).await;
    let envelopes = response["envelopes"]
        .as_array()
        .expect("envelopes array");
    assert!(!envelopes.is_empty(), "owner mailbox is empty");

    let mut init: Option<(EnvelopeWireVersion, Vec<u8>)> = None;
    let mut ratchet: Option<(EnvelopeWireVersion, Vec<u8>)> = None;
    for item in envelopes {
        let bytes = decode_b64(item["envelope"].as_str().expect("envelope"));
        let version = envelope_wire_version(&bytes).expect("wire version");
        let kind = match version {
            EnvelopeWireVersion::V1 => Envelope::from_bytes(&bytes).unwrap().header.kind,
            EnvelopeWireVersion::V2 => EnvelopeV2::from_bytes(&bytes)
                .unwrap()
                .open(&owner.identity)
                .expect("open v2 header")
                .kind,
        };
        if kind == EnvelopeType::Init && init.is_none() {
            init = Some((version, bytes));
        } else if kind == EnvelopeType::Ratchet && ratchet.is_none() {
            ratchet = Some((version, bytes));
        }
    }
    let (init_version, init_bytes) = init.expect("SESSION_INIT in owner mailbox");
    let (ratchet_version, ratchet_bytes) = ratchet.expect("ratchet envelope in owner mailbox");

    let capabilities = Capabilities::parse("pqxdh,pq-signatures,header-confidentiality")
        .expect("capabilities");
    let mut session = match init_version {
        EnvelopeWireVersion::V1 => {
            let envelope = Envelope::from_bytes(&init_bytes).expect("v1 init");
            assert_eq!(envelope.header.suite, 2, "init must be suite 2");
            session::accept_pqxdh(
                &owner.identity,
                &owner.doc,
                &owner.signed_prekey,
                None,
                &owner.pq_signed_prekey,
                Some(&owner.pq_one_time_prekey),
                &envelope,
                &server_id,
                now_ms(),
            )
            .expect("accept PQXDH init")
        }
        EnvelopeWireVersion::V2 => {
            let envelope = EnvelopeV2::from_bytes(&init_bytes).expect("v2 init");
            session::accept_envelope_v2(
                &owner.identity,
                &owner.doc,
                &owner.signed_prekey,
                None,
                Some(&owner.pq_signed_prekey),
                Some(&owner.pq_one_time_prekey),
                &envelope,
                &server_id,
                now_ms(),
                capabilities,
            )
            .expect("accept header-confidential PQXDH init")
        }
    };

    let header_confidential = session.header_confidentiality();
    assert_eq!(header_confidential, ratchet_version == EnvelopeWireVersion::V2);
    let plaintext = match ratchet_version {
        EnvelopeWireVersion::V1 => {
            let envelope = Envelope::from_bytes(&ratchet_bytes).expect("v1 ratchet");
            session.decrypt(&envelope).expect("decrypt first message")
        }
        EnvelopeWireVersion::V2 => {
            let envelope = EnvelopeV2::from_bytes(&ratchet_bytes).expect("v2 ratchet");
            session
                .decrypt_envelope_v2(&owner.identity, &envelope)
                .expect("decrypt first v2 message")
        }
    };
    (header_confidential, plaintext)
}

#[tokio::main]
async fn main() {
    let mut args = std::env::args().skip(1);
    let base = args.next().expect("usage: pqxdh_peer <url> <setup-code> <ready> <go>");
    let setup_code = args.next().expect("setup code");
    let ready = PathBuf::from(args.next().expect("ready file"));
    let go = PathBuf::from(args.next().expect("go file"));

    let relay = Relay::new(base.trim_end_matches('/').to_owned());
    let (server_id, _) = relay.challenge().await;
    let mut owner = Owner::new(server_id);
    let (server_id, invite) = setup(&relay, &mut owner, &setup_code, server_id).await;
    let ready_body = json!({
        "owner_id": owner.identity.syna_id().to_hex(),
        "invite_code": invite["code"],
        "invite_id": invite["invite_id"],
        "server_id": encode_hex(&server_id),
    });
    std::fs::write(&ready, ready_body.to_string()).expect("write ready file");
    println!("PQXDH_PEER_READY owner={}", owner.identity.syna_id().to_hex());

    wait_for_go(&go).await;
    let (header_confidential, plaintext) = accept_and_decrypt(&relay, &owner, server_id).await;
    let expected = b"android pqxdh hello";
    assert!(
        plaintext.windows(expected.len()).any(|window| window == expected),
        "decrypted body does not contain the expected text"
    );
    println!(
        "PQXDH_PEER_OK suite=2 header_confidential={} body_len={} text_present=true",
        header_confidential,
        plaintext.len()
    );
}
