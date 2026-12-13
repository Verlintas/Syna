//! Canonical envelope structures for Syna protocol messages.
//!
//! The envelope is routing metadata plus an opaque AEAD ciphertext. v1 messages
//! carry no outer sender signature; the AEAD tag authenticates the header as
//! associated data. The reserved group-invite type is the only signed envelope.

use crate::cbor::{self, CborError};
use crate::crypto::{
    self, AeadKey, CryptoError, ED25519_SIGNATURE_LEN, KEY_LEN, NONCE_LEN, TAG_LEN, X25519KeyPair,
    domain_separator, hkdf_sha256, random_bytes,
};
use crate::identity::Identity;
use crate::padding::bucket_for_len;
use crate::pq::MLKEM768_CT_LEN;
use crate::{MESSAGE_ID_BYTES, MessageId, SYNA_ID_BYTES, SynaId};
use ciborium::value::Value;
use thiserror::Error;
use zeroize::Zeroizing;

/// Current envelope version.
///
/// A new ciphersuite is a new `suite` value under envelope version 1, not a
/// new envelope layout. Only an incompatible header/body layout may bump this.
pub const ENVELOPE_VERSION: u16 = 1;
/// Classic ciphersuite: X25519 + Ed25519 + AES-256-GCM.
pub const SUITE_CLASSIC: u16 = 1;
/// Hybrid PQXDH ciphersuite: X25519 + ML-KEM-768, Ed25519 signatures.
pub const SUITE_HYBRID: u16 = 2;
/// v1 device identifier.
pub const V1_DEVICE_ID: u16 = 0;
/// Plaintext header padding class for [`EnvelopeV2`] (MET-13).
///
/// The decrypted header plus its four-byte length suffix is zero-padded to the
/// next multiple of this value, so the wrapped header length does not reveal
/// small differences in header contents.
pub const HEADER_PAD_CLASS: usize = 64;
/// Domain label for the per-envelope header key.
pub const HEADER_KEY_LABEL: &str = "envelope-header";
/// Domain label for the routing prefix bound as header AEAD associated data.
pub const HEADER_AAD_LABEL: &str = "envelope-header-aad";

// Exact v0.1 envelope, header, and nested-header key sets.
const ENVELOPE_KEYS: &[u64] = &[1, 2, 3];
const HEADER_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15];
const RATCHET_HEADER_KEYS: &[u64] = &[1, 2, 3];
// Keys 7 and 8 are the additive PQXDH fields; key 9 is the additive rekey
// marker. They are absent in ordinary v1/v2 headers.
const HANDSHAKE_HEADER_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9];

/// Envelope type.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum EnvelopeType {
    /// Session initialization.
    Init = 1,
    /// Ratchet message.
    Ratchet = 2,
    /// Receipt.
    Receipt = 3,
    /// Typing notification.
    Typing = 4,
    /// Reserved group invite (v1.1).
    GroupInvite = 5,
}

impl EnvelopeType {
    /// Parses a wire value.
    pub fn from_u8(value: u8) -> Option<Self> {
        match value {
            1 => Some(Self::Init),
            2 => Some(Self::Ratchet),
            3 => Some(Self::Receipt),
            4 => Some(Self::Typing),
            5 => Some(Self::GroupInvite),
            _ => None,
        }
    }
}

/// Ratchet header fields.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RatchetHeader {
    /// Current ratchet DH public key.
    pub dh_public: [u8; KEY_LEN],
    /// Previous sending chain length.
    pub previous_chain_length: u32,
    /// Message number in the current chain.
    pub message_number: u32,
}

/// Handshake header fields.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct HandshakeHeader {
    /// Canonical signed identity document.
    pub identity_doc: Vec<u8>,
    /// Ephemeral X25519 public key.
    pub ephemeral_public: [u8; KEY_LEN],
    /// Signed-prekey identifier used.
    pub signed_prekey_id: u32,
    /// One-time-prekey identifier used, if any.
    pub one_time_prekey_id: Option<u32>,
    /// Random 32-byte init nonce.
    pub init_nonce: [u8; 32],
    /// Initial ratchet public key.
    pub ratchet_public: [u8; KEY_LEN],
    /// PQXDH `pq_prekey_id`: identifies the ML-KEM prekey that was encapsulated
    /// to. Bit 31 distinguishes a one-time PQ prekey from the signed PQ prekey
    /// (see [`crate::prekey::PQ_ONE_TIME_PREKEY_ID_FLAG`]). Absent in v1.
    pub pq_prekey_id: Option<u32>,
    /// PQXDH ML-KEM-768 ciphertext. Absent in v1.
    pub pq_ciphertext: Option<Vec<u8>>,
    /// Explicit rekey marker (PQ-07).
    ///
    /// `true` only on a SESSION_INIT that deliberately replaces a bounded
    /// existing 1:1 session. It is authenticated because the whole header is
    /// the AEAD associated data. Absent (and therefore `false`) on an ordinary
    /// first-use init, so v1/v2 handshake bytes do not change.
    pub rekey: bool,
}

/// Envelope routing header.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Header {
    /// Envelope version.
    pub version: u16,
    /// Envelope type.
    pub kind: EnvelopeType,
    /// Ciphersuite.
    pub suite: u16,
    /// Sender Syna ID.
    pub sender: SynaId,
    /// Sender device; 0 in v1.
    pub sender_device: u16,
    /// Recipient Syna ID.
    pub recipient: SynaId,
    /// Recipient device; 0 in v1.
    pub recipient_device: u16,
    /// Random message identifier.
    pub message_id: MessageId,
    /// Informational Unix milliseconds.
    pub timestamp: u64,
    /// Group identifier, if any.
    pub group_id: Option<[u8; 16]>,
    /// Group epoch, if any.
    pub group_epoch: Option<u64>,
    /// Group membership hash, if any.
    pub membership_hash: Option<[u8; 32]>,
    /// Session identifier, if any.
    pub session_id: Option<[u8; 16]>,
    /// Ratchet header, if any.
    pub ratchet: Option<RatchetHeader>,
    /// Handshake header, if any.
    pub handshake: Option<HandshakeHeader>,
}

/// A complete envelope.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Envelope {
    /// Routing header.
    pub header: Header,
    /// Ciphertext (AEAD tag appended).
    pub ciphertext: Vec<u8>,
    /// Optional outer signature, reserved for group invites.
    pub signature: Option<[u8; ED25519_SIGNATURE_LEN]>,
}

