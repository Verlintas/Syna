//! Log and audit redaction.
//!
//! Structured logs must stay useful for incident response without turning into
//! a reconstruction of the relay's social graph. Identifiers are therefore
//! replaced by a truncated keyed hash bound to this process boot:
//!
//! * the same identifier yields the same short label within one process run, so
//!   an operator can still group "all events about this mailbox" in one boot;
//! * the key is fresh random material held only in memory, so labels cannot be
//!   correlated across restarts and cannot be reversed offline;
//! * the output is truncated, so a label does not carry the full identifier.
//!
//! Never use this module for values a caller must act on (routing, rate limits,
//! authorization). It is for log and audit output only.

use std::net::IpAddr;
use std::sync::OnceLock;
use syna_core::crypto;

/// Number of hexadecimal characters kept from a redacted identifier.
const LOG_ID_HEX_CHARS: usize = 12;
/// Number of hexadecimal characters kept from a redacted source IP.
const IP_HEX_CHARS: usize = 8;
/// Domain separator for identifier labels.
const LOG_ID_DOMAIN: &str = "Syna/v0.1/log-id";
/// Domain separator for source-IP fingerprints.
const IP_DOMAIN: &str = "Syna/v0.1/audit-ip";

/// Key for this process boot.
///
/// This is deliberately *not* the persisted `server_seed`: a stable seed would
/// let historical logs and audit rows be re-linked across restarts and backups.
/// If the OS RNG fails the key degrades to all-zero bytes; the output is still
/// truncated, but operators should treat an RNG failure as a serious host
/// problem.
fn boot_key() -> &'static [u8; 32] {
    static KEY: OnceLock<[u8; 32]> = OnceLock::new();
    KEY.get_or_init(|| crypto::random_bytes::<32>().unwrap_or([0_u8; 32]))
}

fn fingerprint(key: &[u8; 32], domain: &str, value: &str, hex_chars: usize) -> String {
    let mut input = Vec::with_capacity(domain.len() + 1 + value.len());
    input.extend_from_slice(domain.as_bytes());
    input.push(0);
    input.extend_from_slice(value.as_bytes());
    let digest = crypto::hmac_sha256(key, &input).unwrap_or([0_u8; 32]);
    let mut output = String::with_capacity(hex_chars);
    for byte in digest.iter().take(hex_chars.div_ceil(2)) {
        output.push_str(&format!("{byte:02x}"));
    }
    output.truncate(hex_chars);
    output
}

/// Returns a short, per-boot label for a log or audit line that would otherwise
/// carry a raw Syna ID, mailbox/group/invite/blob/avatar/package ID, or request
/// ID.
///
/// The result is 12 lowercase hexadecimal characters (48 bits). It is stable
/// for one value within one process boot and unrelated to the value itself.
#[must_use]
pub fn log_id(value: &str) -> String {
    fingerprint(boot_key(), LOG_ID_DOMAIN, value, LOG_ID_HEX_CHARS)
}

/// Returns a short, per-boot fingerprint for a client source IP address.
///
/// The result is 8 lowercase hexadecimal characters (32 bits). It is the only
/// sanctioned derivation for a stored audit IP. The shipped owner audit log
/// stores no IP at all; this exists for the administrative audit table
/// described in `docs/server.md` and for abuse diagnostics.
///
/// The key is the in-memory boot key, so identical addresses produce different
/// fingerprints after a restart. Fingerprints cannot be correlated across
/// boots, and `source_ip_hash` values written by older releases (stable seed,
/// full-length digest) cannot be correlated with current ones either.
#[must_use]
pub fn ip_fingerprint(ip: IpAddr) -> String {
    fingerprint(boot_key(), IP_DOMAIN, &ip.to_string(), IP_HEX_CHARS)
}

/// Replaces every run of 32 or more lowercase/uppercase hexadecimal characters
/// in one formatted log line with a per-boot [`log_id`] label.
///
/// This is the last line of defence at the executable's stderr boundary. Field
/// redaction in the code is the primary control; this scrubber makes a missed
/// field (or a future `Display` impl that prints an identifier) non-reversible
/// without hiding the rest of the line. Runs below 32 characters are left alone
/// because sequence numbers, ports, and durations are all shorter.
#[must_use]
pub fn scrub_hex_identifiers(line: &str) -> String {
    let mut output = String::with_capacity(line.len());
    let bytes = line.as_bytes();
    let mut index = 0;
    while index < bytes.len() {
        if bytes[index].is_ascii_hexdigit() {
            let start = index;
            while index < bytes.len() && bytes[index].is_ascii_hexdigit() {
                index += 1;
            }
            let run = &line[start..index];
            if run.len() >= 32 {
                output.push_str("redacted:");
                output.push_str(&log_id(&run.to_ascii_lowercase()));
            } else {
                output.push_str(run);
            }
        } else {
            let character = line[index..].chars().next().expect("valid character");
            output.push(character);
            index += character.len_utf8();
        }
    }
    output
}

