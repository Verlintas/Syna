//! Human-verifiable safety numbers for 1:1 identities.
//!
//! Both parties derive the same 12 groups of five decimal digits from each
//! other's Ed25519 signing keys. The value is not a secret; it is compared out
//! of band to detect a server-side key substitution.

use crate::crypto::{CryptoError, hkdf_sha256};
use crate::identity::IdentityDoc;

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

/// Computes the safety number from two verified identity documents.
///
/// Only the Ed25519 signing key participates. Display name, avatar,
/// `profile_version`, `created_at`, and the ML-DSA-65 key are deliberately
/// excluded, so a v1 and a v2 document for the same identity produce exactly
/// the same safety number (PQ-04). The caller must verify both documents and
/// compare the result out of band; the value is never trusted from a link.
pub fn safety_number_for_documents(
    first: &IdentityDoc,
    second: &IdentityDoc,
) -> Result<String, CryptoError> {
    safety_number(&first.signing_public, &second.signing_public)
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

    #[test]
    fn v1_and_v2_documents_of_one_identity_have_the_same_safety_number() {
        let alice = crate::identity::Identity::generate().unwrap();
        let bob = crate::identity::Identity::generate().unwrap();
        let alice_v1 = alice.document("Alice", None, 0, 1).unwrap();
        let alice_v2 = alice.document_v2("Alice", None, 0, 1).unwrap();
        let bob_v1 = bob.document("Bob", None, 0, 1).unwrap();
        let bob_v2 = bob.document_v2("Bob", None, 0, 1).unwrap();

        let expected = safety_number(&alice.signing_public(), &bob.signing_public()).unwrap();
        for (first, second) in [
            (&alice_v1, &bob_v1),
            (&alice_v1, &bob_v2),
            (&alice_v2, &bob_v1),
            (&alice_v2, &bob_v2),
        ] {
            first.verify().unwrap();
            second.verify().unwrap();
            assert_eq!(
                safety_number_for_documents(first, second).unwrap(),
                expected
            );
        }
    }

    #[test]
    fn safety_number_ignores_profile_metadata() {
        let alice = crate::identity::Identity::generate().unwrap();
        let bob = crate::identity::Identity::generate().unwrap();
        let before = alice.document("Alice", None, 0, 1).unwrap();
        let after = alice.document("Alice (renamed)", None, 3, 99).unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        assert_eq!(
            safety_number_for_documents(&before, &bob_doc).unwrap(),
            safety_number_for_documents(&after, &bob_doc).unwrap()
        );
    }
}
