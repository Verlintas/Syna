//! Signed prekeys, one-time prekeys, and prekey bundles.
//!
//! The server stores public prekeys; private keys remain on the device. All
//! prekeys are signed by the identity signing key with a domain-separated
//! transcript that binds the Syna ID and device ID.

use crate::SynaId;
use crate::cbor::{self, CborError};
use crate::crypto::{
    self, CryptoError, ED25519_SIGNATURE_LEN, KEY_LEN, X25519KeyPair, domain_separator,
};
use crate::encoding::EncodingError;
use crate::identity::{Identity, IdentityDoc, IdentityError};
use crate::pq::{self, MLKEM768_EK_LEN, MLKEM768_SEED_LEN, PqKemKeyPair};
use ciborium::value::Value;
use ed25519_dalek::{Signature, VerifyingKey};
use thiserror::Error;
use zeroize::Zeroizing;

/// Current classic prekey-bundle version.
pub const PREKEY_BUNDLE_VERSION: u64 = 1;
/// PQXDH prekey-bundle version: v1 fields plus signed ML-KEM-768 prekeys.
pub const PREKEY_BUNDLE_VERSION_V2: u64 = 2;
/// v1 device identifier.
pub const V1_DEVICE_ID: u16 = 0;

/// Marks an ML-KEM prekey identifier as one-time rather than signed.
///
/// PQXDH has one `pq_prekey_id` in the handshake header. To keep that field
/// unambiguous, signed PQ prekey ids MUST have this bit clear and one-time PQ
/// prekey ids MUST have it set. The two id spaces are therefore disjoint.
pub const PQ_ONE_TIME_PREKEY_ID_FLAG: u32 = 1 << 31;

/// Maximum unused one-time PQ prekeys the relay may store per device.
///
/// This is a protocol bound mirroring [`OPK_MAX_STORED`]; server enforcement is
/// part of PQ-03 and is not implemented in this spike.
pub const PQ_OPK_MAX_STORED: usize = OPK_MAX_STORED;

/// Signed-prekey rotation interval (7 days).
///
/// The client is expected to publish a fresh signed prekey at least this often.
/// The relay reports `spk_rotation_due` once the current key reaches this age so
/// a lagging client can be told to rotate without breaking older clients.
pub const SPK_ROTATION_INTERVAL_MS: u64 = 7 * 24 * 60 * 60 * 1_000;

/// Tolerated clock skew when checking signed-prekey validity (5 minutes).
///
/// An SPK is accepted up to this long after its `expires_at`, matching the
/// documented "5-minute skew" from `docs/protocol.md`, so a verifier whose
/// clock runs slightly ahead does not reject a still-valid key.
pub const SPK_MAX_CLOCK_SKEW_MS: u64 = 5 * 60 * 1_000;

/// Maximum lifetime a signed prekey may claim when uploaded.
///
/// The protocol rotates the SPK every 7 days and the relay keeps only the
/// current one, but a client may publish a longer-lived key (the 0.1.7 client
/// uses 90 days and the fixed test vector uses a multi-year key). Anything
/// beyond this bound is rejected so a mis-signed "valid forever" key cannot
/// become an unbounded retention path. The bound is deliberately far above a
/// real key's lifetime so it only catches pathological input.
pub const SPK_MAX_VALIDITY_MS: u64 = 200 * 365 * 24 * 60 * 60 * 1_000;

/// Maximum unused one-time prekeys the relay stores per device.
pub const OPK_MAX_STORED: usize = 200;

/// Lifetime of an unused, server-stored one-time prekey (90 days).
///
/// One-time prekeys carry no signed timestamp, so the relay stamps the row at
/// upload and expires it here. A device that stops replenishing loses old OPKs.
pub const OPK_TTL_MS: u64 = 90 * 24 * 60 * 60 * 1_000;

/// Remaining-OPK count below which a client should top up its pool.
pub const OPK_REPLENISH_THRESHOLD: u64 = 20;

/// Domain label for signed prekey/profile bundle updates.
///
/// The full separator is `Syna/v0.1/prekey-update`.
pub const PREKEY_UPDATE_DOMAIN: &str = "prekey-update";

/// Reason a signed prekey bundle is being uploaded.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PrekeyUpdateKind {
    /// A replenished signed prekey and/or one-time prekey.
    Prekey,
    /// A re-upload of the same keys with a newer identity profile.
    Profile,
}

impl PrekeyUpdateKind {
    /// Returns the wire string included in the signed transcript.
    #[must_use]
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Prekey => "prekey",
            Self::Profile => "profile",
        }
    }

    /// Parses the wire string, rejecting unknown update kinds.
    pub fn parse(value: &str) -> Result<Self, PrekeyUpdateError> {
        match value {
            "prekey" => Ok(Self::Prekey),
            "profile" => Ok(Self::Profile),
            _ => Err(PrekeyUpdateError::InvalidUpdateKind),
        }
    }
}

/// Canonical transcript signed for a prekey or profile bundle update.
///
/// The server requires this signature in addition to the bearer token so a
/// stolen token cannot replay, strip, or roll back prekey/profile material.
/// Keys are: 1 server_id, 2 syna_id, 3 device_id, 4 nonce,
/// 5 update_kind, 6 bundle SHA-256, 7 clear-one-time-prekey flag.
#[derive(Clone, Copy, Debug)]
pub struct PrekeyUpdateTranscript<'a> {
    /// Pinned server identifier.
    pub server_id: &'a [u8; 16],
    /// Identity uploading the bundle.
    pub syna_id: &'a SynaId,
    /// Device ID; 0 in v1.
    pub device_id: u16,
    /// Single-use server nonce from `GET /v1/server`.
    pub nonce: &'a [u8; 32],
    /// Whether this is a prekey replenishment or a profile re-upload.
    pub update_kind: PrekeyUpdateKind,
    /// SHA-256 of the exact canonical bundle bytes sent to the server.
    pub bundle_sha256: &'a [u8; 32],
    /// Explicitly authorizes `Some(OPK) -> None` during a prekey update.
    pub clear_one_time_prekey: bool,
}

// Exact v0.1 prekey key sets.
const BUNDLE_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7];
// v2 adds the PQ signed prekey (8) and the optional PQ one-time prekey (9).
const BUNDLE_V2_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9];
const SIGNED_PREKEY_KEYS: &[u64] = &[1, 2, 3, 4, 5];
const ONE_TIME_PREKEY_KEYS: &[u64] = &[1, 2, 3];
const PQ_SIGNED_PREKEY_KEYS: &[u64] = &[1, 2, 3, 4, 5];
const PQ_ONE_TIME_PREKEY_KEYS: &[u64] = &[1, 2, 3];

