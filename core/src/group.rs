//! Signed group membership state and membership events.
//!
//! v1 groups use pairwise 1:1 sessions for message delivery. This module only
//! defines the owner-signed membership mirror that clients and the server use
//! for synchronization and routing. It does not define a group key or a group
//! message format.
//!
//! The authority model is owner-led with delegated admins. The owner may add
//! and remove members, add or remove admins, rename the group, change its
//! avatar, change member roles, and transfer ownership. An admin may add a
//! member, remove a member, rename the group, and change its avatar; an admin
//! may not add or remove another admin, remove the owner, change roles, or
//! transfer ownership. An admin-signed successor state keeps the owner
//! unchanged and is signed with [`SignedGroupState::sign_admin`]; verifiers use
//! [`GroupUpdate::verify_admin`], which binds the event and state to the admin
//! key and requires the event to produce exactly the successor state.
//!
//! Member-initiated leave remains self-signed for every role. The leaving
//! member signs a `leave` event whose actor and target are itself, and also
//! signs the successor state. Verifiers bind that state signature to the event
//! actor and must check the transition with [`GroupUpdate::verify_leave`] (or
//! equivalent event application). The sole owner may leave only as the last
//! member; that produces the terminal zero-member state. Because that successor
//! is member-signed, the owner must call [`repair_owned_group_state_verified`]
//! with a trusted predecessor, the leave/transfer event, and both signer keys
//! before performing further owner-only actions. The old state-only repair
//! entry point is fail-closed.
//!
//! Ownership transfer is the other owner transition. Only the current owner
//! signs a `transfer_owner` event, but the successor state names the target as
//! owner, so the outgoing owner signs that successor with
//! [`SignedGroupState::sign_transfer`]. Verifiers use
//! [`GroupUpdate::verify_transfer`], which binds both signatures to the previous
//! owner, checks that the old owner is demoted to admin and the target promoted
//! to owner, and requires applying the event to the previous state to produce
//! exactly the successor state. Normal [`SignedGroupState::verify`] still
//! requires the state's owner key and is not weakened.
//!
//! Wire objects are canonical CBOR maps with integer keys. Names are signed but
//! remain server-visible metadata.

use crate::cbor::{self, CborError};
use crate::crypto::{
    self, CryptoError, ED25519_PUBLIC_LEN, ED25519_SIGNATURE_LEN, domain_separator, hash_labeled,
};
use crate::identity::{AvatarRef, Identity, IdentityDoc, IdentityError};
use crate::{ParseIdError, SynaId};
use ciborium::value::Value;
use std::fmt;
use std::str::FromStr;
use thiserror::Error;

/// Length in bytes of a [`GroupId`].
pub const GROUP_ID_BYTES: usize = 16;
/// Maximum number of members in a group, including the owner.
pub const MAX_GROUP_MEMBERS: usize = 256;
/// Maximum group-name length in Unicode scalar values.
pub const MAX_GROUP_NAME_SCALARS: usize = 64;
/// Maximum group-name length in UTF-8 bytes.
pub const MAX_GROUP_NAME_BYTES: usize = 256;
/// Current group membership-state version.
pub const GROUP_STATE_VERSION: u64 = 1;
/// Current group event version.
pub const GROUP_EVENT_VERSION: u64 = 1;

// Exact v0.1 signed group-event key set; avatar keys 13/14 are optional.
const GROUP_EVENT_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14];

const SIGNATURE_LEN: usize = ED25519_SIGNATURE_LEN;
const ZERO_HASH: [u8; 32] = [0_u8; 32];
const MEMBERSHIP_LABEL: &str = "group-membership";
const STATE_SIGNATURE_LABEL: &str = "group-state";
const EVENT_SIGNATURE_LABEL: &str = "group-event";
const EVENT_HASH_LABEL: &str = "group-event-hash";

/// A 128-bit group identifier.
///
/// Group IDs are generated randomly by the creator and bound into the signed
/// create state.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct GroupId([u8; GROUP_ID_BYTES]);

impl GroupId {
    /// Creates a group ID from its raw 16 bytes.
    #[must_use]
    pub const fn from_bytes(bytes: [u8; GROUP_ID_BYTES]) -> Self {
        Self(bytes)
    }

    /// Generates a fresh random group ID.
    pub fn generate() -> Result<Self, GroupError> {
        Ok(Self(crypto::random_bytes::<GROUP_ID_BYTES>()?))
    }

    /// Returns the raw 16 bytes.
    #[must_use]
    pub const fn as_bytes(&self) -> &[u8; GROUP_ID_BYTES] {
        &self.0
    }

    /// Returns the ID as 32 lowercase hexadecimal characters.
    #[must_use]
    pub fn to_hex(&self) -> String {
        crate::hex::encode(&self.0)
    }

    /// Parses a 32-character hexadecimal group ID.
    pub fn from_hex(input: &str) -> Result<Self, ParseIdError> {
        crate::hex::decode(input).map(Self)
    }
}

impl From<[u8; GROUP_ID_BYTES]> for GroupId {
    fn from(bytes: [u8; GROUP_ID_BYTES]) -> Self {
        Self::from_bytes(bytes)
    }
}

impl From<GroupId> for [u8; GROUP_ID_BYTES] {
    fn from(id: GroupId) -> Self {
        *id.as_bytes()
    }
}

impl From<&GroupId> for [u8; GROUP_ID_BYTES] {
    fn from(id: &GroupId) -> Self {
        *id.as_bytes()
    }
}

impl fmt::Display for GroupId {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(&self.to_hex())
    }
}

impl fmt::Debug for GroupId {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(formatter, "GroupId({})", self.to_hex())
    }
}

impl FromStr for GroupId {
    type Err = ParseIdError;

    fn from_str(input: &str) -> Result<Self, Self::Err> {
        Self::from_hex(input)
    }
}

/// A member's role in a group.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
#[repr(u8)]
pub enum GroupRole {
    /// Group owner. Exactly one member has this role.
    Owner = 1,
    /// Group administrator. May manage members, the name, and the avatar.
    Admin = 2,
    /// Ordinary member.
    Member = 3,
}

impl GroupRole {
    /// Returns the wire value.
    #[must_use]
    pub const fn as_u64(self) -> u64 {
        self as u64
    }

    /// Parses a wire value.
    pub fn from_u64(value: u64) -> Result<Self, GroupError> {
        match value {
            1 => Ok(Self::Owner),
            2 => Ok(Self::Admin),
            3 => Ok(Self::Member),
            _ => Err(GroupError::InvalidRole),
        }
    }

    /// Returns the stable lowercase role name.
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Owner => "owner",
            Self::Admin => "admin",
            Self::Member => "member",
        }
    }

    /// Returns whether this role is the group owner.
    #[must_use]
    pub const fn is_owner(self) -> bool {
        matches!(self, Self::Owner)
    }

    /// Returns whether this role may perform delegated group management.
    #[must_use]
    pub const fn can_manage(self) -> bool {
        matches!(self, Self::Owner | Self::Admin)
    }
}

/// One member of a group.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct GroupMember {
    /// Member Syna ID.
    pub syna_id: SynaId,
    /// Member role.
    pub role: GroupRole,
    /// Join time in Unix milliseconds.
    pub joined_at: u64,
}

impl GroupMember {
    /// Creates a member.
    #[must_use]
    pub const fn new(syna_id: SynaId, role: GroupRole, joined_at: u64) -> Self {
        Self {
            syna_id,
            role,
            joined_at,
        }
    }

    fn to_value(self) -> Result<Value, CborError> {
        cbor::map(vec![
            (1, cbor::bytes(self.syna_id.as_bytes())),
            (2, cbor::uint(self.role.as_u64())),
            (3, cbor::uint(self.joined_at)),
        ])
    }

    fn from_value(value: &Value) -> Result<Self, GroupError> {
        let syna_id = SynaId::from_bytes(fixed_16(
            cbor::require_bytes(value, 1).map_err(|_| GroupError::InvalidMembership)?,
        )?);
        let role = GroupRole::from_u64(
            cbor::require_uint(value, 2).map_err(|_| GroupError::InvalidMembership)?,
        )?;
        let joined_at = cbor::require_uint(value, 3).map_err(|_| GroupError::InvalidMembership)?;
        Ok(Self {
            syna_id,
            role,
            joined_at,
        })
    }
}

/// A complete group membership state.
///
/// Members are always sorted strictly by Syna ID. Construct values with
/// [`GroupMembership::new`] or decode canonical bytes; validation rejects
/// unsorted or duplicate lists.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupMembership {
    /// State version; 1 in v1.
    pub version: u64,
    /// Group identifier.
    pub group_id: GroupId,
    /// Group display name (server-visible metadata).
    pub name: String,
    /// Current membership epoch.
    pub epoch: u64,
    /// Members, sorted by Syna ID.
    pub members: Vec<GroupMember>,
    /// Creation time in Unix milliseconds.
    pub created_at: u64,
    /// Last update time in Unix milliseconds.
    pub updated_at: u64,
    /// Monotonic state revision.
    pub revision: u64,
    /// Optional server-issued group avatar reference.
    pub avatar: Option<AvatarRef>,
}

impl GroupMembership {
    /// Builds a membership state and sorts its members by Syna ID.
    ///
    /// New states must contain the owner. The terminal zero-member state is
    /// produced only by a sole owner's leave or decoded from canonical bytes.
    pub fn new(
        group_id: GroupId,
        name: impl Into<String>,
        epoch: u64,
        mut members: Vec<GroupMember>,
        created_at: u64,
        updated_at: u64,
        revision: u64,
    ) -> Result<Self, GroupError> {
        if members.is_empty() {
            return Err(GroupError::NoMembers);
        }
        members.sort_by_key(|member| member.syna_id);
        let membership = Self {
            version: GROUP_STATE_VERSION,
            group_id,
            name: name.into(),
            epoch,
            members,
            created_at,
            updated_at,
            revision,
            avatar: None,
        };
        membership.validate()?;
        Ok(membership)
    }

    /// Returns the unique owner, if any.
    ///
    /// A terminal zero-member state produced by a sole owner's leave has no
    /// owner.
    #[must_use]
    pub fn owner(&self) -> Option<&GroupMember> {
        self.members
            .iter()
            .find(|member| member.role == GroupRole::Owner)
    }

    /// Returns the role of a member.
    #[must_use]
    pub fn role_of(&self, syna_id: SynaId) -> Option<GroupRole> {
        self.members
            .iter()
            .find(|member| member.syna_id == syna_id)
            .map(|member| member.role)
    }

    /// Returns whether `syna_id` is a member.
    #[must_use]
    pub fn has_member(&self, syna_id: SynaId) -> bool {
        self.role_of(syna_id).is_some()
    }

    /// Computes the membership hash.
    ///
    /// The hash covers the group ID, epoch, revision, and the canonical sorted
    /// member list. It is domain-separated with `Syna/v0.1/group-membership`.
    pub fn membership_hash(&self) -> Result<[u8; 32], GroupError> {
        self.validate()?;
        let value = cbor::map(vec![
            (1, cbor::bytes(self.group_id.as_bytes())),
            (2, cbor::uint(self.epoch)),
            (3, cbor::uint(self.revision)),
            (4, members_value(&self.members)?),
        ])?;
        Ok(hash_labeled(MEMBERSHIP_LABEL, &cbor::encode(&value)?))
    }

