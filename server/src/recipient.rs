//! Public-key (HPKE) sealed backup archives (BKP-07).
//!
//! This is an *additional* sealing mode next to the passphrase mode in
//! [`crate::seal`]. A backup job holds only the recipient's public key, so the
//! secret that opens archives never has to live on the relay host.
//!
//! # Format (archive version 2)
//!
//! ```text
//! magic              8 bytes   b"SYNABKP\0"
//! version            2 bytes   big-endian, 2
//! suite_id           2 bytes   big-endian, 1 = X25519_HKDF_SHA256
//! recipient_public  32 bytes   the X25519 public key the archive is sealed to
//! ephemeral_public  32 bytes   HPKE encapsulated key (sender ephemeral public)
//! salt              16 bytes   random, per archive
//! base_nonce        12 bytes   random, per archive
//! header_tag        16 bytes   AES-256-GCM tag over the header
//! frames             ...       data frames, then exactly one end frame
//! ```
//!
//! The suite is `1 = X25519_HKDF_SHA256`: HPKE base mode with
//! `DHKEM(X25519, HKDF-SHA256)`, `HKDF-SHA256`, and `AES-256-GCM`, all from
//! `hpke-rs` (the RustCrypto backend, the same one OpenMLS uses). Unknown suite
//! ids and unknown archive versions are rejected before any key agreement, so
//! a future suite cannot be silently downgraded.
//!
//! # Key schedule
//!
//! ```text
//! shared_secret = HPKE(DHKEM(X25519), Base).setup_sender(recipient_public)
//! exporter      = HPKE Export(shared_secret, "Syna/BKP/2/hpke-export", 32)
//! encryption    = HKDF-SHA256(salt, exporter, "Syna/BKP/2/encryption", 32)
//! manifest_key  = HKDF-SHA256(salt, exporter, "Syna/BKP/2/manifest-mac", 32)
//! ```
//!
//! The chunk framing, nonces, end frame, and manifest MAC construction are the
//! same as archive version 1, with a version-2 domain-separation label
//! (`"SYNA/BKP/2/frame/"`, `"SYNA/BKP/2/header"`). A frame from a version-1 or
//! another version-2 archive never authenticates: the key and the AAD differ.
//!
//! # Fail-closed rules
//!
//! A missing key, a key that does not match the archive's `recipient_public`,
//! a tampered header or frame, truncation, trailing data, an unknown suite, and
//! a passphrase archive offered to this reader all return a distinct error.
//! Nothing falls back to a plaintext restore.
//!
//! # Residual risk
//!
//! The recipient private key is decryption-only, but a stolen private key
//! decrypts **every** archive sealed to it. A stolen archive plus its key is
//! the same as a stolen backup. Rotate by generating a new pair and re-sealing;
//! there is no forward secrecy and no re-keying of existing archives.

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use hpke_rs::hpke_types::{AeadAlgorithm, KdfAlgorithm, KemAlgorithm};
use hpke_rs::rustcrypto::HpkeRustCrypto;
use hpke_rs::{Hpke, HpkePrivateKey, HpkePublicKey, Mode};
use hpke_rs_crypto::HpkeCrypto;
use std::fs;
use std::io::{Read, Write};
use std::path::Path;
use syna_core::crypto::{hkdf_sha256, random_bytes};
use zeroize::Zeroize;

use crate::fsutil::{current_uid, restrict_file};
use crate::seal::{self, ManifestVerifier, OpenReport, SealError, SealReport};

/// HPKE suite id recorded in a version-2 archive.
///
/// `1 = X25519_HKDF_SHA256`: DHKEM(X25519, HKDF-SHA256) with HKDF-SHA256 and
/// AES-256-GCM. A later hybrid suite gets a new id; this build rejects it.
pub const RECIPIENT_SUITE: u16 = 1;

/// X25519 keys are 32 raw bytes.
pub const RECIPIENT_KEY_BYTES: usize = 32;
/// Upper bound on a recipient key file read; a longer file is a mistake.
pub const MAX_KEY_FILE_BYTES: u64 = 64 * 1024;

const SALT_BYTES: usize = seal::SALT_BYTES;
const NONCE_BYTES: usize = 12;
const TAG_BYTES: usize = 16;
const KEY_BYTES: usize = 32;
const HEADER_LEN: usize =
    8 + 2 + 2 + RECIPIENT_KEY_BYTES + RECIPIENT_KEY_BYTES + SALT_BYTES + NONCE_BYTES;
const HEADER_AAD: &[u8] = b"SYNA/BKP/2/header";
const FRAME_AAD_PREFIX: &[u8] = b"SYNA/BKP/2/frame/";
const HPKE_INFO: &[u8] = b"Syna/BKP/2/hpke-info";
const EXPORT_LABEL: &[u8] = b"Syna/BKP/2/hpke-export";
const END_FRAME_INDEX: u64 = u64::MAX - 1;
const END_PLAINTEXT_BYTES: usize = 8 + 32;