/// A signed X25519 prekey.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SignedPreKey {
    /// Monotonic prekey identifier.
    pub id: u32,
    /// X25519 public key.
    pub public: [u8; KEY_LEN],
    /// Creation time in Unix milliseconds.
    pub created_at: u64,
    /// Expiry time in Unix milliseconds.
    pub expires_at: u64,
    /// Ed25519 signature over the signed transcript.
    pub signature: [u8; crypto::ED25519_SIGNATURE_LEN],
}

/// A one-time X25519 prekey.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OneTimePreKey {
    /// Monotonic prekey identifier.
    pub id: u32,
    /// X25519 public key.
    pub public: [u8; KEY_LEN],
    /// Ed25519 signature over the signed transcript.
    pub signature: [u8; crypto::ED25519_SIGNATURE_LEN],
}

/// A signed ML-KEM-768 prekey (PQSPK, last resort).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PqSignedPreKey {
    /// Monotonic prekey identifier; [`PQ_ONE_TIME_PREKEY_ID_FLAG`] MUST be clear.
    pub id: u32,
    /// ML-KEM-768 encapsulation (public) key.
    pub public: [u8; MLKEM768_EK_LEN],
    /// Creation time in Unix milliseconds.
    pub created_at: u64,
    /// Expiry time in Unix milliseconds.
    pub expires_at: u64,
    /// Ed25519 signature over the PQ signed-prekey transcript.
    pub signature: [u8; crypto::ED25519_SIGNATURE_LEN],
}

/// A one-time ML-KEM-768 prekey (PQ-OPK).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PqOneTimePreKey {
    /// Identifier; [`PQ_ONE_TIME_PREKEY_ID_FLAG`] MUST be set.
    pub id: u32,
    /// ML-KEM-768 encapsulation (public) key.
    pub public: [u8; MLKEM768_EK_LEN],
    /// Ed25519 signature over the PQ one-time-prekey transcript.
    pub signature: [u8; crypto::ED25519_SIGNATURE_LEN],
}

/// A public prekey bundle returned by the server.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PreKeyBundle {
    /// Bundle version: 1 (classic) or 2 (PQXDH).
    pub version: u64,
    /// Self-certifying Syna ID.
    pub syna_id: SynaId,
    /// Device identifier; 0 in v1.
    pub device_id: u16,
    /// Canonical signed identity document.
    pub identity_doc: Vec<u8>,
    /// Signed prekey.
    pub signed_prekey: SignedPreKey,
    /// Optional one-time prekey.
    pub one_time_prekey: Option<OneTimePreKey>,
    /// Server identifier.
    pub server_id: [u8; 16],
    /// Signed ML-KEM prekey; required in v2, absent in v1.
    pub pq_signed_prekey: Option<PqSignedPreKey>,
    /// Optional one-time ML-KEM prekey; v2 only.
    pub pq_one_time_prekey: Option<PqOneTimePreKey>,
}

/// A signed prekey plus its private X25519 key.
pub struct SignedPreKeyRecord {
    /// Public signed prekey.
    pub public: SignedPreKey,
    keypair: X25519KeyPair,
}

/// A one-time prekey plus its private X25519 key.
pub struct OneTimePreKeyRecord {
    /// Public one-time prekey.
    pub public: OneTimePreKey,
    keypair: X25519KeyPair,
}

/// A signed PQ prekey plus its private ML-KEM decapsulation key.
///
/// This type deliberately has no `Debug`: it holds secret key material.
pub struct PqSignedPreKeyRecord {
    /// Public signed PQ prekey.
    pub public: PqSignedPreKey,
    keypair: PqKemKeyPair,
}

/// A one-time PQ prekey plus its private ML-KEM decapsulation key.
///
/// This type deliberately has no `Debug`: it holds secret key material.
pub struct PqOneTimePreKeyRecord {
    /// Public one-time PQ prekey.
    pub public: PqOneTimePreKey,
    keypair: PqKemKeyPair,
}

