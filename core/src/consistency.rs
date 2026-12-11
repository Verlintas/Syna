//! Signed consistency checkpoints for group state (MET-01).
//!
//! A relay can serve two clients different versions of the same group history
//! ("split view") or silently drop a removal. The membership chain already
//! detects a fork *within* one client, but a client cannot notice that another
//! member sees a different chain unless the two compare a value that commits to
//! it.
//!
//! A [`GroupCheckpoint`] is that value: the group id, the epoch and revision,
//! and the hash of the latest signed membership event. It can be signed with
//! [`GroupCheckpoint::sign`] and verified with
//! [`GroupCheckpoint::verify`], so a peer can prove what it observed without
//! revealing the membership log itself.
//!
//! # What this proves, and what it does not
//!
//! Comparing two checkpoints detects that two parties saw different history. It
//! cannot detect a relay that lies consistently to every client, and it cannot
//! work without a second party: a lone client has nothing to compare against.
//! Peer exchange of checkpoints is the remaining integration step; this module
//! only defines and signs the value.

use crate::cbor::{self, CborError};
use crate::crypto::{self, ED25519_SIGNATURE_LEN};
use crate::group::{GroupError, GroupId};
use crate::identity::Identity;
use crate::{SynaId, hex};
use ciborium::value::Value;
use thiserror::Error;

/// Version of the checkpoint wire format.
pub const CHECKPOINT_VERSION: u64 = 1;
/// Maximum canonical checkpoint document size carried in a control message.
///
/// A checkpoint is a fixed-shape map well below this bound; the limit keeps a
/// hostile peer from turning a control body into an allocation primitive.
pub const MAX_CHECKPOINT_BYTES: usize = 256;
/// Conservative rollout gate for peer checkpoint exchange.
///
/// Old clients decode an unknown message kind as
/// [`crate::message_body::MessageBodyError::UnsupportedKind`] and drop the
/// control body instead of displaying it, so the exchange is additive. A
/// deployment still only emits checkpoints for MLS-enabled groups, where every
/// member must run a build that understands MLS; this flag lets an operator
/// turn the exchange off without a wire-format change.
pub const PEER_CHECKPOINT_EXCHANGE_ENABLED: bool = true;
/// Domain label for the checkpoint hash and signature.
const CHECKPOINT_LABEL: &str = "group-checkpoint";
const CHECKPOINT_KEYS: &[u64] = &[1, 2, 3, 4, 5];

/// One party's observed group state.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupCheckpoint {
    /// Group the checkpoint describes.
    pub group_id: GroupId,
    /// Membership epoch after the latest event.
    pub epoch: u64,
    /// Membership revision after the latest event.
    pub revision: u64,
    /// Hash of the latest signed membership event.
    pub event_hash: [u8; 32],
}

/// How two checkpoints relate.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CheckpointVerdict {
    /// Same epoch, revision, and event hash.
    Match,
    /// One side is behind but the shared history is consistent so far.
    Behind,
    /// The checkpoints disagree about history that both claim to have.
    Diverged,
}

/// Errors returned by checkpoint encoding, signing, or verification.
#[derive(Debug, Error)]
pub enum CheckpointError {
    /// CBOR failed.
    #[error("checkpoint CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// The version is unsupported.
    #[error("unsupported checkpoint version")]
    UnsupportedVersion,
    /// A field was missing or malformed.
    #[error("malformed checkpoint")]
    Malformed,
    /// The signature did not verify.
    #[error("checkpoint signature does not verify")]
    InvalidSignature,
    /// The signing identity is not the checkpoint's group member.
    #[error("checkpoint signer does not match the claimed identity")]
    WrongSigner,
}

impl GroupCheckpoint {
    /// Builds a checkpoint from already-verified group state.
    #[must_use]
    pub const fn new(group_id: GroupId, epoch: u64, revision: u64, event_hash: [u8; 32]) -> Self {
        Self {
            group_id,
            epoch,
            revision,
            event_hash,
        }
    }

