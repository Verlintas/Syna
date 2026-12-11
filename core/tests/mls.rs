use std::collections::BTreeSet;
use syna_core::identity::Identity;
use syna_core::mls::{MlsAddResult, MlsClient, MlsCommitPolicy, MlsError};

fn new_key_package(identity: &Identity) -> (MlsClient, Vec<u8>) {
    let client = MlsClient::new();
    let key_package = client.create_key_package(identity).unwrap();
    (client, key_package)
}

fn add_member(
    owner: &mut MlsClient,
    owner_identity: &Identity,
    member: &Identity,
) -> (MlsClient, MlsAddResult) {
    let (member_client, key_package) = new_key_package(member);
    let result = owner
        .add_members(
            owner_identity,
            &[key_package],
            &[member.syna_id().as_bytes().to_vec()],
        )
        .unwrap();
    (member_client, result)
}

fn member_ids(client: &MlsClient) -> BTreeSet<Vec<u8>> {
    client.members().unwrap().into_iter().collect()
}

fn expected_ids(identities: &[&Identity]) -> BTreeSet<Vec<u8>> {
    identities
        .iter()
        .map(|identity| identity.syna_id().as_bytes().to_vec())
        .collect()
}

#[test]
fn two_member_group_round_trip() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [1_u8; 16]).unwrap();

    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    assert_eq!(alice_client.epoch().unwrap(), 1);
    assert_eq!(bob_client.epoch().unwrap(), 1);
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice, &bob]));

    let message = alice_client.create_message(&alice, b"hello bob").unwrap();
    let processed = bob_client.process_message_unverified(&message).unwrap();

    assert_eq!(
        processed.application.as_deref(),
        Some(b"hello bob".as_slice())
    );
    assert!(!processed.epoch_advanced);

    let reply = bob_client.create_message(&bob, b"hello alice").unwrap();
    let processed = alice_client.process_message_unverified(&reply).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"hello alice".as_slice())
    );
}

#[test]
fn third_member_join_and_existing_member_process_commit() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [2_u8; 16]).unwrap();

    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    let (mut charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    let processed = bob_client.process_message_unverified(&add.commit).unwrap();
    assert!(processed.epoch_advanced);
    assert!(processed.application.is_none());
    assert_eq!(bob_client.epoch().unwrap(), 2);

    charlie_client
        .join_from_welcome(&charlie, &add.welcome, add.group_id)
        .unwrap();
    assert_eq!(charlie_client.epoch().unwrap(), 2);

    let message = alice_client
        .create_message(&alice, b"after charlie joined")
        .unwrap();
    let bob_processed = bob_client.process_message_unverified(&message).unwrap();
    let charlie_processed = charlie_client.process_message_unverified(&message).unwrap();

    assert_eq!(
        bob_processed.application.as_deref(),
        Some(b"after charlie joined".as_slice())
    );
    assert_eq!(
        charlie_processed.application.as_deref(),
        Some(b"after charlie joined".as_slice())
    );
    assert_eq!(
        member_ids(&alice_client),
        expected_ids(&[&alice, &bob, &charlie])
    );
}

#[test]
fn export_import_preserves_group_and_epoch() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [3_u8; 16]).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    let alice_state = alice_client.export_state().unwrap();
    let bob_state = bob_client.export_state().unwrap();
    let mut alice_client = MlsClient::import_state(&alice_state).unwrap();
    let mut bob_client = MlsClient::import_state(&bob_state).unwrap();

    assert_eq!(alice_client.epoch().unwrap(), 1);
    assert_eq!(bob_client.epoch().unwrap(), 1);
    assert_eq!(member_ids(&alice_client), member_ids(&bob_client));

    let message = alice_client
        .create_message(&alice, b"after snapshot")
        .unwrap();
    let processed = bob_client.process_message_unverified(&message).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"after snapshot".as_slice())
    );

    let reply = bob_client.create_message(&bob, b"snapshot reply").unwrap();
    let processed = alice_client.process_message_unverified(&reply).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"snapshot reply".as_slice())
    );
}

