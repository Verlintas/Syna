//! Syna identifier encoding and checksums.
//!
//! Syna IDs are the first 128 bits of `SHA-256(identity signing key)`, followed
//! by a two-byte checksum and encoded in Crockford base32. The wire format uses
//! the raw 16 bytes; the human format is `syna:` plus groups of five and four.

use crate::crypto::{CryptoError, hash_labeled, random_bytes, sha256};
use crate::{MESSAGE_ID_BYTES, MessageId, SYNA_ID_BYTES, SynaId};
use thiserror::Error;

const ALPHABET: &[u8; 32] = b"0123456789abcdefghjkmnpqrstvwxyz";
const CHECKSUM_LEN: usize = 2;
const HUMAN_RAW_LEN: usize = SYNA_ID_BYTES + CHECKSUM_LEN;

/// Errors returned by identifier parsing.
#[derive(Debug, Error, PartialEq, Eq)]
pub enum EncodingError {
    /// The input had an invalid prefix or delimiter.
    #[error("invalid Syna identifier prefix")]
    InvalidPrefix,
    /// The input had the wrong length.
    #[error("invalid identifier length")]
    InvalidLength,
    /// The input contained a character outside Crockford base32.
    #[error("invalid Crockford base32 character")]
    InvalidAlphabet,
    /// The decoded value had non-zero padding bits.
    #[error("invalid identifier padding")]
    InvalidPadding,
    /// The checksum did not match the fingerprint.
    #[error("invalid identifier checksum")]
    InvalidChecksum,
    /// The random source failed.
    #[error("random source failed")]
    Random,
}

impl From<CryptoError> for EncodingError {
    fn from(_: CryptoError) -> Self {
        Self::Random
    }
}

impl SynaId {
    /// Derives a Syna ID from an Ed25519 identity signing public key.
    #[must_use]
    pub fn from_public_key(public_key: &[u8; 32]) -> Self {
        let digest = sha256(public_key);
        let mut raw = [0_u8; SYNA_ID_BYTES];
        raw.copy_from_slice(&digest[..SYNA_ID_BYTES]);
        Self::from_bytes(raw)
    }

    /// Returns the two-byte checksum for this fingerprint.
    #[must_use]
    pub fn checksum(&self) -> [u8; CHECKSUM_LEN] {
        let digest = hash_labeled("id-checksum", self.as_bytes());
        [digest[0], digest[1]]
    }

    /// Renders the human form: `syna:xxxxx-xxxxx-xxxxx-xxxxx-xxxxx-xxxx`.
    #[must_use]
    pub fn to_human(&self) -> String {
        let mut bytes = [0_u8; HUMAN_RAW_LEN];
        bytes[..SYNA_ID_BYTES].copy_from_slice(self.as_bytes());
        bytes[SYNA_ID_BYTES..].copy_from_slice(&self.checksum());
        let encoded = encode_crockford(&bytes);
        let mut grouped = String::with_capacity(encoded.len() + 6);
        grouped.push_str("syna:");
        for (index, chunk) in encoded.as_bytes().chunks(5).enumerate() {
            if index > 0 {
                grouped.push('-');
            }
            grouped.push_str(std::str::from_utf8(chunk).expect("base32 is ASCII"));
        }
        grouped
    }

    /// Parses a human Syna ID. `syna:` is optional; hyphens and case are ignored.
    pub fn from_human(input: &str) -> Result<Self, EncodingError> {
        let trimmed = input.trim();
        let without_prefix = trimmed
            .strip_prefix("syna:")
            .or_else(|| trimmed.strip_prefix("SYNA:"))
            .unwrap_or(trimmed);
        let normalized: String = without_prefix
            .chars()
            .filter(|character| *character != '-')
            .collect();
        let bytes = decode_crockford(&normalized)?;
        if bytes.len() != HUMAN_RAW_LEN {
            return Err(EncodingError::InvalidLength);
        }
        let mut raw = [0_u8; SYNA_ID_BYTES];
        raw.copy_from_slice(&bytes[..SYNA_ID_BYTES]);
        let id = Self::from_bytes(raw);
        if bytes[SYNA_ID_BYTES..] != id.checksum() {
            return Err(EncodingError::InvalidChecksum);
        }
        Ok(id)
    }
}

