//! Capability and crypto-suite registry (PQ-01).
//!
//! Cryptography changes need a way to say "this peer can do X" without a flag
//! day and without a silent downgrade. This module is the single place that
//! names:
//!
//! * **suites** — the algorithm bundle an envelope is protected with,
//! * **capabilities** — optional features negotiated between two peers (or a
//!   client and the relay) that do not change the wire format on their own.
//!
//! Rules enforced here, not by convention:
//!
//! * An unknown suite or capability token is an **error**. A parser that
//!   silently drops what it does not understand turns a downgrade into a
//!   default.
//! * Negotiation is **intersection only**. There is no "prefer" that falls back
//!   without telling the caller; the caller decides what an empty intersection
//!   means (usually: refuse the session, or warn and continue in legacy mode).
//! * Suite identifiers are stable. Reserved values are never reused.
//!
//! This module does not implement the algorithms; it records which ones a
//! build supports and what two peers agreed on.

use std::fmt;
use thiserror::Error;

/// Envelope suite: X25519 + Ed25519 + AES-256-GCM (the 0.1.x baseline).
pub const SUITE_CLASSIC: u16 = 1;
/// Envelope suite: X25519 + ML-KEM-768 hybrid KEM, Ed25519 signatures.
pub const SUITE_HYBRID: u16 = 2;
/// Reserved: hybrid KEM plus ML-DSA-65 composite signatures.
pub const SUITE_HYBRID_PQ_SIGNATURES: u16 = 3;

/// Capability: the transport offers `X25519MLKEM768` (RFC 9266 hybrid).
pub const CAPABILITY_PQ_TLS: u64 = 1 << 0;
/// Capability: the peer understands a PQXDH-style 1:1 handshake.
pub const CAPABILITY_PQXDH: u64 = 1 << 1;
/// Capability: the peer verifies ML-DSA-65 composite identity signatures.
pub const CAPABILITY_PQ_SIGNATURES: u64 = 1 << 2;
/// Capability: the peer exchanges signed group consistency checkpoints.
pub const CAPABILITY_GROUP_CHECKPOINT: u64 = 1 << 3;
/// Capability: the peer understands MLS PQ ciphersuites (experimental).
pub const CAPABILITY_MLS_PQ: u64 = 1 << 4;
/// Capability: the peer understands recipient-encrypted envelope headers.
pub const CAPABILITY_HEADER_CONFIDENTIALITY: u64 = 1 << 5;
/// Capability: the relay derives and verifies the RFC 9266 `tls-exporter`
/// channel binding on every authenticated request (SRV-01).
pub const CAPABILITY_TLS_EXPORTER: u64 = 1 << 6;
/// Capability: the peer understands the authenticated session-rekey marker and
/// will replace a bounded 1:1 session with a fresh one (PQ-07).
///
/// This is a peer-to-peer capability. The relay is a prekey store, not a
/// session endpoint, so it does not need to advertise it. A build that does not
/// advertise it must not be sent a rekey SESSION_INIT: the additive handshake
/// field would be an unknown field to an older decoder.
pub const CAPABILITY_SESSION_REKEY: u64 = 1 << 7;
/// Capability: the relay accepts token-authenticated sealed deliveries
/// (MET-07, opt-in, contacts-only). The recipient issues single-use tokens;
/// the sender presents one without a bearer token.
pub const CAPABILITY_SEALED_SENDER: u64 = 1 << 8;

/// Capabilities this build can offer, in the order they are rendered.
const KNOWN: &[(u64, &str)] = &[
    (CAPABILITY_PQ_TLS, "pq-tls"),
    (CAPABILITY_PQXDH, "pqxdh"),
    (CAPABILITY_PQ_SIGNATURES, "pq-signatures"),
    (CAPABILITY_GROUP_CHECKPOINT, "group-checkpoint"),
    (CAPABILITY_MLS_PQ, "mls-pq"),
    (CAPABILITY_HEADER_CONFIDENTIALITY, "header-confidentiality"),
    (CAPABILITY_TLS_EXPORTER, "tls-exporter"),
    (CAPABILITY_SESSION_REKEY, "session-rekey"),
    (CAPABILITY_SEALED_SENDER, "sealed-sender"),
];

