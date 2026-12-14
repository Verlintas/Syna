//! Syna client core exposed to Kotlin through UniFFI.
//!
//! The bridge keeps long-term identity keys and ratchet state inside Rust
//! objects. Kotlin receives secret bytes only when it explicitly asks for an
//! encrypted-at-rest snapshot. Every byte that crosses the boundary is either
//! a protocol object or an explicitly named secret.

#![forbid(unsafe_code)]
#![deny(missing_docs)]

use std::sync::{Arc, Mutex, MutexGuard};
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::blob::{self, BLOB_KEY_BYTES, BLOB_NONCE_PREFIX_BYTES};
use syna_core::capability::{CAPABILITY_PQXDH, Capabilities};
use syna_core::consistency::GroupCheckpoint;
use syna_core::deletion::DeletionTranscript;
use syna_core::envelope::{
    Envelope, EnvelopeV2, EnvelopeWireVersion, HandshakeHeader, SUITE_CLASSIC, SUITE_HYBRID,
    envelope_wire_version,
};
use syna_core::group::{
    GroupEvent, GroupEventInfo as CoreGroupEventInfo, GroupId, GroupMembership, GroupRole,
    SignedGroupState, verify_group_event_chain as verify_core_group_event_chain,
};
use syna_core::identity::{AvatarRef, IDENTITY_DOC_VERSION, Identity, IdentityDoc, IdentityError};
use syna_core::identity_pin::{IdentityPinError, PinOutcome, PinnedIdentity};
use syna_core::message_body::{AttachmentDescriptor, MessageBody, MessageKind, ReplyRef};
use syna_core::mls::{MlsClient, MlsError};
use syna_core::owner_transfer::OwnerTransferTranscript;
use syna_core::pq::MLKEM768_SEED_LEN;
use syna_core::pq_sig::{MLDSA65_PUBLIC_LEN, PqSignatureState};
use syna_core::prekey::{
    OneTimePreKey, OneTimePreKeyRecord, PQ_ONE_TIME_PREKEY_ID_FLAG, PREKEY_BUNDLE_VERSION,
    PREKEY_BUNDLE_VERSION_V2, PqOneTimePreKey, PqOneTimePreKeyRecord, PqSignedPreKeyRecord,
    PreKeyBundle, PrekeyUpdateKind, PrekeyUpdateTranscript, SignedPreKeyRecord, V1_DEVICE_ID,
};
use syna_core::receipt::Receipt;
use syna_core::safety;
use syna_core::server_hello::ServerHello;
use syna_core::server_profile::ServerProfile;
use syna_core::session::{self, Session, SessionError};
use syna_core::{MessageId, SynaId, crypto};
use uniffi::{Object, Record, setup_scaffolding};
use zeroize::{Zeroize, Zeroizing};

setup_scaffolding!();

/// FFI error surfaced to Kotlin.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiError {
    /// A caller supplied malformed input.
    #[error("invalid input: {reason}")]
    InvalidInput {
        /// Human-readable reason.
        reason: String,
    },
    /// A cryptographic operation failed.
    #[error("cryptographic failure: {reason}")]
    Crypto {
        /// Human-readable reason.
        reason: String,
    },
    /// A protocol object failed validation.
    #[error("protocol failure: {reason}")]
    Protocol {
        /// Human-readable reason.
        reason: String,
    },
    /// The 1:1 session reached its lifetime bound and must be rekeyed.
    ///
    /// The session still decrypts in-flight traffic; only new encryption is
    /// refused. The caller MUST establish a fresh session with
    /// [`initiate_rekey_session`] instead of continuing past the bound.
    #[error("session lifetime bound reached; a rekey is required")]
    RekeyRequired,
    /// The peer did not negotiate the `session-rekey` capability.
    #[error("session rekey is not negotiated for this peer")]
    RekeyNotNegotiated,
    /// A rekey SESSION_INIT was missing the authenticated rekey marker.
    #[error("SESSION_INIT is not an explicit rekey")]
    RekeyMarkerMissing,
    /// A rekey would downgrade an established PQXDH session to classic.
    ///
    /// The client MUST warn and require an explicit decision rather than accept
    /// a silent downgrade after suite 2 was established.
    #[error("rekey would downgrade a PQXDH session to classic; refusing silent downgrade")]
    DowngradeRejected,
    /// A SESSION_INIT was already accepted; the duplicate is idempotent.
    #[error("SESSION_INIT was already accepted")]
    InitReplay,
    /// A SESSION_INIT is older than the accepted session and was ignored.
    #[error("SESSION_INIT is older than the accepted session")]
    StaleInit,
    /// The peer did not negotiate the `header-confidentiality` capability.
    #[error("header confidentiality is not negotiated for this peer")]
    HeaderConfidentialityNotNegotiated,
    /// The envelope layout does not match the session's header confidentiality.
    ///
    /// A v2 session only accepts v2 envelopes and a v1 session only accepts
    /// v1; the caller must not fall back silently in either direction.
    #[error("envelope layout does not match the session's header confidentiality")]
    EnvelopeVersionMismatch,
}

impl FfiError {
    fn input(reason: impl Into<String>) -> Self {
        Self::InvalidInput {
            reason: reason.into(),
        }
    }

    fn crypto(reason: impl Into<String>) -> Self {
        Self::Crypto {
            reason: reason.into(),
        }
    }

    fn protocol(reason: impl Into<String>) -> Self {
        Self::Protocol {
            reason: reason.into(),
        }
    }
}

/// Maps a core session error to a typed FFI error.
///
/// The rekey errors stay distinct so Kotlin can tell "rekey this session"
/// from "this peer cannot rekey" without matching on an English string.
fn session_error(error: SessionError) -> FfiError {
    match error {
        SessionError::RekeyRequired => FfiError::RekeyRequired,
        SessionError::RekeyNotNegotiated => FfiError::RekeyNotNegotiated,
        SessionError::RekeyMarkerMissing => FfiError::RekeyMarkerMissing,
        SessionError::DowngradeRejected => FfiError::DowngradeRejected,
        SessionError::InitReplay => FfiError::InitReplay,
        SessionError::StaleInit => FfiError::StaleInit,
        SessionError::HeaderConfidentialityNotNegotiated => {
            FfiError::HeaderConfidentialityNotNegotiated
        }
        SessionError::EnvelopeVersionMismatch => FfiError::EnvelopeVersionMismatch,
        other => FfiError::protocol(other.to_string()),
    }
}

/// Identity secrets for the client's encrypted local store.
#[derive(Record)]
pub struct IdentitySecrets {
    /// Ed25519 signing seed.
    pub signing_seed: Vec<u8>,
    /// X25519 identity secret.
    pub dh_secret: Vec<u8>,
    /// Canonical signed identity document (v1).
    pub identity_doc: Vec<u8>,
    /// Canonical composite identity document (v2), stored alongside v1.
    ///
    /// It is never published by default: a client sends it only after the
    /// `pq-signatures` capability is negotiated. Keeping both documents means a
    /// restore can still verify whichever one the peer or relay served.
    pub identity_doc_v2: Option<Vec<u8>>,
}

impl std::fmt::Debug for IdentitySecrets {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        // Never print key material: a stray `{:?}` in a log or crash report
        // must not leak the long-term identity secrets.
        formatter
            .debug_struct("IdentitySecrets")
            .field("signing_seed", &"[redacted]")
            .field("dh_secret", &"[redacted]")
            .field("identity_doc_len", &self.identity_doc.len())
            .field(
                "identity_doc_v2_len",
                &self.identity_doc_v2.as_ref().map(Vec::len),
            )
            .finish()
    }
}

/// Public information about a verified peer.
#[derive(Debug, Record)]
pub struct PeerInfo {
    /// Syna ID as lowercase hexadecimal, used by the server API.
    pub syna_id_hex: String,
    /// Human-readable Syna ID for QR codes and display.
    pub syna_id_human: String,
    /// Display name from the signed identity document.
    pub display_name: String,
    /// Ed25519 signing public key for safety-number verification.
    pub signing_public: Vec<u8>,
    /// Server-issued avatar identifier, when the profile has an avatar.
    pub avatar_id: Option<Vec<u8>>,
    /// SHA-256 of the exact avatar image bytes, when present.
    pub avatar_hash: Option<Vec<u8>>,
    /// Signed monotonic profile version.
    pub profile_version: u64,
    /// Whether the verified artifact carried ML-DSA-65 composite signatures.
    ///
    /// A client stores this per peer: once true, a later v1 artifact is a
    /// downgrade and must be rejected by passing `require_pq_signatures = true`
    /// on the next verification.
    pub pq_signatures: bool,
    /// Exact verified identity document bytes, for the per-contact pin.
    pub identity_document: Vec<u8>,
}

/// Result of advancing a per-contact identity pin.
#[derive(Debug, Record)]
pub struct IdentityPinResult {
    /// One of `pinned`, `unchanged`, `profile_updated`, `pq_upgraded`,
    /// `identity_changed`, `equivocation`, `rollback`, `different_identity`,
    /// `downgrade`, or `invalid`.
    pub outcome: String,
    /// Whether the new document was adopted (and should replace the pin).
    pub accepted: bool,
    /// The document to keep: the new one when accepted, otherwise the pin.
    pub document: Vec<u8>,
}

/// Routing information extracted from an envelope without decrypting it.
#[derive(Debug, Record)]
pub struct EnvelopeInfo {
    /// Envelope kind: `init`, `ratchet`, `receipt`, `typing`, or `group_invite`.
    pub kind: String,
    /// Sender Syna ID as hex.
    pub sender_id_hex: String,
    /// Recipient Syna ID as hex.
    pub recipient_id_hex: String,
    /// Protocol message ID as hex.
    pub message_id_hex: String,
    /// Session ID as hex, when present.
    pub session_id_hex: Option<String>,
    /// Group ID as hex, when the envelope is a group message.
    pub group_id_hex: Option<String>,
    /// Group epoch, when present.
    pub group_epoch: Option<u64>,
    /// Group membership hash as hex, when present.
    pub membership_hash_hex: Option<String>,
    /// Verified display name for `init` envelopes.
    pub sender_display_name: Option<String>,
    /// Verified Ed25519 signing key for `init` envelopes.
    pub sender_signing_public: Option<Vec<u8>>,
    /// Verified avatar identifier for `init` envelopes.
    pub sender_avatar_id: Option<Vec<u8>>,
    /// Verified avatar SHA-256 for `init` envelopes.
    pub sender_avatar_hash: Option<Vec<u8>>,
    /// Verified profile version for `init` envelopes.
    pub sender_profile_version: Option<u64>,
    /// Whether an `init` envelope consumed a one-time prekey.
    pub uses_one_time_prekey: bool,
    /// Classical one-time prekey id named by an `init`, when present.
    ///
    /// Kotlin looks the private secret up by id; a bundle can carry only one
    /// inline OPK, so the id is the unambiguous selector.
    pub one_time_prekey_id: Option<u32>,
    /// PQ prekey id named by an `init` (signed PQSPK or one-time PQ-OPK).
    ///
    /// The high bit ([`PQ_ONE_TIME_PREKEY_ID_FLAG`]) selects the PQ one-time
    /// pool; a clear bit selects the signed PQ prekey.
    pub pq_prekey_id: Option<u32>,
    /// Envelope crypto suite: 1 classic, 2 PQXDH.
    pub suite: u16,
    /// Whether an `init` is an explicit rekey (authenticated marker, key 9).
    pub rekey: bool,
    /// Whether this envelope used the v2 recipient-wrapped header (MET-13).
    pub header_confidential: bool,
}

/// The pure 1:1 session lifetime policy this build enforces.
#[derive(Clone, Copy, Debug, Record)]
pub struct SessionLifetimePolicyFfi {
    /// Maximum age in milliseconds.
    pub max_age_ms: u64,
    /// Maximum ratchet steps in either direction.
    pub max_messages: u64,
    /// Maximum plaintext bytes in either direction.
    pub max_bytes: u64,
}

/// Per-session lifetime counters.
#[derive(Clone, Copy, Debug, Record)]
pub struct SessionLifetimeFfi {
    /// Unix milliseconds of the accepted SESSION_INIT, or 0 for a legacy state.
    pub established_at_ms: u64,
    /// Ratchet steps in both directions.
    pub messages: u64,
    /// Plaintext bytes in both directions.
    pub bytes: u64,
}

/// An encrypted envelope plus the exact session state that produced it.
///
/// Callers MUST persist `next_state` (or replace their stored session snapshot
/// with it) before sending `envelope`. Retrying after a crash must resend the
/// same envelope bytes, never encrypt the payload again.
#[derive(Clone, Record)]
pub struct PreparedEnvelopeFfi {
    /// Canonical envelope bytes to send.
    pub envelope: Vec<u8>,
    /// Complete session snapshot after this encryption.
    pub next_state: Vec<u8>,
    /// Protocol message ID as hex, read from the inner header before sealing.
    ///
    /// The sender cannot open its own v2 envelope (it is sealed to the
    /// recipient), so the ID must be returned here instead of re-inspecting.
    pub message_id_hex: String,
}

// `next_state` is serialized session state: root key, chains, and skipped
// message keys. Printing it through a derived `Debug` would put key material
// into a log or a crash report, so the field is redacted.
impl std::fmt::Debug for PreparedEnvelopeFfi {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("PreparedEnvelopeFfi")
            .field("envelope_len", &self.envelope.len())
            .field("next_state", &"[redacted]")
            .field("message_id_hex", &self.message_id_hex)
            .finish()
    }
}

/// One signed event in a complete create-to-current group chain.
#[derive(Debug, Clone, Record)]
pub struct GroupChainEventFfi {
    /// Relay-assigned sequence, starting at 1 and contiguous.
    pub event_seq: u64,
    /// Canonical signed group event bytes.
    pub event: Vec<u8>,
    /// Ed25519 signing key claimed for this event.
    pub actor_public: Vec<u8>,
}

/// Generated prekeys and the exact secrets needed to accept initiations.
#[derive(Record)]
pub struct PreKeyMaterial {
    /// Canonical prekey bundle for upload.
    pub bundle: Vec<u8>,
    /// Signed prekey identifier.
    pub signed_prekey_id: u32,
    /// Signed prekey X25519 secret.
    pub signed_prekey_secret: Vec<u8>,
    /// Optional one-time prekey identifier.
    pub one_time_prekey_id: Option<u32>,
    /// Optional one-time prekey X25519 secret.
    pub one_time_prekey_secret: Option<Vec<u8>>,
    /// Canonical public `OneTimePreKey` CBOR for the inline prekey.
    ///
    /// The relay pools one-time prekeys, so the private secret alone is not
    /// enough to know which public key a later claim names. Keeping the exact
    /// public record lets accept verify the same id without re-fetching.
    pub one_time_prekey_public: Option<Vec<u8>>,
}

impl std::fmt::Debug for PreKeyMaterial {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        // Prekey secrets are handed to Kotlin deliberately; they must never
        // appear in a `{:?}` debug dump.
        formatter
            .debug_struct("PreKeyMaterial")
            .field("bundle_len", &self.bundle.len())
            .field("signed_prekey_id", &self.signed_prekey_id)
            .field("signed_prekey_secret", &"[redacted]")
            .field("one_time_prekey_id", &self.one_time_prekey_id)
            .field(
                "one_time_prekey_secret",
                &self.one_time_prekey_secret.as_ref().map(|_| "[redacted]"),
            )
            .finish()
    }
}

/// One PQ one-time prekey's identifier, private seed, and canonical public
/// record.
///
/// The public record is what the relay's additive `pq_one_time_prekeys` batch
/// carries; the seed is the private ML-KEM decapsulation material needed to
/// accept an initiation that claims this id.
#[derive(Record)]
pub struct PqOneTimePreKeyMaterial {
    /// One-time PQ prekey id; [`PQ_ONE_TIME_PREKEY_ID_FLAG`] is set.
    pub id: u32,
    /// 64-byte ML-KEM-768 decapsulation seed.
    pub secret: Vec<u8>,
    /// Canonical public `PqOneTimePreKey` CBOR bytes for upload.
    pub public: Vec<u8>,
}

impl std::fmt::Debug for PqOneTimePreKeyMaterial {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("PqOneTimePreKeyMaterial")
            .field("id", &self.id)
            .field("secret", &"[redacted]")
            .field("public_len", &self.public.len())
            .finish()
    }
}

/// A v2 (PQXDH) prekey bundle plus the secrets needed to accept initiations.
#[derive(Record)]
pub struct PreKeyMaterialV2 {
    /// Canonical v2 prekey bundle for upload.
    pub bundle: Vec<u8>,
    /// Signed classical prekey identifier.
    pub signed_prekey_id: u32,
    /// Signed classical prekey X25519 secret.
    pub signed_prekey_secret: Vec<u8>,
    /// Optional classical one-time prekey identifier.
    pub one_time_prekey_id: Option<u32>,
    /// Optional classical one-time prekey X25519 secret.
    pub one_time_prekey_secret: Option<Vec<u8>>,
    /// Canonical public `OneTimePreKey` CBOR, when the v2 bundle carries one.
    pub one_time_prekey_public: Option<Vec<u8>>,
    /// Signed ML-KEM-768 prekey identifier.
    pub pq_signed_prekey_id: u32,
    /// Signed ML-KEM-768 prekey seed.
    pub pq_signed_prekey_secret: Vec<u8>,
    /// The PQ one-time prekey batch, including the bundle's inline prekey.
    pub pq_one_time_prekeys: Vec<PqOneTimePreKeyMaterial>,
}

impl std::fmt::Debug for PreKeyMaterialV2 {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("PreKeyMaterialV2")
            .field("bundle_len", &self.bundle.len())
            .field("signed_prekey_id", &self.signed_prekey_id)
            .field("signed_prekey_secret", &"[redacted]")
            .field("one_time_prekey_id", &self.one_time_prekey_id)
            .field(
                "one_time_prekey_secret",
                &self.one_time_prekey_secret.as_ref().map(|_| "[redacted]"),
            )
            .field("pq_signed_prekey_id", &self.pq_signed_prekey_id)
            .field("pq_signed_prekey_secret", &"[redacted]")
            .field("pq_one_time_prekeys", &self.pq_one_time_prekeys.len())
            .finish()
    }
}

/// A refilled PQ one-time prekey pool bound to an existing v2 bundle.
#[derive(Record)]
pub struct PqPreKeyRefill {
    /// Canonical v2 bundle with a fresh inline PQ-OPK.
    pub bundle: Vec<u8>,
    /// New PQ one-time prekey material for the additive upload batch.
    pub pq_one_time_prekeys: Vec<PqOneTimePreKeyMaterial>,
}

impl std::fmt::Debug for PqPreKeyRefill {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("PqPreKeyRefill")
            .field("bundle_len", &self.bundle.len())
            .field("pq_one_time_prekeys", &self.pq_one_time_prekeys.len())
            .finish()
    }
}

/// A dual-signed (PQ-04) prekey-update transcript signature.
#[derive(Record)]
pub struct PrekeyUpdateSignatureFfi {
    /// Ed25519 signature over the v2 transcript.
    pub ed25519: Vec<u8>,
    /// ML-DSA-65 signature over the same v2 transcript.
    pub pq: Vec<u8>,
}

/// An encrypted attachment produced by the Rust core.
#[derive(Record)]
pub struct EncryptedBlobFfi {
    /// Random file key.
    pub key: Vec<u8>,
    /// Random nonce prefix.
    pub nonce_prefix: Vec<u8>,
    /// Chunked ciphertext.
    pub ciphertext: Vec<u8>,
    /// SHA-256 of the plaintext.
    pub plaintext_sha256: Vec<u8>,
    /// Plaintext size.
    pub plaintext_size: u64,
    /// Ciphertext size.
    pub ciphertext_size: u64,
}

// The file key and nonce prefix decrypt the attachment; a derived `Debug`
// would leak them into logs or crash dumps.
impl std::fmt::Debug for EncryptedBlobFfi {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("EncryptedBlobFfi")
            .field("key", &"[redacted]")
            .field("nonce_prefix", &"[redacted]")
            .field("ciphertext_len", &self.ciphertext.len())
            .field("plaintext_sha256", &self.plaintext_sha256)
            .field("plaintext_size", &self.plaintext_size)
            .field("ciphertext_size", &self.ciphertext_size)
            .finish()
    }
}

/// One ciphertext chunk emitted or consumed by a streaming session.
#[derive(Debug, Record)]
pub struct BlobChunkFfi {
    /// Zero-based chunk index.
    pub index: u64,
    /// Sealed ciphertext including the AES-GCM tag.
    pub ciphertext: Vec<u8>,
}

/// Completed streaming encryption material.
#[derive(Record)]
pub struct BlobEncryptionFfi {
    /// Random file key.
    pub key: Vec<u8>,
    /// Random 4-byte nonce prefix.
    pub nonce_prefix: Vec<u8>,
    /// SHA-256 of all plaintext bytes fed to the session.
    pub plaintext_sha256: Vec<u8>,
    /// Plaintext size promised at construction.
    pub plaintext_size: u64,
    /// Expected ciphertext size.
    pub ciphertext_size: u64,
    /// A final short chunk that was still buffered, if any.
    pub final_chunk: Option<BlobChunkFfi>,
}

// The file key and nonce prefix decrypt the attachment; a derived `Debug`
// would leak them into logs or crash dumps.
impl std::fmt::Debug for BlobEncryptionFfi {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("BlobEncryptionFfi")
            .field("key", &"[redacted]")
            .field("nonce_prefix", &"[redacted]")
            .field("plaintext_sha256", &self.plaintext_sha256)
            .field("plaintext_size", &self.plaintext_size)
            .field("ciphertext_size", &self.ciphertext_size)
            .field("final_chunk", &self.final_chunk)
            .finish()
    }
}

/// Attachment metadata decoded from an encrypted message body.
#[derive(Record)]
pub struct AttachmentInfo {
    /// Server-issued blob identifier.
    pub blob_id: Vec<u8>,
    /// File key.
    pub key: Vec<u8>,
    /// Nonce prefix.
    pub nonce_prefix: Vec<u8>,
    /// Plaintext size.
    pub plaintext_size: u64,
    /// Ciphertext size.
    pub ciphertext_size: u64,
    /// SHA-256 of the plaintext.
    pub plaintext_sha256: Vec<u8>,
    /// MIME type.
    pub mime: String,
    /// Optional display file name.
    pub file_name: Option<String>,
    /// Optional voice duration in milliseconds.
    pub duration_ms: Option<u64>,
}

// The file key and nonce prefix decrypt the attachment; a derived `Debug`
// would leak them into logs or crash dumps.
impl std::fmt::Debug for AttachmentInfo {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("AttachmentInfo")
            .field("blob_id", &self.blob_id)
            .field("key", &"[redacted]")
            .field("nonce_prefix", &"[redacted]")
            .field("plaintext_size", &self.plaintext_size)
            .field("ciphertext_size", &self.ciphertext_size)
            .field("plaintext_sha256", &self.plaintext_sha256)
            .field("mime", &self.mime)
            .field("file_name", &self.file_name)
            .field("duration_ms", &self.duration_ms)
            .finish()
    }
}

/// Decoded message body.
#[derive(Debug, Record)]
pub struct MessageBodyInfo {
    /// `text`, `image`, `file`, `voice`, `profile`, `reaction`, or `edit`.
    pub kind: String,
    /// Text content.
    pub text: Option<String>,
    /// Attachment metadata for media/file/voice messages.
    pub attachment: Option<AttachmentInfo>,
    /// Signed identity document for profile updates.
    pub profile_doc: Option<Vec<u8>>,
    /// Optional disappearing-message lifetime in milliseconds.
    pub expires_in_ms: Option<u64>,
    /// Optional burn-after-reading lifetime in milliseconds.
    pub burn_after_read_ms: Option<u64>,
    /// Syna ID of the quoted message's author as lowercase hex, when replying.
    pub reply_sender_id_hex: Option<String>,
    /// Short preview of the quoted message, when replying.
    pub reply_preview: Option<String>,
    /// Target message reference for reaction control messages.
    pub reaction_target: Option<String>,
    /// Emoji for reaction control messages.
    pub reaction_emoji: Option<String>,
    /// Target message reference for edit control messages.
    pub edit_target: Option<String>,
    /// Replacement text for edit control messages.
    pub edit_text: Option<String>,
}

/// A group member.
#[derive(Debug, Record)]
pub struct GroupMemberInfo {
    /// Member Syna ID as hex.
    pub syna_id_hex: String,
    /// `owner`, `admin`, or `member`.
    pub role: String,
    /// Join time in Unix milliseconds.
    pub joined_at: u64,
}

/// Verified group membership information.
#[derive(Debug, Record)]
pub struct GroupInfo {
    /// Group ID as hex.
    pub group_id_hex: String,
    /// Group name.
    pub name: String,
    /// Membership epoch.
    pub epoch: u64,
    /// Membership revision.
    pub revision: u64,
    /// Membership hash as hex.
    pub membership_hash_hex: String,
    /// Owner Syna ID as hex, or `None` for the terminal zero-member state
    /// produced when a sole owner leaves.
    pub owner_id_hex: Option<String>,
    /// Members.
    pub members: Vec<GroupMemberInfo>,
    /// Creation time.
    pub created_at: u64,
    /// Last update time.
    pub updated_at: u64,
    /// Group avatar ID as lowercase hex, when present.
    pub avatar_id_hex: Option<String>,
    /// SHA-256 of the exact group avatar bytes as lowercase hex, when present.
    pub avatar_hash_hex: Option<String>,
}

/// A signed group state and the event that produced it.
#[derive(Debug, Record)]
pub struct GroupUpdate {
    /// Canonical signed group state.
    pub state: Vec<u8>,
    /// Canonical signed event.
    pub event: Vec<u8>,
    /// Verified membership information.
    pub info: GroupInfo,
}

/// A verified MET-01 group consistency checkpoint.
///
/// Returned only after the embedded signer matched the authenticated envelope
/// or MLS sender, the checkpoint named the expected group, and its Ed25519
/// signature verified against the signer's identity document.
#[derive(Debug, Record)]
pub struct GroupCheckpointInfo {
    /// Group ID as lowercase hex.
    pub group_id_hex: String,
    /// Membership epoch the signer observed.
    pub epoch: u64,
    /// Membership revision the signer observed.
    pub revision: u64,
    /// Hash of the latest signed membership event as lowercase hex.
    pub event_hash_hex: String,
    /// Verified signer Syna ID as lowercase hex.
    pub signer_id_hex: String,
}

/// Verified metadata for one historical group membership event.
///
/// Returned only after the event's Ed25519 signature, group binding, and the
/// server's actor label have been verified against the signed actor.
#[derive(Debug, Record)]
pub struct GroupEventInfo {
    /// Relay-assigned event sequence, greater than zero.
    pub event_seq: u64,
    /// Group ID as lowercase hex.
    pub group_id_hex: String,
    /// Stable action name: `create`, `add`, `remove`, `leave`, `update_name`,
    /// `update_avatar`, or `transfer_owner`.
    pub action: String,
    /// Verified actor Syna ID as lowercase hex.
    pub actor_id_hex: String,
    /// Target member Syna ID as lowercase hex, for add/remove/leave.
    pub target_id_hex: Option<String>,
    /// `owner`, `admin`, or `member`, for create/add.
    pub role: Option<String>,
    /// Signed group name, for create/update-name; at most 64 Unicode scalars.
    pub name: Option<String>,
    /// Signed event time in Unix milliseconds.
    pub timestamp: u64,
    /// Server receipt time in Unix milliseconds.
    pub created_at: u64,
    /// Previous membership hash as lowercase hex.
    pub previous_hash_hex: String,
    /// Whether an update-avatar event carries an avatar (`false` clears it).
    pub avatar_present: bool,
    /// Membership epoch after the event.
    pub epoch: u64,
    /// Membership revision after the event.
    pub revision: u64,
}

/// Verified server profile metadata.
#[derive(Debug, Record)]
pub struct ServerProfileInfo {
    /// Server ID as lowercase hexadecimal.
    pub server_id_hex: String,
    /// Server display name.
    pub name: String,
    /// Server avatar identifier as lowercase hex, when present.
    pub avatar_id_hex: Option<String>,
    /// SHA-256 of the exact server avatar bytes as lowercase hex, when present.
    pub avatar_hash_hex: Option<String>,
    /// Signed monotonic profile version.
    pub profile_version: u64,
    /// Last update time in Unix milliseconds.
    pub updated_at: u64,
    /// Whether the verified profile carried ML-DSA-65 composite signatures.
    pub pq_signatures: bool,
}

/// A long-term identity held inside Rust.
#[derive(Object)]
pub struct LocalIdentity {
    identity: Identity,
    document: IdentityDoc,
    /// Composite document signed from the same fields, stored alongside v1.
    /// Nothing publishes it until the `pq-signatures` capability is negotiated.
    document_v2: IdentityDoc,
    signing_seed: [u8; 32],
    dh_secret: [u8; 32],
}

/// Builds the matching v1 and v2 identity documents from one set of fields.
fn local_documents(
    identity: &Identity,
    display_name: &str,
    avatar: Option<syna_core::identity::AvatarRef>,
    profile_version: u64,
    created_at: u64,
) -> Result<(IdentityDoc, IdentityDoc), FfiError> {
    let v1 = identity
        .document(display_name, avatar, profile_version, created_at)
        .map_err(|error| FfiError::input(error.to_string()))?;
    let v2 = identity
        .document_v2(display_name, avatar, profile_version, created_at)
        .map_err(|error| FfiError::input(error.to_string()))?;
    Ok((v1, v2))
}

impl Drop for LocalIdentity {
    fn drop(&mut self) {
        self.signing_seed.zeroize();
        self.dh_secret.zeroize();
    }
}

/// Encrypts an attachment for upload.
#[uniffi::export]
pub fn encrypt_blob(mut plaintext: Vec<u8>) -> Result<EncryptedBlobFfi, FfiError> {
    let result = (|| {
        let encrypted =
            blob::encrypt(&plaintext).map_err(|error| FfiError::protocol(error.to_string()))?;
        Ok(EncryptedBlobFfi {
            key: encrypted.key.to_vec(),
            nonce_prefix: encrypted.nonce_prefix.to_vec(),
            ciphertext: encrypted.ciphertext.clone(),
            plaintext_sha256: encrypted.plaintext_sha256.to_vec(),
            plaintext_size: encrypted.plaintext_size,
            ciphertext_size: encrypted.ciphertext.len() as u64,
        })
    })();
    plaintext.zeroize();
    result
}

/// Decrypts and verifies a downloaded attachment.
#[uniffi::export]
pub fn decrypt_blob(
    ciphertext: Vec<u8>,
    key: Vec<u8>,
    nonce_prefix: Vec<u8>,
    plaintext_size: u64,
    expected_sha256: Vec<u8>,
) -> Result<Vec<u8>, FfiError> {
    let key = take_blob_key(key)?;
    let nonce_prefix = fixed_array::<BLOB_NONCE_PREFIX_BYTES>(&nonce_prefix, "blob nonce prefix")?;
    let expected_sha256 = fixed_array::<32>(&expected_sha256, "blob SHA-256")?;
    let plaintext = blob::decrypt(&ciphertext, &key, &nonce_prefix, plaintext_size)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    if crypto::sha256(&plaintext) != expected_sha256 {
        return Err(FfiError::protocol("attachment plaintext hash mismatch"));
    }
    Ok(plaintext)
}

fn take_blob_key(mut bytes: Vec<u8>) -> Result<[u8; BLOB_KEY_BYTES], FfiError> {
    let key = fixed_array::<BLOB_KEY_BYTES>(&bytes, "blob key");
    bytes.zeroize();
    key
}

/// Encrypts one 256 KiB blob chunk (the final chunk may be shorter).
///
/// `plaintext` must be exactly the length implied by `chunk_index` and
/// `plaintext_size`. The wire format matches [`encrypt_blob`].
#[uniffi::export]
pub fn encrypt_blob_chunk(
    key: Vec<u8>,
    nonce_prefix: Vec<u8>,
    chunk_index: u64,
    plaintext_size: u64,
    mut plaintext: Vec<u8>,
) -> Result<Vec<u8>, FfiError> {
    let result = (|| {
        let key = take_blob_key(key)?;
        let nonce_prefix =
            fixed_array::<BLOB_NONCE_PREFIX_BYTES>(&nonce_prefix, "blob nonce prefix")?;
        blob::encrypt_chunk(&key, &nonce_prefix, chunk_index, plaintext_size, &plaintext)
            .map_err(blob_error)
    })();
    plaintext.zeroize();
    result
}

/// Decrypts one independently sealed blob chunk.
///
/// Chunks may be decrypted in any order; `ciphertext` must match the length
/// implied by `chunk_index` and `plaintext_size`.
#[uniffi::export]
pub fn decrypt_blob_chunk(
    key: Vec<u8>,
    nonce_prefix: Vec<u8>,
    chunk_index: u64,
    plaintext_size: u64,
    ciphertext: Vec<u8>,
) -> Result<Vec<u8>, FfiError> {
    let key = take_blob_key(key)?;
    let nonce_prefix = fixed_array::<BLOB_NONCE_PREFIX_BYTES>(&nonce_prefix, "blob nonce prefix")?;
    blob::decrypt_chunk(
        &key,
        &nonce_prefix,
        chunk_index,
        plaintext_size,
        &ciphertext,
    )
    .map_err(blob_error)
}

/// Returns the expected ciphertext size for a plaintext attachment size.
#[uniffi::export]
#[must_use]
pub fn blob_ciphertext_size(plaintext_size: u64) -> u64 {
    blob::ciphertext_size(plaintext_size)
}