#[test]
fn commit_advances_epoch_and_member_list() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    assert!(alice_client.epoch().is_err());
    assert!(alice_client.members().is_err());

    alice_client.create_group(&alice, [4_u8; 16]).unwrap();
    assert_eq!(alice_client.epoch().unwrap(), 0);
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice]));

    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    assert!(!add.commit.is_empty());
    assert!(!add.welcome.is_empty());
    assert_eq!(alice_client.epoch().unwrap(), 1);
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice, &bob]));

    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();
    assert_eq!(bob_client.epoch().unwrap(), 1);

    let (mut charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    assert_eq!(alice_client.epoch().unwrap(), 2);
    let processed = bob_client.process_message_unverified(&add.commit).unwrap();
    assert!(processed.epoch_advanced);
    assert_eq!(bob_client.epoch().unwrap(), 2);
    assert_eq!(
        member_ids(&bob_client),
        expected_ids(&[&alice, &bob, &charlie])
    );

    charlie_client
        .join_from_welcome(&charlie, &add.welcome, add.group_id)
        .unwrap();
    assert_eq!(charlie_client.epoch().unwrap(), 2);
    assert_eq!(
        member_ids(&charlie_client),
        expected_ids(&[&alice, &bob, &charlie])
    );
}

#[test]
fn fifty_member_group_smoke() {
    const MEMBER_COUNT: usize = 49;

    let alice = Identity::generate().unwrap();
    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [5_u8; 16]).unwrap();

    let mut members = Vec::with_capacity(MEMBER_COUNT);
    let mut key_packages = Vec::with_capacity(MEMBER_COUNT);
    let mut expected_member_ids = Vec::with_capacity(MEMBER_COUNT);
    for _ in 0..MEMBER_COUNT {
        let identity = Identity::generate().unwrap();
        let client = MlsClient::new();
        let key_package = client.create_key_package(&identity).unwrap();
        key_packages.push(key_package);
        expected_member_ids.push(identity.syna_id().as_bytes().to_vec());
        members.push((identity, client));
    }

    let add = alice_client
        .add_members(&alice, &key_packages, &expected_member_ids)
        .unwrap();
    assert!(!add.commit.is_empty());
    assert!(!add.welcome.is_empty());
    assert_eq!(alice_client.epoch().unwrap(), 1);
    assert_eq!(alice_client.members().unwrap().len(), 50);

    for (identity, client) in &mut members {
        client
            .join_from_welcome(identity, &add.welcome, add.group_id)
            .expect("welcome should be accepted");
        assert_eq!(client.epoch().unwrap(), 1);
    }
    assert_eq!(members[0].1.members().unwrap().len(), 50);
    assert_eq!(members[24].1.members().unwrap().len(), 50);
    assert_eq!(members[48].1.members().unwrap().len(), 50);

    let message = alice_client.create_message(&alice, b"hello fifty").unwrap();
    for index in [0_usize, 24, 48] {
        let processed = members[index]
            .1
            .process_message_unverified(&message)
            .unwrap();
        assert_eq!(
            processed.application.as_deref(),
            Some(b"hello fifty".as_slice())
        );
    }
}

