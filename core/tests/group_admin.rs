//! Delegated group-admin tests.
//!
//! Admins may add/remove ordinary members, rename the group, and change its
//! avatar. They cannot add or remove admins, remove the owner, change roles, or
//! transfer ownership. Admin successors are signed by the admin while the
//! signed state keeps the original owner.

use syna_core::SynaId;
use syna_core::group::{
    GroupAction, GroupError, GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole,
    GroupUpdate, SignedGroupState, set_group_member_role,
};
use syna_core::identity::{AvatarRef, Identity};

const CREATED_AT: u64 = 1_700_000_000_000;

fn group_id() -> GroupId {
    GroupId::from_bytes([0x5A; 16])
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
        "Admin Test",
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

fn admin_update(previous: &SignedGroupState, admin: &Identity, event: GroupEvent) -> GroupUpdate {
    event.verify(&admin.signing_public()).unwrap();
    let updated = previous.membership.apply_event(&event).unwrap();
    let state = SignedGroupState::sign_admin(&updated, admin, &event).unwrap();
    GroupUpdate { state, event }
}

fn add_event(
    previous: &GroupMembership,
    actor: &Identity,
    target: SynaId,
    role: GroupRole,
) -> GroupEvent {
    let mut event = GroupEvent::add(
        previous.group_id,
        previous.epoch + 1,
        previous.revision + 1,
        actor.syna_id(),
        target,
        role,
        previous.membership_hash().unwrap(),
        CREATED_AT + 10,
    )
    .unwrap();
    event.sign(actor).unwrap();
    event
}

fn remove_event(previous: &GroupMembership, actor: &Identity, target: SynaId) -> GroupEvent {
    let mut event = GroupEvent::remove(
        previous.group_id,
        previous.epoch + 1,
        previous.revision + 1,
        actor.syna_id(),
        target,
        previous.membership_hash().unwrap(),
        CREATED_AT + 10,
    )
    .unwrap();
    event.sign(actor).unwrap();
    event
}

#[test]
fn owner_promotes_and_demotes_admins() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let carol = Identity::generate().unwrap();
    let previous = signed_state(
        &owner,
        &[(&bob, GroupRole::Member), (&carol, GroupRole::Member)],
        0,
        0,
    );

    let promoted = set_group_member_role(
        &owner,
        &previous.to_bytes().unwrap(),
        bob.syna_id(),
        GroupRole::Admin,
        CREATED_AT + 10,
    )
    .unwrap();
    assert_eq!(promoted.event.action, GroupAction::RoleChange);
    assert_eq!(promoted.event.action.as_str(), "role_change");
    assert_eq!(promoted.event.action.as_u64(), 8);
    assert_eq!(GroupAction::from_u64(8).unwrap(), GroupAction::RoleChange);
    assert_eq!(promoted.event.member, Some(bob.syna_id()));
    assert_eq!(promoted.event.role, Some(GroupRole::Admin));
    assert_eq!(promoted.event.epoch, 1);
    assert_eq!(promoted.event.revision, 1);
    promoted
        .state
        .verify(&owner.signing_public())
        .expect("owner-signed successor");
    assert_eq!(
        promoted.state.membership.role_of(bob.syna_id()),
        Some(GroupRole::Admin)
    );

    let encoded = promoted.event.to_bytes().unwrap();
    assert_eq!(GroupEvent::from_bytes(&encoded).unwrap(), promoted.event);

    let demoted = set_group_member_role(
        &owner,
        &promoted.state.to_bytes().unwrap(),
        bob.syna_id(),
        GroupRole::Member,
        CREATED_AT + 11,
    )
    .unwrap();
    assert_eq!(demoted.event.role, Some(GroupRole::Member));
    assert_eq!(
        demoted.state.membership.role_of(bob.syna_id()),
        Some(GroupRole::Member)
    );
    assert_eq!(
        demoted
            .state
            .membership
            .owner()
            .map(|member| member.syna_id),
        Some(owner.syna_id())
    );
    assert_eq!(
        demoted
            .state
            .membership
            .members
            .iter()
            .filter(|member| member.role == GroupRole::Owner)
            .count(),
        1
    );
}