/// Errors returned while parsing, rendering, or negotiating capabilities.
#[derive(Debug, Error, PartialEq, Eq)]
pub enum CapabilityError {
    /// A token is not in the registry.
    #[error("unknown capability token: {0}")]
    UnknownToken(String),
    /// A token appeared twice.
    #[error("duplicate capability token: {0}")]
    DuplicateToken(String),
    /// More tokens than the registry can ever contain.
    #[error("too many capabilities")]
    TooMany,
    /// A suite identifier is not defined by this build.
    #[error("unknown crypto suite: {0}")]
    UnknownSuite(u16),
    /// A required capability was not negotiated.
    #[error("peer does not support {0}")]
    Unsupported(&'static str),
}

/// A set of negotiated capabilities.
///
/// Internally a bitmask over the stable bit values above. Construct it with
/// [`Capabilities::parse`] or [`Capabilities::from_bits`], never by poking the
/// bits directly, so unknown values cannot enter.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Capabilities(u64);

impl Capabilities {
    /// An empty set: legacy behaviour only.
    #[must_use]
    pub const fn none() -> Self {
        Self(0)
    }

    /// Everything this build knows how to offer.
    #[must_use]
    pub fn all() -> Self {
        Self(KNOWN.iter().fold(0_u64, |bits, (bit, _)| bits | bit))
    }

    /// Builds a set from a bitmask, rejecting bits this build does not define.
    pub fn from_bits(bits: u64) -> Result<Self, CapabilityError> {
        let known = Self::all().0;
        if bits & !known != 0 {
            return Err(CapabilityError::TooMany);
        }
        Ok(Self(bits))
    }

    /// Returns the raw bitmask.
    #[must_use]
    pub const fn bits(self) -> u64 {
        self.0
    }

    /// Whether `bit` is in the set.
    #[must_use]
    pub const fn supports(self, bit: u64) -> bool {
        self.0 & bit == bit
    }

    /// Adds a capability.
    #[must_use]
    pub const fn with(self, bit: u64) -> Self {
        Self(self.0 | bit)
    }

    /// Parses a comma-separated capability list.
    ///
    /// Whitespace around tokens is ignored; an empty string is the empty set.
    /// An unknown or duplicated token is an error: a peer must not be able to
    /// smuggle in a name this build will later interpret differently.
    pub fn parse(value: &str) -> Result<Self, CapabilityError> {
        let mut bits = 0_u64;
        let mut seen: Vec<&str> = Vec::new();
        for token in value.split(',') {
            let token = token.trim();
            if token.is_empty() {
                continue;
            }
            let (bit, _) = KNOWN
                .iter()
                .find(|(_, name)| name.eq_ignore_ascii_case(token))
                .ok_or_else(|| CapabilityError::UnknownToken(token.to_owned()))?;
            if seen
                .iter()
                .any(|existing| existing.eq_ignore_ascii_case(token))
            {
                return Err(CapabilityError::DuplicateToken(token.to_owned()));
            }
            seen.push(token);
            bits |= *bit;
        }
        Ok(Self(bits))
    }

    /// Renders the set as a stable comma-separated list.
    #[must_use]
    pub fn as_str(self) -> String {
        KNOWN
            .iter()
            .filter(|(bit, _)| self.supports(*bit))
            .map(|(_, name)| *name)
            .collect::<Vec<_>>()
            .join(",")
    }

    /// Negotiates with a peer: the intersection of both sets.
    ///
    /// The caller decides what an empty intersection means. This function never
    /// invents a capability, and never keeps one the peer did not offer.
    #[must_use]
    pub const fn negotiate(self, peer: Self) -> Self {
        Self(self.0 & peer.0)
    }

    /// Fails unless `bit` was negotiated.
    pub fn require(self, bit: u64) -> Result<(), CapabilityError> {
        if self.supports(bit) {
            return Ok(());
        }
        let name = KNOWN
            .iter()
            .find(|(candidate, _)| *candidate == bit)
            .map_or("unknown capability", |(_, name)| *name);
        Err(CapabilityError::Unsupported(name))
    }
}

impl fmt::Display for Capabilities {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(&self.as_str())
    }
}

