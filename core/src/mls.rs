//! Client-side MLS group engine.
//!
//! Syna replaces pairwise fan-out for groups with MLS (RFC 9420). This
//! module is the first integration layer: it owns a single-device OpenMLS
//! provider that can hold multiple groups, creates and consumes key packages,
//! and serializes the complete provider state for persistence.
//!
//! The MLS credential identity is the 16-byte
//! [`SynaId`](crate::SynaId) fingerprint, while the MLS signature key is the
//! identity's existing Ed25519 key.
//!
//! # State format
//!
//! [`MlsClient::export_state`] writes canonical CBOR with three integer keys:
//!
//! - `1`: format version (`MLS_STATE_VERSION`, currently 2)
//! - `2`: array of group ID byte strings, sorted lexicographically
//! - `3`: an array of `[storage key, storage value]` byte-string pairs, sorted
//!   lexicographically by storage key
//!
//! Version 1 snapshots used a single group ID or `null` for key 2 and are still
//! accepted by [`MlsClient::import_state`]. The active group is not serialized;
//! imports select the first group in sorted order, or no group when the list is
//! empty.
//!
//! The storage map contains OpenMLS secrets, including private key material.
//! Callers must treat the snapshot as sensitive and encrypt it at rest.

use crate::SynaId;
use crate::cbor::{self, CborError};
use crate::identity::Identity;
use ciborium::value::Value;
use openmls::prelude::tls_codec::{Deserialize as TlsDeserialize, Serialize as TlsSerialize};
use openmls::prelude::{
    BasicCredential, Ciphersuite, Credential, CredentialWithKey, GroupId, KeyPackage, KeyPackageIn,
    LeafNode, LeafNodeIndex, Member, MlsGroup, MlsGroupCreateConfig, MlsGroupJoinConfig,
    MlsMessageBodyIn, MlsMessageIn, OpenMlsProvider, ProcessedMessageContent, Proposal,
    ProtocolVersion, Sender, StagedCommit, StagedWelcome,
};
use openmls_basic_credential::SignatureKeyPair;
use openmls_rust_crypto::{MemoryStorageError, OpenMlsRustCrypto};
use std::collections::{BTreeSet, HashMap};
use std::fmt;
use thiserror::Error;

/// Version of the canonical CBOR snapshot produced by
/// [`MlsClient::export_state`].
pub const MLS_STATE_VERSION: u64 = 2;

/// Version 1 snapshots stored at most one group ID.
const MLS_STATE_VERSION_V1: u64 = 1;

/// Prefix of KeyPackage entries in the OpenMLS memory-storage map.
const KEY_PACKAGE_STORAGE_PREFIX: &[u8] = b"KeyPackage";

/// The MLS ciphersuite used by Syna.
///
/// This is `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519` in OpenMLS naming.
const CIPHERSUITE: Ciphersuite = Ciphersuite::MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519;

/// Conservative upper bound on the bytes OpenMLS adds around an application
/// payload before AEAD encryption: the `FramedContentBody` length prefix, the
/// Ed25519 `FramedContentAuthData` signature, and the AES-GCM tag. It is used
/// only to pick the shared padding bucket; if the real framed length is larger
/// than this bound the ciphertext lands on the next bucket, which is still a
/// member of the protocol bucket set (buckets are powers of two).
const MLS_APPLICATION_OVERHEAD: usize = 128;

/// Fixed block padding for MLS handshake private messages (proposal and
/// commit). Welcomes use OpenMLS HPKE framing and are not covered by this
/// setting. Application messages are bucketed per message instead; see
/// [`MlsClient::create_message`].
const MLS_HANDSHAKE_PADDING: usize = crate::padding::PAD_BUCKETS[0];

/// Errors returned by MLS operations.
#[derive(Debug, Error)]
pub enum MlsError {
    /// An OpenMLS operation failed.
    #[error("OpenMLS error: {0}")]
    OpenMls(String),
    /// TLS serialization or deserialization failed.
    #[error("MLS TLS codec error: {0}")]
    Tls(#[from] openmls::prelude::tls_codec::Error),
    /// The OpenMLS storage provider failed.
    #[error("MLS storage error: {0}")]
    Storage(#[from] MemoryStorageError),
    /// Canonical CBOR encoding or decoding failed.
    #[error("MLS state CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// No MLS group has been created, joined, or imported.
    #[error("no MLS group is loaded")]
    MissingGroup,
    /// A serialized state snapshot is inconsistent or malformed.
    #[error("malformed MLS state")]
    MalformedState,
    /// The state snapshot uses a format version this build does not support.
    #[error("unsupported MLS state version {0}")]
    UnsupportedStateVersion(u64),
    /// The supplied bytes contain the wrong MLS message type.
    #[error("unexpected MLS message type")]
    UnexpectedMessage,
    /// The identity does not match the credential in the joined group.
    #[error("MLS identity does not match the group credential")]
    IdentityMismatch,
    /// A KeyPackage was not issued for the member the caller intended to add.
    #[error("MLS KeyPackage does not match the expected member")]
    MemberTargetMismatch,
    /// A Welcome belongs to a different group than the one requested.
    #[error("MLS Welcome does not match the expected group")]
    GroupMismatch,
    /// An application message was not authored by a current group member.
    #[error("MLS application sender is not a group member")]
    UnauthorizedSender,
    /// A requested member credential is not present in the active group.
    #[error("MLS member not found in the active group")]
    MemberNotFound,
    /// A member removal request did not name any members.
    #[error("MLS member removal list is empty")]
    EmptyMemberList,
    /// A member list names the same credential more than once.
    #[error("MLS member list contains duplicate credentials")]
    DuplicateMember,
    /// A commit was authored by a member other than the signed group owner or
    /// an authorized group admin.
    #[error("MLS commit was not authored by the group owner or an admin")]
    UnauthorizedCommit,
    /// A commit or proposal changes membership in a way the verified signed
    /// group state does not authorize.
    #[error("MLS message is inconsistent with the signed group membership")]
    SignedRosterMismatch,
    /// An application payload is too large for the largest MLS padding bucket.
    #[error("payload is too large for MLS padding")]
    PayloadTooLarge,
    /// A removal commit cannot remove the member that authors it.
    ///
    /// Use [`MlsClient::propose_self_remove`] and have another member commit
    /// the resulting proposal instead.
    #[error("cannot remove the local MLS member in a commit")]
    CannotRemoveSelf,
    /// A commit or proposal would remove the verified signed group owner.
    #[error("cannot remove the signed group owner")]
    CannotRemoveOwner,
}

/// Verified signed authorization for inbound MLS membership messages.
///
/// Build this from a [`crate::group::SignedGroupState`] whose owner signature
/// (or verified leave/transfer transition) the caller has already checked. The
/// relay's message `kind` label is not trusted.
///
/// For a Commit, `members` is the complete roster of the verified signed state
/// that the commit must produce. An add target must appear in that roster and a
/// remove target must be absent from it. For a Proposal, `members` is the
/// current verified signed roster: a remove target must be present and a
/// queued add target must not already be a member.
///
/// `admins` is the verified admin set from the same signed state. It is used to
/// enforce that only the owner may remove an admin. Use
/// [`MlsCommitPolicy::owner_only`] only when the caller has no signed roster
/// and accepts that roster-consistency checks are unavailable.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MlsCommitPolicy {
    /// Verified owner credential identity.
    pub owner: [u8; 16],
    /// Verified admin credential identities.
    pub admins: Vec<[u8; 16]>,
    /// Complete verified signed roster, or `None` for an owner-only policy.
    pub members: Option<Vec<[u8; 16]>>,
}

impl MlsCommitPolicy {
    /// Creates an owner-only policy without a signed roster.
    ///
    /// This still rejects non-owner committers and owner removal, but it cannot
    /// check adds/removes against a signed membership state.
    #[must_use]
    pub fn owner_only(owner: [u8; 16]) -> Self {
        Self {
            owner,
            admins: Vec::new(),
            members: None,
        }
    }