/// Errors returned by prekey operations.
#[derive(Debug, Error)]
pub enum PreKeyError {
    /// CBOR failed.
    #[error("prekey CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// Cryptography failed.
    #[error("prekey crypto error: {0}")]
    Crypto(#[from] CryptoError),
    /// Identity parsing failed.
    #[error("prekey identity error: {0}")]
    Identity(#[from] IdentityError),
    /// Identifier encoding failed.
    #[error("prekey encoding error: {0}")]
    Encoding(#[from] EncodingError),
    /// Signature verification failed.
    #[error("prekey signature verification failed")]
    InvalidSignature,
    /// The signed prekey has expired.
    #[error("signed prekey has expired")]
    Expired,
    /// The bundle has an unsupported version.
    #[error("unsupported prekey bundle version")]
    UnsupportedVersion,
    /// The identity document does not match the bundle.
    #[error("prekey bundle identity mismatch")]
    IdentityMismatch,
    /// The server identifier does not match.
    #[error("prekey bundle server mismatch")]
    ServerMismatch,
    /// A stored private prekey does not derive the stored public key.
    #[error("prekey key pair mismatch")]
    KeyMismatch,
    /// A v2 bundle is missing its required signed PQ prekey.
    #[error("PQ signed prekey is required in a v2 bundle")]
    MissingPqPreKey,
    /// A v1 bundle carried PQ prekey fields.
    #[error("PQ prekeys are not allowed in a v1 bundle")]
    PqPreKeyNotAllowed,
    /// A PQ prekey id has the wrong kind flag or is otherwise invalid.
    #[error("invalid PQ prekey identifier")]
    InvalidPqPreKeyId,
}

/// Errors returned by prekey-update transcript operations.
#[derive(Debug, Error)]
pub enum PrekeyUpdateError {
    /// CBOR failed.
    #[error("prekey update CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// The signing key does not derive the transcript's Syna ID.
    #[error("prekey update signing key does not match the transcript identity")]
    IdentityMismatch,
    /// Signature verification failed.
    #[error("prekey update signature verification failed")]
    InvalidSignature,
    /// The update kind is not `prekey` or `profile`.
    #[error("invalid prekey update kind")]
    InvalidUpdateKind,
}

impl PrekeyUpdateTranscript<'_> {
    /// Returns the canonical CBOR payload that is domain-separated for signing.
    pub fn payload_bytes(&self) -> Result<Vec<u8>, PrekeyUpdateError> {
        let value = cbor::map(vec![
            (1, cbor::bytes(self.server_id)),
            (2, cbor::bytes(self.syna_id.as_bytes())),
            (3, cbor::uint(u64::from(self.device_id))),
            (4, cbor::bytes(self.nonce)),
            (5, cbor::text(self.update_kind.as_str())),
            (6, cbor::bytes(self.bundle_sha256)),
            (7, cbor::uint(u64::from(self.clear_one_time_prekey))),
        ])
        .map_err(PrekeyUpdateError::Cbor)?;
        Ok(cbor::encode(&value)?)
    }

    /// Returns the final bytes covered by the Ed25519 signature.
    pub fn signing_bytes(&self) -> Result<Vec<u8>, PrekeyUpdateError> {
        Ok(domain_separator(
            PREKEY_UPDATE_DOMAIN,
            &self.payload_bytes()?,
        ))
    }

    /// Signs the transcript with the uploading identity key.
    pub fn sign(
        &self,
        identity: &Identity,
    ) -> Result<[u8; ED25519_SIGNATURE_LEN], PrekeyUpdateError> {
        Ok(identity.sign_domain(PREKEY_UPDATE_DOMAIN, &self.payload_bytes()?))
    }

    /// Verifies a bundle-update signature.
    ///
    /// The key must derive the Syna ID named by the transcript, binding the
    /// uploaded identity to the verifying key.
    pub fn verify(
        &self,
        identity_public: &[u8; crypto::ED25519_PUBLIC_LEN],
        signature: &[u8; ED25519_SIGNATURE_LEN],
    ) -> Result<(), PrekeyUpdateError> {
        if SynaId::from_public_key(identity_public) != *self.syna_id {
            return Err(PrekeyUpdateError::IdentityMismatch);
        }
        let bytes = self.signing_bytes()?;
        let key = VerifyingKey::from_bytes(identity_public)
            .map_err(|_| PrekeyUpdateError::InvalidSignature)?;
        let signature = Signature::from_bytes(signature);
        key.verify_strict(&bytes, &signature)
            .map_err(|_| PrekeyUpdateError::InvalidSignature)
    }
}

impl SignedPreKeyRecord {
    /// Generates and signs a fresh signed prekey.
    pub fn create(
        identity: &Identity,
        id: u32,
        created_at: u64,
        expires_at: u64,
    ) -> Result<Self, PreKeyError> {
        let keypair = X25519KeyPair::generate()?;
        let public = keypair.public_bytes();
        let signing = SignedPreKeyPayload {
            syna_id: identity.syna_id(),
            device_id: V1_DEVICE_ID,
            id,
            public,
            created_at,
            expires_at,
        }
        .to_value()?;
        let signature = identity.sign_domain("spk", &cbor::encode(&signing)?);
        Ok(Self {
            public: SignedPreKey {
                id,
                public,
                created_at,
                expires_at,
                signature,
            },
            keypair,
        })
    }

    /// Performs X25519 with a peer ephemeral public key.
    pub fn diffie_hellman(&self, peer: &[u8; KEY_LEN]) -> Result<[u8; KEY_LEN], CryptoError> {
        self.keypair.diffie_hellman(peer)
    }

    /// Restores a signed prekey from its published public record and private bytes.
    pub fn restore(public: SignedPreKey, secret: &[u8; KEY_LEN]) -> Result<Self, PreKeyError> {
        let keypair = X25519KeyPair::from_secret_bytes(secret);
        if keypair.public_bytes() != public.public {
            return Err(PreKeyError::KeyMismatch);
        }
        Ok(Self { public, keypair })
    }

    /// Returns a copy of the private prekey bytes for encrypted storage.
    ///
    /// Callers must zeroize the returned array after use.
    #[must_use]
    pub fn secret_bytes(&self) -> [u8; KEY_LEN] {
        self.keypair.secret_bytes()
    }
}

impl OneTimePreKeyRecord {
    /// Generates and signs a fresh one-time prekey.
    pub fn create(identity: &Identity, id: u32) -> Result<Self, PreKeyError> {
        let keypair = X25519KeyPair::generate()?;
        let public = keypair.public_bytes();
        let signing = OneTimePreKeyPayload {
            syna_id: identity.syna_id(),
            device_id: V1_DEVICE_ID,
            id,
            public,
        }
        .to_value()?;
        let signature = identity.sign_domain("opk", &cbor::encode(&signing)?);
        Ok(Self {
            public: OneTimePreKey {
                id,
                public,
                signature,
            },
            keypair,
        })
    }

    /// Performs X25519 with a peer ephemeral public key.
    pub fn diffie_hellman(&self, peer: &[u8; KEY_LEN]) -> Result<[u8; KEY_LEN], CryptoError> {
        self.keypair.diffie_hellman(peer)
    }

    /// Restores a one-time prekey from its published public record and private bytes.
    pub fn restore(public: OneTimePreKey, secret: &[u8; KEY_LEN]) -> Result<Self, PreKeyError> {
        let keypair = X25519KeyPair::from_secret_bytes(secret);
        if keypair.public_bytes() != public.public {
            return Err(PreKeyError::KeyMismatch);
        }
        Ok(Self { public, keypair })
    }

    /// Returns a copy of the private prekey bytes for encrypted storage.
    ///
    /// Callers must zeroize the returned array after use.
    #[must_use]
    pub fn secret_bytes(&self) -> [u8; KEY_LEN] {
        self.keypair.secret_bytes()
    }
}

impl PqSignedPreKeyRecord {
    /// Generates and signs a fresh ML-KEM-768 signed prekey.
    pub fn create(
        identity: &Identity,
        id: u32,
        created_at: u64,
        expires_at: u64,
    ) -> Result<Self, PreKeyError> {
        if id & PQ_ONE_TIME_PREKEY_ID_FLAG != 0 {
            return Err(PreKeyError::InvalidPqPreKeyId);
        }
        let keypair = PqKemKeyPair::generate()?;
        let payload = PqSignedPreKeyPayload {
            syna_id: identity.syna_id(),
            device_id: V1_DEVICE_ID,
            id,
            public: keypair.encapsulation_key(),
            created_at,
            expires_at,
        }
        .to_value()?;
        let signature = identity.sign_domain("pqspk", &cbor::encode(&payload)?);
        Ok(Self {
            public: PqSignedPreKey {
                id,
                public: keypair.encapsulation_key(),
                created_at,
                expires_at,
                signature,
            },
            keypair,
        })
    }

    /// Decapsulates a ciphertext against this signed PQ prekey.
    pub fn decapsulate(
        &self,
        ciphertext: &[u8; pq::MLKEM768_CT_LEN],
    ) -> Result<[u8; pq::MLKEM768_SS_LEN], CryptoError> {
        self.keypair.decapsulate(ciphertext)
    }

    /// Restores a signed PQ prekey from its public record and 64-byte seed.
    pub fn restore(
        public: PqSignedPreKey,
        seed: &[u8; MLKEM768_SEED_LEN],
    ) -> Result<Self, PreKeyError> {
        let keypair = PqKemKeyPair::from_seed(seed);
        if keypair.encapsulation_key() != public.public {
            return Err(PreKeyError::KeyMismatch);
        }
        Ok(Self { public, keypair })
    }

    /// Returns the private seed for encrypted storage.
    ///
    /// Callers must zeroize the returned array after use.
    #[must_use]
    pub fn secret_seed(&self) -> Zeroizing<[u8; MLKEM768_SEED_LEN]> {
        Zeroizing::new(self.keypair.secret_seed())
    }
}

impl PqOneTimePreKeyRecord {
    /// Generates and signs a fresh one-time ML-KEM-768 prekey.
    pub fn create(identity: &Identity, id: u32) -> Result<Self, PreKeyError> {
        if id & PQ_ONE_TIME_PREKEY_ID_FLAG == 0 {
            return Err(PreKeyError::InvalidPqPreKeyId);
        }
        let keypair = PqKemKeyPair::generate()?;
        let public = keypair.encapsulation_key();
        let payload = PqOneTimePreKeyPayload {
            syna_id: identity.syna_id(),
            device_id: V1_DEVICE_ID,
            id,
            public,
        }
        .to_value()?;
        let signature = identity.sign_domain("pqopk", &cbor::encode(&payload)?);
        Ok(Self {
            public: PqOneTimePreKey {
                id,
                public,
                signature,
            },
            keypair,
        })
    }

    /// Decapsulates a ciphertext against this one-time PQ prekey.
    pub fn decapsulate(
        &self,
        ciphertext: &[u8; pq::MLKEM768_CT_LEN],
    ) -> Result<[u8; pq::MLKEM768_SS_LEN], CryptoError> {
        self.keypair.decapsulate(ciphertext)
    }

    /// Restores a one-time PQ prekey from its public record and seed.
    pub fn restore(
        public: PqOneTimePreKey,
        seed: &[u8; MLKEM768_SEED_LEN],
    ) -> Result<Self, PreKeyError> {
        let keypair = PqKemKeyPair::from_seed(seed);
        if keypair.encapsulation_key() != public.public {
            return Err(PreKeyError::KeyMismatch);
        }
        Ok(Self { public, keypair })
    }

    /// Returns the private seed for encrypted storage.
    ///
    /// Callers must zeroize the returned array after use.
    #[must_use]
    pub fn secret_seed(&self) -> Zeroizing<[u8; MLKEM768_SEED_LEN]> {
        Zeroizing::new(self.keypair.secret_seed())
    }
}

impl SignedPreKey {
    /// Verifies the signature and expiry.
    ///
    /// Expiry allows the documented 5-minute clock skew: a key is still valid
    /// up to [`SPK_MAX_CLOCK_SKEW_MS`] past `expires_at`. A claimed validity
    /// longer than [`SPK_MAX_VALIDITY_MS`] is rejected so a mis-signed
    /// "never expires" key cannot become an unbounded retention path.
    pub fn verify(
        &self,
        identity_public: &[u8; crypto::ED25519_PUBLIC_LEN],
        syna_id: SynaId,
        device_id: u16,
        now_ms: u64,
    ) -> Result<(), PreKeyError> {
        if self.expires_at <= self.created_at {
            return Err(PreKeyError::Expired);
        }
        if self.expires_at.saturating_sub(self.created_at) > SPK_MAX_VALIDITY_MS {
            return Err(PreKeyError::Expired);
        }
        if now_ms > self.expires_at.saturating_add(SPK_MAX_CLOCK_SKEW_MS) {
            return Err(PreKeyError::Expired);
        }
        let payload = SignedPreKeyPayload {
            syna_id,
            device_id,
            id: self.id,
            public: self.public,
            created_at: self.created_at,
            expires_at: self.expires_at,
        }
        .to_value()?;
        crypto::verify_ed25519(
            identity_public,
            &crypto::domain_separator("spk", &cbor::encode(&payload)?),
            &self.signature,
        )
        .map_err(|_| PreKeyError::InvalidSignature)
    }

    /// Encodes the public prekey.
    pub fn to_value(&self) -> Result<Value, PreKeyError> {
        Ok(cbor::map(vec![
            (1, cbor::uint(u64::from(self.id))),
            (2, cbor::bytes(&self.public)),
            (3, cbor::uint(self.created_at)),
            (4, cbor::uint(self.expires_at)),
            (5, cbor::bytes(&self.signature)),
        ])?)
    }

    /// Decodes a public prekey.
    pub fn from_value(value: &Value) -> Result<Self, PreKeyError> {
        cbor::require_allowed_keys(value, SIGNED_PREKEY_KEYS)?;
        Ok(Self {
            id: u32::try_from(cbor::require_uint(value, 1)?)
                .map_err(|_| PreKeyError::UnsupportedVersion)?,
            public: cbor::require_bytes(value, 2)?
                .try_into()
                .map_err(|_| PreKeyError::InvalidSignature)?,
            created_at: cbor::require_uint(value, 3)?,
            expires_at: cbor::require_uint(value, 4)?,
            signature: cbor::require_bytes(value, 5)?
                .try_into()
                .map_err(|_| PreKeyError::InvalidSignature)?,
        })
    }
}

impl OneTimePreKey {
    /// Verifies the signature.
    pub fn verify(
        &self,
        identity_public: &[u8; crypto::ED25519_PUBLIC_LEN],
        syna_id: SynaId,
        device_id: u16,
    ) -> Result<(), PreKeyError> {
        let payload = OneTimePreKeyPayload {
            syna_id,
            device_id,
            id: self.id,
            public: self.public,
        }
        .to_value()?;
        crypto::verify_ed25519(
            identity_public,
            &crypto::domain_separator("opk", &cbor::encode(&payload)?),
            &self.signature,
        )
        .map_err(|_| PreKeyError::InvalidSignature)
    }

    /// Encodes the public prekey.
    pub fn to_value(&self) -> Result<Value, PreKeyError> {
        Ok(cbor::map(vec![
            (1, cbor::uint(u64::from(self.id))),
            (2, cbor::bytes(&self.public)),
            (3, cbor::bytes(&self.signature)),
        ])?)
    }

    /// Decodes a public prekey.
    pub fn from_value(value: &Value) -> Result<Self, PreKeyError> {
        cbor::require_allowed_keys(value, ONE_TIME_PREKEY_KEYS)?;
        Ok(Self {
            id: u32::try_from(cbor::require_uint(value, 1)?)
                .map_err(|_| PreKeyError::UnsupportedVersion)?,
            public: cbor::require_bytes(value, 2)?
                .try_into()
                .map_err(|_| PreKeyError::InvalidSignature)?,
            signature: cbor::require_bytes(value, 3)?
                .try_into()
                .map_err(|_| PreKeyError::InvalidSignature)?,
        })
    }
}

impl PqSignedPreKey {
    /// Verifies the signature, id namespace, and expiry.
    pub fn verify(
        &self,
        identity_public: &[u8; crypto::ED25519_PUBLIC_LEN],
        syna_id: SynaId,
        device_id: u16,
        now_ms: u64,
    ) -> Result<(), PreKeyError> {
        if self.id & PQ_ONE_TIME_PREKEY_ID_FLAG != 0 {
            return Err(PreKeyError::InvalidPqPreKeyId);
        }
        if self.expires_at <= self.created_at
            || self.expires_at.saturating_sub(self.created_at) > SPK_MAX_VALIDITY_MS
            || now_ms > self.expires_at.saturating_add(SPK_MAX_CLOCK_SKEW_MS)
        {
            return Err(PreKeyError::Expired);
        }
        let payload = PqSignedPreKeyPayload {
            syna_id,
            device_id,
            id: self.id,
            public: self.public,
            created_at: self.created_at,
            expires_at: self.expires_at,
        }
        .to_value()?;
        crypto::verify_ed25519(
            identity_public,
            &crypto::domain_separator("pqspk", &cbor::encode(&payload)?),
            &self.signature,
        )
        .map_err(|_| PreKeyError::InvalidSignature)
    }

    /// Encodes the public PQ signed prekey.
    pub fn to_value(&self) -> Result<Value, PreKeyError> {
        Ok(cbor::map(vec![
            (1, cbor::uint(u64::from(self.id))),
            (2, cbor::bytes(&self.public)),
            (3, cbor::uint(self.created_at)),
            (4, cbor::uint(self.expires_at)),
            (5, cbor::bytes(&self.signature)),
        ])?)
    }

    /// Decodes a public PQ signed prekey.
    pub fn from_value(value: &Value) -> Result<Self, PreKeyError> {
        cbor::require_allowed_keys(value, PQ_SIGNED_PREKEY_KEYS)?;
        Ok(Self {
            id: u32::try_from(cbor::require_uint(value, 1)?)
                .map_err(|_| PreKeyError::InvalidPqPreKeyId)?,
            public: cbor::require_bytes(value, 2)?
                .try_into()
                .map_err(|_| PreKeyError::InvalidPqPreKeyId)?,
            created_at: cbor::require_uint(value, 3)?,
            expires_at: cbor::require_uint(value, 4)?,
            signature: cbor::require_bytes(value, 5)?
                .try_into()
                .map_err(|_| PreKeyError::InvalidSignature)?,
        })
    }
}

impl PqOneTimePreKey {
    /// Verifies the signature and id namespace.
    pub fn verify(
        &self,
        identity_public: &[u8; crypto::ED25519_PUBLIC_LEN],
        syna_id: SynaId,
        device_id: u16,
    ) -> Result<(), PreKeyError> {
        if self.id & PQ_ONE_TIME_PREKEY_ID_FLAG == 0 {
            return Err(PreKeyError::InvalidPqPreKeyId);
        }
        let payload = PqOneTimePreKeyPayload {
            syna_id,
            device_id,
            id: self.id,
            public: self.public,
        }
        .to_value()?;
        crypto::verify_ed25519(
            identity_public,
            &crypto::domain_separator("pqopk", &cbor::encode(&payload)?),
            &self.signature,
        )
        .map_err(|_| PreKeyError::InvalidSignature)
    }

    /// Encodes the public one-time PQ prekey.
    pub fn to_value(&self) -> Result<Value, PreKeyError> {
        Ok(cbor::map(vec![
            (1, cbor::uint(u64::from(self.id))),
            (2, cbor::bytes(&self.public)),
            (3, cbor::bytes(&self.signature)),
        ])?)
    }

    /// Decodes a public one-time PQ prekey.
    pub fn from_value(value: &Value) -> Result<Self, PreKeyError> {
        cbor::require_allowed_keys(value, PQ_ONE_TIME_PREKEY_KEYS)?;
        Ok(Self {
            id: u32::try_from(cbor::require_uint(value, 1)?)
                .map_err(|_| PreKeyError::InvalidPqPreKeyId)?,
            public: cbor::require_bytes(value, 2)?
                .try_into()
                .map_err(|_| PreKeyError::InvalidPqPreKeyId)?,
            signature: cbor::require_bytes(value, 3)?
                .try_into()
                .map_err(|_| PreKeyError::InvalidSignature)?,
        })
    }
}

impl PreKeyBundle {
    /// Returns whether this is a PQXDH (v2) bundle.
    #[must_use]
    pub const fn is_pqxdh(&self) -> bool {
        self.version == PREKEY_BUNDLE_VERSION_V2
    }

    /// Returns the PQ prekey used for encapsulation: one-time if present, else
    /// the signed PQ prekey.
    #[must_use]
    pub fn pq_encapsulation_prekey(&self) -> Option<(u32, &[u8; MLKEM768_EK_LEN])> {
        if let Some(prekey) = &self.pq_one_time_prekey {
            return Some((prekey.id, &prekey.public));
        }
        self.pq_signed_prekey
            .as_ref()
            .map(|prekey| (prekey.id, &prekey.public))
    }

    /// Encodes the bundle.
    pub fn to_value(&self) -> Result<Value, PreKeyError> {
        let mut entries = vec![
            (1, cbor::uint(self.version)),
            (2, cbor::bytes(self.syna_id.as_bytes())),
            (3, cbor::uint(u64::from(self.device_id))),
            (4, cbor::bytes(&self.identity_doc)),
            (5, self.signed_prekey.to_value()?),
            (
                6,
                self.one_time_prekey
                    .as_ref()
                    .map_or(Ok(Value::Null), OneTimePreKey::to_value)?,
            ),
            (7, cbor::bytes(&self.server_id)),
        ];
        match self.version {
            PREKEY_BUNDLE_VERSION => {
                if self.pq_signed_prekey.is_some() || self.pq_one_time_prekey.is_some() {
                    return Err(PreKeyError::PqPreKeyNotAllowed);
                }
            }
            PREKEY_BUNDLE_VERSION_V2 => {
                let pq_signed = self
                    .pq_signed_prekey
                    .as_ref()
                    .ok_or(PreKeyError::MissingPqPreKey)?;
                entries.push((8, pq_signed.to_value()?));
                entries.push((
                    9,
                    self.pq_one_time_prekey
                        .as_ref()
                        .map_or(Ok(Value::Null), PqOneTimePreKey::to_value)?,
                ));
            }
            _ => return Err(PreKeyError::UnsupportedVersion),
        }
        Ok(cbor::map(entries)?)
    }

    /// Encodes the bundle to canonical CBOR.
    pub fn to_bytes(&self) -> Result<Vec<u8>, PreKeyError> {
        Ok(cbor::encode(&self.to_value()?)?)
    }

    /// Decodes a bundle from canonical CBOR.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, PreKeyError> {
        Self::from_value(&cbor::decode(bytes)?)
    }

    /// Decodes a bundle value.
    ///
    /// A v1 decoder rejects any version other than 1 before looking at the
    /// rest of the map, so a v2 bundle fails with `UnsupportedVersion` on an
    /// old client rather than being misread as v1.
    pub fn from_value(value: &Value) -> Result<Self, PreKeyError> {
        let version = cbor::require_uint(value, 1)?;
        let (pq_signed_prekey, pq_one_time_prekey) = match version {
            PREKEY_BUNDLE_VERSION => {
                cbor::require_allowed_keys(value, BUNDLE_KEYS)?;
                (None, None)
            }
            PREKEY_BUNDLE_VERSION_V2 => {
                cbor::require_allowed_keys(value, BUNDLE_V2_KEYS)?;
                let pq_signed = PqSignedPreKey::from_value(
                    cbor::get(value, 8).ok_or(PreKeyError::MissingPqPreKey)?,
                )?;
                let pq_one_time = match cbor::get(value, 9) {
                    None | Some(Value::Null) => None,
                    Some(entry) => Some(PqOneTimePreKey::from_value(entry)?),
                };
                (Some(pq_signed), pq_one_time)
            }
            _ => return Err(PreKeyError::UnsupportedVersion),
        };
        let syna_id = SynaId::from_bytes(
            cbor::require_bytes(value, 2)?
                .try_into()
                .map_err(|_| PreKeyError::IdentityMismatch)?,
        );
        let device_id = u16::try_from(cbor::require_uint(value, 3)?)
            .map_err(|_| PreKeyError::UnsupportedVersion)?;
        let identity_doc = cbor::require_bytes(value, 4)?.to_vec();
        let signed_prekey = SignedPreKey::from_value(
            cbor::get(value, 5).ok_or(PreKeyError::Cbor(CborError::MissingField))?,
        )?;
        let one_time_prekey = match cbor::get(value, 6) {
            None | Some(Value::Null) => None,
            Some(value) => Some(OneTimePreKey::from_value(value)?),
        };
        let server_id = cbor::require_bytes(value, 7)?
            .try_into()
            .map_err(|_| PreKeyError::ServerMismatch)?;
        Ok(Self {
            version,
            syna_id,
            device_id,
            identity_doc,
            signed_prekey,
            one_time_prekey,
            server_id,
            pq_signed_prekey,
            pq_one_time_prekey,
        })
    }

    /// Verifies the identity document, prekey signatures, expiry, and server.
    pub fn verify(
        &self,
        expected_server_id: &[u8; 16],
        now_ms: u64,
    ) -> Result<IdentityDoc, PreKeyError> {
        match self.version {
            PREKEY_BUNDLE_VERSION => {
                if self.pq_signed_prekey.is_some() || self.pq_one_time_prekey.is_some() {
                    return Err(PreKeyError::PqPreKeyNotAllowed);
                }
            }
            PREKEY_BUNDLE_VERSION_V2 => {
                if self.pq_signed_prekey.is_none() {
                    return Err(PreKeyError::MissingPqPreKey);
                }
            }
            _ => return Err(PreKeyError::UnsupportedVersion),
        }
        if self.device_id != V1_DEVICE_ID || &self.server_id != expected_server_id {
            return Err(PreKeyError::ServerMismatch);
        }
        let doc = IdentityDoc::from_bytes(&self.identity_doc)?;
        doc.verify()?;
        if doc.syna_id() != self.syna_id || doc.device_id != self.device_id {
            return Err(PreKeyError::IdentityMismatch);
        }
        self.signed_prekey
            .verify(&doc.signing_public, self.syna_id, self.device_id, now_ms)?;
        if let Some(prekey) = &self.one_time_prekey {
            prekey.verify(&doc.signing_public, self.syna_id, self.device_id)?;
        }
        if let Some(pq_signed) = &self.pq_signed_prekey {
            pq_signed.verify(&doc.signing_public, self.syna_id, self.device_id, now_ms)?;
        }
        if let Some(pq_one_time) = &self.pq_one_time_prekey {
            pq_one_time.verify(&doc.signing_public, self.syna_id, self.device_id)?;
        }
        Ok(doc)
    }
}

#[derive(Clone, Copy)]
struct SignedPreKeyPayload {
    syna_id: SynaId,
    device_id: u16,
    id: u32,
    public: [u8; KEY_LEN],
    created_at: u64,
    expires_at: u64,
}

impl SignedPreKeyPayload {
    fn to_value(self) -> Result<Value, PreKeyError> {
        Ok(cbor::map(vec![
            (1, cbor::bytes(self.syna_id.as_bytes())),
            (2, cbor::uint(u64::from(self.device_id))),
            (3, cbor::uint(u64::from(self.id))),
            (4, cbor::bytes(&self.public)),
            (5, cbor::uint(self.created_at)),
            (6, cbor::uint(self.expires_at)),
        ])?)
    }
}

#[derive(Clone, Copy)]
struct OneTimePreKeyPayload {
    syna_id: SynaId,
    device_id: u16,
    id: u32,
    public: [u8; KEY_LEN],
}

impl OneTimePreKeyPayload {
    fn to_value(self) -> Result<Value, PreKeyError> {
        Ok(cbor::map(vec![
            (1, cbor::bytes(self.syna_id.as_bytes())),
            (2, cbor::uint(u64::from(self.device_id))),
            (3, cbor::uint(u64::from(self.id))),
            (4, cbor::bytes(&self.public)),
        ])?)
    }
}

#[derive(Clone, Copy)]
struct PqSignedPreKeyPayload {
    syna_id: SynaId,
    device_id: u16,
    id: u32,
    public: [u8; MLKEM768_EK_LEN],
    created_at: u64,
    expires_at: u64,
}

impl PqSignedPreKeyPayload {
    fn to_value(self) -> Result<Value, PreKeyError> {
        Ok(cbor::map(vec![
            (1, cbor::bytes(self.syna_id.as_bytes())),
            (2, cbor::uint(u64::from(self.device_id))),
            (3, cbor::uint(u64::from(self.id))),
            (4, cbor::bytes(&self.public)),
            (5, cbor::uint(self.created_at)),
            (6, cbor::uint(self.expires_at)),
        ])?)
    }
}

#[derive(Clone, Copy)]
struct PqOneTimePreKeyPayload {
    syna_id: SynaId,
    device_id: u16,
    id: u32,
    public: [u8; MLKEM768_EK_LEN],
}

impl PqOneTimePreKeyPayload {
    fn to_value(self) -> Result<Value, PreKeyError> {
        Ok(cbor::map(vec![
            (1, cbor::bytes(self.syna_id.as_bytes())),
            (2, cbor::uint(u64::from(self.device_id))),
            (3, cbor::uint(u64::from(self.id))),
            (4, cbor::bytes(&self.public)),
        ])?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const SERVER: [u8; 16] = [9_u8; 16];

    #[test]
    fn signed_prekey_bundle_round_trip_and_verify() {
        let identity = Identity::generate().unwrap();
        let spk = SignedPreKeyRecord::create(&identity, 1, 10, 1_000).unwrap();
        let opk = OneTimePreKeyRecord::create(&identity, 2).unwrap();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: identity.syna_id(),
            device_id: V1_DEVICE_ID,
            identity_doc: identity
                .document("Mei", None, 0, 10)
                .unwrap()
                .to_bytes()
                .unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: Some(opk.public.clone()),
            server_id: SERVER,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        let bytes = bundle.to_bytes().unwrap();
        let decoded = PreKeyBundle::from_bytes(&bytes).unwrap();
        assert_eq!(decoded, bundle);
        assert_eq!(decoded.to_bytes().unwrap(), bytes);
        let doc = decoded.verify(&SERVER, 20).unwrap();
        assert_eq!(doc.syna_id(), identity.syna_id());
    }

    fn bundle() -> PreKeyBundle {
        let identity = Identity::generate().unwrap();
        let spk = SignedPreKeyRecord::create(&identity, 1, 10, 1_000).unwrap();
        let opk = OneTimePreKeyRecord::create(&identity, 2).unwrap();
        PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: identity.syna_id(),
            device_id: V1_DEVICE_ID,
            identity_doc: identity
                .document("Mei", None, 0, 10)
                .unwrap()
                .to_bytes()
                .unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: Some(opk.public.clone()),
            server_id: SERVER,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        }
    }

    fn push_field(value: &mut Value, key: u64) {
        let Value::Map(entries) = value else {
            panic!("expected a CBOR map");
        };
        entries.push((Value::Integer(key.into()), cbor::uint(1)));
    }

    fn nested_mut(value: &mut Value, key: u64) -> &mut Value {
        let Value::Map(entries) = value else {
            panic!("expected a CBOR map");
        };
        &mut entries
            .iter_mut()
            .find(|(candidate, _)| cbor::integer(candidate) == Some(key))
            .expect("nested field")
            .1
    }

    #[test]
    fn prekey_decoders_reject_unknown_keys() {
        let bundle = bundle();

        let mut value = bundle.signed_prekey.to_value().unwrap();
        push_field(&mut value, 6);
        assert!(matches!(
            SignedPreKey::from_value(&value),
            Err(PreKeyError::Cbor(CborError::UnknownField))
        ));

        let mut value = bundle.one_time_prekey.as_ref().unwrap().to_value().unwrap();
        push_field(&mut value, 4);
        assert!(matches!(
            OneTimePreKey::from_value(&value),
            Err(PreKeyError::Cbor(CborError::UnknownField))
        ));

        let mut value = bundle.to_value().unwrap();
        push_field(&mut value, 8);
        assert!(matches!(
            PreKeyBundle::from_value(&value),
            Err(PreKeyError::Cbor(CborError::UnknownField))
        ));

        let mut value = bundle.to_value().unwrap();
        push_field(nested_mut(&mut value, 5), 6);
        assert!(matches!(
            PreKeyBundle::from_value(&value),
            Err(PreKeyError::Cbor(CborError::UnknownField))
        ));

        let mut value = bundle.to_value().unwrap();
        *nested_mut(&mut value, 1) = cbor::uint(PREKEY_BUNDLE_VERSION + 2);
        push_field(&mut value, 8);
        assert!(matches!(
            PreKeyBundle::from_value(&value),
            Err(PreKeyError::UnsupportedVersion)
        ));
    }

    #[test]
    fn pq_prekey_id_namespaces_are_enforced() {
        let identity = Identity::generate().unwrap();
        assert!(matches!(
            PqSignedPreKeyRecord::create(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 1, 1, 10),
            Err(PreKeyError::InvalidPqPreKeyId)
        ));
        assert!(matches!(
            PqOneTimePreKeyRecord::create(&identity, 1),
            Err(PreKeyError::InvalidPqPreKeyId)
        ));

        let pqspk = PqSignedPreKeyRecord::create(&identity, 1, 1, 10).unwrap();
        let mut value = pqspk.public.to_value().unwrap();
        *nested_mut(&mut value, 1) = cbor::uint(u64::from(PQ_ONE_TIME_PREKEY_ID_FLAG | 1));
        assert!(matches!(
            PqSignedPreKey::from_value(&value).unwrap().verify(
                &identity.signing_public(),
                identity.syna_id(),
                V1_DEVICE_ID,
                2,
            ),
            Err(PreKeyError::InvalidPqPreKeyId)
        ));
    }

    #[test]
    fn v2_bundle_signs_the_kem_key_and_device() {
        let identity = Identity::generate().unwrap();
        let spk = SignedPreKeyRecord::create(&identity, 1, 10, 1_000).unwrap();
        let pqspk = PqSignedPreKeyRecord::create(&identity, 1, 10, 1_000).unwrap();
        let pqopk =
            PqOneTimePreKeyRecord::create(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2).unwrap();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: identity.syna_id(),
            device_id: V1_DEVICE_ID,
            identity_doc: identity
                .document("Mei", None, 0, 10)
                .unwrap()
                .to_bytes()
                .unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: None,
            server_id: SERVER,
            pq_signed_prekey: Some(pqspk.public.clone()),
            pq_one_time_prekey: Some(pqopk.public.clone()),
        };
        bundle.verify(&SERVER, 20).unwrap();

        // The identity signature binds the Syna ID, device, id, and KEM key.
        let mut tampered = bundle.clone();
        tampered.pq_signed_prekey.as_mut().unwrap().public[0] ^= 1;
        assert!(matches!(
            tampered.verify(&SERVER, 20),
            Err(PreKeyError::InvalidSignature)
        ));

        let mut wrong_device = bundle.clone();
        wrong_device.device_id = 1;
        assert!(matches!(
            wrong_device.verify(&SERVER, 20),
            Err(PreKeyError::ServerMismatch)
        ));
    }

