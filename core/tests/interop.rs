//! TST-03 device-independent interop matrix.
//!
//! The release/generation model in `docs/compatibility.toml` is the source of
//! truth for which client/relay pairs are compatible. This suite reads that
//! file (the TOML, not a hand-copied summary) and pins the parts of the claim
//! that are observable in-process:
//!
//! * every release uses envelope version 1 and classic suite 1;
//! * the v0.1.2 boundary is a prekey/SPK generation change, not an envelope or
//!   prekey-bundle version bump;
//! * an OPK session still works across the boundary, while an SPK-only session
//!   requires the current responder identity DH5 binding;
//! * a version/suite mismatch, an unknown CBOR field, and non-canonical CBOR
//!   are rejected;
//! * every release pair that the model marks `supported` or `partial` is named
//!   by a test in this module, so a new release cannot silently contradict the
//!   compatibility page.
//!
//! Manual gap: v0.1.0/v0.1.1 binaries and the Android client are not run here.
//! The legacy client is simulated by the code path that differs at the
//! boundary (an initiation that does not bind responder identity DH5). The
//! remaining old/new binary and device checks are recorded in
//! `docs/security/interop-matrix.md`.

use std::collections::BTreeSet;

use ciborium::value::Value;
use syna_core::cbor::{self, CborError};
use syna_core::crypto::X25519KeyPair;
use syna_core::envelope::{
    ENVELOPE_VERSION, Envelope, EnvelopeError, EnvelopeType, Header, RatchetHeader, SUITE_CLASSIC,
    V1_DEVICE_ID,
};
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, PreKeyError, SignedPreKeyRecord,
};
use syna_core::session::{SessionError, accept, initiate};
use syna_core::{MessageId, SynaId};

const SERVER: [u8; 16] = [9_u8; 16];
const COMPATIBILITY: &str = include_str!("../../docs/compatibility.toml");

// ---------------------------------------------------------------------------
// compatibility.toml model (tiny reader; no new dependency)
// ---------------------------------------------------------------------------

#[derive(Clone, Debug)]
struct Release {
    client: String,
    server: String,
    generation: String,
    status: String,
    date: String,
    min_client: Option<String>,
}

#[derive(Debug)]
struct Compatibility {
    envelope: u64,
    current_generation: String,
    legacy_generation: String,
    releases: Vec<Release>,
}

#[derive(Default)]
struct ReleaseBuilder {
    client: Option<String>,
    server: Option<String>,
    generation: Option<String>,
    status: Option<String>,
    min_client: Option<String>,
    date: Option<String>,
}

impl ReleaseBuilder {
    fn finish(self) -> Release {
        Release {
            client: self.client.expect("release.client"),
            server: self.server.expect("release.server"),
            generation: self.generation.expect("release.generation"),
            status: self.status.expect("release.status"),
            date: self.date.unwrap_or_default(),
            min_client: self.min_client,
        }
    }
}

fn toml_string(value: &str) -> Option<String> {
    let value = value.trim();
    value
        .strip_prefix('"')
        .and_then(|value| value.strip_suffix('"'))
        .map(str::to_owned)
}

/// Reads the subset of `compatibility.toml` this suite pins. A missing or
/// malformed field fails loudly rather than defaulting to "compatible".
fn load_compatibility() -> Compatibility {
    let mut envelope = None;
    let mut current_generation = None;
    let mut legacy_generation = None;
    let mut releases = Vec::new();
    let mut current: Option<ReleaseBuilder> = None;
    let mut in_protocol = false;

    for raw in COMPATIBILITY.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if line == "[[releases]]" {
            if let Some(builder) = current.take() {
                releases.push(builder.finish());
            }
            current = Some(ReleaseBuilder::default());
            in_protocol = false;
            continue;
        }
        if line.starts_with('[') {
            in_protocol = line == "[protocol]";
            continue;
        }
        let Some((key, value)) = line.split_once('=') else {
            continue;
        };
        let key = key.trim();
        let value = value.trim();
        if in_protocol {
            match key {
                "envelope" => envelope = value.parse::<u64>().ok(),
                "current_generation" => current_generation = toml_string(value),
                "legacy_generation" => legacy_generation = toml_string(value),
                _ => {}
            }
        } else if let Some(builder) = current.as_mut() {
            match key {
                "client" => builder.client = toml_string(value),
                "server" => builder.server = toml_string(value),
                "generation" => builder.generation = toml_string(value),
                "status" => builder.status = toml_string(value),
                "date" => builder.date = toml_string(value),
                "min_client" => builder.min_client = toml_string(value),
                _ => {}
            }
        }
    }
    if let Some(builder) = current {
        releases.push(builder.finish());
    }

    Compatibility {
        envelope: envelope.expect("protocol.envelope"),
        current_generation: current_generation.expect("protocol.current_generation"),
        legacy_generation: legacy_generation.expect("protocol.legacy_generation"),
        releases,
    }
}