    /// Builds the canonical CBOR map (keys 1..10) for this state.
    ///
    /// Avatar keys are omitted when absent so pre-avatar states keep identical
    /// canonical bytes and signatures.
    pub fn to_value(&self) -> Result<Value, GroupError> {
        let mut entries = vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(self.group_id.as_bytes())),
            (3, cbor::text(&self.name)),
            (4, cbor::uint(self.epoch)),
            (5, members_value(&self.members)?),
            (6, cbor::uint(self.created_at)),
            (7, cbor::uint(self.updated_at)),
            (8, cbor::uint(self.revision)),
        ];
        if let Some(avatar) = self.avatar {
            entries.push((9, cbor::bytes(&avatar.id)));
            entries.push((10, cbor::bytes(&avatar.hash)));
        }
        Ok(cbor::map(entries)?)
    }

    /// Encodes the canonical unsigned membership state.
    pub fn to_bytes(&self) -> Result<Vec<u8>, GroupError> {
        self.validate()?;
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Decodes and validates a canonical membership state.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, GroupError> {
        Self::from_value(&cbor::decode(bytes)?)
    }

    /// Decodes and validates a membership state from a CBOR value.
    pub fn from_value(value: &Value) -> Result<Self, GroupError> {
        let version = cbor::require_uint(value, 1).map_err(|_| GroupError::InvalidMembership)?;
        let group_id = GroupId::from_bytes(fixed_16(
            cbor::require_bytes(value, 2).map_err(|_| GroupError::InvalidMembership)?,
        )?);
        let name = cbor::require_text(value, 3)
            .map_err(|_| GroupError::InvalidMembership)?
            .to_owned();
        let epoch = cbor::require_uint(value, 4).map_err(|_| GroupError::InvalidMembership)?;
        let members = cbor::require_array(value, 5)
            .map_err(|_| GroupError::InvalidMembership)?
            .iter()
            .map(GroupMember::from_value)
            .collect::<Result<Vec<_>, _>>()?;
        let created_at = cbor::require_uint(value, 6).map_err(|_| GroupError::InvalidMembership)?;
        let updated_at = cbor::require_uint(value, 7).map_err(|_| GroupError::InvalidMembership)?;
        let revision = cbor::require_uint(value, 8).map_err(|_| GroupError::InvalidMembership)?;
        let avatar_id =
            cbor::optional_bytes(value, 9).map_err(|_| GroupError::InvalidMembership)?;
        let avatar_hash =
            cbor::optional_bytes(value, 10).map_err(|_| GroupError::InvalidMembership)?;
        let avatar = match (avatar_id, avatar_hash) {
            (None, None) => None,
            (Some(id), Some(hash)) => Some(AvatarRef {
                id: id.try_into().map_err(|_| GroupError::InvalidAvatar)?,
                hash: hash.try_into().map_err(|_| GroupError::InvalidAvatar)?,
            }),
            _ => return Err(GroupError::InvalidAvatar),
        };
        let membership = Self {
            version,
            group_id,
            name,
            epoch,
            members,
            created_at,
            updated_at,
            revision,
            avatar,
        };
        membership.validate()?;
        Ok(membership)
    }

    /// Validates versions, names, limits, ordering, and owner uniqueness.
    ///
    /// A zero-member state is accepted only as the terminal result of a sole
    /// owner's self-leave. It has no owner; all non-empty states still require
    /// exactly one owner.
    pub fn validate(&self) -> Result<(), GroupError> {
        if self.version != GROUP_STATE_VERSION {
            return Err(GroupError::UnsupportedVersion);
        }
        validate_group_name(&self.name)?;
        if self.members.len() > MAX_GROUP_MEMBERS {
            return Err(GroupError::TooManyMembers);
        }
        for pair in self.members.windows(2) {
            if pair[0].syna_id == pair[1].syna_id {
                return Err(GroupError::DuplicateMember);
            }
            if pair[0].syna_id > pair[1].syna_id {
                return Err(GroupError::UnsortedMembers);
            }
        }
        if !self.members.is_empty()
            && self
                .members
                .iter()
                .filter(|m| m.role == GroupRole::Owner)
                .count()
                != 1
        {
            return Err(GroupError::InvalidOwner);
        }
        if self.updated_at < self.created_at {
            return Err(GroupError::InvalidMembership);
        }
        if self.avatar.is_some_and(|avatar| avatar.hash == ZERO_HASH) {
            return Err(GroupError::InvalidAvatar);
        }
        Ok(())
    }

    /// Creates the initial state described by a signed create event.
    ///
    /// The create event names the owner and group name. Additional initial
    /// members, if any, are carried by the separately signed membership state.
    pub fn from_create(event: &GroupEvent) -> Result<Self, GroupError> {
        event.validate()?;
        if event.action != GroupAction::Create {
            return Err(GroupError::InvalidEvent);
        }
        let owner = event.member.ok_or(GroupError::InvalidEvent)?;
        let name = event.name.clone().ok_or(GroupError::InvalidEvent)?;
        Self::new(
            event.group_id,
            name,
            event.epoch,
            vec![GroupMember::new(owner, GroupRole::Owner, event.timestamp)],
            event.timestamp,
            event.timestamp,
            event.revision,
        )
    }

    /// Signs this membership state with the owner identity.
    pub fn sign(&self, identity: &Identity) -> Result<SignedGroupState, GroupError> {
        SignedGroupState::sign(self, identity)
    }

    /// Applies a structurally valid event to this state.
    ///
    /// This performs no signature verification; use
    /// [`GroupMembership::verify_and_apply_event`],
    /// [`GroupMembership::verify_and_apply_leave_event`], or the transfer
    /// verifier on [`GroupUpdate`] when the event came from the network. The
    /// event actor must be the current owner for every action except `leave`,
    /// where the actor must be the leaving member and equal to the event
    /// target.
    pub fn apply_event(&self, event: &GroupEvent) -> Result<Self, GroupError> {
        self.validate()?;
        event.validate()?;
        if event.group_id != self.group_id {
            return Err(GroupError::GroupMismatch);
        }
        if self.owner().is_none() && event.action != GroupAction::Leave {
            return Err(GroupError::InvalidOwner);
        }
        let actor_role = if event.action == GroupAction::Leave {
            None
        } else {
            Some(self.role_of(event.actor).ok_or(GroupError::NotMember)?)
        };
        match event.action {
            GroupAction::Add
            | GroupAction::Remove
            | GroupAction::UpdateName
            | GroupAction::UpdateAvatar => {
                if !actor_role.is_some_and(GroupRole::can_manage) {
                    return Err(GroupError::NotAuthorized);
                }
            }
            GroupAction::RoleChange | GroupAction::TransferOwner => {
                if actor_role != Some(GroupRole::Owner) {
                    return Err(GroupError::NotOwner);
                }
            }
            GroupAction::Create | GroupAction::Leave => {}
        }
        if event.previous_hash != self.membership_hash()? {
            return Err(GroupError::PreviousHash);
        }

        let mut members = self.members.clone();
        let mut name = self.name.clone();
        let mut avatar = self.avatar;
        match event.action {
            GroupAction::Create => return Err(GroupError::InvalidEvent),
            GroupAction::Add => {
                require_next(
                    event,
                    self.epoch.checked_add(1),
                    self.revision.checked_add(1),
                )?;
                let target = event.member.ok_or(GroupError::InvalidEvent)?;
                let role = event.role.ok_or(GroupError::InvalidEvent)?;
                if role == GroupRole::Owner {
                    return Err(GroupError::InvalidAction);
                }
                if actor_role == Some(GroupRole::Admin) && role != GroupRole::Member {
                    return Err(GroupError::NotAuthorized);
                }
                if self.has_member(target) {
                    return Err(GroupError::MemberExists);
                }
                members.push(GroupMember::new(target, role, event.timestamp));
                members.sort_by_key(|member| member.syna_id);
            }
            GroupAction::Remove => {
                require_next(
                    event,
                    self.epoch.checked_add(1),
                    self.revision.checked_add(1),
                )?;
                let owner = self.owner().ok_or(GroupError::InvalidOwner)?;
                let target = event.member.ok_or(GroupError::InvalidEvent)?;
                if target == owner.syna_id {
                    return Err(GroupError::CannotRemoveOwner);
                }
                if target == event.actor {
                    return Err(GroupError::InvalidAction);
                }
                let index = members
                    .iter()
                    .position(|member| member.syna_id == target)
                    .ok_or(GroupError::UnknownMember)?;
                if actor_role == Some(GroupRole::Admin) && members[index].role != GroupRole::Member
                {
                    return Err(GroupError::AdminCannotRemoveAdmin);
                }
                members.remove(index);
            }
            GroupAction::RoleChange => {
                require_next(
                    event,
                    self.epoch.checked_add(1),
                    self.revision.checked_add(1),
                )?;
                let owner = self.owner().ok_or(GroupError::InvalidOwner)?;
                let target = event.member.ok_or(GroupError::InvalidEvent)?;
                let role = event.role.ok_or(GroupError::InvalidEvent)?;
                if role == GroupRole::Owner {
                    return Err(GroupError::InvalidAction);
                }
                if target == owner.syna_id || target == event.actor {
                    return Err(GroupError::InvalidAction);
                }
                let index = members
                    .iter()
                    .position(|member| member.syna_id == target)
                    .ok_or(GroupError::UnknownMember)?;
                if members[index].role == role {
                    return Err(GroupError::RoleUnchanged);
                }
                members[index].role = role;
            }
            GroupAction::Leave => {
                require_next(
                    event,
                    self.epoch.checked_add(1),
                    self.revision.checked_add(1),
                )?;
                let target = event.member.ok_or(GroupError::InvalidEvent)?;
                let index = members
                    .iter()
                    .position(|member| member.syna_id == target)
                    .ok_or(GroupError::UnknownMember)?;
                if members[index].role == GroupRole::Owner && members.len() > 1 {
                    return Err(GroupError::OwnerMustTransfer);
                }
                members.remove(index);
            }
            GroupAction::TransferOwner => {
                require_next(
                    event,
                    self.epoch.checked_add(1),
                    self.revision.checked_add(1),
                )?;
                let owner = self.owner().ok_or(GroupError::InvalidOwner)?;
                let target = event.member.ok_or(GroupError::InvalidEvent)?;
                if target == owner.syna_id {
                    return Err(GroupError::InvalidAction);
                }
                let old_owner = members
                    .iter()
                    .position(|member| member.syna_id == owner.syna_id)
                    .ok_or(GroupError::InvalidOwner)?;
                let successor = members
                    .iter()
                    .position(|member| member.syna_id == target)
                    .ok_or(GroupError::UnknownMember)?;
                members[old_owner].role = GroupRole::Admin;
                members[successor].role = GroupRole::Owner;
            }
            GroupAction::UpdateName => {
                let epoch_ok =
                    event.epoch == self.epoch || Some(event.epoch) == self.epoch.checked_add(1);
                if !epoch_ok || event.revision != self.revision.saturating_add(1) {
                    return Err(GroupError::Rollback);
                }
                name = event.name.clone().ok_or(GroupError::InvalidEvent)?;
            }
            GroupAction::UpdateAvatar => {
                let epoch_ok =
                    event.epoch == self.epoch || Some(event.epoch) == self.epoch.checked_add(1);
                if !epoch_ok || event.revision != self.revision.saturating_add(1) {
                    return Err(GroupError::Rollback);
                }
                avatar = event.avatar;
            }
        }
        let updated_at = event.timestamp.max(self.updated_at);
        let updated = Self {
            version: GROUP_STATE_VERSION,
            group_id: self.group_id,
            name,
            epoch: event.epoch,
            members,
            created_at: self.created_at,
            updated_at,
            revision: event.revision,
            avatar,
        };
        updated.validate()?;
        Ok(updated)
    }

    /// Verifies an event against the actor public key and applies it.
    ///
    /// For owner-driven actions the actor is the owner. For `leave` the actor
    /// is the leaving member.
    pub fn verify_and_apply_event(
        &self,
        event: &GroupEvent,
        signer_public: &[u8; ED25519_PUBLIC_LEN],
    ) -> Result<Self, GroupError> {
        event.verify(signer_public)?;
        self.apply_event(event)
    }

    /// Verifies an event against a full actor identity document and applies it.
    pub fn verify_and_apply_event_with_doc(
        &self,
        event: &GroupEvent,
        signer_doc: &IdentityDoc,
    ) -> Result<Self, GroupError> {
        event.verify_with_doc(signer_doc)?;
        self.apply_event(event)
    }

    /// Verifies a self-leave event against the leaving member's public key and
    /// applies it.
    ///
    /// The event must name the same identity as actor and target, and that
    /// identity must still be a current member. Owned groups require the owner
    /// to leave last.
    pub fn verify_and_apply_leave_event(
        &self,
        event: &GroupEvent,
        actor_public: &[u8; ED25519_PUBLIC_LEN],
    ) -> Result<Self, GroupError> {
        event.verify(actor_public)?;
        if event.action != GroupAction::Leave || event.member != Some(event.actor) {
            return Err(GroupError::InvalidAction);
        }
        self.apply_event(event)
    }
}

fn require_next(
    event: &GroupEvent,
    epoch: Option<u64>,
    revision: Option<u64>,
) -> Result<(), GroupError> {
    match (epoch, revision) {
        (Some(epoch), Some(revision)) if event.epoch == epoch && event.revision == revision => {
            Ok(())
        }
        _ => Err(GroupError::Rollback),
    }
}

fn members_value(members: &[GroupMember]) -> Result<Value, GroupError> {
    let mut values = Vec::with_capacity(members.len());
    for member in members {
        values.push(member.to_value()?);
    }
    Ok(cbor::array(values))
}

fn fixed_16(bytes: &[u8]) -> Result<[u8; 16], GroupError> {
    bytes.try_into().map_err(|_| GroupError::InvalidMembership)
}

/// Validates a group display name.
pub fn validate_group_name(name: &str) -> Result<(), GroupError> {
    let scalar_count = name.chars().count();
    if scalar_count == 0
        || scalar_count > MAX_GROUP_NAME_SCALARS
        || name.len() > MAX_GROUP_NAME_BYTES
    {
        return Err(GroupError::InvalidName);
    }
    for character in name.chars() {
        if character.is_control()
            || matches!(
                character,
                '\u{061c}'
                    | '\u{200e}'
                    | '\u{200f}'
                    | '\u{202a}'..='\u{202e}'
                    | '\u{2066}'..='\u{2069}'
            )
        {
            return Err(GroupError::InvalidName);
        }
    }
    Ok(())
}

/// A membership state with the owner's signature.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SignedGroupState {
    /// Signed membership state.
    pub membership: GroupMembership,
    /// Ed25519 signature by the owner identity, or by the transition signer
    /// for member leave and ownership transfer.
    pub signature: [u8; SIGNATURE_LEN],
}

