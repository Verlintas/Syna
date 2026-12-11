//! Regression tests for ratchet transactionality and prepared encryptions.

use syna_core::cbor;
use syna_core::crypto::X25519KeyPair;
use syna_core::envelope::Envelope;
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::session::{
    MAX_USED_RATCHET_PUBS, Session, SessionError, accept, accept_replacing, initiate,
};

const SERVER: [u8; 16] = [9_u8; 16];

fn used_ratchet_pub_count(state: &[u8]) -> usize {
    let value = cbor::decode(state).unwrap();
    if cbor::get(&value, 15).is_none() {
        return 0;
    }
    cbor::require_array(&value, 15).unwrap().len()
}

fn session_pair() -> (Session, Session) {
    let alice = Identity::generate().unwrap();
    let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
    let bob = Identity::generate().unwrap();
    let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
    let spk = SignedPreKeyRecord::create(&bob, 1, 1, 10_000).unwrap();
    let opk = OneTimePreKeyRecord::create(&bob, 2).unwrap();
    let bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: bob.syna_id(),
        device_id: 0,
        identity_doc: bob_doc.to_bytes().unwrap(),
        signed_prekey: spk.public.clone(),
        one_time_prekey: Some(opk.public.clone()),
        server_id: SERVER,
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
    let bob_session = accept(
        &bob,
        &bob_doc,
        &spk,
        Some(&opk),
        &initiation.envelope,
        &SERVER,
        2,
    )
    .unwrap();
    (initiation.session, bob_session)
}

struct InitFixture {
    alice: Identity,
    alice_doc: IdentityDoc,
    bob: Identity,
    bob_doc: IdentityDoc,
    signed_prekey: SignedPreKeyRecord,
    bundle: PreKeyBundle,
}

impl InitFixture {
    fn new() -> Self {
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let signed_prekey = SignedPreKeyRecord::create(&bob, 7, 1, 10_000).unwrap();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: bob.syna_id(),
            device_id: 0,
            identity_doc: bob_doc.to_bytes().unwrap(),
            signed_prekey: signed_prekey.public.clone(),
            one_time_prekey: None,
            server_id: SERVER,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        Self {
            alice,
            alice_doc,
            bob,
            bob_doc,
            signed_prekey,
            bundle,
        }
    }

    fn initiation_at(&self, timestamp: u64) -> Envelope {
        initiate(
            &self.alice,
            &self.alice_doc,
            &self.bundle,
            &SERVER,
            timestamp,
        )
        .unwrap()
        .envelope
    }

    fn accept(&self, initiation: &Envelope, timestamp: u64) -> Result<Session, SessionError> {
        accept(
            &self.bob,
            &self.bob_doc,
            &self.signed_prekey,
            None,
            initiation,
            &SERVER,
            timestamp,
        )
    }

    fn replace(
        &self,
        initiation: &Envelope,
        existing: &Session,
        allow_reset: bool,
        timestamp: u64,
    ) -> Result<Session, SessionError> {
        accept_replacing(
            &self.bob,
            &self.bob_doc,
            &self.signed_prekey,
            None,
            initiation,
            &SERVER,
            timestamp,
            existing,
            allow_reset,
        )
    }
}

fn tamper_with_new_ratchet(envelope: &mut Envelope) {
    let forged_ratchet = X25519KeyPair::generate().unwrap().public_bytes();
    envelope
        .header
        .ratchet
        .as_mut()
        .expect("ratchet header")
        .dh_public = forged_ratchet;
    envelope.ciphertext[0] ^= 1;
}

