//! Passphrase sealing for the relay's long-lived secrets at rest (SRV-09).
//!
//! A database file or a copied `tls/key.pem` is a full relay impersonation
//! unless the secret is encrypted under a key the operator holds separately.
//! This module seals a small secret with a passphrase:
//!
//! ```text
//! magic "SYNASEA1" | salt 16 | nonce 12 | AES-256-GCM(plaintext)
//! ```
//!
//! The key is `Argon2id(passphrase, salt, 64 MiB, t=3, p=1)`, matching the
//! invite verifier cost. The AAD binds the magic, version, and a caller label so
//! a sealed seed cannot be swapped for a sealed TLS key.
//!
//! # What this protects against
//!
//! A stolen database file, a backup or VM snapshot, or a stray copy made while
//! the relay was stopped, when the passphrase is not stored next to it.
//!
//! # What it does not protect against
//!
//! Root on a running relay: the plaintext exists in memory to serve requests.
//! A passphrase stored in the same directory, in the unit file, or in a shell
//! history. Volume encryption and an OS keychain/TPM remain the stronger
//! option; this is the portable fallback.

use aes_gcm::aead::{Aead, Payload};
use aes_gcm::{Aes256Gcm, KeyInit, Nonce};
use argon2::{Algorithm, Argon2, Params, Version};
use thiserror::Error;
use zeroize::Zeroizing;

/// Magic bytes at the start of a sealed secret.
const MAGIC: &[u8; 8] = b"SYNASEA1";
/// Salt length.
pub const SALT_BYTES: usize = 16;
/// Nonce length.
pub const NONCE_BYTES: usize = 12;
/// Argon2id memory cost in KiB (64 MiB).
const MEMORY_KIB: u32 = 64 * 1024;
/// Argon2id iterations.
const ITERATIONS: u32 = 3;
/// Argon2id parallelism.
const PARALLELISM: u32 = 1;
/// Minimum sealed length: magic + salt + nonce + tag.
const MIN_SEALED: usize = MAGIC.len() + SALT_BYTES + NONCE_BYTES + 16;

/// Errors returned while sealing or opening a secret.
#[derive(Debug, Error)]
pub enum AtRestError {
    /// The passphrase is empty or unusable.
    #[error("passphrase is empty")]
    EmptyPassphrase,
    /// The sealed value is too short or has the wrong magic.
    #[error("sealed secret is malformed")]
    Malformed,
    /// The passphrase is wrong or the ciphertext was modified.
    #[error("sealed secret could not be opened")]
    Authentication,
    /// The KDF parameters were rejected.
    #[error("sealed secret uses unsupported KDF parameters")]
    Kdf,
    /// The randomness source failed.
    #[error("random source failed")]
    Random,
    /// The operator passphrase file is missing, empty, or has unsafe permissions.
    #[error("passphrase file is missing, empty, or not mode 0600 and owner-only")]
    PassphraseFile,
}

/// Serializes tests that mutate the passphrase environment variable.
///
/// The variable is process-global and the store and TLS suites both use it, so
/// they must share one lock rather than each keeping its own.
#[cfg(test)]
pub(crate) static TEST_ENV_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// Environment variable naming the operator passphrase file.
///
/// One passphrase covers both the server identity seed and the TLS private key;
/// an operator has one secret to custody, not two.
pub const PASSPHRASE_ENV: &str = "SYNA_SERVER_SEED_PASSPHRASE_FILE";

/// Reads the optional operator passphrase (SRV-09).
///
/// Returns `None` when the variable is unset. A set-but-unusable file is an
/// error, never a silent fallback to plaintext: the operator asked for
/// encryption, and quietly not providing it is the failure this guards against.
pub fn operator_passphrase() -> Result<Option<Zeroizing<Vec<u8>>>, AtRestError> {
    let Some(path) = std::env::var_os(PASSPHRASE_ENV)
        .filter(|value| !value.is_empty())
        .map(std::path::PathBuf::from)
    else {
        return Ok(None);
    };
    let metadata = std::fs::metadata(&path).map_err(|_| AtRestError::PassphraseFile)?;
    if !metadata.is_file() {
        return Err(AtRestError::PassphraseFile);
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if metadata.mode() & 0o077 != 0 {
            return Err(AtRestError::PassphraseFile);
        }
        if metadata.uid() != process_euid() {
            return Err(AtRestError::PassphraseFile);
        }
    }
    let contents = std::fs::read_to_string(&path).map_err(|_| AtRestError::PassphraseFile)?;
    let first = contents.lines().next().unwrap_or("").trim();
    if first.is_empty() {
        return Err(AtRestError::PassphraseFile);
    }
    Ok(Some(Zeroizing::new(first.as_bytes().to_vec())))
}

/// Returns the effective user id without a dependency.
#[cfg(unix)]
fn process_euid() -> u32 {
    static EUID: std::sync::OnceLock<u32> = std::sync::OnceLock::new();
    *EUID.get_or_init(|| {
        std::process::Command::new("id")
            .arg("-u")
            .output()
            .ok()
            .and_then(|output| String::from_utf8(output.stdout).ok())
            .and_then(|value| value.trim().parse().ok())
            .unwrap_or(u32::MAX)
    })
}

