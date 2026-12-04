//! 50-member MLS load and churn test.
//!
//! The existing `mls` integration test proves a single 50-member Add/Welcome
//! cycle works. This test keeps a 50-member group alive across repeated
//! removals, replacements, a self-remove proposal, and state snapshots, while
//! checking that every remaining member can decrypt current-epoch traffic and
//! that removed members cannot.

use std::collections::BTreeSet;
use std::time::Instant;

use syna_core::identity::Identity;
use syna_core::mls::MlsClient;

const GROUP_ID: [u8; 16] = [0x50_u8; 16];
const OWNER_PLUS_MEMBERS: usize = 50;
const INITIAL_BATCH: usize = 25;

struct Participant {
    identity: Identity,
    client: MlsClient,
}

impl Participant {
    fn new() -> Self {
        Self {
            identity: Identity::generate().expect("generate identity"),
            client: MlsClient::new(),
        }
    }

    fn id(&self) -> Vec<u8> {
        self.identity.syna_id().as_bytes().to_vec()
    }
}

struct TestGroup {
    owner_identity: Identity,
    owner: MlsClient,
    members: Vec<Participant>,
}

impl TestGroup {
    fn new() -> Self {
        let owner_identity = Identity::generate().expect("generate owner identity");
        let mut owner = MlsClient::new();
        owner
            .create_group(&owner_identity, GROUP_ID)
            .expect("create MLS group");
        Self {
            owner_identity,
            owner,
            members: Vec::new(),
        }
    }

    fn epoch(&self) -> u64 {
        self.owner.epoch().expect("owner epoch")
    }

    fn expected_ids(&self) -> BTreeSet<Vec<u8>> {
        let mut ids = BTreeSet::from([self.owner_identity.syna_id().as_bytes().to_vec()]);
        ids.extend(self.members.iter().map(Participant::id));
        ids
    }

    /// Adds every newcomer in one Commit plus one Welcome, then delivers both.
    fn add(&mut self, mut newcomers: Vec<Participant>) {
        assert!(!newcomers.is_empty());
        let key_packages: Vec<Vec<u8>> = newcomers
            .iter()
            .map(|participant| {
                participant
                    .client
                    .create_key_package(&participant.identity)
                    .expect("create key package")
            })
            .collect();
        let expected_ids: Vec<Vec<u8>> = newcomers.iter().map(Participant::id).collect();

        let epoch_before = self.epoch();
        let add = self
            .owner
            .add_members(&self.owner_identity, &key_packages, &expected_ids)
            .expect("owner adds members");
        let epoch_after = self.epoch();
        assert_eq!(epoch_after, epoch_before + 1, "Add must advance one epoch");

        for (index, member) in self.members.iter_mut().enumerate() {
            let processed = member
                .client
                .process_message_unverified(&add.commit)
                .unwrap_or_else(|error| {
                    panic!(
                        "existing member {index} failed to process Add commit at epoch {epoch_before}: {error}"
                    )
                });
            assert!(processed.epoch_advanced);
            assert!(processed.application.is_none());
            assert_eq!(member.client.epoch().expect("member epoch"), epoch_after);
        }

        for (index, newcomer) in newcomers.iter_mut().enumerate() {
            newcomer
                .client
                .join_from_welcome(&newcomer.identity, &add.welcome, add.group_id)
                .unwrap_or_else(|error| panic!("newcomer {index} failed to join Welcome: {error}"));
            assert_eq!(newcomer.client.epoch().expect("joiner epoch"), epoch_after);
        }

        self.members.extend(newcomers);
    }

    /// Removes members in one Commit and delivers it to every member, including
    /// the removed ones so they observe their own removal.
    fn remove(&mut self, member_ids: &[Vec<u8>]) -> Vec<Participant> {
        assert!(!member_ids.is_empty());
        let epoch_before = self.epoch();
        let removal = self
            .owner
            .remove_members(&self.owner_identity, member_ids)
            .expect("owner removes members");
        let epoch_after = self.epoch();
        assert_eq!(
            epoch_after,
            epoch_before + 1,
            "Remove must advance one epoch"
        );

        let mut removed = Vec::with_capacity(member_ids.len());
        let mut retained = Vec::with_capacity(self.members.len() - member_ids.len());
        for (index, mut member) in self.members.drain(..).enumerate() {
            let id = member.id();
            let processed = member
                .client
                .process_message_unverified(&removal.commit)
                .unwrap_or_else(|error| {
                    panic!(
                        "member {index} failed to process Remove commit at epoch {epoch_before}: {error}"
                    )
                });
            assert!(processed.epoch_advanced);
            assert_eq!(member.client.epoch().expect("member epoch"), epoch_after);
            if member_ids.contains(&id) {
                removed.push(member);
            } else {
                retained.push(member);
            }
        }
        assert_eq!(
            removed.len(),
            member_ids.len(),
            "all removed ids were present"
        );
        self.members = retained;
        removed
    }

