//! Create-to-current signed group chain verification for new-member bootstrap.

use syna_core::group::{
    GroupChainEvent, GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole, GroupUpdate,
    SignedGroupState, transfer_group_owner, verify_group_state_chain,
};
use syna_core::identity::Identity;

const CREATED_AT: u64 = 1_700_000_000_000;

fn group_id() -> GroupId {
    GroupId::from_bytes([0x71; 16])
}

fn chain_event(seq: u64, event: &GroupEvent, signer: &Identity) -> GroupChainEvent {
    GroupChainEvent {
        event_seq: seq,
        event_bytes: event.to_bytes().unwrap(),
        actor_public: signer.signing_public(),
    }
}

fn owner_signed_chain(
    owner: &Identity,
    member: &Identity,
) -> (Vec<GroupChainEvent>, SignedGroupState) {
    let gid = group_id();
    let mut create = GroupEvent::create(gid, "Chain Group", owner.syna_id(), CREATED_AT).unwrap();
    create.sign(owner).unwrap();
    let mut membership = GroupMembership::from_create(&create).unwrap();

    let mut add = GroupEvent::add(
        gid,
        membership.epoch + 1,
        membership.revision + 1,
        owner.syna_id(),
        member.syna_id(),
        GroupRole::Member,
        membership.membership_hash().unwrap(),
        CREATED_AT + 1,
    )
    .unwrap();
    add.sign(owner).unwrap();
    membership = membership
        .verify_and_apply_event(&add, &owner.signing_public())
        .unwrap();

    let mut rename = GroupEvent::update_name(
        gid,
        membership.epoch,
        membership.revision + 1,
        owner.syna_id(),
        "Renamed Chain Group",
        membership.membership_hash().unwrap(),
        CREATED_AT + 2,
    )
    .unwrap();
    rename.sign(owner).unwrap();
    membership = membership
        .verify_and_apply_event(&rename, &owner.signing_public())
        .unwrap();

    let state = membership.sign(owner).unwrap();
    (
        vec![
            chain_event(1, &create, owner),
            chain_event(2, &add, owner),
            chain_event(3, &rename, owner),
        ],
        state,
    )
}

#[test]
fn complete_owner_signed_chain_bootstraps_the_current_state() {
    let owner = Identity::generate().unwrap();
    let member = Identity::generate().unwrap();
    let (events, state) = owner_signed_chain(&owner, &member);

    let verified = verify_group_state_chain(
        group_id(),
        owner.syna_id(),
        &owner.signing_public(),
        &events,
        &state.to_bytes().unwrap(),
    )
    .unwrap();
    assert_eq!(verified, state.membership);
    assert_eq!(verified.name, "Renamed Chain Group");
    assert!(verified.has_member(member.syna_id()));
}

#[test]
fn admin_signed_first_sync_state_is_not_a_bootstrap() {
    let owner = Identity::generate().unwrap();
    let attacker = Identity::generate().unwrap();
    let victim = Identity::generate().unwrap();
    let gid = group_id();

    // A malicious relay copies the real owner ID, installs the attacker as an
    // admin, and asks the victim to accept an admin-signed add.
    let previous_membership = GroupMembership::new(
        gid,
        "Fake Group",
        4,
        vec![
            GroupMember::new(owner.syna_id(), GroupRole::Owner, CREATED_AT),
            GroupMember::new(attacker.syna_id(), GroupRole::Admin, CREATED_AT),
        ],
        CREATED_AT,
        CREATED_AT,
        7,
    )
    .unwrap();
    let mut add = GroupEvent::add(
        gid,
        previous_membership.epoch + 1,
        previous_membership.revision + 1,
        attacker.syna_id(),
        victim.syna_id(),
        GroupRole::Member,
        previous_membership.membership_hash().unwrap(),
        CREATED_AT + 1,
    )
    .unwrap();
    add.sign(&attacker).unwrap();
    let added = previous_membership
        .apply_event(&add)
        .expect("an admin may add an ordinary member");
    let fake_state = SignedGroupState::sign_admin(&added, &attacker, &add).unwrap();

    // The weaker owner-bound admin verifier accepts this shape.
    GroupUpdate {
        state: fake_state.clone(),
        event: add.clone(),
    }
    .verify_admin_state_with_context(
        &attacker.signing_public(),
        owner.syna_id(),
        Some(victim.syna_id()),
    )
    .expect("the bounded admin verifier sees a valid admin transition");

    // The bootstrap chain verifier rejects it: there is no owner-signed create
    // event and no complete chain.
    assert!(
        verify_group_state_chain(
            gid,
            owner.syna_id(),
            &owner.signing_public(),
            &[],
            &fake_state.to_bytes().unwrap(),
        )
        .is_err()
    );

    // Supplying only the latest admin event, renumbered or not, still fails.
    let only_latest = [chain_event(1, &add, &attacker)];
    assert!(
        verify_group_state_chain(
            gid,
            owner.syna_id(),
            &owner.signing_public(),
            &only_latest,
            &fake_state.to_bytes().unwrap(),
        )
        .is_err()
    );
    let missing_create = [chain_event(2, &add, &attacker)];
    assert!(
        verify_group_state_chain(
            gid,
            owner.syna_id(),
            &owner.signing_public(),
            &missing_create,
            &fake_state.to_bytes().unwrap(),
        )
        .is_err()
    );
}

