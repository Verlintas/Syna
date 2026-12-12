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
use crate::pq_sig::{
    self, MLDSA65_PUBLIC_LEN, MLDSA65_SIGNATURE_LEN, PQ_KEY_ID_LEN, PqSignatureState,
};
use crate::server_identity::{ServerIdentity, server_id_from_public};
use ciborium::value::Value;
use thiserror::Error;

/// Current classic server profile schema version.
pub const SERVER_PROFILE_VERSION: u64 = 1;
/// Composite Ed25519 + ML-DSA-65 server profile version (PQ-04).
pub const SERVER_PROFILE_VERSION_V2: u64 = 2;
/// Domain separator label for classic server profile signatures.
pub const SERVER_PROFILE_SIGNATURE_LABEL: &str = "server-profile";
/// Domain separator label for the v2 Ed25519 server profile signature.
pub const SERVER_PROFILE_V2_SIGNATURE_LABEL: &str = "server-profile-v2";
/// Domain separator label for the v2 ML-DSA-65 server profile signature.
pub const SERVER_PROFILE_V2_PQ_SIGNATURE_LABEL: &str = "server-profile-v2-pq";
/// Maximum server display-name length in Unicode scalar values.
pub const MAX_SERVER_NAME_SCALARS: usize = 10;
/// Maximum server display-name length in UTF-8 bytes.
pub const MAX_SERVER_NAME_BYTES: usize = 40;

const ZERO_HASH: [u8; 32] = [0_u8; 32];
const PROFILE_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8];
// v2 keeps keys 1..8 (8 is still the Ed25519 signature) and appends the
// server Ed25519 key (9), the PQ public key (10), its id (11), and the PQ
// signature (12).
const PROFILE_V2_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12];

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
    /// A v2 profile is missing its ML-DSA-65 material.
    #[error("v2 server profile is missing its ML-DSA-65 signature")]
    MissingPqSignature,
    /// A v1 profile carried ML-DSA-65 material.
    #[error("ML-DSA-65 material is not allowed in a v1 server profile")]
    PqSignatureNotAllowed,
    /// The `pq_key_id` field does not hash the public key it is paired with.
    #[error("pq_key_id does not match the ML-DSA-65 public key")]
    InvalidPqKeyId,
    /// A v1 profile arrived after the peer upgraded to v2.
    #[error("refusing a v1 server profile after the peer upgraded to ML-DSA-65")]
    Downgrade,
}

/// The ML-DSA-65 half of a v2 server profile.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PqProfileMaterial {
    /// Server Ed25519 public key, repeated in the signed payload.
    pub server_public: [u8; ED25519_PUBLIC_LEN],
    /// ML-DSA-65 verifying (public) key.
    pub public_key: [u8; MLDSA65_PUBLIC_LEN],
    /// `SHA-256(public_key)`.
    pub key_id: [u8; PQ_KEY_ID_LEN],
    /// ML-DSA-65 signature over the unsigned v2 profile.
    pub signature: [u8; MLDSA65_SIGNATURE_LEN],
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
    /// ML-DSA-65 material; present exactly in v2 profiles.
    pub pq: Option<Box<PqProfileMaterial>>,
}

impl ServerProfile {
    /// Whether this is a composite v2 profile.
    #[must_use]
    pub const fn is_v2(&self) -> bool {
        self.version == SERVER_PROFILE_VERSION_V2
    }

