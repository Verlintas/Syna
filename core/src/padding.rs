//! Shared protocol padding buckets.
//!
//! Both the 1:1 ratchet envelope and MLS application messages pad to the same
//! twelve ciphertext sizes, so a relay or passive observer cannot tell a small
//! group message from a small 1:1 message by length alone. Only the ciphertext
//! body is bucketed; MLS framing adds a small, content-independent prefix (see
//! [`crate::mls`] for the wire-visible consequence).
//!
//! The buckets are ciphertext lengths, not payload lengths. A 1:1 payload is
//! padded with zeros plus a four-byte length suffix so that `plaintext + tag`
//! is exactly the bucket. MLS sets `padding_size` to the bucket, and OpenMLS
//! pads `content + auth + tag` with zeros to the next multiple of that block;
//! choosing the bucket at or above the framed length therefore yields exactly
//! the bucket as the ciphertext length.

use crate::crypto::TAG_LEN;

/// Protocol padding buckets, in ciphertext bytes.
pub const PAD_BUCKETS: [usize; 12] = [
    512, 1_024, 2_048, 4_096, 8_192, 16_384, 32_768, 65_536, 131_072, 262_144, 524_288, 1_048_576,
];

/// Trailing big-endian length field in a padded 1:1 plaintext.
pub const PAD_LEN_BYTES: usize = 4;

/// Largest payload a 1:1 envelope can carry in one bucket.
pub const MAX_PAD_PAYLOAD: usize = PAD_BUCKETS[PAD_BUCKETS.len() - 1] - TAG_LEN - PAD_LEN_BYTES;

/// Returns the smallest bucket that can hold `ciphertext_len` bytes.
///
/// `None` means the value exceeds the largest protocol bucket.
pub fn bucket_for_len(ciphertext_len: usize) -> Option<usize> {
    PAD_BUCKETS
        .iter()
        .copied()
        .find(|bucket| *bucket >= ciphertext_len)
}

/// Returns the index of `len` in [`PAD_BUCKETS`] when it is exactly a bucket.
pub fn bucket_index(len: usize) -> Option<usize> {
    PAD_BUCKETS.iter().position(|bucket| *bucket == len)
}

/// 1:1 ciphertext length for a payload of `payload_len` bytes.
pub fn padded_ciphertext_len(payload_len: usize) -> Option<usize> {
    bucket_for_len(payload_len.checked_add(TAG_LEN + PAD_LEN_BYTES)?)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn buckets_are_powers_of_two() {
        for (index, bucket) in PAD_BUCKETS.iter().enumerate() {
            assert_eq!(*bucket, 512usize << index);
        }
    }

    #[test]
    fn padded_ciphertext_len_matches_1_to_1_boundaries() {
        assert_eq!(padded_ciphertext_len(0), Some(512));
        assert_eq!(padded_ciphertext_len(492), Some(512));
        assert_eq!(padded_ciphertext_len(493), Some(1_024));
        assert_eq!(padded_ciphertext_len(MAX_PAD_PAYLOAD), Some(1_048_576));
        assert_eq!(padded_ciphertext_len(MAX_PAD_PAYLOAD + 1), None);
    }

    #[test]
    fn bucket_index_only_accepts_exact_buckets() {
        assert_eq!(bucket_index(512), Some(0));
        assert_eq!(bucket_index(1_048_576), Some(11));
        assert_eq!(bucket_index(513), None);
        assert_eq!(bucket_index(1_536), None);
    }
}
