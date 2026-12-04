//! Signed group ownership-transfer tests.
//!
//! Transfer is the only owner-action successor state that a normal owner check
//! must reject: the state names the target as owner while the outgoing owner
//! signs both the event and the successor state. These tests exercise the
//! dedicated transfer verifier and the surrounding role/authority rules.

use syna_core::SynaId;
use syna_core::group::{
    GroupAction, GroupError, GroupEvent, GroupEventAction, GroupEventInfo, GroupId, GroupMember,
    GroupMembership, GroupRole, GroupUpdate, SignedGroupState, repair_owned_group_state_verified,
    transfer_group_owner,
};
use syna_core::identity::Identity;

const CREATED_AT: u64 = 1_700_000_000_000;

fn group_id() -> GroupId {
    GroupId::from_bytes([0x7A; 16])
}

fn state_with(
    owner: &Identity,
    members: &[(&Identity, GroupRole)],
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
            .map(|(member, role)| GroupMember::new(member.syna_id(), *role, CREATED_AT + 1)),
    );
    GroupMembership::new(
        group_id(),
        "Transfer Test",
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
    members: &[(&Identity, GroupRole)],
    epoch: u64,
    revision: u64,
) -> SignedGroupState {
    state_with(owner, members, epoch, revision)
        .sign(owner)
        .expect("owner signs state")
}

fn signed_event(state: &GroupMembership, identity: &Identity, target: SynaId) -> GroupEvent {
    let mut event = GroupEvent::transfer_owner(
        state.group_id,
        state.epoch + 1,
        state.revision + 1,
        identity.syna_id(),
        target,
        state.membership_hash().unwrap(),
        CREATED_AT + 2,
    )
    .unwrap();
    event.sign(identity).unwrap();
    event
}