    /// Builds a validated, unsigned classic (v1) profile.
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
            pq: None,
        };
        profile.validate()?;
        Ok(profile)
    }

    /// Builds and dual-signs a v2 profile for `server` (PQ-04).
    ///
    /// Callers do this only after the `pq-signatures` capability is negotiated;
    /// nothing here changes the default v1 profile.
    pub fn new_v2(
        server: &ServerIdentity,
        name: impl Into<String>,
        avatar: Option<AvatarRef>,
        profile_version: u64,
        updated_at: u64,
    ) -> Result<Self, ServerProfileError> {
        let mut profile = Self {
            version: SERVER_PROFILE_VERSION_V2,
            server_id: server.server_id(),
            name: name.into(),
            avatar,
            profile_version,
            updated_at,
            signature: [0_u8; ED25519_SIGNATURE_LEN],
            pq: Some(Box::new(PqProfileMaterial {
                server_public: server.public_bytes(),
                public_key: server.pq_public_bytes(),
                key_id: server.pq_key_id(),
                signature: [0_u8; MLDSA65_SIGNATURE_LEN],
            })),
        };
        profile.sign_v2(server)?;
        Ok(profile)
    }

    /// Signs this classic (v1) profile with the server identity.
    ///
    /// The identity must belong to the profile's `server_id`.
    pub fn sign(&mut self, identity: &ServerIdentity) -> Result<(), ServerProfileError> {
        if self.version != SERVER_PROFILE_VERSION {
            return Err(ServerProfileError::UnsupportedVersion);
        }
        if identity.server_id() != self.server_id {
            return Err(ServerProfileError::ServerMismatch);
        }
        self.validate()?;
        self.signature = identity.sign(SERVER_PROFILE_SIGNATURE_LABEL, &self.unsigned_bytes()?);
        Ok(())
    }

    /// Signs a v2 profile with both identity keys (PQ-04).
    ///
    /// Both signatures cover the same payload, which names the server Ed25519
    /// key and the PQ key (via `pq_public_key` and `pq_key_id`).
    pub fn sign_v2(&mut self, identity: &ServerIdentity) -> Result<(), ServerProfileError> {
        if self.version != SERVER_PROFILE_VERSION_V2 {
            return Err(ServerProfileError::UnsupportedVersion);
        }
        if identity.server_id() != self.server_id {
            return Err(ServerProfileError::ServerMismatch);
        }
        {
            let pq = self
                .pq
                .as_mut()
                .ok_or(ServerProfileError::MissingPqSignature)?;
            pq.server_public = identity.public_bytes();
            pq.public_key = identity.pq_public_bytes();
            pq.key_id = identity.pq_key_id();
        }
        self.validate()?;
        let unsigned = self.unsigned_bytes()?;
        self.signature = identity.sign(SERVER_PROFILE_V2_SIGNATURE_LABEL, &unsigned);
        let pq_signature = identity.sign_pq(SERVER_PROFILE_V2_PQ_SIGNATURE_LABEL, &unsigned);
        if let Some(pq) = self.pq.as_mut() {
            pq.signature = pq_signature;
        }
        Ok(())
    }

    /// Verifies a profile in compatibility mode.
    ///
    /// Also checks that the key derives the profile's `server_id` so a valid
    /// signature from an unrelated server cannot be replayed. A v2 profile
    /// requires both signatures; a v1 profile keeps the exact previous check.
    pub fn verify(&self, server_pub: &[u8; ED25519_PUBLIC_LEN]) -> Result<(), ServerProfileError> {
        self.verify_with_state(server_pub, PqSignatureState::compatibility())
            .map(|_| ())
    }

    /// Verifies a profile and advances the per-peer sticky state.
    pub fn verify_with_state(
        &self,
        server_pub: &[u8; ED25519_PUBLIC_LEN],
        state: PqSignatureState,
    ) -> Result<PqSignatureState, ServerProfileError> {
        self.validate()?;
        let v2 = self.version == SERVER_PROFILE_VERSION_V2;
        state.check(v2).map_err(|_| ServerProfileError::Downgrade)?;
        if server_id_from_public(server_pub) != self.server_id {
            return Err(ServerProfileError::ServerMismatch);
        }
        if v2 {
            let pq = self
                .pq
                .as_ref()
                .ok_or(ServerProfileError::MissingPqSignature)?;
            if pq.server_public != *server_pub {
                return Err(ServerProfileError::ServerMismatch);
            }
            let unsigned = self.unsigned_bytes()?;
            verify_ed25519(
                server_pub,
                &domain_separator(SERVER_PROFILE_V2_SIGNATURE_LABEL, &unsigned),
                &self.signature,
            )
            .map_err(|_| ServerProfileError::InvalidSignature)?;
            pq_sig::verify(
                &pq.public_key,
                &domain_separator(SERVER_PROFILE_V2_PQ_SIGNATURE_LABEL, &unsigned),
                &pq.signature,
            )
            .map_err(|_| ServerProfileError::InvalidSignature)?;
        } else {
            verify_ed25519(
                server_pub,
                &domain_separator(SERVER_PROFILE_SIGNATURE_LABEL, &self.unsigned_bytes()?),
                &self.signature,
            )
            .map_err(|_| ServerProfileError::InvalidSignature)?;
        }
        Ok(state.observe(v2))
    }

    fn base_entries(&self) -> Result<Vec<(u64, Value)>, ServerProfileError> {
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
        Ok(entries)
    }

    /// Builds the canonical unsigned map covered by both signatures.
    ///
    /// Avatar keys are omitted entirely when no avatar is set. v1 is keys 1..7;
    /// v2 adds the server Ed25519 key (9), the PQ public key (10), and its id
    /// (11).
    pub fn unsigned_value(&self) -> Result<Value, ServerProfileError> {
        let mut entries = self.base_entries()?;
        match self.version {
            SERVER_PROFILE_VERSION => {}
            SERVER_PROFILE_VERSION_V2 => {
                let pq = self
                    .pq
                    .as_ref()
                    .ok_or(ServerProfileError::MissingPqSignature)?;
                entries.push((9, cbor::bytes(&pq.server_public)));
                entries.push((10, cbor::bytes(&pq.public_key)));
                entries.push((11, cbor::bytes(&pq.key_id)));
            }
            _ => return Err(ServerProfileError::UnsupportedVersion),
        }
        Ok(cbor::map(entries)?)
    }

    /// Returns the canonical unsigned bytes covered by the signature.
    pub fn unsigned_bytes(&self) -> Result<Vec<u8>, ServerProfileError> {
        Ok(cbor::encode(&self.unsigned_value()?)?)
    }

    /// Returns the canonical signed map.
    ///
    /// v1 has keys 1..8; v2 keeps the Ed25519 signature at key 8 and adds keys
    /// 9..12.
    pub fn to_value(&self) -> Result<Value, ServerProfileError> {
        let mut entries = self.base_entries()?;
        entries.push((8, cbor::bytes(&self.signature)));
        match self.version {
            SERVER_PROFILE_VERSION => {}
            SERVER_PROFILE_VERSION_V2 => {
                let pq = self
                    .pq
                    .as_ref()
                    .ok_or(ServerProfileError::MissingPqSignature)?;
                entries.push((9, cbor::bytes(&pq.server_public)));
                entries.push((10, cbor::bytes(&pq.public_key)));
                entries.push((11, cbor::bytes(&pq.key_id)));
                entries.push((12, cbor::bytes(&pq.signature)));
            }
            _ => return Err(ServerProfileError::UnsupportedVersion),
        }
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
        let pq = match version {
            SERVER_PROFILE_VERSION => {
                cbor::require_allowed_keys(value, PROFILE_KEYS)?;
                None
            }
            SERVER_PROFILE_VERSION_V2 => {
                cbor::require_allowed_keys(value, PROFILE_V2_KEYS)?;
                let server_public: [u8; ED25519_PUBLIC_LEN] = cbor::require_bytes(value, 9)
                    .map_err(|_| ServerProfileError::Cbor(CborError::WrongType))?
                    .try_into()
                    .map_err(|_| ServerProfileError::ServerMismatch)?;
                let public_key: [u8; MLDSA65_PUBLIC_LEN] = cbor::require_bytes(value, 10)
                    .map_err(|_| ServerProfileError::InvalidPqKeyId)?
                    .try_into()
                    .map_err(|_| ServerProfileError::InvalidPqKeyId)?;
                let key_id: [u8; PQ_KEY_ID_LEN] = cbor::require_bytes(value, 11)
                    .map_err(|_| ServerProfileError::InvalidPqKeyId)?
                    .try_into()
                    .map_err(|_| ServerProfileError::InvalidPqKeyId)?;
                let signature: [u8; MLDSA65_SIGNATURE_LEN] = cbor::require_bytes(value, 12)
                    .map_err(|_| ServerProfileError::InvalidSignature)?
                    .try_into()
                    .map_err(|_| ServerProfileError::InvalidSignature)?;
                Some(Box::new(PqProfileMaterial {
                    server_public,
                    public_key,
                    key_id,
                    signature,
                }))
            }
            _ => return Err(ServerProfileError::UnsupportedVersion),
        };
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
            pq,
        };
        profile.validate()?;
        Ok(profile)
    }

    /// Checks structure without verifying the signature.
    pub fn validate(&self) -> Result<(), ServerProfileError> {
        match self.version {
            SERVER_PROFILE_VERSION => {
                if self.pq.is_some() {
                    return Err(ServerProfileError::PqSignatureNotAllowed);
                }
            }
            SERVER_PROFILE_VERSION_V2 => {
                let pq = self
                    .pq
                    .as_ref()
                    .ok_or(ServerProfileError::MissingPqSignature)?;
                if pq.key_id != pq_sig::key_id(&pq.public_key) {
                    return Err(ServerProfileError::InvalidPqKeyId);
                }
                if server_id_from_public(&pq.server_public) != self.server_id {
                    return Err(ServerProfileError::ServerMismatch);
                }
            }
            _ => return Err(ServerProfileError::UnsupportedVersion),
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
        profile.version = SERVER_PROFILE_VERSION_V2;
        assert!(matches!(
            profile.validate(),
            Err(ServerProfileError::MissingPqSignature)
        ));

        let mut profile = ServerProfile::new(server_id, "Syna", None, 1, 1).unwrap();
        profile.version = SERVER_PROFILE_VERSION_V2 + 1;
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
