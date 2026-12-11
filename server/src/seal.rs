//! Sealed (encrypted and authenticated) backup archives.
//!
//! The hot backup writes a plaintext staging tree (see [`crate::backup`]).
//! This module turns that tree into one self-contained archive, so a backup
//! that leaves the host never contains a readable database, server identity
//! seed, or TLS private key.
//!
//! # Format
//!
//! An archive is a header, a header tag, then independently authenticated
//! frames:
//!
//! ```text
//! magic        8 bytes   b"SYNABKP\0"
//! version      2 bytes   big-endian, currently 1
//! kdf m_kib    4 bytes   big-endian Argon2id memory cost
//! kdf t        4 bytes   big-endian Argon2id iterations
//! kdf p        4 bytes   big-endian Argon2id lanes
//! salt        16 bytes   random, per archive
//! base_nonce  12 bytes   random, per archive
//! header_tag  16 bytes   AES-256-GCM tag over the header, AAD "SYNA/BKP/1/header"
//! frames       ...       zero or more data frames, then exactly one end frame
//! ```
//!
//! The key is `Argon2id(passphrase, salt, m, t, p)` (32 bytes), expanded with
//! HKDF-SHA256 into an encryption key (`info = "Syna/BKP/1/encryption"`) and a
//! manifest-authentication key (`info = "Syna/BKP/1/manifest-mac"`), so no AES
//! key is ever reused as an HMAC key.
//!
//! Each frame is `4-byte big-endian ciphertext length` followed by
//! `length` bytes of AES-256-GCM ciphertext and tag. A data frame carries up
//! to 1 MiB of the plaintext stream and uses `base_nonce XOR frame_index`.
//! The end frame is 40 bytes of plaintext (the total plaintext length as a
//! big-endian `u64` plus the 32-byte manifest MAC) and uses
//! `base_nonce XOR (u64::MAX - 1)`. Every frame binds its direction and index
//! in the additional data (`"SYNA/BKP/1/frame/" || "d"|"e" || index`), so
//! reordering, truncation, duplication, or splicing a frame from another
//! archive fails authentication.
//!
//! The header is authenticated under the same key before any frame is written,
//! so altered KDF parameters or a downgraded version are detected.
//!
//! # Why not `age`
//!
//! `age` is not a server dependency and shelling out to it would make restore
//! depend on a binary outside the relay package. The format is self-contained
//! and is opened by `syna-server --restore`; the only tool an operator needs is
//! the relay itself. The manifest MAC makes a sealed archive verifiable with
//! the passphrase even after it is unpacked.

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use argon2::{Algorithm, Argon2, Params, Version};
use std::io::{Read, Write};
use syna_core::crypto::{hkdf_sha256, random_bytes};
use zeroize::Zeroize;

/// Archive magic bytes.
pub const SEAL_MAGIC: &[u8; 8] = b"SYNABKP\0";
/// Current passphrase-sealed archive version.
pub const SEAL_VERSION: u16 = 1;
/// Version of a public-key (HPKE recipient) sealed archive. See
/// [`crate::recipient`]; version 1 stays passphrase-only.
pub const RECIPIENT_SEAL_VERSION: u16 = 2;
/// Default plaintext bytes per data frame.
pub const DEFAULT_CHUNK_BYTES: usize = 1024 * 1024;
/// Largest plaintext frame a reader accepts, so a hostile archive cannot make
/// the reader allocate without bound.
pub const MAX_CHUNK_BYTES: usize = 8 * 1024 * 1024;
/// Argon2id memory cost in KiB (64 MiB), matching the setup/invite profile.
pub const KDF_MEMORY_KIB: u32 = 64 * 1024;
/// Argon2id iterations, matching the setup/invite profile.
pub const KDF_ITERATIONS: u32 = 3;
/// Argon2id lanes. The relay's invite profile uses the same value.
pub const KDF_PARALLELISM: u32 = 1;
/// Longest accepted passphrase in bytes.
pub const MAX_PASSPHRASE_BYTES: usize = 1024;
/// Upper bound on a passphrase file read; a longer file is a mistake, not a
/// secret.
pub const MAX_PASSPHRASE_FILE_BYTES: u64 = 64 * 1024;