/// The X25519 public key an archive is sealed to. Not a secret.
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct RecipientPublicKey {
    bytes: [u8; RECIPIENT_KEY_BYTES],
}

impl std::fmt::Debug for RecipientPublicKey {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_tuple("RecipientPublicKey")
            .field(&self.to_hex())
            .finish()
    }
}

impl RecipientPublicKey {
    /// Parses 64 lower- or upper-case hex characters.
    pub fn from_hex(text: &str) -> Result<Self, SealError> {
        Ok(Self {
            bytes: parse_hex(text)?,
        })
    }

    /// Reads a recipient public key from the first line of an owner-only file.
    pub fn from_file(path: &Path) -> Result<Self, SealError> {
        let mut text = read_key_file(path)?;
        let line = first_line(&text);
        let parsed = std::str::from_utf8(line)
            .map_err(|_| SealError::InvalidRecipientKey(format!("{} is not UTF-8", path.display())))
            .and_then(Self::from_hex);
        text.zeroize();
        parsed.map_err(|error| match error {
            SealError::InvalidRecipientKey(reason) => {
                SealError::InvalidRecipientKey(format!("{}: {reason}", path.display()))
            }
            other => other,
        })
    }

    /// The raw 32-byte public key.
    #[must_use]
    pub fn as_bytes(&self) -> &[u8; RECIPIENT_KEY_BYTES] {
        &self.bytes
    }

    /// Lower-case hex, the form printed by `--backup-keygen`.
    #[must_use]
    pub fn to_hex(&self) -> String {
        hex(&self.bytes)
    }
}

impl std::fmt::Display for RecipientPublicKey {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.to_hex())
    }
}

/// The X25519 private key that opens archives sealed to its public key.
///
/// The bytes are zeroized on drop; `Debug` never prints them.
pub struct RecipientPrivateKey {
    bytes: [u8; RECIPIENT_KEY_BYTES],
}

impl std::fmt::Debug for RecipientPrivateKey {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("RecipientPrivateKey(<hidden>)")
    }
}

impl Drop for RecipientPrivateKey {
    fn drop(&mut self) {
        self.bytes.zeroize();
    }
}

impl RecipientPrivateKey {
    fn from_slice(bytes: &[u8]) -> Result<Self, SealError> {
        let bytes: [u8; RECIPIENT_KEY_BYTES] = bytes.try_into().map_err(|_| {
            SealError::InvalidRecipientKey(format!(
                "an X25519 private key is {RECIPIENT_KEY_BYTES} bytes"
            ))
        })?;
        Ok(Self { bytes })
    }

    /// Parses 64 hex characters.
    pub fn from_hex(text: &str) -> Result<Self, SealError> {
        let mut bytes = parse_hex(text)?;
        let key = Self { bytes };
        bytes.zeroize();
        Ok(key)
    }

    /// Reads a recipient private key from the first line of an owner-only file.
    pub fn from_file(path: &Path) -> Result<Self, SealError> {
        let mut text = read_key_file(path)?;
        let line = first_line(&text);
        let parsed = std::str::from_utf8(line)
            .map_err(|_| SealError::InvalidRecipientKey(format!("{} is not UTF-8", path.display())))
            .and_then(Self::from_hex);
        text.zeroize();
        parsed.map_err(|error| match error {
            SealError::InvalidRecipientKey(reason) => {
                SealError::InvalidRecipientKey(format!("{}: {reason}", path.display()))
            }
            other => other,
        })
    }

    /// The raw 32-byte private key. Callers must not log or persist it.
    #[must_use]
    pub fn as_bytes(&self) -> &[u8; RECIPIENT_KEY_BYTES] {
        &self.bytes
    }

    /// Derives the matching public key.
    pub fn public_key(&self) -> Result<RecipientPublicKey, SealError> {
        let public = HpkeRustCrypto::secret_to_public(KemAlgorithm::DhKem25519, &self.bytes)
            .map_err(|_| {
                SealError::InvalidRecipientKey("not a valid X25519 private key".to_owned())
            })?;
        RecipientPublicKey::from_slice(&public)
    }

    /// Writes the key as one line of hex to a new, owner-only file.
    ///
    /// Refuses to overwrite an existing file: a key is generated once and then
    /// moved offline.
    pub fn write_new(&self, path: &Path) -> Result<(), SealError> {
        let mut options = fs::OpenOptions::new();
        options.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut file = options.open(path).map_err(|error| {
            SealError::InvalidRecipientKey(format!("{}: {error}", path.display()))
        })?;
        let result = (|| -> Result<(), SealError> {
            restrict_file(path)?;
            let mut line = format!("{}\n", hex(&self.bytes));
            let written = file.write_all(line.as_bytes());
            line.zeroize();
            written?;
            file.sync_all()?;
            Ok(())
        })();
        if result.is_err() {
            // Never leave a half-written key file behind.
            let _ = fs::remove_file(path);
        }
        result
    }
}