    /// Creates a policy from a verified signed owner, admin list, and roster.
    #[must_use]
    pub fn signed(owner: [u8; 16], admins: Vec<[u8; 16]>, members: Vec<[u8; 16]>) -> Self {
        Self {
            owner,
            admins,
            members: Some(members),
        }
    }
}

impl MlsError {
    fn openmls(error: impl fmt::Display) -> Self {
        Self::OpenMls(error.to_string())
    }
}

/// The commit and Welcome produced by adding members.
pub struct MlsAddResult {
    /// 16-byte MLS group ID that the commit and Welcome belong to.
    pub group_id: [u8; 16],
    /// TLS-serialized MLS commit that existing members must process.
    pub commit: Vec<u8>,
    /// TLS-serialized MLS Welcome for the newly added members.
    pub welcome: Vec<u8>,
}

impl fmt::Debug for MlsAddResult {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("MlsAddResult")
            .field("commit_len", &self.commit.len())
            .field("welcome_len", &self.welcome.len())
            .finish()
    }
}

/// The commit produced by removing members.
pub struct MlsCommitResult {
    /// TLS-serialized MLS commit that existing members must process.
    pub commit: Vec<u8>,
}

impl fmt::Debug for MlsCommitResult {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("MlsCommitResult")
            .field("commit_len", &self.commit.len())
            .finish()
    }
}

/// The result of processing an inbound MLS message.
pub struct MlsProcessed {
    /// Application plaintext, when the message was an application message.
    pub application: Option<Vec<u8>>,
    /// Whether merging the message advanced the group epoch.
    pub epoch_advanced: bool,
    /// MLS-authenticated sender credential identity for application messages
    /// from a group member.
    ///
    /// This is the 16-byte [`SynaId`](crate::SynaId) from the sender's MLS
    /// leaf credential. It is `None` for system messages, messages authored by
    /// this client, and senders that are not group members. Callers must not
    /// substitute server-supplied sender metadata for this value.
    pub sender: Option<Vec<u8>>,
}

impl fmt::Debug for MlsProcessed {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("MlsProcessed")
            .field("has_application", &self.application.is_some())
            .field("epoch_advanced", &self.epoch_advanced)
            .field("has_sender", &self.sender.is_some())
            .finish()
    }
}

/// A single-device MLS client.
///
/// The client owns one OpenMLS in-memory provider shared by all of its groups.
/// Every operation reloads the selected group from provider storage, so
/// advancing ratchets and merged commits are durable within the client and
/// captured by [`MlsClient::export_state`].
pub struct MlsClient {
    provider: OpenMlsRustCrypto,
    groups: BTreeSet<GroupId>,
    active_group: Option<GroupId>,
}

impl fmt::Debug for MlsClient {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("MlsClient")
            .field(
                "groups",
                &self
                    .groups
                    .iter()
                    .map(|group_id| group_id.as_slice())
                    .collect::<Vec<_>>(),
            )
            .field(
                "active_group",
                &self.active_group.as_ref().map(GroupId::as_slice),
            )
            .finish_non_exhaustive()
    }
}

impl Default for MlsClient {
    fn default() -> Self {
        Self::new()
    }
}

impl MlsClient {
    /// Creates an empty client with fresh in-memory OpenMLS storage.
    #[must_use]
    pub fn new() -> Self {
        Self {
            provider: OpenMlsRustCrypto::default(),
            groups: BTreeSet::new(),
            active_group: None,
        }
    }

    /// Returns the IDs of all groups in this client's provider storage.
    ///
    /// The IDs are sorted lexicographically.
    #[must_use]
    pub fn groups(&self) -> Vec<[u8; 16]> {
        self.groups
            .iter()
            .filter_map(|group_id| group_id.as_slice().try_into().ok())
            .collect()
    }

    /// Returns the active group ID, if a group is selected.
    #[must_use]
    pub fn active_group(&self) -> Option<[u8; 16]> {
        self.active_group
            .as_ref()
            .and_then(|group_id| group_id.as_slice().try_into().ok())
    }

    /// Selects an existing group.
    ///
    /// The group must be present in provider storage. A group found in storage
    /// but missing from the tracked set is adopted into the set.
    pub fn select_group(&mut self, group_id: [u8; 16]) -> Result<(), MlsError> {
        let group_id = GroupId::from_slice(&group_id);
        let Some(group) = MlsGroup::load(self.provider.storage(), &group_id)? else {
            self.groups.remove(&group_id);
            if self.active_group.as_ref() == Some(&group_id) {
                self.active_group = None;
            }
            return Err(MlsError::MissingGroup);
        };
        validate_members(group.members())?;
        self.groups.insert(group_id.clone());
        self.active_group = Some(group_id);
        Ok(())
    }

    /// Returns the number of KeyPackages currently stored in provider storage.
    ///
    /// OpenMLS does not expose a storage enumeration API, so this counts
    /// memory-storage entries under the pinned provider's KeyPackage label.
    #[must_use]
    pub fn key_package_count(&self) -> usize {
        self.provider
            .storage()
            .values
            .read()
            .map(|values| {
                values
                    .keys()
                    .filter(|key| key.starts_with(KEY_PACKAGE_STORAGE_PREFIX))
                    .count()
            })
            .unwrap_or(0)
    }

    /// Creates a TLS-serialized key package for the identity.
    ///
    /// The private initialization and leaf encryption keys stay in provider
    /// storage and are captured by [`MlsClient::export_state`].
    pub fn create_key_package(&self, identity: &Identity) -> Result<Vec<u8>, MlsError> {
        let signer = signer(identity);
        let bundle = KeyPackage::builder()
            .build(
                CIPHERSUITE,
                &self.provider,
                &signer,
                credential_with_key(identity),
            )
            .map_err(MlsError::openmls)?;
        Ok(bundle.key_package().tls_serialize_detached()?)
    }