#[test]
fn spk_only_session_binds_the_responder_identity_dh() {
    let alice = Identity::generate().unwrap();
    let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
    let bob = Identity::generate().unwrap();
    let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
    let spk = SignedPreKeyRecord::create(&bob, 9, 1, 10_000).unwrap();

    // An attacker keeps Bob's signing key, Syna ID, and signed prekey but
    // substitutes a different identity DH public key in the bundle document.
    let mut altered_doc = bob_doc.clone();
    altered_doc.dh_public = X25519KeyPair::generate().unwrap().public_bytes();
    altered_doc.signature = bob.sign_domain("identity-doc", &altered_doc.unsigned_bytes().unwrap());
    let altered_bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: bob.syna_id(),
        device_id: 0,
        identity_doc: altered_doc.to_bytes().unwrap(),
        signed_prekey: spk.public.clone(),
        one_time_prekey: None,
        server_id: SERVER,
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    let initiation = initiate(&alice, &alice_doc, &altered_bundle, &SERVER, 2).unwrap();
    // The real responder identity DH was mixed into the SPK-only session, so
    // the substituted document cannot produce the same session.
    assert!(matches!(
        accept(&bob, &bob_doc, &spk, None, &initiation.envelope, &SERVER, 2),
        Err(SessionError::InvalidHandshake | SessionError::Authentication)
    ));

    // Control: the genuine identity document produces a matching session.
    let control_bundle = PreKeyBundle {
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
    let mut control = initiate(&alice, &alice_doc, &control_bundle, &SERVER, 4).unwrap();
    let mut control_session =
        accept(&bob, &bob_doc, &spk, None, &control.envelope, &SERVER, 4).unwrap();
    let message = control.session.encrypt(b"identity bound", 5).unwrap();
    assert_eq!(
        control_session.decrypt(&message).unwrap(),
        b"identity bound"
    );
}

#[test]
fn tampered_ciphertext_leaves_session_usable() {
    let (mut alice, mut bob) = session_pair();

    let first = alice.encrypt(b"first", 3).unwrap();
    assert_eq!(bob.decrypt(&first).unwrap(), b"first");

    // Ensure both sides have a send ratchet key so the forged header is
    // processed through the DH ratchet before authentication fails.
    let reply = bob.encrypt(b"reply", 4).unwrap();
    assert_eq!(alice.decrypt(&reply).unwrap(), b"reply");

    let second = alice.encrypt(b"second", 5).unwrap();
    let mut forged = second.clone();
    tamper_with_new_ratchet(&mut forged);
    assert!(matches!(
        bob.decrypt(&forged),
        Err(SessionError::Authentication)
    ));

    assert_eq!(bob.decrypt(&second).unwrap(), b"second");
    let third = alice.encrypt(b"third", 6).unwrap();
    assert_eq!(bob.decrypt(&third).unwrap(), b"third");
}

#[test]
fn forged_ratchet_header_does_not_advance_state() {
    let (mut alice, mut bob) = session_pair();

    let first = alice.encrypt(b"first", 3).unwrap();
    assert_eq!(bob.decrypt(&first).unwrap(), b"first");
    let reply = bob.encrypt(b"reply", 4).unwrap();
    assert_eq!(alice.decrypt(&reply).unwrap(), b"reply");
    let state_before = bob.to_state_bytes().unwrap();

    let second = alice.encrypt(b"second", 5).unwrap();
    let mut forged = second.clone();
    tamper_with_new_ratchet(&mut forged);
    assert!(bob.decrypt(&forged).is_err());

    assert_eq!(bob.to_state_bytes().unwrap(), state_before);
    assert_eq!(bob.decrypt(&second).unwrap(), b"second");
}

#[test]
fn replayed_message_does_not_consume_skipped_key() {
    let (mut alice, mut bob) = session_pair();

    let first = alice.encrypt(b"one", 3).unwrap();
    let second = alice.encrypt(b"two", 4).unwrap();
    let third = alice.encrypt(b"three", 5).unwrap();

    // Receiving the third message first caches keys for the first two.
    assert_eq!(bob.decrypt(&third).unwrap(), b"three");

    // A replayed/tampered copy of a skipped message must not consume its key.
    let mut replayed = first.clone();
    replayed.ciphertext[0] ^= 1;
    assert!(bob.decrypt(&replayed).is_err());

    assert_eq!(bob.decrypt(&first).unwrap(), b"one");
    assert_eq!(bob.decrypt(&second).unwrap(), b"two");
}

#[test]
fn pending_encryption_state_restores_session() {
    let (mut alice, mut bob) = session_pair();

    let pending = alice.prepare_encrypt(b"hello", 3).unwrap();
    assert_eq!(
        pending.envelope.header.ratchet.unwrap().message_number,
        0,
        "first prepared message should use the first chain step"
    );
    assert!(!pending.next_state.is_empty());

    let mut restored = Session::from_state_bytes(&pending.next_state).unwrap();
    assert_eq!(bob.decrypt(&pending.envelope).unwrap(), b"hello");

    let next = restored.prepare_encrypt(b"next", 4).unwrap();
    assert_eq!(
        next.envelope.header.ratchet.unwrap().message_number,
        1,
        "the restored session should continue the sending chain"
    );
    assert_eq!(bob.decrypt(&next.envelope).unwrap(), b"next");
}

#[test]
fn pending_encryption_persists_generated_ratchet_key() {
    let (mut alice, mut bob) = session_pair();

    // The responder has no sending ratchet yet, so preparing this message
    // generates one that must be captured in `next_state`.
    let pending = bob.prepare_encrypt(b"hi", 3).unwrap();
    let ratchet_public = pending.envelope.header.ratchet.unwrap().dh_public;
    let mut restored = Session::from_state_bytes(&pending.next_state).unwrap();

    assert_eq!(alice.decrypt(&pending.envelope).unwrap(), b"hi");

    let next = restored.prepare_encrypt(b"again", 4).unwrap();
    assert_eq!(
        next.envelope.header.ratchet.unwrap().dh_public,
        ratchet_public
    );
    assert_eq!(alice.decrypt(&next.envelope).unwrap(), b"again");
}

#[test]
fn pending_group_encryption_restores_session() {
    let (mut alice, mut bob) = session_pair();
    let group_id = [0x44_u8; 16];
    let membership_hash = [0x55_u8; 32];

    let pending = alice
        .prepare_encrypt_group(b"group", group_id, 3, membership_hash, 3)
        .unwrap();
    assert_eq!(pending.envelope.header.group_id, Some(group_id));
    assert_eq!(pending.envelope.header.group_epoch, Some(3));
    assert_eq!(
        pending.envelope.header.membership_hash,
        Some(membership_hash)
    );

    let mut restored = Session::from_state_bytes(&pending.next_state).unwrap();
    assert_eq!(bob.decrypt(&pending.envelope).unwrap(), b"group");

    let next = restored
        .prepare_encrypt_group(b"more", group_id, 3, membership_hash, 4)
        .unwrap();
    assert_eq!(next.envelope.header.group_id, Some(group_id));
    assert_eq!(bob.decrypt(&next.envelope).unwrap(), b"more");
}

#[test]
fn successive_prepare_encrypt_calls_advance_state() {
    let (mut alice, mut bob) = session_pair();

    let first = alice.prepare_encrypt(b"same", 3).unwrap();
    let second = alice.prepare_encrypt(b"same", 4).unwrap();

    assert_eq!(first.envelope.header.ratchet.unwrap().message_number, 0);
    assert_eq!(second.envelope.header.ratchet.unwrap().message_number, 1);
    assert_ne!(first.envelope.ciphertext, second.envelope.ciphertext);
    assert_ne!(first.next_state, second.next_state);

    assert_eq!(bob.decrypt(&first.envelope).unwrap(), b"same");
    assert_eq!(bob.decrypt(&second.envelope).unwrap(), b"same");
}

#[test]
fn delayed_message_before_ratchet_still_decrypts() {
    let (mut alice, mut bob) = session_pair();

    // Alice sends on the initial chain, but delivery is delayed.
    let delayed = alice.encrypt(b"old chain", 3).unwrap();
    let old_ratchet = delayed.header.ratchet.unwrap().dh_public;

    // Bob replies without receiving the delayed message. Receiving that reply
    // makes Alice start a new sending chain.
    let reply = bob.encrypt(b"reply", 4).unwrap();
    assert_eq!(alice.decrypt(&reply).unwrap(), b"reply");

    let new_chain = alice.encrypt(b"new chain", 5).unwrap();
    let new_header = new_chain.header.ratchet.unwrap();
    assert_ne!(new_header.dh_public, old_ratchet);
    assert_eq!(
        new_header.previous_chain_length, 1,
        "the new chain must advertise the old chain length"
    );

    // The new-chain message arrives first and switches Bob's receiving chain.
    assert_eq!(bob.decrypt(&new_chain).unwrap(), b"new chain");
    // The delayed old-chain message must decrypt from the cached skip key.
    assert_eq!(bob.decrypt(&delayed).unwrap(), b"old chain");
}

#[test]
fn replayed_old_ratchet_public_does_not_step_again() {
    let (mut alice, mut bob) = session_pair();

    let delayed = alice.encrypt(b"old", 3).unwrap();
    let old_ratchet = delayed.header.ratchet.unwrap().dh_public;

    let reply = bob.encrypt(b"reply", 4).unwrap();
    assert_eq!(alice.decrypt(&reply).unwrap(), b"reply");

    let current = alice.encrypt(b"current", 5).unwrap();
    let current_ratchet = current.header.ratchet.unwrap().dh_public;
    assert_ne!(current_ratchet, old_ratchet);
    assert_eq!(bob.decrypt(&current).unwrap(), b"current");

    // A delayed old-chain message is still allowed once via its skipped key.
    assert_eq!(bob.decrypt(&delayed).unwrap(), b"old");

    let state_before = bob.to_state_bytes().unwrap();
    // Replaying the now-consumed old-chain message must not perform DH again,
    // and must leave even the skipped-key cache untouched.
    assert!(matches!(
        bob.decrypt(&delayed),
        Err(SessionError::ReplayWindow)
    ));
    assert_eq!(bob.to_state_bytes().unwrap(), state_before);

    // Reusing the old ratchet public on a tampered current-chain message also
    // fails without advancing or poisoning the session.
    let next = alice.encrypt(b"next", 6).unwrap();
    assert_eq!(next.header.ratchet.unwrap().dh_public, current_ratchet);
    let mut forged = next.clone();
    forged.header.ratchet.as_mut().unwrap().dh_public = old_ratchet;
    forged.ciphertext[0] ^= 1;
    assert!(bob.decrypt(&forged).is_err());
    assert_eq!(bob.to_state_bytes().unwrap(), state_before);

    assert_eq!(bob.decrypt(&next).unwrap(), b"next");
    let after = alice.encrypt(b"after", 7).unwrap();
    assert_eq!(bob.decrypt(&after).unwrap(), b"after");
}

#[test]
fn replayed_init_cannot_replace_an_advanced_session() {
    let fixture = InitFixture::new();
    let initiation = fixture.initiation_at(100);
    let mut session = fixture.accept(&initiation, 100).unwrap();
    let session_id = session.session_id();

    // Advance the established ratchet before the replay arrives.
    let pending = session.prepare_encrypt(b"advance", 101).unwrap();
    let mut restored = Session::from_state_bytes(&pending.next_state).unwrap();
    assert_eq!(restored.session_id(), session_id);

    assert!(matches!(
        fixture.replace(&initiation, &restored, true, 102),
        Err(SessionError::InitReplay)
    ));
    assert_eq!(
        restored.session_id(),
        session_id,
        "a rejected replay must not replace the session"
    );
    let next = restored.prepare_encrypt(b"still usable", 103).unwrap();
    assert!(!next.envelope.ciphertext.is_empty());
}

#[test]
fn older_init_cannot_replace_an_established_session() {
    let fixture = InitFixture::new();
    let older = fixture.initiation_at(50);
    let accepted = fixture.initiation_at(100);
    let session = fixture.accept(&accepted, 100).unwrap();

    assert!(matches!(
        fixture.replace(&older, &session, true, 101),
        Err(SessionError::StaleInit)
    ));
    assert_eq!(
        session.session_id(),
        fixture.accept(&accepted, 100).unwrap().session_id()
    );
}

#[test]
fn new_session_reset_requires_the_explicit_path() {
    let fixture = InitFixture::new();
    let first = fixture.initiation_at(100);
    let existing = fixture.accept(&first, 100).unwrap();
    let replacement = fixture.initiation_at(200);

    // A caller that only has an existing session cannot silently replace it.
    assert!(matches!(
        fixture.replace(&replacement, &existing, false, 201),
        Err(SessionError::SessionExists)
    ));
    assert_eq!(
        existing.session_id(),
        fixture.accept(&first, 100).unwrap().session_id()
    );

    // The explicit reset path accepts a genuinely newer init.
    let reset = fixture.replace(&replacement, &existing, true, 201).unwrap();
    assert_ne!(reset.session_id(), existing.session_id());
    assert_eq!(reset.accepted_init().unwrap().timestamp, 200);

    // The old init remains stale after the reset.
    assert!(matches!(
        fixture.replace(&first, &reset, true, 202),
        Err(SessionError::StaleInit)
    ));
}

#[test]
fn accepted_init_survives_state_round_trip() {
    let fixture = InitFixture::new();
    let initiation = fixture.initiation_at(100);
    let session = fixture.accept(&initiation, 100).unwrap();
    let state = session.to_state_bytes().unwrap();
    let restored = Session::from_state_bytes(&state).unwrap();
    assert_eq!(restored.accepted_init(), session.accepted_init());
    assert!(matches!(
        fixture.replace(&initiation, &restored, true, 101),
        Err(SessionError::InitReplay)
    ));
}

#[test]
fn used_ratchet_pubs_are_bounded_and_persisted() {
    let (mut alice, mut bob) = session_pair();

    let first = alice.encrypt(b"first", 3).unwrap();
    assert_eq!(bob.decrypt(&first).unwrap(), b"first");
    let reply = bob.encrypt(b"reply", 4).unwrap();
    assert_eq!(alice.decrypt(&reply).unwrap(), b"reply");
    let second = alice.encrypt(b"second", 5).unwrap();
    assert_eq!(bob.decrypt(&second).unwrap(), b"second");

    let state = bob.to_state_bytes().unwrap();
    assert!(used_ratchet_pub_count(&state) >= 2);
    let mut restored = Session::from_state_bytes(&state).unwrap();
    assert_eq!(
        restored.to_state_bytes().unwrap(),
        state,
        "used ratchet publics must survive a state round trip"
    );

    let reply = restored.encrypt(b"restored", 6).unwrap();
    assert_eq!(alice.decrypt(&reply).unwrap(), b"restored");
    let next = alice.encrypt(b"next", 7).unwrap();
    assert_eq!(restored.decrypt(&next).unwrap(), b"next");

    // Every exchange after the first ratchet adds a fresh public key. Drive
    // more than the retention bound to force eviction.
    for index in 0..(MAX_USED_RATCHET_PUBS + 8) {
        let timestamp = 10 + index as u64;
        let message = alice.encrypt(b"ping", timestamp).unwrap();
        assert_eq!(restored.decrypt(&message).unwrap(), b"ping");
        let reply = restored.encrypt(b"pong", timestamp).unwrap();
        assert_eq!(alice.decrypt(&reply).unwrap(), b"pong");
    }

    let state = restored.to_state_bytes().unwrap();
    assert_eq!(used_ratchet_pub_count(&state), MAX_USED_RATCHET_PUBS);
    let reopened = Session::from_state_bytes(&state).unwrap();
    assert_eq!(reopened.to_state_bytes().unwrap(), state);
    assert_eq!(
        used_ratchet_pub_count(&reopened.to_state_bytes().unwrap()),
        MAX_USED_RATCHET_PUBS
    );
}

#[test]
fn message_number_past_the_skip_bound_is_rejected_without_advancing() {
    let (mut alice, mut bob) = session_pair();
    let first = alice.encrypt(b"first", 3).unwrap();
    assert_eq!(bob.decrypt(&first).unwrap(), b"first");

    // Ask Bob to skip past his per-chain bound. The header is authenticated, so
    // this is a legitimate (if hostile) sender; the receiver must refuse rather
    // than derive and cache an unbounded number of keys.
    let mut hostile = alice.encrypt(b"hostile", 4).unwrap();
    hostile
        .header
        .ratchet
        .as_mut()
        .expect("ratchet header")
        .message_number = syna_core::session::MAX_SKIP + 10;
    assert!(matches!(
        bob.decrypt(&hostile),
        Err(SessionError::ReplayWindow | SessionError::Authentication)
    ));

    // The refused envelope must not leave the session unusable or half-advanced.
    let next = alice.encrypt(b"next", 5).unwrap();
    assert_eq!(bob.decrypt(&next).unwrap(), b"next");
}