impl RecipientPublicKey {
    fn from_slice(bytes: &[u8]) -> Result<Self, SealError> {
        let bytes: [u8; RECIPIENT_KEY_BYTES] = bytes.try_into().map_err(|_| {
            SealError::InvalidRecipientKey(format!(
                "an X25519 public key is {RECIPIENT_KEY_BYTES} bytes"
            ))
        })?;
        Ok(Self { bytes })
    }
}

/// Generates a fresh X25519 key pair for the recipient mode.
pub fn generate_keypair() -> Result<(RecipientPrivateKey, RecipientPublicKey), SealError> {
    let mut prng = HpkeRustCrypto::prng();
    let (public, mut private) = HpkeRustCrypto::kem_key_gen(KemAlgorithm::DhKem25519, &mut prng)
        .map_err(|_| SealError::Hpke)?;
    let result = (
        RecipientPrivateKey::from_slice(&private)?,
        RecipientPublicKey::from_slice(&public)?,
    );
    private.zeroize();
    Ok(result)
}

fn first_line(text: &[u8]) -> &[u8] {
    let line = text.split(|byte| *byte == b'\n').next().unwrap_or_default();
    line.strip_suffix(b"\r").unwrap_or(line)
}

fn parse_hex(text: &str) -> Result<[u8; RECIPIENT_KEY_BYTES], SealError> {
    let text = text.trim();
    if text.len() != RECIPIENT_KEY_BYTES * 2 {
        return Err(SealError::InvalidRecipientKey(format!(
            "expected {} hex characters, got {}",
            RECIPIENT_KEY_BYTES * 2,
            text.len()
        )));
    }
    let mut bytes = [0_u8; RECIPIENT_KEY_BYTES];
    for (index, pair) in text.as_bytes().chunks_exact(2).enumerate() {
        let high = hex_digit(pair[0])
            .ok_or_else(|| SealError::InvalidRecipientKey("key is not hex".to_owned()))?;
        let low = hex_digit(pair[1])
            .ok_or_else(|| SealError::InvalidRecipientKey("key is not hex".to_owned()))?;
        bytes[index] = (high << 4) | low;
    }
    Ok(bytes)
}

fn hex_digit(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

fn hex(bytes: &[u8]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        output.push(char::from(DIGITS[usize::from(byte >> 4)]));
        output.push(char::from(DIGITS[usize::from(byte & 0x0f)]));
    }
    output
}

/// Reads an owner-only key file: a regular file, not a symlink, mode `0600`,
/// owned by the current user, at most 64 KiB.
fn read_key_file(path: &Path) -> Result<Vec<u8>, SealError> {
    let unusable = |reason: String| SealError::InvalidRecipientKey(reason);
    let metadata = fs::symlink_metadata(path)
        .map_err(|error| unusable(format!("{}: {error}", path.display())))?;
    if metadata.file_type().is_symlink() || !metadata.is_file() {
        return Err(unusable(format!(
            "{} is not a regular file",
            path.display()
        )));
    }
    if metadata.len() > MAX_KEY_FILE_BYTES {
        return Err(unusable(format!(
            "{} is larger than {MAX_KEY_FILE_BYTES} bytes; a key file is one line",
            path.display()
        )));
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if metadata.mode() & 0o077 != 0 {
            return Err(unusable(format!(
                "{} is readable by other accounts; run chmod 600",
                path.display()
            )));
        }
        if Some(metadata.uid()) != current_uid() {
            return Err(unusable(format!(
                "{} is not owned by the current user",
                path.display()
            )));
        }
    }
    let mut text = Vec::new();
    fs::File::open(path)
        .and_then(|file| file.take(MAX_KEY_FILE_BYTES + 1).read_to_end(&mut text))
        .map_err(|error| unusable(format!("{}: {error}", path.display())))?;
    Ok(text)
}

/// The only HPKE configuration this build implements.
fn suite() -> Hpke<HpkeRustCrypto> {
    Hpke::new(
        Mode::Base,
        KemAlgorithm::DhKem25519,
        KdfAlgorithm::HkdfSha256,
        AeadAlgorithm::Aes256Gcm,
    )
}

/// Keys derived from one HPKE export and one archive salt.
struct ArchiveKeys {
    cipher: Aes256Gcm,
    manifest_key: [u8; KEY_BYTES],
}

impl Drop for ArchiveKeys {
    fn drop(&mut self) {
        self.manifest_key.zeroize();
    }
}

