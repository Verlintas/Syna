//! Known-answer tests for Syna's cryptographic building blocks.
//!
//! Expected values are copied from published standards (RFC 8032, RFC 7748,
//! NIST AES-GCM) or fixed protocol examples. They are never generated at test
//! time, so a change to a primitive or encoding shows up as a hard failure.

use syna_core::SynaId;
use syna_core::cbor;
use syna_core::crypto::{AeadKey, Ed25519KeyPair, X25519KeyPair};

fn hex32(value: &str) -> [u8; 32] {
    let bytes = hex::decode(value).expect("valid hex");
    bytes.try_into().expect("32 bytes")
}

#[test]
fn rfc8032_ed25519_test_vector_1() {
    // RFC 8032 §7.1, TEST 1: empty message.
    let seed = hex32("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
    let key = Ed25519KeyPair::from_seed(&seed);
    assert_eq!(
        hex::encode(key.public_bytes()),
        "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
    );
    let signature = key.sign(b"");
    assert_eq!(
        hex::encode(signature),
        concat!(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155",
            "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        ),
    );
    assert!(key.verify(b"", &signature).is_ok());
    assert!(key.verify(b"x", &signature).is_err());
}

#[test]
fn rfc7748_x25519_test_vector_1() {
    // RFC 7748 §6.1, Alice and Bob.
    let alice_private = hex32("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a");
    let bob_private = hex32("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb");
    let alice = X25519KeyPair::from_secret_bytes(&alice_private);
    let bob = X25519KeyPair::from_secret_bytes(&bob_private);
    assert_eq!(
        hex::encode(alice.public_bytes()),
        "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a",
    );
    assert_eq!(
        hex::encode(bob.public_bytes()),
        "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f",
    );
    let shared = alice
        .diffie_hellman(&bob.public_bytes())
        .expect("valid shared secret");
    assert_eq!(
        hex::encode(shared),
        "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742",
    );
    assert_eq!(
        shared,
        bob.diffie_hellman(&alice.public_bytes())
            .expect("symmetric shared secret"),
    );
}

#[test]
fn nist_aes_256_gcm_known_answers() {
    // NIST GCM test cases 13 and 14 (all-zero key and IV).
    let key = AeadKey::from_slice(&[0_u8; 32]).expect("valid key");
    let nonce = [0_u8; 12];
    let tag = key.seal(&nonce, b"", b"").expect("seal empty");
    assert_eq!(hex::encode(tag), "530f8afbc74536b9a963b4f1c4cb738b");

    let ciphertext = key.seal(&nonce, b"", &[0_u8; 16]).expect("seal zeros");
    assert_eq!(
        hex::encode(&ciphertext),
        concat!(
            "cea7403d4d606b6e074ec5d3baf39d18",
            "d0d1c8a799996bf0265b98b5d48ab919",
        ),
    );
    assert_eq!(
        key.open(&nonce, b"", &ciphertext).expect("open zeros"),
        [0_u8; 16],
    );
}

#[test]
fn canonical_cbor_known_bytes() {
    let value =
        cbor::map(vec![(1, cbor::uint(1)), (2, cbor::bytes(&[0xaa]))]).expect("canonical map");
    assert_eq!(
        hex::encode(cbor::encode(&value).expect("encode")),
        "a201010241aa",
    );
    assert_eq!(
        cbor::decode(&[0xa2, 0x01, 0x01, 0x02, 0x41, 0xaa]).expect("decode"),
        value
    );
}

#[test]
fn syna_id_known_answer() {
    // The RFC 8032 test-1 public key is used as a fixed identity key.
    let public = hex32("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
    let id = SynaId::from_public_key(&public);
    assert_eq!(id.to_hex(), "21fe31dfa154a261626bf854046fd227");
    assert_eq!(id.to_human(), "syna:47z33-qx1aj-h62rk-bz1a0-8vyj4-wkcg");
    assert_eq!(
        SynaId::from_human("SYNA:47Z33-QX1AJ-H62RK-BZ1A0-8VYJ4-WKCG"),
        Ok(id),
    );
}

#[test]
fn server_id_derivation_known_answer() {
    // Same fixed Ed25519 key; expected values follow the documented
    // "server-id" and "server-fp" domain separators.
    let seed = hex32("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
    let server = syna_core::server_identity::ServerIdentity::from_seed(&seed);
    assert_eq!(
        hex::encode(server.server_id()),
        "54dc0b62fb85a22e6fe907fe5e1049c2",
    );
    assert_eq!(
        hex::encode(server.fingerprint()),
        "15c11d7f3d05cd959f7f2075b268f357",
    );
    // The fingerprint display form adds a two-byte checksum and groups in fives
    // when the protocol switches from raw hex to the human encoding.
    assert_ne!(server.server_id(), server.fingerprint());
}