impl SignedGroupState {
    /// Signs a validated membership state with the owner identity.
    pub fn sign(membership: &GroupMembership, identity: &Identity) -> Result<Self, GroupError> {
        membership.validate()?;
        let owner = membership.owner().ok_or(GroupError::InvalidOwner)?;
        if identity.syna_id() != owner.syna_id {
            return Err(GroupError::NotOwner);
        }
        let signature = identity.sign_domain(STATE_SIGNATURE_LABEL, &membership.to_bytes()?);
        Ok(Self {
            membership: membership.clone(),
            signature,
        })
    }

    /// Signs the successor state for a self-leave event.
    ///
    /// Unlike [`Self::sign`], the signer is the leaving member rather than the
    /// owner. Together with [`Self::sign_transfer`], this is one of the two v1
    /// state signatures produced by a non-owner of the signed state. The caller
    /// must ensure `membership` is the result of applying `event` to the
    /// preceding state; [`GroupUpdate::verify_leave`] checks that transition.
    pub fn sign_leave(
        membership: &GroupMembership,
        identity: &Identity,
        event: &GroupEvent,
    ) -> Result<Self, GroupError> {
        membership.validate()?;
        event.validate()?;
        if event.action != GroupAction::Leave
            || event.actor != identity.syna_id()
            || event.member != Some(event.actor)
        {
            return Err(GroupError::InvalidAction);
        }
        if event.group_id != membership.group_id {
            return Err(GroupError::GroupMismatch);
        }
        if event.epoch != membership.epoch || event.revision != membership.revision {
            return Err(GroupError::InvalidEvent);
        }
        let signature = identity.sign_domain(STATE_SIGNATURE_LABEL, &membership.to_bytes()?);
        Ok(Self {
            membership: membership.clone(),
            signature,
        })
    }

    /// Signs the successor state for an ownership transfer.
    ///
    /// Unlike [`Self::sign`], the signer is the outgoing owner rather than the
    /// successor's owner. This is the only owner-transfer state signature
    /// produced by a non-owner of the signed state. The caller must ensure
    /// `membership` is the result of applying `event` to the preceding state;
    /// [`GroupUpdate::verify_transfer`] checks that transition and that the
    /// outgoing owner was demoted to admin while the target was promoted.
    pub fn sign_transfer(
        membership: &GroupMembership,
        old_owner_identity: &Identity,
        event: &GroupEvent,
    ) -> Result<Self, GroupError> {
        membership.validate()?;
        event.validate()?;
        if event.action != GroupAction::TransferOwner {
            return Err(GroupError::InvalidAction);
        }
        if event.actor != old_owner_identity.syna_id() {
            return Err(GroupError::NotActor);
        }
        if event.group_id != membership.group_id {
            return Err(GroupError::GroupMismatch);
        }
        if event.epoch != membership.epoch || event.revision != membership.revision {
            return Err(GroupError::InvalidEvent);
        }
        let target = event.member.ok_or(GroupError::InvalidEvent)?;
        let owner = membership.owner().ok_or(GroupError::InvalidOwner)?;
        if owner.syna_id != target {
            return Err(GroupError::InvalidOwner);
        }
        if membership.role_of(event.actor) != Some(GroupRole::Admin) {
            return Err(GroupError::NotOwner);
        }
        let signature =
            old_owner_identity.sign_domain(STATE_SIGNATURE_LABEL, &membership.to_bytes()?);
        Ok(Self {
            membership: membership.clone(),
            signature,
        })
    }

    /// Signs the successor state for an admin-managed membership update.
    ///
    /// The signer is a current admin; the state owner is unchanged. Admin
    /// signatures are bound to the event by [`GroupUpdate::verify_admin`], so
    /// this is not accepted by normal [`Self::verify`] (which requires the
    /// state owner's key). The caller must ensure `membership` is the result of
    /// applying `event` to the preceding state.
    pub fn sign_admin(
        membership: &GroupMembership,
        identity: &Identity,
        event: &GroupEvent,
    ) -> Result<Self, GroupError> {
        membership.validate()?;
        event.validate()?;
        if !event.action.admin_allowed() {
            return Err(GroupError::InvalidAction);
        }
        if event.actor != identity.syna_id() {
            return Err(GroupError::NotActor);
        }
        if event.group_id != membership.group_id {
            return Err(GroupError::GroupMismatch);
        }
        if event.epoch != membership.epoch || event.revision != membership.revision {
            return Err(GroupError::InvalidEvent);
        }
        if membership.role_of(event.actor) != Some(GroupRole::Admin) {
            return Err(GroupError::NotAuthorized);
        }
        let signature = identity.sign_domain(STATE_SIGNATURE_LABEL, &membership.to_bytes()?);
        Ok(Self {
            membership: membership.clone(),
            signature,
        })
    }

    /// Verifies the state signature and that it belongs to the state's owner.
    ///
    /// A terminal zero-member state has no owner. For such a state the
    /// signature is checked against `owner_public` without an identity binding;
    /// callers must authenticate the signer through the corresponding leave
    /// event (see [`GroupUpdate::verify_leave`]).
    pub fn verify(&self, owner_public: &[u8; ED25519_PUBLIC_LEN]) -> Result<(), GroupError> {
        self.membership.validate()?;
        if let Some(owner) = self.membership.owner()
            && SynaId::from_public_key(owner_public) != owner.syna_id
        {
            return Err(GroupError::InvalidSignature);
        }
        self.verify_signed_by(owner_public)
    }

    /// Verifies the state signature against an arbitrary signer public key.
    ///
    /// Unlike [`Self::verify`], this does not require the signer to be the
    /// state owner. It is intended for self-leave successor states, whose
    /// signer is bound by the accompanying leave event (`actor == member`).
    /// Prefer [`Self::verify`] for owner-signed states.
    pub fn verify_signed_by(
        &self,
        signer_public: &[u8; ED25519_PUBLIC_LEN],
    ) -> Result<(), GroupError> {
        self.membership.validate()?;
        crypto::verify_ed25519(
            signer_public,
            &domain_separator(STATE_SIGNATURE_LABEL, &self.membership.to_bytes()?),
            &self.signature,
        )
        .map_err(|_| GroupError::InvalidSignature)
    }

    /// Verifies the state against a full owner identity document.
    pub fn verify_with_doc(&self, owner_doc: &IdentityDoc) -> Result<(), GroupError> {
        owner_doc.verify()?;
        self.verify(&owner_doc.signing_public)
    }

    /// Builds the canonical signed map (keys 1..2).
    pub fn to_value(&self) -> Result<Value, GroupError> {
        Ok(cbor::map(vec![
            (1, self.membership.to_value()?),
            (2, cbor::bytes(&self.signature)),
        ])?)
    }

    /// Encodes the canonical signed membership state.
    pub fn to_bytes(&self) -> Result<Vec<u8>, GroupError> {
        self.membership.validate()?;
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Decodes a signed state without verifying its signature.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, GroupError> {
        Self::from_value(&cbor::decode(bytes)?)
    }

    /// Decodes a signed state from a CBOR value without verifying its signature.
    pub fn from_value(value: &Value) -> Result<Self, GroupError> {
        let membership =
            GroupMembership::from_value(cbor::get(value, 1).ok_or(GroupError::InvalidMembership)?)?;
        let signature: [u8; SIGNATURE_LEN] = cbor::require_bytes(value, 2)
            .map_err(|_| GroupError::InvalidSignature)?
            .try_into()
            .map_err(|_| GroupError::InvalidSignature)?;
        Ok(Self {
            membership,
            signature,
        })
    }
}

/// A membership action.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum GroupAction {
    /// Create the group and its initial state.
    Create = 1,
    /// Add a member.
    Add = 2,
    /// Remove a member.
    Remove = 3,
    /// Update the group display name.
    UpdateName = 4,
    /// Set or clear the group avatar reference.
    UpdateAvatar = 5,
    /// Leave the group. The actor and target are always the same member.
    Leave = 6,
    /// Transfer group ownership to another current member.
    TransferOwner = 7,
    /// Promote or demote a member between admin and member.
    RoleChange = 8,
}

impl GroupAction {
    /// Returns the wire value.
    #[must_use]
    pub const fn as_u64(self) -> u64 {
        self as u64
    }

    /// Parses a wire value.
    pub fn from_u64(value: u64) -> Result<Self, GroupError> {
        match value {
            1 => Ok(Self::Create),
            2 => Ok(Self::Add),
            3 => Ok(Self::Remove),
            4 => Ok(Self::UpdateName),
            5 => Ok(Self::UpdateAvatar),
            6 => Ok(Self::Leave),
            7 => Ok(Self::TransferOwner),
            8 => Ok(Self::RoleChange),
            _ => Err(GroupError::InvalidAction),
        }
    }

    /// Returns the stable lowercase action name used by FFI and UI callers.
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Create => "create",
            Self::Add => "add",
            Self::Remove => "remove",
            Self::UpdateName => "update_name",
            Self::UpdateAvatar => "update_avatar",
            Self::Leave => "leave",
            Self::TransferOwner => "transfer_owner",
            Self::RoleChange => "role_change",
        }
    }

    /// Returns whether an admin actor may sign this action.
    #[must_use]
    pub const fn admin_allowed(self) -> bool {
        matches!(
            self,
            Self::Add | Self::Remove | Self::UpdateName | Self::UpdateAvatar
        )
    }
}

/// Alias for [`GroupAction`] used by event-oriented callers.
pub type GroupEventAction = GroupAction;

/// A signed membership event.
///
/// The signature covers keys 1..11. `previous_hash` is the membership hash of
/// the state before this event; create events use 32 zero bytes.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupEvent {
    /// Event version; 1 in v1.
    pub version: u64,
    /// Group identifier.
    pub group_id: GroupId,
    /// Membership epoch after this event.
    pub epoch: u64,
    /// Membership revision after this event.
    pub revision: u64,
    /// Action performed by the event.
    pub action: GroupAction,
    /// Signing actor. v1 requires the current group owner except for a
    /// member's self-leave.
    pub actor: SynaId,
    /// Target member for add, remove, leave, transfer-owner, and role-change.
    pub member: Option<SynaId>,
    /// Role for create/add, or the new role for role-change.
    pub role: Option<GroupRole>,
    /// New name for create/update-name.
    pub name: Option<String>,
    /// Avatar reference for update-avatar; `None` means clear.
    pub avatar: Option<AvatarRef>,
    /// Membership hash of the preceding state, or 32 zero bytes for create.
    pub previous_hash: [u8; 32],
    /// Event time in Unix milliseconds.
    pub timestamp: u64,
    /// Ed25519 signature by the actor.
    pub signature: [u8; SIGNATURE_LEN],
}

impl GroupEvent {
    /// Builds an event with no member, role, or name set.
    #[must_use]
    pub fn new(
        action: GroupAction,
        group_id: GroupId,
        epoch: u64,
        revision: u64,
        actor: SynaId,
        previous_hash: [u8; 32],
        timestamp: u64,
    ) -> Self {
        Self {
            version: GROUP_EVENT_VERSION,
            group_id,
            epoch,
            revision,
            action,
            actor,
            member: None,
            role: None,
            name: None,
            avatar: None,
            previous_hash,
            timestamp,
            signature: [0_u8; SIGNATURE_LEN],
        }
    }

    /// Builds an unsigned create event.
    pub fn create(
        group_id: GroupId,
        name: impl Into<String>,
        actor: SynaId,
        timestamp: u64,
    ) -> Result<Self, GroupError> {
        let mut event = Self::new(
            GroupAction::Create,
            group_id,
            0,
            0,
            actor,
            ZERO_HASH,
            timestamp,
        );
        event.member = Some(actor);
        event.role = Some(GroupRole::Owner);
        event.name = Some(name.into());
        event.validate()?;
        Ok(event)
    }

    /// Builds an unsigned add event.
    #[allow(clippy::too_many_arguments)]
    pub fn add(
        group_id: GroupId,
        epoch: u64,
        revision: u64,
        actor: SynaId,
        member: SynaId,
        role: GroupRole,
        previous_hash: [u8; 32],
        timestamp: u64,
    ) -> Result<Self, GroupError> {
        let mut event = Self::new(
            GroupAction::Add,
            group_id,
            epoch,
            revision,
            actor,
            previous_hash,
            timestamp,
        );
        event.member = Some(member);
        event.role = Some(role);
        event.validate()?;
        Ok(event)
    }

    /// Builds an unsigned remove event.
    #[allow(clippy::too_many_arguments)]
    pub fn remove(
        group_id: GroupId,
        epoch: u64,
        revision: u64,
        actor: SynaId,
        member: SynaId,
        previous_hash: [u8; 32],
        timestamp: u64,
    ) -> Result<Self, GroupError> {
        let mut event = Self::new(
            GroupAction::Remove,
            group_id,
            epoch,
            revision,
            actor,
            previous_hash,
            timestamp,
        );
        event.member = Some(member);
        event.validate()?;
        Ok(event)
    }

    /// Builds an unsigned self-leave event.
    ///
    /// The event target is always the actor. Applying it removes the actor from
    /// the member list. The sole owner may leave only when no other members
    /// remain.
    #[allow(clippy::too_many_arguments)]
    pub fn leave(
        group_id: GroupId,
        epoch: u64,
        revision: u64,
        actor: SynaId,
        previous_hash: [u8; 32],
        timestamp: u64,
    ) -> Result<Self, GroupError> {
        let mut event = Self::new(
            GroupAction::Leave,
            group_id,
            epoch,
            revision,
            actor,
            previous_hash,
            timestamp,
        );
        event.member = Some(actor);
        event.validate()?;
        Ok(event)
    }

