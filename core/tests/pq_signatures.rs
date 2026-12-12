//! PQ-04: composite Ed25519 + ML-DSA-65 identity and signatures.
//!
//! These tests exercise the acceptance criteria end to end in core:
//!
//! * removing either signature is rejected;
//! * swapping the PQ key while keeping the Ed25519 signature is rejected;
//! * v1 documents verify only in compatibility mode;
//! * a v2 → v1 downgrade is rejected by the sticky per-peer state;
//! * v2 identities sign prekeys, the prekey/profile update transcript, server
//!   profiles, and server hellos with both keys;
//! * the QR/setup-link size budget is documented and measured.

use ciborium::value::Value;
use syna_core::cbor;
use syna_core::crypto::{self, CryptoError};
use syna_core::identity::{Identity, IdentityDoc, IdentityError};
use syna_core::pq_sig::{self, PqSignatureState};
use syna_core::prekey::{
    PREKEY_BUNDLE_VERSION, PREKEY_BUNDLE_VERSION_V2, PqOneTimePreKeyRecord, PqSignedPreKeyRecord,
    PreKeyBundle, PreKeyError, PrekeyUpdateKind, PrekeyUpdateTranscript, SignedPreKeyRecord,
    V1_DEVICE_ID,
};
use syna_core::server_hello::ServerHello;
use syna_core::server_identity::ServerIdentity;
use syna_core::server_profile::{ServerProfile, ServerProfileError};

/// ML-DSA-65 is checked against a second implementation from the same
/// `Cargo.lock`: RustCrypto `ml-dsa` produces and verifies, AWS-LC verifies and
/// produces. Both directions must agree on the FIPS 204 encoding.
#[test]
fn ml_dsa_65_interoperates_with_aws_lc_rs() {
    use aws_lc_rs::signature::{
        KeyPair, ML_DSA_65, ML_DSA_65_SIGNING, PqdsaKeyPair, UnparsedPublicKey,
    };

    let keypair = pq_sig::PqSigningKeyPair::from_seed(&[0x24; 32]);
    let public = keypair.public_key();
    let signature = keypair.sign(b"pq-04 interop");
    UnparsedPublicKey::new(&ML_DSA_65, public.as_slice())
        .verify(b"pq-04 interop", &signature)
        .expect("aws-lc-rs verifies the RustCrypto signature");

    let aws = PqdsaKeyPair::generate(&ML_DSA_65_SIGNING).expect("aws-lc-rs keygen");
    let mut aws_signature = vec![0_u8; ML_DSA_65_SIGNING.signature_len()];
    aws.sign(b"pq-04 interop", &mut aws_signature)
        .expect("aws-lc-rs sign");
    let aws_public: [u8; 1952] = aws
        .public_key()
        .as_ref()
        .try_into()
        .expect("ML-DSA-65 public key length");
    let aws_signature: [u8; pq_sig::MLDSA65_SIGNATURE_LEN] = aws_signature
        .try_into()
        .expect("ML-DSA-65 signature length");
    pq_sig::verify(&aws_public, b"pq-04 interop", &aws_signature)
        .expect("RustCrypto verifies the aws-lc-rs signature");
}

const SERVER: [u8; 16] = [9_u8; 16];
const NOW_MS: u64 = 20;
/// Binary capacity of a version-40 QR code at the lowest error correction
/// level. The v2 identity document exceeds it, so a setup link or QR code
/// carries the Syna ID only and the client fetches the document after the scan.
const QR_BINARY_BUDGET: usize = 2953;

struct V2Party {
    identity: Identity,
    doc: IdentityDoc,
    spk: SignedPreKeyRecord,
    pq_spk: PqSignedPreKeyRecord,
}

fn v2_party(name: &str) -> V2Party {
    let identity = Identity::generate().expect("identity");
    let doc = identity
        .document_v2(name, None, 0, 10)
        .expect("v2 identity document");
    let spk = SignedPreKeyRecord::create_v2(&identity, 1, 10, 1_000_000).expect("dual SPK");
    let pq_spk = PqSignedPreKeyRecord::create_v2(&identity, 3, 10, 1_000_000).expect("dual PQSPK");
    V2Party {
        identity,
        doc,
        spk,
        pq_spk,
    }
}