#[test]
fn one_client_can_hold_two_groups_and_message_independently() {
    const GROUP_A: [u8; 16] = [10_u8; 16];
    const GROUP_B: [u8; 16] = [11_u8; 16];

    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    assert_eq!(alice_client.active_group(), None);
    assert!(alice_client.groups().is_empty());
    alice_client.create_group(&alice, GROUP_A).unwrap();
    assert_eq!(alice_client.active_group(), Some(GROUP_A));
    alice_client.create_group(&alice, GROUP_B).unwrap();
    assert_eq!(alice_client.active_group(), Some(GROUP_B));
    assert_eq!(alice_client.groups(), vec![GROUP_A, GROUP_B]);
    assert!(alice_client.select_group([0xff_u8; 16]).is_err());
    assert_eq!(alice_client.active_group(), Some(GROUP_B));

    alice_client.select_group(GROUP_A).unwrap();
    let (mut bob_client, add_a) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add_a.welcome, add_a.group_id)
        .unwrap();

    alice_client.select_group(GROUP_B).unwrap();
    let (mut charlie_client, add_b) = add_member(&mut alice_client, &alice, &charlie);
    charlie_client
        .join_from_welcome(&charlie, &add_b.welcome, add_b.group_id)
        .unwrap();

    alice_client.select_group(GROUP_A).unwrap();
    let message_a = alice_client
        .create_message(&alice, b"only group A")
        .unwrap();
    alice_client.select_group(GROUP_B).unwrap();
    let message_b = alice_client
        .create_message(&alice, b"only group B")
        .unwrap();

    let alice_state = alice_client.export_state().unwrap();
    let bob_state = bob_client.export_state().unwrap();
    let charlie_state = charlie_client.export_state().unwrap();
    let mut alice_client = MlsClient::import_state(&alice_state).unwrap();
    let mut bob_client = MlsClient::import_state(&bob_state).unwrap();
    let mut charlie_client = MlsClient::import_state(&charlie_state).unwrap();

    assert_eq!(alice_client.groups(), vec![GROUP_A, GROUP_B]);
    assert_eq!(alice_client.active_group(), Some(GROUP_A));

    let processed = bob_client.process_message_unverified(&message_a).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"only group A".as_slice())
    );
    let processed = charlie_client
        .process_message_unverified(&message_b)
        .unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"only group B".as_slice())
    );

    let reply_a = bob_client.create_message(&bob, b"reply in A").unwrap();
    let reply_b = charlie_client
        .create_message(&charlie, b"reply in B")
        .unwrap();
    let processed = alice_client
        .process_message_for_group_unverified(GROUP_A, &reply_a)
        .unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"reply in A".as_slice())
    );
    assert_eq!(alice_client.active_group(), Some(GROUP_A));
    let processed = alice_client
        .process_message_for_group_unverified(GROUP_B, &reply_b)
        .unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"reply in B".as_slice())
    );
    assert_eq!(alice_client.active_group(), Some(GROUP_B));

    assert!(
        charlie_client
            .process_message_unverified(&message_a)
            .is_err()
    );
}

#[test]
fn join_two_welcomes_from_one_client() {
    const GROUP_A: [u8; 16] = [20_u8; 16];
    const GROUP_B: [u8; 16] = [21_u8; 16];

    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let dave = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, GROUP_A).unwrap();
    let mut bob_client = MlsClient::new();
    bob_client.create_group(&bob, GROUP_B).unwrap();

    let mut dave_client = MlsClient::new();
    let package_a = dave_client.create_key_package(&dave).unwrap();
    let package_b = dave_client.create_key_package(&dave).unwrap();
    assert_eq!(dave_client.key_package_count(), 2);

    let add_a = alice_client
        .add_members(&alice, &[package_a], &[dave.syna_id().as_bytes().to_vec()])
        .unwrap();
    let add_b = bob_client
        .add_members(&bob, &[package_b], &[dave.syna_id().as_bytes().to_vec()])
        .unwrap();

    dave_client
        .join_from_welcome(&dave, &add_a.welcome, add_a.group_id)
        .unwrap();
    assert_eq!(dave_client.active_group(), Some(GROUP_A));
    assert_eq!(dave_client.key_package_count(), 1);
    dave_client
        .join_from_welcome(&dave, &add_b.welcome, add_b.group_id)
        .unwrap();
    assert_eq!(dave_client.active_group(), Some(GROUP_B));
    assert_eq!(dave_client.key_package_count(), 0);
    assert_eq!(dave_client.groups(), vec![GROUP_A, GROUP_B]);

    let state = dave_client.export_state().unwrap();
    let mut dave_client = MlsClient::import_state(&state).unwrap();
    assert_eq!(dave_client.groups(), vec![GROUP_A, GROUP_B]);
    assert_eq!(dave_client.active_group(), Some(GROUP_A));

    let message_a = alice_client
        .create_message(&alice, b"hello from A")
        .unwrap();
    let message_b = bob_client.create_message(&bob, b"hello from B").unwrap();
    let processed = dave_client
        .process_message_for_group_unverified(GROUP_A, &message_a)
        .unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"hello from A".as_slice())
    );
    let processed = dave_client
        .process_message_for_group_unverified(GROUP_B, &message_b)
        .unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"hello from B".as_slice())
    );

    dave_client.select_group(GROUP_A).unwrap();
    let reply_a = dave_client.create_message(&dave, b"reply from A").unwrap();
    dave_client.select_group(GROUP_B).unwrap();
    let reply_b = dave_client.create_message(&dave, b"reply from B").unwrap();
    let processed = alice_client.process_message_unverified(&reply_a).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"reply from A".as_slice())
    );
    let processed = bob_client.process_message_unverified(&reply_b).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"reply from B".as_slice())
    );
}