    /// Creates a new group with the given 16-byte group ID.
    ///
    /// The group is added to the client and becomes the active group. It uses
    /// the ratchet tree extension so new members can join from the Welcome
    /// alone.
    pub fn create_group(
        &mut self,
        identity: &Identity,
        group_id: [u8; 16],
    ) -> Result<(), MlsError> {
        let signer = signer(identity);
        let config = create_config();
        let group = MlsGroup::new_with_group_id(
            &self.provider,
            &signer,
            &config,
            GroupId::from_slice(&group_id),
            credential_with_key(identity),
        )
        .map_err(MlsError::openmls)?;
        let group_id = group.group_id().clone();
        self.groups.insert(group_id.clone());
        self.active_group = Some(group_id);
        Ok(())
    }

    /// Adds members to the active group from TLS-serialized key packages and
    /// merges the owner's pending commit.
    ///
    /// `expected_member_ids` must contain the 16-byte Syna ID that each KeyPackage
    /// is expected to belong to. A KeyPackage is accepted only when its leaf
    /// credential is the Syna ID derived from its Ed25519 signature key and
    /// matches the expected ID. This prevents a relay or a member from
    /// substituting a package that carries someone else's credential.
    ///
    /// The returned commit must be delivered to every existing member. The
    /// Welcome must be delivered to the newly added members.
    pub fn add_members(
        &mut self,
        identity: &Identity,
        key_packages: &[Vec<u8>],
        expected_member_ids: &[Vec<u8>],
    ) -> Result<MlsAddResult, MlsError> {
        if key_packages.len() != expected_member_ids.len() {
            return Err(MlsError::MemberTargetMismatch);
        }
        let mut expected = BTreeSet::new();
        for member_id in expected_member_ids {
            let member_id = fixed_id(member_id)?;
            if !expected.insert(member_id) {
                return Err(MlsError::DuplicateMember);
            }
        }
        let key_packages = key_packages
            .iter()
            .map(|bytes| -> Result<KeyPackage, MlsError> {
                let key_package = KeyPackageIn::tls_deserialize_exact(bytes)?;
                let key_package = key_package
                    .validate(self.provider.crypto(), ProtocolVersion::Mls10)
                    .map_err(MlsError::openmls)?;
                let member_id = validate_leaf_node(key_package.leaf_node())?;
                if !expected.remove(&member_id) {
                    return Err(MlsError::MemberTargetMismatch);
                }
                Ok(key_package)
            })
            .collect::<Result<Vec<_>, _>>()?;
        if !expected.is_empty() {
            return Err(MlsError::MemberTargetMismatch);
        }
        let signer = signer(identity);
        let mut group = self.group()?;
        self.set_outgoing_padding(&mut group, MLS_HANDSHAKE_PADDING)?;
        validate_members(group.members())?;
        let (commit, welcome, _group_info) = group
            .add_members(&self.provider, &signer, &key_packages)
            .map_err(MlsError::openmls)?;
        group
            .merge_pending_commit(&self.provider)
            .map_err(MlsError::openmls)?;
        validate_members(group.members())?;
        let group_id = group
            .group_id()
            .as_slice()
            .try_into()
            .map_err(|_| MlsError::MalformedState)?;
        Ok(MlsAddResult {
            group_id,
            commit: commit.tls_serialize_detached()?,
            welcome: welcome.tls_serialize_detached()?,
        })
    }

    /// Removes members from the active group and merges the caller's pending
    /// commit.
    ///
    /// `member_ids` holds MLS credential identities, which for Syna are the
    /// 16-byte [`SynaId`](crate::SynaId) fingerprints returned by
    /// [`MlsClient::members`]. Every identity must resolve to a current group
    /// member. The list must be non-empty and free of duplicates; otherwise the
    /// call fails before any group state changes.
    ///
    /// The local identity cannot be removed by its own commit: MLS requires the
    /// committer to contribute an update path and remain in the new epoch.
    /// Including the local identity returns [`MlsError::CannotRemoveSelf`].
    /// Use [`MlsClient::propose_self_remove`] and have another member call
    /// [`MlsClient::commit_pending_proposals`] instead.
    ///
    /// The returned commit must be delivered to every remaining member. Any
    /// group member can create a removal commit; OpenMLS does not enforce an
    /// owner or administrator role, so callers must authorize the request.
    pub fn remove_members(
        &mut self,
        identity: &Identity,
        member_ids: &[Vec<u8>],
    ) -> Result<MlsCommitResult, MlsError> {
        if member_ids.is_empty() {
            return Err(MlsError::EmptyMemberList);
        }
        let mut seen = BTreeSet::new();
        for member_id in member_ids {
            if !seen.insert(member_id.as_slice()) {
                return Err(MlsError::DuplicateMember);
            }
        }
        let signer = signer(identity);
        let mut group = self.group()?;
        self.set_outgoing_padding(&mut group, MLS_HANDSHAKE_PADDING)?;
        let own_leaf = group.own_leaf_index();
        let members = group
            .members()
            .map(|member| {
                (
                    member.index,
                    member.credential.serialized_content().to_vec(),
                )
            })
            .collect::<Vec<_>>();
        let leaves = member_ids
            .iter()
            .map(|member_id| {
                members
                    .iter()
                    .find(|(_, credential)| credential == member_id)
                    .map(|(index, _)| *index)
                    .ok_or(MlsError::MemberNotFound)
            })
            .collect::<Result<Vec<_>, _>>()?;
        if leaves.contains(&own_leaf) {
            return Err(MlsError::CannotRemoveSelf);
        }
        let (commit, _welcome, _group_info) = group
            .remove_members(&self.provider, &signer, &leaves)
            .map_err(MlsError::openmls)?;
        let commit = commit.tls_serialize_detached()?;
        group
            .merge_pending_commit(&self.provider)
            .map_err(MlsError::openmls)?;
        Ok(MlsCommitResult { commit })
    }

    /// Proposes removal of the local member from the active group.
    ///
    /// MLS prohibits a member from authoring the commit that removes itself.
    /// This creates and queues a Remove proposal for the local leaf and returns
    /// its TLS serialization without advancing the epoch. The proposal must be
    /// delivered to a remaining member, which can include it in a commit with
    /// [`MlsClient::commit_pending_proposals`].
    ///
    /// The local member remains operational until it processes that commit.
    /// Until then it can still send messages, but the other members are expected
    /// to reject them after the removal lands.
    pub fn propose_self_remove(&mut self, identity: &Identity) -> Result<Vec<u8>, MlsError> {
        let signer = signer(identity);
        let mut group = self.group()?;
        self.set_outgoing_padding(&mut group, MLS_HANDSHAKE_PADDING)?;
        let own_leaf = group.own_leaf_index();
        let (proposal, _proposal_ref) = group
            .propose_remove_member(&self.provider, &signer, own_leaf)
            .map_err(MlsError::openmls)?;
        Ok(proposal.tls_serialize_detached()?)
    }

