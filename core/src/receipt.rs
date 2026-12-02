//! Encrypted read-receipt payloads.
//!
//! Receipts travel inside ordinary ratchet envelopes with envelope kind
//! `Receipt`. The server routes the ciphertext but cannot read the message IDs.

use crate::cbor::{self, CborError};
use crate::{MESSAGE_ID_BYTES, MessageId};
use ciborium::value::Value;
use thiserror::Error;

/// Current receipt payload version.
pub const RECEIPT_VERSION: u64 = 1;
/// Maximum message IDs in one receipt.
pub const MAX_RECEIPT_IDS: usize = 256;

/// A read receipt for a set of incoming messages.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Receipt {
    /// Message IDs acknowledged as read.
    pub message_ids: Vec<MessageId>,
}

/// Errors returned by receipt encoding.
#[derive(Debug, Error)]
pub enum ReceiptError {
    /// CBOR failed.
    #[error("receipt CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// The version is unsupported.
    #[error("unsupported receipt version")]
    UnsupportedVersion,
    /// A message ID had the wrong length.
    #[error("invalid receipt message ID")]
    InvalidMessageId,
    /// Too many IDs were supplied.
    #[error("receipt contains too many message IDs")]
    TooManyIds,
}

impl Receipt {
    /// Creates a canonical receipt, sorted and deduplicated.
    pub fn new(mut message_ids: Vec<MessageId>) -> Result<Self, ReceiptError> {
        if message_ids.len() > MAX_RECEIPT_IDS {
            return Err(ReceiptError::TooManyIds);
        }
        message_ids.sort_by(|left, right| left.as_bytes().cmp(right.as_bytes()));
        message_ids.dedup();
        Ok(Self { message_ids })
    }

    /// Encodes the receipt to canonical CBOR.
    pub fn to_bytes(&self) -> Result<Vec<u8>, ReceiptError> {
        let ids = self
            .message_ids
            .iter()
            .map(|id| cbor::bytes(id.as_bytes()))
            .collect();
        let value = cbor::map(vec![
            (1, cbor::uint(RECEIPT_VERSION)),
            (2, cbor::array(ids)),
        ])?;
        Ok(cbor::encode(&value)?)
    }

    /// Decodes a receipt from canonical CBOR.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, ReceiptError> {
        let value = cbor::decode(bytes)?;
        if cbor::require_uint(&value, 1)? != RECEIPT_VERSION {
            return Err(ReceiptError::UnsupportedVersion);
        }
        let entries = cbor::require_array(&value, 2)?;
        if entries.len() > MAX_RECEIPT_IDS {
            return Err(ReceiptError::TooManyIds);
        }
        let mut ids = Vec::with_capacity(entries.len());
        for entry in entries {
            let Value::Bytes(bytes) = entry else {
                return Err(ReceiptError::InvalidMessageId);
            };
            let bytes: [u8; MESSAGE_ID_BYTES] = bytes
                .as_slice()
                .try_into()
                .map_err(|_| ReceiptError::InvalidMessageId)?;
            ids.push(MessageId::from_bytes(bytes));
        }
        Self::new(ids)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn receipt_round_trip_is_canonical() {
        let first = MessageId::from_bytes([2_u8; 16]);
        let second = MessageId::from_bytes([1_u8; 16]);
        let receipt = Receipt::new(vec![first, second, first]).unwrap();
        assert_eq!(receipt.message_ids.len(), 2);
        let bytes = receipt.to_bytes().unwrap();
        assert_eq!(Receipt::from_bytes(&bytes).unwrap(), receipt);
    }

    #[test]
    fn wrong_length_rejected() {
        let value = cbor::map(vec![
            (1, cbor::uint(RECEIPT_VERSION)),
            (2, cbor::array(vec![cbor::bytes(&[1, 2, 3])])),
        ])
        .unwrap();
        assert!(Receipt::from_bytes(&cbor::encode(&value).unwrap()).is_err());
    }
}
