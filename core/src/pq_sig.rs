//! ML-DSA-65 signatures for composite identity documents (PQ-04).
//!
//! This module is the only place in the core that touches the ML-DSA
//! implementation. It wraps the RustCrypto `ml-dsa` crate (FIPS 204 final),
//! which is already in `Cargo.lock` through `openmls_rust_crypto`. The wrapper
//! fixes Syna's sizes, derives keys from the operating-system CSPRNG, and maps
//! failures to [`CryptoError`].
//!
//! ML-DSA-65 is used **only** for identity-level composite signatures: identity
//! documents, signed prekeys, the prekey/profile update transcript, server
//! profiles, and server hellos. It does not replace Ed25519 and it does not
//! change the envelope suite: both signatures must verify, so an attacker has
//! to break both algorithms to forge an identity.
//!
//! Signing is the deterministic FIPS 204 variant (the `Signer` implementation
//! of `ml-dsa` uses `r = 0`), so a test can pin exact signatures as KATs.
//!
//! This code is not audited. The capability gate lives in
//! [`crate::capability::CAPABILITY_PQ_SIGNATURES`]; nothing here flips a
//! default on the wire.

use crate::crypto::{self, CryptoError, ED25519_SIGNATURE_LEN};
use ml_dsa::{
    EncodedSignature, EncodedVerifyingKey, Keypair, MlDsa65, Seed, Signature, SignatureEncoding,
    Signer, SigningKey, Verifier, VerifyingKey,
};
use zeroize::Zeroizing;

/// ML-DSA-65 verifying (public) key length: 1952 bytes (FIPS 204).
pub const MLDSA65_PUBLIC_LEN: usize = 1952;
/// ML-DSA-65 signature length: 3309 bytes (FIPS 204).
pub const MLDSA65_SIGNATURE_LEN: usize = 3309;
/// ML-DSA-65 signing-key seed length: 32 bytes (FIPS 204 `xi`).
pub const MLDSA65_SEED_LEN: usize = 32;
/// Length of the `pq_key_id` binding: SHA-256 of the public key.
pub const PQ_KEY_ID_LEN: usize = 32;

/// An ML-DSA-65 signing key pair.
///
/// The seed is the only secret input: the FIPS 204 expansion is deterministic,
/// so the key pair can be reconstructed from it for encrypted at-rest storage.
/// The type deliberately has no `Debug`.
pub struct PqSigningKeyPair {
    signing: SigningKey<MlDsa65>,
}

impl PqSigningKeyPair {
    /// Generates a fresh key pair from the operating-system CSPRNG.
    pub fn generate() -> Result<Self, CryptoError> {
        let seed = Zeroizing::new(crypto::random_bytes::<MLDSA65_SEED_LEN>()?);
        Ok(Self::from_seed(&seed))
    }

    /// Reconstructs a key pair from the 32-byte FIPS 204 seed.
    ///
    /// The input is secret key material; callers should keep it in
    /// `Zeroizing` storage and wipe it after use.
    #[must_use]
    pub fn from_seed(seed: &[u8; MLDSA65_SEED_LEN]) -> Self {
        let seed = Seed::try_from(seed.as_slice()).expect("ML-DSA-65 seeds are 32 bytes");
        Self {
            signing: SigningKey::from_seed(&seed),
        }
    }

    /// Returns the encoded verifying (public) key.
    #[must_use]
    pub fn public_key(&self) -> [u8; MLDSA65_PUBLIC_LEN] {
        let encoded = self.signing.verifying_key().encode();
        let mut output = [0_u8; MLDSA65_PUBLIC_LEN];
        output.copy_from_slice(encoded.as_slice());
        output
    }

    /// Returns the stable 32-byte `pq_key_id` for the public key.
    #[must_use]
    pub fn key_id(&self) -> [u8; PQ_KEY_ID_LEN] {
        key_id(&self.public_key())
    }

    /// Signs a message with the deterministic FIPS 204 variant.
    #[must_use]
    pub fn sign(&self, message: &[u8]) -> [u8; MLDSA65_SIGNATURE_LEN] {
        let signature: Signature<MlDsa65> = self.signing.sign(message);
        let encoded = signature.to_bytes();
        let mut output = [0_u8; MLDSA65_SIGNATURE_LEN];
        output.copy_from_slice(encoded.as_slice());
        output
    }

