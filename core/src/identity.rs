//! Long-term identity documents and self-certifying Syna IDs.
//!
//! An identity is an Ed25519 signing key plus a signed X25519 DH key. The
//! identity document is canonical CBOR and is signed by the Ed25519 key. Names
//! and avatar references are server-visible metadata in v1.

use crate::SynaId;
use crate::cbor::{self, CborError};
use crate::crypto::{
    self, CryptoError, ED25519_PUBLIC_LEN, ED25519_SIGNATURE_LEN, Ed25519KeyPair, KEY_LEN,
    X25519KeyPair, domain_separator,
};
use crate::encoding::EncodingError;
use ciborium::value::Value;
use thiserror::Error;

/// Maximum display-name length in Unicode scalar values.
pub const MAX_DISPLAY_NAME_SCALARS: usize = 50;
/// Maximum display-name length in UTF-8 bytes.
pub const MAX_DISPLAY_NAME_BYTES: usize = 200;
/// v1 device identifier.
pub const V1_DEVICE_ID: u16 = 0;
/// Current identity-document version.
pub const IDENTITY_DOC_VERSION: u64 = 1;

// Exact v0.1 signed identity-document key set.
const IDENTITY_DOC_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9, 10];

/// A server-issued avatar reference and its image hash.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct AvatarRef {
    /// Server-issued 16-byte avatar identifier.
    pub id: [u8; 16],
    /// SHA-256 of the exact image bytes.
    pub hash: [u8; 32],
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
}

/// A long-term Syna identity.
pub struct Identity {
    signing: Ed25519KeyPair,
    dh: X25519KeyPair,
}

impl Identity {
    /// Generates a fresh identity.
    pub fn generate() -> Result<Self, IdentityError> {
        Ok(Self {
            signing: Ed25519KeyPair::generate()?,
            dh: X25519KeyPair::generate()?,
        })
    }

    /// Reconstructs an identity from a signing seed and an X25519 secret.
    #[must_use]
    pub fn from_secrets(signing_seed: [u8; KEY_LEN], dh_secret: [u8; KEY_LEN]) -> Self {
        Self {
            signing: Ed25519KeyPair::from_seed(&signing_seed),
            dh: X25519KeyPair::from_secret_bytes(&dh_secret),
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

    /// Signs domain-separated data with the identity key.
    #[must_use]
    pub fn sign_domain(&self, label: &str, data: &[u8]) -> [u8; ED25519_SIGNATURE_LEN] {
        self.signing.sign(&domain_separator(label, data))
    }

    /// Creates and signs an identity document.
    pub fn document(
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
        let mut document = IdentityDoc {
            version: IDENTITY_DOC_VERSION,
            signing_public: self.signing_public(),
            dh_public: self.dh_public(),
            device_id: V1_DEVICE_ID,
            display_name: display_name.to_owned(),
            avatar,
            profile_version,
            created_at,
            signature: [0_u8; ED25519_SIGNATURE_LEN],
        };
        let unsigned = document.unsigned_bytes()?;
        document.signature = self
            .signing
            .sign(&domain_separator("identity-doc", &unsigned));
        Ok(document)
    }

    /// Performs X25519 using the identity DH key.
    pub fn identity_dh(&self, peer: &[u8; KEY_LEN]) -> Result<[u8; KEY_LEN], CryptoError> {
        self.dh.diffie_hellman(peer)
    }
}

/// A signed identity document.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct IdentityDoc {
    /// Document version; 1 in v0.1.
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
    /// Ed25519 signature over keys 1..9.
    pub signature: [u8; ED25519_SIGNATURE_LEN],
}

impl IdentityDoc {
    /// Returns the self-certifying Syna ID derived from the signing key.
    #[must_use]
    pub fn syna_id(&self) -> SynaId {
        SynaId::from_public_key(&self.signing_public)
    }

    /// Builds the canonical unsigned map (keys 1..9).
    pub fn unsigned_value(&self) -> Result<Value, IdentityError> {
        let avatar_id = self
            .avatar
            .map_or(Value::Null, |avatar| cbor::bytes(&avatar.id));
        let avatar_hash = self
            .avatar
            .map_or(Value::Null, |avatar| cbor::bytes(&avatar.hash));
        Ok(cbor::map(vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(&self.signing_public)),
            (3, cbor::bytes(&self.dh_public)),
            (4, cbor::uint(u64::from(self.device_id))),
            (5, cbor::text(&self.display_name)),
            (6, avatar_id),
            (7, avatar_hash),
            (8, cbor::uint(self.profile_version)),
            (9, cbor::uint(self.created_at)),
        ])?)
    }

    /// Builds the canonical signed map (keys 1..10).
    pub fn value(&self) -> Result<Value, IdentityError> {
        Ok(cbor::map(vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(&self.signing_public)),
            (3, cbor::bytes(&self.dh_public)),
            (4, cbor::uint(u64::from(self.device_id))),
            (5, cbor::text(&self.display_name)),
            (
                6,
                self.avatar
                    .map_or(Value::Null, |avatar| cbor::bytes(&avatar.id)),
            ),
            (
                7,
                self.avatar
                    .map_or(Value::Null, |avatar| cbor::bytes(&avatar.hash)),
            ),
            (8, cbor::uint(self.profile_version)),
            (9, cbor::uint(self.created_at)),
            (10, cbor::bytes(&self.signature)),
        ])?)
    }

    /// Returns the canonical unsigned bytes covered by the signature.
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
        if version != IDENTITY_DOC_VERSION {
            return Err(IdentityError::UnsupportedVersion);
        }
        cbor::require_allowed_keys(value, IDENTITY_DOC_KEYS)?;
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
        let signature: [u8; ED25519_SIGNATURE_LEN] = cbor::require_bytes(value, 10)?
            .try_into()
            .map_err(|_| IdentityError::InvalidSignature)?;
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
        };
        document.validate()?;
        Ok(document)
    }

    /// Verifies the signature and structural invariants.
    pub fn verify(&self) -> Result<(), IdentityError> {
        self.validate()?;
        let unsigned = self.unsigned_bytes()?;
        crypto::verify_ed25519(
            &self.signing_public,
            &domain_separator("identity-doc", &unsigned),
            &self.signature,
        )?;
        Ok(())
    }

    /// Checks fields that do not require cryptography.
    pub fn validate(&self) -> Result<(), IdentityError> {
        if self.version != IDENTITY_DOC_VERSION {
            return Err(IdentityError::UnsupportedVersion);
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
            cbor::uint(IDENTITY_DOC_VERSION + 1),
        );
        entries.push((Value::Integer(11.into()), cbor::uint(1)));
        let bytes = cbor::encode(&value).unwrap();
        assert!(matches!(
            IdentityDoc::from_bytes(&bytes),
            Err(IdentityError::UnsupportedVersion)
        ));
    }
}
