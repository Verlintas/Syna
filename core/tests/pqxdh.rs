//! PQXDH 1:1 handshake spike tests (PQ-02).
//!
//! These tests pin the fixed ML-KEM-768 KAT, the v2 prekey format, both
//! direction initiation, tamper rejection, prekey-exhaustion paths, the
//! v1/v2 matrix, and the no-silent-downgrade rule.

use syna_core::capability::{CAPABILITY_PQ_TLS, CAPABILITY_PQXDH, Capabilities};
use syna_core::cbor;
use syna_core::envelope::{
    ENVELOPE_VERSION, Envelope, EnvelopeType, HandshakeHeader, SUITE_CLASSIC, SUITE_HYBRID,
};
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::pq::{
    MLKEM768_CT_LEN, MLKEM768_EK_LEN, MLKEM768_SEED_LEN, PqKemKeyPair, encapsulate_deterministic,
};
use syna_core::prekey::{
    OneTimePreKeyRecord, PQ_ONE_TIME_PREKEY_ID_FLAG, PREKEY_BUNDLE_VERSION,
    PREKEY_BUNDLE_VERSION_V2, PqOneTimePreKeyRecord, PqSignedPreKeyRecord, PreKeyBundle,
    PreKeyError, SignedPreKeyRecord,
};
use syna_core::session::{
    Session, SessionError, accept, accept_pqxdh, accept_replacing, initiate, initiate_negotiated,
    initiate_pqxdh,
};

const SERVER: [u8; 16] = [9_u8; 16];

fn hex_fixture() -> std::collections::BTreeMap<&'static str, &'static str> {
    include_str!("data/mlkem768-fips203-kat.txt")
        .lines()
        .filter(|line| !line.starts_with('#') && !line.trim().is_empty())
        .filter_map(|line| line.split_once('='))
        .collect()
}

fn unhex<const N: usize>(value: &str) -> [u8; N] {
    let bytes = hex::decode(value).expect("fixture hex");
    bytes.try_into().expect("fixture length")
}

#[test]
fn mlkem768_fips203_keygen_kat() {
    let fixture = hex_fixture();
    let d = unhex::<32>(fixture["keygen_d"]);
    let z = unhex::<32>(fixture["keygen_z"]);
    let expected_ek = unhex::<MLKEM768_EK_LEN>(fixture["keygen_ek"]);

    // FIPS 203 KeyGen(d, z): the RustCrypto seed is d || z.
    let mut seed = [0_u8; MLKEM768_SEED_LEN];
    seed[..32].copy_from_slice(&d);
    seed[32..].copy_from_slice(&z);
    let keypair = PqKemKeyPair::from_seed(&seed);
    assert_eq!(keypair.encapsulation_key(), expected_ek);
}

#[test]
fn mlkem768_fips203_encaps_kat() {
    let fixture = hex_fixture();
    let ek = unhex::<MLKEM768_EK_LEN>(fixture["encap_ek"]);
    let message = unhex::<32>(fixture["encap_m"]);
    let expected_ct = unhex::<MLKEM768_CT_LEN>(fixture["encap_c"]);
    let expected_ss = unhex::<32>(fixture["encap_k"]);

    // FIPS 203 Encaps with the published message m.
    let (ciphertext, shared) = encapsulate_deterministic(&ek, &message).unwrap();
    assert_eq!(ciphertext, expected_ct);
    assert_eq!(shared, expected_ss);
}

#[test]
#[allow(deprecated)]
fn mlkem768_fips203_decaps_kat() {
    use ml_kem::kem::Decapsulate;
    use ml_kem::{DecapsulationKey, ExpandedKeyEncoding, MlKem768};

    let fixture = hex_fixture();
    let dk_bytes = hex::decode(fixture["decaps_dk"]).expect("dk hex");
    let ciphertext = hex::decode(fixture["decaps_c"]).expect("ciphertext hex");
    let expected_ss = hex::decode(fixture["decaps_k"]).expect("shared secret hex");

    // The ACVP decapsulation vector publishes the expanded (legacy) key, so
    // exercise the `ml-kem` implementation the wrapper is built on directly.
    let expanded = ml_kem::array::Array::try_from(dk_bytes.as_slice()).expect("dk length");
    let key = DecapsulationKey::<MlKem768>::from_expanded_bytes(&expanded).expect("valid key");
    let ciphertext =
        ml_kem::array::Array::try_from(ciphertext.as_slice()).expect("ciphertext length");
    assert_eq!(key.decapsulate(&ciphertext).as_slice(), expected_ss);
}

