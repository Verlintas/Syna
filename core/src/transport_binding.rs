//! TLS channel-binding classification (SRV-01).
//!
//! The auth transcript carries a 32-byte `tls_exporter` field. The shipped
//! client now fills it with a real per-connection exporter whenever the relay
//! advertises `tls-exporter`; the pinned certificate fingerprint (or zeroes in
//! local HTTP development) remains only for relays that do not advertise it
//! and for the OkHttp fallback. The fingerprint binds authentication to the
//! certificate, not to the TLS channel.
//!
//! This module makes the difference explicit so the relay can:
//!
//! * log which binding kind a deployment uses,
//! * refuse a fingerprint-only binding when an operator has moved transport
//!   into Rust and configured `SYNA_REQUIRE_TLS_EXPORTER=1` (fail closed),
//! * stop any code or document from calling the fingerprint "the exporter".
//!
//! A relay that terminates TLS itself (`server/src/tls.rs`) recomputes the
//! exporter from the live connection and compares it with the classified value;
//! this module only classifies, it never verifies. Advertising the
//! `tls-exporter` capability is gated on that verifier being active
//! ([`crate::capability`] and [ADR 0005](../../docs/adr/0005-transport-ownership.md)).

/// How a peer bound its auth transcript to the transport.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TransportBinding {
    /// All-zero value, used by local HTTP development.
    Development,
    /// The pinned certificate fingerprint, kept for old relays and the OkHttp
    /// fallback.
    Fingerprint([u8; 32]),
    /// A value that is neither zero nor the pin: a per-connection exporter.
    ///
    /// "Exporter-shaped" is not "verified". Only a relay that owns the TLS
    /// session can recompute and verify it.
    Exporter([u8; 32]),
}

impl TransportBinding {
    /// Classifies the value the client put in the auth transcript.
    ///
    /// `tls_fingerprint` is `None` when the relay is running plain HTTP.
    #[must_use]
    pub fn classify(value: &[u8; 32], tls_fingerprint: Option<&[u8; 32]>) -> Self {
        if *value == [0_u8; 32] {
            return Self::Development;
        }
        match tls_fingerprint {
            Some(fingerprint) if value == fingerprint => Self::Fingerprint(*value),
            _ => Self::Exporter(*value),
        }
    }

    /// Stable lowercase name for logs and diagnostics.
    #[must_use]
    pub const fn kind(self) -> &'static str {
        match self {
            Self::Development => "development",
            Self::Fingerprint(_) => "certificate-fingerprint",
            Self::Exporter(_) => "tls-exporter",
        }
    }

    /// Whether the binding is a per-connection exporter.
    #[must_use]
    pub const fn is_exporter(self) -> bool {
        matches!(self, Self::Exporter(_))
    }
}

/// What a relay accepts.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BindingPolicy {
    /// Accept fingerprint and development bindings (the default relay policy,
    /// so old clients keep working while the capability is advertised).
    AllowFingerprint,
    /// Accept only an exporter the relay can recompute and verify
    /// (`SYNA_REQUIRE_TLS_EXPORTER=1`). A connection with no exporter to
    /// compare against is rejected rather than trusted.
    RequireExporter,
}

impl BindingPolicy {
    /// Reads the policy from an environment value (`1`/`true`/`yes`).
    #[must_use]
    pub fn from_env_value(value: Option<&str>) -> Self {
        match value {
            Some(value) if matches!(value.trim(), "1" | "true" | "TRUE" | "yes" | "YES") => {
                Self::RequireExporter
            }
            _ => Self::AllowFingerprint,
        }
    }

    /// Whether `binding` is acceptable under this policy.
    #[must_use]
    pub const fn accepts(self, binding: TransportBinding) -> bool {
        match self {
            Self::AllowFingerprint => true,
            Self::RequireExporter => binding.is_exporter(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zero_is_development() {
        assert_eq!(
            TransportBinding::classify(&[0_u8; 32], Some(&[0x11; 32])),
            TransportBinding::Development
        );
    }

    #[test]
    fn the_pin_is_classified_as_a_fingerprint() {
        let pin = [0x11_u8; 32];
        assert_eq!(
            TransportBinding::classify(&pin, Some(&pin)),
            TransportBinding::Fingerprint(pin)
        );
        assert!(!TransportBinding::classify(&pin, Some(&pin)).is_exporter());
    }

    #[test]
    fn any_other_value_is_exporter_shaped() {
        let binding = TransportBinding::classify(&[0x22_u8; 32], Some(&[0x11; 32]));
        assert_eq!(binding, TransportBinding::Exporter([0x22_u8; 32]));
        assert!(binding.is_exporter());
        // Without TLS the relay has no pin, so any non-zero value is exporter-
        // shaped rather than silently treated as a pin.
        assert!(TransportBinding::classify(&[0x22_u8; 32], None).is_exporter());
    }

    #[test]
    fn the_default_policy_accepts_everything() {
        let policy = BindingPolicy::from_env_value(None);
        assert_eq!(policy, BindingPolicy::AllowFingerprint);
        assert!(policy.accepts(TransportBinding::Development));
        assert!(policy.accepts(TransportBinding::Fingerprint([1; 32])));
        assert!(policy.accepts(TransportBinding::Exporter([2; 32])));
    }

    #[test]
    fn requiring_an_exporter_rejects_fingerprint_and_development() {
        for value in ["1", "true", "TRUE", "yes", " 1 "] {
            let policy = BindingPolicy::from_env_value(Some(value));
            assert_eq!(policy, BindingPolicy::RequireExporter, "{value}");
            assert!(!policy.accepts(TransportBinding::Development));
            assert!(!policy.accepts(TransportBinding::Fingerprint([1; 32])));
            assert!(policy.accepts(TransportBinding::Exporter([2; 32])));
        }
    }

    #[test]
    fn other_values_keep_the_permissive_default() {
        for value in ["0", "false", "no", "maybe", ""] {
            assert_eq!(
                BindingPolicy::from_env_value(Some(value)),
                BindingPolicy::AllowFingerprint,
                "{value}"
            );
        }
    }

    #[test]
    fn kind_names_are_stable() {
        assert_eq!(TransportBinding::Development.kind(), "development");
        assert_eq!(
            TransportBinding::Fingerprint([0; 32]).kind(),
            "certificate-fingerprint"
        );
        assert_eq!(TransportBinding::Exporter([0; 32]).kind(), "tls-exporter");
    }
}
