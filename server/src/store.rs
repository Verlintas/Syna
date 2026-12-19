//! SQLite persistence for the M1 server relay.

use argon2::{Algorithm, Argon2, Params, Version};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use rusqlite::{Connection, OptionalExtension, TransactionBehavior, params};
use std::path::{Path, PathBuf};
use syna_core::SynaId;
use syna_core::crypto::{AeadKey, CryptoError, NONCE_LEN, random_bytes, sha256};
use syna_core::envelope::Envelope;
use syna_core::group::{GroupId, GroupMembership, GroupRole};
use syna_core::server_profile::ServerProfile;
use thiserror::Error;

/// Bearer-token lifetime in milliseconds.
pub(crate) const TOKEN_TTL_MS: u64 = 24 * 60 * 60 * 1_000;

/// Maximum characters accepted in an owner-supplied ban reason.
pub(crate) const BAN_REASON_MAX_CHARS: usize = 200;

/// Hard cap on retained owner-audit rows; older rows are pruned on insert.
pub(crate) const AUDIT_LOG_MAX_ENTRIES: i64 = 10_000;
/// Default number of audit rows returned by one request.
pub(crate) const AUDIT_DEFAULT_PAGE: u32 = 50;
/// Maximum number of audit rows returned by one request.
pub(crate) const AUDIT_MAX_PAGE: u32 = 200;
/// Maximum size of one audit metadata JSON value.
pub(crate) const AUDIT_METADATA_MAX_BYTES: usize = 1024;
/// Domain label for the audit hash chain.
const AUDIT_CHAIN_LABEL: &[u8] = b"Syna/v0.1/audit-entry";
/// `server_meta` key holding the hash of the newest audit row.
const AUDIT_HEAD_KEY: &str = "audit_chain_head";
/// `server_meta` key holding the id of the newest audit row.
const AUDIT_HEAD_ID_KEY: &str = "audit_chain_head_id";
/// `server_meta` key anchoring the hash of the newest pruned audit row.
const AUDIT_ANCHOR_KEY: &str = "audit_chain_anchor";
/// Default time-based retention for owner-audit rows, in days.
pub(crate) const DEFAULT_AUDIT_RETENTION_DAYS: u64 = 90;
/// Lower bound an operator may configure for audit retention.
pub(crate) const AUDIT_RETENTION_DAYS_MIN: u64 = 30;
/// Upper bound an operator may configure for audit retention.
pub(crate) const AUDIT_RETENTION_DAYS_MAX: u64 = 90;
/// Maximum audit rows removed by one time-based retention pass.
const AUDIT_SWEEP_LIMIT: usize = 500;

/// Stable audit action names recorded by owner-facing endpoints.
pub(crate) const AUDIT_INVITE_CREATE: &str = "invite.create";
pub(crate) const AUDIT_INVITE_REVOKE: &str = "invite.revoke";
pub(crate) const AUDIT_GROUP_INVITE_CREATE: &str = "group.invite.create";
pub(crate) const AUDIT_GROUP_INVITE_REVOKE: &str = "group.invite.revoke";
pub(crate) const AUDIT_GROUP_JOIN_APPROVE: &str = "group.join.approve";
pub(crate) const AUDIT_GROUP_JOIN_REJECT: &str = "group.join.reject";
pub(crate) const AUDIT_GROUP_MESSAGES_PURGE: &str = "group.messages.purge";
pub(crate) const AUDIT_GROUP_DELETE: &str = "group.delete";
pub(crate) const AUDIT_GROUP_ARCHIVE: &str = "group.archive";
pub(crate) const AUDIT_BAN_CREATE: &str = "ban.create";
pub(crate) const AUDIT_BAN_REMOVE: &str = "ban.remove";
pub(crate) const AUDIT_OWNER_TRANSFER: &str = "owner.transfer";
pub(crate) const AUDIT_SERVER_PROFILE_UPDATE: &str = "server.profile.update";
pub(crate) const AUDIT_IDENTITY_DELETE: &str = "identity.delete";
pub(crate) const AUDIT_SESSIONS_REVOKE: &str = "sessions.revoke";

/// Maximum bytes a single identity may hold in reserved and committed blobs.
pub(crate) const BLOB_OWNER_QUOTA_BYTES: u64 = 1024 * 1024 * 1024;

/// Aggregate durable-storage budget for one identity across envelopes, group
/// log ciphertext, blobs, avatars, and KeyPackages.
pub(crate) const IDENTITY_STORAGE_QUOTA_BYTES: u64 = 4 * 1024 * 1024 * 1024;

/// Minimum number of bytes charged for one live blob reservation. Tiny
/// reservations still consume a SQLite row, chunk metadata, and potentially an
/// inode, so they must not be effectively free.
pub(crate) const BLOB_MIN_ACCOUNTING_BYTES: u64 = 4 * 1024;

/// Maximum number of uncommitted blob reservations one identity may hold.
pub(crate) const MAX_LIVE_BLOB_RESERVATIONS_PER_IDENTITY: i64 = 1024;

/// Maximum expired rows removed by one bounded blob sweep.
pub(crate) const BLOB_SWEEP_LIMIT: usize = 256;

/// Maximum expired envelope rows removed by one bounded sweep.
pub(crate) const ENVELOPE_SWEEP_LIMIT: usize = 512;

/// Maximum expired or consumed one-time-prekey rows removed by one sweep.
pub(crate) const OPK_SWEEP_LIMIT: usize = 256;

/// Default free-space floor below which the relay refuses durable writes.
pub(crate) const MIN_FREE_DISK_BYTES: u64 = 1024 * 1024 * 1024;

/// Maximum expired invite rows removed by one bounded sweep.
pub(crate) const INVITE_SWEEP_LIMIT: usize = 256;

/// Expired or revoked invites are retained for owner visibility for this long
/// before bounded background pruning removes them.
pub(crate) const INVITE_RETENTION_MS: u64 = 30 * 24 * 60 * 60 * 1_000;

/// Maximum expired/decided group join requests removed by one bounded sweep.
pub(crate) const GROUP_JOIN_SWEEP_LIMIT: usize = 256;

/// How long a target's consent to receive group ownership remains valid.
pub(crate) const GROUP_TRANSFER_CONSENT_TTL_MS: u64 = 24 * 60 * 60 * 1_000;

/// Default queued-envelope retention (30 days, per `docs/server.md`).
pub(crate) const ENVELOPE_TTL_MS: u64 = 30 * 24 * 60 * 60 * 1_000;

/// Length of a keyed sender tag in bytes.
///
/// 128 bits is enough that an accidental collision between two identities is
/// negligible (birthday bound near 2^-64 for any realistic relay population),
/// while the tag is still short enough to index and compare cheaply.
pub(crate) const SENDER_TAG_BYTES: usize = 16;

/// `server_meta` key holding the per-relay sender-tag key.
const SENDER_TAG_KEY_META: &str = "sender_tag_key";
/// `server_meta` key recording the sender-linkage schema generation.
const SENDER_TAG_SCHEMA_META: &str = "sender_tag_schema";
/// Current sender-linkage schema generation.
const SENDER_TAG_SCHEMA_VERSION: u32 = 1;
/// Domain label for the sender-tag subkey.
const SENDER_TAG_LABEL: &[u8] = b"Syna/v1/sender-index-tag";
/// Domain label for the reversible sender sealing subkey.
const SENDER_SEAL_LABEL: &[u8] = b"Syna/v1/sender-index-seal";
/// Associated data bound into every sealed sender value.
const SENDER_SEAL_AAD: &[u8] = b"Syna/v1/sender-index-seal\x00";

/// Key material for sender index minimization (MET-03).
///
/// The relay stores a deterministic 128-bit HMAC tag wherever an index or
/// quota comparison needs the sender, and a separately keyed AES-256-GCM copy
/// only where the wire response still requires the raw Syna ID (the group
/// message `sender_id` field). Both subkeys are derived from one random
/// per-relay key held in `server_meta`, never from a client-visible value.
///
/// A partial database dump that does not include `server_meta` cannot map a
/// tag or a sealed row back to a Syna ID. A dump that includes the key can
/// recompute tags for candidate IDs and decrypt sealed values; the envelope
/// body still carries the sender until MET-13.
#[derive(Clone)]
pub(crate) struct SenderTagKey {
    tag_key: [u8; 32],
    seal_key: AeadKey,
}

impl SenderTagKey {
    /// Derives the tag and sealing subkeys from one per-relay key.
    pub(crate) fn from_bytes(bytes: &[u8]) -> Result<Self, StoreError> {
        let bytes: [u8; 32] = bytes.try_into().map_err(|_| StoreError::Conflict)?;
        let tag_key = syna_core::crypto::hmac_sha256(&bytes, SENDER_TAG_LABEL)?;
        let seal_bytes = syna_core::crypto::hmac_sha256(&bytes, SENDER_SEAL_LABEL)?;
        Ok(Self {
            tag_key,
            seal_key: AeadKey::from_slice(&seal_bytes)?,
        })
    }

    /// Returns the stable 32-hex-character tag for one sender on this relay.
    #[must_use]
    pub(crate) fn tag(&self, sender: SynaId) -> String {
        let mut message = Vec::with_capacity(SENDER_TAG_BYTES + 16);
        message.extend_from_slice(b"sender\x00");
        message.extend_from_slice(sender.as_bytes());
        // hmac_sha256 only fails for an invalid key length; the subkey is
        // always 32 bytes here, so a failure is impossible.
        let digest = syna_core::crypto::hmac_sha256(&self.tag_key, &message)
            .expect("32-byte HMAC key is valid");
        SynaId::from_bytes(
            digest[..SENDER_TAG_BYTES]
                .try_into()
                .expect("tag prefix is 16 bytes"),
        )
        .to_hex()
    }

    /// Encrypts a sender so the group fetch wire field can still be served.
    pub(crate) fn seal(&self, sender: SynaId) -> Result<Vec<u8>, StoreError> {
        let nonce = random_bytes::<NONCE_LEN>()?;
        let ciphertext = self
            .seal_key
            .seal(&nonce, SENDER_SEAL_AAD, sender.as_bytes())?;
        let mut sealed = Vec::with_capacity(NONCE_LEN + ciphertext.len());
        sealed.extend_from_slice(&nonce);
        sealed.extend_from_slice(&ciphertext);
        Ok(sealed)
    }

    /// Decrypts a value written by [`Self::seal`].
    pub(crate) fn open(&self, sealed: &[u8]) -> Result<SynaId, StoreError> {
        if sealed.len() != NONCE_LEN + 16 + 16 {
            return Err(StoreError::Conflict);
        }
        let (nonce, ciphertext) = sealed.split_at(NONCE_LEN);
        let nonce: [u8; NONCE_LEN] = nonce.try_into().map_err(|_| StoreError::Conflict)?;
        let plaintext = self.seal_key.open(&nonce, SENDER_SEAL_AAD, ciphertext)?;
        let bytes: [u8; 16] = plaintext
            .as_slice()
            .try_into()
            .map_err(|_| StoreError::Conflict)?;
        Ok(SynaId::from_bytes(bytes))
    }
}

/// Deleted identity tombstones remain in place for 180 days before a manual
/// purge review. Re-registration is refused for as long as the row exists.
pub(crate) const TOMBSTONE_RETENTION_MS: u64 = 180 * 24 * 60 * 60 * 1_000;

/// Hard ceiling for one decoded envelope (1 MiB, per `docs/server.md`).
pub(crate) const MAX_ENVELOPE_BYTES: usize = 1024 * 1024;
/// Hard ceiling for one decoded v2 envelope (MET-13).
///
/// The body keeps the same 1 MiB bucket ceiling; the allowance covers the
/// routing prefix and a sealed 64-byte-class header. The relay never stores a
/// v2 envelope larger than this.
pub(crate) const MAX_ENVELOPE_V2_BYTES: usize = MAX_ENVELOPE_BYTES + 2 * 1024;

/// Total ciphertext-byte budget for one mailbox or group message page.
pub(crate) const MAX_FETCH_PAGE_BYTES: u64 = 4 * 1024 * 1024;

/// Bound for one client-visible envelope idempotency key.
pub(crate) const MAX_ENVELOPE_ID_BYTES: usize = 64;

/// Maximum length of one UnifiedPush endpoint capability URL.
pub(crate) const MAX_PUSH_ENDPOINT_BYTES: usize = 2_048;

/// Maximum length of an optional UnifiedPush distributor instance label.
pub(crate) const MAX_PUSH_INSTANCE_BYTES: usize = 128;

/// Consecutive failed wake POSTs after which an endpoint is retired.
const PUSH_RETIRE_FAILURE_COUNT: i64 = 10;
/// Age of an unbroken failure streak after which an endpoint is retired.
const PUSH_RETIRE_FAILURE_AGE_MS: u64 = 7 * 24 * 60 * 60 * 1_000;

/// Hard ceiling for one decoded MLS group message ciphertext.
pub(crate) const MAX_MLS_MESSAGE_BYTES: usize = 1024 * 1024;
/// Hard cap on one group's stored message rows.
pub(crate) const MAX_GROUP_MESSAGES: i64 = 10_000;
/// Per-sender share of the row cap. At least two senders always fit.
pub(crate) const MAX_GROUP_MESSAGES_PER_SENDER: i64 = MAX_GROUP_MESSAGES / 2;
/// Hard cap on signed membership events retained per group.
pub(crate) const MAX_GROUP_EVENTS_PER_GROUP: i64 = 1_000;
/// Maximum age of a retained group event row.
///
/// Group events carry the historical display name and avatar reference, so the
/// sync log is also the relay's only profile history. Keep the current signed
/// state forever (in `groups.state`) and the newest 30 days of events; older
/// name/avatar history is pruned on append. Clients that fall behind resync the
/// current state, exactly as they already do when the 1,000-row window moves.
pub(crate) const GROUP_EVENT_RETENTION_MS: u64 = 30 * DAY_MS;
/// Maximum number of group events returned by one history page.
pub(crate) const MAX_GROUP_EVENT_PAGE: u32 = 100;
/// Hard cap on one group's stored ciphertext bytes (before SQLite overhead).
pub(crate) const MAX_GROUP_LOG_BYTES: i64 = 256 * 1024 * 1024;
/// Per-sender share of the group log byte cap.
pub(crate) const MAX_GROUP_LOG_BYTES_PER_SENDER: i64 = MAX_GROUP_LOG_BYTES / 2;
/// Default lifetime for relay-side group log ciphertext (180 days).
pub(crate) const DEFAULT_GROUP_LOG_RETENTION_DAYS: u64 = 180;
/// Hard cap on live groups owned by one identity.
pub(crate) const MAX_GROUPS_OWNED_PER_IDENTITY: i64 = 100;
/// Maximum members in one group mirror, matching `syna_core::group::MAX_GROUP_MEMBERS`.
pub(crate) const MAX_GROUP_MEMBERS: usize = 256;
/// Maximum group log rows removed by one retention sweep.
pub(crate) const GROUP_LOG_SWEEP_LIMIT: usize = 256;
/// Maximum old, unreferenced filesystem entries examined by one orphan sweep.
pub(crate) const ORPHAN_SWEEP_LIMIT: usize = 4_096;
/// An unreferenced file must be at least this old before an orphan sweep removes
/// it, so an in-progress upload or a just-created avatar is never collected.
pub(crate) const ORPHAN_FILE_SAFETY_AGE_MS: u64 = 24 * 60 * 60 * 1_000;

/// Maximum uncommitted avatar uploads retained for one user, group, or server.
pub(crate) const MAX_PENDING_AVATARS: usize = 4;
/// How long an uncommitted avatar upload may wait for its signed commit.
pub(crate) const AVATAR_PENDING_TTL_MS: u64 = 60 * 60 * 1_000;

const DAY_MS: u64 = 24 * 60 * 60 * 1_000;

/// Maximum decoded size of one uploaded MLS KeyPackage.
pub(crate) const MAX_KEY_PACKAGE_BYTES: usize = 64 * 1024;

/// Maximum number of KeyPackages accepted in one upload batch.
pub(crate) const MAX_KEY_PACKAGES_PER_UPLOAD: usize = 100;
/// Hard cap on one identity's live (unused, unexpired) KeyPackages.
pub(crate) const MAX_LIVE_KEY_PACKAGES: usize = 1_000;

/// Maximum total decoded bytes accepted in one KeyPackage upload batch.
pub(crate) const MAX_KEY_PACKAGE_UPLOAD_BYTES: usize = 1024 * 1024;

/// Stored KeyPackage lifetime (30 days).
pub(crate) const KEY_PACKAGE_TTL_MS: u64 = 30 * 24 * 60 * 60 * 1_000;

/// Bound on expired KeyPackage rows removed by one upload or fetch.
const KEY_PACKAGE_SWEEP_LIMIT: usize = 256;

/// Per-identity queue byte cap. v1 has one mailbox per identity.
pub(crate) const MAILBOX_MAX_BYTES: u64 = 1024 * 1024 * 1024;

/// Secondary envelope-count guard; the byte quota is the normative limit.
pub(crate) const MAILBOX_MAX_ENVELOPES: u64 = 100_000;

/// Per-code Argon2id salt length in bytes.
const CODE_SALT_BYTES: usize = 16;
/// Stored Argon2id digest length in bytes.
const CODE_HASH_BYTES: usize = 32;
/// Argon2id memory cost in KiB, matching the setup-token profile in the docs.
const CODE_ARGON2_MEMORY_KIB: u32 = 64 * 1024;
/// Argon2id iteration count.
const CODE_ARGON2_ITERATIONS: u32 = 3;
/// Argon2id parallelism.
const CODE_ARGON2_PARALLELISM: u32 = 1;
/// Maximum active invites considered by a code-only redemption.
const INVITE_MAX_CANDIDATES: usize = 20;

/// Default lifetime of a group invite link (7 days).
pub(crate) const GROUP_INVITE_DEFAULT_TTL_MS: u64 = 7 * 24 * 60 * 60 * 1_000;
/// Longest accepted group invite lifetime (30 days).
pub(crate) const GROUP_INVITE_MAX_TTL_MS: u64 = 30 * 24 * 60 * 60 * 1_000;
/// Default number of join requests one group invite admits.
pub(crate) const GROUP_INVITE_DEFAULT_MAX_USES: u32 = 1;
/// Maximum number of join requests one group invite admits.
pub(crate) const GROUP_INVITE_MAX_USES: u32 = 100;
/// Maximum number of active group invite rows verified by one redemption.
const GROUP_INVITE_MAX_CANDIDATES: usize = 20;
/// Default number of join requests returned by one owner page.
pub(crate) const GROUP_JOIN_DEFAULT_PAGE: u32 = 100;
/// Maximum number of join requests returned by one owner page.
pub(crate) const GROUP_JOIN_MAX_PAGE: u32 = 200;

#[derive(Clone, Copy)]
struct EnvelopeQueueLimits {
    max_envelopes: u64,
    max_bytes: u64,
}

impl EnvelopeQueueLimits {
    const DEFAULT: Self = Self {
        max_envelopes: MAILBOX_MAX_ENVELOPES,
        max_bytes: MAILBOX_MAX_BYTES,
    };
}

/// A queued ciphertext envelope.
#[derive(Clone, Debug)]
pub(crate) struct StoredEnvelope {
    pub seq: u64,
    pub envelope: Vec<u8>,
    pub received_at: u64,
}

/// One ciphertext row in a group's MLS message log.
#[derive(Clone, Debug)]
pub(crate) struct StoredGroupMessage {
    pub seq: u64,
    pub sender_id: String,
    pub epoch: u64,
    pub ciphertext: Vec<u8>,
    pub created_at: u64,
    pub kind: String,
    pub recipient_id: Option<String>,
}

/// A new group log row to append.
pub(crate) struct NewGroupMessage<'a> {
    pub group_id: GroupId,
    pub sender: SynaId,
    pub epoch: u64,
    pub ciphertext: &'a [u8],
    pub kind: &'a str,
    pub recipient_id: Option<&'a str>,
    pub client_message_id: Option<&'a str>,
    pub now_ms: u64,
}

/// The sequence assigned to a group log append and whether it was a retry.
pub(crate) struct AppendedGroupMessage {
    pub seq: u64,
    pub duplicate: bool,
}

/// Existing content compared against a client message ID retry.
struct ExistingGroupMessage {
    seq: i64,
    epoch: i64,
    kind: String,
    recipient_id: Option<String>,
    ciphertext: Vec<u8>,
}

/// One unused MLS KeyPackage taken from an identity's stock.
pub(crate) struct TakenKeyPackage {
    pub package_id: String,
    pub package: Vec<u8>,
}

/// Reservation metadata needed to authorize and validate an upload.
pub(crate) struct BlobUpload {
    pub owner: SynaId,
    pub ciphertext_size: u64,
    pub upload_token_hash: [u8; 32],
    pub state: String,
    pub expires_at: u64,
    /// Plaintext bytes per chunk agreed at reservation; `None` for legacy
    /// single-PUT reservations.
    pub chunk_size: Option<u32>,
    pub chunk_count: Option<u32>,
    pub completed: bool,
    /// Optional SHA-256 of the whole ciphertext, supplied by the client.
    pub ciphertext_hash: Option<[u8; 32]>,
}

/// A new blob reservation row.
pub(crate) struct BlobReservation<'a> {
    pub id: &'a str,
    pub owner: SynaId,
    pub ciphertext_size: u64,
    pub upload_token_hash: &'a [u8; 32],
    pub chunk_size: Option<u32>,
    pub chunk_count: Option<u32>,
    pub ciphertext_hash: Option<&'a [u8; 32]>,
    pub created_at: u64,
    pub expires_at: u64,
}

/// One received ciphertext chunk.
pub(crate) struct StoredBlobChunk {
    pub index: u32,
    pub sha256: [u8; 32],
    pub size: u64,
}

type BlobUploadRow = (
    String,
    i64,
    Vec<u8>,
    String,
    i64,
    Option<i64>,
    Option<i64>,
    i64,
    Option<Vec<u8>>,
);

/// Metadata needed to authorize a blob download.
pub(crate) struct BlobDownload {
    pub owner: SynaId,
    pub ciphertext_size: u64,
    pub granted: bool,
}

/// Caller identity presented to a blob cancellation.
pub(crate) enum BlobCancelAccess<'a> {
    /// Authenticated owner bearer token.
    Owner(SynaId),
    /// SHA-256 of a scoped blob upload token.
    UploadToken(&'a [u8; 32]),
}

/// Result of a cancellation attempt.
#[derive(Debug, PartialEq, Eq)]
pub(crate) enum BlobCancelOutcome {
    /// The row and its chunk/grant rows were removed, or nothing existed to remove.
    Deleted,
    /// No blob row exists for this ID.
    NotFound,
    /// The caller does not own the blob or presented the wrong upload token.
    Forbidden,
    /// An upload token tried to cancel a committed blob.
    Committed,
    /// The blob has at least one recipient grant and may never be deleted.
    Granted,
}

/// A stored signed group mirror.
pub(crate) struct StoredGroup {
    pub name: String,
    pub epoch: u64,
    pub revision: u64,
    pub membership_hash: [u8; 32],
    pub state: Vec<u8>,
    pub updated_at: u64,
    pub avatar_id: Option<String>,
    pub avatar_hash: Option<Vec<u8>>,
    /// Latest signed event that produced `state`, when one was supplied.
    pub event: Option<Vec<u8>>,
    /// Lowercase hex actor of `event`, when one was supplied.
    pub event_actor: Option<String>,
    /// Ed25519 signing public key of the actor that signed `event`.
    pub event_actor_public: Option<Vec<u8>>,
}

/// One signed membership event retained in a group's event log.
pub(crate) struct StoredGroupEvent {
    /// Per-group storage sequence, starting at 1.
    pub event_seq: u64,
    /// Exact signed `GroupEvent` bytes.
    pub event: Vec<u8>,
    /// Lowercase hex actor of the event.
    pub event_actor: String,
    /// Ed25519 signing public key of the actor that signed the event.
    pub event_actor_public: Vec<u8>,
    /// Server receive time in Unix milliseconds.
    pub created_at: u64,
}

/// A group-scoped avatar row.
#[derive(Clone, Debug)]
pub(crate) struct StoredGroupAvatar {
    pub avatar_id: String,
    pub uploader: String,
    pub hash: Vec<u8>,
    pub mime: String,
}

/// A server-scoped avatar upload row.
#[derive(Clone, Debug)]
pub(crate) struct StoredServerAvatar {
    pub avatar_id: String,
    pub uploader: String,
    pub hash: Vec<u8>,
    pub mime: String,
}

/// Avatar storage scope for pending-upload cleanup.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum AvatarScope {
    User,
    Group,
    Server,
}

/// One unreferenced avatar row removed by the pending-upload sweeper.
pub(crate) struct SweptAvatar {
    pub scope: AvatarScope,
    pub avatar_id: String,
}

/// Metadata for one persisted member invite.
pub(crate) struct StoredInvite {
    pub invite_id: String,
    pub created_at: u64,
    pub expires_at: u64,
    pub max_uses: u32,
    pub uses: u32,
    pub revoked_at: Option<u64>,
}

/// Metadata for one persisted group invite link.
pub(crate) struct StoredGroupInvite {
    pub invite_id: String,
    pub created_at: u64,
    pub expires_at: u64,
    pub max_uses: u32,
    pub uses: u32,
    pub revoked_at: Option<u64>,
}

/// An active group invite row with the secret material needed to verify a code.
pub(crate) struct GroupInviteCandidate {
    invite_id: String,
    code_salt: Vec<u8>,
    code_hash: Vec<u8>,
    kdf_memory_kib: Option<i64>,
    kdf_iterations: Option<i64>,
    kdf_parallelism: Option<i64>,
}

/// The join request created or reused by one redemption.
pub(crate) struct GroupJoinRedemption {
    pub request_id: String,
    /// True when an existing pending request was returned without spending a use.
    pub existing: bool,
}

/// One pending or decided request to join a group.
pub(crate) struct StoredGroupJoinRequest {
    pub request_id: String,
    pub group_id: String,
    pub syna_id: String,
    pub invite_id: String,
    pub created_at: u64,
    pub status: String,
    pub decided_by: Option<String>,
    pub decided_at: Option<u64>,
}

/// The outcome of an owner decision on a join request.
pub(crate) struct GroupJoinDecision {
    pub request_id: String,
    pub syna_id: String,
    pub status: String,
}

/// One owner-managed identity ban.
pub(crate) struct StoredBan {
    pub syna_id: String,
    pub banned_by: String,
    pub created_at: u64,
    pub reason: Option<String>,
}

/// One active identity in the relay's bounded owner-visible member directory.
///
/// The directory intentionally carries identifiers, roles, and join times only.
/// Signed display names and avatar references stay inside the identity document
/// and are not copied into the owner view.
pub(crate) struct StoredServerMember {
    pub syna_id: String,
    pub role: String,
    pub created_at: u64,
}

/// One active UnifiedPush wake endpoint for an identity.
///
/// The endpoint is a capability URL: it is never logged in full or returned to
/// another identity.
pub(crate) struct StoredPushEndpoint {
    pub endpoint: String,
}

/// One bounded owner-audit row.
pub(crate) struct StoredAuditEntry {
    pub id: i64,
    pub actor: String,
    pub action: String,
    pub target: Option<String>,
    pub created_at: u64,
    /// Compact JSON metadata, never message content or secret material.
    pub metadata: Option<String>,
}

/// An active invite row with the secret material needed to verify a code.
pub(crate) struct InviteCandidate {
    invite_id: String,
    code_salt: Vec<u8>,
    code_hash: Vec<u8>,
    kdf_memory_kib: Option<i64>,
    kdf_iterations: Option<i64>,
    kdf_parallelism: Option<i64>,
}

/// Persisted verifier for the one-time owner setup code.
///
/// The raw setup code is never stored. Only the per-startup salt, Argon2id
/// digest, and creation timestamp live in `server_meta`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct StoredSetupCode {
    pub salt: [u8; CODE_SALT_BYTES],
    pub hash: [u8; CODE_HASH_BYTES],
    pub created_at: u64,
}

/// A group summary returned to a member.
pub(crate) struct GroupSummary {
    pub group_id: String,
    pub name: String,
    pub epoch: u64,
    pub revision: u64,
    pub updated_at: u64,
    /// Hash of the latest signed membership event, as a consistency checkpoint
    /// (MET-01). `None` only for a group whose event bytes do not decode, which
    /// clients must treat as "cannot check" rather than "consistent".
    pub latest_event_hash: Option<String>,
}

/// Avatar and blob identifiers whose backing files should be removed after an
/// identity deletion commits.
pub(crate) struct DeletedIdentity {
    pub avatar_ids: Vec<String>,
    pub blob_ids: Vec<String>,
}

/// Store errors.
#[derive(Debug, Error)]
pub(crate) enum StoreError {
    #[error("database error: {0}")]
    Db(rusqlite::Error),
    #[error("database file error: {0}")]
    Io(#[from] std::io::Error),
    #[error("recipient mailbox not found")]
    NotFound,
    #[error("stored server metadata is invalid")]
    Conflict,
    #[error("token generation failed: {0}")]
    Crypto(#[from] CryptoError),
    #[error("blob not found")]
    BlobNotFound,
    #[error("blob quota exceeded")]
    BlobQuotaExceeded,
    #[error("identity storage quota exceeded")]
    StorageQuotaExceeded,
    #[error("relay storage is below the free-space watermark")]
    RelayStorageFull,
    #[error("sealed server secret is missing or could not be opened")]
    SealedSecret,
    #[error("sender-tag key is missing from a database that requires it")]
    SenderTagKeyMissing,
    #[error("database uses a newer sender-linkage schema than this binary supports")]
    SenderTagDowngrade,
    #[error("sender-linkage migration found inconsistent row counts")]
    SenderTagMigrationMismatch,
    #[error("sealed delivery token is unknown, expired, or for another mailbox")]
    SealedTokenInvalid,
    #[error("sealed delivery token was already used")]
    SealedTokenUsed,
    #[error("sealed delivery token quota exceeded")]
    SealedTokenQuota,
    #[error("owner-audit hash chain is broken at entry {id}")]
    AuditChainBroken {
        /// Id of the first entry that does not verify.
        id: i64,
    },
    #[error("replay cache is full")]
    ReplayCacheFull,
    #[error("too many live blob reservations")]
    BlobReservationQuota,
    #[error("blob is not committed")]
    BlobNotCommitted,
    #[error("caller does not own the blob")]
    BlobForbidden,
    #[error("recipient mailbox not found")]
    UnknownRecipient,
    #[error("group already exists")]
    GroupExists,
    #[error("group not found")]
    GroupNotFound,
    #[error("group still has other members")]
    GroupNotEmpty,
    #[error("caller is not authorized for this group operation")]
    NotAuthorized,
    #[error("group state changed concurrently")]
    GroupChanged,
    #[error("group member is not registered on this relay")]
    UnknownGroupMember,
    #[error("group membership exceeds the member limit")]
    GroupTooLarge,
    #[error("envelope exceeds the size limit")]
    EnvelopeTooLarge,
    #[error("envelope id is empty or exceeds the length limit")]
    EnvelopeIdInvalid,
    #[error("envelope id was already used by this sender with different content")]
    EnvelopeIdConflict,
    #[error("MLS message is empty")]
    MlsMessageEmpty,
    #[error("MLS message exceeds the size limit")]
    MlsMessageTooLarge,
    #[error("group message log is full")]
    GroupLogFull,
    #[error("sender has reached its share of the group message log")]
    GroupSenderQuota,
    #[error("avatar upload is missing or does not match the commit")]
    AvatarInvalid,
    #[error("identity owns too many live groups")]
    GroupQuota,
    #[error("too many live KeyPackages")]
    KeyPackageQuota,
    #[error("client message ID was already used with different content")]
    MessageIdConflict,
    #[error("KeyPackage is empty, malformed, or too large")]
    KeyPackageInvalid,
    #[error("KeyPackage upload exceeds the size limit")]
    KeyPackageUploadTooLarge,
    #[error("mailbox queue quota exceeded")]
    MailboxQuotaExceeded,
    #[error("server owner cannot delete their identity")]
    OwnerCannotDelete,
    #[error("caller is not the server owner")]
    OwnerTransferForbidden,
    #[error("owner transfer target is not an eligible member")]
    OwnerTransferInvalidTarget,
    #[error("identity still belongs to groups: {0:?}")]
    GroupMembershipPending(Vec<String>),
    #[error("invite is invalid, expired, revoked, or fully used")]
    InviteInvalid,
    #[error("group invite is invalid, expired, revoked, or fully used")]
    GroupInviteInvalid,
    #[error("identity is already a member of this group")]
    AlreadyGroupMember,
    #[error("join request not found")]
    JoinRequestNotFound,
    #[error("join request was already decided")]
    JoinRequestDecided,
    #[error("identity is already registered")]
    IdentityExists,
    #[error("server already has an owner")]
    OwnerExists,
    #[error("identity is deleted and cannot be re-registered")]
    IdentityDeleted,
    #[error("identity is banned")]
    Banned,
    #[error("identity is not registered or has been deleted")]
    PushRegistrationUnauthorized,
    #[error("server owner cannot be banned")]
    OwnerCannotBeBanned,
    #[error("an identity that owns a group cannot be banned")]
    GroupOwnerCannotBeBanned,
    #[error("ban reason exceeds the length limit")]
    BanReasonTooLong,
    #[error("code hashing failed")]
    CodeHash,
}

impl From<rusqlite::Error> for StoreError {
    fn from(error: rusqlite::Error) -> Self {
        // Storage triggers RAISE these stable messages. Map them back to typed
        // errors so the HTTP layer returns 507/409 instead of a generic 500.
        let text = error.to_string();
        if text == "identity_storage_quota" {
            Self::StorageQuotaExceeded
        } else {
            Self::Db(error)
        }
    }
}

/// Opens an additional connection to an already-migrated database.
///
/// The pool uses this instead of [open] so schema creation/migration is not run
/// concurrently by every reader. WAL lets these connections read concurrently;
/// SQLite's single-writer rule still applies to writes.
pub(crate) fn open_replica(path: &str) -> Result<Connection, StoreError> {
    restrict_database_permissions(path)?;
    let connection = Connection::open(path)?;
    configure_connection(&connection)?;
    let key_path = sender_tag_key_path(Path::new(path));
    let key = read_sender_tag_key_file(&key_path)?.ok_or(StoreError::SenderTagKeyMissing)?;
    install_sender_tag_key(&connection, &key)?;
    Ok(connection)
}

/// Applies the per-connection SQLite pragmas. Cache, mmap, busy timeout, and
/// WAL checkpoint frequency come from the detected hardware profile; explicit
/// operator overrides are handled there.
fn configure_connection(connection: &Connection) -> Result<(), StoreError> {
    let profile = crate::hardware::profile();
    let cache_kib = (profile.sqlite_cache_bytes / 1024).max(1);
    connection.execute_batch(&format!(
        r#"
        PRAGMA journal_mode = WAL;
        PRAGMA foreign_keys = ON;
        PRAGMA busy_timeout = {busy};
        PRAGMA synchronous = FULL;
        PRAGMA temp_store = MEMORY;
        PRAGMA cache_size = -{cache};
        PRAGMA mmap_size = {mmap};
        PRAGMA wal_autocheckpoint = {checkpoint};
        "#,
        busy = profile.db_busy_timeout_ms,
        cache = cache_kib,
        mmap = profile.sqlite_mmap_bytes,
        checkpoint = profile.wal_autocheckpoint_pages,
    ))?;
    Ok(())
}

/// Returns the key file for a file-backed database.
///
/// The key deliberately lives beside the database rather than in
/// `server_meta`: a database dump alone must not be able to recompute sender
/// tags or open `sender_sealed` group senders. Backups copy this file as key
/// material.
pub(crate) fn sender_tag_key_path(database_path: &Path) -> PathBuf {
    let name = database_path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("syna.db");
    database_path.with_file_name(format!("{name}.sender-tag.key"))
}

fn read_sender_tag_key_file(path: &Path) -> Result<Option<[u8; 32]>, StoreError> {
    match std::fs::read(path) {
        Ok(bytes) => {
            let bytes: [u8; 32] = bytes.try_into().map_err(|_| StoreError::Conflict)?;
            Ok(Some(bytes))
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(StoreError::Io(error)),
    }
}

fn write_sender_tag_key_file(path: &Path, bytes: &[u8; 32]) -> Result<(), StoreError> {
    use std::io::Write;
    #[cfg(unix)]
    use std::os::unix::fs::OpenOptionsExt;

    let mut options = std::fs::OpenOptions::new();
    options.create_new(true).write(true);
    #[cfg(unix)]
    options.mode(0o600);
    let mut file = options.open(path)?;
    file.write_all(bytes)?;
    file.sync_all()?;
    Ok(())
}

/// Installs the per-connection key into a TEMP table.
///
/// Store functions receive only a `Connection`; a TEMP table keeps the
/// database-readable state free of the key while avoiding a key parameter on
/// every quota/idempotency call. Replicas install the same file key when the
/// pool opens them.
fn install_sender_tag_key(connection: &Connection, key: &[u8; 32]) -> Result<(), StoreError> {
    connection.execute_batch(
        "CREATE TEMP TABLE IF NOT EXISTS sender_tag_key_mem (key BLOB NOT NULL);
         DELETE FROM sender_tag_key_mem;",
    )?;
    connection.execute(
        "INSERT INTO sender_tag_key_mem (key) VALUES (?1)",
        params![key.as_slice()],
    )?;
    Ok(())
}

/// Loads the sender-tag key from the connection's TEMP table, failing closed
/// when this connection was not initialized.
pub(crate) fn load_sender_tag_key(connection: &Connection) -> Result<SenderTagKey, StoreError> {
    let stored: Option<Vec<u8>> = connection
        .query_row("SELECT key FROM sender_tag_key_mem", [], |row| row.get(0))
        .optional()?;
    match stored {
        Some(bytes) => SenderTagKey::from_bytes(&bytes),
        None => Err(StoreError::SenderTagKeyMissing),
    }
}

/// Loads or migrates the sender-tag key and installs it for this connection.
///
/// A legacy database keeps one raw key in `server_meta`; the first open under
/// this build writes that key to the sibling file and removes the raw row. A
/// tag-bearing database whose file/key is missing fails closed; a fresh
/// database creates a new file.
fn load_or_create_sender_tag_key(
    database_path: &str,
    connection: &Connection,
) -> Result<[u8; 32], StoreError> {
    let stored: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = ?1",
            params![SENDER_TAG_KEY_META],
            |row| row.get(0),
        )
        .optional()?;
    let stored: Option<[u8; 32]> = stored
        .map(|bytes| bytes.try_into().map_err(|_| StoreError::Conflict))
        .transpose()?;

    if database_path == ":memory:" {
        let key = match stored {
            Some(key) => key,
            None => random_bytes::<32>()?,
        };
        install_sender_tag_key(connection, &key)?;
        return Ok(key);
    }

    let key_path = sender_tag_key_path(Path::new(database_path));
    let file_key = read_sender_tag_key_file(&key_path)?;
    let key = match (file_key, stored) {
        (Some(file), Some(legacy)) => {
            if file != legacy {
                return Err(StoreError::Conflict);
            }
            connection.execute(
                "DELETE FROM server_meta WHERE key = ?1",
                params![SENDER_TAG_KEY_META],
            )?;
            file
        }
        (Some(file), None) => file,
        (None, Some(legacy)) => {
            write_sender_tag_key_file(&key_path, &legacy)?;
            connection.execute(
                "DELETE FROM server_meta WHERE key = ?1",
                params![SENDER_TAG_KEY_META],
            )?;
            legacy
        }
        (None, None) => {
            // A tag-bearing database must not silently receive a fresh key:
            // old tags and sealed group senders would become unreadable.
            let schema: Option<Vec<u8>> = connection
                .query_row(
                    "SELECT value FROM server_meta WHERE key = ?1",
                    params![SENDER_TAG_SCHEMA_META],
                    |row| row.get(0),
                )
                .optional()?;
            if schema.is_some() {
                return Err(StoreError::SenderTagKeyMissing);
            }
            let envelopes_tagged = has_column(connection, "envelopes", "sender_tag")?
                && !has_column(connection, "envelopes", "sender")?;
            let groups_tagged = has_column(connection, "group_messages", "sender_tag")?
                && !has_column(connection, "group_messages", "sender_id")?;
            if envelopes_tagged && groups_tagged {
                let rows: i64 = connection.query_row(
                    "SELECT (SELECT COUNT(*) FROM envelopes) + (SELECT COUNT(*) FROM group_messages)",
                    [],
                    |row| row.get(0),
                )?;
                if rows > 0 {
                    return Err(StoreError::SenderTagKeyMissing);
                }
            }
            let key = random_bytes::<32>()?;
            write_sender_tag_key_file(&key_path, &key)?;
            key
        }
    };
    install_sender_tag_key(connection, &key)?;
    Ok(key)
}

/// Reads the sender-linkage schema generation, refusing a newer database.
fn check_sender_tag_schema(connection: &Connection) -> Result<Option<u32>, StoreError> {
    let value: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = ?1",
            params![SENDER_TAG_SCHEMA_META],
            |row| row.get(0),
        )
        .optional()?;
    let Some(value) = value else {
        return Ok(None);
    };
    let text = std::str::from_utf8(&value).map_err(|_| StoreError::Conflict)?;
    let version: u32 = text.parse().map_err(|_| StoreError::Conflict)?;
    if version > SENDER_TAG_SCHEMA_VERSION {
        return Err(StoreError::SenderTagDowngrade);
    }
    Ok(Some(version))
}

/// Creates the group-log and group-storage triggers.
///
/// They must run only after a legacy table has been rebuilt with `sender_tag`;
/// SQLite resolves `NEW.<column>` when the trigger is created.
fn create_group_message_triggers(connection: &Connection) -> Result<(), StoreError> {
    connection.execute_batch(
        r#"
        CREATE TRIGGER IF NOT EXISTS group_log_usage_insert
        AFTER INSERT ON group_messages
        BEGIN
            INSERT INTO group_log_usage (group_id, rows, bytes)
            VALUES (NEW.group_id, 1, length(NEW.ciphertext))
            ON CONFLICT(group_id) DO UPDATE SET
                rows = rows + 1,
                bytes = bytes + excluded.bytes;
            INSERT INTO group_log_sender_usage (group_id, sender_tag, rows, bytes)
            VALUES (NEW.group_id, NEW.sender_tag, 1, length(NEW.ciphertext))
            ON CONFLICT(group_id, sender_tag) DO UPDATE SET
                rows = rows + 1,
                bytes = bytes + excluded.bytes;
        END;

        CREATE TRIGGER IF NOT EXISTS group_log_usage_delete
        AFTER DELETE ON group_messages
        BEGIN
            UPDATE group_log_usage
            SET rows = max(0, rows - 1),
                bytes = max(0, bytes - length(OLD.ciphertext))
            WHERE group_id = OLD.group_id;
            UPDATE group_log_sender_usage
            SET rows = max(0, rows - 1),
                bytes = max(0, bytes - length(OLD.ciphertext))
            WHERE group_id = OLD.group_id AND sender_tag = OLD.sender_tag;
            DELETE FROM group_log_sender_usage
            WHERE group_id = OLD.group_id AND sender_tag = OLD.sender_tag
              AND rows = 0 AND bytes = 0;
            DELETE FROM group_log_usage
            WHERE group_id = OLD.group_id AND rows = 0 AND bytes = 0;
        END;

        CREATE TRIGGER IF NOT EXISTS storage_group_messages_insert
        AFTER INSERT ON group_messages
        BEGIN
            INSERT INTO storage_sender_ledger (sender_tag, used_bytes)
            VALUES (NEW.sender_tag, length(NEW.ciphertext))
            ON CONFLICT(sender_tag) DO UPDATE
                SET used_bytes = used_bytes + excluded.used_bytes;
            SELECT RAISE(ABORT, 'identity_storage_quota')
            WHERE (SELECT used_bytes FROM storage_sender_ledger
                   WHERE sender_tag = NEW.sender_tag)
                > (SELECT value FROM storage_config WHERE key = 'identity_storage_bytes');
        END;

        CREATE TRIGGER IF NOT EXISTS storage_group_messages_delete
        AFTER DELETE ON group_messages
        BEGIN
            UPDATE storage_sender_ledger
            SET used_bytes = max(0, used_bytes - length(OLD.ciphertext))
            WHERE sender_tag = OLD.sender_tag;
        END;
        "#,
    )?;
    Ok(())
}

/// Opens the SQLite database and applies the M1 schema.
pub(crate) fn open(path: &str) -> Result<Connection, StoreError> {
    restrict_database_permissions(path)?;
    let connection = Connection::open(path)?;
    configure_connection(&connection)?;
    connection.execute_batch(
        r#"
        CREATE TABLE IF NOT EXISTS identities (
            syna_id TEXT PRIMARY KEY,
            bundle BLOB NOT NULL,
            role TEXT NOT NULL CHECK (role IN ('owner', 'member')),
            created_at INTEGER NOT NULL
        ) STRICT;

        -- A single relay has exactly one owner, even if two server processes
        -- race on the same SQLite database.
        CREATE UNIQUE INDEX IF NOT EXISTS identities_single_owner
            ON identities(role) WHERE role = 'owner';

        -- Deleted identities keep a Syna ID and signing public key tombstone so
        -- the same ID cannot be re-registered with a cached bundle.
        CREATE TABLE IF NOT EXISTS deleted_identities (
            syna_id TEXT PRIMARY KEY,
            signing_public BLOB NOT NULL,
            deleted_at INTEGER NOT NULL,
            purge_after INTEGER NOT NULL
        ) STRICT;

        CREATE TABLE IF NOT EXISTS mailboxes (
            syna_id TEXT PRIMARY KEY,
            next_seq INTEGER NOT NULL DEFAULT 1
        ) STRICT;

        CREATE TABLE IF NOT EXISTS envelopes (
            mailbox_id TEXT NOT NULL,
            seq INTEGER NOT NULL,
            envelope_id TEXT NOT NULL,
            -- Per-relay keyed tag of the sender, never the Syna ID (MET-03).
            sender_tag TEXT NOT NULL DEFAULT '',
            envelope BLOB NOT NULL,
            received_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            PRIMARY KEY (mailbox_id, seq),
            UNIQUE (mailbox_id, sender_tag, envelope_id)
        ) STRICT;

        -- Single-use recipient-issued sealed-delivery tokens (MET-07). Only
        -- the SHA-256 of the raw token is stored; a used token keeps its
        -- envelope id so a lost response can retry idempotently.
        CREATE TABLE IF NOT EXISTS sealed_tokens (
            token_hash BLOB PRIMARY KEY,
            mailbox_id TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            used_at INTEGER,
            used_envelope_id TEXT
        ) STRICT;

        CREATE INDEX IF NOT EXISTS sealed_tokens_mailbox
            ON sealed_tokens (mailbox_id, expires_at);

        -- `token` holds the lowercase hex SHA-256 digest of the bearer token,
        -- never the raw bearer token itself.
        CREATE TABLE IF NOT EXISTS tokens (
            token TEXT PRIMARY KEY,
            syna_id TEXT NOT NULL,
            expires_at INTEGER NOT NULL
        ) STRICT;

        -- One active UnifiedPush wake endpoint per identity and relay. The
        -- endpoint is a capability URL, so it stays out of logs and responses.
        -- failure_count counts consecutive failed wake POSTs; a success clears
        -- it. first_failure_at starts the current failure streak and is also
        -- cleared by success. An endpoint is retired after a bounded streak or
        -- when the streak reaches the documented age.
        CREATE TABLE IF NOT EXISTS push_endpoints (
            syna_id TEXT PRIMARY KEY,
            endpoint TEXT NOT NULL CHECK (length(endpoint) BETWEEN 1 AND 2048),
            instance TEXT CHECK (instance IS NULL OR length(instance) BETWEEN 1 AND 128),
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            last_success_at INTEGER,
            last_failure_at INTEGER,
            first_failure_at INTEGER,
            failure_count INTEGER NOT NULL DEFAULT 0 CHECK (failure_count >= 0)
        ) STRICT;

        -- Owner-managed identity bans are additive: they block authentication
        -- and re-admission but do not delete the identity, its tokens (banning
        -- removes those separately), or its group membership rows.
        CREATE TABLE IF NOT EXISTS bans (
            syna_id TEXT PRIMARY KEY,
            banned_by TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            reason TEXT
        ) STRICT;

        -- Owner-visible audit history. Rows are bounded to the newest
        -- `AUDIT_LOG_MAX_ENTRIES` entries and carry identifiers only: never
        -- message plaintext, envelope ciphertext, prekeys, tokens, raw invite
        -- codes, IP addresses, or free-form server/group names.
        CREATE TABLE IF NOT EXISTS audit_log (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            actor TEXT NOT NULL,
            action TEXT NOT NULL,
            target TEXT,
            created_at INTEGER NOT NULL,
            metadata TEXT,
            -- Hash chain over (prev_hash, actor, action, target, created_at,
            -- metadata). A root or filesystem attacker can still rewrite the
            -- whole chain, but a row edit/delete that is not also applied to
            -- every later row is detectable, and the head hash is printed for
            -- an external sink.
            prev_hash BLOB,
            entry_hash BLOB
        ) STRICT;

        CREATE TABLE IF NOT EXISTS server_meta (
            key TEXT PRIMARY KEY,
            value BLOB NOT NULL
        ) STRICT;

        -- Invite codes are stored only as Argon2id digests with a per-invite
        -- salt. The raw code exists only in the create response.
        CREATE TABLE IF NOT EXISTS invites (
            invite_id TEXT PRIMARY KEY,
            code_salt BLOB NOT NULL,
            code_hash BLOB NOT NULL,
            created_by TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            max_uses INTEGER NOT NULL,
            uses INTEGER NOT NULL DEFAULT 0,
            revoked_at INTEGER,
            -- Argon2id parameters this verifier was created with. Storing them
            -- keeps a future parameter bump from invalidating live codes, and
            -- makes the cost of each verifier auditable.
            kdf_memory_kib INTEGER NOT NULL DEFAULT 65536,
            kdf_iterations INTEGER NOT NULL DEFAULT 3,
            kdf_parallelism INTEGER NOT NULL DEFAULT 1
        ) STRICT;

        CREATE INDEX IF NOT EXISTS invites_active
            ON invites (revoked_at, expires_at);

        -- Group invite links authorize a join request, never direct membership.
        -- Codes are stored only as Argon2id digests with a per-invite salt.
        -- The raw code exists only in the creating owner/admin response.
        CREATE TABLE IF NOT EXISTS group_invites (
            invite_id TEXT PRIMARY KEY,
            group_id TEXT NOT NULL,
            code_salt BLOB NOT NULL,
            code_hash BLOB NOT NULL,
            created_by TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            max_uses INTEGER NOT NULL CHECK (max_uses BETWEEN 1 AND 100),
            uses INTEGER NOT NULL DEFAULT 0,
            revoked_at INTEGER,
            kdf_memory_kib INTEGER NOT NULL DEFAULT 65536,
            kdf_iterations INTEGER NOT NULL DEFAULT 3,
            kdf_parallelism INTEGER NOT NULL DEFAULT 1
        ) STRICT;

        CREATE INDEX IF NOT EXISTS group_invites_group_active
            ON group_invites (group_id, revoked_at, expires_at);

        -- An owner/admin-approved join request is still only a request: the
        -- approving client must commit the signed membership/MLS change.
        CREATE TABLE IF NOT EXISTS group_join_requests (
            request_id TEXT PRIMARY KEY,
            group_id TEXT NOT NULL,
            syna_id TEXT NOT NULL,
            invite_id TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            status TEXT NOT NULL
                CHECK (status IN ('pending', 'approved', 'rejected', 'expired')),
            decided_by TEXT,
            decided_at INTEGER
        ) STRICT;

        CREATE INDEX IF NOT EXISTS group_join_requests_group_status
            ON group_join_requests (group_id, status, created_at);

        -- Bounded pruning of decided requests without scanning the whole table.
        CREATE INDEX IF NOT EXISTS group_join_requests_decided
            ON group_join_requests (status, decided_at, request_id);

        -- At most one pending request per group and identity. A decided
        -- request leaves the partial index, so the identity may request again
        -- after a rejection.
        CREATE UNIQUE INDEX IF NOT EXISTS group_join_requests_pending
            ON group_join_requests (group_id, syna_id)
            WHERE status = 'pending';

        -- Target consent for a group-ownership transfer. A transfer is refused
        -- unless the named target authenticated and accepted it recently.
        CREATE TABLE IF NOT EXISTS group_owner_consents (
            group_id TEXT NOT NULL,
            target TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            PRIMARY KEY (group_id, target)
        ) STRICT;

        CREATE TABLE IF NOT EXISTS opk_state (
            syna_id TEXT PRIMARY KEY,
            max_claimed_id INTEGER NOT NULL DEFAULT 0,
            -- PQXDH one-time prekeys use the same claim watermark pattern but a
            -- disjoint id namespace (bit 31 set), so they get their own column.
            pq_max_claimed_id INTEGER NOT NULL DEFAULT 0
        ) STRICT;

        -- Server-side one-time-prekey pool. A row is handed to exactly one
        -- claimer by a single DELETE ... RETURNING statement and is then gone,
        -- so two racing senders can never receive the same OPK. Legacy rows
        -- are seeded lazily from the identity bundle's embedded OPK.
        CREATE TABLE IF NOT EXISTS one_time_prekeys (
            syna_id TEXT NOT NULL,
            prekey_id INTEGER NOT NULL,
            pubkey BLOB NOT NULL,
            signature BLOB NOT NULL,
            -- ML-DSA-65 signature of a PQ-04 dual-signed one-time prekey.
            -- NULL for a v1-signed row, so a downgraded v1 view never serves a
            -- PQ-signed key to a client that cannot verify it.
            pq_signature BLOB,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            PRIMARY KEY (syna_id, prekey_id)
        ) STRICT;

        -- PQXDH one-time-prekey pool (PQ-03). Same one-shot claim semantics as
        -- `one_time_prekeys`; ids have bit 31 set and never collide with a PQ
        -- signed-prekey id. Rows are relay-stamped and expire after the same
        -- 90-day unused TTL as classical OPKs.
        CREATE TABLE IF NOT EXISTS pq_one_time_prekeys (
            syna_id TEXT NOT NULL,
            prekey_id INTEGER NOT NULL,
            pubkey BLOB NOT NULL,
            signature BLOB NOT NULL,
            pq_signature BLOB,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            PRIMARY KEY (syna_id, prekey_id)
        ) STRICT;

        -- The one current PQ signed prekey (PQSPK) per identity. A v2 bundle
        -- always carries a PQSPK, but the relay mirrors it here so expiry,
        -- rotation, and identity deletion have an explicit row to account for.
        CREATE TABLE IF NOT EXISTS pq_signed_prekeys (
            syna_id TEXT PRIMARY KEY,
            prekey_id INTEGER NOT NULL,
            pubkey BLOB NOT NULL,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            signature BLOB NOT NULL,
            pq_signature BLOB
        ) STRICT;

        -- The last v1 prekey bundle an identity published before it upgraded to
        -- PQXDH. It is the relay's dual-document serving path: a client that did
        -- not negotiate `pq-signatures` is served this classical view instead of
        -- a v2 document it cannot parse. The view keeps serving the classical
        -- one-time-prekey pool, so it drains as v1 senders claim keys and can
        -- never replay one.
        CREATE TABLE IF NOT EXISTS identity_v1_bundles (
            syna_id TEXT PRIMARY KEY,
            bundle BLOB NOT NULL
        ) STRICT;

        -- Identity avatars. Rows with a NULL `committed_at` are uploaded but not
        -- yet referenced by the signed identity document; the pending-upload
        -- sweeper removes them after `AVATAR_PENDING_TTL_MS`.
        CREATE TABLE IF NOT EXISTS avatars (
            avatar_id TEXT PRIMARY KEY,
            owner TEXT NOT NULL,
            hash BLOB NOT NULL,
            mime TEXT NOT NULL,
            size INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL,
            committed_at INTEGER
        ) STRICT;

        CREATE TABLE IF NOT EXISTS blobs (
            id TEXT PRIMARY KEY,
            owner TEXT NOT NULL,
            ciphertext_size INTEGER NOT NULL,
            state TEXT NOT NULL CHECK (state IN ('reserved', 'committed')),
            upload_token_hash BLOB NOT NULL,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            -- Chunked uploads record the plaintext chunk size and count at
            -- reservation. Legacy single-PUT reservations leave both NULL.
            chunk_size INTEGER,
            chunk_count INTEGER,
            -- Optional client-supplied SHA-256 of the whole ciphertext.
            ciphertext_sha256 BLOB,
            completed INTEGER NOT NULL DEFAULT 0,
            completed_at INTEGER
        ) STRICT;

        -- Per-chunk upload state for resumable uploads. Only the ciphertext
        -- digest is stored; chunk bytes live under `<blob_id>.part/`. The
        -- foreign key cascades chunk rows when a blob expires or is deleted.
        CREATE TABLE IF NOT EXISTS blob_chunks (
            blob_id TEXT NOT NULL REFERENCES blobs(id) ON DELETE CASCADE,
            chunk_index INTEGER NOT NULL CHECK (chunk_index >= 0),
            chunk_sha256 BLOB NOT NULL CHECK (length(chunk_sha256) = 32),
            size INTEGER NOT NULL CHECK (size > 0),
            received_at INTEGER NOT NULL,
            PRIMARY KEY (blob_id, chunk_index)
        ) STRICT;

        CREATE TABLE IF NOT EXISTS blob_grants (
            blob_id TEXT NOT NULL,
            syna_id TEXT NOT NULL,
            PRIMARY KEY (blob_id, syna_id)
        ) STRICT;

        -- Relay-visible group mirror. `state` is the exact signed
        -- `SignedGroupState` whose `GroupMembership` already carries `name` and
        -- the avatar reference; `name` and `avatar_id`/`avatar_hash` are a
        -- plaintext mirror of that wire object, not a second source of truth.
        -- MET-08 residual: v1 does not encrypt the signed group state, and
        -- `GET /v1/groups` plus invite redemption need the current name for
        -- wire-compatible clients, so the mirror cannot be removed without a
        -- protocol change. The name is never logged (verbose group logs use
        -- `log_id(group_id)` only), has no index, and is never exposed to a
        -- non-member. Removing the mirror is the tracked remaining MET-08 item.
        CREATE TABLE IF NOT EXISTS groups (
            group_id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            epoch INTEGER NOT NULL,
            revision INTEGER NOT NULL,
            membership_hash BLOB NOT NULL,
            state BLOB NOT NULL,
            updated_at INTEGER NOT NULL,
            avatar_id TEXT,
            avatar_hash BLOB,
            event BLOB,
            event_actor TEXT,
            next_group_seq INTEGER NOT NULL DEFAULT 1
        ) STRICT;

        -- Bounded history of the exact signed membership events that produced
        -- the current group state. The latest event also remains in `groups`
        -- for older clients; this table is the ordered sync log.
        CREATE TABLE IF NOT EXISTS group_event_log (
            group_id TEXT NOT NULL,
            event_seq INTEGER NOT NULL CHECK (event_seq > 0),
            event BLOB NOT NULL,
            event_actor TEXT NOT NULL,
            event_actor_public BLOB NOT NULL,
            created_at INTEGER NOT NULL,
            PRIMARY KEY (group_id, event_seq)
        ) STRICT;

        -- Opaque MLS ciphertext is ordered per group by a server-assigned
        -- sequence. Membership is authorized against group_members; the server
        -- never receives MLS secrets or per-member copies. Welcomes carry a
        -- recipient so they can be fetched before the membership mirror updates.
        CREATE TABLE IF NOT EXISTS group_messages (
            group_id TEXT NOT NULL,
            seq INTEGER NOT NULL,
            -- Per-relay keyed tag used for idempotency, quota, and indexes.
            sender_tag TEXT NOT NULL,
            -- Keyed, non-indexed copy of the sender because the wire response
            -- still returns `sender_id` to group members (MET-03 scope).
            sender_sealed BLOB NOT NULL,
            epoch INTEGER NOT NULL,
            ciphertext BLOB NOT NULL,
            created_at INTEGER NOT NULL,
            kind TEXT NOT NULL DEFAULT 'application'
                CHECK (kind IN ('application', 'commit', 'proposal', 'welcome')),
            recipient_id TEXT
                CHECK (recipient_id IS NULL OR (
                    length(recipient_id) = 32
                    AND recipient_id NOT GLOB '*[^0-9a-f]*'
                )),
            client_message_id TEXT
                CHECK (client_message_id IS NULL OR (
                    length(client_message_id) BETWEEN 1 AND 64
                    AND client_message_id NOT GLOB '*[^0-9a-f]*'
                )),
            PRIMARY KEY (group_id, seq)
        ) STRICT;

        -- Retention sweeps remove the oldest rows first without scanning every
        -- group on each bounded pass.
        CREATE INDEX IF NOT EXISTS group_messages_created_at
            ON group_messages (created_at);

        -- Maintained group-log accounting. Append, retention, and owner purge
        -- update these counters through the triggers below, so quota checks are
        -- O(1) instead of COUNT/SUM scans over every live message.
        CREATE TABLE IF NOT EXISTS group_log_usage (
            group_id TEXT PRIMARY KEY,
            rows INTEGER NOT NULL DEFAULT 0 CHECK (rows >= 0),
            bytes INTEGER NOT NULL DEFAULT 0 CHECK (bytes >= 0)
        ) STRICT;

        CREATE TABLE IF NOT EXISTS group_log_sender_usage (
            group_id TEXT NOT NULL,
            sender_tag TEXT NOT NULL,
            rows INTEGER NOT NULL DEFAULT 0 CHECK (rows >= 0),
            bytes INTEGER NOT NULL DEFAULT 0 CHECK (bytes >= 0),
            PRIMARY KEY (group_id, sender_tag)
        ) STRICT;

        -- One-time MLS KeyPackages. A fetch marks the row used so a package is
        -- handed out at most once; expired rows are swept in bounded batches.
        CREATE TABLE IF NOT EXISTS mls_key_packages (
            syna_id TEXT NOT NULL,
            package_id TEXT NOT NULL,
            package BLOB NOT NULL,
            created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            used_at INTEGER,
            PRIMARY KEY (syna_id, package_id)
        ) STRICT;

        CREATE INDEX IF NOT EXISTS mls_key_packages_expires
            ON mls_key_packages (expires_at);

        CREATE TABLE IF NOT EXISTS group_avatars (
            avatar_id TEXT PRIMARY KEY,
            group_id TEXT NOT NULL,
            uploader TEXT NOT NULL,
            hash BLOB NOT NULL,
            mime TEXT NOT NULL,
            size INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL,
            committed_at INTEGER
        ) STRICT;

        CREATE TABLE IF NOT EXISTS server_avatars (
            avatar_id TEXT PRIMARY KEY,
            uploader TEXT NOT NULL,
            hash BLOB NOT NULL,
            mime TEXT NOT NULL,
            size INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL,
            committed_at INTEGER
        ) STRICT;

        -- Aggregate durable-storage ledger. Rows are maintained by the
        -- triggers below; startup rebuilds the cache once after an upgrade.
        CREATE TABLE IF NOT EXISTS storage_ledger (
            syna_id TEXT PRIMARY KEY,
            used_bytes INTEGER NOT NULL DEFAULT 0 CHECK (used_bytes >= 0),
            updated_at INTEGER NOT NULL DEFAULT 0
        ) STRICT;

        -- Group message bytes are charged by sender tag, not Syna ID, so this
        -- ledger stays separate from `storage_ledger` and cannot map a group
        -- row to an identity without the relay key (MET-03).
        CREATE TABLE IF NOT EXISTS storage_sender_ledger (
            sender_tag TEXT PRIMARY KEY,
            used_bytes INTEGER NOT NULL DEFAULT 0 CHECK (used_bytes >= 0)
        ) STRICT;

        CREATE TABLE IF NOT EXISTS storage_config (
            key TEXT PRIMARY KEY,
            value INTEGER NOT NULL
        ) STRICT;

        -- Client-generated owner-transfer nonces are persisted so a restart
        -- cannot reopen a five-minute replay window.
        CREATE TABLE IF NOT EXISTS consumed_owner_transfer_nonces (
            nonce BLOB PRIMARY KEY CHECK (length(nonce) = 32),
            expires_at INTEGER NOT NULL
        ) STRICT;
        CREATE INDEX IF NOT EXISTS consumed_owner_transfer_nonces_expires
            ON consumed_owner_transfer_nonces (expires_at);

        INSERT OR IGNORE INTO storage_config (key, value)
        VALUES ('identity_storage_bytes', 4294967296);

        CREATE TRIGGER IF NOT EXISTS storage_envelopes_insert
        AFTER INSERT ON envelopes
        BEGIN
            INSERT INTO storage_ledger (syna_id, used_bytes)
            VALUES (NEW.mailbox_id, length(NEW.envelope) + length(NEW.envelope_id))
            ON CONFLICT(syna_id) DO UPDATE
                SET used_bytes = used_bytes + excluded.used_bytes;
            SELECT RAISE(ABORT, 'identity_storage_quota')
            WHERE (SELECT used_bytes FROM storage_ledger WHERE syna_id = NEW.mailbox_id)
                > (SELECT value FROM storage_config WHERE key = 'identity_storage_bytes');
        END;

        CREATE TRIGGER IF NOT EXISTS storage_envelopes_delete
        AFTER DELETE ON envelopes
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes - (length(OLD.envelope) + length(OLD.envelope_id)))
            WHERE syna_id = OLD.mailbox_id;
        END;

        CREATE TRIGGER IF NOT EXISTS storage_blobs_insert
        AFTER INSERT ON blobs
        BEGIN
            INSERT INTO storage_ledger (syna_id, used_bytes)
            VALUES (NEW.owner, max(NEW.ciphertext_size, 4096))
            ON CONFLICT(syna_id) DO UPDATE
                SET used_bytes = used_bytes + excluded.used_bytes;
            SELECT RAISE(ABORT, 'identity_storage_quota')
            WHERE (SELECT used_bytes FROM storage_ledger WHERE syna_id = NEW.owner)
                > (SELECT value FROM storage_config WHERE key = 'identity_storage_bytes');
        END;

        CREATE TRIGGER IF NOT EXISTS storage_blobs_delete
        AFTER DELETE ON blobs
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes - max(OLD.ciphertext_size, 4096))
            WHERE syna_id = OLD.owner;
        END;

        CREATE TRIGGER IF NOT EXISTS storage_key_packages_insert
        AFTER INSERT ON mls_key_packages
        BEGIN
            INSERT INTO storage_ledger (syna_id, used_bytes)
            VALUES (NEW.syna_id, length(NEW.package))
            ON CONFLICT(syna_id) DO UPDATE
                SET used_bytes = used_bytes + excluded.used_bytes;
            SELECT RAISE(ABORT, 'identity_storage_quota')
            WHERE (SELECT used_bytes FROM storage_ledger WHERE syna_id = NEW.syna_id)
                > (SELECT value FROM storage_config WHERE key = 'identity_storage_bytes');
        END;

        CREATE TRIGGER IF NOT EXISTS storage_key_packages_delete
        AFTER DELETE ON mls_key_packages
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes - length(OLD.package))
            WHERE syna_id = OLD.syna_id;
        END;


        CREATE INDEX IF NOT EXISTS group_avatars_group_id
            ON group_avatars (group_id);

        -- Time-based pruning of the signed-event sync log. The log also holds
        -- the historical rename/avatar events kept for MET-08.
        CREATE INDEX IF NOT EXISTS group_event_log_group_created
            ON group_event_log (group_id, created_at);

        CREATE TABLE IF NOT EXISTS group_members (
            group_id TEXT NOT NULL,
            syna_id TEXT NOT NULL,
            role INTEGER NOT NULL CHECK (role IN (1, 2, 3)),
            PRIMARY KEY (group_id, syna_id)
        ) STRICT;

        CREATE INDEX IF NOT EXISTS group_members_syna_id
            ON group_members (syna_id);

        CREATE INDEX IF NOT EXISTS blobs_owner_expires
            ON blobs (owner, expires_at);
        CREATE INDEX IF NOT EXISTS blobs_expires
            ON blobs (expires_at);
        CREATE INDEX IF NOT EXISTS blob_grants_syna_id
            ON blob_grants (syna_id);
        "#,
    )?;
    // MET-03: a database written by a newer binary is refused rather than
    // silently read with the wrong sender-linkage generation.
    check_sender_tag_schema(&connection)?;
    let sender_tag_key = load_or_create_sender_tag_key(path, &connection)?;
    migrate_avatars_to_pending_schema(&connection)?;
    connection.execute_batch(
        "CREATE INDEX IF NOT EXISTS avatars_owner ON avatars (owner);
         CREATE UNIQUE INDEX IF NOT EXISTS avatars_owner_committed
             ON avatars (owner) WHERE committed_at IS NOT NULL;",
    )?;
    // Group and server avatar rows predate pending-upload tracking. Mark the
    // rows referenced by an existing signed state/profile as committed; any
    // older leftovers remain pending and age out through the normal sweeper.
    let group_avatars_had_commit = has_column(&connection, "group_avatars", "committed_at")?;
    ensure_column(&connection, "group_avatars", "committed_at", "INTEGER")?;
    if !group_avatars_had_commit {
        connection.execute(
            "UPDATE group_avatars
             SET committed_at = (
                 SELECT g.updated_at FROM groups g
                 WHERE g.group_id = group_avatars.group_id
                   AND g.avatar_id = group_avatars.avatar_id
             )
             WHERE committed_at IS NULL",
            [],
        )?;
    }
    let server_avatars_had_commit = has_column(&connection, "server_avatars", "committed_at")?;
    ensure_column(&connection, "server_avatars", "committed_at", "INTEGER")?;
    if !server_avatars_had_commit {
        // Retain only the avatar referenced by the current signed server profile.
        // Legacy unreferenced uploads become pending and age out normally.
        let referenced = load_server_profile(&connection)?
            .and_then(|bytes| ServerProfile::from_bytes(&bytes).ok())
            .and_then(|profile| profile.avatar)
            .map(|avatar| hex(&avatar.id));
        if let Some(avatar_id) = referenced {
            connection.execute(
                "UPDATE server_avatars SET committed_at = created_at WHERE avatar_id = ?1",
                params![avatar_id],
            )?;
        }
    }
    ensure_column(&connection, "push_endpoints", "first_failure_at", "INTEGER")?;
    // One-time-prekey pool state gained a claim watermark. Existing rows keep
    // the default 0 and are treated as "nothing claimed yet".
    ensure_column(
        &connection,
        "opk_state",
        "max_claimed_id",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    // PQXDH one-time prekeys gained their own claim watermark in PQ-03.
    ensure_column(
        &connection,
        "opk_state",
        "pq_max_claimed_id",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    // PQ-04: pooled one-time prekeys and the PQSPK mirror carry their
    // ML-DSA-65 signature. Old rows stay NULL and remain v1-only, so serving a
    // v1 view never hands a client a key it cannot verify.
    ensure_column(&connection, "one_time_prekeys", "pq_signature", "BLOB")?;
    ensure_column(&connection, "pq_one_time_prekeys", "pq_signature", "BLOB")?;
    ensure_column(&connection, "pq_signed_prekeys", "pq_signature", "BLOB")?;
    ensure_column(&connection, "avatars", "size", "INTEGER NOT NULL DEFAULT 0")?;
    ensure_column(
        &connection,
        "group_avatars",
        "size",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(
        &connection,
        "server_avatars",
        "size",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    create_avatar_storage_triggers(&connection)?;
    ensure_column(&connection, "groups", "avatar_id", "TEXT")?;
    // Relay-owner recovery: archived groups are invisible to members and do
    // not keep a banned owner behind the group-owner ban shield.
    ensure_column(&connection, "groups", "archived_at", "INTEGER")?;
    ensure_column(&connection, "groups", "avatar_hash", "BLOB")?;
    // Existing group rows keep a NULL event and actor after the upgrade.
    ensure_column(&connection, "groups", "event", "BLOB")?;
    ensure_column(&connection, "groups", "event_actor", "TEXT")?;
    // Group logs allocate the next message sequence from this row.
    ensure_column(
        &connection,
        "groups",
        "next_group_seq",
        "INTEGER NOT NULL DEFAULT 1",
    )?;
    // Legacy rows keep a NULL actor public key; the client then falls back to
    // its local contact key for those events.
    ensure_column(&connection, "groups", "event_actor_public", "BLOB")?;
    // Seed the history for groups that predate this table. Only a complete
    // latest event (including actor metadata) is usable by clients, and the
    // NOT EXISTS guard keeps restart backfills from duplicating a live log.
    connection.execute(
        "INSERT OR IGNORE INTO group_event_log
            (group_id, event_seq, event, event_actor, event_actor_public, created_at)
         SELECT g.group_id, 1, g.event, g.event_actor, g.event_actor_public, g.updated_at
         FROM groups g
         WHERE g.event IS NOT NULL
           AND g.event_actor IS NOT NULL
           AND g.event_actor_public IS NOT NULL
           AND NOT EXISTS (
               SELECT 1 FROM group_event_log l WHERE l.group_id = g.group_id
           )",
        [],
    )?;
    // Existing group log rows become application messages with no routing
    // recipient or client retry ID.
    ensure_column(
        &connection,
        "group_messages",
        "kind",
        "TEXT NOT NULL DEFAULT 'application'
         CHECK (kind IN ('application', 'commit', 'proposal', 'welcome'))",
    )?;
    ensure_column(
        &connection,
        "group_messages",
        "recipient_id",
        "TEXT CHECK (recipient_id IS NULL OR (
            length(recipient_id) = 32
            AND recipient_id NOT GLOB '*[^0-9a-f]*'
         ))",
    )?;
    ensure_column(
        &connection,
        "group_messages",
        "client_message_id",
        "TEXT CHECK (client_message_id IS NULL OR (
            length(client_message_id) BETWEEN 1 AND 64
            AND client_message_id NOT GLOB '*[^0-9a-f]*'
         ))",
    )?;
    // One client message ID names at most one row per group. The partial index
    // leaves ordinary sends without a retry ID unconstrained.
    let sender_tag_key = SenderTagKey::from_bytes(&sender_tag_key)?;
    migrate_group_messages_to_sender_tags(&connection, &sender_tag_key)?;
    // Per-sender quota accounting without scanning every group row.
    connection.execute(
        "CREATE INDEX IF NOT EXISTS group_messages_group_sender
         ON group_messages (group_id, sender_tag)",
        [],
    )?;
    connection.execute(
        "CREATE UNIQUE INDEX IF NOT EXISTS group_messages_client_message_id
         ON group_messages (group_id, sender_tag, client_message_id)
         WHERE client_message_id IS NOT NULL",
        [],
    )?;
    create_group_message_triggers(&connection)?;
    migrate_group_message_idempotency(&connection)?;
    rebuild_group_log_counters_if_needed(&connection)?;
    ensure_column(
        &connection,
        "envelopes",
        "expires_at",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    // Blob chunk metadata is additive so databases created by the
    // single-PUT-only server keep working. Existing committed rows get the
    // completed flag below.
    ensure_column(&connection, "blobs", "chunk_size", "INTEGER")?;
    ensure_column(&connection, "blobs", "chunk_count", "INTEGER")?;
    ensure_column(&connection, "blobs", "ciphertext_sha256", "BLOB")?;
    ensure_column(
        &connection,
        "blobs",
        "completed",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(&connection, "blobs", "completed_at", "INTEGER")?;
    connection.execute(
        "UPDATE blobs
         SET completed = 1, completed_at = COALESCE(completed_at, created_at)
         WHERE state = 'committed' AND completed = 0",
        [],
    )?;
    // Pre-migration rows have no TTL; retain them for a full 30 days from
    // receipt instead of making existing queued ciphertext disappear.
    connection.execute(
        "UPDATE envelopes SET expires_at = received_at + ?1 WHERE expires_at <= 0",
        params![i64::try_from(ENVELOPE_TTL_MS).unwrap_or(i64::MAX)],
    )?;
    // Older builds deduplicated only by `(mailbox_id, envelope_id)`, which lets
    // one sender suppress another sender's message by reusing an id. Rebuild the
    // table so idempotency is scoped to the authenticated sender tag. Existing
    // rows are retained and their sender is recovered from the stored envelope
    // when possible, keeping in-flight retries idempotent across the upgrade.
    migrate_envelopes_to_sender_tags(&connection, &sender_tag_key)?;
    connection.execute(
        "CREATE INDEX IF NOT EXISTS envelopes_expires ON envelopes (expires_at)",
        [],
    )?;
    // Group message bytes moved from `storage_ledger` (sender Syna ID) to
    // `storage_sender_ledger` (sender tag), so the cache is rebuilt once after
    // both tag migrations. The version bump also rebuilds older ledgers.
    rebuild_storage_ledger_if_needed(&connection)?;
    write_server_meta(&connection, SENDER_TAG_SCHEMA_META, b"1")?;
    // Older builds stored raw bearer tokens in this column. Invalidate and
    // remove those rows on upgrade so only SHA-256 digests remain at rest.
    connection.execute(
        "DELETE FROM tokens WHERE length(token) != 64 OR token GLOB '*[^0-9a-f]*'",
        [],
    )?;
    for table in ["invites", "group_invites"] {
        ensure_column(
            &connection,
            table,
            "kdf_memory_kib",
            "INTEGER NOT NULL DEFAULT 65536",
        )?;
        ensure_column(
            &connection,
            table,
            "kdf_iterations",
            "INTEGER NOT NULL DEFAULT 3",
        )?;
        ensure_column(
            &connection,
            table,
            "kdf_parallelism",
            "INTEGER NOT NULL DEFAULT 1",
        )?;
    }
    ensure_column(&connection, "audit_log", "prev_hash", "BLOB")?;
    ensure_column(&connection, "audit_log", "entry_hash", "BLOB")?;
    ensure_audit_chain(&connection)?;
    restrict_sidecar_permissions(path);
    Ok(connection)
}

/// Creates the database file with owner-only permissions on Unix.
///
/// SQLite creates its own `-wal` and `-shm` sidecar files, so their permissions
/// are left to SQLite and are deliberately not changed here.
#[cfg(unix)]
fn restrict_database_permissions(path: &str) -> Result<(), StoreError> {
    use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};

    if path == ":memory:" {
        return Ok(());
    }
    let file = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .mode(0o600)
        .open(path)?;
    file.set_permissions(std::fs::Permissions::from_mode(0o600))?;
    Ok(())
}

/// Non-Unix platforms use their own default database file permissions.
#[cfg(not(unix))]
fn restrict_database_permissions(_path: &str) -> Result<(), StoreError> {
    Ok(())
}

/// Tightens SQLite WAL/SHM sidecars when they already exist.
///
/// SQLite creates these files itself and may recreate them later, so this is a
/// best-effort hardening step rather than a guarantee.
#[cfg(unix)]
fn restrict_sidecar_permissions(path: &str) {
    use std::os::unix::fs::PermissionsExt;

    if path == ":memory:" {
        return;
    }
    for suffix in ["-wal", "-shm"] {
        let sidecar = format!("{path}{suffix}");
        let _ = std::fs::set_permissions(sidecar, std::fs::Permissions::from_mode(0o600));
    }
}

/// Non-Unix platforms leave sidecar permissions to SQLite.
#[cfg(not(unix))]
fn restrict_sidecar_permissions(_path: &str) {}

/// Re-applies owner-only permissions to the database and its WAL/SHM/journal
/// sidecars. SQLite may recreate these files later, so maintenance rechecks.
pub(crate) fn harden_database_permissions(path: &std::path::Path) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600));
        for suffix in ["-wal", "-shm", "-journal"] {
            let sidecar = std::path::PathBuf::from(format!("{}{suffix}", path.display()));
            let _ = std::fs::set_permissions(sidecar, std::fs::Permissions::from_mode(0o600));
        }
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
}

/// Creates avatar ledger triggers after the legacy avatar table migration and
/// `size` column are in place. SQLite resolves `NEW.size` when the trigger is
/// created, so these must not run against a pre-migration table.
fn create_avatar_storage_triggers(connection: &Connection) -> Result<(), StoreError> {
    connection.execute_batch(
        r#"
        CREATE TRIGGER IF NOT EXISTS storage_avatars_insert
        AFTER INSERT ON avatars
        BEGIN
            INSERT INTO storage_ledger (syna_id, used_bytes)
            VALUES (NEW.owner, NEW.size)
            ON CONFLICT(syna_id) DO UPDATE
                SET used_bytes = used_bytes + excluded.used_bytes;
            SELECT RAISE(ABORT, 'identity_storage_quota')
            WHERE (SELECT used_bytes FROM storage_ledger WHERE syna_id = NEW.owner)
                > (SELECT value FROM storage_config WHERE key = 'identity_storage_bytes');
        END;

        CREATE TRIGGER IF NOT EXISTS storage_avatars_delete
        AFTER DELETE ON avatars
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes - OLD.size)
            WHERE syna_id = OLD.owner;
        END;

        CREATE TRIGGER IF NOT EXISTS storage_avatars_size
        AFTER UPDATE OF size ON avatars
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes + NEW.size - OLD.size)
            WHERE syna_id = NEW.owner;
        END;

        CREATE TRIGGER IF NOT EXISTS storage_group_avatars_insert
        AFTER INSERT ON group_avatars
        BEGIN
            INSERT INTO storage_ledger (syna_id, used_bytes)
            VALUES (NEW.uploader, NEW.size)
            ON CONFLICT(syna_id) DO UPDATE
                SET used_bytes = used_bytes + excluded.used_bytes;
            SELECT RAISE(ABORT, 'identity_storage_quota')
            WHERE (SELECT used_bytes FROM storage_ledger WHERE syna_id = NEW.uploader)
                > (SELECT value FROM storage_config WHERE key = 'identity_storage_bytes');
        END;

        CREATE TRIGGER IF NOT EXISTS storage_group_avatars_delete
        AFTER DELETE ON group_avatars
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes - OLD.size)
            WHERE syna_id = OLD.uploader;
        END;

        CREATE TRIGGER IF NOT EXISTS storage_group_avatars_size
        AFTER UPDATE OF size ON group_avatars
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes + NEW.size - OLD.size)
            WHERE syna_id = NEW.uploader;
        END;

        CREATE TRIGGER IF NOT EXISTS storage_server_avatars_insert
        AFTER INSERT ON server_avatars
        BEGIN
            INSERT INTO storage_ledger (syna_id, used_bytes)
            VALUES (NEW.uploader, NEW.size)
            ON CONFLICT(syna_id) DO UPDATE
                SET used_bytes = used_bytes + excluded.used_bytes;
            SELECT RAISE(ABORT, 'identity_storage_quota')
            WHERE (SELECT used_bytes FROM storage_ledger WHERE syna_id = NEW.uploader)
                > (SELECT value FROM storage_config WHERE key = 'identity_storage_bytes');
        END;

        CREATE TRIGGER IF NOT EXISTS storage_server_avatars_delete
        AFTER DELETE ON server_avatars
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes - OLD.size)
            WHERE syna_id = OLD.uploader;
        END;

        CREATE TRIGGER IF NOT EXISTS storage_server_avatars_size
        AFTER UPDATE OF size ON server_avatars
        BEGIN
            UPDATE storage_ledger
            SET used_bytes = max(0, used_bytes + NEW.size - OLD.size)
            WHERE syna_id = NEW.uploader;
        END;
        "#,
    )?;
    Ok(())
}

/// Rebuilds the aggregate storage ledgers once when the schema is upgraded.
///
/// Triggers keep both ledgers current after this point. Existing avatar rows may
/// have an unknown file size and are charged zero until re-uploaded; the ledger
/// is an accounting cap, not a byte-exact filesystem measurement. Group message
/// bytes are grouped by sender tag in the separate sender ledger (MET-03).
fn rebuild_storage_ledger_if_needed(connection: &Connection) -> Result<(), StoreError> {
    let version: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'storage_ledger_version'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    if version.as_deref() == Some(b"2") {
        return Ok(());
    }
    let transaction = connection.unchecked_transaction()?;
    transaction.execute("DELETE FROM storage_ledger", [])?;
    transaction.execute("DELETE FROM storage_sender_ledger", [])?;
    transaction.execute(
        "INSERT INTO storage_ledger (syna_id, used_bytes)
         SELECT syna_id, SUM(used_bytes) FROM (
             SELECT mailbox_id AS syna_id,
                    SUM(length(envelope) + length(envelope_id)) AS used_bytes
             FROM envelopes GROUP BY mailbox_id
             UNION ALL
             SELECT owner, SUM(max(ciphertext_size, 4096)) FROM blobs GROUP BY owner
             UNION ALL
             SELECT syna_id, SUM(length(package)) FROM mls_key_packages GROUP BY syna_id
             UNION ALL
             SELECT owner, SUM(size) FROM avatars GROUP BY owner
             UNION ALL
             SELECT uploader, SUM(size) FROM group_avatars GROUP BY uploader
             UNION ALL
             SELECT uploader, SUM(size) FROM server_avatars GROUP BY uploader
         )
         GROUP BY syna_id",
        [],
    )?;
    transaction.execute(
        "INSERT INTO storage_sender_ledger (sender_tag, used_bytes)
         SELECT sender_tag, SUM(length(ciphertext))
         FROM group_messages GROUP BY sender_tag",
        [],
    )?;
    write_server_meta(&transaction, "storage_ledger_version", b"2")?;
    transaction.commit()?;
    Ok(())
}

/// Rebuilds the maintained group-log counters once when the schema is upgraded.
///
/// Existing group messages are aggregated in one pass. From then on, the
/// insert/delete triggers keep both the per-group and per-sender counters
/// current, including retention sweeps and owner purges.
fn rebuild_group_log_counters_if_needed(connection: &Connection) -> Result<(), StoreError> {
    let version: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'group_log_counters_version'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    if version.as_deref() == Some(b"2") {
        return Ok(());
    }
    let transaction = connection.unchecked_transaction()?;
    transaction.execute("DELETE FROM group_log_usage", [])?;
    transaction.execute("DELETE FROM group_log_sender_usage", [])?;
    transaction.execute(
        "INSERT INTO group_log_usage (group_id, rows, bytes)
         SELECT group_id, COUNT(*), COALESCE(SUM(length(ciphertext)), 0)
         FROM group_messages GROUP BY group_id",
        [],
    )?;
    transaction.execute(
        "INSERT INTO group_log_sender_usage (group_id, sender_tag, rows, bytes)
         SELECT group_id, sender_tag, COUNT(*), COALESCE(SUM(length(ciphertext)), 0)
         FROM group_messages GROUP BY group_id, sender_tag",
        [],
    )?;
    write_server_meta(&transaction, "group_log_counters_version", b"2")?;
    transaction.commit()?;
    Ok(())
}

fn has_column(connection: &Connection, table: &str, column: &str) -> Result<bool, StoreError> {
    let mut statement = connection.prepare(&format!("PRAGMA table_info({table})"))?;
    let names: Vec<String> = statement
        .query_map([], |row| row.get::<_, String>(1))?
        .collect::<Result<_, _>>()?;
    Ok(names.iter().any(|name| name == column))
}

fn migrate_avatars_to_pending_schema(connection: &Connection) -> Result<(), StoreError> {
    let table_sql: Option<String> = connection
        .query_row(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'avatars'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let Some(table_sql) = table_sql else {
        return Ok(());
    };
    if table_sql.contains("avatar_id TEXT PRIMARY KEY") {
        return Ok(());
    }
    let transaction = connection.unchecked_transaction()?;
    transaction.execute_batch(
        r#"
        ALTER TABLE avatars RENAME TO avatars_legacy;
        CREATE TABLE avatars (
            avatar_id TEXT PRIMARY KEY,
            owner TEXT NOT NULL,
            hash BLOB NOT NULL,
            mime TEXT NOT NULL,
            size INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL,
            committed_at INTEGER
        ) STRICT;
        INSERT INTO avatars (avatar_id, owner, hash, mime, size, created_at, committed_at)
        SELECT avatar_id, owner, hash, mime, 0, created_at, created_at FROM avatars_legacy;
        DROP TABLE avatars_legacy;
        "#,
    )?;
    transaction.commit()?;
    Ok(())
}

/// Rebuilds `envelopes` so idempotency is scoped to the keyed sender tag.
///
/// Legacy rows carried either a raw `sender` column or only the envelope body.
/// The transaction streams rows, backfills the tag, verifies the row count and
/// rolls back on any error; the raw column never survives.
fn migrate_envelopes_to_sender_tags(
    connection: &Connection,
    key: &SenderTagKey,
) -> Result<(), StoreError> {
    if has_column(connection, "envelopes", "sender_tag")?
        && !has_column(connection, "envelopes", "sender")?
    {
        return Ok(());
    }
    let has_raw_sender = has_column(connection, "envelopes", "sender")?;
    let transaction = connection.unchecked_transaction()?;
    let before: i64 =
        transaction.query_row("SELECT COUNT(*) FROM envelopes", [], |row| row.get(0))?;
    transaction.execute("DROP INDEX IF EXISTS envelopes_expires", [])?;
    transaction.execute_batch(
        r#"
        ALTER TABLE envelopes RENAME TO envelopes_legacy;
        CREATE TABLE envelopes (
            mailbox_id TEXT NOT NULL,
            seq INTEGER NOT NULL,
            envelope_id TEXT NOT NULL,
            sender_tag TEXT NOT NULL DEFAULT '',
            envelope BLOB NOT NULL,
            received_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL,
            PRIMARY KEY (mailbox_id, seq),
            UNIQUE (mailbox_id, sender_tag, envelope_id)
        ) STRICT;
        "#,
    )?;
    {
        let raw = if has_raw_sender { "sender" } else { "''" };
        let sql = format!(
            "SELECT mailbox_id, seq, envelope_id, {raw}, envelope, received_at, expires_at
             FROM envelopes_legacy"
        );
        let mut statement = transaction.prepare(&sql)?;
        let rows = statement.query_map([], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, i64>(1)?,
                row.get::<_, String>(2)?,
                row.get::<_, String>(3)?,
                row.get::<_, Vec<u8>>(4)?,
                row.get::<_, i64>(5)?,
                row.get::<_, i64>(6)?,
            ))
        })?;
        for row in rows {
            let (mailbox_id, seq, envelope_id, sender_hint, envelope, received_at, expires_at) =
                row?;
            let sender_tag = sender_tag_for(key, &sender_hint, &envelope);
            transaction.execute(
                "INSERT INTO envelopes
                    (mailbox_id, seq, envelope_id, sender_tag, envelope, received_at, expires_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                params![
                    mailbox_id,
                    seq,
                    envelope_id,
                    sender_tag,
                    envelope,
                    received_at,
                    expires_at
                ],
            )?;
        }
    }
    let after: i64 =
        transaction.query_row("SELECT COUNT(*) FROM envelopes", [], |row| row.get(0))?;
    if before != after {
        return Err(StoreError::SenderTagMigrationMismatch);
    }
    transaction.execute_batch("DROP TABLE envelopes_legacy;")?;
    transaction.commit()?;
    Ok(())
}

/// Resolves a legacy sender hint (or the envelope body) to a keyed tag.
fn sender_tag_for(key: &SenderTagKey, hint: &str, envelope: &[u8]) -> String {
    hint.parse::<SynaId>()
        .ok()
        .or_else(|| {
            Envelope::from_bytes(envelope)
                .ok()
                .map(|parsed| parsed.header.sender)
        })
        .map(|sender| key.tag(sender))
        .unwrap_or_default()
}

/// Rebuilds `group_messages` with keyed sender tags and sealed sender values.
///
/// The row count is verified inside the transaction. Triggers are recreated by
/// the caller after this returns; dropping the legacy table drops the old ones.
fn migrate_group_messages_to_sender_tags(
    connection: &Connection,
    key: &SenderTagKey,
) -> Result<(), StoreError> {
    let has_tag = has_column(connection, "group_messages", "sender_tag")?;
    let has_sealed = has_column(connection, "group_messages", "sender_sealed")?;
    let has_raw = has_column(connection, "group_messages", "sender_id")?;
    if has_tag && has_sealed && !has_raw {
        return Ok(());
    }
    let transaction = connection.unchecked_transaction()?;
    let before: i64 =
        transaction.query_row("SELECT COUNT(*) FROM group_messages", [], |row| row.get(0))?;
    for index in [
        "group_messages_created_at",
        "group_messages_group_sender",
        "group_messages_client_message_id",
    ] {
        transaction.execute(&format!("DROP INDEX IF EXISTS {index}"), [])?;
    }
    transaction.execute_batch(
        r#"
        ALTER TABLE group_messages RENAME TO group_messages_legacy;
        CREATE TABLE group_messages (
            group_id TEXT NOT NULL,
            seq INTEGER NOT NULL,
            sender_tag TEXT NOT NULL,
            sender_sealed BLOB NOT NULL,
            epoch INTEGER NOT NULL,
            ciphertext BLOB NOT NULL,
            created_at INTEGER NOT NULL,
            kind TEXT NOT NULL DEFAULT 'application'
                CHECK (kind IN ('application', 'commit', 'proposal', 'welcome')),
            recipient_id TEXT
                CHECK (recipient_id IS NULL OR (
                    length(recipient_id) = 32
                    AND recipient_id NOT GLOB '*[^0-9a-f]*'
                )),
            client_message_id TEXT
                CHECK (client_message_id IS NULL OR (
                    length(client_message_id) BETWEEN 1 AND 64
                    AND client_message_id NOT GLOB '*[^0-9a-f]*'
                )),
            PRIMARY KEY (group_id, seq)
        ) STRICT;
        "#,
    )?;
    {
        let mut statement = transaction.prepare(
            "SELECT group_id, seq, sender_id, epoch, ciphertext, created_at, kind,
                    recipient_id, client_message_id
             FROM group_messages_legacy",
        )?;
        let rows = statement.query_map([], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, i64>(1)?,
                row.get::<_, String>(2)?,
                row.get::<_, i64>(3)?,
                row.get::<_, Vec<u8>>(4)?,
                row.get::<_, i64>(5)?,
                row.get::<_, String>(6)?,
                row.get::<_, Option<String>>(7)?,
                row.get::<_, Option<String>>(8)?,
            ))
        })?;
        for row in rows {
            let (
                group_id,
                seq,
                sender_id,
                epoch,
                ciphertext,
                created_at,
                kind,
                recipient_id,
                client_message_id,
            ) = row?;
            let sender = sender_id.parse::<SynaId>().ok();
            let sender_tag = sender.map_or_else(String::new, |id| key.tag(id));
            let sender_sealed = sender
                .map(|id| key.seal(id))
                .transpose()?
                .unwrap_or_default();
            transaction.execute(
                "INSERT INTO group_messages
                    (group_id, seq, sender_tag, sender_sealed, epoch, ciphertext,
                     created_at, kind, recipient_id, client_message_id)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
                params![
                    group_id,
                    seq,
                    sender_tag,
                    sender_sealed,
                    epoch,
                    ciphertext,
                    created_at,
                    kind,
                    recipient_id,
                    client_message_id
                ],
            )?;
        }
    }
    let after: i64 =
        transaction.query_row("SELECT COUNT(*) FROM group_messages", [], |row| row.get(0))?;
    if before != after {
        return Err(StoreError::SenderTagMigrationMismatch);
    }
    transaction.execute_batch("DROP TABLE group_messages_legacy;")?;
    // Rebuild the per-sender counter table under the tag column. The counters
    // are repopulated from the migrated rows by the forced rebuild.
    transaction.execute_batch(
        r#"
        DROP TABLE IF EXISTS group_log_sender_usage;
        CREATE TABLE group_log_sender_usage (
            group_id TEXT NOT NULL,
            sender_tag TEXT NOT NULL,
            rows INTEGER NOT NULL DEFAULT 0 CHECK (rows >= 0),
            bytes INTEGER NOT NULL DEFAULT 0 CHECK (bytes >= 0),
            PRIMARY KEY (group_id, sender_tag)
        ) STRICT;
        CREATE INDEX IF NOT EXISTS group_messages_created_at
            ON group_messages (created_at);
        CREATE INDEX IF NOT EXISTS group_messages_group_sender
            ON group_messages (group_id, sender_tag);
        "#,
    )?;
    transaction.commit()?;
    Ok(())
}

/// Rebuilds the group retry index so idempotency is scoped to the sender tag.
fn migrate_group_message_idempotency(connection: &Connection) -> Result<(), StoreError> {
    let version: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'group_idempotency_sender_scoped'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    if version.as_deref() == Some(b"1") {
        return Ok(());
    }
    let transaction = connection.unchecked_transaction()?;
    transaction.execute("DROP INDEX IF EXISTS group_messages_client_message_id", [])?;
    transaction.execute(
        "CREATE UNIQUE INDEX group_messages_client_message_id
         ON group_messages (group_id, sender_tag, client_message_id)
         WHERE client_message_id IS NOT NULL",
        [],
    )?;
    write_server_meta(&transaction, "group_idempotency_sender_scoped", b"1")?;
    transaction.commit()?;
    Ok(())
}

fn ensure_column(
    connection: &Connection,
    table: &str,
    column: &str,
    declaration: &str,
) -> Result<(), StoreError> {
    let mut statement = connection.prepare(&format!("PRAGMA table_info({table})"))?;
    let names: Vec<String> = statement
        .query_map([], |row| row.get::<_, String>(1))?
        .collect::<Result<_, _>>()?;
    if names.iter().any(|name| name == column) {
        return Ok(());
    }
    connection.execute(
        &format!("ALTER TABLE {table} ADD COLUMN {column} {declaration}"),
        [],
    )?;
    Ok(())
}

/// Registers an identity and creates its mailbox.
pub(crate) fn register(
    connection: &mut Connection,
    syna_id: SynaId,
    bundle: &[u8],
    role: &str,
    now_ms: u64,
) -> Result<(), StoreError> {
    let transaction = connection.transaction()?;
    insert_identity(&transaction, syna_id, bundle, role, now_ms)?;
    transaction.commit()?;
    Ok(())
}

fn insert_identity(
    transaction: &rusqlite::Transaction<'_>,
    syna_id: SynaId,
    bundle: &[u8],
    role: &str,
    now_ms: u64,
) -> Result<(), StoreError> {
    // Recheck the ban inside the registration transaction so a ban committed
    // while Argon2 was running cannot be bypassed by the admission handler's
    // earlier check.
    if is_banned(transaction, syna_id)? {
        return Err(StoreError::Banned);
    }
    // A tombstone outlives the deleted identity row. Refuse to resurrect the
    // same Syna ID even when the caller still holds the old signed bundle.
    if is_identity_deleted(transaction, syna_id)? {
        return Err(StoreError::IdentityDeleted);
    }
    let inserted = transaction.execute(
        "INSERT INTO identities (syna_id, bundle, role, created_at) VALUES (?1, ?2, ?3, ?4)",
        params![syna_id.to_hex(), bundle, role, now_ms as i64],
    );
    if let Err(rusqlite::Error::SqliteFailure(error, _)) = &inserted
        && role == "owner"
        && error.code == rusqlite::ErrorCode::ConstraintViolation
    {
        return Err(StoreError::OwnerExists);
    }
    inserted?;
    transaction.execute(
        "INSERT INTO mailboxes (syna_id, next_seq) VALUES (?1, 1)",
        params![syna_id.to_hex()],
    )?;
    Ok(())
}

/// Returns the stored prekey bundle.
pub(crate) fn bundle(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<Option<Vec<u8>>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT bundle FROM identities WHERE syna_id = ?1",
            params![syna_id.to_hex()],
            |row| row.get(0),
        )
        .optional()?)
}

/// Saves the last v1 bundle an identity published before upgrading to PQXDH.
///
/// The first call wins: later v2 updates must not overwrite the classical view
/// with newer material, because the whole point is to keep serving exactly what
/// a v1 client could verify before the upgrade. The view is the relay's
/// dual-document serving path for clients that did not negotiate
/// `pq-signatures`.
pub(crate) fn save_identity_v1_bundle(
    connection: &Connection,
    syna_id: SynaId,
    bundle: &[u8],
) -> Result<(), StoreError> {
    connection.execute(
        "INSERT OR IGNORE INTO identity_v1_bundles (syna_id, bundle) VALUES (?1, ?2)",
        params![syna_id.to_hex(), bundle],
    )?;
    Ok(())
}

/// Returns the retained v1 bundle view for an identity, if one exists.
pub(crate) fn identity_v1_bundle(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<Option<Vec<u8>>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT bundle FROM identity_v1_bundles WHERE syna_id = ?1",
            params![syna_id.to_hex()],
            |row| row.get(0),
        )
        .optional()?)
}

/// Returns the registered role for an identity, or `None` if it is unknown.
pub(crate) fn identity_role(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<Option<String>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT role FROM identities WHERE syna_id = ?1",
            params![syna_id.to_hex()],
            |row| row.get(0),
        )
        .optional()?)
}

/// Loads the persisted server signing seed, creating one on first start.
///
/// The server identity must survive restarts: clients pin the server ID and
/// reject a new identity without an explicit rotation proof.
pub(crate) fn load_or_create_server_seed(connection: &Connection) -> Result<[u8; 32], StoreError> {
    const SEED_LABEL: &[u8] = b"server-seed";
    let sealed: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'server_seed_sealed'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let raw: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'server_seed'",
            [],
            |row| row.get(0),
        )
        .optional()?;

    let Some(passphrase) = seed_passphrase()? else {
        // Without a passphrase a sealed seed must not be silently downgraded to
        // "generate a new identity": that would break every client pin.
        if sealed.is_some() {
            return Err(StoreError::SealedSecret);
        }
        if let Some(seed) = raw {
            return seed.try_into().map_err(|_| StoreError::Conflict);
        }
        let seed = random_bytes::<32>()?;
        connection.execute(
            "INSERT OR IGNORE INTO server_meta (key, value) VALUES ('server_seed', ?1)",
            params![seed.as_slice()],
        )?;
        return load_or_create_server_seed(connection);
    };

    if let Some(sealed) = sealed {
        let plaintext = crate::at_rest::open(&sealed, &passphrase, SEED_LABEL)
            .map_err(|_| StoreError::SealedSecret)?;
        return plaintext
            .as_slice()
            .try_into()
            .map_err(|_| StoreError::SealedSecret);
    }

    // First run with a passphrase: seal the existing seed, or create one.
    let seed: [u8; 32] = match raw {
        Some(seed) => seed.try_into().map_err(|_| StoreError::Conflict)?,
        None => random_bytes::<32>()?,
    };
    let sealed = crate::at_rest::seal(&seed, &passphrase, SEED_LABEL)
        .map_err(|_| StoreError::SealedSecret)?;
    connection.execute(
        "INSERT INTO server_meta (key, value) VALUES ('server_seed_sealed', ?1)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        params![sealed.as_slice()],
    )?;
    // Remove the plaintext copy only after the sealed value is durable.
    connection.execute("DELETE FROM server_meta WHERE key = 'server_seed'", [])?;
    Ok(seed)
}

/// Reads the optional seed passphrase file (SRV-09).
///
/// The file must be a regular file, mode 0600, owned by the relay user, with a
/// non-empty first line. A malformed file is an error, never a silent fallback
/// to plaintext.
fn seed_passphrase() -> Result<Option<zeroize::Zeroizing<Vec<u8>>>, StoreError> {
    crate::at_rest::operator_passphrase().map_err(|_| StoreError::SealedSecret)
}

/// Loads the persisted signed server profile bytes, if one has been created.
pub(crate) fn load_server_profile(connection: &Connection) -> Result<Option<Vec<u8>>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'server_profile'",
            [],
            |row| row.get(0),
        )
        .optional()?)
}

/// Persists the exact signed server profile bytes.
pub(crate) fn save_server_profile(
    connection: &Connection,
    profile: &[u8],
) -> Result<(), StoreError> {
    connection.execute(
        "INSERT INTO server_meta (key, value) VALUES ('server_profile', ?1)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        params![profile],
    )?;
    Ok(())
}

/// Builds a fresh setup-code verifier without persisting the raw code.
pub(crate) fn create_setup_code_hash(
    code: &str,
    created_at: u64,
) -> Result<StoredSetupCode, StoreError> {
    let salt = random_bytes::<CODE_SALT_BYTES>()?;
    let hash = code_hash(code, &salt)?;
    Ok(StoredSetupCode {
        salt,
        hash,
        created_at,
    })
}

/// Loads the persisted setup-code verifier, if the server has one.
///
/// The three `server_meta` rows are written together. A partial set is treated
/// as corrupt rather than silently weakening verification.
pub(crate) fn load_setup_code_hash(
    connection: &Connection,
) -> Result<Option<StoredSetupCode>, StoreError> {
    let salt: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'setup_code_salt'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let hash: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'setup_code_hash'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let created_at: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'setup_code_created_at'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    if salt.is_none() && hash.is_none() && created_at.is_none() {
        return Ok(None);
    }
    let (Some(salt), Some(hash), Some(created_at)) = (salt, hash, created_at) else {
        return Err(StoreError::Conflict);
    };
    let created_at = std::str::from_utf8(&created_at)
        .ok()
        .and_then(|value| value.parse::<u64>().ok())
        .ok_or(StoreError::Conflict)?;
    Ok(Some(StoredSetupCode {
        salt: salt.try_into().map_err(|_| StoreError::Conflict)?,
        hash: hash.try_into().map_err(|_| StoreError::Conflict)?,
        created_at,
    }))
}

/// Atomically replaces the persisted setup-code verifier.
///
/// `server_meta.value` is a STRICT BLOB column, so the creation timestamp is
/// stored as decimal ASCII bytes rather than an INTEGER value. Startup always
/// rotates the verifier, so a code printed by an earlier process can never be
/// replayed after a restart.
pub(crate) fn replace_setup_code_hash(
    connection: &mut Connection,
    setup: &StoredSetupCode,
) -> Result<(), StoreError> {
    let transaction = connection.transaction()?;
    let created_at = setup.created_at.to_string();
    write_server_meta(&transaction, "setup_code_salt", setup.salt.as_slice())?;
    write_server_meta(&transaction, "setup_code_hash", setup.hash.as_slice())?;
    write_server_meta(&transaction, "setup_code_created_at", created_at.as_bytes())?;
    transaction.commit()?;
    Ok(())
}

/// Removes any persisted setup-code verifier.
pub(crate) fn clear_setup_code_hash(connection: &mut Connection) -> Result<(), StoreError> {
    let transaction = connection.transaction()?;
    transaction.execute(
        "DELETE FROM server_meta
         WHERE key IN ('setup_code_salt', 'setup_code_hash', 'setup_code_created_at')",
        [],
    )?;
    transaction.commit()?;
    Ok(())
}

fn write_server_meta(connection: &Connection, key: &str, value: &[u8]) -> Result<(), StoreError> {
    connection.execute(
        "INSERT INTO server_meta (key, value) VALUES (?1, ?2)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        params![key, value],
    )?;
    Ok(())
}

/// Appends one bounded owner-audit row and prunes the oldest rows beyond
/// [`AUDIT_LOG_MAX_ENTRIES`].
///
/// Callers that already hold a transaction pass it instead of the connection so
/// the mutation and its audit row commit or roll back together. `metadata` is
/// an optional compact JSON document; it must stay within
/// [`AUDIT_METADATA_MAX_BYTES`] and must never contain message content,
/// ciphertext, prekeys, tokens, raw invite codes, or IP addresses.
pub(crate) fn insert_audit(
    connection: &Connection,
    actor: SynaId,
    action: &str,
    target: Option<&str>,
    metadata: Option<&str>,
    now_ms: u64,
) -> Result<(), StoreError> {
    if action.is_empty() || action.len() > 64 {
        return Err(StoreError::Conflict);
    }
    if metadata.is_some_and(|value| value.len() > AUDIT_METADATA_MAX_BYTES) {
        return Err(StoreError::Conflict);
    }
    let actor = actor.to_hex();
    let created_at = i64::try_from(now_ms).unwrap_or(i64::MAX);
    let previous = audit_previous_hash(connection)?;
    let entry_hash = audit_entry_hash(&previous, &actor, action, target, created_at, metadata);

    // A savepoint works whether or not the caller already holds a transaction,
    // so the row, the head hash, and the prune stay one atomic unit.
    connection.execute("SAVEPOINT audit_chain", [])?;
    let result = (|| -> Result<(), StoreError> {
        let id: i64 = connection.query_row(
            "INSERT INTO audit_log
                (actor, action, target, created_at, metadata, prev_hash, entry_hash)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             RETURNING id",
            params![
                actor,
                action,
                target,
                created_at,
                metadata,
                previous.as_slice(),
                entry_hash.as_slice()
            ],
            |row| row.get(0),
        )?;
        write_server_meta(connection, AUDIT_HEAD_KEY, &entry_hash)?;
        write_server_meta(connection, AUDIT_HEAD_ID_KEY, id.to_string().as_bytes())?;
        // AUTOINCREMENT guarantees strictly increasing IDs, so an inserted row at
        // or below the cap proves the table cannot be over the cap. Once it is
        // over, delete everything at or before the oldest retained row.
        if id > AUDIT_LOG_MAX_ENTRIES {
            connection.execute(
                "DELETE FROM audit_log
                 WHERE id <= (
                     SELECT id FROM audit_log ORDER BY id DESC LIMIT 1 OFFSET ?1
                 )",
                params![AUDIT_LOG_MAX_ENTRIES],
            )?;
            refresh_audit_anchor(connection)?;
        }
        Ok(())
    })();
    match result {
        Ok(()) => {
            connection.execute("RELEASE audit_chain", [])?;
            Ok(())
        }
        Err(error) => {
            let _ = connection.execute("ROLLBACK TO audit_chain", []);
            let _ = connection.execute("RELEASE audit_chain", []);
            Err(error)
        }
    }
}

/// Returns the hash the next audit entry must chain to.
fn audit_previous_hash(connection: &Connection) -> Result<[u8; 32], StoreError> {
    match read_meta_bytes(connection, AUDIT_HEAD_KEY)? {
        Some(bytes) => fixed_hash(&bytes).ok_or(StoreError::Conflict),
        None => Ok(audit_anchor(connection)?),
    }
}

/// Returns the hash of the newest pruned entry, or all-zero when the chain
/// still starts at the first retained row.
fn audit_anchor(connection: &Connection) -> Result<[u8; 32], StoreError> {
    match read_meta_bytes(connection, AUDIT_ANCHOR_KEY)? {
        Some(bytes) => Ok(fixed_hash(&bytes).unwrap_or([0_u8; 32])),
        None => Ok([0_u8; 32]),
    }
}

fn read_meta_bytes(connection: &Connection, key: &str) -> Result<Option<Vec<u8>>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = ?1",
            params![key],
            |row| row.get::<_, Vec<u8>>(0),
        )
        .optional()?)
}

fn fixed_hash(bytes: &[u8]) -> Option<[u8; 32]> {
    bytes.try_into().ok()
}

/// Domain-separated, length-prefixed hash of one audit entry.
///
/// Field boundaries are explicit so `("ab", "c")` and `("a", "bc")` cannot
/// collide, and optional fields carry a presence byte.
fn audit_entry_hash(
    previous: &[u8; 32],
    actor: &str,
    action: &str,
    target: Option<&str>,
    created_at: i64,
    metadata: Option<&str>,
) -> [u8; 32] {
    let mut buffer = Vec::with_capacity(160);
    buffer.extend_from_slice(AUDIT_CHAIN_LABEL);
    buffer.push(0);
    buffer.extend_from_slice(previous);
    for field in [Some(actor), Some(action), target, metadata] {
        match field {
            Some(text) => {
                buffer.push(1);
                buffer.extend_from_slice(&(text.len() as u32).to_be_bytes());
                buffer.extend_from_slice(text.as_bytes());
            }
            None => buffer.push(0),
        }
    }
    buffer.extend_from_slice(&created_at.to_be_bytes());
    sha256(&buffer)
}

/// Re-anchors the chain after the oldest audit rows were deleted.
///
/// The anchor is the `prev_hash` of the new oldest row, which is the hash of
/// the entry that was just pruned. Verification then starts from the anchor
/// instead of demanding an unbroken chain all the way to the first entry.
fn refresh_audit_anchor(connection: &Connection) -> Result<(), StoreError> {
    let oldest: Option<(i64, Option<Vec<u8>>)> = connection
        .query_row(
            "SELECT id, prev_hash FROM audit_log ORDER BY id ASC LIMIT 1",
            [],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    match oldest {
        Some((id, Some(previous))) => {
            let previous = fixed_hash(&previous).ok_or(StoreError::Conflict)?;
            write_server_meta(connection, AUDIT_ANCHOR_KEY, &previous)?;
            // The head row is retained, so the head metadata still points at it.
            let _ = id;
        }
        Some((_, None)) => return Err(StoreError::Conflict),
        None => {
            write_server_meta(connection, AUDIT_ANCHOR_KEY, &[0_u8; 32])?;
            write_server_meta(connection, AUDIT_HEAD_KEY, &[0_u8; 32])?;
            write_server_meta(connection, AUDIT_HEAD_ID_KEY, b"0")?;
        }
    }
    Ok(())
}

/// Backfills the hash chain for rows that predate it and repairs the head
/// metadata after an interrupted write.
fn ensure_audit_chain(connection: &Connection) -> Result<(), StoreError> {
    let unhashed: i64 = connection.query_row(
        "SELECT COUNT(*) FROM audit_log WHERE entry_hash IS NULL OR prev_hash IS NULL",
        [],
        |row| row.get(0),
    )?;
    if unhashed > 0 {
        let mut running = audit_anchor(connection)?;
        let mut rows = connection.prepare(
            "SELECT id, actor, action, target, created_at, metadata
             FROM audit_log ORDER BY id ASC",
        )?;
        let entries = rows
            .query_map([], |row| {
                Ok((
                    row.get::<_, i64>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                    row.get::<_, Option<String>>(3)?,
                    row.get::<_, i64>(4)?,
                    row.get::<_, Option<String>>(5)?,
                ))
            })?
            .collect::<Result<Vec<_>, _>>()?;
        for (id, actor, action, target, created_at, metadata) in entries {
            let hash = audit_entry_hash(
                &running,
                &actor,
                &action,
                target.as_deref(),
                created_at,
                metadata.as_deref(),
            );
            connection.execute(
                "UPDATE audit_log SET prev_hash = ?1, entry_hash = ?2 WHERE id = ?3",
                params![running.as_slice(), hash.as_slice(), id],
            )?;
            running = hash;
            write_server_meta(connection, AUDIT_HEAD_KEY, &running)?;
            write_server_meta(connection, AUDIT_HEAD_ID_KEY, id.to_string().as_bytes())?;
        }
        // Backfilled rows start at the first retained row, so the anchor is
        // whatever they originally chained to (all-zero for a fresh chain).
    } else if read_meta_bytes(connection, AUDIT_HEAD_KEY)?.is_none() {
        // Rows exist but the head metadata is missing (interrupted write).
        let last: Option<(i64, Option<Vec<u8>>)> = connection
            .query_row(
                "SELECT id, entry_hash FROM audit_log ORDER BY id DESC LIMIT 1",
                [],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .optional()?;
        if let Some((id, Some(hash))) = last {
            write_server_meta(connection, AUDIT_HEAD_KEY, &hash)?;
            write_server_meta(connection, AUDIT_HEAD_ID_KEY, id.to_string().as_bytes())?;
        }
    }
    Ok(())
}

/// Result of verifying the owner-audit hash chain.
#[derive(Debug)]
pub(crate) struct AuditChainReport {
    /// Number of entries in the retained chain.
    pub entries: usize,
    /// Hash of the newest entry.
    pub head: [u8; 32],
    /// Id of the newest entry, or 0 when the log is empty.
    pub head_id: i64,
}

/// Walks the audit chain and returns the head, or reports the first broken id.
///
/// This detects a row edit, an insertion, a deletion in the middle, or a
/// truncated tail relative to the stored head. It does **not** detect a
/// root-level attacker who rewrites every later row and the head metadata;
/// that is why the head hash must also be shipped to an external sink.
pub(crate) fn verify_audit_chain(connection: &Connection) -> Result<AuditChainReport, StoreError> {
    let mut running = audit_anchor(connection)?;
    let (head, head_id) = match read_meta_bytes(connection, AUDIT_HEAD_KEY)? {
        Some(bytes) => {
            let head = fixed_hash(&bytes).ok_or(StoreError::Conflict)?;
            let id = read_meta_bytes(connection, AUDIT_HEAD_ID_KEY)?
                .and_then(|value| String::from_utf8(value).ok())
                .and_then(|value| value.parse::<i64>().ok())
                .ok_or(StoreError::Conflict)?;
            (head, id)
        }
        None => ([0_u8; 32], 0),
    };

    let mut statement = connection.prepare(
        "SELECT id, actor, action, target, created_at, metadata, prev_hash, entry_hash
         FROM audit_log ORDER BY id ASC",
    )?;
    let rows = statement.query_map([], |row| {
        Ok((
            row.get::<_, i64>(0)?,
            row.get::<_, String>(1)?,
            row.get::<_, String>(2)?,
            row.get::<_, Option<String>>(3)?,
            row.get::<_, i64>(4)?,
            row.get::<_, Option<String>>(5)?,
            row.get::<_, Option<Vec<u8>>>(6)?,
            row.get::<_, Option<Vec<u8>>>(7)?,
        ))
    })?;

    let mut entries = 0_usize;
    let mut last_id = 0_i64;
    for row in rows {
        let (id, actor, action, target, created_at, metadata, prev, entry) = row?;
        let prev = prev
            .as_deref()
            .and_then(fixed_hash)
            .ok_or(StoreError::AuditChainBroken { id })?;
        if prev != running {
            return Err(StoreError::AuditChainBroken { id });
        }
        let computed = audit_entry_hash(
            &running,
            &actor,
            &action,
            target.as_deref(),
            created_at,
            metadata.as_deref(),
        );
        if entry.as_deref().and_then(fixed_hash) != Some(computed) {
            return Err(StoreError::AuditChainBroken { id });
        }
        running = computed;
        entries += 1;
        last_id = id;
    }
    if last_id != head_id || running != head {
        return Err(StoreError::AuditChainBroken { id: last_id });
    }
    Ok(AuditChainReport {
        entries,
        head,
        head_id,
    })
}

/// Returns the newest page of audit rows, newest first.
///
/// `limit` is clamped to `1..=AUDIT_MAX_PAGE`. Callers must authorize the
/// server owner before exposing the result.
pub(crate) fn list_audit(
    connection: &Connection,
    limit: u32,
) -> Result<Vec<StoredAuditEntry>, StoreError> {
    let limit = limit.clamp(1, AUDIT_MAX_PAGE);
    let mut statement = connection.prepare(
        "SELECT id, actor, action, target, created_at, metadata
         FROM audit_log
         ORDER BY id DESC
         LIMIT ?1",
    )?;
    let rows = statement.query_map(params![i64::from(limit)], |row| {
        Ok((
            row.get::<_, i64>(0)?,
            row.get::<_, String>(1)?,
            row.get::<_, String>(2)?,
            row.get::<_, Option<String>>(3)?,
            row.get::<_, i64>(4)?,
            row.get::<_, Option<String>>(5)?,
        ))
    })?;
    let mut entries = Vec::new();
    for row in rows {
        let (id, actor, action, target, created_at, metadata) = row?;
        entries.push(StoredAuditEntry {
            id,
            actor,
            action,
            target,
            created_at: u64::try_from(created_at).map_err(|_| StoreError::Conflict)?,
            metadata,
        });
    }
    Ok(entries)
}

/// Returns whether an identity is registered with the server owner role.
pub(crate) fn is_server_owner(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<bool, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1 AND role = 'owner'",
        params![syna_id.to_hex()],
        |row| row.get(0),
    )?;
    Ok(count > 0)
}

/// Existing call-site name retained for the avatar and profile modules.
pub(crate) fn identity_is_owner(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<bool, StoreError> {
    is_server_owner(connection, syna_id)
}

/// Transfers the relay owner role from `from` to the existing member `to`.
///
/// Both role changes happen in one transaction. The old owner is demoted first
/// so the partial unique owner index is never violated. The caller and target
/// roles, self-transfer, and bans are rechecked inside the transaction so a
/// concurrent transfer or ban cannot slip between the API checks and the
/// commit. Group membership and group roles are deliberately untouched.
pub(crate) fn transfer_server_ownership(
    connection: &mut Connection,
    from: SynaId,
    to: SynaId,
    now_ms: u64,
) -> Result<(), StoreError> {
    if from == to {
        return Err(StoreError::OwnerTransferInvalidTarget);
    }
    let transaction = connection.transaction()?;
    let from_id = from.to_hex();
    let to_id = to.to_hex();

    let from_role: Option<String> = transaction
        .query_row(
            "SELECT role FROM identities WHERE syna_id = ?1",
            params![from_id],
            |row| row.get(0),
        )
        .optional()?;
    if from_role.as_deref() != Some("owner") {
        return Err(StoreError::OwnerTransferForbidden);
    }

    let to_role: Option<String> = transaction
        .query_row(
            "SELECT role FROM identities WHERE syna_id = ?1",
            params![to_id],
            |row| row.get(0),
        )
        .optional()?;
    if to_role.as_deref() != Some("member") || is_banned(&transaction, to)? {
        return Err(StoreError::OwnerTransferInvalidTarget);
    }

    let demoted = transaction.execute(
        "UPDATE identities SET role = 'member' WHERE syna_id = ?1 AND role = 'owner'",
        params![from_id],
    )?;
    if demoted != 1 {
        return Err(StoreError::OwnerTransferForbidden);
    }
    let promoted = transaction.execute(
        "UPDATE identities SET role = 'owner' WHERE syna_id = ?1 AND role = 'member'",
        params![to_id],
    )?;
    if promoted != 1 {
        return Err(StoreError::OwnerTransferInvalidTarget);
    }
    insert_audit(
        &transaction,
        from,
        AUDIT_OWNER_TRANSFER,
        Some(&to_id),
        None,
        now_ms,
    )?;
    transaction.commit()?;
    Ok(())
}

/// Creates a persisted invite and returns its random identifier.
///
/// Only the Argon2id digest and per-invite salt are stored. The caller keeps
/// the raw code in memory just long enough to return it once.
pub(crate) fn create_invite(
    connection: &Connection,
    created_by: SynaId,
    code: &str,
    created_at: u64,
    expires_at: u64,
    max_uses: u32,
) -> Result<String, StoreError> {
    let invite_id = hex(&random_bytes::<16>()?);
    let salt = random_bytes::<CODE_SALT_BYTES>()?;
    let hash = invite_code_hash(code, &salt)?;
    let transaction = connection.unchecked_transaction()?;
    transaction.execute(
        "INSERT INTO invites
            (invite_id, code_salt, code_hash, created_by, created_at, expires_at,
             max_uses, uses, revoked_at, kdf_memory_kib, kdf_iterations, kdf_parallelism)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 0, NULL, ?8, ?9, ?10)",
        params![
            invite_id,
            salt.as_slice(),
            hash.as_slice(),
            created_by.to_hex(),
            i64::try_from(created_at).unwrap_or(i64::MAX),
            i64::try_from(expires_at).unwrap_or(i64::MAX),
            i64::from(max_uses),
            i64::from(KdfParams::CURRENT.memory_kib),
            i64::from(KdfParams::CURRENT.iterations),
            i64::from(KdfParams::CURRENT.parallelism)
        ],
    )?;
    insert_audit(
        &transaction,
        created_by,
        AUDIT_INVITE_CREATE,
        Some(&invite_id),
        None,
        created_at,
    )?;
    transaction.commit()?;
    Ok(invite_id)
}

/// Lists invite metadata without exposing salts, hashes, or codes.
pub(crate) fn list_invites(connection: &Connection) -> Result<Vec<StoredInvite>, StoreError> {
    let mut statement = connection.prepare(
        "SELECT invite_id, created_at, expires_at, max_uses, uses, revoked_at
         FROM invites
         ORDER BY created_at DESC, invite_id ASC
         LIMIT 1000",
    )?;
    let rows = statement.query_map([], |row| {
        Ok((
            row.get::<_, String>(0)?,
            row.get::<_, i64>(1)?,
            row.get::<_, i64>(2)?,
            row.get::<_, i64>(3)?,
            row.get::<_, i64>(4)?,
            row.get::<_, Option<i64>>(5)?,
        ))
    })?;
    let mut invites = Vec::new();
    for row in rows {
        let (invite_id, created_at, expires_at, max_uses, uses, revoked_at) = row?;
        invites.push(StoredInvite {
            invite_id,
            created_at: u64::try_from(created_at).map_err(|_| StoreError::Conflict)?,
            expires_at: u64::try_from(expires_at).map_err(|_| StoreError::Conflict)?,
            max_uses: u32::try_from(max_uses).map_err(|_| StoreError::Conflict)?,
            uses: u32::try_from(uses).map_err(|_| StoreError::Conflict)?,
            revoked_at: revoked_at
                .map(|value| u64::try_from(value).map_err(|_| StoreError::Conflict))
                .transpose()?,
        });
    }
    Ok(invites)
}

/// Requires the actor to be the server owner, inside the caller's transaction.
fn require_server_owner(connection: &Connection, actor: SynaId) -> Result<(), StoreError> {
    let role: Option<String> = connection
        .query_row(
            "SELECT role FROM identities WHERE syna_id = ?1",
            params![actor.to_hex()],
            |row| row.get(0),
        )
        .optional()?;
    if role.as_deref() != Some("owner") {
        return Err(StoreError::NotAuthorized);
    }
    Ok(())
}

/// Requires the actor to be a live group owner or admin, inside the caller's
/// transaction.
fn require_group_manager(
    connection: &Connection,
    group_id: &str,
    actor: SynaId,
) -> Result<(), StoreError> {
    let role: Option<i64> = connection
        .query_row(
            "SELECT m.role FROM group_members m
             JOIN groups g ON g.group_id = m.group_id
             WHERE m.group_id = ?1 AND m.syna_id = ?2 AND g.archived_at IS NULL",
            params![group_id, actor.to_hex()],
            |row| row.get(0),
        )
        .optional()?;
    let manager_min = i64::try_from(GroupRole::Owner.as_u64()).map_err(|_| StoreError::Conflict)?;
    let manager_max = i64::try_from(GroupRole::Admin.as_u64()).map_err(|_| StoreError::Conflict)?;
    if !role.is_some_and(|role| role >= manager_min && role <= manager_max) {
        return Err(StoreError::NotAuthorized);
    }
    Ok(())
}

/// Revokes an invite. Returns false when the identifier is unknown.
pub(crate) fn revoke_invite(
    connection: &mut Connection,
    actor: SynaId,
    invite_id: &str,
    now_ms: u64,
) -> Result<bool, StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    require_server_owner(&transaction, actor)?;
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM invites WHERE invite_id = ?1",
        params![invite_id],
        |row| row.get(0),
    )?;
    if exists == 0 {
        return Ok(false);
    }
    transaction.execute(
        "UPDATE invites SET revoked_at = COALESCE(revoked_at, ?2) WHERE invite_id = ?1",
        params![invite_id, now_ms as i64],
    )?;
    insert_audit(
        &transaction,
        actor,
        AUDIT_INVITE_REVOKE,
        Some(invite_id),
        None,
        now_ms,
    )?;
    transaction.commit()?;
    Ok(true)
}

/// Verifies a code against already-loaded invite candidates.
///
/// Callers must load candidates while holding the database lock and run this
/// function after releasing it because each candidate costs an Argon2id hash.
pub(crate) fn matching_invite(candidates: &[InviteCandidate], code: &str) -> Option<String> {
    candidates
        .iter()
        .find(|candidate| {
            invite_code_matches_with(
                code,
                &candidate.code_salt,
                &candidate.code_hash,
                KdfParams::from_stored(
                    candidate.kdf_memory_kib,
                    candidate.kdf_iterations,
                    candidate.kdf_parallelism,
                ),
            )
        })
        .map(|candidate| candidate.invite_id.clone())
}

/// Consumes a verified invite and registers a member in one transaction.
///
/// The `uses` increment is conditional, so a concurrent revocation, expiry, or
/// competing redemption can never exceed `max_uses`. Any registration error
/// rolls the increment back with the transaction.
pub(crate) fn redeem_invite(
    connection: &mut Connection,
    invite_id: &str,
    syna_id: SynaId,
    bundle: &[u8],
    now_ms: u64,
) -> Result<(), StoreError> {
    let transaction = connection.transaction()?;
    let updated = transaction.execute(
        "UPDATE invites SET uses = uses + 1
         WHERE invite_id = ?1 AND revoked_at IS NULL AND expires_at > ?2
           AND uses < max_uses",
        params![invite_id, now_ms as i64],
    )?;
    if updated != 1 {
        return Err(StoreError::InviteInvalid);
    }
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
        params![syna_id.to_hex()],
        |row| row.get(0),
    )?;
    if exists != 0 {
        return Err(StoreError::IdentityExists);
    }
    insert_identity(&transaction, syna_id, bundle, "member", now_ms)?;
    transaction.commit()?;
    Ok(())
}

/// Loads active invite rows for code verification.
///
/// A request naming an invite reads at most that row. A code-only request is
/// bounded to the most recent active invites so its Argon2 work is predictable.
pub(crate) fn invite_candidates(
    connection: &Connection,
    invite_id: Option<&str>,
    now_ms: u64,
) -> Result<Vec<InviteCandidate>, StoreError> {
    let mut statement;
    let rows = if let Some(invite_id) = invite_id {
        statement = connection.prepare(
            "SELECT invite_id, code_salt, code_hash, kdf_memory_kib, kdf_iterations,
                    kdf_parallelism FROM invites
             WHERE invite_id = ?1 AND revoked_at IS NULL AND expires_at > ?2
               AND uses < max_uses
             LIMIT 1",
        )?;
        statement.query_map(params![invite_id, now_ms as i64], invite_candidate_row)?
    } else {
        statement = connection.prepare(
            "SELECT invite_id, code_salt, code_hash, kdf_memory_kib, kdf_iterations,
                    kdf_parallelism FROM invites
             WHERE revoked_at IS NULL AND expires_at > ?1 AND uses < max_uses
             ORDER BY created_at DESC, invite_id ASC
             LIMIT ?2",
        )?;
        statement.query_map(
            params![now_ms as i64, INVITE_MAX_CANDIDATES as i64],
            invite_candidate_row,
        )?
    };
    rows.collect::<Result<Vec<_>, _>>()
        .map_err(StoreError::from)
}

fn invite_candidate_row(row: &rusqlite::Row<'_>) -> rusqlite::Result<InviteCandidate> {
    Ok(InviteCandidate {
        invite_id: row.get(0)?,
        code_salt: row.get(1)?,
        code_hash: row.get(2)?,
        kdf_memory_kib: row.get(3)?,
        kdf_iterations: row.get(4)?,
        kdf_parallelism: row.get(5)?,
    })
}

/// The Argon2id cost a verifier was created with.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct KdfParams {
    memory_kib: u32,
    iterations: u32,
    parallelism: u32,
}

impl KdfParams {
    /// The cost new verifiers are created with.
    const CURRENT: Self = Self {
        memory_kib: CODE_ARGON2_MEMORY_KIB,
        iterations: CODE_ARGON2_ITERATIONS,
        parallelism: CODE_ARGON2_PARALLELISM,
    };

    /// Reads stored parameters, falling back to the current cost when a row
    /// predates parameter storage.
    fn from_stored(
        memory_kib: Option<i64>,
        iterations: Option<i64>,
        parallelism: Option<i64>,
    ) -> Self {
        let clamp = |value: Option<i64>, fallback: u32, min: u32, max: u32| {
            value
                .and_then(|value| u32::try_from(value).ok())
                .map(|value| value.clamp(min, max))
                .unwrap_or(fallback)
        };
        Self {
            // 8 MiB..=1 GiB, t=1..=10, p=1..=16: a stored value outside this
            // range is treated as corruption, not as a cheap-verifier request.
            memory_kib: clamp(memory_kib, CODE_ARGON2_MEMORY_KIB, 8 * 1024, 1024 * 1024),
            iterations: clamp(iterations, CODE_ARGON2_ITERATIONS, 1, 10),
            parallelism: clamp(parallelism, CODE_ARGON2_PARALLELISM, 1, 16),
        }
    }
}

fn code_hash_with(
    code: &str,
    salt: &[u8; CODE_SALT_BYTES],
    params: KdfParams,
) -> Result<[u8; CODE_HASH_BYTES], StoreError> {
    let argon2 = Params::new(
        params.memory_kib,
        params.iterations,
        params.parallelism,
        Some(CODE_HASH_BYTES),
    )
    .map_err(|_| StoreError::CodeHash)?;
    let argon2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, argon2);
    let mut hash = [0_u8; CODE_HASH_BYTES];
    argon2
        .hash_password_into(code.as_bytes(), salt, &mut hash)
        .map_err(|_| StoreError::CodeHash)?;
    Ok(hash)
}

fn code_hash(
    code: &str,
    salt: &[u8; CODE_SALT_BYTES],
) -> Result<[u8; CODE_HASH_BYTES], StoreError> {
    code_hash_with(code, salt, KdfParams::CURRENT)
}

fn invite_code_hash(
    code: &str,
    salt: &[u8; CODE_SALT_BYTES],
) -> Result<[u8; CODE_HASH_BYTES], StoreError> {
    let normalized = normalize_invite_code(code);
    code_hash(&normalized, salt)
}

/// Accepts the documented display form (`XXXXX-XXXXX`, any case).
fn normalize_invite_code(code: &str) -> String {
    code.trim()
        .chars()
        .filter(|character| *character != '-')
        .flat_map(char::to_lowercase)
        .collect()
}

fn invite_code_matches_with(code: &str, salt: &[u8], hash: &[u8], params: KdfParams) -> bool {
    let Ok(salt) = <[u8; CODE_SALT_BYTES]>::try_from(salt) else {
        return false;
    };
    let Ok(expected) = <[u8; CODE_HASH_BYTES]>::try_from(hash) else {
        return false;
    };
    let normalized = normalize_invite_code(code);
    let Ok(actual) = code_hash_with(&normalized, &salt, params) else {
        return false;
    };
    constant_time_eq(&actual, &expected)
}

/// Creates a persisted group invite link and returns its random identifier.
///
/// Only the Argon2id digest and per-invite salt are stored. The caller keeps
/// the raw code in memory just long enough to return it once.
pub(crate) fn create_group_invite(
    connection: &mut Connection,
    group_id: GroupId,
    created_by: SynaId,
    code: &str,
    created_at: u64,
    expires_at: u64,
    max_uses: u32,
) -> Result<String, StoreError> {
    let invite_id = hex(&random_bytes::<16>()?);
    let salt = random_bytes::<CODE_SALT_BYTES>()?;
    let hash = invite_code_hash(code, &salt)?;
    let group_id_hex = group_id.to_hex();
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM groups WHERE group_id = ?1",
        params![group_id_hex],
        |row| row.get(0),
    )?;
    if exists == 0 {
        return Err(StoreError::GroupNotFound);
    }
    require_group_manager(&transaction, &group_id_hex, created_by)?;
    transaction.execute(
        "INSERT INTO group_invites
            (invite_id, group_id, code_salt, code_hash, created_by, created_at,
             expires_at, max_uses, uses, revoked_at, kdf_memory_kib, kdf_iterations,
             kdf_parallelism)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, 0, NULL, ?9, ?10, ?11)",
        params![
            invite_id,
            group_id_hex,
            salt.as_slice(),
            hash.as_slice(),
            created_by.to_hex(),
            i64::try_from(created_at).unwrap_or(i64::MAX),
            i64::try_from(expires_at).unwrap_or(i64::MAX),
            i64::from(max_uses),
            i64::from(KdfParams::CURRENT.memory_kib),
            i64::from(KdfParams::CURRENT.iterations),
            i64::from(KdfParams::CURRENT.parallelism)
        ],
    )?;
    let metadata = format!("{{\"group_id\":\"{group_id_hex}\"}}");
    insert_audit(
        &transaction,
        created_by,
        AUDIT_GROUP_INVITE_CREATE,
        Some(&invite_id),
        Some(&metadata),
        created_at,
    )?;
    transaction.commit()?;
    Ok(invite_id)
}

/// Lists group invite metadata without exposing salts, hashes, or codes.
pub(crate) fn list_group_invites(
    connection: &Connection,
    group_id: GroupId,
) -> Result<Vec<StoredGroupInvite>, StoreError> {
    let mut statement = connection.prepare(
        "SELECT invite_id, created_at, expires_at, max_uses, uses, revoked_at
         FROM group_invites
         WHERE group_id = ?1
         ORDER BY created_at DESC, invite_id ASC
         LIMIT 1000",
    )?;
    let rows = statement.query_map(params![group_id.to_hex()], |row| {
        Ok((
            row.get::<_, String>(0)?,
            row.get::<_, i64>(1)?,
            row.get::<_, i64>(2)?,
            row.get::<_, i64>(3)?,
            row.get::<_, i64>(4)?,
            row.get::<_, Option<i64>>(5)?,
        ))
    })?;
    let mut invites = Vec::new();
    for row in rows {
        let (invite_id, created_at, expires_at, max_uses, uses, revoked_at) = row?;
        invites.push(StoredGroupInvite {
            invite_id,
            created_at: u64::try_from(created_at).map_err(|_| StoreError::Conflict)?,
            expires_at: u64::try_from(expires_at).map_err(|_| StoreError::Conflict)?,
            max_uses: u32::try_from(max_uses).map_err(|_| StoreError::Conflict)?,
            uses: u32::try_from(uses).map_err(|_| StoreError::Conflict)?,
            revoked_at: revoked_at
                .map(|value| u64::try_from(value).map_err(|_| StoreError::Conflict))
                .transpose()?,
        });
    }
    Ok(invites)
}

/// Revokes one group invite and expires its undecided join requests.
///
/// Returns false when the identifier is unknown for this group.
pub(crate) fn revoke_group_invite(
    connection: &mut Connection,
    group_id: GroupId,
    actor: SynaId,
    invite_id: &str,
    now_ms: u64,
) -> Result<bool, StoreError> {
    let group_id_hex = group_id.to_hex();
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    require_group_manager(&transaction, &group_id_hex, actor)?;
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM group_invites WHERE group_id = ?1 AND invite_id = ?2",
        params![group_id_hex, invite_id],
        |row| row.get(0),
    )?;
    if exists == 0 {
        return Ok(false);
    }
    transaction.execute(
        "UPDATE group_invites SET revoked_at = COALESCE(revoked_at, ?3)
         WHERE group_id = ?1 AND invite_id = ?2",
        params![group_id_hex, invite_id, now_ms as i64],
    )?;
    transaction.execute(
        "UPDATE group_join_requests
         SET status = 'expired', decided_at = ?3
         WHERE group_id = ?1 AND invite_id = ?2 AND status = 'pending'",
        params![group_id_hex, invite_id, now_ms as i64],
    )?;
    let metadata = format!("{{\"group_id\":\"{group_id_hex}\"}}");
    insert_audit(
        &transaction,
        actor,
        AUDIT_GROUP_INVITE_REVOKE,
        Some(invite_id),
        Some(&metadata),
        now_ms,
    )?;
    transaction.commit()?;
    Ok(true)
}

/// Loads active group invite rows for code verification.
pub(crate) fn group_invite_candidates(
    connection: &Connection,
    group_id: GroupId,
    now_ms: u64,
) -> Result<Vec<GroupInviteCandidate>, StoreError> {
    let mut statement = connection.prepare(
        "SELECT invite_id, code_salt, code_hash, kdf_memory_kib, kdf_iterations,
                kdf_parallelism FROM group_invites
         WHERE group_id = ?1 AND revoked_at IS NULL AND expires_at > ?2
           AND uses < max_uses
         ORDER BY created_at DESC, invite_id ASC
         LIMIT ?3",
    )?;
    let rows = statement.query_map(
        params![
            group_id.to_hex(),
            now_ms as i64,
            GROUP_INVITE_MAX_CANDIDATES as i64
        ],
        |row| {
            Ok(GroupInviteCandidate {
                invite_id: row.get(0)?,
                code_salt: row.get(1)?,
                code_hash: row.get(2)?,
                kdf_memory_kib: row.get(3)?,
                kdf_iterations: row.get(4)?,
                kdf_parallelism: row.get(5)?,
            })
        },
    )?;
    rows.collect::<Result<Vec<_>, _>>()
        .map_err(StoreError::from)
}

/// Verifies a code against already-loaded group invite candidates.
///
/// Callers must load candidates while holding the database lock and run this
/// function after releasing it because each candidate costs an Argon2id hash.
pub(crate) fn matching_group_invite(
    candidates: &[GroupInviteCandidate],
    code: &str,
) -> Option<String> {
    candidates
        .iter()
        .find(|candidate| {
            invite_code_matches_with(
                code,
                &candidate.code_salt,
                &candidate.code_hash,
                KdfParams::from_stored(
                    candidate.kdf_memory_kib,
                    candidate.kdf_iterations,
                    candidate.kdf_parallelism,
                ),
            )
        })
        .map(|candidate| candidate.invite_id.clone())
}

/// Creates a pending join request for a verified group invite.
///
/// The transaction rechecks that the caller is a live relay member, is not
/// already in the group, and that the invite is active. A repeated redemption
/// by the same still-pending identity returns its existing request without
/// spending another use. The `uses` increment is conditional, so concurrent
/// redemptions can never exceed `max_uses`.
pub(crate) fn redeem_group_invite(
    connection: &mut Connection,
    group_id: GroupId,
    invite_id: &str,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<GroupJoinRedemption, StoreError> {
    let group_id_hex = group_id.to_hex();
    let syna_id_hex = syna_id.to_hex();
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let group_exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM groups WHERE group_id = ?1",
        params![group_id_hex],
        |row| row.get(0),
    )?;
    if group_exists == 0 {
        return Err(StoreError::GroupNotFound);
    }
    let relay_member: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
        params![syna_id_hex],
        |row| row.get(0),
    )?;
    if relay_member == 0 {
        return Err(StoreError::NotFound);
    }
    let group_member: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM group_members WHERE group_id = ?1 AND syna_id = ?2",
        params![group_id_hex, syna_id_hex],
        |row| row.get(0),
    )?;
    if group_member != 0 {
        return Err(StoreError::AlreadyGroupMember);
    }
    let pending: Option<String> = transaction
        .query_row(
            "SELECT request_id FROM group_join_requests
             WHERE group_id = ?1 AND syna_id = ?2 AND status = 'pending'",
            params![group_id_hex, syna_id_hex],
            |row| row.get(0),
        )
        .optional()?;
    if let Some(request_id) = pending {
        return Ok(GroupJoinRedemption {
            request_id,
            existing: true,
        });
    }
    let updated = transaction.execute(
        "UPDATE group_invites SET uses = uses + 1
         WHERE invite_id = ?1 AND group_id = ?2 AND revoked_at IS NULL
           AND expires_at > ?3 AND uses < max_uses",
        params![invite_id, group_id_hex, now_ms as i64],
    )?;
    if updated != 1 {
        return Err(StoreError::GroupInviteInvalid);
    }
    let request_id = hex(&random_bytes::<16>()?);
    transaction.execute(
        "INSERT INTO group_join_requests
            (request_id, group_id, syna_id, invite_id, created_at, status,
             decided_by, decided_at)
         VALUES (?1, ?2, ?3, ?4, ?5, 'pending', NULL, NULL)",
        params![
            request_id,
            group_id_hex,
            syna_id_hex,
            invite_id,
            now_ms as i64
        ],
    )?;
    transaction.commit()?;
    Ok(GroupJoinRedemption {
        request_id,
        existing: false,
    })
}

/// Returns the caller's still-pending join request for a group, if any.
///
/// Pending requests whose invite has expired or was revoked are marked expired
/// first, so a stale request is not reported as pending.
pub(crate) fn pending_group_join_request(
    connection: &Connection,
    group_id: GroupId,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<Option<String>, StoreError> {
    let group_id_hex = group_id.to_hex();
    expire_stale_group_join_requests(connection, &group_id_hex, now_ms)?;
    Ok(connection
        .query_row(
            "SELECT request_id FROM group_join_requests
             WHERE group_id = ?1 AND syna_id = ?2 AND status = 'pending'",
            params![group_id_hex, syna_id.to_hex()],
            |row| row.get(0),
        )
        .optional()?)
}

/// Returns the display name and current owner of a group mirror.
pub(crate) fn group_name_and_owner(
    connection: &Connection,
    group_id: GroupId,
) -> Result<Option<(String, String)>, StoreError> {
    let group_id_hex = group_id.to_hex();
    let name: Option<String> = connection
        .query_row(
            "SELECT name FROM groups WHERE group_id = ?1 AND archived_at IS NULL",
            params![group_id_hex],
            |row| row.get(0),
        )
        .optional()?;
    let Some(name) = name else {
        return Ok(None);
    };
    let owner: Option<String> = connection
        .query_row(
            "SELECT syna_id FROM group_members
             WHERE group_id = ?1 AND role = 1 LIMIT 1",
            params![group_id_hex],
            |row| row.get(0),
        )
        .optional()?;
    let Some(owner) = owner else {
        return Ok(None);
    };
    Ok(Some((name, owner)))
}

/// Expires pending requests whose source invite is gone, revoked, or expired.
///
/// Approval and manager listing call this first so a stale request can never
/// be approved after its link stopped admitting new members.
fn expire_stale_group_join_requests(
    connection: &Connection,
    group_id: &str,
    now_ms: u64,
) -> Result<usize, StoreError> {
    Ok(connection.execute(
        "UPDATE group_join_requests
         SET status = 'expired', decided_at = ?2
         WHERE group_id = ?1 AND status = 'pending'
           AND invite_id IN (
               SELECT invite_id FROM group_invites
               WHERE group_id = ?1 AND (revoked_at IS NOT NULL OR expires_at <= ?2)
           )",
        params![group_id, now_ms as i64],
    )?)
}

/// Lists pending (default) or all join requests for a group.
pub(crate) fn list_group_join_requests(
    connection: &Connection,
    group_id: GroupId,
    include_decided: bool,
    limit: u32,
    now_ms: u64,
) -> Result<Vec<StoredGroupJoinRequest>, StoreError> {
    let group_id_hex = group_id.to_hex();
    expire_stale_group_join_requests(connection, &group_id_hex, now_ms)?;
    let limit = limit.clamp(1, GROUP_JOIN_MAX_PAGE);
    let mut statement = if include_decided {
        connection.prepare(
            "SELECT request_id, group_id, syna_id, invite_id, created_at, status,
                    decided_by, decided_at
             FROM group_join_requests
             WHERE group_id = ?1
             ORDER BY CASE status WHEN 'pending' THEN 0 ELSE 1 END,
                      created_at DESC, request_id ASC
             LIMIT ?2",
        )?
    } else {
        connection.prepare(
            "SELECT request_id, group_id, syna_id, invite_id, created_at, status,
                    decided_by, decided_at
             FROM group_join_requests
             WHERE group_id = ?1 AND status = 'pending'
             ORDER BY created_at ASC, request_id ASC
             LIMIT ?2",
        )?
    };
    let rows = statement.query_map(params![group_id_hex, i64::from(limit)], |row| {
        Ok((
            row.get::<_, String>(0)?,
            row.get::<_, String>(1)?,
            row.get::<_, String>(2)?,
            row.get::<_, String>(3)?,
            row.get::<_, i64>(4)?,
            row.get::<_, String>(5)?,
            row.get::<_, Option<String>>(6)?,
            row.get::<_, Option<i64>>(7)?,
        ))
    })?;
    let mut requests = Vec::new();
    for row in rows {
        let (request_id, group_id, syna_id, invite_id, created_at, status, decided_by, decided_at) =
            row?;
        requests.push(StoredGroupJoinRequest {
            request_id,
            group_id,
            syna_id,
            invite_id,
            created_at: u64::try_from(created_at).map_err(|_| StoreError::Conflict)?,
            status,
            decided_by,
            decided_at: decided_at
                .map(|value| u64::try_from(value).map_err(|_| StoreError::Conflict))
                .transpose()?,
        });
    }
    Ok(requests)
}

/// Records an owner or admin approval or rejection for one pending join request.
///
/// Repeating the same decision is idempotent. A request that expired, or that
/// was already decided the other way, returns [`StoreError::JoinRequestDecided`]
/// so a concurrent manager action cannot silently overwrite the first decision.
pub(crate) fn decide_group_join_request(
    connection: &mut Connection,
    group_id: GroupId,
    request_id: &str,
    actor: SynaId,
    approve: bool,
    now_ms: u64,
) -> Result<GroupJoinDecision, StoreError> {
    let group_id_hex = group_id.to_hex();
    let desired = if approve { "approved" } else { "rejected" };
    let action = if approve {
        AUDIT_GROUP_JOIN_APPROVE
    } else {
        AUDIT_GROUP_JOIN_REJECT
    };
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    require_group_manager(&transaction, &group_id_hex, actor)?;
    expire_stale_group_join_requests(&transaction, &group_id_hex, now_ms)?;
    let row: Option<(String, String, String)> = transaction
        .query_row(
            "SELECT syna_id, invite_id, status FROM group_join_requests
             WHERE group_id = ?1 AND request_id = ?2",
            params![group_id_hex, request_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()?;
    let Some((syna_id, invite_id, status)) = row else {
        return Err(StoreError::JoinRequestNotFound);
    };
    if status == desired {
        transaction.commit()?;
        return Ok(GroupJoinDecision {
            request_id: request_id.to_owned(),
            syna_id,
            status,
        });
    }
    if status != "pending" {
        return Err(StoreError::JoinRequestDecided);
    }
    let updated = transaction.execute(
        "UPDATE group_join_requests
         SET status = ?3, decided_by = ?4, decided_at = ?5
         WHERE group_id = ?1 AND request_id = ?2 AND status = 'pending'",
        params![
            group_id_hex,
            request_id,
            desired,
            actor.to_hex(),
            now_ms as i64
        ],
    )?;
    if updated != 1 {
        return Err(StoreError::JoinRequestDecided);
    }
    let metadata = format!(
        "{{\"group_id\":\"{group_id_hex}\",\"invite_id\":\"{invite_id}\",\"syna_id\":\"{syna_id}\"}}"
    );
    insert_audit(
        &transaction,
        actor,
        action,
        Some(request_id),
        Some(&metadata),
        now_ms,
    )?;
    transaction.commit()?;
    Ok(GroupJoinDecision {
        request_id: request_id.to_owned(),
        syna_id,
        status: desired.to_owned(),
    })
}

/// Compares a setup code with a persisted Argon2id verifier in constant time.
pub(crate) fn setup_code_matches(
    code: &str,
    salt: &[u8; CODE_SALT_BYTES],
    expected: &[u8; CODE_HASH_BYTES],
) -> Result<bool, StoreError> {
    let actual = code_hash(code, salt)?;
    Ok(constant_time_eq(&actual, expected))
}

/// A servable bundle plus the pool state the caller needs to signal the client.
pub(crate) struct ServableBundle {
    /// Canonical bundle bytes with at most one one-time prekey of each kind.
    pub bundle: Vec<u8>,
    /// Unused, unexpired classical one-time prekeys remaining after this response.
    pub remaining_opks: u64,
    /// Unused, unexpired PQ one-time prekeys remaining after this response.
    ///
    /// Always zero for a v1 bundle. A v2 client replenishes its PQ pool from
    /// this count exactly like a v1 client uses `remaining_opks`.
    pub remaining_pq_opks: u64,
    /// Signed prekey expiry, or zero when the bundle could not be parsed.
    pub spk_expires_at: u64,
    /// Signed prekey creation time, or zero when it could not be parsed.
    pub spk_created_at: u64,
}

impl ServableBundle {
    /// Returns the claimed classical one-time-prekey id, if this response had one.
    pub(crate) fn one_time_prekey_id(&self) -> Option<u32> {
        syna_core::prekey::PreKeyBundle::from_bytes(&self.bundle)
            .ok()
            .and_then(|bundle| bundle.one_time_prekey.map(|prekey| prekey.id))
    }

    /// Returns the claimed PQ one-time-prekey id, if this response had one.
    pub(crate) fn pq_one_time_prekey_id(&self) -> Option<u32> {
        syna_core::prekey::PreKeyBundle::from_bytes(&self.bundle)
            .ok()
            .and_then(|bundle| bundle.pq_one_time_prekey.map(|prekey| prekey.id))
    }
}

/// The outcome of looking up a bundle for a specific client.
pub(crate) enum BundleLookup {
    /// No identity with that ID.
    Missing,
    /// The stored bundle is v2, the client did not negotiate `pq-signatures`,
    /// and no classical view was retained before the upgrade. Serving v2 would
    /// hand the client bytes it cannot verify, so the caller fails closed.
    RequiresPqSignatures,
    /// A bundle the client can parse and verify.
    Found(ServableBundle),
}

/// Claims one-time prekeys for a bundle served to one client.
///
/// `pq_signatures` selects which document the client negotiated: a client that
/// did not negotiate `pq-signatures` gets the retained v1 view (and therefore
/// v1-signed keys), while a v2 client gets the stored v2 bundle. Both pools are
/// shared, so the claim order prefers the matching signature kind and falls back
/// to any row rather than silently starving the pool.
pub(crate) fn servable_bundle_for_client(
    connection: &Connection,
    syna_id: SynaId,
    now_ms: u64,
    pq_signatures: bool,
) -> Result<BundleLookup, StoreError> {
    let Some(stored) = bundle(connection, syna_id)? else {
        return Ok(BundleLookup::Missing);
    };
    let stored_is_v2 =
        syna_core::prekey::PreKeyBundle::from_bytes(&stored).is_ok_and(|bundle| bundle.is_pqxdh());
    if !stored_is_v2 {
        // A v1 peer is served exactly as before, even to a v2 client: a v2
        // client verifies in compatibility mode and promotes the peer on the
        // first genuinely v2 artifact.
        return servable_bundle_inner(connection, syna_id, &stored, now_ms, false)
            .map(BundleLookup::Found);
    }
    if pq_signatures {
        return servable_bundle_inner(connection, syna_id, &stored, now_ms, true)
            .map(BundleLookup::Found);
    }
    let Some(view) = identity_v1_bundle(connection, syna_id)? else {
        return Ok(BundleLookup::RequiresPqSignatures);
    };
    servable_bundle_inner(connection, syna_id, &view, now_ms, false).map(BundleLookup::Found)
}

/// Returns a bundle with at most one atomically-claimed one-time prekey per kind.
///
/// The claims are single `DELETE ... RETURNING` statements inside one
/// `BEGIN IMMEDIATE` transaction, so two concurrent senders can never receive
/// the same classical or PQ OPK. An empty pool yields `opk: null` (and/or
/// `pq_opk: null`) and a zero remaining count; the caller decides whether that
/// is an explicit `prekey_unavailable` or a documented last-resort fallback.
///
/// Bundles written before the pool tables existed have no rows, so a v1 OPK
/// embedded in the stored bundle is seeded once (tracked by `opk_state`) and
/// then claimed normally. Expired rows of both pools are swept in the same
/// transaction.
///
/// A v2 bundle is always served as v2: the stored PQ signed prekey is preserved
/// and only the PQ one-time prekey is taken from its pool. A v2 bundle is never
/// rewritten as v1, and a v1 bundle never gains PQ fields.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn servable_bundle(
    connection: &Connection,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<Option<ServableBundle>, StoreError> {
    let Some(stored) = bundle(connection, syna_id)? else {
        return Ok(None);
    };
    let prefer_pq =
        syna_core::prekey::PreKeyBundle::from_bytes(&stored).is_ok_and(|bundle| bundle.is_pqxdh());
    servable_bundle_inner(connection, syna_id, &stored, now_ms, prefer_pq).map(Some)
}

fn servable_bundle_inner(
    connection: &Connection,
    syna_id: SynaId,
    stored: &[u8],
    now_ms: u64,
    prefer_pq: bool,
) -> Result<ServableBundle, StoreError> {
    let transaction =
        rusqlite::Transaction::new_unchecked(connection, TransactionBehavior::Immediate)?;
    let id = syna_id.to_hex();

    // Bounded expiry sweep; one-time prekeys are stamped by the relay and
    // carry no signed timestamp of their own.
    transaction.execute(
        "DELETE FROM one_time_prekeys
         WHERE syna_id = ?1 AND rowid IN (
             SELECT rowid FROM one_time_prekeys
             WHERE syna_id = ?1 AND expires_at <= ?2
             LIMIT ?3
         )",
        params![id, now_ms as i64, OPK_SWEEP_LIMIT as i64],
    )?;
    transaction.execute(
        "DELETE FROM pq_one_time_prekeys
         WHERE syna_id = ?1 AND rowid IN (
             SELECT rowid FROM pq_one_time_prekeys
             WHERE syna_id = ?1 AND expires_at <= ?2
             LIMIT ?3
         )",
        params![id, now_ms as i64, OPK_SWEEP_LIMIT as i64],
    )?;

    let mut parsed = match syna_core::prekey::PreKeyBundle::from_bytes(stored) {
        Ok(parsed) => parsed,
        Err(_) => {
            // A stored bundle that no longer decodes is served verbatim, as
            // before, but never claims or seeds pool rows.
            transaction.commit()?;
            return Ok(ServableBundle {
                bundle: stored.to_vec(),
                remaining_opks: 0,
                remaining_pq_opks: 0,
                spk_expires_at: 0,
                spk_created_at: 0,
            });
        }
    };
    let is_v2 = parsed.is_pqxdh();

    let seeded: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM opk_state WHERE syna_id = ?1",
        params![id],
        |row| row.get(0),
    )?;
    let stored_count: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM one_time_prekeys WHERE syna_id = ?1",
        params![id],
        |row| row.get(0),
    )?;
    if stored_count == 0
        && seeded == 0
        && let Some(opk) = parsed.one_time_prekey.clone()
    {
        seed_one_time_prekey(&transaction, &id, &opk, now_ms)?;
        transaction.execute(
            "INSERT OR IGNORE INTO opk_state (syna_id) VALUES (?1)",
            params![id],
        )?;
    }

    let claimed = claim_one_time_prekey(&transaction, &id, now_ms, prefer_pq)?;
    let pq_claimed = if is_v2 {
        claim_pq_one_time_prekey(&transaction, &id, now_ms, prefer_pq)?
    } else {
        None
    };
    let remaining_opks: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM one_time_prekeys WHERE syna_id = ?1 AND expires_at > ?2",
        params![id, now_ms as i64],
        |row| row.get(0),
    )?;
    let remaining_pq_opks: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM pq_one_time_prekeys WHERE syna_id = ?1 AND expires_at > ?2",
        params![id, now_ms as i64],
        |row| row.get(0),
    )?;
    transaction.commit()?;

    parsed.one_time_prekey = match claimed.map(one_time_prekey_from_row).transpose()? {
        // A dual-signed row cannot be verified as part of a v1 document. Drop
        // the claim (it is already deleted) instead of falling back to stale
        // bytes that could re-serve the same one-time key.
        Some(prekey) if !is_v2 && prekey.pq_signature.is_some() => None,
        other => other,
    };
    if is_v2 {
        // The stored v2 form has no inline PQ-OPK; replacing key 9 with the
        // atomic claim also stops a raw bundle's key from being served twice.
        parsed.pq_one_time_prekey = pq_claimed.map(pq_one_time_prekey_from_row).transpose()?;
    }
    let bundle = parsed.to_bytes().unwrap_or_else(|_| stored.to_vec());
    Ok(ServableBundle {
        bundle,
        remaining_opks: u64::try_from(remaining_opks).unwrap_or(u64::MAX),
        remaining_pq_opks: u64::try_from(remaining_pq_opks).unwrap_or(u64::MAX),
        spk_expires_at: parsed.signed_prekey.expires_at,
        spk_created_at: parsed.signed_prekey.created_at,
    })
}

/// One claimed pooled prekey row: `(prekey_id, pubkey, signature, pq_signature)`.
type ClaimedPrekey = (i64, Vec<u8>, Vec<u8>, Option<Vec<u8>>);

/// Returns the id-selection order that prefers rows whose signature kind
/// matches the client being served.
///
/// A v2 client can only verify a dual-signed key; a v1 view can only verify a
/// v1-signed one. Preferring the matching kind keeps both pools usable, and the
/// `prekey_id` tie-break keeps the claim deterministic.
fn pq_signature_order(prefer_pq: bool) -> &'static str {
    if prefer_pq {
        "pq_signature IS NULL"
    } else {
        "pq_signature IS NOT NULL"
    }
}

/// Atomically claims the oldest unexpired classical OPK and advances the
/// claim watermark so a re-upload can never make the id claimable again.
fn claim_one_time_prekey(
    transaction: &rusqlite::Transaction<'_>,
    id: &str,
    now_ms: u64,
    prefer_pq: bool,
) -> Result<Option<ClaimedPrekey>, StoreError> {
    let sql = format!(
        "DELETE FROM one_time_prekeys
         WHERE syna_id = ?1 AND prekey_id = (
             SELECT prekey_id FROM one_time_prekeys
             WHERE syna_id = ?1 AND expires_at > ?2
             ORDER BY {}, prekey_id ASC
             LIMIT 1
         )
         RETURNING prekey_id, pubkey, signature, pq_signature",
        pq_signature_order(prefer_pq)
    );
    let claimed = transaction
        .query_row(&sql, params![id, now_ms as i64], |row| {
            Ok((
                row.get::<_, i64>(0)?,
                row.get::<_, Vec<u8>>(1)?,
                row.get::<_, Vec<u8>>(2)?,
                row.get::<_, Option<Vec<u8>>>(3)?,
            ))
        })
        .optional()?;
    if let Some((prekey_id, _, _, _)) = &claimed {
        transaction.execute(
            "INSERT INTO opk_state (syna_id, max_claimed_id) VALUES (?1, ?2)
             ON CONFLICT(syna_id) DO UPDATE SET
                 max_claimed_id = max(max_claimed_id, excluded.max_claimed_id)",
            params![id, prekey_id],
        )?;
    }
    Ok(claimed)
}

/// Atomically claims the oldest unexpired PQ-OPK and advances the PQ watermark.
fn claim_pq_one_time_prekey(
    transaction: &rusqlite::Transaction<'_>,
    id: &str,
    now_ms: u64,
    prefer_pq: bool,
) -> Result<Option<ClaimedPrekey>, StoreError> {
    let sql = format!(
        "DELETE FROM pq_one_time_prekeys
         WHERE syna_id = ?1 AND prekey_id = (
             SELECT prekey_id FROM pq_one_time_prekeys
             WHERE syna_id = ?1 AND expires_at > ?2
             ORDER BY {}, prekey_id ASC
             LIMIT 1
         )
         RETURNING prekey_id, pubkey, signature, pq_signature",
        pq_signature_order(prefer_pq)
    );
    let claimed = transaction
        .query_row(&sql, params![id, now_ms as i64], |row| {
            Ok((
                row.get::<_, i64>(0)?,
                row.get::<_, Vec<u8>>(1)?,
                row.get::<_, Vec<u8>>(2)?,
                row.get::<_, Option<Vec<u8>>>(3)?,
            ))
        })
        .optional()?;
    if let Some((prekey_id, _, _, _)) = &claimed {
        transaction.execute(
            "INSERT INTO opk_state (syna_id, pq_max_claimed_id) VALUES (?1, ?2)
             ON CONFLICT(syna_id) DO UPDATE SET
                 pq_max_claimed_id = max(pq_max_claimed_id, excluded.pq_max_claimed_id)",
            params![id, prekey_id],
        )?;
    }
    Ok(claimed)
}

fn one_time_prekey_from_row(
    row: ClaimedPrekey,
) -> Result<syna_core::prekey::OneTimePreKey, StoreError> {
    let (prekey_id, pubkey, signature, pq_signature) = row;
    Ok(syna_core::prekey::OneTimePreKey {
        id: u32::try_from(prekey_id).map_err(|_| StoreError::Conflict)?,
        public: pubkey.try_into().map_err(|_| StoreError::Conflict)?,
        signature: signature.try_into().map_err(|_| StoreError::Conflict)?,
        pq_signature: pq_signature
            .map(|bytes| bytes.try_into().map_err(|_| StoreError::Conflict))
            .transpose()?,
    })
}

fn pq_one_time_prekey_from_row(
    row: ClaimedPrekey,
) -> Result<syna_core::prekey::PqOneTimePreKey, StoreError> {
    let (prekey_id, pubkey, signature, pq_signature) = row;
    Ok(syna_core::prekey::PqOneTimePreKey {
        id: u32::try_from(prekey_id).map_err(|_| StoreError::Conflict)?,
        public: pubkey.try_into().map_err(|_| StoreError::Conflict)?,
        signature: signature.try_into().map_err(|_| StoreError::Conflict)?,
        pq_signature: pq_signature
            .map(|bytes| bytes.try_into().map_err(|_| StoreError::Conflict))
            .transpose()?,
    })
}

/// Inserts one uploaded or seeded one-time prekey, bounded by
/// [`syna_core::prekey::OPK_MAX_STORED`]. Ids are unique per identity, so a
/// resend replaces the same row instead of growing the pool.
fn seed_one_time_prekey(
    transaction: &rusqlite::Transaction<'_>,
    id: &str,
    prekey: &syna_core::prekey::OneTimePreKey,
    now_ms: u64,
) -> Result<(), StoreError> {
    let expires_at =
        i64::try_from(now_ms.saturating_add(syna_core::prekey::OPK_TTL_MS)).unwrap_or(i64::MAX);
    transaction.execute(
        "INSERT OR REPLACE INTO one_time_prekeys
            (syna_id, prekey_id, pubkey, signature, pq_signature, created_at, expires_at)
         SELECT ?1, ?2, ?3, ?4, ?5, ?6, ?7
         WHERE (SELECT COUNT(*) FROM one_time_prekeys WHERE syna_id = ?1) < ?8",
        params![
            id,
            i64::from(prekey.id),
            prekey.public.as_slice(),
            prekey.signature.as_slice(),
            prekey.pq_signature.as_ref().map(|value| value.as_slice()),
            now_ms as i64,
            expires_at,
            syna_core::prekey::OPK_MAX_STORED as i64,
        ],
    )?;
    Ok(())
}

/// Stores a freshly uploaded batch of one-time prekeys for one identity.
///
/// The batch is capped at [`syna_core::prekey::OPK_MAX_STORED`] rows per
/// identity; excess keys are dropped oldest-id-first so a flood cannot grow the
/// pool. Callbacks that pass the same id twice are idempotent.
pub(crate) fn store_one_time_prekeys(
    connection: &Connection,
    syna_id: SynaId,
    prekeys: &[syna_core::prekey::OneTimePreKey],
    now_ms: u64,
) -> Result<(), StoreError> {
    if prekeys.is_empty() {
        return Ok(());
    }
    let transaction =
        rusqlite::Transaction::new_unchecked(connection, TransactionBehavior::Immediate)?;
    let id = syna_id.to_hex();
    // Reject a replayed id after a claim, even if the same signed bundle is
    // re-uploaded later. A batch may only carry ids above the last given out.
    let last_claimed: i64 = transaction
        .query_row(
            "SELECT max_claimed_id FROM opk_state WHERE syna_id = ?1",
            params![id],
            |row| row.get(0),
        )
        .optional()?
        .unwrap_or(0);
    let expires_at =
        i64::try_from(now_ms.saturating_add(syna_core::prekey::OPK_TTL_MS)).unwrap_or(i64::MAX);
    for prekey in prekeys {
        if i64::from(prekey.id) <= last_claimed {
            // Already handed to a sender; never make it claimable again.
            continue;
        }
        transaction.execute(
            "INSERT INTO one_time_prekeys
                (syna_id, prekey_id, pubkey, signature, pq_signature, created_at, expires_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(syna_id, prekey_id) DO UPDATE SET
                pubkey = excluded.pubkey,
                signature = excluded.signature,
                pq_signature = excluded.pq_signature,
                expires_at = excluded.expires_at",
            params![
                id,
                i64::from(prekey.id),
                prekey.public.as_slice(),
                prekey.signature.as_slice(),
                prekey.pq_signature.as_ref().map(|value| value.as_slice()),
                now_ms as i64,
                expires_at,
            ],
        )?;
    }
    // Bounded retention: drop the oldest ids beyond the cap.
    transaction.execute(
        "DELETE FROM one_time_prekeys
         WHERE syna_id = ?1 AND prekey_id NOT IN (
             SELECT prekey_id FROM one_time_prekeys
             WHERE syna_id = ?1
             ORDER BY prekey_id DESC
             LIMIT ?2
         )",
        params![id, syna_core::prekey::OPK_MAX_STORED as i64],
    )?;
    transaction.commit()?;
    Ok(())
}

/// Removes expired one-time prekeys in one bounded sweep.
pub(crate) fn sweep_expired_one_time_prekeys(
    connection: &Connection,
    now_ms: u64,
) -> Result<usize, StoreError> {
    let removed = connection.execute(
        "DELETE FROM one_time_prekeys WHERE rowid IN (
             SELECT rowid FROM one_time_prekeys
             WHERE expires_at <= ?1
             ORDER BY expires_at ASC
             LIMIT ?2
         )",
        params![now_ms as i64, OPK_SWEEP_LIMIT as i64],
    )?;
    Ok(removed)
}

/// Returns the unused, unexpired one-time-prekey count for one identity.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn one_time_prekey_count(
    connection: &Connection,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<u64, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM one_time_prekeys WHERE syna_id = ?1 AND expires_at > ?2",
        params![syna_id.to_hex(), now_ms as i64],
        |row| row.get(0),
    )?;
    Ok(u64::try_from(count).unwrap_or(u64::MAX))
}

/// Resets the one-time-prekey pool after a bundle rotation.
///
/// Every row from the previous generation is dropped so a rotated OPK cannot be
/// served alongside the new one. The claim watermark is kept, so an id that was
/// already handed out can never become claimable again even if the client
/// re-signs a stale batch.
pub(crate) fn reset_opk_served(connection: &Connection, syna_id: SynaId) -> Result<(), StoreError> {
    let id = syna_id.to_hex();
    let transaction =
        rusqlite::Transaction::new_unchecked(connection, TransactionBehavior::Immediate)?;
    transaction.execute(
        "DELETE FROM one_time_prekeys WHERE syna_id = ?1",
        params![id],
    )?;
    transaction.commit()?;
    Ok(())
}

/// Stores (or rotates) the one current PQ signed prekey for an identity.
///
/// A v2 bundle carries exactly one PQSPK and the relay keeps only that row;
/// there is no history. The id namespace is the caller's responsibility to
/// verify (`PqSignedPreKey::verify` rejects a one-time id).
pub(crate) fn store_pq_signed_prekey(
    connection: &Connection,
    syna_id: SynaId,
    prekey: &syna_core::prekey::PqSignedPreKey,
) -> Result<(), StoreError> {
    connection.execute(
        "INSERT INTO pq_signed_prekeys
            (syna_id, prekey_id, pubkey, created_at, expires_at, signature, pq_signature)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
         ON CONFLICT(syna_id) DO UPDATE SET
            prekey_id = excluded.prekey_id,
            pubkey = excluded.pubkey,
            created_at = excluded.created_at,
            expires_at = excluded.expires_at,
            signature = excluded.signature,
            pq_signature = excluded.pq_signature",
        params![
            syna_id.to_hex(),
            i64::from(prekey.id),
            prekey.public.as_slice(),
            i64::try_from(prekey.created_at).unwrap_or(i64::MAX),
            i64::try_from(prekey.expires_at).unwrap_or(i64::MAX),
            prekey.signature.as_slice(),
            prekey.pq_signature.as_ref().map(|value| value.as_slice()),
        ],
    )?;
    Ok(())
}

/// One stored PQSPK row:
/// `(prekey_id, pubkey, created_at, expires_at, signature, pq_signature)`.
type StoredPqSignedRow = (i64, Vec<u8>, i64, i64, Vec<u8>, Option<Vec<u8>>);

/// Returns the current PQ signed prekey mirror, if one was stored.
pub(crate) fn pq_signed_prekey(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<Option<syna_core::prekey::PqSignedPreKey>, StoreError> {
    let row: Option<StoredPqSignedRow> = connection
        .query_row(
            "SELECT prekey_id, pubkey, created_at, expires_at, signature, pq_signature
             FROM pq_signed_prekeys WHERE syna_id = ?1",
            params![syna_id.to_hex()],
            |row| {
                Ok((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                ))
            },
        )
        .optional()?;
    let Some((prekey_id, pubkey, created_at, expires_at, signature, pq_signature)) = row else {
        return Ok(None);
    };
    Ok(Some(syna_core::prekey::PqSignedPreKey {
        id: u32::try_from(prekey_id).map_err(|_| StoreError::Conflict)?,
        public: pubkey.try_into().map_err(|_| StoreError::Conflict)?,
        created_at: u64::try_from(created_at).map_err(|_| StoreError::Conflict)?,
        expires_at: u64::try_from(expires_at).map_err(|_| StoreError::Conflict)?,
        signature: signature.try_into().map_err(|_| StoreError::Conflict)?,
        pq_signature: pq_signature
            .map(|bytes| bytes.try_into().map_err(|_| StoreError::Conflict))
            .transpose()?,
    }))
}

/// Stores a freshly uploaded batch of PQ one-time prekeys for one identity.
///
/// Mirrors [`store_one_time_prekeys`]: the pool is capped at
/// [`syna_core::prekey::PQ_OPK_MAX_STORED`] rows, excess keys are dropped
/// oldest-id-first, and an id at or below the PQ claim watermark is ignored so
/// a claimed key can never become claimable again.
pub(crate) fn store_pq_one_time_prekeys(
    connection: &Connection,
    syna_id: SynaId,
    prekeys: &[syna_core::prekey::PqOneTimePreKey],
    now_ms: u64,
) -> Result<(), StoreError> {
    if prekeys.is_empty() {
        return Ok(());
    }
    let transaction =
        rusqlite::Transaction::new_unchecked(connection, TransactionBehavior::Immediate)?;
    let id = syna_id.to_hex();
    let last_claimed: i64 = transaction
        .query_row(
            "SELECT pq_max_claimed_id FROM opk_state WHERE syna_id = ?1",
            params![id],
            |row| row.get(0),
        )
        .optional()?
        .unwrap_or(0);
    let expires_at =
        i64::try_from(now_ms.saturating_add(syna_core::prekey::OPK_TTL_MS)).unwrap_or(i64::MAX);
    for prekey in prekeys {
        if i64::from(prekey.id) <= last_claimed {
            // Already handed to a sender; never make it claimable again.
            continue;
        }
        transaction.execute(
            "INSERT INTO pq_one_time_prekeys
                (syna_id, prekey_id, pubkey, signature, pq_signature, created_at, expires_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(syna_id, prekey_id) DO UPDATE SET
                pubkey = excluded.pubkey,
                signature = excluded.signature,
                pq_signature = excluded.pq_signature,
                expires_at = excluded.expires_at",
            params![
                id,
                i64::from(prekey.id),
                prekey.public.as_slice(),
                prekey.signature.as_slice(),
                prekey.pq_signature.as_ref().map(|value| value.as_slice()),
                now_ms as i64,
                expires_at,
            ],
        )?;
    }
    // Bounded retention: drop the oldest ids beyond the cap.
    transaction.execute(
        "DELETE FROM pq_one_time_prekeys
         WHERE syna_id = ?1 AND prekey_id NOT IN (
             SELECT prekey_id FROM pq_one_time_prekeys
             WHERE syna_id = ?1
             ORDER BY prekey_id DESC
             LIMIT ?2
         )",
        params![id, syna_core::prekey::PQ_OPK_MAX_STORED as i64],
    )?;
    transaction.commit()?;
    Ok(())
}

/// Removes expired PQ one-time prekeys in one bounded sweep.
pub(crate) fn sweep_expired_pq_one_time_prekeys(
    connection: &Connection,
    now_ms: u64,
) -> Result<usize, StoreError> {
    let removed = connection.execute(
        "DELETE FROM pq_one_time_prekeys WHERE rowid IN (
             SELECT rowid FROM pq_one_time_prekeys
             WHERE expires_at <= ?1
             ORDER BY expires_at ASC
             LIMIT ?2
         )",
        params![now_ms as i64, OPK_SWEEP_LIMIT as i64],
    )?;
    Ok(removed)
}

/// Returns the unused, unexpired PQ one-time-prekey count for one identity.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn pq_one_time_prekey_count(
    connection: &Connection,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<u64, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM pq_one_time_prekeys
         WHERE syna_id = ?1 AND expires_at > ?2",
        params![syna_id.to_hex(), now_ms as i64],
        |row| row.get(0),
    )?;
    Ok(u64::try_from(count).unwrap_or(u64::MAX))
}

/// Returns whether `viewer` may fetch `owner`'s identity avatar.
///
/// The allowed audience is deliberately narrow: the owner, an identity that
/// currently shares a live group with the owner, or an identity with a retained
/// envelope exchange in either direction. The relay already knows both
/// relations, so this does not add a new data source; it only stops an
/// unrelated authenticated member from using the avatar endpoint to confirm a
/// Syna ID and read its picture.
///
/// Residual: the relay can still infer contact/co-membership from these same
/// rows (and from routing), and an expired or acknowledged envelope removes the
/// relation until the next message. A client adding a brand-new contact before
/// the first message sees the generated glyph instead of an avatar.
pub(crate) fn identity_avatar_visible(
    connection: &Connection,
    viewer: SynaId,
    owner: SynaId,
) -> Result<bool, StoreError> {
    if viewer == owner {
        return Ok(true);
    }
    let shared_group: i64 = connection.query_row(
        "SELECT EXISTS(
             SELECT 1
             FROM group_members mine
             JOIN group_members theirs ON theirs.group_id = mine.group_id
             JOIN groups g ON g.group_id = mine.group_id
             WHERE mine.syna_id = ?1
               AND theirs.syna_id = ?2
               AND g.archived_at IS NULL
         )",
        params![viewer.to_hex(), owner.to_hex()],
        |row| row.get(0),
    )?;
    if shared_group != 0 {
        return Ok(true);
    }
    let sender_tag_key = load_sender_tag_key(connection)?;
    let exchanged: i64 = connection.query_row(
        "SELECT EXISTS(
             SELECT 1 FROM envelopes
             WHERE (mailbox_id = ?1 AND sender_tag = ?2)
                OR (mailbox_id = ?3 AND sender_tag = ?4)
         )",
        params![
            viewer.to_hex(),
            sender_tag_key.tag(owner),
            owner.to_hex(),
            sender_tag_key.tag(viewer)
        ],
        |row| row.get(0),
    )?;
    Ok(exchanged != 0)
}

/// An avatar row.
#[derive(Clone, Debug)]
pub(crate) struct StoredAvatar {
    pub avatar_id: String,
    pub hash: Vec<u8>,
    pub mime: String,
}

/// Returns the committed (signed-state referenced) avatar for an identity.
pub(crate) fn avatar_for(
    connection: &Connection,
    owner: SynaId,
) -> Result<Option<StoredAvatar>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT avatar_id, hash, mime
             FROM avatars WHERE owner = ?1 AND committed_at IS NOT NULL",
            params![owner.to_hex()],
            |row| {
                Ok(StoredAvatar {
                    avatar_id: row.get(0)?,
                    hash: row.get(1)?,
                    mime: row.get(2)?,
                })
            },
        )
        .optional()?)
}

fn prune_pending_avatars(
    transaction: &rusqlite::Transaction<'_>,
    table: &str,
    target_column: &str,
    target: &str,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let cutoff = i64::try_from(now_ms.saturating_sub(AVATAR_PENDING_TTL_MS)).unwrap_or(i64::MAX);
    let mut removed = Vec::new();
    let expired = {
        let mut statement = transaction.prepare(&format!(
            "SELECT avatar_id FROM {table}
             WHERE {target_column} = ?1 AND committed_at IS NULL AND created_at <= ?2
             ORDER BY created_at ASC, avatar_id ASC"
        ))?;
        let rows = statement.query_map(params![target, cutoff], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    for avatar_id in expired {
        transaction.execute(
            &format!("DELETE FROM {table} WHERE avatar_id = ?1"),
            params![avatar_id],
        )?;
        removed.push(avatar_id);
    }
    let pending = {
        let mut statement = transaction.prepare(&format!(
            "SELECT avatar_id FROM {table}
             WHERE {target_column} = ?1 AND committed_at IS NULL
             ORDER BY created_at ASC, avatar_id ASC"
        ))?;
        let rows = statement.query_map(params![target], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    let keep = MAX_PENDING_AVATARS.saturating_sub(1);
    let excess = pending.len().saturating_sub(keep);
    for avatar_id in pending.into_iter().take(excess) {
        transaction.execute(
            &format!("DELETE FROM {table} WHERE avatar_id = ?1"),
            params![avatar_id],
        )?;
        removed.push(avatar_id);
    }
    Ok(removed)
}

fn prune_all_pending_avatars(
    transaction: &rusqlite::Transaction<'_>,
    table: &str,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let cutoff = i64::try_from(now_ms.saturating_sub(AVATAR_PENDING_TTL_MS)).unwrap_or(i64::MAX);
    let mut removed = Vec::new();
    let expired = {
        let mut statement = transaction.prepare(&format!(
            "SELECT avatar_id FROM {table}
             WHERE committed_at IS NULL AND created_at <= ?1
             ORDER BY created_at ASC, avatar_id ASC"
        ))?;
        let rows = statement.query_map(params![cutoff], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    for avatar_id in expired {
        transaction.execute(
            &format!("DELETE FROM {table} WHERE avatar_id = ?1"),
            params![avatar_id],
        )?;
        removed.push(avatar_id);
    }
    let pending = {
        let mut statement = transaction.prepare(&format!(
            "SELECT avatar_id FROM {table}
             WHERE committed_at IS NULL
             ORDER BY created_at ASC, avatar_id ASC"
        ))?;
        let rows = statement.query_map([], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    let keep = MAX_PENDING_AVATARS.saturating_sub(1);
    let excess = pending.len().saturating_sub(keep);
    for avatar_id in pending.into_iter().take(excess) {
        transaction.execute(
            &format!("DELETE FROM {table} WHERE avatar_id = ?1"),
            params![avatar_id],
        )?;
        removed.push(avatar_id);
    }
    Ok(removed)
}

/// Inserts a pending identity avatar upload and returns pruned avatar IDs.
pub(crate) fn insert_avatar_upload(
    connection: &Connection,
    owner: SynaId,
    avatar_id: &str,
    hash: &[u8],
    mime: &str,
    size: u64,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let transaction = connection.unchecked_transaction()?;
    let removed = prune_pending_avatars(&transaction, "avatars", "owner", &owner.to_hex(), now_ms)?;
    transaction.execute(
        "INSERT INTO avatars
            (avatar_id, owner, hash, mime, size, created_at, committed_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, NULL)",
        params![
            avatar_id,
            owner.to_hex(),
            hash,
            mime,
            i64::try_from(size).unwrap_or(i64::MAX),
            now_ms as i64
        ],
    )?;
    transaction.commit()?;
    Ok(removed)
}

/// Replaces an identity bundle and commits its referenced avatar atomically.
///
/// When `pq_signed_prekey` is present (a v2 bundle) the current PQ signed
/// prekey mirror is updated in the same transaction, so the stored bundle and
/// the `pq_signed_prekeys` row can never disagree. A v1 update leaves the
/// mirror untouched; the API rejects a v2-to-v1 downgrade before calling this.
///
/// Returns avatar IDs that are no longer referenced and whose files should be
/// removed best-effort after the commit.
pub(crate) fn replace_bundle_and_avatar(
    connection: &Connection,
    syna_id: SynaId,
    bundle: &[u8],
    pq_signed_prekey: Option<&syna_core::prekey::PqSignedPreKey>,
    avatar_id: Option<&str>,
    avatar_hash: Option<&[u8]>,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let transaction = connection.unchecked_transaction()?;
    let changed = transaction.execute(
        "UPDATE identities SET bundle = ?1 WHERE syna_id = ?2",
        params![bundle, syna_id.to_hex()],
    )?;
    if changed == 0 {
        return Err(StoreError::NotFound);
    }
    if let Some(prekey) = pq_signed_prekey {
        transaction.execute(
            "INSERT INTO pq_signed_prekeys
                (syna_id, prekey_id, pubkey, created_at, expires_at, signature, pq_signature)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(syna_id) DO UPDATE SET
                prekey_id = excluded.prekey_id,
                pubkey = excluded.pubkey,
                created_at = excluded.created_at,
                expires_at = excluded.expires_at,
                signature = excluded.signature,
                pq_signature = excluded.pq_signature",
            params![
                syna_id.to_hex(),
                i64::from(prekey.id),
                prekey.public.as_slice(),
                i64::try_from(prekey.created_at).unwrap_or(i64::MAX),
                i64::try_from(prekey.expires_at).unwrap_or(i64::MAX),
                prekey.signature.as_slice(),
                prekey.pq_signature.as_ref().map(|value| value.as_slice()),
            ],
        )?;
    }
    let mut removed = Vec::new();
    if avatar_id.is_none() {
        // A signed document with `avatar = None` is an explicit clear. Remove
        // the committed row so the old image stops being served immediately.
        let previous = {
            let mut statement = transaction.prepare(
                "SELECT avatar_id FROM avatars
                 WHERE owner = ?1 AND committed_at IS NOT NULL",
            )?;
            let rows =
                statement.query_map(params![syna_id.to_hex()], |row| row.get::<_, String>(0))?;
            rows.collect::<Result<Vec<_>, _>>()?
        };
        for previous_id in previous {
            transaction.execute(
                "DELETE FROM avatars WHERE avatar_id = ?1",
                params![previous_id],
            )?;
            removed.push(previous_id);
        }
    }
    if let Some(avatar_id) = avatar_id {
        let row: Option<Vec<u8>> = transaction
            .query_row(
                "SELECT hash FROM avatars WHERE avatar_id = ?1 AND owner = ?2",
                params![avatar_id, syna_id.to_hex()],
                |row| row.get(0),
            )
            .optional()?;
        let Some(row_hash) = row else {
            return Err(StoreError::AvatarInvalid);
        };
        if avatar_hash != Some(row_hash.as_slice()) {
            return Err(StoreError::AvatarInvalid);
        }
        // Remove the old committed row first: the partial unique index allows
        // only one committed avatar per owner.
        let previous = {
            let mut statement = transaction.prepare(
                "SELECT avatar_id FROM avatars
                 WHERE owner = ?1 AND committed_at IS NOT NULL AND avatar_id != ?2",
            )?;
            let rows = statement.query_map(params![syna_id.to_hex(), avatar_id], |row| {
                row.get::<_, String>(0)
            })?;
            rows.collect::<Result<Vec<_>, _>>()?
        };
        for previous_id in previous {
            transaction.execute(
                "DELETE FROM avatars WHERE avatar_id = ?1",
                params![previous_id],
            )?;
            removed.push(previous_id);
        }
        transaction.execute(
            "UPDATE avatars SET committed_at = ?1
             WHERE avatar_id = ?2 AND owner = ?3",
            params![now_ms as i64, avatar_id, syna_id.to_hex()],
        )?;
    }
    transaction.commit()?;
    Ok(removed)
}

/// Removes every identity avatar row, committed or pending, returning their IDs.
pub(crate) fn remove_avatar(
    connection: &Connection,
    owner: SynaId,
) -> Result<Vec<String>, StoreError> {
    let transaction = connection.unchecked_transaction()?;
    let avatar_ids = {
        let mut statement =
            transaction.prepare("SELECT avatar_id FROM avatars WHERE owner = ?1")?;
        let rows = statement.query_map(params![owner.to_hex()], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    transaction.execute(
        "DELETE FROM avatars WHERE owner = ?1",
        params![owner.to_hex()],
    )?;
    transaction.commit()?;
    Ok(avatar_ids)
}

/// Returns whether a Syna ID has a deletion tombstone.
///
/// Tombstones are never removed during normal registration or deletion. They
/// block re-registration until an operator performs the documented purge
/// review, so a cached signed bundle cannot resurrect a deleted identity.
pub(crate) fn is_identity_deleted(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<bool, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM deleted_identities WHERE syna_id = ?1",
        params![syna_id.to_hex()],
        |row| row.get(0),
    )?;
    Ok(count > 0)
}

/// Returns the signing public key retained for a deleted identity, if any.
///
/// The return value is deliberately optional so callers can keep the original
/// authentication error and avoid becoming a tombstone-existence oracle.
pub(crate) fn deleted_identity_signing_public(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<Option<[u8; 32]>, StoreError> {
    let key: Option<Vec<u8>> = connection
        .query_row(
            "SELECT signing_public FROM deleted_identities WHERE syna_id = ?1",
            params![syna_id.to_hex()],
            |row| row.get(0),
        )
        .optional()?;
    key.map(|key| key.try_into().map_err(|_| StoreError::Conflict))
        .transpose()
}

/// Returns whether any identity has been registered.
pub(crate) fn has_identity(connection: &Connection) -> Result<bool, StoreError> {
    let count: i64 =
        connection.query_row("SELECT COUNT(*) FROM identities", [], |row| row.get(0))?;
    Ok(count > 0)
}

/// Returns whether a mailbox exists.
pub(crate) fn mailbox_exists(connection: &Connection, syna_id: SynaId) -> Result<bool, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
        params![syna_id.to_hex()],
        |row| row.get(0),
    )?;
    Ok(count > 0)
}

/// Deletes an identity and everything it owns in one transaction.
///
/// The server owner and identities that still belong to a group are refused
/// before anything is removed. Avatar and blob files are not touched here; the
/// caller removes them best-effort after the commit using the returned IDs.
pub(crate) fn delete_identity(
    connection: &mut Connection,
    syna_id: SynaId,
    signing_public: &[u8; 32],
    now_ms: u64,
) -> Result<DeletedIdentity, StoreError> {
    let transaction = connection.transaction()?;
    let id = syna_id.to_hex();
    let role: Option<String> = transaction
        .query_row(
            "SELECT role FROM identities WHERE syna_id = ?1",
            params![id],
            |row| row.get(0),
        )
        .optional()?;
    let Some(role) = role else {
        return Err(StoreError::NotFound);
    };
    if role == "owner" {
        return Err(StoreError::OwnerCannotDelete);
    }

    let group_names = {
        let mut statement = transaction.prepare(
            "SELECT g.name
             FROM groups g
             JOIN group_members m ON m.group_id = g.group_id
             WHERE m.syna_id = ?1
             ORDER BY g.name COLLATE NOCASE, g.group_id",
        )?;
        let rows = statement.query_map(params![id], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    if !group_names.is_empty() {
        return Err(StoreError::GroupMembershipPending(group_names));
    }

    let avatar_ids = {
        let mut statement =
            transaction.prepare("SELECT avatar_id FROM avatars WHERE owner = ?1")?;
        let rows = statement.query_map(params![id], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    // Blobs uploaded by the deleted identity that other recipients still hold
    // grants for remain until their normal TTL. Only ungranted blobs are
    // removed immediately, matching `docs/server.md`.
    let blob_ids = {
        let mut statement = transaction.prepare(
            "SELECT id FROM blobs
             WHERE owner = ?1
               AND NOT EXISTS (SELECT 1 FROM blob_grants g WHERE g.blob_id = blobs.id)",
        )?;
        let rows = statement.query_map(params![id], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };

    transaction.execute("DELETE FROM avatars WHERE owner = ?1", params![id])?;
    // Revoke grants held by the deleted identity, but keep grants held by other
    // recipients on blobs the deleted identity uploaded.
    transaction.execute("DELETE FROM blob_grants WHERE syna_id = ?1", params![id])?;
    let placeholders = std::iter::repeat_n("?", blob_ids.len())
        .collect::<Vec<_>>()
        .join(",");
    if !blob_ids.is_empty() {
        let parameters = rusqlite::params_from_iter(blob_ids.iter());
        transaction.execute(
            &format!("DELETE FROM blob_chunks WHERE blob_id IN ({placeholders})"),
            parameters,
        )?;
        let parameters = rusqlite::params_from_iter(blob_ids.iter());
        transaction.execute(
            &format!("DELETE FROM blobs WHERE id IN ({placeholders})"),
            parameters,
        )?;
    }
    transaction.execute("DELETE FROM envelopes WHERE mailbox_id = ?1", params![id])?;
    transaction.execute("DELETE FROM mailboxes WHERE syna_id = ?1", params![id])?;
    transaction.execute("DELETE FROM tokens WHERE syna_id = ?1", params![id])?;
    transaction.execute("DELETE FROM push_endpoints WHERE syna_id = ?1", params![id])?;
    transaction.execute("DELETE FROM opk_state WHERE syna_id = ?1", params![id])?;
    transaction.execute(
        "DELETE FROM one_time_prekeys WHERE syna_id = ?1",
        params![id],
    )?;
    transaction.execute(
        "DELETE FROM pq_one_time_prekeys WHERE syna_id = ?1",
        params![id],
    )?;
    transaction.execute(
        "DELETE FROM pq_signed_prekeys WHERE syna_id = ?1",
        params![id],
    )?;
    transaction.execute(
        "DELETE FROM identity_v1_bundles WHERE syna_id = ?1",
        params![id],
    )?;
    transaction.execute(
        "DELETE FROM mls_key_packages WHERE syna_id = ?1",
        params![id],
    )?;
    // The group precondition normally leaves nothing here, but keep the
    // cleanup so a concurrent or legacy mirror cannot retain a stale row.
    transaction.execute("DELETE FROM group_members WHERE syna_id = ?1", params![id])?;
    // Group message bytes are accounted under the keyed sender tag. Remove the
    // deleted identity's ledger row without keeping a tag-to-ID mapping.
    if let Ok(sender_tag_key) = load_sender_tag_key(&transaction) {
        transaction.execute(
            "DELETE FROM storage_sender_ledger WHERE sender_tag = ?1",
            params![sender_tag_key.tag(syna_id)],
        )?;
    }
    // Group invites are owned by the group owner, who cannot be deleted while
    // the group exists; drop any historical rows created before a transfer.
    transaction.execute(
        "DELETE FROM group_invites WHERE created_by = ?1",
        params![id],
    )?;
    transaction.execute(
        "DELETE FROM group_join_requests WHERE syna_id = ?1",
        params![id],
    )?;
    transaction.execute(
        "DELETE FROM group_owner_consents WHERE target = ?1",
        params![id],
    )?;
    // Record the tombstone in the same transaction that removes the identity,
    // before the identity row disappears. The signing key lets clients verify
    // past group leave events after the bundle is gone.
    transaction.execute(
        "INSERT INTO deleted_identities
            (syna_id, signing_public, deleted_at, purge_after)
         VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT(syna_id) DO UPDATE SET
             signing_public = excluded.signing_public,
             deleted_at = excluded.deleted_at,
             purge_after = excluded.purge_after",
        params![
            id,
            signing_public.as_slice(),
            i64::try_from(now_ms).unwrap_or(i64::MAX),
            i64::try_from(now_ms.saturating_add(TOMBSTONE_RETENTION_MS)).unwrap_or(i64::MAX)
        ],
    )?;
    // Self-deletion has no owner caller, so the deleted identity is both the
    // actor and the target. The row records only identifiers and a timestamp.
    insert_audit(
        &transaction,
        syna_id,
        AUDIT_IDENTITY_DELETE,
        Some(&id),
        None,
        now_ms,
    )?;
    transaction.execute("DELETE FROM identities WHERE syna_id = ?1", params![id])?;
    transaction.commit()?;

    Ok(DeletedIdentity {
        avatar_ids,
        blob_ids,
    })
}

/// Returns the lowercase hex SHA-256 digest stored for a bearer token.
fn token_digest(token: &str) -> String {
    hex(&sha256(token.as_bytes()))
}

/// Revokes every bearer token issued to an identity.
pub(crate) fn revoke_tokens(connection: &Connection, syna_id: SynaId) -> Result<usize, StoreError> {
    delete_tokens_for_identity(connection, syna_id)
}

/// Owner "revoke all sessions": deletes every bearer token on the relay except
/// the caller's current one, in one audited transaction.
///
/// Returns the number of tokens removed. Idempotent: a second call removes
/// nothing and still succeeds. The caller's own token is preserved so the owner
/// that triggered the wipe is not logged out of the session doing the work; call
/// it after re-authenticating elsewhere to drop a device you cannot reach.
pub(crate) fn revoke_all_sessions_except(
    connection: &Connection,
    actor: SynaId,
    keep_token: &str,
    now_ms: u64,
) -> Result<usize, StoreError> {
    let keep_digest = token_digest(keep_token);
    let transaction = connection.unchecked_transaction()?;
    let removed =
        transaction.execute("DELETE FROM tokens WHERE token != ?1", params![keep_digest])?;
    insert_audit(
        &transaction,
        actor,
        AUDIT_SESSIONS_REVOKE,
        None,
        None,
        now_ms,
    )?;
    transaction.commit()?;
    Ok(removed)
}

/// Deletes every bearer token row issued to an identity.
pub(crate) fn delete_tokens_for_identity(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<usize, StoreError> {
    Ok(connection.execute(
        "DELETE FROM tokens WHERE syna_id = ?1",
        params![syna_id.to_hex()],
    )?)
}

/// Issues a new 24-hour bearer token and revokes the identity's previous ones.
///
/// Only the lowercase hex SHA-256 digest of the token is persisted; the raw
/// token is returned to the caller exactly once.
pub(crate) fn issue_token(
    connection: &Connection,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<(String, u64), StoreError> {
    let bytes = random_bytes::<32>()?;
    let token = URL_SAFE_NO_PAD.encode(bytes);
    let token_hash = token_digest(&token);
    let expires_at = now_ms.saturating_add(TOKEN_TTL_MS);
    let transaction = connection.unchecked_transaction()?;
    transaction.execute(
        "DELETE FROM tokens WHERE expires_at <= ?1",
        params![now_ms as i64],
    )?;
    revoke_tokens(&transaction, syna_id)?;
    transaction.execute(
        "INSERT INTO tokens (token, syna_id, expires_at) VALUES (?1, ?2, ?3)",
        params![token_hash, syna_id.to_hex(), expires_at as i64],
    )?;
    transaction.commit()?;
    Ok((token, expires_at))
}

/// Looks up a bearer token and returns its identity.
///
/// The presented token is hashed before the lookup, so only digests are
/// compared or deleted.
pub(crate) fn lookup_token(
    connection: &Connection,
    token: &str,
    now_ms: u64,
) -> Result<Option<SynaId>, StoreError> {
    let token_hash = token_digest(token);
    let row: Option<(String, i64)> = connection
        .query_row(
            "SELECT syna_id, expires_at FROM tokens WHERE token = ?1",
            params![token_hash],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    let Some((syna_id, expires_at)) = row else {
        return Ok(None);
    };
    if expires_at <= now_ms as i64 {
        connection.execute("DELETE FROM tokens WHERE token = ?1", params![token_hash])?;
        return Ok(None);
    }
    Ok(SynaId::from_hex(&syna_id).ok())
}

/// Atomically consumes one persisted owner-transfer nonce.
///
/// The cache is bounded; a full cache fails closed rather than evicting an
/// unexpired nonce. Expired rows are removed on every call.
pub(crate) fn consume_owner_transfer_nonce(
    connection: &mut Connection,
    nonce: &[u8; 32],
    expires_at: u64,
    now_ms: u64,
    max_entries: usize,
) -> Result<bool, StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    transaction.execute(
        "DELETE FROM consumed_owner_transfer_nonces WHERE expires_at <= ?1",
        params![now_ms as i64],
    )?;
    let count: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM consumed_owner_transfer_nonces",
        [],
        |row| row.get(0),
    )?;
    if count >= i64::try_from(max_entries).unwrap_or(i64::MAX) {
        return Err(StoreError::ReplayCacheFull);
    }
    let inserted = transaction.execute(
        "INSERT OR IGNORE INTO consumed_owner_transfer_nonces (nonce, expires_at)
         VALUES (?1, ?2)",
        params![nonce.as_slice(), expires_at as i64],
    )?;
    transaction.commit()?;
    Ok(inserted > 0)
}

/// Stores or replaces one identity's active UnifiedPush wake endpoint.
///
/// The primary key enforces one endpoint per identity and relay. Re-registering
/// the same URL keeps failure statistics; a different URL starts a fresh
/// endpoint record (consecutive-failure count reset).
///
/// The write takes an immediate transaction and rechecks that the identity still
/// exists, is not banned, and is not deleted. A registration authenticated
/// before a concurrent ban or deletion therefore cannot commit an endpoint
/// after that ban or deletion commits.
pub(crate) fn upsert_push_endpoint(
    connection: &mut Connection,
    syna_id: SynaId,
    endpoint: &str,
    instance: Option<&str>,
    now_ms: u64,
) -> Result<(), StoreError> {
    if endpoint.is_empty() || endpoint.len() > MAX_PUSH_ENDPOINT_BYTES {
        return Err(StoreError::Conflict);
    }
    if instance.is_some_and(|value| {
        value.is_empty()
            || value.len() > MAX_PUSH_INSTANCE_BYTES
            || value.chars().any(char::is_control)
    }) {
        return Err(StoreError::Conflict);
    }
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let registered: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
        params![syna_id.to_hex()],
        |row| row.get(0),
    )?;
    if registered == 0 {
        return Err(StoreError::PushRegistrationUnauthorized);
    }
    if is_banned(&transaction, syna_id)? {
        return Err(StoreError::Banned);
    }
    if is_identity_deleted(&transaction, syna_id)? {
        return Err(StoreError::PushRegistrationUnauthorized);
    }
    transaction.execute(
        "INSERT INTO push_endpoints
            (syna_id, endpoint, instance, created_at, updated_at, failure_count)
         VALUES (?1, ?2, ?3, ?4, ?4, 0)
         ON CONFLICT(syna_id) DO UPDATE SET
            endpoint = excluded.endpoint,
            instance = excluded.instance,
            updated_at = excluded.updated_at,
            last_success_at = CASE
                WHEN push_endpoints.endpoint = excluded.endpoint
                THEN push_endpoints.last_success_at ELSE NULL END,
            last_failure_at = CASE
                WHEN push_endpoints.endpoint = excluded.endpoint
                THEN push_endpoints.last_failure_at ELSE NULL END,
            first_failure_at = CASE
                WHEN push_endpoints.endpoint = excluded.endpoint
                THEN push_endpoints.first_failure_at ELSE NULL END,
            failure_count = CASE
                WHEN push_endpoints.endpoint = excluded.endpoint
                THEN push_endpoints.failure_count ELSE 0 END",
        params![syna_id.to_hex(), endpoint, instance, now_ms as i64],
    )?;
    transaction.commit()?;
    Ok(())
}

/// Deletes at most [`AUDIT_SWEEP_LIMIT`] audit rows older than the configured
/// time-based retention window.
///
/// The owner-facing register is also bounded by row count
/// ([`AUDIT_LOG_MAX_ENTRIES`]); this ceiling isolates the two limits so a busy
/// relay cannot keep months of history just because it never reached the row
/// cap. `retention_days` is clamped to
/// `AUDIT_RETENTION_DAYS_MIN..=AUDIT_RETENTION_DAYS_MAX`; a zero or out-of-range
/// value therefore cannot silently disable cleanup. The row-count cap still
/// applies on insert.
pub(crate) fn sweep_expired_audit(
    connection: &Connection,
    now_ms: u64,
    retention_days: u64,
) -> Result<usize, StoreError> {
    let retention_days = retention_days.clamp(AUDIT_RETENTION_DAYS_MIN, AUDIT_RETENTION_DAYS_MAX);
    let retention_ms = retention_days.saturating_mul(DAY_MS);
    let now = i64::try_from(now_ms).unwrap_or(i64::MAX);
    let retention_ms = i64::try_from(retention_ms).unwrap_or(i64::MAX);
    let cutoff = now.saturating_sub(retention_ms);
    let swept = connection.execute(
        "DELETE FROM audit_log
         WHERE id IN (
             SELECT id FROM audit_log
             WHERE created_at < ?1
             ORDER BY created_at ASC, id ASC
             LIMIT ?2
         )",
        params![cutoff, i64::try_from(AUDIT_SWEEP_LIMIT).unwrap_or(i64::MAX)],
    )?;
    if swept > 0 {
        refresh_audit_anchor(connection)?;
    }
    Ok(swept)
}

/// Returns one identity's active wake endpoint. The URL is capability material
/// and must only be used by the outbound push sender.
pub(crate) fn push_endpoint(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<Option<StoredPushEndpoint>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT endpoint FROM push_endpoints WHERE syna_id = ?1",
            params![syna_id.to_hex()],
            |row| {
                Ok(StoredPushEndpoint {
                    endpoint: row.get(0)?,
                })
            },
        )
        .optional()?)
}

/// Deletes an identity's wake endpoint. Returns whether a row was removed.
pub(crate) fn delete_push_endpoint(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<bool, StoreError> {
    Ok(connection.execute(
        "DELETE FROM push_endpoints WHERE syna_id = ?1",
        params![syna_id.to_hex()],
    )? > 0)
}

/// Records a successful wake POST and clears the consecutive-failure streak.
pub(crate) fn record_push_success(
    connection: &Connection,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<(), StoreError> {
    connection.execute(
        "UPDATE push_endpoints
         SET last_success_at = ?2, first_failure_at = NULL, failure_count = 0
         WHERE syna_id = ?1",
        params![syna_id.to_hex(), now_ms as i64],
    )?;
    Ok(())
}

/// Records a failed wake POST. Failures never affect queued message delivery.
///
/// A single transient failure only increments diagnostics. The endpoint row is
/// retired after [`PUSH_RETIRE_FAILURE_COUNT`] consecutive failures or when the
/// current failure streak is older than [`PUSH_RETIRE_FAILURE_AGE_MS`]; the
/// client must then register again.
pub(crate) fn record_push_failure(
    connection: &Connection,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<(), StoreError> {
    let now = i64::try_from(now_ms).unwrap_or(i64::MAX);
    let transaction = connection.unchecked_transaction()?;
    transaction.execute(
        "UPDATE push_endpoints
         SET last_failure_at = ?2,
             first_failure_at = COALESCE(first_failure_at, ?2),
             failure_count = failure_count + 1
         WHERE syna_id = ?1",
        params![syna_id.to_hex(), now],
    )?;
    let streak: Option<(i64, Option<i64>)> = transaction
        .query_row(
            "SELECT failure_count, first_failure_at
             FROM push_endpoints WHERE syna_id = ?1",
            params![syna_id.to_hex()],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    if let Some((failure_count, first_failure_at)) = streak {
        let failed_since = first_failure_at
            .map(|value| now_ms.saturating_sub(u64::try_from(value).unwrap_or(now_ms)))
            .unwrap_or(0);
        if failure_count >= PUSH_RETIRE_FAILURE_COUNT || failed_since >= PUSH_RETIRE_FAILURE_AGE_MS
        {
            transaction.execute(
                "DELETE FROM push_endpoints WHERE syna_id = ?1",
                params![syna_id.to_hex()],
            )?;
        }
    }
    transaction.commit()?;
    Ok(())
}

/// Bans an identity and deletes every bearer token it currently holds.
///
/// Returns `true` when this call created the ban and `false` when the identity
/// was already banned. Repeating a ban never changes the original reason or
/// timestamp. The owner role is rejected defensively here as well as in the
/// API so no code path can persist a ban for the server owner.
pub(crate) fn ban_identity(
    connection: &mut Connection,
    syna_id: SynaId,
    banned_by: SynaId,
    reason: Option<&str>,
    now_ms: u64,
) -> Result<bool, StoreError> {
    if reason.is_some_and(|value| value.chars().count() > BAN_REASON_MAX_CHARS) {
        return Err(StoreError::BanReasonTooLong);
    }
    let transaction = connection.transaction()?;
    let owner_count: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM identities WHERE syna_id = ?1 AND role = 'owner'",
        params![syna_id.to_hex()],
        |row| row.get(0),
    )?;
    if owner_count > 0 {
        return Err(StoreError::OwnerCannotBeBanned);
    }
    // A group with other members cannot be left without an owner, so it blocks
    // a ban until the relay owner archives it. A self-created solo group is not
    // a shield: the owner is not denying anyone else service.
    let owned_groups: i64 = transaction.query_row(
        "SELECT COUNT(*)
         FROM group_members m
         JOIN groups g ON g.group_id = m.group_id
         WHERE m.syna_id = ?1 AND m.role = 1 AND g.archived_at IS NULL
           AND (SELECT COUNT(*) FROM group_members x WHERE x.group_id = g.group_id) > 1",
        params![syna_id.to_hex()],
        |row| row.get(0),
    )?;
    if owned_groups > 0 {
        return Err(StoreError::GroupOwnerCannotBeBanned);
    }
    let inserted = transaction.execute(
        "INSERT INTO bans (syna_id, banned_by, created_at, reason)
         VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT(syna_id) DO NOTHING",
        params![
            syna_id.to_hex(),
            banned_by.to_hex(),
            i64::try_from(now_ms).unwrap_or(i64::MAX),
            reason
        ],
    )? > 0;
    // A ban takes effect immediately even if a token row was created by a
    // racing authentication or by an older build before the upgrade.
    delete_tokens_for_identity(&transaction, syna_id)?;
    // A banned identity receives no wake notifications while the ban is active.
    transaction.execute(
        "DELETE FROM push_endpoints WHERE syna_id = ?1",
        params![syna_id.to_hex()],
    )?;
    // A repeat ban is idempotent and does not add another audit history row.
    if inserted {
        insert_audit(
            &transaction,
            banned_by,
            AUDIT_BAN_CREATE,
            Some(&syna_id.to_hex()),
            None,
            now_ms,
        )?;
    }
    transaction.commit()?;
    Ok(inserted)
}

/// Removes a ban. Returns false when the identifier was not banned.
pub(crate) fn unban_identity(
    connection: &Connection,
    actor: SynaId,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<bool, StoreError> {
    let transaction = connection.unchecked_transaction()?;
    let removed = transaction.execute(
        "DELETE FROM bans WHERE syna_id = ?1",
        params![syna_id.to_hex()],
    )? > 0;
    if removed {
        insert_audit(
            &transaction,
            actor,
            AUDIT_BAN_REMOVE,
            Some(&syna_id.to_hex()),
            None,
            now_ms,
        )?;
    }
    transaction.commit()?;
    Ok(removed)
}

/// Returns whether an identity is currently banned.
pub(crate) fn is_banned(connection: &Connection, syna_id: SynaId) -> Result<bool, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM bans WHERE syna_id = ?1",
        params![syna_id.to_hex()],
        |row| row.get(0),
    )?;
    Ok(count > 0)
}

/// Lists bans newest first without exposing any state beyond the stored row.
pub(crate) fn list_bans(connection: &Connection) -> Result<Vec<StoredBan>, StoreError> {
    let mut statement = connection.prepare(
        "SELECT syna_id, banned_by, created_at, reason
         FROM bans
         ORDER BY created_at DESC, syna_id ASC
         LIMIT 1000",
    )?;
    let rows = statement.query_map([], |row| {
        Ok((
            row.get::<_, String>(0)?,
            row.get::<_, String>(1)?,
            row.get::<_, i64>(2)?,
            row.get::<_, Option<String>>(3)?,
        ))
    })?;
    let mut bans = Vec::new();
    for row in rows {
        let (syna_id, banned_by, created_at, reason) = row?;
        bans.push(StoredBan {
            syna_id,
            banned_by,
            created_at: u64::try_from(created_at).map_err(|_| StoreError::Conflict)?,
            reason,
        });
    }
    Ok(bans)
}

/// Returns the owner-visible member directory, oldest identity first.
///
/// The bundle is parsed by the API to expose only signed profile metadata.
/// The hard limit keeps one owner request bounded even on a long-lived relay.
pub(crate) fn list_server_members(
    connection: &Connection,
) -> Result<Vec<StoredServerMember>, StoreError> {
    let mut statement = connection.prepare(
        "SELECT syna_id, role, created_at
         FROM identities
         ORDER BY created_at ASC, syna_id ASC
         LIMIT 1000",
    )?;
    let rows = statement.query_map([], |row| {
        Ok((
            row.get::<_, String>(0)?,
            row.get::<_, String>(1)?,
            row.get::<_, i64>(2)?,
        ))
    })?;
    let mut members = Vec::new();
    for row in rows {
        let (syna_id, role, created_at) = row?;
        members.push(StoredServerMember {
            syna_id,
            role,
            created_at: u64::try_from(created_at).map_err(|_| StoreError::Conflict)?,
        });
    }
    Ok(members)
}

/// Queues an envelope and returns its per-mailbox sequence.
///
/// Idempotency is scoped to `(mailbox_id, sender_tag, envelope_id)`. A retry from
/// the same sender with identical envelope bytes wins over quota checks so that
/// it can always recover its original sequence. The idempotency key bytes count
/// toward the mailbox byte quota.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn send(
    connection: &mut Connection,
    mailbox_id: SynaId,
    sender: SynaId,
    envelope_id: &str,
    envelope: &[u8],
    now_ms: u64,
) -> Result<u64, StoreError> {
    send_inner(
        connection,
        mailbox_id,
        sender,
        envelope_id,
        envelope,
        now_ms,
        EnvelopeQueueLimits::DEFAULT,
        MAX_ENVELOPE_BYTES,
        None,
    )
}

/// Sends with an explicit per-envelope byte ceiling.
///
/// The HTTP layer uses this for v2 envelopes, whose routing and sealed-header
/// framing sit on top of the same 1 MiB body bucket. The default [`send`] keeps
/// the v1 ceiling for every existing caller.
pub(crate) fn send_capped(
    connection: &mut Connection,
    mailbox_id: SynaId,
    sender: SynaId,
    envelope_id: &str,
    envelope: &[u8],
    now_ms: u64,
    max_envelope_bytes: usize,
) -> Result<u64, StoreError> {
    send_inner(
        connection,
        mailbox_id,
        sender,
        envelope_id,
        envelope,
        now_ms,
        EnvelopeQueueLimits::DEFAULT,
        max_envelope_bytes,
        None,
    )
}

/// Sealed-delivery token lifetime (MET-07).
pub(crate) const SEALED_TOKEN_TTL_MS: u64 = 7 * 24 * 60 * 60 * 1_000;
/// Maximum active unused sealed tokens per recipient.
pub(crate) const SEALED_TOKEN_MAX_ACTIVE: usize = 200;
/// Maximum tokens issued by one request.
pub(crate) const SEALED_TOKEN_MAX_ISSUE: usize = 20;

/// Issues single-use sealed-delivery tokens for `mailbox_id`.
///
/// Only the SHA-256 of each raw token is stored. The raw tokens are returned
/// once so the recipient can hand them to contacts over an authenticated
/// channel; a relay database dump cannot mint a delivery.
pub(crate) fn issue_sealed_tokens(
    connection: &mut Connection,
    mailbox_id: SynaId,
    count: usize,
    now_ms: u64,
) -> Result<(Vec<Vec<u8>>, u64), StoreError> {
    if count == 0 || count > SEALED_TOKEN_MAX_ISSUE {
        return Err(StoreError::SealedTokenQuota);
    }
    let expires_at = now_ms.saturating_add(SEALED_TOKEN_TTL_MS);
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    transaction.execute(
        "DELETE FROM sealed_tokens WHERE expires_at <= ?1",
        params![now_ms as i64],
    )?;
    let active: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM sealed_tokens
         WHERE mailbox_id = ?1 AND used_at IS NULL AND expires_at > ?2",
        params![mailbox_id.to_hex(), now_ms as i64],
        |row| row.get(0),
    )?;
    if usize::try_from(active)
        .unwrap_or(usize::MAX)
        .saturating_add(count)
        > SEALED_TOKEN_MAX_ACTIVE
    {
        return Err(StoreError::SealedTokenQuota);
    }
    let mut tokens = Vec::with_capacity(count);
    for _ in 0..count {
        let token = random_bytes::<32>()?;
        let hash = sha256(&token);
        transaction.execute(
            "INSERT INTO sealed_tokens
                (token_hash, mailbox_id, created_at, expires_at)
             VALUES (?1, ?2, ?3, ?4)",
            params![
                hash.as_slice(),
                mailbox_id.to_hex(),
                now_ms as i64,
                expires_at as i64
            ],
        )?;
        tokens.push(token.to_vec());
    }
    transaction.commit()?;
    Ok((tokens, expires_at))
}

/// Revokes all unused sealed tokens for `mailbox_id` (blocking a sender).
pub(crate) fn revoke_sealed_tokens(
    connection: &mut Connection,
    mailbox_id: SynaId,
    now_ms: u64,
) -> Result<usize, StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    transaction.execute(
        "DELETE FROM sealed_tokens WHERE expires_at <= ?1",
        params![now_ms as i64],
    )?;
    let removed = transaction.execute(
        "DELETE FROM sealed_tokens WHERE mailbox_id = ?1 AND used_at IS NULL",
        params![mailbox_id.to_hex()],
    )?;
    transaction.commit()?;
    Ok(removed)
}

fn sweep_expired_sealed_tokens(connection: &Connection, now_ms: u64) -> Result<(), StoreError> {
    connection.execute(
        "DELETE FROM sealed_tokens WHERE expires_at <= ?1",
        params![now_ms as i64],
    )?;
    Ok(())
}

/// Accepts one sealed delivery using a recipient-issued single-use token.
///
/// The envelope is stored under a token-derived tag (`sealed:<hash>`), never
/// the sender's tag. A retry of the exact used token + envelope id returns the
/// original sequence; any other reuse is rejected.
pub(crate) fn send_sealed_capped(
    connection: &mut Connection,
    mailbox_id: SynaId,
    token: &[u8; 32],
    envelope_id: &str,
    envelope: &[u8],
    now_ms: u64,
    max_envelope_bytes: usize,
) -> Result<u64, StoreError> {
    if envelope.len() > max_envelope_bytes {
        return Err(StoreError::EnvelopeTooLarge);
    }
    if envelope_id.is_empty() || envelope_id.len() > MAX_ENVELOPE_ID_BYTES {
        return Err(StoreError::EnvelopeIdInvalid);
    }
    let token_hash = sha256(token);
    let sealed_tag = format!("sealed:{}", hex(&token_hash));
    sweep_expired_sealed_tokens(connection, now_ms)?;
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let row: Option<(String, i64, Option<i64>, Option<String>)> = transaction
        .query_row(
            "SELECT mailbox_id, expires_at, used_at, used_envelope_id
             FROM sealed_tokens WHERE token_hash = ?1",
            params![token_hash.as_slice()],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
        )
        .optional()?;
    let Some((owner, expires_at, _used_at, used_envelope_id)) = row else {
        return Err(StoreError::SealedTokenInvalid);
    };
    if owner != mailbox_id.to_hex() || expires_at <= now_ms as i64 {
        return Err(StoreError::SealedTokenInvalid);
    }
    if let Some(used_id) = used_envelope_id {
        if used_id != envelope_id {
            return Err(StoreError::SealedTokenUsed);
        }
        let existing: Option<(i64, Vec<u8>)> = transaction
            .query_row(
                "SELECT seq, envelope FROM envelopes
                 WHERE mailbox_id = ?1 AND sender_tag = ?2 AND envelope_id = ?3",
                params![mailbox_id.to_hex(), sealed_tag, envelope_id],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .optional()?;
        if let Some((seq, existing_bytes)) = existing {
            transaction.commit()?;
            if existing_bytes == envelope {
                return u64::try_from(seq).map_err(|_| StoreError::Conflict);
            }
            return Err(StoreError::EnvelopeIdConflict);
        }
        return Err(StoreError::SealedTokenUsed);
    }
    transaction.execute(
        "UPDATE sealed_tokens SET used_at = ?1, used_envelope_id = ?2
         WHERE token_hash = ?3 AND used_at IS NULL",
        params![now_ms as i64, envelope_id, token_hash.as_slice()],
    )?;
    transaction.commit()?;
    let result = send_inner(
        connection,
        mailbox_id,
        mailbox_id,
        envelope_id,
        envelope,
        now_ms,
        EnvelopeQueueLimits::DEFAULT,
        max_envelope_bytes,
        Some(&sealed_tag),
    );
    if result.is_err() {
        let _ = connection.execute(
            "UPDATE sealed_tokens SET used_at = NULL, used_envelope_id = NULL
             WHERE token_hash = ?1 AND used_envelope_id = ?2",
            params![token_hash.as_slice(), envelope_id],
        );
    }
    result
}

#[cfg(test)]
fn send_with_limits(
    connection: &mut Connection,
    mailbox_id: SynaId,
    sender: SynaId,
    envelope_id: &str,
    envelope: &[u8],
    now_ms: u64,
    limits: EnvelopeQueueLimits,
) -> Result<u64, StoreError> {
    send_inner(
        connection,
        mailbox_id,
        sender,
        envelope_id,
        envelope,
        now_ms,
        limits,
        MAX_ENVELOPE_BYTES,
        None,
    )
}

#[allow(clippy::too_many_arguments)]
fn send_inner(
    connection: &mut Connection,
    mailbox_id: SynaId,
    sender: SynaId,
    envelope_id: &str,
    envelope: &[u8],
    now_ms: u64,
    limits: EnvelopeQueueLimits,
    max_envelope_bytes: usize,
    sender_tag_override: Option<&str>,
) -> Result<u64, StoreError> {
    if envelope.len() > max_envelope_bytes {
        return Err(StoreError::EnvelopeTooLarge);
    }
    if envelope_id.is_empty() || envelope_id.len() > MAX_ENVELOPE_ID_BYTES {
        return Err(StoreError::EnvelopeIdInvalid);
    }
    let expires_at = now_ms.saturating_add(ENVELOPE_TTL_MS);
    let sender_tag = match sender_tag_override {
        Some(tag) => tag.to_owned(),
        None => load_sender_tag_key(connection)?.tag(sender),
    };
    sweep_expired_envelopes(connection, now_ms)?;
    let transaction = connection.transaction()?;
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
        params![mailbox_id.to_hex()],
        |row| row.get(0),
    )?;
    if exists == 0 {
        return Err(StoreError::NotFound);
    }
    let existing: Option<(i64, Vec<u8>)> = transaction
        .query_row(
            "SELECT seq, envelope FROM envelopes
             WHERE mailbox_id = ?1 AND sender_tag = ?2 AND envelope_id = ?3",
            params![mailbox_id.to_hex(), sender_tag, envelope_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    if let Some((existing_seq, existing_envelope)) = existing {
        transaction.commit()?;
        if existing_envelope == envelope {
            return Ok(existing_seq as u64);
        }
        return Err(StoreError::EnvelopeIdConflict);
    }
    let (queued, used): (i64, i64) = transaction.query_row(
        "SELECT COUNT(*), COALESCE(SUM(LENGTH(envelope) + LENGTH(envelope_id)), 0)
         FROM envelopes WHERE mailbox_id = ?1 AND expires_at > ?2",
        params![mailbox_id.to_hex(), now_ms as i64],
        |row| Ok((row.get(0)?, row.get(1)?)),
    )?;
    let queued = u64::try_from(queued).unwrap_or(u64::MAX);
    let used = u64::try_from(used).unwrap_or(u64::MAX);
    let envelope_len = u64::try_from(envelope.len())
        .unwrap_or(u64::MAX)
        .saturating_add(u64::try_from(envelope_id.len()).unwrap_or(u64::MAX));
    if queued >= limits.max_envelopes || used.saturating_add(envelope_len) > limits.max_bytes {
        return Err(StoreError::MailboxQuotaExceeded);
    }
    let next_seq: i64 = transaction.query_row(
        "SELECT next_seq FROM mailboxes WHERE syna_id = ?1",
        params![mailbox_id.to_hex()],
        |row| row.get(0),
    )?;
    transaction.execute(
        "INSERT INTO envelopes
            (mailbox_id, seq, envelope_id, sender_tag, envelope, received_at, expires_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
        params![
            mailbox_id.to_hex(),
            next_seq,
            envelope_id,
            sender_tag,
            envelope,
            now_ms as i64,
            expires_at as i64
        ],
    )?;
    transaction.execute(
        "UPDATE mailboxes SET next_seq = ?1 WHERE syna_id = ?2",
        params![next_seq + 1, mailbox_id.to_hex()],
    )?;
    transaction.commit()?;
    Ok(next_seq as u64)
}

/// Returns the sequence of an unexpired envelope for an idempotent retry.
#[cfg(test)]
pub(crate) fn envelope_seq(
    connection: &Connection,
    mailbox_id: SynaId,
    sender: SynaId,
    envelope_id: &str,
    now_ms: u64,
) -> Result<Option<u64>, StoreError> {
    let sender_tag = load_sender_tag_key(connection)?.tag(sender);
    let seq: Option<i64> = connection
        .query_row(
            "SELECT seq FROM envelopes
             WHERE mailbox_id = ?1 AND sender_tag = ?2 AND envelope_id = ?3 AND expires_at > ?4",
            params![mailbox_id.to_hex(), sender_tag, envelope_id, now_ms as i64],
            |row| row.get(0),
        )
        .optional()?;
    Ok(seq.map(|seq| seq as u64))
}

/// Fetches unexpired queued envelopes after a sequence cursor with the default
/// 4 MiB page budget.
pub(crate) fn fetch(
    connection: &Connection,
    mailbox_id: SynaId,
    after_seq: u64,
    limit: u32,
    now_ms: u64,
) -> Result<Vec<StoredEnvelope>, StoreError> {
    fetch_bounded(
        connection,
        mailbox_id,
        after_seq,
        limit,
        MAX_FETCH_PAGE_BYTES,
        now_ms,
    )
}

/// Fetches unexpired queued envelopes after a sequence cursor, stopping before
/// the accumulated ciphertext bytes would exceed `max_bytes`.
pub(crate) fn fetch_bounded(
    connection: &Connection,
    mailbox_id: SynaId,
    after_seq: u64,
    limit: u32,
    max_bytes: u64,
    now_ms: u64,
) -> Result<Vec<StoredEnvelope>, StoreError> {
    sweep_expired_envelopes(connection, now_ms)?;
    let mut statement = connection.prepare(
        "SELECT seq, envelope, received_at FROM (
             SELECT seq, envelope, received_at,
                    SUM(length(envelope) + length(envelope_id))
                        OVER (ORDER BY seq ASC) AS running_bytes
             FROM envelopes
             WHERE mailbox_id = ?1 AND seq > ?2 AND expires_at > ?4
         )
         WHERE running_bytes <= ?5
         ORDER BY seq ASC LIMIT ?3",
    )?;
    let rows = statement.query_map(
        params![
            mailbox_id.to_hex(),
            after_seq as i64,
            i64::from(limit),
            now_ms as i64,
            i64::try_from(max_bytes).unwrap_or(i64::MAX)
        ],
        |row| {
            Ok(StoredEnvelope {
                seq: row.get::<_, i64>(0)? as u64,
                envelope: row.get(1)?,
                received_at: row.get::<_, i64>(2)? as u64,
            })
        },
    )?;
    let mut output = Vec::new();
    for row in rows {
        output.push(row?);
    }
    Ok(output)
}

/// Aggregate count of queued (unexpired is not required here; rows present)
/// ciphertext envelopes. Used only by the OPS-10 metrics document; returns a
/// plain number with no per-mailbox detail.
pub(crate) fn queued_envelopes_count(connection: &Connection) -> Result<u64, StoreError> {
    let count: i64 =
        connection.query_row("SELECT COUNT(*) FROM envelopes", [], |row| row.get(0))?;
    Ok(u64::try_from(count).unwrap_or(0))
}

/// Aggregate bytes of retained group ciphertext across every group. Used only
/// by OPS-10; never exposes per-group or per-sender detail.
pub(crate) fn group_log_total_bytes(connection: &Connection) -> Result<u64, StoreError> {
    let bytes: i64 = connection.query_row(
        "SELECT COALESCE(SUM(bytes), 0) FROM group_log_usage",
        [],
        |row| row.get(0),
    )?;
    Ok(u64::try_from(bytes).unwrap_or(0))
}

/// Deletes at most [`ENVELOPE_SWEEP_LIMIT`] expired queued envelopes.
pub(crate) fn sweep_expired_envelopes(
    connection: &Connection,
    now_ms: u64,
) -> Result<usize, StoreError> {
    Ok(connection.execute(
        "DELETE FROM envelopes WHERE rowid IN (
             SELECT rowid FROM envelopes WHERE expires_at <= ?1
             ORDER BY expires_at ASC, rowid ASC LIMIT ?2
         )",
        params![now_ms as i64, ENVELOPE_SWEEP_LIMIT as i64],
    )?)
}

/// Prunes old revoked/expired member invites in one bounded batch.
pub(crate) fn sweep_expired_invites(
    connection: &Connection,
    now_ms: u64,
) -> Result<usize, StoreError> {
    let cutoff = now_ms.saturating_sub(INVITE_RETENTION_MS);
    Ok(connection.execute(
        "DELETE FROM invites WHERE invite_id IN (
             SELECT invite_id FROM invites
             WHERE (revoked_at IS NOT NULL OR expires_at <= ?1)
               AND created_at <= ?2
             ORDER BY created_at ASC, invite_id ASC LIMIT ?3
         )",
        params![now_ms as i64, cutoff as i64, INVITE_SWEEP_LIMIT as i64],
    )?)
}

/// Prunes old revoked/expired group invites in one bounded batch.
pub(crate) fn sweep_expired_group_invites(
    connection: &Connection,
    now_ms: u64,
) -> Result<usize, StoreError> {
    let cutoff = now_ms.saturating_sub(INVITE_RETENTION_MS);
    Ok(connection.execute(
        "DELETE FROM group_invites WHERE invite_id IN (
             SELECT invite_id FROM group_invites
             WHERE (revoked_at IS NOT NULL OR expires_at <= ?1)
               AND created_at <= ?2
             ORDER BY created_at ASC, invite_id ASC LIMIT ?3
         )",
        params![now_ms as i64, cutoff as i64, INVITE_SWEEP_LIMIT as i64],
    )?)
}

/// Prunes old decided group join requests in one bounded batch.
///
/// The retention clock starts at the decision time, so a request that sat
/// pending for a long time is not deleted immediately after it is decided.
pub(crate) fn sweep_group_join_requests(
    connection: &Connection,
    now_ms: u64,
) -> Result<usize, StoreError> {
    let cutoff = now_ms.saturating_sub(INVITE_RETENTION_MS);
    Ok(connection.execute(
        "DELETE FROM group_join_requests WHERE request_id IN (
             SELECT request_id FROM group_join_requests
             WHERE status != 'pending'
               AND COALESCE(decided_at, created_at) <= ?1
             ORDER BY COALESCE(decided_at, created_at) ASC, request_id ASC LIMIT ?2
         )",
        params![cutoff as i64, GROUP_JOIN_SWEEP_LIMIT as i64],
    )?)
}

/// Acknowledges all envelopes up to and including `up_to_seq`.
pub(crate) fn ack(
    connection: &Connection,
    mailbox_id: SynaId,
    up_to_seq: u64,
) -> Result<usize, StoreError> {
    Ok(connection.execute(
        "DELETE FROM envelopes WHERE mailbox_id = ?1 AND seq <= ?2",
        params![mailbox_id.to_hex(), up_to_seq as i64],
    )?)
}

/// Configures the aggregate per-identity storage trigger limit for this
/// database. The value is stored in SQLite so the triggers enforce it
/// atomically with each insert.
pub(crate) fn configure_identity_storage_limit(
    connection: &Connection,
    bytes: u64,
) -> Result<(), StoreError> {
    connection.execute(
        "INSERT INTO storage_config (key, value) VALUES ('identity_storage_bytes', ?1)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        params![i64::try_from(bytes).unwrap_or(i64::MAX)],
    )?;
    Ok(())
}

/// Returns the current aggregate ledger value for one identity.
///
/// Group message bytes are held under the caller's sender tag in the separate
/// ledger, so both totals are summed without storing the Syna ID beside a group
/// row.
pub(crate) fn identity_storage_used(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<u64, StoreError> {
    let sender_tag = load_sender_tag_key(connection)?.tag(syna_id);
    let used: i64 = connection.query_row(
        "SELECT COALESCE((SELECT used_bytes FROM storage_ledger WHERE syna_id = ?1), 0)
                  + COALESCE((SELECT used_bytes FROM storage_sender_ledger
                              WHERE sender_tag = ?2), 0)",
        params![syna_id.to_hex(), sender_tag],
        |row| row.get(0),
    )?;
    Ok(u64::try_from(used).unwrap_or(u64::MAX))
}

/// Deletes at most [`BLOB_SWEEP_LIMIT`] expired blob rows and grants, returning
/// blob IDs whose backing files should be removed best-effort by the caller.
pub(crate) fn sweep_expired_blobs(
    connection: &Connection,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let transaction = connection.unchecked_transaction()?;
    let expired = {
        let mut statement = transaction.prepare(
            "SELECT id FROM blobs WHERE expires_at <= ?1
             ORDER BY expires_at ASC, id ASC LIMIT ?2",
        )?;
        let rows = statement.query_map(params![now_ms as i64, BLOB_SWEEP_LIMIT as i64], |row| {
            row.get::<_, String>(0)
        })?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    if !expired.is_empty() {
        let placeholders = std::iter::repeat_n("?", expired.len())
            .collect::<Vec<_>>()
            .join(",");
        let sql = |table: &str| format!("DELETE FROM {table} WHERE blob_id IN ({placeholders})");
        let parameters = rusqlite::params_from_iter(expired.iter());
        transaction.execute(&sql("blob_chunks"), parameters)?;
        let parameters = rusqlite::params_from_iter(expired.iter());
        transaction.execute(&sql("blob_grants"), parameters)?;
        let parameters = rusqlite::params_from_iter(expired.iter());
        transaction.execute(
            &format!("DELETE FROM blobs WHERE id IN ({placeholders})"),
            parameters,
        )?;
    }
    transaction.commit()?;
    Ok(expired)
}

/// Reserves blob metadata after checking the owner's reserved+committed quota
/// and live reservation count.
pub(crate) fn reserve_blob(
    connection: &mut Connection,
    reservation: &BlobReservation<'_>,
) -> Result<(), StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let owner = reservation.owner.to_hex();
    let used: i64 = transaction.query_row(
        "SELECT COALESCE(SUM(max(ciphertext_size, 4096)), 0) FROM blobs WHERE owner = ?1",
        params![owner],
        |row| row.get(0),
    )?;
    let used = u64::try_from(used).unwrap_or(u64::MAX);
    let charged = reservation.ciphertext_size.max(BLOB_MIN_ACCOUNTING_BYTES);
    if used.saturating_add(charged) > BLOB_OWNER_QUOTA_BYTES {
        return Err(StoreError::BlobQuotaExceeded);
    }
    let live: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM blobs
         WHERE owner = ?1 AND state = 'reserved' AND expires_at > ?2",
        params![owner, reservation.created_at as i64],
        |row| row.get(0),
    )?;
    if live >= MAX_LIVE_BLOB_RESERVATIONS_PER_IDENTITY {
        return Err(StoreError::BlobReservationQuota);
    }
    transaction.execute(
        "INSERT INTO blobs
            (id, owner, ciphertext_size, state, upload_token_hash, created_at,
             expires_at, chunk_size, chunk_count, ciphertext_sha256, completed,
             completed_at)
         VALUES (?1, ?2, ?3, 'reserved', ?4, ?5, ?6, ?7, ?8, ?9, 0, NULL)",
        params![
            reservation.id,
            owner,
            i64::try_from(reservation.ciphertext_size).unwrap_or(i64::MAX),
            reservation.upload_token_hash.as_slice(),
            reservation.created_at as i64,
            reservation.expires_at as i64,
            reservation.chunk_size.map(i64::from),
            reservation.chunk_count.map(i64::from),
            reservation.ciphertext_hash.map(|hash| hash.as_slice())
        ],
    )?;
    transaction.commit()?;
    Ok(())
}

/// Returns whether a blob ID still has a live reservation or committed row.
///
/// The orphan-file sweep uses this to avoid removing a file while its database
/// row exists. The lookup is a primary-key hit and the sweep is bounded.
pub(crate) fn blob_reference_exists(connection: &Connection, id: &str) -> Result<bool, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM blobs WHERE id = ?1",
        params![id],
        |row| row.get(0),
    )?;
    Ok(count != 0)
}

/// Returns whether an avatar ID still has a row in the given scope.
pub(crate) fn avatar_reference_exists(
    connection: &Connection,
    scope: AvatarScope,
    avatar_id: &str,
) -> Result<bool, StoreError> {
    let table = match scope {
        AvatarScope::User => "avatars",
        AvatarScope::Group => "group_avatars",
        AvatarScope::Server => "server_avatars",
    };
    let count: i64 = connection.query_row(
        &format!("SELECT COUNT(*) FROM {table} WHERE avatar_id = ?1"),
        params![avatar_id],
        |row| row.get(0),
    )?;
    Ok(count != 0)
}

/// Loads reservation metadata for an upload attempt.
pub(crate) fn blob_upload(
    connection: &Connection,
    id: &str,
) -> Result<Option<BlobUpload>, StoreError> {
    let row: Option<BlobUploadRow> = connection
        .query_row(
            "SELECT owner, ciphertext_size, upload_token_hash, state, expires_at,
                    chunk_size, chunk_count, completed, ciphertext_sha256
             FROM blobs WHERE id = ?1",
            params![id],
            |row| {
                Ok((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                    row.get(6)?,
                    row.get(7)?,
                    row.get(8)?,
                ))
            },
        )
        .optional()?;
    let Some((
        owner,
        ciphertext_size,
        upload_token_hash,
        state,
        expires_at,
        chunk_size,
        chunk_count,
        completed,
        ciphertext_hash,
    )) = row
    else {
        return Ok(None);
    };
    let upload_token_hash = upload_token_hash
        .try_into()
        .map_err(|_| StoreError::Conflict)?;
    Ok(Some(BlobUpload {
        owner: SynaId::from_hex(&owner).map_err(|_| StoreError::Conflict)?,
        ciphertext_size: u64::try_from(ciphertext_size).map_err(|_| StoreError::Conflict)?,
        upload_token_hash,
        state,
        expires_at: u64::try_from(expires_at).map_err(|_| StoreError::Conflict)?,
        chunk_size: chunk_size
            .map(|value| u32::try_from(value).map_err(|_| StoreError::Conflict))
            .transpose()?,
        chunk_count: chunk_count
            .map(|value| u32::try_from(value).map_err(|_| StoreError::Conflict))
            .transpose()?,
        completed: completed != 0,
        ciphertext_hash: ciphertext_hash
            .map(|value| value.try_into().map_err(|_| StoreError::Conflict))
            .transpose()?,
    }))
}

/// Returns the received chunks for a blob in ascending index order.
pub(crate) fn blob_chunks(
    connection: &Connection,
    id: &str,
) -> Result<Vec<StoredBlobChunk>, StoreError> {
    let mut statement = connection.prepare(
        "SELECT chunk_index, chunk_sha256, size
         FROM blob_chunks WHERE blob_id = ?1 ORDER BY chunk_index",
    )?;
    let rows = statement.query_map(params![id], |row| {
        Ok((
            row.get::<_, i64>(0)?,
            row.get::<_, Vec<u8>>(1)?,
            row.get::<_, i64>(2)?,
        ))
    })?;
    let mut chunks = Vec::new();
    for row in rows {
        let (index, sha256, size) = row?;
        chunks.push(StoredBlobChunk {
            index: u32::try_from(index).map_err(|_| StoreError::Conflict)?,
            sha256: sha256.try_into().map_err(|_| StoreError::Conflict)?,
            size: u64::try_from(size).map_err(|_| StoreError::Conflict)?,
        });
    }
    Ok(chunks)
}

/// Loads one received chunk, if present.
pub(crate) fn blob_chunk(
    connection: &Connection,
    id: &str,
    index: u32,
) -> Result<Option<StoredBlobChunk>, StoreError> {
    let row: Option<(Vec<u8>, i64)> = connection
        .query_row(
            "SELECT chunk_sha256, size FROM blob_chunks
             WHERE blob_id = ?1 AND chunk_index = ?2",
            params![id, i64::from(index)],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    let Some((sha256, size)) = row else {
        return Ok(None);
    };
    Ok(Some(StoredBlobChunk {
        index,
        sha256: sha256.try_into().map_err(|_| StoreError::Conflict)?,
        size: u64::try_from(size).map_err(|_| StoreError::Conflict)?,
    }))
}

/// Records one received chunk. Returns false when the index already exists.
pub(crate) fn insert_blob_chunk(
    connection: &Connection,
    id: &str,
    index: u32,
    sha256: &[u8; 32],
    size: u64,
    received_at: u64,
) -> Result<bool, StoreError> {
    let changed = connection.execute(
        "INSERT OR IGNORE INTO blob_chunks
            (blob_id, chunk_index, chunk_sha256, size, received_at)
         VALUES (?1, ?2, ?3, ?4, ?5)",
        params![
            id,
            i64::from(index),
            sha256.as_slice(),
            i64::try_from(size).unwrap_or(i64::MAX),
            received_at as i64
        ],
    )?;
    Ok(changed == 1)
}

/// Deletes one received chunk row, used when its file fails an integrity check.
pub(crate) fn delete_blob_chunk(
    connection: &Connection,
    id: &str,
    index: u32,
) -> Result<bool, StoreError> {
    let changed = connection.execute(
        "DELETE FROM blob_chunks WHERE blob_id = ?1 AND chunk_index = ?2",
        params![id, i64::from(index)],
    )?;
    Ok(changed != 0)
}

/// Deletes every received chunk row for a blob after a whole-hash mismatch.
pub(crate) fn delete_blob_chunks(connection: &Connection, id: &str) -> Result<usize, StoreError> {
    Ok(connection.execute("DELETE FROM blob_chunks WHERE blob_id = ?1", params![id])?)
}

/// Cancels a blob reservation or deletes an ungranted committed blob.
///
/// The authorization check, grant check, and row deletions share one immediate
/// transaction so a concurrent grant cannot be deleted and a stale upload token
/// cannot race a completion. Deleting the `blobs` row releases the owner's
/// quota immediately. Backing files are removed best-effort by the caller after
/// this returns [`BlobCancelOutcome::Deleted`].
///
/// Policy: an upload token cancels only before completion. The owner's bearer
/// token may also delete a committed blob, but only while it has no grants. A
/// blob with any grant is never deleted by this path.
pub(crate) fn cancel_blob(
    connection: &mut Connection,
    id: &str,
    access: BlobCancelAccess<'_>,
) -> Result<BlobCancelOutcome, StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let row: Option<(String, Vec<u8>, String, i64)> = transaction
        .query_row(
            "SELECT owner, upload_token_hash, state, completed FROM blobs WHERE id = ?1",
            params![id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
        )
        .optional()?;
    let Some((owner_hex, upload_token_hash, state, completed)) = row else {
        return Ok(BlobCancelOutcome::NotFound);
    };
    let owner = SynaId::from_hex(&owner_hex).map_err(|_| StoreError::Conflict)?;
    let upload_token_caller = match access {
        BlobCancelAccess::Owner(caller) => {
            if caller != owner {
                return Ok(BlobCancelOutcome::Forbidden);
            }
            false
        }
        BlobCancelAccess::UploadToken(token_hash) => {
            if upload_token_hash.as_slice() != token_hash {
                return Ok(BlobCancelOutcome::Forbidden);
            }
            true
        }
    };
    let committed = state == "committed" || completed != 0;
    if committed && upload_token_caller {
        return Ok(BlobCancelOutcome::Committed);
    }
    let grants: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM blob_grants WHERE blob_id = ?1",
        params![id],
        |row| row.get(0),
    )?;
    if grants != 0 {
        return Ok(BlobCancelOutcome::Granted);
    }
    transaction.execute("DELETE FROM blob_chunks WHERE blob_id = ?1", params![id])?;
    transaction.execute("DELETE FROM blob_grants WHERE blob_id = ?1", params![id])?;
    transaction.execute("DELETE FROM blobs WHERE id = ?1", params![id])?;
    transaction.commit()?;
    Ok(BlobCancelOutcome::Deleted)
}

/// Marks an unexpired reserved blob as committed and complete.
///
/// An optional whole-ciphertext hash is persisted; an existing reservation
/// hash is never overwritten.
pub(crate) fn commit_blob(
    connection: &Connection,
    id: &str,
    now_ms: u64,
    ciphertext_hash: Option<&[u8; 32]>,
) -> Result<bool, StoreError> {
    let changed = connection.execute(
        "UPDATE blobs
         SET state = 'committed', completed = 1, completed_at = ?2,
             ciphertext_sha256 = COALESCE(ciphertext_sha256, ?3)
         WHERE id = ?1 AND state = 'reserved' AND expires_at > ?2",
        params![
            id,
            now_ms as i64,
            ciphertext_hash.map(|hash| hash.as_slice())
        ],
    )?;
    Ok(changed == 1)
}

/// Loads download metadata for a committed, unexpired blob.
pub(crate) fn blob_for_download(
    connection: &Connection,
    id: &str,
    caller: SynaId,
    now_ms: u64,
) -> Result<Option<BlobDownload>, StoreError> {
    let row: Option<(String, i64, i64)> = connection
        .query_row(
            "SELECT b.owner, b.ciphertext_size,
                    EXISTS (
                        SELECT 1 FROM blob_grants g
                        WHERE g.blob_id = b.id AND g.syna_id = ?2
                    )
             FROM blobs b
             WHERE b.id = ?1 AND b.state = 'committed' AND b.expires_at > ?3",
            params![id, caller.to_hex(), now_ms as i64],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()?;
    let Some((owner, ciphertext_size, granted)) = row else {
        return Ok(None);
    };
    Ok(Some(BlobDownload {
        owner: SynaId::from_hex(&owner).map_err(|_| StoreError::Conflict)?,
        ciphertext_size: u64::try_from(ciphertext_size).map_err(|_| StoreError::Conflict)?,
        granted: granted != 0,
    }))
}

/// Adds recipient grants to a committed blob owned by `owner`.
pub(crate) fn grant_blob(
    connection: &mut Connection,
    blob_id: &str,
    owner: SynaId,
    recipients: &[SynaId],
    now_ms: u64,
) -> Result<(), StoreError> {
    let transaction = connection.transaction()?;
    let row: Option<(String, String, i64)> = transaction
        .query_row(
            "SELECT owner, state, expires_at FROM blobs WHERE id = ?1",
            params![blob_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()?;
    let Some((stored_owner, state, expires_at)) = row else {
        return Err(StoreError::BlobNotFound);
    };
    if expires_at <= now_ms as i64 {
        return Err(StoreError::BlobNotFound);
    }
    if stored_owner != owner.to_hex() {
        return Err(StoreError::BlobForbidden);
    }
    if state != "committed" {
        return Err(StoreError::BlobNotCommitted);
    }
    for recipient in recipients {
        let exists: i64 = transaction.query_row(
            "SELECT COUNT(*) FROM mailboxes WHERE syna_id = ?1",
            params![recipient.to_hex()],
            |row| row.get(0),
        )?;
        if exists == 0 {
            return Err(StoreError::UnknownRecipient);
        }
    }
    for recipient in recipients {
        transaction.execute(
            "INSERT OR IGNORE INTO blob_grants (blob_id, syna_id) VALUES (?1, ?2)",
            params![blob_id, recipient.to_hex()],
        )?;
    }
    transaction.commit()?;
    Ok(())
}

/// Records a group member's consent to receive ownership of this group.
pub(crate) fn accept_group_transfer_consent(
    connection: &mut Connection,
    group_id: GroupId,
    target: SynaId,
    now_ms: u64,
) -> Result<(), StoreError> {
    let transaction = connection.transaction()?;
    let group_id_hex = group_id.to_hex();
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM groups WHERE group_id = ?1 AND archived_at IS NULL",
        params![group_id_hex],
        |row| row.get(0),
    )?;
    if exists == 0 {
        return Err(StoreError::GroupNotFound);
    }
    let member: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM group_members WHERE group_id = ?1 AND syna_id = ?2",
        params![group_id_hex, target.to_hex()],
        |row| row.get(0),
    )?;
    if member == 0 {
        return Err(StoreError::GroupNotFound);
    }
    transaction.execute(
        "INSERT INTO group_owner_consents (group_id, target, created_at, expires_at)
         VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT(group_id, target) DO UPDATE SET
             created_at = excluded.created_at,
             expires_at = excluded.expires_at",
        params![
            group_id_hex,
            target.to_hex(),
            now_ms as i64,
            now_ms.saturating_add(GROUP_TRANSFER_CONSENT_TTL_MS) as i64
        ],
    )?;
    transaction.commit()?;
    Ok(())
}

/// Consumes an unexpired ownership-transfer consent for `target`.
pub(crate) fn consume_group_transfer_consent(
    connection: &Connection,
    group_id: GroupId,
    target: SynaId,
    now_ms: u64,
) -> Result<bool, StoreError> {
    let removed = connection.execute(
        "DELETE FROM group_owner_consents
         WHERE group_id = ?1 AND target = ?2 AND expires_at > ?3",
        params![group_id.to_hex(), target.to_hex(), now_ms as i64],
    )?;
    Ok(removed > 0)
}

/// Archives a group after relay-owner recovery. Archived groups are invisible
/// to members, cannot accept new messages, and do not keep an owner behind the
/// group-owner ban shield. Ciphertext, invites, and pending join requests are
/// deleted; the membership rows and signed state remain as recovery evidence.
pub(crate) fn archive_group(
    connection: &mut Connection,
    group_id: GroupId,
    actor: SynaId,
    now_ms: u64,
) -> Result<GroupLeaveOutcome, StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    require_server_owner(&transaction, actor)?;
    let group_id_hex = group_id.to_hex();
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM groups WHERE group_id = ?1 AND archived_at IS NULL",
        params![group_id_hex],
        |row| row.get(0),
    )?;
    if exists == 0 {
        return Err(StoreError::GroupNotFound);
    }
    let avatar_ids = {
        let mut statement =
            transaction.prepare("SELECT avatar_id FROM group_avatars WHERE group_id = ?1")?;
        let rows = statement.query_map(params![group_id_hex], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    transaction.execute(
        "DELETE FROM group_avatars WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_messages WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_invites WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_join_requests WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_owner_consents WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "UPDATE groups SET archived_at = ?2 WHERE group_id = ?1 AND archived_at IS NULL",
        params![group_id_hex, now_ms as i64],
    )?;
    let metadata = format!("{{\"group_id\":\"{group_id_hex}\"}}");
    insert_audit(
        &transaction,
        actor,
        AUDIT_GROUP_ARCHIVE,
        Some(&group_id_hex),
        Some(&metadata),
        now_ms,
    )?;
    transaction.commit()?;
    Ok(GroupLeaveOutcome {
        group_deleted: false,
        avatar_ids,
    })
}

/// Verifies that a successor membership does not introduce an unregistered
/// identity and does not exceed the member cap.
///
/// `allow_existing` keeps compatibility with mirror rows created before relay
/// registration was enforced: an identity already in `group_members` may remain
/// even if its `identities` row is gone. A genuinely new member must exist.
fn verify_group_membership(
    transaction: &rusqlite::Transaction<'_>,
    group_id: &str,
    membership: &GroupMembership,
    allow_existing: bool,
    enforce_registered: bool,
) -> Result<(), StoreError> {
    if membership.members.len() > MAX_GROUP_MEMBERS {
        return Err(StoreError::GroupTooLarge);
    }
    if !enforce_registered {
        return Ok(());
    }
    for member in &membership.members {
        let syna_id = member.syna_id.to_hex();
        if allow_existing {
            let existing: i64 = transaction.query_row(
                "SELECT COUNT(*) FROM group_members
                 WHERE group_id = ?1 AND syna_id = ?2",
                params![group_id, syna_id],
                |row| row.get(0),
            )?;
            if existing != 0 {
                continue;
            }
        }
        let registered: i64 = transaction.query_row(
            "SELECT COUNT(*) FROM identities WHERE syna_id = ?1",
            params![syna_id],
            |row| row.get(0),
        )?;
        if registered == 0 {
            return Err(StoreError::UnknownGroupMember);
        }
    }
    Ok(())
}

/// Rechecks the caller's mirror role and the stored group revision inside the
/// same immediate transaction as a destructive group mutation.
fn verify_group_mutation_guard(
    transaction: &rusqlite::Transaction<'_>,
    group_id: &str,
    guard: &GroupMutationGuard,
) -> Result<(), StoreError> {
    let row: Option<(i64, i64, Vec<u8>)> = transaction
        .query_row(
            "SELECT epoch, revision, membership_hash FROM groups
             WHERE group_id = ?1 AND archived_at IS NULL",
            params![group_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()?;
    let Some((epoch, revision, membership_hash)) = row else {
        return Err(StoreError::GroupNotFound);
    };
    let expected_epoch = i64::try_from(guard.expected_epoch).map_err(|_| StoreError::Conflict)?;
    let expected_revision =
        i64::try_from(guard.expected_revision).map_err(|_| StoreError::Conflict)?;
    if epoch != expected_epoch
        || revision != expected_revision
        || membership_hash.as_slice() != guard.expected_membership_hash.as_slice()
    {
        return Err(StoreError::GroupChanged);
    }
    let role: Option<i64> = transaction
        .query_row(
            "SELECT role FROM group_members WHERE group_id = ?1 AND syna_id = ?2",
            params![group_id, guard.actor.to_hex()],
            |row| row.get(0),
        )
        .optional()?;
    let expected_role =
        i64::try_from(guard.actor_role.as_u64()).map_err(|_| StoreError::Conflict)?;
    if role != Some(expected_role) {
        return Err(StoreError::NotAuthorized);
    }
    Ok(())
}

/// Inserts a signed group state and its member routing rows atomically.
///
/// New members must already be registered on this relay. Existing mirror rows
/// are intentionally not revalidated by [`insert_group_checked`]; only a new
/// group is created through this path.
pub(crate) fn insert_group_checked(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: Option<&[u8]>,
    event_actor: Option<&str>,
    event_actor_public: Option<&[u8]>,
    updated_at: u64,
) -> Result<(), StoreError> {
    insert_group_with_policy(
        connection,
        membership,
        state,
        event,
        event_actor,
        event_actor_public,
        updated_at,
        true,
    )
}

/// Test-only convenience wrapper that skips relay-registration checks so the
/// storage layer can be exercised with synthetic identities.
#[cfg(test)]
pub(crate) fn insert_group(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: Option<&[u8]>,
    event_actor: Option<&str>,
    event_actor_public: Option<&[u8]>,
    updated_at: u64,
) -> Result<(), StoreError> {
    insert_group_with_policy(
        connection,
        membership,
        state,
        event,
        event_actor,
        event_actor_public,
        updated_at,
        false,
    )
}

#[allow(clippy::too_many_arguments)]
fn insert_group_with_policy(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: Option<&[u8]>,
    event_actor: Option<&str>,
    event_actor_public: Option<&[u8]>,
    updated_at: u64,
    enforce_registered_members: bool,
) -> Result<(), StoreError> {
    let owner = membership.owner().ok_or(StoreError::Conflict)?;
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let group_id = membership.group_id.to_hex();
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM groups WHERE group_id = ?1",
        params![group_id],
        |row| row.get(0),
    )?;
    if exists != 0 {
        return Err(StoreError::GroupExists);
    }
    // A slot is used only while the identity is the owner of a live group.
    // Deleting the group or transferring/leaving ownership frees it.
    let owned: i64 = transaction.query_row(
        "SELECT COUNT(*)
         FROM group_members m
         JOIN groups g ON g.group_id = m.group_id
         WHERE m.syna_id = ?1 AND m.role = ?2 AND g.archived_at IS NULL",
        params![
            owner.syna_id.to_hex(),
            i64::try_from(GroupRole::Owner.as_u64()).unwrap_or(i64::MAX)
        ],
        |row| row.get(0),
    )?;
    if owned >= MAX_GROUPS_OWNED_PER_IDENTITY {
        return Err(StoreError::GroupQuota);
    }
    verify_group_membership(
        &transaction,
        &group_id,
        membership,
        false,
        enforce_registered_members,
    )?;
    let membership_hash = membership
        .membership_hash()
        .map_err(|_| StoreError::Conflict)?;
    transaction.execute(
        "INSERT INTO groups
            (group_id, name, epoch, revision, membership_hash, state, updated_at,
             avatar_id, avatar_hash, event, event_actor, event_actor_public)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, NULL, NULL, ?8, ?9, ?10)",
        params![
            group_id,
            membership.name,
            i64::try_from(membership.epoch).unwrap_or(i64::MAX),
            i64::try_from(membership.revision).unwrap_or(i64::MAX),
            membership_hash.as_slice(),
            state,
            updated_at as i64,
            event,
            event_actor,
            event_actor_public
        ],
    )?;
    append_group_event(
        &transaction,
        &group_id,
        event,
        event_actor,
        event_actor_public,
        updated_at,
    )?;
    insert_group_members(&transaction, &group_id, membership)?;
    transaction.commit()?;
    Ok(())
}

/// The state a caller verified before a destructive group mutation.
///
/// Rechecking these values inside the mutation's immediate transaction closes a
/// race where the caller's role or the signed group state changes between the
/// API-layer authorization check and the write.
#[derive(Clone, Copy)]
pub(crate) struct GroupMutationGuard {
    pub expected_epoch: u64,
    pub expected_revision: u64,
    pub expected_membership_hash: [u8; 32],
    pub actor: SynaId,
    pub actor_role: GroupRole,
}

/// Replaces a group's signed state and member rows atomically with the caller's
/// pre-verified role and group revision rechecked inside the transaction.
#[allow(clippy::too_many_arguments)]
pub(crate) fn update_group_checked(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: Option<&[u8]>,
    event_actor: Option<&str>,
    event_actor_public: Option<&[u8]>,
    updated_at: u64,
    guard: &GroupMutationGuard,
) -> Result<Vec<String>, StoreError> {
    update_group_with_policy(
        connection,
        membership,
        state,
        event,
        event_actor,
        event_actor_public,
        updated_at,
        Some(guard),
    )
}

/// Test-only wrapper for storage tests with synthetic identities.
#[cfg(test)]
#[allow(clippy::too_many_arguments)]
pub(crate) fn update_group(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: Option<&[u8]>,
    event_actor: Option<&str>,
    event_actor_public: Option<&[u8]>,
    updated_at: u64,
) -> Result<Vec<String>, StoreError> {
    update_group_with_policy(
        connection,
        membership,
        state,
        event,
        event_actor,
        event_actor_public,
        updated_at,
        None,
    )
}

#[allow(clippy::too_many_arguments)]
fn update_group_with_policy(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: Option<&[u8]>,
    event_actor: Option<&str>,
    event_actor_public: Option<&[u8]>,
    updated_at: u64,
    guard: Option<&GroupMutationGuard>,
) -> Result<Vec<String>, StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let group_id = membership.group_id.to_hex();
    if let Some(guard) = guard {
        verify_group_mutation_guard(&transaction, &group_id, guard)?;
    }
    // Existing mirror members remain valid even if their identity row predates
    // relay registration; only members newly added by this state must exist.
    let enforce_registered_members = guard.is_some();
    verify_group_membership(
        &transaction,
        &group_id,
        membership,
        true,
        enforce_registered_members,
    )?;
    let membership_hash = membership
        .membership_hash()
        .map_err(|_| StoreError::Conflict)?;
    let changed = transaction.execute(
        "UPDATE groups
         SET name = ?1, epoch = ?2, revision = ?3, membership_hash = ?4,
             state = ?5, updated_at = ?6, avatar_id = ?7, avatar_hash = ?8,
             event = ?9, event_actor = ?10, event_actor_public = ?11
         WHERE group_id = ?12",
        params![
            membership.name,
            i64::try_from(membership.epoch).unwrap_or(i64::MAX),
            i64::try_from(membership.revision).unwrap_or(i64::MAX),
            membership_hash.as_slice(),
            state,
            updated_at as i64,
            membership.avatar.map(|avatar| hex(&avatar.id)),
            membership.avatar.map(|avatar| avatar.hash.to_vec()),
            event,
            event_actor,
            event_actor_public,
            group_id
        ],
    )?;
    if changed == 0 {
        return Err(StoreError::GroupNotFound);
    }
    append_group_event(
        &transaction,
        &group_id,
        event,
        event_actor,
        event_actor_public,
        updated_at,
    )?;
    transaction.execute(
        "DELETE FROM group_members WHERE group_id = ?1",
        params![group_id],
    )?;
    insert_group_members(&transaction, &group_id, membership)?;
    // Commit the new avatar row in the same transaction as the signed state,
    // then remove previous committed rows and return their file IDs.
    let removed_avatars = match membership.avatar {
        Some(avatar) => {
            let avatar_id = hex(&avatar.id);
            let committed = transaction.execute(
                "UPDATE group_avatars SET committed_at = ?1
                 WHERE avatar_id = ?2 AND group_id = ?3",
                params![updated_at as i64, avatar_id, group_id],
            )?;
            if committed == 0 {
                return Err(StoreError::AvatarInvalid);
            }
            let previous = {
                let mut statement = transaction.prepare(
                    "SELECT avatar_id FROM group_avatars
                     WHERE group_id = ?1 AND committed_at IS NOT NULL AND avatar_id != ?2",
                )?;
                let rows = statement
                    .query_map(params![group_id, avatar_id], |row| row.get::<_, String>(0))?;
                rows.collect::<Result<Vec<_>, _>>()?
            };
            for previous_id in &previous {
                transaction.execute(
                    "DELETE FROM group_avatars WHERE avatar_id = ?1",
                    params![previous_id],
                )?;
            }
            previous
        }
        None => {
            let previous = {
                let mut statement = transaction.prepare(
                    "SELECT avatar_id FROM group_avatars
                     WHERE group_id = ?1 AND committed_at IS NOT NULL",
                )?;
                let rows = statement.query_map(params![group_id], |row| row.get::<_, String>(0))?;
                rows.collect::<Result<Vec<_>, _>>()?
            };
            for previous_id in &previous {
                transaction.execute(
                    "DELETE FROM group_avatars WHERE avatar_id = ?1",
                    params![previous_id],
                )?;
            }
            previous
        }
    };
    transaction.commit()?;
    Ok(removed_avatars)
}

/// The result of committing a self-leave to the group mirror.
pub(crate) struct GroupLeaveOutcome {
    /// The group row was deleted because the successor state has no members.
    pub group_deleted: bool,
    /// Group avatar identifiers whose rows and files should be removed.
    pub avatar_ids: Vec<String>,
}

/// Commits a self-leave successor state and its member rows atomically.
///
/// A non-empty successor replaces the stored signed state and member mirror.
/// The terminal zero-member successor produced by a sole owner's leave deletes
/// the group row, member rows, and all pending group avatar rows instead. The
/// returned avatar IDs let the caller remove backing files best-effort after
/// the transaction commits.
#[allow(clippy::too_many_arguments)]
pub(crate) fn leave_group_checked(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: &[u8],
    event_actor: &str,
    event_actor_public: &[u8],
    updated_at: u64,
    guard: &GroupMutationGuard,
) -> Result<GroupLeaveOutcome, StoreError> {
    leave_group_with_policy(
        connection,
        membership,
        state,
        event,
        event_actor,
        event_actor_public,
        updated_at,
        Some(guard),
    )
}

/// Test-only wrapper for storage tests with synthetic identities.
#[cfg(test)]
pub(crate) fn leave_group(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: &[u8],
    event_actor: &str,
    event_actor_public: &[u8],
    updated_at: u64,
) -> Result<GroupLeaveOutcome, StoreError> {
    leave_group_with_policy(
        connection,
        membership,
        state,
        event,
        event_actor,
        event_actor_public,
        updated_at,
        None,
    )
}

#[allow(clippy::too_many_arguments)]
fn leave_group_with_policy(
    connection: &mut Connection,
    membership: &GroupMembership,
    state: &[u8],
    event: &[u8],
    event_actor: &str,
    event_actor_public: &[u8],
    updated_at: u64,
    guard: Option<&GroupMutationGuard>,
) -> Result<GroupLeaveOutcome, StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let group_id = membership.group_id.to_hex();
    if let Some(guard) = guard {
        verify_group_mutation_guard(&transaction, &group_id, guard)?;
    }
    let exists: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM groups WHERE group_id = ?1",
        params![group_id],
        |row| row.get(0),
    )?;
    if exists == 0 {
        return Err(StoreError::GroupNotFound);
    }
    if !membership.members.is_empty() {
        verify_group_membership(&transaction, &group_id, membership, true, guard.is_some())?;
    }

    if membership.members.is_empty() {
        let avatar_ids = {
            let mut statement = transaction.prepare(
                "SELECT avatar_id FROM group_avatars WHERE group_id = ?1 ORDER BY avatar_id",
            )?;
            let rows = statement.query_map(params![group_id], |row| row.get::<_, String>(0))?;
            rows.collect::<Result<Vec<_>, _>>()?
        };
        transaction.execute(
            "DELETE FROM group_avatars WHERE group_id = ?1",
            params![group_id],
        )?;
        transaction.execute(
            "DELETE FROM group_members WHERE group_id = ?1",
            params![group_id],
        )?;
        transaction.execute(
            "DELETE FROM group_messages WHERE group_id = ?1",
            params![group_id],
        )?;
        transaction.execute(
            "DELETE FROM group_event_log WHERE group_id = ?1",
            params![group_id],
        )?;
        transaction.execute(
            "DELETE FROM group_invites WHERE group_id = ?1",
            params![group_id],
        )?;
        transaction.execute(
            "DELETE FROM group_join_requests WHERE group_id = ?1",
            params![group_id],
        )?;
        transaction.execute(
            "DELETE FROM group_owner_consents WHERE group_id = ?1",
            params![group_id],
        )?;
        transaction.execute("DELETE FROM groups WHERE group_id = ?1", params![group_id])?;
        transaction.commit()?;
        return Ok(GroupLeaveOutcome {
            group_deleted: true,
            avatar_ids,
        });
    }

    let membership_hash = membership
        .membership_hash()
        .map_err(|_| StoreError::Conflict)?;
    let changed = transaction.execute(
        "UPDATE groups
         SET name = ?1, epoch = ?2, revision = ?3, membership_hash = ?4,
             state = ?5, updated_at = ?6, avatar_id = ?7, avatar_hash = ?8,
             event = ?9, event_actor = ?10, event_actor_public = ?11
         WHERE group_id = ?12",
        params![
            membership.name,
            i64::try_from(membership.epoch).unwrap_or(i64::MAX),
            i64::try_from(membership.revision).unwrap_or(i64::MAX),
            membership_hash.as_slice(),
            state,
            updated_at as i64,
            membership.avatar.map(|avatar| hex(&avatar.id)),
            membership.avatar.map(|avatar| avatar.hash.to_vec()),
            event,
            event_actor,
            event_actor_public,
            group_id
        ],
    )?;
    if changed == 0 {
        return Err(StoreError::GroupNotFound);
    }
    append_group_event(
        &transaction,
        &group_id,
        Some(event),
        Some(event_actor),
        Some(event_actor_public),
        updated_at,
    )?;
    transaction.execute(
        "DELETE FROM group_members WHERE group_id = ?1",
        params![group_id],
    )?;
    insert_group_members(&transaction, &group_id, membership)?;
    transaction.commit()?;
    Ok(GroupLeaveOutcome {
        group_deleted: false,
        avatar_ids: Vec::new(),
    })
}

/// Deletes a group when the authenticated owner is its only member.
///
/// This is used by the owner's "leave and delete group" action so it does not
/// need a member-signed successor state. Returns avatar IDs for best-effort
/// file cleanup.
pub(crate) fn delete_solo_owner_group(
    connection: &mut Connection,
    group_id: GroupId,
    caller: SynaId,
    now_ms: u64,
) -> Result<GroupLeaveOutcome, StoreError> {
    let transaction = connection.transaction()?;
    let group_id_hex = group_id.to_hex();
    let member_count: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM group_members WHERE group_id = ?1",
        params![group_id_hex],
        |row| row.get(0),
    )?;
    let caller_role: Option<i64> = transaction
        .query_row(
            "SELECT role FROM group_members WHERE group_id = ?1 AND syna_id = ?2",
            params![group_id_hex, caller.to_hex()],
            |row| row.get(0),
        )
        .optional()?;
    if member_count != 1 || caller_role != Some(1) {
        return Err(StoreError::GroupNotEmpty);
    }
    let avatar_ids = {
        let mut statement =
            transaction.prepare("SELECT avatar_id FROM group_avatars WHERE group_id = ?1")?;
        let rows = statement.query_map(params![group_id_hex], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    transaction.execute(
        "DELETE FROM group_avatars WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_members WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_messages WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_event_log WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_invites WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_join_requests WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM group_owner_consents WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    transaction.execute(
        "DELETE FROM groups WHERE group_id = ?1",
        params![group_id_hex],
    )?;
    insert_audit(
        &transaction,
        caller,
        AUDIT_GROUP_DELETE,
        Some(&group_id_hex),
        None,
        now_ms,
    )?;
    transaction.commit()?;
    Ok(GroupLeaveOutcome {
        group_deleted: true,
        avatar_ids,
    })
}

/// Inserts a pending group avatar upload and returns pruned avatar IDs.
#[allow(clippy::too_many_arguments)]
pub(crate) fn insert_group_avatar(
    connection: &mut Connection,
    avatar_id: &str,
    group_id: GroupId,
    uploader: SynaId,
    hash: &[u8],
    mime: &str,
    size: u64,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    require_group_manager(&transaction, &group_id.to_hex(), uploader)?;
    let removed = prune_pending_avatars(
        &transaction,
        "group_avatars",
        "group_id",
        &group_id.to_hex(),
        now_ms,
    )?;
    transaction.execute(
        "INSERT INTO group_avatars
            (avatar_id, group_id, uploader, hash, mime, size, created_at, committed_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, NULL)",
        params![
            avatar_id,
            group_id.to_hex(),
            uploader.to_hex(),
            hash,
            mime,
            i64::try_from(size).unwrap_or(i64::MAX),
            now_ms as i64
        ],
    )?;
    transaction.commit()?;
    Ok(removed)
}

/// Marks a group avatar as referenced by the committed signed group state.
/// Returns previously committed avatar IDs whose rows were removed.
#[cfg(test)]
pub(crate) fn commit_group_avatar(
    connection: &Connection,
    group_id: GroupId,
    avatar_id: &str,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let transaction = connection.unchecked_transaction()?;
    let updated = transaction.execute(
        "UPDATE group_avatars SET committed_at = ?1
         WHERE avatar_id = ?2 AND group_id = ?3",
        params![now_ms as i64, avatar_id, group_id.to_hex()],
    )?;
    if updated == 0 {
        return Err(StoreError::AvatarInvalid);
    }
    let previous = {
        let mut statement = transaction.prepare(
            "SELECT avatar_id FROM group_avatars
             WHERE group_id = ?1 AND committed_at IS NOT NULL AND avatar_id != ?2",
        )?;
        let rows = statement.query_map(params![group_id.to_hex(), avatar_id], |row| {
            row.get::<_, String>(0)
        })?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    for previous_id in &previous {
        transaction.execute(
            "DELETE FROM group_avatars WHERE avatar_id = ?1",
            params![previous_id],
        )?;
    }
    transaction.commit()?;
    Ok(previous)
}

/// Returns an uploaded group avatar row scoped to a group.
pub(crate) fn group_avatar_for(
    connection: &Connection,
    group_id: GroupId,
    avatar_id: &str,
) -> Result<Option<StoredGroupAvatar>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT avatar_id, group_id, uploader, hash, mime
             FROM group_avatars WHERE group_id = ?1 AND avatar_id = ?2",
            params![group_id.to_hex(), avatar_id],
            |row| {
                Ok(StoredGroupAvatar {
                    avatar_id: row.get(0)?,
                    uploader: row.get(2)?,
                    hash: row.get(3)?,
                    mime: row.get(4)?,
                })
            },
        )
        .optional()?)
}

/// Removes an uploaded group avatar row.
pub(crate) fn delete_group_avatar(
    connection: &Connection,
    avatar_id: &str,
) -> Result<(), StoreError> {
    connection.execute(
        "DELETE FROM group_avatars WHERE avatar_id = ?1",
        params![avatar_id],
    )?;
    Ok(())
}

/// Inserts a pending server avatar upload and returns pruned avatar IDs.
pub(crate) fn insert_server_avatar(
    connection: &Connection,
    avatar_id: &str,
    uploader: SynaId,
    hash: &[u8],
    mime: &str,
    size: u64,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let transaction = connection.unchecked_transaction()?;
    let removed = prune_all_pending_avatars(&transaction, "server_avatars", now_ms)?;
    transaction.execute(
        "INSERT INTO server_avatars
            (avatar_id, uploader, hash, mime, size, created_at, committed_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, NULL)",
        params![
            avatar_id,
            uploader.to_hex(),
            hash,
            mime,
            i64::try_from(size).unwrap_or(i64::MAX),
            now_ms as i64
        ],
    )?;
    transaction.commit()?;
    Ok(removed)
}

/// Marks a server avatar as referenced by the committed signed profile.
/// Returns previously committed avatar IDs whose rows were removed.
pub(crate) fn commit_server_avatar(
    connection: &Connection,
    avatar_id: &str,
    now_ms: u64,
) -> Result<Vec<String>, StoreError> {
    let updated = connection.execute(
        "UPDATE server_avatars SET committed_at = ?1 WHERE avatar_id = ?2",
        params![now_ms as i64, avatar_id],
    )?;
    if updated == 0 {
        return Err(StoreError::AvatarInvalid);
    }
    let previous = {
        let mut statement = connection.prepare(
            "SELECT avatar_id FROM server_avatars
             WHERE committed_at IS NOT NULL AND avatar_id != ?1",
        )?;
        let rows = statement.query_map(params![avatar_id], |row| row.get::<_, String>(0))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };
    for previous_id in &previous {
        connection.execute(
            "DELETE FROM server_avatars WHERE avatar_id = ?1",
            params![previous_id],
        )?;
    }
    Ok(previous)
}

/// Returns an uploaded server avatar row.
pub(crate) fn server_avatar_for(
    connection: &Connection,
    avatar_id: &str,
) -> Result<Option<StoredServerAvatar>, StoreError> {
    Ok(connection
        .query_row(
            "SELECT avatar_id, uploader, hash, mime
             FROM server_avatars WHERE avatar_id = ?1",
            params![avatar_id],
            |row| {
                Ok(StoredServerAvatar {
                    avatar_id: row.get(0)?,
                    uploader: row.get(1)?,
                    hash: row.get(2)?,
                    mime: row.get(3)?,
                })
            },
        )
        .optional()?)
}

/// Removes a server avatar row after its profile reference is replaced.
pub(crate) fn delete_server_avatar(
    connection: &Connection,
    avatar_id: &str,
) -> Result<(), StoreError> {
    connection.execute(
        "DELETE FROM server_avatars WHERE avatar_id = ?1",
        params![avatar_id],
    )?;
    Ok(())
}

/// Removes uncommitted avatar rows older than the pending-upload TTL.
///
/// Committed rows are referenced by a signed identity/group/server state and
/// are never removed here. The caller removes the returned backing files
/// best-effort after the transaction commits.
pub(crate) fn sweep_pending_avatars(
    connection: &Connection,
    now_ms: u64,
) -> Result<Vec<SweptAvatar>, StoreError> {
    let cutoff = i64::try_from(now_ms.saturating_sub(AVATAR_PENDING_TTL_MS)).unwrap_or(i64::MAX);
    let transaction = connection.unchecked_transaction()?;
    let mut swept = Vec::new();
    for (scope, table) in [
        (AvatarScope::User, "avatars"),
        (AvatarScope::Group, "group_avatars"),
        (AvatarScope::Server, "server_avatars"),
    ] {
        let avatar_ids = {
            let mut statement = transaction.prepare(&format!(
                "SELECT avatar_id FROM {table}
                 WHERE committed_at IS NULL AND created_at <= ?1"
            ))?;
            let rows = statement.query_map(params![cutoff], |row| row.get::<_, String>(0))?;
            rows.collect::<Result<Vec<_>, _>>()?
        };
        for avatar_id in avatar_ids {
            transaction.execute(
                &format!("DELETE FROM {table} WHERE avatar_id = ?1"),
                params![avatar_id],
            )?;
            swept.push(SweptAvatar { scope, avatar_id });
        }
    }
    transaction.commit()?;
    Ok(swept)
}

fn constant_time_eq(left: &[u8], right: &[u8]) -> bool {
    if left.len() != right.len() {
        return false;
    }
    let mut difference = 0_u8;
    for (left, right) in left.iter().zip(right) {
        difference |= left ^ right;
    }
    difference == 0
}

fn hex(bytes: &[u8]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        output.push(char::from(DIGITS[usize::from(byte >> 4)]));
        output.push(char::from(DIGITS[usize::from(byte & 0x0f)]));
    }
    output
}

fn insert_group_members(
    transaction: &rusqlite::Transaction<'_>,
    group_id: &str,
    membership: &GroupMembership,
) -> Result<(), StoreError> {
    for member in &membership.members {
        transaction.execute(
            "INSERT INTO group_members (group_id, syna_id, role) VALUES (?1, ?2, ?3)",
            params![
                group_id,
                member.syna_id.to_hex(),
                i64::try_from(member.role.as_u64()).unwrap_or(i64::MAX)
            ],
        )?;
    }
    Ok(())
}

/// Appends a signed event to a group's bounded history in the caller's
/// transaction. Partial actor metadata is skipped rather than stored in a form
/// clients cannot verify; the API always supplies all three fields together.
fn append_group_event(
    transaction: &rusqlite::Transaction<'_>,
    group_id: &str,
    event: Option<&[u8]>,
    event_actor: Option<&str>,
    event_actor_public: Option<&[u8]>,
    created_at: u64,
) -> Result<(), StoreError> {
    let (Some(event), Some(event_actor), Some(event_actor_public)) =
        (event, event_actor, event_actor_public)
    else {
        return Ok(());
    };
    if event.is_empty() || event_actor.is_empty() || event_actor_public.is_empty() {
        return Ok(());
    }
    let next: i64 = transaction.query_row(
        "SELECT COALESCE(MAX(event_seq), 0) + 1
         FROM group_event_log WHERE group_id = ?1",
        params![group_id],
        |row| row.get(0),
    )?;
    transaction.execute(
        "INSERT INTO group_event_log
            (group_id, event_seq, event, event_actor, event_actor_public, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
        params![
            group_id,
            next,
            event,
            event_actor,
            event_actor_public,
            i64::try_from(created_at).unwrap_or(i64::MAX)
        ],
    )?;
    let cutoff = next.saturating_sub(MAX_GROUP_EVENTS_PER_GROUP);
    if cutoff > 0 {
        transaction.execute(
            "DELETE FROM group_event_log WHERE group_id = ?1 AND event_seq <= ?2",
            params![group_id, cutoff],
        )?;
    }
    // Bound the profile history in time as well as by row count. Rename and
    // avatar events carry plaintext display metadata; only the current signed
    // state (and the newest 30 days of events) needs to stay. `created_at` is
    // the state's update clock, so a clock rollback only keeps rows longer.
    let age_cutoff =
        i64::try_from(created_at.saturating_sub(GROUP_EVENT_RETENTION_MS)).unwrap_or(i64::MAX);
    if age_cutoff > 0 {
        transaction.execute(
            "DELETE FROM group_event_log WHERE group_id = ?1 AND created_at <= ?2",
            params![group_id, age_cutoff],
        )?;
    }
    Ok(())
}

/// Returns the latest stored signed state for a group.
pub(crate) fn stored_group(
    connection: &Connection,
    group_id: GroupId,
) -> Result<Option<StoredGroup>, StoreError> {
    type StoredGroupRow = (
        String,
        i64,
        i64,
        Vec<u8>,
        Vec<u8>,
        i64,
        Option<String>,
        Option<Vec<u8>>,
        Option<Vec<u8>>,
        Option<String>,
        Option<Vec<u8>>,
    );
    let row: Option<StoredGroupRow> = connection
        .query_row(
            "SELECT name, epoch, revision, membership_hash, state, updated_at,
                    avatar_id, avatar_hash, event, event_actor, event_actor_public
             FROM groups WHERE group_id = ?1 AND archived_at IS NULL",
            params![group_id.to_hex()],
            |row| {
                Ok((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                    row.get(6)?,
                    row.get(7)?,
                    row.get(8)?,
                    row.get(9)?,
                    row.get(10)?,
                ))
            },
        )
        .optional()?;
    let Some((
        name,
        epoch,
        revision,
        membership_hash,
        state,
        updated_at,
        avatar_id,
        avatar_hash,
        event,
        event_actor,
        event_actor_public,
    )) = row
    else {
        return Ok(None);
    };
    Ok(Some(StoredGroup {
        name,
        epoch: u64::try_from(epoch).map_err(|_| StoreError::Conflict)?,
        revision: u64::try_from(revision).map_err(|_| StoreError::Conflict)?,
        membership_hash: membership_hash
            .try_into()
            .map_err(|_| StoreError::Conflict)?,
        state,
        updated_at: u64::try_from(updated_at).map_err(|_| StoreError::Conflict)?,
        avatar_id,
        avatar_hash,
        event,
        event_actor,
        event_actor_public,
    }))
}

/// Returns a bounded page of a group's signed event history.
///
/// Events are ordered by `event_seq` ascending and exclude everything at or
/// before `after_event_seq`. `latest_event_seq` is the newest retained sequence,
/// or 0 when the log is empty. Callers must authorize current membership before
/// exposing the result.
pub(crate) fn group_event_history(
    connection: &Connection,
    group_id: GroupId,
    after_event_seq: u64,
    limit: u32,
) -> Result<(Vec<StoredGroupEvent>, u64), StoreError> {
    let group_id = group_id.to_hex();
    let latest: i64 = connection.query_row(
        "SELECT COALESCE(MAX(event_seq), 0) FROM group_event_log WHERE group_id = ?1",
        params![group_id],
        |row| row.get(0),
    )?;
    let limit = limit.clamp(1, MAX_GROUP_EVENT_PAGE);
    let mut statement = connection.prepare(
        "SELECT event_seq, event, event_actor, event_actor_public, created_at
         FROM group_event_log
         WHERE group_id = ?1 AND event_seq > ?2
         ORDER BY event_seq ASC LIMIT ?3",
    )?;
    let rows = statement.query_map(
        params![
            group_id,
            i64::try_from(after_event_seq).unwrap_or(i64::MAX),
            i64::from(limit)
        ],
        |row| {
            Ok(StoredGroupEvent {
                event_seq: u64::try_from(row.get::<_, i64>(0)?).unwrap_or(0),
                event: row.get(1)?,
                event_actor: row.get(2)?,
                event_actor_public: row.get(3)?,
                created_at: u64::try_from(row.get::<_, i64>(4)?).unwrap_or(0),
            })
        },
    )?;
    let mut events = Vec::new();
    for row in rows {
        events.push(row?);
    }
    Ok((
        events,
        u64::try_from(latest).map_err(|_| StoreError::Conflict)?,
    ))
}

/// Returns the caller's role in a group, if the caller is a member.
pub(crate) fn group_member_role(
    connection: &Connection,
    group_id: GroupId,
    syna_id: SynaId,
) -> Result<Option<GroupRole>, StoreError> {
    let role: Option<i64> = connection
        .query_row(
            "SELECT m.role FROM group_members m
             JOIN groups g ON g.group_id = m.group_id
             WHERE m.group_id = ?1 AND m.syna_id = ?2 AND g.archived_at IS NULL",
            params![group_id.to_hex(), syna_id.to_hex()],
            |row| row.get(0),
        )
        .optional()?;
    let Some(role) = role else {
        return Ok(None);
    };
    let role = u64::try_from(role).map_err(|_| StoreError::Conflict)?;
    GroupRole::from_u64(role)
        .map(Some)
        .map_err(|_| StoreError::Conflict)
}

/// Lists groups the caller belongs to, newest first.
/// Returns the Syna IDs of all current group members.
pub(crate) fn group_member_ids(
    connection: &Connection,
    group_id: GroupId,
) -> Result<Vec<SynaId>, StoreError> {
    let mut statement = connection
        .prepare("SELECT syna_id FROM group_members WHERE group_id = ?1 ORDER BY syna_id")?;
    let rows = statement.query_map(params![group_id.to_hex()], |row| row.get::<_, String>(0))?;
    let mut members = Vec::new();
    for row in rows {
        let value = row?;
        let id = SynaId::from_hex(&value).map_err(|_| StoreError::Conflict)?;
        members.push(id);
    }
    Ok(members)
}

pub(crate) fn list_groups(
    connection: &Connection,
    syna_id: SynaId,
) -> Result<Vec<GroupSummary>, StoreError> {
    let mut statement = connection.prepare(
        "SELECT g.group_id, g.name, g.epoch, g.revision, g.updated_at, g.event
         FROM groups g
         JOIN group_members m ON m.group_id = g.group_id
         WHERE m.syna_id = ?1 AND g.archived_at IS NULL
         ORDER BY g.updated_at DESC, g.group_id ASC
         LIMIT 1000",
    )?;
    let rows = statement.query_map(params![syna_id.to_hex()], |row| {
        Ok((
            row.get::<_, String>(0)?,
            row.get::<_, String>(1)?,
            row.get::<_, i64>(2)?,
            row.get::<_, i64>(3)?,
            row.get::<_, i64>(4)?,
            row.get::<_, Option<Vec<u8>>>(5)?,
        ))
    })?;
    let mut groups = Vec::new();
    for row in rows {
        let (group_id, name, epoch, revision, updated_at, event) = row?;
        let latest_event_hash = event.and_then(|bytes| {
            syna_core::group::GroupEvent::from_bytes(&bytes)
                .ok()
                .and_then(|event| event.event_hash().ok())
                .map(|hash| hex(&hash))
        });
        groups.push(GroupSummary {
            group_id,
            name,
            epoch: u64::try_from(epoch).map_err(|_| StoreError::Conflict)?,
            revision: u64::try_from(revision).map_err(|_| StoreError::Conflict)?,
            updated_at: u64::try_from(updated_at).map_err(|_| StoreError::Conflict)?,
            latest_event_hash,
        });
    }
    Ok(groups)
}

/// Returns whether a group exists without loading its signed state.
pub(crate) fn group_exists(connection: &Connection, group_id: GroupId) -> Result<bool, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM groups WHERE group_id = ?1 AND archived_at IS NULL",
        params![group_id.to_hex()],
        |row| row.get(0),
    )?;
    Ok(count > 0)
}

/// Returns whether the group has a Welcome row addressed to `recipient`.
pub(crate) fn group_has_welcome_for(
    connection: &Connection,
    group_id: GroupId,
    recipient: SynaId,
) -> Result<bool, StoreError> {
    let count: i64 = connection.query_row(
        "SELECT COUNT(*) FROM group_messages
         WHERE group_id = ?1 AND kind = 'welcome' AND recipient_id = ?2",
        params![group_id.to_hex(), recipient.to_hex()],
        |row| row.get(0),
    )?;
    Ok(count > 0)
}

/// Appends one opaque MLS ciphertext to a group's log and returns its sequence.
///
/// The sequence is allocated from `groups.next_group_seq` in the same immediate
/// transaction as the insert, so concurrent senders can never reuse a value.
/// When `client_message_id` is present, an identical existing row wins and its
/// original sequence is returned as a duplicate; differing content for the same
/// ID is rejected. The comparison and insert share one transaction.
///
/// Before the row/byte caps are checked, the same transaction removes at most
/// [`GROUP_LOG_SWEEP_LIMIT`] rows older than `group_log_retention_days`. The cap
/// therefore counts live rows, while `next_group_seq` remains monotonic.
pub(crate) fn append_group_message(
    connection: &mut Connection,
    message: NewGroupMessage<'_>,
    group_log_retention_days: u64,
) -> Result<AppendedGroupMessage, StoreError> {
    if message.ciphertext.is_empty() {
        return Err(StoreError::MlsMessageEmpty);
    }
    if message.ciphertext.len() > MAX_MLS_MESSAGE_BYTES {
        return Err(StoreError::MlsMessageTooLarge);
    }
    let group_id = message.group_id.to_hex();
    let sender_tag_key = load_sender_tag_key(connection)?;
    let sender_tag = sender_tag_key.tag(message.sender);
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let next: Option<i64> = transaction
        .query_row(
            "SELECT next_group_seq FROM groups
             WHERE group_id = ?1 AND archived_at IS NULL",
            params![group_id],
            |row| row.get(0),
        )
        .optional()?;
    let Some(next) = next else {
        return Err(StoreError::GroupNotFound);
    };
    if let Some(client_message_id) = message.client_message_id {
        let existing: Option<ExistingGroupMessage> = transaction
            .query_row(
                "SELECT seq, epoch, kind, recipient_id, ciphertext
                 FROM group_messages
                 WHERE group_id = ?1 AND sender_tag = ?2 AND client_message_id = ?3",
                params![group_id, sender_tag, client_message_id],
                |row| {
                    Ok(ExistingGroupMessage {
                        seq: row.get(0)?,
                        epoch: row.get(1)?,
                        kind: row.get(2)?,
                        recipient_id: row.get(3)?,
                        ciphertext: row.get(4)?,
                    })
                },
            )
            .optional()?;
        if let Some(existing) = existing {
            let same = existing.kind == message.kind
                && existing.recipient_id.as_deref() == message.recipient_id
                && existing.epoch == i64::try_from(message.epoch).unwrap_or(i64::MAX)
                && existing.ciphertext.as_slice() == message.ciphertext;
            if !same {
                return Err(StoreError::MessageIdConflict);
            }
            transaction.commit()?;
            return Ok(AppendedGroupMessage {
                seq: u64::try_from(existing.seq).map_err(|_| StoreError::Conflict)?,
                duplicate: true,
            });
        }
    }
    // Clean up expired rows before enforcing the live row/byte caps, but keep
    // the cleanup even when the caps still reject the append. Otherwise a full
    // log could never make progress toward accepting new messages.
    sweep_expired_group_messages(&transaction, message.now_ms, group_log_retention_days)?;
    // The triggers maintain both counters in the same transaction as the
    // insert/delete, so no quota check scans the live log.
    let (rows, used_bytes): (i64, i64) = transaction
        .query_row(
            "SELECT rows, bytes FROM group_log_usage WHERE group_id = ?1",
            params![group_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?
        .unwrap_or((0, 0));
    if rows >= MAX_GROUP_MESSAGES {
        transaction.commit()?;
        return Err(StoreError::GroupLogFull);
    }
    if used_bytes.saturating_add(i64::try_from(message.ciphertext.len()).unwrap_or(i64::MAX))
        > MAX_GROUP_LOG_BYTES
    {
        transaction.commit()?;
        return Err(StoreError::GroupLogFull);
    }
    // One sender cannot occupy the whole log. The remainder stays available to
    // every other member, and an owner can purge rows to recover a full log.
    let (sender_rows, sender_bytes): (i64, i64) = transaction
        .query_row(
            "SELECT rows, bytes FROM group_log_sender_usage
             WHERE group_id = ?1 AND sender_tag = ?2",
            params![group_id, sender_tag],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?
        .unwrap_or((0, 0));
    if sender_rows >= MAX_GROUP_MESSAGES_PER_SENDER {
        transaction.commit()?;
        return Err(StoreError::GroupSenderQuota);
    }
    if sender_bytes.saturating_add(i64::try_from(message.ciphertext.len()).unwrap_or(i64::MAX))
        > MAX_GROUP_LOG_BYTES_PER_SENDER
    {
        transaction.commit()?;
        return Err(StoreError::GroupSenderQuota);
    }
    let sender_sealed = sender_tag_key.seal(message.sender)?;
    let seq = u64::try_from(next).map_err(|_| StoreError::Conflict)?;
    let following = next.checked_add(1).ok_or(StoreError::Conflict)?;
    transaction.execute(
        "INSERT INTO group_messages
            (group_id, seq, sender_tag, sender_sealed, epoch, ciphertext, created_at, kind,
             recipient_id, client_message_id)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
        params![
            group_id,
            next,
            sender_tag,
            sender_sealed,
            i64::try_from(message.epoch).unwrap_or(i64::MAX),
            message.ciphertext,
            message.now_ms as i64,
            message.kind,
            message.recipient_id,
            message.client_message_id
        ],
    )?;
    transaction.execute(
        "UPDATE groups SET next_group_seq = ?1 WHERE group_id = ?2",
        params![following, group_id],
    )?;
    transaction.commit()?;
    Ok(AppendedGroupMessage {
        seq,
        duplicate: false,
    })
}

/// Deletes at most [`GROUP_LOG_SWEEP_LIMIT`] group log rows older than the
/// configured retention window.
///
/// `retention_days == 0` disables the sweep. The cutoff is exclusive: a row
/// created exactly at the cutoff is retained. Only ciphertext rows are removed;
/// the group row, membership mirror, and `next_group_seq` are untouched. A
/// single bounded `DELETE` keeps the pass short and is safe inside an existing
/// immediate transaction or under the server's connection lock.
pub(crate) fn sweep_expired_group_messages(
    connection: &Connection,
    now_ms: u64,
    retention_days: u64,
) -> Result<usize, StoreError> {
    if retention_days == 0 {
        return Ok(0);
    }
    let retention_ms = retention_days.saturating_mul(DAY_MS);
    let now = i64::try_from(now_ms).unwrap_or(i64::MAX);
    let retention_ms = i64::try_from(retention_ms).unwrap_or(i64::MAX);
    let cutoff = now.saturating_sub(retention_ms);
    Ok(connection.execute(
        "DELETE FROM group_messages
         WHERE rowid IN (
             SELECT rowid FROM group_messages
             WHERE created_at < ?1
             ORDER BY created_at ASC, group_id ASC, seq ASC
             LIMIT ?2
         )",
        params![
            cutoff,
            i64::try_from(GROUP_LOG_SWEEP_LIMIT).unwrap_or(i64::MAX)
        ],
    )?)
}

/// Deletes group log rows up to and including `up_to_seq`, or all rows when
/// `None`, after rechecking the caller's owner role in the same transaction.
///
/// The group row, membership mirror, and sequence counter are retained, so the
/// log remains appendable and sequence numbers never go backwards. The deletion
/// and its audit row commit atomically with the authorization check.
pub(crate) fn purge_group_messages(
    connection: &mut Connection,
    group_id: GroupId,
    caller: SynaId,
    up_to_seq: Option<u64>,
    now_ms: u64,
) -> Result<usize, StoreError> {
    let group_id_hex = group_id.to_hex();
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let role: Option<i64> = transaction
        .query_row(
            "SELECT m.role FROM group_members m
             JOIN groups g ON g.group_id = m.group_id
             WHERE m.group_id = ?1 AND m.syna_id = ?2 AND g.archived_at IS NULL",
            params![group_id_hex, caller.to_hex()],
            |row| row.get(0),
        )
        .optional()?;
    let owner_role = i64::try_from(GroupRole::Owner.as_u64()).map_err(|_| StoreError::Conflict)?;
    if role != Some(owner_role) {
        let exists: i64 = transaction.query_row(
            "SELECT COUNT(*) FROM groups WHERE group_id = ?1 AND archived_at IS NULL",
            params![group_id_hex],
            |row| row.get(0),
        )?;
        return Err(if exists == 0 {
            StoreError::GroupNotFound
        } else {
            StoreError::NotAuthorized
        });
    }
    let deleted = match up_to_seq {
        Some(up_to_seq) => transaction.execute(
            "DELETE FROM group_messages WHERE group_id = ?1 AND seq <= ?2",
            params![group_id_hex, i64::try_from(up_to_seq).unwrap_or(i64::MAX)],
        )?,
        None => transaction.execute(
            "DELETE FROM group_messages WHERE group_id = ?1",
            params![group_id_hex],
        )?,
    };
    if deleted > 0 {
        let metadata = format!(
            "{{\"up_to_seq\":{},\"purged\":{deleted}}}",
            up_to_seq.map_or_else(|| "null".to_owned(), |seq| seq.to_string())
        );
        insert_audit(
            &transaction,
            caller,
            AUDIT_GROUP_MESSAGES_PURGE,
            Some(&group_id_hex),
            Some(&metadata),
            now_ms,
        )?;
    }
    transaction.commit()?;
    Ok(deleted)
}

/// Returns group log rows after `after_seq`, ordered oldest first.
///
/// Current members see every non-Welcome row that is not addressed to another
/// member, plus their own Welcome rows. A non-member Welcome recipient sees only
/// Welcome rows addressed to them; callers must already have authorized that
/// case. Rows addressed to other users are never returned.
#[cfg(test)]
pub(crate) fn group_messages(
    connection: &Connection,
    group_id: GroupId,
    caller: SynaId,
    is_member: bool,
    after_seq: u64,
    limit: u32,
) -> Result<Vec<StoredGroupMessage>, StoreError> {
    group_messages_bounded(
        connection,
        group_id,
        caller,
        is_member,
        after_seq,
        limit,
        MAX_FETCH_PAGE_BYTES,
    )
}

/// Returns group log rows after `after_seq`, bounded by both the row limit and
/// the accumulated ciphertext byte budget.
pub(crate) fn group_messages_bounded(
    connection: &Connection,
    group_id: GroupId,
    caller: SynaId,
    is_member: bool,
    after_seq: u64,
    limit: u32,
    max_bytes: u64,
) -> Result<Vec<StoredGroupMessage>, StoreError> {
    let filter = if is_member {
        "AND (kind <> 'welcome' OR recipient_id = ?4)
         AND (recipient_id IS NULL OR recipient_id = ?4)"
    } else {
        "AND kind = 'welcome' AND recipient_id = ?4"
    };
    let sender_tag_key = load_sender_tag_key(connection)?;
    let sql = format!(
        "SELECT seq, sender_sealed, epoch, ciphertext, created_at, kind, recipient_id
         FROM (
             SELECT seq, sender_sealed, epoch, ciphertext, created_at, kind, recipient_id,
                    SUM(length(ciphertext)) OVER (ORDER BY seq ASC) AS running_bytes
             FROM group_messages
             WHERE group_id = ?1 AND seq > ?2 {filter}
         )
         WHERE running_bytes <= ?5
         ORDER BY seq ASC LIMIT ?3"
    );
    let mut statement = connection.prepare(&sql)?;
    let rows = statement.query_map(
        params![
            group_id.to_hex(),
            i64::try_from(after_seq).unwrap_or(i64::MAX),
            i64::from(limit),
            caller.to_hex(),
            i64::try_from(max_bytes).unwrap_or(i64::MAX)
        ],
        |row| {
            Ok((
                row.get::<_, i64>(0)?,
                row.get::<_, Vec<u8>>(1)?,
                row.get::<_, i64>(2)?,
                row.get::<_, Vec<u8>>(3)?,
                row.get::<_, i64>(4)?,
                row.get::<_, String>(5)?,
                row.get::<_, Option<String>>(6)?,
            ))
        },
    )?;
    let mut messages = Vec::new();
    for row in rows {
        let (seq, sealed, epoch, ciphertext, created_at, kind, recipient_id) = row?;
        let sender_id = if sealed.is_empty() {
            String::new()
        } else {
            sender_tag_key.open(&sealed)?.to_hex()
        };
        messages.push(StoredGroupMessage {
            seq: u64::try_from(seq).unwrap_or(0),
            sender_id,
            epoch: u64::try_from(epoch).unwrap_or(0),
            ciphertext,
            created_at: u64::try_from(created_at).unwrap_or(0),
            kind,
            recipient_id,
        });
    }
    Ok(messages)
}

/// Stores a batch of MLS KeyPackages for one identity.
///
/// Identical packages already present for the identity are ignored. Returns how
/// many new rows were inserted, so a duplicate upload reports `stored: 0`.
pub(crate) fn store_key_packages(
    connection: &mut Connection,
    syna_id: SynaId,
    packages: &[Vec<u8>],
    now_ms: u64,
) -> Result<usize, StoreError> {
    if packages.is_empty() || packages.len() > MAX_KEY_PACKAGES_PER_UPLOAD {
        return Err(StoreError::KeyPackageInvalid);
    }
    let total = packages.iter().try_fold(0_usize, |total, package| {
        if package.is_empty() || package.len() > MAX_KEY_PACKAGE_BYTES {
            return None;
        }
        total.checked_add(package.len())
    });
    let Some(total) = total else {
        return Err(StoreError::KeyPackageInvalid);
    };
    if total > MAX_KEY_PACKAGE_UPLOAD_BYTES {
        return Err(StoreError::KeyPackageUploadTooLarge);
    }
    let id = syna_id.to_hex();
    let created_at = i64::try_from(now_ms).unwrap_or(i64::MAX);
    let expires_at = i64::try_from(now_ms.saturating_add(KEY_PACKAGE_TTL_MS)).unwrap_or(i64::MAX);
    let transaction = connection.transaction()?;
    sweep_expired_key_packages(&transaction, now_ms)?;
    let live: i64 = transaction.query_row(
        "SELECT COUNT(*) FROM mls_key_packages
         WHERE syna_id = ?1 AND used_at IS NULL AND expires_at > ?2",
        params![id, i64::try_from(now_ms).unwrap_or(i64::MAX)],
        |row| row.get(0),
    )?;
    if live.saturating_add(i64::try_from(packages.len()).unwrap_or(i64::MAX))
        > i64::try_from(MAX_LIVE_KEY_PACKAGES).unwrap_or(i64::MAX)
    {
        return Err(StoreError::KeyPackageQuota);
    }
    let mut stored = 0;
    for package in packages {
        let package_id = hex(&sha256(package));
        stored += transaction.execute(
            "INSERT OR IGNORE INTO mls_key_packages
                (syna_id, package_id, package, created_at, expires_at, used_at)
             VALUES (?1, ?2, ?3, ?4, ?5, NULL)",
            params![id, package_id, package, created_at, expires_at],
        )?;
    }
    transaction.commit()?;
    Ok(stored)
}

/// Atomically takes one unused, unexpired KeyPackage for an identity.
///
/// The `UPDATE ... RETURNING` statement marks and returns the row in one step,
/// so two concurrent callers can never receive the same package.
pub(crate) fn take_key_package(
    connection: &Connection,
    syna_id: SynaId,
    now_ms: u64,
) -> Result<Option<TakenKeyPackage>, StoreError> {
    sweep_expired_key_packages(connection, now_ms)?;
    Ok(connection
        .query_row(
            "UPDATE mls_key_packages SET used_at = ?1
             WHERE rowid = (
                 SELECT rowid FROM mls_key_packages
                 WHERE syna_id = ?2 AND used_at IS NULL AND expires_at > ?1
                 ORDER BY created_at ASC, package_id ASC
                 LIMIT 1
             )
             RETURNING package_id, package",
            params![now_ms as i64, syna_id.to_hex()],
            |row| {
                Ok(TakenKeyPackage {
                    package_id: row.get(0)?,
                    package: row.get(1)?,
                })
            },
        )
        .optional()?)
}

/// Deletes at most `KEY_PACKAGE_SWEEP_LIMIT` expired KeyPackage rows.
pub(crate) fn sweep_expired_key_packages(
    connection: &Connection,
    now_ms: u64,
) -> Result<usize, StoreError> {
    Ok(connection.execute(
        "DELETE FROM mls_key_packages
         WHERE rowid IN (
             SELECT rowid FROM mls_key_packages
             WHERE expires_at <= ?1
             LIMIT ?2
         )",
        params![now_ms as i64, KEY_PACKAGE_SWEEP_LIMIT as i64],
    )?)
}

#[cfg(test)]
mod tests {
    use super::*;
    use syna_core::group::GroupMember;
    use syna_core::identity::Identity;
    use syna_core::prekey::{
        OneTimePreKeyRecord, PQ_ONE_TIME_PREKEY_ID_FLAG, PREKEY_BUNDLE_VERSION,
        PREKEY_BUNDLE_VERSION_V2, PqOneTimePreKeyRecord, PqSignedPreKeyRecord, PreKeyBundle,
        SignedPreKeyRecord,
    };

    /// Builds a signed bundle for tests. Returns the canonical bytes and the
    /// identity used to sign additional one-time prekeys.
    fn stored_test_bundle(spk_id: u32, opk_id: u32) -> (Vec<u8>, Identity) {
        let identity = Identity::generate().unwrap();
        let doc = identity.document("Pool", None, 0, 1).unwrap();
        let spk = SignedPreKeyRecord::create(&identity, spk_id, 1, 10_000_000).unwrap();
        let opk = OneTimePreKeyRecord::create(&identity, opk_id).unwrap();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: identity.syna_id(),
            device_id: 0,
            identity_doc: doc.to_bytes().unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: Some(opk.public.clone()),
            server_id: [9_u8; 16],
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        (bundle.to_bytes().unwrap(), identity)
    }

    fn test_membership(owner: SynaId, group_id: GroupId, now_ms: u64) -> GroupMembership {
        GroupMembership::new(
            group_id,
            "Retention",
            0,
            vec![GroupMember::new(owner, GroupRole::Owner, now_ms)],
            now_ms,
            now_ms,
            0,
        )
        .unwrap()
    }

    fn test_group(
        connection: &mut Connection,
        owner: SynaId,
        group_id: GroupId,
        now_ms: u64,
    ) -> GroupMembership {
        let membership = test_membership(owner, group_id, now_ms);
        insert_group(connection, &membership, b"state", None, None, None, now_ms).unwrap();
        membership
    }

    fn stored_failure_count(connection: &Connection, identity: SynaId) -> Option<i64> {
        connection
            .query_row(
                "SELECT failure_count FROM push_endpoints WHERE syna_id = ?1",
                [identity.to_hex()],
                |row| row.get(0),
            )
            .optional()
            .unwrap()
    }

    #[test]
    fn push_endpoint_lifecycle_records_results() {
        let mut connection = open(":memory:").unwrap();
        let identity = SynaId::from_bytes([0x51_u8; 16]);
        register(&mut connection, identity, b"bundle", "member", 1).unwrap();
        assert!(push_endpoint(&connection, identity).unwrap().is_none());

        upsert_push_endpoint(
            &mut connection,
            identity,
            "https://push.example.com/up/first",
            Some("ntfy"),
            10,
        )
        .unwrap();
        let stored = push_endpoint(&connection, identity).unwrap().unwrap();
        assert_eq!(stored.endpoint, "https://push.example.com/up/first");

        record_push_failure(&connection, identity, 20).unwrap();
        record_push_failure(&connection, identity, 30).unwrap();
        let (failures, last_failure, first_failure): (i64, Option<i64>, Option<i64>) = connection
            .query_row(
                "SELECT failure_count, last_failure_at, first_failure_at
                 FROM push_endpoints WHERE syna_id = ?1",
                [identity.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(failures, 2);
        assert_eq!(last_failure, Some(30));
        assert_eq!(first_failure, Some(20));

        record_push_success(&connection, identity, 40).unwrap();
        let (failures, last_success, first_failure): (i64, Option<i64>, Option<i64>) = connection
            .query_row(
                "SELECT failure_count, last_success_at, first_failure_at
                 FROM push_endpoints WHERE syna_id = ?1",
                [identity.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(failures, 0);
        assert_eq!(last_success, Some(40));
        assert_eq!(first_failure, None);

        // Changing the endpoint starts fresh diagnostics but keeps created_at.
        upsert_push_endpoint(
            &mut connection,
            identity,
            "https://push.example.com/up/second",
            None,
            50,
        )
        .unwrap();
        let (endpoint, failures, created_at, updated_at): (String, i64, i64, i64) = connection
            .query_row(
                "SELECT endpoint, failure_count, created_at, updated_at
                 FROM push_endpoints WHERE syna_id = ?1",
                [identity.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
            )
            .unwrap();
        assert_eq!(endpoint, "https://push.example.com/up/second");
        assert_eq!(failures, 0);
        assert_eq!(created_at, 10);
        assert_eq!(updated_at, 50);

        assert!(delete_push_endpoint(&connection, identity).unwrap());
        assert!(!delete_push_endpoint(&connection, identity).unwrap());
        assert!(push_endpoint(&connection, identity).unwrap().is_none());
    }

    #[test]
    fn push_failure_retires_only_after_a_dead_endpoint_is_established() {
        let mut connection = open(":memory:").unwrap();
        let identity = SynaId::from_bytes([0x52_u8; 16]);
        register(&mut connection, identity, b"bundle", "member", 1).unwrap();
        upsert_push_endpoint(
            &mut connection,
            identity,
            "https://push.example.com/up/dead",
            None,
            10,
        )
        .unwrap();

        record_push_failure(&connection, identity, 20).unwrap();
        assert!(
            push_endpoint(&connection, identity).unwrap().is_some(),
            "a single transient failure must not retire the endpoint"
        );

        record_push_success(&connection, identity, 30).unwrap();
        for offset in 0..u64::try_from(PUSH_RETIRE_FAILURE_COUNT).unwrap() {
            record_push_failure(&connection, identity, 100 + offset).unwrap();
        }
        assert!(
            push_endpoint(&connection, identity).unwrap().is_none(),
            "an endpoint that keeps failing must be retired"
        );
        assert!(stored_failure_count(&connection, identity).is_none());
    }

    #[test]
    fn push_failure_retires_after_the_streak_is_old() {
        let mut connection = open(":memory:").unwrap();
        let identity = SynaId::from_bytes([0x53_u8; 16]);
        register(&mut connection, identity, b"bundle", "member", 1).unwrap();
        upsert_push_endpoint(
            &mut connection,
            identity,
            "https://push.example.com/up/stale",
            None,
            10,
        )
        .unwrap();

        record_push_failure(&connection, identity, 20).unwrap();
        record_push_failure(&connection, identity, 20 + PUSH_RETIRE_FAILURE_AGE_MS).unwrap();
        assert!(
            push_endpoint(&connection, identity).unwrap().is_none(),
            "a failure streak older than the retirement age must be retired"
        );
    }

    #[test]
    fn push_registration_rechecks_ban_and_deletion() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0x60_u8; 16]);
        let identity = SynaId::from_bytes([0x61_u8; 16]);
        let unknown = SynaId::from_bytes([0x62_u8; 16]);
        register(&mut connection, owner, b"owner", "owner", 1).unwrap();
        register(&mut connection, identity, b"bundle", "member", 1).unwrap();

        assert!(matches!(
            upsert_push_endpoint(
                &mut connection,
                unknown,
                "https://push.example.com/up/unknown",
                None,
                5,
            ),
            Err(StoreError::PushRegistrationUnauthorized)
        ));

        upsert_push_endpoint(
            &mut connection,
            identity,
            "https://push.example.com/up/before-ban",
            None,
            10,
        )
        .unwrap();
        assert!(push_endpoint(&connection, identity).unwrap().is_some());

        // A registration authenticated before the ban would reach this store
        // call after the ban commits; the immediate transaction recheck rejects
        // it and leaves no endpoint behind.
        ban_identity(&mut connection, identity, owner, Some("test"), 20).unwrap();
        assert!(push_endpoint(&connection, identity).unwrap().is_none());
        assert!(matches!(
            upsert_push_endpoint(
                &mut connection,
                identity,
                "https://push.example.com/up/after-ban",
                None,
                30,
            ),
            Err(StoreError::Banned)
        ));
        assert!(push_endpoint(&connection, identity).unwrap().is_none());

        unban_identity(&connection, owner, identity, 40).unwrap();
        upsert_push_endpoint(
            &mut connection,
            identity,
            "https://push.example.com/up/re-registered",
            None,
            50,
        )
        .unwrap();
        assert!(push_endpoint(&connection, identity).unwrap().is_some());

        delete_identity(&mut connection, identity, &[0xAA_u8; 32], 60).unwrap();
        assert!(push_endpoint(&connection, identity).unwrap().is_none());
        assert!(matches!(
            upsert_push_endpoint(
                &mut connection,
                identity,
                "https://push.example.com/up/after-delete",
                None,
                70,
            ),
            Err(StoreError::PushRegistrationUnauthorized)
        ));
        assert!(push_endpoint(&connection, identity).unwrap().is_none());
    }

    fn insert_group_row(
        connection: &Connection,
        group_id: GroupId,
        seq: i64,
        created_at: i64,
        kind: &str,
        recipient_id: Option<&str>,
    ) {
        connection
            .execute(
                "INSERT INTO group_messages
                    (group_id, seq, sender_tag, sender_sealed, epoch, ciphertext,
                     created_at, kind, recipient_id, client_message_id)
                 VALUES (?1, ?2, ?3, ?4, 0, ?5, ?6, ?7, ?8, NULL)",
                params![
                    group_id.to_hex(),
                    seq,
                    "11".repeat(16),
                    Vec::<u8>::new(),
                    b"ciphertext".as_slice(),
                    created_at,
                    kind,
                    recipient_id
                ],
            )
            .unwrap();
    }

    #[test]
    fn server_seed_is_stable() {
        let connection = open(":memory:").unwrap();
        let first = load_or_create_server_seed(&connection).unwrap();
        let second = load_or_create_server_seed(&connection).unwrap();
        assert_eq!(first, second);
    }

    #[test]
    fn member_registration_and_opk_state() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([3_u8; 16]);
        let (stored, identity) = stored_test_bundle(1, 2);
        register(&mut connection, id, &stored, "member", 1).unwrap();
        assert!(bundle(&connection, id).unwrap().is_some());
        // The bundle OPK is seeded once and claimed by the first fetch.
        let first = servable_bundle(&connection, id, 10).unwrap().unwrap();
        let first_bundle = syna_core::prekey::PreKeyBundle::from_bytes(&first.bundle).unwrap();
        assert_eq!(first_bundle.syna_id, identity.syna_id());
        assert_eq!(first.one_time_prekey_id(), Some(2));
        assert_eq!(first.remaining_opks, 0);
        let second = servable_bundle(&connection, id, 11).unwrap().unwrap();
        assert_eq!(second.remaining_opks, 0);
        assert!(second.one_time_prekey_id().is_none());

        // Uploading a fresh batch refills the pool; each fetch claims one key.
        let mut batch = Vec::new();
        for prekey_id in 3..=6 {
            batch.push(
                OneTimePreKeyRecord::create(&identity, prekey_id)
                    .unwrap()
                    .public,
            );
        }
        store_one_time_prekeys(&connection, id, &batch, 20).unwrap();
        assert_eq!(one_time_prekey_count(&connection, id, 20).unwrap(), 4);
        let mut claimed = Vec::new();
        for now in 21..=24 {
            let served = servable_bundle(&connection, id, now).unwrap().unwrap();
            claimed.push(served.one_time_prekey_id().expect("pooled key"));
        }
        claimed.sort_unstable();
        assert_eq!(claimed, vec![3, 4, 5, 6]);
        let empty = servable_bundle(&connection, id, 25).unwrap().unwrap();
        assert!(empty.one_time_prekey_id().is_none());
        assert_eq!(empty.remaining_opks, 0);

        // Expiry removes unused keys; a later fetch sees an empty pool.
        let expired_batch = [OneTimePreKeyRecord::create(&identity, 7).unwrap().public];
        store_one_time_prekeys(&connection, id, &expired_batch, 30).unwrap();
        let later = 30 + syna_core::prekey::OPK_TTL_MS + 1;
        assert!(
            servable_bundle(&connection, id, later)
                .unwrap()
                .unwrap()
                .one_time_prekey_id()
                .is_none()
        );

        reset_opk_served(&connection, id).unwrap();
        assert!(servable_bundle(&connection, id, 12).unwrap().is_some());
    }

    #[test]
    fn concurrent_one_time_prekey_claims_are_unique() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("syna.db");
        let path = path.to_str().unwrap();
        {
            let mut connection = open(path).unwrap();
            let id = SynaId::from_bytes([5_u8; 16]);
            let (stored, identity) = stored_test_bundle(1, 2);
            register(&mut connection, id, &stored, "member", 1).unwrap();
            // Fill a pool larger than the number of racing claimers.
            let batch: Vec<_> = (3..=34)
                .map(|prekey_id| {
                    OneTimePreKeyRecord::create(&identity, prekey_id)
                        .unwrap()
                        .public
                })
                .collect();
            store_one_time_prekeys(&connection, id, &batch, 10).unwrap();
        }

        use std::sync::atomic::{AtomicUsize, Ordering};
        let next_id = AtomicUsize::new(0);
        let claimed = std::sync::Mutex::new(Vec::new());
        std::thread::scope(|scope| {
            for _ in 0..32 {
                scope.spawn(|| {
                    let connection = open_replica(path).unwrap();
                    let id = SynaId::from_bytes([5_u8; 16]);
                    let index = next_id.fetch_add(1, Ordering::SeqCst);
                    let served = servable_bundle(&connection, id, 100).unwrap().unwrap();
                    if let Some(prekey_id) = served.one_time_prekey_id() {
                        claimed.lock().unwrap().push((prekey_id, index));
                    }
                });
            }
        });
        let claimed = claimed.into_inner().unwrap();
        assert_eq!(claimed.len(), 32, "every racer must win exactly one key");
        let mut ids: Vec<u32> = claimed.iter().map(|(id, _)| *id).collect();
        ids.sort_unstable();
        ids.dedup();
        assert_eq!(ids.len(), 32, "no one-time prekey may be handed out twice");
    }

    #[test]
    fn expired_and_consumed_prekeys_never_reappear() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([6_u8; 16]);
        let (stored, identity) = stored_test_bundle(1, 2);
        register(&mut connection, id, &stored, "member", 1).unwrap();
        // Claim the bundle OPK once.
        let first = servable_bundle(&connection, id, 10).unwrap().unwrap();
        assert_eq!(first.one_time_prekey_id(), Some(2));
        // Re-uploading the same batch must not make the claimed id claimable.
        let batch = [OneTimePreKeyRecord::create(&identity, 2).unwrap().public];
        store_one_time_prekeys(&connection, id, &batch, 20).unwrap();
        assert!(
            servable_bundle(&connection, id, 21)
                .unwrap()
                .unwrap()
                .one_time_prekey_id()
                .is_none()
        );
        // Unused keys expire after the documented TTL.
        let fresh = [OneTimePreKeyRecord::create(&identity, 3).unwrap().public];
        store_one_time_prekeys(&connection, id, &fresh, 30).unwrap();
        let past_ttl = 30 + syna_core::prekey::OPK_TTL_MS + 1;
        assert!(
            servable_bundle(&connection, id, past_ttl)
                .unwrap()
                .unwrap()
                .one_time_prekey_id()
                .is_none()
        );
    }

    /// Builds a normalized v2 bundle (no inline one-time prekeys) plus the
    /// identity used to sign additional PQ prekeys and the current PQSPK.
    fn stored_v2_test_bundle(
        spk_id: u32,
        pqspk_id: u32,
    ) -> (Vec<u8>, Identity, syna_core::prekey::PqSignedPreKey) {
        let identity = Identity::generate().unwrap();
        let doc = identity.document("Pool", None, 0, 1).unwrap();
        let spk = SignedPreKeyRecord::create(&identity, spk_id, 1, 10_000_000).unwrap();
        let pqspk = PqSignedPreKeyRecord::create(&identity, pqspk_id, 1, 10_000_000).unwrap();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: identity.syna_id(),
            device_id: 0,
            identity_doc: doc.to_bytes().unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: None,
            server_id: [9_u8; 16],
            pq_signed_prekey: Some(pqspk.public.clone()),
            pq_one_time_prekey: None,
        };
        (bundle.to_bytes().unwrap(), identity, pqspk.public.clone())
    }

    #[test]
    fn v2_pq_prekey_pool_claims_are_unique_and_bounded() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([8_u8; 16]);
        let (stored, identity, pqspk) = stored_v2_test_bundle(1, 1);
        register(&mut connection, id, &stored, "member", 1).unwrap();
        store_pq_signed_prekey(&connection, id, &pqspk).unwrap();
        assert_eq!(
            pq_signed_prekey(&connection, id).unwrap(),
            Some(pqspk.clone())
        );

        let batch: Vec<_> = (0..3)
            .map(|offset| {
                PqOneTimePreKeyRecord::create(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | (10 + offset))
                    .unwrap()
                    .public
            })
            .collect();
        store_pq_one_time_prekeys(&connection, id, &batch, 20).unwrap();
        assert_eq!(pq_one_time_prekey_count(&connection, id, 20).unwrap(), 3);

        let mut claimed = Vec::new();
        for (index, now) in (21..=23).enumerate() {
            let served = servable_bundle(&connection, id, now).unwrap().unwrap();
            let bundle = PreKeyBundle::from_bytes(&served.bundle).unwrap();
            assert_eq!(bundle.version, PREKEY_BUNDLE_VERSION_V2);
            assert_eq!(bundle.pq_signed_prekey.as_ref(), Some(&pqspk));
            claimed.push(served.pq_one_time_prekey_id().expect("pooled PQ key"));
            assert_eq!(served.remaining_pq_opks, 2 - index as u64);
        }
        claimed.sort_unstable();
        assert_eq!(
            claimed,
            vec![
                PQ_ONE_TIME_PREKEY_ID_FLAG | 10,
                PQ_ONE_TIME_PREKEY_ID_FLAG | 11,
                PQ_ONE_TIME_PREKEY_ID_FLAG | 12,
            ]
        );

        // Exhaustion keeps the v2 shape: PQSPK last resort, never a v1 bundle.
        let empty = servable_bundle(&connection, id, 30).unwrap().unwrap();
        let bundle = PreKeyBundle::from_bytes(&empty.bundle).unwrap();
        assert!(bundle.is_pqxdh());
        assert!(bundle.pq_signed_prekey.is_some());
        assert!(bundle.pq_one_time_prekey.is_none());
        assert_eq!(empty.remaining_pq_opks, 0);

        // A claimed id is never claimable again, even if it is re-uploaded.
        let replay = [
            PqOneTimePreKeyRecord::create(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 10)
                .unwrap()
                .public,
        ];
        store_pq_one_time_prekeys(&connection, id, &replay, 40).unwrap();
        assert_eq!(pq_one_time_prekey_count(&connection, id, 40).unwrap(), 0);

        // Unused PQ-OPKs expire after the same 90-day unused TTL as v1 OPKs.
        let expiring = [
            PqOneTimePreKeyRecord::create(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 40)
                .unwrap()
                .public,
        ];
        store_pq_one_time_prekeys(&connection, id, &expiring, 50).unwrap();
        let past_ttl = 50 + syna_core::prekey::OPK_TTL_MS + 1;
        let served = servable_bundle(&connection, id, past_ttl).unwrap().unwrap();
        assert!(served.pq_one_time_prekey_id().is_none());
        assert_eq!(
            pq_one_time_prekey_count(&connection, id, past_ttl).unwrap(),
            0
        );
        sweep_expired_pq_one_time_prekeys(&connection, past_ttl).unwrap();
        let remaining: i64 = connection
            .query_row("SELECT COUNT(*) FROM pq_one_time_prekeys", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(remaining, 0);
    }

    #[test]
    fn pq_opk_quota_evicts_oldest_ids() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([9_u8; 16]);
        let (stored, identity, _pqspk) = stored_v2_test_bundle(1, 1);
        register(&mut connection, id, &stored, "member", 1).unwrap();
        let total = u32::try_from(syna_core::prekey::PQ_OPK_MAX_STORED).unwrap() + 5;
        let batch: Vec<_> = (0..total)
            .map(|offset| {
                PqOneTimePreKeyRecord::create(
                    &identity,
                    PQ_ONE_TIME_PREKEY_ID_FLAG | (1_000 + offset),
                )
                .unwrap()
                .public
            })
            .collect();
        store_pq_one_time_prekeys(&connection, id, &batch, 10).unwrap();
        assert_eq!(
            pq_one_time_prekey_count(&connection, id, 10).unwrap(),
            u64::try_from(syna_core::prekey::PQ_OPK_MAX_STORED).unwrap()
        );
        // Oldest-id eviction keeps the newest 200 ids and drops the first five.
        let first = servable_bundle(&connection, id, 11).unwrap().unwrap();
        assert_eq!(
            first.pq_one_time_prekey_id(),
            Some(PQ_ONE_TIME_PREKEY_ID_FLAG | 1_005)
        );
        assert_eq!(
            first.remaining_pq_opks,
            u64::try_from(syna_core::prekey::PQ_OPK_MAX_STORED - 1).unwrap()
        );
    }

    #[test]
    fn concurrent_pq_opk_claims_are_unique() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("syna.db");
        let path = path.to_str().unwrap();
        {
            let mut connection = open(path).unwrap();
            let id = SynaId::from_bytes([10_u8; 16]);
            let (stored, identity, pqspk) = stored_v2_test_bundle(1, 1);
            register(&mut connection, id, &stored, "member", 1).unwrap();
            store_pq_signed_prekey(&connection, id, &pqspk).unwrap();
            let batch: Vec<_> = (0..40)
                .map(|offset| {
                    PqOneTimePreKeyRecord::create(
                        &identity,
                        PQ_ONE_TIME_PREKEY_ID_FLAG | (100 + offset),
                    )
                    .unwrap()
                    .public
                })
                .collect();
            store_pq_one_time_prekeys(&connection, id, &batch, 10).unwrap();
        }

        use std::sync::atomic::{AtomicUsize, Ordering};
        let next_id = AtomicUsize::new(0);
        let claimed = std::sync::Mutex::new(Vec::new());
        std::thread::scope(|scope| {
            for _ in 0..32 {
                scope.spawn(|| {
                    let connection = open_replica(path).unwrap();
                    let id = SynaId::from_bytes([10_u8; 16]);
                    let index = next_id.fetch_add(1, Ordering::SeqCst);
                    let served = servable_bundle(&connection, id, 100).unwrap().unwrap();
                    if let Some(prekey_id) = served.pq_one_time_prekey_id() {
                        claimed.lock().unwrap().push((prekey_id, index));
                    }
                });
            }
        });
        let claimed = claimed.into_inner().unwrap();
        assert_eq!(claimed.len(), 32, "every racer must win exactly one PQ key");
        let mut ids: Vec<u32> = claimed.iter().map(|(id, _)| *id).collect();
        ids.sort_unstable();
        ids.dedup();
        assert_eq!(ids.len(), 32, "no PQ-OPK may be handed out twice");
    }

    #[test]
    fn pq_signed_prekey_mirror_keeps_only_the_current_generation() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([13_u8; 16]);
        let (stored, identity, first) = stored_v2_test_bundle(1, 1);
        register(&mut connection, id, &stored, "member", 1).unwrap();
        store_pq_signed_prekey(&connection, id, &first).unwrap();
        let second = PqSignedPreKeyRecord::create(&identity, 2, 2, 10_000_000)
            .unwrap()
            .public;
        store_pq_signed_prekey(&connection, id, &second).unwrap();
        assert_eq!(pq_signed_prekey(&connection, id).unwrap(), Some(second));
        let rows: i64 = connection
            .query_row("SELECT COUNT(*) FROM pq_signed_prekeys", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(rows, 1, "only the current PQSPK is retained");
    }

    #[test]
    fn v2_bundle_is_never_served_as_v1() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([11_u8; 16]);
        let (stored, _identity, _pqspk) = stored_v2_test_bundle(1, 1);
        register(&mut connection, id, &stored, "member", 1).unwrap();
        let served = servable_bundle(&connection, id, 10).unwrap().unwrap();
        let served_bundle = PreKeyBundle::from_bytes(&served.bundle).unwrap();
        assert_eq!(served_bundle.version, PREKEY_BUNDLE_VERSION_V2);
        assert!(served_bundle.is_pqxdh());
        assert!(served_bundle.pq_signed_prekey.is_some());
        // The stored form itself is v2 even with an empty pool.
        let stored_again = bundle(&connection, id).unwrap().unwrap();
        let stored_bundle = PreKeyBundle::from_bytes(&stored_again).unwrap();
        assert_eq!(stored_bundle.version, PREKEY_BUNDLE_VERSION_V2);
        assert!(stored_bundle.pq_one_time_prekey.is_none());
        assert!(
            stored_bundle.one_time_prekey.is_none(),
            "a rollback must not replay a classical OPK either"
        );
    }

    #[test]
    fn identity_deletion_removes_pq_prekeys() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([12_u8; 16]);
        let (stored, identity, pqspk) = stored_v2_test_bundle(1, 1);
        register(&mut connection, id, &stored, "member", 1).unwrap();
        store_pq_signed_prekey(&connection, id, &pqspk).unwrap();
        let batch = [
            PqOneTimePreKeyRecord::create(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2)
                .unwrap()
                .public,
        ];
        store_pq_one_time_prekeys(&connection, id, &batch, 10).unwrap();
        assert!(pq_signed_prekey(&connection, id).unwrap().is_some());

        delete_identity(&mut connection, id, &[0xAA_u8; 32], 60).unwrap();
        assert!(pq_signed_prekey(&connection, id).unwrap().is_none());
        assert_eq!(pq_one_time_prekey_count(&connection, id, 60).unwrap(), 0);
        let rows: i64 = connection
            .query_row("SELECT COUNT(*) FROM pq_one_time_prekeys", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(rows, 0);
    }

    #[test]
    fn invite_lifecycle_is_persisted() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([3_u8; 16]);
        register(&mut connection, owner, b"bundle", "owner", 1).unwrap();
        let code = "abcde12345";
        let invite_id = create_invite(&connection, owner, code, 1_000, 2_000, 1).unwrap();
        let invites = list_invites(&connection).unwrap();
        assert_eq!(invites.len(), 1);
        assert_eq!(invites[0].uses, 0);
        assert_eq!(invites[0].max_uses, 1);

        let member = SynaId::from_bytes([4_u8; 16]);
        let candidates = invite_candidates(&connection, Some(&invite_id), 1_500).unwrap();
        let matched = matching_invite(&candidates, code).expect("code must match");
        assert_eq!(matched, invite_id);
        redeem_invite(&mut connection, &matched, member, b"member", 1_500).unwrap();
        assert!(bundle(&connection, member).unwrap().is_some());
        assert_eq!(list_invites(&connection).unwrap()[0].uses, 1);
        assert!(matches!(
            redeem_invite(
                &mut connection,
                &invite_id,
                SynaId::from_bytes([5_u8; 16]),
                b"another",
                1_500
            ),
            Err(StoreError::InviteInvalid)
        ));
        assert!(revoke_invite(&mut connection, owner, &invite_id, 1_600).unwrap());
    }

    #[test]
    fn code_only_candidates_are_bounded_and_deterministic() {
        let connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([3_u8; 16]);
        for index in 0..25_u64 {
            connection
                .execute(
                    "INSERT INTO invites
                        (invite_id, code_salt, code_hash, created_by, created_at,
                         expires_at, max_uses, uses, revoked_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, 1, 0, NULL)",
                    params![
                        format!("{index:032x}"),
                        vec![0_u8; CODE_SALT_BYTES],
                        vec![0_u8; CODE_HASH_BYTES],
                        owner.to_hex(),
                        index as i64,
                        10_000_i64
                    ],
                )
                .unwrap();
        }
        let candidates = invite_candidates(&connection, None, 1_000).unwrap();
        assert_eq!(candidates.len(), INVITE_MAX_CANDIDATES);
        assert_eq!(candidates[0].invite_id, format!("{:032x}", 24));
        assert_eq!(
            candidates[INVITE_MAX_CANDIDATES - 1].invite_id,
            format!("{:032x}", 5)
        );
    }

    #[test]
    fn audit_log_is_bounded_and_newest_first() {
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([7_u8; 16]);
        let inserts = AUDIT_LOG_MAX_ENTRIES + 5;
        for index in 0..inserts {
            insert_audit(
                &connection,
                actor,
                "test.action",
                Some(&format!("target-{index}")),
                None,
                u64::try_from(index).unwrap(),
            )
            .unwrap();
        }
        let total: i64 = connection
            .query_row("SELECT COUNT(*) FROM audit_log", [], |row| row.get(0))
            .unwrap();
        assert_eq!(total, AUDIT_LOG_MAX_ENTRIES);

        let newest = list_audit(&connection, 1).unwrap();
        assert_eq!(newest.len(), 1);
        assert_eq!(newest[0].id, inserts);
        assert_eq!(
            newest[0].target.as_deref(),
            Some(format!("target-{}", inserts - 1).as_str())
        );
        assert_eq!(newest[0].actor, actor.to_hex());
        assert_eq!(newest[0].action, "test.action");

        let oldest_retained: i64 = connection
            .query_row("SELECT MIN(id) FROM audit_log", [], |row| row.get(0))
            .unwrap();
        assert_eq!(
            oldest_retained,
            inserts - AUDIT_LOG_MAX_ENTRIES + 1,
            "retention removes exactly the oldest rows"
        );
        assert_eq!(list_audit(&connection, 0).unwrap().len(), 1);
        assert_eq!(list_audit(&connection, u32::MAX).unwrap().len(), 200);
    }

    #[test]
    fn audit_retention_handles_id_gaps() {
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([7_u8; 16]);
        for index in 0..AUDIT_LOG_MAX_ENTRIES {
            insert_audit(
                &connection,
                actor,
                "test.action",
                Some(&format!("target-{index}")),
                None,
                u64::try_from(index).unwrap(),
            )
            .unwrap();
        }
        // Simulate a deleted row, so the next AUTOINCREMENT ID is above the
        // retained row count. Kept rows are bounded by count, not by ID math.
        connection
            .execute("DELETE FROM audit_log WHERE id = 5000", [])
            .unwrap();
        insert_audit(&connection, actor, "test.action", None, None, 10_000).unwrap();
        let total: i64 = connection
            .query_row("SELECT COUNT(*) FROM audit_log", [], |row| row.get(0))
            .unwrap();
        assert_eq!(total, AUDIT_LOG_MAX_ENTRIES);
    }

    #[test]
    fn audit_retention_is_time_based_and_bounded() {
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([7_u8; 16]);
        let now = 400 * DAY_MS;

        // A zero/garbage window clamps up to the 30-day minimum, so retention
        // can never be disabled and never deletes fresh rows.
        insert_audit(
            &connection,
            actor,
            "test.over_min",
            None,
            None,
            now - 31 * DAY_MS,
        )
        .unwrap();
        insert_audit(
            &connection,
            actor,
            "test.under_min",
            None,
            None,
            now - 29 * DAY_MS,
        )
        .unwrap();
        assert_eq!(sweep_expired_audit(&connection, now, 0).unwrap(), 1);

        // A huge window clamps down to the 90-day maximum.
        insert_audit(
            &connection,
            actor,
            "test.over_max",
            None,
            None,
            now - 91 * DAY_MS,
        )
        .unwrap();
        insert_audit(
            &connection,
            actor,
            "test.under_max",
            None,
            None,
            now - 89 * DAY_MS,
        )
        .unwrap();
        assert_eq!(
            sweep_expired_audit(&connection, now, 3650).unwrap(),
            1,
            "a 3650-day request must be clamped to 90 days"
        );
        assert_eq!(sweep_expired_audit(&connection, now, 3650).unwrap(), 0);

        let remaining: Vec<String> = {
            let mut statement = connection
                .prepare("SELECT action FROM audit_log ORDER BY id")
                .unwrap();
            statement
                .query_map([], |row| row.get(0))
                .unwrap()
                .collect::<Result<_, _>>()
                .unwrap()
        };
        assert_eq!(
            remaining,
            vec!["test.under_min".to_owned(), "test.under_max".to_owned()]
        );
    }

    #[test]
    fn audit_metadata_is_bounded() {
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([7_u8; 16]);
        let oversized = "x".repeat(AUDIT_METADATA_MAX_BYTES + 1);
        assert!(matches!(
            insert_audit(&connection, actor, "test.action", None, Some(&oversized), 1),
            Err(StoreError::Conflict)
        ));
        assert!(matches!(
            insert_audit(&connection, actor, "", None, None, 1),
            Err(StoreError::Conflict)
        ));
    }

    #[test]
    fn token_is_hashed_at_rest() {
        let connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([2_u8; 16]);
        let (token, _) = issue_token(&connection, id, 1).unwrap();
        let stored: Vec<String> = {
            let mut statement = connection.prepare("SELECT token FROM tokens").unwrap();
            statement
                .query_map([], |row| row.get(0))
                .unwrap()
                .collect::<Result<_, _>>()
                .unwrap()
        };
        let digest = hex(&sha256(token.as_bytes()));
        assert_eq!(stored, vec![digest]);
        assert!(!stored.iter().any(|value| value == &token));
        assert_eq!(lookup_token(&connection, &token, 2).unwrap(), Some(id));
    }

    #[test]
    fn reauthentication_invalidates_previous_token() {
        let connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([2_u8; 16]);
        let (first, _) = issue_token(&connection, id, 1).unwrap();
        let (second, _) = issue_token(&connection, id, 2).unwrap();
        assert_ne!(first, second);
        assert_eq!(lookup_token(&connection, &first, 3).unwrap(), None);
        assert_eq!(lookup_token(&connection, &second, 3).unwrap(), Some(id));
    }

    #[test]
    fn expired_token_is_rejected() {
        let connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([2_u8; 16]);
        let (token, expires_at) = issue_token(&connection, id, 1).unwrap();
        assert_eq!(
            lookup_token(&connection, &token, expires_at - 1).unwrap(),
            Some(id)
        );
        assert_eq!(lookup_token(&connection, &token, expires_at).unwrap(), None);
        let count: i64 = connection
            .query_row("SELECT COUNT(*) FROM tokens", [], |row| row.get(0))
            .unwrap();
        assert_eq!(count, 0);
    }

    #[test]
    fn revoke_tokens_removes_live_token() {
        let connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([2_u8; 16]);
        let (token, _) = issue_token(&connection, id, 1).unwrap();
        assert_eq!(revoke_tokens(&connection, id).unwrap(), 1);
        assert_eq!(lookup_token(&connection, &token, 2).unwrap(), None);
    }

    /// Criterion-free Argon2id micro-benchmark for SRV-04.
    ///
    /// Records the cost of the current setup/invite verifier parameters and
    /// fails loudly if a future change drops the work factor towards a cheap
    /// value (for example 8 MiB) or makes it pathologically slow. The exact
    /// per-run time still needs a representative host, so the printed number is
    /// a measurement, not a service-level guarantee.
    #[test]
    fn argon2_setup_verifier_cost_is_benchmarked() {
        // The profile the rest of the server is documented against.
        let params = Params::new(
            CODE_ARGON2_MEMORY_KIB,
            CODE_ARGON2_ITERATIONS,
            CODE_ARGON2_PARALLELISM,
            Some(CODE_HASH_BYTES),
        )
        .expect("argon2 params");
        let argon2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);

        // Assert the work factor against the compiled constants first, so a
        // regression that lowers memory/iterations fails even if the timing on
        // this host happens to land inside the loose wall-clock band below.
        // `black_box` keeps these from being folded into `assert!(true)`, which
        // clippy rejects for good reason: a constant-true assertion proves
        // nothing at run time.
        let memory_kib = std::hint::black_box(CODE_ARGON2_MEMORY_KIB);
        let iterations = std::hint::black_box(CODE_ARGON2_ITERATIONS);
        assert!(
            memory_kib >= 64 * 1024,
            "Argon2id memory dropped to {memory_kib} KiB; the 64 MiB profile is required"
        );
        assert!(
            iterations >= 3,
            "Argon2id iterations dropped to {iterations}; t=3 is the required floor"
        );

        let salt = [7_u8; CODE_SALT_BYTES];
        let mut hash = [0_u8; CODE_HASH_BYTES];
        // Warm any one-time lazily-initialised backend state.
        argon2
            .hash_password_into(b"warmup", &salt, &mut hash)
            .expect("argon2 warmup");
        let iterations = 3;
        let started = std::time::Instant::now();
        for _ in 0..iterations {
            argon2
                .hash_password_into(b"benchmark-code", &salt, &mut hash)
                .expect("argon2 benchmark");
        }
        let elapsed = started.elapsed();
        let per_hash_ms = elapsed.as_secs_f64() * 1000.0 / f64::from(iterations);
        println!(
            "argon2id setup verifier: {per_hash_ms:.1} ms/hash at 64 MiB/t=3/p=1 (target profile)"
        );
        // A profile that dropped to 8 MiB / t=1 typically runs well under this
        // floor; a broken config finishes in under a millisecond. A pathologically
        // slow config takes seconds.
        assert!(
            per_hash_ms > 20.0,
            "Argon2id verifier is suspiciously cheap ({per_hash_ms:.3} ms); params may have regressed"
        );
        assert!(
            per_hash_ms < 5_000.0,
            "Argon2id verifier is pathologically slow ({per_hash_ms:.1} ms); check params"
        );
    }

    #[test]
    fn revoke_all_sessions_keeps_only_the_caller_token_and_is_idempotent() {
        let connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([2_u8; 16]);
        let other = SynaId::from_bytes([3_u8; 16]);
        let (owner_token, _) = issue_token(&connection, owner, 1).unwrap();
        let (other_token, _) = issue_token(&connection, other, 1).unwrap();

        // First call removes the other identity's token and keeps the caller's.
        assert_eq!(
            revoke_all_sessions_except(&connection, owner, &owner_token, 5).unwrap(),
            1
        );
        assert_eq!(
            lookup_token(&connection, &owner_token, 6).unwrap(),
            Some(owner),
            "the caller's own token must survive"
        );
        assert_eq!(
            lookup_token(&connection, &other_token, 6).unwrap(),
            None,
            "another identity's token must be revoked"
        );
        // Idempotent second call revokes nothing and still succeeds.
        assert_eq!(
            revoke_all_sessions_except(&connection, owner, &owner_token, 7).unwrap(),
            0
        );
    }

    #[cfg(unix)]
    #[test]
    fn database_file_is_owner_only() {
        use std::os::unix::fs::PermissionsExt;

        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("syna.db");
        std::fs::write(&path, b"").unwrap();
        std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o644)).unwrap();
        let connection = open(path.to_str().unwrap()).unwrap();
        drop(connection);
        let mode = std::fs::metadata(&path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600);
    }

    #[test]
    fn legacy_opk_state_schema_upgrades_in_place() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("syna.db");
        let path = path.to_str().unwrap();
        let id = SynaId::from_bytes([7_u8; 16]);
        {
            // Simulate a pre-pool database: the old opk_state shape with one
            // already-served marker, and no one_time_prekeys table.
            let connection = open(path).unwrap();
            connection
                .execute_batch(
                    "DROP TABLE opk_state;
                     CREATE TABLE opk_state (syna_id TEXT PRIMARY KEY) STRICT;
                     DROP TABLE one_time_prekeys;",
                )
                .unwrap();
            connection
                .execute(
                    "INSERT INTO opk_state (syna_id) VALUES (?1)",
                    params![id.to_hex()],
                )
                .unwrap();
        }
        let mut connection = open(path).unwrap();
        let (stored, _identity) = stored_test_bundle(1, 2);
        register(&mut connection, id, &stored, "member", 1).unwrap();
        // The upgrade adds max_claimed_id; the already-served marker means the
        // bundle OPK is not re-seeded, which matches the old one-time delivery.
        let columns: Vec<String> = {
            let mut statement = connection.prepare("PRAGMA table_info(opk_state)").unwrap();
            statement
                .query_map([], |row| row.get::<_, String>(1))
                .unwrap()
                .collect::<Result<_, _>>()
                .unwrap()
        };
        assert!(columns.iter().any(|column| column == "max_claimed_id"));
        assert!(columns.iter().any(|column| column == "pq_max_claimed_id"));
        let served = servable_bundle(&connection, id, 10).unwrap().unwrap();
        assert!(served.one_time_prekey_id().is_none());
        // A fresh batch is still claimable after the upgrade.
        let batch = [OneTimePreKeyRecord::create(&_identity, 3).unwrap().public];
        store_one_time_prekeys(&connection, id, &batch, 20).unwrap();
        let served = servable_bundle(&connection, id, 21).unwrap().unwrap();
        assert_eq!(served.one_time_prekey_id(), Some(3));
    }

    #[test]
    fn legacy_plaintext_tokens_are_scrubbed_on_open() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("syna.db");
        let path = path.to_str().unwrap();
        {
            let connection = open(path).unwrap();
            connection
                .execute(
                    "INSERT INTO tokens (token, syna_id, expires_at) VALUES (?1, ?2, ?3)",
                    params!["legacy-raw-token", "00".repeat(16), 9_999_999_999_999_i64],
                )
                .unwrap();
        }
        let connection = open(path).unwrap();
        let count: i64 = connection
            .query_row("SELECT COUNT(*) FROM tokens", [], |row| row.get(0))
            .unwrap();
        assert_eq!(count, 0);
    }

    #[test]
    fn tombstone_persists_across_restart() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("syna.db");
        let path = path.to_str().unwrap();
        let id = SynaId::from_bytes([9_u8; 16]);
        let signing_public = [0x5a_u8; 32];
        let deleted_at = 1_000_u64;
        {
            let mut connection = open(path).unwrap();
            register(&mut connection, id, b"cached-bundle", "member", 1).unwrap();
            delete_identity(&mut connection, id, &signing_public, deleted_at).unwrap();
            assert!(is_identity_deleted(&connection, id).unwrap());
            assert!(bundle(&connection, id).unwrap().is_none());
        }

        let mut connection = open(path).unwrap();
        assert!(
            is_identity_deleted(&connection, id).unwrap(),
            "tombstone must survive reopening the database"
        );
        let (stored_key, stored_deleted_at, purge_after): (Vec<u8>, i64, i64) = connection
            .query_row(
                "SELECT signing_public, deleted_at, purge_after
                 FROM deleted_identities WHERE syna_id = ?1",
                params![id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(stored_key, signing_public);
        assert_eq!(stored_deleted_at, deleted_at as i64);
        assert_eq!(
            purge_after - stored_deleted_at,
            i64::try_from(TOMBSTONE_RETENTION_MS).unwrap()
        );
        assert!(matches!(
            register(&mut connection, id, b"cached-bundle", "member", 2),
            Err(StoreError::IdentityDeleted)
        ));
        assert!(
            bundle(&connection, id).unwrap().is_none(),
            "rejected re-registration must not create an identity row"
        );
        assert!(is_identity_deleted(&connection, id).unwrap());
    }

    #[test]
    fn registration_tokens_and_mailbox_flow() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([1_u8; 16]);
        register(&mut connection, id, b"bundle", "owner", 1).unwrap();
        assert!(has_identity(&connection).unwrap());
        assert_eq!(bundle(&connection, id).unwrap(), Some(b"bundle".to_vec()));
        let (token, _) = issue_token(&connection, id, 1).unwrap();
        assert_eq!(lookup_token(&connection, &token, 2).unwrap(), Some(id));
        let seq = send(&mut connection, id, id, "env-1", b"ciphertext", 3).unwrap();
        assert_eq!(seq, 1);
        let fetched = fetch(&connection, id, 0, 50, 4).unwrap();
        assert_eq!(fetched.len(), 1);
        assert_eq!(fetched[0].envelope, b"ciphertext");
        assert_eq!(
            send(&mut connection, id, id, "env-1", b"ciphertext", 4).unwrap(),
            1
        );
        assert_eq!(ack(&connection, id, 1).unwrap(), 1);
        assert!(fetch(&connection, id, 0, 50, 4).unwrap().is_empty());
    }

    #[test]
    fn expired_reserved_and_committed_blobs_are_swept() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([1_u8; 16]);
        let recipient = SynaId::from_bytes([2_u8; 16]);
        register(&mut connection, owner, b"bundle", "owner", 1).unwrap();
        register(&mut connection, recipient, b"bundle", "member", 1).unwrap();
        let token_hash = [0xAB_u8; 32];
        let committed_id = "00000000000000000000000000000001";
        let reserved_id = "00000000000000000000000000000002";
        reserve_blob(
            &mut connection,
            &BlobReservation {
                id: committed_id,
                owner,
                ciphertext_size: 10,
                upload_token_hash: &token_hash,
                chunk_size: None,
                chunk_count: None,
                ciphertext_hash: None,
                created_at: 100,
                expires_at: 200,
            },
        )
        .unwrap();
        assert!(commit_blob(&connection, committed_id, 150, None).unwrap());
        grant_blob(&mut connection, committed_id, owner, &[recipient], 150).unwrap();
        reserve_blob(
            &mut connection,
            &BlobReservation {
                id: reserved_id,
                owner,
                ciphertext_size: 10,
                upload_token_hash: &token_hash,
                chunk_size: None,
                chunk_count: None,
                ciphertext_hash: None,
                created_at: 100,
                expires_at: 300,
            },
        )
        .unwrap();

        let removed = sweep_expired_blobs(&connection, 201).unwrap();
        // The committed blob expired at 200 and must be reported for file cleanup.
        assert_eq!(removed, vec![committed_id.to_owned()]);
        assert!(blob_upload(&connection, committed_id).unwrap().is_none());
        assert!(
            blob_for_download(&connection, committed_id, recipient, 201)
                .unwrap()
                .is_none(),
            "an expired blob and its grant must no longer authorize a download"
        );
        let grants: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM blob_grants WHERE blob_id = ?1",
                params![committed_id],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(grants, 0, "grant rows expire with the blob row");
        assert!(blob_upload(&connection, reserved_id).unwrap().is_some());

        let removed = sweep_expired_blobs(&connection, 301).unwrap();
        // Reserved rows can also leave a crash-time file, so they are reported too.
        assert_eq!(removed, vec![reserved_id.to_owned()]);
        assert!(blob_upload(&connection, reserved_id).unwrap().is_none());
        assert!(sweep_expired_blobs(&connection, 301).unwrap().is_empty());
    }

    /// PQ-04: databases created before the pooled signature column gain it in
    /// place, and the stored ML-DSA-65 signature survives the write/read path.
    #[test]
    fn pq_signature_columns_are_migrated_for_legacy_pools() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("syna.db");
        let path = path.to_str().unwrap();
        {
            let connection = Connection::open(path).unwrap();
            connection
                .execute_batch(
                    "CREATE TABLE one_time_prekeys (
                        syna_id TEXT NOT NULL,
                        prekey_id INTEGER NOT NULL,
                        pubkey BLOB NOT NULL,
                        signature BLOB NOT NULL,
                        created_at INTEGER NOT NULL,
                        expires_at INTEGER NOT NULL,
                        PRIMARY KEY (syna_id, prekey_id)
                    ) STRICT;
                    CREATE TABLE pq_one_time_prekeys (
                        syna_id TEXT NOT NULL,
                        prekey_id INTEGER NOT NULL,
                        pubkey BLOB NOT NULL,
                        signature BLOB NOT NULL,
                        created_at INTEGER NOT NULL,
                        expires_at INTEGER NOT NULL,
                        PRIMARY KEY (syna_id, prekey_id)
                    ) STRICT;
                    CREATE TABLE pq_signed_prekeys (
                        syna_id TEXT PRIMARY KEY,
                        prekey_id INTEGER NOT NULL,
                        pubkey BLOB NOT NULL,
                        created_at INTEGER NOT NULL,
                        expires_at INTEGER NOT NULL,
                        signature BLOB NOT NULL
                    ) STRICT;",
                )
                .unwrap();
        }

        let connection = open(path).unwrap();
        let identity = Identity::generate().unwrap();
        let id = identity.syna_id();
        let opk = OneTimePreKeyRecord::create_v2(&identity, 7).unwrap();
        let expected = opk.public.pq_signature.expect("dual-signed OPK");
        store_one_time_prekeys(&connection, id, std::slice::from_ref(&opk.public), 100).unwrap();
        let stored: Vec<u8> = connection
            .query_row(
                "SELECT pq_signature FROM one_time_prekeys
                 WHERE syna_id = ?1 AND prekey_id = 7",
                params![id.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(stored, expected);

        let pqopk =
            PqOneTimePreKeyRecord::create_v2(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 8).unwrap();
        let expected = pqopk.public.pq_signature.expect("dual-signed PQ-OPK");
        store_pq_one_time_prekeys(&connection, id, std::slice::from_ref(&pqopk.public), 100)
            .unwrap();
        let stored: Vec<u8> = connection
            .query_row(
                "SELECT pq_signature FROM pq_one_time_prekeys
                 WHERE syna_id = ?1 AND prekey_id = ?2",
                params![id.to_hex(), i64::from(pqopk.public.id)],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(stored, expected);

        let pqspk = PqSignedPreKeyRecord::create_v2(&identity, 1, 100, 1_000).unwrap();
        store_pq_signed_prekey(&connection, id, &pqspk.public).unwrap();
        let mirror = pq_signed_prekey(&connection, id).unwrap().unwrap();
        assert_eq!(mirror.pq_signature, pqspk.public.pq_signature);
    }

    #[test]
    fn legacy_blob_rows_migrate_and_keep_working() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("syna.db");
        let path = path.to_str().unwrap();
        let owner = SynaId::from_bytes([1_u8; 16]);
        let blob_id = "00000000000000000000000000000001";
        {
            let connection = Connection::open(path).unwrap();
            connection
                .execute_batch(
                    "CREATE TABLE blobs (
                        id TEXT PRIMARY KEY,
                        owner TEXT NOT NULL,
                        ciphertext_size INTEGER NOT NULL,
                        state TEXT NOT NULL CHECK (state IN ('reserved', 'committed')),
                        upload_token_hash BLOB NOT NULL,
                        created_at INTEGER NOT NULL,
                        expires_at INTEGER NOT NULL
                    ) STRICT;",
                )
                .unwrap();
            connection
                .execute(
                    "INSERT INTO blobs
                        (id, owner, ciphertext_size, state, upload_token_hash,
                         created_at, expires_at)
                     VALUES (?1, ?2, 10, 'committed', ?3, 100, 200)",
                    params![blob_id, owner.to_hex(), [0xAB_u8; 32].as_slice()],
                )
                .unwrap();
        }

        let connection = open(path).unwrap();
        let upload = blob_upload(&connection, blob_id).unwrap().unwrap();
        assert_eq!(upload.state, "committed");
        assert!(upload.completed);
        assert_eq!(upload.chunk_size, None);
        assert_eq!(upload.chunk_count, None);
        assert_eq!(upload.ciphertext_hash, None);
        assert_eq!(upload.ciphertext_size, 10);
        let chunks: i64 = connection
            .query_row("SELECT COUNT(*) FROM blob_chunks", [], |row| row.get(0))
            .unwrap();
        assert_eq!(chunks, 0);
    }

    #[test]
    fn expired_envelope_is_not_fetched() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([1_u8; 16]);
        register(&mut connection, id, b"bundle", "owner", 1).unwrap();
        let now = 1_000_000;
        let seq = send(&mut connection, id, id, "expired", b"ciphertext", now).unwrap();
        connection
            .execute(
                "UPDATE envelopes SET expires_at = ?1 WHERE mailbox_id = ?2 AND seq = ?3",
                params![now as i64 - 1, id.to_hex(), seq as i64],
            )
            .unwrap();

        assert!(fetch(&connection, id, 0, 50, now).unwrap().is_empty());
        let remaining: i64 = connection
            .query_row("SELECT COUNT(*) FROM envelopes", [], |row| row.get(0))
            .unwrap();
        assert_eq!(remaining, 0, "fetch must sweep the expired row");
    }

    #[test]
    fn expired_envelopes_are_swept() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([1_u8; 16]);
        register(&mut connection, id, b"bundle", "owner", 1).unwrap();
        let now = 1_000_000;
        send(&mut connection, id, id, "first", b"a", now).unwrap();
        send(&mut connection, id, id, "second", b"b", now).unwrap();
        connection
            .execute(
                "UPDATE envelopes SET expires_at = ?1 WHERE envelope_id = 'first'",
                params![now as i64 + 10],
            )
            .unwrap();
        connection
            .execute(
                "UPDATE envelopes SET expires_at = ?1 WHERE envelope_id = 'second'",
                params![now as i64 + 1_000],
            )
            .unwrap();

        assert_eq!(sweep_expired_envelopes(&connection, now + 11).unwrap(), 1);
        let remaining: i64 = connection
            .query_row("SELECT COUNT(*) FROM envelopes", [], |row| row.get(0))
            .unwrap();
        assert_eq!(remaining, 1);
        assert_eq!(sweep_expired_envelopes(&connection, now + 11).unwrap(), 0);
    }

    #[test]
    fn group_log_retention_deletes_only_expired_rows_and_preserves_mirror() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0x51; 16]);
        let group_id = GroupId::from_bytes([0x52; 16]);
        let now = 200 * DAY_MS;
        test_group(&mut connection, owner, group_id, now);
        connection
            .execute(
                "UPDATE groups SET next_group_seq = 900 WHERE group_id = ?1",
                params![group_id.to_hex()],
            )
            .unwrap();

        let recipient = owner.to_hex();
        let old = i64::try_from(now - 181 * DAY_MS).unwrap();
        let recent = i64::try_from(now - 179 * DAY_MS).unwrap();
        let cutoff = i64::try_from(now - 180 * DAY_MS).unwrap();
        insert_group_row(&connection, group_id, 1, old, "application", None);
        insert_group_row(&connection, group_id, 2, old, "welcome", Some(&recipient));
        insert_group_row(&connection, group_id, 3, old, "commit", None);
        insert_group_row(&connection, group_id, 4, recent, "application", None);
        insert_group_row(
            &connection,
            group_id,
            5,
            recent,
            "welcome",
            Some(&recipient),
        );
        // Exactly at the cutoff is not older than it and must be retained.
        insert_group_row(&connection, group_id, 6, cutoff, "application", None);

        let removed = sweep_expired_group_messages(&connection, now, 180).unwrap();
        assert_eq!(removed, 3);

        let remaining: Vec<(i64, String)> = {
            let mut statement = connection
                .prepare("SELECT seq, kind FROM group_messages ORDER BY seq")
                .unwrap();
            statement
                .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
                .unwrap()
                .collect::<Result<_, _>>()
                .unwrap()
        };
        assert_eq!(
            remaining,
            vec![
                (4, "application".to_owned()),
                (5, "welcome".to_owned()),
                (6, "application".to_owned()),
            ]
        );

        let (name, next_group_seq, state): (String, i64, Vec<u8>) = connection
            .query_row(
                "SELECT name, next_group_seq, state FROM groups WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(name, "Retention");
        assert_eq!(next_group_seq, 900, "retention must not rewind sequences");
        assert_eq!(state, b"state");
        let (members, role): (i64, i64) = connection
            .query_row(
                "SELECT COUNT(*), MAX(role) FROM group_members WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(members, 1);
        assert_eq!(role, 1);
        assert!(group_has_welcome_for(&connection, group_id, owner).unwrap());
    }

    #[test]
    fn group_log_retention_zero_disables_cleanup() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0x61; 16]);
        let group_id = GroupId::from_bytes([0x62; 16]);
        let now = 400 * DAY_MS;
        test_group(&mut connection, owner, group_id, now);
        let old = i64::try_from(now - 365 * DAY_MS).unwrap();
        insert_group_row(&connection, group_id, 1, old, "application", None);

        assert_eq!(
            sweep_expired_group_messages(&connection, now, 0).unwrap(),
            0
        );
        let rows: i64 = connection
            .query_row("SELECT COUNT(*) FROM group_messages", [], |row| row.get(0))
            .unwrap();
        assert_eq!(rows, 1, "retention_days=0 must keep every row");
    }

    #[test]
    fn group_log_retention_is_bounded_per_sweep() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0x71; 16]);
        let group_id = GroupId::from_bytes([0x72; 16]);
        let now = 200 * DAY_MS;
        test_group(&mut connection, owner, group_id, now);
        let old = i64::try_from(now - 181 * DAY_MS).unwrap();
        for seq in 1_i64..=300 {
            insert_group_row(&connection, group_id, seq, old, "application", None);
        }

        assert_eq!(
            sweep_expired_group_messages(&connection, now, 180).unwrap(),
            GROUP_LOG_SWEEP_LIMIT
        );
        let remaining: i64 = connection
            .query_row("SELECT COUNT(*) FROM group_messages", [], |row| row.get(0))
            .unwrap();
        assert_eq!(remaining, 44);
        assert_eq!(
            sweep_expired_group_messages(&connection, now, 180).unwrap(),
            44
        );
        assert_eq!(
            sweep_expired_group_messages(&connection, now, 180).unwrap(),
            0
        );
    }

    #[test]
    fn group_log_cleanup_keeps_sequences_monotonic_and_appendable() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0x81; 16]);
        let group_id = GroupId::from_bytes([0x82; 16]);
        let now = 200 * DAY_MS;
        test_group(&mut connection, owner, group_id, now);

        let old = now - 181 * DAY_MS;
        let first = append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: owner,
                epoch: 0,
                ciphertext: b"old one",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: old,
            },
            180,
        )
        .unwrap();
        assert_eq!(first.seq, 1);
        let second = append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: owner,
                epoch: 0,
                ciphertext: b"old two",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: old + 1,
            },
            180,
        )
        .unwrap();
        assert_eq!(second.seq, 2);

        // The new append sweeps both expired rows before applying the live cap,
        // then continues from the persisted monotonic sequence.
        let third = append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: owner,
                epoch: 0,
                ciphertext: b"new",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: now,
            },
            180,
        )
        .unwrap();
        assert_eq!(third.seq, 3);

        let messages = group_messages(&connection, group_id, owner, true, 0, 10).unwrap();
        assert_eq!(messages.len(), 1);
        assert_eq!(messages[0].seq, 3);
        let next: i64 = connection
            .query_row(
                "SELECT next_group_seq FROM groups WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(next, 4);
    }

    #[test]
    fn group_row_cap_counts_live_rows_not_sequence_history() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0x91; 16]);
        let group_id = GroupId::from_bytes([0x92; 16]);
        let now = 200 * DAY_MS;
        test_group(&mut connection, owner, group_id, now);
        connection
            .execute(
                "UPDATE groups SET next_group_seq = ?1 WHERE group_id = ?2",
                params![MAX_GROUP_MESSAGES + 1, group_id.to_hex()],
            )
            .unwrap();

        let appended = append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: owner,
                epoch: 0,
                ciphertext: b"after cleanup",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: now,
            },
            180,
        )
        .unwrap();
        assert_eq!(appended.seq, (MAX_GROUP_MESSAGES + 1) as u64);
    }

    #[test]
    fn group_sender_share_rejects_one_member_and_owner_purge_recovers() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0x95; 16]);
        let other = SynaId::from_bytes([0x96; 16]);
        let group_id = GroupId::from_bytes([0x97; 16]);
        let now = 200 * DAY_MS;
        test_group(&mut connection, owner, group_id, now);
        connection
            .execute(
                "UPDATE groups SET next_group_seq = ?1 WHERE group_id = ?2",
                params![MAX_GROUP_MESSAGES_PER_SENDER + 1, group_id.to_hex()],
            )
            .unwrap();
        {
            let owner_tag = load_sender_tag_key(&connection).unwrap().tag(owner);
            let transaction = connection.transaction().unwrap();
            for seq in 1..=MAX_GROUP_MESSAGES_PER_SENDER {
                transaction
                    .execute(
                        "INSERT INTO group_messages
                            (group_id, seq, sender_tag, sender_sealed, epoch, ciphertext,
                             created_at, kind)
                         VALUES (?1, ?2, ?3, ?4, 0, ?5, ?6, 'application')",
                        params![
                            group_id.to_hex(),
                            seq,
                            owner_tag,
                            Vec::<u8>::new(),
                            b"tiny".as_slice(),
                            now as i64
                        ],
                    )
                    .unwrap();
            }
            transaction.commit().unwrap();
        }

        assert!(matches!(
            append_group_message(
                &mut connection,
                NewGroupMessage {
                    group_id,
                    sender: owner,
                    epoch: 0,
                    ciphertext: b"over share",
                    kind: "application",
                    recipient_id: None,
                    client_message_id: None,
                    now_ms: now,
                },
                180,
            ),
            Err(StoreError::GroupSenderQuota)
        ));

        // Another member still has room, so one sender cannot deny the group.
        let other_append = append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: other,
                epoch: 0,
                ciphertext: b"other member",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: now,
            },
            180,
        )
        .unwrap();
        assert!(!other_append.duplicate);

        // The owner can purge the log to recover space; sequence remains monotonic.
        let purged = purge_group_messages(&mut connection, group_id, owner, None, now).unwrap();
        assert_eq!(
            purged,
            usize::try_from(MAX_GROUP_MESSAGES_PER_SENDER).unwrap() + 1
        );
        let recovered = append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: owner,
                epoch: 0,
                ciphertext: b"recovered",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: now + 1,
            },
            180,
        )
        .unwrap();
        assert_eq!(
            recovered.seq,
            u64::try_from(MAX_GROUP_MESSAGES_PER_SENDER).unwrap() + 2
        );
    }

    #[test]
    fn full_group_cap_rejects_then_owner_purge_recovers() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0x98; 16]);
        let group_id = GroupId::from_bytes([0x99; 16]);
        let now = 200 * DAY_MS;
        test_group(&mut connection, owner, group_id, now);
        connection
            .execute(
                "UPDATE groups SET next_group_seq = ?1 WHERE group_id = ?2",
                params![MAX_GROUP_MESSAGES + 1, group_id.to_hex()],
            )
            .unwrap();
        {
            let sender_tag_key = load_sender_tag_key(&connection).unwrap();
            let transaction = connection.transaction().unwrap();
            for seq in 1..=MAX_GROUP_MESSAGES {
                let sender = if seq % 2 == 0 {
                    owner
                } else {
                    SynaId::from_bytes([0x9A; 16])
                };
                transaction
                    .execute(
                        "INSERT INTO group_messages
                            (group_id, seq, sender_tag, sender_sealed, epoch, ciphertext,
                             created_at, kind)
                         VALUES (?1, ?2, ?3, ?4, 0, ?5, ?6, 'application')",
                        params![
                            group_id.to_hex(),
                            seq,
                            sender_tag_key.tag(sender),
                            Vec::<u8>::new(),
                            b"tiny".as_slice(),
                            now as i64
                        ],
                    )
                    .unwrap();
            }
            transaction.commit().unwrap();
        }

        assert!(matches!(
            append_group_message(
                &mut connection,
                NewGroupMessage {
                    group_id,
                    sender: owner,
                    epoch: 0,
                    ciphertext: b"over cap",
                    kind: "application",
                    recipient_id: None,
                    client_message_id: None,
                    now_ms: now,
                },
                180,
            ),
            Err(StoreError::GroupLogFull)
        ));

        let purged =
            purge_group_messages(&mut connection, group_id, owner, Some(1_000), now).unwrap();
        assert_eq!(purged, 1_000);
        let next = append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: owner,
                epoch: 0,
                ciphertext: b"after purge",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: now + 1,
            },
            180,
        )
        .unwrap();
        assert_eq!(next.seq, (MAX_GROUP_MESSAGES + 1) as u64);
    }

    #[test]
    fn group_event_history_is_ordered_and_paginated() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xB1; 16]);
        let member = SynaId::from_bytes([0xB2; 16]);
        let group_id = GroupId::from_bytes([0xB3; 16]);
        let now = 1_000_u64;
        let members = vec![
            GroupMember::new(owner, GroupRole::Owner, now),
            GroupMember::new(member, GroupRole::Member, now),
        ];
        let membership =
            GroupMembership::new(group_id, "History", 0, members.clone(), now, now, 0).unwrap();
        insert_group(
            &mut connection,
            &membership,
            b"state-create",
            Some(b"create"),
            Some(&owner.to_hex()),
            Some(&[1_u8; 32]),
            now,
        )
        .unwrap();

        let renamed =
            GroupMembership::new(group_id, "History Renamed", 0, members, now, now + 1, 1).unwrap();
        update_group(
            &mut connection,
            &renamed,
            b"state-rename",
            Some(b"rename"),
            Some(&owner.to_hex()),
            Some(&[2_u8; 32]),
            now + 1,
        )
        .unwrap();

        let successor = GroupMembership::new(
            group_id,
            "History Renamed",
            1,
            vec![GroupMember::new(owner, GroupRole::Owner, now)],
            now,
            now + 2,
            2,
        )
        .unwrap();
        leave_group(
            &mut connection,
            &successor,
            b"state-leave",
            b"leave",
            &member.to_hex(),
            &[3_u8; 32],
            now + 2,
        )
        .unwrap();

        let (events, latest) = group_event_history(&connection, group_id, 0, 10).unwrap();
        assert_eq!(latest, 3);
        assert_eq!(
            events
                .iter()
                .map(|event| event.event_seq)
                .collect::<Vec<_>>(),
            vec![1, 2, 3]
        );
        assert_eq!(events[0].event, b"create");
        assert_eq!(events[1].event, b"rename");
        assert_eq!(events[2].event, b"leave");
        assert_eq!(events[2].event_actor, member.to_hex());
        assert_eq!(events[2].event_actor_public, vec![3_u8; 32]);
        assert_eq!(events[2].created_at, now + 2);

        let (page, latest) = group_event_history(&connection, group_id, 1, 1).unwrap();
        assert_eq!(latest, 3);
        assert_eq!(page.len(), 1);
        assert_eq!(page[0].event_seq, 2);

        let (clamped_low, _) = group_event_history(&connection, group_id, 0, 0).unwrap();
        assert_eq!(clamped_low.len(), 1, "limit 0 clamps to one event");
        let (clamped_high, _) = group_event_history(&connection, group_id, 0, 10_000).unwrap();
        assert_eq!(clamped_high.len(), 3, "only stored events are returned");
    }

    #[test]
    fn group_event_log_is_bounded_per_group() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xC1; 16]);
        let group_id = GroupId::from_bytes([0xC2; 16]);
        let now = 2_000_u64;
        let membership = test_membership(owner, group_id, now);
        insert_group(
            &mut connection,
            &membership,
            b"state",
            Some(b"create"),
            Some(&owner.to_hex()),
            Some(&[1_u8; 32]),
            now,
        )
        .unwrap();
        {
            let transaction = connection.transaction().unwrap();
            for seq in 2..=MAX_GROUP_EVENTS_PER_GROUP {
                transaction
                    .execute(
                        "INSERT INTO group_event_log
                            (group_id, event_seq, event, event_actor,
                             event_actor_public, created_at)
                         VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                        params![
                            group_id.to_hex(),
                            seq,
                            b"filler".as_slice(),
                            owner.to_hex(),
                            vec![1_u8; 32],
                            now as i64
                        ],
                    )
                    .unwrap();
            }
            transaction.commit().unwrap();
        }

        let updated = GroupMembership::new(
            group_id,
            "Retention",
            0,
            vec![GroupMember::new(owner, GroupRole::Owner, now)],
            now,
            now + 1,
            1,
        )
        .unwrap();
        update_group(
            &mut connection,
            &updated,
            b"newest",
            Some(b"newest"),
            Some(&owner.to_hex()),
            Some(&[9_u8; 32]),
            now + 1,
        )
        .unwrap();

        let (rows, first, last): (i64, i64, i64) = connection
            .query_row(
                "SELECT COUNT(*), MIN(event_seq), MAX(event_seq)
                 FROM group_event_log WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(rows, MAX_GROUP_EVENTS_PER_GROUP);
        assert_eq!(first, 2, "the oldest event is pruned");
        assert_eq!(last, MAX_GROUP_EVENTS_PER_GROUP + 1);

        let (page, latest) = group_event_history(&connection, group_id, 0, 10_000).unwrap();
        assert_eq!(latest, u64::try_from(last).unwrap());
        assert_eq!(
            page.len(),
            usize::try_from(MAX_GROUP_EVENT_PAGE).unwrap(),
            "limit above the page cap returns at most 100 events"
        );
        assert_eq!(page[0].event_seq, 2);
    }

    #[test]
    fn group_event_log_is_pruned_to_the_profile_retention_window() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xC3; 16]);
        let group_id = GroupId::from_bytes([0xC4; 16]);
        let now = 100 * DAY_MS;
        let old = now - GROUP_EVENT_RETENTION_MS - DAY_MS;
        let membership = test_membership(owner, group_id, now);
        insert_group(
            &mut connection,
            &membership,
            b"state",
            Some(b"create"),
            Some(&owner.to_hex()),
            Some(&[1_u8; 32]),
            now,
        )
        .unwrap();
        // A rename event older than the retention window is profile history
        // that no longer needs to be relayed.
        connection
            .execute(
                "INSERT INTO group_event_log
                    (group_id, event_seq, event, event_actor,
                     event_actor_public, created_at)
                 VALUES (?1, 2, ?2, ?3, ?4, ?5)",
                params![
                    group_id.to_hex(),
                    b"old-rename".as_slice(),
                    owner.to_hex(),
                    vec![1_u8; 32],
                    i64::try_from(old).unwrap()
                ],
            )
            .unwrap();

        let updated = GroupMembership::new(
            group_id,
            "Renamed",
            1,
            vec![GroupMember::new(owner, GroupRole::Owner, now)],
            now,
            now + 1,
            1,
        )
        .unwrap();
        update_group(
            &mut connection,
            &updated,
            b"newest",
            Some(b"newest"),
            Some(&owner.to_hex()),
            Some(&[9_u8; 32]),
            now + 1,
        )
        .unwrap();

        let old_rows: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM group_event_log
                 WHERE group_id = ?1 AND event_seq = 2",
                params![group_id.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(old_rows, 0, "profile events older than 30 days are pruned");

        let (state, name): (Vec<u8>, String) = connection
            .query_row(
                "SELECT state, name FROM groups WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(state, b"newest", "the current signed state is never pruned");
        assert_eq!(name, "Renamed");

        let (events, latest) = group_event_history(&connection, group_id, 0, 10).unwrap();
        assert_eq!(latest, 3);
        assert_eq!(
            events
                .iter()
                .map(|event| event.event_seq)
                .collect::<Vec<_>>(),
            vec![1, 3],
            "only the retained window and the newest event remain"
        );
    }

    #[test]
    fn group_name_and_avatar_have_no_relay_index() {
        let connection = open(":memory:").unwrap();
        let mut statement = connection
            .prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'groups'")
            .unwrap();
        let indexes: Vec<String> = statement
            .query_map([], |row| row.get::<_, String>(0))
            .unwrap()
            .collect::<Result<_, _>>()
            .unwrap();
        for index in indexes {
            let quoted = index.replace('\'', "''");
            let mut info = connection
                .prepare(&format!("PRAGMA index_info('{quoted}')"))
                .unwrap();
            let columns: Vec<String> = info
                .query_map([], |row| row.get::<_, String>(2))
                .unwrap()
                .collect::<Result<_, _>>()
                .unwrap();
            assert!(
                !columns.iter().any(|column| column == "name"),
                "group name must not be indexed: {index} {columns:?}"
            );
            assert!(
                !columns.iter().any(|column| column.starts_with("avatar")),
                "group avatar metadata must not be indexed: {index} {columns:?}"
            );
        }
    }

    #[test]
    fn identity_avatar_visibility_requires_self_contact_or_shared_group() {
        let mut connection = open(":memory:").unwrap();
        let now = 1_000_u64;
        let alice = SynaId::from_bytes([0xA1; 16]);
        let bob = SynaId::from_bytes([0xB1; 16]);
        let carol = SynaId::from_bytes([0xC1; 16]);
        for id in [alice, bob, carol] {
            register(&mut connection, id, b"bundle", "member", now).unwrap();
        }
        assert!(identity_avatar_visible(&connection, alice, alice).unwrap());
        assert!(
            !identity_avatar_visible(&connection, bob, alice).unwrap(),
            "an unrelated relay member must not read another identity's avatar"
        );

        // A retained envelope in either direction establishes the contact
        // relation the relay already needs for delivery.
        send(&mut connection, bob, alice, "aa", b"envelope", now + 1).unwrap();
        assert!(identity_avatar_visible(&connection, bob, alice).unwrap());
        assert!(identity_avatar_visible(&connection, alice, bob).unwrap());

        // Group co-membership works in both directions too.
        let group_id = GroupId::from_bytes([0xD1; 16]);
        let membership = GroupMembership::new(
            group_id,
            "Visible",
            0,
            vec![
                GroupMember::new(alice, GroupRole::Owner, now),
                GroupMember::new(carol, GroupRole::Member, now),
            ],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group(
            &mut connection,
            &membership,
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();
        assert!(identity_avatar_visible(&connection, alice, carol).unwrap());
        assert!(identity_avatar_visible(&connection, carol, alice).unwrap());
        assert!(
            !identity_avatar_visible(&connection, bob, carol).unwrap(),
            "a member of another conversation must not see the avatar"
        );
    }

    #[test]
    fn group_event_log_is_deleted_with_group_and_rolls_back() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xD1; 16]);
        let group_id = GroupId::from_bytes([0xD2; 16]);
        let now = 3_000_u64;
        let membership = test_membership(owner, group_id, now);
        connection
            .execute_batch(
                "CREATE TRIGGER fail_group_member
                 BEFORE INSERT ON group_members
                 BEGIN SELECT RAISE(ABORT, 'forced failure'); END;",
            )
            .unwrap();
        assert!(
            insert_group(
                &mut connection,
                &membership,
                b"state",
                Some(b"create"),
                Some(&owner.to_hex()),
                Some(&[1_u8; 32]),
                now,
            )
            .is_err(),
            "forced member insert failure must fail the transaction"
        );
        let rows: i64 = connection
            .query_row("SELECT COUNT(*) FROM group_event_log", [], |row| row.get(0))
            .unwrap();
        assert_eq!(rows, 0, "a rolled-back create must not append history");
        assert!(!group_exists(&connection, group_id).unwrap());
        connection
            .execute_batch("DROP TRIGGER fail_group_member")
            .unwrap();

        insert_group(
            &mut connection,
            &membership,
            b"state",
            Some(b"create"),
            Some(&owner.to_hex()),
            Some(&[1_u8; 32]),
            now,
        )
        .unwrap();
        let rows: i64 = connection
            .query_row("SELECT COUNT(*) FROM group_event_log", [], |row| row.get(0))
            .unwrap();
        assert_eq!(rows, 1);
        assert!(
            delete_solo_owner_group(&mut connection, group_id, owner, now)
                .unwrap()
                .group_deleted
        );
        let rows: i64 = connection
            .query_row("SELECT COUNT(*) FROM group_event_log", [], |row| row.get(0))
            .unwrap();
        assert_eq!(rows, 0, "group deletion must remove its event history");
    }

    #[test]
    fn opening_seeds_event_log_for_legacy_latest_event() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("legacy-events.db");
        let path = path.to_str().unwrap();
        let owner = SynaId::from_bytes([0xE1; 16]);
        let group_id = GroupId::from_bytes([0xE2; 16]);
        let now = 4_000_u64;
        {
            let mut connection = open(path).unwrap();
            let membership = test_membership(owner, group_id, now);
            insert_group(
                &mut connection,
                &membership,
                b"state",
                Some(b"latest-event"),
                Some(&owner.to_hex()),
                Some(&[7_u8; 32]),
                now,
            )
            .unwrap();
            // Simulate a database created before the event log table existed.
            connection
                .execute("DELETE FROM group_event_log", [])
                .unwrap();
        }
        {
            let connection = open(path).unwrap();
            let (events, latest) = group_event_history(&connection, group_id, 0, 10).unwrap();
            assert_eq!(latest, 1);
            assert_eq!(events.len(), 1);
            assert_eq!(events[0].event, b"latest-event");
            assert_eq!(events[0].created_at, now);
        }
        {
            let connection = open(path).unwrap();
            let rows: i64 = connection
                .query_row("SELECT COUNT(*) FROM group_event_log", [], |row| row.get(0))
                .unwrap();
            assert_eq!(rows, 1, "reopening must not duplicate the seed row");
        }
    }

    #[test]
    fn owned_group_quota_limits_live_groups_and_reuses_slots() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xA1; 16]);
        let successor = SynaId::from_bytes([0xA2; 16]);
        let now = 1_000;
        let limit = u8::try_from(MAX_GROUPS_OWNED_PER_IDENTITY).unwrap();
        let mut groups = Vec::new();
        for index in 0..limit {
            let group_id = GroupId::from_bytes([index; 16]);
            test_group(&mut connection, owner, group_id, now);
            groups.push(group_id);
        }

        let blocked = GroupId::from_bytes([0xEE; 16]);
        let error = insert_group(
            &mut connection,
            &test_membership(owner, blocked, now),
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap_err();
        assert!(matches!(error, StoreError::GroupQuota));
        assert!(!group_exists(&connection, blocked).unwrap());
        let blocked_members: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM group_members WHERE group_id = ?1",
                params![blocked.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(
            blocked_members, 0,
            "rejection must happen before rows exist"
        );

        let deleted = delete_solo_owner_group(&mut connection, groups[0], owner, now).unwrap();
        assert!(deleted.group_deleted);
        let replacement = GroupId::from_bytes([0xAA; 16]);
        insert_group(
            &mut connection,
            &test_membership(owner, replacement, now),
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();

        // Transferring a group to another owner also frees the old owner's slot.
        let transferred = GroupMembership::new(
            groups[1],
            "Retention",
            1,
            vec![
                GroupMember::new(successor, GroupRole::Owner, now + 1),
                GroupMember::new(owner, GroupRole::Member, now),
            ],
            now,
            now + 1,
            1,
        )
        .unwrap();
        update_group(
            &mut connection,
            &transferred,
            b"state two",
            None,
            None,
            None,
            now + 1,
        )
        .unwrap();
        let another = GroupId::from_bytes([0xAB; 16]);
        insert_group(
            &mut connection,
            &test_membership(owner, another, now),
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();

        // A terminal self-leave removes the group row and frees another slot.
        let mut terminal = test_membership(owner, groups[2], now);
        terminal.epoch = 1;
        terminal.revision = 1;
        terminal.updated_at = now + 1;
        terminal.members.clear();
        let left = leave_group(
            &mut connection,
            &terminal,
            b"state",
            b"event",
            &owner.to_hex(),
            &[0_u8; 32],
            now + 1,
        )
        .unwrap();
        assert!(left.group_deleted);
        let after_leave = GroupId::from_bytes([0xAC; 16]);
        insert_group(
            &mut connection,
            &test_membership(owner, after_leave, now),
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();

        let successor_owned: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM group_members WHERE syna_id = ?1 AND role = 1",
                params![successor.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(successor_owned, 1);
    }

    #[test]
    fn mailbox_quota_rejected() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([1_u8; 16]);
        register(&mut connection, id, b"bundle", "owner", 1).unwrap();
        let limits = EnvelopeQueueLimits {
            max_envelopes: 1_000,
            max_bytes: 14,
        };
        let now = 1_000_000;
        assert_eq!(
            send_with_limits(&mut connection, id, id, "one", b"abcd", now, limits).unwrap(),
            1
        );
        assert_eq!(
            send_with_limits(&mut connection, id, id, "two", b"efgh", now, limits).unwrap(),
            2
        );
        assert!(matches!(
            send_with_limits(&mut connection, id, id, "three", b"i", now, limits),
            Err(StoreError::MailboxQuotaExceeded)
        ));
        let queued: i64 = connection
            .query_row("SELECT COUNT(*) FROM envelopes", [], |row| row.get(0))
            .unwrap();
        assert_eq!(queued, 2);
    }

    #[test]
    fn duplicate_envelope_does_not_count_twice() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([1_u8; 16]);
        register(&mut connection, id, b"bundle", "owner", 1).unwrap();
        let limits = EnvelopeQueueLimits {
            max_envelopes: 1,
            max_bytes: 8,
        };
        let now = 1_000_000;
        let first =
            send_with_limits(&mut connection, id, id, "same", b"abcd", now, limits).unwrap();
        assert_eq!(
            send_with_limits(&mut connection, id, id, "same", b"abcd", now, limits).unwrap(),
            first
        );
        assert_eq!(
            envelope_seq(&connection, id, id, "same", now).unwrap(),
            Some(first)
        );
        // A second unique envelope must fail once the single slot is used.
        assert!(matches!(
            send_with_limits(&mut connection, id, id, "other", b"abcd", now, limits),
            Err(StoreError::MailboxQuotaExceeded)
        ));
        let queued: i64 = connection
            .query_row("SELECT COUNT(*) FROM envelopes", [], |row| row.get(0))
            .unwrap();
        assert_eq!(queued, 1);
    }

    #[test]
    fn migration_keeps_existing_envelopes_fetchable() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("legacy.db");
        let path = path.to_str().unwrap();
        let id = SynaId::from_bytes([7_u8; 16]);
        let received_at = 1_000_i64;
        {
            let legacy = Connection::open(path).unwrap();
            legacy
                .execute_batch(
                    r#"
                    CREATE TABLE mailboxes (
                        syna_id TEXT PRIMARY KEY,
                        next_seq INTEGER NOT NULL DEFAULT 1
                    ) STRICT;
                    CREATE TABLE envelopes (
                        mailbox_id TEXT NOT NULL,
                        seq INTEGER NOT NULL,
                        envelope_id TEXT NOT NULL,
                        envelope BLOB NOT NULL,
                        received_at INTEGER NOT NULL,
                        PRIMARY KEY (mailbox_id, seq),
                        UNIQUE (mailbox_id, envelope_id)
                    ) STRICT;
                    "#,
                )
                .unwrap();
            legacy
                .execute(
                    "INSERT INTO mailboxes (syna_id, next_seq) VALUES (?1, 2)",
                    params![id.to_hex()],
                )
                .unwrap();
            legacy
                .execute(
                    "INSERT INTO envelopes
                        (mailbox_id, seq, envelope_id, envelope, received_at)
                     VALUES (?1, 1, 'legacy', ?2, ?3)",
                    params![id.to_hex(), b"ciphertext".as_slice(), received_at],
                )
                .unwrap();
        }

        let connection = open(path).unwrap();
        let one_day = 24 * 60 * 60 * 1_000_u64;
        let fetched = fetch(
            &connection,
            id,
            0,
            50,
            u64::try_from(received_at).unwrap() + one_day,
        )
        .unwrap();
        assert_eq!(fetched.len(), 1, "existing queued envelope must survive");
        assert_eq!(fetched[0].envelope, b"ciphertext");
        let expires_at: i64 = connection
            .query_row("SELECT expires_at FROM envelopes", [], |row| row.get(0))
            .unwrap();
        assert_eq!(
            expires_at,
            received_at + i64::try_from(ENVELOPE_TTL_MS).unwrap()
        );
    }

    #[test]
    fn envelope_id_bytes_count_toward_mailbox_quota() {
        let mut connection = open(":memory:").unwrap();
        let id = SynaId::from_bytes([1_u8; 16]);
        register(&mut connection, id, b"bundle", "owner", 1).unwrap();
        let limits = EnvelopeQueueLimits {
            max_envelopes: 1_000,
            max_bytes: 5,
        };
        let now = 1_000_000;
        assert_eq!(
            send_with_limits(&mut connection, id, id, "a", b"abcd", now, limits).unwrap(),
            1
        );
        // The stored key is "a" (1 byte) + envelope (4 bytes) = 5. A second
        // envelope with a one-byte id would exceed the cap even though its
        // ciphertext alone would still fit.
        assert!(matches!(
            send_with_limits(&mut connection, id, id, "b", b"efgh", now, limits),
            Err(StoreError::MailboxQuotaExceeded)
        ));
    }

    #[test]
    fn different_senders_can_reuse_an_envelope_id() {
        let mut connection = open(":memory:").unwrap();
        let mailbox = SynaId::from_bytes([1_u8; 16]);
        let alice = SynaId::from_bytes([2_u8; 16]);
        let bob = SynaId::from_bytes([3_u8; 16]);
        register(&mut connection, mailbox, b"bundle", "owner", 1).unwrap();
        let now = 1_000_000;
        let envelope_id = "00112233445566778899aabbccddeeff";
        assert_eq!(
            send(&mut connection, mailbox, alice, envelope_id, b"alice", now).unwrap(),
            1
        );
        assert_eq!(
            send(&mut connection, mailbox, bob, envelope_id, b"bob", now).unwrap(),
            2
        );
        // Same sender + same id is idempotent only for identical content.
        assert_eq!(
            send(&mut connection, mailbox, alice, envelope_id, b"alice", now).unwrap(),
            1
        );
        assert!(matches!(
            send(
                &mut connection,
                mailbox,
                alice,
                envelope_id,
                b"changed",
                now
            ),
            Err(StoreError::EnvelopeIdConflict)
        ));
        let fetched = fetch(&connection, mailbox, 0, 50, now).unwrap();
        assert_eq!(fetched.len(), 2);
        assert_eq!(fetched[0].envelope, b"alice");
        assert_eq!(fetched[1].envelope, b"bob");
    }

    #[test]
    fn pending_avatar_uploads_are_bounded_and_committed_rows_survive_sweep() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xC1; 16]);
        let group_id = GroupId::from_bytes([0xC2; 16]);
        let now = 1_000_000;
        register(&mut connection, owner, b"bundle", "owner", 1).unwrap();

        let mut user_ids = Vec::new();
        for index in 0..(MAX_PENDING_AVATARS + 2) {
            let avatar_id = format!("{index:032x}");
            let hash = [u8::try_from(index).unwrap(); 32];
            insert_avatar_upload(&connection, owner, &avatar_id, &hash, "image/png", 0, now)
                .unwrap();
            user_ids.push(avatar_id);
        }
        let pending_users: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM avatars WHERE owner = ?1 AND committed_at IS NULL",
                params![owner.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(pending_users, MAX_PENDING_AVATARS as i64);
        assert_eq!(user_ids.len(), MAX_PENDING_AVATARS + 2);

        let committed_user = user_ids.last().unwrap();
        let committed_hash = [u8::try_from(MAX_PENDING_AVATARS + 1).unwrap(); 32];
        let removed = replace_bundle_and_avatar(
            &connection,
            owner,
            b"new bundle",
            None,
            Some(committed_user),
            Some(&committed_hash),
            now + 1,
        )
        .unwrap();
        assert!(
            removed.is_empty(),
            "no earlier committed user avatar exists"
        );

        test_group(&mut connection, owner, group_id, now);
        let mut group_ids = Vec::new();
        for index in 0..(MAX_PENDING_AVATARS + 2) {
            let avatar_id = format!("{:032x}", 0x100 + index);
            let hash = [u8::try_from(index).unwrap(); 32];
            insert_group_avatar(
                &mut connection,
                &avatar_id,
                group_id,
                owner,
                &hash,
                "image/png",
                0,
                now,
            )
            .unwrap();
            group_ids.push(avatar_id);
        }
        let pending_groups: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM group_avatars WHERE committed_at IS NULL",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(pending_groups, MAX_PENDING_AVATARS as i64);
        let committed_group = group_ids.last().unwrap();
        commit_group_avatar(&connection, group_id, committed_group, now + 1).unwrap();

        let mut server_ids = Vec::new();
        for index in 0..(MAX_PENDING_AVATARS + 2) {
            let avatar_id = format!("{:032x}", 0x200 + index);
            let hash = [u8::try_from(index).unwrap(); 32];
            insert_server_avatar(&connection, &avatar_id, owner, &hash, "image/png", 0, now)
                .unwrap();
            server_ids.push(avatar_id);
        }
        let pending_servers: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM server_avatars WHERE committed_at IS NULL",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(pending_servers, MAX_PENDING_AVATARS as i64);
        let committed_server = server_ids.last().unwrap();
        commit_server_avatar(&connection, committed_server, now + 1).unwrap();

        let swept =
            sweep_pending_avatars(&connection, now + 1 + AVATAR_PENDING_TTL_MS + 1).unwrap();
        assert!(!swept.is_empty());
        assert!(
            swept
                .iter()
                .all(|avatar| avatar.avatar_id != *committed_user
                    && avatar.avatar_id != *committed_group
                    && avatar.avatar_id != *committed_server),
            "committed avatars must never be swept"
        );
        assert!(avatar_for(&connection, owner).unwrap().is_some());
        assert_eq!(
            connection
                .query_row(
                    "SELECT COUNT(*) FROM avatars WHERE committed_at IS NULL",
                    [],
                    |row| row.get::<_, i64>(0)
                )
                .unwrap(),
            0
        );
        assert_eq!(
            connection
                .query_row(
                    "SELECT COUNT(*) FROM group_avatars WHERE committed_at IS NULL",
                    [],
                    |row| row.get::<_, i64>(0)
                )
                .unwrap(),
            0
        );
        assert_eq!(
            connection
                .query_row(
                    "SELECT COUNT(*) FROM server_avatars WHERE committed_at IS NULL",
                    [],
                    |row| row.get::<_, i64>(0)
                )
                .unwrap(),
            0
        );
        assert!(
            group_avatar_for(&connection, group_id, committed_group)
                .unwrap()
                .is_some()
        );
        assert!(
            server_avatar_for(&connection, committed_server)
                .unwrap()
                .is_some()
        );
    }

    #[test]
    fn legacy_avatar_rows_migrate_as_committed() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("legacy-avatars.db");
        let path = path.to_str().unwrap();
        let owner = SynaId::from_bytes([0xD1; 16]);
        let avatar_id = "0123456789abcdef0123456789abcdef";
        let hash = [0xAB_u8; 32];
        {
            let legacy = Connection::open(path).unwrap();
            legacy
                .execute_batch(
                    "CREATE TABLE avatars (
                        owner TEXT PRIMARY KEY,
                        avatar_id TEXT NOT NULL UNIQUE,
                        hash BLOB NOT NULL,
                        mime TEXT NOT NULL,
                        created_at INTEGER NOT NULL
                    ) STRICT;",
                )
                .unwrap();
            legacy
                .execute(
                    "INSERT INTO avatars (owner, avatar_id, hash, mime, created_at)
                     VALUES (?1, ?2, ?3, 'image/png', 100)",
                    params![owner.to_hex(), avatar_id, hash.as_slice()],
                )
                .unwrap();
        }

        let connection = open(path).unwrap();
        let stored = avatar_for(&connection, owner).unwrap().unwrap();
        assert_eq!(stored.avatar_id, avatar_id);
        assert_eq!(stored.hash, hash);
        assert_eq!(
            connection
                .query_row(
                    "SELECT COUNT(*) FROM avatars WHERE owner = ?1 AND committed_at IS NOT NULL",
                    params![owner.to_hex()],
                    |row| row.get::<_, i64>(0)
                )
                .unwrap(),
            1,
            "legacy current avatar must migrate as committed"
        );

        let new_id = "fedcba9876543210fedcba9876543210";
        insert_avatar_upload(
            &connection,
            owner,
            new_id,
            &[0xCD_u8; 32],
            "image/jpeg",
            0,
            200,
        )
        .unwrap();
        assert_eq!(
            avatar_for(&connection, owner).unwrap().unwrap().avatar_id,
            avatar_id,
            "a pending upload must not replace the migrated committed avatar"
        );
        assert!(
            sweep_pending_avatars(&connection, 200 + AVATAR_PENDING_TTL_MS + 1)
                .unwrap()
                .iter()
                .any(|avatar| avatar.avatar_id == new_id)
        );
        assert_eq!(
            avatar_for(&connection, owner).unwrap().unwrap().avatar_id,
            avatar_id
        );
    }

    #[test]
    fn a_second_owner_is_rejected_by_the_database() {
        let mut connection = open(":memory:").unwrap();
        let first = SynaId::from_bytes([0xA1; 16]);
        let second = SynaId::from_bytes([0xB2; 16]);
        register(&mut connection, first, b"owner-one", "owner", 1).unwrap();
        let error = register(&mut connection, second, b"owner-two", "owner", 2).unwrap_err();
        assert!(matches!(error, StoreError::OwnerExists));
        let owners: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM identities WHERE role = 'owner'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(owners, 1);
    }

    #[test]
    fn solo_groups_do_not_shield_bans_and_relay_owner_can_archive() {
        let mut connection = open(":memory:").unwrap();
        let server_owner = SynaId::from_bytes([0xE1; 16]);
        let solo = SynaId::from_bytes([0xE2; 16]);
        let multi = SynaId::from_bytes([0xE3; 16]);
        let other = SynaId::from_bytes([0xE4; 16]);
        for (id, role) in [
            (server_owner, "owner"),
            (solo, "member"),
            (multi, "member"),
            (other, "member"),
        ] {
            register(&mut connection, id, b"bundle", role, 1).unwrap();
        }
        let now = 10_000;
        let solo_group = GroupId::from_bytes([0xF1; 16]);
        let solo_membership = GroupMembership::new(
            solo_group,
            "Solo",
            0,
            vec![GroupMember::new(solo, GroupRole::Owner, now)],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group(
            &mut connection,
            &solo_membership,
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();
        assert!(
            ban_identity(&mut connection, solo, server_owner, None, now + 1).unwrap(),
            "a self-created solo group must not prevent a ban"
        );

        let multi_group = GroupId::from_bytes([0xF2; 16]);
        let multi_membership = GroupMembership::new(
            multi_group,
            "Multi",
            0,
            vec![
                GroupMember::new(multi, GroupRole::Owner, now),
                GroupMember::new(other, GroupRole::Member, now),
            ],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group(
            &mut connection,
            &multi_membership,
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();
        assert!(matches!(
            ban_identity(&mut connection, multi, server_owner, None, now + 2),
            Err(StoreError::GroupOwnerCannotBeBanned)
        ));
        accept_group_transfer_consent(&mut connection, multi_group, other, now + 3).unwrap();
        assert!(
            consume_group_transfer_consent(&connection, multi_group, other, now + 3).unwrap(),
            "target consent must be consumable once"
        );
        assert!(
            !consume_group_transfer_consent(&connection, multi_group, other, now + 3).unwrap(),
            "consent must be single-use"
        );
        archive_group(&mut connection, multi_group, server_owner, now + 4).unwrap();
        assert!(
            ban_identity(&mut connection, multi, server_owner, None, now + 5).is_ok(),
            "archiving the group must clear the ban shield"
        );
    }

    #[test]
    fn group_log_counters_track_append_purge_and_retention() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xD1; 16]);
        let member = SynaId::from_bytes([0xD2; 16]);
        let group_id = GroupId::from_bytes([0xD3; 16]);
        let now = 200 * DAY_MS;
        register(&mut connection, owner, b"owner", "owner", 1).unwrap();
        register(&mut connection, member, b"member", "member", 1).unwrap();
        let membership = GroupMembership::new(
            group_id,
            "Counters",
            0,
            vec![
                GroupMember::new(owner, GroupRole::Owner, now),
                GroupMember::new(member, GroupRole::Member, now),
            ],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group_checked(
            &mut connection,
            &membership,
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();

        for (index, (sender, ciphertext)) in [
            (owner, b"one".as_slice()),
            (owner, b"two".as_slice()),
            (member, b"three".as_slice()),
        ]
        .into_iter()
        .enumerate()
        {
            append_group_message(
                &mut connection,
                NewGroupMessage {
                    group_id,
                    sender,
                    epoch: 0,
                    ciphertext,
                    kind: "application",
                    recipient_id: None,
                    client_message_id: None,
                    now_ms: now + index as u64,
                },
                180,
            )
            .unwrap();
        }
        let counters: (i64, i64) = connection
            .query_row(
                "SELECT rows, bytes FROM group_log_usage WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(counters, (3, 11));
        let owner_counters: (i64, i64) = connection
            .query_row(
                "SELECT rows, bytes FROM group_log_sender_usage
                 WHERE group_id = ?1 AND sender_tag = ?2",
                params![
                    group_id.to_hex(),
                    load_sender_tag_key(&connection).unwrap().tag(owner)
                ],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(owner_counters, (2, 6));

        // A non-owner cannot purge, and the failed authorization leaves both
        // rows and counters untouched.
        assert!(matches!(
            purge_group_messages(&mut connection, group_id, member, None, now + 10),
            Err(StoreError::NotAuthorized)
        ));
        let rows: i64 = connection
            .query_row(
                "SELECT rows FROM group_log_usage WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(rows, 3);

        let purged =
            purge_group_messages(&mut connection, group_id, owner, Some(2), now + 11).unwrap();
        assert_eq!(purged, 2);
        let counters: (i64, i64) = connection
            .query_row(
                "SELECT rows, bytes FROM group_log_usage WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(counters, (1, 5));
        let sender_rows: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM group_log_sender_usage
                 WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(sender_rows, 1, "a drained sender counter is pruned");

        // Retention deletes go through the same triggers.
        connection
            .execute(
                "UPDATE group_messages SET created_at = ?1 WHERE group_id = ?2",
                params![
                    i64::try_from(now.saturating_sub(181 * DAY_MS)).unwrap(),
                    group_id.to_hex()
                ],
            )
            .unwrap();
        assert_eq!(
            sweep_expired_group_messages(&connection, now, 180).unwrap(),
            1
        );
        let counters: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM group_log_usage WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(counters, 0);

        // Deleting a solo group removes its rows through the same delete
        // trigger, so no counter rows survive the group.
        let deleted_group = GroupId::from_bytes([0xD9; 16]);
        test_group(&mut connection, member, deleted_group, now);
        append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id: deleted_group,
                sender: member,
                epoch: 0,
                ciphertext: b"deleted",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: now,
            },
            180,
        )
        .unwrap();
        delete_solo_owner_group(&mut connection, deleted_group, member, now + 1).unwrap();
        let counters: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM group_log_usage WHERE group_id = ?1",
                params![deleted_group.to_hex()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(counters, 0);
    }

    #[test]
    fn group_log_counters_rebuild_from_legacy_rows() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("legacy-counters.db");
        let path = path.to_str().unwrap();
        let group_id = GroupId::from_bytes([0xD4; 16]);
        let sender = SynaId::from_bytes([0xD5; 16]);
        {
            let connection = Connection::open(path).unwrap();
            connection
                .execute_batch(
                    "CREATE TABLE group_messages (
                        group_id TEXT NOT NULL,
                        seq INTEGER NOT NULL,
                        sender_id TEXT NOT NULL,
                        epoch INTEGER NOT NULL,
                        ciphertext BLOB NOT NULL,
                        created_at INTEGER NOT NULL,
                        PRIMARY KEY (group_id, seq)
                    ) STRICT;",
                )
                .unwrap();
            for seq in 1..=3 {
                connection
                    .execute(
                        "INSERT INTO group_messages
                            (group_id, seq, sender_id, epoch, ciphertext, created_at)
                         VALUES (?1, ?2, ?3, 0, ?4, 1)",
                        params![
                            group_id.to_hex(),
                            seq,
                            sender.to_hex(),
                            format!("legacy-{seq}").into_bytes()
                        ],
                    )
                    .unwrap();
            }
        }
        let connection = open(path).unwrap();
        let counters: (i64, i64) = connection
            .query_row(
                "SELECT rows, bytes FROM group_log_usage WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(counters, (3, 24));
        let sender_counters: (i64, i64) = connection
            .query_row(
                "SELECT rows, bytes FROM group_log_sender_usage
                 WHERE group_id = ?1 AND sender_tag = ?2",
                params![
                    group_id.to_hex(),
                    load_sender_tag_key(&connection).unwrap().tag(sender)
                ],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(sender_counters, (3, 24));
    }

    #[test]
    fn new_group_members_must_be_registered_but_existing_rows_are_kept() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xE1; 16]);
        let member = SynaId::from_bytes([0xE2; 16]);
        let stranger = SynaId::from_bytes([0xE3; 16]);
        let group_id = GroupId::from_bytes([0xE4; 16]);
        let now = 1_000_u64;
        register(&mut connection, owner, b"owner", "owner", now).unwrap();
        register(&mut connection, member, b"member", "member", now).unwrap();

        let unknown_create = GroupMembership::new(
            group_id,
            "Unknown",
            0,
            vec![
                GroupMember::new(owner, GroupRole::Owner, now),
                GroupMember::new(stranger, GroupRole::Member, now),
            ],
            now,
            now,
            0,
        )
        .unwrap();
        assert!(matches!(
            insert_group_checked(
                &mut connection,
                &unknown_create,
                b"state",
                None,
                None,
                None,
                now,
            ),
            Err(StoreError::UnknownGroupMember)
        ));
        assert!(!group_exists(&connection, group_id).unwrap());

        let created = GroupMembership::new(
            group_id,
            "Registered",
            0,
            vec![
                GroupMember::new(owner, GroupRole::Owner, now),
                GroupMember::new(member, GroupRole::Member, now),
            ],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group_checked(
            &mut connection,
            &created,
            b"state-created",
            None,
            None,
            None,
            now,
        )
        .unwrap();

        // Adding an unregistered identity through an update is rejected.
        let unknown_update = GroupMembership::new(
            group_id,
            "Registered",
            1,
            vec![
                GroupMember::new(owner, GroupRole::Owner, now),
                GroupMember::new(member, GroupRole::Member, now),
                GroupMember::new(stranger, GroupRole::Member, now),
            ],
            now,
            now,
            1,
        )
        .unwrap();
        let guard = GroupMutationGuard {
            expected_epoch: created.epoch,
            expected_revision: created.revision,
            expected_membership_hash: created.membership_hash().unwrap(),
            actor: owner,
            actor_role: GroupRole::Owner,
        };
        assert!(matches!(
            update_group_checked(
                &mut connection,
                &unknown_update,
                b"state-unknown",
                None,
                None,
                None,
                now + 1,
                &guard,
            ),
            Err(StoreError::UnknownGroupMember)
        ));

        // A mirror row created before enforcement may remain in a later state.
        connection
            .execute(
                "INSERT INTO group_members (group_id, syna_id, role) VALUES (?1, ?2, 3)",
                params![group_id.to_hex(), stranger.to_hex()],
            )
            .unwrap();
        let legacy_update = GroupMembership::new(
            group_id,
            "Registered",
            1,
            vec![
                GroupMember::new(owner, GroupRole::Owner, now),
                GroupMember::new(member, GroupRole::Member, now),
                GroupMember::new(stranger, GroupRole::Member, now),
            ],
            now,
            now,
            1,
        )
        .unwrap();
        update_group_checked(
            &mut connection,
            &legacy_update,
            b"state-legacy",
            None,
            None,
            None,
            now + 2,
            &guard,
        )
        .unwrap();
    }

    #[test]
    fn destructive_group_mutations_recheck_role_and_revision_inside_transaction() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xD6; 16]);
        let member = SynaId::from_bytes([0xD7; 16]);
        let group_id = GroupId::from_bytes([0xD8; 16]);
        let now = 1_000_u64;
        register(&mut connection, owner, b"owner", "owner", now).unwrap();
        register(&mut connection, member, b"member", "member", now).unwrap();
        let membership = GroupMembership::new(
            group_id,
            "Guarded",
            0,
            vec![
                GroupMember::new(owner, GroupRole::Owner, now),
                GroupMember::new(member, GroupRole::Member, now),
            ],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group_checked(
            &mut connection,
            &membership,
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();
        let mut successor = membership.clone();
        successor.name = "Guarded Rename".to_owned();
        successor.revision = 1;
        successor.epoch = 1;

        // A caller whose stored mirror role does not match the role verified
        // outside the transaction is rejected.
        let wrong_role = GroupMutationGuard {
            expected_epoch: membership.epoch,
            expected_revision: membership.revision,
            expected_membership_hash: membership.membership_hash().unwrap(),
            actor: member,
            actor_role: GroupRole::Admin,
        };
        assert!(matches!(
            update_group_checked(
                &mut connection,
                &successor,
                b"state-rename",
                None,
                None,
                None,
                now + 1,
                &wrong_role,
            ),
            Err(StoreError::NotAuthorized)
        ));

        // A stale revision (another update committed after the caller read the
        // state) is rejected instead of overwriting the newer group state.
        let stale = GroupMutationGuard {
            expected_epoch: membership.epoch,
            expected_revision: membership.revision + 10,
            expected_membership_hash: membership.membership_hash().unwrap(),
            actor: owner,
            actor_role: GroupRole::Owner,
        };
        assert!(matches!(
            update_group_checked(
                &mut connection,
                &successor,
                b"state-rename",
                None,
                None,
                None,
                now + 2,
                &stale,
            ),
            Err(StoreError::GroupChanged)
        ));
        let stored: (Vec<u8>, i64) = connection
            .query_row(
                "SELECT state, revision FROM groups WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(stored, (b"state".to_vec(), 0));
    }

    #[test]
    fn group_avatar_commit_is_atomic_with_group_state() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xE5; 16]);
        let group_id = GroupId::from_bytes([0xE6; 16]);
        let now = 1_000_u64;
        register(&mut connection, owner, b"owner", "owner", now).unwrap();
        let membership = GroupMembership::new(
            group_id,
            "Avatar",
            0,
            vec![GroupMember::new(owner, GroupRole::Owner, now)],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group_checked(
            &mut connection,
            &membership,
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();
        let guard = GroupMutationGuard {
            expected_epoch: membership.epoch,
            expected_revision: membership.revision,
            expected_membership_hash: membership.membership_hash().unwrap(),
            actor: owner,
            actor_role: GroupRole::Owner,
        };

        let avatar_id = "0123456789abcdef0123456789abcdef";
        let avatar_hash = [0xA5_u8; 32];
        let mut with_avatar = membership.clone();
        with_avatar.epoch = 1;
        with_avatar.revision = 1;
        with_avatar.avatar = Some(syna_core::identity::AvatarRef {
            id: *GroupId::from_hex(avatar_id).unwrap().as_bytes(),
            hash: avatar_hash,
        });
        assert!(matches!(
            update_group_checked(
                &mut connection,
                &with_avatar,
                b"state-avatar",
                None,
                None,
                None,
                now + 1,
                &guard,
            ),
            Err(StoreError::AvatarInvalid)
        ));
        let (stored_state, stored_avatar): (Vec<u8>, Option<String>) = connection
            .query_row(
                "SELECT state, avatar_id FROM groups WHERE group_id = ?1",
                params![group_id.to_hex()],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(stored_state, b"state", "failed commit must roll back state");
        assert_eq!(stored_avatar, None);

        insert_group_avatar(
            &mut connection,
            avatar_id,
            group_id,
            owner,
            &avatar_hash,
            "image/png",
            1,
            now,
        )
        .unwrap();
        update_group_checked(
            &mut connection,
            &with_avatar,
            b"state-avatar",
            None,
            None,
            None,
            now + 2,
            &guard,
        )
        .unwrap();
        let (stored_state, stored_avatar, committed_at): (Vec<u8>, Option<String>, Option<i64>) =
            connection
                .query_row(
                    "SELECT g.state, g.avatar_id, a.committed_at
                     FROM groups g JOIN group_avatars a ON a.group_id = g.group_id
                     WHERE g.group_id = ?1 AND a.avatar_id = ?2",
                    params![group_id.to_hex(), avatar_id],
                    |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
                )
                .unwrap();
        assert_eq!(stored_state, b"state-avatar");
        assert_eq!(stored_avatar.as_deref(), Some(avatar_id));
        assert!(committed_at.is_some());
    }

    #[test]
    fn decided_join_requests_prune_from_decision_time() {
        let connection = open(":memory:").unwrap();
        let now = 100 * DAY_MS;
        let group_id = GroupId::from_bytes([0xF1; 16]);
        let old = i64::try_from(now.saturating_sub(40 * DAY_MS)).unwrap();
        let recent = i64::try_from(now.saturating_sub(DAY_MS)).unwrap();
        let group = group_id.to_hex();
        for (request_id, status, created_at, decided_at) in [
            ("00000000000000000000000000000001", "pending", old, None),
            (
                "00000000000000000000000000000002",
                "approved",
                old,
                Some(old),
            ),
            (
                "00000000000000000000000000000003",
                "rejected",
                old,
                Some(recent),
            ),
            (
                "00000000000000000000000000000004",
                "approved",
                recent,
                Some(recent),
            ),
        ] {
            connection
                .execute(
                    "INSERT INTO group_join_requests
                        (request_id, group_id, syna_id, invite_id, created_at, status,
                         decided_by, decided_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, NULL, ?7)",
                    params![
                        request_id,
                        group,
                        "000000000000000000000000000000ff",
                        "000000000000000000000000000000aa",
                        created_at,
                        status,
                        decided_at
                    ],
                )
                .unwrap();
        }
        assert_eq!(sweep_group_join_requests(&connection, now).unwrap(), 1);
        let remaining: Vec<(String, String)> = {
            let mut statement = connection
                .prepare("SELECT request_id, status FROM group_join_requests ORDER BY request_id")
                .unwrap();
            statement
                .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
                .unwrap()
                .collect::<Result<_, _>>()
                .unwrap()
        };
        assert_eq!(remaining.len(), 3);
        assert!(!remaining.iter().any(|(id, status)| {
            id == "00000000000000000000000000000002" && status == "approved"
        }));
        assert!(
            remaining.iter().any(
                |(id, status)| id == "00000000000000000000000000000003" && status == "rejected"
            )
        );
        assert!(remaining
            .iter()
            .any(|(id, status)| id == "00000000000000000000000000000001"
                && status == "pending"));
    }

    #[test]
    fn invite_sweeps_are_bounded() {
        let connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xF2; 16]);
        let now = 100 * DAY_MS;
        let old = i64::try_from(now.saturating_sub(40 * DAY_MS)).unwrap();
        let insert = |index: usize| {
            connection
                .execute(
                    "INSERT INTO invites
                        (invite_id, code_salt, code_hash, created_by, created_at,
                         expires_at, max_uses, uses, revoked_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, 1, 0, ?7)",
                    params![
                        format!("{index:032x}"),
                        vec![0_u8; CODE_SALT_BYTES],
                        vec![0_u8; CODE_HASH_BYTES],
                        owner.to_hex(),
                        old,
                        old,
                        old
                    ],
                )
                .unwrap();
        };
        for index in 0..(INVITE_SWEEP_LIMIT + 3) {
            insert(index);
        }
        assert_eq!(
            sweep_expired_invites(&connection, now).unwrap(),
            INVITE_SWEEP_LIMIT
        );
        let remaining: i64 = connection
            .query_row("SELECT COUNT(*) FROM invites", [], |row| row.get(0))
            .unwrap();
        assert_eq!(
            usize::try_from(remaining).unwrap(),
            INVITE_SWEEP_LIMIT + 3 - INVITE_SWEEP_LIMIT
        );
    }

    #[test]
    fn group_retry_ids_are_sender_scoped() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xA7; 16]);
        let member = SynaId::from_bytes([0xB8; 16]);
        let group_id = GroupId::from_bytes([0xC9; 16]);
        let now = 1_000;
        let membership = GroupMembership::new(
            group_id,
            "Retry",
            0,
            vec![
                GroupMember::new(owner, GroupRole::Owner, now),
                GroupMember::new(member, GroupRole::Member, now),
            ],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group(
            &mut connection,
            &membership,
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();
        for (seq, sender) in [(1_u64, owner), (2_u64, member)] {
            let appended = append_group_message(
                &mut connection,
                NewGroupMessage {
                    group_id,
                    sender,
                    epoch: 0,
                    ciphertext: b"ciphertext",
                    kind: "application",
                    recipient_id: None,
                    client_message_id: Some("0011223344556677"),
                    now_ms: now + seq,
                },
                180,
            )
            .unwrap();
            assert_eq!(appended.seq, seq);
            assert!(!appended.duplicate);
        }
    }
    #[test]
    fn sender_columns_hold_keyed_tags_not_syna_ids() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xC1; 16]);
        let member = SynaId::from_bytes([0xC2; 16]);
        let group_id = GroupId::from_bytes([0xC3; 16]);
        let now = 1_000_u64;
        register(&mut connection, owner, b"owner", "owner", now).unwrap();
        register(&mut connection, member, b"member", "member", now).unwrap();
        send(&mut connection, member, owner, "aa", b"envelope", now).unwrap();
        test_group(&mut connection, owner, group_id, now);
        append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: owner,
                epoch: 0,
                ciphertext: b"sealed group body",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: now,
            },
            0,
        )
        .unwrap();

        let key = load_sender_tag_key(&connection).unwrap();
        let owner_tag = key.tag(owner);

        let envelope_tag: String = connection
            .query_row("SELECT sender_tag FROM envelopes", [], |row| row.get(0))
            .unwrap();
        assert_eq!(envelope_tag, owner_tag);
        assert_ne!(envelope_tag, owner.to_hex());

        let (group_tag, sealed): (String, Vec<u8>) = connection
            .query_row(
                "SELECT sender_tag, sender_sealed FROM group_messages",
                [],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(group_tag, owner_tag);
        assert_ne!(group_tag, owner.to_hex());
        assert_eq!(key.open(&sealed).unwrap(), owner);
        assert!(!hex(&sealed).contains(&owner_tag));
        assert!(!hex(&sealed).contains(&owner.to_hex()));
        // A different sender gets an unrelated tag.
        assert_ne!(key.tag(member), owner_tag);
        // The group quota ledger uses the same tag and a separate store ledger
        // accounts the same bytes without the Syna ID.
        let usage_tag: String = connection
            .query_row("SELECT sender_tag FROM group_log_sender_usage", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(usage_tag, owner_tag);
        assert_eq!(identity_storage_used(&connection, owner).unwrap(), 17);
    }

    #[test]
    fn sender_tag_migration_backfills_and_removes_the_raw_columns() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("legacy-sender.db");
        let path = path.to_str().unwrap();
        let sender = SynaId::from_bytes([0xD1; 16]);
        let mailbox = SynaId::from_bytes([0xD2; 16]);
        let group_id = GroupId::from_bytes([0xD3; 16]);
        {
            let legacy = Connection::open(path).unwrap();
            legacy
                .execute_batch(
                    r#"
                    CREATE TABLE mailboxes (
                        syna_id TEXT PRIMARY KEY,
                        next_seq INTEGER NOT NULL DEFAULT 1
                    ) STRICT;
                    CREATE TABLE envelopes (
                        mailbox_id TEXT NOT NULL,
                        seq INTEGER NOT NULL,
                        envelope_id TEXT NOT NULL,
                        sender TEXT NOT NULL DEFAULT '',
                        envelope BLOB NOT NULL,
                        received_at INTEGER NOT NULL,
                        expires_at INTEGER NOT NULL,
                        PRIMARY KEY (mailbox_id, seq)
                    ) STRICT;
                    CREATE TABLE group_messages (
                        group_id TEXT NOT NULL,
                        seq INTEGER NOT NULL,
                        sender_id TEXT NOT NULL,
                        epoch INTEGER NOT NULL,
                        ciphertext BLOB NOT NULL,
                        created_at INTEGER NOT NULL,
                        kind TEXT NOT NULL DEFAULT 'application',
                        recipient_id TEXT,
                        client_message_id TEXT,
                        PRIMARY KEY (group_id, seq)
                    ) STRICT;
                    CREATE TABLE group_log_sender_usage (
                        group_id TEXT NOT NULL,
                        sender_id TEXT NOT NULL,
                        rows INTEGER NOT NULL DEFAULT 0,
                        bytes INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY (group_id, sender_id)
                    ) STRICT;
                    "#,
                )
                .unwrap();
            legacy
                .execute(
                    "INSERT INTO mailboxes (syna_id, next_seq) VALUES (?1, 2)",
                    params![mailbox.to_hex()],
                )
                .unwrap();
            legacy
                .execute(
                    "INSERT INTO envelopes
                        (mailbox_id, seq, envelope_id, sender, envelope, received_at, expires_at)
                     VALUES (?1, 1, 'legacy', ?2, ?3, 1, 9999999)",
                    params![mailbox.to_hex(), sender.to_hex(), b"body".as_slice()],
                )
                .unwrap();
            legacy
                .execute(
                    "INSERT INTO group_messages
                        (group_id, seq, sender_id, epoch, ciphertext, created_at, kind)
                     VALUES (?1, 1, ?2, 0, ?3, 1, 'application')",
                    params![group_id.to_hex(), sender.to_hex(), b"ciphertext".as_slice()],
                )
                .unwrap();
            legacy
                .execute(
                    "INSERT INTO group_log_sender_usage (group_id, sender_id, rows, bytes)
                     VALUES (?1, ?2, 1, 10)",
                    params![group_id.to_hex(), sender.to_hex()],
                )
                .unwrap();
        }

        let connection = open(path).unwrap();
        let key = load_sender_tag_key(&connection).unwrap();
        let tag = key.tag(sender);
        let envelope_tag: String = connection
            .query_row("SELECT sender_tag FROM envelopes", [], |row| row.get(0))
            .unwrap();
        assert_eq!(envelope_tag, tag);
        assert!(!has_column(&connection, "envelopes", "sender").unwrap());
        assert!(!has_column(&connection, "group_messages", "sender_id").unwrap());
        assert!(!has_column(&connection, "group_log_sender_usage", "sender_id").unwrap());
        let (group_tag, sealed, usage_tag): (String, Vec<u8>, String) = connection
            .query_row(
                "SELECT m.sender_tag, m.sender_sealed, u.sender_tag
                 FROM group_messages m JOIN group_log_sender_usage u USING (group_id)",
                [],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(group_tag, tag);
        assert_eq!(usage_tag, tag);
        assert_eq!(key.open(&sealed).unwrap(), sender);
        let raw_key = std::fs::read(sender_tag_key_path(Path::new(path))).unwrap();
        assert_eq!(raw_key.len(), 32);
        let db_key: Option<Vec<u8>> = connection
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'sender_tag_key'",
                [],
                |row| row.get(0),
            )
            .optional()
            .unwrap();
        assert!(db_key.is_none(), "the raw key must leave the database");
        // Reopening an already-migrated database is idempotent.
        drop(connection);
        let reopened = open(path).unwrap();
        assert_eq!(
            reopened
                .query_row("SELECT sender_tag FROM envelopes", [], |row| {
                    row.get::<_, String>(0)
                })
                .unwrap(),
            tag
        );
    }

    #[test]
    fn sender_tag_migration_rolls_back_on_a_bad_legacy_row() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("broken-legacy-sender.db");
        let path = path.to_str().unwrap();
        {
            let legacy = Connection::open(path).unwrap();
            legacy
                .execute_batch(
                    r#"
                    CREATE TABLE envelopes (
                        mailbox_id TEXT,
                        seq INTEGER,
                        envelope_id TEXT,
                        sender TEXT NOT NULL DEFAULT '',
                        envelope BLOB NOT NULL,
                        received_at INTEGER NOT NULL
                    );
                    "#,
                )
                .unwrap();
            legacy
                .execute(
                    "INSERT INTO envelopes
                        (mailbox_id, seq, envelope_id, sender, envelope, received_at)
                     VALUES ('ok', 1, 'one', 'aa', X'01', 1)",
                    [],
                )
                .unwrap();
            // A NULL mailbox violates the new NOT NULL column during backfill.
            legacy
                .execute(
                    "INSERT INTO envelopes
                        (mailbox_id, seq, envelope_id, sender, envelope, received_at)
                     VALUES (NULL, 2, 'two', 'aa', X'02', 1)",
                    [],
                )
                .unwrap();
        }
        assert!(
            open(path).is_err(),
            "a bad legacy row must abort the upgrade"
        );
        // The whole transaction rolled back: the raw table and both rows remain
        // and the tag column was never committed.
        let connection = Connection::open(path).unwrap();
        assert!(has_column(&connection, "envelopes", "sender").unwrap());
        assert!(!has_column(&connection, "envelopes", "sender_tag").unwrap());
        let rows: i64 = connection
            .query_row("SELECT COUNT(*) FROM envelopes", [], |row| row.get(0))
            .unwrap();
        assert_eq!(rows, 2);
        let marker: Option<Vec<u8>> = connection
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'sender_tag_schema'",
                [],
                |row| row.get(0),
            )
            .optional()
            .unwrap();
        assert!(marker.is_none());
    }

    #[test]
    fn a_tagged_database_without_its_key_fails_closed() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("lost-key.db");
        let path = path.to_str().unwrap();
        {
            let connection = open(path).unwrap();
            let key_path = sender_tag_key_path(Path::new(path));
            assert!(key_path.is_file());
            std::fs::remove_file(key_path).unwrap();
            drop(connection);
        }
        assert!(matches!(open(path), Err(StoreError::SenderTagKeyMissing)));
    }

    #[test]
    fn a_newer_sender_tag_schema_is_refused() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("newer-sender.db");
        let path = path.to_str().unwrap();
        {
            let connection = open(path).unwrap();
            write_server_meta(&connection, SENDER_TAG_SCHEMA_META, b"2").unwrap();
        }
        assert!(matches!(open(path), Err(StoreError::SenderTagDowngrade)));
    }

    #[test]
    fn identity_deletion_removes_the_sender_storage_ledger_row() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xE1; 16]);
        let member = SynaId::from_bytes([0xE2; 16]);
        let group_id = GroupId::from_bytes([0xE3; 16]);
        let now = 1_000_u64;
        register(&mut connection, owner, b"owner", "owner", now).unwrap();
        register(&mut connection, member, b"member", "member", now).unwrap();
        let membership = GroupMembership::new(
            group_id,
            "Delete",
            0,
            vec![
                GroupMember::new(owner, GroupRole::Owner, now),
                GroupMember::new(member, GroupRole::Member, now),
            ],
            now,
            now,
            0,
        )
        .unwrap();
        insert_group(
            &mut connection,
            &membership,
            b"state",
            None,
            None,
            None,
            now,
        )
        .unwrap();
        append_group_message(
            &mut connection,
            NewGroupMessage {
                group_id,
                sender: member,
                epoch: 0,
                ciphertext: b"member ciphertext",
                kind: "application",
                recipient_id: None,
                client_message_id: None,
                now_ms: now,
            },
            0,
        )
        .unwrap();
        let member_tag = load_sender_tag_key(&connection).unwrap().tag(member);
        assert_eq!(identity_storage_used(&connection, member).unwrap(), 17);
        // Simulate the member having left the group; deletion then removes the
        // quota row without retaining a tag-to-ID mapping.
        connection
            .execute(
                "DELETE FROM group_members WHERE syna_id = ?1",
                params![member.to_hex()],
            )
            .unwrap();
        delete_identity(&mut connection, member, &[0xAA_u8; 32], now + 1).unwrap();
        let remaining: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM storage_sender_ledger WHERE sender_tag = ?1",
                params![member_tag],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(remaining, 0);
    }
}

#[cfg(test)]
mod audit_chain_tests {
    use super::*;

    fn seeded() -> Connection {
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([7_u8; 16]);
        for index in 0..5_u64 {
            insert_audit(
                &connection,
                actor,
                "test.action",
                Some(&format!("target-{index}")),
                None,
                index,
            )
            .unwrap();
        }
        connection
    }

    #[test]
    fn a_clean_chain_verifies_and_reports_the_head() {
        let connection = seeded();
        let report = verify_audit_chain(&connection).unwrap();
        assert_eq!(report.entries, 5);
        assert_eq!(report.head_id, 5);
        assert_ne!(report.head, [0_u8; 32]);
    }

    #[test]
    fn editing_a_row_breaks_the_chain_at_that_entry() {
        let connection = seeded();
        connection
            .execute("UPDATE audit_log SET target = 'tampered' WHERE id = 3", [])
            .unwrap();
        match verify_audit_chain(&connection) {
            Err(StoreError::AuditChainBroken { id }) => assert_eq!(id, 3),
            other => panic!("expected a broken chain, got {other:?}"),
        }
    }

    #[test]
    fn deleting_a_middle_row_breaks_the_chain() {
        let connection = seeded();
        connection
            .execute("DELETE FROM audit_log WHERE id = 3", [])
            .unwrap();
        match verify_audit_chain(&connection) {
            Err(StoreError::AuditChainBroken { id }) => assert_eq!(id, 4),
            other => panic!("expected a broken chain, got {other:?}"),
        }
    }

    #[test]
    fn truncating_the_tail_breaks_the_chain() {
        let connection = seeded();
        connection
            .execute("DELETE FROM audit_log WHERE id = 5", [])
            .unwrap();
        assert!(matches!(
            verify_audit_chain(&connection),
            Err(StoreError::AuditChainBroken { .. })
        ));
    }

    #[test]
    fn retention_pruning_reanchors_without_breaking_the_chain() {
        // Hashes cover `created_at`, so the timestamps must be chosen before the
        // rows are chained; rewriting them afterwards is exactly the tamper case.
        let now = 100 * DAY_MS;
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([7_u8; 16]);
        for (index, created_at) in [0_u64, 0, now, now, now].into_iter().enumerate() {
            insert_audit(
                &connection,
                actor,
                "test.action",
                Some(&format!("target-{index}")),
                None,
                created_at,
            )
            .unwrap();
        }
        let swept = sweep_expired_audit(&connection, now, 30).unwrap();
        assert_eq!(swept, 2);
        let report = verify_audit_chain(&connection).unwrap();
        assert_eq!(report.entries, 3);
        assert_eq!(report.head_id, 5);
    }

    #[test]
    fn cap_pruning_reanchors_without_breaking_the_chain() {
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([9_u8; 16]);
        for index in 0..(AUDIT_LOG_MAX_ENTRIES + 3) {
            insert_audit(
                &connection,
                actor,
                "test.action",
                None,
                None,
                u64::try_from(index).unwrap(),
            )
            .unwrap();
        }
        let total: i64 = connection
            .query_row("SELECT COUNT(*) FROM audit_log", [], |row| row.get(0))
            .unwrap();
        assert_eq!(total, AUDIT_LOG_MAX_ENTRIES);
        let report = verify_audit_chain(&connection).unwrap();
        assert_eq!(report.entries as i64, AUDIT_LOG_MAX_ENTRIES);
    }

    #[test]
    fn legacy_rows_are_backfilled_on_open() {
        let connection = open(":memory:").unwrap();
        // Simulate a database written before the chain existed.
        connection
            .execute(
                "INSERT INTO audit_log (actor, action, target, created_at, metadata)
                 VALUES ('aa', 'legacy.action', NULL, 1, NULL)",
                [],
            )
            .unwrap();
        ensure_audit_chain(&connection).unwrap();
        let report = verify_audit_chain(&connection).unwrap();
        assert_eq!(report.entries, 1);
        assert_eq!(report.head_id, 1);
    }
}

#[cfg(test)]
mod invite_kdf_tests {
    use super::*;

    #[test]
    fn a_new_invite_records_the_current_kdf_parameters() {
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([3_u8; 16]);
        let invite_id =
            create_invite(&connection, actor, "ABC12-DEF34", 1_000, 100_000, 1).unwrap();
        let (memory, iterations, parallelism): (i64, i64, i64) = connection
            .query_row(
                "SELECT kdf_memory_kib, kdf_iterations, kdf_parallelism FROM invites
                 WHERE invite_id = ?1",
                params![invite_id],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(memory, i64::from(CODE_ARGON2_MEMORY_KIB));
        assert_eq!(iterations, i64::from(CODE_ARGON2_ITERATIONS));
        assert_eq!(parallelism, i64::from(CODE_ARGON2_PARALLELISM));
    }

    #[test]
    fn verification_uses_the_stored_parameters_not_the_current_constants() {
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([4_u8; 16]);
        let invite_id =
            create_invite(&connection, actor, "GGGGG-HHHHH", 1_000, 100_000, 1).unwrap();
        let candidates = invite_candidates(&connection, Some(&invite_id), 1_500).unwrap();
        assert_eq!(
            matching_invite(&candidates, "GGGGG-HHHHH").as_deref(),
            Some(invite_id.as_str())
        );

        // Rewrite only the recorded cost. If verification ignored the stored
        // parameters (the pre-SRV-12 behaviour) the code would still match.
        connection
            .execute(
                "UPDATE invites SET kdf_memory_kib = 8192 WHERE invite_id = ?1",
                params![invite_id],
            )
            .unwrap();
        let candidates = invite_candidates(&connection, Some(&invite_id), 1_500).unwrap();
        assert_eq!(matching_invite(&candidates, "GGGGG-HHHHH"), None);
    }

    #[test]
    fn a_legacy_invite_with_migration_defaults_still_verifies() {
        // `ALTER TABLE ... DEFAULT` gives pre-existing rows the current cost,
        // and the `None` path is the defensive fallback for a row that somehow
        // lost its parameters.
        assert_eq!(KdfParams::from_stored(None, None, None), KdfParams::CURRENT);
        let connection = open(":memory:").unwrap();
        let actor = SynaId::from_bytes([5_u8; 16]);
        let invite_id =
            create_invite(&connection, actor, "JJJJJ-KKKKK", 1_000, 100_000, 1).unwrap();
        connection
            .execute(
                "UPDATE invites SET kdf_memory_kib = 65536, kdf_iterations = 3,
                    kdf_parallelism = 1 WHERE invite_id = ?1",
                params![invite_id],
            )
            .unwrap();
        let candidates = invite_candidates(&connection, Some(&invite_id), 1_500).unwrap();
        assert_eq!(
            matching_invite(&candidates, "JJJJJ-KKKKK").as_deref(),
            Some(invite_id.as_str())
        );
    }
}

#[cfg(test)]
mod seed_protection_tests {
    // `std::env::set_var` is unsafe in edition 2024; the scenarios are
    // serialized by ENV_LOCK and no other test reads the variable.
    #![allow(unsafe_code)]

    use super::*;
    use std::io::Write;
    use std::sync::MutexGuard;

    struct PassphraseEnv {
        _guard: MutexGuard<'static, ()>,
        previous: Option<std::ffi::OsString>,
    }

    fn install(path: &std::path::Path) -> PassphraseEnv {
        let guard = crate::at_rest::TEST_ENV_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let previous = std::env::var_os("SYNA_SERVER_SEED_PASSPHRASE_FILE");
        // SAFETY: the environment is process-global; the scenario is serialized
        // by ENV_LOCK and no other test reads this variable.
        unsafe {
            std::env::set_var("SYNA_SERVER_SEED_PASSPHRASE_FILE", path);
        }
        PassphraseEnv {
            _guard: guard,
            previous,
        }
    }

    fn clear() -> PassphraseEnv {
        let guard = crate::at_rest::TEST_ENV_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let previous = std::env::var_os("SYNA_SERVER_SEED_PASSPHRASE_FILE");
        // SAFETY: see `install`.
        unsafe {
            std::env::remove_var("SYNA_SERVER_SEED_PASSPHRASE_FILE");
        }
        PassphraseEnv {
            _guard: guard,
            previous,
        }
    }

    impl Drop for PassphraseEnv {
        fn drop(&mut self) {
            // SAFETY: see `install`.
            unsafe {
                match self.previous.take() {
                    Some(value) => std::env::set_var("SYNA_SERVER_SEED_PASSPHRASE_FILE", value),
                    None => std::env::remove_var("SYNA_SERVER_SEED_PASSPHRASE_FILE"),
                }
            }
        }
    }

    fn write_passphrase(
        directory: &std::path::Path,
        name: &str,
        value: &str,
    ) -> std::path::PathBuf {
        let path = directory.join(name);
        let mut file = std::fs::OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .open(&path)
            .expect("passphrase file");
        writeln!(file, "{value}").expect("write passphrase");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600))
                .expect("passphrase mode");
        }
        path
    }

    #[test]
    fn without_a_passphrase_the_seed_stays_plaintext() {
        let _env = clear();
        let connection = open(":memory:").unwrap();
        let seed = load_or_create_server_seed(&connection).unwrap();
        let stored: Vec<u8> = connection
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'server_seed'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(stored, seed);
    }

    #[test]
    fn a_passphrase_seals_the_seed_and_reloads_the_same_identity() {
        let directory = tempfile::tempdir().unwrap();
        let database = directory.path().join("syna.db");
        let database = database.to_string_lossy().into_owned();
        let path = write_passphrase(directory.path(), "seed.pass", "correct horse");
        let _env = install(&path);

        let connection = open(&database).unwrap();
        let seed = load_or_create_server_seed(&connection).unwrap();
        let sealed: Vec<u8> = connection
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'server_seed_sealed'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_ne!(sealed, seed, "the sealed value must not be the raw seed");
        let raw: Option<Vec<u8>> = connection
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'server_seed'",
                [],
                |row| row.get(0),
            )
            .optional()
            .unwrap();
        assert!(raw.is_none(), "the plaintext copy is removed after sealing");
        drop(connection);

        let reopened = open(&database).unwrap();
        assert_eq!(load_or_create_server_seed(&reopened).unwrap(), seed);
    }

    #[test]
    fn a_wrong_passphrase_fails_closed_instead_of_regenerating() {
        let directory = tempfile::tempdir().unwrap();
        let database = directory.path().join("syna.db");
        let database = database.to_string_lossy().into_owned();
        let good = write_passphrase(directory.path(), "good.pass", "correct horse");
        let bad = write_passphrase(directory.path(), "bad.pass", "wrong horse");

        let seed = {
            let _env = install(&good);
            let connection = open(&database).unwrap();
            load_or_create_server_seed(&connection).unwrap()
        };

        {
            let _env = install(&bad);
            let connection = open(&database).unwrap();
            assert!(matches!(
                load_or_create_server_seed(&connection),
                Err(StoreError::SealedSecret)
            ));
        }
        // The stored sealed value is untouched, so the identity is recoverable
        // with the right passphrase.
        let _env = install(&good);
        let connection = open(&database).unwrap();
        assert_eq!(load_or_create_server_seed(&connection).unwrap(), seed);
    }

    #[test]
    fn a_sealed_seed_without_a_passphrase_fails_closed() {
        let directory = tempfile::tempdir().unwrap();
        let database = directory.path().join("syna.db");
        let database = database.to_string_lossy().into_owned();
        let path = write_passphrase(directory.path(), "seed.pass", "correct horse");
        {
            let _env = install(&path);
            let connection = open(&database).unwrap();
            load_or_create_server_seed(&connection).unwrap();
        }
        let _env = clear();
        let connection = open(&database).unwrap();
        assert!(matches!(
            load_or_create_server_seed(&connection),
            Err(StoreError::SealedSecret)
        ));
    }

    #[test]
    fn a_world_readable_passphrase_file_is_rejected() {
        let directory = tempfile::tempdir().unwrap();
        let path = write_passphrase(directory.path(), "seed.pass", "correct horse");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o644)).unwrap();
        }
        let _env = install(&path);
        let connection = open(":memory:").unwrap();
        assert!(matches!(
            load_or_create_server_seed(&connection),
            Err(StoreError::SealedSecret)
        ));
    }
    #[test]
    fn sealed_tokens_expire_are_single_use_and_idempotent() {
        let mut connection = open(":memory:").unwrap();
        let owner = SynaId::from_bytes([0xE7; 16]);
        let now = 1_000_u64;
        register(&mut connection, owner, b"owner", "owner", now).unwrap();
        let (tokens, _) = issue_sealed_tokens(&mut connection, owner, 2, now).unwrap();
        assert_eq!(tokens.len(), 2);
        connection
            .execute("UPDATE sealed_tokens SET expires_at = 0", [])
            .unwrap();
        let expired: [u8; 32] = tokens[0].as_slice().try_into().unwrap();
        let error = send_sealed_capped(&mut connection, owner, &expired, "aa", b"v2", now, 1024)
            .unwrap_err();
        assert!(matches!(error, StoreError::SealedTokenInvalid));

        let (tokens, _) = issue_sealed_tokens(&mut connection, owner, 1, now).unwrap();
        let token: [u8; 32] = tokens[0].as_slice().try_into().unwrap();
        let seq =
            send_sealed_capped(&mut connection, owner, &token, "bb", b"v2", now, 1024).unwrap();
        assert_eq!(seq, 1);
        assert_eq!(
            send_sealed_capped(&mut connection, owner, &token, "bb", b"v2", now, 1024).unwrap(),
            1,
            "an identical retry is idempotent"
        );
        let error =
            send_sealed_capped(&mut connection, owner, &token, "cc", b"v2", now, 1024).unwrap_err();
        assert!(matches!(error, StoreError::SealedTokenUsed));
    }
}