    #[test]
    fn expired_signed_prekey_rejected() {
        let identity = Identity::generate().unwrap();
        let spk = SignedPreKeyRecord::create(&identity, 1, 10, 20).unwrap();
        let doc = identity.document("Mei", None, 0, 10).unwrap();
        // Inside the documented 5-minute skew the key is still accepted.
        spk.public
            .verify(&doc.signing_public, identity.syna_id(), 0, 20)
            .unwrap();
        spk.public
            .verify(
                &doc.signing_public,
                identity.syna_id(),
                0,
                20 + SPK_MAX_CLOCK_SKEW_MS,
            )
            .unwrap();
        // One millisecond past the skew window it is rejected.
        assert!(matches!(
            spk.public.verify(
                &doc.signing_public,
                identity.syna_id(),
                0,
                20 + SPK_MAX_CLOCK_SKEW_MS + 1
            ),
            Err(PreKeyError::Expired)
        ));
    }

    #[test]
    fn signed_prekey_with_pathological_validity_rejected() {
        let identity = Identity::generate().unwrap();
        let doc = identity.document("Mei", None, 0, 10).unwrap();
        // A key claiming to be valid for longer than the sanity bound would be
        // an unbounded retention path; reject it rather than store it forever.
        let spk =
            SignedPreKeyRecord::create(&identity, 1, 10, 10 + SPK_MAX_VALIDITY_MS + 1).unwrap();
        assert!(matches!(
            spk.public
                .verify(&doc.signing_public, identity.syna_id(), 0, 10),
            Err(PreKeyError::Expired)
        ));
        // A zero-length validity window is equally invalid.
        let spk = SignedPreKeyRecord::create(&identity, 2, 10, 10).unwrap();
        assert!(matches!(
            spk.public
                .verify(&doc.signing_public, identity.syna_id(), 0, 10),
            Err(PreKeyError::Expired)
        ));
    }

