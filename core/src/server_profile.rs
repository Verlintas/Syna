//! Signed server profile metadata.
//!
//! A server publishes a small, server-visible profile consisting of a display
//! name and an optional avatar reference. The profile is canonical CBOR and is
//! signed by the server's persistent Ed25519 identity key. Clients verify the
//! signature with the pinned server public key before trusting the name or
//! avatar.
//!
//! Wire layout (version 1):
//!
//! ```text
//! {
//!   1: version: u64,
//!   2: server_id: bstr16,
//!   3: name: tstr,
//!   4: avatar_id: bstr16 / absent,
//!   5: avatar_hash: bstr32 / absent,
//!   6: profile_version: u64,
//!   7: updated_at: u64,
//!   8: signature: bstr64
//! }
//! ```
//!
//! The signature covers the canonical CBOR map containing keys 1..7 and is
//! domain-separated with `Syna/v0.1/server-profile`.

use crate::cbor::{self, CborError};
use crate::crypto::{ED25519_PUBLIC_LEN, ED25519_SIGNATURE_LEN, domain_separator, verify_ed25519};
use crate::identity::AvatarRef;
use crate::server_identity::{ServerIdentity, server_id_from_public};
use ciborium::value::Value;
use thiserror::Error;

/// Current server profile schema version.
pub const SERVER_PROFILE_VERSION: u64 = 1;
/// Domain separator label for server profile signatures.
pub const SERVER_PROFILE_SIGNATURE_LABEL: &str = "server-profile";
/// Maximum server display-name length in Unicode scalar values.
pub const MAX_SERVER_NAME_SCALARS: usize = 10;
/// Maximum server display-name length in UTF-8 bytes.
pub const MAX_SERVER_NAME_BYTES: usize = 40;

const ZERO_HASH: [u8; 32] = [0_u8; 32];

/// Errors returned while encoding, decoding, signing, or verifying a server
/// profile.
#[derive(Debug, Error)]
pub enum ServerProfileError {
    /// CBOR encoding or decoding failed.
    #[error("server profile CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// The schema version is unsupported.
    #[error("unsupported server profile version")]
    UnsupportedVersion,
    /// The display name is empty, too long, or contains forbidden characters.
    #[error("invalid server profile name")]
    InvalidName,
    /// Avatar ID and hash were not both present or both absent, or the hash was
    /// all zeroes.
    #[error("invalid server profile avatar")]
    InvalidAvatar,
    /// The profile version must start at 1.
    #[error("invalid server profile version")]
    InvalidProfileVersion,
    /// The profile belongs to a different server identity.
    #[error("server profile identity mismatch")]
    ServerMismatch,
    /// The profile signature did not verify.
    #[error("server profile signature verification failed")]
    InvalidSignature,
}

/// A signed server profile.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ServerProfile {
    /// Schema version; 1 in this revision.
    pub version: u64,
    /// 16-byte server identifier derived from the server public key.
    pub server_id: [u8; 16],
    /// Server display name (server-visible metadata).
    pub name: String,
    /// Optional server-issued avatar reference.
    pub avatar: Option<AvatarRef>,
    /// Monotonic profile version; starts at 1 and advances by one per change.
    pub profile_version: u64,
    /// Last update time in Unix milliseconds.
    pub updated_at: u64,
    /// Ed25519 signature over the canonical unsigned profile.
    pub signature: [u8; ED25519_SIGNATURE_LEN],
}

impl ServerProfile {
    /// Builds a validated, unsigned profile.
    ///
    /// The signature is all zeroes until [`ServerProfile::sign`] is called.
    pub fn new(
        server_id: [u8; 16],
        name: impl Into<String>,
        avatar: Option<AvatarRef>,
        profile_version: u64,
        updated_at: u64,
    ) -> Result<Self, ServerProfileError> {
        let profile = Self {
            version: SERVER_PROFILE_VERSION,
            server_id,
            name: name.into(),
            avatar,
            profile_version,
            updated_at,
            signature: [0_u8; ED25519_SIGNATURE_LEN],
        };
        profile.validate()?;
        Ok(profile)
    }

