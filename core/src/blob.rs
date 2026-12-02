//! Client-side encryption for attachment blobs.
//!
//! Attachments are encrypted with a random 256-bit file key before upload. The
//! file key and nonce prefix travel only inside the end-to-end encrypted message
//! body. Ciphertext is split into 256 KiB AES-256-GCM chunks so a recipient can
//! verify and process incrementally.

use crate::crypto::{self, AeadKey, CryptoError, NONCE_LEN};
use sha2::{Digest, Sha256};
use thiserror::Error;
use zeroize::Zeroize;

/// Plaintext chunk size.
pub const BLOB_CHUNK_BYTES: usize = 256 * 1024;
/// Maximum plaintext attachment size.
pub const MAX_BLOB_BYTES: u64 = 100 * 1024 * 1024;
/// AES-GCM tag bytes appended to every chunk.
pub const BLOB_TAG_BYTES: usize = 16;
/// Ciphertext bytes in one full chunk.
pub const BLOB_CHUNK_CIPHERTEXT_BYTES: usize = BLOB_CHUNK_BYTES + BLOB_TAG_BYTES;
/// File-key length.
pub const BLOB_KEY_BYTES: usize = 32;
/// Nonce-prefix length.
pub const BLOB_NONCE_PREFIX_BYTES: usize = 4;

/// Encrypted attachment bytes and the material needed to describe them.
#[derive(Clone)]
pub struct EncryptedBlob {
    /// Random file key.
    pub key: [u8; BLOB_KEY_BYTES],
    /// Random 4-byte nonce prefix.
    pub nonce_prefix: [u8; BLOB_NONCE_PREFIX_BYTES],
    /// Chunked ciphertext.
    pub ciphertext: Vec<u8>,
    /// SHA-256 of the plaintext.
    pub plaintext_sha256: [u8; 32],
    /// Plaintext size.
    pub plaintext_size: u64,
}

impl Drop for EncryptedBlob {
    fn drop(&mut self) {
        use zeroize::Zeroize;
        self.key.zeroize();
    }
}

