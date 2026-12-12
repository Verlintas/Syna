//! Long-term identity documents and self-certifying Syna IDs.
//!
//! An identity is an Ed25519 signing key plus a signed X25519 DH key. The
//! identity document is canonical CBOR and is signed by the Ed25519 key. Names
//! and avatar references are server-visible metadata in v1.
//!
//! # Version 2: composite Ed25519 + ML-DSA-65 identity (PQ-04)
//!
//! A v2 document adds an ML-DSA-65 public key and a second signature. The Syna
//! ID still commits to the Ed25519 key, so IDs, safety numbers, and QR payloads
//! do not change; the PQ key is bound by `pq_key_id = SHA-256(pq_public_key)`
//! inside the document. Both signed payloads name **both** public keys, so
//! removing either signature, replacing the PQ key, or replacing the Ed25519
//! key invalidates the document.
//!
//! v2 is capability-gated ([`crate::capability::CAPABILITY_PQ_SIGNATURES`]) and
//! is not a default: [`Identity::document`] keeps producing v1 documents, and
//! [`IdentityDoc::verify`] accepts both versions in compatibility mode.
//! [`IdentityDoc::verify_with_state`] carries the sticky per-peer upgrade state
//! so a peer that has shown a v2 document can never silently return to v1.
//!
//! The ML-DSA-65 signing seed is derived from the Ed25519 identity seed with a
//! domain-separated SHA-256 (`pq-identity-seed`). That keeps the existing
//! at-rest format unchanged (no new secret to store) while the signatures make
//! the two keys a single composite identity. Losing the Ed25519 seed already
//! means losing the identity.

use crate::SynaId;
use crate::cbor::{self, CborError};
use crate::crypto::{
    self, CryptoError, ED25519_PUBLIC_LEN, ED25519_SIGNATURE_LEN, Ed25519KeyPair, KEY_LEN,
    X25519KeyPair, domain_separator,
};
use crate::encoding::EncodingError;
use crate::pq_sig::{
    self, MLDSA65_PUBLIC_LEN, MLDSA65_SIGNATURE_LEN, PQ_KEY_ID_LEN, PqSignatureError,
    PqSignatureState, PqSigningKeyPair,
};
use ciborium::value::Value;
use thiserror::Error;
use zeroize::Zeroizing;

/// Maximum display-name length in Unicode scalar values.
pub const MAX_DISPLAY_NAME_SCALARS: usize = 50;
/// Maximum display-name length in UTF-8 bytes.
pub const MAX_DISPLAY_NAME_BYTES: usize = 200;
/// v1 device identifier.
pub const V1_DEVICE_ID: u16 = 0;
/// Classic identity-document version.
pub const IDENTITY_DOC_VERSION: u64 = 1;
/// Composite Ed25519 + ML-DSA-65 identity-document version.
pub const IDENTITY_DOC_VERSION_V2: u64 = 2;
/// Domain label for the v1 Ed25519 identity-document signature.
pub const IDENTITY_DOC_SIGNATURE_LABEL: &str = "identity-doc";
/// Domain label for the v2 Ed25519 identity-document signature.
pub const IDENTITY_DOC_V2_SIGNATURE_LABEL: &str = "identity-doc-v2";
/// Domain label for the v2 ML-DSA-65 identity-document signature.
pub const IDENTITY_DOC_V2_PQ_SIGNATURE_LABEL: &str = "identity-doc-v2-pq";

// Exact v1 signed identity-document key set.
const IDENTITY_DOC_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9, 10];
// v2 adds the PQ public key (10), its binding id (11), and the PQ signature
// (13); the Ed25519 signature stays at key 12 because key 10 is taken.
const IDENTITY_DOC_V2_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13];

/// A server-issued avatar reference and its image hash.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct AvatarRef {
    /// Server-issued 16-byte avatar identifier.
    pub id: [u8; 16],
    /// SHA-256 of the exact image bytes.
    pub hash: [u8; 32],
}