#[test]
fn admin_adds_and_removes_ordinary_members() {
    let owner = Identity::generate().unwrap();
    let admin = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let carol = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[(&admin, GroupRole::Admin)], 2, 5);

    let add = add_event(
        &previous.membership,
        &admin,
        bob.syna_id(),
        GroupRole::Member,
    );
    let added = admin_update(&previous, &admin, add);
    added
        .verify_admin(&previous, &admin.signing_public())
        .unwrap();
    assert_eq!(
        added.state.membership.owner().map(|member| member.syna_id),
        Some(owner.syna_id())
    );
    assert_eq!(
        added.state.membership.role_of(admin.syna_id()),
        Some(GroupRole::Admin)
    );
    assert_eq!(
        added.state.membership.role_of(bob.syna_id()),
        Some(GroupRole::Member)
    );
    assert!(matches!(
        added.state.verify(&owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));
    added
        .state
        .verify_signed_by(&admin.signing_public())
        .unwrap();

    let remove = remove_event(&added.state.membership, &admin, bob.syna_id());
    let removed = admin_update(&added.state, &admin, remove);
    removed
        .verify_admin(&added.state, &admin.signing_public())
        .unwrap();
    assert!(!removed.state.membership.has_member(bob.syna_id()));
    assert_eq!(
        removed.state.membership.role_of(admin.syna_id()),
        Some(GroupRole::Admin)
    );

    // The admin cannot add an admin, even though the role wire value is valid.
    let add_admin = add_event(
        &removed.state.membership,
        &admin,
        carol.syna_id(),
        GroupRole::Admin,
    );
    let err = removed
        .state
        .membership
        .apply_event(&add_admin)
        .unwrap_err();
    assert!(matches!(err, GroupError::NotAuthorized));
}

#[test]
fn admin_renames_and_updates_avatar() {
    let owner = Identity::generate().unwrap();
    let admin = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[(&admin, GroupRole::Admin)], 0, 0);

    let mut rename = GroupEvent::update_name(
        group_id(),
        previous.membership.epoch,
        previous.membership.revision + 1,
        admin.syna_id(),
        "Renamed by admin",
        previous.membership.membership_hash().unwrap(),
        CREATED_AT + 10,
    )
    .unwrap();
    rename.sign(&admin).unwrap();
    let renamed = admin_update(&previous, &admin, rename);
    renamed
        .verify_admin(&previous, &admin.signing_public())
        .unwrap();
    assert_eq!(renamed.state.membership.name, "Renamed by admin");
    assert_eq!(renamed.state.membership.epoch, previous.membership.epoch);

    let avatar = AvatarRef {
        id: [0x31; 16],
        hash: [0x44; 32],
    };
    let mut update_avatar = GroupEvent::update_avatar(
        group_id(),
        renamed.state.membership.epoch,
        renamed.state.membership.revision + 1,
        admin.syna_id(),
        Some(avatar),
        renamed.state.membership.membership_hash().unwrap(),
        CREATED_AT + 11,
    )
    .unwrap();
    update_avatar.sign(&admin).unwrap();
    let with_avatar = admin_update(&renamed.state, &admin, update_avatar);
    with_avatar
        .verify_admin(&renamed.state, &admin.signing_public())
        .unwrap();
    assert_eq!(with_avatar.state.membership.avatar, Some(avatar));
    assert_eq!(
        with_avatar
            .state
            .membership
            .owner()
            .map(|member| member.syna_id),
        Some(owner.syna_id())
    );
}