/// Blob encryption errors.
#[derive(Debug, Error)]
pub enum BlobError {
    /// A cryptographic operation failed.
    #[error("blob crypto error: {0}")]
    Crypto(#[from] CryptoError),
    /// The plaintext is too large.
    #[error("attachment is too large")]
    TooLarge,
    /// The ciphertext length is inconsistent.
    #[error("attachment ciphertext is malformed")]
    Malformed,
    /// A streaming caller supplied a different number of bytes than promised.
    #[error("attachment length does not match its descriptor")]
    LengthMismatch,
    /// The decrypted plaintext hash does not match the descriptor.
    #[error("attachment plaintext hash mismatch")]
    HashMismatch,
}

/// Returns the expected ciphertext size for a plaintext size.
#[must_use]
pub fn ciphertext_size(plaintext_size: u64) -> u64 {
    let chunks = plaintext_size.div_ceil(BLOB_CHUNK_BYTES as u64);
    plaintext_size.saturating_add(chunks.saturating_mul(BLOB_TAG_BYTES as u64))
}

/// Returns the number of chunks for a plaintext size.
#[must_use]
pub fn chunk_count(plaintext_size: u64) -> u64 {
    plaintext_size.div_ceil(BLOB_CHUNK_BYTES as u64)
}

/// Returns the plaintext length of chunk `index`, or `None` when the index is
/// outside the file described by `plaintext_size`.
#[must_use]
pub fn chunk_plaintext_len(index: u64, plaintext_size: u64) -> Option<usize> {
    if plaintext_size > MAX_BLOB_BYTES || index >= chunk_count(plaintext_size) {
        return None;
    }
    let start = index.saturating_mul(BLOB_CHUNK_BYTES as u64);
    let remaining = plaintext_size.checked_sub(start)?;
    Some(remaining.min(BLOB_CHUNK_BYTES as u64) as usize)
}

/// Returns the ciphertext length of chunk `index`, including its tag.
#[must_use]
pub fn chunk_ciphertext_len(index: u64, plaintext_size: u64) -> Option<usize> {
    chunk_plaintext_len(index, plaintext_size).map(|length| length + BLOB_TAG_BYTES)
}

/// Encrypts one independently sealed chunk.
///
/// `plaintext` must be exactly the chunk length implied by `index` and
/// `plaintext_size`; every chunk except the last is [`BLOB_CHUNK_BYTES`]. An
/// empty file has no chunks, so calls for an empty plaintext fail with
/// [`BlobError::Malformed`].
pub fn encrypt_chunk(
    key: &[u8; BLOB_KEY_BYTES],
    nonce_prefix: &[u8; BLOB_NONCE_PREFIX_BYTES],
    index: u64,
    plaintext_size: u64,
    plaintext: &[u8],
) -> Result<Vec<u8>, BlobError> {
    let expected = chunk_plaintext_len(index, plaintext_size).ok_or(BlobError::Malformed)?;
    if plaintext.len() != expected {
        return Err(BlobError::Malformed);
    }
    let aead = AeadKey::from_slice(key)?;
    let nonce = chunk_nonce(nonce_prefix, index);
    let aad = chunk_aad(index, plaintext_size);
    Ok(aead.seal(&nonce, &aad, plaintext)?)
}

/// Decrypts one independently sealed chunk.
///
/// The ciphertext length must match the chunk described by `index` and
/// `plaintext_size`. Chunks may be decrypted in any order.
pub fn decrypt_chunk(
    key: &[u8; BLOB_KEY_BYTES],
    nonce_prefix: &[u8; BLOB_NONCE_PREFIX_BYTES],
    index: u64,
    plaintext_size: u64,
    ciphertext: &[u8],
) -> Result<Vec<u8>, BlobError> {
    let expected = chunk_ciphertext_len(index, plaintext_size).ok_or(BlobError::Malformed)?;
    if ciphertext.len() != expected {
        return Err(BlobError::Malformed);
    }
    let aead = AeadKey::from_slice(key)?;
    let nonce = chunk_nonce(nonce_prefix, index);
    let aad = chunk_aad(index, plaintext_size);
    let plaintext = aead.open(&nonce, &aad, ciphertext)?;
    if plaintext.len() + BLOB_TAG_BYTES != expected {
        return Err(BlobError::Malformed);
    }
    Ok(plaintext)
}

/// One encrypted chunk emitted by [`BlobEncryptor`].
#[derive(Clone)]
pub struct BlobChunk {
    /// Zero-based chunk index.
    pub index: u64,
    /// Sealed ciphertext including the AES-GCM tag.
    pub ciphertext: Vec<u8>,
}

/// Incremental encryptor that never buffers more than one plaintext chunk.
///
/// The caller promises the plaintext size up front (the descriptor needs it
/// for every chunk's AAD). Feeding fewer or more bytes than promised makes
/// [`BlobEncryptor::finish`] fail instead of producing a malformed blob.
pub struct BlobEncryptor {
    key: [u8; BLOB_KEY_BYTES],
    nonce_prefix: [u8; BLOB_NONCE_PREFIX_BYTES],
    plaintext_size: u64,
    hasher: Sha256,
    pending: Vec<u8>,
    next_index: u64,
    accepted: u64,
}

impl BlobEncryptor {
    /// Starts an encryption session with a fresh random key and nonce prefix.
    pub fn new(plaintext_size: u64) -> Result<Self, BlobError> {
        if plaintext_size > MAX_BLOB_BYTES {
            return Err(BlobError::TooLarge);
        }
        Ok(Self {
            key: crypto::random_bytes()?,
            nonce_prefix: crypto::random_bytes()?,
            plaintext_size,
            hasher: Sha256::new(),
            pending: Vec::with_capacity(BLOB_CHUNK_BYTES),
            next_index: 0,
            accepted: 0,
        })
    }

    /// Returns the plaintext size promised at construction.
    #[must_use]
    pub fn plaintext_size(&self) -> u64 {
        self.plaintext_size
    }

    /// Returns the next chunk index that will be emitted.
    #[must_use]
    pub fn next_index(&self) -> u64 {
        self.next_index
    }

