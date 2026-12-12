//! ML-KEM-768 wrappers for the PQXDH handshake spike (PQ-02).
//!
//! This module is the only place in the core that touches the ML-KEM
//! implementation. It wraps the RustCrypto `ml-kem` crate (FIPS 203) with
//! Syna's fixed sizes, OS-random key generation, and explicit error types.
//!
//! The KEM is used only for KEM encapsulation/decapsulation. It does not sign,
//! and it does not replace the Ed25519 identity: the KEM public key is
//! authenticated by a signature over the prekey transcript in
//! [`crate::prekey`]. A KEM without that signature is unauthenticated and MUST
//! NOT be used to establish a session.
//!
//! This code is not audited. PQXDH protects session establishment; it is not a
//! PQ ratchet and gives no PQ forward secrecy after the classical root ratchet
//! advances.

use crate::crypto::{self, CryptoError, random_bytes};
use ml_kem::array::Array;
use ml_kem::kem::{Decapsulate, KeyExport};
use ml_kem::{B32, DecapsulationKey, EncapsulationKey, MlKem768, Seed};
use zeroize::Zeroizing;

/// ML-KEM-768 encapsulation (public) key length: 1184 bytes (FIPS 203).
pub const MLKEM768_EK_LEN: usize = 1184;
/// ML-KEM-768 ciphertext length: 1088 bytes (FIPS 203).
pub const MLKEM768_CT_LEN: usize = 1088;
/// ML-KEM-768 shared-secret length: 32 bytes (FIPS 203).
pub const MLKEM768_SS_LEN: usize = 32;
/// ML-KEM-768 decapsulation seed length: 64 bytes (`d || z`, FIPS 203).
pub const MLKEM768_SEED_LEN: usize = 64;

/// An ML-KEM-768 decapsulation key pair.
///
/// The private key is held inside the `ml-kem` type, which zeroizes it on drop
/// (the `zeroize` feature is enabled). This type deliberately has no `Debug`.
pub struct PqKemKeyPair {
    secret: DecapsulationKey<MlKem768>,
}

impl PqKemKeyPair {
    /// Generates a fresh key pair from the operating-system CSPRNG.
    pub fn generate() -> Result<Self, CryptoError> {
        let seed = Zeroizing::new(random_bytes::<MLKEM768_SEED_LEN>()?);
        Ok(Self::from_seed(&seed))
    }

    /// Reconstructs a key pair from the 64-byte FIPS 203 seed (`d || z`).
    ///
    /// The input is secret key material. Callers should keep the seed in
    /// `Zeroizing` storage and wipe it after use.
    #[must_use]
    pub fn from_seed(seed: &[u8; MLKEM768_SEED_LEN]) -> Self {
        Self {
            secret: DecapsulationKey::from_seed(Seed::from(*seed)),
        }
    }

    /// Returns the encoded encapsulation (public) key.
    #[must_use]
    pub fn encapsulation_key(&self) -> [u8; MLKEM768_EK_LEN] {
        let key = self.secret.encapsulation_key().to_bytes();
        let mut output = [0_u8; MLKEM768_EK_LEN];
        output.copy_from_slice(key.as_slice());
        output
    }

    /// Decapsulates a ciphertext and returns the 32-byte shared secret.
    ///
    /// FIPS 203 decapsulation never returns an error for a malformed
    /// ciphertext: implicit rejection produces a pseudorandom secret that will
    /// fail the subsequent AEAD check. This wrapper only rejects the wrong
    /// length; the session-level AEAD is the authentication boundary.
    pub fn decapsulate(
        &self,
        ciphertext: &[u8; MLKEM768_CT_LEN],
    ) -> Result<[u8; MLKEM768_SS_LEN], CryptoError> {
        let ciphertext =
            Array::try_from(ciphertext.as_slice()).map_err(|_| CryptoError::InvalidPqKey)?;
        let shared = self.secret.decapsulate(&ciphertext);
        let mut output = [0_u8; MLKEM768_SS_LEN];
        output.copy_from_slice(shared.as_slice());
        Ok(output)
    }

    /// Returns the 64-byte seed for encrypted at-rest storage.
    ///
    /// The seed is secret key material and is returned in `Zeroizing` storage
    /// so callers cannot accidentally leave a copy on the stack.
    #[must_use]
    pub fn secret_seed(&self) -> Zeroizing<[u8; MLKEM768_SEED_LEN]> {
        let seed = self
            .secret
            .to_seed()
            .expect("key pair is always initialized from a seed");
        let mut output = [0_u8; MLKEM768_SEED_LEN];
        output.copy_from_slice(seed.as_slice());
        Zeroizing::new(output)
    }
}

/// Encapsulates a shared secret to an ML-KEM-768 public key.
///
/// Returns `(ciphertext, shared_secret)`. The shared secret must be treated as
/// secret key material and zeroized by the caller.
pub fn encapsulate(
    public: &[u8; MLKEM768_EK_LEN],
) -> Result<([u8; MLKEM768_CT_LEN], [u8; MLKEM768_SS_LEN]), CryptoError> {
    let message = Zeroizing::new(random_bytes::<MLKEM768_SS_LEN>()?);
    encapsulate_deterministic(public, &message)
}