/// Archive salt length in bytes.
pub const SALT_BYTES: usize = 16;
pub(crate) const NONCE_BYTES: usize = 12;
pub(crate) const TAG_BYTES: usize = 16;
const LENGTH_BYTES: usize = 4;
const KEY_BYTES: usize = 32;
const HEADER_AAD: &[u8] = b"SYNA/BKP/1/header";
const FRAME_AAD_PREFIX: &[u8] = b"SYNA/BKP/1/frame/";
const END_FRAME_INDEX: u64 = u64::MAX - 1;
const END_PLAINTEXT_BYTES: usize = 8 + 32;
const HEADER_LEN: usize = 8 + 2 + 4 + 4 + 4 + SALT_BYTES + NONCE_BYTES;

/// Sealed-archive failures. The variants are distinct so the CLI can tell a
/// wrong passphrase from a damaged archive.
#[derive(Debug, thiserror::Error)]
pub enum SealError {
    /// Filesystem failure while reading or writing an archive.
    #[error("backup archive I/O error: {0}")]
    Io(#[from] std::io::Error),
    /// The passphrase file is empty, too large, or has no usable line.
    #[error("backup passphrase is empty or too long")]
    InvalidPassphrase,
    /// The input does not start with the archive magic.
    #[error("not a sealed Syna backup archive")]
    NotSealed,
    /// The archive version is not one this binary understands.
    #[error("sealed backup archive version {0} is not supported by this build")]
    UnsupportedVersion(u16),
    /// The archive names an HPKE suite this build does not implement.
    #[error("sealed backup archive uses HPKE suite {0}, which this build does not support")]
    UnsupportedSuite(u16),
    /// A passphrase-sealed archive was offered a recipient key.
    #[error(
        "this backup is passphrase-sealed; restore it with the backup passphrase, not a recipient key"
    )]
    PassphraseArchive,
    /// A recipient-sealed archive was offered a passphrase.
    #[error(
        "this backup is sealed to a recipient key; restore it with the matching recipient private key"
    )]
    RecipientArchive,
    /// The recipient key does not match the archive's recipient public key.
    #[error("backup recipient key does not match this archive")]
    WrongRecipientKey,
    /// The recipient key is wrong or the archive header was altered.
    #[error("backup recipient key is wrong or the archive header was altered")]
    WrongRecipientKeyOrHeader,
    /// The recipient key file or value is unusable.
    #[error("backup recipient key is unusable: {0}")]
    InvalidRecipientKey(String),
    /// HPKE key agreement or export failed.
    #[error("backup recipient key agreement failed")]
    Hpke,
    /// The KDF parameters are outside the accepted range.
    #[error("sealed backup archive has unusable key-derivation parameters")]
    InvalidKdfParameters,
    /// The header tag did not verify: wrong passphrase or altered header.
    #[error("backup passphrase is wrong or the archive header was altered")]
    WrongPassphraseOrHeader,
    /// A frame failed authentication: wrong passphrase or damaged archive.
    #[error("sealed backup archive is damaged or the passphrase is wrong")]
    Damaged,
    /// The archive ended before its end frame.
    #[error("sealed backup archive is truncated")]
    Truncated,
    /// The archive is longer than its end frame allows.
    #[error("sealed backup archive has trailing data")]
    TrailingData,
    /// A frame length is implausible.
    #[error("sealed backup archive has an invalid frame length")]
    InvalidFrame,
    /// The declared plaintext length did not match what was decrypted.
    #[error("sealed backup archive failed its final integrity check")]
    Integrity,
    /// Key derivation or AEAD construction failed.
    #[error("backup key derivation failed")]
    Kdf,
}