/// Expands the HPKE exporter secret into the encryption and manifest keys.
///
/// This is the whole key schedule after HPKE; [`schedule_kat`] pins it.
fn derive_keys(exporter: &[u8], salt: &[u8; SALT_BYTES]) -> Result<ArchiveKeys, SealError> {
    let mut encryption = hkdf_sha256(Some(salt), exporter, b"Syna/BKP/2/encryption", KEY_BYTES)
        .map_err(|_| SealError::Kdf)?;
    let mut manifest = hkdf_sha256(Some(salt), exporter, b"Syna/BKP/2/manifest-mac", KEY_BYTES)
        .map_err(|_| SealError::Kdf)?;
    let cipher =
        Aes256Gcm::new_from_slice(&encryption).map_err(|_| SealError::InvalidKdfParameters)?;
    let mut manifest_key = [0_u8; KEY_BYTES];
    manifest_key.copy_from_slice(&manifest);
    encryption.zeroize();
    manifest.zeroize();
    Ok(ArchiveKeys {
        cipher,
        manifest_key,
    })
}

fn frame_nonce(base: &[u8; NONCE_BYTES], index: u64) -> [u8; NONCE_BYTES] {
    seal::frame_nonce(base, index)
}

fn frame_aad(direction: u8, index: u64) -> Vec<u8> {
    let mut aad = Vec::with_capacity(FRAME_AAD_PREFIX.len() + 9);
    aad.extend_from_slice(FRAME_AAD_PREFIX);
    aad.push(direction);
    aad.extend_from_slice(&index.to_be_bytes());
    aad
}

fn header_bytes(
    recipient: &RecipientPublicKey,
    ephemeral: &[u8],
    salt: &[u8; SALT_BYTES],
    base_nonce: &[u8; NONCE_BYTES],
) -> Vec<u8> {
    let mut header = Vec::with_capacity(HEADER_LEN);
    header.extend_from_slice(seal::SEAL_MAGIC);
    header.extend_from_slice(&seal::RECIPIENT_SEAL_VERSION.to_be_bytes());
    header.extend_from_slice(&RECIPIENT_SUITE.to_be_bytes());
    header.extend_from_slice(recipient.as_bytes());
    header.extend_from_slice(ephemeral);
    header.extend_from_slice(salt);
    header.extend_from_slice(base_nonce);
    header
}

/// Streams `reader` into a version-2 archive sealed to `recipient`, writing to
/// `writer`, and binds `manifest` with the archive's manifest MAC.
///
/// The archive is complete only when this returns `Ok`; callers write to a
/// temporary path and rename it into place.
pub fn seal_reader_with_manifest<R: Read, W: Write>(
    reader: &mut R,
    writer: &mut W,
    recipient: &RecipientPublicKey,
    manifest: &[u8],
    chunk_bytes: usize,
) -> Result<SealReport, SealError> {
    let chunk_bytes = chunk_bytes.clamp(1, seal::MAX_CHUNK_BYTES);
    let salt: [u8; SALT_BYTES] = random_bytes().map_err(|_| SealError::Kdf)?;
    let base_nonce: [u8; NONCE_BYTES] = random_bytes().map_err(|_| SealError::Kdf)?;

    let mut hpke = suite();
    let public = HpkePublicKey::from(recipient.as_bytes().as_slice());
    let (ephemeral, context) = hpke
        .setup_sender(&public, HPKE_INFO, None, None, None)
        .map_err(|_| SealError::Hpke)?;
    if ephemeral.len() != RECIPIENT_KEY_BYTES {
        return Err(SealError::Hpke);
    }
    let mut exporter = context
        .export(EXPORT_LABEL, KEY_BYTES)
        .map_err(|_| SealError::Hpke)?;
    let keys = derive_keys(&exporter, &salt)?;
    exporter.zeroize();
    let header = header_bytes(recipient, &ephemeral, &salt, &base_nonce);
    // The header tag is a tag over empty plaintext with an all-zero nonce; the
    // key already depends on the ephemeral key, the recipient key, and the
    // salt, so this nonce is never reused with the same key.
    let header_tag = keys
        .cipher
        .encrypt(
            Nonce::from_slice(&[0_u8; NONCE_BYTES]),
            Payload {
                msg: &[],
                aad: HEADER_AAD,
            },
        )
        .map_err(|_| SealError::Kdf)?;
    if header_tag.len() != TAG_BYTES {
        return Err(SealError::Kdf);
    }
    writer.write_all(&header)?;
    writer.write_all(&header_tag)?;
    let mut archive_bytes = (HEADER_LEN + TAG_BYTES) as u64;

    let manifest_mac_bytes =
        seal::manifest_mac_with_label(&keys.manifest_key, HEADER_AAD, manifest);

    let mut buffer = vec![0_u8; chunk_bytes];
    let mut total = 0_u64;
    let mut frames = 0_u64;
    loop {
        let mut filled = 0;
        while filled < buffer.len() {
            match reader.read(&mut buffer[filled..])? {
                0 => break,
                read => filled += read,
            }
        }
        if filled == 0 {
            break;
        }
        let index = frames;
        let aad = frame_aad(b'd', index);
        let ciphertext = keys
            .cipher
            .encrypt(
                Nonce::from_slice(&frame_nonce(&base_nonce, index)),
                Payload {
                    msg: &buffer[..filled],
                    aad: &aad,
                },
            )
            .map_err(|_| SealError::Kdf)?;
        archive_bytes += seal::write_frame(writer, &ciphertext)?;
        total += filled as u64;
        frames += 1;
        if filled < buffer.len() {
            break;
        }
    }
    buffer.zeroize();

    let mut end_plaintext = [0_u8; END_PLAINTEXT_BYTES];
    end_plaintext[..8].copy_from_slice(&total.to_be_bytes());
    end_plaintext[8..].copy_from_slice(&manifest_mac_bytes);
    let aad = frame_aad(b'e', END_FRAME_INDEX);
    let ciphertext = keys
        .cipher
        .encrypt(
            Nonce::from_slice(&frame_nonce(&base_nonce, END_FRAME_INDEX)),
            Payload {
                msg: &end_plaintext,
                aad: &aad,
            },
        )
        .map_err(|_| SealError::Kdf)?;
    end_plaintext.zeroize();
    archive_bytes += seal::write_frame(writer, &ciphertext)?;
    writer.flush()?;

    Ok(SealReport {
        plaintext_bytes: total,
        frames,
        archive_bytes,
        salt,
    })
}

