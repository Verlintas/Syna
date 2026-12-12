//! PRO-06: safety-number stability and pinned identity continuity.
//!
//! The safety number is derived only from the Ed25519 signing key, so a v1 and
//! a v2 document for one identity compare equal. The pin check detects a relay
//! that serves two validly signed documents for the same Syna ID, a rollback,
//! or a key change, without treating a legitimate profile update as an attack.

use syna_core::identity::{Identity, IdentityDoc, IdentityError};
use syna_core::identity_pin::{IdentityPinError, PinOutcome, PinnedIdentity};
use syna_core::pq_sig::PqSignatureState;
use syna_core::safety;

fn v1_doc(identity: &Identity, name: &str, version: u64, created_at: u64) -> IdentityDoc {
    identity
        .document(name, None, version, created_at)
        .expect("v1 document")
}

fn v2_doc(identity: &Identity, name: &str, version: u64, created_at: u64) -> IdentityDoc {
    identity
        .document_v2(name, None, version, created_at)
        .expect("v2 document")
}

#[test]
fn safety_number_is_identical_for_v1_and_v2_documents() {
    let alice = Identity::generate().expect("alice");
    let bob = Identity::generate().expect("bob");
    let alice_v1 = v1_doc(&alice, "Alice", 0, 1);
    let alice_v2 = v2_doc(&alice, "Alice", 0, 1);
    let bob_v1 = v1_doc(&bob, "Bob", 0, 1);
    let bob_v2 = v2_doc(&bob, "Bob", 0, 1);

    let expected = safety::safety_number(&alice.signing_public(), &bob.signing_public())
        .expect("key safety number");
    assert_eq!(expected.split(' ').count(), safety::SAFETY_GROUP_COUNT);

    for (first, second) in [
        (&alice_v1, &bob_v1),
        (&alice_v1, &bob_v2),
        (&alice_v2, &bob_v1),
        (&alice_v2, &bob_v2),
    ] {
        first.verify().expect("first verifies");
        second.verify().expect("second verifies");
        assert_eq!(
            safety::safety_number_for_documents(first, second).expect("document safety number"),
            expected,
            "v2 must not change the safety number"
        );
    }
}

#[test]
fn pin_accepts_the_same_document_and_profile_updates() {
    let peer = Identity::generate().expect("peer");
    let first = v1_doc(&peer, "Peer", 0, 1);
    let mut pin = PinnedIdentity::pin(&first).expect("pin");

    assert_eq!(pin.check(&first).expect("same"), PinOutcome::Unchanged);

    let renamed = v1_doc(&peer, "Peer (renamed)", 1, 2);
    assert_eq!(
        pin.advance(&renamed).expect("profile update"),
        PinOutcome::ProfileUpdated
    );
    assert_eq!(pin.profile_version(), 1);
    assert_eq!(
        pin.check(&renamed).expect("same again"),
        PinOutcome::Unchanged
    );

    // The old document is now a rollback, not a second valid view.
    assert!(matches!(pin.check(&first), Err(IdentityPinError::Rollback)));
}

#[test]
fn pin_detects_a_different_valid_document_for_the_same_syna_id() {
    // Same Ed25519 signing seed (therefore the same Syna ID) but a different
    // signed DH key. Both documents verify; a relay could serve either one.
    let pinned_identity = Identity::from_secrets([7_u8; 32], [8_u8; 32]);
    let substituted = Identity::from_secrets([7_u8; 32], [9_u8; 32]);
    assert_eq!(pinned_identity.syna_id(), substituted.syna_id());

    let pinned_doc = v1_doc(&pinned_identity, "Peer", 0, 1);
    let other_doc = v1_doc(&substituted, "Peer", 0, 1);
    other_doc
        .verify()
        .expect("the substitute is validly signed");
    assert_ne!(pinned_doc.dh_public, other_doc.dh_public);

    let pin = PinnedIdentity::pin(&pinned_doc).expect("pin");
    assert!(matches!(
        pin.check(&other_doc),
        Err(IdentityPinError::IdentityChanged)
    ));
}

#[test]
fn pin_detects_equivocation_at_the_same_profile_version() {
    let peer = Identity::generate().expect("peer");
    let first = v1_doc(&peer, "Peer", 0, 1);
    let second = v1_doc(&peer, "Mallory", 0, 1);
    second.verify().expect("both documents are valid");

    let pin = PinnedIdentity::pin(&first).expect("pin");
    assert!(matches!(
        pin.check(&second),
        Err(IdentityPinError::Equivocation)
    ));
}

#[test]
fn pin_rejects_a_different_identity() {
    let peer = Identity::generate().expect("peer");
    let stranger = Identity::generate().expect("stranger");
    let pin = PinnedIdentity::pin(&v1_doc(&peer, "Peer", 0, 1)).expect("pin");
    assert!(matches!(
        pin.check(&v1_doc(&stranger, "Peer", 0, 1)),
        Err(IdentityPinError::DifferentIdentity)
    ));
}

#[test]
fn pin_accepts_the_v1_to_v2_upgrade_and_then_rejects_a_downgrade() {
    let peer = Identity::generate().expect("peer");
    let v1 = v1_doc(&peer, "Peer", 0, 1);
    let v2 = v2_doc(&peer, "Peer", 0, 1);

    let mut pin = PinnedIdentity::pin(&v1).expect("pin v1");
    assert_eq!(
        pin.advance(&v2).expect("PQ upgrade"),
        PinOutcome::PqUpgraded
    );
    assert!(pin.pq_state().is_upgraded());
    assert!(matches!(
        pin.check(&v1),
        Err(IdentityPinError::Verify(IdentityError::Downgrade))
    ));
}

#[test]
fn a_negotiated_pq_peer_rejects_v1_from_the_first_document() {
    let peer = Identity::generate().expect("peer");
    let v1 = v1_doc(&peer, "Peer", 0, 1);
    assert!(matches!(
        PinnedIdentity::new(&v1, PqSignatureState::required()),
        Err(IdentityPinError::Verify(IdentityError::Downgrade))
    ));
}

#[test]
fn a_failed_advance_leaves_the_pin_untouched() {
    let pinned_identity = Identity::from_secrets([1_u8; 32], [2_u8; 32]);
    let substituted = Identity::from_secrets([1_u8; 32], [3_u8; 32]);
    let mut pin = PinnedIdentity::pin(&v1_doc(&pinned_identity, "Peer", 0, 1)).expect("pin");
    let before = pin.clone();

    assert!(pin.advance(&v1_doc(&substituted, "Peer", 1, 2)).is_err());
    assert_eq!(pin, before);
    assert_eq!(
        pin.check(&v1_doc(&pinned_identity, "Peer", 0, 1))
            .expect("pin is still valid"),
        PinOutcome::Unchanged
    );
}