impl MessageId {
    /// Generates a fresh random message identifier.
    pub fn generate() -> Result<Self, EncodingError> {
        Ok(Self::from_bytes(random_bytes::<MESSAGE_ID_BYTES>()?))
    }
}

/// Generates a 10-character human setup/invite code.
///
/// The M1 implementation uses a 48-bit random value encoded in Crockford
/// base32. Checksum/dictionary validation and the final 9-random+checksum
/// layout are deferred to the protocol hardening step.
pub fn generate_code() -> Result<String, EncodingError> {
    Ok(encode_crockford(&random_bytes::<6>()?))
}

fn encode_crockford(data: &[u8]) -> String {
    let mut output = String::with_capacity((data.len() * 8).div_ceil(5));
    let mut buffer: u32 = 0;
    let mut bits: u8 = 0;
    for byte in data {
        buffer = (buffer << 8) | u32::from(*byte);
        bits += 8;
        while bits >= 5 {
            bits -= 5;
            let index = ((buffer >> bits) & 0x1f) as usize;
            output.push(char::from(ALPHABET[index]));
        }
    }
    if bits > 0 {
        let index = ((buffer << (5 - bits)) & 0x1f) as usize;
        output.push(char::from(ALPHABET[index]));
    }
    output
}

fn decode_crockford(input: &str) -> Result<Vec<u8>, EncodingError> {
    let mut output = Vec::with_capacity((input.len() * 5) / 8);
    let mut buffer: u32 = 0;
    let mut bits: u8 = 0;
    for character in input.bytes() {
        let value = decode_character(character).ok_or(EncodingError::InvalidAlphabet)?;
        buffer = (buffer << 5) | u32::from(value);
        bits += 5;
        while bits >= 8 {
            bits -= 8;
            output.push(((buffer >> bits) & 0xff) as u8);
        }
    }
    if bits > 0 && (buffer & ((1_u32 << bits) - 1)) != 0 {
        return Err(EncodingError::InvalidPadding);
    }
    Ok(output)
}

fn decode_character(character: u8) -> Option<u8> {
    match character {
        b'0'..=b'9' => Some(character - b'0'),
        b'a'..=b'z' => {
            let lower = character;
            let index = ALPHABET.iter().position(|candidate| *candidate == lower)?;
            Some(index as u8)
        }
        b'A'..=b'Z' => {
            let lower = character.to_ascii_lowercase();
            let index = ALPHABET.iter().position(|candidate| *candidate == lower)?;
            Some(index as u8)
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn syna_id_human_round_trip() {
        let id = SynaId::from_bytes([0x42; SYNA_ID_BYTES]);
        let human = id.to_human();
        assert!(human.starts_with("syna:"));
        assert_eq!(human.len(), 5 + 29 + 5);
        assert_eq!(SynaId::from_human(&human), Ok(id));
        assert_eq!(SynaId::from_human(&human.to_uppercase()), Ok(id));
        assert_eq!(SynaId::from_human(&human.replace('-', "")), Ok(id));
    }

    #[test]
    fn syna_id_rejects_checksum_tamper() {
        let id = SynaId::from_bytes([0x11; SYNA_ID_BYTES]);
        let mut human = id.to_human();
        let last = human.pop().unwrap();
        human.push(if last == '0' { '1' } else { '0' });
        assert!(SynaId::from_human(&human).is_err());
    }

    #[test]
    fn syna_id_from_public_key_is_stable() {
        let public = [7_u8; 32];
        let id = SynaId::from_public_key(&public);
        assert_eq!(id, SynaId::from_public_key(&public));
        assert_eq!(id.to_human(), SynaId::from_public_key(&public).to_human());
    }

    #[test]
    fn message_id_generation_is_random() {
        let a = MessageId::generate().unwrap();
        let b = MessageId::generate().unwrap();
        assert_ne!(a, b);
    }

    #[test]
    fn crockford_rejects_forbidden_letters() {
        assert!(decode_crockford("ilou").is_err());
        assert!(SynaId::from_human("syna:iiiii-iiiii-iiiii-iiiii-iiiii-ii").is_err());
    }
}