#[test]
fn admin_cannot_remove_admin_owner_or_self() {
    let owner = Identity::generate().unwrap();
    let admin = Identity::generate().unwrap();
    let second_admin = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(
        &owner,
        &[
            (&admin, GroupRole::Admin),
            (&second_admin, GroupRole::Admin),
            (&bob, GroupRole::Member),
        ],
        0,
        0,
    );

    let remove_admin = remove_event(&previous.membership, &admin, second_admin.syna_id());
    assert!(matches!(
        previous.membership.apply_event(&remove_admin),
        Err(GroupError::AdminCannotRemoveAdmin)
    ));

    let remove_owner = remove_event(&previous.membership, &admin, owner.syna_id());
    assert!(matches!(
        previous.membership.apply_event(&remove_owner),
        Err(GroupError::CannotRemoveOwner)
    ));

    let remove_self = remove_event(&previous.membership, &admin, admin.syna_id());
    assert!(matches!(
        previous.membership.apply_event(&remove_self),
        Err(GroupError::InvalidAction)
    ));

    // An ordinary member is not an authorized actor at all.
    let remove_by_member = remove_event(&previous.membership, &bob, owner.syna_id());
    assert!(matches!(
        previous.membership.apply_event(&remove_by_member),
        Err(GroupError::NotAuthorized)
    ));
    let remove_member_by_member = remove_event(&previous.membership, &bob, admin.syna_id());
    assert!(matches!(
        previous.membership.apply_event(&remove_member_by_member),
        Err(GroupError::NotAuthorized)
    ));
}

#[test]
fn admin_cannot_change_roles_or_transfer_ownership() {
    let owner = Identity::generate().unwrap();
    let admin = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(
        &owner,
        &[(&admin, GroupRole::Admin), (&bob, GroupRole::Member)],
        0,
        0,
    );

    let mut promote = GroupEvent::role_change(
        group_id(),
        previous.membership.epoch + 1,
        previous.membership.revision + 1,
        admin.syna_id(),
        bob.syna_id(),
        GroupRole::Admin,
        previous.membership.membership_hash().unwrap(),
        CREATED_AT + 10,
    )
    .unwrap();
    promote.sign(&admin).unwrap();
    assert!(matches!(
        previous.membership.apply_event(&promote),
        Err(GroupError::NotOwner)
    ));
    let mut fake_successor = previous.membership.clone();
    fake_successor.epoch += 1;
    fake_successor.revision += 1;
    assert!(matches!(
        SignedGroupState::sign_admin(&fake_successor, &admin, &promote),
        Err(GroupError::InvalidAction)
    ));

    let mut transfer = GroupEvent::transfer_owner(
        group_id(),
        previous.membership.epoch + 1,
        previous.membership.revision + 1,
        admin.syna_id(),
        bob.syna_id(),
        previous.membership.membership_hash().unwrap(),
        CREATED_AT + 10,
    )
    .unwrap();
    transfer.sign(&admin).unwrap();
    assert!(matches!(
        previous.membership.apply_event(&transfer),
        Err(GroupError::NotOwner)
    ));
    let update = GroupUpdate {
        state: previous.clone(),
        event: transfer,
    };
    assert!(matches!(
        update.verify_admin(&previous, &admin.signing_public()),
        Err(GroupError::InvalidAction)
    ));

    // Owner-only helpers reject an admin caller before signing anything.
    assert!(matches!(
        set_group_member_role(
            &admin,
            &previous.to_bytes().unwrap(),
            bob.syna_id(),
            GroupRole::Admin,
            CREATED_AT + 11,
        ),
        Err(GroupError::NotOwner)
    ));
    assert!(matches!(
        set_group_member_role(
            &owner,
            &previous.to_bytes().unwrap(),
            owner.syna_id(),
            GroupRole::Admin,
            CREATED_AT + 11,
        ),
        Err(GroupError::InvalidAction)
    ));
}