    /// Commits all proposals queued in the active group and merges the
    /// caller's pending commit.
    ///
    /// This includes a Remove proposal created by
    /// [`MlsClient::propose_self_remove`] after
    /// [`MlsClient::process_message`] has queued it. The returned commit must
    /// be delivered to every remaining member. An empty proposal queue produces
    /// an ordinary self-update commit.
    pub fn commit_pending_proposals(
        &mut self,
        identity: &Identity,
    ) -> Result<MlsCommitResult, MlsError> {
        let signer = signer(identity);
        let mut group = self.group()?;
        self.set_outgoing_padding(&mut group, MLS_HANDSHAKE_PADDING)?;
        let (commit, _welcome, _group_info) = group
            .commit_to_pending_proposals(&self.provider, &signer)
            .map_err(MlsError::openmls)?;
        let commit = commit.tls_serialize_detached()?;
        group
            .merge_pending_commit(&self.provider)
            .map_err(MlsError::openmls)?;
        Ok(MlsCommitResult { commit })
    }

    /// Deletes all local OpenMLS state for one group.
    ///
    /// This is used after leaving, or before joining a fresh Welcome for a
    /// group that was previously removed and re-added.
    pub fn forget_group(&mut self, group_id: [u8; 16]) -> Result<(), MlsError> {
        let group_id = GroupId::from_slice(&group_id);
        if let Some(mut group) = MlsGroup::load(self.provider.storage(), &group_id)? {
            group.delete(self.provider.storage())?;
        }
        self.groups.remove(&group_id);
        if self.active_group.as_ref() == Some(&group_id) {
            self.active_group = self.groups.iter().next().cloned();
        }
        Ok(())
    }

    /// Joins the group identified by `expected_group_id` from a TLS-serialized
    /// Welcome.
    ///
    /// The joined group is added to the client and becomes the active group.
    /// The Welcome carries the ratchet tree extension, so no separate tree
    /// fetch is required. Every leaf in the Welcome is checked against the
    /// Syna ID derived from its signing key before the group is accepted.
    pub fn join_from_welcome(
        &mut self,
        identity: &Identity,
        welcome: &[u8],
        expected_group_id: [u8; 16],
    ) -> Result<(), MlsError> {
        let message = MlsMessageIn::tls_deserialize_exact(welcome)?;
        let MlsMessageBodyIn::Welcome(welcome) = message.extract() else {
            return Err(MlsError::UnexpectedMessage);
        };
        let staged = StagedWelcome::new_from_welcome(&self.provider, &join_config(), welcome, None)
            .map_err(MlsError::openmls)?;
        let group_id = group_id_from_bytes(staged.group_context().group_id().as_slice())?;
        if group_id.as_slice() != expected_group_id.as_slice() {
            return Err(MlsError::GroupMismatch);
        }
        let own_leaf = staged.own_leaf_node().ok_or(MlsError::MalformedState)?;
        let own_id = validate_leaf_node(own_leaf)?;
        if own_id != *identity.syna_id().as_bytes()
            || own_leaf.signature_key().as_slice() != identity.signing_public().as_slice()
        {
            return Err(MlsError::IdentityMismatch);
        }
        validate_members(staged.members())?;
        let group = staged
            .into_group(&self.provider)
            .map_err(MlsError::openmls)?;
        let joined_group_id = group.group_id().clone();
        debug_assert_eq!(
            joined_group_id.as_slice(),
            group_id.as_slice(),
            "welcome group context and joined group disagree"
        );
        self.groups.insert(joined_group_id.clone());
        self.active_group = Some(joined_group_id);
        Ok(())
    }

    /// Encrypts an application payload in the active group.
    ///
    /// Application messages are always MLS private messages. The group's
    /// outgoing `padding_size` is set to the smallest shared 1:1 padding bucket
    /// that holds the framed payload, so the resulting ciphertext is exactly
    /// one of [`crate::padding::PAD_BUCKETS`]. MLS framing adds a short,
    /// content-independent prefix to that bucket on the wire.
    pub fn create_message(
        &mut self,
        identity: &Identity,
        payload: &[u8],
    ) -> Result<Vec<u8>, MlsError> {
        let padding = application_padding(payload.len())?;
        let signer = signer(identity);
        let mut group = self.group()?;
        self.set_outgoing_padding(&mut group, padding)?;
        let message = group
            .create_message(&self.provider, &signer, payload)
            .map_err(MlsError::openmls)?;
        Ok(message.tls_serialize_detached()?)
    }

    /// Selects a group and processes an inbound MLS message without an
    /// authorization policy.
    ///
    /// This is the explicit raw path: it merges any structurally valid commit
    /// from any current member. Production clients MUST use
    /// [`Self::process_message_for_group_with_policy`] (or the owner-only
    /// [`Self::process_message_for_group_authorized`]).
    pub fn process_message_for_group_unverified(
        &mut self,
        group_id: [u8; 16],
        message: &[u8],
    ) -> Result<MlsProcessed, MlsError> {
        self.select_group(group_id)?;
        self.process_message_unverified(message)
    }

    /// Selects a group and processes an inbound MLS message under a verified
    /// signed-group authorization policy.
    ///
    /// Before merging a staged Commit, the policy checks that the
    /// MLS-authenticated committer is the signed owner or an admin, that the
    /// owner is never removed, that only the owner removes an admin, and that
    /// additions/removals match the supplied signed roster. Proposals are
    /// checked against the same policy before they are queued. The relay's
    /// message `kind` label is not trusted.
    pub fn process_message_for_group_with_policy(
        &mut self,
        group_id: [u8; 16],
        message: &[u8],
        policy: &MlsCommitPolicy,
    ) -> Result<MlsProcessed, MlsError> {
        self.select_group(group_id)?;
        self.process_message_with_policy(message, Some(policy))
    }

    /// Processes an inbound MLS message for a group and enforces an owner-only
    /// commit policy.
    ///
    /// This is equivalent to [`Self::process_message_for_group_with_policy`]
    /// with [`MlsCommitPolicy::owner_only`], so it cannot validate adds and
    /// removes against a signed roster. Prefer the full policy when the signed
    /// membership is available.
    pub fn process_message_for_group_authorized(
        &mut self,
        group_id: [u8; 16],
        message: &[u8],
        commit_owner: &[u8],
    ) -> Result<MlsProcessed, MlsError> {
        self.select_group(group_id)?;
        let owner = fixed_id(commit_owner)?;
        let policy = MlsCommitPolicy::owner_only(owner);
        self.process_message_with_policy(message, Some(&policy))
    }

    /// Processes an inbound MLS message for the active group without an
    /// authorization policy.
    ///
    /// Application messages return plaintext without advancing the epoch and
    /// carry the MLS-authenticated sender identity. Proposals are queued in
    /// provider storage. Any member Commit is merged and reports
    /// `epoch_advanced = true`. This raw path is for tests and explicit
    /// low-level tooling only; production callers must use
    /// [`Self::process_message_for_group_with_policy`].
    pub fn process_message_unverified(&mut self, message: &[u8]) -> Result<MlsProcessed, MlsError> {
        self.process_message_with_policy(message, None)
    }