    /// Builds an unsigned ownership-transfer event.
    ///
    /// The actor is the current owner and `member` is the target member that
    /// becomes owner. Applying the event demotes the actor to admin. Target
    /// membership and the actor's ownership are checked when the event is
    /// applied or verified against a previous state.
    #[allow(clippy::too_many_arguments)]
    pub fn transfer_owner(
        group_id: GroupId,
        epoch: u64,
        revision: u64,
        actor: SynaId,
        member: SynaId,
        previous_hash: [u8; 32],
        timestamp: u64,
    ) -> Result<Self, GroupError> {
        let mut event = Self::new(
            GroupAction::TransferOwner,
            group_id,
            epoch,
            revision,
            actor,
            previous_hash,
            timestamp,
        );
        event.member = Some(member);
        event.validate()?;
        Ok(event)
    }

    /// Builds an unsigned role-change (promote or demote) event.
    ///
    /// The actor is the current owner and `member` is the target current
    /// member. `role` must be [`GroupRole::Admin`] or [`GroupRole::Member`];
    /// ownership moves only through [`GroupEvent::transfer_owner`].
    #[allow(clippy::too_many_arguments)]
    pub fn role_change(
        group_id: GroupId,
        epoch: u64,
        revision: u64,
        actor: SynaId,
        member: SynaId,
        role: GroupRole,
        previous_hash: [u8; 32],
        timestamp: u64,
    ) -> Result<Self, GroupError> {
        let mut event = Self::new(
            GroupAction::RoleChange,
            group_id,
            epoch,
            revision,
            actor,
            previous_hash,
            timestamp,
        );
        event.member = Some(member);
        event.role = Some(role);
        event.validate()?;
        Ok(event)
    }

    /// Builds an unsigned name-update event.
    #[allow(clippy::too_many_arguments)]
    pub fn update_name(
        group_id: GroupId,
        epoch: u64,
        revision: u64,
        actor: SynaId,
        name: impl Into<String>,
        previous_hash: [u8; 32],
        timestamp: u64,
    ) -> Result<Self, GroupError> {
        let mut event = Self::new(
            GroupAction::UpdateName,
            group_id,
            epoch,
            revision,
            actor,
            previous_hash,
            timestamp,
        );
        event.name = Some(name.into());
        event.validate()?;
        Ok(event)
    }

    /// Builds an unsigned avatar-update event; `avatar = None` clears it.
    #[allow(clippy::too_many_arguments)]
    pub fn update_avatar(
        group_id: GroupId,
        epoch: u64,
        revision: u64,
        actor: SynaId,
        avatar: Option<AvatarRef>,
        previous_hash: [u8; 32],
        timestamp: u64,
    ) -> Result<Self, GroupError> {
        let mut event = Self::new(
            GroupAction::UpdateAvatar,
            group_id,
            epoch,
            revision,
            actor,
            previous_hash,
            timestamp,
        );
        event.avatar = avatar;
        event.validate()?;
        Ok(event)
    }

    /// Returns the canonical unsigned map (keys 1..11 plus optional avatar keys).
    pub fn unsigned_value(&self) -> Result<Value, GroupError> {
        let mut entries = vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(self.group_id.as_bytes())),
            (3, cbor::uint(self.epoch)),
            (4, cbor::uint(self.revision)),
            (5, cbor::uint(self.action.as_u64())),
            (6, cbor::bytes(self.actor.as_bytes())),
            (
                7,
                self.member
                    .map_or(Value::Null, |id| cbor::bytes(id.as_bytes())),
            ),
            (
                8,
                self.role
                    .map_or(Value::Null, |role| cbor::uint(role.as_u64())),
            ),
            (
                9,
                self.name
                    .as_ref()
                    .map_or(Value::Null, |name| cbor::text(name)),
            ),
            (10, cbor::bytes(&self.previous_hash)),
            (11, cbor::uint(self.timestamp)),
        ];
        if let Some(avatar) = self.avatar {
            entries.push((13, cbor::bytes(&avatar.id)));
            entries.push((14, cbor::bytes(&avatar.hash)));
        }
        Ok(cbor::map(entries)?)
    }

    /// Returns the canonical signed map (keys 1..14).
    pub fn to_value(&self) -> Result<Value, GroupError> {
        let mut entries = vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(self.group_id.as_bytes())),
            (3, cbor::uint(self.epoch)),
            (4, cbor::uint(self.revision)),
            (5, cbor::uint(self.action.as_u64())),
            (6, cbor::bytes(self.actor.as_bytes())),
            (
                7,
                self.member
                    .map_or(Value::Null, |id| cbor::bytes(id.as_bytes())),
            ),
            (
                8,
                self.role
                    .map_or(Value::Null, |role| cbor::uint(role.as_u64())),
            ),
            (
                9,
                self.name
                    .as_ref()
                    .map_or(Value::Null, |name| cbor::text(name)),
            ),
            (10, cbor::bytes(&self.previous_hash)),
            (11, cbor::uint(self.timestamp)),
            (12, cbor::bytes(&self.signature)),
        ];
        if let Some(avatar) = self.avatar {
            entries.push((13, cbor::bytes(&avatar.id)));
            entries.push((14, cbor::bytes(&avatar.hash)));
        }
        Ok(cbor::map(entries)?)
    }

    /// Returns the canonical unsigned bytes covered by the signature.
    pub fn unsigned_bytes(&self) -> Result<Vec<u8>, GroupError> {
        Ok(cbor::encode(&self.unsigned_value()?)?)
    }

    /// Returns the canonical signed bytes.
    pub fn to_bytes(&self) -> Result<Vec<u8>, GroupError> {
        self.validate()?;
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Decodes an event without verifying its signature.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, GroupError> {
        Self::from_value(&cbor::decode(bytes)?)
    }

    /// Decodes an event from a CBOR value without verifying its signature.
    pub fn from_value(value: &Value) -> Result<Self, GroupError> {
        let version = cbor::require_uint(value, 1).map_err(|_| GroupError::InvalidEvent)?;
        if version != GROUP_EVENT_VERSION {
            return Err(GroupError::UnsupportedVersion);
        }
        cbor::require_allowed_keys(value, GROUP_EVENT_KEYS)
            .map_err(|_| GroupError::InvalidEvent)?;
        let group_id = GroupId::from_bytes(fixed_16(
            cbor::require_bytes(value, 2).map_err(|_| GroupError::InvalidEvent)?,
        )?);
        let epoch = cbor::require_uint(value, 3).map_err(|_| GroupError::InvalidEvent)?;
        let revision = cbor::require_uint(value, 4).map_err(|_| GroupError::InvalidEvent)?;
        let action = GroupAction::from_u64(
            cbor::require_uint(value, 5).map_err(|_| GroupError::InvalidEvent)?,
        )?;
        let actor = SynaId::from_bytes(fixed_16(
            cbor::require_bytes(value, 6).map_err(|_| GroupError::InvalidEvent)?,
        )?);
        let member = cbor::optional_bytes(value, 7)
            .map_err(|_| GroupError::InvalidEvent)?
            .map(|bytes| fixed_16(bytes).map(SynaId::from_bytes))
            .transpose()?;
        let role = match cbor::get(value, 8) {
            None | Some(Value::Null) => None,
            Some(field) => Some(GroupRole::from_u64(
                cbor::integer(field).ok_or(GroupError::InvalidEvent)?,
            )?),
        };
        let name = cbor::optional_text(value, 9)
            .map_err(|_| GroupError::InvalidEvent)?
            .map(str::to_owned);
        let previous_hash: [u8; 32] = cbor::require_bytes(value, 10)
            .map_err(|_| GroupError::InvalidEvent)?
            .try_into()
            .map_err(|_| GroupError::InvalidEvent)?;
        let timestamp = cbor::require_uint(value, 11).map_err(|_| GroupError::InvalidEvent)?;
        let signature: [u8; SIGNATURE_LEN] = cbor::require_bytes(value, 12)
            .map_err(|_| GroupError::InvalidSignature)?
            .try_into()
            .map_err(|_| GroupError::InvalidSignature)?;
        let avatar_id = cbor::optional_bytes(value, 13).map_err(|_| GroupError::InvalidEvent)?;
        let avatar_hash = cbor::optional_bytes(value, 14).map_err(|_| GroupError::InvalidEvent)?;
        let avatar = match (avatar_id, avatar_hash) {
            (None, None) => None,
            (Some(id), Some(hash)) => Some(AvatarRef {
                id: id.try_into().map_err(|_| GroupError::InvalidAvatar)?,
                hash: hash.try_into().map_err(|_| GroupError::InvalidAvatar)?,
            }),
            _ => return Err(GroupError::InvalidAvatar),
        };
        let event = Self {
            version,
            group_id,
            epoch,
            revision,
            action,
            actor,
            member,
            role,
            name,
            avatar,
            previous_hash,
            timestamp,
            signature,
        };
        event.validate()?;
        Ok(event)
    }

    /// Validates the version and the action's field combination.
    pub fn validate(&self) -> Result<(), GroupError> {
        if self.version != GROUP_EVENT_VERSION {
            return Err(GroupError::UnsupportedVersion);
        }
        if let Some(name) = &self.name {
            validate_group_name(name)?;
        }
        match self.action {
            GroupAction::Create => {
                if self.previous_hash != ZERO_HASH
                    || self.member != Some(self.actor)
                    || self.role != Some(GroupRole::Owner)
                    || self.name.is_none()
                    || self.avatar.is_some()
                {
                    return Err(GroupError::InvalidAction);
                }
            }
            GroupAction::Add => {
                if self.previous_hash == ZERO_HASH
                    || self.member.is_none()
                    || !matches!(self.role, Some(GroupRole::Admin | GroupRole::Member))
                    || self.name.is_some()
                    || self.avatar.is_some()
                {
                    return Err(GroupError::InvalidAction);
                }
            }
            GroupAction::Remove => {
                if self.previous_hash == ZERO_HASH
                    || self.member.is_none()
                    || self.role.is_some()
                    || self.name.is_some()
                    || self.avatar.is_some()
                {
                    return Err(GroupError::InvalidAction);
                }
            }
            GroupAction::Leave => {
                if self.previous_hash == ZERO_HASH
                    || self.member != Some(self.actor)
                    || self.role.is_some()
                    || self.name.is_some()
                    || self.avatar.is_some()
                {
                    return Err(GroupError::InvalidAction);
                }
            }
            GroupAction::TransferOwner => {
                if self.previous_hash == ZERO_HASH
                    || self.member.is_none()
                    || self.member == Some(self.actor)
                    || self.role.is_some()
                    || self.name.is_some()
                    || self.avatar.is_some()
                {
                    return Err(GroupError::InvalidAction);
                }
            }
            GroupAction::RoleChange => {
                if self.previous_hash == ZERO_HASH
                    || self.member.is_none()
                    || self.member == Some(self.actor)
                    || !matches!(self.role, Some(GroupRole::Admin | GroupRole::Member))
                    || self.name.is_some()
                    || self.avatar.is_some()
                {
                    return Err(GroupError::InvalidAction);
                }
            }
            GroupAction::UpdateName => {
                if self.previous_hash == ZERO_HASH
                    || self.member.is_some()
                    || self.role.is_some()
                    || self.name.is_none()
                    || self.avatar.is_some()
                {
                    return Err(GroupError::InvalidAction);
                }
            }
            GroupAction::UpdateAvatar => {
                if self.previous_hash == ZERO_HASH
                    || self.member.is_some()
                    || self.role.is_some()
                    || self.name.is_some()
                {
                    return Err(GroupError::InvalidAction);
                }
                if self.avatar.is_some_and(|avatar| avatar.hash == ZERO_HASH) {
                    return Err(GroupError::InvalidAvatar);
                }
            }
        }
        Ok(())
    }

    /// Signs the event with the actor identity.
    pub fn sign(&mut self, identity: &Identity) -> Result<(), GroupError> {
        self.validate()?;
        if identity.syna_id() != self.actor {
            return Err(GroupError::NotActor);
        }
        self.signature = identity.sign_domain(EVENT_SIGNATURE_LABEL, &self.unsigned_bytes()?);
        Ok(())
    }

    /// Verifies the event signature against the actor public key.
    pub fn verify(&self, actor_public: &[u8; ED25519_PUBLIC_LEN]) -> Result<(), GroupError> {
        self.validate()?;
        if SynaId::from_public_key(actor_public) != self.actor {
            return Err(GroupError::InvalidSignature);
        }
        crypto::verify_ed25519(
            actor_public,
            &domain_separator(EVENT_SIGNATURE_LABEL, &self.unsigned_bytes()?),
            &self.signature,
        )
        .map_err(|_| GroupError::InvalidSignature)
    }

    /// Verifies the event signature against a full identity document.
    pub fn verify_with_doc(&self, actor_doc: &IdentityDoc) -> Result<(), GroupError> {
        actor_doc.verify()?;
        if actor_doc.syna_id() != self.actor {
            return Err(GroupError::InvalidSignature);
        }
        self.verify(&actor_doc.signing_public)
    }

    /// Computes the domain-separated hash of this event's unsigned bytes.
    pub fn event_hash(&self) -> Result<[u8; 32], GroupError> {
        self.validate()?;
        Ok(hash_labeled(EVENT_HASH_LABEL, &self.unsigned_bytes()?))
    }
}

