//! 1:1 handshake and ratchet session.
//!
//! This is a first implementation of the Syna v0.1 X3DH-like handshake and
//! Double Ratchet-like state machine. It is not audited. Group messages use the
//! same pairwise ratchet with group routing fields in the authenticated header;
//! there is no group key or group ratchet.

use crate::capability::{
    CAPABILITY_HEADER_CONFIDENTIALITY, CAPABILITY_PQXDH, CAPABILITY_SESSION_REKEY, Capabilities,
};
use crate::cbor::{self, CborError};
use crate::crypto::{
    self, AeadKey, CryptoError, KEY_LEN, NONCE_LEN, TAG_LEN, X25519KeyPair, domain_separator,
    hkdf_expand, hkdf_sha256, hmac_sha256, random_bytes, sha256,
};
use crate::encoding::EncodingError;
use crate::envelope::{
    ENVELOPE_VERSION, Envelope, EnvelopeError, EnvelopeType, EnvelopeV2, HandshakeHeader, Header,
    RatchetHeader, SUITE_CLASSIC, SUITE_HYBRID, V1_DEVICE_ID,
};
use crate::identity::{Identity, IdentityDoc, IdentityError};
use crate::padding::{PAD_BUCKETS, PAD_LEN_BYTES};
use crate::pq::{self, MLKEM768_CT_LEN, MLKEM768_EK_LEN};
use crate::prekey::{
    OneTimePreKeyRecord, PQ_ONE_TIME_PREKEY_ID_FLAG, PREKEY_BUNDLE_VERSION,
    PREKEY_BUNDLE_VERSION_V2, PqOneTimePreKeyRecord, PqSignedPreKeyRecord, PreKeyBundle,
    PreKeyError, SignedPreKeyRecord,
};
use crate::{MessageId, SynaId};
use ciborium::value::Value;
use std::collections::{BTreeMap, VecDeque};
use thiserror::Error;
use zeroize::{Zeroize, Zeroizing};

/// Maximum skipped message keys in one chain.
pub const MAX_SKIP: u32 = 1_000;
/// Maximum skipped message keys in a session.
pub const MAX_TOTAL_SKIP: usize = 2_000;
/// Maximum ratchet public keys retained for replay protection in one session.
///
/// The oldest key is forgotten when the bound is reached. The protocol does
/// not specify a bound; this value only needs to cover realistic network
/// reordering while keeping serialized session state small.
pub const MAX_USED_RATCHET_PUBS: usize = 256;

/// Maximum age of a 1:1 session before it must be rekeyed (30 days).
///
/// PQXDH protects establishment only. The root/chain ratchet remains
/// classical, so a quantum adversary that records a session can derive later
/// keys after the first ratchet. Bounding the session lifetime bounds that
/// exposure window; it does **not** provide PQ forward secrecy.
pub const MAX_SESSION_AGE_MS: u64 = 30 * 24 * 60 * 60 * 1_000;
/// Maximum ratchet steps (sent plus received) in one 1:1 session.
///
/// Counting both directions makes the bound depend on the session, not on one
/// peer's send volume. Control envelopes (receipt/typing) consume a chain step
/// too, so they count.
pub const MAX_SESSION_MESSAGES: u64 = 10_000;
/// Maximum plaintext bytes (sent plus received) in one 1:1 session (8 GiB).
pub const MAX_SESSION_BYTES: u64 = 8 * 1024 * 1024 * 1024;

/// The pure session-lifetime policy.
///
/// This type is the single place the client and the tests agree on a bound.
/// The default is used by [`Session`]; a test or a client with a stricter
/// policy can evaluate [`SessionLifetimePolicy::exceeds`] directly.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SessionLifetimePolicy {
    /// Maximum age in milliseconds.
    pub max_age_ms: u64,
    /// Maximum ratchet steps in either direction.
    pub max_messages: u64,
    /// Maximum plaintext bytes in either direction.
    pub max_bytes: u64,
}

impl SessionLifetimePolicy {
    /// The shipped policy: 30 days, 10,000 ratchet steps, or 8 GiB.
    pub const DEFAULT: Self = Self {
        max_age_ms: MAX_SESSION_AGE_MS,
        max_messages: MAX_SESSION_MESSAGES,
        max_bytes: MAX_SESSION_BYTES,
    };

    /// Returns whether `lifetime` is over any bound at `now_ms`.
    ///
    /// A legacy serialized state (`established_at_ms == 0`) is not tracked yet
    /// and reports `false`; the first new operation stamps it and from then on
    /// the bound applies. An untracked state must not be treated as infinitely
    /// old, or an upgrade would brick every live session.
    #[must_use]
    pub const fn exceeds(self, lifetime: SessionLifetime, now_ms: u64) -> bool {
        if lifetime.established_at_ms == 0 {
            return false;
        }
        let age_ms = now_ms.saturating_sub(lifetime.established_at_ms);
        age_ms >= self.max_age_ms
            || lifetime.messages >= self.max_messages
            || lifetime.bytes >= self.max_bytes
    }
}

impl Default for SessionLifetimePolicy {
    fn default() -> Self {
        Self::DEFAULT
    }
}

/// Per-session lifetime counters, serialized with the ratchet state (key 18).
///
/// `established_at_ms` is the SESSION_INIT timestamp, so both peers agree on
/// the age. `messages` and `bytes` count ratchet steps and plaintext in both
/// directions. Zero means "legacy state, not tracked yet".
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct SessionLifetime {
    /// Unix milliseconds of the accepted SESSION_INIT, or 0 for a legacy state.
    pub established_at_ms: u64,
    /// Ratchet steps in both directions.
    pub messages: u64,
    /// Plaintext bytes in both directions.
    pub bytes: u64,
}

impl SessionLifetime {
    /// Stamps a legacy state at `now_ms` on first use.
    fn tracked_at(self, now_ms: u64) -> Self {
        if self.established_at_ms == 0 {
            Self {
                established_at_ms: now_ms,
                ..self
            }
        } else {
            self
        }
    }

    fn after_step(self, plaintext_len: usize) -> Self {
        Self {
            messages: self.messages.saturating_add(1),
            bytes: self
                .bytes
                .saturating_add(u64::try_from(plaintext_len).unwrap_or(u64::MAX)),
            ..self
        }
    }
}

/// The policy used by live [`Session`] values.
const SESSION_LIFETIME_POLICY: SessionLifetimePolicy = SessionLifetimePolicy::DEFAULT;

type SkippedKeyId = ([u8; KEY_LEN], u32);
type SkippedKey = ([u8; KEY_LEN], [u8; NONCE_LEN]);
type ChainStep = ([u8; KEY_LEN], [u8; KEY_LEN], [u8; NONCE_LEN]);

