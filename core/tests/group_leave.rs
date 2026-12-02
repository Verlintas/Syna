//! Signed self-leave tests for group membership state and events.

use syna_core::group::{
    GroupAction, GroupError, GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole,
    SignedGroupState, leave_group, leave_group_with_owner_doc,
};
use syna_core::identity::Identity;

const CREATED_AT: u64 = 1_700_000_000_000;

fn group_id() -> GroupId {
    GroupId::from_bytes([0x5A; 16])
}

fn state_with(
    owner: &Identity,
    members: &[&Identity],
    epoch: u64,
    revision: u64,
) -> GroupMembership {
    let mut list = vec![GroupMember::new(
        owner.syna_id(),
        GroupRole::Owner,
        CREATED_AT,
    )];
    list.extend(
        members
            .iter()
            .map(|member| GroupMember::new(member.syna_id(), GroupRole::Member, CREATED_AT)),
    );
    GroupMembership::new(
        group_id(),
        "Leave Test",
        epoch,
        list,
        CREATED_AT,
        CREATED_AT,
        revision,
    )
    .expect("valid membership")
}

fn signed_state(
    owner: &Identity,
    members: &[&Identity],
    epoch: u64,
    revision: u64,
) -> SignedGroupState {
    state_with(owner, members, epoch, revision)
        .sign(owner)
        .expect("owner signs state")
}

#[test]
fn member_can_leave_and_state_event_verify() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[&bob], 0, 0);
    previous.verify(&owner.signing_public()).unwrap();
    let previous_hash = previous.membership.membership_hash().unwrap();

    let update = leave_group(&bob, &previous.to_bytes().unwrap(), CREATED_AT + 1).unwrap();

    let event = GroupEvent::from_bytes(&update.event.to_bytes().unwrap()).unwrap();
    event.verify(&bob.signing_public()).unwrap();
    assert_eq!(event.action, GroupAction::Leave);
    assert_eq!(event.actor, bob.syna_id());
    assert_eq!(event.member, Some(bob.syna_id()));
    assert_eq!(event.previous_hash, previous_hash);

    let state = SignedGroupState::from_bytes(&update.state.to_bytes().unwrap()).unwrap();
    assert_eq!(state, update.state);
    state.verify_signed_by(&bob.signing_public()).unwrap();
    let applied = previous
        .membership
        .verify_and_apply_event(&update.event, &bob.signing_public())
        .unwrap();
    assert_eq!(applied, update.state.membership);
    update
        .verify_leave(&previous, &bob.signing_public())
        .unwrap();

    assert!(!state.membership.has_member(bob.syna_id()));
    assert_eq!(state.membership.members.len(), 1);
    assert_eq!(
        state.membership.owner().map(|member| member.syna_id),
        Some(owner.syna_id())
    );

    let verified = leave_group_with_owner_doc(
        &bob,
        &previous.to_bytes().unwrap(),
        &owner_doc(&owner),
        CREATED_AT + 1,
    )
    .unwrap();
    verified
        .verify_leave(&previous, &bob.signing_public())
        .unwrap();
}

#[test]
fn non_member_cannot_leave() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let carol = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[&bob], 0, 0);

    let error = leave_group(&carol, &previous.to_bytes().unwrap(), CREATED_AT + 1).unwrap_err();
    assert!(matches!(error, GroupError::NotMember));
}

#[test]
fn owner_with_other_members_cannot_leave() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[&bob], 0, 0);

    let error = leave_group(&owner, &previous.to_bytes().unwrap(), CREATED_AT + 1).unwrap_err();
    assert!(matches!(error, GroupError::OwnerMustTransfer));
}