    /// Consumes plaintext and returns every chunk completed by this call.
    ///
    /// A large input is split into as many chunks as needed; only the final
    /// short chunk stays buffered until [`BlobEncryptor::finish`].
    pub fn feed(&mut self, data: &[u8]) -> Result<Vec<BlobChunk>, BlobError> {
        let accepted = self
            .accepted
            .checked_add(data.len() as u64)
            .ok_or(BlobError::LengthMismatch)?;
        if accepted > self.plaintext_size {
            return Err(BlobError::LengthMismatch);
        }
        self.accepted = accepted;
        self.hasher.update(data);

        let mut output = Vec::new();
        let mut offset = 0usize;
        while offset < data.len() {
            let take = (BLOB_CHUNK_BYTES - self.pending.len()).min(data.len() - offset);
            self.pending
                .extend_from_slice(&data[offset..offset.saturating_add(take)]);
            offset = offset.saturating_add(take);
            if self.pending.len() == BLOB_CHUNK_BYTES {
                output.push(self.seal_pending()?);
            }
        }
        Ok(output)
    }

    fn seal_pending(&mut self) -> Result<BlobChunk, BlobError> {
        let mut plaintext = std::mem::take(&mut self.pending);
        let index = self.next_index;
        let sealed = encrypt_chunk(
            &self.key,
            &self.nonce_prefix,
            index,
            self.plaintext_size,
            &plaintext,
        );
        plaintext.zeroize();
        let ciphertext = sealed?;
        self.pending = Vec::with_capacity(BLOB_CHUNK_BYTES);
        self.next_index = self.next_index.saturating_add(1);
        Ok(BlobChunk { index, ciphertext })
    }

    /// Completes the stream and returns the key material and plaintext digest.
    ///
    /// Any remaining short chunk is returned in `final_chunk`. The session
    /// fails when fewer or more bytes were fed than promised.
    pub fn finish(mut self) -> Result<BlobEncryptionFinish, BlobError> {
        if self.accepted != self.plaintext_size {
            return Err(BlobError::LengthMismatch);
        }
        let final_chunk = if self.pending.is_empty() {
            None
        } else {
            Some(self.seal_pending()?)
        };
        if self.next_index != chunk_count(self.plaintext_size) {
            return Err(BlobError::LengthMismatch);
        }
        let digest = std::mem::replace(&mut self.hasher, Sha256::new()).finalize();
        let mut plaintext_sha256 = [0_u8; 32];
        plaintext_sha256.copy_from_slice(&digest);
        Ok(BlobEncryptionFinish {
            key: self.key,
            nonce_prefix: self.nonce_prefix,
            plaintext_sha256,
            plaintext_size: self.plaintext_size,
            final_chunk,
        })
    }
}

impl Drop for BlobEncryptor {
    fn drop(&mut self) {
        self.key.zeroize();
        self.pending.zeroize();
    }
}

/// Completed streaming encryption material.
pub struct BlobEncryptionFinish {
    /// Random file key.
    pub key: [u8; BLOB_KEY_BYTES],
    /// Random 4-byte nonce prefix.
    pub nonce_prefix: [u8; BLOB_NONCE_PREFIX_BYTES],
    /// SHA-256 of all plaintext bytes fed to the session.
    pub plaintext_sha256: [u8; 32],
    /// Plaintext size promised at construction.
    pub plaintext_size: u64,
    /// A final short chunk that was still buffered, if any.
    pub final_chunk: Option<BlobChunk>,
}

impl BlobEncryptionFinish {
    /// Returns the expected ciphertext size of this blob.
    #[must_use]
    pub fn ciphertext_size(&self) -> u64 {
        ciphertext_size(self.plaintext_size)
    }
}

impl Drop for BlobEncryptionFinish {
    fn drop(&mut self) {
        self.key.zeroize();
    }
}

/// Incremental decryptor for one blob.
///
/// Decryption is sequential so the plaintext SHA-256 is computed in file order.
/// Use [`decrypt_chunk`] when chunks arrive out of order.
pub struct BlobDecryptor {
    key: [u8; BLOB_KEY_BYTES],
    nonce_prefix: [u8; BLOB_NONCE_PREFIX_BYTES],
    plaintext_size: u64,
    hasher: Sha256,
    next_index: u64,
    decrypted: u64,
}

impl BlobDecryptor {
    /// Starts a sequential decryption session.
    pub fn new(
        key: &[u8; BLOB_KEY_BYTES],
        nonce_prefix: &[u8; BLOB_NONCE_PREFIX_BYTES],
        plaintext_size: u64,
    ) -> Result<Self, BlobError> {
        if plaintext_size > MAX_BLOB_BYTES {
            return Err(BlobError::TooLarge);
        }
        Ok(Self {
            key: *key,
            nonce_prefix: *nonce_prefix,
            plaintext_size,
            hasher: Sha256::new(),
            next_index: 0,
            decrypted: 0,
        })
    }