/// Errors returned by handshake and ratchet operations.
#[derive(Debug, Error)]
pub enum SessionError {
    /// CBOR failed.
    #[error("session CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// Cryptography failed.
    #[error("session crypto error: {0}")]
    Crypto(#[from] CryptoError),
    /// A prekey failed.
    #[error("session prekey error: {0}")]
    PreKey(#[from] PreKeyError),
    /// An identity failed.
    #[error("session identity error: {0}")]
    Identity(#[from] IdentityError),
    /// An envelope failed.
    #[error("session envelope error: {0}")]
    Envelope(#[from] EnvelopeError),
    /// An identifier failed.
    #[error("session encoding error: {0}")]
    Encoding(#[from] EncodingError),
    /// The handshake transcript or session ID did not match.
    #[error("invalid handshake")]
    InvalidHandshake,
    /// A SESSION_INIT for an existing session was replayed.
    #[error("SESSION_INIT was already accepted")]
    InitReplay,
    /// A SESSION_INIT is older than the one already accepted.
    #[error("SESSION_INIT is older than the accepted session")]
    StaleInit,
    /// A SESSION_INIT would replace an existing session without an explicit reset.
    #[error("a session already exists for this peer")]
    SessionExists,
    /// The session or envelope was addressed to the wrong party.
    #[error("session party mismatch")]
    PartyMismatch,
    /// A ratchet key was unavailable.
    #[error("ratchet key unavailable")]
    MissingRatchetKey,
    /// The message number was too far ahead or already expired.
    #[error("message is outside the replay window")]
    ReplayWindow,
    /// The skipped-key cache is full.
    #[error("skipped-key cache is full")]
    SkipOverflow,
    /// The AEAD tag or plaintext was invalid.
    #[error("message authentication failed")]
    Authentication,
    /// The payload does not fit any padding bucket.
    #[error("payload is too large for padding")]
    PayloadTooLarge,
    /// The decrypted padding suffix is malformed.
    #[error("invalid message padding")]
    InvalidPadding,
    /// The envelope suite does not match the established session suite.
    ///
    /// This is the no-silent-downgrade boundary: a v2 session never accepts a
    /// v1 envelope in either direction.
    #[error("envelope suite does not match the session suite")]
    SuiteMismatch,
    /// A v2 session or bundle was requested without both sides' PQXDH
    /// capability.
    #[error("PQXDH is not negotiated for this peer")]
    PqxdhNotNegotiated,
    /// The session reached its lifetime bound and must be rekeyed.
    ///
    /// The session still decrypts in-flight traffic; only new encryption is
    /// refused. Callers MUST establish a fresh session instead of silently
    /// continuing past the bound.
    #[error("session lifetime bound reached; a rekey is required")]
    RekeyRequired,
    /// The peer did not negotiate the session-rekey capability.
    #[error("session rekey is not negotiated for this peer")]
    RekeyNotNegotiated,
    /// A rekey SESSION_INIT was missing the authenticated rekey marker.
    #[error("SESSION_INIT is not an explicit rekey")]
    RekeyMarkerMissing,
    /// A rekey would downgrade an established PQXDH session to classic.
    ///
    /// This is intentionally a distinct, user-visible error: the client must
    /// warn and require an explicit decision rather than accept a silent
    /// downgrade after suite 2 was established.
    #[error("rekey would downgrade a PQXDH session to classic; refusing silent downgrade")]
    DowngradeRejected,
    /// Header confidentiality was requested for a peer that did not advertise it.
    ///
    /// This is the capability gate for envelope v2: refusing is the default,
    /// and there is no fallback that silently sends a plaintext header.
    #[error("header confidentiality is not negotiated for this peer")]
    HeaderConfidentialityNotNegotiated,
    /// The envelope layout does not match the session's header-confidentiality
    /// setting.
    ///
    /// A header-confidential session only accepts [`EnvelopeV2`], and a legacy
    /// session only accepts [`Envelope`]. This is the no-silent-downgrade
    /// boundary for MET-13.
    #[error("envelope layout does not match the session's header confidentiality")]
    EnvelopeVersionMismatch,
}

/// A newly initiated session and its SESSION_INIT envelope.
pub struct Initiation {
    /// Established initiator session.
    pub session: Session,
    /// SESSION_INIT envelope to send to the responder.
    pub envelope: Envelope,
}

/// A newly initiated header-confidential session and its v2 SESSION_INIT.
pub struct InitiationV2 {
    /// Established initiator session (`header_confidentiality() == true`).
    pub session: Session,
    /// SESSION_INIT envelope v2 to send to the responder.
    pub envelope: EnvelopeV2,
}

/// A prepared encryption together with the session state that follows it.
///
/// `next_state` is the serialized state produced by [`Session::to_state_bytes`]
/// after applying `envelope`. Callers MUST persist `next_state` before exposing
/// `envelope` to the network:
///
/// - If the caller crashes after persisting `next_state` but before sending, it
///   may resend `envelope` unchanged.
/// - If the caller crashes before persisting `next_state`, it MUST NOT send
///   `envelope`.
///
/// This ordering prevents reusing a `(message_key, nonce)` pair after a crash.
/// `next_state` contains secret key material and is zeroized when this value is
/// dropped; callers that copy it must zeroize the copy after use.
pub struct PendingEncryption {
    /// Envelope to send.
    pub envelope: Envelope,
    /// Self-contained serialized session state after this encryption.
    pub next_state: Zeroizing<Vec<u8>>,
}

impl PendingEncryption {
    fn into_envelope(mut self) -> Envelope {
        self.next_state.zeroize();
        self.envelope
    }
}

/// A prepared header-confidential encryption and the state that follows it.
///
/// The persist-before-send rule is identical to [`PendingEncryption`].
pub struct PendingEncryptionV2 {
    /// Envelope v2 to send.
    pub envelope: EnvelopeV2,
    /// Self-contained serialized session state after this encryption.
    pub next_state: Zeroizing<Vec<u8>>,
}

impl PendingEncryptionV2 {
    fn into_envelope(mut self) -> EnvelopeV2 {
        self.next_state.zeroize();
        self.envelope
    }
}

/// Internal result of staging an encryption before committing ratchet state.
struct PreparedEncryption {
    envelope: Envelope,
    sealed: Option<EnvelopeV2>,
    next_state: Zeroizing<Vec<u8>>,
}

struct GroupRouting {
    group_id: [u8; 16],
    epoch: u64,
    membership_hash: [u8; 32],
}

/// Appends one X25519 shared secret to a handshake key pool.
///
/// The shared secret is a temporary `[u8; 32]`; wrapping it in [`Zeroizing`]
/// means the copy is wiped even when the pool later fails to be built.
fn mix_shared_secret(pool: &mut Vec<u8>, shared: [u8; KEY_LEN]) {
    let shared = Zeroizing::new(shared);
    pool.extend_from_slice(shared.as_slice());
}

/// Pads a payload into the smallest protocol bucket.
fn pad_payload(payload: &[u8]) -> Result<Vec<u8>, SessionError> {
    let needed = TAG_LEN
        .checked_add(PAD_LEN_BYTES)
        .and_then(|value| value.checked_add(payload.len()))
        .ok_or(SessionError::PayloadTooLarge)?;
    let bucket = PAD_BUCKETS
        .iter()
        .copied()
        .find(|candidate| *candidate >= needed)
        .ok_or(SessionError::PayloadTooLarge)?;
    let padded_len = bucket - TAG_LEN;
    let pad_len = padded_len - PAD_LEN_BYTES - payload.len();
    let mut padded = Vec::with_capacity(padded_len);
    padded.extend_from_slice(payload);
    padded.resize(padded.len() + pad_len, 0);
    padded.extend_from_slice(
        &u32::try_from(pad_len)
            .map_err(|_| SessionError::PayloadTooLarge)?
            .to_be_bytes(),
    );
    Ok(padded)
}

/// Validates and removes protocol padding from an authenticated plaintext.
fn unpad_payload(padded: &[u8]) -> Result<&[u8], SessionError> {
    if padded.len() < PAD_LEN_BYTES {
        return Err(SessionError::InvalidPadding);
    }
    let suffix = &padded[padded.len() - PAD_LEN_BYTES..];
    let pad_len = u32::from_be_bytes(
        suffix
            .try_into()
            .map_err(|_| SessionError::InvalidPadding)?,
    ) as usize;
    if pad_len > padded.len() - PAD_LEN_BYTES {
        return Err(SessionError::InvalidPadding);
    }
    let payload_len = padded.len() - PAD_LEN_BYTES - pad_len;
    if padded[payload_len..padded.len() - PAD_LEN_BYTES]
        .iter()
        .any(|byte| *byte != 0)
    {
        return Err(SessionError::InvalidPadding);
    }
    Ok(&padded[..payload_len])
}

/// Mutable ratchet state staged so operations can commit atomically.
struct SessionState {
    root_key: [u8; KEY_LEN],
    send_chain: Option<[u8; KEY_LEN]>,
    recv_chain: Option<[u8; KEY_LEN]>,
    send_n: u32,
    recv_n: u32,
    previous_send_n: u32,
    send_ratchet_pub: Option<[u8; KEY_LEN]>,
    recv_ratchet_pub: Option<[u8; KEY_LEN]>,
    skipped: BTreeMap<SkippedKeyId, SkippedKey>,
    used_ratchet_pubs: VecDeque<[u8; KEY_LEN]>,
}

impl SessionState {
    fn snapshot(&self) -> Self {
        Self {
            root_key: self.root_key,
            send_chain: self.send_chain,
            recv_chain: self.recv_chain,
            send_n: self.send_n,
            recv_n: self.recv_n,
            previous_send_n: self.previous_send_n,
            send_ratchet_pub: self.send_ratchet_pub,
            recv_ratchet_pub: self.recv_ratchet_pub,
            skipped: self.skipped.clone(),
            used_ratchet_pubs: self.used_ratchet_pubs.clone(),
        }
    }
}

impl Drop for SessionState {
    fn drop(&mut self) {
        self.root_key.zeroize();
        if let Some(chain) = self.send_chain.as_mut() {
            chain.zeroize();
        }
        if let Some(chain) = self.recv_chain.as_mut() {
            chain.zeroize();
        }
        for (key, nonce) in self.skipped.values_mut() {
            key.zeroize();
            nonce.zeroize();
        }
    }
}

/// Metadata for the SESSION_INIT that established a session.
///
/// It is retained in serialized session state so a replayed or older init can
/// be rejected after the ratchet has advanced or the session was restored.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct AcceptedInit {
    /// Session identifier carried by the accepted init.
    pub session_id: [u8; 16],
    /// Random init nonce carried by the accepted init. Legacy restored states
    /// that predate this metadata use all zeroes.
    pub init_nonce: [u8; 32],
    /// Envelope timestamp of the accepted init, or zero for legacy states.
    pub timestamp: u64,
}

/// A live 1:1 ratchet session.
pub struct Session {
    session_id: [u8; 16],
    self_id: SynaId,
    peer_id: SynaId,
    /// Wire suite this session was established with (1 classic, 2 PQXDH).
    suite: u16,
    send_ratchet_priv: Option<X25519KeyPair>,
    state: SessionState,
    accepted_init: Option<AcceptedInit>,
    lifetime: SessionLifetime,
    /// Whether this session uses envelope v2 (recipient-wrapped header).
    ///
    /// Set only by the capability-gated v2 initiation/acceptance paths. A v1
    /// session keeps this `false`, and its serialized state is unchanged.
    header_confidentiality: bool,
    /// Peer identity DH public key used to seal outgoing headers, if v2.
    peer_dh_public: Option<[u8; KEY_LEN]>,
}

impl Session {
    /// Returns the session identifier.
    #[must_use]
    pub fn session_id(&self) -> [u8; 16] {
        self.session_id
    }

    /// Returns the ciphersuite this session is bound to.
    ///
    /// A session never changes suite: `encrypt` emits this value and `decrypt`
    /// rejects any envelope carrying another one.
    #[must_use]
    pub const fn suite(&self) -> u16 {
        self.suite
    }

    /// Returns the peer Syna ID.
    #[must_use]
    pub fn peer_id(&self) -> SynaId {
        self.peer_id
    }

    /// Whether this session uses envelope v2 with a recipient-wrapped header.
    ///
    /// A header-confidential session rejects v1 envelopes and a v1 session
    /// rejects v2 envelopes; the setting is fixed when the session is created
    /// and serialized with the ratchet state.
    #[must_use]
    pub const fn header_confidentiality(&self) -> bool {
        self.header_confidentiality
    }

    /// Returns the peer identity DH public key used for header wrapping.
    ///
    /// `None` for a v1 session. It is the peer's signed identity DH key, not a
    /// ratchet or prekey.
    #[must_use]
    pub const fn peer_dh_public(&self) -> Option<[u8; KEY_LEN]> {
        self.peer_dh_public
    }

    /// Returns the SESSION_INIT metadata retained by this session, when known.
    #[must_use]
    pub fn accepted_init(&self) -> Option<AcceptedInit> {
        self.accepted_init
    }

    /// Returns the session lifetime counters.
    #[must_use]
    pub const fn lifetime(&self) -> SessionLifetime {
        self.lifetime
    }

    /// Returns whether the session is over its lifetime policy at `now_ms`.
    ///
    /// A session that reports `true` still decrypts in-flight traffic but
    /// refuses new encryption with [`SessionError::RekeyRequired`]. Callers
    /// should establish a fresh session with [`initiate_rekey`] and
    /// [`accept_rekey`]/[`accept_rekey_pqxdh`].
    #[must_use]
    pub fn rekey_required(&self, now_ms: u64) -> bool {
        SESSION_LIFETIME_POLICY.exceeds(self.lifetime.tracked_at(now_ms), now_ms)
    }

    /// Checks whether a SESSION_INIT is a replay or older than the accepted init.
    ///
    /// This is safe to call before [`accept_replacing`] so callers can reject a
    /// replayed or stale init without touching an established session.
    pub fn check_init_replay(&self, initiation: &Envelope) -> Result<(), SessionError> {
        if initiation.header.kind != EnvelopeType::Init {
            return Err(SessionError::InvalidHandshake);
        }
        if self.suite == SUITE_HYBRID && initiation.header.suite != SUITE_HYBRID {
            return Err(SessionError::SuiteMismatch);
        }
        let handshake = initiation
            .header
            .handshake
            .as_ref()
            .ok_or(SessionError::InvalidHandshake)?;
        let incoming_session = initiation
            .header
            .session_id
            .ok_or(SessionError::InvalidHandshake)?;
        if incoming_session == self.session_id
            || self
                .accepted_init
                .is_some_and(|accepted| accepted.init_nonce == handshake.init_nonce)
        {
            return Err(SessionError::InitReplay);
        }
        if let Some(accepted) = self.accepted_init
            && initiation.header.timestamp < accepted.timestamp
        {
            return Err(SessionError::StaleInit);
        }
        Ok(())
    }

    /// Encrypts a payload into a RATCHET envelope.
    ///
    /// This legacy convenience API delegates to [`Session::prepare_encrypt`] and
    /// discards the resulting state snapshot. New send paths should persist the
    /// snapshot before sending.
    pub fn encrypt(&mut self, payload: &[u8], now_ms: u64) -> Result<Envelope, SessionError> {
        self.prepare_encrypt(payload, now_ms)
            .map(PendingEncryption::into_envelope)
    }

    /// Encrypts an empty typing notification into a TYPING envelope.
    pub fn encrypt_typing(&mut self, now_ms: u64) -> Result<Envelope, SessionError> {
        self.prepare_encrypt_kind(EnvelopeType::Typing, &[], now_ms)
            .map(PendingEncryption::into_envelope)
    }

    /// Encrypts a receipt payload into a RECEIPT envelope.
    pub fn encrypt_receipt(
        &mut self,
        payload: &[u8],
        now_ms: u64,
    ) -> Result<Envelope, SessionError> {
        self.prepare_encrypt_kind(EnvelopeType::Receipt, payload, now_ms)
            .map(PendingEncryption::into_envelope)
    }

    /// Encrypts a payload and returns the session state after encryption.
    ///
    /// See [`PendingEncryption`] for the required persist-before-send ordering.
    pub fn prepare_encrypt(
        &mut self,
        payload: &[u8],
        now_ms: u64,
    ) -> Result<PendingEncryption, SessionError> {
        self.prepare_encrypt_kind(EnvelopeType::Ratchet, payload, now_ms)
    }

    /// Encrypts a group-tagged message for one group member over this 1:1
    /// session and returns the session state after encryption.
    ///
    /// The group fields are authenticated as part of the envelope header AAD.
    /// Message delivery remains pairwise; this method does not change 1:1
    /// behavior or add a group key. See [`PendingEncryption`] for the required
    /// persist-before-send ordering.
    pub fn prepare_encrypt_group(
        &mut self,
        payload: &[u8],
        group_id: [u8; 16],
        group_epoch: u64,
        membership_hash: [u8; 32],
        now_ms: u64,
    ) -> Result<PendingEncryption, SessionError> {
        self.prepare_encrypt_with_group(
            EnvelopeType::Ratchet,
            payload,
            now_ms,
            Some(GroupRouting {
                group_id,
                epoch: group_epoch,
                membership_hash,
            }),
        )
    }

    /// Encrypts a group-tagged message for one group member over this 1:1 session.
    ///
    /// The group fields are authenticated as part of the envelope header AAD.
    /// Message delivery remains pairwise; this method does not change 1:1
    /// behavior or add a group key.
    pub fn encrypt_group(
        &mut self,
        payload: &[u8],
        group_id: impl Into<[u8; 16]>,
        group_epoch: u64,
        membership_hash: [u8; 32],
        now_ms: u64,
    ) -> Result<Envelope, SessionError> {
        self.prepare_encrypt_group(
            payload,
            group_id.into(),
            group_epoch,
            membership_hash,
            now_ms,
        )
        .map(PendingEncryption::into_envelope)
    }

    /// Encrypts a payload of the given envelope kind and returns the session
    /// state after encryption.
    ///
    /// This is the explicit-state variant used by the FFI persist-before-send
    /// path. See [`PendingEncryption`] for the required ordering.
    pub fn prepare_encrypt_kind(
        &mut self,
        kind: EnvelopeType,
        payload: &[u8],
        now_ms: u64,
    ) -> Result<PendingEncryption, SessionError> {
        self.prepare_encrypt_with_group(kind, payload, now_ms, None)
    }

    fn prepare_encrypt_with_group(
        &mut self,
        kind: EnvelopeType,
        payload: &[u8],
        now_ms: u64,
        group: Option<GroupRouting>,
    ) -> Result<PendingEncryption, SessionError> {
        let prepared = self.prepare_encrypt_checked(kind, payload, now_ms, group, None)?;
        Ok(PendingEncryption {
            envelope: prepared.envelope,
            next_state: prepared.next_state,
        })
    }

    /// Encrypts a payload into a header-confidential [`EnvelopeV2`].
    ///
    /// Requires a session created by [`initiate_envelope_v2`] or
    /// [`accept_envelope_v2`]. `expires_at` is the relay expiry hint sealed into
    /// the authenticated routing prefix; pass zero for the relay default.
    pub fn encrypt_envelope_v2(
        &mut self,
        payload: &[u8],
        now_ms: u64,
        expires_at: u64,
    ) -> Result<EnvelopeV2, SessionError> {
        self.encrypt_kind_envelope_v2(EnvelopeType::Ratchet, payload, now_ms, expires_at)
    }

    /// Encrypts a payload of `kind` into a header-confidential [`EnvelopeV2`].
    ///
    /// Receipts and typing notifications use the same sealed routing prefix as
    /// text, so their headers stay opaque to the relay too.
    pub fn encrypt_kind_envelope_v2(
        &mut self,
        kind: EnvelopeType,
        payload: &[u8],
        now_ms: u64,
        expires_at: u64,
    ) -> Result<EnvelopeV2, SessionError> {
        self.prepare_encrypt_kind_envelope_v2(kind, payload, now_ms, expires_at)
            .map(PendingEncryptionV2::into_envelope)
    }

    /// Encrypts a payload and returns the session state after encryption.
    ///
    /// The persist-before-send rule is identical to [`Session::prepare_encrypt`].
    pub fn prepare_encrypt_envelope_v2(
        &mut self,
        payload: &[u8],
        now_ms: u64,
        expires_at: u64,
    ) -> Result<PendingEncryptionV2, SessionError> {
        self.prepare_encrypt_kind_envelope_v2(EnvelopeType::Ratchet, payload, now_ms, expires_at)
    }

    /// Header-confidential variant of [`Session::prepare_encrypt_kind`].
    pub fn prepare_encrypt_kind_envelope_v2(
        &mut self,
        kind: EnvelopeType,
        payload: &[u8],
        now_ms: u64,
        expires_at: u64,
    ) -> Result<PendingEncryptionV2, SessionError> {
        if !matches!(
            kind,
            EnvelopeType::Ratchet | EnvelopeType::Receipt | EnvelopeType::Typing
        ) {
            return Err(SessionError::InvalidHandshake);
        }
        let peer_dh = self
            .peer_dh_public
            .ok_or(SessionError::EnvelopeVersionMismatch)?;
        let prepared =
            self.prepare_encrypt_checked(kind, payload, now_ms, None, Some((peer_dh, expires_at)))?;
        let envelope = prepared
            .sealed
            .ok_or(SessionError::EnvelopeVersionMismatch)?;
        Ok(PendingEncryptionV2 {
            envelope,
            next_state: prepared.next_state,
        })
    }

    fn prepare_encrypt_checked(
        &mut self,
        kind: EnvelopeType,
        payload: &[u8],
        now_ms: u64,
        group: Option<GroupRouting>,
        seal: Option<([u8; KEY_LEN], u64)>,
    ) -> Result<PreparedEncryption, SessionError> {
        // No silent layout switch: a v1 session never emits v2 and a v2 session
        // never emits a plaintext header.
        if self.header_confidentiality != seal.is_some() {
            return Err(SessionError::EnvelopeVersionMismatch);
        }
        // Refuse new traffic once the session is over its bound. Decryption
        // keeps working so in-flight envelopes are not lost, but a caller that
        // sees this error must establish a fresh session.
        let mut lifetime = self.lifetime.tracked_at(now_ms);
        if SESSION_LIFETIME_POLICY.exceeds(lifetime, now_ms) {
            return Err(SessionError::RekeyRequired);
        }
        let mut state = self.state.snapshot();
        let mut new_ratchet = None;

        if state.send_chain.is_none() {
            let keypair = X25519KeyPair::generate()?;
            let public = keypair.public_bytes();
            let peer_ratchet = state
                .recv_ratchet_pub
                .ok_or(SessionError::MissingRatchetKey)?;
            let shared = Zeroizing::new(keypair.diffie_hellman(&peer_ratchet)?);
            let (root, chain) = kdf_root(&state.root_key, &shared)?;
            state.root_key.zeroize();
            state.root_key = root;
            state.send_chain = Some(chain);
            state.send_ratchet_pub = Some(public);
            state.previous_send_n = state.send_n;
            state.send_n = 0;
            new_ratchet = Some(keypair);
        }

        let chain = state
            .send_chain
            .as_ref()
            .ok_or(SessionError::MissingRatchetKey)?;
        let (mut message_key, next_chain, nonce) = kdf_chain(chain)?;
        if let Some(mut old_chain) = state.send_chain.replace(next_chain) {
            old_chain.zeroize();
        }
        let header = Header {
            version: ENVELOPE_VERSION,
            kind,
            suite: self.suite,
            sender: self.self_id,
            sender_device: V1_DEVICE_ID,
            recipient: self.peer_id,
            recipient_device: V1_DEVICE_ID,
            message_id: MessageId::generate()?,
            timestamp: now_ms,
            group_id: group.as_ref().map(|group| group.group_id),
            group_epoch: group.as_ref().map(|group| group.epoch),
            membership_hash: group.as_ref().map(|group| group.membership_hash),
            session_id: Some(self.session_id),
            ratchet: Some(RatchetHeader {
                dh_public: state
                    .send_ratchet_pub
                    .ok_or(SessionError::MissingRatchetKey)?,
                previous_chain_length: state.previous_send_n,
                message_number: state.send_n,
            }),
            handshake: None,
        };
        state.send_n = state
            .send_n
            .checked_add(1)
            .ok_or(SessionError::ReplayWindow)?;
        let aad = domain_separator("envelope-aad", &header.to_bytes()?);
        let key = AeadKey::from_slice(&message_key);
        message_key.zeroize();
        let key = key?;
        let ciphertext = {
            let mut padded = pad_payload(payload)?;
            let result = key.seal(&nonce, &aad, &padded);
            padded.zeroize();
            result.map_err(|_| SessionError::Authentication)?
        };
        let envelope = Envelope {
            header,
            ciphertext,
            signature: None,
        };
        // Seal before committing state so a wrapping failure leaves both the
        // envelope and the ratchet untouched.
        let sealed = match seal {
            Some((peer_dh, expires_at)) => Some(EnvelopeV2::seal(
                &envelope.header,
                &peer_dh,
                envelope.ciphertext.clone(),
                expires_at,
            )?),
            None => None,
        };
        lifetime = lifetime.after_step(payload.len());
        let next_state = Zeroizing::new(self.state_bytes_with(
            &state,
            new_ratchet.as_ref().or(self.send_ratchet_priv.as_ref()),
            lifetime,
        )?);

        self.state = state;
        self.lifetime = lifetime;
        if let Some(ratchet) = new_ratchet {
            self.send_ratchet_priv = Some(ratchet);
        }
        Ok(PreparedEncryption {
            envelope,
            sealed,
            next_state,
        })
    }

    /// Decrypts a RATCHET, RECEIPT, or TYPING envelope.
    ///
    /// Ratchet changes are staged in a candidate and committed only after the
    /// AEAD tag authenticates. On any error the session state is unchanged,
    /// including skipped message keys.
    pub fn decrypt(&mut self, envelope: &Envelope) -> Result<Vec<u8>, SessionError> {
        if self.header_confidentiality {
            return Err(SessionError::EnvelopeVersionMismatch);
        }
        self.decrypt_inner(&envelope.header, &envelope.ciphertext)
    }

    /// Decrypts a header-confidential [`EnvelopeV2`].
    ///
    /// The sealed header is opened with the local identity DH key and then
    /// feeds the same ratchet path as [`Session::decrypt`]. Requires a session
    /// created by [`initiate_envelope_v2`] or [`accept_envelope_v2`].
    pub fn decrypt_envelope_v2(
        &mut self,
        identity: &Identity,
        envelope: &EnvelopeV2,
    ) -> Result<Vec<u8>, SessionError> {
        if !self.header_confidentiality {
            return Err(SessionError::EnvelopeVersionMismatch);
        }
        let header = envelope.open(identity)?;
        self.decrypt_inner(&header, &envelope.ciphertext)
    }

    fn decrypt_inner(
        &mut self,
        header: &Header,
        ciphertext: &[u8],
    ) -> Result<Vec<u8>, SessionError> {
        if !matches!(
            header.kind,
            EnvelopeType::Ratchet | EnvelopeType::Receipt | EnvelopeType::Typing
        ) || header.session_id != Some(self.session_id)
            || header.sender != self.peer_id
            || header.recipient != self.self_id
        {
            return Err(SessionError::PartyMismatch);
        }
        if header.suite != self.suite {
            return Err(SessionError::SuiteMismatch);
        }
        let ratchet = header.ratchet.ok_or(SessionError::InvalidHandshake)?;
        let aad = domain_separator("envelope-aad", &header.to_bytes()?);

        let mut state = self.state.snapshot();
        let skipped_to_remove;

        let (mut message_key, nonce) = if state.recv_ratchet_pub != Some(ratchet.dh_public) {
            if state.used_ratchet_pubs.contains(&ratchet.dh_public) {
                // A previously used, non-current ratchet public can only be a
                // delayed message from an old receiving chain. Never run DH
                // again for it; the deferred key must already exist.
                let skipped_id = (ratchet.dh_public, ratchet.message_number);
                let material = state
                    .skipped
                    .get(&skipped_id)
                    .copied()
                    .ok_or(SessionError::ReplayWindow)?;
                skipped_to_remove = Some(skipped_id);
                material
            } else {
                // A new receiving chain starts. First preserve keys for
                // messages from the old chain that were sent before the
                // sender's DH ratchet but have not arrived yet.
                let old_recv_ratchet_pub = state.recv_ratchet_pub;
                skip_old_chain_keys(&mut state, ratchet.previous_chain_length)?;

                let send_priv = self
                    .send_ratchet_priv
                    .as_ref()
                    .ok_or(SessionError::MissingRatchetKey)?;
                let shared = Zeroizing::new(send_priv.diffie_hellman(&ratchet.dh_public)?);
                let (root, chain) = kdf_root(&state.root_key, &shared)?;
                state.root_key.zeroize();
                state.root_key = root;
                if let Some(mut old_chain) = state.recv_chain.replace(chain) {
                    old_chain.zeroize();
                }
                state.recv_ratchet_pub = Some(ratchet.dh_public);
                state.recv_n = 0;
                if let Some(mut old_chain) = state.send_chain.take() {
                    old_chain.zeroize();
                }
                if let Some(old_public) = old_recv_ratchet_pub {
                    remember_used_ratchet_pub(&mut state, old_public);
                }
                remember_used_ratchet_pub(&mut state, ratchet.dh_public);

                let (material, skipped) =
                    message_key_for(&mut state, ratchet.dh_public, ratchet.message_number)?;
                skipped_to_remove = skipped;
                material
            }
        } else {
            let (material, skipped) =
                message_key_for(&mut state, ratchet.dh_public, ratchet.message_number)?;
            skipped_to_remove = skipped;
            material
        };

        let key = AeadKey::from_slice(&message_key);
        message_key.zeroize();
        let mut padded = key?
            .open(&nonce, &aad, ciphertext)
            .map_err(|_| SessionError::Authentication)?;
        let payload = unpad_payload(&padded).map(|bytes| bytes.to_vec());
        padded.zeroize();
        let payload = payload?;

        if let Some(skipped_id) = skipped_to_remove
            && let Some((mut key, mut nonce)) = state.skipped.remove(&skipped_id)
        {
            key.zeroize();
            nonce.zeroize();
        }
        // Receiving never refuses traffic: the bound gates new encryption only.
        // Counting happens after authentication so a forged envelope cannot
        // advance the lifetime counters.
        self.lifetime = self
            .lifetime
            .tracked_at(header.timestamp)
            .after_step(payload.len());
        self.state = state;
        Ok(payload)
    }

    /// Serializes the complete session state, including secret ratchet keys.
    ///
    /// The output is secret material. Callers must encrypt it at rest and
    /// zeroize the buffer after use.
    pub fn to_state_bytes(&self) -> Result<Vec<u8>, SessionError> {
        self.state_bytes_with(&self.state, self.send_ratchet_priv.as_ref(), self.lifetime)
    }

    fn state_bytes_with(
        &self,
        state: &SessionState,
        send_ratchet_priv: Option<&X25519KeyPair>,
        lifetime: SessionLifetime,
    ) -> Result<Vec<u8>, SessionError> {
        let mut skipped = Vec::with_capacity(state.skipped.len());
        for ((dh_public, message_number), (key, nonce)) in &state.skipped {
            skipped.push(cbor::map(vec![
                (1, cbor::bytes(dh_public)),
                (2, cbor::uint(u64::from(*message_number))),
                (3, cbor::bytes(key)),
                (4, cbor::bytes(nonce)),
            ])?);
        }
        let used_ratchet_pubs = state
            .used_ratchet_pubs
            .iter()
            .map(|public| cbor::bytes(public))
            .collect();
        let mut entries = vec![
            (1, cbor::uint(1)),
            (2, cbor::bytes(&self.session_id)),
            (3, cbor::bytes(self.self_id.as_bytes())),
            (4, cbor::bytes(self.peer_id.as_bytes())),
            (5, cbor::bytes(&state.root_key)),
            (
                6,
                state
                    .send_chain
                    .map_or(Value::Null, |chain| cbor::bytes(&chain)),
            ),
            (
                7,
                state
                    .recv_chain
                    .map_or(Value::Null, |chain| cbor::bytes(&chain)),
            ),
            (8, cbor::uint(u64::from(state.send_n))),
            (9, cbor::uint(u64::from(state.recv_n))),
            (10, cbor::uint(u64::from(state.previous_send_n))),
            (
                11,
                send_ratchet_priv.map_or(Value::Null, |key| {
                    let mut secret = Zeroizing::new(key.secret_bytes());
                    let value = cbor::bytes(&*secret);
                    secret.zeroize();
                    value
                }),
            ),
            (
                12,
                state
                    .send_ratchet_pub
                    .map_or(Value::Null, |public| cbor::bytes(&public)),
            ),
            (
                13,
                state
                    .recv_ratchet_pub
                    .map_or(Value::Null, |public| cbor::bytes(&public)),
            ),
            (14, cbor::array(skipped)),
            (15, cbor::array(used_ratchet_pubs)),
        ];
        // Key 16 is additive. Legacy states omit it and keep their exact old
        // serialization for compatibility; new sessions retain the accepted
        // init so a replay cannot replace an advanced ratchet.
        if let Some(accepted) = self.accepted_init {
            entries.push((
                16,
                cbor::map(vec![
                    (1, cbor::bytes(&accepted.session_id)),
                    (2, cbor::bytes(&accepted.init_nonce)),
                    (3, cbor::uint(accepted.timestamp)),
                ])?,
            ));
        }
        // Key 17 is additive. Classic states omit it so the v1 serialization is
        // byte-for-byte unchanged; a v2 state must carry it.
        if self.suite != SUITE_CLASSIC {
            entries.push((17, cbor::uint(u64::from(self.suite))));
        }
        // Key 18 is additive. A legacy state that predates lifetime tracking
        // omits it; the first new operation stamps it and from then on the
        // bound is enforced and serialized.
        if lifetime.established_at_ms != 0 {
            entries.push((
                18,
                cbor::map(vec![
                    (1, cbor::uint(lifetime.established_at_ms)),
                    (2, cbor::uint(lifetime.messages)),
                    (3, cbor::uint(lifetime.bytes)),
                ])?,
            ));
        }
        // Key 19 is additive. v1 states omit it so their serialization is
        // byte-for-byte unchanged; a header-confidential session must carry it
        // and the peer identity DH key used for wrapping.
        if self.header_confidentiality {
            let peer_dh = self
                .peer_dh_public
                .ok_or(SessionError::EnvelopeVersionMismatch)?;
            entries.push((19, cbor::map(vec![(1, cbor::bytes(&peer_dh))])?));
        }
        let mut value = cbor::map(entries)?;
        let encoded = cbor::encode(&value);
        // The canonical value holds copies of the root, chain, skipped, and
        // ratchet secrets. Wipe them even if encoding failed.
        cbor::zeroize_value(&mut value);
        Ok(encoded?)
    }

    /// Restores a session from [`Session::to_state_bytes`].
    ///
    /// The input is secret material and should be zeroized after use.
    pub fn from_state_bytes(bytes: &[u8]) -> Result<Self, SessionError> {
        let state = SecretValue(cbor::decode(bytes)?);
        if cbor::require_uint(&state, 1)? != 1 {
            return Err(SessionError::InvalidHandshake);
        }
        let session_id = fixed_bytes::<16>(cbor::require_bytes(&state, 2)?)?;
        let self_id = SynaId::from_bytes(fixed_bytes::<16>(cbor::require_bytes(&state, 3)?)?);
        let peer_id = SynaId::from_bytes(fixed_bytes::<16>(cbor::require_bytes(&state, 4)?)?);
        let root_key = fixed_bytes::<KEY_LEN>(cbor::require_bytes(&state, 5)?)?;
        let send_chain = optional_fixed_bytes::<KEY_LEN>(&state, 6)?;
        let recv_chain = optional_fixed_bytes::<KEY_LEN>(&state, 7)?;
        let send_n = u32::try_from(cbor::require_uint(&state, 8)?)
            .map_err(|_| SessionError::InvalidHandshake)?;
        let recv_n = u32::try_from(cbor::require_uint(&state, 9)?)
            .map_err(|_| SessionError::InvalidHandshake)?;
        let previous_send_n = u32::try_from(cbor::require_uint(&state, 10)?)
            .map_err(|_| SessionError::InvalidHandshake)?;
        let send_ratchet_priv = optional_fixed_bytes::<KEY_LEN>(&state, 11)?.map(|mut secret| {
            let keypair = X25519KeyPair::from_secret_bytes(&secret);
            secret.zeroize();
            keypair
        });
        let send_ratchet_pub = optional_fixed_bytes::<KEY_LEN>(&state, 12)?;
        let recv_ratchet_pub = optional_fixed_bytes::<KEY_LEN>(&state, 13)?;
        let mut skipped = BTreeMap::new();
        for entry in cbor::require_array(&state, 14)? {
            let dh_public = fixed_bytes::<KEY_LEN>(cbor::require_bytes(entry, 1)?)?;
            let message_number = u32::try_from(cbor::require_uint(entry, 2)?)
                .map_err(|_| SessionError::InvalidHandshake)?;
            let key = fixed_bytes::<KEY_LEN>(cbor::require_bytes(entry, 3)?)?;
            let nonce = fixed_bytes::<NONCE_LEN>(cbor::require_bytes(entry, 4)?)?;
            skipped.insert((dh_public, message_number), (key, nonce));
        }
        if skipped.len() > MAX_TOTAL_SKIP {
            return Err(SessionError::SkipOverflow);
        }
        // Key 15 was added after the original state schema. Its absence means
        // this state predates used ratchet public tracking; seed the set from
        // keys the old state demonstrably used so delayed old-chain messages
        // still take the skipped-key path instead of another DH step.
        let used_ratchet_pubs = match cbor::get(&state, 15) {
            None | Some(Value::Null) => {
                let mut pubs = VecDeque::new();
                if let Some(public) = recv_ratchet_pub {
                    pubs.push_back(public);
                }
                for (public, _) in skipped.keys() {
                    if pubs.len() >= MAX_USED_RATCHET_PUBS {
                        break;
                    }
                    if !pubs.contains(public) {
                        pubs.push_back(*public);
                    }
                }
                pubs
            }
            Some(Value::Array(values)) => {
                if values.len() > MAX_USED_RATCHET_PUBS {
                    return Err(SessionError::InvalidHandshake);
                }
                let mut pubs = VecDeque::with_capacity(values.len());
                for value in values {
                    let public = match value {
                        Value::Bytes(bytes) => fixed_bytes::<KEY_LEN>(bytes)?,
                        _ => return Err(SessionError::InvalidHandshake),
                    };
                    if pubs.contains(&public) {
                        return Err(SessionError::InvalidHandshake);
                    }
                    pubs.push_back(public);
                }
                pubs
            }
            Some(_) => return Err(SessionError::InvalidHandshake),
        };
        let accepted_init = match cbor::get(&state, 16) {
            None | Some(Value::Null) => None,
            Some(entry) => {
                let accepted_session = fixed_bytes::<16>(cbor::require_bytes(entry, 1)?)?;
                if accepted_session != session_id {
                    return Err(SessionError::InvalidHandshake);
                }
                Some(AcceptedInit {
                    session_id: accepted_session,
                    init_nonce: fixed_bytes::<32>(cbor::require_bytes(entry, 2)?)?,
                    timestamp: cbor::require_uint(entry, 3)?,
                })
            }
        };
        // Legacy states omit key 17 and are classic by definition.
        let suite = match cbor::get(&state, 17) {
            None | Some(Value::Null) => SUITE_CLASSIC,
            Some(field) => {
                u16::try_from(cbor::integer(field).ok_or(SessionError::InvalidHandshake)?)
                    .map_err(|_| SessionError::InvalidHandshake)?
            }
        };
        if !matches!(suite, SUITE_CLASSIC | SUITE_HYBRID) {
            return Err(SessionError::InvalidHandshake);
        }
        // Legacy states omit key 18 and are untracked until their first new
        // operation (see `SessionLifetimePolicy::exceeds`).
        let lifetime = match cbor::get(&state, 18) {
            None | Some(Value::Null) => SessionLifetime::default(),
            Some(entry) => SessionLifetime {
                established_at_ms: cbor::require_uint(entry, 1)?,
                messages: cbor::require_uint(entry, 2)?,
                bytes: cbor::require_uint(entry, 3)?,
            },
        };
        // Legacy states omit key 19 and are v1 by definition.
        let (header_confidentiality, peer_dh_public) = match cbor::get(&state, 19) {
            None | Some(Value::Null) => (false, None),
            Some(entry) => {
                cbor::require_allowed_keys(entry, &[1])?;
                (
                    true,
                    Some(fixed_bytes::<KEY_LEN>(cbor::require_bytes(entry, 1)?)?),
                )
            }
        };
        Ok(Self {
            session_id,
            self_id,
            peer_id,
            suite,
            send_ratchet_priv,
            state: SessionState {
                root_key,
                send_chain,
                recv_chain,
                send_n,
                recv_n,
                previous_send_n,
                send_ratchet_pub,
                recv_ratchet_pub,
                skipped,
                used_ratchet_pubs,
            },
            accepted_init,
            lifetime,
            header_confidentiality,
            peer_dh_public,
        })
    }
}

/// Derives and caches skipped keys for the current receiving chain up to the
/// previous-chain length advertised by a new ratchet header.
///
/// The resulting keys are stored under the old receiving ratchet public key so
/// messages sent before the sender's DH ratchet can still be decrypted after
/// the receiver has switched to the new chain.
fn skip_old_chain_keys(
    state: &mut SessionState,
    previous_chain_length: u32,
) -> Result<(), SessionError> {
    if previous_chain_length < state.recv_n {
        return Err(SessionError::ReplayWindow);
    }
    let gap = previous_chain_length - state.recv_n;
    if gap > MAX_SKIP {
        return Err(SessionError::ReplayWindow);
    }
    if state.skipped.len() + gap as usize > MAX_TOTAL_SKIP {
        return Err(SessionError::SkipOverflow);
    }
    if gap == 0 {
        return Ok(());
    }
    let dh_public = state
        .recv_ratchet_pub
        .ok_or(SessionError::MissingRatchetKey)?;
    let mut current = *state
        .recv_chain
        .as_ref()
        .ok_or(SessionError::MissingRatchetKey)?;
    while state.recv_n < previous_chain_length {
        let (skipped_key, next_chain, skipped_nonce) = kdf_chain(&current)?;
        state
            .skipped
            .insert((dh_public, state.recv_n), (skipped_key, skipped_nonce));
        current.zeroize();
        current = next_chain;
        state.recv_n += 1;
    }
    if let Some(mut old_chain) = state.recv_chain.replace(current) {
        old_chain.zeroize();
    }
    Ok(())
}

/// Advances the current receiving chain to `message_number` and returns its
/// message key. Out-of-order messages are served from the skipped-key cache.
fn message_key_for(
    state: &mut SessionState,
    dh_public: [u8; KEY_LEN],
    message_number: u32,
) -> Result<(SkippedKey, Option<SkippedKeyId>), SessionError> {
    if message_number < state.recv_n {
        let skipped_id = (dh_public, message_number);
        let material = state
            .skipped
            .get(&skipped_id)
            .copied()
            .ok_or(SessionError::ReplayWindow)?;
        return Ok((material, Some(skipped_id)));
    }
    let mut current = *state
        .recv_chain
        .as_ref()
        .ok_or(SessionError::MissingRatchetKey)?;
    let gap = message_number - state.recv_n;
    if gap > MAX_SKIP {
        current.zeroize();
        return Err(SessionError::ReplayWindow);
    }
    if state.skipped.len() + gap as usize > MAX_TOTAL_SKIP {
        current.zeroize();
        return Err(SessionError::SkipOverflow);
    }
    while state.recv_n < message_number {
        let (skipped_key, next_chain, skipped_nonce) = kdf_chain(&current)?;
        state
            .skipped
            .insert((dh_public, state.recv_n), (skipped_key, skipped_nonce));
        current.zeroize();
        current = next_chain;
        state.recv_n += 1;
    }
    let (message_key, next_chain, nonce) = kdf_chain(&current)?;
    current.zeroize();
    if let Some(mut old_chain) = state.recv_chain.replace(next_chain) {
        old_chain.zeroize();
    }
    state.recv_n = state
        .recv_n
        .checked_add(1)
        .ok_or(SessionError::ReplayWindow)?;
    Ok(((message_key, nonce), None))
}

/// Records a ratchet public key in the bounded used-key set.
///
/// When the bound is reached the oldest key (and any skipped keys that only it
/// could unlock) is forgotten. Forgetting only weakens replay detection for
/// keys older than the retention window; authentication still fails
/// transactionally instead of corrupting the session.
fn remember_used_ratchet_pub(state: &mut SessionState, dh_public: [u8; KEY_LEN]) {
    if state.used_ratchet_pubs.contains(&dh_public) {
        return;
    }
    if state.used_ratchet_pubs.len() >= MAX_USED_RATCHET_PUBS
        && let Some(evicted) = state.used_ratchet_pubs.pop_front()
    {
        state.skipped.retain(|(public, _), (key, nonce)| {
            if *public == evicted {
                key.zeroize();
                nonce.zeroize();
                false
            } else {
                true
            }
        });
    }
    state.used_ratchet_pubs.push_back(dh_public);
}

fn fixed_bytes<const N: usize>(bytes: &[u8]) -> Result<[u8; N], SessionError> {
    bytes.try_into().map_err(|_| SessionError::InvalidHandshake)
}

/// A decoded CBOR value that owns secret byte strings.
///
/// The guard wipes every byte-string copy when it leaves scope, including on
/// error paths in [`Session::from_state_bytes`].
struct SecretValue(Value);

impl std::ops::Deref for SecretValue {
    type Target = Value;

    fn deref(&self) -> &Self::Target {
        &self.0
    }
}

impl Drop for SecretValue {
    fn drop(&mut self) {
        cbor::zeroize_value(&mut self.0);
    }
}

fn optional_fixed_bytes<const N: usize>(
    value: &Value,
    key: u64,
) -> Result<Option<[u8; N]>, SessionError> {
    cbor::optional_bytes(value, key)?
        .map(fixed_bytes::<N>)
        .transpose()
}

/// Initiates a 1:1 session from a verified prekey bundle.
pub fn initiate(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    now_ms: u64,
) -> Result<Initiation, SessionError> {
    initiate_inner(identity, identity_doc, bundle, server_id, now_ms, false)
}

fn initiate_inner(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    now_ms: u64,
    rekey: bool,
) -> Result<Initiation, SessionError> {
    // `initiate` is the classic v1 path. A v2 bundle requires the explicit
    // `initiate_pqxdh`/`initiate_negotiated` call, so a v2 bundle cannot be
    // silently used as v1 here.
    if bundle.version != PREKEY_BUNDLE_VERSION {
        return Err(SessionError::PreKey(PreKeyError::UnsupportedVersion));
    }
    identity_doc.verify()?;
    if identity_doc.syna_id() != identity.syna_id() {
        return Err(SessionError::InvalidHandshake);
    }
    let peer_doc = bundle.verify(server_id, now_ms)?;
    if peer_doc.syna_id() != bundle.syna_id {
        return Err(SessionError::InvalidHandshake);
    }

    let ephemeral = X25519KeyPair::generate()?;
    let ratchet = X25519KeyPair::generate()?;
    let mut ikm = Zeroizing::new(vec![0xff_u8; KEY_LEN]);
    mix_shared_secret(
        &mut ikm,
        ephemeral.diffie_hellman(&bundle.signed_prekey.public)?,
    );
    mix_shared_secret(
        &mut ikm,
        identity.identity_dh(&bundle.signed_prekey.public)?,
    );
    if let Some(opk) = &bundle.one_time_prekey {
        mix_shared_secret(&mut ikm, ephemeral.diffie_hellman(&opk.public)?);
        mix_shared_secret(&mut ikm, identity.identity_dh(&opk.public)?);
    } else {
        // SPK-only sessions have no one-time prekey contribution. Mix the
        // responder's identity DH so possession of the signed prekey alone
        // cannot reconstruct the session key.
        mix_shared_secret(&mut ikm, ephemeral.diffie_hellman(&peer_doc.dh_public)?);
    }

    let init_nonce = random_bytes::<32>()?;
    let doc_a_bytes = identity_doc.to_bytes()?;
    let doc_b_bytes = bundle.identity_doc.clone();
    let transcript = transcript(
        identity_doc,
        &peer_doc,
        &doc_a_bytes,
        &doc_b_bytes,
        &ephemeral,
        bundle,
        server_id,
        &init_nonce,
        &ratchet.public_bytes(),
    )?;
    let transcript_hash = crypto::hash_labeled("transcript", &transcript);
    let salt = crypto::hash_labeled("x3dh/salt", &transcript_hash);
    let sk = Zeroizing::new(hkdf_sha256(
        Some(&salt),
        &ikm,
        &domain_separator("x3dh/sk", &transcript_hash),
        32,
    )?);
    let session_id = session_id(&sk, &transcript_hash);
    let init_nonce_bytes = init_nonce_for_aead(&sk, &init_nonce)?;
    let init_payload = cbor::encode(&cbor::map(vec![
        (1, cbor::text("Syna/v0.1/init-payload")),
        (2, cbor::uint(now_ms)),
        (3, cbor::uint(u64::from(V1_DEVICE_ID))),
    ])?)?;
    let header = Header {
        version: ENVELOPE_VERSION,
        kind: EnvelopeType::Init,
        suite: SUITE_CLASSIC,
        sender: identity.syna_id(),
        sender_device: V1_DEVICE_ID,
        recipient: bundle.syna_id,
        recipient_device: V1_DEVICE_ID,
        message_id: MessageId::generate()?,
        timestamp: now_ms,
        group_id: None,
        group_epoch: None,
        membership_hash: None,
        session_id: Some(session_id),
        ratchet: None,
        handshake: Some(HandshakeHeader {
            identity_doc: doc_a_bytes,
            ephemeral_public: ephemeral.public_bytes(),
            signed_prekey_id: bundle.signed_prekey.id,
            one_time_prekey_id: bundle.one_time_prekey.as_ref().map(|key| key.id),
            init_nonce,
            ratchet_public: ratchet.public_bytes(),
            pq_prekey_id: None,
            pq_ciphertext: None,
            rekey,
        }),
    };
    let aad = domain_separator("envelope-aad", &header.to_bytes()?);
    let key = AeadKey::from_slice(&sk)?;
    let ciphertext = key
        .seal(&init_nonce_bytes, &aad, &init_payload)
        .map_err(|_| SessionError::Authentication)?;
    let shared = Zeroizing::new(ratchet.diffie_hellman(&bundle.signed_prekey.public)?);
    let ratchet_public = ratchet.public_bytes();
    // The root-fold input is a copy of `sk`; wipe it on every path.
    let sk_key = Zeroizing::new(
        <[u8; KEY_LEN]>::try_from(sk.as_slice()).map_err(|_| SessionError::InvalidHandshake)?,
    );
    let (root, send_chain) = kdf_root(&sk_key, &shared)?;

    Ok(Initiation {
        session: Session {
            session_id,
            self_id: identity.syna_id(),
            peer_id: bundle.syna_id,
            suite: SUITE_CLASSIC,
            send_ratchet_priv: Some(ratchet),
            state: SessionState {
                root_key: root,
                send_chain: Some(send_chain),
                recv_chain: None,
                send_n: 0,
                recv_n: 0,
                previous_send_n: 0,
                send_ratchet_pub: Some(ratchet_public),
                recv_ratchet_pub: Some(bundle.signed_prekey.public),
                skipped: BTreeMap::new(),
                used_ratchet_pubs: VecDeque::from([bundle.signed_prekey.public]),
            },
            accepted_init: Some(AcceptedInit {
                session_id,
                init_nonce,
                timestamp: now_ms,
            }),
            lifetime: SessionLifetime {
                established_at_ms: now_ms,
                messages: 0,
                bytes: 0,
            },
            header_confidentiality: false,
            peer_dh_public: None,
        },
        envelope: Envelope {
            header,
            ciphertext,
            signature: None,
        },
    })
}

/// Accepts a SESSION_INIT envelope and establishes the responder session.
pub fn accept(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    initiation: &Envelope,
    server_id: &[u8; 16],
    now_ms: u64,
) -> Result<Session, SessionError> {
    identity_doc.verify()?;
    if identity_doc.syna_id() != identity.syna_id() {
        return Err(SessionError::InvalidHandshake);
    }
    if initiation.header.kind != EnvelopeType::Init {
        return Err(SessionError::InvalidHandshake);
    }
    // `accept` is the classic v1 path; a PQXDH init is rejected rather than
    // interpreted with the v1 key schedule.
    if initiation.header.suite != SUITE_CLASSIC {
        return Err(SessionError::SuiteMismatch);
    }
    let handshake = initiation
        .header
        .handshake
        .as_ref()
        .ok_or(SessionError::InvalidHandshake)?;
    if initiation.header.sender_device != V1_DEVICE_ID
        || initiation.header.recipient_device != V1_DEVICE_ID
        || initiation.header.recipient != identity.syna_id()
    {
        return Err(SessionError::PartyMismatch);
    }
    let peer_doc = IdentityDoc::from_bytes(&handshake.identity_doc)?;
    peer_doc.verify()?;
    if peer_doc.syna_id() != initiation.header.sender
        || signed_prekey.public.id != handshake.signed_prekey_id
    {
        return Err(SessionError::InvalidHandshake);
    }
    match (handshake.one_time_prekey_id, one_time_prekey) {
        (None, None) => {}
        (Some(id), Some(record)) if record.public.id == id => {}
        _ => return Err(SessionError::InvalidHandshake),
    }

    let mut ikm = Zeroizing::new(vec![0xff_u8; KEY_LEN]);
    mix_shared_secret(
        &mut ikm,
        signed_prekey.diffie_hellman(&handshake.ephemeral_public)?,
    );
    mix_shared_secret(&mut ikm, signed_prekey.diffie_hellman(&peer_doc.dh_public)?);
    if let Some(opk) = one_time_prekey {
        mix_shared_secret(&mut ikm, opk.diffie_hellman(&handshake.ephemeral_public)?);
        mix_shared_secret(&mut ikm, opk.diffie_hellman(&peer_doc.dh_public)?);
    } else {
        mix_shared_secret(&mut ikm, identity.identity_dh(&handshake.ephemeral_public)?);
    }
    let doc_b_bytes = identity_doc.to_bytes()?;
    let transcript = transcript_with_ephemeral(
        &peer_doc,
        identity_doc,
        &handshake.identity_doc,
        &doc_b_bytes,
        &handshake.ephemeral_public,
        &signed_prekey.public,
        handshake.one_time_prekey_id,
        one_time_prekey.map(|record| &record.public),
        server_id,
        &handshake.init_nonce,
        &handshake.ratchet_public,
    )?;
    let transcript_hash = crypto::hash_labeled("transcript", &transcript);
    let salt = crypto::hash_labeled("x3dh/salt", &transcript_hash);
    let sk = Zeroizing::new(hkdf_sha256(
        Some(&salt),
        &ikm,
        &domain_separator("x3dh/sk", &transcript_hash),
        32,
    )?);
    let session_id = session_id(&sk, &transcript_hash);
    if initiation.header.session_id != Some(session_id) {
        return Err(SessionError::InvalidHandshake);
    }
    let nonce = init_nonce_for_aead(&sk, &handshake.init_nonce)?;
    let aad = domain_separator("envelope-aad", &initiation.header.to_bytes()?);
    let key = AeadKey::from_slice(&sk)?;
    let _payload = key
        .open(&nonce, &aad, &initiation.ciphertext)
        .map_err(|_| SessionError::Authentication)?;
    let shared = Zeroizing::new(signed_prekey.diffie_hellman(&handshake.ratchet_public)?);
    // The root-fold input is a copy of `sk`; wipe it on every path.
    let sk_key = Zeroizing::new(
        <[u8; KEY_LEN]>::try_from(sk.as_slice()).map_err(|_| SessionError::InvalidHandshake)?,
    );
    let (root, recv_chain) = kdf_root(&sk_key, &shared)?;

    let _ = now_ms;
    Ok(Session {
        session_id,
        self_id: identity.syna_id(),
        peer_id: peer_doc.syna_id(),
        suite: SUITE_CLASSIC,
        send_ratchet_priv: None,
        state: SessionState {
            root_key: root,
            send_chain: None,
            recv_chain: Some(recv_chain),
            send_n: 0,
            recv_n: 0,
            previous_send_n: 0,
            send_ratchet_pub: None,
            recv_ratchet_pub: Some(handshake.ratchet_public),
            skipped: BTreeMap::new(),
            used_ratchet_pubs: VecDeque::from([handshake.ratchet_public]),
        },
        accepted_init: Some(AcceptedInit {
            session_id,
            init_nonce: handshake.init_nonce,
            timestamp: initiation.header.timestamp,
        }),
        lifetime: SessionLifetime {
            established_at_ms: initiation.header.timestamp,
            messages: 0,
            bytes: 0,
        },
        header_confidentiality: false,
        peer_dh_public: None,
    })
}

/// Initiates a PQXDH 1:1 session from a verified v2 prekey bundle.
///
/// This is the suite-2 path: `(pq_ciphertext, ss) =
/// ML-KEM-768.Encaps(pq_ek)`, then
/// `IKM = F || DH1 || DH2 || DH3 || [DH4] || ss`, and
/// `SK = HKDF-SHA256(salt = transcript_hash,
/// info = "Syna/v2/pqxdh/sk" || transcript_hash)`.
///
/// Callers MUST have negotiated [`CAPABILITY_PQXDH`] with the peer first; use
/// [`initiate_negotiated`] for the capability-gated entry point.
pub fn initiate_pqxdh(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    now_ms: u64,
) -> Result<Initiation, SessionError> {
    initiate_pqxdh_inner(identity, identity_doc, bundle, server_id, now_ms, false)
}

fn initiate_pqxdh_inner(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    now_ms: u64,
    rekey: bool,
) -> Result<Initiation, SessionError> {
    if bundle.version != PREKEY_BUNDLE_VERSION_V2 {
        return Err(SessionError::PreKey(PreKeyError::UnsupportedVersion));
    }
    identity_doc.verify()?;
    if identity_doc.syna_id() != identity.syna_id() {
        return Err(SessionError::InvalidHandshake);
    }
    let peer_doc = bundle.verify(server_id, now_ms)?;
    if peer_doc.syna_id() != bundle.syna_id {
        return Err(SessionError::InvalidHandshake);
    }
    let pq_signed = bundle
        .pq_signed_prekey
        .as_ref()
        .ok_or(SessionError::PreKey(PreKeyError::MissingPqPreKey))?;
    let (pq_prekey_id, pq_prekey_public) = bundle
        .pq_encapsulation_prekey()
        .ok_or(SessionError::PreKey(PreKeyError::MissingPqPreKey))?;

    let ephemeral = X25519KeyPair::generate()?;
    let ratchet = X25519KeyPair::generate()?;
    let mut ikm = Zeroizing::new(vec![0xff_u8; KEY_LEN]);
    mix_shared_secret(
        &mut ikm,
        ephemeral.diffie_hellman(&bundle.signed_prekey.public)?,
    );
    mix_shared_secret(
        &mut ikm,
        identity.identity_dh(&bundle.signed_prekey.public)?,
    );
    if let Some(opk) = &bundle.one_time_prekey {
        mix_shared_secret(&mut ikm, ephemeral.diffie_hellman(&opk.public)?);
        mix_shared_secret(&mut ikm, identity.identity_dh(&opk.public)?);
    } else {
        mix_shared_secret(&mut ikm, ephemeral.diffie_hellman(&peer_doc.dh_public)?);
    }
    let (pq_ciphertext, pq_shared) = pq::encapsulate(pq_prekey_public)?;
    {
        let pq_shared = Zeroizing::new(pq_shared);
        ikm.extend_from_slice(pq_shared.as_slice());
    }

    let init_nonce = random_bytes::<32>()?;
    let doc_a_bytes = identity_doc.to_bytes()?;
    let doc_b_bytes = bundle.identity_doc.clone();
    let transcript = transcript_v2(
        identity_doc,
        &peer_doc,
        &doc_a_bytes,
        &doc_b_bytes,
        &ephemeral.public_bytes(),
        &bundle.signed_prekey,
        bundle.one_time_prekey.as_ref().map(|key| key.id),
        bundle.one_time_prekey.as_ref(),
        server_id,
        &init_nonce,
        &ratchet.public_bytes(),
        pq_signed.id,
        &pq_signed.public,
        pq_prekey_id,
        pq_prekey_public,
        &pq_ciphertext,
        bundle.version,
    )?;
    let transcript_hash = crypto::hash_labeled("transcript", &transcript);
    let sk = derive_v2_sk(&ikm, &transcript_hash)?;
    let session_id = session_id(&sk, &transcript_hash);
    let init_nonce_bytes = init_nonce_for_aead(&sk, &init_nonce)?;
    let init_payload = cbor::encode(&cbor::map(vec![
        (1, cbor::text("Syna/v2/init-payload")),
        (2, cbor::uint(now_ms)),
        (3, cbor::uint(u64::from(V1_DEVICE_ID))),
        (4, cbor::uint(bundle.version)),
    ])?)?;
    let header = Header {
        version: ENVELOPE_VERSION,
        kind: EnvelopeType::Init,
        suite: SUITE_HYBRID,
        sender: identity.syna_id(),
        sender_device: V1_DEVICE_ID,
        recipient: bundle.syna_id,
        recipient_device: V1_DEVICE_ID,
        message_id: MessageId::generate()?,
        timestamp: now_ms,
        group_id: None,
        group_epoch: None,
        membership_hash: None,
        session_id: Some(session_id),
        ratchet: None,
        handshake: Some(HandshakeHeader {
            identity_doc: doc_a_bytes,
            ephemeral_public: ephemeral.public_bytes(),
            signed_prekey_id: bundle.signed_prekey.id,
            one_time_prekey_id: bundle.one_time_prekey.as_ref().map(|key| key.id),
            init_nonce,
            ratchet_public: ratchet.public_bytes(),
            pq_prekey_id: Some(pq_prekey_id),
            pq_ciphertext: Some(pq_ciphertext.to_vec()),
            rekey,
        }),
    };
    let aad = domain_separator("envelope-aad", &header.to_bytes()?);
    let key = AeadKey::from_slice(&sk)?;
    let ciphertext = key
        .seal(&init_nonce_bytes, &aad, &init_payload)
        .map_err(|_| SessionError::Authentication)?;
    let shared = Zeroizing::new(ratchet.diffie_hellman(&bundle.signed_prekey.public)?);
    let ratchet_public = ratchet.public_bytes();
    let sk_key = Zeroizing::new(
        <[u8; KEY_LEN]>::try_from(sk.as_slice()).map_err(|_| SessionError::InvalidHandshake)?,
    );
    let (root, send_chain) = kdf_root(&sk_key, &shared)?;

    Ok(Initiation {
        session: Session {
            session_id,
            self_id: identity.syna_id(),
            peer_id: bundle.syna_id,
            suite: SUITE_HYBRID,
            send_ratchet_priv: Some(ratchet),
            state: SessionState {
                root_key: root,
                send_chain: Some(send_chain),
                recv_chain: None,
                send_n: 0,
                recv_n: 0,
                previous_send_n: 0,
                send_ratchet_pub: Some(ratchet_public),
                recv_ratchet_pub: Some(bundle.signed_prekey.public),
                skipped: BTreeMap::new(),
                used_ratchet_pubs: VecDeque::from([bundle.signed_prekey.public]),
            },
            accepted_init: Some(AcceptedInit {
                session_id,
                init_nonce,
                timestamp: now_ms,
            }),
            lifetime: SessionLifetime {
                established_at_ms: now_ms,
                messages: 0,
                bytes: 0,
            },
            header_confidentiality: false,
            peer_dh_public: None,
        },
        envelope: Envelope {
            header,
            ciphertext,
            signature: None,
        },
    })
}

/// Accepts a PQXDH SESSION_INIT and establishes the responder session.
#[allow(clippy::too_many_arguments)]
pub fn accept_pqxdh(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    pq_signed_prekey: &PqSignedPreKeyRecord,
    pq_one_time_prekey: Option<&PqOneTimePreKeyRecord>,
    initiation: &Envelope,
    server_id: &[u8; 16],
    now_ms: u64,
) -> Result<Session, SessionError> {
    identity_doc.verify()?;
    if identity_doc.syna_id() != identity.syna_id() {
        return Err(SessionError::InvalidHandshake);
    }
    if initiation.header.kind != EnvelopeType::Init {
        return Err(SessionError::InvalidHandshake);
    }
    if initiation.header.suite != SUITE_HYBRID {
        return Err(SessionError::SuiteMismatch);
    }
    let handshake = initiation
        .header
        .handshake
        .as_ref()
        .ok_or(SessionError::InvalidHandshake)?;
    if initiation.header.sender_device != V1_DEVICE_ID
        || initiation.header.recipient_device != V1_DEVICE_ID
        || initiation.header.recipient != identity.syna_id()
    {
        return Err(SessionError::PartyMismatch);
    }
    let peer_doc = IdentityDoc::from_bytes(&handshake.identity_doc)?;
    peer_doc.verify()?;
    if peer_doc.syna_id() != initiation.header.sender
        || signed_prekey.public.id != handshake.signed_prekey_id
    {
        return Err(SessionError::InvalidHandshake);
    }
    match (handshake.one_time_prekey_id, one_time_prekey) {
        (None, None) => {}
        (Some(id), Some(record)) if record.public.id == id => {}
        _ => return Err(SessionError::InvalidHandshake),
    }

    let pq_prekey_id = handshake
        .pq_prekey_id
        .ok_or(SessionError::InvalidHandshake)?;
    let pq_ciphertext: &[u8; MLKEM768_CT_LEN] = handshake
        .pq_ciphertext
        .as_deref()
        .ok_or(SessionError::InvalidHandshake)?
        .try_into()
        .map_err(|_| SessionError::InvalidHandshake)?;

    // The high bit selects the one-time PQ prekey; otherwise the signed PQ
    // prekey must match. A missing or wrong record is a hard failure, never a
    // fallback to the other prekey.
    let (pq_shared, pq_prekey_public, pq_signed_public) =
        if pq_prekey_id & PQ_ONE_TIME_PREKEY_ID_FLAG != 0 {
            let record = pq_one_time_prekey.ok_or(SessionError::InvalidHandshake)?;
            if record.public.id != pq_prekey_id {
                return Err(SessionError::InvalidHandshake);
            }
            (
                record.decapsulate(pq_ciphertext)?,
                &record.public.public,
                &pq_signed_prekey.public.public,
            )
        } else {
            if pq_signed_prekey.public.id != pq_prekey_id {
                return Err(SessionError::InvalidHandshake);
            }
            (
                pq_signed_prekey.decapsulate(pq_ciphertext)?,
                &pq_signed_prekey.public.public,
                &pq_signed_prekey.public.public,
            )
        };

    let mut ikm = Zeroizing::new(vec![0xff_u8; KEY_LEN]);
    mix_shared_secret(
        &mut ikm,
        signed_prekey.diffie_hellman(&handshake.ephemeral_public)?,
    );
    mix_shared_secret(&mut ikm, signed_prekey.diffie_hellman(&peer_doc.dh_public)?);
    if let Some(opk) = one_time_prekey {
        mix_shared_secret(&mut ikm, opk.diffie_hellman(&handshake.ephemeral_public)?);
        mix_shared_secret(&mut ikm, opk.diffie_hellman(&peer_doc.dh_public)?);
    } else {
        mix_shared_secret(&mut ikm, identity.identity_dh(&handshake.ephemeral_public)?);
    }
    {
        let pq_shared = Zeroizing::new(pq_shared);
        ikm.extend_from_slice(pq_shared.as_slice());
    }

    let doc_b_bytes = identity_doc.to_bytes()?;
    let transcript = transcript_v2(
        &peer_doc,
        identity_doc,
        &handshake.identity_doc,
        &doc_b_bytes,
        &handshake.ephemeral_public,
        &signed_prekey.public,
        handshake.one_time_prekey_id,
        one_time_prekey.map(|record| &record.public),
        server_id,
        &handshake.init_nonce,
        &handshake.ratchet_public,
        pq_signed_prekey.public.id,
        pq_signed_public,
        pq_prekey_id,
        pq_prekey_public,
        pq_ciphertext,
        PREKEY_BUNDLE_VERSION_V2,
    )?;
    let transcript_hash = crypto::hash_labeled("transcript", &transcript);
    let sk = derive_v2_sk(&ikm, &transcript_hash)?;
    let session_id = session_id(&sk, &transcript_hash);
    if initiation.header.session_id != Some(session_id) {
        return Err(SessionError::InvalidHandshake);
    }
    let nonce = init_nonce_for_aead(&sk, &handshake.init_nonce)?;
    let aad = domain_separator("envelope-aad", &initiation.header.to_bytes()?);
    let key = AeadKey::from_slice(&sk)?;
    let _payload = key
        .open(&nonce, &aad, &initiation.ciphertext)
        .map_err(|_| SessionError::Authentication)?;
    let shared = Zeroizing::new(signed_prekey.diffie_hellman(&handshake.ratchet_public)?);
    let sk_key = Zeroizing::new(
        <[u8; KEY_LEN]>::try_from(sk.as_slice()).map_err(|_| SessionError::InvalidHandshake)?,
    );
    let (root, recv_chain) = kdf_root(&sk_key, &shared)?;

    let _ = now_ms;
    Ok(Session {
        session_id,
        self_id: identity.syna_id(),
        peer_id: peer_doc.syna_id(),
        suite: SUITE_HYBRID,
        send_ratchet_priv: None,
        state: SessionState {
            root_key: root,
            send_chain: None,
            recv_chain: Some(recv_chain),
            send_n: 0,
            recv_n: 0,
            previous_send_n: 0,
            send_ratchet_pub: None,
            recv_ratchet_pub: Some(handshake.ratchet_public),
            skipped: BTreeMap::new(),
            used_ratchet_pubs: VecDeque::from([handshake.ratchet_public]),
        },
        accepted_init: Some(AcceptedInit {
            session_id,
            init_nonce: handshake.init_nonce,
            timestamp: initiation.header.timestamp,
        }),
        lifetime: SessionLifetime {
            established_at_ms: initiation.header.timestamp,
            messages: 0,
            bytes: 0,
        },
        header_confidentiality: false,
        peer_dh_public: None,
    })
}

/// Initiates a session with capability negotiation.
///
/// A v2 bundle is used with PQXDH only when this build supports it and the
/// peer advertised [`CAPABILITY_PQXDH`]. If the peer did not advertise it, the
/// call fails with [`SessionError::PqxdhNotNegotiated`] unless the caller passes
/// `allow_legacy_override = true`, which is an explicit downgrade decision. A
/// v1 bundle always uses the classic path.
pub fn initiate_negotiated(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    now_ms: u64,
    peer_capabilities: Capabilities,
    allow_legacy_override: bool,
) -> Result<Initiation, SessionError> {
    if bundle.version == PREKEY_BUNDLE_VERSION_V2 {
        if pq::supported() && peer_capabilities.supports(CAPABILITY_PQXDH) {
            return initiate_pqxdh(identity, identity_doc, bundle, server_id, now_ms);
        }
        if !allow_legacy_override {
            return Err(SessionError::PqxdhNotNegotiated);
        }
        // Explicit legacy override: use only the classical prekey fields of the
        // v2 bundle. The caller has accepted that this session is not PQXDH.
        let mut legacy = bundle.clone();
        legacy.version = PREKEY_BUNDLE_VERSION;
        legacy.pq_signed_prekey = None;
        legacy.pq_one_time_prekey = None;
        return initiate(identity, identity_doc, &legacy, server_id, now_ms);
    }
    initiate(identity, identity_doc, bundle, server_id, now_ms)
}

/// Initiates a header-confidential session (envelope v2, MET-13).
///
/// Requires [`CAPABILITY_HEADER_CONFIDENTIALITY`] on the peer; without it the
/// call fails with [`SessionError::HeaderConfidentialityNotNegotiated`] and no
/// fallback to a plaintext header is attempted. The suite follows the same
/// negotiation as [`initiate_negotiated`] (classic v1 bundle, or PQXDH when a
/// v2 bundle and `pqxdh` are both present).
///
/// `expires_at` is the relay expiry hint sealed into the authenticated routing
/// prefix; pass zero for the relay default.
#[allow(clippy::too_many_arguments)]
pub fn initiate_envelope_v2(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    now_ms: u64,
    peer_capabilities: Capabilities,
    expires_at: u64,
) -> Result<InitiationV2, SessionError> {
    if !peer_capabilities.supports(CAPABILITY_HEADER_CONFIDENTIALITY) {
        return Err(SessionError::HeaderConfidentialityNotNegotiated);
    }
    let mut initiation = initiate_negotiated(
        identity,
        identity_doc,
        bundle,
        server_id,
        now_ms,
        peer_capabilities,
        false,
    )?;
    let peer_doc = bundle.verify(server_id, now_ms)?;
    initiation.session.header_confidentiality = true;
    initiation.session.peer_dh_public = Some(peer_doc.dh_public);
    let envelope = EnvelopeV2::seal(
        &initiation.envelope.header,
        &peer_doc.dh_public,
        initiation.envelope.ciphertext,
        expires_at,
    )?;
    Ok(InitiationV2 {
        session: initiation.session,
        envelope,
    })
}

/// Accepts a header-confidential SESSION_INIT (envelope v2, MET-13).
///
/// The outer header is opened with the local identity DH key before the normal
/// handshake runs, so a v1 init can never establish a v2 session and a v2 init
/// is never interpreted as v1. Requires the sender's negotiated
/// [`CAPABILITY_HEADER_CONFIDENTIALITY`].
#[allow(clippy::too_many_arguments)]
pub fn accept_envelope_v2(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    pq_signed_prekey: Option<&PqSignedPreKeyRecord>,
    pq_one_time_prekey: Option<&PqOneTimePreKeyRecord>,
    initiation: &EnvelopeV2,
    server_id: &[u8; 16],
    now_ms: u64,
    peer_capabilities: Capabilities,
) -> Result<Session, SessionError> {
    if !peer_capabilities.supports(CAPABILITY_HEADER_CONFIDENTIALITY) {
        return Err(SessionError::HeaderConfidentialityNotNegotiated);
    }
    let header = initiation.open(identity)?;
    let inner = Envelope {
        header,
        ciphertext: initiation.ciphertext.clone(),
        signature: None,
    };
    let mut session = match inner.header.suite {
        SUITE_CLASSIC => accept(
            identity,
            identity_doc,
            signed_prekey,
            one_time_prekey,
            &inner,
            server_id,
            now_ms,
        )?,
        SUITE_HYBRID => accept_pqxdh(
            identity,
            identity_doc,
            signed_prekey,
            one_time_prekey,
            pq_signed_prekey.ok_or(SessionError::PreKey(PreKeyError::MissingPqPreKey))?,
            pq_one_time_prekey,
            &inner,
            server_id,
            now_ms,
        )?,
        _ => return Err(SessionError::SuiteMismatch),
    };
    let handshake = inner
        .header
        .handshake
        .as_ref()
        .ok_or(SessionError::InvalidHandshake)?;
    let peer_doc = IdentityDoc::from_bytes(&handshake.identity_doc)?;
    peer_doc.verify()?;
    session.header_confidentiality = true;
    session.peer_dh_public = Some(peer_doc.dh_public);
    Ok(session)
}

/// Accepts a header-confidential SESSION_INIT that replaces an existing session.
///
/// This is the v2 counterpart of [`accept_replacing`] for a peer that lost its
/// ratchet state and sent a fresh init. The replay and freshness rules are the
/// same; only classic suite-1 inits are replaceable here, matching the v1 path.
#[allow(clippy::too_many_arguments)]
pub fn accept_envelope_v2_replacing(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    initiation: &EnvelopeV2,
    server_id: &[u8; 16],
    now_ms: u64,
    existing: &Session,
    allow_reset: bool,
    peer_capabilities: Capabilities,
) -> Result<Session, SessionError> {
    if !peer_capabilities.supports(CAPABILITY_HEADER_CONFIDENTIALITY) {
        return Err(SessionError::HeaderConfidentialityNotNegotiated);
    }
    if !existing.header_confidentiality {
        return Err(SessionError::EnvelopeVersionMismatch);
    }
    let header = initiation.open(identity)?;
    if header.suite != SUITE_CLASSIC {
        return Err(SessionError::SuiteMismatch);
    }
    let inner = Envelope {
        header,
        ciphertext: initiation.ciphertext.clone(),
        signature: None,
    };
    let mut session = accept_replacing(
        identity,
        identity_doc,
        signed_prekey,
        one_time_prekey,
        &inner,
        server_id,
        now_ms,
        existing,
        allow_reset,
    )?;
    let handshake = inner
        .header
        .handshake
        .as_ref()
        .ok_or(SessionError::InvalidHandshake)?;
    let peer_doc = IdentityDoc::from_bytes(&handshake.identity_doc)?;
    peer_doc.verify()?;
    session.header_confidentiality = true;
    session.peer_dh_public = Some(peer_doc.dh_public);
    Ok(session)
}

/// Initiates an explicit header-confidential rekey (envelope v2, MET-13).
///
/// A v2 session must rekey to another v2 session: the replacement init is
/// sealed to the peer's identity DH key. A missing `header-confidentiality`
/// capability, or a v1 existing session, fails closed instead of downgrading.
#[allow(clippy::too_many_arguments)]
pub fn initiate_rekey_envelope_v2(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    now_ms: u64,
    peer_capabilities: Capabilities,
    existing: &Session,
    expires_at: u64,
) -> Result<InitiationV2, SessionError> {
    if !peer_capabilities.supports(CAPABILITY_HEADER_CONFIDENTIALITY) {
        return Err(SessionError::HeaderConfidentialityNotNegotiated);
    }
    if !existing.header_confidentiality {
        return Err(SessionError::EnvelopeVersionMismatch);
    }
    let mut initiation = initiate_rekey(
        identity,
        identity_doc,
        bundle,
        server_id,
        now_ms,
        peer_capabilities,
        existing,
    )?;
    let peer_doc = bundle.verify(server_id, now_ms)?;
    initiation.session.header_confidentiality = true;
    initiation.session.peer_dh_public = Some(peer_doc.dh_public);
    let envelope = EnvelopeV2::seal(
        &initiation.envelope.header,
        &peer_doc.dh_public,
        initiation.envelope.ciphertext,
        expires_at,
    )?;
    Ok(InitiationV2 {
        session: initiation.session,
        envelope,
    })
}

/// Accepts a header-confidential rekey SESSION_INIT and replaces `existing`.
///
/// The authenticated rekey marker, `session-rekey`, and
/// `header-confidentiality` are all required. A v1 existing session never
/// accepts a v2 rekey through this path; that would change the wire layout
/// without a visible decision.
#[allow(clippy::too_many_arguments)]
pub fn accept_rekey_envelope_v2(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    pq_signed_prekey: Option<&PqSignedPreKeyRecord>,
    pq_one_time_prekey: Option<&PqOneTimePreKeyRecord>,
    initiation: &EnvelopeV2,
    server_id: &[u8; 16],
    now_ms: u64,
    existing: &Session,
    peer_capabilities: Capabilities,
) -> Result<Session, SessionError> {
    if !peer_capabilities.supports(CAPABILITY_HEADER_CONFIDENTIALITY) {
        return Err(SessionError::HeaderConfidentialityNotNegotiated);
    }
    if !existing.header_confidentiality {
        return Err(SessionError::EnvelopeVersionMismatch);
    }
    let header = initiation.open(identity)?;
    let inner = Envelope {
        header,
        ciphertext: initiation.ciphertext.clone(),
        signature: None,
    };
    let mut session = match inner.header.suite {
        SUITE_CLASSIC => accept_rekey(
            identity,
            identity_doc,
            signed_prekey,
            one_time_prekey,
            &inner,
            server_id,
            now_ms,
            existing,
            peer_capabilities,
        )?,
        SUITE_HYBRID => accept_rekey_pqxdh(
            identity,
            identity_doc,
            signed_prekey,
            one_time_prekey,
            pq_signed_prekey.ok_or(SessionError::PreKey(PreKeyError::MissingPqPreKey))?,
            pq_one_time_prekey,
            &inner,
            server_id,
            now_ms,
            existing,
            peer_capabilities,
        )?,
        _ => return Err(SessionError::SuiteMismatch),
    };
    let handshake = inner
        .header
        .handshake
        .as_ref()
        .ok_or(SessionError::InvalidHandshake)?;
    let peer_doc = IdentityDoc::from_bytes(&handshake.identity_doc)?;
    peer_doc.verify()?;
    session.header_confidentiality = true;
    session.peer_dh_public = Some(peer_doc.dh_public);
    Ok(session)
}

/// Accepts a header-confidential SESSION_INIT that replaces an existing session,
/// including the PQXDH (suite 2) case.
///
/// The v1 and suite-2 key schedules are never mixed: a suite-2 init goes
/// through [`accept_pqxdh_replacing`], and a v1 init through
/// [`accept_replacing`]. Replay and staleness checks run before either.
#[allow(clippy::too_many_arguments)]
pub fn accept_envelope_v2_replacing_negotiated(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    pq_signed_prekey: Option<&PqSignedPreKeyRecord>,
    pq_one_time_prekey: Option<&PqOneTimePreKeyRecord>,
    initiation: &EnvelopeV2,
    server_id: &[u8; 16],
    now_ms: u64,
    existing: &Session,
    allow_reset: bool,
    peer_capabilities: Capabilities,
) -> Result<Session, SessionError> {
    if !peer_capabilities.supports(CAPABILITY_HEADER_CONFIDENTIALITY) {
        return Err(SessionError::HeaderConfidentialityNotNegotiated);
    }
    if !existing.header_confidentiality {
        return Err(SessionError::EnvelopeVersionMismatch);
    }
    let header = initiation.open(identity)?;
    let inner = Envelope {
        header,
        ciphertext: initiation.ciphertext.clone(),
        signature: None,
    };
    let mut session = match inner.header.suite {
        SUITE_CLASSIC => accept_replacing(
            identity,
            identity_doc,
            signed_prekey,
            one_time_prekey,
            &inner,
            server_id,
            now_ms,
            existing,
            allow_reset,
        )?,
        SUITE_HYBRID => accept_pqxdh_replacing(
            identity,
            identity_doc,
            signed_prekey,
            one_time_prekey,
            pq_signed_prekey.ok_or(SessionError::PreKey(PreKeyError::MissingPqPreKey))?,
            pq_one_time_prekey,
            &inner,
            server_id,
            now_ms,
            existing,
            allow_reset,
        )?,
        _ => return Err(SessionError::SuiteMismatch),
    };
    let handshake = inner
        .header
        .handshake
        .as_ref()
        .ok_or(SessionError::InvalidHandshake)?;
    let peer_doc = IdentityDoc::from_bytes(&handshake.identity_doc)?;
    peer_doc.verify()?;
    session.header_confidentiality = true;
    session.peer_dh_public = Some(peer_doc.dh_public);
    Ok(session)
}

/// Accepts a SESSION_INIT for a peer that already has a session.
///
/// A replay of the init that established `existing`, or an init older than the
/// accepted init, is always rejected. A genuinely newer init is accepted only
/// when `allow_reset` is true, which must represent an explicit user/client
/// reset decision. Without it, the established ratchet is never replaced.
#[allow(clippy::too_many_arguments)]
pub fn accept_replacing(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    initiation: &Envelope,
    server_id: &[u8; 16],
    now_ms: u64,
    existing: &Session,
    allow_reset: bool,
) -> Result<Session, SessionError> {
    existing.check_init_replay(initiation)?;
    if !allow_reset {
        return Err(SessionError::SessionExists);
    }
    accept(
        identity,
        identity_doc,
        signed_prekey,
        one_time_prekey,
        initiation,
        server_id,
        now_ms,
    )
}

/// Accepts a PQXDH SESSION_INIT that replaces an existing session.
///
/// The same replay and freshness rules as [`accept_replacing`] apply, but the
/// suite-2 key schedule is used. A suite-1 `existing` session may upgrade to
/// suite 2; a suite-2 `existing` session never accepts a suite-1 init.
#[allow(clippy::too_many_arguments)]
pub fn accept_pqxdh_replacing(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    pq_signed_prekey: &PqSignedPreKeyRecord,
    pq_one_time_prekey: Option<&PqOneTimePreKeyRecord>,
    initiation: &Envelope,
    server_id: &[u8; 16],
    now_ms: u64,
    existing: &Session,
    allow_reset: bool,
) -> Result<Session, SessionError> {
    existing.check_init_replay(initiation)?;
    if !allow_reset {
        return Err(SessionError::SessionExists);
    }
    accept_pqxdh(
        identity,
        identity_doc,
        signed_prekey,
        one_time_prekey,
        pq_signed_prekey,
        pq_one_time_prekey,
        initiation,
        server_id,
        now_ms,
    )
}

/// Initiates an explicit rekey of an established 1:1 session.
///
/// The new SESSION_INIT carries the authenticated [`crate::envelope::HandshakeHeader`]
/// rekey marker (key 9). A suite-2 session rekeys only to suite 2: if the peer
/// no longer advertises [`CAPABILITY_PQXDH`] or the fetched bundle is v1, this
/// returns [`SessionError::DowngradeRejected`] instead of silently falling back
/// to classic. A classic session may rekey to suite 2 when both sides support
/// it, or to classic from a v1 bundle.
///
/// PQXDH re-establishes the session, so a compromise of the old root/chain
/// state does not decrypt the new session. This bounds exposure; it is **not**
/// PQ forward secrecy, because the new session is still protected by the
/// classical root ratchet after establishment.
///
/// Ordering: the caller must persist the new session state (and must not keep
/// using the old one) before sending the SESSION_INIT. The old session is
/// expected to be dropped; its [`SessionState`] and ratchet key zeroize on
/// drop.
pub fn initiate_rekey(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    now_ms: u64,
    peer_capabilities: Capabilities,
    existing: &Session,
) -> Result<Initiation, SessionError> {
    if !peer_capabilities.supports(CAPABILITY_SESSION_REKEY) {
        return Err(SessionError::RekeyNotNegotiated);
    }
    if existing.self_id != identity.syna_id() || existing.peer_id != bundle.syna_id {
        return Err(SessionError::InvalidHandshake);
    }
    if existing.suite == SUITE_HYBRID {
        if !pq::supported()
            || !peer_capabilities.supports(CAPABILITY_PQXDH)
            || bundle.version != PREKEY_BUNDLE_VERSION_V2
        {
            return Err(SessionError::DowngradeRejected);
        }
        return initiate_pqxdh_inner(identity, identity_doc, bundle, server_id, now_ms, true);
    }
    if bundle.version == PREKEY_BUNDLE_VERSION_V2 {
        if pq::supported() && peer_capabilities.supports(CAPABILITY_PQXDH) {
            return initiate_pqxdh_inner(identity, identity_doc, bundle, server_id, now_ms, true);
        }
        // A v2 bundle without the PQXDH capability is a visible downgrade
        // decision, never a silent classic rekey.
        return Err(SessionError::PqxdhNotNegotiated);
    }
    initiate_inner(identity, identity_doc, bundle, server_id, now_ms, true)
}

/// Accepts a classic rekey SESSION_INIT and replaces `existing`.
///
/// The marker and [`CAPABILITY_SESSION_REKEY`] are required. A suite-2
/// `existing` session is never replaced by a classic rekey; that path returns
/// [`SessionError::DowngradeRejected`] and the caller MUST surface a warning.
#[allow(clippy::too_many_arguments)]
pub fn accept_rekey(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    initiation: &Envelope,
    server_id: &[u8; 16],
    now_ms: u64,
    existing: &Session,
    peer_capabilities: Capabilities,
) -> Result<Session, SessionError> {
    require_rekey_marker(initiation)?;
    if !peer_capabilities.supports(CAPABILITY_SESSION_REKEY) {
        return Err(SessionError::RekeyNotNegotiated);
    }
    if existing.suite == SUITE_HYBRID {
        return Err(SessionError::DowngradeRejected);
    }
    accept_replacing(
        identity,
        identity_doc,
        signed_prekey,
        one_time_prekey,
        initiation,
        server_id,
        now_ms,
        existing,
        true,
    )
}

/// Accepts a PQXDH rekey SESSION_INIT and replaces `existing`.
///
/// This is the suite-2 replacement path. The marker and both capabilities are
/// required; a suite-1 init is rejected by [`accept_pqxdh`]. A classic
/// `existing` session may upgrade to suite 2 here.
#[allow(clippy::too_many_arguments)]
pub fn accept_rekey_pqxdh(
    identity: &Identity,
    identity_doc: &IdentityDoc,
    signed_prekey: &SignedPreKeyRecord,
    one_time_prekey: Option<&OneTimePreKeyRecord>,
    pq_signed_prekey: &PqSignedPreKeyRecord,
    pq_one_time_prekey: Option<&PqOneTimePreKeyRecord>,
    initiation: &Envelope,
    server_id: &[u8; 16],
    now_ms: u64,
    existing: &Session,
    peer_capabilities: Capabilities,
) -> Result<Session, SessionError> {
    require_rekey_marker(initiation)?;
    if !peer_capabilities.supports(CAPABILITY_SESSION_REKEY) {
        return Err(SessionError::RekeyNotNegotiated);
    }
    if !peer_capabilities.supports(CAPABILITY_PQXDH) || !pq::supported() {
        return Err(SessionError::PqxdhNotNegotiated);
    }
    if existing.suite == SUITE_HYBRID && initiation.header.suite != SUITE_HYBRID {
        return Err(SessionError::DowngradeRejected);
    }
    existing.check_init_replay(initiation)?;
    accept_pqxdh(
        identity,
        identity_doc,
        signed_prekey,
        one_time_prekey,
        pq_signed_prekey,
        pq_one_time_prekey,
        initiation,
        server_id,
        now_ms,
    )
}

fn require_rekey_marker(initiation: &Envelope) -> Result<(), SessionError> {
    if initiation.header.kind != EnvelopeType::Init {
        return Err(SessionError::InvalidHandshake);
    }
    let handshake = initiation
        .header
        .handshake
        .as_ref()
        .ok_or(SessionError::InvalidHandshake)?;
    if !handshake.rekey {
        return Err(SessionError::RekeyMarkerMissing);
    }
    Ok(())
}

fn session_id(sk: &[u8], transcript_hash: &[u8; 32]) -> [u8; 16] {
    let mut input = Zeroizing::new(Vec::with_capacity(sk.len() + transcript_hash.len()));
    input.extend_from_slice(sk);
    input.extend_from_slice(transcript_hash);
    let digest = crypto::hash_labeled("session-id", &input);
    let mut id = [0_u8; 16];
    id.copy_from_slice(&digest[..16]);
    id
}

fn init_nonce_for_aead(sk: &[u8], init_nonce: &[u8; 32]) -> Result<[u8; NONCE_LEN], SessionError> {
    let bytes = Zeroizing::new(hkdf_expand(
        sk,
        &domain_separator("init-nonce", init_nonce),
        NONCE_LEN,
    )?);
    bytes
        .as_slice()
        .try_into()
        .map_err(|_| SessionError::InvalidHandshake)
}

fn kdf_root(
    root: &[u8; KEY_LEN],
    shared: &[u8; KEY_LEN],
) -> Result<([u8; KEY_LEN], [u8; KEY_LEN]), SessionError> {
    let output = Zeroizing::new(hkdf_sha256(
        Some(root),
        shared,
        &domain_separator("ratchet/root", &[]),
        64,
    )?);
    let mut new_root = [0_u8; KEY_LEN];
    let mut chain = [0_u8; KEY_LEN];
    new_root.copy_from_slice(&output[..KEY_LEN]);
    chain.copy_from_slice(&output[KEY_LEN..]);
    Ok((new_root, chain))
}

fn kdf_chain(chain: &[u8; KEY_LEN]) -> Result<ChainStep, SessionError> {
    let message_key = hmac_sha256(chain, &[0x01])?;
    let next_chain = hmac_sha256(chain, &[0x02])?;
    let nonce_full = Zeroizing::new(hmac_sha256(chain, &[0x03])?);
    let mut nonce = [0_u8; NONCE_LEN];
    nonce.copy_from_slice(&nonce_full[..NONCE_LEN]);
    Ok((message_key, next_chain, nonce))
}

#[allow(clippy::too_many_arguments)]
fn transcript_with_ephemeral(
    doc_a: &IdentityDoc,
    doc_b: &IdentityDoc,
    doc_a_bytes: &[u8],
    doc_b_bytes: &[u8],
    ephemeral_public: &[u8; KEY_LEN],
    signed_prekey: &crate::prekey::SignedPreKey,
    one_time_prekey_id: Option<u32>,
    one_time_prekey: Option<&crate::prekey::OneTimePreKey>,
    server_id: &[u8; 16],
    init_nonce: &[u8; 32],
    ratchet_public: &[u8; KEY_LEN],
) -> Result<Vec<u8>, SessionError> {
    let transcript = cbor::map(vec![
        (1, cbor::text("Syna/v0.1/init")),
        (2, cbor::uint(u64::from(SUITE_CLASSIC))),
        (3, cbor::bytes(doc_a.syna_id().as_bytes())),
        (4, cbor::uint(u64::from(V1_DEVICE_ID))),
        (5, cbor::bytes(&sha256(doc_a_bytes))),
        (6, cbor::bytes(doc_b.syna_id().as_bytes())),
        (7, cbor::uint(u64::from(V1_DEVICE_ID))),
        (8, cbor::bytes(&sha256(doc_b_bytes))),
        (9, cbor::bytes(ephemeral_public)),
        (10, cbor::uint(u64::from(signed_prekey.id))),
        (11, cbor::bytes(&signed_prekey.public)),
        (
            12,
            one_time_prekey_id.map_or(Value::Null, |id| cbor::uint(u64::from(id))),
        ),
        (
            13,
            one_time_prekey.map_or(Value::Null, |key| cbor::bytes(&key.public)),
        ),
        (14, cbor::bytes(server_id)),
        (15, cbor::bytes(init_nonce)),
        (16, cbor::bytes(ratchet_public)),
    ])?;
    Ok(cbor::encode(&transcript)?)
}

#[allow(clippy::too_many_arguments)]
fn transcript(
    doc_a: &IdentityDoc,
    doc_b: &IdentityDoc,
    doc_a_bytes: &[u8],
    doc_b_bytes: &[u8],
    ephemeral: &X25519KeyPair,
    bundle: &PreKeyBundle,
    server_id: &[u8; 16],
    init_nonce: &[u8; 32],
    ratchet_public: &[u8; KEY_LEN],
) -> Result<Vec<u8>, SessionError> {
    transcript_with_ephemeral(
        doc_a,
        doc_b,
        doc_a_bytes,
        doc_b_bytes,
        &ephemeral.public_bytes(),
        &bundle.signed_prekey,
        bundle.one_time_prekey.as_ref().map(|key| key.id),
        bundle.one_time_prekey.as_ref(),
        server_id,
        init_nonce,
        ratchet_public,
    )
}

/// Domain-separated PQXDH transcript. Every field that selects key material or
/// a prekey is hashed into this structure, including both KEM public keys and
/// the KEM ciphertext.
#[allow(clippy::too_many_arguments)]
fn transcript_v2(
    doc_a: &IdentityDoc,
    doc_b: &IdentityDoc,
    doc_a_bytes: &[u8],
    doc_b_bytes: &[u8],
    ephemeral_public: &[u8; KEY_LEN],
    signed_prekey: &crate::prekey::SignedPreKey,
    one_time_prekey_id: Option<u32>,
    one_time_prekey: Option<&crate::prekey::OneTimePreKey>,
    server_id: &[u8; 16],
    init_nonce: &[u8; 32],
    ratchet_public: &[u8; KEY_LEN],
    pq_signed_prekey_id: u32,
    pq_signed_prekey_public: &[u8; MLKEM768_EK_LEN],
    pq_prekey_id: u32,
    pq_prekey_public: &[u8; MLKEM768_EK_LEN],
    pq_ciphertext: &[u8],
    bundle_version: u64,
) -> Result<Vec<u8>, SessionError> {
    let transcript = cbor::map(vec![
        (1, cbor::text("Syna/v2/pqxdh/init")),
        (2, cbor::uint(u64::from(SUITE_HYBRID))),
        (3, cbor::bytes(doc_a.syna_id().as_bytes())),
        (4, cbor::uint(u64::from(doc_a.device_id))),
        (5, cbor::uint(doc_a.version)),
        (6, cbor::bytes(&sha256(doc_a_bytes))),
        (7, cbor::bytes(doc_b.syna_id().as_bytes())),
        (8, cbor::uint(u64::from(doc_b.device_id))),
        (9, cbor::uint(doc_b.version)),
        (10, cbor::bytes(&sha256(doc_b_bytes))),
        (11, cbor::bytes(ephemeral_public)),
        (12, cbor::uint(u64::from(signed_prekey.id))),
        (13, cbor::bytes(&signed_prekey.public)),
        (
            14,
            one_time_prekey_id.map_or(Value::Null, |id| cbor::uint(u64::from(id))),
        ),
        (
            15,
            one_time_prekey.map_or(Value::Null, |key| cbor::bytes(&key.public)),
        ),
        (16, cbor::bytes(server_id)),
        (17, cbor::bytes(init_nonce)),
        (18, cbor::bytes(ratchet_public)),
        (19, cbor::uint(bundle_version)),
        (20, cbor::uint(u64::from(pq_signed_prekey_id))),
        (21, cbor::bytes(&pq::key_hash(pq_signed_prekey_public))),
        (22, cbor::uint(u64::from(pq_prekey_id))),
        (23, cbor::bytes(&pq::key_hash(pq_prekey_public))),
        (24, cbor::bytes(&pq::ciphertext_hash(pq_ciphertext))),
    ])?;
    Ok(cbor::encode(&transcript)?)
}

/// PQXDH session-key schedule:
/// `HKDF(salt = transcript_hash, ikm = IKM,
/// info = "Syna/v2/pqxdh/sk" || transcript_hash)`.
fn derive_v2_sk(
    ikm: &[u8],
    transcript_hash: &[u8; 32],
) -> Result<Zeroizing<Vec<u8>>, SessionError> {
    let mut info = Vec::with_capacity(16 + transcript_hash.len());
    info.extend_from_slice(b"Syna/v2/pqxdh/sk");
    info.extend_from_slice(transcript_hash);
    Ok(Zeroizing::new(hkdf_sha256(
        Some(transcript_hash),
        ikm,
        &info,
        32,
    )?))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::identity::Identity;
    use crate::prekey::{
        OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
    };

    const SERVER: [u8; 16] = [9_u8; 16];

    fn setup() -> (
        Identity,
        IdentityDoc,
        Identity,
        IdentityDoc,
        PreKeyBundle,
        SignedPreKeyRecord,
        OneTimePreKeyRecord,
    ) {
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let spk = SignedPreKeyRecord::create(&bob, 1, 1, 10_000).unwrap();
        let opk = OneTimePreKeyRecord::create(&bob, 2).unwrap();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: bob.syna_id(),
            device_id: 0,
            identity_doc: bob_doc.to_bytes().unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: Some(opk.public.clone()),
            server_id: SERVER,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        (alice, alice_doc, bob, bob_doc, bundle, spk, opk)
    }

    #[test]
    fn handshake_and_two_way_ratchet() {
        let (alice, alice_doc, bob, bob_doc, bundle, spk, opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut bob_session = accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &initiation.envelope,
            &SERVER,
            2,
        )
        .unwrap();
        let mut alice_session = initiation.session;

        let first = alice_session.encrypt(b"hello bob", 3).unwrap();
        assert_eq!(bob_session.decrypt(&first).unwrap(), b"hello bob");

        let reply = bob_session.encrypt(b"hello alice", 4).unwrap();
        assert_eq!(alice_session.decrypt(&reply).unwrap(), b"hello alice");

        let next = alice_session.encrypt(b"second", 5).unwrap();
        assert_eq!(bob_session.decrypt(&next).unwrap(), b"second");
    }

    #[test]
    fn tampered_ciphertext_fails() {
        let (alice, alice_doc, bob, bob_doc, bundle, spk, opk) = setup();
        let mut initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut bob_session = accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &initiation.envelope,
            &SERVER,
            2,
        )
        .unwrap();
        let mut message = initiation.session.encrypt(b"secret", 3).unwrap();
        let last = message.ciphertext.len() - 1;
        message.ciphertext[last] ^= 1;
        assert!(bob_session.decrypt(&message).is_err());
    }

    #[test]
    fn out_of_order_messages_use_skipped_keys() {
        let (alice, alice_doc, bob, bob_doc, bundle, spk, opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut alice_session = initiation.session;
        let mut bob_session = accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &initiation.envelope,
            &SERVER,
            2,
        )
        .unwrap();
        let first = alice_session.encrypt(b"one", 3).unwrap();
        let second = alice_session.encrypt(b"two", 4).unwrap();
        let third = alice_session.encrypt(b"three", 5).unwrap();
        assert_eq!(bob_session.decrypt(&third).unwrap(), b"three");
        assert_eq!(bob_session.decrypt(&first).unwrap(), b"one");
        assert_eq!(bob_session.decrypt(&second).unwrap(), b"two");
    }

    #[test]
    fn session_ids_match() {
        let (alice, alice_doc, bob, bob_doc, bundle, spk, opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let session = accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &initiation.envelope,
            &SERVER,
            2,
        )
        .unwrap();
        assert_eq!(initiation.session.session_id(), session.session_id());
    }

    #[test]
    fn receipt_round_trip_inside_ratchet() {
        use crate::receipt::Receipt;

        let (alice, alice_doc, bob, bob_doc, bundle, spk, opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut alice_session = initiation.session;
        let mut bob_session = accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &initiation.envelope,
            &SERVER,
            2,
        )
        .unwrap();
        let receipt = Receipt::new(vec![crate::MessageId::from_bytes([7_u8; 16])]).unwrap();
        let envelope = alice_session
            .encrypt_receipt(&receipt.to_bytes().unwrap(), 3)
            .unwrap();
        let plaintext = bob_session.decrypt(&envelope).unwrap();
        assert_eq!(Receipt::from_bytes(&plaintext).unwrap(), receipt);
    }

    #[test]
    fn group_tagged_pairwise_message_round_trip() {
        let (alice, alice_doc, bob, bob_doc, bundle, spk, opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut alice_session = initiation.session;
        let mut bob_session = accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &initiation.envelope,
            &SERVER,
            2,
        )
        .unwrap();

        let group_id = [0x44_u8; 16];
        let membership_hash = [0x55_u8; 32];
        let grouped = alice_session
            .encrypt_group(b"hello group", group_id, 3, membership_hash, 3)
            .unwrap();
        assert_eq!(grouped.header.group_id, Some(group_id));
        assert_eq!(grouped.header.group_epoch, Some(3));
        assert_eq!(grouped.header.membership_hash, Some(membership_hash));
        assert_eq!(bob_session.decrypt(&grouped).unwrap(), b"hello group");

        let reply = bob_session.encrypt(b"hello alice", 4).unwrap();
        assert_eq!(reply.header.group_id, None);
        assert_eq!(alice_session.decrypt(&reply).unwrap(), b"hello alice");

        let direct = alice_session.encrypt(b"one to one", 5).unwrap();
        assert_eq!(direct.header.group_id, None);
        assert_eq!(direct.header.group_epoch, None);
        assert_eq!(direct.header.membership_hash, None);
        assert_eq!(bob_session.decrypt(&direct).unwrap(), b"one to one");

        let grouped = alice_session
            .encrypt_group(b"tamper target", group_id, 4, membership_hash, 6)
            .unwrap();
        let mut tampered = grouped;
        tampered.header.group_epoch = Some(5);
        assert!(bob_session.decrypt(&tampered).is_err());
    }

    #[test]
    fn legacy_state_without_used_ratchet_pubs_still_loads() {
        let (alice, alice_doc, _bob, _bob_doc, bundle, _spk, _opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let session = initiation.session;
        let state = session.to_state_bytes().unwrap();
        assert!(!session.state.used_ratchet_pubs.is_empty());

        let value = cbor::decode(&state).unwrap();
        let Value::Map(entries) = value else {
            panic!("session state must be a CBOR map");
        };
        let legacy_entries: Vec<_> = entries
            .into_iter()
            .filter(|(key, _)| cbor::integer(key) != Some(15))
            .collect();
        let legacy = cbor::encode(&Value::Map(legacy_entries)).unwrap();

        let restored = Session::from_state_bytes(&legacy).unwrap();
        assert_eq!(restored.session_id(), session.session_id());
        assert!(
            !restored.state.used_ratchet_pubs.is_empty(),
            "missing used-key set should be seeded from the current receive chain"
        );
    }

    #[test]
    fn session_state_round_trip_continues_ratchet() {
        let (alice, alice_doc, bob, bob_doc, bundle, spk, opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut alice_session = initiation.session;
        let bob_session = accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &initiation.envelope,
            &SERVER,
            2,
        )
        .unwrap();

        let first = alice_session.encrypt(b"before restart", 3).unwrap();
        let alice_state = alice_session.to_state_bytes().unwrap();
        let bob_state = bob_session.to_state_bytes().unwrap();
        drop(alice_session);
        drop(bob_session);

        let mut restored_alice = Session::from_state_bytes(&alice_state).unwrap();
        let mut restored_bob = Session::from_state_bytes(&bob_state).unwrap();
        assert_eq!(restored_bob.decrypt(&first).unwrap(), b"before restart");

        let reply = restored_bob.encrypt(b"after restart", 4).unwrap();
        assert_eq!(restored_alice.decrypt(&reply).unwrap(), b"after restart");

        let alice_state = restored_alice.to_state_bytes().unwrap();
        let bob_state = restored_bob.to_state_bytes().unwrap();
        let mut reopened_alice = Session::from_state_bytes(&alice_state).unwrap();
        let mut reopened_bob = Session::from_state_bytes(&bob_state).unwrap();
        let next = reopened_alice.encrypt(b"still alive", 5).unwrap();
        assert_eq!(reopened_bob.decrypt(&next).unwrap(), b"still alive");
    }

    #[test]
    fn successive_prepare_encrypt_uses_distinct_nonces() {
        let (alice, alice_doc, _bob, _bob_doc, bundle, _spk, _opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut session = initiation.session;

        let chain_before = session.state.send_chain.unwrap();
        let first = session.prepare_encrypt(b"one", 3).unwrap();
        let chain_after_first = session.state.send_chain.unwrap();
        let second = session.prepare_encrypt(b"two", 4).unwrap();

        let (_, _, first_nonce) = kdf_chain(&chain_before).unwrap();
        let (_, _, second_nonce) = kdf_chain(&chain_after_first).unwrap();
        assert_ne!(first_nonce, second_nonce);
        assert_eq!(first.envelope.header.ratchet.unwrap().message_number, 0);
        assert_eq!(second.envelope.header.ratchet.unwrap().message_number, 1);
    }

    #[test]
    fn padding_uses_canonical_buckets() {
        for (payload_len, expected) in [
            (0usize, 512usize),
            (492, 512),
            (493, 1_024),
            (1_004, 1_024),
            (1_005, 2_048),
        ] {
            let payload = vec![0x5a; payload_len];
            let padded = pad_payload(&payload).unwrap();
            assert_eq!(padded.len() + TAG_LEN, expected);
            assert_eq!(unpad_payload(&padded).unwrap(), payload.as_slice());
        }
    }

    #[test]
    fn padding_round_trips_session_payloads() {
        let (alice, alice_doc, bob, bob_doc, bundle, spk, opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut session = initiation.session;
        let mut receiver = accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &initiation.envelope,
            &SERVER,
            2,
        )
        .unwrap();
        let payload = vec![7_u8; 20_000];
        let envelope = session.encrypt(&payload, 3).unwrap();
        assert_eq!(envelope.ciphertext.len(), 32_768);
        assert_eq!(receiver.decrypt(&envelope).unwrap(), payload);
    }

    #[test]
    fn malformed_padding_is_rejected() {
        let mut padded = pad_payload(b"hello").unwrap();
        let payload_len = padded.len() - PAD_LEN_BYTES;
        padded[payload_len] = 1;
        assert!(matches!(
            unpad_payload(&padded),
            Err(SessionError::InvalidPadding)
        ));

        let mut bad_suffix = pad_payload(b"hello").unwrap();
        let len = bad_suffix.len();
        bad_suffix[len - PAD_LEN_BYTES..].copy_from_slice(&u32::MAX.to_be_bytes());
        assert!(matches!(
            unpad_payload(&bad_suffix),
            Err(SessionError::InvalidPadding)
        ));
    }

    #[test]
    fn oversized_payload_is_rejected() {
        let max_payload = PAD_BUCKETS[PAD_BUCKETS.len() - 1] - TAG_LEN - PAD_LEN_BYTES;
        assert!(pad_payload(&vec![0_u8; max_payload]).is_ok());
        assert!(matches!(
            pad_payload(&vec![0_u8; max_payload + 1]),
            Err(SessionError::PayloadTooLarge)
        ));
    }

    /// Encodes the same plaintexts through the 1:1 ratchet and through MLS and
    /// compares the bucket each path lands in. The MLS wire size is measured
    /// relative to a per-bucket probe, so no MLS framing constant is guessed.
    #[test]
    fn mls_and_direct_share_padding_buckets() {
        use crate::mls::MlsClient;

        let (alice, alice_doc, _, _, bundle, _spk, _opk) = setup();
        let initiation = initiate(&alice, &alice_doc, &bundle, &SERVER, 2).unwrap();
        let mut direct = initiation.session;

        let owner = Identity::generate().unwrap();
        let member = Identity::generate().unwrap();
        let group_id = [0x71_u8; 16];
        let mut mls = MlsClient::new();
        mls.create_group(&owner, group_id).unwrap();
        let mut member_mls = MlsClient::new();
        let package = member_mls.create_key_package(&member).unwrap();
        let added = mls
            .add_members(&owner, &[package], &[member.syna_id().as_bytes().to_vec()])
            .unwrap();
        member_mls
            .join_from_welcome(&member, &added.welcome, group_id)
            .unwrap();

        // Probe: a payload at 3/4 of each bucket stays below the bucket in both
        // paths, so the wire size identifies the ciphertext bucket.
        let mut wire_to_bucket = std::collections::BTreeMap::new();
        for bucket in PAD_BUCKETS {
            let payload = vec![0x5a_u8; bucket * 3 / 4];
            let wire = mls.create_message(&owner, &payload).unwrap();
            assert!(
                wire_to_bucket.insert(wire.len(), bucket).is_none(),
                "two buckets produced the same MLS wire size"
            );
        }

        let mut timestamp = 3_u64;
        for bucket in PAD_BUCKETS {
            let payload = vec![0x5a_u8; bucket * 3 / 4];
            let envelope = direct.encrypt(&payload, timestamp).unwrap();
            timestamp += 1;
            assert_eq!(envelope.ciphertext.len(), bucket);
            let wire = mls.create_message(&owner, &payload).unwrap();
            let mls_bucket = wire_to_bucket
                .get(&wire.len())
                .copied()
                .expect("MLS wire size is not a protocol bucket");
            assert_eq!(mls_bucket, bucket);
        }

        // A wider sweep: MLS framing can push a payload that sits within
        // `MLS_APPLICATION_OVERHEAD` of a boundary into the next bucket, but it
        // never skips a bucket and never leaves the shared set.
        let mut observed = std::collections::BTreeSet::new();
        for payload_len in [
            0usize, 1, 100, 300, 700, 1_400, 2_800, 5_600, 11_000, 22_000, 44_000, 88_000, 176_000,
            352_000, 700_000, 1_000_000,
        ] {
            let payload = vec![0x5a_u8; payload_len];
            let envelope = direct.encrypt(&payload, timestamp).unwrap();
            timestamp += 1;
            let direct_bucket = envelope.ciphertext.len();
            let wire = mls.create_message(&owner, &payload).unwrap();
            let mls_bucket = wire_to_bucket
                .get(&wire.len())
                .copied()
                .expect("MLS wire size is not a protocol bucket");
            let direct_index = PAD_BUCKETS
                .iter()
                .position(|bucket| *bucket == direct_bucket)
                .expect("1:1 ciphertext is not a bucket");
            let mls_index = PAD_BUCKETS
                .iter()
                .position(|bucket| *bucket == mls_bucket)
                .expect("MLS ciphertext is not a bucket");
            assert!(
                mls_index == direct_index || mls_index == direct_index + 1,
                "payload {payload_len}: 1:1 bucket {direct_index}, MLS bucket {mls_index}"
            );
            observed.insert(wire.len());
        }
        assert_eq!(observed.len(), PAD_BUCKETS.len());
    }
}
