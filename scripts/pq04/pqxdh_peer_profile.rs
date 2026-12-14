//! PRO-06 host peer: a v2 owner whose profile and identity document can be
//! updated on command so the Android pin can be exercised on a device.
//!
//! Modes, triggered by writing `profile` or `rotate` to the update file:
//! - `profile`: same signing/DH keys, `profile_version + 1`, new display name.
//! - `rotate`: same signing key (same Syna ID), new DH key, `profile_version + 1`,
//!   and a new SPK/PQSPK generation. A correct client must treat this as an
//!   identity change, not a profile update.
//!
//! The peer writes `ready.json` (owner ID, invite, server ID) and a line to the
//! update log after each successful upload.

use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use serde_json::{Value, json};
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::prekey::{
    PQ_ONE_TIME_PREKEY_ID_FLAG, PqOneTimePreKeyRecord, PqSignedPreKeyRecord,
    PREKEY_BUNDLE_VERSION_V2, PreKeyBundle, PrekeyUpdateKind, PrekeyUpdateTranscript,
    SignedPreKeyRecord,
};

const DEVICE_ID: u16 = 0;
const CLIENT_NONCE: [u8; 32] = [0x44; 32];
const SIGNING_SEED: [u8; 32] = [0x21; 32];
const DH_SEED: [u8; 32] = [0x22; 32];
const ROTATED_DH_SEED: [u8; 32] = [0x33; 32];

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .expect("system clock after epoch")
        .as_millis() as u64
}