fn version_key(value: &str) -> (u64, u64, u64) {
    let base = value.split('-').next().unwrap_or(value);
    let mut parts = base.split('.').map(|part| part.parse::<u64>().unwrap_or(0));
    (
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
    )
}

#[derive(Clone, Copy)]
enum Side {
    Client,
    Server,
}

fn release_for<'a>(releases: &'a [Release], side: Side, version: &str) -> &'a Release {
    releases
        .iter()
        .filter(|release| match side {
            Side::Client => release.client == version,
            Side::Server => release.server == version,
        })
        .max_by_key(|release| (release.date.clone(), version_key(&release.client)))
        .unwrap_or_else(|| panic!("no release for {version:?}"))
}

fn unique_versions(releases: &[Release], side: Side) -> Vec<String> {
    let mut versions: Vec<String> = releases
        .iter()
        .map(|release| match side {
            Side::Client => release.client.clone(),
            Side::Server => release.server.clone(),
        })
        .collect();
    versions.sort_by_key(|version| version_key(version));
    versions.dedup();
    versions.reverse();
    versions
}

/// Mirrors `scripts/generate-compatibility.py::pair_detail`: withdrawn wins,
/// equal generations are supported, anything else is partial.
fn pair_status(client: &Release, server: &Release) -> &'static str {
    if client.status == "withdrawn" || server.status == "withdrawn" {
        "withdrawn"
    } else if server
        .min_client
        .as_deref()
        .is_some_and(|minimum| version_key(&client.client) < version_key(minimum))
    {
        "incompatible"
    } else if client.generation == server.generation {
        "supported"
    } else {
        "partial"
    }
}

fn release_pairs(compatibility: &Compatibility) -> Vec<(String, String, &'static str)> {
    let clients = unique_versions(&compatibility.releases, Side::Client);
    let servers = unique_versions(&compatibility.releases, Side::Server);
    let mut pairs = Vec::new();
    for client_version in &clients {
        let client = release_for(&compatibility.releases, Side::Client, client_version);
        for server_version in &servers {
            let server = release_for(&compatibility.releases, Side::Server, server_version);
            pairs.push((
                client_version.clone(),
                server_version.clone(),
                pair_status(client, server),
            ));
        }
    }
    pairs
}

// ---------------------------------------------------------------------------
// Release-pair coverage
// ---------------------------------------------------------------------------

struct NamedPairs {
    test: &'static str,
    pairs: &'static [(&'static str, &'static str)],
}

const LEGACY_SUPPORTED: &[(&str, &str)] = &[("0.1.0", "0.1.0")];

const CURRENT_SUPPORTED: &[(&str, &str)] = &[
    ("0.1.2", "0.1.2"),
    ("0.1.2", "0.1.3"),
    ("0.1.2", "0.1.4"),
    ("0.1.2", "0.1.5"),
    ("0.1.2", "0.1.6"),
    ("0.1.3", "0.1.2"),
    ("0.1.3", "0.1.3"),
    ("0.1.3", "0.1.4"),
    ("0.1.3", "0.1.5"),
    ("0.1.3", "0.1.6"),
    ("0.1.4", "0.1.2"),
    ("0.1.4", "0.1.3"),
    ("0.1.4", "0.1.4"),
    ("0.1.4", "0.1.5"),
    ("0.1.4", "0.1.6"),
    ("0.1.5", "0.1.2"),
    ("0.1.5", "0.1.3"),
    ("0.1.5", "0.1.4"),
    ("0.1.5", "0.1.5"),
    ("0.1.5", "0.1.6"),
    ("0.1.6", "0.1.2"),
    ("0.1.6", "0.1.3"),
    ("0.1.6", "0.1.4"),
    ("0.1.6", "0.1.5"),
    ("0.1.6", "0.1.6"),
    ("0.1.7", "0.1.2"),
    ("0.1.7", "0.1.3"),
    ("0.1.7", "0.1.4"),
    ("0.1.7", "0.1.5"),
    ("0.1.7", "0.1.6"),
    ("0.1.7", "0.1.7"),
];