/// Verified metadata for one historical group membership event.
///
/// This is a deliberately small view of a signed [`GroupEvent`] returned by the
/// relay's bounded event-history endpoint. Construct it with [`Self::verify`],
/// which checks the server's event sequence, group binding, actor label, and
/// Ed25519 signature before exposing any field to the UI.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupEventInfo {
    /// Monotonic server event sequence; the relay assigns it.
    pub event_seq: u64,
    /// Group the event belongs to.
    pub group_id: GroupId,
    /// Membership epoch after the event.
    pub epoch: u64,
    /// Membership revision after the event.
    pub revision: u64,
    /// Action performed by the event.
    pub action: GroupAction,
    /// Verified event actor.
    pub actor: SynaId,
    /// Target member for add, remove, leave, transfer-owner, and role-change.
    pub member: Option<SynaId>,
    /// Role for create/add, or the new role for role-change.
    pub role: Option<GroupRole>,
    /// New name for create and update-name.
    pub name: Option<String>,
    /// Whether an update-avatar event sets an avatar (`false` clears it).
    pub has_avatar: bool,
    /// Membership hash of the preceding state.
    pub previous_hash: [u8; 32],
    /// Event time in Unix milliseconds, signed by the actor.
    pub timestamp: u64,
}

impl GroupEventInfo {
    /// Decodes and verifies one historical signed group event.
    ///
    /// `event_seq` is the relay-assigned sequence and must be non-zero.
    /// `expected_group` binds the event to the group whose history was fetched.
    /// `expected_actor` is the relay's `event_actor` label; the verifier checks
    /// that it equals both the Syna ID derived from `actor_public` and the actor
    /// carried by the signed event itself. Any mismatch or malformed field is
    /// rejected.
    pub fn verify(
        event_seq: u64,
        expected_group: GroupId,
        event_bytes: &[u8],
        expected_actor: SynaId,
        actor_public: &[u8; ED25519_PUBLIC_LEN],
    ) -> Result<Self, GroupError> {
        if event_seq == 0 {
            return Err(GroupError::InvalidEvent);
        }
        let event = GroupEvent::from_bytes(event_bytes)?;
        if event.group_id != expected_group {
            return Err(GroupError::GroupMismatch);
        }
        if SynaId::from_public_key(actor_public) != expected_actor || expected_actor != event.actor
        {
            return Err(GroupError::InvalidSignature);
        }
        event.verify(actor_public)?;
        Ok(Self {
            event_seq,
            group_id: event.group_id,
            epoch: event.epoch,
            revision: event.revision,
            action: event.action,
            actor: event.actor,
            member: event.member,
            role: event.role,
            name: event.name.clone(),
            has_avatar: event.avatar.is_some(),
            previous_hash: event.previous_hash,
            timestamp: event.timestamp,
        })
    }
}

/// One signed membership event in a complete create-to-current event chain.
///
/// `event_seq` is the relay-assigned, contiguous sequence starting at 1.
/// `actor_public` must derive the event's signed actor Syna ID.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupChainEvent {
    /// Relay-assigned sequence, starting at 1 and contiguous.
    pub event_seq: u64,
    /// Canonical signed [`GroupEvent`] bytes.
    pub event_bytes: Vec<u8>,
    /// Ed25519 signing key claimed for this event.
    pub actor_public: [u8; ED25519_PUBLIC_LEN],
}

/// Verifies a group's complete signed event chain from `create` to its current
/// signed state.
///
/// This is the only accepted new-group bootstrap path. It requires:
///
/// - at least one event whose sequence is exactly `1..=n`;
/// - a first `create` event signed by `expected_owner`, the authenticated owner
///   the caller already trusts;
/// - a valid signature on every event, bound to the Syna ID derived from the
///   supplied actor key;
/// - every transition to apply cleanly under the owner/admin/leave/transfer
///   rules in [`GroupMembership::apply_event`];
/// - `final_state_bytes` to be a signed state whose membership is exactly the
///   state produced by the chain; and
/// - the final state signature to be by the actor of the last verified event
///   (the owner for owner actions, an admin for delegated actions, the leaver
///   for `leave`, or the outgoing owner for `transfer_owner`).
///
/// Any missing event, replayed or reordered sequence, forged signature, or
/// roster mismatch fails closed. A relay that prunes the create event or any
/// intermediate event therefore cannot bootstrap a new member.
pub fn verify_group_state_chain(
    group_id: GroupId,
    expected_owner: SynaId,
    expected_owner_public: &[u8; ED25519_PUBLIC_LEN],
    events: &[GroupChainEvent],
    final_state_bytes: &[u8],
) -> Result<GroupMembership, GroupError> {
    if SynaId::from_public_key(expected_owner_public) != expected_owner {
        return Err(GroupError::InvalidSignature);
    }
    verify_group_event_chain_inner(
        group_id,
        Some((expected_owner, expected_owner_public)),
        events,
        final_state_bytes,
        true,
    )
}

/// Verifies a group's full signed event history against a locally trusted
/// current signed state.
///
/// Unlike [`verify_group_state_chain`], this history verifier has no caller
/// supplied create-owner anchor. It still requires the first event to be a
/// `create` event whose actor signed it, every later event to be signed by the
/// Syna ID derived from its supplied actor key, contiguous relay sequences
/// starting at 1, and every `previous_hash`/epoch/revision transition to apply
/// cleanly. The supplied `final_state_bytes` must be the signed current state
/// the caller already trusts: the chain's computed membership must equal it
/// exactly and its signature must be by the last event actor.
///
/// This accepts the terminal zero-member state produced by a sole owner's
/// self-leave. Callers that have an authenticated create-owner anchor should
/// use [`verify_group_state_chain`] for new-group bootstrap instead. Replayed,
/// reordered, missing, tampered, or history-mismatched events fail closed.
pub fn verify_group_event_chain(
    group_id: GroupId,
    events: &[GroupChainEvent],
    final_state_bytes: &[u8],
) -> Result<GroupMembership, GroupError> {
    verify_group_event_chain_inner(group_id, None, events, final_state_bytes, false)
}

fn verify_group_event_chain_inner(
    group_id: GroupId,
    expected_create_owner: Option<(SynaId, &[u8; ED25519_PUBLIC_LEN])>,
    events: &[GroupChainEvent],
    final_state_bytes: &[u8],
    require_final_owner: bool,
) -> Result<GroupMembership, GroupError> {
    if events.is_empty() {
        return Err(GroupError::InvalidEvent);
    }

    let mut membership: Option<GroupMembership> = None;
    let mut last_actor_public = [0_u8; ED25519_PUBLIC_LEN];
    for (index, item) in events.iter().enumerate() {
        let expected_seq = u64::try_from(index)
            .map_err(|_| GroupError::InvalidEvent)?
            .checked_add(1)
            .ok_or(GroupError::InvalidEvent)?;
        if item.event_seq != expected_seq {
            return Err(GroupError::InvalidEvent);
        }
        let event = GroupEvent::from_bytes(&item.event_bytes)?;
        if event.group_id != group_id {
            return Err(GroupError::GroupMismatch);
        }
        if SynaId::from_public_key(&item.actor_public) != event.actor {
            return Err(GroupError::InvalidSignature);
        }
        event.verify(&item.actor_public)?;
        if index == 0 {
            if event.action != GroupAction::Create {
                return Err(GroupError::InvalidEvent);
            }
            if let Some((expected_owner, expected_owner_public)) = expected_create_owner
                && (SynaId::from_public_key(expected_owner_public) != expected_owner
                    || event.actor != expected_owner)
            {
                // The chain must be anchored in the owner the caller already
                // authenticated. A later transfer does not substitute for the
                // create anchor in the bootstrap path.
                return Err(GroupError::NotOwner);
            }
            membership = Some(GroupMembership::from_create(&event)?);
        } else {
            let current = membership.take().ok_or(GroupError::InvalidEvent)?;
            membership = Some(current.apply_event(&event)?);
        }
        last_actor_public = item.actor_public;
    }

    let computed = membership.ok_or(GroupError::InvalidEvent)?;
    let final_state = SignedGroupState::from_bytes(final_state_bytes)?;
    if final_state.membership != computed {
        return Err(GroupError::InvalidMembership);
    }
    if require_final_owner {
        final_state
            .membership
            .owner()
            .ok_or(GroupError::InvalidOwner)?;
    }
    // Every event's actor is role-checked by `apply_event`, and the successor
    // state is signed by the actor that produced it: the owner for owner
    // actions, an admin for delegated actions, the leaver for leave, and the
    // outgoing owner for a transfer. Binding the final state to the last event
    // actor therefore verifies the complete chain without trusting relay labels.
    final_state.verify_signed_by(&last_actor_public)?;
    Ok(computed)
}

/// A signed group state and the signed membership event that produced it.
///
/// For ordinary owner-driven updates the state is owner-signed. For a
/// member-initiated leave, both the event and the successor state are signed by
/// the leaving member; verify them together with [`GroupUpdate::verify_leave`].
/// For an ownership transfer, both the event and the successor state are signed
/// by the outgoing owner; verify them together with
/// [`GroupUpdate::verify_transfer`].
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupUpdate {
    /// Canonical signed membership state after the event.
    pub state: SignedGroupState,
    /// Signed event that produced the state.
    pub event: GroupEvent,
}

impl GroupUpdate {
    /// Verifies this self-leave update against the preceding signed state.
    ///
    /// Checks the leave event signature and shape, the successor state
    /// signature, and that applying the event to `previous` yields exactly the
    /// returned state. `previous` must already be authenticated as the
    /// owner-signed state the caller trusts.
    pub fn verify_leave(
        &self,
        previous: &SignedGroupState,
        actor_public: &[u8; ED25519_PUBLIC_LEN],
    ) -> Result<(), GroupError> {
        self.event.verify(actor_public)?;
        if self.event.action != GroupAction::Leave || self.event.member != Some(self.event.actor) {
            return Err(GroupError::InvalidAction);
        }
        self.state.verify_signed_by(actor_public)?;
        if previous.membership.apply_event(&self.event)? != self.state.membership {
            return Err(GroupError::InvalidMembership);
        }
        Ok(())
    }

    /// Verifies this self-leave update against the leaving member's identity
    /// document.
    pub fn verify_leave_with_doc(
        &self,
        previous: &SignedGroupState,
        actor_doc: &IdentityDoc,
    ) -> Result<(), GroupError> {
        actor_doc.verify()?;
        if actor_doc.syna_id() != self.event.actor {
            return Err(GroupError::InvalidSignature);
        }
        self.verify_leave(previous, &actor_doc.signing_public)
    }

    /// Verifies an ownership-transfer update against the preceding signed
    /// state.
    ///
    /// The transfer event and the successor state are both signed by the
    /// previous owner, because the successor names the target as owner and the
    /// outgoing owner can no longer pass normal owner-state verification. This
    /// method binds both signatures to `previous_owner_public`, requires the
    /// event actor to be the previous state's owner, requires the target to be
    /// a different current member, requires applying the event to `previous` to
    /// yield exactly the successor state, and requires the successor to demote
    /// the outgoing owner to admin and promote the target to owner.
    ///
    /// `previous` must already be authenticated as the state the caller trusts.
    pub fn verify_transfer(
        &self,
        previous: &SignedGroupState,
        previous_owner_public: &[u8; ED25519_PUBLIC_LEN],
    ) -> Result<(), GroupError> {
        self.event.verify(previous_owner_public)?;
        if self.event.action != GroupAction::TransferOwner {
            return Err(GroupError::InvalidAction);
        }
        let previous_owner = previous
            .membership
            .owner()
            .ok_or(GroupError::InvalidOwner)?;
        if self.event.actor != previous_owner.syna_id {
            return Err(GroupError::NotOwner);
        }
        let target = self.event.member.ok_or(GroupError::InvalidEvent)?;
        if target == previous_owner.syna_id {
            return Err(GroupError::InvalidAction);
        }
        if !previous.membership.has_member(target) {
            return Err(GroupError::UnknownMember);
        }
        self.state.verify_signed_by(previous_owner_public)?;
        if previous.membership.apply_event(&self.event)? != self.state.membership {
            return Err(GroupError::InvalidMembership);
        }
        if self.state.membership.role_of(previous_owner.syna_id) != Some(GroupRole::Admin)
            || self.state.membership.role_of(target) != Some(GroupRole::Owner)
        {
            return Err(GroupError::InvalidOwner);
        }
        Ok(())
    }

    /// Verifies this ownership-transfer update against the previous owner's
    /// identity document.
    pub fn verify_transfer_with_doc(
        &self,
        previous: &SignedGroupState,
        previous_owner_doc: &IdentityDoc,
    ) -> Result<(), GroupError> {
        previous_owner_doc.verify()?;
        if previous_owner_doc.syna_id() != self.event.actor {
            return Err(GroupError::InvalidSignature);
        }
        self.verify_transfer(previous, &previous_owner_doc.signing_public)
    }

