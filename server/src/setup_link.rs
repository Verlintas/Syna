//! Headless `syna://setup` link generation.
//!
//! The desktop GUI renders the same payload as a QR code. This helper lets a
//! headless operator print a link without reimplementing the format.

/// Builds the link consumed by the Android setup parser.
///
/// `fingerprint` is the SHA-256 of the TLS leaf certificate and is omitted for
/// `http://` URLs, where Android would reject a pinned fingerprint.
#[must_use]
pub fn build_setup_link(
    base_url: &str,
    code: &str,
    setup_mode: bool,
    fingerprint: Option<[u8; 32]>,
) -> Option<String> {
    let base = base_url.trim().trim_end_matches('/');
    if !base.starts_with("http://") && !base.starts_with("https://") {
        return None;
    }
    let code = code.trim();
    if code.is_empty() {
        return None;
    }
    let mut link = String::with_capacity(96);
    link.push_str("syna://setup?url=");
    link.push_str(&encode(base));
    link.push_str("&code=");
    link.push_str(&encode(code));
    link.push_str(if setup_mode {
        "&mode=setup"
    } else {
        "&mode=invite"
    });
    if base.starts_with("https://")
        && let Some(fingerprint) = fingerprint
    {
        link.push_str("&fp=");
        link.push_str(&hex(&fingerprint));
    }
    Some(link)
}

fn encode(value: &str) -> String {
    let mut output = String::with_capacity(value.len() * 3);
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'.' | b'_' | b'~') {
            output.push(char::from(byte));
        } else {
            use std::fmt::Write as _;
            let _ = write!(output, "%{byte:02X}");
        }
    }
    output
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_https_setup_link_with_fingerprint() {
        let fingerprint = [0xab; 32];
        assert_eq!(
            build_setup_link(
                "https://192.168.1.20:8443/",
                "abcde12345",
                true,
                Some(fingerprint),
            )
            .unwrap(),
            format!(
                "syna://setup?url=https%3A%2F%2F192.168.1.20%3A8443&code=abcde12345&mode=setup&fp={}",
                "ab".repeat(32)
            )
        );
    }

    #[test]
    fn omits_fingerprint_for_http_and_invite_mode() {
        assert_eq!(
            build_setup_link("http://10.0.2.2:8443", "invite123", false, Some([0xcd; 32])).unwrap(),
            "syna://setup?url=http%3A%2F%2F10.0.2.2%3A8443&code=invite123&mode=invite"
        );
    }

    #[test]
    fn rejects_invalid_inputs() {
        assert!(build_setup_link("ftp://relay", "abcde12345", true, None).is_none());
        assert!(build_setup_link("https://relay", "", true, None).is_none());
    }
}