#[test]
fn transfer_demotes_old_owner_and_promotes_target() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let carol = Identity::generate().unwrap();
    let previous = signed_state(
        &owner,
        &[(&bob, GroupRole::Member), (&carol, GroupRole::Member)],
        4,
        9,
    );
    let previous_hash = previous.membership.membership_hash().unwrap();
    let bob_joined_at = previous
        .membership
        .members
        .iter()
        .find(|member| member.syna_id == bob.syna_id())
        .map(|member| member.joined_at)
        .unwrap();

    let update = transfer_group_owner(
        &owner,
        &previous.to_bytes().unwrap(),
        bob.syna_id(),
        CREATED_AT + 100,
    )
    .unwrap();

    update.event.verify(&owner.signing_public()).unwrap();
    assert_eq!(update.event.action, GroupAction::TransferOwner);
    assert_eq!(update.event.action.as_str(), "transfer_owner");
    assert_eq!(update.event.actor, owner.syna_id());
    assert_eq!(update.event.member, Some(bob.syna_id()));
    assert_eq!(update.event.role, None);
    assert_eq!(update.event.previous_hash, previous_hash);
    assert_eq!(update.event.epoch, 5);
    assert_eq!(update.event.revision, 10);

    update
        .verify_transfer(&previous, &owner.signing_public())
        .unwrap();
    update
        .verify_transfer_with_doc(&previous, &owner_doc(&owner))
        .unwrap();
    update
        .state
        .verify_signed_by(&owner.signing_public())
        .unwrap();

    let successor = &update.state.membership;
    assert_eq!(successor.epoch, 5);
    assert_eq!(successor.revision, 10);
    assert_eq!(successor.updated_at, CREATED_AT + 100);
    assert_eq!(
        successor.owner().map(|member| member.syna_id),
        Some(bob.syna_id())
    );
    assert_eq!(successor.role_of(owner.syna_id()), Some(GroupRole::Admin));
    assert_eq!(successor.role_of(bob.syna_id()), Some(GroupRole::Owner));
    assert_eq!(successor.role_of(carol.syna_id()), Some(GroupRole::Member));
    assert_eq!(
        successor
            .members
            .iter()
            .filter(|member| member.role == GroupRole::Owner)
            .count(),
        1,
        "exactly one owner must remain"
    );
    assert_eq!(
        successor
            .members
            .iter()
            .find(|member| member.syna_id == bob.syna_id())
            .map(|member| member.joined_at),
        Some(bob_joined_at),
        "transfer preserves joined_at"
    );
    assert_eq!(successor.name, previous.membership.name);
    assert_eq!(successor.avatar, previous.membership.avatar);
    assert_ne!(successor.membership_hash().unwrap(), previous_hash);

    // The successor is not a normal owner-signed state: the new owner cannot
    // verify it with its own key, and neither can the outgoing owner because
    // normal verification binds the signature to the state owner.
    assert!(matches!(
        update.state.verify(&bob.signing_public()),
        Err(GroupError::InvalidSignature)
    ));
    assert!(matches!(
        update.state.verify(&owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let decoded = SignedGroupState::from_bytes(&update.state.to_bytes().unwrap()).unwrap();
    assert_eq!(decoded, update.state);
    GroupUpdate {
        state: decoded,
        event: GroupEvent::from_bytes(&update.event.to_bytes().unwrap()).unwrap(),
    }
    .verify_transfer(&previous, &owner.signing_public())
    .unwrap();

    let info = GroupEventInfo::verify(
        1,
        group_id(),
        &update.event.to_bytes().unwrap(),
        owner.syna_id(),
        &owner.signing_public(),
    )
    .unwrap();
    assert_eq!(info.action, GroupEventAction::TransferOwner);
    assert_eq!(info.action.as_str(), "transfer_owner");
    assert_eq!(info.member, Some(bob.syna_id()));
    assert_eq!(info.role, None);
}

#[test]
fn only_the_current_owner_can_transfer() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let carol = Identity::generate().unwrap();
    let previous = signed_state(
        &owner,
        &[(&bob, GroupRole::Member), (&carol, GroupRole::Member)],
        0,
        0,
    );

    assert!(matches!(
        transfer_group_owner(
            &bob,
            &previous.to_bytes().unwrap(),
            carol.syna_id(),
            CREATED_AT + 1,
        ),
        Err(GroupError::NotOwner)
    ));

    let mut event = GroupEvent::transfer_owner(
        previous.membership.group_id,
        previous.membership.epoch + 1,
        previous.membership.revision + 1,
        bob.syna_id(),
        carol.syna_id(),
        previous.membership.membership_hash().unwrap(),
        CREATED_AT + 1,
    )
    .unwrap();
    event.sign(&bob).unwrap();
    event.verify(&bob.signing_public()).unwrap();
    assert!(matches!(
        previous
            .membership
            .verify_and_apply_event(&event, &bob.signing_public()),
        Err(GroupError::NotOwner)
    ));

    let update = GroupUpdate {
        state: previous.clone(),
        event,
    };
    assert!(matches!(
        update.verify_transfer(&previous, &bob.signing_public()),
        Err(GroupError::NotOwner)
    ));
}

#[test]
fn transfer_rejects_unknown_and_self_targets() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let stranger = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[(&bob, GroupRole::Member)], 0, 0);
    let state_bytes = previous.to_bytes().unwrap();

    assert!(matches!(
        transfer_group_owner(&owner, &state_bytes, owner.syna_id(), CREATED_AT + 1),
        Err(GroupError::InvalidAction)
    ));
    assert!(matches!(
        transfer_group_owner(&owner, &state_bytes, stranger.syna_id(), CREATED_AT + 1),
        Err(GroupError::UnknownMember)
    ));

    assert!(matches!(
        GroupEvent::transfer_owner(
            previous.membership.group_id,
            previous.membership.epoch + 1,
            previous.membership.revision + 1,
            owner.syna_id(),
            owner.syna_id(),
            previous.membership.membership_hash().unwrap(),
            CREATED_AT + 1,
        ),
        Err(GroupError::InvalidAction)
    ));

    let unknown_event = signed_event(&previous.membership, &owner, stranger.syna_id());
    assert!(matches!(
        previous
            .membership
            .verify_and_apply_event(&unknown_event, &owner.signing_public()),
        Err(GroupError::UnknownMember)
    ));
}