    fn to_value(&self) -> Result<Value, CheckpointError> {
        Ok(cbor::map(vec![
            (1, cbor::uint(CHECKPOINT_VERSION)),
            (2, cbor::bytes(self.group_id.as_bytes())),
            (3, cbor::uint(self.epoch)),
            (4, cbor::uint(self.revision)),
            (5, cbor::bytes(&self.event_hash)),
        ])?)
    }

    /// Encodes the checkpoint as canonical CBOR.
    pub fn to_bytes(&self) -> Result<Vec<u8>, CheckpointError> {
        let bytes = cbor::encode(&self.to_value()?)?;
        if bytes.len() > MAX_CHECKPOINT_BYTES {
            return Err(CheckpointError::Malformed);
        }
        Ok(bytes)
    }

    /// Decodes a checkpoint from canonical CBOR.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, CheckpointError> {
        if bytes.len() > MAX_CHECKPOINT_BYTES {
            return Err(CheckpointError::Malformed);
        }
        let value = cbor::decode(bytes)?;
        if cbor::require_uint(&value, 1)? != CHECKPOINT_VERSION {
            return Err(CheckpointError::UnsupportedVersion);
        }
        cbor::require_allowed_keys(&value, CHECKPOINT_KEYS)?;
        let group_id = GroupId::from_bytes(
            cbor::require_bytes(&value, 2)?
                .try_into()
                .map_err(|_| CheckpointError::Malformed)?,
        );
        let epoch = cbor::require_uint(&value, 3)?;
        let revision = cbor::require_uint(&value, 4)?;
        let event_hash = cbor::require_bytes(&value, 5)?
            .try_into()
            .map_err(|_| CheckpointError::Malformed)?;
        Ok(Self {
            group_id,
            epoch,
            revision,
            event_hash,
        })
    }

    /// Returns a stable digest of the checkpoint value.
    ///
    /// Use this instead of the raw encoding when a caller only needs to compare
    /// or log the checkpoint without carrying the full document.
    pub fn digest(&self) -> Result<[u8; 32], CheckpointError> {
        Ok(crypto::hash_labeled(CHECKPOINT_LABEL, &self.to_bytes()?))
    }

    /// Returns the signing transcript.
    fn signing_bytes(&self) -> Result<Vec<u8>, CheckpointError> {
        Ok(crypto::domain_separator(
            CHECKPOINT_LABEL,
            &self.to_bytes()?,
        ))
    }

    /// Signs the checkpoint, binding it to the signing identity's Syna ID.
    ///
    /// Returns the signer's ID next to the signature so a verifier can fetch the
    /// right identity document.
    pub fn sign(
        &self,
        identity: &Identity,
    ) -> Result<([u8; ED25519_SIGNATURE_LEN], SynaId), CheckpointError> {
        let signature = identity.sign_domain(CHECKPOINT_LABEL, &self.to_bytes()?);
        Ok((signature, identity.syna_id()))
    }

    /// Verifies a signature over this checkpoint.
    pub fn verify(
        &self,
        signing_public: &[u8; crypto::ED25519_PUBLIC_LEN],
        signature: &[u8; ED25519_SIGNATURE_LEN],
    ) -> Result<(), CheckpointError> {
        crypto::verify_ed25519(signing_public, &self.signing_bytes()?, signature)
            .map_err(|_| CheckpointError::InvalidSignature)
    }

    /// Returns the hex form a relay sends in a group summary.
    #[must_use]
    pub fn event_hash_hex(&self) -> String {
        hex::encode(&self.event_hash)
    }

    /// Compares this checkpoint with a peer's or relay's checkpoint.
    ///
    /// Two checkpoints for the same epoch and revision must agree on the event
    /// hash; if they do not, the two parties saw different history. When the
    /// epochs differ, the older side is `Behind` only if the newer side's
    /// history extends the shared prefix — which this function cannot check
    /// from the checkpoints alone, so it reports `Behind` and leaves the
    /// prefix comparison to the event-log walk.
    #[must_use]
    pub fn compare(&self, other: &Self) -> CheckpointVerdict {
        if self.group_id != other.group_id {
            return CheckpointVerdict::Diverged;
        }
        if self.epoch == other.epoch && self.revision == other.revision {
            return if self.event_hash == other.event_hash {
                CheckpointVerdict::Match
            } else {
                CheckpointVerdict::Diverged
            };
        }
        CheckpointVerdict::Behind
    }
}