    #[test]
    fn tampered_bundle_rejected() {
        let identity = Identity::generate().unwrap();
        let spk = SignedPreKeyRecord::create(&identity, 1, 10, 1_000).unwrap();
        let mut bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: identity.syna_id(),
            device_id: V1_DEVICE_ID,
            identity_doc: identity
                .document("Mei", None, 0, 10)
                .unwrap()
                .to_bytes()
                .unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: None,
            server_id: SERVER,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        bundle.signed_prekey.id = 99;
        assert!(bundle.verify(&SERVER, 20).is_err());
    }

    fn update_transcript<'a>(
        server_id: &'a [u8; 16],
        syna_id: &'a SynaId,
        nonce: &'a [u8; 32],
        bundle_hash: &'a [u8; 32],
    ) -> PrekeyUpdateTranscript<'a> {
        PrekeyUpdateTranscript {
            server_id,
            syna_id,
            device_id: V1_DEVICE_ID,
            nonce,
            update_kind: PrekeyUpdateKind::Prekey,
            bundle_sha256: bundle_hash,
            clear_one_time_prekey: false,
        }
    }

    #[test]
    fn prekey_update_transcript_verifies_and_binds_the_identity() {
        let identity = Identity::generate().unwrap();
        let other = Identity::generate().unwrap();
        let nonce = [2_u8; 32];
        let bundle_hash = [3_u8; 32];
        let syna_id = identity.syna_id();
        let transcript = update_transcript(&SERVER, &syna_id, &nonce, &bundle_hash);
        let signature = transcript.sign(&identity).unwrap();
        transcript
            .verify(&identity.signing_public(), &signature)
            .unwrap();

        let mut tampered = transcript;
        tampered.update_kind = PrekeyUpdateKind::Profile;
        assert!(matches!(
            tampered.verify(&identity.signing_public(), &signature),
            Err(PrekeyUpdateError::InvalidSignature)
        ));

        let other_signature = transcript.sign(&other).unwrap();
        assert!(matches!(
            transcript.verify(&identity.signing_public(), &other_signature),
            Err(PrekeyUpdateError::InvalidSignature)
        ));
        assert!(matches!(
            transcript.verify(&other.signing_public(), &other_signature),
            Err(PrekeyUpdateError::IdentityMismatch)
        ));

        tampered.clear_one_time_prekey = true;
        assert!(matches!(
            tampered.verify(&identity.signing_public(), &signature),
            Err(PrekeyUpdateError::InvalidSignature)
        ));
    }

    #[test]
    fn prekey_update_signing_bytes_match_canonical_vector() {
        let server = [0x11_u8; 16];
        let syna_id = SynaId::from_bytes([0x22_u8; 16]);
        let nonce = [0x33_u8; 32];
        let bundle_hash = [0x44_u8; 32];
        let transcript = PrekeyUpdateTranscript {
            server_id: &server,
            syna_id: &syna_id,
            device_id: V1_DEVICE_ID,
            nonce: &nonce,
            update_kind: PrekeyUpdateKind::Profile,
            bundle_sha256: &bundle_hash,
            clear_one_time_prekey: true,
        };
        let bytes = transcript.signing_bytes().unwrap();
        assert_eq!(
            hex::encode(&bytes),
            "53796e612f76302e312f7072656b65792d75706461746500a701501111111111111111111111111111111102502222222222222222222222222222222203000458203333333333333333333333333333333333333333333333333333333333333333056770726f66696c6506582044444444444444444444444444444444444444444444444444444444444444440701"
        );
    }

    #[test]
    fn prekey_update_kind_parser_is_exact() {
        assert_eq!(
            PrekeyUpdateKind::parse("prekey").unwrap().as_str(),
            "prekey"
        );
        assert_eq!(
            PrekeyUpdateKind::parse("profile").unwrap().as_str(),
            "profile"
        );
        assert!(matches!(
            PrekeyUpdateKind::parse("Prekey"),
            Err(PrekeyUpdateError::InvalidUpdateKind)
        ));
        assert!(matches!(
            PrekeyUpdateKind::parse(""),
            Err(PrekeyUpdateError::InvalidUpdateKind)
        ));
    }
}