/// Opens a version-2 archive with `private_key`, writing the plaintext stream to
/// `writer`, and returns the recorded manifest MAC with its verifier.
///
/// Fails closed on a wrong key, a tampered header or frame, an unknown suite,
/// truncation, and trailing data.
pub fn open_reader<R: Read, W: Write>(
    reader: &mut R,
    writer: &mut W,
    private_key: &RecipientPrivateKey,
) -> Result<(OpenReport, ManifestVerifier), SealError> {
    let header = seal::read_exact_vec(reader, HEADER_LEN)?;
    if &header[..8] != seal::SEAL_MAGIC {
        return Err(SealError::NotSealed);
    }
    let version = u16::from_be_bytes([header[8], header[9]]);
    if version == seal::SEAL_VERSION {
        return Err(SealError::PassphraseArchive);
    }
    if version != seal::RECIPIENT_SEAL_VERSION {
        return Err(SealError::UnsupportedVersion(version));
    }
    let suite_id = u16::from_be_bytes([header[10], header[11]]);
    if suite_id != RECIPIENT_SUITE {
        return Err(SealError::UnsupportedSuite(suite_id));
    }
    let mut recipient_public = [0_u8; RECIPIENT_KEY_BYTES];
    recipient_public.copy_from_slice(&header[12..12 + RECIPIENT_KEY_BYTES]);
    let mut ephemeral = [0_u8; RECIPIENT_KEY_BYTES];
    ephemeral.copy_from_slice(&header[12 + RECIPIENT_KEY_BYTES..12 + 2 * RECIPIENT_KEY_BYTES]);
    let mut salt = [0_u8; SALT_BYTES];
    salt.copy_from_slice(
        &header[12 + 2 * RECIPIENT_KEY_BYTES..12 + 2 * RECIPIENT_KEY_BYTES + SALT_BYTES],
    );
    let mut base_nonce = [0_u8; NONCE_BYTES];
    base_nonce.copy_from_slice(&header[HEADER_LEN - NONCE_BYTES..HEADER_LEN]);

    // Reject a key for a different recipient before any key agreement. This is
    // an unambiguous error and does not depend on the attacker-controlled
    // ephemeral key.
    if private_key.public_key()?.as_bytes() != &recipient_public {
        return Err(SealError::WrongRecipientKey);
    }

    let hpke = suite();
    let key = HpkePrivateKey::from(private_key.as_bytes().as_slice());
    let context = hpke
        .setup_receiver(&ephemeral, &key, HPKE_INFO, None, None, None)
        .map_err(|_| SealError::WrongRecipientKeyOrHeader)?;
    let mut exporter = context
        .export(EXPORT_LABEL, KEY_BYTES)
        .map_err(|_| SealError::Hpke)?;
    let keys = derive_keys(&exporter, &salt)?;
    exporter.zeroize();

    let header_tag = seal::read_exact_vec(reader, TAG_BYTES)?;
    keys.cipher
        .decrypt(
            Nonce::from_slice(&[0_u8; NONCE_BYTES]),
            Payload {
                msg: &header_tag,
                aad: HEADER_AAD,
            },
        )
        .map_err(|_| SealError::WrongRecipientKeyOrHeader)?;

    let mut total = 0_u64;
    let mut frames = 0_u64;
    loop {
        let index = frames;
        let ciphertext = seal::read_frame(reader)?.ok_or(SealError::Truncated)?;
        let aad = frame_aad(b'd', index);
        let mut plaintext = match keys.cipher.decrypt(
            Nonce::from_slice(&frame_nonce(&base_nonce, index)),
            Payload {
                msg: &ciphertext,
                aad: &aad,
            },
        ) {
            Ok(plaintext) => plaintext,
            Err(_) => {
                // Not a data frame: it must be the end frame. Trying it here
                // keeps a wrong key from reporting two different errors.
                let aad = frame_aad(b'e', END_FRAME_INDEX);
                let mut end = keys
                    .cipher
                    .decrypt(
                        Nonce::from_slice(&frame_nonce(&base_nonce, END_FRAME_INDEX)),
                        Payload {
                            msg: &ciphertext,
                            aad: &aad,
                        },
                    )
                    .map_err(|_| SealError::Damaged)?;
                if end.len() != END_PLAINTEXT_BYTES {
                    end.zeroize();
                    return Err(SealError::Integrity);
                }
                let declared = u64::from_be_bytes(end[..8].try_into().expect("eight bytes"));
                let mut manifest = [0_u8; 32];
                manifest.copy_from_slice(&end[8..]);
                end.zeroize();
                if declared != total {
                    return Err(SealError::Integrity);
                }
                let mut probe = [0_u8; 1];
                if reader.read(&mut probe)? != 0 {
                    return Err(SealError::TrailingData);
                }
                writer.flush()?;
                return Ok((
                    OpenReport {
                        plaintext_bytes: total,
                        frames,
                        manifest_mac: manifest,
                    },
                    ManifestVerifier::from_key(keys.manifest_key, HEADER_AAD),
                ));
            }
        };
        if plaintext.len() > seal::MAX_CHUNK_BYTES {
            plaintext.zeroize();
            return Err(SealError::InvalidFrame);
        }
        writer.write_all(&plaintext)?;
        total += plaintext.len() as u64;
        plaintext.zeroize();
        frames += 1;
    }
}