/// The ML-DSA-65 half of a v2 identity document.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PqIdentityMaterial {
    /// ML-DSA-65 verifying (public) key.
    pub public_key: [u8; MLDSA65_PUBLIC_LEN],
    /// `SHA-256(public_key)`, repeated in the signed payload.
    pub key_id: [u8; PQ_KEY_ID_LEN],
    /// ML-DSA-65 signature over the unsigned v2 document.
    pub signature: [u8; MLDSA65_SIGNATURE_LEN],
}

/// Errors returned by identity operations.
#[derive(Debug, Error)]
pub enum IdentityError {
    /// CBOR encoding or decoding failed.
    #[error("identity CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// A cryptographic operation failed.
    #[error("identity crypto error: {0}")]
    Crypto(#[from] CryptoError),
    /// Identifier encoding failed.
    #[error("identity encoding error: {0}")]
    Encoding(#[from] EncodingError),
    /// The document version is unsupported.
    #[error("unsupported identity document version")]
    UnsupportedVersion,
    /// v1 only supports device 0.
    #[error("v1 only supports device 0")]
    InvalidDeviceId,
    /// The display name is empty, too long, or contains forbidden characters.
    #[error("invalid display name")]
    InvalidDisplayName,
    /// Avatar ID and hash were not both present or both absent.
    #[error("invalid avatar reference")]
    InvalidAvatar,
    /// A signature did not verify.
    #[error("identity signature verification failed")]
    InvalidSignature,
    /// A v2 document is missing its ML-DSA-65 material.
    #[error("v2 identity document is missing its ML-DSA-65 signature")]
    MissingPqSignature,
    /// A v1 document carried ML-DSA-65 material.
    #[error("ML-DSA-65 material is not allowed in a v1 identity document")]
    PqSignatureNotAllowed,
    /// The `pq_key_id` field does not hash the public key it is paired with.
    #[error("pq_key_id does not match the ML-DSA-65 public key")]
    InvalidPqKeyId,
    /// A v1 document arrived after the peer upgraded to v2.
    #[error("refusing a v1 identity document after the peer upgraded to ML-DSA-65")]
    Downgrade,
}

impl From<PqSignatureError> for IdentityError {
    fn from(_: PqSignatureError) -> Self {
        Self::Downgrade
    }
}

/// Derives the ML-DSA-65 signing seed from the Ed25519 identity seed.
///
/// The result is returned in `Zeroizing` storage so the derived secret does not
/// linger in a stack temporary.
#[must_use]
fn identity_pq_seed(ed25519_seed: &[u8; KEY_LEN]) -> Zeroizing<[u8; pq_sig::MLDSA65_SEED_LEN]> {
    Zeroizing::new(crypto::hash_labeled("pq-identity-seed", ed25519_seed))
}

/// A long-term Syna identity.
pub struct Identity {
    signing: Ed25519KeyPair,
    dh: X25519KeyPair,
    pq_signing: PqSigningKeyPair,
}

impl Identity {
    /// Generates a fresh identity.
    pub fn generate() -> Result<Self, IdentityError> {
        let signing = Ed25519KeyPair::generate()?;
        let signing_seed = Zeroizing::new(signing.seed_bytes());
        let pq_signing = PqSigningKeyPair::from_seed(&identity_pq_seed(&signing_seed));
        Ok(Self {
            signing,
            dh: X25519KeyPair::generate()?,
            pq_signing,
        })
    }

    /// Reconstructs an identity from a signing seed and an X25519 secret.
    #[must_use]
    pub fn from_secrets(signing_seed: [u8; KEY_LEN], dh_secret: [u8; KEY_LEN]) -> Self {
        let signing_seed = Zeroizing::new(signing_seed);
        let dh_secret = Zeroizing::new(dh_secret);
        let signing = Ed25519KeyPair::from_seed(&signing_seed);
        let pq_signing = PqSigningKeyPair::from_seed(&identity_pq_seed(&signing_seed));
        Self {
            signing,
            dh: X25519KeyPair::from_secret_bytes(&dh_secret),
            pq_signing,
        }
    }

    /// Returns the self-certifying Syna ID.
    #[must_use]
    pub fn syna_id(&self) -> SynaId {
        SynaId::from_public_key(&self.signing_public())
    }

    /// Returns the Ed25519 signing public key.
    #[must_use]
    pub fn signing_public(&self) -> [u8; ED25519_PUBLIC_LEN] {
        self.signing.public_bytes()
    }

    /// Returns the 32-byte Ed25519 signing seed for crate-internal MLS use.
    #[must_use]
    pub(crate) fn signing_seed(&self) -> [u8; KEY_LEN] {
        self.signing.seed_bytes()
    }

    /// Returns the signed X25519 DH public key.
    #[must_use]
    pub fn dh_public(&self) -> [u8; KEY_LEN] {
        self.dh.public_bytes()
    }

    /// Returns the ML-DSA-65 public key bound into v2 documents.
    #[must_use]
    pub fn pq_signing_public(&self) -> [u8; MLDSA65_PUBLIC_LEN] {
        self.pq_signing.public_key()
    }

    /// Returns `SHA-256(pq_public_key)`, the document's `pq_key_id`.
    #[must_use]
    pub fn pq_key_id(&self) -> [u8; PQ_KEY_ID_LEN] {
        self.pq_signing.key_id()
    }

    /// Signs domain-separated data with the identity key.
    #[must_use]
    pub fn sign_domain(&self, label: &str, data: &[u8]) -> [u8; ED25519_SIGNATURE_LEN] {
        self.signing.sign(&domain_separator(label, data))
    }

    /// Signs domain-separated data with the ML-DSA-65 identity key.
    #[must_use]
    pub fn sign_domain_pq(&self, label: &str, data: &[u8]) -> [u8; MLDSA65_SIGNATURE_LEN] {
        self.pq_signing.sign(&domain_separator(label, data))
    }

    /// Creates and signs a classic (v1) identity document.
    pub fn document(
        &self,
        display_name: &str,
        avatar: Option<AvatarRef>,
        profile_version: u64,
        created_at: u64,
    ) -> Result<IdentityDoc, IdentityError> {
        let mut document =
            self.unsigned_document(display_name, avatar, profile_version, created_at)?;
        let unsigned = document.unsigned_bytes()?;
        document.signature = self
            .signing
            .sign(&domain_separator(IDENTITY_DOC_SIGNATURE_LABEL, &unsigned));
        Ok(document)
    }

    /// Creates and signs a composite (v2) identity document.
    ///
    /// The document is only produced when the caller decided to use the
    /// `pq-signatures` capability; nothing here changes a default.
    pub fn document_v2(
        &self,
        display_name: &str,
        avatar: Option<AvatarRef>,
        profile_version: u64,
        created_at: u64,
    ) -> Result<IdentityDoc, IdentityError> {
        let mut document =
            self.unsigned_document(display_name, avatar, profile_version, created_at)?;
        document.version = IDENTITY_DOC_VERSION_V2;
        document.pq = Some(Box::new(PqIdentityMaterial {
            public_key: self.pq_signing_public(),
            key_id: self.pq_key_id(),
            signature: [0_u8; MLDSA65_SIGNATURE_LEN],
        }));
        let unsigned = document.unsigned_bytes()?;
        document.signature = self.signing.sign(&domain_separator(
            IDENTITY_DOC_V2_SIGNATURE_LABEL,
            &unsigned,
        ));
        let pq_signature = self.pq_signing.sign(&domain_separator(
            IDENTITY_DOC_V2_PQ_SIGNATURE_LABEL,
            &unsigned,
        ));
        if let Some(pq) = document.pq.as_mut() {
            pq.signature = pq_signature;
        }
        Ok(document)
    }

    fn unsigned_document(
        &self,
        display_name: &str,
        avatar: Option<AvatarRef>,
        profile_version: u64,
        created_at: u64,
    ) -> Result<IdentityDoc, IdentityError> {
        validate_display_name(display_name)?;
        if let Some(avatar) = avatar
            && avatar.hash == [0_u8; 32]
        {
            return Err(IdentityError::InvalidAvatar);
        }
        Ok(IdentityDoc {
            version: IDENTITY_DOC_VERSION,
            signing_public: self.signing_public(),
            dh_public: self.dh_public(),
            device_id: V1_DEVICE_ID,
            display_name: display_name.to_owned(),
            avatar,
            profile_version,
            created_at,
            signature: [0_u8; ED25519_SIGNATURE_LEN],
            pq: None,
        })
    }

    /// Performs X25519 using the identity DH key.
    pub fn identity_dh(&self, peer: &[u8; KEY_LEN]) -> Result<[u8; KEY_LEN], CryptoError> {
        self.dh.diffie_hellman(peer)
    }
}

/// A signed identity document.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct IdentityDoc {
    /// Document version: 1 (classic) or 2 (composite).
    pub version: u64,
    /// Ed25519 signing public key.
    pub signing_public: [u8; ED25519_PUBLIC_LEN],
    /// X25519 DH public key.
    pub dh_public: [u8; KEY_LEN],
    /// Device identifier; 0 in v1.
    pub device_id: u16,
    /// Display name (server-visible metadata).
    pub display_name: String,
    /// Optional server-issued avatar reference.
    pub avatar: Option<AvatarRef>,
    /// Monotonic profile version; starts at 0.
    pub profile_version: u64,
    /// Creation/update time in Unix milliseconds.
    pub created_at: u64,
    /// Ed25519 signature over the unsigned map.
    pub signature: [u8; ED25519_SIGNATURE_LEN],
    /// ML-DSA-65 material; present exactly in v2 documents.
    pub pq: Option<Box<PqIdentityMaterial>>,
}

impl IdentityDoc {
    /// Returns the self-certifying Syna ID derived from the Ed25519 signing key.
    ///
    /// The Syna ID never commits to the PQ key, so v1 and v2 documents for the
    /// same identity have the same ID, QR payload, and safety number.
    #[must_use]
    pub fn syna_id(&self) -> SynaId {
        SynaId::from_public_key(&self.signing_public)
    }