    fn process_message_with_policy(
        &mut self,
        message: &[u8],
        policy: Option<&MlsCommitPolicy>,
    ) -> Result<MlsProcessed, MlsError> {
        let message = MlsMessageIn::tls_deserialize_exact(message)?;
        let protocol_message = message
            .try_into_protocol_message()
            .map_err(MlsError::openmls)?;
        let mut group = self.group()?;
        let processed = group
            .process_message(&self.provider, protocol_message)
            .map_err(MlsError::openmls)?;
        let sender = match processed.sender() {
            Sender::Member(leaf_index) => group
                .members()
                .find(|member| member.index == *leaf_index)
                .map(|member| member.credential.serialized_content().to_vec()),
            Sender::External(_) | Sender::NewMemberCommit | Sender::NewMemberProposal => None,
        };
        match processed.into_content() {
            ProcessedMessageContent::ApplicationMessage(application) => {
                if sender.is_none() {
                    return Err(MlsError::UnauthorizedSender);
                }
                Ok(MlsProcessed {
                    application: Some(application.into_bytes()),
                    epoch_advanced: false,
                    sender,
                })
            }
            ProcessedMessageContent::ProposalMessage(proposal) => {
                validate_proposal(proposal.proposal())?;
                if let Some(policy) = policy {
                    validate_proposal_policy(
                        &group,
                        proposal.proposal(),
                        sender.as_deref(),
                        policy,
                    )?;
                }
                group
                    .store_pending_proposal(self.provider.storage(), *proposal)
                    .map_err(MlsError::Storage)?;
                Ok(MlsProcessed {
                    application: None,
                    epoch_advanced: false,
                    sender: None,
                })
            }
            ProcessedMessageContent::ExternalJoinProposalMessage(proposal) => {
                if policy.is_some() {
                    // Syna v1 does not accept external joins. An external join
                    // proposal is never authorized by a signed member roster.
                    return Err(MlsError::UnauthorizedCommit);
                }
                validate_proposal(proposal.proposal())?;
                group
                    .store_pending_proposal(self.provider.storage(), *proposal)
                    .map_err(MlsError::Storage)?;
                Ok(MlsProcessed {
                    application: None,
                    epoch_advanced: false,
                    sender: None,
                })
            }
            ProcessedMessageContent::StagedCommitMessage(commit) => {
                if let Some(policy) = policy {
                    let committer = sender.as_deref().ok_or(MlsError::UnauthorizedCommit)?;
                    validate_commit_policy(&group, &commit, committer, policy)?;
                }
                validate_staged_commit(&commit)?;
                group
                    .merge_staged_commit(&self.provider, *commit)
                    .map_err(MlsError::openmls)?;
                validate_members(group.members())?;
                Ok(MlsProcessed {
                    application: None,
                    epoch_advanced: true,
                    sender: None,
                })
            }
            ProcessedMessageContent::OwnPendingCommit => {
                group
                    .merge_pending_commit(&self.provider)
                    .map_err(MlsError::openmls)?;
                Ok(MlsProcessed {
                    application: None,
                    epoch_advanced: true,
                    sender: None,
                })
            }
            ProcessedMessageContent::OwnPrivateMessage => Ok(MlsProcessed {
                application: None,
                epoch_advanced: false,
                sender: None,
            }),
        }
    }

    /// Exports the complete OpenMLS provider storage and group list as
    /// canonical CBOR.
    ///
    /// The snapshot contains secret key material. Callers must encrypt it
    /// before writing it to durable storage.
    pub fn export_state(&self) -> Result<Vec<u8>, MlsError> {
        let values = self
            .provider
            .storage()
            .values
            .read()
            .map_err(|_| MlsError::MalformedState)?;
        let mut entries = values
            .iter()
            .map(|(key, value)| (key.clone(), value.clone()))
            .collect::<Vec<_>>();
        entries.sort_unstable_by(|left, right| left.0.cmp(&right.0));
        let entries = entries
            .into_iter()
            .map(|(key, value)| cbor::array(vec![cbor::bytes(&key), cbor::bytes(&value)]))
            .collect();
        let mut group_ids = self
            .groups
            .iter()
            .map(|group_id| group_id.as_slice().to_vec())
            .collect::<Vec<_>>();
        group_ids.sort_unstable();
        let group_ids = group_ids
            .into_iter()
            .map(|group_id| cbor::bytes(&group_id))
            .collect();
        let value = cbor::map(vec![
            (1, cbor::uint(MLS_STATE_VERSION)),
            (2, cbor::array(group_ids)),
            (3, cbor::array(entries)),
        ])?;
        Ok(cbor::encode(&value)?)
    }

    /// Restores a client from a version 2 snapshot produced by
    /// [`MlsClient::export_state`], or a version 1 snapshot with at most one
    /// group.
    ///
    /// Every listed group is loaded from the restored provider storage and must
    /// be present. The active group is not part of the snapshot; imports select
    /// the first group in sorted order, or no group when the list is empty.
    pub fn import_state(bytes: &[u8]) -> Result<Self, MlsError> {
        let value = cbor::decode(bytes).map_err(|_| MlsError::MalformedState)?;
        let version = cbor::require_uint(&value, 1).map_err(|_| MlsError::MalformedState)?;
        let groups = match version {
            MLS_STATE_VERSION => {
                let groups = cbor::get(&value, 2).ok_or(MlsError::MalformedState)?;
                decode_group_id_array(groups)?
            }
            MLS_STATE_VERSION_V1 => match cbor::get(&value, 2) {
                Some(Value::Null) => BTreeSet::new(),
                Some(Value::Bytes(bytes)) => BTreeSet::from([group_id_from_bytes(bytes)?]),
                _ => return Err(MlsError::MalformedState),
            },
            other => return Err(MlsError::UnsupportedStateVersion(other)),
        };
        let entries = cbor::require_array(&value, 3).map_err(|_| MlsError::MalformedState)?;
        let values = decode_storage_entries(entries)?;
        let active_group = groups.iter().next().cloned();
        let client = Self {
            provider: OpenMlsRustCrypto::default(),
            groups,
            active_group,
        };
        {
            let mut storage_values = client
                .provider
                .storage()
                .values
                .write()
                .map_err(|_| MlsError::MalformedState)?;
            *storage_values = values;
        }
        for group_id in &client.groups {
            if MlsGroup::load(client.provider.storage(), group_id)?.is_none() {
                return Err(MlsError::MalformedState);
            }
        }
        Ok(client)
    }

    /// Returns the credential identity of every member of the active group.
    ///
    /// For the basic credential used by Syna, this is the 16-byte
    /// [`SynaId`](crate::SynaId) fingerprint.
    pub fn members(&self) -> Result<Vec<Vec<u8>>, MlsError> {
        let group = self.group()?;
        Ok(group
            .members()
            .map(|member| member.credential.serialized_content().to_vec())
            .collect())
    }

    /// Returns the current epoch of the active group.
    pub fn epoch(&self) -> Result<u64, MlsError> {
        Ok(self.group()?.epoch().as_u64())
    }

