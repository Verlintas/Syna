//! Pinned peer identity documents and continuity checks (PRO-06).
//!
//! A Syna ID commits to one Ed25519 signing key and v1 has no key rotation, so
//! a valid document with different key material for the same ID is an attack,
//! never a key update. A relay can still serve two *validly signed* documents
//! for one ID (an equivocation or a rollback), and a profile update is also a
//! new signed document. This module keeps the last accepted document and tells
//! the caller which of those cases it is looking at.
//!
//! The check is deliberately local and client-side. It does not replace the
//! out-of-band safety number and it cannot detect a relay that shows every
//! client the same self-consistent document. See
//! `docs/security/key-transparency.md` for the MET-11 decision and the residual
//! split-view risk.
//!
//! # Integration
//!
//! Store one [`PinnedIdentity`] per contact next to the verified document:
//!
//! 1. On first sight, verify the fetched document and call
//!    [`PinnedIdentity::pin`] (or [`PinnedIdentity::new`] with the negotiated
//!    [`PqSignatureState`]).
//! 2. On every later fetch or prekey-bundle update, call
//!    [`PinnedIdentity::advance`]. `Unchanged` and `ProfileUpdated`/`PqUpgraded`
//!    may be accepted; every error must fail closed and surface a warning.
//! 3. Compute the safety number with
//!    [`crate::safety::safety_number_for_documents`] and compare it out of
//!    band. It is identical for v1 and v2 documents of the same identity.

use crate::SynaId;
use crate::crypto::HASH_LEN;
use crate::identity::{IdentityDoc, IdentityError};
use crate::pq_sig::PqSignatureState;
use thiserror::Error;

/// What a continuity check found.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PinOutcome {
    /// The exact document bytes that were already pinned.
    Unchanged,
    /// The same identity keys with a newer `profile_version`.
    ProfileUpdated,
    /// The same identity keys and profile metadata, now carrying ML-DSA-65.
    PqUpgraded,
}

/// A peer identity document that has been verified and pinned.
///
/// The type holds only public identity data. It deliberately does not
/// implement `Serialize`; callers store it in their own contact record.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PinnedIdentity {
    document: IdentityDoc,
    document_hash: [u8; HASH_LEN],
    pq_state: PqSignatureState,
}

impl PinnedIdentity {
    /// Verifies and pins a document in compatibility mode.
    ///
    /// Use [`PinnedIdentity::new`] when the peer negotiated the `pq-signatures`
    /// capability so a v1 document is rejected from the first sight.
    pub fn pin(document: &IdentityDoc) -> Result<Self, IdentityPinError> {
        Self::new(document, PqSignatureState::compatibility())
    }

    /// Verifies and pins a document with the peer's sticky PQ state.
    pub fn new(document: &IdentityDoc, state: PqSignatureState) -> Result<Self, IdentityPinError> {
        let next_state = document.verify_with_state(state)?;
        let document_hash = hash_document(document)?;
        Ok(Self {
            document: document.clone(),
            document_hash,
            pq_state: next_state,
        })
    }

    /// Returns the pinned document.
    #[must_use]
    pub fn document(&self) -> &IdentityDoc {
        &self.document
    }

    /// Returns `SHA-256(canonical signed document bytes)`.
    #[must_use]
    pub fn document_hash(&self) -> &[u8; HASH_LEN] {
        &self.document_hash
    }

    /// Returns the Syna ID the document was verified for.
    #[must_use]
    pub fn syna_id(&self) -> SynaId {
        self.document.syna_id()
    }

    /// Returns the pinned profile version.
    #[must_use]
    pub fn profile_version(&self) -> u64 {
        self.document.profile_version
    }

    /// Returns the sticky PQ state after the pinned document.
    #[must_use]
    pub fn pq_state(&self) -> PqSignatureState {
        self.pq_state
    }