    /// Returns the 32-byte seed for encrypted at-rest storage.
    ///
    /// Callers must zeroize the returned array after use.
    #[must_use]
    pub fn secret_seed(&self) -> Zeroizing<[u8; MLDSA65_SEED_LEN]> {
        let seed = self.signing.to_seed();
        let mut output = [0_u8; MLDSA65_SEED_LEN];
        output.copy_from_slice(seed.as_slice());
        Zeroizing::new(output)
    }
}

/// Verifies an ML-DSA-65 signature over `message`.
pub fn verify(
    public_key: &[u8; MLDSA65_PUBLIC_LEN],
    message: &[u8],
    signature: &[u8; MLDSA65_SIGNATURE_LEN],
) -> Result<(), CryptoError> {
    let encoded_key = EncodedVerifyingKey::<MlDsa65>::try_from(public_key.as_slice())
        .map_err(|_| CryptoError::InvalidPqKey)?;
    let verifying = VerifyingKey::<MlDsa65>::decode(&encoded_key);
    let encoded_signature = EncodedSignature::<MlDsa65>::try_from(signature.as_slice())
        .map_err(|_| CryptoError::InvalidPqSignature)?;
    let signature =
        Signature::<MlDsa65>::decode(&encoded_signature).ok_or(CryptoError::InvalidPqSignature)?;
    verifying
        .verify(message, &signature)
        .map_err(|_| CryptoError::InvalidPqSignature)
}

/// Returns the stable 32-byte identifier of an ML-DSA-65 public key.
///
/// `pq_key_id = SHA-256(pk)`. Identity documents and every dual-signed
/// transcript carry it so the PQ key cannot be swapped without invalidating
/// both signatures.
#[must_use]
pub fn key_id(public_key: &[u8; MLDSA65_PUBLIC_LEN]) -> [u8; PQ_KEY_ID_LEN] {
    crypto::sha256(public_key)
}

/// An Ed25519 + ML-DSA-65 signature pair over one payload.
///
/// Both signatures cover the same canonical payload (with distinct domain
/// separators) and that payload names both public keys. Accepting a value that
/// carries only one of the signatures is never allowed.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct CompositeSignature {
    /// Ed25519 signature.
    pub ed25519: [u8; ED25519_SIGNATURE_LEN],
    /// ML-DSA-65 signature.
    pub pq: [u8; MLDSA65_SIGNATURE_LEN],
}

/// Per-peer sticky state for the capability-gated composite signature upgrade.
///
/// A peer starts in compatibility mode. Once a v2 artifact (identity document,
/// dual-signed prekey, profile, or hello) has been accepted, the state is
/// promoted and any later v1 artifact from that peer is rejected: a downgrade
/// after v2 is visible must never be silent.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct PqSignatureState {
    upgraded: bool,
}

impl PqSignatureState {
    /// Compatibility mode: v1 artifacts are accepted until a v2 one is seen.
    #[must_use]
    pub const fn compatibility() -> Self {
        Self { upgraded: false }
    }

    /// The `pq-signatures` capability was negotiated before the first artifact.
    ///
    /// v1 artifacts are rejected from the start; a peer that claimed the
    /// capability but omits the PQ signature fails closed.
    #[must_use]
    pub const fn required() -> Self {
        Self { upgraded: true }
    }

    /// Whether v1 artifacts are no longer acceptable for this peer.
    #[must_use]
    pub const fn is_upgraded(self) -> bool {
        self.upgraded
    }

    /// Records that a v2 artifact was accepted. Promotion is sticky.
    #[must_use]
    pub const fn observe(self, v2: bool) -> Self {
        Self {
            upgraded: self.upgraded || v2,
        }
    }

    /// Checks the artifact version against the sticky state.
    ///
    /// Returns [`PqSignatureError::Downgrade`] when the peer was promoted and
    /// the artifact is v1. A v2 artifact in compatibility mode is allowed; the
    /// caller must then call [`PqSignatureState::observe`] with `true` after
    /// verification succeeds.
    pub fn check(self, v2: bool) -> Result<(), PqSignatureError> {
        if self.upgraded && !v2 {
            return Err(PqSignatureError::Downgrade);
        }
        Ok(())
    }
}

