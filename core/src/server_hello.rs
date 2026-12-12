//! Signed server hello and TLS fingerprint binding.
//!
//! Clients verify this transcript with the server's Ed25519 identity key after
//! pinning the TLS certificate fingerprint. It binds the server ID, public key,
//! server nonce, and certificate fingerprint into one signature. An optional
//! client challenge binds an address-change probe to fresh client randomness.

use crate::cbor::{self, CborError};
use crate::crypto::{self, CryptoError, ED25519_SIGNATURE_LEN};
use crate::pq_sig::{self, MLDSA65_PUBLIC_LEN, MLDSA65_SIGNATURE_LEN, PqSignatureState};
use crate::server_identity::server_id_from_public;
use ciborium::value::Value;

/// Domain label for the v2 ML-DSA-65 server-hello signature.
///
/// The Ed25519 signature keeps the existing `server-hello` label; the payload
/// it covers is the v2 map when `pq_public_key` is present.
pub const SERVER_HELLO_V2_PQ_SIGNATURE_LABEL: &str = "server-hello-v2-pq";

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
    /// ML-DSA-65 server public key for a v2 hello (PQ-04).
    ///
    /// `None` keeps the classic transcript byte for byte. When present, the
    /// signed map also carries `pq_key_id`, so the Ed25519 signature covers the
    /// PQ key and the PQ signature covers the Ed25519 key.
    pub pq_public_key: Option<&'a [u8; MLDSA65_PUBLIC_LEN]>,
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
        if let Some(pq_public) = self.pq_public_key {
            entries.push(("pq_public", cbor::bytes(pq_public)));
            entries.push(("pq_key_id", cbor::bytes(&pq_sig::key_id(pq_public))));
        }
        let value = cbor::text_map(entries)?;
        cbor::encode(&value)
    }

    /// Whether this hello carries ML-DSA-65 material.
    #[must_use]
    pub const fn is_v2(&self) -> bool {
        self.pq_public_key.is_some()
    }

    /// Verifies a classic (v1) server signature.
    ///
    /// A v2 hello is rejected with [`CryptoError::PqSignatureRequired`]: the
    /// caller must use [`ServerHello::verify_dual`] so the PQ signature cannot
    /// be silently ignored.
    pub fn verify(&self, signature: &[u8; ED25519_SIGNATURE_LEN]) -> Result<(), CryptoError> {
        if self.is_v2() {
            return Err(CryptoError::PqSignatureRequired);
        }
        self.verify_ed25519(signature)
    }

    /// Verifies a v2 hello with both signatures (PQ-04).
    pub fn verify_dual(
        &self,
        ed25519_signature: &[u8; ED25519_SIGNATURE_LEN],
        pq_signature: &[u8; MLDSA65_SIGNATURE_LEN],
    ) -> Result<(), CryptoError> {
        self.verify_dual_with_state(
            ed25519_signature,
            pq_signature,
            PqSignatureState::compatibility(),
        )
        .map(|_| ())
    }

    /// Verifies a classic hello and advances the sticky per-peer state.
    ///
    /// A v2 hello requires [`ServerHello::verify_dual_with_state`]; this method
    /// refuses one so a caller cannot ignore the PQ signature.
    pub fn verify_with_state(
        &self,
        signature: &[u8; ED25519_SIGNATURE_LEN],
        state: PqSignatureState,
    ) -> Result<PqSignatureState, CryptoError> {
        if self.is_v2() {
            return Err(CryptoError::PqSignatureRequired);
        }
        state.check(false).map_err(|_| CryptoError::PqDowngrade)?;
        self.verify_ed25519(signature)?;
        Ok(state.observe(false))
    }

    /// Verifies a dual-signed hello and advances the sticky per-peer state.
    pub fn verify_dual_with_state(
        &self,
        ed25519_signature: &[u8; ED25519_SIGNATURE_LEN],
        pq_signature: &[u8; MLDSA65_SIGNATURE_LEN],
        state: PqSignatureState,
    ) -> Result<PqSignatureState, CryptoError> {
        let pq_public = self.pq_public_key.ok_or(CryptoError::PqSignatureRequired)?;
        state.check(true).map_err(|_| CryptoError::PqDowngrade)?;
        self.verify_ed25519(ed25519_signature)?;
        let payload = self
            .signing_bytes()
            .map_err(|_| CryptoError::InvalidLength)?;
        pq_sig::verify(
            pq_public,
            &crypto::domain_separator(SERVER_HELLO_V2_PQ_SIGNATURE_LABEL, &payload),
            pq_signature,
        )?;
        Ok(state.observe(true))
    }

    fn verify_ed25519(&self, signature: &[u8; ED25519_SIGNATURE_LEN]) -> Result<(), CryptoError> {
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
            pq_public_key: None,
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
            pq_public_key: None,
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