#[test]
fn role_change_rejects_self_stale_replay_and_unknown_targets() {
    let owner = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let stranger = Identity::generate().unwrap();
    let previous = signed_state(&owner, &[(&bob, GroupRole::Member)], 3, 8);

    assert!(matches!(
        GroupEvent::role_change(
            group_id(),
            4,
            9,
            owner.syna_id(),
            owner.syna_id(),
            GroupRole::Admin,
            previous.membership.membership_hash().unwrap(),
            CREATED_AT + 10,
        ),
        Err(GroupError::InvalidAction)
    ));
    assert!(matches!(
        GroupEvent::role_change(
            group_id(),
            4,
            9,
            owner.syna_id(),
            bob.syna_id(),
            GroupRole::Owner,
            previous.membership.membership_hash().unwrap(),
            CREATED_AT + 10,
        ),
        Err(GroupError::InvalidAction)
    ));
    assert!(matches!(
        set_group_member_role(
            &owner,
            &previous.to_bytes().unwrap(),
            bob.syna_id(),
            GroupRole::Member,
            CREATED_AT + 10,
        ),
        Err(GroupError::RoleUnchanged)
    ));
    assert!(matches!(
        set_group_member_role(
            &owner,
            &previous.to_bytes().unwrap(),
            stranger.syna_id(),
            GroupRole::Admin,
            CREATED_AT + 10,
        ),
        Err(GroupError::UnknownMember)
    ));

    let promoted = set_group_member_role(
        &owner,
        &previous.to_bytes().unwrap(),
        bob.syna_id(),
        GroupRole::Admin,
        CREATED_AT + 10,
    )
    .unwrap();

    let mut stale = promoted.event.clone();
    stale.previous_hash = [0xAB; 32];
    stale.sign(&owner).unwrap();
    assert!(matches!(
        previous.membership.apply_event(&stale),
        Err(GroupError::PreviousHash)
    ));

    // Replaying the exact event against its successor is stale.
    assert!(matches!(
        promoted.state.membership.apply_event(&promoted.event),
        Err(GroupError::PreviousHash)
    ));

    let mut wrong_epoch = promoted.event.clone();
    wrong_epoch.epoch += 1;
    wrong_epoch.sign(&owner).unwrap();
    assert!(matches!(
        previous.membership.apply_event(&wrong_epoch),
        Err(GroupError::Rollback)
    ));
}