const LEGACY_CLIENT_PARTIAL: &[(&str, &str)] = &[
    ("0.1.0", "0.1.2"),
    ("0.1.0", "0.1.3"),
    ("0.1.0", "0.1.4"),
    ("0.1.0", "0.1.5"),
    ("0.1.0", "0.1.6"),
];

const CURRENT_CLIENT_LEGACY_SERVER: &[(&str, &str)] = &[
    ("0.1.2", "0.1.0"),
    ("0.1.3", "0.1.0"),
    ("0.1.4", "0.1.0"),
    ("0.1.5", "0.1.0"),
    ("0.1.6", "0.1.0"),
    ("0.1.7", "0.1.0"),
];

const NAMED_PAIRS: &[NamedPairs] = &[
    NamedPairs {
        test: "legacy_generation_pair_is_wire_compatible",
        pairs: LEGACY_SUPPORTED,
    },
    NamedPairs {
        test: "current_generation_pairs_share_the_envelope_and_suite",
        pairs: CURRENT_SUPPORTED,
    },
    NamedPairs {
        test: "legacy_client_on_a_current_relay_is_opk_only",
        pairs: LEGACY_CLIENT_PARTIAL,
    },
    NamedPairs {
        test: "current_client_on_a_legacy_relay_is_partial",
        pairs: CURRENT_CLIENT_LEGACY_SERVER,
    },
];

// ---------------------------------------------------------------------------
// Envelope vectors
// ---------------------------------------------------------------------------

fn identity() -> Identity {
    Identity::from_secrets([0x42; 32], [0x24; 32])
}

fn base_header() -> Header {
    Header {
        version: ENVELOPE_VERSION,
        kind: EnvelopeType::Ratchet,
        suite: SUITE_CLASSIC,
        sender: identity().syna_id(),
        sender_device: V1_DEVICE_ID,
        recipient: SynaId::from_bytes([0x99; 16]),
        recipient_device: V1_DEVICE_ID,
        message_id: MessageId::from_bytes([0x33; 16]),
        timestamp: 1_700_000_000_000,
        group_id: None,
        group_epoch: None,
        membership_hash: None,
        session_id: Some([0x44; 16]),
        ratchet: Some(RatchetHeader {
            dh_public: [0x55; 32],
            previous_chain_length: 2,
            message_number: 3,
        }),
        handshake: None,
    }
}

fn ratchet_envelope() -> Envelope {
    Envelope {
        header: base_header(),
        ciphertext: vec![0xcc; 16],
        signature: None,
    }
}

fn map_entry_mut(value: &mut Value, key: u64) -> Option<&mut Value> {
    let Value::Map(entries) = value else {
        return None;
    };
    entries
        .iter_mut()
        .find_map(|(candidate, field)| (cbor::integer(candidate) == Some(key)).then_some(field))
}

fn push_field(value: &mut Value, key: u64) {
    let Value::Map(entries) = value else {
        panic!("expected a CBOR map");
    };
    entries.push((Value::Integer(key.into()), cbor::uint(1)));
}

// ---------------------------------------------------------------------------
// Tests: release model
// ---------------------------------------------------------------------------

#[test]
fn compatibility_data_matches_the_protocol_constants() {
    let compatibility = load_compatibility();
    assert_eq!(
        compatibility.envelope,
        u64::from(ENVELOPE_VERSION),
        "compatibility.toml must not disagree with ENVELOPE_VERSION"
    );
    assert_eq!(ENVELOPE_VERSION, 1);
    assert_eq!(SUITE_CLASSIC, 1);
    assert_eq!(PREKEY_BUNDLE_VERSION, 1);
    assert_eq!(compatibility.current_generation, "v0.1.2");
    assert_eq!(compatibility.legacy_generation, "legacy");
    assert!(
        compatibility
            .releases
            .iter()
            .all(|release| release.generation == "legacy"
                || release.generation == compatibility.current_generation),
        "every release must use the legacy or current generation"
    );
}

