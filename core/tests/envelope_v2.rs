//! Envelope v2 (recipient-wrapped header, MET-13) integration tests.
//!
//! These cover the capability gate, the two-way ratchet through a v2 envelope,
//! routing/wrapping/body tampering, wrong-recipient rejection, the v1/v2
//! matrix, the v2-as-v1 re-encode boundary, size classes, and session-state
//! round trips. No default path changes: v1 tests live in `wire_vectors.rs` and
//! the session tests.

use syna_core::capability::{CAPABILITY_HEADER_CONFIDENTIALITY, Capabilities};
use syna_core::envelope::{Envelope, EnvelopeError, EnvelopeV2, Routing};
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::padding::PAD_BUCKETS;
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::session::{
    Session, SessionError, accept, accept_envelope_v2, initiate, initiate_envelope_v2,
};

const SERVER: [u8; 16] = [9_u8; 16];

struct Bob {
    identity: Identity,
    doc: IdentityDoc,
    spk: SignedPreKeyRecord,
    opk: OneTimePreKeyRecord,
}

struct Fixture {
    alice: Identity,
    alice_doc: IdentityDoc,
    bob: Bob,
    bundle: PreKeyBundle,
}

fn fixture() -> Fixture {
    let alice = Identity::generate().unwrap();
    let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
    let bob_identity = Identity::generate().unwrap();
    let bob_doc = bob_identity.document("Bob", None, 0, 1).unwrap();
    let spk = SignedPreKeyRecord::create(&bob_identity, 1, 1, 10_000).unwrap();
    let opk = OneTimePreKeyRecord::create(&bob_identity, 2).unwrap();
    let bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: bob_identity.syna_id(),
        device_id: 0,
        identity_doc: bob_doc.to_bytes().unwrap(),
        signed_prekey: spk.public.clone(),
        one_time_prekey: Some(opk.public.clone()),
        server_id: SERVER,
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    Fixture {
        alice,
        alice_doc,
        bob: Bob {
            identity: bob_identity,
            doc: bob_doc,
            spk,
            opk,
        },
        bundle,
    }
}

fn caps() -> Capabilities {
    Capabilities::none().with(CAPABILITY_HEADER_CONFIDENTIALITY)
}

fn v2_pair(fixture: &Fixture) -> (Session, Session, EnvelopeV2) {
    let initiation = initiate_envelope_v2(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
        caps(),
        60_000,
    )
    .unwrap();
    assert!(initiation.session.header_confidentiality());
    let responder = accept_envelope_v2(
        &fixture.bob.identity,
        &fixture.bob.doc,
        &fixture.bob.spk,
        Some(&fixture.bob.opk),
        None,
        None,
        &initiation.envelope,
        &SERVER,
        2,
        caps(),
    )
    .unwrap();
    assert!(responder.header_confidentiality());
    (initiation.session, responder, initiation.envelope)
}

