//! Signed server hello and TLS fingerprint binding.
//!
//! Clients verify this transcript with the server's Ed25519 identity key after
//! pinning the TLS certificate fingerprint. It binds the server ID, public key,
//! server nonce, and certificate fingerprint into one signature. An optional
//! client challenge binds an address-change probe to fresh client randomness.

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
    /// Optional client-chosen challenge for address-change probes.
    ///
    /// `None` keeps the legacy four-field transcript byte-for-byte. When
    /// present, the challenge is added to the signed map so a recorded hello
    /// cannot be replayed against a later probe with a different challenge.
    pub client_challenge: Option<&'a [u8; 32]>,
}

impl ServerHello<'_> {
    /// Canonical CBOR bytes covered by the server signature (before the domain
    /// separator is applied).
    pub fn signing_bytes(&self) -> Result<Vec<u8>, CborError> {
        let fingerprint = match self.tls_fingerprint {
            Some(fingerprint) => cbor::bytes(fingerprint),
            None => Value::Null,
        };
        let mut entries = vec![
            ("server_id", cbor::bytes(self.server_id)),
            ("server_pub", cbor::bytes(self.server_pub)),
            ("nonce", cbor::bytes(self.nonce)),
            ("tls_fingerprint", fingerprint),
        ];
        if let Some(challenge) = self.client_challenge {
            entries.push(("client_challenge", cbor::bytes(challenge)));
        }
        let value = cbor::text_map(entries)?;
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
            client_challenge: None,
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

    #[test]
    fn client_challenge_binds_the_signed_hello() {
        let server = crypto::Ed25519KeyPair::generate().unwrap();
        let nonce = [7_u8; 32];
        let server_id = server_id_from_public(&server.public_bytes());
        let fingerprint = [3_u8; 32];
        let legacy = ServerHello {
            server_id: &server_id,
            server_pub: &server.public_bytes(),
            nonce: &nonce,
            tls_fingerprint: Some(&fingerprint),
            client_challenge: None,
        };
        let legacy_signature = server.sign(&crypto::domain_separator(
            "server-hello",
            &legacy.signing_bytes().unwrap(),
        ));
        legacy.verify(&legacy_signature).unwrap();

        let challenge_a = [0xaa_u8; 32];
        let challenge_b = [0xbb_u8; 32];
        let challenged_a = ServerHello {
            client_challenge: Some(&challenge_a),
            ..legacy
        };
        // A signature made over the legacy four-field transcript must not be
        // accepted for a challenge-bound hello, even with the same nonce.
        assert!(challenged_a.verify(&legacy_signature).is_err());
        let signature_a = server.sign(&crypto::domain_separator(
            "server-hello",
            &challenged_a.signing_bytes().unwrap(),
        ));
        challenged_a.verify(&signature_a).unwrap();

        // A hello recorded for challenge A cannot be replayed for challenge B.
        let challenged_b = ServerHello {
            client_challenge: Some(&challenge_b),
            ..legacy
        };
        assert!(challenged_b.verify(&signature_a).is_err());

        // The no-challenge map still has exactly the original four fields; a
        // challenge-bound map adds only the client challenge.
        let legacy_value = cbor::decode(&legacy.signing_bytes().unwrap()).unwrap();
        let challenged_value = cbor::decode(&challenged_a.signing_bytes().unwrap()).unwrap();
        let Value::Map(legacy_entries) = legacy_value else {
            panic!("server hello must encode as a map");
        };
        let Value::Map(challenged_entries) = challenged_value else {
            panic!("server hello must encode as a map");
        };
        assert_eq!(legacy_entries.len(), 4);
        assert_eq!(challenged_entries.len(), 5);
    }
}
