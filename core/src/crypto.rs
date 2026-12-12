//! Cryptographic primitives used by the Syna protocol.
//!
//! This module deliberately does not invent primitives. It wraps RustCrypto and
//! dalek crates with the protocol's domain separation and length rules. The code
//! is not audited yet.

use aes_gcm::aead::{Aead, Payload};
use aes_gcm::{Aes256Gcm, KeyInit, Nonce};
use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use rand_core::{OsRng, RngCore};
use sha2::{Digest, Sha256};
use thiserror::Error;
use x25519_dalek::{PublicKey, StaticSecret};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

/// Length of a symmetric key, hash, or X25519 public key.
pub const KEY_LEN: usize = 32;
/// Length of a SHA-256 hash.
pub const HASH_LEN: usize = 32;
/// Length of an AES-256-GCM nonce.
pub const NONCE_LEN: usize = 12;
/// Length of an AES-256-GCM authentication tag.
pub const TAG_LEN: usize = 16;
/// Length of an Ed25519 public key.
pub const ED25519_PUBLIC_LEN: usize = 32;
/// Length of an Ed25519 signature.
pub const ED25519_SIGNATURE_LEN: usize = 64;

/// Errors returned by the cryptographic wrappers.
#[derive(Debug, Error)]
pub enum CryptoError {
    /// A key, nonce, or signature had the wrong length.
    #[error("invalid cryptographic length")]
    InvalidLength,
    /// HKDF rejected the output length or input.
    #[error("HKDF derivation failed")]
    Kdf,
    /// AEAD authentication failed or the input was malformed.
    #[error("AEAD operation failed")]
    Aead,
    /// Ed25519 verification failed.
    #[error("signature verification failed")]
    Signature,
    /// X25519 produced the all-zero shared secret.
    #[error("invalid X25519 shared secret")]
    InvalidSharedSecret,
    /// An ML-KEM key or ciphertext was malformed or failed FIPS 203 validation.
    #[error("invalid ML-KEM key material")]
    InvalidPqKey,
    /// An ML-DSA-65 signature did not verify or was malformed.
    #[error("ML-DSA-65 signature verification failed")]
    InvalidPqSignature,
    /// A v2 artifact was expected but the message carried only an Ed25519
    /// signature.
    #[error("ML-DSA-65 signature is required for this peer")]
    PqSignatureRequired,
    /// A v1 artifact arrived after the peer upgraded to v2.
    #[error("refusing a v1 signature after the peer upgraded to ML-DSA-65")]
    PqDowngrade,
    /// The operating system random source failed.
    #[error("secure random source failed")]
    Random,
}

/// Computes SHA-256.
#[must_use]
pub fn sha256(data: &[u8]) -> [u8; HASH_LEN] {
    let digest = Sha256::digest(data);
    let mut output = [0_u8; HASH_LEN];
    output.copy_from_slice(&digest);
    output
}

/// Computes HMAC-SHA256.
pub fn hmac_sha256(key: &[u8], data: &[u8]) -> Result<[u8; HASH_LEN], CryptoError> {
    let mut mac =
        <Hmac<Sha256> as Mac>::new_from_slice(key).map_err(|_| CryptoError::InvalidLength)?;
    mac.update(data);
    let output = mac.finalize().into_bytes();
    let mut result = [0_u8; HASH_LEN];
    result.copy_from_slice(&output);
    Ok(result)
}

/// HKDF-SHA256 extract-and-expand.
pub fn hkdf_sha256(
    salt: Option<&[u8]>,
    input_key_material: &[u8],
    info: &[u8],
    output_len: usize,
) -> Result<Vec<u8>, CryptoError> {
    let hkdf = Hkdf::<Sha256>::new(salt, input_key_material);
    let mut output = vec![0_u8; output_len];
    hkdf.expand(info, &mut output)
        .map_err(|_| CryptoError::Kdf)?;
    Ok(output)
}

/// HKDF-SHA256 expand from an existing pseudorandom key.
pub fn hkdf_expand(
    pseudorandom_key: &[u8],
    info: &[u8],
    output_len: usize,
) -> Result<Vec<u8>, CryptoError> {
    let hkdf = Hkdf::<Sha256>::from_prk(pseudorandom_key).map_err(|_| CryptoError::Kdf)?;
    let mut output = vec![0_u8; output_len];
    hkdf.expand(info, &mut output)
        .map_err(|_| CryptoError::Kdf)?;
    Ok(output)
}