#[test]
fn owner_removes_member_and_existing_members_process_commit() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [30_u8; 16]).unwrap();

    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    let (mut charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    bob_client.process_message_unverified(&add.commit).unwrap();
    charlie_client
        .join_from_welcome(&charlie, &add.welcome, add.group_id)
        .unwrap();
    assert_eq!(alice_client.epoch().unwrap(), 2);

    let removal = alice_client
        .remove_members(&alice, &[bob.syna_id().as_bytes().to_vec()])
        .unwrap();
    assert!(!removal.commit.is_empty());
    assert_eq!(alice_client.epoch().unwrap(), 3);
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice, &charlie]));

    let processed = charlie_client
        .process_message_unverified(&removal.commit)
        .unwrap();
    assert!(processed.epoch_advanced);
    assert!(processed.sender.is_none());
    assert_eq!(charlie_client.epoch().unwrap(), 3);
    assert_eq!(
        member_ids(&charlie_client),
        expected_ids(&[&alice, &charlie])
    );

    let processed = bob_client
        .process_message_unverified(&removal.commit)
        .unwrap();
    assert!(processed.epoch_advanced);
    assert_eq!(bob_client.epoch().unwrap(), 3);
    assert_eq!(member_ids(&bob_client), expected_ids(&[&alice, &charlie]));
    assert!(bob_client.create_message(&bob, b"still here?").is_err());

    let message = alice_client
        .create_message(&alice, b"after bob was removed")
        .unwrap();
    let processed = charlie_client.process_message_unverified(&message).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"after bob was removed".as_slice())
    );
    assert!(bob_client.process_message_unverified(&message).is_err());
}

#[test]
fn member_can_propose_self_remove_and_another_member_commits() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [31_u8; 16]).unwrap();

    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    let (mut charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    bob_client.process_message_unverified(&add.commit).unwrap();
    charlie_client
        .join_from_welcome(&charlie, &add.welcome, add.group_id)
        .unwrap();
    assert_eq!(bob_client.epoch().unwrap(), 2);

    let epoch_before = bob_client.epoch().unwrap();
    let proposal = bob_client.propose_self_remove(&bob).unwrap();
    assert!(!proposal.is_empty());
    assert_eq!(bob_client.epoch().unwrap(), epoch_before);
    assert_eq!(
        member_ids(&bob_client),
        expected_ids(&[&alice, &bob, &charlie])
    );

    // Remaining members must see the proposal before the commit that
    // references it.
    for client in [&mut alice_client, &mut charlie_client] {
        let processed = client.process_message_unverified(&proposal).unwrap();
        assert!(!processed.epoch_advanced);
        assert!(processed.application.is_none());
        assert_eq!(client.epoch().unwrap(), epoch_before);
        assert_eq!(member_ids(client), expected_ids(&[&alice, &bob, &charlie]));
    }

    let removal = alice_client.commit_pending_proposals(&alice).unwrap();
    assert!(!removal.commit.is_empty());
    assert_eq!(alice_client.epoch().unwrap(), epoch_before + 1);
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice, &charlie]));

    let processed = charlie_client
        .process_message_unverified(&removal.commit)
        .unwrap();
    assert!(processed.epoch_advanced);
    assert!(processed.sender.is_none());
    assert_eq!(charlie_client.epoch().unwrap(), epoch_before + 1);
    assert_eq!(
        member_ids(&charlie_client),
        expected_ids(&[&alice, &charlie])
    );

    let processed = bob_client
        .process_message_unverified(&removal.commit)
        .unwrap();
    assert!(processed.epoch_advanced);
    assert_eq!(bob_client.epoch().unwrap(), epoch_before + 1);
    assert!(bob_client.create_message(&bob, b"i left").is_err());

    let message = alice_client
        .create_message(&alice, b"bob left the group")
        .unwrap();
    let processed = charlie_client.process_message_unverified(&message).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"bob left the group".as_slice())
    );
    assert_eq!(
        processed.sender.as_deref(),
        Some(alice.syna_id().as_bytes().as_slice())
    );
    assert!(bob_client.process_message_unverified(&message).is_err());
}