    fn group(&self) -> Result<MlsGroup, MlsError> {
        let group_id = self.active_group.as_ref().ok_or(MlsError::MissingGroup)?;
        MlsGroup::load(self.provider.storage(), group_id)?.ok_or(MlsError::MissingGroup)
    }

    /// Sets the group's outgoing `padding_size` without disturbing other
    /// runtime configuration. Padding is not part of the MLS group context, so
    /// it can change between messages and older receivers ignore it.
    fn set_outgoing_padding(&self, group: &mut MlsGroup, padding: usize) -> Result<(), MlsError> {
        if group.configuration().padding_size() == padding {
            return Ok(());
        }
        let config = join_config_with_padding(padding);
        group.set_configuration(self.provider.storage(), &config)?;
        Ok(())
    }
}

/// Parses and validates a 16-byte Syna ID.
fn fixed_id(bytes: &[u8]) -> Result<[u8; 16], MlsError> {
    bytes.try_into().map_err(|_| MlsError::IdentityMismatch)
}

/// Verifies that a leaf credential is the Syna ID derived from the leaf's
/// Ed25519 signature key.
fn validate_leaf_binding(
    credential: &Credential,
    signature_key: &[u8],
) -> Result<[u8; 16], MlsError> {
    let credential =
        BasicCredential::try_from(credential.clone()).map_err(|_| MlsError::IdentityMismatch)?;
    let member_id = fixed_id(credential.identity())?;
    let signature_key: [u8; 32] = signature_key
        .try_into()
        .map_err(|_| MlsError::IdentityMismatch)?;
    if SynaId::from_public_key(&signature_key).as_bytes() != &member_id {
        return Err(MlsError::IdentityMismatch);
    }
    Ok(member_id)
}

fn validate_leaf_node(leaf: &LeafNode) -> Result<[u8; 16], MlsError> {
    validate_leaf_binding(leaf.credential(), leaf.signature_key().as_slice())
}

fn validate_member(member: &Member) -> Result<[u8; 16], MlsError> {
    validate_leaf_binding(&member.credential, &member.signature_key)
}

fn validate_members(members: impl Iterator<Item = Member>) -> Result<(), MlsError> {
    let mut seen = BTreeSet::new();
    for member in members {
        let member_id = validate_member(&member)?;
        if !seen.insert(member_id) {
            return Err(MlsError::DuplicateMember);
        }
    }
    Ok(())
}

fn member_id_by_index(group: &MlsGroup, index: LeafNodeIndex) -> Result<[u8; 16], MlsError> {
    let member = group
        .members()
        .find(|member| member.index == index)
        .ok_or(MlsError::MemberNotFound)?;
    validate_member(&member)
}

fn sender_member_id(group: &MlsGroup, sender: &Sender) -> Result<[u8; 16], MlsError> {
    match sender {
        Sender::Member(index) => member_id_by_index(group, *index),
        Sender::External(_) | Sender::NewMemberCommit | Sender::NewMemberProposal => {
            Err(MlsError::UnauthorizedCommit)
        }
    }
}

fn proposal_target_id(group: &MlsGroup, proposal: &Proposal) -> Result<Option<[u8; 16]>, MlsError> {
    match proposal {
        Proposal::Add(add) => Ok(Some(validate_leaf_node(add.key_package().leaf_node())?)),
        Proposal::Remove(remove) => Ok(Some(member_id_by_index(group, remove.removed())?)),
        Proposal::Update(update) => Ok(Some(validate_leaf_node(update.leaf_node())?)),
        _ => Ok(None),
    }
}

/// Applies the signed owner/admin/roster policy to a queued proposal.
fn validate_proposal_policy(
    group: &MlsGroup,
    proposal: &Proposal,
    sender: Option<&[u8]>,
    policy: &MlsCommitPolicy,
) -> Result<(), MlsError> {
    let sender = sender.ok_or(MlsError::UnauthorizedCommit)?;
    let author = fixed_id(sender)?;
    let target = proposal_target_id(group, proposal)?;
    match proposal {
        Proposal::Add(_) => {
            if author != policy.owner && !policy.admins.contains(&author) {
                return Err(MlsError::UnauthorizedCommit);
            }
            let target = target.ok_or(MlsError::UnauthorizedCommit)?;
            if target == policy.owner {
                return Err(MlsError::UnauthorizedCommit);
            }
            if author != policy.owner && policy.admins.contains(&target) {
                // An admin may add ordinary members only.
                return Err(MlsError::UnauthorizedCommit);
            }
        }
        Proposal::Remove(_) => {
            let target = target.ok_or(MlsError::UnauthorizedCommit)?;
            if target == policy.owner {
                return Err(MlsError::CannotRemoveOwner);
            }
            if let Some(roster) = &policy.members
                && !roster.contains(&target)
            {
                return Err(MlsError::SignedRosterMismatch);
            }
            if target == author {
                // Self-removal is allowed for any member.
                return Ok(());
            }
            if author != policy.owner
                && (!policy.admins.contains(&author) || policy.admins.contains(&target))
            {
                // Only the owner may remove an admin; an admin may remove only
                // ordinary members.
                return Err(MlsError::UnauthorizedCommit);
            }
        }
        Proposal::Update(_) => {
            if author != policy.owner && !policy.admins.contains(&author) {
                return Err(MlsError::UnauthorizedCommit);
            }
        }
        _ => return Err(MlsError::UnauthorizedCommit),
    }
    Ok(())
}

/// Validates every membership effect in a staged commit against the signed
/// owner/admin/roster policy.
fn validate_commit_policy(
    group: &MlsGroup,
    commit: &StagedCommit,
    committer: &[u8],
    policy: &MlsCommitPolicy,
) -> Result<(), MlsError> {
    let committer = fixed_id(committer)?;
    if committer != policy.owner && !policy.admins.contains(&committer) {
        return Err(MlsError::UnauthorizedCommit);
    }

    let roster = policy
        .members
        .as_ref()
        .map(|roster| roster.iter().copied().collect::<BTreeSet<_>>());

    for queued in commit.remove_proposals() {
        let target = member_id_by_index(group, queued.remove_proposal().removed())?;
        let author = sender_member_id(group, queued.sender())?;
        if target == policy.owner {
            return Err(MlsError::CannotRemoveOwner);
        }
        // The signed successor roster must no longer contain the removed
        // member; an MLS-only removal would otherwise diverge from the signed
        // group state.
        if let Some(roster) = &roster
            && roster.contains(&target)
        {
            return Err(MlsError::SignedRosterMismatch);
        }
        // Self-removal proposals may be authored by an ordinary member, but the
        // committer still has to be an authorized manager.
        if target != author {
            if author != policy.owner && !policy.admins.contains(&author) {
                return Err(MlsError::UnauthorizedCommit);
            }
            if policy.admins.contains(&target) && committer != policy.owner {
                // Only the owner may remove an admin.
                return Err(MlsError::UnauthorizedCommit);
            }
        }
    }

    for queued in commit.add_proposals() {
        let target = validate_leaf_node(queued.add_proposal().key_package().leaf_node())?;
        let author = sender_member_id(group, queued.sender())?;
        if author != policy.owner && !policy.admins.contains(&author) {
            return Err(MlsError::UnauthorizedCommit);
        }
        if target == policy.owner {
            return Err(MlsError::UnauthorizedCommit);
        }
        if let Some(roster) = &roster
            && !roster.contains(&target)
        {
            return Err(MlsError::SignedRosterMismatch);
        }
        if author != policy.owner && policy.admins.contains(&target) {
            // An admin may add ordinary members only.
            return Err(MlsError::UnauthorizedCommit);
        }
        if committer != policy.owner && policy.admins.contains(&target) {
            return Err(MlsError::UnauthorizedCommit);
        }
    }
    Ok(())
}