/// Errors returned by envelope operations.
#[derive(Debug, Error)]
pub enum EnvelopeError {
    /// CBOR failed.
    #[error("envelope CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// Cryptography failed.
    #[error("envelope crypto error: {0}")]
    Crypto(#[from] CryptoError),
    /// Unknown envelope type.
    #[error("unknown envelope type")]
    UnknownType,
    /// Envelope type reserved for a later protocol version.
    #[error("reserved envelope type")]
    ReservedType,
    /// Version or suite mismatch.
    #[error("unsupported envelope version or suite")]
    UnsupportedVersion,
    /// A field had the wrong length or shape.
    #[error("invalid envelope field")]
    InvalidField,
    /// Group fields were partially populated.
    #[error("group fields must be all present or all absent")]
    InvalidGroupFields,
    /// Ratchet and handshake fields were both present or both absent incorrectly.
    #[error("invalid ratchet/handshake combination")]
    InvalidCombination,
    /// The envelope signature was invalid.
    #[error("invalid envelope signature")]
    InvalidSignature,
    /// The decrypted header is not the one the routing prefix commits to.
    #[error("envelope v2 routing does not match the sealed header")]
    RoutingMismatch,
    /// The declared size class does not match the ciphertext length.
    #[error("envelope v2 size class does not match the ciphertext")]
    SizeClassMismatch,
    /// The sealed header padding suffix was malformed.
    #[error("invalid envelope v2 header padding")]
    InvalidHeaderPadding,
}

impl Header {
    /// Encodes the header as canonical CBOR.
    pub fn to_bytes(&self) -> Result<Vec<u8>, EnvelopeError> {
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Encodes the header as a CBOR value.
    pub fn to_value(&self) -> Result<Value, EnvelopeError> {
        Ok(cbor::map(vec![
            (1, cbor::uint(u64::from(self.version))),
            (2, cbor::uint(u64::from(self.kind as u8))),
            (3, cbor::uint(u64::from(self.suite))),
            (4, cbor::bytes(self.sender.as_bytes())),
            (5, cbor::uint(u64::from(self.sender_device))),
            (6, cbor::bytes(self.recipient.as_bytes())),
            (7, cbor::uint(u64::from(self.recipient_device))),
            (8, cbor::bytes(self.message_id.as_bytes())),
            (9, cbor::uint(self.timestamp)),
            (
                10,
                self.group_id
                    .map_or(Value::Null, |value| cbor::bytes(&value)),
            ),
            (11, self.group_epoch.map_or(Value::Null, cbor::uint)),
            (
                12,
                self.membership_hash
                    .map_or(Value::Null, |value| cbor::bytes(&value)),
            ),
            (
                13,
                self.session_id
                    .map_or(Value::Null, |value| cbor::bytes(&value)),
            ),
            (
                14,
                match &self.ratchet {
                    None => Value::Null,
                    Some(ratchet) => cbor::map(vec![
                        (1, cbor::bytes(&ratchet.dh_public)),
                        (2, cbor::uint(u64::from(ratchet.previous_chain_length))),
                        (3, cbor::uint(u64::from(ratchet.message_number))),
                    ])?,
                },
            ),
            (
                15,
                match &self.handshake {
                    None => Value::Null,
                    Some(handshake) => {
                        let mut entries = vec![
                            (1, cbor::bytes(&handshake.identity_doc)),
                            (2, cbor::bytes(&handshake.ephemeral_public)),
                            (3, cbor::uint(u64::from(handshake.signed_prekey_id))),
                            (
                                4,
                                handshake
                                    .one_time_prekey_id
                                    .map_or(Value::Null, |id| cbor::uint(u64::from(id))),
                            ),
                            (5, cbor::bytes(&handshake.init_nonce)),
                            (6, cbor::bytes(&handshake.ratchet_public)),
                        ];
                        match (&handshake.pq_ciphertext, handshake.pq_prekey_id) {
                            (None, None) => {}
                            (Some(ciphertext), Some(id)) => {
                                entries.push((7, cbor::uint(u64::from(id))));
                                entries.push((8, cbor::bytes(ciphertext)));
                            }
                            _ => return Err(EnvelopeError::InvalidCombination),
                        }
                        // Key 9 is additive. Ordinary inits omit it so the
                        // v1/v2 handshake bytes are unchanged.
                        if handshake.rekey {
                            entries.push((9, cbor::uint(1)));
                        }
                        cbor::map(entries)?
                    }
                },
            ),
        ])?)
    }

    /// Decodes a header from a CBOR value.
    pub fn from_value(value: &Value) -> Result<Self, EnvelopeError> {
        // Check the version before any v1 field rules so a future envelope gets
        // UnsupportedVersion rather than a v1 shape error.
        if cbor::require_uint(value, 1)? != u64::from(ENVELOPE_VERSION) {
            return Err(EnvelopeError::UnsupportedVersion);
        }
        let kind = u8::try_from(cbor::require_uint(value, 2)?)
            .ok()
            .and_then(EnvelopeType::from_u8)
            .ok_or(EnvelopeError::UnknownType)?;
        if kind == EnvelopeType::GroupInvite {
            return Err(EnvelopeError::ReservedType);
        }
        let suite = u16::try_from(cbor::require_uint(value, 3)?)
            .map_err(|_| EnvelopeError::UnsupportedVersion)?;
        if !matches!(suite, SUITE_CLASSIC | SUITE_HYBRID) {
            return Err(EnvelopeError::UnsupportedVersion);
        }
        cbor::require_allowed_keys(value, HEADER_KEYS)?;
        let sender: [u8; SYNA_ID_BYTES] = cbor::require_bytes(value, 4)?
            .try_into()
            .map_err(|_| EnvelopeError::InvalidField)?;
        let sender_device = u16::try_from(cbor::require_uint(value, 5)?)
            .map_err(|_| EnvelopeError::InvalidField)?;
        let recipient: [u8; SYNA_ID_BYTES] = cbor::require_bytes(value, 6)?
            .try_into()
            .map_err(|_| EnvelopeError::InvalidField)?;
        let recipient_device = u16::try_from(cbor::require_uint(value, 7)?)
            .map_err(|_| EnvelopeError::InvalidField)?;
        let message_id: [u8; MESSAGE_ID_BYTES] = cbor::require_bytes(value, 8)?
            .try_into()
            .map_err(|_| EnvelopeError::InvalidField)?;
        let timestamp = cbor::require_uint(value, 9)?;
        let group_id = cbor::optional_bytes(value, 10)?
            .map(|bytes| bytes.try_into().map_err(|_| EnvelopeError::InvalidField))
            .transpose()?;
        let group_epoch = match cbor::get(value, 11) {
            None | Some(Value::Null) => None,
            Some(field) => Some(cbor::integer(field).ok_or(EnvelopeError::InvalidField)?),
        };
        let membership_hash = cbor::optional_bytes(value, 12)?
            .map(|bytes| bytes.try_into().map_err(|_| EnvelopeError::InvalidField))
            .transpose()?;
        let session_id = cbor::optional_bytes(value, 13)?
            .map(|bytes| bytes.try_into().map_err(|_| EnvelopeError::InvalidField))
            .transpose()?;
        let ratchet = match cbor::get(value, 14) {
            None | Some(Value::Null) => None,
            Some(ratchet) => {
                cbor::require_allowed_keys(ratchet, RATCHET_HEADER_KEYS)?;
                Some(RatchetHeader {
                    dh_public: cbor::require_bytes(ratchet, 1)?
                        .try_into()
                        .map_err(|_| EnvelopeError::InvalidField)?,
                    previous_chain_length: u32::try_from(cbor::require_uint(ratchet, 2)?)
                        .map_err(|_| EnvelopeError::InvalidField)?,
                    message_number: u32::try_from(cbor::require_uint(ratchet, 3)?)
                        .map_err(|_| EnvelopeError::InvalidField)?,
                })
            }
        };
        let handshake = match cbor::get(value, 15) {
            None | Some(Value::Null) => None,
            Some(handshake) => {
                cbor::require_allowed_keys(handshake, HANDSHAKE_HEADER_KEYS)?;
                Some(HandshakeHeader {
                    identity_doc: cbor::require_bytes(handshake, 1)?.to_vec(),
                    ephemeral_public: cbor::require_bytes(handshake, 2)?
                        .try_into()
                        .map_err(|_| EnvelopeError::InvalidField)?,
                    signed_prekey_id: u32::try_from(cbor::require_uint(handshake, 3)?)
                        .map_err(|_| EnvelopeError::InvalidField)?,
                    one_time_prekey_id: match cbor::get(handshake, 4) {
                        None | Some(Value::Null) => None,
                        Some(field) => Some(
                            u32::try_from(cbor::integer(field).ok_or(EnvelopeError::InvalidField)?)
                                .map_err(|_| EnvelopeError::InvalidField)?,
                        ),
                    },
                    init_nonce: cbor::require_bytes(handshake, 5)?
                        .try_into()
                        .map_err(|_| EnvelopeError::InvalidField)?,
                    ratchet_public: cbor::require_bytes(handshake, 6)?
                        .try_into()
                        .map_err(|_| EnvelopeError::InvalidField)?,
                    pq_prekey_id: match cbor::get(handshake, 7) {
                        None | Some(Value::Null) => None,
                        Some(field) => Some(
                            u32::try_from(cbor::integer(field).ok_or(EnvelopeError::InvalidField)?)
                                .map_err(|_| EnvelopeError::InvalidField)?,
                        ),
                    },
                    pq_ciphertext: cbor::optional_bytes(handshake, 8)?.map(<[u8]>::to_vec),
                    rekey: match cbor::get(handshake, 9) {
                        None | Some(Value::Null) => false,
                        Some(field) => match cbor::integer(field) {
                            Some(0) => false,
                            Some(1) => true,
                            _ => return Err(EnvelopeError::InvalidField),
                        },
                    },
                })
            }
        };
        let header = Self {
            version: ENVELOPE_VERSION,
            kind,
            suite,
            sender: SynaId::from_bytes(sender),
            sender_device,
            recipient: SynaId::from_bytes(recipient),
            recipient_device,
            message_id: MessageId::from_bytes(message_id),
            timestamp,
            group_id,
            group_epoch,
            membership_hash,
            session_id,
            ratchet,
            handshake,
        };
        header.validate()?;
        Ok(header)
    }

    /// Validates version, device, group, and ratchet/handshake invariants.
    pub fn validate(&self) -> Result<(), EnvelopeError> {
        if self.version != ENVELOPE_VERSION {
            return Err(EnvelopeError::UnsupportedVersion);
        }
        if self.kind == EnvelopeType::GroupInvite {
            return Err(EnvelopeError::ReservedType);
        }
        if !matches!(self.suite, SUITE_CLASSIC | SUITE_HYBRID) {
            return Err(EnvelopeError::UnsupportedVersion);
        }
        if self.sender_device != V1_DEVICE_ID || self.recipient_device != V1_DEVICE_ID {
            return Err(EnvelopeError::InvalidField);
        }
        let any_group =
            self.group_id.is_some() || self.group_epoch.is_some() || self.membership_hash.is_some();
        let all_group =
            self.group_id.is_some() && self.group_epoch.is_some() && self.membership_hash.is_some();
        if any_group != all_group {
            return Err(EnvelopeError::InvalidGroupFields);
        }
        match self.kind {
            EnvelopeType::Init => {
                let Some(handshake) = &self.handshake else {
                    return Err(EnvelopeError::InvalidCombination);
                };
                if self.ratchet.is_some() || self.session_id.is_none() {
                    return Err(EnvelopeError::InvalidCombination);
                }
                match (
                    self.suite,
                    handshake.pq_prekey_id,
                    handshake.pq_ciphertext.as_deref(),
                ) {
                    (SUITE_CLASSIC, None, None) => {}
                    (SUITE_HYBRID, Some(_), Some(ciphertext))
                        if ciphertext.len() == MLKEM768_CT_LEN => {}
                    _ => return Err(EnvelopeError::InvalidCombination),
                }
            }
            EnvelopeType::Ratchet | EnvelopeType::Receipt | EnvelopeType::Typing => {
                if self.ratchet.is_none() || self.handshake.is_some() || self.session_id.is_none() {
                    return Err(EnvelopeError::InvalidCombination);
                }
            }
            EnvelopeType::GroupInvite => {
                if self.ratchet.is_some() || self.handshake.is_some() || self.session_id.is_some() {
                    return Err(EnvelopeError::InvalidCombination);
                }
            }
        }
        Ok(())
    }
}

impl Envelope {
    /// Encodes the envelope as canonical CBOR.
    pub fn to_bytes(&self) -> Result<Vec<u8>, EnvelopeError> {
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Encodes the envelope as a CBOR value.
    pub fn to_value(&self) -> Result<Value, EnvelopeError> {
        Ok(cbor::map(vec![
            (1, self.header.to_value()?),
            (2, cbor::bytes(&self.ciphertext)),
            (
                3,
                self.signature
                    .map_or(Value::Null, |signature| cbor::bytes(&signature)),
            ),
        ])?)
    }

    /// Decodes an envelope from canonical CBOR.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, EnvelopeError> {
        Self::from_value(&cbor::decode(bytes)?)
    }