/// Returns the display name of a suite, or an error for an unknown id.
pub fn suite_name(suite: u16) -> Result<&'static str, CapabilityError> {
    match suite {
        SUITE_CLASSIC => Ok("classic"),
        SUITE_HYBRID => Ok("hybrid-x25519-mlkem768"),
        SUITE_HYBRID_PQ_SIGNATURES => Ok("hybrid-pq-signatures"),
        other => Err(CapabilityError::UnknownSuite(other)),
    }
}

/// Whether this build can process an envelope with `suite`.
///
/// Suite 2 is implemented by the capability-gated PQXDH spike (PQ-02). It is
/// **not** enabled by default on the wire: the caller must negotiate
/// [`CAPABILITY_PQXDH`] before initiating a v2 session. `SUITE_HYBRID_PQ_SIGNATURES`
/// remains reserved: a build that cannot verify ML-DSA-65 must reject it rather
/// than treat it as classic.
#[must_use]
pub fn suite_supported(suite: u16) -> bool {
    matches!(suite, SUITE_CLASSIC | SUITE_HYBRID)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_list_is_the_empty_set() {
        assert_eq!(Capabilities::parse("").unwrap(), Capabilities::none());
        assert_eq!(Capabilities::parse(" , ").unwrap(), Capabilities::none());
        assert_eq!(Capabilities::none().as_str(), "");
    }

    #[test]
    fn round_trips_through_text() {
        let caps = Capabilities::none()
            .with(CAPABILITY_PQ_TLS)
            .with(CAPABILITY_GROUP_CHECKPOINT);
        assert_eq!(Capabilities::parse(&caps.as_str()).unwrap(), caps);
    }

    #[test]
    fn unknown_tokens_are_errors() {
        assert_eq!(
            Capabilities::parse("pq-tls,telepathy"),
            Err(CapabilityError::UnknownToken("telepathy".to_owned()))
        );
    }

    #[test]
    fn duplicate_tokens_are_errors() {
        assert_eq!(
            Capabilities::parse("pq-tls,pq-tls"),
            Err(CapabilityError::DuplicateToken("pq-tls".to_owned()))
        );
    }

    #[test]
    fn negotiation_is_intersection_only() {
        let local = Capabilities::all();
        let peer = Capabilities::none().with(CAPABILITY_PQ_TLS);
        let agreed = local.negotiate(peer);
        assert!(agreed.supports(CAPABILITY_PQ_TLS));
        assert!(!agreed.supports(CAPABILITY_PQXDH));
        assert_eq!(agreed, peer);
    }

    #[test]
    fn an_empty_intersection_requires_a_decision() {
        let local = Capabilities::none().with(CAPABILITY_PQXDH);
        let agreed = local.negotiate(Capabilities::none());
        assert_eq!(agreed, Capabilities::none());
        assert!(agreed.require(CAPABILITY_PQXDH).is_err());
    }

    #[test]
    fn undefined_bits_are_rejected() {
        assert_eq!(
            Capabilities::from_bits(1 << 63),
            Err(CapabilityError::TooMany)
        );
    }

    #[test]
    fn suite_registry_rejects_unknown_ids() {
        assert_eq!(suite_name(SUITE_CLASSIC).unwrap(), "classic");
        assert_eq!(suite_name(SUITE_HYBRID).unwrap(), "hybrid-x25519-mlkem768");
        assert!(matches!(
            suite_name(0),
            Err(CapabilityError::UnknownSuite(0))
        ));
        // Suite 2 is implemented behind the PQXDH capability (PQ-02); suite 3
        // is still reserved and must be rejected rather than treated as classic.
        assert!(suite_supported(SUITE_HYBRID));
        assert!(!suite_supported(SUITE_HYBRID_PQ_SIGNATURES));
    }

    #[test]
    fn all_lists_every_known_bit() {
        assert_eq!(
            Capabilities::all().as_str(),
            "pq-tls,pqxdh,pq-signatures,group-checkpoint,mls-pq,header-confidentiality,tls-exporter,session-rekey,sealed-sender"
        );
    }
}
