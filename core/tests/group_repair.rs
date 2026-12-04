//! Owner state-repair tests for member-signed group leaves.

use syna_core::cbor;
use syna_core::group::{
    GROUP_STATE_VERSION, GroupAction, GroupError, GroupEvent, GroupId, GroupMembership, GroupRole,
    GroupUpdate, SignedGroupState, leave_group, repair_owned_group_state,
    repair_owned_group_state_verified,
};
use syna_core::identity::Identity;

const CREATED_AT: u64 = 1_700_000_000_000;
const REPAIR_AT: u64 = CREATED_AT + 100;

fn group_id() -> GroupId {
    GroupId::from_bytes([0x6B; 16])
}

fn created_group(owner: &Identity, member: &Identity) -> SignedGroupState {
    let mut create =
        GroupEvent::create(group_id(), "Repair Test", owner.syna_id(), CREATED_AT).unwrap();
    create.sign(owner).unwrap();
    let initial = GroupMembership::from_create(&create)
        .unwrap()
        .sign(owner)
        .unwrap();
    let current = &initial.membership;
    let mut add = GroupEvent::add(
        current.group_id,
        current.epoch + 1,
        current.revision + 1,
        owner.syna_id(),
        member.syna_id(),
        GroupRole::Member,
        current.membership_hash().unwrap(),
        CREATED_AT + 1,
    )
    .unwrap();
    add.sign(owner).unwrap();
    initial
        .membership
        .verify_and_apply_event(&add, &owner.signing_public())
        .unwrap()
        .sign(owner)
        .unwrap()
}

fn member_left(member: &Identity, previous: &SignedGroupState) -> GroupUpdate {
    let update = leave_group(member, &previous.to_bytes().unwrap(), CREATED_AT + 10).unwrap();
    update
        .verify_leave(previous, &member.signing_public())
        .unwrap();
    update
}

#[test]
fn owner_repairs_member_signed_leave_state() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let before = created_group(&owner, &bob);
    before.verify(&owner.signing_public()).unwrap();

    let leave = member_left(&bob, &before);
    let left = leave.state.clone();
    assert!(matches!(
        left.verify(&owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let repaired = repair_owned_group_state_verified(
        &owner,
        &before.to_bytes().unwrap(),
        &left.to_bytes().unwrap(),
        &leave.event.to_bytes().unwrap(),
        &owner.signing_public(),
        &bob.signing_public(),
        REPAIR_AT,
    )
    .unwrap();

    repaired.state.verify(&owner.signing_public()).unwrap();
    repaired.event.verify(&owner.signing_public()).unwrap();
    assert_eq!(repaired.event.action, GroupAction::UpdateName);
    assert_eq!(repaired.event.actor, owner.syna_id());
    assert_eq!(
        repaired.event.name.as_deref(),
        Some(left.membership.name.as_str())
    );
    assert_eq!(repaired.event.epoch, left.membership.epoch);
    assert_eq!(repaired.event.revision, left.membership.revision + 1);
    assert_eq!(
        repaired.event.previous_hash,
        left.membership.membership_hash().unwrap()
    );

    let applied = left
        .membership
        .verify_and_apply_event(&repaired.event, &owner.signing_public())
        .unwrap();
    assert_eq!(applied, repaired.state.membership);

    let state = &repaired.state.membership;
    assert_eq!(state.group_id, left.membership.group_id);
    assert_eq!(state.name, left.membership.name);
    assert_eq!(state.epoch, left.membership.epoch);
    assert_eq!(state.revision, left.membership.revision + 1);
    assert_eq!(state.members, left.membership.members);
    assert_eq!(state.created_at, left.membership.created_at);
    assert_eq!(state.avatar, left.membership.avatar);
    assert_eq!(state.updated_at, REPAIR_AT);
    assert_eq!(
        state.owner().map(|member| member.syna_id),
        Some(owner.syna_id())
    );
    assert!(!state.has_member(bob.syna_id()));
    assert_eq!(state.members.len(), 1);

    let decoded = SignedGroupState::from_bytes(&repaired.state.to_bytes().unwrap()).unwrap();
    assert_eq!(decoded, repaired.state);

    // The repaired state now works with ordinary owner-only transitions.
    let mut rename = GroupEvent::update_name(
        decoded.membership.group_id,
        decoded.membership.epoch,
        decoded.membership.revision + 1,
        owner.syna_id(),
        "Renamed",
        decoded.membership.membership_hash().unwrap(),
        REPAIR_AT + 1,
    )
    .unwrap();
    rename.sign(&owner).unwrap();
    let renamed = decoded
        .membership
        .verify_and_apply_event(&rename, &owner.signing_public())
        .unwrap();
    assert_eq!(renamed.name, "Renamed");
}

#[test]
fn non_owner_cannot_repair() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let carol = Identity::generate().unwrap();
    let before = created_group(&owner, &bob);
    let leave = member_left(&bob, &before);
    let before_bytes = before.to_bytes().unwrap();
    let left_bytes = leave.state.to_bytes().unwrap();
    let event_bytes = leave.event.to_bytes().unwrap();

    // A current non-owner member cannot repair owner-signed state.
    assert!(matches!(
        repair_owned_group_state_verified(
            &bob,
            &before_bytes,
            &left_bytes,
            &event_bytes,
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        ),
        Err(GroupError::NotOwner)
    ));

    // An outsider cannot repair either.
    assert!(matches!(
        repair_owned_group_state_verified(
            &carol,
            &before_bytes,
            &left_bytes,
            &event_bytes,
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        ),
        Err(GroupError::NotOwner)
    ));

    // The former relay-trusting entry point is fail-closed.
    assert!(matches!(
        repair_owned_group_state(&owner, &left_bytes, REPAIR_AT),
        Err(GroupError::UnverifiedRepair)
    ));
}

#[test]
fn repair_rejects_a_relay_supplied_successor_without_a_verified_transition() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let mallory = Identity::generate().unwrap();
    let before = created_group(&owner, &bob);
    let leave = member_left(&bob, &before);

    // A malicious relay returns a state that looks like an owner-signed
    // successor with an extra attacker member. It has no leave/transfer event
    // that produces it, so the verified repair rejects it.
    let mut forged_membership = leave.state.membership.clone();
    forged_membership
        .members
        .push(syna_core::group::GroupMember::new(
            mallory.syna_id(),
            GroupRole::Admin,
            CREATED_AT + 20,
        ));
    forged_membership
        .members
        .sort_by_key(|member| member.syna_id);
    let forged = forged_membership.sign(&owner).unwrap();
    assert!(matches!(
        repair_owned_group_state_verified(
            &owner,
            &before.to_bytes().unwrap(),
            &forged.to_bytes().unwrap(),
            &leave.event.to_bytes().unwrap(),
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        ),
        Err(GroupError::InvalidSignature)
    ));

    // An attacker cannot substitute its own admin key as the transition
    // signer for the genuine member-signed leave.
    assert!(matches!(
        repair_owned_group_state_verified(
            &owner,
            &before.to_bytes().unwrap(),
            &leave.state.to_bytes().unwrap(),
            &leave.event.to_bytes().unwrap(),
            &owner.signing_public(),
            &mallory.signing_public(),
            REPAIR_AT,
        ),
        Err(GroupError::InvalidSignature)
    ));

    // A relay cannot claim a different predecessor to launder the successor.
    let wrong_previous = created_group(&owner, &mallory);
    assert!(
        repair_owned_group_state_verified(
            &owner,
            &wrong_previous.to_bytes().unwrap(),
            &leave.state.to_bytes().unwrap(),
            &leave.event.to_bytes().unwrap(),
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        )
        .is_err()
    );
}

