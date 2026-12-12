//! PQ-07 bounded 1:1 session lifetime and explicit rekey tests.
//!
//! These tests pin the enforceable part of PQ-07: a session over its age or
//! message/byte bound refuses new encryption with `RekeyRequired`, an explicit
//! authenticated rekey establishes a fresh PQXDH session, the old session is
//! torn down, and a suite-2 session is never silently downgraded to classic.
//!
//! PQXDH plus rekeying bounds the exposure window. It is **not** PQ forward
//! secrecy: after establishment the root/chain ratchet is still classical.

use syna_core::capability::{CAPABILITY_PQXDH, CAPABILITY_SESSION_REKEY, Capabilities};
use syna_core::envelope::{Envelope, SUITE_CLASSIC, SUITE_HYBRID};
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::prekey::{
    OneTimePreKeyRecord, PQ_ONE_TIME_PREKEY_ID_FLAG, PREKEY_BUNDLE_VERSION,
    PREKEY_BUNDLE_VERSION_V2, PqOneTimePreKeyRecord, PqSignedPreKeyRecord, PreKeyBundle,
    SignedPreKeyRecord,
};
use syna_core::session::{
    MAX_SESSION_AGE_MS, MAX_SESSION_MESSAGES, Session, SessionError, SessionLifetime,
    SessionLifetimePolicy, accept, accept_pqxdh, accept_rekey, accept_rekey_pqxdh, initiate,
    initiate_pqxdh, initiate_rekey,
};

const SERVER: [u8; 16] = [9_u8; 16];

fn rekey_caps() -> Capabilities {
    Capabilities::none().with(CAPABILITY_SESSION_REKEY)
}

fn v2_rekey_caps() -> Capabilities {
    rekey_caps().with(CAPABILITY_PQXDH)
}

struct V1Peers {
    alice: Identity,
    alice_doc: IdentityDoc,
    bob: Identity,
    bob_doc: IdentityDoc,
    spk: SignedPreKeyRecord,
    bundle: PreKeyBundle,
}

impl V1Peers {
    fn new() -> Self {
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let spk = SignedPreKeyRecord::create(&bob, 1, 1, 10_000).unwrap();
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
        Self {
            alice,
            alice_doc,
            bob,
            bob_doc,
            spk,
            bundle,
        }
    }

    fn establish(&self, now_ms: u64) -> (Session, Session) {
        let initiation =
            initiate(&self.alice, &self.alice_doc, &self.bundle, &SERVER, now_ms).unwrap();
        let responder = accept(
            &self.bob,
            &self.bob_doc,
            &self.spk,
            None,
            &initiation.envelope,
            &SERVER,
            now_ms,
        )
        .unwrap();
        (initiation.session, responder)
    }
}

struct V2Peers {
    alice: Identity,
    alice_doc: IdentityDoc,
    bob: Identity,
    bob_doc: IdentityDoc,
    spk: SignedPreKeyRecord,
    opk: OneTimePreKeyRecord,
    pqspk: PqSignedPreKeyRecord,
    pqopk: PqOneTimePreKeyRecord,
    bundle: PreKeyBundle,
}

impl V2Peers {
    fn new() -> Self {
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let spk = SignedPreKeyRecord::create(&bob, 1, 1, 10_000).unwrap();
        let opk = OneTimePreKeyRecord::create(&bob, 2).unwrap();
        let pqspk = PqSignedPreKeyRecord::create(&bob, 1, 1, 10_000).unwrap();
        let pqopk = PqOneTimePreKeyRecord::create(&bob, PQ_ONE_TIME_PREKEY_ID_FLAG | 3).unwrap();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: bob.syna_id(),
            device_id: 0,
            identity_doc: bob_doc.to_bytes().unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: Some(opk.public.clone()),
            server_id: SERVER,
            pq_signed_prekey: Some(pqspk.public.clone()),
            pq_one_time_prekey: Some(pqopk.public.clone()),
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

    fn establish(&self, now_ms: u64) -> (Session, Session) {
        let initiation =
            initiate_pqxdh(&self.alice, &self.alice_doc, &self.bundle, &SERVER, now_ms).unwrap();
        let responder = accept_pqxdh(
            &self.bob,
            &self.bob_doc,
            &self.spk,
            Some(&self.opk),
            &self.pqspk,
            Some(&self.pqopk),
            &initiation.envelope,
            &SERVER,
            now_ms,
        )
        .unwrap();
        (initiation.session, responder)
    }

    /// A v2 bundle for a rekey. It uses the long-lived signed prekeys only, so
    /// the rekey does not reuse the one-time prekeys consumed by the original
    /// handshake. A fresh X25519 ephemeral and a fresh ML-KEM ciphertext still
    /// make it a new session.
    fn rekey_bundle(&self) -> PreKeyBundle {
        PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: self.bob.syna_id(),
            device_id: 0,
            identity_doc: self.bob_doc.to_bytes().unwrap(),
            signed_prekey: self.spk.public.clone(),
            one_time_prekey: None,
            server_id: SERVER,
            pq_signed_prekey: Some(self.pqspk.public.clone()),
            pq_one_time_prekey: None,
        }
    }