/// Errors returned by the composite-signature policy.
#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum PqSignatureError {
    /// A v1 artifact arrived after the peer was upgraded to v2.
    #[error("refusing a v1 signature after the peer upgraded to ML-DSA-65")]
    Downgrade,
}

/// Returns whether this build can produce and verify ML-DSA-65 signatures.
///
/// This is a compile-time statement about the crate, not a peer claim. Wire
/// selection still requires `CAPABILITY_PQ_SIGNATURES` in the negotiated set.
#[must_use]
pub const fn supported() -> bool {
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    /// FIPS 204 ML-DSA-65 key generation is deterministic in the seed. Pinned
    /// so a dependency upgrade that changes the derivation is visible.
    const KAT_SEED: [u8; 32] = [0x42; 32];
    const KAT_PUBLIC_SHA256: &str =
        "2f40048b7202cf1d33e0af88f0695e076d00fea5be3d201d667021afe09c23c1";
    const KAT_SIGNATURE_SHA256: &str =
        "bc931ff1d1def1dfd0cb89ad655bc11caf1fa86d54ae557a00b20ac21bddc14d";

    #[test]
    fn fips_204_lengths_are_pinned() {
        assert_eq!(MLDSA65_PUBLIC_LEN, 1952);
        assert_eq!(MLDSA65_SIGNATURE_LEN, 3309);
        assert_eq!(MLDSA65_SEED_LEN, 32);
        assert!(supported());
    }

    #[test]
    fn keygen_and_signature_known_answer() {
        let keypair = PqSigningKeyPair::from_seed(&KAT_SEED);
        let public = keypair.public_key();
        assert_eq!(hex::encode(crypto::sha256(&public)), KAT_PUBLIC_SHA256);

        let signature = keypair.sign(b"Syna PQ-04 KAT");
        assert_eq!(
            hex::encode(crypto::sha256(&signature)),
            KAT_SIGNATURE_SHA256
        );
        verify(&public, b"Syna PQ-04 KAT", &signature).unwrap();
    }

    #[test]
    fn verification_rejects_tampering() {
        let keypair = PqSigningKeyPair::generate().unwrap();
        let public = keypair.public_key();
        let signature = keypair.sign(b"message");
        verify(&public, b"message", &signature).unwrap();
        assert!(matches!(
            verify(&public, b"other", &signature),
            Err(CryptoError::InvalidPqSignature)
        ));

        let mut tampered = signature;
        tampered[0] ^= 1;
        assert!(matches!(
            verify(&public, b"message", &tampered),
            Err(CryptoError::InvalidPqSignature)
        ));

        let other = PqSigningKeyPair::from_seed(&[7_u8; 32]);
        assert!(matches!(
            verify(&other.public_key(), b"message", &signature),
            Err(CryptoError::InvalidPqSignature)
        ));
    }

    #[test]
    fn keys_are_deterministic_and_seed_round_trips() {
        let keypair = PqSigningKeyPair::from_seed(&KAT_SEED);
        let restored = PqSigningKeyPair::from_seed(&keypair.secret_seed());
        assert_eq!(restored.public_key(), keypair.public_key());
        assert_ne!(
            PqSigningKeyPair::from_seed(&[1_u8; 32]).public_key(),
            PqSigningKeyPair::from_seed(&[2_u8; 32]).public_key()
        );
    }

    #[test]
    fn key_id_is_sha256_of_the_public_key() {
        let keypair = PqSigningKeyPair::generate().unwrap();
        assert_eq!(
            keypair.key_id(),
            crypto::sha256(&keypair.public_key()),
            "pq_key_id must be the public-key hash"
        );
        assert_eq!(keypair.key_id().len(), PQ_KEY_ID_LEN);
    }

    #[test]
    fn sticky_state_rejects_downgrades() {
        let compat = PqSignatureState::compatibility();
        compat.check(false).unwrap();
        compat.check(true).unwrap();

        let promoted = compat.observe(true);
        assert!(promoted.is_upgraded());
        assert_eq!(promoted.check(false), Err(PqSignatureError::Downgrade));
        promoted.check(true).unwrap();
        // Observing v1 does not demote a promoted peer.
        assert!(promoted.observe(false).is_upgraded());
        assert_eq!(
            PqSignatureState::required().check(false),
            Err(PqSignatureError::Downgrade)
        );
    }
}