#[test]
fn remove_members_rejects_self() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [35_u8; 16]).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();
    let epoch_before = alice_client.epoch().unwrap();
    let alice_id = alice.syna_id().as_bytes().to_vec();
    let bob_id = bob.syna_id().as_bytes().to_vec();

    let error = alice_client
        .remove_members(&alice, std::slice::from_ref(&alice_id))
        .unwrap_err();
    assert!(matches!(error, MlsError::CannotRemoveSelf));
    let error = alice_client
        .remove_members(&alice, &[bob_id, alice_id])
        .unwrap_err();
    assert!(matches!(error, MlsError::CannotRemoveSelf));
    assert_eq!(alice_client.epoch().unwrap(), epoch_before);
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice, &bob]));

    let message = alice_client
        .create_message(&alice, b"self removal rejected")
        .unwrap();
    let processed = bob_client.process_message_unverified(&message).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"self removal rejected".as_slice())
    );
}

#[test]
fn removing_unknown_member_fails_without_state_change() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let stranger = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [32_u8; 16]).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();
    let epoch_before = alice_client.epoch().unwrap();

    let error = alice_client
        .remove_members(&alice, &[stranger.syna_id().as_bytes().to_vec()])
        .unwrap_err();
    assert!(matches!(error, MlsError::MemberNotFound));
    assert_eq!(alice_client.epoch().unwrap(), epoch_before);
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice, &bob]));

    let message = alice_client
        .create_message(&alice, b"removal never happened")
        .unwrap();
    let processed = bob_client.process_message_unverified(&message).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"removal never happened".as_slice())
    );
}

#[test]
fn removing_duplicate_ids_rejected() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [33_u8; 16]).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();
    let epoch_before = alice_client.epoch().unwrap();
    let bob_id = bob.syna_id().as_bytes().to_vec();

    let error = alice_client
        .remove_members(&alice, &[bob_id.clone(), bob_id])
        .unwrap_err();
    assert!(matches!(error, MlsError::DuplicateMember));
    let error = alice_client.remove_members(&alice, &[]).unwrap_err();
    assert!(matches!(error, MlsError::EmptyMemberList));
    assert_eq!(alice_client.epoch().unwrap(), epoch_before);
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice, &bob]));

    let message = alice_client
        .create_message(&alice, b"still all here")
        .unwrap();
    let processed = bob_client.process_message_unverified(&message).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"still all here".as_slice())
    );
}

#[test]
fn application_message_reports_authenticated_sender_credential() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [34_u8; 16]).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    // A server-style sender label in the payload is attacker-controlled data.
    // It must not influence the MLS-authenticated sender reported below.
    let mut spoofed_payload = b"sender=".to_vec();
    spoofed_payload.extend_from_slice(alice.syna_id().as_bytes());
    spoofed_payload.extend_from_slice(b";device=server;hello alice");

    let message = bob_client.create_message(&bob, &spoofed_payload).unwrap();
    let processed = alice_client.process_message_unverified(&message).unwrap();

    assert_eq!(
        processed.application.as_deref(),
        Some(spoofed_payload.as_slice())
    );
    assert_eq!(
        processed.sender.as_deref(),
        Some(bob.syna_id().as_bytes().as_slice())
    );
    assert_ne!(
        processed.sender.as_deref(),
        Some(alice.syna_id().as_bytes().as_slice())
    );

    let reply = alice_client.create_message(&alice, b"hello bob").unwrap();
    let processed = bob_client.process_message_unverified(&reply).unwrap();
    assert_eq!(
        processed.sender.as_deref(),
        Some(alice.syna_id().as_bytes().as_slice())
    );
}

#[test]
fn tampered_welcome_or_message_rejected() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [6_u8; 16]).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    let mut tampered_welcome = add.welcome.clone();
    let last = tampered_welcome.len() - 1;
    tampered_welcome[last] ^= 1;
    assert!(
        bob_client
            .join_from_welcome(&bob, &tampered_welcome, add.group_id)
            .is_err()
    );

    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, [7_u8; 16]).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    let message = alice_client.create_message(&alice, b"tamper me").unwrap();
    let mut tampered_message = message.clone();
    let last = tampered_message.len() - 1;
    tampered_message[last] ^= 1;
    assert!(
        bob_client
            .process_message_unverified(&tampered_message)
            .is_err()
    );

    let processed = bob_client.process_message_unverified(&message).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"tamper me".as_slice())
    );
}