#[test]
fn mlkem768_cross_implementation_decaps_kat() {
    let fixture = hex_fixture();
    let seed = unhex::<MLKEM768_SEED_LEN>(fixture["cross_seed"]);
    let expected_ek = unhex::<MLKEM768_EK_LEN>(fixture["cross_ek"]);
    let message = unhex::<32>(fixture["cross_m"]);
    let expected_ct = unhex::<MLKEM768_CT_LEN>(fixture["cross_ct"]);
    let expected_ss = unhex::<32>(fixture["cross_ss"]);

    let keypair = PqKemKeyPair::from_seed(&seed);
    assert_eq!(keypair.encapsulation_key(), expected_ek);
    assert_eq!(
        encapsulate_deterministic(&expected_ek, &message).unwrap(),
        (expected_ct, expected_ss)
    );
    assert_eq!(keypair.decapsulate(&expected_ct).unwrap(), expected_ss);

    // A one-bit ciphertext change is rejected by implicit rejection (a
    // different shared secret), and the AEAD layer would reject the session.
    let mut tampered = expected_ct;
    tampered[MLKEM768_CT_LEN - 1] ^= 1;
    assert_ne!(keypair.decapsulate(&tampered).unwrap(), expected_ss);
}

struct V2Fixture {
    alice: Identity,
    alice_doc: IdentityDoc,
    bob: Identity,
    bob_doc: IdentityDoc,
    spk: SignedPreKeyRecord,
    opk: Option<OneTimePreKeyRecord>,
    pqspk: PqSignedPreKeyRecord,
    pqopk: Option<PqOneTimePreKeyRecord>,
    bundle: PreKeyBundle,
}

impl V2Fixture {
    fn new(with_classical_opk: bool, with_pq_opk: bool) -> Self {
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let spk = SignedPreKeyRecord::create(&bob, 1, 1, 10_000).unwrap();
        let opk = with_classical_opk.then(|| OneTimePreKeyRecord::create(&bob, 2).unwrap());
        let pqspk = PqSignedPreKeyRecord::create(&bob, 1, 1, 10_000).unwrap();
        let pqopk = with_pq_opk
            .then(|| PqOneTimePreKeyRecord::create(&bob, PQ_ONE_TIME_PREKEY_ID_FLAG | 2).unwrap());
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: bob.syna_id(),
            device_id: 0,
            identity_doc: bob_doc.to_bytes().unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: opk.as_ref().map(|record| record.public.clone()),
            server_id: SERVER,
            pq_signed_prekey: Some(pqspk.public.clone()),
            pq_one_time_prekey: pqopk.as_ref().map(|record| record.public.clone()),
        };
        Self {
            alice,
            alice_doc,
            bob,
            bob_doc,
            spk,
            opk,
            pqspk,
            pqopk,
            bundle,
        }
    }

    fn accept(&self, envelope: &Envelope) -> Result<Session, SessionError> {
        accept_pqxdh(
            &self.bob,
            &self.bob_doc,
            &self.spk,
            self.opk.as_ref(),
            &self.pqspk,
            self.pqopk.as_ref(),
            envelope,
            &SERVER,
            2,
        )
    }
}