#[test]
fn legacy_generation_pair_is_wire_compatible() {
    let compatibility = load_compatibility();
    for (client, server) in LEGACY_SUPPORTED {
        let client_release = release_for(&compatibility.releases, Side::Client, client);
        let server_release = release_for(&compatibility.releases, Side::Server, server);
        assert_eq!(client_release.generation, compatibility.legacy_generation);
        assert_eq!(server_release.generation, compatibility.legacy_generation);
        assert_eq!(
            pair_status(client_release, server_release),
            "supported",
            "legacy pair {client}↔{server} must stay wire-compatible"
        );
        // The legacy pair is only rejected for provenance (v0.1.1), not wire
        // format. This suite has no v0.1.1 pair, so the assertion is explicit.
        assert_ne!(client_release.status, "withdrawn");
        assert_ne!(server_release.status, "withdrawn");
    }
}

#[test]
fn current_generation_pairs_share_the_envelope_and_suite() {
    let compatibility = load_compatibility();
    for (client, server) in CURRENT_SUPPORTED {
        let client_release = release_for(&compatibility.releases, Side::Client, client);
        let server_release = release_for(&compatibility.releases, Side::Server, server);
        assert_eq!(client_release.generation, compatibility.current_generation);
        assert_eq!(server_release.generation, compatibility.current_generation);
        assert_eq!(
            pair_status(client_release, server_release),
            "supported",
            "current pair {client}↔{server} must be supported"
        );
        assert_eq!(compatibility.envelope, u64::from(ENVELOPE_VERSION));
        assert_eq!(SUITE_CLASSIC, 1);
    }
}

#[test]
fn legacy_client_on_a_current_relay_is_opk_only() {
    let compatibility = load_compatibility();
    for (client, server) in LEGACY_CLIENT_PARTIAL {
        let client_release = release_for(&compatibility.releases, Side::Client, client);
        let server_release = release_for(&compatibility.releases, Side::Server, server);
        assert_eq!(client_release.generation, compatibility.legacy_generation);
        assert_eq!(server_release.generation, compatibility.current_generation);
        assert_eq!(
            pair_status(client_release, server_release),
            "partial",
            "legacy client {client} on current relay {server} must stay partial"
        );
    }
    // The generation is a prekey/SPK behaviour boundary, not an envelope or
    // prekey-bundle version bump: both sides accept the same version 1 bytes.
    assert_eq!(compatibility.envelope, u64::from(ENVELOPE_VERSION));
    assert_eq!(PREKEY_BUNDLE_VERSION, 1);
}

#[test]
fn current_client_on_a_legacy_relay_is_partial() {
    let compatibility = load_compatibility();
    for (client, server) in CURRENT_CLIENT_LEGACY_SERVER {
        let client_release = release_for(&compatibility.releases, Side::Client, client);
        let server_release = release_for(&compatibility.releases, Side::Server, server);
        assert_eq!(client_release.generation, compatibility.current_generation);
        assert_eq!(server_release.generation, compatibility.legacy_generation);
        assert_eq!(
            pair_status(client_release, server_release),
            "partial",
            "current client {client} on legacy relay {server} must stay partial"
        );
    }
}

#[test]
fn every_supported_or_partial_release_pair_is_named_by_a_test() {
    let compatibility = load_compatibility();
    let pairs = release_pairs(&compatibility);
    let mut named = BTreeSet::new();
    for group in NAMED_PAIRS {
        assert!(!group.test.is_empty(), "a coverage row must name its test");
        for (client, server) in group.pairs {
            assert!(
                named.insert(((*client).to_owned(), (*server).to_owned())),
                "pair {client}↔{server} is listed twice"
            );
        }
    }

    for (client, server, status) in &pairs {
        let pair = (client.clone(), server.clone());
        if *status == "withdrawn" || *status == "incompatible" {
            assert!(
                !named.contains(&pair),
                "withdrawn/incompatible pair {client}↔{server} must not be presented as evidence"
            );
            continue;
        }
        assert!(
            named.contains(&pair),
            "pair {client}↔{server} is marked {status} in compatibility.toml but no test names it"
        );
    }

    let known: BTreeSet<(String, String)> = pairs
        .iter()
        .map(|(client, server, _)| (client.clone(), server.clone()))
        .collect();
    for pair in &named {
        assert!(
            known.contains(pair),
            "test names release pair {}↔{}, which compatibility.toml does not list",
            pair.0,
            pair.1
        );
    }
}

