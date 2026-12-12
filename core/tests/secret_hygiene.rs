//! Source-level secret-handling checks (PRO-08).
//!
//! This test is intentionally narrow and textual. It does not prove
//! constant-time behaviour and it cannot inspect compiler optimisations. It
//! only fails the two regressions that are cheap to reintroduce and expensive
//! to notice:
//!
//! 1. a new `Debug` derive on a type whose fields hold key material, and
//! 2. a secret-looking field interpolated into an error or format string.
//!
//! A type is treated as secret-bearing when its body names a private key type
//! (`X25519KeyPair`, `Ed25519KeyPair`, `StaticSecret`, `SigningKey`, ...) or a
//! field whose name contains a secret marker (`secret`, `seed`, `root_key`,
//! `chain_key`, `next_state`, ...). A manual `impl Debug for Type` is allowed:
//! that is where redaction is expected to happen, and the FFI redaction tests
//! check the actual output.

use std::collections::VecDeque;
use std::path::PathBuf;

/// Field names or types that mean "this value must not be printed".
const SECRET_MARKERS: &[&str] = &[
    "secret",
    "seed",
    "seed_bytes",
    "keypair",
    "private_key",
    "signing_key",
    "StaticSecret",
    "SigningKey",
    "AeadKey",
    "X25519KeyPair",
    "Ed25519KeyPair",
    "SignedPreKeyRecord",
    "OneTimePreKeyRecord",
    "root_key",
    "chain_key",
    "send_chain",
    "recv_chain",
    "message_key",
    "next_state",
    "nonce_prefix",
    // PQ-04 / PQ-02 secret-bearing types. The seed and KEM markers make the
    // scan cover the v2 code even when a field is renamed away from "secret".
    "PqSigningKeyPair",
    "PqKemKeyPair",
    "PqSignedPreKeyRecord",
    "PqOneTimePreKeyRecord",
    "DecapsulationKey",
    "MlDsa65",
    "MlKem768",
    "pq_seed",
    "kem_seed",
    "signing_seed",
];

/// Names that are safe to format even though they are key-adjacent.
const SAFE_PLACEHOLDERS: &[&str] = &[
    "key_id",
    "key_len",
    "key_package",
    "public_key",
    "signing_public",
    "verifying",
];

fn source_files() -> Vec<PathBuf> {
    let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src");
    let mut directories = VecDeque::from([root]);
    let mut files = Vec::new();
    while let Some(directory) = directories.pop_front() {
        for entry in std::fs::read_dir(&directory).expect("read source directory") {
            let path = entry.expect("directory entry").path();
            if path.is_dir() {
                directories.push_back(path);
            } else if path.extension().is_some_and(|extension| extension == "rs") {
                files.push(path);
            }
        }
    }
    files.sort();
    files
}

fn contains_secret_marker(text: &str) -> bool {
    SECRET_MARKERS.iter().any(|marker| text.contains(marker))
}

/// Returns the byte offset of the brace matching `open`, if any.
fn matching_brace(source: &str, open: usize) -> Option<usize> {
    let mut depth = 0_i32;
    for (offset, character) in source[open..].char_indices() {
        match character {
            '{' => depth += 1,
            '}' => {
                depth -= 1;
                if depth == 0 {
                    return Some(open + offset);
                }
            }
            _ => {}
        }
    }
    None
}

/// Returns `(name, body)` for every `struct Name { ... }` in one source file.
fn struct_blocks(source: &str) -> Vec<(String, String)> {
    let mut blocks = Vec::new();
    let mut cursor = 0;
    while let Some(relative) = source[cursor..].find("struct ") {
        let start = cursor + relative + "struct ".len();
        let rest = &source[start..];
        let name_end = rest
            .find(|character: char| !character.is_alphanumeric() && character != '_')
            .unwrap_or(rest.len());
        let name = rest[..name_end].to_owned();
        let Some(body_open_relative) = rest[name_end..].find('{') else {
            cursor = start;
            continue;
        };
        let open = start + name_end + body_open_relative;
        let Some(close) = matching_brace(source, open) else {
            break;
        };
        blocks.push((name, source[open..=close].to_owned()));
        cursor = close + 1;
    }
    blocks
}