#[test]
fn v2_bundle_round_trips_and_stays_additive() {
    let fixture = V2Fixture::new(true, true);
    let bytes = fixture.bundle.to_bytes().unwrap();
    let decoded = PreKeyBundle::from_bytes(&bytes).unwrap();
    assert_eq!(decoded, fixture.bundle);
    assert_eq!(decoded.to_bytes().unwrap(), bytes);
    assert!(decoded.is_pqxdh());
    decoded.verify(&SERVER, 2).unwrap();

    // New fields are present at keys 8 and 9, after the unchanged v1 fields.
    let value = cbor::decode(&bytes).unwrap();
    assert_eq!(
        cbor::require_uint(&value, 1).unwrap(),
        PREKEY_BUNDLE_VERSION_V2
    );
    assert!(cbor::get(&value, 8).is_some());
    assert!(cbor::get(&value, 9).is_some());

    // A v1 parser rejects version 2 before it reads any field. This mirrors the
    // shipped v1 `from_value` gate; the new parser deliberately accepts both.
    let v1_gate = |value: &ciborium::value::Value| {
        if cbor::require_uint(value, 1).unwrap() != PREKEY_BUNDLE_VERSION {
            return Err(PreKeyError::UnsupportedVersion);
        }
        Ok(())
    };
    assert!(matches!(
        v1_gate(&value),
        Err(PreKeyError::UnsupportedVersion)
    ));

    // A v1 bundle still encodes exactly the old key set: no keys 8/9.
    let mut v1 = fixture.bundle.clone();
    v1.version = PREKEY_BUNDLE_VERSION;
    v1.pq_signed_prekey = None;
    v1.pq_one_time_prekey = None;
    let v1_value = v1.to_value().unwrap();
    assert!(cbor::get(&v1_value, 8).is_none());
    assert!(cbor::get(&v1_value, 9).is_none());
    let encoded = v1.to_bytes().unwrap();
    assert_eq!(PreKeyBundle::from_bytes(&encoded).unwrap(), v1);
}

#[test]
fn v2_bundle_rejects_missing_or_mixed_pq_material() {
    let fixture = V2Fixture::new(true, true);

    let mut missing = fixture.bundle.clone();
    missing.pq_signed_prekey = None;
    assert!(matches!(
        missing.to_value(),
        Err(PreKeyError::MissingPqPreKey)
    ));

    let mut v1_with_pq = fixture.bundle.clone();
    v1_with_pq.version = PREKEY_BUNDLE_VERSION;
    assert!(matches!(
        v1_with_pq.to_value(),
        Err(PreKeyError::PqPreKeyNotAllowed)
    ));

    // PQ material in a v1 map is an unknown field, not an ignored extension.
    let mut value = fixture.bundle.to_value().unwrap();
    if let ciborium::value::Value::Map(entries) = &mut value {
        entries.retain(|(key, _)| cbor::integer(key) != Some(1));
        entries.push((ciborium::value::Value::Integer(1.into()), cbor::uint(1)));
    }
    assert!(matches!(
        PreKeyBundle::from_value(&value),
        Err(PreKeyError::Cbor(cbor::CborError::UnknownField))
    ));
}