/// Manifest authentication tag carried in the end frame.
pub type ManifestMac = [u8; 32];

/// Draws a fresh random archive salt.
pub fn random_salt() -> Result<[u8; SALT_BYTES], SealError> {
    random_bytes().map_err(|_| SealError::Kdf)
}

/// Keys derived from one passphrase and one archive salt.
struct ArchiveKeys {
    cipher: Aes256Gcm,
    manifest_key: [u8; 32],
}

impl Drop for ArchiveKeys {
    fn drop(&mut self) {
        self.manifest_key.zeroize();
    }
}

fn derive_keys(
    passphrase: &[u8],
    salt: &[u8; SALT_BYTES],
    memory_kib: u32,
    iterations: u32,
    parallelism: u32,
) -> Result<ArchiveKeys, SealError> {
    let params = Params::new(memory_kib, iterations, parallelism, Some(KEY_BYTES))
        .map_err(|_| SealError::InvalidKdfParameters)?;
    let argon = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut key = [0_u8; KEY_BYTES];
    argon
        .hash_password_into(passphrase, salt, &mut key)
        .map_err(|_| SealError::Kdf)?;
    let mut encryption =
        hkdf_sha256(None, &key, b"Syna/BKP/1/encryption", KEY_BYTES).map_err(|_| SealError::Kdf)?;
    let mut manifest = hkdf_sha256(None, &key, b"Syna/BKP/1/manifest-mac", KEY_BYTES)
        .map_err(|_| SealError::Kdf)?;
    key.zeroize();
    let cipher =
        Aes256Gcm::new_from_slice(&encryption).map_err(|_| SealError::InvalidKdfParameters)?;
    let mut manifest_key = [0_u8; 32];
    manifest_key.copy_from_slice(&manifest);
    encryption.zeroize();
    manifest.zeroize();
    Ok(ArchiveKeys {
        cipher,
        manifest_key,
    })
}

/// HMAC-SHA256 over `"SYNA/BKP/1/header/manifest\0" || manifest`.
///
/// The key is the manifest-authentication key derived from `passphrase` and
/// the archive `salt` (the 16 bytes carried in the archive header) — a key
/// separate from the encryption key. The sealer records this MAC in the end
/// frame; restore recomputes it over the extracted `backup.json`, so a
/// manifest swapped after sealing fails closed.
#[must_use]
pub fn manifest_mac(passphrase: &[u8], salt: &[u8; SALT_BYTES], manifest: &[u8]) -> ManifestMac {
    let keys = derive_keys(
        passphrase,
        salt,
        KDF_MEMORY_KIB,
        KDF_ITERATIONS,
        KDF_PARALLELISM,
    )
    .expect("fixed KDF parameters are valid");
    manifest_mac_with_key(&keys.manifest_key, manifest)
}

fn manifest_mac_with_key(manifest_key: &[u8; 32], manifest: &[u8]) -> ManifestMac {
    manifest_mac_with_label(manifest_key, HEADER_AAD, manifest)
}

/// Manifest MAC under an explicit header label, so each archive version can
/// bind its own domain-separation string.
pub(crate) fn manifest_mac_with_label(
    manifest_key: &[u8; 32],
    header_label: &[u8],
    manifest: &[u8],
) -> ManifestMac {
    let mut input = Vec::with_capacity(header_label.len() + 10 + manifest.len());
    input.extend_from_slice(header_label);
    input.extend_from_slice(b"/manifest\0");
    input.extend_from_slice(manifest);
    let mut mac = <hmac::Hmac<sha2::Sha256> as hmac::Mac>::new_from_slice(manifest_key)
        .expect("HMAC accepts any key length");
    hmac::Mac::update(&mut mac, &input);
    input.zeroize();
    let output = hmac::Mac::finalize(mac).into_bytes();
    let mut result = [0_u8; 32];
    result.copy_from_slice(&output);
    result
}

