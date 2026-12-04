//! Canonical transcript for `DELETE /v1/identity`.
//!
//! Account deletion is destructive, so a bearer token alone is not enough: the
//! client must sign a fresh transcript that binds the server, identity, nonce,
//! timestamp, and action. The server verifies this signature and consumes the
//! nonce before deleting anything.

use crate::SynaId;
use crate::cbor::{self, CborError};
use crate::crypto::{ED25519_SIGNATURE_LEN, domain_separator};
use crate::identity::Identity;
use ed25519_dalek::{Signature, VerifyingKey};
use thiserror::Error;

/// Input to the canonical identity-deletion transcript.
#[derive(Clone, Copy, Debug)]
pub struct DeletionTranscript<'a> {
    /// Pinned server identifier.
    pub server_id: &'a [u8; 16],
    /// Identity being deleted.
    pub syna_id: &'a SynaId,
    /// Single-use server nonce.
    pub nonce: &'a [u8; 32],
    /// Client timestamp in Unix milliseconds.
    pub timestamp: u64,
    /// Action string; v1 uses `delete`.
    pub action: &'a str,
}

/// Errors returned by deletion transcript or signature checks.
#[derive(Debug, Error)]
pub enum DeletionError {
    /// CBOR failed.
    #[error("deletion CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// The signing key does not derive the transcript's Syna ID.
    #[error("deletion signing key does not match the transcript identity")]
    IdentityMismatch,
    /// Signature verification failed.
    #[error("deletion signature verification failed")]
    InvalidSignature,
}

impl DeletionTranscript<'_> {
    /// Returns the canonical CBOR payload that is domain-separated for signing.
    pub fn payload_bytes(&self) -> Result<Vec<u8>, DeletionError> {
        let value = cbor::text_map(vec![
            ("server_id", cbor::bytes(self.server_id)),
            ("syna_id", cbor::bytes(self.syna_id.as_bytes())),
            ("nonce", cbor::bytes(self.nonce)),
            ("timestamp", cbor::uint(self.timestamp)),
            ("action", cbor::text(self.action)),
        ])
        .map_err(DeletionError::Cbor)?;
        Ok(cbor::encode(&value)?)
    }

    /// Returns the final bytes covered by the Ed25519 signature.
    pub fn signing_bytes(&self) -> Result<Vec<u8>, DeletionError> {
        Ok(domain_separator("delete-identity", &self.payload_bytes()?))
    }

    /// Signs the transcript with the identity key.
    pub fn sign(&self, identity: &Identity) -> Result<[u8; ED25519_SIGNATURE_LEN], DeletionError> {
        Ok(identity.sign_domain("delete-identity", &self.payload_bytes()?))
    }

    /// Verifies a deletion signature with the identity's Ed25519 public key.
    ///
    /// The key must derive the transcript's Syna ID so a stolen token plus a
    /// signature from an unrelated key cannot delete another identity.
    pub fn verify(
        &self,
        identity_public: &[u8; 32],
        signature: &[u8; ED25519_SIGNATURE_LEN],
    ) -> Result<(), DeletionError> {
        if SynaId::from_public_key(identity_public) != *self.syna_id {
            return Err(DeletionError::IdentityMismatch);
        }
        let bytes = self.signing_bytes()?;
        let key = VerifyingKey::from_bytes(identity_public)
            .map_err(|_| DeletionError::InvalidSignature)?;
        let signature = Signature::from_bytes(signature);
        key.verify_strict(&bytes, &signature)
            .map_err(|_| DeletionError::InvalidSignature)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn deletion_transcript_verifies_and_rejects_tampering() {
        let identity = Identity::generate().unwrap();
        let server = [1_u8; 16];
        let nonce = [2_u8; 32];
        let transcript = DeletionTranscript {
            server_id: &server,
            syna_id: &identity.syna_id(),
            nonce: &nonce,
            timestamp: 42,
            action: "delete",
        };
        let signature = transcript.sign(&identity).unwrap();
        transcript
            .verify(&identity.signing_public(), &signature)
            .unwrap();

        let mut tampered = signature;
        tampered[0] ^= 1;
        assert!(
            transcript
                .verify(&identity.signing_public(), &tampered)
                .is_err()
        );
    }

    #[test]
    fn transcript_binds_action_and_timestamp() {
        let identity = Identity::generate().unwrap();
        let server = [3_u8; 16];
        let nonce = [4_u8; 32];
        let base = DeletionTranscript {
            server_id: &server,
            syna_id: &identity.syna_id(),
            nonce: &nonce,
            timestamp: 100,
            action: "delete",
        };
        let signature = base.sign(&identity).unwrap();

        let changed_time = DeletionTranscript {
            timestamp: 101,
            ..base
        };
        assert!(
            changed_time
                .verify(&identity.signing_public(), &signature)
                .is_err()
        );

        let changed_action = DeletionTranscript {
            action: "keep",
            ..base
        };
        assert!(
            changed_action
                .verify(&identity.signing_public(), &signature)
                .is_err()
        );
    }

    #[test]
    fn deletion_verifier_binds_the_syna_id_to_the_signing_key() {
        let signer = Identity::generate().unwrap();
        let claimed = Identity::generate().unwrap();
        let server = [1_u8; 16];
        let nonce = [2_u8; 32];
        let transcript = DeletionTranscript {
            server_id: &server,
            syna_id: &claimed.syna_id(),
            nonce: &nonce,
            timestamp: 42,
            action: "delete",
        };
        let signature = signer.sign_domain("delete-identity", &transcript.payload_bytes().unwrap());
        assert!(matches!(
            transcript.verify(&signer.signing_public(), &signature),
            Err(DeletionError::IdentityMismatch)
        ));
    }
}