/// Test-only injectable failure for the operating-system CSPRNG (PRO-07).
///
/// The failure is thread-local so a test that forces it cannot make unrelated
/// tests that generate keys in parallel fail. A process-wide mutex serializes
/// the tests that use the hook, so two of them cannot interleave on one thread
/// pool. Production builds do not contain any of this code.
#[cfg(test)]
pub(crate) mod test_rng {
    use std::cell::Cell;
    use std::sync::{Mutex, MutexGuard, OnceLock};

    thread_local! {
        static FAILING: Cell<bool> = const { Cell::new(false) };
    }

    static LOCK: OnceLock<Mutex<()>> = OnceLock::new();

    /// Holds the serialization lock and clears the failure on drop.
    pub(crate) struct FailureGuard {
        _lock: MutexGuard<'static, ()>,
    }

    impl Drop for FailureGuard {
        fn drop(&mut self) {
            FAILING.with(|failing| failing.set(false));
        }
    }

    /// Returns whether the current thread should simulate an RNG failure.
    pub(crate) fn failing() -> bool {
        FAILING.with(Cell::get)
    }

    /// Forces every RNG call on this thread to fail until the guard is dropped.
    pub(crate) fn fail() -> FailureGuard {
        let lock = LOCK
            .get_or_init(|| Mutex::new(()))
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        FAILING.with(|failing| failing.set(true));
        FailureGuard { _lock: lock }
    }
}

/// Fills an array with bytes from the operating system CSPRNG.
pub fn random_bytes<const N: usize>() -> Result<[u8; N], CryptoError> {
    #[cfg(test)]
    if test_rng::failing() {
        return Err(CryptoError::Random);
    }
    let mut output = [0_u8; N];
    let mut rng = OsRng;
    rng.try_fill_bytes(&mut output)
        .map_err(|_| CryptoError::Random)?;
    Ok(output)
}

/// Domain separator: `Syna/v0.1/<label>\0<data>`.
#[must_use]
pub fn domain_separator(label: &str, data: &[u8]) -> Vec<u8> {
    let mut output = Vec::with_capacity(10 + label.len() + 1 + data.len());
    output.extend_from_slice(b"Syna/v0.1/");
    output.extend_from_slice(label.as_bytes());
    output.push(0);
    output.extend_from_slice(data);
    output
}

/// Domain-separated SHA-256.
///
/// The temporary domain-separator buffer is zeroized after hashing because
/// callers use this for secret inputs such as session IDs and KDF context.
#[must_use]
pub fn hash_labeled(label: &str, data: &[u8]) -> [u8; HASH_LEN] {
    let mut input = Zeroizing::new(domain_separator(label, data));
    let digest = sha256(&input);
    input.zeroize();
    digest
}

/// A 32-byte AES-256-GCM key that is zeroized on drop.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct AeadKey([u8; KEY_LEN]);

impl AeadKey {
    /// Creates a key from exactly 32 bytes.
    pub fn from_slice(bytes: &[u8]) -> Result<Self, CryptoError> {
        let array: [u8; KEY_LEN] = bytes.try_into().map_err(|_| CryptoError::InvalidLength)?;
        Ok(Self(array))
    }

    /// Generates a fresh key from the OS CSPRNG.
    pub fn generate() -> Result<Self, CryptoError> {
        Ok(Self(random_bytes()?))
    }

    /// Encrypts and authenticates plaintext, returning ciphertext with the tag appended.
    pub fn seal(
        &self,
        nonce: &[u8; NONCE_LEN],
        associated_data: &[u8],
        plaintext: &[u8],
    ) -> Result<Vec<u8>, CryptoError> {
        let cipher = Aes256Gcm::new_from_slice(&self.0).map_err(|_| CryptoError::InvalidLength)?;
        cipher
            .encrypt(
                Nonce::from_slice(nonce),
                Payload {
                    msg: plaintext,
                    aad: associated_data,
                },
            )
            .map_err(|_| CryptoError::Aead)
    }

    /// Verifies and decrypts ciphertext whose tag is appended.
    pub fn open(
        &self,
        nonce: &[u8; NONCE_LEN],
        associated_data: &[u8],
        ciphertext: &[u8],
    ) -> Result<Vec<u8>, CryptoError> {
        let cipher = Aes256Gcm::new_from_slice(&self.0).map_err(|_| CryptoError::InvalidLength)?;
        cipher
            .decrypt(
                Nonce::from_slice(nonce),
                Payload {
                    msg: ciphertext,
                    aad: associated_data,
                },
            )
            .map_err(|_| CryptoError::Aead)
    }
}

