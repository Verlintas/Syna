//! Canonical transcript for transferring the server-owner role.
//!
//! A bearer token alone must not transfer ownership of a relay. The current
//! server owner signs a fresh transcript that binds the pinned server, the
//! caller, the target identity, a timestamp, and a single-use nonce. This is
//! separate from MLS group ownership.

use crate::SynaId;
use crate::cbor::{self, CborError};
use crate::crypto::{ED25519_SIGNATURE_LEN, domain_separator};
use crate::identity::Identity;
use ed25519_dalek::{Signature, VerifyingKey};
use thiserror::Error;

/// Signature domain label for server-owner transfer transcripts.
pub const OWNER_TRANSFER_DOMAIN: &str = "owner-transfer";

/// Input to the canonical server-owner transfer transcript.
#[derive(Clone, Copy, Debug)]
pub struct OwnerTransferTranscript<'a> {
    /// Pinned server identifier.
    pub server_id: &'a [u8; 16],
    /// Current owner identity that authorizes the transfer.
    pub from: &'a SynaId,
    /// Existing member identity that becomes the new owner.
    pub to: &'a SynaId,
    /// Client timestamp in Unix milliseconds.
    pub timestamp: u64,
    /// Single-use client nonce.
    pub nonce: &'a [u8; 32],
}

/// Errors returned by owner-transfer transcript or signature checks.
#[derive(Debug, Error)]
pub enum OwnerTransferError {
    /// CBOR failed.
    #[error("owner-transfer CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// The signing key does not derive the transcript's outgoing owner ID.
    #[error("owner-transfer signing key does not match the outgoing owner")]
    IdentityMismatch,
    /// Signature verification failed.
    #[error("owner-transfer signature verification failed")]
    InvalidSignature,
}