    /// Whether this is a composite v2 document.
    #[must_use]
    pub fn is_v2(&self) -> bool {
        self.version == IDENTITY_DOC_VERSION_V2
    }

    /// Returns the ML-DSA-65 public key of a v2 document.
    #[must_use]
    pub fn pq_public_key(&self) -> Option<&[u8; MLDSA65_PUBLIC_LEN]> {
        self.pq.as_ref().map(|pq| &pq.public_key)
    }

    /// Returns the `pq_key_id` of a v2 document.
    #[must_use]
    pub fn pq_key_id(&self) -> Option<&[u8; PQ_KEY_ID_LEN]> {
        self.pq.as_ref().map(|pq| &pq.key_id)
    }

    fn base_entries(&self) -> Result<Vec<(u64, Value)>, IdentityError> {
        let avatar_id = self
            .avatar
            .map_or(Value::Null, |avatar| cbor::bytes(&avatar.id));
        let avatar_hash = self
            .avatar
            .map_or(Value::Null, |avatar| cbor::bytes(&avatar.hash));
        Ok(vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(&self.signing_public)),
            (3, cbor::bytes(&self.dh_public)),
            (4, cbor::uint(u64::from(self.device_id))),
            (5, cbor::text(&self.display_name)),
            (6, avatar_id),
            (7, avatar_hash),
            (8, cbor::uint(self.profile_version)),
            (9, cbor::uint(self.created_at)),
        ])
    }

    /// Builds the canonical unsigned map covered by both signatures.
    ///
    /// v1 has keys 1..9; v2 has keys 1..9 plus the PQ public key (10) and its
    /// `pq_key_id` binding (11). Both signatures cover the same map.
    pub fn unsigned_value(&self) -> Result<Value, IdentityError> {
        let mut entries = self.base_entries()?;
        match self.version {
            IDENTITY_DOC_VERSION => {}
            IDENTITY_DOC_VERSION_V2 => {
                let pq = self.pq.as_ref().ok_or(IdentityError::MissingPqSignature)?;
                entries.push((10, cbor::bytes(&pq.public_key)));
                entries.push((11, cbor::bytes(&pq.key_id)));
            }
            _ => return Err(IdentityError::UnsupportedVersion),
        }
        Ok(cbor::map(entries)?)
    }

    /// Builds the canonical signed map.
    ///
    /// v1 has keys 1..10; v2 has keys 1..13: 12 is the Ed25519 signature and 13
    /// the ML-DSA-65 signature.
    pub fn value(&self) -> Result<Value, IdentityError> {
        let mut entries = self.base_entries()?;
        match self.version {
            IDENTITY_DOC_VERSION => {
                entries.push((10, cbor::bytes(&self.signature)));
            }
            IDENTITY_DOC_VERSION_V2 => {
                let pq = self.pq.as_ref().ok_or(IdentityError::MissingPqSignature)?;
                entries.push((10, cbor::bytes(&pq.public_key)));
                entries.push((11, cbor::bytes(&pq.key_id)));
                entries.push((12, cbor::bytes(&self.signature)));
                entries.push((13, cbor::bytes(&pq.signature)));
            }
            _ => return Err(IdentityError::UnsupportedVersion),
        }
        Ok(cbor::map(entries)?)
    }

    /// Returns the canonical unsigned bytes covered by the signatures.
    pub fn unsigned_bytes(&self) -> Result<Vec<u8>, IdentityError> {
        Ok(cbor::encode(&self.unsigned_value()?)?)
    }

    /// Returns the canonical signed bytes.
    pub fn to_bytes(&self) -> Result<Vec<u8>, IdentityError> {
        Ok(cbor::encode(&self.value()?)?)
    }

    /// Decodes a canonical signed document without verifying it.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, IdentityError> {
        let value = cbor::decode(bytes)?;
        Self::from_value(&value)
    }

    /// Decodes a value without verifying it.
    pub fn from_value(value: &Value) -> Result<Self, IdentityError> {
        let version = cbor::require_uint(value, 1)?;
        let (pq, signature) = match version {
            IDENTITY_DOC_VERSION => {
                cbor::require_allowed_keys(value, IDENTITY_DOC_KEYS)?;
                let signature: [u8; ED25519_SIGNATURE_LEN] = cbor::require_bytes(value, 10)?
                    .try_into()
                    .map_err(|_| IdentityError::InvalidSignature)?;
                (None, signature)
            }
            IDENTITY_DOC_VERSION_V2 => {
                cbor::require_allowed_keys(value, IDENTITY_DOC_V2_KEYS)?;
                let public_key: [u8; MLDSA65_PUBLIC_LEN] = cbor::require_bytes(value, 10)?
                    .try_into()
                    .map_err(|_| IdentityError::InvalidPqKeyId)?;
                let key_id: [u8; PQ_KEY_ID_LEN] = cbor::require_bytes(value, 11)?
                    .try_into()
                    .map_err(|_| IdentityError::InvalidPqKeyId)?;
                let signature: [u8; ED25519_SIGNATURE_LEN] = cbor::require_bytes(value, 12)?
                    .try_into()
                    .map_err(|_| IdentityError::InvalidSignature)?;
                let pq_signature: [u8; MLDSA65_SIGNATURE_LEN] = cbor::require_bytes(value, 13)?
                    .try_into()
                    .map_err(|_| IdentityError::InvalidSignature)?;
                (
                    Some(Box::new(PqIdentityMaterial {
                        public_key,
                        key_id,
                        signature: pq_signature,
                    })),
                    signature,
                )
            }
            _ => return Err(IdentityError::UnsupportedVersion),
        };
        let signing_public: [u8; ED25519_PUBLIC_LEN] = cbor::require_bytes(value, 2)?
            .try_into()
            .map_err(|_| IdentityError::InvalidSignature)?;
        let dh_public: [u8; KEY_LEN] = cbor::require_bytes(value, 3)?
            .try_into()
            .map_err(|_| IdentityError::InvalidSignature)?;
        let device_id = u16::try_from(cbor::require_uint(value, 4)?)
            .map_err(|_| IdentityError::InvalidDeviceId)?;
        let display_name = cbor::require_text(value, 5)?.to_owned();
        let avatar_id = cbor::optional_bytes(value, 6)?;
        let avatar_hash = cbor::optional_bytes(value, 7)?;
        let avatar = match (avatar_id, avatar_hash) {
            (None, None) => None,
            (Some(id), Some(hash)) => Some(AvatarRef {
                id: id.try_into().map_err(|_| IdentityError::InvalidAvatar)?,
                hash: hash.try_into().map_err(|_| IdentityError::InvalidAvatar)?,
            }),
            _ => return Err(IdentityError::InvalidAvatar),
        };
        let profile_version = cbor::require_uint(value, 8)?;
        let created_at = cbor::require_uint(value, 9)?;
        let document = Self {
            version,
            signing_public,
            dh_public,
            device_id,
            display_name,
            avatar,
            profile_version,
            created_at,
            signature,
            pq,
        };
        document.validate()?;
        Ok(document)
    }

    /// Verifies the document in compatibility mode.
    ///
    /// v1 documents keep verifying exactly as before; a v2 document verifies
    /// only when **both** signatures are valid. Use
    /// [`IdentityDoc::verify_with_state`] to enforce a sticky per-peer upgrade.
    pub fn verify(&self) -> Result<(), IdentityError> {
        self.verify_with_state(PqSignatureState::compatibility())
            .map(|_| ())
    }

    /// Verifies the document and advances the per-peer sticky state.
    ///
    /// Returns the state to store for this peer: it becomes upgraded after the
    /// first valid v2 document. If the state is already upgraded, a v1 document
    /// is rejected with [`IdentityError::Downgrade`] instead of being accepted.
    pub fn verify_with_state(
        &self,
        state: PqSignatureState,
    ) -> Result<PqSignatureState, IdentityError> {
        self.validate()?;
        let v2 = self.is_v2();
        state.check(v2)?;
        let unsigned = self.unsigned_bytes()?;
        if v2 {
            let pq = self.pq.as_ref().ok_or(IdentityError::MissingPqSignature)?;
            crypto::verify_ed25519(
                &self.signing_public,
                &domain_separator(IDENTITY_DOC_V2_SIGNATURE_LABEL, &unsigned),
                &self.signature,
            )?;
            pq_sig::verify(
                &pq.public_key,
                &domain_separator(IDENTITY_DOC_V2_PQ_SIGNATURE_LABEL, &unsigned),
                &pq.signature,
            )?;
        } else {
            crypto::verify_ed25519(
                &self.signing_public,
                &domain_separator(IDENTITY_DOC_SIGNATURE_LABEL, &unsigned),
                &self.signature,
            )?;
        }
        Ok(state.observe(v2))
    }

    /// Checks fields that do not require cryptography.
    pub fn validate(&self) -> Result<(), IdentityError> {
        match self.version {
            IDENTITY_DOC_VERSION => {
                if self.pq.is_some() {
                    return Err(IdentityError::PqSignatureNotAllowed);
                }
            }
            IDENTITY_DOC_VERSION_V2 => {
                let pq = self.pq.as_ref().ok_or(IdentityError::MissingPqSignature)?;
                if pq.key_id != pq_sig::key_id(&pq.public_key) {
                    return Err(IdentityError::InvalidPqKeyId);
                }
            }
            _ => return Err(IdentityError::UnsupportedVersion),
        }
        if self.device_id != V1_DEVICE_ID {
            return Err(IdentityError::InvalidDeviceId);
        }
        validate_display_name(&self.display_name)?;
        if let Some(avatar) = self.avatar
            && avatar.hash == [0_u8; 32]
        {
            return Err(IdentityError::InvalidAvatar);
        }
        Ok(())
    }
}