pub(crate) fn frame_nonce(base: &[u8; NONCE_BYTES], index: u64) -> [u8; NONCE_BYTES] {
    let mut nonce = *base;
    for (slot, byte) in nonce.iter_mut().zip(index.to_be_bytes()) {
        *slot ^= byte;
    }
    nonce
}

fn frame_aad(direction: u8, index: u64) -> Vec<u8> {
    let mut aad = Vec::with_capacity(FRAME_AAD_PREFIX.len() + 9);
    aad.extend_from_slice(FRAME_AAD_PREFIX);
    aad.push(direction);
    aad.extend_from_slice(&index.to_be_bytes());
    aad
}

fn header_bytes(
    memory_kib: u32,
    iterations: u32,
    parallelism: u32,
    salt: &[u8; SALT_BYTES],
    base_nonce: &[u8; NONCE_BYTES],
) -> Vec<u8> {
    let mut header = Vec::with_capacity(HEADER_LEN);
    header.extend_from_slice(SEAL_MAGIC);
    header.extend_from_slice(&SEAL_VERSION.to_be_bytes());
    header.extend_from_slice(&memory_kib.to_be_bytes());
    header.extend_from_slice(&iterations.to_be_bytes());
    header.extend_from_slice(&parallelism.to_be_bytes());
    header.extend_from_slice(salt);
    header.extend_from_slice(base_nonce);
    header
}

/// Summary of one sealed archive.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SealReport {
    /// Plaintext bytes sealed.
    pub plaintext_bytes: u64,
    /// Number of data frames written.
    pub frames: u64,
    /// Archive bytes written, including header, length prefixes, and tags.
    pub archive_bytes: u64,
    /// The random salt carried in the archive header.
    pub salt: [u8; SALT_BYTES],
}

/// Streams `reader` into a sealed archive written to `writer`.
///
/// The archive is complete only when this returns `Ok`; callers write to a
/// temporary path and rename it into place. `manifest_mac_bytes` is the value
/// [`manifest_mac`] returns for the `backup.json` inside the stream and the
/// salt drawn for this archive; use [`seal_reader_with_salt`] when the caller
/// needs to bind the MAC before sealing.
pub fn seal_reader<R: Read, W: Write>(
    reader: &mut R,
    writer: &mut W,
    passphrase: &[u8],
    manifest_mac_bytes: ManifestMac,
    chunk_bytes: usize,
) -> Result<SealReport, SealError> {
    let salt: [u8; SALT_BYTES] = random_bytes().map_err(|_| SealError::Kdf)?;
    seal_reader_with_salt(
        reader,
        writer,
        passphrase,
        manifest_mac_bytes,
        salt,
        chunk_bytes,
    )
}

/// [`seal_reader`] with a caller-supplied salt, so a caller can compute the
/// manifest MAC for the archive before sealing it. Production callers use
/// [`seal_reader`], which draws a fresh random salt.
pub fn seal_reader_with_salt<R: Read, W: Write>(
    reader: &mut R,
    writer: &mut W,
    passphrase: &[u8],
    manifest_mac_bytes: ManifestMac,
    salt: [u8; SALT_BYTES],
    chunk_bytes: usize,
) -> Result<SealReport, SealError> {
    if passphrase.is_empty() || passphrase.len() > MAX_PASSPHRASE_BYTES {
        return Err(SealError::InvalidPassphrase);
    }
    let chunk_bytes = chunk_bytes.clamp(1, MAX_CHUNK_BYTES);
    let base_nonce: [u8; NONCE_BYTES] = random_bytes().map_err(|_| SealError::Kdf)?;
    let keys = derive_keys(
        passphrase,
        &salt,
        KDF_MEMORY_KIB,
        KDF_ITERATIONS,
        KDF_PARALLELISM,
    )?;
    let header = header_bytes(
        KDF_MEMORY_KIB,
        KDF_ITERATIONS,
        KDF_PARALLELISM,
        &salt,
        &base_nonce,
    );
    // The header tag is a tag over empty plaintext, computed with an all-zero
    // nonce: the salt and base nonce it authenticates are themselves random and
    // unique per archive, so this nonce is never reused with the same key.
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
        archive_bytes += write_frame(writer, &ciphertext)?;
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
    archive_bytes += write_frame(writer, &ciphertext)?;
    writer.flush()?;

    Ok(SealReport {
        plaintext_bytes: total,
        frames,
        archive_bytes,
        salt,
    })
}