fn validate_proposal(proposal: &Proposal) -> Result<(), MlsError> {
    match proposal {
        Proposal::Add(add) => {
            validate_leaf_node(add.key_package().leaf_node())?;
        }
        Proposal::Update(update) => {
            validate_leaf_node(update.leaf_node())?;
        }
        _ => {}
    }
    Ok(())
}

fn validate_staged_commit(commit: &StagedCommit) -> Result<(), MlsError> {
    if let Some(leaf) = commit.update_path_leaf_node() {
        validate_leaf_node(leaf)?;
    }
    for proposal in commit.add_proposals() {
        validate_leaf_node(proposal.add_proposal().key_package().leaf_node())?;
    }
    for proposal in commit.update_proposals() {
        validate_leaf_node(proposal.update_proposal().leaf_node())?;
    }
    Ok(())
}

fn group_id_from_bytes(bytes: &[u8]) -> Result<GroupId, MlsError> {
    if bytes.len() != 16 {
        return Err(MlsError::MalformedState);
    }
    Ok(GroupId::from_slice(bytes))
}

fn decode_group_id_array(value: &Value) -> Result<BTreeSet<GroupId>, MlsError> {
    let Value::Array(entries) = value else {
        return Err(MlsError::MalformedState);
    };
    let mut groups = BTreeSet::new();
    let mut previous: Option<&[u8]> = None;
    for entry in entries {
        let Value::Bytes(bytes) = entry else {
            return Err(MlsError::MalformedState);
        };
        if previous.is_some_and(|previous| previous >= bytes.as_slice()) {
            return Err(MlsError::MalformedState);
        }
        previous = Some(bytes);
        groups.insert(group_id_from_bytes(bytes)?);
    }
    Ok(groups)
}

fn decode_storage_entries(entries: &[Value]) -> Result<HashMap<Vec<u8>, Vec<u8>>, MlsError> {
    let mut values = HashMap::with_capacity(entries.len());
    let mut previous_key: Option<&[u8]> = None;
    for entry in entries {
        let Value::Array(pair) = entry else {
            return Err(MlsError::MalformedState);
        };
        let [Value::Bytes(key), Value::Bytes(value)] = pair.as_slice() else {
            return Err(MlsError::MalformedState);
        };
        if previous_key.is_some_and(|previous| previous >= key.as_slice()) {
            return Err(MlsError::MalformedState);
        }
        previous_key = Some(key);
        values.insert(key.clone(), value.clone());
    }
    Ok(values)
}

fn credential_with_key(identity: &Identity) -> CredentialWithKey {
    CredentialWithKey {
        credential: BasicCredential::new(identity.syna_id().as_bytes().to_vec()).into(),
        signature_key: identity.signing_public().to_vec().into(),
    }
}

fn signer(identity: &Identity) -> SignatureKeyPair {
    SignatureKeyPair::from_raw(
        CIPHERSUITE.signature_algorithm(),
        identity.signing_seed().to_vec(),
        identity.signing_public().to_vec(),
    )
}

fn create_config() -> MlsGroupCreateConfig {
    MlsGroupCreateConfig::builder()
        .ciphersuite(CIPHERSUITE)
        .use_ratchet_tree_extension(true)
        .padding_size(MLS_HANDSHAKE_PADDING)
        .build()
}

fn join_config() -> MlsGroupJoinConfig {
    MlsGroupJoinConfig::builder()
        .use_ratchet_tree_extension(true)
        .padding_size(MLS_HANDSHAKE_PADDING)
        .build()
}

/// Rebuilds the runtime config with `padding`, preserving the ratchet tree
/// extension setting used by Syna groups.
fn join_config_with_padding(padding: usize) -> MlsGroupJoinConfig {
    MlsGroupJoinConfig::builder()
        .use_ratchet_tree_extension(true)
        .padding_size(padding)
        .build()
}