    /// Verifies an admin-managed update against the preceding signed state.
    ///
    /// The event and the successor state must both be signed by the same admin
    /// key. The actor must be an admin in `previous` (not the owner), the
    /// action must be one an admin may perform, the successor's owner must be
    /// unchanged, and applying the event to `previous` must yield exactly the
    /// submitted successor state. Admin policy limits (for example, an admin
    /// may not add an admin or remove another admin) are enforced by
    /// event application.
    ///
    /// `previous` must already be authenticated as the state the caller trusts.
    pub fn verify_admin(
        &self,
        previous: &SignedGroupState,
        admin_public: &[u8; ED25519_PUBLIC_LEN],
    ) -> Result<(), GroupError> {
        self.event.verify(admin_public)?;
        if !self.event.action.admin_allowed() {
            return Err(GroupError::InvalidAction);
        }
        let previous_owner = previous
            .membership
            .owner()
            .ok_or(GroupError::InvalidOwner)?;
        if previous
            .membership
            .role_of(self.event.actor)
            .is_none_or(|role| role != GroupRole::Admin)
        {
            return Err(GroupError::NotAuthorized);
        }
        if self.event.actor == previous_owner.syna_id {
            return Err(GroupError::NotAuthorized);
        }
        self.state.verify_signed_by(admin_public)?;
        let successor_owner = self
            .state
            .membership
            .owner()
            .ok_or(GroupError::InvalidOwner)?;
        if successor_owner.syna_id != previous_owner.syna_id {
            return Err(GroupError::InvalidOwner);
        }
        if previous.membership.apply_event(&self.event)? != self.state.membership {
            return Err(GroupError::InvalidMembership);
        }
        Ok(())
    }

    /// Verifies an admin-managed update against the admin's identity document.
    pub fn verify_admin_with_doc(
        &self,
        previous: &SignedGroupState,
        admin_doc: &IdentityDoc,
    ) -> Result<(), GroupError> {
        admin_doc.verify()?;
        if admin_doc.syna_id() != self.event.actor {
            return Err(GroupError::InvalidSignature);
        }
        self.verify_admin(previous, &admin_doc.signing_public)
    }

    /// Verifies an admin-signed successor state with caller-known bootstrap
    /// context.
    ///
    /// `expected_owner` is the authenticated owner the caller already trusts
    /// (for example from the group's signed create event or a verified invite).
    /// The successor owner must equal it, so a malicious relay cannot
    /// substitute a different owner. `local_member` is the caller's own Syna
    /// ID; when supplied, it must be present in the successor and an `add`
    /// event must name exactly that member as its target.
    ///
    /// This form still cannot authenticate the rest of the roster or fields the
    /// action does not carry. New-group bootstrap MUST use
    /// [`verify_group_state_chain`] with a complete verified event chain and a
    /// caller-supplied authenticated owner instead. This method is only for a
    /// signed admin transition with an independently known owner binding.
    pub fn verify_admin_state_with_context(
        &self,
        admin_public: &[u8; ED25519_PUBLIC_LEN],
        expected_owner: SynaId,
        local_member: Option<SynaId>,
    ) -> Result<(), GroupError> {
        self.event.verify(admin_public)?;
        if !self.event.action.admin_allowed() {
            return Err(GroupError::InvalidAction);
        }
        if self.event.action == GroupAction::Add && self.event.role != Some(GroupRole::Member) {
            return Err(GroupError::NotAuthorized);
        }
        self.state.verify_signed_by(admin_public)?;

        let membership = &self.state.membership;
        let owner = membership.owner().ok_or(GroupError::InvalidOwner)?;
        if self.event.group_id != membership.group_id {
            return Err(GroupError::GroupMismatch);
        }
        if self.event.epoch != membership.epoch || self.event.revision != membership.revision {
            return Err(GroupError::InvalidEvent);
        }
        if self.event.actor == owner.syna_id
            || membership.role_of(self.event.actor) != Some(GroupRole::Admin)
        {
            return Err(GroupError::NotAuthorized);
        }
        if owner.syna_id != expected_owner {
            return Err(GroupError::InvalidOwner);
        }
        if let Some(local_member) = local_member {
            if self.event.action == GroupAction::Add && self.event.member != Some(local_member) {
                return Err(GroupError::NotAuthorized);
            }
            if !membership.has_member(local_member) {
                return Err(GroupError::NotMember);
            }
        }

        match self.event.action {
            GroupAction::Add => {
                let target = self.event.member.ok_or(GroupError::InvalidEvent)?;
                let role = self.event.role.ok_or(GroupError::InvalidEvent)?;
                let member = membership
                    .members
                    .iter()
                    .find(|member| member.syna_id == target)
                    .ok_or(GroupError::UnknownMember)?;
                if target == owner.syna_id || member.role != role {
                    return Err(GroupError::InvalidMembership);
                }
                // Applying an add stamps the new member with the event time.
                if member.joined_at != self.event.timestamp {
                    return Err(GroupError::InvalidMembership);
                }
            }
            GroupAction::Remove => {
                let target = self.event.member.ok_or(GroupError::InvalidEvent)?;
                if target == owner.syna_id {
                    return Err(GroupError::CannotRemoveOwner);
                }
                if target == self.event.actor {
                    return Err(GroupError::InvalidAction);
                }
                if membership.has_member(target) {
                    return Err(GroupError::InvalidMembership);
                }
            }
            GroupAction::UpdateName => {
                let name = self.event.name.as_deref().ok_or(GroupError::InvalidEvent)?;
                if membership.name != name {
                    return Err(GroupError::InvalidMembership);
                }
            }
            GroupAction::UpdateAvatar => {
                if membership.avatar != self.event.avatar {
                    return Err(GroupError::InvalidMembership);
                }
            }
            _ => return Err(GroupError::InvalidAction),
        }
        Ok(())
    }
}

/// Creates a signed ownership-transfer update from the current signed state.
///
/// The local identity must be the current owner and `target` must be another
/// current member. The transfer event is signed by the outgoing owner, and the
/// successor state (which names the target as owner) is signed by that same
/// outgoing owner via [`SignedGroupState::sign_transfer`]. Use
/// [`GroupUpdate::verify_transfer`] to verify the transition.
pub fn transfer_group_owner(
    identity: &Identity,
    state_bytes: &[u8],
    target: SynaId,
    now_ms: u64,
) -> Result<GroupUpdate, GroupError> {
    let previous = SignedGroupState::from_bytes(state_bytes)?;
    let owner = previous
        .membership
        .owner()
        .ok_or(GroupError::InvalidOwner)?;
    if owner.syna_id != identity.syna_id() {
        return Err(GroupError::NotOwner);
    }
    previous.verify(&identity.signing_public())?;
    let current = &previous.membership;
    if target == identity.syna_id() {
        return Err(GroupError::InvalidAction);
    }
    if !current.has_member(target) {
        return Err(GroupError::UnknownMember);
    }
    let epoch = current.epoch.checked_add(1).ok_or(GroupError::Rollback)?;
    let revision = current
        .revision
        .checked_add(1)
        .ok_or(GroupError::Rollback)?;
    let mut event = GroupEvent::transfer_owner(
        current.group_id,
        epoch,
        revision,
        identity.syna_id(),
        target,
        current.membership_hash()?,
        now_ms,
    )?;
    event.sign(identity)?;
    let updated = current.apply_event(&event)?;
    let state = SignedGroupState::sign_transfer(&updated, identity, &event)?;
    Ok(GroupUpdate { state, event })
}

/// Creates a signed role-change update from the current signed state.
///
/// Only the current owner may call this. `target` must be another current
/// member and `role` must be [`GroupRole::Admin`] or [`GroupRole::Member`].
/// The owner signs both the `role_change` event and the ordinary owner-signed
/// successor state. Use [`GroupUpdate::verify_admin`] only for admin-signed
/// updates; this owner update verifies with [`SignedGroupState::verify`].
pub fn set_group_member_role(
    identity: &Identity,
    state_bytes: &[u8],
    target: SynaId,
    role: GroupRole,
    now_ms: u64,
) -> Result<GroupUpdate, GroupError> {
    if role == GroupRole::Owner {
        return Err(GroupError::InvalidAction);
    }
    let previous = SignedGroupState::from_bytes(state_bytes)?;
    let owner = previous
        .membership
        .owner()
        .ok_or(GroupError::InvalidOwner)?;
    if owner.syna_id != identity.syna_id() {
        return Err(GroupError::NotOwner);
    }
    previous.verify(&identity.signing_public())?;
    let current = &previous.membership;
    if target == identity.syna_id() || target == owner.syna_id {
        return Err(GroupError::InvalidAction);
    }
    if !current.has_member(target) {
        return Err(GroupError::UnknownMember);
    }
    if current.role_of(target) == Some(role) {
        return Err(GroupError::RoleUnchanged);
    }
    let epoch = current.epoch.checked_add(1).ok_or(GroupError::Rollback)?;
    let revision = current
        .revision
        .checked_add(1)
        .ok_or(GroupError::Rollback)?;
    let mut event = GroupEvent::role_change(
        current.group_id,
        epoch,
        revision,
        identity.syna_id(),
        target,
        role,
        current.membership_hash()?,
        now_ms,
    )?;
    event.sign(identity)?;
    let updated = current.apply_event(&event)?;
    let state = updated.sign(identity)?;
    Ok(GroupUpdate { state, event })
}

/// Creates a signed self-leave update from the current signed group state.
///
/// The local identity is always the actor and target. It must be a current
/// member. The owner may leave only when it is the sole member; that produces a
/// terminal zero-member state (and no owner). The event and the successor state
/// are both signed by the leaving identity.
///
/// The state carries the owner's Syna ID but not the owner's public key, so a
/// non-owner cannot fully verify the current owner signature with only these
/// arguments. This function validates the decoded state's structure and, when
/// the caller is the owner, verifies its signature. Use
/// [`leave_group_with_owner_doc`] when the owner identity document is available.
pub fn leave_group(
    identity: &Identity,
    state_bytes: &[u8],
    now_ms: u64,
) -> Result<GroupUpdate, GroupError> {
    let previous = SignedGroupState::from_bytes(state_bytes)?;
    if previous
        .membership
        .owner()
        .is_some_and(|owner| owner.syna_id == identity.syna_id())
    {
        previous.verify(&identity.signing_public())?;
    }
    leave_group_from_state(identity, &previous, now_ms)
}

/// Creates a signed self-leave update after verifying the current state against
/// the owner identity document.
///
/// This is the fully verified variant of [`leave_group`]. The owner document is
/// only used to authenticate the preceding state; the leave event and successor
/// state are still signed by the leaving member.
pub fn leave_group_with_owner_doc(
    identity: &Identity,
    state_bytes: &[u8],
    owner_doc: &IdentityDoc,
    now_ms: u64,
) -> Result<GroupUpdate, GroupError> {
    let previous = SignedGroupState::from_bytes(state_bytes)?;
    previous.verify_with_doc(owner_doc)?;
    leave_group_from_state(identity, &previous, now_ms)
}

fn leave_group_from_state(
    identity: &Identity,
    previous: &SignedGroupState,
    now_ms: u64,
) -> Result<GroupUpdate, GroupError> {
    let current = &previous.membership;
    let member = current
        .members
        .iter()
        .find(|member| member.syna_id == identity.syna_id())
        .ok_or(GroupError::NotMember)?;
    if member.role == GroupRole::Owner && current.members.len() > 1 {
        return Err(GroupError::OwnerMustTransfer);
    }
    let epoch = current.epoch.checked_add(1).ok_or(GroupError::Rollback)?;
    let revision = current
        .revision
        .checked_add(1)
        .ok_or(GroupError::Rollback)?;
    let mut event = GroupEvent::leave(
        current.group_id,
        epoch,
        revision,
        identity.syna_id(),
        current.membership_hash()?,
        now_ms,
    )?;
    event.sign(identity)?;
    let updated = current.apply_event(&event)?;
    let state = SignedGroupState::sign_leave(&updated, identity, &event)?;
    Ok(GroupUpdate { state, event })
}