#[test]
fn v2_handshake_works_in_both_directions() {
    let fixture = V2Fixture::new(true, true);
    let initiation = initiate_pqxdh(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();
    assert_eq!(initiation.envelope.header.suite, SUITE_HYBRID);
    assert_eq!(initiation.session.suite(), SUITE_HYBRID);
    let handshake = initiation.envelope.header.handshake.as_ref().unwrap();
    assert_eq!(handshake.pq_prekey_id, Some(PQ_ONE_TIME_PREKEY_ID_FLAG | 2));
    assert_eq!(
        handshake.pq_ciphertext.as_ref().unwrap().len(),
        MLKEM768_CT_LEN
    );

    let mut bob_session = fixture.accept(&initiation.envelope).unwrap();
    let mut alice_session = initiation.session;
    assert_eq!(bob_session.suite(), SUITE_HYBRID);
    assert_eq!(bob_session.session_id(), alice_session.session_id());

    let first = alice_session.encrypt(b"hello bob", 3).unwrap();
    assert_eq!(first.header.suite, SUITE_HYBRID);
    assert_eq!(bob_session.decrypt(&first).unwrap(), b"hello bob");

    let reply = bob_session.encrypt(b"hello alice", 4).unwrap();
    assert_eq!(reply.header.suite, SUITE_HYBRID);
    assert_eq!(alice_session.decrypt(&reply).unwrap(), b"hello alice");
}

#[test]
fn v2_without_any_one_time_prekey_uses_spk_and_pqspk() {
    let fixture = V2Fixture::new(false, false);
    let initiation = initiate_pqxdh(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();
    let handshake = initiation.envelope.header.handshake.as_ref().unwrap();
    assert_eq!(handshake.pq_prekey_id, Some(fixture.pqspk.public.id));
    let mut bob_session = fixture.accept(&initiation.envelope).unwrap();
    let mut alice_session = initiation.session;

    let message = alice_session.encrypt(b"spk-only pqxdh", 3).unwrap();
    assert_eq!(bob_session.decrypt(&message).unwrap(), b"spk-only pqxdh");
    let reply = bob_session.encrypt(b"reply", 4).unwrap();
    assert_eq!(alice_session.decrypt(&reply).unwrap(), b"reply");
}

#[test]
fn pq_one_time_prekey_exhaustion_rejects_instead_of_falling_back() {
    let fixture = V2Fixture::new(true, true);
    let initiation = initiate_pqxdh(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();

    // The responder no longer has the advertised one-time PQ prekey. It must
    // not quietly use the signed PQ prekey instead.
    let error = accept_pqxdh(
        &fixture.bob,
        &fixture.bob_doc,
        &fixture.spk,
        fixture.opk.as_ref(),
        &fixture.pqspk,
        None,
        &initiation.envelope,
        &SERVER,
        2,
    )
    .err()
    .expect("expected an error");
    assert!(matches!(error, SessionError::InvalidHandshake));

    // A different one-time PQ prekey record is also rejected by id.
    let other =
        PqOneTimePreKeyRecord::create(&fixture.bob, PQ_ONE_TIME_PREKEY_ID_FLAG | 99).unwrap();
    let error = accept_pqxdh(
        &fixture.bob,
        &fixture.bob_doc,
        &fixture.spk,
        fixture.opk.as_ref(),
        &fixture.pqspk,
        Some(&other),
        &initiation.envelope,
        &SERVER,
        2,
    )
    .err()
    .expect("expected an error");
    assert!(matches!(error, SessionError::InvalidHandshake));
}

#[test]
fn classical_opk_exhaustion_rejects_instead_of_falling_back() {
    let fixture = V2Fixture::new(true, true);
    let initiation = initiate_pqxdh(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();
    let error = accept_pqxdh(
        &fixture.bob,
        &fixture.bob_doc,
        &fixture.spk,
        None,
        &fixture.pqspk,
        fixture.pqopk.as_ref(),
        &initiation.envelope,
        &SERVER,
        2,
    )
    .err()
    .expect("expected an error");
    assert!(matches!(error, SessionError::InvalidHandshake));
}

#[test]
fn tampered_pq_ciphertext_and_id_are_rejected() {
    let fixture = V2Fixture::new(true, true);
    let initiation = initiate_pqxdh(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();

    let mut tampered_ct = initiation.envelope.clone();
    let handshake = tampered_ct.header.handshake.as_mut().unwrap();
    handshake.pq_ciphertext.as_mut().unwrap()[0] ^= 1;
    // The KEM ciphertext hash is in the transcript, so the responder derives a
    // different session ID before the AEAD check; either failure is a reject.
    assert!(matches!(
        fixture.accept(&tampered_ct),
        Err(SessionError::InvalidHandshake) | Err(SessionError::Authentication)
    ));

    let mut tampered_id = initiation.envelope.clone();
    tampered_id.header.handshake.as_mut().unwrap().pq_prekey_id =
        Some(PQ_ONE_TIME_PREKEY_ID_FLAG | 77);
    assert!(matches!(
        fixture.accept(&tampered_id),
        Err(SessionError::InvalidHandshake)
    ));
}

#[test]
fn tampered_pq_public_key_fails_the_identity_signature() {
    let fixture = V2Fixture::new(true, true);

    let mut tampered_spk = fixture.bundle.clone();
    tampered_spk.pq_signed_prekey.as_mut().unwrap().public[0] ^= 1;
    assert!(matches!(
        tampered_spk.verify(&SERVER, 2),
        Err(PreKeyError::InvalidSignature)
    ));

    let mut tampered_opk = fixture.bundle.clone();
    tampered_opk.pq_one_time_prekey.as_mut().unwrap().public[0] ^= 1;
    assert!(matches!(
        tampered_opk.verify(&SERVER, 2),
        Err(PreKeyError::InvalidSignature)
    ));

    // Substituting the whole KEM key while keeping the original signature is
    // rejected: the signature covers the Syna ID, device, id, KEM key, and
    // lifetime.
    let original_signature = fixture.bundle.pq_signed_prekey.as_ref().unwrap().signature;
    let other = PqSignedPreKeyRecord::create(&fixture.bob, 1, 1, 10_000).unwrap();
    let mut substituted = other.public;
    substituted.signature = original_signature;
    let mut bundle = fixture.bundle.clone();
    bundle.pq_signed_prekey = Some(substituted);
    assert!(matches!(
        bundle.verify(&SERVER, 2),
        Err(PreKeyError::InvalidSignature)
    ));
}

#[test]
fn v1_and_v2_cross_suite_handshakes_are_rejected() {
    let v1 = V1Fixture::new();
    let v1_initiation = v1.initiation();
    let v2 = V2Fixture::new(true, true);
    let v2_initiation = initiate_pqxdh(&v2.alice, &v2.alice_doc, &v2.bundle, &SERVER, 2).unwrap();

    // A v1 responder rejects a v2 init before the v1 key schedule.
    let error = accept(
        &v1.bob,
        &v1.bob_doc,
        &v1.spk,
        None,
        &v2_initiation.envelope,
        &SERVER,
        2,
    )
    .err()
    .expect("expected an error");
    assert!(matches!(error, SessionError::SuiteMismatch));

    // A v2 responder rejects a v1 init.
    let error = v2.accept(&v1_initiation).err().expect("expected an error");
    assert!(matches!(error, SessionError::SuiteMismatch));

    // V1 initiation rejects a v2 bundle outright instead of using its classical
    // fields as a silent fallback.
    assert!(matches!(
        initiate(&v2.alice, &v2.alice_doc, &v2.bundle, &SERVER, 2),
        Err(SessionError::PreKey(PreKeyError::UnsupportedVersion))
    ));
}

#[test]
fn established_sessions_are_bound_to_their_suite() {
    let fixture = V2Fixture::new(true, true);
    let initiation = initiate_pqxdh(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();
    let mut bob_session = fixture.accept(&initiation.envelope).unwrap();
    let mut alice_session = initiation.session;

    let mut downgraded = alice_session.encrypt(b"downgrade target", 3).unwrap();
    downgraded.header.suite = SUITE_CLASSIC;
    assert!(matches!(
        bob_session.decrypt(&downgraded),
        Err(SessionError::SuiteMismatch)
    ));

    // Session state round-trips the suite, and a v2 state is not accepted as a
    // v1 state (no field defaulting to classic).
    let state = bob_session.to_state_bytes().unwrap();
    let value = cbor::decode(&state).unwrap();
    assert_eq!(
        cbor::require_uint(&value, 17).unwrap(),
        u64::from(SUITE_HYBRID)
    );
    let mut restored = Session::from_state_bytes(&state).unwrap();
    assert_eq!(restored.suite(), SUITE_HYBRID);
    let message = alice_session.encrypt(b"after restore", 4).unwrap();
    assert_eq!(restored.decrypt(&message).unwrap(), b"after restore");
}

#[test]
fn no_silent_fallback_without_pqxdh_capability() {
    let fixture = V2Fixture::new(true, true);
    let peer_without_pqxdh = Capabilities::none().with(CAPABILITY_PQ_TLS);
    assert!(matches!(
        initiate_negotiated(
            &fixture.alice,
            &fixture.alice_doc,
            &fixture.bundle,
            &SERVER,
            2,
            peer_without_pqxdh,
            false,
        ),
        Err(SessionError::PqxdhNotNegotiated)
    ));

    let peer_with_pqxdh = Capabilities::none().with(CAPABILITY_PQXDH);
    let negotiated = initiate_negotiated(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
        peer_with_pqxdh,
        false,
    )
    .unwrap();
    assert_eq!(negotiated.session.suite(), SUITE_HYBRID);

    // An explicit legacy override is the only way to use suite 1 with a v2
    // bundle, and it is visible in the returned session.
    let legacy = initiate_negotiated(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
        peer_without_pqxdh,
        true,
    )
    .unwrap();
    assert_eq!(legacy.session.suite(), SUITE_CLASSIC);
}

#[test]
fn a_v2_session_rejects_a_replacement_v1_init() {
    let fixture = V2Fixture::new(true, true);
    let initiation = initiate_pqxdh(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();
    let existing = fixture.accept(&initiation.envelope).unwrap();

    let v1_initiation = v1_initiation_to(&fixture.bob, &fixture.bob_doc, &fixture.spk);
    assert!(matches!(
        accept_replacing(
            &fixture.bob,
            &fixture.bob_doc,
            &fixture.spk,
            fixture.opk.as_ref(),
            &v1_initiation,
            &SERVER,
            3,
            &existing,
            true,
        ),
        Err(SessionError::SuiteMismatch)
    ));
}

#[test]
fn pq_signed_prekey_rotation_does_not_revive_the_old_id() {
    let fixture = V2Fixture::new(false, false);
    let rotated = PqSignedPreKeyRecord::create(&fixture.bob, 2, 1, 10_000).unwrap();
    assert_ne!(rotated.public.id, fixture.pqspk.public.id);

    let initiation = initiate_pqxdh(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();
    // The old init names id 1; the responder only has the rotated id 2.
    let error = accept_pqxdh(
        &fixture.bob,
        &fixture.bob_doc,
        &fixture.spk,
        None,
        &rotated,
        None,
        &initiation.envelope,
        &SERVER,
        2,
    )
    .err()
    .expect("expected an error");
    assert!(matches!(error, SessionError::InvalidHandshake));
}

#[test]
fn envelope_header_validation_binds_suite_and_pq_fields() {
    use syna_core::envelope::{Header, RatchetHeader};
    use syna_core::{MessageId, SynaId};

    let base = Header {
        version: ENVELOPE_VERSION,
        kind: EnvelopeType::Init,
        suite: SUITE_HYBRID,
        sender: SynaId::from_bytes([1_u8; 16]),
        sender_device: 0,
        recipient: SynaId::from_bytes([2_u8; 16]),
        recipient_device: 0,
        message_id: MessageId::from_bytes([3_u8; 16]),
        timestamp: 1,
        group_id: None,
        group_epoch: None,
        membership_hash: None,
        session_id: Some([4_u8; 16]),
        ratchet: None,
        handshake: Some(HandshakeHeader {
            identity_doc: vec![1, 2, 3],
            ephemeral_public: [5_u8; 32],
            signed_prekey_id: 1,
            one_time_prekey_id: None,
            init_nonce: [6_u8; 32],
            ratchet_public: [7_u8; 32],
            pq_prekey_id: Some(1),
            pq_ciphertext: Some(vec![0_u8; MLKEM768_CT_LEN]),
            rekey: false,
        }),
    };
    base.validate().unwrap();

    // Suite 2 without the PQ ciphertext is not a valid init.
    let mut missing = base.clone();
    missing.handshake.as_mut().unwrap().pq_ciphertext = None;
    assert!(missing.validate().is_err());

    // Suite 1 must not carry PQ fields.
    let mut classic_with_pq = base.clone();
    classic_with_pq.suite = SUITE_CLASSIC;
    assert!(classic_with_pq.validate().is_err());

    // A wrong-length ciphertext is rejected at parse/validation time.
    let mut short = base.clone();
    short.handshake.as_mut().unwrap().pq_ciphertext = Some(vec![0_u8; 10]);
    assert!(short.validate().is_err());

    // Suite 3 stays reserved.
    let mut reserved = base.clone();
    reserved.suite = 3;
    assert!(reserved.validate().is_err());

    // Ratchet envelopes carry a suite but never handshake/PQ fields.
    let ratchet = Header {
        kind: EnvelopeType::Ratchet,
        suite: SUITE_HYBRID,
        handshake: None,
        ratchet: Some(RatchetHeader {
            dh_public: [8_u8; 32],
            previous_chain_length: 0,
            message_number: 0,
        }),
        ..base
    };
    ratchet.validate().unwrap();
}

struct V1Fixture {
    bob: Identity,
    bob_doc: IdentityDoc,
    spk: SignedPreKeyRecord,
}

impl V1Fixture {
    fn new() -> Self {
        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let spk = SignedPreKeyRecord::create(&bob, 1, 1, 10_000).unwrap();
        Self { bob, bob_doc, spk }
    }

    fn initiation(&self) -> Envelope {
        v1_initiation_to(&self.bob, &self.bob_doc, &self.spk)
    }
}

fn v1_initiation_to(bob: &Identity, bob_doc: &IdentityDoc, spk: &SignedPreKeyRecord) -> Envelope {
    let alice = Identity::generate().unwrap();
    let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
    let bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: bob.syna_id(),
        device_id: 0,
        identity_doc: bob_doc.to_bytes().unwrap(),
        signed_prekey: spk.public.clone(),
        one_time_prekey: None,
        server_id: SERVER,
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    initiate(&alice, &alice_doc, &bundle, &SERVER, 2)
        .unwrap()
        .envelope
}