#[test]
fn tampered_or_structurally_invalid_state_is_rejected() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let before = created_group(&owner, &bob);
    let leave = member_left(&bob, &before);
    let before_bytes = before.to_bytes().unwrap();
    let left_bytes = leave.state.to_bytes().unwrap();
    let event_bytes = leave.event.to_bytes().unwrap();

    assert!(
        repair_owned_group_state_verified(
            &owner,
            &[],
            &left_bytes,
            &event_bytes,
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        )
        .is_err()
    );
    assert!(
        repair_owned_group_state_verified(
            &owner,
            b"not cbor",
            &left_bytes,
            &event_bytes,
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        )
        .is_err()
    );

    let mut truncated = before_bytes.clone();
    truncated.pop();
    assert!(
        repair_owned_group_state_verified(
            &owner,
            &truncated,
            &left_bytes,
            &event_bytes,
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        )
        .is_err()
    );

    let mut duplicate = before.membership.clone();
    duplicate.members.push(duplicate.members[0]);
    duplicate.members.sort_by_key(|member| member.syna_id);
    let duplicate = SignedGroupState {
        membership: duplicate,
        signature: before.signature,
    };
    let duplicate = cbor::encode(&duplicate.to_value().unwrap()).unwrap();
    assert!(matches!(
        repair_owned_group_state_verified(
            &owner,
            &duplicate,
            &left_bytes,
            &event_bytes,
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        ),
        Err(GroupError::DuplicateMember)
    ));

    let mut no_owner = before.membership.clone();
    for member in &mut no_owner.members {
        if member.role == GroupRole::Owner {
            member.role = GroupRole::Member;
        }
    }
    let no_owner = SignedGroupState {
        membership: no_owner,
        signature: before.signature,
    };
    let no_owner = cbor::encode(&no_owner.to_value().unwrap()).unwrap();
    assert!(matches!(
        repair_owned_group_state_verified(
            &owner,
            &no_owner,
            &left_bytes,
            &event_bytes,
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        ),
        Err(GroupError::InvalidOwner)
    ));

    let mut future_version = before.membership.clone();
    future_version.version = GROUP_STATE_VERSION + 1;
    let future_version = SignedGroupState {
        membership: future_version,
        signature: before.signature,
    };
    let future_version = cbor::encode(&future_version.to_value().unwrap()).unwrap();
    assert!(matches!(
        repair_owned_group_state_verified(
            &owner,
            &future_version,
            &left_bytes,
            &event_bytes,
            &owner.signing_public(),
            &bob.signing_public(),
            REPAIR_AT,
        ),
        Err(GroupError::UnsupportedVersion)
    ));
}