#[test]
fn admin_state_signature_is_bound_to_event_and_previous_state() {
    let owner = Identity::generate().unwrap();
    let admin = Identity::generate().unwrap();
    let other_admin = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let previous = signed_state(
        &owner,
        &[(&admin, GroupRole::Admin), (&other_admin, GroupRole::Admin)],
        0,
        0,
    );
    let add = add_event(
        &previous.membership,
        &admin,
        bob.syna_id(),
        GroupRole::Member,
    );
    let added = admin_update(&previous, &admin, add);

    added
        .verify_admin(&previous, &admin.signing_public())
        .unwrap();
    assert!(matches!(
        added.verify_admin(&previous, &owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));
    assert!(matches!(
        added.verify_admin(&previous, &other_admin.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut tampered_state = added.clone();
    tampered_state.state.membership.name = "Mallory".to_owned();
    assert!(matches!(
        tampered_state.verify_admin(&previous, &admin.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut tampered_event = added.clone();
    tampered_event.event.timestamp += 1;
    assert!(matches!(
        tampered_event.verify_admin(&previous, &admin.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    let mut bad_signature = added.clone();
    bad_signature.state.signature[0] ^= 1;
    assert!(matches!(
        bad_signature.verify_admin(&previous, &admin.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    // An admin-signed state is not accepted by the normal owner verifier.
    assert!(matches!(
        added.state.verify(&owner.signing_public()),
        Err(GroupError::InvalidSignature)
    ));

    // A state signed by the admin but with a changed owner is rejected by the
    // predecessor-bound transition even if the signature itself is valid.
    let mut changed_owner = added.state.membership.clone();
    for member in &mut changed_owner.members {
        if member.syna_id == admin.syna_id() {
            member.role = GroupRole::Owner;
        }
        if member.syna_id == owner.syna_id() {
            member.role = GroupRole::Member;
        }
    }
    let changed_owner_state = changed_owner.sign(&admin).unwrap();
    let changed_owner_update = GroupUpdate {
        state: changed_owner_state,
        event: added.event.clone(),
    };
    assert!(matches!(
        changed_owner_update.verify_admin(&previous, &admin.signing_public()),
        Err(GroupError::InvalidOwner)
    ));

    // Verification against a different preceding state fails the transition.
    let wrong_previous = signed_state(&owner, &[(&admin, GroupRole::Admin)], 0, 1);
    assert!(matches!(
        added.verify_admin(&wrong_previous, &admin.signing_public()),
        Err(GroupError::PreviousHash)
    ));

    // An admin-signed state can be checked with an independently authenticated
    // owner and (optionally) the local member binding.
    added
        .verify_admin_state_with_context(&admin.signing_public(), owner.syna_id(), None)
        .expect("admin-signed state verifies with an owner binding");
    assert!(matches!(
        added.verify_admin_state_with_context(&owner.signing_public(), owner.syna_id(), None),
        Err(GroupError::InvalidSignature)
    ));
    let mut bootstrap_tampered = added.clone();
    bootstrap_tampered.state.membership.name = "Mallory".to_owned();
    assert!(matches!(
        bootstrap_tampered.verify_admin_state_with_context(
            &admin.signing_public(),
            owner.syna_id(),
            None
        ),
        Err(GroupError::InvalidSignature)
    ));
}

#[test]
fn admin_bootstrap_verifier_checks_event_against_successor() {
    let owner = Identity::generate().unwrap();
    let admin = Identity::generate().unwrap();
    let accomplice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let carol = Identity::generate().unwrap();
    let previous = signed_state(
        &owner,
        &[(&admin, GroupRole::Admin), (&accomplice, GroupRole::Member)],
        4,
        7,
    );
    let add = add_event(
        &previous.membership,
        &admin,
        bob.syna_id(),
        GroupRole::Member,
    );
    let added = admin_update(&previous, &admin, add);

    // A genuine admin-signed state is accepted with an explicit owner binding.
    added
        .verify_admin_state_with_context(&admin.signing_public(), owner.syna_id(), None)
        .expect("admin-signed state verifies with an owner binding");
    added
        .verify_admin_state_with_context(
            &admin.signing_public(),
            owner.syna_id(),
            Some(bob.syna_id()),
        )
        .expect("bound bootstrap verifies");

    // A valid admin signature cannot smuggle in a different owner.
    let mut changed_owner = added.state.membership.clone();
    for member in &mut changed_owner.members {
        if member.syna_id == accomplice.syna_id() {
            member.role = GroupRole::Owner;
        }
        if member.syna_id == owner.syna_id() {
            member.role = GroupRole::Member;
        }
    }
    let forged_owner_state =
        SignedGroupState::sign_admin(&changed_owner, &admin, &added.event).unwrap();
    let forged_owner = GroupUpdate {
        state: forged_owner_state,
        event: added.event.clone(),
    };
    assert!(matches!(
        forged_owner.verify_admin_state_with_context(
            &admin.signing_public(),
            owner.syna_id(),
            Some(bob.syna_id()),
        ),
        Err(GroupError::InvalidOwner)
    ));
    assert!(matches!(
        added.verify_admin_state_with_context(
            &admin.signing_public(),
            accomplice.syna_id(),
            Some(bob.syna_id()),
        ),
        Err(GroupError::InvalidOwner)
    ));

    // The add target must be the local new member, must be present, and must
    // carry the event role and join time.
    assert!(matches!(
        added.verify_admin_state_with_context(
            &admin.signing_public(),
            owner.syna_id(),
            Some(accomplice.syna_id()),
        ),
        Err(GroupError::NotAuthorized)
    ));
    let missing_target = add_event(
        &previous.membership,
        &admin,
        carol.syna_id(),
        GroupRole::Member,
    );
    let missing_target_update = GroupUpdate {
        state: added.state.clone(),
        event: missing_target,
    };
    assert!(matches!(
        missing_target_update.verify_admin_state_with_context(
            &admin.signing_public(),
            owner.syna_id(),
            None
        ),
        Err(GroupError::UnknownMember)
    ));
    let mut wrong_join_time = added.state.membership.clone();
    for member in &mut wrong_join_time.members {
        if member.syna_id == bob.syna_id() {
            member.joined_at += 1;
        }
    }
    let wrong_join_state =
        SignedGroupState::sign_admin(&wrong_join_time, &admin, &added.event).unwrap();
    let wrong_join_update = GroupUpdate {
        state: wrong_join_state,
        event: added.event.clone(),
    };
    assert!(matches!(
        wrong_join_update.verify_admin_state_with_context(
            &admin.signing_public(),
            owner.syna_id(),
            None
        ),
        Err(GroupError::InvalidMembership)
    ));

    // A remove event must not leave its target in the successor.
    let remove = remove_event(&added.state.membership, &admin, bob.syna_id());
    let mut still_present = added.state.membership.clone();
    still_present.epoch = remove.epoch;
    still_present.revision = remove.revision;
    still_present.updated_at = remove.timestamp.max(still_present.updated_at);
    let still_present_state =
        SignedGroupState::sign_admin(&still_present, &admin, &remove).unwrap();
    let still_present_update = GroupUpdate {
        state: still_present_state,
        event: remove,
    };
    assert!(matches!(
        still_present_update.verify_admin_state_with_context(
            &admin.signing_public(),
            owner.syna_id(),
            None
        ),
        Err(GroupError::InvalidMembership)
    ));
    let valid_remove = remove_event(&added.state.membership, &admin, bob.syna_id());
    let removed = admin_update(&added.state, &admin, valid_remove);
    removed
        .verify_admin_state_with_context(
            &admin.signing_public(),
            owner.syna_id(),
            Some(accomplice.syna_id()),
        )
        .expect("matching remove bootstrap verifies");

    // A rename event must match the successor name, and a valid rename state
    // is accepted.
    let mut rename = GroupEvent::update_name(
        group_id(),
        added.state.membership.epoch,
        added.state.membership.revision + 1,
        admin.syna_id(),
        "Honest Name",
        added.state.membership.membership_hash().unwrap(),
        CREATED_AT + 20,
    )
    .unwrap();
    rename.sign(&admin).unwrap();
    let mut renamed = added.state.membership.clone();
    renamed.epoch = rename.epoch;
    renamed.revision = rename.revision;
    renamed.updated_at = rename.timestamp.max(renamed.updated_at);
    renamed.name = "Forged Name".to_owned();
    let renamed_state = SignedGroupState::sign_admin(&renamed, &admin, &rename).unwrap();
    let bad_rename = GroupUpdate {
        state: renamed_state,
        event: rename.clone(),
    };
    assert!(matches!(
        bad_rename.verify_admin_state_with_context(&admin.signing_public(), owner.syna_id(), None),
        Err(GroupError::InvalidMembership)
    ));
    renamed.name = "Honest Name".to_owned();
    let good_rename_state = SignedGroupState::sign_admin(&renamed, &admin, &rename).unwrap();
    GroupUpdate {
        state: good_rename_state,
        event: rename,
    }
    .verify_admin_state_with_context(&admin.signing_public(), owner.syna_id(), None)
    .expect("matching rename bootstrap verifies");

    // An avatar event must match the successor avatar, and a valid avatar
    // state is accepted.
    let avatar_a = AvatarRef {
        id: [0x51; 16],
        hash: [0x62; 32],
    };
    let avatar_b = AvatarRef {
        id: [0x73; 16],
        hash: [0x84; 32],
    };
    let mut avatar_event = GroupEvent::update_avatar(
        group_id(),
        added.state.membership.epoch,
        added.state.membership.revision + 1,
        admin.syna_id(),
        Some(avatar_a),
        added.state.membership.membership_hash().unwrap(),
        CREATED_AT + 21,
    )
    .unwrap();
    avatar_event.sign(&admin).unwrap();
    let mut avatar_membership = added.state.membership.clone();
    avatar_membership.epoch = avatar_event.epoch;
    avatar_membership.revision = avatar_event.revision;
    avatar_membership.updated_at = avatar_event.timestamp.max(avatar_membership.updated_at);
    avatar_membership.avatar = Some(avatar_b);
    let bad_avatar_state =
        SignedGroupState::sign_admin(&avatar_membership, &admin, &avatar_event).unwrap();
    let bad_avatar = GroupUpdate {
        state: bad_avatar_state,
        event: avatar_event.clone(),
    };
    assert!(matches!(
        bad_avatar.verify_admin_state_with_context(&admin.signing_public(), owner.syna_id(), None),
        Err(GroupError::InvalidMembership)
    ));
    avatar_membership.avatar = Some(avatar_a);
    let good_avatar_state =
        SignedGroupState::sign_admin(&avatar_membership, &admin, &avatar_event).unwrap();
    GroupUpdate {
        state: good_avatar_state,
        event: avatar_event,
    }
    .verify_admin_state_with_context(&admin.signing_public(), owner.syna_id(), None)
    .expect("matching avatar bootstrap verifies");
}

#[test]
fn fifty_member_role_changes_keep_one_owner() {
    let owner = Identity::generate().unwrap();
    let members: Vec<Identity> = (0..49).map(|_| Identity::generate().unwrap()).collect();
    let roles: Vec<(&Identity, GroupRole)> = members
        .iter()
        .enumerate()
        .map(|(index, member)| {
            (
                member,
                if index % 10 == 0 {
                    GroupRole::Admin
                } else {
                    GroupRole::Member
                },
            )
        })
        .collect();
    let mut state = signed_state(&owner, &roles, 0, 0);
    assert_eq!(state.membership.members.len(), 50);
    let initial_admins = state
        .membership
        .members
        .iter()
        .filter(|member| member.role == GroupRole::Admin)
        .count();
    assert_eq!(initial_admins, 5);

    let promote = set_group_member_role(
        &owner,
        &state.to_bytes().unwrap(),
        members[1].syna_id(),
        GroupRole::Admin,
        CREATED_AT + 10,
    )
    .unwrap();
    state = promote.state;

    let demote = set_group_member_role(
        &owner,
        &state.to_bytes().unwrap(),
        members[0].syna_id(),
        GroupRole::Member,
        CREATED_AT + 11,
    )
    .unwrap();
    state = demote.state;

    assert_eq!(state.membership.members.len(), 50);
    assert_eq!(
        state
            .membership
            .members
            .iter()
            .filter(|member| member.role == GroupRole::Owner)
            .count(),
        1
    );
    assert_eq!(
        state.membership.owner().map(|member| member.syna_id),
        Some(owner.syna_id())
    );
    assert_eq!(
        state.membership.role_of(members[1].syna_id()),
        Some(GroupRole::Admin)
    );
    assert_eq!(
        state.membership.role_of(members[0].syna_id()),
        Some(GroupRole::Member)
    );
    assert_eq!(
        state
            .membership
            .members
            .iter()
            .filter(|member| member.role == GroupRole::Admin)
            .count(),
        initial_admins
    );

    let encoded = SignedGroupState::from_bytes(&state.to_bytes().unwrap()).unwrap();
    assert_eq!(encoded, state);
}