/// An X25519 key pair. The secret is zeroized on drop.
pub struct X25519KeyPair {
    secret: StaticSecret,
    public: PublicKey,
}

impl X25519KeyPair {
    /// Generates a fresh X25519 key pair.
    pub fn generate() -> Result<Self, CryptoError> {
        let seed = Zeroizing::new(random_bytes::<KEY_LEN>()?);
        let secret = StaticSecret::from(*seed);
        let public = PublicKey::from(&secret);
        Ok(Self { secret, public })
    }

    /// Reconstructs a key pair from a 32-byte secret.
    pub fn from_secret_bytes(bytes: &[u8; KEY_LEN]) -> Self {
        let secret = StaticSecret::from(*bytes);
        let public = PublicKey::from(&secret);
        Self { secret, public }
    }

    /// Returns the public key bytes.
    #[must_use]
    pub fn public_bytes(&self) -> [u8; KEY_LEN] {
        self.public.to_bytes()
    }

    /// Returns the public key.
    #[must_use]
    pub fn public_key(&self) -> PublicKey {
        self.public
    }

    /// Returns a copy of the secret bytes for encrypted at-rest serialization.
    ///
    /// Callers must zeroize the returned array after use.
    #[must_use]
    pub fn secret_bytes(&self) -> [u8; KEY_LEN] {
        self.secret.to_bytes()
    }

    /// Performs X25519 and rejects the all-zero shared secret.
    pub fn diffie_hellman(&self, peer: &[u8; KEY_LEN]) -> Result<[u8; KEY_LEN], CryptoError> {
        let shared = self.secret.diffie_hellman(&PublicKey::from(*peer));
        if shared.as_bytes().iter().all(|byte| *byte == 0) {
            return Err(CryptoError::InvalidSharedSecret);
        }
        Ok(*shared.as_bytes())
    }
}

impl Drop for X25519KeyPair {
    fn drop(&mut self) {
        self.secret.zeroize();
    }
}

/// An Ed25519 signing key pair.
pub struct Ed25519KeyPair {
    signing: SigningKey,
    verifying: VerifyingKey,
}

impl Ed25519KeyPair {
    /// Generates a fresh Ed25519 key pair.
    pub fn generate() -> Result<Self, CryptoError> {
        let seed = Zeroizing::new(random_bytes::<KEY_LEN>()?);
        let signing = SigningKey::from_bytes(&seed);
        let verifying = signing.verifying_key();
        Ok(Self { signing, verifying })
    }

    /// Reconstructs a key pair from a 32-byte seed.
    pub fn from_seed(seed: &[u8; KEY_LEN]) -> Self {
        let signing = SigningKey::from_bytes(seed);
        let verifying = signing.verifying_key();
        Self { signing, verifying }
    }

    /// Returns the public key bytes.
    #[must_use]
    pub fn public_bytes(&self) -> [u8; ED25519_PUBLIC_LEN] {
        self.verifying.to_bytes()
    }

    /// Returns a copy of the signing seed for crate-internal consumers.
    #[must_use]
    pub(crate) fn seed_bytes(&self) -> [u8; KEY_LEN] {
        self.signing.to_bytes()
    }

    /// Signs a message.
    #[must_use]
    pub fn sign(&self, message: &[u8]) -> [u8; ED25519_SIGNATURE_LEN] {
        self.signing.sign(message).to_bytes()
    }

    /// Verifies a signature with this key pair's public key.
    pub fn verify(
        &self,
        message: &[u8],
        signature: &[u8; ED25519_SIGNATURE_LEN],
    ) -> Result<(), CryptoError> {
        verify_ed25519(&self.public_bytes(), message, signature)
    }
}

impl Drop for Ed25519KeyPair {
    fn drop(&mut self) {
        self.signing = SigningKey::from_bytes(&[0_u8; KEY_LEN]);
    }
}