// ---------------------------------------------------------------------------
// Tests: envelope compatibility
// ---------------------------------------------------------------------------

#[test]
fn envelope_version_mismatch_is_rejected() {
    let mut value = ratchet_envelope().to_value().expect("envelope value");
    let header = map_entry_mut(&mut value, 1).expect("header");
    *map_entry_mut(header, 1).expect("version") = cbor::uint(u64::from(ENVELOPE_VERSION) + 1);
    let bytes = cbor::encode(&value).expect("encode");
    assert!(matches!(
        Envelope::from_bytes(&bytes),
        Err(EnvelopeError::UnsupportedVersion)
    ));
}

#[test]
fn envelope_suite_mismatch_is_rejected() {
    let mut value = ratchet_envelope().to_value().expect("envelope value");
    let header = map_entry_mut(&mut value, 1).expect("header");
    // Suite 2 is the implemented PQXDH suite (covered by core/tests/pqxdh.rs).
    // Suite 3 remains reserved and must be rejected.
    *map_entry_mut(header, 3).expect("suite") = cbor::uint(u64::from(SUITE_CLASSIC) + 2);
    let bytes = cbor::encode(&value).expect("encode");
    assert!(matches!(
        Envelope::from_bytes(&bytes),
        Err(EnvelopeError::UnsupportedVersion)
    ));
}

#[test]
fn unknown_envelope_and_header_fields_are_rejected() {
    let mut value = ratchet_envelope().to_value().expect("envelope value");
    let header = map_entry_mut(&mut value, 1).expect("header");
    push_field(header, 16);
    let bytes = cbor::encode(&value).expect("encode");
    assert!(matches!(
        Envelope::from_bytes(&bytes),
        Err(EnvelopeError::Cbor(CborError::UnknownField))
    ));

    let mut value = ratchet_envelope().to_value().expect("envelope value");
    push_field(&mut value, 4);
    let bytes = cbor::encode(&value).expect("encode");
    assert!(matches!(
        Envelope::from_bytes(&bytes),
        Err(EnvelopeError::Cbor(CborError::UnknownField))
    ));
}

#[test]
fn non_canonical_envelope_is_rejected() {
    let canonical = ratchet_envelope().to_bytes().expect("envelope bytes");
    let Value::Map(mut entries) = cbor::decode(&canonical).expect("canonical") else {
        panic!("expected a map");
    };
    entries.swap(0, 1);
    let non_canonical = cbor::encode(&Value::Map(entries)).expect("encode");
    assert_ne!(non_canonical, canonical);
    assert!(matches!(
        Envelope::from_bytes(&non_canonical),
        Err(EnvelopeError::Cbor(CborError::NonCanonical))
    ));
}

// ---------------------------------------------------------------------------
// Tests: prekey/SPK generation boundary
// ---------------------------------------------------------------------------

struct Party {
    identity: Identity,
    doc: IdentityDoc,
    spk: SignedPreKeyRecord,
}

fn party(name: &str) -> Party {
    let identity = Identity::generate().expect("identity");
    let doc = identity.document(name, None, 0, 1).expect("document");
    let spk = SignedPreKeyRecord::create(&identity, 7, 1, 10_000).expect("spk");
    Party { identity, doc, spk }
}

fn bundle(party: &Party, doc_bytes: Vec<u8>, opk: Option<&OneTimePreKeyRecord>) -> PreKeyBundle {
    PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: party.identity.syna_id(),
        device_id: V1_DEVICE_ID,
        identity_doc: doc_bytes,
        signed_prekey: party.spk.public.clone(),
        one_time_prekey: opk.map(|record| record.public.clone()),
        server_id: SERVER,
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    }
}