    /// The classical view of the same peer, for downgrade tests.
    fn classic_bundle(&self) -> PreKeyBundle {
        PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: self.bob.syna_id(),
            device_id: 0,
            identity_doc: self.bob_doc.to_bytes().unwrap(),
            signed_prekey: self.spk.public.clone(),
            one_time_prekey: None,
            server_id: SERVER,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        }
    }
}

fn rekey_v2(
    peers: &V2Peers,
    initiator: &Session,
    responder: &Session,
    now_ms: u64,
) -> (syna_core::session::Initiation, Session) {
    let bundle = peers.rekey_bundle();
    let initiation = initiate_rekey(
        &peers.alice,
        &peers.alice_doc,
        &bundle,
        &SERVER,
        now_ms,
        v2_rekey_caps(),
        initiator,
    )
    .unwrap();
    let new_responder = accept_rekey_pqxdh(
        &peers.bob,
        &peers.bob_doc,
        &peers.spk,
        None,
        &peers.pqspk,
        None,
        &initiation.envelope,
        &SERVER,
        now_ms,
        responder,
        v2_rekey_caps(),
    )
    .unwrap();
    (initiation, new_responder)
}

fn marked(mut envelope: Envelope) -> Envelope {
    envelope
        .header
        .handshake
        .as_mut()
        .expect("handshake header")
        .rekey = true;
    envelope
}

#[test]
fn lifetime_policy_is_pure_and_boundary_inclusive() {
    let policy = SessionLifetimePolicy {
        max_age_ms: 100,
        max_messages: 3,
        max_bytes: 10,
    };
    let fresh = SessionLifetime {
        established_at_ms: 1_000,
        messages: 0,
        bytes: 0,
    };
    assert!(!policy.exceeds(fresh, 1_099));
    assert!(policy.exceeds(fresh, 1_100));
    assert!(policy.exceeds(
        SessionLifetime {
            messages: 3,
            ..fresh
        },
        1_000
    ));
    assert!(policy.exceeds(SessionLifetime { bytes: 10, ..fresh }, 1_000));
    assert!(
        !policy.exceeds(SessionLifetime::default(), u64::MAX),
        "a legacy untracked state is not infinitely old"
    );
}

#[test]
fn session_message_bound_requires_rekey() {
    let peers = V2Peers::new();
    let (mut alice, _bob) = peers.establish(1_000);
    assert!(!alice.rekey_required(1_000));

    for index in 0..MAX_SESSION_MESSAGES {
        let envelope = alice.encrypt(b"m", 1_001 + index).expect("within bound");
        assert_eq!(envelope.header.suite, SUITE_HYBRID);
        assert_eq!(
            alice.lifetime().messages,
            index + 1,
            "each successful send advances the counter exactly once"
        );
        assert!(alice.lifetime().messages <= MAX_SESSION_MESSAGES);
    }
    assert_eq!(alice.lifetime().messages, MAX_SESSION_MESSAGES);
    assert!(alice.rekey_required(1_001 + MAX_SESSION_MESSAGES));
    assert!(matches!(
        alice.encrypt(b"over the bound", 2_000),
        Err(SessionError::RekeyRequired)
    ));
    assert_eq!(
        alice.lifetime().messages,
        MAX_SESSION_MESSAGES,
        "a refused send must not advance the counter"
    );
}