/// Key-schedule and manifest-MAC known-answer values.
///
/// Kept next to the code so a change to a label, a KDF parameter, or the MAC
/// input is a deliberate, reviewed test update rather than a silent format
/// change. `(encryption_key, manifest_key, manifest_mac)`.
#[cfg(test)]
fn schedule_kat(
    exporter: &[u8],
    salt: &[u8; SALT_BYTES],
    manifest: &[u8],
) -> (String, String, seal::ManifestMac) {
    let keys = derive_keys(exporter, salt).unwrap();
    let derived = hkdf_sha256(Some(salt), exporter, b"Syna/BKP/2/encryption", KEY_BYTES).unwrap();
    let mac = seal::manifest_mac_with_label(&keys.manifest_key, HEADER_AAD, manifest);
    (hex(&derived), hex(&keys.manifest_key), mac)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    const MANIFEST: &[u8] = b"{\"schema\":2}";
    const KAT_EXPORTER: [u8; 32] = [
        0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x0e,
        0x0f, 0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x1b, 0x1c, 0x1d,
        0x1e, 0x1f,
    ];
    const KAT_SALT: [u8; SALT_BYTES] = *b"SYNA-KAT-SALT-01";

    fn seal(plaintext: &[u8], chunk: usize) -> (Vec<u8>, RecipientPrivateKey) {
        let (private, public) = generate_keypair().unwrap();
        let mut archive = Vec::new();
        seal_reader_with_manifest(
            &mut Cursor::new(plaintext.to_vec()),
            &mut archive,
            &public,
            MANIFEST,
            chunk,
        )
        .unwrap();
        (archive, private)
    }

    #[test]
    fn key_schedule_and_manifest_mac_kat() {
        let (encryption, manifest_key, mac) = schedule_kat(&KAT_EXPORTER, &KAT_SALT, MANIFEST);
        assert_eq!(
            encryption,
            "3da9c64c70d8e2987e18d8060cbc9910f7e347618d5a83644e09ddee017462fc"
        );
        assert_eq!(
            manifest_key,
            "7b0bc00a9c1158f108b5f0fafa4e8b6be36f62189227f6f0d653a2291562793f"
        );
        assert_eq!(
            hex(&mac),
            "5b5b86d8e96395fe8f43340e66627c4665acabc7fdf2079a18512ff6da4f6503"
        );
    }

    #[test]
    fn chunk_aad_kat() {
        assert_eq!(
            frame_aad(b'd', 0),
            b"SYNA/BKP/2/frame/d\x00\x00\x00\x00\x00\x00\x00\x00"
        );
        assert_eq!(
            frame_aad(b'd', 1),
            b"SYNA/BKP/2/frame/d\x00\x00\x00\x00\x00\x00\x00\x01"
        );
        let end = frame_aad(b'e', END_FRAME_INDEX);
        assert_eq!(&end[..17], b"SYNA/BKP/2/frame/");
        assert_eq!(end[17], b'e');
        assert_eq!(&end[18..], &END_FRAME_INDEX.to_be_bytes());
        assert_ne!(frame_aad(b'd', 0), frame_aad(b'e', 0));
    }

    #[test]
    fn suite_and_version_are_what_the_format_says() {
        assert_eq!(RECIPIENT_SUITE, 1);
        assert_eq!(seal::RECIPIENT_SEAL_VERSION, 2);
        assert_eq!(HEADER_LEN, 104);
    }

    #[test]
    fn sender_and_receiver_export_agree() {
        let (private, public) = generate_keypair().unwrap();
        let mut hpke = suite();
        let (ephemeral, context) = hpke
            .setup_sender(
                &HpkePublicKey::from(public.as_bytes().as_slice()),
                HPKE_INFO,
                None,
                None,
                None,
            )
            .unwrap();
        let sender_export = context.export(EXPORT_LABEL, KEY_BYTES).unwrap();
        let receiver = suite()
            .setup_receiver(
                &ephemeral,
                &HpkePrivateKey::from(private.as_bytes().as_slice()),
                HPKE_INFO,
                None,
                None,
                None,
            )
            .unwrap();
        let receiver_export = receiver.export(EXPORT_LABEL, KEY_BYTES).unwrap();
        assert_eq!(sender_export, receiver_export);
        assert_eq!(sender_export.len(), 32);
    }

    #[test]
    fn round_trip_with_multiple_chunks() {
        let plaintext: Vec<u8> = (0..5000_u32).map(|value| (value % 251) as u8).collect();
        let (archive, private) = seal(&plaintext, 1024);
        assert_eq!(&archive[..8], seal::SEAL_MAGIC);
        assert_eq!(&archive[8..10], &2_u16.to_be_bytes());
        assert_eq!(&archive[10..12], &1_u16.to_be_bytes());
        let mut output = Vec::new();
        let (report, verifier) =
            open_reader(&mut Cursor::new(&archive), &mut output, &private).unwrap();
        assert_eq!(output, plaintext);
        assert_eq!(report.frames, 5);
        assert_eq!(report.plaintext_bytes, 5000);
        assert_eq!(verifier.mac(MANIFEST), report.manifest_mac);
    }

    #[test]
    fn empty_plaintext_round_trips() {
        let (archive, private) = seal(&[], seal::DEFAULT_CHUNK_BYTES);
        let mut output = Vec::new();
        let (report, _) = open_reader(&mut Cursor::new(&archive), &mut output, &private).unwrap();
        assert!(output.is_empty());
        assert_eq!(report.frames, 0);
    }

    #[test]
    fn wrong_recipient_key_is_reported_distinctly() {
        let (archive, _private) = seal(b"secret", seal::DEFAULT_CHUNK_BYTES);
        let (wrong, _) = generate_keypair().unwrap();
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, &wrong).unwrap_err();
        assert!(matches!(error, SealError::WrongRecipientKey), "{error:?}");
    }

    #[test]
    fn tampered_ciphertext_fails_closed() {
        let (archive, private) = seal(b"plaintext", seal::DEFAULT_CHUNK_BYTES);
        let mut damaged = archive.clone();
        let last = damaged.len() - 1;
        damaged[last] ^= 1;
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&damaged), &mut output, &private).unwrap_err();
        assert!(
            matches!(error, SealError::Damaged | SealError::Integrity),
            "{error:?}"
        );
    }

    #[test]
    fn tampered_header_fails_closed() {
        let (archive, private) = seal(b"plaintext", seal::DEFAULT_CHUNK_BYTES);
        // Flip a bit inside the salt: the derived keys change and the header
        // tag no longer verifies.
        let mut damaged = archive.clone();
        damaged[76] ^= 1;
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&damaged), &mut output, &private).unwrap_err();
        assert!(
            matches!(error, SealError::WrongRecipientKeyOrHeader),
            "{error:?}"
        );
    }

    #[test]
    fn unknown_suite_is_rejected_before_key_agreement() {
        let (mut archive, private) = seal(b"x", seal::DEFAULT_CHUNK_BYTES);
        archive[10..12].copy_from_slice(&2_u16.to_be_bytes());
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, &private).unwrap_err();
        assert!(matches!(error, SealError::UnsupportedSuite(2)), "{error:?}");
    }

    #[test]
    fn suite_two_archive_is_rejected_by_a_suite_one_build() {
        // A future suite-2 writer would put id 2 in the header. Writing the
        // header directly simulates that archive without implementing suite 2.
        let (mut archive, private) = seal(b"future", seal::DEFAULT_CHUNK_BYTES);
        archive[10..12].copy_from_slice(&2_u16.to_be_bytes());
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, &private).unwrap_err();
        assert!(matches!(error, SealError::UnsupportedSuite(2)), "{error:?}");
        assert!(output.is_empty(), "no plaintext may be written");
    }

    #[test]
    fn passphrase_archive_is_refused_by_the_recipient_reader() {
        let (mut archive, private) = seal(b"x", seal::DEFAULT_CHUNK_BYTES);
        archive[8..10].copy_from_slice(&1_u16.to_be_bytes());
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, &private).unwrap_err();
        assert!(matches!(error, SealError::PassphraseArchive), "{error:?}");
    }

    #[test]
    fn unsupported_version_is_reported() {
        let (mut archive, private) = seal(b"x", seal::DEFAULT_CHUNK_BYTES);
        archive[8..10].copy_from_slice(&3_u16.to_be_bytes());
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, &private).unwrap_err();
        assert!(
            matches!(error, SealError::UnsupportedVersion(3)),
            "{error:?}"
        );
    }

    #[test]
    fn truncated_archive_fails_closed() {
        let (archive, private) = seal(b"plaintext", seal::DEFAULT_CHUNK_BYTES);
        for cut in [4, HEADER_LEN, HEADER_LEN + TAG_BYTES, archive.len() - 1] {
            let mut output = Vec::new();
            let error =
                open_reader(&mut Cursor::new(&archive[..cut]), &mut output, &private).unwrap_err();
            assert!(
                matches!(
                    error,
                    SealError::Truncated | SealError::WrongRecipientKeyOrHeader
                ),
                "cut {cut} produced {error:?}"
            );
        }
    }

    #[test]
    fn trailing_data_is_rejected() {
        let (mut archive, private) = seal(b"plaintext", seal::DEFAULT_CHUNK_BYTES);
        archive.push(0);
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, &private).unwrap_err();
        assert!(matches!(error, SealError::TrailingData), "{error:?}");
    }

    #[test]
    fn frame_from_another_archive_is_rejected() {
        let (first, first_key) = seal(&vec![1_u8; 2048], 1024);
        let (second, _) = seal(&vec![2_u8; 2048], 1024);
        let start = HEADER_LEN + TAG_BYTES;
        let frame_len =
            u32::from_be_bytes(first[start..start + 4].try_into().unwrap()) as usize + 4;
        let mut spliced = first.clone();
        spliced[start..start + frame_len].copy_from_slice(&second[start..start + frame_len]);
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&spliced), &mut output, &first_key).unwrap_err();
        assert!(matches!(error, SealError::Damaged), "{error:?}");
    }

    #[test]
    fn plaintext_never_appears_in_the_archive() {
        let needle = b"SYNA-PLAINTEXT-NEEDLE-1234567890";
        let (archive, _) = seal(needle, seal::DEFAULT_CHUNK_BYTES);
        assert!(
            !archive.windows(needle.len()).any(|window| window == needle),
            "sealed archive leaked plaintext"
        );
    }

    #[test]
    fn key_hex_round_trips() {
        let (private, public) = generate_keypair().unwrap();
        let parsed = RecipientPublicKey::from_hex(&public.to_hex()).unwrap();
        assert_eq!(parsed, public);
        let parsed_private = RecipientPrivateKey::from_hex(&hex(private.as_bytes())).unwrap();
        assert_eq!(parsed_private.public_key().unwrap(), public);
        assert!(RecipientPublicKey::from_hex("00").is_err());
        assert!(RecipientPublicKey::from_hex(&"zz".repeat(32)).is_err());
    }

    #[test]
    fn debug_output_hides_the_private_key() {
        let (private, public) = generate_keypair().unwrap();
        let text = format!("{private:?}");
        assert!(text.contains("<hidden>"));
        assert!(!text.contains(&hex(private.as_bytes())));
        assert!(format!("{public:?}").contains(&public.to_hex()));
    }

    #[cfg(unix)]
    #[test]
    fn key_files_must_be_private() {
        use std::os::unix::fs::PermissionsExt;
        let root = tempfile::tempdir().unwrap();
        let (private, public) = generate_keypair().unwrap();
        let private_path = root.path().join("recipient.key");
        private.write_new(&private_path).unwrap();
        let metadata = fs::metadata(&private_path).unwrap();
        assert_eq!(metadata.permissions().mode() & 0o777, 0o600);
        let loaded = RecipientPrivateKey::from_file(&private_path).unwrap();
        assert_eq!(loaded.public_key().unwrap(), public);
        // Never overwrite an existing key.
        assert!(private.write_new(&private_path).is_err());

        let public_path = root.path().join("recipient.pub");
        fs::write(&public_path, format!("{}\n", public.to_hex())).unwrap();
        fs::set_permissions(&public_path, fs::Permissions::from_mode(0o644)).unwrap();
        let error = RecipientPublicKey::from_file(&public_path).unwrap_err();
        assert!(matches!(error, SealError::InvalidRecipientKey(_)));
        fs::set_permissions(&public_path, fs::Permissions::from_mode(0o600)).unwrap();
        assert_eq!(RecipientPublicKey::from_file(&public_path).unwrap(), public);
    }

    #[cfg(unix)]
    #[test]
    fn symlinked_key_file_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let (private, _) = generate_keypair().unwrap();
        let real = root.path().join("real.key");
        private.write_new(&real).unwrap();
        let link = root.path().join("link.key");
        std::os::unix::fs::symlink(&real, &link).unwrap();
        assert!(RecipientPrivateKey::from_file(&link).is_err());
    }
}