    /// Decodes an envelope from a CBOR value.
    pub fn from_value(value: &Value) -> Result<Self, EnvelopeError> {
        let header = Header::from_value(
            cbor::get(value, 1).ok_or(EnvelopeError::Cbor(CborError::MissingField))?,
        )?;
        cbor::require_allowed_keys(value, ENVELOPE_KEYS)?;
        let ciphertext = cbor::require_bytes(value, 2)?.to_vec();
        let signature = cbor::optional_bytes(value, 3)?
            .map(|bytes| {
                bytes
                    .try_into()
                    .map_err(|_| EnvelopeError::InvalidSignature)
            })
            .transpose()?;
        // v1 messages carry no outer signature. The only signed envelope is the
        // reserved group-invite type, which Header::from_value already rejects.
        if signature.is_some() {
            return Err(EnvelopeError::InvalidSignature);
        }
        Ok(Self {
            header,
            ciphertext,
            signature,
        })
    }

    /// Returns the associated data used by the AEAD: domain-separated header CBOR.
    pub fn associated_data(&self) -> Result<Vec<u8>, EnvelopeError> {
        Ok(crypto::domain_separator(
            "envelope-aad",
            &self.header.to_bytes()?,
        ))
    }
}

/// Routing prefix visible to the relay for an [`EnvelopeV2`] (MET-13).
///
/// The prefix carries only what the relay needs to route, deduplicate, and
/// account for a message. It is bound as associated data to the sealed header,
/// so it cannot be swapped between envelopes without failing authentication.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Routing {
    /// Recipient mailbox (the recipient Syna ID).
    pub mailbox: SynaId,
    /// Random per-envelope message identifier.
    pub message_id: MessageId,
    /// Smallest protocol padding bucket that holds the ciphertext, in bytes.
    pub size_class: u64,
    /// Relay expiry hint in Unix milliseconds; zero means the relay default.
    pub expires_at: u64,
}

impl Routing {
    /// Encodes the routing prefix as canonical CBOR.
    pub fn to_bytes(&self) -> Result<Vec<u8>, EnvelopeError> {
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Encodes the routing prefix as a CBOR value.
    pub fn to_value(&self) -> Result<Value, EnvelopeError> {
        Ok(cbor::map(vec![
            (1, cbor::bytes(self.mailbox.as_bytes())),
            (2, cbor::bytes(self.message_id.as_bytes())),
            (3, cbor::uint(self.size_class)),
            (4, cbor::uint(self.expires_at)),
        ])?)
    }

    /// Decodes a routing prefix from a CBOR value.
    pub fn from_value(value: &Value) -> Result<Self, EnvelopeError> {
        cbor::require_allowed_keys(value, &[1, 2, 3, 4])?;
        let mailbox = cbor::require_bytes(value, 1)?
            .try_into()
            .map_err(|_| EnvelopeError::InvalidField)?;
        let message_id = cbor::require_bytes(value, 2)?
            .try_into()
            .map_err(|_| EnvelopeError::InvalidField)?;
        Ok(Self {
            mailbox: SynaId::from_bytes(mailbox),
            message_id: MessageId::from_bytes(message_id),
            size_class: cbor::require_uint(value, 3)?,
            expires_at: cbor::require_uint(value, 4)?,
        })
    }
}

/// Sealed header bytes of an [`EnvelopeV2`].
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WrappedHeader {
    /// One-time X25519 public key for this envelope.
    pub ephemeral_public: [u8; KEY_LEN],
    /// AES-256-GCM nonce.
    pub nonce: [u8; NONCE_LEN],
    /// AEAD ciphertext and tag over the padded header.
    pub ciphertext_and_tag: Vec<u8>,
}

impl WrappedHeader {
    /// Encodes the wrapped header as a CBOR value.
    pub fn to_value(&self) -> Result<Value, EnvelopeError> {
        Ok(cbor::map(vec![
            (1, cbor::bytes(&self.ephemeral_public)),
            (2, cbor::bytes(&self.nonce)),
            (3, cbor::bytes(&self.ciphertext_and_tag)),
        ])?)
    }