#[test]
fn authorized_processing_rejects_member_commit() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    let group_id = [7_u8; 16];
    alice_client.create_group(&alice, group_id).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    // Bob can build a valid MLS removal commit even though the signed group
    // policy says only the owner may change membership.
    let malicious = bob_client
        .remove_members(&bob, &[alice.syna_id().as_bytes().to_vec()])
        .unwrap();
    let epoch_before = alice_client.epoch().unwrap();
    let members_before = member_ids(&alice_client);
    let error = alice_client
        .process_message_for_group_authorized(
            group_id,
            &malicious.commit,
            alice.syna_id().as_bytes(),
        )
        .unwrap_err();
    assert!(matches!(error, MlsError::UnauthorizedCommit));
    assert_eq!(alice_client.epoch().unwrap(), epoch_before);
    assert_eq!(member_ids(&alice_client), members_before);
}

#[test]
fn authorized_members_accept_admin_commit_and_reject_plain_member_commit() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    let group_id = [9_u8; 16];
    alice_client.create_group(&alice, group_id).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();
    let (mut charlie_client, charlie_add) = add_member(&mut alice_client, &alice, &charlie);
    charlie_client
        .join_from_welcome(&charlie, &charlie_add.welcome, charlie_add.group_id)
        .unwrap();
    bob_client
        .process_message_unverified(&charlie_add.commit)
        .expect("bob merges charlie's add commit");

    let signed_roster = [
        *alice.syna_id().as_bytes(),
        *bob.syna_id().as_bytes(),
        *charlie.syna_id().as_bytes(),
    ];
    let admin_policy = MlsCommitPolicy::signed(
        *alice.syna_id().as_bytes(),
        vec![*bob.syna_id().as_bytes()],
        signed_roster.to_vec(),
    );
    let epoch_before = alice_client.epoch().unwrap();

    // Charlie is an ordinary member. His valid MLS removal commit is rejected
    // because he is neither owner nor admin.
    let member_commit = charlie_client
        .remove_members(&charlie, &[bob.syna_id().as_bytes().to_vec()])
        .unwrap();
    assert!(matches!(
        alice_client
            .process_message_for_group_with_policy(group_id, &member_commit.commit, &admin_policy,)
            .unwrap_err(),
        MlsError::UnauthorizedCommit
    ));
    assert_eq!(alice_client.epoch().unwrap(), epoch_before);

    // Bob is the signed admin in this scenario. His removal of an ordinary
    // member is accepted; the signed successor roster no longer contains
    // Charlie.
    let admin_commit = bob_client
        .remove_members(&bob, &[charlie.syna_id().as_bytes().to_vec()])
        .unwrap();
    let successor_policy = MlsCommitPolicy::signed(
        *alice.syna_id().as_bytes(),
        vec![*bob.syna_id().as_bytes()],
        vec![*alice.syna_id().as_bytes(), *bob.syna_id().as_bytes()],
    );
    let processed = alice_client
        .process_message_for_group_with_policy(group_id, &admin_commit.commit, &successor_policy)
        .unwrap();
    assert!(processed.epoch_advanced);
    assert_eq!(alice_client.epoch().unwrap(), epoch_before + 1);
}

#[test]
fn authorized_processing_accepts_owner_commit() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();

    let mut alice_client = MlsClient::new();
    let group_id = [8_u8; 16];
    alice_client.create_group(&alice, group_id).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    let (_charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    let processed = bob_client
        .process_message_for_group_authorized(group_id, &add.commit, alice.syna_id().as_bytes())
        .unwrap();
    assert!(processed.epoch_advanced);
    assert_eq!(bob_client.epoch().unwrap(), 2);
}

#[test]
fn signed_admin_cannot_remove_the_owner() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();
    let group_id = [40_u8; 16];

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, group_id).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, group_id)
        .unwrap();
    let (mut charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    bob_client.process_message_unverified(&add.commit).unwrap();
    charlie_client
        .join_from_welcome(&charlie, &add.welcome, group_id)
        .unwrap();

    // Bob is a signed admin and can build a valid MLS removal of the owner.
    let malicious = bob_client
        .remove_members(&bob, &[alice.syna_id().as_bytes().to_vec()])
        .unwrap();
    let policy = MlsCommitPolicy::signed(
        *alice.syna_id().as_bytes(),
        vec![*bob.syna_id().as_bytes()],
        vec![
            *alice.syna_id().as_bytes(),
            *bob.syna_id().as_bytes(),
            *charlie.syna_id().as_bytes(),
        ],
    );
    let epoch_before = charlie_client.epoch().unwrap();
    let members_before = member_ids(&charlie_client);
    assert!(matches!(
        charlie_client
            .process_message_for_group_with_policy(group_id, &malicious.commit, &policy)
            .unwrap_err(),
        MlsError::CannotRemoveOwner
    ));
    assert_eq!(charlie_client.epoch().unwrap(), epoch_before);
    assert_eq!(member_ids(&charlie_client), members_before);
}