/// Returns the number of 256 KiB chunks for a plaintext attachment size.
#[uniffi::export]
#[must_use]
pub fn blob_chunk_count(plaintext_size: u64) -> u64 {
    blob::chunk_count(plaintext_size)
}

/// Incremental blob encryption held inside Rust.
///
/// Feed arbitrary byte slices and write each returned ciphertext chunk in
/// order, then call [`finish`](Self::finish) for the key, nonce prefix, and
/// plaintext digest. Memory stays bounded by one 256 KiB plaintext chunk.
#[derive(Object)]
pub struct BlobEncryptSession {
    inner: Mutex<Option<blob::BlobEncryptor>>,
}

#[uniffi::export]
impl BlobEncryptSession {
    /// Starts a session for a known plaintext size (at most 100 MiB).
    #[uniffi::constructor]
    pub fn new(plaintext_size: u64) -> Result<Arc<Self>, FfiError> {
        let encryptor = blob::BlobEncryptor::new(plaintext_size).map_err(blob_error)?;
        Ok(Arc::new(Self {
            inner: Mutex::new(Some(encryptor)),
        }))
    }

    /// Feeds plaintext and returns every chunk completed by this call.
    pub fn feed(&self, mut data: Vec<u8>) -> Result<Vec<BlobChunkFfi>, FfiError> {
        let result = (|| {
            let mut guard = self
                .inner
                .lock()
                .map_err(|_| FfiError::protocol("blob encrypt session lock poisoned"))?;
            let encryptor = guard
                .as_mut()
                .ok_or_else(|| FfiError::protocol("blob encrypt session is already finished"))?;
            encryptor
                .feed(&data)
                .map(|chunks| {
                    chunks
                        .into_iter()
                        .map(|chunk| BlobChunkFfi {
                            index: chunk.index,
                            ciphertext: chunk.ciphertext,
                        })
                        .collect()
                })
                .map_err(blob_error)
        })();
        data.zeroize();
        result
    }

    /// Finishes the stream and returns the key material and plaintext digest.
    pub fn finish(&self) -> Result<BlobEncryptionFfi, FfiError> {
        let encryptor = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("blob encrypt session lock poisoned"))?
            .take()
            .ok_or_else(|| FfiError::protocol("blob encrypt session is already finished"))?;
        let mut finish = encryptor.finish().map_err(blob_error)?;
        let final_chunk = finish.final_chunk.take().map(|chunk| BlobChunkFfi {
            index: chunk.index,
            ciphertext: chunk.ciphertext,
        });
        Ok(BlobEncryptionFfi {
            key: finish.key.to_vec(),
            nonce_prefix: finish.nonce_prefix.to_vec(),
            plaintext_sha256: finish.plaintext_sha256.to_vec(),
            plaintext_size: finish.plaintext_size,
            ciphertext_size: finish.ciphertext_size(),
            final_chunk,
        })
    }
}

/// Incremental blob decryption held inside Rust.
///
/// Call [`decrypt`](Self::decrypt) for each chunk in order, then
/// [`finish`](Self::finish) to verify the total plaintext size and SHA-256.
#[derive(Object)]
pub struct BlobDecryptSession {
    inner: Mutex<Option<blob::BlobDecryptor>>,
}

#[uniffi::export]
impl BlobDecryptSession {
    /// Starts a session from the descriptor key, nonce prefix, and size.
    #[uniffi::constructor]
    pub fn new(
        key: Vec<u8>,
        nonce_prefix: Vec<u8>,
        plaintext_size: u64,
    ) -> Result<Arc<Self>, FfiError> {
        let key = take_blob_key(key)?;
        let nonce_prefix =
            fixed_array::<BLOB_NONCE_PREFIX_BYTES>(&nonce_prefix, "blob nonce prefix")?;
        let decryptor =
            blob::BlobDecryptor::new(&key, &nonce_prefix, plaintext_size).map_err(blob_error)?;
        Ok(Arc::new(Self {
            inner: Mutex::new(Some(decryptor)),
        }))
    }

    /// Verifies and decrypts the next chunk in order.
    pub fn decrypt(&self, chunk_index: u64, ciphertext: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let mut guard = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("blob decrypt session lock poisoned"))?;
        let decryptor = guard
            .as_mut()
            .ok_or_else(|| FfiError::protocol("blob decrypt session is already finished"))?;
        if decryptor.next_index() != chunk_index {
            return Err(FfiError::input(format!(
                "expected blob chunk {}, got {chunk_index}",
                decryptor.next_index()
            )));
        }
        decryptor.decrypt_next(&ciphertext).map_err(blob_error)
    }

    /// Verifies the stream length and expected plaintext SHA-256.
    pub fn finish(&self, expected_sha256: Vec<u8>) -> Result<(), FfiError> {
        let expected_sha256 = fixed_array::<32>(&expected_sha256, "blob SHA-256")?;
        let decryptor = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("blob decrypt session lock poisoned"))?
            .take()
            .ok_or_else(|| FfiError::protocol("blob decrypt session is already finished"))?;
        decryptor.finish(&expected_sha256).map_err(blob_error)
    }
}

fn blob_error(error: blob::BlobError) -> FfiError {
    FfiError::protocol(error.to_string())
}

/// Encodes a text message body.
#[uniffi::export]
pub fn encode_text_message(
    text: String,
    expires_in_ms: Option<u64>,
    burn_after_read_ms: Option<u64>,
    reply_sender_id_hex: Option<String>,
    reply_preview: Option<String>,
) -> Result<Vec<u8>, FfiError> {
    let reply = parse_reply(reply_sender_id_hex, reply_preview)?;
    MessageBody::text(&text)
        .map_err(|error| FfiError::input(error.to_string()))?
        .with_expiry(expires_in_ms)
        .map_err(|error| FfiError::input(error.to_string()))?
        .with_burn_after_read(burn_after_read_ms)
        .map_err(|error| FfiError::input(error.to_string()))?
        .with_reply(reply)
        .map_err(|error| FfiError::input(error.to_string()))?
        .to_bytes()
        .map_err(|error| FfiError::protocol(error.to_string()))
}

/// Encodes a signed profile update.
#[uniffi::export]
pub fn encode_profile_update(identity_doc: Vec<u8>) -> Result<Vec<u8>, FfiError> {
    MessageBody::profile(identity_doc)
        .map_err(|error| FfiError::input(error.to_string()))?
        .to_bytes()
        .map_err(|error| FfiError::protocol(error.to_string()))
}

/// Encodes an encrypted emoji reaction control body.
///
/// `target` is the stable message reference (`protocolId` for 1:1 chats and
/// `mls:<groupIdHex>:<seq>` for MLS groups). `emoji` must be one of the
/// protocol allow-list values.
#[uniffi::export]
pub fn encode_reaction_message(target: String, emoji: String) -> Result<Vec<u8>, FfiError> {
    MessageBody::reaction(&target, &emoji)
        .map_err(|error| FfiError::input(error.to_string()))?
        .to_bytes()
        .map_err(|error| FfiError::protocol(error.to_string()))
}

/// Encodes an encrypted text-edit control body.
///
/// `target` is the stable message reference (`protocolId` for 1:1 chats and
/// `mls:<groupIdHex>:<seq>` for MLS groups). `text` is the replacement text and
/// uses the normal text-body limits (8,000 Unicode scalars / 16,000 UTF-8
/// bytes). The body never carries attachments, replies, expiry, or burn fields.
#[uniffi::export]
pub fn encode_edit_message(target: String, text: String) -> Result<Vec<u8>, FfiError> {
    MessageBody::edit(&target, &text)
        .map_err(|error| FfiError::input(error.to_string()))?
        .to_bytes()
        .map_err(|error| FfiError::protocol(error.to_string()))
}

/// Reports the kind of a canonical message body without validating its fields.
///
/// Returns `None` for legacy raw text or non-CBOR input. A canonical body whose
/// kind or version is newer than this build returns a stable name (or
/// `"unknown"`), which lets receivers drop an unsupported control body instead
/// of displaying its bytes as text.
#[uniffi::export]
pub fn message_body_kind(bytes: Vec<u8>) -> Option<String> {
    let bytes = Zeroizing::new(bytes);
    let value = syna_core::cbor::decode(&bytes).ok()?;
    let kind = syna_core::cbor::require_uint(&value, 2).ok()?;
    Some(
        MessageKind::from_u64(kind)
            .map(|kind| kind.as_str().to_owned())
            .unwrap_or_else(|_| "unknown".to_owned()),
    )
}

/// Encodes an attachment message body.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn encode_attachment_message(
    kind: String,
    blob_id: Vec<u8>,
    key: Vec<u8>,
    nonce_prefix: Vec<u8>,
    plaintext_size: u64,
    ciphertext_size: u64,
    plaintext_sha256: Vec<u8>,
    mime: String,
    file_name: Option<String>,
    duration_ms: Option<u64>,
    expires_in_ms: Option<u64>,
    burn_after_read_ms: Option<u64>,
    reply_sender_id_hex: Option<String>,
    reply_preview: Option<String>,
) -> Result<Vec<u8>, FfiError> {
    let kind = MessageKind::parse(&kind).map_err(|error| FfiError::input(error.to_string()))?;
    let reply = parse_reply(reply_sender_id_hex, reply_preview)?;
    let key = Zeroizing::new(key);
    let attachment = AttachmentDescriptor {
        blob_id: fixed_array::<16>(&blob_id, "blob ID")?,
        key: fixed_array::<BLOB_KEY_BYTES>(&key, "blob key")?,
        nonce_prefix: fixed_array::<BLOB_NONCE_PREFIX_BYTES>(&nonce_prefix, "blob nonce prefix")?,
        plaintext_size,
        ciphertext_size,
        plaintext_sha256: fixed_array::<32>(&plaintext_sha256, "blob SHA-256")?,
        mime,
        file_name,
        duration_ms,
    };
    MessageBody::attachment(kind, attachment)
        .map_err(|error| FfiError::input(error.to_string()))?
        .with_expiry(expires_in_ms)
        .map_err(|error| FfiError::input(error.to_string()))?
        .with_burn_after_read(burn_after_read_ms)
        .map_err(|error| FfiError::input(error.to_string()))?
        .with_reply(reply)
        .map_err(|error| FfiError::input(error.to_string()))?
        .to_bytes()
        .map_err(|error| FfiError::protocol(error.to_string()))
}

/// Decodes a message body without a sender binding. Returns a protocol error
/// for legacy raw text.
///
/// Profile updates (`kind = "profile"`) carry a self-signed identity document
/// and MUST be decoded with [`decode_message_body_for_sender`] so the document
/// is bound to the authenticated envelope sender.
#[uniffi::export]
pub fn decode_message_body(bytes: Vec<u8>) -> Result<MessageBodyInfo, FfiError> {
    let bytes = Zeroizing::new(bytes);
    let body =
        MessageBody::from_bytes(&bytes).map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(message_body_info(body))
}

/// Decodes a message body and binds a profile update to its authenticated
/// sender.
///
/// `expected_sender_id_hex` must be the MLS-authenticated or envelope-
/// authenticated sender, never relay metadata. An embedded profile document
/// for any other identity is rejected with a protocol error.
#[uniffi::export]
pub fn decode_message_body_for_sender(
    bytes: Vec<u8>,
    expected_sender_id_hex: String,
) -> Result<MessageBodyInfo, FfiError> {
    let sender = parse_syna_id(&expected_sender_id_hex)?;
    let bytes = Zeroizing::new(bytes);
    let body = MessageBody::from_bytes_for_sender(&bytes, sender)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(message_body_info(body))
}

fn message_body_info(body: MessageBody) -> MessageBodyInfo {
    let attachment = body.attachment.as_ref().map(|attachment| AttachmentInfo {
        blob_id: attachment.blob_id.to_vec(),
        key: attachment.key.to_vec(),
        nonce_prefix: attachment.nonce_prefix.to_vec(),
        plaintext_size: attachment.plaintext_size,
        ciphertext_size: attachment.ciphertext_size,
        plaintext_sha256: attachment.plaintext_sha256.to_vec(),
        mime: attachment.mime.clone(),
        file_name: attachment.file_name.clone(),
        duration_ms: attachment.duration_ms,
    });
    MessageBodyInfo {
        kind: body.kind.as_str().to_owned(),
        text: body.text,
        attachment,
        profile_doc: body.profile,
        expires_in_ms: body.expires_in_ms,
        burn_after_read_ms: body.burn_after_read_ms,
        reply_sender_id_hex: body.reply.as_ref().map(|reply| hex(&reply.sender)),
        reply_preview: body.reply.map(|reply| reply.preview),
        reaction_target: body.reaction_target,
        reaction_emoji: body.reaction_emoji,
        edit_target: body.edit_target,
        edit_text: body.edit_text,
    }
}

/// Creates a new group owned by this identity.
#[uniffi::export]
pub fn create_group(
    identity: Arc<LocalIdentity>,
    name: String,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let group_id = GroupId::generate().map_err(|error| FfiError::crypto(error.to_string()))?;
    let mut event = GroupEvent::create(group_id, name, identity.identity.syna_id(), now_ms)
        .map_err(|error| FfiError::input(error.to_string()))?;
    event
        .sign(&identity.identity)
        .map_err(|error| FfiError::crypto(error.to_string()))?;
    let membership = GroupMembership::from_create(&event)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let state = membership
        .sign(&identity.identity)
        .map_err(|error| FfiError::crypto(error.to_string()))?;
    group_update(&state, &event)
}

/// Adds an ordinary member to a group. Owner or admin only; an admin may not
/// add another admin.
#[uniffi::export]
pub fn add_group_member(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    member_syna_id_hex: String,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let (previous, role) = parse_managed_group_state(&identity, &state_bytes)?;
    let current = &previous.membership;
    let member = parse_syna_id(&member_syna_id_hex)?;
    let hash = current
        .membership_hash()
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let mut event = GroupEvent::add(
        current.group_id,
        current.epoch.saturating_add(1),
        current.revision.saturating_add(1),
        identity.identity.syna_id(),
        member,
        GroupRole::Member,
        hash,
        now_ms,
    )
    .map_err(|error| FfiError::input(error.to_string()))?;
    event
        .sign(&identity.identity)
        .map_err(|error| FfiError::crypto(error.to_string()))?;
    let updated = current
        .apply_event(&event)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let state = sign_management_successor(&updated, role, &identity.identity, &event)?;
    group_update(&state, &event)
}

/// Removes a member from a group. Owner or admin only; an admin may remove
/// only an ordinary member and never the owner or another admin.
#[uniffi::export]
pub fn remove_group_member(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    member_syna_id_hex: String,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let (previous, role) = parse_managed_group_state(&identity, &state_bytes)?;
    let current = &previous.membership;
    let member = parse_syna_id(&member_syna_id_hex)?;
    let hash = current
        .membership_hash()
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let mut event = GroupEvent::remove(
        current.group_id,
        current.epoch.saturating_add(1),
        current.revision.saturating_add(1),
        identity.identity.syna_id(),
        member,
        hash,
        now_ms,
    )
    .map_err(|error| FfiError::input(error.to_string()))?;
    event
        .sign(&identity.identity)
        .map_err(|error| FfiError::crypto(error.to_string()))?;
    let updated = current
        .apply_event(&event)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let state = sign_management_successor(&updated, role, &identity.identity, &event)?;
    group_update(&state, &event)
}

/// Promotes or demotes a current member. Owner only.
///
/// `role` is `admin` or `member`; ownership moves only through
/// [`transfer_group_owner`]. The owner signs both the role-change event and the
/// ordinary owner-signed successor state.
#[uniffi::export]
pub fn set_group_member_role(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    member_syna_id_hex: String,
    role: String,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let member = parse_syna_id(&member_syna_id_hex)?;
    let role = match role.trim().to_ascii_lowercase().as_str() {
        "admin" => GroupRole::Admin,
        "member" => GroupRole::Member,
        _ => return Err(FfiError::input("role must be admin or member")),
    };
    let update = syna_core::group::set_group_member_role(
        &identity.identity,
        &state_bytes,
        member,
        role,
        now_ms,
    )
    .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_update(&update.state, &update.event)
}

/// Transfers group ownership to another current member. Owner only.
///
/// The outgoing owner signs both the `transfer_owner` event and the successor
/// state, in which the target is owner and the caller is admin. Clients verify
/// the result with [`verify_group_transfer_update`]. The caller must be the
/// current owner and `state_bytes` must be signed by the caller; after a
/// transfer, the new owner re-signs the trusted successor state with
/// [`repair_owned_group_state`] before performing further owner actions.
#[uniffi::export]
pub fn transfer_group_owner(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    target_syna_id_hex: String,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let target = parse_syna_id(&target_syna_id_hex)?;
    let update =
        syna_core::group::transfer_group_owner(&identity.identity, &state_bytes, target, now_ms)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_update(&update.state, &update.event)
}

/// Leaves a group as the local identity. Owners may leave only when alone.
#[uniffi::export]
pub fn leave_group(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let update = syna_core::group::leave_group(&identity.identity, &state_bytes, now_ms)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_update(&update.state, &update.event)
}

/// Re-signs a verified successor group state with the new owner's key.
///
/// This never re-signs relay-supplied state on its own. The caller must supply
/// the locally trusted predecessor state, the successor returned by the relay,
/// the signed leave/transfer event, and the public keys that authenticate the
/// predecessor owner and the transition signer. The transition must prove
/// `successor == previous + event`; the local identity must be the successor's
/// owner. Only then is the membership re-signed with a no-op name event.
#[uniffi::export]
pub fn repair_owned_group_state(
    identity: Arc<LocalIdentity>,
    previous_state: Vec<u8>,
    state: Vec<u8>,
    event: Vec<u8>,
    previous_owner_public: Vec<u8>,
    transition_signer_public: Vec<u8>,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let previous_owner_public =
        fixed_array::<32>(&previous_owner_public, "previous owner signing key")?;
    let transition_signer_public =
        fixed_array::<32>(&transition_signer_public, "transition signer public key")?;
    let update = syna_core::group::repair_owned_group_state_verified(
        &identity.identity,
        &previous_state,
        &state,
        &event,
        &previous_owner_public,
        &transition_signer_public,
        now_ms,
    )
    .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_update(&update.state, &update.event)
}

/// Renames a group. Owner or admin only.
#[uniffi::export]
pub fn rename_group(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    name: String,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let (previous, role) = parse_managed_group_state(&identity, &state_bytes)?;
    let current = &previous.membership;
    let hash = current
        .membership_hash()
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let mut event = GroupEvent::update_name(
        current.group_id,
        current.epoch,
        current.revision.saturating_add(1),
        identity.identity.syna_id(),
        name,
        hash,
        now_ms,
    )
    .map_err(|error| FfiError::input(error.to_string()))?;
    event
        .sign(&identity.identity)
        .map_err(|error| FfiError::crypto(error.to_string()))?;
    let updated = current
        .apply_event(&event)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let state = sign_management_successor(&updated, role, &identity.identity, &event)?;
    group_update(&state, &event)
}

/// Sets or replaces the group avatar reference. Owner or admin only.
#[uniffi::export]
pub fn update_group_avatar(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    avatar_id_hex: String,
    avatar_hash_hex: String,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let id = fixed_array::<16>(&decode_hex(&avatar_id_hex)?, "avatar ID")?;
    let hash = fixed_array::<32>(&decode_hex(&avatar_hash_hex)?, "avatar hash")?;
    if hash == [0_u8; 32] {
        return Err(FfiError::input("avatar hash must not be all zero"));
    }
    apply_group_avatar_update(identity, state_bytes, Some(AvatarRef { id, hash }), now_ms)
}

/// Clears the group avatar reference. Owner or admin only.
#[uniffi::export]
pub fn clear_group_avatar(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    apply_group_avatar_update(identity, state_bytes, None, now_ms)
}

fn apply_group_avatar_update(
    identity: Arc<LocalIdentity>,
    state_bytes: Vec<u8>,
    avatar: Option<AvatarRef>,
    now_ms: u64,
) -> Result<GroupUpdate, FfiError> {
    let (previous, role) = parse_managed_group_state(&identity, &state_bytes)?;
    let current = &previous.membership;
    let previous_hash = current
        .membership_hash()
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let mut event = GroupEvent::update_avatar(
        current.group_id,
        current.epoch,
        current.revision.saturating_add(1),
        identity.identity.syna_id(),
        avatar,
        previous_hash,
        now_ms,
    )
    .map_err(|error| FfiError::input(error.to_string()))?;
    event
        .sign(&identity.identity)
        .map_err(|error| FfiError::crypto(error.to_string()))?;
    let updated = current
        .apply_event(&event)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let state = sign_management_successor(&updated, role, &identity.identity, &event)?;
    group_update(&state, &event)
}