/// Seals `plaintext` under `passphrase`, binding `label` as associated data.
pub fn seal(plaintext: &[u8], passphrase: &[u8], label: &[u8]) -> Result<Vec<u8>, AtRestError> {
    if passphrase.is_empty() {
        return Err(AtRestError::EmptyPassphrase);
    }
    let salt = syna_core::crypto::random_bytes::<SALT_BYTES>().map_err(|_| AtRestError::Random)?;
    let nonce =
        syna_core::crypto::random_bytes::<NONCE_BYTES>().map_err(|_| AtRestError::Random)?;
    let key = derive_key(passphrase, &salt)?;
    let cipher = Aes256Gcm::new_from_slice(&*key).map_err(|_| AtRestError::Kdf)?;
    let mut aad = Vec::with_capacity(MAGIC.len() + label.len() + 1);
    aad.extend_from_slice(MAGIC);
    aad.push(1);
    aad.extend_from_slice(label);
    let ciphertext = cipher
        .encrypt(
            Nonce::from_slice(&nonce),
            Payload {
                msg: plaintext,
                aad: &aad,
            },
        )
        .map_err(|_| AtRestError::Authentication)?;
    let mut sealed = Vec::with_capacity(MIN_SEALED + ciphertext.len());
    sealed.extend_from_slice(MAGIC);
    sealed.extend_from_slice(&salt);
    sealed.extend_from_slice(&nonce);
    sealed.extend_from_slice(&ciphertext);
    Ok(sealed)
}

/// Opens a sealed secret, verifying `label` and the authentication tag.
pub fn open(
    sealed: &[u8],
    passphrase: &[u8],
    label: &[u8],
) -> Result<Zeroizing<Vec<u8>>, AtRestError> {
    if passphrase.is_empty() {
        return Err(AtRestError::EmptyPassphrase);
    }
    if sealed.len() < MIN_SEALED || &sealed[..MAGIC.len()] != MAGIC {
        return Err(AtRestError::Malformed);
    }
    let salt_start = MAGIC.len();
    let nonce_start = salt_start + SALT_BYTES;
    let ciphertext_start = nonce_start + NONCE_BYTES;
    let salt = &sealed[salt_start..nonce_start];
    let nonce = &sealed[nonce_start..ciphertext_start];
    let key = derive_key(passphrase, salt)?;
    let cipher = Aes256Gcm::new_from_slice(&*key).map_err(|_| AtRestError::Kdf)?;
    let mut aad = Vec::with_capacity(MAGIC.len() + label.len() + 1);
    aad.extend_from_slice(MAGIC);
    aad.push(1);
    aad.extend_from_slice(label);
    let plaintext = cipher
        .decrypt(
            Nonce::from_slice(nonce),
            Payload {
                msg: &sealed[ciphertext_start..],
                aad: &aad,
            },
        )
        .map_err(|_| AtRestError::Authentication)?;
    Ok(Zeroizing::new(plaintext))
}

fn derive_key(passphrase: &[u8], salt: &[u8]) -> Result<Zeroizing<[u8; 32]>, AtRestError> {
    let params =
        Params::new(MEMORY_KIB, ITERATIONS, PARALLELISM, Some(32)).map_err(|_| AtRestError::Kdf)?;
    let argon2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut key = Zeroizing::new([0_u8; 32]);
    argon2
        .hash_password_into(passphrase, salt, &mut *key)
        .map_err(|_| AtRestError::Kdf)?;
    Ok(key)
}

#[cfg(test)]
mod tests {
    use super::*;

    const LABEL: &[u8] = b"test-secret";

    #[test]
    fn round_trips_and_hides_the_plaintext() {
        let secret = [0x42_u8; 32];
        let sealed = seal(&secret, b"correct horse battery staple", LABEL).unwrap();
        assert!(
            !sealed
                .windows(4)
                .any(|window| window == [0x42, 0x42, 0x42, 0x42])
        );
        assert_eq!(
            open(&sealed, b"correct horse battery staple", LABEL)
                .unwrap()
                .as_slice(),
            secret
        );
    }

    #[test]
    fn a_wrong_passphrase_fails_closed() {
        let sealed = seal(b"secret", b"right", LABEL).unwrap();
        assert!(matches!(
            open(&sealed, b"wrong", LABEL),
            Err(AtRestError::Authentication)
        ));
    }

    #[test]
    fn a_flipped_bit_fails_closed() {
        let mut sealed = seal(b"secret", b"passphrase", LABEL).unwrap();
        let last = sealed.len() - 1;
        sealed[last] ^= 1;
        assert!(matches!(
            open(&sealed, b"passphrase", LABEL),
            Err(AtRestError::Authentication)
        ));
    }

    #[test]
    fn a_different_label_cannot_open_the_secret() {
        let sealed = seal(b"secret", b"passphrase", b"seed").unwrap();
        assert!(matches!(
            open(&sealed, b"passphrase", b"tls-key"),
            Err(AtRestError::Authentication)
        ));
    }

    #[test]
    fn an_empty_passphrase_is_rejected() {
        assert!(matches!(
            seal(b"secret", b"", LABEL),
            Err(AtRestError::EmptyPassphrase)
        ));
        assert!(matches!(
            open(b"whatever", b"", LABEL),
            Err(AtRestError::EmptyPassphrase)
        ));
    }

    #[test]
    fn a_malformed_value_is_rejected_before_deriving_a_key() {
        assert!(matches!(
            open(b"short", b"passphrase", LABEL),
            Err(AtRestError::Malformed)
        ));
        let mut sealed = seal(b"secret", b"passphrase", LABEL).unwrap();
        sealed[0] ^= 0xFF;
        assert!(matches!(
            open(&sealed, b"passphrase", LABEL),
            Err(AtRestError::Malformed)
        ));
    }

    #[test]
    fn two_seals_of_the_same_secret_differ() {
        let first = seal(b"secret", b"passphrase", LABEL).unwrap();
        let second = seal(b"secret", b"passphrase", LABEL).unwrap();
        assert_ne!(first, second, "a fresh salt and nonce per seal");
    }
}