#[test]
fn signed_admin_cannot_remove_another_admin() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let dave = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();
    let group_id = [41_u8; 16];

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, group_id).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, group_id)
        .unwrap();
    let (mut dave_client, add) = add_member(&mut alice_client, &alice, &dave);
    bob_client.process_message_unverified(&add.commit).unwrap();
    dave_client
        .join_from_welcome(&dave, &add.welcome, group_id)
        .unwrap();
    let (mut charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    bob_client.process_message_unverified(&add.commit).unwrap();
    dave_client.process_message_unverified(&add.commit).unwrap();
    charlie_client
        .join_from_welcome(&charlie, &add.welcome, group_id)
        .unwrap();
    let epoch_before = charlie_client.epoch().unwrap();

    // Bob and Dave are both signed admins.
    let malicious = bob_client
        .remove_members(&bob, &[dave.syna_id().as_bytes().to_vec()])
        .unwrap();
    let signed_roster = vec![
        *alice.syna_id().as_bytes(),
        *bob.syna_id().as_bytes(),
        *dave.syna_id().as_bytes(),
        *charlie.syna_id().as_bytes(),
    ];
    let policy = MlsCommitPolicy::signed(
        *alice.syna_id().as_bytes(),
        vec![*bob.syna_id().as_bytes(), *dave.syna_id().as_bytes()],
        signed_roster.clone(),
    );
    let retry_state = charlie_client.export_state().unwrap();
    assert!(matches!(
        charlie_client
            .process_message_for_group_with_policy(group_id, &malicious.commit, &policy)
            .unwrap_err(),
        MlsError::SignedRosterMismatch | MlsError::UnauthorizedCommit
    ));
    assert_eq!(charlie_client.epoch().unwrap(), epoch_before);

    // Even if the supplied roster no longer lists the removed admin, the
    // verified admin set still proves that only the owner could remove them.
    let mut retry_client = MlsClient::import_state(&retry_state).unwrap();
    let roster_without_dave = vec![
        *alice.syna_id().as_bytes(),
        *bob.syna_id().as_bytes(),
        *charlie.syna_id().as_bytes(),
    ];
    let policy_without_dave = MlsCommitPolicy::signed(
        *alice.syna_id().as_bytes(),
        vec![*bob.syna_id().as_bytes(), *dave.syna_id().as_bytes()],
        roster_without_dave,
    );
    assert!(matches!(
        retry_client
            .process_message_for_group_with_policy(
                group_id,
                &malicious.commit,
                &policy_without_dave,
            )
            .unwrap_err(),
        MlsError::UnauthorizedCommit
    ));
    assert_eq!(retry_client.epoch().unwrap(), epoch_before);
}

#[test]
fn signed_admin_cannot_add_an_off_roster_member() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let mallory = Identity::generate().unwrap();
    let group_id = [42_u8; 16];

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, group_id).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, group_id)
        .unwrap();

    let (_mallory_client, key_package) = new_key_package(&mallory);
    let injected = bob_client
        .add_members(
            &bob,
            &[key_package],
            &[mallory.syna_id().as_bytes().to_vec()],
        )
        .unwrap();
    let policy = MlsCommitPolicy::signed(
        *alice.syna_id().as_bytes(),
        vec![*bob.syna_id().as_bytes()],
        vec![*alice.syna_id().as_bytes(), *bob.syna_id().as_bytes()],
    );
    let epoch_before = alice_client.epoch().unwrap();
    let members_before = member_ids(&alice_client);
    assert!(matches!(
        alice_client
            .process_message_for_group_with_policy(group_id, &injected.commit, &policy)
            .unwrap_err(),
        MlsError::SignedRosterMismatch
    ));
    assert_eq!(alice_client.epoch().unwrap(), epoch_before);
    assert_eq!(member_ids(&alice_client), members_before);
}