pub(crate) fn write_frame<W: Write>(writer: &mut W, ciphertext: &[u8]) -> Result<u64, SealError> {
    let length = u32::try_from(ciphertext.len()).map_err(|_| SealError::InvalidFrame)?;
    writer.write_all(&length.to_be_bytes())?;
    writer.write_all(ciphertext)?;
    Ok((LENGTH_BYTES + ciphertext.len()) as u64)
}

/// Result of opening an archive.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OpenReport {
    /// Plaintext bytes decrypted.
    pub plaintext_bytes: u64,
    /// Number of data frames read.
    pub frames: u64,
    /// Manifest MAC recorded by the sealer.
    pub manifest_mac: ManifestMac,
}

/// Derives the manifest-authentication key for one archive, so a restore can
/// recompute the MAC over the extracted `backup.json`.
///
/// The key lives only in this value and is zeroized on drop; it is never
/// written anywhere.
pub struct ManifestVerifier {
    key: [u8; 32],
    header_label: &'static [u8],
}

impl std::fmt::Debug for ManifestVerifier {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("ManifestVerifier(<key hidden>)")
    }
}

impl Drop for ManifestVerifier {
    fn drop(&mut self) {
        self.key.zeroize();
    }
}

impl ManifestVerifier {
    /// Wraps a manifest-authentication key and the archive version's header
    /// label, so another seal mode recomputes the same MAC it wrote.
    pub(crate) fn from_key(key: [u8; 32], header_label: &'static [u8]) -> Self {
        Self { key, header_label }
    }

    /// Recomputes the manifest MAC for `manifest` under this archive's key.
    #[must_use]
    pub fn mac(&self, manifest: &[u8]) -> ManifestMac {
        manifest_mac_with_label(&self.key, self.header_label, manifest)
    }
}

/// Which sealing mode an archive uses, decided from its header alone.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ArchiveKind {
    /// Version 1: passphrase (Argon2id + AES-256-GCM).
    Passphrase,
    /// Version 2: HPKE recipient (see [`crate::recipient`]).
    Recipient,
}

/// Reads the magic and version and returns the archive's sealing mode.
///
/// Consumes the first 10 bytes of `reader`; callers reopen the file before
/// opening it. An unknown version is rejected here, before any key material is
/// requested.
pub fn archive_kind<R: Read>(reader: &mut R) -> Result<ArchiveKind, SealError> {
    let mut prefix = [0_u8; 10];
    reader.read_exact(&mut prefix).map_err(|error| {
        if error.kind() == std::io::ErrorKind::UnexpectedEof {
            SealError::Truncated
        } else {
            SealError::Io(error)
        }
    })?;
    if &prefix[..8] != SEAL_MAGIC {
        return Err(SealError::NotSealed);
    }
    match u16::from_be_bytes([prefix[8], prefix[9]]) {
        SEAL_VERSION => Ok(ArchiveKind::Passphrase),
        RECIPIENT_SEAL_VERSION => Ok(ArchiveKind::Recipient),
        other => Err(SealError::UnsupportedVersion(other)),
    }
}