/// Factory for [`RedactingLogWriter`], installed by `main` as the tracing
/// subscriber's writer.
#[derive(Clone, Copy, Debug, Default)]
pub struct RedactingLogWriter;

impl RedactingLogWriter {
    /// Creates the writer factory used by `main`'s tracing subscriber.
    #[must_use]
    pub const fn new() -> Self {
        Self
    }
}

/// One event's buffered writer.
///
/// `tracing-subscriber` creates a writer per formatted event, so a token split
/// across several writes within one event is still joined before scrubbing.
/// Lines are flushed as soon as a newline arrives; any residual bytes are
/// scrubbed and written on drop.
#[derive(Debug, Default)]
pub struct RedactingLineWriter {
    residual: Vec<u8>,
}

impl std::io::Write for RedactingLineWriter {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        self.residual.extend_from_slice(bytes);
        while let Some(newline) = self.residual.iter().position(|byte| *byte == b'\n') {
            let line: Vec<u8> = self.residual.drain(..=newline).collect();
            let text = String::from_utf8_lossy(&line);
            print!("{}", scrub_hex_identifiers(&text));
        }
        Ok(bytes.len())
    }

    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

impl Drop for RedactingLineWriter {
    fn drop(&mut self) {
        if !self.residual.is_empty() {
            let text = String::from_utf8_lossy(&self.residual);
            print!("{}", scrub_hex_identifiers(&text));
        }
    }
}

impl<'a> tracing_subscriber::fmt::MakeWriter<'a> for RedactingLogWriter {
    type Writer = RedactingLineWriter;

    fn make_writer(&'a self) -> Self::Writer {
        RedactingLineWriter::default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn log_id_is_stable_truncated_and_not_the_input() {
        let id = "0123456789abcdef0123456789abcdef";
        let first = log_id(id);
        assert_eq!(first, log_id(id));
        assert_eq!(first.len(), LOG_ID_HEX_CHARS);
        assert!(first.bytes().all(|byte| byte.is_ascii_hexdigit()));
        assert!(!id.contains(&first));
        assert_ne!(log_id("00000000000000000000000000000000"), first);
    }

    #[test]
    fn ip_fingerprint_is_truncated_and_hides_the_address() {
        let first: IpAddr = "192.0.2.10".parse().unwrap();
        let second: IpAddr = "192.0.2.11".parse().unwrap();
        let label = ip_fingerprint(first);
        assert_eq!(label, ip_fingerprint(first));
        assert_ne!(label, ip_fingerprint(second));
        assert_eq!(label.len(), IP_HEX_CHARS);
        assert!(!label.contains("192.0.2"));
        assert!(!label.contains('.') && !label.contains(':'));
    }

    #[test]
    fn different_boot_keys_do_not_relink() {
        let key_a = [0x11_u8; 32];
        let key_b = [0x22_u8; 32];
        let value = "0123456789abcdef0123456789abcdef";
        let a = fingerprint(&key_a, LOG_ID_DOMAIN, value, LOG_ID_HEX_CHARS);
        let b = fingerprint(&key_b, LOG_ID_DOMAIN, value, LOG_ID_HEX_CHARS);
        assert_ne!(a, b, "labels must not be linkable across boots or seeds");
    }

    #[test]
    fn scrubber_redacts_32_hex_runs_and_keeps_short_values() {
        let syna_id = "0123456789abcdef0123456789abcdef";
        let line = format!("repair syna_id={syna_id} seq=42 port=8443 bytes=ABCDEF01");
        let scrubbed = scrub_hex_identifiers(&line);
        assert!(!scrubbed.contains(syna_id), "{scrubbed}");
        assert!(scrubbed.contains("syna_id=redacted:"), "{scrubbed}");
        assert!(scrubbed.contains("seq=42"), "{scrubbed}");
        assert!(scrubbed.contains("port=8443"), "{scrubbed}");
        // 8-character hex is too short to be an identifier and is preserved.
        assert!(scrubbed.contains("bytes=ABCDEF01"), "{scrubbed}");
        // Scrubbing is deterministic for one value within a boot.
        assert_eq!(scrubbed, scrub_hex_identifiers(&line));
    }

    #[test]
    fn scrubber_handles_uppercase_and_odd_lengths() {
        let value = "ABCDEF0123456789ABCDEF0123456789AB";
        let scrubbed = scrub_hex_identifiers(value);
        assert!(!scrubbed.contains(value));
        assert_eq!(scrubbed, scrub_hex_identifiers(value));
        assert!(scrubbed.starts_with("redacted:"));
    }
}