fn v2_bundle(party: &V2Party) -> PreKeyBundle {
    let opk =
        syna_core::prekey::OneTimePreKeyRecord::create_v2(&party.identity, 2).expect("dual OPK");
    let pq_opk =
        PqOneTimePreKeyRecord::create_v2(&party.identity, 0x8000_0004).expect("dual PQ-OPK");
    PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION_V2,
        syna_id: party.identity.syna_id(),
        device_id: V1_DEVICE_ID,
        identity_doc: party.doc.to_bytes().expect("doc bytes"),
        signed_prekey: party.spk.public.clone(),
        one_time_prekey: Some(opk.public.clone()),
        server_id: SERVER,
        pq_signed_prekey: Some(party.pq_spk.public.clone()),
        pq_one_time_prekey: Some(pq_opk.public.clone()),
    }
}

fn v1_bundle(identity: &Identity, doc: &IdentityDoc) -> PreKeyBundle {
    let spk = SignedPreKeyRecord::create(identity, 5, 10, 1_000_000).expect("v1 SPK");
    PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: identity.syna_id(),
        device_id: V1_DEVICE_ID,
        identity_doc: doc.to_bytes().expect("doc bytes"),
        signed_prekey: spk.public,
        one_time_prekey: None,
        server_id: SERVER,
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    }
}

#[test]
fn identity_v2_verifies_and_keeps_the_syna_id() {
    let party = v2_party("Mei");
    let v1 = party.identity.document("Mei", None, 0, 10).unwrap();
    assert_eq!(v1.syna_id(), party.doc.syna_id());
    assert_eq!(
        v1.syna_id().to_hex().len(),
        party.doc.syna_id().to_hex().len(),
        "the QR/setup-link identifier does not grow"
    );
    party.doc.verify().unwrap();
    let decoded = IdentityDoc::from_bytes(&party.doc.to_bytes().unwrap()).unwrap();
    decoded.verify().unwrap();
    assert_eq!(decoded, party.doc);
}

#[test]
fn removing_either_v2_signature_is_rejected() {
    let party = v2_party("Mei");

    let mut no_ed25519 = party.doc.clone();
    no_ed25519.signature = [0_u8; 64];
    assert!(no_ed25519.verify().is_err());

    let mut no_pq = party.doc.clone();
    no_pq.pq.as_mut().unwrap().signature = [0_u8; pq_sig::MLDSA65_SIGNATURE_LEN];
    assert!(no_pq.verify().is_err());

    let mut stripped = party.doc.clone();
    stripped.pq = None;
    assert!(matches!(
        stripped.verify(),
        Err(IdentityError::MissingPqSignature)
    ));
}

#[test]
fn swapping_the_pq_key_keeps_the_ed25519_signature_but_is_rejected() {
    let party = v2_party("Mei");
    let attacker = Identity::generate().unwrap();
    let mut swapped = party.doc.clone();
    let original = swapped.signature;
    {
        let pq = swapped.pq.as_mut().unwrap();
        pq.public_key = attacker.pq_signing_public();
        pq.key_id = pq_sig::key_id(&attacker.pq_signing_public());
    }
    assert_eq!(swapped.signature, original);
    assert!(swapped.verify().is_err());

    // An attacker that re-signs the PQ payload with their own key still fails
    // because the Ed25519 signature covers the same payload and is untouched.
    let payload = swapped.unsigned_bytes().unwrap();
    if let Some(pq) = swapped.pq.as_mut() {
        pq.signature = attacker.sign_domain_pq("identity-doc-v2-pq", &payload);
    }
    assert!(swapped.verify().is_err());
}

#[test]
fn a_v2_document_cannot_be_reencoded_as_v1() {
    let party = v2_party("Mei");
    let Value::Map(entries) = cbor::decode(&party.doc.to_bytes().unwrap()).unwrap() else {
        panic!("identity document is a CBOR map");
    };
    // Take the v2 Ed25519 signature and present it in the v1 shape: the
    // signature covers the v2 payload (version 2 plus both public keys), so it
    // cannot verify as a v1 signature over keys 1..9.
    let mut forged: Vec<(Value, Value)> = entries
        .into_iter()
        .filter(|(key, _)| !matches!(cbor::integer(key), Some(11..=13)))
        .collect();
    for (key, value) in &mut forged {
        match cbor::integer(key) {
            Some(1) => *value = cbor::uint(1),
            Some(10) => *value = cbor::bytes(&party.doc.signature),
            _ => {}
        }
    }
    let bytes = cbor::encode(&Value::Map(forged)).unwrap();
    let doc = IdentityDoc::from_bytes(&bytes).expect("v1 shape decodes");
    assert!(!doc.is_v2());
    assert!(
        doc.verify().is_err(),
        "a v2 signature must not verify as a v1 document"
    );
}

#[test]
fn v1_documents_are_accepted_only_in_compatibility_mode() {
    let identity = Identity::generate().unwrap();
    let v1 = identity.document("Mei", None, 0, 10).unwrap();
    v1.verify().unwrap();
    v1.verify_with_state(PqSignatureState::compatibility())
        .unwrap();
    assert!(matches!(
        v1.verify_with_state(PqSignatureState::required()),
        Err(IdentityError::Downgrade)
    ));
}