    /// Decodes a wrapped header from a CBOR value.
    pub fn from_value(value: &Value) -> Result<Self, EnvelopeError> {
        cbor::require_allowed_keys(value, &[1, 2, 3])?;
        let ephemeral_public = cbor::require_bytes(value, 1)?
            .try_into()
            .map_err(|_| EnvelopeError::InvalidField)?;
        let nonce = cbor::require_bytes(value, 2)?
            .try_into()
            .map_err(|_| EnvelopeError::InvalidField)?;
        Ok(Self {
            ephemeral_public,
            nonce,
            ciphertext_and_tag: cbor::require_bytes(value, 3)?.to_vec(),
        })
    }
}

/// Envelope v2: a recipient-wrapped header with a plaintext routing prefix.
///
/// The wire shape is
///
/// ```text
/// { 1: routing, 2: wrapped, 3: ciphertext }
/// ```
///
/// It is an **alternative** outer encoding, selected only when both peers
/// negotiated `header-confidentiality`. It does not replace v1, does not change
/// [`ENVELOPE_VERSION`], and is not emitted by any default path. The inner
/// header is the unchanged v1 [`Header`], so the ratchet reads the same fields
/// after [`EnvelopeV2::open`].
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EnvelopeV2 {
    /// Relay-visible routing prefix.
    pub routing: Routing,
    /// Header sealed to the recipient's identity DH key.
    pub wrapped: WrappedHeader,
    /// Ratchet ciphertext (AEAD tag appended), unchanged from v1.
    pub ciphertext: Vec<u8>,
}

impl EnvelopeV2 {
    /// Seals a header to `recipient_dh_public` and builds an envelope v2.
    ///
    /// A fresh ephemeral X25519 key and a fresh nonce are generated per call.
    /// `expires_at` is the relay expiry hint sealed into the authenticated
    /// routing prefix; pass zero for the relay default.
    pub fn seal(
        header: &Header,
        recipient_dh_public: &[u8; KEY_LEN],
        ciphertext: Vec<u8>,
        expires_at: u64,
    ) -> Result<Self, EnvelopeError> {
        let ephemeral = X25519KeyPair::generate()?;
        let nonce = random_bytes::<NONCE_LEN>()?;
        Self::seal_with_ephemeral(
            header,
            recipient_dh_public,
            &ephemeral,
            &nonce,
            ciphertext,
            expires_at,
        )
    }

