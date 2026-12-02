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

use crate::cbor::{self, CborError};
use crate::identity::Identity;
use ciborium::value::Value;
use openmls::prelude::tls_codec::{Deserialize as TlsDeserialize, Serialize as TlsSerialize};
use openmls::prelude::{
    BasicCredential, Ciphersuite, CredentialWithKey, GroupId, KeyPackage, KeyPackageIn, MlsGroup,
    MlsGroupCreateConfig, MlsGroupJoinConfig, MlsMessageBodyIn, MlsMessageIn, OpenMlsProvider,
    ProcessedMessageContent, ProtocolVersion, Sender, StagedWelcome,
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
    /// A requested member credential is not present in the active group.
    #[error("MLS member not found in the active group")]
    MemberNotFound,
    /// A member removal request did not name any members.
    #[error("MLS member removal list is empty")]
    EmptyMemberList,
    /// A member removal request names the same credential more than once.
    #[error("MLS member removal list contains duplicate credentials")]
    DuplicateMember,
    /// A commit was authored by a member other than the signed group owner or
    /// an authorized group admin.
    #[error("MLS commit was not authored by the group owner or an admin")]
    UnauthorizedCommit,
    /// A removal commit cannot remove the member that authors it.
    ///
    /// Use [`MlsClient::propose_self_remove`] and have another member commit
    /// the resulting proposal instead.
    #[error("cannot remove the local MLS member in a commit")]
    CannotRemoveSelf,
}

impl MlsError {
    fn openmls(error: impl fmt::Display) -> Self {
        Self::OpenMls(error.to_string())
    }
}

