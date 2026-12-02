//! Human-verifiable safety numbers for 1:1 identities.
//!
//! Both parties derive the same 12 groups of five decimal digits from each
//! other's Ed25519 signing keys. The value is not a secret; it is compared out
//! of band to detect a server-side key substitution.

use crate::crypto::{CryptoError, hkdf_sha256};

/// Number of displayed groups.
pub const SAFETY_GROUP_COUNT: usize = 12;
/// Digits per group.
pub const SAFETY_GROUP_DIGITS: usize = 5;

/// Computes the 12-group safety number for two signing public keys.
///
/// Input order does not matter. The result is `xxxxx` groups separated by a
/// space.
pub fn safety_number(first: &[u8; 32], second: &[u8; 32]) -> Result<String, CryptoError> {
    let (low, high) = if first <= second {
        (first, second)
    } else {
        (second, first)
    };
    let mut input = Vec::with_capacity(4 + low.len() + high.len());
    input.extend_from_slice(b"Syna/v0.1/safety\0");
    input.extend_from_slice(low);
    input.extend_from_slice(high);
    let bytes = hkdf_sha256(
        None,
        &input,
        b"Syna/v0.1/safety-number",
        SAFETY_GROUP_COUNT * 8,
    )?;
    let mut groups = Vec::with_capacity(SAFETY_GROUP_COUNT);
    for chunk in bytes.as_chunks::<8>().0 {
        let mut value = [0_u8; 8];
        value.copy_from_slice(chunk);
        let number = u64::from_be_bytes(value) % 100_000;
        groups.push(format!("{number:05}"));
    }
    Ok(groups.join(" "))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn safety_number_is_symmetric_and_well_formed() {
        let a = [1_u8; 32];
        let b = [2_u8; 32];
        let first = safety_number(&a, &b).unwrap();
        let second = safety_number(&b, &a).unwrap();
        assert_eq!(first, second);
        let groups: Vec<_> = first.split(' ').collect();
        assert_eq!(groups.len(), SAFETY_GROUP_COUNT);
        assert!(groups.iter().all(|group| {
            group.len() == SAFETY_GROUP_DIGITS && group.bytes().all(|byte| byte.is_ascii_digit())
        }));
    }

    #[test]
    fn different_keys_produce_different_numbers() {
        let a = [1_u8; 32];
        let b = [2_u8; 32];
        let c = [3_u8; 32];
        assert_ne!(
            safety_number(&a, &b).unwrap(),
            safety_number(&a, &c).unwrap()
        );
    }
}