/// Validates a display name.
pub fn validate_display_name(name: &str) -> Result<(), IdentityError> {
    let scalar_count = name.chars().count();
    if scalar_count == 0
        || scalar_count > MAX_DISPLAY_NAME_SCALARS
        || name.len() > MAX_DISPLAY_NAME_BYTES
    {
        return Err(IdentityError::InvalidDisplayName);
    }
    for character in name.chars() {
        if character.is_control()
            || matches!(
                character,
                '\u{061c}'
                    | '\u{200e}'
                    | '\u{200f}'
                    | '\u{202a}'..='\u{202e}'
                    | '\u{2066}'..='\u{2069}'
            )
        {
            return Err(IdentityError::InvalidDisplayName);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identity_document_round_trip() {
        let identity = Identity::generate().unwrap();
        let doc = identity
            .document("Mei Chen", None, 0, 1_700_000_000_000)
            .unwrap();
        doc.verify().unwrap();
        assert_eq!(doc.syna_id(), identity.syna_id());
        let bytes = doc.to_bytes().unwrap();
        let decoded = IdentityDoc::from_bytes(&bytes).unwrap();
        assert_eq!(decoded, doc);
        decoded.verify().unwrap();
    }

    #[test]
    fn non_canonical_identity_document_rejected() {
        let identity = Identity::generate().unwrap();
        let doc = identity.document("Mei Chen", None, 0, 1).unwrap();
        let canonical = doc.to_bytes().unwrap();
        let Value::Map(mut entries) = cbor::decode(&canonical).unwrap() else {
            panic!("expected map");
        };
        entries.swap(0, 1);
        let non_canonical = cbor::encode(&Value::Map(entries)).unwrap();
        assert_ne!(canonical, non_canonical);
        assert!(matches!(
            IdentityDoc::from_bytes(&non_canonical),
            Err(IdentityError::Cbor(CborError::NonCanonical))
        ));
    }

    #[test]
    fn tampered_document_fails_signature() {
        let identity = Identity::generate().unwrap();
        let mut doc = identity.document("Mei Chen", None, 0, 1).unwrap();
        doc.display_name = "Mallory".to_owned();
        assert!(doc.verify().is_err());
    }

    #[test]
    fn invalid_names_rejected() {
        assert!(validate_display_name("").is_err());
        assert!(validate_display_name(&"a".repeat(51)).is_err());
        assert!(validate_display_name("bad\nname").is_err());
        assert!(validate_display_name("Mei Chen").is_ok());
    }

    #[test]
    fn avatar_fields_must_be_paired() {
        let identity = Identity::generate().unwrap();
        let avatar = AvatarRef {
            id: [1_u8; 16],
            hash: [2_u8; 32],
        };
        let doc = identity.document("Mei", Some(avatar), 1, 1).unwrap();
        doc.verify().unwrap();
        let mut value = doc.unsigned_value().unwrap();
        if let Value::Map(entries) = &mut value {
            entries.retain(|(key, _)| cbor::integer(key) != Some(7));
        }
        assert!(IdentityDoc::from_value(&value).is_err());
    }

    #[test]
    fn identity_document_rejects_unknown_fields_and_reencodes_exactly() {
        let identity = Identity::generate().unwrap();
        let doc = identity.document("Mei", None, 0, 1).unwrap();
        let bytes = doc.to_bytes().unwrap();
        let decoded = IdentityDoc::from_bytes(&bytes).unwrap();
        assert_eq!(decoded.to_bytes().unwrap(), bytes);

        let mut value = doc.value().unwrap();
        let Value::Map(entries) = &mut value else {
            panic!("expected a CBOR map");
        };
        entries.push((Value::Integer(11.into()), cbor::uint(1)));
        let bytes = cbor::encode(&value).unwrap();
        assert!(matches!(
            IdentityDoc::from_bytes(&bytes),
            Err(IdentityError::Cbor(CborError::UnknownField))
        ));

        let mut value = doc.value().unwrap();
        let Value::Map(entries) = &mut value else {
            panic!("expected a CBOR map");
        };
        *entries
            .iter_mut()
            .find(|(key, _)| cbor::integer(key) == Some(1))
            .expect("version") = (
            Value::Integer(1.into()),
            cbor::uint(IDENTITY_DOC_VERSION + 2),
        );
        entries.push((Value::Integer(11.into()), cbor::uint(1)));
        let bytes = cbor::encode(&value).unwrap();
        assert!(matches!(
            IdentityDoc::from_bytes(&bytes),
            Err(IdentityError::UnsupportedVersion)
        ));
    }

    #[test]
    fn v2_document_keeps_the_syna_id_and_verifies() {
        let identity = Identity::generate().unwrap();
        let v1 = identity.document("Mei", None, 0, 1).unwrap();
        let v2 = identity.document_v2("Mei", None, 0, 1).unwrap();
        assert_eq!(v1.syna_id(), v2.syna_id());
        assert!(v2.is_v2());
        v2.verify().unwrap();
        assert_eq!(
            IdentityDoc::from_bytes(&v2.to_bytes().unwrap()).unwrap(),
            v2
        );
        assert_eq!(v2.pq_public_key(), Some(&identity.pq_signing_public()));
        assert_eq!(
            v2.pq_key_id(),
            Some(&pq_sig::key_id(&identity.pq_signing_public()))
        );
    }

    #[test]
    fn v2_document_rejects_removed_or_swapped_signatures() {
        let identity = Identity::generate().unwrap();
        let doc = identity.document_v2("Mei", None, 0, 1).unwrap();

        let mut stripped = doc.clone();
        stripped.pq = None;
        assert!(matches!(
            stripped.verify(),
            Err(IdentityError::MissingPqSignature)
        ));

        // Removing the Ed25519 signature (zeroing it) must fail.
        let mut no_ed = doc.clone();
        no_ed.signature = [0_u8; ED25519_SIGNATURE_LEN];
        assert!(no_ed.verify().is_err());

        // Removing the ML-DSA signature must fail.
        let mut no_pq = doc;
        no_pq.pq.as_mut().unwrap().signature = [0_u8; MLDSA65_SIGNATURE_LEN];
        assert!(no_pq.verify().is_err());
    }

    #[test]
    fn v2_document_rejects_a_swapped_pq_key_keeping_the_ed25519_signature() {
        let identity = Identity::generate().unwrap();
        let other = Identity::generate().unwrap();
        let doc = identity.document_v2("Mei", None, 0, 1).unwrap();
        let original_ed25519 = doc.signature;

        let mut swapped = doc;
        let pq = swapped.pq.as_mut().unwrap();
        pq.public_key = other.pq_signing_public();
        pq.key_id = pq_sig::key_id(&other.pq_signing_public());
        assert_eq!(
            swapped.signature, original_ed25519,
            "the Ed25519 signature is untouched"
        );
        // Even a matching pq_key_id cannot rescue it: the Ed25519 signature
        // covers the PQ public key.
        assert!(swapped.verify().is_err());
    }

    #[test]
    fn v1_documents_are_only_accepted_in_compatibility_mode() {
        let identity = Identity::generate().unwrap();
        let doc = identity.document("Mei", None, 0, 1).unwrap();
        doc.verify().unwrap();
        doc.verify_with_state(PqSignatureState::compatibility())
            .unwrap();
        assert!(matches!(
            doc.verify_with_state(PqSignatureState::required()),
            Err(IdentityError::Downgrade)
        ));
    }

    #[test]
    fn sticky_state_rejects_v2_to_v1_downgrade() {
        let identity = Identity::generate().unwrap();
        let v1 = identity.document("Mei", None, 0, 1).unwrap();
        let v2 = identity.document_v2("Mei", None, 0, 2).unwrap();

        let state = IdentityDoc::verify_with_state(&v2, PqSignatureState::compatibility()).unwrap();
        assert!(state.is_upgraded());
        assert!(matches!(
            v1.verify_with_state(state),
            Err(IdentityError::Downgrade)
        ));
        // Once promoted, v2 keeps verifying.
        v2.verify_with_state(state).unwrap();
    }

    #[test]
    fn v1_documents_cannot_carry_pq_material() {
        let identity = Identity::generate().unwrap();
        let mut doc = identity.document("Mei", None, 0, 1).unwrap();
        doc.pq = Some(Box::new(PqIdentityMaterial {
            public_key: identity.pq_signing_public(),
            key_id: identity.pq_key_id(),
            signature: [1_u8; MLDSA65_SIGNATURE_LEN],
        }));
        assert!(matches!(
            doc.validate(),
            Err(IdentityError::PqSignatureNotAllowed)
        ));
    }

    #[test]
    fn v2_document_rejects_a_mismatched_pq_key_id() {
        let identity = Identity::generate().unwrap();
        let mut doc = identity.document_v2("Mei", None, 0, 1).unwrap();
        doc.pq.as_mut().unwrap().key_id = [9_u8; PQ_KEY_ID_LEN];
        assert!(matches!(doc.validate(), Err(IdentityError::InvalidPqKeyId)));
    }
}