/// Returns the owner Syna ID encoded in a structurally valid group state.
///
/// This does not verify the state signature; callers use it only to locate the
/// owner's prekey bundle before calling [`verify_group_state`].
#[uniffi::export]
pub fn group_state_owner_id(state_bytes: Vec<u8>) -> Result<String, FfiError> {
    let state = SignedGroupState::from_bytes(&state_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let owner = state
        .membership
        .owner()
        .ok_or_else(|| FfiError::protocol("group has no owner"))?;
    Ok(owner.syna_id.to_hex())
}

/// Verifies a signed group state with the owner's signing public key.
#[uniffi::export]
pub fn verify_group_state(
    state_bytes: Vec<u8>,
    owner_signing_public: Vec<u8>,
) -> Result<GroupInfo, FfiError> {
    let owner_public = fixed_array::<32>(&owner_signing_public, "owner signing key")?;
    let state = SignedGroupState::from_bytes(&state_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    state
        .verify(&owner_public)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_info(&state.membership)
}

/// Returns the domain-separated hash of a signed group event (MET-01).
///
/// The relay publishes this hash as `latest_event_hash`; a client compares it
/// with the event it actually holds. A mismatch means the relay served two
/// different histories and the group must be treated as forked.
#[uniffi::export]
pub fn group_event_hash(event_bytes: Vec<u8>) -> Result<String, FfiError> {
    let event = GroupEvent::from_bytes(&event_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let hash = event
        .event_hash()
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(hex(&hash))
}

/// Encodes a signed MET-01 group consistency checkpoint control body.
///
/// The checkpoint is scoped to `group_id_hex` and signed by `identity`. The
/// returned bytes are a canonical [`MessageBody`] of kind `checkpoint`; send
/// them through the normal encrypted group channel so the relay learns nothing
/// new. Receivers verify them with [`verify_group_checkpoint`].
#[uniffi::export]
pub fn encode_group_checkpoint(
    identity: Arc<LocalIdentity>,
    group_id_hex: String,
    epoch: u64,
    revision: u64,
    event_hash_hex: String,
) -> Result<Vec<u8>, FfiError> {
    let group_id = parse_group_id(&group_id_hex)?;
    let event_hash = fixed_array::<32>(&decode_hex(&event_hash_hex)?, "event hash")?;
    let checkpoint = GroupCheckpoint::new(group_id, epoch, revision, event_hash);
    MessageBody::checkpoint(&checkpoint, &identity.identity)
        .map_err(|error| FfiError::protocol(error.to_string()))?
        .to_bytes()
        .map_err(|error| FfiError::protocol(error.to_string()))
}

/// Verifies a MET-01 group consistency checkpoint control body.
///
/// `expected_sender_id_hex` must be the authenticated envelope or MLS sender,
/// never relay metadata. `signing_public` must be the Ed25519 identity key
/// resolved from that sender's verified identity document or prekey bundle.
/// The signer binding and signature are checked before any value is returned;
/// the caller compares the returned group ID with the local group, so a
/// checkpoint for another group is a divergence, not a crash.
#[uniffi::export]
pub fn verify_group_checkpoint(
    body_bytes: Vec<u8>,
    expected_sender_id_hex: String,
    signing_public: Vec<u8>,
) -> Result<GroupCheckpointInfo, FfiError> {
    let sender = parse_syna_id(&expected_sender_id_hex)?;
    let public = fixed_array::<32>(&signing_public, "checkpoint signer public key")?;
    let body = MessageBody::from_bytes_for_sender(&body_bytes, sender)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let checkpoint = body
        .verify_checkpoint(sender, &public)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(GroupCheckpointInfo {
        group_id_hex: checkpoint.group_id.to_hex(),
        epoch: checkpoint.epoch,
        revision: checkpoint.revision,
        event_hash_hex: hex(&checkpoint.event_hash),
        signer_id_hex: sender.to_hex(),
    })
}

/// Verifies one historical signed group event from the relay event history.
///
/// The event must be canonical CBOR, belong to `group_id_hex`, carry the same
/// actor that the relay labels it with, and verify against
/// `event_actor_public`. This is metadata only; no plaintext is involved.
#[uniffi::export]
pub fn decode_group_event_info(
    event_seq: u64,
    created_at: u64,
    event: Vec<u8>,
    group_id_hex: String,
    event_actor: String,
    event_actor_public: Vec<u8>,
) -> Result<GroupEventInfo, FfiError> {
    let group_id = parse_group_id(&group_id_hex)?;
    let actor = parse_syna_id(&event_actor)?;
    let actor_public = fixed_array::<32>(&event_actor_public, "event actor public key")?;
    let info = CoreGroupEventInfo::verify(event_seq, group_id, &event, actor, &actor_public)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(GroupEventInfo {
        event_seq: info.event_seq,
        group_id_hex: info.group_id.to_hex(),
        action: info.action.as_str().to_owned(),
        actor_id_hex: info.actor.to_hex(),
        target_id_hex: info.member.map(|member| member.to_hex()),
        role: info.role.map(|role| role.as_str().to_owned()),
        name: info.name,
        timestamp: info.timestamp,
        created_at,
        previous_hash_hex: hex(&info.previous_hash),
        avatar_present: info.has_avatar,
        epoch: info.epoch,
        revision: info.revision,
    })
}

/// Verifies an ownership-transfer update against the preceding signed state.
///
/// `previous_owner_public` is the outgoing owner's Ed25519 signing key. Both
/// the transfer event and the successor state must be signed by that key, the
/// event must move the group from `previous_state` to exactly `state`, and the
/// successor must name the target as owner and the outgoing owner as admin.
#[uniffi::export]
pub fn verify_group_transfer_update(
    previous_state: Vec<u8>,
    state: Vec<u8>,
    event: Vec<u8>,
    previous_owner_public: Vec<u8>,
) -> Result<GroupInfo, FfiError> {
    let previous = SignedGroupState::from_bytes(&previous_state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let state = SignedGroupState::from_bytes(&state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let event =
        GroupEvent::from_bytes(&event).map_err(|error| FfiError::protocol(error.to_string()))?;
    let previous_owner_public =
        fixed_array::<32>(&previous_owner_public, "previous owner signing key")?;
    if SynaId::from_public_key(&previous_owner_public) != event.actor {
        return Err(FfiError::protocol(
            "previous owner signing key does not match transfer event actor",
        ));
    }
    let update = syna_core::group::GroupUpdate { state, event };
    update
        .verify_transfer(&previous, &previous_owner_public)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_info(&update.state.membership)
}

/// Verifies an admin-signed group update against the preceding signed state.
///
/// `admin_public` is the signing admin's Ed25519 key. Both the event and the
/// successor state must be signed by that key, the actor must be an admin in
/// `previous_state`, the successor must keep the same owner, and the event must
/// move the group to exactly `state`. Admin policy limits are enforced during
/// event application.
#[uniffi::export]
pub fn verify_group_admin_update(
    previous_state: Vec<u8>,
    state: Vec<u8>,
    event: Vec<u8>,
    admin_public: Vec<u8>,
) -> Result<GroupInfo, FfiError> {
    let previous = SignedGroupState::from_bytes(&previous_state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let state = SignedGroupState::from_bytes(&state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let event =
        GroupEvent::from_bytes(&event).map_err(|error| FfiError::protocol(error.to_string()))?;
    let admin_public = fixed_array::<32>(&admin_public, "admin signing key")?;
    if SynaId::from_public_key(&admin_public) != event.actor {
        return Err(FfiError::protocol(
            "admin signing key does not match the group event actor",
        ));
    }
    let update = syna_core::group::GroupUpdate { state, event };
    update
        .verify_admin(&previous, &admin_public)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_info(&update.state.membership)
}

/// Verifies an admin-signed state with caller-known owner and member bindings.
///
/// This is not a new-group bootstrap API. It checks the event and state
/// signatures against the same admin key, the delegated action set, the
/// signer's admin role, the event's group/epoch/revision binding, and that the
/// event matches the successor state: an added target is present with the
/// event role and join time, a removed target is absent, and a rename/avatar
/// change matches.
///
/// `expected_owner_id_hex` is REQUIRED and must be the authenticated group
/// owner the caller already trusts (for example from a signed create event or
/// a verified invite). `local_syna_id_hex` is the caller's own Syna ID; when
/// supplied, an `add` event must name it as the target.
///
/// This form still cannot authenticate the rest of the roster. New-group
/// bootstrap MUST use [`verify_group_bootstrap_chain`] with the complete
/// create-to-current event chain.
#[uniffi::export(default(local_syna_id_hex = None))]
pub fn verify_group_admin_state(
    state: Vec<u8>,
    event: Vec<u8>,
    admin_public: Vec<u8>,
    expected_owner_id_hex: String,
    local_syna_id_hex: Option<String>,
) -> Result<GroupInfo, FfiError> {
    let state = SignedGroupState::from_bytes(&state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let event =
        GroupEvent::from_bytes(&event).map_err(|error| FfiError::protocol(error.to_string()))?;
    let admin_public = fixed_array::<32>(&admin_public, "admin signing key")?;
    if SynaId::from_public_key(&admin_public) != event.actor {
        return Err(FfiError::protocol(
            "admin signing key does not match the group event actor",
        ));
    }
    let expected_owner = parse_syna_id(&expected_owner_id_hex)?;
    let local_member = local_syna_id_hex
        .as_deref()
        .map(parse_syna_id)
        .transpose()?;
    let update = syna_core::group::GroupUpdate { state, event };
    update
        .verify_admin_state_with_context(&admin_public, expected_owner, local_member)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_info(&update.state.membership)
}

/// Verifies a complete create-to-current signed group event chain and its
/// current signed state.
///
/// This is the only accepted new-group bootstrap path. `expected_owner_id_hex`
/// and `expected_owner_public` must come from an authenticated source (for
/// example a verified prekey bundle for the owner named by a full invite link)
/// and must be the owner that signed the `create` event. If ownership was
/// transferred after creation and the caller only knows the current owner, the
/// chain has no trusted anchor and fails closed. The first event must be the
/// owner-signed `create` event, every event sequence must be contiguous from
/// 1, every signature must bind to the event actor, every transition must
/// apply cleanly, and the final state must equal the state produced by the
/// chain and carry a valid successor signature.
///
/// A relay that omits, reorders, replays, or prunes any event fails closed.
#[uniffi::export]
pub fn verify_group_bootstrap_chain(
    group_id_hex: String,
    expected_owner_id_hex: String,
    expected_owner_public: Vec<u8>,
    events: Vec<GroupChainEventFfi>,
    state: Vec<u8>,
) -> Result<GroupInfo, FfiError> {
    let group_id = parse_group_id(&group_id_hex)?;
    let expected_owner = parse_syna_id(&expected_owner_id_hex)?;
    let expected_owner_public =
        fixed_array::<32>(&expected_owner_public, "expected owner signing key")?;
    let mut chain = Vec::with_capacity(events.len());
    for event in events {
        chain.push(syna_core::group::GroupChainEvent {
            event_seq: event.event_seq,
            event_bytes: event.event,
            actor_public: fixed_array::<32>(&event.actor_public, "event actor public key")?,
        });
    }
    let membership = syna_core::group::verify_group_state_chain(
        group_id,
        expected_owner,
        &expected_owner_public,
        &chain,
        &state,
    )
    .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_info(&membership)
}

/// Verifies a group's complete signed membership-event history against the
/// locally trusted current signed state.
///
/// Use this before storing or rendering relay-supplied event history. The
/// first event must be the signed `create` event, relay sequences must be
/// contiguous from 1, every event signature must bind to its actor key, every
/// `previous_hash`/epoch/revision transition must apply cleanly, and `state`
/// must be the signed current state whose membership exactly matches the chain.
/// The terminal zero-member state after a sole owner's leave is accepted and
/// reports no owner. Replayed, reordered, missing, or tampered events and a
/// forged or stale final state fail closed.
#[uniffi::export]
pub fn verify_group_event_chain(
    group_id_hex: String,
    events: Vec<GroupChainEventFfi>,
    state: Vec<u8>,
) -> Result<GroupInfo, FfiError> {
    let group_id = parse_group_id(&group_id_hex)?;
    let mut chain = Vec::with_capacity(events.len());
    for event in events {
        chain.push(syna_core::group::GroupChainEvent {
            event_seq: event.event_seq,
            event_bytes: event.event,
            actor_public: fixed_array::<32>(&event.actor_public, "event actor public key")?,
        });
    }
    let membership = verify_core_group_event_chain(group_id, &chain, &state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_info(&membership)
}

/// Verifies a member-initiated leave update against the preceding signed state.
///
/// `actor_public` is the leaving member's Ed25519 signing key. Both the leave
/// event and the successor state must be signed by that key, and applying the
/// event to `previous_state` must yield exactly `state`.
#[uniffi::export]
pub fn verify_group_leave_update(
    previous_state: Vec<u8>,
    state: Vec<u8>,
    event: Vec<u8>,
    actor_public: Vec<u8>,
) -> Result<GroupInfo, FfiError> {
    let previous = SignedGroupState::from_bytes(&previous_state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let state = SignedGroupState::from_bytes(&state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let event =
        GroupEvent::from_bytes(&event).map_err(|error| FfiError::protocol(error.to_string()))?;
    let actor_public = fixed_array::<32>(&actor_public, "actor signing key")?;
    if SynaId::from_public_key(&actor_public) != event.actor {
        return Err(FfiError::protocol(
            "actor signing key does not match leave event actor",
        ));
    }
    let update = syna_core::group::GroupUpdate { state, event };
    update
        .verify_leave(&previous, &actor_public)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    group_info(&update.state.membership)
}

/// Creates a fresh identity and self-signed identity document.
#[uniffi::export]
pub fn create_local_identity(
    display_name: String,
    now_ms: u64,
) -> Result<Arc<LocalIdentity>, FfiError> {
    let signing_seed =
        crypto::random_bytes::<32>().map_err(|error| FfiError::crypto(error.to_string()))?;
    let dh_secret =
        crypto::random_bytes::<32>().map_err(|error| FfiError::crypto(error.to_string()))?;
    let identity = Identity::from_secrets(signing_seed, dh_secret);
    let (document, document_v2) = local_documents(&identity, &display_name, None, 0, now_ms)?;
    Ok(Arc::new(LocalIdentity {
        identity,
        document,
        document_v2,
        signing_seed,
        dh_secret,
    }))
}

/// Restores an identity from the encrypted local store.
#[uniffi::export]
pub fn restore_local_identity(
    signing_seed: Vec<u8>,
    dh_secret: Vec<u8>,
    identity_doc: Vec<u8>,
    identity_doc_v2: Option<Vec<u8>>,
) -> Result<Arc<LocalIdentity>, FfiError> {
    let signing_seed = take_fixed_secret(signing_seed, "signing seed")?;
    let dh_secret = take_fixed_secret(dh_secret, "DH secret")?;
    let identity = Identity::from_secrets(*signing_seed, *dh_secret);
    let document = IdentityDoc::from_bytes(&identity_doc)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    document
        .verify()
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    if document.version != IDENTITY_DOC_VERSION
        || document.signing_public != identity.signing_public()
        || document.dh_public != identity.dh_public()
    {
        return Err(FfiError::protocol(
            "identity document does not match stored secrets",
        ));
    }
    // The v2 document is optional so a store written before PQ-04 still
    // restores; when present it must verify and name the same identity fields.
    let document_v2 = match identity_doc_v2 {
        Some(bytes) if !bytes.is_empty() => {
            let v2 = IdentityDoc::from_bytes(&bytes)
                .map_err(|error| FfiError::protocol(error.to_string()))?;
            v2.verify()
                .map_err(|error| FfiError::protocol(error.to_string()))?;
            if !v2.is_v2()
                || v2.signing_public != document.signing_public
                || v2.dh_public != document.dh_public
                || v2.display_name != document.display_name
                || v2.profile_version != document.profile_version
            {
                return Err(FfiError::protocol(
                    "v2 identity document does not match the stored v1 document",
                ));
            }
            v2
        }
        _ => {
            local_documents(
                &identity,
                &document.display_name,
                document.avatar,
                document.profile_version,
                document.created_at,
            )?
            .1
        }
    };
    Ok(Arc::new(LocalIdentity {
        identity,
        document,
        document_v2,
        signing_seed: *signing_seed,
        dh_secret: *dh_secret,
    }))
}

/// Returns the sticky verification state the caller asked for.
fn pq_policy_state(require_pq_signatures: bool) -> PqSignatureState {
    if require_pq_signatures {
        PqSignatureState::required()
    } else {
        PqSignatureState::compatibility()
    }
}

fn peer_info(bundle: &PreKeyBundle, document: &IdentityDoc) -> PeerInfo {
    PeerInfo {
        syna_id_hex: bundle.syna_id.to_hex(),
        syna_id_human: bundle.syna_id.to_human(),
        display_name: document.display_name.clone(),
        signing_public: document.signing_public.to_vec(),
        avatar_id: document.avatar.map(|avatar| avatar.id.to_vec()),
        avatar_hash: document.avatar.map(|avatar| avatar.hash.to_vec()),
        profile_version: document.profile_version,
        pq_signatures: document.is_v2(),
        identity_document: bundle.identity_doc.clone(),
    }
}

/// Verifies and describes a prekey bundle returned by the server.
#[uniffi::export]
pub fn verify_prekey_bundle(
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    now_ms: u64,
) -> Result<PeerInfo, FfiError> {
    verify_prekey_bundle_with_policy(bundle_bytes, server_id_hex, now_ms, false)
}

/// Verifies a prekey bundle with PQ-04 dual signatures.
///
/// `require_pq_signatures` is the sticky per-peer state: `false` accepts v1 and
/// promotes a v2 bundle, `true` rejects any v1 document, prekey, or PQ prekey
/// as a downgrade. Both signatures are always verified when the bundle is v2;
/// Kotlin never implements this check itself.
#[uniffi::export]
pub fn verify_prekey_bundle_v2(
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    now_ms: u64,
    require_pq_signatures: bool,
) -> Result<PeerInfo, FfiError> {
    verify_prekey_bundle_with_policy(bundle_bytes, server_id_hex, now_ms, require_pq_signatures)
}

fn verify_prekey_bundle_with_policy(
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    now_ms: u64,
    require_pq_signatures: bool,
) -> Result<PeerInfo, FfiError> {
    let server_id = parse_server_id(&server_id_hex)?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let (document, _) = bundle
        .verify_with_state(&server_id, now_ms, pq_policy_state(require_pq_signatures))
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(peer_info(&bundle, &document))
}

/// Accepts either a human Syna ID or a 32-character server ID and returns hex.
#[uniffi::export]
pub fn normalize_syna_id(input: String) -> Result<String, FfiError> {
    if let Ok(id) = SynaId::from_hex(input.trim()) {
        return Ok(id.to_hex());
    }
    SynaId::from_human(input.trim())
        .map(|id| id.to_hex())
        .map_err(|_| FfiError::input("invalid Syna ID"))
}

/// Returns the human form of a hex Syna ID.
#[uniffi::export]
pub fn syna_id_human(syna_id_hex: String) -> Result<String, FfiError> {
    Ok(parse_syna_id(&syna_id_hex)?.to_human())
}

/// Verifies and describes a signed identity document.
#[uniffi::export]
pub fn verify_identity_doc(identity_doc: Vec<u8>) -> Result<PeerInfo, FfiError> {
    verify_identity_doc_with_policy(identity_doc, false)
}

/// Verifies a signed identity document with PQ-04 dual signatures.
///
/// `require_pq_signatures` rejects a v1 document once the peer promoted; a v2
/// document always requires both the Ed25519 and ML-DSA-65 signatures.
#[uniffi::export]
pub fn verify_identity_doc_v2(
    identity_doc: Vec<u8>,
    require_pq_signatures: bool,
) -> Result<PeerInfo, FfiError> {
    verify_identity_doc_with_policy(identity_doc, require_pq_signatures)
}

fn verify_identity_doc_with_policy(
    identity_doc: Vec<u8>,
    require_pq_signatures: bool,
) -> Result<PeerInfo, FfiError> {
    let document = IdentityDoc::from_bytes(&identity_doc)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    document
        .verify_with_state(pq_policy_state(require_pq_signatures))
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(PeerInfo {
        syna_id_hex: document.syna_id().to_hex(),
        syna_id_human: document.syna_id().to_human(),
        display_name: document.display_name.clone(),
        signing_public: document.signing_public.to_vec(),
        avatar_id: document.avatar.map(|avatar| avatar.id.to_vec()),
        avatar_hash: document.avatar.map(|avatar| avatar.hash.to_vec()),
        profile_version: document.profile_version,
        pq_signatures: document.is_v2(),
        identity_document: identity_doc,
    })
}

/// Advances a per-contact identity pin with a newly fetched document.
///
/// `pinned_document` is `None` for the first sight. A legitimate successor
/// (`unchanged`, `profile_updated`, `pq_upgraded`) is accepted; every attack or
/// downgrade returns `accepted = false` with the original pin, so the caller can
/// warn and block without losing the last trusted document.
#[uniffi::export]
pub fn advance_identity_pin(
    pinned_document: Option<Vec<u8>>,
    new_document: Vec<u8>,
    require_pq_signatures: bool,
) -> Result<IdentityPinResult, FfiError> {
    let new = IdentityDoc::from_bytes(&new_document)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let Some(pinned_bytes) = pinned_document else {
        PinnedIdentity::new(&new, pq_policy_state(require_pq_signatures))
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        return Ok(IdentityPinResult {
            outcome: "pinned".to_owned(),
            accepted: true,
            document: new_document,
        });
    };
    let pinned = IdentityDoc::from_bytes(&pinned_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    // The pinned document's own generation decides the sticky state: a v1 pin
    // may legitimately advance to v2, while a v2 pin must never accept v1.
    let pinned_state = if pinned.is_v2() {
        PqSignatureState::required()
    } else {
        PqSignatureState::compatibility()
    };
    let mut pin = PinnedIdentity::new(&pinned, pinned_state)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    match pin.advance(&new) {
        Ok(outcome) => Ok(IdentityPinResult {
            outcome: pin_outcome_name(outcome).to_owned(),
            accepted: true,
            document: new_document,
        }),
        Err(error) => Ok(IdentityPinResult {
            outcome: pin_error_name(&error).to_owned(),
            accepted: false,
            document: pinned_bytes,
        }),
    }
}

fn pin_outcome_name(outcome: PinOutcome) -> &'static str {
    match outcome {
        PinOutcome::Unchanged => "unchanged",
        PinOutcome::ProfileUpdated => "profile_updated",
        PinOutcome::PqUpgraded => "pq_upgraded",
    }
}

fn pin_error_name(error: &IdentityPinError) -> &'static str {
    match error {
        IdentityPinError::DifferentIdentity => "different_identity",
        IdentityPinError::IdentityChanged => "identity_changed",
        IdentityPinError::Equivocation => "equivocation",
        IdentityPinError::Rollback => "rollback",
        IdentityPinError::Verify(IdentityError::Downgrade) => "downgrade",
        IdentityPinError::Verify(_) => "invalid",
    }
}

/// Derives the 12-group safety number for two signing public keys.
#[uniffi::export]
pub fn safety_number(
    first_signing_public: Vec<u8>,
    second_signing_public: Vec<u8>,
) -> Result<String, FfiError> {
    let first = fixed_array::<32>(&first_signing_public, "first signing key")?;
    let second = fixed_array::<32>(&second_signing_public, "second signing key")?;
    safety::safety_number(&first, &second).map_err(|error| FfiError::crypto(error.to_string()))
}

/// Verifies a signed server hello returned by `GET /v1/server`.
#[uniffi::export]
pub fn verify_server_hello(
    server_pub: Vec<u8>,
    server_id: Vec<u8>,
    nonce: Vec<u8>,
    tls_fingerprint_hex: String,
    signature: Vec<u8>,
) -> Result<(), FfiError> {
    let server_pub = fixed_array::<32>(&server_pub, "server public key")?;
    let server_id = fixed_array::<16>(&server_id, "server ID")?;
    let nonce = fixed_array::<32>(&nonce, "server nonce")?;
    let fingerprint_bytes = decode_hex(&tls_fingerprint_hex)?;
    let tls_fingerprint = fixed_array::<32>(&fingerprint_bytes, "TLS fingerprint")?;
    let signature = fixed_array::<64>(&signature, "server hello signature")?;
    ServerHello {
        server_id: &server_id,
        server_pub: &server_pub,
        nonce: &nonce,
        tls_fingerprint: Some(&tls_fingerprint),
        client_challenge: None,
        pq_public_key: None,
    }
    .verify(&signature)
    .map_err(|error| FfiError::protocol(error.to_string()))
}

/// Verifies a signed server hello that includes a client-chosen challenge.
///
/// The challenge is sent as 64 hex characters in the `GET /v1/server`
/// `challenge` query parameter. It binds the response to this probe so a
/// recorded hello cannot be replayed for a different address-change check.
#[uniffi::export]
pub fn verify_server_hello_with_challenge(
    server_pub: Vec<u8>,
    server_id: Vec<u8>,
    nonce: Vec<u8>,
    tls_fingerprint_hex: String,
    challenge_hex: String,
    signature: Vec<u8>,
) -> Result<(), FfiError> {
    let server_pub = fixed_array::<32>(&server_pub, "server public key")?;
    let server_id = fixed_array::<16>(&server_id, "server ID")?;
    let nonce = fixed_array::<32>(&nonce, "server nonce")?;
    let fingerprint_bytes = decode_hex(&tls_fingerprint_hex)?;
    let tls_fingerprint = fixed_array::<32>(&fingerprint_bytes, "TLS fingerprint")?;
    let challenge_bytes = decode_hex(&challenge_hex)?;
    let challenge = fixed_array::<32>(&challenge_bytes, "client challenge")?;
    let signature = fixed_array::<64>(&signature, "server hello signature")?;
    ServerHello {
        server_id: &server_id,
        server_pub: &server_pub,
        nonce: &nonce,
        tls_fingerprint: Some(&tls_fingerprint),
        client_challenge: Some(&challenge),
        pq_public_key: None,
    }
    .verify(&signature)
    .map_err(|error| FfiError::protocol(error.to_string()))
}

/// Verifies a v2 server hello, returning whether the relay is promoted.
///
/// An empty `pq_server_pub` selects the classic transcript (and is refused when
/// `require_pq_signatures` is true). A present ML-DSA-65 key verifies **both**
/// signatures over the same v2 transcript, so a relay cannot drop its PQ
/// signature after the client pinned the capability.
#[uniffi::export]
#[allow(clippy::too_many_arguments)] // The FFI mirrors every signed hello field.
pub fn verify_server_hello_v2(
    server_pub: Vec<u8>,
    server_id: Vec<u8>,
    nonce: Vec<u8>,
    tls_fingerprint_hex: String,
    challenge_hex: String,
    pq_server_pub: Vec<u8>,
    signature: Vec<u8>,
    pq_signature: Vec<u8>,
    require_pq_signatures: bool,
) -> Result<bool, FfiError> {
    let server_pub = fixed_array::<32>(&server_pub, "server public key")?;
    let server_id = fixed_array::<16>(&server_id, "server ID")?;
    let nonce = fixed_array::<32>(&nonce, "server nonce")?;
    let fingerprint_bytes = decode_hex(&tls_fingerprint_hex)?;
    let tls_fingerprint = fixed_array::<32>(&fingerprint_bytes, "TLS fingerprint")?;
    let challenge = if challenge_hex.is_empty() {
        None
    } else {
        let bytes = decode_hex(&challenge_hex)?;
        Some(fixed_array::<32>(&bytes, "client challenge")?)
    };
    let signature = fixed_array::<64>(&signature, "server hello signature")?;
    let pq_public = if pq_server_pub.is_empty() {
        None
    } else {
        Some(fixed_array::<MLDSA65_PUBLIC_LEN>(
            &pq_server_pub,
            "PQ server public key",
        )?)
    };
    let hello = ServerHello {
        server_id: &server_id,
        server_pub: &server_pub,
        nonce: &nonce,
        tls_fingerprint: Some(&tls_fingerprint),
        client_challenge: challenge.as_ref(),
        pq_public_key: pq_public.as_ref(),
    };
    let state = pq_policy_state(require_pq_signatures);
    let state = match pq_public {
        Some(_) => {
            let pq_signature = fixed_array::<3309>(&pq_signature, "PQ server hello signature")?;
            hello.verify_dual_with_state(&signature, &pq_signature, state)
        }
        None => hello.verify_with_state(&signature, state),
    }
    .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(state.is_upgraded())
}

/// Verifies a signed server profile with the server's pinned Ed25519 key.
#[uniffi::export]
pub fn verify_server_profile(
    profile_bytes: Vec<u8>,
    server_pub: Vec<u8>,
) -> Result<ServerProfileInfo, FfiError> {
    verify_server_profile_with_policy(profile_bytes, server_pub, false)
}

/// Verifies a signed server profile with PQ-04 dual signatures.
///
/// `require_pq_signatures` rejects a v1 profile after the relay negotiated the
/// capability, so a relay that silently drops its ML-DSA-65 signature fails
/// closed.
#[uniffi::export]
pub fn verify_server_profile_v2(
    profile_bytes: Vec<u8>,
    server_pub: Vec<u8>,
    require_pq_signatures: bool,
) -> Result<ServerProfileInfo, FfiError> {
    verify_server_profile_with_policy(profile_bytes, server_pub, require_pq_signatures)
}

fn verify_server_profile_with_policy(
    profile_bytes: Vec<u8>,
    server_pub: Vec<u8>,
    require_pq_signatures: bool,
) -> Result<ServerProfileInfo, FfiError> {
    let server_pub = fixed_array::<32>(&server_pub, "server public key")?;
    let profile = ServerProfile::from_bytes(&profile_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    profile
        .verify_with_state(&server_pub, pq_policy_state(require_pq_signatures))
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(ServerProfileInfo {
        server_id_hex: hex(&profile.server_id),
        name: profile.name.clone(),
        avatar_id_hex: profile.avatar.map(|avatar| hex(&avatar.id)),
        avatar_hash_hex: profile.avatar.map(|avatar| hex(&avatar.hash)),
        profile_version: profile.profile_version,
        updated_at: profile.updated_at,
        pq_signatures: profile.is_v2(),
    })
}

/// Extracts routing metadata from an envelope and verifies an initiator's
/// identity document when present.
#[uniffi::export]
pub fn inspect_envelope(envelope_bytes: Vec<u8>) -> Result<EnvelopeInfo, FfiError> {
    let envelope = Envelope::from_bytes(&envelope_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    envelope_info(&envelope.header, false)
}

/// Extracts routing metadata from a header-confidential (v2) envelope.
///
/// The sealed header is opened with `identity` before any field is returned, so
/// a v2 envelope is never interpreted from its routing prefix alone. `kind`,
/// sender, session, group, and handshake fields come from the authenticated
/// inner header; `header_confidential` tells the caller to use the v2 decrypt
/// path.
#[uniffi::export]
pub fn inspect_envelope_v2(
    identity: Arc<LocalIdentity>,
    envelope_bytes: Vec<u8>,
) -> Result<EnvelopeInfo, FfiError> {
    let envelope = EnvelopeV2::from_bytes(&envelope_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let header = envelope
        .open(&identity.identity)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    envelope_info(&header, true)
}

/// Returns whether `envelope_bytes` is the v2 (wrapped-header) layout.
///
/// Detection is structural and does not authenticate or decrypt anything. A
/// malformed envelope is reported as an error, never guessed as v1.
#[uniffi::export]
pub fn is_envelope_v2(envelope_bytes: Vec<u8>) -> Result<bool, FfiError> {
    match envelope_wire_version(&envelope_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?
    {
        EnvelopeWireVersion::V1 => Ok(false),
        EnvelopeWireVersion::V2 => Ok(true),
    }
}

/// Builds the Kotlin-facing metadata record from an authenticated header.
fn envelope_info(
    header: &syna_core::envelope::Header,
    header_confidential: bool,
) -> Result<EnvelopeInfo, FfiError> {
    use syna_core::envelope::EnvelopeType;

    let mut sender_display_name = None;
    let mut sender_signing_public = None;
    let mut sender_avatar_id = None;
    let mut sender_avatar_hash = None;
    let mut sender_profile_version = None;
    if let Some(handshake) = &header.handshake {
        let document = IdentityDoc::from_bytes(&handshake.identity_doc)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        document
            .verify()
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        if document.syna_id() != header.sender {
            return Err(FfiError::protocol(
                "handshake identity does not match sender",
            ));
        }
        sender_display_name = Some(document.display_name);
        sender_signing_public = Some(document.signing_public.to_vec());
        sender_avatar_id = document.avatar.map(|avatar| avatar.id.to_vec());
        sender_avatar_hash = document.avatar.map(|avatar| avatar.hash.to_vec());
        sender_profile_version = Some(document.profile_version);
    }
    let kind = match header.kind {
        EnvelopeType::Init => "init",
        EnvelopeType::Ratchet => "ratchet",
        EnvelopeType::Receipt => "receipt",
        EnvelopeType::Typing => "typing",
        EnvelopeType::GroupInvite => "group_invite",
    };
    Ok(EnvelopeInfo {
        kind: kind.to_owned(),
        sender_id_hex: header.sender.to_hex(),
        recipient_id_hex: header.recipient.to_hex(),
        message_id_hex: hex(header.message_id.as_bytes()),
        session_id_hex: header.session_id.map(|id| hex(&id)),
        group_id_hex: header.group_id.map(|id| hex(&id)),
        group_epoch: header.group_epoch,
        membership_hash_hex: header.membership_hash.map(|id| hex(&id)),
        sender_display_name,
        sender_signing_public,
        sender_avatar_id,
        sender_avatar_hash,
        sender_profile_version,
        uses_one_time_prekey: header
            .handshake
            .as_ref()
            .is_some_and(|handshake| handshake.one_time_prekey_id.is_some()),
        one_time_prekey_id: header
            .handshake
            .as_ref()
            .and_then(|handshake| handshake.one_time_prekey_id),
        pq_prekey_id: header
            .handshake
            .as_ref()
            .and_then(|handshake| handshake.pq_prekey_id),
        suite: header.suite,
        rekey: header
            .handshake
            .as_ref()
            .is_some_and(|handshake| handshake.rekey),
        header_confidential,
    })
}

#[uniffi::export]
impl LocalIdentity {
    /// Ed25519 public key bytes.
    #[must_use]
    pub fn signing_public(&self) -> Vec<u8> {
        self.identity.signing_public().to_vec()
    }

    /// Human-readable Syna ID.
    #[must_use]
    pub fn syna_id_human(&self) -> String {
        self.document.syna_id().to_human()
    }

    /// Hex Syna ID used by the server API.
    #[must_use]
    pub fn syna_id_hex(&self) -> String {
        self.document.syna_id().to_hex()
    }

    /// Current display name.
    #[must_use]
    pub fn display_name(&self) -> String {
        self.document.display_name.clone()
    }

    /// Canonical signed identity document.
    pub fn identity_doc(&self) -> Result<Vec<u8>, FfiError> {
        self.document
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Canonical composite (v2) identity document.
    ///
    /// Publishing it is still gated: the caller sends this document only after
    /// `pq-signatures` is negotiated, and keeps the v1 document as the default.
    pub fn identity_doc_v2(&self) -> Result<Vec<u8>, FfiError> {
        self.document_v2
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Exports secrets for the encrypted at-rest store.
    ///
    /// Kotlin must immediately encrypt the result and zero the buffers.
    pub fn secrets_for_storage(&self) -> Result<IdentitySecrets, FfiError> {
        Ok(IdentitySecrets {
            signing_seed: self.signing_seed.to_vec(),
            dh_secret: self.dh_secret.to_vec(),
            identity_doc: self.identity_doc()?,
            identity_doc_v2: Some(self.identity_doc_v2()?),
        })
    }

    /// Creates a signed prekey and one-time prekey bound to a server.
    pub fn create_prekeys(
        &self,
        server_id_hex: String,
        signed_prekey_id: u32,
        one_time_prekey_id: u32,
        now_ms: u64,
        signed_prekey_ttl_ms: u64,
    ) -> Result<PreKeyMaterial, FfiError> {
        let server_id = parse_server_id(&server_id_hex)?;
        let expires_at = now_ms
            .checked_add(signed_prekey_ttl_ms)
            .ok_or_else(|| FfiError::input("prekey expiry overflow"))?;
        let signed_prekey =
            SignedPreKeyRecord::create(&self.identity, signed_prekey_id, now_ms, expires_at)
                .map_err(|error| FfiError::crypto(error.to_string()))?;
        let one_time_prekey = OneTimePreKeyRecord::create(&self.identity, one_time_prekey_id)
            .map_err(|error| FfiError::crypto(error.to_string()))?;
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: self.document.syna_id(),
            device_id: V1_DEVICE_ID,
            identity_doc: self
                .document
                .to_bytes()
                .map_err(|error| FfiError::protocol(error.to_string()))?,
            signed_prekey: signed_prekey.public.clone(),
            one_time_prekey: Some(one_time_prekey.public.clone()),
            server_id,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        let mut signed_secret = signed_prekey.secret_bytes();
        let mut one_time_secret = one_time_prekey.secret_bytes();
        let one_time_public = syna_core::cbor::encode(
            &one_time_prekey
                .public
                .to_value()
                .map_err(|error| FfiError::protocol(error.to_string()))?,
        )
        .map_err(|error| FfiError::protocol(error.to_string()))?;
        let material = PreKeyMaterial {
            bundle: bundle
                .to_bytes()
                .map_err(|error| FfiError::protocol(error.to_string()))?,
            signed_prekey_id,
            signed_prekey_secret: signed_secret.to_vec(),
            one_time_prekey_id: Some(one_time_prekey_id),
            one_time_prekey_secret: Some(one_time_secret.to_vec()),
            one_time_prekey_public: Some(one_time_public),
        };
        signed_secret.zeroize();
        one_time_secret.zeroize();
        Ok(material)
    }

    /// Creates a v2 (PQXDH) signed prekey, classical one-time prekey, signed
    /// ML-KEM-768 prekey, and a batch of PQ one-time prekeys.
    ///
    /// The bundle carries the composite identity document and one inline PQ
    /// one-time prekey; every generated PQ one-time prekey (including the
    /// inline one) is returned so the caller can upload the additive batch and
    /// keep the seeds for accept. Callers use this only after the relay
    /// advertises `pqxdh`; the v1 path in [`Self::create_prekeys`] is
    /// unchanged.
    #[allow(clippy::too_many_arguments)]
    pub fn create_prekeys_v2(
        &self,
        server_id_hex: String,
        signed_prekey_id: u32,
        one_time_prekey_id: u32,
        pq_signed_prekey_id: u32,
        first_pq_one_time_prekey_id: u32,
        pq_one_time_prekey_count: u32,
        now_ms: u64,
        signed_prekey_ttl_ms: u64,
    ) -> Result<PreKeyMaterialV2, FfiError> {
        if first_pq_one_time_prekey_id & PQ_ONE_TIME_PREKEY_ID_FLAG == 0 {
            return Err(FfiError::input(
                "PQ one-time prekey ids must have the one-time flag set",
            ));
        }
        let server_id = parse_server_id(&server_id_hex)?;
        let expires_at = now_ms
            .checked_add(signed_prekey_ttl_ms)
            .ok_or_else(|| FfiError::input("prekey expiry overflow"))?;
        let signed_prekey =
            SignedPreKeyRecord::create_v2(&self.identity, signed_prekey_id, now_ms, expires_at)
                .map_err(|error| FfiError::crypto(error.to_string()))?;
        // A v2 bundle carries no classical one-time prekey: the PQXDH
        // contribution is the KEM, and SPK-only sessions mix DH5. An upgrade
        // from a v1 identity keeps the already-pooled classical OPK and its
        // stored secret, so no unclaimed key is ever orphaned here.
        let _ = one_time_prekey_id;
        let pq_signed_prekey = PqSignedPreKeyRecord::create_v2(
            &self.identity,
            pq_signed_prekey_id,
            now_ms,
            expires_at,
        )
        .map_err(|error| FfiError::crypto(error.to_string()))?;
        let pq_records = generate_pq_one_time_prekeys(
            &self.identity,
            first_pq_one_time_prekey_id,
            pq_one_time_prekey_count,
        )?;
        let inline_pq_one_time = pq_records
            .first()
            .expect("count is clamped to at least one")
            .public
            .clone();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: self.document.syna_id(),
            device_id: V1_DEVICE_ID,
            identity_doc: self
                .document_v2
                .to_bytes()
                .map_err(|error| FfiError::protocol(error.to_string()))?,
            signed_prekey: signed_prekey.public.clone(),
            one_time_prekey: None,
            server_id,
            pq_signed_prekey: Some(pq_signed_prekey.public.clone()),
            pq_one_time_prekey: Some(inline_pq_one_time),
        };
        let mut signed_secret = signed_prekey.secret_bytes();
        let mut pq_signed_secret = pq_signed_prekey.secret_seed();
        let material = PreKeyMaterialV2 {
            bundle: bundle
                .to_bytes()
                .map_err(|error| FfiError::protocol(error.to_string()))?,
            signed_prekey_id,
            signed_prekey_secret: signed_secret.to_vec(),
            one_time_prekey_id: None,
            one_time_prekey_secret: None,
            one_time_prekey_public: None,
            pq_signed_prekey_id,
            pq_signed_prekey_secret: pq_signed_secret.to_vec(),
            pq_one_time_prekeys: pq_material_records(&pq_records)?,
        };
        signed_secret.zeroize();
        pq_signed_secret.zeroize();
        Ok(material)
    }

    /// Replaces the inline PQ one-time prekey in an existing v2 bundle with a
    /// fresh batch, keeping the signed prekeys and composite identity document.
    ///
    /// Used to refill the relay's PQ pool when the client's unused PQ one-time
    /// prekeys drop below the replenishment threshold. The returned bundle is
    /// an ordinary v2 update (same SQL/SPK generation), and every generated
    /// prekey is returned so the caller can upload the additive batch.
    pub fn refill_pq_one_time_prekeys(
        &self,
        bundle_bytes: Vec<u8>,
        server_id_hex: String,
        first_pq_one_time_prekey_id: u32,
        pq_one_time_prekey_count: u32,
    ) -> Result<PqPreKeyRefill, FfiError> {
        if first_pq_one_time_prekey_id & PQ_ONE_TIME_PREKEY_ID_FLAG == 0 {
            return Err(FfiError::input(
                "PQ one-time prekey ids must have the one-time flag set",
            ));
        }
        let server_id = parse_server_id(&server_id_hex)?;
        let mut bundle = PreKeyBundle::from_bytes(&bundle_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        if bundle.version != PREKEY_BUNDLE_VERSION_V2 {
            return Err(FfiError::input(
                "PQ one-time prekey refill requires a v2 bundle",
            ));
        }
        if bundle.syna_id != self.document.syna_id() || bundle.server_id != server_id {
            return Err(FfiError::protocol(
                "prekey bundle does not match this identity",
            ));
        }
        let expected_doc = self
            .document_v2
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        if bundle.identity_doc != expected_doc {
            return Err(FfiError::protocol(
                "prekey bundle does not match the local composite identity document",
            ));
        }
        bundle
            .pq_signed_prekey
            .as_ref()
            .ok_or_else(|| FfiError::protocol("v2 bundle has no PQ signed prekey"))?;
        let pq_records = generate_pq_one_time_prekeys(
            &self.identity,
            first_pq_one_time_prekey_id,
            pq_one_time_prekey_count,
        )?;
        bundle.pq_one_time_prekey = Some(
            pq_records
                .first()
                .expect("count is clamped to at least one")
                .public
                .clone(),
        );
        Ok(PqPreKeyRefill {
            bundle: bundle
                .to_bytes()
                .map_err(|error| FfiError::protocol(error.to_string()))?,
            pq_one_time_prekeys: pq_material_records(&pq_records)?,
        })
    }

    /// Rebinds an existing v2 prekey bundle to the current composite identity
    /// document.
    pub fn rebuild_prekey_bundle_v2(
        &self,
        bundle_bytes: Vec<u8>,
        server_id_hex: String,
    ) -> Result<Vec<u8>, FfiError> {
        let server_id = parse_server_id(&server_id_hex)?;
        let mut bundle = PreKeyBundle::from_bytes(&bundle_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        if bundle.version != PREKEY_BUNDLE_VERSION_V2 {
            return Err(FfiError::input(
                "rebuild_prekey_bundle_v2 requires a v2 bundle",
            ));
        }
        if bundle.syna_id != self.document.syna_id() || bundle.server_id != server_id {
            return Err(FfiError::protocol(
                "prekey bundle does not match this identity",
            ));
        }
        bundle.identity_doc = self
            .document_v2
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        bundle
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Signs the canonical v2 prekey/profile update transcript with both
    /// identity keys.
    pub fn sign_prekey_update_v2(
        &self,
        server_id_hex: String,
        nonce: Vec<u8>,
        update_kind: String,
        bundle_sha256: Vec<u8>,
        clear_one_time_prekey: bool,
    ) -> Result<PrekeyUpdateSignatureFfi, FfiError> {
        let server_id = parse_server_id(&server_id_hex)?;
        let nonce = fixed_array::<32>(&nonce, "prekey update nonce")?;
        let bundle_sha256 = fixed_array::<32>(&bundle_sha256, "prekey bundle SHA-256")?;
        let update_kind = PrekeyUpdateKind::parse(&update_kind)
            .map_err(|_| FfiError::input("update kind must be prekey or profile"))?;
        let syna_id = self.document.syna_id();
        let transcript = PrekeyUpdateTranscript {
            server_id: &server_id,
            syna_id: &syna_id,
            device_id: V1_DEVICE_ID,
            nonce: &nonce,
            update_kind,
            bundle_sha256: &bundle_sha256,
            clear_one_time_prekey,
        };
        let signature = transcript
            .sign_v2(&self.identity)
            .map_err(|error| FfiError::crypto(error.to_string()))?;
        Ok(PrekeyUpdateSignatureFfi {
            ed25519: signature.ed25519.to_vec(),
            pq: signature.pq.to_vec(),
        })
    }

    /// Returns a new identity object with a replaced signed avatar reference.
    pub fn update_avatar(
        &self,
        avatar_id: Vec<u8>,
        avatar_hash: Vec<u8>,
    ) -> Result<Arc<LocalIdentity>, FfiError> {
        self.replace_document(Some(avatar_id), Some(avatar_hash))
    }

    /// Returns a new identity object with the avatar removed.
    pub fn clear_avatar(&self) -> Result<Arc<LocalIdentity>, FfiError> {
        self.replace_document(None, None)
    }

    fn replace_document(
        &self,
        avatar_id: Option<Vec<u8>>,
        avatar_hash: Option<Vec<u8>>,
    ) -> Result<Arc<LocalIdentity>, FfiError> {
        let avatar = match (avatar_id, avatar_hash) {
            (Some(id), Some(hash)) => Some(syna_core::identity::AvatarRef {
                id: id
                    .try_into()
                    .map_err(|_| FfiError::input("avatar ID must be 16 bytes"))?,
                hash: hash
                    .try_into()
                    .map_err(|_| FfiError::input("avatar hash must be 32 bytes"))?,
            }),
            (None, None) => None,
            _ => {
                return Err(FfiError::input(
                    "avatar ID and hash must be provided together",
                ));
            }
        };
        let (document, document_v2) = local_documents(
            &self.identity,
            &self.document.display_name,
            avatar,
            self.document.profile_version.saturating_add(1),
            self.document.created_at,
        )?;
        Ok(Arc::new(LocalIdentity {
            identity: Identity::from_secrets(self.signing_seed, self.dh_secret),
            document,
            document_v2,
            signing_seed: self.signing_seed,
            dh_secret: self.dh_secret,
        }))
    }

    /// Returns a new identity object with a renamed signed profile.
    pub fn rename(&self, display_name: String) -> Result<Arc<LocalIdentity>, FfiError> {
        let (document, document_v2) = local_documents(
            &self.identity,
            &display_name,
            self.document.avatar,
            self.document.profile_version.saturating_add(1),
            self.document.created_at,
        )?;
        Ok(Arc::new(LocalIdentity {
            identity: Identity::from_secrets(self.signing_seed, self.dh_secret),
            document,
            document_v2,
            signing_seed: self.signing_seed,
            dh_secret: self.dh_secret,
        }))
    }

    /// Rebinds an existing prekey bundle to the current signed identity document.
    pub fn rebuild_prekey_bundle(
        &self,
        bundle_bytes: Vec<u8>,
        server_id_hex: String,
    ) -> Result<Vec<u8>, FfiError> {
        let server_id = parse_server_id(&server_id_hex)?;
        let mut bundle = PreKeyBundle::from_bytes(&bundle_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        if bundle.syna_id != self.document.syna_id() || bundle.server_id != server_id {
            return Err(FfiError::protocol(
                "prekey bundle does not match this identity",
            ));
        }
        bundle.identity_doc = self
            .document
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        bundle
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Signs the server authentication transcript.
    pub fn sign_auth(
        &self,
        server_id_hex: String,
        server_nonce: Vec<u8>,
        client_nonce: Vec<u8>,
        tls_exporter: Vec<u8>,
    ) -> Result<Vec<u8>, FfiError> {
        let server_id = parse_server_id(&server_id_hex)?;
        let server_nonce = fixed_array::<32>(&server_nonce, "server nonce")?;
        let client_nonce = fixed_array::<32>(&client_nonce, "client nonce")?;
        let tls_exporter = fixed_array::<32>(&tls_exporter, "TLS exporter")?;
        let transcript = AuthTranscript {
            server_id: &server_id,
            syna_id: &self.document.syna_id(),
            device_id: V1_DEVICE_ID,
            server_nonce: &server_nonce,
            client_nonce: &client_nonce,
            tls_exporter: &tls_exporter,
        };
        Ok(transcript
            .sign(&self.identity)
            .map_err(|error| FfiError::crypto(error.to_string()))?
            .to_vec())
    }

    /// Signs the canonical prekey or profile bundle-update transcript.
    ///
    /// `nonce` is the fresh 32-byte server nonce from `GET /v1/server`,
    /// `update_kind` is `"prekey"` or `"profile"`, and `bundle_sha256` is the
    /// SHA-256 of the exact canonical bundle bytes sent to the server.
    /// `clear_one_time_prekey` must only be true for an intentional prekey
    /// update that omits the one-time prekey.
    pub fn sign_prekey_update(
        &self,
        server_id_hex: String,
        nonce: Vec<u8>,
        update_kind: String,
        bundle_sha256: Vec<u8>,
        clear_one_time_prekey: bool,
    ) -> Result<Vec<u8>, FfiError> {
        let server_id = parse_server_id(&server_id_hex)?;
        let nonce = fixed_array::<32>(&nonce, "prekey update nonce")?;
        let bundle_sha256 = fixed_array::<32>(&bundle_sha256, "prekey bundle SHA-256")?;
        let update_kind = PrekeyUpdateKind::parse(&update_kind)
            .map_err(|_| FfiError::input("update kind must be prekey or profile"))?;
        let syna_id = self.document.syna_id();
        let transcript = PrekeyUpdateTranscript {
            server_id: &server_id,
            syna_id: &syna_id,
            device_id: V1_DEVICE_ID,
            nonce: &nonce,
            update_kind,
            bundle_sha256: &bundle_sha256,
            clear_one_time_prekey,
        };
        Ok(transcript
            .sign(&self.identity)
            .map_err(|error| FfiError::crypto(error.to_string()))?
            .to_vec())
    }

    /// Signs the canonical account-deletion transcript.
    ///
    /// The server requires this signature in addition to the bearer token so a
    /// stolen token alone cannot destroy the identity.
    pub fn sign_deletion(
        &self,
        server_id_hex: String,
        nonce: Vec<u8>,
        timestamp: u64,
        action: String,
    ) -> Result<Vec<u8>, FfiError> {
        let server_id = parse_server_id(&server_id_hex)?;
        let nonce = fixed_array::<32>(&nonce, "deletion nonce")?;
        let transcript = DeletionTranscript {
            server_id: &server_id,
            syna_id: &self.document.syna_id(),
            nonce: &nonce,
            timestamp,
            action: &action,
        };
        Ok(transcript
            .sign(&self.identity)
            .map_err(|error| FfiError::crypto(error.to_string()))?
            .to_vec())
    }
}

/// A live ratchet session held inside Rust.
#[derive(Object)]
pub struct RatchetSession {
    inner: Mutex<Session>,
}

#[uniffi::export]
impl RatchetSession {
    /// Restores a session from a snapshot produced by `state_bytes`.
    #[uniffi::constructor]
    pub fn from_state_bytes(bytes: Vec<u8>) -> Result<Arc<Self>, FfiError> {
        let bytes = Zeroizing::new(bytes);
        let session = Session::from_state_bytes(&bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        Ok(Arc::new(Self {
            inner: Mutex::new(session),
        }))
    }

    /// Encrypts a payload and returns a canonical RATCHET envelope.
    ///
    /// Legacy convenience API: this discards the advanced session state. New
    /// send paths MUST use [`Self::prepare_encrypt`] and persist
    /// `next_state` before sending.
    pub fn encrypt(&self, payload: Vec<u8>, now_ms: u64) -> Result<Vec<u8>, FfiError> {
        let payload = Zeroizing::new(payload);
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        if session.header_confidentiality() {
            return session
                .encrypt_kind_envelope_v2(
                    syna_core::envelope::EnvelopeType::Ratchet,
                    &payload,
                    now_ms,
                    0,
                )
                .map_err(session_error)?
                .to_bytes()
                .map_err(|error| FfiError::protocol(error.to_string()));
        }
        session
            .encrypt(&payload, now_ms)
            .map_err(|error| FfiError::protocol(error.to_string()))?
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Encrypts a payload and returns the envelope plus the advanced session
    /// state.
    ///
    /// Persist `next_state` before sending `envelope`. A retry after a crash
    /// must resend the same envelope, never re-encrypt with the same chain
    /// step. A header-confidential session transparently emits envelope v2;
    /// the wire layout is never chosen per message.
    pub fn prepare_encrypt(
        &self,
        payload: Vec<u8>,
        now_ms: u64,
    ) -> Result<PreparedEnvelopeFfi, FfiError> {
        let payload = Zeroizing::new(payload);
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        prepare_locked(
            &mut session,
            syna_core::envelope::EnvelopeType::Ratchet,
            &payload,
            now_ms,
        )
    }

    /// Encrypts a payload of the given kind (`ratchet`, `typing`, or `receipt`)
    /// and returns the envelope plus the advanced session state.
    ///
    /// A header-confidential session emits v2 for every kind, so a receipt or
    /// typing indicator does not reveal a plaintext header.
    pub fn prepare_encrypt_kind(
        &self,
        kind: String,
        payload: Vec<u8>,
        now_ms: u64,
    ) -> Result<PreparedEnvelopeFfi, FfiError> {
        let kind = envelope_type_from_kind(&kind)?;
        let payload = Zeroizing::new(payload);
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        prepare_locked(&mut session, kind, &payload, now_ms)
    }

    /// Decrypts a canonical v1 RATCHET envelope.
    ///
    /// A header-confidential session must use [`Self::decrypt_v2`]; this method
    /// fails with [`FfiError::EnvelopeVersionMismatch`] instead of treating v2
    /// bytes as v1.
    pub fn decrypt(&self, envelope_bytes: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let envelope = Envelope::from_bytes(&envelope_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        session.decrypt(&envelope).map_err(session_error)
    }

    /// Decrypts a header-confidential (v2) RATCHET envelope.
    ///
    /// `identity` opens the sealed header; the session must itself be v2. A v1
    /// session returns [`FfiError::EnvelopeVersionMismatch`].
    pub fn decrypt_v2(
        &self,
        identity: Arc<LocalIdentity>,
        envelope_bytes: Vec<u8>,
    ) -> Result<Vec<u8>, FfiError> {
        let envelope = EnvelopeV2::from_bytes(&envelope_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        session
            .decrypt_envelope_v2(&identity.identity, &envelope)
            .map_err(session_error)
    }

    /// Encrypts a pairwise group message with authenticated group routing.
    pub fn encrypt_group(
        &self,
        payload: Vec<u8>,
        group_id_hex: String,
        group_epoch: u64,
        membership_hash_hex: String,
        now_ms: u64,
    ) -> Result<Vec<u8>, FfiError> {
        let group_id = parse_group_id(&group_id_hex)?;
        let hash_bytes = decode_hex(&membership_hash_hex)?;
        let membership_hash = fixed_array::<32>(&hash_bytes, "membership hash")?;
        let payload = Zeroizing::new(payload);
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        session
            .encrypt_group(&payload, group_id, group_epoch, membership_hash, now_ms)
            .map_err(session_error)?
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Encrypts an empty typing notification.
    pub fn encrypt_typing(&self, now_ms: u64) -> Result<Vec<u8>, FfiError> {
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        if session.header_confidentiality() {
            return session
                .encrypt_kind_envelope_v2(syna_core::envelope::EnvelopeType::Typing, &[], now_ms, 0)
                .map_err(session_error)?
                .to_bytes()
                .map_err(|error| FfiError::protocol(error.to_string()));
        }
        session
            .encrypt_typing(now_ms)
            .map_err(session_error)?
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Encrypts a read receipt for the given 16-byte message IDs.
    pub fn encrypt_receipt(
        &self,
        message_ids: Vec<Vec<u8>>,
        now_ms: u64,
    ) -> Result<Vec<u8>, FfiError> {
        let mut ids = Vec::with_capacity(message_ids.len());
        for id in message_ids {
            let bytes = fixed_array::<16>(&id, "message ID")?;
            ids.push(MessageId::from_bytes(bytes));
        }
        let receipt = Receipt::new(ids).map_err(|error| FfiError::protocol(error.to_string()))?;
        let payload = receipt
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        if session.header_confidentiality() {
            return session
                .encrypt_kind_envelope_v2(
                    syna_core::envelope::EnvelopeType::Receipt,
                    &payload,
                    now_ms,
                    0,
                )
                .map_err(session_error)?
                .to_bytes()
                .map_err(|error| FfiError::protocol(error.to_string()));
        }
        session
            .encrypt_receipt(&payload, now_ms)
            .map_err(session_error)?
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Decrypts a receipt envelope and returns its 16-byte message IDs.
    pub fn decrypt_receipt(&self, envelope_bytes: Vec<u8>) -> Result<Vec<Vec<u8>>, FfiError> {
        let envelope = Envelope::from_bytes(&envelope_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        if envelope.header.kind != syna_core::envelope::EnvelopeType::Receipt {
            return Err(FfiError::protocol("envelope is not a receipt"));
        }
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        let plaintext = Zeroizing::new(session.decrypt(&envelope).map_err(session_error)?);
        receipt_ids(&plaintext)
    }

    /// Decrypts a header-confidential (v2) receipt envelope.
    pub fn decrypt_receipt_v2(
        &self,
        identity: Arc<LocalIdentity>,
        envelope_bytes: Vec<u8>,
    ) -> Result<Vec<Vec<u8>>, FfiError> {
        let envelope = EnvelopeV2::from_bytes(&envelope_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        let header = envelope
            .open(&identity.identity)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        if header.kind != syna_core::envelope::EnvelopeType::Receipt {
            return Err(FfiError::protocol("envelope is not a receipt"));
        }
        let mut session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        let plaintext = Zeroizing::new(
            session
                .decrypt_envelope_v2(&identity.identity, &envelope)
                .map_err(session_error)?,
        );
        receipt_ids(&plaintext)
    }

    /// Returns a secret snapshot for encrypted at-rest storage.
    pub fn state_bytes(&self) -> Result<Vec<u8>, FfiError> {
        let session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        session.to_state_bytes().map_err(session_error)
    }

    /// Peer Syna ID as hex.
    pub fn peer_id_hex(&self) -> Result<String, FfiError> {
        let session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        Ok(session.peer_id().to_hex())
    }

    /// Session ID as hex.
    pub fn session_id_hex(&self) -> Result<String, FfiError> {
        let session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        Ok(hex(&session.session_id()))
    }

    /// Session ciphersuite: 1 classic, 2 PQXDH.
    ///
    /// A session never changes suite, so a suite-2 rekey can never be accepted
    /// as classic.
    pub fn suite(&self) -> Result<u16, FfiError> {
        let session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        Ok(session.suite())
    }

    /// Whether this session uses the v2 recipient-wrapped header (MET-13).
    ///
    /// The setting is fixed when the session is created and persisted with the
    /// ratchet state. Kotlin may use it for UI/diagnostics; encryption already
    /// follows it automatically.
    pub fn header_confidentiality(&self) -> Result<bool, FfiError> {
        let session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        Ok(session.header_confidentiality())
    }

    /// Returns whether an envelope belongs to this session.
    pub fn matches_envelope(&self, envelope_bytes: Vec<u8>) -> Result<bool, FfiError> {
        let envelope = Envelope::from_bytes(&envelope_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        let session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        Ok(envelope.header.session_id == Some(session.session_id())
            && envelope.header.sender == session.peer_id())
    }

    /// Returns whether the session is over its lifetime bound at `now_ms`.
    ///
    /// A session that reports `true` still decrypts in-flight traffic but
    /// refuses new encryption with [`FfiError::RekeyRequired`]. The caller
    /// should rekey with [`initiate_rekey_session`].
    pub fn rekey_required(&self, now_ms: u64) -> Result<bool, FfiError> {
        let session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        Ok(session.rekey_required(now_ms))
    }

    /// Returns the session lifetime counters (`established_at_ms`, messages,
    /// bytes).
    pub fn lifetime(&self) -> Result<SessionLifetimeFfi, FfiError> {
        let session = self
            .inner
            .lock()
            .map_err(|_| FfiError::protocol("session lock poisoned"))?;
        let lifetime = session.lifetime();
        Ok(SessionLifetimeFfi {
            established_at_ms: lifetime.established_at_ms,
            messages: lifetime.messages,
            bytes: lifetime.bytes,
        })
    }
}

/// Encrypts one envelope in the layout fixed by the session.
///
/// The caller holds the session lock. A header-confidential session emits v2
/// for every kind; there is no per-call switch and no fallback.
fn prepare_locked(
    session: &mut Session,
    kind: syna_core::envelope::EnvelopeType,
    payload: &[u8],
    now_ms: u64,
) -> Result<PreparedEnvelopeFfi, FfiError> {
    let (envelope, message_id_hex, next_state) = if session.header_confidentiality() {
        let pending = session
            .prepare_encrypt_kind_envelope_v2(kind, payload, now_ms, 0)
            .map_err(session_error)?;
        (
            pending.envelope.to_bytes(),
            hex(pending.envelope.routing.message_id.as_bytes()),
            pending.next_state.to_vec(),
        )
    } else {
        let pending = session
            .prepare_encrypt_kind(kind, payload, now_ms)
            .map_err(session_error)?;
        (
            pending.envelope.to_bytes(),
            hex(pending.envelope.header.message_id.as_bytes()),
            pending.next_state.to_vec(),
        )
    };
    Ok(PreparedEnvelopeFfi {
        envelope: envelope.map_err(|error| FfiError::protocol(error.to_string()))?,
        next_state,
        message_id_hex,
    })
}

/// Parses a decrypted receipt payload into 16-byte message IDs.
fn receipt_ids(plaintext: &[u8]) -> Result<Vec<Vec<u8>>, FfiError> {
    let receipt =
        Receipt::from_bytes(plaintext).map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(receipt
        .message_ids
        .into_iter()
        .map(|id| id.as_bytes().to_vec())
        .collect())
}

/// Returns the session lifetime policy this build enforces.
///
/// Kotlin mirrors this pure policy for scheduling, but the Rust session remains
/// the authority: `prepare_encrypt*` returns [`FfiError::RekeyRequired`] at the
/// exact bound.
#[uniffi::export]
#[must_use]
pub fn session_lifetime_policy() -> SessionLifetimePolicyFfi {
    let policy = session::SessionLifetimePolicy::DEFAULT;
    SessionLifetimePolicyFfi {
        max_age_ms: policy.max_age_ms,
        max_messages: policy.max_messages,
        max_bytes: policy.max_bytes,
    }
}

/// Initiates a 1:1 session and returns the SESSION_INIT envelope to send.
#[uniffi::export]
pub fn initiate_session(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    now_ms: u64,
) -> Result<Arc<Initiation>, FfiError> {
    let server_id = parse_server_id(&server_id_hex)?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let initiation = session::initiate(
        &identity.identity,
        &identity.document,
        &bundle,
        &server_id,
        now_ms,
    )
    .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok(Arc::new(Initiation {
        session: Arc::new(RatchetSession {
            inner: Mutex::new(initiation.session),
        }),
        envelope: initiation
            .envelope
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?,
        peer_id_hex: bundle.syna_id.to_hex(),
    }))
}

/// Initiates a header-confidential 1:1 session (envelope v2, MET-13).
///
/// `peer_capabilities` is the comma-separated capability intersection with the
/// peer. The `header-confidentiality` bit is required; without it the call
/// fails with [`FfiError::HeaderConfidentialityNotNegotiated`] and does not
/// fall back to a plaintext header. The returned SESSION_INIT is a v2 envelope.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn initiate_session_v2(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    now_ms: u64,
    peer_capabilities: String,
    expires_at: u64,
) -> Result<Arc<Initiation>, FfiError> {
    let server_id = parse_server_id(&server_id_hex)?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let capabilities = Capabilities::parse(&peer_capabilities)
        .map_err(|error| FfiError::input(error.to_string()))?;
    let identity_doc =
        if bundle.version == PREKEY_BUNDLE_VERSION_V2 && capabilities.supports(CAPABILITY_PQXDH) {
            &identity.document_v2
        } else {
            &identity.document
        };
    let initiation = session::initiate_envelope_v2(
        &identity.identity,
        identity_doc,
        &bundle,
        &server_id,
        now_ms,
        capabilities,
        expires_at,
    )
    .map_err(session_error)?;
    Ok(Arc::new(Initiation {
        session: Arc::new(RatchetSession {
            inner: Mutex::new(initiation.session),
        }),
        envelope: initiation
            .envelope
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?,
        peer_id_hex: bundle.syna_id.to_hex(),
    }))
}

/// Initiates a PQXDH (suite 2) 1:1 session in a classic SESSION_INIT.
///
/// Used when the peer advertised PQXDH and the fetched bundle is v2 but the
/// relay did not negotiate header-confidential envelopes. Both sides must
/// support PQXDH; the bundle version is the peer's proof. The embedded identity
/// document is the composite v2 document, matching what the relay serves.
#[uniffi::export]
pub fn initiate_pqxdh_session(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    now_ms: u64,
) -> Result<Arc<Initiation>, FfiError> {
    let server_id = parse_server_id(&server_id_hex)?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let initiation = session::initiate_pqxdh(
        &identity.identity,
        &identity.document_v2,
        &bundle,
        &server_id,
        now_ms,
    )
    .map_err(session_error)?;
    Ok(Arc::new(Initiation {
        session: Arc::new(RatchetSession {
            inner: Mutex::new(initiation.session),
        }),
        envelope: initiation
            .envelope
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?,
        peer_id_hex: bundle.syna_id.to_hex(),
    }))
}

/// The result of initiating a session.
#[derive(Object)]
pub struct Initiation {
    session: Arc<RatchetSession>,
    envelope: Vec<u8>,
    peer_id_hex: String,
}

#[uniffi::export]
impl Initiation {
    /// The established sending session.
    #[must_use]
    pub fn session(&self) -> Arc<RatchetSession> {
        self.session.clone()
    }

    /// Canonical SESSION_INIT envelope bytes.
    #[must_use]
    pub fn envelope(&self) -> Vec<u8> {
        self.envelope.clone()
    }

    /// Peer Syna ID as hex.
    #[must_use]
    pub fn peer_id_hex(&self) -> String {
        self.peer_id_hex.clone()
    }
}

/// Accepts a SESSION_INIT envelope using locally stored prekeys.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn accept_session(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    signed_prekey_secret: Vec<u8>,
    one_time_prekey_secret: Option<Vec<u8>>,
    one_time_prekey_public: Option<Vec<u8>>,
    pq_signed_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_public: Option<Vec<u8>>,
    initiation_envelope: Vec<u8>,
    now_ms: u64,
    existing_session: Option<Vec<u8>>,
) -> Result<Arc<RatchetSession>, FfiError> {
    let (bundle, server_id) = verified_local_bundle(&identity, &bundle_bytes, &server_id_hex)?;
    let envelope = Envelope::from_bytes(&initiation_envelope)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let handshake = envelope
        .header
        .handshake
        .as_ref()
        .ok_or_else(|| FfiError::protocol("envelope is not a session initiation"))?;
    let prekeys = restore_session_prekeys(
        &bundle,
        handshake,
        envelope.header.suite,
        signed_prekey_secret,
        one_time_prekey_secret,
        one_time_prekey_public,
        pq_signed_prekey_secret,
        pq_one_time_prekey_secret,
        pq_one_time_prekey_public,
    )?;
    let identity_doc = local_document_for_bundle(&identity, &bundle);
    let existing_session = existing_session.map(Zeroizing::new);
    let session = if let Some(existing_bytes) = existing_session.as_ref() {
        let existing = Session::from_state_bytes(existing_bytes)
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        // A peer that lost its ratchet state may send a genuinely fresh init.
        // Allow replacing an established session only for a recent init; an
        // older unused init replayed later is rejected as stale/session-exists.
        let recent = envelope.header.timestamp <= now_ms.saturating_add(INIT_RESET_FRESHNESS_MS)
            && envelope
                .header
                .timestamp
                .saturating_add(INIT_RESET_FRESHNESS_MS)
                >= now_ms;
        match envelope.header.suite {
            SUITE_CLASSIC => session::accept_replacing(
                &identity.identity,
                identity_doc,
                &prekeys.signed,
                prekeys.one_time.as_ref(),
                &envelope,
                &server_id,
                now_ms,
                &existing,
                recent,
            )
            .map_err(session_error)?,
            SUITE_HYBRID => session::accept_pqxdh_replacing(
                &identity.identity,
                identity_doc,
                &prekeys.signed,
                prekeys.one_time.as_ref(),
                prekeys
                    .pq_signed
                    .as_ref()
                    .ok_or_else(|| FfiError::protocol("PQ signed prekey is missing"))?,
                prekeys.pq_one_time.as_ref(),
                &envelope,
                &server_id,
                now_ms,
                &existing,
                recent,
            )
            .map_err(session_error)?,
            _ => return Err(FfiError::protocol("unsupported session suite")),
        }
    } else {
        match envelope.header.suite {
            SUITE_CLASSIC => session::accept(
                &identity.identity,
                identity_doc,
                &prekeys.signed,
                prekeys.one_time.as_ref(),
                &envelope,
                &server_id,
                now_ms,
            )
            .map_err(session_error)?,
            SUITE_HYBRID => session::accept_pqxdh(
                &identity.identity,
                identity_doc,
                &prekeys.signed,
                prekeys.one_time.as_ref(),
                prekeys
                    .pq_signed
                    .as_ref()
                    .ok_or_else(|| FfiError::protocol("PQ signed prekey is missing"))?,
                prekeys.pq_one_time.as_ref(),
                &envelope,
                &server_id,
                now_ms,
            )
            .map_err(session_error)?,
            _ => return Err(FfiError::protocol("unsupported session suite")),
        }
    };
    Ok(Arc::new(RatchetSession {
        inner: Mutex::new(session),
    }))
}

/// Accepts a header-confidential SESSION_INIT (envelope v2, MET-13).
///
/// The sealed header is opened with the local identity DH key and the ordinary
/// prekey handshake runs inside it. `peer_capabilities` must contain
/// `header-confidentiality`. A v2 init can never establish a v1 session, and an
/// existing v1 session is never replaced by this path.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn accept_session_v2(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    signed_prekey_secret: Vec<u8>,
    one_time_prekey_secret: Option<Vec<u8>>,
    one_time_prekey_public: Option<Vec<u8>>,
    pq_signed_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_public: Option<Vec<u8>>,
    initiation_envelope: Vec<u8>,
    now_ms: u64,
    existing_session: Option<Vec<u8>>,
    peer_capabilities: String,
) -> Result<Arc<RatchetSession>, FfiError> {
    let (bundle, server_id) = verified_local_bundle(&identity, &bundle_bytes, &server_id_hex)?;
    let capabilities = Capabilities::parse(&peer_capabilities)
        .map_err(|error| FfiError::input(error.to_string()))?;
    let envelope = EnvelopeV2::from_bytes(&initiation_envelope)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let header = envelope
        .open(&identity.identity)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let handshake = header
        .handshake
        .as_ref()
        .ok_or_else(|| FfiError::protocol("envelope is not a session initiation"))?;
    let prekeys = restore_session_prekeys(
        &bundle,
        handshake,
        header.suite,
        signed_prekey_secret,
        one_time_prekey_secret,
        one_time_prekey_public,
        pq_signed_prekey_secret,
        pq_one_time_prekey_secret,
        pq_one_time_prekey_public,
    )?;
    let identity_doc = local_document_for_bundle(&identity, &bundle);
    let session = if let Some(existing_bytes) = existing_session {
        let existing_bytes = Zeroizing::new(existing_bytes);
        let existing = Session::from_state_bytes(&existing_bytes).map_err(session_error)?;
        let recent = header.timestamp <= now_ms.saturating_add(INIT_RESET_FRESHNESS_MS)
            && header.timestamp.saturating_add(INIT_RESET_FRESHNESS_MS) >= now_ms;
        session::accept_envelope_v2_replacing_negotiated(
            &identity.identity,
            identity_doc,
            &prekeys.signed,
            prekeys.one_time.as_ref(),
            prekeys.pq_signed.as_ref(),
            prekeys.pq_one_time.as_ref(),
            &envelope,
            &server_id,
            now_ms,
            &existing,
            recent,
            capabilities,
        )
        .map_err(session_error)?
    } else {
        session::accept_envelope_v2(
            &identity.identity,
            identity_doc,
            &prekeys.signed,
            prekeys.one_time.as_ref(),
            prekeys.pq_signed.as_ref(),
            prekeys.pq_one_time.as_ref(),
            &envelope,
            &server_id,
            now_ms,
            capabilities,
        )
        .map_err(session_error)?
    };
    Ok(Arc::new(RatchetSession {
        inner: Mutex::new(session),
    }))
}

/// Initiates an explicit rekey of an established 1:1 session.
///
/// `peer_capabilities` is the comma-separated capability intersection with the
/// peer (for example `"session-rekey"` or `"session-rekey,pqxdh"`). The
/// returned SESSION_INIT carries the authenticated rekey marker in
/// `HandshakeHeader` key 9. The caller must persist the new session state and
/// stop using the old one before sending the envelope; the old session is
/// retained only for the in-flight grace window.
///
/// A suite-2 session rekeys only to suite 2. A v1 bundle, a missing `pqxdh`
/// capability, or a suite-1 init returns [`FfiError::DowngradeRejected`]
/// instead of silently falling back to classic.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn initiate_rekey_session(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    now_ms: u64,
    peer_capabilities: String,
    existing_session_state: Vec<u8>,
) -> Result<Arc<Initiation>, FfiError> {
    let server_id = parse_server_id(&server_id_hex)?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let capabilities = Capabilities::parse(&peer_capabilities)
        .map_err(|error| FfiError::input(error.to_string()))?;
    let existing_bytes = Zeroizing::new(existing_session_state);
    let existing = Session::from_state_bytes(&existing_bytes).map_err(session_error)?;
    let identity_doc =
        if bundle.version == PREKEY_BUNDLE_VERSION_V2 && capabilities.supports(CAPABILITY_PQXDH) {
            &identity.document_v2
        } else {
            &identity.document
        };
    let initiation = session::initiate_rekey(
        &identity.identity,
        identity_doc,
        &bundle,
        &server_id,
        now_ms,
        capabilities,
        &existing,
    )
    .map_err(session_error)?;
    Ok(Arc::new(Initiation {
        session: Arc::new(RatchetSession {
            inner: Mutex::new(initiation.session),
        }),
        envelope: initiation
            .envelope
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?,
        peer_id_hex: bundle.syna_id.to_hex(),
    }))
}

/// Initiates a header-confidential rekey (envelope v2, MET-13).
///
/// The `header-confidentiality` and `session-rekey` capabilities are both
/// required. The replacement SESSION_INIT keeps the v2 layout; a v1 existing
/// session or a missing capability fails closed instead of downgrading.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn initiate_rekey_session_v2(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    now_ms: u64,
    peer_capabilities: String,
    existing_session_state: Vec<u8>,
    expires_at: u64,
) -> Result<Arc<Initiation>, FfiError> {
    let server_id = parse_server_id(&server_id_hex)?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let capabilities = Capabilities::parse(&peer_capabilities)
        .map_err(|error| FfiError::input(error.to_string()))?;
    let existing_bytes = Zeroizing::new(existing_session_state);
    let existing = Session::from_state_bytes(&existing_bytes).map_err(session_error)?;
    let identity_doc =
        if bundle.version == PREKEY_BUNDLE_VERSION_V2 && capabilities.supports(CAPABILITY_PQXDH) {
            &identity.document_v2
        } else {
            &identity.document
        };
    let initiation = session::initiate_rekey_envelope_v2(
        &identity.identity,
        identity_doc,
        &bundle,
        &server_id,
        now_ms,
        capabilities,
        &existing,
        expires_at,
    )
    .map_err(session_error)?;
    Ok(Arc::new(Initiation {
        session: Arc::new(RatchetSession {
            inner: Mutex::new(initiation.session),
        }),
        envelope: initiation
            .envelope
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?,
        peer_id_hex: bundle.syna_id.to_hex(),
    }))
}

/// Restored classical prekeys for an accept path.
struct RestoredPrekeys {
    signed: SignedPreKeyRecord,
    one_time: Option<OneTimePreKeyRecord>,
}

/// Restores the local classical prekeys a SESSION_INIT names.
fn restore_classical_prekeys(
    bundle: &PreKeyBundle,
    handshake: &HandshakeHeader,
    signed_prekey_secret: Vec<u8>,
    one_time_prekey_secret: Option<Vec<u8>>,
    one_time_prekey_public: Option<Vec<u8>>,
) -> Result<RestoredPrekeys, FfiError> {
    if handshake.signed_prekey_id != bundle.signed_prekey.id {
        return Err(FfiError::protocol("unknown signed prekey"));
    }
    let spk_secret = take_fixed_secret(signed_prekey_secret, "signed prekey secret")?;
    let signed = SignedPreKeyRecord::restore(bundle.signed_prekey.clone(), &spk_secret)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let one_time_secret = one_time_prekey_secret
        .map(|secret| take_fixed_secret(secret, "one-time prekey secret"))
        .transpose()?;
    let one_time = match handshake.one_time_prekey_id {
        None => None,
        Some(id) => {
            let public = match bundle
                .one_time_prekey
                .as_ref()
                .filter(|prekey| prekey.id == id)
            {
                Some(public) => public.clone(),
                None => {
                    // The relay pools one-time prekeys, so a later bundle can
                    // name a key this device uploaded earlier. The exact
                    // public record travels with the stored secret.
                    let bytes = one_time_prekey_public
                        .ok_or_else(|| FfiError::protocol("unknown one-time prekey"))?;
                    let value = syna_core::cbor::decode(&bytes)
                        .map_err(|error| FfiError::protocol(error.to_string()))?;
                    let public = OneTimePreKey::from_value(&value)
                        .map_err(|error| FfiError::protocol(error.to_string()))?;
                    if public.id != id {
                        return Err(FfiError::protocol("one-time prekey id mismatch"));
                    }
                    public
                }
            };
            let secret = one_time_secret
                .as_ref()
                .ok_or_else(|| FfiError::input("one-time prekey secret is required"))?;
            Some(
                OneTimePreKeyRecord::restore(public, secret)
                    .map_err(|error| FfiError::protocol(error.to_string()))?,
            )
        }
    };
    if one_time.is_none() && one_time_secret.is_some() {
        return Err(FfiError::input("unexpected one-time prekey secret"));
    }
    Ok(RestoredPrekeys { signed, one_time })
}

/// Generates a bounded batch of dual-signed PQ one-time prekeys.
fn generate_pq_one_time_prekeys(
    identity: &Identity,
    first_id: u32,
    count: u32,
) -> Result<Vec<PqOneTimePreKeyRecord>, FfiError> {
    let count = count.clamp(
        1,
        u32::try_from(syna_core::prekey::PQ_OPK_MAX_STORED).unwrap_or(1),
    );
    let mut records = Vec::with_capacity(usize::try_from(count).unwrap_or(1));
    for offset in 0..count {
        let id = first_id
            .checked_add(offset)
            .ok_or_else(|| FfiError::input("PQ one-time prekey id overflow"))?;
        records.push(
            PqOneTimePreKeyRecord::create_v2(identity, id)
                .map_err(|error| FfiError::crypto(error.to_string()))?,
        );
    }
    Ok(records)
}

/// Converts generated PQ one-time prekey records into FFI material.
fn pq_material_records(
    records: &[PqOneTimePreKeyRecord],
) -> Result<Vec<PqOneTimePreKeyMaterial>, FfiError> {
    records
        .iter()
        .map(|record| {
            let public = syna_core::cbor::encode(
                &record
                    .public
                    .to_value()
                    .map_err(|error| FfiError::protocol(error.to_string()))?,
            )
            .map_err(|error| FfiError::protocol(error.to_string()))?;
            let mut secret = record.secret_seed();
            let material = PqOneTimePreKeyMaterial {
                id: record.public.id,
                secret: secret.to_vec(),
                public,
            };
            secret.zeroize();
            Ok(material)
        })
        .collect()
}

/// Restores every local prekey an initiation names, and rejects PQ material on
/// a classic (suite 1) init.
struct RestoredSessionPrekeys {
    signed: SignedPreKeyRecord,
    one_time: Option<OneTimePreKeyRecord>,
    pq_signed: Option<PqSignedPreKeyRecord>,
    pq_one_time: Option<PqOneTimePreKeyRecord>,
}

#[allow(clippy::too_many_arguments)]
fn restore_session_prekeys(
    bundle: &PreKeyBundle,
    handshake: &HandshakeHeader,
    suite: u16,
    signed_prekey_secret: Vec<u8>,
    one_time_prekey_secret: Option<Vec<u8>>,
    one_time_prekey_public: Option<Vec<u8>>,
    pq_signed_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_public: Option<Vec<u8>>,
) -> Result<RestoredSessionPrekeys, FfiError> {
    let classical = restore_classical_prekeys(
        bundle,
        handshake,
        signed_prekey_secret,
        one_time_prekey_secret,
        one_time_prekey_public,
    )?;
    let (pq_signed, pq_one_time) = match suite {
        SUITE_HYBRID => {
            let secret = pq_signed_prekey_secret.ok_or_else(|| {
                FfiError::input("PQ signed prekey secret is required for a PQXDH init")
            })?;
            let (signed, one_time) = restore_pq_prekeys(
                bundle,
                handshake,
                secret,
                pq_one_time_prekey_secret,
                pq_one_time_prekey_public,
            )?;
            (Some(signed), one_time)
        }
        SUITE_CLASSIC => {
            if pq_signed_prekey_secret.is_some()
                || pq_one_time_prekey_secret.is_some()
                || pq_one_time_prekey_public.is_some()
            {
                return Err(FfiError::input("unexpected PQ prekey secret"));
            }
            (None, None)
        }
        _ => return Err(FfiError::protocol("unsupported session suite")),
    };
    Ok(RestoredSessionPrekeys {
        signed: classical.signed,
        one_time: classical.one_time,
        pq_signed,
        pq_one_time,
    })
}

/// Restores the local PQ prekeys an ML-KEM SESSION_INIT names.
fn restore_pq_prekeys(
    bundle: &PreKeyBundle,
    handshake: &HandshakeHeader,
    pq_signed_prekey_secret: Vec<u8>,
    pq_one_time_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_public: Option<Vec<u8>>,
) -> Result<(PqSignedPreKeyRecord, Option<PqOneTimePreKeyRecord>), FfiError> {
    let pq_prekey_id = handshake
        .pq_prekey_id
        .ok_or_else(|| FfiError::protocol("envelope has no PQ prekey id"))?;
    let pq_signed_public = bundle
        .pq_signed_prekey
        .as_ref()
        .ok_or_else(|| FfiError::protocol("prekey bundle has no PQ signed prekey"))?;
    let pq_signed_seed =
        take_fixed_array::<MLKEM768_SEED_LEN>(pq_signed_prekey_secret, "PQ signed prekey seed")?;
    let pq_signed = PqSignedPreKeyRecord::restore(pq_signed_public.clone(), &pq_signed_seed)
        .map_err(|error| FfiError::protocol(error.to_string()))?;

    let use_one_time = pq_prekey_id & PQ_ONE_TIME_PREKEY_ID_FLAG != 0;
    if !use_one_time {
        if pq_signed.public.id != pq_prekey_id {
            return Err(FfiError::protocol("unknown PQ signed prekey"));
        }
        if pq_one_time_prekey_secret.is_some() {
            return Err(FfiError::input("unexpected PQ one-time prekey seed"));
        }
        return Ok((pq_signed, None));
    }

    let pq_one_time_secret = pq_one_time_prekey_secret
        .ok_or_else(|| FfiError::input("PQ one-time prekey seed is required"))?;
    let pq_one_time_public = match bundle
        .pq_one_time_prekey
        .as_ref()
        .filter(|prekey| prekey.id == pq_prekey_id)
    {
        Some(public) => public.clone(),
        None => {
            // A pooled PQ-OPK may not be the inline one. Decode the exact
            // public record stored with its seed.
            let bytes = pq_one_time_prekey_public
                .ok_or_else(|| FfiError::protocol("unknown PQ one-time prekey"))?;
            let value = syna_core::cbor::decode(&bytes)
                .map_err(|error| FfiError::protocol(error.to_string()))?;
            let public = PqOneTimePreKey::from_value(&value)
                .map_err(|error| FfiError::protocol(error.to_string()))?;
            if public.id != pq_prekey_id {
                return Err(FfiError::protocol("PQ one-time prekey id mismatch"));
            }
            public
        }
    };
    let seed =
        take_fixed_array::<MLKEM768_SEED_LEN>(pq_one_time_secret, "PQ one-time prekey seed")?;
    let pq_one_time = PqOneTimePreKeyRecord::restore(pq_one_time_public, &seed)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    Ok((pq_signed, Some(pq_one_time)))
}

/// Verifies that a local prekey bundle belongs to this identity and relay.
fn verified_local_bundle(
    identity: &LocalIdentity,
    bundle_bytes: &[u8],
    server_id_hex: &str,
) -> Result<(PreKeyBundle, [u8; 16]), FfiError> {
    let server_id = parse_server_id(server_id_hex)?;
    let bundle = PreKeyBundle::from_bytes(bundle_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    if bundle.syna_id != identity.document.syna_id() {
        return Err(FfiError::protocol(
            "prekey bundle belongs to another identity",
        ));
    }
    let expected_doc = local_document_for_bundle(identity, &bundle)
        .to_bytes()
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    if bundle.identity_doc != expected_doc || bundle.server_id != server_id {
        return Err(FfiError::protocol(
            "prekey bundle does not match local identity",
        ));
    }
    Ok((bundle, server_id))
}

/// Returns the local identity document that matches the bundle version.
///
/// A v2 bundle names the composite document, so the local v2 document is the
/// one the relay stored. Mixing the two would let a v1 document ride under v2
/// prekeys.
fn local_document_for_bundle<'a>(
    identity: &'a LocalIdentity,
    bundle: &PreKeyBundle,
) -> &'a IdentityDoc {
    if bundle.version == PREKEY_BUNDLE_VERSION_V2 {
        &identity.document_v2
    } else {
        &identity.document
    }
}

/// Accepts a classic rekey SESSION_INIT and replaces the existing session.
///
/// The authenticated rekey marker and the `session-rekey` capability are both
/// required. A suite-2 existing session is never replaced by a classic rekey;
/// that path returns [`FfiError::DowngradeRejected`] and the caller must show
/// a warning.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn accept_rekey_session(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    signed_prekey_secret: Vec<u8>,
    one_time_prekey_secret: Option<Vec<u8>>,
    one_time_prekey_public: Option<Vec<u8>>,
    pq_signed_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_public: Option<Vec<u8>>,
    initiation_envelope: Vec<u8>,
    now_ms: u64,
    existing_session_state: Vec<u8>,
    peer_capabilities: String,
) -> Result<Arc<RatchetSession>, FfiError> {
    let (bundle, server_id) = verified_local_bundle(&identity, &bundle_bytes, &server_id_hex)?;
    let envelope = Envelope::from_bytes(&initiation_envelope)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let handshake = envelope
        .header
        .handshake
        .as_ref()
        .ok_or_else(|| FfiError::protocol("envelope is not a session initiation"))?;
    let prekeys = restore_session_prekeys(
        &bundle,
        handshake,
        envelope.header.suite,
        signed_prekey_secret,
        one_time_prekey_secret,
        one_time_prekey_public,
        pq_signed_prekey_secret,
        pq_one_time_prekey_secret,
        pq_one_time_prekey_public,
    )?;
    let capabilities = Capabilities::parse(&peer_capabilities)
        .map_err(|error| FfiError::input(error.to_string()))?;
    let existing_bytes = Zeroizing::new(existing_session_state);
    let existing = Session::from_state_bytes(&existing_bytes).map_err(session_error)?;
    let identity_doc = local_document_for_bundle(&identity, &bundle);
    let session = match envelope.header.suite {
        SUITE_CLASSIC => session::accept_rekey(
            &identity.identity,
            identity_doc,
            &prekeys.signed,
            prekeys.one_time.as_ref(),
            &envelope,
            &server_id,
            now_ms,
            &existing,
            capabilities,
        )
        .map_err(session_error)?,
        SUITE_HYBRID => session::accept_rekey_pqxdh(
            &identity.identity,
            identity_doc,
            &prekeys.signed,
            prekeys.one_time.as_ref(),
            prekeys
                .pq_signed
                .as_ref()
                .ok_or_else(|| FfiError::protocol("PQ signed prekey is missing"))?,
            prekeys.pq_one_time.as_ref(),
            &envelope,
            &server_id,
            now_ms,
            &existing,
            capabilities,
        )
        .map_err(session_error)?,
        _ => return Err(FfiError::protocol("unsupported session suite")),
    };
    Ok(Arc::new(RatchetSession {
        inner: Mutex::new(session),
    }))
}

/// Accepts a header-confidential rekey SESSION_INIT (envelope v2, MET-13).
///
/// The sealed header is opened first, then the normal rekey path validates the
/// authenticated marker, capabilities, and suite. The replacement session keeps
/// the v2 layout.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn accept_rekey_session_v2(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    signed_prekey_secret: Vec<u8>,
    one_time_prekey_secret: Option<Vec<u8>>,
    one_time_prekey_public: Option<Vec<u8>>,
    pq_signed_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_public: Option<Vec<u8>>,
    initiation_envelope: Vec<u8>,
    now_ms: u64,
    existing_session_state: Vec<u8>,
    peer_capabilities: String,
) -> Result<Arc<RatchetSession>, FfiError> {
    let (bundle, server_id) = verified_local_bundle(&identity, &bundle_bytes, &server_id_hex)?;
    let capabilities = Capabilities::parse(&peer_capabilities)
        .map_err(|error| FfiError::input(error.to_string()))?;
    let envelope = EnvelopeV2::from_bytes(&initiation_envelope)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let header = envelope
        .open(&identity.identity)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let handshake = header
        .handshake
        .as_ref()
        .ok_or_else(|| FfiError::protocol("envelope is not a session initiation"))?;
    let prekeys = restore_session_prekeys(
        &bundle,
        handshake,
        header.suite,
        signed_prekey_secret,
        one_time_prekey_secret,
        one_time_prekey_public,
        pq_signed_prekey_secret,
        pq_one_time_prekey_secret,
        pq_one_time_prekey_public,
    )?;
    let existing_bytes = Zeroizing::new(existing_session_state);
    let existing = Session::from_state_bytes(&existing_bytes).map_err(session_error)?;
    let identity_doc = local_document_for_bundle(&identity, &bundle);
    let session = session::accept_rekey_envelope_v2(
        &identity.identity,
        identity_doc,
        &prekeys.signed,
        prekeys.one_time.as_ref(),
        prekeys.pq_signed.as_ref(),
        prekeys.pq_one_time.as_ref(),
        &envelope,
        &server_id,
        now_ms,
        &existing,
        capabilities,
    )
    .map_err(session_error)?;
    Ok(Arc::new(RatchetSession {
        inner: Mutex::new(session),
    }))
}

/// Accepts a PQXDH rekey SESSION_INIT and replaces the existing session.
///
/// The marker, the `session-rekey` capability, and the `pqxdh` capability are
/// all required. A classic existing session may upgrade to suite 2 here; a
/// suite-2 existing session never accepts a suite-1 init.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn accept_rekey_pqxdh_session(
    identity: Arc<LocalIdentity>,
    bundle_bytes: Vec<u8>,
    server_id_hex: String,
    signed_prekey_secret: Vec<u8>,
    one_time_prekey_secret: Option<Vec<u8>>,
    one_time_prekey_public: Option<Vec<u8>>,
    pq_signed_prekey_secret: Vec<u8>,
    pq_one_time_prekey_secret: Option<Vec<u8>>,
    pq_one_time_prekey_public: Option<Vec<u8>>,
    initiation_envelope: Vec<u8>,
    now_ms: u64,
    existing_session_state: Vec<u8>,
    peer_capabilities: String,
) -> Result<Arc<RatchetSession>, FfiError> {
    let (bundle, server_id) = verified_local_bundle(&identity, &bundle_bytes, &server_id_hex)?;
    let envelope = Envelope::from_bytes(&initiation_envelope)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let handshake = envelope
        .header
        .handshake
        .as_ref()
        .ok_or_else(|| FfiError::protocol("envelope is not a session initiation"))?;
    let prekeys = restore_classical_prekeys(
        &bundle,
        handshake,
        signed_prekey_secret,
        one_time_prekey_secret,
        one_time_prekey_public,
    )?;
    let (pq_signed, pq_one_time) = restore_pq_prekeys(
        &bundle,
        handshake,
        pq_signed_prekey_secret,
        pq_one_time_prekey_secret,
        pq_one_time_prekey_public,
    )?;
    let capabilities = Capabilities::parse(&peer_capabilities)
        .map_err(|error| FfiError::input(error.to_string()))?;
    let existing_bytes = Zeroizing::new(existing_session_state);
    let existing = Session::from_state_bytes(&existing_bytes).map_err(session_error)?;
    let identity_doc = local_document_for_bundle(&identity, &bundle);
    let session = session::accept_rekey_pqxdh(
        &identity.identity,
        identity_doc,
        &prekeys.signed,
        prekeys.one_time.as_ref(),
        &pq_signed,
        pq_one_time.as_ref(),
        &envelope,
        &server_id,
        now_ms,
        &existing,
        capabilities,
    )
    .map_err(session_error)?;
    Ok(Arc::new(RatchetSession {
        inner: Mutex::new(session),
    }))
}

fn parse_group_id(value: &str) -> Result<GroupId, FfiError> {
    GroupId::from_hex(value).map_err(|_| FfiError::input("invalid group ID"))
}

/// Trusts a locally synced group state and returns it with the local role.
///
/// Owner-signed states are verified against the owner key as before. An admin
/// may hold an owner-signed state or one signed by another admin; the FFI has
/// no signer public key for that predecessor, so it validates structure and
/// the local role while the server verifies the full signed transition.
fn parse_managed_group_state(
    identity: &LocalIdentity,
    state_bytes: &[u8],
) -> Result<(SignedGroupState, GroupRole), FfiError> {
    let state = SignedGroupState::from_bytes(state_bytes)
        .map_err(|error| FfiError::protocol(error.to_string()))?;
    let role = state
        .membership
        .role_of(identity.identity.syna_id())
        .ok_or_else(|| FfiError::protocol("local identity is not a group member"))?;
    match role {
        GroupRole::Owner => {
            state
                .verify(&identity.identity.signing_public())
                .map_err(|error| FfiError::protocol(error.to_string()))?;
        }
        GroupRole::Admin => {
            // A predecessor may be owner-signed or signed by another admin.
            // Ignore a mismatch here; the caller must supply state obtained
            // through verified sync and the server re-verifies the transition.
        }
        GroupRole::Member => {
            return Err(FfiError::protocol(
                "local identity is not a group owner or admin",
            ));
        }
    }
    Ok((state, role))
}

fn sign_management_successor(
    updated: &GroupMembership,
    role: GroupRole,
    identity: &Identity,
    event: &GroupEvent,
) -> Result<SignedGroupState, FfiError> {
    match role {
        GroupRole::Owner => updated
            .sign(identity)
            .map_err(|error| FfiError::crypto(error.to_string())),
        GroupRole::Admin => SignedGroupState::sign_admin(updated, identity, event)
            .map_err(|error| FfiError::protocol(error.to_string())),
        GroupRole::Member => Err(FfiError::protocol(
            "local identity is not a group owner or admin",
        )),
    }
}

fn group_update(state: &SignedGroupState, event: &GroupEvent) -> Result<GroupUpdate, FfiError> {
    Ok(GroupUpdate {
        state: state
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?,
        event: event
            .to_bytes()
            .map_err(|error| FfiError::protocol(error.to_string()))?,
        info: group_info(&state.membership)?,
    })
}

fn group_info(membership: &GroupMembership) -> Result<GroupInfo, FfiError> {
    Ok(GroupInfo {
        group_id_hex: membership.group_id.to_hex(),
        name: membership.name.clone(),
        epoch: membership.epoch,
        revision: membership.revision,
        membership_hash_hex: hex(&membership
            .membership_hash()
            .map_err(|error| FfiError::protocol(error.to_string()))?),
        owner_id_hex: membership.owner().map(|owner| owner.syna_id.to_hex()),
        members: membership
            .members
            .iter()
            .map(|member| GroupMemberInfo {
                syna_id_hex: member.syna_id.to_hex(),
                role: match member.role {
                    GroupRole::Owner => "owner",
                    GroupRole::Admin => "admin",
                    GroupRole::Member => "member",
                }
                .to_owned(),
                joined_at: member.joined_at,
            })
            .collect(),
        created_at: membership.created_at,
        updated_at: membership.updated_at,
        avatar_id_hex: membership.avatar.map(|avatar| hex(&avatar.id)),
        avatar_hash_hex: membership.avatar.map(|avatar| hex(&avatar.hash)),
    })
}

fn parse_server_id(value: &str) -> Result<[u8; 16], FfiError> {
    let bytes = decode_hex(value)?;
    fixed_array::<16>(&bytes, "server ID")
}

fn parse_syna_id(value: &str) -> Result<SynaId, FfiError> {
    SynaId::from_hex(value.trim()).map_err(|_| FfiError::input("invalid Syna ID"))
}

fn envelope_type_from_kind(kind: &str) -> Result<syna_core::envelope::EnvelopeType, FfiError> {
    match kind.trim().to_ascii_lowercase().as_str() {
        "ratchet" => Ok(syna_core::envelope::EnvelopeType::Ratchet),
        "typing" => Ok(syna_core::envelope::EnvelopeType::Typing),
        "receipt" => Ok(syna_core::envelope::EnvelopeType::Receipt),
        _ => Err(FfiError::input(
            "encryption kind must be ratchet, typing, or receipt",
        )),
    }
}

fn parse_reply(
    sender_id_hex: Option<String>,
    preview: Option<String>,
) -> Result<Option<ReplyRef>, FfiError> {
    match (sender_id_hex, preview) {
        (None, None) => Ok(None),
        (Some(sender_id_hex), Some(preview)) => {
            let sender = parse_syna_id(&sender_id_hex)?;
            ReplyRef::new(*sender.as_bytes(), &preview)
                .map(Some)
                .map_err(|error| FfiError::input(error.to_string()))
        }
        _ => Err(FfiError::input(
            "reply sender and reply preview must be provided together",
        )),
    }
}

fn fixed_array<const N: usize>(bytes: &[u8], label: &str) -> Result<[u8; N], FfiError> {
    bytes
        .try_into()
        .map_err(|_| FfiError::input(format!("{label} must be {N} bytes")))
}

fn fixed_secret(bytes: &[u8], label: &str) -> Result<[u8; 32], FfiError> {
    fixed_array::<32>(bytes, label)
}

/// Copies a secret input into a zeroizing array and wipes the input buffer.
fn take_fixed_secret(mut bytes: Vec<u8>, label: &str) -> Result<Zeroizing<[u8; 32]>, FfiError> {
    let result = fixed_secret(&bytes, label);
    bytes.zeroize();
    result.map(Zeroizing::new)
}

/// Copies a fixed-size secret (for example a 64-byte ML-KEM seed) into
/// zeroizing storage and wipes the input buffer.
fn take_fixed_array<const N: usize>(
    mut bytes: Vec<u8>,
    label: &str,
) -> Result<Zeroizing<[u8; N]>, FfiError> {
    let result = fixed_array::<N>(&bytes, label);
    bytes.zeroize();
    result.map(Zeroizing::new)
}

fn decode_hex(value: &str) -> Result<Vec<u8>, FfiError> {
    if !value.len().is_multiple_of(2) {
        return Err(FfiError::input("hex value has an odd length"));
    }
    let mut output = Vec::with_capacity(value.len() / 2);
    let bytes = value.as_bytes();
    for pair in bytes.as_chunks::<2>().0 {
        let high = hex_nibble(pair[0]).ok_or_else(|| FfiError::input("invalid hex value"))?;
        let low = hex_nibble(pair[1]).ok_or_else(|| FfiError::input("invalid hex value"))?;
        output.push((high << 4) | low);
    }
    Ok(output)
}

fn hex_nibble(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

fn hex(value: &[u8]) -> String {
    let mut output = String::with_capacity(value.len() * 2);
    for byte in value {
        output.push_str(&format!("{byte:02x}"));
    }
    output
}

/// Encodes a byte slice as lowercase hexadecimal for Kotlin callers.
#[uniffi::export]
pub fn hex_encode(bytes: Vec<u8>) -> String {
    hex(&bytes)
}

/// Decodes a lowercase or uppercase hexadecimal string.
#[uniffi::export]
pub fn hex_decode(value: String) -> Result<Vec<u8>, FfiError> {
    decode_hex(&value)
}

/// Signs the canonical setup or invite admission transcript.
///
/// `mode` is `"setup"` or `"invite"`. Invite redemption passes the normalized
/// 16-byte invite ID; setups pass `None`. `bundle_sha256` must be the SHA-256 of
/// the exact canonical prekey-bundle bytes sent to the server.
#[uniffi::export]
pub fn sign_admission(
    identity: Arc<LocalIdentity>,
    server_id: Vec<u8>,
    nonce: Vec<u8>,
    mode: String,
    invite_id: Option<Vec<u8>>,
    bundle_sha256: Vec<u8>,
) -> Result<Vec<u8>, FfiError> {
    let server_id = fixed_array::<16>(&server_id, "server ID")?;
    let nonce = fixed_array::<32>(&nonce, "admission nonce")?;
    let bundle_sha256 = fixed_array::<32>(&bundle_sha256, "bundle SHA-256")?;
    let mode = match mode.as_str() {
        "setup" => AdmissionMode::Setup,
        "invite" => AdmissionMode::Invite,
        _ => return Err(FfiError::input("admission mode must be setup or invite")),
    };
    let invite_id = invite_id
        .map(|invite_id| fixed_array::<16>(&invite_id, "invite ID"))
        .transpose()?;
    let transcript = AdmissionTranscript {
        server_id: &server_id,
        nonce: &nonce,
        mode,
        invite_id: invite_id.as_ref(),
        bundle_sha256: &bundle_sha256,
    };
    Ok(transcript
        .sign(&identity.identity)
        .map_err(|error| FfiError::crypto(error.to_string()))?
        .to_vec())
}

/// Signs the canonical server-owner transfer transcript.
///
/// `server_id_hex` is the pinned 16-byte server ID, `to_hex` is the target
/// Syna ID, and `nonce_hex` is a fresh 32-byte client nonce. The returned
/// signature is lowercase hexadecimal. Group-owner transfer is a separate
/// protocol and is not covered by this transcript.
#[uniffi::export]
pub fn sign_owner_transfer(
    identity: Arc<LocalIdentity>,
    server_id_hex: String,
    to_hex: String,
    timestamp: u64,
    nonce_hex: String,
) -> Result<String, FfiError> {
    let server_id = parse_server_id(&server_id_hex)?;
    let to = parse_syna_id(&to_hex)?;
    let from = identity.document.syna_id();
    if to == from {
        return Err(FfiError::input(
            "owner transfer target must be another identity",
        ));
    }
    let nonce = fixed_array::<32>(&decode_hex(&nonce_hex)?, "owner-transfer nonce")?;
    let transcript = OwnerTransferTranscript {
        server_id: &server_id,
        from: &from,
        to: &to,
        timestamp,
        nonce: &nonce,
    };
    let signature = transcript
        .sign(&identity.identity)
        .map_err(|error| FfiError::crypto(error.to_string()))?;
    Ok(hex(&signature))
}

/// The commit and Welcome produced by adding MLS members.
#[derive(Debug, Record)]
pub struct MlsAddResultFfi {
    /// TLS-serialized MLS commit for existing members.
    pub commit: Vec<u8>,
    /// TLS-serialized MLS Welcome for newly added members.
    pub welcome: Vec<u8>,
}

/// The result of processing an inbound MLS message.
#[derive(Debug, Record)]
pub struct MlsProcessedFfi {
    /// Application plaintext, when the message was an application message.
    pub application: Option<Vec<u8>>,
    /// Whether merging the message advanced the group epoch.
    pub epoch_advanced: bool,
    /// MLS-authenticated sender Syna ID, when the message came from a member.
    pub sender: Option<Vec<u8>>,
}

/// A commit that must be delivered to the remaining group members.
#[derive(Debug, Record)]
pub struct MlsCommitResultFfi {
    /// TLS-serialized commit for existing members.
    pub commit: Vec<u8>,
}

/// Maximum size of an MLS Welcome accepted from the network.
const MLS_MAX_WELCOME_BYTES: usize = 1024 * 1024;

/// A fresh init may replace an established session only inside this window.
/// This lets a reinstalled peer recover without accepting a delayed replay.
const INIT_RESET_FRESHNESS_MS: u64 = 2 * 60 * 1000;

/// Maximum size of an inbound MLS message accepted from the network.
const MLS_MAX_MESSAGE_BYTES: usize = 1024 * 1024;

/// Maximum number of key packages accepted by one add operation.
const MLS_MAX_KEY_PACKAGES: usize = 100;

/// Maximum size of a single serialized key package.
const MLS_MAX_KEY_PACKAGE_BYTES: usize = 64 * 1024;

/// An MLS client holding group state inside Rust.
///
/// Kotlin callers share one handle per device. The internal mutex serializes
/// group mutations; poisoning surfaces as a protocol error from fallible
/// methods, while the infallible getters return empty values.
#[derive(Object)]
pub struct MlsHandle {
    inner: Mutex<MlsClient>,
}

impl MlsHandle {
    fn lock(&self) -> Result<MutexGuard<'_, MlsClient>, FfiError> {
        self.inner
            .lock()
            .map_err(|_| FfiError::protocol("MLS state lock poisoned"))
    }
}

#[uniffi::export]
impl MlsHandle {
    /// Creates an empty MLS client with fresh in-memory storage.
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(MlsClient::new()),
        })
    }

    /// Creates a TLS-serialized KeyPackage for the identity.
    pub fn create_key_package(&self, identity: Arc<LocalIdentity>) -> Result<Vec<u8>, FfiError> {
        let client = self.lock()?;
        client
            .create_key_package(&identity.identity)
            .map_err(mls_error)
    }

    /// Creates a new group with a 16-byte group ID and selects it.
    pub fn create_group(
        &self,
        identity: Arc<LocalIdentity>,
        group_id: Vec<u8>,
    ) -> Result<(), FfiError> {
        let group_id = mls_group_id(&group_id)?;
        let mut client = self.lock()?;
        client
            .create_group(&identity.identity, group_id)
            .map_err(mls_error)
    }

    /// Adds members from TLS-serialized key packages to the active group.
    ///
    /// `expected_member_ids` must name the 16-byte Syna ID expected for each
    /// key package. The core rejects a package whose credential and signing key
    /// do not derive the same Syna ID, or whose credential is a different
    /// member. The owner's pending commit is merged immediately. The returned
    /// commit must be delivered to existing members and the Welcome to the new
    /// ones.
    pub fn add_members(
        &self,
        identity: Arc<LocalIdentity>,
        key_packages: Vec<Vec<u8>>,
        expected_member_ids: Vec<Vec<u8>>,
    ) -> Result<MlsAddResultFfi, FfiError> {
        if key_packages.len() > MLS_MAX_KEY_PACKAGES {
            return Err(FfiError::input(format!(
                "at most {MLS_MAX_KEY_PACKAGES} key packages are allowed"
            )));
        }
        if key_packages.len() != expected_member_ids.len() {
            return Err(FfiError::input(
                "one expected Syna ID is required for each key package",
            ));
        }
        for key_package in &key_packages {
            ensure_mls_size(key_package, MLS_MAX_KEY_PACKAGE_BYTES, "key package")?;
        }
        let expected_member_ids = expected_member_ids
            .iter()
            .map(|member| fixed_array::<16>(member, "expected member ID").map(|id| id.to_vec()))
            .collect::<Result<Vec<_>, _>>()?;
        let mut client = self.lock()?;
        let result = client
            .add_members(&identity.identity, &key_packages, &expected_member_ids)
            .map_err(mls_error)?;
        Ok(MlsAddResultFfi {
            commit: result.commit,
            welcome: result.welcome,
        })
    }

    /// Removes one or more members from the active group.
    ///
    /// Any current member may author the commit; removing the local identity is
    /// rejected and must use a self-remove proposal instead.
    pub fn remove_members(
        &self,
        identity: Arc<LocalIdentity>,
        member_ids: Vec<Vec<u8>>,
    ) -> Result<MlsCommitResultFfi, FfiError> {
        if member_ids.len() > MLS_MAX_KEY_PACKAGES {
            return Err(FfiError::input("too many MLS members requested"));
        }
        for member in &member_ids {
            if member.len() != 16 {
                return Err(FfiError::input("MLS member IDs must be 16 bytes"));
            }
        }
        let mut client = self.lock()?;
        let result = client
            .remove_members(&identity.identity, &member_ids)
            .map_err(mls_error)?;
        Ok(MlsCommitResultFfi {
            commit: result.commit,
        })
    }

    /// Creates a self-removal proposal for another member to commit.
    pub fn propose_self_remove(&self, identity: Arc<LocalIdentity>) -> Result<Vec<u8>, FfiError> {
        let mut client = self.lock()?;
        client
            .propose_self_remove(&identity.identity)
            .map_err(mls_error)
    }

    /// Commits all pending proposals and returns the commit for the group.
    pub fn commit_pending_proposals(
        &self,
        identity: Arc<LocalIdentity>,
    ) -> Result<MlsCommitResultFfi, FfiError> {
        let mut client = self.lock()?;
        let result = client
            .commit_pending_proposals(&identity.identity)
            .map_err(mls_error)?;
        Ok(MlsCommitResultFfi {
            commit: result.commit,
        })
    }

    /// Deletes local MLS state for a group (leave/re-add cleanup).
    pub fn forget_group(&self, group_id: Vec<u8>) -> Result<(), FfiError> {
        let group_id = mls_group_id(&group_id)?;
        let mut client = self.lock()?;
        client.forget_group(group_id).map_err(mls_error)
    }

    /// Joins the expected group from a TLS-serialized Welcome and selects it.
    ///
    /// Every leaf in the Welcome must carry a credential derived from its
    /// signing key, and the Welcome's group ID must equal `group_id`.
    pub fn join_from_welcome(
        &self,
        identity: Arc<LocalIdentity>,
        welcome: Vec<u8>,
        group_id: Vec<u8>,
    ) -> Result<(), FfiError> {
        let group_id = mls_group_id(&group_id)?;
        ensure_mls_size(&welcome, MLS_MAX_WELCOME_BYTES, "MLS welcome")?;
        let mut client = self.lock()?;
        client
            .join_from_welcome(&identity.identity, &welcome, group_id)
            .map_err(mls_error)
    }

    /// Encrypts an application payload in the active group.
    pub fn create_message(
        &self,
        identity: Arc<LocalIdentity>,
        payload: Vec<u8>,
    ) -> Result<Vec<u8>, FfiError> {
        let mut client = self.lock()?;
        client
            .create_message(&identity.identity, &payload)
            .map_err(mls_error)
    }

    /// Processes an inbound MLS message for the given group with no
    /// authorization policy.
    ///
    /// Explicit raw path for tests and low-level tooling only. It merges any
    /// structurally valid commit from a group member. Production clients MUST
    /// use [`Self::process_message_for_group_with_policy`] or
    /// [`Self::process_message_for_group_authorized`].
    pub fn process_message_for_group_unverified(
        &self,
        group_id: Vec<u8>,
        message: Vec<u8>,
    ) -> Result<MlsProcessedFfi, FfiError> {
        let group_id = mls_group_id(&group_id)?;
        ensure_mls_size(&message, MLS_MAX_MESSAGE_BYTES, "MLS message")?;
        let mut client = self.lock()?;
        let processed = client
            .process_message_for_group_unverified(group_id, &message)
            .map_err(mls_error)?;
        Ok(MlsProcessedFfi {
            application: processed.application,
            epoch_advanced: processed.epoch_advanced,
            sender: processed.sender,
        })
    }

    /// Processes an inbound MLS message and enforces the owner-only commit
    /// policy against the signed group owner's Syna ID.
    pub fn process_message_for_group_authorized(
        &self,
        group_id: Vec<u8>,
        message: Vec<u8>,
        commit_owner: Vec<u8>,
    ) -> Result<MlsProcessedFfi, FfiError> {
        let group_id = mls_group_id(&group_id)?;
        let owner = fixed_array::<16>(&commit_owner, "commit owner")?;
        ensure_mls_size(&message, MLS_MAX_MESSAGE_BYTES, "MLS message")?;
        let mut client = self.lock()?;
        let processed = client
            .process_message_for_group_authorized(group_id, &message, &owner)
            .map_err(mls_error)?;
        Ok(MlsProcessedFfi {
            application: processed.application,
            epoch_advanced: processed.epoch_advanced,
            sender: processed.sender,
        })
    }

    /// Processes an inbound MLS message under the verified signed group policy.
    ///
    /// `owner_id`, `admin_ids`, and `member_ids` are 16-byte credential
    /// identities from a verified signed group state. For commits,
    /// `member_ids` is the signed successor roster; for proposals it is the
    /// current signed roster. If `member_ids` is empty the call uses the
    /// weaker owner-only policy, which cannot check roster effects.
    pub fn process_message_for_group_with_policy(
        &self,
        group_id: Vec<u8>,
        message: Vec<u8>,
        owner_id: Vec<u8>,
        admin_ids: Vec<Vec<u8>>,
        member_ids: Vec<Vec<u8>>,
    ) -> Result<MlsProcessedFfi, FfiError> {
        let group_id = mls_group_id(&group_id)?;
        let owner = fixed_array::<16>(&owner_id, "group owner")?;
        let admins = admin_ids
            .iter()
            .map(|member| fixed_array::<16>(member, "group admin"))
            .collect::<Result<Vec<_>, _>>()?;
        let members = member_ids
            .iter()
            .map(|member| fixed_array::<16>(member, "group member"))
            .collect::<Result<Vec<_>, _>>()?;
        let policy = if members.is_empty() {
            syna_core::mls::MlsCommitPolicy::owner_only(owner)
        } else {
            syna_core::mls::MlsCommitPolicy::signed(owner, admins, members)
        };
        ensure_mls_size(&message, MLS_MAX_MESSAGE_BYTES, "MLS message")?;
        let mut client = self.lock()?;
        let processed = client
            .process_message_for_group_with_policy(group_id, &message, &policy)
            .map_err(mls_error)?;
        Ok(MlsProcessedFfi {
            application: processed.application,
            epoch_advanced: processed.epoch_advanced,
            sender: processed.sender,
        })
    }

    /// Selects an existing group as the active group.
    pub fn select_group(&self, group_id: Vec<u8>) -> Result<(), FfiError> {
        let group_id = mls_group_id(&group_id)?;
        let mut client = self.lock()?;
        client.select_group(group_id).map_err(mls_error)
    }

    /// Returns all group IDs in lexicographic order.
    ///
    /// Returns an empty list when the internal lock is poisoned.
    pub fn groups(&self) -> Vec<Vec<u8>> {
        match self.inner.lock() {
            Ok(client) => client.groups().into_iter().map(|id| id.to_vec()).collect(),
            Err(_) => Vec::new(),
        }
    }

    /// Returns the active group ID, if any.
    ///
    /// Returns `None` when the internal lock is poisoned.
    pub fn active_group(&self) -> Option<Vec<u8>> {
        self.inner
            .lock()
            .ok()
            .and_then(|client| client.active_group().map(|id| id.to_vec()))
    }

    /// Returns the current epoch of the active group.
    pub fn epoch(&self) -> Result<u64, FfiError> {
        let client = self.lock()?;
        client.epoch().map_err(mls_error)
    }

    /// Returns the credential identity of every member of the active group.
    pub fn members(&self) -> Result<Vec<Vec<u8>>, FfiError> {
        let client = self.lock()?;
        client.members().map_err(mls_error)
    }

    /// Returns the number of stored KeyPackages.
    ///
    /// Returns zero when the internal lock is poisoned.
    pub fn key_package_count(&self) -> u32 {
        match self.inner.lock() {
            Ok(client) => u32::try_from(client.key_package_count()).unwrap_or(u32::MAX),
            Err(_) => 0,
        }
    }

    /// Exports the complete MLS state as a secret snapshot.
    ///
    /// The snapshot contains private key material. Kotlin must encrypt it
    /// before writing it to durable storage.
    pub fn export_state(&self) -> Result<Vec<u8>, FfiError> {
        let client = self.lock()?;
        client.export_state().map_err(mls_error)
    }
}

/// Restores an MLS client from a snapshot produced by [`MlsHandle::export_state`].
#[uniffi::export]
pub fn mls_import_state(state: Vec<u8>) -> Result<Arc<MlsHandle>, FfiError> {
    let state = Zeroizing::new(state);
    let client = MlsClient::import_state(&state).map_err(mls_error)?;
    Ok(Arc::new(MlsHandle {
        inner: Mutex::new(client),
    }))
}

fn mls_group_id(bytes: &[u8]) -> Result<[u8; 16], FfiError> {
    fixed_array::<16>(bytes, "group ID")
}

fn ensure_mls_size(bytes: &[u8], max: usize, label: &str) -> Result<(), FfiError> {
    if bytes.len() > max {
        return Err(FfiError::input(format!(
            "{label} must be at most {max} bytes"
        )));
    }
    Ok(())
}

fn mls_error(error: MlsError) -> FfiError {
    match error {
        MlsError::UnsupportedStateVersion(version) => {
            FfiError::protocol(format!("unsupported MLS state version {version}"))
        }
        MlsError::MissingGroup => FfiError::protocol("no MLS group is loaded"),
        MlsError::MalformedState => FfiError::protocol("malformed MLS state"),
        MlsError::UnexpectedMessage => FfiError::protocol("unexpected MLS message type"),
        MlsError::UnauthorizedCommit => {
            FfiError::protocol("MLS commit is not authorized by the signed group owner or admins")
        }
        MlsError::SignedRosterMismatch => {
            FfiError::protocol("MLS message does not match the signed group membership")
        }
        MlsError::CannotRemoveOwner => {
            FfiError::protocol("MLS commit would remove the signed group owner")
        }
        MlsError::IdentityMismatch => {
            FfiError::protocol("MLS identity does not match the group credential")
        }
        MlsError::MemberTargetMismatch => {
            FfiError::protocol("MLS KeyPackage does not match the expected member")
        }
        MlsError::GroupMismatch => {
            FfiError::protocol("MLS Welcome does not match the expected group")
        }
        MlsError::UnauthorizedSender => {
            FfiError::protocol("MLS application sender is not a group member")
        }
        MlsError::MemberNotFound => FfiError::input("MLS member is not in the active group"),
        MlsError::EmptyMemberList => FfiError::input("MLS member list is empty"),
        MlsError::DuplicateMember => FfiError::input("MLS member list contains duplicates"),
        MlsError::PayloadTooLarge => FfiError::input("MLS payload is too large for padding"),
        MlsError::CannotRemoveSelf => {
            FfiError::input("use a self-remove proposal instead of removing yourself")
        }
        MlsError::OpenMls(_) | MlsError::Tls(_) | MlsError::Storage(_) | MlsError::Cbor(_) => {
            FfiError::protocol("MLS operation failed")
        }
    }
}

/// One HTTP response from the Rust TLS transport (ADR 0005, SRV-01).
#[cfg(feature = "rust-transport")]
#[derive(Clone, Debug, Record)]
pub struct RustTransportResponse {
    /// HTTP status code.
    pub status: u16,
    /// Response body bytes, bounded to 1 MiB by the transport.
    pub body: Vec<u8>,
}

/// A pinned TLS 1.3 connection that exposes an RFC 9266 exporter.
///
/// This is the minimal surface Android needs to move authentication onto the
/// Rust transport without touching the OkHttp path:
///
/// 1. `connect(host, port, pinned_fingerprint)`,
/// 2. `get("/v1/server")` to obtain the server nonce,
/// 3. `exporter(nonce)` to derive the channel binding,
/// 4. `sign_auth(..., exporter)` on the local identity,
/// 5. `post_json("/v1/auth", body)` on the **same** object and connection.
///
/// Every method blocks the calling thread on a private Tokio runtime; call it
/// from a background/IO dispatcher, never from a UI thread. The connecting
/// fingerprint mismatch is reported as [`FfiError::Protocol`] before any HTTP
/// request is written.
#[cfg(feature = "rust-transport")]
#[derive(Object)]
pub struct RustTransport {
    // `stream` is declared first so it drops before the runtime that drives it.
    stream: Mutex<syna_core::transport::TlsTransport>,
    runtime: Arc<tokio::runtime::Runtime>,
}

#[cfg(feature = "rust-transport")]
#[uniffi::export]
impl RustTransport {
    /// Opens a pinned TLS 1.3 connection.
    ///
    /// `pinned_fingerprint` is the SHA-256 of the relay certificate DER, the
    /// same value `GET /v1/server` publishes.
    #[uniffi::constructor]
    pub fn connect(
        host: String,
        port: u16,
        pinned_fingerprint: Vec<u8>,
    ) -> Result<Arc<Self>, FfiError> {
        let pin = fixed_array::<32>(&pinned_fingerprint, "pinned certificate fingerprint")?;
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .map_err(|error| {
                FfiError::protocol(format!("could not start the TLS runtime: {error}"))
            })?;
        let stream = runtime
            .block_on(syna_core::transport::TlsTransport::connect(
                &host, port, pin,
            ))
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        Ok(Arc::new(Self {
            stream: Mutex::new(stream),
            runtime: Arc::new(runtime),
        }))
    }

    /// Returns the negotiated key-exchange group, e.g. `X25519MLKEM768`.
    pub fn negotiated_group(&self) -> Result<String, FfiError> {
        let stream = self
            .stream
            .lock()
            .map_err(|_| FfiError::protocol("Rust transport lock poisoned"))?;
        stream
            .negotiated_group()
            .ok_or_else(|| FfiError::protocol("TLS connection negotiated no key-exchange group"))
    }

    /// Derives the 32-byte exporter for `context` on this connection.
    ///
    /// Use the server nonce from `GET /v1/server` as `context`, then pass the
    /// result to `LocalIdentity.sign_auth` in place of the certificate pin.
    pub fn exporter(&self, context: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let stream = self
            .stream
            .lock()
            .map_err(|_| FfiError::protocol("Rust transport lock poisoned"))?;
        stream
            .exporter(&context)
            .map(|exporter| exporter.to_vec())
            .map_err(|error| FfiError::protocol(error.to_string()))
    }

    /// Issues `GET path` on the open connection.
    pub fn get(&self, path: String) -> Result<RustTransportResponse, FfiError> {
        let mut stream = self
            .stream
            .lock()
            .map_err(|_| FfiError::protocol("Rust transport lock poisoned"))?;
        let response = self
            .runtime
            .block_on(stream.get(&path))
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        Ok(RustTransportResponse {
            status: response.status,
            body: response.body,
        })
    }

    /// Issues `GET path` with the client's capability offer on the open
    /// connection.
    ///
    /// The relay serves PQ-04 v2 documents only to a client that offers
    /// `pq-signatures` here; an empty string keeps the classic response.
    pub fn get_with_capabilities(
        &self,
        path: String,
        capabilities: String,
    ) -> Result<RustTransportResponse, FfiError> {
        let mut stream = self
            .stream
            .lock()
            .map_err(|_| FfiError::protocol("Rust transport lock poisoned"))?;
        let response = self
            .runtime
            .block_on(
                stream.get_with_headers(&path, &[("x-syna-capabilities", capabilities.as_str())]),
            )
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        Ok(RustTransportResponse {
            status: response.status,
            body: response.body,
        })
    }

    /// Issues `POST path` with a JSON body on the open connection.
    pub fn post_json(
        &self,
        path: String,
        body: Vec<u8>,
    ) -> Result<RustTransportResponse, FfiError> {
        let mut stream = self
            .stream
            .lock()
            .map_err(|_| FfiError::protocol("Rust transport lock poisoned"))?;
        let response = self
            .runtime
            .block_on(stream.post_json(&path, &body))
            .map_err(|error| FfiError::protocol(error.to_string()))?;
        Ok(RustTransportResponse {
            status: response.status,
            body: response.body,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: u64 = 1_000_000;

    fn server_hex() -> String {
        hex(&[9_u8; 16])
    }

    fn identity(name: &str) -> Arc<LocalIdentity> {
        create_local_identity(name.to_owned(), NOW).unwrap()
    }

    #[test]
    fn identity_pin_advances_and_rejects_attacks() {
        use syna_core::identity::Identity;

        let signing = [7_u8; 32];
        let identity = Identity::from_secrets(signing, [8_u8; 32]);
        let doc1 = identity
            .document_v2("A", None, 1, 1)
            .unwrap()
            .to_bytes()
            .unwrap();
        let doc2 = identity
            .document_v2("B", None, 2, 2)
            .unwrap()
            .to_bytes()
            .unwrap();
        let equivocation = identity
            .document_v2("C", None, 2, 2)
            .unwrap()
            .to_bytes()
            .unwrap();
        let rotated = Identity::from_secrets(signing, [9_u8; 32])
            .document_v2("D", None, 3, 3)
            .unwrap()
            .to_bytes()
            .unwrap();

        let pinned = advance_identity_pin(None, doc1.clone(), false).unwrap();
        assert!(pinned.accepted);
        assert_eq!(pinned.outcome, "pinned");
        assert_eq!(pinned.document, doc1);

        let updated = advance_identity_pin(Some(doc1.clone()), doc2.clone(), false).unwrap();
        assert!(updated.accepted);
        assert_eq!(updated.outcome, "profile_updated");

        let rollback = advance_identity_pin(Some(doc2.clone()), doc1, false).unwrap();
        assert!(!rollback.accepted);
        assert_eq!(rollback.outcome, "rollback");
        assert_eq!(rollback.document, doc2);

        let equivocal = advance_identity_pin(Some(doc2.clone()), equivocation, false).unwrap();
        assert!(!equivocal.accepted);
        assert_eq!(equivocal.outcome, "equivocation");
        assert_eq!(equivocal.document, doc2);

        let changed = advance_identity_pin(Some(doc2.clone()), rotated, false).unwrap();
        assert!(!changed.accepted);
        assert_eq!(changed.outcome, "identity_changed");

        let v1 = identity
            .document("A", None, 1, 1)
            .unwrap()
            .to_bytes()
            .unwrap();
        let v2_same_profile = identity
            .document_v2("A", None, 1, 1)
            .unwrap()
            .to_bytes()
            .unwrap();
        let v1_pinned = advance_identity_pin(None, v1.clone(), false).unwrap();
        assert!(v1_pinned.accepted);
        let upgraded = advance_identity_pin(Some(v1), v2_same_profile, true).unwrap();
        assert!(upgraded.accepted);
        assert_eq!(upgraded.outcome, "pq_upgraded");
    }

    #[test]
    fn identity_restore_round_trip() {
        let identity = identity("Mei");
        let secrets = identity.secrets_for_storage().unwrap();
        let restored = restore_local_identity(
            secrets.signing_seed,
            secrets.dh_secret,
            secrets.identity_doc,
            secrets.identity_doc_v2,
        )
        .unwrap();
        assert_eq!(restored.syna_id_hex(), identity.syna_id_hex());
        assert_eq!(restored.syna_id_human(), identity.syna_id_human());
        assert!(restored.syna_id_human().starts_with("syna:"));
    }

    /// PQ-04: both identity documents are stored and the FFI enforces the
    /// sticky upgrade without Kotlin touching ML-DSA-65.
    #[test]
    fn pq04_identity_documents_are_stored_and_verified() {
        let me = identity("Mei");
        let v1 = me.identity_doc().unwrap();
        let v2 = me.identity_doc_v2().unwrap();
        let growth = v2.len() - v1.len();
        assert!(
            (5_250..=5_400).contains(&growth),
            "v2 adds the documented ML-DSA-65 material, measured {growth}"
        );

        // Compatibility accepts v1; required mode refuses it as a downgrade.
        assert!(!verify_identity_doc(v1.clone()).unwrap().pq_signatures);
        assert!(
            verify_identity_doc_v2(v2.clone(), true)
                .unwrap()
                .pq_signatures
        );
        assert!(verify_identity_doc_v2(v1.clone(), true).is_err());
        assert!(
            !verify_identity_doc_v2(v1.clone(), false)
                .unwrap()
                .pq_signatures
        );

        // Removing the ML-DSA-65 signature fails closed.
        let mut tampered = v2.clone();
        let last = tampered.len() - 1;
        tampered[last] ^= 1;
        assert!(verify_identity_doc_v2(tampered, false).is_err());

        // Restoring keeps both documents; a v2 that does not match v1 fails.
        let secrets = me.secrets_for_storage().unwrap();
        assert_eq!(secrets.identity_doc_v2.as_deref(), Some(v2.as_slice()));
        let restored = restore_local_identity(
            secrets.signing_seed,
            secrets.dh_secret,
            v1.clone(),
            Some(v2.clone()),
        )
        .unwrap();
        assert_eq!(restored.identity_doc_v2().unwrap(), v2);
        let other = identity("Other");
        assert!(
            restore_local_identity(
                crypto::random_bytes::<32>().unwrap().to_vec(),
                crypto::random_bytes::<32>().unwrap().to_vec(),
                v1,
                Some(other.identity_doc_v2().unwrap()),
            )
            .is_err()
        );
    }

    /// PQ-04: a dual-signed v2 bundle verifies through the FFI and a v1 bundle
    /// is refused once the caller requires the capability.
    #[test]
    fn pq04_prekey_bundle_verification_rejects_v1_after_upgrade() {
        use syna_core::prekey::{
            PQ_ONE_TIME_PREKEY_ID_FLAG, PqOneTimePreKeyRecord, PqSignedPreKeyRecord,
        };

        let identity = Identity::generate().unwrap();
        let server = [9_u8; 16];
        let doc = identity.document_v2("Bob", None, 0, 10).unwrap();
        let spk = SignedPreKeyRecord::create_v2(&identity, 1, 10, 1_000_000).unwrap();
        let pqspk = PqSignedPreKeyRecord::create_v2(&identity, 2, 10, 1_000_000).unwrap();
        let pqopk =
            PqOneTimePreKeyRecord::create_v2(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 3).unwrap();
        let mut bundle = PreKeyBundle {
            version: syna_core::prekey::PREKEY_BUNDLE_VERSION_V2,
            syna_id: identity.syna_id(),
            device_id: 0,
            identity_doc: doc.to_bytes().unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: None,
            server_id: server,
            pq_signed_prekey: Some(pqspk.public.clone()),
            pq_one_time_prekey: Some(pqopk.public.clone()),
        };
        let bytes = bundle.to_bytes().unwrap();
        let info = verify_prekey_bundle_v2(bytes.clone(), hex(&server), 20, true).unwrap();
        assert!(info.pq_signatures);
        assert_eq!(info.syna_id_hex, identity.syna_id().to_hex());

        // A dropped PQ-OPK signature fails closed even in compatibility mode.
        let mut stripped = bundle.clone();
        stripped.pq_one_time_prekey.as_mut().unwrap().pq_signature = None;
        assert!(verify_prekey_bundle(stripped.to_bytes().unwrap(), hex(&server), 20).is_err());

        // A v1 bundle is a downgrade once the peer promoted.
        bundle.version = syna_core::prekey::PREKEY_BUNDLE_VERSION;
        bundle.identity_doc = identity
            .document("Bob", None, 0, 10)
            .unwrap()
            .to_bytes()
            .unwrap();
        bundle.pq_signed_prekey = None;
        bundle.pq_one_time_prekey = None;
        bundle.signed_prekey = SignedPreKeyRecord::create(&identity, 1, 10, 1_000_000)
            .unwrap()
            .public;
        let v1_bytes = bundle.to_bytes().unwrap();
        assert!(verify_prekey_bundle(v1_bytes.clone(), hex(&server), 20).is_ok());
        assert!(verify_prekey_bundle_v2(v1_bytes, hex(&server), 20, true).is_err());
    }

    /// PQ-02/PQ-03: the client generates a v2 bundle plus a PQ one-time prekey
    /// batch, both verify, and a real PQXDH session establishes end to end.
    #[test]
    fn pq02_v2_prekeys_round_trip_and_session_establish() {
        use syna_core::prekey::PqOneTimePreKey;

        let alice = identity("Alice");
        let bob = identity("Bob");
        let server = server_hex();
        let first_pq_opk = PQ_ONE_TIME_PREKEY_ID_FLAG | 10;
        let material = bob
            .create_prekeys_v2(server.clone(), 1, 2, 3, first_pq_opk, 3, NOW, 1_000_000)
            .unwrap();

        // Every PQ-OPK in the additive batch is a canonical public record with
        // both signatures over the v2 transcript.
        let doc = IdentityDoc::from_bytes(
            &PreKeyBundle::from_bytes(&material.bundle)
                .unwrap()
                .identity_doc,
        )
        .unwrap();
        let pq_public = doc.pq_public_key().unwrap();
        assert_eq!(material.pq_one_time_prekeys.len(), 3);
        for expected in 0..3_u32 {
            let item = &material.pq_one_time_prekeys[usize::try_from(expected).unwrap()];
            assert_eq!(item.id, first_pq_opk + expected);
            let value = syna_core::cbor::decode(&item.public).unwrap();
            let prekey = PqOneTimePreKey::from_value(&value).unwrap();
            prekey
                .verify_v2(&doc.signing_public, pq_public, bob.document.syna_id(), 0)
                .unwrap();
        }

        // The bundle is a v2 bundle and verifies under the sticky policy.
        let info =
            verify_prekey_bundle_v2(material.bundle.clone(), server.clone(), NOW, true).unwrap();
        assert!(info.pq_signatures);
        assert_eq!(info.syna_id_hex, bob.syna_id_hex());

        // A later pool refill re-signs only the additive PQ batch and keeps the
        // v2 bundle shape.
        let refill = bob
            .refill_pq_one_time_prekeys(
                material.bundle.clone(),
                server.clone(),
                PQ_ONE_TIME_PREKEY_ID_FLAG | 20,
                2,
            )
            .unwrap();
        assert_eq!(refill.pq_one_time_prekeys.len(), 2);
        let refill_info =
            verify_prekey_bundle_v2(refill.bundle.clone(), server.clone(), NOW, true).unwrap();
        assert!(refill_info.pq_signatures);

        // Alice initiates with the v2 bundle; Bob accepts with the exact
        // generated secrets, and the suite-2 ratchet carries a message.
        let initiation =
            initiate_pqxdh_session(alice.clone(), material.bundle.clone(), server.clone(), NOW)
                .unwrap();
        let pq_one_time_secret = material
            .pq_one_time_prekeys
            .iter()
            .find(|item| item.id == first_pq_opk)
            .map(|item| item.secret.clone())
            .expect("inline PQ-OPK secret");
        let pq_one_time_public = material
            .pq_one_time_prekeys
            .iter()
            .find(|item| item.id == first_pq_opk)
            .map(|item| item.public.clone())
            .expect("inline PQ-OPK public record");
        let pq_one_time_secret_for_replay = pq_one_time_secret.clone();
        let pq_one_time_public_for_replay = pq_one_time_public.clone();
        let bob_session = accept_session(
            bob.clone(),
            material.bundle.clone(),
            server.clone(),
            material.signed_prekey_secret.clone(),
            material.one_time_prekey_secret.clone(),
            None,
            Some(material.pq_signed_prekey_secret.clone()),
            Some(pq_one_time_secret),
            Some(pq_one_time_public),
            initiation.envelope(),
            NOW,
            None,
        )
        .unwrap();
        assert_eq!(initiation.session().suite().unwrap(), SUITE_HYBRID);
        assert_eq!(bob_session.suite().unwrap(), SUITE_HYBRID);
        let envelope = initiation
            .session()
            .encrypt(b"pqxdh round trip".to_vec(), NOW + 1)
            .unwrap();
        assert_eq!(
            bob_session.decrypt(envelope).unwrap(),
            b"pqxdh round trip".to_vec()
        );

        // Replaying the init against the established suite-2 session is
        // idempotently refused, not accepted as a replacement.
        let replay = accept_session(
            bob.clone(),
            material.bundle.clone(),
            server.clone(),
            material.signed_prekey_secret.clone(),
            material.one_time_prekey_secret.clone(),
            None,
            Some(material.pq_signed_prekey_secret.clone()),
            Some(pq_one_time_secret_for_replay),
            Some(pq_one_time_public_for_replay),
            initiation.envelope(),
            NOW + 1,
            Some(bob_session.state_bytes().unwrap()),
        );
        assert!(matches!(replay, Err(FfiError::InitReplay)));

        // The dual-signed v2 update transcript covers both signatures.
        let digest = syna_core::crypto::sha256(&material.bundle);
        let signature = bob
            .sign_prekey_update_v2(
                server.clone(),
                vec![4_u8; 32],
                "prekey".to_owned(),
                digest.to_vec(),
                false,
            )
            .unwrap();
        assert_eq!(signature.ed25519.len(), 64);
        assert!(!signature.pq.is_empty());
    }

    /// PQ-04: server profiles and hellos are dual-signed and a v1 artifact is
    /// refused after promotion.
    #[test]
    fn pq04_server_profile_and_hello_require_both_signatures() {
        use syna_core::server_identity::ServerIdentity;

        let server = ServerIdentity::from_seed(&[7_u8; 32]);
        let v2 = ServerProfile::new_v2(&server, "Syna", None, 1, 1).unwrap();
        let info =
            verify_server_profile_v2(v2.to_bytes().unwrap(), server.public_bytes().to_vec(), true)
                .unwrap();
        assert!(info.pq_signatures);
        let mut v1 = ServerProfile::new(server.server_id(), "Syna", None, 1, 1).unwrap();
        v1.sign(&server).unwrap();
        assert!(
            verify_server_profile_v2(v1.to_bytes().unwrap(), server.public_bytes().to_vec(), true)
                .is_err()
        );
        assert!(
            verify_server_profile(v1.to_bytes().unwrap(), server.public_bytes().to_vec()).is_ok()
        );

        let nonce = [4_u8; 32];
        let fingerprint = [5_u8; 32];
        let server_id = server.server_id();
        let server_pub = server.public_bytes();
        let pq_public = server.pq_public_bytes();
        let hello_v2 = ServerHello {
            server_id: &server_id,
            server_pub: &server_pub,
            nonce: &nonce,
            tls_fingerprint: Some(&fingerprint),
            client_challenge: None,
            pq_public_key: Some(&pq_public),
        };
        let payload = hello_v2.signing_bytes().unwrap();
        let signature = server.sign("server-hello", &payload);
        let pq_signature = server.sign_pq("server-hello-v2-pq", &payload);
        assert!(
            verify_server_hello_v2(
                server_pub.to_vec(),
                server_id.to_vec(),
                nonce.to_vec(),
                hex(&fingerprint),
                String::new(),
                pq_public.to_vec(),
                signature.to_vec(),
                pq_signature.to_vec(),
                true,
            )
            .unwrap()
        );

        // A classic hello is refused once the relay is expected to be promoted.
        let hello_v1 = ServerHello {
            pq_public_key: None,
            ..hello_v2
        };
        let v1_payload = hello_v1.signing_bytes().unwrap();
        assert!(
            verify_server_hello_v2(
                server_pub.to_vec(),
                server_id.to_vec(),
                nonce.to_vec(),
                hex(&fingerprint),
                String::new(),
                Vec::new(),
                server.sign("server-hello", &v1_payload).to_vec(),
                Vec::new(),
                true,
            )
            .is_err()
        );
        assert!(
            verify_server_hello_v2(
                server_pub.to_vec(),
                server_id.to_vec(),
                nonce.to_vec(),
                hex(&fingerprint),
                String::new(),
                Vec::new(),
                server.sign("server-hello", &v1_payload).to_vec(),
                Vec::new(),
                false,
            )
            .is_ok()
        );
    }

    #[test]
    fn admission_bridge_signs_and_validates_inputs() {
        let identity = identity("Admission");
        let server_id = [7_u8; 16];
        let nonce = [8_u8; 32];
        let invite_id = [9_u8; 16];
        let bundle_sha256 = [10_u8; 32];

        let signature = sign_admission(
            identity.clone(),
            server_id.to_vec(),
            nonce.to_vec(),
            "invite".to_owned(),
            Some(invite_id.to_vec()),
            bundle_sha256.to_vec(),
        )
        .unwrap();
        assert_eq!(signature.len(), 64);
        let public: [u8; 32] = identity.signing_public().try_into().unwrap();
        let signature: [u8; 64] = signature.try_into().unwrap();
        AdmissionTranscript {
            server_id: &server_id,
            nonce: &nonce,
            mode: AdmissionMode::Invite,
            invite_id: Some(&invite_id),
            bundle_sha256: &bundle_sha256,
        }
        .verify(&public, &signature)
        .unwrap();

        let setup_signature = sign_admission(
            identity.clone(),
            server_id.to_vec(),
            nonce.to_vec(),
            "setup".to_owned(),
            None,
            bundle_sha256.to_vec(),
        )
        .unwrap();
        assert_eq!(setup_signature.len(), 64);
        assert!(
            sign_admission(
                identity.clone(),
                vec![0_u8; 15],
                nonce.to_vec(),
                "setup".to_owned(),
                None,
                bundle_sha256.to_vec(),
            )
            .is_err()
        );
        assert!(
            sign_admission(
                identity.clone(),
                server_id.to_vec(),
                vec![0_u8; 31],
                "setup".to_owned(),
                None,
                bundle_sha256.to_vec(),
            )
            .is_err()
        );
        assert!(
            sign_admission(
                identity.clone(),
                server_id.to_vec(),
                nonce.to_vec(),
                "unknown".to_owned(),
                None,
                bundle_sha256.to_vec(),
            )
            .is_err()
        );
        assert!(
            sign_admission(
                identity,
                server_id.to_vec(),
                nonce.to_vec(),
                "invite".to_owned(),
                Some(vec![0_u8; 15]),
                bundle_sha256.to_vec(),
            )
            .is_err()
        );
    }

    #[test]
    fn secret_ffi_records_redact_debug_output() {
        let seed = vec![0xAB_u8; 32];
        let secrets = IdentitySecrets {
            signing_seed: seed.clone(),
            dh_secret: vec![0xCD_u8; 32],
            identity_doc: vec![0x01_u8; 4],
            identity_doc_v2: None,
        };
        let debug = format!("{secrets:?}");
        assert!(debug.contains("[redacted]"));
        assert!(
            !debug.contains("171"),
            "seed bytes must not be printed: {debug}"
        );
        assert!(
            !debug.contains("205"),
            "DH bytes must not be printed: {debug}"
        );

        let material = PreKeyMaterial {
            bundle: vec![0x02_u8; 8],
            signed_prekey_id: 1,
            signed_prekey_secret: seed,
            one_time_prekey_id: Some(2),
            one_time_prekey_secret: Some(vec![0xEF_u8; 32]),
            one_time_prekey_public: Some(vec![0x03_u8; 8]),
        };
        let debug = format!("{material:?}");
        assert!(debug.contains("[redacted]"));
        assert!(
            !debug.contains("171"),
            "prekey secret must not be printed: {debug}"
        );
        assert!(
            !debug.contains("239"),
            "OPK secret must not be printed: {debug}"
        );

        let prepared = PreparedEnvelopeFfi {
            envelope: vec![0x11_u8; 4],
            next_state: vec![0x42_u8; 32],
            message_id_hex: "00".repeat(16),
        };
        let debug = format!("{prepared:?}");
        assert!(debug.contains("[redacted]"));
        assert!(
            !debug.contains("66"),
            "session state must not be printed: {debug}"
        );

        let encrypted = EncryptedBlobFfi {
            key: vec![0x33_u8; 32],
            nonce_prefix: vec![0x44_u8; 4],
            ciphertext: vec![0x55_u8; 8],
            plaintext_sha256: vec![0x66_u8; 32],
            plaintext_size: 1,
            ciphertext_size: 9,
        };
        let debug = format!("{encrypted:?}");
        assert!(debug.contains("[redacted]"));
        assert!(
            !debug.contains("51") && !debug.contains("68"),
            "blob key material must not be printed: {debug}"
        );

        let finish = BlobEncryptionFfi {
            key: vec![0x77_u8; 32],
            nonce_prefix: vec![0x88_u8; 4],
            plaintext_sha256: vec![0x99_u8; 32],
            plaintext_size: 1,
            ciphertext_size: 9,
            final_chunk: None,
        };
        let debug = format!("{finish:?}");
        assert!(debug.contains("[redacted]"));
        assert!(
            !debug.contains("119") && !debug.contains("136"),
            "streaming blob keys must not be printed: {debug}"
        );

        let attachment = AttachmentInfo {
            blob_id: vec![0x01_u8; 16],
            key: vec![0xAA_u8; 32],
            nonce_prefix: vec![0xBB_u8; 4],
            plaintext_size: 1,
            ciphertext_size: 9,
            plaintext_sha256: vec![0xCC_u8; 32],
            mime: "image/jpeg".to_owned(),
            file_name: None,
            duration_ms: None,
        };
        let debug = format!("{attachment:?}");
        assert!(debug.contains("[redacted]"));
        assert!(
            !debug.contains("170") && !debug.contains("187"),
            "attachment key material must not be printed: {debug}"
        );
    }

    #[test]
    fn ffi_handshake_and_state_round_trip() {
        let alice = identity("Alice")
            .update_avatar(vec![3_u8; 16], vec![4_u8; 32])
            .unwrap();
        let bob = identity("Bob");
        let bob_prekeys = bob.create_prekeys(server_hex(), 1, 2, NOW, 60_000).unwrap();
        let peer = verify_prekey_bundle(bob_prekeys.bundle.clone(), server_hex(), NOW).unwrap();
        assert_eq!(peer.display_name, "Bob");
        assert_eq!(peer.syna_id_hex, bob.syna_id_hex());
        assert_eq!(peer.profile_version, 0);

        let initiation =
            initiate_session(alice.clone(), bob_prekeys.bundle.clone(), server_hex(), NOW).unwrap();
        let info = inspect_envelope(initiation.envelope()).unwrap();
        assert_eq!(info.kind, "init");
        assert_eq!(info.sender_id_hex, alice.syna_id_hex());
        assert_eq!(info.sender_display_name.as_deref(), Some("Alice"));
        assert_eq!(
            info.sender_avatar_id.as_deref(),
            Some([3_u8; 16].as_slice())
        );
        assert_eq!(
            info.sender_avatar_hash.as_deref(),
            Some([4_u8; 32].as_slice())
        );
        assert!(info.uses_one_time_prekey);
        let bob_session = accept_session(
            bob.clone(),
            bob_prekeys.bundle.clone(),
            server_hex(),
            bob_prekeys.signed_prekey_secret,
            bob_prekeys.one_time_prekey_secret,
            None,
            None,
            None,
            None,
            initiation.envelope(),
            NOW,
            None,
        )
        .unwrap();
        let alice_session = initiation.session();
        let message = alice_session.encrypt(b"hello".to_vec(), NOW).unwrap();
        assert_eq!(bob_session.decrypt(message).unwrap(), b"hello");
        let reply = bob_session.encrypt(b"hi".to_vec(), NOW).unwrap();
        assert_eq!(alice_session.decrypt(reply).unwrap(), b"hi");

        let snapshot = alice_session.state_bytes().unwrap();
        let restored = RatchetSession::from_state_bytes(snapshot).unwrap();
        assert_eq!(restored.peer_id_hex().unwrap(), bob.syna_id_hex());
        assert_eq!(
            restored.session_id_hex().unwrap(),
            alice_session.session_id_hex().unwrap()
        );
        let next = restored.encrypt(b"after restart".to_vec(), NOW).unwrap();
        assert_eq!(bob_session.decrypt(next).unwrap(), b"after restart");
    }

    #[test]
    fn ffi_v2_session_uses_wrapped_headers_end_to_end() {
        let caps = "header-confidentiality,session-rekey".to_owned();
        let alice = identity("Alice V2");
        let bob = identity("Bob V2");
        let bob_prekeys = bob
            .create_prekeys(server_hex(), 31, 32, NOW, 60_000)
            .unwrap();

        let initiation = initiate_session_v2(
            alice.clone(),
            bob_prekeys.bundle.clone(),
            server_hex(),
            NOW,
            caps.clone(),
            0,
        )
        .unwrap();
        assert!(is_envelope_v2(initiation.envelope()).unwrap());
        let info = inspect_envelope_v2(bob.clone(), initiation.envelope()).unwrap();
        assert_eq!(info.kind, "init");
        assert!(info.header_confidential);
        assert_eq!(info.sender_id_hex, alice.syna_id_hex());
        assert_eq!(info.sender_display_name.as_deref(), Some("Alice V2"));

        let bob_session = accept_session_v2(
            bob.clone(),
            bob_prekeys.bundle.clone(),
            server_hex(),
            bob_prekeys.signed_prekey_secret.clone(),
            bob_prekeys.one_time_prekey_secret.clone(),
            None,
            None,
            None,
            None,
            initiation.envelope(),
            NOW,
            None,
            caps.clone(),
        )
        .unwrap();
        let alice_session = initiation.session();
        assert!(alice_session.header_confidentiality().unwrap());
        assert!(bob_session.header_confidentiality().unwrap());

        // Every send path follows the session layout, including receipts and
        // typing, and the prepared record carries the unlinkable message id.
        let prepared = alice_session
            .prepare_encrypt(b"sealed".to_vec(), NOW + 1)
            .unwrap();
        assert!(is_envelope_v2(prepared.envelope.clone()).unwrap());
        assert_eq!(prepared.message_id_hex.len(), 32);
        assert_eq!(
            bob_session
                .decrypt_v2(bob.clone(), prepared.envelope.clone())
                .unwrap(),
            b"sealed"
        );
        // A v2 session refuses the v1 decrypt path rather than guessing.
        assert!(matches!(
            bob_session.decrypt(prepared.envelope),
            Err(FfiError::Protocol { .. })
        ));

        let receipt = alice_session
            .encrypt_receipt(vec![vec![7_u8; 16]], NOW + 2)
            .unwrap();
        assert!(is_envelope_v2(receipt.clone()).unwrap());
        assert_eq!(
            bob_session
                .decrypt_receipt_v2(bob.clone(), receipt)
                .unwrap(),
            vec![vec![7_u8; 16]]
        );

        let typing = alice_session.encrypt_typing(NOW + 3).unwrap();
        assert!(is_envelope_v2(typing.clone()).unwrap());
        assert!(
            bob_session
                .decrypt_v2(bob.clone(), typing)
                .unwrap()
                .is_empty()
        );

        // A rekey keeps the v2 layout; there is no downgrade to a plaintext
        // header after the session is past its bound.
        let rekey = initiate_rekey_session_v2(
            alice.clone(),
            bob_prekeys.bundle.clone(),
            server_hex(),
            NOW + 4,
            caps.clone(),
            alice_session.state_bytes().unwrap(),
            0,
        )
        .unwrap();
        assert!(is_envelope_v2(rekey.envelope()).unwrap());
        let bob_rekeyed = accept_rekey_session_v2(
            bob.clone(),
            bob_prekeys.bundle.clone(),
            server_hex(),
            bob_prekeys.signed_prekey_secret,
            bob_prekeys.one_time_prekey_secret,
            None,
            None,
            None,
            None,
            rekey.envelope(),
            NOW + 4,
            bob_session.state_bytes().unwrap(),
            caps,
        )
        .unwrap();
        assert!(bob_rekeyed.header_confidentiality().unwrap());
        let after = rekey
            .session()
            .prepare_encrypt(b"after rekey".to_vec(), NOW + 5)
            .unwrap();
        assert_eq!(
            bob_rekeyed.decrypt_v2(bob, after.envelope).unwrap(),
            b"after rekey"
        );
    }

    #[test]
    fn ffi_rekey_replaces_the_session_and_maps_errors() {
        let alice = identity("Alice Rekey");
        let bob = identity("Bob Rekey");
        let bob_prekeys = bob
            .create_prekeys(server_hex(), 21, 22, NOW, 60_000)
            .unwrap();
        let initiation =
            initiate_session(alice.clone(), bob_prekeys.bundle.clone(), server_hex(), NOW).unwrap();
        let info = inspect_envelope(initiation.envelope()).unwrap();
        assert!(!info.rekey, "an ordinary init must not carry the marker");
        assert_eq!(info.suite, 1);

        let bob_session = accept_session(
            bob.clone(),
            bob_prekeys.bundle.clone(),
            server_hex(),
            bob_prekeys.signed_prekey_secret.clone(),
            bob_prekeys.one_time_prekey_secret.clone(),
            None,
            None,
            None,
            None,
            initiation.envelope(),
            NOW,
            None,
        )
        .unwrap();
        let alice_session = initiation.session();
        assert!(!alice_session.rekey_required(NOW).unwrap());
        assert_eq!(
            alice_session.lifetime().unwrap().established_at_ms,
            NOW,
            "the timer starts at the accepted SESSION_INIT"
        );

        let policy = session_lifetime_policy();
        assert_eq!(policy.max_age_ms, 30 * 24 * 60 * 60 * 1_000);
        assert_eq!(policy.max_messages, 10_000);
        assert_eq!(policy.max_bytes, 8 * 1024 * 1024 * 1024);

        // A peer without the capability is a typed error, not a silent rekey.
        assert!(matches!(
            initiate_rekey_session(
                alice.clone(),
                bob_prekeys.bundle.clone(),
                server_hex(),
                NOW + 1,
                String::new(),
                alice_session.state_bytes().unwrap(),
            ),
            Err(FfiError::RekeyNotNegotiated)
        ));

        let rekey = initiate_rekey_session(
            alice.clone(),
            bob_prekeys.bundle.clone(),
            server_hex(),
            NOW + 1,
            "session-rekey".to_owned(),
            alice_session.state_bytes().unwrap(),
        )
        .unwrap();
        let info = inspect_envelope(rekey.envelope()).unwrap();
        assert!(info.rekey, "the rekey marker must be explicit");
        assert_eq!(info.suite, 1);

        let new_bob = accept_rekey_session(
            bob.clone(),
            bob_prekeys.bundle.clone(),
            server_hex(),
            bob_prekeys.signed_prekey_secret.clone(),
            bob_prekeys.one_time_prekey_secret.clone(),
            None,
            None,
            None,
            None,
            rekey.envelope(),
            NOW + 1,
            bob_session.state_bytes().unwrap(),
            "session-rekey".to_owned(),
        )
        .unwrap();
        let new_alice = rekey.session();
        assert_ne!(
            new_alice.session_id_hex().unwrap(),
            alice_session.session_id_hex().unwrap()
        );
        let message = new_alice.encrypt(b"rekeyed".to_vec(), NOW + 2).unwrap();
        assert_eq!(new_bob.decrypt(message.clone()).unwrap(), b"rekeyed");
        assert!(
            bob_session.decrypt(message).is_err(),
            "the old session must reject new-session traffic"
        );

        // An unmarked init on the rekey accept path is rejected.
        assert!(matches!(
            accept_rekey_session(
                bob.clone(),
                bob_prekeys.bundle.clone(),
                server_hex(),
                bob_prekeys.signed_prekey_secret,
                bob_prekeys.one_time_prekey_secret,
                None,
                None,
                None,
                None,
                initiation.envelope(),
                NOW + 3,
                bob_session.state_bytes().unwrap(),
                "session-rekey".to_owned(),
            ),
            Err(FfiError::RekeyMarkerMissing)
        ));
    }

    #[test]
    fn prepared_encryption_restores_the_advanced_state_before_send() {
        let alice = identity("Alice Prepared");
        let bob = identity("Bob Prepared");
        let bob_prekeys = bob
            .create_prekeys(server_hex(), 11, 12, NOW, 60_000)
            .unwrap();
        let initiation =
            initiate_session(alice.clone(), bob_prekeys.bundle.clone(), server_hex(), NOW).unwrap();
        let bob_session = accept_session(
            bob.clone(),
            bob_prekeys.bundle,
            server_hex(),
            bob_prekeys.signed_prekey_secret,
            bob_prekeys.one_time_prekey_secret,
            None,
            None,
            None,
            None,
            initiation.envelope(),
            NOW,
            None,
        )
        .unwrap();
        let alice_session = initiation.session();

        // The caller persists the returned state before the network send, then
        // crashes. Restoring that state must not reuse the chain step.
        let prepared = alice_session
            .prepare_encrypt(b"persist me".to_vec(), NOW)
            .unwrap();
        assert_eq!(
            bob_session.decrypt(prepared.envelope.clone()).unwrap(),
            b"persist me"
        );
        let restored = RatchetSession::from_state_bytes(prepared.next_state.clone()).unwrap();
        let second = restored
            .prepare_encrypt(b"after crash".to_vec(), NOW + 1)
            .unwrap();
        assert_eq!(
            bob_session.decrypt(second.envelope).unwrap(),
            b"after crash"
        );

        // The same explicit-state path serves typing and receipt kinds.
        let typing = restored
            .prepare_encrypt_kind("typing".to_owned(), Vec::new(), NOW + 2)
            .unwrap();
        assert_eq!(
            bob_session.decrypt(typing.envelope).unwrap(),
            Vec::<u8>::new()
        );
        assert!(
            restored
                .prepare_encrypt_kind("init".to_owned(), Vec::new(), NOW)
                .is_err()
        );
    }

    #[test]
    fn spk_only_bundle_still_handshakes() {
        let alice = identity("Alice");
        let bob = identity("Bob");
        let bob_prekeys = bob.create_prekeys(server_hex(), 3, 4, NOW, 60_000).unwrap();
        let mut bundle = PreKeyBundle::from_bytes(&bob_prekeys.bundle).unwrap();
        bundle.one_time_prekey = None;
        let bundle_bytes = bundle.to_bytes().unwrap();
        let initiation = initiate_session(alice, bundle_bytes, server_hex(), NOW).unwrap();
        let bob_session = accept_session(
            bob,
            bob_prekeys.bundle,
            server_hex(),
            bob_prekeys.signed_prekey_secret,
            None,
            None,
            None,
            None,
            None,
            initiation.envelope(),
            NOW,
            None,
        )
        .unwrap();
        let message = initiation
            .session()
            .encrypt(b"spk only".to_vec(), NOW)
            .unwrap();
        assert_eq!(bob_session.decrypt(message).unwrap(), b"spk only");
    }

    #[test]
    fn safety_number_bridge_is_symmetric() {
        let alice = identity("Alice");
        let bob = identity("Bob");
        let first = safety_number(alice.signing_public(), bob.signing_public()).unwrap();
        let second = safety_number(bob.signing_public(), alice.signing_public()).unwrap();
        assert_eq!(first, second);
        assert_eq!(first.split(' ').count(), 12);
    }

    #[test]
    fn server_hello_bridge_verifies() {
        let server = crypto::Ed25519KeyPair::generate().unwrap();
        let server_id = syna_core::server_identity::server_id_from_public(&server.public_bytes());
        let nonce = [5_u8; 32];
        let fingerprint = [6_u8; 32];
        let hello = ServerHello {
            server_id: &server_id,
            server_pub: &server.public_bytes(),
            nonce: &nonce,
            tls_fingerprint: Some(&fingerprint),
            client_challenge: None,
            pq_public_key: None,
        };
        let payload = hello.signing_bytes().unwrap();
        let signature = server.sign(&crypto::domain_separator("server-hello", &payload));
        verify_server_hello(
            server.public_bytes().to_vec(),
            server_id.to_vec(),
            nonce.to_vec(),
            hex(&fingerprint),
            signature.to_vec(),
        )
        .unwrap();
        assert!(
            verify_server_hello(
                server.public_bytes().to_vec(),
                server_id.to_vec(),
                nonce.to_vec(),
                hex(&[7_u8; 32]),
                signature.to_vec(),
            )
            .is_err()
        );
        let other = crypto::Ed25519KeyPair::generate().unwrap();
        let other_id = syna_core::server_identity::server_id_from_public(&other.public_bytes());
        let forged = ServerHello {
            server_id: &server_id,
            server_pub: &other.public_bytes(),
            nonce: &nonce,
            tls_fingerprint: Some(&fingerprint),
            client_challenge: None,
            pq_public_key: None,
        };
        let forged_payload = forged.signing_bytes().unwrap();
        let forged_signature =
            other.sign(&crypto::domain_separator("server-hello", &forged_payload));
        assert!(
            verify_server_hello(
                other.public_bytes().to_vec(),
                server_id.to_vec(),
                nonce.to_vec(),
                hex(&fingerprint),
                forged_signature.to_vec(),
            )
            .is_err()
        );
        assert_ne!(other_id, server_id);
    }

    #[test]
    fn server_hello_challenge_bridge_rejects_replay() {
        let server = crypto::Ed25519KeyPair::generate().unwrap();
        let server_id = syna_core::server_identity::server_id_from_public(&server.public_bytes());
        let nonce = [5_u8; 32];
        let fingerprint = [6_u8; 32];
        let challenge_a = [0xaa_u8; 32];
        let challenge_b = [0xbb_u8; 32];

        let legacy = ServerHello {
            server_id: &server_id,
            server_pub: &server.public_bytes(),
            nonce: &nonce,
            tls_fingerprint: Some(&fingerprint),
            client_challenge: None,
            pq_public_key: None,
        };
        let legacy_signature = server.sign(&crypto::domain_separator(
            "server-hello",
            &legacy.signing_bytes().unwrap(),
        ));
        assert!(
            verify_server_hello_with_challenge(
                server.public_bytes().to_vec(),
                server_id.to_vec(),
                nonce.to_vec(),
                hex(&fingerprint),
                hex(&challenge_a),
                legacy_signature.to_vec(),
            )
            .is_err(),
            "a legacy no-challenge signature must not verify for a challenge"
        );

        let challenged = ServerHello {
            client_challenge: Some(&challenge_a),
            ..legacy
        };
        let signature = server.sign(&crypto::domain_separator(
            "server-hello",
            &challenged.signing_bytes().unwrap(),
        ));
        verify_server_hello_with_challenge(
            server.public_bytes().to_vec(),
            server_id.to_vec(),
            nonce.to_vec(),
            hex(&fingerprint),
            hex(&challenge_a),
            signature.to_vec(),
        )
        .unwrap();
        // Replaying the hello recorded for challenge A fails for challenge B.
        assert!(
            verify_server_hello_with_challenge(
                server.public_bytes().to_vec(),
                server_id.to_vec(),
                nonce.to_vec(),
                hex(&fingerprint),
                hex(&challenge_b),
                signature.to_vec(),
            )
            .is_err()
        );
    }

    #[test]
    fn server_profile_bridge_verifies() {
        use syna_core::identity::AvatarRef;
        use syna_core::server_identity::ServerIdentity;

        let server = ServerIdentity::from_seed(&[7_u8; 32]);
        let mut profile = ServerProfile::new(
            server.server_id(),
            "Syna",
            Some(AvatarRef {
                id: [3_u8; 16],
                hash: [4_u8; 32],
            }),
            3,
            1_700_000_000_000,
        )
        .unwrap();
        profile.sign(&server).unwrap();
        let bytes = profile.to_bytes().unwrap();
        let info = verify_server_profile(bytes.clone(), server.public_bytes().to_vec()).unwrap();
        assert_eq!(info.server_id_hex, hex(&server.server_id()));
        assert_eq!(info.name, "Syna");
        assert_eq!(
            info.avatar_id_hex.as_deref(),
            Some("03".repeat(16).as_str())
        );
        assert_eq!(
            info.avatar_hash_hex.as_deref(),
            Some("04".repeat(32).as_str())
        );
        assert_eq!(info.profile_version, 3);
        assert_eq!(info.updated_at, 1_700_000_000_000);
        assert!(verify_server_profile(bytes, vec![0_u8; 32]).is_err());
    }

    #[test]
    fn receipt_bridge_round_trips() {
        let alice = identity("Alice");
        let bob = identity("Bob");
        let bob_prekeys = bob
            .create_prekeys(server_hex(), 21, 22, NOW, 60_000)
            .unwrap();
        let initiation =
            initiate_session(alice, bob_prekeys.bundle.clone(), server_hex(), NOW).unwrap();
        let alice_session = initiation.session();
        let bob_session = accept_session(
            bob,
            bob_prekeys.bundle,
            server_hex(),
            bob_prekeys.signed_prekey_secret,
            bob_prekeys.one_time_prekey_secret,
            None,
            None,
            None,
            None,
            initiation.envelope(),
            NOW,
            None,
        )
        .unwrap();
        let message_id = vec![0x42_u8; 16];
        let envelope = alice_session
            .encrypt_receipt(vec![message_id.clone()], NOW)
            .unwrap();
        let ids = bob_session.decrypt_receipt(envelope).unwrap();
        assert_eq!(ids, vec![message_id]);
    }

    #[test]
    fn profile_update_bridge() {
        let identity = identity("Mei");
        let renamed = identity.rename("Mei Chen".to_owned()).unwrap();
        assert_eq!(renamed.display_name(), "Mei Chen");
        let doc = renamed.identity_doc().unwrap();
        let decoded = decode_message_body_for_sender(
            encode_profile_update(doc).unwrap(),
            renamed.syna_id_hex(),
        )
        .unwrap();
        assert_eq!(decoded.kind, "profile");
        assert!(decoded.profile_doc.is_some());
        let prekeys = identity
            .create_prekeys(server_hex(), 41, 42, NOW, 60_000)
            .unwrap();
        assert!(renamed.update_avatar(vec![7; 15], vec![9; 32]).is_err());
        assert!(renamed.update_avatar(vec![7; 16], vec![9; 31]).is_err());
        let with_avatar = renamed.update_avatar(vec![7; 16], vec![9; 32]).unwrap();
        let avatar_doc = verify_identity_doc(with_avatar.identity_doc().unwrap()).unwrap();
        assert_eq!(avatar_doc.avatar_id.as_deref(), Some([7_u8; 16].as_slice()));
        assert_eq!(avatar_doc.profile_version, 2);
        assert_eq!(
            avatar_doc.avatar_hash.as_deref(),
            Some([9_u8; 32].as_slice())
        );
        let cleared = with_avatar.clear_avatar().unwrap();
        assert!(
            verify_identity_doc(cleared.identity_doc().unwrap())
                .unwrap()
                .avatar_id
                .is_none()
        );
        let rebuilt = with_avatar
            .rebuild_prekey_bundle(prekeys.bundle, server_hex())
            .unwrap();
        let bundle = PreKeyBundle::from_bytes(&rebuilt).unwrap();
        assert_eq!(
            IdentityDoc::from_bytes(&bundle.identity_doc)
                .unwrap()
                .display_name,
            "Mei Chen"
        );
    }

    #[test]
    fn group_bridge_creates_and_updates() {
        let owner = identity("Owner");
        let member = identity("Member");
        let created = create_group(owner.clone(), "Core Team".to_owned(), NOW).unwrap();
        assert_eq!(created.info.members.len(), 1);
        assert_eq!(created.info.members[0].role, "owner");
        let added =
            add_group_member(owner.clone(), created.state, member.syna_id_hex(), NOW + 1).unwrap();
        assert_eq!(added.info.members.len(), 2);
        assert_eq!(added.info.epoch, 1);
        let verified = verify_group_state(added.state.clone(), owner.signing_public()).unwrap();
        assert_eq!(verified.name, "Core Team");
        let renamed =
            rename_group(owner.clone(), added.state, "Renamed".to_owned(), NOW + 2).unwrap();
        assert_eq!(renamed.info.name, "Renamed");
        let avatar = update_group_avatar(
            owner.clone(),
            renamed.state,
            "42".repeat(16),
            "77".repeat(32),
            NOW + 3,
        )
        .unwrap();
        assert_eq!(
            avatar.info.avatar_id_hex.as_deref(),
            Some("42424242424242424242424242424242")
        );
        assert_eq!(
            avatar.info.avatar_hash_hex.as_deref(),
            Some("7777777777777777777777777777777777777777777777777777777777777777")
        );
        assert_eq!(avatar.info.revision, renamed.info.revision + 1);
        let verified = verify_group_state(avatar.state.clone(), owner.signing_public()).unwrap();
        assert_eq!(verified.avatar_id_hex, avatar.info.avatar_id_hex);
        let cleared = clear_group_avatar(owner, avatar.state, NOW + 4).unwrap();
        assert!(cleared.info.avatar_id_hex.is_none());
        assert!(cleared.info.avatar_hash_hex.is_none());
    }

    #[test]
    fn group_admin_bridge_changes_roles_and_signs_admin_updates() {
        let owner = identity("Owner");
        let admin = identity("Admin");
        let member = identity("Member");
        let created = create_group(owner.clone(), "Delegated".to_owned(), NOW).unwrap();
        let added =
            add_group_member(owner.clone(), created.state, admin.syna_id_hex(), NOW + 1).unwrap();
        let promoted = set_group_member_role(
            owner.clone(),
            added.state.clone(),
            admin.syna_id_hex(),
            "admin".to_owned(),
            NOW + 2,
        )
        .unwrap();
        assert_eq!(
            promoted
                .info
                .members
                .iter()
                .find(|entry| entry.syna_id_hex == admin.syna_id_hex())
                .map(|entry| entry.role.as_str()),
            Some("admin")
        );
        assert_eq!(
            promoted
                .info
                .members
                .iter()
                .find(|entry| entry.syna_id_hex == owner.syna_id_hex())
                .map(|entry| entry.role.as_str()),
            Some("owner")
        );
        verify_group_state(promoted.state.clone(), owner.signing_public()).unwrap();

        // Only the owner may change roles.
        assert!(
            set_group_member_role(
                admin.clone(),
                promoted.state.clone(),
                member.syna_id_hex(),
                "admin".to_owned(),
                NOW + 3,
            )
            .is_err()
        );
        assert!(
            set_group_member_role(
                owner.clone(),
                promoted.state.clone(),
                admin.syna_id_hex(),
                "owner".to_owned(),
                NOW + 3,
            )
            .is_err()
        );

        // Add a second admin before the admin update so remove policy can be
        // exercised against an admin-signed successor.
        let second = identity("Second Admin");
        let with_second = add_group_member(
            owner.clone(),
            promoted.state.clone(),
            second.syna_id_hex(),
            NOW + 3,
        )
        .unwrap();
        let second_admin = set_group_member_role(
            owner.clone(),
            with_second.state,
            second.syna_id_hex(),
            "admin".to_owned(),
            NOW + 4,
        )
        .unwrap();

        // An admin may add an ordinary member and signs the successor state.
        let admin_added = add_group_member(
            admin.clone(),
            second_admin.state.clone(),
            member.syna_id_hex(),
            NOW + 5,
        )
        .unwrap();
        let verified = verify_group_admin_update(
            second_admin.state.clone(),
            admin_added.state.clone(),
            admin_added.event.clone(),
            admin.signing_public(),
        )
        .unwrap();
        assert_eq!(verified.members.len(), 4);
        assert_eq!(
            verified
                .members
                .iter()
                .find(|entry| entry.syna_id_hex == admin.syna_id_hex())
                .map(|entry| entry.role.as_str()),
            Some("admin")
        );
        assert_eq!(
            verified.owner_id_hex.as_deref(),
            Some(owner.syna_id_hex().as_str())
        );
        assert!(verify_group_state(admin_added.state.clone(), owner.signing_public()).is_err());
        let bootstrapped = verify_group_admin_state(
            admin_added.state.clone(),
            admin_added.event.clone(),
            admin.signing_public(),
            owner.syna_id_hex(),
            Some(member.syna_id_hex()),
        )
        .unwrap();
        assert_eq!(
            bootstrapped.owner_id_hex.as_deref(),
            Some(owner.syna_id_hex().as_str())
        );
        assert_eq!(bootstrapped.members.len(), 4);
        assert!(
            verify_group_admin_state(
                admin_added.state.clone(),
                admin_added.event.clone(),
                admin.signing_public(),
                owner.syna_id_hex(),
                Some(second.syna_id_hex()),
            )
            .is_err()
        );
        assert!(
            verify_group_admin_state(
                admin_added.state.clone(),
                admin_added.event.clone(),
                admin.signing_public(),
                admin.syna_id_hex(),
                Some(member.syna_id_hex()),
            )
            .is_err()
        );

        // The wrong admin key, ordinary owner key, or tampered event fails.
        assert!(
            verify_group_admin_update(
                second_admin.state.clone(),
                admin_added.state.clone(),
                admin_added.event.clone(),
                owner.signing_public(),
            )
            .is_err()
        );
        let mut tampered_event = admin_added.event.clone();
        *tampered_event.last_mut().unwrap() ^= 1;
        assert!(
            verify_group_admin_update(
                second_admin.state.clone(),
                admin_added.state.clone(),
                tampered_event,
                admin.signing_public(),
            )
            .is_err()
        );

        // The admin may rename; the resulting state still names the owner.
        let renamed = rename_group(
            admin.clone(),
            admin_added.state.clone(),
            "Admin Renamed".to_owned(),
            NOW + 6,
        )
        .unwrap();
        let verified = verify_group_admin_update(
            admin_added.state.clone(),
            renamed.state,
            renamed.event,
            admin.signing_public(),
        )
        .unwrap();
        assert_eq!(verified.name, "Admin Renamed");
        assert_eq!(
            verified.owner_id_hex.as_deref(),
            Some(owner.syna_id_hex().as_str())
        );

        // An admin cannot remove another admin or the owner.
        assert!(
            remove_group_member(
                admin.clone(),
                admin_added.state.clone(),
                second.syna_id_hex(),
                NOW + 6,
            )
            .is_err()
        );
        assert!(
            remove_group_member(
                admin.clone(),
                admin_added.state,
                owner.syna_id_hex(),
                NOW + 6,
            )
            .is_err()
        );
    }

    #[test]
    fn group_owner_transfer_bridge_verifies_transition() {
        let owner = identity("Owner");
        let member = identity("Member");
        let created = create_group(owner.clone(), "Core Team".to_owned(), NOW).unwrap();
        let added = add_group_member(
            owner.clone(),
            created.state.clone(),
            member.syna_id_hex(),
            NOW + 1,
        )
        .unwrap();

        let transfer = transfer_group_owner(
            owner.clone(),
            added.state.clone(),
            member.syna_id_hex(),
            NOW + 2,
        )
        .unwrap();
        assert_eq!(
            transfer.info.owner_id_hex.as_deref(),
            Some(member.syna_id_hex().as_str())
        );
        assert_eq!(transfer.info.epoch, added.info.epoch + 1);
        assert_eq!(transfer.info.revision, added.info.revision + 1);
        assert_eq!(transfer.info.members.len(), 2);
        assert_eq!(
            transfer
                .info
                .members
                .iter()
                .find(|entry| entry.syna_id_hex == owner.syna_id_hex())
                .map(|entry| entry.role.as_str()),
            Some("admin")
        );
        assert_eq!(
            transfer
                .info
                .members
                .iter()
                .find(|entry| entry.syna_id_hex == member.syna_id_hex())
                .map(|entry| entry.role.as_str()),
            Some("owner")
        );

        let verified = verify_group_transfer_update(
            added.state.clone(),
            transfer.state.clone(),
            transfer.event.clone(),
            owner.signing_public(),
        )
        .unwrap();
        assert_eq!(
            verified.owner_id_hex.as_deref(),
            Some(member.syna_id_hex().as_str())
        );
        assert_eq!(
            verified.membership_hash_hex,
            transfer.info.membership_hash_hex
        );

        // The successor is not a normal owner-signed state, so the ordinary
        // verifier still rejects it for either owner key.
        assert!(verify_group_state(transfer.state.clone(), member.signing_public()).is_err());
        assert!(verify_group_state(transfer.state.clone(), owner.signing_public()).is_err());

        // Wrong previous owner key is rejected.
        assert!(
            verify_group_transfer_update(
                added.state.clone(),
                transfer.state.clone(),
                transfer.event.clone(),
                member.signing_public(),
            )
            .is_err()
        );

        // Tampering with either half of the update is rejected.
        let mut tampered_state = transfer.state.clone();
        *tampered_state.last_mut().unwrap() ^= 1;
        assert!(
            verify_group_transfer_update(
                added.state.clone(),
                tampered_state,
                transfer.event.clone(),
                owner.signing_public(),
            )
            .is_err()
        );
        let mut tampered_event = transfer.event.clone();
        *tampered_event.last_mut().unwrap() ^= 1;
        assert!(
            verify_group_transfer_update(
                added.state.clone(),
                transfer.state.clone(),
                tampered_event,
                owner.signing_public(),
            )
            .is_err()
        );

        // The outgoing owner can no longer transfer; the new owner can.
        assert!(
            transfer_group_owner(
                owner.clone(),
                transfer.state.clone(),
                member.syna_id_hex(),
                NOW + 3,
            )
            .is_err()
        );
        // The successor of a transfer is signed by the outgoing owner, not by
        // the new owner. The new owner re-signs the trusted state before
        // performing further owner actions, matching the repository sync flow.
        let repaired = repair_owned_group_state(
            member.clone(),
            added.state.clone(),
            transfer.state.clone(),
            transfer.event.clone(),
            owner.signing_public(),
            owner.signing_public(),
            NOW + 4,
        )
        .unwrap();
        assert_eq!(
            repaired.info.owner_id_hex.as_deref(),
            Some(member.syna_id_hex().as_str())
        );
        verify_group_state(repaired.state.clone(), member.signing_public()).unwrap();
        let back = transfer_group_owner(
            member.clone(),
            repaired.state.clone(),
            owner.syna_id_hex(),
            NOW + 5,
        )
        .unwrap();
        verify_group_transfer_update(
            repaired.state.clone(),
            back.state.clone(),
            back.event.clone(),
            member.signing_public(),
        )
        .unwrap();
        assert_eq!(
            back.info.owner_id_hex.as_deref(),
            Some(owner.syna_id_hex().as_str())
        );
        assert_eq!(
            back.info
                .members
                .iter()
                .find(|entry| entry.syna_id_hex == member.syna_id_hex())
                .map(|entry| entry.role.as_str()),
            Some("admin")
        );
    }

    #[test]
    fn group_leave_bridge_verifies_member_leave() {
        let owner = identity("Owner");
        let member = identity("Member");
        let created = create_group(owner.clone(), "Core Team".to_owned(), NOW).unwrap();
        let added =
            add_group_member(owner.clone(), created.state, member.syna_id_hex(), NOW + 1).unwrap();
        let left = leave_group(member.clone(), added.state.clone(), NOW + 2).unwrap();

        let verified = verify_group_leave_update(
            added.state.clone(),
            left.state.clone(),
            left.event.clone(),
            member.signing_public(),
        )
        .unwrap();
        assert_eq!(verified.epoch, added.info.epoch + 1);
        assert_eq!(verified.members.len(), 1);
        assert_eq!(verified.members[0].syna_id_hex, owner.syna_id_hex());
        assert_eq!(
            verified.owner_id_hex.as_deref(),
            Some(owner.syna_id_hex().as_str())
        );
        assert_eq!(verified.membership_hash_hex, left.info.membership_hash_hex);

        let mut tampered_state = left.state.clone();
        *tampered_state.last_mut().unwrap() ^= 0x01;
        assert!(
            verify_group_leave_update(
                added.state.clone(),
                tampered_state,
                left.event.clone(),
                member.signing_public(),
            )
            .is_err()
        );

        let mut tampered_event = left.event.clone();
        *tampered_event.last_mut().unwrap() ^= 0x01;
        assert!(
            verify_group_leave_update(
                added.state.clone(),
                left.state.clone(),
                tampered_event,
                member.signing_public(),
            )
            .is_err()
        );

        assert!(
            verify_group_leave_update(added.state, left.state, left.event, owner.signing_public(),)
                .is_err()
        );
    }

    #[test]
    fn group_event_history_bridge_verifies_actor_and_fields() {
        let owner = identity("Owner");
        let member = identity("Member");
        let created = create_group(owner.clone(), "Core Team".to_owned(), NOW).unwrap();
        let info = decode_group_event_info(
            1,
            NOW + 10,
            created.event.clone(),
            created.info.group_id_hex.clone(),
            owner.syna_id_hex(),
            owner.signing_public(),
        )
        .unwrap();
        assert_eq!(info.event_seq, 1);
        assert_eq!(info.group_id_hex, created.info.group_id_hex);
        assert_eq!(info.action, "create");
        assert_eq!(info.actor_id_hex, owner.syna_id_hex());
        assert_eq!(info.target_id_hex, Some(owner.syna_id_hex()));
        assert_eq!(info.role.as_deref(), Some("owner"));
        assert_eq!(info.name.as_deref(), Some("Core Team"));
        assert_eq!(info.created_at, NOW + 10);
        assert!(!info.avatar_present);
        assert_eq!(info.timestamp, NOW);

        let added =
            add_group_member(owner.clone(), created.state, member.syna_id_hex(), NOW + 1).unwrap();
        let info = decode_group_event_info(
            2,
            NOW + 11,
            added.event.clone(),
            added.info.group_id_hex.clone(),
            owner.syna_id_hex(),
            owner.signing_public(),
        )
        .unwrap();
        assert_eq!(info.action, "add");
        assert_eq!(info.target_id_hex, Some(member.syna_id_hex()));
        assert_eq!(info.role.as_deref(), Some("member"));

        assert!(
            decode_group_event_info(
                2,
                NOW + 11,
                added.event.clone(),
                added.info.group_id_hex.clone(),
                member.syna_id_hex(),
                member.signing_public(),
            )
            .is_err(),
            "the server actor label and public key must match the signed actor"
        );

        let mut tampered = created.event;
        *tampered.last_mut().unwrap() ^= 0x01;
        assert!(
            decode_group_event_info(
                1,
                NOW + 10,
                tampered,
                created.info.group_id_hex,
                owner.syna_id_hex(),
                owner.signing_public(),
            )
            .is_err()
        );
    }

    #[test]
    fn group_event_chain_bridge_verifies_history_and_terminal_state() {
        let owner = identity("Owner");
        let member = identity("Member");
        let created = create_group(owner.clone(), "Chain History".to_owned(), NOW).unwrap();
        let added = add_group_member(
            owner.clone(),
            created.state.clone(),
            member.syna_id_hex(),
            NOW + 1,
        )
        .unwrap();
        let renamed = rename_group(
            owner.clone(),
            added.state.clone(),
            "Renamed History".to_owned(),
            NOW + 2,
        )
        .unwrap();
        let owner_public = owner.signing_public();
        let events = vec![
            GroupChainEventFfi {
                event_seq: 1,
                event: created.event.clone(),
                actor_public: owner_public.clone(),
            },
            GroupChainEventFfi {
                event_seq: 2,
                event: added.event.clone(),
                actor_public: owner_public.clone(),
            },
            GroupChainEventFfi {
                event_seq: 3,
                event: renamed.event.clone(),
                actor_public: owner_public.clone(),
            },
        ];
        let info = verify_group_event_chain(
            created.info.group_id_hex.clone(),
            events.clone(),
            renamed.state.clone(),
        )
        .unwrap();
        assert_eq!(info.name, "Renamed History");
        assert_eq!(info.members.len(), 2);
        assert_eq!(
            info.owner_id_hex.as_deref(),
            Some(owner.syna_id_hex().as_str())
        );

        // Replay of an old event at a new sequence fails closed.
        let mut replayed = events.clone();
        replayed.push(GroupChainEventFfi {
            event_seq: 4,
            event: added.event.clone(),
            actor_public: owner_public.clone(),
        });
        assert!(
            verify_group_event_chain(
                created.info.group_id_hex.clone(),
                replayed,
                renamed.state.clone(),
            )
            .is_err()
        );

        // A gap, reorder, tampered transition, and forged final state all fail.
        assert!(
            verify_group_event_chain(
                created.info.group_id_hex.clone(),
                vec![events[0].clone(), events[2].clone()],
                renamed.state.clone(),
            )
            .is_err()
        );
        let mut reordered = events.clone();
        reordered.swap(1, 2);
        assert!(
            verify_group_event_chain(
                created.info.group_id_hex.clone(),
                reordered,
                renamed.state.clone(),
            )
            .is_err()
        );
        let mut tampered = events.clone();
        let last = tampered[1].event.len() - 1;
        tampered[1].event[last] ^= 1;
        assert!(
            verify_group_event_chain(
                created.info.group_id_hex.clone(),
                tampered,
                renamed.state.clone(),
            )
            .is_err()
        );
        let mut forged_state = renamed.state.clone();
        let last = forged_state.len() - 1;
        forged_state[last] ^= 1;
        assert!(
            verify_group_event_chain(created.info.group_id_hex.clone(), events, forged_state,)
                .is_err()
        );

        // A sole owner's leave produces the terminal zero-member state and is
        // representable through FFI with no owner.
        let solo = create_group(owner.clone(), "Solo".to_owned(), NOW + 10).unwrap();
        let left = leave_group(owner.clone(), solo.state.clone(), NOW + 11).unwrap();
        assert!(left.info.members.is_empty());
        assert!(left.info.owner_id_hex.is_none());
        let solo_events = vec![
            GroupChainEventFfi {
                event_seq: 1,
                event: solo.event.clone(),
                actor_public: owner_public.clone(),
            },
            GroupChainEventFfi {
                event_seq: 2,
                event: left.event.clone(),
                actor_public: owner_public,
            },
        ];
        let terminal =
            verify_group_event_chain(solo.info.group_id_hex, solo_events, left.state).unwrap();
        assert!(terminal.members.is_empty());
        assert!(terminal.owner_id_hex.is_none());
    }

    #[test]
    fn group_repair_bridge_recovers_after_member_leave() {
        let owner = identity("Owner");
        let member = identity("Member");
        let created = create_group(owner.clone(), "Core Team".to_owned(), NOW).unwrap();
        let added =
            add_group_member(owner.clone(), created.state, member.syna_id_hex(), NOW + 1).unwrap();
        let left = leave_group(member.clone(), added.state.clone(), NOW + 2).unwrap();

        assert!(
            rename_group(
                owner.clone(),
                left.state.clone(),
                "Renamed".to_owned(),
                NOW + 3
            )
            .is_err(),
            "owner actions must fail on a member-signed state"
        );

        let repaired = repair_owned_group_state(
            owner.clone(),
            added.state.clone(),
            left.state.clone(),
            left.event.clone(),
            owner.signing_public(),
            member.signing_public(),
            NOW + 4,
        )
        .unwrap();
        let verified = verify_group_state(repaired.state.clone(), owner.signing_public()).unwrap();
        assert_eq!(verified.name, "Core Team");
        assert_eq!(verified.epoch, left.info.epoch);
        assert_eq!(verified.revision, left.info.revision + 1);
        assert_eq!(verified.members.len(), 1);
        assert_eq!(verified.members[0].syna_id_hex, owner.syna_id_hex());
        assert_eq!(
            verified.owner_id_hex.as_deref(),
            Some(owner.syna_id_hex().as_str())
        );
        assert_eq!(
            verified.membership_hash_hex,
            repaired.info.membership_hash_hex
        );

        let renamed =
            rename_group(owner.clone(), repaired.state, "Renamed".to_owned(), NOW + 5).unwrap();
        assert_eq!(renamed.info.name, "Renamed");
        assert_eq!(renamed.info.revision, verified.revision + 1);

        assert!(
            repair_owned_group_state(
                member.clone(),
                added.state,
                left.state,
                left.event,
                owner.signing_public(),
                member.signing_public(),
                NOW + 6,
            )
            .is_err(),
            "a non-owner cannot repair state"
        );
    }

    #[test]
    fn blob_and_message_body_bridge() {
        let plaintext = b"hello attachment".to_vec();
        let encrypted = encrypt_blob(plaintext.clone()).unwrap();
        let decrypted = decrypt_blob(
            encrypted.ciphertext.clone(),
            encrypted.key.clone(),
            encrypted.nonce_prefix.clone(),
            encrypted.plaintext_size,
            encrypted.plaintext_sha256.clone(),
        )
        .unwrap();
        assert_eq!(decrypted, plaintext);

        let sender = "11".repeat(16);
        let body = encode_attachment_message(
            "image".to_owned(),
            vec![3_u8; 16],
            encrypted.key,
            encrypted.nonce_prefix,
            encrypted.plaintext_size,
            encrypted.ciphertext_size,
            encrypted.plaintext_sha256,
            "image/png".to_owned(),
            Some("photo.png".to_owned()),
            None,
            None,
            Some(30_000),
            Some(sender.clone()),
            Some("quoted photo".to_owned()),
        )
        .unwrap();
        let decoded = decode_message_body(body).unwrap();
        assert_eq!(decoded.kind, "image");
        assert_eq!(decoded.burn_after_read_ms, Some(30_000));
        assert_eq!(decoded.expires_in_ms, None);
        assert_eq!(
            decoded.reply_sender_id_hex.as_deref(),
            Some(sender.as_str())
        );
        assert_eq!(decoded.reply_preview.as_deref(), Some("quoted photo"));
        assert_eq!(
            decoded.attachment.unwrap().file_name.as_deref(),
            Some("photo.png")
        );

        let text = decode_message_body(
            encode_text_message("hello".to_owned(), None, Some(8_000), None, None).unwrap(),
        )
        .unwrap();
        assert_eq!(text.kind, "text");
        assert_eq!(text.text.as_deref(), Some("hello"));
        assert_eq!(text.burn_after_read_ms, Some(8_000));
        let reply = decode_message_body(
            encode_text_message(
                "reply".to_owned(),
                None,
                None,
                Some(sender.clone()),
                Some("quoted".to_owned()),
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(reply.reply_sender_id_hex.as_deref(), Some(sender.as_str()));
        assert_eq!(reply.reply_preview.as_deref(), Some("quoted"));
        assert!(
            encode_text_message(
                "reply".to_owned(),
                None,
                None,
                Some(sender),
                Some("x".repeat(201)),
            )
            .is_err()
        );
        assert!(
            encode_text_message("hello".to_owned(), Some(60_000), Some(30_000), None, None)
                .is_err()
        );
        assert!(encode_text_message("hello".to_owned(), None, Some(9_000), None, None).is_err());
    }

    #[test]
    fn profile_update_decode_is_bound_to_the_authenticated_sender() {
        let alice = identity("Alice Profile");
        let bob = identity("Bob Profile");
        let body = encode_profile_update(alice.identity_doc().unwrap()).unwrap();

        let decoded = decode_message_body_for_sender(body.clone(), alice.syna_id_hex()).unwrap();
        assert_eq!(decoded.kind, "profile");
        assert!(decoded.profile_doc.is_some());

        assert!(
            decode_message_body_for_sender(body, bob.syna_id_hex()).is_err(),
            "a forwarded profile document must not decode as the forwarding sender"
        );
    }

    #[test]
    fn streaming_blob_sessions_round_trip_and_reject_bad_input() {
        let plaintext: Vec<u8> = (0..300_000).map(|index| (index % 241) as u8).collect();
        let session = BlobEncryptSession::new(plaintext.len() as u64).unwrap();
        let mut ciphertext = Vec::new();
        for piece in plaintext.chunks(37_111) {
            for chunk in session.feed(piece.to_vec()).unwrap() {
                assert!(chunk.index as usize * 256 * 1024 <= plaintext.len());
                ciphertext.extend_from_slice(&chunk.ciphertext);
            }
        }
        let finish = session.finish().unwrap();
        if let Some(chunk) = finish.final_chunk.as_ref() {
            ciphertext.extend_from_slice(&chunk.ciphertext);
        }
        assert_eq!(ciphertext.len() as u64, finish.ciphertext_size);
        assert_eq!(
            finish.ciphertext_size,
            blob_ciphertext_size(finish.plaintext_size)
        );
        assert_eq!(finish.plaintext_sha256.len(), 32);
        assert!(session.feed(vec![0]).is_err());
        assert!(session.finish().is_err());

        let decrypt = BlobDecryptSession::new(
            finish.key.clone(),
            finish.nonce_prefix.clone(),
            finish.plaintext_size,
        )
        .unwrap();
        let mut offset = 0usize;
        let mut plain_offset = 0usize;
        let mut decrypted = Vec::new();
        let count = blob_chunk_count(finish.plaintext_size);
        for index in 0..count {
            let plain_len = if index + 1 == count {
                finish.plaintext_size as usize - plain_offset
            } else {
                256 * 1024
            };
            let cipher_len = plain_len + 16;
            let plain = decrypt
                .decrypt(index, ciphertext[offset..offset + cipher_len].to_vec())
                .unwrap();
            decrypted.extend_from_slice(&plain);
            offset += cipher_len;
            plain_offset += plain_len;
        }
        decrypt.finish(finish.plaintext_sha256.clone()).unwrap();
        assert_eq!(decrypted, plaintext);

        let chunk = ciphertext[..16 + 10].to_vec();
        let mut tampered = chunk.clone();
        tampered[0] ^= 1;
        assert!(
            decrypt_blob_chunk(
                finish.key.clone(),
                finish.nonce_prefix.clone(),
                0,
                finish.plaintext_size,
                tampered,
            )
            .is_err()
        );
        assert!(
            decrypt_blob_chunk(
                finish.key.clone(),
                finish.nonce_prefix.clone(),
                1,
                finish.plaintext_size,
                chunk,
            )
            .is_err()
        );
        let mut wrong_key = finish.key.clone();
        wrong_key[0] ^= 1;
        assert!(
            decrypt_blob_chunk(
                wrong_key,
                finish.nonce_prefix.clone(),
                0,
                finish.plaintext_size,
                ciphertext[..16 + 10].to_vec(),
            )
            .is_err()
        );

        let empty = BlobEncryptSession::new(0).unwrap().finish().unwrap();
        assert!(empty.final_chunk.is_none());
        assert_eq!(empty.ciphertext_size, 0);
        let empty_decrypt = BlobDecryptSession::new(empty.key, empty.nonce_prefix, 0).unwrap();
        empty_decrypt.finish(empty.plaintext_sha256).unwrap();
    }

    #[test]
    fn reaction_body_bridge_and_kind_peek() {
        let target = format!("mls:{}:12", "ab".repeat(16));
        let encoded = encode_reaction_message(target.clone(), "❤️".to_owned()).unwrap();
        let decoded = decode_message_body(encoded.clone()).unwrap();
        assert_eq!(decoded.kind, "reaction");
        assert_eq!(decoded.reaction_target.as_deref(), Some(target.as_str()));
        assert_eq!(decoded.reaction_emoji.as_deref(), Some("❤️"));
        assert!(decoded.text.is_none());
        assert_eq!(message_body_kind(encoded).as_deref(), Some("reaction"));
        let protocol_id = "34".repeat(16);
        let encoded = encode_reaction_message(protocol_id.clone(), "👍".to_owned()).unwrap();
        let decoded = decode_message_body(encoded).unwrap();
        assert_eq!(
            decoded.reaction_target.as_deref(),
            Some(protocol_id.as_str())
        );
        assert_eq!(decoded.reaction_emoji.as_deref(), Some("👍"));

        assert!(encode_reaction_message("".to_owned(), "👍".to_owned()).is_err());
        assert!(encode_reaction_message(protocol_id.clone(), "😀".to_owned()).is_err());
        assert!(encode_reaction_message("x".repeat(97), "👍".to_owned()).is_err());
        assert_eq!(
            message_body_kind(b"legacy plaintext".to_vec()).as_deref(),
            None
        );
    }

    #[test]
    fn edit_body_bridge_and_kind_peek() {
        let target = format!("mls:{}:12", "ab".repeat(16));
        let encoded = encode_edit_message(target.clone(), "fixed typo".to_owned()).unwrap();
        let decoded = decode_message_body(encoded.clone()).unwrap();
        assert_eq!(decoded.kind, "edit");
        assert_eq!(decoded.edit_target.as_deref(), Some(target.as_str()));
        assert_eq!(decoded.edit_text.as_deref(), Some("fixed typo"));
        assert!(decoded.text.is_none());
        assert!(decoded.attachment.is_none());
        assert!(decoded.reply_sender_id_hex.is_none());
        assert_eq!(message_body_kind(encoded).as_deref(), Some("edit"));

        let protocol_id = "34".repeat(16);
        let encoded = encode_edit_message(protocol_id.clone(), "direct edit".to_owned()).unwrap();
        let decoded = decode_message_body(encoded).unwrap();
        assert_eq!(decoded.edit_target.as_deref(), Some(protocol_id.as_str()));
        assert_eq!(decoded.edit_text.as_deref(), Some("direct edit"));

        assert!(encode_edit_message("".to_owned(), "text".to_owned()).is_err());
        assert!(encode_edit_message(protocol_id.clone(), String::new()).is_err());
        assert!(encode_edit_message(protocol_id.clone(), "x".repeat(8_001)).is_err());
        assert!(encode_edit_message(protocol_id, "é".repeat(8_001)).is_err());
        assert!(encode_edit_message("x".repeat(97), "text".to_owned()).is_err());
    }

    #[test]
    fn auth_signature_verifies() {
        let identity = identity("Alice");
        let server_id = [9_u8; 16];
        let nonce_s = [1_u8; 32];
        let nonce_c = [2_u8; 32];
        let signature = identity
            .sign_auth(
                hex(&server_id),
                nonce_s.to_vec(),
                nonce_c.to_vec(),
                vec![0_u8; 32],
            )
            .unwrap();
        let signature: [u8; 64] = signature.try_into().unwrap();
        let transcript = AuthTranscript {
            server_id: &server_id,
            syna_id: &SynaId::from_hex(&identity.syna_id_hex()).unwrap(),
            device_id: 0,
            server_nonce: &nonce_s,
            client_nonce: &nonce_c,
            tls_exporter: &[0_u8; 32],
        };
        let public = identity.signing_public();
        transcript
            .verify(public.as_slice().try_into().unwrap(), &signature)
            .unwrap();
    }

    #[test]
    fn prekey_update_bridge_signs_canonical_transcript() {
        let identity = identity("Prekey Update");
        let server_id = [0x31_u8; 16];
        let nonce = [0x32_u8; 32];
        let bundle_sha256 = [0x33_u8; 32];
        let signature = identity
            .sign_prekey_update(
                hex(&server_id),
                nonce.to_vec(),
                "profile".to_owned(),
                bundle_sha256.to_vec(),
                false,
            )
            .unwrap();
        let signature: [u8; 64] = signature.try_into().unwrap();
        let syna_id = SynaId::from_hex(&identity.syna_id_hex()).unwrap();
        PrekeyUpdateTranscript {
            server_id: &server_id,
            syna_id: &syna_id,
            device_id: 0,
            nonce: &nonce,
            update_kind: PrekeyUpdateKind::Profile,
            bundle_sha256: &bundle_sha256,
            clear_one_time_prekey: false,
        }
        .verify(
            identity.signing_public().as_slice().try_into().unwrap(),
            &signature,
        )
        .unwrap();
        assert!(
            identity
                .sign_prekey_update(
                    hex(&server_id),
                    nonce.to_vec(),
                    "unknown".to_owned(),
                    bundle_sha256.to_vec(),
                    false,
                )
                .is_err()
        );
        assert!(
            identity
                .sign_prekey_update(
                    hex(&server_id),
                    vec![0_u8; 31],
                    "prekey".to_owned(),
                    bundle_sha256.to_vec(),
                    false,
                )
                .is_err()
        );
        assert!(
            identity
                .sign_prekey_update(
                    hex(&server_id),
                    nonce.to_vec(),
                    "prekey".to_owned(),
                    vec![0_u8; 31],
                    false,
                )
                .is_err()
        );
    }

    #[test]
    fn owner_transfer_bridge_signs_and_validates_inputs() {
        let owner = identity("Owner Transfer");
        let target = identity("Target Transfer");
        let server_id = [0x11_u8; 16];
        let nonce = [0x22_u8; 32];

        let signature_hex = sign_owner_transfer(
            owner.clone(),
            hex(&server_id),
            target.syna_id_hex(),
            NOW,
            hex(&nonce),
        )
        .unwrap();
        assert_eq!(signature_hex.len(), 128);
        let signature: [u8; 64] = decode_hex(&signature_hex)
            .unwrap()
            .try_into()
            .expect("64-byte signature");
        let from = SynaId::from_hex(&owner.syna_id_hex()).unwrap();
        let to = SynaId::from_hex(&target.syna_id_hex()).unwrap();
        let transcript = OwnerTransferTranscript {
            server_id: &server_id,
            from: &from,
            to: &to,
            timestamp: NOW,
            nonce: &nonce,
        };
        let public: [u8; 32] = owner.signing_public().try_into().expect("32-byte key");
        transcript.verify(&public, &signature).unwrap();

        assert!(
            sign_owner_transfer(
                owner.clone(),
                hex(&server_id),
                owner.syna_id_hex(),
                NOW,
                hex(&nonce),
            )
            .is_err(),
            "self-transfer must be refused"
        );
        assert!(
            sign_owner_transfer(
                owner.clone(),
                "00".to_owned(),
                target.syna_id_hex(),
                NOW,
                hex(&nonce),
            )
            .is_err()
        );
        let mut short_nonce = nonce.to_vec();
        short_nonce.pop();
        assert!(
            sign_owner_transfer(
                owner.clone(),
                hex(&server_id),
                target.syna_id_hex(),
                NOW,
                hex(&short_nonce),
            )
            .is_err()
        );
        assert!(
            sign_owner_transfer(
                owner,
                hex(&server_id),
                target.syna_id_hex(),
                NOW,
                "zz".to_owned(),
            )
            .is_err()
        );
    }

    #[test]
    fn ids_normalize_both_forms() {
        let identity = identity("Mei");
        let human = identity.syna_id_human();
        assert_eq!(normalize_syna_id(human).unwrap(), identity.syna_id_hex());
        assert_eq!(
            normalize_syna_id(identity.syna_id_hex()).unwrap(),
            identity.syna_id_hex()
        );
        assert!(normalize_syna_id("not-an-id".to_owned()).is_err());
    }

    struct MlsPair {
        alice: Arc<LocalIdentity>,
        bob: Arc<LocalIdentity>,
        alice_handle: Arc<MlsHandle>,
        bob_handle: Arc<MlsHandle>,
        group_id: [u8; 16],
    }

    fn mls_pair() -> MlsPair {
        let alice = identity("Alice MLS");
        let bob = identity("Bob MLS");
        let alice_handle = MlsHandle::new();
        let bob_handle = MlsHandle::new();
        let bob_package = bob_handle.create_key_package(bob.clone()).unwrap();
        assert!(bob_handle.key_package_count() > 0);
        let group_id = [0x42_u8; 16];
        alice_handle
            .create_group(alice.clone(), group_id.to_vec())
            .unwrap();
        let added = alice_handle
            .add_members(
                alice.clone(),
                vec![bob_package],
                vec![decode_hex(&bob.syna_id_hex()).unwrap()],
            )
            .unwrap();
        bob_handle
            .join_from_welcome(bob.clone(), added.welcome, group_id.to_vec())
            .unwrap();
        MlsPair {
            alice,
            bob,
            alice_handle,
            bob_handle,
            group_id,
        }
    }

    #[test]
    fn mls_policy_rejects_an_ordinary_member_commit() {
        let pair = mls_pair();
        let alice_id = decode_hex(&pair.alice.syna_id_hex()).unwrap();
        let bob_id = decode_hex(&pair.bob.syna_id_hex()).unwrap();
        let epoch_before = pair.alice_handle.epoch().unwrap();

        let commit = pair
            .bob_handle
            .remove_members(pair.bob.clone(), vec![alice_id.clone()])
            .unwrap();
        let error = pair
            .alice_handle
            .process_message_for_group_with_policy(
                pair.group_id.to_vec(),
                commit.commit,
                alice_id.clone(),
                Vec::new(),
                vec![alice_id, bob_id],
            )
            .unwrap_err();
        assert!(matches!(error, FfiError::Protocol { .. }));
        assert_eq!(pair.alice_handle.epoch().unwrap(), epoch_before);
    }

    #[test]
    fn mls_bootstrap_chain_verifies_create_to_current_state() {
        let owner = identity("Chain Owner");
        let member = identity("Chain Member");
        let created = create_group(owner.clone(), "Chain Group".to_owned(), NOW).unwrap();
        let added = add_group_member(
            owner.clone(),
            created.state.clone(),
            member.syna_id_hex(),
            NOW + 1,
        )
        .unwrap();
        let owner_public = owner.signing_public();
        let owner_id = owner.syna_id_hex();
        let events = vec![
            GroupChainEventFfi {
                event_seq: 1,
                event: created.event,
                actor_public: owner_public.clone(),
            },
            GroupChainEventFfi {
                event_seq: 2,
                event: added.event,
                actor_public: owner_public.clone(),
            },
        ];
        let info = verify_group_bootstrap_chain(
            created.info.group_id_hex.clone(),
            owner_id.clone(),
            owner_public.clone(),
            events.clone(),
            added.state.clone(),
        )
        .unwrap();
        assert_eq!(info.owner_id_hex.as_deref(), Some(owner_id.as_str()));
        assert_eq!(info.members.len(), 2);

        // Missing create event and missing trailing event both fail closed.
        assert!(
            verify_group_bootstrap_chain(
                created.info.group_id_hex.clone(),
                owner_id.clone(),
                owner_public.clone(),
                vec![events[1].clone()],
                added.state.clone(),
            )
            .is_err()
        );
        assert!(
            verify_group_bootstrap_chain(
                created.info.group_id_hex,
                owner_id,
                owner_public,
                vec![events[0].clone()],
                added.state,
            )
            .is_err()
        );
    }

    #[test]
    fn mls_group_round_trips_application_messages() {
        let pair = mls_pair();
        assert_eq!(pair.alice_handle.groups(), vec![pair.group_id.to_vec()]);
        assert_eq!(
            pair.alice_handle.active_group(),
            Some(pair.group_id.to_vec())
        );
        assert_eq!(pair.bob_handle.groups(), vec![pair.group_id.to_vec()]);
        assert_eq!(pair.bob_handle.active_group(), Some(pair.group_id.to_vec()));
        assert_eq!(pair.alice_handle.epoch().unwrap(), 1);
        assert_eq!(pair.bob_handle.epoch().unwrap(), 1);

        let alice_id = decode_hex(&pair.alice.syna_id_hex()).unwrap();
        let bob_id = decode_hex(&pair.bob.syna_id_hex()).unwrap();
        let members = pair.alice_handle.members().unwrap();
        assert_eq!(members.len(), 2);
        assert!(members.contains(&alice_id));
        assert!(members.contains(&bob_id));

        let message = pair
            .alice_handle
            .create_message(pair.alice.clone(), b"hello MLS".to_vec())
            .unwrap();
        let processed = pair
            .bob_handle
            .process_message_for_group_unverified(pair.group_id.to_vec(), message)
            .unwrap();
        assert_eq!(
            processed.application.as_deref(),
            Some(b"hello MLS".as_slice())
        );
        assert!(!processed.epoch_advanced);

        let reply = pair
            .bob_handle
            .create_message(pair.bob.clone(), b"hi Alice".to_vec())
            .unwrap();
        let processed = pair
            .alice_handle
            .process_message_for_group_unverified(pair.group_id.to_vec(), reply)
            .unwrap();
        assert_eq!(
            processed.application.as_deref(),
            Some(b"hi Alice".as_slice())
        );
        assert!(!processed.epoch_advanced);
    }

    #[test]
    fn mls_state_export_import_preserves_group_and_messages() {
        let pair = mls_pair();
        let first = pair
            .alice_handle
            .create_message(pair.alice.clone(), b"before export".to_vec())
            .unwrap();
        let processed = pair
            .bob_handle
            .process_message_for_group_unverified(pair.group_id.to_vec(), first)
            .unwrap();
        assert_eq!(
            processed.application.as_deref(),
            Some(b"before export".as_slice())
        );
        let pending = pair
            .alice_handle
            .create_message(pair.alice.clone(), b"pending export".to_vec())
            .unwrap();

        let alice_restored = mls_import_state(pair.alice_handle.export_state().unwrap()).unwrap();
        let bob_restored = mls_import_state(pair.bob_handle.export_state().unwrap()).unwrap();

        assert_eq!(alice_restored.groups(), vec![pair.group_id.to_vec()]);
        assert_eq!(alice_restored.active_group(), Some(pair.group_id.to_vec()));
        assert_eq!(bob_restored.groups(), vec![pair.group_id.to_vec()]);
        assert_eq!(bob_restored.active_group(), Some(pair.group_id.to_vec()));
        assert_eq!(alice_restored.members().unwrap().len(), 2);
        assert_eq!(bob_restored.epoch().unwrap(), 1);

        let processed = bob_restored
            .process_message_for_group_unverified(pair.group_id.to_vec(), pending)
            .unwrap();
        assert_eq!(
            processed.application.as_deref(),
            Some(b"pending export".as_slice())
        );

        let reply = bob_restored
            .create_message(pair.bob.clone(), b"bob after export".to_vec())
            .unwrap();
        let processed = alice_restored
            .process_message_for_group_unverified(pair.group_id.to_vec(), reply)
            .unwrap();
        assert_eq!(
            processed.application.as_deref(),
            Some(b"bob after export".as_slice())
        );
    }

    #[test]
    fn mls_rejects_tampered_welcome_and_application_message() {
        let alice = identity("Alice MLS");
        let bob = identity("Bob MLS");
        let alice_handle = MlsHandle::new();
        let bob_handle = MlsHandle::new();
        let group_id = [0x5a_u8; 16];
        let bob_package = bob_handle.create_key_package(bob.clone()).unwrap();
        alice_handle
            .create_group(alice.clone(), group_id.to_vec())
            .unwrap();
        let added = alice_handle
            .add_members(
                alice,
                vec![bob_package],
                vec![decode_hex(&bob.syna_id_hex()).unwrap()],
            )
            .unwrap();
        let mut tampered_welcome = added.welcome;
        *tampered_welcome.last_mut().unwrap() ^= 0x01;
        assert!(
            bob_handle
                .join_from_welcome(bob, tampered_welcome, group_id.to_vec())
                .is_err()
        );
        assert!(bob_handle.groups().is_empty());

        let pair = mls_pair();
        let message = pair
            .alice_handle
            .create_message(pair.alice.clone(), b"tamper me".to_vec())
            .unwrap();
        let mut tampered_message = message;
        *tampered_message.last_mut().unwrap() ^= 0x01;
        assert!(
            pair.bob_handle
                .process_message_for_group_unverified(pair.group_id.to_vec(), tampered_message)
                .is_err()
        );
    }

    #[test]
    fn mls_rejects_invalid_group_and_oversized_inputs() {
        let handle = MlsHandle::new();
        let identity = identity("Limits MLS");
        assert!(
            handle
                .create_group(identity.clone(), vec![0_u8; 15])
                .is_err()
        );
        assert!(
            handle
                .create_group(identity.clone(), vec![0_u8; 17])
                .is_err()
        );
        assert!(handle.select_group(vec![0_u8; 15]).is_err());
        assert!(
            handle
                .process_message_for_group_unverified(vec![0_u8; 15], vec![1_u8])
                .is_err()
        );
        assert!(
            handle
                .process_message_for_group_unverified(
                    [0_u8; 16].to_vec(),
                    vec![0_u8; MLS_MAX_MESSAGE_BYTES + 1],
                )
                .is_err()
        );
        assert!(
            handle
                .join_from_welcome(
                    identity.clone(),
                    vec![0_u8; MLS_MAX_WELCOME_BYTES + 1],
                    [0_u8; 16].to_vec(),
                )
                .is_err()
        );
        assert!(
            handle
                .add_members(
                    identity.clone(),
                    vec![vec![0_u8; 1]; MLS_MAX_KEY_PACKAGES + 1],
                    vec![vec![0_u8; 16]; MLS_MAX_KEY_PACKAGES + 1],
                )
                .is_err()
        );
        let mut packages = vec![vec![0_u8; 1]; MLS_MAX_KEY_PACKAGES];
        packages[0] = vec![0_u8; MLS_MAX_KEY_PACKAGE_BYTES + 1];
        assert!(
            handle
                .add_members(
                    identity,
                    packages,
                    vec![vec![0_u8; 16]; MLS_MAX_KEY_PACKAGES]
                )
                .is_err()
        );
    }
}