    /// Returns the next expected chunk index.
    #[must_use]
    pub fn next_index(&self) -> u64 {
        self.next_index
    }

    /// Returns the number of plaintext bytes decrypted so far.
    #[must_use]
    pub fn decrypted_size(&self) -> u64 {
        self.decrypted
    }

    /// Verifies and decrypts the next chunk.
    pub fn decrypt_next(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, BlobError> {
        let index = self.next_index;
        let plaintext = decrypt_chunk(
            &self.key,
            &self.nonce_prefix,
            index,
            self.plaintext_size,
            ciphertext,
        )?;
        self.hasher.update(&plaintext);
        self.next_index = self.next_index.saturating_add(1);
        self.decrypted = self.decrypted.saturating_add(plaintext.len() as u64);
        Ok(plaintext)
    }

    /// Verifies the stream length and plaintext SHA-256.
    pub fn finish(mut self, expected_sha256: &[u8; 32]) -> Result<(), BlobError> {
        if self.decrypted != self.plaintext_size
            || self.next_index != chunk_count(self.plaintext_size)
        {
            return Err(BlobError::LengthMismatch);
        }
        let digest = std::mem::replace(&mut self.hasher, Sha256::new()).finalize();
        if digest.as_slice() != expected_sha256 {
            return Err(BlobError::HashMismatch);
        }
        Ok(())
    }
}

impl Drop for BlobDecryptor {
    fn drop(&mut self) {
        self.key.zeroize();
    }
}

/// Encrypts a plaintext attachment.
pub fn encrypt(plaintext: &[u8]) -> Result<EncryptedBlob, BlobError> {
    let plaintext_size = plaintext.len() as u64;
    if plaintext_size > MAX_BLOB_BYTES {
        return Err(BlobError::TooLarge);
    }
    let key = crypto::random_bytes::<BLOB_KEY_BYTES>()?;
    let nonce_prefix = crypto::random_bytes::<BLOB_NONCE_PREFIX_BYTES>()?;
    let aead = AeadKey::from_slice(&key)?;
    let mut output = Vec::with_capacity(ciphertext_size(plaintext_size) as usize);
    for (index, chunk) in plaintext.chunks(BLOB_CHUNK_BYTES).enumerate() {
        let nonce = chunk_nonce(&nonce_prefix, index as u64);
        let aad = chunk_aad(index as u64, plaintext_size);
        output.extend_from_slice(&aead.seal(&nonce, &aad, chunk)?);
    }
    Ok(EncryptedBlob {
        key,
        nonce_prefix,
        ciphertext: output,
        plaintext_sha256: crypto::sha256(plaintext),
        plaintext_size,
    })
}

/// Decrypts and authenticates an attachment ciphertext.
pub fn decrypt(
    ciphertext: &[u8],
    key: &[u8; BLOB_KEY_BYTES],
    nonce_prefix: &[u8; BLOB_NONCE_PREFIX_BYTES],
    plaintext_size: u64,
) -> Result<Vec<u8>, BlobError> {
    if plaintext_size > MAX_BLOB_BYTES {
        return Err(BlobError::TooLarge);
    }
    if ciphertext.len() as u64 != ciphertext_size(plaintext_size) {
        return Err(BlobError::Malformed);
    }
    let aead = AeadKey::from_slice(key)?;
    let mut output = Vec::with_capacity(plaintext_size as usize);
    let mut remaining = plaintext_size as usize;
    let mut offset = 0usize;
    let mut index = 0u64;
    while remaining > 0 {
        let chunk_plain = remaining.min(BLOB_CHUNK_BYTES);
        let chunk_cipher = chunk_plain + BLOB_TAG_BYTES;
        let end = offset + chunk_cipher;
        let slice = ciphertext.get(offset..end).ok_or(BlobError::Malformed)?;
        let nonce = chunk_nonce(nonce_prefix, index);
        let aad = chunk_aad(index, plaintext_size);
        let plaintext = aead.open(&nonce, &aad, slice)?;
        if plaintext.len() != chunk_plain {
            return Err(BlobError::Malformed);
        }
        output.extend_from_slice(&plaintext);
        offset = end;
        remaining -= chunk_plain;
        index += 1;
    }
    if output.len() as u64 != plaintext_size {
        return Err(BlobError::Malformed);
    }
    Ok(output)
}

fn chunk_nonce(prefix: &[u8; BLOB_NONCE_PREFIX_BYTES], index: u64) -> [u8; NONCE_LEN] {
    let mut nonce = [0_u8; NONCE_LEN];
    nonce[..BLOB_NONCE_PREFIX_BYTES].copy_from_slice(prefix);
    nonce[BLOB_NONCE_PREFIX_BYTES..].copy_from_slice(&index.to_be_bytes());
    nonce
}

fn chunk_aad(index: u64, plaintext_size: u64) -> Vec<u8> {
    let mut data = Vec::with_capacity(16);
    data.extend_from_slice(&index.to_be_bytes());
    data.extend_from_slice(&plaintext_size.to_be_bytes());
    crypto::domain_separator("blob-chunk", &data)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip_empty_and_multi_chunk() {
        for size in [0usize, 1, BLOB_CHUNK_BYTES, BLOB_CHUNK_BYTES * 2 + 17] {
            let plaintext = vec![0x5a; size];
            let encrypted = encrypt(&plaintext).unwrap();
            assert_eq!(encrypted.plaintext_size, size as u64);
            assert_eq!(
                encrypted.ciphertext.len() as u64,
                ciphertext_size(size as u64)
            );
            let decrypted = decrypt(
                &encrypted.ciphertext,
                &encrypted.key,
                &encrypted.nonce_prefix,
                encrypted.plaintext_size,
            )
            .unwrap();
            assert_eq!(decrypted, plaintext);
        }
    }

    #[test]
    fn tamper_and_wrong_key_fail() {
        let plaintext = vec![7_u8; 1000];
        let encrypted = encrypt(&plaintext).unwrap();
        let mut tampered = encrypted.ciphertext.clone();
        tampered[10] ^= 1;
        assert!(
            decrypt(
                &tampered,
                &encrypted.key,
                &encrypted.nonce_prefix,
                encrypted.plaintext_size
            )
            .is_err()
        );
        let mut wrong_key = encrypted.key;
        wrong_key[0] ^= 1;
        assert!(
            decrypt(
                &encrypted.ciphertext,
                &wrong_key,
                &encrypted.nonce_prefix,
                encrypted.plaintext_size
            )
            .is_err()
        );
    }

    #[test]
    fn size_limit_rejected() {
        assert!(matches!(
            decrypt(&[], &[0; 32], &[0; 4], MAX_BLOB_BYTES + 1),
            Err(BlobError::TooLarge)
        ));
    }

    #[test]
    fn chunk_layout_matches_whole_blob_encryption() {
        let plaintext: Vec<u8> = (0..BLOB_CHUNK_BYTES * 2 + 17)
            .map(|index| (index % 251) as u8)
            .collect();
        let encrypted = encrypt(&plaintext).unwrap();
        let mut plain_offset = 0usize;
        let mut cipher_offset = 0usize;
        for index in 0..chunk_count(plaintext.len() as u64) {
            let plain_len = chunk_plaintext_len(index, plaintext.len() as u64).unwrap();
            let cipher_len = chunk_ciphertext_len(index, plaintext.len() as u64).unwrap();
            let chunk = &plaintext[plain_offset..plain_offset + plain_len];
            let sealed = encrypt_chunk(
                &encrypted.key,
                &encrypted.nonce_prefix,
                index,
                plaintext.len() as u64,
                chunk,
            )
            .unwrap();
            assert_eq!(
                sealed.as_slice(),
                &encrypted.ciphertext[cipher_offset..cipher_offset + cipher_len],
                "chunk {index} must keep the existing wire format"
            );
            plain_offset += plain_len;
            cipher_offset += cipher_len;
        }
        assert_eq!(plain_offset, plaintext.len());
        assert_eq!(
            encrypted.ciphertext.len() as u64,
            ciphertext_size(plain_offset as u64)
        );
    }

    #[test]
    fn chunks_round_trip_out_of_order() {
        let plaintext: Vec<u8> = (0..BLOB_CHUNK_BYTES * 3 + 5)
            .map(|index| (index % 239) as u8)
            .collect();
        let encrypted = encrypt(&plaintext).unwrap();
        let count = chunk_count(encrypted.plaintext_size);
        let mut ciphertexts = Vec::new();
        let mut offset = 0usize;
        for index in 0..count {
            let len = chunk_ciphertext_len(index, encrypted.plaintext_size).unwrap();
            ciphertexts.push(encrypted.ciphertext[offset..offset + len].to_vec());
            offset += len;
        }
        let mut decrypted = vec![Vec::new(); count as usize];
        for index in [2_u64, 0, 3, 1] {
            if index >= count {
                continue;
            }
            let len = chunk_plaintext_len(index, encrypted.plaintext_size).unwrap();
            let plain = decrypt_chunk(
                &encrypted.key,
                &encrypted.nonce_prefix,
                index,
                encrypted.plaintext_size,
                &ciphertexts[index as usize],
            )
            .unwrap();
            assert_eq!(plain.len(), len);
            decrypted[index as usize] = plain;
        }
        let joined: Vec<u8> = decrypted.into_iter().flatten().collect();
        assert_eq!(joined, plaintext);
    }

    #[test]
    fn streaming_encryptor_matches_chunk_api() {
        for size in [
            0usize,
            1,
            7,
            BLOB_CHUNK_BYTES - 1,
            BLOB_CHUNK_BYTES,
            BLOB_CHUNK_BYTES + 1,
            BLOB_CHUNK_BYTES * 3 + 99,
        ] {
            let plaintext: Vec<u8> = (0..size).map(|index| (index % 193) as u8).collect();
            let mut encryptor = BlobEncryptor::new(size as u64).unwrap();
            let mut chunks = Vec::new();
            for piece in plaintext.chunks(7_919) {
                chunks.extend(encryptor.feed(piece).unwrap());
            }
            let finish = encryptor.finish().unwrap();
            if let Some(chunk) = finish.final_chunk.as_ref() {
                chunks.push(chunk.clone());
            }
            assert_eq!(chunks.len() as u64, chunk_count(size as u64));
            let mut offset = 0usize;
            for (position, chunk) in chunks.iter().enumerate() {
                assert_eq!(chunk.index, position as u64);
                let plain_len = chunk_plaintext_len(chunk.index, finish.plaintext_size).unwrap();
                assert_eq!(
                    chunk.ciphertext.len(),
                    chunk_ciphertext_len(chunk.index, finish.plaintext_size).unwrap()
                );
                assert_eq!(chunk.ciphertext.len(), plain_len + BLOB_TAG_BYTES);
                offset += plain_len;
            }
            assert_eq!(offset, size);
            assert_eq!(finish.plaintext_sha256, crypto::sha256(&plaintext));
        }
    }

    #[test]
    fn streaming_round_trip_and_strict_lengths() {
        let plaintext: Vec<u8> = (0..BLOB_CHUNK_BYTES * 2 + 33)
            .map(|index| (index % 211) as u8)
            .collect();
        let mut encryptor = BlobEncryptor::new(plaintext.len() as u64).unwrap();
        let mut ciphertext = Vec::new();
        for piece in plaintext.chunks(64 * 1024) {
            for chunk in encryptor.feed(piece).unwrap() {
                ciphertext.extend_from_slice(&chunk.ciphertext);
            }
        }
        let finish = encryptor.finish().unwrap();
        if let Some(chunk) = finish.final_chunk.as_ref() {
            ciphertext.extend_from_slice(&chunk.ciphertext);
        }
        assert_eq!(ciphertext.len() as u64, finish.ciphertext_size());
        assert_eq!(
            ciphertext.len() as u64,
            ciphertext_size(finish.plaintext_size)
        );

        let mut decryptor =
            BlobDecryptor::new(&finish.key, &finish.nonce_prefix, finish.plaintext_size).unwrap();
        let mut offset = 0usize;
        let mut decrypted = Vec::new();
        for index in 0..chunk_count(finish.plaintext_size) {
            let len = chunk_ciphertext_len(index, finish.plaintext_size).unwrap();
            decrypted.extend_from_slice(
                &decryptor
                    .decrypt_next(&ciphertext[offset..offset + len])
                    .unwrap(),
            );
            offset += len;
        }
        decryptor.finish(&finish.plaintext_sha256).unwrap();
        assert_eq!(decrypted, plaintext);
        assert_eq!(offset, ciphertext.len());

        let mut short = BlobEncryptor::new(10).unwrap();
        short.feed(&[1, 2, 3]).unwrap();
        assert!(matches!(short.finish(), Err(BlobError::LengthMismatch)));

        let mut long = BlobEncryptor::new(2).unwrap();
        assert!(matches!(
            long.feed(&[1, 2, 3]),
            Err(BlobError::LengthMismatch)
        ));
    }

    #[test]
    fn empty_file_has_no_chunks_but_a_valid_digest() {
        let finish = BlobEncryptor::new(0).unwrap().finish().unwrap();
        assert!(finish.final_chunk.is_none());
        assert_eq!(finish.plaintext_size, 0);
        assert_eq!(finish.ciphertext_size(), 0);
        assert_eq!(finish.plaintext_sha256, crypto::sha256(&[]));
        let mut decryptor = BlobDecryptor::new(&finish.key, &finish.nonce_prefix, 0).unwrap();
        assert!(decryptor.decrypt_next(&[]).is_err());
        decryptor.finish(&finish.plaintext_sha256).unwrap();
    }

    #[test]
    fn short_last_chunk_and_tamper_are_checked() {
        let plaintext = vec![0x42_u8; BLOB_CHUNK_BYTES + 3];
        let encrypted = encrypt(&plaintext).unwrap();
        let last_len = chunk_ciphertext_len(1, encrypted.plaintext_size).unwrap();
        assert_eq!(last_len, 3 + BLOB_TAG_BYTES);
        let split = encrypted.ciphertext.len() - last_len;
        let last = &encrypted.ciphertext[split..];
        let plain = decrypt_chunk(
            &encrypted.key,
            &encrypted.nonce_prefix,
            1,
            encrypted.plaintext_size,
            last,
        )
        .unwrap();
        assert_eq!(plain.len(), 3);

        let mut tampered = last.to_vec();
        tampered[0] ^= 1;
        assert!(matches!(
            decrypt_chunk(
                &encrypted.key,
                &encrypted.nonce_prefix,
                1,
                encrypted.plaintext_size,
                &tampered
            ),
            Err(BlobError::Crypto(_))
        ));
        assert!(matches!(
            decrypt_chunk(
                &encrypted.key,
                &encrypted.nonce_prefix,
                0,
                encrypted.plaintext_size,
                last
            ),
            Err(BlobError::Malformed)
        ));
        assert!(matches!(
            decrypt_chunk(
                &encrypted.key,
                &encrypted.nonce_prefix,
                2,
                encrypted.plaintext_size,
                last
            ),
            Err(BlobError::Malformed)
        ));
        assert!(matches!(
            decrypt_chunk(
                &encrypted.key,
                &encrypted.nonce_prefix,
                1,
                encrypted.plaintext_size,
                &last[..last.len() - 1]
            ),
            Err(BlobError::Malformed)
        ));
    }

    #[test]
    fn wrong_plaintext_hash_is_rejected_by_streaming_decryptor() {
        let plaintext = vec![9_u8; 1_000];
        let encrypted = encrypt(&plaintext).unwrap();
        let mut decryptor = BlobDecryptor::new(
            &encrypted.key,
            &encrypted.nonce_prefix,
            encrypted.plaintext_size,
        )
        .unwrap();
        decryptor.decrypt_next(&encrypted.ciphertext).unwrap();
        let mut wrong = encrypted.plaintext_sha256;
        wrong[0] ^= 1;
        assert!(matches!(
            decryptor.finish(&wrong),
            Err(BlobError::HashMismatch)
        ));
    }
}
