//! Canonical transcript for setup and invite admission.
//!
//! A self-signed prekey bundle is public, so the relay cannot treat it as proof
//! that the registrant controls the identity key. Admission therefore requires
//! a fresh server nonce and an Ed25519 signature over a transcript that binds
//! the pinned server, nonce, admission mode, optional invite, and exact bundle
//! bytes. The server verifies the signature before consuming the nonce and
//! registering the identity.

use crate::cbor::{self, CborError};
use crate::crypto::{ED25519_SIGNATURE_LEN, domain_separator};
use crate::identity::Identity;
use ciborium::value::Value;
use ed25519_dalek::{Signature, VerifyingKey};
use thiserror::Error;

/// The admission operation bound by an [`AdmissionTranscript`].
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AdmissionMode {
    /// First-owner setup through `POST /v1/setup`.
    Setup = 1,
    /// Member invite redemption through `POST /v1/invites/redeem`.
    Invite = 2,
}

impl AdmissionMode {
    /// Returns the canonical integer value used in the CBOR transcript.
    #[must_use]
    pub const fn as_u64(self) -> u64 {
        self as u64
    }
}

/// Input to the canonical admission transcript.
#[derive(Clone, Copy, Debug)]
pub struct AdmissionTranscript<'a> {
    /// Pinned server identifier.
    pub server_id: &'a [u8; 16],
    /// Single-use server nonce from `GET /v1/server`.
    pub nonce: &'a [u8; 32],
    /// Setup or invite admission mode.
    pub mode: AdmissionMode,
    /// Normalized invite identifier for invite redemption, otherwise `None`.
    pub invite_id: Option<&'a [u8; 16]>,
    /// SHA-256 of the exact canonical prekey-bundle bytes.
    pub bundle_sha256: &'a [u8; 32],
}

/// Errors returned by the admission transcript or signature checks.
#[derive(Debug, Error)]
pub enum AdmissionError {
    /// CBOR failed.
    #[error("admission CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// Signature verification failed.
    #[error("admission signature verification failed")]
    InvalidSignature,
}

impl AdmissionTranscript<'_> {
    /// Returns the canonical CBOR payload that is domain-separated for signing.
    pub fn payload_bytes(&self) -> Result<Vec<u8>, AdmissionError> {
        let invite_id = self
            .invite_id
            .map_or(Value::Null, |invite_id| cbor::bytes(invite_id));
        let value = cbor::text_map(vec![
            ("server_id", cbor::bytes(self.server_id)),
            ("nonce", cbor::bytes(self.nonce)),
            ("mode", cbor::uint(self.mode.as_u64())),
            ("invite_id", invite_id),
            ("bundle_sha256", cbor::bytes(self.bundle_sha256)),
        ])
        .map_err(AdmissionError::Cbor)?;
        Ok(cbor::encode(&value)?)
    }

    /// Returns the final bytes covered by the Ed25519 signature.
    pub fn signing_bytes(&self) -> Result<Vec<u8>, AdmissionError> {
        Ok(domain_separator("admit-identity", &self.payload_bytes()?))
    }

    /// Signs the transcript with the identity key.
    pub fn sign(&self, identity: &Identity) -> Result<[u8; ED25519_SIGNATURE_LEN], AdmissionError> {
        Ok(identity.sign_domain("admit-identity", &self.payload_bytes()?))
    }

    /// Verifies an admission signature with the identity's Ed25519 public key.
    pub fn verify(
        &self,
        identity_public: &[u8; 32],
        signature: &[u8; ED25519_SIGNATURE_LEN],
    ) -> Result<(), AdmissionError> {
        let bytes = self.signing_bytes()?;
        let key = VerifyingKey::from_bytes(identity_public)
            .map_err(|_| AdmissionError::InvalidSignature)?;
        let signature = Signature::from_bytes(signature);
        key.verify_strict(&bytes, &signature)
            .map_err(|_| AdmissionError::InvalidSignature)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn admission_transcript_round_trips() {
        let identity = Identity::generate().unwrap();
        let server = [1_u8; 16];
        let nonce = [2_u8; 32];
        let invite_id = [3_u8; 16];
        let bundle_sha256 = [4_u8; 32];
        let transcript = AdmissionTranscript {
            server_id: &server,
            nonce: &nonce,
            mode: AdmissionMode::Invite,
            invite_id: Some(&invite_id),
            bundle_sha256: &bundle_sha256,
        };
        let signature = transcript.sign(&identity).unwrap();
        transcript
            .verify(&identity.signing_public(), &signature)
            .unwrap();
        assert_eq!(
            transcript.signing_bytes().unwrap(),
            domain_separator("admit-identity", &transcript.payload_bytes().unwrap())
        );
    }

    #[test]
    fn admission_modes_have_stable_values() {
        assert_eq!(AdmissionMode::Setup.as_u64(), 1);
        assert_eq!(AdmissionMode::Invite.as_u64(), 2);
    }
}