#[test]
fn opk_session_is_unchanged_across_the_generation_boundary() {
    let alice = party("Alice");
    let bob = party("Bob");
    let opk = OneTimePreKeyRecord::create(&bob.identity, 2).expect("opk");
    let bob_bundle = bundle(&bob, bob.doc.to_bytes().expect("doc bytes"), Some(&opk));

    let mut initiation =
        initiate(&alice.identity, &alice.doc, &bob_bundle, &SERVER, 2).expect("OPK initiation");
    let mut bob_session = accept(
        &bob.identity,
        &bob.doc,
        &bob.spk,
        Some(&opk),
        &initiation.envelope,
        &SERVER,
        2,
    )
    .expect("OPK accept");

    let message = initiation
        .session
        .encrypt(b"opk unchanged", 3)
        .expect("encrypt");
    assert_eq!(
        bob_session.decrypt(&message).expect("decrypt"),
        b"opk unchanged",
        "compatibility.toml says OPK sessions are unchanged at v0.1.2"
    );
}

#[test]
fn legacy_spk_only_initiation_without_dh5_fails_against_a_current_responder() {
    let alice = party("Alice");
    let bob = party("Bob");

    // A legacy (v0.1.0/v0.1.1) SPK-only initiation does not bind the responder
    // identity DH. A current responder mixes DH5, so the two sessions diverge.
    let mut legacy_doc = bob.doc.clone();
    legacy_doc.dh_public = X25519KeyPair::generate().expect("dh key").public_bytes();
    legacy_doc.signature = bob.identity.sign_domain(
        "identity-doc",
        &legacy_doc.unsigned_bytes().expect("unsigned"),
    );
    let legacy_bundle = bundle(&bob, legacy_doc.to_bytes().expect("legacy doc"), None);
    let legacy_init = initiate(&alice.identity, &alice.doc, &legacy_bundle, &SERVER, 4)
        .expect("legacy-style SPK-only initiation");

    assert!(matches!(
        accept(
            &bob.identity,
            &bob.doc,
            &bob.spk,
            None,
            &legacy_init.envelope,
            &SERVER,
            4,
        ),
        Err(SessionError::InvalidHandshake | SessionError::Authentication)
    ));

    // Control: a current SPK-only initiation binds the real identity DH and
    // completes, which is the "upgrade both sides" half of the matrix row.
    let current_bundle = bundle(&bob, bob.doc.to_bytes().expect("doc bytes"), None);
    let mut current = initiate(&alice.identity, &alice.doc, &current_bundle, &SERVER, 6)
        .expect("current SPK-only initiation");
    let mut bob_session = accept(
        &bob.identity,
        &bob.doc,
        &bob.spk,
        None,
        &current.envelope,
        &SERVER,
        6,
    )
    .expect("current SPK-only accept");
    let message = current.session.encrypt(b"dh5 bound", 7).expect("encrypt");
    assert_eq!(
        bob_session.decrypt(&message).expect("decrypt"),
        b"dh5 bound"
    );
}

#[test]
fn legacy_bundle_wire_version_is_not_a_generation_marker() {
    let bob = party("Bob");
    let bob_bundle = bundle(&bob, bob.doc.to_bytes().expect("doc bytes"), None);
    let bytes = bob_bundle.to_bytes().expect("bundle bytes");
    assert_eq!(
        PreKeyBundle::from_bytes(&bytes)
            .expect("version 1 bundle")
            .version,
        PREKEY_BUNDLE_VERSION
    );

    // Docs/compatibility.toml: v0.1.2 is not a prekey-bundle version bump, so a
    // different version is a real format error, not the legacy boundary.
    // Version 2 is the additive PQXDH bundle (covered by core/tests/pqxdh.rs);
    // an unknown future version is still a real format error.
    let mut value = bob_bundle.to_value().expect("bundle value");
    *map_entry_mut(&mut value, 1).expect("version") = cbor::uint(PREKEY_BUNDLE_VERSION + 2);
    let bytes = cbor::encode(&value).expect("encode");
    assert!(matches!(
        PreKeyBundle::from_bytes(&bytes),
        Err(PreKeyError::UnsupportedVersion)
    ));
}
