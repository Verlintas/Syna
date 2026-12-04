//! Authentication transcript shared by clients and the server.

use crate::SynaId;
use crate::cbor::{self, CborError};
use crate::crypto::{ED25519_SIGNATURE_LEN, domain_separator};
use crate::identity::Identity;
use ed25519_dalek::{Signature, VerifyingKey};
use thiserror::Error;

/// Authentication transcript input.
#[derive(Clone, Copy, Debug)]
pub struct AuthTranscript<'a> {
    /// Pinned server identifier.
    pub server_id: &'a [u8; 16],
    /// Client Syna ID.
    pub syna_id: &'a SynaId,
    /// Device ID; 0 in v1.
    pub device_id: u16,
    /// Server nonce.
    pub server_nonce: &'a [u8; 32],
    /// Client nonce.
    pub client_nonce: &'a [u8; 32],
    /// TLS exporter; all-zero for the local M1 development transport.
    pub tls_exporter: &'a [u8; 32],
}

/// Errors returned by auth transcript or signature checks.
#[derive(Debug, Error)]
pub enum AuthError {
    /// CBOR failed.
    #[error("auth CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// The signing key does not derive the transcript's Syna ID.
    #[error("auth signature key does not match the transcript identity")]
    IdentityMismatch,
    /// Signature verification failed.
    #[error("auth signature verification failed")]
    InvalidSignature,
}

impl AuthTranscript<'_> {
    /// Returns the canonical CBOR payload that is domain-separated for signing.
    pub fn payload_bytes(&self) -> Result<Vec<u8>, AuthError> {
        let value = cbor::text_map(vec![
            ("server_id", cbor::bytes(self.server_id)),
            ("syna_id", cbor::bytes(self.syna_id.as_bytes())),
            ("device_id", cbor::uint(u64::from(self.device_id))),
            ("nonce_s", cbor::bytes(self.server_nonce)),
            ("nonce_c", cbor::bytes(self.client_nonce)),
            ("tls_exporter", cbor::bytes(self.tls_exporter)),
        ])
        .map_err(AuthError::Cbor)?;
        Ok(cbor::encode(&value)?)
    }

    /// Returns the final bytes covered by the Ed25519 signature.
    pub fn signing_bytes(&self) -> Result<Vec<u8>, AuthError> {
        Ok(domain_separator("auth", &self.payload_bytes()?))
    }

    /// Signs the transcript with a client identity key.
    pub fn sign(&self, identity: &Identity) -> Result<[u8; ED25519_SIGNATURE_LEN], AuthError> {
        Ok(identity.sign_domain("auth", &self.payload_bytes()?))
    }

    /// Verifies a client signature with its Ed25519 public key.
    ///
    /// The key must derive the Syna ID named by the transcript. This binds the
    /// identity in the signed payload to the verifying key, so a valid
    /// signature by another key cannot be replayed into an account.
    pub fn verify(
        &self,
        identity_public: &[u8; 32],
        signature: &[u8; ED25519_SIGNATURE_LEN],
    ) -> Result<(), AuthError> {
        if SynaId::from_public_key(identity_public) != *self.syna_id {
            return Err(AuthError::IdentityMismatch);
        }
        let bytes = self.signing_bytes()?;
        let key =
            VerifyingKey::from_bytes(identity_public).map_err(|_| AuthError::InvalidSignature)?;
        let signature = Signature::from_bytes(signature);
        key.verify_strict(&bytes, &signature)
            .map_err(|_| AuthError::InvalidSignature)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn auth_transcript_verifies() {
        let identity = Identity::generate().unwrap();
        let server = [1_u8; 16];
        let nonce_s = [2_u8; 32];
        let nonce_c = [3_u8; 32];
        let exporter = [0_u8; 32];
        let transcript = AuthTranscript {
            server_id: &server,
            syna_id: &identity.syna_id(),
            device_id: 0,
            server_nonce: &nonce_s,
            client_nonce: &nonce_c,
            tls_exporter: &exporter,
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
    fn auth_verifier_binds_the_syna_id_to_the_signing_key() {
        let signer = Identity::generate().unwrap();
        let claimed = Identity::generate().unwrap();
        let server = [1_u8; 16];
        let nonce_s = [2_u8; 32];
        let nonce_c = [3_u8; 32];
        let exporter = [0_u8; 32];
        let transcript = AuthTranscript {
            server_id: &server,
            syna_id: &claimed.syna_id(),
            device_id: 0,
            server_nonce: &nonce_s,
            client_nonce: &nonce_c,
            tls_exporter: &exporter,
        };
        // A valid signature by `signer` must not authenticate the transcript
        // that names `claimed`.
        let signature = signer.sign_domain("auth", &transcript.payload_bytes().unwrap());
        assert!(matches!(
            transcript.verify(&signer.signing_public(), &signature),
            Err(AuthError::IdentityMismatch)
        ));
    }
}