#[test]
fn v2_to_v1_downgrade_is_rejected_per_peer() {
    let party = v2_party("Mei");
    let v1 = party.identity.document("Mei", None, 0, 11).unwrap();
    let state = party
        .doc
        .verify_with_state(PqSignatureState::compatibility())
        .unwrap();
    assert!(state.is_upgraded());
    assert!(matches!(
        v1.verify_with_state(state),
        Err(IdentityError::Downgrade)
    ));
}

#[test]
fn v2_identity_bundle_verifies_with_dual_signed_prekeys() {
    let party = v2_party("Mei");
    let bundle = v2_bundle(&party);
    let (doc, state) = bundle
        .verify_with_state(&SERVER, NOW_MS, PqSignatureState::compatibility())
        .unwrap();
    assert_eq!(doc.syna_id(), party.identity.syna_id());
    assert!(state.is_upgraded());
    // The compatibility entry point also accepts it.
    bundle.verify(&SERVER, NOW_MS).unwrap();
}

#[test]
fn v2_identity_rejects_v1_signed_prekeys() {
    let party = v2_party("Mei");
    let mut bundle = v2_bundle(&party);
    bundle.signed_prekey = SignedPreKeyRecord::create(&party.identity, 6, 10, 1_000_000)
        .unwrap()
        .public;
    assert!(matches!(
        bundle.verify(&SERVER, NOW_MS),
        Err(PreKeyError::MissingPqSignature)
    ));

    let mut bundle = v2_bundle(&party);
    bundle.signed_prekey.pq_signature = None;
    assert!(matches!(
        bundle.verify(&SERVER, NOW_MS),
        Err(PreKeyError::MissingPqSignature)
    ));

    let mut bundle = v2_bundle(&party);
    bundle.signed_prekey.pq_signature.as_mut().unwrap()[0] ^= 1;
    assert!(matches!(
        bundle.verify(&SERVER, NOW_MS),
        Err(PreKeyError::InvalidSignature)
    ));
}

#[test]
fn v1_bundle_after_v2_bundle_is_a_downgrade() {
    let party = v2_party("Mei");
    let state = v2_bundle(&party)
        .verify_with_state(&SERVER, NOW_MS, PqSignatureState::compatibility())
        .unwrap()
        .1;
    let v1_doc = party.identity.document("Mei", None, 0, 11).unwrap();
    let v1 = v1_bundle(&party.identity, &v1_doc);
    assert!(matches!(
        v1.verify_with_state(&SERVER, NOW_MS, state),
        Err(PreKeyError::Downgrade)
    ));
}

#[test]
fn v1_bundle_wire_is_unchanged() {
    let identity = Identity::generate().unwrap();
    let doc = identity.document("Mei", None, 0, 10).unwrap();
    let bundle = v1_bundle(&identity, &doc);
    assert!(bundle.signed_prekey.pq_signature.is_none());
    bundle.verify(&SERVER, NOW_MS).unwrap();
    assert_eq!(
        PreKeyBundle::from_bytes(&bundle.to_bytes().unwrap()).unwrap(),
        bundle
    );
}

#[test]
fn dual_signed_prekey_update_transcript_requires_both_signatures() {
    let party = v2_party("Mei");
    let nonce = [4_u8; 32];
    let bundle_sha = crypto::sha256(b"bundle");
    let transcript = PrekeyUpdateTranscript {
        server_id: &SERVER,
        syna_id: &party.identity.syna_id(),
        device_id: V1_DEVICE_ID,
        nonce: &nonce,
        update_kind: PrekeyUpdateKind::Profile,
        bundle_sha256: &bundle_sha,
        clear_one_time_prekey: false,
    };
    let signature = transcript.sign_v2(&party.identity).unwrap();
    transcript
        .verify_v2(
            &party.identity.signing_public(),
            &party.identity.pq_signing_public(),
            &signature,
        )
        .unwrap();

    let mut tampered_ed = signature;
    tampered_ed.ed25519[0] ^= 1;
    assert!(
        transcript
            .verify_v2(
                &party.identity.signing_public(),
                &party.identity.pq_signing_public(),
                &tampered_ed
            )
            .is_err()
    );

    let mut tampered_pq = signature;
    tampered_pq.pq[0] ^= 1;
    assert!(
        transcript
            .verify_v2(
                &party.identity.signing_public(),
                &party.identity.pq_signing_public(),
                &tampered_pq
            )
            .is_err()
    );

    let attacker = Identity::generate().unwrap();
    assert!(
        transcript
            .verify_v2(
                &party.identity.signing_public(),
                &attacker.pq_signing_public(),
                &signature
            )
            .is_err()
    );
}