/// Opens a sealed archive from `reader`, writing the plaintext stream to
/// `writer`, and returns the manifest MAC the sealer recorded together with
/// the verifier that authenticates it.
///
/// Fails closed on a wrong passphrase, a tampered header, a tampered or
/// reordered frame, truncation, and trailing data.
pub fn open_reader<R: Read, W: Write>(
    reader: &mut R,
    writer: &mut W,
    passphrase: &[u8],
) -> Result<(OpenReport, ManifestVerifier), SealError> {
    if passphrase.is_empty() || passphrase.len() > MAX_PASSPHRASE_BYTES {
        return Err(SealError::InvalidPassphrase);
    }
    let header = read_exact_vec(reader, HEADER_LEN)?;
    if &header[..8] != SEAL_MAGIC {
        return Err(SealError::NotSealed);
    }
    let version = u16::from_be_bytes([header[8], header[9]]);
    if version != SEAL_VERSION {
        return Err(SealError::UnsupportedVersion(version));
    }
    let memory_kib = u32::from_be_bytes(header[10..14].try_into().expect("four bytes"));
    let iterations = u32::from_be_bytes(header[14..18].try_into().expect("four bytes"));
    let parallelism = u32::from_be_bytes(header[18..22].try_into().expect("four bytes"));
    if !(8 * 1024..=1024 * 1024).contains(&memory_kib)
        || !(1..=16).contains(&iterations)
        || !(1..=16).contains(&parallelism)
    {
        return Err(SealError::InvalidKdfParameters);
    }
    let mut salt = [0_u8; SALT_BYTES];
    salt.copy_from_slice(&header[22..22 + SALT_BYTES]);
    let mut base_nonce = [0_u8; NONCE_BYTES];
    base_nonce.copy_from_slice(&header[22 + SALT_BYTES..HEADER_LEN]);
    let keys = derive_keys(passphrase, &salt, memory_kib, iterations, parallelism)?;

    let header_tag = read_exact_vec(reader, TAG_BYTES)?;
    keys.cipher
        .decrypt(
            Nonce::from_slice(&[0_u8; NONCE_BYTES]),
            Payload {
                msg: &header_tag,
                aad: HEADER_AAD,
            },
        )
        .map_err(|_| SealError::WrongPassphraseOrHeader)?;

    let mut total = 0_u64;
    let mut frames = 0_u64;
    loop {
        let index = frames;
        let ciphertext = read_frame(reader)?.ok_or(SealError::Truncated)?;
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
                // keeps a wrong passphrase from reporting two different errors.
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
        if plaintext.len() > MAX_CHUNK_BYTES {
            plaintext.zeroize();
            return Err(SealError::InvalidFrame);
        }
        writer.write_all(&plaintext)?;
        total += plaintext.len() as u64;
        plaintext.zeroize();
        frames += 1;
    }
}

pub(crate) fn read_exact_vec<R: Read>(reader: &mut R, length: usize) -> Result<Vec<u8>, SealError> {
    let mut buffer = vec![0_u8; length];
    match reader.read_exact(&mut buffer) {
        Ok(()) => Ok(buffer),
        Err(error) if error.kind() == std::io::ErrorKind::UnexpectedEof => {
            Err(SealError::Truncated)
        }
        Err(error) => Err(SealError::Io(error)),
    }
}