#[test]
fn sole_owner_can_leave() {
    let owner = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[], 0, 0);
    let previous_hash = previous.membership.membership_hash().unwrap();

    let update = leave_group(&owner, &previous.to_bytes().unwrap(), CREATED_AT + 1).unwrap();

    update.event.verify(&owner.signing_public()).unwrap();
    assert_eq!(update.event.action, GroupAction::Leave);
    assert_eq!(update.event.actor, owner.syna_id());
    assert_eq!(update.event.member, Some(owner.syna_id()));
    assert_eq!(update.event.previous_hash, previous_hash);

    update.state.verify(&owner.signing_public()).unwrap();
    update
        .verify_leave(&previous, &owner.signing_public())
        .unwrap();
    assert!(update.state.membership.members.is_empty());
    assert!(update.state.membership.owner().is_none());

    let decoded = SignedGroupState::from_bytes(&update.state.to_bytes().unwrap()).unwrap();
    assert_eq!(decoded, update.state);
    assert_ne!(decoded.membership.membership_hash().unwrap(), previous_hash);

    let mut add = GroupEvent::add(
        decoded.membership.group_id,
        decoded.membership.epoch + 1,
        decoded.membership.revision + 1,
        owner.syna_id(),
        owner.syna_id(),
        GroupRole::Member,
        decoded.membership.membership_hash().unwrap(),
        CREATED_AT + 2,
    )
    .unwrap();
    add.sign(&owner).unwrap();
    assert!(matches!(
        decoded.membership.apply_event(&add),
        Err(GroupError::InvalidOwner)
    ));
}

#[test]
fn leave_bumps_epoch_revision_and_membership_hash() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[&bob], 4, 9);
    let previous_hash = previous.membership.membership_hash().unwrap();

    let update = leave_group(&bob, &previous.to_bytes().unwrap(), CREATED_AT + 50).unwrap();

    assert_eq!(update.event.epoch, 5);
    assert_eq!(update.event.revision, 10);
    assert_eq!(update.event.previous_hash, previous_hash);
    assert_eq!(update.state.membership.epoch, 5);
    assert_eq!(update.state.membership.revision, 10);
    assert_eq!(update.state.membership.updated_at, CREATED_AT + 50);
    assert_ne!(
        update.state.membership.membership_hash().unwrap(),
        previous_hash
    );
    assert_eq!(update.event.timestamp, CREATED_AT + 50);
}

#[test]
fn tampered_event_and_state_rejected_after_leave() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[&bob], 0, 0);
    let update = leave_group(&bob, &previous.to_bytes().unwrap(), CREATED_AT + 1).unwrap();

    let mut tampered_event = update.event.clone();
    tampered_event.timestamp += 1;
    assert!(matches!(
        tampered_event.verify(&bob.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut swapped_actor = update.event.clone();
    swapped_actor.actor = owner.syna_id();
    assert!(matches!(
        swapped_actor.verify(&owner.signing_public()),
        Err(GroupError::InvalidAction)
    ));

    let mut tampered_state = update.state.clone();
    tampered_state.membership.name = "Mallory".to_owned();
    assert!(matches!(
        tampered_state.verify_signed_by(&bob.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut bad_state_signature = update.state.clone();
    bad_state_signature.signature[0] ^= 1;
    assert!(matches!(
        bad_state_signature.verify_signed_by(&bob.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut tampered_update = update.clone();
    tampered_update.event.timestamp += 1;
    assert!(matches!(
        tampered_update.verify_leave(&previous, &bob.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut replayed_update = update.clone();
    replayed_update.state = previous.clone();
    assert!(matches!(
        replayed_update.verify_leave(&previous, &bob.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut tampered_previous = previous.clone();
    tampered_previous.membership.name = "Mallory".to_owned();
    assert!(matches!(
        leave_group(
            &owner,
            &tampered_previous.to_bytes().unwrap(),
            CREATED_AT + 2
        ),
        Err(GroupError::InvalidSignature)
    ));
}

fn owner_doc(owner: &Identity) -> syna_core::identity::IdentityDoc {
    owner.document("Owner", None, 0, CREATED_AT).unwrap()
}