    fn assert_converged(&self, context: &str) {
        let epoch = self.epoch();
        let expected = self.expected_ids();
        assert_eq!(
            expected.len(),
            self.members.len() + 1,
            "{context}: roster length"
        );
        let owner_ids: BTreeSet<Vec<u8>> = self
            .owner
            .members()
            .expect("owner members")
            .into_iter()
            .collect();
        assert_eq!(owner_ids, expected, "{context}: owner roster");
        assert_eq!(
            owner_ids.len(),
            self.members.len() + 1,
            "{context}: owner member count"
        );

        for (index, member) in self.members.iter().enumerate() {
            assert_eq!(
                member.client.epoch().expect("member epoch"),
                epoch,
                "{context}: member {index} epoch"
            );
            let ids: BTreeSet<Vec<u8>> = member
                .client
                .members()
                .expect("member members")
                .into_iter()
                .collect();
            assert_eq!(ids, expected, "{context}: member {index} roster");
        }
    }

    fn assert_all_decrypt(&mut self, payload: &[u8], context: &str) {
        let message = self
            .owner
            .create_message(&self.owner_identity, payload)
            .expect("owner encrypts");
        let owner_id = self.owner_identity.syna_id().as_bytes().to_vec();
        for (index, member) in self.members.iter_mut().enumerate() {
            let processed = member
                .client
                .process_message_unverified(&message)
                .unwrap_or_else(|error| {
                    panic!("{context}: member {index} failed to decrypt: {error}")
                });
            assert_eq!(
                processed.application.as_deref(),
                Some(payload),
                "{context}: member {index} plaintext"
            );
            assert_eq!(
                processed.sender.as_deref(),
                Some(owner_id.as_slice()),
                "{context}: member {index} sender"
            );
        }
    }
}

/// Decrypts an owner message with every remaining member and asserts that each
/// removed client fails.
fn assert_remaining_ok_and_removed_blocked(
    group: &mut TestGroup,
    removed: &mut [Participant],
    payload: &[u8],
    context: &str,
) {
    let message = group
        .owner
        .create_message(&group.owner_identity, payload)
        .expect("owner encrypts churn broadcast");
    for (index, member) in group.members.iter_mut().enumerate() {
        let processed = member
            .client
            .process_message_unverified(&message)
            .unwrap_or_else(|error| panic!("{context}: member {index} failed to decrypt: {error}"));
        assert_eq!(
            processed.application.as_deref(),
            Some(payload),
            "{context}: member {index} plaintext"
        );
    }
    for (index, participant) in removed.iter_mut().enumerate() {
        assert!(
            participant
                .client
                .process_message_unverified(&message)
                .is_err(),
            "{context}: removed member {index} decrypted a post-removal message"
        );
    }
}

fn replacement_batch(count: usize) -> Vec<Participant> {
    (0..count).map(|_| Participant::new()).collect()
}

/// Picks a stable, spread-out subset of member indices to remove.
fn removal_indices(member_count: usize, count: usize, round: usize) -> Vec<usize> {
    let mut indices = BTreeSet::new();
    let mut cursor = round * 5;
    while indices.len() < count {
        indices.insert(cursor % member_count);
        cursor += 7;
    }
    indices.into_iter().collect()
}