#[test]
fn session_age_bound_requires_rekey() {
    let peers = V1Peers::new();
    let (mut alice, _bob) = peers.establish(10_000);

    let last = 10_000 + MAX_SESSION_AGE_MS - 1;
    assert!(!alice.rekey_required(last));
    assert_eq!(
        alice.encrypt(b"last", last).unwrap().header.suite,
        SUITE_CLASSIC
    );

    let expired = 10_000 + MAX_SESSION_AGE_MS;
    assert!(alice.rekey_required(expired));
    assert!(matches!(
        alice.encrypt(b"expired", expired),
        Err(SessionError::RekeyRequired)
    ));
}

#[test]
fn pqxdh_rekey_replaces_the_session_and_old_session_rejects_new_traffic() {
    let peers = V2Peers::new();
    let (mut old_alice, mut old_bob) = peers.establish(1_000);
    let old_session_id = old_alice.session_id();

    let old_message = old_alice.encrypt(b"old", 1_001).unwrap();
    assert_eq!(old_bob.decrypt(&old_message).unwrap(), b"old");

    let (initiation, mut new_bob) = rekey_v2(&peers, &old_alice, &old_bob, 2_000);
    let handshake = initiation.envelope.header.handshake.as_ref().unwrap();
    assert!(handshake.rekey, "the rekey marker must be explicit");
    assert_eq!(initiation.envelope.header.suite, SUITE_HYBRID);
    let mut new_alice = initiation.session;

    assert_ne!(new_alice.session_id(), old_session_id);
    assert_eq!(new_alice.suite(), SUITE_HYBRID);

    let new_message = new_alice.encrypt(b"new", 2_001).unwrap();
    assert_eq!(new_bob.decrypt(&new_message).unwrap(), b"new");

    // The old session is bound to its old session ID and rejects new traffic.
    assert!(matches!(
        old_bob.decrypt(&new_message),
        Err(SessionError::PartyMismatch)
    ));
    let reply = new_bob.encrypt(b"reply", 2_002).unwrap();
    assert_eq!(new_alice.decrypt(&reply).unwrap(), b"reply");
    assert!(matches!(
        old_alice.decrypt(&reply),
        Err(SessionError::PartyMismatch)
    ));

    // If the caller keeps the old session for the in-flight grace window, it
    // still decrypts old-session traffic.
    let delayed = old_alice.encrypt(b"delayed", 2_003).unwrap();
    assert_eq!(old_bob.decrypt(&delayed).unwrap(), b"delayed");
}

#[test]
fn rekey_preserves_ordering_and_skipped_key_semantics() {
    let peers = V2Peers::new();
    let (mut old_alice, mut old_bob) = peers.establish(1_000);
    // A delayed old-chain message that arrives after the rekey.
    let delayed = old_alice.encrypt(b"old-delayed", 1_001).unwrap();

    let (initiation, mut new_bob) = rekey_v2(&peers, &old_alice, &old_bob, 2_000);
    let mut new_alice = initiation.session;

    let one = new_alice.encrypt(b"one", 2_001).unwrap();
    let two = new_alice.encrypt(b"two", 2_002).unwrap();
    let three = new_alice.encrypt(b"three", 2_003).unwrap();
    assert_eq!(new_bob.decrypt(&three).unwrap(), b"three");
    assert_eq!(new_bob.decrypt(&one).unwrap(), b"one");
    assert_eq!(new_bob.decrypt(&two).unwrap(), b"two");

    // Skipped-key handling on the old session is untouched by the rekey.
    assert_eq!(old_bob.decrypt(&delayed).unwrap(), b"old-delayed");
}