/// Returns the attribute text immediately above `struct Name`.
fn attributes_above(source: &str, name: &str) -> String {
    let marker = format!("struct {name}");
    let Some(position) = source.find(&marker) else {
        return String::new();
    };
    let mut lines: Vec<&str> = source[..position].lines().collect();
    let mut attributes = Vec::new();
    while let Some(line) = lines.pop() {
        let trimmed = line.trim();
        if trimmed.starts_with("#[") {
            attributes.push(trimmed);
            continue;
        }
        // Doc comments may sit between the derive and the item. Any other
        // line (blank, closing brace, another item) ends the attribute block,
        // so a derive on an earlier struct cannot be attributed to this one.
        if trimmed.starts_with("///") || trimmed.starts_with("//") {
            continue;
        }
        break;
    }
    attributes.reverse();
    attributes.join("\n")
}

#[test]
fn pq_secret_types_are_covered_by_the_scan() {
    // A type is scanned when its body contains one of these markers. Keep the
    // PQ-04/PQ-02 secret types in that set even if a field is renamed.
    for sample in [
        "signing: PqSigningKeyPair",
        "keypair: PqKemKeyPair",
        "keypair: PqSignedPreKeyRecord",
        "keypair: PqOneTimePreKeyRecord",
        "secret: DecapsulationKey<MlKem768>",
        "signing: SigningKey<MlDsa65>",
        "pq_seed: [u8; 32]",
        "kem_seed: [u8; 64]",
        "signing_seed: [u8; 32]",
    ] {
        assert!(
            contains_secret_marker(sample),
            "the source scan no longer covers {sample:?}"
        );
    }
}

#[test]
fn no_debug_derive_on_secret_bearing_types() {
    let mut offenders = Vec::new();
    for path in source_files() {
        let source = std::fs::read_to_string(&path).expect("read source file");
        for (name, body) in struct_blocks(&source) {
            if !contains_secret_marker(&body) {
                continue;
            }
            let attributes = attributes_above(&source, &name);
            if !attributes.contains("Debug") {
                continue;
            }
            let manual_debug = source.contains(&format!("impl std::fmt::Debug for {name}"))
                || source.contains(&format!("impl fmt::Debug for {name}"));
            if !manual_debug {
                offenders.push(format!("{}: {name} derives Debug", path.display()));
            }
        }
    }
    assert!(
        offenders.is_empty(),
        "secret-bearing types must not derive Debug (add a manual redacting impl):\n{}",
        offenders.join("\n")
    );
}

#[test]
fn secret_fields_are_not_formatted_into_errors() {
    let mut offenders = Vec::new();
    for path in source_files() {
        let source = std::fs::read_to_string(&path).expect("read source file");
        for (line_number, line) in source.lines().enumerate() {
            let Some(attribute) = line.trim().strip_prefix("#[error(") else {
                continue;
            };
            let Some(open) = attribute.find('"') else {
                continue;
            };
            let Some(close) = attribute[open + 1..].find('"') else {
                continue;
            };
            let format_string = &attribute[open + 1..open + 1 + close];
            for placeholder in format_string
                .split('{')
                .skip(1)
                .filter_map(|rest| rest.split('}').next())
            {
                let name = placeholder.split(':').next().unwrap_or(placeholder);
                if SAFE_PLACEHOLDERS.contains(&name) {
                    continue;
                }
                if contains_secret_marker(name) {
                    offenders.push(format!(
                        "{}:{}: error format prints `{name}`",
                        path.display(),
                        line_number + 1
                    ));
                }
            }
        }
    }
    assert!(
        offenders.is_empty(),
        "secret fields must not be formatted into error strings:\n{}",
        offenders.join("\n")
    );
}