#[test]
fn fifty_member_group_churn_and_snapshots_stay_usable() {
    let started = Instant::now();
    let mut group = TestGroup::new();

    // Owner + 25 members in the first Add, then 24 more until 50 total. Every
    // one of the 49 members joins from the Welcome that carries the ratchet
    // tree.
    group.add(replacement_batch(INITIAL_BATCH));
    assert_eq!(group.epoch(), 1);
    group.add(replacement_batch(OWNER_PLUS_MEMBERS - 1 - INITIAL_BATCH));
    group.assert_converged("after initial 50-member setup");
    assert_eq!(group.members.len(), OWNER_PLUS_MEMBERS - 1);
    eprintln!(
        "setup: 50 members at epoch {} in {:?}",
        group.epoch(),
        started.elapsed()
    );

    // Four distinct senders: the owner and three members. Every member must
    // decrypt messages from at least three senders at the current epoch.
    struct Sent {
        author: Option<usize>,
        sender_id: Vec<u8>,
        payload: Vec<u8>,
        ciphertext: Vec<u8>,
    }

    let member_senders = [0_usize, 12, 37];
    let mut sent = Vec::with_capacity(member_senders.len() + 1);
    let payload = b"initial owner broadcast".to_vec();
    sent.push(Sent {
        author: None,
        sender_id: group.owner_identity.syna_id().as_bytes().to_vec(),
        payload: payload.clone(),
        ciphertext: group
            .owner
            .create_message(&group.owner_identity, &payload)
            .expect("owner sends"),
    });
    for index in member_senders {
        let payload = format!("initial member {index} broadcast").into_bytes();
        let member = &mut group.members[index];
        let sender_id = member.id();
        let ciphertext = member
            .client
            .create_message(&member.identity, &payload)
            .expect("member sends");
        sent.push(Sent {
            author: Some(index),
            sender_id,
            payload,
            ciphertext,
        });
    }

    let mut owner_senders = BTreeSet::new();
    for message in sent.iter().filter(|message| message.author.is_some()) {
        let processed = group
            .owner
            .process_message_unverified(&message.ciphertext)
            .expect("owner decrypts member message");
        assert_eq!(
            processed.application.as_deref(),
            Some(message.payload.as_slice())
        );
        assert_eq!(
            processed.sender.as_deref(),
            Some(message.sender_id.as_slice())
        );
        owner_senders.insert(message.sender_id.clone());
    }
    assert_eq!(owner_senders.len(), 3, "owner decrypts from three senders");

    for (index, member) in group.members.iter_mut().enumerate() {
        let mut senders = BTreeSet::new();
        for message in &sent {
            if message.author == Some(index) {
                continue;
            }
            let processed = member
                .client
                .process_message_unverified(&message.ciphertext)
                .unwrap_or_else(|error| {
                    panic!("member {index} failed to decrypt initial traffic: {error}")
                });
            assert_eq!(
                processed.application.as_deref(),
                Some(message.payload.as_slice()),
                "member {index} plaintext from {:?}",
                message.author
            );
            assert_eq!(
                processed.sender.as_deref(),
                Some(message.sender_id.as_slice()),
                "member {index} authenticated sender"
            );
            senders.insert(message.sender_id.clone());
        }
        assert!(
            senders.len() >= 3,
            "member {index} decrypted from only {} senders",
            senders.len()
        );
    }
    eprintln!(
        "initial traffic: every member decrypted 3+ senders in {:?}",
        started.elapsed()
    );

    // Three churn rounds: remove 3-5 members, add the same number of fresh
    // KeyPackages, deliver Commit + Welcome, and converge.
    let mut all_removed = Vec::new();
    for (round, remove_count) in [3_usize, 4, 5].into_iter().enumerate() {
        let epoch_before = group.epoch();
        let indices = removal_indices(group.members.len(), remove_count, round);
        let removed_ids: Vec<Vec<u8>> = indices
            .iter()
            .map(|index| group.members[*index].id())
            .collect();
        let mut removed = group.remove(&removed_ids);
        assert_eq!(group.epoch(), epoch_before + 1);
        assert_eq!(group.members.len(), OWNER_PLUS_MEMBERS - 1 - remove_count);

        let newcomers = replacement_batch(remove_count);
        group.add(newcomers);
        assert_eq!(group.epoch(), epoch_before + 2);
        assert_eq!(group.members.len(), OWNER_PLUS_MEMBERS - 1);
        group.assert_converged(&format!("churn round {}", round + 1));

        let payload = format!("churn round {} broadcast", round + 1).into_bytes();
        assert_remaining_ok_and_removed_blocked(
            &mut group,
            &mut removed,
            &payload,
            &format!("churn round {}", round + 1),
        );
        for participant in &mut removed {
            assert!(
                participant
                    .client
                    .create_message(&participant.identity, b"removed sender")
                    .is_err(),
                "a removed member must not be able to send"
            );
        }
        all_removed.extend(removed);
        eprintln!(
            "churn round {}: -{remove_count} +{remove_count} at epoch {} in {:?}",
            round + 1,
            group.epoch(),
            started.elapsed()
        );

        // Snapshot/import the owner and two members after the second round,
        // while churn is still in progress, then continue using the restored
        // clients for the rest of the test.
        if round == 1 {
            let owner_state = group.owner.export_state().expect("export owner state");
            let restored_owner = MlsClient::import_state(&owner_state).expect("import owner");
            assert_eq!(restored_owner.active_group(), Some(GROUP_ID));
            assert_eq!(restored_owner.epoch().expect("owner epoch"), group.epoch());
            let owner_ids: BTreeSet<Vec<u8>> = restored_owner
                .members()
                .expect("restored owner members")
                .into_iter()
                .collect();
            assert_eq!(owner_ids, group.expected_ids());

            for index in [3_usize, group.members.len() - 2] {
                let state = group.members[index]
                    .client
                    .export_state()
                    .expect("export member state");
                let restored = MlsClient::import_state(&state).expect("import member");
                assert_eq!(restored.active_group(), Some(GROUP_ID));
                assert_eq!(restored.epoch().expect("member epoch"), group.epoch());
                let restored_ids: BTreeSet<Vec<u8>> = restored
                    .members()
                    .expect("restored member roster")
                    .into_iter()
                    .collect();
                assert_eq!(restored_ids, group.expected_ids());
                group.members[index].client = restored;
            }
            group.owner = restored_owner;
            group.assert_converged("after mid-churn snapshot import");

            let payload = b"after mid-churn snapshot import".to_vec();
            group.assert_all_decrypt(&payload, "after snapshot import");
            let (reply, restored_id) = {
                let member = &mut group.members[3];
                let reply = member
                    .client
                    .create_message(&member.identity, b"restored member reply")
                    .expect("restored member sends");
                (reply, member.id())
            };
            let processed = group
                .owner
                .process_message_unverified(&reply)
                .expect("owner decrypts restored member reply");
            assert_eq!(
                processed.application.as_deref(),
                Some(b"restored member reply".as_slice())
            );
            assert_eq!(processed.sender.as_deref(), Some(restored_id.as_slice()));
            let processed = group.members[4]
                .client
                .process_message_unverified(&reply)
                .expect("member decrypts restored member reply");
            assert_eq!(
                processed.application.as_deref(),
                Some(b"restored member reply".as_slice())
            );
            eprintln!(
                "snapshot: owner and 2 members restored at epoch {} in {:?}",
                group.epoch(),
                started.elapsed()
            );
        }
    }

    // Self-remove proposal from a member, committed by the owner. Remaining
    // members must see the proposal before the commit that references it.
    assert_eq!(group.members.len(), OWNER_PLUS_MEMBERS - 1);
    let leaving_index = 5;
    let (proposal, leaving_id) = {
        let member = &mut group.members[leaving_index];
        let proposal = member
            .client
            .propose_self_remove(&member.identity)
            .expect("member proposes self-removal");
        (proposal, member.id())
    };
    assert!(!proposal.is_empty());
    let epoch_before = group.epoch();
    for (index, member) in group.members.iter_mut().enumerate() {
        if index == leaving_index {
            continue;
        }
        let processed = member
            .client
            .process_message_unverified(&proposal)
            .unwrap_or_else(|error| panic!("member {index} failed to process proposal: {error}"));
        assert!(!processed.epoch_advanced);
        assert!(processed.application.is_none());
        assert_eq!(member.client.epoch().expect("member epoch"), epoch_before);
    }
    let processed = group
        .owner
        .process_message_unverified(&proposal)
        .expect("owner processes self-remove proposal");
    assert!(!processed.epoch_advanced);
    assert!(processed.application.is_none());
    assert_eq!(group.epoch(), epoch_before);

    let epoch_commit = group
        .owner
        .commit_pending_proposals(&group.owner_identity)
        .expect("owner commits self-remove proposal");
    assert!(!epoch_commit.commit.is_empty());
    assert_eq!(group.epoch(), epoch_before + 1);
    let mut leaving = None;
    let mut retained = Vec::with_capacity(group.members.len() - 1);
    for (index, mut member) in group.members.drain(..).enumerate() {
        let processed = member
            .client
            .process_message_unverified(&epoch_commit.commit)
            .unwrap_or_else(|error| {
                panic!("member {index} failed to process self-remove commit: {error}")
            });
        assert!(processed.epoch_advanced);
        assert_eq!(
            member.client.epoch().expect("member epoch"),
            epoch_before + 1
        );
        if member.id() == leaving_id {
            leaving = Some(member);
        } else {
            retained.push(member);
        }
    }
    group.members = retained;
    let mut leaving = leaving.expect("self-removed member was present");
    group.assert_converged("after member self-removal");
    assert_eq!(group.members.len(), OWNER_PLUS_MEMBERS - 2);
    assert!(
        leaving
            .client
            .create_message(&leaving.identity, b"i already left")
            .is_err(),
        "a self-removed member must not be able to send"
    );
    all_removed.push(leaving);

    let final_payload = b"final post-churn broadcast".to_vec();
    group.assert_all_decrypt(&final_payload, "final broadcast");
    let final_message = group
        .owner
        .create_message(&group.owner_identity, &final_payload)
        .expect("owner encrypts final broadcast");
    for (index, participant) in all_removed.iter_mut().enumerate() {
        assert!(
            participant
                .client
                .process_message_unverified(&final_message)
                .is_err(),
            "removed participant {index} decrypted the final message"
        );
    }
    // Two setup commits, two commits per churn round, one self-remove commit.
    assert_eq!(group.epoch(), 2 + 2 * 3 + 1);
    eprintln!(
        "done: {} members, epoch {}, {} removed clients locked out, elapsed {:?}",
        group.members.len() + 1,
        group.epoch(),
        all_removed.len(),
        started.elapsed()
    );
}