impl OwnerTransferTranscript<'_> {
    /// Returns the canonical CBOR payload that is domain-separated for signing.
    ///
    /// Keys are: 1 server_id, 2 from, 3 to, 4 timestamp, 5 nonce.
    pub fn payload_bytes(&self) -> Result<Vec<u8>, OwnerTransferError> {
        let value = cbor::map(vec![
            (1, cbor::bytes(self.server_id)),
            (2, cbor::bytes(self.from.as_bytes())),
            (3, cbor::bytes(self.to.as_bytes())),
            (4, cbor::uint(self.timestamp)),
            (5, cbor::bytes(self.nonce)),
        ])
        .map_err(OwnerTransferError::Cbor)?;
        Ok(cbor::encode(&value)?)
    }

    /// Returns the final bytes covered by the Ed25519 signature.
    pub fn signing_bytes(&self) -> Result<Vec<u8>, OwnerTransferError> {
        Ok(domain_separator(
            OWNER_TRANSFER_DOMAIN,
            &self.payload_bytes()?,
        ))
    }

    /// Signs the transcript with the current owner identity.
    pub fn sign(
        &self,
        identity: &Identity,
    ) -> Result<[u8; ED25519_SIGNATURE_LEN], OwnerTransferError> {
        Ok(identity.sign_domain(OWNER_TRANSFER_DOMAIN, &self.payload_bytes()?))
    }

    /// Verifies a transfer signature with the owner identity's Ed25519 key.
    ///
    /// The key must derive the transcript's `from` Syna ID, binding the
    /// authorizing owner identity to the verifying key.
    pub fn verify(
        &self,
        identity_public: &[u8; 32],
        signature: &[u8; ED25519_SIGNATURE_LEN],
    ) -> Result<(), OwnerTransferError> {
        if SynaId::from_public_key(identity_public) != *self.from {
            return Err(OwnerTransferError::IdentityMismatch);
        }
        let bytes = self.signing_bytes()?;
        let key = VerifyingKey::from_bytes(identity_public)
            .map_err(|_| OwnerTransferError::InvalidSignature)?;
        let signature = Signature::from_bytes(signature);
        key.verify_strict(&bytes, &signature)
            .map_err(|_| OwnerTransferError::InvalidSignature)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixed_transcript<'a>(
        server_id: &'a [u8; 16],
        from: &'a SynaId,
        to: &'a SynaId,
        timestamp: u64,
        nonce: &'a [u8; 32],
    ) -> OwnerTransferTranscript<'a> {
        OwnerTransferTranscript {
            server_id,
            from,
            to,
            timestamp,
            nonce,
        }
    }

    #[test]
    fn fixed_inputs_have_the_expected_canonical_payload() {
        let server_id = [
            0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c, 0x0d,
            0x0e, 0x0f,
        ];
        let from = SynaId::from_bytes([
            0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x1b, 0x1c, 0x1d,
            0x1e, 0x1f,
        ]);
        let to = SynaId::from_bytes([
            0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2a, 0x2b, 0x2c, 0x2d,
            0x2e, 0x2f,
        ]);
        let nonce = [
            0x30, 0x31, 0x32, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x3b, 0x3c, 0x3d,
            0x3e, 0x3f, 0x40, 0x41, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x4b,
            0x4c, 0x4d, 0x4e, 0x4f,
        ];
        let transcript = fixed_transcript(&server_id, &from, &to, 0x0102_0304_0506_0708, &nonce);
        let expected_payload = concat!(
            "a50150000102030405060708090a0b0c0d0e0f",
            "0250101112131415161718191a1b1c1d1e1f",
            "0350202122232425262728292a2b2c2d2e2f",
            "041b0102030405060708",
            "055820303132333435363738393a3b3c3d3e3f",
            "404142434445464748494a4b4c4d4e4f",
        );
        assert_eq!(
            hex::encode(transcript.payload_bytes().unwrap()),
            expected_payload
        );
        assert_eq!(
            transcript.signing_bytes().unwrap(),
            b"Syna/v0.1/owner-transfer\0"
                .iter()
                .copied()
                .chain(hex::decode(expected_payload).unwrap())
                .collect::<Vec<_>>()
        );
    }

    #[test]
    fn transfer_transcript_verifies_and_rejects_tampering() {
        let identity = Identity::generate().unwrap();
        let server = [1_u8; 16];
        let from = identity.syna_id();
        let target = SynaId::from_bytes([2_u8; 16]);
        let nonce = [3_u8; 32];
        let transcript = fixed_transcript(&server, &from, &target, 42, &nonce);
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
    fn transcript_binds_server_target_timestamp_and_nonce() {
        let identity = Identity::generate().unwrap();
        let server = [4_u8; 16];
        let from = identity.syna_id();
        let target = SynaId::from_bytes([5_u8; 16]);
        let nonce = [6_u8; 32];
        let base = fixed_transcript(&server, &from, &target, 100, &nonce);
        let signature = base.sign(&identity).unwrap();

        assert!(
            fixed_transcript(&[7_u8; 16], &from, &target, 100, &nonce)
                .verify(&identity.signing_public(), &signature)
                .is_err()
        );
        assert!(
            fixed_transcript(
                &server,
                &identity.syna_id(),
                &SynaId::from_bytes([8_u8; 16]),
                100,
                &nonce,
            )
            .verify(&identity.signing_public(), &signature)
            .is_err()
        );
        assert!(
            fixed_transcript(&server, &identity.syna_id(), &target, 101, &nonce)
                .verify(&identity.signing_public(), &signature)
                .is_err()
        );
        assert!(
            fixed_transcript(&server, &identity.syna_id(), &target, 100, &[9_u8; 32])
                .verify(&identity.signing_public(), &signature)
                .is_err()
        );
    }

    #[test]
    fn transfer_verifier_binds_the_from_id_to_the_signing_key() {
        let signer = Identity::generate().unwrap();
        let claimed = Identity::generate().unwrap();
        let server = [1_u8; 16];
        let target = SynaId::from_bytes([2_u8; 16]);
        let nonce = [3_u8; 32];
        let claimed_id = claimed.syna_id();
        let transcript = fixed_transcript(&server, &claimed_id, &target, 42, &nonce);
        let signature =
            signer.sign_domain(OWNER_TRANSFER_DOMAIN, &transcript.payload_bytes().unwrap());
        assert!(matches!(
            transcript.verify(&signer.signing_public(), &signature),
            Err(OwnerTransferError::IdentityMismatch)
        ));
    }
}
