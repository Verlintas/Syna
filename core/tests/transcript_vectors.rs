//! Fixed transcript known-answer tests.
//!
//! Expected values are reviewed constants, never generated at test time. They
//! lock the canonical field order, domain separators, and Ed25519 inputs used by
//! auth, admission, and account deletion.

use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::deletion::DeletionTranscript;
use syna_core::identity::Identity;

const PUBLIC: &str = "2152f8d19b791d24453242e15f2eab6cb7cffa7b6a5ed30097960e069881db12";
const SYNA_ID: &str = "3097e2dee2cb4a34b53840cdb705aed7";

fn identity() -> Identity {
    Identity::from_secrets([0x42; 32], [0x24; 32])
}

fn server_id() -> [u8; 16] {
    [0x11; 16]
}

#[test]
fn auth_transcript_known_answer() {
    let identity = identity();
    let nonce_s = [0x22; 32];
    let nonce_c = [0x33; 32];
    let exporter = [0x55; 32];
    let server_id = server_id();
    let transcript = AuthTranscript {
        server_id: &server_id,
        syna_id: &identity.syna_id(),
        device_id: 0,
        server_nonce: &nonce_s,
        client_nonce: &nonce_c,
        tls_exporter: &exporter,
    };
    assert_eq!(hex::encode(identity.signing_public()), PUBLIC);
    assert_eq!(identity.syna_id().to_hex(), SYNA_ID);
    assert_eq!(
        hex::encode(transcript.payload_bytes().unwrap()),
        concat!(
            "a6676e6f6e63655f6358203333333333333333333333333333333333333333333333333333333333333333",
            "676e6f6e63655f7358202222222222222222222222222222222222222222222222222222222222222222",
            "6773796e615f6964503097e2dee2cb4a34b53840cdb705aed7696465766963655f696400",
            "697365727665725f69645011111111111111111111111111111111",
            "6c746c735f6578706f7274657258205555555555555555555555555555555555555555555555555555555555555555",
        ),
    );
    assert_eq!(
        hex::encode(transcript.signing_bytes().unwrap()),
        concat!(
            "53796e612f76302e312f6175746800",
            "a6676e6f6e63655f6358203333333333333333333333333333333333333333333333333333333333333333",
            "676e6f6e63655f7358202222222222222222222222222222222222222222222222222222222222222222",
            "6773796e615f6964503097e2dee2cb4a34b53840cdb705aed7696465766963655f696400",
            "697365727665725f69645011111111111111111111111111111111",
            "6c746c735f6578706f7274657258205555555555555555555555555555555555555555555555555555555555555555",
        ),
    );
    let signature = transcript.sign(&identity).unwrap();
    assert_eq!(
        hex::encode(signature),
        concat!(
            "791b566ccab8b20d47ea47f5e289cf71c0a713ea593df89b2dcc87b011c20a58",
            "6f2a96ecd3e205ecb462542c8ad83c538378f6fba1342c889f2ec0a5cfc66904",
        ),
    );
    transcript
        .verify(&identity.signing_public(), &signature)
        .unwrap();
}

#[test]
fn admission_transcript_known_answer() {
    let identity = identity();
    let server_id = server_id();
    let nonce = [0x22; 32];
    let invite_id = [0x66; 16];
    let bundle_sha256 = [0x77; 32];
    let transcript = AdmissionTranscript {
        server_id: &server_id,
        nonce: &nonce,
        mode: AdmissionMode::Invite,
        invite_id: Some(&invite_id),
        bundle_sha256: &bundle_sha256,
    };
    assert_eq!(
        hex::encode(transcript.payload_bytes().unwrap()),
        concat!(
            "a5646d6f646502656e6f6e636558202222222222222222222222222222222222222222222222222222222222222222",
            "69696e766974655f6964506666666666666666666666666666666669",
            "7365727665725f69645011111111111111111111111111111111",
            "6d62756e646c655f73686132353658207777777777777777777777777777777777777777777777777777777777777777",
        ),
    );
    assert_eq!(
        hex::encode(transcript.signing_bytes().unwrap()),
        concat!(
            "53796e612f76302e312f61646d69742d6964656e7469747900",
            "a5646d6f646502656e6f6e636558202222222222222222222222222222222222222222222222222222222222222222",
            "69696e766974655f6964506666666666666666666666666666666669",
            "7365727665725f69645011111111111111111111111111111111",
            "6d62756e646c655f73686132353658207777777777777777777777777777777777777777777777777777777777777777",
        ),
    );
    let signature = transcript.sign(&identity).unwrap();
    assert_eq!(
        hex::encode(signature),
        concat!(
            "4f82a8fd228ee3329c0bd79b125a18a53a4d240bff973d47fc03cf3205f3faff",
            "e69724c9a32d10d77b82943db4a26f0fe806a710a6a6f1f941b6fc4579b35104",
        ),
    );
    transcript
        .verify(&identity.signing_public(), &signature)
        .unwrap();
}

#[test]
fn deletion_transcript_known_answer() {
    let identity = identity();
    let server_id = server_id();
    let nonce = [0x33; 32];
    let transcript = DeletionTranscript {
        server_id: &server_id,
        syna_id: &identity.syna_id(),
        nonce: &nonce,
        timestamp: 1_700_000_000_000,
        action: "delete",
    };
    assert_eq!(
        hex::encode(transcript.payload_bytes().unwrap()),
        concat!(
            "a5656e6f6e636558203333333333333333333333333333333333333333333333333333333333333333",
            "66616374696f6e6664656c657465",
            "6773796e615f6964503097e2dee2cb4a34b53840cdb705aed7",
            "697365727665725f69645011111111111111111111111111111111",
            "6974696d657374616d701b0000018bcfe56800",
        ),
    );
    assert_eq!(
        hex::encode(transcript.signing_bytes().unwrap()),
        concat!(
            "53796e612f76302e312f64656c6574652d6964656e7469747900",
            "a5656e6f6e636558203333333333333333333333333333333333333333333333333333333333333333",
            "66616374696f6e6664656c657465",
            "6773796e615f6964503097e2dee2cb4a34b53840cdb705aed7",
            "697365727665725f69645011111111111111111111111111111111",
            "6974696d657374616d701b0000018bcfe56800",
        ),
    );
    let signature = transcript.sign(&identity).unwrap();
    assert_eq!(
        hex::encode(signature),
        concat!(
            "3623205451330b7451e67ff2649221e826c1d363e78153327e92059f65017e5c",
            "c09bf8f110e4bb73aa552b4d66166cc5917b92736f0f216d5f26f2fa72fba705",
        ),
    );
    transcript
        .verify(&identity.signing_public(), &signature)
        .unwrap();
}