#[test]
fn v2_server_profile_is_dual_signed_and_downgrade_is_rejected() {
    let server = ServerIdentity::from_seed(&[7_u8; 32]);
    let profile = ServerProfile::new_v2(&server, "Syna", None, 1, 1).unwrap();
    profile.verify(&server.public_bytes()).unwrap();
    let decoded = ServerProfile::from_bytes(&profile.to_bytes().unwrap()).unwrap();
    assert_eq!(decoded, profile);
    decoded.verify(&server.public_bytes()).unwrap();
    let state = profile
        .verify_with_state(&server.public_bytes(), PqSignatureState::compatibility())
        .unwrap();
    assert!(state.is_upgraded());

    let mut no_pq = profile.clone();
    no_pq.pq.as_mut().unwrap().signature = [0_u8; pq_sig::MLDSA65_SIGNATURE_LEN];
    assert!(matches!(
        no_pq.verify(&server.public_bytes()),
        Err(ServerProfileError::InvalidSignature)
    ));

    let mut stripped = profile.clone();
    stripped.pq = None;
    assert!(matches!(
        stripped.verify(&server.public_bytes()),
        Err(ServerProfileError::MissingPqSignature)
    ));

    let v1 = ServerProfile::new(server.server_id(), "Syna", None, 1, 1).unwrap();
    assert!(matches!(
        v1.verify_with_state(&server.public_bytes(), state),
        Err(ServerProfileError::Downgrade)
    ));
}

#[test]
fn v2_server_hello_requires_both_signatures() {
    let server = ServerIdentity::from_seed(&[7_u8; 32]);
    let nonce = [7_u8; 32];
    let fingerprint = [3_u8; 32];
    let server_id = server.server_id();
    let server_pub = server.public_bytes();
    let pq_public = server.pq_public_bytes();
    let hello = ServerHello {
        server_id: &server_id,
        server_pub: &server_pub,
        nonce: &nonce,
        tls_fingerprint: Some(&fingerprint),
        client_challenge: None,
        pq_public_key: Some(&pq_public),
    };
    let payload = hello.signing_bytes().unwrap();
    let ed25519 = server.sign("server-hello", &payload);
    let pq = server.sign_pq("server-hello-v2-pq", &payload);
    hello.verify_dual(&ed25519, &pq).unwrap();
    let state = hello
        .verify_dual_with_state(&ed25519, &pq, PqSignatureState::compatibility())
        .unwrap();
    assert!(state.is_upgraded());

    // The classic entry point refuses to silently ignore the PQ signature.
    assert!(matches!(
        hello.verify(&ed25519),
        Err(CryptoError::PqSignatureRequired)
    ));

    let mut tampered_pq = pq;
    tampered_pq[0] ^= 1;
    assert!(hello.verify_dual(&ed25519, &tampered_pq).is_err());

    // A v1 hello is rejected after the peer was promoted.
    let v1 = ServerHello {
        pq_public_key: None,
        ..hello
    };
    let v1_payload = v1.signing_bytes().unwrap();
    let v1_signature = server.sign("server-hello", &v1_payload);
    v1.verify(&v1_signature).unwrap();
    assert!(matches!(
        v1.verify_with_state(&v1_signature, state),
        Err(CryptoError::PqDowngrade)
    ));
}

#[test]
fn identity_v2_exceeds_the_qr_budget_so_the_client_fetches_after_scan() {
    let identity = Identity::generate().unwrap();
    let v1 = identity.document("Mei", None, 0, 10).unwrap();
    let v2 = identity.document_v2("Mei", None, 0, 10).unwrap();
    let v1_len = v1.to_bytes().unwrap().len();
    let v2_len = v2.to_bytes().unwrap().len();
    let growth = v2_len - v1_len;
    eprintln!("identity document bytes: v1={v1_len}, v2={v2_len}, growth={growth}");
    assert!(
        v1_len < QR_BINARY_BUDGET,
        "a v1 document fits in one QR code"
    );
    assert!(
        v2_len > QR_BINARY_BUDGET,
        "a v2 document cannot fit in one QR code; the setup link must carry only the Syna ID"
    );
    // ML-DSA-65 public key 1952 + pq_key_id 32 + signature 3309 + CBOR framing.
    assert!(
        (5_250..=5_400).contains(&growth),
        "expected the documented ~5.3 KiB growth, measured {growth}"
    );
    assert_eq!(v1.syna_id(), v2.syna_id());
}
