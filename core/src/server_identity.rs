//! Server identity keys and identifier derivation.

use crate::crypto::domain_separator;
use crate::crypto::{self, CryptoError, ED25519_PUBLIC_LEN, Ed25519KeyPair};
use crate::encoding::EncodingError;
use crate::pq_sig::{MLDSA65_PUBLIC_LEN, MLDSA65_SIGNATURE_LEN, PQ_KEY_ID_LEN, PqSigningKeyPair};

/// A persistent Ed25519 server identity plus its derived ML-DSA-65 key.
///
/// The ML-DSA-65 seed is derived from the Ed25519 seed with a domain-separated
/// SHA-256 (`pq-server-identity-seed`), so existing server state and the
/// server ID are unchanged while a v2 profile or hello can carry a PQ
/// signature. No new secret has to be persisted.
pub struct ServerIdentity {
    signing: Ed25519KeyPair,
    pq_signing: PqSigningKeyPair,
}

fn server_pq_seed(seed: &[u8; 32]) -> [u8; crate::pq_sig::MLDSA65_SEED_LEN] {
    crypto::hash_labeled("pq-server-identity-seed", seed)
}

impl ServerIdentity {
    /// Generates a fresh server identity.
    pub fn generate() -> Result<Self, CryptoError> {
        let signing = Ed25519KeyPair::generate()?;
        let pq_signing = PqSigningKeyPair::from_seed(&server_pq_seed(&signing.seed_bytes()));
        Ok(Self {
            signing,
            pq_signing,
        })
    }

    /// Reconstructs a server identity from a signing seed.
    #[must_use]
    pub fn from_seed(seed: &[u8; 32]) -> Self {
        Self {
            signing: Ed25519KeyPair::from_seed(seed),
            pq_signing: PqSigningKeyPair::from_seed(&server_pq_seed(seed)),
        }
    }

    /// Returns the server's Ed25519 public key.
    #[must_use]
    pub fn public_bytes(&self) -> [u8; ED25519_PUBLIC_LEN] {
        self.signing.public_bytes()
    }

    /// Returns the 16-byte server identifier.
    #[must_use]
    pub fn server_id(&self) -> [u8; 16] {
        server_id_from_public(&self.public_bytes())
    }

    /// Returns the 16-byte server fingerprint.
    #[must_use]
    pub fn fingerprint(&self) -> [u8; 16] {
        fingerprint_from_public(&self.public_bytes())
    }

    /// Signs a domain-separated message.
    #[must_use]
    pub fn sign(&self, label: &str, data: &[u8]) -> [u8; 64] {
        self.signing.sign(&domain_separator(label, data))
    }

    /// Returns the derived ML-DSA-65 public key for v2 profiles and hellos.
    #[must_use]
    pub fn pq_public_bytes(&self) -> [u8; MLDSA65_PUBLIC_LEN] {
        self.pq_signing.public_key()
    }

    /// Returns `SHA-256(pq_public_bytes)`.
    #[must_use]
    pub fn pq_key_id(&self) -> [u8; PQ_KEY_ID_LEN] {
        self.pq_signing.key_id()
    }

    /// Signs a domain-separated message with the derived ML-DSA-65 key.
    #[must_use]
    pub fn sign_pq(&self, label: &str, data: &[u8]) -> [u8; MLDSA65_SIGNATURE_LEN] {
        self.pq_signing.sign(&domain_separator(label, data))
    }
}

/// Derives the 16-byte server identifier from a server public key.
#[must_use]
pub fn server_id_from_public(public: &[u8; ED25519_PUBLIC_LEN]) -> [u8; 16] {
    let digest = crypto::hash_labeled("server-id", public);
    let mut id = [0_u8; 16];
    id.copy_from_slice(&digest[..16]);
    id
}

/// Derives the 16-byte server fingerprint from a server public key.
#[must_use]
pub fn fingerprint_from_public(public: &[u8; ED25519_PUBLIC_LEN]) -> [u8; 16] {
    let digest = crypto::hash_labeled("server-fp", public);
    let mut fingerprint = [0_u8; 16];
    fingerprint.copy_from_slice(&digest[..16]);
    fingerprint
}

/// Encodes a 16-byte server value as lowercase hexadecimal for diagnostics.
#[must_use]
pub fn server_id_hex(id: &[u8; 16]) -> String {
    let mut output = String::with_capacity(32);
    for byte in id {
        output.push_str(&format!("{byte:02x}"));
    }
    output
}

/// Parses a 32-character hexadecimal server value.
pub fn server_id_from_hex(input: &str) -> Result<[u8; 16], EncodingError> {
    if input.len() != 32 {
        return Err(EncodingError::InvalidLength);
    }
    let mut output = [0_u8; 16];
    let bytes = input.as_bytes();
    for (index, pair) in bytes.as_chunks::<2>().0.iter().enumerate() {
        let high = hex_nibble(pair[0])?;
        let low = hex_nibble(pair[1])?;
        output[index] = (high << 4) | low;
    }
    Ok(output)
}

fn hex_nibble(byte: u8) -> Result<u8, EncodingError> {
    match byte {
        b'0'..=b'9' => Ok(byte - b'0'),
        b'a'..=b'f' => Ok(byte - b'a' + 10),
        b'A'..=b'F' => Ok(byte - b'A' + 10),
        _ => Err(EncodingError::InvalidAlphabet),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn server_ids_are_stable_and_distinct() {
        let server = ServerIdentity::generate().unwrap();
        assert_eq!(
            server.server_id(),
            server_id_from_public(&server.public_bytes())
        );
        assert_eq!(
            server.fingerprint(),
            fingerprint_from_public(&server.public_bytes())
        );
        assert_ne!(server.server_id(), server.fingerprint());
        assert_eq!(
            server_id_from_hex(&server_id_hex(&server.server_id())).unwrap(),
            server.server_id()
        );
    }

    /// PQ-05: the ML-DSA-65 server key is derived deterministically from the
    /// persisted Ed25519 seed. Reconstructing the identity from the same seed
    /// (a restart) reproduces the exact PQ public key and `pq_key_id`, while a
    /// different seed yields a different PQ key. No new secret is stored.
    #[test]
    fn pq_key_is_stable_across_restarts_and_distinct_per_seed() {
        let seed = [0x5a_u8; 32];
        let first = ServerIdentity::from_seed(&seed);
        let restarted = ServerIdentity::from_seed(&seed);

        assert_eq!(first.public_bytes(), restarted.public_bytes());
        assert_eq!(first.pq_public_bytes(), restarted.pq_public_bytes());
        assert_eq!(first.pq_key_id(), restarted.pq_key_id());

        // The PQ key is a distinct key, not a copy of the Ed25519 public key.
        assert_ne!(&first.pq_public_bytes()[..32], &first.public_bytes()[..]);

        // A different Ed25519 seed derives a different PQ key.
        let other = ServerIdentity::from_seed(&[0x5b_u8; 32]);
        assert_ne!(first.pq_public_bytes(), other.pq_public_bytes());
        assert_ne!(first.pq_key_id(), other.pq_key_id());

        // A signature made before the restart verifies under the reconstructed
        // key, which is what a v2 hello relies on.
        let message = b"restart-stable";
        let signature = first.sign_pq("server-identity-test", message);
        crate::pq_sig::verify(
            &restarted.pq_public_bytes(),
            &crypto::domain_separator("server-identity-test", message),
            &signature,
        )
        .unwrap();
        assert!(
            crate::pq_sig::verify(
                &other.pq_public_bytes(),
                &crypto::domain_separator("server-identity-test", message),
                &signature,
            )
            .is_err()
        );
    }
}