impl From<CheckpointError> for GroupError {
    fn from(_error: CheckpointError) -> Self {
        GroupError::InvalidMembership
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn checkpoint(epoch: u64, revision: u64, hash_byte: u8) -> GroupCheckpoint {
        GroupCheckpoint::new(
            GroupId::from_bytes([7_u8; 16]),
            epoch,
            revision,
            [hash_byte; 32],
        )
    }

    #[test]
    fn round_trips_and_rejects_tampering() {
        let original = checkpoint(4, 2, 0xAA);
        let bytes = original.to_bytes().unwrap();
        assert_eq!(GroupCheckpoint::from_bytes(&bytes).unwrap(), original);

        // Tamper with the event hash while keeping epoch and revision, which is
        // the split-view case: two parties claim the same epoch but disagree
        // about the event that produced it.
        let mut value = cbor::decode(&bytes).unwrap();
        if let Value::Map(entries) = &mut value {
            let entry = entries
                .iter_mut()
                .find(|(key, _)| cbor::integer(key) == Some(5))
                .expect("event hash field");
            entry.1 = cbor::bytes(&[0xEE_u8; 32]);
        }
        let tampered = cbor::encode(&value).unwrap();
        let decoded = GroupCheckpoint::from_bytes(&tampered).unwrap();
        assert_ne!(decoded, original);
        assert_eq!(original.compare(&decoded), CheckpointVerdict::Diverged);
    }

    #[test]
    fn same_epoch_and_hash_match() {
        assert_eq!(
            checkpoint(3, 1, 0x11).compare(&checkpoint(3, 1, 0x11)),
            CheckpointVerdict::Match
        );
    }

    #[test]
    fn same_epoch_with_different_hash_diverges() {
        assert_eq!(
            checkpoint(3, 1, 0x11).compare(&checkpoint(3, 1, 0x22)),
            CheckpointVerdict::Diverged
        );
    }

    #[test]
    fn a_different_group_always_diverges() {
        let mut other = checkpoint(3, 1, 0x11);
        other.group_id = GroupId::from_bytes([8_u8; 16]);
        assert_eq!(
            checkpoint(3, 1, 0x11).compare(&other),
            CheckpointVerdict::Diverged
        );
    }

    #[test]
    fn different_epochs_report_behind() {
        assert_eq!(
            checkpoint(3, 1, 0x11).compare(&checkpoint(4, 1, 0x11)),
            CheckpointVerdict::Behind
        );
        assert_eq!(
            checkpoint(5, 2, 0x11).compare(&checkpoint(4, 1, 0x11)),
            CheckpointVerdict::Behind
        );
    }

    #[test]
    fn signatures_bind_the_checkpoint_and_the_signer() {
        let identity = Identity::generate().unwrap();
        let checkpoint = checkpoint(2, 1, 0x55);
        let (signature, signer) = checkpoint.sign(&identity).unwrap();
        assert_eq!(signer, identity.syna_id());
        checkpoint
            .verify(&identity.signing_public(), &signature)
            .unwrap();

        // A different checkpoint under the same signature must fail.
        let mut other = checkpoint.clone();
        other.revision = 3;
        assert!(matches!(
            other.verify(&identity.signing_public(), &signature),
            Err(CheckpointError::InvalidSignature)
        ));
    }

    #[test]
    fn digest_is_stable_across_encodings() {
        let checkpoint = checkpoint(2, 1, 0x55);
        let via_bytes = checkpoint.digest().unwrap();
        let decoded = GroupCheckpoint::from_bytes(&checkpoint.to_bytes().unwrap()).unwrap();
        assert_eq!(decoded.digest().unwrap(), via_bytes);
    }
}