    /// Signs this profile with the server identity.
    ///
    /// The identity must belong to the profile's `server_id`.
    pub fn sign(&mut self, identity: &ServerIdentity) -> Result<(), ServerProfileError> {
        if identity.server_id() != self.server_id {
            return Err(ServerProfileError::ServerMismatch);
        }
        self.validate()?;
        self.signature = identity.sign(SERVER_PROFILE_SIGNATURE_LABEL, &self.unsigned_bytes()?);
        Ok(())
    }

    /// Verifies the signature with a 32-byte server Ed25519 public key.
    ///
    /// Also checks that the key derives the profile's `server_id` so a valid
    /// signature from an unrelated server cannot be replayed.
    pub fn verify(&self, server_pub: &[u8; ED25519_PUBLIC_LEN]) -> Result<(), ServerProfileError> {
        self.validate()?;
        if server_id_from_public(server_pub) != self.server_id {
            return Err(ServerProfileError::ServerMismatch);
        }
        verify_ed25519(
            server_pub,
            &domain_separator(SERVER_PROFILE_SIGNATURE_LABEL, &self.unsigned_bytes()?),
            &self.signature,
        )
        .map_err(|_| ServerProfileError::InvalidSignature)
    }

    /// Builds the canonical unsigned map (keys 1..7).
    ///
    /// Avatar keys are omitted entirely when no avatar is set.
    pub fn unsigned_value(&self) -> Result<Value, ServerProfileError> {
        let mut entries = vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(&self.server_id)),
            (3, cbor::text(&self.name)),
        ];
        if let Some(avatar) = self.avatar {
            entries.push((4, cbor::bytes(&avatar.id)));
            entries.push((5, cbor::bytes(&avatar.hash)));
        }
        entries.push((6, cbor::uint(self.profile_version)));
        entries.push((7, cbor::uint(self.updated_at)));
        Ok(cbor::map(entries)?)
    }

    /// Returns the canonical unsigned bytes covered by the signature.
    pub fn unsigned_bytes(&self) -> Result<Vec<u8>, ServerProfileError> {
        Ok(cbor::encode(&self.unsigned_value()?)?)
    }

    /// Returns the canonical signed map (keys 1..8).
    pub fn to_value(&self) -> Result<Value, ServerProfileError> {
        let mut entries = vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(&self.server_id)),
            (3, cbor::text(&self.name)),
        ];
        if let Some(avatar) = self.avatar {
            entries.push((4, cbor::bytes(&avatar.id)));
            entries.push((5, cbor::bytes(&avatar.hash)));
        }
        entries.push((6, cbor::uint(self.profile_version)));
        entries.push((7, cbor::uint(self.updated_at)));
        entries.push((8, cbor::bytes(&self.signature)));
        Ok(cbor::map(entries)?)
    }

    /// Encodes the canonical signed profile.
    pub fn to_bytes(&self) -> Result<Vec<u8>, ServerProfileError> {
        self.validate()?;
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Decodes a signed profile without verifying its signature.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, ServerProfileError> {
        Self::from_value(&cbor::decode(bytes)?)
    }

    /// Decodes a signed profile from a CBOR value without verifying its
    /// signature.
    pub fn from_value(value: &Value) -> Result<Self, ServerProfileError> {
        let version = cbor::require_uint(value, 1)
            .map_err(|_| ServerProfileError::Cbor(CborError::MissingField))?;
        let server_id: [u8; 16] = cbor::require_bytes(value, 2)
            .map_err(|_| ServerProfileError::Cbor(CborError::WrongType))?
            .try_into()
            .map_err(|_| ServerProfileError::ServerMismatch)?;
        let name = cbor::require_text(value, 3)
            .map_err(|_| ServerProfileError::Cbor(CborError::WrongType))?
            .to_owned();
        let avatar_id = cbor::optional_bytes(value, 4)?;
        let avatar_hash = cbor::optional_bytes(value, 5)?;
        let avatar = match (avatar_id, avatar_hash) {
            (None, None) => None,
            (Some(id), Some(hash)) => Some(AvatarRef {
                id: id
                    .try_into()
                    .map_err(|_| ServerProfileError::InvalidAvatar)?,
                hash: hash
                    .try_into()
                    .map_err(|_| ServerProfileError::InvalidAvatar)?,
            }),
            _ => return Err(ServerProfileError::InvalidAvatar),
        };
        let profile_version = cbor::require_uint(value, 6)
            .map_err(|_| ServerProfileError::Cbor(CborError::MissingField))?;
        let updated_at = cbor::require_uint(value, 7)
            .map_err(|_| ServerProfileError::Cbor(CborError::MissingField))?;
        let signature: [u8; ED25519_SIGNATURE_LEN] = cbor::require_bytes(value, 8)
            .map_err(|_| ServerProfileError::InvalidSignature)?
            .try_into()
            .map_err(|_| ServerProfileError::InvalidSignature)?;
        let profile = Self {
            version,
            server_id,
            name,
            avatar,
            profile_version,
            updated_at,
            signature,
        };
        profile.validate()?;
        Ok(profile)
    }

    /// Checks structure without verifying the signature.
    pub fn validate(&self) -> Result<(), ServerProfileError> {
        if self.version != SERVER_PROFILE_VERSION {
            return Err(ServerProfileError::UnsupportedVersion);
        }
        validate_server_name(&self.name)?;
        if self.profile_version == 0 {
            return Err(ServerProfileError::InvalidProfileVersion);
        }
        if self.avatar.is_some_and(|avatar| avatar.hash == ZERO_HASH) {
            return Err(ServerProfileError::InvalidAvatar);
        }
        Ok(())
    }
}