    /// Deterministic sealing used by known-answer tests.
    fn seal_with_ephemeral(
        header: &Header,
        recipient_dh_public: &[u8; KEY_LEN],
        ephemeral: &X25519KeyPair,
        nonce: &[u8; NONCE_LEN],
        ciphertext: Vec<u8>,
        expires_at: u64,
    ) -> Result<Self, EnvelopeError> {
        header.validate()?;
        if ciphertext.is_empty() {
            return Err(EnvelopeError::InvalidField);
        }
        let size_class = bucket_for_len(ciphertext.len()).ok_or(EnvelopeError::InvalidField)?;
        let routing = Routing {
            mailbox: header.recipient,
            message_id: header.message_id,
            size_class: u64::try_from(size_class).map_err(|_| EnvelopeError::InvalidField)?,
            expires_at,
        };
        let padded = pad_header(&header.to_bytes()?)?;
        let shared = Zeroizing::new(ephemeral.diffie_hellman(recipient_dh_public)?);
        let key = header_key(&shared, &ephemeral.public_bytes(), recipient_dh_public)?;
        let aad = routing_aad(&routing)?;
        let ciphertext_and_tag = key.seal(nonce, &aad, &padded)?;
        let envelope = Self {
            routing,
            wrapped: WrappedHeader {
                ephemeral_public: ephemeral.public_bytes(),
                nonce: *nonce,
                ciphertext_and_tag,
            },
            ciphertext,
        };
        envelope.validate_wire()?;
        Ok(envelope)
    }

    /// Opens the sealed header with the recipient's identity DH key.
    ///
    /// Fails when the routing prefix was changed, the wrapping was tampered
    /// with, the envelope is addressed to another identity, or the decrypted
    /// header does not match the routing prefix.
    pub fn open(&self, identity: &Identity) -> Result<Header, EnvelopeError> {
        self.validate_wire()?;
        let shared = Zeroizing::new(identity.identity_dh(&self.wrapped.ephemeral_public)?);
        let key = header_key(
            &shared,
            &self.wrapped.ephemeral_public,
            &identity.dh_public(),
        )?;
        let aad = routing_aad(&self.routing)?;
        let padded = key.open(&self.wrapped.nonce, &aad, &self.wrapped.ciphertext_and_tag)?;
        let header_bytes = unpad_header(&padded)?;
        let header = Header::from_value(&cbor::decode(header_bytes)?)?;
        if header.recipient != self.routing.mailbox || header.message_id != self.routing.message_id
        {
            return Err(EnvelopeError::RoutingMismatch);
        }
        Ok(header)
    }

    /// Validates the relay-visible part of untrusted v2 envelope bytes.
    ///
    /// The relay needs the recipient mailbox, message id, size class, and
    /// expiry hint to route and account for a message. This decodes only the
    /// outer framing and the routing prefix, checks that the declared size
    /// class matches the ciphertext length, and **never opens or parses the
    /// sealed header**. Callers that store the envelope MUST store the original
    /// bytes, not a re-encoding.
    pub fn relay_routing(bytes: &[u8]) -> Result<Routing, EnvelopeError> {
        let value = cbor::decode(bytes)?;
        cbor::require_allowed_keys(&value, &[1, 2, 3])?;
        let routing = Routing::from_value(
            cbor::get(&value, 1).ok_or(EnvelopeError::Cbor(CborError::MissingField))?,
        )?;
        let wrapped = WrappedHeader::from_value(
            cbor::get(&value, 2).ok_or(EnvelopeError::Cbor(CborError::MissingField))?,
        )?;
        let ciphertext = cbor::require_bytes(&value, 3)?.to_vec();
        // The framing check is structural only. The sealed header stays opaque:
        // no key is derived and no header field is decoded here.
        Self {
            routing,
            wrapped,
            ciphertext,
        }
        .validate_wire()?;
        Ok(routing)
    }

    /// Encodes the envelope as canonical CBOR.
    pub fn to_bytes(&self) -> Result<Vec<u8>, EnvelopeError> {
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Encodes the envelope as a CBOR value.
    pub fn to_value(&self) -> Result<Value, EnvelopeError> {
        Ok(cbor::map(vec![
            (1, self.routing.to_value()?),
            (2, self.wrapped.to_value()?),
            (3, cbor::bytes(&self.ciphertext)),
        ])?)
    }

    /// Decodes an envelope v2 from canonical CBOR.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, EnvelopeError> {
        Self::from_value(&cbor::decode(bytes)?)
    }

    /// Decodes an envelope v2 from a CBOR value.
    pub fn from_value(value: &Value) -> Result<Self, EnvelopeError> {
        cbor::require_allowed_keys(value, &[1, 2, 3])?;
        let envelope = Self {
            routing: Routing::from_value(
                cbor::get(value, 1).ok_or(EnvelopeError::Cbor(CborError::MissingField))?,
            )?,
            wrapped: WrappedHeader::from_value(
                cbor::get(value, 2).ok_or(EnvelopeError::Cbor(CborError::MissingField))?,
            )?,
            ciphertext: cbor::require_bytes(value, 3)?.to_vec(),
        };
        envelope.validate_wire()?;
        Ok(envelope)
    }