/// Re-signs a verified successor group state with the new owner's key.
///
/// This is the only supported repair path. It requires a caller-trusted
/// predecessor state (`previous_state_bytes`), the successor state returned by
/// the relay, the signed transition event, and the two public keys needed to
/// authenticate them:
///
/// - `previous_owner_public` must verify the preceding owner-signed state;
/// - `transition_signer_public` must verify the leave or transfer event and the
///   successor state (the leaving member for `leave`, the outgoing owner for
///   `transfer_owner`).
///
/// The transition is checked with [`GroupUpdate::verify_leave`] or
/// [`GroupUpdate::verify_transfer`], which proves the successor membership is
/// exactly `previous + event`. The local identity must be the successor's
/// owner. Only then is the trusted membership re-signed with a no-op
/// `update_name` event at the same epoch and `revision + 1`.
///
/// This function never re-signs state from the relay alone. In particular, an
/// admin-signed first-sync state cannot be laundered into owner-signed state.
pub fn repair_owned_group_state_verified(
    identity: &Identity,
    previous_state_bytes: &[u8],
    successor_state_bytes: &[u8],
    event_bytes: &[u8],
    previous_owner_public: &[u8; ED25519_PUBLIC_LEN],
    transition_signer_public: &[u8; ED25519_PUBLIC_LEN],
    now_ms: u64,
) -> Result<GroupUpdate, GroupError> {
    let previous = SignedGroupState::from_bytes(previous_state_bytes)?;
    previous.verify(previous_owner_public)?;
    let successor = SignedGroupState::from_bytes(successor_state_bytes)?;
    let event = GroupEvent::from_bytes(event_bytes)?;
    let update = GroupUpdate {
        state: successor.clone(),
        event: event.clone(),
    };
    match event.action {
        GroupAction::Leave => update.verify_leave(&previous, transition_signer_public)?,
        GroupAction::TransferOwner => {
            update.verify_transfer(&previous, transition_signer_public)?;
        }
        _ => return Err(GroupError::InvalidAction),
    }
    let current = successor.membership;
    let owner = current.owner().ok_or(GroupError::InvalidOwner)?;
    if owner.role != GroupRole::Owner || owner.syna_id != identity.syna_id() {
        return Err(GroupError::NotOwner);
    }
    let revision = current
        .revision
        .checked_add(1)
        .ok_or(GroupError::Rollback)?;
    let mut event = GroupEvent::update_name(
        current.group_id,
        current.epoch,
        revision,
        identity.syna_id(),
        current.name.clone(),
        current.membership_hash()?,
        now_ms,
    )?;
    event.sign(identity)?;
    let updated = current.apply_event(&event)?;
    let state = updated.sign(identity)?;
    Ok(GroupUpdate { state, event })
}

/// Fail-closed compatibility stub for the former unverified repair path.
///
/// The old API re-signed relay-supplied membership bytes after only checking
/// that the decoded owner field named the caller, which let a malicious relay
/// launder admin-signed attacker state into owner-signed state. Use
/// [`repair_owned_group_state_verified`] with a trusted predecessor, the signed
/// transition event, and both signer public keys instead.
pub fn repair_owned_group_state(
    _identity: &Identity,
    _state_bytes: &[u8],
    _now_ms: u64,
) -> Result<GroupUpdate, GroupError> {
    Err(GroupError::UnverifiedRepair)
}

/// Errors returned by group state and event operations.
#[derive(Debug, Error)]
pub enum GroupError {
    /// CBOR failed.
    #[error("group CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// Cryptography failed.
    #[error("group crypto error: {0}")]
    Crypto(#[from] CryptoError),
    /// An identity document or signature operation failed.
    #[error("group identity error: {0}")]
    Identity(#[from] IdentityError),
    /// The state or event version is unsupported.
    #[error("unsupported group version")]
    UnsupportedVersion,
    /// The group name is empty, too long, or contains forbidden characters.
    #[error("invalid group name")]
    InvalidName,
    /// A state has no members.
    #[error("group has no members")]
    NoMembers,
    /// A state exceeds [`MAX_GROUP_MEMBERS`].
    #[error("group has too many members")]
    TooManyMembers,
    /// The member list is not sorted by Syna ID.
    #[error("group members are not sorted")]
    UnsortedMembers,
    /// The member list contains the same Syna ID more than once.
    #[error("group has duplicate members")]
    DuplicateMember,
    /// Exactly one owner is required.
    #[error("group must have exactly one owner")]
    InvalidOwner,
    /// A role is unknown.
    #[error("invalid group role")]
    InvalidRole,
    /// A membership state field or combination is invalid.
    #[error("invalid group membership")]
    InvalidMembership,
    /// An event field or combination is invalid.
    #[error("invalid group event")]
    InvalidEvent,
    /// An event action does not match its fields.
    #[error("invalid group event action")]
    InvalidAction,
    /// A signature did not verify.
    #[error("invalid group signature")]
    InvalidSignature,
    /// The signer is not the group owner.
    #[error("group signer is not the owner")]
    NotOwner,
    /// The actor's role does not permit this action.
    #[error("group actor role does not permit this action")]
    NotAuthorized,
    /// An admin cannot remove another admin.
    #[error("admins cannot remove another admin")]
    AdminCannotRemoveAdmin,
    /// The target already has the requested role.
    #[error("group member already has this role")]
    RoleUnchanged,
    /// The identity does not match the event actor.
    #[error("group event signer is not the actor")]
    NotActor,
    /// An add/remove target is not a member.
    #[error("unknown group member")]
    UnknownMember,
    /// An add target is already a member.
    #[error("group member already exists")]
    MemberExists,
    /// The owner cannot be removed.
    #[error("cannot remove the group owner")]
    CannotRemoveOwner,
    /// The owner must remove other members or transfer ownership before leaving.
    #[error("group owner must remove other members or transfer ownership before leaving")]
    OwnerMustTransfer,
    /// The identity is not a current group member.
    #[error("identity is not a group member")]
    NotMember,
    /// The event belongs to a different group.
    #[error("group ID mismatch")]
    GroupMismatch,
    /// The event epoch or revision is not the required next value.
    #[error("group event epoch or revision is not monotonic")]
    Rollback,
    /// The event previous hash does not match the current state.
    #[error("group previous hash mismatch")]
    PreviousHash,
    /// Group avatar fields were incomplete or invalid.
    #[error("invalid group avatar")]
    InvalidAvatar,
    /// The unverified group-state repair path was called.
    #[error("group state repair requires a verified predecessor transition")]
    UnverifiedRepair,
}

#[cfg(test)]
mod tests {
    use super::*;

    const CREATED_AT: u64 = 1_700_000_000_000;

    fn group_id() -> GroupId {
        GroupId::from_bytes([0x11; GROUP_ID_BYTES])
    }

    fn owner_member(identity: &Identity) -> GroupMember {
        GroupMember::new(identity.syna_id(), GroupRole::Owner, CREATED_AT)
    }

    fn membership(_owner: &Identity, members: Vec<GroupMember>) -> GroupMembership {
        GroupMembership::new(
            group_id(),
            "Core Team",
            0,
            members,
            CREATED_AT,
            CREATED_AT,
            0,
        )
        .expect("valid membership")
    }

    fn add_event(state: &GroupMembership, identity: &Identity, member: SynaId) -> GroupEvent {
        let mut event = GroupEvent::add(
            state.group_id,
            state.epoch + 1,
            state.revision + 1,
            identity.syna_id(),
            member,
            GroupRole::Member,
            state.membership_hash().unwrap(),
            CREATED_AT + 1,
        )
        .unwrap();
        event.sign(identity).unwrap();
        event
    }

    #[test]
    fn membership_round_trip_sorts_and_hashes() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let carol = Identity::generate().unwrap();
        let state = membership(
            &owner,
            vec![
                GroupMember::new(carol.syna_id(), GroupRole::Member, CREATED_AT),
                owner_member(&owner),
                GroupMember::new(bob.syna_id(), GroupRole::Member, CREATED_AT),
            ],
        );
        assert_eq!(state.members.len(), 3);
        assert!(
            state
                .members
                .windows(2)
                .all(|pair| pair[0].syna_id < pair[1].syna_id)
        );
        let bytes = state.to_bytes().unwrap();
        let decoded = GroupMembership::from_bytes(&bytes).unwrap();
        assert_eq!(decoded, state);
        assert_eq!(
            decoded.membership_hash().unwrap(),
            state.membership_hash().unwrap()
        );

        let mut renamed = state.clone();
        renamed.name = "Other Team".to_owned();
        assert_eq!(
            renamed.membership_hash().unwrap(),
            state.membership_hash().unwrap(),
            "the membership hash covers routing state, not the display name"
        );
    }

    #[test]
    fn membership_rejects_invalid_lists_and_names() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let duplicate = GroupMembership::new(
            group_id(),
            "Team",
            0,
            vec![
                owner_member(&owner),
                GroupMember::new(owner.syna_id(), GroupRole::Member, CREATED_AT),
                GroupMember::new(bob.syna_id(), GroupRole::Member, CREATED_AT),
            ],
            CREATED_AT,
            CREATED_AT,
            0,
        );
        assert!(matches!(duplicate, Err(GroupError::DuplicateMember)));

        let two_owners = GroupMembership::new(
            group_id(),
            "Team",
            0,
            vec![
                owner_member(&owner),
                GroupMember::new(bob.syna_id(), GroupRole::Owner, CREATED_AT),
            ],
            CREATED_AT,
            CREATED_AT,
            0,
        );
        assert!(matches!(two_owners, Err(GroupError::InvalidOwner)));

        let no_owner = GroupMembership::new(
            group_id(),
            "Team",
            0,
            vec![GroupMember::new(
                bob.syna_id(),
                GroupRole::Member,
                CREATED_AT,
            )],
            CREATED_AT,
            CREATED_AT,
            0,
        );
        assert!(matches!(no_owner, Err(GroupError::InvalidOwner)));

        assert!(validate_group_name("").is_err());
        assert!(validate_group_name(&"a".repeat(MAX_GROUP_NAME_SCALARS + 1)).is_err());
        assert!(validate_group_name("bad\nname").is_err());
        assert!(validate_group_name("Good name").is_ok());

        let mut members = vec![owner_member(&owner)];
        for index in 0..MAX_GROUP_MEMBERS {
            members.push(GroupMember::new(
                SynaId::from_bytes([(index & 0xff) as u8; GROUP_ID_BYTES]),
                GroupRole::Member,
                CREATED_AT,
            ));
        }
        assert!(matches!(
            GroupMembership::new(group_id(), "Team", 0, members, CREATED_AT, CREATED_AT, 0),
            Err(GroupError::TooManyMembers)
        ));
    }

    #[test]
    fn membership_signature_verifies_and_tamper_fails() {
        let owner = Identity::generate().unwrap();
        let other = Identity::generate().unwrap();
        let state = membership(&owner, vec![owner_member(&owner)]);
        let signed = state.sign(&owner).unwrap();
        signed.verify(&owner.signing_public()).unwrap();
        assert!(matches!(state.sign(&other), Err(GroupError::NotOwner)));

        let mut tampered = signed.clone();
        tampered.membership.name = "Mallory".to_owned();
        assert!(matches!(
            tampered.verify(&owner.signing_public()),
            Err(GroupError::InvalidSignature)
        ));

        let mut bad_signature = signed;
        bad_signature.signature[0] ^= 1;
        assert!(matches!(
            bad_signature.verify(&owner.signing_public()),
            Err(GroupError::InvalidSignature)
        ));
    }

    #[test]
    fn event_round_trip_sign_verify_and_tamper() {
        let owner = Identity::generate().unwrap();
        let mut event =
            GroupEvent::create(group_id(), "Core Team", owner.syna_id(), CREATED_AT).unwrap();
        event.sign(&owner).unwrap();
        event.verify(&owner.signing_public()).unwrap();
        let bytes = event.to_bytes().unwrap();
        assert_eq!(GroupEvent::from_bytes(&bytes).unwrap(), event);

        let mut tampered = event.clone();
        tampered.name = Some("Mallory".to_owned());
        assert!(matches!(
            tampered.verify(&owner.signing_public()),
            Err(GroupError::InvalidSignature)
        ));

        let other = Identity::generate().unwrap();
        assert!(matches!(
            event.verify(&other.signing_public()),
            Err(GroupError::InvalidSignature)
        ));
    }

    #[test]
    fn event_chain_adds_removes_and_renames() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let mut create =
            GroupEvent::create(group_id(), "Core Team", owner.syna_id(), CREATED_AT).unwrap();
        create.sign(&owner).unwrap();
        let mut state = GroupMembership::from_create(&create).unwrap();
        assert_eq!(state.members.len(), 1);
        assert!(state.has_member(owner.syna_id()));

        let add = add_event(&state, &owner, bob.syna_id());
        state = state
            .verify_and_apply_event(&add, &owner.signing_public())
            .unwrap();
        assert_eq!(state.epoch, 1);
        assert_eq!(state.revision, 1);
        assert_eq!(state.role_of(bob.syna_id()), Some(GroupRole::Member));
        assert_eq!(state.members.len(), 2);

        let mut remove = GroupEvent::remove(
            state.group_id,
            state.epoch + 1,
            state.revision + 1,
            owner.syna_id(),
            bob.syna_id(),
            state.membership_hash().unwrap(),
            CREATED_AT + 2,
        )
        .unwrap();
        remove.sign(&owner).unwrap();
        state = state
            .verify_and_apply_event(&remove, &owner.signing_public())
            .unwrap();
        assert!(!state.has_member(bob.syna_id()));

        let mut rename = GroupEvent::update_name(
            state.group_id,
            state.epoch,
            state.revision + 1,
            owner.syna_id(),
            "Renamed",
            state.membership_hash().unwrap(),
            CREATED_AT + 3,
        )
        .unwrap();
        rename.sign(&owner).unwrap();
        let before_hash = state.membership_hash().unwrap();
        state = state
            .verify_and_apply_event(&rename, &owner.signing_public())
            .unwrap();
        assert_eq!(state.name, "Renamed");
        assert_eq!(state.epoch, 2, "renaming does not change the epoch");
        assert_ne!(
            state.membership_hash().unwrap(),
            before_hash,
            "the revision is part of the membership hash"
        );