#[test]
fn classic_session_rekeys_with_the_marker() {
    let peers = V1Peers::new();
    let (old_alice, mut old_bob) = peers.establish(1_000);
    let old_session_id = old_alice.session_id();

    let initiation = initiate_rekey(
        &peers.alice,
        &peers.alice_doc,
        &peers.bundle,
        &SERVER,
        2_000,
        rekey_caps(),
        &old_alice,
    )
    .unwrap();
    assert_eq!(initiation.envelope.header.suite, SUITE_CLASSIC);
    assert!(initiation.envelope.header.handshake.as_ref().unwrap().rekey);
    let mut new_bob = accept_rekey(
        &peers.bob,
        &peers.bob_doc,
        &peers.spk,
        None,
        &initiation.envelope,
        &SERVER,
        2_000,
        &old_bob,
        rekey_caps(),
    )
    .unwrap();
    let mut new_alice = initiation.session;

    assert_ne!(new_alice.session_id(), old_session_id);
    let message = new_alice.encrypt(b"classic rekey", 2_001).unwrap();
    assert_eq!(new_bob.decrypt(&message).unwrap(), b"classic rekey");
    assert!(matches!(
        old_bob.decrypt(&message),
        Err(SessionError::PartyMismatch)
    ));
}

#[test]
fn classic_session_upgrades_to_pqxdh_on_rekey() {
    let peers = V2Peers::new();
    let initiation = initiate(
        &peers.alice,
        &peers.alice_doc,
        &peers.classic_bundle(),
        &SERVER,
        1_000,
    )
    .unwrap();
    let mut old_bob = accept(
        &peers.bob,
        &peers.bob_doc,
        &peers.spk,
        None,
        &initiation.envelope,
        &SERVER,
        1_000,
    )
    .unwrap();
    let old_alice = initiation.session;
    assert_eq!(old_alice.suite(), SUITE_CLASSIC);

    let initiation = initiate_rekey(
        &peers.alice,
        &peers.alice_doc,
        &peers.rekey_bundle(),
        &SERVER,
        2_000,
        v2_rekey_caps(),
        &old_alice,
    )
    .unwrap();
    assert_eq!(initiation.envelope.header.suite, SUITE_HYBRID);
    let mut new_bob = accept_rekey_pqxdh(
        &peers.bob,
        &peers.bob_doc,
        &peers.spk,
        None,
        &peers.pqspk,
        None,
        &initiation.envelope,
        &SERVER,
        2_000,
        &old_bob,
        v2_rekey_caps(),
    )
    .unwrap();
    let mut new_alice = initiation.session;
    assert_eq!(new_alice.suite(), SUITE_HYBRID);

    let message = new_alice.encrypt(b"upgraded", 2_001).unwrap();
    assert_eq!(message.header.suite, SUITE_HYBRID);
    assert_eq!(new_bob.decrypt(&message).unwrap(), b"upgraded");
    assert!(matches!(
        old_bob.decrypt(&message),
        Err(SessionError::PartyMismatch)
    ));
}

#[test]
fn rekey_rejects_silent_downgrade_after_pqxdh() {
    let peers = V2Peers::new();
    let (existing, _bob) = peers.establish(1_000);

    // A v1 bundle is an explicit downgrade, even when the peer offers rekey.
    assert!(matches!(
        initiate_rekey(
            &peers.alice,
            &peers.alice_doc,
            &peers.classic_bundle(),
            &SERVER,
            2_000,
            v2_rekey_caps(),
            &existing,
        ),
        Err(SessionError::DowngradeRejected)
    ));

    // A v2 bundle without the PQXDH capability is also a downgrade.
    assert!(matches!(
        initiate_rekey(
            &peers.alice,
            &peers.alice_doc,
            &peers.rekey_bundle(),
            &SERVER,
            2_000,
            rekey_caps(),
            &existing,
        ),
        Err(SessionError::DowngradeRejected)
    ));

    // Session-rekey itself must be negotiated.
    assert!(matches!(
        initiate_rekey(
            &peers.alice,
            &peers.alice_doc,
            &peers.rekey_bundle(),
            &SERVER,
            2_000,
            Capabilities::none().with(CAPABILITY_PQXDH),
            &existing,
        ),
        Err(SessionError::RekeyNotNegotiated)
    ));

    // The recipient side refuses a marked v1 init while a v2 session exists.
    let v1 = V1Peers::new();
    let v1_initiation = initiate(
        &v1.alice,
        &v1.alice_doc,
        &PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: peers.bob.syna_id(),
            device_id: 0,
            identity_doc: peers.bob_doc.to_bytes().unwrap(),
            signed_prekey: peers.spk.public.clone(),
            one_time_prekey: None,
            server_id: SERVER,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        },
        &SERVER,
        2_000,
    )
    .unwrap();
    let marked_v1 = marked(v1_initiation.envelope);
    assert!(matches!(
        accept_rekey(
            &peers.bob,
            &peers.bob_doc,
            &peers.spk,
            None,
            &marked_v1,
            &SERVER,
            2_000,
            &existing,
            v2_rekey_caps(),
        ),
        Err(SessionError::DowngradeRejected)
    ));

    // The PQXDH accept path requires the PQXDH capability.
    let (initiation, _) = rekey_v2(&peers, &existing, &_bob, 2_001);
    assert!(matches!(
        accept_rekey_pqxdh(
            &peers.bob,
            &peers.bob_doc,
            &peers.spk,
            None,
            &peers.pqspk,
            None,
            &initiation.envelope,
            &SERVER,
            2_001,
            &existing,
            rekey_caps(),
        ),
        Err(SessionError::PqxdhNotNegotiated)
    ));
}