fn v1_pair(fixture: &Fixture) -> (Session, Session) {
    let initiation = initiate(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();
    let responder = accept(
        &fixture.bob.identity,
        &fixture.bob.doc,
        &fixture.bob.spk,
        Some(&fixture.bob.opk),
        &initiation.envelope,
        &SERVER,
        2,
    )
    .unwrap();
    (initiation.session, responder)
}

#[test]
fn v2_init_and_two_way_ratchet() {
    let fixture = fixture();
    let (mut alice, mut bob, init) = v2_pair(&fixture);

    assert_eq!(init.routing.mailbox, fixture.bob.identity.syna_id());
    assert_eq!(init.routing.expires_at, 60_000);
    assert_eq!(init.routing.size_class, 512);
    assert_eq!(
        EnvelopeV2::from_bytes(&init.to_bytes().unwrap()).unwrap(),
        init
    );
    assert_eq!(init.open(&fixture.bob.identity).unwrap().kind as u8, 1);

    let first = alice.encrypt_envelope_v2(b"hello bob", 3, 0).unwrap();
    assert_eq!(
        bob.decrypt_envelope_v2(&fixture.bob.identity, &first)
            .unwrap(),
        b"hello bob"
    );

    let reply = bob.encrypt_envelope_v2(b"hello alice", 4, 0).unwrap();
    assert_eq!(
        alice.decrypt_envelope_v2(&fixture.alice, &reply).unwrap(),
        b"hello alice"
    );

    let next = alice.encrypt_envelope_v2(b"second", 5, 0).unwrap();
    assert_eq!(
        bob.decrypt_envelope_v2(&fixture.bob.identity, &next)
            .unwrap(),
        b"second"
    );
}

#[test]
fn capability_gate_blocks_both_sides() {
    let fixture = fixture();
    assert!(matches!(
        initiate_envelope_v2(
            &fixture.alice,
            &fixture.alice_doc,
            &fixture.bundle,
            &SERVER,
            2,
            Capabilities::none(),
            0,
        ),
        Err(SessionError::HeaderConfidentialityNotNegotiated)
    ));

    let (_, _, init) = v2_pair(&fixture);
    assert!(matches!(
        accept_envelope_v2(
            &fixture.bob.identity,
            &fixture.bob.doc,
            &fixture.bob.spk,
            Some(&fixture.bob.opk),
            None,
            None,
            &init,
            &SERVER,
            2,
            Capabilities::none(),
        ),
        Err(SessionError::HeaderConfidentialityNotNegotiated)
    ));
}

#[test]
fn v1_and_v2_sessions_reject_each_others_envelopes() {
    let fixture = fixture();
    let (mut alice_v1, _bob_v1) = v1_pair(&fixture);
    let (mut alice_v2, _bob_v2, _init) = v2_pair(&fixture);

    let v1_envelope = alice_v1.encrypt(b"legacy", 3).unwrap();
    let v2_envelope = alice_v2.encrypt_envelope_v2(b"sealed", 3, 0).unwrap();

    assert!(matches!(
        alice_v2.encrypt(b"must not downgrade", 4),
        Err(SessionError::EnvelopeVersionMismatch)
    ));
    assert!(matches!(
        alice_v1.encrypt_envelope_v2(b"must not upgrade", 4, 0),
        Err(SessionError::EnvelopeVersionMismatch)
    ));
    assert!(matches!(
        alice_v1.decrypt_envelope_v2(&fixture.alice, &v2_envelope),
        Err(SessionError::EnvelopeVersionMismatch)
    ));
    assert!(matches!(
        alice_v2.decrypt(&v1_envelope),
        Err(SessionError::EnvelopeVersionMismatch)
    ));
}

#[test]
fn v2_is_not_parseable_as_v1_or_vice_versa() {
    let fixture = fixture();
    let (mut alice_v1, _) = v1_pair(&fixture);
    let (mut alice_v2, _, init) = v2_pair(&fixture);
    let v1_envelope = alice_v1.encrypt(b"legacy", 3).unwrap();
    let v2_envelope = alice_v2.encrypt_envelope_v2(b"sealed", 3, 0).unwrap();

    let v1_bytes = v1_envelope.to_bytes().unwrap();
    let v2_bytes = v2_envelope.to_bytes().unwrap();
    assert!(Envelope::from_bytes(&v2_bytes).is_err());
    assert!(EnvelopeV2::from_bytes(&v1_bytes).is_err());
    assert!(Envelope::from_value(&v2_envelope.to_value().unwrap()).is_err());
    assert!(EnvelopeV2::from_value(&v1_envelope.to_value().unwrap()).is_err());

    // The SESSION_INIT has the same boundary.
    let init_bytes = init.to_bytes().unwrap();
    assert!(Envelope::from_bytes(&init_bytes).is_err());
    let v1_init = initiate(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap()
    .envelope
    .to_bytes()
    .unwrap();
    assert!(EnvelopeV2::from_bytes(&v1_init).is_err());
}

#[test]
fn v1_init_never_establishes_a_v2_session() {
    let fixture = fixture();
    let initiation = initiate(
        &fixture.alice,
        &fixture.alice_doc,
        &fixture.bundle,
        &SERVER,
        2,
    )
    .unwrap();
    let responder = accept(
        &fixture.bob.identity,
        &fixture.bob.doc,
        &fixture.bob.spk,
        Some(&fixture.bob.opk),
        &initiation.envelope,
        &SERVER,
        2,
    )
    .unwrap();
    assert!(!responder.header_confidentiality());
    assert!(responder.peer_dh_public().is_none());
}

#[test]
fn tampered_routing_is_rejected() {
    let fixture = fixture();
    let (mut alice, _bob, _) = v2_pair(&fixture);
    let envelope = alice.encrypt_envelope_v2(b"secret", 3, 0).unwrap();

    let tampers: [fn(&mut Routing); 3] = [
        |routing: &mut Routing| routing.expires_at += 1,
        |routing: &mut Routing| {
            routing.message_id = syna_core::MessageId::from_bytes([0x77; 16]);
        },
        |routing: &mut Routing| {
            routing.mailbox = syna_core::SynaId::from_bytes([0x77; 16]);
        },
    ];
    for tamper in tampers {
        let mut changed = envelope.clone();
        tamper(&mut changed.routing);
        let bytes = changed.to_bytes().unwrap();
        let reparsed = EnvelopeV2::from_bytes(&bytes).unwrap();
        assert!(
            reparsed.open(&fixture.bob.identity).is_err(),
            "routing change must fail header authentication"
        );
    }

    let mut wrong_class = envelope.clone();
    wrong_class.routing.size_class = 1_024;
    assert!(matches!(
        EnvelopeV2::from_value(&wrong_class.to_value().unwrap()),
        Err(EnvelopeError::SizeClassMismatch)
    ));
}

#[test]
fn tampered_wrapped_header_and_ciphertext_are_rejected() {
    let fixture = fixture();
    let (mut alice, mut bob, _) = v2_pair(&fixture);
    let envelope = alice.encrypt_envelope_v2(b"secret", 3, 0).unwrap();

    let mut bad_nonce = envelope.clone();
    bad_nonce.wrapped.nonce[0] ^= 1;
    assert!(bad_nonce.open(&fixture.bob.identity).is_err());

    let mut bad_ephemeral = envelope.clone();
    bad_ephemeral.wrapped.ephemeral_public[0] ^= 1;
    assert!(bad_ephemeral.open(&fixture.bob.identity).is_err());

    let mut bad_wrapped = envelope.clone();
    bad_wrapped.wrapped.ciphertext_and_tag[0] ^= 1;
    assert!(bad_wrapped.open(&fixture.bob.identity).is_err());

    let mut bad_ciphertext = envelope.clone();
    bad_ciphertext.ciphertext[0] ^= 1;
    assert!(matches!(
        bob.decrypt_envelope_v2(&fixture.bob.identity, &bad_ciphertext),
        Err(SessionError::Authentication)
    ));
}

#[test]
fn wrong_recipient_key_is_rejected() {
    let fixture = fixture();
    let (mut alice, _bob, _) = v2_pair(&fixture);
    let envelope = alice.encrypt_envelope_v2(b"secret", 3, 0).unwrap();
    let mallory = Identity::generate().unwrap();
    assert!(matches!(
        envelope.open(&mallory),
        Err(EnvelopeError::Crypto(_))
    ));
}

#[test]
fn size_class_is_the_protocol_bucket() {
    let fixture = fixture();
    let (mut alice, mut bob, _) = v2_pair(&fixture);
    let mut timestamp = 3_u64;
    for payload_len in [0usize, 400, 492, 493, 900, 1_004, 1_005, 20_000] {
        let payload = vec![0x5a; payload_len];
        let envelope = alice.encrypt_envelope_v2(&payload, timestamp, 0).unwrap();
        timestamp += 1;
        let bucket = PAD_BUCKETS
            .iter()
            .copied()
            .find(|bucket| *bucket >= envelope.ciphertext.len())
            .expect("ciphertext fits a bucket");
        assert_eq!(envelope.routing.size_class, bucket as u64);
        assert_eq!(
            bob.decrypt_envelope_v2(&fixture.bob.identity, &envelope)
                .unwrap(),
            payload
        );
    }
}

#[test]
fn session_state_round_trip_preserves_v2_mode() {
    let fixture = fixture();
    let (mut alice, bob, _) = v2_pair(&fixture);
    let first = alice.encrypt_envelope_v2(b"before restart", 3, 0).unwrap();

    let alice_state = alice.to_state_bytes().unwrap();
    let bob_state = bob.to_state_bytes().unwrap();
    drop(alice);
    drop(bob);
    let mut alice = Session::from_state_bytes(&alice_state).unwrap();
    let mut bob = Session::from_state_bytes(&bob_state).unwrap();
    assert!(alice.header_confidentiality());
    assert!(bob.header_confidentiality());
    assert_eq!(
        alice.peer_dh_public(),
        Some(fixture.bob.identity.dh_public())
    );
    assert_eq!(bob.peer_dh_public(), Some(fixture.alice.dh_public()));

    assert_eq!(
        bob.decrypt_envelope_v2(&fixture.bob.identity, &first)
            .unwrap(),
        b"before restart"
    );
    let reply = bob.encrypt_envelope_v2(b"after restart", 4, 0).unwrap();
    assert_eq!(
        alice.decrypt_envelope_v2(&fixture.alice, &reply).unwrap(),
        b"after restart"
    );
}

/// MET-13 size re-measurement: the v2 wrapper adds a fixed overhead to the
/// shared ciphertext bucket for a given envelope kind. Run with `--nocapture`
/// to print the operator table.
#[test]
fn padding_report_v2() {
    use syna_core::crypto::TAG_LEN;
    use syna_core::padding::PAD_LEN_BYTES;

    let fixture = fixture();
    let (mut alice, mut bob, initiation) = v2_pair(&fixture);
    let (mut alice_v1, mut bob_v1) = v1_pair(&fixture);
    let mut timestamp = 100_u64;
    let mut overheads = Vec::new();
    let mut v1_sizes = Vec::new();
    for bucket in PAD_BUCKETS {
        let payload = vec![0x5a_u8; bucket - TAG_LEN - PAD_LEN_BYTES];
        let envelope = alice.encrypt_envelope_v2(&payload, timestamp, 0).unwrap();
        timestamp += 1;
        let wire = envelope.to_bytes().unwrap();
        assert_eq!(envelope.ciphertext.len(), bucket);
        let overhead = wire.len() - bucket;
        println!(
            "v2 bucket {bucket:>8} B: wire {:>8} B (overhead {overhead} B)",
            wire.len()
        );
        overheads.push(overhead);
        assert_eq!(
            bob.decrypt_envelope_v2(&fixture.bob.identity, &envelope)
                .unwrap(),
            payload
        );

        let v1 = alice_v1.encrypt(&payload, timestamp).unwrap();
        timestamp += 1;
        let v1_wire = v1.to_bytes().unwrap();
        assert_eq!(v1.ciphertext.len(), bucket);
        println!(
            "v1 bucket {bucket:>8} B: wire {:>8} B (overhead {} B)",
            v1_wire.len(),
            v1_wire.len() - bucket
        );
        v1_sizes.push(v1_wire.len());
        assert_eq!(bob_v1.decrypt(&v1).unwrap(), payload);
    }
    // The ratchet header is one fixed 64-byte class, so the wrapper overhead is
    // constant except for one CBOR width step at 65,536 (size_class needs four
    // bytes from there on). Only the bucket boundaries shift.
    assert!(
        overheads
            .iter()
            .all(|overhead| *overhead == overheads[0] || *overhead == overheads[0] + 4),
        "unexpected v2 overhead: {overheads:?}"
    );
    assert_eq!(
        overheads[..7]
            .iter()
            .copied()
            .collect::<std::collections::BTreeSet<_>>(),
        [311].into_iter().collect::<std::collections::BTreeSet<_>>()
    );
    assert_eq!(
        overheads[7..]
            .iter()
            .copied()
            .collect::<std::collections::BTreeSet<_>>(),
        [315].into_iter().collect::<std::collections::BTreeSet<_>>()
    );
    let v1_overheads: Vec<_> = v1_sizes
        .iter()
        .zip(PAD_BUCKETS)
        .map(|(wire, bucket)| wire - bucket)
        .collect();
    assert!(
        v1_overheads
            .iter()
            .all(|overhead| *overhead == 143 || *overhead == 145),
        "unexpected v1 overhead: {v1_overheads:?}"
    );

    // A SESSION_INIT header is larger but still a fixed class; report it so
    // the documented residual (init vs ratchet class) is measured.
    let init_wire = initiation.to_bytes().unwrap();
    println!(
        "v2 SESSION_INIT: wire {} B, ciphertext {} B, wrapper {} B",
        init_wire.len(),
        initiation.ciphertext.len(),
        init_wire.len() - initiation.ciphertext.len()
    );
    assert!(init_wire.len() - initiation.ciphertext.len() > overheads[0]);
}