#[test]
fn incomplete_reordered_or_tampered_chain_is_rejected() {
    let owner = Identity::generate().unwrap();
    let member = Identity::generate().unwrap();
    let (events, state) = owner_signed_chain(&owner, &member);
    let state_bytes = state.to_bytes().unwrap();

    // Missing create: renumber the remaining events 1..n.
    let mut missing_create = events[1..].to_vec();
    for (index, event) in missing_create.iter_mut().enumerate() {
        event.event_seq = u64::try_from(index).unwrap() + 1;
    }
    assert!(
        verify_group_state_chain(
            group_id(),
            owner.syna_id(),
            &owner.signing_public(),
            &missing_create,
            &state_bytes,
        )
        .is_err()
    );

    // Reordered sequence.
    let mut reordered = events.clone();
    reordered.swap(1, 2);
    assert!(
        verify_group_state_chain(
            group_id(),
            owner.syna_id(),
            &owner.signing_public(),
            &reordered,
            &state_bytes,
        )
        .is_err()
    );

    // Tampered event bytes.
    let mut tampered = events.clone();
    let last = tampered[1].event_bytes.len() - 1;
    tampered[1].event_bytes[last] ^= 1;
    assert!(
        verify_group_state_chain(
            group_id(),
            owner.syna_id(),
            &owner.signing_public(),
            &tampered,
            &state_bytes,
        )
        .is_err()
    );

    // Missing trailing event: the final state has a later revision than the
    // chain produces.
    let truncated = events[..2].to_vec();
    assert!(
        verify_group_state_chain(
            group_id(),
            owner.syna_id(),
            &owner.signing_public(),
            &truncated,
            &state_bytes,
        )
        .is_err()
    );

    // A state with an extra member not present in the event chain is rejected
    // even when the owner signs it.
    let mut forged_membership = state.membership.clone();
    forged_membership.members.push(GroupMember::new(
        Identity::generate().unwrap().syna_id(),
        GroupRole::Member,
        CREATED_AT + 9,
    ));
    forged_membership
        .members
        .sort_by_key(|member| member.syna_id);
    let forged = forged_membership.sign(&owner).unwrap();
    assert!(
        verify_group_state_chain(
            group_id(),
            owner.syna_id(),
            &owner.signing_public(),
            &events,
            &forged.to_bytes().unwrap(),
        )
        .is_err()
    );
}

#[test]
fn expected_owner_must_match_the_create_event() {
    let owner = Identity::generate().unwrap();
    let member = Identity::generate().unwrap();
    let other = Identity::generate().unwrap();
    let (events, state) = owner_signed_chain(&owner, &member);

    // Wrong ID/key pair is rejected up front.
    assert!(
        verify_group_state_chain(
            group_id(),
            other.syna_id(),
            &owner.signing_public(),
            &events,
            &state.to_bytes().unwrap(),
        )
        .is_err()
    );

    // A different authenticated owner cannot anchor a chain created by another
    // key.
    assert!(
        verify_group_state_chain(
            group_id(),
            other.syna_id(),
            &other.signing_public(),
            &events,
            &state.to_bytes().unwrap(),
        )
        .is_err()
    );
}

#[test]
fn verified_owner_transfer_after_create_is_accepted() {
    let owner = Identity::generate().unwrap();
    let member = Identity::generate().unwrap();
    let (mut events, state) = owner_signed_chain(&owner, &member);
    let transfer = transfer_group_owner(
        &owner,
        &state.to_bytes().unwrap(),
        member.syna_id(),
        CREATED_AT + 3,
    )
    .unwrap();
    events.push(chain_event(4, &transfer.event, &owner));

    let verified = verify_group_state_chain(
        group_id(),
        owner.syna_id(),
        &owner.signing_public(),
        &events,
        &transfer.state.to_bytes().unwrap(),
    )
    .unwrap();
    assert_eq!(
        verified.owner().map(|member| member.syna_id),
        Some(member.syna_id())
    );
}