fn hex(bytes: &[u8]) -> String {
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

fn b64(bytes: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(bytes)
}

fn unb64(value: &str) -> Vec<u8> {
    URL_SAFE_NO_PAD.decode(value).expect("base64url")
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

    async fn put(&self, path: &str, token: &str, body: &Value) -> Value {
        let response = self
            .client
            .put(format!("{}{}", self.base, path))
            .header("X-Syna-Capabilities", "pqxdh,pq-signatures,header-confidentiality")
            .bearer_auth(token)
            .json(body)
            .send()
            .await
            .expect("PUT request");
        let status = response.status();
        let body: Value = response.json().await.unwrap_or(Value::Null);
        assert!(status.is_success(), "PUT {path} -> {status}: {body}");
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
    server_id: [u8; 16],
    version: u64,
}

impl Owner {
    fn new(server_id: [u8; 16], dh_seed: [u8; 32], version: u64, name: &str) -> Self {
        let identity = Identity::from_secrets(SIGNING_SEED, dh_seed);
        let doc = identity
            .document_v2(name, None, version, now_ms())
            .expect("v2 document");
        let signed_prekey = SignedPreKeyRecord::create_v2(
            &identity,
            u32::try_from(version).unwrap(),
            now_ms(),
            now_ms() + 3_600_000,
        )
        .expect("SPK");
        let pq_signed_prekey = PqSignedPreKeyRecord::create_v2(
            &identity,
            u32::try_from(version).unwrap(),
            now_ms(),
            now_ms() + 86_400_000,
        )
        .expect("PQSPK");
        let pq_one_time_prekey = PqOneTimePreKeyRecord::create_v2(
            &identity,
            PQ_ONE_TIME_PREKEY_ID_FLAG | u32::try_from(version).unwrap(),
        )
        .expect("PQ-OPK");
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: identity.syna_id(),
            device_id: DEVICE_ID,
            identity_doc: doc.to_bytes().expect("doc bytes"),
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
            server_id,
            version,
        }
    }

    fn token(&self) -> &str {
        self.token.as_deref().expect("authenticated")
    }
}

async fn setup(relay: &Relay, owner: &mut Owner, code: &str) -> Value {
    let (server_id, nonce) = relay.challenge().await;
    assert_eq!(server_id, owner.server_id);
    let bytes = owner.bundle.to_bytes().expect("bundle");
    let digest = crypto::sha256(&bytes);
    let transcript = AdmissionTranscript {
        server_id: &server_id,
        nonce: &nonce,
        mode: AdmissionMode::Setup,
        invite_id: None,
        bundle_sha256: &digest,
    };
    let signature = transcript.sign(&owner.identity).expect("admission sig");
    let body = json!({
        "bundle": b64(&bytes),
        "code": code,
        "nonce": hex(&nonce),
        "signature": hex(&signature),
    });
    let admission = relay.post("/v1/setup", None, Some(&body)).await;
    assert_eq!(admission["role"], "owner", "setup: {admission}");

    let (_, server_nonce) = relay.challenge().await;
    let exporter = [0_u8; 32];
    let transcript = AuthTranscript {
        server_id: &server_id,
        syna_id: &owner.identity.syna_id(),
        device_id: DEVICE_ID,
        server_nonce: &server_nonce,
        client_nonce: &CLIENT_NONCE,
        tls_exporter: &exporter,
    };
    let signature = transcript.sign(&owner.identity).expect("auth sig");
    let body = json!({
        "syna_id": owner.identity.syna_id().to_hex(),
        "device_id": DEVICE_ID,
        "nonce_s": hex(&server_nonce),
        "nonce_c": hex(&CLIENT_NONCE),
        "tls_exporter": hex(&exporter),
        "signature": hex(&signature),
    });
    let auth = relay.post("/v1/auth", None, Some(&body)).await;
    owner.token = Some(auth["token"].as_str().expect("token").to_owned());
    relay.post("/v1/invites", Some(owner.token()), None).await
}

async fn upload_profile(relay: &Relay, owner: &Owner) -> Value {
    let (_, nonce) = relay.challenge().await;
    let bytes = owner.bundle.to_bytes().expect("bundle");
    let digest = crypto::sha256(&bytes);
    let transcript = PrekeyUpdateTranscript {
        server_id: &owner.server_id,
        syna_id: &owner.identity.syna_id(),
        device_id: DEVICE_ID,
        nonce: &nonce,
        update_kind: PrekeyUpdateKind::Profile,
        bundle_sha256: &digest,
        clear_one_time_prekey: false,
    };
    let signature = transcript.sign_v2(&owner.identity).expect("update sig");
    let body = json!({
        "bundle": b64(&bytes),
        "nonce": hex(&nonce),
        "signature": hex(&signature.ed25519),
        "signature_pq": hex(&signature.pq),
        "update_kind": "profile",
        "clear_one_time_prekey": false,
    });
    relay
        .put("/v1/devices/0/prekeys", owner.token(), &body)
        .await
}

fn wait_for(path: &PathBuf) -> String {
    for _ in 0..1800 {
        if path.exists() {
            return std::fs::read_to_string(path).unwrap_or_default();
        }
        std::thread::sleep(std::time::Duration::from_millis(100));
    }
    panic!("timed out waiting for {}", path.display());
}

#[tokio::main]
async fn main() {
    let mut args = std::env::args().skip(1);
    let base = args.next().expect("url");
    let setup_code = args.next().expect("setup code");
    let ready = PathBuf::from(args.next().expect("ready file"));
    let update = PathBuf::from(args.next().expect("update file"));
    let updated = PathBuf::from(args.next().expect("updated file"));

    let relay = Relay::new(base.trim_end_matches('/').to_owned());
    let (server_id, _) = relay.challenge().await;
    let mut owner = Owner::new(server_id, DH_SEED, 1, "PQXDH Owner");
    let invite = setup(&relay, &mut owner, &setup_code).await;
    std::fs::write(
        &ready,
        json!({
            "owner_id": owner.identity.syna_id().to_hex(),
            "invite_code": invite["code"],
            "invite_id": invite["invite_id"],
            "server_id": hex(&server_id),
            "token": owner.token(),
        })
        .to_string(),
    )
    .expect("ready");
    println!("PROFILE_PEER_READY owner={}", owner.identity.syna_id().to_hex());

    loop {
        let command = wait_for(&update);
        let command = command.trim();
        if command.is_empty() {
            continue;
        }
        if command == "profile" {
            let next = owner.version + 1;
            let mut next_owner = Owner::new(server_id, DH_SEED, next, "PQXDH Owner Two");
            next_owner.token = owner.token.clone();
            upload_profile(&relay, &next_owner).await;
            owner = next_owner;
            std::fs::write(&updated, format!("PROFILE_UPDATE_OK kind=profile version={next}\n"))
                .expect("updated");
        } else if command == "rotate" {
            let next = owner.version + 1;
            let mut next_owner = Owner::new(server_id, ROTATED_DH_SEED, next, "PQXDH Owner Three");
            next_owner.token = owner.token.clone();
            upload_profile(&relay, &next_owner).await;
            owner = next_owner;
            std::fs::write(&updated, format!("PROFILE_UPDATE_OK kind=rotate version={next}\n"))
                .expect("updated");
        } else if command == "exit" {
            break;
        } else {
            panic!("unknown update command {command}");
        }
        std::fs::remove_file(&update).expect("clear update file");
    }
}