    fn validate_wire(&self) -> Result<(), EnvelopeError> {
        if self.ciphertext.is_empty() {
            return Err(EnvelopeError::InvalidField);
        }
        let bucket = bucket_for_len(self.ciphertext.len()).ok_or(EnvelopeError::InvalidField)?;
        if u64::try_from(bucket).ok() != Some(self.routing.size_class) {
            return Err(EnvelopeError::SizeClassMismatch);
        }
        let wrapped_len = self.wrapped.ciphertext_and_tag.len();
        if wrapped_len < HEADER_PAD_CLASS + TAG_LEN
            || !(wrapped_len - TAG_LEN).is_multiple_of(HEADER_PAD_CLASS)
        {
            return Err(EnvelopeError::InvalidField);
        }
        Ok(())
    }
}

/// Outer wire layout of an untrusted envelope.
///
/// Both encodings are envelope version 1 on the inner header; only the outer
/// framing differs. A relay or client uses this to pick the correct parser
/// without guessing or falling back.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EnvelopeWireVersion {
    /// Plaintext header (the default).
    V1,
    /// Recipient-wrapped header ([`EnvelopeV2`], MET-13).
    V2,
}

/// Detects the outer wire layout without authenticating or decrypting anything.
///
/// The discriminator is field 2: a byte string is the v1 ciphertext, a map is
/// the v2 wrapped header. Anything else is rejected rather than treated as a
/// default version.
pub fn envelope_wire_version(bytes: &[u8]) -> Result<EnvelopeWireVersion, EnvelopeError> {
    let value = cbor::decode(bytes)?;
    cbor::require_allowed_keys(&value, &[1, 2, 3])?;
    match cbor::get(&value, 2) {
        Some(Value::Bytes(_)) => Ok(EnvelopeWireVersion::V1),
        Some(Value::Map(_)) => Ok(EnvelopeWireVersion::V2),
        _ => Err(EnvelopeError::InvalidField),
    }
}

/// Pads a header to the next [`HEADER_PAD_CLASS`] multiple.
fn pad_header(header: &[u8]) -> Result<Vec<u8>, EnvelopeError> {
    let needed = header
        .len()
        .checked_add(crate::padding::PAD_LEN_BYTES)
        .ok_or(EnvelopeError::InvalidField)?;
    let blocks = needed
        .checked_add(HEADER_PAD_CLASS - 1)
        .ok_or(EnvelopeError::InvalidField)?
        / HEADER_PAD_CLASS;
    let class = blocks
        .checked_mul(HEADER_PAD_CLASS)
        .ok_or(EnvelopeError::InvalidField)?;
    let pad_len = class - needed;
    let mut padded = Vec::with_capacity(class);
    padded.extend_from_slice(header);
    padded.resize(padded.len() + pad_len, 0);
    padded.extend_from_slice(
        &u32::try_from(pad_len)
            .map_err(|_| EnvelopeError::InvalidField)?
            .to_be_bytes(),
    );
    Ok(padded)
}

/// Validates and removes header padding.
fn unpad_header(padded: &[u8]) -> Result<&[u8], EnvelopeError> {
    if padded.len() < HEADER_PAD_CLASS || !padded.len().is_multiple_of(HEADER_PAD_CLASS) {
        return Err(EnvelopeError::InvalidHeaderPadding);
    }
    let suffix = &padded[padded.len() - crate::padding::PAD_LEN_BYTES..];
    let pad_len = u32::from_be_bytes(
        suffix
            .try_into()
            .map_err(|_| EnvelopeError::InvalidHeaderPadding)?,
    ) as usize;
    if pad_len > padded.len() - crate::padding::PAD_LEN_BYTES {
        return Err(EnvelopeError::InvalidHeaderPadding);
    }
    let payload_len = padded.len() - crate::padding::PAD_LEN_BYTES - pad_len;
    if padded[payload_len..padded.len() - crate::padding::PAD_LEN_BYTES]
        .iter()
        .any(|byte| *byte != 0)
    {
        return Err(EnvelopeError::InvalidHeaderPadding);
    }
    Ok(&padded[..payload_len])
}

/// Derives the per-envelope header key from the X25519 shared secret.
fn header_key(
    shared: &[u8; KEY_LEN],
    ephemeral_public: &[u8; KEY_LEN],
    recipient_dh_public: &[u8; KEY_LEN],
) -> Result<AeadKey, EnvelopeError> {
    let mut input = Vec::with_capacity(KEY_LEN * 2);
    input.extend_from_slice(ephemeral_public);
    input.extend_from_slice(recipient_dh_public);
    let info = domain_separator(HEADER_KEY_LABEL, &input);
    let key_bytes = Zeroizing::new(hkdf_sha256(None, shared, &info, KEY_LEN)?);
    Ok(AeadKey::from_slice(&key_bytes)?)
}

/// Associated data that binds the sealed header to the routing prefix.
fn routing_aad(routing: &Routing) -> Result<Vec<u8>, EnvelopeError> {
    Ok(domain_separator(HEADER_AAD_LABEL, &routing.to_bytes()?))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn header() -> Header {
        Header {
            version: ENVELOPE_VERSION,
            kind: EnvelopeType::Ratchet,
            suite: SUITE_CLASSIC,
            sender: SynaId::from_bytes([1_u8; 16]),
            sender_device: 0,
            recipient: SynaId::from_bytes([2_u8; 16]),
            recipient_device: 0,
            message_id: MessageId::from_bytes([3_u8; 16]),
            timestamp: 1_700_000_000_000,
            group_id: None,
            group_epoch: None,
            membership_hash: None,
            session_id: Some([4_u8; 16]),
            ratchet: Some(RatchetHeader {
                dh_public: [5_u8; 32],
                previous_chain_length: 0,
                message_number: 7,
            }),
            handshake: None,
        }
    }

    #[test]
    fn envelope_round_trip() {
        let envelope = Envelope {
            header: header(),
            ciphertext: vec![1, 2, 3, 4],
            signature: None,
        };
        let bytes = envelope.to_bytes().unwrap();
        assert_eq!(Envelope::from_bytes(&bytes).unwrap(), envelope);
        assert!(
            envelope
                .associated_data()
                .unwrap()
                .starts_with(b"Syna/v0.1/envelope-aad\0")
        );
    }

    #[test]
    fn non_canonical_envelope_rejected() {
        let envelope = Envelope {
            header: header(),
            ciphertext: vec![1, 2, 3, 4],
            signature: None,
        };
        let canonical = envelope.to_bytes().unwrap();
        let Value::Map(mut entries) = cbor::decode(&canonical).unwrap() else {
            panic!("expected map");
        };
        entries.swap(0, 1);
        let non_canonical = cbor::encode(&Value::Map(entries)).unwrap();
        assert_ne!(canonical, non_canonical);
        assert!(matches!(
            Envelope::from_bytes(&non_canonical),
            Err(EnvelopeError::Cbor(CborError::NonCanonical))
        ));
    }

    #[test]
    fn group_fields_must_be_complete() {
        let mut header = header();
        header.group_id = Some([9_u8; 16]);
        assert!(matches!(
            header.validate(),
            Err(EnvelopeError::InvalidGroupFields)
        ));
    }

    #[test]
    fn init_requires_handshake() {
        let mut header = header();
        header.kind = EnvelopeType::Init;
        assert!(header.validate().is_err());
    }

    #[test]
    fn unknown_type_fails() {
        let changed = cbor::map(vec![
            (1, cbor::uint(u64::from(ENVELOPE_VERSION))),
            (2, cbor::uint(99)),
            (3, cbor::uint(u64::from(SUITE_CLASSIC))),
            (4, cbor::bytes(&[1_u8; 16])),
            (5, cbor::uint(0)),
            (6, cbor::bytes(&[2_u8; 16])),
            (7, cbor::uint(0)),
            (8, cbor::bytes(&[3_u8; 16])),
            (9, cbor::uint(0)),
            (10, Value::Null),
            (11, Value::Null),
            (12, Value::Null),
            (13, cbor::bytes(&[4_u8; 16])),
            (14, Value::Null),
            (15, Value::Null),
        ])
        .unwrap();
        let bytes = cbor::encode(&changed).unwrap();
        assert!(Header::from_value(&cbor::decode(&bytes).unwrap()).is_err());
    }

    fn envelope() -> Envelope {
        Envelope {
            header: header(),
            ciphertext: vec![1, 2, 3, 4],
            signature: None,
        }
    }

    fn map_entries_mut(value: &mut Value) -> &mut Vec<(Value, Value)> {
        let Value::Map(entries) = value else {
            panic!("expected a CBOR map");
        };
        entries
    }

    fn nested_mut(value: &mut Value, key: u64) -> &mut Value {
        map_entries_mut(value)
            .iter_mut()
            .find_map(|(candidate, field)| (cbor::integer(candidate) == Some(key)).then_some(field))
            .expect("nested field")
    }

    fn push_field(value: &mut Value, key: u64) {
        map_entries_mut(value).push((Value::Integer(key.into()), cbor::uint(1)));
    }

    #[test]
    fn unknown_header_and_nested_keys_rejected() {
        let mut value = header().to_value().unwrap();
        push_field(&mut value, 16);
        assert!(matches!(
            Header::from_value(&value),
            Err(EnvelopeError::Cbor(CborError::UnknownField))
        ));

        let mut value = header().to_value().unwrap();
        push_field(nested_mut(&mut value, 14), 4);
        assert!(matches!(
            Header::from_value(&value),
            Err(EnvelopeError::Cbor(CborError::UnknownField))
        ));

        let mut handshake_header = header();
        handshake_header.kind = EnvelopeType::Init;
        handshake_header.ratchet = None;
        handshake_header.handshake = Some(HandshakeHeader {
            identity_doc: vec![1, 2, 3],
            ephemeral_public: [6_u8; 32],
            signed_prekey_id: 7,
            one_time_prekey_id: None,
            init_nonce: [8_u8; 32],
            ratchet_public: [9_u8; 32],
            pq_prekey_id: None,
            pq_ciphertext: None,
            rekey: false,
        });
        let mut value = handshake_header.to_value().unwrap();
        push_field(nested_mut(&mut value, 15), 10);
        assert!(matches!(
            Header::from_value(&value),
            Err(EnvelopeError::Cbor(CborError::UnknownField))
        ));
    }

    #[test]
    fn rekey_marker_is_additive_and_authenticated_shape() {
        let mut handshake_header = header();
        handshake_header.kind = EnvelopeType::Init;
        handshake_header.ratchet = None;
        handshake_header.handshake = Some(HandshakeHeader {
            identity_doc: vec![1, 2, 3],
            ephemeral_public: [6_u8; 32],
            signed_prekey_id: 7,
            one_time_prekey_id: None,
            init_nonce: [8_u8; 32],
            ratchet_public: [9_u8; 32],
            pq_prekey_id: None,
            pq_ciphertext: None,
            rekey: true,
        });
        let value = handshake_header.to_value().unwrap();
        let bytes = cbor::encode(&value).unwrap();
        let decoded = Header::from_value(&cbor::decode(&bytes).unwrap()).unwrap();
        assert!(decoded.handshake.as_ref().unwrap().rekey);
        assert_eq!(decoded.to_bytes().unwrap(), bytes);

        // A non-boolean marker is rejected rather than treated as true.
        let mut bad = value;
        *nested_mut(nested_mut(&mut bad, 15), 9) = cbor::uint(2);
        assert!(matches!(
            Header::from_value(&bad),
            Err(EnvelopeError::InvalidField)
        ));
    }

    #[test]
    fn unknown_envelope_key_rejected() {
        let mut value = envelope().to_value().unwrap();
        push_field(&mut value, 4);
        assert!(matches!(
            Envelope::from_value(&value),
            Err(EnvelopeError::Cbor(CborError::UnknownField))
        ));
    }

    #[test]
    fn non_null_v1_signature_rejected() {
        let mut envelope = envelope();
        envelope.signature = Some([7_u8; ED25519_SIGNATURE_LEN]);
        let bytes = envelope.to_bytes().unwrap();
        assert!(matches!(
            Envelope::from_bytes(&bytes),
            Err(EnvelopeError::InvalidSignature)
        ));
    }

    #[test]
    fn reserved_type_five_rejected() {
        let mut value = header().to_value().unwrap();
        *nested_mut(&mut value, 2) = cbor::uint(u64::from(EnvelopeType::GroupInvite as u8));
        assert!(matches!(
            Header::from_value(&value),
            Err(EnvelopeError::ReservedType)
        ));

        let mut reserved = envelope();
        reserved.header.kind = EnvelopeType::GroupInvite;
        assert!(matches!(
            reserved.header.validate(),
            Err(EnvelopeError::ReservedType)
        ));
    }

    #[test]
    fn unsupported_version_wins_over_unknown_fields() {
        let mut value = header().to_value().unwrap();
        *nested_mut(&mut value, 1) = cbor::uint(u64::from(ENVELOPE_VERSION) + 1);
        push_field(&mut value, 16);
        assert!(matches!(
            Header::from_value(&value),
            Err(EnvelopeError::UnsupportedVersion)
        ));

        let mut value = envelope().to_value().unwrap();
        *nested_mut(nested_mut(&mut value, 1), 1) = cbor::uint(u64::from(ENVELOPE_VERSION) + 1);
        push_field(&mut value, 4);
        assert!(matches!(
            Envelope::from_value(&value),
            Err(EnvelopeError::UnsupportedVersion)
        ));
    }

    #[test]
    fn current_envelope_reencodes_exactly() {
        let envelope = envelope();
        let bytes = envelope.to_bytes().unwrap();
        let decoded = Envelope::from_bytes(&bytes).unwrap();
        assert_eq!(decoded, envelope);
        assert_eq!(decoded.to_bytes().unwrap(), bytes);
        assert!(decoded.signature.is_none());
    }

    fn v2_header() -> (Identity, Header) {
        let recipient = Identity::from_secrets([0x42; 32], [0x24; 32]);
        let mut header = header();
        header.recipient = recipient.syna_id();
        header.message_id = MessageId::from_bytes([0x33; 16]);
        (recipient, header)
    }

    /// Deterministic known-answer vector for the v2 header wrapper.
    ///
    /// The constants were generated once from this implementation with the
    /// fixed identity, ephemeral secret, nonce, header, and 512-byte
    /// ciphertext below. They are regression pins, not proofs of security.
    #[test]
    fn v2_header_wrap_known_answer() {
        let (recipient, header) = v2_header();
        let ephemeral = X25519KeyPair::from_secret_bytes(&[0x11; 32]);
        let nonce = [0x22; 12];
        let envelope = EnvelopeV2::seal_with_ephemeral(
            &header,
            &recipient.dh_public(),
            &ephemeral,
            &nonce,
            vec![0xcc; 512],
            1_700_000_060_000,
        )
        .unwrap();

        let encoded = envelope.to_bytes().unwrap();
        let routing = hex::encode(envelope.routing.to_bytes().unwrap());
        let wrapped = hex::encode(cbor::encode(&envelope.wrapped.to_value().unwrap()).unwrap());
        let digest = hex::encode(crypto::sha256(&encoded));
        assert_eq!(
            routing,
            "a401503097e2dee2cb4a34b53840cdb705aed702503333333333333333333333333333333303190200041b0000018bcfe65260"
        );
        assert_eq!(
            wrapped,
            "a30158207b4e909bbe7ffe44c465a220037d608ee35897d31ef972f07f74892cb0f73f13024c2222222222222222222222220358d05be7fa523c4d253f51ea97b0541c523b254b7d4b0b64e2124a7b7aaf0f646fc108b220bdbd04343a3998a5af147ec89325dfe4d6fa87bee7bb41c89dce01993cd072d8aee527a04ae882d1a7691ce03a27166f91f458879c369a355d90ecae1293ac0906ad8250ff1b9f0dcf9dd4993c9c0f640e39392f93be181efee82dac18c97e76597745a5d8253492427433f4f3fcf1df3a8d98d7a0b3decdbfeca1d5dedd3b9741371904fbe250f51e60eb6a9e9bd5e8ea7c17f7189a4e45aa799bd6020538e11ee84a6db54fddb4ff58bf3fed"
        );
        assert_eq!(
            digest,
            "86e219668f0fd682c16937bba5cf3baa6994476db83f8b486a3a18d95a9c3fab"
        );
        assert_eq!(envelope.routing.size_class, 512);
        assert_eq!(envelope.wrapped.ephemeral_public, ephemeral.public_bytes());

        let decoded = EnvelopeV2::from_bytes(&encoded).unwrap();
        assert_eq!(decoded, envelope);
        assert_eq!(decoded.open(&recipient).unwrap(), header);

        // The routing prefix is the header AEAD associated data.
        let mut tampered = envelope.clone();
        tampered.routing.expires_at += 1;
        assert!(tampered.open(&recipient).is_err());
    }

    #[test]
    fn v2_header_pads_to_a_64_byte_class() {
        for header_len in [1_usize, 5, 59, 60, 61, 100, 1_000] {
            let padded = pad_header(&vec![0x5a; header_len]).unwrap();
            assert_eq!(padded.len() % HEADER_PAD_CLASS, 0);
            assert!(padded.len() >= header_len + crate::padding::PAD_LEN_BYTES);
            assert_eq!(unpad_header(&padded).unwrap().len(), header_len);
        }
        assert!(unpad_header(&[0_u8; HEADER_PAD_CLASS - 1]).is_err());
    }

    #[test]
    fn v2_size_class_must_match_ciphertext() {
        let (recipient, header) = v2_header();
        let ephemeral = X25519KeyPair::from_secret_bytes(&[0x11; 32]);
        let mut envelope = EnvelopeV2::seal_with_ephemeral(
            &header,
            &recipient.dh_public(),
            &ephemeral,
            &[0x22; 12],
            vec![0xcc; 512],
            0,
        )
        .unwrap();
        envelope.routing.size_class = 1_024;
        assert!(matches!(
            EnvelopeV2::from_value(&envelope.to_value().unwrap()),
            Err(EnvelopeError::SizeClassMismatch)
        ));
    }

    #[test]
    fn wire_version_detection_is_structural() {
        let (recipient, header) = v2_header();
        let v2 = EnvelopeV2::seal(
            &header,
            &recipient.dh_public(),
            vec![0xcc; 512],
            1_700_000_000_000,
        )
        .unwrap();
        let v2_bytes = v2.to_bytes().unwrap();
        assert_eq!(
            envelope_wire_version(&v2_bytes).unwrap(),
            EnvelopeWireVersion::V2
        );
        let v1_bytes = Envelope {
            header,
            ciphertext: vec![0xcc; 512],
            signature: None,
        }
        .to_bytes()
        .unwrap();
        assert_eq!(
            envelope_wire_version(&v1_bytes).unwrap(),
            EnvelopeWireVersion::V1
        );
        assert!(envelope_wire_version(b"not cbor").is_err());
    }

    #[test]
    fn relay_routing_reads_only_the_prefix_and_size_class() {
        let (recipient, header) = v2_header();
        let envelope = EnvelopeV2::seal(
            &header,
            &recipient.dh_public(),
            vec![0xcc; 1_024],
            1_700_000_060_000,
        )
        .unwrap();
        let bytes = envelope.to_bytes().unwrap();
        let routing = EnvelopeV2::relay_routing(&bytes).unwrap();
        assert_eq!(routing, envelope.routing);
        assert_eq!(routing.mailbox, header.recipient);
        assert_eq!(routing.message_id, header.message_id);
        assert_eq!(routing.size_class, 1_024);

        // A lying size class is rejected before the relay stores the bytes.
        let mut changed = envelope.clone();
        changed.routing.size_class = 2_048;
        let changed_bytes = changed.to_bytes().unwrap();
        assert!(matches!(
            EnvelopeV2::relay_routing(&changed_bytes),
            Err(EnvelopeError::SizeClassMismatch)
        ));

        // The relay path never needs the recipient's private key; the sealed
        // header is not parsed. Garbage in the wrapped blob is still a
        // structural error, not a silent success.
        let mut value = cbor::decode(&bytes).unwrap();
        let Value::Map(entries) = &mut value else {
            panic!("expected map");
        };
        entries
            .iter_mut()
            .find(|(key, _)| cbor::integer(key) == Some(2))
            .expect("wrapped field")
            .1 = Value::Null;
        let broken = cbor::encode(&value).unwrap();
        assert!(EnvelopeV2::relay_routing(&broken).is_err());
    }
}
