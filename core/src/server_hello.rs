//! Signed server hello and TLS fingerprint binding.
//!
//! Clients verify this transcript with the server's Ed25519 identity key after
//! pinning the TLS certificate fingerprint. It binds the server ID, public key,
//! challenge nonce, and certificate fingerprint into one signature.

use crate::cbor::{self, CborError};
use crate::crypto::{self, CryptoError, ED25519_SIGNATURE_LEN};
use crate::server_identity::server_id_from_public;
use ciborium::value::Value;

/// Inputs signed by the server for every `GET /v1/server` response.
#[derive(Clone, Copy, Debug)]
pub struct ServerHello<'a> {
    /// Stable server identifier.
    pub server_id: &'a [u8; 16],
    /// Server Ed25519 signing key.
    pub server_pub: &'a [u8; 32],
    /// Fresh challenge nonce.
    pub nonce: &'a [u8; 32],
    /// SHA-256 of the TLS certificate DER, when TLS is enabled.
    pub tls_fingerprint: Option<&'a [u8; 32]>,
}

impl ServerHello<'_> {
    /// Canonical CBOR bytes covered by the server signature (before the domain
    /// separator is applied).
    pub fn signing_bytes(&self) -> Result<Vec<u8>, CborError> {
        let fingerprint = match self.tls_fingerprint {
            Some(fingerprint) => cbor::bytes(fingerprint),
            None => Value::Null,
        };
        let value = cbor::text_map(vec![
            ("server_id", cbor::bytes(self.server_id)),
            ("server_pub", cbor::bytes(self.server_pub)),
            ("nonce", cbor::bytes(self.nonce)),
            ("tls_fingerprint", fingerprint),
        ])?;
        cbor::encode(&value)
    }

    /// Verifies a server signature.
    pub fn verify(&self, signature: &[u8; ED25519_SIGNATURE_LEN]) -> Result<(), CryptoError> {
        if server_id_from_public(self.server_pub) != *self.server_id {
            return Err(CryptoError::InvalidLength);
        }
        let payload = self
            .signing_bytes()
            .map_err(|_| CryptoError::InvalidLength)?;
        crypto::verify_ed25519(
            self.server_pub,
            &crypto::domain_separator("server-hello", &payload),
            signature,
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn server_hello_signature_verifies_and_binds_fields() {
        let server = crypto::Ed25519KeyPair::generate().unwrap();
        let nonce = [7_u8; 32];
        let server_id = server_id_from_public(&server.public_bytes());
        let fingerprint = [3_u8; 32];
        let hello = ServerHello {
            server_id: &server_id,
            server_pub: &server.public_bytes(),
            nonce: &nonce,
            tls_fingerprint: Some(&fingerprint),
        };
        let signature = server.sign(&crypto::domain_separator(
            "server-hello",
            &hello.signing_bytes().unwrap(),
        ));
        hello.verify(&signature).unwrap();

        let other_fingerprint = [4_u8; 32];
        let changed = ServerHello {
            tls_fingerprint: Some(&other_fingerprint),
            ..hello
        };
        assert!(changed.verify(&signature).is_err());

        let copied_id = [9_u8; 16];
        let forged = ServerHello {
            server_id: &copied_id,
            ..hello
        };
        let forged_signature = server.sign(&crypto::domain_separator(
            "server-hello",
            &forged.signing_bytes().unwrap(),
        ));
        assert!(forged.verify(&forged_signature).is_err());
    }
}