    /// Checks a document against the pin without changing it.
    ///
    /// Returns [`IdentityPinError::IdentityChanged`] when the signing or DH key
    /// differs, [`IdentityPinError::Equivocation`] when two different valid
    /// documents claim the same profile version, and
    /// [`IdentityPinError::Rollback`] when the document is older. Any
    /// verification or downgrade failure is surfaced as
    /// [`IdentityPinError::Verify`].
    pub fn check(&self, document: &IdentityDoc) -> Result<PinOutcome, IdentityPinError> {
        self.evaluate(document).map(|(outcome, _)| outcome)
    }

    /// Checks a document and adopts it when it is a legitimate successor.
    ///
    /// `Unchanged` is a no-op. `ProfileUpdated` and `PqUpgraded` replace the
    /// pinned document and advance the sticky PQ state. Every error leaves the
    /// pin untouched, so a failed check can be retried or surfaced to the user.
    pub fn advance(&mut self, document: &IdentityDoc) -> Result<PinOutcome, IdentityPinError> {
        let (outcome, next_state) = self.evaluate(document)?;
        if outcome == PinOutcome::Unchanged {
            return Ok(outcome);
        }
        self.document = document.clone();
        self.document_hash = hash_document(document)?;
        self.pq_state = next_state;
        Ok(outcome)
    }

    fn evaluate(
        &self,
        document: &IdentityDoc,
    ) -> Result<(PinOutcome, PqSignatureState), IdentityPinError> {
        let next_state = document.verify_with_state(self.pq_state)?;

        if document.syna_id() != self.syna_id() {
            return Err(IdentityPinError::DifferentIdentity);
        }
        if document.signing_public != self.document.signing_public
            || document.dh_public != self.document.dh_public
        {
            return Err(IdentityPinError::IdentityChanged);
        }
        match (self.document.pq_public_key(), document.pq_public_key()) {
            (Some(pinned), Some(current)) if pinned != current => {
                return Err(IdentityPinError::IdentityChanged);
            }
            // The sticky state rejects v1 after v2 before this point; the arm
            // keeps the comparison total if the state is ever bypassed.
            (Some(_), None) => return Err(IdentityPinError::Verify(IdentityError::Downgrade)),
            (None, _) | (Some(_), Some(_)) => {}
        }

        if hash_document(document)? == self.document_hash {
            return Ok((PinOutcome::Unchanged, next_state));
        }
        if document.profile_version < self.document.profile_version {
            return Err(IdentityPinError::Rollback);
        }
        if document.profile_version > self.document.profile_version {
            return Ok((PinOutcome::ProfileUpdated, next_state));
        }

        // Same profile version but different signed bytes. The only legitimate
        // case is a v1 document gaining its ML-DSA-65 half without changing any
        // profile metadata.
        let pq_upgrade =
            self.document.pq_public_key().is_none() && document.pq_public_key().is_some();
        if pq_upgrade && same_profile_metadata(&self.document, document) {
            return Ok((PinOutcome::PqUpgraded, next_state));
        }
        Err(IdentityPinError::Equivocation)
    }
}

fn hash_document(document: &IdentityDoc) -> Result<[u8; HASH_LEN], IdentityPinError> {
    Ok(crate::crypto::sha256(&document.to_bytes()?))
}

fn same_profile_metadata(pinned: &IdentityDoc, current: &IdentityDoc) -> bool {
    pinned.device_id == current.device_id
        && pinned.display_name == current.display_name
        && pinned.avatar == current.avatar
        && pinned.profile_version == current.profile_version
        && pinned.created_at == current.created_at
}

/// Errors returned by identity continuity checks.
#[derive(Debug, Error)]
pub enum IdentityPinError {
    /// The document did not decode, verify, or pass the sticky PQ state.
    #[error("identity document verification failed: {0}")]
    Verify(#[from] IdentityError),
    /// The document is for a different Syna ID than the pinned one.
    #[error("identity document is for a different Syna ID")]
    DifferentIdentity,
    /// The signing or DH key changed for the same Syna ID.
    #[error("identity key material changed for the same Syna ID")]
    IdentityChanged,
    /// Two different valid documents claim the same profile version.
    #[error("two different valid identity documents claim the same profile version")]
    Equivocation,
    /// The document is older than the pinned profile version.
    #[error("identity document rolled back to an older profile version")]
    Rollback,
}