/// Validates a server display name.
///
/// Names contain 1..10 Unicode scalar values (at most 40 UTF-8 bytes) and may
/// not contain control characters or bidirectional formatting overrides.
pub fn validate_server_name(name: &str) -> Result<(), ServerProfileError> {
    let scalar_count = name.chars().count();
    if scalar_count == 0
        || scalar_count > MAX_SERVER_NAME_SCALARS
        || name.len() > MAX_SERVER_NAME_BYTES
    {
        return Err(ServerProfileError::InvalidName);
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
            return Err(ServerProfileError::InvalidName);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn identity() -> ServerIdentity {
        ServerIdentity::from_seed(&[7_u8; 32])
    }

    fn avatar() -> AvatarRef {
        AvatarRef {
            id: [3_u8; 16],
            hash: [4_u8; 32],
        }
    }

    #[test]
    fn profile_round_trip_and_signature_verify() {
        let identity = identity();
        let mut profile =
            ServerProfile::new(identity.server_id(), "Syna", None, 1, 1_700_000_000_000).unwrap();
        assert!(profile.signature.iter().all(|byte| *byte == 0));
        profile.sign(&identity).unwrap();
        let bytes = profile.to_bytes().unwrap();
        let decoded = ServerProfile::from_bytes(&bytes).unwrap();
        assert_eq!(decoded, profile);
        decoded.verify(&identity.public_bytes()).unwrap();
    }

    #[test]
    fn avatar_keys_are_absent_when_cleared() {
        let identity = identity();
        let mut profile =
            ServerProfile::new(identity.server_id(), "Syna", Some(avatar()), 1, 1).unwrap();
        profile.sign(&identity).unwrap();
        let value = profile.unsigned_value().unwrap();
        assert!(cbor::get(&value, 4).is_some());
        assert!(cbor::get(&value, 5).is_some());
        profile.avatar = None;
        profile.sign(&identity).unwrap();
        let value = profile.unsigned_value().unwrap();
        assert!(cbor::get(&value, 4).is_none());
        assert!(cbor::get(&value, 5).is_none());
        profile.verify(&identity.public_bytes()).unwrap();
    }

    #[test]
    fn tampering_with_fields_or_signature_fails_verification() {
        let identity = identity();
        let mut profile = ServerProfile::new(identity.server_id(), "Syna", None, 1, 1).unwrap();
        profile.sign(&identity).unwrap();
        let mut tampered = profile.clone();
        tampered.name = "Other".to_owned();
        assert!(matches!(
            tampered.verify(&identity.public_bytes()),
            Err(ServerProfileError::InvalidSignature)
        ));

        let mut tampered_signature = profile;
        tampered_signature.signature[0] ^= 1;
        assert!(matches!(
            tampered_signature.verify(&identity.public_bytes()),
            Err(ServerProfileError::InvalidSignature)
        ));

        let other = ServerIdentity::from_seed(&[8_u8; 32]);
        assert!(matches!(
            tampered_signature.verify(&other.public_bytes()),
            Err(ServerProfileError::ServerMismatch)
        ));
    }

    #[test]
    fn validation_rejects_bad_versions_names_and_avatars() {
        let server_id = identity().server_id();

        let mut profile = ServerProfile::new(server_id, "Syna", None, 1, 1).unwrap();
        profile.version = 2;
        assert!(matches!(
            profile.validate(),
            Err(ServerProfileError::UnsupportedVersion)
        ));

        let mut profile = ServerProfile::new(server_id, "Syna", None, 1, 1).unwrap();
        profile.profile_version = 0;
        assert!(matches!(
            profile.validate(),
            Err(ServerProfileError::InvalidProfileVersion)
        ));

        let mut profile = ServerProfile::new(server_id, "Syna", None, 1, 1).unwrap();
        profile.avatar = Some(AvatarRef {
            id: [1_u8; 16],
            hash: [0_u8; 32],
        });
        assert!(matches!(
            profile.validate(),
            Err(ServerProfileError::InvalidAvatar)
        ));

        for name in ["", "abcdefghijk", "bad\nname", "bad\u{202e}name"] {
            assert!(
                ServerProfile::new(server_id, name, None, 1, 1).is_err(),
                "expected `{name}` to be rejected"
            );
        }
        assert!(ServerProfile::new(server_id, "Syna", None, 1, 1).is_ok());
    }

    #[test]
    fn decoding_rejects_half_avatar_references_and_bad_signature_lengths() {
        let identity = identity();
        let mut profile =
            ServerProfile::new(identity.server_id(), "Syna", Some(avatar()), 1, 1).unwrap();
        profile.sign(&identity).unwrap();

        let value = cbor::map(vec![
            (1, cbor::uint(SERVER_PROFILE_VERSION)),
            (2, cbor::bytes(&profile.server_id)),
            (3, cbor::text(&profile.name)),
            (4, cbor::bytes(&[1_u8; 16])),
            (6, cbor::uint(1)),
            (7, cbor::uint(1)),
            (8, cbor::bytes(&[0_u8; 64])),
        ])
        .unwrap();
        let bytes = cbor::encode(&value).unwrap();
        assert!(matches!(
            ServerProfile::from_bytes(&bytes),
            Err(ServerProfileError::InvalidAvatar)
        ));

        let value = cbor::map(vec![
            (1, cbor::uint(SERVER_PROFILE_VERSION)),
            (2, cbor::bytes(&profile.server_id)),
            (3, cbor::text(&profile.name)),
            (6, cbor::uint(1)),
            (7, cbor::uint(1)),
            (8, cbor::bytes(&[0_u8; 63])),
        ])
        .unwrap();
        let bytes = cbor::encode(&value).unwrap();
        assert!(matches!(
            ServerProfile::from_bytes(&bytes),
            Err(ServerProfileError::InvalidSignature)
        ));
    }
}