        let stale = GroupEvent::add(
            state.group_id,
            state.epoch + 1,
            state.revision + 1,
            owner.syna_id(),
            bob.syna_id(),
            GroupRole::Member,
            [0xAA; 32],
            CREATED_AT + 4,
        )
        .unwrap();
        assert!(matches!(
            state.apply_event(&stale),
            Err(GroupError::PreviousHash)
        ));
    }

    #[test]
    fn non_owner_and_duplicate_events_are_rejected() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let state = membership(&owner, vec![owner_member(&owner)]);

        let event = add_event(&state, &bob, bob.syna_id());
        assert!(event.verify(&bob.signing_public()).is_ok());
        assert!(matches!(
            state.verify_and_apply_event(&event, &bob.signing_public()),
            Err(GroupError::NotMember)
        ));
        assert!(matches!(
            state.verify_and_apply_event(&event, &owner.signing_public()),
            Err(GroupError::InvalidSignature)
        ));

        let add = add_event(&state, &owner, bob.syna_id());
        let state = state
            .verify_and_apply_event(&add, &owner.signing_public())
            .unwrap();
        let duplicate = add_event(&state, &owner, bob.syna_id());
        assert!(matches!(
            state.verify_and_apply_event(&duplicate, &owner.signing_public()),
            Err(GroupError::MemberExists)
        ));

        let mut remove_owner = GroupEvent::remove(
            state.group_id,
            state.epoch + 1,
            state.revision + 1,
            owner.syna_id(),
            owner.syna_id(),
            state.membership_hash().unwrap(),
            CREATED_AT + 2,
        )
        .unwrap();
        remove_owner.sign(&owner).unwrap();
        assert!(matches!(
            state.verify_and_apply_event(&remove_owner, &owner.signing_public()),
            Err(GroupError::CannotRemoveOwner)
        ));
    }

    #[test]
    fn avatar_state_round_trip_and_preservation() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let mut state = membership(&owner, vec![owner_member(&owner)]);
        let avatar = AvatarRef {
            id: [0x42; 16],
            hash: [0x77; 32],
        };
        state.avatar = Some(avatar);
        let bytes = state.to_bytes().unwrap();
        assert_eq!(GroupMembership::from_bytes(&bytes).unwrap(), state);

        let mut legacy = state.clone();
        legacy.avatar = None;
        let legacy_value = legacy.to_value().unwrap();
        assert!(cbor::get(&legacy_value, 9).is_none());
        assert!(cbor::get(&legacy_value, 10).is_none());

        let mut event = GroupEvent::update_avatar(
            state.group_id,
            state.epoch,
            state.revision + 1,
            owner.syna_id(),
            Some(AvatarRef {
                id: [0x43; 16],
                hash: [0x78; 32],
            }),
            state.membership_hash().unwrap(),
            CREATED_AT + 1,
        )
        .unwrap();
        event.sign(&owner).unwrap();
        let updated = state
            .verify_and_apply_event(&event, &owner.signing_public())
            .unwrap();
        assert_eq!(updated.avatar.unwrap().id, [0x43; 16]);
        assert_eq!(updated.name, state.name);
        assert_eq!(updated.members, state.members);

        let add = add_event(&updated, &owner, bob.syna_id());
        let added = updated
            .verify_and_apply_event(&add, &owner.signing_public())
            .unwrap();
        assert_eq!(added.avatar.unwrap().id, [0x43; 16]);

        let mut clear = GroupEvent::update_avatar(
            added.group_id,
            added.epoch,
            added.revision + 1,
            owner.syna_id(),
            None,
            added.membership_hash().unwrap(),
            CREATED_AT + 2,
        )
        .unwrap();
        clear.sign(&owner).unwrap();
        let cleared = added
            .verify_and_apply_event(&clear, &owner.signing_public())
            .unwrap();
        assert!(cleared.avatar.is_none());

        let mut tampered = event.clone();
        tampered.avatar = Some(AvatarRef {
            id: [0x44; 16],
            hash: [0x79; 32],
        });
        assert!(matches!(
            state.verify_and_apply_event(&tampered, &owner.signing_public()),
            Err(GroupError::InvalidSignature)
        ));
    }

    #[test]
    fn avatar_fields_must_be_paired_and_actions_reject_avatar() {
        let owner = Identity::generate().unwrap();
        let state = membership(&owner, vec![owner_member(&owner)]);
        let mut value = state.to_value().unwrap();
        let entries = value.as_map_mut().unwrap();
        entries.push((
            Value::Integer(ciborium::value::Integer::from(9)),
            cbor::bytes(&[1_u8; 16]),
        ));
        assert!(GroupMembership::from_value(&value).is_err());

        let mut name_event = GroupEvent::update_name(
            state.group_id,
            state.epoch,
            state.revision + 1,
            owner.syna_id(),
            "New",
            state.membership_hash().unwrap(),
            CREATED_AT + 1,
        )
        .unwrap();
        name_event.avatar = Some(AvatarRef {
            id: [1; 16],
            hash: [2; 32],
        });
        assert!(matches!(
            name_event.validate(),
            Err(GroupError::InvalidAction)
        ));

        let mut create =
            GroupEvent::create(group_id(), "Core Team", owner.syna_id(), CREATED_AT).unwrap();
        create.avatar = Some(AvatarRef {
            id: [1; 16],
            hash: [2; 32],
        });
        assert!(matches!(create.validate(), Err(GroupError::InvalidAction)));
    }

    #[test]
    fn event_validation_rejects_wrong_field_combinations() {
        let owner = Identity::generate().unwrap();
        let event =
            GroupEvent::create(group_id(), "Core Team", owner.syna_id(), CREATED_AT).unwrap();
        assert!(event.validate().is_ok());

        let mut bad_create = event.clone();
        bad_create.previous_hash = [1_u8; 32];
        assert!(matches!(
            bad_create.validate(),
            Err(GroupError::InvalidAction)
        ));

        let mut bad_add = GroupEvent::add(
            group_id(),
            1,
            1,
            owner.syna_id(),
            owner.syna_id(),
            GroupRole::Member,
            [7_u8; 32],
            CREATED_AT,
        )
        .unwrap();
        bad_add.name = Some("unexpected".to_owned());
        assert!(matches!(bad_add.validate(), Err(GroupError::InvalidAction)));
    }

    #[test]
    fn historical_event_info_verifies_and_exposes_metadata() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let mut create =
            GroupEvent::create(group_id(), "Core Team", owner.syna_id(), CREATED_AT).unwrap();
        create.sign(&owner).unwrap();
        let info = GroupEventInfo::verify(
            1,
            group_id(),
            &create.to_bytes().unwrap(),
            owner.syna_id(),
            &owner.signing_public(),
        )
        .unwrap();
        assert_eq!(info.event_seq, 1);
        assert_eq!(info.group_id, group_id());
        assert_eq!(info.action, GroupAction::Create);
        assert_eq!(info.action.as_str(), "create");
        assert_eq!(info.actor, owner.syna_id());
        assert_eq!(info.member, Some(owner.syna_id()));
        assert_eq!(info.role, Some(GroupRole::Owner));
        assert_eq!(info.name.as_deref(), Some("Core Team"));
        assert!(!info.has_avatar);
        assert_eq!(info.previous_hash, ZERO_HASH);
        assert_eq!(info.timestamp, CREATED_AT);

        let state = GroupMembership::from_create(&create).unwrap();
        let add = add_event(&state, &owner, bob.syna_id());
        let info = GroupEventInfo::verify(
            2,
            group_id(),
            &add.to_bytes().unwrap(),
            owner.syna_id(),
            &owner.signing_public(),
        )
        .unwrap();
        assert_eq!(info.action, GroupAction::Add);
        assert_eq!(info.member, Some(bob.syna_id()));
        assert_eq!(info.role, Some(GroupRole::Member));
    }

    #[test]
    fn historical_event_info_rejects_tampered_or_mismatched_events() {
        let owner = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let mut create =
            GroupEvent::create(group_id(), "Core Team", owner.syna_id(), CREATED_AT).unwrap();
        create.sign(&owner).unwrap();

        let mut tampered = create.clone();
        tampered.name = Some("Mallory".to_owned());
        assert!(matches!(
            GroupEventInfo::verify(
                1,
                group_id(),
                &tampered.to_bytes().unwrap(),
                owner.syna_id(),
                &owner.signing_public(),
            ),
            Err(GroupError::InvalidSignature)
        ));

        let mut bad_signature = create.clone();
        bad_signature.signature[0] ^= 1;
        assert!(matches!(
            GroupEventInfo::verify(
                1,
                group_id(),
                &bad_signature.to_bytes().unwrap(),
                owner.syna_id(),
                &owner.signing_public(),
            ),
            Err(GroupError::InvalidSignature)
        ));

        // The server's actor label must equal the ID derived from the public
        // key, and both must match the signed actor.
        assert!(matches!(
            GroupEventInfo::verify(
                1,
                group_id(),
                &create.to_bytes().unwrap(),
                owner.syna_id(),
                &bob.signing_public(),
            ),
            Err(GroupError::InvalidSignature)
        ));
        assert!(matches!(
            GroupEventInfo::verify(
                1,
                group_id(),
                &create.to_bytes().unwrap(),
                bob.syna_id(),
                &owner.signing_public(),
            ),
            Err(GroupError::InvalidSignature)
        ));

        // Wrong group binding and non-monotonic server sequence are rejected.
        assert!(matches!(
            GroupEventInfo::verify(
                1,
                GroupId::from_bytes([0x22; GROUP_ID_BYTES]),
                &create.to_bytes().unwrap(),
                owner.syna_id(),
                &owner.signing_public(),
            ),
            Err(GroupError::GroupMismatch)
        ));
        assert!(matches!(
            GroupEventInfo::verify(
                0,
                group_id(),
                &create.to_bytes().unwrap(),
                owner.syna_id(),
                &owner.signing_public(),
            ),
            Err(GroupError::InvalidEvent)
        ));
    }

    #[test]
    fn historical_event_info_rejects_malformed_fields() {
        let owner = Identity::generate().unwrap();
        let mut create =
            GroupEvent::create(group_id(), "Core Team", owner.syna_id(), CREATED_AT).unwrap();
        create.sign(&owner).unwrap();
        let value = create.to_value().unwrap();

        let mut wrong_version = value.clone();
        replace_event_field(&mut wrong_version, 1, cbor::uint(2));
        let bytes = cbor::encode(&wrong_version).unwrap();
        assert!(matches!(
            GroupEventInfo::verify(
                1,
                group_id(),
                &bytes,
                owner.syna_id(),
                &owner.signing_public(),
            ),
            Err(GroupError::UnsupportedVersion)
        ));

        let mut missing_hash = value.clone();
        remove_event_field(&mut missing_hash, 10);
        let bytes = cbor::encode(&missing_hash).unwrap();
        assert!(matches!(
            GroupEventInfo::verify(
                1,
                group_id(),
                &bytes,
                owner.syna_id(),
                &owner.signing_public(),
            ),
            Err(GroupError::InvalidEvent)
        ));

        let mut missing_name = value;
        replace_event_field(&mut missing_name, 9, Value::Null);
        let bytes = cbor::encode(&missing_name).unwrap();
        assert!(matches!(
            GroupEventInfo::verify(
                1,
                group_id(),
                &bytes,
                owner.syna_id(),
                &owner.signing_public(),
            ),
            Err(GroupError::InvalidAction)
        ));

        assert!(
            GroupEventInfo::verify(
                1,
                group_id(),
                b"not cbor",
                owner.syna_id(),
                &owner.signing_public(),
            )
            .is_err()
        );
    }

    #[test]
    fn event_rejects_unknown_keys_and_reencodes_current_fields() {
        let owner = Identity::generate().unwrap();
        let event = GroupEvent::create(group_id(), "Strict", owner.syna_id(), CREATED_AT).unwrap();
        let bytes = event.to_bytes().expect("event bytes");
        let decoded = GroupEvent::from_bytes(&bytes).expect("decode");
        assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);

        let mut value = cbor::decode(&bytes).unwrap();
        let entries = value.as_map_mut().expect("event map");
        entries.push((Value::Integer(15.into()), cbor::uint(1)));
        let bytes = cbor::encode(&value).unwrap();
        assert!(matches!(
            GroupEvent::from_bytes(&bytes),
            Err(GroupError::InvalidEvent)
        ));

        let mut value = cbor::decode(&event.to_bytes().unwrap()).unwrap();
        replace_event_field(&mut value, 1, cbor::uint(GROUP_EVENT_VERSION + 1));
        let entries = value.as_map_mut().expect("event map");
        entries.push((Value::Integer(15.into()), cbor::uint(1)));
        let bytes = cbor::encode(&value).unwrap();
        assert!(matches!(
            GroupEvent::from_bytes(&bytes),
            Err(GroupError::UnsupportedVersion)
        ));
    }

    fn replace_event_field(value: &mut Value, key: u64, replacement: Value) {
        let entries = value.as_map_mut().expect("event map");
        let key = Value::Integer(ciborium::value::Integer::from(key));
        let entry = entries
            .iter_mut()
            .find(|(candidate, _)| candidate == &key)
            .expect("event field");
        entry.1 = replacement;
    }

    fn remove_event_field(value: &mut Value, key: u64) {
        let entries = value.as_map_mut().expect("event map");
        let key = Value::Integer(ciborium::value::Integer::from(key));
        entries.retain(|(candidate, _)| candidate != &key);
    }
}