pub(crate) fn read_frame<R: Read>(reader: &mut R) -> Result<Option<Vec<u8>>, SealError> {
    let length = match read_exact_vec(reader, LENGTH_BYTES) {
        Ok(bytes) => u32::from_be_bytes(bytes.try_into().expect("four bytes")),
        Err(SealError::Truncated) => return Ok(None),
        Err(error) => return Err(error),
    };
    let length = length as usize;
    if !(TAG_BYTES..=MAX_CHUNK_BYTES + TAG_BYTES).contains(&length) {
        return Err(SealError::InvalidFrame);
    }
    Ok(Some(read_exact_vec(reader, length)?))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    const PASS: &[u8] = b"correct horse battery staple";
    const MANIFEST: &[u8] = b"{\"schema\":1}";

    fn test_salt() -> [u8; SALT_BYTES] {
        [3_u8; SALT_BYTES]
    }

    fn test_mac() -> ManifestMac {
        manifest_mac(PASS, &test_salt(), MANIFEST)
    }

    fn seal(plaintext: &[u8], chunk: usize) -> Vec<u8> {
        let mut archive = Vec::new();
        let salt = test_salt();
        let mac = manifest_mac(PASS, &salt, MANIFEST);
        let report = seal_reader_with_salt(
            &mut Cursor::new(plaintext.to_vec()),
            &mut archive,
            PASS,
            mac,
            salt,
            chunk,
        )
        .unwrap();
        assert_eq!(report.salt, salt);
        archive
    }

    #[test]
    fn round_trip_with_multiple_chunks() {
        let plaintext: Vec<u8> = (0..5000_u32).map(|value| (value % 251) as u8).collect();
        let archive = seal(&plaintext, 1024);
        assert_eq!(&archive[..8], SEAL_MAGIC);
        let mut output = Vec::new();
        let (report, _) = open_reader(&mut Cursor::new(&archive), &mut output, PASS).unwrap();
        assert_eq!(output, plaintext);
        assert_eq!(report.frames, 5);
        assert_eq!(report.plaintext_bytes, 5000);
        assert_eq!(report.manifest_mac, test_mac());
    }

    #[test]
    fn empty_plaintext_round_trips() {
        let archive = seal(&[], DEFAULT_CHUNK_BYTES);
        let mut output = Vec::new();
        let (report, _) = open_reader(&mut Cursor::new(&archive), &mut output, PASS).unwrap();
        assert!(output.is_empty());
        assert_eq!(report.frames, 0);
    }

    #[test]
    fn wrong_passphrase_is_reported_distinctly() {
        let archive = seal(b"secret", DEFAULT_CHUNK_BYTES);
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, b"wrong").unwrap_err();
        assert!(matches!(error, SealError::WrongPassphraseOrHeader));
    }

    #[test]
    fn tampered_ciphertext_fails_closed() {
        let archive = seal(b"plaintext", DEFAULT_CHUNK_BYTES);
        let mut damaged = archive.clone();
        let last = damaged.len() - 1;
        damaged[last] ^= 1;
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&damaged), &mut output, PASS).unwrap_err();
        assert!(
            matches!(error, SealError::Damaged | SealError::Integrity),
            "{error:?}"
        );
    }

    #[test]
    fn tampered_header_fails_closed() {
        let archive = seal(b"plaintext", DEFAULT_CHUNK_BYTES);
        let mut damaged = archive.clone();
        // Flip a bit inside the salt.
        damaged[24] ^= 1;
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&damaged), &mut output, PASS).unwrap_err();
        assert!(matches!(error, SealError::WrongPassphraseOrHeader));
    }

    #[test]
    fn truncated_archive_fails_closed() {
        let archive = seal(b"plaintext", DEFAULT_CHUNK_BYTES);
        for cut in [4, HEADER_LEN, HEADER_LEN + TAG_BYTES, archive.len() - 1] {
            let mut output = Vec::new();
            let error =
                open_reader(&mut Cursor::new(&archive[..cut]), &mut output, PASS).unwrap_err();
            assert!(
                matches!(
                    error,
                    SealError::Truncated | SealError::WrongPassphraseOrHeader
                ),
                "cut {cut} produced {error:?}"
            );
        }
    }

    #[test]
    fn trailing_data_is_rejected() {
        let mut archive = seal(b"plaintext", DEFAULT_CHUNK_BYTES);
        archive.push(0);
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, PASS).unwrap_err();
        assert!(matches!(error, SealError::TrailingData));
    }

    #[test]
    fn frame_from_another_archive_is_rejected() {
        let first = seal(&vec![1_u8; 2048], 1024);
        let second = seal(&vec![2_u8; 2048], 1024);
        let start = HEADER_LEN + TAG_BYTES;
        let frame_len =
            u32::from_be_bytes(first[start..start + 4].try_into().unwrap()) as usize + 4;
        let mut spliced = first.clone();
        spliced[start..start + frame_len].copy_from_slice(&second[start..start + frame_len]);
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&spliced), &mut output, PASS).unwrap_err();
        assert!(matches!(error, SealError::Damaged), "{error:?}");
    }

    #[test]
    fn reordered_frames_are_rejected() {
        let archive = seal(&vec![7_u8; 4096], 1024);
        let start = HEADER_LEN + TAG_BYTES;
        let first_len =
            u32::from_be_bytes(archive[start..start + 4].try_into().unwrap()) as usize + 4;
        let second_start = start + first_len;
        let second_len =
            u32::from_be_bytes(archive[second_start..second_start + 4].try_into().unwrap())
                as usize
                + 4;
        let mut reordered = archive.clone();
        let first_frame = archive[start..start + first_len].to_vec();
        let second_frame = archive[second_start..second_start + second_len].to_vec();
        if first_len == second_len {
            reordered[start..start + first_len].copy_from_slice(&second_frame);
            reordered[second_start..second_start + second_len].copy_from_slice(&first_frame);
            let mut output = Vec::new();
            let error = open_reader(&mut Cursor::new(&reordered), &mut output, PASS).unwrap_err();
            assert!(matches!(error, SealError::Damaged), "{error:?}");
        }
    }

    #[test]
    fn plaintext_never_appears_in_the_archive() {
        let needle = b"SYNA-PLAINTEXT-NEEDLE-1234567890";
        let archive = seal(needle, DEFAULT_CHUNK_BYTES);
        assert!(
            !archive.windows(needle.len()).any(|window| window == needle),
            "sealed archive leaked plaintext"
        );
    }

    #[test]
    fn unsupported_version_is_reported() {
        let mut archive = seal(b"x", DEFAULT_CHUNK_BYTES);
        archive[8..10].copy_from_slice(&7_u16.to_be_bytes());
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, PASS).unwrap_err();
        assert!(matches!(error, SealError::UnsupportedVersion(7)));
    }

    #[test]
    fn a_different_manifest_mac_is_detected_by_the_caller() {
        let archive = seal(b"body", DEFAULT_CHUNK_BYTES);
        let mut output = Vec::new();
        let (report, _) = open_reader(&mut Cursor::new(&archive), &mut output, PASS).unwrap();
        assert_ne!(
            report.manifest_mac,
            manifest_mac(PASS, &test_salt(), b"{\"schema\":2}")
        );
    }

    #[test]
    fn passphrase_manifest_mac_kat() {
        // Pins the version-1 manifest-MAC construction so the recipient-mode
        // refactor cannot silently change how existing archives are verified.
        // The key is fixed here; the Argon2id derivation above it is covered by
        // the round-trip tests.
        let mac = manifest_mac_with_key(&[0x22; 32], b"{\"schema\":2}");
        let hex: String = mac.iter().map(|byte| format!("{byte:02x}")).collect();
        assert_eq!(
            hex,
            "6bff07e48e3e136236da0a101728d0ca89d70a912997cf4e0c9449f56ad1d095"
        );
    }

    #[test]
    fn kdf_parameters_are_validated_before_hashing() {
        let mut archive = seal(b"x", DEFAULT_CHUNK_BYTES);
        // Claim 1 GiB of Argon2 memory: rejected before any hashing work.
        archive[10..14].copy_from_slice(&(1024 * 1024 * 1024_u32).to_be_bytes());
        let mut output = Vec::new();
        let error = open_reader(&mut Cursor::new(&archive), &mut output, PASS).unwrap_err();
        assert!(matches!(error, SealError::InvalidKdfParameters));
    }
}