/// Verifies an Ed25519 signature against a 32-byte public key.
pub fn verify_ed25519(
    public_key: &[u8; ED25519_PUBLIC_LEN],
    message: &[u8],
    signature: &[u8; ED25519_SIGNATURE_LEN],
) -> Result<(), CryptoError> {
    let verifying = VerifyingKey::from_bytes(public_key).map_err(|_| CryptoError::Signature)?;
    let signature = Signature::from_bytes(signature);
    verifying
        .verify_strict(message, &signature)
        .map_err(|_| CryptoError::Signature)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sha256_known_vector() {
        assert_eq!(
            hex::encode(sha256(b"abc")),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }

    #[test]
    fn hkdf_known_vector() {
        // RFC 5869 test case 1.
        let ikm = [0x0b_u8; 22];
        let salt = hex::decode("000102030405060708090a0b0c").unwrap();
        let info = hex::decode("f0f1f2f3f4f5f6f7f8f9").unwrap();
        let output = hkdf_sha256(Some(&salt), &ikm, &info, 42).unwrap();
        assert_eq!(
            hex::encode(output),
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"
        );
    }

    #[test]
    fn aead_round_trip_and_tamper() {
        let key = AeadKey::from_slice(&[7_u8; 32]).unwrap();
        let nonce = [9_u8; 12];
        let ciphertext = key.seal(&nonce, b"aad", b"hello").unwrap();
        assert_eq!(key.open(&nonce, b"aad", &ciphertext).unwrap(), b"hello");
        let mut tampered = ciphertext;
        tampered[0] ^= 1;
        assert!(key.open(&nonce, b"aad", &tampered).is_err());
    }

    #[test]
    fn x25519_shared_secret_matches() {
        let alice = X25519KeyPair::generate().unwrap();
        let bob = X25519KeyPair::generate().unwrap();
        let a = alice.diffie_hellman(&bob.public_bytes()).unwrap();
        let b = bob.diffie_hellman(&alice.public_bytes()).unwrap();
        assert_eq!(a, b);
    }

    #[test]
    fn x25519_rejects_low_order_and_zero_public_keys() {
        let key = X25519KeyPair::generate().unwrap();
        // The all-zero public key is the canonical low-order point: the shared
        // secret is zero and must never be used as key material.
        assert!(matches!(
            key.diffie_hellman(&[0_u8; KEY_LEN]),
            Err(CryptoError::InvalidSharedSecret)
        ));
        // A known low-order point (1) must also be rejected.
        let mut low_order = [0_u8; KEY_LEN];
        low_order[0] = 1;
        assert!(matches!(
            key.diffie_hellman(&low_order),
            Err(CryptoError::InvalidSharedSecret)
        ));
    }

    #[test]
    fn random_bytes_are_not_all_zero() {
        // A degraded RNG returning zeroes would be catastrophic; a single
        // sample is a cheap canary for a completely broken source.
        let value = random_bytes::<32>().unwrap();
        assert!(value.iter().any(|byte| *byte != 0));
    }

    #[test]
    fn rng_failure_never_yields_key_material() {
        // Build non-secret inputs before the failure is armed.
        let kem_public = crate::pq::PqKemKeyPair::from_seed(&[3_u8; crate::pq::MLKEM768_SEED_LEN])
            .encapsulation_key();

        let guard = test_rng::fail();
        assert!(matches!(random_bytes::<32>(), Err(CryptoError::Random)));
        assert!(matches!(AeadKey::generate(), Err(CryptoError::Random)));
        assert!(matches!(
            X25519KeyPair::generate(),
            Err(CryptoError::Random)
        ));
        assert!(matches!(
            Ed25519KeyPair::generate(),
            Err(CryptoError::Random)
        ));
        assert!(matches!(
            crate::identity::Identity::generate(),
            Err(crate::identity::IdentityError::Crypto(CryptoError::Random))
        ));
        assert!(matches!(
            crate::pq_sig::PqSigningKeyPair::generate(),
            Err(CryptoError::Random)
        ));
        assert!(matches!(
            crate::pq::PqKemKeyPair::generate(),
            Err(CryptoError::Random)
        ));
        // ML-KEM encapsulation draws the FIPS 203 message `m` from the RNG; a
        // failure must propagate instead of encapsulating a predictable value.
        assert!(matches!(
            crate::pq::encapsulate(&kem_public),
            Err(CryptoError::Random)
        ));

        // Once the guard is dropped the real source is used again, so the hook
        // cannot leave the process in a degraded state.
        drop(guard);
        assert!(random_bytes::<32>().is_ok());
        assert!(X25519KeyPair::generate().is_ok());
    }

    #[test]
    fn ed25519_sign_and_verify() {
        let key = Ed25519KeyPair::generate().unwrap();
        let signature = key.sign(b"message");
        assert!(key.verify(b"message", &signature).is_ok());
        assert!(key.verify(b"other", &signature).is_err());
    }

    #[test]
    fn domain_separator_has_prefix_and_nul() {
        let value = domain_separator("test", b"x");
        assert!(value.starts_with(b"Syna/v0.1/test\0"));
        assert!(value.ends_with(b"x"));
    }
}