#[test]
fn rekey_requires_the_authenticated_marker() {
    let peers = V2Peers::new();
    let (existing, _bob) = peers.establish(1_000);
    let initiation = initiate_pqxdh(
        &peers.alice,
        &peers.alice_doc,
        &peers.rekey_bundle(),
        &SERVER,
        2_000,
    )
    .unwrap();
    assert!(!initiation.envelope.header.handshake.as_ref().unwrap().rekey);
    assert!(matches!(
        accept_rekey_pqxdh(
            &peers.bob,
            &peers.bob_doc,
            &peers.spk,
            None,
            &peers.pqspk,
            None,
            &initiation.envelope,
            &SERVER,
            2_000,
            &existing,
            v2_rekey_caps(),
        ),
        Err(SessionError::RekeyMarkerMissing)
    ));

    let v1 = V1Peers::new();
    let (v1_existing, _) = v1.establish(1_000);
    let normal = initiate(&v1.alice, &v1.alice_doc, &v1.bundle, &SERVER, 2_000).unwrap();
    assert!(matches!(
        accept_rekey(
            &v1.bob,
            &v1.bob_doc,
            &v1.spk,
            None,
            &normal.envelope,
            &SERVER,
            2_000,
            &v1_existing,
            rekey_caps(),
        ),
        Err(SessionError::RekeyMarkerMissing)
    ));
}

#[test]
fn rekey_state_serialization_round_trips() {
    let peers = V2Peers::new();
    let (old_alice, old_bob) = peers.establish(1_000);
    let (initiation, new_bob) = rekey_v2(&peers, &old_alice, &old_bob, 2_000);
    let new_alice = initiation.session;

    let alice_state = new_alice.to_state_bytes().unwrap();
    let bob_state = new_bob.to_state_bytes().unwrap();
    let mut restored_alice = Session::from_state_bytes(&alice_state).unwrap();
    let mut restored_bob = Session::from_state_bytes(&bob_state).unwrap();

    assert_eq!(restored_alice.suite(), SUITE_HYBRID);
    assert_eq!(restored_alice.session_id(), new_alice.session_id());
    assert_eq!(restored_alice.lifetime(), new_alice.lifetime());
    assert_eq!(restored_bob.lifetime(), new_bob.lifetime());
    assert_eq!(restored_alice.lifetime().established_at_ms, 2_000);
    assert_eq!(restored_alice.lifetime().messages, 0);

    let message = restored_alice.encrypt(b"after restore", 2_001).unwrap();
    assert_eq!(restored_bob.decrypt(&message).unwrap(), b"after restore");
    assert_eq!(restored_alice.lifetime().messages, 1);
    assert_eq!(restored_bob.lifetime().messages, 1);

    // The old session is a different session and is not revived by the
    // serialized new state.
    assert_ne!(old_alice.session_id(), restored_alice.session_id());
    assert_ne!(old_bob.session_id(), restored_bob.session_id());
}