#[test]
fn transfer_rejects_stale_epoch_revision_and_replay() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[(&bob, GroupRole::Member)], 2, 7);
    let update = transfer_group_owner(
        &owner,
        &previous.to_bytes().unwrap(),
        bob.syna_id(),
        CREATED_AT + 1,
    )
    .unwrap();

    let mut stale = update.event.clone();
    stale.previous_hash = [0xAB; 32];
    stale.sign(&owner).unwrap();
    assert!(matches!(
        previous
            .membership
            .verify_and_apply_event(&stale, &owner.signing_public()),
        Err(GroupError::PreviousHash)
    ));

    let mut wrong_epoch = update.event.clone();
    wrong_epoch.epoch += 1;
    wrong_epoch.sign(&owner).unwrap();
    assert!(matches!(
        previous
            .membership
            .verify_and_apply_event(&wrong_epoch, &owner.signing_public()),
        Err(GroupError::Rollback)
    ));

    let mut unsigned_wrong_epoch = update.event.clone();
    unsigned_wrong_epoch.epoch += 1;
    unsigned_wrong_epoch.signature = [0; 64];
    assert!(matches!(
        previous
            .membership
            .verify_and_apply_event(&unsigned_wrong_epoch, &owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    // A structurally valid but re-signed event with a two-step epoch cannot
    // apply because epoch/revision must advance by exactly one.
    let mut two_steps = GroupEvent::transfer_owner(
        previous.membership.group_id,
        previous.membership.epoch + 2,
        previous.membership.revision + 2,
        owner.syna_id(),
        bob.syna_id(),
        previous.membership.membership_hash().unwrap(),
        CREATED_AT + 2,
    )
    .unwrap();
    two_steps.sign(&owner).unwrap();
    assert!(matches!(
        previous
            .membership
            .verify_and_apply_event(&two_steps, &owner.signing_public()),
        Err(GroupError::Rollback)
    ));

    // Replaying the same transfer against its immediate successor is rejected
    // because the successor's owner is now the target, not the event actor.
    assert!(matches!(
        update.state.membership.apply_event(&update.event),
        Err(GroupError::NotOwner)
    ));
    assert!(matches!(
        update.verify_transfer(&update.state, &owner.signing_public()),
        Err(GroupError::NotOwner)
    ));

    // After a transfer back, the outgoing owner is the owner again and an old
    // transfer event has a stale previous hash.
    let mut rename = GroupEvent::update_name(
        update.state.membership.group_id,
        update.state.membership.epoch,
        update.state.membership.revision + 1,
        bob.syna_id(),
        "Owner rename",
        update.state.membership.membership_hash().unwrap(),
        CREATED_AT + 2,
    )
    .unwrap();
    rename.sign(&bob).unwrap();
    let renamed = update
        .state
        .membership
        .verify_and_apply_event(&rename, &bob.signing_public())
        .unwrap()
        .sign(&bob)
        .unwrap();
    let back = transfer_group_owner(
        &bob,
        &renamed.to_bytes().unwrap(),
        owner.syna_id(),
        CREATED_AT + 3,
    )
    .unwrap();
    assert!(matches!(
        back.state.membership.apply_event(&update.event),
        Err(GroupError::PreviousHash)
    ));
}

#[test]
fn transfer_state_signatures_are_bound_to_the_previous_owner() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[(&bob, GroupRole::Member)], 0, 0);
    let update = transfer_group_owner(
        &owner,
        &previous.to_bytes().unwrap(),
        bob.syna_id(),
        CREATED_AT + 1,
    )
    .unwrap();

    // The new owner may sign a normal successor state for itself, but that
    // state did not come from the transfer verifier's required signer.
    let mut signed_by_target = update.clone();
    signed_by_target.state = update
        .state
        .membership
        .sign(&bob)
        .expect("new owner can sign its own state");
    assert!(matches!(
        signed_by_target.verify_transfer(&previous, &owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut bad_signature = update.clone();
    bad_signature.state.signature[0] ^= 1;
    assert!(matches!(
        bad_signature.verify_transfer(&previous, &owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut tampered_state = update.clone();
    tampered_state.state.membership.name = "Mallory".to_owned();
    assert!(matches!(
        tampered_state.verify_transfer(&previous, &owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut tampered_event = update.clone();
    tampered_event.event.timestamp += 1;
    assert!(matches!(
        tampered_event.verify_transfer(&previous, &owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    // Verifying with the target key instead of the outgoing owner key fails:
    // both signatures are bound to the previous owner.
    assert!(matches!(
        update.verify_transfer(&previous, &bob.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut event_by_target = update.clone();
    event_by_target.event.signature = [0; 64];
    assert!(matches!(
        event_by_target.verify_transfer(&previous, &owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let wrong_previous = signed_state(&bob, &[(&owner, GroupRole::Member)], 0, 0);
    assert!(matches!(
        update.verify_transfer(&wrong_previous, &owner.signing_public()),
        Err(GroupError::NotOwner)
    ));
}

#[test]
fn transfer_back_and_old_owner_loses_owner_controls() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[(&bob, GroupRole::Member)], 0, 0);
    let update = transfer_group_owner(
        &owner,
        &previous.to_bytes().unwrap(),
        bob.syna_id(),
        CREATED_AT + 1,
    )
    .unwrap();
    let successor = &update.state.membership;

    // Once admin, the outgoing owner cannot remove the new owner, but it may
    // rename the group and signs that successor itself.
    let mut remove_new_owner = GroupEvent::remove(
        successor.group_id,
        successor.epoch + 1,
        successor.revision + 1,
        owner.syna_id(),
        bob.syna_id(),
        successor.membership_hash().unwrap(),
        CREATED_AT + 2,
    )
    .unwrap();
    remove_new_owner.sign(&owner).unwrap();
    assert!(matches!(
        successor.verify_and_apply_event(&remove_new_owner, &owner.signing_public()),
        Err(GroupError::CannotRemoveOwner)
    ));

    let mut rename_by_admin = GroupEvent::update_name(
        successor.group_id,
        successor.epoch,
        successor.revision + 1,
        owner.syna_id(),
        "Admin rename",
        successor.membership_hash().unwrap(),
        CREATED_AT + 2,
    )
    .unwrap();
    rename_by_admin.sign(&owner).unwrap();
    let admin_renamed = successor
        .verify_and_apply_event(&rename_by_admin, &owner.signing_public())
        .unwrap();
    let admin_renamed_signed =
        SignedGroupState::sign_admin(&admin_renamed, &owner, &rename_by_admin).unwrap();
    let admin_rename_update = GroupUpdate {
        state: admin_renamed_signed.clone(),
        event: rename_by_admin,
    };
    admin_rename_update
        .verify_admin(&update.state, &owner.signing_public())
        .expect("admin rename verifies with the admin transition");
    assert!(matches!(
        successor.apply_event(&remove_new_owner),
        Err(GroupError::CannotRemoveOwner)
    ));

    // The new owner can only re-sign a successor whose predecessor and
    // leave/transfer transition verify. An admin-signed rename successor is
    // not a repair input.
    assert!(matches!(
        repair_owned_group_state_verified(
            &bob,
            &update.state.to_bytes().unwrap(),
            &admin_renamed_signed.to_bytes().unwrap(),
            &admin_rename_update.event.to_bytes().unwrap(),
            &owner.signing_public(),
            &owner.signing_public(),
            CREATED_AT + 3,
        ),
        Err(GroupError::InvalidSignature)
    ));

    // The new owner re-signs the verified transfer successor and then transfers
    // ownership back.
    let repaired = repair_owned_group_state_verified(
        &bob,
        &previous.to_bytes().unwrap(),
        &update.state.to_bytes().unwrap(),
        &update.event.to_bytes().unwrap(),
        &owner.signing_public(),
        &owner.signing_public(),
        CREATED_AT + 3,
    )
    .unwrap();
    let renamed_signed = repaired.state;

    let back = transfer_group_owner(
        &bob,
        &renamed_signed.to_bytes().unwrap(),
        owner.syna_id(),
        CREATED_AT + 4,
    )
    .unwrap();
    back.verify_transfer(&renamed_signed, &bob.signing_public())
        .unwrap();
    assert_eq!(
        back.state.membership.owner().map(|member| member.syna_id),
        Some(owner.syna_id())
    );
    assert_eq!(
        back.state.membership.role_of(bob.syna_id()),
        Some(GroupRole::Admin)
    );

    // The restored owner can remove the former owner, now an admin.
    let mut remove_admin = GroupEvent::remove(
        back.state.membership.group_id,
        back.state.membership.epoch + 1,
        back.state.membership.revision + 1,
        owner.syna_id(),
        bob.syna_id(),
        back.state.membership.membership_hash().unwrap(),
        CREATED_AT + 5,
    )
    .unwrap();
    remove_admin.sign(&owner).unwrap();
    let removed = back
        .state
        .membership
        .verify_and_apply_event(&remove_admin, &owner.signing_public())
        .unwrap();
    assert!(!removed.has_member(bob.syna_id()));
    assert_eq!(
        removed.owner().map(|member| member.syna_id),
        Some(owner.syna_id())
    );
}

#[test]
fn fifty_member_transfer_keeps_one_owner() {
    let owner = Identity::generate().unwrap();
    let members: Vec<Identity> = (0..49).map(|_| Identity::generate().unwrap()).collect();
    let roles: Vec<(&Identity, GroupRole)> = members
        .iter()
        .enumerate()
        .map(|(index, member)| {
            (
                member,
                if index == 0 {
                    GroupRole::Admin
                } else {
                    GroupRole::Member
                },
            )
        })
        .collect();
    let previous = signed_state(&owner, &roles, 0, 0);
    assert_eq!(previous.membership.members.len(), 50);

    let update = transfer_group_owner(
        &owner,
        &previous.to_bytes().unwrap(),
        members[1].syna_id(),
        CREATED_AT + 1,
    )
    .unwrap();
    update
        .verify_transfer(&previous, &owner.signing_public())
        .unwrap();
    assert_eq!(update.state.membership.members.len(), 50);
    assert_eq!(
        update
            .state
            .membership
            .members
            .iter()
            .filter(|member| member.role == GroupRole::Owner)
            .count(),
        1
    );
    assert_eq!(
        update.state.membership.role_of(owner.syna_id()),
        Some(GroupRole::Admin)
    );
    assert_eq!(
        update.state.membership.role_of(members[1].syna_id()),
        Some(GroupRole::Owner)
    );
    assert_eq!(
        update.state.membership.role_of(members[0].syna_id()),
        Some(GroupRole::Admin),
        "a pre-existing admin stays admin"
    );
}

#[test]
fn sign_transfer_requires_demotion_and_matching_event() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[(&bob, GroupRole::Member)], 0, 0);
    let update = transfer_group_owner(
        &owner,
        &previous.to_bytes().unwrap(),
        bob.syna_id(),
        CREATED_AT + 1,
    )
    .unwrap();

    // A successor that still names the outgoing owner fails the explicit
    // demotion requirement in sign_transfer.
    let mut not_demoted = update.state.membership.clone();
    for member in &mut not_demoted.members {
        if member.syna_id == owner.syna_id() {
            member.role = GroupRole::Member;
        }
    }
    assert!(matches!(
        SignedGroupState::sign_transfer(&not_demoted, &owner, &update.event),
        Err(GroupError::NotOwner)
    ));

    assert!(matches!(
        SignedGroupState::sign_transfer(&update.state.membership, &bob, &update.event),
        Err(GroupError::NotActor)
    ));

    let mut rename = GroupEvent::update_name(
        update.state.membership.group_id,
        update.state.membership.epoch,
        update.state.membership.revision + 1,
        owner.syna_id(),
        "Not a transfer",
        update.state.membership.membership_hash().unwrap(),
        CREATED_AT + 2,
    )
    .unwrap();
    rename.sign(&owner).unwrap();
    assert!(matches!(
        SignedGroupState::sign_transfer(&update.state.membership, &owner, &rename),
        Err(GroupError::InvalidAction)
    ));
}

fn owner_doc(owner: &Identity) -> syna_core::identity::IdentityDoc {
    owner.document("Owner", None, 0, CREATED_AT).unwrap()
}