/// Deterministic encapsulation with a caller-supplied FIPS 203 message `m`.
///
/// This exists only for known-answer tests. Reusing `m` for two encapsulations
/// under the same key destroys confidentiality. Production code MUST call
/// [`encapsulate`], which takes `m` from the OS CSPRNG.
#[doc(hidden)]
pub fn encapsulate_deterministic(
    public: &[u8; MLKEM768_EK_LEN],
    message: &[u8; MLKEM768_SS_LEN],
) -> Result<([u8; MLKEM768_CT_LEN], [u8; MLKEM768_SS_LEN]), CryptoError> {
    let key = Array::try_from(public.as_slice()).map_err(|_| CryptoError::InvalidPqKey)?;
    let key = EncapsulationKey::<MlKem768>::new(&key).map_err(|_| CryptoError::InvalidPqKey)?;
    let (ciphertext, shared) = key.encapsulate_deterministic(&B32::from(*message));
    let mut ct = [0_u8; MLKEM768_CT_LEN];
    ct.copy_from_slice(ciphertext.as_slice());
    let mut ss = [0_u8; MLKEM768_SS_LEN];
    ss.copy_from_slice(shared.as_slice());
    Ok((ct, ss))
}

/// Returns `true` when the handshake implementation in this build is enabled.
///
/// This is a compile-time statement about this crate, not a peer claim. A
/// session is initiated with suite 2 only when the local build supports PQXDH
/// *and* the peer advertised [`crate::capability::CAPABILITY_PQXDH`].
#[must_use]
pub const fn supported() -> bool {
    true
}

/// Maps an encapsulation key to its stable 32-byte transcript hash.
#[must_use]
pub fn key_hash(public: &[u8; MLKEM768_EK_LEN]) -> [u8; 32] {
    crypto::sha256(public)
}

/// Maps a ciphertext to its stable 32-byte transcript hash.
#[must_use]
pub fn ciphertext_hash(ciphertext: &[u8]) -> [u8; 32] {
    crypto::sha256(ciphertext)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encapsulation_round_trips() {
        let keypair = PqKemKeyPair::generate().unwrap();
        let public = keypair.encapsulation_key();
        let (ciphertext, shared) = encapsulate(&public).unwrap();
        assert_eq!(keypair.decapsulate(&ciphertext).unwrap(), shared);
    }

    #[test]
    fn seed_round_trips_and_reconstructs_the_same_public_key() {
        let seed = [7_u8; MLKEM768_SEED_LEN];
        let keypair = PqKemKeyPair::from_seed(&seed);
        assert_eq!(*keypair.secret_seed(), seed);
        let restored = PqKemKeyPair::from_seed(&keypair.secret_seed());
        assert_eq!(restored.encapsulation_key(), keypair.encapsulation_key());
    }

    #[test]
    fn malformed_public_key_is_rejected() {
        // The all-0xFF encoding is not a valid FIPS 203 encapsulation key.
        assert!(matches!(
            encapsulate(&[0xff_u8; MLKEM768_EK_LEN]),
            Err(CryptoError::InvalidPqKey)
        ));
    }

    #[test]
    fn tampered_ciphertext_does_not_reproduce_the_shared_secret() {
        let keypair = PqKemKeyPair::generate().unwrap();
        let public = keypair.encapsulation_key();
        let (mut ciphertext, shared) = encapsulate(&public).unwrap();
        ciphertext[0] ^= 1;
        // FIPS 203 implicit rejection returns a different secret rather than an
        // error; the AEAD tag is what rejects the handshake.
        assert_ne!(keypair.decapsulate(&ciphertext).unwrap(), shared);
    }

    #[test]
    fn all_zero_ciphertext_is_implicitly_rejected_not_accepted_as_zero() {
        let keypair = PqKemKeyPair::from_seed(&[3_u8; MLKEM768_SEED_LEN]);
        let (_, shared) = encapsulate(&keypair.encapsulation_key()).unwrap();
        let rejected = keypair
            .decapsulate(&[0_u8; MLKEM768_CT_LEN])
            .expect("implicit rejection returns a pseudorandom secret");
        assert_ne!(rejected, shared);
        // An all-zero shared secret is never produced, even for a malformed
        // ciphertext: FIPS 203 rejection is pseudorandom.
        assert!(rejected.iter().any(|byte| *byte != 0));
    }

    #[test]
    fn every_seed_derives_a_distinct_public_key() {
        let first = PqKemKeyPair::from_seed(&[1_u8; MLKEM768_SEED_LEN]);
        let second = PqKemKeyPair::from_seed(&[2_u8; MLKEM768_SEED_LEN]);
        assert_ne!(first.encapsulation_key(), second.encapsulation_key());
    }
}