/// The commit and Welcome produced by adding members.
pub struct MlsAddResult {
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
        if MlsGroup::load(self.provider.storage(), &group_id)?.is_none() {
            self.groups.remove(&group_id);
            if self.active_group.as_ref() == Some(&group_id) {
                self.active_group = None;
            }
            return Err(MlsError::MissingGroup);
        }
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
    /// The returned commit must be delivered to every existing member. The
    /// Welcome must be delivered to the newly added members.
    pub fn add_members(
        &mut self,
        identity: &Identity,
        key_packages: &[Vec<u8>],
    ) -> Result<MlsAddResult, MlsError> {
        let key_packages = key_packages
            .iter()
            .map(|bytes| -> Result<KeyPackage, MlsError> {
                let key_package = KeyPackageIn::tls_deserialize_exact(bytes)?;
                key_package
                    .validate(self.provider.crypto(), ProtocolVersion::Mls10)
                    .map_err(MlsError::openmls)
            })
            .collect::<Result<Vec<_>, _>>()?;
        let signer = signer(identity);
        let mut group = self.group()?;
        let (commit, welcome, _group_info) = group
            .add_members(&self.provider, &signer, &key_packages)
            .map_err(MlsError::openmls)?;
        group
            .merge_pending_commit(&self.provider)
            .map_err(MlsError::openmls)?;
        Ok(MlsAddResult {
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

    /// Joins a group from a TLS-serialized Welcome.
    ///
    /// The joined group is added to the client and becomes the active group.
    /// The Welcome carries the ratchet tree extension, so no separate tree
    /// fetch is required.
    pub fn join_from_welcome(
        &mut self,
        identity: &Identity,
        welcome: &[u8],
    ) -> Result<(), MlsError> {
        let message = MlsMessageIn::tls_deserialize_exact(welcome)?;
        let MlsMessageBodyIn::Welcome(welcome) = message.extract() else {
            return Err(MlsError::UnexpectedMessage);
        };
        let staged = StagedWelcome::new_from_welcome(&self.provider, &join_config(), welcome, None)
            .map_err(MlsError::openmls)?;
        let group_id = group_id_from_bytes(staged.group_context().group_id().as_slice())?;
        let own_leaf = staged.own_leaf_node().ok_or(MlsError::MalformedState)?;
        if own_leaf.credential().serialized_content() != identity.syna_id().as_bytes()
            || own_leaf.signature_key().as_slice() != identity.signing_public().as_slice()
        {
            return Err(MlsError::IdentityMismatch);
        }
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
    /// Application messages are always MLS private messages.
    pub fn create_message(
        &mut self,
        identity: &Identity,
        payload: &[u8],
    ) -> Result<Vec<u8>, MlsError> {
        let signer = signer(identity);
        let mut group = self.group()?;
        let message = group
            .create_message(&self.provider, &signer, payload)
            .map_err(MlsError::openmls)?;
        Ok(message.tls_serialize_detached()?)
    }

    /// Selects a group and processes an inbound MLS message for it.
    ///
    /// Application messages return plaintext without advancing the epoch.
    /// Proposals are queued in provider storage. Commits are merged and report
    /// `epoch_advanced = true`.
    pub fn process_message_for_group(
        &mut self,
        group_id: [u8; 16],
        message: &[u8],
    ) -> Result<MlsProcessed, MlsError> {
        self.select_group(group_id)?;
        self.process_message(message)
    }

    /// Processes an inbound MLS message for a group and enforces the
    /// owner-or-admin commit policy for a single authorized member.
    ///
    /// Application messages, proposals, and welcomes keep their normal
    /// behavior. A Commit is merged only when the MLS-authenticated committer
    /// credential equals `commit_owner` (normally the owner Syna ID from the
    /// signed group state). Otherwise the call returns
    /// [`MlsError::UnauthorizedCommit`] without merging the commit. This is the
    /// client-side defense against a member mislabeling a Commit as an
    /// application message to the relay, which cannot inspect encrypted MLS
    /// content types. Use
    /// [`Self::process_message_for_group_authorized_members`] when delegated
    /// admins may also commit.
    pub fn process_message_for_group_authorized(
        &mut self,
        group_id: [u8; 16],
        message: &[u8],
        commit_owner: &[u8],
    ) -> Result<MlsProcessed, MlsError> {
        self.select_group(group_id)?;
        let authorized = [commit_owner.to_vec()];
        self.process_message_with_committers(message, Some(&authorized))
    }

    /// Processes an inbound MLS message for a group and authorizes commits
    /// from any of the supplied member identities.
    ///
    /// This extends the owner-only policy to delegated group admins. The
    /// caller builds the list from the verified signed membership (owner plus
    /// admins); the relay's `kind` label is not trusted. Application messages,
    /// proposals, and welcomes keep their normal behavior.
    pub fn process_message_for_group_authorized_members(
        &mut self,
        group_id: [u8; 16],
        message: &[u8],
        commit_members: &[Vec<u8>],
    ) -> Result<MlsProcessed, MlsError> {
        self.select_group(group_id)?;
        self.process_message_with_committers(message, Some(commit_members))
    }

    /// Processes an inbound MLS message for the active group.
    ///
    /// Application messages return plaintext without advancing the epoch and
    /// carry the MLS-authenticated sender identity. Proposals are queued in
    /// provider storage. Commits are merged and report `epoch_advanced = true`.
    pub fn process_message(&mut self, message: &[u8]) -> Result<MlsProcessed, MlsError> {
        self.process_message_with_committers(message, None)
    }

    fn process_message_with_committers(
        &mut self,
        message: &[u8],
        commit_members: Option<&[Vec<u8>]>,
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
            ProcessedMessageContent::ApplicationMessage(application) => Ok(MlsProcessed {
                application: Some(application.into_bytes()),
                epoch_advanced: false,
                sender,
            }),
            ProcessedMessageContent::ProposalMessage(proposal) => {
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
                if let Some(authorized) = commit_members
                    && !authorized
                        .iter()
                        .any(|member| sender.as_deref() == Some(member.as_slice()))
                {
                    return Err(MlsError::UnauthorizedCommit);
                }
                group
                    .merge_staged_commit(&self.provider, *commit)
                    .map_err(MlsError::openmls)?;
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
        .padding_size(0)
        .build()
}

fn join_config() -> MlsGroupJoinConfig {
    MlsGroupJoinConfig::builder()
        .use_ratchet_tree_extension(true)
        .padding_size(0)
        .build()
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
}