#[test]
fn ordinary_member_commit_is_rejected_by_the_authorized_path() {
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();
    let group_id = [43_u8; 16];

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, group_id).unwrap();
    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, group_id)
        .unwrap();
    let (mut charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    bob_client.process_message_unverified(&add.commit).unwrap();
    charlie_client
        .join_from_welcome(&charlie, &add.welcome, group_id)
        .unwrap();

    let malicious = charlie_client
        .remove_members(&charlie, &[bob.syna_id().as_bytes().to_vec()])
        .unwrap();
    let policy = MlsCommitPolicy::signed(
        *alice.syna_id().as_bytes(),
        Vec::new(),
        vec![
            *alice.syna_id().as_bytes(),
            *bob.syna_id().as_bytes(),
            *charlie.syna_id().as_bytes(),
        ],
    );
    let epoch_before = alice_client.epoch().unwrap();
    let owner_only_state = alice_client.export_state().unwrap();
    // The full signed-roster policy and the owner-only convenience path both
    // reject an ordinary member's commit.
    assert!(matches!(
        alice_client
            .process_message_for_group_with_policy(group_id, &malicious.commit, &policy)
            .unwrap_err(),
        MlsError::UnauthorizedCommit
    ));
    let mut owner_only_client = MlsClient::import_state(&owner_only_state).unwrap();
    assert!(matches!(
        owner_only_client
            .process_message_for_group_authorized(
                group_id,
                &malicious.commit,
                alice.syna_id().as_bytes(),
            )
            .unwrap_err(),
        MlsError::UnauthorizedCommit
    ));
    assert_eq!(alice_client.epoch().unwrap(), epoch_before);
}

#[test]
fn removed_member_keeps_read_access_to_pre_removal_epoch() {
    // PRO-05: removal changes the epoch for new messages, but it is not
    // cryptographic erasure. A removed member who kept their pre-removal state
    // can still decrypt everything that was sent before the removal commit.
    // This test pins that limitation so a future change cannot quietly turn it
    // into an over-claim.
    let alice = Identity::generate().unwrap();
    let bob = Identity::generate().unwrap();
    let charlie = Identity::generate().unwrap();
    let group_id = [40_u8; 16];

    let mut alice_client = MlsClient::new();
    alice_client.create_group(&alice, group_id).unwrap();

    let (mut bob_client, add) = add_member(&mut alice_client, &alice, &bob);
    bob_client
        .join_from_welcome(&bob, &add.welcome, add.group_id)
        .unwrap();

    let (mut charlie_client, add) = add_member(&mut alice_client, &alice, &charlie);
    bob_client.process_message_unverified(&add.commit).unwrap();
    charlie_client
        .join_from_welcome(&charlie, &add.welcome, add.group_id)
        .unwrap();
    assert_eq!(alice_client.epoch().unwrap(), 2);

    // A message sent while Bob is still a member. Bob archives his state before
    // consuming it, which is exactly what a removed member can do.
    let before = alice_client
        .create_message(&alice, b"before removal")
        .unwrap();
    let bob_old_state = bob_client.export_state().unwrap();

    let removal = alice_client
        .remove_members(&alice, &[bob.syna_id().as_bytes().to_vec()])
        .unwrap();
    assert_eq!(alice_client.epoch().unwrap(), 3);
    charlie_client
        .process_message_unverified(&removal.commit)
        .unwrap();
    assert_eq!(member_ids(&alice_client), expected_ids(&[&alice, &charlie]));

    // A post-removal message is encrypted to the new epoch. Neither the live
    // removed client nor a restored pre-removal snapshot can decrypt it.
    let after = alice_client
        .create_message(&alice, b"after removal")
        .unwrap();
    assert!(bob_client.process_message_unverified(&after).is_err());
    let mut restored_bob = MlsClient::import_state(&bob_old_state).unwrap();
    assert!(restored_bob.process_message_unverified(&after).is_err());

    // The archived pre-removal epoch still decrypts the older message. Removal
    // is sender-enforced from the commit onward; it does not erase history.
    let mut archived_bob = MlsClient::import_state(&bob_old_state).unwrap();
    let processed = archived_bob.process_message_unverified(&before).unwrap();
    assert_eq!(
        processed.application.as_deref(),
        Some(b"before removal".as_slice())
    );
}