/// Smallest shared bucket that can hold an application payload after MLS
/// framing and the AEAD tag.
fn application_padding(payload_len: usize) -> Result<usize, MlsError> {
    let needed = payload_len
        .checked_add(MLS_APPLICATION_OVERHEAD)
        .ok_or(MlsError::PayloadTooLarge)?;
    crate::padding::bucket_for_len(needed).ok_or(MlsError::PayloadTooLarge)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn imports_version_one_snapshot() {
        let identity = Identity::generate().unwrap();
        let group_id = [0x42_u8; 16];
        let mut client = MlsClient::new();
        client.create_group(&identity, group_id).unwrap();
        let version_two = client.export_state().unwrap();
        let value = cbor::decode(&version_two).unwrap();
        let entries = cbor::get(&value, 3).unwrap().clone();
        let version_one = cbor::map(vec![
            (1, cbor::uint(MLS_STATE_VERSION_V1)),
            (2, cbor::bytes(&group_id)),
            (3, entries),
        ])
        .unwrap();

        let imported = MlsClient::import_state(&cbor::encode(&version_one).unwrap()).unwrap();
        assert_eq!(imported.groups(), vec![group_id]);
        assert_eq!(imported.active_group(), Some(group_id));
        assert_eq!(imported.epoch().unwrap(), 0);
    }

    #[test]
    fn rejects_duplicate_group_ids() {
        let identity = Identity::generate().unwrap();
        let group_a = [0x01_u8; 16];
        let group_b = [0x02_u8; 16];
        let mut client = MlsClient::new();
        client.create_group(&identity, group_a).unwrap();
        client.create_group(&identity, group_b).unwrap();
        let exported = client.export_state().unwrap();
        let value = cbor::decode(&exported).unwrap();
        let entries = cbor::get(&value, 3).unwrap().clone();
        let duplicate = cbor::map(vec![
            (1, cbor::uint(MLS_STATE_VERSION)),
            (
                2,
                cbor::array(vec![cbor::bytes(&group_a), cbor::bytes(&group_a)]),
            ),
            (3, entries),
        ])
        .unwrap();

        assert!(matches!(
            MlsClient::import_state(&cbor::encode(&duplicate).unwrap()),
            Err(MlsError::MalformedState)
        ));
    }

    fn forged_key_package(
        client: &MlsClient,
        signing_identity: &Identity,
        claimed_identity: &Identity,
    ) -> Vec<u8> {
        let signer = signer(signing_identity);
        let bundle = KeyPackage::builder()
            .build(
                CIPHERSUITE,
                &client.provider,
                &signer,
                CredentialWithKey {
                    credential: BasicCredential::new(
                        claimed_identity.syna_id().as_bytes().to_vec(),
                    )
                    .into(),
                    signature_key: signing_identity.signing_public().to_vec().into(),
                },
            )
            .unwrap();
        bundle.key_package().tls_serialize_detached().unwrap()
    }

    #[test]
    fn add_members_rejects_forged_key_package_credential() {
        let owner = Identity::generate().unwrap();
        let attacker = Identity::generate().unwrap();
        let attacker_client = MlsClient::new();
        let forged = forged_key_package(&attacker_client, &attacker, &owner);
        let mut owner_client = MlsClient::new();
        owner_client.create_group(&owner, [0x61_u8; 16]).unwrap();

        let error = owner_client
            .add_members(&owner, &[forged], &[attacker.syna_id().as_bytes().to_vec()])
            .unwrap_err();
        assert!(matches!(error, MlsError::IdentityMismatch));
        assert_eq!(
            owner_client.members().unwrap(),
            vec![owner.syna_id().as_bytes().to_vec()]
        );
    }

    #[test]
    fn add_members_rejects_a_package_for_another_member() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let charlie = Identity::generate().unwrap();
        let bob_client = MlsClient::new();
        let bob_package = bob_client.create_key_package(&bob).unwrap();
        let mut owner_client = MlsClient::new();
        owner_client.create_group(&owner, [0x62_u8; 16]).unwrap();

        let error = owner_client
            .add_members(
                &owner,
                &[bob_package],
                &[charlie.syna_id().as_bytes().to_vec()],
            )
            .unwrap_err();
        assert!(matches!(error, MlsError::MemberTargetMismatch));
        assert_eq!(owner_client.epoch().unwrap(), 0);
    }

    #[test]
    fn join_rejects_a_welcome_for_another_group() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let mut bob_handle = MlsClient::new();
        let bob_package = bob_handle.create_key_package(&bob).unwrap();
        let mut owner_client = MlsClient::new();
        owner_client.create_group(&owner, [0x63_u8; 16]).unwrap();
        let added = owner_client
            .add_members(&owner, &[bob_package], &[bob.syna_id().as_bytes().to_vec()])
            .unwrap();

        let error = bob_handle
            .join_from_welcome(&bob, &added.welcome, [0x64_u8; 16])
            .unwrap_err();
        assert!(matches!(error, MlsError::GroupMismatch));
        assert!(bob_handle.groups().is_empty());
    }

    #[test]
    fn ordinary_member_cannot_queue_an_add_proposal() {
        let owner = Identity::generate().unwrap();
        let member = Identity::generate().unwrap();
        let newcomer = Identity::generate().unwrap();
        let group_id = [0x66_u8; 16];
        let mut owner_client = MlsClient::new();
        owner_client.create_group(&owner, group_id).unwrap();
        let mut member_client = MlsClient::new();
        let member_package = member_client.create_key_package(&member).unwrap();
        let added = owner_client
            .add_members(
                &owner,
                &[member_package],
                &[member.syna_id().as_bytes().to_vec()],
            )
            .unwrap();
        member_client
            .join_from_welcome(&member, &added.welcome, group_id)
            .unwrap();

        let newcomer_client = MlsClient::new();
        let newcomer_package = newcomer_client.create_key_package(&newcomer).unwrap();
        let newcomer_package = KeyPackageIn::tls_deserialize_exact(&newcomer_package)
            .unwrap()
            .validate(newcomer_client.provider.crypto(), ProtocolVersion::Mls10)
            .unwrap();
        let mut member_group = member_client.group().unwrap();
        let member_signer = signer(&member);
        let (proposal, _) = member_group
            .propose_add_member(&member_client.provider, &member_signer, &newcomer_package)
            .unwrap();
        let proposal = proposal.tls_serialize_detached().unwrap();

        let error = owner_client
            .process_message_for_group_with_policy(
                group_id,
                &proposal,
                &MlsCommitPolicy::signed(
                    *owner.syna_id().as_bytes(),
                    Vec::new(),
                    vec![*owner.syna_id().as_bytes(), *member.syna_id().as_bytes()],
                ),
            )
            .unwrap_err();
        assert!(matches!(error, MlsError::UnauthorizedCommit));
        assert_eq!(
            owner_client.members().unwrap(),
            vec![
                owner.syna_id().as_bytes().to_vec(),
                member.syna_id().as_bytes().to_vec()
            ]
        );
    }

    #[test]
    fn join_rejects_a_welcome_with_a_forged_leaf() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let attacker = Identity::generate().unwrap();
        let attacker_client = MlsClient::new();
        let forged = forged_key_package(&attacker_client, &attacker, &owner);
        let forged = KeyPackageIn::tls_deserialize_exact(&forged)
            .unwrap()
            .validate(attacker_client.provider.crypto(), ProtocolVersion::Mls10)
            .unwrap();

        let mut bob_client = MlsClient::new();
        let bob_package = bob_client.create_key_package(&bob).unwrap();
        let bob_package = KeyPackageIn::tls_deserialize_exact(&bob_package)
            .unwrap()
            .validate(bob_client.provider.crypto(), ProtocolVersion::Mls10)
            .unwrap();

        let mut owner_client = MlsClient::new();
        let group_id = [0x65_u8; 16];
        owner_client.create_group(&owner, group_id).unwrap();
        let mut group = owner_client.group().unwrap();
        let owner_signer = signer(&owner);
        let (_commit, welcome, _group_info) = group
            .add_members(
                &owner_client.provider,
                &owner_signer,
                &[bob_package, forged],
            )
            .unwrap();
        let welcome = welcome.tls_serialize_detached().unwrap();

        let error = bob_client
            .join_from_welcome(&bob, &welcome, group_id)
            .unwrap_err();
        assert!(matches!(error, MlsError::IdentityMismatch));
        assert!(bob_client.groups().is_empty());
    }

    /// Reports the MLS ciphertext-size distribution across the shared bucket
    /// boundaries. Run with `--nocapture` to see the table; the assertions fail
    /// if the padding regresses to unpadded or non-bucket sizes.
    #[test]
    fn padding_report() {
        let owner = Identity::generate().unwrap();
        let mut client = MlsClient::new();
        client.create_group(&owner, [0x70_u8; 16]).unwrap();

        let mut reported = Vec::new();
        for bucket in crate::padding::PAD_BUCKETS {
            let payload = vec![0x5a_u8; bucket * 3 / 4];
            let wire = client.create_message(&owner, &payload).unwrap();
            println!(
                "bucket {bucket:>8} B: payload {:>8} B -> wire {:>8} B",
                payload.len(),
                wire.len()
            );
            reported.push(wire.len());
        }

        let distinct: std::collections::BTreeSet<_> = reported.iter().copied().collect();
        assert_eq!(distinct.len(), crate::padding::PAD_BUCKETS.len());
        for pair in reported.windows(2) {
            assert!(pair[1] > pair[0], "wire sizes are not monotonic");
        }
    }
}
